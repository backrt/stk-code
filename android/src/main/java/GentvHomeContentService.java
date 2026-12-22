// SPDX-License-Identifier: GPL-3.0-or-later
package org.supertuxkart.stk_dbg;

import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

import java.util.Locale;

public final class GentvHomeContentService extends Service
{
    private static final GentvHomeProtocol.Artwork ARTWORK = new GentvHomeProtocol.Artwork(
        R.drawable.ghcp_card_single_race_hero, R.drawable.ghcp_card_single_race_wide,
        R.drawable.ghcp_card_story_mode, R.drawable.ghcp_card_settings);

    private static final String[] HOME_CATEGORIES = {
        Intent.CATEGORY_HOME,
        "android.intent.category.COMMON_HOME",
        "android.intent.category.HOME.CC"
    };

    private HandlerThread worker;
    private Handler incoming;
    private Messenger messenger;
    private volatile Object binding;
    private GentvHomeProtocol.HostPackages hostPackages;

    @Override
    public void onCreate()
    {
        super.onCreate();
        hostPackages = new HomePackages(getPackageManager());
        worker = new HandlerThread("gentv-home-content");
        worker.start();
        incoming = new Handler(worker.getLooper(), this::handleRequest);
        messenger = new Messenger(incoming);
    }

    private boolean handleRequest(Message request)
    {
        Object currentBinding = binding;
        if (currentBinding == null || request.what != GentvHomeProtocol.REQUEST ||
            request.replyTo == null) return true;
        try
        {
            if (!GentvHomeProtocol.isTrustedHost(request.sendingUid, hostPackages)) return true;
            Bundle args = request.getData();
            if (args.getInt("protocolMajor") != GentvHomeProtocol.MAJOR) return true;
            boolean grid = args.getBoolean(GentvHomeProtocol.MEDIA_GRID_CAPABILITY, false);
            Context localized = localizedContext(args.getString("locale"));
            Bundle data = new Bundle();
            data.putString("snapshot", GentvHomeProtocol.snapshot(getPackageName(),
                SuperTuxKartActivity.class.getName(), localized::getString, grid, ARTWORK));
            Message response = Message.obtain(null, GentvHomeProtocol.SNAPSHOT);
            response.arg1 = request.arg1;
            response.setData(data);
            if (binding == currentBinding) request.replyTo.send(response);
        }
        catch (RemoteException | RuntimeException ignored)
        {
            // The caller left, its package changed, or the request could not be decoded.
        }
        return true;
    }

    private Context localizedContext(String languageTag)
    {
        Locale locale = GentvHomeProtocol.requestedLocale(languageTag);
        if (locale == null) return this;
        Configuration override = new Configuration();
        override.setLocale(locale);
        return createConfigurationContext(override);
    }

    @Override
    public IBinder onBind(Intent intent)
    {
        if (intent == null || !GentvHomeProtocol.BIND_ACTION.equals(intent.getAction())) return null;
        binding = new Object();
        return messenger.getBinder();
    }

    @Override
    public void onRebind(Intent intent)
    {
        if (GentvHomeProtocol.BIND_ACTION.equals(intent.getAction())) binding = new Object();
    }

    @Override
    public boolean onUnbind(Intent intent)
    {
        if (!GentvHomeProtocol.BIND_ACTION.equals(intent.getAction())) return false;
        binding = null;
        incoming.removeCallbacksAndMessages(null);
        return true;
    }

    @Override
    public void onDestroy()
    {
        binding = null;
        incoming.removeCallbacksAndMessages(null);
        worker.quitSafely();
        super.onDestroy();
    }

    private static final class HomePackages implements GentvHomeProtocol.HostPackages
    {
        private final PackageManager pm;

        HomePackages(PackageManager pm)
        {
            this.pm = pm;
        }

        @Override
        public String[] packagesForUid(int uid)
        {
            return pm.getPackagesForUid(uid);
        }

        @Override
        public boolean enabledAndUnshared(String name)
        {
            try
            {
                PackageInfo pkg = pm.getPackageInfo(name, 0);
                return pkg.sharedUserId == null && pkg.applicationInfo != null &&
                    pkg.applicationInfo.enabled;
            }
            catch (PackageManager.NameNotFoundException disappeared)
            {
                return false;
            }
        }

        @Override
        public boolean hasEnabledExportedHome(String name)
        {
            for (String category : HOME_CATEGORIES)
            {
                Intent home = new Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(name);
                for (ResolveInfo match : pm.queryIntentActivities(home, 0))
                {
                    ActivityInfo activity = match.activityInfo;
                    if (activity == null || activity.name == null || !activity.exported ||
                        !name.equals(activity.packageName)) continue;
                    try
                    {
                        int setting = pm.getComponentEnabledSetting(new ComponentName(name, activity.name));
                        if (setting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                            (setting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && activity.enabled))
                            return true;
                    }
                    catch (IllegalArgumentException disappeared)
                    {
                        // Continue checking the remaining Home activities/categories.
                    }
                }
            }
            return false;
        }
    }
}
