#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

"""Library for testing AAA's Bearer JWT authentication (BearerJwtRealm).

Two things can be configured to change how it behaves:

* the filter/realm chain is configuration data, edited over RESTCONF;
* the realm's own validation settings (allowed signing algorithms, expected
  issuer/audience, JWKS endpoint, which claims carry the user/role) are
  kept in a separate `.cfg.json` file in Karaf's etc directory - several
  of these are lists, which the Karaf shell's config:property-set can't
  express.

Changed realm settings aren't reliably applied without a restart, so
every realm settings change is applied by restarting Karaf.

If no JWKS endpoint is configured (the shipped default), the realm accepts
any structurally well-formed, signed JWT without checking its signature,
issuer, audience or expiry at all - only a wholly unsigned token is
rejected outright. Configuring a JWKS endpoint switches on full
verification against whatever key it publishes. This module builds the
public JWK for a locally generated key, so a locally served JWKS endpoint
can publish it and the JWKS-enabled scenarios verify against a real key
instead of a stub, and forges JWTs by hand - including malformed ones no
ordinary library would produce - to exercise both paths.
"""

import base64
import json
import logging
import os
import time

from cryptography.hazmat.primitives.asymmetric import rsa
import jwt
import requests

from libraries import infra
from libraries import jaxrs_restconf
from libraries import templated_requests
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

# Tokens carry the user and roles in the claims the realm reads by default.
USER_CLAIM = REALM_CONFIG_DEFAULTS["user-claim"]
ROLE_CLAIM = REALM_CONFIG_DEFAULTS["role-claim"]
KID = "pytest-test-key"
ISSUER = "pytest-oauth-jwt"
AUDIENCE = "netconf-restconf"

log = logging.getLogger(__name__)

# Realm settings that were last written, i.e. the ones the realm runs with
# once Karaf has restarted - used to skip a restart that wouldn't change
# anything.
_last_written_realm_config: dict | None = None


def write_realm_config(overrides: dict):
    """Writes the realm settings `.cfg.json` file as its shipped defaults
    with `overrides` applied on top - a full rewrite, not a patch, so every
    property not named in `overrides` is at its default regardless of what
    was there before. Only writes - the settings take effect on the next
    Karaf restart.

    Args:
        overrides (dict): Properties to override on top of the defaults.
    """
    global _last_written_realm_config
    config = REALM_CONFIG_DEFAULTS | overrides
    infra.save_text_to_a_file(REALM_CONFIG_FILE, json.dumps(config, indent=2))
    _last_written_realm_config = config


def read_realm_config_file() -> str | None:
    """Reads the realm settings `.cfg.json` file exactly as it is, so it
    can be put back later.

    Returns:
        str | None: The file's content, or None if there is no such file.
    """
    if not os.path.exists(REALM_CONFIG_FILE):
        return None
    return infra.get_file_content(REALM_CONFIG_FILE)


def restore_realm_config_file(content: str | None):
    """Puts the realm settings `.cfg.json` file back as it was read
    earlier: writes `content` back, or removes the file if there was none.
    Only writes - the settings take effect on the next Karaf restart.

    Args:
        content (str | None): The file's earlier content, or None if
            there was no such file.
    """
    global _last_written_realm_config
    if content is None:
        if os.path.exists(REALM_CONFIG_FILE):
            os.remove(REALM_CONFIG_FILE)
    else:
        infra.save_text_to_a_file(REALM_CONFIG_FILE, content)
    # What is on disk is no longer known to match any settings written
    # here, so the next settings change must not be skipped.
    _last_written_realm_config = None


def write_realm_config_and_restart(overrides: dict, host: str = ODL_IP):
    """Writes the realm settings, then restarts Karaf so they take effect.

    Without a restart, changed realm settings aren't reliably applied -
    tokens may still be checked with the old settings. A restart makes
    sure the new ones are in use, at the cost of roughly a minute.

    Args:
        overrides (dict): Properties to override on top of the defaults.
        host (str): Node to restart.
    """
    write_realm_config(overrides)
    infra.restart_karaf(host=host)
    jaxrs_restconf.wait_for_ready(host=host, retry_count=120)


def ensure_realm_config(overrides: dict, host: str = ODL_IP, force: bool = False):
    """Writes the realm settings and restarts Karaf, but does nothing when
    the settings `overrides` produce match those last written - so a run of
    tests that all need the same settings shares one restart instead of
    paying for one each, however each of them spells those settings.

    Args:
        overrides (dict): Properties to override on top of the defaults.
        host (str): Node to write to/restart.
        force (bool): Restart even if the settings match - for a test that
            needs a restart although the settings are the same, e.g. to
            pick up a signing key revoked on the identity provider's side.
    """
    if not force and REALM_CONFIG_DEFAULTS | overrides == _last_written_realm_config:
        log.info(f"{REALM_CONFIG_PID} already has {overrides}, nothing to write")
        return
    write_realm_config_and_restart(overrides, host=host)


def generate_keypair() -> rsa.RSAPrivateKey:
    """Generates a fresh RSA keypair for signing tokens and publishing
    its public key.

    Returns:
        rsa.RSAPrivateKey: Freshly generated private key.
    """
    return rsa.generate_private_key(public_exponent=65537, key_size=2048)


def _encode_b64url(data: bytes) -> str:
    """Encodes `data` as unpadded base64url, the encoding JWTs and JWKs use."""
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def build_jwk(private_key: rsa.RSAPrivateKey, kid: str = KID) -> dict:
    """Builds the public JWK (RFC 7517) for `private_key`, to publish via a
    JWKS endpoint.

    Args:
        private_key (rsa.RSAPrivateKey): Key to derive the JWK from.
        kid (str): Key id to publish it under.

    Returns:
        dict: Public JWK for `private_key`.
    """

    def _encode_b64url_uint(value: int) -> str:
        return _encode_b64url(value.to_bytes((value.bit_length() + 7) // 8, "big"))

    numbers = private_key.public_key().public_numbers()
    return {
        "kty": "RSA",
        "use": "sig",
        "alg": "RS256",
        "kid": kid,
        "n": _encode_b64url_uint(numbers.n),
        "e": _encode_b64url_uint(numbers.e),
    }


def _build_claims(
    username: str,
    roles: tuple,
    audience: str | None,
    issuer: str,
    expires_in: int,
    not_before_offset: int = 0,
) -> dict:
    """Builds a token's claims, issued now.

    Args:
        username (str): Value of the user claim.
        roles (tuple): Values of the role claim.
        audience (str | None): Value of the audience claim, or None to omit
            it entirely.
        issuer (str): Value of the issuer claim.
        expires_in (int): Seconds from now until the token expires.
        not_before_offset (int): Seconds from now until the token becomes
            valid.

    Returns:
        dict: Claims to encode into a token.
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
    return claims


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
    claims = _build_claims(
        username, roles, audience, issuer, expires_in, not_before_offset
    )
    return jwt.encode(claims, private_key, algorithm=algorithm, headers={"kid": kid})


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
    claims = _build_claims(username, roles, audience, issuer, expires_in)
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
    header = {"alg": None, "typ": "JWT"}
    claims = _build_claims(username, roles, audience, issuer, expires_in)
    encoded_header = _encode_b64url(json.dumps(header).encode())
    encoded_claims = _encode_b64url(json.dumps(claims).encode())
    return f"{encoded_header}.{encoded_claims}."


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
        expected_code (int | None): Status code the response must have. If
            None, any status other than 2xx fails.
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
