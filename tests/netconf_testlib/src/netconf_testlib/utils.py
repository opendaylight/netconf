#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#
"""NETCONF specific helpers; the domain-neutral ones are in controller_testlib."""

import difflib
import logging
import xml.dom.minidom

log = logging.getLogger(__name__)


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
