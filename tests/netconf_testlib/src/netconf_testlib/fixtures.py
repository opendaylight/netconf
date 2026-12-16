#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#
"""Pytest fixtures shared by suites testing ODL over NETCONF and RESTCONF.

A test project activates them from its root conftest.py, after the generic
ODL fixtures of the controller test library::

    pytest_plugins = ["controller_testlib.fixtures", "netconf_testlib.fixtures"]

The order matters: a fixture from a later plugin overrides one of the same
name from an earlier plugin, and some fixtures here replace generic ones.

Projects adjust them by overriding, in their own conftest.py, the small
fixture that provides the Karaf features the cluster members start with.
"""

from collections.abc import Callable, Iterator

import pytest

from controller_testlib import infra
from netconf_testlib import cluster
from netconf_testlib.variables import variables

CONTROLLER_PLUGIN = "controller_testlib.fixtures"


def pytest_configure(config: pytest.Config):
    """Fails the session unless the controller plugin is loaded before this
    one, which the fixture overrides here rely on."""
    names = [name for name, _ in config.pluginmanager.list_name_plugin()]
    if CONTROLLER_PLUGIN not in names or names.index(CONTROLLER_PLUGIN) > names.index(
        __name__
    ):
        raise pytest.UsageError(
            f'List "{CONTROLLER_PLUGIN}" before "{__name__}" in pytest_plugins.'
        )


@pytest.fixture(scope="session")
def get_active_karaf_hosts() -> Callable[[], list[str]]:
    """Provides a function listing the Karaf instances currently under test.

    Returns every cluster member once a cluster has been set up in this
    session, and the single standalone instance otherwise.

    Returns:
        Callable[[], list[str]]: Function returning the Karaf host addresses.
    """
    return cluster.active_nodes


@pytest.fixture(scope="session")
def odl_cluster_features() -> list[str]:
    """Karaf features every cluster member is started with.

    Projects override this with the features their cluster suites need.

    Returns:
        list[str]: Karaf feature names.
    """
    return ["odl-infrautils-ready", "odl-restconf-nb", "odl-jolokia"]


@pytest.fixture(scope="session")
def odl_three_node_cluster(odl_cluster_features: list[str]) -> Iterator[None]:
    """Runs a 3-node ODL cluster for the whole session.

    Stages one Karaf distribution per configured cluster member address,
    wires them into a single cluster, starts every member and waits until
    all of them report they are ready. Every Karaf instance is stopped at
    the end of the session, also when the start fails.

    Args:
        odl_cluster_features (list[str]): Karaf features to install.

    Yields:
        None
    """
    try:
        cluster.setup_cluster()
        cluster.start_cluster(odl_cluster_features)
        cluster.wait_cluter_ready(timeout=variables.ODL_READY_TIMEOUT)
        for member_ip in variables.CLUSTER_MEMBER_IPS:
            infra.execute_karaf_command(
                f"log:set {variables.KARAF_LOG_LEVEL}", host=member_ip
            )
        yield
    finally:
        infra.stop_all_karaf_instances()
