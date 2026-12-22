/*
 * Copyright (c) 2026 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import static java.util.Objects.requireNonNull;

import java.net.InetSocketAddress;
import java.util.function.Function;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.mdsal.binding.api.DataListener;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.global.Endpoints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps one Call Home listen server (SSH or TLS) bound to the address its datastore endpoint configures.
 *
 * <p>The datastore is the only source of the bind, and this listener is the only code path that applies it: the
 * initial state is delivered exactly like any later change, so there is no separate read at activation. Each delivered
 * state is reduced to this transport's bind:
 * <ul>
 *   <li>If it equals the current bind, nothing happens. Changes to the other transport or to SSH algorithms therefore
 *       do not touch the running server or its sessions.</li>
 *   <li>Otherwise the running server is closed first, which frees the port and drops its sessions, and a new one is
 *       bound to the new address.</li>
 *   <li>When the transport has no endpoint, because {@code endpoints} is absent or the operator deleted it, the
 *       default bind is used as a last resort. Normally {@link CallHomeListenDefaults#seed} has put the default
 *       endpoints in the datastore, so this only covers a missing or deleted configuration.</li>
 * </ul>
 *
 * <p>A failure to bind is logged and leaves no server running. The next change retries.
 *
 * <p>Notifications to one listener are serialized, but {@link #close()} may run concurrently, so the state is guarded
 * by this object's lock. Binding blocks the notification thread for up to the server's start timeout.
 *
 * @param <S> the server type
 */
final class CallHomeListenerReconciler<S extends AutoCloseable> implements DataListener<Endpoints>, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(CallHomeListenerReconciler.class);

    private final @NonNull String transport;
    private final @NonNull InetSocketAddress defaultBind;
    private final @NonNull Function<Endpoints, @Nullable InetSocketAddress> bindExtractor;
    private final @NonNull Function<InetSocketAddress, S> serverFactory;

    // All guarded by this
    private @Nullable InetSocketAddress currentBind;
    private @Nullable S server;
    private boolean closed;

    /**
     * Default constructor.
     *
     * @param transport the transport name, for logging
     * @param defaultBind the bind to use when the datastore configures none for this transport
     * @param bindExtractor extracts this transport's bind from the {@code endpoints} container, returns {@code null}
     *     when it has none
     * @param serverFactory binds a new server to the given address, throws when it cannot
     */
    CallHomeListenerReconciler(final String transport, final InetSocketAddress defaultBind,
            final Function<Endpoints, @Nullable InetSocketAddress> bindExtractor,
            final Function<InetSocketAddress, S> serverFactory) {
        this.transport = requireNonNull(transport);
        this.defaultBind = requireNonNull(defaultBind);
        this.bindExtractor = requireNonNull(bindExtractor);
        this.serverFactory = requireNonNull(serverFactory);
    }

    @Override
    public void dataChangedTo(final @Nullable Endpoints endpoints) {
        apply(endpoints == null ? null : bindExtractor.apply(endpoints));
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    private synchronized void apply(final @Nullable InetSocketAddress configured) {
        if (closed) {
            LOG.debug("Call Home {} listener is closed, ignoring bind {}", transport, configured);
            return;
        }

        final InetSocketAddress bind;
        if (configured != null) {
            bind = configured;
        } else {
            // Expected before the seeded endpoints are committed; worth a warning when a running listener loses its
            // endpoint
            if (server == null) {
                LOG.info("No Call Home {} listen endpoint configured yet, using the default {}", transport,
                    defaultBind);
            } else {
                LOG.warn("Call Home {} listen endpoint removed, falling back to the default {}", transport,
                    defaultBind);
            }
            bind = defaultBind;
        }
        if (bind.equals(currentBind)) {
            LOG.debug("Call Home {} listener bind {} is unchanged", transport, bind);
            return;
        }

        // Close the old server first: the new bind may reuse its port
        closeServer();

        LOG.info("Starting Call Home {} server at {}", transport, bind);
        try {
            server = serverFactory.apply(bind);
        } catch (RuntimeException e) {
            LOG.error("Failed to start Call Home {} server at {}, it will be retried on the next endpoints change",
                transport, bind, e);
            return;
        }
        currentBind = bind;
        LOG.info("Call Home {} server started at {}", transport, bind);
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            closeServer();
        }
    }

    // Must hold the lock
    @SuppressWarnings("checkstyle:IllegalCatch")
    private void closeServer() {
        final var local = server;
        if (local != null) {
            server = null;
            currentBind = null;
            try {
                local.close();
                LOG.info("Call Home {} server stopped", transport);
            } catch (Exception e) {
                LOG.warn("Failed to stop Call Home {} server cleanly", transport, e);
            }
        }
    }
}
