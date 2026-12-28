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

package org.jetbrains.plugins.spotbugs.actions;

import com.intellij.openapi.compiler.CompileScope;
import com.intellij.openapi.compiler.CompilerManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.ExpectedHighlightingData;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase;
import com.intellij.util.Consumer;
import edu.umd.cs.findbugs.ProjectStats;
import edu.umd.cs.findbugs.SortedBugCollection;
import edu.umd.cs.findbugs.xml.XMLAttributeList;
import edu.umd.cs.findbugs.xml.XMLOutput;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.spotbugs.core.*;
import org.jetbrains.plugins.spotbugs.gui.toolwindow.view.ToolWindowPanel;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.Element;

import javax.tools.*;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerException;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.mockito.Mockito.*;

public class BugCollectionExporterTest extends JavaCodeInsightFixtureTestCase {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();
    private File out;
    private ToolWindowPanel toolWindowPanel;

    @Override
    protected String getTestDataPath() {
        return "src/test/testData/";
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();

        final WorkspaceSettings workspaceSettings = WorkspaceSettings.getInstance(getProject());
        workspaceSettings.compileBeforeAnalyze = false;

        folder.create();
        out = folder.newFolder("out");

        PsiTestUtil.setCompilerOutputPath(getModule(), VfsUtilCore.pathToUrl(out.getPath()), false);

        myFixture.configureByFile("NPETestData.java");

        compile();

        toolWindowPanel = new ToolWindowPanel(getProject());

        final VirtualFile[] selectedFiles = new VirtualFile[]{myFixture.getFile().getVirtualFile()};

        new FindBugsStarter(getProject(), getName()) {
            @Override
            protected void createCompileScope(@NotNull final CompilerManager compilerManager, @NotNull final Consumer<CompileScope> consumer) {
                // already compiled
            }

            @Override
            protected boolean configure(@NotNull final ProgressIndicator indicator, @NotNull final FindBugsProjects projects, final boolean justCompiled) {
                return projects.addFiles(selectedFiles, !justCompiled, hasTests(selectedFiles));
            }
        }.start();

        myFixture.checkHighlighting(true, true, true);
    }

    public void writeTestDataWithoutHighlights() throws IOException {
        final File file = folder.newFile(myFixture.getFile().getName());

        Document document = new DocumentImpl(myFixture.getDocument(myFixture.getFile()).getText());
        // Removes highlights (bounded with <marker>...</marker>) from test case file.
        new ExpectedHighlightingData(document, false, false, false).init();

        FileUtil.writeToFile(file, document.getText());
    }

    private void compile() throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        StandardJavaFileManager manager = compiler.getStandardFileManager(diagnostics, null, null);
        writeTestDataWithoutHighlights();
        List<File> files = Arrays.stream(folder.getRoot().listFiles()).filter(file -> !file.isDirectory()).collect(Collectors.toList());

        Iterable<? extends JavaFileObject> sources = manager.getJavaFileObjectsFromFiles(files);

        manager.setLocation(StandardLocation.CLASS_OUTPUT, Collections.singleton(out));
        JavaCompiler.CompilationTask task = compiler.getTask(null, manager, diagnostics, null, null, sources);

