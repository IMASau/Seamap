# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
import catalogue.models as models
import catalogue.serializers as serializers
from catalogue import visibility

from django.core.cache import cache
from django.db.models import Prefetch, Value
from django.db.models.functions import Coalesce
from rest_framework import viewsets
from rest_framework.response import Response


class OrganisationViewset(viewsets.ReadOnlyModelViewSet):
    queryset = models.Organisation.objects.all()
    serializer_class = serializers.OrganisationSerializer


class ClassificationViewset(viewsets.ReadOnlyModelViewSet):
    queryset = models.DataClassification.objects.all()
    serializer_class = serializers.ClassificationSerializer


class DescriptorViewset(viewsets.ReadOnlyModelViewSet):
    queryset = models.HabitatDescriptor.objects.all()
    serializer_class = serializers.HabitatSerializer


class PersonaViewset(viewsets.ReadOnlyModelViewSet):
    serializer_class = serializers.PersonaSerializer
    lookup_field = 'slug'

    def get_queryset(self):
        roles = visibility.get_request_roles(self.request)
        return (
            visibility.permitted_personas(roles)
            .select_related('default_save_state', 'default_base_layer')
            .prefetch_related('required_roles', 'default_layers')
            .annotate(sort_key_null=Coalesce('sort_key', Value('zzzzzzzz')))
            .order_by('sort_key_null', 'name')
        )

    def get_serializer_context(self):
        ctx = super().get_serializer_context()
        roles = visibility.get_request_roles(self.request)
        ctx['permitted_layer_ids'] = set(
            visibility.permitted_layers(roles).values_list('id', flat=True)
        )
        return ctx


class LayerViewset(viewsets.ReadOnlyModelViewSet):
    queryset = (
        models.Layer.objects.all()
        .prefetch_related('category', 'data_classification', 'organisation', 'server_type', 'allowed_roles')
        .annotate(sort_key_null=Coalesce('sort_key', Value('zzzzzzzz')))
        .order_by('sort_key_null', 'name')
    )
    serializer_class = serializers.LayerSerializer

    def get_queryset(self):
        roles = visibility.get_request_roles(self.request)
        persona = visibility.resolve_persona(self.request)
        return (
            visibility.visible_layers(roles, persona, queryset=models.Layer.objects.all())
            .prefetch_related('category', 'data_classification', 'organisation', 'server_type', 'allowed_roles')
            .annotate(sort_key_null=Coalesce('sort_key', Value('zzzzzzzz')))
            .order_by('sort_key_null', 'name')
        )

    def list(self, request, *args, **kwargs):
        """
        Cache layer list responses keyed by (cache generation, persona, roles)
        so DatabaseCache invalidates cleanly when Layer, Persona, or AccessRole changes.
        """
        roles = visibility.get_request_roles(request)
        persona = visibility.resolve_persona(request)
        cache_key = visibility.layer_list_cache_key("layer_list", persona, roles)

        data = cache.get(cache_key)
        if data is not None:
            return Response(data)

        response = super().list(request, *args, **kwargs)
        cache.set(cache_key, response.data, timeout=None)
        return response


class BaseLayerViewset(viewsets.ReadOnlyModelViewSet):
    queryset = models.BaseLayer.objects.all()
    serializer_class = serializers.BaseLayerSerializer


class BaseLayerGroupViewset(viewsets.ReadOnlyModelViewSet):
    queryset = models.BaseLayerGroup.objects.all()
    serializer_class = serializers.BaseLayerGroupSerializer


class CategoryViewset(viewsets.ReadOnlyModelViewSet):
    queryset = models.Category.objects.all()
    serializer_class = serializers.CategorySerializer

    def get_queryset(self):
        roles = visibility.get_request_roles(self.request)
        persona = visibility.resolve_persona(self.request)
        if persona is None:
            return models.Category.objects.all()
        visible_cat_ids = visibility.visible_layers(roles, persona).values_list('category_id', flat=True).distinct()
        return models.Category.objects.filter(id__in=visible_cat_ids)


class KeyedLayerViewset(viewsets.ReadOnlyModelViewSet):
    queryset = models.KeyedLayer.objects.all()
    serializer_class = serializers.KeyedLayerSerializer

    def get_queryset(self):
        roles = visibility.get_request_roles(self.request)
        persona = visibility.resolve_persona(self.request)
        visible_ids = visibility.visible_layers(roles, persona).values_list('id', flat=True)
        return models.KeyedLayer.objects.filter(layer_id__in=visible_ids)


class RichLayerViewset(viewsets.ReadOnlyModelViewSet):
    queryset = models.RichLayer.objects.all()
    serializer_class = serializers.RichLayerSerializer

    def get_queryset(self):
        roles = visibility.get_request_roles(self.request)
        persona = visibility.resolve_persona(self.request)
        visible_ids = list(visibility.visible_layers(roles, persona).values_list('id', flat=True))
        return models.RichLayer.objects.filter(layer_id__in=visible_ids).prefetch_related(
            Prefetch(
                'alternate_views',
                queryset=models.RichLayerAlternateView.objects.filter(layer_id__in=visible_ids)
                .annotate(sort_key_null=Coalesce('sort_key', Value('zzzzzzzz')))
                .order_by('sort_key_null'),
            ),
            Prefetch(
                'timeline',
                queryset=models.RichLayerTimeline.objects.filter(layer_id__in=visible_ids).order_by('value'),
            ),
            Prefetch(
                'side_by_side_views',
                queryset=models.RichLayerSideBySideView.objects.filter(layer_id__in=visible_ids)
                .annotate(sort_key_null=Coalesce('sort_key', Value('zzzzzzzz')))
                .order_by('sort_key_null'),
            ),
            'controls',
        )


class RegionReportViewset(viewsets.ReadOnlyModelViewSet):
    queryset = models.RegionReport.objects.all()
    serializer_class = serializers.RegionReportSerializer


class DynamicPillViewset(viewsets.ReadOnlyModelViewSet):
    queryset = models.DynamicPill.objects.all()
    serializer_class = serializers.DynamicPillSerializer

    def _visible_layer_ids(self):
        if not hasattr(self, '_cached_visible_layer_ids'):
            roles = visibility.get_request_roles(self.request)
            persona = visibility.resolve_persona(self.request)
            self._cached_visible_layer_ids = list(
                visibility.visible_layers(roles, persona).values_list('id', flat=True)
            )
        return self._cached_visible_layer_ids

    def get_queryset(self):
        visible_ids = self._visible_layer_ids()
        return (
            models.DynamicPill.objects.filter(layers__id__in=visible_ids)
            .prefetch_related('layers')
            .distinct()
        )

    def get_serializer_context(self):
        ctx = super().get_serializer_context()
        ctx['visible_layer_ids'] = self._visible_layer_ids()
        return ctx
