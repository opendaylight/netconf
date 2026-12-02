/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.databind;

import static java.util.Objects.requireNonNull;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import javax.xml.stream.StreamFilter;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.netconf.databind.subtree.SubtreeFilter;
import org.opendaylight.odlparent.logging.markers.Markers;
import org.opendaylight.restconf.server.spi.FilterExpression;
import org.opendaylight.restconf.server.spi.XPathFilterExpression;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.Filters;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.stream.filter.elements.FilterSpec;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.stream.filter.elements.filter.spec.StreamSubtreeFilter;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.stream.filter.elements.filter.spec.StreamXpathFilter;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.yang.types.rev130715.Xpath10;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.databind.RequestException;
import org.opendaylight.yangtools.util.xml.UntrustedXML;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier.NodeIdentifier;
import org.opendaylight.yangtools.yang.data.api.schema.AnydataNode;
import org.opendaylight.yangtools.yang.data.api.schema.ChoiceNode;
import org.opendaylight.yangtools.yang.data.api.schema.LeafNode;
import org.opendaylight.yangtools.yang.data.api.schema.MapNode;
import org.opendaylight.yangtools.yang.data.api.schema.stream.NormalizedNodeWriter;
import org.opendaylight.yangtools.yang.data.codec.xml.XMLStreamNormalizedNodeStreamWriter;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A subscription filter. It can be either one of
 * <ul>
 *   <li>a {@code SubscriptionFilter.Reference}, which needs to be resolved, or<li>
 *   <li>a {@code SubscriptionFilter.SubtreeDefinition}, where we need to parse a document chunk, or</li>
 *   <li>a {@code SubscriptionFilter.XPathDefinition}, where we need to parse an XPath expression</li>
 * </ul>
 *
 * @since 13.0.0
 */
@NonNullByDefault
public sealed interface SubscriptionFilter {
    /**
     * A reference to an externally-defined filter.
     *
     * @param filterName filter name
     */
    record Reference(String filterName) implements SubscriptionFilter {
        public Reference {
            requireNonNull(filterName);
        }
    }

    /**
     * A self-contained definition of a {@link SubscriptionFilter}, equivalent of {@link FilterSpec}.
     *
     * @since 12.0.3
     */
    sealed interface Definition extends SubscriptionFilter {
        /**
         * {@link FilterSpec#QNAME} as a {@link NodeIdentifier}.
         */
        NodeIdentifier FILTER_SPEC = NodeIdentifier.create(FilterSpec.QNAME);
        /**
         * {@link Filters#QNAME} as a {@link NodeIdentifier}.
         */
        NodeIdentifier FILTERS = NodeIdentifier.create(Filters.QNAME);
        /**
         * {@link StreamFilter#QNAME} as a {@link NodeIdentifier}.
         */
        NodeIdentifier STREAM_FILTER = NodeIdentifier.create(StreamFilter.QNAME);
        /**
         * {@link YangInstanceIdentifier} pointing to the {@link MapNode} of all {@link StreamFilter}s.
         */
        YangInstanceIdentifier STREAM_FILTER_PATH = YangInstanceIdentifier.of(FILTERS, STREAM_FILTER);

        /**
         * {@return a {@link Definition} corresponding to a {@link FilterSpec}}
         *
         * @param filterSpec the {@link FilterSpec} as a {@link ChoiceNode}
         * @throws RequestException if {@code filterSpec} is not valid
         * @since 12.0.3
         */
        static Definition ofFilterSpec(final ChoiceNode filterSpec) throws RequestException {
            if (filterSpec.childByArg(SubtreeDefinition.STREAM_SUBTREE_FILTER) instanceof AnydataNode<?> subtree) {
                return new SubtreeDefinition(subtree);
            }
            if (filterSpec.childByArg(XPathDefinition.STREAM_XPATH_FILTER) instanceof LeafNode<?> xpath
                && xpath.body() instanceof String expression) {
                return new XPathDefinition(expression);
            }
            throw new RequestException("Invalid filter-spec " + filterSpec.prettyTree());
        }

        /**
         * Bind this definition to a {@link DatabindContext}.
         *
         * @param databind {@link DatabindContext} to use
         * @return a {@link FilterExpression}
         * @throws RequestException if this definition cannot be bound
         */
        FilterExpression bindTo(DatabindContext databind) throws RequestException;
    }

    /**
     * A subtree filter definition, provided as an {@link AnydataNode} document modeled by
     * {@link StreamSubtreeFilter#getStreamSubtreeFilter()}.
     *
     * @param document the subtree filter
     */
    record SubtreeDefinition(AnydataNode<?> document) implements Definition {
        /**
         * {@link StreamSubtreeFilter#QNAME} as a {@link NodeIdentifier}.
         */
        public static final NodeIdentifier STREAM_SUBTREE_FILTER = NodeIdentifier.create(StreamSubtreeFilter.QNAME);

        private static final Logger LOG = LoggerFactory.getLogger(SubtreeDefinition.class);
        private static final XMLOutputFactory XOF;

        static {
            final var xof = XMLOutputFactory.newFactory();
            xof.setProperty(XMLOutputFactory.IS_REPAIRING_NAMESPACES, false);
            XOF = xof;
        }

        public SubtreeDefinition {
            requireNonNull(document);
        }

        @Override
        public SubtreeFilterExpression bindTo(final DatabindContext databind) throws RequestException {
            final SubtreeFilter filter;
            try {
                filter = SubtreeFilter.readFrom(databind, toXmlStream(databind.modelContext()));
            } catch (XMLStreamException e) {
                throw new RequestException("Failed to bind " + document.prettyTree(), e);
            }
            return new SubtreeFilterExpression(filter);
        }

        private XMLStreamReader toXmlStream(final EffectiveModelContext modelContext) throws RequestException {
            // FIXME: this creates a temporary String: can we should be able to perform the equivalent just by
            //        examining the document itself
            final var stringWriter = new StringWriter();
            try (var nnWriter = NormalizedNodeWriter.forStreamWriter(XMLStreamNormalizedNodeStreamWriter.create(
                    XOF.createXMLStreamWriter(stringWriter), modelContext, STREAM_FILTER_PATH), null)) {
                nnWriter.write(document);
            } catch (IOException | XMLStreamException e) {
                LOG.debug(Markers.confidential(), "Failed to write subtree filter {}", document.prettyTree(), e);
                throw new RequestException("Failed to write filter", e);
            }

            try {
                return UntrustedXML.createXMLStreamReader(new StringReader(stringWriter.toString()));
            } catch (XMLStreamException e) {
                LOG.debug(Markers.confidential(), "Failed to stream subtree filter {}", document.prettyTree(), e);
                throw new RequestException("Failed to stream filter", e);
            }
        }
    }

    /**
     * A XPath filter definition, provided as a string containing the filter expression as modeled by
     * {@link StreamXpathFilter#getStreamXpathFilter()}.
     *
     * @param xpath the XPath filter expression
     */
    // FIXME: 13.0.0: Xpath10 instead of String
    // FIXME: hold an unbound YangXPathExpression
    record XPathDefinition(String xpath) implements Definition {
        /**
         * {@link StreamXpathFilter#QNAME} as a {@link NodeIdentifier}.
         */
        public static final NodeIdentifier STREAM_XPATH_FILTER = NodeIdentifier.create(StreamXpathFilter.QNAME);

        public XPathDefinition {
            requireNonNull(xpath);
        }

        @Override
        public XPathFilterExpression bindTo(final DatabindContext databind) throws RequestException {
            return new XPathFilterExpression(databind, new Xpath10(xpath));
        }
    }
}