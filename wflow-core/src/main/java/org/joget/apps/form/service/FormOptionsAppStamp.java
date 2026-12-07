package org.joget.apps.form.service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ServerUtil;
import org.joget.commons.util.SetupManager;

// Each node keeps its own cached options, so a save evicts the options it affects on the saving node
// only. This stamp tells the other nodes of a cluster, with or without a shared cache. The app's row in
// wf_setup (the profile's own database) lists the app's last saves, oldest first, one line each: a new
// stamp, then the forms saved and their tables. A node reads the row of an app it serves cached options
// of at most once a second, and for the saves after the last one it saw, evicts the options they
// affect, by the same rule as the saving node. A node that cannot tell what it missed (the save it saw
// last is no longer in the row, or a line names no form) evicts all of the app's options.
// A node that is not in a cluster neither reads nor writes the row.
final class FormOptionsAppStamp {

    // kept out of the audit trail, as the other cache stamps in wf_setup are
    static final String PROPERTY_PREFIX = "CACHE_LAST_CLEAR_FORMOPTIONS_";
    // how often a node reads an app's stamp; a save on another node shows within about this long
    static final long CHECK_MILLIS = 1000;
    // how often a node writes an app's stamp; saves within this time of the last write wait for one
    // delayed write, so a grid saving many rows writes about once
    static final long WRITE_MILLIS = 1000;
    // how many times the delayed write is tried again after a failed write before it gives up
    static final int MAX_WRITE_RETRIES = 3;
    // apps a node remembers; past this it forgets the apps it has not used for IDLE_MILLIS, which
    // costs each forgotten app one eviction should it be used again
    static final int MAX_APPS = 10000;
    static final long IDLE_MILLIS = 10 * 60 * 1000L;
    // A write asked for this long ago that has not run counts as lost (its task was dropped, by a
    // shutdown or an error while it was handed over), and the next save asks for a new one.
    static final long LOST_MILLIS = 60 * 1000L;
    // the saves an app's row keeps; a node that missed more than these evicts all of the app's options
    static final int MAX_LINES = 30;
    // the forms one line names; a write for the saves of more forms names none, which stands for all
    static final int MAX_FORMS = 10;
    // the longest line written, and the longest value kept: well within a 64 KB text column, whatever
    // the length of the names. MAX_LINES lines of the longest length fit in the value, so lines are
    // only ever dropped by their count, and a node that missed them can tell
    static final int MAX_LINE_CHARS = 999;
    static final int MAX_VALUE_CHARS = 30000;
    // "true" or "false" has the stamp used or not, whatever the node finds; otherwise it is used while
    // the servers file shared by the nodes lists more than one. Nodes must have names of their own
    // (wflow.name) to be told apart there.
    static final String CROSS_NODE_PROPERTY = "wflow.formOptionsCache.crossNode";
    // how often a node reads the servers file; the read only looks at the file's time unless it changed
    static final long CLUSTER_CHECK_MILLIS = 1000L;
    // how long the stamp stays in use after the file last listed another node, so the saves made just
    // before a node left still reach the others, and a file being rewritten turns nothing off
    static final long CLUSTER_GRACE_MILLIS = 60 * 1000L;
    // taken as the last save seen when a node is to evict all of the app's options: no line has it
    private static final String NONE_SEEN = "-";

    // A save of a form's data, as the other nodes are told of it. The table is "" when not known.
    static final class Save {
        final String formDefId;
        final String tableName;

        Save(String formDefId, String tableName) {
            this.formDefId = (formDefId != null) ? formDefId : "";
            this.tableName = (tableName != null) ? tableName : "";
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Save && formDefId.equals(((Save) o).formDefId) && tableName.equals(((Save) o).tableName);
        }

        @Override
        public int hashCode() {
            return formDefId.hashCode() * 31 + tableName.hashCode();
        }

        @Override
        public String toString() {
            return formDefId + "/" + tableName;
        }
    }

