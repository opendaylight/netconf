/*
 * Copyright (c) 2023 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.nb.rfc8040;

import static java.util.Objects.requireNonNull;

import java.util.Map;
import org.eclipse.jdt.annotation.NonNull;
import org.opendaylight.netconf.transport.http.HTTPServerLimits;
import org.opendaylight.netconf.transport.http.HTTPServerOverQuic;
import org.opendaylight.netconf.transport.http.HTTPServerOverTcp;
import org.opendaylight.netconf.transport.http.HTTPServerOverTls;
import org.opendaylight.netconf.transport.http.HttpServerStackConfiguration;
import org.opendaylight.netconf.transport.tcp.BootstrapFactory;
import org.opendaylight.restconf.api.query.PrettyPrintParam;
import org.opendaylight.restconf.server.MessageEncoding;
import org.opendaylight.restconf.server.NettyEndpoint;
import org.opendaylight.restconf.server.NettyEndpointConfiguration;
import org.opendaylight.restconf.server.OSGiNettyEndpoint;
import org.opendaylight.restconf.server.spi.EndpointConfiguration;
import org.opendaylight.restconf.server.spi.ErrorTagMapping;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.http.server.rev261103.http3.server.grouping.quic.under.http.QuicServerParametersBuilder;
import org.opendaylight.yang.gen.v1.urn.opendaylight.yang.quic.common.rev260901.Varint;
import org.opendaylight.yangtools.yang.common.Uint16;
import org.opendaylight.yangtools.yang.common.Uint32;
import org.opendaylight.yangtools.yang.common.Uint64;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.component.ComponentFactory;
import org.osgi.service.component.ComponentInstance;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.metatype.annotations.AttributeDefinition;
import org.osgi.service.metatype.annotations.Designate;
import org.osgi.service.metatype.annotations.ObjectClassDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Component managing global RESTCONF northbound configuration.
 */
@Component(service = { }, configurationPid = "org.opendaylight.restconf.nb.rfc8040")
@Designate(ocd = OSGiNorthbound.Configuration.class)
public final class OSGiNorthbound {
    @ObjectClassDefinition
    public @interface Configuration {
        // Note: these are mirrored in EndpointConfiguration

        @AttributeDefinition(
            name = "default pretty-print",
            description = "Control the default value of the '" + PrettyPrintParam.uriName + "' query parameter.")
        boolean pretty$_$print() default false;

        @AttributeDefinition(
            name = "Report 404 on data-missing",
            description = """
                Control the HTTP status code reporting of conditions corresponding to "data-missing". When this is set
                to true, the server will violate RFC8040 and report "404" instead of "409".

                For details and reasoning see https://www.rfc-editor.org/errata/eid5565 and
                https://mailarchive.ietf.org/arch/browse/netconf/?gbt=1&index=XcF9r3ek3LvZ4DjF-7_B8kxuiwA""")
        boolean data$_$missing$_$is$_$404() default false;

        @AttributeDefinition(min = "0", max = "" + EndpointConfiguration.SSE_MAXIMUM_FRAGMENT_LENGTH_MAX)
        int maximum$_$fragment$_$length() default 0;

        @AttributeDefinition(min = "0")
        int heartbeat$_$interval() default 10000;

        // Note: these are mirrored in JaxRsEndpointConfiguration

        @AttributeDefinition(name = "{+restconf}", description = """
            The value of RFC8040 {+restconf} URI template, pointing to the root resource. Must not end with '/'.""")
        String restconf() default "rests";

        // Note: below (+restconf above) are used in NettyEndpointConfiguration

        @AttributeDefinition
        String bind$_$address() default "0.0.0.0";

        @AttributeDefinition(min = "1", max = "65535")
        int bind$_$port() default 8182;

        @AttributeDefinition(name = "Number of Netty boss threads.", min = "0")
        int boss$_$threads() default 0;

        @AttributeDefinition(name = "Number of Netty worker threads", min = "0")
        int worker$_$threads() default 0;

        @AttributeDefinition(description = "Default encoding for outgoing messages. Expected 'xml' or 'json'.")
        String default$_$encoding() default "json";

        @AttributeDefinition(description = "Path to certificate file")
        String tls$_$certificate() default "";

