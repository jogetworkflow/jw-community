package org.joget.workflow.shark.model.dao;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.joget.commons.util.HostManager;
import org.joget.workflow.util.WorkflowRecoveryUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Pins the cached database clock reading (issue #1531).
 *
 * <p>Recovery timestamps every ownership decision from the database clock so that cluster nodes with
 * skewed local clocks still agree on what "abandoned" means. Reading it per call put a round trip in
 * front of every marker write and every heartbeat, so a reading is now sampled and advanced with the
 * monotonic local clock. These tests hold the two properties that trade off against each other: the
 * round trips really are gone, and the shared timebase is not quietly replaced by the local one.
 *
 * <p>No database and no Spring context: the raw read is overridden, which is the whole point - the
 * caching decision must be observable without one.
 */
public class TestWorkflowDatabaseClockCache {

    private static final long ONE_MINUTE = 60000;

    /**
     * The recovery threads and the heartbeat ticker always run with a profile set (PluginThread does it),
     * so setting one here is what these code paths actually look like - and it resolves the cache key
     * without needing a Spring context to initialise the dynamic datasource.
     */
    @BeforeEach
    public void setProfile() {
        HostManager.setCurrentProfile("clockCacheTest");
    }

    @AfterEach
    public void clearSystemProperties() {
        System.clearProperty(WorkflowRecoveryUtil.CLOCK_SAMPLE_INTERVAL_SYSTEM_PROPERTY);
        System.clearProperty(WorkflowRecoveryUtil.STALE_TIMEOUT_SYSTEM_PROPERTY);
        HostManager.setCurrentProfile(null);
    }

    /**
     * The round trip this change exists to remove: repeated calls inside the sample lifetime must read
     * the database exactly once.
     */
    @Test
    public void testDatabaseClockIsReadOnceWithinTheSampleInterval() {
        RecordingDao dao = new RecordingDao(1000000);

        for (int i = 0; i < 50; i++) {
            dao.getDatabaseCurrentTimeMillis(ONE_MINUTE);
        }

        Assertions.assertEquals(1,
                dao.reads.get(), "the database clock must be read once for the whole sample interval");
    }

    /**
     * The sample must not be kept forever: rate drift between the two clocks is only bounded because the
     * reading is re-anchored.
     */
    @Test
    public void testDatabaseClockIsReReadAfterTheSampleIntervalExpires() throws Exception {
        RecordingDao dao = new RecordingDao(1000000);

        dao.getDatabaseCurrentTimeMillis(5L);
        Assertions.assertEquals(1, dao.reads.get());

        Thread.sleep(30);
        dao.getDatabaseCurrentTimeMillis(5L);

        Assertions.assertEquals(2,
                dao.reads.get(), "an expired sample must be re-anchored against the database");
    }

    /**
     * Time derived from the sample must track real elapsed time, or a marker written a minute after the
     * sample would carry the sample's timestamp and look a minute older than it is.
     */
    @Test
    public void testDerivedTimeAdvancesWithElapsedTime() throws Exception {
        RecordingDao dao = new RecordingDao(1000000);

        long first = dao.getDatabaseCurrentTimeMillis(ONE_MINUTE);
        Thread.sleep(60);
        long second = dao.getDatabaseCurrentTimeMillis(ONE_MINUTE);

        Assertions.assertEquals(1, dao.reads.get(), "still one read - this must be derived, not re-read");
        Assertions.assertTrue(second >= first + 40,
                "derived time must advance with elapsed time, was " + first + " then " + second);
        Assertions.assertTrue(second - first < 5000, "derived time must not run away from elapsed time, advanced by "
                + (second - first));
    }

    /**
     * The reading, not the local wall clock, is the anchor. A node whose {@code currentTimeMillis} is an
     * hour off must still report the database's timebase, because that is the only thing the cluster
     * agrees on.
     */
    @Test
    public void testDerivedTimeIsAnchoredToTheDatabaseNotTheLocalClock() {
        long databaseTime = System.currentTimeMillis() + 3600000;
        RecordingDao dao = new RecordingDao(databaseTime);

        long derived = dao.getDatabaseCurrentTimeMillis(ONE_MINUTE);

        Assertions.assertTrue(Math.abs(derived - databaseTime) < 5000, "derived time must stay on the database timebase, off by "
                + Math.abs(derived - databaseTime));
    }

    /**
     * Virtual-host profiles are separate databases with unrelated clocks, so one profile's anchor must
     * never be served to another.
     */
    @Test
    public void testSamplesAreKeptPerTenantProfile() {
        RecordingDao dao = new RecordingDao(1000000);

        HostManager.setCurrentProfile("tenantA");
        dao.getDatabaseCurrentTimeMillis(ONE_MINUTE);
        HostManager.setCurrentProfile("tenantB");
        dao.getDatabaseCurrentTimeMillis(ONE_MINUTE);

        Assertions.assertEquals(2,
                dao.reads.get(), "each tenant must anchor against its own database");
    }

    /**
     * The operational escape hatch: setting the interval to 0 restores a database read per call.
     */
    @Test
    public void testSamplingCanBeDisabled() {
        RecordingDao dao = new RecordingDao(1000000);

        dao.getDatabaseCurrentTimeMillis(0L);
        dao.getDatabaseCurrentTimeMillis(0L);
        dao.getDatabaseCurrentTimeMillis(-1L);

        Assertions.assertEquals(3,
                dao.reads.get(), "a non-positive interval must read the database every time");
    }

    /**
     * When the tenant cannot be determined there is no safe key, so caching must be skipped rather than
     * a default key invented - a shared anchor would serve one tenant's database timebase to another.
     */
    @Test
    public void testCachingIsSkippedWhenTheTenantCannotBeDetermined() {
        RecordingDao dao = new RecordingDao(1000000) {
            @Override
            protected String getDatabaseClockCacheKey() {
                return null;
            }
        };

        dao.getDatabaseCurrentTimeMillis(ONE_MINUTE);
        dao.getDatabaseCurrentTimeMillis(ONE_MINUTE);

        Assertions.assertEquals(2,
                dao.reads.get(), "an unknown tenant must fall back to reading the database every time");
    }

    @Test
    public void testConfiguredSampleIntervalIsUsedByDefault() {
        System.setProperty(WorkflowRecoveryUtil.CLOCK_SAMPLE_INTERVAL_SYSTEM_PROPERTY, "120");
        Assertions.assertEquals(120000, WorkflowRecoveryUtil.getClockSampleIntervalMillis());

        System.setProperty(WorkflowRecoveryUtil.CLOCK_SAMPLE_INTERVAL_SYSTEM_PROPERTY, "0");
        Assertions.assertEquals(0, WorkflowRecoveryUtil.getClockSampleIntervalMillis(), "0 must disable sampling");

        System.clearProperty(WorkflowRecoveryUtil.CLOCK_SAMPLE_INTERVAL_SYSTEM_PROPERTY);
        Assertions.assertEquals(WorkflowRecoveryUtil.DEFAULT_CLOCK_SAMPLE_INTERVAL_SECONDS * 1000,
                WorkflowRecoveryUtil.getClockSampleIntervalMillis());
    }

    /**
     * A compressed stale timeout must tighten the sampling on its own, so drift can never grow into a
     * meaningful fraction of the window that decides whether an execution is abandoned.
     */
    @Test
    public void testSampleIntervalIsClampedToAFractionOfTheStaleTimeout() {
        System.setProperty(WorkflowRecoveryUtil.STALE_TIMEOUT_SYSTEM_PROPERTY, "60");
        System.setProperty(WorkflowRecoveryUtil.CLOCK_SAMPLE_INTERVAL_SYSTEM_PROPERTY, "3600");

        long expected = 60 / WorkflowRecoveryUtil.HEARTBEATS_PER_STALE_TIMEOUT * 1000;
        Assertions.assertEquals(expected,
                WorkflowRecoveryUtil.getClockSampleIntervalMillis(), "an oversized sample interval must be clamped to the stale window");
    }

    /**
     * A database clock far from the node's clock delays recovery or ages fresh activities, with nothing
     * else in the log to explain it. It is reported once per profile, not on every sample.
     */
    @Test
    public void testClockDisagreementIsReportedOncePerProfile() {
        RecordingDao dao = new RecordingDao(1000000);
        long local = 1700000000000L;

        Assertions.assertFalse(dao.reportClockDisagreement("tenantA", local + ONE_MINUTE, local),
                "a difference within the limit is normal");
        Assertions.assertTrue(dao.reportClockDisagreement("tenantA", local + ONE_MINUTE + 1, local));
        Assertions.assertFalse(dao.reportClockDisagreement("tenantA", local - 10 * ONE_MINUTE, local),
                "already reported for this profile");
        Assertions.assertTrue(dao.reportClockDisagreement("tenantB", local - ONE_MINUTE - 1, local),
                "a database clock behind the node is reported too, per profile");
    }

    /**
     * Each supported engine has an epoch query; an unknown one has none, which makes the caller fall
     * back to the timestamp read instead of sending SQL the engine may not accept.
     */
    @Test
    public void testEpochQueryIsChosenByDatabaseProduct() {
        RecordingDao dao = new RecordingDao(1000000);

        Assertions.assertTrue(dao.getDatabaseEpochMillisSql("MySQL").contains("UTC_TIMESTAMP"));
        Assertions.assertTrue(dao.getDatabaseEpochMillisSql("MariaDB").contains("UTC_TIMESTAMP"));
        Assertions.assertTrue(dao.getDatabaseEpochMillisSql("PostgreSQL").contains("clock_timestamp"));
        Assertions.assertTrue(dao.getDatabaseEpochMillisSql("Microsoft SQL Server").contains("SYSUTCDATETIME"));
        Assertions.assertTrue(dao.getDatabaseEpochMillisSql("Oracle").contains("SYS_EXTRACT_UTC"));
        Assertions.assertNull(dao.getDatabaseEpochMillisSql("H2"));
        Assertions.assertNull(dao.getDatabaseEpochMillisSql(null));
    }

    /**
     * Counts database clock reads instead of performing them, so the caching decision is observable
     * without a database.
     */
    private static class RecordingDao extends SharkWorkflowAssignmentDaoImpl {

        final AtomicInteger reads = new AtomicInteger();
        final AtomicLong databaseTimeMillis;

        RecordingDao(long databaseTimeMillis) {
            this.databaseTimeMillis = new AtomicLong(databaseTimeMillis);
        }

        @Override
        protected long readDatabaseCurrentTimeMillis() {
            reads.incrementAndGet();
            return databaseTimeMillis.get();
        }
    }
}
