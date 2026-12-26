package com.qimu.guide.service;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;

public class CapturedJpegTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void acceptsCompleteEnvelope() throws Exception {
        assertTrue(CapturedJpeg.hasCompleteEnvelope(write(255, 216, 1, 2, 255, 217)));
    }

    @Test public void rejectsTruncatedPhotoEvenWhenHeaderExists() throws Exception {
        assertFalse(CapturedJpeg.hasCompleteEnvelope(write(255, 216, 1, 2)));
        assertFalse(CapturedJpeg.hasCompleteEnvelope(write(255, 216, 1, 255)));
    }

    @Test public void rejectsMissingOrNonJpegData() throws Exception {
        assertFalse(CapturedJpeg.hasCompleteEnvelope(null));
        assertFalse(CapturedJpeg.hasCompleteEnvelope(new File(temporary.getRoot(), "missing")));
        assertFalse(CapturedJpeg.hasCompleteEnvelope(temporary.getRoot()));
        assertFalse(CapturedJpeg.hasCompleteEnvelope(write()));
        assertFalse(CapturedJpeg.hasCompleteEnvelope(write(1, 2, 255, 217)));
    }

    @Test public void fullNeutralGrayScanIsValidButMissingMiddleWithEoiIsRejected() throws Exception {
        byte[] encoded = neutralJpeg(false);
        assertTrue(BaselineJpegScan.hasExpectedBlocks(writeBytes(encoded)));
        byte[] damaged = new byte[encoded.length - 500];
        System.arraycopy(encoded, 0, damaged, 0, 500);
        System.arraycopy(encoded, 1000, damaged, 500, damaged.length - 500);
        File partial = writeBytes(damaged);
        assertTrue(CapturedJpeg.hasCompleteEnvelope(partial));
        assertFalse(BaselineJpegScan.hasExpectedBlocks(partial));
        assertFalse(CapturedJpeg.isComplete(partial)); // Fails before platform decode.
    }

    @Test public void restartMarkersMustMatchTheExpectedRowBoundaryAndSequence() throws Exception {
        byte[] encoded = neutralJpeg(true);
        assertTrue(BaselineJpegScan.hasExpectedBlocks(writeBytes(encoded)));
        // There are 23 MCU rows. Alter the restart marker before the last row.
        int marker = encoded.length - 2 - 60 - 1;
        encoded[marker] = (byte) 0xd0;
        assertFalse(BaselineJpegScan.hasExpectedBlocks(writeBytes(encoded)));
    }

    @Test public void malformedSegmentAndEntropyAreRejectedWithoutPlatformDecode() throws Exception {
        assertFalse(CapturedJpeg.isComplete(write(255, 216, 255, 196, 0, 3, 0, 255, 217)));
        assertFalse(CapturedJpeg.isComplete(write(255, 216, 255, 192, 0, 17, 255, 217)));
        byte[] damaged = neutralJpeg(false);
        damaged[damaged.length - 10] = (byte) 0xff;
        damaged[damaged.length - 9] = (byte) 0xd9;
        assertFalse(BaselineJpegScan.hasExpectedBlocks(writeBytes(damaged)));
    }

    /** Valid flat 640x360 4:2:0 SOF0. Each block uses a one-bit zero DC and one-bit EOB. */
    private static byte[] neutralJpeg(boolean restarts) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeShort(0xffd8);
        out.writeShort(0xffdb);
        out.writeShort(67);
        out.writeByte(0);
        for (int i = 0; i < 64; i++) out.writeByte(1);
        out.writeShort(0xffc0);
        out.writeShort(17);
        out.writeByte(8);
        out.writeShort(360);
        out.writeShort(640);
        out.write(new byte[]{3, 1, 0x22, 0, 2, 0x11, 0, 3, 0x11, 0});
        out.writeShort(0xffc4);
        out.writeShort(38);
        for (int table : new int[]{0, 16}) {
            out.writeByte(table);
            out.writeByte(1);
            out.write(new byte[16]); // Remaining 15 code counts plus the sole symbol, zero.
        }
        if (restarts) {
            out.writeShort(0xffdd);
            out.writeShort(4);
            out.writeShort(40);
        }
        out.writeShort(0xffda);
        out.writeShort(12);
        out.write(new byte[]{3, 1, 0, 2, 0, 3, 0, 0, 63, 0});
        for (int row = 0; row < 23; row++) {
            if (restarts && row != 0) out.writeShort(0xffd0 + ((row - 1) % 8));
            out.write(new byte[60]); // 40 MCUs x 6 blocks x 2 bits.
        }
        out.writeShort(0xffd9);
        return bytes.toByteArray();
    }

    private File writeBytes(byte[] bytes) throws Exception {
        File file = temporary.newFile();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
        return file;
    }

    private File write(int... values) throws Exception {
        File file = temporary.newFile();
        try (FileOutputStream out = new FileOutputStream(file)) {
            for (int value : values) out.write(value);
        }
        return file;
    }
}
