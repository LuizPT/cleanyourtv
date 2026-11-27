package com.gathin.tvhome;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;

import java.io.File;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Runs only while a family profile has launched another app. Usage Access supplies package-level
 * foreground transitions; no window text or view hierarchy is read. It returns to Home at a limit.
 */
public final class FamilySessionMonitorService extends Service {
    static final String ACTION_STOP = "com.gathin.tvhome.action.STOP_FAMILY_SESSION";
    private static final String EXTRA_REQUEST = "monitor_request";
    private static final String EXTRA_PROFILE = "monitor_profile";
    private static final String CHANNEL_ID = "family-session";
    private static final int NOTIFICATION_ID = 2404;
    private static final long POLL_MS = 10_000L;
    private static final long HOME_RETRY_MS = 4_000L;

    // Activity and Service lifecycle callbacks share the main thread and the same process.
    private static FamilySessionMonitorService running;
    private static int request;
    private static Consumer<Boolean> pendingLaunch;
    private int lastStartId;

    static void startForLaunch(Context context, int profileLabel, Consumer<Boolean> onReady) {
        pendingLaunch = onReady;
        try {
            context.startForegroundService(new Intent(context, FamilySessionMonitorService.class)
                    .putExtra(EXTRA_REQUEST, ++request).putExtra(EXTRA_PROFILE, profileLabel));
        } catch (RuntimeException rejected) {
            pendingLaunch = null;
            onReady.accept(false);
        }
    }

    static void requestStop() {
        pendingLaunch = null;
        // No stopService(): Android 9 can kill the process if it tears down a pending FGS.
        if (running != null && running.lastStartId != 0) running.stopDeliveredStart();
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean clockTransitionPending = new AtomicBoolean();
    private final FamilyScreenTransitionPolicy screenTransitions = new FamilyScreenTransitionPolicy();
    private HandlerThread workerThread;
    private Handler workerHandler;
    private FamilyProfileStore store;
    private UsageStatsManager usageStats;
    private FamilyForegroundTracker tracker;
    private FamilyTimeOverlay timeOverlay;
    private boolean receiverRegistered;
    private volatile boolean finishing;
    private long lastHomeAttemptElapsed;
    private int overlayWarningMinutes;
    private long overlayWarningUntilElapsed;
    private volatile String overlayTerminalNotice;
    private boolean monitorFailureShown;

    private static boolean isFamilyClockChange(String action) {
        return Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_DATE_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action);
    }

