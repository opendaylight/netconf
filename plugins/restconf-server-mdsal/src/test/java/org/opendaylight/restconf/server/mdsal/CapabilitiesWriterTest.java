/*
 * Copyright (c) 2022 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.mdsal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.mdsal.common.api.CommitInfo;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.mdsal.dom.api.DOMDataBroker;
import org.opendaylight.mdsal.dom.api.DOMDataTreeWriteTransaction;
import org.opendaylight.mdsal.dom.api.DOMSchemaService;
import org.opendaylight.mdsal.dom.api.DOMTransactionChain;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.restconf.monitoring.rev170126.RestconfState;
import org.opendaylight.yangtools.concepts.Registration;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;
import org.opendaylight.yangtools.yang.data.api.schema.LeafSetEntryNode;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;
import org.opendaylight.yangtools.yang.model.api.stmt.ModuleEffectiveStatement;

@ExtendWith(MockitoExtension.class)
class CapabilitiesWriterTest {
    @Mock
    private DOMDataBroker dataBroker;
    @Mock
    private DOMSchemaService schemaService;
    @Mock
    private DOMTransactionChain txChain;
    @Mock
    private DOMDataTreeWriteTransaction tx;
    @Mock
    private Registration registration;
    @Captor
    private ArgumentCaptor<Consumer<EffectiveModelContext>> listenerCaptor;

    @Test
    void restconfStateCapabilitiesTest() {
        final var capability = CapabilitiesWriter.mapCapabilities();
        assertEquals(CapabilitiesWriter.CAPABILITY, capability.name());

        final var entries = capability.body().stream().map(LeafSetEntryNode::body).toList();
        final var unique = Set.copyOf(entries);
        assertEquals(Set.of(
            "urn:ietf:params:restconf:capability:defaults:1.0?basic-mode=explicit",
            "urn:ietf:params:restconf:capability:depth:1.0",
            "urn:ietf:params:restconf:capability:fields:1.0",
            "urn:ietf:params:restconf:capability:filter:1.0",
            "urn:ietf:params:restconf:capability:replay:1.0",
            "urn:ietf:params:restconf:capability:with-defaults:1.0",
            "urn:ietf:params:restconf:capability:yang-patch:1.0",
            "urn:opendaylight:params:restconf:capability:pretty-print:1.0",
            "urn:opendaylight:params:restconf:capability:leaf-nodes-only:1.0",
            "urn:opendaylight:params:restconf:capability:changed-leaf-nodes-only:1.0",
            "urn:opendaylight:params:restconf:capability:skip-notification-data:1.0",
            "urn:opendaylight:params:restconf:capability:child-nodes-only:1.0"), unique);
        assertEquals(unique.size(), entries.size());
    }

    @Test
    void updatesAppliedWhileOpenAndIgnoredAfterClose() {
        doReturn(registration).when(schemaService).registerSchemaContextListener(listenerCaptor.capture());
        doReturn(txChain).when(dataBroker).createMergingTransactionChain();
        doReturn(tx).when(txChain).newWriteOnlyTransaction();
        doReturn(CommitInfo.emptyFluentFuture()).when(tx).commit();

        final var withMonitoring = mock(EffectiveModelContext.class);
        doReturn(Optional.of(mock(ModuleEffectiveStatement.class))).when(withMonitoring)
            .findModuleStatement(RestconfState.QNAME.getModule());
        final var withoutMonitoring = mock(EffectiveModelContext.class);
        doReturn(Optional.empty()).when(withoutMonitoring).findModuleStatement(RestconfState.QNAME.getModule());

        final var writer = new CapabilitiesWriter(dataBroker, schemaService);
        final var listener = listenerCaptor.getValue();

        // Update after registration completes must write capabilities
        listener.accept(withMonitoring);
        verify(tx).put(eq(LogicalDatastoreType.OPERATIONAL), any(YangInstanceIdentifier.class),
            eq(CapabilitiesWriter.mapCapabilities()));

        // Removing the module must delete capabilities
        listener.accept(withoutMonitoring);
        verify(tx).delete(eq(LogicalDatastoreType.OPERATIONAL), any(YangInstanceIdentifier.class));

        // Re-adding the module must write capabilities again
        listener.accept(withMonitoring);
        verify(tx, times(2)).put(eq(LogicalDatastoreType.OPERATIONAL), any(YangInstanceIdentifier.class),
            eq(CapabilitiesWriter.mapCapabilities()));

        // Closing removes written state and closes registration and chain
        writer.close();
        verify(registration).close();
        verify(tx, times(2)).delete(eq(LogicalDatastoreType.OPERATIONAL), any(YangInstanceIdentifier.class));
        verify(txChain).close();
        verify(tx, times(4)).commit();

        // Subsequent updates after close must be ignored
        listener.accept(withMonitoring);
        verifyNoMoreInteractions(tx);
    }
}
