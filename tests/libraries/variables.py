#
# Copyright (c) 2025 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#
# These variables are considered global and immutable, so their names are in ALL_CAPS.
#

from typing import ClassVar

from netconf_testlib.variables import NetconfVariables


class Variables(NetconfVariables):
    """
    Defines all global test settings, which can be overridden by environment
    variables.
    """

    TESTTOOL_MAX_HEAP: str = "4G"
    CONTROLLER_MAX_MEM: str = "12G"

    CALLHOME_WHITELIST: str = (
        "restconf/data/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices"
    )
    NETCONF_KEYSTORE_DATA_URL: str = "restconf/data/netconf-keystore:keystore"

    MODULES_API: str = (
        "/restconf/data/ietf-yang-library:modules-state?content=nonconfig"
    )

    USE_NETCONF_CONNECTOR: bool = False

    XML_MESSAGE_HEADERS: ClassVar[dict] = {
        "Content-Type": "application/xml",
        "Accept": "application/xml",
    }


variables = Variables()
