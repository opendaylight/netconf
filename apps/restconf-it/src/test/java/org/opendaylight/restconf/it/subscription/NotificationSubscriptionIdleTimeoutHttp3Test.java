/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.it.subscription;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.opendaylight.netconf.common.mdsal.DOMNotificationEvent;
import org.opendaylight.restconf.api.MediaTypes;
import org.opendaylight.restconf.it.ProtocolVersion;
import org.opendaylight.yang.gen.v1.http.netconfcentral.org.ns.toaster.rev091120.ToasterRestocked;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.http.server.rev261103.http3.server.grouping.quic.under.http.QuicServerParameters;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.http.server.rev261103.http3.server.grouping.quic.under.http.QuicServerParametersBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.quic.common.rev260901.Varint;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.common.Uint64;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier.NodeIdentifier;
import org.opendaylight.yangtools.yang.data.spi.node.ImmutableNodes;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;

/**
 * Verifies that the SSE heartbeat keeps a subscription without notifications open past the QUIC max idle timeout.
 * The idle timeout counts time without any traffic, and every heartbeat resets it, so the connection is closed only
 * when nothing at all is sent for longer than the timeout.
 */
class NotificationSubscriptionIdleTimeoutHttp3Test extends AbstractNotificationSubscriptionTest {
    // QUIC applies the lower of both endpoints' limits. The test client sets 30 seconds, so this server limit is the
    // effective one. It is three times the 1-second heartbeat interval.
    private static final long MAX_IDLE_TIMEOUT_MILLIS = 3000;

    @Override
    protected QuicServerParameters quicServerParameters() {
        return new QuicServerParametersBuilder(super.quicServerParameters())
            .setMaxIdleTimeout(new Varint(Uint64.valueOf(MAX_IDLE_TIMEOUT_MILLIS)))
            .build();
    }

    @Test
    void quietSubscriptionOutlivesIdleTimeout() throws Exception {
        final var response = invokeRequestKeepClient(HttpMethod.POST, ESTABLISH_SUBSCRIPTION_URI,
            MediaTypes.APPLICATION_YANG_DATA_JSON, MediaTypes.APPLICATION_YANG_DATA_JSON,
            """
                {
                  "input": {
                    "stream": "NETCONF",
                    "encoding": "encode-json"
                  }
                }""");
        assertEquals(HttpResponseStatus.OK, response.status());
        final var eventListener = startSubscriptionStream(String.valueOf(extractSubscriptionId(response)),
            ProtocolVersion.HTTP_3);

        // only the heartbeat is sent for well over the idle timeout
        await().during(Duration.ofMillis(3 * MAX_IDLE_TIMEOUT_MILLIS))
            .atMost(Duration.ofMillis(4 * MAX_IDLE_TIMEOUT_MILLIS))
            .until(() -> !eventListener.ended());

        // the subscription still delivers notifications, so its connection was not closed as idle
        publishService().putNotification(new DOMNotificationEvent.Rfc6020(ImmutableNodes.newContainerBuilder()
            .withNodeIdentifier(NodeIdentifier.create(ToasterRestocked.QNAME))
            .withChild(ImmutableNodes.leafNode(QName.create(ToasterRestocked.QNAME, "amountOfBread"), 10))
            .build(), Instant.now()));
        JSONAssert.assertEquals("""
            {
              "ietf-restconf:notification" : {
                "toaster:toasterRestocked" : {
                  "amountOfBread" : 10
                }
              }
            }""", eventListener.readNext(), JSONCompareMode.LENIENT);
    }
}
