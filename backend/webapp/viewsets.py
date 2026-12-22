# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from . import models
from django.conf import settings
from django.views.decorators.cache import cache_page
from rest_framework.decorators import action, api_view
from rest_framework.response import Response
from rest_framework.request import Request


@action(methods=['GET'], detail=False)
@cache_page(60 * 15)
@api_view()
def site_configuration(request: Request):
    return Response(
        {site_configuration.keyword: site_configuration.value
        for site_configuration
        in models.SiteConfiguration.objects.all()}
    )


@api_view(['GET'])
def auth_config(request: Request):
    """Public OIDC configuration for the frontend SPA (runtime environment-driven)."""
    enabled = bool(getattr(settings, 'OIDC_ENABLED', False))
    payload = {
        'enabled': enabled,
        'authority': (getattr(settings, 'OIDC_ISSUER', '') or '').rstrip('/') if enabled else '',
        'client_id': (getattr(settings, 'OIDC_CLIENT_ID', '') or '') if enabled else '',
        'scope': (getattr(settings, 'OIDC_SCOPES', 'openid profile email') or 'openid profile email') if enabled else '',
    }
    audience = getattr(settings, 'OIDC_AUDIENCE', None)
    if enabled and audience:
        payload['audience'] = audience
    return Response(payload)
