#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#
# Based on the original Robot Framework integration test:
# https://github.com/opendaylight/integration-test/blob/901c7e139945b436d95a44b3b592904c3d7a4f9f/csit/suites/netconf/notifications/notifications_basic.robot
#

import logging
import textwrap
import xml.etree.ElementTree as ET

import allure
import pytest

from libraries import infra
from libraries import restconf
from libraries import templated_requests
from libraries import utils
from libraries.variables import variables
from suites.suite_order import SuiteOrder


RESTCONF_ROOT = variables.RESTCONF_ROOT
XML_MESSAGE_HEADERS = variables.XML_MESSAGE_HEADERS
TEMPLATE_FOLDER = "suites/notifications/templates"
RFC8040_STREAMS_URI = (
    f"{RESTCONF_ROOT}/data/ietf-restconf-monitoring:restconf-state/streams"
)
RESTCONF_SUBSCRIBE_DATA = "subscribe.xml"
RESTCONF_CONFIG_DATA = "config_data.xml"
RECEIVER_LOG_FILE = "tmp/receiver.log"
# Logged by tools/wstools/ssereceiver.py once its subscription is established.
RECEIVER_SUBSCRIBED_MESSAGE = "Subscribed to the event stream"
# How long the receiver log is polled, both for the subscription and for the
# notifications (retry count * interval seconds). Each normally shows up in
# about a second; the budget is only there so a loaded machine does not fail.
RECEIVER_RETRY_COUNT = 30
RECEIVER_RETRY_INTERVAL = 1
CONTROLLER_LOG_LEVEL = "INFO"


log = logging.getLogger(__name__)


