/*
 * Copyright (c) 2023 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static java.util.Objects.requireNonNull;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.restconf.server.spi.RestconfStream.Sender;

/**
 * A single subscriber to an {@link RestconfStream}.
 *
 * @param <T> event type
 */
@NonNullByDefault
abstract sealed class Subscriber<T> permits Rfc8040Subscriber, Rfc8639Subscriber {
    private final EventFormatter<T> formatter;
    private final Sender sender;

    private EventFilter<T> filter;

    Subscriber(final Sender sender, final EventFormatter<T> formatter, final EventFilter<T> filter) {
        this.sender = requireNonNull(sender);
        this.formatter = requireNonNull(formatter);
        this.filter = requireNonNull(filter);
    }

    final EventFilter<T> filter() {
        return filter;
    }

    final EventFormatter<T> formatter() {
        return formatter;
    }

    final Sender sender() {
        return sender;
    }

    final void setFilter(final EventFilter<T> newFilter) {
        filter = requireNonNull(newFilter);
    }

    /**
     * Method to send data message to subscriber.
     *
     * @param data Data to send.
     */
    abstract void sendDataMessage(@Nullable String data);

    final void endOfStream() {
        sender.endOfStream();
    }
}
