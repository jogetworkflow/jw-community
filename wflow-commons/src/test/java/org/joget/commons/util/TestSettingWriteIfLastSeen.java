package org.joget.commons.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.joget.commons.spring.model.Setting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * Database-portability cover for {@link SetupDao#writeIfLastSeen} and {@link SetupDao#updateValue},
 * which the form options cache uses to tell the other cluster nodes about a save (one
 * {@code wf_setup} row per app, locked while it is read and written).
 *
 * <p>Locking a row that does not exist yet, and two nodes creating the same row at once, behave
 * differently on MariaDB/MySQL, PostgreSQL, SQL Server and Oracle, and the suite normally only runs
 * on the first. {@code wf_setup.value} is also a LOB column on Oracle and SQL Server.</p>
 *
 * <p>Run it on each of the four databases by pointing the test datasource at it.</p>
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testCommonsApplicationContext.xml"})
public class TestSettingWriteIfLastSeen {

    private static final String PROPERTY = "testWriteIfLastSeenSetting";
    private static final String ID = "00000000-0000-0000-0000-00000000f00d";

    @Autowired
    SetupDao setupDao;

    @BeforeEach
    public void setUp() {
        deleteAll();
    }

    @AfterEach
    public void cleanUp() {
        try {
            deleteAll();
        } catch (Exception ignored) {
            // nothing to clean
        }
    }

    // by finding the rows: every line has this, and delete-by-property is not on 8.2
    private void deleteAll() {
        for (Setting setting : setupDao.find("WHERE property = ?", new String[]{PROPERTY}, null, null, null, null)) {
            setupDao.delete(setting);
        }
    }

    private String value() {
        Collection<String> values = setupDao.findFreshValues(PROPERTY);
        Assertions.assertTrue(values.size() <= 1, "one row at most: " + values);
        return values.isEmpty() ? null : values.iterator().next();
    }

    /** A missing row is created, and the writer is told it had seen "no row". */
    @Test
    public void missingRowIsCreated() {
        Assertions.assertNull(value());
        Assertions.assertTrue(setupDao.writeIfLastSeen(ID, PROPERTY, "", "stamp-1"));
        Assertions.assertEquals("stamp-1", value());
    }

    /** A writer that saw the current value is told so, and the value moves on. */
    @Test
    public void currentValueIsReplacedAndReportedAsSeen() {
        setupDao.writeIfLastSeen(ID, PROPERTY, "", "stamp-1");
        Assertions.assertTrue(setupDao.writeIfLastSeen(ID, PROPERTY, "stamp-1", "stamp-2"));
        Assertions.assertEquals("stamp-2", value());
    }

    /** A writer that saw an older value is told so, and its value is still written. */
    @Test
    public void otherValueIsReplacedAndReportedAsNotSeen() {
        setupDao.writeIfLastSeen(ID, PROPERTY, "", "stamp-1");
        Assertions.assertFalse(setupDao.writeIfLastSeen(ID, PROPERTY, "stamp-0", "stamp-2"));
        Assertions.assertEquals("stamp-2", value());
        // a writer that saw "no row" while there is one
        Assertions.assertFalse(setupDao.writeIfLastSeen(ID, PROPERTY, "", "stamp-3"));
        Assertions.assertEquals("stamp-3", value());
        // a writer that saw nothing at all
        Assertions.assertFalse(setupDao.writeIfLastSeen(ID, PROPERTY, null, "stamp-4"));
        Assertions.assertEquals("stamp-4", value());
    }

    /**
     * The stamp is read by the row's id: nothing before the row exists, then each new value at once.
     */
    @Test
    public void freshValueIsReadById() {
        Assertions.assertTrue(setupDao.findFreshValueById(ID).isEmpty());
        setupDao.writeIfLastSeen(ID, PROPERTY, "", "stamp-1");
        Assertions.assertEquals(java.util.Collections.singletonList("stamp-1"), new java.util.ArrayList<String>(setupDao.findFreshValueById(ID)));
        setupDao.writeIfLastSeen(ID, PROPERTY, "stamp-1", "stamp-2");
        Assertions.assertEquals(java.util.Collections.singletonList("stamp-2"), new java.util.ArrayList<String>(setupDao.findFreshValueById(ID)));
    }

    /** A stamp as long as the form options cache writes it (a UUID) round-trips through the LOB column. */
    @Test
    public void uuidValueRoundTrips() {
        String stamp = java.util.UUID.randomUUID().toString();
        setupDao.writeIfLastSeen(ID, PROPERTY, "", stamp);
        Assertions.assertEquals(stamp, value());
    }

    /**
     * Several threads creating the same row at the same moment must all finish without an error,
     * and leave one row. This is the first save of an app on two nodes at once.
     */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    public void firstWritesAtOnceCreateOneRow() throws Exception {
        int threads = 4;
        for (int round = 0; round < 15; round++) {
            final String id = String.format("00000000-0000-0000-0000-%012d", round + 1);
            final CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            try {
                List<Future<Boolean>> results = new ArrayList<Future<Boolean>>();
                for (int t = 0; t < threads; t++) {
                    final String stamp = "round" + round + "-thread" + t;
                    results.add(pool.submit(new Callable<Boolean>() {
                        public Boolean call() throws Exception {
                            start.await();
                            return setupDao.writeIfLastSeen(id, PROPERTY, "", stamp);
                        }
                    }));
                }
                start.countDown();
                int saidFirst = 0;
                for (Future<Boolean> result : results) {
                    // an error here is the failure this test is for
                    if (result.get(60, TimeUnit.SECONDS)) {
                        saidFirst++;
                    }
                }
                Assertions.assertTrue(saidFirst >= 1, "at least one writer created the row");
            } finally {
                pool.shutdownNow();
            }
            Assertions.assertEquals(1, setupDao.findFreshValues(PROPERTY).size(), "one row after the race, round " + round);
            deleteAll();
        }
    }

    /**
     * Writers that each write what they last saw: the compare and the write are one step, so exactly
     * one writer is told it had seen the value the row held when it wrote.
     */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    public void writersOfTheSameValueAreToldApart() throws Exception {
        for (int round = 0; round < 10; round++) {
            setupDao.writeIfLastSeen(ID, PROPERTY, null, "start" + round);
            int threads = 4;
            final CountDownLatch start = new CountDownLatch(1);
            final String expected = "start" + round;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            int saidSeen = 0;
            try {
                List<Future<Boolean>> results = new ArrayList<Future<Boolean>>();
                for (int t = 0; t < threads; t++) {
                    final String stamp = "round" + round + "-writer" + t;
                    results.add(pool.submit(new Callable<Boolean>() {
                        public Boolean call() throws Exception {
                            start.await();
                            return setupDao.writeIfLastSeen(ID, PROPERTY, expected, stamp);
                        }
                    }));
                }
                start.countDown();
                for (Future<Boolean> result : results) {
                    if (result.get(60, TimeUnit.SECONDS)) {
                        saidSeen++;
                    }
                }
            } finally {
                pool.shutdownNow();
            }
            Assertions.assertEquals(1, saidSeen, "only the first writer saw the value the row held, round " + round);
            Assertions.assertTrue(value().startsWith("round" + round + "-writer"));
        }
    }

    /** The value the row held is handed to the update and returned; null when there was no row. */
    @Test
    public void updateIsGivenAndReturnsThePreviousValue() {
        final List<String> given = new ArrayList<String>();
        Assertions.assertNull(setupDao.updateValue(ID, PROPERTY, current -> {
            given.add(String.valueOf(current));
            return "a";
        }));
        Assertions.assertEquals("a", setupDao.updateValue(ID, PROPERTY, current -> {
            given.add(String.valueOf(current));
            return current + "b";
        }));
        Assertions.assertEquals("ab", value());
        Assertions.assertEquals(java.util.Arrays.asList("null", "a"), given);
    }

    /**
     * The row stays locked until the update that holds it has committed: a second update that starts
     * while the first is inside its update function is given the first one's value, never the value
     * from before it. Without the lock the second would read the old value at once. No timing is
     * relied on: the first holds the row until the second has asked for it.
     */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    public void updateWaitsForTheRowLock() throws Exception {
        setupDao.updateValue(ID, PROPERTY, current -> "before");
        final CountDownLatch firstHolds = new CountDownLatch(1);
        final CountDownLatch secondAsked = new CountDownLatch(1);
        final List<String> secondSaw = java.util.Collections.synchronizedList(new ArrayList<String>());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> first = pool.submit(new Callable<String>() {
                public String call() throws Exception {
                    return setupDao.updateValue(ID, PROPERTY, current -> {
                        firstHolds.countDown();
                        try {
                            // held until the second has asked for the row, and a little after
                            secondAsked.await(60, TimeUnit.SECONDS);
                            Thread.sleep(500);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return "first";
                    });
                }
            });
            Assertions.assertTrue(firstHolds.await(60, TimeUnit.SECONDS));
            Future<String> second = pool.submit(new Callable<String>() {
                public String call() throws Exception {
                    secondAsked.countDown();
                    return setupDao.updateValue(ID, PROPERTY, current -> {
                        secondSaw.add(current);
                        return current + "+second";
                    });
                }
            });
            Assertions.assertEquals("before", first.get(60, TimeUnit.SECONDS));
            Assertions.assertEquals("first", second.get(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        Assertions.assertEquals("first", secondSaw.get(secondSaw.size() - 1), "the second update ran after the first had committed");
        Assertions.assertEquals("first+second", value());
    }

    /** Updates that each add to the value at once: none of them is lost. */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    public void concurrentUpdatesAreAllKept() throws Exception {
        setupDao.updateValue(ID, PROPERTY, current -> "");
        int threads = 4;
        final int each = 10;
        final CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> results = new ArrayList<Future<?>>();
            for (int t = 0; t < threads; t++) {
                final String writer = "w" + t;
                results.add(pool.submit(new Callable<Void>() {
                    public Void call() throws Exception {
                        start.await();
                        for (int i = 0; i < each; i++) {
                            final String entry = writer + "-" + i + ";";
                            setupDao.updateValue(ID, PROPERTY, current -> (current == null ? "" : current) + entry);
                        }
                        return null;
                    }
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        String all = value();
        for (int t = 0; t < threads; t++) {
            for (int i = 0; i < each; i++) {
                Assertions.assertTrue(all.contains("w" + t + "-" + i + ";"), "kept w" + t + "-" + i + " in " + all);
            }
        }
        Assertions.assertEquals(threads * each, all.split(";").length);
    }
}
