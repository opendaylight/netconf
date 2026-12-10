/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.transport.http;

import static java.util.Objects.requireNonNull;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.codec.http2.Http2StreamChannel;
import java.nio.channels.ClosedChannelException;
import java.nio.charset.StandardCharsets;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.netconf.transport.http.EventStreamService.StartCallback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A pipeline handler driving a single SSE stream's start-then-stream-or-fail state machine. Used by
 * {@link ClientHttp2SseService}, whose per-request child channels each carry exactly one such handler for the
 * lifetime of that channel.
 */
final class SseStreamHandler extends SimpleChannelInboundHandler<HttpObject> {
    private static final Logger LOG = LoggerFactory.getLogger(SseStreamHandler.class);

    private final @NonNull String requestUri;
    private final @NonNull StartCallback callback;
    private final @NonNull EventStreamListener listener;

    // FIXME: these are inter-related and undergo a lifecycle: encapsulate into state objects
    // flag used to ensure that onStreamStarted/onStartFailure is called only once
    private boolean startCallbackFired;
    // flag to check if we already have a running stream to decide how to deal with incoming data
    private boolean streamStarted;
    private @Nullable HttpResponseStatus errorStatus;
    private @Nullable StringBuilder errorBody;

    @NonNullByDefault
    SseStreamHandler(final String requestUri, final StartCallback callback,
            final EventStreamListener listener) {
        this.requestUri = requireNonNull(requestUri);
        this.callback = requireNonNull(callback);
        this.listener = requireNonNull(listener);
    }

    @Override
    protected void channelRead0(final ChannelHandlerContext ctx, final HttpObject msg) {
        switch (msg) {
            case HttpContent content -> channelRead0(ctx, content);
            case HttpResponse response -> channelRead0(ctx, response);
            default -> {
                // FIXME: enumerate other possibilities and reject-by-default
                // no-op
            }
        }
    }

    private void channelRead0(final ChannelHandlerContext ctx, final HttpResponse response) {
        if (startCallbackFired) {
            return;
        }

        final var status = response.status();
        if (status.code() != HttpResponseStatus.OK.code()) {
            LOG.debug("SSE stream rejected with status {}. Awaiting error body.", status);
            errorStatus = status;
            return;
        }

        final var channel = (Http2StreamChannel) ctx.channel();
        LOG.debug("SSE stream successfully established on child channel {}", channel.id());
        startCallbackFired = true;
        streamStarted = true;
        listener.onStreamStart();
        callback.onStreamStarted(ctx::close);
    }

    private void channelRead0(final ChannelHandlerContext ctx, final HttpContent content) {
        if (streamStarted) {
            SseUtils.processChunks(content.content(), listener);
            if (content instanceof LastHttpContent) {
                listener.onStreamEnd();
                streamStarted = false;
                ctx.close();
            }
            return;
        }
        if (errorStatus != null) {
            var sb = errorBody;
            if (sb == null) {
                errorBody = sb = new StringBuilder();
            }

            // Buffer the error response
            sb.append(content.content().toString(StandardCharsets.UTF_8));
            if (content instanceof LastHttpContent) {
                final var body = sb.toString();
                errorBody = null;

                LOG.warn("SSE stream to {} rejected. Status: {}, Body: {}", requestUri, errorStatus, body);
                startCallbackFired = true;
                callback.onStartFailure(new IllegalStateException("Status: %s, Body: %s".formatted(errorStatus, body)));
                ctx.close();
            }
        }
    }

    @Override
    public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
        if (!startCallbackFired) {
            startCallbackFired = true;
            callback.onStartFailure(cause);
        } else {
            LOG.error("SSE stream error on {}", requestUri, cause);
        }
        ctx.close();
    }

    @Override
    public void channelInactive(final ChannelHandlerContext ctx) {
        if (!startCallbackFired) {
            startCallbackFired = true;
            callback.onStartFailure(new ClosedChannelException());
        } else if (streamStarted) {
            listener.onStreamEnd();
            streamStarted = false;
        }
        ctx.fireChannelInactive();
    }
}
