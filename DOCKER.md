# Running Seamap with Docker

A containerised development setup so a new machine only needs Docker — no local
Python, GDAL/ODBC, Node, Yarn, or Java required.

It runs the same two dev processes you'd run by hand:

| Service    | Command (in container)              | URL                     |
|------------|-------------------------------------|-------------------------|
| `backend`  | `python manage.py runserver`        | http://localhost:8000   |
| `frontend` | `yarn watch` (shadow-cljs)          | http://localhost:3451   |

The backend connects to the **remote SQL Server** configured through
environment variables. There is no local database container — if the DB is on
the UTAS network you must be on the VPN.

## One-time setup

1. Install [Docker Desktop](https://www.docker.com/products/docker-desktop/)
   (or Docker Engine + Compose v2).

2. Create your `.env` file from the template and fill in the DB credentials
   (ask a team member for the host / user / password):

   ```sh
   cp .env.example .env
   ```

   `docker compose` passes these values into the backend container and
   bind-mounts `backend/webapp/local_settings.py.example` (read-only) over
   `/app/webapp/local_settings.py` inside the container, so any hand-maintained
   host `local_settings.py` is left untouched and Docker always reads from `.env`.

## Start everything

```sh
docker compose up --build
```

The first build is slow (compiling native deps, downloading the ODBC driver and
JVM, and `yarn install`). Later starts are fast — dependencies are cached in the
image and in named volumes.

- Backend: http://localhost:8000
- Frontend: http://localhost:3451
- shadow-cljs nREPL: `localhost:8777` (connect your editor here)
- shadow-cljs dashboard: http://localhost:9630 (also serves the hot-reload
  websocket — if you ever see "Reconnecting …" in the browser, this port isn't
  reachable)

Source code on the host is bind-mounted into both containers, so edits trigger
live reload exactly like running the servers locally.

Stop with `Ctrl-C`, or run detached with `docker compose up -d` and stop with
`docker compose down`.

## Local Keycloak & GeoServer (optional)

To develop or test authentication, personas, and role-secured WMS layers locally,
start the optional `auth` profile:

```sh
docker compose --profile auth up
```

This starts:
- **Keycloak** at http://localhost:8080 (admin console: `admin` / `admin`)
  with a pre-seeded `seamap-dev` realm (`backend/docker/keycloak/seamap-dev-realm.json`)
  containing the `seamap-spa` public client (PKCE + refresh tokens enabled) and
  sample users (`researcher`/`researcher`, `manager`/`manager`, `poweruser`/`poweruser`).
- **GeoServer 3.0** at http://localhost:8085/geoserver (admin UI: `admin` / `geoserver`)
  with the `sec-oidc` extension in Resource Server mode (`backend/docker/geoserver/`),
  mapping Keycloak's `seamap-researcher` role → `SEAMAP_RESEARCHER` and restricting
  the built-in `topp:tasmania_roads` demo layer (`layers.properties`) to that role.

Enable them in `.env` by setting `KEYCLOAK_ENABLED=True` and uncommenting the
`KEYCLOAK_*` and `INTERNAL_SERVER_URL_REWRITES` variables from `.env.example`,
restart `backend`, and seed the secret layer + `researcher` persona into Django:

```sh
docker compose exec backend python manage.py seed_secret_dev_layer
```

## Local SQL Server (optional)

To run against a local SQL Server container instead of the remote UTAS database
(handy for offline development or testing migrations before touching staging),
start the optional `db` profile (combine with `--profile auth` for Keycloak too):

```sh
docker compose --profile db up -d sqlserver
```

### Seeding from the testing database

1. **Dump from the testing database** (while `.env` still points at the remote
   testing DB, and excluding unmanaged SQL views and auto-generated Django tables
   that cause FK / duplicate-key errors on `loaddata`):

   ```sh
   docker compose exec backend python manage.py dumpdata \
     webapp.SiteConfiguration \
     catalogue \
     --exclude catalogue.AmpDepthZones \
     --exclude catalogue.SquidleAnnotationsDataView \
     --indent 2 \
     -o /app/dev_dump.json
   ```

   *(Add `--exclude catalogue.SaveState` if you don't want historical saved
   states, or `--exclude catalogue.SquidleAnnotationsData` to keep the dump
   smaller.)*

2. **Create the local database** inside the `sqlserver` container:

   ```sh
   docker compose exec sqlserver /opt/mssql-tools18/bin/sqlcmd \
     -S localhost -U sa -P "${LOCAL_DB_PASSWORD:-SeamapDev!123}" -C \
     -Q "IF DB_ID('seamap') IS NULL CREATE DATABASE [seamap];"
   ```

3. **Point `.env` at the local container** and restart `backend`:

   ```dotenv
   DB_HOST=sqlserver
   DB_NAME=seamap
   DB_USER=sa
   DB_PASSWORD=SeamapDev!123
   ```

   ```sh
   docker compose --profile db up -d backend
   ```

4. **Run migrations, create the cache table, load the fixture, and create a local admin**:

   ```sh
   docker compose exec backend python manage.py migrate --run-syncdb
   docker compose exec backend python manage.py createcachetable
   docker compose exec backend python manage.py loaddata /app/dev_dump.json
   docker compose exec backend python manage.py createsuperuser
   ```

   *(Note: `--run-syncdb` is required because `webapp` has no `migrations/`
   directory, so plain `migrate` skips creating `webapp_siteconfiguration`. If
   the `sql` app's `RunSQL` migrations expect spatial/transect tables that only
   exist in the remote DB, migrate the ORM apps individually and finish with
   `migrate --run-syncdb`.)*

## Frontend assets (first checkout)

`yarn watch` only compiles ClojureScript. On a fresh checkout you also need to
build the CSS and the Leaflet web worker once (and after changing them):

```sh
docker compose exec frontend yarn build-css
docker compose exec frontend yarn build-js
docker compose exec frontend yarn build-blueprint-css
docker compose exec frontend yarn build-worker
```

## Handy commands

```sh
# Django management commands
docker compose exec backend python manage.py <command>

# A shell in either container
docker compose exec backend bash
docker compose exec frontend bash

# Rebuild after changing a Dockerfile or dependency manifest
docker compose build backend
docker compose build frontend

# Reset cached frontend deps (node_modules + Maven cache)
docker compose down -v
```

## Notes / troubleshooting

- **DB connection refused / timeout:** confirm you're on the UTAS VPN and that
  the host/credentials in `.env` are correct. Docker reaches the network
  through your host, so the VPN must be up on the host machine.
- **Changed `.env` but the backend didn't pick it up:** `env_file` values are
  read into the container at start, so restart the backend
  (`docker compose up -d backend`). If you'd already started once, the seeded
  `backend/webapp/local_settings.py` still reads from the (new) environment, so
  no need to delete it — but you can, and it'll be re-seeded on next start.
- **Frontend dep not found after a change (e.g. `node-sass: not found`):** the
  `frontend_node_modules` named volume is only seeded from the image the first
  time it's created, so it keeps shadowing the image with stale modules even
  after `docker compose build frontend`. Recreate the volume to pick up the new
  dependencies:

  ```sh
  docker compose down -v        # drops node_modules + Maven cache volumes
  # or just the frontend deps volume:
  docker volume rm seamap_frontend_node_modules
  ```
- These images target local development only (`DEBUG=True`, the Django dev
  server). They are not hardened for production.
