;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.views
  (:require [clojure.string :as string]
            [re-frame.core :as re-frame]
            [reagent.core :as reagent]
            [imas-seamap.blueprint :as b :refer [use-hotkeys]]
            [imas-seamap.interop.react :refer [css-transition-group css-transition container-dimensions use-memo use-effect]]
            [imas-seamap.map.views :refer [map-component]]
            [imas-seamap.map.layer-views :refer [layer-card layer-catalogue-node legend-display]]
            [imas-seamap.state-of-knowledge.views :refer [state-of-knowledge floating-state-of-knowledge-pill floating-boundaries-pill floating-zones-pill]]
            [imas-seamap.story-maps.views :refer [featured-maps featured-map-drawer]]
            [imas-seamap.plot.views :refer [transect-display-component]]
            [imas-seamap.utils :refer [handler-fn handler-dispatch first-where append-query-params] :include-macros true]
            [imas-seamap.components :as components]
            [imas-seamap.map.subs :as msubs]
            [imas-seamap.map.utils :refer [download-type->str layer-search-keywords]]
            [imas-seamap.fx :refer [show-message]]
            [imas-seamap.subs.features]  ; Phase 3: feature flag subscriptions
            [imas-seamap.config.components :as components-registry]  ; Phase 4: component registry
            [goog.string :as gstring]
            [goog.string.format]
            [imas-seamap.blueprint :as b :refer [use-hotkeys]]
            [imas-seamap.components :as components]
            [imas-seamap.fx :refer [show-message]]
            [imas-seamap.interop.react :refer [container-dimensions
                                               css-transition
                                               css-transition-group use-memo]]
            [imas-seamap.map.layer-views :refer [layer-card
                                                 layer-catalogue-node
                                                 layer-control legend-display]]
            [imas-seamap.map.utils :refer [download-type->str
                                           layer-downloadable?
                                           layer-search-keywords]]
            [imas-seamap.map.views :refer [map-component]]
            [imas-seamap.map.subs :as msubs]
            [imas-seamap.plot.views :refer [transect-display-component]]
            [imas-seamap.state-of-knowledge.views :refer [floating-boundaries-pill
                                                          floating-state-of-knowledge-pill
                                                          floating-zones-pill
                                                          state-of-knowledge]]
            [imas-seamap.story-maps.views :refer [featured-map-drawer
                                                  featured-maps]]
            [imas-seamap.utils :refer [append-query-params handler-dispatch] :include-macros true]
            [re-frame.core :as re-frame]
            [reagent.core :as reagent]))

(defn- ->query-selector
  "Normalises selectors for helper-overlay into a form for use with
  document.querySelectorAll.  Arguments may be keywords, strings, or
  maps.  Maps must contain either an :id or :selector key.  Selectors
  without a # or . at the front are treated as ids."
  [selector]
  (let [normalise-selector-str #(if-not (#{"#" "."} (first %))
                                  (str "#" %)
                                  %)]
    (if (map? selector)
      (normalise-selector-str (name (or (:id selector) (:selector selector))))
      (normalise-selector-str (name selector)))))

(defn- elem-props [selector elem]
  (when elem
    (merge
     (-> elem .getBoundingClientRect js->clj)
     (-> elem .-dataset js->clj)
     (when (map? selector) selector))))

(defn- selectors+elements [selectors]
  (->> selectors
       (map
        (fn [selector]
          (map (partial elem-props selector)
               (array-seq (.querySelectorAll js/document (->query-selector selector))))))
       (apply concat)))

