package org.joget.apps.app.service;

import org.joget.apps.app.model.AppDefinition;
import org.json.JSONObject;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Covers {@link AppUtil#xmlToJson(String)} and {@link AppUtil#jsonToXml(JSONObject)}, the XPDL
 * conversion behind the Process Builder.
 */
public class TestAppUtilXpdlConversion {

    private static final String XPDL = "<Package Id=\"pkg\"><WorkflowProcesses><WorkflowProcess Id=\"p1\" Name=\"Process 1\">"
            + "<Activities><Activity Id=\"a1\" Name=\"Start\"/></Activities></WorkflowProcess></WorkflowProcesses></Package>";

    @Test
    public void xmlToJsonAndBackKeepsStructureAndAttributes() {
        JSONObject json = new JSONObject(AppUtil.xmlToJson(XPDL));
        JSONObject process = json.getJSONObject("Package").getJSONObject("WorkflowProcesses").getJSONObject("WorkflowProcess");
        assertEquals("p1", process.getString("-Id"));
        assertEquals("Process 1", process.getString("-Name"));

        // attribute order is not preserved through org.json, so compare the re-parsed structure
        JSONObject roundTrip = new JSONObject(AppUtil.xmlToJson(AppUtil.jsonToXml(json)));
        JSONObject activity = roundTrip.getJSONObject("Package").getJSONObject("WorkflowProcesses")
                .getJSONObject("WorkflowProcess").getJSONObject("Activities").getJSONObject("Activity");
        assertEquals("a1", activity.getString("-Id"));
        assertEquals("Start", activity.getString("-Name"));
    }

    /**
     * underscore 1.62 dropped the attribute following a value that ends in a backslash.
     */
    @Test
    public void attributeFollowingBackslashValueIsKept() {
        JSONObject json = new JSONObject(AppUtil.xmlToJson("<a x=\"C:\\dir\\\" y=\"2\"/>"));
        JSONObject a = json.getJSONObject("a");
        assertEquals("C:\\dir\\", a.getString("-x"));
        assertEquals("2", a.getString("-y"));
    }

    /**
     * A very long attribute value must not overflow the stack: underscore 1.62 matched attributes with a
     * regex that recursed once per character.
     */
    @Test
    public void longAttributeValueConvertsOnSmallStack() throws Exception {
        final StringBuilder value = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            value.append("x_2_");
        }
        final String xml = "<a Id=\"i\" Value=\"" + value + "\"/>";
        final String[] result = new String[1];
        final Throwable[] failure = new Throwable[1];

        Thread t = new Thread(null, new Runnable() {
            public void run() {
                try {
                    result[0] = new JSONObject(AppUtil.xmlToJson(xml)).getJSONObject("a").getString("-Value");
                } catch (Throwable e) {
                    failure[0] = e;
                }
            }
        }, "small-stack", 512 * 1024);
        t.start();
        t.join();

        if (failure[0] != null) {
            throw new AssertionError("Conversion failed on a small stack", failure[0]);
        }
        assertEquals(value.toString(), result[0]);
    }

    /**
     * XML nested deeper than the thread stack allows must fail with an XpdlTooLargeException rather than
     * a raw StackOverflowError.
     */
    @Test
    public void tooDeeplyNestedXmlFailsWithClearException() throws Exception {
        final StringBuilder xml = new StringBuilder();
        // deep enough to overflow even if the JVM ignores the small stack size hint below
        int depth = 20000;
        for (int i = 0; i < depth; i++) {
            xml.append("<a>");
        }
        for (int i = 0; i < depth; i++) {
            xml.append("</a>");
        }
        final Throwable[] failure = new Throwable[1];

        Thread t = new Thread(null, new Runnable() {
            public void run() {
                try {
                    AppUtil.xmlToJson(xml.toString());
                } catch (Throwable e) {
                    failure[0] = e;
                }
            }
        }, "small-stack", 256 * 1024);
        t.start();
        t.join();

        if (failure[0] == null) {
            fail("Expected the conversion to fail on a 256 KB stack");
        }
        assertTrue(failure[0] instanceof AppUtil.XpdlTooLargeException);
        assertTrue(failure[0].getCause() instanceof StackOverflowError);
        assertFalse(String.valueOf(failure[0].getMessage()).contains("-Xss"));
        String detail = ((AppUtil.XpdlTooLargeException) failure[0]).getDetail();
        assertTrue(detail.contains("nested too deeply"));
        assertTrue(detail.contains("-Xss"));
    }

    @Test
    public void deeplyNestedJsonObjectFailsWithClearExceptionOnSave() throws Exception {
        JSONObject nested = new JSONObject();
        for (int i = 0; i < 20000; i++) {
            JSONObject parent = new JSONObject();
            parent.put("a", nested);
            nested = parent;
        }
        final JSONObject xpdlJson = nested;
        final Throwable[] failure = new Throwable[1];

        Thread t = new Thread(null, new Runnable() {
            public void run() {
                try {
                    AppUtil.jsonToXml(xpdlJson);
                } catch (Throwable e) {
                    failure[0] = e;
                }
            }
        }, "small-stack", 256 * 1024);
        t.start();
        t.join();

        if (failure[0] == null) {
            fail("Expected the conversion to fail on a 256 KB stack");
        }
        assertTrue(failure[0] instanceof AppUtil.XpdlTooLargeException);
        assertTrue(failure[0].getCause() instanceof StackOverflowError);
    }

    @Test
    public void getXpdlAndMappingJsonObjRethrowsXpdlTooLarge() {
        Answer<Object> answer = invocation -> {
            String name = invocation.getMethod().getName();
            if ("getXpdlWithException".equals(name)) {
                return "<a/>";
            }
            if ("xmlToJson".equals(name)) {
                throw new AppUtil.XpdlTooLargeException("too large", new StackOverflowError());
            }
            return invocation.callRealMethod();
        };

        try (MockedStatic<AppUtil> appUtilMock = Mockito.mockStatic(AppUtil.class, answer)) {
            try {
                AppUtil.getXpdlAndMappingJsonObj(Mockito.mock(AppDefinition.class));
                fail("Expected XpdlTooLargeException");
            } catch (AppUtil.XpdlTooLargeException e) {
                assertEquals("too large", e.getMessage());
            }
        }
    }

    @Test
    public void getXpdlAndMappingJsonTurnsSerialisationOverflowIntoXpdlTooLarge() {
        final JSONObject deep = Mockito.mock(JSONObject.class);
        Mockito.when(deep.toString()).thenThrow(new StackOverflowError());
        Answer<Object> answer = invocation -> {
            if ("getXpdlAndMappingJsonObj".equals(invocation.getMethod().getName())) {
                return deep;
            }
            return invocation.callRealMethod();
        };

        try (MockedStatic<AppUtil> appUtilMock = Mockito.mockStatic(AppUtil.class, answer)) {
            try {
                AppUtil.getXpdlAndMappingJson(Mockito.mock(AppDefinition.class));
                fail("Expected XpdlTooLargeException");
            } catch (AppUtil.XpdlTooLargeException e) {
                assertTrue(e.getCause() instanceof StackOverflowError);
            }
        }
    }

    /**
     * Known underscore-java 1.124 regression: a TAB between attributes is not treated as whitespace, so the
     * attribute keys come back as "-\tx" and the XML written back is corrupted. Enable once fixed upstream.
     */
    @Disabled("underscore-java 1.124 does not treat TAB as attribute whitespace")
    @Test
    public void tabSeparatedAttributesAreParsed() {
        JSONObject a = new JSONObject(AppUtil.xmlToJson("<a\tx=\"1\"\ty=\"2\"/>")).getJSONObject("a");
        assertEquals("1", a.getString("-x"));
        assertEquals("2", a.getString("-y"));
    }
}
