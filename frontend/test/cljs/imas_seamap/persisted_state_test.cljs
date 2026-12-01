;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.persisted-state-test
  "Round-trip tests for the URL-hash / autosave encoding.

   `encode-state` writes a pruned app-db to a transit+base64 string;
   `parse-state` reads one back through an allow-list (`filter-state`), which is
   the only thing standing between a crafted URL and app-db, so it must stay an
   explicit allow-list. There are three variants today (base, TMA, NHAT) that
   differ only in which paths they persist; these tests pin each variant's path
   set so that the planned move to feature-contributed paths (proposal section
   7) can be checked against the current behaviour, and so a path can't fall
   out of either list unnoticed."
  (:require [cljs.test :refer-macros [deftest testing is]]
            [clojure.set :as set]
            [goog.crypt.base64 :as b64]
            [cognitect.transit :as t]
            [imas-seamap.persisted-state :as utils]
            [imas-seamap.tas-marine-atlas.persisted-state :as tma-utils]
            [imas-seamap.natural-hazards-atlas.persisted-state :as nhat-utils]
            [imas-seamap.fixtures.production-hashes :as fixtures]))

;;; -----------------------------------------------------------------------------
;;; A db with a value at every path any variant persists
;;; -----------------------------------------------------------------------------

(def layer-a {:id 101 :name "Layer A" :server_type :wms})
(def layer-b {:id 202 :name "Layer B" :server_type :wms})
(def base-layer {:id 7 :name "Basemap"})

