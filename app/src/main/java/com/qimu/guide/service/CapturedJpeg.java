package com.qimu.guide.service;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.os.Build;

import androidx.annotation.RequiresApi;
import androidx.annotation.WorkerThread;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Reject a missing/truncated JPEG before displaying it or uploading it to the guide. */
public final class CapturedJpeg {
    private CapturedJpeg() { }

    /** Run off the UI thread, after the SDK has closed its image writer. */
    @WorkerThread
    public static boolean isComplete(File file) {
        if (!hasCompleteEnvelope(file)) return false;
        try {
            // Some JPEG decoders silently fill missing blocks with gray even with
            // partial images disabled. Check the camera's baseline scan first.
            if (!BaselineJpegScan.hasExpectedBlocks(file)) return false;
            Bitmap image = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? decodeStrict(file) : decodeLegacy(file);
            if (image == null) return false;
            image.recycle();
            return true;
        } catch (IOException | RuntimeException invalidImage) {
            return false;
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private static Bitmap decodeStrict(File file) throws IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, source) -> {
            decoder.setOnPartialImageListener(error -> false);
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetSampleSize(sampleSize(info.getSize().getWidth(), info.getSize().getHeight()));
        });
    }

    private static Bitmap decodeLegacy(File file) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        if (options.outWidth <= 0 || options.outHeight <= 0) return null;
        options.inJustDecodeBounds = false;
        options.inSampleSize = sampleSize(options.outWidth, options.outHeight);
        return BitmapFactory.decodeFile(file.getPath(), options);
    }

    // Validate every row. Keep the 640x360 glasses image at full resolution,
    // and limit the temporary validation bitmap to about 8 MiB for larger files.
    private static int sampleSize(int width, int height) {
        int sample = 1;
        while ((long) (width / sample) * (height / sample) > 2_097_152L) sample *= 2;
        return sample;
    }

    // This checks the transfer envelope, not the integrity of every compressed scan.
    public static boolean hasCompleteEnvelope(File file) {
        if (file == null || !file.isFile()) return false;
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            if (input.length() < 4 || input.readUnsignedShort() != 0xffd8) return false;
            input.seek(input.length() - 2);
            return input.readUnsignedShort() == 0xffd9;
        } catch (IOException e) {
            return false;
        }
    }
}
