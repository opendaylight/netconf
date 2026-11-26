#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

"""Library for testing AAA's Bearer JWT authentication (BearerJwtRealm).

Two things can be configured to change how it behaves:

* the filter/realm chain is configuration data, edited over RESTCONF via
  aaa_shiro_config;
* the realm's own validation settings (allowed signing algorithms, expected
  issuer/audience, JWKS endpoint, which claims carry the user/role) are a
  separate ConfigAdmin PID, written here as its `.cfg.json` file - unlike
  oauth_proxy_header's parser settings, several of these are lists, which
  the Karaf shell's config:property-set can't express.

BearerJwtRealm only reads its settings when it's constructed, and a
ConfigAdmin update alone doesn't reliably reconstruct it, so every realm
settings change is applied by restarting Karaf - see
write_realm_config_and_restart.

If no JWKS endpoint is configured (the shipped default), the realm accepts
any structurally well-formed, signed JWT without checking its signature,
issuer, audience or expiry at all - only a wholly unsigned token is
rejected outright. Configuring a JWKS endpoint switches on full
verification against whatever key it publishes. This module runs a small
local HTTP server to act as that JWKS endpoint, so the JWKS-enabled
scenarios verify against a real key instead of a stub, and forges JWTs by
hand - including malformed ones no ordinary library would produce - to
exercise both paths.
"""

import base64
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import logging
import threading
import time

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
import jwt
import requests

from libraries import infra
from libraries import jaxrs_restconf
from libraries import templated_requests
from libraries import utils
from libraries.variables import variables

ODL_IP = variables.ODL_IP

REALM_CONFIG_PID = "org.opendaylight.aaa.shiro.bearerjwtrealm"
REALM_CONFIG_FILE = f"opendaylight/etc/{REALM_CONFIG_PID}.cfg.json"
REALM_CONFIG_DEFAULTS = {
    "allowed-algorithms": ["RS256", "RS384", "RS512", "ES256"],
    "cache-refreshtimeout-seconds": 15,
    "cache-timetolive-seconds": 300,
    "expected-audience": [],
    "expected-issuer": "",
    "expected-type": "JWT",
    "jwks-uri": "",
    "rate-limit-min-interval-seconds": 30,
    "retry-jwks-retrieval": False,
    "role-claim": "groups",
    "user-claim": "preferred_username",
}

USER_CLAIM = "preferred_username"
ROLE_CLAIM = "groups"
KID = "pytest-test-key"
ISSUER = "pytest-oauth-jwt"
AUDIENCE = "netconf-restconf"

log = logging.getLogger(__name__)

# Realm settings overrides last written by write_realm_config, i.e. the ones
# the realm runs with once Karaf has restarted - lets
# ensure_realm_config skip a restart that wouldn't change anything.
_last_written_realm_overrides: dict | None = None


def write_realm_config(overrides: dict):
    """Writes the bearerjwtrealm ConfigAdmin PID's `.cfg.json` file as its
    shipped defaults with `overrides` applied on top - a full rewrite, not
    a patch, so every property not named in `overrides` is at its default
    regardless of what was there before. Only writes - BearerJwtRealm
    picks it up on the next Karaf restart.

    Args:
        overrides (dict): Properties to override on top of the defaults.
    """
    global _last_written_realm_overrides
    config = REALM_CONFIG_DEFAULTS | overrides
    infra.save_text_to_a_file(REALM_CONFIG_FILE, json.dumps(config, indent=2))
    _last_written_realm_overrides = overrides


def write_realm_config_and_restart(overrides: dict, host: str = ODL_IP):
    """Writes the realm settings (see write_realm_config), then restarts
    Karaf so BearerJwtRealm is reconstructed with them.

    BearerJwtRealm caches its BearerJwtRealmConfig-derived JWTProcessor in
    a `final` field at construction time, and a ConfigAdmin update to its
    PID doesn't reliably reconstruct it - verification silently stays at
    whatever it was on the realm's last real construction. A restart
    guarantees a fresh realm, at the cost of roughly a minute.

    Args:
        overrides (dict): Properties to override on top of the defaults.
        host (str): Node to restart.
    """
    write_realm_config(overrides)
    infra.restart_karaf(host=host)
    jaxrs_restconf.wait_for_ready(host=host, retry_count=120)


