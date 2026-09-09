/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.transport.http;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.util.concurrent.Futures;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.opendaylight.netconf.transport.api.TransportChannelListener;
import org.opendaylight.netconf.transport.api.UnsupportedConfigurationException;
import org.opendaylight.netconf.transport.crypto.CMSCertificateParser;
import org.opendaylight.netconf.transport.tcp.BootstrapFactory;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.http.client.rev240222.http.client.identity.grouping.client.identity.auth.type.Basic;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.http.client.rev240222.http.client.stack.grouping.transport.Quic;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.http.client.rev240222.http.client.stack.grouping.transport.QuicBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.http.client.rev240222.http.client.stack.grouping.transport.quic.quic.TlsClientParametersBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.tls.client.rev241010.tls.client.grouping.ClientIdentityBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.tls.client.rev241010.tls.client.grouping.HelloParamsBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.tls.client.rev241010.tls.client.grouping.KeepalivesBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.truststore.rev241010.inline.or.truststore.certs.grouping.inline.or.truststore.Inline;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.http.client.rev261207.http3.client.grouping.QuicUnderHttp;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.http.client.rev261207.http3.client.grouping.quic.under.http.QuicClientParameters;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.http.client.rev261207.http3.client.grouping.quic.under.http.QuicClientParametersBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.http.server.rev261103.http3.server.grouping.quic.under.http.QuicServerParameters;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.http.server.rev261103.http3.server.grouping.quic.under.http.QuicServerParametersBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.quic.common.rev260901.Varint;
import org.opendaylight.yangtools.yang.common.Uint32;
import org.opendaylight.yangtools.yang.common.Uint64;

class QuicClientTest {
    private static final String HOST = "127.0.0.1";
    private static final int PORT = 8443;
    private static final Uint64 INITIAL_MAX_DATA = Uint64.valueOf(4L * 1024 * 1024);
    private static final Uint64 INITIAL_MAX_STREAM_DATA_BIDI = Uint64.valueOf(256L * 1024);
    private static final Uint32 INITIAL_MAX_STREAMS_BIDI = Uint32.valueOf(100);
    private static final Uint64 MAX_IDLE_TIMEOUT = Uint64.valueOf(30000);
    private static final QuicClientParameters QUIC_CLIENT_PARAMETERS = new QuicClientParametersBuilder()
        .setInitialMaxData(new Varint(INITIAL_MAX_DATA))
        .setInitialMaxStreamDataBidiRemote(new Varint(INITIAL_MAX_STREAM_DATA_BIDI))
        .setInitialMaxStreamsBidi(INITIAL_MAX_STREAMS_BIDI)
        .setMaxIdleTimeout(new Varint(MAX_IDLE_TIMEOUT))
        .build();
    private static final QuicServerParameters QUIC_SERVER_PARAMETERS = new QuicServerParametersBuilder()
        .setInitialMaxData(new Varint(INITIAL_MAX_DATA))
        .setInitialMaxStreamDataBidiRemote(new Varint(INITIAL_MAX_STREAM_DATA_BIDI))
        .setInitialMaxStreamsBidi(INITIAL_MAX_STREAMS_BIDI)
        .setMaxIdleTimeout(new Varint(MAX_IDLE_TIMEOUT))
        .build();

    private static BootstrapFactory bootstrapFactory;

    @BeforeAll
    static void beforeAll() {
        bootstrapFactory = new BootstrapFactory("QuicClientTest", 0);
    }

    @AfterAll
    static void afterAll() {
        bootstrapFactory.close();
    }

    @Test
    void clientTransportQuicWithAuth() throws Exception {
        final var cert = TestUtils.generateX509CertData("RSA").certificate();

        final var transport = ConfigUtils.clientTransportQuic(HOST, PORT, cert, QUIC_CLIENT_PARAMETERS, "user", "pass");

        final var quic = assertInstanceOf(Quic.class, transport).getQuic();

        final var udpParams = quic.getUdpClientParameters();
        assertEquals(HOST, udpParams.getRemoteAddress().getIpAddress().getIpv4Address().getValue());
        assertEquals(PORT, udpParams.getRemotePort().getValue().toJava());

        final var quicParams = quic.augmentation(QuicUnderHttp.class).getQuicClientParameters();
        assertEquals(INITIAL_MAX_DATA, quicParams.getInitialMaxData().getValue());
        assertEquals(INITIAL_MAX_STREAM_DATA_BIDI, quicParams.getInitialMaxStreamDataBidiRemote().getValue());
        assertEquals(INITIAL_MAX_STREAMS_BIDI, quicParams.getInitialMaxStreamsBidi());
        assertEquals(MAX_IDLE_TIMEOUT, quicParams.getMaxIdleTimeout().getValue());

        // Follows the same nested inline-or-truststore shape as HTTPClient.collectTrustCertificates() reads on the
        // production side, to verify clientTransportQuic() actually wrote the certificate where a real client
        // would look for it
        final var eeCerts = quic.getTlsClientParameters().getServerAuthentication().getEeCerts();
        final var inline = assertInstanceOf(Inline.class, eeCerts.getInlineOrTruststore());
        final var storedCertificate = inline.getInlineDefinition().nonnullCertificate().values().iterator().next();
        final var parsedCert = CMSCertificateParser.parseCertificate(storedCertificate.requireCertData());
        assertEquals(cert, parsedCert);

        final var basic = assertInstanceOf(Basic.class,
            quic.getHttpClientParameters().getClientIdentity().getAuthType()).getBasic();
        assertEquals("user", basic.getUserId());
    }

