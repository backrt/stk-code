// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Build;
import android.view.View;

import org.supertuxkart.stk_dbg.R;

/** Shared QR view for the large dialog and the in-game overlay. */
final class LanQrView extends View {
    private final Paint ink = new Paint();
    private boolean[][] code;

    LanQrView(Context context) {
        super(context);
        ink.setColor(Color.BLACK);
        ink.setAntiAlias(false);
        ink.setFilterBitmap(false);
        setBackgroundColor(Color.WHITE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setForceDarkAllowed(false);
        refreshContentDescription();
    }

    void refreshContentDescription() {
        setContentDescription(getContext().getText(R.string.phone_controller_qr_description));
    }

    void setCode(String url) {
        code = QrCodeEncoder.encode(url);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (code != null) {
            QrModuleLayout.draw(code, getWidth(), getHeight(),
                    (left, top, right, bottom) -> canvas.drawRect(left, top, right, bottom, ink));
        }
    }
}
