;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.handlers-merge-test
  "The merge rules behind imas-seamap.handlers.registry. The registry itself is
   checked against the legacy per-deployment maps by scripts/handler-diff.clj."
  (:require [cljs.test :refer-macros [deftest testing is]]
            [imas-seamap.handlers.merge :as merge]))

(def base {:subs {:a :base-a :b :base-b} :events {:x :base-x}})
(def features {:feature/one   {:subs {:c :one-c}       :events {:x :one-x}}
               :feature/two   {:subs {:a :two-a}       :events {:y :two-y}}
               :feature/three {:subs {:c :three-c}     :events {}}})
(def order [:feature/one :feature/two :feature/three])

(deftest base-only
  (let [{:keys [handlers overrides]} (merge/handlers-for base features order #{} nil)]
    (is (= base handlers))
    (is (= {} overrides))))

(deftest features-add-and-override-in-order
  (let [{:keys [handlers overrides]} (merge/handlers-for base features order #{:feature/three :feature/one :feature/two} nil)]
    (testing "later features win regardless of the order the set lists them"
      (is (= :three-c (get-in handlers [:subs :c])))
      (is (= :two-a   (get-in handlers [:subs :a])))
      (is (= :one-x   (get-in handlers [:events :x]))))
    (testing "untouched keys survive"
      (is (= :base-b (get-in handlers [:subs :b])))
      (is (= :two-y  (get-in handlers [:events :y]))))
    (testing "every override is attributed to its source"
      (is (= {:feature/one [:x] :feature/two [:a] :feature/three [:c]} overrides)))))

(deftest disabled-features-are-ignored
  (let [{:keys [handlers]} (merge/handlers-for base features order #{:feature/two} nil)]
    (is (nil? (get-in handlers [:subs :c])))
    (is (= :base-x (get-in handlers [:events :x])))))

(deftest deployment-handlers-apply-last
  (let [dep {:subs {:a :dep-a} :events {:z :dep-z}}
        {:keys [handlers overrides]} (merge/handlers-for base features order #{:feature/two} dep)]
    (is (= :dep-a (get-in handlers [:subs :a])))
    (is (= :dep-z (get-in handlers [:events :z])))
    (is (= [:a] (:deployment overrides)))
    (is (= [:a] (:feature/two overrides)))))

(deftest unknown-features-are-ignored
  (is (= base (:handlers (merge/handlers-for base features order #{:feature/nope} nil)))))
