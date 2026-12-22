# Personas and Authentication Implementation Plan

- **Status**: Draft / Proposed
- **Date**: 2026-12-16 (revised after review)
- **Branch**: `feature/personas-and-authentication`
- **Summary ADR**: [ADRs/02-personas-and-authentication.md](../ADRs/02-personas-and-authentication.md)

---

## 1. Goals & Non-Goals

### Goals
1. Support **public, self-selectable personas** for anonymous users and **authenticated personas** unlocked via **Keycloak** roles/groups.
2. Allow each persona to control:
   - **Catalogue visibility** (which layers, categories, rich layers, dynamic pills, and keyed layers are shown) — *primary*.
   - **Default map state** (initial active layers, base layer, center/zoom, or linked `SaveState`) — *primary*.
   - **UI `:features` and `:layout` overrides** layered reactively on top of the deployment configuration (`config/deployments.cljs`) — *supported*.
3. Enforce **catalogue-level access control** in Django so restricted layers are never returned to unauthorized callers, with a clean seam for future WMS/tile proxying.
4. Keep deployment adoption opt-in via `:feature/personas` and `:feature/authentication`, and serve public Keycloak OIDC settings from Django at runtime so a single frontend bundle works across dev, staging, and production.
5. Provide a smooth local development experience via an optional Docker Compose Keycloak profile.

### Non-Goals (Phase 1)
- End-to-end GeoServer / ArcGIS tile/WMS proxying or token forwarding (leave an extension point).
- Syncing Keycloak users into Django `User`/`Group` tables or user-owned private `SaveState` libraries.
- Per-persona branding/theming overrides (logos, CSS themes) beyond what `:features`/`:layout` expose.

---

## 2. High-Level Architecture

```mermaid
sequenceDiagram
    participant U as User / Browser (CLJS SPA)
    participant KC as Keycloak (OIDC)
    participant API as Django DRF API
    participant DB as SQL Server / DB

    U->>API: GET /api/auth/config/
    API-->>U: {enabled, authority, client_id, ...}
    U->>API: GET /api/personas/ (optional Bearer JWT)
    API->>DB: Query public personas + role-matched personas
    API-->>U: Available personas + default persona slug
    U->>API: GET /api/layers/?persona=<slug> (+ richlayers, dynamicpills, ...)
    API->>DB: Filter by (authorized roles ∩ persona curation)
    API-->>U: Filtered catalogue

    Note over U,KC: When user clicks "Sign in"
    U->>KC: Authorization Code + PKCE redirect
    KC-->>U: Auth code → token exchange (access_token JWT)
    U->>API: GET /api/personas/ (Authorization: Bearer <JWT>)
    API->>KC: Validate JWT via cached JWKS
    API-->>U: Public + newly unlocked authenticated personas
    U->>API: Re-fetch catalogue with Bearer JWT & active persona
```

---

## 3. Backend Design (`backend/`)

### 3.1 OIDC JWT Authentication (`backend/webapp/auth.py`)

Add a lightweight, provider-agnostic DRF authentication class (`OIDCJWTAuthentication(BaseAuthentication)`) using `PyJWT[crypto]` (`PyJWKClient` for JWKS caching), compatible with Microsoft Entra ID (including B2B App Roles), Auth0, Keycloak, etc.

- **Behavior**:
  - If no `Authorization: Bearer ...` header is present, return `None` (anonymous request; public endpoints continue to work).
  - If a Bearer token is present, validate signature (via cached JWKS discovered from `{OIDC_ISSUER}/.well-known/openid-configuration`, or overridden via `OIDC_JWKS_URL`), `exp`, `iss`, and optional `aud`.
  - Invalid/expired tokens return `AuthenticationFailed` (`401`) so the SPA knows to silently refresh or prompt re-login.
  - Attach a lightweight, stateless principal object (`OIDCPrincipal(sub, username, email, name, roles: frozenset[str])`) to `request.user` — no DB write or Django `User` lookup required.
