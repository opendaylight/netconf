/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.spi;

import com.google.common.util.concurrent.ListenableFuture;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.netconf.client.NetconfClientSession;
import org.opendaylight.netconf.client.NetconfClientSessionListener;

/**
 * Initializer of a NETCONF session on a transport accepted from a call-home device. It is provided by the call-home
 * server, which owns the accepted SSH or TLS transport, and is invoked by {@link CallHomeNodeHandler} to attach its
 * session listener to that transport.
 *
 * <p>This replaces outbound connection setup through {@code NetconfClientFactory}: the device has already connected,
 * hence there is nothing to dial and no client configuration to build.
 */
@FunctionalInterface
@NonNullByDefault
public interface CallHomeSessionInitializer {
    /**
     * Initialize the NETCONF session on the accepted transport.
     *
     * <p>The supplied listener receives all events of the NETCONF session, starting with NETCONF hello negotiation.
     * It is the listener, not the returned future, which reports the device as connected and later as disconnected.
     *
     * <p>This method is invoked at most once for each {@link CallHomeNodeHandler}, and not at all if the node is
     * rejected or closed before it is connected. It is invoked while the handler holds its lock, hence it should only
     * start session setup and return promptly, without blocking on I/O. Failures should be reported through the
     * returned future rather than thrown.
     *
     * <p>The outcome of the returned future is handled as follows:
     * <ul>
     *   <li>success completes session setup, its value is not used further,</li>
     *   <li>failure is reported as a device failure. No new attempt is made, as only the device can call home
     *       again,</li>
     *   <li>cancellation is requested when the node is closed or replaced before the session is established. The
     *       implementation should then abandon session setup. It is not reported as a failure.</li>
     * </ul>
     *
     * @param sessionListener listener of the NETCONF session, typically the node's {@code NetconfDeviceCommunicator}
     * @return future completing with the NETCONF session once hello negotiation succeeds, or failing if the session
     *         cannot be established
     */
    ListenableFuture<NetconfClientSession> initialize(NetconfClientSessionListener sessionListener);
}
