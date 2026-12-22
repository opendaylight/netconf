/*
 * Copyright (c) 2026 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import static com.google.common.util.concurrent.MoreExecutors.directExecutor;

import com.google.common.util.concurrent.FluentFuture;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import java.net.InetSocketAddress;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.mdsal.binding.api.DataBroker;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.mdsal.common.api.OptimisticLockFailedException;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.inet.types.rev130715.IetfInetUtil;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.inet.types.rev130715.IpAddress;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.inet.types.rev130715.Ipv4Address;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.inet.types.rev130715.PortNumber;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.netconf.client.rev251204.netconf.client.listen.stack.grouping.transport.SshBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.netconf.client.rev251204.netconf.client.listen.stack.grouping.transport.TlsBuilder;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.tcp.server.rev241010.tcp.server.grouping.LocalBind;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.tcp.server.rev241010.tcp.server.grouping.LocalBindBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.global.Endpoints;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.global.EndpointsBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.global.endpoints.Endpoint;
import org.opendaylight.yang.gen.v1.urn.opendaylight.params.xml.ns.yang.netconf.callhome.server.rev260605.netconf.callhome.server.global.endpoints.EndpointBuilder;
import org.opendaylight.yangtools.binding.DataObjectIdentifier;
import org.opendaylight.yangtools.binding.util.BindingMap;
import org.opendaylight.yangtools.yang.common.Uint16;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default Call Home listen endpoints, and the logic that seeds them into the configuration datastore.
 *
 * <p>{@code /netconf-callhome-server/global/endpoints} is the single source of the Call Home listen configuration.
 * So that a fresh installation listens on the IANA-assigned ports without any manual configuration, an SSH endpoint
 * ({@value #DEFAULT_SSH_ENDPOINT}, {@code 0.0.0.0:4334}) and a TLS endpoint ({@value #DEFAULT_TLS_ENDPOINT},
 * {@code 0.0.0.0:4335}) are written when the {@code endpoints} container is absent. An existing {@code endpoints}
 * container is never modified.
 *
 * <p>The seeded endpoints carry no {@code transport-params}: their absence means the default SSH algorithms are used.
 */
@NonNullByDefault
final class CallHomeListenDefaults {
    static final String DEFAULT_SSH_ENDPOINT = "default-ssh";
    static final String DEFAULT_TLS_ENDPOINT = "default-tls";
    static final IpAddress DEFAULT_HOST = new IpAddress(new Ipv4Address("0.0.0.0"));
    static final PortNumber DEFAULT_SSH_PORT = new PortNumber(Uint16.valueOf(4334));
    static final PortNumber DEFAULT_TLS_PORT = new PortNumber(Uint16.valueOf(4335));
    static final InetSocketAddress DEFAULT_SSH_BIND = new InetSocketAddress(
        IetfInetUtil.inetAddressFor(DEFAULT_HOST), DEFAULT_SSH_PORT.getValue().toJava());
    static final InetSocketAddress DEFAULT_TLS_BIND = new InetSocketAddress(
        IetfInetUtil.inetAddressFor(DEFAULT_HOST), DEFAULT_TLS_PORT.getValue().toJava());

    private static final Logger LOG = LoggerFactory.getLogger(CallHomeListenDefaults.class);
    private static final DataObjectIdentifier<Endpoints> ENDPOINTS = CallHomeListenEndpoints.ENDPOINTS;

    private CallHomeListenDefaults() {
        // Hidden on purpose.
    }

    /**
     * Asynchronously writes the default listen endpoints, unless the {@code endpoints} container already exists.
     * This method does not block and never throws: the outcome is logged.
     *
     * <p>When several cluster members seed concurrently, all but one commit fail with an
     * {@link OptimisticLockFailedException}. That means the endpoints have already been seeded, so it is logged at
     * debug level only.
     *
     * @param dataBroker the data broker
     * @return a future completing with {@code true} if the defaults were written, {@code false} if the endpoints were
     *     already present, or failing if the read or the commit failed
     */
    static FluentFuture<Boolean> seed(final DataBroker dataBroker) {
        final var tx = dataBroker.newReadWriteTransaction();
        final var future = tx.exists(LogicalDatastoreType.CONFIGURATION, ENDPOINTS).transformAsync(exists -> {
            if (exists) {
                tx.cancel();
                return Futures.immediateFuture(false);
            }
            // Creates the 'global' presence container if needed, without touching its other children.
            tx.mergeParentStructurePut(LogicalDatastoreType.CONFIGURATION, ENDPOINTS, defaultEndpoints());
            return tx.commit().transform(info -> true, directExecutor());
        }, directExecutor());

        future.addCallback(new FutureCallback<>() {
            @Override
            public void onSuccess(final Boolean written) {
                if (written) {
                    LOG.info("Seeded default Call Home listen endpoints: SSH on {}:{}, TLS on {}:{}",
                        DEFAULT_HOST.stringValue(), DEFAULT_SSH_PORT.getValue(), DEFAULT_HOST.stringValue(),
                        DEFAULT_TLS_PORT.getValue());
                } else {
                    LOG.debug("Call Home listen endpoints already configured, not seeding defaults");
                }
            }

            @Override
            public void onFailure(final Throwable cause) {
                // A no-op if the transaction has already been committed, i.e. when the commit itself failed.
                tx.cancel();
                if (cause instanceof OptimisticLockFailedException) {
                    LOG.debug("Call Home listen endpoints were concurrently seeded elsewhere", cause);
                } else {
                    LOG.warn("Failed to seed default Call Home listen endpoints", cause);
                }
            }
        }, directExecutor());
        return future;
    }

    /**
     * {@return the default listen endpoints}
     */
    static Endpoints defaultEndpoints() {
        return new EndpointsBuilder()
            .setEndpoint(BindingMap.of(defaultSshEndpoint(), defaultTlsEndpoint()))
            .build();
    }

    private static Endpoint defaultSshEndpoint() {
        return new EndpointBuilder()
            .setName(DEFAULT_SSH_ENDPOINT)
            .setTransport(new SshBuilder()
                .setSsh(new org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.netconf.client.rev251204
                    .netconf.client.listen.stack.grouping.transport.ssh.SshBuilder()
                    .setTcpServerParameters(new org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.netconf
                        .client.rev251204.netconf.client.listen.stack.grouping.transport.ssh.ssh
                        .TcpServerParametersBuilder()
                        .setLocalBind(BindingMap.of(localBind(DEFAULT_SSH_PORT)))
                        .build())
                    .build())
                .build())
            .build();
    }

    private static Endpoint defaultTlsEndpoint() {
        return new EndpointBuilder()
            .setName(DEFAULT_TLS_ENDPOINT)
            .setTransport(new TlsBuilder()
                .setTls(new org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.netconf.client.rev251204
                    .netconf.client.listen.stack.grouping.transport.tls.TlsBuilder()
                    .setTcpServerParameters(new org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.netconf
                        .client.rev251204.netconf.client.listen.stack.grouping.transport.tls.tls
                        .TcpServerParametersBuilder()
                        .setLocalBind(BindingMap.of(localBind(DEFAULT_TLS_PORT)))
                        .build())
                    .build())
                .build())
            .build();
    }

    private static LocalBind localBind(final PortNumber port) {
        return new LocalBindBuilder().setLocalAddress(DEFAULT_HOST).setLocalPort(port).build();
    }
}
