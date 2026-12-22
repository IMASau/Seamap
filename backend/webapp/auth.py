# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from __future__ import annotations

import time
from dataclasses import dataclass
from typing import Any, Iterable, Optional

import jwt
import requests
from django.conf import settings
from jwt import PyJWKClient
from rest_framework.authentication import BaseAuthentication, get_authorization_header
from rest_framework.exceptions import AuthenticationFailed

# Cache PyJWKClient instances keyed by (jwks_url, lifespan) and discovered jwks_uri
# keyed by issuer -> (jwks_uri, expires_at), keeping overrides in tests isolated.
_jwk_clients: dict[tuple[str, int], PyJWKClient] = {}
_discovered_jwks_uris: dict[str, tuple[str, float]] = {}

DEFAULT_ROLE_CLAIMS = (
    "roles",
    "realm_access.roles",
    "resource_access.{client_id}.roles",
    "groups",
)


@dataclass(frozen=True)
class OIDCPrincipal:
    """Stateless authenticated principal derived from a verified OIDC Bearer JWT."""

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


def _get_claim(mapping: dict[str, Any], claim_path: str) -> Any:
    """Resolve either a literal top-level claim key (including URL-namespaced keys
    with dots like Auth0's 'https://seamap.org/roles') or a dotted nested path
    (like 'realm_access.roles')."""
    if claim_path in mapping:
        return mapping[claim_path]
    current: Any = mapping
    for part in claim_path.split("."):
        if not isinstance(current, dict) or part not in current:
            return None
        current = current[part]
    return current


def extract_roles(
    claims: dict[str, Any],
    role_claims: Iterable[str],
    client_id: Optional[str] = None,
) -> frozenset[str]:
    """Extract role/group strings from configured OIDC JWT claim paths."""
    roles: set[str] = set()
    for raw_path in role_claims:
        if "{client_id}" in raw_path:
            if not client_id:
                continue
            path = raw_path.format(client_id=client_id)
        else:
            path = raw_path
        value = _get_claim(claims, path)
        if isinstance(value, (list, tuple, set)):
            for item in value:
                if isinstance(item, str) and item:
                    # Strip leading slash if group claims use full paths (e.g. "/researchers")
                    roles.add(item.lstrip("/"))
    return frozenset(roles)


def discover_jwks_url(issuer: str, lifespan: int) -> str:
    """Discover `jwks_uri` from `{issuer}/.well-known/openid-configuration` (cached)."""
    now = time.monotonic()
    cached = _discovered_jwks_uris.get(issuer)
    if cached is not None and cached[1] > now:
        return cached[0]

    discovery_url = f"{issuer.rstrip('/')}/.well-known/openid-configuration"
    resp = requests.get(discovery_url, timeout=10)
    resp.raise_for_status()
    jwks_uri = resp.json().get("jwks_uri") or ""
    if not jwks_uri:
        raise ValueError(f"OIDC discovery document at {discovery_url} has no jwks_uri")

    _discovered_jwks_uris[issuer] = (jwks_uri, now + max(lifespan, 60))
    return jwks_uri


def get_jwks_url(lifespan: int = 3600) -> str:
    explicit = getattr(settings, "OIDC_JWKS_URL", "") or ""
    if explicit:
        return explicit
    issuer = (getattr(settings, "OIDC_ISSUER", "") or "").rstrip("/")
    if not issuer:
        return ""
    return discover_jwks_url(issuer, lifespan)


def get_jwk_client(jwks_url: str, lifespan: int) -> PyJWKClient:
    key = (jwks_url, lifespan)
    client = _jwk_clients.get(key)
    if client is None:
        client = PyJWKClient(jwks_url, cache_jwk_set=True, lifespan=lifespan)
        _jwk_clients[key] = client
    return client


class OIDCJWTAuthentication(BaseAuthentication):
    """Provider-agnostic DRF authentication backend validating OIDC Bearer JWTs via JWKS."""

    keyword = "bearer"

    def authenticate_header(self, request) -> str:
        return 'Bearer realm="seamap"'

    def authenticate(self, request):
        auth = get_authorization_header(request).split()
        if not auth or auth[0].lower() != self.keyword.encode():
            return None

        if not getattr(settings, "OIDC_ENABLED", False):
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
        client_id = getattr(settings, "OIDC_CLIENT_ID", "") or ""
        role_claims = getattr(settings, "OIDC_ROLE_CLAIMS", DEFAULT_ROLE_CLAIMS)
        roles = extract_roles(claims, role_claims, client_id=client_id)

        principal = OIDCPrincipal(
            sub=str(claims.get("sub", "")),
            username=str(
                claims.get("preferred_username")
                or claims.get("upn")
                or claims.get("email")
                or claims.get("sub", "")
            ),
            email=str(claims.get("email", "")),
            name=str(claims.get("name", "")),
            roles=roles,
        )
        return (principal, claims)

    def _decode_token(self, token: str) -> dict[str, Any]:
        issuer = (getattr(settings, "OIDC_ISSUER", "") or "").rstrip("/")
        if not issuer:
            raise AuthenticationFailed("OIDC authentication is misconfigured on the server.")

        lifespan = int(getattr(settings, "OIDC_JWKS_CACHE_SECONDS", 3600))
        audience = getattr(settings, "OIDC_AUDIENCE", None)
        algorithms = list(getattr(settings, "OIDC_ALGORITHMS", ("RS256",)))

        try:
            jwks_url = get_jwks_url(lifespan=lifespan)
            if not jwks_url:
                raise AuthenticationFailed("OIDC JWKS endpoint could not be resolved.")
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
        except AuthenticationFailed:
            raise
        except jwt.ExpiredSignatureError as exc:
            raise AuthenticationFailed("Token has expired.") from exc
        except jwt.InvalidTokenError as exc:
            raise AuthenticationFailed(f"Invalid token: {exc}") from exc
        except Exception as exc:
            raise AuthenticationFailed("Unable to verify authentication token.") from exc
