#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

import pytest
import requests

from netconf_testlib import templated_requests
from netconf_testlib import utils
from netconf_testlib.variables import NetconfVariables


class FakeResponse:
    status_code = 200
    text = "{}"
    headers = {}

    def raise_for_status(self):
        pass


def test_downstream_project_can_override_restconf_root():
    class ProjectVariables(NetconfVariables):
        RESTCONF_ROOT: str = "rests"

    assert NetconfVariables().REST_API == "restconf/data"
    assert ProjectVariables().REST_API == "rests/data"


def test_restconf_base_url_uses_default_port():
    assert templated_requests.restconf_base_url("10.0.0.1") == "http://10.0.0.1:8182"


@pytest.mark.parametrize(
    "json, accept, expected_headers",
    [
        (True, None, {"Content-Type": "application/yang-data+json"}),
        (
            False,
            None,
            {"Content-Type": "application/xml", "Accept": "application/xml"},
        ),
        (
            True,
            "application/json",
            {
                "Content-Type": "application/yang-data+json",
                "Accept": "application/json",
            },
        ),
    ],
)
def test_post_templated_request_headers(
    monkeypatch, tmp_path, json, accept, expected_headers
):
    (tmp_path / "location.uri").write_text("rests/data/$node")
    (tmp_path / "post_data.json").write_text('{"name": "$node"}')
    (tmp_path / "post_data.xml").write_text("<name>$node</name>")
    sent = {}

    def record_post(url, headers=None, data=None, auth=None, timeout=None):
        sent.update(url=url, headers=headers, data=data, auth=auth)
        return FakeResponse()

    monkeypatch.setattr(requests, "post", record_post)
    templated_requests.post_templated_request(
        str(tmp_path), {"node": "n1"}, json=json, accept=accept, host="10.0.0.1"
    )
    assert sent["url"] == "http://10.0.0.1:8182/rests/data/n1"
    assert sent["headers"] == expected_headers
    assert sent["auth"] == requests.auth.HTTPBasicAuth("admin", "admin")


def test_verify_xmls_match_ignores_formatting():
    utils.verify_xmls_match(
        "<a><b>1</b></a>", "<a>\n  <b>1</b>\n</a>", "first", "second"
    )


def test_verify_xmls_match_reports_difference():
    with pytest.raises(AssertionError, match="XMLs do not match"):
        utils.verify_xmls_match("<a>1</a>", "<a>2</a>", "first", "second")


def test_get_templated_request_verifies_response(monkeypatch, tmp_path):
    (tmp_path / "location.uri").write_text("rests/data/$node")
    (tmp_path / "data.json").write_text('{"name": "$node"}')

    class MatchingResponse(FakeResponse):
        text = '{"name": "n1"}'

    monkeypatch.setattr(requests, "get", lambda *args, **kwargs: MatchingResponse())
    templated_requests.get_templated_request(str(tmp_path), {"node": "n1"}, verify=True)

    class DifferentResponse(FakeResponse):
        text = '{"name": "n2"}'

    monkeypatch.setattr(requests, "get", lambda *args, **kwargs: DifferentResponse())
    with pytest.raises(AssertionError):
        templated_requests.get_templated_request(
            str(tmp_path), {"node": "n1"}, verify=True
        )
