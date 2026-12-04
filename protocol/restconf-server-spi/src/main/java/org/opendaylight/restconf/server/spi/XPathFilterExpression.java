/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static java.util.Objects.requireNonNull;

import com.google.common.base.MoreObjects;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.netconf.databind.SubscriptionFilter.XPathDefinition;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.yang.types.rev130715.Xpath10;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.databind.RequestException;

/**
 * A {@link FilterExpression} based on an XPath expression.
 *
 * @since 12.0.3
 */
// FIXME: hold an unbound YangXPathExpression.UnqualifiedBound instead of an Xpath10
@NonNullByDefault
public final class XPathFilterExpression implements FilterExpression {
    private static final XPathFactory XPF = XPathFactory.newInstance();

    private final DatabindContext databind;
    private final Xpath10 xpath;
    private final XPathExpression expression;

    private XPathFilterExpression(final DatabindContext databind, final Xpath10 xpath,
            final XPathExpression expression) {
        this.databind = requireNonNull(databind);
        this.xpath = requireNonNull(xpath);
        this.expression = requireNonNull(expression);
    }

    public static XPathFilterExpression ofDefinition(final DatabindContext databind, final XPathDefinition definition)
            throws RequestException {
        final XPath xpath;
        synchronized (XPF) {
            xpath = XPF.newXPath();
        }

        final var string = definition.xpath().getValue();
        final XPathExpression expression;
        try {
            // FIXME: NETCONF-369: we need to bind the namespace context here
            expression = xpath.compile(string);
        } catch (XPathExpressionException e) {
            throw new RequestException("Failed to bind " + string, e);
        }

        return new XPathFilterExpression(databind, definition.xpath(), expression);
    }

    @Override
    public DatabindContext databind() {
        return databind;
    }

    public Xpath10 xpath() {
        return xpath;
    }

    // implementation detail for XPathEventFilter
    XPathExpression expression() {
        return expression;
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this).add("databind", databind).add("xpath", xpath.getValue()).toString();
    }
}
