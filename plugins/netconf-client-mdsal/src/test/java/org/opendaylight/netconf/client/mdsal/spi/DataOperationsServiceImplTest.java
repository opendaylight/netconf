/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.client.mdsal.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.opendaylight.mdsal.common.api.LogicalDatastoreType.CONFIGURATION;
import static org.opendaylight.yangtools.yang.test.util.YangParserTestUtils.parseYang;

import com.google.common.util.concurrent.Futures;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.mdsal.dom.spi.DefaultDOMRpcResult;
import org.opendaylight.restconf.api.QueryParameters;
import org.opendaylight.restconf.api.query.ContentParam;
import org.opendaylight.restconf.server.api.DataGetParams;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.databind.DatabindPath.Data;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier.NodeIdentifier;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier.NodeIdentifierWithPredicates;
import org.opendaylight.yangtools.yang.data.spi.node.ImmutableNodes;

@ExtendWith(MockitoExtension.class)
class DataOperationsServiceImplTest {
    private static final DatabindContext DATABIND = DatabindContext.ofModel(parseYang("""
        module cache-test {
          namespace "urn:example:cache-test";
          prefix ct;

          list outer {
            key id;
            leaf id {
              type string;
            }
            list inner {
              key name;
              leaf name {
                type string;
              }
            }
          }
        }"""));
    private static final Data ROOT = new Data(DATABIND);
    private static final QName OUTER_QNAME = QName.create("urn:example:cache-test", "outer");
    private static final QName ID_QNAME = QName.create(OUTER_QNAME, "id");
    private static final QName INNER_QNAME = QName.create(OUTER_QNAME, "inner");
    private static final QName NAME_QNAME = QName.create(OUTER_QNAME, "name");
    private static final DataGetParams CONFIG_PARAMS = DataGetParams.of(QueryParameters.of(ContentParam.CONFIG));

    @Mock
    private DataStoreService dataStoreService;

    @Test
    void listItemReadDoesNotPopulateReadListCache() throws Exception {
        final var service = new DataOperationsServiceImpl(dataStoreService);
        final var itemIid = YangInstanceIdentifier.of(
            new NodeIdentifier(OUTER_QNAME),
            NodeIdentifierWithPredicates.of(OUTER_QNAME, ID_QNAME, "item-1"));
        final var itemEntry = ImmutableNodes.newMapEntryBuilder()
            .withNodeIdentifier(NodeIdentifierWithPredicates.of(OUTER_QNAME, ID_QNAME, "item-1"))
            .withChild(ImmutableNodes.leafNode(ID_QNAME, "item-1"))
            .build();
        doReturn(Futures.immediateFuture(Optional.of(itemEntry)))
            .when(dataStoreService).get(CONFIGURATION, itemIid, List.of());

        service.getData(ROOT.enterPath(itemIid), CONFIG_PARAMS).get(2, TimeUnit.SECONDS);

        assertEquals(0, service.readListCacheSize());
    }

    @Test
    void wholeListCacheIsConsumedOnDeleteAndBounded() throws Exception {
        final var service = new DataOperationsServiceImpl(dataStoreService);
        final var innerEntry = ImmutableNodes.newMapEntryBuilder()
            .withNodeIdentifier(NodeIdentifierWithPredicates.of(INNER_QNAME, NAME_QNAME, "k"))
            .withChild(ImmutableNodes.leafNode(NAME_QNAME, "k"))
            .build();
        final var innerList = ImmutableNodes.newSystemMapBuilder()
            .withNodeIdentifier(new NodeIdentifier(INNER_QNAME))
            .withChild(innerEntry)
            .build();

        doReturn(Futures.immediateFuture(Optional.of(innerList)))
            .when(dataStoreService).get(eq(CONFIGURATION), any(), eq(List.of()));
        doReturn(Futures.immediateFuture(new DefaultDOMRpcResult()))
            .when(dataStoreService).delete(any());

        // Single whole-list read caches and delete consumes it
        final var firstListIid = YangInstanceIdentifier.of(
            new NodeIdentifier(OUTER_QNAME),
            NodeIdentifierWithPredicates.of(OUTER_QNAME, ID_QNAME, "0"),
            new NodeIdentifier(INNER_QNAME));
        final var firstListPath = ROOT.enterPath(firstListIid);
        service.getData(firstListPath, CONFIG_PARAMS).get(2, TimeUnit.SECONDS);
        assertEquals(1, service.readListCacheSize());

        service.deleteData(firstListPath).get(2, TimeUnit.SECONDS);
        assertEquals(0, service.readListCacheSize());

        // Exceeding maximum cache size must stay bounded
        final int reads = DataOperationsServiceImpl.READ_LIST_CACHE_MAX_SIZE + 50;
        for (int i = 0; i < reads; i++) {
            final var iid = YangInstanceIdentifier.of(
                new NodeIdentifier(OUTER_QNAME),
                NodeIdentifierWithPredicates.of(OUTER_QNAME, ID_QNAME, "outer-" + i),
                new NodeIdentifier(INNER_QNAME));
            service.getData(ROOT.enterPath(iid), CONFIG_PARAMS).get(2, TimeUnit.SECONDS);
        }
        assertTrue(service.readListCacheSize() <= DataOperationsServiceImpl.READ_LIST_CACHE_MAX_SIZE);
    }
}
