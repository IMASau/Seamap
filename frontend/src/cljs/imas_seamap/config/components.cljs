;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.config.components
  "Component registry for the unified layout system.

   Maps component keys to their implementations, allowing the layout
   to dynamically render components based on deployment configuration.

   This registry is populated at runtime to avoid circular dependencies."
  (:require [reagent.core :as reagent]))

;;; =============================================================================
;;; Component Registry (Mutable, populated at runtime)
;;; =============================================================================

;; Maps component keys to their implementations.
;;
;; Components are organized by type:
;; - :drawer/* - Left and right drawer components
;; - :footer/* - Footer/bottom panel components
;; - :control/* - Map control components
;; - :overlay/* - Fullscreen overlays and modals
;; - :pill/* - Floating pill components
;;
;; This is an atom to avoid circular dependency issues. Components register
;; themselves when their namespaces load.
(defonce component-registry
  (reagent/atom {}))

;;; =============================================================================
;;; Registry Management Functions
;;; =============================================================================

(defn register-component!
  "Register a component in the registry.

   Usage:
     (register-component! :footer/plot plot-component)"
  [component-key component]
  (swap! component-registry assoc component-key component))

(defn register-components!
  "Register multiple components at once.

   Usage:
     (register-components!
       {:footer/plot plot-component
        :drawer/catalogue left-drawer-catalogue})"
  [component-map]
  (swap! component-registry merge component-map))

;;; =============================================================================
;;; Registry Access Functions
;;; =============================================================================

(defn get-component
  "Get a component implementation by key.

   Returns the component function, or nil if not found.

   Usage:
     (get-component :drawer/catalogue)
     => <component-function>"
  [component-key]
  (get @component-registry component-key))

(defn- missing-component
  "Rendered in place of an unregistered component so the layout still mounts."
  [& _]
  nil)

(defn resolve-component
  "Get a component by key for rendering. Unlike `get-component`, a missing key is
   logged and a component that renders nothing is returned, so one bad config
   entry does not take the whole layout down."
  [component-key]
  (or (get @component-registry component-key)
      (do (js/console.error "No component registered for" (str component-key)
                            "- registered:" (pr-str (sort (keys @component-registry))))
          missing-component)))

(defn component-exists?
  "Check if a component is registered.

   Usage:
     (component-exists? :drawer/catalogue) => true
     (component-exists? :drawer/nonexistent) => false"
  [component-key]
  (contains? @component-registry component-key))

(defn get-components
  "Get multiple components by keys.

   Returns a map of component-key -> implementation for all valid keys.
   Silently ignores keys that don't exist in the registry.

   Usage:
     (get-components [:drawer/catalogue :drawer/active-layers])
     => {:drawer/catalogue <component-fn>
         :drawer/active-layers <component-fn>}"
  [component-keys]
  (reduce
   (fn [acc k]
     (if-let [component (get-component k)]
       (assoc acc k component)
       acc))
   {}
   component-keys))

(defn list-all-components
  "Returns a set of all registered component keys.

   Useful for debugging and validation."
  []
  (set (keys @component-registry)))

;;; =============================================================================
;;; Component Type Predicates
;;; =============================================================================

(defn drawer-component?
  "Check if a component key represents a drawer component."
  [component-key]
  (and (keyword? component-key)
       (= "drawer" (namespace component-key))))

(defn control-component?
  "Check if a component key represents a control component."
  [component-key]
  (and (keyword? component-key)
       (= "control" (namespace component-key))))

(defn pill-component?
  "Check if a component key represents a floating pill component."
  [component-key]
  (and (keyword? component-key)
       (= "pill" (namespace component-key))))

(defn footer-component?
  "Check if a component key represents a footer component."
  [component-key]
  (and (keyword? component-key)
       (= "footer" (namespace component-key))))

(defn overlay-component?
  "Check if a component key represents an overlay component."
  [component-key]
  (and (keyword? component-key)
       (= "overlay" (namespace component-key))))
