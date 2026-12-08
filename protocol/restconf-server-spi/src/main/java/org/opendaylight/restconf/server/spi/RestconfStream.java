/*
 * Copyright (c) 2016 Cisco Systems, Inc. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static java.util.Objects.requireNonNull;

import com.google.common.annotations.Beta;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.MoreObjects;
import com.google.common.base.MoreObjects.ToStringHelper;
import com.google.common.collect.ImmutableMap;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.UnsupportedEncodingException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import javax.xml.xpath.XPathExpressionException;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.netconf.databind.SubscriptionFilter;
import org.opendaylight.restconf.server.api.EventStreamGetParams;
import org.opendaylight.restconf.server.api.ServerRequest;
import org.opendaylight.restconf.server.api.TransportSession;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.Encoding;
import org.opendaylight.yangtools.concepts.AbstractRegistration;
import org.opendaylight.yangtools.concepts.Registration;
import org.opendaylight.yangtools.databind.RequestException;
import org.opendaylight.yangtools.yang.common.Empty;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.common.Uint32;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A RESTCONF notification event stream. Each stream produces a number of events encoded in at least one encoding. The
 * set of supported encodings is available through {@link #encodings()}.
 *
 * @param <T> Type of processed events
 */
public sealed class RestconfStream<T> permits LegacyRestconfStream {
    /**
     * A service which knows where instantiated streams can be located. This is typically tied to a server endpoint
     * providing access to <a href="https://www.rfc-editor.org/rfc/rfc8040#section-6.2">RFC8040 event streams</a>.
     */
    @NonNullByDefault
    public interface LocationProvider {
        /**
         * Return the base location URL of the streams service based on request URI.
         *
         * @param restconfURI request base URI, with trailing slash
         * @return base location URL
         */
        URI baseStreamLocation(URI restconfURI);
    }

    /**
     * A sink of events for a {@link RestconfStream}.
     */
    @NonNullByDefault
    public interface Sink<T> {
        /**
         * Publish a set of events generated from input data.
         *
         * @param modelContext An {@link EffectiveModelContext} used to format the input
         * @param input Input data
         * @param now Current time
         * @throws NullPointerException if any argument is {@code null}
         */
        void publish(EffectiveModelContext modelContext, T input, Instant now);

        /**
         * Called when the stream has reached its end.
         */
        void endOfStream();
    }

    /**
     * A source of events for a {@link RestconfStream}.
     */
    public abstract static class Source<T> {
        // ImmutableMap because it retains iteration order
        final @NonNull ImmutableMap<QName, ? extends EventFormatterFactory<T>> encodings;

        protected Source(final ImmutableMap<QName, ? extends EventFormatterFactory<T>> encodings) {
            if (encodings.isEmpty()) {
                throw new IllegalArgumentException("A source must support at least one encoding");
            }
            this.encodings = encodings;
        }

        protected abstract @NonNull Registration start(Sink<T> sink);

        @Override
        public final String toString() {
            return addToStringAttributes(MoreObjects.toStringHelper(this)).toString();
        }

        protected ToStringHelper addToStringAttributes(final ToStringHelper helper) {
            return helper.add("encodings", encodings.keySet());
        }
    }

    /**
     * Interface for session handler that is responsible for sending of data over established session.
     */
    @NonNullByDefault
    public interface Sender {
        /**
         * Interface for sending String message through one of implementation.
         *
         * @param data Message data to be send.
         */
        void sendDataMessage(String data);

        /**
         * Called when the stream has reached its end. The handler should close all underlying resources.
         */
        void endOfStream();
    }

    /**
     * An entity managing allocation and lookup of {@link RestconfStream}s.
     */
    public interface Registry {
        /**
         * Get a {@link RestconfStream} by its name.
         *
         * @param name Stream name.
         * @return A {@link RestconfStream}, or {@code null} if the stream with specified name does not exist.
         * @throws NullPointerException if {@code name} is {@code null}
         */
        @Nullable RestconfStream<?> lookupStream(String name);

