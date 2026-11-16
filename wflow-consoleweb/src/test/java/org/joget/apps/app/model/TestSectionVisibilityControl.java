package org.joget.apps.app.model;

import java.io.IOException;
import java.util.Map;
import org.joget.apps.form.model.Element;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormData;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.apps.form.model.Section;
import org.joget.apps.form.service.FormService;
import org.joget.apps.form.service.FormUtil;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.*;

@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
class TestSectionVisibilityControl {
    @Autowired
    private FormService formService;
    
    @Test
    void testFirstLevel() throws IOException {
        FormData formData = new FormData();
        Form form = TestUtil.getForm("sectionVisibility", formData);
        
        //test valiadtions
        formData.addRequestParameterValues("field1", new String[]{""});
        formData.addRequestParameterValues("field2", new String[]{""});
        
        formData = FormUtil.executeElementFormatDataForValidation(form, formData);
        formData = formService.validateFormData(form, formData);
        Map<String, String> errors = formData.getFormErrors();
        
        //normal section - field 1 & 2
        assertTrue(errors.containsKey("field1"));
        assertTrue(errors.containsKey("field2"));
        
        //section show when field1 = first & field2 matches non empty string
        assertFalse(errors.containsKey("field3"));
        assertFalse(errors.containsKey("field4"));
        
        //section show when field1 = second & field2 matches digit
        assertFalse(errors.containsKey("field5"));
        assertFalse(errors.containsKey("field6"));
        
        //section show when field3 = third & field4 matches alphanumeric
        assertFalse(errors.containsKey("field7"));
        assertFalse(errors.containsKey("field8"));
        
        //section show when field5 = fourth & field6 matches symbol
        assertFalse(errors.containsKey("field9"));
        assertFalse(errors.containsKey("field10"));
        
        //populate values which hided all others sections
        formData.addRequestParameterValues("field1", new String[]{"hide"});
        formData.addRequestParameterValues("field2", new String[]{"hide"});
        
        //test store
        formData = FormUtil.executeElementFormatDataForValidation(form, formData);
        formData = formService.executeFormStoreBinders(form, formData);
        FormRowSet rows = formData.getStoreBinderData(form.getStoreBinder());
        FormRow row = rows.get(0);
        
        //normal section - field 1 & 2
        assertEquals("hide", row.getProperty("field1"));
        assertEquals("hide", row.getProperty("field2"));
        
        //section show when field1 = first & field2 matches non empty string
        assertNull(row.getProperty("field3"));
        assertNull(row.getProperty("field4"));
        
        //section show when field1 = second & field2 matches digit
        assertNull(row.getProperty("field5"));
        assertNull(row.getProperty("field6"));
        
        //section show when field3 = third & field4 matches alphanumeric
        assertNull(row.getProperty("field7"));
        assertNull(row.getProperty("field8"));
        
        //section show when field5 = fourth & field6 matches symbol
        assertNull(row.getProperty("field9"));
        assertNull(row.getProperty("field10"));
        
        //test load based on submitted values
        form.render(formData, false); //run it once to make sure everything is set
        
        //normal section - field 1 & 2
        Element section1 = FormUtil.findElement("section1", form, formData);
        assertFalse(isSectionVisibilityHidden(section1, formData));
        
        //section show when field1 = first & field2 matches non empty string
        Element section2 = FormUtil.findElement("section2", form, formData);
        assertTrue(isSectionVisibilityHidden(section2, formData));
        
        //section show when field1 = second & field2 matches digit
        Element section3 = FormUtil.findElement("section3", form, formData);
        assertTrue(isSectionVisibilityHidden(section3, formData));
        
        //section show when field3 = third & field4 matches alphanumeric
        Element section4 = FormUtil.findElement("section4", form, formData);
        assertTrue(isSectionVisibilityHidden(section4, formData));
        
        //section show when field5 = fourth & field6 matches symbol
        Element section5 = FormUtil.findElement("section5", form, formData);
        assertTrue(isSectionVisibilityHidden(section5, formData));
    }
    
