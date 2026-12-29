/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.server.mdsal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.opendaylight.yangtools.yang.test.util.YangParserTestUtils.parseYangResources;

import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.mdsal.common.api.ReadFailedException;
import org.opendaylight.mdsal.dom.api.DOMDataBroker;
import org.opendaylight.mdsal.dom.api.DOMDataTreeReadWriteTransaction;
import org.opendaylight.mdsal.dom.api.DOMRpcService;
import org.opendaylight.netconf.api.xml.XmlUtil;
import org.opendaylight.netconf.server.mdsal.operations.CopyConfig;
import org.opendaylight.netconf.server.mdsal.operations.Get;
import org.opendaylight.netconf.server.mdsal.operations.GetConfig;
import org.opendaylight.netconf.test.util.XmlFileLoader;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.netconf.base._1._0.rev110601.SessionIdType;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.util.concurrent.FluentFutures;
import org.opendaylight.yangtools.yang.common.Uint32;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;

@ExtendWith(MockitoExtension.class)
class MdsalNetconfOperationServiceTest {
    private static final SessionIdType SESSION_ID = new SessionIdType(Uint32.valueOf(123));

    private static DatabindContext DATABIND;

    @Mock
    private DOMDataBroker dataBroker;
    @Mock
    private DOMRpcService rpcService;
    @Mock
    private DOMDataTreeReadWriteTransaction rwTx;

    @BeforeAll
    static void beforeAll() {
        DATABIND = DatabindContext.ofModel(parseYangResources(MdsalNetconfOperationServiceTest.class,
            "/yang/mdsal-netconf-mapping-test.yang"));
    }

    @BeforeEach
    void beforeEach() {
        doReturn(null).when(dataBroker).extension(DOMDataTransactionValidator.class);
        doReturn(rwTx).when(dataBroker).newReadWriteTransaction();
        doReturn(true).when(rwTx).cancel();
    }

    @Test
    void closeCancelsOpenCandidateTransaction() throws Exception {
        doReturn(FluentFutures.immediateFluentFuture(Optional.empty()))
            .when(rwTx).read(LogicalDatastoreType.CONFIGURATION, YangInstanceIdentifier.of());

        final var service = new MdsalNetconfOperationService(() -> DATABIND, SESSION_ID, dataBroker, rpcService);
        final var getConfig = service.getNetconfOperations().stream()
            .filter(GetConfig.class::isInstance)
            .findFirst()
            .orElseThrow();

        // Opening a candidate read creates a candidate transaction that remains open for the session
        getConfig.handle(XmlFileLoader.xmlFileToDocument("messages/mapping/getConfig_candidate.xml"), null);
        verify(rwTx, never()).cancel();

        service.close();
        verify(rwTx).cancel();
    }

    @Test
    void getCancelsRunningTransactionOnReadFailure() throws Exception {
        doReturn(FluentFutures.immediateFailedFluentFuture(new ReadFailedException("read failed")))
            .when(rwTx).read(any(), any());

        final var provider = new TransactionProvider(dataBroker, SESSION_ID);
        final var get = new Get(SESSION_ID, () -> DATABIND, provider);
        final var request = XmlFileLoader.xmlFileToDocument("messages/mapping/get.xml");

        assertThrows(IllegalStateException.class, () -> get.handle(request, null));
        verify(rwTx).cancel();
    }

    @Test
    void getConfigRunningCancelsTransactionOnReadFailure() throws Exception {
        doReturn(FluentFutures.immediateFailedFluentFuture(new ReadFailedException("read failed")))
            .when(rwTx).read(any(), any());

        final var provider = new TransactionProvider(dataBroker, SESSION_ID);
        final var getConfig = new GetConfig(SESSION_ID, () -> DATABIND, provider);
        final var request = XmlFileLoader.xmlFileToDocument("messages/mapping/getConfig.xml");

        assertThrows(IllegalStateException.class, () -> getConfig.handle(request, null));
        verify(rwTx).cancel();
    }

    @Test
    void copyConfigRunningCancelsTransactionOnReadFailure(@TempDir final Path tmpDir) throws Exception {
        doReturn(FluentFutures.immediateFailedFluentFuture(new ReadFailedException("read failed")))
            .when(rwTx).read(any(), any());

        final var provider = new TransactionProvider(dataBroker, SESSION_ID);
        final var copyConfig = new CopyConfig(SESSION_ID, () -> DATABIND, provider);
        final var template = XmlFileLoader.fileToString(
            "messages/mapping/copyConfigs/copyConfig_to_file_from_running.xml");
        final var outFile = tmpDir.resolve("copy-config-failure.xml");
        final var request = XmlUtil.readXmlToDocument(template.replaceFirst("URL", outFile.toUri().toString()));

        assertThrows(IllegalStateException.class, () -> copyConfig.handle(request, null));
        verify(rwTx).cancel();
    }

    @Test
    void closeClearsCandidateTransactionReference() {
        final var provider = new TransactionProvider(dataBroker, SESSION_ID);
        assertEquals(rwTx, provider.getOrCreateTransaction());
        assertEquals(Optional.of(rwTx), provider.getCandidateTransaction());

        provider.close();
        verify(rwTx).cancel();
        assertEquals(Optional.empty(), provider.getCandidateTransaction());
    }
}
