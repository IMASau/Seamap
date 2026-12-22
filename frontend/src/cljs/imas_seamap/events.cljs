;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.events
  (:require [ajax.core :as ajax]
            [imas-seamap.api :as api]
            [imas-seamap.auth.oidc :as oidc]
            [imas-seamap.boot :as boot]
            [imas-seamap.config.personas :as personas-cfg]
            [clojure.set :refer [rename-keys] :as set]
            [clojure.string :as string]
            [clojure.data.xml :as xml]
            [clojure.data.zip.xml :as zx]
            [clojure.zip :as zip]
            [goog.dom :as gdom]
            [cljs.spec.alpha :as s]
            [imas-seamap.blueprint :as b]
            [imas-seamap.db :as db]
            [imas-seamap.utils :refer [copy-text encode-state geonetwork-force-xml merge-in parse-state append-params-from-map ajax-loaded-info ids->layers first-where]]
            [imas-seamap.map.events :as mevents]
            [imas-seamap.map.rich-layers :as rich-layers :refer [db->ctx enhance-rich-layer rich-layer->displayed-layer]]
            [imas-seamap.map.utils :as mutils :refer [habitat-layer? download-link latlng-distance init-layer-legend-status init-layer-opacities visible-layers]]
            [re-frame.core :as re-frame]
            #_[debux.cs.core :refer [dbg] :include-macros true]))

(defn not-yet-implemented
  "Register this handler against event symbols that don't have a
  handler yet"
  [db [sym & _args :as _event-v]]
  (js/console.warn "Warning: no handler for" sym "implemented yet")
  db)

(defn construct-urls
  "Builds [:config :urls] from the deployment's url-paths and the page's url-base."
  [db _]
  (assoc-in db [:config :urls]
            (boot/construct-urls (get-in db [:config :url-paths]) (get-in db [:config :url-base]))))

(defn apply-deployment-config
  "Store the deployment config in app-db and apply what it says about the state:
   its :initial-state (deep-merged), its :url-paths (merged over the base paths),
   and its map CRS, centre, zoom, zoom limits, bounds and max bounds. Used at boot and again
   on :re-boot, since a reset starts from the default db, which knows nothing
   about the deployment."
  [db {:keys [initial-state url-paths] :as deployment-config}]
  (cond-> db
    deployment-config
    (-> (assoc :deployment-config deployment-config)
        (merge-in initial-state)
        (update-in [:config :url-paths] merge url-paths)
        (update :map merge (select-keys (:map deployment-config) [:crs :center :zoom :min-zoom :max-zoom :bounds :max-bounds])))))

(defn initial-db
  "The app-db a deployment boots with: the base schema with the runtime URL bases
   and the deployment config applied."
  [api-url-base media-url-base wordpress-url-base img-url-base deployment-config]
  (-> db/default-db
      (assoc-in [:config :url-base]
                {:api-url-base       api-url-base
                 :media-url-base     media-url-base
                 :wordpress-url-base wordpress-url-base
                 :img-url-base       img-url-base})
      (apply-deployment-config deployment-config)))

(defn boot
  "Boot a deployment. The boot flow (requests to make, events to wait for, what to
   dispatch once loaded) is built by imas-seamap.boot from the deployment config's
   features and branding."
  [{:keys [save-code hash-code] {:keys [seamap-app-state seamap-persona]} :local-storage/get} [_ api-url-base media-url-base wordpress-url-base img-url-base & [deployment-config]]]
  (let [opts      (boot/options deployment-config)
        boot-mode (cond
                    (seq save-code)        :save-state
                    (seq hash-code)        :hash-state
                    (seq seamap-app-state) :autosave
                    :else                  :fresh)
        db        (-> (initial-db api-url-base media-url-base wordpress-url-base img-url-base deployment-config)
                      (assoc-in [:boot :mode] boot-mode)
                      (assoc-in [:personas :stored-slug] (when (seq seamap-persona) seamap-persona)))]
    {:db         db
     :async-flow (cond ; Choose async boot flow based on what information we have for the DB:
                   (seq save-code)        (boot/flow opts :save-state save-code)        ; A shortform save-code that can be used to query for a hash-code
                   (seq hash-code)        (boot/flow opts :hash-state hash-code)        ; A hash-code that can be decoded into the DB's initial state
                   (seq seamap-app-state) (boot/flow opts :hash-state seamap-app-state) ; Same as hash-code, except that we use the one stored in local storage
                   :else                  (boot/flow opts :fresh nil))}))               ; No information, so we start with an empty DB

