#!/bin/bash
#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html

# Provisions the Keycloak environment the Bearer JWT Keycloak suite runs
# against and starts the container. Nothing in a test run does this, so run it
# once beforehand and leave the container up; it can serve any number of runs.

set -euo pipefail

NETCONF_PROJECT_DIR="$(readlink -f "$(dirname "${BASH_SOURCE[0]}")/../..")"
KEYCLOAK_VARIABLES_DIR="$NETCONF_PROJECT_DIR/tests/variables/oauth/keycloak"

# Everything generated here lands under one directory so it can be told apart
# from anything else in /tmp and removed in one go. Exported so the compose
# file resolves its bind mount to the same place.
export KEYCLOAK_DIR="${KEYCLOAK_DIR:-/tmp/pytest-keycloak}"

# Read from the same variable as the Keycloak test suite, so one override
# moves both, e.g. when something else already holds 8080. Exported so the
# compose file passes the same port to Keycloak.
export KEYCLOAK_PORT="${KEYCLOAK_PORT:-8080}"
# Checked up front so a typo fails here with a clear message rather than as a
# Keycloak start-up error.
if ! [[ "$KEYCLOAK_PORT" =~ ^[0-9]{1,5}$ ]]; then
    echo "KEYCLOAK_PORT must be a port number, got '$KEYCLOAK_PORT'" >&2
    exit 1
fi

# Keycloak imports the realm and creates its admin user before it opens the
# HTTP port, so the port answering means the realm is ready. A cold start-dev
# takes tens of seconds, more when the image has to be pulled first.
STARTUP_TIMEOUT=120

# Fixed in the compose file too, so a container left by an earlier run can be
# removed by name. Compose can only find it while the directory holding the
# compose file survives, and that is the directory this script deletes.
CONTAINER_NAME="pytest-keycloak"

# Written into KEYCLOAK_DIR once it has been created, and the only thing that
# makes the directory removable on the next run.
MARKER_FILE=".provisioned-by-start_keycloak"

if ! command -v docker >/dev/null 2>&1; then
    echo "docker is required but was not found on PATH" >&2
    exit 1
fi

# Checked apart from the docker check above, as v1 docker-compose is a command
# of its own: a host carrying only that passes the docker check and fails at
# the first compose call instead.
if ! docker compose version >/dev/null 2>&1; then
    echo "the docker compose v2 plugin is required but was not found" >&2
    exit 1
fi

COMPOSE=(docker compose --project-directory "$KEYCLOAK_DIR"
    -f "$KEYCLOAK_DIR/docker-compose.yaml")

echo "Preparing the Keycloak environment for the Bearer JWT Keycloak suite"

# 1. Clean and create directories. The container from an earlier run has its
# bind mount in here, so it has to go first rather than at the end. Removing
# it by name rather than through compose also covers a run whose directory was
# already deleted, which would otherwise leave the old container holding the
# host port.
docker rm -f "$CONTAINER_NAME" >/dev/null 2>&1 || true

# The container uses host networking, so anything else holding the port makes
# Keycloak exit at start-up, while the suite would go on to send its token
# requests to whatever is listening there instead. Checked after the removal
# above, so a container left by an earlier run is not what trips it, and
# before the work below, which there is no point doing for a container that
# cannot start.
if (exec 3<>"/dev/tcp/127.0.0.1/$KEYCLOAK_PORT") 2>/dev/null; then
    echo "port $KEYCLOAK_PORT is already in use; find what holds it with" \
        "'ss -tlnp sport = :$KEYCLOAK_PORT', stop it, or re-run with" \
        "KEYCLOAK_PORT set to a free port and export the same value for" \
        "the test run" >&2
    exit 1
fi

# KEYCLOAK_DIR is overridable, so the removal below is only allowed to touch a
# path that is absolute and at least two levels deep, and that either does not
# exist, is empty, or carries the marker file an earlier run of this script
# left in it.
case "$KEYCLOAK_DIR" in
    /*/*) ;;
    *)
        echo "KEYCLOAK_DIR must be an absolute path at least two levels deep," \
            "got '$KEYCLOAK_DIR'" >&2
        exit 1
        ;;
esac
# The removal is a branch of the test rather than a statement after it, so it
# cannot come to run without it.
if [ ! -e "$KEYCLOAK_DIR" ] ||
    [ -f "$KEYCLOAK_DIR/$MARKER_FILE" ] ||
    [ -z "$(ls -A "$KEYCLOAK_DIR" 2>/dev/null)" ]; then
    rm -rf "$KEYCLOAK_DIR"
else
    echo "$KEYCLOAK_DIR holds files this script did not provision, as it" \
        "carries no $MARKER_FILE; refusing to remove it" >&2
    exit 1
fi
mkdir -p "$KEYCLOAK_DIR"
# Marked before anything is copied into it, so a run interrupted part-way
# still leaves a directory the next one recognises as its own.
touch "$KEYCLOAK_DIR/$MARKER_FILE"

# 2. Copy the realm export and the compose file
cp "$KEYCLOAK_VARIABLES_DIR/realm-export.json" "$KEYCLOAK_DIR/"
cp "$KEYCLOAK_VARIABLES_DIR/docker-compose.yaml" "$KEYCLOAK_DIR/"

# 3. Start the container and wait for it to answer. up -d returns once the
# container has been created, so a failure during the realm import or the
# HTTP start-up would otherwise be reported as a successful start.
echo "Starting the Keycloak container on port $KEYCLOAK_PORT"
"${COMPOSE[@]}" up -d

# The container is checked alongside the port, since a port that answers is
# not by itself proof that the container answering is ours, and one that
# exited on a start-up failure would otherwise cost the whole wait before
# being reported.
FAILURE="Keycloak is not listening on port $KEYCLOAK_PORT after $STARTUP_TIMEOUT seconds"
for _ in $(seq 1 "$STARTUP_TIMEOUT"); do
    if [ "$(docker inspect -f '{{.State.Running}}' "$CONTAINER_NAME" 2>/dev/null)" != "true" ]; then
        FAILURE="$CONTAINER_NAME is not running; it exited during start-up"
        break
    fi
    if (exec 3<>"/dev/tcp/127.0.0.1/$KEYCLOAK_PORT") 2>/dev/null; then
        echo "Keycloak is up. Leave it running for the Bearer JWT Keycloak suite."
        exit 0
    fi
    sleep 1
done

echo "$FAILURE" >&2
"${COMPOSE[@]}" ps >&2
"${COMPOSE[@]}" logs >&2
exit 1
