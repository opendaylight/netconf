/*
 * Copyright (c) 2013 Cisco Systems, Inc. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.server;

import com.google.common.annotations.VisibleForTesting;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.TooLongFrameException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.opendaylight.netconf.api.DocumentedException;
import org.opendaylight.yangtools.yang.common.ErrorSeverity;
import org.opendaylight.yangtools.yang.common.ErrorTag;
import org.opendaylight.yangtools.yang.common.ErrorType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class DeserializerExceptionHandler extends ChannelInboundHandlerAdapter {
    // How long to wait for the error reply to be written before closing the session anyway
    @VisibleForTesting
    static final long CLOSE_TIMEOUT_SECONDS = 5;

    private static final Logger LOG = LoggerFactory.getLogger(DeserializerExceptionHandler.class);

    @Override
    public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
        LOG.warn("An exception occurred during message handling", cause);

        final String message = cause.getMessage();
        final var future = SendErrorExceptionUtil.sendErrorMessage(ctx.channel(), new DocumentedException(message,
            ErrorType.RPC, ErrorTag.MALFORMED_MESSAGE, ErrorSeverity.ERROR,
            message != null ? Map.of("cause", message) : Map.of()));

        // ChunkedFrameDecoder reports a framing error with one of these exceptions and leaves the channel open. RFC
        // 6242 section 4.2 requires the session to be closed after a framing error.
        if (cause instanceof CorruptedFrameException || cause instanceof TooLongFrameException) {
            // Close the session after the error reply is written, so that the peer receives it
            future.addListener(ChannelFutureListener.CLOSE);
            // If the error reply is not written within CLOSE_TIMEOUT_SECONDS, close the session anyway, so that it is
            // closed even for a peer that does not accept any more data.
            final var closeTask = ctx.executor().schedule(() -> ctx.channel().close(), CLOSE_TIMEOUT_SECONDS,
                TimeUnit.SECONDS);
            // After the error reply is written or fails, the listener above closes the session. Cancel the timeout.
            future.addListener(f -> closeTask.cancel(false));
        }
    }
}
