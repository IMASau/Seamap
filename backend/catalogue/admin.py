# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from django import forms
from django.contrib import admin, messages
import catalogue.models as models

admin.site.register(models.Category)
admin.site.register(models.DataClassification)
admin.site.register(models.ServerType)
admin.site.register(models.Organisation)
admin.site.register(models.HabitatDescriptor)
admin.site.register(models.BaseLayerGroup)
admin.site.register(models.BaseLayer)

class AccessRoleAdmin(admin.ModelAdmin):
    list_display = ('name', 'description')
    search_fields = ('name', 'description')
admin.site.register(models.AccessRole, AccessRoleAdmin)

class LayerAdmin(admin.ModelAdmin):
    search_fields = ('name',)
    filter_horizontal = ('allowed_roles',)
admin.site.register(models.Layer, LayerAdmin)

class SaveStateAdmin(admin.ModelAdmin):
    readonly_fields = ('time_created',)
admin.site.register(models.SaveState, SaveStateAdmin)

class KeyedLayerAdmin(admin.ModelAdmin):
    autocomplete_fields = ('layer',)
admin.site.register(models.KeyedLayer, KeyedLayerAdmin)

class RichLayerAlternateViewInline(admin.TabularInline):
    autocomplete_fields = ('layer',)
    model = models.RichLayerAlternateView
    fk_name = 'richlayer'
    extra = 0

class RichLayerTimelineInline(admin.TabularInline):
    autocomplete_fields = ('layer',)
    model = models.RichLayerTimeline
    fk_name = 'richlayer'
    extra = 0

class RichLayerSideBySideViewInline(admin.TabularInline):
    autocomplete_fields = ('layer',)
    model = models.RichLayerSideBySideView
    fk_name = 'richlayer'
    extra = 0

class RichLayerControlInline(admin.TabularInline):
    model = models.RichLayerControl
    fk_name = 'richlayer'
    extra = 0

class RichLayerAdmin(admin.ModelAdmin):
    def get_queryset(self, request):
        return super(RichLayerAdmin, self).get_queryset(request) \
            .select_related('layer')

    inlines = (RichLayerAlternateViewInline, RichLayerTimelineInline, RichLayerSideBySideViewInline, RichLayerControlInline,)
    autocomplete_fields = ('layer',)
admin.site.register(models.RichLayer, RichLayerAdmin)

class PressureAdminInline(admin.TabularInline):
    autocomplete_fields = ('layer',)
    model = models.Pressure
    extra = 0

class RegionReportAdmin(admin.ModelAdmin):
    inlines = (PressureAdminInline,)
    fields = (
        'network',
        'park',
        ('habitat_state','bathymetry_state','habitat_observations_state',),
        'state_summary',
        'slug',
        ('minx','maxx','miny','maxy',),
    )
admin.site.register(models.RegionReport, RegionReportAdmin)


class DynamicPillForm(forms.ModelForm):
    class Meta:
        labels = {
            'region_control_cql_property': 'CQL Property',
            'region_control_label': 'Label',
            'region_control_data_type': 'Data Type',
            'region_control_controller_type': 'Controller Type',
            'region_control_icon': 'Icon',
            'region_control_tooltip': 'Tooltip',
            'region_control_default_value': 'Default Value',
        }

class DynamicPillLayerInline(admin.TabularInline):
    model = models.DynamicPill.layers.through
    autocomplete_fields = ('layer',)
    extra = 0

class DynamicPillAdmin(admin.ModelAdmin):
    form = DynamicPillForm
    fieldsets = [
        (
            None,
            {
                'fields': ['text','icon','tooltip', 'url']
            }
        ),
        (
            "Region Control",
            {
                'fields': ['region_control_cql_property','region_control_label','region_control_data_type','region_control_controller_type','region_control_icon','region_control_tooltip','region_control_default_value']
            },
        ),
    ]
    inlines = (DynamicPillLayerInline,)
admin.site.register(models.DynamicPill, DynamicPillAdmin)


class SquidleAnnotationsDataAdmin(admin.ModelAdmin):
    readonly_fields = ('last_modified',)
    ordering = ('-last_modified',)
    list_display = ('network', 'park', 'depth_zone', 'highlights',)
admin.site.register(models.SquidleAnnotationsData, SquidleAnnotationsDataAdmin)


class PersonaAdminForm(forms.ModelForm):
    class Meta:
        model = models.Persona
        fields = '__all__'

    def clean(self):
        cleaned_data = super().clean()
        is_default = cleaned_data.get('is_default')
        required_roles = cleaned_data.get('required_roles')

        if is_default and required_roles and required_roles.exists():
            self.add_error(
                'is_default',
                "The default persona must be public (leave required_roles empty).",
            )

        if is_default:
            qs = models.Persona.objects.filter(is_default=True)
            if self.instance.pk:
                qs = qs.exclude(pk=self.instance.pk)
            if qs.exists():
                self.add_error(
                    'is_default',
                    f"Another persona ({qs.first().name}) is already set as the default.",
                )

        return cleaned_data


class PersonaAdmin(admin.ModelAdmin):
    form = PersonaAdminForm
    list_display = (
        'name',
        'slug',
        'is_active',
        'is_default',
        'is_public_display',
        'include_all_permitted_layers',
        'sort_key',
    )
    list_filter = ('is_active', 'is_default', 'include_all_permitted_layers')
    search_fields = ('name', 'slug', 'description')
    prepopulated_fields = {'slug': ('name',)}
    filter_horizontal = (
        'required_roles',
        'categories',
        'layers',
        'excluded_layers',
        'default_layers',
    )
    fieldsets = (
        (None, {
            'fields': ('name', 'slug', 'description', 'icon', 'sort_key', 'is_active', 'is_default'),
        }),
        ('Access Control', {
            'fields': ('required_roles',),
            'description': 'Leave empty for a public persona. Otherwise, users must hold at least one selected Keycloak role.',
        }),
        ('Catalogue Curation', {
            'fields': ('include_all_permitted_layers', 'categories', 'layers', 'excluded_layers'),
        }),
        ('Default Map State', {
            'fields': (
                'default_save_state',
                'default_layers',
                'default_base_layer',
                ('default_center_lat', 'default_center_lng', 'default_zoom'),
            ),
        }),
        ('UI Overrides', {
            'fields': ('ui_preset', 'ui_overrides'),
            'classes': ('collapse',),
        }),
    )

    @admin.display(boolean=True, description='Public')
    def is_public_display(self, obj):
        return obj.is_public

    def save_related(self, request, form, formsets, change):
        super().save_related(request, form, formsets, change)
        persona = form.instance
        if persona.is_public:
            restricted_curated = persona.layers.filter(allowed_roles__isnull=False).distinct()
            if restricted_curated.exists():
                names = ', '.join(restricted_curated.values_list('name', flat=True)[:5])
                messages.warning(
                    request,
                    f"This public persona references restricted layer(s) ({names}). "
                    "Anonymous users will not see them until signed in with an allowed role.",
                )

admin.site.register(models.Persona, PersonaAdmin)
