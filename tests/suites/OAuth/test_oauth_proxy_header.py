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
from libraries import oauth_proxy_header
from libraries import utils
from suites.suite_order import SuiteOrder

# aaa-shiro's Oauth2ProxyHeaderFilter/Realm trust a reverse proxy's
# X-Forwarded-User / X-Forwarded-Groups headers instead of validating any
# token themselves -- the real OAuth2/OIDC handshake is assumed to have
# already happened upstream. The filter is only set for one specific
# RESTCONF endpoint, ietf-yang-library:yang-library. The suite's
# shiro-configuration replaces the whole `urls` list, so it ends with the
# default "/** = authcBasic" catch-all: every other URL (including the
# suite's own data/aaa-app-config writes) still requires Basic auth
# (admin/admin), and the proxy-header chain is exercised alongside it.
#
# Sent to the JAX-RS RESTCONF endpoint (odl-restconf-nb-jaxrs), not the
# Netty one (odl-restconf-nb) since only the JAX-RS supports oauth.
PROTECTED_URI = f"{jaxrs_restconf.RESTCONF_ROOT}/data/ietf-yang-library:yang-library"
# Any name works: ODL takes the user from the header without looking it up,
# so only the role sent with it decides the outcome.
USERNAME = "alice"
USERNAME_WITH_DIGIT = f"{USERNAME}1"
REQUIRED_ROLE = "netconf-admin-role"
OTHER_ROLE = "some-other-role"
OAUTH2_PROXY_HEADER_SHIRO_CONFIGURATION_FILE = (
    "variables/oauth/proxy_header/shiro_configuration.json"
)


def _wait_until_user_gets_status(
    username: str, groups: str, expected_code: int, timeout: int = 30
):
    """Polls a request with the given proxy headers until it gets
    `expected_code`, confirming which configuration is live.

    Args:
        username (str): Value to send as X-Forwarded-User.
        groups (str): Value to send as X-Forwarded-Groups.
        expected_code (int): Status code to wait for.
        timeout (int): Seconds to keep polling, one request per second.
    """
    utils.wait_until_function_pass(
        timeout,
        1,
        oauth_proxy_header.get_with_proxy_headers,
        PROTECTED_URI,
        username=username,
        groups=groups,
        expected_code=expected_code,
    )


