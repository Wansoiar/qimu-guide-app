package com.qimu.guide.service;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.graphics.Color;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;

@RunWith(AndroidJUnit4.class)
public final class CapturedJpegAndroidTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder(
            InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());

    @Test public void acceptsBlackGrayAndRealGrayLowerHalf() throws Exception {
        for (int color : new int[]{Color.BLACK, Color.rgb(128, 128, 128)}) {
            int[] pixels = new int[640 * 360];
            Arrays.fill(pixels, color);
            assertTrue(CapturedJpeg.isComplete(write(encode(pixels))));
        }
        assertTrue(CapturedJpeg.isComplete(write(encode(grayLowerHalf()))));
    }

    @Test public void rejectsMissingCompressedDataWithEndMarkerStillPresent() throws Exception {
        byte[] jpeg = encode(grayLowerHalf());
        byte[] partial = Arrays.copyOf(jpeg, jpeg.length / 2);
        partial[partial.length - 2] = (byte) 0xff;
        partial[partial.length - 1] = (byte) 0xd9;
        File file = write(partial);
        assertTrue(CapturedJpeg.hasCompleteEnvelope(file));
        assertFalse(CapturedJpeg.isComplete(file));
    }

    private static int[] grayLowerHalf() {
        int[] pixels = new int[640 * 360];
        for (int i = 0; i < pixels.length / 2; i++) {
            pixels[i] = Color.rgb(i & 255, (i * 31) & 255, (i / 640) & 255);
        }
        Arrays.fill(pixels, pixels.length / 2, pixels.length, Color.rgb(128, 128, 128));
        return pixels;
    }

    private static byte[] encode(int[] pixels) {
        Bitmap image = Bitmap.createBitmap(pixels, 640, 360, Bitmap.Config.ARGB_8888);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, output));
            return output.toByteArray();
        } finally {
            image.recycle();
        }
    }

    private File write(byte[] data) throws Exception {
        File result = temporary.newFile();
        try (FileOutputStream output = new FileOutputStream(result)) {
            output.write(data);
        }
        return result;
    }
}