    // What a node evicts for the saves of other nodes.
    interface Evictor {
        // all of the app's options; rerunLoading: whether loads of them that are running run again
        void evictAll(boolean rerunLoading);

        // the node's first look at the app: the options, and the loads running, that did not start
        // from the stamp latest (see baseline) are of unknown age and go, or run again
        void evictUnlessFrom(String latest);

        // the options the saves affect; loads of them that are running run again
        void evictSaved(Collection<Save> saves);
    }

    // Where the stamps are kept. The rows are written straight through the DAO, not the setup
    // manager, whose save would have every node reload all of its settings.
    interface Store {
        // the value of the row with this id, read from the database by its primary key, so the read
        // costs the same however large the table is; empty when there is no row
        Collection<String> read(String id);

        // replaces the value of the row with this id by update(its value), creating the row when there
        // is none (update is then given null), as one step; returns the value before, null for no row
        String update(String id, String property, UnaryOperator<String> update);
    }

    static final Store SETUP_STORE = new Store() {
        public Collection<String> read(String id) {
            return setupManager().getSetupDao().findFreshValueById(id);
        }

        public String update(String id, String property, UnaryOperator<String> update) {
            return setupManager().getSetupDao().updateValue(id, property, update);
        }

        private SetupManager setupManager() {
            return (SetupManager) AppUtil.getApplicationContext().getBean("setupManager");
        }
    };

    // The saves of an app noted and not written yet: whether this node has evicted what every one of
    // them affects, and the saves, or null for more than MAX_FORMS or a save of no form.
    static final class Pending {
        final boolean evictedHere;
        final Set<Save> saves;

        Pending(boolean evictedHere, Set<Save> saves) {
            this.evictedHere = evictedHere;
            this.saves = saves;
        }

        static Pending of(Save save, boolean evictedHere) {
            if (save == null || save.formDefId.isEmpty()) {
                return new Pending(evictedHere, null);
            }
            return new Pending(evictedHere, Collections.singleton(save));
        }

        Pending merge(Pending other) {
            Set<Save> all = null;
            if (saves != null && other.saves != null) {
                all = new LinkedHashSet<Save>(saves);
                all.addAll(other.saves);
                if (all.size() > MAX_FORMS) {
                    all = null;
                }
            }
            return new Pending(evictedHere && other.evictedHere, all);
        }
    }

    // One line of an app's row: a save's stamp and what it saved, null when it does not say.
    static final class Line {
        final String stamp;
        final List<Save> saves;

        Line(String stamp, List<Save> saves) {
            this.stamp = stamp;
            this.saves = saves;
        }
    }

    private static volatile Store store = SETUP_STORE;
    private static volatile long checkMillis = CHECK_MILLIS;
    private static volatile long writeMillis = WRITE_MILLIS;

    // the stamp of the last save seen, by app ("" for no save), and when the row was read
    private static final Map<String, String> SEEN = new ConcurrentHashMap<String, String>();
    private static final Map<String, Long> CHECKED = new ConcurrentHashMap<String, Long>();
    // Apps whose stamp a thread is reading, or writing, now. No lock is held across a database call,
    // so a slow database of one app (or tenant) never holds up the readers and savers of another.
    private static final Set<String> CHECKING = ConcurrentHashMap.newKeySet();
    private static final Set<String> WRITING = ConcurrentHashMap.newKeySet();
    // when idle apps were last looked for, so a node whose apps are all in use looks at most once a second
    private static volatile Long lastForget = null;
    private static volatile int maxApps = MAX_APPS;
    private static volatile long idleMillis = IDLE_MILLIS;
    // when an app's stamp was last written by this node
    private static final Map<String, Long> WRITTEN = new ConcurrentHashMap<String, Long>();
    // apps with saves whose stamp is not written yet
    private static final Map<String, Pending> PENDING = new ConcurrentHashMap<String, Pending>();
    // apps whose write has been asked for, and when
    private static final Map<String, Long> SCHEDULED = new ConcurrentHashMap<String, Long>();
    // failed writes in a row, by app
    private static final Map<String, Integer> RETRIES = new ConcurrentHashMap<String, Integer>();

