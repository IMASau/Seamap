;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.seamap-antarctica.events
  (:require             [imas-seamap.seamap-antarctica.db :as db]
            [imas-seamap.events :as events]
            [imas-seamap.utils :refer [copy-text merge-in ids->layers first-where]]
            [imas-seamap.map.utils :as mutils :refer [init-layer-legend-status init-layer-opacities rich-layer->displayed-layer]]
            [imas-seamap.utils :refer [encode-state parse-state ajax-loaded-info]]
            #_[debux.cs.core :refer [dbg] :include-macros true]))

(defn boot
  "imas-seamap.events/boot with this deployment's db."
  [cofx event]
  (events/boot* db/default-db cofx event))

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

