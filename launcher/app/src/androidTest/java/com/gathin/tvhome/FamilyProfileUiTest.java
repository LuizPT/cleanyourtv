package com.gathin.tvhome;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Dialog;
import android.app.UiAutomation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.Properties;

/** Device-side smoke test for family profile navigation and unlock-sequence-gated management. */
@RunWith(AndroidJUnit4.class)
public final class FamilyProfileUiTest {
    private File familyFile;
    private File pinFile;
    private File overlayTestFile;
    private SavedFile originalFamily;
    private SavedFile originalPin;
    private SavedFile originalOverlayTestFile;
    private Activity activity;
    private char[] testPin;
    private int originalAutoTime = -1;
    private int originalAutoTimeZone = -1;

    @Before public void setUp() throws Exception {
        Assume.assumeTrue("Family profile UI tests are restricted to Android emulators", isEmulator());
        try (java.io.InputStream output = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                InstrumentationRegistry.getInstrumentation().getUiAutomation()
                        .executeShellCommand("input keyevent " + KeyEvent.KEYCODE_HOME))) {
            while (output.read() != -1) { /* Wait for the system Home key. */ }
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        originalAutoTime = Settings.Global.getInt(target.getContentResolver(), Settings.Global.AUTO_TIME, 0);
        originalAutoTimeZone = Settings.Global.getInt(target.getContentResolver(), Settings.Global.AUTO_TIME_ZONE, 0);
        familyFile = new File(target.getFilesDir(), "family-profiles.properties");
        pinFile = new File(target.getFilesDir(), "launcher-state.properties");
        overlayTestFile = new File(target.getFilesDir(), "family-time-bar-ui-test.properties");
        originalFamily = save(familyFile);
        originalPin = save(pinFile);
        originalOverlayTestFile = save(overlayTestFile);
        clearForTest(familyFile);
        clearForTest(pinFile);
        clearForTest(overlayTestFile);

        SecureRandom random = new SecureRandom();
        testPin = new char[6];
        for (int i = 0; i < testPin.length; i++) testPin[i] = (char) ('0' + random.nextInt(10));
        LauncherState launcherState = new LauncherState(pinFile);
        assertTrue("Test PIN setup failed", launcherState.setPin(testPin.clone()));
        assertTrue("Test sequence setup failed", launcherState.setUnlockSequence("UDLRUDLRUD".toCharArray()));
        FamilyProfileStore familyStore = new FamilyProfileStore(familyFile);
        assertTrue("Child app test setup failed", familyStore.initializeChildApps(Collections.emptySet()));
        assertTrue("Family test state setup failed", familyStore.setEnabled(true));
    }

    @Test public void profileSelectorAndManagementUseDpadAndRequireSequence() throws Exception {
        Intent intent = new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity = InstrumentationRegistry.getInstrumentation().startActivitySync(intent);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        String selector = awaitVisibleText(getString(R.string.family_select_profile));
        assertFalse("The profile selector should not show the removed instruction",
                selector.contains("Choose a profile to continue.")
                        || selector.contains("Escolha um perfil para continuar."));
        assertTrue(selector.contains(getString(R.string.family_profile_adult)));
        assertTrue("Adult profile should communicate that access is locked",
                selector.contains(getString(R.string.family_profile_adult_sequence_hint)));
        assertTrue(selector.contains(getString(R.string.family_profile_child_short)));
        assertTrue(selector.contains(getString(R.string.family_profile_xbox_short)));
        assertProfileCard(R.id.familyProfileAdult);
        assertProfileCard(R.id.familyProfileChild);
        assertProfileCard(R.id.familyProfileXbox);
        assertProfileCardsAreHorizontal();
        assertProfileArtworkResourcesAreSquare();
        assertProfileClockIsVisibleAndDoesNotTakeFocus();
        AccessibilityNodeInfo manageNode = awaitViewById(R.id.familyManageProfiles);
        assertNotNull("Profile management action is missing", manageNode);
        assertTrue("Profile management action must be focusable", manageNode.isFocusable());
        manageNode.recycle();

        AccessibilityNodeInfo adultFocus = awaitFocusedViewById(R.id.familyProfileAdult);
        assertNotNull("Adult profile should receive initial D-pad focus", adultFocus);
        adultFocus.recycle();
        AccessibilityNodeInfo childCard = awaitViewById(R.id.familyProfileChild);
        assertNotNull(childCard);
        boolean childFocusable = childCard.isFocusable();
        childCard.recycle();
        if (childFocusable) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            AccessibilityNodeInfo childFocus = awaitFocusedViewById(R.id.familyProfileChild);
            assertNotNull("Right arrow should move from Adult to Child", childFocus);
            childFocus.recycle();
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
            AccessibilityNodeInfo returnedAdult = awaitFocusedViewById(R.id.familyProfileAdult);
            assertNotNull("Left arrow should return to Adult", returnedAdult);
            returnedAdult.recycle();
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        AccessibilityNodeInfo manageFocus = awaitFocusedViewById(R.id.familyManageProfiles);
        AccessibilityNodeInfo manageAfterKey = awaitViewById(R.id.familyManageProfiles);
        Rect manageBounds = new Rect();
        String manageState = "missing";
        if (manageAfterKey != null) {
            manageAfterKey.getBoundsInScreen(manageBounds);
            manageState = "focusable=" + manageAfterKey.isFocusable() + ", visible="
                    + manageAfterKey.isVisibleToUser() + ", bounds=" + manageBounds;
            manageAfterKey.recycle();
        }
        assertNotNull("D-pad down should focus Manage profiles; focused node: "
                + currentFocusDescription() + "; manage: " + manageState, manageFocus);
        manageFocus.recycle();
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        assertFocusedView(R.id.familyProfileRefresh, "D-pad right should reach Refresh beside Manage profiles");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        assertFocusedView(R.id.familyManageProfiles, "D-pad left should return to Manage profiles");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        String authDialog = awaitVisibleText(getString(R.string.sequence_auth_entry_help));
        assertTrue("Management sequence prompt is missing",
                authDialog.contains(getString(R.string.family_management)));
        assertFalse("Overlay settings appeared before sequence authentication",
                authDialog.contains(getString(R.string.family_time_bar_open_settings)));
    }