    @Test
    void clientTransportQuicWithoutAuth() throws Exception {
        final var cert = TestUtils.generateX509CertData("RSA");
        final var transport = ConfigUtils.clientTransportQuic(HOST, PORT, cert.certificate(),
            QUIC_CLIENT_PARAMETERS, null, null);

        final var quic = assertInstanceOf(Quic.class, transport).getQuic();
        assertNull(quic.getHttpClientParameters().getClientIdentity());
    }

    /**
     * Verifies that transport built by {@link ConfigUtils#clientTransportQuic} actually connects: drives
     * {@link HTTPClient#connect} (and, through it, the QUIC-specific {@code connectQuic()} path) against a real
     * {@link HTTPServerOverQuic} listener, rather than only checking the shape of the built config object.
     */
    @Test
    void connectQuicToRealServer() throws Exception {
        final var loopback = InetAddress.getLoopbackAddress();
        // Bind-then-close to obtain a free UDP port, same trick used to force a bind conflict in
        // HTTPServerQuicBindFailureTest.
        final int port;
        try (var probe = new DatagramSocket(new InetSocketAddress(loopback, 0))) {
            port = probe.getLocalPort();
        }

        final var certData = TestUtils.generateX509CertData("RSA");
        final var serverCase = HTTPServerOverQuic.of(loopback.getHostAddress(), port, certData.certificate(),
            certData.privateKey(), QUIC_SERVER_PARAMETERS);

        final var serverListener = new CapturingListener();
        final var server = HTTPServer.listen(serverListener, serverCase).get(5, TimeUnit.SECONDS);
        try {
            final var clientConfig = new HttpClientStackConfiguration(
                ConfigUtils.clientTransportQuic(loopback.getHostAddress(), port, certData.certificate(),
                    QUIC_CLIENT_PARAMETERS, null, null));

            final var clientListener = new CapturingListener();
            final var client = HTTPClient.connect(clientListener, bootstrapFactory.newBootstrap(), clientConfig,
                false).get(5, TimeUnit.SECONDS);
            try {
                // both ends must have observed the same QUIC connection being established
                assertNotNull(clientListener.established.get(5, TimeUnit.SECONDS));
                assertNotNull(serverListener.established.get(5, TimeUnit.SECONDS));
            } finally {
                client.shutdown().get(5, TimeUnit.SECONDS);
            }
        } finally {
            server.shutdown().get(5, TimeUnit.SECONDS);
        }
    }

    /**
     * Verifies that a failed QUIC handshake is reported to the listener as well as through the returned future: the
     * server presents a certificate the client does not trust.
     */
    @Test
    void connectQuicHandshakeFailure() throws Exception {
        final var loopback = InetAddress.getLoopbackAddress();
        final int port;
        try (var probe = new DatagramSocket(new InetSocketAddress(loopback, 0))) {
            port = probe.getLocalPort();
        }

        final var serverCertData = TestUtils.generateX509CertData("RSA");
        final var serverCase = HTTPServerOverQuic.of(loopback.getHostAddress(), port, serverCertData.certificate(),
            serverCertData.privateKey(), QUIC_SERVER_PARAMETERS);

        final var server = HTTPServer.listen(new CapturingListener(), serverCase).get(5, TimeUnit.SECONDS);
        try {
            final var clientConfig = new HttpClientStackConfiguration(
                ConfigUtils.clientTransportQuic(loopback.getHostAddress(), port,
                    TestUtils.generateX509CertData("RSA").certificate(),
                    QUIC_CLIENT_PARAMETERS, null, null));

            final var clientListener = new CapturingListener();
            final var connectFuture = HTTPClient.connect(clientListener, bootstrapFactory.newBootstrap(),
                clientConfig, false);

            final var listenerEx = assertThrows(ExecutionException.class,
                () -> clientListener.established.get(5, TimeUnit.SECONDS));
            final var futureEx = assertThrows(ExecutionException.class, () -> connectFuture.get(5, TimeUnit.SECONDS));
            assertSame(futureEx.getCause(), listenerEx.getCause());
        } finally {
            server.shutdown().get(5, TimeUnit.SECONDS);
        }
    }

