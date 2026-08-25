#
# Copyright (c) 2025 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

from contextlib import contextmanager
from collections.abc import Callable
import logging
import os
import re
import time
from typing import Any, Generator, List, Tuple

import allure
import difflib
import xml.dom.minidom

from libraries import norm_json
from libraries.variables import variables

MAX_VISUAL_DIFF_LOG_SIZE = variables.MAX_VISUAL_DIFF_LOG_SIZE

log = logging.getLogger(__name__)


class DeferredLogHandler(logging.Handler):
    """Stores log records in memory instead of writing them immediately."""

    def __init__(self):
        """Initialize the deferred handler with an empty record list."""
        super().__init__()
        self.records = []

    def emit(self, record: logging.LogRecord):
        """Store an emitted log record in local buffer.

        Args:
            record (logging.LogRecord): Log record to be stored.

        Returns:
            None
        """
        self.records.append(record)

    def flush_to_target(self, target_logger: logging.Logger):
        """Replay buffered log records to the target logger.

        Args:
            target_logger (logging.Logger): Logger to which the buffered records
                should be sent.

        Returns:
            None
        """
        for record in self.records:
            target_logger.handle(record)


@contextmanager
def deferred_logging() -> Generator["DeferredLogHandler", None, None]:
    """Context manager for temporary log buffering.

    This replaces the root logger's handlers with a temporary buffer. Logs
    generated within this context are stored in memory and can be either flushed
    to the original handlers or discarded. Usefull for functions which produces
    a lot of log records and it is not known in advanced if those log
    entries will be kept or discarded (e.g. wait until functions).

    Args:
        None

    Yields:
        DeferredLogHandler: Temporary handler for storing buffered logs.
    """
    root_logger = logging.getLogger()
    original_handlers = root_logger.handlers[:]
    buffer_handler = DeferredLogHandler()
    root_logger.handlers = [buffer_handler]
    try:
        yield buffer_handler
    finally:
        root_logger.handlers = original_handlers


def truncate_long_text(text: str, max_size: int) -> str:
    """Truncates long text if it exceeds the maximum size.

    Args:
        text (str): Text to be truncate.
        max_size (int): Maximum allowed length. If -1, text is not truncated.

    Returns:
        str: Final truncated text.
    """
    if max_size == -1:
        return text

    if len(text) > max_size:
        text = text[:max_size] + " ... (truncated long output)"

    return text


def known_bug_url(bug_id: str) -> str:
    """Builds the URL of a known bug, from a Jira key or a Bugzilla id.

    The suites carry both kinds of identifier: bare numbers inherited from the
    Robot suites, which Jira holds only as an "External issue ID" and so can
    be reached just by a search, and Jira keys, which have a page of their own.

    Args:
        bug_id (str): Jira key such as "NETCONF-1665", or a Bugzilla id such
            as "5762".

    Returns:
        str: URL of the bug itself, or of the search that finds it.
    """
    if re.fullmatch(r"[A-Z]+-\d+", bug_id):
        return f"https://lf-opendaylight.atlassian.net/browse/{bug_id}"
    return (
        "https://lf-opendaylight.atlassian.net/issues/"
        f"?jql=%22External%20issue%20ID%22~%22{bug_id}%22"
    )


def report_masked_failure(bug_id: str, detail: str):
    """Records that a known bug happened but was worked around, not hit.

    A step that retries its way around a known bug stays green, so nothing in
    the report says the bug occurred at all. This attaches the bug to the test
    the way report_known_bug_on_failure does on a failure, so a passing run
    still shows which bug it had to work around and how often.

    Args:
        bug_id (str): Known bug identifier, as for report_known_bug_on_failure.
        detail (str): What was observed, and what the workaround did about it.

    Returns:
        None
    """
    url = known_bug_url(bug_id)
    log.warning(f"Worked around a known bug: {bug_id} ({url})\n{detail}")
    allure.dynamic.issue(url, name=f"This test worked around {bug_id}")


@contextmanager
def report_known_bug_on_failure(bug_id: str | None):
    """If the wrapped code fails, it enriches the failure report with the bug URL
    and fails the test normally. If it passes, it does nothing.

    Args:
        bug_id (str | None): Known bug identifier from opendaylight jira or
            bugzilla, or None when the step has no bug to attribute a failure
            to, in which case the failure is reported as-is.

    Yields:
        None
    """
    try:
        yield
    except AssertionError as e:
        if bug_id is None:
            raise
        url = known_bug_url(bug_id)
        allure.dynamic.issue(url, name=f"This test fails due to {bug_id}")
        error_msg = (
            f"\nThis test failed due to a previously reported bug: {url}\n"
            f"Original error: {str(e)}"
        )

        raise AssertionError(error_msg) from e


