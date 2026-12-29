/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.google.common.collect.ImmutableMap;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.restconf.api.QueryParameters;
import org.opendaylight.restconf.server.api.EventStreamGetParams;
import org.opendaylight.restconf.server.spi.RestconfStream.Sender;
import org.opendaylight.restconf.server.spi.RestconfStream.Sink;
import org.opendaylight.restconf.server.spi.RestconfStream.Source;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.EncodeJson$I;
import org.opendaylight.yangtools.concepts.Registration;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;

@ExtendWith(MockitoExtension.class)
class RestconfStreamTest {
    private static final EventStreamGetParams EMPTY_PARAMS = EventStreamGetParams.of(QueryParameters.of());

    private static final class TestEventFormatter extends EventFormatter<String> {
        TestEventFormatter() {
            super(TextParameters.EMPTY);
        }

        @Override
        protected String createText(final TextParameters params, final EffectiveModelContext schemaContext,
                final String input, final Instant now) {
            return input;
        }
    }

    private static final class TestEventFormatterFactory extends EventFormatterFactory<String> {
        TestEventFormatterFactory() {
            super(new TestEventFormatter());
        }

        @Override
        public EventFormatter<String> newFormatter(final TextParameters textParamaters) {
            return new TestEventFormatter();
        }

        @Override
        public XPathEventFilter<String> newXPathFilter(final String expression) {
            throw new UnsupportedOperationException();
        }

        @Override
        public EventFilter<String> newFilter(final SubtreeFilterExpression expression) {
            throw new UnsupportedOperationException();
        }

        @Override
        public EventFilter<String> newFilter(final XPathFilterExpression expression) {
            throw new UnsupportedOperationException();
        }
    }

    @Mock
    private AbstractRestconfStreamRegistry registry;
    @Mock
    private Registration sourceReg;
    @Mock
    private Sender sender1;
    @Mock
    private Sender sender2;
    @Mock
    private EffectiveModelContext modelContext;

    @Test
    void streamSurvivesLastSubscriberDisconnect() throws Exception {
        final var startCount = new AtomicInteger();
        final var sinkRef = new AtomicReference<Sink<String>>();
        final var source = new Source<String>(ImmutableMap.of(EncodeJson$I.QNAME, new TestEventFormatterFactory())) {
            @Override
            protected Registration start(final Sink<String> sink) {
                startCount.incrementAndGet();
                sinkRef.set(sink);
                return sourceReg;
            }
        };

        final var stream = new RestconfStream<>(registry, source, "NETCONF");
        final var reg1 = stream.addSubscriber(sender1, EncodeJson$I.QNAME, EMPTY_PARAMS);
        assertNotNull(reg1);
        assertEquals(1, startCount.get());

        // Removing the last subscriber must keep the non-legacy stream alive
        reg1.close();
        verify(sourceReg, never()).close();
        verify(registry, never()).removeStream(stream);

        // Subsequent subscribers must be able to attach without restarting the source
        final var reg2 = stream.addSubscriber(sender2, EncodeJson$I.QNAME, EMPTY_PARAMS);
        assertNotNull(reg2);
        assertEquals(1, startCount.get());

        sinkRef.get().publish(modelContext, "hello", Instant.EPOCH);
        verifyNoInteractions(sender1);
        verify(sender2).sendDataMessage("hello");

        // Ending the source closes the stream even when no subscribers remain
        reg2.close();
        sinkRef.get().endOfStream();
        verify(sourceReg).close();
        verify(registry).removeStream(stream);
        assertNull(stream.addSubscriber(sender1, EncodeJson$I.QNAME, EMPTY_PARAMS));
    }

    @Test
    @SuppressWarnings("removal")
    void legacyStreamTerminatesOnLastSubscriberDisconnect() throws Exception {
        final var source = new Source<String>(ImmutableMap.of(EncodeJson$I.QNAME, new TestEventFormatterFactory())) {
            @Override
            protected Registration start(final Sink<String> sink) {
                return sourceReg;
            }
        };

        final var stream = new LegacyRestconfStream<>(registry, source, "legacy");
        final var reg1 = stream.addSubscriber(sender1, EncodeJson$I.QNAME, EMPTY_PARAMS);
        assertNotNull(reg1);

        reg1.close();
        verify(sourceReg).close();
        verify(registry).removeStream(stream);
        assertNull(stream.addSubscriber(sender2, EncodeJson$I.QNAME, EMPTY_PARAMS));
    }
}
