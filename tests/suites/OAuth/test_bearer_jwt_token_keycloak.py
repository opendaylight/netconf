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
from libraries import oauth_jwt
from libraries import oauth_keycloak
from suites.suite_order import SuiteOrder

# Covers the happy-path cases (a valid token, with the default and with a
# custom audience) using a real, independently-issued Keycloak token rather
# than one this project forged itself - see oauth_keycloak.py's module
# docstring for why that's a meaningfully stronger check than "did ODL
# accept a token built by this suite's own forging code". Every other
# BearerJwtRealm scenario (invalid signature, wrong/missing audience,
# expired, premature, alg:none, alg:null, insufficient permissions) stays in
# test_bearer_jwt_token.py instead - no real identity provider would ever
# issue a deliberately invalid token, so there is nothing for Keycloak to
# add there.
#
# Same protected endpoint and shiro-configuration as test_bearer_jwt_token.py
# - see its comments for the details.
PROTECTED_URI = (
    f"{jaxrs_restconf.RESTCONF_ROOT}/data/ietf-yang-library:modules-state"
    "?content=nonconfig"
)
REQUIRED_ROLE = "netconf-admin-role"
OAUTH2_BEARER_JWT_SHIRO_CONFIGURATION_FILE = (
    "variables/oauth/bearer_jwt/shiro_configuration.json"
)

log = logging.getLogger(__name__)


