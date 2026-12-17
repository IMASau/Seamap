;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.handlers.registry
  "Registration of re-frame subscriptions and event handlers, driven by the
   deployment's feature set.

   `base-handlers` are what every deployment gets. Each feature in
   `feature-handlers` contributes a {:subs {...} :events {...}} map, merged in
   `feature-order`; a later map may override an earlier key, which is logged in
   dev. Finally a deployment may pass its own override map (boot flows and
   persisted-state handlers, until those become extension points too: see
   docs/configuration-driven-refactor-proposal.md sections 5 to 7).

   The result for each deployment is checked against the hand-written
   `config-handlers` maps it replaced by scripts/handler-diff.clj.

   Handler value shapes, as before:
   - sub:   a handler fn, or a vector of reg-sub args (signals then handler)
   - event: a handler fn (reg-event-db), or a vector [fx-handler & interceptors]
            (reg-event-fx)"
  (:require [re-frame.core :as re-frame]
            [imas-seamap.analytics :refer [analytics-for]]
            [imas-seamap.config.deployments :as deployments]
            [imas-seamap.handlers.merge :as merge]
            [imas-seamap.events :as events]
            [imas-seamap.interceptors :refer [debug-excluding]]
            [imas-seamap.map.events :as mevents]
            [imas-seamap.map.rich-layers :as rich-layers]
            [imas-seamap.map.subs :as msubs]
            [imas-seamap.subs :as subs]
            [imas-seamap.state-of-knowledge.registry :as sok-registry]
            [imas-seamap.story-maps.registry :as sm-registry]
            [imas-seamap.tas-marine-atlas.registry :as dir-registry]
            [imas-seamap.natural-hazards-atlas.registry :as nhat-registry]))

;;; =============================================================================
;;; Interceptors
;;; =============================================================================

(def events-for-analytics
  "Events reported to analytics in production builds. The union of the lists the
   deployments used to keep separately; an event a deployment never dispatches
   is never reported."
  [:help-layer/open
   :map.layer/load-error
   :map/clicked
   :map/pan-to-layer
   :map.layer/metadata-click
   :map/add-layer
   :map/remove-layer
   :map/toggle-layer
   :map/toggle-layer-visibility
   :transect.plot/toggle-visibility
   :transect/query
   :download-click
   :data-in-region/get
   :sm/featured-map])

(def standard-interceptors
  "Dev: event logging, minus the chatty events below (the union of what the
   deployments excluded). Prod: analytics."
  [(when ^boolean goog.DEBUG (debug-excluding
                              :transect.plot/mousemove
                              :ui/mouse-pos
                              :map.layer/load-start
                              :map.layer/tile-load-start
                              :map.layer/load-error
                              :map.layer/load-finished
                              :map/update-preview-layer
                              :boot
                              :ui/show-loading
                              :ui/hide-loading
                              :initialise-layers
                              :map/update-layers
                              :map/update-base-layers
                              :map/update-base-layer-groups
                              :map/update-descriptors
                              :map/update-classifications
                              :map/update-organisations
                              :map/update-categories
                              :map/update-keyed-layers
                              :sok/update-amp-boundaries
                              :sok/update-imcra-boundaries
                              :sok/update-meow-boundaries
                              :load-hash-state
                              :map/update-map-view
                              :map/initialise-display
                              :sok/get-habitat-statistics
                              :sok/get-bathymetry-statistics
                              :sok/get-habitat-observations
                              :transect/maybe-query
                              :welcome-layer/open
                              :map/update-leaflet-map
                              :maybe-autosave
                              :cookie-set-no-on-success
                              :map/view-updated))
   (when-not ^boolean goog.DEBUG (analytics-for events-for-analytics))])

(defn register-handlers!
  "Register a {:subs {...} :events {...}} map with re-frame."
  [{:keys [subs events]}]
  (doseq [[sym handler] subs]
    (if (sequential? handler)
      (apply re-frame/reg-sub sym handler)
      (re-frame/reg-sub sym handler)))
  (doseq [[sym handler] events]
    (if (sequential? handler)
      (re-frame/reg-event-fx
       sym
       [(rest handler) standard-interceptors]
       (first handler))
      (re-frame/reg-event-db
       sym
       standard-interceptors
       handler))))