def ensure_realm_config(overrides: dict, host: str = ODL_IP, force: bool = False):
    """Like write_realm_config_and_restart, but does nothing when
    `overrides` match what was last written - so a run of tests that all
    need the same settings shares one restart instead of paying for one
    each.

    Args:
        overrides (dict): Properties to override on top of the defaults.
        host (str): Node to write to/restart.
        force (bool): Restart even if `overrides` match - for a test that
            needs a freshly constructed realm although the settings are
            the same, e.g. to pick up a signing key revoked on the
            identity provider's side.
    """
    if not force and overrides == _last_written_realm_overrides:
        log.info(f"{REALM_CONFIG_PID} already has {overrides}, nothing to write")
        return
    write_realm_config_and_restart(overrides, host=host)


def generate_keypair() -> rsa.RSAPrivateKey:
    """Generates a fresh RSA keypair, usable with `build_token`/`jwk_for`.

    Returns:
        rsa.RSAPrivateKey: Freshly generated private key.
    """
    return rsa.generate_private_key(public_exponent=65537, key_size=2048)


def jwk_for(private_key: rsa.RSAPrivateKey, kid: str = KID) -> dict:
    """Builds the public JWK (RFC 7517) for `private_key`, to publish via a
    JWKS endpoint.

    Args:
        private_key (rsa.RSAPrivateKey): Key to derive the JWK from.
        kid (str): Key id to publish it under.

    Returns:
        dict: Public JWK for `private_key`.
    """

    def _b64url_uint(value: int) -> str:
        data = value.to_bytes((value.bit_length() + 7) // 8, "big")
        return base64.urlsafe_b64encode(data).rstrip(b"=").decode()

    numbers = private_key.public_key().public_numbers()
    return {
        "kty": "RSA",
        "use": "sig",
        "alg": "RS256",
        "kid": kid,
        "n": _b64url_uint(numbers.n),
        "e": _b64url_uint(numbers.e),
    }


class _JWKSHandler(BaseHTTPRequestHandler):
    jwks_body = b'{"keys": []}'

    def do_GET(self):  # noqa: N802 (BaseHTTPRequestHandler's own naming)
        body = self.jwks_body
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, log_format, *args):
        log.debug("mock JWKS server: " + log_format, *args)


class JwksServer:
    """A small local HTTP server serving a fixed JWKS document.

    Started/stopped per test rather than shared, so each test can serve
    exactly the key(s) it wants ODL to trust.
    """

    def __init__(self, jwks: dict):
        """Args:
        jwks (dict): JWKS document to serve, e.g. {"keys": [...]}.
        """
        body = json.dumps(jwks).encode()
        handler = type("_BoundJWKSHandler", (_JWKSHandler,), {"jwks_body": body})
        self._server = HTTPServer(("0.0.0.0", 0), handler)
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)

    def start(self) -> str:
        """Starts the server in the background.

        Returns:
            str: URL the JWKS document is served at.
        """
        self._thread.start()
        port = self._server.server_port
        url = f"http://127.0.0.1:{port}/jwks.json"
        log.info(f"Mock JWKS server serving {url}")
        return url

    def stop(self):
        """Stops the server."""
        self._server.shutdown()
        self._server.server_close()
        self._thread.join(timeout=5)


def _private_key_pem(private_key: rsa.RSAPrivateKey) -> bytes:
    return private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )


def build_token(
    private_key: rsa.RSAPrivateKey,
    kid: str = KID,
    username: str = "alice",
    roles: tuple = ("netconf-admin-role",),
    audience: str | None = AUDIENCE,
    issuer: str = ISSUER,
    expires_in: int = 300,
    not_before_offset: int = 0,
    algorithm: str = "RS256",
) -> str:
    """Builds a signed JWT.

    Args:
        private_key (rsa.RSAPrivateKey): Key to sign with - need not be the
            one served by the JWKS endpoint under test, to forge an invalid
            signature.
        kid (str): Key id to put in the JOSE header.
        username (str): Value of the user claim.
        roles (tuple): Values of the role claim.
        audience (str | None): Value of the audience claim, or None to omit
            it entirely.
        issuer (str): Value of the issuer claim.
        expires_in (int): Seconds from now until the token expires; pass a
            negative value to forge an already-expired token.
        not_before_offset (int): Seconds from now until the token becomes
            valid; pass a positive value to forge a not-yet-valid token.
        algorithm (str): Signing algorithm to use.

    Returns:
        str: Signed JWT.
    """
    now = int(time.time())
    claims = {
        USER_CLAIM: username,
        ROLE_CLAIM: list(roles),
        "iss": issuer,
        "iat": now,
        "nbf": now + not_before_offset,
        "exp": now + expires_in,
    }
    if audience is not None:
        claims["aud"] = audience
    return jwt.encode(
        claims, _private_key_pem(private_key), algorithm=algorithm, headers={"kid": kid}
    )