    @Test
    void testSecondlevel1() throws IOException {
        FormData formData = new FormData();
        Form form = TestUtil.getForm("sectionVisibility", formData);
        
        //test valiadtions
        formData.addRequestParameterValues("field1", new String[]{"first"});
        formData.addRequestParameterValues("field2", new String[]{"test"});
        
        formData = FormUtil.executeElementFormatDataForValidation(form, formData);
        formData = formService.validateFormData(form, formData);
        Map<String, String> errors = formData.getFormErrors();
        
        //normal section - field 1 & 2
        assertFalse(errors.containsKey("field1"));
        assertFalse(errors.containsKey("field2"));
        
        //section show when field1 = first & field2 matches non empty string
        assertTrue(errors.containsKey("field3"));
        assertTrue(errors.containsKey("field4"));
        
        //section show when field1 = second & field2 matches digit
        assertFalse(errors.containsKey("field5"));
        assertFalse(errors.containsKey("field6"));
        
        //section show when field3 = third & field4 matches alphanumeric
        assertFalse(errors.containsKey("field7"));
        assertFalse(errors.containsKey("field8"));
        
        //section show when field5 = fourth & field6 matches symbol
        assertFalse(errors.containsKey("field9"));
        assertFalse(errors.containsKey("field10"));
        
        //populate values which show section 1 & 2
        formData.addRequestParameterValues("field1", new String[]{"first"});
        formData.addRequestParameterValues("field2", new String[]{"test"});
        formData.addRequestParameterValues("field3", new String[]{"hide"});
        formData.addRequestParameterValues("field4", new String[]{"hide"});
        
        //test store
        formData = FormUtil.executeElementFormatDataForValidation(form, formData);
        formData = formService.executeFormStoreBinders(form, formData);
        FormRowSet rows = formData.getStoreBinderData(form.getStoreBinder());
        FormRow row = rows.get(0);
        
        //normal section - field 1 & 2
        assertEquals("first", row.getProperty("field1"));
        assertEquals("test", row.getProperty("field2"));
        
        //section show when field1 = first & field2 matches non empty string
        assertEquals("hide", row.getProperty("field3"));
        assertEquals("hide", row.getProperty("field4"));
        
        //section show when field1 = second & field2 matches digit
        assertNull(row.getProperty("field5"));
        assertNull(row.getProperty("field6"));
        
        //section show when field3 = third & field4 matches alphanumeric
        assertNull(row.getProperty("field7"));
        assertNull(row.getProperty("field8"));
        
        //section show when field5 = fourth & field6 matches symbol
        assertNull(row.getProperty("field9"));
        assertNull(row.getProperty("field10"));
        
        //test load based on submitted values
        form.render(formData, false); //run it once to make sure everything is set
        
        //normal section - field 1 & 2
        Element section1 = FormUtil.findElement("section1", form, formData);
        assertFalse(isSectionVisibilityHidden(section1, formData));
        
        //section show when field1 = first & field2 matches non empty string
        Element section2 = FormUtil.findElement("section2", form, formData);
        assertFalse(isSectionVisibilityHidden(section2, formData));
        
        //section show when field1 = second & field2 matches digit
        Element section3 = FormUtil.findElement("section3", form, formData);
        assertTrue(isSectionVisibilityHidden(section3, formData));
        
        //section show when field3 = third & field4 matches alphanumeric
        Element section4 = FormUtil.findElement("section4", form, formData);
        assertTrue(isSectionVisibilityHidden(section4, formData));
        
        //section show when field5 = fourth & field6 matches symbol
        Element section5 = FormUtil.findElement("section5", form, formData);
        assertTrue(isSectionVisibilityHidden(section5, formData));
    }
    
