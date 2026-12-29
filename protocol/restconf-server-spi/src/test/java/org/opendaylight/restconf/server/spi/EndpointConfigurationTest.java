/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.opendaylight.restconf.api.query.PrettyPrintParam;
import org.opendaylight.yangtools.yang.common.Uint16;
import org.opendaylight.yangtools.yang.common.Uint32;

class EndpointConfigurationTest {
    private static final class TestEndpointConfiguration extends EndpointConfiguration {
        TestEndpointConfiguration(final Uint16 sseMaximumFragmentLength) {
            super(ErrorTagMapping.RFC8040, PrettyPrintParam.FALSE, sseMaximumFragmentLength, Uint32.ZERO);
        }

        @Override
        public int hashCode() {
            return sseMaximumFragmentLength().hashCode();
        }

        @Override
        public boolean equals(final Object obj) {
            return this == obj || obj instanceof TestEndpointConfiguration other
                && sseMaximumFragmentLength().equals(other.sseMaximumFragmentLength());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 1024, EndpointConfiguration.SSE_MAXIMUM_FRAGMENT_LENGTH_MAX })
    void acceptsValidFragmentLength(final int length) {
        final var expected = Uint16.valueOf(length);
        final var config = new TestEndpointConfiguration(expected);
        assertEquals(expected, config.sseMaximumFragmentLength());
    }

    @Test
    void rejectsFragmentLengthAboveMax() {
        final var tooLarge = Uint16.valueOf(EndpointConfiguration.SSE_MAXIMUM_FRAGMENT_LENGTH_MAX + 1);
        assertThrows(IllegalArgumentException.class, () -> new TestEndpointConfiguration(tooLarge));
    }
}