;;; =============================================================================
;;; Base handlers: every deployment
;;; =============================================================================

(def base-handlers
  {:subs
   {:map/props                            msubs/map-props
    :map/rich-layers-side-by-side-views   [:<- [::msubs/enhanced-rich-layers]
                                           :<- [:dbsubs.map/rich-layers]
                                           :<- [:dbsubs.map/active-layers]
                                           msubs/rich-layers-side-by-side-views]
    :map/organisations                    msubs/organisations
    :map/display-categories               msubs/display-categories
    :map/categories-map                   msubs/categories-map
    :map.layers/filter                    msubs/map-layers-filter
    :map.layers/others-filter             msubs/map-other-layers-filter
    :map.layers/lookup                    msubs/map-layer-lookup
    ;:map.layers/params                    msubs/map-layer-extra-params-fn
    :map.layer/info                       subs/map-layer-info
    :map.layer/legend                     msubs/layer-legends
    :map.layer/visible-layers-legends     [:<- [::msubs/visible-layers]
                                           :<- [:map.layer/displayed-layers-lookup]
                                           :<- [:map.layer/legend]
                                           msubs/layer-visible-layers-legends]
    :map.layer/displayed-layers-lookup    [msubs/layer-displayed-layers-lookup-signals
                                           msubs/layer-displayed-layers-lookup]
    :map.layer.selection/info             msubs/layer-selection-info
    :map.feature/info                     subs/feature-info
    ;:map/region-stats                     msubs/region-stats
    :map/viewport-only?                   msubs/viewport-only?
    :map.print/is-printing?               msubs/print-is-printing?
    :sorting/info                         subs/sorting-info
    :download/info                        subs/download-info
    :transect/info                        subs/transect-info
    :transect/results                     subs/transect-results
    :transect.plot/show?                  subs/transect-show?
    :display.outage-message/open?         subs/display-outage-message-open?
    :help-layer/open?                     subs/help-layer-open?
    :welcome-layer/open?                  subs/welcome-layer-open?
    :left-drawer/open?                    subs/left-drawer-open?
    :left-drawer/tab                      subs/left-drawer-tab
    :layers-search-omnibar/open?          subs/layers-search-omnibar-open?
    :ui.catalogue/tab                     subs/catalogue-tab
    :ui.catalogue/nodes                   subs/catalogue-nodes
    :ui/preview-layer-url                 subs/preview-layer-url
    :ui/sidebar                           subs/sidebar-state
    :ui/right-sidebar                     subs/right-sidebar
    :ui/open-pill                         subs/open-pill
    :ui/mouse-pos                         subs/mouse-pos
    :ui/settings-overlay                  subs/settings-overlay
    :ui/split-layer-range-value           subs/split-layer-range-value
    :dynamic-pills                        [:<- [:dbsubs/dynamic-pills]
                                           :<- [:dbsubs/dynamic-pill-states]
                                           :<- [:dbsubs/dynamic-pill-async-datas]
                                           :<- [:dbsubs/display-open-pill]
                                           :<- [:dbsubs.map/active-layers]
                                           :<- [::msubs/layers-by-id]
                                           :<- [::msubs/rich-layers-by-layer-id]
                                           subs/dynamic-pills]
    :site-configuration/outage-message    subs/site-configuration-outage-message
    :site-configuration/data-providers    subs/site-configuration-data-providers
    :app/loading?                         subs/app-loading?
    :app/load-normal-msg                  subs/load-normal-msg
    :app/load-error-msg                   subs/load-error-msg
    :info/message                         subs/user-message
    :autosave?                            subs/autosave?
    :url-base                             subs/url-base}

   :events
   {:boot                                 [events/boot
                                           (re-frame/inject-cofx :save-code)
                                           (re-frame/inject-cofx :hash-code)
                                           (re-frame/inject-cofx :local-storage/get [:seamap-app-state :seamap-persona])]
    :construct-urls                       events/construct-urls
    :merge-state                          [events/merge-state]
    :re-boot                              [events/re-boot]
    :ajax/default-success-handler         (fn [db [_ arg]] (js/console.log arg) db)
    :ajax/default-err-handler             (fn [db [_ arg]] (js/console.error arg) db)
    ;;; we ignore success/failure of cookie setting; these are fired by default, so just ignore:
    :cookie-set-no-on-success             identity
    :cookie-set-no-on-failure             identity
    :load-hash-state                      [events/load-hash-state]
    :get-save-state                       [events/get-save-state]
    :get-save-state-success               [events/get-save-state-success]
    :initialise-db                        [events/initialise-db]
    :initialise-layers                    [events/initialise-layers]
    :boot/load-pending-features           [events/load-pending-feature-boot-data]
    :loading-failed                       events/loading-failed
    :update-dynamic-pills                 events/update-dynamic-pills
    :update-site-configuration            events/update-site-configuration
    :update-site-configuration/error-handler events/update-site-configuration-error-handler
    :display.outage-message/open          events/display-outage-message-open
    :help-layer/toggle                    events/help-layer-toggle
    :help-layer/open                      events/help-layer-open
    :help-layer/close                     events/help-layer-close
    :welcome-layer/open                   [events/welcome-layer-open
                                           (re-frame/inject-cofx :cookie/get [:seen-welcome])]
    :welcome-layer/close                  [events/welcome-layer-close]
    :create-save-state                    [events/create-save-state]
    :create-save-state-success            [events/create-save-state-success]
    :create-save-state-failure            [events/create-save-state-failure]
    :toggle-autosave                      [events/toggle-autosave]
    :maybe-autosave                       [events/maybe-autosave]
    :info/show-message                    [events/show-message]
    :info/clear-message                   events/clear-message
    :transect/query                       [events/transect-query]
    :transect/maybe-query                 [events/transect-maybe-query]
    :transect.query/cancel                events/transect-query-cancel
    :transect.query/failure               [events/transect-query-error]
    :transect.query/habitat               [events/transect-query-habitat]
    :transect.query/bathymetry            [events/transect-query-bathymetry]
    :transect.query.bathymetry/success    events/transect-query-bathymetry-success
    :transect.query.habitat/success       events/transect-query-habitat-success
    :transect.draw/enable                 [events/transect-drawing-start]
    :transect.draw/disable                events/transect-drawing-finish
    :transect.draw/clear                  events/transect-drawing-clear
    :transect.draw/toggle                 [events/transect-drawing-toggle]
    :transect.plot/show                   events/transect-visibility-show
    :transect.plot/hide                   events/transect-visibility-hide
    :transect.plot/mousemove              events/transect-onmousemove
    :transect.plot/mouseout               events/transect-onmouseout
    :transect.plot/toggle-visibility      events/transect-visibility-toggle
    :map.feature/show                     mevents/show-popup
    :map/clicked                          [mevents/map-click-dispatcher]
    :map/feature-info-dispatcher          [mevents/feature-info-dispatcher]
    :map/get-feature-info                 [mevents/get-feature-info]
    :map/get-feature-info-map-server-step-2 [mevents/get-feature-info-map-server-step-2] ; MapServer layers need to make an additional request to determine if they are a group layer
    :map/got-featureinfo                  mevents/got-feature-info
    :map/got-featureinfo-err              mevents/got-feature-info-error
    :map/toggle-layer                     [mevents/toggle-layer]
    :map/toggle-layer-visibility          [mevents/toggle-layer-visibility]
    :map/add-layer                        [mevents/add-layer]
    :map/remove-layer                     [mevents/remove-layer]
    :map/add-layer-from-omnibar           [mevents/add-layer-from-omnibar]
    :map/base-layer-changed               [mevents/base-layer-changed]
    :map.layer/load-start                 mevents/layer-started-loading
    :map.layer/tile-load-start            mevents/layer-tile-started-loading
    :map.layer/load-error                 mevents/layer-loading-error
    :map.layer/load-finished              mevents/layer-finished-loading
    :map.layer/show-info                  [events/layer-show-info]
    :map.layer/close-info                 events/layer-close-info
    :map.layer/update-metadata            events/layer-receive-metadata
    :map.layer/metadata-error             events/layer-receive-metadata-err
    :map.layer/download                   events/download-show-link
    :map.layer/opacity-changed            [mevents/layer-set-opacity]
    :map.layer/metadata-click             (fn [db [_ {:keys [_link _layer]}]] db)
    :map.layers/filter                    [mevents/map-set-layer-filter]
    :map.layers/others-filter             mevents/map-set-others-layer-filter
    :map.layer/get-legend                 [mevents/get-layer-legend]
    :map.layer/get-legend-success         mevents/get-layer-legend-success
    :map.layer/get-legend-error           mevents/get-layer-legend-error
    :map.layer.legend/toggle              [mevents/toggle-legend-display]
    :map.layer.selection/enable           [mevents/map-start-selecting]
    :map.layer.selection/disable          mevents/map-cancel-selecting
    :map.layer.selection/clear            mevents/map-clear-selection
    :map.layer.selection/maybe-clear      [mevents/map-maybe-clear-selection]
    :map.layer.selection/finalise         [mevents/map-finalise-selection]
    :map.layer.selection/toggle           [mevents/map-toggle-selecting]
    :map.rich-layer/tab                   [rich-layers/rich-layer-tab]
    :map.rich-layer/alternate-views-selected      [rich-layers/rich-layer-alternate-views-selected]
    :map.rich-layer/timeline-selected             [rich-layers/rich-layer-timeline-selected]
    :map.rich-layer/control-selected              [rich-layers/rich-layer-control-selected]
    :map.rich-layer/side-by-side-views-selected   [rich-layers/rich-layer-side-by-side-views-selected]
    :map.rich-layer/reset-filters                 [rich-layers/rich-layer-reset-filters]
    :map.rich-layer/configure                     [mevents/rich-layer-configure]
    :map.rich-layer/get-cql-filter-values         [mevents/rich-layer-get-cql-filter-values]
    :map.rich-layer/get-cql-filter-values-success mevents/rich-layer-get-cql-filter-values-success
    :map.region-stats/select-habitat      mevents/region-stats-select-habitat
    :map/update-base-layers               mevents/update-base-layers
    :map/update-base-layer-groups         mevents/update-base-layer-groups
    :map/update-grouped-base-layers       mevents/update-grouped-base-layers
    :map/update-layers                    mevents/update-layers
    :map/update-organisations             mevents/update-organisations
    :map/update-classifications           mevents/update-classifications
    :map/update-descriptors               mevents/update-descriptors
    :map/update-categories                mevents/update-categories
    :map/update-keyed-layers              mevents/update-keyed-layers
    :map/update-rich-layers               mevents/update-rich-layers
    :map/update-region-reports            mevents/update-region-reports
    :map/update-preview-layer             mevents/update-preview-layer
    :map/initialise-display               [mevents/show-initial-layers]
    :map/join-keyed-layers                mevents/join-keyed-layers
    :map/join-rich-layers                 mevents/join-rich-layers
    :map/pan-to-layer                     [mevents/zoom-to-layer]
    :map/zoom-in                          [mevents/map-zoom-in]
    :map/zoom-out                         [mevents/map-zoom-out]
    :map.print/start                      [mevents/map-print-start]
    :map.print/end                        [mevents/map-print-end]
    :map.print/error                      [mevents/map-print-error]
    :map/pan-direction                    [mevents/map-pan-direction]
    :map/update-leaflet-map               mevents/update-leaflet-map
    :map/update-map-view                  mevents/update-map-view
    :map/view-updated                     [mevents/map-view-updated]
    :map/popup-closed                     [mevents/destroy-popup]
    :map/toggle-ignore-click              mevents/toggle-ignore-click
    :map/toggle-viewport-only             [mevents/toggle-viewport-only]
    :map/set-popup-dimensions             [mevents/set-popup-dimensions]
    :map/pan-to-popup                     [mevents/pan-to-popup]
    :ui/show-loading                      events/loading-screen
    :ui/hide-loading                      events/application-loaded
    :ui.catalogue/select-tab              [events/catalogue-select-tab]
    :ui.catalogue/toggle-node             [events/catalogue-toggle-node]
    :ui.catalogue/add-node                [events/catalogue-add-node]
    :ui.catalogue/catalogue-add-nodes-to-layer [events/catalogue-add-nodes-to-layer]
    :ui.drawing/cancel                    events/global-drawing-cancel
    :ui.download/close-dialogue           events/close-download-dialogue
    :ui.search/focus                      [events/focus-search]
    :ui.sidebar/open                      [events/sidebar-open]
    :ui.sidebar/close                     events/sidebar-close
    :ui.sidebar/toggle                    events/sidebar-toggle
    :ui.right-sidebar/push                events/right-sidebar-push
    :ui.right-sidebar/pop                 events/right-sidebar-pop
    :ui.right-sidebar/bring-to-front      events/right-sidebar-bring-to-front
    :ui.right-sidebar/remove              events/right-sidebar-remove
    :ui/open-pill                         events/open-pill
    :ui/mouse-pos                         events/mouse-pos
    :ui/settings-overlay                  events/settings-overlay
    :ui/split-layer-range-value           [events/split-layer-range-value]
    :imas-seamap.components/selection-list-reorder [events/selection-list-reorder] ; TODO: Remove event, unused
    :left-drawer/toggle                   [events/left-drawer-toggle]
    :left-drawer/open                     [events/left-drawer-open]
    :left-drawer/close                    [events/left-drawer-close]
    :left-drawer/tab                      [events/left-drawer-tab]
    :dynamic-pill/active                  [events/dynamic-pill-active]
    :dynamic-pill.region-control/get-values [events/dynamic-pill-region-control-get-values]
    :dynamic-pill.region-control/get-values-success events/dynamic-pill-region-control-get-values-success
    :dynamic-pill.region-control/value    [events/dynamic-pill-region-control-value]
    :layers-search-omnibar/toggle         events/layers-search-omnibar-toggle
    :layers-search-omnibar/open           events/layers-search-omnibar-open
    :layers-search-omnibar/close          events/layers-search-omnibar-close
    :download-click                       (fn [db [_ {:keys [_link]}]] db)}})

