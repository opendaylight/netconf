/*
 * Copyright (c) 2023 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.AdditionalAnswers.answer;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.common.util.concurrent.ListenableFuture;
import io.netty.channel.Channel;
import java.lang.annotation.Annotation;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.List;
import org.eclipse.jdt.annotation.NonNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.opendaylight.mdsal.binding.api.DataObjectDeleted;
import org.opendaylight.mdsal.binding.api.DataObjectModification;
import org.opendaylight.mdsal.binding.api.DataObjectWritten;
import org.opendaylight.mdsal.binding.api.DataTreeModification;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.netconf.client.NetconfClientSession;
import org.opendaylight.netconf.client.NetconfClientSessionListener;
import org.opendaylight.netconf.client.mdsal.api.NegotiatedSshAlg;
import org.opendaylight.netconf.shaded.sshd.client.session.ClientSession;
import org.opendaylight.netconf.topology.spi.CallHomeSessionInitializer;
import org.opendaylight.netconf.topology.spi.CallHomeTopologyService;
import org.opendaylight.netconf.transport.ssh.SSHNegotiatedAlgListener;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.device.rev251205.connection.parameters.protocol.specification.SshCase;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.device.rev251205.connection.parameters.protocol.specification.ssh._case.SshTransportParameters;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.topology.rev251205.NetconfNodeAugment;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.NetconfCallhomeServer;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.AllowedDevices;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.allowed.devices.Device;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.allowed.devices.DeviceKey;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.topology.Node;
import org.opendaylight.yangtools.binding.DataObjectIdentifier;
import org.opendaylight.yangtools.concepts.Registration;

@ExtendWith(MockitoExtension.class)
class CallHomeMountServiceTest {

    private static final SocketAddress SOCKET_ADDRESS = new InetSocketAddress("127.0.0.1", 12345);
    private static final String ID1 = "id1";
    private static final String ID2 = "id2";
    private static final DataObjectIdentifier<Device> IDENTIFIER =
        DataObjectIdentifier.builder(NetconfCallhomeServer.class)
            .child(AllowedDevices.class)
            .child(Device.class, new DeviceKey(ID1))
            .build();

    @Mock
    private CallHomeTopologyService topologyService;
    @Mock
    private NetconfClientSessionListener sessionListener;
    @Mock
    private SSHNegotiatedAlgListener algListener;
    @Mock
    private NegotiatedSshAlg sshAlg;
    @Mock
    private ClientSession sshSession;
    @Mock
    private Channel nettyChannel;
    @Mock
    private CallHomeTlsAuthProvider tlsAuthProvider;
    @Mock
    private CallHomeStatusRecorder statusRecorder;
    @Mock
    private Registration registration1;
    @Mock
    private Registration registration2;

    private CallHomeMountService service;
    private ListenableFuture<NetconfClientSession> netconfSessionFuture;
    private Node node1;

    @BeforeEach
    void beforeEach() {
        service = new CallHomeMountService(topologyService, defaultConfig());
    }

    @Test
    void sshSessionContextManager() {
        enableOnlyNodeId1();
        doReturn(SOCKET_ADDRESS).when(sshSession).getRemoteAddress();
        final var sshSessionContextManager = service.createSshSessionContextManager();

        // id 1 -- netconf layer created
        final var context = sshSessionContextManager.createContext(ID1, sshSession, sshAlg);
        assertNotNull(context);
        assertEquals(ID1, context.id());
        assertEquals(SOCKET_ADDRESS, context.remoteAddress());
        assertSame(sshSession, context.sshSession());
        assertSame(sessionListener, context.netconfSessionListener());
        assertNotNull(context.settableFuture());
        assertSame(netconfSessionFuture, context.settableFuture());
        // id 2 -- netconf layer omitted
        assertNull(sshSessionContextManager.createContext(ID2, sshSession, sshAlg));

        // verify that node is enabled with SSH
        verify(topologyService, times(1)).enableCallHomeNode(eq(node1), eq(sshAlg), any());

        // remove context
        sshSessionContextManager.remove(ID1);
        verify(registration1).close();
    }

    @Test
    void tlsSessionContextManager() {
        enableOnlyNodeId1();
        doReturn(SOCKET_ADDRESS).when(nettyChannel).remoteAddress();
        final var tlsSessionContextManager = service.createTlsSessionContextManager(tlsAuthProvider, statusRecorder);

        // id 1 -- netconf layer created
        final var context = tlsSessionContextManager.createContext(ID1, nettyChannel);
        assertNotNull(context);
        assertEquals(ID1, context.id());
        assertSame(nettyChannel, context.nettyChannel());
        assertSame(sessionListener, context.netconfSessionListener());
        assertNotNull(context.settableFuture());
        assertSame(netconfSessionFuture, context.settableFuture());
        // id 2 -- netconf layer omitted
        assertNull(tlsSessionContextManager.createContext(ID2, nettyChannel));

        // verify that node is enabled with TLS
        verify(topologyService, times(1)).enableCallHomeNode(eq(node1), eq(null), any());

        // remove context
        tlsSessionContextManager.remove(ID1);
        verify(registration1).close();
    }

    /**
     * Closing the SSH session context manager disables the nodes of its contexts, which are not disabled again when
     * the service is closed.
     */
    @Test
    void sshSessionContextManagerCloseDisablesNodes() throws Exception {
        enableOnlyNodeId1();
        doReturn(SOCKET_ADDRESS).when(sshSession).getRemoteAddress();
        final var sshSessionContextManager = service.createSshSessionContextManager();
        sshSessionContextManager.register(sshSessionContextManager.createContext(ID1, sshSession, sshAlg));

        sshSessionContextManager.close();
        verify(registration1).close();

        // the node is not disabled again
        service.close();
        verify(registration1).close();
    }

    /**
     * Closing the TLS session context manager disables the nodes of its contexts, which are not disabled again when
     * the service is closed.
     */
    @Test
    void tlsSessionContextManagerCloseDisablesNodes() throws Exception {
        enableOnlyNodeId1();
        doReturn(SOCKET_ADDRESS).when(nettyChannel).remoteAddress();
        final var tlsSessionContextManager = service.createTlsSessionContextManager(tlsAuthProvider, statusRecorder);
        tlsSessionContextManager.register(tlsSessionContextManager.createContext(ID1, nettyChannel));

        tlsSessionContextManager.close();
        verify(registration1).close();

        // the node is not disabled again
        service.close();
        verify(registration1).close();
    }

    /**
     * Closing the service disables the nodes which are still enabled.
     */
    @Test
    void closeDisablesRemainingNodes() {
        enableOnlyNodeId1();
        doReturn(SOCKET_ADDRESS).when(sshSession).getRemoteAddress();
        assertNotNull(service.createSshSessionContextManager().createContext(ID1, sshSession, sshAlg));

        service.close();
        verify(registration1).close();
    }

    @Test
    void testDeletingDeviceFromTopologyAfterModification() {
        enableOnlyNodeId1();
        doReturn(SOCKET_ADDRESS).when(sshSession).getRemoteAddress();
        assertNotNull(service.createSshSessionContextManager().createContext(ID1, sshSession, sshAlg));
        final var mockDeviceBeforeAddition = createMockDevice(ID1);
        final DataObjectWritten<Device> mockObjectWritten = mock();

        // modification of overriding device inside 'allowed-devices' container
        when(mockObjectWritten.dataBefore()).thenReturn(mockDeviceBeforeAddition);
        service.onAllowedDevicesChanged(List.of(new CustomTreeModification(LogicalDatastoreType.CONFIGURATION,
            IDENTIFIER, mockObjectWritten)));
        verify(registration1).close();

        // modification of deleting device from 'allowed-devices' container
        final DataObjectDeleted<Device> mockObjectDeleted = mock();
        when(mockObjectDeleted.dataBefore()).thenReturn(mockDeviceBeforeAddition);
        service.onAllowedDevicesChanged(List.of(
            new CustomTreeModification(LogicalDatastoreType.CONFIGURATION, IDENTIFIER, mockObjectDeleted)));
        // the node has already been disabled
        verify(registration1).close();
    }

    @Test
    void testDeletingMultipleDevices() {
        // Stand in for the topology: accept both devices, invoking the initializer as the topology does
        doAnswer(answer((final Node node, final NegotiatedSshAlg alg, final CallHomeSessionInitializer init) -> {
            init.initialize(sessionListener);
            return ID1.equals(node.requireNodeId().getValue()) ? registration1 : registration2;
        })).when(topologyService)
            .enableCallHomeNode(any(Node.class), eq(sshAlg), any(CallHomeSessionInitializer.class));
        doReturn(SOCKET_ADDRESS).when(sshSession).getRemoteAddress();
        final var sshSessionContextManager = service.createSshSessionContextManager();
        assertNotNull(sshSessionContextManager.createContext(ID1, sshSession, sshAlg));
        assertNotNull(sshSessionContextManager.createContext(ID2, sshSession, sshAlg));

        final var mockDevice1 = createMockDevice(ID1);
        final var mockDevice2 = createMockDevice(ID2);

        // Mock DataObjectDeleted for each device
        final DataObjectDeleted<Device> mockModification1 = mock();
        final DataObjectDeleted<Device> mockModification2 = mock();

        when(mockModification1.dataBefore()).thenReturn(mockDevice1);

        when(mockModification2.dataBefore()).thenReturn(mockDevice2);

        service.onAllowedDevicesChanged(List.of(
            new CustomTreeModification(LogicalDatastoreType.CONFIGURATION, IDENTIFIER, mockModification1),
            new CustomTreeModification(LogicalDatastoreType.CONFIGURATION, IDENTIFIER, mockModification2)
        ));

        verify(registration1).close();
        verify(registration2).close();
    }

    @Test
    void createContextAppliesConfiguredSshTransportParameters() {
        service = new CallHomeMountService(topologyService,
            config("curve25519-sha256", "hmac-sha2-256", "aes256-ctr", "ssh-ed25519"));
        enableOnlyNodeId1();
        doReturn(SOCKET_ADDRESS).when(sshSession).getRemoteAddress();

        assertNotNull(service.createSshSessionContextManager().createContext(ID1, sshSession, sshAlg));

        final var params = sshTransportParametersOf(node1);
        assertEquals(1, params.getKeyExchange().getKeyExchangeAlg().size());
        assertEquals(1, params.getMac().getMacAlg().size());
        assertEquals(1, params.getEncryption().getEncryptionAlg().size());
        assertEquals(1, params.getHostKey().getHostKeyAlg().size());
    }

    @Test
    void onEndpointsChangedRecomputesTransportParameters() {
        service = new CallHomeMountService(topologyService, config("", "", "aes256-ctr, aes128-ctr", ""));
        enableOnlyNodeId1();
        doReturn(SOCKET_ADDRESS).when(sshSession).getRemoteAddress();

        // a datastore notification triggers recomputation of the SSH algorithms
        service.onEndpointsChanged(List.of());

        assertNotNull(service.createSshSessionContextManager().createContext(ID1, sshSession, sshAlg));
        assertEquals(2, sshTransportParametersOf(node1).getEncryption().getEncryptionAlg().size());
    }

    private static SshTransportParameters sshTransportParametersOf(final Node node) {
        final var protocol = node.augmentation(NetconfNodeAugment.class).getNetconfNode().getProtocol();
        return ((SshCase) protocol.getSpecification()).getSshTransportParameters();
    }

    private void enableOnlyNodeId1() {
        /*
         * Stand in for the topology: accept the device with ID1, invoking the initializer as the topology does, and
         * reject any other device.
         */
        doAnswer(answer((final Node node, final NegotiatedSshAlg alg, final CallHomeSessionInitializer init) -> {
            node1 = node;
            if (ID1.equals(node.requireNodeId().getValue())) {
                netconfSessionFuture = init.initialize(sessionListener);
                return registration1;
            }
            netconfSessionFuture = null;
            return null;
        })).when(topologyService).enableCallHomeNode(any(Node.class), any(), any(CallHomeSessionInitializer.class));
    }

    private static Device createMockDevice(final String deviceId) {
        final var device = mock(Device.class);
        when(device.getUniqueId()).thenReturn(deviceId);
        return device;
    }

    private static CallHomeMountService.Configuration defaultConfig() {
        return config("", "", "", "");
    }

    private static CallHomeMountService.Configuration config(final String keyExchange, final String macs,
            final String encryption, final String hostKeys) {
        return new CallHomeMountService.Configuration() {
            @Override
            public String host() {
                return "0.0.0.0";
            }

            @Override
            public int ssh$_$port() {
                return 4334;
            }

            @Override
            public int tls$_$port() {
                return 4335;
            }

            @Override
            public int connection$_$timeout$_$millis() {
                return 10_000;
            }

            @Override
            public int max$_$connections() {
                return 64;
            }

            @Override
            public int keep$_$alive$_$delay() {
                return 120;
            }

            @Override
            public int request$_$timeout$_$millis() {
                return 60000;
            }

            @Override
            public int min$_$backoff$_$millis() {
                return 2000;
            }

            @Override
            public int max$_$backoff$_$millis() {
                return 1800000;
            }

            @Override
            public double backoff$_$multiplier() {
                return 1.5;
            }

            @Override
            public double backoff$_$jitter() {
                return 0.1;
            }

            @Override
            public int concurrent$_$rpc$_$limit() {
                return 0;
            }

            @Override
            public int max$_$connection$_$attempts() {
                return 0;
            }

            @Override
            public boolean schemaless() {
                return false;
            }

            @Override
            public int actor$_$response$_$wait$_$time() {
                return 5;
            }

            @Override
            public boolean lock$_$datastore() {
                return true;
            }

            @Override
            public boolean reconnect$_$on$_$changed$_$schema() {
                return false;
            }

            @Override
            public String key$_$exchange() {
                return keyExchange;
            }

            @Override
            public String macs() {
                return macs;
            }

            @Override
            public String encryption() {
                return encryption;
            }

            @Override
            public String host$_$keys() {
                return hostKeys;
            }

            @Override
            public Class<? extends Annotation> annotationType() {
                return null;
            }
        };
    }

    private record CustomTreeModification(LogicalDatastoreType datastore, DataObjectIdentifier<Device> path,
        DataObjectModification<Device> rootNode) implements DataTreeModification<Device> {

        @Override
        public DataObjectModification<Device> getRootNode() {
            return rootNode;
        }

        @Override
        public LogicalDatastoreType datastore() {
            return datastore;
        }

        @Override
        public @NonNull DataObjectIdentifier<Device> path() {
            return path;
        }
    }
}
