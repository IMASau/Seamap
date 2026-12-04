;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.persisted-state-test
  "Round-trip tests for the URL-hash / autosave encoding.

   `encode-state` writes a pruned app-db to a transit+base64 string;
   `parse-state` reads one back through an allow-list of the paths the
   deployment's features persist. That list is the only thing standing between a
   crafted URL and app-db, so it must stay an explicit allow-list. These tests pin
   each deployment's path set, check nothing outside it survives parsing, and
   check that hashes written by the pre-feature-driven encoders still read."
  (:require [cljs.test :refer-macros [deftest testing is]]
            [goog.crypt.base64 :as b64]
            [cognitect.transit :as t]
            [imas-seamap.persisted-state :as ps]
            [imas-seamap.config.deployments :as deployments]
            [imas-seamap.fixtures.legacy-hashes :as legacy]
            [imas-seamap.fixtures.production-hashes :as fixtures]))

;;; -----------------------------------------------------------------------------
;;; A db with a value at every path any deployment persists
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
  "sample-db after the id substitutions encode-state applies, i.e. what a
   lossless parse must give back for the paths a deployment persists."
  (-> sample-db
      (assoc-in [:map :active] [101 202])
      (assoc-in [:map :active-base] 7)
      (assoc-in [:story-maps :featured-map] 9)
      (assoc :legend-ids [101])
      (assoc :opacity-ids {101 40})
      ;; hazard-layers snapshots the current time as the time to restore after load
      (assoc-in [:display :load-time] 1600000000000)
      (assoc-in [:independent-map-state :map-2 :display :load-time] 1700000000000)))

;;; -----------------------------------------------------------------------------
;;; Expected path sets, per deployment
;;; -----------------------------------------------------------------------------

(def common-paths ps/base-paths)
(def sok-paths     (:paths (ps/feature-contributions :feature/state-of-knowledge)))
(def pinned-paths  (:paths (ps/feature-contributions :feature/pinned-legends)))
(def time-paths    (:paths (ps/feature-contributions :feature/time-dimension)))
(def sbs-paths     (:paths (ps/feature-contributions :feature/side-by-side-maps)))
(def hazard-paths  (:paths (ps/feature-contributions :feature/hazard-layers)))
(def all-feature-paths (concat sok-paths pinned-paths time-paths sbs-paths hazard-paths))

(def expected
  "What each deployment persists today. Differences from the per-deployment
   encoders this replaced: Seamap Australia, Antarctica and the kiosk no longer
   persist [:display :current-time] (no time dimension, so it was always nil);
   the kiosk no longer persists pinned legends (no such feature)."
  {:seamap-australia      (concat common-paths sok-paths pinned-paths)
   :futures-of-seafood    (concat common-paths pinned-paths time-paths)
   :seamap-antarctica     (concat common-paths pinned-paths)
   :tmag-kiosk            common-paths
   :tas-marine-atlas      (concat common-paths pinned-paths)
   :natural-hazards-atlas (concat common-paths time-paths sbs-paths hazard-paths)})

(def never-paths
  "Must not come back for any deployment: not persisted, or junk."
  [[:never-persisted] [:config] [:map :layers] [:map :rich-layers :rich-layers] [:layer-state] [:filters :other-layers]
   [:transect :habitat] [:feature :status] [:dynamic-pills :dynamic-pills] [:story-maps :featured-maps]
   [:state-of-knowledge :boundaries :amp :never] [:state-of-knowledge :statistics :habitat :results]
   [:display :sidebar :collapsed] [:display :catalogue :region] [:display :help-overlay] [:current-view :models]])

;;; -----------------------------------------------------------------------------
;;; Helpers
;;; -----------------------------------------------------------------------------

(defn leaf-paths
  "Every path to a non-map value in a nested map."
  ([m] (leaf-paths m []))
  ([m prefix]
   (if (and (map? m) (seq m))
     (mapcat (fn [[k v]] (leaf-paths v (conj prefix k))) m)
     [prefix])))

