/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.spi;

import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.netconf.client.mdsal.api.NegotiatedSshAlg;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.NodeId;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.topology.Node;
import org.opendaylight.yangtools.concepts.Registration;

/**
 * Service of a NETCONF topology, which allows managing nodes connected through NETCONF call-home (RFC 8071).
 *
 * <p>The call-home server accepts the SSH or TLS transport from the device and uses this service to expose the device
 * as a node of the topology, with a mount point and an operational topology node. The topology does not connect to
 * the device itself. It attaches the NETCONF session to the accepted transport through a
 * {@link CallHomeSessionInitializer}.
 *
 * <p>The call-home server owns the lifecycle of each call-home node. The topology never reconnects a call-home node:
 * when the device disconnects, the node stays down until the server closes its registration. When the device calls
 * home again, the server enables the node anew.
 *
 * <p>Call-home nodes share the {@link NodeId} space with nodes configured in the topology providing this service.
 * Configured nodes take precedence: a call-home node is rejected while a configured node with the same identifier
 * exists, and configuring a node disconnects any call-home node with the same identifier.
 */
public interface CallHomeTopologyService {
    /**
     * Enable a node backed by a transport accepted from a call-home device.
     *
     * <p>The node is processed as follows:
     * <ol>
     *   <li>If a node with the same identifier is configured in the topology, the node is rejected:
     *       {@code initializer} is not invoked and {@code null} is returned.</li>
     *   <li>Otherwise any existing call-home node with the same identifier is disconnected.</li>
     *   <li>If the node is missing its {@code NetconfNode} augmentation, or it does not specify a valid host and port,
     *       {@code null} is returned without invoking {@code initializer}. The previous call-home node, if any, stays
     *       disconnected.</li>
     *   <li>Otherwise {@code initializer} is invoked synchronously before this method returns and a
     *       {@link Registration} is returned. The outcome of the NETCONF session is reported through the node's
     *       operational state, not through this method.</li>
     * </ol>
     *
     * <p>The caller is expected to close the returned registration once the accepted transport goes away. Closing it
     * disables the node, removing its mount point and operational state. Closing it has no effect if the node has
     * since been replaced, either by another call-home node or by a node configured in the topology. The registration
     * is bound to this particular connection, not to the node identifier: the replaced connection has already been
     * disconnected when it was replaced, and a late close, for example of a transport that went away after the device
     * called home again, must not disconnect the node which now holds the identifier.
     *
     * <p>This method may be invoked from any thread. {@code initializer} is invoked while the topology holds its lock,
     * hence it must not block, see {@link CallHomeSessionInitializer#initialize}.
     *
     * @param node synthetic node describing the call-home device and its connection parameters
     * @param sshAlg SSH algorithms negotiated with the device, {@code null} for TLS or if not available
     * @param initializer initializer of the NETCONF session on the accepted transport
     * @return a {@link Registration} of the enabled node, or {@code null} if the node was rejected or is invalid
     */
    @Nullable Registration enableCallHomeNode(@NonNull Node node, @Nullable NegotiatedSshAlg sshAlg,
        @NonNull CallHomeSessionInitializer initializer);
}
