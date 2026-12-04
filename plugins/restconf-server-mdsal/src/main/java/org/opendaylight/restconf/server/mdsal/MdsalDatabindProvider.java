/*
 * Copyright (c) 2024 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.mdsal;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.mdsal.dom.api.DOMSchemaService.YangTextSourceExtension;
import org.opendaylight.yangtools.databind.DatabindProvider;

/**
 * An MD-SAL-based {@link DatabindProvider}.
 */
@NonNullByDefault
public interface MdsalDatabindProvider extends DatabindProvider {
    /**
     * {@return {@link YangTextSourceExtension}, or {@code null} if not available}
     */
    @Nullable YangTextSourceExtension sourceProvider();
}
