#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

"""Real-Keycloak counterpart to oauth_jwt.py's mock-JWKS-based tests.

oauth_jwt.py's own forged tokens and mock JWKS server are necessary for the
suite's adversarial cases (wrong signature, wrong/missing audience, expired,
premature, alg:none, alg:null) - no spec-compliant identity provider will
ever issue a deliberately invalid token, so those cases have no choice but
to be hand-built.

The happy-path cases are different: a test built entirely out of this
project's own token-forging code only proves BearerJwtRealm accepts a token
built by the same code that also builds all the broken ones - which is
self-referential, not independent verification. This module exists so the
happy-path cases can instead be checked against a real, independently
operating OIDC provider (Keycloak), via the client_credentials grant (no
browser/redirect needed - BearerJwtRealm only cares about the resulting
access token, not how a client obtained it).

Requires a Keycloak instance already running (see
tests/tools/start_keycloak.sh), the same way callhome/KeyAuth require
tools/start_netopeer.sh - nothing in the test run starts it automatically.
"""

import logging
import os

import requests

from libraries import oauth_jwt
from libraries.variables import variables

KEYCLOAK_IP = "127.0.0.1"
# Same variable and default as tools/start_keycloak.sh, so the suite follows
# Keycloak to another port when 8080 is already taken.
KEYCLOAK_PORT = int(os.environ.get("KEYCLOAK_PORT", "8080"))
REALM = "pytest-oauth"

BASE_URL = f"http://{KEYCLOAK_IP}:{KEYCLOAK_PORT}"
ISSUER = f"{BASE_URL}/realms/{REALM}"
JWKS_URI = f"{ISSUER}/protocol/openid-connect/certs"
TOKEN_URL = f"{ISSUER}/protocol/openid-connect/token"

CLIENT_SECRET = "pytest-secret"
# Matches oauth_jwt.AUDIENCE, so the same "expected-audience" value already
# used throughout the mock-based suite also makes sense here.
STANDARD_CLIENT_ID = "pytest-client"
STANDARD_AUDIENCE = "netconf-restconf"
CUSTOM_AUDIENCE_CLIENT_ID = "pytest-client-custom-aud"
CUSTOM_AUDIENCE = "custom-pytest-audience"
# A real Keycloak client deliberately missing the groups-mapper that the
# other two clients have - its tokens carry the standard audience but no
# role claim at all, simulating a genuinely misconfigured OIDC client
# registration rather than a hand-forged "wrong role" claim.
NO_ROLE_MAPPER_CLIENT_ID = "pytest-client-no-role-mapper"

ADMIN_USERNAME = "admin"
ADMIN_PASSWORD = "admin"
MASTER_ADMIN_TOKEN_URL = f"{BASE_URL}/realms/master/protocol/openid-connect/token"
KEY_PROVIDER_TYPE = "org.keycloak.keys.KeyProvider"

log = logging.getLogger(__name__)


def fetch_signing_kid() -> str:
    """Returns the `kid` of Keycloak's real RS256 signing key, by reading its
    real JWKS document (the realm publishes both a signing key and a
    separate RSA-OAEP encryption key; this picks out the signing one).

    Used to forge a token that impersonates Keycloak's exact key identity
    (not just its issuer/audience strings) while being signed by a key
    Keycloak never published - the realistic version of "wrong signature",
    tested against a real external JWKS instead of this suite's own mock
    one.
    """
    response = requests.get(JWKS_URI, timeout=10)
    response.raise_for_status()
    for key in response.json()["keys"]:
        if key.get("use") == "sig" and key.get("alg") == "RS256":
            return key["kid"]
    raise AssertionError(f"No RS256 signing key found in Keycloak's JWKS at {JWKS_URI}")


def fetch_access_token(client_id: str, client_secret: str = CLIENT_SECRET) -> str:
    """Obtains a real, Keycloak-signed access token via the client_credentials
    grant (RFC 6749 §4.4) - a pure machine-to-machine token request, no
    browser or redirect involved.
    """
    response = requests.post(
        TOKEN_URL,
        data={
            "grant_type": "client_credentials",
            "client_id": client_id,
            "client_secret": client_secret,
        },
        timeout=10,
    )
    response.raise_for_status()
    return response.json()["access_token"]