(defn under-allowed? [allowed path]
  (some #(= (vec %) (vec (take (count %) path))) allowed))

(defn raw-hash
  "A hash built directly, bypassing encode-state, as an attacker would."
  [state]
  (b64/encodeString (t/write (t/writer :json) state)))

(defn encode-for [id] (ps/encode-state (assoc sample-db :deployment-config (deployments/get-deployment id))))
(defn parse-for  [id hash] (ps/parse-state hash (:features (deployments/get-deployment id))))

;;; -----------------------------------------------------------------------------
;;; Tests
;;; -----------------------------------------------------------------------------

(deftest expected-paths-match-the-configs
  (testing "every deployment's expected path set is what its features derive"
    (doseq [[id paths] expected]
      (is (= (set (map vec paths)) (set (map vec (ps/persisted-paths (:features (deployments/get-deployment id))))))
          (name id)))))

(deftest round-trip-per-deployment
  (doseq [[id config] deployments/deployments
          :let [persists (expected id)
                drops    (remove (set (map vec persists)) (map vec all-feature-paths))
                parsed   (parse-for id (encode-for id))]]
    (testing (str (name id) ": every persisted path survives with its value")
      (doseq [path persists]
        (is (= (get-in sample-as-encoded path) (get-in parsed path)) (str (name id) " " (vec path)))))
    (testing (str (name id) ": paths it does not persist are absent")
      (doseq [path (concat drops never-paths)]
        (is (= ::absent (get-in parsed path ::absent)) (str (name id) " should drop " (vec path)))))
    (testing (str (name id) ": nothing outside its persisted paths comes back, and nothing is nil-filled")
      (doseq [leaf (leaf-paths parsed)]
        (is (under-allowed? persists leaf) (str (name id) " unexpected " leaf))
        (is (some? (get-in parsed leaf)) (str (name id) " nil at " leaf))))))

(deftest encoding-is-stable
  (doseq [id (keys deployments/deployments)]
    (is (= (encode-for id) (encode-for id)) (name id))))

(deftest default-opacity-is-not-persisted
  (is (= {101 40} (:opacity-ids (parse-for :seamap-australia (encode-for :seamap-australia))))))

(deftest garbage-hashes-parse-to-empty
  (doseq [bad ["" "not-base64!" (b64/encodeString "not transit") (raw-hash [1 2 3])]]
    (is (map? (parse-for :seamap-australia bad)) (pr-str bad))))

(deftest absent-paths-stay-absent
  (testing "a hash carrying only some paths yields only those paths, not nils for the rest"
    (is (= {:map {:zoom 3}} (parse-for :seamap-australia (raw-hash {:map {:zoom 3}}))))))

(deftest crafted-hash-cannot-inject-unlisted-paths
  (let [evil {:never-persisted :evil
              :config {:urls {:layer-url "http://evil.example/"}}
              :map {:layers [:evil] :active [101]}
              :display {:help-overlay :evil :left-drawer false}
              :layer-state {:legend-shown :evil}
              ;; a feature's paths are only allowed where the feature is on
              :state-of-knowledge {:boundaries {:active-boundary :evil}}
              :current-view {:selected-model-id :evil}}]
    (doseq [id (keys deployments/deployments)
            :let [parsed (parse-for id (raw-hash evil))]]
      (testing (name id)
        (is (nil? (:never-persisted parsed)))
        (is (nil? (:config parsed)) ":config must not pass the allow-list")
        (is (nil? (get-in parsed [:map :layers])))
        (is (nil? (get-in parsed [:display :help-overlay])))
        (is (nil? (:layer-state parsed)))
        (is (= [101] (get-in parsed [:map :active])) "allowed paths still come through")
        (is (false? (get-in parsed [:display :left-drawer])))))
    (is (= :evil (get-in (parse-for :seamap-australia (raw-hash evil)) [:state-of-knowledge :boundaries :active-boundary])) "SOK path allowed where SOK is on")
    (is (nil? (get-in (parse-for :tas-marine-atlas (raw-hash evil)) [:state-of-knowledge])) "and dropped where it is off")
    (is (nil? (get-in (parse-for :seamap-australia (raw-hash evil)) [:current-view])) "current view only on NHAT")))

(deftest legacy-hashes-still-read
  (testing "hashes written by the per-deployment encoders parse to the same values for every path still persisted"
    (doseq [[variant {:keys [deployments hash]}] legacy/hashes
            id deployments
            :let [parsed (parse-for id hash)]]
      (is (seq parsed) (str (name variant) " for " (name id)))
      (doseq [path (expected id)]
        (is (= (get-in sample-as-encoded path) (get-in parsed path)) (str (name variant) " " (name id) " " (vec path)))))))

(deftest reset-keeps-loaded-data-per-feature
  (let [db (assoc sample-db
                  :state-of-knowledge {:boundaries {:amp {:boundaries [:amp-b]}} :region-reports [:rr]}
                  :current-view {:cmip-phases [:c] :models [:m] :selected-model-id 2}
                  :habitat-colours {:a "red"})
        kept (fn [id] (ps/ajax-loaded-info (assoc db :deployment-config (deployments/get-deployment id))))]
    (testing "every deployment keeps the loaded data and its configuration"
      (doseq [id (keys deployments/deployments) :let [k (kept id)]]
        (is (= [layer-a layer-b] (get-in k [:map :layers])) (name id))
        (is (= {:a "red"} (:habitat-colours k)) (name id))
        (is (= (deployments/get-deployment id) (:deployment-config k)) (name id))
        (is (= ::absent (get-in k [:map :active-layers] ::absent)) (str (name id) " user state is not kept"))))
    (testing "SOK boundaries and region reports only where SOK is on"
      (is (= [:amp-b] (get-in (kept :seamap-australia) [:state-of-knowledge :boundaries :amp :boundaries])))
      (is (nil? (:state-of-knowledge (kept :tas-marine-atlas)))))
    (testing "current-view lists only on NHAT, and never the selections"
      (is (= [:c] (get-in (kept :natural-hazards-atlas) [:current-view :cmip-phases])))
      (is (= ::absent (get-in (kept :natural-hazards-atlas) [:current-view :selected-model-id] ::absent)))
      (is (nil? (:current-view (kept :seamap-australia)))))))

(deftest production-fixtures-still-parse
  (doseq [[deployment entries] fixtures/hashes
          {:keys [note hashstate]} entries
          :let [parsed (parse-for deployment hashstate)]]
    (testing (str (name deployment) ": " note)
      (is (seq parsed) "fixture should decode to a non-empty state")
      (is (contains? parsed :map) "every shareable URL carries map state"))))