    // whether the stamp is in use, as last decided; when the file was last read; when it last listed
    // another node (null: never)
    private static volatile Boolean clustered = null;
    private static volatile long clusterCheckedAt = 0;
    private static volatile Long clusterSeenAt = null;
    private static final java.util.concurrent.locks.ReentrantLock CLUSTER_LOCK = new java.util.concurrent.locks.ReentrantLock();
    // for tests: used or not whatever the node finds; null to look
    private static volatile Boolean forced = null;
    // the servers file's nodes; for tests, a list of their own
    private static volatile java.util.function.Supplier<String[]> servers = ServerUtil::getServerList;
    // this node's name in that file; for tests, a name of their own
    private static volatile java.util.function.Supplier<String> ownName = ServerUtil::getServerName;

    private FormOptionsAppStamp() {
    }

    // Whether the stamp is used: on a node of a cluster, or as CROSS_NODE_PROPERTY says. A single node
    // has no other node to tell, so its saves write nothing and its reads read nothing.
    static boolean enabled() {
        Boolean given = forced;
        if (given != null) {
            return given;
        }
        try {
            String set = System.getProperty(CROSS_NODE_PROPERTY);
            if (set != null && !set.trim().isEmpty()) {
                return Boolean.parseBoolean(set.trim());
            }
        } catch (RuntimeException e) {
            // not allowed to read it here: look at the servers file
        }
        Boolean found = clustered;
        long now = clockMillis();
        if (found == null || now - clusterCheckedAt >= CLUSTER_CHECK_MILLIS) {
            // one thread decides; the others go on with the last answer, or wait for the first one. Once
            // there is an answer, a read of the servers file that hangs (a shared folder gone away)
            // holds up no other thread
            if (found != null) {
                if (!CLUSTER_LOCK.tryLock()) {
                    return found;
                }
            } else {
                CLUSTER_LOCK.lock();
            }
            try {
                found = clustered;
                if (found == null || now - clusterCheckedAt >= CLUSTER_CHECK_MILLIS) {
                    clusterCheckedAt = now;
                    found = decide(found, now);
                    if (!found.equals(clustered)) {
                        LogUtil.info(FormOptionsAppStamp.class.getName(), found
                                ? "This node is in a cluster, or cannot read its servers file: saves are told to the other nodes through wf_setup"
                                : "This node is not in a cluster: saves are not told to other nodes (set -D" + CROSS_NODE_PROPERTY + "=true if it is)");
                    }
                    clustered = found;
                }
            } finally {
                CLUSTER_LOCK.unlock();
            }
        }
        return found;
    }

    // From the servers file: another node listed means a cluster, this node alone means none once no
    // other was listed for CLUSTER_GRACE_MILLIS. A file that cannot be read lists no node (the read
    // swallows its errors), and that, like a file without this node, changes nothing; with no answer
    // yet, the stamp is used.
    private static Boolean decide(Boolean before, long now) {
        int nodes;
        try {
            String[] listed = servers.get();
            nodes = (listed != null) ? listed.length : 0;
            // a file that does not list this node, as when two nodes registered at the same moment
            // and one overwrote the other, cannot tell whether there are others
            if (nodes > 0 && !java.util.Arrays.asList(listed).contains(ownName.get())) {
                nodes = 0;
            }
        } catch (RuntimeException e) {
            nodes = 0;
        }
        if (nodes > 1) {
            clusterSeenAt = now;
            return Boolean.TRUE;
        }
        if (nodes == 0) {
            return (before != null) ? before : Boolean.TRUE;
        }
        Long seen = clusterSeenAt;
        return seen != null && now - seen < CLUSTER_GRACE_MILLIS;
    }

