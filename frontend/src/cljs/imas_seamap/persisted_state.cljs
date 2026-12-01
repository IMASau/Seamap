;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.persisted-state
  "The URL-hash / autosave encoding of app-db for Seamap Australia and the
   deployments that share its state shape (FoS, Antarctica, the kiosk).

   `filter-state` is the allow-list a parsed hash passes through before being
   merged into app-db. It is the only defence against a crafted URL, so it must
   stay an explicit list of paths. Pinned by test/cljs/imas_seamap/persisted_state_test.cljs.

   Dependency-free (no DOM, no Leaflet) so it can be unit-tested in node."
  (:require [clojure.set :refer [rename-keys]]
            [goog.crypt.base64 :as b64]
            [cognitect.transit :as t]
            [imas-seamap.state-paths :refer [select-keys*]]))

(defn encode-state
  "Returns a string suitable for storing in the URL's hash"
  [{:keys [story-maps] map-state :map {boundaries-state :boundaries statistics-state :statistics} :state-of-knowledge :as db}]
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
        pruned-boundaries (select-keys*
                           boundaries-state
                           [[:active-boundary]
                            [:active-boundary-layer]
                            [:amp :active-network]
                            [:amp :active-park]
                            [:amp :active-zone]
                            [:amp :active-zone-iucn]
                            [:amp :active-zone-id]
                            [:imcra :active-provincial-bioregion]
                            [:imcra :active-mesoscale-bioregion]
                            [:meow :active-realm]
                            [:meow :active-province]
                            [:meow :active-ecoregion]])
        pruned-statistics (select-keys*
                           statistics-state
                           [[:habitat :show-layers?]
                            [:bathymetry :show-layers?]
                            [:habitat-observations :show-layers?]])
        pruned-story-maps (-> (select-keys story-maps [:featured-map])
                              (update :featured-map :id))
        db         (-> db
                       (select-keys* [[:display :sidebar :selected]
                                      [:display :catalogue :main]
                                      [:display :pinned-legends?]
                                      [:display :pinned-legends-scale]
                                      [:display :left-drawer]
                                      [:display :left-drawer-tab]
                                      [:display :right-sidebars]
                                      [:display :split-layer-range-value]
                                      [:display :split-layer-container-x]
                                      [:display :current-time]
                                      [:filters :layers]
                                      :layer-state
                                      [:transect :show?]
                                      [:transect :query]
                                      [:feature :location]
                                      [:feature :leaflet-props]
                                      [:dynamic-pills :states]
                                      :autosave?])
                       (assoc :map pruned-map)
                       (assoc-in [:state-of-knowledge :boundaries] pruned-boundaries)
                       (assoc-in [:state-of-knowledge :statistics] pruned-statistics)
                       (assoc :story-maps pruned-story-maps)
                       #_(update-in [:display :catalogue :expanded] #(into {} (filter second %))))
        legends    (->> db :layer-state :legend-shown (map :id))
        opacities  (->> db :layer-state :opacity (reduce (fn [acc [k v]] (if (= v 100) acc (conj acc [(:id k) v]))) {}))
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
                 [:display :pinned-legends?]
                 [:display :pinned-legends-scale]
                 [:display :left-drawer]
                 [:display :left-drawer-tab]
                 [:display :right-sidebars]
                 [:display :split-layer-range-value]
                 [:display :split-layer-container-x]
                 [:display :current-time]
                 [:filters :layers]
                 [:state-of-knowledge :boundaries :active-boundary]
                 [:state-of-knowledge :boundaries :active-boundary-layer]
                 [:state-of-knowledge :boundaries :amp :active-network]
                 [:state-of-knowledge :boundaries :amp :active-park]
                 [:state-of-knowledge :boundaries :amp :active-zone]
                 [:state-of-knowledge :boundaries :amp :active-zone-iucn]
                 [:state-of-knowledge :boundaries :amp :active-zone-id]
                 [:state-of-knowledge :boundaries :imcra :active-provincial-bioregion]
                 [:state-of-knowledge :boundaries :imcra :active-mesoscale-bioregion]
                 [:state-of-knowledge :boundaries :meow :active-realm]
                 [:state-of-knowledge :boundaries :meow :active-province]
                 [:state-of-knowledge :boundaries :meow :active-ecoregion]
                 [:state-of-knowledge :statistics :habitat :show-layers?]
                 [:state-of-knowledge :statistics :bathymetry :show-layers?]
                 [:state-of-knowledge :statistics :habitat-observations :show-layers?]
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
