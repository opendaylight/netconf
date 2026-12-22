/*
 * Copyright (c) 2020 Pantheon Technologies, s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import java.util.Optional;
import javax.inject.Inject;
import javax.inject.Singleton;
import org.opendaylight.mdsal.binding.api.DataBroker;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.netconf.client.NetconfClientSessionNegotiatorFactory;
import org.opendaylight.netconf.common.NetconfTimer;
import org.opendaylight.yangtools.concepts.Registration;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;

/**
 * Runs the Call Home TLS listen server.
 *
 * <p>The listen address comes from {@code /netconf-callhome-server/global/endpoints} in the configuration datastore,
 * which {@link CallHomeMountService} seeds with the defaults when it is absent. A {@link CallHomeListenerReconciler}
 * registered on that container receives the initial state and every later change through the same path, and
 * restarts the server whenever the TLS bind changes. There is no separate read of the datastore at activation.
 */
@Component(service = { }, configurationPid = "org.opendaylight.netconf.topology.callhome")
@Singleton
public class NetconfCallHomeTlsService implements AutoCloseable {
    private final CallHomeListenerReconciler<CallHomeTlsServer> reconciler;
    private final Registration reg;

    @Activate
    @Inject
    public NetconfCallHomeTlsService(@Reference final NetconfTimer timer,
            @Reference final CallHomeMountService mountService, @Reference final CallHomeTlsAuthProvider authProvider,
            @Reference final CallHomeStatusRecorder statusRecorder, @Reference final DataBroker dataBroker,
            final CallHomeMountService.Configuration configuration) {
        reconciler = new CallHomeListenerReconciler<>("TLS", CallHomeListenDefaults.DEFAULT_TLS_BIND,
            CallHomeListenEndpoints::extractTlsBind,
            bind -> CallHomeTlsServer.builder()
                .withAddress(bind.getAddress())
                .withPort(bind.getPort())
                .withTimeout(configuration.connection$_$timeout$_$millis())
                .withMaxConnections(configuration.max$_$connections())
                .withAuthProvider(authProvider)
                .withStatusRecorder(statusRecorder)
                // A fresh context manager per server: closing a server closes its manager
                .withSessionContextManager(
                    mountService.createTlsSessionContextManager(authProvider, statusRecorder))
                .withNegotiationFactory(new NetconfClientSessionNegotiatorFactory(timer, Optional.empty(),
                    configuration.connection$_$timeout$_$millis(),
                    NetconfClientSessionNegotiatorFactory.DEFAULT_CLIENT_CAPABILITIES))
                .build());
        reg = dataBroker.registerDataListener(LogicalDatastoreType.CONFIGURATION, CallHomeListenEndpoints.ENDPOINTS,
            reconciler);
    }

    @Deactivate
    @Override
    public void close() {
        // Stop the notifications first, so that no new server is started after the current one is closed
        reg.close();
        reconciler.close();
    }
}
