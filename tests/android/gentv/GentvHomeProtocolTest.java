// SPDX-License-Identifier: GPL-3.0-or-later
package org.supertuxkart.stk_dbg;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public final class GentvHomeProtocolTest
{
    private static final String VIEW = "android.intent.action.VIEW";
    private static final String MAIN = "android.intent.action.MAIN";
    private static final String PACKAGE = "com.backrt.kidskart";
    private static final String ACTIVITY = "org.supertuxkart.stk_dbg.SuperTuxKartActivity";
    // Distinct test resource IDs, independent of any particular APK's table.
    private static final GentvHomeProtocol.Artwork ARTWORK = new GentvHomeProtocol.Artwork(
        0x7f020100, 0x7f020101, 0x7f020102, 0x7f020103);

    public static void main(String[] args) throws Exception
    {
        verifyHosts();
        verifyLaunchQueue();
        Path resources = Paths.get(args[0]);
        GentvHomeProtocol.Strings en = readStrings(resources.resolve("values/strings.xml"));
        GentvHomeProtocol.Strings zh = readStrings(resources.resolve("values-zh/strings.xml"));
        check("Scan to use your phone".equals(en.get(R.string.phone_controller_overlay_title)), "English overlay");
        check("手机扫码变手柄".equals(zh.get(R.string.phone_controller_overlay_title)), "Chinese overlay");
        check("Phone controller QR code".equals(en.get(R.string.phone_controller_qr_description)), "English QR accessibility");
        check("手机手柄二维码".equals(zh.get(R.string.phone_controller_qr_description)), "Chinese QR accessibility");
        check(GentvHomeProtocol.requestedLocale(null) == null, "Absent locale uses service resources");
        check(GentvHomeProtocol.requestedLocale("") == null, "Empty locale uses service resources");
        check(Locale.SIMPLIFIED_CHINESE.equals(GentvHomeProtocol.requestedLocale("zh_CN")), "Accept underscore locale");
        verifySnapshot(zh, true, "快速开始");
        verifySnapshot(en, false, "Quick Start");
        for (int i = 1; i < args.length; i++)
        {
            Locale locale = GentvHomeProtocol.requestedLocale(args[i]);
            boolean chinese = locale != null && "zh".equals(locale.getLanguage());
            String title = chinese ? "快速开始" : "Quick Start";
            System.out.println(verifySnapshot(chinese ? zh : en, true, title));
            System.out.println(verifySnapshot(chinese ? zh : en, false, title));
        }
    }

    private static GentvHomeProtocol.Strings readStrings(Path file) throws Exception
    {
        Map<String, String> translations = new HashMap<>();
        NodeList entries = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(file.toFile()).getElementsByTagName("string");
        for (int i = 0; i < entries.getLength(); i++)
        {
            Element entry = (Element)entries.item(i);
            translations.put(entry.getAttribute("name"), entry.getTextContent());
        }
        Map<Integer, String> resources = new HashMap<>();
        for (java.lang.reflect.Field entry : R.string.class.getFields())
        {
            String text = translations.get(entry.getName());
            check(text != null && !text.trim().isEmpty(), "Missing resource " + entry.getName());
            resources.put(entry.getInt(null), text);
        }
        return resources::get;
    }

    private static String verifySnapshot(GentvHomeProtocol.Strings strings, boolean grid, String title)
    {
        String snapshot = GentvHomeProtocol.snapshot(PACKAGE, ACTIVITY, strings, grid, ARTWORK);
        String resource = "android.resource://" + PACKAGE + "/";
        check(snapshot.getBytes(StandardCharsets.UTF_8).length <= 65_536, "GHCP UTF-8 packet size");
        check(snapshot.contains(grid ? "\"template\":\"media_grid\"" : "\"template\":\"media_row\""), "Template");
        check(snapshot.contains("\"title\":\"" + title + "\""), "Localized snapshot title");
        check(!snapshot.contains("\"background\""), "Preserve the host wallpaper");
        for (int id : new int[] {grid ? ARTWORK.raceHero : ARTWORK.raceWide, ARTWORK.story, ARTWORK.settings})
            check(snapshot.contains("\"image\":\"" + resource + id + "\""), "Card image URI " + id);
        check(snapshot.contains("\"showCaption\":true") == grid, "Grid-only cover captions");
        return snapshot;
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
