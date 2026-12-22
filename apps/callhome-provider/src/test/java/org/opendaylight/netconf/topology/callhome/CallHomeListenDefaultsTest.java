/*
 * Copyright (c) 2026 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.opendaylight.mdsal.binding.api.DataBroker;
import org.opendaylight.mdsal.binding.testutils.DataBrokerTestModule;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.inet.types.rev130715.IpAddress;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.inet.types.rev130715.Ipv4Address;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.inet.types.rev130715.PortNumber;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.netconf.client.rev251204.netconf.client.listen.stack.grouping.transport.SshBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.netconf.client.rev251204.netconf.client.listen.stack.grouping.transport.ssh.ssh.TcpServerParametersBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.tcp.server.rev241010.tcp.server.grouping.LocalBindBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.NetconfCallhomeServer;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.Global;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.GlobalBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.global.Endpoints;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.global.EndpointsBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.global.endpoints.EndpointBuilder;
import org.opendaylight.yangtools.binding.DataObject;
import org.opendaylight.yangtools.binding.DataObjectIdentifier;
import org.opendaylight.yangtools.binding.util.BindingMap;
import org.opendaylight.yangtools.yang.common.Uint16;

class CallHomeListenDefaultsTest {
    private static final DataObjectIdentifier<Global> GLOBAL =
        DataObjectIdentifier.builder(NetconfCallhomeServer.class).child(Global.class).build();
    private static final DataObjectIdentifier<Endpoints> ENDPOINTS = GLOBAL.toBuilder().child(Endpoints.class).build();

    private final DataBroker dataBroker = DataBrokerTestModule.dataBroker();

    /**
     * With no configuration at all, the default SSH and TLS endpoints are written.
     */
    @Test
    void seedWritesDefaultsWhenAbsent() throws Exception {
        assertTrue(CallHomeListenDefaults.seed(dataBroker).get());

        final var endpoints = readEndpoints();
        assertEquals(CallHomeListenDefaults.defaultEndpoints(), endpoints);
        assertEquals(2, endpoints.nonnullEndpoint().size());
    }

    /**
     * Seeding keeps the other content of the {@code global} container.
     */
    @Test
    void seedKeepsOtherGlobalContent() throws Exception {
        write(GLOBAL, new GlobalBuilder().setAcceptAllSshKeys(true).build());

        assertTrue(CallHomeListenDefaults.seed(dataBroker).get());

        final var global = read(GLOBAL);
        assertEquals(Boolean.TRUE, global.getAcceptAllSshKeys());
        assertEquals(CallHomeListenDefaults.defaultEndpoints(), global.getEndpoints());
    }

    /**
     * Existing endpoints are left untouched, even when they configure only one transport.
     */
    @Test
    void seedLeavesExistingEndpointsUntouched() throws Exception {
        final var existing = new EndpointsBuilder()
            .setEndpoint(BindingMap.of(new EndpointBuilder()
                .setName("custom")
                .setTransport(new SshBuilder()
                    .setSsh(new org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.netconf.client
                        .rev251204.netconf.client.listen.stack.grouping.transport.ssh.SshBuilder()
                        .setTcpServerParameters(new TcpServerParametersBuilder()
                            .setLocalBind(BindingMap.of(new LocalBindBuilder()
                                .setLocalAddress(new IpAddress(new Ipv4Address("127.0.0.1")))
                                .setLocalPort(new PortNumber(Uint16.valueOf(5555)))
                                .build()))
                            .build())
                        .build())
                    .build())
                .build()))
            .build();
        write(ENDPOINTS, existing);

        assertFalse(CallHomeListenDefaults.seed(dataBroker).get());
        assertEquals(existing, readEndpoints());
    }

    private Endpoints readEndpoints() throws Exception {
        return read(ENDPOINTS);
    }

    private <T extends DataObject> T read(final DataObjectIdentifier<T> path)
            throws Exception {
        try (var tx = dataBroker.newReadOnlyTransaction()) {
            return tx.read(LogicalDatastoreType.CONFIGURATION, path).get().orElseThrow();
        }
    }

    private <T extends DataObject> void write(final DataObjectIdentifier<T> path,
            final T data) throws Exception {
        final var tx = dataBroker.newWriteOnlyTransaction();
        tx.mergeParentStructurePut(LogicalDatastoreType.CONFIGURATION, path, data);
        tx.commit().get();
    }
}
