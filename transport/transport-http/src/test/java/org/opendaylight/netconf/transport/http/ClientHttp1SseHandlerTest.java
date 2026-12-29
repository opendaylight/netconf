/*
 * Copyright (c) 2026 Niraj Bajpai and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.transport.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.ReferenceCounted;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.netconf.transport.http.EventStreamService.StartCallback;

@ExtendWith(MockitoExtension.class)
class ClientHttp1SseHandlerTest {
    @Mock
    private EventStreamListener listener;
    @Mock
    private StartCallback startCallback;

    private EmbeddedChannel channel;
    private ClientHttp1SseService service;

    @BeforeEach
    void beforeEach() {
        channel = new EmbeddedChannel(new HttpObjectAggregator(1024));
        service = new ClientHttp1SseService(channel);
        service.startEventStream("localhost", "/events", listener, startCallback);
        // Drain the outbound SSE request
        final Object outbound = channel.readOutbound();
        if (outbound instanceof ReferenceCounted rc) {
            rc.release();
        }
    }

    @AfterEach
    void afterEach() {
        channel.finishAndReleaseAll();
    }

    @Test
    void releasesEventContentAndLastContent() {
        final var okResponse = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
        okResponse.headers().set(HttpHeaderNames.CONTENT_TYPE, HttpHeaderValues.TEXT_EVENT_STREAM);
        channel.writeInbound(okResponse);

        verify(listener).onStreamStart();
        verify(startCallback).onStreamStarted(any());

        final var eventChunk = new DefaultHttpContent(
            Unpooled.copiedBuffer("data: hello\r\n\r\n", StandardCharsets.UTF_8));
        channel.writeInbound(eventChunk);
        assertEquals(0, eventChunk.refCnt());
        verify(listener).onEventField("data", "hello");

        final var lastChunk = new DefaultLastHttpContent(
            Unpooled.copiedBuffer("data: bye\r\n\r\n", StandardCharsets.UTF_8));
        channel.writeInbound(lastChunk);
        assertEquals(0, lastChunk.refCnt());
        verify(listener).onEventField("data", "bye");
        verify(listener).onStreamEnd();
    }

    @Test
    void releasesDeclinedFullHttpResponse() {
        final var declined = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.NOT_FOUND,
            Unpooled.copiedBuffer("Stream not found", StandardCharsets.UTF_8));
        channel.writeInbound(declined);

        assertEquals(0, declined.refCnt());
        verify(startCallback).onStartFailure(any(IllegalStateException.class));
    }

    @Test
    void releasesUnexpectedReferenceCountedMessage() {
        final var unexpected = Unpooled.copiedBuffer("unexpected", StandardCharsets.UTF_8);
        channel.writeInbound(unexpected);

        assertEquals(0, unexpected.refCnt());
    }
}
