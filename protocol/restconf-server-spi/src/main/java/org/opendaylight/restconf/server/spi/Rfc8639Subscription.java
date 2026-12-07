/*
 * Copyright (c) 2025 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static java.util.Objects.requireNonNull;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.MoreObjects.ToStringHelper;
import java.time.Instant;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.netconf.databind.SubscriptionFilter;
import org.opendaylight.restconf.server.api.TransportSession;
import org.opendaylight.restconf.server.spi.RestconfStream.SubscriptionState;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.common.Uint32;

/**
 * Abstract base class for {@link RestconfStream.Subscription}s.
 *
 * @param <E> Type of processed events
 */
@VisibleForTesting
public abstract class Rfc8639Subscription<E> extends RestconfStream.Subscription<E> {
    private final @NonNull RestconfStream<E> stream;
    private final @NonNull Uint32 id;
    private final @NonNull QName encoding;
    private final @NonNull String receiverName;
    private final @NonNull TransportSession session;

    private @NonNull SubscriptionState state = SubscriptionState.ACTIVE;
    private @Nullable Instant stopTime;

    Rfc8639Subscription(final Uint32 id, final QName encoding, final RestconfStream<E> stream,
            final String receiverName, final TransportSession session, final @Nullable Instant stopTime) {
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

    @Override
    public final SubscriptionState state() {
        return state;
    }

    @Override
    public final @Nullable Instant stopTime() {
        return stopTime;
    }

    /**
     * {@return the {@link RestconfStream}}
     */
    final @NonNull RestconfStream<E> stream() {
        return stream;
    }

    @Override
    final void setState(final SubscriptionState newState) {
        if (!state.canMoveTo(newState)) {
            throw new IllegalStateException("Cannot transition from " + state + " to " + newState);
        }
        state = newState;
    }

    abstract SubscriptionFilter.@Nullable Definition filterSpec();

    @Override
    protected void stopTimeReached()  {
        if (state != SubscriptionState.END) {
            setState(SubscriptionState.END);
            stopTimeRemoveSubscription();
        }
    }

    final void setStopTime(final Instant newStopTime) {
        stopTime = newStopTime;
    }

    abstract void stopTimeRemoveSubscription();

    @Override
    protected final ToStringHelper addToStringAttributes(final ToStringHelper helper) {
        helper.add("id", id)
            .add("encoding", encoding)
            .add("stream", streamName())
            .add("receiver", receiverName)
            .add("filter", filterSpec());
        if (stopTime != null) {
            helper.add("stopTime", stopTime);
        }
        return super.addToStringAttributes(helper);
    }
}
