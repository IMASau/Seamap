(ns imas-seamap.map.rich-layers
  "Rich layers: a catalogue layer wrapped with alternate views, a timeline,
   side-by-side comparison views and CQL filter controls, each of which
   references other catalogue layers (see docs/rich-layers-overview.md and
   docs/rich-layers-configuration.md).

   Pure functions over a `ctx` map (see db->ctx) rather than the app-db or the
   browser, so the rules (in particular branch resolution, resolve-branch) can
   be unit-tested in node: test/cljs/imas_seamap/rich_layers_test.cljs.
   Subscriptions build the ctx from narrow signals (::enhanced-rich-layers in
   imas-seamap.map.subs); event handlers build it with db->ctx."
  (:require [clojure.set :as set]
            [imas-seamap.utils :refer [first-where control->cql-filter]]))

;;; --- Rich-layer context map ---
;;; All rich-layer utility functions take a `ctx` map instead of the full db.
;;; This makes data dependencies explicit and enables memoisation in the signal graph.
;;;
;;; ctx keys:
;;;   :layers-by-id       {id layer-map ...}        — from [:map :layers]
;;;   :rich-layers        [rich-layer ...]           — from [:map :rich-layers :rich-layers]
;;;   :rich-layers-by-id  {id rich-layer ...}        — derived from above
;;;   :rl-states          {rl-id state-map ...}      — from [:map :rich-layers :states]
;;;   :rl-async-datas     {rl-id async-data ...}     — from [:map :rich-layers :async-datas]
;;;   :rl-lookup          {layer-id rl-id ...}       — from [:map :rich-layers :layer-lookup]
;;;   :dynamic-pills      [dp ...]                   — from [:dynamic-pills :dynamic-pills]
;;;   :dp-states          {dp-id state ...}          — from [:dynamic-pills :states]
;;;   :dp-async-datas     {dp-id async-data ...}     — from [:dynamic-pills :async-datas]
;;;   :active-layers      [layer ...]                — from [:map :active-layers]
;;;   :open-pill          string-or-nil              — from [:display :open-pill]
;;;   :split-layer-container-x  number               — from [:display :split-layer-container-x]
;;;   :rich-layers-by-layer-id  {layer-id enhanced-rl} — optional; subscriptions supply it from
;;;                                                      ::enhanced-rich-layers so helpers needn't enhance

(defn db->ctx
  "Builds a rich-layer context map from the full app-state db.
   Use this as a bridge in event handlers during migration."
  [db]
  (let [layers (get-in db [:map :layers])
        rich-layers (get-in db [:map :rich-layers :rich-layers])]
    {:layers-by-id      (into {} (map (juxt :id identity)) layers)
     :rich-layers       rich-layers
     :rich-layers-by-id (into {} (map (juxt :id identity)) rich-layers)
     :rl-states         (get-in db [:map :rich-layers :states])
     :rl-async-datas    (get-in db [:map :rich-layers :async-datas])
     :rl-lookup         (get-in db [:map :rich-layers :layer-lookup])
     :dynamic-pills     (get-in db [:dynamic-pills :dynamic-pills])
     :dp-states         (get-in db [:dynamic-pills :states])
     :dp-async-datas    (get-in db [:dynamic-pills :async-datas])
     :active-layers     (get-in db [:map :active-layers])
     :open-pill         (get-in db [:display :open-pill])
     :split-layer-container-x (get-in db [:display :split-layer-container-x])}))

(defn- assert-ctx!
  "Guard against passing the app db where a rich-layer ctx is expected (see
   db->ctx). Passing the db otherwise fails silently: destructuring the ctx keys
   yields nils, and every layer quietly resolves as \"not a rich layer\". This
   mistake has caused several real bugs when pre-refactor branches were merged.
   Dev builds only; compiled out of production."
  [ctx]
  (when ^boolean goog.DEBUG
    (assert (not (contains? ctx :map))
            "Expected a rich-layer ctx but got what looks like the app db; convert with db->ctx first")))