        @AttributeDefinition(description = "Path to private key file")
        String tls$_$private$_$key() default "";

        @AttributeDefinition(min = "1", description = """
            The URI path of the RESTCONF API root resource. This value will be used as the result of {+restconf} URI
            Template. The format of this string must be conform to the "path-rootless" ABNF rule of RFC3986 and is
            subject to decoding of any percent-encoded octets. Valid examples include, without the double quotes:

              - "restconf", which is the default value and results in the same expansion as RFC8040, i.e. the RESTCONF
                data resource being located at /restconf/data
              - "foo/bar/baz", which results in the RESTCONF data resource being located at /foo/bar/baz/data
              - "foo%2f", which results in the RESTCONF data resource being located at /foo//data, where "foo/" is a
                single segment, i.e. must be correctly percent-encoded by clients attempting to access it.
            """)
        String api$_$root$_$path() default "restconf";

        @AttributeDefinition(
            name = "HTTP/1.1 outbound data object (chunk) size (bytes)",
            description = """
                Maximum size of an HTTP/1.1 chunk emitted during response streaming. Must be >= 1.

                This parameter controls the size of HTTP objects pushed to Netty for HTTP/1.1 responses. HTTP/2
                response object sizing follows the peer-advertised SETTINGS_MAX_FRAME_SIZE, while HTTP/3 uses the
                peer QUIC transport parameters.

                Its main purpose is to avoid out-of-memory issues when sending large response.
                """,
                min = "1")
        int http1$_$chunk$_$size() default 262144; // 256 KiB

        @AttributeDefinition(
            name = "HTTP/2 max frame size (bytes)",
            description = """
                Maximum HTTP/2 DATA frame payload size (SETTINGS_MAX_FRAME_SIZE) this server
                is willing to accept from clients. If not overridden, the RFC7540 default
                16384 is used. Valid range 16384–16777215.
                """,
            min = "16384", max = "16777215")
        int http2$_$max$_$frame$_$size() default 16384; // 16 KiB

        @AttributeDefinition(
            name = "HTTP/1.1 max request line length (bytes)",
            description = """
                Maximum length of an inbound HTTP/1.1 request line. A request exceeding it is rejected
                with '414 URI Too Long'. RFC9112 recommends supporting at least 8000 octets, so the
                default is above Netty's own 4096.
                """,
            min = "1")
        int http1$_$max$_$initial$_$line$_$length() default 8192; // 8 KiB

        @AttributeDefinition(
            name = "HTTP/1.1 max header section size (bytes)",
            description = """
                Maximum size of the inbound HTTP/1.1 header section. A request exceeding it is rejected
                with '431 Request Header Fields Too Large'. On HTTP/2 the same value is advertised as
                SETTINGS_MAX_HEADER_LIST_SIZE, which measures the uncompressed field list rather than the
                octets on the wire.
                """,
            min = "1")
        int http1$_$max$_$header$_$size() default 16384; // 16 KiB

        @AttributeDefinition(
            name = "HTTP/1.1 request decoder chunk size (bytes)",
            description = """
                Maximum size of a single HTTP object emitted by the HTTP/1.1 request decoder. This bounds how
                much of a request body reaches the pipeline at a time; it is not a limit on the body itself.

                Not to be confused with 'http1-chunk-size', which sizes outbound response chunks.
                """,
            min = "1")
        int http1$_$max$_$request$_$chunk$_$size() default 8192; // 8 KiB

        @AttributeDefinition(
            name = "HTTP max request body size (bytes)",
            description = """
                Maximum size of an aggregated inbound request body. A request exceeding it is rejected with
                '413 Content Too Large'. Applies to HTTP/1.1, HTTP/2 and HTTP/3 alike.
                """,
            min = "1")
        int http$_$request$_$body$_$max$_$size() default 262144; // 256 KiB

        @AttributeDefinition(
            name = "HTTP write buffer low watermark (bytes)",
            description = """
                Netty channel write buffer low watermark used for outbound backpressure.
                A channel becomes writable again when queued outbound bytes fall below this value.
                """,
            min = "0")
        int http$_$write$_$buffer$_$low$_$watermark() default 32768; // 32 KiB