;;; =============================================================================
;;; Feature handlers owned by core namespaces
;;; =============================================================================

(def time-dimension-handlers
  "Leaflet TimeDimension support for time-series layers (:feature/time-dimension)."
  {:subs
   {:map.time/timeseries-layers           [:<- [:dbsubs.map/active-layers] msubs/timeseries-layers]
    :map.time/show-time-slider?           [:<- [:map.time/timeseries-layers] msubs/show-time-slider?]
    :map.time/current-time                msubs/current-time
    :map.time/is-playing?                 msubs/time-is-playing?
    :map.time/is-loading?                 msubs/time-is-loading?}

   :events
   {:map.time/current-time                [mevents/time-set-current-time]
    :map.time/play                        mevents/time-play
    :map.time/pause                       [mevents/time-pause]
    :map.time/is-loading?                 mevents/time-is-loading?
    :map.time/time-dimension-ref          mevents/time-dimension-ref
    :map.time/time-dimension-control-ref  mevents/time-dimension-control-ref}})

(def side-by-side-maps-handlers
  "Two synchronised maps with a divider (:feature/side-by-side-maps). The
   :ui.side-by-side/active? event lives with the hazard-layers feature for now,
   since its only implementation duplicates NHAT's current view for the second map."
  {:subs
   {:ui.side-by-side/active?              subs/side-by-side-active?
    :ui.side-by-side/split-ratio          subs/side-by-side-split-ratio}

   :events
   {:ui.side-by-side/split-ratio          [events/side-by-side-split-ratio]}})

