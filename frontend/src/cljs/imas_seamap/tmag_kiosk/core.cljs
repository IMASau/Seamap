;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.tmag-kiosk.core
  (:require ["react-dom/client" :refer [createRoot]]
            [goog.dom :as gdom]
            [reagent.core :as r]
            [re-frame.core :as re-frame]
            [re-frame.db]
            [day8.re-frame.async-flow-fx :as async-flow-fx]
            [day8.re-frame.http-fx]
            ["@blueprintjs/core" :as Blueprint]
            [imas-seamap.analytics :refer [analytics-for]]
            [imas-seamap.events :as events]
            [imas-seamap.tmag-kiosk.events :as tkevents]
            [imas-seamap.tmag-kiosk.flight :as flight]
            [imas-seamap.tmag-kiosk.idle :as idle]
            [imas-seamap.tmag-kiosk.inertia :as inertia]
            [imas-seamap.tmag-kiosk.map.tiers :as tiers]
            [imas-seamap.tmag-kiosk.map.limits :as limits]
            [imas-seamap.tmag-kiosk.media-cache :as media-cache]
            [imas-seamap.tmag-kiosk.tile-cache :as tile-cache]
            [imas-seamap.tmag-kiosk.subs :as tksubs]
            [imas-seamap.fx]
            [imas-seamap.interceptors :refer [debug-excluding]]
            [imas-seamap.map.events :as mevents]
            [imas-seamap.map.subs :as msubs]
            [imas-seamap.reload :as reload]
            [imas-seamap.story-maps.events :as smevents]
            [imas-seamap.story-maps.subs :as smsubs]
            [imas-seamap.protocols]
            [imas-seamap.subs :as subs]
            [imas-seamap.tmag-kiosk.views :as views]
            [imas-seamap.config :as config]))


