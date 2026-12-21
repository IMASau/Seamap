# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
import importlib
import logging

from django.conf import settings
from rest_framework import serializers

import catalogue.models as models

logger = logging.getLogger(__name__)


class OrganisationSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.Organisation
        fields = ('id', 'name', 'logo', 'sort_key')


class ClassificationSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.DataClassification
        fields = ('id', 'name', 'sort_key', 'summary')


class HabitatSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.HabitatDescriptor
        fields = ('name', 'title', 'colour')


class BaseLayerSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.BaseLayer
        fields = '__all__'


class LayerSerializer(serializers.ModelSerializer):
    category = serializers.SerializerMethodField()
    server_type = serializers.SerializerMethodField()
    data_classification = serializers.SerializerMethodField()
    organisation = serializers.SerializerMethodField()
    bounding_box = serializers.SerializerMethodField()
    is_restricted = serializers.SerializerMethodField()

    def get_is_restricted(self, obj):
        return len(obj.allowed_roles.all()) > 0

    def get_category(self, obj):
        return obj.category.name

    def get_server_type(self, obj):
        return obj.server_type.name

    def get_data_classification(self, obj):
        return getattr(obj.data_classification, 'name', None)

    def get_organisation(self, obj):
        return getattr(obj.organisation, 'name', None)

    def get_bounding_box(self, obj):
        # Allow customisation (currently only employed by Seamap-Antarctica)
        if bbox_fn := getattr(settings, "BBOX_SERIALIZER", None):
            module_name, fn_name = bbox_fn.rsplit('.', 1)
            try:
                plugin_module = importlib.import_module(module_name)
                plugin_fn = getattr(plugin_module, fn_name)
                return plugin_fn(obj)
            except ModuleNotFoundError:
                logger.error(f"Error trying to import bbox path {bbox_fn}", exc_info=True)
                raise

        # Default:
        return {"west": obj.minx, "south": obj.miny, "east": obj.maxx, "north": obj.maxy}

    class Meta:
        model = models.Layer
        exclude = ('minx', 'miny', 'maxx', 'maxy', 'sort_key', 'regenerate_preview', 'allowed_roles')


class BaseLayerGroupSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.BaseLayerGroup
        fields = '__all__'


class SaveStateSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.SaveState
        fields = '__all__'

class CategorySerializer(serializers.ModelSerializer):
    class Meta:
        model = models.Category
        fields = '__all__'

class KeyedLayerSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.KeyedLayer
        fields = ('keyword', 'layer', 'sort_key', 'description')

class RichLayerAlternateViewSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.RichLayerAlternateView
        exclude = ('id', 'richlayer',)

class RichLayerTimelineSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.RichLayerTimeline
        exclude = ('id', 'richlayer',)

class RichLayerSideBySideViewSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.RichLayerSideBySideView
        exclude = ('id', 'richlayer',)

class RichLayerControlSerializer(serializers.ModelSerializer):
    default_value = serializers.SerializerMethodField()
    
    def get_default_value(self, obj):
        try: 
            if obj.default_value and obj.data_type == 'number':
                return float(obj.default_value)
            return obj.default_value
        except ValueError:
            return obj.default_value
    
    class Meta:
        model = models.RichLayerControl
        exclude = ('id', 'richlayer',)

class RichLayerSerializer(serializers.ModelSerializer):
    alternate_views = RichLayerAlternateViewSerializer(many=True, read_only=True)
    timeline = RichLayerTimelineSerializer(many=True, read_only=True)
    side_by_side_views =RichLayerSideBySideViewSerializer(many=True, read_only=True)
    controls = RichLayerControlSerializer(many=True, read_only=True)

    class Meta:
        model = models.RichLayer
        fields = '__all__'

class RegionReportSerializer(serializers.ModelSerializer):
    bounding_box = serializers.SerializerMethodField()

    def get_bounding_box(self, obj):
        return {
            'west': float(obj.minx),
            'south': float(obj.miny),
            'east': float(obj.maxx),
            'north': float(obj.maxy)
        }

    class Meta:
        model = models.RegionReport
        exclude = ('id','minx', 'miny', 'maxx', 'maxy',)

class PressureSerializer(serializers.ModelSerializer):
    label = serializers.SerializerMethodField()

    def get_label(self, obj):
        return obj.layer.name
    class Meta:
        model = models.Pressure
        exclude = ('region_report',)


class DynamicPillLayerSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.DynamicPillLayer
        fields = ('layer', 'metadata')

class DynamicPillSerializer(serializers.ModelSerializer):
    region_control = serializers.SerializerMethodField()
    layers = serializers.SerializerMethodField()

    def get_region_control(self, obj):
        return {
            'cql_property': obj.region_control_cql_property,
            'label': obj.region_control_label,
            'data_type': obj.region_control_data_type,
            'controller_type': obj.region_control_controller_type,
            'icon': obj.region_control_icon,
            'tooltip': obj.region_control_tooltip,
            'default_value': obj.region_control_default_value,
        }
    
    def get_layers(self, obj):
        qs = models.DynamicPillLayer.objects.filter(dynamic_pill=obj)
        visible_layer_ids = self.context.get('visible_layer_ids')
        if visible_layer_ids is not None:
            qs = qs.filter(layer_id__in=visible_layer_ids)
        return DynamicPillLayerSerializer(qs, many=True).data

    class Meta:
        model = models.DynamicPill
        exclude = ('region_control_cql_property', 'region_control_label', 'region_control_data_type', 'region_control_controller_type', 'region_control_icon', 'region_control_tooltip', 'region_control_default_value',)


# Not really catalogue viewsets - are they better put somewhere else (e.g. sql app?)
class SquidleAnnotationsDataSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.SquidleAnnotationsDataView
        exclude = ('id',)


# SQL Views

class AmpDepthZonesSerializer(serializers.ModelSerializer):
    class Meta:
        model = models.AmpDepthZones
        fields = '__all__'


class PersonaSerializer(serializers.ModelSerializer):
    is_public = serializers.SerializerMethodField()
    default_map_state = serializers.SerializerMethodField()

    def get_is_public(self, obj):
        return len(obj.required_roles.all()) == 0

    def get_default_map_state(self, obj):
        permitted_ids = self.context.get('permitted_layer_ids')
        default_layers = obj.default_layers.all()
        if permitted_ids is not None:
            layer_ids = [layer.id for layer in default_layers if layer.id in permitted_ids]
        else:
            layer_ids = [layer.id for layer in default_layers]

        center = None
        if obj.default_center_lat is not None and obj.default_center_lng is not None:
            center = [obj.default_center_lat, obj.default_center_lng]

        return {
            'save_state_hash': obj.default_save_state.hashstate if obj.default_save_state else None,
            'layer_ids': layer_ids,
            'base_layer_id': obj.default_base_layer_id,
            'center': center,
            'zoom': obj.default_zoom,
        }

    class Meta:
        model = models.Persona
        fields = (
            'slug',
            'name',
            'description',
            'icon',
            'is_default',
            'is_public',
            'default_map_state',
            'ui_preset',
            'ui_overrides',
        )
