;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.db)

(def default-db
  {:initialised     false               ; Flag to prevent early updates
   :map             {:center          [-27.819644755 132.133333]
                     :initial-bounds? true
                     :size            {}
                     :zoom            4
                     :crs             :epsg-3857     ; Default CRS (can be overridden by deployment config)
                     :zoom-cutover    10
                     :bounds          {}
                     :categories      []
                     :layers          []
                     ;; Given we have to find by name, there's an argument for making this a map of name->layer - UPDATE: possibly changed with basemap layer grouping feature
                     :base-layers     []
                     :base-layer-groups []
                     :grouped-base-layers []
                     :active-base-layer nil
                     :organisations   []
                     :active-layers   []
                     :hidden-layers   #{}
                     :preview-layer   nil
                     :viewport-only?  false
                     :keyed-layers    {}
                     :rich-layers     {:rich-layers  []
                                       :states       {}
                                       :async-datas  {}
                                       :layer-lookup {}}
                     :legends         {}
                     :controls        {:transect false
                                       :download nil}}
   ;; Feature-specific state (e.g. :state-of-knowledge) is supplied by the
   ;; deployment config's :initial-state, applied in imas-seamap.events/apply-deployment-config.
   :site-configuration nil
   :story-maps      {:featured-maps []
                     :featured-map  nil
                     :open?         false}
   :layer-state     {:loading-state {}
                     :tile-count    {}
                     :error-count   {}
                     :legend-shown  #{}
                     :opacity       {}}
   :filters         {:layers       ""
                     :other-layers ""}
   :transect        {:query      nil
                     :show?      false
                     :habitat    nil
                     :bathymetry nil}
   :region-stats    {:habitat-layer nil}
   :habitat-colours {}
   :habitat-titles  {}
   :display         {:mouse-pos             {}
                     :help-overlay          false
                     :welcome-overlay       false
                     :settings-overlay      false
                     :pinned-legends?       false
                     :pinned-legends-scale 1 ; initial scale of the pinned legends
                     :left-drawer           true
                     :left-drawer-tab       "catalogue"
                     :layers-search-omnibar false
                     :catalogue             {:main {:tab      "cat"
                                                    :expanded #{}}}
                     :sidebar               {:collapsed false
                                             :selected  "tab-activelayers"}
                     :right-sidebars        []
                     :open-pill             nil
                     :outage-message-open?  false
                     :side-by-side          {:active? false :split-ratio 50}
                     :split-layer-range-value nil
                     :split-layer-container-x nil
                     :timeseries-current-time nil}
   :dynamic-pills {:dynamic-pills []
                   :states        {}
                   :async-datas   {}}
   :autosave?       false
   :auth            {:config    nil
                     :user      nil
                     :ready?    false
                     :error     nil
                     :renewing? false}
   :personas        {:list                    []
                     :active-slug             nil
                     :loaded?                 false
                     :pending-restricted-link nil}
   :boot            {:loaded-features #{}}
   :config          {:url-paths {:site-configuration    "siteconfiguration/"
                                 :auth-config           "auth/config/"
                                 :personas              "personas/"
                                 :check-restricted-layers "layers/check-restricted/"
                                 :layer                 "layers/"
                                 :base-layer            "baselayers/"
                                 :base-layer-group      "baselayergroups/"
                                 :organisation          "organisations/"
                                 :classification        "classifications/"
                                 :region-stats          "habitat/regions/"
                                 :descriptor            "descriptors/"
                                 :save-state            "savestates"
                                 :category              "categories/"
                                 :keyed-layers          "keyedlayers/"
                                 :rich-layers           "richlayers/"
                                 :region-reports        "regionreports/"
                                 :dynamic-pills         "dynamicpills/"
                                 :layer-legend          "layerlegend/"
                                 :amp-boundaries        "habitat/ampboundaries"
                                 :imcra-boundaries      "habitat/imcraboundaries"
                                 :meow-boundaries       "habitat/meowboundaries"
                                 :habitat-statistics    "habitat/habitatstatistics"
                                 :bathymetry-statistics "habitat/bathymetrystatistics"
                                 :habitat-observations  "habitat/habitatobservations"
                                 :cql-filter-values     "habitat/cqlfiltervalues"
                                 :dynamic-pill-region-control-values "habitat/dynamicpillregioncontrolvalues"
                                 :layer-previews        "layer_previews/"
                                 :story-maps            "wp-json/wp/v2/story_map?acf_format=standard"
                                 :region-report-pages   "region-reports/"}
                     :urls      nil
                     :url-base {:api-url-base       "http://localhost:8000/api/"
                                :media-url-base     "http://localhost:8000/media/"
                                :wordpress-url-base "http://localhost:8888/"
                                :img-url-base       "/img/"}}})
