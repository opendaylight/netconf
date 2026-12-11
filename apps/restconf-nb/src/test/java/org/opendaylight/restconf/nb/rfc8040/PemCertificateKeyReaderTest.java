/*
 * Copyright (c) 2026 Smartoptics and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */

package org.opendaylight.restconf.nb.rfc8040;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

public class PemCertificateKeyReaderTest {

    @Test
    @DisplayName("Empty certificate path is rejected")
    public void emptyCertificatePathThrowsException() {
        final var ex = assertThrows(TlsConfigurationException.class, () -> PemCertificateKeyReader.read("", ""));
        assertEquals("Empty certificate file name", ex.getMessage());
    }

    @Test
    @DisplayName("Null certificate path is rejected")
    public void nullCertificatePathThrowsException() {
        final var ex = assertThrows(TlsConfigurationException.class, () -> PemCertificateKeyReader.read(null, ""));
        assertEquals("Empty certificate file name", ex.getMessage());
    }

    @Test
    @DisplayName("Missing certificate and key files are rejected")
    public void filesNotFoundThrowsException() {
        assertThrows(
                TlsConfigurationException.class,
                () -> PemCertificateKeyReader.read("server.crt", "server.key")
        );
    }

    @Test
    @DisplayName("Missing key file is rejected")
    public void keyNotFoundThrowsException() {
        assertThrows(
                TlsConfigurationException.class,
                () -> PemCertificateKeyReader.read("src/test/resources/server.crt", "server.key")
        );
    }

    @Test
    @DisplayName("Missing certificate file is rejected")
    public void certificateNotFoundThrowsException() {
        assertThrows(
                TlsConfigurationException.class,
                () -> PemCertificateKeyReader.read("server.crt", "src/test/resources/server.key")
        );
    }

    @Test
    @DisplayName("Matching certificate and key files load")
    public void validFiles() {
        assertNotNull(PemCertificateKeyReader.read(
                        "src/test/resources/server.crt",
                        "src/test/resources/server.key"));
    }

    @Test
    @DisplayName("Certificate and key in one file load")
    public void combined() {
        assertNotNull(PemCertificateKeyReader.read(
                "src/test/resources/combined.crt",""));
    }

    @Test
    @DisplayName("Certificate and key in one file load reversed order")
    public void combinedReversed() {
        assertNotNull(PemCertificateKeyReader.read(
                "src/test/resources/combined_reversed_order.crt",""));
    }

    @Test
    @DisplayName("Null private key path is accepted")
    public void nullPrivateKeyPathReadsKeyFromCertificateFile() {
        assertNotNull(PemCertificateKeyReader.read("src/test/resources/combined.crt", null));
    }

    @Test
    @DisplayName("Second matching certificate and key files load")
    public void secondPairValidFiles() {
        assertNotNull(PemCertificateKeyReader.read(
                "src/test/resources/server2.crt",
                "src/test/resources/server2.key"));
    }

    @Test
    @DisplayName("First certificate with second key is rejected")
    public void firstCertificateSecondKeyThrowsException() {
        assertKeyMismatch("src/test/resources/server.crt", "src/test/resources/server2.key");
    }

    @Test
    @DisplayName("One file with a certificate and a mismatched key is rejected")
    public void combinedMismatchThrowsException() {
        assertKeyMismatch("src/test/resources/combined-mismatch.crt", "");
    }

    @Test
    @DisplayName("Configured key file is used instead of the key in the certificate file")
    public void separateKeyFileOverridesCombinedKey() {
        // combined.crt holds the first pair's key, but the configured key file wins
        assertKeyMismatch("src/test/resources/combined.crt", "src/test/resources/server2.key");
    }

    @Test
    @DisplayName("Matching EC certificate and key files load")
    public void ecPairValidFiles() {
        assertNotNull(PemCertificateKeyReader.read(
                "src/test/resources/server-ec.crt",
                "src/test/resources/server-ec.key"));
    }

    @Test
    @DisplayName("RSA key with EC certificate is rejected")
    public void rsaKeyWithEcCertificateThrowsException() {
        assertKeyMismatch("src/test/resources/server-ec.crt", "src/test/resources/server.key");
    }

    // Every failure throws TlsConfigurationException: check the message so that a missing or unreadable
    // test file cannot make a mismatch test pass.
    private static void assertKeyMismatch(final String certificateFile, final String keyFile) {
        final var ex = assertThrows(TlsConfigurationException.class,
            () -> PemCertificateKeyReader.read(certificateFile, keyFile));
        assertTrue(ex.getMessage().contains("does not match"), ex::getMessage);
    }
}
