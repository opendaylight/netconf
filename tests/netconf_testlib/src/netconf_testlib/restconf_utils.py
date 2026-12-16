#
# Copyright (c) 2025 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

import json
import logging
from typing import List

from netconf_testlib import templated_requests
from netconf_testlib.variables import variables

ODL_IP = variables.ODL_IP

log = logging.getLogger(__name__)


def check_for_elements_at_uri(
    uri: str,
    elements: List[str],
    pretty_print_json: bool = False,
    host: str = ODL_IP,
):
    """
    A GET is made at the supplied ${uri} and every item in the list of ${elements}
    is verified to exist in the response

    Args:
        uri (str): Uri location.
        elements (List[str]): List of elements which are expected to be present
            in response.
        pretty_print_json (bool): Log received message in pretty format.
        host (str): Node to send the request to. Defaults to ODL_IP (node 1 /
            the only node); pass another address (e.g. from
            variables.CLUSTER_MEMBER_IPS) to target a different cluster member.

    Returns:
        None
    """
    resp = templated_requests.get_from_uri(uri=uri, expected_code=None, host=host)
    if pretty_print_json:
        log.info(json.dumps(resp.json()))
    else:
        log.info(resp.text)
    assert resp.status_code == 200
    for i in elements:
        assert (
            i in resp.text
        ), f"Expected element: {i} was not found in the response: {resp.text}"


def no_content_from_uri(uri, headers=None, host: str = ODL_IP):
    """Invoke a requests.get and return on error 404 (No content) or will fail and log
    the content. Invokes a requests.get for ${uri} using headers from ${headers}.

    Note: Both 404 and 409 are accepted because the expected HTTP status code
    depends on the 'data-missing-is-404' RESTCONF northbound configuration flag.
    By default (false), ODL returns 409 Conflict for missing data. If the flag
    is set to true, it returns 404 Not Found.

    Args:
        uri (str): Uri location.
        headers (dict): HTTP headers to use for the GET request.
        host (str): Node to send the request to. Defaults to ODL_IP (node 1 /
            the only node); pass another address (e.g. from
            variables.CLUSTER_MEMBER_IPS) to target a different cluster member.

    Returns:
        None
    """
    templated_requests.get_from_uri(
        uri=uri, headers=headers, expected_code=(404, 409), host=host
    )