        @AttributeDefinition(
            name = "HTTP write buffer high watermark (bytes)",
            description = """
                Netty channel write buffer high watermark used for outbound backpressure.
                A channel becomes unwritable when queued outbound bytes exceed this value.
                """,
            min = "0")
        int http$_$write$_$buffer$_$high$_$watermark() default 65536; // 64 KiB

        @AttributeDefinition(
            name = "HTTP/3 Alt-Svc max-age (seconds)",
            description = """
                Max-Age (ma) value advertised in Alt-Svc header for HTTP/3 (h3).
                Alt-Svc is defined by RFC7838(https://www.rfc-editor.org/rfc/rfc7838.html#section-3.1).
                HTTP/3 identifies itself via the "h3" ALPN token defined
                by RFC9114(https://www.rfc-editor.org/rfc/rfc9114.html#name-http-alternative-services).
                The advertised alternative service always uses bind-port.
                Set to 0 to disable Alt-Svc advertisement.
                The configured upper bound is implementation-defined (Integer.MAX_VALUE).
                """,
            min = "0", max = "2147483647")
        long http3$_$alt$_$svc$_$max$_$age() default 3600;

        @AttributeDefinition(
            name = "HTTP/3 initial max data (bytes)",
            description = """
                QUIC connection-level initial max data limit for HTTP/3.
                This configures the QUIC initial_max_data transport parameter defined in
                RFC9000(https://www.rfc-editor.org/rfc/rfc9000.html#section-18.2-4.14.1)
                The maximum value follows the QUIC variable-length integer encoding defined in
                RFC9000(https://www.rfc-editor.org/rfc/rfc9000.html#section-16), which allows values up to 2^62 - 1.
                """,
            min = "1", max = "4611686018427387903")
        long http3$_$initial$_$max$_$data() default 4L * 1024 * 1024;

        @AttributeDefinition(
            name = "HTTP/3 initial max stream data bidirectional remote (bytes)",
            description = """
                QUIC initial max stream data limit for remotely-initiated bidirectional streams.
                This configures the QUIC initial_max_stream_data_bidi_remote transport parameter defined in
                RFC9000(https://www.rfc-editor.org/rfc/rfc9000.html#section-18.2-4.18.1).
                The maximum value follows the QUIC variable-length integer encoding defined in
                RFC9000(https://www.rfc-editor.org/rfc/rfc9000.html#section-16), which allows values up to 2^62 - 1.
                Locally-initiated bidirectional stream limit is fixed to 262144 bytes.
                """,
            min = "0", max = "4611686018427387903")
        long http3$_$initial$_$max$_$stream$_$data$_$bidirectional$_$remote() default 256L * 1024;

        @AttributeDefinition(
            name = "HTTP/3 initial max bidirectional streams",
            description = """
                QUIC initial max number of bidirectional streams.
                This configures the QUIC initial_max_streams_bidi transport parameter defined in
                RFC9000(https://www.rfc-editor.org/rfc/rfc9000.html#section-18.2-4.22.1),
                The maximum value is constrained by
                RFC9000(https://www.rfc-editor.org/rfc/rfc9000.html#section-4.6).
                """,
            min = "0", max = "1152921504606846976")
        long http3$_$initial$_$max$_$streams$_$bidirectional() default 100;

        @AttributeDefinition(
            name = "HTTP/3 max idle timeout (milliseconds)",
            description = """
                QUIC max idle timeout. An HTTP/3 connection idle for longer than this is silently closed, even if
                the peer never sends a CONNECTION_CLOSE frame. This configures the QUIC max_idle_timeout transport
                parameter defined in RFC9000(https://www.rfc-editor.org/rfc/rfc9000.html#section-18.2-4.4.1).
                Set to 0 to not impose a limit on this side. The effective timeout is the lower of the non-zero
                values advertised by both endpoints, so the client's own limit still applies.
                A subscription's SSE stream is otherwise silent at the QUIC layer, so this must stay well above
                'heartbeat-interval', and 'heartbeat-interval' must not itself be 0, or a healthy but quiet
                subscription is closed once this timeout elapses. Nothing is sent either while a request is being
                processed, so this must also stay above the longest request processing time, e.g. the 60 seconds
                default request timeout of a mounted device.
                The maximum value follows the QUIC variable-length integer encoding defined in
                RFC9000(https://www.rfc-editor.org/rfc/rfc9000.html#section-16), which allows values up to 2^62 - 1.
                """,
            min = "0", max = "4611686018427387903")
        long http3$_$max$_$idle$_$timeout() default 120000;
    }