        if (!task.call()) {
            fail(diagnostics.getDiagnostics().toString());
        }
    }

    public void testHtmlBugCollectionExporter() throws IOException, TransformerException {
        HtmlBugCollectionExporter htmlExporter = new HtmlBugCollectionExporter();
        final File html =  folder.newFile("report.html");

        final FindBugsResult result = toolWindowPanel.getResult();

        for (final Map.Entry<edu.umd.cs.findbugs.Project, SortedBugCollection> entry : result.getResults().entrySet()) {
            htmlExporter.export(entry.getValue(), html);
        }
    }

    private static final List<String> METRICS = List.of(
            "cpu_seconds", "clock_seconds", "peak_mbytes", "alloc_mbytes", "gc_seconds");

    public void testXmlBugCollectionExporter() throws Exception {
        final XmlBugCollectionExporter exporter = new XmlBugCollectionExporter();
        final File first = folder.newFile("first.xml");
        final File second = folder.newFile("second.xml");
        final FindBugsResult result = toolWindowPanel.getResult();
        assertFalse(result.getResults().isEmpty());

        for (final SortedBugCollection collection : result.getResults().values()) {
            collection.setWithMessages(true);
            // Direct SpotBugs output gives the JVM-supported counters and an upper bound at completion.
            final Element live = readLiveSummary(collection);
            exporter.export(collection, first);
            exporter.export(collection, second);

            final Element before = readSummary(first);
            final Element after = readSummary(second);
            assertTrue(before.hasAttribute("clock_seconds"));
            for (String name : METRICS) {
                assertEquals(name, live.hasAttribute(name), before.hasAttribute(name));
                assertEquals(name, before.getAttribute(name), after.getAttribute(name));
                if (live.hasAttribute(name)) {
                    final double value = Double.parseDouble(before.getAttribute(name));
                    assertTrue(name, value >= 0);
                    // The JVM can release committed memory between samples.
                    if (!name.equals("alloc_mbytes")) {
                        assertTrue(name, value <= Double.parseDouble(live.getAttribute(name)));
                    }
                }
            }
        }
    }

    public void testRepeatedExportsUseCapturedMetrics() throws Exception {
        final AnalysisBugCollection collection = spy(new AnalysisBugCollection(new edu.umd.cs.findbugs.Project()));
        collection.setWithMessages(true);
        final Map<String, String> expected = Map.of(
                "cpu_seconds", "105.67", "clock_seconds", "54.55", "peak_mbytes", "1286.93",
                "alloc_mbytes", "1018.00", "gc_seconds", "1.17");
        final ProjectStats completed = mock(ProjectStats.class);
        doAnswer(invocation -> {
            final XMLOutput output = invocation.getArgument(0);
            final XMLAttributeList attributes = new XMLAttributeList();
            expected.forEach(attributes::addAttribute);
            output.openTag("FindBugsSummary", attributes);
            return null;
        }).when(completed).writeXML(any(XMLOutput.class), eq(true));

        // Only capture sees these values. Both exports use the collection's real stats.
        doReturn(completed).doCallRealMethod().when(collection).getProjectStats();
        collection.captureAnalysisMetrics();

        final XmlBugCollectionExporter exporter = new XmlBugCollectionExporter();
        for (String filename : List.of("first.xml", "second.xml")) {
            final File report = folder.newFile(filename);
            exporter.export(collection, report);
            final Element summary = readSummary(report);
            expected.forEach((name, value) -> assertEquals(name, value, summary.getAttribute(name)));
        }
    }

    public void testCaptureFailurePreservesSpotBugsMetrics() throws Exception {
        final AnalysisBugCollection collection = spy(new AnalysisBugCollection(new edu.umd.cs.findbugs.Project()));
        collection.setWithMessages(true);
        final Element live = readLiveSummary(collection);
        final ProjectStats failed = mock(ProjectStats.class);
        final IOException failure = new IOException("Cannot write summary");
        doThrow(failure).when(failed).writeXML(any(XMLOutput.class), eq(true));
        doReturn(failed).doCallRealMethod().when(collection).getProjectStats();
        try {
            collection.captureAnalysisMetrics();
            fail("Expected capture to fail");
        } catch (IOException expected) {
            assertSame(failure, expected);
        }

        final File report = folder.newFile("fallback.xml");
        new XmlBugCollectionExporter().export(collection, report);
        final Element summary = readSummary(report);
        assertTrue(summary.hasAttribute("clock_seconds"));
        for (String name : METRICS) {
            assertEquals(name, live.hasAttribute(name), summary.hasAttribute(name));
            if (live.hasAttribute(name)) {
                assertTrue(name, Double.parseDouble(summary.getAttribute(name)) >= 0);
            }
        }
    }

    private Element readLiveSummary(SortedBugCollection collection) throws Exception {
        final File report = folder.newFile();
        collection.writeXML(report.getPath());
        return readSummary(report);
    }

    public void testUnavailableSummaryDoesNotFailSuccessfulImport() throws Exception {
        final AnalysisBugCollection imported = spy(new AnalysisBugCollection(new edu.umd.cs.findbugs.Project()));
        final File source = folder.newFile("removed.xml");
        FileUtil.writeToFile(source, """
                <BugCollection version="4.9.0" sequence="0" timestamp="1" analysisTimestamp="1">
                  <Project/>
                </BugCollection>
                """);
        doAnswer(invocation -> {
            final Object result = invocation.callRealMethod();
            Files.delete(source.toPath());
            return result;
        }).when(imported).readXML(source.getPath());
        imported.importReport(source.getPath());

        imported.setWithMessages(true);
        final File report = folder.newFile("export.xml");
        new XmlBugCollectionExporter().export(imported, report);
        final Element summary = readSummary(report);
        for (String name : METRICS) {
            assertFalse(name, summary.hasAttribute(name));
        }
    }

    public void testImportedXmlRetainsOriginalMetrics() throws Exception {
        final Element summary = roundTripSummary(
                "cpu_seconds=\"105.67\" clock_seconds=\"54.55\" peak_mbytes=\"1286.93\" gc_seconds=\"1.17\"");
        assertEquals("105.67", summary.getAttribute("cpu_seconds"));
        assertEquals("54.55", summary.getAttribute("clock_seconds"));
        assertEquals("1286.93", summary.getAttribute("peak_mbytes"));
        assertEquals("1.17", summary.getAttribute("gc_seconds"));
        assertFalse(summary.hasAttribute("alloc_mbytes"));
    }

    public void testImportedXmlWithoutMetricsStaysWithoutMetrics() throws Exception {
        final Element summary = roundTripSummary("");
        for (String name : METRICS) {
            assertFalse(name, summary.hasAttribute(name));
        }
    }

    private Element roundTripSummary(String attributes) throws Exception {
        final File source = folder.newFile("import.xml");
        FileUtil.writeToFile(source, """
                <BugCollection version="4.9.0" sequence="0" timestamp="1" analysisTimestamp="1">
                  <Project/>
                  <FindBugsSummary total_classes="0" total_bugs="0" total_size="0" num_packages="0"
                    %s/>
                </BugCollection>
                """.formatted(attributes));
        final AnalysisBugCollection imported = new AnalysisBugCollection(new edu.umd.cs.findbugs.Project());
        imported.importReport(source.getPath());
        imported.setWithMessages(true);
        final File report = folder.newFile("export.xml");
        new XmlBugCollectionExporter().export(imported, report);

        return readSummary(report);
    }

    private static Element readSummary(File report) throws Exception {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        final Element summary = (Element) factory.newDocumentBuilder()
                .parse(report).getElementsByTagName("FindBugsSummary").item(0);
        assertNotNull(summary);
        return summary;
    }
}
