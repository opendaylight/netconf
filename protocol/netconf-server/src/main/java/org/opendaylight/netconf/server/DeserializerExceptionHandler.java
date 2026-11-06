/*
 * Copyright (c) 2013 Cisco Systems, Inc. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.server;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.opendaylight.netconf.api.DocumentedException;
import org.opendaylight.netconf.codec.ChunkedFramingException;
import org.opendaylight.yangtools.yang.common.ErrorSeverity;
import org.opendaylight.yangtools.yang.common.ErrorTag;
import org.opendaylight.yangtools.yang.common.ErrorType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class DeserializerExceptionHandler extends ChannelInboundHandlerAdapter {
    private static final Logger LOG = LoggerFactory.getLogger(DeserializerExceptionHandler.class);
    // How long to wait for the error reply to be written before closing the session anyway
    private static final long CLOSE_TIMEOUT_SECONDS = 5;

    @Override
    public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
        LOG.warn("An exception occurred during message handling", cause);

        final String message = cause.getMessage();
        final var future = SendErrorExceptionUtil.sendErrorMessage(ctx.channel(), new DocumentedException(message,
            ErrorType.RPC, ErrorTag.MALFORMED_MESSAGE, ErrorSeverity.ERROR,
            message != null ? Map.of("cause", message) : Map.of()));

        if (cause instanceof ChunkedFramingException) {
            // A framing error closes the session. See {@link ChunkedFramingException}. Close it once the error reply is
            // written, so that the peer receives it.
            future.addListener(ChannelFutureListener.CLOSE);
            // If the error reply is not written within CLOSE_TIMEOUT_SECONDS, close the session anyway, so that it is
            // closed even for a peer that does not accept any more data.
            ctx.executor().schedule(() -> ctx.close(), CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }
}
