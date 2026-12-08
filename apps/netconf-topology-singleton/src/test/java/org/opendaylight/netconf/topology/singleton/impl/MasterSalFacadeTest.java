/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.singleton.impl;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.google.common.collect.ImmutableMap;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.typesafe.config.ConfigFactory;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.actor.Status;
import org.apache.pekko.testkit.TestProbe;
import org.apache.pekko.testkit.javadsl.TestKit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.verification.VerificationMode;
import org.opendaylight.mdsal.binding.api.DataBroker;
import org.opendaylight.mdsal.binding.api.TransactionChain;
import org.opendaylight.mdsal.binding.api.WriteTransaction;
import org.opendaylight.mdsal.common.api.CommitInfo;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.mdsal.dom.api.DOMDataBroker;
import org.opendaylight.mdsal.dom.api.DOMDataTreeReadTransaction;
import org.opendaylight.mdsal.dom.api.DOMMountPoint;
import org.opendaylight.mdsal.dom.api.DOMMountPointService;
import org.opendaylight.mdsal.dom.api.DOMMountPointService.DOMMountPointBuilder;
import org.opendaylight.mdsal.dom.api.DOMNotification;
import org.opendaylight.mdsal.dom.api.DOMNotificationListener;
import org.opendaylight.mdsal.dom.api.DOMNotificationService;
import org.opendaylight.mdsal.dom.api.DOMRpcService;
import org.opendaylight.netconf.client.mdsal.NetconfDeviceCapabilities;
import org.opendaylight.netconf.client.mdsal.NetconfDeviceSchema;
import org.opendaylight.netconf.client.mdsal.api.DeviceNetconfSchemaProvider;
import org.opendaylight.netconf.client.mdsal.api.NetconfSessionPreferences;
import org.opendaylight.netconf.client.mdsal.api.RemoteDeviceId;
import org.opendaylight.netconf.client.mdsal.api.RemoteDeviceServices;
import org.opendaylight.netconf.client.mdsal.api.RemoteDeviceServices.Rpcs;
import org.opendaylight.netconf.client.mdsal.spi.AbstractDataStore;
import org.opendaylight.netconf.client.mdsal.spi.DataStoreService;
import org.opendaylight.netconf.client.mdsal.spi.NetconfDeviceDataBroker;
import org.opendaylight.netconf.topology.singleton.impl.actors.NetconfNodeActor;
import org.opendaylight.netconf.topology.singleton.impl.utils.NetconfTopologySetup;
import org.opendaylight.netconf.topology.singleton.messages.CreateInitialMasterActorData;
import org.opendaylight.netconf.topology.singleton.messages.MasterActorDataInitialized;
import org.opendaylight.restconf.mdsal.spi.DOMServerStrategy;
import org.opendaylight.restconf.server.api.DataGetResult;
import org.opendaylight.restconf.server.api.testlib.CompletingServerRequest;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.netconf.base._1._0.rev110601.SessionIdType;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.device.rev251205.ConnectionOper.ConnectionStatus;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.device.rev251205.credentials.Credentials;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.topology.rev251205.netconf.node.augment.NetconfNode;
import org.opendaylight.yangtools.binding.DataObject;
import org.opendaylight.yangtools.binding.DataObjectIdentifier;
import org.opendaylight.yangtools.concepts.ObjectRegistration;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.databind.RequestException;
import org.opendaylight.yangtools.yang.common.Empty;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.common.Uint32;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier.NodeIdentifier;
import org.opendaylight.yangtools.yang.data.spi.node.ImmutableNodes;
import org.opendaylight.yangtools.yang.model.api.SchemaContext;
import org.opendaylight.yangtools.yang.model.api.stmt.SchemaNodeIdentifier.Absolute;
import org.opendaylight.yangtools.yang.test.util.YangParserTestUtils;

/**
 * Verifies that the master mount point is only registered after {@link CreateInitialMasterActorData} has been
 * processed by the master actor, so that no request on it can reach the master actor while its
 * {@code dataStoreService} is still {@code null}, and that no mount point stays registered for a connection
 * which went away in the meantime.
 */
