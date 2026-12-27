package com.vergepay.wallet.ui.dialogs;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.Build;
import android.view.View;
import com.vergepay.wallet.util.QrUtils;

/** A single scanner-compatible frame, with motion confined to the branded perimeter. */
final class StealthQrView extends View {
    private static final int CYAN = 0xff56f6ff, VIOLET = 0xffb493ff, NIGHT = 0xff080e21;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pixels = new Paint();
    private final Rect tile = new Rect();
    private final Matrix rotation = new Matrix();
    private SweepGradient orbit;
    private LinearGradient mark;
    private Bitmap bitmap;

    StealthQrView(Context context) {
        super(context);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setTypeface(Typeface.create("sans-serif-black", Typeface.ITALIC));
        ink.setLetterSpacing(.11f);
        pixels.setFilterBitmap(false);
        setSaveEnabled(false);
    }

    void display(String code) {
        bitmap = code == null ? null : QrUtils.create(code, Color.BLACK, Color.WHITE, 4);
        setVisibility(bitmap == null ? GONE : VISIBLE);
        invalidate();
    }

    @Override protected void onMeasure(int width, int height) {
        int size = Math.min(MeasureSpec.getSize(width), Math.round(348 * getResources().getDisplayMetrics().density));
        setMeasuredDimension(size, Math.round(size * 1.075f));
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        orbit = new SweepGradient(w * .5f, h * .5f,
                new int[]{CYAN, 0xff273668, VIOLET, 0xff273668, CYAN}, null);
        mark = new LinearGradient(w * .15f, 0, w * .85f, 0,
                new int[]{0xff008699, 0xff254477, 0xff7140c5}, null, Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (bitmap == null) return;
        int w = getWidth(), h = getHeight(), modules = bitmap.getWidth();
        int size = (int) (.88f * w / modules) * modules;
        if (size < modules) return;
        int offset = (w - size) / 2;
        tile.set(offset, offset, offset + size, offset + size);
        ink.setShader(null);
        ink.setColor(NIGHT);
        float radius = w * .065f;
        canvas.drawRoundRect(0, 0, w, h, radius, radius, ink);
        boolean motion = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
        rotation.setRotate(motion ? (getDrawingTime() % 4800) * .075f : 0, w * .5f, h * .5f);
        orbit.setLocalMatrix(rotation);
        ink.setShader(orbit);
        float edge = w * .032f;
        canvas.drawRoundRect(edge, edge, w - edge, h - edge, edge, edge, ink);
        ink.setShader(null);
        ink.setColor(Color.WHITE);
        edge += w * .009f;
        canvas.drawRoundRect(edge, edge, w - edge, h - edge, edge * .67f, edge * .67f, ink);
        canvas.drawBitmap(bitmap, null, tile, pixels);

        // Keep the entire four-module quiet zone inside the tile untouched.
        float center = (tile.bottom + h - edge) * .5f;
        ink.setShader(mark);
        ink.setTextSize(w * .061f);
        canvas.drawText("STEALTHPQ", w * .5f, center + w * .021f, ink);
        ink.setStrokeWidth(w * .009f);
        for (int i = 0; i < 3; i++) {
            float x = w * (.175f + i * .02f);
            canvas.drawLine(x, center + w * .017f, x + w * .016f, center - w * .017f, ink);
            canvas.drawLine(w - x, center - w * .017f, w - x - w * .016f, center + w * .017f, ink);
        }
        if (motion && isShown() && hasWindowFocus()) postInvalidateDelayed(33);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) invalidate();
    }
}