    @Test
    void testSecondlevel2() throws IOException {
        FormData formData = new FormData();
        Form form = TestUtil.getForm("sectionVisibility", formData);
        
        //test valiadtions
        formData.addRequestParameterValues("field1", new String[]{"second"});
        formData.addRequestParameterValues("field2", new String[]{"123"});
        
        formData = FormUtil.executeElementFormatDataForValidation(form, formData);
        formData = formService.validateFormData(form, formData);
        Map<String, String> errors = formData.getFormErrors();
        
        //normal section - field 1 & 2
        assertFalse(errors.containsKey("field1"));
        assertFalse(errors.containsKey("field2"));
        
        //section show when field1 = first & field2 matches non empty string
        assertFalse(errors.containsKey("field3"));
        assertFalse(errors.containsKey("field4"));
        
        //section show when field1 = second & field2 matches digit
        assertTrue(errors.containsKey("field5"));
        assertTrue(errors.containsKey("field6"));
        
        //section show when field3 = third & field4 matches alphanumeric
        assertFalse(errors.containsKey("field7"));
        assertFalse(errors.containsKey("field8"));
        
        //section show when field5 = fourth & field6 matches symbol
        assertFalse(errors.containsKey("field9"));
        assertFalse(errors.containsKey("field10"));
        
        //populate values which show section 1 & 2
        formData.addRequestParameterValues("field1", new String[]{"second"});
        formData.addRequestParameterValues("field2", new String[]{"123"});
        formData.addRequestParameterValues("field5", new String[]{"hide"});
        formData.addRequestParameterValues("field6", new String[]{"hide"});
        
        //test store
        formData = FormUtil.executeElementFormatDataForValidation(form, formData);
        formData = formService.executeFormStoreBinders(form, formData);
        FormRowSet rows = formData.getStoreBinderData(form.getStoreBinder());
        FormRow row = rows.get(0);
        
        //normal section - field 1 & 2
        assertEquals("second", row.getProperty("field1"));
        assertEquals("123", row.getProperty("field2"));
        
        //section show when field1 = first & field2 matches non empty string
        assertNull(row.getProperty("field3"));
        assertNull(row.getProperty("field4"));
        
        //section show when field1 = second & field2 matches digit
        assertEquals("hide", row.getProperty("field5"));
        assertEquals("hide", row.getProperty("field6"));
        
        //section show when field3 = third & field4 matches alphanumeric
        assertNull(row.getProperty("field7"));
        assertNull(row.getProperty("field8"));
        
        //section show when field5 = fourth & field6 matches symbol
        assertNull(row.getProperty("field9"));
        assertNull(row.getProperty("field10"));
        
        //test load based on submitted values
        form.render(formData, false); //run it once to make sure everything is set
        
        //normal section - field 1 & 2
        Element section1 = FormUtil.findElement("section1", form, formData);
        assertFalse(isSectionVisibilityHidden(section1, formData));
        
        //section show when field1 = first & field2 matches non empty string
        Element section2 = FormUtil.findElement("section2", form, formData);
        assertTrue(isSectionVisibilityHidden(section2, formData));
        
        //section show when field1 = second & field2 matches digit
        Element section3 = FormUtil.findElement("section3", form, formData);
        assertFalse(isSectionVisibilityHidden(section3, formData));
        
        //section show when field3 = third & field4 matches alphanumeric
        Element section4 = FormUtil.findElement("section4", form, formData);
        assertTrue(isSectionVisibilityHidden(section4, formData));
        
        //section show when field5 = fourth & field6 matches symbol
        Element section5 = FormUtil.findElement("section5", form, formData);
        assertTrue(isSectionVisibilityHidden(section5, formData));
    }
    
