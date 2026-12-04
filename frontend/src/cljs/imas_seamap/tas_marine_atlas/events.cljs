;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.tas-marine-atlas.events
  (:require [ajax.core :as ajax]
            #_[debux.cs.core :refer [dbg] :include-macros true]))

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
