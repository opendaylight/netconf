/*
 * Copyright (c) 2016 Cisco Systems, Inc. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.singleton.impl;

import static java.util.Objects.requireNonNull;

import com.google.common.annotations.VisibleForTesting;
import com.google.errorprone.annotations.concurrent.GuardedBy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import org.apache.pekko.actor.ActorRef;
import org.apache.pekko.actor.ActorSystem;
import org.apache.pekko.cluster.Cluster;
import org.apache.pekko.pattern.Patterns;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.mdsal.binding.api.DataBroker;
import org.opendaylight.mdsal.dom.api.DOMDataBroker;
import org.opendaylight.mdsal.dom.api.DOMMountPointService;
import org.opendaylight.mdsal.dom.api.DOMNotification;
import org.opendaylight.netconf.client.mdsal.NetconfDeviceCapabilities;
import org.opendaylight.netconf.client.mdsal.NetconfDeviceSchema;
import org.opendaylight.netconf.client.mdsal.api.NegotiatedSshAlg;
import org.opendaylight.netconf.client.mdsal.api.NetconfSessionPreferences;
import org.opendaylight.netconf.client.mdsal.api.RemoteDeviceHandler;
import org.opendaylight.netconf.client.mdsal.api.RemoteDeviceId;
import org.opendaylight.netconf.client.mdsal.api.RemoteDeviceServices;
import org.opendaylight.netconf.client.mdsal.spi.AbstractDataStore;
import org.opendaylight.netconf.client.mdsal.spi.DataOperationsServiceImpl;
import org.opendaylight.netconf.client.mdsal.spi.DataStoreService;
import org.opendaylight.netconf.client.mdsal.spi.NetconfDataOperations;
import org.opendaylight.netconf.client.mdsal.spi.NetconfDeviceDataBroker;
import org.opendaylight.netconf.client.mdsal.spi.NetconfDeviceMount;
import org.opendaylight.netconf.topology.singleton.messages.CreateInitialMasterActorData;
import org.opendaylight.netconf.topology.spi.NetconfDeviceTopologyAdapter;
import org.opendaylight.netconf.topology.spi.NetconfNodeUtils;
import org.opendaylight.yang.gen.v1.urn.opendaylight.netconf.device.rev251205.credentials.Credentials;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.yang.model.api.SchemaContext;
import org.opendaylight.yangtools.yang.model.api.source.SourceIdentifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

class MasterSalFacade implements RemoteDeviceHandler, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(MasterSalFacade.class);

    private final RemoteDeviceId id;
    private final Duration actorResponseWaitTime;
    private final ActorRef masterActorRef;
    private final ActorSystem actorSystem;
    private final NetconfDeviceTopologyAdapter datastoreAdapter;
    private final NetconfDeviceMount mount;
    private final boolean lockDatastore;

    @GuardedBy("this")
    private NetconfDeviceSchema currentSchema = null;
    @GuardedBy("this")
    private NetconfSessionPreferences netconfSessionPreferences = null;
    @GuardedBy("this")
    private RemoteDeviceServices deviceServices = null;
    @GuardedBy("this")
    private DOMDataBroker deviceDataBroker = null;
    @GuardedBy("this")
    private DataStoreService dataStoreService = null;
    // Bumped on every connect, disconnect, failure and close, so that a mount registration scheduled for an earlier
    // connection can tell it has been superseded.
    @GuardedBy("this")
    private long connectionGeneration;
    // Notifications received after the device connected but before its mount point is registered. They are published
    // once it is, or dropped if it never is.
    @GuardedBy("this")
    private List<DOMNotification> heldNotifications;
    @GuardedBy("this")
    private boolean mountRegistered;

    /**
     * MasterSalFacade is responsible for handling the connection and disconnection
     * of NETCONF devices. It manages the master mount point and coordinates with
     * the master actor to update device data and manage session preferences.
     *
     * @param id                    the unique identifier for the remote device
     * @param credentials           the credentials used to authenticate the remote device
     * @param actorSystem           the Actor system for managing actors
     * @param masterActorRef        the reference to the master actor responsible for this device
     * @param actorResponseWaitTime the timeout duration to wait for responses from the actor
     * @param mountService          the mount point service for managing mount points
     * @param dataBroker            the data broker for accessing and modifying data in the data store
     * @param lockDatastore         a flag indicating whether the datastore should be locked
     */
    MasterSalFacade(final RemoteDeviceId id,
                    final Credentials credentials,
                    final ActorSystem actorSystem,
                    final ActorRef masterActorRef,
                    final Duration actorResponseWaitTime,
                    final DOMMountPointService mountService,
                    final DataBroker dataBroker,
                    final boolean lockDatastore) {
        this.id = id;
        mount = new NetconfDeviceMount(id, mountService, NetconfNodeUtils.defaultTopologyMountPath(id));
        this.actorSystem = actorSystem;
        this.masterActorRef = masterActorRef;
        this.actorResponseWaitTime = actorResponseWaitTime;
        this.lockDatastore = lockDatastore;

        datastoreAdapter = new NetconfDeviceTopologyAdapter(dataBroker, NetconfNodeUtils.DEFAULT_TOPOLOGY_OID, id,
            credentials);
    }

    @Override
    public synchronized void onDeviceConnected(final NetconfDeviceSchema deviceSchema,
            final NetconfSessionPreferences sessionPreferences, final RemoteDeviceServices services,
            final @Nullable NegotiatedSshAlg negotiatedSshAlg) {
        currentSchema = requireNonNull(deviceSchema);
        netconfSessionPreferences = requireNonNull(sessionPreferences);
        deviceServices = requireNonNull(services);
        if (services.actions() != null) {
            LOG.debug("{}: YANG 1.1 actions are supported in clustered netconf topology, DOMActionService exposed for "
                + "the device", id);
        }

        LOG.info("Device {} connected - initializing master actor", id);

        initializeDeviceServices();

        // NetconfDevice starts delivering notifications as soon as we return, but the mount point is only registered
        // once the master actor is initialized.
        heldNotifications = new ArrayList<>();
        mountRegistered = false;
        final var generation = ++connectionGeneration;
        // The master actor's reply completes the ask. Register the mount point and publish notifications on the actor
        // system's dispatcher, never inline on that reply, as a listener reading from the mount waits on that actor.
        sendInitialDataToActor().whenCompleteAsync((success, failure) -> onMasterActorInitialized(generation, failure,
            deviceSchema, sessionPreferences, services, negotiatedSshAlg), actorSystem.dispatcher());
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    private void onMasterActorInitialized(final long generation, final Throwable failure,
            final NetconfDeviceSchema deviceSchema, final NetconfSessionPreferences sessionPreferences,
            final RemoteDeviceServices services, final @Nullable NegotiatedSshAlg negotiatedSshAlg) {
        // The device may have disconnected while the master actor was being initialized. Registering now would
        // leave a mount nobody unregisters and write the device back as connected.
        synchronized (this) {
            if (generation != connectionGeneration) {
                LOG.debug("{}: Connection superseded while initializing master actor, not registering mount point",
                    id);
                return;
            }
        }
        if (failure != null) {
            LOG.error("{}: CreateInitialMasterActorData to {} failed", id, masterActorRef, failure);
            failRegistration(generation, failure);
            return;
        }

        // Only register the mount once CreateInitialMasterActorData has been processed. Otherwise a request on it
        // could reach masterActorRef while its dataStoreService is still null.
        try {
            registerMasterMountPoint(deviceSchema, services);
        } catch (RuntimeException e) {
            // We are running as a callback, nobody else would ever see this
            LOG.error("{}: Failed to register master mount point", id, e);
            failRegistration(generation, e);
            return;
        }

        synchronized (this) {
            // The mount is registered without holding the lock, so a disconnect may have happened meanwhile. It had
            // nothing to unregister yet, hence we have to do it.
            if (generation != connectionGeneration) {
                LOG.debug("{}: Connection superseded while registering mount point, unregistering it", id);
                mount.onDeviceDisconnected();
                return;
            }
        }
        publishHeldNotifications(generation, deviceSchema, sessionPreferences, negotiatedSshAlg);
    }

    /**
     * Publish the notifications held while the mount point was being registered, then report the device as connected.
     *
     * <p>Listeners run synchronously in {@link NetconfDeviceMount#publish(DOMNotification)}, so they are invoked
     * without holding the lock. Notifications arriving meanwhile keep being held and are published by the next round,
     * so that they stay in order. Nothing is reported once the connection has been superseded.
     */
    private void publishHeldNotifications(final long generation, final NetconfDeviceSchema deviceSchema,
            final NetconfSessionPreferences sessionPreferences, final @Nullable NegotiatedSshAlg negotiatedSshAlg) {
        while (true) {
            final List<DOMNotification> toPublish;
            synchronized (this) {
                if (generation != connectionGeneration) {
                    return;
                }
                if (heldNotifications.isEmpty()) {
                    // Mark the mount registered and report the device as connected under one lock, so that no
                    // disconnect can come in between
                    heldNotifications = null;
                    mountRegistered = true;
                    updateDeviceData(deviceSchema, sessionPreferences, negotiatedSshAlg);
                    return;
                }
                toPublish = heldNotifications;
                heldNotifications = new ArrayList<>();
            }
            toPublish.forEach(mount::publish);
        }
    }

    /**
     * Drop the notifications held for a mount point which could not be registered, and report the device as failed.
     *
     * <p>The device session stays up, so NetconfDevice will not reconnect on its own. Reporting the device as failed
     * lets the operator see that it has no mount point.
     */
    private synchronized void failRegistration(final long generation, final Throwable cause) {
        if (generation == connectionGeneration) {
            heldNotifications = null;
            datastoreAdapter.setDeviceAsFailed(cause);
        }
    }

    @Override
    public synchronized void onDeviceDisconnected() {
        LOG.info("Device {} disconnected - unregistering master mount point", id);
        connectionGeneration++;
        heldNotifications = null;
        mountRegistered = false;
        datastoreAdapter.updateDeviceData(false, NetconfDeviceCapabilities.empty(), null, null);
        mount.onDeviceDisconnected();
    }

    @Override
    public synchronized void onDeviceFailed(final Throwable throwable) {
        connectionGeneration++;
        heldNotifications = null;
        mountRegistered = false;
        datastoreAdapter.setDeviceAsFailed(throwable);
        mount.onDeviceDisconnected();
    }

    @Override
    public void onNotification(final DOMNotification domNotification) {
        synchronized (this) {
            if (!mountRegistered) {
                if (heldNotifications != null) {
                    heldNotifications.add(domNotification);
                } else {
                    LOG.debug("{}: No mount point registered, dropping notification {}", id, domNotification);
                }
                return;
            }
        }
        mount.publish(domNotification);
    }

    /**
     * Tell whether notifications are being held for a mount point which is not registered yet.
     *
     * @return {@code true} if incoming notifications are held, {@code false} if they are published or dropped
     */
    @VisibleForTesting
    synchronized boolean holdsNotifications() {
        return heldNotifications != null;
    }

    @Override
    public void close() {
        // A mount registration still in progress notices this and unregisters what it registered. The lock is not
        // held while blocking on the shutdown.
        synchronized (this) {
            connectionGeneration++;
            heldNotifications = null;
            mountRegistered = false;
        }
        final var future = datastoreAdapter.shutdown();
        mount.close();

        try {
            future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for datastore adapter shutdown", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Datastore adapter shutdown failed", e);
        }
    }

    @GuardedBy("this")
    private void initializeDeviceServices() {
        requireNonNull(id);

        final var databind = requireNonNull(currentSchema,
            "Device has no remote schema context yet. Probably not fully connected.")
            .databind();
        final var preferences = requireNonNull(netconfSessionPreferences,
            "Device has no capabilities yet. Probably not fully connected.");

        deviceDataBroker = newDeviceDataBroker(databind, preferences);
        dataStoreService = newDataStoreService(databind, preferences);
    }

    private void registerMasterMountPoint(final NetconfDeviceSchema deviceSchema, final RemoteDeviceServices services) {
        final var proxyNetconfService = new ProxyNetconfDataTreeService(id, masterActorRef, actorResponseWaitTime);
        mount.onDeviceConnected(deviceSchema.databind().modelContext(),
            new NetconfDataOperations(new DataOperationsServiceImpl(proxyNetconfService)),
            services,
            // We need to create ProxyDOMDataBroker so accessing mountpoint
            // on leader node would be same as on follower node
            new ProxyDOMDataBroker(id, masterActorRef, actorResponseWaitTime));
    }

    @GuardedBy("this")
    protected DOMDataBroker newDeviceDataBroker(final DatabindContext databind,
            final NetconfSessionPreferences preferences) {
        return new NetconfDeviceDataBroker(id, databind, deviceServices.rpcs(), preferences, lockDatastore);
    }

    @GuardedBy("this")
    protected DataStoreService newDataStoreService(final DatabindContext databind,
            final NetconfSessionPreferences preferences) {
        return AbstractDataStore.of(id, databind, deviceServices.rpcs(), preferences, lockDatastore);
    }

    @GuardedBy("this")
    private CompletionStage<Object> sendInitialDataToActor() {
        final var sourceIdentifiers = List.copyOf(getConstituentModuleIdentifiers(
            currentSchema.databind().modelContext()));

        LOG.debug("{}: Sending CreateInitialMasterActorData with sourceIdentifiers {} to {}", id, sourceIdentifiers,
            masterActorRef);

        // send initial data to master actor
        return Patterns.ask(masterActorRef, new CreateInitialMasterActorData(deviceDataBroker,
            dataStoreService, sourceIdentifiers, deviceServices), actorResponseWaitTime);
    }

    private void updateDeviceData(final NetconfDeviceSchema deviceSchema,
            final NetconfSessionPreferences sessionPreferences, final @Nullable NegotiatedSshAlg negotiatedSshAlg) {
        final String masterAddress = masterAddress();
        LOG.debug("{}: updateDeviceData with master address {}", id, masterAddress);
        datastoreAdapter.updateClusteredDeviceData(true, masterAddress, deviceSchema.capabilities(),
                sessionPreferences.sessionId(), negotiatedSshAlg);
    }

    /**
     * Return the address of this cluster member, which is reported as the device's master node.
     *
     * @return this cluster member's address
     */
    protected String masterAddress() {
        return Cluster.get(actorSystem).selfAddress().toString();
    }

    /**
     * Extract the identifiers of all modules and submodules which were used to create a particular SchemaContext.
     *
     * @param context SchemaContext to be examined
     * @return Set of ModuleIdentifiers.
     */
    @VisibleForTesting
    static Set<SourceIdentifier> getConstituentModuleIdentifiers(final SchemaContext context) {
        final var ret = new HashSet<SourceIdentifier>();

        for (var module : context.getModules()) {
            ret.add(module.getSourceIdentifier());

            for (var submodule : module.getSubmodules()) {
                ret.add(submodule.getSourceIdentifier());
            }
        }

        return ret;
    }
}
