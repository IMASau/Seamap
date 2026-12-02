;;; Checks that imas-seamap.boot generates, for every deployment, the same boot
;;; flows, initial requests and constructed URLs as the hand-written code each
;;; deployment's events.cljs had before (taken from git, LEGACY-REV).
;;;
;;; Run from frontend/:
;;;   npx shadow-cljs clj-eval '(load-file "scripts/boot-diff.clj")'
;;;
;;; Flows are compared rule by rule with :seen-all-of? event lists and
;;; :dispatch-n lists treated as sets. Requests are compared as sets of
;;; [url on-success on-failure]. URLs as {url-key base-key}. Intentional
;;; differences are listed in `allowed` with their reason. Ends with OK or FAIL.

(require '[clojure.string :as str] '[clojure.java.shell :as sh] '[clojure.walk :as walk] '[clojure.set :as set])

(def LEGACY-REV "ebc3b6e2")

(defn read-all [s]
  (let [rdr (java.io.PushbackReader. (java.io.StringReader. s))]
    (binding [*read-eval* false
              *default-data-reader-fn* (fn [_ v] v)
              *reader-resolver* (reify clojure.lang.LispReader$Resolver
                                  (currentNS [_] 'user) (resolveClass [_ sym] sym)
                                  (resolveAlias [_ sym] (symbol (str "alias." sym))) (resolveVar [_ sym] sym))]
      (loop [acc []] (let [f (read {:read-cond :allow :eof ::eof} rdr)] (if (= f ::eof) acc (recur (conj acc f))))))))

(defn git-show [path] (let [{:keys [exit out err]} (sh/sh "git" "show" (str LEGACY-REV ":frontend/" path))] (when-not (zero? exit) (throw (ex-info err {:path path}))) out))
(defn defns [forms] (into {} (for [f forms :when (and (seq? f) ('#{defn defn- def} (first f)))] [(second f) f])))
(defn defs  [forms] (into {} (for [f forms :when (and (seq? f) (= 'def (first f)))] [(second f) (last f)])))
(defn body-map "The map literal a boot-flow defn returns." [defn-form] (last defn-form))

(def deployments
  {:seamap-australia      "src/cljs/imas_seamap/events.cljs"
   :futures-of-seafood    "src/cljs/imas_seamap/futuresofseafood/events.cljs"
   :tas-marine-atlas      "src/cljs/imas_seamap/tas_marine_atlas/events.cljs"
   :seamap-antarctica     "src/cljs/imas_seamap/seamap_antarctica/events.cljs"
   :natural-hazards-atlas "src/cljs/imas_seamap/natural_hazards_atlas/events.cljs"
   :tmag-kiosk            "src/cljs/imas_seamap/tmag_kiosk/events.cljs"})
;; url-paths now come from the base db merged with the deployment config's :url-paths
(def base-db-path "src/cljs/imas_seamap/db.cljs")

;; ---- the generator, loaded from the working tree
(load-file "src/cljs/imas_seamap/boot.cljc")
(alias 'boot 'imas-seamap.boot)

;; current deployment configs (features, branding) from the working tree
(def config-defs (let [forms (read-all (slurp "src/cljs/imas_seamap/config/deployments.cljs"))] (defs forms)))
(defn config-for [id] (get config-defs (get (get config-defs 'deployments) id)))

;; ---- normalisation for comparison
(defn norm-rule [r]
  (-> r
      (update :events #(if (sequential? %) (set %) %))
      (cond-> (:dispatch-n r) (update :dispatch-n set))
      ;; a single :dispatch and a one-element :dispatch-n are equivalent
      (cond-> (and (:dispatch r) (not (:dispatch-n r)) (#{:ui/hide-loading :construct-urls :load-hash-state} (:events r)) (not= [:construct-urls] (:dispatch r)) (not (#{:load-hash-state :get-save-state} (first (:dispatch r)))))
        (#(-> % (assoc :dispatch-n #{(:dispatch %)}) (dissoc :dispatch))))))
(defn norm-flow [flow] (update flow :rules #(mapv norm-rule %)))
(defn placeholder-args [form] (walk/postwalk #(if ('#{hash-code shortcode} %) :ARG %) form))

(defn legacy-flows [id]
  (let [d (defns (read-all (git-show (deployments id))))]
    {:fresh      (placeholder-args (body-map (d 'boot-flow)))
     :hash-state (placeholder-args (body-map (d 'boot-flow-hash-state)))
     :save-state (placeholder-args (body-map (d 'boot-flow-save-state)))}))
(defn generated-flows [id]
  (let [opts (boot/options (config-for id))]
    {:fresh (boot/flow opts :fresh nil) :hash-state (boot/flow opts :hash-state :ARG) :save-state (boot/flow opts :save-state :ARG)}))

(defn legacy-requests [id]
  (let [d (defns (read-all (git-show (deployments id))))
        reqs (atom #{})]
    (walk/postwalk (fn [x] (when (and (map? x) (:uri x)) (swap! reqs conj [(keyword (str (name (:uri x)))) (:on-success x) (:on-failure x)])) x) (d 'initialise-layers))
    @reqs))
(defn generated-requests [id] (set (map (juxt :url :on-success :on-failure) (boot/requests (:features (config-for id))))))

(defn legacy-urls [id]
  (let [d (defns (read-all (git-show (deployments id))))
        f (or (d 'construct-urls) (defns (read-all (git-show "src/cljs/imas_seamap/events.cljs")))) ; FoS/Ant/kiosk use the base one
        f (if (map? f) (f 'construct-urls) f)
        m (last (last (last f)))] ; defn -> let -> assoc-in -> the {:x-url (str base path)} map
    (into {} (for [[k [_ base _]] m] [k (keyword (name base))]))))
(defn generated-urls [id]
  (let [paths (merge (get-in (defs (read-all (slurp base-db-path))) ['default-db :config :url-paths])
                     (:url-paths (config-for id)))
        urls  (boot/construct-urls paths {:api-url-base "api/" :media-url-base "media/" :wordpress-url-base "wp/"})]
    (into {} (for [[k v] urls] [k ({"api/" :api-url-base "media/" :media-url-base "wp/" :wordpress-url-base} (re-find #"^[a-z]+/" v))]))))

;; ---- intentional differences
(def allowed
  {[:futures-of-seafood :request :dynamic-pills-url] "dynamic pills are now a base request (every deployment registers the handler)"
   [:futures-of-seafood :wait :update-dynamic-pills] "ditto"
   [:futures-of-seafood :request :region-reports-url] "region reports belong to state-of-knowledge, which FoS lacks; the response was never consumed"
   [:natural-hazards-atlas :wait :update-dynamic-pills] "NHAT already fetched dynamic pills; now also waits for them like every other deployment"
   [:natural-hazards-atlas :request :story-maps-url] "NHAT fetched story maps but has no featured-maps UI; dropped with its handlers"
   [:tas-marine-atlas :url :dynamic-pill-region-control-values-url] "url now built for every url-path; TMA's construct-urls skipped this one (unused there)"
   [:natural-hazards-atlas :url :data-in-region-url] "url now built for every url-path; NHAT's db carries a copied data-in-region path (unused)"
   [:natural-hazards-atlas :url :region-reports-url] "legacy NHAT construct-urls built this from a url-path its db never defined (so the url was just the API base); unused"
   ;; 2026-12-02: url-paths are the base db's merged with the config's, so every deployment builds the SOK urls; unused without the feature
   [:tas-marine-atlas :url :amp-boundaries-url] "base SOK url-path; TMA has no SOK feature, unused" [:tas-marine-atlas :url :imcra-boundaries-url] "ditto"
   [:tas-marine-atlas :url :meow-boundaries-url] "ditto" [:tas-marine-atlas :url :habitat-statistics-url] "ditto"
   [:tas-marine-atlas :url :bathymetry-statistics-url] "ditto" [:tas-marine-atlas :url :habitat-observations-url] "ditto"
   [:tas-marine-atlas :url :region-reports-url] "ditto" [:tas-marine-atlas :url :region-report-pages-url] "ditto"
   [:natural-hazards-atlas :url :amp-boundaries-url] "base SOK url-path; NHAT has no SOK feature, unused" [:natural-hazards-atlas :url :imcra-boundaries-url] "ditto"
   [:natural-hazards-atlas :url :meow-boundaries-url] "ditto" [:natural-hazards-atlas :url :habitat-statistics-url] "ditto"
   [:natural-hazards-atlas :url :bathymetry-statistics-url] "ditto" [:natural-hazards-atlas :url :habitat-observations-url] "ditto"
   [:natural-hazards-atlas :url :region-report-pages-url] "ditto"
   [:seamap-antarctica :url :amp-boundaries-url] "SOK url-paths remain in Antarctica's db; unused"
   [:seamap-antarctica :url :imcra-boundaries-url] "ditto" [:seamap-antarctica :url :meow-boundaries-url] "ditto"
   [:seamap-antarctica :url :habitat-statistics-url] "ditto" [:seamap-antarctica :url :bathymetry-statistics-url] "ditto"
   [:seamap-antarctica :url :habitat-observations-url] "ditto" [:seamap-antarctica :url :region-reports-url] "ditto"
   [:seamap-antarctica :url :region-report-pages-url] "ditto"
   [:tas-marine-atlas :first-dispatch nil] "loading message now comes from [:branding :labels :loading] instead of an overridden :ui/show-loading handler; same text"})

(def failures (atom 0))
(defn report [id kind k why]
  (if why (println (format "  allowed %-7s %-45s %s" (name kind) (pr-str k) why))
          (do (swap! failures inc) (println (format "  DIFF    %-7s %s" (name kind) (pr-str k))))))

(doseq [id (keys deployments)]
  (println (str "\n=== " (name id)))
  (let [legacy (legacy-flows id) gen (generated-flows id)]
    (doseq [mode [:fresh :hash-state :save-state]]
      (let [l (norm-flow (legacy mode)) g (norm-flow (gen mode))]
        (when (not= (:first-dispatch l) (:first-dispatch g))
          (report id :first-dispatch nil (allowed [id :first-dispatch nil])))
        (when (not= (count (:rules l)) (count (:rules g)))
          (report id :rules [mode :count (count (:rules l)) (count (:rules g))] nil))
        (doseq [[lr gr] (map vector (:rules l) (:rules g)) :when (not= lr gr)]
          (if (and (set? (:events lr)) (set? (:events gr)) (= (:dispatch-n lr) (:dispatch-n gr)))
            ;; wait-list differs: report per event
            (doseq [e (set/union (set/difference (:events lr) (:events gr)) (set/difference (:events gr) (:events lr)))]
              (report id :wait e (allowed [id :wait e])))
            (report id :rule [mode lr gr] nil)))))
    (println (format "  flows   legacy rules %d, generated %d" (count (:rules (legacy :fresh))) (count (:rules (gen :fresh))))))
  (let [l (legacy-requests id) g (generated-requests id)]
    (doseq [[u] (set/union (set/difference l g) (set/difference g l))] (report id :request u (allowed [id :request u])))
    (println (format "  requests legacy %d, generated %d" (count l) (count g))))
  (let [l (legacy-urls id) g (generated-urls id)]
    (doseq [k (set/union (set/difference (set (keys l)) (set (keys g))) (set/difference (set (keys g)) (set (keys l))))] (report id :url k (allowed [id :url k])))
    (doseq [k (set/intersection (set (keys l)) (set (keys g))) :when (not= (l k) (g k))] (report id :url-base [k (l k) (g k)] nil))
    (println (format "  urls     legacy %d, generated %d" (count l) (count g)))))
(println (if (zero? @failures) "\nOK: generated boot flows, requests and urls match the legacy code (allowed differences listed above)" (str "\nFAIL: " @failures " unexpected difference(s)")))