    @Test
    void testThirdlevel1() throws IOException {
        FormData formData = new FormData();
        Form form = TestUtil.getForm("sectionVisibility", formData);
        
        //test valiadtions
        formData.addRequestParameterValues("field1", new String[]{"first"});
        formData.addRequestParameterValues("field2", new String[]{"test"});
        formData.addRequestParameterValues("field3", new String[]{"third"});
        formData.addRequestParameterValues("field4", new String[]{"123abc"});
        
        formData = FormUtil.executeElementFormatDataForValidation(form, formData);
        formData = formService.validateFormData(form, formData);
        Map<String, String> errors = formData.getFormErrors();
        
        //normal section - field 1 & 2
        assertFalse(errors.containsKey("field1"));
        assertFalse(errors.containsKey("field2"));
        
        //section show when field1 = first & field2 matches non empty string
        assertFalse(errors.containsKey("field3"));
        assertFalse(errors.containsKey("field4"));
        
        //section show when field1 = second & field2 matches digit
        assertFalse(errors.containsKey("field5"));
        assertFalse(errors.containsKey("field6"));
        
        //section show when field3 = third & field4 matches alphanumeric
        assertTrue(errors.containsKey("field7"));
        assertTrue(errors.containsKey("field8"));
        
        //section show when field5 = fourth & field6 matches symbol
        assertFalse(errors.containsKey("field9"));
        assertFalse(errors.containsKey("field10"));
        
        //populate values which show section 1 & 2
        formData.addRequestParameterValues("field1", new String[]{"first"});
        formData.addRequestParameterValues("field2", new String[]{"test"});
        formData.addRequestParameterValues("field3", new String[]{"third"});
        formData.addRequestParameterValues("field4", new String[]{"123abc"});
        formData.addRequestParameterValues("field7", new String[]{"test"});
        formData.addRequestParameterValues("field8", new String[]{"test"});
        
        //test store
        formData = FormUtil.executeElementFormatDataForValidation(form, formData);
        formData = formService.executeFormStoreBinders(form, formData);
        FormRowSet rows = formData.getStoreBinderData(form.getStoreBinder());
        FormRow row = rows.get(0);
        
        //normal section - field 1 & 2
        assertEquals("first", row.getProperty("field1"));
        assertEquals("test", row.getProperty("field2"));
        
        //section show when field1 = first & field2 matches non empty string
        assertEquals("third", row.getProperty("field3"));
        assertEquals("123abc", row.getProperty("field4"));
        
        //section show when field1 = second & field2 matches digit
        assertNull(row.getProperty("field5"));
        assertNull(row.getProperty("field6"));
        
        //section show when field3 = third & field4 matches alphanumeric
        assertEquals("test", row.getProperty("field7"));
        assertEquals("test", row.getProperty("field8"));
        
        //section show when field5 = fourth & field6 matches symbol
        assertNull(row.getProperty("field9"));
        assertNull(row.getProperty("field10"));
        
        //test load based on submitted values
        form.render(formData, false); //run it once to make sure everything is set
        
        //normal section - field 1 & 2
        Element section1 = FormUtil.findElement("section1", form, formData);
        assertFalse(isSectionVisibilityHidden(section1, formData));
        
        //section show when field1 = first & field2 matches non empty string
        Element section2 = FormUtil.findElement("section2", form, formData);
        assertFalse(isSectionVisibilityHidden(section2, formData));
        
        //section show when field1 = second & field2 matches digit
        Element section3 = FormUtil.findElement("section3", form, formData);
        assertTrue(isSectionVisibilityHidden(section3, formData));
        
        //section show when field3 = third & field4 matches alphanumeric
        Element section4 = FormUtil.findElement("section4", form, formData);
        assertFalse(isSectionVisibilityHidden(section4, formData));
        
        //section show when field5 = fourth & field6 matches symbol
        Element section5 = FormUtil.findElement("section5", form, formData);
        assertTrue(isSectionVisibilityHidden(section5, formData));
    }
    
