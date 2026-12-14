;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.boot-test
  "The boot-flow builder. Its output for each real deployment is checked against
   the hand-written flows it replaced by scripts/boot-diff.clj."
  (:require [cljs.test :refer-macros [deftest testing is]]
            [imas-seamap.boot :as boot]
            [imas-seamap.config.deployments :as deployments]))

(defn- rule-for [flow trigger]
  (first (filter #(= trigger (:events %)) (:rules flow))))

(deftest base-flow-has-no-feature-work
  (let [opts (boot/options {:features #{} :branding {}})
        flow (boot/flow opts :fresh nil)]
    (is (= [:ui/show-loading] (:first-dispatch flow)) "no message means the handler default")
    (is (= [:initialise-layers] (:dispatch (rule-for flow :construct-urls))) "a single dispatch, not dispatch-n")
    (is (= boot/base-wait-for (:events (first (filter #(= [[:map/initialise-display] [:transect/maybe-query]] (:dispatch-n %)) (:rules flow))))))
    (is (= {:when :seen? :events :ui/hide-loading :halt? true} (rule-for flow :ui/hide-loading)) "nothing to open once loaded")))

(deftest modes-differ-only-in-how-state-is-loaded
  (let [opts  (boot/options {:features #{} :branding {}})
        fresh (boot/flow opts :fresh nil)
        hash  (boot/flow opts :hash-state "H")
        save  (boot/flow opts :save-state "S")]
    (is (= [:load-hash-state "H"] (:dispatch (rule-for hash :construct-urls))))
    (is (= [:get-save-state "S" [:load-hash-state]] (:dispatch (rule-for save :construct-urls))))
    (is (= [:initialise-layers] (:dispatch (rule-for hash :load-hash-state))))
    (is (= (count (:rules fresh)) (dec (count (:rules hash))) (dec (count (:rules save)))))))

(deftest features-contribute
  (let [opts (boot/options {:features #{:feature/state-of-knowledge :feature/featured-maps} :branding {}})
        flow (boot/flow opts :fresh nil)
        reqs (boot/requests #{:feature/state-of-knowledge :feature/featured-maps})]
    (testing "SOK dispatches its statistics requests alongside initialise-layers"
      (is (= [[:initialise-layers] [:sok/get-habitat-statistics] [:sok/get-bathymetry-statistics] [:sok/get-habitat-observations]]
             (:dispatch-n (rule-for flow :construct-urls)))))
    (testing "and the display waits for its responses"
      (is (every? (set (:wait-for opts)) [:sok/update-amp-boundaries :map/update-region-reports])))
    (testing "requests are base plus contributions, each with a failure handler"
      (is (= (+ (count boot/base-requests) 1 4) (count reqs)))
      (is (every? :on-failure reqs))
      (is (= [:sm/update-featured-maps []] (:on-failure (first (filter #(= :story-maps-url (:url %)) reqs))))))))

(deftest unknown-features-contribute-nothing
  (is (= (boot/contributions #{}) (boot/contributions #{:feature/settings :feature/nope}))))

(deftest branding-drives-the-loaded-dispatches
  (testing "welcome + outage"
    (is (= [[:welcome-layer/open] [:display.outage-message/open true]]
           (:on-loaded (boot/options {:features #{:feature/outage-message} :branding {:welcome {:title "x"}}})))))
  (testing "welcome that starts open via initial state is not re-opened"
    (is (= [[:display.outage-message/open true]]
           (:on-loaded (boot/options {:features #{:feature/outage-message} :branding {:welcome {:title "x" :open-on-boot? false}}})))))
  (testing "loading message"
    (is (= [:ui/show-loading "Loading X..."]
           (:first-dispatch (boot/flow (boot/options {:features #{} :branding {:labels {:loading "Loading X..."}}}) :fresh nil))))))

(deftest construct-urls-picks-the-right-base
  (let [urls (boot/construct-urls {:layer "layers/" :story-maps "wp-json/x" :layer-previews "layer_previews/"}
                                  {:api-url-base "A/" :media-url-base "M/" :wordpress-url-base "W/"})]
    (is (= {:layer-url "A/layers/" :story-maps-url "W/wp-json/x" :layer-previews-url "M/layer_previews/"} urls))))

(deftest every-deployment-builds-a-flow
  (doseq [[id config] deployments/deployments
          :let [flow (boot/flow (boot/options config) :fresh nil)]]
    (testing (name id)
      (is (= [:ui/show-loading] (subvec (:first-dispatch flow) 0 1)))
      (is (some #(= [:map/initialise-display] (first (:dispatch-n %))) (:rules flow)))
      (is (:halt? (last (:rules flow)))))))
