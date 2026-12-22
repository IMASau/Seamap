# 02. Personas and Authentication

## Status

Proposed (2026-12-15)

## Overview

Seamap deployments currently serve a single, unauthenticated view of the layer catalogue and UI per deployment (configured statically in `frontend/src/cljs/imas_seamap/config/deployments.cljs`, backed by unauthenticated read-only Django REST Framework viewsets).

We want to support **personas** and **authentication** across deployments:

- **Public personas** that anonymous users can freely select to tailor the catalogue and default map view to their workflow.
- **Authenticated personas** unlocked via **OIDC** roles/groups (e.g. Microsoft Entra ID, Auth0, Keycloak) that expose restricted layers and optionally adjust UI features/layout.

Personas in some sense are a justification for authentication, but are useful in their own right. AusSeabed has adopted this form of UI.

See [docs/personas-and-authentication-plan.md](../docs/personas-and-authentication-plan.md) for the full design and phased implementation plan.

## Decisions

### 1. Authentication: Provider-Agnostic SPA OIDC (Authorization Code + PKCE) → Bearer JWTs

- The ClojureScript SPA performs OIDC **Authorization Code + PKCE** directly against any compliant OIDC provider (Keycloak in local dev; MS Entra ID, Auth0, etc. in staging/prod) and attaches `Authorization: Bearer <access_token>` to Django API requests.
- Django DRF (`OIDCJWTAuthentication`) validates JWTs statelessly against the provider's JWKS endpoint (auto-discovered from `{OIDC_ISSUER}/.well-known/openid-configuration`, or overridden via `OIDC_JWKS_URL` for split-horizon Docker networking) and extracts role/group claims (`OIDC_ROLE_CLAIMS`).
- **No Django `User` / `Group` database sync** is required for catalogue access; OIDC roles map directly onto `Persona.required_roles` in Django.
- Public OIDC settings (`authority`, `client_id`, `scope`, optional `audience`, `enabled` flag) are served by Django at runtime so a single frontend bundle works across dev, staging, production, and different OIDC providers.

### 2. Hybrid Persona Definitions (Django DB/Admin + CLJS UI Presets)

- Personas, catalogue visibility, and default map state live in **Django DB/Admin** alongside the layer catalogue so curators can manage them without rebuilding the frontend.
- Optional UI overrides (`:features` and `:layout`) use **named CLJS presets** referenced by key from the Django `Persona`, plus optional JSON `:features-add` / `:features-remove` and `:layout` overrides merged reactively onto the deployment config.
- Because `handlers/registry.cljs` registers handlers once at boot, each deployment declares its persona-allowable feature superset at boot and persona overrides are constrained to that superset. If a persona enables a feature in that superset whose `boot.cljc` `feature-contributions` have not been fetched yet, those requests are loaded lazily.

### 3. Security Separated from Curation, Enforced Server-Side

- **Security** and **curation** are modeled separately:
  - `Layer` defaults to public, or may be marked restricted to specific OIDC roles (`Layer.allowed_roles`).
  - Each `Persona` curates its catalogue by selecting `Category`s and/or individual `Layer`s, or by opting into "all permitted layers".
- **Access control scope**: Initial enforcement is at the **Django catalogue API** level (omitting restricted layers and dependent `RichLayer`, `DynamicPill`, `KeyedLayer`, `habitat`, and `nhat` entries unless authorized), structured so WMS/tile proxying can be added later without changing the persona model.
- **Server-side filtering**: Catalogue endpoints accept `?persona=<slug>` and filter on the server, re-fetching on persona switch or sign-in/sign-out. Response caches (such as `LayerViewset`'s `"layer_list"` and NHAT's `"nhatlayer_list"`) are keyed by `(generation, persona_slug, authorized_role_set)` so invalidation works on `DatabaseCache`.

### 4. Default Map State & Mid-Session Switching

- A `Persona`'s default map state supports both an optional FK to `SaveState` (for visual authoring via Share) and explicit structured overrides (default active layers, base layer, center, zoom).
- Deployments opt in via `:feature/personas` and `:feature/authentication` in `deployments.cljs`.
- On fresh boot, the app loads the default public persona immediately, exposing a top-right Persona / Account control (and optional showcase in the welcome overlay).
- **Switching personas mid-session preserves the current map position and active layers**, dropping only layers that are no longer visible/permitted; an explicit **"Reset to persona defaults"** action applies the persona's default map state.
- Active persona is persisted in `localStorage` and encoded in shared URLs / `SaveState`s (`persisted_state.cljs`). Opening a shared link that requires a restricted persona or layer while signed out prompts the user to sign in, with graceful fallback (dropping inaccessible layers) if declined.

### 5. Local Development

- `docker-compose.yml` includes optional local `keycloak` and `geoserver` services (under the `auth` Compose profile with a pre-configured dev realm, client, roles, and role-secured `topp:tasmania_roads` WMS layer), while Seamap itself uses generic `OIDC_*` configuration and remains provider-agnostic.

## Discussion and Tradeoffs

- **SPA Bearer JWT vs. Django session BFF**: SPA PKCE + Bearer JWT avoids cross-origin `SameSite` cookie and CSRF friction between the static frontend and Django API (including local dev on separate ports) and keeps the API stateless. Tradeoff: tokens are managed in browser memory/sessionStorage via a standard OIDC library (e.g., `oidc-client-ts`), the public Keycloak client must issue refresh tokens (since iframe silent renewal breaks under third-party cookie blocking), and the static SPA host's CSP must allow `connect-src` to Keycloak.
- **Server-side `?persona=` filtering vs. client-side filtering**: Re-fetching catalogue endpoints on persona switch adds a short network round-trip, but keeps Django as the single source of truth for both security and curation across `Layer`, `Category`, `RichLayer`, `DynamicPill`, and `KeyedLayer`, avoiding duplicated filtering logic in ClojureScript.
- **Catalogue-level gating vs. tile proxying**: Gating the catalogue API first delivers immediate value with minimal infrastructure risk and no tile-latency penalty. It does not prevent someone who already knows a public GeoServer URL from querying it directly; the design preserves a clean seam to introduce authenticated WMS/tile proxying later if strict data-plane enforcement is required.
- **Preserving map state on persona switch**: Keeps users from losing exploratory work (and makes Keycloak redirect round-trips seamless), at the cost of requiring a clear "Reset to persona defaults" affordance when users want the persona's curated starting view.

## References

- [Personas and Authentication Plan](../docs/personas-and-authentication-plan.md)
- [Configuration-Driven Architecture Refactor Proposal](../frontend/docs/configuration-driven-refactor-proposal.md)
- [01. Subscription Handler Registration](./01-sub-handler-registration.md)