(def config-handlers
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
    :map.layers/lookup                    [:<- [:dbsubs.map/layers] msubs/map-layer-lookup]
    :map.layer/info                       subs/map-layer-info
    :map.layer/legend                     msubs/layer-legends
    :map.layer/visible-layers-legends     [:<- [::msubs/visible-layers]
                                           :<- [:map.layer/displayed-layers-lookup]
                                           :<- [:map.layer/legend]
                                           msubs/layer-visible-layers-legends]
    :map.layer/displayed-layers-lookup    [:<- [::msubs/enhanced-rich-layers]
                                           :<- [:dbsubs.map/layers]
                                           msubs/layer-displayed-layers-lookup]
    :map.layer.selection/info             msubs/layer-selection-info
    :map.feature/info                     subs/feature-info
    :map/viewport-only?                   msubs/viewport-only?
    :sok/boundary-layer-filter            (fn [] #(identity nil)) ; no-op hack. State of knowledge is unused in the TMAG kiosk, but the sub is required by catalogue-layers component in map views
    :sm/featured-maps                     smsubs/featured-maps
    :sm/featured-map                      smsubs/featured-map
    :kiosk/stories                        tksubs/stories
    :kiosk/story                          tksubs/story
    :kiosk/step-index                     tksubs/step-index
    :kiosk/intro?                         tksubs/intro?
    :kiosk/attract?                       tksubs/attract?
    :kiosk/still-there?                   tksubs/still-there?
    :kiosk/reset-map?                     tksubs/reset-map?
    :kiosk/media                          tksubs/media
    :kiosk/media-index                    tksubs/media-index
    :kiosk/media-expanded?                tksubs/media-expanded?
    :kiosk/feature-html                   tksubs/feature-html
    :kiosk/media-markers                  tksubs/media-markers
    :kiosk/story-markers                  tksubs/story-markers
    :kiosk/step-landed?                   tksubs/step-landed?
    :kiosk/legends                        [:<- [:map.layer/visible-layers-legends]
                                           :<- [:kiosk/step-landed?]
                                           tksubs/legends]
    :kiosk/layers-loading?                [:<- [:dbsubs.map/active-layers]
                                           :<- [:dbsubs/layer-state-loading]
                                           tksubs/layers-loading?]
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
    :dynamic-pills                        subs/dynamic-pills
    :site-configuration/outage-message    subs/site-configuration-outage-message
    :site-configuration/data-providers    subs/site-configuration-data-providers
    :app/loading?                         subs/app-loading?
    :app/load-normal-msg                  subs/load-normal-msg
    :app/load-error-msg                   subs/load-error-msg
    :info/message                         subs/user-message
    :autosave?                            subs/autosave?
    :url-base                             subs/url-base}

   :events
   {:boot                                 [tkevents/boot (re-frame/inject-cofx :save-code) (re-frame/inject-cofx :hash-code)]
    :construct-urls                       events/construct-urls
    :merge-state                          [events/merge-state]
    :re-boot                              [tkevents/re-boot]
    :ajax/default-success-handler         (fn [db [_ arg]] (js/console.log arg) db)
    :ajax/default-err-handler             (fn [db [_ arg]] (js/console.error arg) db)
    ;;; we ignore success/failure of cookie setting; these are fired by default, so just ignore:
    :cookie-set-no-on-success             identity
    :cookie-set-no-on-failure             identity
    :load-hash-state                      [events/load-hash-state]
    :get-save-state                       [events/get-save-state]
    :get-save-state-success               [events/get-save-state-success]
    :initialise-db                        [events/initialise-db]
    :initialise-layers                    [tkevents/initialise-layers]
    :loading-failed                       events/loading-failed
    :update-dynamic-pills                 events/update-dynamic-pills
    :update-site-configuration            [tkevents/update-site-configuration]
    :update-site-configuration/error-handler events/update-site-configuration-error-handler
    :display.outage-message/open          events/display-outage-message-open
    :help-layer/toggle                    events/help-layer-toggle
    :help-layer/open                      events/help-layer-open
    :help-layer/close                     events/help-layer-close
    :welcome-layer/open                   [events/welcome-layer-open (re-frame/inject-cofx :cookie/get [:seen-welcome])]
    :welcome-layer/close                  [events/welcome-layer-close]
    :create-save-state                    [events/create-save-state]
    :create-save-state-success            [events/create-save-state-success]
    :create-save-state-failure            [events/create-save-state-failure]
    :toggle-autosave                      [events/toggle-autosave]
    :maybe-autosave                       tkevents/maybe-autosave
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
    :map/clicked                          [tkevents/map-clicked] ; features to the media and story cards, not Seamap's popup
    :kiosk.features/loaded                tkevents/features-loaded
    :kiosk.features/failed                tkevents/features-failed
    :map/feature-info-dispatcher          [tkevents/ignore-feature-info] ; no popup: bookmarks' features are the kiosk's own
    :kiosk.bookmark/fetch-features        [tkevents/fetch-bookmark-features]
    :kiosk.bookmark/features-loaded       tkevents/bookmark-features-loaded
    :kiosk.bookmark/features-failed       tkevents/bookmark-features-failed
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
    :map.rich-layer/tab                   [mevents/rich-layer-tab]
    :map.rich-layer/alternate-views-selected      [mevents/rich-layer-alternate-views-selected]
    :map.rich-layer/timeline-selected             [mevents/rich-layer-timeline-selected]
    :map.rich-layer/control-selected              [mevents/rich-layer-control-selected]
    :map.rich-layer/side-by-side-views-selected   [mevents/rich-layer-side-by-side-views-selected]
    :map.rich-layer/reset-filters                 [mevents/rich-layer-reset-filters]
    :map.rich-layer/configure                     [mevents/rich-layer-configure]
    :map.rich-layer/get-cql-filter-values         [mevents/rich-layer-get-cql-filter-values]
    :map.rich-layer/get-cql-filter-values-success mevents/rich-layer-get-cql-filter-values-success
    :map.region-stats/select-habitat      mevents/region-stats-select-habitat
    :map/update-base-layers               tkevents/update-base-layers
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
    :map/initialise-display               [tkevents/show-initial-layers]
    :map/join-keyed-layers                mevents/join-keyed-layers
    :map/join-rich-layers                 mevents/join-rich-layers
    :map/pan-to-layer                     [mevents/zoom-to-layer]
    :map/zoom-in                          [mevents/map-zoom-in]
    :map/zoom-out                         [mevents/map-zoom-out]
    :map.print/error                      [mevents/map-print-error]
    :map/pan-direction                    [mevents/map-pan-direction]
    :map/update-leaflet-map               mevents/update-leaflet-map
    :map/update-map-view                  tkevents/update-map-view
    :map/view-updated                     [mevents/map-view-updated]
    :map/popup-closed                     [mevents/destroy-popup]
    :map/toggle-ignore-click              mevents/toggle-ignore-click
    :map/toggle-viewport-only             [mevents/toggle-viewport-only]
    :map/set-popup-dimensions             [mevents/set-popup-dimensions]
    :map/pan-to-popup                     [mevents/pan-to-popup]
    :sm/update-featured-maps              smevents/update-featured-maps
    :sm/featured-map                      [smevents/featured-map]
    :sm.featured-map/open                 [smevents/featured-map-open]
    :kiosk/idle                           [tkevents/go-idle]
    :kiosk.idle/prompt                    tkevents/idle-prompt
    :kiosk.idle/dismiss                   tkevents/idle-dismiss
    :kiosk.attract/exit                   [tkevents/attract-exit]
    :kiosk/warm-up                        [tkevents/warm-up]
    :kiosk.tour/start                     [tkevents/tour-start]
    :kiosk.tour/next                      [tkevents/tour-next]
    :kiosk.tour/visited                   [tkevents/tour-visited]
    :kiosk.stories/load                   [tkevents/load-stories]
    :kiosk.stories/loaded                 [tkevents/stories-loaded]
    :kiosk.stories/load-failed            [tkevents/stories-load-failed]
    :kiosk.story/open                     [tkevents/open-story]
    :kiosk.story/begin                    tkevents/begin-story
    :kiosk.story/begin-flight             [tkevents/begin-flight]
    :kiosk.story/intro                    tkevents/show-intro
    :kiosk.step/go                        [tkevents/go-to-step]
    :kiosk.step/apply-view                [tkevents/apply-step-view]
    :kiosk.step/apply-layers              [tkevents/apply-step-layers]
    :kiosk/start-again                    [tkevents/start-again]
    :kiosk.media/select                   tkevents/select-media
    :kiosk.media/expand                   [tkevents/expand-media]
    :kiosk.media/shrink                   [tkevents/shrink-media]
    :kiosk.step/reset-map                 [tkevents/reset-map]
    :kiosk.feature/continue               [tkevents/continue-feature]
    :kiosk.step/map-reset                 [tkevents/map-reset]
    :kiosk.bookmark/go                    [tkevents/go-to-bookmark]
    :kiosk.bookmark/apply-layers          [tkevents/apply-bookmark-layers]
    :kiosk.save-state/fetch               [tkevents/fetch-save-state]
    :kiosk.save-state/loaded              [tkevents/save-state-loaded]
    :kiosk.save-state/load-failed         [tkevents/save-state-load-failed]
    :ui/show-loading                     events/loading-screen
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

(def events-for-analytics
  [:help-layer/open
   :map.layer/load-error
   :map/clicked
   :map/pan-to-layer
   :map.layer/metadata-click
   :map/add-layer
   :map/remove-layer
   :map/toggle-layer-visibility
   :transect.plot/toggle-visibility
   :transect/query
   :download-click])

(def standard-interceptors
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
                              :load-hash-state
                              :map/update-map-view
                              :map/initialise-display
                              :transect/maybe-query
                              :welcome-layer/open
                              :map/update-leaflet-map
                              :maybe-autosave
                              :cookie-set-no-on-success
                              :map/view-updated))
   (when-not ^boolean goog.DEBUG (analytics-for events-for-analytics))])

