;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.map.views
  (:require [clojure.string :as string]
            [reagent.core :as reagent]
            [re-frame.core :as re-frame]
            [imas-seamap.blueprint :as b]
            [imas-seamap.utils :refer [create-shadow-dom-element format-number] :include-macros true]
            [imas-seamap.map.subs :as msubs]
            [imas-seamap.map.utils :refer [bounds->geojson map->bounds bounds->map]]
            [imas-seamap.interop.leaflet :as leaflet]
            ["esri-leaflet-renderers"]
            #_[debux.cs.core :refer [dbg] :include-macros true]))

(defn point->latlng [[x y]] {:lat y :lng x})

(defn point-distance [[x1 y1 :as _p1] [x2 y2 :as _p2]]
  (let [xd (- x2 x1) yd (- y2 y1)]
    (js/Math.sqrt (+ (* xd xd) (* yd yd)))))

;;; Rather round-about logic: we want to attach a callback based on a
;;; specific layer, but because closure are created fresh they fail
;;; equality tests and thus the map re-renders, causing flickering.
;;; So, we take the raw event instead, pick out enough info to
;;; identify the layer, and then dispatch.
;;; We could actually rely on the event handler (:load-start, etc)
;;; looking up the layer itself, as a slight efficiency, but until
;;; it's necessary I prefer the API consistency of passing the layer
;;; to the dispatch.
(defn event->layer-tuple [e]
  (let [target (. e -target)]
    [(. target -_url)
     (.. target -options -layers)]))
(defn on-load-start [e]
  (let [lt (event->layer-tuple e)
        layer (-> @(re-frame/subscribe [:map.layers/lookup]) (get lt))]
    (re-frame/dispatch [:map.layer/load-start layer])))
(defn on-tile-load-start [e]
  (let [lt (event->layer-tuple e)
        layer (-> @(re-frame/subscribe [:map.layers/lookup]) (get lt))]
    (re-frame/dispatch [:map.layer/tile-load-start layer])))
(defn on-tile-error [e]
  (let [lt (event->layer-tuple e)
        layer (-> @(re-frame/subscribe [:map.layers/lookup]) (get lt))]
    (re-frame/dispatch [:map.layer/load-error layer])))
(defn on-load-end   [e]
  (let [lt (event->layer-tuple e)
        layer (-> @(re-frame/subscribe [:map.layers/lookup]) (get lt))]
    (re-frame/dispatch [:map.layer/load-finished layer])))

(defn draw-transect-control []
  [leaflet/feature-group
   [leaflet/edit-control
    {:draw {:rectangle    false
            :circle       false
            :marker       false
            :circlemarker false
            :polygon      false
            :polyline     {:allowIntersection false
                           :metric            "metric"}}
     :ref  (fn [e]
             ;; Unfortunately, until we get react-leaflet-draw working with the latest version
             ;; of react-leaflet, we have to deal with missing our onMount event, and instead
             ;; have to make-do with waiting and then dispatching after 100ms.
             (js/setTimeout
              (fn []
                (try
                  (.. e -_toolbars -draw -_modes -polyline -handler enable)
                  (catch :default _ nil))
                (try
                  (.. e -_map (once "draw:drawstop" #(re-frame/dispatch [:transect.draw/disable])))
                  (catch :default _ nil))
                (try
                  (.. e -_map (once "draw:created" #(re-frame/dispatch [:transect/query (-> % (.. -layer toGeoJSON) (js->clj :keywordize-keys true))])))
                  (catch :default _ nil)))
              100))}]])

(defn draw-region-control []
  [leaflet/feature-group
   [leaflet/edit-control
    {:draw {:rectangle    true
            :circle       false
            :marker       false
            :circlemarker false
            :polygon      false
            :polyline     false}
     :ref  (fn [e]
             ;; Unfortunately, until we get react-leaflet-draw working with the latest version
             ;; of react-leaflet, we have to deal with missing our onMount event, and instead
             ;; have to make-do with waiting and then dispatching after 100ms.
             (js/setTimeout
              (fn []
                (try
                  (.. e -_toolbars -draw -_modes -rectangle -handler enable)
                  (catch :default _ nil))
                (try
                  (.. e -_map (once "draw:drawstop" #(re-frame/dispatch [:map.layer.selection/disable])))
                  (catch :default _ nil))
                (try
                  (.. e -_map (once "draw:created" #(re-frame/dispatch [:map.layer.selection/finalise (-> % (.. -layer getBounds) bounds->map)])))
                  (catch :default _ nil)))
              100))}]])

(defn- element-dimensions [element]
  {:x (.-offsetWidth element) :y (.-offsetHeight element)})

(defn- popup-dimensions [element]
  (->
   (element-dimensions element)
   (update :x + (* 2 30))   ; add horizontal padding
   (update :y + (* 2 27)))) ; add vertical padding

(defn popup-contents [{:keys [status responses]}]
  (case status
    :feature-info/waiting        [b/non-ideal-state
                                  {:icon (reagent/as-element [b/spinner {:intent "success"}])}]
    
    :feature-info/none-queryable [b/non-ideal-state
                                  {:title       "Invalid Info"
                                   :description "Could not query the external data provider"
                                   :icon        "warning-sign"
                                   :ref         #(when % (re-frame/dispatch [:map/set-popup-dimensions {:x 305 :y 210}]))}] ; hardcoded popup contents size because we can't get the size of react elements
    
    :feature-info/error          [b/non-ideal-state
                                  {:title "Server Error"
                                   :icon  "error"
                                   :ref   #(when % (re-frame/dispatch [:map/set-popup-dimensions {:x 305 :y 210}]))}] ; hardcoded popup contents size because we can't get the size of react elements
    
    ;; Default; we have actual content:
    [:div
     {:ref
      (fn [element]
        (when element
          (set! (.-innerHTML element) nil)
          (doseq [{:keys [_body _style] :as response} responses]
            (.appendChild element (create-shadow-dom-element response)))
          (re-frame/dispatch [:map/set-popup-dimensions (popup-dimensions element)])))}]))

(defn- leaflet-popup
  "A Leaflet popup whose props are created once, when the component mounts.

   react-leaflet's Popup closes and reopens the Leaflet popup (remounting its
   contents) whenever its position prop changes by reference, and rebinds its
   event handlers whenever they change by reference. Reagent converts the props to
   new JS objects every render, so if built each render, every change to the
   popup contents (eg a refreshed value) would make the popup flicker. The popup
   is keyed on location and status, so these props don't change for its lifetime."
  [{:keys [location status map-id popup-id]} & _children]
  (let [position       (clj->js location)
        event-handlers (clj->js
                        ;; Leaflet's built-in close button ("x") closes the popup without telling us,
                        ;; leaving app-state thinking it's still open. Pass this popup's identity so
                        ;; destroy-popup can ignore remove events from popups that are merely being
                        ;; replaced (eg the "waiting" spinner unmounting when results arrive).
                        ;; map-id says which map the popup is on, for apps with independent maps:
                        {:remove #(re-frame/dispatch [:map/popup-closed popup-id map-id])})]
    (fn [_props & children]
      (into
       [leaflet/popup
        {:position      position
         :max-width     "100%"
         :auto-pan      false
         :class         (when (= status :feature-info/waiting) "waiting")
         :eventHandlers event-handlers}]
       children))))

(defn popup [{:keys [has-info? responses location status show? map-id] :as _feature-info}]
  (when (and show? has-info?)
    ;; Key forces creation of new node; otherwise it's closed but not reopened with new content:
    (let [popup-id (str location status)]
      ^{:key popup-id}
      [leaflet-popup
       {:location location :status status :map-id map-id :popup-id popup-id}
       ^{:key (str status responses)} [popup-contents {:status status :responses responses}]])))

(defn distance-tooltip []
  (let [{:keys [x y] :as mouse-pos} @(re-frame/subscribe [:ui/mouse-pos])
        {:keys [distance]}          @(re-frame/subscribe [:transect/info])
        visible? (and mouse-pos distance)]
    [:div.leaflet-draw-tooltip.distance-tooltip
     {:style {:visibility (if visible? "visible" "hidden")
              :transform  (str "translate3d(" x "px, " y "px, 0px)")
              :z-index    700}}
     (if (> distance 1000)
       (str (format-number (/ distance 1000) 2) "km")
       (str (format-number distance 0) "m"))]))

(defmulti layer-component (comp :layer_type :displayed-layer))

(defmethod layer-component :wms
  [{:keys [boundary-filter layer-opacities layer cql-filter] {:keys [server_url layer_name style hazardlayer]} :displayed-layer}]
  [leaflet/wms-layer
   (merge
    {:url              server_url
     :layers           layer_name
     :eventHandlers
     {:loading       on-load-start
      :tileloadstart on-tile-load-start
      :tileerror     on-tile-error
      :load          on-load-end} ; sometimes results in tile query errors: https://github.com/PaulLeCam/react-leaflet/issues/626
     :transparent      true
     :opacity          (/ (layer-opacities layer) 100)
     :tiled            true
     :format           "image/png"}
    (when style {:styles style})
    (when boundary-filter (boundary-filter layer))
    (when cql-filter {:cql_filter cql-filter})
    (when hazardlayer
      {:styles (str "default-scalar/" (:color_palette hazardlayer))
       :colorscalerange (str (:color_scale_range_min hazardlayer) "," (:color_scale_range_max hazardlayer))
       :abovemaxcolor (:above_max_color hazardlayer)
       :belowmincolor (:below_min_color hazardlayer)}))])

(defmethod layer-component :tile
  [{:keys [layer-opacities layer] {:keys [server_url]} :displayed-layer}]
  [leaflet/tile-layer
   {:url              server_url
    :eventHandlers
    {:loading       on-load-start
     :tileloadstart on-tile-load-start
     :tileerror     on-tile-error
     :load          on-load-end} ; sometimes results in tile query errors: https://github.com/PaulLeCam/react-leaflet/issues/626
    :transparent      true
    :opacity          (/ (layer-opacities layer) 100)
    :tiled            true
    :format           "image/png"}])

(defmethod layer-component :feature
  [{:keys [layer-opacities layer] {:keys [server_url]} :displayed-layer}]
  [leaflet/feature-layer
   {:url     server_url
    :opacity (/ (layer-opacities layer) 100)
    :eventHandlers
    {:loading       #(re-frame/dispatch [:map.layer/load-start layer])
     :tileloadstart #(re-frame/dispatch [:map.layer/tile-load-start layer])
     :tileerror     #(re-frame/dispatch [:map.layer/load-error layer])
     :load          #(re-frame/dispatch [:map.layer/load-finished layer])}}]) ; sometimes results in tile query errors: https://github.com/PaulLeCam/react-leaflet/issues/626

(defmethod layer-component :map-server
  [{:keys [layer-opacities layer] {:keys [server_url]} :displayed-layer}]
  (let [layer-server-id (last (string/split server_url "/"))
        url (string/join "/" (butlast (string/split server_url "/")))]
    [leaflet/dynamic-map-layer
     {:url             url
      :layers          [layer-server-id]
      :f               "image"
      :opacity          (/ (layer-opacities layer) 100)
      :eventHandlers
      {:loading       #(re-frame/dispatch [:map.layer/load-start layer])
       :tileloadstart #(re-frame/dispatch [:map.layer/tile-load-start layer])
       :tileerror     #(re-frame/dispatch [:map.layer/load-error layer])
       :load          #(re-frame/dispatch [:map.layer/load-finished layer])}}])) ; sometimes results in tile query errors: https://github.com/PaulLeCam/react-leaflet/issues/626

(defmethod layer-component :esri-vector-tile
  [{:keys [layer-opacities layer] {:keys [server_url]} :displayed-layer}]
  [leaflet/vector-tile-layer
   {:url     server_url
    :opacity (/ (layer-opacities layer) 100)
    :eventHandlers
       {:loading       #(re-frame/dispatch [:map.layer/load-start layer])
        :tileloadstart #(re-frame/dispatch [:map.layer/tile-load-start layer])
        :tileerror     #(re-frame/dispatch [:map.layer/load-error layer])
        :load          #(re-frame/dispatch [:map.layer/load-finished layer])}}])

(defmethod layer-component :esri-image-map
  [{:keys [layer-opacities layer] {:keys [server_url]} :displayed-layer}]
  [leaflet/esri-image-map-layer
   {:url             server_url
    :opacity          (/ (layer-opacities layer) 100)
    :eventHandlers
    {:loading       #(re-frame/dispatch [:map.layer/load-start layer])
     :tileloadstart #(re-frame/dispatch [:map.layer/tile-load-start layer])
     :tileerror     #(re-frame/dispatch [:map.layer/load-error layer])
     :load          #(re-frame/dispatch [:map.layer/load-finished layer])}}])

(defmethod layer-component :wms-non-tiled
  [{:keys [boundary-filter layer-opacities layer cql-filter] {:keys [server_url layer_name style]} :displayed-layer}]
  [leaflet/non-tiled-layer
   (merge
    {:url              server_url
     :layers           layer_name
     :eventHandlers
     {:loading       #(re-frame/dispatch [:map.layer/load-start layer])
      :tileloadstart #(re-frame/dispatch [:map.layer/tile-load-start layer])
      :tileerror     #(re-frame/dispatch [:map.layer/load-error layer])
      :load          #(re-frame/dispatch [:map.layer/load-finished layer])}
     :transparent      true
     :opacity          (/ (layer-opacities layer) 100)
     :tiled            true
     :format           "image/png"
     :cross-origin     "anonymous"}
    (when style {:styles style})
    (when boundary-filter (boundary-filter layer))
    (when cql-filter {:cql_filter cql-filter}))])

(defmethod layer-component :wms-timeseries
  [{:keys [boundary-filter layer-opacities layer cql-filter] {:keys [server_url layer_name style hazardlayer]} :displayed-layer}]
  (let [{:keys [color-scale-range-min color-scale-range-max]} (when hazardlayer @(re-frame/subscribe [:map.layers.hazard-layers/color-scale-range layer]))] ; sub is only registered in Natural Hazards Atlas
    [leaflet/wms-timeseries-layer
     (merge
      {:url              server_url
       :layers           layer_name
       :eventHandlers
       {:loading       on-load-start
        :tileloadstart on-tile-load-start
        :tileerror     on-tile-error
        :load          on-load-end} ; sometimes results in tile query errors: https://github.com/PaulLeCam/react-leaflet/issues/626
       :transparent      true
       :opacity          (/ (layer-opacities layer) 100)
       :tiled            true
       :format           "image/png"}
      (when style {:styles style})
      (when boundary-filter (boundary-filter layer))
      (when cql-filter {:cql_filter cql-filter})
      (when hazardlayer
        {:colorscalerange (str color-scale-range-min "," color-scale-range-max)
         :abovemaxcolor (:above_max_color hazardlayer)
         :belowmincolor (:below_min_color hazardlayer)}))]))

(defmethod layer-component :wmts
  [{:keys [layer-opacities layer] {:keys [server_url layer_name]} :displayed-layer}]
  [leaflet/wmts-layer
   {:url server_url
    :layer layer_name
    :useGetCapabilities true
    :opacity (/ (layer-opacities layer) 100)}])

(defmulti basemap-layer-component :layer_type)

(defmethod basemap-layer-component :tile
 [{:keys [server_url attribution]}]
 [leaflet/tile-layer
  {:url             server_url
   :attribution     attribution
   :referrer-policy "origin"}]) ; ISA-702: including referrer-policy header, because OSM requires it: https://operations.osmfoundation.org/policies/tiles/

(defmethod basemap-layer-component :vector
  [{:keys [server_url attribution]}]
  [leaflet/vector-tile-layer {:url server_url :attribution attribution}])

(defmethod basemap-layer-component :wms
  [{:keys [server_url attribution layer_name]}]
  [leaflet/wms-layer
   {:url         server_url
    :attribution attribution
    :layers      layer_name
    :transparent true
    :tiled       true
    :format      "image/png"}])

(defmethod basemap-layer-component :wmts
  [{:keys [server_url attribution layer_name]}]
  [leaflet/wmts-layer
   {:url server_url
    :attribution attribution
    :layer layer_name
    :useGetCapabilities true}])

(defn side-by-side-layer
  "Renders a side-by-side comparison of two layers within the layer stack.

   Creates two Leaflet panes (left and right) that each contain a layer-component,
   along with the interactive side-by-side divider control. Uses the same z-index
   based stacking and takes the same rendering parameters (layer-opacities, cql-filter,
   boundary-filter) as other layers in the map."
  [{:keys [_layer _boundary-filter _layer-opacities _cql-filter-fn _z-index _rich-layer-fn]}]
  (let [left-pane  (reagent/atom nil)
        right-pane (reagent/atom nil)]
    (fn [{:keys [layer boundary-filter layer-opacities cql-filter-fn z-index rich-layer-fn]}]
      (let [{:keys [side-by-side-views-selected side-by-side-views-left-label-text side-by-side-views-right-label-text] :as rich-layer} (rich-layer-fn layer)
            left-layer  (or (:displayed-layer rich-layer) layer)
            right-layer (:layer side-by-side-views-selected)]
        ^{:key (str (:id left-layer) (:id right-layer) z-index)}
        [:<>
         [leaflet/pane
          {:ref   #(reset! left-pane %)
           :name  (str (random-uuid) (.now js/Date))
           :style {:z-index z-index}}
          [layer-component
           {:layer           layer
            :displayed-layer left-layer
            :boundary-filter boundary-filter
            :layer-opacities layer-opacities
            :cql-filter      (cql-filter-fn layer)}]]
         [leaflet/pane
          {:ref   #(reset! right-pane %)
           :name  (str (random-uuid) (.now js/Date))
           :style {:z-index z-index}}
          [layer-component
           {:layer           layer
            :displayed-layer right-layer
            :boundary-filter boundary-filter
            :layer-opacities layer-opacities
            :cql-filter      (cql-filter-fn layer)}]]
         [leaflet/side-by-side
          {:left-pane        @left-pane
           :right-pane       @right-pane
           :left-label-text  side-by-side-views-left-label-text
           :right-label-text side-by-side-views-right-label-text
           :on-range-updated #(re-frame/dispatch [:ui/split-layer-range-value %1 %2])
           :range-value      @(re-frame/subscribe [:ui/split-layer-range-value])}]]))))

(defn basemap-layers []
  (let [{:keys [grouped-base-layers active-base-layer]} @(re-frame/subscribe [:map/base-layers])]
    [:<>
     ;; When the current active layer is a vector tile layer, display the default
     ;; basemap layer underneath, since vector tile layers don't support printing.
     (when (= (:layer_type active-base-layer) :vector)
       [leaflet/pane {:name (str (random-uuid) (.now js/Date)) :style {:z-index -1}}
        [basemap-layer-component (first grouped-base-layers)]])

     ;; Basemap layer
     (when active-base-layer ; Don't render unless we have a basemap
       ^{:key (str active-base-layer)} ; Key changes with each basemap, so the layer re-renders
       [leaflet/pane {:name (str (random-uuid) (.now js/Date)) :style {:z-index 0}}
        [basemap-layer-component active-base-layer]])

     ;; Additional basemap layers
     (map-indexed
      (fn [i {:keys [id] :as base-layer}]
        ^{:key (str id (+ i 1))}
        [leaflet/pane {:name (str (random-uuid) (.now js/Date)) :style {:z-index (+ i 1)}}
         [basemap-layer-component base-layer]])
      (:layers active-base-layer))]))

(defn catalogue-layers [{:keys [map-id]}]
  (let [{:keys [visible-layers rich-layers-by-layer-id]} @(re-frame/subscribe [:map/layers])
        rich-layer-fn               #(get rich-layers-by-layer-id (:id %))
        opacities                   @(re-frame/subscribe [::msubs/layer-opacities])
        cql-filters                 @(re-frame/subscribe [::msubs/cql-filters])
        layer-opacities             #(get opacities (:id %) 100)
        cql-filter-fn               #(get cql-filters (:id %))
        ;; Only include map-id in the query when there is one, so the single-map
        ;; case shares its cached subscription with the other consumers of
        ;; [:map.layer/displayed-layers-lookup]:
        displayed-layers-lookup     @(re-frame/subscribe (if map-id
                                                           [:map.layer/displayed-layers-lookup map-id]
                                                           [:map.layer/displayed-layers-lookup]))
        {:keys [active-base-layer]} @(re-frame/subscribe [:map/base-layers])
        ;; Only subscribe to boundary-filter if state-of-knowledge feature is enabled
        has-sok?                    @(re-frame/subscribe [:feature/enabled? :feature/state-of-knowledge])
        boundary-filter             (when has-sok?
                                      @(re-frame/subscribe [:sok/boundary-layer-filter]))]
    [:<>
     (map-indexed
      (fn [i layer]
        (let [rich-layer (rich-layer-fn layer)
              {:keys [id server_url layer_name] :as displayed-layer} (get displayed-layers-lookup layer)
              z-index (+ i 1 (count (:layers active-base-layer)))]
          ;; If there's a visible split layer (i.e. side-by-side comparison), then we want to
          ;; display two panes (left and right) for the two layers, and the side-by-side
          ;; control for sliding between the two layers.
          ;; If there's only one layer, then we render a single pane and layer.
          ^{:key (str id server_url layer_name z-index)}
          [:<>
           ;; A layer without a server URL has nothing to display (e.g. a Natural Hazards
           ;; Atlas hazard layer with no dataset for the current view), and Leaflet
           ;; would request the missing URL as "null".
           (when server_url
             (if (:side-by-side-views-selected rich-layer)
               [side-by-side-layer
                {:layer           layer
                 :boundary-filter boundary-filter
                 :layer-opacities layer-opacities
                 :cql-filter-fn   cql-filter-fn
                 :z-index         z-index
                 :rich-layer-fn   rich-layer-fn}]
               [leaflet/pane {:name (str (random-uuid) (.now js/Date)) :style {:z-index z-index}}
                [layer-component
                 {:layer           layer
                  :displayed-layer displayed-layer
                  :boundary-filter boundary-filter
                  :layer-opacities layer-opacities
                  :cql-filter      (cql-filter-fn layer)}]]))]))
      visible-layers)]))

(defn time-dimension-slider
  "Leaflet TimeDimension control, shown while a time-series layer is active.

   Only mounted when :feature/time-dimension is enabled, because the :map.time/*
   subscriptions it needs are only registered by those deployments."
  []
  (when @(re-frame/subscribe [:map.time/show-time-slider?])
    [:f> leaflet/time-dimension-control
     {:time-dimension
      {:ref #(re-frame/dispatch [:map.time/time-dimension-ref %])
       :defaultTime @(re-frame/subscribe [:map.time/current-time])}
      :auto-play false
      :playerOptions
      {:buffer 10
       :transitionTime 500
       :startOver true}}]))

(def default-map-controls
  "Leaflet controls on the map unless the deployment's [:layout :map-controls]
   says otherwise. Entries are a keyword, or [keyword opts] to override options
   such as :position."
  [:coordinates :scale-factor :scale])

(defn- map-control [entry]
  (let [[k opts] (if (vector? entry) entry [entry {}])]
    (case k
      :coordinates  [leaflet/coordinates-control
                     (merge {:decimals 2
                             :labelTemplateLat "{y}"
                             :labelTemplateLng "{x}"
                             :useLatLngOrder   true
                             :enableUserInput  false}
                            opts)]
      :scale-factor [leaflet/scale-factor-control (merge {:position "bottomright"} opts)]
      :scale        [leaflet/scale-control (merge {:position "bottomright"} opts)]
      (do (js/console.error "Unknown map control" (str k)) nil))))

(defn map-component []
  (let [{:keys [center zoom bounds crs min-zoom max-zoom]} @(re-frame/subscribe [:map/props])
        map-controls                                (or (:map-controls @(re-frame/subscribe [:layout/config])) default-map-controls)
        time-dimension?                             @(re-frame/subscribe [:feature/enabled? :feature/time-dimension])
        feature-info                                @(re-frame/subscribe [:map.feature/info])
        {:keys [query mouse-loc] :as transect-info} @(re-frame/subscribe [:transect/info])
        {:keys [region] :as region-info}            @(re-frame/subscribe [:map.layer.selection/info])]
    [leaflet/map-container
     (merge
      {:id                   "map"
       :crs                  (if crs
                               (leaflet/crs-from-keyword crs)
                               leaflet/crs-epsg3857)
       :preferCanvas         true
       :use-fly-to           false
       :center               center
       :zoom                 zoom
       :zoomControl          true
       :minZoom              (or min-zoom 2)
       :keyboard             false ; handled externally
       :close-popup-on-click false ; We'll handle that ourselves
       :ref                  #(when % (re-frame/dispatch [:map/update-leaflet-map %]))} ; obtain a reference to the leaflet map in re-frame state, so we can call leaflet map methods from anywhere in the app
      (when max-zoom {:maxZoom max-zoom}) ; e.g. Antarctica's polar CRS only defines resolutions up to 15 (ISA-657)
      (when (seq bounds) {:bounds (map->bounds bounds)}))
    
     [basemap-layers]
     [catalogue-layers]
    
     (when query
       [leaflet/geojson-layer {:data (clj->js query)}])
     (when region
       [leaflet/geojson-layer {:data (clj->js (bounds->geojson region))}])
     (when (and query mouse-loc)
       [leaflet/circle-marker {:center      mouse-loc
                               :radius      3
                               :fillColor   "#3f8ffa"
                               :color       "#3f8ffa"
                               :opacity     1
                               :fillOpacity 1}])
    
     (when (:drawing? transect-info)
       [draw-transect-control])
     (when (:selecting? region-info)
       [draw-region-control])
    
     (into [:<>] (map map-control map-controls))

     (when time-dimension?
       [time-dimension-slider])
    
     [distance-tooltip]
    
     [popup feature-info]]))
