;;; Checks that the handler registry (src/cljs/imas_seamap/handlers/) produces,
;;; for every deployment, the same re-frame handlers as the hand-written
;;; `config-handlers` map that deployment's core.cljs had before the registry
;;; existed (taken from git, see LEGACY-REV below).
;;;
;;; Run from frontend/:
;;;   npx shadow-cljs clj-eval '(load-file "scripts/handler-diff.clj")'
;;;
;;; Compares source forms, not runtime values: every alias is expanded to its
;;; full namespace so `events/boot` and `imas-seamap.events/boot` compare equal.
;;; Prints, per deployment, keys that are MISSING (legacy had them, registry
;;; doesn't), CHANGED (different handler), and EXTRA (registry adds a handler
;;; nothing used to register; harmless unless something dispatches it, in which
;;; case it was previously a "no handler" error). Ends with OK or FAIL.

(require '[clojure.string :as str] '[clojure.java.shell :as sh] '[clojure.walk :as walk])

(def LEGACY-REV "68f52e86") ; last commit with per-deployment config-handlers maps

(defn read-all [s]
  (let [rdr (java.io.PushbackReader. (java.io.StringReader. s))]
    (binding [*read-eval* false
              *default-data-reader-fn* (fn [_ v] v)
              *reader-resolver* (reify clojure.lang.LispReader$Resolver
                                  (currentNS [_] 'user)
                                  (resolveClass [_ sym] sym)
                                  (resolveAlias [_ sym] (symbol (str "alias." sym)))
                                  (resolveVar [_ sym] sym))]
      (loop [acc []]
        (let [f (read {:read-cond :allow :eof ::eof} rdr)]
          (if (= f ::eof) acc (recur (conj acc f))))))))

(defn aliases
  "alias -> ns and referred-sym -> ns, from the ns form."
  [forms]
  (let [ns-form (first (filter #(and (seq? %) (= 'ns (first %))) forms))
        reqs (mapcat rest (filter #(and (seq? %) (= :require (first %))) ns-form))]
    (reduce (fn [m r]
              (if (vector? r)
                (let [[n & {:as opts}] r
                      m (if-let [a (:as opts)] (assoc m a n) m)]
                  (reduce #(assoc %1 %2 n) m (:refer opts)))
                m))
            {} reqs)))

(defn canonical [form als]
  (walk/postwalk
   (fn [x]
     (cond
       (and (symbol? x) (namespace x) (als (symbol (namespace x))))
       (symbol (str (als (symbol (namespace x)))) (name x))
       (and (symbol? x) (nil? (namespace x)) (als x))
       (symbol (str (als x)) (name x))
       (and (keyword? x) (namespace x) (str/starts-with? (namespace x) "alias."))
       (keyword (str (als (symbol (subs (namespace x) 6)))) (name x))
       :else x))
   form))

(defn defs [forms] (into {} (for [f forms :when (and (seq? f) (= 'def (first f)))] [(second f) (last f)])))

(defn file-defs [path]
  (let [forms (read-all (slurp path)) als (aliases forms)]
    (into {} (for [[k v] (defs forms)] [k (canonical v als)]))))

(defn legacy-defs [path]
  (let [{:keys [exit out err]} (sh/sh "git" "show" (str LEGACY-REV ":frontend/" path))]
    (when-not (zero? exit) (throw (ex-info err {:path path})))
    (let [forms (read-all out) als (aliases forms)]
      (into {} (for [[k v] (defs forms)] [k (canonical v als)])))))

;; Where each deployment's legacy core.cljs (with its config-handlers) lives at LEGACY-REV.
;; Only imas_seamap/core.cljs still exists: since 2026-12-02 it is the single entry point.
(def cores {:seamap-australia      "src/cljs/imas_seamap/core.cljs"
            :futures-of-seafood    "src/cljs/imas_seamap/futuresofseafood/core.cljs"
            :tas-marine-atlas      "src/cljs/imas_seamap/tas_marine_atlas/core.cljs"
            :seamap-antarctica     "src/cljs/imas_seamap/seamap_antarctica/core.cljs"
            :natural-hazards-atlas "src/cljs/imas_seamap/natural_hazards_atlas/core.cljs"
            :tmag-kiosk            "src/cljs/imas_seamap/tmag_kiosk/core.cljs"})

(def registry (file-defs "src/cljs/imas_seamap/handlers/registry.cljs"))
(def feature-files {'imas-seamap.state-of-knowledge.registry  "src/cljs/imas_seamap/state_of_knowledge/registry.cljs"
                    'imas-seamap.story-maps.registry          "src/cljs/imas_seamap/story_maps/registry.cljs"
                    'imas-seamap.tas-marine-atlas.registry    "src/cljs/imas_seamap/tas_marine_atlas/registry.cljs"
                    'imas-seamap.natural-hazards-atlas.registry "src/cljs/imas_seamap/natural_hazards_atlas/registry.cljs"})

(defn resolve-handlers-ref
  "A value in feature-handlers is either a local def symbol or ns/handlers."
  [sym]
  (if-let [f (and (namespace sym) (feature-files (symbol (namespace sym))))]
    (get (file-defs f) 'handlers)
    (get registry (symbol (name sym)))))

(def feature-handlers (into {} (for [[k v] (get registry 'feature-handlers)] [k (resolve-handlers-ref v)])))
(def feature-order (get registry 'feature-order))
(def base (get registry 'base-handlers))

(def deployments-defs (file-defs "src/cljs/imas_seamap/config/deployments.cljs"))
(defn features-of [id]
  (let [sym (get (get deployments-defs 'deployments) id)]
    (:features (get deployments-defs sym))))

(defn merge-hs [acc {:keys [subs events]}]
  (-> acc (update :subs merge subs) (update :events merge events)))

(defn generated
  "What the registry registers for a deployment: the base plus its features, in
   feature order. There have been no deployment-specific handler maps since
   2026-12-02 (Phase 5)."
  [id]
  (reduce merge-hs base (for [f feature-order :when (contains? (features-of id) f)] (feature-handlers f))))

;; Intentional differences, with the reason.
(def allowed-missing
  {:sok/boundary-layer-filter "no-op stub for non-SOK deployments; its only consumer is now gated on :feature/state-of-knowledge"})
(defn allowed-missing-for
  "Deployment-specific allowances: reason string, or nil."
  [id k]
  (or (allowed-missing k)
      (when (and (= id :seamap-antarctica) (= "sok" (namespace k)))
        "Antarctica never fetched SOK data nor rendered a SOK pill; dormant feature dropped 2026-12-01")
      (when (and (= id :natural-hazards-atlas) (#{"sm" "sm.featured-map"} (namespace k)))
        "NHAT fetched story maps but has no featured-maps UI; dropped 2026-12-01")))
(def allowed-changed
  {[:tas-marine-atlas :subs :welcome-layer/open?] "tmasubs/welcome-layer-open? had the same body as subs/welcome-layer-open?"})
(def boot-handlers
  "Deployment copies replaced 2026-12-01 by the shared handlers, whose behaviour
   is now driven by imas-seamap.boot from the deployment's features (checked by
   scripts/boot-diff.clj). FoS and the kiosk also used the base db, so their
   boot/re-boot copies were identical to the base ones."
  #{:boot :initialise-layers :construct-urls :re-boot :ui/show-loading
    ;; 2026-12-02: persisted-state copies (differing only in which encoder/parser
    ;; they called) replaced by the shared handlers over imas-seamap.persisted-state
    :create-save-state :maybe-autosave :merge-state :load-hash-state
    ;; 2026-12-02: TMA's copies, replaced by the base handlers plus config
    ;; ([:initial-state :map :initial-bounds?] false, [:welcome :remember?] false)
    :map/initialise-display :welcome-layer/close})
(defn allowed-changed-for [id kind k]
  (or (allowed-changed [id kind k])
      (when (and (= kind :subs) (#{:map.layers/hazard-layers :map.layers/active-hazard-layer :map.layers/supporting-layers
                                    :map.layers/omnisearch-layers :map.layers/filtered-hazard-layers :map.layers/filtered-supporting-layers} k))
        "2026-12-08: signals changed from the :map/layers facade to the narrow subs it assembled; the facade is gone")
      (when (= [kind k] [:subs :dynamic-pills])
        "2026-12-08: raw-db sub (ran db->ctx and enhanced rich layers on every app-db change) became a signal-graph sub over the pre-enhanced rich layers")
      (when (= [kind k] [:subs :map.layer/displayed-layers-lookup])
        "2026-12-02: one signals-fn form that consults the displayed-layer resolvers (NHAT's override became a registered resolver)")
      (when (and (= kind :events) (= "map.rich-layer" (namespace k))
                 (#{:tab :alternate-views-selected :timeline-selected :control-selected :side-by-side-views-selected :reset-filters} (keyword (name k))))
        "2026-12-07: rich-layer interaction handlers moved from imas-seamap.map.events to the browser-free imas-seamap.map.rich-layers (unit-tested in node)")
      (when (and (= kind :events) (boot-handlers k)) "deployment copy replaced by the shared, feature-driven boot handler")))

(def failures (atom 0))
(doseq [[id path] cores]
  (let [legacy (get (legacy-defs path) 'config-handlers)
        gen    (generated id)]
    (println (str "\n=== " (name id) "  features " (vec (sort (features-of id)))))
    (doseq [kind [:subs :events]]
      (let [l (get legacy kind) g (get gen kind)
            missing (sort (remove (set (keys g)) (keys l)))
            extra   (sort (remove (set (keys l)) (keys g)))
            changed (sort (for [[k v] l :when (and (contains? g k) (not= v (g k)))] k))]
        (doseq [k missing]
          (if-let [why (allowed-missing-for id k)]
            (println "  dropped " kind k " -- " why)
            (do (swap! failures inc) (println "  MISSING " kind k))))
        (doseq [k changed]
          (if-let [why (allowed-changed-for id kind k)]
            (println "  changed " kind k " -- " why)
            (do (swap! failures inc)
                (println "  CHANGED " kind k "\n     legacy:" (pr-str (get l k)) "\n     new:   " (pr-str (get g k))))))
        (when (seq extra) (println "  extra   " kind (count extra) (vec extra)))
        (println (format "  %-7s legacy %3d  generated %3d" (name kind) (count l) (count g)))))))
(println (if (zero? @failures) "\nOK: every deployment's generated handlers match its legacy config-handlers" (str "\nFAIL: " @failures " unexpected difference(s)")))
