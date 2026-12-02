;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.core
  "The single entry point. Every deployment (Seamap Australia, Tasmania's Marine
   Atlas, Seamap Antarctica, Futures of Seafood, the Natural Hazards Atlas and the
   TMAG kiosk) is the one bundle booted with a deployment id; everything that
   differs between them is in imas-seamap.config.deployments."
  (:require ["react-dom/client" :refer [createRoot]]
            [clojure.string :as string]
            [goog.dom :as gdom]
            [reagent.core :as r]
            [re-frame.core :as re-frame]
            [re-frame.db]
            [day8.re-frame.async-flow-fx]
            [day8.re-frame.http-fx]
            ["@blueprintjs/core" :as Blueprint]
            [imas-seamap.blueprint :refer [hotkeys-provider]]
            [imas-seamap.fx]
            [imas-seamap.handlers.registry :as registry]
            [imas-seamap.reload :as reload]
            [imas-seamap.protocols]
            [imas-seamap.subs.features]
            [imas-seamap.subs.branding]
            [imas-seamap.config.deployments :as deployments]
            ;; Deployment-specific views register their components when loaded, and
            ;; a config may only name components that exist before the first render.
            ;; The deployments share one bundle, so every such namespace is loaded here.
            [imas-seamap.tas-marine-atlas.views]      ; :data-in-region/panel
            [imas-seamap.natural-hazards-atlas.views] ; :nhat/*, :map/side-by-side
            [imas-seamap.views :as views]
            [imas-seamap.config :as config]
            [imas-seamap.components :as components]))


(def default-deployment-id
  "Used when the page passes no id (Seamap Australia's pages predate the id)."
  "seamap-australia")

(defonce root (delay (createRoot (gdom/getElement "app"))))

(defn mount-root []
  (re-frame/clear-subscription-cache!)
  (Blueprint/FocusStyleManager.onlyShowFocusOnTabs)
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

(defn- dev-deployment-override
  "In dev builds `?deployment=<id>` in the page URL selects the deployment, which
   is how the deployment switcher (imas-seamap.dev.deployment-switcher) works."
  []
  (when config/debug?
    (let [id (.get (js/URLSearchParams. js/window.location.search) "deployment")]
      (when (seq id) id))))

(defn ^:export show-db []
  @re-frame.db/app-db)

(defn ^:export init
  "Boot and mount a deployment.

   Parameters:
   - api-url-base: Base URL for API endpoints
   - media-url-base: Base URL for media files
   - wordpress-url-base: Base URL for WordPress content
   - img-url-base: Base URL for images
   - deployment-id: Deployment identifier as a string, one of the keys of
                    imas-seamap.config.deployments/deployments (seamap-australia,
                    tas-marine-atlas, seamap-antarctica, futures-of-seafood,
                    natural-hazards-atlas, tmag-kiosk). Defaults to seamap-australia.
                    An unknown id throws before anything is rendered.

   Usage from HTML:
     <script>
       imas_seamap.core.init(
         'http://localhost:8000/api/',
         'http://localhost:8000/media/',
         'http://localhost:8888/',
         '/img/',
         'tas-marine-atlas');
     </script>"
  ([api-url-base media-url-base wordpress-url-base img-url-base]
   (init api-url-base media-url-base wordpress-url-base img-url-base default-deployment-id))
  ([api-url-base media-url-base wordpress-url-base img-url-base deployment-id]
   (let [deployment-id     (keyword (or (dev-deployment-override) deployment-id default-deployment-id))
         deployment-config (deployments/get-deployment deployment-id)] ; throws on an unknown id
     (registry/register-for-deployment! deployment-config)
     ;; SCSS selects on body classes. Call .add per class: DOM methods need their
     ;; `this`, so they can't be passed through `apply`.
     (doseq [c (string/split (:css-class deployment-config) #" ")]
       (.add (.-classList js/document.body) c))
     (re-frame/dispatch-sync [:boot api-url-base media-url-base wordpress-url-base img-url-base deployment-config])
     (dev-setup)
     (mount-root))))