    private boolean isAutomaticTimeEnabled() {
        try {
            return Settings.Global.getInt(getContentResolver(), Settings.Global.AUTO_TIME, 0) == 1;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean isAutomaticTimeZoneEnabled() {
        try {
            return Settings.Global.getInt(getContentResolver(), Settings.Global.AUTO_TIME_ZONE, 0) == 1;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (store == null || intent == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_TIMEZONE_CHANGED.equals(action)) TimeZone.setDefault(null);
            if (isFamilyClockChange(action)) {
                clockTransitionPending.set(true);
                Handler worker = workerHandler;
                if (worker != null) worker.post(FamilySessionMonitorService.this::pollForeground);
                return;
            }
            boolean screenOnAction = Intent.ACTION_SCREEN_ON.equals(action);
            if (!screenOnAction && !Intent.ACTION_SCREEN_OFF.equals(action)) return;
            boolean interactive = isScreenOn();
            if (screenOnAction != interactive) {
                Handler worker = workerHandler;
                if (worker != null) worker.postDelayed(
                        () -> handleScreenTransition(screenOnAction, isScreenOn()),
                        FamilyScreenTransitionPolicy.BROADCAST_STATE_SETTLE_MS);
                return;
            }
            handleScreenTransition(screenOnAction, interactive);
        }
    };

    private void handleScreenTransition(boolean screenOnAction, boolean deviceInteractive) {
        if (store == null) return;
        FamilyProfileStore.Snapshot before = store.snapshot(LocalDate.now(ZoneId.systemDefault()));
        boolean persistedScreenOff = before.sessionPending && !before.sessionScreenOn;
        FamilyScreenTransitionPolicy.Transition transition = screenTransitions.accept(
                screenOnAction, deviceInteractive, persistedScreenOff);
        if (transition == FamilyScreenTransitionPolicy.Transition.IGNORE) return;
        final boolean screenOn = transition == FamilyScreenTransitionPolicy.Transition.SCREEN_ON;
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        if (!screenOn) hideTimeBar();
        Handler worker = workerHandler;
        if (worker == null) return;
        worker.post(() -> {
            if (!store.isEnabled()) return;
            long wallMillis = now.toInstant().toEpochMilli();
            long elapsedMillis = SystemClock.elapsedRealtime();
            store.observeClockAutomatically(wallMillis, elapsedMillis, now.toLocalDate(),
                    ZoneId.systemDefault().getId(), isAutomaticTimeEnabled(),
                    isAutomaticTimeZoneEnabled());
            if (!screenOn) store.markReturnHomeOnWake();
            if (store.hasPendingSession()) {
                store.setSessionScreenOn(screenOn, now.toLocalDate(), wallMillis,
                        elapsedMillis, SystemClock.uptimeMillis());
            }
            if (screenOn && store.snapshot(now.toLocalDate()).mustReturnHome) {
                mainHandler.postDelayed(FamilySessionMonitorService.this::returnHome, 250L);
            }
        });
    }

    @Override public void onCreate() {
        super.onCreate();
        running = this;
        createNotificationChannel();
    }

    private void initializeMonitor() {
        workerThread = new HandlerThread("family-session-monitor");
        workerThread.start();
        workerHandler = new Handler(workerThread.getLooper());
        usageStats = (UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
        timeOverlay = new FamilyTimeOverlay(this);
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(screenReceiver, filter);
        receiverRegistered = true;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        int incoming = intent == null ? 0 : intent.getIntExtra(EXTRA_REQUEST, 0);
        boolean launchRequest = incoming != 0;
        Consumer<Boolean> launch = launchRequest && incoming == request ? pendingLaunch : null;
        if (launch != null) pendingLaunch = null;
        int profileLabel = intent == null ? 0 : intent.getIntExtra(EXTRA_PROFILE, 0);
        try {
            // Even a cancelled, empty or explicit STOP delivery must satisfy Android's
            // foreground obligation before the service can stop.
            startForeground(NOTIFICATION_ID, buildNotification(profileLabel));
        } catch (RuntimeException unavailable) {
            stopDeliveredStart();
            if (launch != null) launch.accept(false);
            return START_NOT_STICKY;
        }
        finishing = false;
        if ((launchRequest && launch == null) || (intent != null && ACTION_STOP.equals(intent.getAction()))) {
            stopDeliveredStart();
            return START_NOT_STICKY;
        }
        if (store == null) store = new FamilyProfileStore(new File(getFilesDir(), "family-profiles.properties"));
        if (!store.isEnabled() || !store.hasPendingSession()) {
            stopDeliveredStart();
            if (launch != null) launch.accept(false);
            return START_NOT_STICKY;
        }
        if (launch != null) {
            FamilyProfileStore.Snapshot snapshot = store.snapshot(LocalDate.now(ZoneId.systemDefault()));
            if (store.hasStorageError() || (snapshot.clockUncertain && shouldPollForeground(snapshot.sessionProfile))
                    || snapshot.mustReturnHome
                    || !FamilyUsageAccess.isGranted(this)
                    || getSystemService(UsageStatsManager.class) == null) {
                stopDeliveredStart();
                launch.accept(false);
                return START_NOT_STICKY;
            }
        }
        if (workerHandler == null) initializeMonitor();
        if (launch != null) launch.accept(true);
        if (finishing) return START_NOT_STICKY;
        if (workerHandler != null) {
            workerHandler.removeCallbacksAndMessages(null);
            workerHandler.post(() -> {
                if (finishing) return;
                FamilyProfileStore.Snapshot snapshot = store.snapshot(LocalDate.now(ZoneId.systemDefault()));
                if (!shouldPollForeground(snapshot.sessionProfile)) {
                    // Adult has no quota. Its session stays alive only to return to the launcher after
                    // a confirmed screen wake; UsageStats gaps and clock changes must not evict it.
                    if (snapshot.mustReturnHome && isScreenOn()) returnHome();
                    return;
                }
                if (usageStats == null || !FamilyUsageAccess.isGranted(FamilySessionMonitorService.this)) {
                    showMonitorFailure();
                    hideTimeBar();
                    returnHome();
                    schedulePoll();
                    return;
                }
                tracker = new FamilyForegroundTracker(snapshot.sessionPackageObserved
                        ? snapshot.sessionPackage : null);
                pollForeground();
                schedulePoll();
            });
        }
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // START_STICKY lets the system restore the monitor if it evicts the process during a session.
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        if (running == this) running = null;
        finishing = true;
        mainHandler.removeCallbacksAndMessages(null);
        if (workerHandler != null) workerHandler.removeCallbacksAndMessages(null);
        if (workerThread != null) workerThread.quitSafely();
        if (timeOverlay != null) timeOverlay.hide();
        if (receiverRegistered) {
            unregisterReceiver(screenReceiver);
            receiverRegistered = false;
        }
        super.onDestroy();
    }

    private void pollForeground() {
        if (!store.isEnabled() || !store.hasPendingSession()) {
            stopMonitor();
            return;
        }
        FamilyProfileStore.Snapshot session = store.snapshot(LocalDate.now(ZoneId.systemDefault()));
        if (!shouldPollForeground(session.sessionProfile)) return;
        if (!FamilyUsageAccess.isGranted(this)) {
            showMonitorFailure();
            hideTimeBar();
            returnHome();
            return;
        }

        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        long wallNow = now.toInstant().toEpochMilli();
        long elapsedNow = SystemClock.elapsedRealtime();
        long uptimeNow = SystemClock.uptimeMillis();
        if (clockTransitionPending.getAndSet(false)) {
            store.observeClockAutomatically(wallNow, elapsedNow, now.toLocalDate(),
                    ZoneId.systemDefault().getId(), isAutomaticTimeEnabled(),
                    isAutomaticTimeZoneEnabled());
        }
        FamilyProfileStore.Snapshot before = store.snapshot(now.toLocalDate());
        if (before.mustReturnHome) {
            hideTimeBar();
            if (isScreenOn()) returnHome();
            else store.setSessionScreenOn(false, now.toLocalDate(), wallNow, elapsedNow, uptimeNow);
            return;
        }
        if (before.clockUncertain || store.hasStorageError()) {
            hideTimeBar();
            returnHome();
            return;
        }

        if (tracker == null) tracker = new FamilyForegroundTracker(before.sessionPackageObserved
                ? before.sessionPackage : null);
        if (!readForegroundEvents(before, wallNow)) {
            showMonitorFailure();
            hideTimeBar();
            returnHome();
            return;
        }

        String packageName = tracker.foregroundPackage();
        FamilyMonitorPolicy.Foreground foreground = classifyForeground(packageName);
        boolean screenOn = isScreenOn();
        if (!screenOn) {
            store.setSessionScreenOn(false, now.toLocalDate(), wallNow, elapsedNow, uptimeNow);
            hideTimeBar();
            return;
        }
        if (store.snapshot(now.toLocalDate()).sessionScreenOn == false) {
            store.setSessionScreenOn(true, now.toLocalDate(), wallNow, elapsedNow, uptimeNow);
            // Waking in an app always returns to the launcher, where Adult must authenticate again.
            store.markReturnHomeOnWake();
            hideTimeBar();
            returnHome();
            return;
        }

        boolean isAppForeground = foreground == FamilyMonitorPolicy.Foreground.APP
                || foreground == FamilyMonitorPolicy.Foreground.SETTINGS;
        // The initial package saved by MainActivity is only the requested target. Persist a
        // foreground package only after UsageEvents has actually reported one.
        String observedPackage = foreground == FamilyMonitorPolicy.Foreground.LAUNCHER
                || foreground == FamilyMonitorPolicy.Foreground.UNKNOWN ? null : packageName;
        FamilyProfileStore.UsageUpdate update = store.setSessionForeground(isAppForeground, observedPackage,
                now.toLocalDate(), wallNow, elapsedNow, uptimeNow);
        if (!update.saved || store.hasStorageError()) {
            showMonitorFailure();
            hideTimeBar();
            returnHome();
            return;
        }
        if (!update.warningsMinutes.isEmpty() && update.remainingMs > 0L) {
            overlayWarningMinutes = FamilyTimeBarPolicy.warningMinutes(update.warningsMinutes, update.remainingMs);
            overlayWarningUntilElapsed = elapsedNow + 6_000L;
        }

        FamilyProfileStore.Snapshot current = store.snapshot(now.toLocalDate());
        String notice = currentOverlayNotice(elapsedNow);
        mainHandler.post(() -> {
            boolean barShown = updateTimeBar(current, now.toLocalDate(),
                    foreground == FamilyMonitorPolicy.Foreground.APP, screenOn, notice);
            if (!update.warningsMinutes.isEmpty() && update.remainingMs > 0L && !barShown) {
                Toast.makeText(this, getResources().getQuantityString(R.plurals.family_time_bar_warning,
                        overlayWarningMinutes, overlayWarningMinutes), Toast.LENGTH_LONG).show();
            }
        });
        long sessionAgeMs = Math.max(0L, wallNow - current.sessionStartedWallMs);
        FamilyMonitorPolicy.Action action = FamilyMonitorPolicy.decide(true, true, current.sessionPending,
                screenOn, current.sessionProfile, foreground, now,
                current.sessionProfile == FamilyProfileStore.Profile.XBOX ? current.xboxUsedMs : current.childUsedMs,
                current.sessionProfile == FamilyProfileStore.Profile.XBOX ? current.xboxExtensionMs : current.childExtensionMs,
                current.clockUncertain, current.sessionPackageObserved, sessionAgeMs,
                current.sessionProfile == FamilyProfileStore.Profile.XBOX
                        ? current.xboxSchedule : current.childSchedule,
                current.sessionDiagnostic, current.diagnosticRemainingMs());
        if (action == FamilyMonitorPolicy.Action.RETURN_HOME) {
            showEndNoticeIfNeeded(current, foreground, now.toLocalDate(), now);
            returnHome();
        } else if (action == FamilyMonitorPolicy.Action.FINISH_SESSION) {
            store.finishSession(now.toLocalDate(), wallNow, elapsedNow, uptimeNow);
            stopMonitor();
        } else if (action == FamilyMonitorPolicy.Action.STOP) {
            stopMonitor();
        }
    }

    private boolean updateTimeBar(FamilyProfileStore.Snapshot snapshot, LocalDate day,
                                  boolean foregroundApp, boolean screenOn, String notice) {
        if (timeOverlay == null) timeOverlay = new FamilyTimeOverlay(this);
        return timeOverlay.update(snapshot, day, foregroundApp, screenOn, notice);
    }

    private void hideTimeBar() {
        mainHandler.post(() -> { if (timeOverlay != null) timeOverlay.hide(); });
    }

    private String currentOverlayNotice(long elapsedNow) {
        if (overlayTerminalNotice != null) return overlayTerminalNotice;
        if (overlayWarningMinutes > 0 && elapsedNow < overlayWarningUntilElapsed) {
            return getResources().getQuantityString(R.plurals.family_time_bar_warning,
                    overlayWarningMinutes, overlayWarningMinutes);
        }
        overlayWarningMinutes = 0;
        return null;
    }

    private void showEndNoticeIfNeeded(FamilyProfileStore.Snapshot snapshot,
                                      FamilyMonitorPolicy.Foreground foreground, LocalDate day,
                                      ZonedDateTime now) {
        FamilyProfileStore.Profile profile = snapshot.sessionProfile;
        if (profile == null || profile == FamilyProfileStore.Profile.ADULT) return;
        if (snapshot.sessionDiagnostic) {
            boolean firstNotice = overlayTerminalNotice == null;
            overlayTerminalNotice = getString(R.string.family_diagnostic_complete);
            String notice = overlayTerminalNotice;
            mainHandler.post(() -> {
                boolean shown = updateTimeBar(snapshot, day,
                        foreground == FamilyMonitorPolicy.Foreground.APP, isScreenOn(), notice);
                if (firstNotice && !shown) Toast.makeText(this, notice, Toast.LENGTH_LONG).show();
            });
            return;
        }
        FamilyTimePolicy.Profile policyProfile = profile == FamilyProfileStore.Profile.XBOX
                ? FamilyTimePolicy.Profile.XBOX : FamilyTimePolicy.Profile.CHILD_TV;
        boolean xbox = profile == FamilyProfileStore.Profile.XBOX;
        long used = profile == FamilyProfileStore.Profile.XBOX ? snapshot.xboxUsedMs : snapshot.childUsedMs;
        long extension = profile == FamilyProfileStore.Profile.XBOX
                ? snapshot.xboxExtensionMs : snapshot.childExtensionMs;
        FamilyTimePolicy.Decision decision = FamilyTimePolicy.evaluate(policyProfile, now, used,
                extension, snapshot.clockUncertain, xbox ? snapshot.xboxSchedule : snapshot.childSchedule);
        if (decision.reason != FamilyTimePolicy.Reason.DAILY_LIMIT_REACHED
                && decision.reason != FamilyTimePolicy.Reason.OUTSIDE_HOURS) return;
        boolean firstNotice = overlayTerminalNotice == null;
        if (firstNotice) {
            overlayTerminalNotice = decision.reason == FamilyTimePolicy.Reason.DAILY_LIMIT_REACHED
                    ? getString(xbox ? R.string.family_time_bar_xbox_ended : R.string.family_time_bar_child_ended)
                    : getString(R.string.family_outside_hours);
        }
        String notice = overlayTerminalNotice;
        mainHandler.post(() -> {
            boolean shown = updateTimeBar(snapshot, day,
                    foreground == FamilyMonitorPolicy.Foreground.APP, isScreenOn(), notice);
            if (firstNotice && !shown) Toast.makeText(this, notice, Toast.LENGTH_LONG).show();
        });
    }

    private boolean readForegroundEvents(FamilyProfileStore.Snapshot snapshot, long now) {
        if (usageStats == null || tracker == null) return false;
        long begin = snapshot.sessionQueryWallMs > 1_000L
                ? Math.max(snapshot.sessionStartedWallMs, snapshot.sessionQueryWallMs - 1_000L)
                : Math.max(0L, now - 10_000L);
        try {
            UsageEvents events = usageStats.queryEvents(begin, now);
            if (events == null) return false;
            ArrayList<FamilyForegroundTracker.Event> parsed = new ArrayList<>();
            UsageEvents.Event event = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(event);
                int type = event.getEventType();
                if (type == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    parsed.add(new FamilyForegroundTracker.Event(FamilyForegroundTracker.Type.FOREGROUND,
                            event.getPackageName()));
                } else if (type == UsageEvents.Event.MOVE_TO_BACKGROUND) {
                    parsed.add(new FamilyForegroundTracker.Event(FamilyForegroundTracker.Type.BACKGROUND,
                            event.getPackageName()));
                }
            }
            tracker.apply(parsed);
            // The cursor is committed atomically with the next session tick, avoiding a second fsync.
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private FamilyMonitorPolicy.Foreground classifyForeground(String packageName) {
        if (packageName == null) return FamilyMonitorPolicy.Foreground.UNKNOWN;
        if (getPackageName().equals(packageName)) return FamilyMonitorPolicy.Foreground.LAUNCHER;
        if (isSettingsPackage(packageName)) return FamilyMonitorPolicy.Foreground.SETTINGS;
        return FamilyMonitorPolicy.Foreground.APP;
    }

    private boolean isSettingsPackage(String pkg) {
        return "com.android.settings".equals(pkg) || "com.android.tv.settings".equals(pkg)
                || "com.google.android.tv.settings".equals(pkg) || "com.xiaomi.mitv.settings".equals(pkg);
    }

    private boolean isScreenOn() {
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        return power == null || power.isInteractive();
    }

    static boolean shouldPollForeground(FamilyProfileStore.Profile profile) {
        // Unknown persisted profiles fail closed; only the quota-free Adult session skips polling.
        return profile != FamilyProfileStore.Profile.ADULT;
    }

    private synchronized void returnHome() {
        if (finishing) return;
        long nowElapsed = SystemClock.elapsedRealtime();
        if (nowElapsed - lastHomeAttemptElapsed < HOME_RETRY_MS) return;
        lastHomeAttemptElapsed = nowElapsed;
        mainHandler.post(this::launchHomeOnMainThread);
    }

    private void launchHomeOnMainThread() {
        if (finishing) return;
        try {
            Intent home = new Intent(this, MainActivity.class)
                    .setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(home);
        } catch (RuntimeException blockedByPlatform) {
            // The foreground-service status and quota gate remain active; retry on the next poll.
        }
    }

    private void showMonitorFailure() {
        if (monitorFailureShown) return;
        monitorFailureShown = true;
        mainHandler.post(() -> Toast.makeText(this, R.string.family_monitor_error, Toast.LENGTH_LONG).show());
    }

    private Notification buildNotification(int profileLabel) {
        Intent home = new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pending = PendingIntent.getActivity(this, 2404, home,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID);
        if (profileLabel != 0) builder.setContentText(
                getString(R.string.family_monitor_notification_text, getString(profileLabel)));
        return builder.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(getString(R.string.family_monitor_notification_title)).setContentIntent(pending)
                .setOngoing(true).setCategory(Notification.CATEGORY_SERVICE).build();
    }

    private void createNotificationChannel() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) manager.createNotificationChannel(new NotificationChannel(CHANNEL_ID,
                getString(R.string.family_monitor_channel), NotificationManager.IMPORTANCE_LOW));
    }

    private void stopMonitor() {
        mainHandler.post(() -> {
            // A worker's idle result cannot stop a new session started in the meantime.
            if (!store.isEnabled() || !store.hasPendingSession()) stopDeliveredStart();
        });
    }

    private void stopDeliveredStart() {
        // The system rejects an older start ID if a more recent start is still queued.
        // Leave removal of the foreground notification to service teardown.
        if (!stopSelfResult(lastStartId)) return;
        finishing = true;
        mainHandler.removeCallbacksAndMessages(null);
        if (workerHandler != null) workerHandler.removeCallbacksAndMessages(null);
    }

    private void schedulePoll() {
        Handler worker = workerHandler;
        if (finishing || worker == null) return;
        if (store != null && store.hasPendingSession()
                && shouldPollForeground(store.snapshot(LocalDate.now(ZoneId.systemDefault())).sessionProfile)) {
            worker.postDelayed(() -> {
                if (finishing) return;
                pollForeground();
                if (store.hasPendingSession()) schedulePoll();
                else stopMonitor();
            }, POLL_MS);
        } else stopMonitor();
    }
}