@pytest.mark.notifications
@pytest.mark.functional
@pytest.mark.smoke
@pytest.mark.single_device
@pytest.mark.standalone
@pytest.mark.usefixtures("odl_standalone")
@pytest.mark.usefixtures("teardown_kill_all_running_ssereceiver_processes")
@pytest.mark.run(order=SuiteOrder.NOTIFICATIONS)
class TestNotifications:

    def log_response(self, resp):
        """Log response.

        Args:
            resp (requests.Response): The HTTP response object returned
                by the requests library.
        Returns:
            None
        """
        log.info(f"{resp=}")
        log.info(f"{resp.headers=}")
        log.info(f"{resp.text=}")

    def wait_for_receiver_log(
        self, marker: str, description: str, count: int = 1
    ) -> str:
        """Polls the receiver log until it holds marker, or the receiver dies.

        Args:
            marker (str): Text the receiver writes to its log once the thing
                being waited for has happened.
            description (str): What is being waited for, named in the failure
                messages.
            count (int): How many occurrences of marker to wait for.

        Returns:
            str: The whole receiver log, once it holds marker count times.
        """

        def receiver_log_holds_marker() -> str:
            """Return the receiver log once it holds marker count times."""
            if self.ssreceiver_process.poll() is not None:
                output, _ = self.ssreceiver_process.communicate()
                # pytest.fail raises outside the Exception hierarchy, so the
                # retry loop does not swallow it. A receiver that has exited
                # will never write the marker, and its traceback would
                # otherwise sit unread in the pipe while the poll runs out.
                pytest.fail(
                    f"The SSE receiver exited with code "
                    f"{self.ssreceiver_process.returncode} while waiting for "
                    f"{description}. Its output was:\n{output}"
                )
            _, content = infra.shell(f"cat {RECEIVER_LOG_FILE}")
            # Raised rather than asserted: pytest rewrites an assert even when
            # it carries a message, appending the whole receiver log to every
            # attempt's retry message.
            if content.count(marker) < count:
                raise AssertionError(f"receiver log does not hold {description} yet")
            return content

        return utils.wait_until_function_pass(
            RECEIVER_RETRY_COUNT,
            RECEIVER_RETRY_INTERVAL,
            receiver_log_holds_marker,
        )

    @allure.description(
        textwrap.dedent(
            """
            **Basic tests for RESTCONF Data Change Notifications (DCN).**

            Test suite performs basic subscription case for data store notifications. \
            For procedure description see the \
            https://docs.opendaylight.org/projects/netconf/en/latest/user-guide.html\
            #change-event-notification-subscription-tutorial

            This suite uses inventory (config part) as an area to make dummy writes \
            into, just to trigger data change listener to produce a notification. \
            Openflowplugin may have some data there, and before Boron, \
            netconf-connector was also exposing some data in inventory.

            To avoid unexpected responses, this suite deletes all data from config \
            inventory, so this suite should not be followed by any suite expecting \
            default data there.

            Covered bugs:
            *Bug 3934* - Websockets: Scope ONE doesn't work correctly

            *TODO*: Use cars/people model for data
            """
        )
    )
    def test_data_change_notification(
        self,
        allure_step_with_separate_logging,
    ):
        with allure_step_with_separate_logging("step_set_controller_log_level"):
            # Set controller log level.
            infra.execute_karaf_command(f"log:set {CONTROLLER_LOG_LEVEL}")

        with allure_step_with_separate_logging("step_create_dcn_stream"):
            # Create DCN subscription.
            body = infra.get_file_content(
                f"{TEMPLATE_FOLDER}/{RESTCONF_SUBSCRIBE_DATA}"
            )
            uri = restconf.generate_uri(
                "sal-remote:create-data-change-event-subscription", "rpc"
            )
            resp = templated_requests.post_to_uri(
                uri=uri, headers=XML_MESSAGE_HEADERS, data=body
            )
            self.log_response(resp)
            assert resp.status_code in templated_requests.ALLOWED_STATUS_CODES
            root = ET.fromstring(resp.content)
            ns = {
                "remote": "urn:opendaylight:params:xml:ns:yang:controller:md:sal:remote"
            }
            stream_name = root.find(".//remote:stream-name", namespaces=ns).text
            RFC8040_DCN_STREAM_URI = f"{RFC8040_STREAMS_URI}/stream={stream_name}"
            log.info(f"{RFC8040_DCN_STREAM_URI=}")
            self.RFC8040_DCN_STREAM_URI = RFC8040_DCN_STREAM_URI

        with allure_step_with_separate_logging("step_subscribe_to_dcn_stream"):
            # Subscribe to DCN streams.
            resp = templated_requests.get_from_uri(
                self.RFC8040_DCN_STREAM_URI, headers=XML_MESSAGE_HEADERS
            )
            self.log_response(resp)
            assert resp.status_code in templated_requests.ALLOWED_STATUS_CODES
            new_root = ET.fromstring(resp.content)
            ns = {"monitoring": "urn:ietf:params:xml:ns:yang:ietf-restconf-monitoring"}
            STREAM_LOCATION = (
                new_root.findall(".//monitoring:access", namespaces=ns)[1]
                .find("monitoring:location", namespaces=ns)
                .text
            )
            log.info(f"{STREAM_LOCATION=}")
            self.STREAM_LOCATION = STREAM_LOCATION

        with allure_step_with_separate_logging("step_list_dcn_streams"):
            # List DCN streams.
            resp = templated_requests.get_from_uri(
                self.RFC8040_DCN_STREAM_URI, headers=XML_MESSAGE_HEADERS
            )
            self.log_response(resp)
            assert resp.status_code in templated_requests.ALLOWED_STATUS_CODES
            # Stream only shows in RFC URL.
            assert self.STREAM_LOCATION in resp.text

        with allure_step_with_separate_logging("step_clear_config_topology"):
            # Remove the config container before subscribing, so the PUT below
            # is a create and the operation it reports is not decided by what
            # an earlier suite left behind. ALLOWED_DELETE_STATUS_CODES covers
            # the already absent case, which is the state this wants. The PUT
            # replaces the whole container in any case, so nothing is lost
            # that it would not have overwritten.
            uri = f"{RESTCONF_ROOT}/data/network-topology:network-topology"
            resp = templated_requests.delete_from_uri_request(
                uri=uri, expected_code=templated_requests.ALLOWED_DELETE_STATUS_CODES
            )
            self.log_response(resp)

        with allure_step_with_separate_logging("step_start_receiver"):
            # Start the WSS/SSE listener.
            self.ssreceiver_process = infra.shell(
                f"python3 tools/wstools/ssereceiver.py --uri {self.STREAM_LOCATION} "
                f"--logfile {RECEIVER_LOG_FILE}",
                run_in_background=True,
            )

            # Wait for the subscription rather than for a fixed two seconds.
            # The stream only carries what happens once the receiver is
            # subscribed, so a change made before that is never delivered and
            # no amount of waiting in the check below recovers it.
            output = self.wait_for_receiver_log(
                RECEIVER_SUBSCRIBED_MESSAGE, "the subscription"
            )
            log.info(f"{output=}")

        with allure_step_with_separate_logging("step_change_ds_config"):
            # Make a change in DS configuration.
            body = infra.get_file_content(f"{TEMPLATE_FOLDER}/{RESTCONF_CONFIG_DATA}")
            uri = f"{RESTCONF_ROOT}/data/network-topology:network-topology"
            resp = templated_requests.put_to_uri_request(
                uri=uri, headers=XML_MESSAGE_HEADERS, data=body
            )
            self.log_response(resp)
            assert resp.status_code in templated_requests.ALLOWED_STATUS_CODES

            uri = (
                f"{RESTCONF_ROOT}/data/network-topology:network-topology"
                "/topology=netconf-notif"
            )
            resp = templated_requests.delete_from_uri_request(uri=uri)
            self.log_response(resp)
            assert resp.status_code in templated_requests.ALLOWED_STATUS_CODES

        with allure_step_with_separate_logging("step_check_notification"):
            # Check the WSS/SSE listener log for a change notification. The
            # receiver writes what it receives asynchronously, so the log is
            # polled rather than read once in the same fraction of a second as
            # the change above. Both notifications are counted rather than
            # waited for by operation name, so the wait is pinned to the
            # delete instead of returning on the PUT's notification alone.
            self.notification = self.wait_for_receiver_log(
                "<data-changed-notification xmlns=", "both notifications", count=2
            )
            log.info(f"Notification: {self.notification}")
            assert "<notification xmlns=" in self.notification
            assert "<eventTime>" in self.notification
            assert "<data-changed-notification xmlns=" in self.notification
            assert "<operation>created</operation>" in self.notification
            assert "</data-change-event>" in self.notification
            assert "</data-changed-notification>" in self.notification
            assert "</notification>" in self.notification

        with allure_step_with_separate_logging("step_check_delete_notification"):
            # Check the WSS/SSE listener log for a delete notification.
            assert "<operation>deleted</operation>" in self.notification

        with allure_step_with_separate_logging("step_check_bug_3934"):
            # Check the WSS/SSE listener log for the bug correction.
            with utils.report_known_bug_on_failure("3934"):
                data = infra.get_file_content(
                    f"{TEMPLATE_FOLDER}/{RESTCONF_CONFIG_DATA}"
                )
                log.debug(f"Config data loaded from template: {data}")
                log.info(f"Received notification payload: {self.notification}")
                packed_data = data.replace("\n", "")
                packed_data = packed_data.replace(" ", "")
                packed_notification = self.notification.replace("\n", "")
                packed_notification = packed_notification.replace("\\n", "")
                packed_notification = packed_notification.replace(" ", "")
                assert packed_data in packed_notification

        with allure_step_with_separate_logging("step_stop_receiver"):
            # Stop the background WSS/SSE listener process.
            infra.stop_process_by_pid(self.ssreceiver_process.pid)
