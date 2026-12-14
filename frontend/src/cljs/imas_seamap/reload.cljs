(ns imas-seamap.reload
  "Hot-reload support: the entry point (imas-seamap.core) registers its
  `mount' function here and this namespace's single :dev/after-load
  function calls it. (Historically each deployment had its own entry
  namespace, and only the active one may be remounted; there is now one
  entry point, but the indirection keeps the reload hook out of core.)")

(defonce remount-fn (atom nil))

(defn ^:dev/after-load re-render
  "The `:dev/after-load` metadata causes this function to be called
  after shadow-cljs hot-reloads code. This function is called
  implicitly by its annotation."
  []
  (when-let [remount @remount-fn] (remount)))
