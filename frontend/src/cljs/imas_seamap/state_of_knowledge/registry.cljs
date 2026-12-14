;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.state-of-knowledge.registry
  "Handlers for :feature/state-of-knowledge."
  (:require [imas-seamap.state-of-knowledge.events :as sokevents]
            [imas-seamap.state-of-knowledge.subs :as soksubs]))

(def handlers
  {:subs
   {:sok/habitat-statistics               soksubs/habitat-statistics
    :sok/habitat-statistics-download-url  soksubs/habitat-statistics-download-url
    :sok/bathymetry-statistics            soksubs/bathymetry-statistics
    :sok/bathymetry-statistics-download-url soksubs/bathymetry-statistics-download-url
    :sok/habitat-observations             soksubs/habitat-observations
    :sok/amp-boundaries                   soksubs/amp-boundaries
    :sok/imcra-boundaries                 soksubs/imcra-boundaries
    :sok/meow-boundaries                  soksubs/meow-boundaries
    :sok/valid-boundaries                 soksubs/valid-boundaries
    :sok/boundaries                       soksubs/boundaries
    :sok/active-boundary                  soksubs/active-boundary
    :sok/active-boundaries?               soksubs/active-boundaries?
    :sok/active-zones?                    soksubs/active-zones?
    :sok/open?                            soksubs/open?
    :sok/boundary-layer-filter            soksubs/boundary-layer-filter-fn
    :sok/region-report-url                soksubs/region-report-url}

   :events
   {:sok/update-amp-boundaries            sokevents/update-amp-boundaries
    :sok/update-imcra-boundaries          sokevents/update-imcra-boundaries
    :sok/update-meow-boundaries           sokevents/update-meow-boundaries
    :sok/update-active-boundary-layer     [sokevents/update-active-boundary-layer]
    :sok/update-active-boundary           [sokevents/update-active-boundary]
    :sok/update-active-network            [sokevents/update-active-network]
    :sok/update-active-park               [sokevents/update-active-park]
    :sok/update-active-zone               [sokevents/update-active-zone]
    :sok/update-active-zone-iucn          [sokevents/update-active-zone-iucn]
    :sok/update-active-zone-id            [sokevents/update-active-zone-id]
    :sok/update-active-provincial-bioregion [sokevents/update-active-provincial-bioregion]
    :sok/update-active-mesoscale-bioregion [sokevents/update-active-mesoscale-bioregion]
    :sok/update-active-realm              [sokevents/update-active-realm]
    :sok/update-active-province           [sokevents/update-active-province]
    :sok/update-active-ecoregion          [sokevents/update-active-ecoregion]
    :sok/reset-active-boundaries          [sokevents/reset-active-boundaries]
    :sok/reset-active-zones               [sokevents/reset-active-zones]
    :sok/get-habitat-statistics           [sokevents/get-habitat-statistics]
    :sok/got-habitat-statistics           sokevents/got-habitat-statistics
    :sok/get-bathymetry-statistics        [sokevents/get-bathymetry-statistics]
    :sok/got-bathymetry-statistics        sokevents/got-bathymetry-statistics
    :sok/get-habitat-observations         [sokevents/get-habitat-observations]
    :sok/got-habitat-observations         sokevents/got-habitat-observations
    :sok/close                            [sokevents/close]
    :sok/get-filtered-bounds              [sokevents/get-filtered-bounds]
    :sok/got-filtered-bounds              [sokevents/got-filtered-bounds]
    :sok/habitat-toggle-show-layers       [sokevents/habitat-toggle-show-layers]
    :sok/bathymetry-toggle-show-layers    [sokevents/bathymetry-toggle-show-layers]
    :sok/habitat-observations-toggle-show-layers [sokevents/habitat-observations-toggle-show-layers]}})
