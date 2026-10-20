/*
 * Copyright (c) 2015 Cisco Systems, Inc. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.spi;

import static java.util.Objects.requireNonNull;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.MoreObjects;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.MoreExecutors;
import java.util.HashMap;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutionException;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.mdsal.binding.api.DataBroker;
import org.opendaylight.mdsal.common.api.CommitInfo;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.mdsal.dom.api.DOMMountPointService;
import org.opendaylight.netconf.client.NetconfClientFactory;
import org.opendaylight.netconf.client.mdsal.api.BaseNetconfSchemaProvider;
import org.opendaylight.netconf.client.mdsal.api.DeviceActionFactory;
import org.opendaylight.netconf.client.mdsal.api.NegotiatedSshAlg;
import org.opendaylight.netconf.client.mdsal.api.RemoteDeviceHandler;
import org.opendaylight.netconf.client.mdsal.api.RemoteDeviceId;
import org.opendaylight.netconf.client.mdsal.api.SchemaResourceManager;
import org.opendaylight.netconf.common.NetconfTimer;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.ssh.common.rev241010.SshEncryptionAlgorithm;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.ssh.common.rev241010.SshKeyExchangeAlgorithm;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.ssh.common.rev241010.SshMacAlgorithm;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.ssh.common.rev241010.SshPublicKeyAlgorithm;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.ssh.common.rev241010.transport.params.grouping.EncryptionBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.ssh.common.rev241010.transport.params.grouping.HostKeyBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.ssh.common.rev241010.transport.params.grouping.KeyExchangeBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.ssh.common.rev241010.transport.params.grouping.MacBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.device.rev251205.credentials.Credentials;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.optional.rev221225.NetconfNodeAugmentedOptional;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.topology.rev251205.NetconfNodeAugment;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.topology.rev251205.TopologyTypes1;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.topology.rev251205.TopologyTypes1Builder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.topology.rev251205.netconf.node.augment.NetconfNode;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.topology.rev251205.network.topology.topology.topology.types.TopologyNetconf;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.topology.rev251205.network.topology.topology.topology.types.TopologyNetconfBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.topology.rev251205.network.topology.topology.topology.types.topology.netconf.SshTransportTopologyParameters;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.node.topology.rev251205.network.topology.topology.topology.types.topology.netconf.SshTransportTopologyParametersBuilder;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.NetworkTopology;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.NodeId;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.TopologyId;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.Topology;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.TopologyBuilder;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.TopologyKey;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.topology.Node;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.topology.TopologyTypes;
import org.opendaylight.yang.gen.v1.urn.tbd.params.xml.ns.yang.network.topology.rev131021.network.topology.topology.TopologyTypesBuilder;
import org.opendaylight.yangtools.binding.DataObjectIdentifier;
import org.opendaylight.yangtools.concepts.AbstractRegistration;
import org.opendaylight.yangtools.concepts.Registration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public abstract class AbstractNetconfTopology {
    private static final Logger LOG = LoggerFactory.getLogger(AbstractNetconfTopology.class);

    // These are lists of supported mina-sshd default algorithms
    private static final List<SshEncryptionAlgorithm> DEFAULT_ENCRYPTION_ALGORITHMS =
        List.of(new SshEncryptionAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.encryption.algs.rev241016.SshEncryptionAlgorithm.Chacha20Poly1305),
            new SshEncryptionAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.encryption.algs.rev241016.SshEncryptionAlgorithm.Aes128Ctr),
            new SshEncryptionAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.encryption.algs.rev241016.SshEncryptionAlgorithm.Aes192Ctr),
            new SshEncryptionAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.encryption.algs.rev241016.SshEncryptionAlgorithm.Aes256Ctr),
            new SshEncryptionAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.encryption.algs.rev241016.SshEncryptionAlgorithm.AEADAES128GCM),
            new SshEncryptionAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.encryption.algs.rev241016.SshEncryptionAlgorithm.AEADAES256GCM),
            new SshEncryptionAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.encryption.algs.rev241016.SshEncryptionAlgorithm.Aes128Cbc),
            new SshEncryptionAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.encryption.algs.rev241016.SshEncryptionAlgorithm.Aes192Cbc),
            new SshEncryptionAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.encryption.algs.rev241016.SshEncryptionAlgorithm.Aes256Cbc));

    private static final List<SshKeyExchangeAlgorithm> DEFAULT_KEY_EXCHANGE_ALGORITHMS =
        List.of(new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.Sntrup761x25519Sha512),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.Mlkem768x25519Sha256),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.Mlkem1024nistp384Sha384),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.Mlkem768nistp256Sha256),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.Curve25519Sha256),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.Curve448Sha512),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.EcdhSha2Nistp521),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.EcdhSha2Nistp384),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.EcdhSha2Nistp256),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.DiffieHellmanGroupExchangeSha256),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.DiffieHellmanGroup18Sha512),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.DiffieHellmanGroup17Sha512),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.DiffieHellmanGroup16Sha512),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.DiffieHellmanGroup15Sha512),
            new SshKeyExchangeAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.key.exchange.algs.rev241016.SshKeyExchangeAlgorithm.DiffieHellmanGroup14Sha256));

    private static final List<SshMacAlgorithm> DEFAULT_MAC_ALGORITHMS =
        List.of(new SshMacAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.mac.algs.rev241016.SshMacAlgorithm.HmacSha2256),
            new SshMacAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.mac.algs.rev241016.SshMacAlgorithm.HmacSha2512),
            new SshMacAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh.mac.algs.rev241016.SshMacAlgorithm.HmacSha1));

    private static final List<SshPublicKeyAlgorithm> DEFAULT_PUBLIC_KEY_ALGORITHMS =
        List.of(new SshPublicKeyAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
            .iana.ssh._public.key.algs.rev241016.SshPublicKeyAlgorithm.EcdsaSha2Nistp256),
            new SshPublicKeyAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh._public.key.algs.rev241016.SshPublicKeyAlgorithm.EcdsaSha2Nistp384),
            new SshPublicKeyAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh._public.key.algs.rev241016.SshPublicKeyAlgorithm.EcdsaSha2Nistp521),
            new SshPublicKeyAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh._public.key.algs.rev241016.SshPublicKeyAlgorithm.SshEd25519),
            new SshPublicKeyAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh._public.key.algs.rev241016.SshPublicKeyAlgorithm.RsaSha2512),
            new SshPublicKeyAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh._public.key.algs.rev241016.SshPublicKeyAlgorithm.RsaSha2256),
            new SshPublicKeyAlgorithm(org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang
                .iana.ssh._public.key.algs.rev241016.SshPublicKeyAlgorithm.SshRsa));

    private final HashMap<NodeId, AbstractNodeHandler> activeConnectors = new HashMap<>();
    private final NetconfClientFactory clientFactory;
    private final DeviceActionFactory deviceActionFactory;
    private final SchemaResourceManager schemaManager;
    private final BaseNetconfSchemaProvider baseSchemaProvider;
    private final NetconfClientConfigurationBuilderFactory builderFactory;
    private final NetconfTimer timer;

    protected final NetconfTopologySchemaAssembler schemaAssembler;
    protected final DataBroker dataBroker;
    protected final DOMMountPointService mountPointService;
    protected final String topologyId;

    private SshTransportTopologyParameters sshParams;

    protected AbstractNetconfTopology(final String topologyId, final NetconfClientFactory clientFactory,
            final NetconfTimer timer, final NetconfTopologySchemaAssembler schemaAssembler,
            final SchemaResourceManager schemaManager, final DataBroker dataBroker,
            final DOMMountPointService mountPointService, final NetconfClientConfigurationBuilderFactory builderFactory,
            final DeviceActionFactory deviceActionFactory, final BaseNetconfSchemaProvider baseSchemaProvider) {
        this.topologyId = requireNonNull(topologyId);
        this.clientFactory = requireNonNull(clientFactory);
        this.timer = requireNonNull(timer);
        this.schemaAssembler = requireNonNull(schemaAssembler);
        this.schemaManager = requireNonNull(schemaManager);
        this.deviceActionFactory = deviceActionFactory;
        this.dataBroker = requireNonNull(dataBroker);
        this.mountPointService = mountPointService;
        this.builderFactory = requireNonNull(builderFactory);
        this.baseSchemaProvider = requireNonNull(baseSchemaProvider);
        this.sshParams = defaultSshParams();

        // FIXME: this should be a put(), as we are initializing and will be re-populating the datastore with all the
        //        devices. Whatever has been there before should be nuked to properly re-align lifecycle.
        final var wtx = dataBroker.newWriteOnlyTransaction();
        wtx.merge(LogicalDatastoreType.OPERATIONAL, DataObjectIdentifier.builder(NetworkTopology.class)
            .child(Topology.class, new TopologyKey(new TopologyId(topologyId)))
            .build(), new TopologyBuilder()
                .setTopologyId(new TopologyId(topologyId))
                .setTopologyTypes(new TopologyTypesBuilder().addAugmentation(new TopologyTypes1Builder()
                    .setTopologyNetconf(new TopologyNetconfBuilder()
                        .setSshTransportTopologyParameters(sshParams)
                        .build())
                    .build()).build())
                .build());

        final var future = wtx.commit();
        try {
            future.get();
        } catch (InterruptedException | ExecutionException e) {
            LOG.error("Unable to initialize topology {}", topologyId, e);
            throw new IllegalStateException(e);
        }

        LOG.debug("Topology {} initialized", topologyId);
    }

    public static SshTransportTopologyParameters defaultSshParams() {
        return new SshTransportTopologyParametersBuilder()
            .setEncryption(new EncryptionBuilder().setEncryptionAlg(DEFAULT_ENCRYPTION_ALGORITHMS).build())
            .setKeyExchange(new KeyExchangeBuilder().setKeyExchangeAlg(DEFAULT_KEY_EXCHANGE_ALGORITHMS).build())
            .setMac(new MacBuilder().setMacAlg(DEFAULT_MAC_ALGORITHMS).build())
            .setHostKey(new HostKeyBuilder().setHostKeyAlg(DEFAULT_PUBLIC_KEY_ALGORITHMS).build())
            .build();
    }

    /**
     * Connect a node configured in the topology.
     *
     * <p>Any existing node with the same identifier, either configured or connected through call-home, is disconnected
     * first. This happens even if the new configuration turns out to be invalid, in which case the node is left
     * disconnected.
     *
     * <p>This method only starts the connection attempt and does not wait for its outcome. The node then keeps
     * reconnecting according to its configuration until it is deleted or replaced.
     *
     * @param node configured node
     * @param sshAlg SSH algorithms already negotiated with the device, for example by a call-home server, or
     *               {@code null} if not available
     */
    // Non-final for testing
    protected void ensureNode(final Node node, final NegotiatedSshAlg sshAlg) {
        lockedEnsureNode(node, sshAlg);
    }

    private synchronized void lockedEnsureNode(final Node node, final NegotiatedSshAlg sshAlg) {
        final var nodeId = node.requireNodeId();
        final var prev = activeConnectors.remove(nodeId);
        if (prev != null) {
            if (prev instanceof CallHomeNodeHandler) {
                LOG.info("Call-home RemoteDevice{{}} is replaced by configuration, disconnecting", nodeId);
            } else {
                LOG.info("RemoteDevice{{}} was already configured, disconnecting", nodeId);
            }
            prev.close();
        }

        final var netconfNode = netconfNode(node, nodeId);
        if (netconfNode == null) {
            return;
        }

        final var nodeOptional = node.augmentation(NetconfNodeAugmentedOptional.class);
        connectNode(netconfNode, nodeId, nodeOptional, sshAlg);
    }

    /**
     * Connect a node backed by transport accepted from a call-home device.
     *
     * <p>Configured nodes take precedence: if a node with the same identifier is configured in the topology, the
     * call-home node is rejected and {@code initializer} is not invoked. Otherwise, any previous call-home node with
     * the same identifier is disconnected. The node is then validated and, if valid, {@code initializer} is invoked
     * synchronously before this method returns. Unlike configured nodes, a call-home node is never reconnected by the
     * topology: the device is expected to call home again.
     *
     * <p>Closing the returned registration disconnects the node. It has no effect if the node has been replaced in
     * the meantime, either by another call-home node or by a configured node.
     *
     * @param node synthetic node describing the call-home device and its connection parameters
     * @param sshAlg SSH algorithms negotiated with the device, {@code null} for TLS or if not available
     * @param initializer initializer of the NETCONF session on the accepted transport
     * @return a {@link Registration} of the connected node, or {@code null} if the node was rejected or its
     *         configuration is invalid; in the latter case any previous call-home node has already been disconnected
     * @see CallHomeTopologyService#enableCallHomeNode(Node, NegotiatedSshAlg, CallHomeSessionInitializer)
     */
    // Non-final for testing
    protected @Nullable Registration ensureCallHomeNode(final Node node, final NegotiatedSshAlg sshAlg,
            final CallHomeSessionInitializer initializer) {
        return lockedEnsureCallHomeNode(node, sshAlg, initializer);
    }

    private synchronized @Nullable Registration lockedEnsureCallHomeNode(final Node node,
            final NegotiatedSshAlg sshAlg, final CallHomeSessionInitializer initializer) {
        final var nodeId = node.requireNodeId();
        final var prev = activeConnectors.get(nodeId);
        if (prev instanceof NetconfNodeHandler) {
            LOG.warn("RemoteDevice{{}} is configured in topology {}, rejecting call-home connection", nodeId,
                topologyId);
            return null;
        }
        if (prev != null) {
            LOG.info("Call-home RemoteDevice{{}} was already connected, disconnecting", nodeId);
            activeConnectors.remove(nodeId);
            prev.close();
        }

        final var netconfNode = netconfNode(node, nodeId);
        if (netconfNode == null) {
            return null;
        }

        final var deviceId = remoteDeviceId(netconfNode, nodeId);
        if (deviceId == null) {
            return null;
        }
        final var deviceSalFacade = createSalFacade(deviceId, netconfNode.getCredentials(),
            netconfNode.requireLockDatastore());

        LOG.info("Connecting call-home RemoteDevice{{}}", nodeId);
        final var nodeHandler = new CallHomeNodeHandler(timer, baseSchemaProvider, schemaManager, schemaAssembler,
            deviceActionFactory, deviceSalFacade, deviceId, nodeId, netconfNode,
            node.augmentation(NetconfNodeAugmentedOptional.class), initializer, sshAlg);
        activeConnectors.put(nodeId, nodeHandler);
        nodeHandler.connect();
        return new AbstractRegistration() {
            @Override
            protected void removeRegistration() {
                deleteCallHomeNode(nodeHandler);
            }
        };
    }

    /**
     * Reconnect a configured node based on its existing handler. Only applicable to {@link NetconfNodeHandler}s, as
     * call-home nodes cannot be reconnected by the topology.
     *
     * @param oldHandler existing handler of the configured node to be reconnected
     */
    private synchronized void reconnectNode(final NetconfNodeHandler oldHandler) {
        final var nodeId = oldHandler.nodeId();
        final var netconfNode = oldHandler.netconfNode();
        LOG.info("RemoteDevice{{}} disconnecting", nodeId);
        // disconnect the old NetconfNodeHandler
        oldHandler.close();

        // FIXME: NETCONF-925: preserve NetconfNodeAugmentedOptional of oldHandler
        connectNode(netconfNode, nodeId, null, null);
    }

    private synchronized void connectNode(final NetconfNode netconfNode, final NodeId nodeId,
            final NetconfNodeAugmentedOptional nodeOptional, final NegotiatedSshAlg sshAlg) {
        final var deviceId = remoteDeviceId(netconfNode, nodeId);
        if (deviceId == null) {
            return;
        }

        if (LOG.isInfoEnabled()) {
            LOG.info("Connecting RemoteDevice{{}}, with config {}", nodeId, hideCredentials(netconfNode, nodeId));
        }
        // Instantiate the handler ...
        final var deviceSalFacade = createSalFacade(deviceId, netconfNode.getCredentials(),
            netconfNode.requireLockDatastore());

        final NetconfNodeHandler nodeHandler = new NetconfNodeHandler(clientFactory, timer, baseSchemaProvider,
            schemaManager, schemaAssembler, builderFactory, deviceActionFactory, deviceSalFacade, deviceId, nodeId,
            netconfNode, nodeOptional, sshParams, sshAlg);

        // ... record it ...
        activeConnectors.put(nodeId, nodeHandler);

        // ... and start it
        nodeHandler.connect();
    }

    /**
     * Disconnect a node configured in the topology. Call-home nodes are not affected.
     *
     * @param nodeId identifier of the configured node
     */
    // Non-final for testing
    protected void deleteNode(final NodeId nodeId) {
        lockedDeleteNode(nodeId);
    }

    private synchronized void lockedDeleteNode(final NodeId nodeId) {
        if (activeConnectors.get(nodeId) instanceof NetconfNodeHandler handler) {
            LOG.debug("Disconnecting RemoteDevice{{}}", nodeId.getValue());
            activeConnectors.remove(nodeId);
            handler.close();
        }
    }

    /**
     * Disconnect a node connected through call-home, unless it has already been replaced by another call-home node or
     * by a node configured in the topology.
     *
     * @param handler handler of the call-home node
     */
    private synchronized void deleteCallHomeNode(final CallHomeNodeHandler handler) {
        final var nodeId = handler.nodeId();
        if (activeConnectors.remove(nodeId, handler)) {
            LOG.debug("Disconnecting call-home RemoteDevice{{}}", nodeId.getValue());
            handler.close();
        }
    }

    protected final synchronized void deleteAllNodes() {
        activeConnectors.values().forEach(AbstractNodeHandler::close);
        activeConnectors.clear();
    }

    protected RemoteDeviceHandler createSalFacade(final RemoteDeviceId deviceId, final Credentials credentials,
            final boolean lockDatastore) {
        return new NetconfTopologyDeviceSalFacade(deviceId, credentials,  mountPointService, lockDatastore, dataBroker);
    }

    protected void updateSshParams(final SshTransportTopologyParameters rootNode) {
        final var wtx = dataBroker.newWriteOnlyTransaction();
        wtx.put(LogicalDatastoreType.OPERATIONAL, DataObjectIdentifier.builder(NetworkTopology.class)
            .child(Topology.class, new TopologyKey(new TopologyId(topologyId)))
            .child(TopologyTypes.class)
            .augmentation(TopologyTypes1.class)
            .child(TopologyNetconf.class)
            .child(SshTransportTopologyParameters.class)
            .build(), rootNode);
        wtx.commit().addCallback(new FutureCallback<CommitInfo>() {
            @Override
            public void onSuccess(final CommitInfo result) {
                LOG.debug("Topology ssh parameters updated successfully");
                sshParams = rootNode;

                // recreate all nodes so new topology config comes in to effect. Call-home nodes cannot be reconnected
                // by us and their SSH parameters are not driven by topology configuration, hence they are skipped.
                synchronized (AbstractNetconfTopology.this) {
                    for (var node : List.copyOf(activeConnectors.values())) {
                        if (node instanceof NetconfNodeHandler handler) {
                            reconnectNode(handler);
                        }
                    }
                }
            }

            @Override
            public void onFailure(final Throwable throwable) {
                LOG.error("Unable update topology ssh parameters", throwable);
            }
        }, MoreExecutors.directExecutor());
    }

    protected void deleteSshParams() {
        final var wtx = dataBroker.newWriteOnlyTransaction();
        wtx.delete(LogicalDatastoreType.OPERATIONAL, DataObjectIdentifier.builder(NetworkTopology.class)
            .child(Topology.class, new TopologyKey(new TopologyId(topologyId)))
            .child(TopologyTypes.class)
            .augmentation(TopologyTypes1.class)
            .child(TopologyNetconf.class)
            .child(SshTransportTopologyParameters.class)
            .build());
        wtx.commit().addCallback(new FutureCallback<CommitInfo>() {
            @Override
            public void onSuccess(final CommitInfo result) {
                LOG.debug("Topology ssh parameters cleared successfully");
            }

            @Override
            public void onFailure(final Throwable throwable) {
                LOG.error("Unable delete topology ssh parameters", throwable);
            }
        }, MoreExecutors.directExecutor());
    }

    /**
     * Hiding of private credentials from node configuration (credentials data is replaced by asterisks).
     *
     * @param nodeConfiguration NetconfNode configuration container.
     * @param nodeId NodeId of given NetconfNode.
     * @return String representation of node configuration with credentials replaced by asterisks.
     */
    @VisibleForTesting
    static final String hideCredentials(final NetconfNode nodeConfiguration, final NodeId nodeId) {
        final var helper = MoreObjects.toStringHelper("Node");
        helper.add("nodeId", nodeId);
        helper.add("netconfNode", nodeConfiguration);
        final var credentials = nodeConfiguration.getCredentials();
        if (credentials != null) {
            final var nodeCredentials = credentials.toString();
            return helper.toString().replace(nodeCredentials, "***");
        }
        return helper.toString();
    }

    private static @Nullable NetconfNode netconfNode(final Node node, final NodeId nodeId) {
        final var netconfNodeAugment = node.augmentation(NetconfNodeAugment.class);
        final var netconfNode = netconfNodeAugment != null ? netconfNodeAugment.getNetconfNode() : null;
        if (netconfNode == null) {
            LOG.warn("RemoteDevice{{}} is missing NETCONF node configuration, not connecting it", nodeId);
            return null;
        }
        return netconfNode;
    }

    private static @Nullable RemoteDeviceId remoteDeviceId(final NetconfNode netconfNode, final NodeId nodeId) {
        final RemoteDeviceId deviceId;
        try {
            deviceId = NetconfNodeUtils.toRemoteDeviceId(nodeId, netconfNode);
        } catch (NoSuchElementException e) {
            LOG.warn("RemoteDevice{{}} has invalid configuration, not connecting it", nodeId, e);
            return null;
        }
        return deviceId;
    }
}