(def sample-db
  {:map {:center         [-42.1 146.9]
         :zoom           8
         :bounds         {:north -40 :south -44 :east 149 :west 144}
         :viewport-only? true
         :active-layers  [layer-a layer-b]
         :active-base-layer base-layer
         :layers         [layer-a layer-b]            ; never persisted
         :rich-layers    {:states {11 {:tab "filters" :alternate-views-selected 55}}
                          :rich-layers [{:id 11}]}}   ; only :states persisted
   :layer-state {:legend-shown #{layer-a}
                 :opacity      {layer-a 40 layer-b 100} ; 100 is the default and is dropped
                 :loading-state {layer-a :map.layer/loaded}}
   :filters {:layers "kelp" :other-layers "never"}
   :transect {:show? true :query {:type "LineString" :coordinates [[1 2] [3 4]]} :habitat :never}
   :feature {:location {:lat -42 :lng 147} :leaflet-props {:zoom 8} :status :never}
   :dynamic-pills {:states {3 {:active? true :region-control {:value ["x"]}}} :dynamic-pills [:never]}
   :autosave? true
   :story-maps {:featured-map {:id 9 :title "never"} :featured-maps [:never]}
   :state-of-knowledge
   {:boundaries {:active-boundary {:id "amp"} :active-boundary-layer layer-a
                 :amp   {:active-network "N" :active-park "P" :active-zone "Z" :active-zone-iucn "IV" :active-zone-id 5 :never 1}
                 :imcra {:active-provincial-bioregion "PB" :active-mesoscale-bioregion "MB"}
                 :meow  {:active-realm "R" :active-province "PR" :active-ecoregion "E"}}
    :statistics {:habitat {:show-layers? true :results [:never]}
                 :bathymetry {:show-layers? false}
                 :habitat-observations {:show-layers? true}}}
   :display {:sidebar {:selected "tab-activelayers" :collapsed :never}
             :catalogue {:main {:tab "org" :expanded #{"a-b"}} :region {:tab :never}}
             :pinned-legends? true
             :pinned-legends-scale 1.2
             :left-drawer true
             :left-drawer-tab "active-layers"
             :right-sidebars [{:id "sok" :type :state-of-knowledge}]
             :split-layer-range-value 0.3
             :split-layer-container-x 120
             :current-time 1600000000000
             :side-by-side {:active? true :split-ratio 35}
             :help-overlay :never}
   :current-view {:selected-cmip-phase-id 1 :selected-model-id 2 :selected-scenario-id 3
                  :selected-seasonal-data-id 4 :is-historic? false :selected-time-period-id "long"
                  :models [:never]}
   :independent-map-state {:map-2 {:display {:current-time 1700000000000}
                                   :current-view {:selected-cmip-phase-id 10 :selected-model-id 20 :selected-scenario-id 30
                                                  :selected-seasonal-data-id 40 :is-historic? true :selected-time-period-id "short"}}}
   :config {:url-base {:api-url-base "http://localhost:8000/api/"}}
   :never-persisted :never})

(def sample-as-encoded
  "sample-db after the renames encode-state applies, i.e. what a lossless parse
   must give back for the paths a variant persists."
  (-> sample-db
      (assoc-in [:map :active] [101 202])
      (assoc-in [:map :active-base] 7)
      (assoc-in [:story-maps :featured-map] 9)
      (assoc :legend-ids [101])
      (assoc :opacity-ids {101 40})
      ;; NHAT snapshots the current time as the time to restore after load
      (assoc-in [:display :load-time] 1600000000000)
      (assoc-in [:independent-map-state :map-2 :display :load-time] 1700000000000)))

;;; -----------------------------------------------------------------------------
;;; Path sets
;;; -----------------------------------------------------------------------------

(def common-paths
  "Persisted by every variant."
  [[:display :sidebar :selected] [:display :catalogue :main] [:display :left-drawer] [:display :left-drawer-tab]
   [:display :right-sidebars] [:display :split-layer-range-value] [:display :split-layer-container-x]
   [:filters :layers] [:transect :show?] [:transect :query] [:feature :location] [:feature :leaflet-props]
   [:dynamic-pills :states] [:autosave?]
   [:map :active] [:map :active-base] [:map :center] [:map :zoom] [:map :bounds] [:map :viewport-only?] [:map :rich-layers :states]
   [:story-maps :featured-map] [:legend-ids] [:opacity-ids]])

(def sok-paths
  [[:state-of-knowledge :boundaries :active-boundary] [:state-of-knowledge :boundaries :active-boundary-layer]
   [:state-of-knowledge :boundaries :amp :active-network] [:state-of-knowledge :boundaries :amp :active-park]
   [:state-of-knowledge :boundaries :amp :active-zone] [:state-of-knowledge :boundaries :amp :active-zone-iucn]
   [:state-of-knowledge :boundaries :amp :active-zone-id]
   [:state-of-knowledge :boundaries :imcra :active-provincial-bioregion] [:state-of-knowledge :boundaries :imcra :active-mesoscale-bioregion]
   [:state-of-knowledge :boundaries :meow :active-realm] [:state-of-knowledge :boundaries :meow :active-province]
   [:state-of-knowledge :boundaries :meow :active-ecoregion]
   [:state-of-knowledge :statistics :habitat :show-layers?] [:state-of-knowledge :statistics :bathymetry :show-layers?]
   [:state-of-knowledge :statistics :habitat-observations :show-layers?]])

(def pinned-legend-paths [[:display :pinned-legends?] [:display :pinned-legends-scale]])
(def current-time-path  [[:display :current-time]])

(def current-view-keys [:selected-cmip-phase-id :selected-model-id :selected-scenario-id :selected-seasonal-data-id :is-historic? :selected-time-period-id])
(def nhat-paths
  (concat [[:display :load-time] [:display :side-by-side :active?] [:display :side-by-side :split-ratio]
           [:independent-map-state :map-2 :display :current-time] [:independent-map-state :map-2 :display :load-time]]
          (for [k current-view-keys] [:current-view k])
          (for [k current-view-keys] [:independent-map-state :map-2 :current-view k])))

(def never-paths
  "Must not come back from any variant: not persisted, or junk."
  [[:never-persisted] [:config] [:map :layers] [:map :rich-layers :rich-layers] [:layer-state] [:filters :other-layers]
   [:transect :habitat] [:feature :status] [:dynamic-pills :dynamic-pills] [:story-maps :featured-maps]
   [:state-of-knowledge :boundaries :amp :never] [:state-of-knowledge :statistics :habitat :results]
   [:display :sidebar :collapsed] [:display :catalogue :region] [:display :help-overlay] [:current-view :models]])

(def variants
  {:base {:encode utils/encode-state      :parse utils/parse-state
          :persists (concat common-paths sok-paths pinned-legend-paths current-time-path)
          :drops    nhat-paths}
   :tma  {:encode tma-utils/encode-state  :parse tma-utils/parse-state
          :persists (concat common-paths pinned-legend-paths)
          :drops    (concat sok-paths current-time-path nhat-paths)}
   :nhat {:encode nhat-utils/encode-state :parse nhat-utils/parse-state
          :persists (concat common-paths current-time-path nhat-paths)
          :drops    (concat sok-paths pinned-legend-paths)}})

;;; -----------------------------------------------------------------------------
;;; Helpers
;;; -----------------------------------------------------------------------------

(defn leaf-paths
  "Every path to a non-nil, non-map value in a nested map.

   nil leaves are skipped because `filter-state` (via select-keys*) yields nil at
   every allowed path that is absent from the hash, so a parsed state is dense
   with nils and nil cannot be told apart from absent. (Note for section 7: when
   such a state is merge-in'd into app-db a nil *scalar* overwrites the db value,
   so an older hash lacking a path resets that path rather than leaving it be.)"
  ([m] (leaf-paths m []))
  ([m prefix]
   (cond
     (and (map? m) (seq m)) (mapcat (fn [[k v]] (leaf-paths v (conj prefix k))) m)
     (nil? m)               []
     :else                  [prefix])))

(defn under-allowed?
  "Is `path` equal to, or nested under, one of `allowed`?"
  [allowed path]
  (some #(= % (take (count %) path)) allowed))

(defn raw-hash
  "A hash built directly, bypassing encode-state, as an attacker would."
  [state]
  (b64/encodeString (t/write (t/writer :json) state)))

;;; -----------------------------------------------------------------------------
;;; Tests
;;; -----------------------------------------------------------------------------

(deftest round-trip-per-variant
  (doseq [[variant {:keys [encode parse persists drops]}] variants
          :let [parsed (parse (encode sample-db))]]
    (testing (str (name variant) ": every persisted path survives with its value")
      (doseq [path persists]
        (is (= (get-in sample-as-encoded path) (get-in parsed path))
            (str (name variant) " " path))))
    (testing (str (name variant) ": paths it does not persist are absent")
      (doseq [path (concat drops never-paths)]
        (is (nil? (get-in parsed path)) (str (name variant) " should drop " path))))
    (testing (str (name variant) ": nothing outside its persisted paths comes back")
      (doseq [leaf (leaf-paths parsed)]
        (is (under-allowed? persists leaf) (str (name variant) " unexpected " leaf))))))

(deftest encoding-is-stable
  (testing "encoding the same db twice gives the same hash"
    (doseq [[variant {:keys [encode]}] variants]
      (is (= (encode sample-db) (encode sample-db)) (name variant)))))

(deftest default-opacity-is-not-persisted
  (let [parsed (utils/parse-state (utils/encode-state sample-db))]
    (is (= {101 40} (:opacity-ids parsed)) "100% opacity (the default) is omitted")))

(deftest garbage-hashes-parse-to-empty
  (doseq [[variant {:keys [parse]}] variants
          bad ["" "not-base64!" (b64/encodeString "not transit") (raw-hash [1 2 3])]]
    (is (map? (parse bad)) (str (name variant) " " (pr-str bad)))))

(deftest crafted-hash-cannot-inject-unlisted-paths
  (let [evil {:never-persisted :evil
              :map {:layers [:evil] :active [101]}
              :display {:help-overlay :evil :left-drawer false}
              :layer-state {:legend-shown :evil}}]
    (doseq [[variant {:keys [parse]}] variants
            :let [parsed (parse (raw-hash evil))]]
      (testing (name variant)
        (is (nil? (:never-persisted parsed)))
        (is (nil? (get-in parsed [:map :layers])))
        (is (nil? (get-in parsed [:display :help-overlay])))
        (is (nil? (:layer-state parsed)))
        (is (= [101] (get-in parsed [:map :active])) "allowed paths still come through")
        (is (false? (get-in parsed [:display :left-drawer])))))))

(deftest crafted-hash-cannot-replace-config
  ;; `:config` was on the allow-list from a 2022 reset bugfix (ISA-297) although
  ;; no encoder has ever written it. :merge-state deep-merges the parsed hash
  ;; into app-db after :construct-urls has run, so a crafted URL could have
  ;; replaced [:config :urls] and redirected API requests. Removed 2026-12-01;
  ;; the URLs a deployment uses come only from the page's init arguments.
  (doseq [[variant {:keys [parse]}] variants
          :let [parsed (parse (raw-hash {:config {:urls {:layer-url "http://evil.example/"}}
                                         :map {:zoom 3}}))]]
    (testing (name variant)
      (is (nil? (:config parsed)) ":config must not pass the allow-list")
      (is (= 3 (get-in parsed [:map :zoom])) "the rest of the hash still parses"))))

(deftest production-fixtures-still-parse
  (doseq [[deployment entries] fixtures/hashes
          {:keys [note hash]} entries
          :let [parse (case deployment
                        :tas-marine-atlas      tma-utils/parse-state
                        :natural-hazards-atlas nhat-utils/parse-state
                        utils/parse-state)
                parsed (parse hash)]]
    (testing (str (name deployment) ": " note)
      (is (seq parsed) "fixture should decode to a non-empty state")
      (is (contains? parsed :map) "every shareable URL carries map state"))))
