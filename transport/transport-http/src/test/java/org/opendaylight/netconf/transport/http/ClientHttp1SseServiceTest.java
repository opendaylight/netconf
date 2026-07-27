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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ClientHttp1SseServiceTest {
    @Mock
    private EventStreamListener listener;
    @Mock
    private EventStreamService.StartCallback callback;

    private EmbeddedChannel channel;

    @BeforeEach
    void beforeEach() {
        channel = new EmbeddedChannel(new HttpObjectAggregator(1024));
        new ClientHttp1SseService(channel).startEventStream("localhost", "/streams/test", listener, callback);

        final var response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, HttpHeaderValues.TEXT_EVENT_STREAM);
        channel.writeInbound(response);
        verify(callback).onStreamStarted(any());
    }

    @AfterEach
    void afterEach() {
        channel.finishAndReleaseAll();
    }

    /**
     * An event larger than an HTTP/1 chunk arrives as several HttpContents, split in the middle of a line.
     */
    @Test
    void largeEventSplitIntoChunks() {
        final var value = "x".repeat(20000);
        final var bytes = ("event: big\r\ndata: " + value + "\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < bytes.length; i += 8192) {
            channel.writeInbound(new DefaultHttpContent(Unpooled.wrappedBuffer(
                Arrays.copyOfRange(bytes, i, Math.min(i + 8192, bytes.length)))));
        }
        channel.writeInbound(new DefaultLastHttpContent());

        final var inOrder = inOrder(listener);
        inOrder.verify(listener).onStreamStart();
        inOrder.verify(listener).onEventField("event", "big");
        inOrder.verify(listener).onEventField("data", value);
        inOrder.verify(listener).onStreamEnd();
    }

    @Test
    void contentReleased() {
        final var buf = Unpooled.copiedBuffer("data: x\r\n", StandardCharsets.UTF_8);
        channel.writeInbound(new DefaultHttpContent(buf));

        verify(listener).onEventField("data", "x");
        assertEquals(0, buf.refCnt());
    }

    @Test
    void tooLongLine() {
        channel.writeInbound(new DefaultHttpContent(
            Unpooled.wrappedBuffer(new byte[SseLineBuffer.MAX_LINE_LENGTH + 1])));

        assertFalse(channel.isOpen());
        verify(listener).onStreamEnd();
    }
}