    /**
     * Verifies that TLS client parameters which the QUIC transport cannot honour are rejected rather than silently
     * ignored.
     */
    @Test
    void connectQuicRejectsUnsupportedTlsClientParameters() throws Exception {
        assertUnsupportedTls(tls -> tls.setClientIdentity(new ClientIdentityBuilder().build()),
            "TLS client identity is not supported over QUIC");
        assertUnsupportedTls(tls -> tls.setHelloParams(new HelloParamsBuilder().build()),
            "TLS hello parameters are not supported over QUIC");
        assertUnsupportedTls(tls -> tls.setKeepalives(new KeepalivesBuilder().build()),
            "TLS keepalives are not supported over QUIC");
    }

    private static void assertUnsupportedTls(final Consumer<TlsClientParametersBuilder> customizer,
            final String expectedMessage) throws Exception {
        final var quic = assertInstanceOf(Quic.class, ConfigUtils.clientTransportQuic(HOST, PORT,
            TestUtils.generateX509CertData("RSA").certificate(), QUIC_CLIENT_PARAMETERS, null, null)).getQuic();
        final var tls = new TlsClientParametersBuilder(quic.getTlsClientParameters());
        customizer.accept(tls);
        final var clientConfig = new HttpClientStackConfiguration(new QuicBuilder()
            .setQuic(new org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.http.client.rev240222.http
                .client.stack.grouping.transport.quic.QuicBuilder(quic).setTlsClientParameters(tls.build()).build())
            .build());

        final var ex = assertThrows(UnsupportedConfigurationException.class,
            () -> HTTPClient.connect(new CapturingListener(), bootstrapFactory.newBootstrap(), clientConfig, false));
        assertEquals(expectedMessage, ex.getMessage());
    }

    /**
     * Verifies that max-idle-timeout reaches the QUIC codec of each side. Only one side sets a short timeout and the
     * other imposes no limit, so the idle connection is closed only if that side's value is applied.
     */
    @ParameterizedTest(name = "client idle timeout {0} ms, server idle timeout {1} ms")
    @CsvSource({ "500, 0", "0, 500" })
    void connectQuicIdleTimeout(final long clientIdleTimeout, final long serverIdleTimeout) throws Exception {
        final var loopback = InetAddress.getLoopbackAddress();
        final int port;
        try (var probe = new DatagramSocket(new InetSocketAddress(loopback, 0))) {
            port = probe.getLocalPort();
        }

        final var certData = TestUtils.generateX509CertData("RSA");
        final var serverCase = HTTPServerOverQuic.of(loopback.getHostAddress(), port, certData.certificate(),
            certData.privateKey(), new QuicServerParametersBuilder(QUIC_SERVER_PARAMETERS)
                .setMaxIdleTimeout(new Varint(Uint64.valueOf(serverIdleTimeout)))
                .build());

        final var server = HTTPServer.listen(new CapturingListener(), serverCase).get(5, TimeUnit.SECONDS);
        try {
            final var clientConfig = new HttpClientStackConfiguration(
                ConfigUtils.clientTransportQuic(loopback.getHostAddress(), port, certData.certificate(),
                    new QuicClientParametersBuilder(QUIC_CLIENT_PARAMETERS)
                        .setMaxIdleTimeout(new Varint(Uint64.valueOf(clientIdleTimeout)))
                        .build(), null, null));

            final var clientListener = new CapturingListener();
            final var connectFuture = HTTPClient.connect(clientListener, bootstrapFactory.newBootstrap(),
                clientConfig, false);
            await("QUIC client connected").atMost(Duration.ofSeconds(5)).until(connectFuture::isDone);
            final var client = Futures.getDone(connectFuture);
            try {
                final var channel = clientListener.established.get(5, TimeUnit.SECONDS).channel();
                assertTrue(channel.closeFuture().await(5, TimeUnit.SECONDS), "Idle QUIC connection was not closed");
            } finally {
                client.shutdown().get(5, TimeUnit.SECONDS);
            }
        } finally {
            server.shutdown().get(5, TimeUnit.SECONDS);
        }
    }

    /** Captures the {@link HTTPTransportChannel} reported by a successful connect/listen, if any. */
    private static final class CapturingListener implements TransportChannelListener<HTTPTransportChannel> {
        private final CompletableFuture<HTTPTransportChannel> established = new CompletableFuture<>();

        @Override
        public void onTransportChannelEstablished(final HTTPTransportChannel channel) {
            established.complete(channel);
        }

        @Override
        public void onTransportChannelFailed(final Throwable cause) {
            established.completeExceptionally(cause);
        }
    }
}
