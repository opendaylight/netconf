/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.transport.http;

import static java.util.Objects.requireNonNull;

import com.google.common.annotations.VisibleForTesting;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.TooLongFrameException;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Feeds SSE stream content to an {@link EventStreamListener} line by line. Content is delivered as it arrives, so an
 * SSE line may be split across several pieces of it, so the last, not yet terminated line is carried over to the
 * next piece. Once a line exceeds {@link #MAX_LINE_LENGTH} the stream cannot be parsed reliably, so all later input is
 * ignored. Users must call {@link #release()} once the stream is done.
 */
final class SseLineBuffer {
    // maximum length of a single SSE line, in bytes. The server sends a whole notification as one line unless
    // fragmentation is configured, so this needs to be generous.
    @VisibleForTesting
    static final int MAX_LINE_LENGTH = 10 * 1024 * 1024;

    private final EventStreamListener listener;

    // bytes of the last, not yet terminated line, allocated only while such a line exists
    private @Nullable ByteBuf incompleteLine;
    // set once a line has exceeded MAX_LINE_LENGTH
    private boolean failed;

    @NonNullByDefault
    SseLineBuffer(final EventStreamListener listener) {
        this.listener = requireNonNull(listener);
    }

    /**
     * Process a piece of the stream's content, reporting every complete line to the listener.
     *
     * @param content the content
     * @param last {@code true} if this is the last piece of the stream, in which case any incomplete line is processed
     *             as well
     * @throws TooLongFrameException if a line exceeds {@link #MAX_LINE_LENGTH}, after which this and all later
     *         content is ignored
     */
    void process(final ByteBuf content, final boolean last) {
        if (failed) {
            return;
        }

        final var pending = incompleteLine;
        if (pending != null) {
            // complete the buffered line with the bytes up to and including the first line terminator. Without one
            // the line continues in the next piece, unless this is the last piece, whose end then ends the line.
            final var terminatorEnd = firstLineEnd(content);
            final var lineEnd = terminatorEnd != -1 || !last ? terminatorEnd : content.writerIndex();
            final var length = lineEnd == -1 ? content.readableBytes() : lineEnd - content.readerIndex();
            // the line terminator does not count towards the line length
            checkLineLength(pending.readableBytes() + length - (terminatorEnd == -1 ? 0 : 1));
            pending.writeBytes(content, length);
            if (lineEnd == -1) {
                return;
            }
            incompleteLine = null;
            try {
                SseUtils.processChunks(pending, listener);
            } finally {
                pending.release();
            }
        }

        // parse the complete lines straight from the content and buffer only the incomplete one after them
        final var readerIndex = content.readerIndex();
        final var linesEnd = last ? content.writerIndex() : lastLineEnd(content);
        if (linesEnd > readerIndex) {
            final var lines = content.readRetainedSlice(linesEnd - readerIndex);
            try {
                SseUtils.processChunks(lines, listener);
            } finally {
                lines.release();
            }
        }
        final var remaining = content.readableBytes();
        if (remaining > 0) {
            checkLineLength(remaining);
            // not readBytes(), its copy inherits the content's maxCapacity and so cannot grow with the rest of the line
            incompleteLine = content.alloc().buffer(remaining).writeBytes(content);
        }
    }

    /**
     * Release the incomplete line, if any.
     */
    void release() {
        final var pending = incompleteLine;
        if (pending != null) {
            incompleteLine = null;
            pending.release();
        }
    }

    // index just after the first line terminator in the readable bytes, -1 if there is none
    private static int firstLineEnd(final ByteBuf content) {
        final var from = content.readerIndex();
        final var to = content.writerIndex();
        final var lf = content.indexOf(from, to, (byte) '\n');
        final var cr = content.indexOf(from, to, (byte) '\r');
        final var end = lf == -1 ? cr : cr == -1 ? lf : Math.min(lf, cr);
        return end == -1 ? -1 : end + 1;
    }

    // index just after the last line terminator in the readable bytes, the reader index if there is none
    private static int lastLineEnd(final ByteBuf content) {
        final var from = content.readerIndex();
        final var to = content.writerIndex();
        // searching from writerIndex down to readerIndex finds the last line terminator
        final var end = Math.max(content.indexOf(to, from, (byte) '\n'), content.indexOf(to, from, (byte) '\r'));
        return end == -1 ? from : end + 1;
    }

    private void checkLineLength(final int length) {
        if (length > MAX_LINE_LENGTH) {
            failed = true;
            release();
            throw new TooLongFrameException("SSE line exceeds %s bytes".formatted(MAX_LINE_LENGTH));
        }
    }
}
