package org.joget.apps.app.model;

import java.util.HashMap;
import java.util.Map;
import org.joget.apps.datalist.service.DataListDecorator;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
class TestList {
    
    @Test
    void testListDecoratorGenerateLink() {
        //prepare data
        Map<String, String> rowObj = new HashMap<String, String>();
        rowObj.put("id", "123456");
        rowObj.put("firstName", "Jessey");
        rowObj.put("lastName", "Ho");
        
        //when without label
        String href= "?";
        String link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id", "id", "", "", "");
        assertEquals("", link);
        
        //when without href
        link = DataListDecorator.generateLink(rowObj, null, "_self", "d-2234-checkbox_id", "id", "Label", "", "");
        assertEquals("Label", link);
        
        //normal row action link with label
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id", "id", "Label", "", "");
        assertEquals("<a href=\"?d-2234-checkbox_id=123456\" target=\"_self\" class=\"\">Label</a>", link);
        
        //normal row action link with label & confirmation
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id", "id", "Label", "Are you sure?", "");
        assertEquals("<a href=\"?d-2234-checkbox_id=123456\" target=\"_self\" onclick=\"return dlConfirm(this, 'Are you sure?')\" class=\"\">Label</a>", link);

        //normal row action link with label & css class
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id", "id", "Label", "", "btn-primary btn-sm");
        assertEquals("<a href=\"?d-2234-checkbox_id=123456\" target=\"_self\" class=\"btn-primary btn-sm\">Label</a>", link);
        
        //normal row action link with label, confirmation & css class
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id", "id", "Label", "Are you sure?", "btn-primary btn-sm");
        assertEquals("<a href=\"?d-2234-checkbox_id=123456\" target=\"_self\" onclick=\"return dlConfirm(this, 'Are you sure?')\" class=\"btn-primary btn-sm\">Label</a>", link);
        
        //row action link with query string with label, confirmation & css class
        href= "?_listId=list_sublist&appVersion=1&_lid=f1&d-2234-ac=rowAction_1&d-2234-checkbox_id=5566";
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id", "id", "Label", "Are you sure?", "btn-primary btn-sm");
        assertEquals("<a href=\"?_listId=list_sublist&amp;appVersion=1&amp;_lid=f1&amp;d-2234-ac=rowAction_1&amp;d-2234-checkbox_id=123456\" target=\"_self\" onclick=\"return dlConfirm(this, 'Are you sure?')\" class=\"btn-primary btn-sm\">Label</a>", link);
        
        //row action link with url & query string with label, confirmation & css class
        href= "testinglink?_listId=list_sublist&appVersion=1&_lid=f1&d-2234-ac=rowAction_1&d-2234-checkbox_id=5566";
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id", "id", "Label", "Are you sure?", "btn-primary btn-sm");
        assertEquals("<a href=\"testinglink?_listId=list_sublist&amp;appVersion=1&amp;_lid=f1&amp;d-2234-ac=rowAction_1&amp;d-2234-checkbox_id=123456\" target=\"_self\" onclick=\"return dlConfirm(this, 'Are you sure?')\" class=\"btn-primary btn-sm\">Label</a>", link);

        //multiple hrefParam
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id;firstName;lastName", "id;firstName;lastName", "Label", "Are you sure?", "btn-primary btn-sm");
        assertEquals("<a href=\"testinglink?_listId=list_sublist&amp;firstName=Jessey&amp;lastName=Ho&amp;appVersion=1&amp;_lid=f1&amp;d-2234-ac=rowAction_1&amp;d-2234-checkbox_id=123456\" target=\"_self\" onclick=\"return dlConfirm(this, 'Are you sure?')\" class=\"btn-primary btn-sm\">Label</a>", link);
        
        //variable support
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id;custom", "id;{firstName} {lastName}", "Label", "Are you sure?", "btn-primary btn-sm");
        assertEquals("<a href=\"testinglink?_listId=list_sublist&amp;appVersion=1&amp;_lid=f1&amp;d-2234-ac=rowAction_1&amp;custom=Jessey+Ho&amp;d-2234-checkbox_id=123456\" target=\"_self\" onclick=\"return dlConfirm(this, 'Are you sure?')\" class=\"btn-primary btn-sm\">Label</a>", link);
        
        //target is popup
        href= "testinglink?d-2234-ac=rowAction_1";
        link = DataListDecorator.generateLink(rowObj, href, "popup", "d-2234-checkbox_id", "id", "Label", "Are you sure?", "btn-primary btn-sm");
        assertEquals("<a href=\"testinglink?d-2234-ac=rowAction_1&amp;d-2234-checkbox_id=123456\" onclick=\"return dlPopupAction(this, 'Are you sure?')\" class=\"btn-primary btn-sm\">Label</a>", link);
        
        //target is popup without confirmation
        link = DataListDecorator.generateLink(rowObj, href, "popup", "d-2234-checkbox_id", "id", "Label", "", "btn-primary btn-sm");
        assertEquals("<a href=\"testinglink?d-2234-ac=rowAction_1&amp;d-2234-checkbox_id=123456\" onclick=\"return dlPopupAction(this, '')\" class=\"btn-primary btn-sm\">Label</a>", link);
        
        //target is post
        link = DataListDecorator.generateLink(rowObj, href, "post", "d-2234-checkbox_id", "id", "Label", "Are you sure?", "btn-primary btn-sm");
        assertEquals("<a href=\"testinglink?d-2234-ac=rowAction_1&amp;d-2234-checkbox_id=123456\" onclick=\"return dlPostAction(this, 'Are you sure?')\" class=\"btn-primary btn-sm\">Label</a>", link);
       
        //target is post without confirmation
        link = DataListDecorator.generateLink(rowObj, href, "post", "d-2234-checkbox_id", "id", "Label", "", "btn-primary btn-sm");
        assertEquals("<a href=\"testinglink?d-2234-ac=rowAction_1&amp;d-2234-checkbox_id=123456\" onclick=\"return dlPostAction(this, '')\" class=\"btn-primary btn-sm\">Label</a>", link);
        

        // double parameter
        href = "http://www.joget.com?d-2234-checkbox_id=5566";
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id", "id", "Label", "", "");
        assertEquals("<a href=\"http://www.joget.com?d-2234-checkbox_id=123456\" target=\"_self\" class=\"\">Label</a>", link);
        
        // Merge query string correctly with http and query parameters
        href = "http://example.com/path?existing=1";
        link = DataListDecorator.generateLink(rowObj, href, "_self", "id", "id", "Label", "", "btn-sm");
        assertEquals("<a href=\"http://example.com/path?existing=1&amp;id=123456\" target=\"_self\" class=\"btn-sm\">Label</a>", link);

        // href with firstName
        href = "http://example.com/{firstName}";
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id", "id", "Label", "", "");
        assertEquals("<a href=\"http://example.com/Jessey?d-2234-checkbox_id=123456\" target=\"_self\" class=\"\">Label</a>", link);
        
        // JavaScript href handling
        href = "javascript:alert('hello')";
        link = DataListDecorator.generateLink(rowObj, href, "_self", "d-2234-checkbox_id", "id", "Label", "", "");
        assertEquals("<a href=\"javascript:alert('hello')?d-2234-checkbox_id=123456\" target=\"_self\" class=\"\">Label</a>", link);

        // Custom target value (not `_self`, `popup`, or `post`)
        href = "http://example.com";
        link = DataListDecorator.generateLink(rowObj, href, "newWindow", "d-2234-checkbox_id", "id", "Label", "", "btn-primary");
        assertEquals("<a href=\"http://example.com?d-2234-checkbox_id=123456\" target=\"newWindow\" class=\"btn-primary\">Label</a>", link);

        // hrefParam with URL already containing query parameters
        href = "http://example.com?existingParam=value";
        link = DataListDecorator.generateLink(rowObj, href, "_self", "id;firstName", "id;firstName", "Label", "", "");
        assertEquals("<a href=\"http://example.com?firstName=Jessey&amp;existingParam=value&amp;id=123456\" target=\"_self\" class=\"\">Label</a>", link);

        // hrefColumn with missing placeholders in rowObj
        link = DataListDecorator.generateLink(rowObj, href, "_self", "id;firstName;nonexistentColumn", "id;firstName;{nonexistentColumn}", "Label", "", "");
        assertEquals("<a href=\"http://example.com?nonexistentColumn=%7BnonexistentColumn%7D&amp;firstName=Jessey&amp;existingParam=value&amp;id=123456\" target=\"_self\" class=\"\">Label</a>", link);
        
        // hrefColumn and hrefColumn null
        href = "http://www.joget.com?d-2234-checkbox_id=5566";
        link = DataListDecorator.generateLink(rowObj, href, "_self", "", "", "Label", "", "btn-primary");
        assertEquals("<a href=\"http://www.joget.com?d-2234-checkbox_id=5566\" target=\"_self\" class=\"btn-primary\">Label</a>", link);
    }
}