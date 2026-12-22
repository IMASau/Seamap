;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.personas-config-test
  "Unit tests for Phase 3 persona effective config, UI overrides, lazy boot-data
   diffing, active-layer reconciliation, and API request decoration."
  (:require [cljs.test :refer-macros [deftest testing is use-fixtures]]
            [re-frame.core :as re-frame]
            [re-frame.db]
            [imas-seamap.api :as api]
            [imas-seamap.boot :as boot]
            [imas-seamap.config.deployments :as deployments]
            [imas-seamap.config.personas :as personas-cfg]
            [imas-seamap.persisted-state :as persisted-state]
            [imas-seamap.subs.features]
            [imas-seamap.subs.branding]))

(defn reset-re-frame [f]
  (re-frame/clear-subscription-cache!)
  (f))

(use-fixtures :each reset-re-frame)

(deftest effective-config-merging-test
  (let [base-cfg {:id               :test-deploy
                  :features         #{:feature/transect-control
                                      :feature/data-download
                                      :feature/region-select
                                      :feature/settings}
                  :persona-features #{:feature/state-of-knowledge}
                  :layout           {:left-drawer {:tabs [:catalogue :active-layers :featured-maps]}
                                     :footer      [:footer/plot]}}]

    (testing "No active persona returns base deployment config unchanged"
      (is (= base-cfg (personas-cfg/effective-config base-cfg nil))))

    (testing "Named CLJS ui_preset removes features and merges layout"
      (let [persona {:slug "simple" :ui_preset "simplified"}
            eff     (personas-cfg/effective-config base-cfg persona)]
        (is (= #{:feature/settings} (:features eff)))
        (is (= [:catalogue :active-layers] (get-in eff [:layout :left-drawer :tabs])))
        (is (= [:footer/plot] (get-in eff [:layout :footer])))))

    (testing "JSON ui_overrides layers on top of preset and constrains features_add to registered superset"
      (let [persona {:slug         "researcher"
                     :ui_preset    "simplified"
                     :ui_overrides {:features_add    [":feature/state-of-knowledge"
                                                      ":feature/data-download"
                                                      ":feature/hazard-layers" ; NOT in registered superset
                                                      ":feature/unknown-flag"]
                                    :features_remove [":feature/settings"]
                                    :layout          {:footer []}}}
            eff     (personas-cfg/effective-config base-cfg persona)]
        (is (= #{:feature/state-of-knowledge :feature/data-download} (:features eff)))
        (is (not (contains? (:features eff) :feature/hazard-layers)))
        (is (= [] (get-in eff [:layout :footer])))
        (is (= [:catalogue :active-layers] (get-in eff [:layout :left-drawer :tabs])))))))

(deftest reactive-subscriptions-follow-effective-config-test
  (let [base-cfg (-> deployments/seamap-australia
                     (assoc :persona-features #{:feature/data-in-region}))]
    (reset! re-frame.db/app-db
            {:deployment-config base-cfg
             :personas          {:list        [{:slug      "simple"
                                                :ui_preset "simplified"}]
                                 :active-slug nil}})

    (is (true? @(re-frame/subscribe [:feature/enabled? :feature/transect-control])))
    (is (= [:catalogue :active-layers :featured-maps]
           (get-in @(re-frame/subscribe [:layout/config]) [:left-drawer :tabs])))

    (swap! re-frame.db/app-db assoc-in [:personas :active-slug] "simple")
    (re-frame/clear-subscription-cache!)

    (is (false? @(re-frame/subscribe [:feature/enabled? :feature/transect-control])))
    (is (= [:catalogue :active-layers]
           (get-in @(re-frame/subscribe [:layout/config]) [:left-drawer :tabs])))))

(deftest lazy-boot-contributions-test
  (testing "Only newly enabled features in boot/contribution-order are returned"
    (let [res (personas-cfg/lazy-boot-contributions
               #{:feature/featured-maps :feature/state-of-knowledge :feature/settings}
               #{:feature/featured-maps})]
      (is (= [:feature/state-of-knowledge] (:features res)))
      (is (= 4 (count (:requests res))))
      (is (= 3 (count (:dispatch-on-start res))))))

  (testing "Empty result when all enabled features are already loaded"
    (let [res (personas-cfg/lazy-boot-contributions
               #{:feature/featured-maps}
               #{:feature/featured-maps})]
      (is (= [] (:features res)))
      (is (= [] (:requests res)))
      (is (= [] (:dispatch-on-start res))))))

(deftest reconcile-active-layers-test
  (let [active    [{:id 1 :name "Old 1"} {:id 2 :name "Restricted 2"} {:id 3 :name "Old 3"}]
        catalogue [{:id 3 :name "Fresh 3"} {:id 1 :name "Fresh 1"} {:id 4 :name "New 4"}]
        {:keys [kept removed]} (personas-cfg/reconcile-active-layers active catalogue)]
    (is (= [{:id 1 :name "Fresh 1"} {:id 3 :name "Fresh 3"}] kept))
    (is (= [{:id 2 :name "Restricted 2"}] removed))))

(deftest api-decorate-request-test
  (let [db {:auth     {:user {:access-token "jwt-abc"}}
            :personas {:active-slug "researcher"}}]
    (testing "Attaches Bearer header and ?persona= on persona-scoped endpoints"
      (let [req (api/decorate-request db :layer-url {:method :get :uri "http://api/layers/"})]
        (is (= "http://api/layers/?persona=researcher" (:uri req)))
        (is (= {"Authorization" "Bearer jwt-abc"} (:headers req)))))

    (testing "Preserves existing query params"
      (let [req (api/decorate-request db :layer-url {:method :get :uri "http://api/layers/?format=json"})]
        (is (= "http://api/layers/?format=json&persona=researcher" (:uri req)))))

    (testing "Does not append ?persona= on non-persona-scoped endpoints"
      (let [req (api/decorate-request db :base-layer-url {:method :get :uri "http://api/baselayers/"})]
        (is (= "http://api/baselayers/" (:uri req)))
        (is (= {"Authorization" "Bearer jwt-abc"} (:headers req)))))

    (testing "Omits Authorization header when signed out"
      (let [req (api/decorate-request {:personas {:active-slug "public"}}
                                      :layer-url
                                      {:method :get :uri "http://api/layers/"})]
        (is (= "http://api/layers/?persona=public" (:uri req)))
        (is (nil? (:headers req)))))))

(deftest find-grouped-base-layer-test
  (let [grouped [{:id 1 :name "OSM" :layers []}
                 {:id 2 :name "Satellite" :layers [{:id 3 :name "Labels"}]}]]
    (is (= 1 (:id (personas-cfg/find-grouped-base-layer grouped 1))))
    (is (= 2 (:id (personas-cfg/find-grouped-base-layer grouped 2))))
    (is (= 2 (:id (personas-cfg/find-grouped-base-layer grouped 3))))
    (is (nil? (personas-cfg/find-grouped-base-layer grouped 99)))
    (is (nil? (personas-cfg/find-grouped-base-layer grouped nil)))))

(deftest resolve-initial-persona-precedence-test
  (let [personas [{:slug "public" :is_default true}
                  {:slug "educator" :is_default false}
                  {:slug "researcher" :is_default false}]]
    (testing "1. URL slug wins over everything else"
      (is (= {:slug "researcher" :missing-url-slug? false}
             (personas-cfg/resolve-initial-persona
              {:personas-list personas
               :url-slug      "researcher"
               :autosave-slug "educator"
               :stored-slug   "public"
               :fresh-boot?   false}))))

    (testing "Missing/restricted URL slug flags :missing-url-slug? true and falls back"
      (is (= {:slug "public" :missing-url-slug? true}
             (personas-cfg/resolve-initial-persona
              {:personas-list personas
               :url-slug      "secret-manager"
               :stored-slug   "educator"
               :fresh-boot?   false}))))

    (testing "2. Autosave slug beats standalone stored-slug"
      (is (= {:slug "educator" :missing-url-slug? false}
             (personas-cfg/resolve-initial-persona
              {:personas-list personas
               :autosave-slug "educator"
               :stored-slug   "researcher"
               :fresh-boot?   false}))))

    (testing "3. Standalone stored-slug applies on a truly fresh boot"
      (is (= {:slug "educator" :missing-url-slug? false}
             (personas-cfg/resolve-initial-persona
              {:personas-list personas
               :stored-slug   "educator"
               :fresh-boot?   true}))))

    (testing "4. Falls back to explicit default public persona when one exists"
      (is (= {:slug "public" :missing-url-slug? false}
             (personas-cfg/resolve-initial-persona
              {:personas-list personas
               :fresh-boot?   true}))))

    (testing "5. Falls back to nil (implicit default) when no persona has is_default=true"
      (is (= {:slug nil :missing-url-slug? false}
             (personas-cfg/resolve-initial-persona
              {:personas-list [{:slug "educator" :is_default false}
                               {:slug "researcher" :is_default false}]
               :fresh-boot?   true}))))))

(deftest boot-flow-sequences-auth-and-personas-before-layers-test
  (let [opts (boot/options {:features #{:feature/authentication :feature/personas}
                            :branding {}})
        flow (boot/flow opts :hash-state "H")
        rule-for (fn [ev] (first (filter #(= ev (:events %)) (:rules flow))))]
    (is (= [:auth/fetch-config] (:dispatch (rule-for :construct-urls))))
    (is (= [:load-hash-state "H"] (:dispatch (rule-for :auth/oidc-ready))))
    (is (= [:personas/fetch] (:dispatch (rule-for :load-hash-state))))
    (is (= [:initialise-layers] (:dispatch (rule-for :personas/ready))))
    (is (some #(= [:map/initialise-display] (first (:dispatch-n %))) (:rules flow)))
    (is (some #(= [:personas/post-boot] (last (:dispatch-n %))) (:rules flow)))))

(deftest persisted-state-round-trips-persona-slug-test
  (let [db {:deployment-config {:features #{:feature/personas}}
            :personas          {:active-slug "educator"}
            :map               {:active-layers [] :active-base-layer nil}
            :story-maps        {:featured-map nil}
            :layer-state       {:legend-shown #{} :opacity {}}}
        encoded (persisted-state/encode-state db)]
    (is (= "educator"
           (get-in (persisted-state/parse-state encoded #{:feature/personas})
                   [:personas :active-slug])))
    (is (nil?
         (get-in (persisted-state/parse-state encoded #{})
                 [:personas :active-slug])))))
