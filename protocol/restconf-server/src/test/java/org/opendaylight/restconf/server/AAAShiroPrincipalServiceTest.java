/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.local.LocalAddress;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.concurrent.ImmediateEventExecutor;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Base64;
import java.util.Map;
import org.apache.shiro.mgt.SecurityManager;
import org.apache.shiro.subject.Subject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.netconf.transport.http.AuthHandler;
import org.opendaylight.netconf.transport.http.EmptyResponse;
import org.opendaylight.netconf.transport.http.HTTPScheme;
import org.opendaylight.netconf.transport.http.ImplementedMethod;
import org.opendaylight.netconf.transport.http.rfc6415.WebHostResourceInstance;
import org.opendaylight.netconf.transport.http.rfc6415.WebHostResourceProvider;
import org.opendaylight.restconf.server.api.TransportSession;
import org.opendaylight.yangtools.yang.common.Uint32;

@ExtendWith(MockitoExtension.class)
class AAAShiroPrincipalServiceTest {
    private static final String BASIC_AUTH = "Basic "
        + Base64.getEncoder().encodeToString("alice:secret".getBytes(StandardCharsets.UTF_8));
    private static final Uint32 CHUNK_SIZE = Uint32.valueOf(256 * 1024);

    @Mock
    private SecurityManager securityManager;
    @Mock
    private Subject subject;
    @Mock
    private TransportSession transportSession;
    @Mock
    private WebHostResourceProvider resourceProvider;
    @Mock
    private WebHostResourceInstance resourceInstance;
    @Mock
    private ChannelHandlerContext ctx;
    @Mock
    private Channel channel;
    @Mock
    private ChannelPipeline pipeline;

    private AAAShiroPrincipalService principalService;
    private AuthHandler<?> authHandler;
    private EndpointRoot root;

    @BeforeEach
    void beforeEach() {
        final Principal principal = () -> "alice";
        doReturn(subject).when(securityManager).createSubject(any());
        doNothing().when(subject).login(any());
        doReturn(principal).when(subject).getPrincipal();

        principalService = new AAAShiroPrincipalService(securityManager);
        authHandler = principalService.create();
        root = new EndpointRoot(principalService, new WellKnownResources("/rests"), Map.of());
    }

    @Test
    void prepareConsumesPrincipalAcrossAllResourceBranches() {
        doReturn("custom").when(resourceProvider).defaultPath();
        doReturn(resourceInstance).when(resourceProvider).createInstance("custom");
        doReturn(EmptyResponse.OK).when(resourceInstance).prepare(any(), any(), any(), any(), any());
        doReturn("custom").when(resourceInstance).path();

        try (var reg = root.registerProvider(resourceProvider)) {
            assertPreparedConsumesPrincipal(ImplementedMethod.OPTIONS, URI.create("http://localhost/"));
            assertPreparedConsumesPrincipal(ImplementedMethod.GET, URI.create("http://localhost/.well-known/host-meta"));
            assertPreparedConsumesPrincipal(ImplementedMethod.GET, URI.create("http://localhost/unknown"));
            assertPreparedConsumesPrincipal(ImplementedMethod.GET, URI.create("http://localhost/custom/item"));
        }
    }

    @Test
    void earlyRejectedRequestDoesNotLeakPrincipalInRestconfSession() {
        setupChannelMocks();
        doReturn(ImmediateEventExecutor.INSTANCE).when(ctx).executor();
        doReturn(new DefaultChannelPromise(channel, ImmediateEventExecutor.INSTANCE).setSuccess())
            .when(ctx).writeAndFlush(any());

        final var session = new RestconfSession(HTTPScheme.HTTP, new LocalAddress("test"), root, CHUNK_SIZE);
        session.handlerAdded(ctx);

        // Missing Host header causes HTTPServerSession.channelRead0() to reject before prepareRequest()
        final var request = authenticatedRequest(HttpMethod.GET, "/rests/data", false);
        assertEquals(1, principalService.principalMapSize());

        session.channelRead0(ctx, request);
        assertEquals(0, principalService.principalMapSize());
    }

    @Test
    void earlyRejectedRequestDoesNotLeakPrincipalInConcurrentRestconfSession() {
        setupChannelMocks();
        doReturn(new DefaultChannelPromise(channel, ImmediateEventExecutor.INSTANCE).setSuccess())
            .when(ctx).writeAndFlush(any());

        final var session = new ConcurrentRestconfSession(HTTPScheme.HTTP, new LocalAddress("test"), root, CHUNK_SIZE);
        session.handlerAdded(ctx);

        final var request = authenticatedRequest(HttpMethod.GET, "/rests/data", false);
        assertEquals(1, principalService.principalMapSize());

        session.channelRead0(ctx, request);
        assertEquals(0, principalService.principalMapSize());
    }

    @Test
    void channelInactiveDiscardsQueuedPrincipalsInRestconfSession() throws Exception {
        setupChannelMocks();
        doReturn(new DefaultChannelPromise(channel, ImmediateEventExecutor.INSTANCE))
            .when(ctx).writeAndFlush(any());

        final var session = new RestconfSession(HTTPScheme.HTTP, new LocalAddress("test"), root, CHUNK_SIZE);
        session.handlerAdded(ctx);

        final var first = authenticatedRequest(HttpMethod.GET, "/unknown-1", true);
        final var second = authenticatedRequest(HttpMethod.GET, "/unknown-2", true);
        assertEquals(2, principalService.principalMapSize());

        session.channelRead0(ctx, first);
        // First request was prepared (principal consumed); second is queued without prepareRequest()
        session.channelRead0(ctx, second);
        assertEquals(1, principalService.principalMapSize());

        session.channelInactive(ctx);
        assertEquals(0, principalService.principalMapSize());
    }

    private void assertPreparedConsumesPrincipal(final ImplementedMethod method, final URI uri) {
        final var request = authenticatedRequest(method.httpMethod(), uri.getRawPath(), true);
        assertEquals(1, principalService.principalMapSize());

        root.prepare(transportSession, method, uri, request.headers());
        assertEquals(0, principalService.principalMapSize());
    }

    private DefaultFullHttpRequest authenticatedRequest(final HttpMethod method, final String uri,
            final boolean withHost) {
        final var request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, method, uri);
        request.headers().set(HttpHeaderNames.AUTHORIZATION, BASIC_AUTH);
        if (withHost) {
            request.headers().set(HttpHeaderNames.HOST, "localhost");
        }
        assertNotNull(authHandler.authenticate(request));
        return request;
    }

    private void setupChannelMocks() {
        doReturn(channel).when(ctx).channel();
        doReturn(pipeline).when(ctx).pipeline();
        doReturn(pipeline).when(pipeline).addBefore(any(), isNull(), any());
        doReturn(pipeline).when(pipeline).addLast(anyString(), any());
        doReturn(new InetSocketAddress(0)).when(channel).remoteAddress();
    }
}
