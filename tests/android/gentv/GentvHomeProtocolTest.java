// SPDX-License-Identifier: GPL-3.0-or-later
package org.supertuxkart.stk_dbg;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class GentvHomeProtocolTest
{
    private static final String VIEW = "android.intent.action.VIEW";
    private static final String MAIN = "android.intent.action.MAIN";

    public static void main(String[] args)
    {
        verifyHosts();
        verifyLaunchQueue();
        for (String locale : args)
        {
            System.out.println(GentvHomeProtocol.snapshot("com.backrt.kidskart",
                "org.supertuxkart.stk_dbg.SuperTuxKartActivity", locale));
        }
    }

    private static void verifyHosts()
    {
        FakePackages pm = new FakePackages();
        pm.names = new String[] { "com.gentv.tv" };
        check(GentvHomeProtocol.isTrustedHost(12000, pm), "official host without Home activity");
        check(!GentvHomeProtocol.isTrustedHost(-1, pm), "non-Binder UID must fail");
        check(!GentvHomeProtocol.isTrustedHost(0, pm), "zero UID must fail");

        pm.eligible = false;
        check(!GentvHomeProtocol.isTrustedHost(12000, pm), "disabled or shared user package");
        pm.eligible = true;
        pm.names = new String[] { "com.yangqi.rom.launcher.free" };
        check(!GentvHomeProtocol.isTrustedHost(12000, pm), "alternate package without eligible Home");
        pm.hasHome = true;
        check(GentvHomeProtocol.isTrustedHost(12000, pm), "alternate package with eligible Home");
        pm.names = new String[] { "com.gentv.tv", "another.package" };
        check(!GentvHomeProtocol.isTrustedHost(12000, pm), "shared UID must fail");
        for (String[] names : new String[][] { null, {}, {null}, {""} })
        {
            pm.names = names;
            check(!GentvHomeProtocol.isTrustedHost(12000, pm), "unmapped UID must fail");
        }
    }

    private static void verifyLaunchQueue()
    {
        List<String> received = new ArrayList<>();
        GentvHomeProtocol.LaunchQueue queue = new GentvHomeProtocol.LaunchQueue(received::add);
        for (String value : new String[] { null, "", "settings ", "SETTINGS", "delete", "{settings}" })
            check(GentvHomeProtocol.launchAction(VIEW, value) == null, "rejected " + value);
        check(GentvHomeProtocol.launchAction(MAIN, "settings") == null, "ordinary icon launch");

        queue.offer(VIEW, "single-race");
        queue.setResumed(true);
        check(received.isEmpty(), "cold launch waits for JNI");
        queue.setNativeReady(true);
        check(received.equals(Arrays.asList("single-race")), "cold launch drains once");
        queue.setResumed(false);
        queue.offer(VIEW, "story-mode");
        queue.offer(VIEW, "settings");
        queue.offer(MAIN, "single-race");
        check(received.size() == 1, "paused Activity retains only its latest valid request");
        queue.setResumed(true);
        queue.setResumed(true);
        queue.offer(VIEW, "story-mode");
        check(received.equals(Arrays.asList("single-race", "settings", "story-mode")),
            "warm resume drains once and an already resumed Activity dispatches immediately");
        queue.setResumed(false);
        queue.offer(VIEW, "settings");
        queue.setNativeReady(false);
        queue.setResumed(true);
        queue.setNativeReady(true);
        check(received.size() == 3, "native shutdown discards the previous session's queued action");
    }

    private static void check(boolean condition, String description)
    {
        if (!condition) throw new AssertionError(description);
    }

    private static final class FakePackages implements GentvHomeProtocol.HostPackages
    {
        String[] names;
        boolean eligible = true;
        boolean hasHome;

        public String[] packagesForUid(int uid) { return names; }
        public boolean enabledAndUnshared(String name) { return eligible; }
        public boolean hasEnabledExportedHome(String name) { return hasHome; }
    }
}
