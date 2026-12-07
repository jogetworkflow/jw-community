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
import org.junit.After;
import org.junit.Before;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringJUnit4ClassRunner;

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
@RunWith(SpringJUnit4ClassRunner.class)
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
public class TestSettingWriteIfLastSeen {

    private static final String PROPERTY = "testWriteIfLastSeenSetting";
    private static final String ID = "00000000-0000-0000-0000-00000000f00d";

    @Autowired
    SetupDao setupDao;

    @Before
    public void setUp() {
        deleteAll();
    }

    @After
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

    // the row's value, read by its id; there is never more than the one row
    private String value() {
        Assert.assertTrue("one row at most", rows() <= 1);
        Collection<String> values = setupDao.findFreshValueById(ID);
        return values.isEmpty() ? null : values.iterator().next();
    }

    private long rows() {
        return setupDao.count("WHERE property = ?", new Object[]{PROPERTY});
    }

    /** A missing row is created, and the writer is told it had seen "no row". */
    @Test
    public void missingRowIsCreated() {
        Assert.assertNull(value());
        Assert.assertTrue(setupDao.writeIfLastSeen(ID, PROPERTY, "", "stamp-1"));
        Assert.assertEquals("stamp-1", value());
    }

    /** A writer that saw the current value is told so, and the value moves on. */
    @Test
    public void currentValueIsReplacedAndReportedAsSeen() {
        setupDao.writeIfLastSeen(ID, PROPERTY, "", "stamp-1");
        Assert.assertTrue(setupDao.writeIfLastSeen(ID, PROPERTY, "stamp-1", "stamp-2"));
        Assert.assertEquals("stamp-2", value());
    }

    /** A writer that saw an older value is told so, and its value is still written. */
    @Test
    public void otherValueIsReplacedAndReportedAsNotSeen() {
        setupDao.writeIfLastSeen(ID, PROPERTY, "", "stamp-1");
        Assert.assertFalse(setupDao.writeIfLastSeen(ID, PROPERTY, "stamp-0", "stamp-2"));
        Assert.assertEquals("stamp-2", value());
        // a writer that saw "no row" while there is one
        Assert.assertFalse(setupDao.writeIfLastSeen(ID, PROPERTY, "", "stamp-3"));
        Assert.assertEquals("stamp-3", value());
        // a writer that saw nothing at all
        Assert.assertFalse(setupDao.writeIfLastSeen(ID, PROPERTY, null, "stamp-4"));
        Assert.assertEquals("stamp-4", value());
    }

    /**
     * The stamp is read by the row's id: nothing before the row exists, then each new value at once.
     */
    @Test
    public void freshValueIsReadById() {
        Assert.assertTrue(setupDao.findFreshValueById(ID).isEmpty());
        setupDao.writeIfLastSeen(ID, PROPERTY, "", "stamp-1");
        Assert.assertEquals(java.util.Collections.singletonList("stamp-1"), new java.util.ArrayList<String>(setupDao.findFreshValueById(ID)));
        setupDao.writeIfLastSeen(ID, PROPERTY, "stamp-1", "stamp-2");
        Assert.assertEquals(java.util.Collections.singletonList("stamp-2"), new java.util.ArrayList<String>(setupDao.findFreshValueById(ID)));
    }

    /** A stamp as long as the form options cache writes it (a UUID) round-trips through the LOB column. */
    @Test
    public void uuidValueRoundTrips() {
        String stamp = java.util.UUID.randomUUID().toString();
        setupDao.writeIfLastSeen(ID, PROPERTY, "", stamp);
        Assert.assertEquals(stamp, value());
    }

    /**
     * Several threads creating the same row at the same moment must all finish without an error,
     * and leave one row. This is the first save of an app on two nodes at once.
     */
    @Test(timeout = 120000)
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
                Assert.assertTrue("at least one writer created the row", saidFirst >= 1);
            } finally {
                pool.shutdownNow();
            }
            Assert.assertEquals("one row after the race, round " + round, 1, rows());
            deleteAll();
        }
    }

    /**
     * Writers that each write what they last saw: the compare and the write are one step, so exactly
     * one writer is told it had seen the value the row held when it wrote.
     */
    @Test(timeout = 120000)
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
            Assert.assertEquals("only the first writer saw the value the row held, round " + round, 1, saidSeen);
            Assert.assertTrue(value().startsWith("round" + round + "-writer"));
        }
    }

    /** The value the row held is handed to the update and returned; null when there was no row. */
    @Test
    public void updateIsGivenAndReturnsThePreviousValue() {
        final List<String> given = new ArrayList<String>();
        Assert.assertNull(setupDao.updateValue(ID, PROPERTY, current -> {
            given.add(String.valueOf(current));
            return "a";
        }));
        Assert.assertEquals("a", setupDao.updateValue(ID, PROPERTY, current -> {
            given.add(String.valueOf(current));
            return current + "b";
        }));
        Assert.assertEquals("ab", value());
        Assert.assertEquals(java.util.Arrays.asList("null", "a"), given);
    }

    /**
     * The row stays locked until the update that holds it has committed: a second update that starts
     * while the first is inside its update function is given the first one's value, never the value
     * from before it. Without the lock the second would read the old value at once. No timing is
     * relied on: the first holds the row until the second has asked for it.
     */
    @Test(timeout = 120000)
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
            Assert.assertTrue(firstHolds.await(60, TimeUnit.SECONDS));
            Future<String> second = pool.submit(new Callable<String>() {
                public String call() throws Exception {
                    secondAsked.countDown();
                    return setupDao.updateValue(ID, PROPERTY, current -> {
                        secondSaw.add(current);
                        return current + "+second";
                    });
                }
            });
            Assert.assertEquals("before", first.get(60, TimeUnit.SECONDS));
            Assert.assertEquals("first", second.get(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        Assert.assertEquals("the second update ran after the first had committed", "first", secondSaw.get(secondSaw.size() - 1));
        Assert.assertEquals("first+second", value());
    }

    /** Updates that each add to the value at once: none of them is lost. */
    @Test(timeout = 120000)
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
                Assert.assertTrue("kept w" + t + "-" + i + " in " + all, all.contains("w" + t + "-" + i + ";"));
            }
        }
        Assert.assertEquals(threads * each, all.split(";").length);
    }
}
