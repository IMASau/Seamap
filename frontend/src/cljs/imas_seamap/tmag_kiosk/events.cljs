;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.tmag-kiosk.events
  (:require [clojure.string :as string]
            [ajax.core :as ajax]
            [imas-seamap.db :as db]
            [imas-seamap.map.events :as mevents]
            [imas-seamap.map.utils :as map-utils]
            [imas-seamap.utils :refer [merge-in ajax-loaded-info append-params-from-map decode-html-entities parse-state ids->layers]]
            #_[debux.cs.core :refer [dbg] :include-macros true]))

(defn- boot-flow []
  {:first-dispatch [:ui/show-loading]
   :rules
   [{:when :seen? :events :ui/show-loading :dispatch [:construct-urls]}
    {:when :seen? :events :construct-urls :dispatch [:initialise-layers]}
    {:when :seen-all-of? :events [:map/update-base-layers
                                  :map/update-base-layer-groups]
     :dispatch [:map/update-grouped-base-layers]}
    {:when :seen-all-of? :events [:map/update-layers
                                  :map/update-keyed-layers
                                  :map/update-rich-layers]
     :dispatch-n [[:map/join-keyed-layers]
                  [:map/join-rich-layers]]}
    {:when :seen-all-of? :events [:map/update-grouped-base-layers
                                  :map/update-layers
                                  :map/update-organisations
                                  :map/update-classifications
                                  :map/update-descriptors
                                  :map/update-categories
                                  :map/update-keyed-layers
                                  :update-dynamic-pills
                                  :map/join-keyed-layers
                                  :map/join-rich-layers]
     :dispatch-n [[:map/initialise-display]
                  [:transect/maybe-query]]}
    {:when :seen? :events :ui/hide-loading :halt? true}
    {:when :seen-any-of? :events [:ajax/default-err-handler] :dispatch [:loading-failed] :halt? true}]})

(defn- boot-flow-hash-state [hash-code]
  {:first-dispatch [:ui/show-loading]
   :rules
   [{:when :seen? :events :ui/show-loading :dispatch [:construct-urls]}
    {:when :seen? :events :construct-urls :dispatch [:load-hash-state hash-code]}
    {:when :seen? :events :load-hash-state :dispatch [:initialise-layers]}
    {:when :seen-all-of? :events [:map/update-base-layers
                                  :map/update-base-layer-groups]
     :dispatch [:map/update-grouped-base-layers]}
    {:when :seen-all-of? :events [:map/update-layers
                                  :map/update-keyed-layers
                                  :map/update-rich-layers]
     :dispatch-n [[:map/join-keyed-layers]
                  [:map/join-rich-layers]]}
    {:when :seen-all-of? :events [:map/update-grouped-base-layers
                                  :map/update-layers
                                  :map/update-organisations
                                  :map/update-classifications
                                  :map/update-descriptors
                                  :map/update-categories
                                  :map/update-keyed-layers
                                  :update-dynamic-pills
                                  :map/join-keyed-layers
                                  :map/join-rich-layers]
     :dispatch-n [[:map/initialise-display]
                  [:transect/maybe-query]]}
    {:when :seen? :events :ui/hide-loading :halt? true}
    {:when :seen-any-of? :events [:ajax/default-err-handler] :dispatch [:loading-failed] :halt? true}]})

(defn- boot-flow-save-state [shortcode]
  {:first-dispatch [:ui/show-loading]
   :rules
   [{:when :seen? :events :ui/show-loading :dispatch [:construct-urls]}
    {:when :seen? :events :construct-urls :dispatch [:get-save-state shortcode [:load-hash-state]]}
    {:when :seen? :events :load-hash-state :dispatch [:initialise-layers]}
    {:when :seen-all-of? :events [:map/update-base-layers
                                  :map/update-base-layer-groups]
     :dispatch [:map/update-grouped-base-layers]}
    {:when :seen-all-of? :events [:map/update-layers
                                  :map/update-keyed-layers
                                  :map/update-rich-layers]
     :dispatch-n [[:map/join-keyed-layers]
                  [:map/join-rich-layers]]}
    {:when :seen-all-of? :events [:map/update-grouped-base-layers
                                  :map/update-layers
                                  :map/update-organisations
                                  :map/update-classifications
                                  :map/update-descriptors
                                  :map/update-categories
                                  :map/update-keyed-layers
                                  :update-dynamic-pills
                                  :map/join-keyed-layers
                                  :map/join-rich-layers]
     :dispatch-n [[:map/initialise-display]
                  [:transect/maybe-query]]}
    {:when :seen? :events :ui/hide-loading :halt? true}
    {:when :seen-any-of? :events [:ajax/default-err-handler] :dispatch [:loading-failed] :halt? true}]})

(defn one-column?
  "Whether the story list is one column of cards, the story card's width:
  for four stories or fewer. Otherwise it's two, twice as wide."
  [stories]
  (<= (count stories) 4))

;; The home view, where the kiosk starts and returns to, for a one-column story
;; list. Configurable without a rebuild: Seamap's site configuration (Django
;; admin), keyword `kiosk-home-view`, value JSON such as
;; {"lat": -45.409, "lon": 154.831, "zoom": 7.25}, the map's centre and zoom.
;; Read when the page loads (and the site configuration's response is cached
;; for 15 minutes by the backend). Missing or invalid, it's this default:
;; Tasmania, the marine parks around it and the inset of Macquarie Island's
;; (south-east of Tasmania in the home layer, TMAG:HOME_AMP_boundaries), 141.8
;; to 159.4 E and 39 to 50.6 S, fitted with a margin into the map left of the
;; story list and above the bezel, on the table's 3840x2160 screen.
(def default-home-view {:center [-45.409 154.831] :zoom 7.25})

(def home-view-keyword :kiosk-home-view)

;; The list is twice as wide for five stories or more (`one-column?`), so that
;; view's centre is further east, by half the extra width: 3.885 degrees of
;; longitude at zoom 7.25 on the table's screen, halving with each zoom level.
(defn- two-column-view [{:keys [center zoom]}]
  (let [[lat lon] center]
    {:center [lat (+ lon (* 3.885 (js/Math.pow 2 (- 7.25 zoom))))] :zoom zoom}))

(defn configured-home-view
  "The home view from the site configuration (see `default-home-view`), or nil
  if it's missing or invalid."
  [site-configuration]
  (when-let [value (get site-configuration home-view-keyword)]
    (let [{:keys [lat lon zoom]} (try (js->clj (js/JSON.parse value) :keywordize-keys true)
                                      (catch :default _ nil))]
      (if (and (number? lat) (<= -90 lat 90) (number? lon) (number? zoom) (<= 0 zoom 20))
        {:center [lat lon] :zoom zoom}
        (js/console.warn "Site configuration kiosk-home-view isn't {\"lat\", \"lon\", \"zoom\"}; using the default:" value)))))

(defn- home-view [db]
  (let [view (or (configured-home-view (:site-configuration db)) default-home-view)]
    (if (one-column? (get-in db [:kiosk :stories])) view (two-column-view view))))