(defn- resolve-layer
  "Resolve a layer id to a full layer map via the context."
  [{:keys [layers-by-id] :as ctx} layer-id]
  (assert-ctx! ctx)
  (get layers-by-id layer-id))

(defn ->alternate-view [{layer-id :layer :as alternate-view} ctx]
  (assert-ctx! ctx)
  (assoc alternate-view :layer (resolve-layer ctx layer-id)))

(defn ->timeline [{layer-id :layer :as timeline} ctx]
  (assert-ctx! ctx)
  (assoc timeline :layer (resolve-layer ctx layer-id)))

(defn ->side-by-side-view [{layer-id :layer :as side-by-side-view} ctx]
  (assert-ctx! ctx)
  (assoc side-by-side-view :layer (resolve-layer ctx layer-id)))

(defn control->value [{:keys [cql-property controller-type default-value] :as _control} {:keys [id] :as _rich-layer} {:keys [rl-states rl-async-datas] :as ctx}]
  (assert-ctx! ctx)
  (let [value  (get-in rl-states [id :controls cql-property :value])
        values (get-in rl-async-datas [id :controls cql-property :values])]
    (or
     value
     default-value
     (when (and (= controller-type "slider") (seq values)) (apply max values)))))

(defn control-is-default-value? [{:keys [cql-property controller-type default-value] :as control} {:keys [id] :as rich-layer} {:keys [rl-async-datas] :as ctx}]
  (assert-ctx! ctx)
  (let [value  (control->value control rich-layer ctx)
        values (get-in rl-async-datas [id :controls cql-property :values])]
    (boolean
     (or (= value default-value)
         (and (not default-value)
              (= controller-type "slider")
              (seq values)
              (= value (apply max values)))))))

