/*
 * Copyright (c) 2026 Niraj Bajpai and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.mdsal.spi.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.opendaylight.yangtools.yang.test.util.YangParserTestUtils.parseYang;

import com.google.common.util.concurrent.Futures;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.opendaylight.restconf.api.query.WithDefaultsParam;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.databind.DatabindPath.Data;
import org.opendaylight.yangtools.databind.RequestException;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier.NodeIdentifier;
import org.opendaylight.yangtools.yang.data.api.schema.NormalizedNode;
import org.opendaylight.yangtools.yang.data.spi.node.ImmutableNodes;

class AsyncGetDataProcessorTest {
    private static final DatabindContext DATABIND = DatabindContext.ofModel(parseYang("""
        module defaults-test {
          namespace "urn:defaults:test";
          prefix dt;

          container box {
            leaf default-leaf {
              type string;
              default "def";
            }
            leaf custom-leaf {
              type string;
            }
            leaf state-leaf {
              config false;
              type string;
            }
          }
        }"""));
    private static final QName MODULE_QNAME = QName.create("urn:defaults:test", "defaults-test");
    private static final QName BOX_QNAME = QName.create(MODULE_QNAME, "box");
    private static final QName DEFAULT_LEAF_QNAME = QName.create(BOX_QNAME, "default-leaf");
    private static final QName CUSTOM_LEAF_QNAME = QName.create(BOX_QNAME, "custom-leaf");
    private static final QName STATE_LEAF_QNAME = QName.create(BOX_QNAME, "state-leaf");
    private static final Data BOX_PATH = new Data(DATABIND).enterPath(YangInstanceIdentifier.of(BOX_QNAME));

    @Test
    void configEmptyWithTrimReturnsEmpty() throws Exception {
        final var processor = new AsyncGetDataProcessor(BOX_PATH, WithDefaultsParam.TRIM);
        final var result = processor.config(Futures.immediateFuture(Optional.empty())).get();
        assertEquals(Optional.empty(), result);
    }

    @Test
    void allEmptyConfigWithStateAndTrimReturnsState() throws Exception {
        final NormalizedNode stateNode = ImmutableNodes.newContainerBuilder()
            .withNodeIdentifier(NodeIdentifier.create(BOX_QNAME))
            .withChild(ImmutableNodes.leafNode(STATE_LEAF_QNAME, "running"))
            .build();
        final var processor = new AsyncGetDataProcessor(BOX_PATH, WithDefaultsParam.TRIM);
        final var result = processor.all(
            Futures.immediateFuture(Optional.empty()),
            Futures.immediateFuture(Optional.of(stateNode))).get();
        assertEquals(Optional.of(stateNode), result);
    }

    @Test
    void allBothEmptyWithTrimReturnsEmpty() throws Exception {
        final var processor = new AsyncGetDataProcessor(BOX_PATH, WithDefaultsParam.TRIM);
        final var result = processor.all(
            Futures.immediateFuture(Optional.empty()),
            Futures.immediateFuture(Optional.empty())).get();
        assertEquals(Optional.empty(), result);
    }

    @Test
    void configEmptyWithUnsupportedDefaultsFailsWithRequestException() {
        final var processor = new AsyncGetDataProcessor(BOX_PATH, WithDefaultsParam.REPORT_ALL);
        final var future = processor.config(Futures.immediateFuture(Optional.empty()));
        final var ex = assertThrows(ExecutionException.class, future::get);
        assertInstanceOf(RequestException.class, ex.getCause());
    }

    @Test
    void configWithTrimRemovesDefaultLeaf() throws Exception {
        final NormalizedNode configNode = ImmutableNodes.newContainerBuilder()
            .withNodeIdentifier(NodeIdentifier.create(BOX_QNAME))
            .withChild(ImmutableNodes.leafNode(DEFAULT_LEAF_QNAME, "def"))
            .withChild(ImmutableNodes.leafNode(CUSTOM_LEAF_QNAME, "val"))
            .build();
        final NormalizedNode expected = ImmutableNodes.newContainerBuilder()
            .withNodeIdentifier(NodeIdentifier.create(BOX_QNAME))
            .withChild(ImmutableNodes.leafNode(CUSTOM_LEAF_QNAME, "val"))
            .build();

        final var processor = new AsyncGetDataProcessor(BOX_PATH, WithDefaultsParam.TRIM);
        final var result = processor.config(Futures.immediateFuture(Optional.of(configNode))).get();
        assertEquals(Optional.of(expected), result);
    }
}
