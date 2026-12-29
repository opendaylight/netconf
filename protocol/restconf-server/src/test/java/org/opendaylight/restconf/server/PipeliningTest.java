/*
 * Copyright (c) 2025 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.opendaylight.restconf.server.TestUtils.buildRequest;

import io.netty.buffer.Unpooled;
import io.netty.channel.DefaultChannelPromise;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.concurrent.ImmediateEventExecutor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PipeliningTest extends AbstractRequestProcessorTest {

    @Test
    void testPipeliningQueue() {
        mockExecutor();
        final var request = buildRequest(HttpMethod.GET, DATA_PATH, TestUtils.TestEncoding.JSON, null);

        // Dispatch all requests manually
        manualRequestDispatch(request);
        manualRequestDispatch(request);
        manualRequestDispatch(request);

        // At this point, all requests are queued
        assertEquals(3, blockedRequestsSize());

        // Manually finish each request to simulate pipeline processing
        manualRequestFinish();
        assertEquals(2, blockedRequestsSize());
        manualRequestFinish();
        assertEquals(1, blockedRequestsSize());
        manualRequestFinish();
        assertEquals(0, blockedRequestsSize());
    }

    @Test
    void testChannelInactiveReleasesBlockedRequests() throws Exception {
        final var req1 = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, DATA_PATH,
            Unpooled.buffer(0));
        req1.headers().set(HttpHeaderNames.HOST, HOST);
        final var req2 = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, DATA_PATH,
            Unpooled.copiedBuffer("{\"a\":1}", StandardCharsets.UTF_8));
        req2.headers().set(HttpHeaderNames.HOST, HOST);
        final var req3 = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, DATA_PATH,
            Unpooled.copiedBuffer("{\"b\":2}", StandardCharsets.UTF_8));
        req3.headers().set(HttpHeaderNames.HOST, HOST);

        manualRequestDispatch(req1);
        manualRequestDispatch(req2);
        manualRequestDispatch(req3);

        assertEquals(3, blockedRequestsSize());
        assertEquals(1, req1.refCnt());
        assertEquals(2, req2.refCnt());
        assertEquals(2, req3.refCnt());

        session().channelInactive(ctx());

        assertEquals(0, blockedRequestsSize());
        assertEquals(0, req1.refCnt());
        assertEquals(0, req2.refCnt());
        assertEquals(0, req3.refCnt());
    }

    @Test
    void testFailedResponseReleasesBlockedRequests() {
        mockExecutor();
        doReturn(new DefaultChannelPromise(channel(), ImmediateEventExecutor.INSTANCE)
            .setFailure(new IOException("write failed")))
            .when(ctx()).writeAndFlush(any());

        final var req1 = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, DATA_PATH,
            Unpooled.buffer(0));
        req1.headers().set(HttpHeaderNames.HOST, HOST);
        final var req2 = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, DATA_PATH,
            Unpooled.copiedBuffer("{\"a\":1}", StandardCharsets.UTF_8));
        req2.headers().set(HttpHeaderNames.HOST, HOST);
        final var req3 = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, DATA_PATH,
            Unpooled.copiedBuffer("{\"b\":2}", StandardCharsets.UTF_8));
        req3.headers().set(HttpHeaderNames.HOST, HOST);

        manualRequestDispatch(req1);
        manualRequestDispatch(req2);
        manualRequestDispatch(req3);

        session().respond(ctx(), null, new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK));

        verify(ctx()).fireChannelRead(req1);
        verify(ctx()).close();
        assertEquals(0, blockedRequestsSize());
        assertEquals(0, req2.refCnt());
        assertEquals(0, req3.refCnt());
        // TailContext in a real Netty pipeline releases the fired head message
        req1.release();
        assertEquals(0, req1.refCnt());
    }
}