    // Notes a save of the app's form data for the other nodes. The stamp is not written here, on the
    // saver's own thread: the caller has flush(..) run by a background thread after the time returned,
    // which is at least 1 ms, and at least WRITE_MILLIS after the last write, so a burst of saves
    // writes about once; 0 when that write has been asked for already, or nothing is to be written.
    // save: what was saved, null when not known. evictedHere: whether this node has evicted what the
    // save affects. Never throws: the save itself has succeeded already.
    static long changed(String appKey, Save save, boolean evictedHere) {
        try {
            if (!enabled()) {
                return 0;
            }
            // added before the write is asked for, so a write that starts in between takes it along
            PENDING.merge(appKey, Pending.of(save, evictedHere), Pending::merge);
            if (!askForWrite(appKey)) {
                return 0;
            }
            Long written = WRITTEN.get(appKey);
            long wait = (written == null) ? 0 : writeMillis - (clockMillis() - written);
            return Math.max(wait, 1);
        } catch (RuntimeException e) {
            LogUtil.warn(FormOptionsAppStamp.class.getName(), "Could not tell the other nodes about a save of " + appKey + ": " + e);
            return 0;
        }
    }

    // Writes the stamp of saves that waited for it. Does nothing when none are waiting. Returns how
    // long to wait before it must be called again, when the write failed; 0 otherwise.
    static long flush(String appKey) {
        try {
            // one write of the app at a time on this node, or the later would take the earlier's
            // stamp for another node's
            if (!WRITING.add(appKey)) {
                // this write stays asked for, and runs after the one in progress
                SCHEDULED.put(appKey, clockMillis());
                return Math.max(writeMillis, 1);
            }
            try {
                SCHEDULED.remove(appKey);
                Pending pending = PENDING.remove(appKey);
                if (pending == null) {
                    return 0;
                }
                boolean written = false;
                try {
                    written = write(appKey, pending);
                } finally {
                    if (!written) {
                        // kept for the next write, with any save noted meanwhile, even when the
                        // write ended in an Error
                        PENDING.merge(appKey, pending, Pending::merge);
                    }
                }
                return written ? 0 : retryLater(appKey);
            } finally {
                WRITING.remove(appKey);
            }
        } catch (RuntimeException e) {
            LogUtil.warn(FormOptionsAppStamp.class.getName(), "Could not tell the other nodes about a save of " + appKey + ": " + e);
            return 0;
        }
    }

    // The delayed write of the app is not to be waited for any more: its task could not be started.
    static void unschedule(String appKey) {
        SCHEDULED.remove(appKey);
    }

    // Adds a line for the saves to the app's row, and tells whether it could. Called by the app's only
    // writer on this node.
    private static boolean write(String appKey, Pending pending) {
        // saves after a write, even a failed one, wait for the delayed write
        remember(WRITTEN, appKey, clockMillis());
        String seen = SEEN.get(appKey);
        try {
            String stamp = newStamp();
            final String line = line(stamp, pending.saves);
            String before = store.update(rowId(appKey), property(appKey), new UnaryOperator<String>() {
                public String apply(String current) {
                    return append(current, line);
                }
            });
            // When the row's last save was the one this node saw last, no other node has saved since,
            // and the node has seen this save too, once it has evicted what its saves affect.
            if (pending.evictedHere && seen != null && seen.equals(lastStamp(parse(before)))) {
                SEEN.replace(appKey, seen, stamp);
            }
            RETRIES.remove(appKey);
            return true;
        } catch (RuntimeException e) {
            LogUtil.warn(FormOptionsAppStamp.class.getName(), "Could not tell the other nodes about a save of " + appKey + " yet: " + e);
            return false;
        }
    }

