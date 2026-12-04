/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.mdsal.osgi;

import static com.google.common.base.Verify.verifyNotNull;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.mdsal.dom.api.DOMSchemaService;
import org.opendaylight.mdsal.dom.api.DOMSchemaService.YangTextSourceExtension;
import org.opendaylight.restconf.server.mdsal.MdsalDatabindProvider;
import org.opendaylight.yangtools.concepts.Registration;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.databind.DatabindProvider;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;

@Component(service = { DatabindProvider.class, MdsalDatabindProvider.class })
public final class OSGiMdsalDatabindProvider implements MdsalDatabindProvider {
    private static final VarHandle CURRENT_DATABIND;

    static {
        try {
            CURRENT_DATABIND = MethodHandles.lookup()
                .findVarHandle(OSGiMdsalDatabindProvider.class, "currentDatabind", DatabindContext.class);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final @Nullable YangTextSourceExtension sourceProvider;
    private final @NonNull Registration reg;

    @SuppressFBWarnings(value = "URF_UNREAD_FIELD", justification = "https://github.com/spotbugs/spotbugs/issues/2749")
    private volatile DatabindContext currentDatabind;

    @Activate
    @NonNullByDefault
    public OSGiMdsalDatabindProvider(@Reference final DOMSchemaService schemaService) {
        sourceProvider = schemaService.extension(YangTextSourceExtension.class);
        currentDatabind = DatabindContext.ofModel(schemaService.getGlobalContext());
        reg = schemaService.registerSchemaContextListener(newModelContext -> {
            final var currentModelContext = currentDatabind().modelContext();
            if (!newModelContext.equals(currentModelContext)) {
                CURRENT_DATABIND.setRelease(this, DatabindContext.ofModel(newModelContext));
            }
        });
    }

    @Deactivate
    void deactivate() {
        reg.close();
    }

    @Override
    public DatabindContext currentDatabind() {
        return verifyNotNull((@NonNull DatabindContext) CURRENT_DATABIND.getAcquire(this));
    }

    @Override
    public YangTextSourceExtension sourceProvider() {
        return sourceProvider;
    }
}
