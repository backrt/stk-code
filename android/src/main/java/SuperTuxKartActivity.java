package org.supertuxkart.stk_dbg;

import org.supertuxkart.stk_dbg.STKEditText;
import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDL;
import org.stk.controller.LanControllerDialog;
import org.stk.controller.LanControllerControls;
import org.stk.controller.LanControllerOverlay;
import org.stk.controller.LanControllerServer;
import org.stk.controller.LanInputBridge;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.AlertDialog;
import android.app.AlertDialog.Builder;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.inputmethod.InputMethodManager;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.ViewGroup.MarginLayoutParams;
import android.view.ViewTreeObserver.OnGlobalLayoutListener;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowManager.LayoutParams;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.SparseBooleanArray;
import android.util.SparseIntArray;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Set;

import org.minidns.hla.DnssecResolverApi;
import org.minidns.hla.ResolverResult;
import org.minidns.record.SRV;
import org.minidns.record.TXT;

public class SuperTuxKartActivity extends SDLActivity
{
    private static final int LAN_RETRY_MS = 4000;
    private static final int LAN_REFRESH_MS = 15000;

    private AlertDialog m_progress_dialog;
    private ProgressBar m_progress_bar;
    private ImageView m_splash_screen;
    private STKEditText m_stk_edittext;
    private int m_bottom_y;
    private int m_intial_orientation;
    private float m_top_padding;
    private float m_bottom_padding;
    private float m_left_padding;
    private float m_right_padding;
    private AtomicInteger m_keyboard_height;
    private AtomicInteger m_moved_height;
    private boolean m_android_tv;
    private boolean m_lan_resumed;
    private boolean m_lan_native_ready;
    private boolean m_lan_racing;
    private boolean m_lan_returning_focus;
    private int m_lan_connections;
    private final ArrayDeque<Runnable> m_lan_focus_queue = new ArrayDeque<>();
    private boolean m_lan_no_network;
    private boolean m_lan_start_error_reported;
    private int m_lan_generation;
    private LanControllerServer m_lan_server;
    private LanControllerDialog m_lan_dialog;
    private LanControllerOverlay m_lan_overlay;
    private byte[] m_lan_approved_page;
    private byte[] m_lan_play_page;
    private final Handler m_lan_handler = new Handler(Looper.getMainLooper());
    private final SparseBooleanArray m_remote_keys = new SparseBooleanArray();
    private final SparseIntArray m_lan_keys = new SparseIntArray();
    private final EnumSet<LanInputBridge.Command> m_lan_commands =
        EnumSet.noneOf(LanInputBridge.Command.class);
    private final Runnable m_lan_refresh = new Runnable()
    {
        @Override public void run()
        {
            refreshLanController();
            if (m_lan_resumed && !isFinishing())
                m_lan_handler.postDelayed(this,
                    m_lan_server == null ? LAN_RETRY_MS : LAN_REFRESH_MS);
        }
    };
    // ------------------------------------------------------------------------
    public native static void debugMsg(String msg);
    // ------------------------------------------------------------------------
    private native static void handlePadding(boolean val);
    // ------------------------------------------------------------------------
    private native static void saveKeyboardHeight(int height);
    // ------------------------------------------------------------------------
    private native static void saveMovedHeight(int height);
    // ------------------------------------------------------------------------
    private native static void addDNSSrvRecords(String name, int weight);
    // ------------------------------------------------------------------------
    private native static void pauseRenderingJNI();
    private native static void setLanControllerConnectedJNI(boolean connected);
    private native static void queueGentvHomeActionJNI(String action);