@ExtendWith(MockitoExtension.class)
class MasterSalFacadeTest {
    // Run everything, including MasterSalFacade's callbacks on actorSystem.dispatcher(), on the calling thread. A
    // TestProbe reply then completes the mount registration before it returns, so no test has to wait for it.
    private static final ActorSystem SYSTEM = ActorSystem.create("MasterSalFacadeTest", ConfigFactory.parseString(
        "pekko.actor.default-dispatcher.type = org.apache.pekko.testkit.CallingThreadDispatcherConfigurator")
        .withFallback(ConfigFactory.load()));
    private static final DatabindContext DATABIND = DatabindContext.ofModel(YangParserTestUtils.parseYang("""
        module foo {
          namespace "urn:foo";
          prefix foo;
        }"""));
    private static final Absolute NOTIFICATION_TYPE = Absolute.of(QName.create("urn:foo", "notif"));
    private static final String MASTER_ADDRESS = "pekko://MasterSalFacadeTest@127.0.0.1:2550";

    @Mock
    private DataBroker dataBroker;
    @Mock
    private TransactionChain txChain;
    @Mock
    private WriteTransaction writeTx;
    @Mock
    private DOMMountPointService mountPointService;
    @Mock
    private DOMMountPointBuilder mountPointBuilder;
    @Mock
    private ObjectRegistration<DOMMountPoint> mountPointRegistration;
    @Mock
    private Credentials credentials;
    @Mock
    private Rpcs.Normalized rpcs;
    @Mock
    private DOMRpcService rpcService;
    @Mock
    private DeviceNetconfSchemaProvider deviceSchemaProvider;
    @Mock
    private DOMNotification notification;
    @Mock
    private DOMNotificationListener notificationListener;

    private RemoteDeviceId id;
    private TestProbe masterActor;
    private TestableMasterSalFacade facade;
    private NetconfDeviceSchema deviceSchema;
    private NetconfSessionPreferences sessionPreferences;
    private RemoteDeviceServices services;

    @AfterAll
    static void staticTearDown() {
        TestKit.shutdownActorSystem(SYSTEM, true);
    }

    @BeforeEach
    void beforeEach() {
        id = new RemoteDeviceId("dev1", InetSocketAddress.createUnresolved("localhost", 17830));
        masterActor = new TestProbe(SYSTEM);

        doReturn(txChain).when(dataBroker).createMergingTransactionChain();
        // Complete the transaction chain once it is closed, so that MasterSalFacade.close() does not block
        final var chainCallback = new AtomicReference<FutureCallback<Empty>>();
        lenient().doAnswer(invocation -> {
            chainCallback.set(invocation.getArgument(0));
            return null;
        }).when(txChain).addCallback(any(FutureCallback.class));
        lenient().doAnswer(invocation -> {
            chainCallback.get().onSuccess(Empty.value());
            return null;
        }).when(txChain).close();
        lenient().doReturn(writeTx).when(txChain).newWriteOnlyTransaction();
        lenient().doReturn(CommitInfo.emptyFluentFuture()).when(writeTx).commit();
        lenient().doReturn(mountPointBuilder).when(mountPointService)
            .createMountPoint(any(YangInstanceIdentifier.class));
        lenient().doReturn(mountPointBuilder).when(mountPointBuilder).addService(notNull(), notNull());
        lenient().doReturn(mountPointRegistration).when(mountPointBuilder).register();

        facade = new TestableMasterSalFacade(id, credentials, SYSTEM, masterActor.ref(), Duration.ofSeconds(5),
            mountPointService, dataBroker, false);
        deviceSchema = new NetconfDeviceSchema(DATABIND, NetconfDeviceCapabilities.empty());
        sessionPreferences = new NetconfSessionPreferences(ImmutableMap.of(), ImmutableMap.of(),
            new SessionIdType(Uint32.ONE));
        lenient().doReturn(rpcService).when(rpcs).domRpcService();
        services = new RemoteDeviceServices(rpcs, null);
    }

    @AfterEach
    void afterEach() {
        facade.close();
        SYSTEM.stop(masterActor.ref());
    }

