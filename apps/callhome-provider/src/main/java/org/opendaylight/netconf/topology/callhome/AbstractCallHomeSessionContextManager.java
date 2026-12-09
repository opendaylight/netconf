/*
 * Copyright (c) 2023 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import static java.util.Objects.requireNonNull;

import com.google.errorprone.annotations.concurrent.GuardedBy;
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

    @GuardedBy("this")
    private boolean closed;

    @Override
    public final synchronized @Nullable T registerNew(final String id, final Supplier<@Nullable T> factory) {
        requireNonNull(id);
        requireNonNull(factory);
        if (closed) {
            LOG.debug("Session context manager is closed, not creating context {}", id);
            return null;
        }
        if (contexts.containsKey(id)) {
            // the caller is expected to log the rejected connection
            LOG.debug("Session context with same id {} already exists", id);
            return null;
        }
        final var context = factory.get();
        if (context != null) {
            contexts.put(id, context);
        }
        return context;
    }

    @Override
    public void remove(final String id) {
        final var context = contexts.remove(id);
        if (context != null) {
            context.close();
            cancelSession(context);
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
