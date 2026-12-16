#
# Copyright (c) 2025 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

import logging
import pytest

from controller_testlib import infra

pytest_plugins = ["controller_testlib.fixtures", "netconf_testlib.fixtures"]

log = logging.getLogger(__name__)


@pytest.hookimpl(trylast=True)
def pytest_collection_modifyitems(items):
    """Prevents standalone and cluster tests from running in the same session.

    Both fixtures share the same ODL directory and ports, causing conflicts if run
    together. When both are collected, standalone takes priority and cluster is skipped.

    trylast=True ensures this runs after -m/-k filtering so explicit selections
    (like `-m cluster`) are not overridden.

    Args:
        items (list[pytest.Item]): Tests collected for this session.

    Returns:
        None
    """
    has_standalone = any(item.get_closest_marker("standalone") for item in items)
    has_cluster = any(item.get_closest_marker("cluster") for item in items)

    if not (has_standalone and has_cluster):
        return

    skip_cluster = pytest.mark.skip(
        reason="Skipped: standalone and cluster tests cannot run in the same "
        "session; standalone takes priority."
    )
    for item in items:
        if item.get_closest_marker("cluster"):
            item.add_marker(skip_cluster)


@pytest.fixture(scope="session")
def odl_features() -> list[str]:
    """Karaf features the standalone ODL is started with."""
    return [
        "odl-infrautils-ready",
        "odl-restconf-nb",
        "odl-netconf-mdsal",
        "odl-restconf-openapi",
        "odl-clustering-test-app",
        "odl-netconf-topology",
        "odl-netconf-callhome-ssh",
    ]


@pytest.fixture(scope="session")
def odl_cluster_features() -> list[str]:
    """Karaf features every cluster member is started with."""
    return [
        "odl-infrautils-ready",
        "odl-restconf-nb",
        "odl-netconf-clustered-topology",
        "odl-jolokia",
    ]


@pytest.fixture(scope="class")
def teardown_kill_all_running_ssereceiver_processes():
    """Fixture to stop ssereceiver instaces at the end of test class execution

    Args:
        None

    Returns:
        None
    """
    yield
    infra.shell(
        (
            r"pkill -f '^(.*/)?python3?\s+.*ssereceiver.py' || "
            r"echo 'No running instance of ssereceiver.py script.'"
        )
    )
