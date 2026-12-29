/*
 * Copyright (c) 2024 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server;

import static java.util.Objects.requireNonNull;

import com.google.common.annotations.VisibleForTesting;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.util.ReferenceCountUtil;
import java.net.SocketAddress;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.Deque;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.netconf.transport.http.HTTPScheme;
import org.opendaylight.netconf.transport.http.ImplementedMethod;
import org.opendaylight.netconf.transport.http.PipelinedHTTPServerSession;
import org.opendaylight.netconf.transport.http.PreparedRequest;
import org.opendaylight.restconf.server.api.TransportSession;
import org.opendaylight.restconf.server.spi.DefaultTransportSession;
import org.opendaylight.yangtools.yang.common.Uint32;

/**
 * HTTP/1.1 RESTCONF session, as defined in <a href="https://www.rfc-editor.org/rfc/rfc8650#section-3.1">RFC8650</a>.
 *
 * <p>It acts as glue between a Netty channel and a RESTCONF server and services one HTTP/1.1 logical connections.
 */
final class RestconfSession extends PipelinedHTTPServerSession {
    private final @NonNull DefaultTransportSession transportSession;
    private final @NonNull EndpointRoot root;
    // stores requests to be invoked in FIFO pipeline one after one
    private final @NonNull Deque<@NonNull FullHttpRequest> blockedRequests = new ArrayDeque<>();
    // tracks whether the head of blockedRequests has been passed to super.channelRead0()
    private boolean headDispatched;

    @NonNullByDefault
    RestconfSession(final HTTPScheme scheme, final SocketAddress remoteAddress, final EndpointRoot root,
            final Uint32 chunkSize) {
        super(scheme, chunkSize);
        this.root = requireNonNull(root);
        transportSession = new DefaultTransportSession(new HttpDescription(scheme, remoteAddress));
    }

    @Override
    public void handlerAdded(final ChannelHandlerContext ctx) {
        super.handlerAdded(ctx);
        final var authHandlerFactory = root.authHandlerFactory();
        ctx.pipeline().addBefore(ctx.name(), null, authHandlerFactory.create());
    }

    @Override
    public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) throws Exception {
        if (cause instanceof Http2Exception.StreamException) {
            return;
        }
        super.exceptionCaught(ctx, cause);
    }

    @Override
    public void channelInactive(final ChannelHandlerContext ctx) throws Exception {
        try {
            super.channelInactive(ctx);
        } finally {
            releaseBlockedRequests();
            transportSession.close();
        }
    }

    @Override
    protected void channelRead0(final ChannelHandlerContext ctx, final FullHttpRequest msg) {
        final var wasEmpty = blockedRequests.isEmpty();
        blockedRequests.offer(msg.retain());
        if (wasEmpty) {
            headDispatched = true;
            super.channelRead0(ctx, msg);
        }
    }

    @Override
    protected ChannelFuture respond(final ChannelHandlerContext ctx, final @Nullable Integer streamId,
            final HttpResponse response) {
        final var respond = super.respond(ctx, streamId, response);
        respond.addListener(future -> {
            ctx.executor().execute(() -> {
                // remove processed msg and push it up the channel
                if (!blockedRequests.isEmpty()) {
                    headDispatched = false;
                    ctx.fireChannelRead(blockedRequests.poll());
                }
                if (future.isSuccess()) {
                    if (!blockedRequests.isEmpty()) {
                        headDispatched = true;
                        super.channelRead0(ctx, blockedRequests.peek());
                    }
                } else {
                    releaseBlockedRequests();
                    ctx.close();
                }
            });
        });
        return respond;
    }

    /**
     * {@inheritDoc}
     *
     * <p>For purpose of pipelining, we need to know when previous request has
     * been finished, for that we override {@link #respond(ChannelHandlerContext, Integer, HttpResponse)},
     * which is not called in chunked response, so this method provides a way
     * to notify this session after request was finished.
     */
    @Override
    protected void notifyRequestFinished(final ChannelHandlerContext ctx) {
        ctx.executor().execute(() -> {
            // remove processed msg and push it up the channel
            if (!blockedRequests.isEmpty()) {
                headDispatched = false;
                ctx.fireChannelRead(blockedRequests.poll());
            }
            // start processing the next msg if exists
            if (!blockedRequests.isEmpty()) {
                headDispatched = true;
                super.channelRead0(ctx, blockedRequests.peek());
            }
        });
    }

    private void releaseBlockedRequests() {
        final var first = blockedRequests.poll();
        if (first != null) {
            final int decrement = headDispatched ? 1 : 2;
            headDispatched = false;
            ReferenceCountUtil.safeRelease(first, decrement);
        }
        while (!blockedRequests.isEmpty()) {
            ReferenceCountUtil.safeRelease(blockedRequests.poll(), 2);
        }
    }

    @Override
    protected PreparedRequest prepareRequest(final ImplementedMethod method, final URI targetUri,
            final HttpHeaders headers) {
        return root.prepare(transportSession, method, targetUri, headers);
    }

    @VisibleForTesting
    @NonNull TransportSession transportSession() {
        return transportSession;
    }

    @VisibleForTesting
    int blockedRequestsSize() {
        return blockedRequests.size();
    }
}
