/*
 * Copyright (c) 2023 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import static java.util.Objects.requireNonNull;

import com.google.common.util.concurrent.SettableFuture;
import io.netty.channel.Channel;
import java.net.SocketAddress;
import java.util.Map;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.netconf.client.SimpleNetconfClientSessionListener;
import org.opendaylight.netconf.client.mdsal.api.NegotiatedSshAlg;
import org.opendaylight.netconf.shaded.sshd.client.session.ClientSession;

public class CallHomeSshSessionContextManager extends AbstractCallHomeSessionContextManager<CallHomeSshSessionContext> {

    @Override
    public CallHomeSshSessionContext findByChannel(final Channel channel) {
        requireNonNull(channel);
        return channel.isOpen() ? findByAddress(channel.remoteAddress()) : null;
    }

    private CallHomeSshSessionContext findByAddress(final SocketAddress address) {
        return contexts.entrySet().stream()
            .filter(entry -> address.equals(entry.getValue().remoteAddress()))
            .findFirst().map(Map.Entry::getValue).orElse(null);
    }

    public CallHomeSshSessionContext findBySshSession(final ClientSession clientSession) {
        requireNonNull(clientSession);
        return contexts.entrySet().stream()
            .filter(entry -> clientSession == entry.getValue().sshSession())
            .findFirst().map(Map.Entry::getValue).orElse(null);
    }

    /**
     * Builds {@link CallHomeSshSessionContext} based on SSH {@link ClientSession}.
     *
     * <p>The method expected to be overridden in order to inject
     * {@link org.opendaylight.netconf.client.NetconfClientSessionListener NetconfClientSessionListener} and/or
     * {@link SettableFuture} of a {@link org.opendaylight.netconf.client.NetconfClientSession NetconfClientSession}
     * to be established on current connection, and the {@link org.opendaylight.yangtools.concepts.Registration
     * Registration} of the topology node backed by the connection.
     *
     * <p>The method is intended to be invoked as the factory of
     * {@link #registerNew(String, java.util.function.Supplier)}, i.e. while this manager's lock is held, hence it must
     * not block.
     *
     * @param id unique client (device) identifier
     * @param clientSession SSH session instance
     * @param sshAlg negotiated SSH algorithms, {@code null} if not available
     * @return created object or {@code null} if it cannot be created for some reason, in which case the cause is
     *         expected to be logged by this method
     */
    public @Nullable CallHomeSshSessionContext createContext(final String id, final ClientSession clientSession,
            final @Nullable NegotiatedSshAlg sshAlg) {
        return new CallHomeSshSessionContext(id, clientSession.getRemoteAddress(), clientSession,
            new SimpleNetconfClientSessionListener(), SettableFuture.create(), () -> {
                // No-op: not backed by a topology node
            });
    }
}
