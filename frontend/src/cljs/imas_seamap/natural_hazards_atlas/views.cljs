;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.natural-hazards-atlas.views
  "Natural Hazards Atlas components with no counterpart in the shared layout:
   the current-view controls, the hazards catalogue, the on-map hazard legend and
   the how-to banner. Registered so the deployment config can place them."
  (:require [goog.string.format]
            [imas-seamap.blueprint :as b]
            [imas-seamap.components :as components]
            [imas-seamap.config.components :as components-registry]
            [imas-seamap.map.layer-views :refer [legend-display]]
            [imas-seamap.map.subs :as msubs]
            [imas-seamap.views :as views]
            [re-frame.core :as re-frame]
            [reagent.core :as reagent]))

(defn- time-period-select
  "Select the time period of the hazard data to view on the map.
   This is a half-baked implementation, because we haven't nailed-down what time
   periods span what years, and all the currently available data is historic."
  [{:keys [map-id]}]
  (let [time-periods @(re-frame/subscribe [:current-view/time-periods map-id])
        is-historic? @(re-frame/subscribe [:current-view/is-historic? map-id])]
    [components/form-group
     {:label "Time Period"}
     [:<>
      [b/button-group
       {:style {:margin-bottom "8px"}
        :fill true}
       [b/button
        {:text     "Historic Data"
         :on-click #(re-frame/dispatch [:current-view/is-historic? true map-id])
         :active   is-historic?
         :small true}]
       [b/button
        {:text     "Projected Data"
         :on-click #(re-frame/dispatch [:current-view/is-historic? false map-id])
         :active (not is-historic?)
         :small true}]]
      [components/select
       {:value        @(re-frame/subscribe [:current-view/selected-time-period map-id])
        :options      time-periods
        :onChange     #(re-frame/dispatch [:current-view/selected-time-period % map-id])
        :keyfns
        {:id   :id
         :text (fn [{:keys [name display-year]}] (str name (when display-year (str " (" display-year ")"))))}}]]]))

