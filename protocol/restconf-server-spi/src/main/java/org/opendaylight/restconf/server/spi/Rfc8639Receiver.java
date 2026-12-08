/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static java.util.Objects.requireNonNull;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.restconf.server.spi.RestconfStream.Sender;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscriptions.subscription.receivers.Receiver;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscriptions.subscription.receivers.Receiver.State;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscriptions.subscription.receivers.ReceiverBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.yang.types.rev130715.ZeroBasedCounter64;
import org.opendaylight.yangtools.yang.common.Uint64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A receiver established via the <a href="https://www.rfc-editor.org/rfc/rfc8639#section-2.6">RFC8639</a> mechanism.
 *
 * @param <T> event type
 */
// FIXME: do not implement subscriber and update documentation
@NonNullByDefault
final class Rfc8639Receiver<T> {
    private static final Logger LOG = LoggerFactory.getLogger(Rfc8639Receiver.class);
    private static final VarHandle EER_VH;
    private static final VarHandle SER_VH;

    static {
        final var lookup = MethodHandles.lookup();
        try {
            EER_VH = lookup.findVarHandle(Rfc8639Receiver.class, "excludedEventRecords", long.class);
            SER_VH = lookup.findVarHandle(Rfc8639Receiver.class, "sentEventRecords", long.class);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final String receiverName;
    private final Sender sender;

    private State receiverState;

    @SuppressFBWarnings(value = "UUF_UNUSED_FIELD")
    private long excludedEventRecords;
    @SuppressFBWarnings(value = "UUF_UNUSED_FIELD")
    private long sentEventRecords;

    Rfc8639Receiver(final Sender sender, final String receiverName, final State receiverState) {
        this.sender = requireNonNull(sender);
        this.receiverName = requireNonNull(receiverName);
        this.receiverState = requireNonNull(receiverState);
    }

    void onExcluded() {
        EER_VH.getAndAdd(this, 1L);
    }

    // FIXME: improve state-keeping guarantees w.r.t. DynSubscription.receivers
    void onEvent(final String data) {
        if (receiverState() == Receiver.State.Active) {
            LOG.debug("Receiver {} is active, sending data", receiverName);
            sendMessage(data);
        } else {
            LOG.debug("Receiver {} is not Active, sending data blocked", receiverName);
        }
    }

    void onEnd() {
        sender.endOfStream();
    }

    /**
     * This method sends data regardless of subscription state.
     *
     * @param data Data to send.
     */
    void sendMessage(final String data) {
        sender.sendDataMessage(data);
        SER_VH.getAndAdd(this, 1L);
    }

    Receiver toOperational() {
        return new ReceiverBuilder()
            .setName(receiverName)
            .setState(receiverState)
            .setSentEventRecords(new ZeroBasedCounter64(sentEventRecords()))
            .setExcludedEventRecords(new ZeroBasedCounter64(excludedEventRecords()))
            .build();
    }

    String receiverName() {
        return receiverName;
    }

    State receiverState() {
        return receiverState;
    }

    Uint64 excludedEventRecords() {
        return readCounter(EER_VH);
    }

    Uint64 sentEventRecords() {
        return readCounter(SER_VH);
    }

    private Uint64 readCounter(final VarHandle vh) {
        return Uint64.fromLongBits((long) vh.getAcquire(this));
    }

    void setReceiverState(final State newState) {
        receiverState = requireNonNull(newState);
    }
}
