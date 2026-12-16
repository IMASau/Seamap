# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from django.core.cache import cache
from django.core.exceptions import ValidationError
from django.test import TestCase
from rest_framework.test import APIClient

from catalogue.admin import PersonaAdminForm
from catalogue.models import (
    AccessRole,
    BaseLayer,
    Category,
    DynamicPill,
    DynamicPillLayer,
    KeyedLayer,
    Layer,
    Persona,
    RichLayer,
    RichLayerAlternateView,
    SaveState,
    ServerType,
)
from webapp.auth import KeycloakPrincipal


class PersonaModelTests(TestCase):
    def test_is_public_derived_from_required_roles(self):
        persona = Persona.objects.create(slug="public-user", name="Public")
        self.assertTrue(persona.is_public)

        role = AccessRole.objects.create(name="seamap-researcher")
        persona.required_roles.add(role)
        self.assertFalse(persona.is_public)

    def test_clean_rejects_partial_center_coordinates(self):
        persona = Persona(slug="bad-center", name="Bad Center", default_center_lat=-42.88)
        with self.assertRaises(ValidationError) as ctx:
            persona.full_clean()
        self.assertIn("default_center_lat", ctx.exception.message_dict)
        self.assertIn("default_center_lng", ctx.exception.message_dict)

    def test_clean_validates_ui_overrides(self):
        valid = Persona(
            slug="valid-ui",
            name="Valid UI",
            ui_overrides={
                "features_add": [":feature/transect-control"],
                "features_remove": [":feature/data-download"],
                "layout": {"left-drawer": {"tabs": ["catalogue"]}},
            },
        )
        valid.full_clean()

        unknown_key = Persona(slug="bad-key", name="Bad Key", ui_overrides={"unknown": True})
        with self.assertRaises(ValidationError):
            unknown_key.full_clean()

        bad_features = Persona(slug="bad-feat", name="Bad Feat", ui_overrides={"features_add": "not-a-list"})
        with self.assertRaises(ValidationError):
            bad_features.full_clean()

        bad_layout = Persona(slug="bad-layout", name="Bad Layout", ui_overrides={"layout": ["not-a-dict"]})
        with self.assertRaises(ValidationError):
            bad_layout.full_clean()


class PersonaAdminFormTests(TestCase):
    def test_default_persona_cannot_require_roles(self):
        role = AccessRole.objects.create(name="seamap-researcher")
        form = PersonaAdminForm(
            data={
                "slug": "restricted-default",
                "name": "Restricted Default",
                "is_active": True,
                "is_default": True,
                "required_roles": [role.pk],
            }
        )
        self.assertFalse(form.is_valid())
        self.assertIn("is_default", form.errors)

    def test_cannot_mark_two_personas_as_default(self):
        Persona.objects.create(slug="first", name="First", is_default=True)
        form = PersonaAdminForm(
            data={
                "slug": "second",
                "name": "Second",
                "is_active": True,
                "is_default": True,
            }
        )
        self.assertFalse(form.is_valid())
        self.assertIn("is_default", form.errors)