    @Test
    void testThirdlevel2() throws IOException {
        FormData formData = new FormData();
        Form form = TestUtil.getForm("sectionVisibility", formData);
        
        //test valiadtions
        formData.addRequestParameterValues("field1", new String[]{"second"});
        formData.addRequestParameterValues("field2", new String[]{"123"});
        formData.addRequestParameterValues("field5", new String[]{"fourth"});
        formData.addRequestParameterValues("field6", new String[]{"!@#$%"});
        
        formData = FormUtil.executeElementFormatDataForValidation(form, formData);
        formData = formService.validateFormData(form, formData);
        Map<String, String> errors = formData.getFormErrors();
        
        //normal section - field 1 & 2
        assertFalse(errors.containsKey("field1"));
        assertFalse(errors.containsKey("field2"));
        
        //section show when field1 = first & field2 matches non empty string
        assertFalse(errors.containsKey("field3"));
        assertFalse(errors.containsKey("field4"));
        
        //section show when field1 = second & field2 matches digit
        assertFalse(errors.containsKey("field5"));
        assertFalse(errors.containsKey("field6"));
        
        //section show when field3 = third & field4 matches alphanumeric
        assertFalse(errors.containsKey("field7"));
        assertFalse(errors.containsKey("field8"));
        
        //section show when field5 = fourth & field6 matches symbol
        assertTrue(errors.containsKey("field9"));
        assertTrue(errors.containsKey("field10"));
        
        //populate values which show section 1 & 2
        formData.addRequestParameterValues("field1", new String[]{"second"});
        formData.addRequestParameterValues("field2", new String[]{"123"});
        formData.addRequestParameterValues("field5", new String[]{"fourth"});
        formData.addRequestParameterValues("field6", new String[]{"!@#$%"});
        formData.addRequestParameterValues("field9", new String[]{"test"});
        formData.addRequestParameterValues("field10", new String[]{"test"});
        
        //test store
        formData = FormUtil.executeElementFormatDataForValidation(form, formData);
        formData = formService.executeFormStoreBinders(form, formData);
        FormRowSet rows = formData.getStoreBinderData(form.getStoreBinder());
        FormRow row = rows.get(0);
        
        //normal section - field 1 & 2
        assertEquals("second", row.getProperty("field1"));
        assertEquals("123", row.getProperty("field2"));
        
        //section show when field1 = first & field2 matches non empty string
        assertNull(row.getProperty("field3"));
        assertNull(row.getProperty("field4"));
        
        //section show when field1 = second & field2 matches digit
        assertEquals("fourth", row.getProperty("field5"));
        assertEquals("!@#$%", row.getProperty("field6"));
        
        //section show when field3 = third & field4 matches alphanumeric
        assertNull(row.getProperty("field7"));
        assertNull(row.getProperty("field8"));
        
        //section show when field5 = fourth & field6 matches symbol
        assertEquals("test", row.getProperty("field9"));
        assertEquals("test", row.getProperty("field10"));
        
        //test load based on submitted values
        form.render(formData, false); //run it once to make sure everything is set
        
        //normal section - field 1 & 2
        Element section1 = FormUtil.findElement("section1", form, formData);
        assertFalse(isSectionVisibilityHidden(section1, formData));
        
        //section show when field1 = first & field2 matches non empty string
        Element section2 = FormUtil.findElement("section2", form, formData);
        assertTrue(isSectionVisibilityHidden(section2, formData));
        
        //section show when field1 = second & field2 matches digit
        Element section3 = FormUtil.findElement("section3", form, formData);
        assertFalse(isSectionVisibilityHidden(section3, formData));
        
        //section show when field3 = third & field4 matches alphanumeric
        Element section4 = FormUtil.findElement("section4", form, formData);
        assertTrue(isSectionVisibilityHidden(section4, formData));
        
        //section show when field5 = fourth & field6 matches symbol
        Element section5 = FormUtil.findElement("section5", form, formData);
        assertFalse(isSectionVisibilityHidden(section5, formData));
    }
    
    @Test
    void testSameFieldId1() throws IOException  {
        try {
            FormData formData = new FormData();
            formData.addRequestParameterValues("id", new String[]{"admin"});
            Form form = TestUtil.getForm("samefieldid", formData);

            Element id = FormUtil.findElement("id", form, formData);
            assertEquals("admin", FormUtil.getElementPropertyValue(id, formData));

            Element section4 = FormUtil.findElement("section4", form, formData);
            assertFalse(isSectionVisibilityHidden(section4, formData));

            Element section5 = FormUtil.findElement("section5", form, formData);
            assertTrue(isSectionVisibilityHidden(section5, formData));

            Element section6 = FormUtil.findElement("section6", form, formData);
            assertFalse(isSectionVisibilityHidden(section6, formData));

            Element section7 = FormUtil.findElement("section7", form, formData);
            assertTrue(isSectionVisibilityHidden(section7, formData));

            Element field2 = FormUtil.findElement("field2", form, formData);
            assertEquals("admin", FormUtil.getElementPropertyValue(field2, formData));

            Element field3 = FormUtil.findElement("field3", form, formData);
            assertEquals("admin", FormUtil.getElementPropertyValue(field3, formData));

            //test store
            formData = FormUtil.executeElementFormatDataForValidation(form, formData);
            formData = formService.executeFormStoreBinders(form, formData);
            FormRowSet rows = formData.getStoreBinderData(form.getStoreBinder());
            FormRow row = rows.get(0);

            assertEquals("admin", row.getId());
            assertEquals("admin", row.get("field2"));
            assertEquals("admin", row.get("field3"));
        } finally {
            TestUtil.deleteAllData("test");
        }
    }
    
