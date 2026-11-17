/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.transport.http;

import static java.util.Objects.requireNonNull;

import com.google.common.base.MoreObjects.ToStringHelper;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import org.eclipse.jdt.annotation.Nullable;

/** Shared request fixtures for HTTP/1.1 streaming tests. */
final class StreamingTestSupport {
    static final String CHUNKED_HEAD = """
        POST /upload HTTP/1.1\r
        Host: localhost\r
        Transfer-Encoding: chunked\r
        \r
        """;
    static final String LAST_CHUNK = "0\r\n\r\n";
    static final int CHUNK = 64 * 1024;
    static final int MEGABYTE = 1024 * 1024;
    // 104 MiB, i.e. comfortably more than 100 MB whichever way that is counted
    static final int LARGE_PAYLOAD = 104 * MEGABYTE;

    /** The request-phase work of a {@link PendingRequest}. */
    @FunctionalInterface
    interface BodyHandler {
        Response handle(@Nullable InputStream body) throws Exception;
    }

    static final class TestRequest extends PendingRequest<Object> {
        private final BodyHandler handler;
        private final Consumer<Runnable> dispatchCompletion;
        private final AtomicReference<AssertionError> consumerFailure;

        TestRequest(final BodyHandler handler, final Consumer<Runnable> dispatchCompletion,
                final AtomicReference<AssertionError> consumerFailure) {
            this.handler = requireNonNull(handler);
            this.dispatchCompletion = requireNonNull(dispatchCompletion);
            this.consumerFailure = requireNonNull(consumerFailure);
        }

        @Override
        @SuppressWarnings("checkstyle:illegalCatch")
        public void execute(final PendingRequestListener listener, final @Nullable InputStream body) {
            final Response response;
            try {
                try {
                    response = handler.handle(body);
                } finally {
                    closeAggregated(body);
                }
            } catch (AssertionError e) {
                consumerFailure.compareAndSet(null, e);
                final var failure = new IllegalStateException("Request consumer assertion failed", e);
                dispatchCompletion.accept(() -> listener.requestFailed(this, failure));
                return;
            } catch (Exception e) {
                dispatchCompletion.accept(() -> listener.requestFailed(this, e));
                return;
            }
            dispatchCompletion.accept(() -> listener.requestComplete(this, response));
        }

        @Override
        protected ToStringHelper addToStringAttributes(final ToStringHelper helper) {
            return helper;
        }
    }

    private StreamingTestSupport() {
    }

    static void assertNoConsumerFailure(final AtomicReference<AssertionError> failure) {
        final var error = failure.get();
        if (error != null) {
            throw error;
        }
    }

    static Response digest(final @Nullable InputStream body) throws IOException {
        final var crc = new CRC32();
        var count = 0L;
        if (body != null) {
            final var bytes = new byte[8192];
            int read;
            while ((read = body.read(bytes)) != -1) {
                crc.update(bytes, 0, read);
                count += read;
            }
        }
        return digestResponse(count, crc);
    }

    static Response digestResponse(final long count, final CRC32 crc) {
        return ByteBufResponse.ok(Unpooled.copiedBuffer(digestText(count, crc), StandardCharsets.US_ASCII));
    }

    static String digestText(final String content) {
        final var crc = new CRC32();
        crc.update(content.getBytes(StandardCharsets.US_ASCII));
        return digestText(content.length(), crc);
    }

    static String digestText(final long count, final CRC32 crc) {
        return "bytes=%d crc=%x".formatted(count, crc.getValue());
    }

    /**
     * Close an aggregated body to release its buffer.
     *
     * <p>The transport releases any unread content from a streamed body.
     */
    private static void closeAggregated(final @Nullable InputStream body) {
        if (body != null && !(body instanceof RequestBodyInputStream)) {
            try {
                body.close();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }
    }
}
