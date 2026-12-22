#!/usr/bin/env bash
# Seed GeoServer demo data (if empty) and apply Seamap's Keycloak OIDC +
# topp:tasmania_roads layer security configuration before starting GeoServer.
set -euo pipefail

DATA_DIR="${GEOSERVER_DATA_DIR:-/opt/geoserver_data}"
SEED_DIR="/opt/seamap-geoserver-seed/security"

export GEOSERVER_PUBLIC_URL="${GEOSERVER_PUBLIC_URL:-http://localhost:8085/geoserver}"
export GEOSERVER_OIDC_CLIENT_ID="${GEOSERVER_OIDC_CLIENT_ID:-seamap-spa}"
export GEOSERVER_OIDC_PUBLIC_REALM_URL="${GEOSERVER_OIDC_PUBLIC_REALM_URL:-http://localhost:8080/realms/seamap-dev}"
export GEOSERVER_OIDC_INTERNAL_REALM_URL="${GEOSERVER_OIDC_INTERNAL_REALM_URL:-http://keycloak:8080/realms/seamap-dev}"

mkdir -p "$DATA_DIR"
if [ ! -f "$DATA_DIR/global.xml" ]; then
    echo "seamap-geoserver: initializing $DATA_DIR from built-in GeoServer demo data"
    cp -r "${CATALINA_HOME}/webapps/geoserver/data/"* "$DATA_DIR/"
fi

echo "seamap-geoserver: applying Keycloak OIDC security & topp:tasmania_roads ACL"
mkdir -p "$DATA_DIR/security/role/default" "$DATA_DIR/security/filter/keycloak-oidc"
cp "$SEED_DIR/role/default/roles.xml" "$DATA_DIR/security/role/default/roles.xml"
cp "$SEED_DIR/layers.properties" "$DATA_DIR/security/layers.properties"
cp "$SEED_DIR/config.xml" "$DATA_DIR/security/config.xml"
envsubst < "$SEED_DIR/filter/keycloak-oidc/config.xml.tmpl" > "$DATA_DIR/security/filter/keycloak-oidc/config.xml"

exec /opt/startup.sh