- **Configurable role extraction**:
  - Support extracting roles from configurable claim paths (`OIDC_ROLE_CLAIMS`, defaulting to `roles` for MS Entra App Roles, `realm_access.roles` and `resource_access.{client_id}.roles` for Keycloak, and `groups`), supporting both nested dotted paths and literal URL-namespaced claim keys (such as Auth0's `https://seamap.org/roles`).
- **DRF authentication & exception handling** (`backend/webapp/settings.py`, `backend/webapp/handlers.py`):
  - Explicitly configure `REST_FRAMEWORK['DEFAULT_AUTHENTICATION_CLASSES']` to `['webapp.auth.OIDCJWTAuthentication']`.
  - Verify `webapp.handlers.custom_exception_handler` returns clean JSON `401` and `403` payloads (and guards `response is not None` safely) so the SPA can reliably distinguish expired tokens from permission errors.
- **Settings** (`backend/webapp/settings.py`, `backend/webapp/local_settings.py.example`, and a tracked repo-root `.env.example` matching `DOCKER.md`):
  - `OIDC_ENABLED` (bool, default `False`)
  - `OIDC_ISSUER` (e.g., `https://login.microsoftonline.com/<tenant>/v2.0` or `http://localhost:8080/realms/seamap-dev`)
  - `OIDC_CLIENT_ID` (public SPA client ID)
  - `OIDC_SCOPES` (default `'openid profile email'`; e.g. `'openid profile email offline_access api://<app-id>/access_as_user'` on MS Entra ID)
  - `OIDC_AUDIENCE` (optional audience check & Auth0 authorize parameter)
  - `OIDC_JWKS_URL` (optional override for split-horizon Docker networking; auto-discovered from `OIDC_ISSUER` when blank)
  - `OIDC_ROLE_CLAIMS` (list/CSV of claim paths)
  - `OIDC_JWKS_CACHE_SECONDS` (default `3600`)
- **Public OIDC config endpoint**:
  - `GET /api/auth/config/`:
    ```json
    {
      "enabled": true,
      "authority": "https://auth.example.org/realms/seamap",
      "client_id": "seamap-spa",
      "scope": "openid profile email"
    }
    ```
    *(Includes `"audience"` when `OIDC_AUDIENCE` is set.)*
  - Note: Whether personas are enabled is controlled solely by `:feature/personas` in `deployments.cljs` (no duplicate `personas_enabled` flag here). If `:feature/personas` is enabled on a deployment whose `/api/personas/` returns `[]`, the SPA degrades gracefully (hides the switcher and loads the standard permitted catalogue).

### 3.2 Data Model (`backend/catalogue/models.py`)

#### Security on `Layer`
Separate **security** from **curation**:
- Add fields on `Layer` (or a small `AccessRole` model referenced by M2M so roles are selectable without typos in Django Admin):
  - `AccessRole(name, description)`: represents a Keycloak role/group string (e.g., `seamap-researcher`, `tas-fisheries`). Using a dedicated model gives clean autocomplete/checkbox UX in Django Admin and avoids string-matching typos across `Layer` and `Persona`.
  - On `Layer`:
    - `allowed_roles = models.ManyToManyField(AccessRole, blank=True, related_name='layers', help_text="Leave empty for a public layer. If set, only users holding at least one of these roles may access this layer.")`
  - Rule: a layer is **permitted** for a request if `allowed_roles` is empty (public) OR `(layer.allowed_roles ∩ request_roles)` is non-empty.

#### `Persona` Model
```python
class Persona(models.Model):
    slug = models.SlugField(max_length=100, unique=True)
    name = models.CharField(max_length=200)
    description = models.TextField(blank=True, default="")
    icon = models.CharField(max_length=100, blank=True, default="")
    sort_key = models.CharField(max_length=10, null=True, blank=True)
    is_active = models.BooleanField(default=True)
    is_default = models.BooleanField(
        default=False,
        help_text="Default public persona loaded on first visit (must have no required_roles)."
    )

    # Access control (empty = public persona; non-empty = authenticated persona)
    required_roles = models.ManyToManyField(
        AccessRole, blank=True, related_name="personas",
        help_text="Leave empty for a public persona. If set, user must hold at least one of these Keycloak roles."
    )

    # Catalogue curation
    include_all_permitted_layers = models.BooleanField(
        default=False,
        help_text="Show all layers the user is permitted to see (ignores curated categories/layers)."
    )
    categories = models.ManyToManyField(Category, blank=True, related_name="personas")
    layers = models.ManyToManyField(Layer, blank=True, related_name="personas")
    excluded_layers = models.ManyToManyField(
        Layer, blank=True, related_name="excluded_from_personas",
        help_text="Optional exclusions when selecting whole categories or all permitted layers."
    )

    # Default map state (SaveState FK + structured overrides)
    default_save_state = models.ForeignKey(
        SaveState, null=True, blank=True, on_delete=models.SET_NULL,
        related_name="personas"
    )
    default_layers = models.ManyToManyField(
        Layer, blank=True, related_name="default_for_personas"
    )
    default_base_layer = models.ForeignKey(
        BaseLayer, null=True, blank=True, on_delete=models.SET_NULL
    )
    default_center_lat = models.FloatField(null=True, blank=True)
    default_center_lng = models.FloatField(null=True, blank=True)
    default_zoom = models.IntegerField(null=True, blank=True)

    # Optional UI overrides
    ui_preset = models.CharField(
        max_length=100, blank=True, default="",
        help_text="Optional named UI preset key defined in frontend CLJS."
    )
    ui_overrides = models.JSONField(
        null=True, blank=True,
        help_text='Optional JSON: {"features_add": [...], "features_remove": [...], "layout": {...}}'
    )
```

> **Note on SQL Server (`mssql-django`)**: Verify `JSONField` support on the target SQL Server version / `mssql-django==1.5` during Phase 1 (Django 4.2 + `mssql-django` supports `JSONField` via `NVARCHAR(MAX)` with `ISJSON` check constraint; fall back to a validated `TextField` if needed for legacy SQL Server versions).

### 3.3 Access & Curation Filtering (`backend/catalogue/visibility.py`)

Centralize all visibility logic in one module so every viewset uses the exact same rules:

1. `get_request_roles(request) -> frozenset[str]`: extracts Keycloak roles from `request.user` (empty set for anonymous).
2. `permitted_personas(roles) -> QuerySet[Persona]`: active personas where `required_roles` is empty OR `required_roles__name__in=roles` (using `.distinct()`).
3. `resolve_persona(request) -> Optional[Persona]`:
   - Reads `?persona=<slug>` from query params.
   - If provided and not in `permitted_personas(roles)`, returns `403 Forbidden` (if authenticated) or `401 Unauthorized` (if anonymous and persona exists but requires auth) or `404` (if unknown slug).
   - If omitted, uses the default public persona if one exists; otherwise no persona curation (security filtering still applies!).
4. `permitted_layers(roles) -> QuerySet[Layer]`: layers where `allowed_roles` is empty OR `allowed_roles__name__in=roles` (using `.distinct()`).
5. `visible_layers(roles, persona) -> QuerySet[Layer]`:
   - Starts from `permitted_layers(roles)` (security is **always** enforced first — a persona can never leak a restricted layer the user lacks the role for).
   - If `persona` is present and `not persona.include_all_permitted_layers`:
     - Filters to `(category in persona.categories OR id in persona.layers)`.
   - Excludes `persona.excluded_layers`.

#### Cascading to Dependent Viewsets & Endpoints
Apply `visible_layers(roles, persona)` / `permitted_layers(roles)` consistently across every endpoint that returns `Layer` data or IDs:
- `LayerViewset` (`catalogue/viewsets.py`, `/api/layers/`)
- `CategoryViewset` (`catalogue/viewsets.py`, `/api/categories/`): return only categories containing at least one visible layer (or all curated categories).
- `KeyedLayerViewset` (`catalogue/viewsets.py`, `/api/keyedlayers/`): `layer__in=visible_layer_ids`.
- `RichLayerViewset` (`catalogue/viewsets.py`, `/api/richlayers/`): `layer__in=visible_layer_ids`, and filter prefetched `alternate_views`, `timeline`, and `side_by_side_views` to `layer__in=visible_layer_ids`.
- `DynamicPillViewset` (`catalogue/viewsets.py`, `/api/dynamicpills/`): filter prefetched `layers` to visible layers, and omit pills with zero visible layers.
- `RegionReportViewset` (`catalogue/viewsets.py`, `/api/regionreports/`): filter `Pressure` references to `visible_layer_ids`.
- **NHAT endpoints** (`backend/nhat/viewsets.py`, `backend/nhat/signals.py`): apply `permitted_layers(roles)` (and `visible_layers` if personas are ever enabled on NHAT) to `nhat.viewsets.LayerViewset` (`/api/nhat/layers/`) and NHAT's legend lookup (`nhat/viewsets.py:147`) for defense-in-depth and consistency across deployments.
- **`habitat` endpoints** (`backend/habitat/viewsets.py`):
  - `layer_legend`, `cql_filter_values`, `dynamic_pill_region_control_values`, `subset`: validate requested `layer_id` / `rich-layer-id` / `dynamic-pill-id` against `permitted_layers(roles)`.
  - `data_in_region` (`habitat/viewsets.py:1435`): intersect returned `layer_ids` with `permitted_layers(roles)` (or `visible_layers` when `?persona=` is supplied).
  - `region_report_data` (`habitat/viewsets.py:1324`): filter serialized `Layer` records through `permitted_layers(roles)`.
- **`SaveStateView`** (`backend/catalogue/views.py:7`): require `?id=<uuid>` on `GET /api/savestates` (return `400` or empty list when omitted) rather than listing every `SaveState` row, which would otherwise leak restricted layer IDs embedded in `hashstate`.
- **Restricted-link helper endpoint**: `POST /api/layers/check-restricted/` accepting `{"layer_ids": [...]}` and returning a single boolean `{"any_restricted": true|false}` (true if at least one ID exists in DB and is not permitted for the caller). Avoids false positives on deleted layers without acting as a per-ID existence oracle.

### 3.4 Caching Strategy
1. **Generation-counter keys for `LayerViewset` and `nhat.viewsets.LayerViewset`**:
   - The configured cache backend (`settings.py:189`) is `DatabaseCache`, which does not support wildcard/pattern deletion.
   - Store a lightweight integer generation counter in cache (e.g., `catalogue_cache_gen`, defaulting to `1`) and include it in every variant key:
     - `f"layer_list:g{gen}:{persona_slug or 'none'}:{hash_of_sorted_roles}"`
     - `f"nhatlayer_list:g{gen}:{persona_slug or 'none'}:{hash_of_sorted_roles}"`
   - **Extend** existing `catalogue/signals.py` (which currently calls `cache.delete("layer_list")` on `Layer` `post_save`/`post_delete`) and `nhat/signals.py` to bump `catalogue_cache_gen` on:
     - `post_save` / `post_delete` of `Layer`, `Persona`, `AccessRole`
     - `m2m_changed` on `Layer.allowed_roles`, `Persona.required_roles`, `Persona.layers`, `Persona.categories`, `Persona.excluded_layers`.
2. **Replace `@cache_page` on layer-gated `habitat` views**:
   - `layer_legend`, `cql_filter_values`, and `dynamic_pill_region_control_values` currently use `@cache_page(60 * 15)` keyed only on URL, which would cache the first caller's response across different roles.
   - Do **not** use `Vary: Authorization` (short-lived per-user JWTs would destroy hit rates and bloat `django_cache`). Instead, remove `@cache_page` from those three views, run the fast `permitted_layers(roles)` check first, and cache the expensive upstream GeoServer/ArcGIS result *inside* the view keyed by `layer_id` / `rich_layer_id` / `dynamic_pill_id` (all authorized callers share one warm cache entry; unauthorized callers get `403`/`404` immediately). `site_configuration` has no restricted data and keeps `@cache_page`.

### 3.5 Persona API Endpoint
Register `PersonaViewset` (`ReadOnlyModelViewSet`) at `/api/personas/`:
- Returns all `permitted_personas(roles)` ordered by `sort_key, name`.
- Serialized payload per persona (`is_public` is derived in the serializer as `not required_roles`):
  ```json
  {
    "slug": "researcher",
    "name": "Marine Researcher",
    "description": "...",
    "icon": "science",
    "is_default": false,
    "is_public": false,
    "default_map_state": {
      "save_state_hash": "<optional hashstate from linked SaveState>",
      "layer_ids": [12, 34],
      "base_layer_id": 2,
      "center": [-42.88, 147.33],
      "zoom": 7
    },
    "ui_preset": "researcher",
    "ui_overrides": {
      "features_add": [],
      "features_remove": [],
      "layout": {}
    }
  }
  ```
- Also consider a lightweight `GET /api/auth/me/` returning `{authenticated, username, name, email, roles}` for debugging and UI display (or derive directly from the ID token in the SPA).

### 3.6 Django Admin (`backend/catalogue/admin.py`)
- Register `AccessRole` and `Persona` with `filter_horizontal` / `autocomplete_fields` for `categories`, `layers`, `excluded_layers`, `default_layers`, `required_roles`.
- Add admin validation warnings (e.g., warn if a public persona includes a restricted layer, or if multiple personas have `is_default=True`).

---

## 4. Frontend Design (`frontend/`)

### 4.1 Deployment Feature Flags (`config/deployments.cljs`)
Add two new feature keywords to `all-features` (and keep the Feature Variations table in `frontend/docs/configuration-driven-refactor-proposal.md` in sync):
- `:feature/personas`
- `:feature/authentication`

Deployments opt in explicitly (e.g., `tmag-kiosk` omits both). Register handlers for both in `handlers/registry.cljs` following the existing per-feature handler map pattern.

### 4.2 Keycloak OIDC Client (`src/cljs/imas_seamap/auth/oidc.cljs`)
- Add `oidc-client-ts` to `frontend/package.json` (lightweight, framework-agnostic, TypeScript-native OIDC + PKCE client with silent token renewal).
- Responsibilities:
  - Initialize `UserManager` dynamically from the runtime `/api/auth/config/` response (`authority`, `client_id`, `redirect_uri`, `post_logout_redirect_uri`, `response_type: "code"`, `scope: "openid profile email offline_access"` or Keycloak refresh-token-enabled public client).
  - **Refresh tokens & CSP**: Configure the Keycloak public client to issue **refresh tokens** (do not rely on hidden-iframe silent renewal, which breaks under third-party cookie blocking when Keycloak is on another origin). Ensure the **static SPA host's CSP** (separate from Django's `django-csp` settings) includes the Keycloak origin in `connect-src`.
  - **Full-page redirect round-trips**: Before *any* sign-in or sign-out redirect to Keycloak, encode the current app state via `persisted_state.cljs` into `sessionStorage`. On return (`signinRedirectCallback()` / post-logout), clean query params via `history.replaceState` and restore the stashed state as a hash-state (subject to layer reconciliation on sign-out).
  - Handle silent renewal (`automaticSilentRenew: true`) and dispatch `[:auth/token-updated ...]` / `[:auth/session-expired]` into re-frame.
  - Expose `sign-in!`, `sign-out!`, and current `access-token` to re-frame effects.
