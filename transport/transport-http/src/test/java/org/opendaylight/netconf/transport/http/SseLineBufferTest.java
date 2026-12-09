/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.transport.http;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.TooLongFrameException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SseLineBufferTest {
    @Mock
    private EventStreamListener listener;

    private SseLineBuffer buffer;

    @BeforeEach
    void beforeEach() {
        buffer = new SseLineBuffer(listener);
    }

    @AfterEach
    void afterEach() {
        buffer.release();
    }

    @Test
    void lineSplitAcrossContents() {
        buffer.process(utf8("data: ab"), false);
        buffer.process(utf8("c\r\nevent: x\r\n"), false);

        verify(listener).onEventField("data", "abc");
        verify(listener).onEventField("event", "x");
    }

    /**
     * The first piece leaves an unterminated line of exactly {@link SseLineBuffer#MAX_LINE_LENGTH} bytes buffered. The
     * second piece adds one more byte to it before the line terminator, so the line is too long and processing throws.
     * Neither the oversized line nor any line after it, in the same or in a later piece, reaches the listener.
     */
    @Test
    void tooLongBufferedLineIgnoresLaterInput() {
        buffer.process(filled(SseLineBuffer.MAX_LINE_LENGTH), false);
        assertThrows(TooLongFrameException.class, () -> buffer.process(utf8("a\r\ndata: x\r\n"), false));
        buffer.process(utf8("data: y\r\n"), false);
        buffer.process(utf8("data: z\r\n"), true);

        verifyNoInteractions(listener);
    }

    /**
     * The unread tail of a rejected line must not be parsed as a field once the rest of it arrives.
     */
    @Test
    void tooLongTrailingLineIgnoresLaterInput() {
        assertThrows(TooLongFrameException.class,
            () -> buffer.process(filled(SseLineBuffer.MAX_LINE_LENGTH + 1), false));
        buffer.process(utf8("tail\r\ndata: y\r\n"), false);

        verifyNoInteractions(listener);
    }

    /**
     * Only the buffered line counts towards the limit, not the other lines of the last piece.
     */
    @Test
    void lastPieceWithManyLines() {
        buffer.process(utf8("data: a"), false);
        buffer.process(utf8("b\n" + "\n".repeat(SseLineBuffer.MAX_LINE_LENGTH) + "data: c\n"), true);

        verify(listener).onEventField("data", "ab");
        verify(listener).onEventField("data", "c");
    }

    /**
     * The line terminator does not count towards the limit.
     */
    @Test
    void lineOfMaximumLength() {
        final var valueLength = SseLineBuffer.MAX_LINE_LENGTH - "data: ".length();
        buffer.process(utf8("data: " + "x".repeat(valueLength)), false);
        buffer.process(utf8("\n"), false);

        verify(listener).onEventField(eq("data"), argThat(value -> value.length() == valueLength));
    }

    private static ByteBuf utf8(final String str) {
        return Unpooled.copiedBuffer(str, StandardCharsets.UTF_8);
    }

    // an unterminated line of 'x'
    private static ByteBuf filled(final int length) {
        final var bytes = new byte[length];
        Arrays.fill(bytes, (byte) 'x');
        return Unpooled.wrappedBuffer(bytes);
    }
}