def build_unsigned_token(
    username: str = "alice",
    roles: tuple = ("netconf-admin-role",),
    audience: str | None = AUDIENCE,
    issuer: str = ISSUER,
    expires_in: int = 300,
) -> str:
    """Forges an `alg: none` (unsigned) token.

    Args:
        username (str): Value of the user claim.
        roles (tuple): Values of the role claim.
        audience (str | None): Value of the audience claim, or None to omit
            it entirely.
        issuer (str): Value of the issuer claim.
        expires_in (int): Seconds from now until the token expires.

    Returns:
        str: Unsigned JWT.
    """
    now = int(time.time())
    claims = {
        USER_CLAIM: username,
        ROLE_CLAIM: list(roles),
        "iss": issuer,
        "iat": now,
        "nbf": now,
        "exp": now + expires_in,
    }
    if audience is not None:
        claims["aud"] = audience
    return jwt.encode(claims, key="", algorithm="none")


def build_null_algorithm_token(
    username: str = "alice",
    roles: tuple = ("netconf-admin-role",),
    audience: str | None = AUDIENCE,
    issuer: str = ISSUER,
    expires_in: int = 300,
) -> str:
    """Forges a token whose JOSE header carries a literal JSON `null` alg
    value, rather than the string "none" - built by hand, since no ordinary
    JWT library accepts that header.

    Args:
        username (str): Value of the user claim.
        roles (tuple): Values of the role claim.
        audience (str | None): Value of the audience claim, or None to omit
            it entirely.
        issuer (str): Value of the issuer claim.
        expires_in (int): Seconds from now until the token expires.

    Returns:
        str: Malformed JWT with a null alg header.
    """

    def _b64url_json(value: dict) -> str:
        return (
            base64.urlsafe_b64encode(json.dumps(value).encode()).rstrip(b"=").decode()
        )

    now = int(time.time())
    header = {"alg": None, "typ": "JWT"}
    claims = {
        USER_CLAIM: username,
        ROLE_CLAIM: list(roles),
        "iss": issuer,
        "iat": now,
        "nbf": now,
        "exp": now + expires_in,
    }
    if audience is not None:
        claims["aud"] = audience
    return f"{_b64url_json(header)}.{_b64url_json(claims)}."


def get_with_bearer_token(
    uri: str,
    token: str | None = None,
    expected_code: int | None = None,
    host: str = ODL_IP,
) -> requests.Response:
    """Sends a GET request carrying `token` as a Bearer token.

    Deliberately sends no Basic-Auth credentials (auth=None): the protected
    URI is guarded by Bearer JWT authentication, not admin/admin Basic Auth.

    Args:
        uri (str): URI to GET (without host/port).
        token (str | None): JWT to send; the Authorization header is
            omitted entirely if None.
        expected_code (int | None): Asserted against the response status
            code if provided.
        host (str): Node to send the request to.

    Returns:
        requests.Response: Response returned by ODL.
    """
    headers = {}
    if token is not None:
        headers["Authorization"] = f"Bearer {token}"

    return templated_requests.get_from_uri(
        uri,
        headers=headers,
        expected_code=expected_code,
        host=host,
        base_url=jaxrs_restconf.base_url(host),
        auth=None,
    )


def wait_until_bearer_token_gets_status(
    uri: str, token: str, expected_code: int, timeout: int = 30, host: str = ODL_IP
):
    """Polls a GET of `uri` carrying `token` until it gets `expected_code`,
    one request per second - e.g. to confirm which `roles` filter is live
    by sending an authenticated but unauthorized user's token.

    Args:
        uri (str): URI to GET (without host/port).
        token (str): JWT to send.
        expected_code (int): Status code to wait for.
        timeout (int): Seconds to keep polling.
        host (str): Node to send the request to.
    """
    utils.wait_until_function_pass(
        timeout,
        1,
        get_with_bearer_token,
        uri,
        token=token,
        expected_code=expected_code,
        host=host,
    )
