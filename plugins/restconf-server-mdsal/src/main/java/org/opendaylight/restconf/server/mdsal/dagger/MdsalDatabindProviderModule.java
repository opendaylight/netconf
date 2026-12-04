/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.mdsal.dagger;

import dagger.Module;
import dagger.Provides;
import jakarta.inject.Singleton;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.mdsal.dom.api.DOMSchemaService;
import org.opendaylight.mdsal.dom.api.DOMSchemaService.YangTextSourceExtension;
import org.opendaylight.restconf.server.mdsal.MdsalDatabindProvider;
import org.opendaylight.yangtools.databind.DatabindContext;

/**
 * Module providing reference {@link InMemoryDOMStoreFactory}.
 *
 * @since 13.0.0
 */
@Module
@NonNullByDefault
@SuppressWarnings("exports")
public interface MdsalDatabindProviderModule {
    @Provides
    @Singleton
    static MdsalDatabindProvider provideMdsalDatabindProvider(final DOMSchemaService schemaService) {
        return new StaticMdsalDatabindProvider(DatabindContext.ofModel(schemaService.getGlobalContext()),
            schemaService.extension(YangTextSourceExtension.class));
    }
}
