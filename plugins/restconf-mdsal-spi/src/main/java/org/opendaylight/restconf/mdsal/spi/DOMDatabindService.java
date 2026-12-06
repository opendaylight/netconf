/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.mdsal.spi;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.mdsal.dom.api.DOMService;
import org.opendaylight.netconf.databind.ImmutableDatabindProvider;
import org.opendaylight.yangtools.databind.Request;
import org.opendaylight.yangtools.yang.model.api.source.SourceIdentifier;
import org.opendaylight.yangtools.yang.model.api.source.YangTextSource;
import org.opendaylight.yangtools.yang.model.api.source.YinTextSource;

/**
 * A {@link DOMService} projection of {@link ImmutableDatabindProvider}.
 *
 * @since 13.0.0
 */
@NonNullByDefault
public interface DOMDatabindService extends DOMService<DOMDatabindService, DOMDatabindService.Extension> {
    /**
     * Type capture of a {@link DOMService.Extension} applicable to {@link DOMDatabindService} implementations.
     */
    interface Extension extends DOMService.Extension<DOMDatabindService, Extension> {
        // Marker interface
    }

    /**
     * {@return always the same {@link ImmutableDatabindProvider}}
     */
    ImmutableDatabindProvider databindProvider();

    /**
     * Complete a {@link Request} with {@link YangTextSource} of the specified source.
     *
     * @param request the {@link Request}
     * @param sourceId the {@link SourceIdentifier}
     */
    // FIXME: this is ambiguous: as there can be multiple submodules with the same source identifier
    void getYangTextSource(Request<YangTextSource> request, SourceIdentifier sourceId);

    /**
     * Complete a {@link Request} with {@link YinTextSource} of the specified source.
     *
     * @param request the {@link Request}
     * @param sourceId the {@link SourceIdentifier}
     */
    // FIXME: this is ambiguous: as there can be multiple submodules with the same source identifier
    void getYinTextSource(Request<YinTextSource> request, SourceIdentifier sourceId);
}