(def pinned-legends-handlers
  "Pinned legend panels over the map (:feature/pinned-legends)."
  {:subs
   {:map.layer/visible-side-by-side-layers-legends [:<- [::msubs/visible-layers]
                                                    :<- [::msubs/enhanced-rich-layers]
                                                    :<- [:map.layer/legend]
                                                    msubs/layer-visible-side-by-side-layers-legends]
    :ui/pinned-legends?                   subs/pinned-legends?
    :ui/pinned-legends-scale              subs/pinned-legends-scale}

   :events
   {:ui/pinned-legends?                   [events/pinned-legends?]
    :ui/pinned-legends-scale              [events/pinned-legends-scale]}})

(def auth-handlers
  "Keycloak OIDC authentication (:feature/authentication)."
  {:subs
   {:auth/config         (fn [db _] (get-in db [:auth :config]))
    :auth/enabled?       [:<- [:auth/config] (fn [cfg _] (boolean (:enabled cfg)))]
    :auth/user           (fn [db _] (get-in db [:auth :user]))
    :auth/authenticated? [:<- [:auth/user] (fn [user _] (boolean (:access-token user)))]
    :auth/ready?         (fn [db _] (boolean (get-in db [:auth :ready?])))
    :auth/error          (fn [db _] (get-in db [:auth :error]))}

   :events
   {:auth/fetch-config       [events/auth-fetch-config]
    :auth/config-loaded      [events/auth-config-loaded]
    :auth/config-failed      [events/auth-config-failed]
    :auth/oidc-ready         [events/auth-oidc-ready]
    :auth/user-loaded        events/auth-user-loaded
    :auth/user-unloaded      events/auth-user-unloaded
    :auth/session-expired    [events/auth-session-expired]
    :auth/silent-renew-error events/auth-silent-renew-error
    :auth/sign-in            [events/auth-sign-in]
    :auth/sign-out           [events/auth-sign-out]}})