        /**
         * Create a {@link RestconfStream} with a unique name. This method will atomically generate a stream name,
         * create the corresponding instance and register it.
         *
         * @param <T> Stream type
         * @param request {@link ServerRequest} for this invocation
         * @param restconfURI resolved {@code {+restconf}} resource name
         * @param source Stream instance
         * @param description Stream descriptiion
         * @throws NullPointerException if any argument is {@code null}
         */
        <T> void createStream(ServerRequest<RestconfStream<T>> request, URI restconfURI, Source<T> source,
            String description);

        /**
         * Create a legacy {@link RestconfStream} with a unique name. This method will atomically generate a stream
         * name, create the corresponding instance and register it.
         * Difference compared to normal {@link RestconfStream} created by {@link Registry#createStream} is that legacy
         * stream is automatically closed after last {@link Subscriber} is removed.
         *
         * @param <T> Stream type
         * @param request {@link ServerRequest} for this invocation
         * @param restconfURI resolved {@code {+restconf}} resource name
         * @param source Stream instance
         * @param description Stream descriptiion
         * @throws NullPointerException if any argument is {@code null}
         */
        @Deprecated(since = "9.0.0", forRemoval = true)
        <T> void createLegacyStream(ServerRequest<RestconfStream<T>> request, URI restconfURI, Source<T> source,
            String description);

        /**
         * Establish a new RFC8639 subscription to a stream. The request will be completed with the subscription ID of
         * the established subscription.
         *
         * @param request {@link ServerRequest} for this invocation
         * @param streamName requested stream name
         * @param encoding requested encoding
         * @param filter optional filter
         * @param stopTime optional stop-time
         * @throws NullPointerException if {@code encoding} or {@code streamName} is {@code null}
         */
        @NonNullByDefault
        void establishSubscription(ServerRequest<Uint32> request, String streamName, QName encoding,
            @Nullable SubscriptionFilter filter, @Nullable Instant stopTime);

        /**
         * Modify existing RFC8639 subscription to a stream.
         *
         * @param request {@link ServerRequest} for this invocation
         * @param id of subscription
         * @param filter new filter
         * @throws NullPointerException if {@code request}, {@code id} or {@code filter} is {@code null}
         */
        @NonNullByDefault
        void modifySubscription(ServerRequest<Subscription<?>> request, Uint32 id, SubscriptionFilter filter,
                @Nullable Instant stopTime);

        /**
         * Lookup an existing subscription.
         *
         * @param id subscription ID
         * @return A {@link Subscription}, or {@code null} if the stream with specified name does not exist.
         */
        @Nullable Subscription<?> lookupSubscription(Uint32 id);
    }

