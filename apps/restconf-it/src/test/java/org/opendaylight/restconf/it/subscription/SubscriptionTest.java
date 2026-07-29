/*
 * Copyright (c) 2025 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.it.subscription;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.opendaylight.netconf.common.mdsal.DOMNotificationEvent;
import org.opendaylight.restconf.api.MediaTypes;
import org.opendaylight.restconf.it.ProtocolVersion;
import org.opendaylight.restconf.server.spi.RestconfStream.SubscriptionState;
import org.opendaylight.restconf.server.spi.Rfc8639Subscription;
import org.opendaylight.yang.gen.v1.http.netconfcentral.org.ns.toaster.rev091120.ToasterRestocked;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.EncodeJson$I;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.SubscriptionId;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscriptions.SubscriptionBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscriptions.subscription.ReceiversBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscriptions.subscription.receivers.Receiver;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscriptions.subscription.receivers.ReceiverBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscriptions.subscription.receivers.ReceiverKey;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.yang.types.rev130715.DateAndTime;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.yang.types.rev130715.ZeroBasedCounter64;
import org.opendaylight.yangtools.binding.util.BindingMap;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.common.Uint32;
import org.opendaylight.yangtools.yang.common.Uint64;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;
import org.opendaylight.yangtools.yang.data.spi.node.ImmutableNodes;

public class SubscriptionTest extends AbstractNotificationSubscriptionTest {

    /**
     * Tests the toOperational() method output.
     *
     * <p>Establishes a subscription, sends a notification, and verifies that the output reflects the change.
     */
    @ParameterizedTest
    @EnumSource(ProtocolVersion.class)
    void testToOperationalOutput(final ProtocolVersion version) throws Exception {
        final var stopTime = Instant.now().plus(Duration.ofDays(2));
        // Establish subscription
        final var response = invokeRequestKeepClient(HttpMethod.POST, ESTABLISH_SUBSCRIPTION_URI,
            MediaTypes.APPLICATION_YANG_DATA_JSON, MediaTypes.APPLICATION_YANG_DATA_JSON, """
            {
              "input": {
                "stream": "NETCONF",
                "encoding": "encode-json",
                "stop-time": "%s"
              }
            }""".formatted(stopTime));
        assertEquals(HttpResponseStatus.OK, response.status());

        final var subscriptionId = Uint32.valueOf(extractSubscriptionId(response));

        // Add 3 receivers. Only the last one will be used to wait for the notification.
        startSubscriptionStream(String.valueOf(subscriptionId), version);
        startSubscriptionStream(String.valueOf(subscriptionId), version);
        final var listener = startSubscriptionStream(String.valueOf(subscriptionId), version);

        final var subscription = streamRegistry().lookupSubscription(subscriptionId);
        Assertions.assertNotNull(subscription);

        validateToOperationalOutput(subscription, stopTime, 0);

        //send notification
        final var notificationNode = ImmutableNodes.newContainerBuilder()
            .withNodeIdentifier(YangInstanceIdentifier.NodeIdentifier.create(ToasterRestocked.QNAME))
            .withChild(ImmutableNodes.leafNode(QName.create(ToasterRestocked.QNAME, "amountOfBread"), 10))
            .build();
        publishService().putNotification(new DOMNotificationEvent.Rfc6020(notificationNode, Instant.now()));

        //wait for notification
        Awaitility.await().atMost(2, TimeUnit.SECONDS).until(listener::readNext, Objects::nonNull);

        validateToOperationalOutput(subscription, stopTime, 1);
    }

    /**
     * Tests that events dropped while a subscription is suspended are not reported as excluded.
     *
     * <p>RFC8639 {@code excluded-event-records} counts only event records removed by a filter.
     */
    @Test
    void testSuspendedSubscriptionDoesNotCountExcluded() throws Exception {
        final var suspendedId = establishNetconfSubscription();
        startSubscriptionStream(String.valueOf(suspendedId));
        final var witnessId = establishNetconfSubscription();
        final var witness = startSubscriptionStream(String.valueOf(witnessId));

        final var suspended = streamRegistry().lookupSubscription(suspendedId);
        Assertions.assertNotNull(suspended);
        suspended.suspendSubscription(QName.create(ToasterRestocked.QNAME, "test-reason"));
        Awaitility.await().atMost(2, TimeUnit.SECONDS)
            .until(suspended::state, state -> state == SubscriptionState.SUSPENDED);

        publishService().putNotification(new DOMNotificationEvent.Rfc6020(ImmutableNodes.newContainerBuilder()
            .withNodeIdentifier(YangInstanceIdentifier.NodeIdentifier.create(ToasterRestocked.QNAME))
            .withChild(ImmutableNodes.leafNode(QName.create(ToasterRestocked.QNAME, "amountOfBread"), 10))
            .build(), Instant.now()));
        Awaitility.await().atMost(2, TimeUnit.SECONDS).until(witness::readNext, Objects::nonNull);

        final var receivers = suspended.toOperational().nonnullReceivers().nonnullReceiver().values();
        assertEquals(1, receivers.size());
        assertEquals(new ZeroBasedCounter64(Uint64.ZERO), receivers.iterator().next().getExcludedEventRecords());
    }

    private Uint32 establishNetconfSubscription() {
        final var response = invokeRequestKeepClient(HttpMethod.POST, ESTABLISH_SUBSCRIPTION_URI,
            MediaTypes.APPLICATION_YANG_DATA_JSON, MediaTypes.APPLICATION_YANG_DATA_JSON, """
            {
              "input": {
                "stream": "NETCONF",
                "encoding": "encode-json"
              }
            }""");
        assertEquals(HttpResponseStatus.OK, response.status());
        return Uint32.valueOf(extractSubscriptionId(response));
    }

    /**
     * Validates that the subscription's operational state matches the expected values.
     *
     * @param subscription actual subscription instance
     * @param stopTime expected stop time
     * @param sentRecords number of expected sent notifications
     */
    private static void validateToOperationalOutput(final Rfc8639Subscription<?> subscription,
            final Instant stopTime, final int sentRecords) {
        final var receivers = subscription.receiversNames();
        assertEquals(3, receivers.size());

        final var receiverMap = receivers.stream()
            .map(name -> new ReceiverBuilder()
                .setName(name)
                .setState(Receiver.State.Active)
                .setSentEventRecords(new ZeroBasedCounter64(Uint64.valueOf(sentRecords)))
                .setExcludedEventRecords(new ZeroBasedCounter64(Uint64.valueOf(0)))
                .build())
            .collect(BindingMap.<ReceiverKey, Receiver>toMap());

        final var expected = new SubscriptionBuilder()
            .setId(new SubscriptionId(subscription.id()))
            .setEncoding(EncodeJson$I.VALUE)
            .setStopTime(new DateAndTime(stopTime.toString()))
            .setReceivers(new ReceiversBuilder().setReceiver(receiverMap).build())
            .build();

        assertEquals(expected, subscription.toOperational());
    }
}
