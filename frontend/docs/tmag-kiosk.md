# TMAG kiosk

The TMAG kiosk is a Seamap deployment for a 4K touch table at the Tasmanian Museum and Art
Gallery. Visitors pick a story, and each story steps through map views with narration and
media. The code is in `frontend/src/cljs/imas_seamap/tmag_kiosk/`, styles in
`frontend/src/ui/css/tmag-kiosk.scss`, and the local entry pages in
`frontend/resources/public/tmag-kiosk.html` (dev build) and `tmag-kiosk-release.html` (release
build; see DOCKER.md).

This doc records the decisions behind the kiosk, how it fits together, how to test it, and
what's still open. Keep it current: update it in the same change as the code it describes.

## Decisions and requirements

### Display and hardware

- The table is 3840×2160 at devicePixelRatio 1. Styles are sized in design units, `u(n)`
  (`--kiosk-u`: one pixel of a 1920×1080 design, so 2px on the table, scaling down in smaller
  windows). Use `u()` for new styles, not px. Things sized in code (the media markers) use the
  same scale (`design-unit`).
- The kiosk PC hasn't been bought. Assume a mid-range CPU with integrated graphics and 16 GB
  RAM. Don't optimise for weaker hardware than that, but don't count on spare capacity
  either: the PC runs nothing else.
- Runtime: Edge in Windows kiosk mode, always InPrivate. Edge's own idle reset (which
  restarts the browser and wipes everything) stays off; the app resets itself.

### Map flights

- Animations must hold 60 fps at 4K on integrated graphics and feel quick, or not exist. Judge
  them by their worst frames (missed vsyncs, frame time against 16.6 ms), never by averages.
- A flight must set off on the frame after the tap: Begin on a story's intro card (into its
  first step), between any steps, and home.
- Choosing a story doesn't move the map, and nothing on the cards waits for a flight: the
  intro card shows at once, and Start again (or Finish) brings the story list back at once,
  while the map flies home under it.
- Panel transitions (story list to a story and back) mustn't cost a flight under way frames.
  The blank panel's width is animated rather than scaled (scaling stretched its shadow and
  corners); it's an empty box, so a frame lays out one box and redraws a rounded rectangle
  and its shadow. Its shadow is handed to the arriving card as it fades out, so the shadow
  never doubles.
- The path is a parabolic zoom out and in (van Wijk and Nuij's, as Leaflet's `flyTo`), drawn on
  a canvas from tiles decoded in advance. Short hops don't zoom far out.
- Destination layers may appear a few hundred ms after landing, as long as the flight itself is
  smooth: overlays aren't drawn in flight (only the basemap, and the start view's overlays
  fading out).
- Prefetching tiles along flight paths is fine: these are targeted local paths whose tiles
  would be fetched in real time anyway, not bulk downloads.

### Map interaction

- The map uses Leaflet's interaction and controls, with the touch improvements explored in
  the touch-sandbox project (below). Don't port the prototype's map interaction (drift
  detection, snap-back) or Seamap's own map tools (custom controls, scale, keyboard
  shortcuts, the feature-info popup).
- Reset map, a square re-centre button above the zoom control on every step, drawn like its
  buttons (`reset-map-button`, `reset-map`; the media card stays centred above the zoom
  control alone, with room below it for this), is faded and disabled until there's
  something to reset (`:kiosk/reset-map?`): the map moved more than 4 screen pixels or 0.01
  zoom levels from where it landed (`:start-view`, kept by `landed`), a bookmark, or a
  tapped feature. It puts the step back as it was: the map flies back to the step's view
  (from wherever the visitor panned or zoomed it, or from a bookmark, whose layers are
  swapped for the step's on landing), and a tapped feature's or bookmark's html and media
  give way to the step's. During the flight into a step it only clears those (the map's
  already on its way).
- Tapping a feature on a step's landed map (`map-clicked`): every visible WMS layer under the
  tap is asked for its features as JSON (GetFeatureInfo, `BUFFER` of 15 design units for a
  finger). A feature can have several images and one html fragment. All the tapped
  features' images fill the media card in place of the step's, nearest feature first; the
  nearest feature with html takes the step copy's place in the story card, and Continue
  story takes Back and Next's (the buttons change only when the copy does).
  Continue story, Reset map, or moving to another step (or back to the intro), returns to
  the step's copy and media (`continue-feature`). A feature without images leaves the
  step's media; without html, its copy. A tap that finds nothing changes nothing; a later
  tap's features replace an earlier's. Tapping a media marker only selects that item.
- The home map's features (eg the marine parks of the client's home layer) behave the
  same with the story list showing (not behind the attract screen, nor on the way home):
  a feature's html takes the list's place, its images show in a media card, and Return to
  stories (also there for a feature with images only) brings the list back. Opening a
  story clears them.