    @Test public void manualRefreshKeepsSelectorAndFocusWithoutChangingUsageOrSchedules() throws Exception {
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        Dialog originalSelector = field(activity, "familySelectorDialog", Dialog.class);
        assertNotNull(originalSelector);
        FamilyProfileStore store = new FamilyProfileStore(familyFile);
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        FamilyProfileStore.Snapshot before = store.snapshot(today);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                originalSelector.findViewById(R.id.familyProfileRefresh).requestFocus());
        clickView(R.id.familyProfileRefresh);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        Dialog refreshedSelector = field(activity, "familySelectorDialog", Dialog.class);
        assertTrue("Manual refresh must update the existing selector in place",
                originalSelector == refreshedSelector && refreshedSelector.isShowing());
        assertFocusedView(R.id.familyProfileRefresh, "Refresh should retain D-pad focus");
        clickView(R.id.familyProfileRefresh);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertTrue("Repeated refresh must not replace the selector",
                originalSelector == field(activity, "familySelectorDialog", Dialog.class)
                        && originalSelector.isShowing());
        assertNull("Refresh must not open the Adult sequence prompt",
                activity.findViewById(R.id.familyAdultAuthPanel));
        FamilyProfileStore.Snapshot after = store.snapshot(today);
        assertEquals(before.childUsedMs, after.childUsedMs);
        assertEquals(before.xboxUsedMs, after.xboxUsedMs);
        assertEquals(before.childExtensionMs, after.childExtensionMs);
        assertEquals(before.xboxExtensionMs, after.xboxExtensionMs);
        assertEquals(before.childSchedule.startMinute, after.childSchedule.startMinute);
        assertEquals(before.childSchedule.endMinute, after.childSchedule.endMinute);
        assertEquals(before.childSchedule.budgetMs, after.childSchedule.budgetMs);
        assertEquals(before.xboxSchedule.startMinute, after.xboxSchedule.startMinute);
        assertEquals(before.xboxSchedule.endMinute, after.xboxSchedule.endMinute);
        assertEquals(before.xboxSchedule.budgetMs, after.xboxSchedule.budgetMs);
    }

    @Test public void uncertainClockRefreshStaysUnauthenticatedAndKeepsFailClosedState() throws Exception {
        setGlobalSetting("auto_time", 1);
        setGlobalSetting("auto_time_zone", 1);
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        Dialog originalSelector = field(activity, "familySelectorDialog", Dialog.class);
        FamilyProfileStore store = new FamilyProfileStore(familyFile);
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        long wall = System.currentTimeMillis();
        long elapsed = SystemClock.elapsedRealtime();
        assertFalse("A backwards wall-clock change should require review",
                store.observeClock(wall - 60 * 60_000L, elapsed, today));
        assertTrue(store.snapshot(today).clockUncertain);

        BroadcastReceiver receiver = field(activity, "familyScreenReceiver", BroadcastReceiver.class);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> receiver.onReceive(activity,
                new Intent(Intent.ACTION_TIME_CHANGED)));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        boolean automaticTime = Settings.Global.getInt(activity.getContentResolver(),
                Settings.Global.AUTO_TIME, 0) == 1;
        int warningResource = automaticTime ? R.string.family_clock_review_required
                : R.string.family_clock_uncertain;
        assertTrue("Clock uncertainty must be visible in the selector warning",
                awaitVisibleText(getString(warningResource)).contains(getString(warningResource)));
        assertTrue("Clock uncertainty must remain persisted until Adult confirmation",
                store.snapshot(today).clockUncertain);

        FamilyProfileStore.Snapshot before = store.snapshot(today);
        clickView(R.id.familyProfileRefresh);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertNull("Refresh never opens Adult authentication", activity.findViewById(R.id.familyAdultAuthPanel));
        assertNull("Refresh never opens clock confirmation", activity.findViewById(R.id.familyClockConfirm));
        assertTrue("The original selector stays open", originalSelector.isShowing());
        assertTrue("Refresh keeps D-pad focus on its button",
                originalSelector.findViewById(R.id.familyProfileRefresh).hasFocus());
        FamilyProfileStore.Snapshot after = store.snapshot(today);
        assertTrue("An ambiguous clock adjustment remains fail-closed", after.clockUncertain);
        assertEquals(before.childUsedMs, after.childUsedMs);
        assertEquals(before.xboxUsedMs, after.xboxUsedMs);
        assertEquals(before.childExtensionMs, after.childExtensionMs);
        assertEquals(before.xboxExtensionMs, after.xboxExtensionMs);

        if (automaticTime) {
            Thread.sleep(16_000L);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertNull("Stable clock recovery never opens Adult authentication",
                    activity.findViewById(R.id.familyAdultAuthPanel));
            FamilyProfileStore.Snapshot recovered = store.snapshot(today);
            Properties diagnostic = new Properties();
            try (FileInputStream input = new FileInputStream(familyFile)) { diagnostic.load(input); }
            long nowElapsed = SystemClock.elapsedRealtime();
            long clockAnchor = Long.parseLong(diagnostic.getProperty("clock_issue_elapsed_ms", "0"));
            long lastWall = Long.parseLong(diagnostic.getProperty("last_wall_ms", "0"));
            long lastElapsed = Long.parseLong(diagnostic.getProperty("last_elapsed_ms", "0"));
            long wallElapsedDrift = Math.abs((System.currentTimeMillis() - lastWall) - (nowElapsed - lastElapsed));
            assertFalse("The same unauthenticated refresh clears a stable, session-free marker; issue="
                    + recovered.clockIssue + ", pending=" + recovered.sessionPending + ", auto="
                    + automaticTime + ", anchorDelta=" + (nowElapsed - clockAnchor)
                    + ", latestSampleDrift=" + wallElapsedDrift,
                    recovered.clockUncertain);
            assertEquals(before.childUsedMs, recovered.childUsedMs);
            assertEquals(before.xboxUsedMs, recovered.xboxUsedMs);
        }
    }

    @Test public void manualRefreshReconcilesSafePendingSessionWithoutAuthentication() throws Exception {
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        Dialog originalSelector = field(activity, "familySelectorDialog", Dialog.class);
        FamilyProfileStore store = new FamilyProfileStore(familyFile);
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        long wall = now.toInstant().toEpochMilli();
        long elapsed = SystemClock.elapsedRealtime();
        long uptime = SystemClock.uptimeMillis();
        LocalDate today = now.toLocalDate();
        assertTrue(store.startSession(FamilyProfileStore.Profile.CHILD_TV, "test.child.video", today,
                wall, elapsed, uptime, true));
        assertTrue(store.setSessionForeground(true, "test.child.video", today,
                wall, elapsed, uptime).saved);

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                originalSelector.findViewById(R.id.familyProfileRefresh).requestFocus());
        clickView(R.id.familyProfileRefresh);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        FamilyProfileStore.Snapshot after = store.snapshot(today);
        assertFalse("A same-boot session is reconciled in place", after.sessionPending);
        assertFalse(after.clockUncertain);
        assertTrue(originalSelector == field(activity, "familySelectorDialog", Dialog.class));
        assertTrue(originalSelector.isShowing());
        assertTrue(originalSelector.findViewById(R.id.familyProfileRefresh).hasFocus());
        assertNull("A recoverable refresh does not ask for the Adult sequence",
                activity.findViewById(R.id.familyAdultAuthPanel));
    }

    @Test public void adultReviewsPriorDayAndCorrectsLegacyUsageWithTheRemote() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        Properties fixture = new Properties();
        try (FileInputStream input = new FileInputStream(familyFile)) { fixture.load(input); }
        fixture.setProperty("review.CHILD_TV", today.minusDays(1) + "/synthetic-reviewed-session");
        fixture.setProperty("used.child_tv." + today, "3600000");
        fixture.setProperty("used.xbox." + today, "660000");
        try (FileOutputStream output = new FileOutputStream(familyFile)) { fixture.store(output, "synthetic review"); }
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        enterSequence("UDLRUDLRUD");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        awaitVisibleText(getString(R.string.family_review_unknown));
        clickExactText(getString(R.string.family_review_no_use));
        FamilyProfileStore store = new FamilyProfileStore(familyFile);
        assertNull("Adult approval must consume the review token", store.snapshot(today).childReview);
        assertEquals("No additional use must preserve the original record", 3_600_000L,
                store.snapshot(today).childUsedMs);
        AccessibilityNodeInfo settings = awaitViewById(R.id.btnSettings);
        assertNotNull(settings);
        try {
            assertTrue(settings.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK));
        } finally {
            settings.recycle();
        }
        awaitVisibleText(getString(R.string.family_management));
        clickExactText(getString(R.string.family_management));
        awaitVisibleText(getString(R.string.family_management));
        clickView(R.id.familyManagementCardChild);
        awaitVisibleText(getString(R.string.family_management_section_time));
        if (!visibleText().contains(getString(R.string.family_usage_correct_today))) scrollActiveWindowToBottom();
        clickExactText(getString(R.string.family_usage_correct_today));
        awaitVisibleText(activity.getString(R.string.family_usage_total_minutes, 60));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        awaitVisibleText(activity.getString(R.string.family_usage_total_minutes, 59));
        clickExactText(getString(R.string.save));
        assertEquals(3_600_000L, store.recordedUsage(FamilyProfileStore.Profile.CHILD_TV, today));
        assertEquals(3_540_000L, store.snapshot(today).childUsedMs);
        assertEquals(-60_000L, store.snapshot(today).childAdjustmentMs);
        assertEquals(660_000L, store.snapshot(today).xboxUsedMs);
    }

    @Test public void adultAssignsAdditionalMinutesToTheChosenDay() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        LocalDate yesterday = today.minusDays(1);
        Properties fixture = new Properties();
        try (FileInputStream input = new FileInputStream(familyFile)) { fixture.load(input); }
        fixture.setProperty("review.CHILD_TV", yesterday + "/synthetic-dated-review");
        fixture.setProperty("used.child_tv." + yesterday, "600000");
        try (FileOutputStream output = new FileOutputStream(familyFile)) { fixture.store(output, "synthetic review date"); }
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        enterSequence("UDLRUDLRUD");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        awaitVisibleText(getString(R.string.family_review_unknown));
        clickExactText(getString(R.string.family_usage_correct));
        java.time.format.DateTimeFormatter dateFormat = java.time.format.DateTimeFormatter
                .ofLocalizedDate(java.time.format.FormatStyle.SHORT);
        awaitVisibleText(activity.getString(R.string.family_usage_day, yesterday.format(dateFormat)));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        awaitVisibleText(activity.getString(R.string.family_usage_day, today.format(dateFormat)));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        awaitVisibleText(activity.getString(R.string.family_usage_additional_minutes, 1));
        clickExactText(getString(R.string.save));
        FamilyProfileStore store = new FamilyProfileStore(familyFile);
        assertEquals(600_000L, store.snapshot(yesterday).childUsedMs);
        assertEquals(60_000L, store.snapshot(today).childAdjustmentMs);
        assertEquals(0L, store.recordedUsage(FamilyProfileStore.Profile.CHILD_TV, today));
        assertNull(store.snapshot(today).childReview);
    }

    @Test public void childCanExitToSelectorButHomeKeepsChildProfileActive() throws Exception {
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        MainActivity target = (MainActivity) activity;
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> invokePrivate(target,
                "setActiveFamilyProfile", new Class<?>[]{FamilyTimePolicy.Profile.class},
                new Object[]{FamilyTimePolicy.Profile.CHILD_TV}));
        assertEquals(FamilyTimePolicy.Profile.CHILD_TV,
                field(target, "activeFamilyProfile", FamilyTimePolicy.Profile.class));
        FamilyProfileStore childStore = new FamilyProfileStore(familyFile);
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        long usageBeforeExit = childStore.snapshot(today).childUsedMs;
        assertFalse("The child launcher must not carry an orphaned app session", childStore.hasPendingSession());

        AccessibilityNodeInfo exit = awaitViewById(R.id.btnFamilyLock);
        assertNotNull("Child profile should expose a voluntary exit action", exit);
        assertEquals(getString(R.string.family_exit_profile), String.valueOf(exit.getText()));
        exit.recycle();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> target.onNewIntent(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)));
        assertEquals("Home must continue to stay in the child-scoped launcher",
                FamilyTimePolicy.Profile.CHILD_TV,
                field(target, "activeFamilyProfile", FamilyTimePolicy.Profile.class));

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            View button = target.findViewById(R.id.btnFamilyLock);
            assertNotNull(button);
            assertTrue("Exit should remain usable with OK", button.performClick());
        });
        awaitVisibleText(getString(R.string.family_select_profile));
        assertNull("Exit profile must clear only the active profile",
                field(target, "activeFamilyProfile", FamilyTimePolicy.Profile.class));
        assertEquals("Leaving the child profile must not discard its daily usage", usageBeforeExit,
                childStore.snapshot(today).childUsedMs);
        assertFalse("Leaving the child profile must not create a session",
                childStore.hasPendingSession());
    }

    @Test public void profileManagementActionRequiresParentalSequence() throws Exception {
        Intent intent = new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity = InstrumentationRegistry.getInstrumentation().startActivitySync(intent);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        awaitVisibleText(getString(R.string.family_select_profile));

        AccessibilityNodeInfo manage = awaitViewById(R.id.familyManageProfiles);
        assertNotNull(manage);
        try {
            assertTrue("Manage profiles action should be available",
                    manage.performAction(AccessibilityNodeInfo.ACTION_CLICK));
        } finally {
            manage.recycle();
        }

        String authDialog = awaitVisibleText(getString(R.string.sequence_auth_entry_help));
        assertTrue("Manage profiles must authenticate before opening family settings",
                authDialog.contains(getString(R.string.family_management)));
        assertFalse("Protected settings appeared before sequence authentication",
                authDialog.contains(getString(R.string.family_time_bar_open_settings)));
    }

    @Test public void authenticatedManagementExposesDiagnosticsStatisticsAndSchedules() throws Exception {
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyManageProfiles);
        awaitVisibleText(getString(R.string.sequence_auth_entry_help));
        enterSequence("UDLRUDLRUD");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);

        String management = awaitVisibleText(getString(R.string.family_management));
        assertViewExists(R.id.familyManagementCardChild, "Child card missing from family dashboard");
        assertViewExists(R.id.familyManagementCardXbox, "Xbox card missing from family dashboard");
        assertViewExists(R.id.familyManagementCardSecurity, "Adult security card missing from family dashboard");
        assertViewExists(R.id.familyManagementCardApps, "Allowed apps card missing from family dashboard");
        assertViewExists(R.id.familyManagementCardMonitor, "Monitoring card missing from family dashboard");
        assertTrue(management.contains(getString(R.string.family_protection_limited))
                || management.contains(getString(R.string.family_protection_ready)));

        assertFocusedView(R.id.familyManagementCardChild, "Child card should receive initial dashboard focus");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        assertFocusedView(R.id.familyManagementCardXbox, "Right should move from Child to Xbox");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        assertFocusedView(R.id.familyManagementCardApps, "Down should move from Xbox to allowed apps");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        assertFocusedView(R.id.familyManagementCardSecurity, "Left should move to Adult security");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        assertFocusedView(R.id.familyManagementCardMonitor, "Down should move to monitoring");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        String monitoring = awaitVisibleText(getString(R.string.family_management_section_monitoring));
        assertTrue(monitoring.contains(getString(R.string.family_diagnostic_title)));
        assertTrue(monitoring.contains(getString(R.string.family_statistics_title)));
        assertTrue(monitoring.contains(getString(R.string.family_advanced_schedule)));
        clickExactText(getString(R.string.family_advanced_schedule));
        awaitVisibleText(getString(R.string.family_profile_child));
        clickExactText(getString(R.string.family_profile_child));
        awaitVisibleText(getString(R.string.family_schedule_help));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        awaitVisibleText(getString(R.string.family_schedule_restore_default));
        clickExactText(getString(R.string.save));
        awaitVisibleText(getString(R.string.family_schedule_help));
        clickExactText(getString(R.string.close));
        awaitVisibleText(getString(R.string.family_advanced_schedule));
        clickExactText(getString(R.string.close));
        awaitVisibleText(getString(R.string.family_management_section_monitoring));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        awaitVisibleText(getString(R.string.family_management));
        assertFocusedView(R.id.familyManagementCardMonitor,
                "Back should return to the previously selected dashboard card");
        clickView(R.id.familyManagementCardChild);
        awaitVisibleText(getString(R.string.family_management_section_time));
        assertTrue(visibleText().contains(getString(R.string.family_add_time_child)));
        clickExactText(getString(R.string.family_add_time_child));
        String extensionChoices = awaitVisibleText(getString(R.string.family_add_time_title));
        assertTrue(extensionChoices.contains(getString(R.string.family_add_time_15)));
        assertTrue(extensionChoices.contains(getString(R.string.family_add_time_30)));
        assertTrue(extensionChoices.contains(getString(R.string.family_add_time_60)));
    }

    private static boolean isEmulator() {
        String fingerprint = Build.FINGERPRINT == null ? "" : Build.FINGERPRINT.toLowerCase(java.util.Locale.ROOT);
        String model = Build.MODEL == null ? "" : Build.MODEL.toLowerCase(java.util.Locale.ROOT);
        String hardware = Build.HARDWARE == null ? "" : Build.HARDWARE.toLowerCase(java.util.Locale.ROOT);
        String product = Build.PRODUCT == null ? "" : Build.PRODUCT.toLowerCase(java.util.Locale.ROOT);
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT);
        return fingerprint.startsWith("generic") || fingerprint.contains("emulator")
                || model.contains("emulator") || model.contains("android sdk built for")
                || hardware.contains("goldfish") || hardware.contains("ranchu")
                || product.contains("sdk_gphone") || manufacturer.contains("genymotion");
    }

    private void assertViewExists(int id, String message) throws Exception {
        AccessibilityNodeInfo node = awaitViewById(id);
        assertNotNull(message, node);
        if (node != null) node.recycle();
    }

    private void assertFocusedView(int id, String message) throws Exception {
        AccessibilityNodeInfo node = awaitFocusedViewById(id);
        assertNotNull(message, node);
        if (node != null) node.recycle();
    }

    @Test public void protectedAppManagementRequiresSequenceBeforeShowingContextActions() throws Exception {
        LauncherState state = new LauncherState(pinFile);
        assertTrue(state.saveProtectedApps(Collections.singleton("com.android.settings")));
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));

        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        int[] adultSequence = {KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN};
        for (int move : adultSequence) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(move);
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        Activity targetActivity = activity;
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                java.lang.reflect.Method method = MainActivity.class.getDeclaredMethod(
                        "showAppContextMenu", String.class, String.class, boolean.class);
                method.setAccessible(true);
                method.invoke(targetActivity, "com.android.settings", "Settings", false);
            } catch (Exception e) {
                throw new AssertionError("Could not open protected app context path", e);
            }
        });

        String prompt = awaitVisibleText(getString(R.string.sequence_auth_entry_help));
        assertFalse("Protected app actions must stay hidden until sequence authentication",
                prompt.contains(getString(R.string.context_unprotect_sequence)));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
    }

    @Test public void childProfileBlocksUnapprovedLibraryAndHomeTileLaunchPaths() throws Exception {
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        MainActivity targetActivity = (MainActivity) activity;
        AppAdapter.Entry unapproved = new AppAdapter.Entry("Adult only",
                new ComponentName("example.adult.only", "example.adult.only.MainActivity"), null, null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                java.lang.reflect.Method setProfile = MainActivity.class.getDeclaredMethod(
                        "setActiveFamilyProfile", FamilyTimePolicy.Profile.class);
                setProfile.setAccessible(true);
                setProfile.invoke(targetActivity, FamilyTimePolicy.Profile.CHILD_TV);
                targetActivity.openFromLibrary("example.adult.only", unapproved.component,
                        "Adult only");
                targetActivity.onTileLaunch(unapproved);
                java.lang.reflect.Method manage = MainActivity.class.getDeclaredMethod("showFamilyManagement");
                manage.setAccessible(true);
                manage.invoke(targetActivity);
            } catch (Exception e) {
                throw new AssertionError("Child profile access checks failed", e);
            }
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertFalse("Blocked app launch must not create a usage session",
                new FamilyProfileStore(familyFile).hasPendingSession());
        assertNull("A child must not open the Adult management authentication path",
                awaitViewById(R.id.unlock_sequence_progress));
        assertTrue("The blocked routes must leave CleanYourTV in front", !activity.isFinishing());
    }

    @Test public void adultAuthenticationCapturesOnlyDpadMovesAndBackDeletesTheLastMove() throws Exception {
        Intent intent = new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity = InstrumentationRegistry.getInstrumentation().startActivitySync(intent);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        awaitVisibleText(getString(R.string.family_select_profile));

        AccessibilityNodeInfo adult = awaitViewById(R.id.familyProfileAdult);
        assertNotNull("Adult profile must be selectable when parental authentication is configured", adult);
        try {
            assertTrue(adult.performAction(AccessibilityNodeInfo.ACTION_CLICK));
        } finally {
            adult.recycle();
        }

        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        assertAdultAuthModalKeepsSelector();
        AccessibilityNodeInfo progress = awaitViewById(R.id.unlock_sequence_progress);
        assertNotNull("Sequence progress dots are missing", progress);
        String emptyProgress = String.valueOf(progress.getText());
        assertTrue("Progress should contain only neutral dot indicators", emptyProgress.matches("[●○ ]+"));
        assertEquals("Only ten move indicators should be shown", 10,
                emptyProgress.chars().filter(value -> value == '○').count());
        String progressDescription = String.valueOf(progress.getContentDescription());
        assertTrue("Accessibility should report the full legacy sequence capacity",
                progressDescription.contains("0") && progressDescription.contains("16"));
        progress.recycle();

        int[] moves = {KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP};
        for (int move : moves) InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(move);
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        AccessibilityNodeInfo afterDelete = awaitViewById(R.id.unlock_sequence_progress);
        assertNotNull(afterDelete);
        assertTrue("Back must delete only the last move", String.valueOf(afterDelete.getContentDescription()).contains("8"));
        afterDelete.recycle();

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertNull("Correct sequence should authorize the Adult profile", awaitViewById(R.id.unlock_sequence_progress));
    }

    @Test public void adultAuthBackWithEmptySequenceCancelsOnlyTheModal() throws Exception {
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        assertAdultAuthModalKeepsSelector();

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertNull("Back on an empty sequence should close its modal", awaitViewById(R.id.unlock_sequence_progress));
        assertProfileSelectorDialogShowing();
        assertNull("Cancelling authentication must not enter Adult",
                field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));
    }

    @Test public void adultReentryUsesTheWindowAndManualLockBackRequiresFreshSequence() throws Exception {
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));

        enterSequence("UDLRUDLRUU");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertEquals("A wrong sequence must not enter Adult",
                null, field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));
        awaitVisibleText(getString(R.string.sequence_incorrect));
        assertAdultAuthModalKeepsSelector();
        enterSequence("UDLRUDLRUD");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertEquals(FamilyTimePolicy.Profile.ADULT,
                field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));
        AccessibilityNodeInfo adultStatus = awaitViewById(R.id.familyStatus);
        assertNotNull("Adult status should be visible after successful authentication", adultStatus);
        assertEquals("Adult status should not prepend the remaining-time wording",
                activity.getString(R.string.family_status_adult,
                        activity.getString(R.string.family_profile_adult),
                        activity.getString(R.string.family_unlimited)), String.valueOf(adultStatus.getText()));
        adultStatus.recycle();

        // Leaving the profile does not renew or discard the successful authentication window.
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> invokePrivate(
                activity, "setActiveFamilyProfile", new Class<?>[]{FamilyTimePolicy.Profile.class},
                new Object[]{null}));
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertNull("Reentry within fifteen minutes should not show authentication",
                awaitViewById(R.id.unlock_sequence_progress));
        assertEquals(FamilyTimePolicy.Profile.ADULT,
                field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                activity.findViewById(R.id.btnSettings).requestFocus());
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        AccessibilityNodeInfo lockFocus = awaitFocusedViewById(R.id.btnFamilyLock);
        assertNotNull("D-pad right should reach the Adult lock action", lockFocus);
        lockFocus.recycle();
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        awaitVisibleText(getString(R.string.family_select_profile));
        assertEquals("Manual lock must end the Adult session", null,
                field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertEquals("Back after locking must not restore Adult", null,
                field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));

        showProfileSelectorAgain();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        assertNotNull("Manual lock must require the sequence again",
                awaitViewById(R.id.unlock_sequence_progress));
    }

    @Test public void expiredWindowDoesNotInterruptActiveAdultAndActivityRecreationRequiresAuth() throws Exception {
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        enterSequence("UDLRUDLRUD");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        AdultProfileAccessWindow window = field(activity, "adultProfileAccessWindow", AdultProfileAccessWindow.class);
        window.markAuthenticated(SystemClock.elapsedRealtime() - AdultProfileAccessWindow.VALIDITY_MS - 1L);
        assertEquals("Expiry is checked only at the next Adult entry",
                FamilyTimePolicy.Profile.ADULT,
                field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));

        Activity prior = activity;
        InstrumentationRegistry.getInstrumentation().runOnMainSync(prior::finish);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        assertNotNull("A new Activity instance must require fresh authentication",
                awaitViewById(R.id.unlock_sequence_progress));
    }

    @Test public void duplicateOrOutOfOrderScreenEventsDoNotRevokeAdultButRealWakeDoes() throws Exception {
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        enterSequence("UDLRUDLRUD");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertEquals(FamilyTimePolicy.Profile.ADULT,
                field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                ((MainActivity) activity).handleFamilyScreenAction(Intent.ACTION_SCREEN_ON, true));
        assertEquals("A duplicate SCREEN_ON cannot clear the active Adult profile",
                FamilyTimePolicy.Profile.ADULT,
                field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                ((MainActivity) activity).handleFamilyScreenAction(Intent.ACTION_SCREEN_OFF, true));
        assertEquals("An out-of-order SCREEN_OFF while interactive is ignored",
                FamilyTimePolicy.Profile.ADULT,
                field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                ((MainActivity) activity).handleFamilyScreenAction(Intent.ACTION_SCREEN_OFF, false));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        awaitVisibleText(getString(R.string.family_select_profile));
        assertEquals("Screen-off must leave Adult", null,
                field(activity, "activeFamilyProfile", FamilyTimePolicy.Profile.class));

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                ((MainActivity) activity).handleFamilyScreenAction(Intent.ACTION_SCREEN_ON, true));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        assertNotNull("Screen-off must require the sequence on the next Adult entry",
                awaitViewById(R.id.unlock_sequence_progress));
    }

    private void assertAdultAuthModalKeepsSelector() throws Exception {
        assertViewExists(R.id.familyAdultAuthPanel, "Adult sequence panel is missing");
        assertViewExists(R.id.familyAdultAuthTitle, "Adult authentication title is missing");
        assertViewExists(R.id.familyAdultAuthSubtitle, "Adult authentication subtitle is missing");
        assertViewExists(R.id.familyAdultAuthHelp, "D-pad helper text is missing");
        assertProfileSelectorDialogShowing();
    }

    private void assertProfileSelectorDialogShowing() throws Exception {
        Dialog selector = field(activity, "familySelectorDialog", Dialog.class);
        assertNotNull("Profile selector dialog should remain underneath Adult authentication", selector);
        assertTrue("Profile selector should remain visible while the modal is open", selector.isShowing());
        assertNotNull("The unchanged profile selector title should remain behind the modal",
                selector.findViewById(R.id.familyProfileTitle));
        assertNotNull("The Adult card should remain in its original selector", selector.findViewById(R.id.familyProfileAdult));
        assertNotNull("The digital clock should remain in its original selector", selector.findViewById(R.id.familyProfileClockTime));
        assertTrue("Selector state must remain active beneath authentication",
                Boolean.TRUE.equals(field(activity, "familySelectorShowing", Boolean.class)));
    }

    private void showProfileSelectorAgain() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> invokePrivate(
                activity, "maybeShowFamilyProfileSelector", new Class<?>[0], new Object[0]));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static void invokePrivate(Object target, String name, Class<?>[] parameterTypes, Object[] args) {
        try {
            java.lang.reflect.Method method = target.getClass().getDeclaredMethod(name, parameterTypes);
            method.setAccessible(true);
            method.invoke(target, args);
        } catch (Exception e) {
            throw new AssertionError("Could not invoke test path " + name, e);
        }
    }

    @Test public void legacyPinMigratesOnceAndIsNotOfferedAfterSequenceActivation() throws Exception {
        Properties before = readProperties(pinFile);
        String legacyHash = before.getProperty("pin_hash");
        before.remove("unlock_sequence_salt");
        before.remove("unlock_sequence_hash");
        before.remove("unlock_sequence_configured");
        writeProperties(pinFile, before);

        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.sequence_migration_help));
        for (char digit : testPin) clickExactText(Character.toString(digit));
        clickExactText(getString(R.string.confirm));

        awaitVisibleText(getString(R.string.sequence_setup_title));
        enterSequence("UDL");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        assertNotNull("A sequence shorter than four moves must not be submitted",
                awaitViewById(R.id.unlock_sequence_progress));
        enterSequence("R");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        awaitVisibleText(getString(R.string.sequence_confirm_title));
        assertFalse("A new sequence must not be enabled before confirmation",
                readProperties(pinFile).containsKey("unlock_sequence_hash"));
        enterSequence("UDLR");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        LauncherState migrated = new LauncherState(pinFile);
        assertTrue("Sequence should be active only after it is saved", migrated.isUnlockSequenceConfigured());
        assertEquals(LauncherState.PinResult.MATCH,
                migrated.verifyUnlockSequence("UDLR".toCharArray(), System.currentTimeMillis()));
        assertEquals("The recovery PIN hash must survive migration", legacyHash,
                readProperties(pinFile).getProperty("pin_hash"));

        InstrumentationRegistry.getInstrumentation().runOnMainSync(activity::finish);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        launchMainActivity();
        awaitVisibleText(getString(R.string.family_select_profile));
        clickView(R.id.familyProfileAdult);
        awaitVisibleText(getString(R.string.family_adult_auth_subtitle));
        assertFalse("The active sequence prompt must not show the legacy numeric keypad",
                hasExactText("0"));
    }

    private void launchMainActivity() {
        Intent intent = new Intent(InstrumentationRegistry.getInstrumentation().getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity = InstrumentationRegistry.getInstrumentation().startActivitySync(intent);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private void enterSequence(String sequence) {
        for (char direction : sequence.toCharArray()) {
            int key = direction == 'U' ? KeyEvent.KEYCODE_DPAD_UP
                    : direction == 'D' ? KeyEvent.KEYCODE_DPAD_DOWN
                    : direction == 'L' ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT;
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(key);
        }
    }

    private void clickView(int id) throws Exception {
        AccessibilityNodeInfo node = awaitViewById(id);
        assertNotNull(node);
        try { assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK)); }
        finally { node.recycle(); }
    }

    private void clickExactText(String expected) throws Exception {
        AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation().getUiAutomation().getRootInActiveWindow();
        assertNotNull("No active accessibility window while looking for " + expected, root);
        try {
            for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(expected)) {
                if (node.getText() != null && expected.contentEquals(node.getText())) {
                    try { assertTrue("Could not click " + expected, node.performAction(AccessibilityNodeInfo.ACTION_CLICK)); }
                    finally { node.recycle(); }
                    return;
                }
                node.recycle();
            }
        } finally { root.recycle(); }
        throw new AssertionError("No exact visible button with text: " + expected);
    }

    private void scrollActiveWindowToBottom() {
        AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .getRootInActiveWindow();
        assertNotNull("Management window should be active", root);
        AccessibilityNodeInfo scrollable = findScrollableNode(root);
        root.recycle();
        assertNotNull("Family management should expose a scrollable list", scrollable);
        try {
            for (int i = 0; i < 20; i++) {
                if (!scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break;
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            }
        } finally {
            scrollable.recycle();
        }
    }

    private static AccessibilityNodeInfo findScrollableNode(AccessibilityNodeInfo node) {
        if (node.isScrollable()) return AccessibilityNodeInfo.obtain(node);
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo child = node.getChild(index);
            if (child == null) continue;
            AccessibilityNodeInfo found = findScrollableNode(child);
            child.recycle();
            if (found != null) return found;
        }
        return null;
    }

    private boolean hasExactText(String expected) {
        AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation().getUiAutomation().getRootInActiveWindow();
        if (root == null) return false;
        try {
            for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(expected)) {
                boolean exact = node.getText() != null && expected.contentEquals(node.getText());
                node.recycle();
                if (exact) return true;
            }
            return false;
        } finally { root.recycle(); }
    }

    private static Properties readProperties(File file) throws IOException {
        Properties properties = new Properties();
        try (FileInputStream in = new FileInputStream(file)) { properties.load(in); }
        return properties;
    }

    private static void writeProperties(File file, Properties properties) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            properties.store(out, "instrumentation fixture");
            out.getFD().sync();
        }
    }

    @Test public void timeOverlayWindowCannotTakeDpadOrPointerInput() {
        WindowManager.LayoutParams params = FamilyTimeOverlay.createLayoutParams(360,
                WindowManager.LayoutParams.WRAP_CONTENT, FamilyProfileStore.TimeBarCorner.RIGHT);
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, params.type);
        assertTrue((params.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);
        assertTrue((params.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);
        assertEquals(Gravity.BOTTOM | Gravity.RIGHT, params.gravity);
        assertEquals(0.75f, params.alpha, 0.001f);
    }

    @Test public void timeOverlayRespectsTheSpecialPermissionAndAnActiveChildSession() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        boolean originalPermission = FamilyTimeOverlay.hasPermission(target);
        FamilyProfileStore overlayStore = new FamilyProfileStore(overlayTestFile);
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of("Europe/Lisbon"));
        long wall = now.toInstant().toEpochMilli();
        long elapsed = SystemClock.elapsedRealtime();
        assertTrue(overlayStore.setEnabled(true));
        assertTrue(overlayStore.startSession(FamilyProfileStore.Profile.CHILD_TV,
                now.toLocalDate(), wall, elapsed, SystemClock.uptimeMillis(), true));
        assertTrue(overlayStore.setSessionForeground(true, "test.tv.app", now.toLocalDate(), wall,
                elapsed, SystemClock.uptimeMillis()).saved);

        FamilyTimeOverlay overlay = new FamilyTimeOverlay(target);
        boolean[] attached = new boolean[1];
        try {
            setOverlayAppOp("ignore");
            assertFalse("The overlay app-op should be denied in this part of the test",
                    FamilyTimeOverlay.hasPermission(target));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> attached[0] = overlay.update(
                    overlayStore.snapshot(now.toLocalDate()), now.toLocalDate(), true, true, null));
            assertFalse("Denied overlay permission must prevent attachment", attached[0]);

            setOverlayAppOp("allow");
            assertTrue("The test must explicitly allow the overlay", FamilyTimeOverlay.hasPermission(target));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> attached[0] = overlay.update(
                    overlayStore.snapshot(now.toLocalDate()), now.toLocalDate(), true, true, null));
            assertTrue("An active session should attach after explicit authorization", attached[0]);
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(overlay::hide);
            setOverlayAppOp(originalPermission ? "allow" : "ignore");
        }
    }

    @Test public void compactTimeOverlayShowsOneSummaryAndRefreshesProgress() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        boolean originalPermission = FamilyTimeOverlay.hasPermission(target);
        FamilyProfileStore overlayStore = new FamilyProfileStore(overlayTestFile);
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of("Europe/Lisbon"));
        long wall = now.toInstant().toEpochMilli();
        long elapsed = SystemClock.elapsedRealtime();
        long uptime = SystemClock.uptimeMillis();
        assertTrue(overlayStore.setEnabled(true));
        assertTrue(overlayStore.startSession(FamilyProfileStore.Profile.CHILD_TV,
                now.toLocalDate(), wall, elapsed, uptime, true));
        assertTrue(overlayStore.setSessionForeground(true, "test.tv.app", now.toLocalDate(),
                wall, elapsed, uptime).saved);

        FamilyTimeOverlay overlay = new FamilyTimeOverlay(target);
        try {
            setOverlayAppOp("allow");
            assertTrue("The emulator test requires the overlay app-op to be granted",
                    FamilyTimeOverlay.hasPermission(target));
            boolean[] attached = new boolean[1];
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> attached[0] = overlay.update(
                    overlayStore.snapshot(now.toLocalDate()), now.toLocalDate(), true, true, null));
            assertTrue("Active child session should attach the time bar", attached[0]);

            LinearLayout card = field(overlay, "card", LinearLayout.class);
            assertEquals("One summary row, progress track, and hidden notice", 3, card.getChildCount());
            assertTrue("Card width should be compact", field(overlay, "layoutParams",
                    WindowManager.LayoutParams.class).width <= Math.round(300f
                    * target.getResources().getDisplayMetrics().density));
            TextView used = field(overlay, "usedText", TextView.class);
            TextView separator = field(overlay, "separatorText", TextView.class);
            TextView remaining = field(overlay, "remainingText", TextView.class);
            assertEquals(View.VISIBLE, used.getVisibility());
            assertEquals(View.VISIBLE, separator.getVisibility());
            assertEquals(View.VISIBLE, remaining.getVisibility());
            assertFalse("Profile label must not be part of the overlay description",
                    card.getContentDescription().toString().contains(target.getString(R.string.family_profile_child)));

            View progressTrack = field(overlay, "progressTrack", View.class);
            assertEquals(Math.round(4f * target.getResources().getDisplayMetrics().density),
                    progressTrack.getLayoutParams().height);
            int before = intField(progressTrack, "progress");
            CharSequence beforeSummary = used.getText();

            long fiveMinutes = 5L * FamilyTimePolicy.MINUTE_MS;
            assertTrue(overlayStore.setSessionForeground(true, "test.tv.app", now.toLocalDate(),
                    wall + fiveMinutes, elapsed + fiveMinutes, uptime + fiveMinutes).saved);
            FamilyProfileStore.Snapshot updated = overlayStore.snapshot(now.toLocalDate());
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> attached[0] = overlay.update(
                    updated, now.toLocalDate(), true, true, null));
            assertTrue(attached[0]);
            assertFalse("Displayed used time should refresh",
                    beforeSummary.toString().equals(used.getText().toString()));
            assertTrue("Progress should advance after five minutes", intField(progressTrack, "progress") > before);

            long diagnosticStartWall = wall + fiveMinutes;
            long diagnosticStartElapsed = elapsed + fiveMinutes;
            long diagnosticStartUptime = uptime + fiveMinutes;
            assertTrue(overlayStore.finishSession(now.toLocalDate(), diagnosticStartWall,
                    diagnosticStartElapsed, diagnosticStartUptime).saved);
            assertTrue(overlayStore.startDiagnosticSession(FamilyProfileStore.Profile.CHILD_TV,
                    "test.tv.app", 2, now.toLocalDate(), diagnosticStartWall,
                    diagnosticStartElapsed, diagnosticStartUptime, true));
            assertTrue(overlayStore.setSessionForeground(true, "test.tv.app", now.toLocalDate(),
                    diagnosticStartWall, diagnosticStartElapsed, diagnosticStartUptime).saved);
            FamilyProfileStore.Snapshot diagnosticStart = overlayStore.snapshot(now.toLocalDate());
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> attached[0] = overlay.update(
                    diagnosticStart, now.toLocalDate(), true, true, null));
            assertTrue(attached[0]);
            assertEquals(target.getString(R.string.family_time_bar_diagnostic_used, 0, 2), used.getText());

            assertTrue(overlayStore.recordSession(now.toLocalDate(),
                    diagnosticStartWall + FamilyTimePolicy.MINUTE_MS,
                    diagnosticStartElapsed + FamilyTimePolicy.MINUTE_MS,
                    diagnosticStartUptime + FamilyTimePolicy.MINUTE_MS).saved);
            FamilyProfileStore.Snapshot diagnosticProgress = overlayStore.snapshot(now.toLocalDate());
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> attached[0] = overlay.update(
                    diagnosticProgress, now.toLocalDate(), true, true, null));
            assertEquals(target.getString(R.string.family_time_bar_diagnostic_used, 1, 2), used.getText());
            assertEquals(50, intField(progressTrack, "progress"));
            assertEquals("Diagnostic minutes must not be added to the real daily balance",
                    fiveMinutes, overlayStore.snapshot(now.toLocalDate()).childUsedMs);
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(overlay::hide);
            setOverlayAppOp(originalPermission ? "allow" : "ignore");
        }
    }

    @After public void tearDown() throws Exception {
        try {
            if (activity != null) {
                Activity toFinish = activity;
                InstrumentationRegistry.getInstrumentation().runOnMainSync(toFinish::finish);
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            }
        } finally {
            try {
                if (originalAutoTime >= 0) setGlobalSetting("auto_time", originalAutoTime);
                if (originalAutoTimeZone >= 0) setGlobalSetting("auto_time_zone", originalAutoTimeZone);
            } finally {
                restore(familyFile, originalFamily);
                restore(pinFile, originalPin);
                restore(overlayTestFile, originalOverlayTestFile);
                if (testPin != null) Arrays.fill(testPin, '\0');
            }
        }
    }

    private String awaitVisibleText(String expected) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 15_000L;
        String text = "";
        do {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            text = visibleText();
            if (text.contains(expected)) return text;
            Thread.sleep(100L);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Text not visible in active window: " + expected + "\n" + text);
    }

    private void assertProfileCard(int id) throws Exception {
        AccessibilityNodeInfo card = awaitViewById(id);
        assertNotNull("Profile card is missing: " + id, card);
        try {
            assertNotNull("Profile card has no accessible description: " + id,
                    card.getContentDescription());
        } finally {
            card.recycle();
        }
    }

    private void assertProfileCardsAreHorizontal() throws Exception {
        AccessibilityNodeInfo adult = awaitViewById(R.id.familyProfileAdult);
        AccessibilityNodeInfo child = awaitViewById(R.id.familyProfileChild);
        AccessibilityNodeInfo xbox = awaitViewById(R.id.familyProfileXbox);
        assertNotNull(adult);
        assertNotNull(child);
        assertNotNull(xbox);
        try {
            Rect adultBounds = new Rect();
            Rect childBounds = new Rect();
            Rect xboxBounds = new Rect();
            adult.getBoundsInScreen(adultBounds);
            child.getBoundsInScreen(childBounds);
            xbox.getBoundsInScreen(xboxBounds);
            assertTrue("Profile cards should be laid out left to right",
                    adultBounds.left < childBounds.left && childBounds.left < xboxBounds.left);
        } finally {
            adult.recycle();
            child.recycle();
            xbox.recycle();
        }
    }

    private void assertProfileArtworkResourcesAreSquare() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        int[] artworkResources = {
                R.drawable.family_profile_adult,
                R.drawable.family_profile_child,
                R.drawable.family_profile_xbox
        };
        for (int resource : artworkResources) {
            Bitmap artwork = BitmapFactory.decodeResource(target.getResources(), resource);
            assertNotNull("Profile artwork must be packaged locally", artwork);
            try {
                assertEquals("Profile artwork should be square", artwork.getWidth(), artwork.getHeight());
                assertTrue("Profile artwork should have usable TV resolution", artwork.getWidth() >= 200);
            } finally {
                artwork.recycle();
            }
        }
    }

    private void assertProfileClockIsVisibleAndDoesNotTakeFocus() throws Exception {
        AccessibilityNodeInfo time = awaitViewById(R.id.familyProfileClockTime);
        AccessibilityNodeInfo date = awaitViewById(R.id.familyProfileClockDate);
        AccessibilityNodeInfo title = awaitViewById(R.id.familyProfileTitle);
        assertNotNull("Profile clock time is missing", time);
        assertNotNull("Profile clock date is missing", date);
        assertNotNull("Profile title is missing", title);
        try {
            assertTrue("Profile clock time should show the system time", time.getText() != null
                    && time.getText().length() > 0);
            assertTrue("Profile clock date should show the localized date", date.getText() != null
                    && date.getText().length() > 0);
            assertFalse("Profile clock time must not take D-pad focus", time.isFocusable());
            assertFalse("Profile clock date must not take D-pad focus", date.isFocusable());
            Rect dateBounds = new Rect();
            Rect titleBounds = new Rect();
            date.getBoundsInScreen(dateBounds);
            title.getBoundsInScreen(titleBounds);
            assertFalse("Clock should not overlap the centered selector title; date="
                            + dateBounds + ", title=" + titleBounds,
                    Rect.intersects(dateBounds, titleBounds));
        } finally {
            time.recycle();
            date.recycle();
            title.recycle();
        }
    }

    private AccessibilityNodeInfo awaitViewById(int id) throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String resourceName = target.getResources().getResourceName(id);
        long deadline = SystemClock.uptimeMillis() + 5_000L;
        do {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                java.util.List<AccessibilityNodeInfo> matches = root.findAccessibilityNodeInfosByViewId(resourceName);
                root.recycle();
                if (matches != null && !matches.isEmpty()) {
                    AccessibilityNodeInfo match = matches.get(0);
                    for (int i = 1; i < matches.size(); i++) matches.get(i).recycle();
                    return match;
                }
            }
            Thread.sleep(100L);
        } while (SystemClock.uptimeMillis() < deadline);
        return null;
    }

    private AccessibilityNodeInfo awaitFocusedViewById(int id) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 5_000L;
        do {
            AccessibilityNodeInfo node = awaitViewById(id);
            if (node != null && node.isFocused()) return node;
            if (node != null) node.recycle();
            Thread.sleep(100L);
        } while (SystemClock.uptimeMillis() < deadline);
        return null;
    }

    private String currentFocusDescription() {
        AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .getRootInActiveWindow();
        AccessibilityNodeInfo focused = root == null ? null
                : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        String description = focused == null ? "none"
                : focused.getViewIdResourceName() + " text=" + focused.getText()
                        + " contentDescription=" + focused.getContentDescription();
        if (focused != null) focused.recycle();
        if (root != null) root.recycle();
        return description;
    }

    private String getString(int resource) {
        return InstrumentationRegistry.getInstrumentation().getTargetContext().getString(resource);
    }

    private static void setOverlayAppOp(String mode) throws IOException {
        if (!"allow".equals(mode) && !"ignore".equals(mode)) {
            throw new IllegalArgumentException("Unsupported app-op mode");
        }
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String command = "appops set " + target.getPackageName() + " SYSTEM_ALERT_WINDOW " + mode;
        try (java.io.InputStream output = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(command))) {
            byte[] buffer = new byte[256];
            while (output.read(buffer) != -1) { /* Wait until the shell command has completed. */ }
        }
    }

    private static void setGlobalSetting(String name, int value) throws IOException {
        if (!"auto_time".equals(name) && !"auto_time_zone".equals(name)) {
            throw new IllegalArgumentException("Unsupported test setting");
        }
        String command = "settings put global " + name + " " + value;
        try (java.io.InputStream output = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(command))) {
            byte[] buffer = new byte[128];
            while (output.read(buffer) != -1) { /* Wait for the setting command to finish. */ }
        }
    }

    private static <T> T field(Object object, String name, Class<T> type) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(object));
    }

    private static int intField(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(object);
    }

    private String visibleText() {
        UiAutomation automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        AccessibilityNodeInfo root = automation.getRootInActiveWindow();
        StringBuilder text = new StringBuilder();
        appendText(root, text);
        if (root != null) root.recycle();
        return text.toString();
    }

    private static void appendText(AccessibilityNodeInfo node, StringBuilder output) {
        if (node == null) return;
        CharSequence value = node.getText();
        if (value != null) output.append(value).append('\n');
        for (int i = 0; i < node.getChildCount(); i++) appendText(node.getChild(i), output);
    }

    private static SavedFile save(File file) throws IOException {
        if (!file.exists()) return new SavedFile(false, null);
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream input = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
        }
        return new SavedFile(true, bytes);
    }

    private static void clearForTest(File file) throws IOException {
        if (file.exists() && !file.delete()) {
            throw new IOException("Could not isolate test file state");
        }
    }

    private static void restore(File file, SavedFile saved) throws IOException {
        if (file == null || saved == null) return;
        if (!saved.existed) {
            if (file.exists() && !file.delete()) throw new IOException("Could not restore test file state");
            return;
        }
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(saved.bytes);
            output.getFD().sync();
        }
    }

    private static final class SavedFile {
        final boolean existed;
        final byte[] bytes;
        SavedFile(boolean existed, byte[] bytes) { this.existed = existed; this.bytes = bytes; }
    }
}
