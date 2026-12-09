/*
 * Copyright (c) 2023 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import org.eclipse.jdt.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Base {@link CallHomeSessionContextManager}.
 *
 * <p>Lookups are lock-free. Registration of a new context is serialized with {@link #registerNew(String, Supplier)},
 * so that checking for an existing context, creating the new one and registering it is atomic. Removal is identity
 * based, see {@link #remove(CallHomeSessionContext)}.
 */
public abstract class AbstractCallHomeSessionContextManager<T extends CallHomeSessionContext>
        implements CallHomeSessionContextManager<T> {
    private static final Logger LOG = LoggerFactory.getLogger(AbstractCallHomeSessionContextManager.class);

    protected final ConcurrentMap<String, T> contexts = new ConcurrentHashMap<>();

    // guarded by this
    private boolean closed;

    @Override
    public synchronized void register(final T context) {
        final var id = context.id();
        if (contexts.putIfAbsent(id, context) != null) {
            throw new IllegalStateException("Session context with id " + id + " is already registered");
        }
    }

    /**
     * Atomically create and register a new context, unless a context with the same id is already registered.
     *
     * <p>The {@code factory} is invoked while this manager's lock is held, hence a concurrent connection with the same
     * id cannot pass the check before this one is registered.
     *
     * @param id unique session context identifier
     * @param factory factory of the context, may return {@code null} if the context cannot be created
     * @return registered context, or {@code null} if a context with the same id is already registered, the factory
     *         did not create a context, or this manager has been closed
     */
    protected final synchronized @Nullable T registerNew(final String id, final Supplier<@Nullable T> factory) {
        if (closed) {
            LOG.debug("Session context manager is closed, not creating context {}", id);
            return null;
        }
        if (contexts.containsKey(id)) {
            LOG.info("Session context with same id {} already exists", id);
            return null;
        }
        final var context = factory.get();
        if (context != null) {
            contexts.put(id, context);
        }
        return context;
    }

    @Override
    public boolean exists(final String id) {
        return contexts.containsKey(id);
    }

    @Override
    public void remove(final String id) {
        final var context = contexts.get(id);
        if (context != null) {
            remove(context);
        }
    }

    @Override
    public void remove(final CallHomeSessionContext context) {
        // identity-based: a stale context must not remove the one which now holds the id
        if (contexts.remove(context.id(), context)) {
            context.close();
            cancelSession(context);
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
        }
        // No new contexts can be registered now, close the existing ones. Contexts are closed before they are
        // unregistered, so that transport listeners reacting to the closure can still find them, e.g. to report the
        // disconnection. Such a listener may remove the context concurrently, closing it again, which is harmless.
        for (var context : List.copyOf(contexts.values())) {
            context.close();
            if (contexts.remove(context.id(), context)) {
                cancelSession(context);
            }
        }
    }

    private static void cancelSession(final CallHomeSessionContext context) {
        final var future = context.settableFuture();
        if (!future.isDone()) {
            future.cancel(true);
        }
    }
}
