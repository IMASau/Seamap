;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.config.personas
  "Pure helpers for persona UI presets, effective deployment configuration,
   lazy boot-feature diffing, and active-layer reconciliation.

   Dependency-free (no DOM, no Leaflet, no re-frame) so every function can be
   unit-tested directly in the node `:test` build."
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [imas-seamap.boot :as boot]
            [imas-seamap.config.deployments :as deployments]))

;;; =============================================================================
;;; Named CLJS UI Presets
;;; =============================================================================

(def ui-presets
  "Named UI presets referenced by `Persona.ui_preset` in Django Admin.
   Each preset may declare `:features-add`, `:features-remove`, and `:layout`."
  {"simplified" {:features-remove #{:feature/transect-control
                                    :feature/data-download
                                    :feature/region-select}
                 :layout          {:left-drawer {:tabs [:catalogue :active-layers]}}}})

;;; =============================================================================
;;; Keyword & Layout Merging Helpers
;;; =============================================================================

(defn parse-feature-kw
  "Convert a keyword or JSON string (e.g. \":feature/transect-control\",
   \"feature/transect-control\", or \"transect-control\") into a recognised
   `:feature/*` keyword, or nil if unrecognised."
  [x]
  (let [kw (cond
             (keyword? x) (if (namespace x) x (keyword "feature" (name x)))
             (string? x)  (let [cleaned (str/replace (str/trim x) #"^:" "")]
                            (when (seq cleaned)
                              (if (str/includes? cleaned "/")
                                (let [[ns-part name-part] (str/split cleaned #"/" 2)]
                                  (keyword ns-part name-part))
                                (keyword "feature" cleaned))))
             :else        nil)]
    (when (contains? deployments/all-features kw)
      kw)))

(defn- parse-feature-set [coll]
  (into #{} (keep parse-feature-kw) coll))

(defn deep-merge-layout
  "Recursively merge layout maps; non-map values (such as vectors of slots or
   keywords) replace the previous value."
  [& maps]
  (apply merge-with
         (fn [a b]
           (if (and (map? a) (map? b))
             (deep-merge-layout a b)
             b))
         (remove nil? maps)))

(defn- normalize-json-layout
  "Convert string values in JSON layout overrides to keywords where appropriate
   (e.g. tab/control/drawer identifiers like \":catalogue\" or \"catalogue\")."
  [v]
  (cond
    (map? v)    (into {} (map (fn [[k val]] [(keyword (str/replace (name k) #"^:" ""))
                                             (normalize-json-layout val)]))
                      v)
    (vector? v) (mapv normalize-json-layout v)
    (seq? v)    (mapv normalize-json-layout v)
    (string? v) (let [cleaned (str/replace (str/trim v) #"^:" "")]
                  (if (str/includes? cleaned "/")
                    (let [[ns-part name-part] (str/split cleaned #"/" 2)]
                      (keyword ns-part name-part))
                    (keyword cleaned)))
    :else       v))

;;; =============================================================================
;;; Effective Configuration
;;; =============================================================================

(defn active-persona
  "Return the currently active persona map from `db`, or nil."
  [db]
  (let [slug (get-in db [:personas :active-slug])]
    (when slug
      (some #(when (= (:slug %) slug) %) (get-in db [:personas :list])))))

(defn- apply-override-layer
  "Apply a single override map (`{:features-add ... :features-remove ... :layout ...}`)
   onto `config`, constraining additions to `allowed-superset`."
  [config override allowed-superset]
  (if-not (map? override)
    config
    (let [add-set    (->> (or (:features-add override) (:features_add override))
                          parse-feature-set
                          (set/intersection allowed-superset))
          remove-set (parse-feature-set (or (:features-remove override) (:features_remove override)))
          layout-ov  (when-let [l (:layout override)]
                       (if (some string? (tree-seq coll? seq l))
                         (normalize-json-layout l)
                         l))]
      (cond-> config
        (or (seq add-set) (seq remove-set))
        (update :features #(-> (set %) (set/union add-set) (set/difference remove-set)))

        layout-ov
        (update :layout #(deep-merge-layout % layout-ov))))))

(defn effective-config
  "Compute the effective deployment config by layering the active persona's
   named CLJS `ui_preset` and JSON `ui_overrides` onto `deployment-config`.
   Any `:features-add` additions are constrained to `deployments/registered-features`."
  ([db] (effective-config (:deployment-config db) (active-persona db)))
  ([deployment-config persona]
   (if (or (nil? deployment-config) (nil? persona))
     deployment-config
     (let [superset (deployments/registered-features deployment-config)
           preset   (when-let [k (:ui_preset persona)]
                      (get ui-presets k))
           json-ov  (:ui_overrides persona)]
       (-> deployment-config
           (apply-override-layer preset superset)
           (apply-override-layer json-ov superset))))))

(defn effective-features
  "The active feature set for `db`, reflecting persona UI overrides."
  [db]
  (:features (effective-config db)))

;;; =============================================================================
;;; Lazy Boot-Feature Diffing
;;; =============================================================================

(defn pending-boot-features
  "Return the ordered vector of features in `boot/contribution-order` that are
   present in `enabled-features` but have not yet been loaded in `loaded-features`."
  [enabled-features loaded-features]
  (let [enabled (set enabled-features)
        loaded  (set loaded-features)]
    (vec (filter #(and (enabled %) (not (loaded %)))
                 boot/contribution-order))))

(defn lazy-boot-contributions
  "Aggregate `{:requests [...] :dispatch-on-start [...] :features [...]}` for any
   newly enabled features whose boot data has not yet been fetched."
  [enabled-features loaded-features]
  (let [pending (pending-boot-features enabled-features loaded-features)]
    (reduce (fn [acc f]
              (let [{:keys [requests dispatch-on-start]} (get boot/feature-contributions f)]
                (-> acc
                    (update :requests into (map #(merge {:on-failure boot/default-on-failure} %) requests))
                    (update :dispatch-on-start into dispatch-on-start))))
            {:features          pending
             :requests          []
             :dispatch-on-start []}
            pending)))

;;; =============================================================================
;;; Pure Active-Layer Reconciliation
;;; =============================================================================

(defn reconcile-active-layers
  "Given current `active-layers` (maps with `:id`) and the newly fetched
   `catalogue-layers` (maps with `:id`), keep only layers present in the new
   catalogue (preserving order and refreshing layer metadata from the catalogue).
   Returns `{:kept [...] :removed [...]}`."
  [active-layers catalogue-layers]
  (let [by-id (into {} (map (juxt :id identity)) catalogue-layers)]
    (reduce (fn [acc layer]
              (if-let [fresh (get by-id (:id layer))]
                (update acc :kept conj fresh)
                (update acc :removed conj layer)))
            {:kept [] :removed []}
            active-layers)))

;;; =============================================================================
;;; Initial Persona Precedence & Catalogue Refresh Specs
;;; =============================================================================

(defn resolve-initial-persona
  "Pick the initial persona slug from `personas-list` using strict 4-level precedence:
   1. `url-slug` (from URL #hash or ?save= SaveState)
   2. `autosave-slug` (from autosaved seamap-app-state in localStorage)
   3. `stored-slug` (standalone localStorage persona key, only when `fresh-boot?` is true)
   4. Explicit default public persona (`:is_default true` in `personas-list`), or `nil`
      (the implicit default: no persona curation applied)

   Returns `{:slug <string-or-nil> :missing-url-slug? <boolean>}`."
  [{:keys [personas-list url-slug autosave-slug stored-slug fresh-boot?]}]
  (let [available         (set (map :slug personas-list))
        default-slug      (some #(when (:is_default %) (:slug %)) personas-list)
        missing-url-slug? (boolean (and (seq url-slug) (not (contains? available url-slug))))
        chosen            (cond
                            (and (seq url-slug) (contains? available url-slug))
                            url-slug

                            (and (seq autosave-slug) (contains? available autosave-slug))
                            autosave-slug

                            (and fresh-boot? (seq stored-slug) (contains? available stored-slug))
                            stored-slug

                            :else
                            default-slug)]
    {:slug              chosen
     :missing-url-slug? missing-url-slug?}))

(defn find-grouped-base-layer
  "Find the grouped base layer in `grouped-base-layers` matching `base-layer-id`,
   checking both the group's primary `:id` and any secondary `:layers` in the group."
  [grouped-base-layers base-layer-id]
  (when base-layer-id
    (some (fn [group]
            (when (or (= (:id group) base-layer-id)
                      (some #(= (:id %) base-layer-id) (:layers group)))
              group))
          grouped-base-layers)))

(defn catalogue-refresh-requests
  "Request specs to re-fetch persona-scoped catalogue endpoints when switching
   personas or after sign-in/sign-out."
  [enabled-features]
  (let [enabled (set enabled-features)]
    (cond-> [{:url :layer-url         :on-success [:personas/layers-refreshed]}
             {:url :category-url      :on-success [:map/update-categories]}
             {:url :keyed-layers-url  :on-success [:map/update-keyed-layers]}
             {:url :rich-layers-url   :on-success [:map/update-rich-layers]}
             {:url :dynamic-pills-url :on-success [:update-dynamic-pills]}]
      (enabled :feature/state-of-knowledge)
      (conj {:url :region-reports-url :on-success [:map/update-region-reports]}))))
