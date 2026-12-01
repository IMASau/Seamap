;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns  imas-seamap.natural-hazards-atlas.core
  (:require ["react-dom/client" :refer [createRoot]]
            [goog.dom :as gdom]
            [reagent.core :as r]
            [re-frame.core :as re-frame]
            [re-frame.db]
            [day8.re-frame.async-flow-fx :as async-flow-fx]
            [day8.re-frame.http-fx]
            ["@blueprintjs/core" :as Blueprint]
            [imas-seamap.blueprint :refer [hotkeys-provider]]
            [imas-seamap.natural-hazards-atlas.events :as nhatevents]
            [imas-seamap.fx]
            [imas-seamap.handlers.registry :as registry]
            [imas-seamap.config.deployments :as deployments]
            [imas-seamap.reload :as reload]
            [imas-seamap.protocols]
            [imas-seamap.natural-hazards-atlas.views :as views]
            [imas-seamap.config :as config]
            [imas-seamap.components :as components]))


(def deployment-handlers
  "Handlers this deployment registers over the base and feature handlers:
   persisted state for the current view (to become contributions, proposal
   section 7), and :boot with NHAT's own db."
  {:events
   {:boot                                 [nhatevents/boot (re-frame/inject-cofx :save-code) (re-frame/inject-cofx :hash-code) (re-frame/inject-cofx :local-storage/get [:seamap-app-state])]
    :create-save-state                    [nhatevents/create-save-state]
    :load-hash-state                      [nhatevents/load-hash-state]
    :maybe-autosave                       [nhatevents/maybe-autosave]
    :merge-state                          [nhatevents/merge-state]
    :re-boot                              [nhatevents/re-boot]}})

(def deployment-id :natural-hazards-atlas)
;; This deployment does not yet boot with its config (see the proposal's Phase 4):
;; the config is read here only for the feature set that selects its handlers.

(defonce root (delay (createRoot (gdom/getElement "app"))))

(defn mount-root []
  (re-frame/clear-subscription-cache!)
  (Blueprint/FocusStyleManager.onlyShowFocusOnTabs)
  (js/document.body.classList.add "natural-hazards-atlas")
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
  (re-frame/dispatch-sync [:boot api-url-base media-url-base wordpress-url-base img-url-base])
  (dev-setup)
  (mount-root))