class CatalogueVisibilityAPITests(TestCase):
    def setUp(self):
        cache.clear()
        self.client = APIClient()
        self.server_type = ServerType.objects.create(name="geoserver")
        self.cat_habitat = Category.objects.create(name="habitat", display_name="Habitat")
        self.cat_fisheries = Category.objects.create(name="fisheries", display_name="Fisheries")

        self.role_researcher = AccessRole.objects.create(name="seamap-researcher")
        self.role_manager = AccessRole.objects.create(name="seamap-manager")

        self.public_habitat = self._make_layer("Public Habitat", self.cat_habitat)
        self.public_fisheries = self._make_layer("Public Fisheries", self.cat_fisheries)
        self.restricted_research = self._make_layer("Restricted Research", self.cat_habitat)
        self.restricted_research.allowed_roles.add(self.role_researcher)
        self.restricted_manager = self._make_layer("Restricted Manager", self.cat_fisheries)
        self.restricted_manager.allowed_roles.add(self.role_manager)

        self.base_layer = BaseLayer.objects.create(
            name="OSM",
            server_url="https://tile.openstreetmap.org/{z}/{x}/{y}.png",
            attribution="OSM",
            layer_type="tile",
        )
        self.save_state = SaveState.objects.create(hashstate="encoded-state", description="Default")

        self.public_persona = Persona.objects.create(
            slug="public",
            name="General Public",
            is_default=True,
            include_all_permitted_layers=True,
            default_base_layer=self.base_layer,
            default_save_state=self.save_state,
            default_center_lat=-42.88,
            default_center_lng=147.33,
            default_zoom=7,
        )
        self.public_persona.default_layers.add(self.public_habitat, self.restricted_research)

        self.curated_public = Persona.objects.create(
            slug="habitat-only",
            name="Habitat Only",
            include_all_permitted_layers=False,
        )
        self.curated_public.categories.add(self.cat_habitat)
        self.curated_public.layers.add(self.restricted_research)

        self.researcher_persona = Persona.objects.create(
            slug="researcher",
            name="Researcher",
            include_all_permitted_layers=True,
        )
        self.researcher_persona.required_roles.add(self.role_researcher)

        self.manager_persona = Persona.objects.create(
            slug="manager",
            name="Manager",
            include_all_permitted_layers=False,
        )
        self.manager_persona.required_roles.add(self.role_manager)
        self.manager_persona.categories.add(self.cat_fisheries)
        self.manager_persona.excluded_layers.add(self.public_fisheries)

    def _make_layer(self, name, category):
        return Layer.objects.create(
            name=name,
            server_url="https://geoserver.example.org/wms",
            layer_name=f"seamap:{name.lower().replace(' ', '_')}",
            category=category,
            minx=140,
            miny=-45,
            maxx=150,
            maxy=-35,
            server_type=self.server_type,
            info_format_type=1,
            layer_type="wms",
        )

    def _as_roles(self, *roles):
        principal = KeycloakPrincipal(sub="u1", username="tester", roles=frozenset(roles))
        self.client.force_authenticate(user=principal)

    def test_personas_endpoint_filters_by_roles_and_strips_restricted_default_layers(self):
        resp = self.client.get("/api/personas/")
        self.assertEqual(resp.status_code, 200)
        slugs = [p["slug"] for p in resp.json()]
        self.assertEqual(set(slugs), {"public", "habitat-only"})

        public_data = next(p for p in resp.json() if p["slug"] == "public")
        self.assertTrue(public_data["is_public"])
        self.assertEqual(public_data["default_map_state"]["layer_ids"], [self.public_habitat.id])
        self.assertEqual(public_data["default_map_state"]["center"], [-42.88, 147.33])
        self.assertEqual(public_data["default_map_state"]["save_state_hash"], "encoded-state")

        self._as_roles("seamap-researcher")
        resp = self.client.get("/api/personas/")
        self.assertEqual(resp.status_code, 200)
        slugs = [p["slug"] for p in resp.json()]
        self.assertEqual(set(slugs), {"public", "habitat-only", "researcher"})
        researcher_data = next(p for p in resp.json() if p["slug"] == "researcher")
        self.assertFalse(researcher_data["is_public"])

    def test_layers_endpoint_enforces_security_and_persona_curation(self):
        # Anonymous default persona sees only public layers, and allowed_roles is excluded
        resp = self.client.get("/api/layers/")
        self.assertEqual(resp.status_code, 200)
        names = {l["name"] for l in resp.json()}
        self.assertEqual(names, {"Public Habitat", "Public Fisheries"})
        self.assertNotIn("allowed_roles", resp.json()[0])

        # Anonymous requesting curated public persona that references a restricted layer still only sees public habitat
        resp = self.client.get("/api/layers/?persona=habitat-only")
        self.assertEqual(resp.status_code, 200)
        self.assertEqual({l["name"] for l in resp.json()}, {"Public Habitat"})

        # Anonymous requesting restricted persona gets 401
        resp = self.client.get("/api/layers/?persona=researcher")
        self.assertEqual(resp.status_code, 401)

        # Authenticated researcher requesting manager persona gets 403
        self._as_roles("seamap-researcher")
        resp = self.client.get("/api/layers/?persona=manager")
        self.assertEqual(resp.status_code, 403)

        # Unknown persona gets 404
        resp = self.client.get("/api/layers/?persona=does-not-exist")
        self.assertEqual(resp.status_code, 404)

        # Researcher sees public + research restricted layers
        resp = self.client.get("/api/layers/?persona=researcher")
        self.assertEqual(resp.status_code, 200)
        self.assertEqual(
            {l["name"] for l in resp.json()},
            {"Public Habitat", "Public Fisheries", "Restricted Research"},
        )

        # Manager persona curates fisheries category minus excluded public_fisheries
        self._as_roles("seamap-manager")
        resp = self.client.get("/api/layers/?persona=manager")
        self.assertEqual(resp.status_code, 200)
        self.assertEqual({l["name"] for l in resp.json()}, {"Restricted Manager"})

    def test_dependent_viewsets_cascade_layer_visibility(self):
        KeyedLayer.objects.create(keyword="startup", layer=self.public_habitat)
        KeyedLayer.objects.create(keyword="secret", layer=self.restricted_research)

        rich = RichLayer.objects.create(
            layer=self.public_habitat,
            tab_label="Habitat",
            icon="layers",
            tooltip="tip",
        )
        RichLayerAlternateView.objects.create(richlayer=rich, layer=self.restricted_research)

        pill = DynamicPill.objects.create(
            text="Research Pill",
            url="https://example.org",
            region_control_cql_property="region",
            region_control_label="Region",
            region_control_data_type="string",
            region_control_controller_type="dropdown",
        )
        DynamicPillLayer.objects.create(dynamic_pill=pill, layer=self.restricted_research)

        # Anonymous cannot see restricted keyed layer, alternate view, or restricted-only dynamic pill
        self.assertEqual([k["keyword"] for k in self.client.get("/api/keyedlayers/").json()], ["startup"])
        rich_resp = self.client.get("/api/richlayers/").json()
        self.assertEqual(len(rich_resp), 1)
        self.assertEqual(rich_resp[0]["alternate_views"], [])
        self.assertEqual(self.client.get("/api/dynamicpills/").json(), [])
        self.assertEqual(
            {c["name"] for c in self.client.get("/api/categories/?persona=habitat-only").json()},
            {"habitat"},
        )

        # Researcher sees all of them
        self._as_roles("seamap-researcher")
        self.assertEqual(
            {k["keyword"] for k in self.client.get("/api/keyedlayers/?persona=researcher").json()},
            {"startup", "secret"},
        )
        rich_resp = self.client.get("/api/richlayers/?persona=researcher").json()
        self.assertEqual(len(rich_resp[0]["alternate_views"]), 1)
        pills_resp = self.client.get("/api/dynamicpills/?persona=researcher").json()
        self.assertEqual(len(pills_resp), 1)
        self.assertEqual(len(pills_resp[0]["layers"]), 1)

    def test_cache_isolation_and_m2m_signal_invalidation(self):
        # Warm cache for anonymous
        resp1 = self.client.get("/api/layers/?persona=public")
        self.assertEqual({l["name"] for l in resp1.json()}, {"Public Habitat", "Public Fisheries"})

        # Researcher gets distinct cached result
        self._as_roles("seamap-researcher")
        resp2 = self.client.get("/api/layers/?persona=public")
        self.assertEqual(
            {l["name"] for l in resp2.json()},
            {"Public Habitat", "Public Fisheries", "Restricted Research"},
        )

        # Restricting public_fisheries via M2M signal invalidates anonymous cache immediately
        self.public_fisheries.allowed_roles.add(self.role_manager)
        self.client.force_authenticate(user=None)
        resp3 = self.client.get("/api/layers/?persona=public")
        self.assertEqual({l["name"] for l in resp3.json()}, {"Public Habitat"})

    def test_savestate_requires_id_on_get_and_allows_post(self):
        self.assertEqual(self.client.get("/api/savestates").status_code, 400)

        resp = self.client.get(f"/api/savestates?id={self.save_state.id}")
        self.assertEqual(resp.status_code, 200)
        self.assertEqual(len(resp.json()), 1)

        created = self.client.post("/api/savestates", {"hashstate": "new-hash"}, format="json")
        self.assertEqual(created.status_code, 201)

    def test_check_restricted_layers_distinguishes_deleted_from_restricted(self):
        # Public + deleted (non-existent) IDs -> False
        resp = self.client.post(
            "/api/layers/check-restricted/",
            {"layer_ids": [self.public_habitat.id, 999999]},
            format="json",
        )
        self.assertEqual(resp.status_code, 200)
        self.assertEqual(resp.json(), {"any_restricted": False})

        # Restricted ID while anonymous -> True
        resp = self.client.post(
            "/api/layers/check-restricted/",
            {"layer_ids": [self.public_habitat.id, self.restricted_research.id]},
            format="json",
        )
        self.assertEqual(resp.status_code, 200)
        self.assertEqual(resp.json(), {"any_restricted": True})

        # Same ID while authenticated with allowed role -> False
        self._as_roles("seamap-researcher")
        resp = self.client.post(
            "/api/layers/check-restricted/",
            {"layer_ids": [self.restricted_research.id]},
            format="json",
        )
        self.assertEqual(resp.status_code, 200)
        self.assertEqual(resp.json(), {"any_restricted": False})
