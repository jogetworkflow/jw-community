package org.joget.apps.app.model;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class AppBuilderOverviewJsTest {

    @Test
    public void testMoreDetailsInitializesEditorAndRendersContent() throws Exception {
        String source = readAppBuilderJs();

        Assertions.assertTrue(source.contains("codeEditorField = frameWindow.initCM6Editor($codeDetail[0], content, \"html\", isDark);"), "More Details should initialize CodeMirror 6 from the popup iframe instance.");
        Assertions.assertFalse(source.contains("contentWindow.CodeMirror"), "More Details should not depend on the legacy CodeMirror global.");
        Assertions.assertTrue(source.contains("initCM6Editor($codeDetail[0], content"), "More Details should render the selected overview content.");
        Assertions.assertTrue(source.contains("frameWindow.cm.EditorState.readOnly.of(true)"), "More Details should remain read-only.");
        Assertions.assertFalse(source.contains("frameWindow.cm.EditorView.editable.of(false)"), "More Details should remain focusable so CodeMirror search works.");
    }

    @Test
    public void testMoreDetailsRefreshesEditorAfterPopupIsVisibleAndSized() throws Exception {
        String source = readAppBuilderJs();
        int showPopupIndex = source.indexOf("JPopup.dialogboxes[\"overview_data_more_detail\"].show();");
        int adjustPopupIndex = source.indexOf("UI.adjustPopUpDialog(JPopup.dialogboxes[\"overview_data_more_detail\"]);", showPopupIndex);
        int refreshEditorIndex = source.indexOf("codeEditorField.refresh();", adjustPopupIndex);

        Assertions.assertTrue(showPopupIndex >= 0, "More Details should show the popup before refreshing CodeMirror.");
        Assertions.assertTrue(adjustPopupIndex > showPopupIndex, "More Details should size the visible popup before refreshing CodeMirror.");
        Assertions.assertTrue(refreshEditorIndex > adjustPopupIndex, "More Details should refresh CodeMirror after the popup is visible and sized.");
    }

    private String readAppBuilderJs() throws Exception {
        Path path = Paths.get("src/main/webapp/js/abuilder.core.js");
        if (!Files.exists(path)) {
            path = Paths.get("wflow-consoleweb/src/main/webapp/js/abuilder.core.js");
        }
        return Files.readString(path, StandardCharsets.UTF_8);
    }
}
