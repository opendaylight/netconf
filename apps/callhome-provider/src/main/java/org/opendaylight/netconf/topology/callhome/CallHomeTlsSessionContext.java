/*
 * Copyright (c) 2023 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import static java.util.Objects.requireNonNull;

import com.google.common.base.MoreObjects;
import com.google.common.util.concurrent.SettableFuture;
import io.netty.channel.Channel;
import org.opendaylight.netconf.client.NetconfClientSession;
import org.opendaylight.netconf.client.NetconfClientSessionListener;
import org.opendaylight.yangtools.concepts.Registration;

/**
 * Session context of a Call-Home TLS connection.
 *
 * @param nodeRegistration registration of the topology node backed by this connection, closed together with the
 *                         connection
 */
public record CallHomeTlsSessionContext(String id, Channel nettyChannel,
        NetconfClientSessionListener netconfSessionListener, SettableFuture<NetconfClientSession> settableFuture,
        Registration nodeRegistration) implements CallHomeSessionContext {

    public CallHomeTlsSessionContext {
        requireNonNull(id);
        requireNonNull(nettyChannel);
        requireNonNull(netconfSessionListener);
        requireNonNull(settableFuture);
        requireNonNull(nodeRegistration);
    }

    public CallHomeTlsSessionContext(final String id, final Channel nettyChannel,
            final NetconfClientSessionListener netconfSessionListener,
            final SettableFuture<NetconfClientSession> settableFuture) {
        this(id, nettyChannel, netconfSessionListener, settableFuture, NO_NODE);
    }

    @Override
    public void close() {
        // no-op if the node has since been replaced, the registration is bound to this connection
        nodeRegistration.close();
        if (nettyChannel.isOpen()) {
            nettyChannel.close();
        }
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
            .add("protocol", "TLS")
            .add("id", id)
            .add("address", nettyChannel.remoteAddress())
            .toString();
    }
}