    @Test
    void testMountRegistrationWaitsForMasterInit() {
        facade.onDeviceConnected(deviceSchema, sessionPreferences, services, null);

        // The master actor must initialize its data first, nothing may be registered until then.
        masterActor.expectMsgClass(CreateInitialMasterActorData.class);
        verify(mountPointService, never()).createMountPoint(any(YangInstanceIdentifier.class));
        verifyConnectedWritten(never());

        masterActor.reply(new MasterActorDataInitialized());

        // Only now should the mount point be registered, and the device reported as connected.
        verify(mountPointBuilder).register();
        verifyConnectedWritten(times(1));
    }

    @Test
    void testDisconnectDuringMasterInitSkipsRegistration() {
        facade.onDeviceConnected(deviceSchema, sessionPreferences, services, null);
        masterActor.expectMsgClass(CreateInitialMasterActorData.class);

        // The device goes away while the master actor is still initializing, before anything was registered.
        facade.onDeviceDisconnected();
        masterActor.reply(new MasterActorDataInitialized());

        // The late initialization must not register a mount point nobody would unregister, nor report the device as
        // connected.
        verify(mountPointService, never()).createMountPoint(any(YangInstanceIdentifier.class));
        verifyConnectedWritten(never());
    }

    @Test
    void testDisconnectDuringRegistrationUnregisters() {
        // The device goes away while the mount point is being registered, when there is nothing to unregister yet.
        doAnswer(invocation -> {
            facade.onDeviceDisconnected();
            return mountPointBuilder;
        }).when(mountPointService).createMountPoint(any(YangInstanceIdentifier.class));

        facade.onDeviceConnected(deviceSchema, sessionPreferences, services, null);
        masterActor.expectMsgClass(CreateInitialMasterActorData.class);
        masterActor.reply(new MasterActorDataInitialized());

        // The registration must notice it has been superseded and undo itself.
        verify(mountPointBuilder).register();
        verify(mountPointRegistration).close();
        verifyConnectedWritten(never());
    }

    @Test
    void testCloseDuringRegistrationUnregisters() {
        // The facade is closed while the mount point is being registered, when there is nothing to unregister yet.
        doAnswer(invocation -> {
            facade.close();
            return mountPointBuilder;
        }).when(mountPointService).createMountPoint(any(YangInstanceIdentifier.class));

        facade.onDeviceConnected(deviceSchema, sessionPreferences, services, null);
        masterActor.expectMsgClass(CreateInitialMasterActorData.class);
        masterActor.reply(new MasterActorDataInitialized());

        // The registration must notice it has been superseded and undo itself.
        verify(mountPointBuilder).register();
        verify(mountPointRegistration).close();
        verifyConnectedWritten(never());
    }

    @Test
    void testMasterInitFailureMarksDeviceFailed() {
        facade.onDeviceConnected(deviceSchema, sessionPreferences, services, null);
        masterActor.expectMsgClass(CreateInitialMasterActorData.class);
        facade.onNotification(notification);
        assertTrue(facade.holdsNotifications());

        masterActor.reply(new Status.Failure(new IllegalStateException("master initialization failed")));

        // The session stays up, so the device has to be reported as failed for the operator to notice it has no mount
        // point. The held notification is dropped with nowhere to publish it to.
        verifyFailedWritten();
        verify(mountPointService, never()).createMountPoint(any(YangInstanceIdentifier.class));
        verifyConnectedWritten(never());
        assertFalse(facade.holdsNotifications());

        // Later notifications are dropped too, instead of being held until the device disconnects
        facade.onNotification(notification);
        assertFalse(facade.holdsNotifications());
    }

    @Test
    void testRegistrationFailureMarksDeviceFailed() {
        doThrow(new IllegalStateException("registration failed")).when(mountPointBuilder).register();

        facade.onDeviceConnected(deviceSchema, sessionPreferences, services, null);
        masterActor.expectMsgClass(CreateInitialMasterActorData.class);
        facade.onNotification(notification);
        assertTrue(facade.holdsNotifications());

        masterActor.reply(new MasterActorDataInitialized());

        // The failure happens in a callback, so the facade has to handle it there. The session stays up, so the device
        // has to be reported as failed. The held notification is dropped with nowhere to publish it to.
        verify(mountPointBuilder).register();
        verifyFailedWritten();
        verifyConnectedWritten(never());
        assertFalse(facade.holdsNotifications());
    }

