# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from __future__ import annotations

from collections.abc import Iterable
from dataclasses import dataclass
from typing import Any, Optional

import jwt
from django.conf import settings
from jwt import PyJWKClient
from rest_framework.authentication import BaseAuthentication, get_authorization_header
from rest_framework.exceptions import AuthenticationFailed

# Cache PyJWKClient instances keyed by (jwks_url, lifespan) so JWKS keys stay
# cached across requests while remaining safe under Django override_settings in tests.
_jwk_clients: dict[tuple[str, int], PyJWKClient] = {}


@dataclass(frozen=True)
class KeycloakPrincipal:
    """Stateless authenticated principal derived from a verified Keycloak JWT."""

    sub: str
    username: str = ""
    email: str = ""
    name: str = ""
    roles: frozenset[str] = frozenset()

    @property
    def is_authenticated(self) -> bool:
        return True

    @property
    def is_anonymous(self) -> bool:
        return False

    @property
    def is_active(self) -> bool:
        return True

    def __str__(self) -> str:
        return self.username or self.email or self.sub


def _get_nested(mapping: dict[str, Any], dotted_path: str) -> Any:
    current: Any = mapping
    for part in dotted_path.split("."):
        if not isinstance(current, dict) or part not in current:
            return None
        current = current[part]
    return current


def extract_roles(
    claims: dict[str, Any],
    role_claims: Iterable[str],
    client_id: Optional[str] = None,
) -> frozenset[str]:
    """Extract role/group strings from configured dotted JWT claim paths."""
    roles: set[str] = set()
    for raw_path in role_claims:
        if "{client_id}" in raw_path:
            if not client_id:
                continue
            path = raw_path.format(client_id=client_id)
        else:
            path = raw_path
        value = _get_nested(claims, path)
        if isinstance(value, (list, tuple, set)):
            for item in value:
                if isinstance(item, str) and item:
                    # Strip leading slash if Keycloak groups claim uses full paths (e.g. "/researchers")
                    roles.add(item.lstrip("/"))
    return frozenset(roles)


def get_jwks_url() -> str:
    jwks_url = getattr(settings, "KEYCLOAK_JWKS_URL", "") or ""
    if jwks_url:
        return jwks_url
    issuer = (getattr(settings, "KEYCLOAK_ISSUER", "") or "").rstrip("/")
    if not issuer:
        return ""
    return f"{issuer}/protocol/openid-connect/certs"


def get_jwk_client(jwks_url: str, lifespan: int) -> PyJWKClient:
    key = (jwks_url, lifespan)
    client = _jwk_clients.get(key)
    if client is None:
        client = PyJWKClient(jwks_url, cache_jwk_set=True, lifespan=lifespan)
        _jwk_clients[key] = client
    return client


class KeycloakJWTAuthentication(BaseAuthentication):
    """DRF authentication backend validating Keycloak Bearer JWTs via JWKS."""

    keyword = "bearer"

    def authenticate_header(self, request) -> str:
        return 'Bearer realm="seamap"'

    def authenticate(self, request):
        auth = get_authorization_header(request).split()
        if not auth or auth[0].lower() != self.keyword.encode():
            return None

        if not getattr(settings, "KEYCLOAK_ENABLED", False):
            return None

        if len(auth) == 1:
            raise AuthenticationFailed("Invalid Authorization header. No credentials provided.")
        if len(auth) > 2:
            raise AuthenticationFailed("Invalid Authorization header. Token string should not contain spaces.")

        try:
            token = auth[1].decode("utf-8")
        except UnicodeError as exc:
            raise AuthenticationFailed("Invalid Authorization header. Token contains invalid characters.") from exc

        claims = self._decode_token(token)
        client_id = getattr(settings, "KEYCLOAK_CLIENT_ID", "") or ""
        role_claims = getattr(
            settings,
            "KEYCLOAK_ROLE_CLAIMS",
            ("realm_access.roles", "resource_access.{client_id}.roles", "groups"),
        )
        roles = extract_roles(claims, role_claims, client_id=client_id)

        principal = KeycloakPrincipal(
            sub=str(claims.get("sub", "")),
            username=str(claims.get("preferred_username", "")),
            email=str(claims.get("email", "")),
            name=str(claims.get("name", "")),
            roles=roles,
        )
        return (principal, claims)

    def _decode_token(self, token: str) -> dict[str, Any]:
        issuer = (getattr(settings, "KEYCLOAK_ISSUER", "") or "").rstrip("/")
        jwks_url = get_jwks_url()
        if not issuer or not jwks_url:
            raise AuthenticationFailed("Keycloak authentication is misconfigured on the server.")

        lifespan = int(getattr(settings, "KEYCLOAK_JWKS_CACHE_SECONDS", 3600))
        audience = getattr(settings, "KEYCLOAK_AUDIENCE", None)
        algorithms = list(getattr(settings, "KEYCLOAK_ALGORITHMS", ("RS256",)))

        try:
            jwk_client = get_jwk_client(jwks_url, lifespan)
            signing_key = jwk_client.get_signing_key_from_jwt(token)
            decode_options = {"verify_aud": bool(audience)}
            kwargs: dict[str, Any] = {
                "algorithms": algorithms,
                "issuer": issuer,
                "options": decode_options,
            }
            if audience:
                kwargs["audience"] = audience
            return jwt.decode(token, signing_key.key, **kwargs)
        except jwt.ExpiredSignatureError as exc:
            raise AuthenticationFailed("Token has expired.") from exc
        except jwt.InvalidTokenError as exc:
            raise AuthenticationFailed(f"Invalid token: {exc}") from exc
        except Exception as exc:
            raise AuthenticationFailed("Unable to verify authentication token.") from exc
