/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server;

import java.util.concurrent.atomic.AtomicReference;
import org.mockito.stubbing.Answer;
import org.opendaylight.restconf.api.ConsumableBody;
import org.opendaylight.restconf.server.api.ServerRequest;
import org.opendaylight.restconf.server.api.testlib.AbstractJukeboxTest;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.databind.DatabindPath.Data;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;
import org.opendaylight.yangtools.yang.data.api.schema.ContainerNode;
import org.opendaylight.yangtools.yang.data.api.schema.LeafNode;

final class JukeboxFixtures extends AbstractJukeboxTest {
    @FunctionalInterface
    interface BodyParser<B extends ConsumableBody, T> {
        T parse(B body) throws Exception;
    }

    static final DatabindContext DATABIND = JUKEBOX_DATABIND;
    static final QName JUKEBOX = JUKEBOX_QNAME;
    static final QName PLAYER = PLAYER_QNAME;
    static final QName GAP = GAP_QNAME;
    static final QName PLAYLIST = PLAYLIST_QNAME;
    static final LeafNode<?> GAP_LEAF_NODE = GAP_LEAF;
    static final ContainerNode PLAYER_CONTAINER = CONT_PLAYER;
    static final ContainerNode EMPTY_JUKEBOX_NODE = EMPTY_JUKEBOX;
    static final Data JUKEBOX_DATA_PATH = JUKEBOX_PATH;
    static final Data GAP_DATA_PATH = GAP_PATH;

    private JukeboxFixtures() {
        // utility class
    }

    static Data dataPath(final YangInstanceIdentifier path) {
        return jukeboxPath(path);
    }

    @SuppressWarnings("unchecked")
    static <B extends ConsumableBody, T> Answer<Void> answerAndParse(final Class<B> bodyClass, final int bodyIndex,
        final BodyParser<B, T> parser, final AtomicReference<T> target, final Object result) {
        return invocation -> {
            final var body = invocation.getArgument(bodyIndex, bodyClass);
            target.set(parser.parse(body));
            invocation.getArgument(0, ServerRequest.class).completeWith(result);
            return null;
        };
    }
}