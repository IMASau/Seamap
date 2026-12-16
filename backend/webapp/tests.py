# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from __future__ import annotations

import time
from types import SimpleNamespace
from unittest.mock import patch

import jwt
from cryptography.hazmat.primitives.asymmetric import rsa
from django.test import TestCase, override_settings
from rest_framework.exceptions import AuthenticationFailed
from rest_framework.test import APIClient, APIRequestFactory

from webapp.auth import KeycloakJWTAuthentication, KeycloakPrincipal, extract_roles


def _generate_rsa_keypair():
    private_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    return private_key, private_key.public_key()


def _make_token(private_key, issuer="https://auth.example.org/realms/seamap", **overrides):
    now = int(time.time())
    payload = {
        "sub": "user-123",
        "iss": issuer,
        "iat": now,
        "exp": now + 300,
        "preferred_username": "researcher",
        "email": "researcher@example.org",
        "name": "Dev Researcher",
        "realm_access": {"roles": ["seamap-researcher"]},
        "resource_access": {"seamap-spa": {"roles": ["client-role"]}},
        "groups": ["/tas-fisheries"],
    }
    payload.update(overrides)
    return jwt.encode(payload, private_key, algorithm="RS256", headers={"kid": "test-kid"})


class ExtractRolesTests(TestCase):
    def test_extracts_realm_client_and_group_roles(self):
        claims = {
            "realm_access": {"roles": ["role-a", "role-b"]},
            "resource_access": {"seamap-spa": {"roles": ["role-c"]}},
            "groups": ["/group-one", "group-two"],
        }
        roles = extract_roles(
            claims,
            ("realm_access.roles", "resource_access.{client_id}.roles", "groups"),
            client_id="seamap-spa",
        )
        self.assertEqual(roles, frozenset({"role-a", "role-b", "role-c", "group-one", "group-two"}))

    def test_handles_missing_and_non_list_claims(self):
        claims = {"realm_access": "not-a-dict", "groups": None}
        roles = extract_roles(claims, ("realm_access.roles", "groups"), client_id="")
        self.assertEqual(roles, frozenset())


