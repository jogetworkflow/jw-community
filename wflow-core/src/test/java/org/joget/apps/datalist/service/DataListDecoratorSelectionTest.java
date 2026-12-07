package org.joget.apps.datalist.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Selected values that are not shown on the current page are kept as hidden inputs after the
 * table. Selected values shown on the page are submitted by their checked checkbox only, so
 * unticking one really deselects it.
 */
public class DataListDecoratorSelectionTest {

    private static final String FIELD = "d-3993561-checkbox_id";

    private static DataListDecorator decorator(String... selected) {
        DataListDecorator decorator = new DataListDecorator();
        decorator.setId("id");
        decorator.setFieldName(FIELD);
        decorator.checkedIds = new ArrayList(Arrays.asList(selected));
        return decorator;
    }

    private static Map<String, String> row(String id) {
        Map<String, String> row = new HashMap<String, String>();
        row.put("id", id);
        return row;
    }

    @Test
    public void noHiddenInputWhenEverySelectedRowIsOnThePage() {
        DataListDecorator decorator = decorator("A", "B");
        decorator.initRow(row("A"), 0, 0);
        assertTrue(decorator.getCheckbox().contains("checked=\"checked\""));
        decorator.initRow(row("B"), 1, 1);
        assertTrue(decorator.getCheckbox().contains("checked=\"checked\""));
        assertEquals("", decorator.finishTable());
    }

    @Test
    public void selectedRowsOnOtherPagesStayAsHiddenInputs() {
        DataListDecorator decorator = decorator("A", "Z<b>");
        decorator.initRow(row("A"), 0, 0);
        decorator.getCheckbox();
        assertEquals("<input type=\"hidden\" name=\"" + FIELD + "\" value=\"Z\">", decorator.finishTable());
        assertEquals("", decorator.finishTable(), "hidden inputs are written once");
    }

    @Test
    public void radioSelectionOnThePageWritesNoHiddenInput() {
        DataListDecorator decorator = decorator("A");
        decorator.initRow(row("A"), 0, 0);
        assertTrue(decorator.getRadio().contains("checked=\"checked\""));
        assertEquals("", decorator.finishTable());
    }
}
