;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.natural-hazards-atlas.utils
  (:require [clojure.string :as string]
            [imas-seamap.utils :as utils :refer [select-keys* first-where]]))

(defn ajax-loaded-info
  "Returns db of all the info retrieved via ajax"
  [db]
  (select-keys*
   db
   [[:map :layers]
    [:map :base-layers]
    [:map :base-layer-groups]
    [:map :grouped-base-layers]
    [:map :organisations]
    [:map :categories]
    [:map :keyed-layers]
    [:map :leaflet-map]
    [:map :legends]
    [:map :rich-layer-children]
    [:map :rich-layers :rich-layers]
    [:map :rich-layers :async-datas]
    [:map :rich-layers :layer-lookup]
    [:current-view :cmip-phases]
    [:current-view :models]
    [:current-view :scenarios]
    [:current-view :seasonal-datas]
    [:story-maps :featured-maps]
    [:dynamic-pills :dynamic-pills]
    [:dynamic-pills :async-datas]
    :habitat-colours
    :habitat-titles
    :sorting
    :config
    :deployment-config])) ; the deployment's config must survive a reset, like its urls

;; Time periods with a `:display-year` show only that year's data (the average of
;; the projected values across the period), instead of a selectable timeline.
(def time-periods
  [{:id "all"      :name "All"         :start-year nil  :end-year nil  :display-year nil}
   {:id "short"    :name "Near-future" :start-year 2020 :end-year 2039 :display-year 2030}
   {:id "medium"   :name "Mid-future"  :start-year 2050 :end-year 2069 :display-year 2060}
   {:id "long"     :name "Far-future"  :start-year 2080 :end-year 2099 :display-year 2090}])

