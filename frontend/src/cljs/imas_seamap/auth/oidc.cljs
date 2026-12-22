;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.auth.oidc
  "Provider-agnostic OIDC (Authorization Code + PKCE) client wrapper around
   oidc-client-ts (works with Keycloak, Microsoft Entra ID, Auth0, etc.).

   Initialized dynamically at runtime from GET /api/auth/config/ so a single
   frontend bundle works across dev, staging, and production. Uses refresh-token
   renewal rather than hidden-iframe renewal, supports custom API scopes and
   audience parameters, and stashes encoded app state in sessionStorage across
   full-page login and logout redirects."
  (:require ["oidc-client-ts" :refer [UserManager WebStorageStateStore]]
            [re-frame.core :as re-frame]))

(def ^:private stashed-state-key "seamap-auth-stashed-state")

(defonce ^:private user-manager* (atom nil))

;;; -----------------------------------------------------------------------------
;;; Redirect state stash (sessionStorage)
;;; -----------------------------------------------------------------------------

(defn stash-state!
  "Store an encoded app-state string in sessionStorage before an OIDC redirect."
  [encoded-state]
  (when (and (exists? js/window) (.-sessionStorage js/window) (seq encoded-state))
    (try
      (.setItem (.-sessionStorage js/window) stashed-state-key encoded-state)
      (catch js/Object _ nil))))

(defn pop-stashed-state!
  "Read and remove any stashed pre-redirect app-state string from sessionStorage."
  []
  (when (and (exists? js/window) (.-sessionStorage js/window))
    (try
      (let [storage (.-sessionStorage js/window)
            val     (.getItem storage stashed-state-key)]
        (when val
          (.removeItem storage stashed-state-key))
        val)
      (catch js/Object _ nil))))

;;; -----------------------------------------------------------------------------
;;; Helpers
;;; -----------------------------------------------------------------------------

(defn- current-redirect-uri []
  (str (.. js/window -location -origin)
       (.. js/window -location -pathname)))

(defn- oidc-callback? []
  (when (exists? js/window)
    (let [params (js/URLSearchParams. (.. js/window -location -search))]
      (and (.has params "code") (.has params "state")))))

(defn- strip-oidc-query-params! []
  (when (and (exists? js/window) (.-history js/window))
    (let [loc    (.-location js/window)
          params (js/URLSearchParams. (.-search loc))]
      (doseq [k ["code" "state" "session_state" "iss"]]
        (.delete params k))
      (let [qs  (.toString params)
            url (str (.-pathname loc)
                     (when (seq qs) (str "?" qs))
                     (.-hash loc))]
        (.replaceState (.-history js/window) nil "" url)))))

(defn js-user->clj
  "Convert an oidc-client-ts User instance into a plain CLJS map."
  [^js user]
  (when user
    (let [^js profile (.-profile user)]
      {:access-token  (.-access_token user)
       :expires-at    (.-expires_at user)
       :expired?      (boolean (.-expired user))
       :sub           (when profile (.-sub profile))
       :username      (when profile (or (.-preferred_username profile) (.-email profile) (.-sub profile)))
       :name          (when profile (.-name profile))
       :email         (when profile (.-email profile))})))

