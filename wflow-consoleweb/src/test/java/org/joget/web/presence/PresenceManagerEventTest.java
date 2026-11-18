package org.joget.web.presence;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;

/**
 * Verifies that a presence path taken from the Referer header cannot inject lines into the
 * server-sent event stream, and that the user list broadcast to subscribers is HTML escaped and
 * does not carry session ids.
 */
public class PresenceManagerEventTest {

    private static HttpServletRequest request(String referer) {
        HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
        Mockito.when(request.getHeader("referer")).thenReturn(referer);
        Mockito.when(request.getRequestURI()).thenReturn("/jw/web/presence");
        return request;
    }

    private static PresenceManager.UserEntry user(String username) {
        PresenceManager.UserEntry entry = new PresenceManager.UserEntry();
        entry.setUsername(username);
        return entry;
    }

    @Test
    public void legitimateRefererPathIsKept() {
        Assert.assertEquals("/jw/web/console/app/crm/1/builders",
                PresenceManager.getPath(request("http://localhost:8080/jw/web/console/app/crm/1/builders?x=1")));
    }

    @Test
    public void encodedLineBreaksStayEncoded() {
        String path = PresenceManager.getPath(request(
                "http://localhost/jw/a%0A%0Aevent:%20/jw/web/desktop%0Adata:%20%3Cimg%20src=x%20onerror=alert(1)%3E%0A%0A"));
        Assert.assertFalse("path must not contain a line feed: " + path, path.contains("\n"));
        Assert.assertFalse("path must not contain a carriage return: " + path, path.contains("\r"));
        Assert.assertFalse("path must not contain a decoded tag: " + path, path.contains("<"));
        Assert.assertEquals("/jw/a%0A%0Aevent:%20/jw/web/desktop%0Adata:%20%3Cimg%20src=x%20onerror=alert(1)%3E%0A%0A", path);
    }

    @Test
    public void missingOrMalformedRefererFallsBackToRequestUri() {
        Assert.assertEquals("/jw/web/presence", PresenceManager.getPath(request(null)));
        Assert.assertEquals("/jw/web/presence", PresenceManager.getPath(request("http://h/jw/a b<c")));
    }

    @Test
    public void eventNameRejectsControlCharacters() {
        Assert.assertTrue(PresenceManager.isValidEventName("/jw/web/desktop"));
        Assert.assertTrue(PresenceManager.isValidEventName("/jw/a%0Ab"));
        Assert.assertFalse(PresenceManager.isValidEventName(null));
        Assert.assertFalse(PresenceManager.isValidEventName(""));
        Assert.assertFalse(PresenceManager.isValidEventName("/jw/a\nevent: x"));
        Assert.assertFalse(PresenceManager.isValidEventName("/jw/a\revent: x"));
        Assert.assertFalse(PresenceManager.isValidEventName("/jw/a\u0000"));
    }

    @Test
    public void userListIsEscapedAndHasNoSessionId() {
        String html = PresenceManager.buildUserListHtml(Arrays.asList(user("admin"), user("x\"><img src=x onerror=alert(1)>\ndata: y")));
        Assert.assertTrue(html, html.contains("<span class=\"username\">admin</span>"));
        Assert.assertTrue(html, html.contains("title=\"admin\""));
        Assert.assertFalse("username must be escaped: " + html, html.contains("<img src=x"));
        Assert.assertFalse("username must not break out of the title attribute: " + html, html.contains("x\">"));
        Assert.assertTrue(html, html.contains("x&quot;&gt;&lt;img src=x onerror=alert(1)&gt; data: y"));
        Assert.assertFalse("data must stay on one line: " + html, html.contains("\n") || html.contains("\r"));
    }

    @Test
    public void userEntryRendersUsernameOnly() {
        Assert.assertEquals("<li class=\"user\"><img class=\"gravatar\" alt=\"gravatar\" data-lazysrc=\"//www.gravatar.com/avatar/default?d=identicon\""
                + " onError=\"this.onerror = '';this.style.visibility='hidden';\" title=\"admin\" /><span class=\"username\">admin</span></li>",
                PresenceManager.buildUserListHtml(Collections.singletonList(user("admin"))));
    }

    @Test
    public void emptyUserList() {
        Assert.assertEquals("", PresenceManager.buildUserListHtml(Collections.<PresenceManager.UserEntry>emptyList()));
    }
}
