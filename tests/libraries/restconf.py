#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

import logging

from libraries.variables import variables

log = logging.getLogger(__name__)

RESTCONF_ROOT = variables.RESTCONF_ROOT
USE_NETCONF_CONNECTOR = variables.USE_NETCONF_CONNECTOR

# Path under which the legacy netconf connector exposes the same topology
# data. Appended only when USE_NETCONF_CONNECTOR is set, which is how the
# topology was reached before odl-netconf-topology provided it directly.
NETCONF_CONNECTOR_SUFFIX = (
    "/node/controller-config/yang-ext:mount/config:modules/module"
    "/sal-restconf-service:json-restconf-service-impl/json-restconf-service-impl"
)


def netconf_topology_uri(pretty_print: bool = False) -> str:
    """Builds the URI of the netconf topology.

    Lives here rather than in the ready suite because infra.wait_for_odl_ready
    asks for the same resource to decide that ODL is up, and the two must not
    drift apart -- in particular over the USE_NETCONF_CONNECTOR branch.

    Args:
        pretty_print (bool): If True, asks ODL to format the response.

    Returns:
        str: RESTCONF URI of the netconf topology.
    """
    uri = (
        f"{RESTCONF_ROOT}/data/network-topology:network-topology"
        f"/topology=topology-netconf"
    )
    if USE_NETCONF_CONNECTOR:
        uri += NETCONF_CONNECTOR_SUFFIX
    if pretty_print:
        uri += "?odl-pretty-print=true"
    return uri


def generate_uri(identifier, datastore_flag: str = "config", *node_value_list):
    """Returns the proper URI to use.

    Variable input error checking is done to ensure the ${datastore_flag} variable
    is config, operational or rpc. @{node_value_list} is expected to be in
    the format of node=value. RFC8040 can use that as is with '=' delimiter

    Args:
        identifier (str): The base YANG module/node identifier.
        datastore_flag (str): The target datastore or operation type.
            Expected values are "config", "operational", or "rpc".
        node_value_list (list | tuple): A sequence of path segments, typically in the
            format 'node=value', to append to the identifier.

    Returns:
        str: The fully constructed RESTCONF URI.
    """
    uri = generate_rfc8040_uri(identifier, datastore_flag, *node_value_list)

    return uri


def generate_rfc8040_uri(identifier, datastore_flag: str = "config", *node_value_list):
    """Generates an RFC 8040 compliant RESTCONF URI.

    Constructs a URI path and query parameters according to RFC 8040 specifications,
    mapping 'config' to '?content=config', 'operational' to '?content=nonconfig',
    and resolving RPCs to the '/operations/' endpoint.

    Args:
        identifier (str): The base YANG module/node identifier.
        datastore_flag (str): The target datastore or operation type.
            Expected values are "config", "operational", or "rpc".
        node_value_list (list | tuple): A sequence of path segments, typically in the
            format 'node=value', to append to the identifier.

    Returns:
        str: The fully constructed RFC 8040 compliant RESTCONF URI.
    """
    node_value_path = ""
    for nv in node_value_list:
        node_value_path += f"/{nv}"
    if datastore_flag == "config":
        uri = f"{RESTCONF_ROOT}/data/{identifier}{node_value_path}?content=config"
    elif datastore_flag == "operational":
        uri = f"{RESTCONF_ROOT}/data/{identifier}{node_value_path}?content=nonconfig"
    else:
        uri = f"{RESTCONF_ROOT}/operations/{identifier}"

    return uri
