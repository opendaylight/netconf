/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.restconf.server.spi.RestconfStream.Sender;

/**
 * A {@link Subscriber} established via the <a href="https://www.rfc-editor.org/rfc/rfc8040#section-6.3">RFC8040</a>
 * mechanism.
 *
 * @param <T> event type
 */
@NonNullByDefault
final class Rfc8040Subscriber<T> extends Subscriber<T> {
    Rfc8040Subscriber(final Sender sender, final EventFormatter<T> formatter, final EventFilter<T> filter) {
        super(sender, formatter, filter);
    }

    @Override
    void sendDataMessage(final @Nullable String data) {
        if (data != null) {
            sender().sendDataMessage(data);
        }
    }
}