(defn- timeline-media-controls
  "Media-style controls to play through the timeline of hazard data."
  [{:keys [map-id]}]
  (let [{:keys [is-playing? is-loading? is-disabled? can-step-forward? can-step-backward?]} @(re-frame/subscribe [:current-view/timeline-media-controls map-id])]
    [b/tooltip
     {:content "Media controls are disabled while comparing maps"
      :disabled (not is-disabled?)}
     [b/button-group
      [b/button
       {:icon "step-backward"
        :disabled (or (not can-step-backward?) is-disabled?)
        :on-click #(re-frame/dispatch [:current-view.time/step-backward map-id])}]
      [b/button
       {:icon (if is-playing? "pause" "play")
        :disabled is-disabled?
        :on-click
        (if is-playing?
          #(re-frame/dispatch [:map.time/pause map-id])
          #(re-frame/dispatch [:map.time/play map-id]))
        :active is-playing?}]
      [b/button
       {:icon "step-forward"
        :disabled (or (not can-step-forward?) is-disabled?)
        :on-click #(re-frame/dispatch [:current-view.time/step-forward map-id])}]
      [b/button
       {:icon "tick-circle"
        :loading is-loading?
        :disabled true}]]]))

(defn- timeline-slider
  "Slider to select the date (year) of data to view."
  [{:keys [map-id]}]
  (let [available-times @(re-frame/subscribe [:map.time/available-times map-id])
        label-renderer #(.getFullYear (js/Date. %))
        label-values [(first available-times) (last available-times)]
        value @(re-frame/subscribe [:map.time/current-time map-id])]
    [components/snap-slider
     {:value     value
      :values    available-times
      :on-change #(re-frame/dispatch [:map.time/current-time % map-id])
      :label-values label-values
      :label-renderer label-renderer}]))

(defn- timeline-select
  "Controls for selecting the time (year) of hazard data to view.
   Should only be shown if there are available times to select from."
  [{:keys [map-id]}]
  [components/form-group
   {:label "Year"}
   (if (and @(re-frame/subscribe [:map.time/current-time map-id]) (seq @(re-frame/subscribe [:map.time/available-times map-id])))
     [:<>
      [timeline-slider {:map-id map-id}]
      [timeline-media-controls {:map-id map-id}]]
     [b/spinner])])

(defn- current-view-analysis
  [{:keys [map-id]}]
  (let [is-historic? @(re-frame/subscribe [:current-view/is-historic? map-id])]
    [:div#current-view-analysis
     {:style {:margin-bottom "8px"}}
     [:div
      {:style {:display "flex" :gap "8px" :margin-bottom "8px"}}
      [:div {:style {:flex 1}}
       [components/form-group {:label "CMIP"}
        [components/select
         {:value        @(re-frame/subscribe [:current-view/selected-cmip-phase map-id])
          :options      @(re-frame/subscribe [:current-view/cmip-phases])
          :onChange     #(re-frame/dispatch [:current-view/selected-cmip-phase % map-id])
          :keyfns
          {:id   :id
           :text :display_name}}]]]
      [:div {:style {:flex 1}}
       [components/form-group {:label "Model"}
        [components/select
         {:value        @(re-frame/subscribe [:current-view/selected-model map-id])
          :options      @(re-frame/subscribe [:current-view/models])
          :onChange     #(re-frame/dispatch [:current-view/selected-model % map-id])
          :keyfns
          {:id   :id
           :text :display_name}}]]]]
     [:div {:style {:display "flex" :gap "8px" :margin-bottom "8px"}}
      [:div {:style {:flex 1}}
       [components/form-group
        {:label "Scenario"}
        [b/tooltip
         {:content "Scenarios are only available for projected data"
          :disabled (not is-historic?)
          :class "bp3-fill"}
         [components/select
          {:value        @(re-frame/subscribe [:current-view/selected-scenario map-id])
           :options      @(re-frame/subscribe [:current-view/scenarios])
           :onChange     #(re-frame/dispatch [:current-view/selected-scenario % map-id])
           :isDisabled   is-historic?
           :keyfns
           {:id   :id
            :text :display_name}}]]]]
      [:div {:style {:flex 1}}
       [components/form-group
        {:label "Seasonal Data"}
        [components/select
         {:value        @(re-frame/subscribe [:current-view/selected-seasonal-data map-id])
          :options      @(re-frame/subscribe [:current-view/seasonal-datas])
          :onChange     #(re-frame/dispatch [:current-view/selected-seasonal-data % map-id])
          :keyfns
          {:id   :id
           :text :display_name}}]]]]]))

(defn- side-by-side-toggle []
  [:div#side-by-side-toggle
   [b/checkbox
    {:checked   @(re-frame/subscribe [:ui.side-by-side/active?])
     :on-change #(re-frame/dispatch [:ui.side-by-side/active? (.. % -target -checked)])
     :label     "Compare Maps"}]])

(defn- current-view-map-controls
  "Set of controls to select model, scenario, and time parameters.

   Each parameter affects the map appearance and projection data."
  [{:keys [map-id]}]
  (let [{:keys [start-year end-year display-year]} @(re-frame/subscribe [:current-view/selected-time-period map-id])
        is-historic?  @(re-frame/subscribe [:current-view/is-historic? map-id])
        current-time  @(re-frame/subscribe [:map.time/current-time map-id])
        current-year  (when current-time (.getFullYear (js/Date. current-time)))
        average-text  (fn [start-year end-year]
                        (str "This shows the average of the " (if is-historic? "historic" "projected") " values for " start-year "-" end-year))]
    [:div
     {:class (str "current-view " (when map-id "dark"))}
     [current-view-analysis {:map-id map-id}]
     [b/card {:id "time-control"}
      [time-period-select {:map-id map-id}]
      (cond
        display-year ; time is fixed to the display year, so there's no year to select
        [:div.bp3-text-small.bp3-text-muted
         (average-text start-year end-year)]

        (not @(re-frame/subscribe [:current-view/no-data? map-id])) ; no years to select from without data
        [:<>
         (when current-year ; values for a year are the average across the surrounding 20 years
           [:div.bp3-text-small.bp3-text-muted
            {:style {:margin-bottom "8px"}}
            (average-text (- current-year 10) (+ current-year 9))])
         [timeline-select {:map-id map-id}]])]]))

(defn- no-data-warning
  "Warning banner for when the active hazard layer has no data for the options
   selected in the current view, so nothing is displayed on the map."
  []
  (let [side-by-side-active? @(re-frame/subscribe [:ui.side-by-side/active?])
        no-data-1?           @(re-frame/subscribe [:current-view/no-data?])
        no-data-2?           (and side-by-side-active? @(re-frame/subscribe [:current-view/no-data? :map-2]))]
    (when (or no-data-1? no-data-2?)
      [:div.bp3-callout.bp3-intent-warning.bp3-icon-warning-sign.current-view-no-data
       (str
        "There is no data for the selected options"
        (when side-by-side-active? ; say which map, since only one map's options are shown at a time
          (cond
            (and no-data-1? no-data-2?) " on either map"
            no-data-1?                  " on Map 1"
            :else                       " on Map 2")))])))

(defn current-view
  "Control tab to select the current view of the hazard data.

   The current view is defined by the CMIP phase, model, scenario, seasonal data,
   and time period selected by the user.
   
   Side-by-side comparison can be enabled to compare two different current views."
  []
  (let [selected-tab (reagent/atom "map-1")]
    (fn []
      (let [active-hazard-layer @(re-frame/subscribe [:map.layers/active-hazard-layer])]
        (if active-hazard-layer ; only show controls when we have an active hazard layer, else show message to select a hazard layer
          [:<> [no-data-warning]
           (when @(re-frame/subscribe [:ui.side-by-side/active?])
                 [b/button-group {:fill true}
                  [b/button
                   {:text     "Map 1"
                    :on-click #(reset! selected-tab "map-1")
                    :active   (= @selected-tab "map-1")}]
                  [b/button
                   {:text     "Map 2"
                    :on-click #(reset! selected-tab "map-2")
                    :active   (= @selected-tab "map-2")}]])
           (if (and @(re-frame/subscribe [:ui.side-by-side/active?]) (= @selected-tab "map-2"))
             [current-view-map-controls {:map-id :map-2}] ; hardcoded second map ID
             [current-view-map-controls])
           [side-by-side-toggle]]
          [:div
           [b/non-ideal-state
            {:title       "No Data"
             :description "Select a hazard layer to configure hazard parameters."
             :icon        "info-sign"}]])))))

;; Supporting layers are hidden until the client finalises the list. Set to true to
;; restore the "Supporting Layers" catalogue tab and include supporting layers in
;; the layer search omnibar.
(def ^:private show-supporting-layers? false)

(defn- layer-catalogue [catid layer-props]
  (let [selected-tab @(re-frame/subscribe [:ui.catalogue/tab catid])
        selected-tab (if show-supporting-layers? selected-tab "hazards") ; saved/shared state may still reference the hidden tab
        select-tab   #(re-frame/dispatch [:ui.catalogue/select-tab catid %1])
        open-all?    (>= (count @(re-frame/subscribe [:map.layers/filter])) 3)]
    [b/tabs {:selected-tab-id selected-tab
             :on-change       select-tab
             :render-active-tab-panel-only true} ; doing this re-renders ellipsized text on tab switch, fixing ISA-359
     [b/tab
      {:id    "hazards"
       :title "Hazards"
       :panel (reagent/as-element
               [views/layer-catalogue-tree catid @(re-frame/subscribe [:map.layers/filtered-hazard-layers]) [:category :data_classification] "hazards" layer-props open-all?])}]
     (when show-supporting-layers?
       [b/tab
        {:id    "supporting-layers"
         :title "Supporting Layers"
         :panel (reagent/as-element
                 [views/layer-catalogue-tree catid @(re-frame/subscribe [:map.layers/filtered-supporting-layers]) [:data_classification] "supporting-layers" layer-props open-all?])}])]))

(defn left-drawer-catalogue
  "Catalogue tab: the no-data warning, the layer search, and the hazards catalogue."
  []
  (let [active-layers   @(re-frame/subscribe [:dbsubs.map/active-layers])
        visible-layers  @(re-frame/subscribe [::msubs/visible-layers])
        rich-layers-by-layer-id @(re-frame/subscribe [::msubs/rich-layers-by-layer-id])
        rich-layer-fn   #(get rich-layers-by-layer-id (:id %))
        loading-ids     @(re-frame/subscribe [::msubs/loading-layers])
        error-ids       @(re-frame/subscribe [::msubs/error-layers])
        expanded-ids    @(re-frame/subscribe [::msubs/expanded-layers])
        layer-opacities @(re-frame/subscribe [::msubs/layer-opacities])]
    [:<>
     [no-data-warning] ; a newly selected layer may have no data for the current view, with nothing else here to say why
     [views/layer-search-filter]
     [layer-catalogue :main
      {:active-layers  active-layers
       :visible-layers visible-layers
       :loading-fn     #(contains? loading-ids (:id %))
       :error-fn       #(contains? error-ids (:id %))
       :expanded-fn    #(contains? expanded-ids (:id %))
       :opacity-fn     #(get layer-opacities (:id %) 100)
       :rich-layer-fn  rich-layer-fn}]]))

(defn how-to-use-banner
  "Link to the atlas's how-to page, shown at the bottom of the left drawer."
  []
  (let [{:keys [wordpress-url-base]} @(re-frame/subscribe [:url-base])]
    [:a.how-to-use-banner
     {:href   (str wordpress-url-base "resources/how-to-use-the-atlas/")
      :target "_blank"}
     [b/icon {:icon "help"}]
     "Learn how to use the map"]))

(defn hazard-layer-legend
  "Colour-scale legend for the active hazard layer, bottom right of the map."
  []
  (let [active-hazard-layer @(re-frame/subscribe [:map.layers/active-hazard-layer])]
    (when active-hazard-layer
      (let [legend @(re-frame/subscribe [:map.layer/legend active-hazard-layer])]
        [:div.leaflet-bottom.leaflet-right.leaflet-touch
         [:div.hazard-layer-legend.leaflet-control [legend-display legend]]]))))

(components-registry/register-components!
 {:nhat/catalogue           left-drawer-catalogue
  :nhat/current-view        current-view
  :nhat/hazard-layer-legend hazard-layer-legend
  :nhat/how-to-use-banner   how-to-use-banner})
