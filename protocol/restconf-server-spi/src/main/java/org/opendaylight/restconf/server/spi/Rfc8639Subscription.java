/*
 * Copyright (c) 2025 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static java.util.Objects.requireNonNull;

import com.google.common.base.MoreObjects.ToStringHelper;
import java.time.Instant;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.restconf.server.api.ServerRequest;
import org.opendaylight.restconf.server.api.TransportSession;
import org.opendaylight.restconf.server.spi.AbstractRestconfStreamRegistry.EventStreamFilter;
import org.opendaylight.restconf.server.spi.RestconfStream.Sender;
import org.opendaylight.restconf.server.spi.RestconfStream.SubscriptionState;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscriptions.subscription.receivers.Receiver.State;
import org.opendaylight.yangtools.concepts.Registration;
import org.opendaylight.yangtools.databind.RequestException;
import org.opendaylight.yangtools.yang.common.ErrorTag;
import org.opendaylight.yangtools.yang.common.ErrorType;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.common.Uint32;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Abstract base class for {@link RestconfStream.Subscription}s.
 */
public abstract class Rfc8639Subscription<S extends RestconfStream<?>> extends RestconfStream.Subscription {
    private static final Logger LOG = LoggerFactory.getLogger(Rfc8639Subscription.class);

    private final @NonNull S stream;
    private final @NonNull Uint32 id;
    private final @NonNull QName encoding;
    private final @NonNull String receiverName;
    private final @NonNull TransportSession session;

    private @NonNull SubscriptionState state = SubscriptionState.ACTIVE;
    private @Nullable Instant stopTime;

    protected Rfc8639Subscription(final Uint32 id, final QName encoding, final S stream, final String receiverName,
            final TransportSession session, final @Nullable Instant stopTime) {
        this.id = requireNonNull(id);
        this.encoding = requireNonNull(encoding);
        this.stream = requireNonNull(stream);
        this.receiverName = requireNonNull(receiverName);
        this.session = requireNonNull(session);
        this.stopTime = stopTime;
    }

    @Override
    public final Uint32 id() {
        return id;
    }

    @Override
    public final QName encoding() {
        return encoding;
    }

    @Override
    public final String streamName() {
        return stream.name();
    }

    @Override
    public final String receiverName() {
        return receiverName;
    }

    @Override
    public final TransportSession session() {
        return session;
    }

    /**
     * {@return the {@link RestconfStream}}
     */
    public final @NonNull S stream() {
        return stream;
    }

    @Override
    public final SubscriptionState state() {
        return state;
    }

    @Override
    public @Nullable Instant stopTime() {
        return stopTime;
    }

    @Override
    public final void addReceiver(final ServerRequest<Registration> request, final Sender sender) {
        switch (state) {
            case null -> throw new NullPointerException();
            case ACTIVE -> addReceiver(request, sender, State.Active);
            case SUSPENDED -> addReceiver(request, sender, State.Suspended);
            case END -> {
                LOG.debug("Subscription for id {} is not active", id());
                request.failWith(new RequestException(ErrorType.APPLICATION, ErrorTag.DATA_MISSING,
                    "Subscription has been terminated"));
            }
        }
    }

    @NonNullByDefault
    protected abstract void addReceiver(ServerRequest<Registration> request, Sender sender, State receiverState);

    @Override
    void setState(final SubscriptionState newState) {
        if (!state.canMoveTo(newState)) {
            throw new IllegalStateException("Cannot transition from " + state + " to " + newState);
        }
        state = newState;
    }

    protected abstract @Nullable EventStreamFilter filter();

    @Override
    protected void stopTimeReached()  {
        if (state != SubscriptionState.END) {
            setState(SubscriptionState.END);
            stopTimeRemoveSubscription();
        }
    }

    public void updateStopTime(final Instant newStopTime) {
        stopTime = newStopTime;
    }

    abstract void stopTimeRemoveSubscription();

    @Override
    protected ToStringHelper addToStringAttributes(final ToStringHelper helper) {
        helper.add("id", id)
            .add("encoding", encoding)
            .add("stream", streamName())
            .add("receiver", receiverName)
            .add("filter", filter());
        if (stopTime != null) {
            helper.add("stopTime", stopTime);
        }
        return super.addToStringAttributes(helper);
    }
}
