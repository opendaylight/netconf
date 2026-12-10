/*
 * Copyright (c) 2014 Cisco Systems, Inc. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.TooLongFrameException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opendaylight.netconf.api.NamespaceURN;
import org.opendaylight.netconf.api.messages.NetconfMessage;
import org.opendaylight.netconf.codec.ChunkedFrameDecoder;

class DeserializerExceptionHandlerTest {
    // 1 GiB, two chunks of this size are one byte over Integer.MAX_VALUE
    private static final int LARGE_CHUNK_SIZE = 1024 * 1024 * 1024;

    private DeserializerExceptionHandler handler;
    private ChannelFuture channelFuture;
    private ChannelHandlerContext context;
    private Channel channel;

    @BeforeEach
    void setUp() {
        handler = new DeserializerExceptionHandler();
        context = mock(ChannelHandlerContext.class);
        channel = mock(Channel.class);
        doReturn(channel).when(context).channel();
        channelFuture = mock(ChannelFuture.class);
        doReturn(channelFuture).when(channelFuture).addListener(any());
        doReturn(channelFuture).when(channel).writeAndFlush(any());
    }

    @Test
    void testExceptionCaught() {
        handler.exceptionCaught(context, new Exception());
        verify(context, times(1)).channel();
        verify(channel).writeAndFlush(any(NetconfMessage.class));
    }

    /**
     * RFC 6242 section 4.2: after a chunked framing error the session MUST be closed.
     *
     * <p>The peer receives the rpc-error reply first, then the channel is closed.
     */
    @Test
    void testFramingErrorSendsReplyAndClosesChannel() {
        final var embeddedChannel = new EmbeddedChannel(new ChunkedFrameDecoder(4096), handler);
        try {
            // bad first header byte, '\n' expected
            embeddedChannel.writeInbound(Unpooled.copiedBuffer("X".getBytes(StandardCharsets.UTF_8)));

            assertMalformedMessageReply(embeddedChannel);
            assertFalse(embeddedChannel.isOpen(), "channel must be closed after a chunked framing error");
        } finally {
            embeddedChannel.close();
        }
    }

    /**
     * The channel must not be closed before the rpc-error reply is written.
     *
     * <p>Over SSH the reply is sent some time after it is written to the channel. Closing the channel before it is
     * sent would drop it.
     */
    @Test
    void testFramingErrorClosesChannelOnlyAfterReplyIsWritten() {
        final var heldWrite = new WriteHoldingHandler();
        final var embeddedChannel = new EmbeddedChannel(heldWrite, new ChunkedFrameDecoder(4096), handler);
        try {
            // bad first header byte, '\n' expected
            embeddedChannel.writeInbound(Unpooled.copiedBuffer("X".getBytes(StandardCharsets.UTF_8)));

            assertInstanceOf(NetconfMessage.class, heldWrite.heldMsg);
            assertTrue(embeddedChannel.isOpen(), "channel must stay open until the error reply is written");

            heldWrite.heldPromise.setSuccess();
            assertFalse(embeddedChannel.isOpen(), "channel must be closed after the error reply is written");
        } finally {
            embeddedChannel.close();
        }
    }

    /**
     * The channel is closed even if the rpc-error reply is never written.
     *
     * <p>Over SSH the future returned by writeAndFlush() does not complete while the peer does not read.
     */
    @Test
    void testFramingErrorClosesChannelWhenReplyIsNotWritten() {
        final var heldWrite = new WriteHoldingHandler();
        final var embeddedChannel = new EmbeddedChannel(heldWrite, new ChunkedFrameDecoder(4096), handler);
        try {
            // bad first header byte, '\n' expected
            embeddedChannel.writeInbound(Unpooled.copiedBuffer("X".getBytes(StandardCharsets.UTF_8)));

            assertInstanceOf(NetconfMessage.class, heldWrite.heldMsg);
            embeddedChannel.advanceTimeBy(DeserializerExceptionHandler.CLOSE_TIMEOUT_SECONDS - 1, TimeUnit.SECONDS);
            embeddedChannel.runScheduledPendingTasks();
            assertTrue(embeddedChannel.isOpen(), "channel must stay open while waiting for the error reply");

            embeddedChannel.advanceTimeBy(1, TimeUnit.SECONDS);
            embeddedChannel.runScheduledPendingTasks();
            assertFalse(embeddedChannel.isOpen(), "channel must be closed when the error reply is not written");
        } finally {
            embeddedChannel.close();
        }
    }

    /**
     * A message larger than {@link Integer#MAX_VALUE} bytes must get a rpc-error reply, and the session must be closed.
     *
     * <p>The real {@link ChunkedFrameDecoder} runs in front of the handler. The decoder only reports the error as a
     * {@link TooLongFrameException} and leaves the channel open. This test checks that the handler then closes the
     * session, as RFC 6242 section 4.2 requires.
     *
     * <p>Write two chunks of 1 GiB each, which are together one byte over {@link Integer#MAX_VALUE}.
     */
    @Test
    void testMessageOverMaximumBufferSizeClosesChannel() {
        final var decoder = new ChunkedFrameDecoder(LARGE_CHUNK_SIZE);
        // By default, the decoder merges an input made of several buffers into one new buffer. Use COMPOSITE_CUMULATOR
        // instead, which keeps the buffers as they are.
        decoder.setCumulator(ByteToMessageDecoder.COMPOSITE_CUMULATOR);
        final var sharedPart = Unpooled.wrappedBuffer(new byte[1024 * 1024]);
        final var embeddedChannel = new EmbeddedChannel(decoder, handler);
        try {
            embeddedChannel.writeInbound(largeChunk(sharedPart));
            assertTrue(embeddedChannel.isOpen(), "channel must stay open after the first chunk");

            embeddedChannel.writeInbound(largeChunk(sharedPart));
            assertMalformedMessageReply(embeddedChannel);
            assertFalse(embeddedChannel.isOpen(), "channel must be closed after a message too large for one buffer");
        } finally {
            embeddedChannel.close();
            sharedPart.release();
        }
    }

    /**
     * Any other error is answered with an rpc-error reply and the session stays open.
     */
    @Test
    void testOtherErrorSendsReplyAndKeepsChannelOpen() {
        final var embeddedChannel = new EmbeddedChannel(handler);
        try {
            embeddedChannel.pipeline().fireExceptionCaught(new IllegalStateException("Malformed XML"));

            assertMalformedMessageReply(embeddedChannel);
            assertTrue(embeddedChannel.isOpen(), "channel must stay open after an error other than a framing error");
        } finally {
            embeddedChannel.close();
        }
    }

    private static void assertMalformedMessageReply(final EmbeddedChannel embeddedChannel) {
        final var reply = assertInstanceOf(NetconfMessage.class, embeddedChannel.readOutbound());
        final var errorTags = reply.getDocument().getElementsByTagNameNS(NamespaceURN.BASE, "error-tag");
        assertEquals(1, errorTags.getLength());
        assertEquals("malformed-message", errorTags.item(0).getTextContent());
    }

    /**
     * Holds back a write instead of passing it on, so that a test decides when the write completes.
     */
    private static final class WriteHoldingHandler extends ChannelOutboundHandlerAdapter {
        private Object heldMsg;
        private ChannelPromise heldPromise;

        @Override
        public void write(final ChannelHandlerContext ctx, final Object msg, final ChannelPromise promise) {
            heldMsg = msg;
            heldPromise = promise;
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
        // empty array with one slot for the header and one slot for each data part
        final var parts = new ByteBuf[1 + LARGE_CHUNK_SIZE / sharedPart.capacity()];
        // chunk header, which tells the decoder how many data bytes follow
        parts[0] = Unpooled.copiedBuffer("\n#" + LARGE_CHUNK_SIZE + "\n", StandardCharsets.UTF_8);
        for (var i = 1; i < parts.length; i++) {
            // Each part is a reference to sharedPart, not a copy. Its data takes no more heap.
            parts[i] = sharedPart.retainedDuplicate();
        }
        // The maximum number of components is parts.length. The composite then does not merge the parts into one copy.
        return new CompositeByteBuf(UnpooledByteBufAllocator.DEFAULT, false, parts.length, parts) {
            @Override
            public ByteBuf readBytes(final int length) {
                // The result is a reference to the same data, not a copy. Reading a chunk then takes no more heap.
                return readRetainedSlice(length);
            }
        };
    }
}
