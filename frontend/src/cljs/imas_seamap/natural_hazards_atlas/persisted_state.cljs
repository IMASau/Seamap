;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.natural-hazards-atlas.persisted-state
  "Natural Hazards Atlas URL-hash / autosave encoding: as imas-seamap.persisted-state
   without state of knowledge or pinned legends, plus the current view (CMIP
   phase, model, scenario, season, time period), the side-by-side map state and
   the second map's independent copies of both.
   Dependency-free so it can be unit-tested in node."
  (:require [clojure.set :refer [rename-keys]]
            [goog.crypt.base64 :as b64]
            [cognitect.transit :as t]
            [imas-seamap.state-paths :refer [select-keys* independent-map-state-path
                                             get-independent-map-state assoc-independent-map-state]]))

(defn encode-state
  "Returns a string suitable for storing in the URL's hash"
  [{:keys [story-maps] map-state :map :as db}]
  (let [pruned-map (-> (select-keys*
                        map-state
                        [[:rich-layers :states]
                         :center
                         :zoom
                         :active-layers
                         :active-base-layer
                         :viewport-only?
                         :bounds])
                       (rename-keys {:active-layers :active :active-base-layer :active-base})
                       (update :active (partial map :id))
                       (update :active-base :id))
        pruned-story-maps (-> (select-keys story-maps [:featured-map])
                              (update :featured-map :id))
        db         (-> db
                       (select-keys* [[:display :sidebar :selected]
                                      [:display :catalogue :main]
                                      [:display :left-drawer]
                                      [:display :left-drawer-tab]
                                      [:display :right-sidebars]
                                      [:display :split-layer-range-value]
                                      [:display :split-layer-container-x]
                                      [:display :current-time]
                                      [:display :side-by-side :active?]
                                      [:display :side-by-side :split-ratio]
                                      [:filters :layers]
                                      :layer-state
                                      [:transect :show?]
                                      [:transect :query]
                                      [:feature :location]
                                      [:feature :leaflet-props]
                                      [:dynamic-pills :states]
                                      [:current-view :selected-cmip-phase-id]
                                      [:current-view :selected-model-id]
                                      [:current-view :selected-scenario-id]
                                      [:current-view :selected-seasonal-data-id]
                                      [:current-view :is-historic?]
                                      [:current-view :selected-time-period-id]
                                      (independent-map-state-path :map-2 [:display :current-time])
                                      (independent-map-state-path :map-2 [:current-view :selected-cmip-phase-id])
                                      (independent-map-state-path :map-2 [:current-view :selected-model-id])
                                      (independent-map-state-path :map-2 [:current-view :selected-scenario-id])
                                      (independent-map-state-path :map-2 [:current-view :selected-seasonal-data-id])
                                      (independent-map-state-path :map-2 [:current-view :is-historic?])
                                      (independent-map-state-path :map-2 [:current-view :selected-time-period-id])
                                      :autosave?])
                       (assoc :map pruned-map)
                       (assoc :story-maps pruned-story-maps)
                       #_(update-in [:display :catalogue :expanded] #(into {} (filter second %))))
        legends    (->> db :layer-state :legend-shown (map :id))
        opacities  (->> db :layer-state :opacity (reduce (fn [acc [k v]] (if (= v 100) acc (conj acc [(:id k) v]))) {}))
        
        db (assoc-in db [:display :load-time] (get-in db [:display :current-time]))
        db (assoc-independent-map-state db :map-2 [:display :load-time] (get-independent-map-state db :map-2 [:display :current-time]))
        db*        (-> db
                       (dissoc :layer-state)
                       (assoc :legend-ids legends)
                       (assoc :opacity-ids opacities))]
    (b64/encodeString (t/write (t/writer :json) db*))))

(defn- filter-state
  "Given a state map, presumably from the hashed state, filter down to
  only expected/allowed paths to prevent injection attacks."
  [state]
  (select-keys* state
                [[:display :sidebar :selected]
                 [:display :catalogue :main]
                 [:display :left-drawer]
                 [:display :left-drawer-tab]
                 [:display :right-sidebars]
                 [:display :split-layer-range-value]
                 [:display :split-layer-container-x]
                 [:display :current-time]
                 [:display :load-time]
                 [:display :side-by-side :active?]
                 [:display :side-by-side :split-ratio]
                 [:filters :layers]
                 [:story-maps :featured-map]
                 [:transect :show?]
                 [:transect :query]
                 [:map :active]
                 [:map :active-base]
                 [:map :center]
                 [:map :zoom]
                 [:map :bounds]
                 [:map :viewport-only?]
                 [:map :rich-layers :states]
                 [:feature :location]
                 [:feature :leaflet-props]
                 [:dynamic-pills :states]
                 [:current-view :selected-cmip-phase-id]
                 [:current-view :selected-model-id]
                 [:current-view :selected-scenario-id]
                 [:current-view :selected-seasonal-data-id]
                 [:current-view :selected-time-period-id]
                 [:current-view :is-historic?]
                 (independent-map-state-path :map-2 [:display :current-time])
                 (independent-map-state-path :map-2 [:display :load-time])
                 (independent-map-state-path :map-2 [:current-view :selected-cmip-phase-id])
                 (independent-map-state-path :map-2 [:current-view :selected-model-id])
                 (independent-map-state-path :map-2 [:current-view :selected-scenario-id])
                 (independent-map-state-path :map-2 [:current-view :selected-seasonal-data-id])
                 (independent-map-state-path :map-2 [:current-view :is-historic?])
                 (independent-map-state-path :map-2 [:current-view :selected-time-period-id])
                 :legend-ids
                 :opacity-ids
                 :autosave?
                 :config]))

(defn parse-state [hash-str]
  (try
    (let [decoded   (b64/decodeString hash-str)
          reader    (t/reader :json)]
      (->> decoded
           (t/read reader)
           filter-state))
    (catch js/Object e {})))
