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
import java.io.UnsupportedEncodingException;
import java.time.Instant;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.Nullable;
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
    private final @NonNull TransportSession session;

    private @NonNull SubscriptionState state = SubscriptionState.ACTIVE;
    private @Nullable Instant stopTime;

    Rfc8639Subscription(final RestconfStream<E> stream, final QName encoding, final Uint32 id,
            final String receiverName, final TransportSession session, final @Nullable Instant stopTime)
                throws UnsupportedEncodingException {
        super(stream, encoding, id, receiverName);
        this.session = requireNonNull(session);
        this.stopTime = stopTime;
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

    @Override
    final void setState(final SubscriptionState newState) {
        if (!state.canMoveTo(newState)) {
            throw new IllegalStateException("Cannot transition from " + state + " to " + newState);
        }
        state = newState;
    }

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
}
