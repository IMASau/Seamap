;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.state-paths
  "Pure helpers for working with nested app-db paths. Dependency-free so the
   persisted-state namespaces that use them can be unit-tested in node.")

;;; Taken from https://github.com/district0x/district-cljs-utils/
(letfn [(merge-in* [a b]
          (if (map? a)
            (merge-with merge-in* a b)
            b))]
  (defn merge-in
    "Merge multiple nested maps."
    [& args]
    (reduce merge-in* nil args)))

(defn select-keys*
  "select-keys, but allows nested selection using vector paths."
  [m paths]
  (apply merge-in
        (map #(cond
                (nil? %)              nil
                (not (sequential? %)) {% (get m %)}
                (= 1 (count %))       {(first %) (get m (first %))}
                :else                 {(first %) (select-keys* (get m (first %)) [(rest %)])})
             paths)))

(defn independent-map-state-path
  "Path to value for the state of a map by given map-id."
  [map-id path]
  (concat (when map-id [:independent-map-state map-id]) path))

(defn get-independent-map-state
  "Gets the independent map state for a given path. If no state for the given map
   ID, defaults to value from single map state."
  [db map-id path]
  (let [independent-map-state-path (independent-map-state-path map-id path)]
    (get-in db independent-map-state-path (get-in db path))))

(defn assoc-independent-map-state
  "Assocs the given value at the given path for the independent map state for the
   given map ID. If no given map ID, defaults to associng in the single map state."
  [db map-id path val]
  (let [independent-map-state-path (independent-map-state-path map-id path)]
    (assoc-in db independent-map-state-path val)))

(defn update-independent-map-state
  "Updates the given value at the given path for the independent map state for the
   given map ID. If no given map ID, defaults to updating in the single map state."
  [db map-id path f]
  (let [independent-map-state-path (independent-map-state-path map-id path)]
    (update-in db independent-map-state-path f)))
