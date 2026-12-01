#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

import json
import textwrap

import allure
import pytest

from libraries import aaa_shiro_config as shiro
from libraries import infra
from libraries import jaxrs_restconf
from libraries import oauth_jwt
from libraries import oauth_keycloak
from libraries import utils
from suites.suite_order import SuiteOrder

# aaa-shiro's BearerJwtRealm checked against a real Keycloak instance: tokens
# are issued by Keycloak and verified against its own JWKS endpoint, so ODL is
# tested with tokens the tests did not build themselves. Covers acceptance with
# the standard and a custom audience, and rejection of a token forged with an
# unrelated key, a token without a role claim, a wrong expected issuer and a
# token whose signing key was disabled after it was issued.
#
# The Bearer filter is only set for one specific RESTCONF endpoint,
# ietf-yang-library:modules-state; every other URL still requires Basic auth
# (admin/admin). Sent to the JAX-RS RESTCONF endpoint (odl-restconf-nb-jaxrs),
# not the Netty one (odl-restconf-nb) since only the JAX-RS supports oauth.
PROTECTED_URI = (
    f"{jaxrs_restconf.RESTCONF_ROOT}/data/ietf-yang-library:modules-state"
    "?content=nonconfig"
)
REQUIRED_ROLE = "netconf-admin-role"
OAUTH2_BEARER_JWT_SHIRO_CONFIGURATION_FILE = (
    "variables/oauth/bearer_jwt/shiro_configuration.json"
)


