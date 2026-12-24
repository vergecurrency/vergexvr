package com.vergepay.wallet.ui.dialogs;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.EncodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.vergepay.core.pq.PqNetwork;
import com.vergepay.core.pq.StealthPqRecipient;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumMap;

import static org.junit.Assert.*;

public class StealthQrTest {
    @Test public void caseSensitiveTestnetCodeSurvivesScannerAtSeveralScales() throws Exception {
        String prefix = "vergetestspq";
        byte[] record = new byte[72];
        ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN).putInt(57500);
        for (int i = 4; i < 68; i++) record[i] = (byte) (255 - i);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(prefix.getBytes(StandardCharsets.US_ASCII));
        digest.update(record, 0, 68);
        System.arraycopy(digest.digest(), 0, record, 68, 4);
        String code = prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(record);
        EnumMap<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.MARGIN, 4);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        BitMatrix matrix = new QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 0, 0, hints);
        for (int scale : new int[]{3, 6, 12}) {
            int size = matrix.getWidth() * scale;
            int width = size + 16 * scale, height = width + 6 * scale;
            int[] pixels = new int[width * height];
            Arrays.fill(pixels, 0xff080e21);
            for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
                pixels[(y + scale * 8) * width + x + scale * 8] =
                        matrix.get(x / scale, y / scale) ? 0xff000000 : 0xffffffff;
            }
            BinaryBitmap image = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(width, height, pixels)));
            String result = new QRCodeReader().decode(image).getText();
            assertEquals(code, result);
            try (StealthPqRecipient parsed = StealthPqRecipient.decode(PqNetwork.TEST, result)) {
                assertEquals(57500, parsed.height);
            }
        }
    }
}