    // After a failed write: the time to wait before the delayed write tries again, or 0 once it has
    // tried enough, when the saves are given up on (other nodes then see them at their own refresh).
    private static long retryLater(String appKey) {
        int tries = RETRIES.containsKey(appKey) ? RETRIES.get(appKey) + 1 : 1;
        RETRIES.put(appKey, tries);
        if (tries > MAX_WRITE_RETRIES) {
            PENDING.remove(appKey);
            RETRIES.remove(appKey);
            // a save this node could not evict for has all of the app evicted at this node's next check
            remember(SEEN, appKey, NONE_SEEN);
            LogUtil.warn(FormOptionsAppStamp.class.getName(), "Gave up telling the other nodes about saves of " + appKey);
            return 0;
        }
        return askForWrite(appKey) ? Math.max(writeMillis, 1) : 0;
    }

    // Asks for the app's write, unless it has been asked for already and not run yet. A write asked
    // for LOST_MILLIS ago or more is taken as lost and asked for again.
    private static boolean askForWrite(String appKey) {
        long now = clockMillis();
        Long asked = SCHEDULED.putIfAbsent(appKey, now);
        if (asked == null) {
            return true;
        }
        if (now - asked >= LOST_MILLIS && SCHEDULED.replace(appKey, asked, now)) {
            LogUtil.warn(FormOptionsAppStamp.class.getName(), "Asked again for the lost write of the stamp of " + appKey);
            return true;
        }
        return false;
    }

    // Has the evictor evict what the saves of other nodes since this node last looked affect. Reads
    // the row at most once every CHECK_MILLIS, unless forced. A reader that finds another thread
    // reading the app's row does not wait for it: it is served what is cached, as it would have been
    // a moment earlier. A forced check always reads. A failure of the read or of the evictor is the
    // caller's; both are tried again on the next read of the row.
    static void check(String appKey, Evictor evictor, boolean force) {
        if (!enabled()) {
            return;
        }
        if (!force && recentlyChecked(appKey)) {
            return;
        }
        boolean reading = CHECKING.add(appKey);
        if (!reading && !force) {
            return;
        }
        try {
            if (!force && recentlyChecked(appKey)) {
                return;
            }
            remember(CHECKED, appKey, clockMillis());
            List<Line> lines = parse(valueOf(store.read(rowId(appKey))));
            String latest = lastStamp(lines);
            String seen = SEEN.get(appKey);
            if (seen == null) {
                if (rememberIfAbsent(SEEN, appKey, latest) == null) {
                    // The node's first look at the app. What a load cached after reading this same
                    // stamp (see baseline) is up to date and stays; the rest is of unknown age.
                    try {
                        evictor.evictUnlessFrom(latest);
                    } catch (RuntimeException | Error e) {
                        SEEN.remove(appKey, latest);
                        throw e;
                    }
                    return;
                }
                seen = SEEN.get(appKey);
                if (seen == null) {
                    return;
                }
            }
            if (seen.equals(latest)) {
                return;
            }
            Collection<Save> saves = savesAfter(lines, seen);
            if (saves == null) {
                evictor.evictAll(true);
            } else {
                evictor.evictSaved(saves);
            }
            remember(SEEN, appKey, latest);
        } finally {
            if (reading) {
                CHECKING.remove(appKey);
            }
        }
    }

    // Called before a load of the app's options starts, on a node that has not looked at the app's row
    // yet: reads the row's last stamp, which the caller records with the load. The node's first look
    // then keeps what the load cached if the row has not moved on since. Returns null when the node
    // follows the app's row already (or is not in a cluster), or the read failed: the first look then
    // takes the load's options as of unknown age. Never throws.
    static String baseline(String appKey) {
        try {
            if (!enabled() || SEEN.containsKey(appKey)) {
                return null;
            }
            return lastStamp(parse(valueOf(store.read(rowId(appKey)))));
        } catch (RuntimeException e) {
            LogUtil.warn(FormOptionsAppStamp.class.getName(), "Could not read the stamp of " + appKey + " before loading its options: " + e);
            return null;
        }
    }

    private static boolean recentlyChecked(String appKey) {
        Long checked = CHECKED.get(appKey);
        return checked != null && clockMillis() - checked < checkMillis;
    }