(defn merge-state
  "Takes a hash-code and merges it into the current application state."
  [{:keys [db]} [_ hash-code]]
  (let [parsed-state (-> (parse-state hash-code (personas-cfg/effective-features db))
                         (dissoc :story-maps))
        parsed-state (-> parsed-state
                         (update
                          :display
                          dissoc
                          :left-drawer ; discard the left drawer open/closed state
                          :right-sidebars) ; discard the right sidebar state
                         (cond->
                          (not (get-in parsed-state [:display :left-drawer])) ; if the left drawer was closed, then discard the tab state
                           (update :display dissoc :left-drawer-tab)))
        db           (merge-in db parsed-state)
        {:keys [active active-base zoom center]} (:map db)
        startup-layers (get-in db [:map :keyed-layers :startup] [])

        active-layers (if active
                        (vec (filter identity (ids->layers active (get-in db [:map :layers]))))
                        startup-layers)
        active-base   (->> (get-in db [:map :grouped-base-layers]) (filter (comp #(= active-base %) :id)) first)
        db            (-> db
                          (assoc-in [:map :active-layers] active-layers)
                          (assoc-in [:map :active-base-layer] active-base))

        {:keys [opacity-ids]} db
        layers        (get-in db [:map :layers])
        legends-shown (init-layer-legend-status layers active) ; the active layers' legends are shown at boot, so they display in the pinned legends panel when the app loads
        legend-layers (remove nil? (ids->layers legends-shown layers))
        ctx           (db->ctx db)
        legends-get   (concat
                       (map #(rich-layer->displayed-layer % ctx) legend-layers) ; displayed layers to get legends for
                       (filter identity (map #(rich-layers/rich-layer->side-by-side-views-selected-layer % ctx) legend-layers))) ; get legends for any side-by-side views
        db            (-> db
                          (assoc-in [:layer-state :legend-shown] legends-shown)
                          (assoc-in [:layer-state :opacity] (init-layer-opacities layers opacity-ids)))

        feature-location      (get-in db [:feature :location])
        feature-leaflet-props (get-in db [:feature :leaflet-props])
        rich-layers           (get-in db [:map :rich-layers :rich-layers])
        cql-get
        (->>
         active ; get CQL filters for all applicable active layers
         (mapv #(get-in db [:map :rich-layers :layer-lookup %]))
         (mapv (fn [id] (first-where #(= (:id %) id) rich-layers))))

        dynamic-pills (get-in db [:dynamic-pills :dynamic-pills])
        active-dynamic-pills (filter #(get-in db [:dynamic-pills :states (:id %) :active?]) dynamic-pills)]
    {:db         db
     :dispatch-n
     (concat
      [[:map/update-map-view {:zoom zoom :center center}]
       (when (and feature-location feature-leaflet-props)
         [:map/feature-info-dispatcher feature-leaflet-props feature-location])
       [:map/popup-closed]]
      (mapv #(vector :map.layer/get-legend %) (filter identity legends-get))
      (mapv #(vector :map.rich-layer/get-cql-filter-values %) (filter identity cql-get))
      (mapv #(vector :dynamic-pill.region-control/get-values %) active-dynamic-pills))}))

(defn- apply-persona-default-map-state
  "Apply a persona's `default_map_state` (`save_state_hash`, `layer_ids`,
   `base_layer_id`, `center`, `zoom`) onto `db`, falling back to `:keyed-layers :startup`
   only when the persona defines neither `save_state_hash` nor `layer_ids`."
  [db persona]
  (let [{:keys [save_state_hash layer_ids base_layer_id center zoom]} (:default_map_state persona)
        all-layers     (get-in db [:map :layers])
        grouped-bases  (get-in db [:map :grouped-base-layers])
        startup-layers (get-in db [:map :keyed-layers :startup] [])
        ;; If a SaveState hash is attached, merge it first and reconcile layers against permitted catalogue
        parsed-save    (when (seq save_state_hash)
                         (parse-state save_state_hash (personas-cfg/effective-features db)))
        save-center    (get-in parsed-save [:map :center])
        save-zoom      (get-in parsed-save [:map :zoom])
        db             (if parsed-save
                         (let [db' (merge-in db (dissoc parsed-save :story-maps))
                               ids (get-in parsed-save [:map :active])]
                           (cond-> db'
                             (seq ids)
                             (assoc-in [:map :active-layers]
                                       (vec (remove nil? (ids->layers ids all-layers))))))
                         db)
        active-layers  (cond
                         (seq layer_ids)      (vec (remove nil? (ids->layers layer_ids all-layers)))
                         (seq save_state_hash) (get-in db [:map :active-layers] [])
                         :else                 startup-layers)
        active-base    (or (personas-cfg/find-grouped-base-layer
                            grouped-bases
                            (or base_layer_id (get-in parsed-save [:map :active-base])))
                           (get-in db [:map :active-base-layer])
                           (first grouped-bases))
        db             (-> db
                           (assoc-in [:map :active-layers] active-layers)
                           (assoc-in [:map :active-base-layer] active-base)
                           (cond->
                             (and (vector? center) (= 2 (count center))) (assoc-in [:map :center] center)
                             (some? zoom)                                (assoc-in [:map :zoom] zoom)))
        view-opts      (cond
                         (or center zoom)           (cond-> {}
                                                      center (assoc :center center)
                                                      zoom   (assoc :zoom zoom))
                         (or save-center save-zoom) (cond-> {}
                                                      save-center (assoc :center save-center)
                                                      save-zoom   (assoc :zoom save-zoom))
                         (seq active-layers)        {:bounds (:bounding_box (first active-layers))}
                         :else                      (select-keys (:map db) [:zoom :center :bounds]))]
    {:db       db
     :dispatch [:map/update-map-view view-opts]}))

(defn- default-public-persona
  "Return the persona explicitly marked `is_default`, or nil (meaning the
   implicit default: no persona active / full permitted catalogue)."
  [db]
  (some #(when (:is_default %) %) (get-in db [:personas :list])))

(defn- apply-standard-reset-state [db]
  (let [startup-layers (get-in db [:map :keyed-layers :startup] [])
        db             (-> db
                           (assoc-in [:map :active-layers] startup-layers)
                           (assoc-in [:map :active-base-layer] (first (get-in db [:map :grouped-base-layers]))))
        {:keys [zoom center bounds]} (:map db)]
    {:db       db
     :dispatch [:map/update-map-view (if (seq startup-layers) {:bounds (:bounding_box (first startup-layers))} {:zoom zoom :center center :bounds bounds})]}))

(defn re-boot [{:keys [db]} _]
  (let [db           (merge-in db/default-db (ajax-loaded-info db))
        db           (apply-deployment-config db (:deployment-config db))
        db           (assoc db :initialised true)
        personas-on? (contains? (personas-cfg/effective-features db) :feature/personas)
        default-p    (when personas-on? (default-public-persona db))
        target-slug  (:slug default-p) ; nil when no persona is marked is_default
        current-slug (get-in db [:personas :active-slug])]
    (cond
      ;; Active persona differs from default (including resetting back to nil / implicit default):
      ;; re-fetch the catalogue for `target-slug` and apply defaults once layers arrive.
      (and personas-on? (not= current-slug target-slug))
      (let [db'      (-> db
                         (assoc-in [:personas :active-slug] target-slug)
                         (assoc-in [:personas :switching?] true)
                         (assoc-in [:personas :apply-defaults-on-refresh?] true)
                         (assoc-in [:personas :last-removed-layers] nil))
            urls     (get-in db' [:config :urls])
            features (personas-cfg/effective-features db')
            reqs     (personas-cfg/catalogue-refresh-requests features)]
        (cond-> {:db                   db'
                 :local-storage/remove (if target-slug
                                         {:name :seamap-app-state}
                                         [{:name :seamap-app-state} {:name :seamap-persona}])
                 :dispatch             [:boot/load-pending-features]
                 :http-xhrio           (vec (for [{:keys [url on-success]} reqs]
                                              (api/decorate-request
                                               db' url
                                               {:method          :get
                                                :uri             (get urls url)
                                                :response-format (ajax/json-response-format {:keywords? true})
                                                :on-success      on-success
                                                :on-failure      [:ajax/default-err-handler]})))}
          target-slug (assoc :local-storage/set {:name :seamap-persona :value target-slug})))

      ;; Already on an explicit default persona: apply its default_map_state directly
      default-p
      (assoc (apply-persona-default-map-state db default-p)
             :local-storage/remove {:name :seamap-app-state})

      ;; Implicit default (no active persona, no explicit default persona): standard reset
      :else
      (assoc (apply-standard-reset-state db)
             :local-storage/remove [{:name :seamap-app-state} {:name :seamap-persona}]))))

(defn loading-screen [db [_ msg]]
  (assoc db
         :loading true
         :loading-message (or msg "Loading Seamap Layers...")))

(defn application-loaded [db _]
  (assoc db :loading false))

(defn loading-failed [db _]
  (assoc db :load-error-msg "Something went wrong!"))

(defn initialise-db [_ _]
  {:db db/default-db
   :dispatch [:db-initialised]})

(defn load-hash-state
  [{:keys [db]} [_ hash-code]]
  (let [parsed (parse-state hash-code (personas-cfg/effective-features db))
        db     (-> (merge-in db parsed)
                   (cond-> (and (seq hash-code) (not= hash-code "null"))
                     (-> (assoc-in [:boot :raw-hash] hash-code)
                         (assoc-in [:boot :hash-active-ids] (get-in parsed [:map :active]))
                         (assoc-in [:boot :hash-persona-slug] (get-in parsed [:personas :active-slug])))))]
    (merge
     {:db db}
     (when (and hash-code (not= hash-code "null"))
       {:dispatch [:map/update-map-view (assoc (:map db) :instant? true)]}))))

(defn get-save-state
  "Uses a shortcode to retrieve a save-state. On success dispatches an event with
   the retrieved save-state."
  [{:keys [db]} [_ shortcode dispatch]]
  (let [save-state-url (get-in db [:config :urls :save-state-url])]
    {:db db
     :http-xhrio
     [{:method          :get
       :uri             (append-params-from-map save-state-url {:id shortcode})
       :response-format (ajax/json-response-format {:keywords? true})
       :on-success      [:get-save-state-success dispatch]
       :on-failure      [:ajax/default-err-handler]}]}))

(defn get-save-state-success [_ [_ dispatch save-state]]
  {:dispatch (conj dispatch (-> save-state first :hashstate))})

(defn initialise-layers
  "Requests the data every deployment needs plus whatever its effective features
   contribute (see imas-seamap.boot/requests), attaching auth headers and active
   `?persona=` params where applicable."
  [{:keys [db]} _]
  (let [urls     (get-in db [:config :urls])
        features (personas-cfg/effective-features db)
        loaded   (into (set (get-in db [:boot :loaded-features]))
                       (filter (set features) boot/contribution-order))]
    {:db         (assoc-in db [:boot :loaded-features] loaded)
     :http-xhrio (vec (for [{:keys [url on-success on-failure]} (boot/requests features)]
                        (api/decorate-request
                         db url
                         {:method          :get
                          :uri             (get urls url)
                          :response-format (ajax/json-response-format {:keywords? true})
                          :on-success      on-success
                          :on-failure      on-failure})))}))

(defn load-pending-feature-boot-data
  "Lazily fetch boot data for any features newly enabled by a persona override
   (within the deployment's registered superset) that have not yet been loaded."
  [{:keys [db]} _]
  (let [urls                                           (get-in db [:config :urls])
        {:keys [features requests dispatch-on-start]}  (personas-cfg/lazy-boot-contributions
                                                        (personas-cfg/effective-features db)
                                                        (get-in db [:boot :loaded-features]))]
    (if (empty? features)
      {:db db}
      (cond-> {:db (update-in db [:boot :loaded-features] into features)}
        (seq requests)
        (assoc :http-xhrio
               (vec (for [{:keys [url on-success on-failure]} requests]
                      (api/decorate-request
                       db url
                       {:method          :get
                        :uri             (get urls url)
                        :response-format (ajax/json-response-format {:keywords? true})
                        :on-success      on-success
                        :on-failure      on-failure}))))
        (seq dispatch-on-start)
        (assoc :dispatch-n dispatch-on-start)))))

;;; -----------------------------------------------------------------------------
;;; OIDC Authentication Event Handlers
;;; -----------------------------------------------------------------------------

(defn auth-fetch-config
  [{:keys [db]} _]
  {:db db
   :http-xhrio [{:method          :get
                 :uri             (get-in db [:config :urls :auth-config-url])
                 :response-format (ajax/json-response-format {:keywords? true})
                 :on-success      [:auth/config-loaded]
                 :on-failure      [:auth/config-failed]}]})

(defn auth-config-loaded
  [{:keys [db]} [_ config]]
  {:db        (assoc-in db [:auth :config] config)
   :auth/init {:config   config
               :on-ready [:auth/oidc-ready]}})

(defn auth-config-failed
  [{:keys [db]} [_ err]]
  {:db (-> db
           (assoc-in [:auth :config] {:enabled false})
           (assoc-in [:auth :ready?] true)
           (assoc-in [:auth :error] (str err)))})

(defn auth-oidc-ready
  [{:keys [db]} [_ {:keys [user stashed-state error]}]]
  (cond-> {:db (-> db
                   (assoc-in [:auth :user] user)
                   (assoc-in [:auth :ready?] true)
                   (assoc-in [:auth :error] error))}
    (seq stashed-state)
    (assoc :dispatch [:load-hash-state stashed-state])))

(defn auth-user-loaded
  [db [_ user]]
  (-> db
      (assoc-in [:auth :user] user)
      (assoc-in [:auth :renewing?] false)
      (assoc-in [:auth :error] nil)))

(defn auth-user-unloaded
  [db _]
  (-> db
      (assoc-in [:auth :user] nil)
      (assoc-in [:auth :renewing?] false)))

(defn auth-session-expired
  [{:keys [db]} _]
  (if (get-in db [:auth :renewing?])
    {:db db}
    {:db                (assoc-in db [:auth :renewing?] true)
     :auth/silent-renew {:on-success [:auth/user-loaded]
                         :on-failure [:auth/silent-renew-error]}}))

(defn auth-silent-renew-error
  [db [_ err]]
  (-> db
      (assoc-in [:auth :user] nil)
      (assoc-in [:auth :renewing?] false)
      (assoc-in [:auth :error] err)))

(defn auth-sign-in
  [{:keys [db]} [_ {:keys [encoded-state]}]]
  {:db           db
   :auth/sign-in {:encoded-state (or encoded-state (encode-state db))}})

(defn auth-sign-out
  [{:keys [db]} [_ {:keys [encoded-state]}]]
  {:db            db
   :auth/sign-out {:encoded-state (or encoded-state (encode-state db))}})

;;; -----------------------------------------------------------------------------
;;; Persona Lifecycle, Switching & Restricted-Link Event Handlers
;;; -----------------------------------------------------------------------------

(defn personas-fetch
  [{:keys [db]} _]
  {:db db
   :http-xhrio [(api/decorate-request
                 db :personas-url
                 {:method          :get
                  :uri             (get-in db [:config :urls :personas-url])
                  :response-format (ajax/json-response-format {:keywords? true})
                  :on-success      [:personas/loaded]
                  :on-failure      [:personas/failed]})]})

(defn personas-loaded
  [{:keys [db]} [_ personas-list]]
  (let [boot-mode (get-in db [:boot :mode])
        hash-slug (get-in db [:boot :hash-persona-slug])
        url-slug  (when (#{:hash-state :save-state} boot-mode) hash-slug)
        auto-slug (when (= :autosave boot-mode) hash-slug)
        {:keys [slug missing-url-slug?]}
        (personas-cfg/resolve-initial-persona
         {:personas-list personas-list
          :url-slug      url-slug
          :autosave-slug auto-slug
          :stored-slug   (get-in db [:personas :stored-slug])
          :fresh-boot?   (= :fresh boot-mode)})]
    {:db       (-> db
                   (assoc-in [:personas :list] (vec personas-list))
                   (assoc-in [:personas :active-slug] slug)
                   (assoc-in [:personas :loaded?] true)
                   (assoc-in [:personas :missing-url-slug?] missing-url-slug?))
     :dispatch [:personas/ready]}))

(defn personas-failed
  [{:keys [db]} _]
  {:db       (-> db
                 (assoc-in [:personas :list] [])
                 (assoc-in [:personas :active-slug] nil)
                 (assoc-in [:personas :loaded?] true))
   :dispatch [:personas/ready]})

(defn personas-ready [db _] db)

(defn personas-apply-defaults
  [{:keys [db]} _]
  (if-let [persona (personas-cfg/active-persona db)]
    (apply-persona-default-map-state db persona)
    (apply-standard-reset-state db)))

(defn personas-post-boot
  "After initial display loads: apply persona default_map_state on a truly fresh
   boot, or check whether a shared link needs sign-in for a restricted persona/layer."
  [{:keys [db]} _]
  (let [boot-mode      (get-in db [:boot :mode])
        fresh?         (= :fresh boot-mode)
        shared-link?   (boolean (#{:hash-state :save-state} boot-mode))
        auth-enabled?  (and (contains? (personas-cfg/effective-features db) :feature/authentication)
                            (boolean (get-in db [:auth :config :enabled])))
        signed-out?    (nil? (api/access-token db))
        missing-slug?  (boolean (get-in db [:personas :missing-url-slug?]))
        hash-ids       (get-in db [:boot :hash-active-ids])
        loaded-id-set  (set (map :id (get-in db [:map :layers])))
        missing-ids    (vec (remove loaded-id-set hash-ids))]
    (cond
      (and fresh? (personas-cfg/active-persona db))
      {:db db :dispatch [:personas/apply-defaults]}

      (and shared-link? auth-enabled? signed-out? missing-slug?)
      {:db (assoc-in db [:personas :pending-restricted-link]
                     {:reason :restricted-persona
                      :hash   (get-in db [:boot :raw-hash])})}

      (and shared-link? auth-enabled? signed-out? (seq missing-ids))
      {:db db
       :http-xhrio [(api/decorate-request
                     db :check-restricted-layers-url
                     {:method          :post
                      :uri             (get-in db [:config :urls :check-restricted-layers-url])
                      :params          {:layer_ids missing-ids}
                      :format          (ajax/json-request-format)
                      :response-format (ajax/json-response-format {:keywords? true})
                      :on-success      [:personas/check-restricted-result]
                      :on-failure      [:personas/check-restricted-ignored]})]}

      :else
      {:db db})))

(defn personas-check-restricted-result
  [db [_ {:keys [any_restricted]}]]
  (if any_restricted
    (assoc-in db [:personas :pending-restricted-link]
              {:reason :restricted-layers
               :hash   (get-in db [:boot :raw-hash])})
    db))

(defn personas-check-restricted-ignored [db _] db)

(defn personas-dismiss-restricted-link
  [db _]
  (assoc-in db [:personas :pending-restricted-link] nil))

(defn personas-sign-in-for-link
  [{:keys [db]} _]
  (let [raw-hash (or (get-in db [:personas :pending-restricted-link :hash])
                     (get-in db [:boot :raw-hash])
                     (encode-state db))]
    {:db           (assoc-in db [:personas :pending-restricted-link] nil)
     :auth/sign-in {:encoded-state raw-hash}}))

(defn personas-switch
  "Switch to another permitted persona mid-session: preserve map position &
   active layers, apply the target persona's default base layer if configured,
   re-fetch persona-scoped catalogue endpoints, and lazily load any newly
   enabled feature boot data."
  [{:keys [db]} [_ slug]]
  (let [db'             (-> db
                            (assoc-in [:personas :active-slug] slug)
                            (assoc-in [:personas :switching?] true)
                            (assoc-in [:personas :last-removed-layers] nil))
        persona         (personas-cfg/active-persona db')
        {:keys [base_layer_id save_state_hash]} (:default_map_state persona)
        target-base-id  (or base_layer_id
                            (when (seq save_state_hash)
                              (get-in (parse-state save_state_hash (personas-cfg/effective-features db'))
                                      [:map :active-base])))
        target-base     (personas-cfg/find-grouped-base-layer
                         (get-in db' [:map :grouped-base-layers])
                         target-base-id)
        db'             (cond-> db'
                          target-base (assoc-in [:map :active-base-layer] target-base))
        urls            (get-in db' [:config :urls])
        features        (personas-cfg/effective-features db')
        reqs            (personas-cfg/catalogue-refresh-requests features)]
    {:db                db'
     :local-storage/set {:name :seamap-persona :value slug}
     :dispatch-n        [[:boot/load-pending-features]
                         [:maybe-autosave]]
     :http-xhrio        (vec (for [{:keys [url on-success]} reqs]
                               (api/decorate-request
                                db' url
                                {:method          :get
                                 :uri             (get urls url)
                                 :response-format (ajax/json-response-format {:keywords? true})
                                 :on-success      on-success
                                 :on-failure      [:ajax/default-err-handler]})))}))

(defn personas-layers-refreshed
  "Process newly fetched catalogue layers (same pipeline as `:map/update-layers`),
   reconcile active layers against them (preserving map view and keeping permitted
   active layers), or apply defaults if triggered by `:re-boot`."
  [{:keys [db]} [_ new-layers]]
  (let [layers                 (mevents/process-layers new-layers)
        apply-defaults?        (boolean (get-in db [:personas :apply-defaults-on-refresh?]))
        {:keys [kept removed]} (personas-cfg/reconcile-active-layers
                                (get-in db [:map :active-layers])
                                layers)
        prev-opacity           (get-in db [:layer-state :opacity])
        prev-legends           (get-in db [:layer-state :legend-shown])
        db'                    (-> db
                                   (assoc-in [:map :layers] layers)
                                   (assoc-in [:map :active-layers] kept)
                                   (assoc-in [:layer-state :opacity] (init-layer-opacities layers prev-opacity))
                                   (assoc-in [:layer-state :legend-shown] (init-layer-legend-status layers prev-legends))
                                   (assoc-in [:personas :switching?] false)
                                   (assoc-in [:personas :apply-defaults-on-refresh?] false)
                                   (assoc-in [:personas :last-removed-layers] (when-not apply-defaults? (mapv :name removed))))]
    {:db         db'
     :dispatch-n (cond-> [[:map/join-keyed-layers]
                          [:map/join-rich-layers]]
                   apply-defaults? (conj [:personas/apply-defaults]))}))

(defn help-layer-toggle [db _]
  (update-in db [:display :help-overlay] not))

(defn help-layer-open [db _]
  (assoc-in db [:display :help-overlay] true))

(defn help-layer-close [db _]
  (assoc-in db [:display :help-overlay] false))

;;; Allow optional force-open arg to override already-seen cookie
(defn welcome-layer-open [{db :db cookies :cookie/get} [_ force-open]]
  (if-not (and (:seen-welcome cookies) (not force-open))
    {:db (assoc-in db [:display :welcome-overlay] true)}))

(defn welcome-layer-close
  "Close the welcome dialogue, remembering not to show it again when asked to and
   the deployment's welcome config does not say :remember? false (TMA shows its
   acknowledgement on every visit)."
  [{:keys [db]} [_ dont-show-again?]]
  (let [remember? (not (false? (get-in db [:deployment-config :branding :welcome :remember?])))]
    (cond-> {:db (assoc-in db [:display :welcome-overlay] false)}
      (and dont-show-again? remember?) (assoc :cookie/set {:name :seen-welcome :value true})))) ; Can't do a simple :cookie/set `:value dont-show-again?` because that sets the value of the cookie to "false" instead of false, which is truthy. Better to only set the cookie if we are given a value.

(defn layer-show-info [{:keys [db]} [_ layer]]
  ;; `layer` is the catalogue layer; the card displays the rich-layer's
  ;; currently-displayed layer, but the CQL filter is keyed off the
  ;; catalogue layer so we resolve it here (and snapshot it on the card)
  ;; while we still have it.
  (let [ctx        (db->ctx db)
        cql-filter (mutils/layer->cql-filter layer ctx)
        {:keys [metadata_url] :as displayed-layer}
        (rich-layer->displayed-layer layer ctx)]
    ;; This regexp: has been relaxed slightly; it used to be a strict
    ;; UUIDv4 matcher, but is now case-insensitive and just looks for 32
    ;; alpha-nums with optional hyphens. I assume this is from records
    ;; re-hosted in our server, but with IDs created externally, but
    ;; it's just not that important to be strict here, regardless:
    (if (and metadata_url (re-matches #"(?i)^https://metadata\.imas\.utas\.edu\.au/geonetwork/srv/eng/catalog.search#/metadata/[0-9a-f]{8}\-?[0-9a-f]{4}\-?[0-9a-f]{4}\-?[0-9a-f]{4}\-?[0-9a-f]{12}$" metadata_url))
      {:db         (assoc-in db [:display :info-card] :display.info/loading)
       :http-xhrio {:method          :get
                    :uri             (-> displayed-layer :metadata_url geonetwork-force-xml)
                    :response-format (ajax/text-response-format)
                    :on-success      [:map.layer/update-metadata displayed-layer cql-filter]
                    :on-failure      [:map.layer/metadata-error]}}
      {:db (assoc-in db [:display :info-card] {:layer displayed-layer :cql-filter cql-filter})})))

;; (xml/alias-uri 'mcp "http://schemas.aodn.org.au/mcp-2.0")
;; (xml/alias-uri 'gmd "http://www.isotc211.org/2005/gmd")
;; (xml/alias-uri 'gco "http://www.isotc211.org/2005/gco")
;;; There's some unfortunate verbosity here.  Ideally we'd alias-uri
;;; as above, but that doesn't work in clojurescript because it can't
;;; automatically create namespaces.  We can create the namespaces
;;; manually... except that the mcp namespace would wind up with a
;;; single file 0.cljs, which is invalid.  So we just do it the long
;;; way.
(defn layer-receive-metadata [db [_ layer cql-filter raw-response]]
  (let [zipped           (-> raw-response xml/parse-str zip/xml-zip)
        constraints      (zx/xml1-> zipped
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmdb%2F2.0/MD_Metadata
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmdb%2F2.0/identificationInfo
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmri%2F1.0/MD_DataIdentification
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmri%2F1.0/resourceConstraints
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmco%2F1.0/MD_LegalConstraints)
        license-link     (zx/xml1-> constraints
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmco%2F1.0/reference
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fcit%2F2.0/CI_Citation
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fcit%2F2.0/onlineResource
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fcit%2F2.0/CI_OnlineResource
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fcit%2F2.0/linkage
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fgco%2F1.0/CharacterString
                                    zx/text)
        license-img      (zx/xml1-> constraints
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmco%2F1.0/graphic
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmcc%2F1.0/MD_BrowseGraphic
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmcc%2F1.0/linkage
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fcit%2F2.0/CI_OnlineResource
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fcit%2F2.0/linkage
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fgco%2F1.0/CharacterString
                                    zx/text)
        license-name     (zx/xml1-> constraints
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmco%2F1.0/reference
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fcit%2F2.0/CI_Citation
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fcit%2F2.0/title
                                    :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fgco%2F1.0/CharacterString
                                    zx/text)
        other (zx/xml->  constraints
                         :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fmco%2F1.0/otherConstraints
                         :xmlns.http%3A%2F%2Fstandards.iso.org%2Fiso%2F19115%2F-3%2Fgco%2F1.0/CharacterString
                         zx/text)]
    (assoc-in db [:display :info-card]
              {:layer        layer
               :cql-filter   cql-filter
               :license-name license-name
               :license-link license-link
               :license-img  license-img
               :constraints  (if (seq? other) (first other) other)
               :other        (when (seq? other) (rest other))})))

(defn layer-receive-metadata-err [db [_ & _err]]
  (assoc-in db [:display :info-card] :display.info/error))

(defn layer-close-info [db _]
  (assoc-in db [:display :info-card] nil))

(defn- geojson->linestring [geojson]
  ;; No assertions or anything for now (could make the geojson spec more explicit, but this will be fine)
  (get-in geojson [:geometry :coordinates]))

(defn- coords->linestring
  "Turn a list of coords into a formatted linestring parameter, ie
  comma-separated pairs of space-separated coords."
  [coords]
  (->> coords
       (map (partial string/join " "))
       (string/join ",")))

(defn- geojson-linestring->bbox [coords]
  (let [[minx miny maxx maxy]
        (reduce
         (fn [[minx miny maxx maxy] [x y]]
           [(min minx x) (min miny y) (max maxx x) (max maxy y)])
         [js/Number.POSTIVE_INFINITY js/Number.POSTIVE_INFINITY js/Number.NEGATIVE_INFINITY js/Number.NEGATIVE_INFINITY]
         coords)]
    {:west  minx
     :south miny
     :east  maxx
     :north maxy}))

(defn- linestring->distance [linestring]
  (:distance
   (reduce
    (fn [{:keys [prev-latlng] :as acc} curr-latlng]
      (-> acc
          (update :distance + (latlng-distance prev-latlng curr-latlng))
          (assoc :prev-latlng curr-latlng)))
    {:distance 0 :prev-latlng (first linestring)}
    (rest linestring))))

(defn transect-query [{{db-map :map :as db} :db} [_ geojson]]
  ;; Reset the transect before querying (and paranoia to avoid
  ;; unlikely race conditions; do this before dispatching)
  (let [query-id (gensym)
        linestring (geojson->linestring geojson)
        db (assoc db :transect {:query geojson
                                :query-id query-id
                                :distance (linestring->distance linestring)
                                :habitat :loading
                                :bathymetry :loading})
        ctx (db->ctx db)
        visible-layers (map #(rich-layer->displayed-layer % ctx) (visible-layers db-map))
        habitat-layers (filter habitat-layer? visible-layers)]
    (merge
     {:db         db
      :dispatch-n (cond-> [[:maybe-autosave]]
                    (seq habitat-layers) ; only display transect plot if there's an active habitat layer
                    (conj [:transect.plot/show]
                          [:transect.query/habitat query-id linestring]
                          [:transect.query/bathymetry query-id linestring]))})))

(defn transect-maybe-query [{:keys [db]}]
  ;; When existing transect state is rehydrated it will have the
  ;; query, but that will need to be re-executed. Only do this if we
  ;; actually have a query of course:
  (when-let [query (get-in db [:transect :query])]
    {:dispatch [:transect/query query]}))

(defn transect-query-cancel [db]
  (let [clear-loading (fn [val] (if (= val :loading) [] val))]
    (-> db
        (update :transect dissoc :query-id)
        (update-in [:transect :habitat] clear-loading)
        (update-in [:transect :bathymetry] clear-loading))))

(defn transect-query-error [{:keys [db]} [_ type query-id {:keys [last-error failure response] :as _http-response}]]
  (when (= query-id
           (get-in db [:transect :query-id]))
    (let [status-text (cond
                        (= failure :timeout) (str "Remote server timed out querying " (name type))
                        ;; We'll guess it's a server time out due to complexity, here:
                        (= type :habitat) "Transect too complex.  Try using fewer layers or a shorter transect."
                        :default
                        (str "Error querying " (name type) ": " (or (:status-text response)
                                                                    (:debug-message  response)
                                                                    last-error)))]
      {:db      (assoc-in db [:transect type] status-text)
       :message [status-text b/INTENT-DANGER]})))

(defn transect-query-habitat [{{db-map :map :as db} :db} [_ query-id linestring]]
  (let [ctx (db->ctx db)
        visible-layers (map #(rich-layer->displayed-layer % ctx) (visible-layers db-map))
        habitat-layers (filter habitat-layer? visible-layers)
        ;; Note, we reverse because the top layer is last, so we want
        ;; its features to be given priority in this search, so it
        ;; must be at the front of the list:
        layer-names    (->> habitat-layers (map :layer_name) reverse (string/join ","))
        api-url-base   (get-in db [:config :url-base :api-url-base])]
    (if (seq habitat-layers)
      {:db         db
       :http-xhrio {:method          :get
                    :uri             (str api-url-base "habitat/transect/")
                    :params          {:layers layer-names
                                      :line   (->> linestring
                                                   (map #(mutils/project-coords % "EPSG:3112"))
                                                   coords->linestring)}
                    :response-format (ajax/json-response-format {:keywords? true})
                    :on-success      [:transect.query.habitat/success query-id]
                    :on-failure      [:transect.query/failure :habitat query-id]}}
      ;; No layers to query; reset habitat to no-results:
      {:db (assoc-in db [:transect :habitat] [])})))

(defn transect-query-habitat-success [db [_ query-id response]]
  (cond-> db
    (= query-id (get-in db [:transect :query-id]))
    (assoc-in [:transect :habitat] response)))

(defn transect-query-bathymetry [{:keys [db]} [_ query-id linestring]]
  (if-let [{:keys [server_url layer_name] :as _bathy-layer}
           (first (get-in db [:map :keyed-layers :transect-bathy]))]
    {:db         db
     :http-xhrio {:method          :get
                  :uri             server_url
                  :params          {:REQUEST    "GetTransect"
                                    :LAYER      layer_name
                                    :SERVICE    "WMS"
                                    :LINESTRING (coords->linestring linestring)
                                    :CRS        "EPSG:4326"
                                    :format     "text/xml"
                                    :VERSION    "1.1.1"}
                  :response-format (ajax/text-response-format)
                  :on-success      [:transect.query.bathymetry/success query-id]
                  :on-failure      [:transect.query/failure :bathymetry query-id]}}
    ;; Otherwise, don't bother with ajax; immediately return no results
    {:db (assoc-in db [:transect :bathymetry] [])}))

(defn transect-query-bathymetry-success [db [_ query-id response]]
  (if (= query-id
         (get-in db [:transect :query-id]))
    (let [zipped      (->> response xml/parse-str zip/xml-zip)
          data-points (zx/xml1-> zipped :transect :transectData)
          num-points  (zx/xml1->  data-points (zx/attr :numPoints) js/parseInt)
          values      (zx/xml-> data-points :dataPoint :value zx/text js/parseFloat)
          increment   (/ 100 num-points)]
      (assoc-in db [:transect :bathymetry]
                (vec (map-indexed (fn [i v] [(* i increment) (if (js/isNaN v) nil (- v))]) values))))
    db))

(defn transect-drawing-start [{:keys [db]} _]
  {:db       (-> db
                 (assoc-in [:map :controls :transect] true)
                 (assoc-in [:transect :query] nil))
   :dispatch [:left-drawer/close]})

(defn transect-drawing-finish [db _]
  (assoc-in db [:map :controls :transect] false))

(defn transect-drawing-clear [db _]
  (update-in db [:transect] merge {:show?      false
                                   :query      nil
                                   :distance   nil
                                   :habitat    nil
                                   :bathymetry nil}))

(defn transect-drawing-toggle [{:keys [db]} _]
  {:dispatch
   (cond
     (get-in db [:transect :query])         [:transect.draw/clear]
     (get-in db [:map :controls :transect]) [:transect.draw/disable]
     :default                               [:transect.draw/enable])})

(defn transect-visibility-toggle [db _]
  (update-in db [:transect :show?] not))

(defn transect-visibility-show [db _]
  (assoc-in db [:transect :show?] true))

(defn transect-visibility-hide [db _]
  (assoc-in db [:transect :show?] false))

(defn transect-onmousemove [db [_ {:keys [percentage]}]]
  (assoc-in db [:transect :mouse-percentage] percentage))

(defn transect-onmouseout [db _]
  (assoc-in db [:transect :mouse-percentage] nil))

(defn download-show-link [db [_ layer bounds download-type cql-filter]]
  (let [api-url-base (get-in db [:config :url-base :api-url-base])
        time         (mutils/ms-to-iso (get-in db [:display :current-time]))] ; time is necessary for GeoTIFF of Thredds layers. Without image x-axis is lat and y-axis is time, with x-axis is lon and y-axis is lat
    (update-in
     db [:map :controls :download]
     merge {:link         (download-link layer bounds download-type {:api-url-base api-url-base
                                                                     :time         time
                                                                     :cql-filter   cql-filter})
            :layer        layer
            :type         download-type
            :bbox         bounds
            :cql-filter   cql-filter
            :display-link true})))

(defn close-download-dialogue [db _]
  (assoc-in db [:map :controls :download :display-link] false))

(defn ajax [db [_ url {:keys [handler err-handler override-opts]
                       :or   {handler     :ajax/default-success-handler
                              err-handler :ajax/default-err-handler}
                       :as opts}]]
  (ajax/GET url
            (merge
             {:handler #(re-frame/dispatch [handler %])
              :error-handler #(re-frame/dispatch [err-handler %])
              :response-format :json :keywords? true}
             override-opts))
  db)

(defn default-success-handler [db [_ response]]
  (js/console.info "Received AJAX response" response)
  db)

(defn default-err-handler [db [_ response]]
  (js/console.info "AJAX error response" response)
  db)

(defn show-message [_ctx [_ message intent-or-opts]]
  (let [opts (merge {:intent b/INTENT-WARNING}
                   (if (map? intent-or-opts) intent-or-opts {:intent intent-or-opts}))]
   {:message [message opts]}))

(defn clear-message [db _]
  (. b/toaster clear)
  db)

(defn create-save-state [{:keys [db]} _]
  (let [save-state-url (get-in db [:config :urls :save-state-url])]
    {:http-xhrio [{:method          :post
                   :uri             save-state-url
                   :params          {:hashstate (encode-state db)}
                   :format          (ajax/json-request-format)
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:create-save-state-success]
                   :on-failure      [:create-save-state-failure]}]}))

(defn create-save-state-success
  [_ [_ response]]
  (let [url (str js/location.origin js/location.pathname "#" (:id response))]
    (copy-text url)
    {:message ["URL copied to clipboard!"
               {:intent b/INTENT-SUCCESS :icon "clipboard"}]}))

(defn create-save-state-failure
  [_ _]
  {:message ["Failed to generate URL!"
             {:intent b/INTENT-WARNING :icon "warning-sign"}]})

(defn catalogue-select-tab [{:keys [db]} [_ catid tabid]]
  (let [db (assoc-in db [:display :catalogue catid :tab] tabid)]
    {:db       db
     :dispatch [:maybe-autosave]}))

(defn catalogue-toggle-node [{:keys [db]} [_ catid nodeid]]
  (let [nodes (get-in db [:display :catalogue catid :expanded])
        db    (update-in db [:display :catalogue catid :expanded] (if (nodes nodeid) disj conj) nodeid)]
    {:db       db
     :dispatch [:maybe-autosave]}))

(defn catalogue-add-node [{:keys [db]} [_ catid nodeid]]
  (let [db (update-in db [:display :catalogue catid :expanded] conj nodeid)]
   {:db       db
    :dispatch [:maybe-autosave]}))

(defn catalogue-add-nodes-to-layer
  "Opens nodes in catalogue along path to specified layer"
  [{:keys [db]} [_ catid layer tab categories]]
  (let [sorting-info (:sorting db)
        node-ids   (reduce
                    (fn [node-ids category]
                      (let [sorting-id (get-in sorting-info [category (category layer) 1])
                            node-id (-> (last node-ids)
                                        (or tab)
                                        (str "|" sorting-id))]
                        (conj node-ids node-id)))
                    [] categories)]
    {:dispatch-n (map #(vec [:ui.catalogue/add-node catid %]) node-ids)}))

(defn sidebar-open [{:keys [db]} [_ tabid]]
  (let [{:keys [selected collapsed]} (get-in db [:display :sidebar])
        db (-> db
               (assoc-in [:display :sidebar :selected] tabid)
               ;; Allow the left tab to close as well as open, if clicking same icon:
               (assoc-in [:display :sidebar :collapsed] (and (= tabid selected) (not collapsed))))]
    {:db       db
     :dispatch [:maybe-autosave]}))

(defn sidebar-close [db _]
  (assoc-in db [:display :sidebar :collapsed] true))

(defn sidebar-toggle [db _]
  (update-in db [:display :sidebar :collapsed] not))

(defn focus-search [_ _]
  (.focus (gdom/getElement "layer-search")))

;;; Slightly hacky, in that we manually cancel everything that might
;;; be in flight. Convenient for the user though.
(defn global-drawing-cancel [db _]
  (-> db
      (assoc-in [:map :controls :transect] false)
      (assoc-in [:map :controls :download :selecting] false)))

(defn selection-list-reorder
  [{:keys [db]} [_ src-idx dst-idx data-path]]
  (let [data (get-in db data-path)
        element (get data src-idx)
        removed (into [] (concat (subvec data 0 src-idx) (subvec data (+ src-idx 1) (count data))))
        readded (into [] (concat (subvec removed 0 dst-idx) [element] (subvec removed dst-idx (count removed))))
        db (assoc-in db data-path readded)]
    {:db       db
     :dispatch [:maybe-autosave]}))

(defn left-drawer-toggle [{:keys [db]} _]
  {:db       (update-in db [:display :left-drawer] not)
   :dispatch [:maybe-autosave]})

(defn left-drawer-open [{:keys [db]} _]
  {:db       (assoc-in db [:display :left-drawer] true)
   :dispatch [:maybe-autosave]})

(defn left-drawer-close [{:keys [db]} _]
  {:db       (assoc-in db [:display :left-drawer] false)
   :dispatch [:maybe-autosave]})

(defn left-drawer-tab [{:keys [db]} [_ tab]]
  (let [db (assoc-in db [:display :left-drawer-tab] tab)]
    {:db       db
     :dispatch [:maybe-autosave]}))

(defn layers-search-omnibar-toggle [db _]
  (update-in db [:display :layers-search-omnibar] not))

(defn layers-search-omnibar-open [db _]
  (assoc-in db [:display :layers-search-omnibar] true))

(defn layers-search-omnibar-close [db _]
  (assoc-in db [:display :layers-search-omnibar] false))

;; Dispatched on every leaflet mousemove, so this runs at pointer-poll rate. The
;; only consumer is `distance-tooltip`, which is hidden unless a transect
;; distance exists; skip the write otherwise. Returning `db` unchanged means
;; re-frame's :db effect leaves app-db untouched (it checks `identical?`), so no
;; subscription is invalidated.
(defn mouse-pos [db [_ mouse-pos]]
  (if (get-in db [:transect :distance])
    (assoc-in db [:display :mouse-pos] mouse-pos)
    db))

(defn toggle-autosave [{:keys [db]} _]
  (let [db        (update db :autosave? not)
        autosave? (:autosave? db)]
    (merge
     {:db db}
     (if autosave?
       {:dispatch [:maybe-autosave]}
       {:local-storage/remove
        {:name :seamap-app-state}}))))

(defn maybe-autosave [{{:keys [autosave?] :as db} :db} _]
  (when autosave?
    {:local-storage/set
     {:name  :seamap-app-state
      :value (encode-state db)}
     :put-hash   ""}))

(defn settings-overlay [db [_ open?]]
  (assoc-in db [:display :settings-overlay] open?))

(defn pinned-legends?
  "Is the pinned legends panel open?
   
   Reset scale of legends to 100%"
  [{:keys [db]} [_ open?]]
  {:db
   (->
    db
    (assoc-in [:display :pinned-legends?] open?)
    (assoc-in [:display :pinned-legends-scale] 1))
   :dispatch [:maybe-autosave]})

(defn pinned-legends-scale
  "What is the scale of the pinned legends?

   Clamps function to arbitrary min/max range."
  [{:keys [db]} [_ scale]]
  {:db (assoc-in db [:display :pinned-legends-scale] (min (max scale 0.3) 1.5))
   :dispatch [:maybe-autosave]})

(defn split-layer-range-value [{:keys [db]} [_ split-layer-range-value split-layer-container-x]]
  {:db       (-> db
                 (assoc-in [:display :split-layer-range-value] split-layer-range-value)
                 (assoc-in [:display :split-layer-container-x] split-layer-container-x))
   :dispatch [:maybe-autosave]})

(defn side-by-side-split-ratio
  "The current value (percentage, represented between 0-100) of the divider for the
   side-by-side maps.
   The value 0 means the divider is on the very left side of the viewport, 100
   means the divider is on the very right, and 50 in the center."
  [{:keys [db]} [_ split-ratio]]
  {:db       (assoc-in db [:display :side-by-side :split-ratio] split-ratio)
   :dispatch [:maybe-autosave]})

(defn- ->dynamic-pill [dynamic-pill]
  (->
   dynamic-pill
   (rename-keys
    {:region_control :region-control})
   (update
    :region-control
    rename-keys
    {:cql_property    :cql-property
     :data_type       :data-type
     :controller_type :controller-type
     :default_value   :default-value})))

(defn update-dynamic-pills [db [_ dynamic-pills]]
  (assoc-in db [:dynamic-pills :dynamic-pills] (mapv ->dynamic-pill dynamic-pills)))

(defn right-sidebar-push [db [_ sidebar]]
  (update-in db [:display :right-sidebars] conj sidebar))

(defn right-sidebar-pop [db _]
  (update-in db [:display :right-sidebars] pop))

(defn right-sidebar-bring-to-front [db [_ sidebar]]
  (update-in db [:display :right-sidebars] (fn [sidebars] (conj (vec (remove #(= % sidebar) sidebars)) sidebar))))

(defn right-sidebar-remove [db [_ sidebar]]
  (update-in db [:display :right-sidebars] (fn [sidebars] (vec (remove #(= % sidebar) sidebars)))))

(defn open-pill [db [_ pill-id]]
  (assoc-in db [:display :open-pill] pill-id))

(defn dynamic-pill-active [{:keys [db]} [_ {:keys [id] :as dynamic-pill} active?]]
  (let [cql-property-values (get-in db [:map :dynamic-pills :async-datas id :region-control :values])]
    {:db
     (if active?
       (assoc-in db [:dynamic-pills :states id :active?] true)
       (update-in db [:dynamic-pills :states] dissoc id)) ; clear state when deactivated
     :dispatch-n
     [(if active?
        [:ui.right-sidebar/bring-to-front
         {:id     (str "dynamic-pill-" id)
          :type   :dynamic-pill
          :params {:dynamic-pill-id id}}]
        [:ui.right-sidebar/remove
         {:id     (str "dynamic-pill-" id)
          :type   :dynamic-pill
          :params {:dynamic-pill-id id}}])
      (when (and active? (not cql-property-values))
        [:dynamic-pill.region-control/get-values dynamic-pill])
      [:maybe-autosave]]}))

(defn dynamic-pill-region-control-get-values [{:keys [db]} [_ {:keys [id] :as dynamic-pill}]]
  {:http-xhrio
   (api/decorate-request
    db :dynamic-pill-region-control-values-url
    {:method          :get
     :uri             (get-in db [:config :urls :dynamic-pill-region-control-values-url])
     :params          {:dynamic-pill-id id}
     :response-format (ajax/json-response-format)
     :on-success      [:dynamic-pill.region-control/get-values-success dynamic-pill]
     :on-failure      [:ajax/default-err-handler]})})

(defn dynamic-pill-region-control-get-values-success [db [_ {:keys [id] :as _dynamic-pill} values]]
  (assoc-in db [:dynamic-pills :async-datas id :region-control :values] values))

(defn dynamic-pill-region-control-value [{:keys [db]} [_ {:keys [id] :as _dynamic-pill} value]]
  {:db (assoc-in db [:dynamic-pills :states id :region-control :value] value)
   :dispatch [:maybe-autosave]})

(defn update-site-configuration [db [_ site-configuration]]
  (assoc db :site-configuration site-configuration))

(defn update-site-configuration-error-handler [db [_ err]]
  (js/console.error "Error fetching site configuration" err)
  db)

(defn display-outage-message-open
  "Updates the app state to open the outage message overlay
   
   Arguments:
   * `db`: Current app state database.
   * `open?`: Boolean value indicating whether the outage message overlay should be
     opened."
  [db [_ open?]]
  (s/assert boolean? open?)
  (assoc-in db [:display :outage-message-open?] open?))