@pytest.mark.authentication
@pytest.mark.functional
@pytest.mark.standalone
@pytest.mark.oauth
@pytest.mark.keycloak
@pytest.mark.usefixtures("odl_standalone")
@pytest.mark.run(order=SuiteOrder.BEARER_JWT_TOKEN_KEYCLOAK)
class TestBearerJwtTokenKeycloak:
    """Validates aaa-shiro's BearerJwtRealm against a real Keycloak instance.

    Requires Keycloak already running - see tools/start_keycloak.sh - the
    same way callhome/KeyAuth require tools/start_netopeer.sh; nothing in
    the test run starts it automatically.
    """

    @pytest.fixture(scope="class", autouse=True)
    def suite_setup(self, request):
        """Installs the JAX-RS RESTCONF endpoint, wires BearerJwtRealm in
        for the suite with its settings reset to their defaults, and
        reverts this at the end. See test_bearer_jwt_token.py's identical
        fixture for the details.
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
    def enable_keycloak_verification(self):
        """Returns a callable that points BearerJwtRealm at Keycloak's real
        jwks-uri/issuer/audience.

        Class-scoped: the callable goes through
        oauth_keycloak.enable_verification_against_keycloak ->
        oauth_jwt.ensure_realm_config, which only pays for a Karaf restart
        when the requested settings actually change from whatever was last
        applied. Most tests below share the same settings, so this
        collapses most of this class's config changes onto a single
        restart - see each test's placement in this file for which group
        it belongs to.

        Uses infra.log_step rather than the allure_step_with_separate_logging
        fixture, since that one is function-scoped.
        """

        def _enable(audience: str, issuer: str | None = None, force: bool = False):
            with infra.log_step("step_ensure_keycloak_realm_config"):
                oauth_keycloak.enable_verification_against_keycloak(
                    audience, issuer=issuer, force=force
                )

        return _enable

    @pytest.fixture
    def disable_signing_key_after_issuance(
        self, request, allure_step_with_separate_logging
    ):
        """Returns a callable that disables the realm's current active RS256
        signing key, restoring it at the end of the test - including
        deleting whatever fallback signing key Keycloak auto-generated in
        the meantime (see oauth_keycloak.disable_signing_key), so the realm
        is left exactly as it was found regardless of how the test turns
        out.

        The restore is registered as a finalizer before anything is
        disabled, so it still runs if the test fails half-way.
        """
        with allure_step_with_separate_logging("step_save_initial_signing_keys"):
            original_component_id = (
                oauth_keycloak.find_active_rs256_signing_component_id()
            )
            before_ids = oauth_keycloak.list_key_provider_component_ids()

        def _restore():
            with allure_step_with_separate_logging("step_restore_signing_keys"):
                oauth_keycloak.enable_signing_key(original_component_id)
                after_ids = oauth_keycloak.list_key_provider_component_ids()
                for fallback_id in after_ids - before_ids:
                    oauth_keycloak.delete_key_provider_component(fallback_id)

        request.addfinalizer(_restore)

        def _disable():
            with allure_step_with_separate_logging("step_disable_keycloak_signing_key"):
                oauth_keycloak.disable_signing_key(original_component_id)

        return _disable

    @pytest.fixture
    def odl_403_roles_filter_settings(
        self, request, allure_step_with_separate_logging, enable_keycloak_verification
    ):
        """Temporarily overrides Shiro's built-in `roles` filter with
        ODLRolesAuthorizationFilter, reverting it afterwards. Used by the
        tests that check the 403 variant of an authorization-failure
        scenario - every other test relies on Shiro's own default (401)
        behavior.

        The revert is registered as a finalizer before the write, so it
        still runs if the write's reload confirmation fails.

        Both the override and its revert are confirmed by polling a request
        with an authenticated but unauthorized user's token - one from a
        Keycloak client without the role mapper - until it gets the
        expected status: 403 with the override, 401 once Shiro's default
        `roles` filter is back. See test_bearer_jwt_token.py's identical
        fixture for why. Keycloak verification is enabled first, so that
        token is checked against known realm settings.
        """
        enable_keycloak_verification(oauth_keycloak.STANDARD_AUDIENCE)

        def _unauthorized_user_token():
            return oauth_keycloak.fetch_access_token(
                oauth_keycloak.NO_ROLE_MAPPER_CLIENT_ID
            )

        with allure_step_with_separate_logging("step_save_initial_roles_filter"):
            initial_value = shiro.read_main_pair_value(shiro.ROLES_KEY)

        def _revert():
            with allure_step_with_separate_logging("step_revert_roles_filter"):
                shiro.write_main_pair_value(shiro.ROLES_KEY, initial_value)
                oauth_jwt.wait_until_bearer_token_gets_status(
                    PROTECTED_URI, _unauthorized_user_token(), 401
                )

        request.addfinalizer(_revert)
        with allure_step_with_separate_logging("step_set_odl_403_roles_filter"):
            shiro.write_main_pair_value(
                shiro.ROLES_KEY, shiro.ODL_ROLES_AUTHORIZATION_FILTER_CLASS
            )
            oauth_jwt.wait_until_bearer_token_gets_status(
                PROTECTED_URI, _unauthorized_user_token(), 403
            )

    # -----------------------------------------------------------------
    # Standard-audience, default-issuer group (HTTP 200/401/403)
    # -----------------------------------------------------------------
    # These four share the exact same server-side settings (Keycloak's
    # real jwks-uri, its real issuer, STANDARD_AUDIENCE) and only differ
    # in which token/client they exercise - kept consecutive so they
    # collapse onto a single restart instead of one each.

    @allure.description(
        "A real, Keycloak-issued access token (client_credentials grant) "
        "with the configured audience and a matching role claim is accepted: "
        "a 200. Unlike test_bearer_jwt_token.py's own standard_success, this "
        "proves acceptance of a token this suite did not build itself."
    )
    def test_standard_success_via_keycloak(
        self, allure_step_with_separate_logging, enable_keycloak_verification
    ):
        with allure_step_with_separate_logging("step_enable_keycloak_verification"):
            enable_keycloak_verification(oauth_keycloak.STANDARD_AUDIENCE)

        with allure_step_with_separate_logging("step_fetch_token"):
            token = oauth_keycloak.fetch_access_token(oauth_keycloak.STANDARD_CLIENT_ID)

        with allure_step_with_separate_logging("step_send_request"):
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=200
            )

    @allure.description(
        textwrap.dedent(
            """
            A token forged entirely outside Keycloak - signed with an \
            unrelated, locally-generated key, but claiming Keycloak's own \
            kid, issuer and audience - is rejected: a 401. Verified against \
            Keycloak's real JWKS endpoint, not this suite's own mock one: \
            this is the realistic version of "wrong signature", proving \
            BearerJwtRealm actually checks the signature cryptographically \
            against a real external key rather than trusting any token \
            whose claims merely look right.
            """
        )
    )
    def test_forged_token_rejected_by_real_jwks(
        self, allure_step_with_separate_logging, enable_keycloak_verification
    ):
        with allure_step_with_separate_logging("step_enable_keycloak_verification"):
            enable_keycloak_verification(oauth_keycloak.STANDARD_AUDIENCE)

        with allure_step_with_separate_logging("step_forge_token"):
            real_kid = oauth_keycloak.fetch_signing_kid()
            forged_key = oauth_jwt.generate_keypair()
            token = oauth_jwt.build_token(
                forged_key,
                kid=real_kid,
                issuer=oauth_keycloak.ISSUER,
                audience=oauth_keycloak.STANDARD_AUDIENCE,
                roles=(REQUIRED_ROLE,),
            )

        with allure_step_with_separate_logging("step_send_request"):
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    @allure.description(
        textwrap.dedent(
            """
            A real, validly-signed Keycloak token issued to a client that \
            was never configured with the groups-mapper is rejected: a 401. \
            Unlike test_bearer_jwt_token.py's own test_insufficient_permissions \
            (a hand-forged token carrying a *different* role claim), this \
            token carries no role claim at all, because the issuing client's \
            real Keycloak configuration was never set up to add one - \
            proving BearerJwtRealm's role check against a realistically \
            misconfigured OIDC client, not just a deliberately wrong one.
            """
        )
    )
    def test_missing_role_claim_rejected(
        self, allure_step_with_separate_logging, enable_keycloak_verification
    ):
        with allure_step_with_separate_logging("step_enable_keycloak_verification"):
            enable_keycloak_verification(oauth_keycloak.STANDARD_AUDIENCE)

        with allure_step_with_separate_logging("step_fetch_token"):
            token = oauth_keycloak.fetch_access_token(
                oauth_keycloak.NO_ROLE_MAPPER_CLIENT_ID
            )

        with allure_step_with_separate_logging("step_send_request"):
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    @allure.description(
        textwrap.dedent(
            """
            With Shiro's built-in `roles` filter overridden by aaa-shiro's \
            own ODLRolesAuthorizationFilter, the same client-with-no-role- \
            mapper token receives a 403 instead of the 401 \
            test_missing_role_claim_rejected above gives - the identity is \
            known, just not the required role.
            """
        )
    )
    def test_missing_role_claim_rejected_with_odl_roles_filter(
        self,
        allure_step_with_separate_logging,
        enable_keycloak_verification,
        odl_403_roles_filter_settings,
    ):
        with allure_step_with_separate_logging("step_enable_keycloak_verification"):
            enable_keycloak_verification(oauth_keycloak.STANDARD_AUDIENCE)

        with allure_step_with_separate_logging("step_fetch_token"):
            token = oauth_keycloak.fetch_access_token(
                oauth_keycloak.NO_ROLE_MAPPER_CLIENT_ID
            )

        with allure_step_with_separate_logging("step_send_request"):
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=403
            )

    # -----------------------------------------------------------------
    # Custom audience (HTTP 200)
    # -----------------------------------------------------------------
    # The one test in this file needing a different expected-audience -
    # pays for its own restart, isolated from the group above.

    @allure.description(
        "A real, Keycloak-issued access token carrying a non-default "
        "audience value, with expected-audience configured to match, is "
        "accepted: a 200."
    )
    def test_custom_audience_configuration_via_keycloak(
        self, allure_step_with_separate_logging, enable_keycloak_verification
    ):
        with allure_step_with_separate_logging("step_enable_keycloak_verification"):
            enable_keycloak_verification(oauth_keycloak.CUSTOM_AUDIENCE)

        with allure_step_with_separate_logging("step_fetch_token"):
            token = oauth_keycloak.fetch_access_token(
                oauth_keycloak.CUSTOM_AUDIENCE_CLIENT_ID
            )

        with allure_step_with_separate_logging("step_send_request"):
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=200
            )

    # -----------------------------------------------------------------
    # Mismatched issuer (HTTP 401)
    # -----------------------------------------------------------------
    # The one test needing a deliberately wrong expected-issuer - pays for
    # its own restart too.

    @allure.description(
        textwrap.dedent(
            """
            A real, validly-signed Keycloak token is rejected when \
            expected-issuer is configured to a different value than \
            Keycloak's actual issuer: a 401. Unlike every other rejection \
            case in this file, the token itself is perfectly valid - only \
            the server's own expected-issuer configuration doesn't match, \
            proving the issuer exact-match check is actually enforced (no \
            other test in either suite covers an issuer mismatch).
            """
        )
    )
    def test_mismatched_issuer_rejected(
        self, allure_step_with_separate_logging, enable_keycloak_verification
    ):
        with allure_step_with_separate_logging("step_enable_keycloak_verification"):
            enable_keycloak_verification(
                oauth_keycloak.STANDARD_AUDIENCE,
                issuer="http://wrong-issuer.example/realms/not-real",
            )

        with allure_step_with_separate_logging("step_fetch_token"):
            token = oauth_keycloak.fetch_access_token(oauth_keycloak.STANDARD_CLIENT_ID)

        with allure_step_with_separate_logging("step_send_request"):
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )

    # -----------------------------------------------------------------
    # Signing key removed after issuance (HTTP 401)
    # -----------------------------------------------------------------
    # Placed last: this test's own design needs two restarts regardless
    # of grouping - one to return to standard-audience settings (since
    # the previous test left expected-issuer wrong), and one forced
    # restart to pick up the just-revoked signing key despite the
    # settings themselves being unchanged.

    @allure.description(
        textwrap.dedent(
            """
            A real Keycloak token, valid at the time it was issued, is \
            rejected once its signing key is subsequently disabled on the \
            realm - a realistic key-rotation/compromise-response scenario: \
            a 401. The key is disabled only after the token already \
            exists, and verification is deliberately re-enabled a second \
            time afterwards, forced, to make BearerJwtRealm rebuild \
            against the realm's now-current state rather than trusting \
            whatever it had the first time - proving rejection reflects \
            the live JWKS, not a stale one.
            """
        )
    )
    def test_signing_key_removed_after_issuance_rejected(
        self,
        allure_step_with_separate_logging,
        enable_keycloak_verification,
        disable_signing_key_after_issuance,
    ):
        with allure_step_with_separate_logging("step_enable_keycloak_verification"):
            enable_keycloak_verification(oauth_keycloak.STANDARD_AUDIENCE)

        with allure_step_with_separate_logging("step_fetch_token"):
            token = oauth_keycloak.fetch_access_token(oauth_keycloak.STANDARD_CLIENT_ID)

        with allure_step_with_separate_logging("step_disable_signing_key"):
            disable_signing_key_after_issuance()
            enable_keycloak_verification(oauth_keycloak.STANDARD_AUDIENCE, force=True)

        with allure_step_with_separate_logging("step_send_request"):
            oauth_jwt.get_with_bearer_token(
                PROTECTED_URI, token=token, expected_code=401
            )