    // the row's value; null for no row
    private static String valueOf(Collection<String> values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    // the lines of a row's value, oldest first; none for no row
    static List<Line> parse(String value) {
        List<Line> lines = new ArrayList<Line>();
        if (value == null) {
            return lines;
        }
        for (String text : value.split("\n")) {
            // only line ends are cut: a save's table can be the empty last name of its line
            text = text.replace("\r", "");
            if (text.trim().isEmpty()) {
                continue;
            }
            String[] parts = text.split("\t", -1);
            List<Save> saves = null;
            // a line of a stamp only, as one written by a node of an earlier version, names no form
            if (parts.length > 1 && parts.length % 2 == 1) {
                saves = new ArrayList<Save>();
                for (int i = 1; i < parts.length; i += 2) {
                    if (parts[i].isEmpty()) {
                        saves = null;
                        break;
                    }
                    saves.add(new Save(parts[i], parts[i + 1]));
                }
            }
            lines.add(new Line(parts[0], saves));
        }
        return lines;
    }

    // the stamp of the last line, "" for none
    private static String lastStamp(List<Line> lines) {
        return lines.isEmpty() ? "" : lines.get(lines.size() - 1).stamp;
    }

    // The saves after the one with the stamp seen, or null when that cannot be told: the stamp is not
    // in the row any more, or a line after it names no form. "" stands for the row before its first
    // line, so all of its lines are new, unless it has as many as it keeps and has dropped some.
    static Collection<Save> savesAfter(List<Line> lines, String seen) {
        int from;
        if ("".equals(seen)) {
            if (lines.size() >= MAX_LINES) {
                return null;
            }
            from = 0;
        } else {
            from = -1;
            for (int i = lines.size() - 1; i >= 0; i--) {
                if (lines.get(i).stamp.equals(seen)) {
                    from = i + 1;
                    break;
                }
            }
            if (from < 0) {
                return null;
            }
        }
        Set<Save> saves = new LinkedHashSet<Save>();
        for (int i = from; i < lines.size(); i++) {
            if (lines.get(i).saves == null) {
                return null;
            }
            saves.addAll(lines.get(i).saves);
        }
        return saves;
    }

    // a line for a save: its stamp, then each form and its table, separated by tabs; the stamp alone
    // when the saves are not known or a name could not be written in it
    static String line(String stamp, Collection<Save> saves) {
        StringBuilder line = new StringBuilder(stamp);
        if (saves != null) {
            StringBuilder named = new StringBuilder();
            for (Save save : saves) {
                if (!writable(save.formDefId) || !writable(save.tableName) || save.formDefId.isEmpty()) {
                    return stamp;
                }
                named.append('\t').append(save.formDefId).append('\t').append(save.tableName);
            }
            line.append(named);
        }
        return (line.length() > MAX_LINE_CHARS) ? stamp : line.toString();
    }

    private static boolean writable(String name) {
        return name.indexOf('\t') < 0 && name.indexOf('\n') < 0 && name.indexOf('\r') < 0;
    }

    // the row's value with the line added, keeping the last MAX_LINES lines
    static String append(String value, String line) {
        List<String> kept = new ArrayList<String>();
        if (value != null) {
            for (String text : value.split("\n")) {
                if (!text.trim().isEmpty()) {
                    kept.add(text);
                }
            }
        }
        kept.add(line);
        if (kept.size() > MAX_LINES) {
            kept = kept.subList(kept.size() - MAX_LINES, kept.size());
        }
        String joined = String.join("\n", kept);
        while (joined.length() > MAX_VALUE_CHARS && kept.size() > 1) {
            kept = kept.subList(1, kept.size());
            joined = String.join("\n", kept);
        }
        return joined;
    }

    // a value never written before
    private static String newStamp() {
        return UUID.randomUUID().toString();
    }

    // the same row on every node, so that all of them update one row
    static String rowId(String appKey) {
        return UUID.nameUUIDFromBytes((PROPERTY_PREFIX + appKey).getBytes(StandardCharsets.UTF_8)).toString();
    }

    // the row's property: named by its id, as the app key can be longer than the column
    static String property(String appKey) {
        return PROPERTY_PREFIX + rowId(appKey);
    }

    private static <T> void remember(Map<String, T> map, String appKey, T value) {
        if (map.size() >= maxApps && !map.containsKey(appKey)) {
            makeRoom(map);
        }
        map.put(appKey, value);
    }

    // as remember, unless the map has the app already; returns what it had
    private static <T> T rememberIfAbsent(Map<String, T> map, String appKey, T value) {
        if (map.size() >= maxApps && !map.containsKey(appKey)) {
            makeRoom(map);
        }
        return map.putIfAbsent(appKey, value);
    }

    // Forgets every app whose stamp this node has neither read nor written for IDLE_MILLIS, and when
    // that frees nothing in the full map, one app of it, so the apps in use keep what they know.
    private static void makeRoom(Map<String, ?> full) {
        long now = clockMillis();
        Long last = lastForget;
        if (last == null || now - last >= 1000) {
            lastForget = now;
            for (String app : new ArrayList<String>(full.keySet())) {
                if (!usedSince(CHECKED.get(app), now) && !usedSince(WRITTEN.get(app), now)) {
                    SEEN.remove(app);
                    CHECKED.remove(app);
                    WRITTEN.remove(app);
                }
            }
        }
        if (full.size() >= maxApps) {
            java.util.Iterator<String> i = full.keySet().iterator();
            if (i.hasNext()) {
                i.next();
                i.remove();
            }
        }
    }

    private static boolean usedSince(Long at, long now) {
        return at != null && now - at < idleMillis;
    }

    // a clock that only moves forward
    private static long clockMillis() {
        return System.nanoTime() / 1000000L;
    }

    // for tests: keep the stamps here (null: the setup table), read them at most every checkEvery and
    // write them at most every writeEvery, use them as on a cluster node, and forget the stamps seen
    static void reset(Store given, long checkEvery, long writeEvery) {
        store = (given != null) ? given : SETUP_STORE;
        checkMillis = checkEvery;
        writeMillis = writeEvery;
        SEEN.clear();
        CHECKED.clear();
        WRITTEN.clear();
        PENDING.clear();
        SCHEDULED.clear();
        RETRIES.clear();
        CHECKING.clear();
        WRITING.clear();
        lastForget = null;
        maxApps = MAX_APPS;
        idleMillis = IDLE_MILLIS;
        forced = Boolean.TRUE;
        clustered = null;
        clusterCheckedAt = 0;
        clusterSeenAt = null;
        servers = ServerUtil::getServerList;
        ownName = ServerUtil::getServerName;
    }

    // for tests: use the stamp or not (null: as the node finds)
    static void force(Boolean enabled) {
        forced = enabled;
        clustered = null;
        clusterCheckedAt = 0;
        clusterSeenAt = null;
    }

    // for tests: take the servers file's nodes from here
    static void serversFrom(java.util.function.Supplier<String[]> given) {
        servers = given;
        ownName = () -> "node1";
    }

    // for tests: has the servers file be read again on the next check, as if this long had passed
    static void ageClusterCheck(long millis) {
        clusterCheckedAt -= millis;
        Long seen = clusterSeenAt;
        if (seen != null) {
            clusterSeenAt = seen - millis;
        }
    }

    // for tests: how many apps the node knows the last stamp of
    static int appsSeen() {
        return SEEN.size();
    }

    // for tests: remember at most this many apps, and take an app unused this long as idle
    static void limitApps(int max, long idle) {
        maxApps = max;
        idleMillis = idle;
    }

    // for tests: has a write asked for be taken as asked for this long ago
    static void ageWriteAskedFor(String appKey, long millis) {
        SCHEDULED.computeIfPresent(appKey, (k, v) -> v - millis);
    }
}
