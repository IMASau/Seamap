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

from webapp.auth import (
    OIDCJWTAuthentication,
    OIDCPrincipal,
    _discovered_jwks_uris,
    discover_jwks_url,
    extract_roles,
)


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
        "roles": ["entra-role"],
        "realm_access": {"roles": ["seamap-researcher"]},
        "resource_access": {"seamap-spa": {"roles": ["client-role"]}},
        "groups": ["/tas-fisheries"],
    }
    payload.update(overrides)
    return jwt.encode(payload, private_key, algorithm="RS256", headers={"kid": "test-kid"})


class ExtractRolesTests(TestCase):
    def test_extracts_entra_keycloak_group_and_auth0_url_claims(self):
        claims = {
            "roles": ["entra-app-role"],
            "realm_access": {"roles": ["role-a", "role-b"]},
            "resource_access": {"seamap-spa": {"roles": ["role-c"]}},
            "groups": ["/group-one", "group-two"],
            "https://seamap.org/roles": ["auth0-role"],
        }
        roles = extract_roles(
            claims,
            (
                "roles",
                "realm_access.roles",
                "resource_access.{client_id}.roles",
                "groups",
                "https://seamap.org/roles",
            ),
            client_id="seamap-spa",
        )
        self.assertEqual(
            roles,
            frozenset(
                {
                    "entra-app-role",
                    "role-a",
                    "role-b",
                    "role-c",
                    "group-one",
                    "group-two",
                    "auth0-role",
                }
            ),
        )

    def test_handles_missing_and_non_list_claims(self):
        claims = {"realm_access": "not-a-dict", "groups": None}
        roles = extract_roles(claims, ("realm_access.roles", "groups"), client_id="")
        self.assertEqual(roles, frozenset())


class OIDCDiscoveryTests(TestCase):
    def setUp(self):
        _discovered_jwks_uris.clear()

    def test_discovers_and_caches_jwks_uri_from_well_known_endpoint(self):
        fake_resp = SimpleNamespace(
            raise_for_status=lambda: None,
            json=lambda: {"jwks_uri": "https://login.microsoftonline.com/tenant/discovery/v2.0/keys"},
        )
        with patch("webapp.auth.requests.get", return_value=fake_resp) as mock_get:
            uri1 = discover_jwks_url("https://login.microsoftonline.com/tenant/v2.0", lifespan=3600)
            uri2 = discover_jwks_url("https://login.microsoftonline.com/tenant/v2.0", lifespan=3600)

        self.assertEqual(uri1, "https://login.microsoftonline.com/tenant/discovery/v2.0/keys")
        self.assertEqual(uri1, uri2)
        self.assertEqual(mock_get.call_count, 1)


