;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.story-maps.registry
  "Handlers for :feature/featured-maps."
  (:require [imas-seamap.story-maps.events :as smevents]
            [imas-seamap.story-maps.subs :as smsubs]))

(def handlers
  {:subs
   {:sm/featured-maps                     smsubs/featured-maps
    :sm/featured-map                      smsubs/featured-map}

   :events
   {:sm/update-featured-maps              smevents/update-featured-maps
    :sm/featured-map                      [smevents/featured-map]
    :sm.featured-map/open                 [smevents/featured-map-open]}})
