;;; Seamap: view and interact with Australian coastal habitat data
;;; Copyright (c) 2017, Institute of Marine & Antarctic Studies.  Written by Condense Pty Ltd.
;;; Released under the Affero General Public Licence (AGPL) v3.  See LICENSE file for details.
(ns imas-seamap.map.kiosk-preview
  "The TMAG kiosk's screen over the map, for framing story steps' map views on
  the kiosk's admin page (plain Seamap, opened with `?kiosk-preview`).

  The kiosk's map is 3840x2160 CSS pixels, and it shows a save state's centre
  and zoom as they are, so at any zoom its screen is far bigger than this map.
  Here the map is laid out as big as it needs to be to hold that whole screen
  with a margin, and scaled down by CSS to fit (`.kiosk-preview #map` in
  app.scss; Leaflet allows for the scale in pointer positions). Views saved
  from it keep their real centre and zoom, so the kiosk shows the frame.

  The kiosk's cards are outlined from its layout (`tmag-kiosk.scss`), which is
  composed on a 1920x1080 canvas and scales with the screen."
  (:require [re-frame.core :as re-frame]
            [reagent.core :as reagent]))

(def enabled?
  (.has (js/URLSearchParams. (.. js/window -location -search)) "kiosk-preview"))

(def ^:private screen-w 3840)
(def ^:private screen-h 2160)
(def ^:private margin
  "Pixels of map left around the frame."
  32)

;;; The kiosk's layout in its design units (keep in step with tmag-kiosk.scss).
(def ^:private design-w 1920)
(def ^:private design-h 1080)
(def ^:private gutter 20)
(def ^:private bezel-h (* 0.045 design-h))     ; `--kiosk-bezel-h`, which cards stay clear of
(def ^:private card-w (* 0.22058824 design-w)) ; `--kiosk-story-card-w`
(def ^:private media-h
  "The media card's fixed shape: its borders, a 16:9 window, the caption strip
  and the control row."
  (+ 4 (* (- card-w 4) (/ 9 16)) 72 74))
(def ^:private media-middle
  "Centred above the zoom control (`--kiosk-left-controls-h`)."
  (/ (- design-h (+ bezel-h (* 2 gutter) 132)) 2))

(defn- box [x y w h]
  (let [pct #(str (* 100 (/ %1 %2)) "%")]
    {:left (pct x design-w) :top (pct y design-h) :width (pct w design-w) :height (pct h design-h)}))

(def ^:private story-card-box
  (box (- design-w gutter card-w) gutter card-w (- design-h bezel-h (* 2 gutter))))

(def ^:private media-card-box
  (box gutter (- media-middle (/ media-h 2)) card-w media-h))

(defn- drawer-insets
  "How far Seamap's drawers, and the toolbar beside the left one (over the map,
  at its sides), cover `wrapper`'s left and right."
  [^js wrapper]
  (let [w (.getBoundingClientRect wrapper)
        mid (/ (+ (.-left w) (.-right w)) 2)]
    (reduce (fn [[l r] ^js drawer]
              (let [d (.getBoundingClientRect drawer)]
                (if (< (/ (+ (.-left d) (.-right d)) 2) mid)
                  [(max l (- (.-right d) (.-left w))) r]
                  [l (max r (- (.-right w) (.-left d)))])))
            [0 0]
            (array-seq (.querySelectorAll js/document ".seamap-drawer, .custom-leaflet-controls.leaflet-left")))))

(defn- fit!
  "Sizes the map to hold the kiosk's screen in the part of `wrapper` (the map's
  parent) that Seamap's drawers leave clear, so the map's centre (the one
  saved) is the frame's, through CSS variables on `wrapper`, and lets Leaflet
  know (keeping its centre)."
  [^js wrapper ^js leaflet-map]
  (let [[left right] (drawer-insets wrapper)
        w (- (.-clientWidth wrapper) left right)
        h (.-clientHeight wrapper)]
    (when (and (pos? w) (pos? h))
      (let [scale (max (/ screen-w (max 1 (- w (* 2 margin))))
                       (/ screen-h (max 1 (- h (* 2 margin))))
                       1)
            style (.-style wrapper)]
        (.setProperty style "--kiosk-preview-scale" scale)
        (.setProperty style "--kiosk-preview-left" (str left "px"))
        (.setProperty style "--kiosk-preview-right" (str right "px"))
        (.setProperty style "--kiosk-preview-map-w" (str (* w scale) "px"))
        (.setProperty style "--kiosk-preview-map-h" (str (* h scale) "px"))
        (.setProperty style "--kiosk-preview-frame-w" (str (/ screen-w scale) "px"))
        (some-> leaflet-map .invalidateSize)))))

(defn- panel [class label style]
  [:div.kiosk-preview-panel {:class class :style style}
   [:span label]])

(defn- overlay
  "Fitted when the map's parent changes size, when the Leaflet map arrives, and
  when a transition ends (a drawer opening or closing)."
  [_leaflet-map]
  (let [el       (atom nil)
        observer (atom nil)
        on-end   (atom nil)
        fit      #(when-let [^js node @el]
                    (fit! (.-parentElement node) (second (reagent/argv %))))]
    (reagent/create-class
     {:display-name           "kiosk-preview-overlay"
      :component-did-mount    (fn [this]
                                (reset! observer (js/ResizeObserver. #(fit this)))
                                (.observe ^js @observer (.-parentElement ^js @el))
                                (reset! on-end #(fit this))
                                (.addEventListener js/document "transitionend" @on-end)
                                (fit this))
      :component-did-update   fit
      :component-will-unmount (fn [_]
                                (some-> ^js @observer .disconnect)
                                (.removeEventListener js/document "transitionend" @on-end))
      :reagent-render
      (fn [_leaflet-map]
        [:div.kiosk-preview-overlay {:ref #(reset! el %)}
         [:div.kiosk-preview-frame
          [:span.kiosk-preview-title "Kiosk screen (3840×2160)"]
          [panel "story" "Story card" story-card-box]
          [panel "media" "Media" media-card-box]
          [:div.kiosk-preview-centre]]])})))

(defn kiosk-preview
  "The kiosk's screen over the map. Goes in the map's parent, after it."
  []
  [overlay @(re-frame/subscribe [:dbsubs.map/leaflet-map])])