(defn- create-user-manager [{:keys [authority client_id scope audience]}]
  (let [redirect-uri (current-redirect-uri)
        opts         (cond-> {:authority                authority
                              :client_id                client_id
                              :redirect_uri             redirect-uri
                              :post_logout_redirect_uri redirect-uri
                              :response_type            "code"
                              :scope                    (if (seq scope) scope "openid profile email")
                              :automaticSilentRenew     true
                              :userStore                (WebStorageStateStore. #js {:store (.-sessionStorage js/window)})}
                       (seq audience)
                       (assoc :extraQueryParams {:audience audience}))
        mgr          (UserManager. (clj->js opts))
        events       (.-events mgr)]
    (.addUserLoaded events
                    (fn [user]
                      (re-frame/dispatch [:auth/user-loaded (js-user->clj user)])))
    (.addUserUnloaded events
                      (fn []
                        (re-frame/dispatch [:auth/user-unloaded])))
    (.addAccessTokenExpired events
                            (fn []
                              (re-frame/dispatch [:auth/session-expired])))
    (.addSilentRenewError events
                          (fn [err]
                            (re-frame/dispatch [:auth/silent-renew-error (when err (.-message err))])))
    mgr))

;;; -----------------------------------------------------------------------------
;;; Lifecycle operations
;;; -----------------------------------------------------------------------------

(defn init!
  "Initialize UserManager from `/api/auth/config/` payload and complete any
   pending OIDC redirect callback. Calls `on-ready` with `{:user ... :stashed-state ...}`."
  [{:keys [enabled authority client_id] :as auth-config} on-ready]
  (let [stashed (pop-stashed-state!)]
    (if-not (and enabled (seq authority) (seq client_id))
      (do
        (reset! user-manager* nil)
        (on-ready {:user nil :stashed-state stashed}))
      (let [mgr (create-user-manager auth-config)]
        (reset! user-manager* mgr)
        (if (oidc-callback?)
          (-> (.signinRedirectCallback mgr)
              (.then (fn [user]
                       (strip-oidc-query-params!)
                       (on-ready {:user (js-user->clj user) :stashed-state stashed})))
              (.catch (fn [err]
                        (strip-oidc-query-params!)
                        (on-ready {:user          nil
                                   :stashed-state stashed
                                   :error         (when err (.-message err))}))))
          (-> (.getUser mgr)
              (.then (fn [^js user]
                       (let [valid-user (when (and user (not (.-expired user)))
                                          (js-user->clj user))]
                         (on-ready {:user valid-user :stashed-state stashed}))))
              (.catch (fn [err]
                        (on-ready {:user          nil
                                   :stashed-state stashed
                                   :error         (when err (.-message err))})))))))))

(defn sign-in!
  "Stash optional encoded app state and redirect to the OIDC provider for PKCE login."
  [{:keys [encoded-state]}]
  (when-let [^js mgr @user-manager*]
    (when encoded-state
      (stash-state! encoded-state))
    (.signinRedirect mgr)))

(defn sign-out!
  "Stash optional encoded app state and redirect to the OIDC provider for logout."
  [{:keys [encoded-state]}]
  (when encoded-state
    (stash-state! encoded-state))
  (if-let [^js mgr @user-manager*]
    (.signoutRedirect mgr)
    (re-frame/dispatch [:auth/user-unloaded])))

(defn silent-renew!
  "Attempt a single refresh-token renewal; dispatches `on-success` or `on-failure`."
  [{:keys [on-success on-failure]}]
  (if-let [^js mgr @user-manager*]
    (-> (.signinSilent mgr)
        (.then (fn [user]
                 (when on-success
                   (re-frame/dispatch (conj on-success (js-user->clj user))))))
        (.catch (fn [err]
                  (when on-failure
                    (re-frame/dispatch (conj on-failure (when err (.-message err))))))))
    (when on-failure
      (re-frame/dispatch (conj on-failure "OIDC client not initialized")))))

;;; -----------------------------------------------------------------------------
;;; Re-frame effects
;;; -----------------------------------------------------------------------------

(re-frame/reg-fx
 :auth/init
 (fn [{:keys [config on-ready]}]
   (init! config (fn [result]
                   (when on-ready
                     (re-frame/dispatch (conj on-ready result)))))))

(re-frame/reg-fx
 :auth/sign-in
 (fn [opts]
   (sign-in! opts)))

(re-frame/reg-fx
 :auth/sign-out
 (fn [opts]
   (sign-out! opts)))

(re-frame/reg-fx
 :auth/silent-renew
 (fn [opts]
   (silent-renew! opts)))
