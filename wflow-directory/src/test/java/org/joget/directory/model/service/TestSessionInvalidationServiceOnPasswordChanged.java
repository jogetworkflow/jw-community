package org.joget.directory.model.service;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import jakarta.servlet.http.HttpSession;
import org.joget.directory.dao.UserMetaDataDao;
import org.joget.directory.model.UserMetaData;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;

public class TestSessionInvalidationServiceOnPasswordChanged {

    private static final String VERSION_KEY = SessionInvalidationService.KEY_USER_SECURITY_VERSION;

    private ApplicationContext originalContext;
    private StaticApplicationContext context;
    private final FakeUserMetaDataDao userMetaDataDao = new FakeUserMetaDataDao();
    private final SessionInvalidationService service = new SessionInvalidationService();

    @BeforeEach
    public void setUp() {
        originalContext = DirectoryUtil.getApplicationContext();
        service.setUserMetaDataDao(userMetaDataDao);
    }

    @AfterEach
    public void tearDown() {
        new DirectoryUtil().setApplicationContext(originalContext);
        if (context != null) {
            context.close();
        }
    }

    @Test
    public void invalidatesOtherSessionsWhenPluginDirectoryManagerChangesPassword() {
        configureDirectoryManager(false, "cat");
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletRequest otherRequest = new MockHttpServletRequest();
        service.setupUserSession(request, "cat");
        service.setupUserSession(otherRequest, "cat");

        service.onPasswordChanged("cat", request);

        Assertions.assertEquals("2", service.getUserSecurityVersion("cat"));
        Assertions.assertEquals("2", request.getSession(false).getAttribute(VERSION_KEY));
        Assertions.assertEquals("1", otherRequest.getSession(false).getAttribute(VERSION_KEY));
        Assertions.assertTrue(service.validateUserSession("cat", request));
        Assertions.assertFalse(service.validateUserSession("cat", otherRequest));
    }

    @Test
    public void incrementsVersionWhenDefaultDirectoryManager() {
        // acting/current user ("someoneElse") deliberately differs from the target ("cat"), to isolate
        // the increment behaviour from the own-session-restamp behaviour covered by the next two tests.
        configureDirectoryManager(true, "someoneElse");
        MockHttpServletRequest request = new MockHttpServletRequest();

        service.onPasswordChanged("cat", request);

        UserMetaData data = userMetaDataDao.getUserMetaData("cat", VERSION_KEY);
        Assertions.assertNotNull(data, "the Default Directory Manager case must bump cat's security version so any other session logged in as cat fails SessionSecurityFilter's version check on its next request");
        Assertions.assertEquals("1", data.getValue());
    }

    @Test
    public void restampsOwnSessionWhenActingUserChangedTheirOwnPassword() {
        configureDirectoryManager(true, "cat"); // acting/current user is the target user, "cat"
        MockHttpServletRequest request = new MockHttpServletRequest();

        service.onPasswordChanged("cat", request);

        HttpSession session = request.getSession(false);
        Assertions.assertNotNull(session, "a session must have been created/touched while re-stamping");
        Assertions.assertEquals("1", session.getAttribute(VERSION_KEY), "the browser that just changed its own password must be re-stamped with the new version, so it is not logged out by its own action on its very next request");
    }

    @Test
    public void doesNotRestampWhenActingUserChangedSomeoneElsesPassword() {
        configureDirectoryManager(true, "admin"); // acting/current user is "admin", target is "cat"
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.getSession().setAttribute(VERSION_KEY, "admin-version");

        service.onPasswordChanged("cat", request);

        Assertions.assertEquals("1", service.getUserSecurityVersion("cat"));
        Assertions.assertEquals("admin-version", request.getSession(false).getAttribute(VERSION_KEY), "the administrator's existing session must retain its own version");
    }

    @Test
    public void doesNotThrowWhenRequestIsNull() {
        configureDirectoryManager(true, "cat");

        service.onPasswordChanged("cat", null);

        Assertions.assertNotNull(userMetaDataDao.getUserMetaData("cat", VERSION_KEY), "the version must still be bumped even with no request to re-stamp (e.g. a background/system-triggered password change)");
    }

    private void configureDirectoryManager(boolean isDefaultDirectoryManager, String currentUsername) {
        context = new StaticApplicationContext();
        context.getDefaultListableBeanFactory().registerSingleton( "directoryManager", new FakeDirectoryManagerProxy(isDefaultDirectoryManager));
        context.getDefaultListableBeanFactory().registerSingleton("workflowUserManager", new FakeWorkflowUserManager(currentUsername));
        context.refresh();
        new DirectoryUtil().setApplicationContext(context);
    }

    private static final class FakeDirectoryManagerProxy extends DirectoryManagerProxyImpl {
        private final DirectoryManager delegate;

        FakeDirectoryManagerProxy(boolean isDefaultDirectoryManager) {
            this.delegate = isDefaultDirectoryManager ? new DirectoryManagerImpl() : new LocalAccountDirectoryManager();
        }

        @Override
        public DirectoryManager getDirectoryManagerImpl() {
            return delegate;
        }
    }

    // Represents a plugin such as Sync LDAP that inherits local-account support.
    private static final class LocalAccountDirectoryManager extends DirectoryManagerImpl {
    }

    private static final class FakeWorkflowUserManager extends WorkflowUserManager {
        private final String currentUsername;

        FakeWorkflowUserManager(String currentUsername) {
            this.currentUsername = currentUsername;
        }

        @Override
        public String getCurrentUsername() {
            return currentUsername;
        }
    }

    private static final class FakeUserMetaDataDao implements UserMetaDataDao {
        private final Map<String, UserMetaData> store = new HashMap<String, UserMetaData>();

        private String key(String username, String metaKey) {
            return username + "::" + metaKey;
        }

        @Override
        public UserMetaData getUserMetaData(String username, String key) {
            return store.get(key(username, key));
        }

        @Override
        public Collection<UserMetaData> getUserMetaDatas(String username) {
            return Collections.emptyList();
        }

        @Override
        public Collection<UserMetaData> getUserMetaDataByKey(String key) {
            return Collections.emptyList();
        }

        @Override
        public Collection<UserMetaData> getUserMetaDataByKeyPrefix(String keyPrefix) {
            return Collections.emptyList();
        }

        @Override
        public Collection<UserMetaData> getUserMetaDatasByKeyValue(String key, String value) {
            return Collections.emptyList();
        }

        @Override
        public Collection<UserMetaData> getUserMetaDatasByUsernameKeyPrefix(String username, String keyPrefix) {
            return Collections.emptyList();
        }

        @Override
        public Boolean addUserMetaData(UserMetaData data) {
            store.put(key(data.getUsername(), data.getKey()), data);
            return true;
        }

        @Override
        public Boolean updateUserMetaData(UserMetaData data) {
            store.put(key(data.getUsername(), data.getKey()), data);
            return true;
        }

        @Override
        public Boolean deleteUserMetaData(String username, String key) {
            store.remove(key(username, key));
            return true;
        }

        @Override
        public Boolean deleteUserMetaDataByKey(String key) {
            return true;
        }

        @Override
        public Boolean deleteUserMetaDatas(String username) {
            return true;
        }

        @Override
        public Boolean deleteUserMetaDataByKeyPrefix(String keyPrefix) {
            return true;
        }

        @Override
        public Boolean deleteUserMetaDatasByUsernameKeyPrefix(String username, String keyPrefix) {
            return true;
        }
    }
}