    @Test
    void testSameFieldId2() throws IOException  {
        try {
            FormData formData = new FormData();
            formData.addRequestParameterValues("id", new String[]{"cat"});
            Form form = TestUtil.getForm("samefieldid", formData);

            Element id = FormUtil.findElement("id", form, formData);
            assertEquals("cat", FormUtil.getElementPropertyValue(id, formData));

            Element section4 = FormUtil.findElement("section4", form, formData);
            assertTrue(isSectionVisibilityHidden(section4, formData));

            Element section5 = FormUtil.findElement("section5", form, formData);
            assertFalse(isSectionVisibilityHidden(section5, formData));

            Element section6 = FormUtil.findElement("section6", form, formData);
            assertTrue(isSectionVisibilityHidden(section6, formData));

            Element section7 = FormUtil.findElement("section7", form, formData);
            assertFalse(isSectionVisibilityHidden(section7, formData));

            Element field2 = FormUtil.findElement("field2", form, formData);
            assertEquals("cat", FormUtil.getElementPropertyValue(field2, formData));

            Element field3 = FormUtil.findElement("field3", form, formData);
            assertEquals("cat", FormUtil.getElementPropertyValue(field3, formData));

            //test store
            formData = FormUtil.executeElementFormatDataForValidation(form, formData);
            formData = formService.executeFormStoreBinders(form, formData);
            FormRowSet rows = formData.getStoreBinderData(form.getStoreBinder());
            FormRow row = rows.get(0);

            assertEquals("cat", row.getId());
            assertEquals("cat", row.get("field2"));
            assertEquals("cat", row.get("field3"));
        } finally {
            TestUtil.deleteAllData("test");
        }
    }
    
    protected boolean isSectionVisibilityHidden(Element e, FormData formData) {
        String template = e.render(formData, false);
        
        return template.contains("style=\"display: none\"");
    }
    