- **HTTP Authorization header injection**:
  - Centralize API request construction (in `events.cljs` / ajax helper) so every backend API request automatically attaches `{"Authorization" (str "Bearer " token)}` when an access token is present, and appends `?persona=<slug>` to catalogue endpoints when a persona is active.
  - On `401` from the API, attempt silent renewal once; if that fails, clear auth state and notify the user.

### 4.3 Effective Configuration, Handler Superset & UI Overrides (`subs/features.cljs`, `config/personas.cljs`, `handlers/registry.cljs`)
- **Persona-allowable feature superset**: Because `register-for-deployment!` in `handlers/registry.cljs` registers handlers once at boot (with order-dependent overrides), each deployment declares an optional `:persona-features` superset (defaulting to its `:features`). `register-for-deployment!` registers handlers for `(into (:features cfg) (:persona-features cfg))` at boot, and persona `:features-add` overrides are constrained to that registered superset so no event is ever dispatched without a handler.
- Define named CLJS UI presets in a new `imas-seamap.config.personas` namespace:
  ```clojure
  (def ui-presets
    {"simplified" {:features-remove #{:feature/transect-control :feature/data-download}
                   :layout {:left-drawer {:tabs [:catalogue :active-layers]}}}
     ...})
  ```
- Introduce a pure helper `(effective-config db)` (and layer-3 subscription `:effective/config`) combining:
  1. `:deployment/config` (base)
  2. Active persona's named `ui-preset` (if any)
  3. Active persona's JSON `ui-overrides` (`features_add` intersected with the deployment's registered superset, `features_remove`, `layout` deep-merge)
