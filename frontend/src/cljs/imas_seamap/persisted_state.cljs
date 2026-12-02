;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.persisted-state
  "The URL-hash / autosave encoding of app-db (proposal section 7).

   Which paths are persisted is decided by the deployment's features: a base set
   every deployment keeps, plus the paths each enabled feature contributes. The
   same list is the allow-list a parsed hash passes through before being merged
   into app-db, which is the only defence against a crafted URL, so it must stay
   an explicit list of paths. Pinned by test/cljs/imas_seamap/persisted_state_test.cljs.

   Paths absent from a hash are left absent (not filled with nil), so a hash from
   an older version leaves the current defaults alone for anything it did not
   carry.

   Dependency-free (no DOM, no Leaflet) so it can be unit-tested in node."
  (:require [clojure.set :refer [rename-keys]]
            [goog.crypt.base64 :as b64]
            [cognitect.transit :as t]
            [imas-seamap.state-paths :refer [independent-map-state-path get-independent-map-state assoc-independent-map-state]]))

;;; -----------------------------------------------------------------------------
;;; Paths
;;; -----------------------------------------------------------------------------

(def base-paths
  "Persisted by every deployment. Paths are in the shape of the hash, i.e. after
   `->hash-shape` below has replaced layers with ids."
  [[:display :sidebar :selected]
   [:display :catalogue :main]
   [:display :left-drawer]
   [:display :left-drawer-tab]
   [:display :right-sidebars]
   [:display :split-layer-range-value]
   [:display :split-layer-container-x]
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
   [:legend-ids]
   [:opacity-ids]
   [:autosave?]])

(def current-view-keys
  [:selected-cmip-phase-id :selected-model-id :selected-scenario-id
   :selected-seasonal-data-id :is-historic? :selected-time-period-id])

(defn- snapshot-load-time
  "Record the current time as the time to restore after the time dimension
   reloads its available times (NHAT), for the main map and the second map."
  [db]
  (-> db
      (assoc-in [:display :load-time] (get-in db [:display :current-time]))
      (assoc-independent-map-state :map-2 [:display :load-time]
                                   (get-independent-map-state db :map-2 [:display :current-time]))))

(def feature-contributions
  "Feature keyword -> {:paths [...] :before-encode (fn [db] db)}."
  {:feature/state-of-knowledge
   {:paths [[:state-of-knowledge :boundaries :active-boundary]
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
            [:state-of-knowledge :statistics :habitat-observations :show-layers?]]}

   :feature/pinned-legends
   {:paths [[:display :pinned-legends?]
            [:display :pinned-legends-scale]]}

   :feature/time-dimension
   {:paths [[:display :current-time]]}

   :feature/side-by-side-maps
   {:paths [[:display :side-by-side :active?]
            [:display :side-by-side :split-ratio]]}

   :feature/hazard-layers
   {:paths (vec (concat [[:display :load-time]
                         (vec (independent-map-state-path :map-2 [:display :current-time]))
                         (vec (independent-map-state-path :map-2 [:display :load-time]))]
                        (for [k current-view-keys] [:current-view k])
                        (for [k current-view-keys] (vec (independent-map-state-path :map-2 [:current-view k])))))
    :before-encode snapshot-load-time}})

(def contribution-order
  [:feature/state-of-knowledge :feature/pinned-legends :feature/time-dimension
   :feature/side-by-side-maps :feature/hazard-layers])

(defn- enabled-contributions [features]
  (let [enabled (set features)]
    (keep feature-contributions (filter enabled contribution-order))))

(defn persisted-paths
  "Every path persisted for a deployment with these features."
  [features]
  (into base-paths (mapcat :paths (enabled-contributions features))))

;;; -----------------------------------------------------------------------------
;;; Encode / decode
;;; -----------------------------------------------------------------------------

(defn select-paths
  "The sub-map of `m` at `paths`, keeping only paths that are present."
  [m paths]
  (reduce (fn [acc path]
            (let [v (get-in m path ::absent)]
              (if (= v ::absent) acc (assoc-in acc path v))))
          {}
          paths))

(defn- ->hash-shape
  "Replace layer objects with their ids: active layers and basemap, the shown
   legends and non-default opacities, and the featured map."
  [{:keys [layer-state] :as db}]
  (-> db
      (update :map #(-> %
                        (rename-keys {:active-layers :active :active-base-layer :active-base})
                        (update :active (partial mapv :id))
                        (update :active-base :id)))
      (update :story-maps update :featured-map :id)
      (assoc :legend-ids  (mapv :id (:legend-shown layer-state))
             :opacity-ids (reduce (fn [acc [k v]] (if (= v 100) acc (conj acc [(:id k) v]))) {} (:opacity layer-state)))))

(defn encode-state
  "A string suitable for storing in the URL's hash. The deployment's features are
   read from [:deployment-config :features]."
  [db]
  (let [features      (get-in db [:deployment-config :features])
        contributions (enabled-contributions features)
        db            (reduce (fn [db f] (f db)) db (keep :before-encode contributions))
        pruned        (select-paths (->hash-shape db) (persisted-paths features))]
    (b64/encodeString (t/write (t/writer :json) pruned))))

(defn parse-state
  "The state in a hash, filtered to the paths a deployment with these features
   persists. {} if the hash cannot be read."
  [hash-str features]
  (try
    (-> (b64/decodeString hash-str)
        (->> (t/read (t/reader :json)))
        (select-paths (persisted-paths features)))
    (catch js/Object _ {})))
