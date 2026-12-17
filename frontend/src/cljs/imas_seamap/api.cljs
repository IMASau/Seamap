;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.api
  "Centralized API request helpers for injecting Keycloak Bearer tokens and
   active `?persona=<slug>` query parameters on catalogue endpoints.

   Pure and dependency-free so it can be unit-tested in the node `:test` build."
  (:require [clojure.string :as str]))

(def persona-scoped-url-keys
  "Catalogue endpoint keys in `[:config :urls]` that accept `?persona=<slug>`."
  #{:layer-url
    :category-url
    :keyed-layers-url
    :rich-layers-url
    :dynamic-pills-url
    :region-reports-url})

(defn access-token
  "Return the current OIDC access token string from `db`, or nil."
  [db]
  (let [token (get-in db [:auth :user :access-token])]
    (when (seq token)
      token)))

(defn auth-headers
  "Return `{\"Authorization\" \"Bearer <token>\"}` when signed in, or nil."
  [db]
  (when-let [token (access-token db)]
    {"Authorization" (str "Bearer " token)}))

(defn append-query-param
  "Append `k=v` to `uri`, preserving any existing query string."
  [uri k v]
  (if (and (seq uri) (seq v))
    (let [sep (if (str/includes? uri "?") "&" "?")]
      (str uri sep (js/encodeURIComponent k) "=" (js/encodeURIComponent v)))
    uri))

(defn with-persona-param
  "If `url-key` is persona-scoped and `db` has an active persona slug, append
   `?persona=<slug>` to `uri`."
  [uri url-key db]
  (let [slug (get-in db [:personas :active-slug])]
    (if (and (contains? persona-scoped-url-keys url-key) (seq slug))
      (append-query-param uri "persona" slug)
      uri)))

(defn decorate-request
  "Decorate an `http-xhrio` request map for `url-key` with `Authorization`
   Bearer header (if signed in) and `?persona=<slug>` (if persona-scoped)."
  [db url-key req]
  (let [headers (auth-headers db)
        uri     (with-persona-param (:uri req) url-key db)]
    (cond-> (assoc req :uri uri)
      headers (update :headers #(merge headers %)))))
