/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.netconf.databind;

import static java.util.Objects.requireNonNull;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.Filters;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.filters.StreamFilter;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.stream.filter.elements.FilterSpec;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.stream.filter.elements.filter.spec.StreamSubtreeFilter;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.stream.filter.elements.filter.spec.StreamXpathFilter;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.subscribed.notifications.rev190909.subscription.policy.modifiable.target.stream.stream.filter.ByReference;
import org.opendaylight.yang.gen.v1.urn.ietf.params.xml.ns.yang.ietf.yang.types.rev130715.Xpath10;
import org.opendaylight.yangtools.databind.RequestException;
import org.opendaylight.yangtools.yang.common.QName;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier;
import org.opendaylight.yangtools.yang.data.api.YangInstanceIdentifier.NodeIdentifier;
import org.opendaylight.yangtools.yang.data.api.schema.AnydataNode;
import org.opendaylight.yangtools.yang.data.api.schema.ChoiceNode;
import org.opendaylight.yangtools.yang.data.api.schema.DataContainerChild;
import org.opendaylight.yangtools.yang.data.api.schema.LeafNode;
import org.opendaylight.yangtools.yang.data.api.schema.MapNode;
import org.opendaylight.yangtools.yang.data.spi.node.ImmutableNodes;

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
        /**
         * The {@link NodeIdentifier} addressing {@link ByReference#getStreamFilterName()}.
         */
        public static final NodeIdentifier STREAM_FILTER_NAME =
            NodeIdentifier.create(QName.create(ByReference.QNAME, "stream-filter-name").intern());

        /**
         * Default constructor.
         *
         * @param filterName filter name
         */
        public Reference {
            requireNonNull(filterName);
        }

        @Override
        public ChoiceNode toStreamFilter() {
            return streamFilterWith(ImmutableNodes.leafNode(STREAM_FILTER_NAME, filterName));
        }

        static ChoiceNode streamFilterWith(final DataContainerChild child) {
            return ImmutableNodes.newChoiceBuilder()
                .withNodeIdentifier(Definition.STREAM_FILTER)
                .withChild(child)
                .build();
        }
    }

    /**
     * A self-contained definition of a {@link SubscriptionFilter}, equivalent of {@link FilterSpec}.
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

        @Override
        default ChoiceNode toStreamFilter() {
            return Reference.streamFilterWith(toFilterSpec());
        }

        /**
         * {@return a {@link ChoiceNode} representation of {@link FilterSpec} represented by this definition}
         *
         * @see #ofFilterSpec(ChoiceNode)
         * @see SubscriptionFilter#toStreamFilter()
         */
        ChoiceNode toFilterSpec();

        /**
         * {@return a {@link Definition} corresponding to a {@link FilterSpec}}
         *
         * @param filterSpec the {@link FilterSpec} as a {@link ChoiceNode}
         * @throws RequestException if {@code filterSpec} is not valid
         * @see #toFilterSpec()
         */
        static Definition ofFilterSpec(final ChoiceNode filterSpec) throws RequestException {
            if (filterSpec.childByArg(SubtreeDefinition.STREAM_SUBTREE_FILTER) instanceof AnydataNode<?> subtree) {
                return new SubtreeDefinition(subtree);
            }
            if (filterSpec.childByArg(XPathDefinition.STREAM_XPATH_FILTER) instanceof LeafNode<?> xpath
                && xpath.body() instanceof String expression) {
                return new XPathDefinition(new Xpath10(expression));
            }
            throw new RequestException("Invalid filter-spec " + filterSpec.prettyTree());
        }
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

        /**
         * Default constructor.
         *
         * @param document the subtree filter
         */
        public SubtreeDefinition {
            requireNonNull(document);
        }

        @Override
        public ChoiceNode toFilterSpec() {
            return ImmutableNodes.newChoiceBuilder()
                .withNodeIdentifier(FILTER_SPEC)
                .withChild(ImmutableNodes.newAnydataBuilder(AnydataNode.class)
                    .withNodeIdentifier(STREAM_SUBTREE_FILTER)
                    .withValue(document)
                    .build())
                .build();
        }
    }

    /**
     * A XPath filter definition, provided as a string containing the filter expression as modeled by
     * {@link StreamXpathFilter#getStreamXpathFilter()}.
     *
     * @param xpath the XPath filter expression
     */
    // FIXME: hold an unbound YangXPathExpression
    record XPathDefinition(Xpath10 xpath) implements Definition {
        /**
         * {@link StreamXpathFilter#QNAME} as a {@link NodeIdentifier}.
         */
        public static final NodeIdentifier STREAM_XPATH_FILTER = NodeIdentifier.create(StreamXpathFilter.QNAME);

        /**
         * Default constructor.
         *
         * @param xpath the XPath filter expression
         */
        public XPathDefinition {
            requireNonNull(xpath);
        }

        @Override
        public ChoiceNode toFilterSpec() {
            return ImmutableNodes.newChoiceBuilder()
                .withNodeIdentifier(FILTER_SPEC)
                .withChild(ImmutableNodes.leafNode(STREAM_XPATH_FILTER, xpath))
                .build();
        }
    }

    /**
     * {@return this filter as a {@link StreamFilter} in {@link ChoiceNode} representation}
     *
     * @see Definition#toFilterSpec()
     */
    ChoiceNode toStreamFilter();
}
