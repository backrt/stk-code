// SPDX-License-Identifier: GPL-3.0-or-later
package org.supertuxkart.stk_dbg;

import java.util.Locale;

/** The public, offline subset of GHCP 1 used by Mini Kart TV. */
final class GentvHomeProtocol
{
    static final int MAJOR = 1;
    static final int REQUEST = 1;
    static final int SNAPSHOT = 2;
    static final String MEDIA_GRID_CAPABILITY = "mediaGrid";
    static final String BIND_ACTION = "com.gentv.tv.home.BIND_CONTENT";
    static final String ACTION_ID = "com.gentv.tv.home.ACTION_ID";
    static final String VIEW_ACTION = "android.intent.action.VIEW";
    static final String OFFICIAL_HOST = "com.gentv.tv";

    private enum Shortcut
    {
        SINGLE_RACE("single-race", "单人竞速", "Single Race", "选车即跑", "Pick & Race"),
        STORY_MODE("story-mode", "故事模式", "Story Mode", "闯关冒险", "Story Challenges"),
        SETTINGS("settings", "游戏设置", "Settings", "辅助与手柄", "Assist & Controls");

        final String id, titleZh, titleEn, subtitleZh, subtitleEn;

        Shortcut(String id, String titleZh, String titleEn, String subtitleZh, String subtitleEn)
        {
            this.id = id;
            this.titleZh = titleZh;
            this.titleEn = titleEn;
            this.subtitleZh = subtitleZh;
            this.subtitleEn = subtitleEn;
        }
    }

    static final class Artwork
    {
        final int raceHero, raceWide, story, settings, background;

        Artwork(int raceHero, int raceWide, int story, int settings, int background)
        {
            this.raceHero = raceHero;
            this.raceWide = raceWide;
            this.story = story;
            this.settings = settings;
            this.background = background;
        }

        private int cover(Shortcut shortcut, boolean grid)
        {
            switch (shortcut)
            {
                case SINGLE_RACE: return grid ? raceHero : raceWide;
                case STORY_MODE: return story;
                case SETTINGS: return settings;
                default: throw new AssertionError(shortcut);
            }
        }
    }

    interface HostPackages
    {
        String[] packagesForUid(int uid);
        boolean enabledAndUnshared(String packageName);
        boolean hasEnabledExportedHome(String packageName);
    }

    interface ActionSender
    {
        void send(String action);
    }

    /** Retains a cold or paused Activity's latest valid action until native code can receive it. */
    static final class LaunchQueue
    {
        private final ActionSender sender;
        private String pending;
        private boolean nativeReady;
        private boolean resumed;

        LaunchQueue(ActionSender sender)
        {
            this.sender = sender;
        }

        synchronized void offer(String intentAction, String actionId)
        {
            String action = launchAction(intentAction, actionId);
            if (action == null) return;
            pending = action;
            sendIfReady();
        }

        synchronized void setNativeReady(boolean ready)
        {
            nativeReady = ready;
            if (!ready) pending = null;
            sendIfReady();
        }

        synchronized void setResumed(boolean resumed)
        {
            this.resumed = resumed;
            sendIfReady();
        }

        private void sendIfReady()
        {
            if (nativeReady && resumed && pending != null)
            {
                sender.send(pending);
                pending = null;
            }
        }
    }

    private GentvHomeProtocol() {}

    static boolean isTrustedHost(int uid, HostPackages packages)
    {
        if (uid <= 0) return false;
        String[] names = packages.packagesForUid(uid);
        if (names == null || names.length != 1 || names[0] == null || names[0].isEmpty())
            return false;
        String name = names[0];
        return packages.enabledAndUnshared(name) &&
            (OFFICIAL_HOST.equals(name) || packages.hasEnabledExportedHome(name));
    }

    static String launchAction(String intentAction, String actionId)
    {
        if (!VIEW_ACTION.equals(intentAction)) return null;
        for (Shortcut shortcut : Shortcut.values())
        {
            if (shortcut.id.equals(actionId)) return shortcut.id;
        }
        return null;
    }

    static String snapshot(String packageName, String activityClass, String locale,
                           boolean grid, Artwork artwork)
    {
        boolean chinese = locale != null && "zh".equals(Locale.forLanguageTag(locale).getLanguage());
        // All JSON strings are fixed copy or Android's package and class identifiers.
        String component = packageName + "/" + activityClass;
        // Resource IDs resolve through the installed table even when APK entry paths are shortened.
        String resource = "android.resource://" + packageName + "/";
        StringBuilder json = new StringBuilder(1024);
        json.append("{\"protocolMajor\":").append(MAJOR)
            .append(",\"snapshotId\":\"minikart-tv-1\",\"template\":\"")
            .append(grid ? "media_grid" : "media_row")
            .append("\",\"title\":\"").append(chinese ? "快速开始" : "Quick Start")
            .append("\",\"background\":\"").append(resource).append(artwork.background)
            .append("\",\"privacy\":\"public\",\"ttlSeconds\":300,\"items\":[");
        for (Shortcut shortcut : Shortcut.values())
        {
            if (shortcut != Shortcut.SINGLE_RACE) json.append(',');
            json.append("{\"id\":\"").append(shortcut.id)
                .append("\",\"title\":\"").append(chinese ? shortcut.titleZh : shortcut.titleEn)
                .append("\",\"image\":\"").append(resource).append(artwork.cover(shortcut, grid)).append('"');
            if (grid && shortcut != Shortcut.SINGLE_RACE)
                json.append(",\"showCaption\":true");
            else
                json.append(",\"subtitle\":\"").append(chinese ? shortcut.subtitleZh : shortcut.subtitleEn).append('"');
            json.append(",\"activity\":\"").append(component)
                .append("\",\"actionId\":\"").append(shortcut.id).append("\"}");
        }
        return json.append("]}").toString();
    }
}