def verify_jsons_match(
    json1: str,
    json2: str,
    json1_data_label: str = "json1",
    json2_data_label: str = "json2",
    volatiles_list: List[str] | Tuple[str] = (),
    jmes_path: str | None = None,
):
    """Verify if provided jsons are the same after normalization.

    Args:
        json1 (str): First json value.
        json2 (str): Second json value.
        json1_data_label (str): Descrption of the first json value used as
            label.
        json2_data_label (str): Descrption of the second json value used as
            label.
        volatiles_list (List[str] | Tuple[str]): List of volatiles values,
            which should be ingored in comparison.
        jmes_path (str | None): Optional JMESPath expression used to query, filter,
            or extract a specific subset of the JSON data prior to comparison.

    Returns:
        None
    """
    normalized_json1 = norm_json.normalize_json_text(
        json1, keys_with_volatiles=volatiles_list, jmes_path=jmes_path
    )
    normalized_json2 = norm_json.normalize_json_text(
        json2, keys_with_volatiles=volatiles_list, jmes_path=jmes_path
    )
    log.debug(f"{normalized_json1=}")
    log.debug(f"{normalized_json2=}")

    if normalized_json1 != normalized_json2:
        visual_diff = "\n".join(
            difflib.unified_diff(
                normalized_json1.splitlines(),
                normalized_json2.splitlines(),
                fromfile=json1_data_label,
                tofile=json2_data_label,
                lineterm="",
                n=2000,
            )
        )
        # TODO: show in the output part which is different
        visual_diff = truncate_long_text(visual_diff, MAX_VISUAL_DIFF_LOG_SIZE)
        raise AssertionError(f": \n{visual_diff}")


def normalize_xml_lines(xml_input):
    """Parses, cleans, and standardizes XML formatting into a list of lines.

    Args:
        xml_input (str | bytes): The raw XML content to be normalized.

    Returns:
        List[str]: A list of cleanly formatted and indented XML lines.
    """
    if isinstance(xml_input, bytes):
        xml_input = xml_input.decode("utf-8")

    dom = xml.dom.minidom.parseString(xml_input)

    # Strip out existing purely whitespace text nodes.
    # This stops minidom from double-spacing or preserving weird indents.
    for node in dom.getElementsByTagName("*"):
        for child in list(node.childNodes):
            if child.nodeType == xml.dom.Node.TEXT_NODE and not child.nodeValue.strip():
                node.removeChild(child)

    pretty_xml = dom.toprettyxml(indent=" " * 4)

    return [line.rstrip() for line in pretty_xml.splitlines() if line.strip()]


def verify_xmls_match(xml1, xml2, xml1_data_label1, xml2_data_label):
    """Verify if provided xmls are the same after normalization.

    Args:
        xml1 (str): First xml value.
        xml2 (str): Second xml value.
        xml1_data_label (str): Descrption of the first xml value used as label.
        xml2_data_label (str): Descrption of the second xml value used as label.

    Returns:
        None
    """
    normalized_xml_lines1 = normalize_xml_lines(xml1)
    normalized_xml_lines2 = normalize_xml_lines(xml2)

    log.debug(f"{normalized_xml_lines1=}")
    log.debug(f"{normalized_xml_lines2=}")

    diff = list(
        difflib.unified_diff(
            normalized_xml_lines1,
            normalized_xml_lines2,
            fromfile=xml1_data_label1,
            tofile=xml2_data_label,
            lineterm="",
        )
    )

    if diff:
        diff_message = "\n".join(diff)
        raise AssertionError(f"XMLs do not match! Differences found:\n{diff_message}")


def run_function_and_expect_error(function: Callable, *args, **kwargs):
    """Run function and expect an exception to be raised

    Args:
        function (Callable): Function to be called.
        *args: Function positional arguments.
        **kwargs: Function keyword arguments.

    Returns:
        None
    """
    try:
        function(*args, **kwargs)
    except Exception as e:
        log.info(
            f"Function {function.__name__}({args} {kwargs or ''}) failed as expected with: {e}"
        )
        return
    else:
        raise AssertionError(
            f"Expected function {function.__name__}({args} {kwargs or ''}) to fail, but passed."
        )