def _admin_headers() -> dict:
    """Authenticates against the `master` realm's `admin-cli` client (the
    bootstrap admin credentials this realm's own docker-compose.yaml sets
    via KC_BOOTSTRAP_ADMIN_USERNAME/PASSWORD) and returns Bearer headers for
    the Admin REST API.
    """
    response = requests.post(
        MASTER_ADMIN_TOKEN_URL,
        data={
            "grant_type": "password",
            "client_id": "admin-cli",
            "username": ADMIN_USERNAME,
            "password": ADMIN_PASSWORD,
        },
        timeout=10,
    )
    response.raise_for_status()
    return {"Authorization": f"Bearer {response.json()['access_token']}"}


def find_active_rs256_signing_component_id() -> str:
    """Returns the Admin API component id of the realm's current ACTIVE
    RS256 signing key, via the simplified `/keys` listing (the raw JWKS
    endpoint only exposes public material, not Keycloak's own component
    id).
    """
    response = requests.get(
        f"{BASE_URL}/admin/realms/{REALM}/keys", headers=_admin_headers(), timeout=10
    )
    response.raise_for_status()
    for key in response.json()["keys"]:
        if (
            key.get("algorithm") == "RS256"
            and key.get("use") == "SIG"
            and key.get("status") == "ACTIVE"
        ):
            return key["providerId"]
    raise AssertionError(f"No active RS256 signing key found in realm {REALM}")


def list_key_provider_component_ids() -> set:
    """Returns the Admin API component ids of every key-provider component
    currently configured on the realm (signing and encryption keys alike).

    Used to detect the fallback signing key Keycloak auto-generates when
    the realm's only active RS256 signer gets disabled (a realm always
    needs one): diffing this set before/after disabling identifies exactly
    that new component, so it can be cleanly removed again afterwards.
    """
    response = requests.get(
        f"{BASE_URL}/admin/realms/{REALM}/components",
        params={"type": KEY_PROVIDER_TYPE},
        headers=_admin_headers(),
        timeout=10,
    )
    response.raise_for_status()
    return {component["id"] for component in response.json()}


def _set_signing_key_enabled(component_id: str, enabled: bool):
    headers = _admin_headers()
    get_response = requests.get(
        f"{BASE_URL}/admin/realms/{REALM}/components/{component_id}",
        headers=headers,
        timeout=10,
    )
    get_response.raise_for_status()
    component = get_response.json()
    component["config"]["enabled"] = ["true" if enabled else "false"]
    put_response = requests.put(
        f"{BASE_URL}/admin/realms/{REALM}/components/{component_id}",
        headers={**headers, "Content-Type": "application/json"},
        json=component,
        timeout=10,
    )
    put_response.raise_for_status()


def disable_signing_key(component_id: str):
    """Disables (not deletes) a signing-key component: it stops being
    published in the realm's JWKS immediately, but stays fully recoverable
    via `enable_signing_key`. Keycloak requires a realm to always have one
    active RS256 signer, so it auto-generates a replacement the moment this
    takes effect - see `list_key_provider_component_ids`.
    """
    _set_signing_key_enabled(component_id, enabled=False)


def enable_signing_key(component_id: str):
    """Reverses `disable_signing_key`."""
    _set_signing_key_enabled(component_id, enabled=True)


def delete_key_provider_component(component_id: str):
    """Removes a key-provider component outright. Only ever used to clean
    up the fallback key Keycloak auto-generates in `disable_signing_key` -
    never the realm's own original signing key, which is disabled/enabled
    instead of deleted.
    """
    response = requests.delete(
        f"{BASE_URL}/admin/realms/{REALM}/components/{component_id}",
        headers=_admin_headers(),
        timeout=10,
    )
    response.raise_for_status()


def enable_verification_against_keycloak(
    audience: str,
    host: str = variables.ODL_IP,
    issuer: str | None = None,
    force: bool = False,
):
    """Points BearerJwtRealm's JWT verification at Keycloak's real JWKS
    endpoint instead of oauth_jwt's mock JWKS server.

    `issuer` defaults to Keycloak's own real issuer; pass a different value
    to deliberately mismatch `expected-issuer` while still using a real,
    validly-signed Keycloak token for everything else - the token itself
    stays perfectly valid, only the server's own configuration is wrong.

    Deliberately reuses oauth_jwt.ensure_realm_config so both paths go
    through the exact same config-writing/restart-forcing logic rather
    than duplicating it - see that function for what `force` does.
    """
    oauth_jwt.ensure_realm_config(
        {
            "jwks-uri": JWKS_URI,
            "expected-issuer": issuer if issuer is not None else ISSUER,
            "expected-audience": [audience],
            "allowed-algorithms": ["RS256"],
        },
        host=host,
        force=force,
    )
