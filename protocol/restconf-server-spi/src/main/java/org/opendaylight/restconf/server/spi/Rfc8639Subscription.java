/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static java.util.Objects.requireNonNull;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.MoreObjects;
import com.google.common.base.MoreObjects.ToStringHelper;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.UnsupportedEncodingException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.time.Instant;
import java.util.List;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.netconf.databind.SubscriptionFilter;
import org.opendaylight.restconf.server.api.ServerRequest;
import org.opendaylight.restconf.server.api.TransportSession;
import org.opendaylight.restconf.server.spi.RestconfStream.Sender;
import org.opendaylight.restconf.server.spi.RestconfStream.SubscriptionState;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscriptions.Subscription;
import org.opendaylight.yangtools.concepts.Registration;
import org.opendaylight.yangtools.databind.RequestException;
import org.opendaylight.yangtools.yang.common.Empty;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.common.Uint32;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A handle to a RFC8639 subscription to a {@link RestconfStream}.
 *
 * @param <T> Type of processed events
 */
public abstract sealed class Rfc8639Subscription<T> extends Subscriber<T>
        permits ConfiguredSubscription, DynamicSubscription {
    private static final Logger LOG = LoggerFactory.getLogger(Rfc8639Subscription.class);
    private static final VarHandle TERMINATED_VH;

    static {
        try {
            TERMINATED_VH = MethodHandles.lookup().findVarHandle(Rfc8639Subscription.class, "terminated", QName.class);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    // FIXME: hide this once the dust settles
    final @NonNull EventFilterFactory<T> filterFactory;
    private final @NonNull EventFormatter<T> eventFormatter;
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
    private Rfc8639Subscription(final RestconfStream<T> stream, final EventFormatterFactory<T> factory,
            final QName encoding, final Uint32 id, final String receiverName, final TransportSession session) {
        this.stream = requireNonNull(stream);
        filterFactory = requireNonNull(factory);
        this.encoding = requireNonNull(encoding);
        this.id = requireNonNull(id);
        this.receiverName = requireNonNull(receiverName);
        this.session = requireNonNull(session);
        eventFormatter = factory.getFormatter(TextParameters.EMPTY);
    }

    Rfc8639Subscription(final RestconfStream<T> stream, final QName encoding, final Uint32 id,
            final String receiverName, final TransportSession session) throws UnsupportedEncodingException {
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
        return stream.name();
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
    public abstract Subscription toOperational();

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
        } else if (state == SubscriptionState.ACTIVE) {
            // events dropped by filter() while we are not active have not been filtered and must not be accounted for
            excludeEvent();
        }
    }

    /**
     * An event has been excluded by {@link #eventFilter()} while subscription is {@link SubscriptionState#ACTIVE}.
     */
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
        final var st = stopTime;
        if (st != null) {
            helper.add("stopTime", st);
        }
        return helper.add("terminated", terminated);
    }
}