- **Update both subscriptions AND direct `app-db` readers**:
  - Point `:feature/enabled?`, `:feature/all`, `:feature/disabled?` (in `subs/features.cljs`) and layout subscriptions at `:effective/config`.
  - Update direct `[:deployment-config :features]` callers (`persisted_state.cljs` `encode-state` / `ajax-loaded-info`, `events.cljs` `merge-state` / `load-hash-state` / `initialise-layers`, and `map/utils.cljs`) to read via `(effective-features db)` so persistence, hash parsing, and boot requests stay consistent with UI overrides.
- **Lazy boot-data loading**:
  - Track `:boot/loaded-features` in `app-db`.
  - When switching to a persona whose `:effective/config` enables a feature in `boot/feature-contributions` (e.g., `:feature/state-of-knowledge`, `:feature/featured-maps`, `:feature/hazard-layers`) that is not yet in `:boot/loaded-features`, dispatch its `:requests` and `:dispatch-on-start` events on demand and mark it loaded.

### 4.4 Boot Flow, Persona Switching & Default Map State (`boot.cljc`, `events.cljs`)
- **Restructured boot sequence (`boot.cljc`)**:
  Today `:load-hash-state` runs in parallel with `:initialise-layers` once `:construct-urls` is seen. When `:feature/authentication` or `:feature/personas` is enabled, `boot.cljc` must sequence persona resolution *before* `:initialise-layers`:
  1. Complete any pending OIDC redirect callback (`signinRedirectCallback`) and load existing OIDC session if present; restore any stashed pre-redirect state from `sessionStorage`.
  2. Fetch `/api/auth/config/` (if `:feature/authentication`) and `/api/personas/` (if `:feature/personas`).
  3. Resolve encoded state (URL `?save=` shortcode → fetch `SaveState`, URL `#hash`, or autosaved `seamap-app-state` in `localStorage`) to extract any encoded `[:personas :active-slug]` **before** issuing `?persona=` catalogue requests.
  4. Determine initial persona in strict precedence order:
     1. Persona slug inside URL `#hash` / `?save=` `SaveState` (if restricted & user is signed out, record `:personas/pending-restricted-link` to trigger sign-in prompt).
     2. Persona slug inside autosaved `seamap-app-state` in `localStorage` (beats the standalone persona key so autosaved state stays self-consistent).
     3. Standalone `localStorage` persona slug (only on a truly fresh boot with no autosaved state, if still permitted).
     4. Persona with `is_default: true` from `/api/personas/`.
  5. Fetch catalogue endpoints (`/api/layers/?persona=...`, `richlayers`, `dynamicpills`, `keyedlayers`, `categories`, etc.).
  6. On a **truly fresh boot** (no URL hash, no `SaveState`, no autosaved `seamap-app-state`), apply the active persona's `default_map_state`:
     - If `save_state_hash` is present, parse and merge it via `persisted_state.cljs`, running the same layer-visibility reconciliation in case a privileged curator authored it with restricted layers.
     - Apply any explicit structured overrides (`layer_ids`, `base_layer_id`, `center`, `zoom`) on top.
     - Fall back to `:keyed-layers :startup` only if the persona defines neither `save_state_hash` nor `default_layers`.