(defn update-site-configuration
  "Seamap's. If it moves the home view, the map moves there at once, unless
  it's away from home (a story, a feature, the tour), where it'll come back
  to the new view."
  [{:keys [db]} [_ site-configuration]]
  (let [before (home-view db)
        db     (assoc db :site-configuration site-configuration)
        after  (home-view db)
        home?  (not (or (get-in db [:kiosk :story-id]) (get-in db [:kiosk :tour])
                        (get-in db [:kiosk :feature-html]) (get-in db [:kiosk :bookmark])))]
    (cond-> {:db db}
      (and (not= before after) home?)
      (assoc :dispatch [:map/update-map-view (assoc after :instant? true)])

      (and (not= before after) (get-in db [:map :leaflet-map]))
      (assoc :kiosk.map/limits {:leaflet-map (get-in db [:map :leaflet-map]) :to after}))))

;; Where a visitor can take the map, the same at every view (see
;; `imas-seamap.tmag-kiosk.map.limits`): the marine parks around Tasmania and
;; the inset of Macquarie Island's (to 159.4 E and 50.5 S; see
;; `default-home-view`),
;; with a margin. A step at the real Macquarie Island, outside them, stretches
;; them while it's shown.
(def kiosk-limits {:bounds {:west 140.5 :south -51.5 :east 160.5 :north -37.5}})

;; The last zoom at which a tile basemap has tiles, for those that stop short
;; of Leaflet's 18 around Tasmania (keyed by a pattern in the URL). Past it,
;; its last tiles are scaled up. World Ocean Base serves a "Map data not yet
;; available" tile from zoom 14. Not the catalogue's `max_zoom`: in Seamap,
;; and so in the kiosk too, that switches to another basemap past it.
(def native-max-zooms [[#"/World_Ocean_Base/" 13]])

(defn update-base-layers
  "Seamap's, with each base layer's `:max_native_zoom` (see `native-max-zooms`)
  where it has one."
  [db event]
  (update-in (mevents/update-base-layers db event) [:map :base-layers]
             (partial mapv (fn [{:keys [server_url] :as layer}]
                             (if-let [[_ z] (first (filter #(re-find (first %) (str server_url)) native-max-zooms))]
                               (assoc layer :max_native_zoom z)
                               layer)))))

;; Loops behind the attract screen's button. A 30 s draft; the final one will
;; be longer, and made smaller for the web.
(def attract-video-url "https://data.imas.utas.edu.au/kiosk/app_files/attract.mp4")

;; Seamap's autosave keeps the map in localStorage (`seamap-app-state`) and
;; boots from it. The kiosk does neither: every visit starts at the home map.
;; Save states carry `:autosave?`, so `merge-state` would switch it on in the kiosk, 
;; and the admin page, on the same origin, writes the same key. So `boot` doesn't read it, and
;; `maybe-autosave` is a no-op. Nor is the key removed: it's the admin page's
;; (its autosaved view), and the kiosk ignores it.
(defn maybe-autosave [db _] db)

(defn boot [{:keys [save-code hash-code]} [_ api-url-base media-url-base wordpress-url-base img-url-base]]
  {:db         (-> db/default-db
                   (assoc-in [:config :url-base]
                             {:api-url-base       api-url-base
                              :media-url-base     media-url-base
                              :wordpress-url-base wordpress-url-base
                              :img-url-base       img-url-base})
                   ;; The map starts at the home view (see
                   ;; `tmag-kiosk.map.views`), rather than fitting the start-up
                   ;; layer once it loads.
                   (assoc-in [:map :initial-bounds?] false)
                   (assoc-in [:kiosk :attract?] true))
   :async-flow (cond ; Choose async boot flow based on what information we have for the DB:
                 (seq save-code)    (boot-flow-save-state save-code)    ; A shortform save-code that can be used to query for a hash-code
                 (seq hash-code)    (boot-flow-hash-state hash-code)    ; A hash-code that can be decoded into th DB's initial state
                 :else              (boot-flow))                       ; No information, so we start with an empty DB
   ;; Stories don't depend on the layer catalogue, so load them alongside it;
   ;; this also starts the refresh loop.
   :dispatch   [:kiosk.stories/load]})

(defn- kiosk-reset
  "Kiosk state to carry through a reset: loaded stories and save states are
  kept (applying any refresh that arrived mid-story); the open story is closed."
  [{:keys [pending-stories] :as kiosk}]
  (cond-> (dissoc kiosk :story-id :step-index :intro? :pending-stories :keep-view? :media-index :landed-step
                  :feature-media :feature-html :feature-query :bookmark :still-there? :start-view
                  :media-expanded?)
    pending-stories (assoc :stories pending-stories)))

(declare prepare-flights home-target)

(defn re-boot
  "Resets the map and the kiosk. `landed-home?` (from `start-again`): the story
  was closed at the tap, so any story open now was opened on the way home, and
  stays open (its intro card doesn't move the map)."
  [{:keys [db]} [_ landed-home?]]
  (let [kiosk (if (and landed-home? (get-in db [:kiosk :story-id]))
                (:kiosk db)
                (kiosk-reset (:kiosk db)))
        ;; The site configuration is loaded once, at boot, but `ajax-loaded-info`
        ;; doesn't keep it (it holds the home view).
        db (assoc (merge-in db/default-db (ajax-loaded-info db)) :site-configuration (:site-configuration db))
        startup-layers (get-in db [:map :keyed-layers :startup] [])
        db (-> db
               (assoc-in [:map :active-layers] startup-layers)
               (assoc-in [:map :active-base-layer] (first (get-in db [:map :grouped-base-layers])))
               (assoc :initialised true)
               (assoc :kiosk (dissoc kiosk :homeward?)))]
    (cond-> {:db         db
             :dispatch-n [[:map/update-map-view (assoc (home-view db) :instant? true)]
                          ;; Anything new since the last warm-up (eg refreshed stories)
                          [:kiosk/warm-up]]}
      ;; Before it's moved home (the limits might have grown to take in a step
      ;; outside them).
      (get-in db [:map :leaflet-map])
      (assoc :kiosk.map/limits {:leaflet-map (get-in db [:map :leaflet-map]) :to (home-target db)})
      ;; Prepared once the map is home (it may be anywhere: the idle reset
      ;; and the tour leave it where it was).
      (prepare-flights db) (assoc :kiosk/prepare-flights (assoc (prepare-flights db) :moving? true)))))

;;; Idle and attract
;;;
;;; After a period without input the kiosk resets itself and returns to the
;;; attract screen. This is done in-app, never by reloading the page: Edge's
;;; kiosk idle reset (which restarts the browser) stays off, so the InPrivate
;;; session, and everything the app has cached in memory, survives for days.
;;; Activity is watched by `imas-seamap.tmag-kiosk.idle`.

(defn go-idle
  "Resets the kiosk (as `re-boot` does, without a flight) and shows the attract
  screen, where the warm-up picks up anything new. Nothing to do if it's
  already there."
  [{:keys [db] :as cofx} event]
  (when-not (get-in db [:kiosk :attract?])
    (-> (re-boot cofx event)
        (assoc-in [:db :kiosk :attract?] true)
        (assoc :kiosk/cancel-flight true))))

(defn idle-prompt
  "Asks \"Still there?\" before going idle. Not over the attract screen, which
  is where going idle leads."
  [db _]
  (cond-> db
    (not (get-in db [:kiosk :attract?])) (assoc-in [:kiosk :still-there?] true)))

(defn idle-dismiss [db _]
  (update db :kiosk dissoc :still-there?))

(defn attract-exit
  "Leaves the attract screen for the story list, ending the tour if it's under
  way (see `tour-next`)."
  [{:keys [db]} _]
  (if (get-in db [:kiosk :tour])
    {:db                    (update db :kiosk #(-> % (assoc :attract? false) (dissoc :tour)))
     :kiosk/suspend-flights false
     :dispatch              [:re-boot]}
    {:db (assoc-in db [:kiosk :attract?] false)}))

(defn show-initial-layers
  "Seamap's, then warms the kiosk up (see `warm-up`)."
  [cofx event]
  (-> (mevents/show-initial-layers cofx event)
      (update :dispatch-n #(conj (vec %) [:kiosk/warm-up]))))

(defn initialise-layers [{:keys [db]} _]
  (let [{:keys [site-configuration-url
                layer-url
                base-layer-url
                base-layer-group-url
                organisation-url
                classification-url
                descriptor-url
                category-url
                keyed-layers-url
                rich-layers-url
                dynamic-pills-url]} (get-in db [:config :urls])]
    {:db         db
     :http-xhrio [{:method          :get
                   :uri             site-configuration-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:update-site-configuration]
                   :on-failure      [:update-site-configuration/error-handler]}
                  {:method          :get
                   :uri             layer-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:map/update-layers]
                   :on-failure      [:ajax/default-err-handler]}
                  {:method          :get
                   :uri             base-layer-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:map/update-base-layers]
                   :on-failure      [:ajax/default-err-handler]}
                  {:method          :get
                   :uri             base-layer-group-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:map/update-base-layer-groups]
                   :on-failure      [:ajax/default-err-handler]}
                  {:method          :get
                   :uri             descriptor-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:map/update-descriptors]
                   :on-failure      [:ajax/default-err-handler]}
                  {:method          :get
                   :uri             classification-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:map/update-classifications]
                   :on-failure      [:ajax/default-err-handler]}
                  {:method          :get
                   :uri             organisation-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:map/update-organisations]
                   :on-failure      [:ajax/default-err-handler]}
                  {:method          :get
                   :uri             category-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:map/update-categories]
                   :on-failure      [:ajax/default-err-handler]}
                  {:method          :get
                   :uri             keyed-layers-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:map/update-keyed-layers]
                   :on-failure      [:ajax/default-err-handler]}
                  {:method          :get
                   :uri             rich-layers-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:map/update-rich-layers]
                   :on-failure      [:ajax/default-err-handler]}
                  {:method          :get
                   :uri             dynamic-pills-url
                   :response-format (ajax/json-response-format {:keywords? true})
                   :on-success      [:update-dynamic-pills]
                   :on-failure      [:ajax/default-err-handler]}]}))