- The feature format is provisional (the common one isn't settled), read only by
  `feature->info`: `images`, a list (or a JSON string of one) of {`url`, `caption`,
  `overlay`, `lat`, `lon`}, all but `url` optional, and `html`. An image's place defaults to
  the feature's (`lat`/`lon`, `latitude`/`longitude` or its point). `overlay` may hold any
  readings: each shows as authored, its key as the label. Nothing else is read, so the
  KIOSK layers' current properties (`media_url`, `common_name` and so on) show nothing
  until their data is in this format. The html comes from layer data rather than the
  kiosk's WordPress, so scripts, embeds, forms and event attributes are stripped
  (`safe-html`); its links are inert, as in all the narrative.
- A step's copy can link to map bookmarks: Seamap save states, by their shareable URL
  (`…#<save state id>`, as the admin page's Create Shareable URL gives; any host). They're
  the only tappable links in the copy, purple and underlined (`with-bookmark-links`); others
  stay inert. Tapping one is a detour from the step (`go-to-bookmark`): the map flies to the
  bookmark's view and applies its layers on landing. Reset map flies back to the step and
  restores its copy and media, and Back and Next go on from the bookmark. The copy and
  buttons change only if the bookmark has a feature with html: then Continue story flies
  back to the step, as Reset map does. A bookmark
  saved with a feature info open shows that feature as if tapped: its html in place of the
  copy at the tap, its images in the media card on landing (nothing is added mid-flight).
  Seamap saves an open feature info as the point tapped and the map's size and bounds then
  (`[:feature :location]`, `[:feature :leaflet-props]`), and asks the layers again with
  them; the kiosk does the same during the warm-up, for the layers the bookmark shows there
  (`fetch-bookmark-features`), so neither waits on the network. Bookmarks are warmed up
  with the steps: save states, flights (step to bookmark, back, and on to the next step),
  the tour, and their flights are prepared while on the step. Seamap's own feature query
  on `merge-state` (for its popup) is switched off (`ignore-feature-info`). A feature
  saved in a step's own state is ignored.
- Each step's layers' legends are on a card at the bottom of the map against the story
  card (`legend-card`), topmost layer first, without headings, once the step's flight has
  landed (`:kiosk/legends`); a layer without a legend (or still loading it) is left out.
  Legend graphics are drawn at a design unit per pixel. The legends are expected to be
  made for the kiosk, so they show at their own size, up to 360 design units wide (wider
  graphics shrink to it, text wraps) and half the screen tall; the keys are scaled down
  to fit only if they're taller (`fit-legends!`). The card never scrolls. Not on the home
  map.
- Controls go where a hand reaches them, and the costly ones away from stray taps: the zoom
  control is bottom-left (a stray zoom is harmless), and Start again is a house icon at the
  left of the story card's Back/Next row, not in a screen corner.

### Layout

- Changes to the layout come from a visitor's action, and are predictable: a panel can change
  size or move when the visitor does something that clearly asks for it, never on its own
  (eg because content arrived or is longer). It's judged by what the visitor sees, not by
  how it's built: an overlay growing out of a panel is that panel changing size.
  The story list has the story card's height and right edge, at
  twice its width, and fits 8 stories without scrolling: two columns of four cards. Five or
  six stories (6 expected at first) fill three rows instead, so the list has no empty strip.
  Four or fewer are one column, at the story card's width (exactly its box); three fill it,
  and one or two keep three rows' size rather than growing into giant cards. With none, the
  list says "No stories yet." ("Loading stories…" is only until the first load), in one
  column. A card is a band of the story's picture (40% of its height) with the read time on
  it, then the title and summary (two lines each at most). Image-left and text-over-image
  cards were tried and dropped: the first squeezed both, the second darkened the pictures.
- With the story list, the home map has a marker for each story with a location
  (`marker_lat`, `marker_lon`): its icon (`marker_icon`) in a white disc with a purple ring
  (`.story-icon`, the icon fitted into a square inside it), or a purple dot without one,
  centred on the location. The story's card shows the same disc on its picture band's
  top-right corner, to match them up. Tapping a marker opens the story, as its card does,
  and on its intro card (the map still home) its marker is highlighted: bigger, with a gold
  ring, popping up, on top. The rest aren't dimmed, as they can still be tapped: another
  opens its story instead. They're shown only with the map home: not on the attract screen (the tour
  moves the map behind it), not once Begin is tapped (nor back on the intro card from the
  first step, where the map is), and not while the map flies home (`:homeward?`), as
  nothing is added to the page during a flight. They appear when it lands. A story about
  Macquarie Island needs its marker in the home layer's inset, not at the island.
- A story opens on an intro card in the story card's place: its whole picture, uncropped
  (the only place it's shown whole; a very tall one is fitted into half the screen's
  height), title, subtitle (`description`) and "Estimated read time: N minutes" (`read_time`,
  if set), with Start again and a long Begin button. The
  map stays home; Begin flies to the first step. The media card and markers belong to the
  steps. Back on the first step returns to the intro card, leaving the map there.
- A story with no steps yet (no map links in WordPress) is still listed and opens on its
  intro card, but its Begin is disabled. This is so the home layout can be checked before
  every story is written.
- On the steps, the story card's title band shows the story's picture, cropped to fill it,
  under a dark gradient, with the title in white at the bottom (legible on light pictures
  too). A story without a picture keeps the contour pattern.
- Intro card to first step (Begin) and back: the story's picture crops into the title band
  and its title moves into it, as a view transition (`with-view-transition`), 0.45 s. Only
  those two are captured (the root isn't), so the map stays live. Begin's flight sets off
  once the transition has its snapshots (`views/begin!`, on `ready`): taken during the
  flight, the snapshots cost it a frame (the second, or the first) in about a third of
  flights into a story. Measured, Begin's click to the flight's first frame is 34–50 ms,
  against 35–66 ms for Start again's flight home, which sets off at once. The
  arriving card's body text waits for the title to pass (about 0.4 s). In headless Edge
  some transitions finish without animating; in a real window they all animate.
- Between steps, the copy fades out (0.15 s) and the next fades in (`step-copy`); opacity
  only, as a flight is under way.
- Between the story list and a story, a blank panel narrows (or widens) from one to the other
  and the arriving card fades in over it (`panel-morph`), in 0.6 s. From or to a one-column
  list there's nothing to resize: the arriving card fades in at once over the same-width
  panel, in 0.24 s. Measured frame by frame (list to intro, intro to list, step to list, with 4
  and 8 stories), the map never shows through. A feature tapped on the home map shows in the
  story card's width, so it morphs the same way to and from the list (`panel-morph-step`).
- The media card is 16:9, the shape of most media, above a caption strip (two lines) and a
  row for its controls. Items are laid over the window, so no photo can resize the card.
  An item's `overlay` readings are laid over it, in its top-left corner (the expand icon
  has the top-right, a video's controls the bottom), and let taps through to it.
- Videos use the kiosk's own controls (big play button; play/pause, seek, time), sized
  for touch, without the browser's download, speed and picture-in-picture options.
- The kiosk never plays sound (the client's call): story videos are always muted, with no
  sound control, and anything that unmutes one is undone at once. The attract video is muted
  too.
- The visitor can expand the media card in place (`expand-media`, `media-card`), as the
  client asked for more room for media: by tapping a photo, or the expand icon in the
  window's top-right corner (a video's tap plays or pauses it, so videos expand by the icon).
  It grows from where it is, its left edge and vertical centre staying put, to 1.8 times its
  size (`media-expansion`), over the map: at 16:9, a bit over half the map beside the story
  card, clear of Reset map below it. Everything in it grows with it (its design unit is
  scaled, `--media-k`), so captions and controls are larger too, and the growth (0.25 s) is
  an exact transform scale. It shrinks back by the same icon, or a tap on the map, which
  only shrinks it (`media-scrim`: no pan, zoom or feature query). The story card and Reset
  map work as ever. It stays expanded between items. On a step change (Next, Back, back to
  the intro card), a story opening, Start again or going idle it's back to its size at once,
  not animated, so nothing extra happens as a flight sets off; Return to stories on the home
  map does the same. A video plays as the card is expanded with it showing, or when the
  visitor moves to it in the expanded card; shrinking the card doesn't stop it. Photos show
  at up to about 1500 px wide on the table when expanded, so they need sources that large.
- The zoom buttons are 60 design units, separated, for touch.
- Zoom is continuous (`zoomSnap` 0, from the touch-sandbox project): a pinch stays where the
  fingers leave it rather than snapping to a whole level, and the buttons step a whole level
  from there. Step views that are bounds fit exactly rather than to the next whole level out.
- The home view is a centre and zoom, configurable without a rebuild in Seamap's site
  configuration (Django admin): keyword `kiosk-home-view`, value JSON such as
  `{"lat": -45.409, "lon": 154.831, "zoom": 7.25}`. It's the view for a one-column story
  list; with five stories or more (a two-column list, twice as wide) its centre is moved
  east by half the extra width (`events/two-column-view`). Missing or invalid (a console
  warning says so), it's `events/default-home-view`, which frames Tasmania, the marine
  parks around it and the inset of Macquarie Island's (141.8 to 159.4 E, 39 to 50.6 S) in
  the map left of the list. It's read as the page loads, and the backend caches the site
  configuration for 15 minutes, so a change shows at the first reload after that. Stories
  loading or refreshing into the other width, or the configured view arriving, move the
  map there at once, unless a story, a feature or the attract tour has the map. The pan
  limits (`events/kiosk-limits`) aren't configurable: a home view outside them stretches
  them while it's shown.
  Its layers are the catalogue's `startup` keyed layers (as in Seamap): the client's home
  layer, `TMAG:HOME_AMP_boundaries` on the TMAG GeoServer
  (`https://geoserver-seamaptmag-uat.imas.utas.edu.au/geoserver/wms`), the south-east
  network's parks with Macquarie Island's drawn as an inset south-east of Tasmania. Its
  basemap is the catalogue's first: meant to be Esri's World Ocean Base (WMTS tiles,
  `…/World_Ocean_Base/default/default028mm/{z}/{y}/{x}.jpeg`; a `tile` base layer in the
  catalogue, as the flights can only draw those). Its tiles stop at zoom 13 around Tasmania
  (Esri serves a "Map data not yet available" tile past it), so past 13 its zoom-13 tiles are
  scaled up: `native-max-zooms` in events.cljs gives the base layer a `:max_native_zoom`,
  which the basemap (Leaflet's `maxNativeZoom`), its coarse copy and floor, and the flights'
  tiles all keep to. Not the catalogue's `max_zoom`, which in Seamap (and so in the kiosk)
  switches to another basemap past it.
- Every flick glides (`inertia.cljs`). The table reports a lift 44–47 ms after the finger's
  last move (measured over 23 swipes); Leaflet measures the release speed from the 50 ms
  before the lift, which held one move or two by chance, so two thirds of swipes didn't glide.
  The speed now comes from the 50 ms before the last move, and a finger still for over
  `max-still-ms` (100 ms) before lifting doesn't glide: on the table, 82 of 85 swipes then
  glided, and of the other three one was held still for 178 ms, one never started a drag and
  one was a short, slow nudge. Recheck the lift delay on the final hardware.
- A flicked map glides off at the speed the finger left it (`inertia.cljs`, from the
  touch-sandbox project). Leaflet's glide starts at half that, as it sizes the glide for a
  steady slow-down but animates it on a curve that slows sharply; measured, a 1500 px/s drag
  glided off at about 730 px/s, and 1490 px/s with the fix. Glides take as long as Leaflet's
  and so go twice as far. Inertia uses Leaflet's default settings for now: deceleration,
  `easeLinearity` and `inertiaMaxSpeed` (which caps speed x `easeLinearity`, not speed) are to
  be tuned on the table. A glide still starts a frame after release, as in Leaflet.
- A touch stops a glide (`inertia/attach!`, from the touch-sandbox project); Leaflet only
  stopped it once the finger moved. That touch isn't a tap on the map, so it doesn't ask for
  features. It's caught on `pointerdown`, as Leaflet's own `down` fires again for the
  mousedown the browser makes up after a tap.
- Never a grey map, whatever the network (`map/tiers.cljs`, from the touch-sandbox project,
  reworked). Tiles are loaded ahead of the visitor, and coarser copies show wherever a
  layer's own tiles haven't arrived. Under the basemap:
  - the basemap loads 1 tile beyond the screen on every side (`detail-ring`);
  - a copy 3 zoom levels coarser (`coarse-levels`) loads half a screen beyond each edge
    (`coarse-ring`): about 20 tiles, each covering 8 x 8 of the basemap's, so a gap shows
    the map blurred rather than flat colour, even zoomed far in;
  - the floor: the basemap at the kiosk's min zoom, covering its whole extent, and kept
    through jumps. Inside the extent something is always shown; zoomed out all the way, it's
    the map at full resolution. Warm-up fetches the floor of each basemap the stories use and
    pins it in the tile cache: zoom 6, 308 tiles each with the placeholder extent. A floor
    over `max-floor-tiles` (600, about two screens) goes a zoom level coarser. The coarse copy
    loads nothing at or below the floor's zoom (eg at home).

  Overlays (the catalogue's tile and WMS layers) load the same 1-tile ring, and each has a
  coarse copy too, 3 levels coarser with the same half-screen ring, in a hidden pane
  (`attach!`): a copy stacked under an overlay that isn't opaque would show through it.
  Instead, an overlay tile that isn't cached shows its part of the nearest coarser tile in
  the cache (up to 5 levels coarser) in an element just under it, or of the copy's tile once
  that arrives, and the tile fades in over it (`placeholder`, via
  `tile-cache/placeholder-by!`). Checked on a throttled network (300 ms latency, 3 Mbps):
  panning 0.8–1.5 screens, every overlay tile not yet in showed a placeholder within about
  half a second (those within the copy's ring at once), and none flashed out on arrival. A
  copy follows its overlay's `redraw` (new URL or WMS parameters). A WMS layer with
  scale-dependent styling may draw differently, or not at all, 3 levels coarser: then its
  placeholder does too.

  Most visitors stay near where a story step lands them. The attract screen's tour already
  visits every step; once a step's layers have loaded, it pins what every layer loads there,
  rings and coarse copies included (`keep-surroundings!`), and fetches any of it still
  missing. 430–920 tiles a step with the test stories. Steps no longer in any story are
  unpinned at the next warm-up. Flights are fixed paths, so they have no rings (see below).

  Fetches go on screen first, coarse first (`rank`, via `tile-cache/rank-by!`). Measured on
  the table on a throttled network (300 ms latency, 3 Mbps), from a cold cache, jumping to
  a new place at zoom 12 then six fast flicks (306 points sampled per frame, about 1,000
  frames a run; tile requests in brackets; before the coarse ring was halved):

  | | Frames with grey, jump | Frames with grey, flicks (worst) |
  |---|---|---|
  | North Tasmania: basemap alone | 100% | 72% (59% of the map) [425] |
  | the previous backdrop | 0% | 2.3% (17%) [419] |
  | tiers | 0% | 0% [512] |
  | Western Port (no story nearby): basemap alone | 100% | 87% (77%) [437] |
  | the previous backdrop | 42% | 8.6% (17%) [441] |
  | tiers | 0% | 0% [494] |

  Tiers also showed no grey at zoom 15 and 17 unthrottled, nor at story steps. They cost
  about 16% more tile requests. Flicks hold 60 fps with them (no frame over 20 ms in 5 of 6
  runs). A jump (`setView`) dropped 3–8 frames (up to 100 ms) as Leaflet made more tiles,
  against 2–4 (33 ms) for the basemap alone, but those runs were on a PC short of memory
  (a stray test process): recheck. Jumps only happen under a flight's canvas, on the
  attract screen and on the idle reset.
  Only tile basemaps have tiers. The sandbox stacked a layer every 4 zoom levels instead;
  those at or past the map's zoom loaded the basemap's own tiles again.
- Tile layers keep 4 rows of tiles beyond those they load (`keepBuffer`, Leaflet's default is
  2), so panning back shows tiles still in the page instead of decoding them again.
- The kiosk has one set of limits on where the visitor can take the map, the same for every
  story (decided: not per story or step) (`map/limits.cljs`, from the touch-sandbox
  project): an extent and a zoom range, `{:bounds :min-zoom :max-zoom}`, all optional, in
  `events/kiosk-limits`: the marine parks around Tasmania and the inset of Macquarie
  Island's, with a margin (140.5 to 160.5 E, 37.5 to 51.5 S). With an extent and no min
  zoom, the map zooms out until the extent fits the screen.
  - Limits are set as the map is moved to a view (a flight landing, the attract screen's
    tour, the idle reset), and always take that view in: for a step outside them, the extent
    grows to hold it, and the zoom range to include its zoom, until the map next moves. So
    limits never move a landing (checked, when limits were per view, with a story whose
    limits left out its first step: the flight landed exactly, and home by flight and by idle
    reset landed exactly with the default limits back).
  - Drags and pinches past the limits are held back by `resistance` (0.9: the map follows
    the finger by a tenth), then spring back on release, in one move (zoom and centre
    together). Leaflet does this for drags (`maxBoundsViscosity`); `install!` adds it for
    pinches, both zoom and centre (replaces `Map.TouchZoom` `_onTouchMove` and
    `_onTouchEnd`). The map's `_limitCenter` limits against the extent widened for the zoom
    it's going to, so a zoom out past the extent by the control or wheel is one move too.
    Measured at 0.75 (before it was raised): a pinch asking for 1.28 levels past the min
    zoom went 0.32 past; an off-centre pinch at the extent's edge went 1.55° past it,
    against 6.18° without resistance; a 2000 px drag past the edge moved the map 494 px.
  - Where the extent is narrower than the screen at some zoom, it's widened to the screen
    there, about its own centre; Leaflet would otherwise hold the extent's centre at the
    screen's centre, so every drag sprang straight back.
- Frame rate, measured on the table with touch input: in the release build, drags and glides
  hold 60 fps (worst frame 16.9 ms), including the first drag after the map jumps somewhere
  new and its tiles arrive. The dev build drops frames there (33–50 ms), with or without the
  backdrop, so judge feel on the release page.

### Content and data

- Stories come live from the kiosk's own WordPress (story-map plugin), so WordPress edits reach
  the kiosk. A refresh never changes the story a visitor is in.
- Each step's map view is a Seamap save state (the step's shortcode), applied with Seamap's
  `:merge-state`.
- Story fields `read_time`, the home map marker (`marker_lat`, `marker_lon`, `marker_icon`,
  all optional) and per-step `media` (url, lat, lon, caption, `overlay` readings) come from
  the story-map plugin; the main Seamap site doesn't use them.
- Every story has media: a media card in the left column shows the current step's items
  (photos; videos tap-to-play with controls), and each item has a marker on the map. The map
  doesn't move to a marker.
- The seamap-kiosk prototype is the source for the UI layout only. Its data handling (static
  feed, poi-content file) isn't authoritative, and its stories are placeholders.
- Never create or change data in the shared dev database, including through the dev API
  (eg POSTing save states). GETs are fine.

### Caching and runtime

- The app manages its own caches in memory rather than relying on Chromium's HTTP cache. The
  hosted URL must work on its own: no local service or proxy as a dependency.
- Offline operation is out of scope. Resilience to outages after warm-up is best effort.
- The app returns to the attract screen after inactivity without reloading, so the session
  (and the caches) live for days.
- Every load starts at the home map. Seamap's autosave (the map kept in localStorage as
  `seamap-app-state`, and booted from) is off in the kiosk: `boot` doesn't read it and
  `maybe-autosave` is a no-op. Save states carry `:autosave?` which `merge-state` would 
  otherwise switch on, so a reload showed the last step's layers at home; 
  and the admin page, on the same origin, writes the same key. The kiosk leaves the
  key alone: it's the admin page's autosaved view.
- Before a visitor taps Start exploring, everything every story needs should be cached. A
  story's first flight is decoded when its intro card opens, while the visitor reads it,
  rather than every story's being held decoded at home.

## How it works

| File | Role |
|---|---|
| `core.cljs` | Handler registration (the deployment's `config-handlers`), `init`, `warm_up_status()` |
| `events.cljs` | Boot, stories, steps, flight targets, warm-up and the attract-screen tour, bookmarks, feature taps, Reset map, idle reset |
| `subs.cljs` | Kiosk subscriptions (story, step, media, markers, legends, Reset map) |
| `views.cljs`, `map/views.cljs` | Layout (story list, story card, media card, legend card, Reset map, "Still there?", attract screen), the map, and the story and media markers |
| `idle.cljs` | Inactivity timer; a playing video counts as activity. After 2 minutes without input (`prompt-after-ms`) "Still there?" is asked, with a bar running down for `prompt-ms` (5 s) before the kiosk goes idle; any input answers it, and its scrim takes that tap |
| `inertia.cljs` | Leaflet's drag inertia: every flick glides, starting at the release speed (replaces `Map.Drag` `_onDragEnd`); a touch stops a glide |
| `map/limits.cljs` | The kiosk's extent and zoom range, resisting drags and pinches past them and springing back in one move (replaces `Map.TouchZoom` `_onTouchMove` and `_onTouchEnd`, and the map's `_limitCenter`) |
| `map/tiers.cljs` | No grey map: the basemap and overlays load a ring beyond the screen; the basemap sits over a coarse copy (a wider ring) and a floor (the whole extent at its min zoom); overlays' coarse copies are hidden and show as placeholders; each step's surroundings are pinned; which tiles are on screen (replaces `GridLayer` `_getTiledPixelBounds`) |
| `media_cache.cljs` | The attract video, fetched (CORS) once into a Blob and played from it, and put in Cache Storage for reloads (checked against the server's Last-Modified and Content-Length); streamed from its URL until then, or if the server won't allow it |
| `tile_cache.cljs` | In-memory tile cache: Leaflet tiles fetched (CORS) into Blobs, LRU within `budget-bytes` (1 GB) but for pinned tiles (floors, steps' surroundings) and those shown, fetches ranked (on screen first), placeholders while fetching, plus a background prefetch queue |
| `bitmaps.cljs` | Decoded tiles (ImageBitmaps) held in named sets, one per flight path |
| `flight.cljs` | Canvas flights: path, planning, drawing, landing, and preparing flights at rest |

**Flights.** Whenever the map comes to rest, the flights a visitor could take from there
(back, next, home; on an intro card, into its story) are planned and their tiles decoded. The
tiles on screen (basemap and overlays) are decoded from the tile cache and uploaded to the GPU,
so every flight starts on Leaflet's own full-resolution tiles. Each prepared flight's decoded
tiles are then uploaded too, `uploads-per-frame` (8) a frame while the map stays put
(`upload-gradually!`): uploaded on first draw instead, they held up the GPU early in the
flight (frames 4–15, as the zoom-out reached tiles that weren't on screen at rest), and a
quarter of flights into a story missed frames there. A tap then only shows the canvas
and starts the clock. A flight tapped before its tiles are ready sets off anyway, decoding the
rest two at a time and drawing coarser tiles meanwhile. Leaflet stays hidden under the canvas
until landing, then jumps to the destination; the canvas goes once Leaflet's basemap is shown,
and each overlay fades in once loaded. "On screen" and "loaded" mean the tiles actually on
screen (`tiers/on-screen`), not every tile a layer holds: layers keep tiles beyond the screen,
which were decoded at rest too (360 tiles, 90 MB, where 209 were on screen), and the basemap's
ring would have held up landings.

**Warm-up.** As soon as the stories and the catalogue are in (`events.cljs` `warm-up`):

1. every step's save state is fetched;
2. every flight of every story has its tiles fetched into the tile cache;
3. behind the attract screen, the map visits every step (`tour-next`), so its layers' tiles and
   its photos are cached too, and what its layers load there, rings included, is pinned in
   the tile cache (`tiers/keep-surroundings!`). Leaving the attract screen ends the tour;
4. the floor of each basemap the stories use is fetched and pinned in the tile cache
   (`:kiosk.map/keep-floors`).

It's redone for new stories or revisions after a refresh.
`imas_seamap.tmag_kiosk.core.warm_up_status()` shows progress in the console.

Steps 2–4 wait for every save state to be in or to have failed. One that fails (a mistyped
shortcode gets a 500 from the API; a valid one with no save state, an empty answer) doesn't hold
the rest up: it's left out (the flights to and from its step, its place in the tour), and a
visitor at its step sees the step's copy and media over the map as it was. It's asked for again
at each stories refresh, and if it arrives, its stories are warmed up again.
`warm_up_status()` lists failed ones (`failedSaveStates`: shortcode, story, step, and whether
it's the step's or a bookmark's), so a typo can be found from the console. Before this, one bad
shortcode stopped steps 2–4 for every story.

**Console diagnostics** (release build too): `imas_seamap.tmag_kiosk.flight.stats()` (the last
flight's frames and timings), `imas_seamap.tmag_kiosk.bitmaps.stats()` (decoded tiles and
memory), `imas_seamap.tmag_kiosk.tile_cache.stats()`.

## Testing

The scripts in `frontend/tools/kiosk-bench/` do all of the following (see its README).

- **Judge performance in the release build only** (`yarn release-local`, then
  `tmag-kiosk-release.html`; see DOCKER.md). The dev build is several times slower and its
  spec checks add pauses.
- **Measure at exactly 3840×2160, DPR 1, at 60 Hz, on integrated graphics.** On a machine with
  a discrete GPU, start a separate Chrome with `--force_low_power_gpu --use-angle=d3d11
  --force-device-scale-factor=1 --remote-debugging-port=9333`, and hold the size with DevTools'
  device mode or the DevTools Protocol's `Emulation.setDeviceMetricsOverride`.
- Chrome takes its frame rate from the primary display: if that's at 30 Hz, every frame reads
  33 ms whatever the page does. Running uncapped (`--disable-gpu-vsync
  --disable-frame-rate-limit`) isn't a substitute: it floods the GPU and some draws stall for
  seconds.
- Chrome stops drawing a window it thinks is covered (`document.visibilityState` is
  "hidden"); for a background test window add `--disable-features=CalculateNativeWinOcclusion
  --disable-backgrounding-occluded-windows --disable-renderer-backgrounding`.
- Reloading a tab can drop DevTools' device emulation: check `innerWidth` after a reload.
- Tap with trusted input (DevTools Protocol `Input.dispatchMouseEvent`), not `element.click()`,
  to measure tap-to-frame latency.
- Test with 0, 6 and 8 stories: hide stories with `wp post update <ids> --post_status=draft`,
  and add test stories (titles starting "TEST") to the local WordPress
  (`docker compose run --rm --entrypoint wp wp-init ...`), reusing existing save states.
  Don't create save states in the shared dev database.

**Last measured** (2026-10-20, laptop Intel UHD, 8 stories): cold warm-up 80–165 s (about
16,000 tiles); 48 flights with 0 missed frames, worst frame interval 18.0 ms, worst draw
10.1 ms, tap to first moving frame 18–39 ms; decoded tiles 1.3 GB at home, peak about 1.9 GB
in a story. That predates the intro card: home now holds only the tiles on screen, and each
story's first flight is decoded on its intro card, so re-measure (memory at home, and Begin
tapped soon after a story opens).

## Deploying

The kiosk is deployed with the IMAS infrastructure playbooks (`imas-data-infrastructure`),
like the other Seamap sites:

- **Frontend** (`seamap-site.yml`, group `seamap-tmag-test`): the release's `index.html`
  calls `imas_seamap.tmag_kiosk.core.init`, at `https://seamaptmag-uat.imas.utas.edu.au/app/`.
  Until the kiosk is merged into `develop`, releases come from running the "Build frontend"
  workflow on `feature/tmag-kiosk` (`seamap_frontend_branch` matches the release's name).
- **Admin page** at `app/admin/` (`seamap_admin_page`): plain Seamap on the kiosk's
  catalogue, from the same release, for setting up stories' map views. Its "Create Shareable
  URL" saves the view as a save state and copies `…#<id>`; the id is the step's shortcode.
  Open it as `app/admin/?kiosk-preview` to frame views for the kiosk
  (`imas-seamap.map.kiosk-preview`): the kiosk's 3840×2160 screen is outlined over the map,
  with the story card, the media card and the centre, and the map beyond it
  shaded. The kiosk shows a save state's centre and zoom as they are, so at the same zoom its
  screen covers far more than a laptop's map: in preview the map is laid out big enough to
  hold the whole screen and scaled down by CSS to fit, so saved views keep their real zoom.
  It's fitted to the part of the map that Seamap's drawers and left toolbar leave clear, as
  the map's centre (the one saved) must be the frame's. The outlines come from
  `tmag-kiosk.scss`; keep `kiosk-preview.cljs` in step with its layout.
- **Backend** (`playbook.yml`, group `data-tmag-test`): the Seamap API on the
  `IMASSeamapTMAG` database (testimasag3), at
  `https://data-seamaptmag-uat.imas.utas.edu.au/seamap/api/`. The playbook doesn't migrate
  it.
- **Stories** are written in the kiosk's own WordPress (seamaptmag-uat), which needs this
  branch's `story-map` plugin, ACF, and CORS on its uploads. The deployment doesn't add
  any.

## Open items

Items marked *(needs a person)* need a decision, access or hardware.

### Decisions *(needs a person)*

- [ ] **Idle timeout:** set the real figure (now 2 minutes, then 5 s of "Still there?");
      configurable without a rebuild?
- [x] **Idle warning:** "Still there?", with a 5-second countdown, after 2 minutes without
      input (`idle.cljs`).
- [ ] **Hidden start-up errors:** the attract screen covers Seamap's "Something went wrong"
      screen, so a failed start-up is only seen after Start exploring. Acceptable with a quiet
      reload on fatal error (below)?
- [ ] **Story-step framing:** the story card covers the right ~22% of the map, and step views
      aren't framed around it. Solve here, or in the touch-interaction work? For now the admin
      page's kiosk preview (see Deploying) shows authors where the cards fall.
- [ ] **Flight tuning by eye** on the release page: zoom-out (`flight/rho`), pace
      (`seconds-per-unit`, `min-duration`, `max-duration`), the mid-flight detail drop.
- [ ] **Inertia tuning on the table:** `inertiaDeceleration`, `easeLinearity` and
      `inertiaMaxSpeed` are Leaflet's defaults; the touch sandbox's tuning (3000, 0.2, 5000)
      is a starting point.
- [ ] **Map limits:** `events/kiosk-limits` follows the home layer's inset; revisit if the
      client moves or shrinks it. Tune `limits/resistance` on the table.
- [ ] **GEBCO basemap past zoom 10:** its tiles at zoom 11–14 fail (315 failed fetches in a
      warm-up), so zoomed in, only its coarse copy and floor show. If the kiosk gets it, it
      needs an entry in `native-max-zooms`, as World Ocean Base has.
- [ ] **Swipe back:** a sideways flick on the map took Edge back a page (seen in testing, in a
      window with history); the kiosk never navigates, so it has none, but anything that does
      (a link in story content) would make a flick leave the kiosk. Turn off Edge's swipe
      navigation, or `overscroll-behavior: none` on the page?
- [ ] **Page pinch-zoom:** disabling it was planned; check it fits "default Leaflet
      interaction only".
- [ ] **Home view:** set `kiosk-home-view` in the site configuration by eye on the table
      (the default is a guess). In the TMAG catalogue (being populated by the client):
      World Ocean Base as the first basemap, and `TMAG:HOME_AMP_boundaries` as the
      `startup` keyed layer.
- [ ] **Start exploring during warm-up:** a visitor who taps it in the first 1–3 minutes after
      a cold start gets flights from coarse or missing tiles. Hold the button until warm?

### Deployment and hardware *(needs a person)*

- [ ] Find out the kiosk PC's exact CPU/GPU. Flights need a GPU: on CPU alone no 4K animation
      reaches 60 fps, while a weak Intel UHD holds 60 fps drawing two full-screen tile layers.
- [ ] Verify memory and timings on the kiosk hardware: long runs, large videos, decoded tiles
      (about 160 MB per story, plus up to 0.6 GB in a story), the tile cache's 1 GB budget.
- [ ] Turn off Edge's kiosk idle reset on the kiosk PC.
- [ ] Enable CORS on the kiosk WordPress uploads (needed to fetch media into Blobs).
- [ ] IMAS GeoServer's caching headers vary by layer (some WMS layers send `no-store`, others
      `max-age=86400`), so no-store layers are re-downloaded on every visit in every Seamap
      deployment. Deliberate? Per-layer settings or GeoWebCache would help everywhere.
- [ ] Test on touch hardware: a touch mid-flight is swallowed by the canvas.

### Content *(needs a person)*

- [ ] Story marker icons: simple, squarish, transparent background (the disc is the
      kiosk's), centred on the location. The local test stories use game-icons.net icons
      (CC BY 3.0, by Delapouite and Lorc), recoloured purple; real ones need their licences'
      attribution somewhere on the kiosk. Markers close together overlap (Leaflet puts the
      lower one on screen on top); nothing spreads them apart yet.

- [ ] The common feature format (images and an html fragment) is being settled. Once it
      is, change `feature->info` to read it (its provisional format is in Layout). Until
      the layers' data is in it, tapping them shows nothing. The VME layer has no captions;
      the iNaturalist layer has no credit or licence field (its photos need attribution).

- [ ] The Seamounts story's shortcodes are borrowed from other story maps: its steps show
      Bass Strait while its media are at the Huon seamounts (about −44.3, 147.2), so most
      markers are off screen; and one step shows GEBCO greyscale at zoom 18, past its last
      tiles (about zoom 10), so its basemap is blank.

### Shared Seamap code *(needs a person)*

- [ ] The dev database lacks catalogue migrations 0037–0039; 0039
      (`DataClassification.summary`, NATHAZ-142) makes `GET /api/classifications/` fail
      against it, which halts Seamap's start-up. Locally, NATHAZ-142's two backend lines
      (`backend/catalogue/models.py`, `serializers.py`) are reverted and must not be
      committed; restore them with `git checkout` once dev is migrated.
- [ ] App-state specs don't match real data (hundreds of problems in dev builds): rich layers'
      `alternate-views` and other rich-layer entries aren't vectors, some layers'
      `layer_name` isn't a string, state-of-knowledge boundaries aren't maps, and a few keys
      are missing. Decide per mismatch whether the spec or the data is wrong. The warm-up's
      tour surfaces many more of the rich-layer ones.

### Runtime

- [ ] Version polling, reloading only on the attract screen.
- [ ] Planned daily restart (postponed during an outage).
- [ ] Reload on fatal error, including a failed start-up hidden by the attract screen.
- [ ] Reset the map view without animation on going idle.

### Caching

- [ ] Story media as Blobs (videos, photos), like the attract video (`media_cache.cljs`),
      protecting the current story's from eviction. Story videos aren't warmed yet (photos
      are).
- [ ] esri-leaflet tiled layers have their own `createTile`, so they bypass the tile cache.

### Map flights

- [ ] Taps the instant a flight lands: an unplanned flight is planned at the tap (up to about
      70 ms to the first frame), and one tap in 24 dropped a frame while the map was still
      loading the step it had landed on. A tap 150 ms after landing was clean.
- [ ] The story card changes as a flight starts.
- [ ] The expanded media card on the table: its grow and shrink (0.25 s), and flights under
      it. Reset map and a bookmark link aren't step changes, so it stays expanded through
      their flights, perhaps with a video playing. Measure frames there; shrink it on those
      too if they drop any.
- [ ] Begin tapped the moment a story opens may find its flight still decoding (it sets off
      anyway, from coarser tiles). Measure how long the intro takes to get it ready.
- [ ] On a cold visit the canvas gives up after 3 s if Leaflet's basemap hasn't loaded, and
      shows a part-loaded map. Keep it up longer?
- [ ] Basemap sub-layers (eg ESRI Ocean's labels) aren't drawn in flight; only `:tile`
      basemaps fly (others jump).
- [ ] **Flight frames, checked on the table only.** Flights missed frames in every build,
      the last commit included: about one flight in two into a story, 1–3 frames early on,
      none on the way home. Traces showed the GPU blocked presenting
      (`DXGISwapChainImageBacking::Present`), not the page's main thread. Two causes, both
      fixed: tiles uploaded to the GPU mid-flight (now uploaded at rest), and Begin's view
      transition taking its snapshots mid-flight (now before it sets off). Release build,
      20 flights (into five stories and home, twice) in one page load:

      | | Flights missing frames | Frames missed |
      |---|---|---|
      | Before | 5 of 20 | 8 |
      | Uploads at rest | 5 of 20 (frame 0 only) | 5 |
      | Uploads at rest, and Begin after the snapshots | 0 of 40 (two runs) | 0 |
      | With overlays' coarse copies and placeholders (8 stories) | 5 of 192 (four runs; 4 of 128 with copies, 1 of 64 without) | 5, 1 each |

      The missed frames since the coarse copies were added are single frames, two of them at
      a flight's first frame and one in the first flight after a reload, and come and go
      between runs with or without the copies.

      None of the touch-sandbox ports cost flights frames: switching each off (continuous
      zoom, limits, inertia, tiers) changed nothing beyond run-to-run noise. Still to check:
      flights between steps (Next; every local test story has one step), the kiosk
      hardware's GPU (this PC's is an NVIDIA T400), and the first flight after a reload,
      which missed frames more often before the fixes.

### UI (prototype layout)

- [ ] Attract video (`events/attract-video-url`, on data.imas.utas.edu.au): the 30 s draft is
      146 MB (4K, about 39 Mbit/s). The kiosk keeps its own copy (`media_cache.cljs`), but
      only once the server sends `Access-Control-Allow-Origin` for it (being asked for);
      until then it streams it each time the attract screen shows. Tested with the header
      added by a proxy, InPrivate: the copy took over after about 28 s on the first load,
      where the video had got to, and a reload took it from Cache Storage (one HEAD request,
      no download). The final video is to be made smaller.
- [ ] Closing panel ("Take this story with you"), if stories gain a takeaway or QR code.