- **Switching personas mid-session**:
  1. Update active persona slug in `app-db` and standalone `localStorage`.
  2. Re-fetch catalogue endpoints with `?persona=<new-slug>`.
  3. **Preserve current map position (center/zoom) and active layers**, reconciling once the new catalogue arrives via a pure (non-Leaflet) reconciliation helper:
     - Keep active layers whose IDs exist in the new catalogue; drop layers no longer visible/permitted (and show a subtle toast/notice if any active layers were removed).
  4. Apply new `:effective/config` (and lazily fetch any newly enabled feature boot-data).
- **Unified Reset (`:control/reset` / "Reset to persona defaults")**:
  - Unify the existing `:control/reset` (`re-boot` in `events.cljs:134`) and the Persona menu's "Reset to persona defaults" action: when `:feature/personas` is enabled and an active persona is present, reset applies the active persona's `default_map_state` (falling back to `:keyed-layers :startup` only if the persona defines no default layers or `default_save_state`) and clears `seamap-app-state` from `localStorage`.
- **Sign-out**:
  - Stash current state in `sessionStorage`, perform Keycloak logout redirect (or local sign-out), then on return re-fetch `/api/personas/`.
  - If the active persona is no longer permitted, fall back to the default public persona.
  - Re-fetch catalogue without Bearer token and immediately prune any active restricted layers from `app-db` and Leaflet.

