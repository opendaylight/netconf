#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#
"""Checks the shared NETCONF integration fixtures in a throwaway pytest run.

Calls that would reach a shell, a Karaf instance or a cluster member are
replaced by fakes that record what they were asked to do, so no ODL is
needed.
"""

import pytest

from controller_testlib import infra
from netconf_testlib import cluster

PLUGIN_CONFTEST = (
    'pytest_plugins = ["controller_testlib.fixtures", "netconf_testlib.fixtures"]\n'
)


@pytest.fixture
def calls(monkeypatch: pytest.MonkeyPatch) -> list[tuple]:
    """Records the infra and cluster calls the fixtures make instead of
    running them, and starts every session in standalone mode."""
    recorded: list[tuple] = []

    def _record(name):
        return lambda *args, **kwargs: recorded.append((name, args, kwargs))

    for name in (
        "shell",
        "execute_karaf_command",
        "stop_all_karaf_instances",
        "log_message_to_karaf",
    ):
        monkeypatch.setattr(infra, name, _record(name))
    for name in ("start_cluster", "wait_cluter_ready"):
        monkeypatch.setattr(cluster, name, _record(name))
    monkeypatch.setattr(
        cluster, "setup_cluster", lambda: cluster.set_is_cluster_run(True)
    )
    cluster.set_is_cluster_run(False)
    yield recorded
    cluster.set_is_cluster_run(False)


def run_inner_session(pytester: pytest.Pytester, conftest: str, test_code: str):
    """Runs the given test code in a pytest session loading the plugin."""
    pytester.makeconftest(PLUGIN_CONFTEST + conftest)
    pytester.makepyfile(test_code)
    return pytester.runpytest_inprocess("-p", "no:cacheprovider")


def test_generic_odl_fixtures_are_available(pytester, calls):
    pytester.makeconftest(PLUGIN_CONFTEST)
    result = pytester.runpytest_inprocess("--fixtures")
    for name in ("odl_standalone", "step_tag_checker", "allure_step_with_separate_logging"):
        assert any(line.startswith(name) for line in result.outlines), name


def test_standalone_markers_go_to_single_node(pytester, calls):
    result = run_inner_session(pytester, "", "def test_x(): pass\n")
    result.assert_outcomes(passed=1)
    hosts = {c[2]["host"] for c in calls if c[0] == "log_message_to_karaf"}
    assert hosts == {cluster.ODL_IP}


def test_cluster_starts_with_overridden_features_and_logs_to_members(
    pytester, calls
):
    conftest = (
        "import pytest\n"
        "@pytest.fixture(scope='session')\n"
        "def odl_cluster_features():\n"
        "    return ['odl-feature-c']\n"
    )
    test_code = (
        "class TestCluster:\n"
        "    def test_x(self, odl_three_node_cluster):\n"
        "        pass\n"
    )
    result = run_inner_session(pytester, conftest, test_code)
    result.assert_outcomes(passed=1)

    assert ("start_cluster", (["odl-feature-c"],), {}) in calls
    assert calls[-1][0] == "stop_all_karaf_instances"
    test_hosts = [
        c[2]["host"]
        for c in calls
        if c[0] == "log_message_to_karaf" and c[1][0].startswith("Starting test")
    ]
    assert test_hosts == cluster.CLUSTER_MEMBER_IPS


def test_cluster_stops_karaf_when_members_do_not_become_ready(
    pytester, calls, monkeypatch
):
    def _fail(*args, **kwargs):
        raise AssertionError("cluster did not become ready")

    monkeypatch.setattr(cluster, "wait_cluter_ready", _fail)
    test_code = "def test_x(odl_three_node_cluster): pass\n"
    result = run_inner_session(pytester, "", test_code)
    result.assert_outcomes(errors=1)
    assert calls[-1][0] == "stop_all_karaf_instances"


@pytest.mark.parametrize(
    "plugins",
    [
        '["netconf_testlib.fixtures"]',
        '["netconf_testlib.fixtures", "controller_testlib.fixtures"]',
    ],
)
def test_session_fails_without_controller_plugin_loaded_first(pytester, calls, plugins):
    pytester.makeconftest(f"pytest_plugins = {plugins}\n")
    pytester.makepyfile("def test_x(): pass\n")
    result = pytester.runpytest_inprocess("-p", "no:cacheprovider")
    assert result.ret == pytest.ExitCode.USAGE_ERROR
    result.stderr.fnmatch_lines(["*controller_testlib.fixtures*before*"])
