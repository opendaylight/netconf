/*
 * Copyright (c) 2025 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.it.subscription;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.opendaylight.netconf.common.mdsal.DOMNotificationEvent;
import org.opendaylight.restconf.api.MediaTypes;
import org.opendaylight.yang.gen.v1.http.netconfcentral.org.ns.toaster.rev091120.ToasterOutOfBread;
import org.opendaylight.yang.gen.v1.http.netconfcentral.org.ns.toaster.rev091120.ToasterRestocked;
import org.opendaylight.yang.gen.v1.test.notification.rev250303.ExampleNotification;
import org.opendaylight.yang.gen.v1.test.notification.rev250303.example.notification.Entry;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier.NodeIdentifier;
import org.opendaylight.yangtools.yang.data.api.schema.ContainerNode;
import org.opendaylight.yangtools.yang.data.spi.node.ImmutableNodes;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;

class FilteringSubscriptionTest extends AbstractNotificationSubscriptionTest {
    private static final NodeIdentifier BREAD_NODEID =
        NodeIdentifier.create(QName.create(ToasterRestocked.QNAME, "amountOfBread").intern());
    private static final QName QNAME_PROPERTY_ID = QName.create(Entry.QNAME, "id");
    private static final QName QNAME_PROPERTY_NAME = QName.create(Entry.QNAME, "name");
    private static final Instant EVENT_TIME =
        OffsetDateTime.of(LocalDateTime.of(2024, Month.OCTOBER, 30, 12, 34, 56), ZoneOffset.UTC).toInstant();
    private static final String FORMATTED_EVENT_TIME = EVENT_TIME.atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    private static final ContainerNode TOASTER_RESTOCKED_NOTIFICATION = ImmutableNodes.newContainerBuilder()
        .withNodeIdentifier(NodeIdentifier.create(ToasterRestocked.QNAME))
        .withChild(ImmutableNodes.leafNode(BREAD_NODEID, 1))
        .build();

    @Test
    void filterNotificationReceivedTest() throws Exception {
        final var response = establishFilteredSubscription("""
            <toasterRestocked xmlns="http://netconfcentral.org/ns/toaster">
              <amountOfBread/>
            </toasterRestocked>
            """);

        assertEquals(HttpResponseStatus.OK, response.status());
        final var id = extractSubscriptionId(response);
        final var eventListener = startSubscriptionStream(String.valueOf(id));

        publishService().putNotification(new DOMNotificationEvent.Rfc6020(TOASTER_RESTOCKED_NOTIFICATION, EVENT_TIME));

        // verify ToasterRestocked notification is received
        JSONAssert.assertEquals("""
            {
              "ietf-restconf:notification": {
                "event-time": "%s",
                "toaster:toasterRestocked": {
                  "amountOfBread": 1
                }
              }
            }""".formatted(FORMATTED_EVENT_TIME), eventListener.readNext(), JSONCompareMode.LENIENT);

        final var modifyInput = """
             <input xmlns="urn:ietf:params:xml:ns:yang:ietf-subscribed-notifications">
               <id>%s</id>
               <stream-subtree-filter><toasterOutOfBread xmlns="http://netconfcentral.org/ns/toaster"/></stream-subtree-filter>
             </input>""".formatted(id);
        final var modifyResponse = invokeRequestKeepClient(HttpMethod.POST, MODIFY_SUBSCRIPTION_URI,
            MediaTypes.APPLICATION_YANG_DATA_XML, MediaTypes.APPLICATION_YANG_DATA_JSON, modifyInput);
        assertEquals(HttpResponseStatus.NO_CONTENT, modifyResponse.status());

        // verify subscription-modified notification is not filtered out
        JSONAssert.assertEquals("""
            {
                "ietf-restconf:notification": {
                    "ietf-subscribed-notifications:subscription-modified" : {
                        "stream" : "NETCONF",
                        "id" : %s,
                        "encoding" : "ietf-subscribed-notifications:encode-json"
                    }
                }
            }""".formatted(id), eventListener.readNext(), JSONCompareMode.LENIENT);
    }

    @Test
    void filterNotificationNotReceivedTest() throws Exception {
        final var response = establishFilteredSubscription(
            "<toasterOutOfBread xmlns=\"http://netconfcentral.org/ns/toaster\"/>");
        verifyToasterOutOfBreadFilter(response);
    }

    @Test
    void filteredOutNotificationTest() throws Exception {
        final var response = establishFilteredSubscription("""
            <example-notification xmlns="test:notification">
              <entry>
                <id/>
              </entry>
            </example-notification>
            """);

        assertEquals(HttpResponseStatus.OK, response.status());
        final var id = extractSubscriptionId(response);
        final var eventListener = startSubscriptionStream(String.valueOf(id));

        final var exampleNotification = ImmutableNodes.newContainerBuilder()
            .withNodeIdentifier(NodeIdentifier.create(ExampleNotification.QNAME))
            .withChild(ImmutableNodes.newSystemMapBuilder()
                .withNodeIdentifier(NodeIdentifier.create(Entry.QNAME))
                .withChild(ImmutableNodes.newMapEntryBuilder()
                    .withNodeIdentifier(YangInstanceIdentifier.NodeIdentifierWithPredicates.of(Entry.QNAME,
                        QNAME_PROPERTY_ID, "ID"))
                    .withChild(ImmutableNodes.leafNode(QNAME_PROPERTY_ID, "ID"))
                    .withChild(ImmutableNodes.leafNode(QNAME_PROPERTY_NAME, "name"))
                    .build())
                .build())
            .build();
        publishService().putNotification(new DOMNotificationEvent.Rfc6020(exampleNotification, EVENT_TIME));

        // verify name was filtered out
        assertNull(eventListener.readNext());
    }

    /**
     * Verifies that establishing a subscription with an XPath filter is rejected. We do not advertise
     * the {@code xpath} feature of {@code ietf-subscribed-notifications}, hence {@code stream-xpath-filter} is not
     * part of the schema and the request is refused as malformed.
     */
    @Test
    void xpathFilterNotSupportedTest() throws Exception {
        final var response = invokeRequestKeepClient(HttpMethod.POST, ESTABLISH_SUBSCRIPTION_URI,
            MediaTypes.APPLICATION_YANG_DATA_XML, MediaTypes.APPLICATION_YANG_DATA_JSON, """
             <establish-subscription xmlns="urn:ietf:params:xml:ns:yang:ietf-subscribed-notifications">
               <stream>NETCONF</stream>
               <encoding>encode-json</encoding>
               <stream-xpath-filter xmlns:toaster="http://netconfcentral.org/ns/toaster"
                 >/toaster:toasterOutOfBread</stream-xpath-filter>
             </establish-subscription>""");

        final var content = response.content().toString(StandardCharsets.UTF_8);
        assertEquals(HttpResponseStatus.BAD_REQUEST, response.status(), content);
        JSONAssert.assertEquals("""
            {
              "errors": {
                "error": [
                  {
                    "error-type": "protocol",
                    "error-tag": "malformed-message"
                  }
                ]
              }
            }""", content, JSONCompareMode.LENIENT);
        assertTrue(content.contains("stream-xpath-filter"), content);
    }

    @Disabled("Will be disabled until YANGTOOLS-1670 has been resolved")
    @Test
    void filterReferenceTest() throws Exception {
        // create filter
        final var postFilterResponse = invokeRequest(HttpMethod.POST,
            "/rests/data/ietf-subscribed-notifications:filters",
            MediaTypes.APPLICATION_YANG_DATA_XML, MediaTypes.APPLICATION_YANG_DATA_JSON,
            """
                <stream-filter xmlns="urn:ietf:params:xml:ns:yang:ietf-subscribed-notifications">
                 <name>foo</name>
                 <stream-subtree-filter>
                  <toasterOutOfBread xmlns="http://netconfcentral.org/ns/toaster"/>
                 </stream-subtree-filter>
                </stream-filter>""");
        assertEquals(HttpResponseStatus.CREATED, postFilterResponse.status());

        // Establish subscription with filter reference
        final var establishResponse = invokeRequestKeepClient(HttpMethod.POST, ESTABLISH_SUBSCRIPTION_URI,
            MediaTypes.APPLICATION_YANG_DATA_JSON, MediaTypes.APPLICATION_YANG_DATA_JSON,
            """
                {
                  "input": {
                    "stream": "NETCONF",
                    "encoding": "encode-json",
                    "stream-filter-name" : "foo"
                  }
                }""");

        verifyToasterOutOfBreadFilter(establishResponse);
    }

    /**
     * Verifies if toasterOutOfBread filter works as expected.
     */
    private void verifyToasterOutOfBreadFilter(final FullHttpResponse establishResponse) throws Exception {
        assertEquals(HttpResponseStatus.OK, establishResponse.status());
        final var id = extractSubscriptionId(establishResponse);
        final var eventListener = startSubscriptionStream(String.valueOf(id));
        publishService().putNotification(new DOMNotificationEvent.Rfc6020(TOASTER_RESTOCKED_NOTIFICATION, EVENT_TIME));

        // verify toasterRestocked notification is filtered out
        assertNull(eventListener.readNext());

        final var toasterOutOfBreadNotification = ImmutableNodes.newContainerBuilder()
            .withNodeIdentifier(NodeIdentifier.create(ToasterOutOfBread.QNAME))
            .build();
        publishService().putNotification(new DOMNotificationEvent.Rfc6020(toasterOutOfBreadNotification, EVENT_TIME));

        // verify notification toasterOutOfBread is not filtered out
        JSONAssert.assertEquals("""
            {
              "ietf-restconf:notification": {
                "event-time": "%s",
                "toaster:toasterOutOfBread": {}
              }
            }""".formatted(FORMATTED_EVENT_TIME), eventListener.readNext(), JSONCompareMode.LENIENT);
    }
}
