package org.joget.apps.form.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import javax.cache.Cache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

public class FormOptionsAppStampTest {

    private static final String APP = FormOptionsCacheAspect.buildCacheKeyPrefix("default", "app1");
    private static final String PROPERTY = FormOptionsAppStamp.property(APP);

    @AfterEach
    public void tearDown() {
        FormOptionsAppStamp.reset(null, FormOptionsAppStamp.CHECK_MILLIS, FormOptionsAppStamp.WRITE_MILLIS);
    }

    // the form a save in these tests is of, and its table
    private static final FormOptionsAppStamp.Save SAVE = new FormOptionsAppStamp.Save("status", "app_fd_status");

    // the setup table: rows by id, each with a property and a value
    private static class Rows implements FormOptionsAppStamp.Store {
        final Map<String, String[]> rows = new ConcurrentHashMap<String, String[]>();
        int reads = 0;
        int writes = 0;
        boolean down = false;

        public Collection<String> read(String id) {
            reads++;
            if (down) {
                throw new IllegalStateException("database is down");
            }
            List<String> stamps = new ArrayList<String>();
            String[] row = rows.get(id);
            if (row != null) {
                stamps.add(row[1]);
            }
            return stamps;
        }

        public synchronized String update(String id, String property, UnaryOperator<String> update) {
            if (down) {
                throw new IllegalStateException("database is down");
            }
            writes++;
            String[] row = rows.get(id);
            String before = (row != null) ? row[1] : null;
            rows.put(id, new String[]{(row != null) ? row[0] : property, update.apply(before)});
            return before;
        }

        // a save on another node, which adds a line to the same row
        void otherNodeSaves() {
            otherNodeSaves("status", "app_fd_status");
        }

        void otherNodeSaves(String formDefId, String tableName) {
            otherNodeWrites(FormOptionsAppStamp.line("other node " + System.nanoTime(), java.util.Collections.singleton(new FormOptionsAppStamp.Save(formDefId, tableName))));
        }

        // a line as another node writes it, such as one naming no form
        void otherNodeWrites(final String line) {
            update(FormOptionsAppStamp.rowId(APP), PROPERTY, new UnaryOperator<String>() {
                public String apply(String current) {
                    return FormOptionsAppStamp.append(current, line);
                }
            });
            writes--;
        }

        String stamp() {
            String[] row = rows.get(FormOptionsAppStamp.rowId(APP));
            return (row != null) ? row[1] : null;
        }

        int lines() {
            return FormOptionsAppStamp.parse(stamp()).size();
        }
    }

    // what the node was asked to evict
    private static class Counting implements FormOptionsAppStamp.Evictor {
        int evicted = 0;
        int all = 0;
        int allRerun = 0;
        final List<FormOptionsAppStamp.Save> saved = new ArrayList<FormOptionsAppStamp.Save>();

        public void evictAll(boolean rerunLoading) {
            evicted++;
            all++;
            if (rerunLoading) {
                allRerun++;
            }
        }

        public void evictSaved(Collection<FormOptionsAppStamp.Save> saves) {
            evicted++;
            saved.addAll(saves);
        }

        int firstLooks = 0;
        String from = null;

        public void evictUnlessFrom(String latest) {
            evicted++;
            firstLooks++;
            from = latest;
        }
    }

    private static int check() {
        return checked().evicted;
    }

    private static Counting checked() {
        Counting evict = new Counting();
        FormOptionsAppStamp.check(APP, evict, false);
        return evict;
    }

    private static long changed(boolean evictedHere) {
        return FormOptionsAppStamp.changed(APP, SAVE, evictedHere);
    }

    // a save, and the write it asks for, run as the stamp thread would
    private static void save(boolean evictedHere) {
        if (changed(evictedHere) > 0) {
            FormOptionsAppStamp.flush(APP);
        }
    }

    private static Rows rows() {
        Rows rows = new Rows();
        // read on every check, unless a test says otherwise
        FormOptionsAppStamp.reset(rows, 0, 0);
        return rows;
    }

    @Test
    public void firstCheckEvictsWhatIsCachedOnce() {
        rows();
        Counting first = checked();
        // what was not loaded from the row as it is now goes, or runs again
        assertEquals(1, first.firstLooks);
        assertEquals("", first.from);
        assertEquals(0, first.all);
        assertEquals(0, check());
    }

    @Test
    public void saveOnAnotherNodeEvictsWhatItSavedOnce() {
        Rows rows = rows();
        check();
        rows.otherNodeSaves();
        Counting after = checked();
        assertEquals(1, after.evicted);
        assertEquals(0, after.all);
        assertEquals(java.util.Collections.singletonList(SAVE), after.saved);
        assertEquals(0, check());
    }

    @Test
    public void ownSaveOnASeenStampEvictsNothing() {
        Rows rows = rows();
        check();
        save(true);
        String first = rows.stamp();
        save(true);
        assertNotEquals(first, rows.stamp());
        assertEquals(0, check());
    }

