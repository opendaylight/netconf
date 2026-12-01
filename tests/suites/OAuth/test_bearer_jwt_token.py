#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

import json
import logging
import textwrap

import allure
import pytest

from libraries import aaa_shiro_config as shiro
from libraries import infra
from libraries import jaxrs_restconf
from libraries import jwks_server
from libraries import oauth_jwt
from suites.suite_order import SuiteOrder

# aaa-shiro's BearerJwtRealm validates a real signed JWT (optionally against
# a JWKS endpoint) instead of trusting a reverse proxy's headers the way the
# OAuth2 Proxy Header feature does. The Bearer filter is only set for one
# specific RESTCONF endpoint, ietf-yang-library:modules-state. The suite's
# shiro-configuration replaces the whole `urls` list, so it ends with the
# default "/** = authcBasic" catch-all: every other URL (including the
# suite's own data/aaa-app-config writes) still requires Basic auth
# (admin/admin).
#
# Sent to the JAX-RS RESTCONF endpoint (odl-restconf-nb-jaxrs), not the
# Netty one (odl-restconf-nb) since only the JAX-RS supports oauth.
PROTECTED_URI = (
    f"{jaxrs_restconf.RESTCONF_ROOT}/data/ietf-yang-library:modules-state"
    "?content=nonconfig"
)
REQUIRED_ROLE = "netconf-admin-role"

# This suite's whole shiro-configuration, kept as one static file rather
# than built up from pieces or merged with whatever's already configured -
# merging onto an unknown prior state is itself a source of hard-to-predict
# bugs, so this suite owns its whole configuration outright. Whatever was
# configured before this suite starts is saved first and restored exactly
# afterwards. Shared with the Keycloak-based Bearer JWT suite.
OAUTH2_BEARER_JWT_SHIRO_CONFIGURATION_FILE = (
    "variables/oauth/bearer_jwt/shiro_configuration.json"
)

log = logging.getLogger(__name__)


