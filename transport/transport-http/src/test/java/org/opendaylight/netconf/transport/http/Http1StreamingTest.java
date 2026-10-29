/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.transport.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.yangtools.yang.common.Uint32;

/**
 * Verifies that the HTTP/1.1 server starts processing a chunked request before the final chunk arrives.
 *
 * <p>The tests check that body bytes are readable as they arrive and that the dispatcher aggregates the next
 * fixed-length request on the same connection. They also check that unread buffers are released when processing
 * finishes early, the authentication handler rejects the request, the client disconnects, or the transport fails.
 */
@ExtendWith(MockitoExtension.class)
class Http1StreamingTest {
    @Mock
    private PendingRequest<?> pending;

    /**
     * Verifies that a chunked body is readable before the final chunk and that the next fixed-length request is
     * aggregated.
     */
    @Test
    void streamsBeforeLastContentThenAggregatesNextRequest() throws Exception {
        final var channel = new EmbeddedChannel(new Http1RequestDispatcher(1024));
        try {
            final var request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/");
            HttpUtil.setTransferEncodingChunked(request, true);
            assertTrue(channel.writeInbound(request));
            final var streaming = assertInstanceOf(StreamingHttpRequest.class, channel.readInbound());
            assertFalse(channel.writeInbound(new DefaultHttpContent(Unpooled.wrappedBuffer(new byte[]{42}))));
            assertEquals(42, streaming.body().read());
            assertFalse(channel.writeInbound(new DefaultLastHttpContent(Unpooled.wrappedBuffer(new byte[]{43}))));
            assertEquals(43, streaming.body().read());
            assertEquals(-1, streaming.body().read());
            streaming.release();

            final var next = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/");
            HttpUtil.setContentLength(next, 1);
            assertFalse(channel.writeInbound(next));
            assertTrue(channel.writeInbound(new DefaultLastHttpContent(Unpooled.wrappedBuffer(new byte[]{44}))));
            final var full = assertInstanceOf(FullHttpRequest.class, channel.readInbound());
            assertEquals(44, full.content().readByte());
            full.release();
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    /**
     * Verifies that the session executes a request before the final chunk and releases unread content when processing
     * ends.
     */
    @Test
    void sessionExecutesBeforeLastChunkAndClosesUnreadBody() throws Exception {
        final var started = new CompletableFuture<InputStream>();
        final var listener = new CompletableFuture<PendingRequestListener>();
        doAnswer(invocation -> {
            started.complete(invocation.getArgument(1));
            listener.complete(invocation.getArgument(0));
            return null;
        }).when(pending).execute(any(PendingRequestListener.class), any(InputStream.class));
        final var session = session(pending);
        final var channel = new EmbeddedChannel(new Http1RequestDispatcher(1024), session);
        try {
            channel.writeInbound(request());
            final var body = started.get(5, TimeUnit.SECONDS);
            assertInstanceOf(RequestBodyInputStream.class, body);
            final var content = Unpooled.buffer().writeByte(42);
            channel.writeInbound(new DefaultHttpContent(content));
            assertEquals(42, body.read());
            final var unread = Unpooled.buffer().writeByte(43);
            channel.writeInbound(new DefaultHttpContent(unread));
            listener.get(5, TimeUnit.SECONDS).requestComplete(pending, EmptyResponse.NO_CONTENT);
            assertEquals(0, unread.refCnt());
            assertThrows(IOException.class, body::read);
            final var late = Unpooled.buffer().writeByte(44);
            channel.writeInbound(new DefaultLastHttpContent(late));
            assertEquals(0, late.refCnt());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    /**
     * Verifies that any content arriving after the consumer completes is discarded.
     */
    @Test
    void completedRequestDiscardsRemainingBody() {
        final CompletedRequest completed = () -> EmptyResponse.NO_CONTENT;
        final var channel = new EmbeddedChannel(new Http1RequestDispatcher(1024), session(completed));
        try {
            channel.writeInbound(request());
            final var content = Unpooled.buffer().writeByte(42);
            channel.writeInbound(new DefaultLastHttpContent(content));
            assertEquals(0, content.refCnt());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    /**
     * Verifies that rejecting authentication or authorization releases the remaining body buffers.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void authenticationRejectionReleasesBody(final boolean forbidden) {
        final var auth = new AbstractBasicAuthHandler<String>() {
            @Override
            public String authenticate(final HttpRequest request) {
                return forbidden ? "user" : null;
            }

            @Override
            protected String authenticate(final String username, final String password) {
                return null;
            }

            @Override
            public boolean isAuthorized(final HttpRequest request, final String principal) {
                return false;
            }
        };
        final var channel = new EmbeddedChannel(new Http1RequestDispatcher(1024), auth);
        try {
            channel.writeInbound(request());
            final var response = assertInstanceOf(FullHttpResponse.class, channel.readOutbound());
            assertEquals(forbidden ? 403 : 401, response.status().code());
            response.release();
            final var content = Unpooled.buffer().writeByte(42);
            channel.writeInbound(new DefaultHttpContent(content));
            assertEquals(0, content.refCnt());
            final var last = Unpooled.buffer().writeByte(43);
            channel.writeInbound(new DefaultLastHttpContent(last));
            assertEquals(0, last.refCnt());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    /**
     * Verifies that disconnecting during a chunked upload cancels its incomplete body.
     */
    @Test
    void disconnectCancelsIncompleteBody() throws Exception {
        final var channel = new EmbeddedChannel(new Http1RequestDispatcher(1024));
        try {
            channel.writeInbound(request());
            final var request = assertInstanceOf(StreamingHttpRequest.class, channel.readInbound());
            try {
                final var content = Unpooled.buffer().writeByte(42);
                channel.writeInbound(new DefaultHttpContent(content));
                channel.close();
                assertEquals(0, content.refCnt());
                assertThrows(IOException.class, request.body()::read);
            } finally {
                request.release();
            }
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    /**
     * Verifies that a transport exception closes the channel and releases the queued body.
     */
    @Test
    void transportFailureClosesChannelAndReleasesBody() {
        final var channel = new EmbeddedChannel(new Http1RequestDispatcher(1024));
        try {
            channel.writeInbound(request());
            final var request = assertInstanceOf(StreamingHttpRequest.class, channel.readInbound());
            try {
                final var content = Unpooled.buffer().writeByte(42);
                channel.writeInbound(new DefaultHttpContent(content));
                channel.pipeline().fireExceptionCaught(new IOException("transport failed"));
                assertFalse(channel.isActive());
                assertEquals(0, content.refCnt());
                assertThrows(IOException.class, request.body()::read);
                assertThrows(IOException.class, channel::checkException);
            } finally {
                request.release();
            }
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static HttpRequest request() {
        final var request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/");
        request.headers().set(HttpHeaderNames.HOST, "localhost");
        HttpUtil.setTransferEncodingChunked(request, true);
        return request;
    }

    private static PipelinedHTTPServerSession session(final PreparedRequest prepared) {
        return new PipelinedHTTPServerSession(HTTPScheme.HTTP, Uint32.valueOf(1024)) {
            @Override
            protected PreparedRequest prepareRequest(final ImplementedMethod method, final URI uri,
                    final HttpHeaders headers) {
                return prepared;
            }
        };
    }
}
