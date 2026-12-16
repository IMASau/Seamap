# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from __future__ import annotations

import hashlib
from typing import Optional

from django.core.cache import cache
from django.db.models import Q, QuerySet
from rest_framework.exceptions import NotAuthenticated, NotFound, PermissionDenied

from catalogue.models import Layer, Persona

CATALOGUE_CACHE_GEN_KEY = "catalogue_cache_gen"


def get_catalogue_cache_generation() -> int:
    gen = cache.get(CATALOGUE_CACHE_GEN_KEY)
    if gen is None:
        cache.add(CATALOGUE_CACHE_GEN_KEY, 1, timeout=None)
        gen = cache.get(CATALOGUE_CACHE_GEN_KEY, 1)
    return int(gen)


def bump_catalogue_cache_generation() -> int:
    """Increment the generation counter so all role/persona cache variants invalidate cleanly on DatabaseCache."""
    if cache.add(CATALOGUE_CACHE_GEN_KEY, 2, timeout=None):
        return 2
    try:
        return int(cache.incr(CATALOGUE_CACHE_GEN_KEY))
    except ValueError:
        cache.set(CATALOGUE_CACHE_GEN_KEY, 2, timeout=None)
        return 2


def layer_list_cache_key(prefix: str, persona: Optional[Persona], roles: frozenset[str]) -> str:
    gen = get_catalogue_cache_generation()
    persona_part = persona.slug if persona is not None else "none"
    if roles:
        role_digest = hashlib.sha256(",".join(sorted(roles)).encode("utf-8")).hexdigest()[:16]
    else:
        role_digest = "anon"
    return f"{prefix}:g{gen}:{persona_part}:{role_digest}"


def get_request_roles(request) -> frozenset[str]:
    user = getattr(request, "user", None)
    roles = getattr(user, "roles", None)
    if isinstance(roles, frozenset):
        return roles
    if roles:
        return frozenset(roles)
    return frozenset()


def is_request_authenticated(request) -> bool:
    user = getattr(request, "user", None)
    return bool(getattr(user, "is_authenticated", False))


def permitted_personas(roles: frozenset[str]) -> QuerySet[Persona]:
    """Return active personas accessible to a caller holding `roles`."""
    return (
        Persona.objects.filter(is_active=True)
        .filter(Q(required_roles__isnull=True) | Q(required_roles__name__in=roles))
        .distinct()
    )


def resolve_persona(request) -> Optional[Persona]:
    """Resolve the active Persona from `?persona=<slug>` or fall back to the default public persona.

    Raises:
        NotFound (404): unknown or inactive persona slug
        NotAuthenticated (401): anonymous caller requesting a role-gated persona
        PermissionDenied (403): authenticated caller lacking the persona's required roles
    """
    query_params = getattr(request, "query_params", None)
    if query_params is None:
        query_params = getattr(request, "GET", {})
    slug = query_params.get("persona")
    roles = get_request_roles(request)

    if slug:
        persona = Persona.objects.filter(slug=slug, is_active=True).first()
        if persona is None:
            raise NotFound(f"Persona '{slug}' not found.")
        if persona.required_roles.exists() and not persona.required_roles.filter(name__in=roles).exists():
            if is_request_authenticated(request):
                raise PermissionDenied("You do not have permission to access this persona.")
            raise NotAuthenticated("Authentication required to access this persona.")
        return persona

    return Persona.objects.filter(
        is_active=True,
        is_default=True,
        required_roles__isnull=True,
    ).first()


def permitted_layers(roles: frozenset[str], queryset: Optional[QuerySet[Layer]] = None) -> QuerySet[Layer]:
    """Security filter: return layers permitted for a caller holding `roles`."""
    qs = queryset if queryset is not None else Layer.objects.all()
    return qs.filter(Q(allowed_roles__isnull=True) | Q(allowed_roles__name__in=roles)).distinct()


def visible_layers(
    roles: frozenset[str],
    persona: Optional[Persona],
    queryset: Optional[QuerySet[Layer]] = None,
) -> QuerySet[Layer]:
    """Security + persona curation filter: permitted layers further narrowed by `persona`."""
    qs = permitted_layers(roles, queryset=queryset)
    if persona is None:
        return qs

    if not persona.include_all_permitted_layers:
        cat_ids = list(persona.categories.values_list("id", flat=True))
        layer_ids = list(persona.layers.values_list("id", flat=True))
        qs = qs.filter(Q(category_id__in=cat_ids) | Q(id__in=layer_ids))

    excluded_ids = list(persona.excluded_layers.values_list("id", flat=True))
    if excluded_ids:
        qs = qs.exclude(id__in=excluded_ids)

    return qs.distinct()