    @Test
    void testCheckValue() throws IOException  {
        //equal : number
        assertTrue(Section.checkValue("123", "", "123"));
        assertFalse(Section.checkValue("123", "", "124"));
        //equal : decimal
        assertTrue(Section.checkValue("123.23", "", "123.230"));
        assertFalse(Section.checkValue("123.23", "", "123.231"));
        //equal : string
        assertTrue(Section.checkValue("abc", "", "abc"));
        assertFalse(Section.checkValue("abc", "", "abcd"));
        
        //greater than : number
        assertTrue(Section.checkValue("123", ">", "122"));
        assertFalse(Section.checkValue("123", ">", "124"));
        //greater than : decimal
        assertTrue(Section.checkValue("123.23", ">", "123.21"));
        assertFalse(Section.checkValue("123.23", ">", "124.00"));
        //greater than : string
        assertTrue(Section.checkValue("abc", ">", "aba"));
        assertFalse(Section.checkValue("abc", ">", "abd"));
        
        //greater than or equal to : number
        assertTrue(Section.checkValue("123", ">=", "123"));
        assertTrue(Section.checkValue("123", ">=", "122"));
        assertFalse(Section.checkValue("123", ">=", "124"));
        //greater than or equal to : decimal
        assertTrue(Section.checkValue("123.23", ">=", "123.23"));
        assertTrue(Section.checkValue("123.23", ">=", "123.21"));
        assertFalse(Section.checkValue("123.23", ">=", "124.00"));
        //greater than or equal to : string
        assertTrue(Section.checkValue("abc", ">=", "abc"));
        assertTrue(Section.checkValue("abc", ">=", "aba"));
        assertFalse(Section.checkValue("abc", ">=", "abd"));
        
        //lesser than : number
        assertTrue(Section.checkValue("123", "<", "124"));
        assertFalse(Section.checkValue("123", "<", "122"));
        //lesser than : decimal
        assertTrue(Section.checkValue("123.23", "<", "123.24"));
        assertFalse(Section.checkValue("123.23", "<", "123.21"));
        //lesser than : string
        assertTrue(Section.checkValue("abc", "<", "abd"));
        assertFalse(Section.checkValue("abc", "<", "aba"));
        
        //lesser than or equal to : number
        assertTrue(Section.checkValue("123", "<=", "123"));
        assertTrue(Section.checkValue("123", "<=", "124"));
        assertFalse(Section.checkValue("123", "<=", "122"));
        //lesser than or equal to : decimal
        assertTrue(Section.checkValue("123.23", "<=", "123.23"));
        assertTrue(Section.checkValue("123.23", "<=", "123.24"));
        assertFalse(Section.checkValue("123.23", "<=", "123.21"));
        //lesser than or equal to : string
        assertTrue(Section.checkValue("abc", "<=", "abc"));
        assertTrue(Section.checkValue("abc", "<=", "abd"));
        assertFalse(Section.checkValue("abc", "<=", "aba"));
        
        //is true
        assertTrue(Section.checkValue("true", "isTrue", ""));
        assertTrue(Section.checkValue("1", "isTrue", ""));
        assertFalse(Section.checkValue("false", "isTrue", ""));
        assertFalse(Section.checkValue("0", "isTrue", ""));
        
        //is false
        assertTrue(Section.checkValue("false", "isFalse", ""));
        assertTrue(Section.checkValue("0", "isFalse", ""));
        assertFalse(Section.checkValue("true", "isFalse", ""));
        assertFalse(Section.checkValue("1", "isFalse", ""));
        
        //contains
        assertTrue(Section.checkValue("This is a long value", "contains", "long"));
        assertFalse(Section.checkValue("This is a long value", "contains", "long1"));
        
        //List contains
        assertTrue(Section.checkValue("value1;value2;value3", "listContains", "value2"));
        assertFalse(Section.checkValue("value1;value2;value3", "listContains", "value4"));
        
        //in
        assertTrue(Section.checkValue("value1", "in", "value1;value2;value3"));
        assertFalse(Section.checkValue("value4", "in", "value1;value2;value3"));
        
        //regex
        assertTrue(Section.checkValue("a", "true", "a|b"));
        assertFalse(Section.checkValue("c", "true", "a|b"));
        
        assertTrue(Section.checkValue("hoo", "true", "^(.*?(\\bhoo\\b)[^$]*)$"));
        assertFalse(Section.checkValue("abc", "true", "^(.*?(\\bhoo\\b)[^$]*)$"));
        
        assertTrue(Section.checkValue("hello", "true", "^[a-zA-Z]+$"));
        assertFalse(Section.checkValue("hello123", "true", "^[a-zA-Z]+$"));
        
        assertTrue(Section.checkValue("123-45-6789", "true", "^\\d{3}-\\d{2}-\\d{4}$"));
        assertFalse(Section.checkValue("1234-567-89", "true", "^\\d{3}-\\d{2}-\\d{4}$"));
        
        assertTrue(Section.checkValue("test@example.com", "true", "^[A-Za-z0-9]+@[A-Za-z]+\\.[A-Za-z]{2,3}$"));
        assertFalse(Section.checkValue("test@.com", "true", "^[A-Za-z0-9]+@[A-Za-z]+\\.[A-Za-z]{2,3}$"));
        
        assertTrue(Section.checkValue("http://example.com", "true", "^(https?|ftp)://[^\\s/$.?#].[^\\s]*$"));
        assertFalse(Section.checkValue("www.example.com", "true", "^(https?|ftp)://[^\\s/$.?#].[^\\s]*$"));
        
        assertTrue(Section.checkValue("(123) 456-7890", "true", "^\\(?\\d{3}\\)?[-.\\s]?\\d{3}[-.\\s]?\\d{4}$"));
        assertFalse(Section.checkValue("123-45-7890", "true", "^\\(?\\d{3}\\)?[-.\\s]?\\d{3}[-.\\s]?\\d{4}$"));
        
        assertTrue(Section.checkValue("12345", "true", "^[1-9]\\d*$"));
        assertFalse(Section.checkValue("012345", "true", "^[1-9]\\d*$"));
        
        assertTrue(Section.checkValue("foo", "true", "\\b(?:foo|bar)\\b"));
        assertFalse(Section.checkValue("foobar", "true", "\\b(?:foo|bar)\\b"));
        
        assertTrue(Section.checkValue("This is a test", "true", "^(?!.*(\\bword\\b)).*$"));
        assertFalse(Section.checkValue("The word is here", "true", "^(?!.*(\\bword\\b)).*$"));
        
        assertTrue(Section.checkValue("12345-6789", "true", "\\b\\d{5}(?:-\\d{4})?\\b"));
        assertFalse(Section.checkValue("123456789", "true", "\\b\\d{5}(?:-\\d{4})?\\b"));
        
        assertTrue(Section.checkValue("", "true", "^$"));
        assertFalse(Section.checkValue("c", "true", "^$"));
        
        assertTrue(Section.checkValue("hello", "true", "^.+$"));
        assertFalse(Section.checkValue("", "true", "^.+$"));
    }
}
