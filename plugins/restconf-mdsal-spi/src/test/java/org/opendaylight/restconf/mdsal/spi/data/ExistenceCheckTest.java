/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.mdsal.spi.data;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.mdsal.dom.api.DOMDataTreeReadOperations;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;

@ExtendWith(MockitoExtension.class)
class ExistenceCheckTest {
    @Mock
    private DatabindContext databind;
    @Mock
    private DOMDataTreeReadOperations tx;

    @Test
    void emptyChildrenCompletesImmediately() throws Exception {
        final var future = ExistenceCheck.start(databind, tx, LogicalDatastoreType.CONFIGURATION,
            YangInstanceIdentifier.of(), false, List.of());

        assertTrue(future.isDone());
        assertFalse(future.get(1, TimeUnit.SECONDS) instanceof ExistenceCheck.Conflict);
        verifyNoInteractions(tx);
    }
}
