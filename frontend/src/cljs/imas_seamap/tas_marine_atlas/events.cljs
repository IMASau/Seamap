;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.tas-marine-atlas.events
  (:require [ajax.core :as ajax]
            [imas-seamap.tas-marine-atlas.db :as db]
            [imas-seamap.events :as events]
            [imas-seamap.utils :refer [copy-text merge-in ids->layers first-where]]
            [imas-seamap.map.utils :as mutils :refer [init-layer-legend-status init-layer-opacities rich-layer->displayed-layer]]
            [imas-seamap.tas-marine-atlas.utils :refer [encode-state parse-state ajax-loaded-info]]
            [imas-seamap.blueprint :as b]
            [reagent.core :as r]
            #_[debux.cs.core :refer [dbg] :include-macros true]))

(defn boot
  "imas-seamap.events/boot with this deployment's db."
  [cofx event]
  (events/boot* db/default-db cofx event))

(defn merge-state
  "Takes a hash-code and merges it into the current application state."
  [{:keys [db]} [_ hash-code]]
  (let [parsed-state (-> (parse-state hash-code)
                         (dissoc :story-maps))
        parsed-state (-> parsed-state
                         (update
                          :display
                          dissoc
                          :left-drawer ; discard the left drawer open/closed state
                          :right-sidebars) ; discard the right sidebar state
                         (cond->
                          (not (get-in parsed-state [:display :left-drawer])) ; if the left drawer was closed, then discard the tab state
                           (update :display dissoc :left-drawer-tab)))
        db           (merge-in db parsed-state)
        {:keys [active active-base zoom center]} (:map db)
        startup-layers (get-in db [:map :keyed-layers :startup] [])

        active-layers (if active
                        (vec (ids->layers active (get-in db [:map :layers])))
                        startup-layers)
        active-base   (->> (get-in db [:map :grouped-base-layers]) (filter (comp #(= active-base %) :id)) first)
        db            (-> db
                          (assoc-in [:map :active-layers] active-layers)
                          (assoc-in [:map :active-base-layer] active-base))

        {:keys [opacity-ids]} db
        layers        (get-in db [:map :layers])
        ctx           (mutils/db->ctx db)
        legends-shown (init-layer-legend-status layers active) ; get legends for all active layers - needed so legends can display in the pinned legends panel when the app loads
        legends-get   (concat
                       (map #(rich-layer->displayed-layer % ctx) legends-shown) ; displayed layers to get legends for
                       (filter identity (map #(mutils/rich-layer->side-by-side-views-selected-layer % ctx) legends-shown))) ; get legends for any side-by-side views
        db            (-> db
                          (assoc-in [:layer-state :legend-shown] legends-shown)
                          (assoc-in [:layer-state :opacity] (init-layer-opacities layers opacity-ids)))

        feature-location      (get-in db [:feature :location])
        feature-leaflet-props (get-in db [:feature :leaflet-props])
        rich-layers (get-in db [:map :rich-layers :rich-layers])
        cql-get
        (->>
         active ; get CQL filters for all applicable active layers
         (mapv #(get-in db [:map :rich-layers :layer-lookup %]))
         (mapv (fn [id] (first-where #(= (:id %) id) rich-layers))))

        dynamic-pills (get-in db [:dynamic-pills :dynamic-pills])
        active-dynamic-pills (filter #(get-in db [:dynamic-pills :states (:id %) :active?]) dynamic-pills)]
    {:db         db
     :dispatch-n
     (concat
      [[:map/update-map-view {:zoom zoom :center center}]
       (when (and feature-location feature-leaflet-props)
         [:map/feature-info-dispatcher feature-leaflet-props feature-location])
       [:map/popup-closed]]
      (mapv #(vector :map.layer/get-legend %) (filter identity legends-get))
      (mapv #(vector :map.rich-layer/get-cql-filter-values %) (filter identity cql-get))
      (mapv #(vector :dynamic-pill.region-control/get-values %) active-dynamic-pills))}))

(defn re-boot [{:keys [db]} _]
  (let [db (merge-in db/default-db (ajax-loaded-info db))
        db (events/apply-deployment-config db (:deployment-config db))
        startup-layers (get-in db [:map :keyed-layers :startup] [])
        db (-> db
               (assoc-in [:map :active-layers] startup-layers)
               (assoc-in [:map :active-base-layer] (first (get-in db [:map :grouped-base-layers])))
               (assoc :initialised true))
        {:keys [zoom center bounds]} (:map db)]
    {:db         db
     :dispatch   [:map/update-map-view (if (seq startup-layers) {:bounds (:bounding_box (first startup-layers))} {:zoom zoom :center center :bounds bounds})]
     :local-storage/remove
     {:name :seamap-app-state}}))

(defn welcome-layer-close [db _]
  (assoc-in db [:display :welcome-overlay] false))

(defn create-save-state [{:keys [db]} _]
  (copy-text js/location.href)
  (let [save-state-url (get-in db [:config :urls :save-state-url])]
    {:http-xhrio [{:method          :post
                   :uri             save-state-url
                   :params          {:hashstate (encode-state db)}
                   :format          (ajax/json-request-format)
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:create-save-state-success]
                   :on-failure      [:create-save-state-failure]}]}))

(defn maybe-autosave [{{:keys [autosave?] :as db} :db} _]
  (when autosave?
    {:local-storage/set
     {:name  :seamap-app-state
      :value (encode-state db)}
     :put-hash   ""}))

(defn show-initial-layers
  "Figure out the highest priority layer, and display it"
  ;; Slight hack; note we use :active not :active-layers, because
  ;; during boot we may have loaded hash-state, but we can't hydrate
  ;; the id from the hash state into actual layers, until the layers
  ;; themselves are loaded... by which time the state will have been
  ;; re-set.  So we have this two step process.  Ditto :active-base /
  ;; :active-base-layer
  [{:keys [db]} _]
  (let [{:keys [active active-base layers]} (:map db)
        startup-layers (get-in db [:map :keyed-layers :startup] [])
        active-layers (if active
                        (vec (ids->layers active (get-in db [:map :layers])))
                        startup-layers)
        active-base   (->> (get-in db [:map :grouped-base-layers]) (filter (comp #(= active-base %) :id)) first)
        active-base   (or active-base   ; If no base is set (eg no existing hash-state), use the first candidate
                          (first (get-in db [:map :grouped-base-layers])))
        story-maps    (get-in db [:story-maps :featured-maps])
        featured-map  (get-in db [:story-maps :featured-map])
        featured-map  (first-where #(= (% :id) featured-map) story-maps)
        ctx           (mutils/db->ctx db)
        legends-shown (init-layer-legend-status layers active) ; get legends for all active layers - needed so legends can display in the pinned legends panel when the app loads
        legends-get   (concat
                       (map #(rich-layer->displayed-layer % ctx) legends-shown) ; displayed layers to get legends for
                       (filter identity (map #(mutils/rich-layer->side-by-side-views-selected-layer % ctx) legends-shown))) ; get legends for any side-by-side views
        db            (-> db
                          (assoc-in [:map :active-layers] active-layers)
                          (assoc-in [:map :active-base-layer] active-base)
                          (assoc-in [:story-maps :featured-map] featured-map)
                          (assoc :initialised true))

        feature-location      (get-in db [:feature :location])
        feature-leaflet-props (get-in db [:feature :leaflet-props])
        rich-layers (get-in db [:map :rich-layers :rich-layers])
        cql-get
        (->>
         active ; get CQL filters for all applicable active layers
         (mapv #(get-in db [:map :rich-layers :layer-lookup %]))
         (mapv (fn [id] (first-where #(= (:id %) id) rich-layers))))

        dynamic-pills (get-in db [:dynamic-pills :dynamic-pills])
        active-dynamic-pills (filter #(get-in db [:dynamic-pills :states (:id %) :active?]) dynamic-pills)]
    {:db         db
     :dispatch-n (concat
                  [[:ui/hide-loading]
                   (when (and feature-location feature-leaflet-props)
                     [:map/feature-info-dispatcher feature-leaflet-props feature-location])
                   [:maybe-autosave]]
                  (mapv #(vector :map.layer/get-legend %) legends-get)
                  (mapv #(vector :map.rich-layer/get-cql-filter-values %) cql-get)
                  (mapv #(vector :dynamic-pill.region-control/get-values %) active-dynamic-pills))}))

(defn data-in-region-open [{:keys [db]} [_ open?]]
  {:dispatch-n
   [(if open?
      [:ui.right-sidebar/bring-to-front {:id "data-in-region" :type :data-in-region}]
      [:ui.right-sidebar/remove {:id "data-in-region" :type :data-in-region}])
    [:maybe-autosave]]})

(defn map-start-selecting [db _]
  (-> db
      (assoc-in [:map :controls :ignore-click] true)
      (assoc-in [:map :controls :download :selecting] true)))

(defn map-clear-selection [{:keys [db]} _]
  {:db (update-in db [:map :controls :download] dissoc :bbox)
   :dispatch [:data-in-region/open false]})

(defn map-finalise-selection [{:keys [db]} [_ bbox]]
  {:db      (update-in
             db [:map :controls :download]
             merge {:selecting false :bbox bbox})
   :dispatch-n [[:data-in-region/open true]
                [:data-in-region/get bbox]]})

(defn get-data-in-region [{:keys [db]} [_ bbox]]
  (let [query-id           (gensym)
        data-in-region-url (get-in db [:config :urls :data-in-region-url])]
    {:db         (update db :data-in-region merge {:data :data-in-region/loading :query-id query-id})
     :http-xhrio {:method          :get
                  :uri             data-in-region-url
                  :params          bbox
                  :response-format (ajax/json-response-format {:keywords? true})
                  :on-success      [:data-in-region/got query-id]
                  :on-failure      [:ajax/default-err-handler]}}))

(defn got-data-in-region [db [_ query-id data]]
  (when (= (get-in db [:data-in-region :query-id]) query-id)
   (update db :data-in-region merge {:data data :query-id nil})))