;;; Stories
;;;
;;; Read live from the kiosk's WordPress (story-map plugin), so edits there
;;; reach the kiosk on the next refresh. A refresh never changes the story a
;;; visitor is in: it waits until the story is closed (see `kiosk-reset`).
;;;
;;; Each step's map view is a Seamap save state, applied with Seamap's own
;;; :merge-state. Save states are immutable, so they are cached by shortcode
;;; for the life of the page; every story's are fetched as soon as the stories
;;; arrive (see `warm-up`).

(def stories-refresh-ms (* 5 60 1000))

(defn- stories-url [db]
  (str (get-in db [:config :url-base :wordpress-url-base])
       "wp-json/wp/v2/story_map?acf_format=standard&per_page=100"))

;; A save state's id at the end of a link: Seamap's shareable URLs
;; (`…/#<id>`, as the admin page's Create Shareable URL gives).
(def ^:private bookmark-re #"(?i)#([0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12})$")

(defn bookmark-shortcode
  "The save state a link's `href` is a bookmark of, if it's one."
  [href]
  (some-> (re-find bookmark-re (str href)) second string/lower-case))

(defn- bookmarks-in
  "The save states of the bookmark links in a step's copy (HTML), in order."
  [content]
  (when (seq content)
    (->> (.querySelectorAll (.-body (.parseFromString (js/DOMParser.) content "text/html")) "a[href]")
         array-seq
         (keep #(bookmark-shortcode (.getAttribute ^js % "href")))
         distinct
         vec)))

(defn- response->story [{:keys [id title modified_gmt acf]}]
  {:id        id
   :title     (decode-html-entities (:rendered title))
   :summary   (:description acf)
   :image     (or (:image acf) nil) ; ACF returns false for no image
   :read-time (:read_time acf)
   ;; Its marker on the home map, if it has a location.
   :marker    (let [{:keys [marker_lat marker_lon marker_icon]} acf]
                (when (and (number? marker_lat) (number? marker_lon))
                  {:lat marker_lat :lon marker_lon :icon (not-empty marker_icon)}))
   :revision  modified_gmt
   :steps     (mapv (fn [{:keys [subtitle description shortcode media]}]
                      {:title     subtitle
                       :content   description
                       :shortcode shortcode
                       ;; Map bookmarks linked from its copy (see `go-to-bookmark`)
                       :bookmarks (bookmarks-in description)
                       :media     (vec (or media []))})
                    (or (:map_links acf) []))})

(defn current-story [{{:keys [stories story-id]} :kiosk}]
  (first (filter #(= story-id (:id %)) stories)))

(defn- current-shortcode [db]
  (get-in (current-story db) [:steps (get-in db [:kiosk :step-index]) :shortcode]))

;;; Flight targets (see `imas-seamap.tmag-kiosk.flight`): a view, {:zoom
;;; :center} or {:bounds}, and the catalogue base layer shown there.

(defn- home-target [db]
  (assoc (home-view db) :basemap (first (get-in db [:map :grouped-base-layers]))))

(defn- step-target
  "The view of the step with save state `shortcode`, if it's loaded and has one."
  [db shortcode]
  (when-let [hashstate (get-in db [:kiosk :save-states shortcode])]
    (let [{:keys [zoom center active-base]} (:map (parse-state hashstate))]
      (when (and zoom (seq center))
        {:zoom    zoom
         :center  center
         :basemap (or (first (filter #(= active-base (:id %)) (get-in db [:map :grouped-base-layers])))
                      (get-in db [:map :active-base-layer]))}))))

(defn- first-step-target [db {:keys [steps]}]
  (some->> (get-in steps [0 :shortcode]) (step-target db)))

(defn- step-flights
  "The flights a visitor can take from the current step: back, next, home and
  to its bookmarks; and from a bookmark of it, back to the step too."
  [db]
  (let [steps (:steps (current-story db))
        index (get-in db [:kiosk :step-index])
        to    #(some->> (get-in steps [% :shortcode]) (step-target db))]
    (filterv some? (concat [(when (get-in db [:kiosk :bookmark]) (to index))
                            (when (pos? index) (to (dec index)))
                            (to (inc index))
                            (home-target db)]
                           (map #(step-target db %) (get-in steps [index :bookmarks]))))))

(defn- map-target
  "Where the map is, or is going, with a story open: the bookmark the visitor
  has gone to, or else the current step."
  [db]
  (if-let [shortcode (get-in db [:kiosk :bookmark :shortcode])]
    (step-target db shortcode)
    (some->> (current-shortcode db) (step-target db))))

(defn- prepare-flights
  "The flights to keep ready (see `imas-seamap.tmag-kiosk.flight/prepare!`).
  With a step's map showing, those on from it. On a story's intro card, the map
  still home, just the flight into its first step, decoded while the visitor
  reads (choosing a story doesn't move the map). At home, none: the tiles on
  screen only, rather than every story's first flight."
  [db]
  (let [leaflet-map (get-in db [:map :leaflet-map])
        home        (home-target db)
        {:keys [story-id landed-step]} (:kiosk db)
        step        (map-target db)]
    (when (and leaflet-map (:basemap home))
      (cond
        (and story-id landed-step)
        (when step
          {:leaflet-map leaflet-map
           :from        step
           :flights     (step-flights db)})
        story-id
        {:leaflet-map leaflet-map
         :from        home
         :flights     (if-let [first-step (first-step-target db (current-story db))] [first-step] [])}
        :else
        {:leaflet-map leaflet-map
         :from        home
         :flights     []}))))

(defn load-stories [{:keys [db]} _]
  {:http-xhrio {:method          :get
                :uri             (stories-url db)
                :response-format (ajax/json-response-format {:keywords? true})
                :on-success      [:kiosk.stories/loaded]
                :on-failure      [:kiosk.stories/load-failed]}})

(defn stories-loaded
  "Takes in loaded stories, unless one is open (then they wait for the reset).
  If they change the story list's width (`one-column?`), the map moves at once
  to the home view for it, unless the tour has it. Save states that failed are
  asked for again by the warm-up."
  [{:keys [db]} [_ response]]
  (let [db       (update-in db [:kiosk :save-states-requested]
                            #(reduce disj (set %) (get-in db [:kiosk :save-states-failed])))
        ;; Stories without steps are listed too (so the home layout can be
        ;; seen before they're written), but can't be begun (`begin-story`).
        stories  (->> response (map response->story) vec)
        browsing (not (get-in db [:kiosk :story-id]))
        resized? (and browsing
                      (not (get-in db [:kiosk :tour]))
                      (not= (one-column? stories) (one-column? (get-in db [:kiosk :stories]))))
        db       (if browsing
                   (assoc-in db [:kiosk :stories] stories)
                   (assoc-in db [:kiosk :pending-stories] stories))]
    {:db             db
     :dispatch-n     [(when resized? [:map/update-map-view (assoc (home-view db) :instant? true)])
                      [:kiosk/warm-up]]
     :dispatch-later {:ms stories-refresh-ms :dispatch [:kiosk.stories/load]}}))

;;; Warming up. Every story must be ready before a visitor arrives: Begin, or a
;;; tap on a step, flies on the next frame, and lands on layers that are
;;; already cached. So, as soon as the stories and the catalogue are in:
;;;
;;; - every step's save state is fetched;
;;; - every flight of every story has its tiles fetched into the tile cache
;;;   (`:kiosk/prefetch-flights`); a story's first flight is decoded once its
;;;   intro card opens (`prepare-flights`);
;;; - behind the attract screen, the map visits every step, so its layers'
;;;   tiles (and its photos) are cached too, and its layers' rings beyond the
;;;   screen kept in the tile cache (`tour-next`, and
;;;   `imas-seamap.tmag-kiosk.map.tiers/keep-surroundings!`);
;;; - the floor (the kiosk's whole extent, at its minimum zoom) is fetched and
;;;   kept in the tile cache (`:kiosk.map/keep-floors`).
;;;
;;; Each is done once per story revision, or per step, so a refresh that brings
;;; new ones warms just those up.

(defn- ready?
  "Whether the map and catalogue are in, so steps' views can be worked out."
  [db]
  (boolean (and (:initialised db)
                (get-in db [:map :leaflet-map])
                (seq (get-in db [:map :grouped-base-layers])))))

(defn- story-shortcodes
  "A story's save states: its steps', and their bookmarks'."
  [{:keys [steps]}]
  (->> steps (mapcat #(cons (:shortcode %) (:bookmarks %))) (remove nil?) distinct))

(defn- all-shortcodes [db]
  (->> (get-in db [:kiosk :stories]) (mapcat story-shortcodes) distinct))

(defn- all-bookmarks [db]
  (->> (get-in db [:kiosk :stories]) (mapcat :steps) (mapcat :bookmarks) distinct))

;; A save state that can't be loaded (eg a mistyped shortcode, which the API
;; answers with an error, or one with no save state, answered with nothing) is
;; kept in `:save-states-failed`, and doesn't hold up the warm-up: everything
;; else is warmed up without it. A visitor at its step sees the step's copy
;; and media over the map as it was. It's asked for again at each stories
;; refresh (`stories-loaded`), in case the network was at fault; until then it
;; isn't asked for, and if it arrives, its story is warmed up again
;; (`save-state-loaded`).

(defn- pending-shortcodes
  "Shortcodes whose save states are neither in nor failed."
  [db]
  (let [{:keys [save-states save-states-failed]} (:kiosk db)]
    (remove #(or (get save-states %) (contains? save-states-failed %)) (all-shortcodes db))))

(defn- story-flights
  "Every flight of a story, into it from home first: then between its steps,
  and home from each; then to each step's bookmarks, and from each back to its
  step and on to the next. Leaves out flights to or from a step (or bookmark)
  without a view, eg one whose save state failed."
  [db {:keys [steps]}]
  (let [home    (home-target db)
        targets (mapv #(step-target db (:shortcode %)) steps)
        marks   (mapv (fn [{:keys [bookmarks]}] (keep #(step-target db %) bookmarks)) steps)]
    (->> (concat [{:from home :to (first targets)}]
                 (for [[a b] (partition 2 1 targets)] {:from a :to b})
                 (for [t (rest targets)] {:from t :to home})
                 (for [[i t] (map-indexed vector targets)
                       m      (get marks i)
                       flight (concat [{:from t :to m} {:from m :to t}]
                                      (when-let [next-t (get targets (inc i))] [{:from m :to next-t}]))]
                   flight))
         (filter #(and (:from %) (:to %)))
         seq)))

(defn warm-up [{:keys [db]} _]
  (let [kiosk     (:kiosk db)
        uncached  (remove #(get-in kiosk [:save-states %]) (all-shortcodes db))
        to-fetch  (remove (set (:save-states-requested kiosk)) uncached)
        all-in?   (and (ready? db) (empty? (pending-shortcodes db)))
        revision  (juxt :id :revision)
        unfetched (when all-in? (remove #(contains? (:prefetched kiosk) (revision %)) (:stories kiosk)))
        flights   (keep #(story-flights db %) unfetched)
        ;; Bookmarks' features, asked for once (see `fetch-bookmark-features`)
        features  (when all-in? (remove (set (:bookmark-features-requested kiosk)) (all-bookmarks db)))]
    (cond-> {:db         (cond-> (update-in db [:kiosk :save-states-requested] (fnil into #{}) to-fetch)
                           (seq unfetched) (update-in [:kiosk :prefetched] (fnil into #{}) (map revision unfetched))
                           (seq features)  (update-in [:kiosk :bookmark-features-requested] (fnil into #{}) features))
             :dispatch-n (into (mapv #(vector :kiosk.save-state/fetch %) to-fetch)
                               (map #(vector :kiosk.bookmark/fetch-features %) features))}
      ;; Into each story first, as those are needed first.
      (seq flights)
      (assoc :kiosk/prefetch-flights {:leaflet-map (get-in db [:map :leaflet-map])
                                      :flights     (concat (map first flights) (mapcat rest flights))})
      (and all-in? (not (get-in db [:kiosk :story-id])) (prepare-flights db))
      (assoc :kiosk/prepare-flights (prepare-flights db))
      all-in?
      (assoc :kiosk.map/keep-floors {:leaflet-map (get-in db [:map :leaflet-map])
                                     :basemaps    (distinct (map :basemap (cons (home-target db)
                                                                                (keep #(step-target db %) (all-shortcodes db)))))}
             ;; Steps no longer in any story
             :kiosk.map/drop-surroundings (all-shortcodes db))
      all-in?
      (update :dispatch-n conj [:kiosk.tour/start]))))

(defn- video? [url]
  (boolean (re-find #"(?i)\.(mp4|m4v|webm|mov)(\?|$)" url)))

(defn tour-start
  "Starts the tour of the steps not yet visited, if the attract screen is up
  to hide it."
  [{:keys [db]} _]
  (let [{:keys [attract? tour toured save-states]} (:kiosk db)
        ;; Not those whose save states failed: they're toured if they arrive.
        pending (->> (all-shortcodes db) (remove (set toured)) (filter #(get save-states %)))]
    (when (and attract? (not tour) (seq pending) (ready? db))
      {:db                    (assoc-in db [:kiosk :tour] (vec pending))
       :kiosk/suspend-flights true
       :dispatch              [:kiosk.tour/next]})))

(defn tour-next
  "Visits the tour's next step: applies its save state, moves the map there at
  once, and waits for its layers to load; then on to the next. At the end, back
  home. Leaving the attract screen ends it early (`attract-exit`)."
  [{:keys [db]} _]
  (when-let [[shortcode & more] (seq (get-in db [:kiosk :tour]))]
    (let [hashstate (get-in db [:kiosk :save-states shortcode])
          target    (step-target db shortcode)
          images    (->> (get-in db [:kiosk :stories]) (mapcat :steps)
                         (filter #(= shortcode (:shortcode %))) (mapcat :media)
                         ;; a bookmark's feature's, if they're in
                         (concat (get-in db [:kiosk :bookmark-features shortcode :images]))
                         (keep :url) (remove video?) distinct)]
      (if (and hashstate target)
        {:db               (update db :kiosk assoc :tour (vec more) :keep-view? true)
         :dispatch         [:merge-state hashstate]
         :kiosk/tour-visit {:leaflet-map (get-in db [:map :leaflet-map])
                            :to          target
                            :images      images
                            :keep-as     shortcode
                            :on-loaded   [:kiosk.tour/visited shortcode]}}
        {:db       (update db :kiosk assoc :tour (vec more))
         :dispatch [:kiosk.tour/visited shortcode]}))))

(defn tour-visited [{:keys [db]} [_ shortcode]]
  (when (get-in db [:kiosk :tour])
    (let [db (update-in db [:kiosk :toured] (fnil conj #{}) shortcode)]
      (if (seq (get-in db [:kiosk :tour]))
        {:db db :dispatch [:kiosk.tour/next]}
        {:db                    (update db :kiosk dissoc :tour)
         :kiosk/suspend-flights false
         :dispatch              [:re-boot]}))))

(defn stories-load-failed [_ [_ response]]
  ;; Keep showing the last stories we had, and try again next cycle.
  (js/console.error "Could not load kiosk stories" response)
  {:dispatch-later {:ms stories-refresh-ms :dispatch [:kiosk.stories/load]}})

;; A story opens on its intro card (`:intro?`), with the map left home; Begin
;; flies to its first step. Meanwhile that flight is prepared. A feature
;; tapped on the home map goes.
(defn open-story [{:keys [db]} [_ story-id]]
  (let [db         (update db :kiosk #(-> %
                                          (assoc :story-id story-id :step-index 0 :media-index 0 :intro? true)
                                          (dissoc :feature-media :feature-html :feature-query :media-expanded?)))
        uncached   (->> (current-story db) story-shortcodes
                        (remove #(get-in db [:kiosk :save-states %])))
        prepare    (prepare-flights db)]
    (cond-> {:db         db
             :dispatch-n (mapv #(vector :kiosk.save-state/fetch %) uncached)}
      prepare (assoc :kiosk/prepare-flights prepare))))

(declare apply-step-view landed)

(defn begin-flight
  "Begin's flight to the first step, unless its map is already showing (back on
  the intro card from it). Separate from `begin-story`, so the flight sets off
  at the tap while the cards animate (see `views/begin!`)."
  [{:keys [db] :as cofx} event]
  (when (and (seq (:steps (current-story db)))
             (not= 0 (get-in db [:kiosk :landed-step])))
    (apply-step-view cofx event)))

(defn begin-story
  "From the intro card to the first step's card (`begin-flight` moves the map).
  Not for a story without steps (its Begin is disabled)."
  [db _]
  (cond-> db
    (seq (:steps (current-story db))) (update :kiosk dissoc :intro?)))

(defn show-intro
  "Back from the first step to the intro card; the map stays put. From a
  bookmark, Begin flies back to the step (it's not showing)."
  [db _]
  (update db :kiosk #(cond-> (-> % (assoc :intro? true :media-index 0) (dissoc :feature-media :feature-html :feature-query :bookmark :media-expanded?))
                       (:bookmark %) (dissoc :landed-step))))

(defn go-to-step [{:keys [db]} [_ index]]
  (when (< -1 index (count (:steps (current-story db))))
    ;; The media card goes back to its size (see `expand-media`).
    {:db       (update db :kiosk #(-> % (assoc :step-index index :media-index 0) (dissoc :feature-media :feature-html :feature-query :bookmark :media-expanded?)))
     :dispatch [:kiosk.step/apply-view]}))

(defn reset-map
  "Reset map: the step as it was, its copy and media in place of a tapped
  feature's or a bookmark's. The map flies back to the step's view: from a
  bookmark, the step's layers are applied on landing (and its media wait for
  that, as `landed-step` is unset until then); otherwise only the view has
  moved (the visitor's panning and zooming). Mid-way through the flight into
  the step, it's already on its way."
  [{:keys [db] :as cofx} _]
  (let [{:keys [bookmark landed-step step-index]} (:kiosk db)
        shortcode   (current-shortcode db)
        leaflet-map (get-in db [:map :leaflet-map])
        target      (step-target db shortcode)
        db          (update db :kiosk #(-> % (assoc :media-index 0) (dissoc :feature-media :feature-html :feature-query :bookmark)))]
    (cond
      bookmark
      (let [db (update db :kiosk dissoc :landed-step)]
        (merge {:db db} (apply-step-view (assoc cofx :db db) nil)))

      (and (= landed-step step-index) leaflet-map target)
      {:db        db
       :kiosk/fly {:leaflet-map  leaflet-map
                   :to           target
                   :from-basemap (get-in db [:map :active-base-layer])
                   :on-land      [:kiosk.step/map-reset shortcode]}}

      :else
      {:db db})))

(defn continue-feature
  "Continue story (on a step) or Return to stories (on the home map), in place
  of the story card's or list's buttons while a feature's html is showing:
  back to the step's copy or the story list, and the step's media. From a
  bookmark, the map flies back to the step too, as Reset map does; after a
  tapped feature it stays put."
  [{:keys [db] :as cofx} event]
  (if (get-in db [:kiosk :bookmark])
    (reset-map cofx event)
    {:db (update db :kiosk #(cond-> (-> % (assoc :media-index 0) (dissoc :feature-media :feature-html :feature-query))
                              ;; Return to stories: the home map's media card goes.
                              (not (:story-id %)) (dissoc :media-expanded?)))}))

(defn map-reset
  "Back at the step's view after Reset map: the flights on from it are made
  ready again. Nothing to do if the visitor has moved on."
  [{:keys [db]} [_ shortcode]]
  (when (and (= shortcode (current-shortcode db)) (not (get-in db [:kiosk :bookmark])))
    (let [db (landed db)]
      (cond-> {:db db}
        (prepare-flights db) (assoc :kiosk/prepare-flights (prepare-flights db))))))

;;; Bookmarks. A step's copy can link to map bookmarks: Seamap save states, as
;;; the admin page's shareable URLs (`bookmark-shortcode`). Tapping one is a
;;; detour from the step: the map flies to the bookmark's view (its layers
;;; applied on landing), and Reset map (`reset-map`) flies back to the step.
;;; They're warmed up with the steps (save states, flights, the tour). A
;;; bookmark saved with a feature open shows that feature as if it had been
;;; tapped: its html in the story card at the tap, its images in the media card
;;; on landing. Its features are fetched beforehand (`fetch-bookmark-features`),
;;; so neither waits for the map.

(defn- with-bookmark-feature
  "`kiosk` showing bookmark `shortcode`'s feature, if it has one and it's in."
  [kiosk shortcode]
  (let [{:keys [images html]} (get-in kiosk [:bookmark-features shortcode])]
    (cond-> kiosk
      (seq images) (assoc :feature-media images)
      html         (assoc :feature-html {:id shortcode :html html}))))

(defn go-to-bookmark
  "Flies to bookmark `shortcode` (see Bookmarks), once its save state is in
  (`save-state-loaded` comes back here)."
  [{:keys [db]} [_ shortcode]]
  (let [leaflet-map (get-in db [:map :leaflet-map])
        target      (step-target db shortcode)
        hashstate   (get-in db [:kiosk :save-states shortcode])
        db          (update db :kiosk #(-> %
                                           (assoc :bookmark {:shortcode shortcode} :media-index 0)
                                           (dissoc :feature-media :feature-html :feature-query)
                                           (with-bookmark-feature shortcode)))]
    (cond
      (and leaflet-map target)
      {:db        db
       :kiosk/fly {:leaflet-map  leaflet-map
                   :to           target
                   :from-basemap (get-in db [:map :active-base-layer])
                   :on-land      [:kiosk.bookmark/apply-layers shortcode]}}
      hashstate
      {:db (assoc-in db [:kiosk :bookmark :landed?] true) :dispatch [:merge-state hashstate]}
      :else
      {:db db :dispatch [:kiosk.save-state/fetch shortcode]})))

(defn apply-bookmark-layers
  "Applies bookmark `shortcode`'s save state on landing, apart from its view,
  and prepares the flights on from it. Nothing to do if the visitor has moved
  on. Its features, if they weren't in by the tap, are asked for now."
  [{:keys [db]} [_ shortcode]]
  (when (= shortcode (get-in db [:kiosk :bookmark :shortcode]))
    (let [db (-> db
                 (update :kiosk #(-> %
                                     (assoc :keep-view? true :landed-step (:step-index %))
                                     (assoc-in [:bookmark :landed?] true)))
                 landed)]
      (cond-> {:db         db
               :dispatch-n [[:merge-state (get-in db [:kiosk :save-states shortcode])]
                            (when-not (get-in db [:kiosk :bookmark-features shortcode])
                              [:kiosk.bookmark/fetch-features shortcode])]}
        (prepare-flights db) (assoc :kiosk/prepare-flights (prepare-flights db))))))

;;; Feature info. Tapping a step's map asks the layers under the tap for their
;;; features (WMS GetFeatureInfo, as JSON). Their images fill the media card in
;;; place of the step's own, nearest feature first, and the nearest feature
;;; with html takes the step copy's place in the story card, with Continue
;;; story for Back and Next, until the visitor moves on or resets the map.
;;; Only once the step's flight has landed. The home map's features (eg the
;;; marine parks) do the same with the story list: their html in its place,
;;; with Return to stories, and their images in a media card.

;; How far around a tap a feature counts as tapped, in design units (see
;; `--kiosk-u` in tmag-kiosk.scss): it's a finger, not a pointer.
(def feature-tolerance 15)

(defn- parse-json
  "A JSON property's value: GeoServer may hand nested values over as strings."
  [v]
  (if (string? v)
    (try (js->clj (js/JSON.parse v) :keywordize-keys true)
         (catch :default _ nil))
    v))

(defn feature->info
  "A tapped feature's {:lat :lon :images :html}, or nil if it has neither
  images nor html. Images are media items in a story step's form ({:url :lat
  :lon :caption :overlay}).

  Provisional format (the common one isn't settled; this is the only place
  it's read): `images`, a list (or a JSON string of one) of {url, caption,
  overlay, lat, lon}, all but `url` optional; and `html`, a fragment for the
  story card. An image's place defaults to the feature's: `lat`/`lon`,
  `latitude`/`longitude` or its point."
  [{p :properties {:keys [type coordinates]} :geometry}]
  (let [[x y]  (when (= "Point" type) coordinates)
        lat    (or (:lat p) (:latitude p) y)
        lon    (or (:lon p) (:longitude p) x)
        images (->> (parse-json (:images p))
                    (filter #(and (map? %) (string? (:url %)) (seq (:url %))))
                    (mapv #(-> %
                               (update :overlay parse-json)
                               (update :lat (fnil identity lat))
                               (update :lon (fnil identity lon)))))
        html   (when (string? (:html p)) (not-empty (string/trim (:html p))))]
    (when (or (seq images) html)
      {:lat lat :lon lon :images images :html html})))

(defn- feature-request
  "GetFeatureInfo for `layer`'s features within `feature-tolerance` of the tap,
  answered with `on-success` or `on-failure` (plus the response)."
  [layer {:keys [lat lng]} {:keys [size bounds]} on-success on-failure]
  (let [{:keys [north south east west]} bounds
        ;; A 101px window round the tap, at the map's own scale.
        dx     (* 50 (/ (- east west) (:x size)))
        dy     (* 50 (/ (- north south) (:y size)))
        buffer (js/Math.round (* feature-tolerance (min (/ (:x size) 1920) (/ (:y size) 1080))))
        names  (map-utils/layer-name layer)]
    {:method          :get
     :uri             (:server_url layer)
     :params          {:SERVICE       "WMS"
                       :VERSION       "1.1.1"
                       :REQUEST       "GetFeatureInfo"
                       :LAYERS        names
                       :QUERY_LAYERS  names
                       :STYLES        ""
                       :SRS           "EPSG:4326"
                       :BBOX          (str (- lng dx) "," (- lat dy) "," (+ lng dx) "," (+ lat dy))
                       :WIDTH         101
                       :HEIGHT        101
                       :X             50
                       :Y             50
                       :BUFFER        buffer
                       :FEATURE_COUNT 50
                       :INFO_FORMAT   "application/json"}
     :response-format (ajax/json-response-format {:keywords? true})
     :on-success      on-success
     :on-failure      on-failure}))

(defn- queryable-layers
  "The WMS layers `db`'s map shows under `point` that can be asked for
  features."
  [db point]
  (->> (map-utils/displayed-layers-under-point (map-utils/visible-layers (:map db)) point db)
       (filter #(and (:server_url %) (re-find #"^wms" (name (or (:layer_type %) "")))))
       (remove #(map-utils/is-insecure? (:server_url %)))))

(defn map-clicked
  "The kiosk's `:map/clicked`: on a step whose map has landed (or a bookmark's),
  or on the home map with the story list showing (not on its way home, nor
  behind the attract screen), asks the WMS layers under the tap for their
  features."
  [{:keys [db]} [_ leaflet-props point]]
  (let [{:keys [story-id intro? landed-step step-index bookmark attract? homeward?]} (:kiosk db)
        layers     (queryable-layers db point)
        request-id (random-uuid)]
    (when (and (if story-id
                 (and (not intro?) (= landed-step step-index) (or (not bookmark) (:landed? bookmark)))
                 (not (or attract? homeward?)))
               (seq layers))
      {:db         (assoc-in db [:kiosk :feature-query] {:id request-id :remaining (count layers) :features [] :point point})
       :http-xhrio (mapv #(feature-request % point leaflet-props
                                           [:kiosk.features/loaded request-id] [:kiosk.features/failed request-id])
                         layers)})))

(defn- nearest-first
  "`features` sorted by distance from `point` ({:lat :lng}), nearest first;
  those without a place last."
  [features {:keys [lat lng]}]
  (let [k (js/Math.cos (* lat (/ js/Math.PI 180)))]
    (sort-by (fn [{flat :lat flon :lon}]
               (if (and (number? flat) (number? flon))
                 (+ (js/Math.pow (- flat lat) 2) (js/Math.pow (* k (- flon lng)) 2))
                 js/Infinity))
             features)))

(defn- distinct-urls
  "`media` without repeats of a url (layers can share features), in order."
  [media]
  (second (reduce (fn [[seen out] {:keys [url] :as m}]
                    (if (seen url) [seen out] [(conj seen url) (conj out m)]))
                  [#{} []]
                  media)))

(defn- combined
  "What tapped `features` show: all their images, nearest feature to `point`
  first, and the nearest's html (of those with any)."
  [features point]
  (let [found (nearest-first features point)]
    {:images (distinct-urls (mapcat :images found))
     :html   (some :html found)}))

(defn- features-in
  "One layer's answer (`features`, see `feature->info`) to the tap
  `request-id`. Once all are in, the features found replace any tapped before:
  their images fill the media card, and their html the story card's copy (see
  `combined`). Without images the step's media stay; without html, its copy. A
  tap that finds nothing leaves everything as it was."
  [db request-id features]
  (if (not= request-id (get-in db [:kiosk :feature-query :id]))
    db ; an earlier tap, or the visitor has moved on
    (let [db                   (-> db
                                   (update-in [:kiosk :feature-query :remaining] dec)
                                   (update-in [:kiosk :feature-query :features] into features))
          {:keys [remaining point]
           found :features}    (get-in db [:kiosk :feature-query])
          {:keys [images html]} (combined found point)]
      (cond
        (pos? remaining) db
        (seq found)      (update db :kiosk #(cond-> (-> % (dissoc :feature-query :feature-media :feature-html)
                                                         (assoc :media-index 0))
                                              (seq images) (assoc :feature-media images)
                                              html         (assoc :feature-html {:id request-id :html html})))
        :else            (update db :kiosk dissoc :feature-query)))))

(defn features-loaded [db [_ request-id response]]
  (features-in db request-id (keep feature->info (:features response))))

(defn features-failed [db [_ request-id _response]]
  (features-in db request-id []))

;; A bookmark's feature (see Bookmarks): Seamap saves an open feature info as
;; the point tapped (`[:feature :location]`) and the map's size and bounds
;; then (`[:feature :leaflet-props]`), and its `merge-state` asks the layers
;; again with them. The kiosk does the same, ahead of time, for the layers the
;; bookmark shows there, and keeps the answer by bookmark
;; (`:bookmark-features`; {} if it has none).

(defn ignore-feature-info
  "The kiosk's `:map/feature-info-dispatcher`, which Seamap's `merge-state`
  dispatches for a save state with a feature open, for its popup: the kiosk has
  no popup, and shows a bookmark's feature itself."
  [_ _]
  {})

(defn fetch-bookmark-features
  "Asks for bookmark `shortcode`'s feature, if its save state has one open."
  [{:keys [db]} [_ shortcode]]
  (let [state (parse-state (get-in db [:kiosk :save-states shortcode]))
        {:keys [location leaflet-props]} (:feature state)
        ;; The map as the bookmark shows it, for the layers under the point.
        shown  (-> db
                   (assoc-in [:map :active-layers] (filterv some? (ids->layers (get-in state [:map :active]) (get-in db [:map :layers]))))
                   (assoc-in [:map :hidden-layers] #{})
                   (assoc-in [:map :rich-layers :states] (get-in state [:map :rich-layers :states])))
        layers (when (and location leaflet-props) (queryable-layers shown location))]
    (if (seq layers)
      {:db         (assoc-in db [:kiosk :bookmark-queries shortcode] {:remaining (count layers) :features [] :point location})
       :http-xhrio (mapv #(feature-request % location leaflet-props
                                           [:kiosk.bookmark/features-loaded shortcode]
                                           [:kiosk.bookmark/features-failed shortcode])
                         layers)}
      {:db (assoc-in db [:kiosk :bookmark-features shortcode] {})})))

(defn- bookmark-features-in
  "One layer's answer (`features`) for bookmark `shortcode`'s feature. Once all
  are in, kept (see `combined`); and shown if the visitor is already at the
  bookmark, unless they've tapped a feature since."
  [db shortcode features]
  (if-not (get-in db [:kiosk :bookmark-queries shortcode])
    db
    (let [db (-> db
                 (update-in [:kiosk :bookmark-queries shortcode :remaining] dec)
                 (update-in [:kiosk :bookmark-queries shortcode :features] into features))
          {:keys [remaining point] found :features} (get-in db [:kiosk :bookmark-queries shortcode])]
      (if (pos? remaining)
        db
        (let [{:keys [bookmark feature-media feature-html]} (:kiosk db)
              db (-> db
                     (update-in [:kiosk :bookmark-queries] dissoc shortcode)
                     (assoc-in [:kiosk :bookmark-features shortcode] (combined found point)))]
          (cond-> db
            (and (= shortcode (:shortcode bookmark)) (not feature-media) (not feature-html))
            (update :kiosk with-bookmark-feature shortcode)))))))

(defn bookmark-features-loaded [db [_ shortcode response]]
  (bookmark-features-in db shortcode (keep feature->info (:features response))))

(defn bookmark-features-failed [db [_ shortcode _response]]
  (bookmark-features-in db shortcode []))

(defn select-media
  "Shows the current step's `index`th media item in the media card."
  [db [_ index]]
  (assoc-in db [:kiosk :media-index] index))

;; The media card can be expanded in place (see `views/media-card`): the
;; visitor taps a photo or the expand icon, and a tap on the map, or the icon,
;; shrinks it again. Both animate. It stays expanded between items, and goes
;; back to its size, without animating, when the step changes (Next, Back, the
;; intro card), a story opens, or the kiosk resets.

(defn expand-media [{:keys [db]} _]
  (when-not (get-in db [:kiosk :media-expanded?])
    {:db                  (assoc-in db [:kiosk :media-expanded?] true)
     :kiosk/animate-media :grow}))

(defn shrink-media [{:keys [db]} _]
  (when (get-in db [:kiosk :media-expanded?])
    {:db                  (update db :kiosk dissoc :media-expanded?)
     :kiosk/animate-media :shrink}))
(defn- landed
  "`db` with the map's view kept as where it landed, for Reset map (see
  `imas-seamap.tmag-kiosk.subs/reset-map?`). A landing's `on-land` comes after
  the map's `:map/view-updated` for it (both are dispatched, the latter from
  Leaflet's moveend as the flight puts the map there), so `db` has the view."
  [db]
  (assoc-in db [:kiosk :start-view] (select-keys (:map db) [:center :zoom])))

(defn apply-step-view
  "Flies to the current step's map view if its save state has arrived (see
  `imas-seamap.tmag-kiosk.flight`); otherwise `save-state-loaded` does it on
  arrival. The step's layers are applied once the flight lands."
  [{:keys [db]} _]
  (let [shortcode   (current-shortcode db)
        leaflet-map (get-in db [:map :leaflet-map])
        target      (step-target db shortcode)]
    (when-let [hashstate (get-in db [:kiosk :save-states shortcode])]
      (if (and leaflet-map target)
        {:kiosk/fly {:leaflet-map  leaflet-map
                     :to           target
                     :from-basemap (get-in db [:map :active-base-layer])
                     :on-land      [:kiosk.step/apply-layers shortcode]}}
        {:db       (assoc-in db [:kiosk :landed-step] (get-in db [:kiosk :step-index]))
         :dispatch [:merge-state hashstate]}))))

(defn apply-step-layers
  "Applies a step's save state, apart from its view (the flight sees to that),
  and prepares the flights on from it. Nothing to do if the visitor has moved
  on from that step."
  [{:keys [db]} [_ shortcode]]
  (when (= shortcode (current-shortcode db))
    (let [leaflet-map (get-in db [:map :leaflet-map])
          from        (step-target db shortcode)]
      (cond-> {:db       (-> db
                             (update :kiosk assoc
                                     :keep-view? true
                                     ;; The step whose map is showing (see `:kiosk/media-markers`)
                                     :landed-step (get-in db [:kiosk :step-index]))
                             landed)
               :dispatch [:merge-state (get-in db [:kiosk :save-states shortcode])]}
        (and leaflet-map from)
        (assoc :kiosk/prepare-flights (prepare-flights db))))))

(defn start-again
  "Closes the story at once, so the story list is back while the map flies
  home; then resets the map (`re-boot`). The stories' markers wait for it to
  land (`:homeward?`)."
  [{:keys [db]} _]
  (let [db (update db :kiosk #(assoc (kiosk-reset %) :homeward? true))]
    (if-let [leaflet-map (get-in db [:map :leaflet-map])]
      {:db        db
       :kiosk/fly {:leaflet-map  leaflet-map
                   :to           (home-target db)
                   :from-basemap (get-in db [:map :active-base-layer])
                   :on-land      [:re-boot true]}}
      {:db db :dispatch [:re-boot]})))

(defn update-map-view
  "Seamap's, except that the view request from applying a step's layers is
  dropped (see `apply-step-layers`)."
  [db event]
  (if (get-in db [:kiosk :keep-view?])
    (update db :kiosk dissoc :keep-view?)
    (mevents/update-map-view db event)))

(defn fetch-save-state [{:keys [db]} [_ shortcode]]
  {:http-xhrio {:method          :get
                :uri             (append-params-from-map (get-in db [:config :urls :save-state-url]) {:id shortcode})
                :response-format (ajax/json-response-format {:keywords? true})
                :on-success      [:kiosk.save-state/loaded shortcode]
                :on-failure      [:kiosk.save-state/load-failed shortcode]}})

(declare save-state-load-failed)

(defn save-state-loaded
  "Keeps a save state. One that had failed (see `pending-shortcodes`) has its
  stories warmed up again, with it. The last to arrive, or fail, sets the
  warm-up going."
  [{:keys [db] :as cofx} [_ shortcode response]]
  (if-let [hashstate (:hashstate (first response))]
    (let [late?     (contains? (get-in db [:kiosk :save-states-failed]) shortcode)
          revisions (->> (get-in db [:kiosk :stories])
                         (filter #(some #{shortcode} (story-shortcodes %)))
                         (map (juxt :id :revision)))
          db        (cond-> (-> db
                                (assoc-in [:kiosk :save-states shortcode] hashstate)
                                (update-in [:kiosk :save-states-failed] disj shortcode))
                      late? (update-in [:kiosk :prefetched] #(reduce disj (set %) revisions)))]
      (cond-> (cond
                ;; On the intro card, prepare the flight into the story (the
                ;; map stays home until Begin).
                (and (= shortcode (current-shortcode db)) (get-in db [:kiosk :intro?]))
                (cond-> {:db db}
                  (prepare-flights db) (assoc :kiosk/prepare-flights (prepare-flights db)))
                ;; A bookmark tapped before its save state was in.
                (and (= shortcode (get-in db [:kiosk :bookmark :shortcode]))
                     (not (get-in db [:kiosk :bookmark :landed?])))
                {:db db :dispatch [:kiosk.bookmark/go shortcode]}
                ;; Only move the map if the visitor is still on the step that asked.
                (= shortcode (current-shortcode db))
                {:db db :dispatch [:kiosk.step/apply-view]}
                :else
                {:db db})
        ;; The last of them, or a late one: on with the warm-up.
        (or late? (empty? (pending-shortcodes db)))
        (update :dispatch-n (fnil conj []) [:kiosk/warm-up])))
    (save-state-load-failed cofx [nil shortcode "No save state for shortcode"])))

(defn save-state-load-failed
  "Records a save state that couldn't be loaded (see `pending-shortcodes`); it
  stays requested until the next stories refresh."
  [{:keys [db]} [_ shortcode response]]
  (js/console.error "Could not load save state" shortcode response)
  (let [db (update-in db [:kiosk :save-states-failed] (fnil conj #{}) shortcode)]
    (cond-> {:db db}
      ;; The last of them: on with the warm-up, without it.
      (empty? (pending-shortcodes db)) (assoc :dispatch [:kiosk/warm-up]))))