(defn remove-incompatible-combinations
  "Removes filter combinations that are incompatible with the current
   filter values."
  [filter-combinations {:keys [cql-property controller-type value]}]
  (if value
    (case controller-type
      "multi-dropdown"
      (filterv
       (fn [filter-combination]
         (or
          (not (seq value)) ; if no value, then all combinations are valid
          (some #(= % (get filter-combination cql-property)) (map #(when (not= % "None") %) value)))) ; if value, then only combinations with that value are valid ("None" is substituted back to nil)
       filter-combinations)

      (filterv #(= (get % cql-property) value) filter-combinations))
    filter-combinations))

(defn- ->control [{:keys [cql-property] :as control} {:keys [id controls] :as rich-layer} {:keys [rl-async-datas] :as ctx}]
  (assert-ctx! ctx)
  (let [values (get-in rl-async-datas [id :controls cql-property :values])
        value  (control->value control rich-layer ctx)
        other-controls
        (->>
         controls
         (remove #(= cql-property (:cql-property %)))
         (map #(assoc % :value (control->value % rich-layer ctx))))
        filter-combinations (get-in rl-async-datas [id :filter-combinations])
        valid-filter-combinations (reduce #(remove-incompatible-combinations %1 %2) filter-combinations other-controls)
        valid-values (set (map #(get % cql-property) valid-filter-combinations))]
    (assoc control
           :values
           (mapv
            (fn [value]
              {:value  (or value "None") ; nil is substituted with "None" for the dropdown
               :valid? (boolean (some #(= % value) valid-values))})
            values)
           :value  value
           :is-default-value? (control-is-default-value? control rich-layer ctx)
           :cql-filter (control->cql-filter control value))))

(defn resolve-branch
  "Which rich-layer record supplies each feature, given the selected alternate
   view.

   A rich layer's alternate view may itself be the main layer of another
   rich-layer record; while that alternate view is selected, that record is the
   active *branch*. Features resolve per branch: the branch's own configuration
   is used where it has one, otherwise the parent's. The timeline is the
   exception and is never inherited: an alternate view without its own timeline
   hides the slider. (Alternate views always belong to the parent; nested
   alternates aren't supported.)

   Returns {:timeline rl-id-or-nil, :controls rl-id, :side-by-side rl-id}: the
   id of the record to read each feature's configuration, user state and async
   data from (nil hides the feature)."
  [{:keys [id] :as _rich-layer} alternate-views-selected-id {:keys [rl-lookup rich-layers-by-id] :as ctx}]
  (assert-ctx! ctx)
  (let [branch (when alternate-views-selected-id
                 (let [{branch-id :id :as branch} (get rich-layers-by-id (get rl-lookup alternate-views-selected-id))]
                   ;; Only a record whose *main* layer is the alternate view counts:
                   ;; the lookup also maps a plain child layer to whichever rich
                   ;; layer referenced it first, which may be another parent.
                   (when (and branch (not= branch-id id) (= (:layer-id branch) alternate-views-selected-id))
                     branch)))
        own?   (fn [feature] (boolean (seq (get branch feature))))
        source (fn [feature] (if (own? feature) (:id branch) id))]
    {:timeline     (cond
                     (nil? alternate-views-selected-id) id
                     (own? :timeline)                   (:id branch))
     :controls     (source :controls)
     :side-by-side (source :side-by-side-views)}))

(defn enhance-rich-layer
  "Takes a rich-layer and enhances the info with other layer data: resolves the
   layer ids in its configuration to layer maps, applies the user's selections,
   and derives the displayed layer and CQL filter.

   Features are resolved per branch (see resolve-branch): when the selected
   alternate view has its own rich-layer record, its timeline replaces the
   parent's (or the slider is hidden if it has none), and its CQL controls and
   side-by-side views are used in preference to the parent's. State and async
   data for a feature are read from the record supplying it, and `:sources`
   records which that was, so event handlers write back to the same place.

   Accepts a raw record or an already-enhanced rich layer (views hand the latter
   to events); enhancement always restarts from the raw record."
  [rich-layer {:keys [rl-states rl-async-datas rich-layers-by-id] :as ctx}]
  (assert-ctx! ctx)
  (when-let [{:keys [id layer-id alternate-views] :as rich-layer} (get rich-layers-by-id (:id rich-layer) rich-layer)]
    (let [{:keys [tab]
           alternate-views-selected-id :alternate-views-selected
           timeline-selected-id        :timeline-selected
           :as state}               (get rl-states id)
          layer                     (resolve-layer ctx layer-id)

          alternate-views             (mapv #(->alternate-view % ctx) alternate-views)
          alternate-views-selected    (when alternate-views-selected-id
                                        (first-where #(= (get-in % [:layer :id]) alternate-views-selected-id) alternate-views))
          alternate-views-selected-id (get-in alternate-views-selected [:layer :id]) ; nil if the selection is stale

          sources     (resolve-branch rich-layer alternate-views-selected-id ctx)
          timeline-rl (get rich-layers-by-id (:timeline sources))
          controls-rl (get rich-layers-by-id (:controls sources))
          sxs-rl      (get rich-layers-by-id (:side-by-side sources))

          timeline          (mapv #(->timeline % ctx) (:timeline timeline-rl))
          timeline-selected (when timeline-selected-id
                              (first-where #(= (get-in % [:layer :id]) timeline-selected-id) timeline))
          displayed-layer   (:layer (or timeline-selected alternate-views-selected))

          controls   (mapv #(->control % controls-rl ctx) (:controls controls-rl))
          cql-filter (->> controls (keep :cql-filter) (interpose " AND ") (apply str))

          side-by-side-views             (mapv #(->side-by-side-view % ctx) (:side-by-side-views sxs-rl))
          side-by-side-views-selected-id (get-in rl-states [(:id sxs-rl) :side-by-side-views-selected-id])
          ;; The left layer of a side-by-side view isn't "selected" as such (it is
          ;; whatever is displayed), but if it is in the side-by-side list we can
          ;; use its shorter display name on the divider labels (ISA-696).
          side-by-side-views-left-selected  (first-where #(= (get-in % [:layer :id]) (or (:id displayed-layer) layer-id)) side-by-side-views)
          side-by-side-views-right-selected (when side-by-side-views-selected-id
                                              (first-where #(= (get-in % [:layer :id]) side-by-side-views-selected-id) side-by-side-views))]
      (-> rich-layer
          (merge state)
          (merge (get rl-async-datas (:id controls-rl)))
          (assoc
           :layer                               layer
           :tab                                 (or tab "legend")
           :sources                             sources
           :alternate-views                     alternate-views
           :alternate-views-selected            alternate-views-selected
           :timeline                            timeline
           :timeline-selected                   timeline-selected
           :slider-label                        (:slider-label timeline-rl)
           :displayed-layer                     displayed-layer
           :controls                            controls
           :cql-filter                          cql-filter
           :side-by-side-views                  side-by-side-views
           :side-by-side-views-selected-id      side-by-side-views-selected-id
           :side-by-side-views-selected         side-by-side-views-right-selected
           :side-by-side-views-left-label-text  (or (:display_name side-by-side-views-left-selected) (:name layer))
           :side-by-side-views-right-label-text (:display_name side-by-side-views-right-selected))))))

(defn rich-layer->controls-value-map
  "Map of the rich layer's effective controls' CQL properties to their values,
   e.g. {\"cql-property1\" 100 \"cql-property2\" 200}; nil if there are none.
   Accepts a raw or enhanced rich layer."
  [rich-layer ctx]
  (assert-ctx! ctx)
  (not-empty (into {} (map (juxt :cql-property :value)) (:controls (enhance-rich-layer rich-layer ctx)))))


(defn layer->rich-layer [{:keys [id] :as _layer} {:keys [rich-layers-by-id rl-lookup] :as ctx}]
  (assert-ctx! ctx)
  (let [rich-layer-id (get rl-lookup id)]
    (get rich-layers-by-id rich-layer-id)))

(defn layer->rich-layer?
  "True if a layer is a rich layer, otherwise false."
  [{:keys [id] :as _layer} {:keys [rl-lookup] :as ctx}]
  (assert-ctx! ctx)
  (boolean (get rl-lookup id)))

; FIXME: This function should be removed at some point. It's very data-munging.
(defn layer->enhanced-rich-layer
  "The enhanced rich layer for a layer (nil for a plain layer). Uses the
   pre-enhanced :rich-layers-by-layer-id when the ctx carries one (subscriptions
   build their ctx from ::enhanced-rich-layers), otherwise enhances on demand
   (event handlers, via db->ctx)."
  [layer {:keys [rich-layers-by-layer-id] :as ctx}]
  (assert-ctx! ctx)
  (if rich-layers-by-layer-id
    (get rich-layers-by-layer-id (:id layer))
    (enhance-rich-layer (layer->rich-layer layer ctx) ctx)))

(defn rich-layer->displayed-layer
  "If a layer is a rich-layer, then return the currently displayed layer (including
   default if no alternate view or timeline selected). If layer is not a
   rich-layer, then the layer is just returned."
  [layer ctx]
  (or (:displayed-layer (layer->enhanced-rich-layer layer ctx)) layer))

; FIXME: Ditto
(defn rich-layer->side-by-side-views-selected-layer
  "If a layer is a rich-layer, then return the currently displayed side-by-side
   view selected layer.
   Nil if no side-by-side view is selected, or if the layer is not a rich-layer."
  [layer ctx]
  (get-in (layer->enhanced-rich-layer layer ctx) [:side-by-side-views-selected :layer]))

(defn rich-layer->side-by-side-views-selected
  "If a layer is a rich-layer with a currently visible split layer, then return
   that split layer."
  [layer ctx]
  (:layer (:side-by-side-views-selected (layer->enhanced-rich-layer layer ctx))))

(defn rich-layer-children->parents
  [layers rich-layer-children]
  (reduce
   (fn [acc val]
     (let [parents (get rich-layer-children val)] ; get the rich-layer parents for this layer
       (->
        acc
        (conj val)             ; add the layer into the set
        (set/union parents)))) ; add the layer's rich-layer parents into the set (if any exist)
   #{} layers))

(defn rich-layer->layer-under-point
  "Takes a rich layer and coordinates and returns the actual displayed layer under
   that point. This pulls complicated \"what layer is the user actually clicking\"
   logic for rich layers out from the \"feature-info-dispatcher\" event, leaving
   that a bit neater."
  [rich-layer {:keys [x] :as _point} {:keys [split-layer-container-x] :as ctx}]
  (assert-ctx! ctx)
  (let [enhanced-rich-layer (enhance-rich-layer rich-layer ctx)
        side-by-side-views-selected-layer (get-in enhanced-rich-layer [:side-by-side-views-selected :layer])]
    (if (and side-by-side-views-selected-layer (> x split-layer-container-x)) ; if we have a split view and we click on the right side of the split view...
      side-by-side-views-selected-layer                                       ; ...return the split view layer...
      (or                                                                     ; ...else...
       (:displayed-layer enhanced-rich-layer)                                 ; ...return the "displayed layer" if we have it...
       (:layer enhanced-rich-layer)))))                                       ; ...else return the default layer

(defn rich-layer-fn
  "A fn from a layer to its enhanced rich layer (nil for a plain layer), for
   event handlers; subscriptions use ::enhanced-rich-layers instead."
  [db]
  (let [ctx (db->ctx db)]
    #(enhance-rich-layer (layer->rich-layer % ctx) ctx)))

(defn layer-displayed-layers-lookup
  "{catalogue-layer-id displayed-layer}: what should actually be displayed on the
   map for each catalogue layer (the event-handler counterpart of
   imas-seamap.map.subs/layer-displayed-layers-lookup)."
  [layers rich-layer-fn]
  (reduce
   (fn [m {:keys [id] :as layer}]
     (assoc m id (or (:displayed-layer (rich-layer-fn layer)) layer)))
   {} layers))

;;; --- Ingestion ---
;;; The API's rich-layer records, as fetched, to the app-db representation.

(defn ->rich-layer-control
  [{:keys [controller_type default_value] :as rich-layer-control}]
  (let [default_value
        (if (= controller_type "multi-dropdown")
          (if default_value
            (try ; we *try* to parse the default_value as JSON, but if it fails, we just use default_value as is in an array ; TODO: Disgusting hack. I'd like to replace the field with a proper JSONField in the DB, but that would entail a data migration
              (js->clj (js/JSON.parse default_value))
              (catch js/Error _ [default_value]))
            [])
          default_value)]
    (->
     rich-layer-control
     (set/rename-keys
      {:cql_property    :cql-property
       :data_type       :data-type
       :controller_type :controller-type
       :default_value   :default-value
       :show_invalid    :show-invalid?})
     (assoc :default-value default_value))))

(defn- ->rich-layer
  [rich-layer]
  (->
   rich-layer
   (set/rename-keys
    {:alternate_views      :alternate-views
     :tab_label            :tab-label
     :slider_label         :slider-label
     :alternate_view_label :alternate-view-label
     :layer                :layer-id
     :side_by_side_views   :side-by-side-views})
   (update :controls #(mapv ->rich-layer-control %))))

(defn- rich-layer->children
  "Returns a set of IDs for all the layers the rich layer uses."
  [{:keys [alternate-views timeline side-by-side-views]}]
  (set/union
   (set (map :layer alternate-views))
   (set (map :layer timeline))
   (set (map :layer side-by-side-views))))

(defn- rich-layers->rich-layer-children
  "{child-layer-id #{main-layer-id ...}} for every layer referenced by a rich
   layer (used so a catalogue search matching a hidden child surfaces its parent)."
  [rich-layers]
  (reduce
   (fn [rich-layer-children {:keys [layer-id] :as rich-layer}]
     (reduce
      (fn [rich-layer-children child]
        (update rich-layer-children child (fnil conj #{}) layer-id))
      rich-layer-children (rich-layer->children rich-layer)))
   {} rich-layers))

(defn index-rich-layers
  "Processes the rich layers as fetched from the API into the structures kept in
   app-db:
     :rich-layers          the records, kebab-cased (:layer becomes :layer-id)
     :layer-lookup         {layer-id rich-layer-id} for every referenced layer. A
                           layer that is a rich layer's *main* layer always maps
                           to that record; other children map to the first rich
                           layer that referenced them.
     :rich-layer-children  {child-layer-id #{main-layer-id ...}}"
  [rich-layers]
  (let [rich-layers  (mapv ->rich-layer rich-layers)
        layer-lookup (reduce
                      (fn [layer-lookup {:keys [id layer-id] :as rich-layer}]
                        (as-> layer-lookup layer-lookup
                          (assoc layer-lookup layer-id id)
                          (reduce
                           #(if (get %1 %2) %1 (assoc %1 %2 id)) ; don't overwrite a child already in the lookup (eg one that is itself a rich layer's main layer)
                           layer-lookup (rich-layer->children rich-layer))))
                      {} rich-layers)]
    {:rich-layers         rich-layers
     :layer-lookup        layer-lookup
     :rich-layer-children (rich-layers->rich-layer-children rich-layers)}))

;;; --- Event handlers ---
;;; re-frame fx handlers for the user's rich-layer interactions (registered in
;;; imas-seamap.handlers.registry; the values fetch, which needs ajax, lives in
;;; imas-seamap.map.events). Views dispatch these with the *enhanced* rich layer.
;;; Selections are written to the state of the record supplying the feature (see
;;; resolve-branch): navigation (alternate view, timeline position) belongs to
;;; the parent; CQL control values and the side-by-side selection belong to the
;;; record defining them, so they follow the branch rather than the displayed
;;; layer, and survive moving between layers that share a configuration.

(defn source-id
  "Id of the rich-layer record supplying `feature` (:timeline, :controls or
   :side-by-side) for an enhanced rich layer. A raw record has no :sources and
   supplies everything itself."
  [{:keys [id sources]} feature]
  (get sources feature id))

(defn- clear-side-by-side-selections
  "Deselects side-by-side views for every rich layer: at most one comparison is
   open at a time."
  [db]
  (update-in db [:map :rich-layers :states]
             (fn [states]
               (into {} (map (fn [[id state]] [id (dissoc state :side-by-side-views-selected-id)])) states))))

(defn- reset-side-by-side-divider [db]
  (-> db
      (assoc-in [:display :split-layer-range-value] nil)
      (assoc-in [:display :split-layer-container-x] nil)))

(defn close-side-by-side
  "Closes any open side-by-side comparison and forgets the divider position."
  [db]
  (-> db clear-side-by-side-selections reset-side-by-side-divider))

(defn- cql-filter-values-fetch
  "Dispatch vector to fetch the values for the rich layer's effective CQL
   controls, or nil if there are none or they have already been fetched."
  [db rich-layer]
  (let [{:keys [controls] :as rich-layer} (enhance-rich-layer rich-layer (db->ctx db))]
    (when (and (seq controls)
               (nil? (get-in db [:map :rich-layers :async-datas (source-id rich-layer :controls) :controls])))
      [:map.rich-layer/get-cql-filter-values rich-layer])))

(defn rich-layer-tab
  "Switch the layer card's tab; opening the filters tab fetches the control
   values if needed."
  [{:keys [db]} [_ {:keys [id] :as rich-layer} tab]]
  {:db         (assoc-in db [:map :rich-layers :states id :tab] tab)
   :dispatch-n [(when (= tab "filters") (cql-filter-values-fetch db rich-layer))
                [:maybe-autosave]]})

(defn rich-layer-alternate-views-selected
  "Select an alternate view (nil returns to the parent). The timeline position
   carries over when the new branch's timeline has a member with the same label,
   otherwise the slider resets to its rest position. CQL control values stay with
   the record defining them; an open side-by-side comparison closes if the branch
   change means a different record now supplies the side-by-side views."
  [{:keys [db]} [_ {:keys [id] :as rich-layer} alternate-views-selected]]
  (let [{old-sources :sources
         old-side-by-side-selected :side-by-side-views-selected
         {old-label :label} :timeline-selected} (enhance-rich-layer rich-layer (db->ctx db))

        alternate-views-selected-id (get-in alternate-views-selected [:layer :id])
        db (assoc-in db [:map :rich-layers :states id :alternate-views-selected] alternate-views-selected-id)
        {:keys [timeline layer layer-id tab sources] :as rich-layer} (enhance-rich-layer rich-layer (db->ctx db))

        timeline-selected-id (when old-label
                               (let [member-id (get-in (first-where #(= (:label %) old-label) timeline) [:layer :id])]
                                 ;; the branch's own layer is the slider's rest position, not a selection
                                 (when (not= member-id (or alternate-views-selected-id layer-id)) member-id)))
        side-by-side-closed? (boolean (and old-side-by-side-selected
                                           (not= (:side-by-side old-sources) (:side-by-side sources))))
        db (-> db
               (assoc-in [:map :rich-layers :states id :timeline-selected] timeline-selected-id)
               (cond-> side-by-side-closed? close-side-by-side))]
    {:db db
     :dispatch-n [[:map.layer/get-legend layer]
                  (when (= tab "filters") (cql-filter-values-fetch db rich-layer))
                  (when side-by-side-closed? [:map/popup-closed]) ; invalidate the popup
                  [:maybe-autosave]]}))

(defn rich-layer-timeline-selected
  "Select a timeline member. Selecting the branch's own layer (the slider's rest
   position) clears the selection instead."
  [{:keys [db]} [_ {:keys [id layer alternate-views-selected] :as _rich-layer} timeline-selected]]
  (let [branch-layer-id   (or (get-in alternate-views-selected [:layer :id]) (:id layer))
        timeline-selected (when (not= (get-in timeline-selected [:layer :id]) branch-layer-id) timeline-selected)]
    {:db (assoc-in db [:map :rich-layers :states id :timeline-selected] (get-in timeline-selected [:layer :id]))
     :dispatch-n
     [[:map.layer/get-legend layer]
      [:maybe-autosave]]}))

(defn rich-layer-control-selected
  "Set a CQL control's value, against the record defining the control."
  [{:keys [db]} [_ rich-layer {:keys [cql-property] :as _control} value]]
  {:db       (assoc-in db [:map :rich-layers :states (source-id rich-layer :controls) :controls cql-property :value] value)
   :dispatch [:maybe-autosave]})

(defn rich-layer-side-by-side-views-selected
  "Change which layer is shown on the right of the side-by-side view (nil closes
   it), against the record supplying the side-by-side views. Deselects any other
   rich layer's comparison."
  [{:keys [db]} [_ {:keys [layer] :as rich-layer} side-by-side-views-selected]]
  (let [selected-id (get-in side-by-side-views-selected [:layer :id])
        db          (clear-side-by-side-selections db)
        db          (if selected-id
                      (assoc-in db [:map :rich-layers :states (source-id rich-layer :side-by-side) :side-by-side-views-selected-id] selected-id)
                      (reset-side-by-side-divider db))] ; closed: forget the divider position
    {:db       db
     :dispatch-n
     [[:map.layer/get-legend layer]
      [:maybe-autosave]
      [:map/popup-closed]]})) ; invalidate the popup

(defn rich-layer-reset-filters
  "Back to defaults: the parent layer, slider at rest, no side-by-side
   comparison, and the effective controls' values cleared."
  [{:keys [db]} [_ {:keys [id controls layer side-by-side-views-selected] :as rich-layer}]]
  {:db
   (-> db
       (update-in [:map :rich-layers :states id] dissoc :alternate-views-selected :timeline-selected)
       (cond-> side-by-side-views-selected close-side-by-side)
       (update-in
        [:map :rich-layers :states (source-id rich-layer :controls) :controls]
        (fn [controls-state]
          (apply dissoc (or controls-state {}) (map :cql-property controls)))))
   :dispatch-n
   [[:map.layer/get-legend layer]
    (when side-by-side-views-selected [:map/popup-closed])
    [:maybe-autosave]]})