### 4.5 Persistence & Shared Links (`persisted_state.cljs`)
- Add `[:personas :active-slug]` as a `:feature/personas` contribution in `persisted_state.cljs` so shared URLs and `SaveState`s carry the persona.
- When loading a hash/`SaveState` while signed out (and `:feature/authentication` is enabled):
  - **Primary signal**: the encoded persona slug is not in `/api/personas/` (or `?persona=<slug>` returns `401`).
  - **Secondary signal**: the persona is public/absent, but active layer IDs in the hash are missing from the public catalogue — call `POST /api/layers/check-restricted/` with the missing IDs so deleted layers do **not** trigger false-positive sign-in prompts.
  - If either signal indicates restricted content, display a clear non-blocking modal/banner:
    - *"This shared map includes a restricted persona or layers. Sign in to view them, or continue with public layers only."*
    - **Sign in**: stashes the target hash/`SaveState` in `sessionStorage`, redirects to Keycloak, and restores & applies it on callback.
    - **Continue**: gracefully drops inaccessible layers and stays in the default public persona.

### 4.6 UI Components (`views.cljs`, `config/components.cljs`)
- **Top-right Persona / Account control** (registered as a layout control, e.g., `:control/persona-account` in `:layout -> :controls -> :top-right`):
  - Shows active persona badge/name and (when `:feature/authentication` is enabled) Sign In button or signed-in user avatar/menu.
  - Dropdown/popover lists:
    - Available personas (grouped or badged as Public vs. Authenticated) with descriptions.
    - **"Reset to persona defaults"** button.
    - **Sign in / Sign out** action.
