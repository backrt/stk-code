// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import org.supertuxkart.stk_dbg.R;

/** A passive pairing card drawn above the game surface. UI thread only. */
public final class LanControllerOverlay extends LinearLayout {
    private static final int FADE_MS = 180;
    private final LanQrView qr;
    private final TextView title;
    private final TextView address;
    private boolean showing;
    private String encodedUrl;

    public LanControllerOverlay(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setPadding(dp(11), dp(10), dp(11), dp(9));
        setElevation(dp(4));
        GradientDrawable porcelain = new GradientDrawable();
        porcelain.setColor(0xf7fcfcfc);
        porcelain.setStroke(dp(1), 0xffe2e4e8);
        porcelain.setCornerRadius(dp(14));
        setBackground(porcelain);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        makePassive(this);

        qr = new LanQrView(context);
        makePassive(qr);
        addView(qr, new LayoutParams(dp(108), dp(108)));

        title = line(context, 13, 0xff262b32);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        LayoutParams titleParams = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = dp(5);
        addView(title, titleParams);

        address = line(context, 10, 0xff68727c);
        address.setTypeface(Typeface.MONOSPACE);
        LayoutParams addressParams = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        addressParams.topMargin = dp(2);
        addView(address, addressParams);
        refreshStrings();
        setVisibility(GONE);
    }

    public void refreshStrings() {
        title.setText(R.string.phone_controller_overlay_title);
        qr.refreshContentDescription();
    }

    public RelativeLayout.LayoutParams layoutInGame() {
        DisplayMetrics screen = getResources().getDisplayMetrics();
        int shortSide = Math.min(screen.widthPixels, screen.heightPixels);
        int qrSize = Math.min(dp(116), Math.max(dp(100), Math.round(shortSide * 0.18f)));
        qrSize = Math.min(qrSize, Math.round(shortSide * 0.20f));
        qr.setLayoutParams(new LayoutParams(qrSize, qrSize));

        RelativeLayout.LayoutParams corner = new RelativeLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        corner.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        corner.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
        corner.topMargin = Math.min(dp(18), shortSide / 24);
        corner.rightMargin = Math.min(dp(20), shortSide / 22);
        return corner;
    }

    public void update(String url, int connections, boolean dialogOpen) {
        if (dialogOpen) {
            // Remove the corner QR before the input-taking dialog enters the window.
            hideImmediately();
            return;
        }
        boolean visible = LanControllerOverlayState.visible(url, connections, dialogOpen);
        if (visible && !url.equals(encodedUrl)) {
            qr.setCode(url);
            address.setText(Uri.parse(url).getAuthority());
            encodedUrl = url;
        }
        if (showing == visible) return;

        showing = visible;
        animate().cancel();
        if (visible) {
            if (getVisibility() == GONE) {
                setAlpha(0f);
                setVisibility(VISIBLE);
            }
            animate().alpha(1f).setDuration(FADE_MS).start();
        } else {
            animate().alpha(0f).setDuration(FADE_MS).withEndAction(() -> {
                if (!showing) setVisibility(GONE);
            }).start();
        }
    }

    public void hideImmediately() {
        showing = false;
        animate().cancel();
        setAlpha(0f);
        setVisibility(GONE);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) { return false; }
    @Override public boolean dispatchTouchEvent(MotionEvent event) { return false; }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) { return false; }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static TextView line(Context context, int size, int color) {
        TextView view = new TextView(context);
        view.setSingleLine(true);
        view.setIncludeFontPadding(false);
        view.setGravity(Gravity.CENTER);
        view.setTextSize(size);
        view.setTextColor(color);
        makePassive(view);
        return view;
    }

    private static void makePassive(View view) {
        view.setFocusableInTouchMode(false);
        view.setFocusable(false);
        view.setClickable(false);
        view.setLongClickable(false);
    }
}
