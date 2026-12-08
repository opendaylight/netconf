/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import java.io.UnsupportedEncodingException;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.restconf.server.api.TransportSession;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.common.Uint32;

/**
 * A handle to a dynamic RFC8639 subscription to a {@link RestconfStream}.
 *
 * @param <T> Type of processed events
 * @since 13.0.0
 */
@NonNullByDefault
public abstract non-sealed class DynamicSubscription<T> extends Rfc8639Subscription<T> {
    DynamicSubscription(final RestconfStream<T> stream, final QName encoding, final Uint32 id,
            final String receiverName, final TransportSession session) throws UnsupportedEncodingException {
        super(stream, encoding, id, receiverName, session);
    }
}