    private static final Logger LOG = LoggerFactory.getLogger(OSGiNorthbound.class);

    private final ComponentFactory<NettyEndpoint> nettyEndpointFactory;

    private ComponentInstance<NettyEndpoint> nettyEndpoint;
    private RestconfBootstrapFactory bootstrapFactory;
    private Map<String, ?> nettyEndpointProps;
    private RestconfBootstrapFactory.Configuration bootstrapFactoryConfig;

    @Activate
    public OSGiNorthbound(
            @Reference(target = "(component.factory=" + OSGiNettyEndpoint.FACTORY_NAME + ")")
            final ComponentFactory<NettyEndpoint> nettyEndpointFactory,
            final Configuration configuration) {
        this.nettyEndpointFactory = requireNonNull(nettyEndpointFactory);

        bootstrapFactoryConfig = newBootstrapConfiguration(configuration);
        bootstrapFactory = new RestconfBootstrapFactory(bootstrapFactoryConfig);

        nettyEndpointProps = newNettyEndpointProps(bootstrapFactory, configuration);
        nettyEndpoint = nettyEndpointFactory.newInstance(FrameworkUtil.asDictionary(nettyEndpointProps));

        LOG.info("Global RESTCONF northbound pools started");
    }

    @Modified
    void modified(final Configuration configuration) {
        // allocate new bootstrap factory if needed
        final var newBoostrapFactoryConfig = newBootstrapConfiguration(configuration);
        final var bootstrap = newBoostrapFactoryConfig.equals(bootstrapFactoryConfig) ? bootstrapFactory
            : new RestconfBootstrapFactory(newBoostrapFactoryConfig);

        final var newNettyEndpointProps = newNettyEndpointProps(bootstrap, configuration);
        if (!newNettyEndpointProps.equals(nettyEndpointProps)) {
            nettyEndpoint.dispose();
            nettyEndpointProps = newNettyEndpointProps;
            nettyEndpoint = nettyEndpointFactory.newInstance(FrameworkUtil.asDictionary(nettyEndpointProps));
            LOG.debug("Netty northbound restarted with {}", nettyEndpointProps);
        }

        // close and replace old bootstrap factory if needed
        if (bootstrap != bootstrapFactory) {
            bootstrapFactory.close();
            bootstrapFactoryConfig = newBoostrapFactoryConfig;
            bootstrapFactory = bootstrap;
        }

        LOG.debug("Applied {}", configuration);
    }

    @Deactivate
    void deactivate() {
        nettyEndpoint.dispose();
        nettyEndpoint = null;
        bootstrapFactory.close();
        bootstrapFactory = null;
        LOG.info("Global RESTCONF northbound pools stopped");
    }

    private static RestconfBootstrapFactory.Configuration newBootstrapConfiguration(final Configuration configuration) {
        return new RestconfBootstrapFactory.Configuration(configuration.boss$_$threads(),
            configuration.worker$_$threads());
    }