(def persona-handlers
  "Persona listing, switching, default map state, and restricted-link prompts (:feature/personas)."
  {:subs
   {:personas/list                    (fn [db _] (get-in db [:personas :list]))
    :personas/active-slug             (fn [db _] (get-in db [:personas :active-slug]))
    :personas/loaded?                 (fn [db _] (boolean (get-in db [:personas :loaded?])))
    :personas/switching?              (fn [db _] (boolean (get-in db [:personas :switching?])))
    :personas/pending-restricted-link (fn [db _] (get-in db [:personas :pending-restricted-link]))
    :personas/last-removed-layers     (fn [db _] (get-in db [:personas :last-removed-layers]))}

   :events
   {:personas/fetch                   [events/personas-fetch]
    :personas/loaded                  [events/personas-loaded]
    :personas/failed                  [events/personas-failed]
    :personas/ready                   events/personas-ready
    :personas/post-boot               [events/personas-post-boot]
    :personas/apply-defaults          [events/personas-apply-defaults]
    :personas/switch                  [events/personas-switch]
    :personas/layers-refreshed        [events/personas-layers-refreshed]
    :personas/check-restricted-result events/personas-check-restricted-result
    :personas/check-restricted-ignored events/personas-check-restricted-ignored
    :personas/dismiss-restricted-link events/personas-dismiss-restricted-link
    :personas/sign-in-for-link        [events/personas-sign-in-for-link]}})

