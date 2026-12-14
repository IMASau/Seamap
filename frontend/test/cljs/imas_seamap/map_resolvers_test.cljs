;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.map-resolvers-test
  "The displayed-layer resolver mechanics. The hazard-layer resolver itself lives
   with NHAT and is exercised by the app."
  (:require [cljs.test :refer-macros [deftest testing is use-fixtures]]
            [imas-seamap.map.resolvers :as r]))

(def layer-a {:id 1 :kind :a})
(def layer-b {:id 2 :kind :b})
(def base-lookup {1 layer-a 2 layer-b}) ; {catalogue-layer-id displayed-layer}

(def tag-a
  {:id :tag-a :feature :feature/x
   :signals (fn [map-id] [[:x/suffix map-id]])
   :inputs  (fn [db map-id] [(get-in db [:x map-id])])
   :resolve (fn [lookup [suffix]]
              (into {} (for [[k v] lookup] [k (if (= :a (:kind v)) (assoc v :name (str "a-" suffix)) v)])))})

(def tag-b
  {:id :tag-b :feature :feature/y
   :signals (fn [_] [[:y/one] [:y/two]])
   :inputs  (fn [db _] [(:y1 db) (:y2 db)])
   :resolve (fn [lookup [one two]]
              (into {} (for [[k v] lookup] [k (if (= :b (:kind v)) (assoc v :name (str one two)) v)])))})

(use-fixtures :each (fn [f] (reset! r/registry {}) (r/register! tag-a) (r/register! tag-b) (f) (reset! r/registry {})))

(deftest only-enabled-features-apply
  (is (= [] (r/active #{})))
  (is (= [:tag-a] (map :id (r/active #{:feature/x}))))
  (is (= [:tag-a :tag-b] (map :id (r/active #{:feature/x :feature/y :feature/other})))))

(deftest signals-and-inputs-line-up
  (let [features #{:feature/x :feature/y} db {:x {:map-2 "two"} :y1 "o" :y2 "t"}]
    (is (= [[:x/suffix :map-2] [:y/one] [:y/two]] (r/signals features :map-2)))
    (is (= ["two" "o" "t"] (r/inputs features db :map-2)))
    (is (= (count (r/signals features nil)) (count (r/inputs features db nil))))))

(deftest resolvers-apply-in-order-with-their-own-inputs
  (let [features #{:feature/x :feature/y}
        out (r/apply-resolvers base-lookup features :map-2 ["two" "o" "t"])]
    (is (= "a-two" (get-in out [1 :name])))
    (is (= "ot" (get-in out [2 :name])))
    (testing "lookup keys are untouched"
      (is (= (set (keys base-lookup)) (set (keys out)))))))

(deftest disabled-resolver-is-skipped-and-consumes-no-inputs
  (let [out (r/apply-resolvers base-lookup #{:feature/y} nil ["o" "t"])]
    (is (nil? (get-in out [1 :name])))
    (is (= "ot" (get-in out [2 :name])))))

(deftest no-resolvers-is-identity
  (is (= base-lookup (r/apply-resolvers base-lookup #{} nil []))))

(deftest register-replaces-by-id
  (r/register! (assoc tag-a :resolve (fn [lookup _] (assoc lookup :replaced true))))
  (is (:replaced (r/apply-resolvers {} #{:feature/x} nil ["x"]))))
