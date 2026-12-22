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
        SINGLE_RACE("single-race", R.string.ghcp_single_race_title, R.string.ghcp_single_race_subtitle),
        STORY_MODE("story-mode", R.string.ghcp_story_mode_title, R.string.ghcp_story_mode_subtitle),
        SETTINGS("settings", R.string.ghcp_settings_title, R.string.ghcp_settings_subtitle);

        final String id;
        final int title, subtitle;

        Shortcut(String id, int title, int subtitle)
        {
            this.id = id;
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    interface Strings
    {
        String get(int id);
    }

    static final class Artwork
    {
        final int raceHero, raceWide, story, settings;

        Artwork(int raceHero, int raceWide, int story, int settings)
        {
            this.raceHero = raceHero;
            this.raceWide = raceWide;
            this.story = story;
            this.settings = settings;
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

    static Locale requestedLocale(String languageTag)
    {
        if (languageTag == null) return null;
        Locale locale = Locale.forLanguageTag(languageTag.replace('_', '-'));
        return locale.getLanguage().isEmpty() ? null : locale;
    }

    private static String quote(String text)
    {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    static String snapshot(String packageName, String activityClass, Strings strings,
                           boolean grid, Artwork artwork)
    {
        String component = packageName + "/" + activityClass;
        // Resource IDs resolve through the installed table even when APK entry paths are shortened.
        String resource = "android.resource://" + packageName + "/";
        StringBuilder json = new StringBuilder(1024);
        json.append("{\"protocolMajor\":").append(MAJOR)
            .append(",\"snapshotId\":\"minikart-tv-1\",\"template\":\"")
            .append(grid ? "media_grid" : "media_row")
            .append("\",\"title\":").append(quote(strings.get(R.string.ghcp_home_title)))
            .append(",\"privacy\":\"public\",\"ttlSeconds\":300,\"items\":[");
        for (Shortcut shortcut : Shortcut.values())
        {
            if (shortcut != Shortcut.SINGLE_RACE) json.append(',');
            json.append("{\"id\":\"").append(shortcut.id)
                .append("\",\"title\":").append(quote(strings.get(shortcut.title)))
                .append(",\"subtitle\":").append(quote(strings.get(shortcut.subtitle)))
                .append(",\"image\":\"").append(resource).append(artwork.cover(shortcut, grid)).append('"');
            if (grid && shortcut != Shortcut.SINGLE_RACE)
                json.append(",\"showCaption\":true");
            json.append(",\"activity\":\"").append(component)
                .append("\",\"actionId\":\"").append(shortcut.id).append("\"}");
        }
        return json.append("]}").toString();
    }
}
