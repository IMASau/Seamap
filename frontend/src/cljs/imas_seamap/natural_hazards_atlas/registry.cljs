;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.natural-hazards-atlas.registry
  "Handlers for :feature/hazard-layers (Natural Hazards Atlas): the current-view
   controls (CMIP phase, model, scenario, season, time period), hazard-layer
   subs, and the core handlers NHAT replaces so hazard layers resolve to the
   dataset for the current view. Registered after :feature/time-dimension and
   :feature/side-by-side-maps, whose time and active? handlers it overrides."
  (:require [imas-seamap.map.resolvers :as resolvers]
            [imas-seamap.map.subs :as msubs]
            [imas-seamap.natural-hazards-atlas.events :as nhatevents]
            [imas-seamap.natural-hazards-atlas.subs :as nhasubs]
            [imas-seamap.natural-hazards-atlas.utils :as nhatutils]))

;; Hazard layers display the dataset selected by the current view (CMIP phase,
;; model, scenario, season, historic or projected), per map. Applied by the shared
;; displayed-layer lookup wherever :feature/hazard-layers is enabled.
(resolvers/register!
 {:id      :hazard-layers
  :feature :feature/hazard-layers
  :signals (fn [map-id]
             [[:map.layers/hazard-layers]
              [:current-view/selected-cmip-phase map-id]
              [:current-view/selected-model map-id]
              [:current-view/selected-scenario map-id]
              [:current-view/selected-seasonal-data map-id]
              [:current-view/is-historic? map-id]])
  :inputs  (fn [db map-id]
             [(nhatutils/hazard-layers (get-in db [:map :layers]))
              (nhatutils/current-view-selected-cmip-phase db map-id)
              (nhatutils/current-view-selected-model db map-id)
              (nhatutils/current-view-selected-scenario db map-id)
              (nhatutils/current-view-selected-seasonal-data db map-id)
              (nhatutils/current-view-is-historic? db map-id)])
  :resolve nhatutils/resolve-hazard-layers})

(def handlers
  {:subs
   {;; Added
    :map.time/available-times             nhasubs/time-available-times
    :current-view/cmip-phases             nhasubs/current-view-cmip-phases
    :current-view/models                  nhasubs/current-view-models
    :current-view/scenarios               nhasubs/current-view-scenarios
    :current-view/seasonal-datas          nhasubs/current-view-seasonal-datas
    :current-view/selected-cmip-phase     nhasubs/current-view-selected-cmip-phase
    :current-view/selected-model          nhasubs/current-view-selected-model
    :current-view/selected-scenario       nhasubs/current-view-selected-scenario
    :current-view/selected-seasonal-data  nhasubs/current-view-selected-seasonal-data
    :current-view/is-historic?            nhasubs/current-view-is-historic?
    :current-view/time-periods            nhasubs/current-view-time-periods
    :current-view/selected-time-period    nhasubs/current-view-selected-time-period
    :current-view/timeline-media-controls [nhasubs/current-view-timeline-media-controls-signals nhasubs/current-view-timeline-media-controls]
    :map.layers/hazard-layers             [:<- [::msubs/catalogue-layers] nhasubs/hazard-layers]
    :map.layers.hazard-layers/color-scale-range [:<- [:map.layers/hazard-layers]
                                                 :<- [:current-view/selected-cmip-phase]
                                                 :<- [:current-view/selected-model]
                                                 :<- [:current-view/selected-scenario]
                                                 :<- [:current-view/selected-seasonal-data]
                                                 :<- [:current-view/is-historic?]
                                                 :<- [:current-view/selected-cmip-phase :map-2]
                                                 :<- [:current-view/selected-model :map-2]
                                                 :<- [:current-view/selected-scenario :map-2]
                                                 :<- [:current-view/selected-seasonal-data :map-2]
                                                 :<- [:current-view/is-historic? :map-2]
                                                 nhasubs/hazard-layers-color-scale-range]
    :map.layers/active-hazard-layer       [:<- [:dbsubs.map/active-layers] :<- [:map.layers/hazard-layers] nhasubs/hazard-layers-active-hazard-layer]
    :current-view/no-data?                [nhasubs/current-view-no-data?-signals nhasubs/current-view-no-data?]
    :map.layers.hazard-layers/units       [:<- [:map.layers/hazard-layers] nhasubs/hazard-layers-units]
    :map.layers/supporting-layers         [:<- [::msubs/catalogue-layers] nhasubs/supporting-layers]
    :map.layers/omnisearch-layers         [:<- [::msubs/sorted-layers] nhasubs/omnisearch-layers]
    :map.layers/filtered-hazard-layers    [:<- [::msubs/filtered-layers] :<- [:map.layers/hazard-layers] nhasubs/filtered-hazard-layers]
    :map.layers/filtered-supporting-layers [:<- [::msubs/filtered-layers] :<- [:map.layers/supporting-layers] nhasubs/filtered-supporting-layers]

    ;; Overrides of base / time-dimension handlers (hazard layers resolve to their
    ;; current-view dataset through the displayed-layer resolver registered below,
    ;; not by overriding :map.layer/displayed-layers-lookup)
    :map.layer/legend                     nhasubs/layer-legends
}

   :events
   {;; Added
    :map.time/current-time                [nhatevents/time-set-current-time]
    :map.time/available-times             [nhatevents/time-available-times]
    :ui.side-by-side/active?              [nhatevents/side-by-side-active?]
    :current-view/update-cmip-phases      nhatevents/current-view-update-cmip-phases
    :current-view/update-models           nhatevents/current-view-update-models
    :current-view/update-scenarios        nhatevents/current-view-update-scenarios
    :current-view/update-seasonal-datas   nhatevents/current-view-update-seasonal-datas
    :current-view/selected-cmip-phase     [nhatevents/current-view-selected-cmip-phase]
    :current-view/selected-model          [nhatevents/current-view-selected-model]
    :current-view/selected-scenario       [nhatevents/current-view-selected-scenario]
    :current-view/selected-seasonal-data  [nhatevents/current-view-selected-seasonal-data]
    :current-view/is-historic?            [nhatevents/current-view-is-historic?]
    :current-view/selected-time-period    [nhatevents/current-view-selected-time-period]
    :current-view.time/step-forward       [nhatevents/current-view-time-step-forward]
    :current-view.time/step-backward      [nhatevents/current-view-time-step-backward]

    ;; Overrides of base handlers
    :map/feature-info-dispatcher          [nhatevents/feature-info-dispatcher]
    :map/add-layer                        [nhatevents/add-layer]
    :map/add-layer-from-omnibar           [nhatevents/add-layer-from-omnibar]
    :map.layer/download                   nhatevents/download-show-link
    :map/popup-closed                     [nhatevents/destroy-popup]}})