@pytest.mark.authentication
@pytest.mark.functional
@pytest.mark.standalone
@pytest.mark.oauth
@pytest.mark.oauth_jwt
@pytest.mark.usefixtures("odl_standalone")
@pytest.mark.run(order=SuiteOrder.BEARER_JWT_TOKEN)
class TestBearerJwtToken:
    """Tests for aaa-shiro's Bearer JWT authentication (BearerJwtRealm)."""

    @pytest.fixture(scope="class", autouse=True)
    def suite_setup(self, request):
        """Installs the JAX-RS RESTCONF endpoint (the only one this feature
        is reachable through), wires BearerJwtRealm/
        BearerHttpAuthenticationFilter in for the suite, and reverts this
        at the end so other suites are unaffected.

        The realm settings are reset to their defaults (no JWKS endpoint, so
        verification is off) at the same time, so the suite starts from a
        known realm state - the Karaf restart that applies the
        shiro-configuration applies them too.

        The restore is registered as a finalizer before the write, so it
        still runs if anything after the write fails (e.g. ODL not coming
        back up after the restart).
        """
        with infra.log_step("step_ensure_jaxrs_restconf_installed"):
            jaxrs_restconf.ensure_installed()
        with infra.log_step("step_save_initial_shiro_configuration"):
            initial_state = shiro.read_shiro_configuration()

        def _restore():
            with infra.log_step("step_restore_initial_shiro_configuration"):
                oauth_jwt.write_realm_config({})
                shiro.write_shiro_configuration_and_restart(initial_state)

        request.addfinalizer(_restore)
        with infra.log_step("step_set_bearer_jwt_shiro_configuration"):
            oauth_jwt.write_realm_config({})
            bearer_jwt_shiro_config = json.loads(
                infra.get_file_content(OAUTH2_BEARER_JWT_SHIRO_CONFIGURATION_FILE)
            )
            shiro.write_shiro_configuration_and_restart(bearer_jwt_shiro_config)

    @pytest.fixture(scope="class")
    def jwt_keys(self):
        """One RSA keypair to act as the trusted signer for JWKS-enabled
        tests; a second, unrelated one to forge an invalid signature.

        Class-scoped and shared by every test below, so all of them
        verify against the same JWKS server and share one Karaf restart.
        """
        return {
            "trusted": oauth_jwt.generate_keypair(),
            "attacker": oauth_jwt.generate_keypair(),
        }

    @pytest.fixture(scope="class")
    def enable_jwks_verification(self, jwt_keys):
        """Starts one mock JWKS server for the whole class, serving
        the trusted key's public key, and returns a callable that
        switches BearerJwtRealm into full-verification mode against it
        with whatever audience the caller wants.

        Class-scoped rather than per-test: the callable only pays for a
        Karaf restart when the requested settings actually change. Almost every test
        below wants the exact same settings, so sharing this fixture (and
        the one JWKS server/jwks-uri it hands out) means those tests
        collapse onto a single restart instead of one each; only the one
        test that needs different settings (a custom audience) pays for a
        second.

        Logs its steps directly for the same reason as the suite setup.
        """
        jwks = {"keys": [oauth_jwt.build_jwk(jwt_keys["trusted"])]}
        with jwks_server.serve_jwks(jwks) as jwks_url:

            def _enable(audience=(oauth_jwt.AUDIENCE,)):
                with infra.log_step("step_ensure_jwks_realm_config"):
                    oauth_jwt.ensure_realm_config(
                        {
                            "jwks-uri": jwks_url,
                            "expected-issuer": oauth_jwt.ISSUER,
                            "expected-audience": list(audience),
                            "allowed-algorithms": ["RS256"],
                        }
                    )

            yield _enable

    @pytest.fixture(scope="class")
    def disable_jwks_verification(self):
        """Returns a callable that switches BearerJwtRealm back to its
        shipped defaults - no JWKS endpoint, so tokens are accepted without
        verifying their signature, issuer, audience or expiry.

        Pays for a Karaf restart only when the realm isn't already in that
        state, so the tests that call it don't depend on running before the
        ones that enable verification - only on how many restarts they cost.
        """

        def _disable():
            with infra.log_step("step_ensure_default_realm_config"):
                oauth_jwt.ensure_realm_config({"jwks-uri": ""})

        return _disable

    @pytest.fixture
    def odl_403_roles_filter_settings(
        self,
        request,
        allure_step_with_separate_logging,
        jwt_keys,
        enable_jwks_verification,
    ):
        """Temporarily overrides Shiro's built-in `roles` filter with
        ODLRolesAuthorizationFilter, reverting it afterwards. Used by the
        tests that check the 403 variant of an authorization-failure
        scenario - every other test relies on Shiro's own default (401)
        behavior.

        The revert is registered as a finalizer before the write, so it
        still runs if the write's reload confirmation fails.

        A live reload alone isn't reliable proof the filter-chain change
        was picked up, so both the override and its revert are confirmed by
        polling a request with an authenticated but unauthorized user's
        token until it gets the expected status: 403 with the override, 401
        once Shiro's default `roles` filter is back. JWKS verification is
        enabled first, so that token is checked against known realm settings
        rather than whatever the previous test left.
        """
        enable_jwks_verification()

        def _build_unauthorized_user_token():
            return oauth_jwt.build_token(
                jwt_keys["trusted"], roles=("some-other-role",)
            )

        with allure_step_with_separate_logging("step_save_initial_roles_filter"):
            initial_value = shiro.read_main_pair_value(shiro.ROLES_KEY)

        def _revert():
            with allure_step_with_separate_logging("step_revert_roles_filter"):
                shiro.write_main_pair_value(shiro.ROLES_KEY, initial_value)
                oauth_jwt.wait_until_bearer_token_gets_status(
                    PROTECTED_URI, _build_unauthorized_user_token(), 401
                )

        request.addfinalizer(_revert)
        with allure_step_with_separate_logging("step_set_odl_403_roles_filter"):
            shiro.write_main_pair_value(
                shiro.ROLES_KEY, shiro.ODL_ROLES_AUTHORIZATION_FILTER_CLASS
            )
            oauth_jwt.wait_until_bearer_token_gets_status(
                PROTECTED_URI, _build_unauthorized_user_token(), 403
            )

    # -----------------------------------------------------------------
    # Disabled Verification & Bypass Scenarios (HTTP 200)
    # -----------------------------------------------------------------
    # With jwks-uri blank (the shipped default), ODL skips every token
    # verification check - signature, issuer, audience, exp and nbf -
    # logging "accepting unverified Bearer tokens" instead.
    # These three forged tokens would fail every one of those checks, yet
    # are still accepted, as long as the required role claim is present -
    # no real identity provider would ever issue such a token, so only a
    # self-forged one can demonstrate this.
    #
    # Placed before every test that enables verification only to save a
    # restart: suite setup already leaves the realm at its defaults, so these
    # need none.

    @allure.description(
        textwrap.dedent(
            """
            A forged JWT token with a wrong signature value, while JWKS \
            verification is disabled, still receives a 200 - the realm \
            never checks the signature in this mode.
            """
        )
    )
    def test_invalid_signature_jwks_disabled(
        self, allure_step_with_separate_logging, jwt_keys, disable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_disable_jwks_verification"):
            disable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(jwt_keys["attacker"], roles=(REQUIRED_ROLE,))
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=200
            )

    @allure.description(
        textwrap.dedent(
            """
            A forged JWT token with a wrong audience claim, while JWKS \
            verification is disabled, still receives a 200 - the realm \
            never checks the audience in this mode.
            """
        )
    )
    def test_mismatched_audience_jwks_disabled(
        self, allure_step_with_separate_logging, jwt_keys, disable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_disable_jwks_verification"):
            disable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(
                jwt_keys["trusted"], audience="wrong-audience", roles=(REQUIRED_ROLE,)
            )
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=200
            )

    @allure.description(
        textwrap.dedent(
            """
            A forged JWT token with no audience claim at all, while JWKS \
            verification is disabled, still receives a 200 - the realm \
            never checks for a missing audience in this mode.
            """
        )
    )
    def test_missing_audience_jwks_disabled(
        self, allure_step_with_separate_logging, jwt_keys, disable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_disable_jwks_verification"):
            disable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(
                jwt_keys["trusted"], audience=None, roles=(REQUIRED_ROLE,)
            )
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=200
            )

    # -----------------------------------------------------------------
    # Positive & Happy Path (HTTP 200)
    # -----------------------------------------------------------------
    # A fully valid, JWKS-verified, self-forged token succeeding here is the
    # control for every JWKS-enabled negative test further below: it proves
    # the verification setup, the token building and the mock JWKS server
    # actually produce a token BearerJwtRealm accepts, so a 401 in one of those
    # negative tests can be attributed to the specific claim/signature/
    # temporal flaw being forged there, not to something broken in the
    # verification plumbing they all share. The Keycloak-based suite covers
    # the same two cases again with a real, independently-issued token
    # instead.
    #
    # Placed before every other enabled-verification test below, so this is
    # the one that pays for the restart the rest of them share.

    @allure.description(
        textwrap.dedent(
            """
            A validly-signed JWT token with the required role, verified \
            against the JWKS endpoint, receives a 200 - the control case for \
            every JWKS-enabled negative test below.
            """
        )
    )
    def test_standard_success(
        self, allure_step_with_separate_logging, jwt_keys, enable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(jwt_keys["trusted"], roles=(REQUIRED_ROLE,))
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=200
            )

    # -----------------------------------------------------------------
    # Authorization Failures (HTTP 401 / 403)
    # -----------------------------------------------------------------
    # Confirmed live against the JAX-RS endpoint: Shiro's roles[...] filter
    # denies access with a 401 here, not the 403 one might expect from
    # Shiro's own AuthorizationFilter docs. The OAuth2 Proxy Header suite
    # sees the same behavior, since it's the exact same underlying
    # mechanism.
    # The first test below exercises that default; the second exercises
    # aaa-shiro's opt-in ODLRolesAuthorizationFilter replacement instead,
    # which returns 403.

    @allure.description(
        "User without proper permissions using a JWT token receives a 401."
    )
    def test_insufficient_permissions(
        self, allure_step_with_separate_logging, jwt_keys, enable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(
                jwt_keys["trusted"], roles=("some-other-role",)
            )
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    @allure.description(
        textwrap.dedent(
            """
            With Shiro's built-in `roles` filter overridden by aaa-shiro's \
            own ODLRolesAuthorizationFilter, a user without proper \
            permissions using a JWT token receives a 403 instead of the 401 \
            Shiro's default filter gives - the identity is known, just not \
            the required role.
            """
        )
    )
    def test_insufficient_permissions_with_odl_roles_filter(
        self,
        allure_step_with_separate_logging,
        jwt_keys,
        enable_jwks_verification,
        odl_403_roles_filter_settings,
    ):
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(
                jwt_keys["trusted"], roles=("some-other-role",)
            )
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=403
            )

    # -----------------------------------------------------------------
    # Missing Authentication (HTTP 401)
    # -----------------------------------------------------------------

    @allure.description("User without any JWT token receives a 401.")
    def test_missing_token(self, allure_step_with_separate_logging):
        with allure_step_with_separate_logging("step_send_request"):
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=None, expected_code=401
            )

    # -----------------------------------------------------------------
    # Cryptographic & Signature Integrity (HTTP 401)
    # -----------------------------------------------------------------

    @allure.description(
        textwrap.dedent(
            """
            A forged, unsigned JWT token (alg=none) is rejected outright, \
            regardless of JWKS configuration: a 401.
            """
        )
    )
    def test_disabled_algorithm_none(
        self, allure_step_with_separate_logging, jwt_keys, enable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_unsigned_token(roles=(REQUIRED_ROLE,))
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    @allure.description(
        textwrap.dedent(
            """
            A forged JWT token whose JOSE header carries a literal JSON \
            `null` alg value (rather than the string "none") is malformed \
            and rejected: a 401.
            """
        )
    )
    def test_null_algorithm(
        self, allure_step_with_separate_logging, jwt_keys, enable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_null_algorithm_token(roles=(REQUIRED_ROLE,))
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    @allure.description(
        textwrap.dedent(
            """
            With JWKS verification enabled, a JWT token signed by a key \
            other than the one published at jwks-uri fails signature \
            verification: a 401 (contrast with the JWKS-disabled variant of \
            this same attack, which receives a 200).
            """
        )
    )
    def test_invalid_signature(
        self, allure_step_with_separate_logging, jwt_keys, enable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(jwt_keys["attacker"], roles=(REQUIRED_ROLE,))
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    # -----------------------------------------------------------------
    # Token Claim & Temporal Validation (HTTP 401)
    # -----------------------------------------------------------------

    @allure.description(
        textwrap.dedent(
            """
            With JWKS verification enabled, a validly-signed JWT token \
            whose audience claim doesn't match expected-audience is \
            rejected: a 401.
            """
        )
    )
    def test_mismatched_audience(
        self, allure_step_with_separate_logging, jwt_keys, enable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(
                jwt_keys["trusted"], audience="wrong-audience", roles=(REQUIRED_ROLE,)
            )
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    @allure.description(
        textwrap.dedent(
            """
            With JWKS verification enabled, a validly-signed JWT token \
            missing its audience claim entirely is rejected: a 401.
            """
        )
    )
    def test_missing_audience(
        self, allure_step_with_separate_logging, jwt_keys, enable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(
                jwt_keys["trusted"], audience=None, roles=(REQUIRED_ROLE,)
            )
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    @allure.description(
        textwrap.dedent(
            """
            With JWKS verification enabled, a validly-signed JWT token \
            whose nbf claim lies in the future is rejected: a 401.
            """
        )
    )
    def test_token_not_yet_valid_nbf(
        self, allure_step_with_separate_logging, jwt_keys, enable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(
                jwt_keys["trusted"], not_before_offset=3600, roles=(REQUIRED_ROLE,)
            )
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    @allure.description(
        textwrap.dedent(
            """
            With JWKS verification enabled, a validly-signed JWT token \
            whose exp claim is more than the allowed 60-second clock \
            skew in the past is rejected: a 401.
            """
        )
    )
    def test_expired_token_exp(
        self, allure_step_with_separate_logging, jwt_keys, enable_jwks_verification
    ):
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification()

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(
                jwt_keys["trusted"], expires_in=-120, roles=(REQUIRED_ROLE,)
            )
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    # -----------------------------------------------------------------
    # Custom Audience Configuration (HTTP 200)
    # -----------------------------------------------------------------
    # Placed last: the one test in this class needing different
    # expected-audience server settings than every test above, so it's
    # the one that pays for the second (and last) restart in this file.

    @allure.description(
        textwrap.dedent(
            """
            A validly-signed JWT token carrying a non-default audience, with \
            expected-audience configured to match, receives a 200.
            """
        )
    )
    def test_custom_audience_configuration(
        self, allure_step_with_separate_logging, jwt_keys, enable_jwks_verification
    ):
        custom_audience = "custom-netconf-audience"
        with allure_step_with_separate_logging("step_enable_jwks_verification"):
            enable_jwks_verification(audience=(custom_audience,))

        with allure_step_with_separate_logging("step_send_request"):
            token = oauth_jwt.build_token(
                jwt_keys["trusted"], audience=custom_audience, roles=(REQUIRED_ROLE,)
            )
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=200
            )