;; TODO: Update, replace?
(defn helper-overlay [& element-selectors]
  (let [*line-height* 17.6 *padding* 10 *text-width* 200 ;; hard-code
        *vertical-bar* 50 *horiz-bar* 100
        posn->offsets (fn [posn width height padding]
                        (let [padding (or padding *padding*)]
                          (case (name posn)
                            "top"    {:bottom (+ height *vertical-bar* padding)
                                      :left (- (/ width 2) (/ *text-width* 2))}
                            "bottom" {:top (+ height *vertical-bar* padding)
                                      :left (- (/ width 2) (/ *text-width* 2))}
                            "left"   {:right (+ width *horiz-bar* padding)
                                      :top (- (/ height 2) (/ *line-height* 2))}
                            "right"  {:left (+ width *horiz-bar* padding)
                                      :top (- (/ height 2) (/ *line-height* 2))})))
        wrapper-props (fn [posn {:keys [top left width height padding] :as _elem-props}]
                        (let [padding            (or padding *padding*)
                              vertical-padding   (when (#{"top" "bottom"} posn) padding)
                              horizontal-padding (when (#{"left" "right"} posn) padding)]
                          {:width  (+ width horizontal-padding) ; allow for css padding
                           :height (+ height vertical-padding)
                           :top    (if (= posn "top")  (- top padding)  top)
                           :left   (if (= posn "left") (- left padding) left)}))
        open? @(re-frame/subscribe [:help-layer/open?])]
    [b/overlay {:is-open  open?
                :on-close #(re-frame/dispatch [:help-layer/close])}
     (when open?
       (for [{:keys [width height
                     helperText helperPosition
                     textWidth padding]
              :or {helperPosition "right"}
              :as eprops} (selectors+elements element-selectors)
             :let [posn-cls (str "helper-layer-" helperPosition)]
             :when (and eprops
                        (pos? height)
                        (not (string/blank? helperText)))]
         ^{:key (hash eprops)}
         [:div.helper-layer-wrapper {:class posn-cls
                                     :style (wrapper-props helperPosition eprops)}
          [:div.helper-layer-tooltip {:class posn-cls
                                      :style (posn->offsets helperPosition width height padding)}
           [:div.helper-layer-tooltiptext {:style {:width (or textWidth *text-width*)}}
            helperText]]]))]))

;; TODO: Update, replace?
(defn- help-button []
  [:div.layer-controls.help-button
   [b/tooltip {:content "Show the quick-help guide"}
    [:span.control.bp3-icon-large.bp3-icon-help.bp3-text-muted
     {:on-click #(re-frame/dispatch [:help-layer/open])}]]])

(defn- set-summary-html!
  "Ref callback body for rendering admin-authored summary HTML; links open in a
   new tab unless the author specified a target."
  [el html]
  (when el
    (set! (.-innerHTML el) html)
    (let [hyperlinks (js/Array.prototype.slice.call (.getElementsByTagName el "a"))]
      (doseq [hyperlink hyperlinks]
        (when-not (.getAttribute hyperlink "target")
          (.setAttribute hyperlink "target" "_blank"))))))

(defn- grouping-info-card
  "Dialog showing the summary of a catalogue grouping node (eg a data
   classification)."
  [{:keys [title summary]} on-close]
  [b/dialogue {:title    title
               :class    "info-card grouping-info-card"
               :is-open  (boolean summary)
               :on-close on-close}
   [:div.bp3-dialog-body
    [:div.metadata-record
     [:div {:ref #(set-summary-html! % summary)}]]]
   [:div.bp3-dialog-footer
    [:div.bp3-dialog-footer-actions
     [b/button
      {:text       "Close"
       :auto-focus true
       :intent     b/INTENT-PRIMARY
       :on-click   on-close}]]]])

(defn- ->sort-by [sorting-info ordering-key]
  (let [name-key-mapping (get sorting-info ordering-key)]
    ;; Sort by key first, then name (ie, return vector of [key name])
    (comp #(vector (get name-key-mapping %) %) first)))

(defn- layers->nodes
  "group-ordering is the category keys to order by, eg [:organisation :data_category]"
  [layers [ordering & ordering-remainder :as group-ordering] sorting-info expanded-states id-base
   layer-props open-all? on-info]
  (for [[val layer-subset] (sort-by (->sort-by sorting-info ordering) (group-by ordering layers))
        ;; sorting-info maps category key -> label -> [sort-key,id,display-name,summary].
        ;; We use the id for a stable node-id:
        :let [sorting-id (get-in sorting-info [ordering val 1])
              id-str (str id-base "|" sorting-id)
              display-name (get-in sorting-info [ordering val 2])
              summary (get-in sorting-info [ordering val 3])
              expanded? (or (get expanded-states id-str false) open-all?)]]
    {:id id-str
     :label (reagent/as-element
             [:<>
              [b/icon
               {:icon  "caret-right"
                :size  "22px"
                :class (str "bp3-tree-node-caret" (when expanded? " bp3-tree-node-caret-open"))}]
              [b/clipped-text {:ellipsize true}
               (or display-name "Ungrouped")]
              (when (seq summary)
                [:div.layer-controls.grouping-controls
                 [layer-control
                  {:tooltip  "Info"
                   :icon     "info-sign"
                   :on-click #(on-info {:title display-name :summary summary})}]])])
     :isExpanded expanded?
     :hasCaret   false
     :className  (-> ordering name (string/replace "_" "-"))
     :childNodes (concat
                  (if (seq ordering-remainder)
                    (layers->nodes layer-subset (rest group-ordering) sorting-info expanded-states id-str layer-props open-all? on-info)
                    (map-indexed
                     (fn [i layer]
                       (layer-catalogue-node
                        {:id          (str id-str "-" i)
                         :layer       layer
                         :layer-props layer-props}))
                     layer-subset))
                  
                  ;; Dummy element appended inside of category ordering content for achieving styling
                  (when (= ordering :category)
                    [{:id (str id-str "-" (inc (count layer-subset)))
                      :className "tree-cap"}]))}))

(defn layer-catalogue-tree [catid _layers _ordering _id _layer-props _open-all?]
  (let [expanded-states (re-frame/subscribe [:ui.catalogue/nodes catid])
        sorting-info (re-frame/subscribe [:sorting/info])
        on-open (fn [node]
                  (let [node (js->clj node :keywordize-keys true)]
                    (re-frame/dispatch [:ui.catalogue/toggle-node catid (:id node)])))
        on-close (fn [node]
                   (let [node (js->clj node :keywordize-keys true)]
                     (re-frame/dispatch [:ui.catalogue/toggle-node catid (:id node)])))
        on-click (fn [node]
                   (let [{:keys [childNodes id]} (js->clj node :keywordize-keys true)]
                     (when (seq childNodes)
                       ;; If we have children, toggle expanded state, else add to map
                       (re-frame/dispatch [:ui.catalogue/toggle-node catid id]))))
        grouping-info (reagent/atom nil)
        on-info #(reset! grouping-info %)]
    (fn [_catid layers ordering id layer-props open-all?]
     [:div.tab-body {:id id}
      ;; Rendered outside the tree so clicks in the dialog don't bubble to tree nodes
      [grouping-info-card @grouping-info #(reset! grouping-info nil)]
      [b/tree {:contents (layers->nodes layers ordering @sorting-info @expanded-states id layer-props open-all? on-info)
               :onNodeCollapse on-close
               :onNodeExpand on-open
               :onNodeClick on-click
               :onNodeMouseEnter (fn [^js node]
                                   (when-let [preview-layer-id (some-> ^js (.-nodeData node) .-previewLayerId)]
                                     (re-frame/dispatch [:map/update-preview-layer preview-layer-id])))
               :onNodeMouseLeave #(re-frame/dispatch [:map/update-preview-layer nil])}]])))

(defn layer-catalogue [catid layers layer-props]
  (let [selected-tab @(re-frame/subscribe [:ui.catalogue/tab catid])
        select-tab   #(re-frame/dispatch [:ui.catalogue/select-tab catid %1])
        open-all?    (>= (count @(re-frame/subscribe [:map.layers/filter])) 3)]
    [b/tabs {:selected-tab-id selected-tab
             :on-change       select-tab
             :render-active-tab-panel-only true} ; doing this re-renders ellipsized text on tab switch, fixing ISA-359
     [b/tab
      {:id    "cat"
       :title "By Category"
       :panel (reagent/as-element
               [layer-catalogue-tree catid layers [:category :data_classification] "cat" layer-props open-all?])}]
     [b/tab
      {:id    "org"
       :title "By Organisation"
       :panel (reagent/as-element
               [layer-catalogue-tree catid layers [:category :organisation :data_classification] "org" layer-props open-all?])}]]))

(defn- viewport-only-toggle []
  (let [[icon text] (if @(re-frame/subscribe [:map/viewport-only?])
                      ["globe" "All Layers"]
                      ["map" "Viewport Layers Only"])]
    [b/button
     {:icon     icon
      :class    "bp3-fill"
      :intent   b/INTENT-PRIMARY
      :on-click #(re-frame/dispatch [:map/toggle-viewport-only])
      :text     text}]))

(defn autosave-application-state-toggle []
  (let [[icon text] (if @(re-frame/subscribe [:autosave?])
                      ["disable" "Disable Autosave Application State"]
                      ["floppy-disk" "Enable Autosave Application State"])]
    [b/button
     {:icon     icon
      :class    "bp3-fill"
      :intent   b/INTENT-PRIMARY
      :on-click #(re-frame/dispatch [:toggle-autosave])
      :text     text}]))

(defn pinned-legends-toggle
  "Toggle button in settings menu to enable/disable pinned legends on map."
  []
  (let [pinned-legends? @(re-frame/subscribe [:ui/pinned-legends?])
        
        [icon text] (if pinned-legends?
                      ["unpin" "Unpin Legends From Map View"]
                      ["pin" "Pin Legends To Map View"])
        toggle-pinned-legends-fn #(re-frame/dispatch [:ui/pinned-legends? (not pinned-legends?)])]
    [b/button
     {:icon     icon
      :class    "bp3-fill"
      :intent   b/INTENT-PRIMARY
      :on-click toggle-pinned-legends-fn
      :text     text}]))

(defn layer-search-filter []
  (let [timeout-id (reagent/atom nil)] ; To store the timeout ID for the filter event dispatch
    (fn []
      [b/text-input
       {:default-value @(re-frame/subscribe [:map.layers/filter])
        :placeholder   "Search Layers..."
        :type          "search"
        :right-element (reagent/as-element
                        [b/icon
                         {:icon "search-template"
                          :size "22px"}])
        :id            "layer-search"
        :class         "layer-search"
        :on-change
        (fn [e]
          (let [value (.. e -target -value)] ; Get the current value of the input field
            ;; Clear the existing timeout if it exists
            (when @timeout-id
              (js/clearTimeout @timeout-id))
            ;; Set a new timeout to dispatch the filter event after 200ms
            (reset!
             timeout-id
             (js/setTimeout
              #(re-frame/dispatch [:map.layers/filter value]) ; Dispatch the filter event with the new value
              200))))}])))

(defn- active-layer-selection-list
  [{:keys [layers visible-ids loading-fn error-fn expanded-fn opacity-fn rich-layer-fn]}]
  [components/items-selection-list
   {:items
    (for [{:keys [id] :as layer} layers]
      {:key (str id)
       :content
       [layer-card
        {:layer layer
         :layer-state
         {:active?   true
          :visible?  (contains? visible-ids id)
          :loading?  (loading-fn layer)
          :errors?   (error-fn layer)
          :expanded? (expanded-fn layer)
          :opacity   (opacity-fn layer)
          :rich-layer (rich-layer-fn layer)}}]})
    :disabled    false
    :data-path   [:map :active-layers]
    :has-handle  false
    :is-reversed true}])

(defn- plot-component-animatable [{:keys [on-add on-remove]
                                  :or   {on-add identity on-remove identity}
                                  :as   _props}
                                 _child-component
                                 _child-props]
  (reagent/create-class
   {:display-name           "plot-component-animatable"
    :component-will-unmount on-remove
    :component-did-mount    on-add
    :reagent-render
    (fn [_props child-component child-props]
      [:div.plot-container
       [container-dimensions {:monitor-height true
                              :no-placeholder true}
        #(reagent/as-element [child-component
                              (merge child-props
                                     (js->clj % :keywordize-keys true))])]])}))

(defn plot-component []
  (let [show-plot (re-frame/subscribe [:transect.plot/show?])
        force-resize #(js/window.dispatchEvent (js/Event. "resize"))
        transect-results (re-frame/subscribe [:transect/results])]
    (fn []
      [:footer#plot-footer
       {:on-click (handler-dispatch [:transect.plot/toggle-visibility])}
       [:div.drag-handle [:span.bp3-icon-large.bp3-icon-drag-handle-horizontal]]
       [css-transition-group
        (when @show-plot
          [css-transition {:class-names "plot-height"
                           :timeout    {:enter 300 :exit 300}}
           [plot-component-animatable {:on-add force-resize :on-remove force-resize}
            transect-display-component (assoc @transect-results
                                              :on-mousemove
                                              #(re-frame/dispatch [:transect.plot/mousemove %])
                                              :on-mouseout
                                              #(re-frame/dispatch [:transect.plot/mouseout]))]])]])))

(defn loading-display []
  (let [loading?  @(re-frame/subscribe [:app/loading?])
        main-msg  @(re-frame/subscribe [:app/load-normal-msg])
        error-msg @(re-frame/subscribe [:app/load-error-msg])]
    (when loading?
      [:div.loading-splash {:class (when error-msg "load-error")}
       (if error-msg
         [b/non-ideal-state
          {:title       error-msg
           :description "We were unable to load everything we need to get started.  Please try again later."
           :icon      "error"}]
         [b/non-ideal-state
          {:title  main-msg
           :icon (reagent/as-element [b/spinner {:intent "success"}])}])])))

(defn- seamap-australia-welcome-footer
  "Citation and acknowledgements footer of the Seamap Australia welcome dialogue."
  []
  [:div.bp3-dialog-footer
   [:h3 "Citations"]
   [:div.citation-section
    [:p
     "Please cite as "
     [:span {:id "citation"} "Lucieer V, Walsh P, Flukes E, Butler C,Proctor R, Johnson C (2017). "
      [:i "Seamap Australia - a national seafloor habitat classification scheme."]
      " Institute for Marine and Antarctic Studies (IMAS), University of Tasmania (UTAS)."]]
    [:div.citation-button
     {:on-click
      ;; this code will copy the citation as rich text (with the italics for the citation), instead of as plaintext like with 'copy-text'
      ;; https://stackoverflow.com/a/34192073
      #(do
         (.removeAllRanges (js/window.getSelection))
         (let [range (js/document.createRange ())]
           (.selectNode range (js/document.getElementById "citation"))
           (.addRange (js/window.getSelection) range)
           (js/document.execCommand "copy")
           (.removeAllRanges (js/window.getSelection))
           (show-message
            ["Citation copied to clipboard!"
             {:intent b/INTENT-SUCCESS :icon "clipboard"}])))}
     [components/custom-icon {:icon "export" :size "27px"}]
     [:div "Copy Citation"]]]
   [:h3 "Acknowledgements"]
   [:p
    "Seamap Australia would not have been possible without the
        collaboration of its stakeholders, including (but not limited
        to): Parks Australia, The University of Queensland, The
        University of Western Australia, The University of Tasmania,
        James Cook University, Griffith University, Deakin University,
        CSIRO, IMOS, Geoscience Australia, Great Barrier Reef Marine
        Park Authority (GBRMPA), the National Environmental Science
        Program (NESP), and all State Governments."]])

(defn welcome-dialogue
  "Welcome dialogue driven by the deployment's [:branding :welcome]:
   - :title            string or hiccup
   - :content          content-registry key (see config/content.cljs) or hiccup
   - :button-text      optional, default \"Get Started!\"
   - :footer           optional registry key of a footer component
   - :dont-show-again? optional; a \"Don't show this again\" checkbox decides whether
                      closing sets the seen-welcome cookie (NHAT). Otherwise closing
                      always sets it.
   Renders nothing when the deployment has no :welcome config."
  []
  (let [dont-show-again? (reagent/atom false)]
    (fn []
      (let [open?   @(re-frame/subscribe [:welcome-layer/open?])
            {:keys [title button-text footer] ask? :dont-show-again? :or {button-text "Get Started!"} :as welcome} @(re-frame/subscribe [:branding/welcome])
            content    @(re-frame/subscribe [:branding/welcome-content])
            has-pers?  @(re-frame/subscribe [:feature/enabled? :feature/personas])
            personas   (when has-pers? @(re-frame/subscribe [:personas/list]))
            active-sl  (when has-pers? @(re-frame/subscribe [:personas/active-slug]))
            close      #(re-frame/dispatch [:welcome-layer/close (if ask? @dont-show-again? true)])
            button     [b/button
                        {:text       button-text
                         :intent     b/INTENT-PRIMARY
                         :auto-focus true
                         :on-click   close}]]
        (when welcome
          [b/dialogue
           {:title    (reagent/as-element title)
            :class    "welcome-splash"
            :is-open  open?
            :on-close close}
           [:div.bp3-dialog-body
            content
            (when (and has-pers? (> (count personas) 1))
              [:div.welcome-personas
               {:style {:margin-top "12px" :margin-bottom "12px"}}
               [:p {:style {:font-weight "600" :margin-bottom "6px"}} "Choose a view (persona):"]
               [:div {:style {:display "flex" :flex-wrap "wrap" :gap "8px"}}
                (for [{:keys [slug name description is_public]} personas]
                  ^{:key slug}
                  [b/card
                   {:interactive true
                    :elevation   (if (= slug active-sl) b/ELEVATION-TWO b/ELEVATION-ONE)
                    :style       {:padding "8px 10px"
                                  :flex    "1 1 160px"
                                  :border  (when (= slug active-sl) "2px solid #137cbd")}
                    :on-click    #(re-frame/dispatch [:personas/switch slug])}
                   [:div {:style {:display "flex" :justify-content "space-between" :align-items "center" :gap "6px"}}
                    [:strong name]
                    (when-not is_public
                      [b/tag {:minimal true :intent b/INTENT-PRIMARY} "Auth"])]
                   (when (seq description)
                     [:div {:style {:font-size "12px" :margin-top "4px" :opacity 0.85}} description])])]])
            (when-not ask? button)]
           (cond
             ask?   [:div.bp3-dialog-footer
                     [:div
                      [:input
                       {:type     "checkbox"
                        :name     "dont-show-this-again"
                        :on-click #(reset! dont-show-again? (.. % -target -checked))
                        :checked  @dont-show-again?}]
                      [:label {:for "dont-show-this-again"} "Don't show this again"]]
                     button]
             footer [(components-registry/resolve-component footer)])])))))

(defn outage-message-dialogue []
  (let [open? @(re-frame/subscribe [:display.outage-message/open?])
        outage-message @(re-frame/subscribe [:site-configuration/outage-message])]
    [b/dialogue
     {:title "Important Notice"
      :class    "welcome-splash"
      :is-open  open?
      :on-close #(re-frame/dispatch [:display.outage-message/open false])}
     [:div.bp3-dialog-body
      [:div
       {:ref #(when % (set! (.-innerHTML %) outage-message))}
       outage-message]
      [b/button
       {:text       "I Understand"
        :intent     b/INTENT-PRIMARY
        :auto-focus true
        :on-click   #(re-frame/dispatch [:display.outage-message/open false])}]]]))

(defn settings-overlay []
  [b/dialogue
   {:title      (reagent/as-element [:div.bp3-icon-cog "Settings"])
    :class      "settings-overlay-dialogue"
    :is-open    @(re-frame/subscribe [:ui/settings-overlay])
    :on-close   #(re-frame/dispatch [:ui/settings-overlay false])}
   [:div.bp3-dialog-body
    [autosave-application-state-toggle]
    (when @(re-frame/subscribe [:feature/enabled? :feature/viewport-only])
      [viewport-only-toggle])
    [pinned-legends-toggle]]])

(defn- metadata-record [_props]
  (let [expanded (reagent/atom false)
        {:keys [img-url-base]} @(re-frame/subscribe [:url-base])]
    (fn [{:keys [license-name license-link license-img constraints other]
          {:keys [category organisation metadata_url server_url layer_name metadata_summary layer_type metadata_content] :as layer} :layer}]
      [:div.metadata-record

       (when-let [logo (:logo @(re-frame/subscribe [:map/organisations organisation]))]
         [:div
          [:img.metadata-img.org-logo
           {:class (string/replace logo #"\..+$" "")
            :src   (str img-url-base logo)}]])
       
       (when metadata_content
         [:div.metadata-content
          {:ref #(when % (set! (.-innerHTML %) metadata_content))}])
       
       (when (seq metadata_summary)
         [:div
          [:h3 "About"]
          [:p {:ref #(set-summary-html! % metadata_summary)}]])

       (when (seq constraints)
         [:div
          [:h3 "Citation Information"]
          [:p constraints]])

       (when (seq other)
         [:div
          [:h3 "Usage"]
          (map-indexed (fn [i v] ^{:key i} [:p v]) other)])

       [:div
        [:h3.clickable
         {:on-click #(swap! expanded not)}
         [b/icon {:icon (if @expanded "chevron-down" "chevron-right")}]
         "API Access"]
        [b/collapse
         {:is-open               @expanded
          :keep-children-mounted true}
         [:p "Access map layer online at"]
         [:div.server-info
          [:span "WMS:"]
          [:a
           {:href
            (case layer_type
              :wms           (str server_url "?request=GetCapabilities&service=WMS")
              :wms-non-tiled (str server_url "?request=GetCapabilities&service=WMS")
              server_url)
            :target "_blank"}
           server_url]
          [:span.server-layer layer_name]]]]
       
       (when (or (seq license-img) (seq license-link) (seq license-name))
         [:div.clearfix
          [:h3 "License Information"]
          (when (seq license-img)
            [:img.metadata-img {:src license-img}])
          [:a {:href license-link :target "_blank"} license-name]])
       
       (when (seq metadata_url)
         [:a
          {:href     metadata_url
           :target   "_blank"
           :on-click #(re-frame/dispatch [:map.layer/metadata-click {:link metadata_url :layer layer}])}
          "Click here for the full metadata record."])
       
       (when (= category :habitat)
         [:p.download-instructions
          "Downloading implies acceptance of all citation and usage requirements."])])))

(defn- download-menu
  "Download menu for layers.
   Layers with the WFS download format will have GeoTIFF, SHP, and CSV available, while WCS will only have GeoTIFF available.
   Assumption for now that WFS and WCS are the only download formats that need to be supported."
  [{:keys [title disabled? bbox cql-filter] {:keys [download_format] :as layer} :layer}]
  [b/popover {:position           b/BOTTOM
              :disabled           disabled?
              :popover-class-name "bp3-minimal"
              :content
              (reagent/as-element
               [b/menu
                (when (= download_format :map.layer.download-format/wfs)
                  [b/menu-item {:text     "GeoTIFF"
                                :label    (reagent/as-element [b/icon {:icon "globe"}])
                                :on-click (handler-dispatch [:map.layer/download
                                                             layer
                                                             bbox
                                                             :map.layer.download/geotiff-wms
                                                             cql-filter])}])
                (when (= download_format :map.layer.download-format/wfs)
                  [b/menu-item {:text     "SHP File"
                                :label    (reagent/as-element [b/icon {:icon "polygon-filter"}])
                                :on-click (handler-dispatch [:map.layer/download
                                                             layer
                                                             bbox
                                                             :map.layer.download/shp
                                                             cql-filter])}])
                (when (= download_format :map.layer.download-format/wfs)
                  [b/menu-item {:text     "CSV"
                                :label    (reagent/as-element [b/icon {:icon "th"}])
                                :on-click (handler-dispatch [:map.layer/download
                                                             layer
                                                             bbox
                                                             :map.layer.download/csv
                                                             cql-filter])}])
                (when (= download_format :map.layer.download-format/wcs)
                  [b/menu-item {:text     "GeoTIFF"
                                :label    (reagent/as-element [b/icon {:icon "globe"}])
                                :on-click (handler-dispatch [:map.layer/download
                                                             layer
                                                             bbox
                                                             :map.layer.download/geotiff-wcs
                                                             cql-filter])}])
                (when (= download_format :map.layer.download-format/thredds-wcs)
                  [b/menu-item {:text     "NetCDF"
                                :label    (reagent/as-element [b/icon {:icon "doughnut-chart"}])
                                :on-click (handler-dispatch [:map.layer/download
                                                             layer
                                                             bbox
                                                             :map.layer.download/netcdf-thredds-http
                                                             cql-filter])}])
                (when (= download_format :map.layer.download-format/thredds-wcs)
                      [b/menu-item {:text     "GeoTIFF"
                                    :label    (reagent/as-element [b/icon {:icon "globe"}])
                                    :on-click (handler-dispatch [:map.layer/download
                                                                 layer
                                                                 bbox
                                                                 :map.layer.download/geotiff-thredds-wcs
                                                                 cql-filter])}])])}
   [b/button {:text       title
              :disabled   disabled?
              :right-icon "caret-down"}]])

(defn info-card []
  (let [layer-info       @(re-frame/subscribe [:map.layer/info])
        {:keys [download_format] :as layer} (:layer layer-info)
        cql-filter       (:cql-filter layer-info)
        title            (or (get-in layer-info [:layer :name]) "Layer Information")
        {:keys [region]} @(re-frame/subscribe [:map.layer.selection/info])]
    [b/dialogue {:title    title
                 :class    "info-card"
                 :is-open  (and layer-info (not (:hidden? layer-info)))
                 :on-close #(re-frame/dispatch [:map.layer/close-info])}
     [:div.bp3-dialog-body
      (case layer-info
        :display.info/loading
        [b/non-ideal-state
         {:title "Loading Metadata..."
          :icon  (reagent/as-element [b/spinner {:intent "success"}])}]

        :display.info/error
        [b/non-ideal-state
         {:title       "Error"
          :description "Unable to load metadata record.  Please try again later."
          :icon        "error"}]

        [metadata-record layer-info])
      (when (and download_format cql-filter)
        [b/callout {:icon "filter" :intent b/INTENT-PRIMARY}
         "Downloads will include only the data matching this layer's current filter."])]

     [:div.bp3-dialog-footer
      [:div.bp3-dialog-footer-actions
       (when download_format
         [:<>
          [download-menu {:title      "Download Selection..."
                          :layer      layer
                          :disabled?  (nil? region)
                          :bbox       region
                          :cql-filter cql-filter}]
          [download-menu {:title      "Download All..."
                          :layer      layer
                          :cql-filter cql-filter}]])
       [b/button
        {:text       "Close"
         :auto-focus true
         :intent     b/INTENT-PRIMARY
         :on-click   #(re-frame/dispatch [:map.layer/close-info])}]]]]))

(defn download-component []
  (let [{:keys [display-link link bbox download-type download-layer cql-filter]} @(re-frame/subscribe [:download/info])
        type-str (download-type->str download-type)
        ;; Clipped shapefiles go via the backend subset endpoint, which can't
        ;; apply a CQL filter (see download-link :api):
        filtered? (and cql-filter (not (and bbox (= download-type :map.layer.download/shp))))]
    [b/dialogue
     {:is-open   display-link
      :title     (str "Download " type-str)
      :icon      "import"
      :on-close  #(re-frame/dispatch [:ui.download/close-dialogue])}
     [:div.bp3-dialog-body
      [:a
       {:href     link
        :target   "_blank"
        :on-click #(re-frame/dispatch [:download-click {:link link :layer download-layer :type type-str}])}
       "Click here to download " (when bbox "region ") "as " type-str (when filtered? " (filtered)")]
      (when (and cql-filter (not filtered?))
        [b/callout {:icon "warning-sign" :intent b/INTENT-WARNING :style {:margin-top "10px"}}
         "Note: the layer's current filter is not applied to clipped shapefile downloads."])]
     [:div.bp3-dialog-footer
      [:div.bp3-dialog-footer-actions
       [b/button
        {:text     "Done"
         :intent   b/INTENT-PRIMARY
         :on-click #(re-frame/dispatch [:ui.download/close-dialogue])}]]]]))

(defn control-block [& children]
  (into [:div.leaflet-bar.leaflet-control.leaflet-control-block] children))

(defn control-block-child [{:keys [on-click tooltip icon id disabled?]}]
  (let [disabled? (or disabled? false)]
    (if tooltip
      [b/tooltip {:content tooltip :position b/RIGHT}
       [:a
        (merge
         {:class    (when disabled? "disabled")}
         (when id
           {:id id})
         (when (not disabled?)
           {:on-click on-click}))
        [b/icon {:icon icon :size 18}]]]
      [:a
       (merge
        {:class    (when disabled? "disabled")}
        (when id
          {:id id})
        (when (not disabled?)
          {:on-click on-click}))
       [b/icon {:icon icon :size 18}]])))

(defn print-control []
  [control-block-child
   {:on-click #(re-frame/dispatch [:map.print/start])
    :tooltip  "Export Map As Image"
    :id       "print-control"
    :icon     "media"}])

(defn transect-control
  "Idle tooltip comes from [:branding :labels :transect-control] (\"Transect/Measure\"
   on Seamap, \"Measure\" on TMA, which has no habitat transects)."
  []
  (let [{:keys [drawing? query]} @(re-frame/subscribe [:transect/info])
        idle-label (or @(re-frame/subscribe [:branding/label :transect-control]) "Transect/Measure")
        [tooltip icon dispatch]
        (cond
          drawing? ["Cancel Measurement" "undo"   :transect.draw/disable]
          query    ["Clear Measurement"  "eraser" :transect.draw/clear]
          :else    [idle-label           "edit"   :transect.draw/enable])]
    [control-block-child
     {:on-click #(re-frame/dispatch [dispatch])
      :tooltip  tooltip
      :icon     icon
      :id       "transect-control"}]))

(defn region-control []
  (let [{:keys [selecting? region]} @(re-frame/subscribe [:map.layer.selection/info])
        downloadable-layers (->>
                         @(re-frame/subscribe [:dbsubs.map/active-layers])
                         (filter layer-downloadable?)
                         seq boolean)
        [tooltip icon dispatch]
        (cond
          (not downloadable-layers) ["No downloadable layers currently active" "widget" :map.layer.selection/enable]
          selecting?            ["Cancel Selecting"            "undo"   :map.layer.selection/disable]
          region                ["Clear Selection"             "eraser" :map.layer.selection/clear]
          :else                 ["Select Data by Bounding Box" "widget" :map.layer.selection/enable])]
    [control-block-child
     {:on-click  #(re-frame/dispatch [dispatch])
      :tooltip   tooltip
      :icon      icon
      :disabled? (not downloadable-layers)
      :id        "select-control"}]))

(defn region-basic-control
  "Region selection without the downloadable-layer gating of `region-control`
   (NHAT: the selection is an area of interest, not a download extent). Idle
   tooltip from [:branding :labels :region-control]."
  []
  (let [{:keys [selecting? region]} @(re-frame/subscribe [:map.layer.selection/info])
        idle-label (or @(re-frame/subscribe [:branding/label :region-control]) "Select region")
        [tooltip icon dispatch]
        (cond
          selecting? ["Cancel Selecting" "undo"   :map.layer.selection/disable]
          region     ["Clear Selection"  "eraser" :map.layer.selection/clear]
          :else      [idle-label         "widget" :map.layer.selection/enable])]
    [control-block-child
     {:on-click  #(re-frame/dispatch [dispatch])
      :tooltip   tooltip
      :icon      icon
      :id        "select-control"}]))

;;; FIXME: shares the events with the region-control, but has different effects
(defn data-in-region-control []
  (let [{:keys [selecting? region]} @(re-frame/subscribe [:map.layer.selection/info])
        [tooltip icon dispatch]
        (cond
          selecting?            ["Cancel Selecting"    "undo"   :map.layer.selection/disable]
          region                ["Clear Selection"     "eraser" :map.layer.selection/clear]
          :else                 ["Find Data in Region" "path-search" :map.layer.selection/enable])]
    [control-block-child
     {:on-click  #(re-frame/dispatch [dispatch])
      :tooltip   tooltip
      :icon      icon
      :id        "select-control"}]))

(defn leaflet-control-button [{:keys [on-click tooltip icon id]}]
  [:div.leaflet-bar.leaflet-control
   (when id {:id id})
   (if tooltip
     [b/tooltip
      {:content tooltip :position b/RIGHT}
      [:a {:on-click on-click}
       [b/icon {:icon icon :size 18}]]]
     [:a {:on-click on-click}
      [b/icon {:icon icon :size 18}]])])

(defn menu-button []
  [leaflet-control-button
   {:on-click #(re-frame/dispatch [:left-drawer/toggle])
    :id       "menu-button"
    :icon     "menu"}])

(defn menu-chevron-button
  "Drawer toggle whose icon shows which way the drawer will move (NHAT)."
  []
  (let [icon (if @(re-frame/subscribe [:left-drawer/open?]) "double-chevron-left" "double-chevron-right")]
    [leaflet-control-button
     {:on-click #(re-frame/dispatch [:left-drawer/toggle])
      :id       "menu-button"
      :icon     icon}]))

(defn autosave-control
  "Toggle for application autosave, in the control bar (NHAT; Seamap has it in settings)."
  []
  (let [[icon text] (if @(re-frame/subscribe [:autosave?])
                      ["floppy-disk" "Application autosave is currently enabled"]
                      ["disable" "Application autosave is currently disabled"])]
    [leaflet-control-button
     {:on-click #(re-frame/dispatch [:toggle-autosave])
      :tooltip  text
      :id       "autosave-button"
      :icon     icon}]))

(defn settings-button []
  [leaflet-control-button
   {:on-click #(re-frame/dispatch [:ui/settings-overlay true])
    :tooltip  "Settings"
    :id       "settings-button"
    :icon     "cog"}])

(defn zoom-control
  "Zoom in/out buttons, with the current zoom level between them unless
   `:show-level?` is false."
  [& [{:keys [show-level?] :or {show-level? true}}]]
  (let [{:keys [zoom]} @(re-frame/subscribe [:map/props])]
    [control-block
     [control-block-child
      {:on-click #(-> "leaflet-control-zoom-in" js/document.getElementsByClassName first .click)
       :id       "zoom-in-control"
       :icon     "plus"}]
     (when show-level?
       [b/tooltip
        {:content "Zoom Level"
         :position b/RIGHT}
        [:div.zoom-level zoom]])
     [control-block-child
      {:on-click #(-> "leaflet-control-zoom-out" js/document.getElementsByClassName first .click)
       :id       "zoom-out-control"
       :icon     "minus"}]]))

(defn zoom-basic-control
  "Zoom buttons without the level readout (TMA)."
  []
  [zoom-control {:show-level? false}])


(defn omnisearch-control []
  [control-block-child
   {:on-click #(re-frame/dispatch [:layers-search-omnibar/open])
    :tooltip  "Search All Layers"
    :id       "omnisearch-control"
    :icon     "search"}])

(defn share-control []
  [control-block-child
   {:on-click #(re-frame/dispatch [:create-save-state])
    :tooltip  "Create Shareable URL"
    :id       "share-control"
    :icon     "share"}])

(defn reset-control []
  [control-block-child
   {:on-click #(re-frame/dispatch [:re-boot])
    :tooltip  "Reset Interface"
    :id       "reset-control"
    :icon     "undo"}])

(defn shortcuts-control []
  [control-block-child
   {:on-click #(js/document.dispatchEvent (js/KeyboardEvent. "keydown" #js{:which 47 :keyCode 47 :shiftKey true :bubbles true})) ; https://github.com/palantir/blueprint/issues/1590
    :tooltip  "Show Keyboard Shortcuts"
    :id       "shortcuts-control"
    :icon     "key-command"}])

(defn help-control []
  [control-block-child
   {:on-click #(re-frame/dispatch [:help-layer/toggle])
    :tooltip  "Show Help Overlay"
    :id       "overlay-control"
    :icon     "help"}])

(defn custom-leaflet-controls
  "Hard-coded control bar, feature-gated. Still used by deployments that have not
   moved to the config-driven layout; see `controls-slot` for the replacement."
  []
  (let [has-settings? @(re-frame/subscribe [:feature/enabled? :feature/settings])
        has-region-select? @(re-frame/subscribe [:feature/enabled? :feature/region-select])
        has-data-in-region? @(re-frame/subscribe [:feature/enabled? :feature/data-in-region])]
    [:div.custom-leaflet-controls.leaflet-top.leaflet-left.leaflet-touch
     [menu-button]
     (when has-settings?
       [settings-button])
     [zoom-control]

     [control-block
      [print-control]
      [omnisearch-control]
      [transect-control]
      (when has-region-select?
        [region-control])
      (when has-data-in-region?
        [data-in-region-control])
      [share-control]
      [reset-control]]

     [control-block
      [shortcuts-control]
      [help-control]]]))

(defn- render-control
  "A control entry is either a registered :control/* key, or a vector of entries
   rendered together as a `control-block`."
  [entry]
  (if (vector? entry)
    (into [control-block] (map render-control entry))
    [(components-registry/resolve-component entry)]))

(defn controls-slot
  "Map controls from the deployment's `[:layout :controls]`, keyed by Leaflet
   corner (:top-left, :top-right)."
  [{:keys [top-left top-right]}]
  [:<>
   (when (seq top-left)
     (into [:div.custom-leaflet-controls.leaflet-top.leaflet-left.leaflet-touch]
           (map render-control top-left)))
   (when (seq top-right)
     (into [:div.custom-leaflet-controls.leaflet-top.leaflet-right.leaflet-touch
            {:style {:font "12px/1.5 \"Helvetica Neue\", Arial, Helvetica, sans-serif"}}] ; font style for Leaflet map-component - needs to be inherited into custom controls
           (map render-control top-right)))])

(defmulti dynamic-pill-region-control #(get-in % [:region-control :controller-type]))

(defmethod dynamic-pill-region-control "dropdown"
  [{:keys [dynamic-pill]
    {:keys [label icon tooltip value values is-default-value?]} :region-control}]
  [components/form-group
   {:label
    [b/tooltip
     {:content tooltip}
     [:<>
      (when icon [b/icon {:icon icon}])
      label]]}
   [:div
    {:on-click #(.stopPropagation %)}
    [components/select
     {:value        value
      :options      values
      :onChange     #(re-frame/dispatch [:dynamic-pill.region-control/value dynamic-pill %])
      :isSearchable true
      :isClearable  (not is-default-value?)
      :keyfns
      {:id   identity
       :text identity}}]]])

(defmethod dynamic-pill-region-control "multi-dropdown"
  [{:keys [dynamic-pill]
    {:keys [label icon tooltip value values is-default-value?]} :region-control}]
  [components/form-group
   {:label
    [b/tooltip
     {:content tooltip}
     [:<>
      (when icon [b/icon {:icon icon}])
      label]]}
   [:div
    {:on-click #(.stopPropagation %)}
    [components/select
     {:value        value
      :options      values
      :onChange     #(re-frame/dispatch [:dynamic-pill.region-control/value dynamic-pill %])
      :isSearchable true
      :isClearable  (not is-default-value?)
      :isMulti      true
      :keyfns
      {:id   identity
       :text identity}}]]])

(defn- dynamic-pill
  [{:keys [id text icon tooltip expanded? active?] region-control :region-control :as dynamic-pill}]
  (if active?
    [components/floating-pill-control-menu
     {:text           text
      :id             "state-of-knowledge-pill"
      :icon           icon
      :expanded?      expanded?
      :active?        active?
      :tooltip        tooltip
      :on-open-click  #(re-frame/dispatch [:ui/open-pill (str "dynamic-pill-" id)])
      :on-close-click #(re-frame/dispatch [:ui/open-pill nil])}
     [:div.state-of-knowledge-pill-content
      [dynamic-pill-region-control
       {:region-control region-control
        :dynamic-pill   dynamic-pill}]]]
    [components/floating-pill-button
     {:text text
      :icon icon
      :on-click #(re-frame/dispatch [:dynamic-pill/active dynamic-pill true])}]))

(defn side-by-side-views-pill
  [{:keys [layer displayed-layer side-by-side-views side-by-side-views-selected] :as rich-layer}]
  (let [text (or (:display_name side-by-side-views-selected) (:name displayed-layer) (:name layer))]
    [components/floating-pill-control-menu
     {:text           text
      :id             "state-of-knowledge-pill"
      :icon           "arrows-horizontal"
      :active?        (boolean side-by-side-views-selected)
      :tooltip        text}
     [components/form-group
      {:label "Side-By-Side Compare"}
      [:div
       {:on-click #(.stopPropagation %)}
       [components/select
        {:value        side-by-side-views-selected
         :options      side-by-side-views
         :onChange     #(re-frame/dispatch [:map.rich-layer/side-by-side-views-selected rich-layer %])
         :isSearchable true
         :isClearable  true
         :keyfns
         {:id   #(get-in % [:layer :id])
          :text #(get-in % [:display_name])}}]]]]))


;;; Floating pills. Each pill is self-contained (subscribes to what it needs and
;;; decides its own visibility) so a deployment can list any subset of them under
;;; [:layout :floating-pills] without the container knowing about SOK etc.

(defn state-of-knowledge-pill []
  (when @(re-frame/subscribe [:feature/enabled? :feature/state-of-knowledge])
    (let [boundaries      @(re-frame/subscribe [:sok/boundaries])
          active-boundary @(re-frame/subscribe [:sok/active-boundary])
          open-pill       @(re-frame/subscribe [:ui/open-pill])]
      [floating-state-of-knowledge-pill
       {:expanded?       (= open-pill "state-of-knowledge")
        :boundaries      boundaries
        :active-boundary active-boundary}])))

(defn boundaries-pill
  "Shown while the State of Knowledge panel is open with a boundary selected."
  []
  (when (and @(re-frame/subscribe [:feature/enabled? :feature/state-of-knowledge])
             @(re-frame/subscribe [:feature/enabled? :feature/boundaries-pill]))
    (let [state-of-knowledge-open? @(re-frame/subscribe [:sok/open?])
          valid-boundaries         @(re-frame/subscribe [:sok/valid-boundaries])
          active-boundary          @(re-frame/subscribe [:sok/active-boundary])
          open-pill                @(re-frame/subscribe [:ui/open-pill])]
      (when (and state-of-knowledge-open? active-boundary)
        [floating-boundaries-pill
         (merge
          valid-boundaries
          {:expanded?       (= open-pill "boundaries")
           :active-boundary active-boundary})]))))

(defn zones-pill
  "Shown while the State of Knowledge panel is open on an AMP boundary."
  []
  (when (and @(re-frame/subscribe [:feature/enabled? :feature/state-of-knowledge])
             @(re-frame/subscribe [:feature/enabled? :feature/zones-pill]))
    (let [state-of-knowledge-open? @(re-frame/subscribe [:sok/open?])
          valid-boundaries         @(re-frame/subscribe [:sok/valid-boundaries])
          active-boundary          @(re-frame/subscribe [:sok/active-boundary])
          open-pill                @(re-frame/subscribe [:ui/open-pill])]
      (when (and state-of-knowledge-open? (= (:id active-boundary) "amp"))
        [floating-zones-pill
         (merge
          valid-boundaries
          {:expanded? (= open-pill "zones")})]))))

(defn dynamic-pills
  "One pill per dynamic pill that has active layers."
  []
  (let [{dynamic-pills :filtered} @(re-frame/subscribe [:dynamic-pills])]
    (into [:<>]
          (for [{:keys [id] :as dp} dynamic-pills]
            ^{:key (str id)}
            [dynamic-pill dp]))))

(defn side-by-side-views-pills
  "One pill per active rich layer that offers side-by-side views."
  []
  (let [rich-layers-side-by-side-views @(re-frame/subscribe [:map/rich-layers-side-by-side-views])]
    (into [:<>]
          (for [{:keys [id] :as rich-layer} rich-layers-side-by-side-views]
            ^{:key (str id)}
            [side-by-side-views-pill rich-layer]))))

(defn floating-pills-slot
  "The floating-pills bar, populated from the deployment's [:layout :floating-pills]."
  [pills]
  (let [collapsed (:collapsed @(re-frame/subscribe [:ui/sidebar]))]
    (into [:div {:class (str "floating-pills" (when collapsed " collapsed"))}]
          (map (fn [k] [(components-registry/resolve-component k)]) pills))))

(defn layers-search-omnibar
  "Optionally takes the layers to search; defaults to all catalogue layers."
  [& [layers]]
  (let [categories @(re-frame/subscribe [:map/categories-map])
        open?      @(re-frame/subscribe [:layers-search-omnibar/open?])
        sorted-layers @(re-frame/subscribe [::msubs/sorted-layers])]
    [components/omnibar
     {:placeholder  "Search Layers..."
      :isOpen       open?
      :onClose      #(re-frame/dispatch [:layers-search-omnibar/close])
      :items        (or layers sorted-layers)
      :onItemSelect #(re-frame/dispatch [:map/add-layer-from-omnibar %])
      :keyfns
      {:id          :id
       :text        :name
       :breadcrumbs (fn [{:keys [category data_classification]}]
                      (map
                       #(or % "Ungrouped")
                       [(or
                         (:display_name (category categories))
                         (:name (category categories)))
                        data_classification]))
       :keywords    #(layer-search-keywords categories %)}}]))

(defn left-drawer-catalogue []
  (let [filtered-layers @(re-frame/subscribe [::msubs/filtered-layers])
        active-ids      @(re-frame/subscribe [::msubs/active-layer-ids])
        visible-ids     @(re-frame/subscribe [::msubs/visible-layer-ids])
        rich-layers-by-layer-id @(re-frame/subscribe [::msubs/rich-layers-by-layer-id])
        rich-layer-fn   #(get rich-layers-by-layer-id (:id %))
        loading-ids     @(re-frame/subscribe [::msubs/loading-layers])
        error-ids       @(re-frame/subscribe [::msubs/error-layers])
        expanded-ids    @(re-frame/subscribe [::msubs/expanded-layers])
        layer-opacities @(re-frame/subscribe [::msubs/layer-opacities])
        viewport-layers @(re-frame/subscribe [:map/layers.viewport])
        viewport-only? @(re-frame/subscribe [:map/viewport-only?])
        catalogue-layers (filterv #(or (not viewport-only?) ((set viewport-layers) %)) filtered-layers)]
    [:<>
     [layer-search-filter]
     [layer-catalogue :main catalogue-layers
      {:active-ids     active-ids
       :visible-ids    visible-ids
       :loading-fn     #(contains? loading-ids (:id %))
       :error-fn       #(contains? error-ids (:id %))
       :expanded-fn    #(contains? expanded-ids (:id %))
       :opacity-fn     #(get layer-opacities (:id %) 100)
       :rich-layer-fn  rich-layer-fn}]]))

(defn left-drawer-active-layers []
  (let [active-layers   @(re-frame/subscribe [:dbsubs.map/active-layers])
        visible-ids     @(re-frame/subscribe [::msubs/visible-layer-ids])
        rich-layers-by-layer-id @(re-frame/subscribe [::msubs/rich-layers-by-layer-id])
        rich-layer-fn   #(get rich-layers-by-layer-id (:id %))
        loading-ids     @(re-frame/subscribe [::msubs/loading-layers])
        error-ids       @(re-frame/subscribe [::msubs/error-layers])
        expanded-ids    @(re-frame/subscribe [::msubs/expanded-layers])
        layer-opacities @(re-frame/subscribe [::msubs/layer-opacities])]
    [active-layer-selection-list
     {:layers         active-layers
      :visible-ids    visible-ids
      :loading-fn     #(contains? loading-ids (:id %))
      :error-fn       #(contains? error-ids (:id %))
      :expanded-fn    #(contains? expanded-ids (:id %))
      :opacity-fn     #(get layer-opacities (:id %) 100)
      :rich-layer-fn  rich-layer-fn}]))


(defn- active-layers-tab-title []
  (let [active-layers @(re-frame/subscribe [:dbsubs.map/active-layers])]
    [:<> "Active Layers"
     (when (seq active-layers)
       [:div.notification-bubble (count active-layers)])]))

(defn- resolve-tab
  "A tab entry under [:layout :left-drawer :tabs] is either a tab-definition map,
   or a keyword naming a registered one: a bare keyword looks up :tab/<name>, a
   namespaced keyword is looked up as-is (so deployments can register their own)."
  [entry]
  (cond
    (map? entry)        entry
    (namespace entry)   (components-registry/resolve-component entry)
    :else               (components-registry/resolve-component (keyword "tab" (name entry)))))

(defn- drawer-tab
  "Hiccup for one Blueprint tab. Called as a function, not a component: Blueprint's
   Tabs only recognises Tab elements that are its direct children.

   Tab definition keys: :id, :title (a string, or a function returning hiccup; it
   is called here rather than mounted as a component so that Blueprint's tooltip
   wraps plain content in its hover target), :tooltip, :component (registry key of
   the panel), optional :class."
  [{:keys [id class title tooltip component]}]
  ^{:key id}
  [b/tab
   {:id    id
    :class class
    :title (reagent/as-element
            [b/tooltip {:content tooltip}
             (if (fn? title) (title) title)])
    :panel (reagent/as-element [(components-registry/resolve-component component)])}])

(defn left-drawer
  "Left drawer, configured by the deployment's [:layout :left-drawer]:
   - :tabs          ordered tab entries (see `resolve-tab`); nil for a single panel
   - :component     the single panel to show when there are no tabs
   - :collapsible?  default true; false keeps the drawer open with no close button
   - :close-button? default true; false hides the chevron in the header (TMA), the
                    menu control still toggles the drawer
   - :footer        registry keys of components rendered below the tabs (NHAT's
                    how-to-use banner)"
  [{:keys [tabs component collapsible? close-button? footer] :or {collapsible? true close-button? true}}]
  (let [open? (or (not collapsible?) @(re-frame/subscribe [:left-drawer/open?]))
        tab   @(re-frame/subscribe [:left-drawer/tab])
        logo @(re-frame/subscribe [:branding/logo])
        brand-url @(re-frame/subscribe [:branding/url])
        drawer-class @(re-frame/subscribe [:branding/drawer-class])]
    [components/drawer
     {:title
      [:<>
       [:div
        [:a {:href brand-url}
         [:img {:src (:src logo) :alt (:alt logo)}]]]
       (when (and collapsible? close-button?)
         [b/button
          {:icon     "double-chevron-left"
           :minimal  true
           :on-click #(re-frame/dispatch [:left-drawer/close])}])]
      :position    "left"
      :size        "368px"
      :isOpen      open?
      :onClose     #(when collapsible? (re-frame/dispatch [:left-drawer/close]))
      :className   (str "left-drawer " drawer-class)
      :isCloseButtonShown false
      :hasBackdrop false}
     (if (seq tabs)
       (into [b/tabs
              {:id              "left-drawer-tabs"
               :class           "left-drawer-tabs"
               :selected-tab-id tab
               :on-change       #(re-frame/dispatch [:left-drawer/tab %1])
               :render-active-tab-panel-only true}] ; doing this re-renders ellipsized text on tab switch, fixing ISA-359
             (map (comp drawer-tab resolve-tab) tabs))
       (when component
         [(components-registry/resolve-component component)]))
     (for [k footer]
       ^{:key k} [(components-registry/resolve-component k)])]))


(defn dynamic-pill-drawer
  "Right drawer showing a dynamic pill's linked page in an iframe."
  [{{:keys [dynamic-pill-id]} :params}]
  (let [{dynamic-pills :mapped} @(re-frame/subscribe [:dynamic-pills])
        {:keys [text icon url displayed-layers region-control displayed-rich-layer-filters active-layers-metadata] :as dynamic-pill} (get dynamic-pills dynamic-pill-id)
        url
        (when url
          (append-query-params
           url
           (merge
            {:region-type (:cql-property region-control)
             :layers      (map :layer_name displayed-layers)
             :filters     displayed-rich-layer-filters
             :metadata    active-layers-metadata}
            (when (seq (:value region-control))
              {:regions (if (= (:controller-type region-control) "multi-dropdown") (:value region-control) [(:value region-control)])}))))]
    [components/drawer
     {:title       [:<> [b/icon {:icon icon}] text]
      :position    "right"
      :size        "368px"
      :isOpen      true
      :onClose     #(re-frame/dispatch [:dynamic-pill/active dynamic-pill false])
      :className   "dynamic-pill-drawer"
      :hasBackdrop false}
     (when (and (seq displayed-layers) url) [:iframe {:src url}])]))

(defmulti right-drawer
  "Hard-coded right drawer dispatch. Still used by deployments that have not moved
   to the config-driven layout; see `right-drawer-slot` for the replacement."
  :type)

(defmethod right-drawer :state-of-knowledge []
  [state-of-knowledge])

(defmethod right-drawer :story-map []
  [featured-map-drawer])

(defmethod right-drawer :dynamic-pill [sidebar]
  [dynamic-pill-drawer sidebar])

(defmethod right-drawer :default []
  nil)

(defn right-drawer-slot
  "Right drawer from the deployment's [:layout :right-drawer], a map of sidebar
   type to the registry key of the component that renders it. The component is
   passed the sidebar map ({:type ... :params ...})."
  [slots]
  (let [{:keys [type] :as sidebar} @(re-frame/subscribe [:ui/right-sidebar])]
    (when type
      (if-let [component-key (get slots type)]
        [(components-registry/resolve-component component-key) sidebar]
        (js/console.warn "No [:layout :right-drawer] entry for sidebar type" (str type))))))

(defn layer-preview [_preview-layer-url]
  (let [previous-url (reagent/atom nil) ; keeps track of previous url for the purposes of tracking its changes
        error? (reagent/atom false)]    ; keeps track of if previous url had an error in displaying
    (fn [preview-layer-url]
      (when (not= preview-layer-url @previous-url) ; if the preview layer has changed, then:
        (reset! error? false)                      ; - reset errors we're keeping track of (we need to check if the new image has errors in displaying)
        (reset! previous-url preview-layer-url))   ; - set the "previous url" we're keeping track of to the new url
      (when preview-layer-url
        [:div.layer-preview
         (if @error?
           [:div "No layer preview available"]
           [:img
            {:src preview-layer-url
             :onError #(reset! error? true)}])])))) ; if there's an error in displaying the image, then we keep track of it so we can instead display an error message

(defn map-legends
  "Pinned map legends panel.

   Only displays if pinned legends setting is enabled.
   Can be scaled up and down via scale control buttons in the panel.

   Has resize observer and extra code to have scroll up/down buttons (client req)
   that only appear when the legends panel reaches its maximum size.

   Args:
   * `legends: *vec[:map/legend]`: Ref to legends to display in the panel. Passing a 
     ref and deferencing it in this component allows us to configure what legends are
     displayed in the panel while also avoiding unnecessary re-renders of the parent
     component.
   * `position: #{:left :right}`: Where to position the panel. Defaults to `:left`."
  [{:keys [_legends _position] :as _props}]
  (let [legends-ref (reagent/atom nil)
        scrollable? (reagent/atom false)
        measure!    (fn [& _]
                      (when-let [el @legends-ref]
                        (reset! scrollable? (> (.-scrollHeight el) (.-clientHeight el)))))
        ;; Watch the scroll container (its height changes with the window/plot)
        ;; and each legend (their heights change with the scale, and as legend
        ;; images load) so we know when there's anything to scroll to.
        observer    (js/ResizeObserver. measure!)
        observe!    (fn [& _]
                      (.disconnect observer)
                      (when-let [el @legends-ref]
                        (.observe observer el)
                        (doseq [child (array-seq (.-children el))]
                          (.observe observer child))))
        scroll-by   (fn [amount]
                      (when-let [el @legends-ref]
                        (.scrollBy el #js {:top amount :behavior "smooth"})))
        set-scale-fn #(re-frame/dispatch [:ui/pinned-legends-scale %])]
    (reagent/create-class
     {:component-did-mount    observe!
      :component-did-update   observe!
      :component-will-unmount (fn [_] (.disconnect observer))
      :reagent-render
      (fn [{:keys [legends position]
            :or {position :left}}]
        (let [pinned-legends? @(re-frame/subscribe [:ui/pinned-legends?])
              scale           @(re-frame/subscribe [:ui/pinned-legends-scale]) ; Should this sub be paired with :ui/pinned-legends?, so fewer sub calls?
              legends         @legends
              inc-scale-fn    #(set-scale-fn (+ scale 0.1))
              dec-scale-fn    #(set-scale-fn (- scale 0.1))]
          (when (and pinned-legends? (seq legends))
            [:div.map-legends-panel
             ; Scale is CSS var, consumed by legend elements lower to affect their scale in
             ; styling. Works beautifully. Much better than "transform: scale", because it
             ; affects element size in DOM.
             {:style {"--legend-scale" scale}
              :class (str "map-legends-panel map-legends-panel-" (name position))}
             (when @scrollable?
               [b/button
                {:class    "legend-scroll-button"
                 :icon     "chevron-up"
                 :minimal  true
                 :fill     true
                 :on-click #(scroll-by -200)}])
             [:div.map-legends
              {:ref #(reset! legends-ref %)}
              (for [{:keys [layer-id layer-name] :as legend} legends
                    :when legend]
                ^{:key (str layer-id)}
                [:div.pinned-legend
                 [:h2 layer-name]
                 [legend-display legend]])]
             [:div.scale-controls
              [b/button
               {:icon     "plus"
                :minimal  true
                :on-click inc-scale-fn}]
              [b/button
               {:icon     "minus"
                :minimal  true
                :on-click dec-scale-fn}]
              ; Scale is a float, and repeated increments accumulate floating
              ; point error, so round before displaying.
              [:span.scale-percentage (gstring/format "%d%%" (js/Math.round (* scale 100)))]]
             (when @scrollable?
               [b/button
                {:class    "legend-scroll-button"
                 :icon     "chevron-down"
                 :minimal  true
                 :fill     true
                 :on-click #(scroll-by 200)}])])))})))


(defn pinned-legends
  "Both pinned-legend panels (main layers on the left, side-by-side views on the
   right). Each panel hides itself unless pinned legends are enabled."
  []
  (let [legends              (re-frame/subscribe [:map.layer/visible-layers-legends])
        side-by-side-legends (re-frame/subscribe [:map.layer/visible-side-by-side-layers-legends])]
    (fn []
      [:<>
       [map-legends {:legends legends}]
       [map-legends {:legends side-by-side-legends :position :right}]])))

(def hotkey-definitions
  "Keyboard shortcuts by id. A deployment lists the ids it wants under
   [:layout :hotkeys], optionally as {:id ... :label ...} to relabel one."
  {:zoom-in   {:label "Zoom In"                   :combo "plus"      :event [:map/zoom-in]}
   ;; Blueprint parses "plus" as shift+=, so NHAT also accepts a bare "=", hidden so
   ;; the shortcuts dialog doesn't list Zoom In twice; and numpad + has no Blueprint
   ;; combo string at all, so it is a plain document listener.
   :zoom-in-equals {:label "Zoom In"              :combo "="         :event [:map/zoom-in] :hidden true}
   :zoom-in-numpad {:listener :numpad-plus}
   :zoom-out  {:label "Zoom Out"                  :combo "-"         :event [:map/zoom-out]}
   :pan-up    {:label "Pan Up"                    :combo "up"        :event [:map/pan-direction :up]}
   :pan-down  {:label "Pan Down"                  :combo "down"      :event [:map/pan-direction :down]}
   :pan-left  {:label "Pan Left"                  :combo "left"      :event [:map/pan-direction :left]}
   :pan-right {:label "Pan Right"                 :combo "right"     :event [:map/pan-direction :right]}
   :plot      {:label "Toggle Transect Panel"     :combo "p"         :event [:transect.plot/toggle-visibility]}
   :drawer    {:label "Toggle Left Drawer"        :combo "a"         :event [:left-drawer/toggle]}
   :transect  {:label "Start/Clear Transect"      :combo "t"         :event [:transect.draw/toggle]}
   :region    {:label "Start/Clear Region Select" :combo "r"         :event [:map.layer.selection/toggle]}
   :cancel    {:label "Cancel"                    :combo "esc"       :event [:ui.drawing/cancel]}
   :search    {:label "Layer Power Search"        :combo "s"         :event [:layers-search-omnibar/toggle]}
   :reset     {:label "Reset"                     :combo "shift + r" :event [:re-boot]}
   :share     {:label "Create Shareable URL"      :combo "c"         :event [:create-save-state]}
   :help      {:label "Show Help Overlay"         :combo "h"         :event [:help-layer/toggle]}})

(def default-hotkeys
  "Seamap Australia's shortcut set, used when a deployment's layout has no :hotkeys."
  [:zoom-in :zoom-out :pan-up :pan-down :pan-left :pan-right
   :plot :drawer :transect :region :cancel :search :reset :share :help])

(defn- text-input-target?
  "Mirrors Blueprint's useHotkeys check, so document-listener hotkeys don't fire
   while typing."
  [e]
  (let [editable (some-> e .-target (.closest "input, textarea, [contenteditable=true]"))]
    (and editable
         (not (#{"checkbox" "radio"} (.-type editable)))
         (not (.-readOnly editable)))))

(def hotkey-listeners
  "Document keydown listeners for keys Blueprint cannot express."
  {:numpad-plus (fn [e]
                  (when (and (= (.-code e) "NumpadAdd")
                             (not (or (.-ctrlKey e) (.-altKey e) (.-metaKey e)))
                             (not (text-input-target? e)))
                    (re-frame/dispatch [:map/zoom-in])))})

(defn- hotkey-entry [entry] (if (map? entry) entry {:id entry}))

(defn build-hotkeys
  "Blueprint hotkey configs for the given entries (ids or {:id :label} maps);
   entries that are document listeners are left to `install-hotkey-listeners!`.
   See note on `use-hotkeys' for rationale invoking `clj->js' here."
  [entries]
  (clj->js
   (for [entry entries
         :let [{:keys [id label]} (hotkey-entry entry)
               {:keys [combo event hidden listener] default-label :label} (get hotkey-definitions id)]
         :when (not listener)]
     (do
       (when-not combo (js/console.error "Unknown hotkey id" (str id)))
       (cond-> {:label     (or label default-label)
                :combo     combo
                :global    true
                :group     "Keyboard Shortcuts"
                :onKeyDown #(re-frame/dispatch event)}
         hidden (assoc :hidden true))))))

(defn install-hotkey-listeners!
  "Add the document listeners for the listener-type hotkeys among `entries`;
   returns a function that removes them (for use-effect)."
  [entries]
  (let [fns (doall (for [entry entries
                         :let [{:keys [listener]} (get hotkey-definitions (:id (hotkey-entry entry)))]
                         :when listener]
                     (get hotkey-listeners listener)))]
    (doseq [f fns] (js/document.addEventListener "keydown" f))
    (fn [] (doseq [f fns] (js/document.removeEventListener "keydown" f)))))

(def hotkeys-combos
  "Seamap Australia's hotkeys, for deployments still on their own layout."
  (build-hotkeys default-hotkeys))

(def default-helper-overlay
  "Help-overlay annotations for Seamap Australia, used when a deployment's layout
   has no :helper-overlay. Entries whose element is not on the page are skipped."
  ;; TODO: Update helper-overlay for new Seamap version (or remove?)
  [{:selector       ".SelectionListItem:first-child .layer-card .layer-header"
    :helperPosition "bottom"
    :helperText     "Toggle layer visibility, view info and metadata, show legend, adjust transparency, choose from download options (habitat data)"
    :padding        0}
   {:id "state-of-knowledge-pill"
    :helperText "Select a management region to view summaries of the current state of research knowledge for the area"}
   {:selector       ".leaflet-control-layers-toggle"
    :helperText     "Select from available basemaps"
    :helperPosition "left"}
   {:id "layer-search" :helperText "Freetext search for a specific layer by name or keywords"}
   {:id "settings-button" :helperText "Select from user-configurable settings"}
   {:id "print-control" :helperText "Export current map view as an image"}
   {:id "omnisearch-control" :helperText "Search all available layers in catalogue"}
   {:id "transect-control" :helperText "Draw a transect (habitat data) or take a measurement"}
   {:id "select-control" :helperText "Select a region for download"}
   {:id "share-control" :helperText "Create a shareable URL for current map view"}
   {:id "reset-control" :helperText "Reset the application back to its initial state"}
   {:id "shortcuts-control" :helperText "View keyboard shortcuts"}
   {:id "overlay-control" :helperText "You are here!"}
   {:selector       ".bp3-tab-panel.catalogue>.bp3-tabs>.bp3-tab-list"
    :helperText     "Filter layers by category or responsible organisation"
    :helperPosition "bottom"
    :padding        0}
   {:id "plot-footer"
    :helperText "Draw a transect to show a depth profile of habitat data"
    :helperPosition "top"}])

(defn layers-control
  "Leaflet layer selection control component.
   Replicates Leaflet's Control.Layers functionality for base layer selection.
   See: https://leafletjs.com/reference.html#control-layers
   
   Has the same DOM structure as Leaflet's Control.Layers"
  []
  (let [expanded? (reagent/atom false)]
    (fn []
      (let [{:keys [grouped-base-layers active-base-layer enabled-base-layer-fn]} @(re-frame/subscribe [:map/base-layers])]
        [:div.leaflet-control-layers.leaflet-control
         {:class (when @expanded? "leaflet-control-layers-expanded")
          :aria-haspopup "true"
          :on-mouse-enter #(reset! expanded? true)
          :on-mouse-leave #(reset! expanded? false)}
         [:a.leaflet-control-layers-toggle]
         [:section.leaflet-control-layers-list
          [:div.leaflet-control-layers-base
           (map
            (fn [{:keys [id name] :as grouped-base-layer}]
              ^{:key id}
              [:label
               {:disabled true}
               [:span
                [:input.leaflet-control-layers-selector
                 {:type      "radio"
                  :disabled  (not (enabled-base-layer-fn grouped-base-layer)) ; Disables the layer if not valid (i.e. beyond layer's max zoom level)
                  :on-click  #(re-frame/dispatch [:map/base-layer-changed name])
                  :checked   (= grouped-base-layer active-base-layer)
                  :read-only true}]
                [:span
                 {:style (when (not (enabled-base-layer-fn grouped-base-layer)) {:color "#ccc"})} ; If the option is disabled, then show the label as disabled too
                 name]]])
            grouped-base-layers)]]]))))


(defn- render-slot
  "Render each registry key in `component-keys` as a component."
  [component-keys]
  (into [:<>] (map (fn [k] [(components-registry/resolve-component k)]) component-keys)))

(defn restricted-link-dialogue
  "Non-blocking prompt shown when an unauthenticated user opens a shared link
   whose persona or active layers require sign-in."
  []
  (let [pending @(re-frame/subscribe [:personas/pending-restricted-link])]
    (when pending
      [b/dialogue
       {:title    "Sign in to view restricted content"
        :is-open  true
        :on-close #(re-frame/dispatch [:personas/dismiss-restricted-link])}
       [:div.bp3-dialog-body
        [:p "This shared map includes a restricted persona or layers. Sign in to view them, or continue with public layers only."]]
       [:div.bp3-dialog-footer
        [:div.bp3-dialog-footer-actions
         [b/button
          {:text     "Continue with public layers"
           :on-click #(re-frame/dispatch [:personas/dismiss-restricted-link])}]
         [b/button
          {:text     "Sign in"
           :intent   b/INTENT-PRIMARY
           :icon     "log-in"
           :on-click #(re-frame/dispatch [:personas/sign-in-for-link])}]]]])))

(defn persona-account-control
  "Top-right Persona & Account popover control. Renders when `:feature/personas`
   or `:feature/authentication` is enabled and at least one persona or OIDC is active."
  []
  (let [has-personas?  @(re-frame/subscribe [:feature/enabled? :feature/personas])
        has-auth?      @(re-frame/subscribe [:feature/enabled? :feature/authentication])
        personas       (when has-personas? @(re-frame/subscribe [:personas/list]))
        active-persona (when has-personas? @(re-frame/subscribe [:personas/active]))
        switching?     (when has-personas? @(re-frame/subscribe [:personas/switching?]))
        auth-enabled?  (when has-auth? @(re-frame/subscribe [:auth/enabled?]))
        user           (when has-auth? @(re-frame/subscribe [:auth/user]))
        signed-in?     (boolean (:access-token user))]
    (when (or (and has-personas? (seq personas))
              (and has-auth? auth-enabled?))
      [:div.leaflet-control.control-block.persona-account-control
       [b/popover
        {:position b/BOTTOM
         :content
         (reagent/as-element
          [b/menu
           (when (and has-personas? (seq personas))
             [:<>
              [:li.bp3-menu-header [:h6.bp3-heading "Personas"]]
              (for [{:keys [slug name description is_public]} personas
                    :let [selected? (= slug (:slug active-persona))]]
                ^{:key slug}
                [b/menu-item
                 {:text     name
                  :icon     (if selected? "tick" "user")
                  :active   selected?
                  :label    (when-not is_public "Auth")
                  :title    description
                  :on-click #(when-not selected?
                               (re-frame/dispatch [:personas/switch slug]))}])
              (when active-persona
                [b/menu-item
                 {:text     "Reset to default"
                  :icon     "reset"
                  :on-click #(re-frame/dispatch [:re-boot])}])])
           (when (and has-auth? auth-enabled?)
             [:<>
              (when (and has-personas? (seq personas))
                [:li.bp3-menu-divider])
              (if signed-in?
                [:<>
                 [:li.bp3-menu-header [:h6.bp3-heading (or (:name user) (:username user) "Signed in")]]
                 [b/menu-item
                  {:text     "Sign out"
                   :icon     "log-out"
                   :on-click #(re-frame/dispatch [:auth/sign-out])}]]
                [b/menu-item
                 {:text     "Sign in"
                  :icon     "log-in"
                  :intent   b/INTENT-PRIMARY
                  :on-click #(re-frame/dispatch [:auth/sign-in])}])])])}
        [b/button
         {:icon    (cond
                     switching? "refresh"
                     signed-in? "user"
                     :else      "people")
          :text    (or (:name active-persona)
                       (when signed-in? (or (:username user) "Account"))
                       (when (and has-personas? (seq personas)) "Default view")
                       "Sign in")
          :loading (boolean switching?)
          :small   true}]]])))

(defn layout-app []
  (let [layout             @(re-frame/subscribe [:layout/config])
        hotkey-config      (:hotkeys layout)
        ;; Memoised on the config value: a fresh hotkeys array every render would
        ;; make Blueprint's useHotkeys re-register and re-render in a loop.
        hot-keys           (use-memo (fn [] (build-hotkeys (or hotkey-config default-hotkeys))) #js [hotkey-config])
        ;; We don't need the results of this, just need to ensure it's called!
        _ #_{:keys [handle-keydown handle-keyup]} (use-hotkeys hot-keys)
        _ (use-effect (fn [] (install-hotkey-listeners! (or hotkey-config default-hotkeys))) #js [hotkey-config])
        is-printing?       @(re-frame/subscribe [:map.print/is-printing?])
        catalogue-open?    @(re-frame/subscribe [:left-drawer/open?])
        plot-open?         @(re-frame/subscribe [:transect.plot/show?])
        right-drawer-open? (seq @(re-frame/subscribe [:ui/right-sidebar]))
        loading?           @(re-frame/subscribe [:app/loading?])

        ;; Configuration-driven layout (Phase 4)
        css-class          @(re-frame/subscribe [:branding/css-class])
        has-settings?      @(re-frame/subscribe [:feature/enabled? :feature/settings])
        has-outage?        @(re-frame/subscribe [:feature/enabled? :feature/outage-message])
        has-layer-preview? @(re-frame/subscribe [:feature/enabled? :feature/layer-preview])
        has-personas?      @(re-frame/subscribe [:feature/enabled? :feature/personas])]
    [:div#main-wrapper
     {:class (str css-class
                  (when catalogue-open? " catalogue-open")
                  (when right-drawer-open? " right-drawer-open")
                  (when loading? " loading")
                  (when plot-open? " plot-open")
                  (when is-printing? " map-printing"))}
     [:div#content-wrapper
      [(components-registry/resolve-component (or (:map layout) :map/single))]
      [render-slot (:footer layout)]
      [render-slot (:map-overlays layout)]]
     
     (into [helper-overlay] (or (:helper-overlay layout) default-helper-overlay))
     [welcome-dialogue]
     (when has-personas?
       [restricted-link-dialogue])
     (when has-outage?
       [outage-message-dialogue])
     (when has-settings?
       [settings-overlay])
     [info-card]
     [download-component]
     [loading-display]
     [left-drawer (:left-drawer layout)]
     [right-drawer-slot (:right-drawer layout)]
     (if-let [layers-sub (get-in layout [:omnisearch :layers-sub])]
       [layers-search-omnibar @(re-frame/subscribe layers-sub)]
       [layers-search-omnibar])
     [controls-slot (:controls layout)]
     (when (seq (:floating-pills layout))
       [floating-pills-slot (:floating-pills layout)])
     (when has-layer-preview?
       [layer-preview @(re-frame/subscribe [:ui/preview-layer-url])])]))

;;; =============================================================================
;;; Component Registration (Phase 4: Populate component registry)
;;; =============================================================================

;; Register components from this namespace into the component registry
;; This happens once when the namespace loads, avoiding circular dependencies
(components-registry/register-components!
 {;; The map itself: one map, or two side by side behind :feature/side-by-side-maps
  ;; (deployments may register alternatives)
  :map/single               map-component

  ;; Footer (below the map)
  :footer/plot              plot-component

  ;; Map overlays (over the map, not Leaflet controls)
  :overlay/pinned-legends   pinned-legends

  ;; Left drawer tab definitions (see `resolve-tab`) and their panels
  :tab/catalogue            {:id "catalogue" :class "catalogue" :title "Catalogue"
                             :tooltip "All available map layers" :component :drawer/catalogue}
  :tab/active-layers        {:id "active-layers" :title active-layers-tab-title
                             :tooltip "Currently active layers" :component :drawer/active-layers}
  :tab/featured-maps        {:id "featured-maps" :title "Featured Maps"
                             :tooltip "Guided walkthrough of featured maps" :component :drawer/featured-maps}
  :drawer/catalogue         left-drawer-catalogue
  :drawer/active-layers     left-drawer-active-layers
  :drawer/featured-maps     featured-maps

  ;; Right drawer panels (receive the sidebar map)
  :sok/panel                state-of-knowledge
  :featured-map/drawer      featured-map-drawer
  :dynamic-pill/drawer      dynamic-pill-drawer

  ;; Map controls; a vector of these in config is a control-block
  :control/menu             menu-button
  :control/menu-chevron     menu-chevron-button
  :control/autosave         autosave-control
  :control/settings         settings-button
  :control/zoom             zoom-control
  :control/zoom-basic       zoom-basic-control
  :control/print            print-control
  :control/omnisearch       omnisearch-control
  :control/transect         transect-control
  :control/region           region-control
  :control/region-basic     region-basic-control
  :control/data-in-region   data-in-region-control
  :control/share            share-control
  :control/reset            reset-control
  :control/shortcuts        shortcuts-control
  :control/help             help-control
  :control/layers           layers-control
  :control/persona-account  persona-account-control

  ;; Floating pills
  :pill/state-of-knowledge  state-of-knowledge-pill
  :pill/boundaries          boundaries-pill
  :pill/zones               zones-pill
  :pill/dynamic             dynamic-pills
  :pill/side-by-side-views  side-by-side-views-pills

  ;; Overlays
  :overlay/welcome          welcome-dialogue
  :welcome-footer/seamap-australia seamap-australia-welcome-footer
  :overlay/outage           outage-message-dialogue
  :overlay/settings         settings-overlay
  :overlay/info-card        info-card
  :overlay/loading          loading-display
  :overlay/helper           helper-overlay
  :overlay/layer-preview    layer-preview
  :overlay/omnibar          layers-search-omnibar})