    @Test
    void testNotificationsHeldUntilRegistration() {
        // Listen on the mount point's notification service as soon as the mount point is registered
        final var notificationService = new AtomicReference<DOMNotificationService>();
        doAnswer(invocation -> {
            notificationService.set(invocation.getArgument(1));
            return mountPointBuilder;
        }).when(mountPointBuilder).addService(eq(DOMNotificationService.class), any(DOMNotificationService.class));
        doAnswer(invocation -> {
            notificationService.get().registerNotificationListener(notificationListener, NOTIFICATION_TYPE);
            return mountPointRegistration;
        }).when(mountPointBuilder).register();
        doReturn(NOTIFICATION_TYPE).when(notification).getType();

        facade.onDeviceConnected(deviceSchema, sessionPreferences, services, null);
        masterActor.expectMsgClass(CreateInitialMasterActorData.class);

        // NetconfDevice delivers notifications right after onDeviceConnected() returns, before the mount point exists
        facade.onNotification(notification);
        verifyNoInteractions(notificationListener);

        masterActor.reply(new MasterActorDataInitialized());
        verify(notificationListener).onNotification(notification);
        verifyConnectedWritten(times(1));
    }

    @Test
    void testGetRightAfterRegistration() throws Exception {
        // A real master actor, which is where a request racing CreateInitialMasterActorData used to fail
        final var masterNode = SYSTEM.actorOf(NetconfNodeActor.props(NetconfTopologySetup.builder()
            .setActorSystem(SYSTEM)
            .setIdleTimeout(Duration.ZERO)
            .setDeviceSchemaProvider(deviceSchemaProvider)
            .setBaseSchemaProvider(AbstractBaseSchemasTest.BASE_SCHEMAS)
            .build(), id, Duration.ofSeconds(5), mountPointService));
        replaceFacade(SYSTEM, masterNode, Duration.ofSeconds(5));
        doReturn(Futures.immediateFuture(Optional.of(ImmutableNodes.newContainerBuilder()
            .withNodeIdentifier(new NodeIdentifier(SchemaContext.NAME))
            .build()))).when(facade.dataStoreService)
            .get(any(LogicalDatastoreType.class), any(YangInstanceIdentifier.class), anyList());

        // Issue a GET the moment the mount point becomes visible, so it reaches the master actor before anything
        // the facade might still send to it.
        final var strategy = new AtomicReference<DOMServerStrategy>();
        doAnswer(invocation -> {
            strategy.set(invocation.getArgument(1));
            return mountPointBuilder;
        }).when(mountPointBuilder).addService(eq(DOMServerStrategy.class), any(DOMServerStrategy.class));
        final var request = new CompletingServerRequest<DataGetResult>();
        doAnswer(invocation -> {
            strategy.get().serverStrategy().dataGET(request);
            return mountPointRegistration;
        }).when(mountPointBuilder).register();

        try {
            facade.onDeviceConnected(deviceSchema, sessionPreferences, services, null);
            assertNotNull(request.getResult());
        } finally {
            SYSTEM.stop(masterNode);
        }
    }

