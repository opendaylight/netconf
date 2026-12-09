/*
 * Copyright (c) 2023 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import io.netty.channel.Channel;
import java.util.function.Supplier;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Manager service for active Call-Home connections. Serves session context per id mapping (registry).
 *
 * @param <T> class representing transport specific implementation of {@link CallHomeSessionContext}
 */
public interface CallHomeSessionContextManager<T extends CallHomeSessionContext> extends AutoCloseable {

    /**
     * Atomically creates and registers a new session context, unless a context with the same id is already
     * registered.
     *
     * <p>The context is not passed in, but created by {@code factory} only after the check has passed and while this
     * manager's lock is held. Creating a context has side effects: it typically enables the device's node in the
     * NETCONF topology, which replaces any node with the same id. If the context was created before the check, a
     * rejected duplicate connection would already have replaced the node of the registered connection, leaving that
     * connection without a node. Running the check, the creation and the registration under one lock also prevents
     * two concurrent connections with the same id from both passing the check.
     *
     * <p>As {@code factory} is invoked while the lock is held, it must not block and must not call back into this
     * manager from another thread.
     *
     * @param id unique session context identifier
     * @param factory factory of the context, may return {@code null} if the context cannot be created, in which case
     *                the cause is expected to be logged by the factory
     * @return registered context, or {@code null} if a context with the same id is already registered, the factory
     *         did not create a context, or this manager has been closed
     */
    @Nullable T registerNew(@NonNull String id, @NonNull Supplier<@Nullable T> factory);

    /**
     * Searches for session context associated with requested {@link Channel}.
     *
     * @param channel {@link Channel} instance
     * @return session context instance if found, {@code null} otherwise
     */
    @Nullable T findByChannel(@NonNull Channel channel);

    /**
     * Removes session context by id from registry, whichever context currently holds the id. Connection associated
     * with removed context will be closed if open.
     *
     * <p>This method is meant for administrative removal, e.g. when the device is no longer allowed. Removal driven by
     * a connection going away should use {@link #remove(CallHomeSessionContext)}, so that a late event of a stale
     * connection does not remove the context of a connection which has replaced it.
     *
     * @param id unique session context identifier
     */
    void remove(@NonNull String id);

    /**
     * Removes this particular session context from registry. Does nothing if the context is no longer registered, for
     * example because it has already been removed. Connection associated with removed context will be closed if open.
     *
     * @param context session context to remove
     */
    void remove(@NonNull CallHomeSessionContext context);
}