    @Test
    public void saveOnAnotherNodeBeforeTheOwnIsStillEvicted() {
        Rows rows = rows();
        check();
        rows.otherNodeSaves();
        save(true);
        assertEquals(1, check());
        assertEquals(0, check());
    }

    @Test
    public void everyNodeWritesTheSameRow() {
        Rows rows = rows();
        save(true);
        save(true);
        rows.otherNodeSaves();
        save(true);
        assertEquals(1, rows.rows.size());
        assertEquals(PROPERTY, rows.rows.values().iterator().next()[0]);
    }

    @Test
    public void savesWithinTheIntervalWaitForOneDelayedWrite() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 60000);
        // the first save asks for a write at once, which is not made on the saver's thread; the
        // ones after the write ask for one delayed write
        assertEquals(1, changed(true));
        assertEquals(0, rows.writes);
        FormOptionsAppStamp.flush(APP);
        assertEquals(1, rows.writes);
        long delay = changed(true);
        // about the whole interval after the write, not at once
        assertTrue(delay > 30000 && delay <= 60000, "delay " + delay);
        assertEquals(0, changed(true));
        assertEquals(0, changed(true));
        assertEquals(1, rows.writes);
        FormOptionsAppStamp.flush(APP);
        assertEquals(2, rows.writes);
        // nothing is waiting any more
        FormOptionsAppStamp.flush(APP);
        assertEquals(2, rows.writes);
        // a burst after that asks again
        assertTrue(changed(true) > 0);
    }

    @Test
    public void delayedWriteIsTakenAsSeenWhenEverySaveWasEvicted() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 60000);
        check();
        save(true);
        changed(true);
        changed(true);
        FormOptionsAppStamp.flush(APP);
        assertEquals(2, rows.writes);
        assertEquals(0, check());
    }

    @Test
    public void delayedWriteIsNotTakenAsSeenWhenASaveWasNotEvictedHere() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 60000);
        check();
        save(true);
        changed(true);
        changed(false);
        changed(true);
        FormOptionsAppStamp.flush(APP);
        assertEquals(1, check());
    }

    @Test
    public void delayedWriteAfterAnotherNodesSaveIsNotTakenAsSeen() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 60000);
        check();
        save(true);
        changed(true);
        rows.otherNodeSaves();
        FormOptionsAppStamp.flush(APP);
        assertEquals(1, check());
    }

    @Test
    public void failedWriteIsTriedAgainByTheDelayedOne() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 60000);
        rows.down = true;
        assertTrue(changed(true) > 0);
        // the write fails: the save is kept, and the write is asked for again
        assertTrue(FormOptionsAppStamp.flush(APP) > 0);
        assertEquals(null, rows.stamp());
        rows.down = false;
        assertEquals(0, FormOptionsAppStamp.flush(APP));
        assertNotEquals(null, rows.stamp());
        assertEquals(1, rows.writes);
    }

    @Test
    public void failedDelayedWriteIsTriedAgainAndKeepsWhatItKnew() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 60000);
        check();
        save(true);
        // a save of the burst that this node did not evict
        changed(false);
        rows.down = true;
        assertTrue(FormOptionsAppStamp.flush(APP) > 0);
        rows.down = false;
        assertEquals(0, FormOptionsAppStamp.flush(APP));
        // the saves it was not told about are not taken as seen
        assertEquals(1, check());
    }

    @Test
    public void writeIsGivenUpAfterEnoughTries() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 60000);
        rows.down = true;
        assertTrue(changed(true) > 0);
        for (int i = 0; i < FormOptionsAppStamp.MAX_WRITE_RETRIES; i++) {
            assertTrue(FormOptionsAppStamp.flush(APP) > 0);
        }
        assertEquals(0, FormOptionsAppStamp.flush(APP));
        rows.down = false;
        // nothing is waiting any more
        assertEquals(0, FormOptionsAppStamp.flush(APP));
        assertEquals(null, rows.stamp());
    }

    @Test
    public void successfulWriteStartsTheCountOfFailuresAgain() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 60000);
        rows.down = true;
        assertTrue(changed(true) > 0);
        assertTrue(FormOptionsAppStamp.flush(APP) > 0);
        rows.down = false;
        assertEquals(0, FormOptionsAppStamp.flush(APP));
        // a new burst; its write fails as often as the limit allows, and then once more
        assertTrue(changed(true) > 0);
        rows.down = true;
        for (int i = 0; i < FormOptionsAppStamp.MAX_WRITE_RETRIES; i++) {
            assertTrue(FormOptionsAppStamp.flush(APP) > 0);
        }
        assertEquals(0, FormOptionsAppStamp.flush(APP));
    }

    @Test
    public void unscheduledAppAsksForANewDelayedWrite() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 60000);
        save(true);
        assertTrue(changed(true) > 0);
        assertEquals(0, changed(true));
        FormOptionsAppStamp.unschedule(APP);
        assertTrue(changed(true) > 0);
    }

    @Test
    public void removedRowEvicts() {
        Rows rows = rows();
        save(true);
        check();
        rows.rows.clear();
        assertEquals(1, check());
        assertEquals(0, check());
    }

    @Test
    public void stampIsReadAtMostOncePerInterval() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 60000, 0);
        assertEquals(1, check());
        rows.otherNodeSaves();
        // within the interval: the save shows on a later read
        assertEquals(0, check());
        assertEquals(0, check());
        assertEquals(1, rows.reads);
    }

    @Test
    public void failedEvictionIsTriedAgainOnTheNextReadOfTheStamp() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 60000, 0);
        try {
            FormOptionsAppStamp.check(APP, new Counting() {
                public void evictUnlessFrom(String latest) {
                    throw new IllegalStateException("eviction failed");
                }
            }, false);
            fail("the eviction failure is the caller's to handle");
        } catch (IllegalStateException e) {
            // expected
        }
        // the readers in the meantime do not read the stamp again
        assertEquals(0, check());
        assertEquals(1, rows.reads);
        // the background threads' own check does, and evicts
        Counting forced = new Counting();
        FormOptionsAppStamp.check(APP, forced, true);
        assertEquals(1, forced.evicted);
        assertEquals(2, rows.reads);
        assertEquals(0, check());
    }

    @Test
    public void ownSaveNotEvictedHereIsNotTakenAsSeen() {
        rows();
        check();
        // the save's own eviction was refused on this node (a restricted caller)
        save(false);
        assertEquals(1, check());
        assertEquals(0, check());
    }

    @Test
    public void failedReadIsNotTriedOnEveryRead() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 60000, 0);
        rows.down = true;
        try {
            check();
            fail("the read failure is the caller's to handle");
        } catch (IllegalStateException e) {
            // expected
        }
        assertEquals(0, check());
        assertEquals(1, rows.reads);
    }

    @Test
    public void failureDoesNotFailTheSave() {
        Rows rows = rows();
        rows.down = true;
        save(true);
        assertTrue(rows.rows.isEmpty());
    }

    @Test
    public void propertyFitsTheColumnForAnyAppId() {
        StringBuilder longId = new StringBuilder();
        for (int i = 0; i < 255; i++) {
            longId.append('a');
        }
        String appKey = FormOptionsCacheAspect.buildCacheKeyPrefix("a_long_profile_name", longId.toString());
        assertTrue(FormOptionsAppStamp.property(appKey).length() <= 255);
        assertTrue(FormOptionsAppStamp.property(appKey).startsWith(FormOptionsAppStamp.PROPERTY_PREFIX));
    }

    @Test
    public void appsHaveTheirOwnRows() {
        assertNotEquals(FormOptionsAppStamp.rowId(APP), FormOptionsAppStamp.rowId(FormOptionsCacheAspect.buildCacheKeyPrefix("default", "app10")));
        assertNotEquals(FormOptionsAppStamp.rowId(APP), FormOptionsAppStamp.rowId(FormOptionsCacheAspect.buildCacheKeyPrefix("tenant2", "app1")));
        assertEquals(FormOptionsAppStamp.rowId(APP), FormOptionsAppStamp.rowId(FormOptionsCacheAspect.buildCacheKeyPrefix("default", "app1")));
    }

    // a database whose reads and writes of the app's row wait until let go
    private static class Slow extends Rows {
        final java.util.concurrent.CountDownLatch entered;
        final java.util.concurrent.CountDownLatch letGo = new java.util.concurrent.CountDownLatch(1);
        final String slowId;
        boolean slowReads = true;

        Slow(String appKey) {
            this(appKey, 1);
        }

        // held: how many reads and writes must be waiting before entered opens
        Slow(String appKey, int held) {
            slowId = FormOptionsAppStamp.rowId(appKey);
            entered = new java.util.concurrent.CountDownLatch(held);
        }

        private void hold(String id) {
            if (id.equals(slowId)) {
                entered.countDown();
                try {
                    letGo.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        public Collection<String> read(String id) {
            if (slowReads) {
                hold(id);
            }
            return super.read(id);
        }

        public String update(String id, String property, UnaryOperator<String> update) {
            hold(id);
            return super.update(id, property, update);
        }
    }

    private static Thread inBackground(Runnable r) {
        Thread t = new Thread(r);
        t.start();
        return t;
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void readerDoesNotWaitForAnotherReadersReadOfTheStamp() throws Exception {
        final Slow rows = new Slow(APP);
        FormOptionsAppStamp.reset(rows, 0, 0);
        Thread first = inBackground(new Runnable() {
            public void run() {
                check();
            }
        });
        assertTrue(rows.entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        long start = System.currentTimeMillis();
        // served what is cached, while the first reader's read is still running
        assertEquals(0, check());
        assertTrue(System.currentTimeMillis() - start < 2000);
        rows.letGo.countDown();
        first.join(5000);
        assertEquals(0, check());
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void slowDatabaseOfOneAppDoesNotHoldUpAnother() throws Exception {
        final String slowApp = FormOptionsCacheAspect.buildCacheKeyPrefix("tenant9", "slow");
        // both its reader and its saver are held in the database
        final Slow rows = new Slow(slowApp, 2);
        FormOptionsAppStamp.reset(rows, 0, 0);
        Thread reader = inBackground(new Runnable() {
            public void run() {
                FormOptionsAppStamp.check(slowApp, new Counting(), false);
            }
        });
        Thread saver = inBackground(new Runnable() {
            public void run() {
                FormOptionsAppStamp.changed(slowApp, SAVE, true);
                FormOptionsAppStamp.flush(slowApp);
            }
        });
        assertTrue(rows.entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        long start = System.currentTimeMillis();
        // every other app reads and writes its own stamp meanwhile
        assertEquals(1, check());
        save(true);
        assertEquals(0, check());
        assertTrue(System.currentTimeMillis() - start < 2000);
        rows.letGo.countDown();
        reader.join(5000);
        saver.join(5000);
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void writesOfOneAppNeverOverlap() throws Exception {
        final Slow rows = new Slow(APP);
        rows.slowReads = false;
        FormOptionsAppStamp.reset(rows, 0, 0);
        check();
        changed(true);
        Thread writer = inBackground(new Runnable() {
            public void run() {
                FormOptionsAppStamp.flush(APP);
            }
        });
        assertTrue(rows.entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        // a save while the stamp is being written asks for another write, which waits its turn
        long again = changed(true);
        assertTrue(again > 0);
        assertTrue(FormOptionsAppStamp.flush(APP) > 0);
        assertEquals(0, rows.writes);
        rows.letGo.countDown();
        writer.join(5000);
        assertEquals(1, rows.writes);
        assertEquals(0, FormOptionsAppStamp.flush(APP));
        assertEquals(2, rows.writes);
        // both writes were this node's own, one after the other: nothing to evict
        assertEquals(0, check());
    }

    @Test
    public void fullNodeForgetsOneAppNotAll() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 0);
        FormOptionsAppStamp.limitApps(3, FormOptionsAppStamp.IDLE_MILLIS);
        String[] apps = new String[4];
        for (int i = 0; i < apps.length; i++) {
            apps[i] = FormOptionsCacheAspect.buildCacheKeyPrefix("default", "full" + i);
        }
        Counting first = new Counting();
        for (int i = 0; i < 3; i++) {
            FormOptionsAppStamp.check(apps[i], first, false);
        }
        assertEquals(3, first.evicted);
        // a fourth app, while the three are in use: one of them is forgotten, the others keep the
        // stamp they saw
        FormOptionsAppStamp.check(apps[3], new Counting(), false);
        assertEquals(3, FormOptionsAppStamp.appsSeen());
    }

    @Test
    public void fullNodeForgetsTheIdleAppsFirst() throws Exception {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 0);
        // apps checked within 3 s of each other count as in use, even on a slow machine
        FormOptionsAppStamp.limitApps(3, 3000);
        String[] apps = new String[4];
        for (int i = 0; i < apps.length; i++) {
            apps[i] = FormOptionsCacheAspect.buildCacheKeyPrefix("default", "idle" + i);
        }
        FormOptionsAppStamp.check(apps[0], new Counting(), false);
        FormOptionsAppStamp.check(apps[1], new Counting(), false);
        Thread.sleep(3500);
        FormOptionsAppStamp.check(apps[2], new Counting(), false);
        // the fourth app: the two idle ones are forgotten, the one in use is not
        FormOptionsAppStamp.check(apps[3], new Counting(), false);
        assertEquals(2, FormOptionsAppStamp.appsSeen());
        Counting inUse = new Counting();
        FormOptionsAppStamp.check(apps[2], inUse, false);
        assertEquals(0, inUse.evicted);
    }

    @Test
    public void writeWhoseTaskWasLostIsAskedForAgain() {
        Rows rows = new Rows();
        FormOptionsAppStamp.reset(rows, 0, 0);
        assertTrue(changed(true) > 0);
        // its task never runs (dropped at a shutdown): later saves wait for it, for a while
        assertEquals(0, changed(true));
        FormOptionsAppStamp.ageWriteAskedFor(APP, FormOptionsAppStamp.LOST_MILLIS);
        assertTrue(changed(true) > 0);
        FormOptionsAppStamp.flush(APP);
        assertEquals(1, rows.writes);
    }

    @Test
    public void writeEndingInAnErrorKeepsItsSaves() {
        final boolean[] fail = {true};
        Rows rows = new Rows() {
            public synchronized String update(String id, String property, UnaryOperator<String> update) {
                if (fail[0]) {
                    throw new NoClassDefFoundError("store");
                }
                return super.update(id, property, update);
            }
        };
        FormOptionsAppStamp.reset(rows, 0, 0);
        check();
        // a save this node could not evict for
        changed(false);
        try {
            FormOptionsAppStamp.flush(APP);
            fail("the Error is not caught");
        } catch (NoClassDefFoundError expected) {
            // thrown to the task
        }
        FormOptionsAppStamp.unschedule(APP);
        fail[0] = false;
        assertTrue(changed(true) > 0);
        FormOptionsAppStamp.flush(APP);
        assertEquals(1, rows.writes);
        // the kept save is written with the new one, and as it was not evicted here, the write is
        // not taken as seen
        assertEquals(1, check());
    }

    @Test
    public void givingUpEvictsHereOnTheNextCheck() {
        Rows rows = rows();
        check();
        rows.down = true;
        // a save this node could not evict for (a restricted caller), whose stamp is never written
        assertTrue(changed(false) > 0);
        while (FormOptionsAppStamp.flush(APP) > 0) {
            // tried until given up
        }
        rows.down = false;
        assertEquals(1, check());
    }

    // a cache backed by a concurrent map, for the eviction
    private static Cache cache(final ConcurrentHashMap<Object, Object> store) {
        return (Cache) Proxy.newProxyInstance(Cache.class.getClassLoader(), new Class[]{Cache.class}, new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) {
                String name = method.getName();
                if (name.equals("remove") && args.length == 1) {
                    return store.remove(args[0]) != null;
                }
                if (name.equals("iterator")) {
                    List<Cache.Entry> entries = new ArrayList<Cache.Entry>();
                    for (final Map.Entry<Object, Object> e : store.entrySet()) {
                        entries.add(entry(e.getKey(), e.getValue()));
                    }
                    return entries.iterator();
                }
                throw new UnsupportedOperationException(name);
            }
        });
    }

    private static Cache.Entry entry(final Object key, final Object value) {
        return (Cache.Entry) Proxy.newProxyInstance(Cache.Entry.class.getClassLoader(), new Class[]{Cache.Entry.class}, new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (method.getName().equals("getKey")) {
                    return key;
                }
                if (method.getName().equals("getValue")) {
                    return value;
                }
                throw new UnsupportedOperationException(method.getName());
            }
        });
    }

    @Test
    public void evictAppRemovesEveryVersionOfTheAppOnly() {
        ConcurrentHashMap<Object, Object> store = new ConcurrentHashMap<Object, Object>();
        String v1 = APP + "1::org.joget.apps.form.lib.FormOptionsBinder::{\"formDefId\":\"status\"}";
        String v2 = APP + "2::org.joget.plugin.enterprise.JdbcOptionsBinder::{\"sql\":\"select 1\"}";
        String otherApp = FormOptionsCacheAspect.buildCacheKeyPrefix("default", "app2") + "1::org.joget.apps.form.lib.FormOptionsBinder::{\"formDefId\":\"status\"}";
        // an app whose id starts with this app's id, and the same app in another profile
        String longerApp = FormOptionsCacheAspect.buildCacheKeyPrefix("default", "app10") + "1::org.joget.apps.form.lib.FormOptionsBinder::{\"formDefId\":\"status\"}";
        String otherProfile = FormOptionsCacheAspect.buildCacheKeyPrefix("tenant2", "app1") + "1::org.joget.apps.form.lib.FormOptionsBinder::{\"formDefId\":\"status\"}";
        String marker = FormOptionsCacheAspect.LAST_ACTIVE_CACHE_KEY_PREFIX + v1;
        for (String key : new String[]{v1, v2, otherApp, longerApp, otherProfile}) {
            store.put(key, "rows");
        }
        store.put(marker, "active");
        FormOptionsCacheAspect.evictApp(cache(store), APP, true);
        assertFalse(store.containsKey(v1));
        assertFalse(store.containsKey(v2));
        assertTrue(store.containsKey(otherApp));
        assertTrue(store.containsKey(longerApp));
        assertTrue(store.containsKey(otherProfile));
        // the idle marker keeps the sync's own schedule
        assertTrue(store.containsKey(marker));
    }

    @Test
    public void savesOfOtherNodesSinceTheLastLookAreEvictedTogether() {
        Rows rows = rows();
        check();
        rows.otherNodeSaves("item", "app_fd_item");
        rows.otherNodeSaves("status", "app_fd_status");
        rows.otherNodeSaves("item", "app_fd_item");
        Counting after = checked();
        assertEquals(1, after.evicted);
        assertEquals(0, after.all);
        assertEquals(java.util.Arrays.asList(new FormOptionsAppStamp.Save("item", "app_fd_item"), SAVE), after.saved);
    }

    @Test
    public void ownSaveIsWrittenWithWhatItSaved() {
        Rows rows = rows();
        check();
        FormOptionsAppStamp.changed(APP, new FormOptionsAppStamp.Save("item", "app_fd_item"), true);
        FormOptionsAppStamp.changed(APP, SAVE, true);
        FormOptionsAppStamp.flush(APP);
        List<FormOptionsAppStamp.Line> lines = FormOptionsAppStamp.parse(rows.stamp());
        assertEquals(1, lines.size());
        assertEquals(java.util.Arrays.asList(new FormOptionsAppStamp.Save("item", "app_fd_item"), SAVE), lines.get(0).saves);
    }

    @Test
    public void nodeThatMissedSavesTheRowNoLongerListsEvictsAll() {
        Rows rows = rows();
        // the node has seen a save, which more saves then push out of the row
        rows.otherNodeSaves();
        check();
        for (int i = 0; i <= FormOptionsAppStamp.MAX_LINES; i++) {
            rows.otherNodeSaves();
        }
        assertEquals(FormOptionsAppStamp.MAX_LINES, rows.lines());
        Counting after = checked();
        assertEquals(1, after.all);
        assertEquals(1, after.allRerun);
        assertTrue(after.saved.isEmpty());
        assertEquals(0, check());
    }

    @Test
    public void nodeThatSawNoRowEvictsWhatTheNewRowLists() {
        Rows rows = rows();
        check();
        rows.otherNodeSaves();
        Counting after = checked();
        assertEquals(0, after.all);
        assertEquals(java.util.Collections.singletonList(SAVE), after.saved);
    }

    @Test
    public void nodeThatSawNoRowEvictsAllOnceTheRowHasDroppedLines() {
        Rows rows = rows();
        check();
        for (int i = 0; i < FormOptionsAppStamp.MAX_LINES + 5; i++) {
            rows.otherNodeSaves();
        }
        assertEquals(1, checked().all);
    }

    @Test
    public void lineNamingNoFormEvictsAll() {
        Rows rows = rows();
        check();
        rows.otherNodeSaves();
        // as an earlier version of the stamp writes it: a stamp alone
        rows.otherNodeWrites(java.util.UUID.randomUUID().toString());
        Counting after = checked();
        assertEquals(1, after.allRerun);
        assertTrue(after.saved.isEmpty());
    }

    @Test
    public void rowOfAnEarlierVersionIsReadAsOneSave() {
        List<FormOptionsAppStamp.Line> lines = FormOptionsAppStamp.parse("3f0c5f7e-8a9e-4f53-9b1c-2a0f6a4d6c11");
        assertEquals(1, lines.size());
        assertEquals("3f0c5f7e-8a9e-4f53-9b1c-2a0f6a4d6c11", lines.get(0).stamp);
        assertEquals(null, lines.get(0).saves);
    }

    @Test
    public void burstOfManyFormsWritesALineNamingNone() {
        Rows rows = rows();
        FormOptionsAppStamp.reset(rows, 0, 60000);
        check();
        for (int i = 0; i <= FormOptionsAppStamp.MAX_FORMS; i++) {
            FormOptionsAppStamp.changed(APP, new FormOptionsAppStamp.Save("form" + i, "app_fd_form" + i), true);
        }
        FormOptionsAppStamp.flush(APP);
        assertEquals(null, FormOptionsAppStamp.parse(rows.stamp()).get(0).saves);
    }

    @Test
    public void saveOfNoFormWritesALineNamingNone() {
        Rows rows = rows();
        FormOptionsAppStamp.changed(APP, new FormOptionsAppStamp.Save("", "app_fd_x"), true);
        FormOptionsAppStamp.flush(APP);
        assertEquals(null, FormOptionsAppStamp.parse(rows.stamp()).get(0).saves);
    }

    @Test
    public void nameThatCannotBeWrittenMakesALineNamingNone() {
        String line = FormOptionsAppStamp.line("s1", java.util.Collections.singleton(new FormOptionsAppStamp.Save("bad\tid", "t")));
        assertEquals("s1", line);
        assertEquals(null, FormOptionsAppStamp.parse(line).get(0).saves);
        String fine = FormOptionsAppStamp.line("s2", java.util.Collections.singleton(new FormOptionsAppStamp.Save("status", "")));
        assertEquals(java.util.Collections.singletonList(new FormOptionsAppStamp.Save("status", "")), FormOptionsAppStamp.parse(fine).get(0).saves);
    }

    @Test
    public void rowKeepsTheLastLines() {
        String value = null;
        for (int i = 0; i < FormOptionsAppStamp.MAX_LINES + 10; i++) {
            value = FormOptionsAppStamp.append(value, "s" + i + "\tf\tt");
        }
        List<FormOptionsAppStamp.Line> lines = FormOptionsAppStamp.parse(value);
        assertEquals(FormOptionsAppStamp.MAX_LINES, lines.size());
        assertEquals("s10", lines.get(0).stamp);
        assertEquals("s" + (FormOptionsAppStamp.MAX_LINES + 9), lines.get(lines.size() - 1).stamp);
    }

    @Test
    public void loadReadsTheStampItStartsFromWithoutMarkingTheAppSeen() {
        Rows rows = rows();
        rows.otherNodeSaves();
        String latest = FormOptionsAppStamp.parse(rows.stamp()).get(0).stamp;
        // a load starting on a node that has not looked at the app yet
        assertEquals(latest, FormOptionsAppStamp.baseline(APP));
        assertEquals(1, rows.reads);
        // the node's first look still happens, and keeps what was loaded from that stamp
        Counting first = checked();
        assertEquals(1, first.firstLooks);
        assertEquals(latest, first.from);
        rows.otherNodeSaves("item", "app_fd_item");
        assertEquals(java.util.Collections.singletonList(new FormOptionsAppStamp.Save("item", "app_fd_item")), checked().saved);
        // once the node has looked, a load does not read the row
        assertEquals(null, FormOptionsAppStamp.baseline(APP));
        assertEquals(3, rows.reads);
    }

    @Test
    public void failedReadBeforeALoadDoesNotFailIt() {
        Rows rows = rows();
        rows.down = true;
        assertEquals(null, FormOptionsAppStamp.baseline(APP));
        rows.down = false;
        // the load has no stamp of its own, so the node's first look takes it as of unknown age
        assertEquals(1, checked().firstLooks);
    }

    @Test
    public void longNamesStillFitTheColumn() {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < 400; i++) {
            name.append('f');
        }
        java.util.Set<FormOptionsAppStamp.Save> saves = new java.util.LinkedHashSet<FormOptionsAppStamp.Save>();
        for (int i = 0; i < FormOptionsAppStamp.MAX_FORMS; i++) {
            saves.add(new FormOptionsAppStamp.Save(name + "" + i, name + "t" + i));
        }
        // a line too long for the column names no form
        assertEquals("s", FormOptionsAppStamp.line("s", saves));
        String value = null;
        for (int i = 0; i < FormOptionsAppStamp.MAX_LINES; i++) {
            // about 1400 characters a line: thirty of them are longer than the value keeps
            String half = name.toString() + name.substring(0, 300);
            value = FormOptionsAppStamp.append(value, FormOptionsAppStamp.line("s" + i, java.util.Collections.singleton(new FormOptionsAppStamp.Save(half, half))));
        }
        assertTrue(value.length() <= FormOptionsAppStamp.MAX_VALUE_CHARS);
        List<FormOptionsAppStamp.Line> lines = FormOptionsAppStamp.parse(value);
        assertEquals("s" + (FormOptionsAppStamp.MAX_LINES - 1), lines.get(lines.size() - 1).stamp);
    }

    @Test
    public void serversFileWithoutThisNodeChangesNothing() {
        rows();
        FormOptionsAppStamp.force(null);
        final String[][] listed = {nodes("node1", "node2")};
        FormOptionsAppStamp.serversFrom(() -> listed[0]);
        assertTrue(FormOptionsAppStamp.enabled());
        // two nodes registered at once and one entry was lost: this node is not listed
        listed[0] = nodes("node2");
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_GRACE_MILLIS);
        assertTrue(FormOptionsAppStamp.enabled());
    }

    @Test
    public void nodeNotInAClusterNeitherReadsNorWrites() {
        Rows rows = rows();
        FormOptionsAppStamp.force(Boolean.FALSE);
        assertEquals(0, changed(true));
        FormOptionsAppStamp.flush(APP);
        assertEquals(0, check());
        FormOptionsAppStamp.baseline(APP);
        assertEquals(0, rows.reads);
        assertEquals(0, rows.writes);
        assertTrue(rows.rows.isEmpty());
    }

    @Test
    public void propertyDecidesWhetherTheStampIsUsed() {
        rows();
        FormOptionsAppStamp.force(null);
        String before = System.getProperty(FormOptionsAppStamp.CROSS_NODE_PROPERTY);
        try {
            System.setProperty(FormOptionsAppStamp.CROSS_NODE_PROPERTY, "true");
            assertTrue(FormOptionsAppStamp.enabled());
            System.setProperty(FormOptionsAppStamp.CROSS_NODE_PROPERTY, "false");
            assertFalse(FormOptionsAppStamp.enabled());
        } finally {
            if (before == null) {
                System.clearProperty(FormOptionsAppStamp.CROSS_NODE_PROPERTY);
            } else {
                System.setProperty(FormOptionsAppStamp.CROSS_NODE_PROPERTY, before);
            }
        }
    }

    private static String[] nodes(String... names) {
        return names;
    }

    @Test
    public void serversFileListingAnotherNodeTurnsTheStampOn() {
        rows();
        FormOptionsAppStamp.force(null);
        final String[][] listed = {nodes("node1")};
        FormOptionsAppStamp.serversFrom(() -> listed[0]);
        assertFalse(FormOptionsAppStamp.enabled());
        listed[0] = nodes("node1", "node2");
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        assertTrue(FormOptionsAppStamp.enabled());
    }

    @Test
    public void fullRowOfTheLongestLinesKeepsEveryLine() {
        assertTrue(FormOptionsAppStamp.MAX_LINES * (FormOptionsAppStamp.MAX_LINE_CHARS + 1) - 1 <= FormOptionsAppStamp.MAX_VALUE_CHARS);
        String value = null;
        for (int i = 0; i < FormOptionsAppStamp.MAX_LINES; i++) {
            String stamp = String.format("s%02d", i);
            int names = FormOptionsAppStamp.MAX_LINE_CHARS - stamp.length() - 2;
            StringBuilder form = new StringBuilder(), table = new StringBuilder();
            for (int c = 0; c < names / 2; c++) {
                form.append('f');
            }
            for (int c = names / 2; c < names; c++) {
                table.append('t');
            }
            String line = FormOptionsAppStamp.line(stamp, java.util.Collections.singleton(new FormOptionsAppStamp.Save(form.toString(), table.toString())));
            assertEquals(FormOptionsAppStamp.MAX_LINE_CHARS, line.length());
            value = FormOptionsAppStamp.append(value, line);
        }
        List<FormOptionsAppStamp.Line> lines = FormOptionsAppStamp.parse(value);
        // no line is dropped for its length: a node that saw the row before its first line can tell
        // the row may have dropped saves it missed, and evicts all of the app's options
        assertEquals(FormOptionsAppStamp.MAX_LINES, lines.size());
        assertEquals("s00", lines.get(0).stamp);
        assertEquals(null, FormOptionsAppStamp.savesAfter(lines, ""));
    }

    @Test
    public void aHangingServersFileReadHoldsUpNoOtherThread() throws Exception {
        rows();
        FormOptionsAppStamp.force(null);
        FormOptionsAppStamp.serversFrom(() -> nodes("node1", "node2"));
        assertTrue(FormOptionsAppStamp.enabled());
        final java.util.concurrent.CountDownLatch reading = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        FormOptionsAppStamp.serversFrom(() -> {
            reading.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return nodes("node1", "node2");
        });
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        Thread decider = new Thread(FormOptionsAppStamp::enabled);
        decider.start();
        try {
            assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS));
            // a reader that comes when the next check is due, the decider still reading
            FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
            java.util.concurrent.FutureTask<Boolean> other = new java.util.concurrent.FutureTask<Boolean>(FormOptionsAppStamp::enabled);
            new Thread(other).start();
            // the last answer, at once, while the decider is still reading
            assertTrue(other.get(5, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            release.countDown();
            decider.join(10000);
        }
    }

    @Test
    public void unreadableServersFileChangesNothing() {
        rows();
        FormOptionsAppStamp.force(null);
        final String[][] listed = {nodes()};
        FormOptionsAppStamp.serversFrom(() -> listed[0]);
        // no answer yet: the stamp is used
        assertTrue(FormOptionsAppStamp.enabled());
        listed[0] = nodes("node1");
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        assertFalse(FormOptionsAppStamp.enabled());
        // a read that fails, or lists nobody while the file is rewritten, keeps the last answer
        listed[0] = nodes();
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        assertFalse(FormOptionsAppStamp.enabled());
        listed[0] = null;
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        assertFalse(FormOptionsAppStamp.enabled());
        // after a cluster was seen, an empty list keeps the stamp on
        listed[0] = nodes("node1", "node2");
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        assertTrue(FormOptionsAppStamp.enabled());
        listed[0] = nodes();
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_GRACE_MILLIS);
        assertTrue(FormOptionsAppStamp.enabled());
        listed[0] = nodes("node1");
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_GRACE_MILLIS);
        assertFalse(FormOptionsAppStamp.enabled());
        FormOptionsAppStamp.serversFrom(() -> { throw new IllegalStateException("shared folder gone"); });
        listed[0] = nodes("node1", "node2");
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        assertFalse(FormOptionsAppStamp.enabled());
    }

    @Test
    public void nodeLeftAloneKeepsTheStampForAWhile() {
        rows();
        FormOptionsAppStamp.force(null);
        final String[][] listed = {nodes("node1", "node2")};
        FormOptionsAppStamp.serversFrom(() -> listed[0]);
        assertTrue(FormOptionsAppStamp.enabled());
        // the other node leaves: its last saves are still read for the grace time
        listed[0] = nodes("node1");
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        assertTrue(FormOptionsAppStamp.enabled());
        // still on just before the grace time ends, off once it has
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_GRACE_MILLIS - 3 * FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        assertTrue(FormOptionsAppStamp.enabled());
        FormOptionsAppStamp.ageClusterCheck(3 * FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        assertFalse(FormOptionsAppStamp.enabled());
    }

    @Test
    public void serversFileIsReadAtMostOnceASecond() {
        rows();
        FormOptionsAppStamp.force(null);
        final int[] reads = {0};
        FormOptionsAppStamp.serversFrom(() -> { reads[0]++; return nodes("node1", "node2"); });
        for (int i = 0; i < 50; i++) {
            FormOptionsAppStamp.enabled();
        }
        assertEquals(1, reads[0]);
        // read again once the second has passed
        FormOptionsAppStamp.ageClusterCheck(FormOptionsAppStamp.CLUSTER_CHECK_MILLIS);
        FormOptionsAppStamp.enabled();
        assertEquals(2, reads[0]);
    }
}