def get_current_suite_name():
    """Retrieves the name of the currently executing pytest test suite.

    Returns:
        str: The extracted name of the current test suite.
    """
    current_test = os.environ.get("PYTEST_CURRENT_TEST")
    test_info = current_test.split(" ")[0]
    test_suite_name = test_info.split("::")[1]

    return test_suite_name


def get_log_file_name(testtool: str, testcase: str | None = None):
    """Generates a unique, sanitized log file name for a testing tool.

    Get the name of the suite sanitized to be usable as a part of filename.
    These names are used to constructs names of the log files produced
    by the testing tools so two suites using a tool won't overwrite the
    log files if they happen to run in one job.

    Args:
        testtool (str): The name of the test tool producing the log.
        testcase (str | None): The name of the specific test case.

    Returns:
        str: The uniquely constructed and sanitized log file name.
    """
    current_suite_name = get_current_suite_name()
    name = current_suite_name.replace(" ", "-").replace("/", "-").replace(".", "-")
    suffix = f"--{testcase}" if testcase else ""
    timestamp = str(int(time.time()))

    return f"{testtool}--{name}{suffix}.{timestamp}.log"


def wait_until_function_pass(
    retry_count: int, interval: int, function: Callable, *args, **kwargs
) -> Any:
    """Retry provided function with its arguments repeatedly until it passes.

    In order to pass provided function should not raise any exception.

    Args:
        retry_count (int): Maximum number of function calls retries.
        interval (int): Number of seconds to wait until next try.
        function (Callable): Function to be called, until it does not raise
            exception.
        *args: Function positional arguments.
        **kwargs: Function keyword arguments.

    Returns:
        Any: Return value returned by last successful function call.
    """
    validator = lambda value: True
    return wait_until_function_returns_value_with_custom_value_validator(
        retry_count, interval, validator, function, *args, **kwargs
    )


def wait_until_function_returns_value(
    retry_count: int,
    interval: int,
    expected_value: Any,
    function: Callable,
    *args,
    **kwargs,
) -> Any:
    """Retry provided function repeatedly until it returns concrete value.

    In order to pass provided function should not raise any exception.

    Args:
        retry_count (int): Maximum number of function calls retries.
        interval (int): Number of seconds to wait until next try.
        expected_value (Any): Value which is expected to be returned
            by the function call.
        function (Callable): Function to be called, until it does not raise
            exception and returns expected value.
        *args: Function positional arguments.
        **kwargs: Function keyword arguments.

    Returns:
        Any: Return value returned by last successful function call.
    """
    validator = lambda value: value == expected_value
    return wait_until_function_returns_value_with_custom_value_validator(
        retry_count, interval, validator, function, *args, **kwargs
    )


def wait_until_function_returns_value_with_custom_value_validator(
    retry_count: int,
    interval: int,
    return_value_validator: Callable,
    function: Callable,
    *args,
    **kwargs,
) -> Any:
    """Retry provided function repeatedly until returns value passing validator.

    In order to pass provided function should not raise any exception.

    Args:
        retry_count (int): Maximum number of function calls retries.
        interval (int): Number of seconds to wait until next try.
        return_value_validator (Callable): Validator for evaluating
            returned value, if it is expected or not.
        function (Callable): Function to be called, until it does not raise
            exception and returns value passing validator call.
        *args: Function positional arguments.
        **kwargs: Function keyword arguments.

    Returns:
        Any: Return value returned by last successful function call.
    """
    last_exception = None
    logger_buffer = None

    for retry_num in range(1, retry_count + 1):
        try:
            with deferred_logging() as logger_buffer:
                result = function(*args, **kwargs)
            if return_value_validator(result):
                logger_buffer.flush_to_target(log)
                return result
            else:
                raise AssertionError(
                    f"{function.__name__}({args} {kwargs or ''}) did not return "
                    f"expected value, but: {result}"
                )
        except Exception as e:
            last_exception = e
            log.info(
                f"{function.__name__}({args} {kwargs or ''}) failed with: {e} "
                f"({retry_num}/{retry_count})"
            )
            log.debug(f"failed with: {e}")
        time.sleep(interval)
    else:
        if logger_buffer:
            logger_buffer.flush_to_target(log)
        raise AssertionError(
            f"Failed to execute "
            f"{function.__name__}({','.join([str(arg) for arg in args])} "
            f"{kwargs or ''}) after {retry_count} attempts.\n"
            f"Last encountered error: {str(last_exception)}"
        ) from last_exception