@pytest.mark.authentication
@pytest.mark.functional
@pytest.mark.standalone
@pytest.mark.oauth
@pytest.mark.oauth_jwt
@pytest.mark.keycloak
@pytest.mark.usefixtures("odl_standalone")
@pytest.mark.run(order=SuiteOrder.BEARER_JWT_TOKEN_KEYCLOAK)
class TestBearerJwtTokenKeycloak:
    """Validates aaa-shiro's BearerJwtRealm against a real Keycloak instance.

    Requires Keycloak already running, started beforehand by the Keycloak
    start script in the tools directory; nothing in the test run starts it
    automatically.

    Test order only affects run time: changing the realm settings costs a
    Karaf restart, so tests needing the same settings are kept together.
    """

    @pytest.fixture(scope="class", autouse=True)
    def suite_setup(self, request, jaxrs_restconf_endpoint):
        """Wires BearerJwtRealm in for the suite on the JAX-RS RESTCONF
        endpoint, with its settings reset to their defaults, and reverts
        this at the end so other suites are unaffected.
        """
        with infra.log_step("step_save_initial_configuration"):
            initial_state = shiro.read_shiro_configuration()
            initial_realm_config = oauth_jwt.read_realm_config_file()

        def _restore():
            with infra.log_step("step_restore_initial_configuration"):
                oauth_jwt.restore_realm_config_file(initial_realm_config)
                shiro.write_shiro_configuration_and_restart(initial_state)

        request.addfinalizer(_restore)
        with infra.log_step("step_set_bearer_jwt_shiro_configuration"):
            oauth_jwt.write_realm_config({"jwks-uri": ""})
            bearer_jwt_shiro_config = json.loads(
                infra.get_file_content(OAUTH2_BEARER_JWT_SHIRO_CONFIGURATION_FILE)
            )
            shiro.write_shiro_configuration_and_restart(bearer_jwt_shiro_config)

    @pytest.fixture(scope="class")
    def enable_keycloak_verification(self):
        """Returns a callable that points BearerJwtRealm at Keycloak's real
        jwks-uri/issuer/audience.

        Class-scoped, so the callable only restarts Karaf when the requested
        settings change.

        Logs its steps directly rather than through the per-test step
        logging fixture, since that one is function-scoped.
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
        the meantime, so the realm is left exactly as it was found
        regardless of how the test turns out.

        The restore is registered as a finalizer before anything is
        disabled, so it still runs if the test fails half-way.
        """
        with allure_step_with_separate_logging("step_save_initial_signing_keys"):
            signing_key_component_id = (
                oauth_keycloak.find_active_rs256_signing_component_id()
            )
            component_ids_before = oauth_keycloak.list_key_provider_component_ids()

        def _restore():
            with allure_step_with_separate_logging("step_restore_signing_keys"):
                oauth_keycloak.enable_signing_key(signing_key_component_id)
                component_ids_after = oauth_keycloak.list_key_provider_component_ids()
                for fallback_id in component_ids_after - component_ids_before:
                    oauth_keycloak.delete_key_provider_component(fallback_id)

        request.addfinalizer(_restore)

        def _disable():
            with allure_step_with_separate_logging("step_disable_keycloak_signing_key"):
                oauth_keycloak.disable_signing_key(signing_key_component_id)

        return _disable

    @pytest.fixture
    def odl_403_roles_filter_settings(self, request, enable_keycloak_verification):
        """Replaces Shiro's built-in `roles` filter with
        ODLRolesAuthorizationFilter for one test, restoring it afterwards.
        Used by the tests that check the 403 variant of an
        authorization-failure scenario - every other test relies on Shiro's
        own default (401) behavior.

        The restore is registered before the switch, so it also runs if the
        switch fails. A live reload alone isn't reliable proof the change
        was picked up, so both changes are confirmed by repeating a request
        until it gets 403 with the replacement filter, and 401 once the
        original is back.

        The request carries a real token from the Keycloak client without the
        role mapper. Keycloak verification is enabled first, so that token is
        checked against known realm settings.
        """
        enable_keycloak_verification(oauth_keycloak.STANDARD_AUDIENCE)
        token = oauth_keycloak.fetch_access_token(
            oauth_keycloak.NO_ROLE_MAPPER_CLIENT_ID
        )

        def _wait_until_unauthorized_user_gets_status(expected_code):
            utils.wait_until_function_pass(
                30,
                1,
                oauth_jwt.get_with_bearer_token,
                PROTECTED_URI,
                token=token,
                expected_code=expected_code,
            )

        with infra.log_step("step_save_initial_roles_filter"):
            initial_value = shiro.read_main_pair_value(shiro.ROLES_KEY)

        def _restore_roles_filter():
            with infra.log_step("step_revert_roles_filter"):
                shiro.write_main_pair_value(shiro.ROLES_KEY, initial_value)
                _wait_until_unauthorized_user_gets_status(401)

        request.addfinalizer(_restore_roles_filter)

        with infra.log_step("step_set_odl_403_roles_filter"):
            shiro.write_main_pair_value(
                shiro.ROLES_KEY, shiro.ODL_ROLES_AUTHORIZATION_FILTER_CLASS
            )
            _wait_until_unauthorized_user_gets_status(403)

    # -----------------------------------------------------------------
    # Standard-audience, default-issuer group (HTTP 200/401/403)
    # -----------------------------------------------------------------
    # Same realm settings (Keycloak's real jwks-uri and issuer,
    # STANDARD_AUDIENCE); only the token differs.

    @allure.description(
        textwrap.dedent(
            """
            A real, Keycloak-issued access token (client_credentials grant) \
            with the configured audience and a matching role claim is \
            accepted: a 200, proving acceptance of a token the test did not \
            build itself.
            """
        )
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
            Keycloak's real JWKS endpoint, proving the signature is actually \
            checked against a real external key rather than any token whose \
            claims merely look right being trusted.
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
            The token carries no role claim at all, because the issuing \
            client was never set up to add one - proving the role check \
            against a realistically misconfigured OIDC client, not just a \
            deliberately wrong token.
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
            mapper token receives a 403 instead of the 401 it gets with \
            Shiro's default filter - the identity is known, just not the \
            required role.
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
    # Needs a different expected-audience.

    @allure.description(
        textwrap.dedent(
            """
            A real, Keycloak-issued access token carrying a non-default \
            audience value, with expected-audience configured to match, is \
            accepted: a 200.
            """
        )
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
    # Needs a deliberately wrong expected-issuer.

    @allure.description(
        textwrap.dedent(
            """
            A real, validly-signed Keycloak token is rejected when \
            expected-issuer is configured to a different value than \
            Keycloak's actual issuer: a 401. Unlike every other rejection \
            case in this file, the token itself is perfectly valid - only \
            the server's own expected-issuer configuration doesn't match, \
            proving the issuer exact-match check is actually enforced.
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
    # Needs a forced restart so ODL picks up the disabled signing key.

    @allure.description(
        textwrap.dedent(
            """
            A real Keycloak token, valid at the time it was issued, is \
            rejected once its signing key is subsequently disabled on the \
            realm - a realistic key-rotation/compromise-response scenario: \
            a 401. The key is disabled only after the token already \
            exists, and verification is deliberately re-enabled a second \
            time afterwards, forced, so ODL picks up the realm's \
            current keys rather than the ones it saw the first time - \
            proving rejection reflects the live JWKS, not a stale one.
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
