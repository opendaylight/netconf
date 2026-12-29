/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.mdsal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.opendaylight.restconf.api.ApiPath;
import org.opendaylight.restconf.server.api.JsonPatchBody;
import org.opendaylight.restconf.server.spi.ApiPathNormalizer;
import org.opendaylight.restconf.server.spi.DefaultResourceContext;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.yang.common.Empty;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.common.Uint32;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier.NodeIdentifier;
import org.opendaylight.yangtools.yang.data.spi.node.ImmutableNodes;
import org.opendaylight.yangtools.yang.test.util.YangParserTestUtils;

class JsonPatchBodyDeferredValueTest {
    @Test
    void deferredValuePrimitivesAndEscapedStrings() throws Exception {
        final var databind = DatabindContext.ofModel(YangParserTestUtils.parseYang("""
            module patch-primitives {
              namespace "urn:example:patch-primitives";
              prefix pp;
              container cfg {
                leaf port {
                  type uint32;
                }
                leaf enabled {
                  type boolean;
                }
                leaf flag {
                  type empty;
                }
                leaf label {
                  type string;
                }
                leaf-list nums {
                  type uint32;
                }
              }
            }"""));
        final var path = new ApiPathNormalizer(databind).normalizeDataPath(ApiPath.parse("patch-primitives:cfg"));
        final var patchJson = """
            {
              "ietf-yang-patch:yang-patch": {
                "patch-id": "primitives-patch",
                "edit": [
                  {
                    "edit-id": "edit1",
                    "value": {
                      "patch-primitives:cfg": {
                        "port": 8080,
                        "enabled": true,
                        "flag": [null],
                        "label": "a \\"quoted\\" \\\\ value",
                        "nums": [1, 2]
                      }
                    },
                    "target": "/",
                    "operation": "replace"
                  }
                ]
              }
            }""";

        try (var body = new JsonPatchBody(new ByteArrayInputStream(patchJson.getBytes(StandardCharsets.UTF_8)))) {
            final var patchContext = body.toPatchContext(new DefaultResourceContext(path));
            final var ns = "urn:example:patch-primitives";
            assertEquals(ImmutableNodes.newContainerBuilder()
                .withNodeIdentifier(new NodeIdentifier(QName.create(ns, "cfg")))
                .withChild(ImmutableNodes.leafNode(QName.create(ns, "port"), Uint32.valueOf(8080)))
                .withChild(ImmutableNodes.leafNode(QName.create(ns, "enabled"), Boolean.TRUE))
                .withChild(ImmutableNodes.leafNode(QName.create(ns, "flag"), Empty.value()))
                .withChild(ImmutableNodes.leafNode(QName.create(ns, "label"), "a \"quoted\" \\ value"))
                .withChild(ImmutableNodes.newSystemLeafSetBuilder()
                    .withNodeIdentifier(new NodeIdentifier(QName.create(ns, "nums")))
                    .withChildValue(Uint32.ONE)
                    .withChildValue(Uint32.TWO)
                    .build())
                .build(), patchContext.entities().getFirst().getNode());
        }
    }
}
