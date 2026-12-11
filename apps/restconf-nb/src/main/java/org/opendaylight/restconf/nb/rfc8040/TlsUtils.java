/*
 * Copyright (c) 2024 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.nb.rfc8040;

import static java.util.Objects.requireNonNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.bouncycastle.util.encoders.DecoderException;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// FIXME: inline this class into its sole user
final class TlsUtils {
    private static final Logger LOG = LoggerFactory.getLogger(TlsUtils.class);

    @NonNullByDefault
    record CertificateKey(X509Certificate certificate, PrivateKey privateKey) {
        CertificateKey {
            requireNonNull(certificate);
            requireNonNull(privateKey);
        }
    }

    private TlsUtils() {
        // hidden on purpose
    }

    /**
     * Read the TLS certificate and private key for the RESTCONF server from PEM files.
     *
     * <p>The private key may be in its own file, or in the certificate file together with the certificate. If both
     * hold a key, the one in {@code privateKeyFilePath} is used. The key must belong to the certificate.
     *
     * @param certificateFilePath path to a PEM file holding the certificate
     * @param privateKeyFilePath path to a PEM file holding the private key, or {@code null} or an empty string if
     *        the key is in the certificate file
     * @return the certificate and its private key
     * @throws TlsConfigurationException if the certificate path is {@code null} or empty,
     *         a file cannot be read, a file does not hold the expected certificate or key,
     *         or the key does not match the certificate
     */
    static CertificateKey readCertificateKey(
            final String certificateFilePath,
            final @Nullable String privateKeyFilePath) {

        if (certificateFilePath == null || certificateFilePath.isEmpty()) {
            throw new TlsConfigurationException("Empty certificate file name");
        }

        return readCertificate(
                Path.of(certificateFilePath),
                privateKeyFilePath == null || privateKeyFilePath.isEmpty() ? null : Path.of(privateKeyFilePath));
    }

    /**
     * Read a certificate from a PEM file. The file may hold several PEM objects (for example a certificate followed
     * by its private key), so every object is examined. If {@code keyFile} is given, the private key is read from it;
     * otherwise it must be present in {@code file}.
     */
    private static CertificateKey readCertificate(final Path file, final @Nullable Path keyFile) {
        X509Certificate certificate = null;
        PrivateKey privateKey = null;

        try (PEMParser reader = new PEMParser(Files.newBufferedReader(file))) {
            for (Object obj = reader.readObject(); obj != null; obj = reader.readObject()) {
                switch (obj) {
                    case X509CertificateHolder holder -> {
                        if (certificate == null) {
                            certificate = new JcaX509CertificateConverter().getCertificate(holder);
                        }
                    }
                    case PEMKeyPair keyPair -> {
                        if (privateKey == null) {
                            privateKey = new JcaPEMKeyConverter().getKeyPair(keyPair).getPrivate();
                        }
                    }
                    case PrivateKeyInfo pkInfo -> {
                        if (privateKey == null) {
                            privateKey = new JcaPEMKeyConverter().getPrivateKey(pkInfo);
                        }
                    }
                    default -> LOG.debug("Ignoring {} in certificate file {}", obj.getClass(), file.toAbsolutePath());
                }
            }
        } catch (IOException | DecoderException e) {
            throw new TlsConfigurationException(
                "Could not read certificate %s (%s)".formatted(file.toAbsolutePath(), e.getMessage()), e);
        } catch (CertificateException e) {
            throw new TlsConfigurationException(
                "Invalid certificate %s (%s)".formatted(file.toAbsolutePath(), e.getMessage()), e);
        }

        if (certificate == null) {
            throw new TlsConfigurationException(
                "Certificate file %s contains no certificate".formatted(file.toAbsolutePath()));
        }

        if (keyFile != null) {
            privateKey = readPrivateKey(keyFile);
        } else if (privateKey == null) {
            throw new TlsConfigurationException(
                "Certificate file %s contains no private key".formatted(file.toAbsolutePath()));
        }

        checkKeyMatchesCertificate(certificate, privateKey, keyFile != null ? keyFile : file, file);
        return new CertificateKey(certificate, privateKey);
    }

    /**
     * Check that {@code privateKey} belongs to {@code certificate}: sign a probe with the private key and verify it
     * with the certificate's public key. This works for any key type without comparing key internals.
     */
    private static void checkKeyMatchesCertificate(
            final X509Certificate certificate,
            final PrivateKey privateKey,
            final Path keyFile,
            final Path certificateFile) {

        final String keyAlgorithm = privateKey.getAlgorithm();

        final String signatureAlgorithm = switch (keyAlgorithm) {
            case "RSA" -> "SHA256withRSA";
            case "EC" -> "SHA256withECDSA";
            case "Ed25519", "Ed448", "EdDSA" -> keyAlgorithm;
            default -> throw new TlsConfigurationException("Private key %s has unsupported algorithm %s"
                .formatted(keyFile.toAbsolutePath(), keyAlgorithm));
        };

        final byte[] probe = "restconf-tls-key-check".getBytes(StandardCharsets.US_ASCII);
        final boolean matches;
        try {
            final Signature signer = Signature.getInstance(signatureAlgorithm);
            signer.initSign(privateKey);
            signer.update(probe);
            final byte[] signature = signer.sign();

            final Signature verifier = Signature.getInstance(signatureAlgorithm);
            verifier.initVerify(certificate.getPublicKey());
            verifier.update(probe);
            matches = verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            throw new TlsConfigurationException("Private key %s does not match certificate %s (%s)"
                .formatted(keyFile.toAbsolutePath(), certificateFile.toAbsolutePath(), e.getMessage()), e);
        }
        if (!matches) {
            throw new TlsConfigurationException("Private key %s does not match certificate %s"
                .formatted(keyFile.toAbsolutePath(), certificateFile.toAbsolutePath()));
        }
    }

    private static PrivateKey readPrivateKey(final Path file) {
        try (var keyReader = new PEMParser(Files.newBufferedReader(file))) {
            final var obj = keyReader.readObject();
            switch (obj) {
                case PEMKeyPair keyPair -> {
                    return new JcaPEMKeyConverter().getKeyPair(keyPair).getPrivate();
                }
                case PrivateKeyInfo pkInfo -> {
                    return new JcaPEMKeyConverter().getPrivateKey(pkInfo);
                }
                case null, default -> {
                    throw new TlsConfigurationException(
                        "Configured private key file %s contains unexpected information. Content ignored as invalid."
                                .formatted(file.toAbsolutePath()));
                }
            }
        } catch (NoSuchFileException e) {
            throw new TlsConfigurationException(
                    "Configured private key file %s does not exist".formatted(file.toAbsolutePath()), e);
        } catch (IOException | DecoderException e) {
            throw new TlsConfigurationException(
                    "Error reading private key file %s (%s)".formatted(file.toAbsolutePath(), e.getMessage()), e);
        }
    }
}
