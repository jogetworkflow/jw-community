package org.joget.apps.form.service;

import java.util.List;
import java.util.concurrent.ScheduledFuture;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;

public class FormOptionsCacheTask implements Runnable {
    private final String profile;
    private String cacheKey;
    private List<String> resyncKeys;
    private String stampApp;
    private String stampWriteApp;
    private FormOptionsCacheAspect.Fill fillDone;
    private AppDefinition appDef;
    // set by the scheduling thread after the task may already be running, so it must be volatile
    private volatile ScheduledFuture scheduledFuture;

    // The profile is captured from the ambient context at CONSTRUCTION, never accepted from the caller:
    // the task later restores it on a pooled scheduler thread, and this class is exempted from the
    // profile-mutation guard. A caller-supplied profile would let untrusted code (plugin/BeanShell)
    // instantiate the task with another tenant's profile and, by running it from this exempted frame,
    // switch the ambient profile to one it does not own. Capturing getCurrentProfile() here pins the
    // task to the profile of whoever constructs it, so it can only ever run as that same tenant.
    public FormOptionsCacheTask(String cacheKey, AppDefinition appDef) {
        this.profile = DynamicDataSourceManager.getCurrentProfile();
        this.cacheKey = cacheKey;
        this.appDef = appDef;
    }

    // One-shot reload of the given cached entries. Kept on this class (not a plain Runnable) so the
    // security whitelist for HostManager.setCurrentProfile(..) still applies. The profile is captured
    // from the ambient context by the constructor, so this must be created on the thread that
    // performed the save.
    public static FormOptionsCacheTask forKeyResync(List<String> keys, AppDefinition appDef) {
        FormOptionsCacheTask task = new FormOptionsCacheTask(null, appDef);
        task.resyncKeys = keys;
        return task;
    }

    // One-shot load of the options a reader found missing; the fill is told once the load has been
    // picked up and once it has ended, whatever its outcome. Created on the reader's thread, for
    // its profile.
    static FormOptionsCacheTask forKeyFill(String cacheKey, AppDefinition appDef, FormOptionsCacheAspect.Fill fill) {
        FormOptionsCacheTask task = new FormOptionsCacheTask(cacheKey, appDef);
        task.fillDone = fill;
        return task;
    }

    // One-shot check of the app's stamp, for a reader that may not list the cache's keys. appPrefix is
    // the reader's own app key. Created on the reader's thread, for its profile.
    static FormOptionsCacheTask forStampCheck(String appPrefix, AppDefinition appDef) {
        FormOptionsCacheTask task = new FormOptionsCacheTask(null, appDef);
        task.stampApp = appPrefix;
        return task;
    }

    // One-shot write of the app's stamp for saves that waited for it. appKey is the saver's own app key.
    // Created on the saver's thread, for its profile.
    static FormOptionsCacheTask forStampWrite(String appKey) {
        FormOptionsCacheTask task = new FormOptionsCacheTask(null, null);
        task.stampWriteApp = appKey;
        return task;
    }

    public ScheduledFuture getScheduledFuture() {
        return scheduledFuture;
    }

    public void setScheduledFuture(ScheduledFuture scheduledFuture) {
        this.scheduledFuture = scheduledFuture;
    }

    @Override
    public void run() {
        try {
            if (fillDone != null) {
                boolean started = false;
                try {
                    fillDone.started();
                    AppUtil.setCurrentAppDefinition(appDef);
                    HostManager.setCurrentProfile(profile);
                    try {
                        started = true;
                        // runs fillDone itself, or hands it to a load of the key that is running
                        FormOptionsCacheAspect.fillOptionsCache(cacheKey, fillDone);
                    } finally {
                        HostManager.resetProfile();
                    }
                } finally {
                    if (!started) {
                        fillDone.run();
                    }
                }
                return;
            }
            if (stampWriteApp != null) {
                try {
                    HostManager.setCurrentProfile(profile);
                    long again = FormOptionsAppStamp.flush(stampWriteApp);
                    if (again > 0) {
                        // the write failed: tried again, in this same profile
                        FormOptionsCacheAspect.scheduleStampWrite(stampWriteApp, again);
                    }
                } catch (RuntimeException | Error e) {
                    // not to be waited for: the next save asks for a new one
                    FormOptionsAppStamp.unschedule(stampWriteApp);
                    throw e;
                } finally {
                    HostManager.resetProfile();
                }
                return;
            }
            if (stampApp != null) {
                AppUtil.setCurrentAppDefinition(appDef);
                try {
                    HostManager.setCurrentProfile(profile);
                    net.sf.ehcache.Cache cache = (net.sf.ehcache.Cache) AppUtil.getApplicationContext().getBean("formOptionsCache");
                    if (cache != null) {
                        FormOptionsCacheAspect.applyChangesOfOtherNodes(cache, appDef, false);
                    }
                } finally {
                    FormOptionsCacheAspect.STAMP_HANDOFFS.remove(stampApp);
                    HostManager.resetProfile();
                }
                return;
            }
            if (resyncKeys != null) {
                AppUtil.setCurrentAppDefinition(appDef);
                try {
                    HostManager.setCurrentProfile(profile);
                    for (String key : resyncKeys) {
                        // cleared before the reload so a save that lands meanwhile queues another one
                        FormOptionsCacheAspect.PENDING_RESYNC.remove(key);
                        try {
                            FormOptionsCacheAspect.syncOptionsCache(key);
                        } catch (Exception e) {
                            LogUtil.error(FormOptionsCacheAspect.class.getName(), e, "resync: " + key);
                        }
                    }
                } finally {
                    HostManager.resetProfile();
                }
                return;
            }
            // The idle marker is read in this task's own profile: a pooled scheduler thread can still
            // carry another tenant's profile, which does not see this tenant's marker, and the task
            // would then cancel itself before its first load.
            try {
                HostManager.setCurrentProfile(profile);
                if (FormOptionsCacheAspect.stopIfIdle(cacheKey, scheduledFuture, new FormOptionsCacheAspect.IdleCheck() {
                    public boolean idle() {
                        return FormOptionsCacheAspect.syncPaused(cacheKey);
                    }
                })) {
                    if (LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {
                        LogUtil.debug(FormOptionsCacheAspect.class.getName(), "Stop syncOptionsCache: " + cacheKey);
                    }
                } else {
                    AppUtil.setCurrentAppDefinition(appDef);
                    FormOptionsCacheAspect.syncOptionsCacheUnlessLoading(cacheKey);
                }
            } finally {
                // always reset, so the profile stack never leaks to the next task on this pooled thread
                HostManager.resetProfile();
            }
        } catch (Exception e) {
            LogUtil.error(FormOptionsCacheTask.class.getName(), e, "Profile : " + profile);
        } finally {
            // the scheduler's threads are pooled: the next task on this one must not find this app
            AppUtil.setCurrentAppDefinition(null);
        }
    }
}