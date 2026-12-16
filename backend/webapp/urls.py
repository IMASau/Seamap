# Seamap: view and interact with Australian coastal habitat data
# Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
# Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
from importlib import import_module
from importlib.util import find_spec

from django.apps import apps
from django.conf import settings
from django.conf.urls.static import static
from django.contrib import admin
from django.urls import include, path, re_path
from rest_framework.routers import DefaultRouter

import carbonabatementsidebar.views
import carbonabatementsidebar.viewsets
import habitat.viewsets as habitat_viewsets
import webapp.viewsets
from catalogue import views, viewsets

router = DefaultRouter()
router.register(r'classifications', viewsets.ClassificationViewset)
router.register(r'baselayers', viewsets.BaseLayerViewset)
router.register(r'layers', viewsets.LayerViewset)
router.register(r'organisations', viewsets.OrganisationViewset)
router.register(r'descriptors', viewsets.DescriptorViewset)
router.register(r'baselayergroups', viewsets.BaseLayerGroupViewset)
router.register(r'categories', viewsets.CategoryViewset)
router.register(r'keyedlayers', viewsets.KeyedLayerViewset)
router.register(r'richlayers', viewsets.RichLayerViewset)
router.register(r'regionreports', viewsets.RegionReportViewset)
router.register(r'dynamicpills', viewsets.DynamicPillViewset)
router.register(r'personas', viewsets.PersonaViewset, basename='persona')

urlpatterns = [
    path('tinymce/', include('tinymce.urls')),
    re_path(r'^api/habitat/transect', habitat_viewsets.transect),
    re_path(r'^api/habitat/regions', habitat_viewsets.regions, name='habitat-regions'),
    re_path(r'^api/habitat/subset', habitat_viewsets.subset),
    re_path(r'^api/habitat/ampboundaries', habitat_viewsets.amp_boundaries),
    re_path(r'^api/habitat/imcraboundaries', habitat_viewsets.imcra_boundaries),
    re_path(r'^api/habitat/meowboundaries', habitat_viewsets.meow_boundaries),
    re_path(r'^api/habitat/habitatstatistics', habitat_viewsets.habitat_statistics),
    re_path(r'^api/habitat/bathymetrystatistics', habitat_viewsets.bathymetry_statistics),
    re_path(r'^api/habitat/habitatobservations', habitat_viewsets.habitat_observations),
    re_path(r'^api/habitat/regionreportdata', habitat_viewsets.region_report_data),
    re_path(r'^api/habitat/datainregion', habitat_viewsets.data_in_region),
    re_path(r'^api/habitat/cqlfiltervalues', habitat_viewsets.cql_filter_values),
    re_path(r'^api/habitat/dynamicpillregioncontrolvalues', habitat_viewsets.dynamic_pill_region_control_values),
    re_path(r'^api/layerlegend/(?P<layer_id>[^/.]+)', habitat_viewsets.layer_legend, name='layer_legend'),
    re_path(r'^api/siteconfiguration', webapp.viewsets.site_configuration, name='site_configuration'),
    path('api/auth/config/', webapp.viewsets.auth_config, name='auth_config'),
    path('api/layers/check-restricted/', views.check_restricted_layers, name='check_restricted_layers'),
    re_path(r'^api/savestates', views.SaveStateView.as_view()),
    re_path(r'^api/squidleannotationsdata', views.SquidleAnnotationsDataView.as_view()),
    re_path(r'^admin/', admin.site.urls),
    re_path(r'^auth/', include('rest_framework.urls', namespace='rest_framework')),
    re_path(r'^api/carbonabatementsidebar/carbonabatement$', carbonabatementsidebar.viewsets.carbon_abatement, name='carbon_abatement'),
    re_path(r'^api/carbonabatementsidebar/abatementarea$', carbonabatementsidebar.viewsets.abatement_area, name='abatement_area'),
    re_path(r'^api/carbonabatementsidebar/carbonpricecarbonabatement$', carbonabatementsidebar.viewsets.carbon_price_carbon_abatement, name='carbon_price_carbon_abatement'),
    re_path(r'^api/carbonabatementsidebar/carbonpriceabatementarea$', carbonabatementsidebar.viewsets.carbon_price_abatement_area, name='carbon_price_abatement_area'),
    re_path(r'^carbonabatementsidebar$', carbonabatementsidebar.views.carbon_abatement_sidebar, name='carbon_abatement_sidebar'),
]

# Support for dynamic app inclusion.
# This allows additional apps to define their own urls, namespaced under "api/<appname>".
# To enable this:
# 1. The app must define a custom AppConfig.
# 2. This AppConfig must define a string property called "url_prefix"
#    Its urls module will then be included under api/<url_prefix> (note this
#    might be different from the app name)
# 3. Optionally, the urls module can include a "rf_routes" list property.
#    This is a list of tuples of the form passed to router.register();
#    ie (path, viewset, basename) where basename is optional.

for cfg in apps.get_app_configs():
    prefix = getattr(cfg, 'url_prefix', None)
    module = find_spec(f'{cfg.name}.urls')
    if prefix is not None and module is not None:
        urlpatterns.append(path(f"api/{prefix}/", include(f"{cfg.name}.urls")))

        rf_routes = getattr(import_module(f'{cfg.name}.urls'), 'rf_routes', [])
        for route in rf_routes:
            path,*rest = route
            router.register(f"{prefix}/{path}", *rest)

# Finally load rest-framework routes after any possibly
# dynamically-included routes have been included:
urlpatterns.append( re_path(r'^api/', include(router.urls)) )

urlpatterns += static(settings.MEDIA_URL, document_root=settings.MEDIA_ROOT)
urlpatterns += static(settings.STATIC_URL, document_root=settings.STATIC_ROOT)
