;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.map.resolvers
  "Displayed-layer resolvers (proposal section 5, Phase 4b step 4).

   A catalogue layer is not always what gets drawn: a rich layer shows its
   selected alternate view, and a Natural Hazards Atlas hazard layer shows the
   dataset matching the current view (model, scenario, season, period). The
   shared lookup in imas-seamap.map.utils handles rich layers, then applies every
   registered resolver whose feature the deployment has enabled, so a feature can
   change how its layers resolve without overriding the lookup subscription and
   the events that use it.

   A resolver:
     {:id      :hazard-layers
      :feature :feature/hazard-layers          ; applied only when enabled
      :signals (fn [map-id] [[:sub ...] ...])  ; subscriptions its inputs come from
      :inputs  (fn [db map-id] [...])          ; the same values, read from app-db (for events)
      :resolve (fn [lookup inputs] lookup')}   ; lookup is {catalogue-layer-id displayed-layer}

   Resolvers register themselves when their feature's namespace loads; which of
   them apply is decided by the deployment's features. Dependency-free so the
   mechanics can be unit-tested in node.")

(defonce registry (atom {}))

(defn register!
  "Register (or replace) a resolver."
  [{:keys [id feature signals inputs resolve] :as resolver}]
  (assert (and id feature signals inputs resolve) "resolver needs :id :feature :signals :inputs :resolve")
  (swap! registry assoc id resolver))

(defn active
  "The registered resolvers whose feature is enabled, in a stable order."
  [features]
  (let [enabled (set features)]
    (->> (vals @registry)
         (filter #(enabled (:feature %)))
         (sort-by (comp str :id)))))

(defn signals
  "Subscription vectors for every active resolver's inputs, in `active` order."
  [features map-id]
  (vec (mapcat #((:signals %) map-id) (active features))))

(defn inputs
  "Input values for every active resolver, read from app-db, in `active` order."
  [features db map-id]
  (vec (mapcat #((:inputs %) db map-id) (active features))))

(defn apply-resolvers
  "Apply each active resolver to `lookup`, giving each the slice of `input-values`
   its signals correspond to (`input-values` is in the order `signals`/`inputs`
   produce)."
  [lookup features map-id input-values]
  (loop [lookup lookup, rs (active features), vals (seq input-values)]
    (if-let [{:keys [signals resolve]} (first rs)]
      (let [n (count (signals map-id))]
        (recur (resolve lookup (vec (take n vals))) (rest rs) (drop n vals)))
      lookup)))
