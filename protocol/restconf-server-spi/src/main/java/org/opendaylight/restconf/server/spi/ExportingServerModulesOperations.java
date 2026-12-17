/*
 * Copyright (c) 2024 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static java.util.Objects.requireNonNull;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.eclipse.jdt.annotation.NonNull;
import org.opendaylight.restconf.server.api.ModulesGetResult;
import org.opendaylight.restconf.server.api.ServerRequest;
import org.opendaylight.yangtools.databind.RequestException;
import org.opendaylight.yangtools.yang.common.ErrorTag;
import org.opendaylight.yangtools.yang.common.ErrorType;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;
import org.opendaylight.yangtools.yang.model.api.source.SourceIdentifier;
import org.opendaylight.yangtools.yang.model.api.source.SourceRepresentation;
import org.opendaylight.yangtools.yang.model.api.source.YangTextSource;
import org.opendaylight.yangtools.yang.model.api.source.YinTextSource;
import org.opendaylight.yangtools.yang.model.export.DeclaredStatementFormatter;
import org.opendaylight.yangtools.yang.model.export.SourceExporter;
import org.opendaylight.yangtools.yang.model.export.YinExportUtils;

/**
 * A {@link ServerModulesOperations} implementation based on {@link YinExportUtils} and
 * {@link DeclaredStatementFormatter}.
 */
public final class ExportingServerModulesOperations implements ServerModulesOperations {
    private final EffectiveModelContext modelContext;

    public ExportingServerModulesOperations(final EffectiveModelContext modelContext) {
        this.modelContext = requireNonNull(modelContext);
    }

    @Override
    public void getModelSource(final ServerRequest<ModulesGetResult> request, final SourceIdentifier source,
            final Class<? extends SourceRepresentation> representation) {
        // TODO Auto-generated method stub
        if (YangTextSource.class.isAssignableFrom(representation)) {
            exportSource(request.transform(ModulesGetResult::new), source, SourceExporter.toYangText());
        } else if (YinTextSource.class.isAssignableFrom(representation)) {
            exportSource(request.transform(yin -> new ModulesGetResult(yin.asCharSource(StandardCharsets.UTF_8))),
                source, SourceExporter.toYinText());
        } else {
            request.failWith(new RequestException("Unsupported source representation " + representation.getName()));
        }
    }

    private <S extends @NonNull SourceRepresentation> void exportSource(final ServerRequest<S> request,
            final SourceIdentifier source, final SourceExporter<S> exporter) {
        // If the source identifies a module, things are easy
        final var name = source.name().getLocalName();
        final var optRevision = Optional.ofNullable(source.revision());
        final var optModule = modelContext.findModule(name, optRevision);
        if (optModule.isPresent()) {
            request.completeWith(exporter.exportModule(optModule.orElseThrow().asEffectiveStatement()));
            return;
        }

        // The source could be a submodule, which we need to hunt down
        for (var module : modelContext.getModules()) {
            for (var submodule : module.getSubmodules()) {
                if (name.equals(submodule.getName()) && optRevision.equals(submodule.getRevision())) {
                    request.completeWith(exporter.exportSubmodule(submodule.asEffectiveStatement(),
                        module.asEffectiveStatement()));
                    return;
                }
            }
        }

        final var sb = new StringBuilder().append("Source ").append(source.name().getLocalName());
        optRevision.ifPresent(rev -> sb.append('@').append(rev));
        sb.append(" not found");
        request.failWith(new RequestException(ErrorType.APPLICATION, ErrorTag.DATA_MISSING, sb.toString()));
    }
}
