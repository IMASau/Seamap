;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.map.utils
  (:require [cemerick.url :as url]
            [imas-seamap.config.personas :as personas-cfg]
            [imas-seamap.map.resolvers :as resolvers]
            [imas-seamap.map.rich-layers :refer [db->ctx enhance-rich-layer layer->rich-layer layer->rich-layer?
                                                 layer->enhanced-rich-layer
                                                 rich-layer->displayed-layer rich-layer->layer-under-point
                                                 rich-layer-fn layer-displayed-layers-lookup]]
            [clojure.string :as string]
            [clojure.set :as set]
            [goog.dom.xml :as gxml]
            [goog.object :as gobject]
            [cljs.spec.alpha :as s]
            [imas-seamap.utils :refer [merge-in select-values first-where url? control->cql-filter]]
            ["proj4" :as proj4]
            [reagent.dom.server :refer [render-to-string]]
            [imas-seamap.interop.leaflet :as leaflet]
            #_[debux.cs.core :refer [dbg] :include-macros true]))


(def ^:private projections
  {"EPSG:4326" (proj4 "+proj=longlat +datum=WGS84 +no_defs +type=crs")
   "EPSG:3857" (proj4 "+proj=merc +a=6378137 +b=6378137 +lat_ts=0 +lon_0=0 +x_0=0 +y_0=0 +k=1 +units=m +nadgrids=@null +wktext +no_defs +type=crs")
   "EPSG:3112" (proj4 "+proj=lcc +lat_0=0 +lon_0=134 +lat_1=-18 +lat_2=-36 +x_0=0 +y_0=0 +ellps=GRS80 +towgs84=0,0,0,0,0,0,0 +units=m +no_defs +type=crs")
   "EPSG:3031" (proj4 "+proj=stere +lat_0=-90 +lat_ts=-71 +lon_0=0 +x_0=0 +y_0=0 +datum=WGS84 +units=m +no_defs +type=crs")})

(defn project-coords
  [coords crs]
  (let [projection (get projections crs)]
    (-> coords clj->js projection.forward js->clj)))

(def ^:private bounds-edge-samples 64)

(defn bounds->projected
  "Projected bounding box enclosing the lat/lng bounds. Projecting just
  two corners isn't enough for curved projections such as EPSG:3112
  (Lambert conformal conic), where the region's extent lies along its
  edges, so we sample each edge and take the extremes."
  [project-fn {:keys [north south east west] :as _bounds}]
  (let [n      bounds-edge-samples
        lerp   (fn [a b i] (+ a (/ (* (- b a) i) n)))
        points (for [i (range (inc n))
                     point [[(lerp west east i) south]
                            [(lerp west east i) north]
                            [west (lerp south north i)]
                            [east (lerp south north i)]]]
                 point)
        [xs ys] (apply map vector (map project-fn points))]
    {:west  (apply min xs)
     :south (apply min ys)
     :east  (apply max xs)
     :north (apply max ys)}))

(defn bounds->str:wms
  "Prepare a string suitable for use in the BBOX parameter for *WMS* queries.
  Note that this has different semantics from WFS, and is version-dependent.
  https://docs.geoserver.org/latest/en/user/services/wms/basics.html#axis-ordering
  For now, we ignore the epsg-code if provided, and assume this is only used with version 1.1"
  ([bounds] (bounds->str:wms 4326 bounds))
  ([_epsg-code {:keys [north south east west] :as _bounds}]
   (assert (or (integer? _epsg-code) (string? _epsg-code)))
   (string/join "," [west south east north])))

(defn bounds->str:wfs
  "Prepare a string suitable for use in the BBOX parameter for *WFS* queries.
  Note that this has different semantics from WMS, and is version-dependent:
  https://docs.geoserver.org/latest/en/user/services/wfs/axis_order.html  "
  ([bounds] (bounds->str:wms 4326 bounds))
  ([epsg-code {:keys [north south east west] :as _bounds}]
   (assert (or (integer? epsg-code) (string? epsg-code)))
   (string/join "," [west south east north (if (integer? epsg-code) (str "EPSG:" epsg-code) epsg-code)])))

(defn bounds->geojson [{:keys [north south east west]}]
  {:type "Polygon"
   :coordinates [[[west south] [west north] [east north] [east south] [west south]]]})

(defn bbox-intersects? [b1 b2]
  ;; Corner case handled here: if either bounds is empty, just return
  ;; true.  Map bounds are populated by leaflet events, and at startup
  ;; we haven't received any such events yet, so the map bounds are
  ;; empty and we would otherwise filter out all (otherwise
  ;; applicable) layers.
  (or (empty? b1)
      (empty? b2)
      (not
       (or (> (:west b1)  (:east b2))
           (< (:east b1)  (:west b2))
           (> (:south b1) (:north b2))
           (< (:north b1) (:south b2))))))

(defn habitat-layer? [layer] (-> layer :category (= :habitat)))

(defn has-time-dimension? [layer] (#{:wms-timeseries} (:layer_type layer)))

(defn ms-to-iso
  "Converts a Unix timestamp in milliseconds (milliseconds since the Unix epoch, 1970-01-01T00:00:00Z) into an ISO 8601 formatted UTC timestamp string.
   
   Args:
   * `epoch-milliseconds`: Milliseconds since the Unix epoch.
  
    Returns: ISO 8601 timestamp (e.g. `\"2026-05-01T06:27:10.336Z\"`)."
  [epoch-milliseconds]
  (-> epoch-milliseconds js/Date. .toISOString))

(defn layer-search-keywords
  "Returns the complete search keywords of a layer, space-separated."
  [categories {:keys [name category layer_name description organisation data_classification keywords]}]
  (let [category-display-name (get-in categories [category :display_name])
        organisation          (or organisation "Ungrouped")
        data_classification   (or data_classification "Ungrouped")]
    (string/join " " [name category category-display-name layer_name description organisation data_classification keywords])))

(defn layer-name
  "Returns the most specific layer name; ie either detail_layer if
  defined, or layer_name otherwise"
  [layer]
  (or (:detail_layer layer)
      (:layer_name layer)))

(defn region-stats-habitat-layer
  "Encapsulate the logic for identifying the region-stats selected
  habitat layer.  This is the one that has been selected (provided it
  is still active), or if there is only a single habitat layer then
  assume that one."
  [{:keys [region-stats] :as db}]
  (let [habitat-layers (filter #(= :habitat (:category %)) (get-in db [:map :active-layers]))]
    (cond
      (= 1 (count habitat-layers)) (first habitat-layers)
      (some #{(:habitat-layer region-stats)} habitat-layers) (:habitat-layer region-stats))))

(defn sort-layers
  [layers sorting-info]
  (letfn [(get-sort [ordering layer] (get-in sorting-info [ordering (ordering layer) 0]))] ; gets the sort key of a value in an ordering in the sorting-info
   (sort-by
    (juxt #(get-sort :category %) #(get-sort :data_classification %) :sort_key)
    #(< %1 %2) ; comparator so nil is always last (instead of first)
    layers)))

(def ^:private type->format-str {:map.layer.download/csv                 "csv"
                                 :map.layer.download/shp                 "shape-zip"
                                 :map.layer.download/geotiff-wms         "image/geotiff"
                                 :map.layer.download/geotiff-wcs         "image/geotiff"
                                 :map.layer.download/netcdf-thredds-http "NetCDF3"
                                 :map.layer.download/geotiff-thredds-wcs "GeoTIFF"})

(def ^:private type->servertype {:map.layer.download/csv         :wfs
                                 :map.layer.download/shp         :api
                                 :map.layer.download/geotiff-wms :wms
                                 :map.layer.download/geotiff-wcs :wcs
                                 :map.layer.download/netcdf-thredds-http  :thredds-http
                                 :map.layer.download/geotiff-thredds-wcs :thredds-wcs})

(defn download-type->str [type-key]
  (get {:map.layer.download/csv                 "CSV"
        :map.layer.download/shp                 "Shapefile"
        :map.layer.download/geotiff-wms         "GeoTIFF"
        :map.layer.download/geotiff-wcs         "GeoTIFF"
        :map.layer.download/netcdf-thredds-http "NetCDF"
        :map.layer.download/geotiff-thredds-wcs "GeoTIFF"}
       type-key))

(defmulti download-link
  "Build the download URL for a layer.  Dispatches on the server type for the
   download-type.  `opts` is a map of
     :api-url-base  base url for the seamap backend (used for clipped shapefiles)
     :time          ISO time string (used for Thredds GeoTIFFs)
     :cql-filter    current CQL filter for the layer, or nil; applied to vector
                    (WFS/WMS) downloads only, since coverage services don't
                    support CQL.  Note the clipped-shapefile backend endpoint
                    doesn't support it either."
  (fn [_layer _bounds download-type _opts] (type->servertype download-type)))

(defmethod download-link :api [{:keys [id] :as layer} bounds download-type {:keys [api-url-base] :as opts}]
  ;; At the moment we still use geoserver for CSV downloads (all), and
  ;; shp downloads of the entire data, ie when bounds arg is nil.
  ;; FIXME: the backend habitat/subset endpoint has no CQL support, so a
  ;; clipped shapefile ignores any active :cql-filter.
  (if-not bounds
    ((get-method download-link :wfs) layer bounds download-type opts)
    (let [base-url (str api-url-base "habitat/subset/")
          bounds-arg (->> bounds (bounds->projected #(project-coords % "EPSG:3112")) (bounds->str:wfs 3112))]
      (-> (url/url base-url)
          (assoc :query {:layer_id id
                         :bounds   bounds-arg
                         :format   "raw"})
          str))))

(defmethod download-link :wfs [{:keys [server_url detail_layer layer_name] :as _layer}
                               bounds
                               download-type
                               {:keys [cql-filter] :as _opts}]
  (-> (url/url server_url)
      (assoc :query {:service      "wfs"
                     :version      "1.1.0"
                     :request      "GetFeature"
                     :outputFormat (type->format-str download-type)
                     :typeName     (or detail_layer layer_name)
                     :srsName      "EPSG:4326"})
      ;; only include bbox when we're requesting a sub-region (there's
      ;; an issue where including the bbox, for the full region,
      ;; causes issues.  I don't think this was always the case, but
      ;; not investigating further)
      (merge-in (when bounds {:query {:bbox (bounds->str:wfs 4326 bounds)}}))
      (merge-in (when cql-filter {:query {:cql_filter cql-filter}}))
      str))

(defmethod download-link :wms [{:keys [server_url detail_layer layer_name bounding_box] :as _layer}
                               bounds
                               download-type
                               {:keys [cql-filter] :as _opts}]
  ;; Crude ratio calculations for approximating image dimensions (note, bbox could be param or layer extent):
  (let [{:keys [north south east west] :as bounds} (or bounds bounding_box)
        ratio (/ (- north south) (- east west))
        width 640]
    (-> (url/url server_url)
        (assoc :query {:service     "wms"
                       :version     "1.1.1"
                       :request     "GetMap"
                       :SRS         "EPSG:4326"
                       :transparent true
                       :bbox        (bounds->str:wms bounds)
                       :format      (type->format-str download-type)
                       :width       width
                       :height      (int (* ratio width))
                       :layers      (or detail_layer layer_name)})
        (merge-in (when cql-filter {:query {:cql_filter cql-filter}}))
        str)))

(defmethod download-link :wcs [{:keys [server_url detail_layer layer_name bounding_box] :as _layer}
                               bounds
                               download-type
                               _opts]
  (let [{:keys [north south east west]} bounds]
    (-> (url/url server_url)
        (assoc :query {:service     "WCS"
                       :version     "2.0.1"
                       :request     "GetCoverage"
                       :compression "DEFLATE"
                       :format      (type->format-str download-type)
                       :coverageId (or detail_layer layer_name)})
        ;; Add bounds params if provided. Can't be part of query dict because 'subset' param is used twice.
        (str (when bounds
               (str "&subset=Lat(" south "," north ")"
                    "&subset=Long(" west "," east ")"
                    "&subsettingCRS=EPSG:4326"))))))

(defmethod download-link :thredds-http
  [{:keys [server_url] :as _layer} _bounds _download-type _opts]
  (->
   (string/replace server_url "/wms/" "/fileServer/")
   url/url
   str))

(defmethod download-link :thredds-wcs
  [{:keys [server_url detail_layer layer_name] :as _layer}
   bounds
   download-type
   {:keys [time] :as _opts}]
  (-> (url/url (string/replace server_url "/wms/" "/wcs/"))
      (assoc :query (merge
                     {:service     "WCS"
                      :version     "1.0.0"
                      :request     "GetCoverage"
                      :coverage    (or detail_layer layer_name)
                      :crs         "OGC:CRS84"
                      :format      (type->format-str download-type)}
                     (when bounds {:bbox (bounds->str:wms bounds)})
                     (when (= download-type :map.layer.download/geotiff-thredds-wcs)
                       {:time time})))
      str))

(defmulti feature-info-response->display
  "Converts a response and info format into readable information for the feature info popup"
  :info-format)

(defmethod feature-info-response->display "text/html"
  [{:keys [response _info-format _layers]}]
  (let [parsed (.parseFromString (js/DOMParser.) response "text/html")
        body  (first (array-seq (.querySelectorAll parsed "body")))
        style  (first (array-seq (.querySelectorAll parsed "style")))] ; only grabs the first style element
    (when (.-firstElementChild body)
      {:style (when style (.-innerHTML style))
       :body (.-innerHTML body)})))

(defmethod feature-info-response->display "application/json"
  [{:keys [response _info-format layers]}]
  (let [title           (->> layers
                             (map :name)
                             (interpose ", ")
                             (apply str))]
    (when (seq (get response "features"))
      {:style
       (str
        ".feature-info-json {"
        "    max-height: 257px;"
        "    overflow-y: auto;"
        "    width: 391px;"
        "}"

        ".feature-info-json table {"
        "    border-spacing: 0;"
        "    width: 100%;"
        "}"

        ".feature-info-json table:not(:last-child) {"
        "    margin-bottom: 10px;"
        "    padding-bottom: 10px;"
        "    border-bottom: 2px dashed rgb(235, 235, 235);"
        "}"

        ".feature-info-json tr:nth-child(odd) {"
        "    background-color: rgb(235, 235, 235);"
        "}"

        ".feature-info-json td {"
        "    padding: 3px 0px 3px 10px;"
        "    vertical-align: top;"
        "}"

        ".feature-info-json h4 {"
        "    width: 100%;"
        "    text-overflow: ellipsis;"
        "    overflow-x: hidden;"
        "}")
       :body
       (render-to-string
        [:div.feature-info-json
         [:h4 title]
         (map-indexed
          (fn [i feature]
            ^{:key i}
            [:table
             (map-indexed
              (fn [j [label value]]
                (let [value (if (seq (str value)) (str value) "-")
                      url?  (url? value)]
                  ^{:key j}
                  [:tr
                   [:td label]
                   [:td
                    (if url?
                      [:a {:href value :target "_blank"} value]
                      value)]]))
              (get feature "properties"))])
          (get response "features"))])})))

(defn hazard-layer-feature-info-response->display
  [response layer]
  (let [title      (:name layer)
        units      (get-in layer [:hazardlayer :human_readable_units])
        doc        (gxml/loadXml response)
        value-node (first (gxml/selectNodes doc "/FeatureInfoResponse/Feature/FeatureInfo/value"))] ; no Feature element when there's no data at the point
    (when value-node
      {:body
       (render-to-string
        [:div
         [:h4 title]
         [:p (str (.-innerHTML value-node) " " units)]])})))

(defmethod feature-info-response->display "text/xml"
  [{:keys [response _info-format layers]}]
  (if (:hazardlayer (first layers))
   (hazard-layer-feature-info-response->display response (first layers))
   (let [title (->> layers
                   (map :name)
                   (interpose ", ")
                   (apply str))
        doc (gxml/loadXml response)
        fields (gxml/selectNodes doc "/esri_wms:FeatureInfoResponse/esri_wms:FIELDS")]
    (when (seq fields)
      {:style
       (str
        ".feature-info-xml {"
        "    max-height: 257px;"
        "    overflow-y: auto;"
        "    width: 391px;"
        "}"

        ".feature-info-xml table {"
        "    border-spacing: 0;"
        "    width: 100%;"
        "}"

        ".feature-info-xml table:not(:last-child) {"
        "    margin-bottom: 10px;"
        "    padding-bottom: 10px;"
        "    border-bottom: 2px dashed rgb(235, 235, 235);"
        "}"

        ".feature-info-xml tr:nth-child(odd) {"
        "    background-color: rgb(235, 235, 235);"
        "}"

        ".feature-info-xml td {"
        "    padding: 3px 0px 3px 10px;"
        "    vertical-align: top;"
        "}"

        ".feature-info-xml h4 {"
        "    width: 100%;"
        "    text-overflow: ellipsis;"
        "    overflow-x: hidden;"
        "}")
       :body
       (render-to-string
        [:div.feature-info-xml
         [:h4 title]
         (map-indexed
          (fn [i node]
            ^{:key i}
            [:table
             (map-indexed
              (fn [j attr]
                (let [value (if (seq (str attr.value)) (str attr.value) "-")
                      url?  (url? value)]
                  ^{:key j}
                  [:tr
                   [:td attr.name]
                   [:td
                    (if url?
                      [:a {:href value :target "_blank"} value]
                      value)]]))
              node.attributes)])
          fields)])}))))

(defmethod feature-info-response->display :default
  [{:keys [_info-format _response _layers]}]
  {:style nil
   :body
   (str
    "<div>"
    "    <h4>No info available</h4>"
    "    Layer summary not configured"
    "</div>")})

(defn sort-by-sort-key
  "Sorts a collection by its sort-key first and its id second."
  [coll]
  (sort-by (juxt #(or (:sort_key %) "zzzzzzzzzz") :id) coll))

(defn normal-latitude
  "Latitude can get pretty wacky if one loops around the entire globe a few times.
   This puts the latitude within the normal latitude range."
  [lat]
  (-> lat
   (+ 180)
   (mod 360)
   (- 180)))

(defn normal-bounds
  "Latitude can get pretty wacky if one loops around the entire globe a few times.
   This puts the bounds within the normal latitude range."
  [{:keys [west _south east _north] :as bounds}]
  (let [east (normal-latitude east)
        west (normal-latitude west)
        east (if (< east west) (+ east 360) east)]
    (assoc bounds :east east :west west)))

(defn layer-visible? [bounds {:keys [bounding_box] :as _layer}]
  (let [{:keys [west south east north]} (normal-bounds bounds)]
    (or
     (empty? bounds) ; if no bounds assume we can see the whole map
     (not (or (> (:south bounding_box) north)
              (< (:north bounding_box) south)
              (> (:west  bounding_box) east)
              (< (:east  bounding_box) west))))))

(defn viewport-layers [{:keys [_west _south _east _north] :as bounds} layers]
  (filter (partial layer-visible? bounds) layers))

(defn latlng-distance [[lng1 lat1] [lng2 lat2]]
  (.distanceTo (leaflet/latlng. lat1 lng1) (leaflet/latlng. lat2 lng2)))

(defn map->bounds [{:keys [west south east north] :as _bounds}]
  [[south west]
   [north east]])

(defn latlng->vec [ll]
  (-> ll
      js->clj
      (select-values ["lat" "lng"])))

(defn bounds->map [bounds]
  {:north (. bounds getNorth)
   :south (. bounds getSouth)
   :east  (. bounds getEast)
   :west  (. bounds getWest)})

(defn leaflet-props [e]
  (let [m    (. e -target)
        zoom (. m getZoom)
        crs  (-> m .-options .-crs)]
    {:zoom   zoom
     :scale  (-> crs (.scale zoom))
     :crs    (.-code crs)
     :size   (-> m (. getSize) (js->clj :keywordize-keys true) (select-keys [:x :y]))
     :center (-> m (. getCenter) latlng->vec)
     :bounds (-> m (. getBounds) bounds->map)}))

(defn mouseevent->coords [e]
  (merge
   (-> e
       ;; Note need to round; fractional offsets (eg as in wordpress
       ;; navbar) cause fractional x/y which causes geoserver to
       ;; return errors in GetFeatureInfo
       (.. -containerPoint round)
       (js->clj :keywordize-keys true)
       (select-keys [:x :y]))
   (-> e
       (. -latlng)
       (js->clj :keywordize-keys true)
       (select-keys [:lat :lng]))))

(defn init-layer-legend-status
  "The [:layer-state :legend-shown] set: the ids in `legend-ids` (eg from a saved
   state) that are known layers."
  [layers legend-ids]
  (let [known (into #{} (map :id) layers)]
    (into #{} (filter known) legend-ids)))

(defn init-layer-opacities
  "The [:layer-state :opacity] map {layer-id opacity}: the entries of
   `opacity-maps` (eg from a saved state) whose layer is known."
  [layers opacity-maps]
  (let [known (into #{} (map :id) layers)]
    (into {} (filter (comp known key)) opacity-maps)))

(defn visible-layers
  "Shows only layers which should be visible from the map."
  [{:keys [hidden-layers active-layers]}]
  (remove #(hidden-layers %) active-layers))

#_(defn has-active-layers?
  "utility to simplify a check for any active layers (we want to disable
  some behaviour if there are no layers active, for example)"
  [{:keys [map] :as _db}]
  (-> map :active-layers seq))

(defn has-visible-habitat-layers?
  "Utility to simplify a check for any visible habitat layers."
  [{:keys [map] :as _db}]
  (->>
   (visible-layers map)
   (filter #(= (:category %) :habitat))
   seq boolean))

(defn displayed-layers-lookup
  "The {catalogue-layer-id displayed-layer} lookup for a map, read from app-db: the
   event-handler counterpart of the :map.layer/displayed-layers-lookup
   subscription. Rich layers resolve to their selected view, then the active
   displayed-layer resolvers apply (see imas-seamap.map.resolvers)."
  ([db] (displayed-layers-lookup db nil))
  ([db map-id]
   (let [features (personas-cfg/effective-features db)
         lookup   (layer-displayed-layers-lookup (get-in db [:map :layers]) (rich-layer-fn db))]
     (resolvers/apply-resolvers lookup features map-id (resolvers/inputs features db map-id)))))

; TODO: Refactor so that `db` isn't a necessary argument
(defn displayed-layers-under-point
  "From the list of visible layers on the map, get the layers displayed on the map
   under the current point.

   The current point can matter for things like split view layers. The result is
   then passed through the displayed-layer resolvers for `map-id` (a layer the
   resolvers don't know is returned as is)."
  ([visible-layers point db] (displayed-layers-under-point visible-layers point db nil))
  ([visible-layers point db map-id]
   (let [ctx    (db->ctx db)
         lookup (displayed-layers-lookup db map-id)]
     (map
      (fn [layer]
        (let [under-point (if (layer->rich-layer? layer ctx)
                            (rich-layer->layer-under-point (layer->rich-layer layer ctx) point ctx)
                            layer)]
          (get lookup (:id under-point) under-point)))
      visible-layers))))

(defn layer->dynamic-pills
  "Returns the dynamic pills for a layer."
  [{:keys [id] :as _layer} {:keys [dynamic-pills]}]
  (filter
   (fn [{:keys [layers] :as _dynamic-pill}]
     (some #{id} (set (map :layer layers))))
   dynamic-pills))

(defn ->dynamic-pill [{:keys [id region-control] :as dynamic-pill} {:keys [layers-by-id active-layers dp-states dp-async-datas open-pill] :as ctx}]
  (let [value (get-in dp-states [id :region-control :value])
        active-layers
        (let [dp-layer-ids (set (map :layer (:layers dynamic-pill)))
              active-ids   (set/intersection dp-layer-ids (set (map :id active-layers)))]
          (keep layers-by-id active-ids))
        enhanced-rich-layers (map #(layer->enhanced-rich-layer % ctx) active-layers) ; nil for plain layers
        displayed-layers     (map (fn [layer rich-layer] (or (:displayed-layer rich-layer) layer)) active-layers enhanced-rich-layers)
        displayed-rich-layer-filters ; effective (branch-resolved) control values, aligned with displayed-layers
        (mapv #(not-empty (into {} (map (juxt :cql-property :value)) (:controls %))) enhanced-rich-layers)
        active-layers-metadata (map (fn [layer] (:metadata (first-where #(= (:layer %) (:id layer)) (:layers dynamic-pill)))) active-layers)]
    (->
     dynamic-pill
     (merge (get dp-states id))
     (merge (get dp-async-datas id))
     (assoc
      :region-control
      (->
       region-control
       (merge (get-in dp-states [id :region-control]))
       (merge (get-in dp-async-datas [id :region-control]))))
     (assoc
      :expanded?
      (=
       open-pill
       (str "dynamic-pill-" id)))
     (assoc :active-layers active-layers)
     (assoc :active-layers-metadata active-layers-metadata)
     (assoc :displayed-layers displayed-layers)
     (assoc :cql-filter (control->cql-filter region-control value))
     (assoc :displayed-rich-layer-filters displayed-rich-layer-filters))))

(defn layer->cql-filter
  "Returns the CQL filter for a layer."
  [{layer-cql-filter :filter :as layer} ctx]
  (let [rich-layer-cql-filter     (:cql-filter (enhance-rich-layer (layer->rich-layer layer ctx) ctx)) ; string or nil
        layer-cql-filter          (:filter (rich-layer->displayed-layer layer ctx))
        dynamic-pills-cql-filters (filter identity (map #(:cql-filter (->dynamic-pill % ctx)) (layer->dynamic-pills layer ctx))) ; list of strings
        cql-filters
        (cond-> dynamic-pills-cql-filters
          (seq rich-layer-cql-filter) (conj rich-layer-cql-filter) ; if rich-layer cql filter exists, add it
          (seq layer-cql-filter)      (conj layer-cql-filter))     ; if layer cql filter exists, add it
        cql-filter (apply str (interpose " AND " cql-filters))] ; combine with AND
    (when (seq cql-filter) cql-filter))) ; return nil if no filter

(defn enhanced->cql-filter
  "Like layer->cql-filter, but reads pre-enhanced rich-layer data (see the
   ::enhanced-rich-layers sub) instead of enhancing on the fly, and computes the
   dynamic-pill filters directly from pill config and state rather than via the
   full ->dynamic-pill enhancement."
  [{layer-cql-filter :filter :as layer} enhanced-rich-layer dynamic-pills dp-states]
  (let [rich-layer-cql-filter     (:cql-filter enhanced-rich-layer) ; string or nil
        layer-cql-filter          (:filter (or (:displayed-layer enhanced-rich-layer) layer))
        dynamic-pills-cql-filters (->> (layer->dynamic-pills layer {:dynamic-pills dynamic-pills})
                                       (map (fn [{:keys [id region-control]}]
                                              (control->cql-filter region-control (get-in dp-states [id :region-control :value]))))
                                       (filter identity)) ; list of strings
        cql-filters
        (cond-> dynamic-pills-cql-filters
          (seq rich-layer-cql-filter) (conj rich-layer-cql-filter) ; if rich-layer cql filter exists, add it
          (seq layer-cql-filter)      (conj layer-cql-filter))     ; if layer cql filter exists, add it
        cql-filter (apply str (interpose " AND " cql-filters))] ; combine with AND
    (when (seq cql-filter) cql-filter))) ; return nil if no filter

(defn- get-divider-x
  "Gets the current x-coordinate (Leaflet container point) of the side-by-side view divider. nil if no divider is active"
  [db]
  (get-in db [:display :split-layer-container-x]))

(defn which-side-of-divider
  "Accepts a lat-lon point and returns :left, :right, and nil depending on if the point is on left or right side of the side-by-side divider (nil if no divider)"
  [{:keys [lat lng] :as _point} db]
  (when-let [leaflet-map (get-in db [:map :leaflet-map])]
    (let [divider-x (get-divider-x db)
          point-x (-> leaflet-map (.latLngToContainerPoint (leaflet/latlng. lat lng)) .-x)]
      (when divider-x
        (if (> point-x divider-x) :right :left)))))

(defn popup-visible?
  "Is there a popup visibly open on the map?
   If there's no popup (i.e. user hasn't clicked on the map for a feature popup
   *or* they have clicked on the map but then dismissed the feature popup) then
   this is false.
   If the user *has* opened a feature popup, but it's obscured because it's
   currently on the wrong side of a side-by-side view divider, then this is also
   false.
   If there is a popup the user has opened, and they can currently see it, and
   they haven't yet dismissed it, then this is true."
  [db]
  (boolean
   (when-let [{:keys [location show? side-of-divider]} (:feature db)]
    (let [current-side-of-divider (which-side-of-divider location db)]
      (and show? (= current-side-of-divider side-of-divider))))))

(defn- make-re
  "Given a list of words to match, construct a regexp that matches all
  of them, in any order.  That is, [\"one\" \"two\"] should match both
  \"onetwo\" and \"twoone\"."
  [words]
  (re-pattern
   (str "(?i)^"
        (string/join (map #(str "(?=.*" % ")") words))
        ".*$")))

(defn match-layer
  "Given a string of search words, attempt to match them *all* against
  a layer (designed so it can be used to filter a list of layers, in
  conjunction with partial)."
  [filter-text categories layer]
  (if-let [search-re (try
                       (-> filter-text string/trim (string/split #"\s+") make-re)
                       (catch :default e nil))]
    (re-find search-re (layer-search-keywords categories layer))
    false))

(defn layer-downloadable?
  "Predicate for if a layer supports downloading"
  [{:keys [download_format] :as _layer}]
  (not (string/blank? download_format)))