;;; =============================================================================
;;; Feature registry
;;; =============================================================================

(def feature-handlers
  "Feature keyword -> handlers map."
  {:feature/authentication     auth-handlers
   :feature/personas           persona-handlers
   :feature/featured-maps      sm-registry/handlers
   :feature/state-of-knowledge sok-registry/handlers
   :feature/data-in-region     dir-registry/handlers
   :feature/pinned-legends     pinned-legends-handlers
   :feature/time-dimension     time-dimension-handlers
   :feature/side-by-side-maps  side-by-side-maps-handlers
   :feature/hazard-layers      nhat-registry/handlers})

(def feature-order
  "Registration order. A later feature may override an earlier one's handlers;
   hazard-layers is last because it overrides time-dimension and side-by-side."
  [:feature/authentication
   :feature/personas
   :feature/featured-maps
   :feature/state-of-knowledge
   :feature/data-in-region
   :feature/pinned-legends
   :feature/time-dimension
   :feature/side-by-side-maps
   :feature/hazard-layers])

(defn handlers-for
  "The complete handlers map for a deployment: `base-handlers`, then the handlers
   of each enabled feature in `feature-order`, then `deployment-handlers` (which
   may be nil). See imas-seamap.handlers.merge/handlers-for for the result shape."
  ([features] (handlers-for features nil))
  ([features deployment-handlers]
   (merge/handlers-for base-handlers feature-handlers feature-order features deployment-handlers)))

(defn register-for-deployment!
  "Register every handler the deployment needs, given its config and optional
   deployment-specific overrides. Registers the full persona-allowable superset
   (`deployments/registered-features`) so persona overrides never dispatch to
   unregistered handlers. Logs the overrides in dev."
  ([deployment-config] (register-for-deployment! deployment-config nil))
  ([deployment-config deployment-handlers]
   (let [{:keys [handlers overrides]} (handlers-for (deployments/registered-features deployment-config) deployment-handlers)]
     (when (and ^boolean goog.DEBUG (seq overrides))
       (js/console.info "Handler overrides for" (str (:id deployment-config)) (pr-str overrides)))
     (register-handlers! handlers))))
