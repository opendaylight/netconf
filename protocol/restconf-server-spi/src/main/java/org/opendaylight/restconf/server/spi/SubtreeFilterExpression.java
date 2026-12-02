/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.restconf.server.spi;

import static java.util.Objects.requireNonNull;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.opendaylight.netconf.databind.SubscriptionFilter.Definition;
import org.opendaylight.netconf.databind.SubscriptionFilter.SubtreeDefinition;
import org.opendaylight.netconf.databind.subtree.SubtreeFilter;
import org.opendaylight.odlparent.logging.markers.Markers;
import org.opendaylight.yangtools.databind.DatabindContext;
import org.opendaylight.yangtools.databind.RequestException;
import org.opendaylight.yangtools.util.xml.UntrustedXML;
import org.opendaylight.yangtools.yang.data.api.schema.AnydataNode;
import org.opendaylight.yangtools.yang.data.codec.xml.XMLStreamNormalizedNodeStreamWriter;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A {@link FilterExpression} based on a {@link SubtreeFilter}.
 *
 * @since 12.0.3
 */
@NonNullByDefault
public record SubtreeFilterExpression(SubtreeFilter filter) implements FilterExpression {
    private static final Logger LOG = LoggerFactory.getLogger(SubtreeFilterExpression.class);
    private static final XMLOutputFactory XOF;

    static {
        final var xof = XMLOutputFactory.newFactory();
        xof.setProperty(XMLOutputFactory.IS_REPAIRING_NAMESPACES, false);
        XOF = xof;
    }

    public SubtreeFilterExpression {
        requireNonNull(filter);
    }

    public static SubtreeFilterExpression ofDefinition(final DatabindContext databind,
            final SubtreeDefinition definition) throws RequestException {
        final SubtreeFilter filter;
        try {
            filter = SubtreeFilter.readFrom(databind, toXmlStream(databind.modelContext(), definition.document()));
        } catch (XMLStreamException e) {
            throw new RequestException("Failed to bind " + definition.document().prettyTree(), e);
        }
        return new SubtreeFilterExpression(filter);
    }

    private static XMLStreamReader toXmlStream(final EffectiveModelContext modelContext, final AnydataNode<?> document)
            throws RequestException {
        // FIXME: this creates a temporary String: can we should be able to perform the equivalent just by
        //        examining the document itself
        final var stringWriter = new StringWriter();
        try (var nnWriter = NormalizedNodeWriter.forStreamWriter(XMLStreamNormalizedNodeStreamWriter.create(
                XOF.createXMLStreamWriter(stringWriter), modelContext, Definition.STREAM_FILTER_PATH), null)) {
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

    @Override
    public DatabindContext databind() {
        return filter.databind();
    }
}