- **Welcome overlay** (optional enhancement):
  - When `:feature/personas` is enabled and multiple personas exist, optionally display persona cards in the welcome dialog so new users can see and switch personas immediately.

---

## 5. Local Development & Testing

### 5.1 Docker Compose Keycloak Profile (`docker-compose.yml`)
- Add a `keycloak` service under `profiles: ["auth"]` (so `docker compose up` remains fast and unchanged by default, and `docker compose --profile auth up` starts Keycloak on e.g. `http://localhost:8080`).
- Mount a version-controlled realm export JSON (e.g., `backend/docker/keycloak/seamap-dev-realm.json`) imported via `--import-realm` containing:
  - Realm `seamap-dev`
  - Public SPA client `seamap-spa` (PKCE enabled, redirect URIs `http://localhost:3451/*`, web origins `http://localhost:3451`)
  - Sample roles (e.g., `seamap-researcher`, `seamap-manager`)
  - Sample dev users with known passwords for local testing.
- Document env vars (`OIDC_ENABLED`, `OIDC_ISSUER`, `OIDC_CLIENT_ID`, `OIDC_SCOPES`, `OIDC_AUDIENCE`, `OIDC_JWKS_URL`) in `.env.example` and `DOCKER.md`.

### 5.2 Automated Testing
- **Backend (`python manage.py test` on SQLite, plus SQL Server check)**:
  - Unit tests in `webapp/tests.py`, `catalogue/tests.py`, `habitat/tests.py`, `nhat/tests.py` using Django's `TestCase` / DRF `APITestCase` (no `pytest` dependency needed).
  - Verify `JSONField` migrations and queries against a real SQL Server instance during Phase 1.
  - Test coverage:
    - `KeycloakJWTAuthentication` (valid JWT with RSA test keypair, expired JWT, bad issuer/audience, missing header, role claim extraction, `custom_exception_handler` 401/403 payloads).
    - `visibility.py` and all catalogue / `habitat` / `nhat` endpoints:
      - Anonymous user cannot see restricted layers, rich layers, dynamic pills, keyed layers, `data_in_region` IDs, `region_report_data`, or `nhat` layers — even if explicitly requesting `?persona=` of a restricted persona (`401`/`403`).
      - Authenticated user with role A sees role A's layers/personas, not role B's.
      - Persona curation (category selection, individual layer selection, exclusions, `include_all_permitted_layers`).
      - Generation-counter cache isolation & invalidation across `post_save`/`post_delete`/`m2m_changed`, and post-auth caching on `layer_legend`/`cql_filter_values`/`dynamic_pill_region_control_values`.
      - `GET /api/savestates` without `?id=` blocked; `POST /api/layers/check-restricted/` returns `false` for deleted IDs and `true` for restricted IDs.
- **Frontend (`shadow-cljs` node `:test` build)**:
  - Keep persona-switch layer reconciliation and effective-config merging in pure (non-Leaflet, non-`map.*`) namespaces so they run under the node `:test` target.
  - Unit tests for `:effective/config` merging (deployment base + named CLJS preset + JSON overrides constrained to registered superset).
  - Unit tests for `persisted_state.cljs` round-tripping `[:personas :active-slug]`.
  - Unit tests for `boot.cljc` restructured persona-first boot flow & lazy-load diffing.
  - Unit tests for layer reconciliation on persona switch, `default_save_state` load, and sign-out.

