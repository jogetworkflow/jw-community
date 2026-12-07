package org.joget.apps.datalist.model;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The "Order By" choice of a list template (#212) sends the same sort value as the classic table's
 * header link for that column, whatever the selection column position.
 */
public class DataListTemplateSortTest {

    private static DataList list(String checkboxPosition, String... params) {
        DataList dataList = new DataList();
        dataList.setId("people");
        dataList.setCheckboxPosition(checkboxPosition);
        DataListColumn id = new DataListColumn("id", "ID", true);
        DataListColumn note = new DataListColumn("note", "Note", false);
        DataListColumn name = new DataListColumn("name", "<b>Full</b> name &amp; title", true);
        DataListColumn blank = new DataListColumn("code", "", true);
        dataList.setColumns(new DataListColumn[]{id, note, name, blank});
        Map<String, String[]> map = new HashMap<String, String[]>();
        for (int i = 0; i < params.length; i += 2) {
            map.put(dataList.getDataListEncodedParamName(params[i]), new String[]{params[i + 1]});
        }
        dataList.setRequestParamMap(map);
        return dataList;
    }

    private static String values(List<Map<String, String>> options) {
        StringBuilder out = new StringBuilder();
        for (Map<String, String> option : options) {
            out.append(option.get("value")).append(':').append(option.get("label")).append(':').append(option.get("selected")).append(';');
        }
        return out.toString();
    }

    @Test
    public void sortValueMatchesTheHeaderLinkForEveryCheckboxPosition() {
        // getQueryParam takes one off the index when the selection column is on the left (or both sides)
        assertEquals("1:ID:;3:Full name & title:;4:code:;", values(list(DataList.CHECKBOX_POSITION_LEFT).getTemplateSortOptions()));
        assertEquals("1:ID:;3:Full name & title:;4:code:;", values(list(DataList.CHECKBOX_POSITION_BOTH).getTemplateSortOptions()));
        assertEquals("0:ID:;2:Full name & title:;3:code:;", values(list(DataList.CHECKBOX_POSITION_RIGHT).getTemplateSortOptions()));
        assertEquals("0:ID:;2:Full name & title:;3:code:;", values(list(DataList.CHECKBOX_POSITION_NO).getTemplateSortOptions()));
    }

    @Test
    public void currentSortIsSelected() {
        assertEquals("1:ID:;3:Full name & title:true;4:code:;", values(list(DataList.CHECKBOX_POSITION_LEFT, "s", "3").getTemplateSortOptions()));
    }

    @Test
    public void defaultSortColumnIsShownWhenNoSortIsAskedFor() {
        DataList dataList = list(DataList.CHECKBOX_POSITION_LEFT);
        dataList.setDefaultSortColumn("name");
        assertEquals("1:ID:;3:Full name & title:true;4:code:;", values(dataList.getTemplateSortOptions()));
        DataList asked = list(DataList.CHECKBOX_POSITION_LEFT, "s", "1");
        asked.setDefaultSortColumn("name");
        assertEquals("1:ID:true;3:Full name & title:;4:code:;", values(asked.getTemplateSortOptions()), "the asked sort wins");
    }

    @Test
    public void sortOrderIsTheRequestedOneThenTheListDefaultThenAscending() {
        assertEquals("1", list(DataList.CHECKBOX_POSITION_LEFT, "o", "1").getTemplateSortOrder());
        DataList withDefault = list(DataList.CHECKBOX_POSITION_LEFT);
        withDefault.setDefaultOrder(DataList.ORDER_DESCENDING_VALUE);
        assertEquals("1", withDefault.getTemplateSortOrder());
        assertEquals("2", list(DataList.CHECKBOX_POSITION_LEFT).getTemplateSortOrder());
    }
}