(defn register-handlers! [{:keys [subs events]}]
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

(defonce root (delay (createRoot (gdom/getElement "app"))))

(defn mount-root []
  (re-frame/clear-subscription-cache!)
  (Blueprint/FocusStyleManager.onlyShowFocusOnTabs)
  (js/document.body.classList.add "seamap" "tmag-kiosk")
  (.render
   @root
   (r/as-element [views/layout-app])))

(defn dev-setup []
  (when config/debug?
    (reset! reload/remount-fn mount-root)
    (enable-console-print!)
    (println "dev mode")))

(defn ^:export show-db []
  @re-frame.db/app-db)

(defn ^:export warm-up-status
  "How far the warm-up has got, for checking from the console:
  `imas_seamap.tmag_kiosk.core.warm_up_status()`."
  []
  (let [{:keys [stories save-states save-states-failed tour toured prefetched attract?]} (:kiosk @re-frame.db/app-db)]
    (clj->js {:stories     (count stories)
              :steps       (count (distinct (keep :shortcode (mapcat :steps stories))))
              :saveStates  (count save-states)
              ;; Shortcodes whose save states couldn't be loaded, with where
              ;; they're used (eg a mistyped shortcode)
              :failedSaveStates
              (vec (for [{:keys [title steps]} stories
                         [i {:keys [shortcode bookmarks]}] (map-indexed vector steps)
                         [code kind] (cons [shortcode "step"] (map vector bookmarks (repeat "bookmark")))
                         :when (contains? save-states-failed code)]
                     {:shortcode code :story title :step (inc i) :as kind}))
              :prefetched  (count prefetched)
              :toured      (count toured)
              :touring     (count tour)
              :attract     (boolean attract?)
              :tiles       (tile-cache/stats)})))

(defn ^:export init [api-url-base media-url-base wordpress-url-base img-url-base]
  ;; Before anything creates a tile layer or the map.
  (tile-cache/install!)
  (inertia/install!)
  (limits/install!)
  (tiers/install!)
  (media-cache/keep! [tkevents/attract-video-url])
  (register-handlers! config-handlers)
  (re-frame/dispatch-sync [:boot api-url-base media-url-base wordpress-url-base img-url-base])
  (idle/start!)
  (dev-setup)
  (mount-root))
