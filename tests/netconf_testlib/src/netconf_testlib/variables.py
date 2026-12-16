#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#
# These variables are considered global and immutable, so their names are in ALL_CAPS.
#

from typing import ClassVar

from pydantic import computed_field

from controller_testlib.variables import ControllerVariables, LazyVariables


class NetconfVariables(ControllerVariables):
    """
    Adds the global test settings the NETCONF and RESTCONF helpers rely on,
    which can be overridden by environment variables.
    """

    ODL_USER: str = "admin"
    ODL_PASSWORD: str = "admin"
    RESTCONF_PORT: int = 8182
    RESTCONF_ROOT: str = "restconf"
    TOOLS_IP: str = "127.0.1.0"

    @computed_field
    @property
    def REST_API(self) -> str:
        """Computes the RESTCONF data API root URI."""
        return f"{self.RESTCONF_ROOT}/data"

    HEADERS: ClassVar[dict] = {"Content-Type": "application/json"}
    HEADERS_YANG_RFC8040_JSON: ClassVar[dict] = {
        "Content-Type": "application/yang-data+json"
    }
    MAX_HTTP_RESPONSE_BODY_LOG_SIZE: int = 10000
    ENABLE_GLOBAL_TEST_DEADLINES: bool = True

    ODL_NETCONF_MDSAL_PORT: int = 2830
    ODL_NETCONF_PASSWORD: str = "admin"
    ODL_NETCONF_PROMPT: str = "]]>]]>"
    ODL_NETCONF_USER: str = "admin"
    ODL_NETCONF_NAMESPACE: str = "urn:ietf:params:xml:ns:netconf:base:1.0"


variables = LazyVariables(NetconfVariables)