class KeycloakJWTAuthenticationTests(TestCase):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        cls.private_key, cls.public_key = _generate_rsa_keypair()
        cls.factory = APIRequestFactory()
        cls.auth = KeycloakJWTAuthentication()

    def _mock_jwk_client(self):
        client = SimpleNamespace(
            get_signing_key_from_jwt=lambda _token: SimpleNamespace(key=self.public_key)
        )
        return patch("webapp.auth.get_jwk_client", return_value=client)

    @override_settings(
        KEYCLOAK_ENABLED=True,
        KEYCLOAK_ISSUER="https://auth.example.org/realms/seamap",
        KEYCLOAK_CLIENT_ID="seamap-spa",
    )
    def test_no_auth_header_returns_none(self):
        request = self.factory.get("/api/auth/config/")
        self.assertIsNone(self.auth.authenticate(request))

    @override_settings(
        KEYCLOAK_ENABLED=False,
        KEYCLOAK_ISSUER="https://auth.example.org/realms/seamap",
        KEYCLOAK_CLIENT_ID="seamap-spa",
    )
    def test_bearer_header_ignored_when_disabled(self):
        token = _make_token(self.private_key)
        request = self.factory.get("/api/auth/config/", HTTP_AUTHORIZATION=f"Bearer {token}")
        self.assertIsNone(self.auth.authenticate(request))

    @override_settings(
        KEYCLOAK_ENABLED=True,
        KEYCLOAK_ISSUER="https://auth.example.org/realms/seamap",
        KEYCLOAK_CLIENT_ID="seamap-spa",
    )
    def test_valid_jwt_authenticates_principal_and_roles(self):
        token = _make_token(self.private_key)
        request = self.factory.get("/api/auth/config/", HTTP_AUTHORIZATION=f"Bearer {token}")
        with self._mock_jwk_client():
            result = self.auth.authenticate(request)
        self.assertIsNotNone(result)
        principal, claims = result
        self.assertIsInstance(principal, KeycloakPrincipal)
        self.assertTrue(principal.is_authenticated)
        self.assertEqual(principal.sub, "user-123")
        self.assertEqual(principal.username, "researcher")
        self.assertEqual(
            principal.roles,
            frozenset({"seamap-researcher", "client-role", "tas-fisheries"}),
        )
        self.assertEqual(claims["sub"], "user-123")

    @override_settings(
        KEYCLOAK_ENABLED=True,
        KEYCLOAK_ISSUER="https://auth.example.org/realms/seamap",
        KEYCLOAK_CLIENT_ID="seamap-spa",
    )
    def test_expired_jwt_raises_401(self):
        token = _make_token(self.private_key, exp=int(time.time()) - 10)
        request = self.factory.get("/api/auth/config/", HTTP_AUTHORIZATION=f"Bearer {token}")
        with self._mock_jwk_client():
            with self.assertRaises(AuthenticationFailed):
                self.auth.authenticate(request)

    @override_settings(
        KEYCLOAK_ENABLED=True,
        KEYCLOAK_ISSUER="https://auth.example.org/realms/seamap",
        KEYCLOAK_CLIENT_ID="seamap-spa",
    )
    def test_wrong_issuer_raises_401(self):
        token = _make_token(self.private_key, issuer="https://evil.example.org/realms/other")
        request = self.factory.get("/api/auth/config/", HTTP_AUTHORIZATION=f"Bearer {token}")
        with self._mock_jwk_client():
            with self.assertRaises(AuthenticationFailed):
                self.auth.authenticate(request)

    @override_settings(
        KEYCLOAK_ENABLED=True,
        KEYCLOAK_ISSUER="https://auth.example.org/realms/seamap",
        KEYCLOAK_CLIENT_ID="seamap-spa",
        KEYCLOAK_AUDIENCE="seamap-api",
    )
    def test_wrong_audience_raises_401(self):
        token = _make_token(self.private_key, aud="other-client")
        request = self.factory.get("/api/auth/config/", HTTP_AUTHORIZATION=f"Bearer {token}")
        with self._mock_jwk_client():
            with self.assertRaises(AuthenticationFailed):
                self.auth.authenticate(request)

    @override_settings(
        KEYCLOAK_ENABLED=True,
        KEYCLOAK_ISSUER="https://auth.example.org/realms/seamap",
        KEYCLOAK_CLIENT_ID="seamap-spa",
    )
    def test_invalid_bearer_header_returns_401_json_via_api_client(self):
        client = APIClient()
        client.credentials(HTTP_AUTHORIZATION="Bearer not-a-jwt")
        with self._mock_jwk_client():
            response = client.get("/api/auth/config/")
        self.assertEqual(response.status_code, 401)
        self.assertIn("detail", response.json())


class AuthConfigEndpointTests(TestCase):
    def setUp(self):
        self.client = APIClient()

    @override_settings(KEYCLOAK_ENABLED=False, KEYCLOAK_ISSUER="https://ignored", KEYCLOAK_CLIENT_ID="ignored")
    def test_disabled_config(self):
        response = self.client.get("/api/auth/config/")
        self.assertEqual(response.status_code, 200)
        self.assertEqual(
            response.json(),
            {"enabled": False, "authority": "", "client_id": ""},
        )

    @override_settings(
        KEYCLOAK_ENABLED=True,
        KEYCLOAK_ISSUER="https://auth.example.org/realms/seamap/",
        KEYCLOAK_CLIENT_ID="seamap-spa",
    )
    def test_enabled_config(self):
        response = self.client.get("/api/auth/config/")
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertEqual(
            data,
            {
                "enabled": True,
                "authority": "https://auth.example.org/realms/seamap",
                "client_id": "seamap-spa",
            },
        )
        self.assertNotIn("personas_enabled", data)
