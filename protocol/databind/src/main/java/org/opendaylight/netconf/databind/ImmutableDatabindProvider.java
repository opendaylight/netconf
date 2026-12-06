/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.databind;

import static java.util.Objects.requireNonNull;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.yangtools.concepts.Immutable;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.databind.DatabindProvider;

/**
 * A {@link DatabindProvider} reporting a constant {@link DatabindContext}.
 *
 * @param currentDatabind the {@link DatabindContext}
 * @since 13.0.0
 */
@NonNullByDefault
public record ImmutableDatabindProvider(DatabindContext currentDatabind) implements DatabindProvider, Immutable {
    public ImmutableDatabindProvider {
        requireNonNull(currentDatabind);
    }
}
