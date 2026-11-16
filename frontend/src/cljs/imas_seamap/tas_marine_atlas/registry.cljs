;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.tas-marine-atlas.registry
  "Handlers for :feature/data-in-region (Tasmania's Marine Atlas).

   Replaces the region-select behaviour: selecting a region queries the layers
   with data in it and opens the Data in Region drawer, rather than offering a
   habitat-data download."
  (:require [imas-seamap.tas-marine-atlas.events :as tmaevents]
            [imas-seamap.tas-marine-atlas.subs :as tmasubs]))

(def handlers
  {:subs
   {:data-in-region/data                  tmasubs/data-in-region}

   :events
   {:map.layer.selection/enable           tmaevents/map-start-selecting
    :map.layer.selection/clear            [tmaevents/map-clear-selection]
    :map.layer.selection/finalise         [tmaevents/map-finalise-selection]
    :data-in-region/open                  [tmaevents/data-in-region-open]
    :data-in-region/get                   [tmaevents/get-data-in-region]
    :data-in-region/got                   tmaevents/got-data-in-region
    ;; The shared layer-visibility events dispatch this to drop a habitat-data
    ;; selection once no habitat layer is visible. A data-in-region selection is
    ;; not tied to habitat layers, so it must survive. (Previously TMA simply had
    ;; no handler for it.)
    :map.layer.selection/maybe-clear      (fn [db _] db)}})