    /**
     * A handle to a RFC8639 subscription.
     *
     * @param <T> Type of processed events
     */
    // FIXME: rename to Rfc8639Subscription to avoid ambiguity
    // FIXME: sealed and permit DynamicSubscription and (unimplemented) ConfiguredSubscription
    @Beta
    public abstract static non-sealed class Subscription<T> extends Subscriber<T> {
        // FIXME: hide these two as the dust settles
        final @NonNull EventFilterFactory<T> filterFactory;
        final @NonNull EventFormatter<T> eventFormatter;
        private final @NonNull RestconfStream<T> stream;
        private final @NonNull TransportSession session;
        private final @NonNull String receiverName;
        private final @NonNull QName encoding;
        private final @NonNull Uint32 id;

        @SuppressFBWarnings(value = "UWF_UNWRITTEN_FIELD",
            justification = "https://github.com/spotbugs/spotbugs/issues/2749")
        private volatile QName terminated;
        private @NonNull SubscriptionState state = SubscriptionState.ACTIVE;
        private @Nullable Instant stopTime;

        // TODO: collect factory+encoding+formatter into a DTO that is separately allocated, moving the throws
        //       declaration there
        private Subscription(final RestconfStream<T> stream, final EventFormatterFactory<T> factory,
                final QName encoding, final Uint32 id, final String receiverName, final TransportSession session) {
            this.stream = requireNonNull(stream);
            filterFactory = requireNonNull(factory);
            this.encoding = requireNonNull(encoding);
            this.id = requireNonNull(id);
            this.receiverName = requireNonNull(receiverName);
            this.session = requireNonNull(session);
            eventFormatter = factory.getFormatter(TextParameters.EMPTY);
        }

        Subscription(final RestconfStream<T> stream, final QName encoding, final Uint32 id, final String receiverName,
                final TransportSession session) throws UnsupportedEncodingException {
            this(stream, stream.getFactory(encoding), encoding, id, receiverName, session);
        }

        /**
         * {@return the {@code subscription id}}
         */
        @NonNullByDefault
        public final Uint32 id() {
            return id;
        }

        /**
         * {@return the {@code receiver name}}
         */
        // FIXME: better name: this is used for reporting the operational state while there are no subscribers, when
        //        this name is used.
        //        clarify the contract and the implementation
        @NonNullByDefault
        public final String receiverName() {
            return receiverName;
        }

        /**
         * {@return the event encoding}
         */
        @NonNullByDefault
        public final QName encoding() {
            return encoding;
        }

        /**
         * {@return the {@link RestconfStream}}
         */
        @NonNullByDefault
        final RestconfStream<T> stream() {
            return stream;
        }

        /**
         * {@return the {@code stream name}}
         */
        @NonNullByDefault
        public final String streamName() {
            return stream.name;
        }

        /**
         * {@return the filter specification of this session}
         */
        abstract SubscriptionFilter.@Nullable Definition filterSpec();

        /**
         * {@return the {@code subscription state}}
         */
        @NonNullByDefault
        public final SubscriptionState state() {
            return state;
        }

        /**
         * Sets the {@code subscription state}.
         *
         * @param newState the state to set
         * @throws IllegalStateException if the subscription cannot be moved to the new state
         */
        @NonNullByDefault
        final void setState(final SubscriptionState newState) {
            if (!state.canMoveTo(newState)) {
                throw new IllegalStateException("Cannot transition from " + state + " to " + newState);
            }
            state = newState;
        }

        /**
         * {@return the {@code subscription session}}
         */
        // FIXME: do we need to leak this?
        @NonNullByDefault
        public final TransportSession session() {
            return session;
        }

        /**
         * {@return the {@code subscription stop time}}
         */
        public final @Nullable Instant stopTime() {
            return stopTime;
        }

        final void setStopTime(final @Nullable Instant newStopTime) {
            stopTime = newStopTime;
        }

        /**
         * {@return the list of receivers}
         */
        @VisibleForTesting
        public abstract List<String> receiversNames();

        final void unsubscribe() {
            stream.removeSubscriber(this);
        }

        /**
         * Add a new receiver with this subscription, forwarding events to the specified {@link Sender}.
         *
         * @param request a {@link ServerRequest} completing with a {@link Registration} of the receiver
         * @param sender the {@link Sender} backing the new receiver
         */
        @NonNullByDefault
        public abstract void addReceiver(ServerRequest<Registration> request, Sender sender);

        @NonNullByDefault
        public final void terminate(final ServerRequest<Empty> request, final QName reason) {
            setState(SubscriptionState.END);
            final var witness = (QName) TERMINATED_VH.compareAndExchangeRelease(this, null, requireNonNull(reason));
            if (witness != null) {
                request.failWith(new RequestException("Subscription already terminated with " + witness));
                return;
            }

            LOG.debug("Terminating subscription {} due to {}", id(), reason);
            terminateImpl(request, reason);
        }

        @NonNullByDefault
        public abstract void publishStateNotif(String message);

        /**
         * Terminates this subscription and completes the caller's {@link ServerRequest}.
         *
         * <p>This method:
         * <ol>
         *   <li>Asynchronously removes the subscription from the OPERATIONAL datastore via
         *       {@code removeSubscription(id, reason)}.</li>
         *   <li>On success: removes the in-memory subscription from {@code subscriptions}, triggers
         *       {@code subscriptionRemoved(id)} to reschedule stop-time handling, notifies all receivers with
         *       {@code Subscriber#endOfStream()}, and completes {@code request} with {@link Empty}.</li>
         *   <li>On failure: leaves the subscription in memory and completes {@code request} with
         *       {@link RequestException}.</li>
         * </ol>
         *
         * <p>State notifications (e.g. {@code subscription-terminated}) are published by the registry's
         * {@code removeSubscription(...)} implementation.
         *
         * <h4>Usage</h4>
         * Use this variant when the termination is triggered by an external RPC/HTTP request and a reply
         * must be delivered. For internal tear-downs with no outward reply, prefer {@link #terminateInternal(QName)}.
         *
         * @param request the request to complete (must not be {@code null})
         * @param reason  IETF {@code subscription-terminated} reason identity (e.g. {@code NoSuchSubscription.QNAME})
         */
        @NonNullByDefault
        protected abstract void terminateImpl(ServerRequest<Empty> request, QName reason);

        /**
         * Terminates this subscription without completing an external {@link ServerRequest}.
         *
         * <p>Semantics are the same as {@link #terminateImpl(ServerRequest, QName)} except no request is completed.
         * This is intended for internal tear-downs (e.g., invalidated filter, transport loss, or stop-time expiry)
         * where there is no client waiting for a response.
         *
         * <p>On success, the subscription is removed from the OPERATIONAL datastore and from the in-memory registry,
         * receivers are closed with {@code endOfStream()}, and the registry publishes the appropriate state
         * notification. On failure, the subscription remains in memory and the exception is logged.
         *
         * @param reason IETF {@code subscription-terminated} reason identit (e.g. {@code FilterUnavailable.QNAME},
         *      {@code StreamUnavailable.QNAME})
         */
        protected abstract void terminateInternal(QName reason);

        final void stopTimeReached()  {
            if (state != SubscriptionState.END) {
                setState(SubscriptionState.END);
                stopSubscription();
            }
        }

        abstract void stopSubscription();

        @Nullable QName terminated() {
            return (QName) TERMINATED_VH.getVolatile(this);
        }

        @VisibleForTesting
        public abstract void suspendSubscription(QName reason);

        abstract void resumeSubscription();

        /**
         * {@return the operational state of this subscription in Binding format}
         */
        @NonNullByDefault
        public abstract org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909
            .subscriptions.Subscription toOperational();

        @Override
        final EventFormatter<T> formatter() {
            return eventFormatter;
        }

        @Override
        final EventFilter<T> filter() {
            return state == SubscriptionState.ACTIVE ? eventFilter() : RejectingEventFilter.instance();
        }

        @NonNullByDefault
        abstract EventFilter<T> eventFilter();

        @Override
        final void sendDataMessage(final @Nullable String data) {
            if (data != null) {
                sendEvent(data);
            } else {
                excludeEvent();
            }
        }

        abstract void excludeEvent();

        @NonNullByDefault
        abstract void sendEvent(String data);

        @Override
        public final String toString() {
            return addToStringAttributes(MoreObjects.toStringHelper(this).omitNullValues()).toString();
        }

        @NonNullByDefault
        protected ToStringHelper addToStringAttributes(final ToStringHelper helper) {
            helper
                .add("id", id)
                .add("encoding", encoding)
                .add("stream", streamName())
                .add("receiver", receiverName)
                .add("filter", filterSpec());
            final var stopTime = stopTime();
            if (stopTime != null) {
                helper.add("stopTime", stopTime);
            }
            return helper.add("terminated", terminated);
        }
    }

