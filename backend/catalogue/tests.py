# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from django.core.exceptions import ValidationError
from django.test import TestCase

from catalogue.admin import PersonaAdminForm
from catalogue.models import AccessRole, Persona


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
