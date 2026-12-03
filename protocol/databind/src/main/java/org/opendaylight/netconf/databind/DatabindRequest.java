/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.databind;

import static java.util.Objects.requireNonNull;

import com.google.common.base.MoreObjects;
import java.security.Principal;
import java.util.UUID;
import java.util.function.Function;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.databind.DatabindProvider;
import org.opendaylight.yangtools.databind.Request;
import org.opendaylight.yangtools.databind.RequestException;

/**
 * A {@link Request} that is bound to a {@link DatabindContext}.
 *
 * @param <R> type of reported result
 * @since 13.0.0
 */
@NonNullByDefault
public final class DatabindRequest<R> implements DatabindProvider, Request<R> {
    private final DatabindContext databind;
    private final Request<R> delegate;

    private DatabindRequest(final DatabindContext databind, final Request<R> delegate) {
        this.databind = requireNonNull(databind);
        this.delegate = requireNonNull(delegate);
    }

    @Override
    public DatabindContext currentDatabind() {
        return databind;
    }

    @Override
    public UUID uuid() {
        return delegate.uuid();
    }

    @Override
    public @Nullable Principal principal() {
        return delegate.principal();
    }

    @Override
    public void completeWith(final R result) {
        delegate.completeWith(result);
    }

    @Override
    public void failWith(final RequestException failure) {
        delegate.failWith(failure);
    }

    @Override
    public <I> DatabindRequest<I> transform(final Function<I, R> function) {
        return new DatabindRequest<>(databind, delegate.transform(function));
    }

    @Override
    public int hashCode() {
        return super.hashCode();
    }

    @Override
    public boolean equals(final @Nullable Object obj) {
        return super.equals(this);
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(DatabindRequest.class)
            .add("delegate", delegate)
            .add("databind", databind)
            .toString();
    }
}
