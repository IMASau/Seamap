;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.boot
  "Builds the boot sequence for a deployment from a base plus per-feature
   contributions (proposal section 6), replacing the three near-identical
   async-flow definitions each deployment used to carry.

   Pure data, no ClojureScript dependencies, so it can be unit-tested in node
   and loaded on the JVM by scripts/boot-diff.clj, which checks the generated
   flows against the hand-written ones they replaced.

   A feature contributes:
   - :requests           request specs added to :initialise-layers
                         ({:url <key in [:config :urls]> :on-success [...] :on-failure [...]})
   - :wait-for           events the \"everything loaded\" rule also waits for
   - :dispatch-on-start  events dispatched alongside :initialise-layers")

;;; -----------------------------------------------------------------------------
;;; Requests
;;; -----------------------------------------------------------------------------

(def default-on-failure [:ajax/default-err-handler])

(def base-requests
  "Fetched by every deployment."
  [{:url :site-configuration-url :on-success [:update-site-configuration] :on-failure [:update-site-configuration/error-handler]}
   {:url :layer-url              :on-success [:map/update-layers]}
   {:url :base-layer-url         :on-success [:map/update-base-layers]}
   {:url :base-layer-group-url   :on-success [:map/update-base-layer-groups]}
   {:url :descriptor-url         :on-success [:map/update-descriptors]}
   {:url :classification-url     :on-success [:map/update-classifications]}
   {:url :organisation-url       :on-success [:map/update-organisations]}
   {:url :category-url           :on-success [:map/update-categories]}
   {:url :keyed-layers-url       :on-success [:map/update-keyed-layers]}
   {:url :rich-layers-url        :on-success [:map/update-rich-layers]}
   {:url :dynamic-pills-url      :on-success [:update-dynamic-pills]}])

(def base-wait-for
  "Events that must all have been seen before the display is initialised."
  [:map/update-grouped-base-layers
   :map/update-layers
   :map/update-organisations
   :map/update-classifications
   :map/update-descriptors
   :map/update-categories
   :map/update-keyed-layers
   :update-dynamic-pills
   :map/join-keyed-layers
   :map/join-rich-layers])

(def feature-contributions
  {:feature/featured-maps
   {:requests [{:url :story-maps-url :on-success [:sm/update-featured-maps] :on-failure [:sm/update-featured-maps []]}]}

   :feature/state-of-knowledge
   {:requests          [{:url :region-reports-url   :on-success [:map/update-region-reports]}
                        {:url :amp-boundaries-url   :on-success [:sok/update-amp-boundaries]}
                        {:url :imcra-boundaries-url :on-success [:sok/update-imcra-boundaries]}
                        {:url :meow-boundaries-url  :on-success [:sok/update-meow-boundaries]}]
    :wait-for          [:map/update-region-reports
                        :sok/update-amp-boundaries
                        :sok/update-imcra-boundaries
                        :sok/update-meow-boundaries]
    :dispatch-on-start [[:sok/get-habitat-statistics]
                        [:sok/get-bathymetry-statistics]
                        [:sok/get-habitat-observations]]}

   :feature/hazard-layers
   {:requests [{:url :cmip-phases-url       :on-success [:current-view/update-cmip-phases]}
               {:url :scientific-models-url :on-success [:current-view/update-models]}
               {:url :scenarios-url         :on-success [:current-view/update-scenarios]}
               {:url :seasons-url           :on-success [:current-view/update-seasonal-datas]}]
    :wait-for [:current-view/update-cmip-phases
               :current-view/update-models
               :current-view/update-scenarios
               :current-view/update-seasonal-datas]}})

(def contribution-order
  [:feature/featured-maps :feature/state-of-knowledge :feature/hazard-layers])

(defn contributions
  "Base plus the contributions of the enabled features, in `contribution-order`."
  [features]
  (let [enabled (set features)]
    (reduce (fn [acc f]
              (let [{:keys [requests wait-for dispatch-on-start]} (get feature-contributions f)]
                (-> acc
                    (update :requests into requests)
                    (update :wait-for into wait-for)
                    (update :dispatch-on-start into dispatch-on-start))))
            {:requests base-requests :wait-for base-wait-for :dispatch-on-start []}
            (filter enabled contribution-order))))