@pytest.mark.authentication
@pytest.mark.functional
@pytest.mark.standalone
@pytest.mark.oauth
@pytest.mark.oauth_proxy_header
@pytest.mark.usefixtures("odl_standalone")
@pytest.mark.run(order=SuiteOrder.OAUTH_PROXY_HEADER)
class TestOAuthProxyHeader:
    """Tests for aaa-shiro's OAuth2 Proxy Header authentication.

    ODL never validates a token here: it trusts X-Forwarded-User /
    X-Forwarded-Groups headers as if a reverse proxy had already performed
    the OAuth2/OIDC handshake. No JWT token involved.
    """

    @pytest.fixture(scope="class", autouse=True)
    def suite_setup(self, request, jaxrs_restconf_endpoint):
        """Wires the Oauth2ProxyHeaderFilter/Realm in for the suite on the
        JAX-RS RESTCONF endpoint (the only one this feature is reachable
        through), and reverts this at the end so other suites are
        unaffected.

        Logs its steps directly: the per-test step logging is
        function-scoped, and pytest doesn't allow this class-scoped fixture
        to depend on it.

        The restore is registered as a finalizer before the write, so it
        still runs if anything after the write fails (e.g. ODL not coming
        back up after the restart).
        """
        with infra.log_step("step_save_initial_shiro_configuration"):
            initial_state = shiro.read_shiro_configuration()

        def _restore():
            with infra.log_step("step_restore_initial_shiro_configuration"):
                shiro.write_shiro_configuration_and_restart(initial_state)

        request.addfinalizer(_restore)
        with infra.log_step("step_set_oauth2_proxy_header_shiro_configuration"):
            proxy_header_shiro_config = json.loads(
                infra.get_file_content(OAUTH2_PROXY_HEADER_SHIRO_CONFIGURATION_FILE)
            )
            shiro.write_shiro_configuration_and_restart(proxy_header_shiro_config)

    @pytest.fixture
    def override_parser_config(self, request, allure_step_with_separate_logging):
        """Returns a callable that rewrites the oauth2proxyheaderparser
        config to custom settings, with any parameter not given falling
        back to its default, restoring plain defaults at the end. Used by
        tests that need custom validation settings for the header values.
        """

        def _set(overrides: dict):
            with allure_step_with_separate_logging("step_set_parser_config"):
                oauth_proxy_header.set_parser_config(overrides)

        def _reset():
            with allure_step_with_separate_logging("step_reset_parser_config"):
                oauth_proxy_header.reset_parser_config()

        request.addfinalizer(_reset)
        return _set

    @pytest.fixture
    def odl_403_roles_filter_settings(self, request):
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

        The request carries proxy headers of a user with a different role.
        """

        with infra.log_step("step_save_initial_roles_filter"):
            initial_value = shiro.read_main_pair_value(shiro.ROLES_KEY)

        def _restore_roles_filter():
            with infra.log_step("step_revert_roles_filter"):
                shiro.write_main_pair_value(shiro.ROLES_KEY, initial_value)
                _wait_until_user_gets_status(USERNAME, OTHER_ROLE, 401)

        request.addfinalizer(_restore_roles_filter)

        with infra.log_step("step_set_odl_403_roles_filter"):
            shiro.write_main_pair_value(
                shiro.ROLES_KEY, shiro.ODL_ROLES_AUTHORIZATION_FILTER_CLASS
            )
            _wait_until_user_gets_status(USERNAME, OTHER_ROLE, 403)

    # -----------------------------------------------------------------
    # Positive & Happy Path (HTTP 200)
    # -----------------------------------------------------------------

    @allure.description(
        "User with proper permissions using Proxy Headers receives a 200."
    )
    def test_standard_success(self, allure_step_with_separate_logging):
        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI,
                username=USERNAME,
                groups=REQUIRED_ROLE,
                expected_code=200,
            )

    @allure.description(
        textwrap.dedent(
            """
            User with a proper Proxy Header carrying multiple made-up roles, \
            plus one valid role, still receives a 200.
            """
        )
    )
    def test_partial_role_match(self, allure_step_with_separate_logging):
        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI,
                username=USERNAME,
                groups=f"made-up-role-1,made-up-role-2,{REQUIRED_ROLE}",
                expected_code=200,
            )

    @allure.description(
        textwrap.dedent(
            """
            User with a proper Proxy Header whose group value carries the \
            `role:` prefix (ignored when the role is matched) still \
            receives a 200.
            """
        )
    )
    def test_prefixed_role_matching(self, allure_step_with_separate_logging):
        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI,
                username=USERNAME,
                groups=f"role:{REQUIRED_ROLE}",
                expected_code=200,
            )

    # -----------------------------------------------------------------
    # Authorization Failures (HTTP 401 / 403)
    # -----------------------------------------------------------------
    # By default, an authenticated user without the required role gets a
    # 401. Each case is repeated with ODLRolesAuthorizationFilter configured
    # as the `roles` filter, which answers 403 instead.

    @allure.description(
        "User without proper permission using Proxy Headers receives a 401."
    )
    def test_insufficient_permissions(self, allure_step_with_separate_logging):
        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI,
                username=USERNAME,
                groups=OTHER_ROLE,
                expected_code=401,
            )

    @allure.description(
        textwrap.dedent(
            """
            With ODLRolesAuthorizationFilter configured as the `roles` filter, a \
            user without proper permission using Proxy Headers receives a 403 \
            instead of the default 401.
            """
        )
    )
    def test_insufficient_permissions_with_odl_roles_filter(
        self, allure_step_with_separate_logging, odl_403_roles_filter_settings
    ):
        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI,
                username=USERNAME,
                groups=OTHER_ROLE,
                expected_code=403,
            )

    @allure.description(
        textwrap.dedent(
            """
            User using Proxy Headers without the groups field is still \
            authenticated, but has no role, so receives a 401 like a user with \
            the wrong role.
            """
        )
    )
    def test_missing_groups_field(self, allure_step_with_separate_logging):
        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI, username=USERNAME, expected_code=401
            )

    @allure.description(
        textwrap.dedent(
            """
            With ODLRolesAuthorizationFilter configured as the `roles` filter, a \
            user using Proxy Headers without the groups field receives a 403 \
            instead of the default 401.
            """
        )
    )
    def test_missing_groups_field_with_odl_roles_filter(
        self, allure_step_with_separate_logging, odl_403_roles_filter_settings
    ):
        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI, username=USERNAME, expected_code=403
            )

    # -----------------------------------------------------------------
    # Missing Identity (HTTP 401)
    # -----------------------------------------------------------------

    @allure.description("User without any Proxy headers at all receives a 401.")
    def test_missing_all_headers(self, allure_step_with_separate_logging):
        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(PROTECTED_URI, expected_code=401)

    @allure.description(
        "User using Proxy Headers without the username field receives a 401."
    )
    def test_missing_username_field(self, allure_step_with_separate_logging):
        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI, groups=REQUIRED_ROLE, expected_code=401
            )

    # -----------------------------------------------------------------
    # Configuration & Boundary Constraints
    # -----------------------------------------------------------------
    # Each length limit is checked from both sides: one character short rejects
    # the request, an exact fit accepts it. The default settings already
    # accept these requests, so each test expecting a 200 first applies a
    # rejecting value and waits for a 401: the 200 can then only come from
    # the new value.

    @allure.description(
        textwrap.dedent(
            """
            With max-header-length one less than the X-Forwarded-Groups value \
            length, that header is ignored, so the user is authenticated but has \
            no role: a 401. The limit does not apply to X-Forwarded-User.
            """
        )
    )
    def test_max_header_length_exceeded(
        self, allure_step_with_separate_logging, override_parser_config
    ):
        with allure_step_with_separate_logging("step_set_max_header_length"):
            override_parser_config({"max-header-length": str(len(REQUIRED_ROLE) - 1)})

        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI,
                username=USERNAME,
                groups=REQUIRED_ROLE,
                expected_code=401,
            )

    @allure.description(
        textwrap.dedent(
            """
            With max-header-length equal to the X-Forwarded-Groups value length, \
            the header is accepted: a 200.
            """
        )
    )
    def test_max_header_length_exact(
        self, allure_step_with_separate_logging, override_parser_config
    ):
        with allure_step_with_separate_logging("step_set_rejecting_max_header_length"):
            override_parser_config({"max-header-length": str(len(REQUIRED_ROLE) - 1)})
        with allure_step_with_separate_logging("step_wait_until_rejected"):
            _wait_until_user_gets_status(USERNAME, REQUIRED_ROLE, 401)

        with allure_step_with_separate_logging("step_set_max_header_length"):
            override_parser_config({"max-header-length": str(len(REQUIRED_ROLE))})
        with allure_step_with_separate_logging("step_wait_until_accepted"):
            _wait_until_user_gets_status(USERNAME, REQUIRED_ROLE, 200)

    @allure.description(
        textwrap.dedent(
            """
            With max-role-length one less than the required role's length, that \
            role is ignored, so the user lacks it: a 401.
            """
        )
    )
    def test_max_role_length_exceeded(
        self, allure_step_with_separate_logging, override_parser_config
    ):
        with allure_step_with_separate_logging("step_set_max_role_length"):
            override_parser_config({"max-role-length": str(len(REQUIRED_ROLE) - 1)})

        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI,
                username=USERNAME,
                groups=REQUIRED_ROLE,
                expected_code=401,
            )

    @allure.description(
        textwrap.dedent(
            """
            With max-role-length equal to the required role's length, the role \
            is kept: a 200.
            """
        )
    )
    def test_max_role_length_exact(
        self, allure_step_with_separate_logging, override_parser_config
    ):
        with allure_step_with_separate_logging("step_set_rejecting_max_role_length"):
            override_parser_config({"max-role-length": str(len(REQUIRED_ROLE) - 1)})
        with allure_step_with_separate_logging("step_wait_until_rejected"):
            _wait_until_user_gets_status(USERNAME, REQUIRED_ROLE, 401)

        with allure_step_with_separate_logging("step_set_max_role_length"):
            override_parser_config({"max-role-length": str(len(REQUIRED_ROLE))})
        with allure_step_with_separate_logging("step_wait_until_accepted"):
            _wait_until_user_gets_status(USERNAME, REQUIRED_ROLE, 200)

    @allure.description(
        textwrap.dedent(
            """
            With max-user-length one less than the username's length, the \
            username is rejected and the user is not authenticated at all: a \
            401.
            """
        )
    )
    def test_max_user_length_exceeded(
        self, allure_step_with_separate_logging, override_parser_config
    ):
        with allure_step_with_separate_logging("step_set_max_user_length"):
            override_parser_config({"max-user-length": str(len(USERNAME) - 1)})

        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI,
                username=USERNAME,
                groups=REQUIRED_ROLE,
                expected_code=401,
            )

    @allure.description(
        textwrap.dedent(
            """
            With max-user-length equal to the username's length, the username \
            is accepted: a 200.
            """
        )
    )
    def test_max_user_length_exact(
        self, allure_step_with_separate_logging, override_parser_config
    ):
        with allure_step_with_separate_logging("step_set_rejecting_max_user_length"):
            override_parser_config({"max-user-length": str(len(USERNAME) - 1)})
        with allure_step_with_separate_logging("step_wait_until_rejected"):
            _wait_until_user_gets_status(USERNAME, REQUIRED_ROLE, 401)

        with allure_step_with_separate_logging("step_set_max_user_length"):
            override_parser_config({"max-user-length": str(len(USERNAME))})
        with allure_step_with_separate_logging("step_wait_until_accepted"):
            _wait_until_user_gets_status(USERNAME, REQUIRED_ROLE, 200)

    @allure.description(
        textwrap.dedent(
            """
            With allowed-chars set to letters, digits and hyphen, a username \
            containing a digit and the required role, which contains a hyphen, \
            are both accepted: a 200.
            """
        )
    )
    def test_custom_allowed_chars_accepts_valid_values(
        self, allure_step_with_separate_logging, override_parser_config
    ):
        with allure_step_with_separate_logging("step_set_rejecting_allowed_chars"):
            override_parser_config({"allowed-chars": "[a-zA-Z-]"})
        with allure_step_with_separate_logging("step_wait_until_rejected"):
            _wait_until_user_gets_status(USERNAME_WITH_DIGIT, REQUIRED_ROLE, 401)

        with allure_step_with_separate_logging("step_set_allowed_chars"):
            override_parser_config({"allowed-chars": "[a-zA-Z0-9-]"})
        with allure_step_with_separate_logging("step_wait_until_accepted"):
            _wait_until_user_gets_status(USERNAME_WITH_DIGIT, REQUIRED_ROLE, 200)

    @allure.description(
        textwrap.dedent(
            """
            With allowed-chars set to letters and hyphen, a username containing \
            a digit is rejected and the user is not authenticated at all: a 401. \
            The hyphen stays allowed, so the required role remains valid.
            """
        )
    )
    def test_character_restriction_violation_username(
        self, allure_step_with_separate_logging, override_parser_config
    ):
        with allure_step_with_separate_logging("step_set_allowed_chars"):
            override_parser_config({"allowed-chars": "[a-zA-Z-]"})

        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI,
                username=USERNAME_WITH_DIGIT,
                groups=REQUIRED_ROLE,
                expected_code=401,
            )

    @allure.description(
        textwrap.dedent(
            """
            With allowed-chars set to letters only, the required role, which \
            contains a hyphen, is ignored, so the user lacks it: a 401. The \
            username is still accepted.
            """
        )
    )
    def test_character_restriction_violation_role(
        self, allure_step_with_separate_logging, override_parser_config
    ):
        with allure_step_with_separate_logging("step_set_allowed_chars"):
            override_parser_config({"allowed-chars": "[a-zA-Z]"})

        with allure_step_with_separate_logging("step_send_request"):
            oauth_proxy_header.get_with_proxy_headers(
                PROTECTED_URI,
                username=USERNAME,
                groups=REQUIRED_ROLE,
                expected_code=401,
            )
