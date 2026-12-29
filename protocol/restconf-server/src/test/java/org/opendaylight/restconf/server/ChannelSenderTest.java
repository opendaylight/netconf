/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server;

import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.netty.channel.ChannelHandlerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.yangtools.concepts.Registration;

@ExtendWith(MockitoExtension.class)
class ChannelSenderTest {
    @Mock
    private ChannelHandlerContext ctx;
    @Mock
    private Registration registration;

    @Test
    void channelInactiveClosesRegistrationOnce() throws Exception {
        final var sender = new ChannelSender(0);
        sender.enable(registration);
        sender.handlerAdded(ctx);

        sender.channelInactive(ctx);
        verify(registration, times(1)).close();
        verify(ctx, times(1)).close();

        // Subsequent endOfStream must not close registration again
        sender.endOfStream();
        verify(registration, times(1)).close();
    }

    @Test
    void endOfStreamClosesRegistrationOnce() throws Exception {
        final var sender = new ChannelSender(0);
        sender.enable(registration);
        sender.handlerAdded(ctx);

        sender.endOfStream();
        verify(registration, times(1)).close();
        verify(ctx, times(1)).close();

        // Subsequent channelInactive from Netty close must not close registration again
        sender.channelInactive(ctx);
        verify(registration, times(1)).close();
    }
}