    private final GentvHomeProtocol.LaunchQueue m_gentv_actions =
        new GentvHomeProtocol.LaunchQueue(SuperTuxKartActivity::queueGentvHomeActionJNI);
    // ------------------------------------------------------------------------
    private void showExtractProgressPrivate()
    {
        WindowManager wm =
            (WindowManager)getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics display_metrics = new DisplayMetrics();
        wm.getDefaultDisplay().getMetrics(display_metrics);
        int padding = display_metrics.widthPixels / 64;

        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(padding, padding, padding, padding);
        ll.setGravity(Gravity.CENTER);

        LinearLayout.LayoutParams ll_param = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        ll_param.gravity = Gravity.CENTER;
        TextView tv = new TextView(this);
        // From values strings.xml which is generated by make.sh
        tv.setText(getString(R.string.po_extract_game_data));
        tv.setLayoutParams(ll_param);

        ll_param = new LinearLayout.LayoutParams(
            display_metrics.widthPixels,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        ll_param.gravity = Gravity.CENTER;
        ll.setLayoutParams(ll_param);

        m_progress_bar = new ProgressBar(this, null,
            android.R.attr.progressBarStyleHorizontal);
        m_progress_bar.setIndeterminate(false);
        m_progress_bar.setPadding(0, padding, 0, padding);
        m_progress_bar.setLayoutParams(ll_param);
        ll.addView(tv);
        ll.addView(m_progress_bar);

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setCancelable(false);
        builder.setView(ll);

        m_progress_dialog = builder.create();
        m_progress_dialog.show();
        Window window = m_progress_dialog.getWindow();
        if (window != null)
        {
            WindowManager.LayoutParams layout_params =
                new WindowManager.LayoutParams();
            layout_params.copyFrom(
                m_progress_dialog.getWindow().getAttributes());
            layout_params.width = WindowManager.LayoutParams.MATCH_PARENT;
            layout_params.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            m_progress_dialog.getWindow().setAttributes(layout_params);
        }
    }
    // ------------------------------------------------------------------------
    private void hideKeyboardNative(final boolean clear_text)
    {
        if (m_stk_edittext == null)
            return;

        m_stk_edittext.beforeHideKeyboard(clear_text);

        InputMethodManager imm = (InputMethodManager)
            getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null)
            return;

        imm.hideSoftInputFromWindow(m_stk_edittext.getWindowToken(), 0);
    }
    // ------------------------------------------------------------------------
    private void createSTKEditText()
    {
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT);
        // We move the dummy edittext out of the android screen because we draw
        // our own manually
        params.setMargins(0, -100000, 1, -100010);
        m_stk_edittext = new STKEditText(this);
        // For some copy-and-paste text are not done by commitText in
        // STKInputConnection, so we need an extra watcher
        m_stk_edittext.addTextChangedListener(new TextWatcher()
        {
            @Override
            public void onTextChanged(CharSequence s, int start, int before,
                                      int count) {}
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count,
                                          int after) {}
            @Override
            public void afterTextChanged(Editable edit)
            {
                if (m_stk_edittext != null)
                    m_stk_edittext.updateSTKEditBox();
            }
        });
        addContentView(m_stk_edittext, params);
        // Only focus it and make visible when soft keybord is opened
        m_stk_edittext.setVisibility(View.GONE);
    }
    // ------------------------------------------------------------------------
    @Override
    public void onCreate(Bundle instance)
    {
        super.onCreate(instance);
        readGentvHomeAction(getIntent());
        m_android_tv = !mBrokenLibraries && SDLActivity.isAndroidTV();
        m_keyboard_height = new AtomicInteger();
        m_moved_height = new AtomicInteger();
        m_progress_dialog = null;
        m_progress_bar = null;
        m_splash_screen = null;
        m_bottom_y = m_intial_orientation = 0;
        m_top_padding = m_bottom_padding = m_left_padding = m_right_padding =
            0.0f;
        if (!mBrokenLibraries && mLayout instanceof RelativeLayout)
        {
            m_lan_overlay = new LanControllerOverlay(this);
            mLayout.addView(m_lan_overlay, m_lan_overlay.layoutInGame());
        }
        final View root = getWindow().getDecorView().findViewById(
            android.R.id.content);
        root.getViewTreeObserver().addOnGlobalLayoutListener(new
            OnGlobalLayoutListener()
            {
                @Override
                public void onGlobalLayout()
                {
                    Rect r = new Rect();
                    root.getWindowVisibleDisplayFrame(r);
                    int screen_height = root.getRootView().getHeight();
                    int keyboard_height = screen_height - (r.bottom);
                    m_keyboard_height.set(keyboard_height);
                    int moved_height = 0;
                    int margin = screen_height - m_bottom_y;
                    if (keyboard_height > margin)
                        moved_height = -keyboard_height + margin;
                    m_moved_height.set(-moved_height);
                    SDLActivity.moveView(moved_height);
                }
            });

        InputStream istr = null;
        try
        {
            LinearLayout ll = new LinearLayout(this);
            LinearLayout.LayoutParams ll_param = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
            ll.setLayoutParams(ll_param);

            WindowManager wm =
                (WindowManager)getSystemService(Context.WINDOW_SERVICE);
            DisplayMetrics display_metrics = new DisplayMetrics();
            wm.getDefaultDisplay().getMetrics(display_metrics);
            Bitmap.Config conf = Bitmap.Config.ARGB_8888;
            int w = display_metrics.widthPixels;
            int h = display_metrics.heightPixels;
            Bitmap scaled = Bitmap.createBitmap(w, h, conf);

            Canvas canvas = new Canvas(scaled);
            istr = getAssets().open("data/gui/icons/logo.png");
            Bitmap logo = BitmapFactory.decodeStream(istr);
            Rect src = new Rect(0, 0, logo.getWidth(), logo.getHeight());
            // STK logo is a square
            int target_size = w;
            if (target_size > h)
                target_size = h;
            target_size /= 2;
            Rect dest = new Rect(w / 2 - target_size / 2,
                h / 2 - target_size / 2,
                w / 2 - target_size / 2 + target_size,
                h / 2 - target_size / 2 + target_size);
            canvas.drawBitmap(logo, src, dest, null);

            m_splash_screen = new ImageView(this);
            m_splash_screen.setBackgroundColor(Color.argb(255, 168, 168, 168));
            m_splash_screen.setImageDrawable(new BitmapDrawable(getResources(),
                scaled));
            addContentView(m_splash_screen, ll_param);
        }
        catch (Exception e) {}
        finally
        {
            try
            {
                if (istr != null)
                    istr.close();
            }
            catch(Exception e) {}
        }
    }
    // ------------------------------------------------------------------------
    @Override
    public void onStart()
    {
        super.onStart();
        m_keyboard_height.set(0);
        m_moved_height.set(0);
    }
    // ------------------------------------------------------------------------
    @Override
    protected void onNewIntent(Intent intent)
    {
        super.onNewIntent(intent);
        setIntent(intent);
        readGentvHomeAction(intent);
    }
    // ------------------------------------------------------------------------
    private void readGentvHomeAction(Intent intent)
    {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        String actionId;
        try
        {
            actionId = intent.getStringExtra(GentvHomeProtocol.ACTION_ID);
        }
        catch (RuntimeException malformedExtra)
        {
            return;
        }
        m_gentv_actions.offer(intent.getAction(), actionId);
    }
    // ------------------------------------------------------------------------
    /** Called synchronously by SDL_main after registration and before unload. */
    private void setGentvNativeReady(boolean ready)
    {
        m_gentv_actions.setNativeReady(ready);
    }
    // ------------------------------------------------------------------------
    @Override
    public void onResume()
    {
        m_gentv_actions.setResumed(!mBrokenLibraries);
        super.onResume();
        m_lan_resumed = !mBrokenLibraries;
        if (m_lan_resumed)
            m_lan_refresh.run();
    }
    // ------------------------------------------------------------------------
    @Override
    public void onConfigurationChanged(Configuration configuration)
    {
        super.onConfigurationChanged(configuration);
        if (m_lan_overlay != null)
        {
            m_lan_overlay.setLayoutParams(m_lan_overlay.layoutInGame());
            m_lan_overlay.refreshStrings();
        }
        if (m_lan_dialog != null)
            m_lan_dialog.refreshStrings();
        updateLanViews();
    }
    // ------------------------------------------------------------------------
    @Override
    public void onPause()
    {
        m_gentv_actions.setResumed(false);
        stopLanController();
        super.onPause();
        hideKeyboardNative(false/*clear_text*/);
        if (SDLActivity.mSDLThread != null)
            pauseRenderingJNI();
    }
    // ------------------------------------------------------------------------
    @Override
    protected void onDestroy()
    {
        stopLanController();
        if (m_lan_overlay != null && m_lan_overlay.getParent() instanceof ViewGroup)
            ((ViewGroup)m_lan_overlay.getParent()).removeView(m_lan_overlay);
        m_lan_overlay = null;
        super.onDestroy();
    }
    // ------------------------------------------------------------------------
    private void stopLanController()
    {
        m_lan_resumed = false;
        closeLanServer();
        m_lan_handler.removeCallbacksAndMessages(null);
        if (m_lan_overlay != null)
            m_lan_overlay.hideImmediately();
        if (m_lan_dialog != null)
        {
            LanControllerDialog dialog = m_lan_dialog;
            m_lan_dialog = null;
            dialog.dismiss();
        }
        clearTvKeyboard();
    }
    // ------------------------------------------------------------------------
    private void closeLanServer()
    {
        if (m_lan_server != null)
        {
            m_lan_generation++;
            m_lan_server.close();
            m_lan_server = null;
        }
        setLanConnections(0);
        releaseLanKeys();
    }
    // ------------------------------------------------------------------------
    /** Called by STK's menus via JNI. */
    public void showLanControllerDialog()
    {
        runOnUiThread(() ->
        {
            if (canHandleLanKeys() && m_lan_dialog == null)
            {
                clearTvKeyboard();
                LanControllerDialog dialog = new LanControllerDialog(this);
                m_lan_dialog = dialog;
                dialog.setOnDismissListener(ignored ->
                {
                    if (m_lan_dialog == dialog)
                    {
                        m_lan_dialog = null;
                        updateLanViews();
                    }
                });
                refreshLanController();
                dialog.show();
            }
        });
    }
    // ------------------------------------------------------------------------
    private byte[] readLanResource(int id) throws IOException
    {
        try (InputStream in = getResources().openRawResource(id);
             ByteArrayOutputStream out = new ByteArrayOutputStream())
        {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1)
                out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }
    // ------------------------------------------------------------------------
    private void refreshLanController()
    {
        if (!m_lan_resumed || isFinishing() || isDestroyed()) return;
        try
        {
            Inet4Address address = LanControllerServer.findLanAddress();
            m_lan_no_network = address == null;
            if (m_lan_server != null && (m_lan_server.isClosed() ||
                !m_lan_server.address().equals(address)))
                closeLanServer();
            if (address != null && m_lan_server == null)
            {
                if (m_lan_play_page == null)
                {
                    m_lan_approved_page = readLanResource(R.raw.tv_controller);
                    m_lan_play_page = LanControllerServer.makePlayPage(m_lan_approved_page,
                        readLanResource(R.raw.tv_controller_transport));
                }
                final int generation = ++m_lan_generation;
                m_lan_server = new LanControllerServer(address, m_lan_approved_page,
                    m_lan_play_page, (command, down) -> m_lan_handler.post(() ->
                        {
                            if (m_lan_resumed && m_lan_generation == generation)
                                handleLanKey(command, down);
                        }), m_lan_racing);
                m_lan_server.addConnectionListener(count -> m_lan_handler.post(() ->
                {
                    if (m_lan_resumed && m_lan_generation == generation)
                    {
                        int previous = m_lan_connections;
                        setLanConnections(count);
                        if (LanControllerControls.dismissPairing(m_lan_dialog != null, previous,
                                                                 count, false))
                            dismissLanDialogForPhone();
                        updateLanViews();
                    }
                }));
                m_lan_start_error_reported = false;
            }
        }
        catch (IOException e)
        {
            if (!m_lan_start_error_reported)
            {
                Log.w("STK", "LAN controller could not start", e);
                m_lan_start_error_reported = true;
            }
        }
        updateLanViews();
    }
    // ------------------------------------------------------------------------
    private void updateLanViews()
    {
        if (!m_lan_resumed) return;
        LanControllerServer server = m_lan_server;
        boolean listening = server != null && !server.isClosed();
        String url = !listening ? null :
            "http://" + server.address().getHostAddress() + ":" + server.port() + "/play";
        int connections = listening ? server.connectionCount() : 0;
        boolean dialogOpen = m_lan_dialog != null;
        if (m_lan_overlay != null)
            m_lan_overlay.update(url, connections, dialogOpen);
        if (dialogOpen)
            m_lan_dialog.update(url, connections, m_lan_no_network);
    }
    // ------------------------------------------------------------------------
    /** Called by STK on a transition between driving and menu input. */
    public void setLanControllerRaceMode(boolean racing)
    {
        runOnUiThread(() ->
        {
            if (m_lan_racing == racing || isDestroyed()) return;
            releaseLanKeys();
            m_lan_racing = racing;
            if (m_lan_server != null)
                m_lan_server.setRacing(racing);
        });
    }
    // ------------------------------------------------------------------------
    private void setLanConnections(int count)
    {
        boolean changed = (m_lan_connections > 0) != (count > 0);
        m_lan_connections = count;
        if (changed && m_lan_native_ready && isSdlReady())
            setLanControllerConnectedJNI(count > 0);
        if (count == 0)
        {
            m_lan_focus_queue.clear();
            m_lan_returning_focus = false;
        }
    }
    // ------------------------------------------------------------------------
    private void dismissLanDialogForPhone()
    {
        LanControllerDialog dialog = m_lan_dialog;
        m_lan_dialog = null;
        m_lan_returning_focus = !hasWindowFocus();
        dialog.dismiss();
        updateLanViews();
    }
    // ------------------------------------------------------------------------
    @Override
    public void onWindowFocusChanged(boolean hasFocus)
    {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && m_lan_returning_focus)
        {
            m_lan_returning_focus = false;
            while (!m_lan_focus_queue.isEmpty())
                m_lan_focus_queue.removeFirst().run();
        }
    }
    // ------------------------------------------------------------------------
    private void handleLanKey(LanInputBridge.Command command, boolean down)
    {
        if (down && (!m_lan_resumed || !m_lan_native_ready || !isSdlReady())) return;
        if (LanControllerControls.dismissPairing(m_lan_dialog != null, m_lan_connections,
                                                 m_lan_connections, down))
            dismissLanDialogForPhone();
        if (m_lan_returning_focus)
        {
            if (m_lan_focus_queue.size() >= 32)
                m_lan_focus_queue.clear();
            else
                m_lan_focus_queue.addLast(() -> handleLanKey(command, down));
            return;
        }
        if (down && !hasWindowFocus()) return;
        if (down && !canSendGameKeys())
        {
            if (command == LanInputBridge.Command.BACK || command == LanInputBridge.Command.PAUSE)
                hideKeyboardNative(false);
            return;
        }
        LanInputBridge.Command effective = LanControllerControls.forMode(command, m_lan_racing);
        if (effective == null) return;
        if (down ? !m_lan_commands.add(command) : !m_lan_commands.remove(command)) return;

        int key = lanKeyCode(effective);
        int count = m_lan_keys.get(key);
        if (down)
        {
            m_lan_keys.put(key, count + 1);
            if (count == 0 && !m_remote_keys.get(key))
                SDLActivity.onNativeKeyDown(key);
        }
        else if (count == 1)
        {
            m_lan_keys.delete(key);
            if (!m_remote_keys.get(key))
                SDLActivity.onNativeKeyUp(key);
        }
        else
            m_lan_keys.put(key, count - 1);
    }
    // ------------------------------------------------------------------------
    private static int lanKeyCode(LanInputBridge.Command command)
    {
        switch (command)
        {
        case STEER_LEFT: case DPAD_LEFT: return KeyEvent.KEYCODE_DPAD_LEFT;
        case STEER_RIGHT: case DPAD_RIGHT: return KeyEvent.KEYCODE_DPAD_RIGHT;
        case ACCEL: case DPAD_UP: return KeyEvent.KEYCODE_DPAD_UP;
        case BRAKE: case DPAD_DOWN: return KeyEvent.KEYCODE_DPAD_DOWN;
        case FIRE: return KeyEvent.KEYCODE_SPACE;
        case DPAD_OK: return KeyEvent.KEYCODE_ENTER;
        case NITRO: return KeyEvent.KEYCODE_N;
        case DRIFT: return KeyEvent.KEYCODE_V;
        case RESCUE: return KeyEvent.KEYCODE_DEL;
        case PAUSE: return KeyEvent.KEYCODE_ESCAPE;
        case BACK: return KeyEvent.KEYCODE_BACK;
        case LOOK_BACK: return KeyEvent.KEYCODE_B;
        default: throw new AssertionError(command);
        }
    }
    // ------------------------------------------------------------------------
    private void releaseLanKeys()
    {
        for (int i = 0; i < m_lan_keys.size(); i++)
        {
            int key = m_lan_keys.keyAt(i);
            if (!m_remote_keys.get(key)) SDLActivity.onNativeKeyUp(key);
        }
        m_lan_keys.clear();
        m_lan_commands.clear();
        m_lan_focus_queue.clear();
    }
    // ------------------------------------------------------------------------
    private void clearTvKeyboard()
    {
        releaseLanKeys();
        for (int i = 0; i < m_remote_keys.size(); i++)
            SDLActivity.onNativeKeyUp(m_remote_keys.keyAt(i));
        m_remote_keys.clear();
    }
    // ------------------------------------------------------------------------
    private boolean isSdlReady()
    {
        return !mBrokenLibraries && mSDLThread != null && !isFinishing() && !isDestroyed();
    }
    // ------------------------------------------------------------------------
    private boolean canSendGameKeys()
    {
        return isSdlReady() &&
            (m_stk_edittext == null || !m_stk_edittext.hasFocus()) &&
            !SDLActivity.isScreenKeyboardShown();
    }
    // ------------------------------------------------------------------------
    private boolean canHandleLanKeys()
    {
        return m_lan_resumed && m_lan_native_ready && canSendGameKeys();
    }
    // ------------------------------------------------------------------------
    private boolean canHandleTvKeys()
    {
        return m_android_tv && canSendGameKeys();
    }
    // ------------------------------------------------------------------------
    @Override
    public boolean dispatchKeyEvent(KeyEvent event)
    {
        int key = event.getKeyCode();
        if ((key == KeyEvent.KEYCODE_MENU || key == KeyEvent.KEYCODE_INFO) &&
            canHandleLanKeys())
        {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled())
                showLanControllerDialog();
            return true;
        }

        // SDL treats DPAD-only devices as joysticks as well. Route their
        // remote keys through SDL's keyboard JNI, leaving gamepads to SDL.
        InputDevice device = event.getDevice();
        int sources = event.getSource() | (device == null ? 0 : device.getSources());
        if (!canHandleTvKeys() ||
            (sources & InputDevice.SOURCE_CLASS_JOYSTICK) != 0 ||
            (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (sources & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE)
        {
            return super.dispatchKeyEvent(event);
        }

        switch (key)
        {
        case KeyEvent.KEYCODE_DPAD_CENTER:
            key = KeyEvent.KEYCODE_ENTER;
            break;
        case KeyEvent.KEYCODE_DPAD_UP:
        case KeyEvent.KEYCODE_DPAD_DOWN:
        case KeyEvent.KEYCODE_DPAD_LEFT:
        case KeyEvent.KEYCODE_DPAD_RIGHT:
        case KeyEvent.KEYCODE_ENTER:
        case KeyEvent.KEYCODE_SPACE:
        case KeyEvent.KEYCODE_BACK:
        case KeyEvent.KEYCODE_ESCAPE:
            break;
        default:
            return super.dispatchKeyEvent(event);
        }

        if (event.getAction() == KeyEvent.ACTION_DOWN)
        {
            boolean navigation = key == KeyEvent.KEYCODE_DPAD_UP ||
                key == KeyEvent.KEYCODE_DPAD_DOWN ||
                key == KeyEvent.KEYCODE_DPAD_LEFT ||
                key == KeyEvent.KEYCODE_DPAD_RIGHT;
            if (navigation || event.getRepeatCount() == 0)
            {
                m_remote_keys.put(key, true);
                SDLActivity.onNativeKeyDown(key);
            }
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP)
        {
            m_remote_keys.delete(key);
            if (m_lan_keys.get(key) == 0)
                SDLActivity.onNativeKeyUp(key);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
    // ------------------------------------------------------------------------
    @Override
    public void onBackPressed()
    {
        if (canHandleTvKeys())
        {
            SDLActivity.onNativeKeyDown(KeyEvent.KEYCODE_BACK);
            if (m_lan_keys.get(KeyEvent.KEYCODE_BACK) == 0 &&
                !m_remote_keys.get(KeyEvent.KEYCODE_BACK))
                SDLActivity.onNativeKeyUp(KeyEvent.KEYCODE_BACK);
        }
        else
        {
            super.onBackPressed();
        }
    }
    // ------------------------------------------------------------------------
    /* SDL manually dlopen main to allow unload after main thread exit. */
    protected String[] getLibraries()
    {
        return new String[]{ "SDL2" };
    }
    // ------------------------------------------------------------------------
    protected String getMainSharedObject()
    {
        return getContext().getApplicationInfo().nativeLibraryDir + "/libmain.so";
    }
    // ------------------------------------------------------------------------
    public void showKeyboard(final int type, final int y)
    {
        final Context context = this;
        // Need to run in ui thread as it access the view m_stk_edittext
        runOnUiThread(new Runnable()
        {
            @Override
            public void run()
            {
                m_bottom_y = y;
                InputMethodManager imm = (InputMethodManager)
                    getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm == null)
                    return;

                if (m_stk_edittext == null)
                    createSTKEditText();

                m_stk_edittext.configType(type);
                m_stk_edittext.setVisibility(View.VISIBLE);
                m_stk_edittext.requestFocus();

                imm.showSoftInput(m_stk_edittext,
                    InputMethodManager.SHOW_FORCED);
            }
        });
    }
    // ------------------------------------------------------------------------
    /* Called by STK in JNI. */
    public void hideKeyboard(final boolean clear_text)
    {
        runOnUiThread(new Runnable()
        {
            @Override
            public void run()
            {
                m_bottom_y = 0;
                hideKeyboardNative(clear_text);
            }
        });
    }
    // ------------------------------------------------------------------------
    /* Called by STK in JNI. */
    public void fromSTKEditBox(final int widget_id, final String text,
                               final int selection_start,
                               final int selection_end, final int type)
    {
        runOnUiThread(new Runnable()
        {
            @Override
            public void run()
            {
                if (m_stk_edittext == null)
                    createSTKEditText();
                m_stk_edittext.configType(type);
                m_stk_edittext.setTextFromSTK(widget_id, text, selection_start,
                    selection_end);
            }
        });
    }
    // ------------------------------------------------------------------------
    public String[] getDNSTxtRecords(String domain)
    {
        try
        {
            ResolverResult<TXT> txts =
                DnssecResolverApi.INSTANCE.resolve(domain, TXT.class);
            Set<TXT> ans = txts.getAnswers();
            String[] result = new String[ans.size()];
            int i = 0;
            for (TXT t : ans)
                result[i++] = t.getText();
            return result;
        }
        catch (Exception e)
        {
            e.printStackTrace();
            return new String[0];
        }
    }
    // ------------------------------------------------------------------------
    public void getDNSSrvRecords(String domain)
    {
        try
        {
            ResolverResult<SRV> srvs =
                DnssecResolverApi.INSTANCE.resolve(domain, SRV.class);
            Set<SRV> ans = srvs.getAnswers();
            for (SRV s : ans)
                addDNSSrvRecords(s.target.toString() + ":" + s.port, s.weight);
        }
        catch (Exception e)
        {
            e.printStackTrace();
        }
    }
    // ------------------------------------------------------------------------
    public boolean isHardwareKeyboardConnected()
    {
        return getResources().getConfiguration()
            .keyboard == Configuration.KEYBOARD_QWERTY;
    }
    // ------------------------------------------------------------------------
    public int getScreenSize()
    {
        return getResources().getConfiguration().screenLayout &
            Configuration.SCREENLAYOUT_SIZE_MASK;
    }
    // ------------------------------------------------------------------------
    public float getTopPadding()                      { return m_top_padding; }
    // ------------------------------------------------------------------------
    public float getBottomPadding()                { return m_bottom_padding; }
    // ------------------------------------------------------------------------
    public float getLeftPadding()                    { return m_left_padding; }
    // ------------------------------------------------------------------------
    public float getRightPadding()                  { return m_right_padding; }
    // ------------------------------------------------------------------------
    public int getInitialOrientation()         { return m_intial_orientation; }
    // ------------------------------------------------------------------------

    public void showExtractProgress(final int progress)
    {
        runOnUiThread(new Runnable()
        {
            @Override
            public void run()
            {
                if (progress == -1)
                {
                    if (m_progress_dialog != null)
                    {
                        m_progress_dialog.dismiss();
                        m_progress_dialog = null;
                        m_progress_bar = null;
                    }
                    AlertDialog.Builder error =
                        new AlertDialog.Builder(SDL.getContext());
                    error.setMessage(getString(R.string.po_extract_error_msg));
                    error.setTitle(getString(R.string.po_extract_error));
                    error.setPositiveButton(getString(R.string.po_quit),
                        new DialogInterface.OnClickListener()
                        {
                            @Override
                            public void onClick(DialogInterface dialog,
                                                int id)
                            {
                                android.os.Process.killProcess(
                                    android.os.Process.myPid());
                            }
                        });
                    error.setCancelable(false);
                    error.create().show();
                    return;
                }
                if (progress == 0 && m_progress_dialog == null)
                    showExtractProgressPrivate();
                else if (progress == 100 && m_progress_dialog != null)
                {
                    m_progress_dialog.dismiss();
                    m_progress_dialog = null;
                    m_progress_bar = null;
                }
                else if (m_progress_bar != null &&
                    m_progress_bar.getProgress() != progress)
                {
                    m_progress_bar.setProgress(progress);
                }
            }
        });

    }
    // ------------------------------------------------------------------------
    public void hideSplashScreen()
    {
        // STK calls this after SDL, the input manager and the native GUI are initialized.
        runOnUiThread(() ->
        {
            if (isFinishing() || isDestroyed()) return;
            m_lan_native_ready = true;
            if (isSdlReady()) setLanControllerConnectedJNI(m_lan_connections > 0);
            if (m_splash_screen != null)
            {
                final ImageView splash = m_splash_screen;
                splash.animate().setDuration(200).alpha(0).setListener(new AnimatorListenerAdapter()
                {
                    @Override
                    public void onAnimationEnd(Animator animation)
                    {
                        if (splash.getParent() instanceof ViewGroup)
                            ((ViewGroup)splash.getParent()).removeView(splash);
                        if (m_splash_screen == splash)
                            m_splash_screen = null;
                    }
                });
            }
        });
    }
    // ------------------------------------------------------------------------
    @Override
    public void onAttachedToWindow()
    {
        super.onAttachedToWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        {
            DisplayCutout dc = getWindow().getDecorView().getRootWindowInsets()
                .getDisplayCutout();
            if (dc != null)
            {
                m_top_padding = (float)dc.getBoundingRectTop().height();
                m_bottom_padding = (float)dc.getBoundingRectBottom().height();
                m_left_padding = (float)dc.getBoundingRectLeft().width();
                m_right_padding = (float)dc.getBoundingRectRight().width();
                // Left or right will depend on the device initial orientation
                // So save it for dealing with device rotation later
                m_intial_orientation = SDLActivity.getCurrentOrientation();
            }
        }
    }
    // ------------------------------------------------------------------------
    @Override
    public void onMultiWindowModeChanged(boolean isInMultiWindowMode,
                                         Configuration newConfig)
    {
        handlePadding(isInMultiWindowMode);
    }
    // ------------------------------------------------------------------------
    public int getKeyboardHeight()          { return m_keyboard_height.get(); }
    // ------------------------------------------------------------------------
    public int getMovedHeight()                { return m_moved_height.get(); }
    // ------------------------------------------------------------------------
    public String getLocaleString()
    {
        Configuration config = getResources().getConfiguration();
        Locale locale = Build.VERSION.SDK_INT >= 24 && !config.getLocales().isEmpty()
            ? config.getLocales().get(0) : config.locale;
        if (locale == null)
            locale = Locale.getDefault();

        String language = locale.getLanguage();
        String country = locale.getCountry();
        if ("zh".equals(language))
        {
            String script = locale.getScript();
            boolean traditional = "Hant".equals(script) || (script.isEmpty() &&
                ("TW".equals(country) || "HK".equals(country) || "MO".equals(country)));
            return traditional ? "zh_TW" : "zh_CN";
        }
        if ("iw".equals(language))
            language = "he";
        else if ("in".equals(language))
            language = "id";
        else if ("ji".equals(language))
            language = "yi";
        return country.isEmpty() ? language : language + "_" + country;
    }

}
