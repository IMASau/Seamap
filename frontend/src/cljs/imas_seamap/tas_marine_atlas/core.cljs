;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.tas-marine-atlas.core
  (:require [imas-seamap.core :refer [root]]
            [reagent.core :as r]
            [re-frame.core :as re-frame]
            [re-frame.db]
            [day8.re-frame.async-flow-fx]
            [day8.re-frame.http-fx]
            ["@blueprintjs/core" :as Blueprint]
            [imas-seamap.blueprint :refer [hotkeys-provider]]
            [imas-seamap.tas-marine-atlas.events :as tmaevents]
            [imas-seamap.fx]
            [imas-seamap.handlers.registry :as registry]
            [imas-seamap.reload :as reload]
            [imas-seamap.protocols]
            [imas-seamap.subs.features]  ;; Phase 2: Feature flag subscriptions
            [imas-seamap.subs.branding]  ;; Phase 2: Branding subscriptions
            [imas-seamap.tas-marine-atlas.views] ; registers the data-in-region drawer
            [imas-seamap.config.deployments :as deployments]
            [imas-seamap.views :refer [layout-app]] ; Phase 4: the shared, config-driven layout
            [imas-seamap.config :as config]
            [imas-seamap.components :as components]))


(def deployment-handlers
  "Handlers this deployment registers over the base and feature handlers.

   Boot flow and persisted state for data-in-region instead of state of knowledge,
   a deployment-specific loading message, and a welcome dialogue that is shown on
   every visit (no cookie). To become boot-flow, persisted-state and branding
   contributions (proposal sections 6 and 7)."
  {:events
   {:boot                                 [tmaevents/boot (re-frame/inject-cofx :save-code) (re-frame/inject-cofx :hash-code) (re-frame/inject-cofx :local-storage/get [:seamap-app-state])]
    :construct-urls                       tmaevents/construct-urls
    :create-save-state                    [tmaevents/create-save-state]
    :initialise-layers                    [tmaevents/initialise-layers]
    :maybe-autosave                       [tmaevents/maybe-autosave]
    :merge-state                          [tmaevents/merge-state]
    :re-boot                              [tmaevents/re-boot]
    :map/initialise-display               [tmaevents/show-initial-layers]
    :ui/show-loading                      tmaevents/loading-screen
    :welcome-layer/close                  tmaevents/welcome-layer-close}})

(def deployment-id :tas-marine-atlas)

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
                  [:f> layout-app]])))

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
