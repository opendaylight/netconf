/*
 * Copyright (c) 2024 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.nb.rfc8040;

import static java.util.Objects.requireNonNull;

import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A TLS server certificate and its private key, as read by {@link PemCertificateKeyReader}.
 */
@NonNullByDefault
record CertificateKey(X509Certificate certificate, PrivateKey privateKey) {
    CertificateKey {
        requireNonNull(certificate);
        requireNonNull(privateKey);
    }
}