    @Test
    void testRegistrationDoesNotRunOnMasterActor() throws Exception {
        // SYSTEM runs everything on the calling thread, so a registration running inline on the master actor's reply
        // would pass there. Use a system with the default dispatcher, where the master actor has a thread of its own.
        final var system = ActorSystem.create("MasterSalFacadeRealDispatcherTest");
        final var waitTime = Duration.ofSeconds(2);
        final var masterNode = system.actorOf(NetconfNodeActor.props(NetconfTopologySetup.builder()
            .setActorSystem(system)
            .setIdleTimeout(Duration.ZERO)
            .setDeviceSchemaProvider(deviceSchemaProvider)
            .setBaseSchemaProvider(AbstractBaseSchemasTest.BASE_SCHEMAS)
            .build(), id, waitTime, mountPointService));
        replaceFacade(system, masterNode, waitTime);
        doReturn(Futures.immediateFuture(Optional.of(ImmutableNodes.newContainerBuilder()
            .withNodeIdentifier(new NodeIdentifier(SchemaContext.NAME))
            .build()))).when(facade.dataStoreService)
            .get(any(LogicalDatastoreType.class), any(YangInstanceIdentifier.class), anyList());

        // Act like a mount listener which reads from the new mount point and waits for the answer. The master actor
        // has to serve that read, so it must not be the thread running the registration.
        final var strategy = new AtomicReference<DOMServerStrategy>();
        doAnswer(invocation -> {
            strategy.set(invocation.getArgument(1));
            return mountPointBuilder;
        }).when(mountPointBuilder).addService(eq(DOMServerStrategy.class), any(DOMServerStrategy.class));
        final var readResult = new CompletableFuture<DataGetResult>();
        doAnswer(invocation -> {
            final var request = new CompletingServerRequest<DataGetResult>();
            strategy.get().serverStrategy().dataGET(request);
            try {
                readResult.complete(request.getResult(5, TimeUnit.SECONDS));
            } catch (RequestException | TimeoutException e) {
                readResult.completeExceptionally(e);
            }
            return mountPointRegistration;
        }).when(mountPointBuilder).register();

        try {
            facade.onDeviceConnected(deviceSchema, sessionPreferences, services, null);
            assertNotNull(readResult.get(10, TimeUnit.SECONDS));
        } finally {
            TestKit.shutdownActorSystem(system, true);
        }
    }

    /**
     * Replace the facade built in {@link #beforeEach()} with one talking to a different master actor. The original is
     * closed first, afterEach() closes the replacement.
     */
    private void replaceFacade(final ActorSystem system, final ActorRef masterActorRef,
            final Duration actorResponseWaitTime) {
        facade.close();
        facade = new TestableMasterSalFacade(id, credentials, system, masterActorRef, actorResponseWaitTime,
            mountPointService, dataBroker, false);
    }

    private void verifyFailedWritten() {
        verify(writeTx).put(eq(LogicalDatastoreType.OPERATIONAL), any(DataObjectIdentifier.class),
            argThat((DataObject data) -> data instanceof NetconfNode node
                && node.getConnectionStatus() == ConnectionStatus.UnableToConnect));
    }

    private void verifyConnectedWritten(final VerificationMode mode) {
        verify(writeTx, mode).put(eq(LogicalDatastoreType.OPERATIONAL), any(DataObjectIdentifier.class),
            argThat((DataObject data) -> data instanceof NetconfNode node
                && node.getConnectionStatus() == ConnectionStatus.Connected
                && node.getClusteredConnectionStatus() != null
                && MASTER_ADDRESS.equals(node.getClusteredConnectionStatus().getNetconfMasterNode())));
    }

    /**
     * Avoids constructing a real {@link NetconfDeviceDataBroker} / {@link AbstractDataStore}, which need a fully-wired
     * NETCONF RPC service, and reports a fixed master address instead of looking it up in a cluster. This test only
     * cares about mount point registration and the reported device status.
     */
    private static final class TestableMasterSalFacade extends MasterSalFacade {
        final DataStoreService dataStoreService = mock(DataStoreService.class);

        TestableMasterSalFacade(final RemoteDeviceId id, final Credentials credentials, final ActorSystem actorSystem,
                final ActorRef masterActorRef, final Duration actorResponseWaitTime,
                final DOMMountPointService mountService, final DataBroker dataBroker, final boolean lockDatastore) {
            super(id, credentials, actorSystem, masterActorRef, actorResponseWaitTime, mountService, dataBroker,
                lockDatastore);
        }

        @Override
        protected DOMDataBroker newDeviceDataBroker(final DatabindContext databind,
                final NetconfSessionPreferences preferences) {
            final var broker = mock(DOMDataBroker.class);
            lenient().doReturn(mock(DOMDataTreeReadTransaction.class)).when(broker).newReadOnlyTransaction();
            return broker;
        }

        @Override
        protected DataStoreService newDataStoreService(final DatabindContext databind,
                final NetconfSessionPreferences preferences) {
            return dataStoreService;
        }

        @Override
        protected String masterAddress() {
            return MASTER_ADDRESS;
        }
    }
}
