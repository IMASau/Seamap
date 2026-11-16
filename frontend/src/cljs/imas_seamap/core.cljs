;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.core
  (:require ["react-dom/client" :refer [createRoot]]
            [goog.dom :as gdom]
            [reagent.core :as r]
            [re-frame.core :as re-frame]
            [re-frame.db]
            [day8.re-frame.async-flow-fx :as async-flow-fx]
            [day8.re-frame.http-fx]
            ["@blueprintjs/core" :as Blueprint]
            [imas-seamap.blueprint :refer [hotkeys-provider]]
            [imas-seamap.fx]
            [imas-seamap.handlers.registry :as registry]
            [imas-seamap.reload :as reload]
            [imas-seamap.protocols]
            [imas-seamap.subs.features]  ;; Phase 2: Feature flag subscriptions
            [imas-seamap.subs.branding]  ;; Phase 2: Branding subscriptions
            [imas-seamap.config.deployments]  ;; Phase 4: Deployment configurations
            [imas-seamap.views :as views]
            [imas-seamap.config :as config]
            [imas-seamap.components :as components]))


(def deployment-handlers
  "Seamap Australia is the base: it has no deployment-specific handlers."
  nil)

(defonce root (delay (createRoot (gdom/getElement "app"))))

(defn mount-root []
  (re-frame/clear-subscription-cache!)
  (Blueprint/FocusStyleManager.onlyShowFocusOnTabs)
  (js/document.body.classList.add "seamap")
  (.render
   @root
   (r/as-element [hotkeys-provider
                  {:renderDialog
                   (fn [state context-actions]
                     (r/as-element
                      [components/hotkeys-render-dialog
                       {:state           (js->clj state :keywordize-keys true)
                        :context-actions (js->clj context-actions :keywordize-keys true)}]))}
                  [:f> views/layout-app]])))

(defn dev-setup []
  (when config/debug?
    (reset! reload/remount-fn mount-root)
    (enable-console-print!)
    (println "dev mode")))

(defn ^:export show-db []
  @re-frame.db/app-db)

(defn ^:export init
  "Initialize the application.

   Parameters:
   - api-url-base: Base URL for API endpoints
   - media-url-base: Base URL for media files
   - wordpress-url-base: Base URL for WordPress content
   - img-url-base: Base URL for images
   - deployment-id: (optional) Deployment identifier as string (e.g., 'seamap-australia')
                    Defaults to 'seamap-australia' if not provided

   Usage from HTML:
     <script>
       imas_seamap.core.init(
         'http://localhost:8000/api/',
         'http://localhost:8000/media/',
         'http://localhost:8888/',
         '/img/',
         'seamap-australia'  // or 'tas-marine-atlas', 'seamap-antarctica', 'futures-of-seafood'
       );
     </script>"
  ([api-url-base media-url-base wordpress-url-base img-url-base]
   (init api-url-base media-url-base wordpress-url-base img-url-base "seamap-australia"))
  ([api-url-base media-url-base wordpress-url-base img-url-base deployment-id]
   (let [;; Convert deployment-id string to keyword
         deployment-kw (keyword deployment-id)
         ;; Load the deployment configuration
         deployment-config (imas-seamap.config.deployments/get-deployment deployment-kw)]
     (js/console.log ::deployment-config deployment-config)
     (registry/register-for-deployment! deployment-config deployment-handlers)
     ;; Pass deployment config to boot event
     (re-frame/dispatch-sync [:boot api-url-base media-url-base wordpress-url-base img-url-base deployment-config])
     (dev-setup)
     (mount-root))))