; Extracted function from a sub so that it can be used (sparingly) in events.
(defn current-view-selected-cmip-phase
  "CMIP (Coupled Model Intercomparison Project) phase that organizes models and
   scenarios for analyzing hazard data."
  ([db] (current-view-selected-cmip-phase db nil))
  ([db map-id]
   (let [cmip-phases            (get-in db [:current-view :cmip-phases])
         selected-cmip-phase-id (utils/get-independent-map-state db map-id [:current-view :selected-cmip-phase-id])
         selected-cmip-phase    (first-where #(= (:id %) selected-cmip-phase-id) cmip-phases)]
     (if (and (seq cmip-phases) selected-cmip-phase-id)
       (do
         (assert selected-cmip-phase (str "Selected CMIP phase id " selected-cmip-phase-id " not found in CMIP phases list"))
         selected-cmip-phase)
       (first cmip-phases)))))

; Extracted function from a sub so that it can be used (sparingly) in events.
(defn current-view-selected-model
  "Scientific model to analyze the hazard data."
  ([db] (current-view-selected-model db nil))
  ([db map-id]
   (let [models              (get-in db [:current-view :models])
         selected-model-id   (utils/get-independent-map-state db map-id [:current-view :selected-model-id])
         selected-model      (first-where #(= (:id %) selected-model-id) models)]
     (if (and (seq models) selected-model-id)
       (do
         (assert selected-model (str "Selected model id " selected-model-id " not found in models list"))
         selected-model)
       (first models)))))

; Extracted function from a sub so that it can be used (sparingly) in events.
(defn current-view-selected-scenario
  "Scenario to analyze the hazard data."
  ([db] (current-view-selected-scenario db nil))
  ([db map-id]
   (let [scenarios               (get-in db [:current-view :scenarios])
         selected-scenario-id    (utils/get-independent-map-state db map-id [:current-view :selected-scenario-id])
         selected-scenario       (first-where #(= (:id %) selected-scenario-id) scenarios)]
     (if (and (seq scenarios) selected-scenario-id)
       (do
         (assert selected-scenario (str "Selected scenario id " selected-scenario-id " not found in scenarios list"))
         selected-scenario)
       (first scenarios)))))

; Extracted function from a sub so that it can be used (sparingly) in events.
(defn current-view-selected-seasonal-data
  "Seasonal data to analyze the hazard data"
  ([db] (current-view-selected-seasonal-data db nil))
  ([db map-id]
   (let [seasonal-datas               (get-in db [:current-view :seasonal-datas])
         selected-seasonal-data-id    (utils/get-independent-map-state db map-id [:current-view :selected-seasonal-data-id])
         selected-seasonal-data       (first-where #(= (:id %) selected-seasonal-data-id) seasonal-datas)]
     (if (and (seq seasonal-datas) selected-seasonal-data-id)
       (do
         (assert selected-seasonal-data (str "Selected seasonal data id " selected-seasonal-data-id " not found in seasonal datas list"))
         selected-seasonal-data)
       (first seasonal-datas)))))

(defn current-view-is-historic?
  "Indicates whether the current view is for historic data."
  ([db] (current-view-is-historic? db nil))
  ([db map-id]
   (utils/get-independent-map-state db map-id [:current-view :is-historic?])))

; Extracted function from a sub so that it can be used (sparingly) in events.
(defn current-view-selected-time-period
  "Time period to analyze the hazard data"
  ([db] (current-view-selected-time-period db nil))
  ([db map-id]
   (let [selected-time-period-id (utils/get-independent-map-state db map-id [:current-view :selected-time-period-id])
         is-historic?            (utils/get-independent-map-state db map-id [:current-view :is-historic?])
         selected-time-period-id (if is-historic? "all" selected-time-period-id)
         selected-time-period    (first-where #(= (:id %) selected-time-period-id) time-periods)]
     (assert selected-time-period (str "Selected time period id " selected-time-period-id " not found in time periods list"))
     selected-time-period)))

; Extracted function from a sub so that it can be used (sparingly) in events.
(defn hazard-layers
  "List of currently available hazard layers, with metadata for display in the UI."
  [catalogue-layers]
  (filterv :hazardlayer catalogue-layers))


(defn hazard-layer-dataset
  "Get the hazard layer dataset for the given hazard layer, CMIP phase, model, scenario, and seasonal data."
  [hazard-layer selected-cmip-phase selected-model selected-scenario selected-seasonal-data is-historic?]
  (let [datasets (get-in hazard-layer [:hazardlayer :datasets])]
    (first-where
     (fn [dataset]
       (and (= (:cmip_phase dataset) (:name selected-cmip-phase))
            (= (:scientific_model dataset) (:name selected-model))
            (= (:scenario dataset) (when-not is-historic? (:name selected-scenario))) ; historical data exclusive with scenario
            (= (:season dataset) (:name selected-seasonal-data))
            (= (:is_historical dataset) is-historic?)))
     datasets)))

(defn resolve-hazard-layers
  "Displayed-layer resolver for hazard layers (see imas-seamap.map.resolvers):
   where a displayed layer is a hazard layer, take the server URL, layer name and
   colour-scale range from the dataset selected by the current view."
  [lookup [hazard-layers selected-cmip-phase selected-model selected-scenario selected-seasonal-data is-historic?]]
  (let [hazard-layers (set hazard-layers)]
    (reduce-kv
     (fn [m layer displayed-layer]
       (if (hazard-layers displayed-layer)
         (let [dataset (hazard-layer-dataset displayed-layer selected-cmip-phase selected-model selected-scenario selected-seasonal-data is-historic?)]
           (assoc m layer
                  (-> displayed-layer
                      (assoc :server_url (:server_url dataset))
                      (assoc :layer_name (:layer_name dataset))
                      (assoc :style (str "default-scalar/" (get-in displayed-layer [:hazardlayer :color_palette])))
                      (assoc-in [:hazardlayer :color_scale_range_min] (:color_scale_range_min dataset))
                      (assoc-in [:hazardlayer :color_scale_range_max] (:color_scale_range_max dataset)))))
         (assoc m layer displayed-layer)))
     {} lookup)))

(defn time-in-range?
  "Is the given time (in ms) in the given range of years"
  [time start-year end-year]
  (let [year (-> time js/Date. .getFullYear)]
    (and (>= year (or start-year ##-Inf)) (<= year (or end-year ##Inf)))))

(defn time-available-times
  "The available times for the layers, driven by the timeDimension component.

   Availability of times is filtered by the range of the currently selected time
   period in current view (or just its display year, if it has one)."
  [db map-id]
  (let [all-available-times                        (utils/get-independent-map-state db map-id [:display :available-times])
        {:keys [start-year end-year display-year]} (current-view-selected-time-period db map-id) ; Alternative is registering :current-view/selected-time-period as an input signal to this sub, but then we lose access to db for getting [:display :available-times], so another sub would be necessary.
        [start-year end-year]                      (if display-year [display-year display-year] [start-year end-year])]
    (filter #(time-in-range? % start-year end-year) all-available-times)))

(defn time-period-time
  "The time to display for the given time period: the current time if it's in the
   period's range, otherwise the first available time in range. Periods with a
   display year always use the first available time in that year (falling back to
   the first available time in range if there isn't one)."
  [{:keys [start-year end-year display-year]} current-time available-times]
  (let [first-time-in #(first (filter (fn [time] (time-in-range? time %1 %2)) available-times))]
    (cond
      display-year                                    (or (first-time-in display-year display-year) (first-time-in start-year end-year))
      (time-in-range? current-time start-year end-year) current-time
      :else                                           (first-time-in start-year end-year))))
