;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.handlers.merge
  "Pure merging of {:subs {...} :events {...}} handler maps, kept free of
   application requires so it can be unit-tested on its own. See
   imas-seamap.handlers.registry for the maps it is applied to.")

(defn merge-handlers
  "Merge `handlers` over `acc`, returning [merged overridden-keys]."
  [acc {:keys [subs events]}]
  (let [overridden (concat (filter #(contains? (:subs acc) %) (keys subs))
                           (filter #(contains? (:events acc) %) (keys events)))]
    [(-> acc (update :subs merge subs) (update :events merge events))
     overridden]))

(defn handlers-for
  "Merge `base` with the handlers of each enabled feature, in `feature-order`,
   then with `deployment-handlers` (may be nil).

   Returns {:handlers {...} :overrides {source [keys]}}, where :overrides records
   which source (feature keyword or :deployment) replaced already-present keys."
  [base feature-handlers feature-order features deployment-handlers]
  (let [enabled (set features)
        steps   (concat (for [f feature-order :when (contains? enabled f)]
                          [f (get feature-handlers f)])
                        (when deployment-handlers [[:deployment deployment-handlers]]))]
    (reduce (fn [{:keys [handlers overrides]} [source hs]]
              (let [[merged overridden] (merge-handlers handlers hs)]
                {:handlers  merged
                 :overrides (if (seq overridden) (assoc overrides source (vec overridden)) overrides)}))
            {:handlers base :overrides {}}
            steps)))
