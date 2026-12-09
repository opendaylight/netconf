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
import java.net.SocketAddress;
import org.opendaylight.netconf.client.NetconfClientSession;
import org.opendaylight.netconf.client.NetconfClientSessionListener;
import org.opendaylight.netconf.shaded.sshd.client.session.ClientSession;
import org.opendaylight.yangtools.concepts.Registration;

/**
 * Session context of a Call-Home SSH connection.
 *
 * @param nodeRegistration registration of the topology node backed by this connection, closed together with the
 *                         connection
 */
public record CallHomeSshSessionContext(String id, SocketAddress remoteAddress, ClientSession sshSession,
        NetconfClientSessionListener netconfSessionListener, SettableFuture<NetconfClientSession> settableFuture,
        Registration nodeRegistration) implements CallHomeSessionContext {

    public CallHomeSshSessionContext {
        requireNonNull(id);
        requireNonNull(remoteAddress);
        requireNonNull(sshSession);
        requireNonNull(netconfSessionListener);
        requireNonNull(settableFuture);
        requireNonNull(nodeRegistration);
    }

    public CallHomeSshSessionContext(final String id, final SocketAddress remoteAddress,
            final ClientSession sshSession, final NetconfClientSessionListener netconfSessionListener,
            final SettableFuture<NetconfClientSession> settableFuture) {
        this(id, remoteAddress, sshSession, netconfSessionListener, settableFuture, NO_NODE);
    }

    @Override
    public void close() {
        // no-op if the node has since been replaced, the registration is bound to this connection
        nodeRegistration.close();
        if (sshSession.isOpen()) {
            sshSession.close(true);
        }
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
            .add("protocol", "SSH")
            .add("id", id)
            .add("address", remoteAddress)
            .toString();
    }
}
