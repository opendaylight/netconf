/*
 * Copyright (c) 2013 Cisco Systems, Inc. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.codec;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.TooLongFrameException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ChunkedFrameDecoderTest {
    private static final String EXPECTED_MESSAGE = """
        <rpc message-id="102"
             xmlns="urn:ietf:params:xml:ns:netconf:base:1.0">
          <close-session/>
        </rpc>""";

    private static final String CHUNKED_MESSAGE_ONE = "\n#101\n" + EXPECTED_MESSAGE + "\n##\n";
    private static final String INCOMPLETE_CHUNK = "\n#4\n<rpc";
    // Two LARGE_CHUNK_SIZE are together one byte over Integer.MAX_VALUE
    private static final int LARGE_CHUNK_SIZE = 1024 * 1024 * 1024;

    private final ChunkedFrameDecoder decoder = new ChunkedFrameDecoder(4096);
    // One heap arena and no thread caches, so the arena counts every buffer that is not released yet
    private final PooledByteBufAllocator alloc = new PooledByteBufAllocator(false, 1, 0, 8192, 11, 0, 0, false);

    @Test
    void testMultipleChunks() {
        final var output = new ArrayList<>();
        final var input = Unpooled.copiedBuffer("""

            #4
            <rpc
            #18
             message-id="102"

            #79
                 xmlns="urn:ietf:params:xml:ns:netconf:base:1.0">
              <close-session/>
            </rpc>
            ##
            """.getBytes(StandardCharsets.UTF_8));
        decoder.decode(null, input, output);
        assertChunk(output);
    }

    @Test
    void testOneChunks() {
        final var output = new ArrayList<>();
        final var input = Unpooled.copiedBuffer(CHUNKED_MESSAGE_ONE.getBytes(StandardCharsets.UTF_8));
        decoder.decode(null, input, output);
        assertChunk(output);
    }

    /**
     * Closing the channel must release the buffer the decoder holds for a partial message.
     *
     * <p>Write a partial NETCONF 1.1 message: header + complete DATA section, but no footer. Then close the channel.
     */
    @Test
    void testChannelCloseReleasesIncompleteChunk() {
        final var channel = new EmbeddedChannel(decoder);
        try {
            channel.writeInbound(incompleteChunk());
            assertEquals(0, channel.inboundMessages().size());
            assertEquals(1, activeBuffers(), "chunk must hold the DATA section before channel close");
        } finally {
            // EmbeddedChannel.close() calls runPendingTasks() before and after, so the full pipeline
            // teardown, including handlerRemoved / handlerRemoved0, runs synchronously.
            channel.close();
        }
        // Without ChunkedFrameDecoder overriding the handlerRemoved0() the buffer stays allocated
        assertEquals(0, activeBuffers(), "chunk must be released when channel closes");
    }

    /**
     * Closing the channel after a complete message must not fail.
     *
     * <p>The decoder has already passed the message on and holds no buffer. Releasing the buffer on close must not
     * release that message a second time.
     */
    @Test
    void testChannelCloseWithoutIncompleteChunk() {
        final var channel = new EmbeddedChannel(decoder);
        try {
            channel.writeInbound(Unpooled.copiedBuffer(CHUNKED_MESSAGE_ONE.getBytes(StandardCharsets.UTF_8)));
            assertChunk(new ArrayList<>(channel.inboundMessages()));
        } finally {
            channel.close();
        }
        assertDoesNotThrow(channel::checkException, "close without a held chunk must not fail");
    }

    /**
     * Removing the decoder from an open channel must release the buffer it holds for a partial message.
     *
     * <p>Write a partial NETCONF 1.1 message: header + complete DATA section, but no footer. Then remove the decoder
     * while the channel stays open.
     */
    @Test
    void testHandlerRemovalReleasesChunk() {
        final var channel = new EmbeddedChannel(decoder);
        try {
            channel.writeInbound(incompleteChunk());
            assertEquals(0, channel.inboundMessages().size());
            assertEquals(1, activeBuffers(), "chunk must hold the DATA section before the decoder is removed");

            channel.pipeline().remove(decoder);

            // The channel is still open, so only the removal can have released the chunk.
            assertTrue(channel.isOpen());
            assertEquals(0, activeBuffers(), "chunk must be released when the decoder is removed");
        } finally {
            channel.close();
        }
    }

    /**
     * Two-step write: first complete the DATA section (which allocates 'chunk'), then send a malformed footer byte that
     * causes decode() to throw CorruptedFrameException.
     *
     * <p>We check the allocated buffers after the exception but BEFORE channel.close() to prove that the try-catch
     * releases 'chunk' immediately, not merely deferring to teardown.
     */
    @Test
    void testMalformedFooterReleasesChunkImmediately() {
        final var channel = new EmbeddedChannel(decoder);
        try {
            // Step 1: header + complete data, state lands at FOOTER_ONE, chunk holds the DATA section.
            channel.writeInbound(incompleteChunk());
            assertEquals(1, activeBuffers(), "chunk must hold the DATA section before the malformed byte");

            // Step 2: '\n' advances FOOTER_ONE to FOOTER_TWO. 'X' fails checkHash and throws.
            final var ex = assertThrows(CorruptedFrameException.class,
                () -> channel.writeInbound(Unpooled.copiedBuffer("\nX".getBytes(StandardCharsets.UTF_8))));
            assertEquals("Malformed chunk footer encountered (byte 1)", ex.getMessage());

            // Assert BEFORE channel.close(). If we closed first, ChunkedFrameDecoder.handlerRemoved0() would release
            // chunk regardless of whether the try-catch is present, hiding the bug.
            assertEquals(0, activeBuffers(), "chunk must be released immediately when decode() throws");

            // Step 3: a valid message after the error is dropped. Its input buffer is read completely and released,
            // so it is not kept until the channel closes.
            assertFalse(channel.writeInbound(alloc.heapBuffer().writeBytes(
                CHUNKED_MESSAGE_ONE.getBytes(StandardCharsets.UTF_8))));
            assertEquals(0, activeBuffers(), "input after a framing error must be dropped, not kept");
        } finally {
            channel.close();
        }
    }

    /**
     * Two-step write: first complete the DATA section (which allocates 'chunk'), then send the header of a next chunk
     * whose size exceeds the maximum of 4096.
     *
     * <p>We check the allocated buffers after the exception but BEFORE channel.close() to prove that the try-catch
     * releases 'chunk' immediately, not merely deferring to teardown.
     */
    @Test
    void testOversizedNextChunkReleasesChunk() {
        final var channel = new EmbeddedChannel(decoder);
        try {
            // Step 1: header + complete data, state lands at FOOTER_ONE, chunk holds the DATA section.
            channel.writeInbound(incompleteChunk());
            assertEquals(1, activeBuffers(), "chunk must hold the DATA section before the oversized chunk header");

            // Step 2: "\n#5" starts the next chunk. Each '0' grows the size, and at 5000 checkChunkSize() throws.
            final var ex = assertThrows(TooLongFrameException.class,
                () -> channel.writeInbound(Unpooled.copiedBuffer("\n#5000\n".getBytes(StandardCharsets.UTF_8))));
            assertEquals("Chunk size 5000 exceeds maximum 4096", ex.getMessage());

            // Assert BEFORE channel.close(). If we closed first, ChunkedFrameDecoder.handlerRemoved0() would release
            // chunk regardless of whether the try-catch is present, hiding the bug.
            assertEquals(0, activeBuffers(), "chunk must be released when the chunk size is too large");
        } finally {
            channel.close();
        }
    }

    /**
     * A message larger than {@link Integer#MAX_VALUE} bytes must be reported as a {@link TooLongFrameException},
     * the buffer the decoder holds for it must be released, and the channel must stay open.
     *
     * <p>The decoder only reports the error. It must not close the channel itself, so that the handler of the error
     * can still send an rpc-error reply before the session is closed. That the session is then closed is checked by
     * the netconf-server tests.
     *
     * <p>Write two chunks of 1 GiB each, which are together one byte over {@link Integer#MAX_VALUE}.
     */
    @Test
    void testMessageOverMaximumBufferSizeReleasesChunk() {
        final var largeDecoder = new ChunkedFrameDecoder(LARGE_CHUNK_SIZE);
        // By default, the decoder merges an input made of several buffers into one new buffer. Use COMPOSITE_CUMULATOR
        // instead, which keeps the buffers as they are.
        largeDecoder.setCumulator(ByteToMessageDecoder.COMPOSITE_CUMULATOR);
        final var sharedPart = Unpooled.wrappedBuffer(new byte[1024 * 1024]);
        final var channel = new EmbeddedChannel(largeDecoder);
        try {
            channel.writeInbound(largeChunk(sharedPart));
            assertEquals(0, channel.inboundMessages().size());

            final var ex = assertThrows(TooLongFrameException.class,
                () -> channel.writeInbound(largeChunk(sharedPart)));
            assertEquals("Message size exceeds maximum 2147483647", ex.getMessage());
            assertTrue(channel.isOpen(), "the handler of the error must close the channel, not the decoder");
            // Only the reference of this test is left once the decoder has released both chunks
            assertEquals(1, sharedPart.refCnt(), "chunk must be released when the message is too large");
        } finally {
            channel.close();
            sharedPart.release();
        }
    }

    /**
     * RFC 6242 section 4.2: if the chunk-size or its value is invalid, or an error occurs while decoding, the peer
     * MUST terminate the NETCONF session by closing the SSH channel.
     *
     * <p>Each input fails at a different place in the chunked framing. The decoder reports a
     * {@link CorruptedFrameException} or a {@link TooLongFrameException} and leaves the channel open, so that the
     * handler of the error can send an error reply before it closes the channel. All further input is dropped, so no
     * message is decoded after the error and the error is reported only once.
     */
    @ParameterizedTest
    @MethodSource
    void testMalformedFrameDropsFurtherInput(final String malformed,
            final Class<? extends DecoderException> expectedException) {
        final var channel = new EmbeddedChannel(decoder);
        try {
            final var ex = assertThrows(expectedException,
                () -> channel.writeInbound(Unpooled.copiedBuffer(malformed.getBytes(StandardCharsets.UTF_8))));
            assertTrue(channel.isOpen(), "the handler of the error must close the channel, not the decoder");

            // A valid message after the error is dropped, not decoded
            assertFalse(channel.writeInbound(Unpooled.copiedBuffer(
                CHUNKED_MESSAGE_ONE.getBytes(StandardCharsets.UTF_8))));
            assertEquals(0, channel.inboundMessages().size());

            // Closing the channel decodes any bytes left in the input once more, which must not fail again
            channel.close();
            assertDoesNotThrow(channel::checkException, "the framing error must be reported only once");
        } finally {
            channel.close();
        }
    }

    private static List<Arguments> testMalformedFrameDropsFurtherInput() {
        return List.of(
            // Bad first header byte, '\n' expected
            Arguments.of("X", CorruptedFrameException.class),
            // Bad second header byte, '#' expected
            Arguments.of("\nX", CorruptedFrameException.class),
            // Bad first chunk-size digit, [1-9] expected
            Arguments.of("\n#0", CorruptedFrameException.class),
            // Bad next chunk-size digit, [0-9] or '\n' expected
            Arguments.of("\n#1X", CorruptedFrameException.class),
            // Chunk size over the maximum of 4096
            Arguments.of("\n#5000\n", TooLongFrameException.class),
            // Bad first footer byte, '\n' expected
            Arguments.of("\n#4\n<rpcX", CorruptedFrameException.class),
            // Bad second footer byte, '#' expected
            Arguments.of("\n#4\n<rpc\nX", CorruptedFrameException.class),
            // Bad third footer byte, not a digit, '#' or [1-9] expected
            Arguments.of("\n#4\n<rpc\n#X", CorruptedFrameException.class),
            // Bad third footer byte, zero digit, '#' or [1-9] expected
            Arguments.of("\n#4\n<rpc\n#0", CorruptedFrameException.class),
            // Bad last footer byte, '\n' expected
            Arguments.of("\n#4\n<rpc\n##X", CorruptedFrameException.class),
            // Bad first header byte followed by more bad bytes, which would fail again if decoded
            Arguments.of("X\nX", CorruptedFrameException.class));
    }

    /**
     * Return the partial message from {@link #INCOMPLETE_CHUNK}, allocated by {@link #alloc}.
     *
     * <p>The decoder reads the DATA section into a buffer from the same allocator, so {@link #activeBuffers()} counts
     * it. The input itself is released once it is read completely.
     *
     * @return partial message
     */
    private ByteBuf incompleteChunk() {
        return alloc.heapBuffer().writeBytes(INCOMPLETE_CHUNK.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * {@return the number of buffers from {@link #alloc} which are not released yet}
     */
    private long activeBuffers() {
        return alloc.metric().heapArenas().getFirst().numActiveAllocations();
    }

    private static void assertChunk(final List<Object> output) {
        assertEquals(1, output.size());
        final var chunk = assertInstanceOf(ByteBuf.class, output.getFirst());
        try {
            assertEquals(EXPECTED_MESSAGE, chunk.toString(StandardCharsets.UTF_8));
        } finally {
            chunk.release();
        }
    }

    /**
     * Return one chunk with its header, made of retained duplicates of the given shared part, so that a chunk of
     * 1 GiB does not use 1 GiB of memory.
     *
     * <p>The decoder reads the chunk data with {@link ByteBuf#readBytes(int)}, which normally copies it. This chunk
     * returns a slice of the same memory instead.
     *
     * @param sharedPart the memory all parts of the chunk share
     * @return the chunk
     */
    private static ByteBuf largeChunk(final ByteBuf sharedPart) {
        // Empty array with one slot for the header and one slot for each data part
        final var parts = new ByteBuf[1 + LARGE_CHUNK_SIZE / sharedPart.capacity()];
        // The chunk header, which tells the decoder how many data bytes follow
        parts[0] = Unpooled.copiedBuffer("\n#" + LARGE_CHUNK_SIZE + "\n", StandardCharsets.UTF_8);
        for (var i = 1; i < parts.length; i++) {
            // Store a reference to sharedPart, not a copy, so its data takes no more heap
            parts[i] = sharedPart.retainedDuplicate();
        }
        // The maximum number of components is parts.length, so the composite does not merge the parts into one copy
        return new CompositeByteBuf(UnpooledByteBufAllocator.DEFAULT, false, parts.length, parts) {
            @Override
            public ByteBuf readBytes(final int length) {
                // Return a reference to the same data instead of a copy, so reading a chunk takes no more heap
                return readRetainedSlice(length);
            }
        };
    }
}
