package org.joget.apps.form.dao;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.SQLSyntaxErrorException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.cache.Cache;

import org.apache.commons.logging.Log;
import org.hibernate.HibernateException;
import org.hibernate.SessionFactory;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.mapping.Component;
import org.hibernate.mapping.PersistentClass;
import org.hibernate.mapping.Property;
import org.hibernate.mapping.RootClass;
import org.hibernate.mapping.Table;
import org.hibernate.tool.schema.spi.CommandAcceptanceException;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormColumnCache;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.apps.form.service.FormUtil;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1980 (team decision 2.3): a form table's DDL that failed is run again by the first request that
 * needs the table's session factory once its next retry is due, on the load and the store path,
 * instead of the factory and mapping built for it being kept as if the table matched them. The
 * retries back off: 1 minute after the failed attempt, then 5 minutes after the first retry failed,
 * then 30 minutes after the second failed; when the third fails, automatic retries stop with one
 * warning (developer decision 2026-11-13). Between retries, and after the stop, the cached factory
 * is used as for a table whose DDL worked, so a DDL that keeps failing runs once per due retry.
 *
 * <p>Drives the real {@code findSessionFactory}, {@code createSessionFactoryWithSingleFlight} and
 * {@code getSessionFactory}. Only writing the mapping and building its Metadata
 * ({@code createSessionFactory}) and the DDL itself ({@code internalUpdateSchema}) are replaced,
 * since they need a database; {@code realInternalUpdateSchema_marksTheKeyWhenTheSchemaToolThrows}
 * runs the real {@code internalUpdateSchema}. Time is a fake clock moved by {@link #advance}, so
 * no test sleeps.</p>
 */
public class FormSchemaUpdateRetryTest {

    private static final String TABLE = "app_fd_T2085RACE";
    private static final String STORE_ENTITY = FormDataDaoImpl.FORM_PREFIX_ENTITY + "retry1980";
    /** The retry delays the developer decided on, in seconds: 1, 5 and 30 minutes. */
    private static final long[] DELAYS = {60, 5 * 60, 30 * 60};
    private static final long ONE_DAY = 24 * 60 * 60;
    /** A phrase of the warning logged when the retries stop. */
    private static final String STOP_WARNING = "no longer retried automatically";

    @TempDir
    Path mappingDir;

    /** The stop warning names the profile; set one, as a request does. */
    @BeforeEach
    public void setProfile() {
        HostManager.setCurrentProfile("p1980");
    }

    @AfterEach
    public void resetProfile() {
        HostManager.resetProfile();
    }

    @Test
    public void loadPath_failedDdlIsRetriedOnceTheFirstDelayHasPassed_andThenKept() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = 1;

        SessionFactory first = load(dao);
        assertSame(first, load(dao), "before the retry is due the cached factory is used");
        advance(dao, DELAYS[0]);
        SessionFactory second = load(dao);
        advance(dao, DELAYS[1]);
        SessionFactory third = load(dao);

        assertEquals(2, dao.ddlRuns.get(), "the failed DDL must run again once the first delay has passed, and only then");
        assertEquals(2, dao.builds.get());
        assertNotSame(first, second, "the factory built for the failed DDL must be replaced");
        assertTrue(first.isClosed(), "the replaced factory must be closed");
        assertSame(second, third, "once the DDL worked, the factory is kept as before");
        assertFalse(second.isClosed());
    }

    @Test
    public void loadPath_successfulDdlCausesNoRebuild() {
        RetryDao dao = wire(new RetryDao(mappingDir));

        SessionFactory first = load(dao);
        for (int i = 0; i < 5; i++) {
            advance(dao, ONE_DAY);
            assertSame(first, load(dao));
        }

        assertEquals(1, dao.builds.get());
        assertEquals(1, dao.ddlRuns.get());
        assertFalse(first.isClosed());
    }

    @Test
    public void storePath_failedDdlIsRetriedOnceTheFirstDelayHasPassed_andThenKept() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = 1;
        FormRowSet rowSet = rowSet("field1", "field2");

        SessionFactory first = store(dao, rowSet);
        assertSame(first, store(dao, rowSet), "before the retry is due the cached factory is used");
        advance(dao, DELAYS[0]);
        SessionFactory second = store(dao, rowSet);
        advance(dao, DELAYS[1]);
        SessionFactory third = store(dao, rowSet);

        assertEquals(2, dao.ddlRuns.get());
        assertEquals(2, dao.builds.get());
        assertNotSame(first, second);
        assertTrue(first.isClosed());
        assertSame(second, third);
    }

    @Test
    public void storePath_successfulDdlCausesNoRebuild() {
        RetryDao dao = wire(new RetryDao(mappingDir));
        FormRowSet rowSet = rowSet("field1", "field2");

        SessionFactory first = store(dao, rowSet);
        for (int i = 0; i < 5; i++) {
            advance(dao, ONE_DAY);
            assertSame(first, store(dao, rowSet));
        }

        assertEquals(1, dao.builds.get());
        assertEquals(1, dao.ddlRuns.get());
    }

    @Test
    public void loadPath_failingDdlIsRetriedAfter1Then5Then30Minutes_thenNoMore() {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;

        assertBackoffThenStop(dao, () -> load(dao));
    }

    @Test
    public void storePath_failingDdlIsRetriedAfter1Then5Then30Minutes_thenNoMore() {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;
        FormRowSet rowSet = rowSet("field1", "field2");

        assertBackoffThenStop(dao, () -> store(dao, rowSet));
    }

    /**
     * The first call fails its DDL. Each retry is not due one second before its delay, runs once
     * when the delay has passed, and replaces the factory. After the third retry failed, the last
     * factory is kept, open, for days.
     */
    private static void assertBackoffThenStop(RetryDao dao, java.util.function.Supplier<SessionFactory> call) {
        call.get();
        assertEquals(1, dao.ddlRuns.get(), "precondition: the first build ran the DDL");
        for (int retry = 0; retry < DELAYS.length; retry++) {
            String which = "retry " + (retry + 1) + " (delay " + DELAYS[retry] + " s)";
            advance(dao, DELAYS[retry] - 1);
            SessionFactory before = call.get();
            assertEquals(retry + 1, dao.ddlRuns.get(), which + " must not run 1 s before it is due");
            advance(dao, 1);
            SessionFactory retried = call.get();
            assertEquals(retry + 2, dao.ddlRuns.get(), which + " must run once it is due");
            assertNotSame(before, retried, which + " must replace the factory");
            assertTrue(before.isClosed(), which + " must close the factory it replaced");
            assertSame(retried, call.get(), which + " runs once");
            assertEquals(retry + 2, dao.ddlRuns.get(), which + " runs once");
        }
        SessionFactory last = call.get();
        for (int day = 0; day < 10; day++) {
            advance(dao, ONE_DAY);
            assertSame(last, call.get(), "after the retries stopped the cached factory is used");
        }
        assertEquals(1 + DELAYS.length, dao.ddlRuns.get(), "the first attempt and 3 retries, then no more");
        assertEquals(DELAYS.length, dao.claims.get());
        assertFalse(last.isClosed(), "the factory in use after the stop stays open");
    }

    @Test
    public void oneWarningWhenTheRetriesStop_namingTheTableAndTheProfile() {
        RecordingLog.start();
        try {
            RetryDao dao = wire(new RetryDao(mappingDir));
            dao.failingDdlRuns = Integer.MAX_VALUE;

            load(dao);
            advance(dao, DELAYS[0]);
            load(dao);
            advance(dao, DELAYS[1]);
            load(dao);
            assertEquals(0, RecordingLog.warnings(STOP_WARNING).size(), "no stop warning while a retry is left");
            advance(dao, DELAYS[2]);
            load(dao);

            List<String> warnings = RecordingLog.warnings(STOP_WARNING);
            assertEquals(1, warnings.size(), "one warning when the last retry failed: " + warnings);
            assertTrue(warnings.get(0).contains("[" + TABLE + "]"), "names the table: " + warnings.get(0));
            assertTrue(warnings.get(0).contains("[p1980]"), "names the profile: " + warnings.get(0));
            assertTrue(warnings.get(0).contains("Saving the form or importing the app runs it again"),
                    "says how to run it again: " + warnings.get(0));
            for (int day = 0; day < 3; day++) {
                advance(dao, ONE_DAY);
                load(dao);
            }
            assertEquals(1, RecordingLog.warnings(STOP_WARNING).size(), "the warning is logged once");
        } finally {
            RecordingLog.stop();
        }
    }

    @Test
    public void ddlThatThrowsClosesItsFactory_andIsRetriedEvenThoughItsMappingFileExists() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = 1;
        dao.throwOnFailure = true;

        assertThrows(HibernateException.class, () -> load(dao));
        assertTrue(dao.built.get(0).isClosed(), "a factory that is not cached must not be left open");
        assertTrue(new File(mappingDir.toFile(), TABLE + ".hbm.xml").exists(),
                "precondition: the mapping file was written before the DDL ran");

        // Without the retry, a request after the delay would find that mapping file unchanged and
        // build the factory from it without running the DDL at all.
        advance(dao, DELAYS[0]);
        SessionFactory second = load(dao);

        assertEquals(2, dao.ddlRuns.get());
        assertSame(dao.built.get(1), second);
        assertFalse(second.isClosed());
    }

    @Test
    public void realInternalUpdateSchema_marksTheKeyWhenTheSchemaToolThrows() throws Exception {
        FormDataDaoImpl dao = new FormDataDaoImpl();
        // The table check passes (deep stubs answer the query with an empty list); SchemaUpdate
        // then throws on the mocked Metadata, which internalUpdateSchema catches and logs.
        SessionFactory sf = mock(SessionFactory.class, RETURNS_DEEP_STUBS);
        Metadata metadata = mock(Metadata.class);
        when(metadata.buildSessionFactory()).thenReturn(sf);
        inject(dao, "formSessionFactoryCache", mapCache());
        inject(dao, "formPersistentClassCache", mapCache());

        dao.getSessionFactory(TABLE, "real-ddl-key", FormDataDaoImpl.ACTION_TYPE_STORE, metadata, true);

        assertTrue(failedKeys(dao).containsKey("real-ddl-key"));
    }

    @Test
    public void loadPath_noRebuildBeforeTheFirstRetryIsDue() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;

        SessionFactory first = load(dao);
        for (int i = 0; i < 5; i++) {
            advance(dao, 11);
            assertSame(first, load(dao), "before the retry is due the cached factory must be used, as for an unmarked key");
        }

        assertEquals(1, dao.builds.get(), "no rebuild before the retry is due");
        assertEquals(1, dao.ddlRuns.get(), "no DDL run before the retry is due");
        assertEquals(0, dao.claims.get());
        assertFalse(first.isClosed(), "the cached factory must not be closed before the retry is due");
        assertTrue(failedKeys(dao).containsKey(loadKey(dao)), "the key stays marked for the retry");
    }

    @Test
    public void storePath_noRebuildBeforeTheFirstRetryIsDue() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;
        FormRowSet rowSet = rowSet("field1", "field2");

        SessionFactory first = store(dao, rowSet);
        for (int i = 0; i < 5; i++) {
            advance(dao, 11);
            assertSame(first, store(dao, rowSet));
        }

        assertEquals(1, dao.builds.get());
        assertEquals(1, dao.ddlRuns.get());
        assertFalse(first.isClosed());
    }

    @Test
    public void everyDueRetryIsClaimedByExactlyOneOfConcurrentCallers() throws Exception {
        int callers = 4;
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;
        BarrierMarkMap marks = new BarrierMarkMap(callers);
        inject(dao, "formSchemaUpdateFailedKeys", marks);

        load(dao);
        assertTrue(marks.containsKey(loadKey(dao)), "precondition: the failed DDL marked the key");
        for (int retry = 0; retry < DELAYS.length; retry++) {
            advance(dao, DELAYS[retry]);
            // All callers read the due state before any of them claims it: the worst interleaving
            // for a check-then-act claim.
            marks.armed = true;
            int claimsBefore = dao.claims.get();
            int ddlBefore = dao.ddlRuns.get();

            CountDownLatch start = new CountDownLatch(1);
            List<AtomicReference<Object>> results = new ArrayList<AtomicReference<Object>>();
            List<Thread> threads = new ArrayList<Thread>();
            for (int t = 0; t < callers; t++) {
                AtomicReference<Object> result = new AtomicReference<Object>();
                results.add(result);
                Thread thread = new Thread(() -> {
                    try {
                        start.await();
                        result.set(load(dao));
                    } catch (Throwable e) {
                        result.set(e);
                    }
                });
                threads.add(thread);
                thread.start();
            }
            start.countDown();
            for (Thread thread : threads) {
                thread.join(TimeUnit.SECONDS.toMillis(30));
                assertFalse(thread.isAlive(), "a caller did not finish");
            }

            assertFalse(marks.armed, "precondition: all callers read the due state");
            for (AtomicReference<Object> result : results) {
                if (!(result.get() instanceof SessionFactory)) {
                    fail("a caller did not get a session factory: " + result.get());
                }
            }
            assertEquals(claimsBefore + 1, dao.claims.get(), "retry " + (retry + 1) + ": exactly one caller may claim it");
            assertEquals(ddlBefore + 1, dao.ddlRuns.get(), "retry " + (retry + 1) + ": one DDL run");
        }
    }

    @Test
    public void retryStateIsComparedByIdentity() throws Exception {
        // The claim's compare-and-replace relies on it: see SchemaUpdateRetryState.
        assertEquals(Object.class, FormDataDaoImpl.SchemaUpdateRetryState.class
                .getMethod("equals", Object.class).getDeclaringClass());
    }

    /**
     * The claimed retry closed the cached factory, so when its own build fails before the DDL runs
     * (for example the mapping lock timed out), the next request builds the factory again and runs
     * the DDL. That failure counts as the claimed retry: the backoff neither skips nor restarts.
     */
    @Test
    public void retryWhoseBuildFailsBeforeItsDdl_isRunByTheNextRequest_andCountsOnce() {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;

        load(dao);
        advance(dao, DELAYS[0]);
        dao.failingBuildsBeforeDdl = 1;
        assertThrows(HibernateException.class, () -> load(dao), "precondition: the claimed build fails before its DDL");
        assertEquals(1, dao.ddlRuns.get());
        assertEquals(1, dao.claims.get());

        load(dao);
        assertEquals(2, dao.ddlRuns.get(), "the next request runs the DDL of the first retry");
        advance(dao, DELAYS[1] - 1);
        load(dao);
        assertEquals(2, dao.ddlRuns.get(), "the second retry is not due before its own delay");
        advance(dao, 1);
        load(dao);
        assertEquals(3, dao.ddlRuns.get(), "the second retry runs 5 minutes after the first failed");
        advance(dao, DELAYS[2]);
        load(dao);
        advance(dao, ONE_DAY);
        load(dao);
        assertEquals(1 + DELAYS.length, dao.ddlRuns.get(), "3 retries ran their DDL, then the stop");
        assertEquals(DELAYS.length, dao.claims.get());
    }

    @Test
    public void successfulRetryClearsTheMark() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = 2;

        load(dao);
        advance(dao, DELAYS[0]);
        load(dao);
        assertTrue(failedKeys(dao).containsKey(loadKey(dao)), "precondition: the failed retry kept the mark");
        advance(dao, DELAYS[1]);
        SessionFactory retried = load(dao);

        assertFalse(failedKeys(dao).containsKey(loadKey(dao)), "a successful build clears the mark");
        for (int day = 0; day < 3; day++) {
            advance(dao, ONE_DAY);
            assertSame(retried, load(dao));
        }
        assertEquals(3, dao.builds.get());
        assertEquals(3, dao.ddlRuns.get());
    }

    @Test
    public void afterASuccessfulRetry_aLaterFailureStartsAt1MinuteAgain() {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = 2;
        load(dao);
        advance(dao, DELAYS[0]);
        load(dao);
        advance(dao, DELAYS[1]);
        load(dao);
        assertEquals(3, dao.ddlRuns.get(), "precondition: the second retry worked");

        // a later mapping change whose DDL fails
        dao.failingDdlRuns = Integer.MAX_VALUE;
        dao.columns = Arrays.asList("field1", "field2", "field3");
        load(dao);
        assertEquals(4, dao.ddlRuns.get(), "precondition: the changed mapping ran its DDL");
        advance(dao, DELAYS[0]);
        load(dao);

        assertEquals(5, dao.ddlRuns.get(), "the backoff starts again at 1 minute, not where it stopped");
    }

    @Test
    public void mappingChangeAfterTheStop_runsItsDdl_andStartsTheBackoffAgain() {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;
        stopRetries(dao, () -> load(dao));

        dao.columns = Arrays.asList("field1", "field2", "field3");
        load(dao);
        assertEquals(5, dao.ddlRuns.get(), "a changed mapping runs its DDL at once, also after the stop");
        advance(dao, DELAYS[0]);
        load(dao);

        assertEquals(6, dao.ddlRuns.get(), "the backoff starts again at 1 minute");
    }

    @Test
    public void clearFormTableCacheClearsTheMark_soTheNextRequestRetriesAtOnce() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = 1;
        load(dao);

        dao.clearFormTableCache(TABLE.substring(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME.length()));

        assertFalse(failedKeys(dao).containsKey(loadKey(dao)));
        load(dao);
        assertEquals(2, dao.ddlRuns.get(), "the DDL runs again at once, before the retry is due");
    }

    @Test
    public void clearFormCacheClearsTheMark_soTheNextRequestRetriesAtOnce() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = 1;
        load(dao);

        dao.clearFormCache(retryForm());

        assertFalse(failedKeys(dao).containsKey(loadKey(dao)));
        load(dao);
        assertEquals(2, dao.ddlRuns.get(), "the DDL runs again at once, before the retry is due");
    }

    @Test
    public void clearCacheClearsTheMark_soTheNextStoreRequestRetriesAtOnce() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = 1;
        FormRowSet rowSet = rowSet("field1", "field2");
        store(dao, rowSet);
        assertFalse(failedKeys(dao).isEmpty(), "precondition: the failed DDL marked the key");

        dao.clearCache();

        assertTrue(failedKeys(dao).isEmpty());
        store(dao, rowSet);
        assertEquals(2, dao.ddlRuns.get(), "the DDL runs again at once, before the retry is due");
    }

    /**
     * A form save ({@code clearFormCache}) and an app import or ERD save ({@code clearFormTableCache})
     * delete the table's mapping file, so after the stop the next load runs the DDL at once, and a
     * failure starts the backoff again at 1 minute.
     */
    @Test
    public void formSaveOrTableClearAfterTheStop_runsTheDdlAtOnce_andStartsTheBackoffAgain() throws Exception {
        Map<String, Consumer<RetryDao>> clearPaths = new java.util.LinkedHashMap<String, Consumer<RetryDao>>();
        clearPaths.put("clearFormCache (form save)", dao -> dao.clearFormCache(retryForm()));
        clearPaths.put("clearFormTableCache (app import, ERD save)",
                dao -> dao.clearFormTableCache(TABLE.substring(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME.length())));
        int round = 0;
        for (Map.Entry<String, Consumer<RetryDao>> clearPath : clearPaths.entrySet()) {
            RetryDao dao = wire(new RetryDao(Files.createDirectories(mappingDir.resolve("clear" + round++))));
            dao.failingDdlRuns = Integer.MAX_VALUE;
            stopRetries(dao, () -> load(dao));

            clearPath.getValue().accept(dao);
            assertFalse(failedKeys(dao).containsKey(loadKey(dao)), clearPath.getKey() + ": clears the mark");
            load(dao);
            assertEquals(5, dao.ddlRuns.get(), clearPath.getKey() + ": the next request runs the DDL at once");
            advance(dao, DELAYS[0]);
            load(dao);
            assertEquals(6, dao.ddlRuns.get(), clearPath.getKey() + ": the backoff starts again at 1 minute");
        }
    }

    /**
     * {@code clearCache} clears every mark. The store path always builds with DDL after it; the
     * load path builds from the mapping file it keeps, without DDL, as before #1980.
     */
    @Test
    public void clearCacheAfterTheStop_clearsTheMark_andTheNextStoreRunsTheDdl_andStartsTheBackoffAgain() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;
        FormRowSet rowSet = rowSet("field1", "field2");
        stopRetries(dao, () -> store(dao, rowSet));

        dao.clearCache();

        assertTrue(failedKeys(dao).isEmpty(), "clears every mark");
        store(dao, rowSet);
        assertEquals(5, dao.ddlRuns.get(), "the next store request runs the DDL at once");
        advance(dao, DELAYS[0]);
        store(dao, rowSet);
        assertEquals(6, dao.ddlRuns.get(), "the backoff starts again at 1 minute");
    }

    @Test
    public void indexOnlyFailuresAreNeverMarked_andMixedFailuresAre() throws Exception {
        RecordingLog.start();
        try {
            RetryDao dao = wire(new RetryDao(mappingDir));
            dao.failingDdlRuns = Integer.MAX_VALUE;
            dao.collectedErrors = Collections.singletonList(ddlError("create index idx_a on " + TABLE + " (c_field1)"));

            SessionFactory first = load(dao);
            for (int day = 0; day < 3; day++) {
                advance(dao, ONE_DAY);
                assertSame(first, load(dao));
            }
            assertFalse(failedKeys(dao).containsKey(loadKey(dao)), "an index-only failure must not mark the key");
            assertEquals(1, dao.ddlRuns.get(), "an index-only failure is not retried");
            assertEquals(1, RecordingLog.warnings("create index idx_a").size(), "it is logged once, as a warning");

            RetryDao mixed = wire(new RetryDao(Files.createDirectories(mappingDir.resolve("mixed"))));
            mixed.failingDdlRuns = Integer.MAX_VALUE;
            mixed.collectedErrors = Arrays.asList(ddlError("create index idx_a on " + TABLE + " (c_field1)"),
                    ddlError("alter table " + TABLE + " add column c_field2 longtext"));
            load(mixed);
            advance(mixed, DELAYS[0]);
            load(mixed);
            assertEquals(2, mixed.ddlRuns.get(), "a failure that is not only an index failure is retried");
        } finally {
            RecordingLog.stop();
        }
    }

    /**
     * A caller that took the cached factory just before the retry closed it must not remove the
     * provenance of the factory the retry published (review of note 55427, finding 4). It reaches
     * the "changes" path because the record it finds no longer describes its own, closed factory.
     * When it removed whatever record was filed under the key, the next caller found the new
     * factory unverifiable, closed it and built it again, with DDL: two or more DDL runs per due
     * retry under concurrent load.
     */
    @Test
    public void callerHoldingTheFactoryTheRetryClosed_leavesTheNewFactorysProvenance_soTheRetryRunsTheDdlOnce() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;
        SessionFactory first = load(dao);
        advance(dao, DELAYS[0]);

        SessionFactory late = lateCallerAcrossTheRetry(dao, false, null, null);
        SessionFactory retried = dao.built.get(1);
        assertSame(retried, late, "precondition: the late caller gets the factory the retry built");
        assertTrue(first.isClosed(), "precondition: the retry closed the factory the late caller held");

        SessionFactory next = load(dao);

        assertSame(retried, next, "the factory the retry built must be kept");
        assertFalse(retried.isClosed(), "the factory the retry built must not be closed");
        assertEquals(2, dao.ddlRuns.get(), "one DDL run for the first build and one for the due retry, no more");
        assertEquals(2, dao.builds.get());
    }

    /**
     * As above, for a late caller that cannot read the mapping file, because the retry is rewriting
     * it, and so takes the "PersistentClass could not be resolved" path.
     */
    @Test
    public void callerThatCannotResolveTheMappingAcrossTheRetry_leavesTheNewFactorysProvenance() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;
        load(dao);
        advance(dao, DELAYS[0]);
        Path mappingFile = mappingDir.resolve(TABLE + ".hbm.xml");
        Path hidden = mappingDir.resolve("hidden.xml");

        SessionFactory late = lateCallerAcrossTheRetry(dao, false, null, () -> hideMapping(dao, mappingFile, hidden));
        move(hidden, mappingFile);
        SessionFactory retried = dao.built.get(1);
        assertSame(retried, late, "precondition: the late caller gets the factory the retry built");

        SessionFactory next = load(dao);

        assertSame(retried, next, "the factory the retry built must be kept");
        assertFalse(retried.isClosed());
        assertEquals(2, dao.ddlRuns.get(), "one DDL run for the first build and one for the due retry, no more");
    }

    /**
     * As above, for a late caller that read its own factory's provenance record before the retry
     * ran: it may remove that record, but not the one the retry filed under the same key.
     */
    @Test
    public void callerWithItsOwnRecordAcrossTheRetry_removesOnlyThatRecord() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;
        load(dao);
        Path mappingFile = mappingDir.resolve(TABLE + ".hbm.xml");
        Path hidden = mappingDir.resolve("hidden.xml");

        // The late caller reads the factory and its record and passes the retry check while the
        // retry is not yet due; the retry becomes due while it waits.
        SessionFactory late = lateCallerAcrossTheRetry(dao, true, () -> advance(dao, DELAYS[0]),
                () -> hideMapping(dao, mappingFile, hidden));
        move(hidden, mappingFile);
        SessionFactory retried = dao.built.get(1);
        assertSame(retried, late, "precondition: the late caller gets the factory the retry built");

        SessionFactory next = load(dao);

        assertSame(retried, next, "the factory the retry built must be kept");
        assertFalse(retried.isClosed());
        assertEquals(2, dao.ddlRuns.get(), "one DDL run for the first build and one for the due retry, no more");
    }

    /**
     * The claimant of a due retry must not remove the provenance of a factory another caller built
     * while the claimant was closing the old one (review round 2 of note 55427, finding 1). When it
     * removed whatever record was filed under the key, the next caller found the new factory
     * unverifiable, closed it and built it again, with DDL.
     */
    @Test
    public void claimantThatResumesAfterAnotherCallerRanTheRetry_leavesTheNewFactorysProvenance_soTheRetryRunsItsDdlOnce() throws Exception {
        RetryDao dao = wire(new RetryDao(mappingDir));
        dao.failingDdlRuns = Integer.MAX_VALUE;
        load(dao);
        advance(dao, DELAYS[0]);

        SessionFactory retried = claimantStalledInCloseWhileAnotherCallerRunsTheRetry(dao);
        SessionFactory next = load(dao);
        advance(dao, DELAYS[0]);
        load(dao);

        assertSame(retried, next, "the factory the retry built must be kept");
        assertFalse(retried.isClosed(), "the factory the retry built must not be closed");
        assertEquals(2, dao.ddlRuns.get(),
                "one DDL run for the first build and one for the due retry; the second retry is due only 5 minutes after the first failed");
    }

    /**
     * As above at the third retry: a second DDL run there would not follow a claim, so it would
     * start the delays again and log a second stop warning.
     */
    @Test
    public void claimantThatResumesAfterAnotherCallerRanTheThirdRetry_stillOneStopWarning_andNoMoreDdl() throws Exception {
        RecordingLog.start();
        try {
            RetryDao dao = wire(new RetryDao(mappingDir));
            dao.failingDdlRuns = Integer.MAX_VALUE;
            load(dao);
            advance(dao, DELAYS[0]);
            load(dao);
            advance(dao, DELAYS[1]);
            load(dao);
            advance(dao, DELAYS[2]);
            claimantStalledInCloseWhileAnotherCallerRunsTheRetry(dao);
            assertEquals(1, RecordingLog.warnings(STOP_WARNING).size(), "precondition: the third retry failed and the retries stopped");

            load(dao);
            for (long delay : DELAYS) {
                advance(dao, delay);
                load(dao);
            }
            for (int day = 0; day < 10; day++) {
                advance(dao, ONE_DAY);
                load(dao);
            }

            assertEquals(1, RecordingLog.warnings(STOP_WARNING).size(), "exactly one stop warning");
            assertEquals(1 + DELAYS.length, dao.ddlRuns.get(), "the first attempt and 3 retries, then no more");
        } finally {
            RecordingLog.stop();
        }
    }

    /**
     * The interleaving at the retry claim in {@code findSessionFactory}: the claimant (T1) claims the
     * due retry and closes the cached factory S1. Hibernate's {@code SessionFactoryImpl.close()}
     * marks the factory closed before it runs its observers and destroys its service registry, so
     * S1 reports closed while T1 is still inside {@code close()}; the mock does the same and then
     * holds T1 there. Meanwhile this thread (T2) reads S1 with its valid record, finds no mapping
     * change, sees S1 closed, builds S2 with the retry's DDL and publishes S2 and its record. T1
     * then resumes, and its single-flight double-check returns S2 without DDL. Returns S2.
     */
    private static SessionFactory claimantStalledInCloseWhileAnotherCallerRunsTheRetry(RetryDao dao) throws Exception {
        SessionFactory s1 = cachedFactory(dao, loadKey(dao));
        assertTrue(s1 != null && !s1.isClosed(), "precondition: an open cached factory");
        AtomicBoolean closed = new AtomicBoolean(false);
        AtomicReference<Thread> claimant = new AtomicReference<Thread>();
        CountDownLatch inClose = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        when(s1.isClosed()).thenAnswer(inv -> closed.get());
        doAnswer(inv -> {
            closed.set(true);
            if (Thread.currentThread() == claimant.get()) {
                inClose.countDown();
                assertTrue(resume.await(30, TimeUnit.SECONDS), "the claimant was not resumed");
            }
            return null;
        }).when(s1).close();

        AtomicReference<Object> claimantResult = new AtomicReference<Object>();
        Thread t1 = new Thread(() -> {
            try {
                claimantResult.set(load(dao));
            } catch (Throwable e) {
                claimantResult.set(e);
            }
        }, "T1-claimant");
        claimant.set(t1);
        int claimsBefore = dao.claims.get();
        int ddlBefore = dao.ddlRuns.get();
        t1.start();
        SessionFactory s2;
        try {
            assertTrue(inClose.await(30, TimeUnit.SECONDS), "the claimant did not reach S1.close()");
            assertEquals(claimsBefore + 1, dao.claims.get(), "precondition: T1 claimed the due retry");
            assertEquals(ddlBefore, dao.ddlRuns.get(), "precondition: no DDL yet");

            s2 = load(dao);
            assertSame(dao.built.get(dao.built.size() - 1), s2, "precondition: T2 built S2");
            assertEquals(ddlBefore + 1, dao.ddlRuns.get(), "precondition: T2 ran the retry's DDL");
            assertSame(s2, provenanceRecord(dao, loadKey(dao)).sf, "precondition: S2's record is filed before T1 resumes");
        } finally {
            // also when a precondition failed, so T1 does not outlive this test
            resume.countDown();
            t1.join(TimeUnit.SECONDS.toMillis(30));
        }
        assertFalse(t1.isAlive(), "the claimant did not finish");
        if (!(claimantResult.get() instanceof SessionFactory)) {
            fail("the claimant did not get a session factory: " + claimantResult.get());
        }
        assertSame(s2, claimantResult.get(), "precondition: T1's double-check returned S2, without a DDL run of its own");
        return s2;
    }

    /** The factory cached under {@code key}. */
    private static SessionFactory cachedFactory(FormDataDaoImpl dao, String key) {
        try {
            java.lang.reflect.Field field = FormDataDaoImpl.class.getDeclaredField("formSessionFactoryCache");
            field.setAccessible(true);
            return (SessionFactory) ((Cache) field.get(dao)).get(key);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The provenance record filed under {@code key}. */
    @SuppressWarnings("unchecked")
    private static FormDataDaoImpl.SessionFactoryProvenance provenanceRecord(FormDataDaoImpl dao, String key) {
        try {
            java.lang.reflect.Field field = FormDataDaoImpl.class.getDeclaredField("formSessionFactorySourceCache");
            field.setAccessible(true);
            return ((Map<String, FormDataDaoImpl.SessionFactoryProvenance>) field.get(dao)).get(key);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * What a caller sees while the retry rewrites the mapping file: no cached PersistentClass and
     * no readable file.
     */
    private static void hideMapping(RetryDao dao, Path mappingFile, Path hidden) {
        persistentClassCache(dao).remove(dao.getPersistentClassCacheKey(TABLE));
        move(mappingFile, hidden);
    }

    /**
     * Runs a caller that waits after reading the cached factory (or, with
     * {@code pauseBeforePersistentClassRead}, after reading the factory and its record and
     * checking for a due retry), while this thread runs {@code beforeRetry} and then the due retry
     * to the end. Then runs {@code beforeResume} and lets the caller finish. Returns its factory.
     */
    private static SessionFactory lateCallerAcrossTheRetry(RetryDao dao, boolean pauseBeforePersistentClassRead,
            Runnable beforeRetry, Runnable beforeResume) throws Exception {
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch retryDone = new CountDownLatch(1);
        AtomicReference<Thread> lateThread = new AtomicReference<Thread>();
        AtomicReference<Object> lateResult = new AtomicReference<Object>();
        Runnable pause = () -> {
            if (Thread.currentThread() == lateThread.get() && paused.getCount() > 0) {
                paused.countDown();
                try {
                    assertTrue(retryDone.await(30, TimeUnit.SECONDS), "the retry did not finish");
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        if (pauseBeforePersistentClassRead) {
            dao.beforePersistentClassCacheGet = pause;
        } else {
            dao.afterSessionFactoryCacheGet = pause;
        }
        Thread late = new Thread(() -> {
            try {
                lateResult.set(load(dao));
            } catch (Throwable e) {
                lateResult.set(e);
            }
        });
        lateThread.set(late);
        late.start();
        assertTrue(paused.await(30, TimeUnit.SECONDS), "the late caller did not reach its pause");

        if (beforeRetry != null) {
            beforeRetry.run();
        }
        int claimsBefore = dao.claims.get();
        load(dao);
        assertEquals(claimsBefore + 1, dao.claims.get(), "precondition: this call ran the due retry");
        if (beforeResume != null) {
            beforeResume.run();
        }
        retryDone.countDown();
        late.join(TimeUnit.SECONDS.toMillis(30));
        assertFalse(late.isAlive(), "the late caller did not finish");
        dao.afterSessionFactoryCacheGet = null;
        dao.beforePersistentClassCacheGet = null;
        if (!(lateResult.get() instanceof SessionFactory)) {
            fail("the late caller did not get a session factory: " + lateResult.get());
        }
        return (SessionFactory) lateResult.get();
    }

    private static void move(Path from, Path to) {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ fixture

    /**
     * Counts builds and DDL runs; the first {@code failingDdlRuns} DDL runs fail. Its retry clock
     * is {@link #clock}, moved by {@link FormSchemaUpdateRetryTest#advance}.
     */
    private static class RetryDao extends FormDataDaoImpl {
        final AtomicInteger builds = new AtomicInteger();
        final AtomicInteger ddlRuns = new AtomicInteger();
        final AtomicInteger claims = new AtomicInteger();
        final AtomicLong clock = new AtomicLong(TimeUnit.DAYS.toNanos(1000));
        final List<SessionFactory> built = Collections.synchronizedList(new ArrayList<SessionFactory>());
        final Path mappingDir;
        volatile int failingDdlRuns;
        boolean throwOnFailure;
        /** Builds that fail before their DDL runs, as when the mapping lock times out. */
        volatile int failingBuildsBeforeDdl;
        /**
         * When set, a failing DDL run reports these collected errors through the real
         * {@code logSchemaErrors}, as {@code internalUpdateSchema} does.
         */
        volatile List<CommandAcceptanceException> collectedErrors;
        /** The form's columns. */
        volatile List<String> columns = Arrays.asList("field1", "field2");
        /** Runs after every read of the session factory cache, on the reading thread. */
        volatile Runnable afterSessionFactoryCacheGet;
        /** Runs before every read of the PersistentClass cache, on the reading thread. */
        volatile Runnable beforePersistentClassCacheGet;

        RetryDao(Path mappingDir) {
            this.mappingDir = mappingDir;
        }

        @Override
        protected String getFormMappingPath() {
            return mappingDir.toString() + File.separator;
        }

        @Override
        long schemaUpdateRetryClockNanos() {
            return clock.get();
        }

        @Override
        boolean claimSchemaUpdateRetry(String cacheKey) {
            boolean claimed = super.claimSchemaUpdateRetry(cacheKey);
            if (claimed) {
                claims.incrementAndGet();
            }
            return claimed;
        }

        @Override
        protected MetadataSources createMetadataSources() {
            StandardServiceRegistryBuilder builder = new StandardServiceRegistryBuilder();
            builder.applySetting("hibernate.dialect", "org.hibernate.dialect.H2Dialect");
            return new MetadataSources(builder.build());
        }

        @Override
        protected String getSessionFactoryCacheKey(String entityName, String tableName, FormRowSet rowSet) {
            String key = "retry-sf-key:" + entityName + ";" + tableName;
            if (rowSet != null && !rowSet.isEmpty()) {
                key += ";" + rowSet.get(0).keySet();
            }
            return key;
        }

        @Override
        protected String getPersistentClassCacheKey(String entityName) {
            return "retry-pc-key:" + entityName;
        }

        @Override
        public Collection<String> getFormDefinitionColumnNames(String tableName) {
            return columns;
        }

        /**
         * Stands in for writing the mapping file and building its Metadata. Like the real method,
         * it writes the file for the load path before the DDL runs.
         */
        @Override
        protected SessionFactory createSessionFactory(String entityName, String tableName, FormRowSet rowSet, int actionType) {
            builds.incrementAndGet();
            if (failingBuildsBeforeDdl > 0) {
                failingBuildsBeforeDdl--;
                throw new HibernateException("simulated: timed out waiting to regenerate the mapping for \"" + entityName + "\"");
            }
            if (actionType == ACTION_TYPE_LOAD) {
                try {
                    Files.copy(Path.of("src/test/resources/issue2085race/" + TABLE + ".hbm.xml"),
                            mappingDir.resolve(entityName + ".hbm.xml"), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    throw new HibernateException(e);
                }
            }
            SessionFactory sf = trackedSessionFactory();
            built.add(sf);
            Metadata metadata = mock(Metadata.class);
            when(metadata.buildSessionFactory()).thenReturn(sf);
            PersistentClass pc = mapping(tableName, columns.toArray(new String[0]));
            when(metadata.getEntityBinding(entityName)).thenReturn(pc);
            return getSessionFactory(entityName, getSessionFactoryCacheKey(entityName, tableName, rowSet), actionType, metadata, true);
        }

        @Override
        protected void internalUpdateSchema(SessionFactory sf, Metadata metadata, String entityName) {
            if (ddlRuns.incrementAndGet() <= failingDdlRuns) {
                if (throwOnFailure) {
                    throw new HibernateException("simulated: error checking schema for [" + entityName + "]");
                }
                if (collectedErrors != null) {
                    // as internalUpdateSchema does with the errors SchemaUpdate collected
                    if (logSchemaErrors(collectedErrors, "Error updating schema for [" + entityName + "]")) {
                        reportSchemaUpdateFailure();
                    }
                    return;
                }
                // what a failed DDL collected by SchemaExport/SchemaUpdate leads to
                reportSchemaUpdateFailure();
            }
        }
    }

    private static RetryDao wire(RetryDao dao) {
        inject(dao, "formSessionFactoryCache", mapCache(null, () -> {
            Runnable hook = dao.afterSessionFactoryCacheGet;
            if (hook != null) {
                hook.run();
            }
        }));
        inject(dao, "formPersistentClassCache", mapCache(() -> {
            Runnable hook = dao.beforePersistentClassCacheGet;
            if (hook != null) {
                hook.run();
            }
        }, null));
        inject(dao, "joinFormSessionFactoryCache", mapCache());
        dao.setFormColumnCache(mock(FormColumnCache.class));
        return dao;
    }

    private static SessionFactory load(RetryDao dao) {
        return dao.findSessionFactory(TABLE, TABLE, null, FormDataDaoImpl.ACTION_TYPE_LOAD);
    }

    private static SessionFactory store(RetryDao dao, FormRowSet rowSet) {
        return dao.findSessionFactory(STORE_ENTITY, TABLE, rowSet, FormDataDaoImpl.ACTION_TYPE_STORE);
    }

    /** Moves the retry clock forward. */
    private static void advance(RetryDao dao, long seconds) {
        dao.clock.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
    }

    /** Fails the first DDL and the 3 retries of {@code call}, so its automatic retries have stopped. */
    private static void stopRetries(RetryDao dao, java.util.function.Supplier<SessionFactory> call) {
        call.get();
        for (long delay : DELAYS) {
            advance(dao, delay);
            call.get();
        }
        advance(dao, ONE_DAY);
        call.get();
        assertEquals(1 + DELAYS.length, dao.ddlRuns.get(), "precondition: the retries stopped");
    }

    private static Form retryForm() {
        Form form = new Form();
        form.setProperty(FormUtil.PROPERTY_ID, "retry1980");
        form.setProperty(FormDataDaoImpl.FORM_PROPERTY_TABLE_NAME,
                TABLE.substring(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME.length()));
        return form;
    }

    /** A failed DDL statement as Hibernate collects it. */
    private static CommandAcceptanceException ddlError(String ddl) {
        return new CommandAcceptanceException("Error executing DDL \"" + ddl + "\" via JDBC [simulated]",
                new SQLSyntaxErrorException("simulated", "42000", 1170));
    }

    private static String loadKey(FormDataDaoImpl dao) {
        return dao.getSessionFactoryCacheKey(TABLE, TABLE, null);
    }

    /**
     * A mark map whose {@code get}, while armed, returns only when all callers have read the mark,
     * so all hold the same due state before any tries to claim the retry.
     */
    @SuppressWarnings("serial")
    private static class BarrierMarkMap extends ConcurrentHashMap<String, FormDataDaoImpl.SchemaUpdateRetryState> {
        volatile boolean armed;
        final CyclicBarrier allRead;

        BarrierMarkMap(int callers) {
            allRead = new CyclicBarrier(callers, () -> armed = false);
        }

        @Override
        public FormDataDaoImpl.SchemaUpdateRetryState get(Object key) {
            FormDataDaoImpl.SchemaUpdateRetryState value = super.get(key);
            if (armed) {
                try {
                    allRead.await(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException("not every caller read the mark", e);
                }
            }
            return value;
        }
    }

    /**
     * Records the messages {@link LogUtil} logs, through its {@code wflow.logger} system property,
     * between {@link #start()} and {@link #stop()}.
     */
    public static class RecordingLog implements Log {
        private static final List<String> LINES = Collections.synchronizedList(new ArrayList<String>());

        public RecordingLog(String name) {
        }

        static void start() {
            LINES.clear();
            System.setProperty(LogUtil.SYSTEM_PROPERTY_LOGGER, RecordingLog.class.getName());
        }

        static void stop() {
            System.clearProperty(LogUtil.SYSTEM_PROPERTY_LOGGER);
            LINES.clear();
        }

        /** The warnings logged since {@link #start()} that contain {@code text}. */
        static List<String> warnings(String text) {
            List<String> found = new ArrayList<String>();
            synchronized (LINES) {
                for (String line : LINES) {
                    if (line.startsWith("WARN ") && line.contains(text)) {
                        found.add(line);
                    }
                }
            }
            return found;
        }

        private static void record(String level, Object message) {
            LINES.add(level + " " + message);
        }

        @Override public boolean isDebugEnabled() { return false; }
        @Override public boolean isErrorEnabled() { return true; }
        @Override public boolean isFatalEnabled() { return true; }
        @Override public boolean isInfoEnabled() { return true; }
        @Override public boolean isTraceEnabled() { return false; }
        @Override public boolean isWarnEnabled() { return true; }
        @Override public void trace(Object message) { }
        @Override public void trace(Object message, Throwable t) { }
        @Override public void debug(Object message) { }
        @Override public void debug(Object message, Throwable t) { }
        @Override public void info(Object message) { record("INFO", message); }
        @Override public void info(Object message, Throwable t) { record("INFO", message); }
        @Override public void warn(Object message) { record("WARN", message); }
        @Override public void warn(Object message, Throwable t) { record("WARN", message); }
        @Override public void error(Object message) { record("ERROR", message); }
        @Override public void error(Object message, Throwable t) { record("ERROR", message); }
        @Override public void fatal(Object message) { record("FATAL", message); }
        @Override public void fatal(Object message, Throwable t) { record("FATAL", message); }
    }

    /** A session factory mock that remembers whether it was closed. */
    private static SessionFactory trackedSessionFactory() {
        SessionFactory sf = mock(SessionFactory.class, RETURNS_DEEP_STUBS);
        AtomicBoolean closed = new AtomicBoolean();
        when(sf.isClosed()).thenAnswer(inv -> closed.get());
        doAnswer(inv -> {
            closed.set(true);
            return null;
        }).when(sf).close();
        return sf;
    }

    /** A mapping of {@code table} whose custom properties are {@code columns}. */
    private static PersistentClass mapping(String table, String... columns) {
        // PersistentClass is sealed in Hibernate 7; mock its permitted subclass RootClass.
        PersistentClass pc = mock(RootClass.class);
        Table t = mock(Table.class);
        when(t.getName()).thenReturn(table);
        when(pc.getTable()).thenReturn(t);
        when(pc.getCacheConcurrencyStrategy()).thenReturn("transactional");
        List<Property> props = new ArrayList<Property>();
        for (String c : columns) {
            Property p = mock(Property.class);
            when(p.getName()).thenReturn(c);
            props.add(p);
        }
        Component component = mock(Component.class);
        when(component.getPropertySpan()).thenReturn(props.size());
        when(component.getProperties()).thenReturn(props);
        Property custom = mock(Property.class);
        when(custom.getValue()).thenReturn(component);
        when(pc.getProperty(FormUtil.PROPERTY_CUSTOM_PROPERTIES)).thenReturn(custom);
        when(pc.getProperty(FormUtil.PROPERTY_CREATED_BY)).thenReturn(mock(Property.class));
        return pc;
    }

    private static FormRowSet rowSet(String... fields) {
        FormRow row = new FormRow();
        for (String f : fields) {
            row.setProperty(f, "value");
        }
        FormRowSet rowSet = new FormRowSet();
        rowSet.add(row);
        return rowSet;
    }

    /** A javax.cache.Cache mock backed by a map. */
    private static Cache mapCache() {
        return mapCache(null, null);
    }

    /**
     * A javax.cache.Cache mock backed by a map that runs {@code beforeGet} and {@code afterGet},
     * if given, around each read.
     */
    @SuppressWarnings("unchecked")
    private static Cache mapCache(Runnable beforeGet, Runnable afterGet) {
        Map<Object, Object> map = new ConcurrentHashMap<Object, Object>();
        Cache cache = mock(Cache.class);
        when(cache.get(any())).thenAnswer(inv -> {
            if (beforeGet != null) {
                beforeGet.run();
            }
            Object value = map.get(inv.getArgument(0));
            if (afterGet != null) {
                afterGet.run();
            }
            return value;
        });
        doAnswer(inv -> {
            map.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(cache).put(any(), any());
        when(cache.remove(any())).thenAnswer(inv -> map.remove(inv.getArgument(0)) != null);
        doAnswer(inv -> {
            map.clear();
            return null;
        }).when(cache).removeAll();
        when(cache.iterator()).thenAnswer(inv -> Collections.emptyIterator());
        return cache;
    }

    private static Cache persistentClassCache(FormDataDaoImpl dao) {
        try {
            java.lang.reflect.Field field = FormDataDaoImpl.class.getDeclaredField("formPersistentClassCache");
            field.setAccessible(true);
            return (Cache) field.get(dao);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, FormDataDaoImpl.SchemaUpdateRetryState> failedKeys(FormDataDaoImpl dao) throws Exception {
        java.lang.reflect.Field field = FormDataDaoImpl.class.getDeclaredField("formSchemaUpdateFailedKeys");
        field.setAccessible(true);
        return (Map<String, FormDataDaoImpl.SchemaUpdateRetryState>) field.get(dao);
    }

    private static void inject(FormDataDaoImpl dao, String fieldName, Object value) {
        try {
            java.lang.reflect.Field field = FormDataDaoImpl.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(dao, value);
        } catch (Exception e) {
            throw new RuntimeException("Failed to inject " + fieldName, e);
        }
    }
}
