/*
 * Copyright 2020 SpotBugs plugin contributors
 *
 * This file is part of IntelliJ SpotBugs plugin.
 *
 * IntelliJ SpotBugs plugin is free software: you can redistribute it
 * and/or modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation, either version 3 of
 * the License, or (at your option) any later version.
 *
 * IntelliJ SpotBugs plugin is distributed in the hope that it will
 * be useful, but WITHOUT ANY WARRANTY; without even the implied
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IntelliJ SpotBugs plugin.
 * If not, see <http://www.gnu.org/licenses/>.
 */
package org.jetbrains.plugins.spotbugs.core;

import com.intellij.openapi.diagnostic.Logger;
import edu.umd.cs.findbugs.Project;
import edu.umd.cs.findbugs.SortedBugCollection;
import edu.umd.cs.findbugs.xml.OutputStreamXMLOutput;
import edu.umd.cs.findbugs.xml.XMLAttributeList;
import org.dom4j.DocumentException;
import org.jetbrains.annotations.Nullable;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public final class AnalysisBugCollection extends SortedBugCollection {
    private static final Logger LOGGER = Logger.getInstance(AnalysisBugCollection.class);
    private static final String SUMMARY = "FindBugsSummary";
    private static final Set<String> METRICS = Set.of(
            "cpu_seconds", "clock_seconds", "peak_mbytes", "alloc_mbytes", "gc_seconds");

    // null delegates to SpotBugs. An empty snapshot deliberately omits all resource attributes.
    private @Nullable Map<String, String> metrics;

    public AnalysisBugCollection(Project project) {
        super(project);
    }

    public void captureAnalysisMetrics() throws IOException {
        metrics = null;
        // Let SpotBugs compute and format its own footprint. Stop before package and class details.
        class SummaryCaptured extends IOException {}
        final Map<String, String> values = new HashMap<>();
        try {
            getProjectStats().writeXML(new OutputStreamXMLOutput(OutputStream.nullOutputStream()) {
                @Override
                public void openTag(String name, XMLAttributeList attributes) throws IOException {
                    if (SUMMARY.equals(name)) {
                        for (var iterator = attributes.iterator(); iterator.hasNext();) {
                            var attribute = iterator.next();
                            if (METRICS.contains(attribute.getName())) {
                                values.put(attribute.getName(), attribute.getValue());
                            }
                        }
                        throw new SummaryCaptured();
                    }
                }
            }, true);
            throw new IOException("SpotBugs did not emit a FindBugsSummary");
        } catch (SummaryCaptured done) {
            metrics = Map.copyOf(values);
        }
    }

    public void importReport(String file) throws IOException, DocumentException {
        readXML(file);
        metrics = Map.of();
        // SpotBugs does not retain the original footprint when reading a report.
        // Keep a successful import usable even if the optional summary is unreadable.
        try {
            metrics = readImportedMetrics(Path.of(file));
        } catch (IOException | XMLStreamException | IllegalArgumentException e) {
            LOGGER.debug("Could not read the imported SpotBugs resource metrics", e);
        }
    }

    private static Map<String, String> readImportedMetrics(Path file) throws IOException, XMLStreamException {
        final XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (InputStream stream = Files.newInputStream(file)) {
            final XMLStreamReader reader = factory.createXMLStreamReader(stream);
            try {
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT && SUMMARY.equals(reader.getLocalName())) {
                        final Map<String, String> values = new HashMap<>();
                        for (String name : METRICS) {
                            final String value = reader.getAttributeValue(null, name);
                            if (value != null) {
                                values.put(name, value);
                            }
                        }
                        return Map.copyOf(values);
                    }
                }
            } finally {
                reader.close();
            }
        }
        return Map.of();
    }

    public void writeReport(OutputStream stream) throws IOException {
        final Map<String, String> snapshot = metrics;
        writeXML(new OutputStreamXMLOutput(stream) {
            @Override
            public void openTag(String name, XMLAttributeList attributes) throws IOException {
                if (snapshot == null || !SUMMARY.equals(name)) {
                    super.openTag(name, attributes);
                    return;
                }
                final XMLAttributeList summary = new XMLAttributeList();
                for (var iterator = attributes.iterator(); iterator.hasNext();) {
                    var attribute = iterator.next();
                    if (!METRICS.contains(attribute.getName())) {
                        summary.addAttribute(attribute.getName(), attribute.getValue());
                    }
                }
                snapshot.forEach(summary::addAttribute);
                super.openTag(name, summary);
            }
        });
    }
}
