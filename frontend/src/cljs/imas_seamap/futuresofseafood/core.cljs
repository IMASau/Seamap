;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns  imas-seamap.futuresofseafood.core
  (:require ["react-dom/client" :refer [createRoot]]
            [goog.dom :as gdom]
            [reagent.core :as r]
            [re-frame.core :as re-frame]
            [re-frame.db]
            [day8.re-frame.async-flow-fx :as async-flow-fx]
            [day8.re-frame.http-fx]
            ["@blueprintjs/core" :as Blueprint]
            [imas-seamap.blueprint :refer [hotkeys-provider]]
            [imas-seamap.futuresofseafood.events :as fosevents]
            [imas-seamap.fx]
            [imas-seamap.handlers.registry :as registry]
            [imas-seamap.protocols]
            [imas-seamap.reload :as reload]
            [imas-seamap.subs.features]  ;; Phase 2: Feature flag subscriptions
            [imas-seamap.subs.branding]  ;; Phase 2: Branding subscriptions
            [imas-seamap.config.deployments :as deployments]
            [imas-seamap.views :as views] ; Phase 4: the shared, config-driven layout
            [imas-seamap.config :as config]
            [imas-seamap.components :as components]))


(def deployment-handlers
  "Handlers this deployment registers over the base and feature handlers.

   Boot flow without state of knowledge, region reports or the welcome dialogue.
   To become boot-flow contributions (proposal section 6)."
  {:events
   {:boot                                 [fosevents/boot (re-frame/inject-cofx :save-code) (re-frame/inject-cofx :hash-code) (re-frame/inject-cofx :local-storage/get [:seamap-app-state])]
    :initialise-layers                    [fosevents/initialise-layers]
    :re-boot                              [fosevents/re-boot]}})

(def deployment-id :futures-of-seafood)

(defonce root (delay (createRoot (gdom/getElement "app"))))

(defn mount-root []
  (re-frame/clear-subscription-cache!)
  (Blueprint/FocusStyleManager.onlyShowFocusOnTabs)
  ;; SCSS selects on body classes. Call .add per class: DOM methods need their
  ;; `this`, so they can't be passed through `apply`.
  (doseq [c (.split (:css-class (deployments/get-deployment deployment-id)) " ")]
    (.add (.-classList js/document.body) c))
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

(defn ^:export init [api-url-base media-url-base wordpress-url-base img-url-base]
  (registry/register-for-deployment! (deployments/get-deployment deployment-id) deployment-handlers)
  (re-frame/dispatch-sync [:boot api-url-base media-url-base wordpress-url-base img-url-base (deployments/get-deployment deployment-id)])
  (dev-setup)
  (mount-root))
