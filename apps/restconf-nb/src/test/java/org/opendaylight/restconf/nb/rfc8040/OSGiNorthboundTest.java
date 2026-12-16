/*
 * Copyright (c) 2026 Smartoptics and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.nb.rfc8040;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.restconf.server.NettyEndpoint;
import org.osgi.service.component.ComponentFactory;
import org.osgi.service.component.ComponentInstance;

@ExtendWith(MockitoExtension.class)
public class OSGiNorthboundTest {
    private static final String GOOD_CERTIFICATE = "src/test/resources/server.crt";
    private static final String GOOD_PRIVATE_KEY = "src/test/resources/server.key";
    private static final String ED25519_CERTIFICATE = "src/test/resources/server-ed25519.crt";
    private static final String ED25519_PRIVATE_KEY = "src/test/resources/server-ed25519.key";

    @Mock
    private ComponentFactory<NettyEndpoint> endpointFactory;
    @Mock
    private ComponentInstance<NettyEndpoint> endpoint;

    @ParameterizedTest
    @CsvSource({
        "src/test/resources/server.crt, src/test/resources/server2.key",
        "src/test/resources/no-such.crt, src/test/resources/server.key"
    })
    @DisplayName("The RESTCONF server is not started when its TLS files cannot be used")
    public void activationWithUnusableTlsFilesCreatesNoEndpoint(final String certificate, final String privateKey) {
        final var configuration = configuration(certificate, privateKey);

        assertThrows(TlsConfigurationException.class, () -> new OSGiNorthbound(endpointFactory, configuration));
        verifyNoInteractions(endpointFactory);
    }

    @ParameterizedTest
    @CsvSource({
        "src/test/resources/server.crt, src/test/resources/server2.key",
        "src/test/resources/no-such.crt, src/test/resources/server.key"
    })
    @DisplayName("A running RESTCONF server is stopped when its configuration changes to TLS files that cannot be used")
    public void modificationToUnusableTlsFilesStopsEndpoint(final String certificate, final String privateKey) {
        doReturn(endpoint).when(endpointFactory).newInstance(any());
        final var northbound = new OSGiNorthbound(endpointFactory, configuration(GOOD_CERTIFICATE, GOOD_PRIVATE_KEY));
        try {
            verify(endpointFactory, times(1)).newInstance(any());

            final var configuration = configuration(certificate, privateKey);
            assertThrows(TlsConfigurationException.class, () -> northbound.modified(configuration));
            verify(endpoint).dispose();
            verify(endpointFactory, times(1)).newInstance(any());
        } finally {
            northbound.deactivate();
        }
        verifyNoMoreInteractions(endpoint);
    }

    @Test
    @DisplayName("The RESTCONF server is not started with a TLS key of a type it cannot serve")
    public void activationWithUnservableTlsKeyCreatesNoEndpoint() {
        final var configuration = configuration(ED25519_CERTIFICATE, ED25519_PRIVATE_KEY);

        assertThrows(TlsConfigurationException.class, () -> new OSGiNorthbound(endpointFactory, configuration));
        verifyNoInteractions(endpointFactory);
    }

    @ParameterizedTest
    @MethodSource("unservableTlsFiles")
    @DisplayName("A running RESTCONF server is stopped when its configuration changes to TLS files it cannot serve")
    public void modificationToUnservableTlsFilesStopsEndpoint(final String certificate, final String privateKey) {
        doReturn(endpoint).when(endpointFactory).newInstance(any());
        final var northbound = new OSGiNorthbound(endpointFactory, configuration(GOOD_CERTIFICATE, GOOD_PRIVATE_KEY));
        try {
            verify(endpointFactory, times(1)).newInstance(any());

            final var configuration = configuration(certificate, privateKey);
            assertThrows(TlsConfigurationException.class, () -> northbound.modified(configuration));
            verify(endpoint).dispose();
            verify(endpointFactory, times(1)).newInstance(any());
        } finally {
            northbound.deactivate();
        }
        verifyNoMoreInteractions(endpoint);
    }

    private static Stream<Arguments> unservableTlsFiles() {
        return Stream.of(
            Arguments.of(ED25519_CERTIFICATE, ED25519_PRIVATE_KEY),
            // No file name may hold the character U+0000
            Arguments.of("src/test/resources/server" + (char) 0 + ".crt", GOOD_PRIVATE_KEY));
    }

    /**
     * Return a configuration with the declared default of every attribute, except the TLS certificate and private key.
     *
     * @param certificate the TLS certificate file
     * @param privateKey the TLS private key file
     * @return the configuration
     */
    private static OSGiNorthbound.Configuration configuration(final String certificate, final String privateKey) {
        final var configuration = mock(OSGiNorthbound.Configuration.class, invocation -> {
            final var defaultValue = invocation.getMethod().getDefaultValue();
            return defaultValue != null ? defaultValue : RETURNS_DEFAULTS.answer(invocation);
        });
        doReturn(certificate).when(configuration).tls$_$certificate();
        doReturn(privateKey).when(configuration).tls$_$private$_$key();
        return configuration;
    }
}
