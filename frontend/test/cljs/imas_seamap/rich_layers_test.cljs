;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.rich-layers-test
  "Branch resolution for rich layers (docs/rich-layers-configuration.md,
   \"Branches\"): an alternate view that is itself a rich layer's main layer
   supplies its own timeline, CQL controls and side-by-side views while selected,
   falling back to the parent for the features it doesn't configure (the
   timeline excepted), and user selections live with the record defining the
   feature."
  (:require [cljs.test :refer-macros [deftest testing is]]
            [imas-seamap.map.rich-layers :as rl]))

(def layers (mapv (fn [i] {:id i :name (str "L" i)}) (range 1 13)))

(defn- api-control [prop data-type controller-type default]
  {:cql_property prop :label prop :data_type data-type :controller_type controller-type
   :default_value default :show_invalid true :icon nil :tooltip nil})

(defn- api-rich-layer [id layer-id slider-label & {:keys [alternate-views timeline side-by-side-views controls]}]
  {:id id :layer layer-id :tab_label (str "tab" id) :slider_label slider-label :alternate_view_label "View"
   :icon "layers" :tooltip "t"
   :alternate_views   (mapv (fn [l] {:layer l :sort_key nil}) alternate-views)
   :timeline          (mapv (fn [[l v]] {:layer l :value v :label (str v)}) timeline)
   :side_by_side_views (mapv (fn [l] {:layer l :display_name (str "sxs" l) :sort_key nil}) side-by-side-views)
   :controls          (vec controls)})

(def api-rich-layers
  [;; Q: another parent that also lists plain layer 3 as an alternate view. It is
   ;; first, so the layer lookup maps 3 -> Q; that must not make Q a branch of P.
   (api-rich-layer 300 10 "" :alternate-views [3] :side-by-side-views [11]
                   :controls [(api-control "year" "number" "dropdown" nil)])
   ;; P: the parent under test. Alternates: 2 (rich layer A), 3 (plain), 12 (rich layer C)
   (api-rich-layer 100 1 "P year" :alternate-views [2 3 12]
                   :timeline [[1 2024] [4 2020] [5 2015]]
                   :side-by-side-views [8]
                   :controls [(api-control "depth" "string" "dropdown" "shallow")])
   ;; A (layer 2): its own timeline and side-by-side views; no controls
   (api-rich-layer 200 2 "A year" :timeline [[2 2024] [6 2020]] :side-by-side-views [9])
   ;; C (layer 12): its own controls only
   (api-rich-layer 400 12 "" :controls [(api-control "year" "number" "dropdown" nil)])])

