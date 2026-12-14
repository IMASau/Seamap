;;; Checks that the app-db a deployment boots with, now built from the base db plus
;;; its config (:initial-state, :url-paths, :map), equals the hand-written
;;; per-deployment db.cljs it replaced (taken from git, LEGACY-REV).
;;;
;;; Run from frontend/:
;;;   npx shadow-cljs clj-eval '(load-file "scripts/db-diff.clj")'
;;;
;;; Compares leaf paths. Intentional differences are listed in `allowed` with
;;; their reason. Ends with OK or FAIL.

(require '[clojure.string :as str] '[clojure.java.shell :as sh] '[clojure.set :as set])

(def LEGACY-REV "ad340d13")

(defn read-all [s]
  (let [rdr (java.io.PushbackReader. (java.io.StringReader. s))]
    (binding [*read-eval* false *default-data-reader-fn* (fn [_ v] v)
              *reader-resolver* (reify clojure.lang.LispReader$Resolver
                                  (currentNS [_] 'user) (resolveClass [_ sym] sym)
                                  (resolveAlias [_ sym] (symbol (str "alias." sym))) (resolveVar [_ sym] sym))]
      (loop [acc []] (let [f (read {:read-cond :allow :eof ::eof} rdr)] (if (= f ::eof) acc (recur (conj acc f))))))))
(defn git-show [path] (let [{:keys [exit out err]} (sh/sh "git" "show" (str LEGACY-REV ":frontend/" path))] (when-not (zero? exit) (throw (ex-info err {:path path}))) out))
(defn defs [forms] (into {} (for [f forms :when (and (seq? f) (= 'def (first f)))] [(second f) (last f)])))

(defn merge-in* [a b] (if (and (map? a) (map? b)) (merge-with merge-in* a b) b))
(defn merge-in [& ms] (reduce merge-in* nil ms))

(def legacy-dbs
  {:tas-marine-atlas      "src/cljs/imas_seamap/tas_marine_atlas/db.cljs"
   :seamap-antarctica     "src/cljs/imas_seamap/seamap_antarctica/db.cljs"
   :natural-hazards-atlas "src/cljs/imas_seamap/natural_hazards_atlas/db.cljs"
   ;; these three used the base db unchanged
   :seamap-australia      "src/cljs/imas_seamap/db.cljs"
   :futures-of-seafood    "src/cljs/imas_seamap/db.cljs"
   :tmag-kiosk            "src/cljs/imas_seamap/db.cljs"})

(def base-db (get (defs (read-all (slurp "src/cljs/imas_seamap/db.cljs"))) 'default-db))
(def config-defs (defs (read-all (slurp "src/cljs/imas_seamap/config/deployments.cljs"))))
(defn config-for [id] (get config-defs (get (get config-defs 'deployments) id)))

(defn generated-db
  "Mirror of imas-seamap.events/apply-deployment-config, minus :deployment-config."
  [id]
  (let [{:keys [initial-state url-paths] m :map} (config-for id)]
    (-> base-db
        (merge-in initial-state)
        (update-in [:config :url-paths] merge url-paths)
        (update :map merge (select-keys m [:crs :center :zoom :min-zoom :max-zoom :bounds])))))

(defn leaves
  ([m] (leaves m []))
  ([m prefix] (if (and (map? m) (seq m)) (mapcat (fn [[k v]] (leaves v (conj prefix k))) m) [[prefix m]])))

(def allowed
  (let [sok-url-paths (for [k [:amp-boundaries :imcra-boundaries :meow-boundaries :habitat-statistics :bathymetry-statistics :habitat-observations :region-reports :region-report-pages]] [:config :url-paths k])
        unused        (fn [id ps reason] (into {} (for [p ps] [[id p] reason])))]
    (merge
     ;; base-db fields the deployment dbs never gained
     (into {} (for [id [:tas-marine-atlas :seamap-antarctica :natural-hazards-atlas]] [[id [:display :timeseries-current-time]] "base db field the copies never gained; nil, unused"]))
     {[:seamap-antarctica [:map :crs]]              "the copy had no :crs; the shared map now reads it from config (EPSG:3031)"
      [:tas-marine-atlas [:map :crs]]               "the copy had no :crs; the shared map now reads it from config"
      [:natural-hazards-atlas [:map :crs]]          "the copy had no :crs; the shared map now reads it from config"
      [:tas-marine-atlas [:map :initial-bounds?]]   "TMA's :map/initialise-display override never zoomed to the startup layer's bounds; now the shared handler does unless this is false"
      [:natural-hazards-atlas [:display :pinned-legends?]]     "base field; NHAT has no pinned-legends feature, so unused"
      [:natural-hazards-atlas [:display :pinned-legends-scale]] "ditto"
      [:natural-hazards-atlas [:data-in-region :data]]     "copied from TMA into NHAT's db and never used"
      [:natural-hazards-atlas [:data-in-region :query-id]] "ditto"
      [:natural-hazards-atlas [:config :url-paths :data-in-region]] "copied from TMA into NHAT's db and never used (no data-in-region feature)"
      [:seamap-antarctica [:map :min-zoom]] "from config (ISA-657); the copy had none, so the map fell back to its default"
      [:seamap-antarctica [:map :max-zoom]] "from config (ISA-657); the copy had none"
      [:natural-hazards-atlas [:map :min-zoom]] "from config; the map used to hard-code it"
      [:natural-hazards-atlas [:map :max-bounds]] "from config; the map used to hard-code it"}
     (into {} (for [id [:seamap-antarctica :futures-of-seafood :tmag-kiosk :tas-marine-atlas :natural-hazards-atlas]
                    p  (filter #(= :state-of-knowledge (first %))
                               (keys (into {} (leaves (get (defs (read-all (git-show "src/cljs/imas_seamap/db.cljs"))) 'default-db)))))]
                [[id p] "SOK state now comes from the SOK deployments' :initial-state; this deployment has no SOK feature"]))
     (unused :seamap-antarctica sok-url-paths "SOK url-paths present in the copy but never requested (SOK was dormant); the config has none")
     (unused :natural-hazards-atlas sok-url-paths "base url-paths NHAT's copy omitted; unused there")
     (unused :tas-marine-atlas (remove #{[:config :url-paths :cql-filter-values] [:config :url-paths :dynamic-pill-region-control-values]} sok-url-paths) "base url-paths TMA's copy omitted; unused there"))))

(def failures (atom 0))
(doseq [[id path] legacy-dbs]
  (println (str "\n=== " (name id)))
  (let [legacy (get (defs (read-all (git-show path))) 'default-db)
        gen    (generated-db id)
        l (into {} (leaves legacy)) g (into {} (leaves gen))]
    (doseq [p (sort-by str (set/union (set (keys l)) (set (keys g))))
            :when (not= (get l p ::absent) (get g p ::absent))]
      (if-let [why (allowed [id p])]
        (println (format "  allowed %-55s legacy %-28s now %-28s %s" (pr-str p) (pr-str (get l p ::absent)) (pr-str (get g p ::absent)) why))
        (do (swap! failures inc) (println (format "  DIFF    %-55s legacy %s now %s" (pr-str p) (pr-str (get l p ::absent)) (pr-str (get g p ::absent)))))))
    (println (format "  leaves legacy %d, generated %d" (count l) (count g)))))
(println (if (zero? @failures) "\nOK: every deployment's generated initial db matches its legacy db.cljs (allowed differences listed above)" (str "\nFAIL: " @failures " unexpected difference(s)")))