(defn requests
  "Request specs for :initialise-layers, with the default failure handler filled in."
  [features]
  (mapv #(merge {:on-failure default-on-failure} %) (:requests (contributions features))))

;;; -----------------------------------------------------------------------------
;;; URLs
;;; -----------------------------------------------------------------------------

(def url-base-for
  "Which URL base a path under [:config :url-paths] is relative to. Everything
   else is relative to the API."
  {:story-maps          :wordpress-url-base
   :region-report-pages :wordpress-url-base
   :layer-previews      :media-url-base})

(defn construct-urls
  "[:config :urls] from the deployment's url-paths and the page's url-base:
   {:layer \"layers/\"} becomes {:layer-url \"<api>layers/\"}."
  [url-paths url-base]
  (into {}
        (for [[k path] url-paths]
          [(keyword (str (name k) "-url"))
           (str (get url-base (get url-base-for k :api-url-base)) path)])))

;;; -----------------------------------------------------------------------------
;;; The async-flow
;;; -----------------------------------------------------------------------------

(defn- dispatch-rule
  "A rule with :dispatch for a single event or :dispatch-n for several."
  [rule events]
  (case (count events)
    0 rule
    1 (assoc rule :dispatch (first events))
    (assoc rule :dispatch-n (vec events))))

(defn flow
  "The async-flow for booting a deployment.

   opts:
   - :loading-message    shown while loading (nil for the :ui/show-loading default)
   - :dispatch-on-start  events dispatched with :initialise-layers
   - :wait-for           events the display waits for before initialising
   - :on-loaded          events dispatched once loading has finished
   - :auth?              when true, initialize OIDC (:auth/fetch-config -> :auth/oidc-ready) before state/catalogue
   - :personas?          when true, fetch & resolve initial persona (:personas/fetch -> :personas/ready) before :initialise-layers
   mode: :fresh, or :hash-state / :save-state with `arg` the hash or shortcode."
  [{:keys [loading-message dispatch-on-start wait-for on-loaded auth? personas?]} mode arg]
  (let [post-auth-event   (if auth? :auth/oidc-ready :construct-urls)
        state-ready-event (case mode :fresh post-auth-event (:hash-state :save-state) :load-hash-state)
        start-trigger     (if personas? :personas/ready state-ready-event)
        init-display-evs  (cond-> [[:map/initialise-display]
                                   [:transect/maybe-query]]
                            personas? (conj [:personas/post-boot]))]
    {:first-dispatch (if loading-message [:ui/show-loading loading-message] [:ui/show-loading])
     :rules
     (-> [{:when :seen? :events :ui/show-loading :dispatch [:construct-urls]}]
         (into (when auth?
                 [{:when :seen? :events :construct-urls :dispatch [:auth/fetch-config]}]))
         (into (case mode
                 :fresh      []
                 :hash-state [{:when :seen? :events post-auth-event :dispatch [:load-hash-state arg]}]
                 :save-state [{:when :seen? :events post-auth-event :dispatch [:get-save-state arg [:load-hash-state]]}]))
         (into (when personas?
                 [{:when :seen? :events state-ready-event :dispatch [:personas/fetch]}]))
         (conj (dispatch-rule {:when :seen? :events start-trigger} (into [[:initialise-layers]] dispatch-on-start))
               {:when :seen-all-of? :events [:map/update-base-layers
                                             :map/update-base-layer-groups]
                :dispatch [:map/update-grouped-base-layers]}
               {:when :seen-all-of? :events [:map/update-layers
                                             :map/update-keyed-layers
                                             :map/update-rich-layers]
                :dispatch-n [[:map/join-keyed-layers]
                             [:map/join-rich-layers]]}
               {:when :seen-all-of? :events (vec wait-for)
                :dispatch-n init-display-evs}
               (assoc (dispatch-rule {:when :seen? :events :ui/hide-loading} on-loaded) :halt? true)
               {:when :seen-any-of? :events [:ajax/default-err-handler] :dispatch [:loading-failed] :halt? true}))}))

(defn options
  "Flow options for a deployment config."
  [{:keys [features branding] :as _deployment-config}]
  (let [{:keys [wait-for dispatch-on-start]} (contributions features)
        {:keys [welcome labels]} branding
        enabled (set features)]
    {:loading-message   (:loading labels)
     :dispatch-on-start dispatch-on-start
     :wait-for          wait-for
     :auth?             (boolean (enabled :feature/authentication))
     :personas?         (boolean (enabled :feature/personas))
     :on-loaded         (cond-> []
                          (and welcome (not (false? (:open-on-boot? welcome)))) (conj [:welcome-layer/open])
                          (enabled :feature/outage-message)                      (conj [:display.outage-message/open true]))}))
