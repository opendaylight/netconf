/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.transport.http;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.handler.codec.http3.DefaultHttp3DataFrame;
import io.netty.handler.codec.http3.DefaultHttp3HeadersFrame;
import io.netty.handler.codec.http3.Http3;
import io.netty.handler.codec.http3.Http3DataFrame;
import io.netty.handler.codec.http3.Http3HeadersFrame;
import io.netty.handler.codec.http3.Http3RequestStreamInboundHandler;
import io.netty.handler.codec.http3.Http3ServerConnectionHandler;
import io.netty.handler.codec.quic.InsecureQuicTokenHandler;
import io.netty.handler.codec.quic.QuicChannel;
import io.netty.handler.codec.quic.QuicSslContextBuilder;
import io.netty.handler.codec.quic.QuicStreamChannel;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opendaylight.netconf.transport.api.TransportChannelListener;
import org.opendaylight.netconf.transport.tcp.BootstrapFactory;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.http.client.rev260717.http3.client.grouping.quic.under.http.quic.quic.QuicClientParametersBuilder;

/**
 * Tests {@link ClientHttp3SseService} against a plain Netty HTTP/3 server, which streams an SSE event every 20 ms.
 */
class ClientHttp3SseServiceTest {
    private final AtomicInteger serverEvents = new AtomicInteger();

    private EventLoopGroup serverGroup;
    private Channel serverChannel;
    private BootstrapFactory bootstrapFactory;
    private HTTPClient client;

    @BeforeEach
    void beforeEach() {
        serverGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        bootstrapFactory = new BootstrapFactory("ClientHttp3SseServiceTest", 0);
    }

    @AfterEach
    void afterEach() throws Exception {
        if (client != null) {
            client.shutdown().get(5, TimeUnit.SECONDS);
        }
        if (serverChannel != null) {
            serverChannel.close().sync();
        }
        serverGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        bootstrapFactory.close();
    }

    @Test
    void closeStopsServerStream() throws Exception {
        final var certData = TestUtils.generateX509CertData("RSA");
        startServer(certData);

        final var established = new CompletableFuture<HTTPTransportChannel>();
        client = HTTPClient.connect(new TransportChannelListener<HTTPTransportChannel>() {
            @Override
            public void onTransportChannelEstablished(final HTTPTransportChannel channel) {
                established.complete(channel);
            }

            @Override
            public void onTransportChannelFailed(final Throwable cause) {
                established.completeExceptionally(cause);
            }
        }, bootstrapFactory.newBootstrap(), new HttpClientStackConfiguration(ConfigUtils.clientTransportQuic(
            "127.0.0.1", ((InetSocketAddress) serverChannel.localAddress()).getPort(), certData.certificate(),
            new QuicClientParametersBuilder().build(), null, null)), false).get(5, TimeUnit.SECONDS);
        final var service = SseUtils.enableClientSse(established.get(5, TimeUnit.SECONDS));
        assertNotNull(service);

        final var control = new CompletableFuture<EventStreamService.StreamControl>();
        service.startEventStream("127.0.0.1", "/sse", new EventStreamListener() {
            @Override
            public void onStreamStart() {
                // not needed
            }

            @Override
            public void onEventField(final String fieldName, final String fieldValue) {
                // not needed
            }

            @Override
            public void onStreamEnd() {
                // not needed
            }
        }, new EventStreamService.StartCallback() {
            @Override
            public void onStreamStarted(final EventStreamService.StreamControl startedControl) {
                control.complete(startedControl);
            }

            @Override
            public void onStartFailure(final Throwable cause) {
                control.completeExceptionally(cause);
            }
        });

        await().atMost(Duration.ofSeconds(5)).until(() -> serverEvents.get() > 0);
        control.get(5, TimeUnit.SECONDS).close();

        // The request has already sent its FIN, so only STOP_SENDING tells the server to stop. After it no event gets
        // through, as Netty leaves the server's next write pending.
        final var lastSeen = new AtomicInteger(-1);
        await().during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(5))
            .until(() -> serverEvents.get() == lastSeen.getAndSet(serverEvents.get()));
    }

    private void startServer(final TestUtils.X509CertData certData) throws Exception {
        final var codec = Http3.newQuicServerCodecBuilder()
            .sslContext(QuicSslContextBuilder.forServer(certData.privateKey(), null, certData.certificate())
                .applicationProtocols(Http3.supportedApplicationProtocols())
                .build())
            .initialMaxData(1024 * 1024)
            .initialMaxStreamDataBidirectionalRemote(256 * 1024)
            .initialMaxStreamsBidirectional(100)
            .tokenHandler(InsecureQuicTokenHandler.INSTANCE)
            .handler(new ChannelInitializer<QuicChannel>() {
                @Override
                protected void initChannel(final QuicChannel ch) {
                    ch.pipeline().addLast(new Http3ServerConnectionHandler(
                        new ChannelInitializer<QuicStreamChannel>() {
                            @Override
                            protected void initChannel(final QuicStreamChannel stream) {
                                stream.pipeline().addLast(new SseServerHandler());
                            }
                        }));
                }
            })
            .build();
        serverChannel = new Bootstrap()
            .group(serverGroup)
            .channel(NioDatagramChannel.class)
            .handler(codec)
            .bind(InetAddress.getLoopbackAddress(), 0)
            .sync()
            .channel();
    }

    /**
     * Answers a request with 200 and then writes an SSE event every 20 ms, for as long as the writes succeed.
     */
    private final class SseServerHandler extends Http3RequestStreamInboundHandler {
        @Override
        protected void channelRead(final ChannelHandlerContext ctx, final Http3HeadersFrame frame) {
            final var headers = new DefaultHttp3HeadersFrame();
            headers.headers().status("200").set("content-type", "text/event-stream");
            ctx.writeAndFlush(headers);
            writeEvent(ctx);
        }

        @Override
        protected void channelRead(final ChannelHandlerContext ctx, final Http3DataFrame frame) {
            frame.release();
        }

        @Override
        protected void channelInputClosed(final ChannelHandlerContext ctx) {
            // the request has no body, events keep flowing after its FIN
        }

        private void writeEvent(final ChannelHandlerContext ctx) {
            ctx.writeAndFlush(new DefaultHttp3DataFrame(Unpooled.copiedBuffer("data: x\n\n", StandardCharsets.UTF_8)))
                .addListener(future -> {
                    if (future.isSuccess()) {
                        serverEvents.incrementAndGet();
                        ctx.executor().schedule(() -> writeEvent(ctx), 20, TimeUnit.MILLISECONDS);
                    }
                });
        }
    }
}