class OIDCJWTAuthenticationTests(TestCase):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        cls.private_key, cls.public_key = _generate_rsa_keypair()
        cls.factory = APIRequestFactory()
        cls.auth = OIDCJWTAuthentication()

    def _mock_jwk_client(self):
        client = SimpleNamespace(
            get_signing_key_from_jwt=lambda _token: SimpleNamespace(key=self.public_key)
        )
        return patch("webapp.auth.get_jwk_client", return_value=client)

    @override_settings(
        OIDC_ENABLED=True,
        OIDC_ISSUER="https://auth.example.org/realms/seamap",
        OIDC_JWKS_URL="https://auth.example.org/jwks",
        OIDC_CLIENT_ID="seamap-spa",
    )
    def test_no_auth_header_returns_none(self):
        request = self.factory.get("/api/auth/config/")
        self.assertIsNone(self.auth.authenticate(request))

    @override_settings(
        OIDC_ENABLED=False,
        OIDC_ISSUER="https://auth.example.org/realms/seamap",
        OIDC_JWKS_URL="https://auth.example.org/jwks",
        OIDC_CLIENT_ID="seamap-spa",
    )
    def test_bearer_header_ignored_when_disabled(self):
        token = _make_token(self.private_key)
        request = self.factory.get("/api/auth/config/", HTTP_AUTHORIZATION=f"Bearer {token}")
        self.assertIsNone(self.auth.authenticate(request))

    @override_settings(
        OIDC_ENABLED=True,
        OIDC_ISSUER="https://auth.example.org/realms/seamap",
        OIDC_JWKS_URL="https://auth.example.org/jwks",
        OIDC_CLIENT_ID="seamap-spa",
    )
    def test_valid_jwt_authenticates_principal_and_roles(self):
        token = _make_token(self.private_key)
        request = self.factory.get("/api/auth/config/", HTTP_AUTHORIZATION=f"Bearer {token}")
        with self._mock_jwk_client():
            result = self.auth.authenticate(request)
        self.assertIsNotNone(result)
        principal, claims = result
        self.assertIsInstance(principal, OIDCPrincipal)
        self.assertTrue(principal.is_authenticated)
        self.assertEqual(principal.sub, "user-123")
        self.assertEqual(principal.username, "researcher")
        self.assertEqual(
            principal.roles,
            frozenset({"entra-role", "seamap-researcher", "client-role", "tas-fisheries"}),
        )
        self.assertEqual(claims["sub"], "user-123")

    @override_settings(
        OIDC_ENABLED=True,
        OIDC_ISSUER="https://auth.example.org/realms/seamap",
        OIDC_JWKS_URL="https://auth.example.org/jwks",
        OIDC_CLIENT_ID="seamap-spa",
    )
    def test_expired_jwt_raises_401(self):
        token = _make_token(self.private_key, exp=int(time.time()) - 10)
        request = self.factory.get("/api/auth/config/", HTTP_AUTHORIZATION=f"Bearer {token}")
        with self._mock_jwk_client():
            with self.assertRaises(AuthenticationFailed):
                self.auth.authenticate(request)

    @override_settings(
        OIDC_ENABLED=True,
        OIDC_ISSUER="https://auth.example.org/realms/seamap",
        OIDC_JWKS_URL="https://auth.example.org/jwks",
        OIDC_CLIENT_ID="seamap-spa",
    )
    def test_wrong_issuer_raises_401(self):
        token = _make_token(self.private_key, issuer="https://evil.example.org/realms/other")
        request = self.factory.get("/api/auth/config/", HTTP_AUTHORIZATION=f"Bearer {token}")
        with self._mock_jwk_client():
            with self.assertRaises(AuthenticationFailed):
                self.auth.authenticate(request)

    @override_settings(
        OIDC_ENABLED=True,
        OIDC_ISSUER="https://auth.example.org/realms/seamap",
        OIDC_JWKS_URL="https://auth.example.org/jwks",
        OIDC_CLIENT_ID="seamap-spa",
        OIDC_AUDIENCE="seamap-api",
    )
    def test_wrong_audience_raises_401(self):
        token = _make_token(self.private_key, aud="other-client")
        request = self.factory.get("/api/auth/config/", HTTP_AUTHORIZATION=f"Bearer {token}")
        with self._mock_jwk_client():
            with self.assertRaises(AuthenticationFailed):
                self.auth.authenticate(request)

    @override_settings(
        OIDC_ENABLED=True,
        OIDC_ISSUER="https://auth.example.org/realms/seamap",
        OIDC_JWKS_URL="https://auth.example.org/jwks",
        OIDC_CLIENT_ID="seamap-spa",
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

    @override_settings(OIDC_ENABLED=False, OIDC_ISSUER="https://ignored", OIDC_CLIENT_ID="ignored")
    def test_disabled_config(self):
        response = self.client.get("/api/auth/config/")
        self.assertEqual(response.status_code, 200)
        self.assertEqual(
            response.json(),
            {"enabled": False, "authority": "", "client_id": "", "scope": ""},
        )

    @override_settings(
        OIDC_ENABLED=True,
        OIDC_ISSUER="https://login.microsoftonline.com/tenant/v2.0/",
        OIDC_CLIENT_ID="entra-client-id",
        OIDC_SCOPES="openid profile email offline_access api://entra-client-id/access_as_user",
        OIDC_AUDIENCE="api://entra-client-id",
    )
    def test_enabled_config_includes_scope_and_audience(self):
        response = self.client.get("/api/auth/config/")
        self.assertEqual(response.status_code, 200)
        data = response.json()
        self.assertEqual(
            data,
            {
                "enabled": True,
                "authority": "https://login.microsoftonline.com/tenant/v2.0",
                "client_id": "entra-client-id",
                "scope": "openid profile email offline_access api://entra-client-id/access_as_user",
                "audience": "api://entra-client-id",
            },
        )
        self.assertNotIn("personas_enabled", data)
