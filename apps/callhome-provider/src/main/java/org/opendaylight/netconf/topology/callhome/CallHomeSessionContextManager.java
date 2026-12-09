/*
 * Copyright (c) 2023 PANTHEON.tech s.r.o. and others. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.topology.callhome;

import io.netty.channel.Channel;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Manager service for active Call-Home connections. Serves session context per id mapping (registry).
 *
 * @param <T> class representing transport specific implementation of {@link CallHomeSessionContext}
 */
public interface CallHomeSessionContextManager<T extends CallHomeSessionContext> extends AutoCloseable {

    /**
     * Checks if contexts with same id already defined.
     *
     * @param id unique session context identifier
     * @return {@code true} if context with same id exists in registry, {@code false} otherwise
     */
    boolean exists(@NonNull String id);

    /**
     * Registers (maps) new context object.
     *
     * @param context context object associated with new incoming connection
     * @throws IllegalStateException if a context with the same id is already registered
     */
    void register(T context);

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
