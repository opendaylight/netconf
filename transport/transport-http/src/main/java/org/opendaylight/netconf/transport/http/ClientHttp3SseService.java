/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.transport.http;

import static io.netty.buffer.Unpooled.EMPTY_BUFFER;
import static org.opendaylight.netconf.transport.http.HTTPClient.getAuthFactory;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpContentDecompressor;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http3.Http3;
import io.netty.handler.codec.http3.Http3ErrorCode;
import io.netty.handler.codec.http3.Http3FrameToHttpObjectCodec;
import io.netty.handler.codec.quic.QuicChannel;
import io.netty.handler.codec.quic.QuicStreamChannel;
import io.netty.util.concurrent.FutureListener;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client side {@link EventStreamService} implementation for HTTP/3. Serves as entry point to start (request)
 * SSE stream from server using given connection.
 *
 * <p>Uses {@link Http3#newRequestStream(QuicChannel, ChannelHandler)} to open a dedicated QUIC stream per SSE
 * request, mirroring {@link ClientHttp2SseService}'s use of a {@code Http2StreamChannelBootstrap}.
 */
final class ClientHttp3SseService implements EventStreamService {
    private static final Logger LOG = LoggerFactory.getLogger(ClientHttp3SseService.class);

    @NonNullByDefault
    private final QuicChannel channel;

    @NonNullByDefault
    ClientHttp3SseService(final HTTPTransportChannel channel) {
        this.channel = (QuicChannel) channel.channel();
    }

    @Override
    public void startEventStream(final String host, final String requestUri, final EventStreamListener listener,
            final StartCallback callback) {
        if (!channel.isActive()) {
            callback.onStartFailure(new IllegalStateException("Connection is closed"));
            return;
        }

        // Http3.newRequestStream() requires a handler, so the pipeline is set up here rather than in the listener
        Http3.newRequestStream(channel, new ChannelInitializer<QuicStreamChannel>() {
            @Override
            protected void initChannel(final QuicStreamChannel ch) {
                final var pipeline = ch.pipeline()
                    .addLast(new CancelOnClose())
                    .addLast(new Http3FrameToHttpObjectCodec(false))
                    .addLast(new HttpContentDecompressor(0));
                final var authFactory = getAuthFactory(channel);
                if (authFactory != null) {
                    final var authProvider = authFactory.get();
                    if (authProvider != null) {
                        pipeline.addLast(authProvider);
                    }
                }
                pipeline.addLast(new SseStreamHandler(requestUri, callback, listener));
            }
        }).addListener((FutureListener<QuicStreamChannel>) sf -> {
            final var sfCause = sf.cause();
            if (sfCause != null) {
                callback.onStartFailure(sfCause);
                return;
            }

            final var ch = sf.getNow();
            final var request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, requestUri,
                EMPTY_BUFFER);
            // no :scheme here, Http3FrameToHttpObjectCodec always sets it to https
            request.headers()
                .set(HttpHeaderNames.HOST, host)
                .set(HttpHeaderNames.ACCEPT, HttpHeaderValues.TEXT_EVENT_STREAM);

            ch.writeAndFlush(request).addListener((ChannelFutureListener) wf -> {
                final var wfCause = wf.cause();
                if (wfCause != null) {
                    ch.pipeline().fireExceptionCaught(wfCause);
                } else {
                    LOG.debug("SSE request sent to {} on request stream {}", requestUri, ch);
                }
            });
        });
    }

    /**
     * Closing a request stream only sends a FIN, which the request has already sent, so the server would keep sending
     * events. This handler first sends STOP_SENDING with H3_REQUEST_CANCELLED, so the server stops sending them.
     */
    private static final class CancelOnClose extends ChannelOutboundHandlerAdapter {
        @Override
        public void close(final ChannelHandlerContext ctx, final ChannelPromise promise) {
            final var stream = (QuicStreamChannel) ctx.channel();
            if (stream.isActive() && !stream.isInputShutdown()) {
                stream.shutdownInput(Http3ErrorCode.H3_REQUEST_CANCELLED.code());
            }
            ctx.close(promise);
        }
    }
}
