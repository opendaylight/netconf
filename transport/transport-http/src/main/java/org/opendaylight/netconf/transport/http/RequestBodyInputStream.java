/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.transport.http;

import static java.util.Objects.requireNonNull;

import io.netty.buffer.ByteBuf;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * An HTTP request body delivered incrementally by a single producer and read by a single consumer.
 *
 * <p>The channel handler creates this stream when it accepts the request head and submits it to
 * {@link PendingRequest#execute(PendingRequestListener, InputStream)} on the request executor. On the event loop it
 * calls {@link #append(ByteBuf)} for each content buffer (including any bytes in the last content), then
 * {@link #complete()} for the last content, or {@link #fail(Throwable)} on a transport error. Reads may wait for
 * content. Producer methods never wait for the consumer to read.
 *
 * <p>The handler must enforce a total request body size limit. This stream does not bound queued content or expose
 * queued-byte accounting or drain notifications for backpressure. If the producer outpaces the consumer, queued content
 * can grow to the total request body size limit. Incremental delivery alone does not guarantee lower peak memory usage
 * than aggregation. Transport read backpressure using {@code autoRead} and {@code read()} is tracked in
 * <a href="https://lf-opendaylight.atlassian.net/browse/NETCONF-1704">NETCONF-1704</a>.
 *
 * <p>The handler must release its incoming content references as usual. This stream retains its own slices and
 * releases them as they are consumed or discarded. The request executor closes the stream when processing signals
 * completion or failure, and cancels tracked streams on shutdown. The handler must close or cancel the stream if
 * the request cannot be submitted. Closing also wakes a waiting reader. Interrupting a waiting reader aborts the
 * stream and restores the reader's interrupt status. An interrupt while waiting also discards unread bytes if
 * producer completion races with the interrupt.
 */
@NonNullByDefault
final class RequestBodyInputStream extends InputStream {
    /**
     * Lifecycle decisions only.
     *
     * <p>The stream owns the queue and invokes all state methods with its lock held.
     */
    private sealed interface State permits NormalState, Failed, Interrupted {
        boolean acceptsContent() throws IOException;

        /**
         * Determine whether a read should wait for more content when the queue is empty.
         *
         * @return {@code true} to wait for more content or {@code false} to return EOF
         * @throws IOException if reads are no longer permitted
         */
        boolean awaitMore() throws IOException;

        default boolean retainsContent() {
            return false;
        }

        default State complete() {
            return this;
        }

        default State fail(final Throwable cause) {
            return this;
        }

        default State cancel() {
            return this;
        }

        default State close() {
            return this;
        }

        default State interrupt(final InterruptedException cause) {
            return this;
        }
    }

    /**
     * States without a failure cause.
     *
     * <p>Completion preserves unread bytes. Closing discards them. An early consumer close enters DISCARDING until
     * producer completion establishes the boundary after which appends are errors.
     */
    private enum NormalState implements State {
        OPEN,
        COMPLETED,
        DISCARDING,
        CLOSED;

        @Override
        public boolean acceptsContent() {
            return switch (this) {
                case OPEN -> true;
                case DISCARDING -> false;
                case COMPLETED, CLOSED -> throw new IllegalStateException("Request body already completed");
            };
        }

        @Override
        public boolean awaitMore() throws IOException {
            return switch (this) {
                case OPEN -> true;
                case COMPLETED -> false;
                case DISCARDING, CLOSED -> throw new IOException("Request body closed");
            };
        }

        @Override
        public boolean retainsContent() {
            return this == OPEN || this == COMPLETED;
        }

        @Override
        public State complete() {
            return switch (this) {
                case OPEN -> COMPLETED;
                case DISCARDING -> CLOSED;
                case COMPLETED, CLOSED -> this;
            };
        }

        @Override
        public State fail(final Throwable cause) {
            return this == OPEN ? new Failed("Request body failed", cause) : this;
        }

        @Override
        public State cancel() {
            return retainsContent()
                ? new Failed("Request body cancelled", new CancellationException("Request cancelled")) : this;
        }

        @Override
        public State close() {
            return switch (this) {
                case OPEN -> DISCARDING;
                case COMPLETED -> CLOSED;
                case DISCARDING, CLOSED -> this;
            };
        }

        @Override
        public State interrupt(final InterruptedException cause) {
            return retainsContent() ? new Interrupted(cause) : this;
        }
    }

    /**
     * Retain the original cause, creating a fresh exception for each operation.
     *
     * <p>Later terminal signals are ignored.
     */
    private record Failed(String message, Throwable cause) implements State {
        Failed {
            requireNonNull(message);
            requireNonNull(cause);
        }

        @Override
        public boolean acceptsContent() throws IOException {
            throw new IOException(message, cause);
        }

        @Override
        public boolean awaitMore() throws IOException {
            throw new IOException(message, cause);
        }
    }

    private record Interrupted(InterruptedException cause) implements State {
        Interrupted {
            requireNonNull(cause);
        }

        @Override
        public boolean acceptsContent() throws IOException {
            throw exception();
        }

        @Override
        public boolean awaitMore() throws IOException {
            throw exception();
        }

        private InterruptedIOException exception() {
            final var exception = new InterruptedIOException("Interrupted waiting for request body");
            exception.initCause(cause);
            return exception;
        }
    }

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    // All mutable state, including the buffers' reader indices, is protected by lock.
    private final ArrayDeque<ByteBuf> buffers = new ArrayDeque<>();

    private State state = NormalState.OPEN;

    /**
     * Append the readable portion of a buffer without changing its indices.
     *
     * <p>The caller keeps ownership of its reference and must not modify the appended bytes until consumed. Empty
     * buffers are accepted without retaining them.
     *
     * @param buffer incoming content
     * @return {@code true} if accepted or {@code false} if the consumer closed the stream before producer completion.
     *         When this method returns {@code false}, it retains no reference and the caller must discard the content.
     * @throws IOException if the stream has failed or been cancelled. No reference is retained.
     * @throws IllegalStateException if the producer has completed. No reference is retained.
     */
    public boolean append(final ByteBuf buffer) throws IOException {
        requireNonNull(buffer);
        lock.lock();
        try {
            if (!state.acceptsContent()) {
                return false;
            }
            if (buffer.isReadable()) {
                buffers.addLast(buffer.retainedSlice());
                changed.signalAll();
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Signal normal completion.
     *
     * <p>Queued bytes remain readable, followed by EOF. Repeated terminal signals are ignored.
     */
    public void complete() {
        lock.lock();
        try {
            transitionTo(state.complete());
        } finally {
            lock.unlock();
        }
    }

    /**
     * Fail the request, discarding queued bytes and waking the reader with an {@link IOException} carrying the cause.
     *
     * <p>Repeated terminal signals, including failure after normal completion, are ignored.
     *
     * @param cause request failure
     */
    public void fail(final Throwable cause) {
        requireNonNull(cause);
        lock.lock();
        try {
            transitionTo(state.fail(cause));
        } finally {
            lock.unlock();
        }
    }

    /**
     * Cancel consumption, discarding queued bytes and waking the reader.
     *
     * <p>Cancellation may also discard a completed body's unread bytes. An earlier failure or cancellation is
     * preserved.
     */
    public void cancel() {
        lock.lock();
        try {
            transitionTo(state.cancel());
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int read() throws IOException {
        lock.lock();
        try {
            if (awaitEof()) {
                return -1;
            }
            final var buffer = buffers.getFirst();
            final var result = buffer.readUnsignedByte();
            releaseIfConsumed(buffer);
            return result;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int read(final byte[] bytes, final int offset, final int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, bytes.length);
        if (length == 0) {
            return 0;
        }
        lock.lock();
        try {
            if (awaitEof()) {
                return -1;
            }
            var copied = 0;
            do {
                final var buffer = buffers.getFirst();
                final var count = Math.min(length - copied, buffer.readableBytes());
                buffer.readBytes(bytes, offset + copied, count);
                copied += count;
                releaseIfConsumed(buffer);
            } while (copied < length && !buffers.isEmpty());
            // Return the available bytes without waiting to fill the caller's entire buffer.
            return copied;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int available() throws IOException {
        lock.lock();
        try {
            // Validate the state without waiting for more content.
            state.awaitMore();
            var available = 0L;
            for (var buffer : buffers) {
                available += buffer.readableBytes();
                if (available >= Integer.MAX_VALUE) {
                    return Integer.MAX_VALUE;
                }
            }
            return (int) available;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        lock.lock();
        try {
            transitionTo(state.close());
        } finally {
            lock.unlock();
        }
    }

    private boolean awaitEof() throws IOException {
        while (true) {
            final var awaitMore = state.awaitMore();
            if (!buffers.isEmpty()) {
                return false;
            }
            if (!awaitMore) {
                return true;
            }
            try {
                changed.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                // Preserve a racing failure. Interruption can still discard data after normal completion.
                transitionTo(state.interrupt(e));
            }
        }
    }

    private void releaseIfConsumed(final ByteBuf buffer) {
        if (!buffer.isReadable()) {
            buffers.removeFirst().release();
        }
    }

    private void transitionTo(final State next) {
        if (state == next) {
            return;
        }
        state = next;
        if (!next.retainsContent()) {
            ByteBuf buffer;
            while ((buffer = buffers.pollFirst()) != null) {
                buffer.release();
            }
        }
        changed.signalAll();
    }
}
