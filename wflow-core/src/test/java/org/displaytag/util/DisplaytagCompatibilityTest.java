package org.displaytag.util;

import java.util.HashMap;
import java.util.Map;
import org.displaytag.exception.ObjectLookupException;
import org.displaytag.tags.TableTagParameters;
import org.joget.apps.datalist.table.DataListLookupException;
import org.joget.apps.datalist.table.DataListParamEncoder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plugins written against displaytag 1.2 build and run on 9.2 unchanged: the compatibility classes
 * keep displaytag's names, constants and behaviour (values recorded from the displaytag 1.2 jar).
 */
public class DisplaytagCompatibilityTest {

    public static class Bean {
        public String getName() {
            return "n1";
        }
    }

    @Test
    public void constantsAreDisplaytags() {
        assertEquals("s", TableTagParameters.PARAMETER_SORT);
        assertEquals("n", TableTagParameters.PARAMETER_SORTUSINGNAME);
        assertEquals("p", TableTagParameters.PARAMETER_PAGE);
        assertEquals("o", TableTagParameters.PARAMETER_ORDER);
        assertEquals("e", TableTagParameters.PARAMETER_EXPORTTYPE);
        assertEquals("6578706f7274", TableTagParameters.PARAMETER_EXPORTING);
        assertEquals("page", TableTagParameters.SORT_AMOUNT_PAGE);
        assertEquals("list", TableTagParameters.SORT_AMOUNT_LIST);
        assertEquals("external", TableTagParameters.SORT_AMOUNT_EXTERNAL);
        assertEquals("empty", TableTagParameters.CSS_EMPTYLIST);
        assertEquals("buffer", TableTagParameters.BEAN_BUFFER);
        assertEquals("contenttype", TableTagParameters.BEAN_CONTENTTYPE);
        assertEquals("filename", TableTagParameters.BEAN_FILENAME);
        assertEquals("body", TableTagParameters.BEAN_BODY);
    }

    @Test
    public void paramEncoderEncodesLikeDisplaytag() {
        ParamEncoder encoder = new ParamEncoder("list_people");
        assertEquals("d-7746026-p", encoder.encodeParameterName("p"));
        assertEquals(new DataListParamEncoder("list_people").encodeParameterName("s"), encoder.encodeParameterName("s"));
        assertTrue(encoder.isParameterEncoded("d-7746026-p"));
        assertFalse(encoder.isParameterEncoded("d-1-p"));
    }

    @Test
    public void lookupUtilReadsPropertiesAndThrowsObjectLookupException() throws Exception {
        Map<String, Object> row = new HashMap<String, Object>();
        row.put("id", "r1");
        row.put("bean", new Bean());
        assertEquals("r1", LookupUtil.getBeanProperty(row, "id"));
        assertEquals("n1", LookupUtil.getBeanProperty(row, "bean.name"));
        assertNull(LookupUtil.getBeanProperty(row, "missing"));
        ObjectLookupException e = assertThrows(ObjectLookupException.class, () -> LookupUtil.getBeanProperty(new Bean(), "nope"));
        assertTrue(e instanceof DataListLookupException, "callers of the new API catch it too");
    }
}