    /**
     * Logical state of a {@link Subscription}.
     */
    public enum SubscriptionState {
        /**
         * State assigned upon successful subscription or after suspended state is lifted.
         */
        ACTIVE {
            @Override
            public boolean canMoveTo(final SubscriptionState newState) {
                return switch (newState) {
                    case ACTIVE -> false;
                    case END, SUSPENDED -> true;
                };
            }
        },
        /**
         * State assigned by the publisher when there is no sufficient CPU or bandwidth available to service the
         * subscription.
         */
        SUSPENDED {
            @Override
            public boolean canMoveTo(final SubscriptionState newState) {
                return switch (newState) {
                    case ACTIVE, END -> true;
                    case SUSPENDED -> false;
                };
            }
        },
        /**
         * State assigned upon termination of subscription.
         */
        END {
            @Override
            public boolean canMoveTo(final SubscriptionState newState) {
                return false;
            }
        };

        /**
         * Returns {@code true} if a subscription can move from this state to a propose new state.
         *
         * @param newState proposed new state
         * @return {@code true} if the transition to {@code newState} is allowed
         */
        public abstract boolean canMoveTo(SubscriptionState newState);
    }

    private static final Logger LOG = LoggerFactory.getLogger(RestconfStream.class);
    private static final VarHandle SUBSCRIBERS_VH;
    private static final VarHandle TERMINATED_VH;

