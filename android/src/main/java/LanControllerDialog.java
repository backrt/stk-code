// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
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

/** Native TV pairing card. All instance methods are called on the UI thread. */
public final class LanControllerDialog extends Dialog {
    private static final int INK = 0xff20252c;
    private static final int MUTED = 0xff535d67;
    private static final int GREEN = 0xff246948;
    private final float density;
    private final int cardWidth;
    private final TextView address;
    private final TextView status;
    private final TextView instructions;
    private final QrView qr;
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

        TextView title = label(activity, "手机扫码当手柄", compact ? 23 : 28, INK, true);
        card.addView(title);

        status = label(activity, "", 14, MUTED, true);
        status.setPadding(dp(14), dp(4), dp(14), dp(4));
        add(card, status, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, compact ? 6 : 10);

        qr = new QrView(activity);
        int qrSize = Math.min(dp(228), screenHeight * (compact ? 33 : 39) / 100);
        add(card, qr, qrSize, qrSize, compact ? 2 : 6);

        address = label(activity, "", compact ? 18 : 22, INK, true);
        address.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        address.setMaxLines(1);
        add(card, address, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0);

        instructions = label(activity, "① 同一 Wi-Fi    ② 微信／相机扫码    ③ 手机变手柄",
                compact ? 13 : 15, MUTED, false);
        add(card, instructions, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, compact ? 5 : 9);

        Button close = new Button(activity);
        close.setText("关闭 · OK / 返回");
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
        close.requestFocus();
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
        if (newUrl != null && !newUrl.equals(url)) qr.setCode(QrCodeEncoder.encode(newUrl));
        url = newUrl;
        boolean ready = url != null;
        qr.setVisibility(ready ? View.VISIBLE : View.GONE);
        address.setText(ready ? url : noNetwork ? "请连接 Wi-Fi" : "暂时无法开启手机手柄");
        // Long private IPv4 addresses plus the /play route can exceed compact TV widths.
        if (ready) {
            address.setTextScaleX(1f);
            float width = address.getPaint().measureText(url);
            if (width > cardWidth - dp(48)) {
                address.setTextScaleX((cardWidth - dp(48)) / width);
            }
        } else {
            address.setTextScaleX(1f);
        }
        instructions.setText(ready ? "① 同一 Wi-Fi    ② 微信／相机扫码    ③ 手机变手柄" :
                noNetwork ? "电视与手机连接同一 Wi-Fi 后即可扫码" : "请用遥控器关闭弹窗后重试");
        boolean connected = ready && connections > 0;
        status.setText(connected ? "1P 手机已连接" : ready ? "等待扫码" : "暂未就绪");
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

    private static final class QrView extends View {
        private final Paint ink = new Paint();
        private boolean[][] code;

        QrView(Activity activity) {
            super(activity);
            ink.setColor(Color.BLACK);
            ink.setAntiAlias(false);
            setContentDescription("手机手柄二维码");
        }

        void setCode(boolean[][] code) {
            this.code = code;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (code == null) return;
            int size = code.length + 8;
            int scale = Math.min(getWidth(), getHeight()) / size;
            int left = (getWidth() - size * scale) / 2 + 4 * scale;
            int top = (getHeight() - size * scale) / 2 + 4 * scale;
            canvas.drawColor(Color.WHITE);
            for (int y = 0; y < code.length; y++) {
                for (int x = 0; x < code.length; x++) {
                    if (code[y][x]) {
                        int px = left + x * scale, py = top + y * scale;
                        canvas.drawRect(px, py, px + scale, py + scale, ink);
                    }
                }
            }
        }
    }
}
