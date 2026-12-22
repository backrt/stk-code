// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.supertuxkart.stk_dbg.R;

/** Native TV pairing card. All instance methods are called on the UI thread. */
public final class LanControllerDialog extends Dialog {
    private static final int INK = 0xff20252c;
    private static final int MUTED = 0xff535d67;
    private static final int GREEN = 0xff246948;
    private final float density;
    private final int cardWidth;
    private final TextView title;
    private final TextView address;
    private final TextView status;
    private final TextView instructions;
    private final LanQrView qr;
    private final Button close;
    private String url;

    public LanControllerDialog(Activity activity) {
        super(activity);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        density = activity.getResources().getDisplayMetrics().density;
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int screenHeight = activity.getResources().getDisplayMetrics().heightPixels;
        boolean compact = screenHeight < dp(480);
        cardWidth = Math.min(dp(550), screenWidth - dp(44));

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(24), dp(compact ? 14 : 22), dp(24), dp(compact ? 12 : 18));
        card.setBackground(panel(Color.WHITE, dp(26)));

        title = label(activity, "", compact ? 23 : 28, INK, true);
        card.addView(title);

        status = label(activity, "", 14, MUTED, true);
        status.setPadding(dp(14), dp(4), dp(14), dp(4));
        add(card, status, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, compact ? 6 : 10);

        qr = new LanQrView(activity);
        int qrSize = Math.min(dp(228), screenHeight * (compact ? 33 : 39) / 100);
        add(card, qr, qrSize, qrSize, compact ? 2 : 6);

        address = label(activity, "", compact ? 18 : 22, INK, true);
        address.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        address.setMaxLines(2);
        add(card, address, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0);

        instructions = label(activity, "",
                compact ? 13 : 15, MUTED, false);
        add(card, instructions, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, compact ? 5 : 9);

        close = new Button(activity);
        close.setAllCaps(false);
        close.setTextSize(compact ? 14 : 16);
        close.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        int[] focused = {android.R.attr.state_focused};
        close.setTextColor(new ColorStateList(new int[][]{focused, new int[0]},
                new int[]{Color.WHITE, INK}));
        StateListDrawable button = new StateListDrawable();
        button.addState(focused, panel(INK, dp(20)));
        button.addState(new int[0], panel(0xffedf0f2, dp(20)));
        close.setBackground(new RippleDrawable(ColorStateList.valueOf(0x335789a6), button, null));
        close.setOnClickListener(view -> dismiss());
        add(card, close, dp(190), dp(compact ? 37 : 43), compact ? 9 : 14);
        setContentView(card);
        setCanceledOnTouchOutside(false);

        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.56f);
            window.setGravity(Gravity.CENTER);
        }
        refreshStrings();
        close.requestFocus();
    }

    public void refreshStrings() {
        title.setText(getContext().getString(R.string.phone_controller_title,
                getContext().getString(R.string.app_name)));
        close.setText(R.string.phone_controller_close);
        qr.refreshContentDescription();
    }

    @Override public void show() {
        super.show();
        Window window = getWindow();
        if (window != null) window.setLayout(cardWidth, LayoutParams.WRAP_CONTENT);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_INFO:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) dismiss();
                return true;
            default:
                return super.dispatchKeyEvent(event);
        }
    }

    public void update(String newUrl, int connections, boolean noNetwork) {
        if (newUrl != null && !newUrl.equals(url)) qr.setCode(newUrl);
        url = newUrl;
        boolean ready = url != null;
        qr.setVisibility(ready ? View.VISIBLE : View.GONE);
        address.setText(ready ? url : getContext().getText(noNetwork ?
                R.string.phone_controller_no_network : R.string.phone_controller_unavailable));
        // Long private IPv4 addresses plus the /play route can exceed compact TV widths.
        address.setMaxLines(ready ? 1 : 2);
        if (ready) {
            address.setTextScaleX(1f);
            float width = address.getPaint().measureText(url);
            if (width > cardWidth - dp(48)) {
                address.setTextScaleX((cardWidth - dp(48)) / width);
            }
        } else {
            address.setTextScaleX(1f);
        }
        instructions.setText(ready ? R.string.phone_controller_steps : noNetwork ?
                R.string.phone_controller_same_network : R.string.phone_controller_retry);
        boolean connected = ready && connections > 0;
        status.setText(connected ? R.string.phone_controller_connected : ready ?
                R.string.phone_controller_waiting : R.string.phone_controller_not_ready);
        status.setTextColor(connected ? GREEN : MUTED);
        status.setBackground(panel(connected ? 0xffe4f4eb : 0xffedf0f2, dp(16)));
    }

    private int dp(int value) { return Math.round(value * density); }

    private void add(LinearLayout card, View view, int width, int height, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.topMargin = dp(top);
        card.addView(view, params);
    }

    private static TextView label(Activity activity, String text, int size, int color, boolean bold) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private static GradientDrawable panel(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

}