---

## 6. Phased Implementation Roadmap

### Phase 1: Backend Auth & Data Model
- [x] Add `PyJWT[crypto]` to `backend/base_requirements.txt`.
- [x] Implement `KeycloakJWTAuthentication`, set `REST_FRAMEWORK['DEFAULT_AUTHENTICATION_CLASSES']`, verify `custom_exception_handler` for 401/403, and add `/api/auth/config/`.
- [x] Add `AccessRole`, `Persona`, and `Layer.allowed_roles` models + migrations (verify `JSONField` on SQL Server).
- [x] Register models in Django Admin with clean UX and validation.
- [x] Add optional `keycloak` profile (with refresh-token-enabled public client), dev realm JSON to `docker-compose.yml`, and a tracked `.env.example`.

### Phase 2: Server-Side Catalogue Filtering & Caching
- [x] Implement `backend/catalogue/visibility.py` (`permitted_personas`, `resolve_persona`, `permitted_layers`, `visible_layers`).
- [x] Wire `PersonaViewset` (`/api/personas/`), `POST /api/layers/check-restricted/`, `?id=` requirement on `SaveStateView`, and `?persona=<slug>` / `permitted_layers` filtering into `catalogue`, `habitat` (including `data_in_region` and `region_report_data`), and `nhat` viewsets.
- [x] Replace `"layer_list"` / `"nhatlayer_list"` cache keys with generation-counter `(gen, persona, roles)` keys invalidated on `post_save`/`post_delete`/`m2m_changed`; replace `@cache_page` on `layer_legend`, `cql_filter_values`, and `dynamic_pill_region_control_values` with post-auth internal caching.
- [x] Add comprehensive `manage.py test` unit & API tests.

### Phase 3: Frontend OIDC Auth & Effective Config
- [x] Add `oidc-client-ts` and implement `imas_seamap.auth.oidc` (init from `/api/auth/config/`, PKCE + refresh-token renewal, `sessionStorage` state stash/restore across login & logout redirects).
- [x] Inject `Authorization: Bearer` header and `?persona=` query param into API requests.
- [x] Add `:feature/personas` & `:feature/authentication` to `deployments.cljs` (`all-features`) and `configuration-driven-refactor-proposal.md`; support `:persona-features` superset in `handlers/registry.cljs`.
- [x] Implement `imas_seamap.config.personas` (named UI presets) and `(effective-config db)` / `:effective/config`; update `subs/features.cljs`, layout subs, and direct `[:deployment-config :features]` readers (`persisted_state.cljs`, `events.cljs`, `map/utils.cljs`).
- [x] Implement lazy loading of `boot/feature-contributions` when a persona enables a feature in the registered superset not yet loaded.

### Phase 4: Frontend Persona Lifecycle, UX & Sharing
- [x] Restructure `boot.cljc` to resolve OIDC session & extract persona slug (URL hash/`SaveState` > autosaved `seamap-app-state` > standalone `localStorage` > default public persona) before `:initialise-layers`, applying reconciled `default_map_state` on truly fresh boot.
- [x] Implement mid-session persona switching (server re-fetch + preserve map view + pure layer-reconciliation helper) and unify `:control/reset` (`re-boot`) with "Reset to persona defaults".
- [x] Add top-right `:control/persona-account` UI component and optional welcome-overlay persona showcase.
- [x] Add `[:personas :active-slug]` to `persisted_state.cljs` and build the restricted-link sign-in prompt (using persona `401` + `/api/layers/check-restricted/`).
- [x] Add node `:test` unit tests and end-to-end verification against the local Docker Compose Keycloak realm.

---

## 7. Future Extensions (Out of Scope for Initial Rollout)
- **Data-plane protection**: Authenticated WMS/WFS/tile proxy in Django (or GeoServer OIDC plugin forwarding the same Keycloak Bearer JWT) for layers whose upstream endpoints cannot be publicly reachable.
- **User-owned saved states**: Associating `SaveState` records with Keycloak `sub` so authenticated users can manage a personal list of saved maps.
- **Per-persona branding**: Extending `Persona` to override welcome copy or labels if deployments later need persona-specific messaging.
