# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from unittest.mock import patch

from django.core.cache import cache
from django.test import TestCase
from rest_framework.test import APIClient

from catalogue.models import (
    AccessRole,
    Category,
    DynamicPill,
    DynamicPillLayer,
    Layer,
    RichLayer,
    ServerType,
)
from webapp.auth import KeycloakPrincipal


class HabitatLayerSecurityTests(TestCase):
    def setUp(self):
        cache.clear()
        self.client = APIClient()
        self.server_type = ServerType.objects.create(name="geoserver")
        self.category = Category.objects.create(name="habitat", display_name="Habitat")
        self.role_researcher = AccessRole.objects.create(name="seamap-researcher")

        self.restricted_layer = Layer.objects.create(
            name="Secret Habitat",
            server_url="https://geoserver.example.org/wms",
            legend_url="https://geoserver.example.org/legend.png",
            layer_name="seamap:secret_habitat",
            category=self.category,
            minx=140,
            miny=-45,
            maxx=150,
            maxy=-35,
            server_type=self.server_type,
            info_format_type=1,
            layer_type="wms",
        )
        self.restricted_layer.allowed_roles.add(self.role_researcher)

    def _as_roles(self, *roles):
        principal = KeycloakPrincipal(sub="u1", username="tester", roles=frozenset(roles))
        self.client.force_authenticate(user=principal)

    def test_layer_legend_blocks_unauthorized_even_after_authorized_cache_warm(self):
        # Authorized caller warms internal legend cache
        self._as_roles("seamap-researcher")
        resp = self.client.get(f"/api/layerlegend/{self.restricted_layer.id}")
        self.assertEqual(resp.status_code, 200)
        self.assertEqual(resp.json(), "https://geoserver.example.org/legend.png")

        # Anonymous caller must still get 401 (cache does NOT bypass auth)
        self.client.force_authenticate(user=None)
        resp = self.client.get(f"/api/layerlegend/{self.restricted_layer.id}")
        self.assertEqual(resp.status_code, 401)

        # Authenticated caller without role gets 403
        self._as_roles("other-role")
        resp = self.client.get(f"/api/layerlegend/{self.restricted_layer.id}")
        self.assertEqual(resp.status_code, 403)

    def test_cql_filter_values_enforces_layer_permissions(self):
        rich = RichLayer.objects.create(
            layer=self.restricted_layer,
            tab_label="Secret",
            icon="layers",
            tooltip="tip",
        )
        with patch.object(
            Layer,
            "cql_property_values",
            return_value={"values": [{"cql_property": "x", "values": ["a"]}], "value_combinations": []},
        ):
            self._as_roles("seamap-researcher")
            resp = self.client.get(f"/api/habitat/cqlfiltervalues?rich-layer-id={rich.id}")
            self.assertEqual(resp.status_code, 200)

            self.client.force_authenticate(user=None)
            resp = self.client.get(f"/api/habitat/cqlfiltervalues?rich-layer-id={rich.id}")
            self.assertEqual(resp.status_code, 401)

    def test_dynamic_pill_region_control_values_enforces_layer_permissions(self):
        pill = DynamicPill.objects.create(
            text="Secret Pill",
            url="https://example.org",
            region_control_cql_property="region",
            region_control_label="Region",
            region_control_data_type="string",
            region_control_controller_type="dropdown",
        )
        DynamicPillLayer.objects.create(dynamic_pill=pill, layer=self.restricted_layer)

        with patch.object(
            Layer,
            "cql_property_values",
            return_value={"values": [{"cql_property": "region", "values": ["TAS"]}], "value_combinations": []},
        ):
            self._as_roles("seamap-researcher")
            resp = self.client.get(f"/api/habitat/dynamicpillregioncontrolvalues?dynamic-pill-id={pill.id}")
            self.assertEqual(resp.status_code, 200)
            self.assertEqual(resp.json(), ["TAS"])

            self.client.force_authenticate(user=None)
            resp = self.client.get(f"/api/habitat/dynamicpillregioncontrolvalues?dynamic-pill-id={pill.id}")
            self.assertEqual(resp.status_code, 401)

    def test_subset_blocks_unauthorized_restricted_layer(self):
        resp = self.client.get(f"/api/habitat/subset?bounds=140,-45,150,-35&layer_id={self.restricted_layer.id}")
        self.assertEqual(resp.status_code, 401)

        self._as_roles("other-role")
        resp = self.client.get(f"/api/habitat/subset?bounds=140,-45,150,-35&layer_id={self.restricted_layer.id}")
        self.assertEqual(resp.status_code, 403)
