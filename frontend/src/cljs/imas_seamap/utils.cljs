;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.utils
  (:require [cemerick.url :as url]
            [clojure.string :as string]
            [clojure.walk :refer [keywordize-keys]]
            [imas-seamap.blueprint :as b]
            [imas-seamap.persisted-state :as persisted-state]
            [imas-seamap.state-paths :as state-paths]
            ["copy-to-clipboard" :as copy-to-clipboard]
            #_[debux.cs.core :refer [dbg] :include-macros true]))

;; Pure path helpers and the URL-hash encoding live in dependency-free namespaces
;; (imas-seamap.state-paths, imas-seamap.persisted-state) so they can be unit-tested
;; in node; re-exported here for existing callers.
(def merge-in                     state-paths/merge-in)
(def select-keys*                 state-paths/select-keys*)
(def independent-map-state-path   state-paths/independent-map-state-path)
(def get-independent-map-state    state-paths/get-independent-map-state)
(def assoc-independent-map-state  state-paths/assoc-independent-map-state)
(def update-independent-map-state state-paths/update-independent-map-state)
(def encode-state                 persisted-state/encode-state)
(def parse-state                  persisted-state/parse-state)

;;; http://blog.jayfields.com/2011/01/clojure-select-keys-select-values-and.html
(defn select-values [map ks]
  (reduce #(conj %1 (map %2)) [] ks))

(defn -equalise [[k v]] (str (name k) "=" v))

(defn ids->layers [ids layers]
  ;; Preserve the ordering of ids (these come from the serialised state, so dictates the stacking order)
  ;; For efficiency, create a lookup-by-id map:
  (let [id-layer-map (->> layers
                          (map #(vector (:id %) %))
                          (into {}))]
    (map id-layer-map ids)))

(defn geonetwork-force-xml
  "Turn a Geonetwork record URL into the xml-downoad equivalent for the
  same record.  Assume Geonetwork 3, and handles URLs in the two formats
  https://metadata.imas.utas.edu.au/geonetwork/srv/eng/catalog.search#/metadata/4739e4b0-4dba-4ec5-b658-02c09f27ab9a
  and
  https://metadata.imas.utas.edu.au/geonetwork/srv/api/records/4739e4b0-4dba-4ec5-b658-02c09f27ab9a,
  returning the format
  https://metadata.imas.utas.edu.au/geonetwork/srv/api/records/4739e4b0-4dba-4ec5-b658-02c09f27ab9a/formatters/xml"
  [geonetwork-url]
  (let [url            (url/url geonetwork-url)
        update-service #(update % :path str "/formatters/xml")]
    (if (string/includes? geonetwork-url "catalog.search")
      ;; Hash format; reconstruct:
      (let [uuid (-> url :anchor (subs 10))]
        (-> url
            (update :path string/replace #"eng?/catalog.search$" "api/records/")
            (update :path str uuid)
            update-service
            (assoc :anchor nil)
            str))
      ;; Regular format (/srv/api/records/<uuid>); switch to XML format:
      (-> url
          update-service
          str))))

(defn copy-text [text]
  (.then
   (js/navigator.clipboard.writeText text)
   nil
   #(copy-to-clipboard text)))

(defn append-params-from-map
  [url params]
  (reduce-kv (fn [acc key val] (str acc "?" (name key) "=" val)) url params))

(defn append-query-params
  [url params]
  (let [params (map
                (fn [[key val]]
                  (str
                   (name key) "="
                   (if (sequential? val)
                     (js/JSON.stringify (clj->js val))
                     val)))
                params)
        params (apply str (interpose "&" params))]
    (str url "?" params)))

(defn uuid4?
  [val]
  (re-matches #"^[0-9a-f]{8}\-[0-9a-f]{4}\-4[0-9a-f]{3}\-[89ab][0-9a-f]{3}\-[0-9a-f]{12}$" val))

(defn map-on-key
  "Takes a seq of hashmaps and converts it to a hashmap of hashmaps, where the key
   for each hashmap is a value within that hashmap.
   
   Params:
    - seq: sequence of hashmaps we're converting to a hashmap.
    - key: key for the hashmaps whose value corresponds to that hashmap's key."
  [seq key]
  (reduce
   (fn [seq val]
     (assoc seq (key val) val))
   {} seq))

(defn first-where
  "Returns the first item in a collection that fulfills the predicate."
  [pred coll]
  (first (filter pred coll)))

(defn create-shadow-dom-element [{:keys [style body]}]
  (let [element       (js/document.createElement "div")
        style-element (js/document.createElement "style")
        body-element  (js/document.createElement "body")
        shadow        (.attachShadow element (clj->js {:mode "closed"}))]

    (set! (.-textContent style-element) style)
    (set! (.-innerHTML body-element) body)

    (.appendChild shadow style-element)
    (.appendChild shadow body-element)

    element))

(defn with-params [url params]
  (let [u (goog/Uri. url)]
    (doseq [[k v] params]
      (.setParameterValue u (name k) v))
    (str u)))

(defn index-of
  "Returns a list of indexes that match the predicate within the collection."
  [pred coll]
  (->> coll
       (map-indexed vector)
       (filter #(pred (second %)))
       (map first)))

(defn ajax-loaded-info
  "Returns db of all the info retrieved via ajax"
  [db]
  (select-keys*
   db
   [[:map :layers]
    [:map :base-layers]
    [:map :base-layer-groups]
    [:map :grouped-base-layers]
    [:map :organisations]
    [:map :categories]
    [:map :keyed-layers]
    [:map :leaflet-map]
    [:map :legends]
    [:map :rich-layer-children]
    [:map :rich-layers :rich-layers]
    [:map :rich-layers :async-datas]
    [:map :rich-layers :layer-lookup]
    [:state-of-knowledge :boundaries :amp :boundaries]
    [:state-of-knowledge :boundaries :imcra :boundaries]
    [:state-of-knowledge :boundaries :meow :boundaries]
    [:state-of-knowledge :region-reports]
    [:story-maps :featured-maps]
    [:dynamic-pills :dynamic-pills]
    [:dynamic-pills :async-datas]
    :habitat-colours
    :habitat-titles
    :sorting
    :config
    :deployment-config])) ; the deployment's config must survive a reset, like its urls

(defn decode-html-entities
  "Removes HTML entities from an HTML entity encoded string:
   https://stackoverflow.com/a/34064434"
  [input]
  (-> (-> (js/DOMParser.)
          (.parseFromString input "text/html"))
      .-documentElement .-textContent))

(defn round-to-nearest
  "Rounds val to nearest value in coll."
  [val coll]
  (->> coll
       (map #(vector % (abs (- % val))))
       (sort-by second)
       first first))

(defn format-number
  "Formats a number with comma thousands separator and dot decimal separator. One
   decimal place is the default, because that's the normal case in Seamap."
  ([number fraction-digits]
   (when number
     (.toLocaleString
      number "en-US"
      #js{:maximumFractionDigits fraction-digits
          :minimumFractionDigits fraction-digits})))
  ([number] (format-number number 1)))

(defn format-date-month
  "Formats a date string to MMM YYYY."
  [date-string]
  (when date-string
    (-> date-string
        js/Date.
        (.toLocaleString
         "en-AU"
         #js{:month "short" :year "numeric"}))))

(defn map-server-url?
  "Returns true when a url looks like it comes from MapServer (which
  sometimes needs special handling)."
  [url]
  (re-matches #"^(.+?)/services/(.+?)/MapServer/.+$" url))

(defn feature-server-url?
  "Returns true when a url looks like it comes from FeatureServer (which
  sometimes needs special handling)."
  [url]
  (re-matches #"^(.+?)/services/(.+?)/FeatureServer/.+$" url))

(defn url?
  "Returns true when string is a url."
  [value]
  (re-find #"^https?://(?:www\.|(?!www))[a-zA-Z0-9][a-zA-Z0-9-]+[a-zA-Z0-9]\.[^\s]{2,}|www\.[a-zA-Z0-9][a-zA-Z0-9-]+[a-zA-Z0-9]\.[^\s]{2,}|https?://(?:www\.|(?!www))[a-zA-Z0-9]+\.[^\s]{2,}|www\.[a-zA-Z0-9]+\.[^\s]{2,}$" value))

(defn value->cql-filter
  "Converts a value to a CQL filter string."
  [cql-property data-type value]
  (if (not= value "None")
    (str cql-property "=" (when (= data-type "string") "'") value (when (= data-type "string") "'"))
    (str cql-property " IS NULL")))

(defn control->cql-filter [{:keys [cql-property controller-type data-type] :as _control} value]
  (if (= controller-type "multi-dropdown")
    (case (count value)
      0 nil
      1 (value->cql-filter cql-property data-type (first value))
      (str
       "("
       (apply
        str
        (interpose " OR " (map #(value->cql-filter cql-property data-type %) value)))
       ")"))
    (when value (value->cql-filter cql-property data-type value))))
