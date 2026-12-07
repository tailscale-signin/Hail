package com.aistra.hail.firewall.daemon;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class ForegroundTaskSelectionTest {
    public static class Component {
        private final String pkg;
        Component(String pkg) { this.pkg = pkg; }
        public String getPackageName() { return pkg; }
    }

    public static class AppInfo {
        public int uid;
        AppInfo(int uid) { this.uid = uid; }
    }

    public static class ActivityInfo {
        public AppInfo applicationInfo;
        public String packageName;
        ActivityInfo(String pkg, int uid) {
            packageName = pkg;
            applicationInfo = new AppInfo(uid);
        }
    }

    public static class Task {
        public int displayId, userId;
        public boolean isFocused, isVisible, isSleeping, isTopActivityNoDisplay;
        public Component topActivity;
        public ActivityInfo topActivityInfo;
        Task(String pkg, int user, int display, boolean focused, boolean visible) {
            topActivity = new Component(pkg);
            userId = user;
            displayId = display;
            isFocused = focused;
            isVisible = visible;
        }
    }

    @Test public void recentsAndIntentExtraFiltersAreDisabled() {
        assertArrayEquals(new Object[]{32, false, false, 3},
                SystemDaemon.taskQueryArgs(new Class<?>[]{int.class, boolean.class, boolean.class, int.class}, 3));
        assertArrayEquals(new Object[]{32, false, false},
                SystemDaemon.taskQueryArgs(new Class<?>[]{int.class, boolean.class, boolean.class}, -1));
        assertNull(SystemDaemon.taskQueryArgs(new Class<?>[]{int.class, String.class}, -1));
    }

    @Test public void focusedVisibleTaskWinsOverRecentAndPictureInPictureTasks() throws Exception {
        Task recent = new Task("example.recent", 0, 0, false, false);
        Task pip = new Task("example.video", 0, 0, false, true);
        Task focus = new Task("example.active", 0, 0, true, true);
        assertEquals("0:example.active", SystemDaemon.selectForegroundTask(Arrays.asList(recent, pip, focus), 0));
    }

    @Test public void topFocusedDisplayAndWorkProfileArePreserved() throws Exception {
        Task first = new Task("example.personal", 0, 0, true, true);
        Task work = new Task("example.work", 10, 3, true, true);
        assertEquals("10:example.work", SystemDaemon.selectForegroundTask(Arrays.asList(first, work), 3));
        assertNull(SystemDaemon.selectForegroundTask(Arrays.asList(first, work), -1));
    }

    @Test public void crossProfileActivityUsesItsOwnApplicationUid() throws Exception {
        Task focus = new Task("example.work", 0, 0, true, true);
        focus.topActivityInfo = new ActivityInfo("example.work", 1012345);
        assertEquals("10:example.work", SystemDaemon.selectForegroundTask(Collections.singletonList(focus), 0));
        focus.topActivityInfo.packageName = "example.other";
        assertNull(SystemDaemon.selectForegroundTask(Collections.singletonList(focus), 0));
    }

    @Test public void emptySleepingHiddenAndUnidentifiedTasksNeverOpenAnException() throws Exception {
        Task sleep = new Task("example.sleep", 0, 0, true, true);
        sleep.isSleeping = true;
        Task hidden = new Task("example.hidden", 0, 0, true, false);
        Task noDisplay = new Task("example.nodisplay", 0, 0, true, true);
        noDisplay.isTopActivityNoDisplay = true;
        assertNull(SystemDaemon.selectForegroundTask(Arrays.asList(sleep, hidden, noDisplay), 0));
        Task unknown = new Task("example.unknown", -1, 0, true, true);
        assertNull(SystemDaemon.selectForegroundTask(Collections.singletonList(unknown), 0));
        Task missing = new Task("example.missing", 0, 0, true, true);
        missing.topActivity = null;
        assertNull(SystemDaemon.selectForegroundTask(Collections.singletonList(missing), 0));
        assertNull(SystemDaemon.selectForegroundTask(Collections.emptyList(), 0));
    }

    @Test public void ambiguousFocusDoesNotPickAnArbitraryApp() throws Exception {
        Task a = new Task("example.first", 0, 0, true, true);
        Task b = new Task("example.second", 0, 0, true, true);
        assertNull(SystemDaemon.selectForegroundTask(Arrays.asList(a, b), 0));
    }
}