(def indexed (rl/index-rich-layers api-rich-layers))
(def P (first (filter #(= 100 (:id %)) (:rich-layers indexed))))

(defn- db
  ([states] (db states nil))
  ([states display]
   {:map     {:layers      layers
              :rich-layers (-> indexed (select-keys [:rich-layers :layer-lookup]) (assoc :states states))}
    :display display}))

(defn- enhance
  ([states] (enhance states nil))
  ([states async-datas]
   (rl/enhance-rich-layer P (rl/db->ctx (assoc-in (db states) [:map :rich-layers :async-datas] async-datas)))))

(defn- layer-ids [views] (mapv (comp :id :layer) views))

(deftest index-rich-layers-lookup
  (let [{:keys [layer-lookup rich-layer-children]} indexed]
    (testing "a rich layer's main layer always maps to its own record"
      (is (= 100 (layer-lookup 1)))
      (is (= 200 (layer-lookup 2)))
      (is (= 400 (layer-lookup 12))))
    (testing "other children map to the first rich layer referencing them"
      (is (= 300 (layer-lookup 3)))
      (is (= 100 (layer-lookup 4))))
    (is (= #{1 10} (rich-layer-children 3)))
    (is (= #{1} (rich-layer-children 4)))))

(deftest parent-branch
  (let [e (enhance {})]
    (is (= {:timeline 100 :controls 100 :side-by-side 100} (:sources e)))
    (is (= ["2024" "2020" "2015"] (map :label (:timeline e))))
    (is (= "P year" (:slider-label e)))
    (is (= ["depth"] (map :cql-property (:controls e))))
    (is (= [8] (layer-ids (:side-by-side-views e))))
    (is (nil? (:displayed-layer e)))
    (is (= "legend" (:tab e)))))

(deftest alternate-view-with-own-timeline-and-side-by-side
  (let [e (enhance {100 {:alternate-views-selected 2}})]
    (is (= {:timeline 200 :controls 100 :side-by-side 200} (:sources e)))
    (is (= ["2024" "2020"] (map :label (:timeline e))))
    (is (= "A year" (:slider-label e)))
    (is (= ["depth"] (map :cql-property (:controls e))) "controls inherited from the parent")
    (is (= [9] (layer-ids (:side-by-side-views e))))
    (is (= 2 (:id (:displayed-layer e))))
    (testing "a timeline member of the branch is displayed; navigation stays with the branch"
      (let [e (enhance {100 {:alternate-views-selected 2 :timeline-selected 6}})]
        (is (= 6 (:id (:displayed-layer e))))
        (is (= 200 (get-in e [:sources :timeline])))))))

(deftest alternate-view-with-own-controls-only
  (let [e (enhance {100 {:alternate-views-selected 12}})]
    (is (= {:timeline nil :controls 400 :side-by-side 100} (:sources e)))
    (is (empty? (:timeline e)) "no timeline of its own: the slider is hidden, not inherited")
    (is (nil? (:slider-label e)))
    (is (= ["year"] (map :cql-property (:controls e))))
    (is (= [8] (layer-ids (:side-by-side-views e))) "side-by-side inherited from the parent")))

(deftest plain-alternate-view-inherits-everything-but-the-timeline
  (let [e (enhance {100 {:alternate-views-selected 3}})]
    (is (= {:timeline nil :controls 100 :side-by-side 100} (:sources e))
        "Q references layer 3 too, but is not its rich layer, so it is not a branch")
    (is (empty? (:timeline e)))
    (is (= ["depth"] (map :cql-property (:controls e))))
    (is (= [8] (layer-ids (:side-by-side-views e))))
    (is (= 3 (:id (:displayed-layer e))))))

(deftest stale-alternate-view-selection-is-ignored
  (let [e (enhance {100 {:alternate-views-selected 999}})]
    (is (= {:timeline 100 :controls 100 :side-by-side 100} (:sources e)))
    (is (nil? (:displayed-layer e)))))

(deftest control-values-live-with-the-defining-record
  (let [states {100 {:alternate-views-selected 12 :controls {"depth" {:value "deep"}}}
                400 {:controls {"year" {:value 2001}}}}
        async  {400 {:controls {"year" {:values [1999 2001 2005]}}}}]
    (testing "on the alternate branch, C's controls and C's state"
      (let [{:keys [controls cql-filter] :as e} (enhance states async)]
        (is (= [2001] (map :value controls)))
        (is (= [[1999 2001 2005]] (map #(map :value (:values %)) controls)))
        (is (re-find #"2001" cql-filter))
        (is (= {"year" 2001} (rl/rich-layer->controls-value-map P (rl/db->ctx (assoc-in (db states) [:map :rich-layers :async-datas] async)))))
        (is (= {"year" 2001} (rl/rich-layer->controls-value-map e (rl/db->ctx (db states)))) "enhanced input accepted")))
    (testing "back on the parent, the parent's controls and the parent's state"
      (let [{:keys [controls cql-filter]} (enhance (update states 100 dissoc :alternate-views-selected) async)]
        (is (= ["deep"] (map :value controls)))
        (is (re-find #"deep" cql-filter))))))

(deftest side-by-side-selection-lives-with-the-defining-record
  (testing "parent's selection on the parent branch"
    (let [e (enhance {100 {:side-by-side-views-selected-id 8}})]
      (is (= 8 (get-in e [:side-by-side-views-selected :layer :id])))
      (is (= "L1" (:side-by-side-views-left-label-text e)))
      (is (= "sxs8" (:side-by-side-views-right-label-text e)))))
  (testing "a branch with its own side-by-side views doesn't see the parent's selection"
    (is (nil? (:side-by-side-views-selected (enhance {100 {:alternate-views-selected 2 :side-by-side-views-selected-id 8}}))))
    (is (= 9 (get-in (enhance {100 {:alternate-views-selected 2} 200 {:side-by-side-views-selected-id 9}})
                     [:side-by-side-views-selected :layer :id]))))
  (testing "a branch inheriting the parent's side-by-side views sees the parent's selection"
    (is (= 8 (get-in (enhance {100 {:alternate-views-selected 12 :side-by-side-views-selected-id 8}})
                     [:side-by-side-views-selected :layer :id])))))

(deftest enhancing-is-idempotent
  (let [ctx (rl/db->ctx (db {100 {:alternate-views-selected 2 :timeline-selected 6}}))
        e   (rl/enhance-rich-layer P ctx)]
    (is (= e (rl/enhance-rich-layer e ctx)))
    (is (= 6 (:id (rl/rich-layer->displayed-layer (first layers) ctx))))))

;;; Handlers

(defn- states-after [result] (get-in result [:db :map :rich-layers :states]))

(defn- select-alternate-view [db alt-layer-id]
  (rl/rich-layer-alternate-views-selected
   {:db db}
   [:_ (rl/enhance-rich-layer P (rl/db->ctx db)) (when alt-layer-id {:layer {:id alt-layer-id}})]))

(deftest alternate-view-switch-carries-the-timeline-position-by-label
  (testing "parent at 2020 (layer 4) -> A, whose 2020 is layer 6"
    (is (= {:alternate-views-selected 2 :timeline-selected 6}
           (-> (select-alternate-view (db {100 {:timeline-selected 4}}) 2) states-after (get 100)))))
  (testing "A at 2020 (layer 6) -> parent, whose 2020 is layer 4"
    (is (= 4 (-> (select-alternate-view (db {100 {:alternate-views-selected 2 :timeline-selected 6}}) nil) states-after (get-in [100 :timeline-selected])))))
  (testing "A at 2024 (its own layer) -> parent: 2024 is the parent's rest position, so no selection"
    (is (nil? (-> (select-alternate-view (db {100 {:alternate-views-selected 2 :timeline-selected 2}}) nil) states-after (get-in [100 :timeline-selected])))))
  (testing "no member with the same label -> slider resets"
    (is (nil? (-> (select-alternate-view (db {100 {:timeline-selected 5}}) 2) states-after (get-in [100 :timeline-selected])))))
  (testing "no timeline on the branch -> slider resets"
    (is (nil? (-> (select-alternate-view (db {100 {:timeline-selected 4}}) 12) states-after (get-in [100 :timeline-selected]))))))

(deftest alternate-view-switch-closes-a-side-by-side-that-changes-record
  (testing "-> A, which has its own side-by-side views: closed"
    (let [r (select-alternate-view (db {100 {:side-by-side-views-selected-id 8}} {:split-layer-container-x 300}) 2)]
      (is (nil? (get-in (states-after r) [100 :side-by-side-views-selected-id])))
      (is (nil? (get-in r [:db :display :split-layer-container-x])))
      (is (some #{[:map/popup-closed]} (:dispatch-n r)))
      (is (every? map? (vals (states-after r))) "no nil states created for rich layers that had none")))
  (testing "-> C, which inherits the parent's: stays open"
    (let [r (select-alternate-view (db {100 {:side-by-side-views-selected-id 8}} {:split-layer-container-x 300}) 12)]
      (is (= 8 (get-in (states-after r) [100 :side-by-side-views-selected-id])))
      (is (= 300 (get-in r [:db :display :split-layer-container-x])))
      (is (not (some #{[:map/popup-closed]} (:dispatch-n r)))))))

(deftest selections-write-to-the-defining-record
  (testing "control value -> C"
    (let [d (db {100 {:alternate-views-selected 12}})
          e (rl/enhance-rich-layer P (rl/db->ctx d))
          s (states-after (rl/rich-layer-control-selected {:db d} [:_ e (first (:controls e)) 2001]))]
      (is (= 2001 (get-in s [400 :controls "year" :value])))
      (is (nil? (get-in s [100 :controls])))))
  (testing "side-by-side view -> A"
    (let [d (db {100 {:alternate-views-selected 2}})
          e (rl/enhance-rich-layer P (rl/db->ctx d))
          s (states-after (rl/rich-layer-side-by-side-views-selected {:db d} [:_ e {:layer {:id 9}}]))]
      (is (= 9 (get-in s [200 :side-by-side-views-selected-id])))
      (is (nil? (get-in s [100 :side-by-side-views-selected-id])))))
  (testing "timeline member -> parent; the branch's own layer clears the selection"
    (let [d (db {100 {:alternate-views-selected 2}})
          e (rl/enhance-rich-layer P (rl/db->ctx d))]
      (is (= 6 (get-in (states-after (rl/rich-layer-timeline-selected {:db d} [:_ e {:layer {:id 6}}])) [100 :timeline-selected])))
      (is (nil? (get-in (states-after (rl/rich-layer-timeline-selected {:db d} [:_ e {:layer {:id 2}}])) [100 :timeline-selected]))))))

(deftest reset-filters-clears-the-effective-controls
  (let [d (db {100 {:alternate-views-selected 12 :controls {"depth" {:value "deep"}}}
               400 {:controls {"year" {:value 2001}}}})
        e (rl/enhance-rich-layer P (rl/db->ctx d))
        s (states-after (rl/rich-layer-reset-filters {:db d} [:_ e]))]
    (is (nil? (get-in s [100 :alternate-views-selected])))
    (is (= {} (get-in s [400 :controls])) "cleared controls are removed, not left as nil entries")
    (is (= "deep" (get-in s [100 :controls "depth" :value])) "the parent's filters weren't in effect, so are left alone")))

(deftest filters-tab-fetches-values-for-the-defining-record
  (let [fetches (fn [r] (filter #(= :map.rich-layer/get-cql-filter-values (first %)) (:dispatch-n r)))]
    (let [d (db {100 {:alternate-views-selected 12}})
          r (rl/rich-layer-tab {:db d} [:_ (rl/enhance-rich-layer P (rl/db->ctx d)) "filters"])]
      (is (= 400 (some-> (fetches r) first second (rl/source-id :controls)))))
    (testing "not refetched once present"
      (let [d (assoc-in (db {100 {:alternate-views-selected 12}}) [:map :rich-layers :async-datas 400 :controls] {"year" {:values [1 2]}})
            r (rl/rich-layer-tab {:db d} [:_ (rl/enhance-rich-layer P (rl/db->ctx d)) "filters"])]
        (is (empty? (fetches r)))))
    (testing "legend tab doesn't fetch"
      (let [d (db {})]
        (is (empty? (fetches (rl/rich-layer-tab {:db d} [:_ (rl/enhance-rich-layer P (rl/db->ctx d)) "legend"]))))))))