    static {
        final var lookup = MethodHandles.lookup();
        try {
            SUBSCRIBERS_VH = lookup.findVarHandle(RestconfStream.class, "subscribers", Subscribers.class);
            TERMINATED_VH = lookup.findVarHandle(Subscription.class, "terminated", QName.class);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final @NonNull Sink<T> sink = new Sink<>() {
        @Override
        public void publish(final EffectiveModelContext modelContext, final T input, final Instant now) {
            final var local = acquireSubscribers();
            if (local != null) {
                local.publish(modelContext, input, now);
            } else {
                LOG.debug("Ignoring publish() on terminated stream {}", RestconfStream.this);
            }
        }

        @Override
        public void endOfStream() {
            // Atomic assertion we are ending plus guarded cleanup
            final var local = (Subscribers<T>) SUBSCRIBERS_VH.getAndSetRelease(RestconfStream.this, null);
            if (local != null) {
                terminate();
                local.endOfStream();
            }
        }
    };

    private final @NonNull AbstractRestconfStreamRegistry registry;
    private final @NonNull Source<T> source;
    private final @NonNull String name;

    // Accessed via SUBSCRIBERS, 'null' indicates we have been shut down
    @SuppressFBWarnings(value = "URF_UNREAD_FIELD", justification = "https://github.com/spotbugs/spotbugs/issues/2749")
    private volatile Subscribers<T> subscribers = Subscribers.empty();

    private Registration registration;

    public RestconfStream(final AbstractRestconfStreamRegistry registry, final Source<T> source, final String name) {
        this.registry = requireNonNull(registry);
        this.source = requireNonNull(source);
        this.name = requireNonNull(name);
    }

    /**
     * {@return the stream name}
     */
    public final @NonNull String name() {
        return name;
    }

    /**
     * Get supported {@link Encoding}s. The set is guaranteed to contain at least one element and does not contain
     * {@code null}s.
     *
     * @return supported encodings
     */
    @SuppressWarnings("null")
    public final @NonNull Set<QName> encodings() {
        return source.encodings.keySet();
    }

    @NonNull EventFormatterFactory<T> getFactory(final QName encoding) throws UnsupportedEncodingException {
        final var factory = source.encodings.get(requireNonNull(encoding));
        if (factory == null) {
            throw new UnsupportedEncodingException("Stream '" + name + "' does not support " + encoding);
        }
        return factory;
    }

    /**
     * Registers {@link Sender} subscriber.
     *
     * @param handler SSE session handler.
     * @param encoding Requested event stream encoding
     * @param params Reception parameters
     * @return A new {@link Registration}, or {@code null} if the subscriber cannot be added
     * @throws NullPointerException if any argument is {@code null}
     * @throws UnsupportedEncodingException if {@code encoding} is not supported
     * @throws XPathExpressionException if requested filter is not valid
     */
    public @Nullable Registration addSubscriber(final @NonNull Sender handler, final @NonNull QName encoding,
            final @NonNull EventStreamGetParams params) throws UnsupportedEncodingException, XPathExpressionException {
        final var factory = getFactory(encoding);
        final var startTime = params.startTime();
        if (startTime != null) {
            throw new IllegalArgumentException("Stream " + name + " does not support replay");
        }

        final var leafNodes = params.leafNodesOnly() != null && params.leafNodesOnly().value();
        final var skipData = params.skipNotificationData() != null && params.skipNotificationData().value();
        final var changedLeafNodes = params.changedLeafNodesOnly() != null && params.changedLeafNodesOnly().value();
        final var childNodes = params.childNodesOnly() != null && params.childNodesOnly().value();

        final var textParams = new TextParameters(leafNodes, skipData, changedLeafNodes, childNodes);

        final var filterParam = params.filter();
        final var filterValue = filterParam == null ? null : filterParam.paramValue();
        final var filter = filterValue == null || filterValue.isEmpty() ? AcceptingEventFilter.<T>instance()
            : factory.newXPathFilter(filterValue);
        final var formatter = factory.getFormatter(textParams);

        // Lockless add of a subscriber. If we observe a null this stream is dead before the new subscriber could be
        // added.
        final var subscriber = new Rfc8040Subscriber<>(formatter, filter, handler);
        return !addSubscriber(subscriber) ? null : new AbstractRegistration() {
            @Override
            protected void removeRegistration() {
                removeSubscriber(subscriber);
            }

            @Override
            protected ToStringHelper addToStringAttributes(final ToStringHelper helper) {
                return super.addToStringAttributes(helper.add("subscriber", subscriber));
            }
        };
    }

    boolean addSubscriber(final Subscriber<T> subscriber) {
        var observed = acquireSubscribers();
        while (observed != null) {
            final var next = observed.add(subscriber);
            final var witness = (Subscribers<T>) SUBSCRIBERS_VH.compareAndExchangeRelease(this, observed, next);
            if (witness == observed) {
                LOG.debug("Subscriber {} is added.", subscriber);
                if (observed instanceof Subscribers.Empty) {
                    // We have became non-empty, start the source
                    startSource();
                }
                return true;
            }

            // We have raced: retry the operation
            observed = witness;
        }

        return false;
    }

    /**
     * Removes a {@link Subscriber}.
     *
     * <p>If this was the last subscriber we decide based on implementation what should
     * happen with this stream.
     * If it was created by {@link Registry#createLegacyStream} it will be shut down and its removal from global state
     * should be initiated.
     * If it was created by {@link Registry#createStream} we keep the stream running.
     *
     * @param subscriber The {@link Subscriber} to remove
     * @throws NullPointerException if {@code subscriber} is {@code null}
     */
    void removeSubscriber(final Subscriber<T> subscriber) {
        final var toRemove = requireNonNull(subscriber);
        var observed = acquireSubscribers();
        while (observed != null) {
            final var next = observed.remove(toRemove);
            final var witness = (Subscribers<T>) SUBSCRIBERS_VH.compareAndExchangeRelease(this, observed, next);
            if (witness == observed) {
                LOG.debug("Subscriber {} is removed", subscriber);
                if (next == null) {
                    // We have lost the last subscriber.
                    onLastSubscriber();
                }
                return;
            }

            // We have raced: retry the operation
            observed = witness;
        }
    }

    @Deprecated(since = "9.0.0", forRemoval = true)
    void onLastSubscriber() {
        //no-op
    }

    private Subscribers<T> acquireSubscribers() {
        return (Subscribers<T>) SUBSCRIBERS_VH.getAcquire(this);
    }

    private void startSource() {
        // We have not started the stream yet, make sure that happens. This is a bit more involved, as the source may
        // immediately issue endOfStream(), which in turn invokes terminate(). But at that point start() has not return
        // and therefore registration is still null -- and thus we need to see if we are still on-line.
        final var reg = source.start(sink);
        synchronized (this) {
            if (acquireSubscribers() == null) {
                reg.close();
            } else {
                registration = reg;
            }
        }
    }

    void terminate() {
        synchronized (this) {
            if (registration != null) {
                registration.close();
                registration = null;
            }
        }
        registry.removeStream(this);
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this).add("name", name).add("source", source).toString();
    }
}