    private static Map<String, ?> newNettyEndpointProps(final BootstrapFactory bootstrapFactory,
            final Configuration configuration) {
        // FIXME: do not start the endpoint if we fail to read the files (i.e. secure-on-failure)!
        // TODO: why are we even using separate files here?
        final var tlsCertKey = TlsUtils.readCertificateKey(configuration.tls$_$certificate(),
            configuration.tls$_$private$_$key());

        final var limits = new HTTPServerLimits(
            configuration.http1$_$max$_$initial$_$line$_$length(),
            configuration.http1$_$max$_$header$_$size(),
            configuration.http1$_$max$_$request$_$chunk$_$size(),
            configuration.http$_$request$_$body$_$max$_$size(),
            configuration.http2$_$max$_$frame$_$size());

        final var transport = tlsCertKey != null
            ? HTTPServerOverTls.of(configuration.bind$_$address(), configuration.bind$_$port(),
                tlsCertKey.certificate(), tlsCertKey.privateKey(), limits)
            : HTTPServerOverTcp.of(configuration.bind$_$address(), configuration.bind$_$port(), limits);
        final var http3Transport = tlsCertKey != null
            ? new HttpServerStackConfiguration(HTTPServerOverQuic.of(
                configuration.bind$_$address(), configuration.bind$_$port(),
                tlsCertKey.certificate(), tlsCertKey.privateKey(),
                new QuicServerParametersBuilder()
                    .setInitialMaxData(new Varint(Uint64.valueOf(configuration.http3$_$initial$_$max$_$data())))
                    .setInitialMaxStreamDataBidiRemote(new Varint(Uint64.valueOf(
                        configuration.http3$_$initial$_$max$_$stream$_$data$_$bidirectional$_$remote())))
                    .setInitialMaxStreamsBidi(
                        Uint32.valueOf(configuration.http3$_$initial$_$max$_$streams$_$bidirectional()))
                    .setMaxIdleTimeout(new Varint(Uint64.valueOf(configuration.http3$_$max$_$idle$_$timeout())))
                    .build()))
            : null;
        if (http3Transport != null) {
            final var idleTimeout = configuration.http3$_$max$_$idle$_$timeout();
            final var heartbeatInterval = configuration.heartbeat$_$interval();
            if (idleTimeout != 0 && (heartbeatInterval == 0 || 3L * heartbeatInterval > idleTimeout)) {
                LOG.warn("""
                    http3-max-idle-timeout ({} ms) is less than three times heartbeat-interval ({} ms, 0 means \
                    disabled). A quiet HTTP/3 subscription may be silently closed once a heartbeat is lost or delayed. \
                    Raise 'http3-max-idle-timeout' to at least three times 'heartbeat-interval', or lower \
                    'heartbeat-interval' to at most a third of it.""", idleTimeout, heartbeatInterval);
            }
        }

        // advertise non-zero h3 support only when we have TLS (h3 requirement)
        final var altSvc = tlsCertKey != null
            ? buildAltSvcHeader(configuration.bind$_$port(), configuration.http3$_$alt$_$svc$_$max$_$age())
            : buildAltSvcHeader(configuration.bind$_$port(), 0);

        return OSGiNettyEndpoint.props(bootstrapFactory, new NettyEndpointConfiguration(
            configuration.data$_$missing$_$is$_$404() ? ErrorTagMapping.ERRATA_5565 : ErrorTagMapping.RFC8040,
            PrettyPrintParam.of(configuration.pretty$_$print()),
            Uint16.valueOf(configuration.maximum$_$fragment$_$length()),
            Uint32.valueOf(configuration.heartbeat$_$interval()), configuration.api$_$root$_$path(),
            parseDefaultEncoding(configuration.default$_$encoding()), new HttpServerStackConfiguration(transport),
            Uint32.valueOf(configuration.http1$_$chunk$_$size()),
            Uint32.valueOf(configuration.http$_$write$_$buffer$_$low$_$watermark()),
            Uint32.valueOf(configuration.http$_$write$_$buffer$_$high$_$watermark()),
            altSvc, Uint32.valueOf(configuration.http3$_$alt$_$svc$_$max$_$age()), http3Transport)
        );
    }

    private static @NonNull MessageEncoding parseDefaultEncoding(final String str) {
        if ("json".equalsIgnoreCase(str)) {
            return MessageEncoding.JSON;
        }
        if ("xml".equalsIgnoreCase(str)) {
            return MessageEncoding.XML;
        }
        throw new IllegalArgumentException("Invalid default-encoding '" + str + "'");
    }

    private static @NonNull String buildAltSvcHeader(final int bindPort, final long maxAgeSeconds) {
        if (maxAgeSeconds < 0 || maxAgeSeconds > 2147483647) {
            throw new IllegalArgumentException("Invalid max-age " + maxAgeSeconds);
        }
        if (bindPort <= 0 || bindPort > 65535) {
            throw new IllegalArgumentException("Invalid bind port " + bindPort);
        }
        return "h3=\":%d\"; ma=%d".formatted(bindPort, maxAgeSeconds);
    }
}
