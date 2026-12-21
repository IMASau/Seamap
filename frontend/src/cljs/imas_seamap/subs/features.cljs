;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.subs.features
  "Feature flag subscriptions for deployment-specific functionality.

   These subscriptions provide a clean way to check which features are enabled
   for the current deployment, eliminating the need to pass flags like `tma?`
   through multiple component layers."
  (:require [re-frame.core :as re-frame]
            [imas-seamap.config.personas :as personas-cfg]))

;;; =============================================================================
;;; DEPLOYMENT & EFFECTIVE CONFIG SUBSCRIPTIONS
;;; =============================================================================

;; Returns the base deployment configuration from app-db.
(re-frame/reg-sub
 :deployment/config
 (fn [db _]
   (get db :deployment-config)))

;; Returns the current OIDC access token (or nil). Registered unconditionally so
;; map layer components can subscribe even when :feature/authentication is off.
(re-frame/reg-sub
 :auth/access-token
 (fn [db _]
   (get-in db [:auth :user :access-token])))

;; Returns the currently active persona map, or nil.
(re-frame/reg-sub
 :personas/active
 (fn [db _]
   (personas-cfg/active-persona db)))

;; Returns the effective configuration (base deployment config + active persona
;; UI preset and JSON overrides, constrained to registered features).
(re-frame/reg-sub
 :effective/config
 :<- [:deployment/config]
 :<- [:personas/active]
 (fn [[config persona] _]
   (personas-cfg/effective-config config persona)))

;; Returns the current deployment ID (e.g., :seamap-australia)
(re-frame/reg-sub
 :deployment/id
 :<- [:deployment/config]
 (fn [config _]
   (:id config)))

;;; =============================================================================
;;; FEATURE FLAG SUBSCRIPTIONS
;;; =============================================================================

;; Check if a specific feature is enabled for the current deployment + active persona.
(re-frame/reg-sub
 :feature/enabled?
 :<- [:effective/config]
 (fn [config [_ feature-key]]
   (contains? (:features config) feature-key)))

;; Returns the set of all enabled features for the current deployment + active persona.
(re-frame/reg-sub
 :feature/all
 :<- [:effective/config]
 (fn [config _]
   (:features config)))

;; Check if a specific feature is disabled (inverse of :feature/enabled?).
(re-frame/reg-sub
 :feature/disabled?
 :<- [:effective/config]
 (fn [config [_ feature-key]]
   (not (contains? (:features config) feature-key))))

;;; =============================================================================
;;; HELPER FUNCTIONS (for use in components)
;;; =============================================================================

(defn feature?
  "Convenience function to check if a feature is enabled.
   Returns a boolean value immediately (derefs the subscription).

  Usage:
    (when (feature? :plot-component)
      [plot-display])

  This is cleaner than:
    (when @(re-frame/subscribe [:feature/enabled? :plot-component])
      [plot-display])"
  [feature-key]
  @(re-frame/subscribe [:feature/enabled? feature-key]))

(defn features
  "Returns the set of all enabled features.
   Convenience function that derefs the subscription."
  []
  @(re-frame/subscribe [:feature/all]))
