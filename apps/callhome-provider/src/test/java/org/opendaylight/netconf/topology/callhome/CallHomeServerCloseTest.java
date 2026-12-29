/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.netconf.client.NetconfClientSessionNegotiatorFactory;
import org.opendaylight.netconf.common.di.DefaultNetconfTimer;
import org.opendaylight.netconf.transport.keystore.KeystoreSupport;
import org.opendaylight.netconf.transport.ssh.SSHTransportStackFactory;
import org.opendaylight.netconf.transport.tcp.BootstrapFactory;

@ExtendWith(MockitoExtension.class)
class CallHomeServerCloseTest {
    @Mock
    private CallHomeSshAuthProvider sshAuthProvider;
    @Mock
    private CallHomeTlsAuthProvider tlsAuthProvider;
    @Mock
    private CallHomeStatusRecorder statusRecorder;

    @Test
    void sshServerCloseShutsDownOwnedTransportFactory() throws Exception {
        try (var timer = new DefaultNetconfTimer()) {
            final var server = CallHomeSshServer.builder()
                .withPort(freePort())
                .withAuthProvider(sshAuthProvider)
                .withStatusRecorder(statusRecorder)
                .withNegotiationFactory(new NetconfClientSessionNegotiatorFactory(timer, Optional.empty(), 5000L,
                    NetconfClientSessionNegotiatorFactory.DEFAULT_CLIENT_CAPABILITIES))
                .build();

            final var ownedFactory = server.ownedTransportStackFactory();
            assertNotNull(ownedFactory);
            assertFalse(ownedFactory.newBootstrap().config().group().isShuttingDown());

            server.close();
            assertTrue(ownedFactory.newBootstrap().config().group().isShuttingDown());
        }
    }

    @Test
    void sshServerCloseDoesNotShutDownExternalTransportFactory() throws Exception {
        try (var timer = new DefaultNetconfTimer();
             var externalFactory = new SSHTransportStackFactory(KeystoreSupport.inlineOnly(),
                 "external-ssh-callhome-test", 1)) {
            final var server = CallHomeSshServer.builder()
                .withPort(freePort())
                .withTransportStackFactory(externalFactory)
                .withAuthProvider(sshAuthProvider)
                .withStatusRecorder(statusRecorder)
                .withNegotiationFactory(new NetconfClientSessionNegotiatorFactory(timer, Optional.empty(), 5000L,
                    NetconfClientSessionNegotiatorFactory.DEFAULT_CLIENT_CAPABILITIES))
                .build();

            assertNull(server.ownedTransportStackFactory());

            server.close();
            assertFalse(externalFactory.newBootstrap().config().group().isShuttingDown());
        }
    }

    @Test
    void tlsServerCloseShutsDownOwnedBootstrapFactory() throws Exception {
        try (var timer = new DefaultNetconfTimer()) {
            final var server = CallHomeTlsServer.builder()
                .withPort(freePort())
                .withAuthProvider(tlsAuthProvider)
                .withSessionContextManager(new CallHomeTlsSessionContextManager(tlsAuthProvider, statusRecorder))
                .withStatusRecorder(statusRecorder)
                .withNegotiationFactory(new NetconfClientSessionNegotiatorFactory(timer, Optional.empty(), 5000L,
                    NetconfClientSessionNegotiatorFactory.DEFAULT_CLIENT_CAPABILITIES))
                .build();

            final var ownedFactory = server.ownedBootstrapFactory();
            assertNotNull(ownedFactory);
            assertFalse(ownedFactory.newBootstrap().config().group().isShuttingDown());

            server.close();
            assertTrue(ownedFactory.newBootstrap().config().group().isShuttingDown());
        }
    }

    @Test
    void tlsServerCloseDoesNotShutDownExternalBootstrapFactory() throws Exception {
        try (var timer = new DefaultNetconfTimer();
             var externalFactory = new BootstrapFactory("external-tls-callhome-test", 1)) {
            final var server = CallHomeTlsServer.builder()
                .withPort(freePort())
                .withBootstrapFactory(externalFactory)
                .withAuthProvider(tlsAuthProvider)
                .withSessionContextManager(new CallHomeTlsSessionContextManager(tlsAuthProvider, statusRecorder))
                .withStatusRecorder(statusRecorder)
                .withNegotiationFactory(new NetconfClientSessionNegotiatorFactory(timer, Optional.empty(), 5000L,
                    NetconfClientSessionNegotiatorFactory.DEFAULT_CLIENT_CAPABILITIES))
                .build();

            assertNull(server.ownedBootstrapFactory());

            server.close();
            assertFalse(externalFactory.newBootstrap().config().group().isShuttingDown());
        }
    }

    private static int freePort() throws Exception {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
