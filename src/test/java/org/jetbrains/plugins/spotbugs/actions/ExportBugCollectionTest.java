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

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentManager;
import edu.umd.cs.findbugs.BugInstance;
import edu.umd.cs.findbugs.SortedBugCollection;
import org.jetbrains.plugins.spotbugs.core.FindBugsResult;
import org.jetbrains.plugins.spotbugs.core.FindBugsState;
import org.jetbrains.plugins.spotbugs.core.WorkspaceSettings;
import org.jetbrains.plugins.spotbugs.gui.export.ExportBugCollectionDialog;
import org.jetbrains.plugins.spotbugs.gui.toolwindow.view.ToolWindowPanel;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.nio.file.Files;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ExportBugCollectionTest extends JavaCodeInsightFixtureTestCase {
    public void testReportAvailability() {
        final ToolWindow window = mock(ToolWindow.class);
        final ContentManager manager = mock(ContentManager.class);
        final Content content = mock(Content.class);
        final ToolWindowPanel panel = mock(ToolWindowPanel.class);
        when(window.getContentManager()).thenReturn(manager);
        when(manager.getContents()).thenReturn(new Content[]{content});
        when(content.getComponent()).thenReturn(panel);

        final ExportBugCollection action = new ExportBugCollection();
        final AnActionEvent event = mock(AnActionEvent.class);
        final Presentation presentation = new Presentation();
        when(event.getPresentation()).thenReturn(presentation);

        action.updateImpl(event, getProject(), window, FindBugsState.Finished);
        assertFalse(presentation.isEnabled());

        final FindBugsResult result = new FindBugsResult();
        when(panel.getResult()).thenReturn(result);
        action.updateImpl(event, getProject(), window, FindBugsState.Finished);
        assertFalse(presentation.isEnabled());

        final SortedBugCollection collection = new SortedBugCollection();
        result.put(collection.getProject(), null);
        action.updateImpl(event, getProject(), window, FindBugsState.Finished);
        assertFalse(presentation.isEnabled());

        result.put(collection.getProject(), collection);
        for (FindBugsState state : FindBugsState.values()) {
            action.updateImpl(event, getProject(), window, state);
            assertEquals(state.name(), state == FindBugsState.Finished, presentation.isEnabled());
        }

        when(panel.hasAnalysisFailed()).thenReturn(true);
        action.updateImpl(event, getProject(), window, FindBugsState.Finished);
        assertFalse(presentation.isEnabled());

        when(panel.hasAnalysisFailed()).thenReturn(false);
        addBug(collection);
        action.updateImpl(event, getProject(), window, FindBugsState.Finished);
        assertTrue(presentation.isEnabled());
    }

    private static void addBug(SortedBugCollection collection) {
        collection.add(new BugInstance("NM_CLASS_NAMING_CONVENTION", 2).addClass("example.sample"));
        assertEquals(1, collection.getCollection().size());
    }

    public void testNonEmptyReportExportsBug() throws Exception {
        final SortedBugCollection collection = new SortedBugCollection();
        addBug(collection);
        assertReport(collection, true, false);
    }

    public void testEmptyReportUsesSelectedFormats() throws Exception {
        assertReport(new SortedBugCollection(), true, false);
        assertReport(new SortedBugCollection(), false, true);
        assertReport(new SortedBugCollection(), true, true);
    }

    private void assertReport(SortedBugCollection collection, boolean xmlSelected, boolean htmlSelected) throws Exception {
        final FindBugsResult result = new FindBugsResult();
        result.put(collection.getProject(), collection);
        final WorkspaceSettings settings = WorkspaceSettings.getInstance(getProject());
        final WorkspaceSettings previous = new WorkspaceSettings();
        previous.loadState(settings);
        final File directory = Files.createTempDirectory("spotbugs-export").toFile();
        try {
            settings.exportBugCollectionDirectory = directory.getAbsolutePath();
            settings.exportBugCollectionAsXml = xmlSelected;
            settings.exportBugCollectionAsHtml = htmlSelected;
            settings.exportBugCollectionCreateSubDirectory = false;
            settings.openExportedHtmlBugCollectionInBrowser = false;
            final ExportBugCollectionDialog dialog = new ExportBugCollectionDialog(getProject());
            try {
                dialog.reset();
                dialog.apply();
            } finally {
                dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
            }

            new ExportBugCollection().createExportTask(getProject(), result, directory, settings)
                    .run(new EmptyProgressIndicator());

            final File[] files = directory.listFiles();
            assertNotNull(files);
            assertEquals(xmlSelected && htmlSelected ? 2 : 1, files.length);
            for (File file : files) {
                if (file.getName().endsWith(".xml")) {
                    assertTrue(xmlSelected);
                    final var report = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
                    assertEquals("BugCollection", report.getDocumentElement().getTagName());
                    assertEquals(collection.getCollection().size(), report.getElementsByTagName("BugInstance").getLength());
                } else {
                    assertTrue(htmlSelected);
                    assertTrue(file.getName().endsWith(".html"));
                    assertTrue(Files.readString(file.toPath()).contains("<html"));
                }
            }
        } finally {
            settings.loadState(previous);
            FileUtil.delete(directory);
        }
    }
}
