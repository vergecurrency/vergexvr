package com.vergepay.wallet.ui.dialogs;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.View.MeasureSpec;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class StealthQrRenderTest {
    @Test public void brandedWhiteFooterLeavesTheWholeCodeScannable() throws Exception {
        String code = "vergetestspq" + TextUtils.join("", Collections.nCopies(6, "Ab3dE_f7gHiJ-9kL"));
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        for (int width : new int[]{240, 480, 1080}) {
            Bitmap[] frame = new Bitmap[1];
            instrumentation.runOnMainSync(() -> {
                StealthQrView view = new StealthQrView(instrumentation.getTargetContext());
                view.display(code);
                view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
                frame[0] = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
                view.draw(new Canvas(frame[0]));
            });

            int w = frame[0].getWidth(), h = frame[0].getHeight();
            int[] pixels = new int[w * h];
            frame[0].getPixels(pixels, 0, w, 0, 0, w, h);
            assertEquals(Color.WHITE, frame[0].getPixel(w / 8, h - w / 11));
            boolean hasWordmark = false;
            for (int y = h - w / 7; y < h - w / 20; y++) {
                for (int x = w / 3; x < 2 * w / 3; x++) {
                    int color = pixels[y * w + x];
                    if (Color.blue(color) > Color.red(color)) hasWordmark = true;
                }
            }
            assertTrue("Missing colored wordmark in footer", hasWordmark);
            BinaryBitmap image = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w, h, pixels)));
            assertEquals(code, new QRCodeReader().decode(image).getText());
        }
    }
}
