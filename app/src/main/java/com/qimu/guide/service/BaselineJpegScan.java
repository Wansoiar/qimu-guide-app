package com.qimu.guide.service;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/**
 * Guards against a premature end marker in a single-scan baseline JPEG.
 * Walks Huffman symbols to count 8x8 blocks without reconstructing pixels.
 * Progressive, multi-scan and other encodings are left to the platform decoder.
 */
final class BaselineJpegScan {
    private final DataInputStream input;
    private final Huffman[] tables = new Huffman[8]; // DC 0..3, AC 0..3
    private final int[] blocks = new int[256]; // blocks per MCU, by component ID
    private int components, mcuCount, restartInterval;
    private int currentByte, bitsLeft;

    private BaselineJpegScan(DataInputStream input) { this.input = input; }

    static boolean hasExpectedBlocks(File file) throws IOException {
        try (DataInputStream input = new DataInputStream(
                new BufferedInputStream(new FileInputStream(file)))) {
            return new BaselineJpegScan(input).check();
        } catch (java.io.EOFException | InvalidScan e) {
            return false;
        }
    }

    private boolean check() throws IOException {
        if (marker() != 0xd8) return false;
        while (true) {
            int marker = marker();
            if (marker == 0xd9) return false; // No scan.
            int length = input.readUnsignedShort() - 2;
            if (length < 0) return false;
            // A JPEG segment is at most 65533 bytes. Only parse the fields needed
            // to count the blocks and walk the compressed scan.
            byte[] data = new byte[length];
            input.readFully(data);
            switch (marker) {
                case 0xc0: // SOF0
                    if (length < 6 || components != 0) return false;
                    components = data[5] & 255;
                    if (length != 6 + 3 * components || components == 0) return false;
                    if (components != 1 && components != 3) return true;
                    int height = word(data, 1), width = word(data, 3);
                    if (height == 0 || width == 0) return true; // e.g. DNL
                    int maxH = 1, maxV = 1;
                    for (int i = 6; i < length; i += 3) {
                        int h = (data[i + 1] & 255) >>> 4, v = data[i + 1] & 15;
                        if (h < 1 || h > 4 || v < 1 || v > 4) return false;
                        blocks[data[i] & 255] = components == 1 ? 1 : h * v;
                        if (components > 1) {
                            maxH = Math.max(maxH, h);
                            maxV = Math.max(maxV, v);
                        }
                    }
                    mcuCount = ((width - 1) / (8 * maxH) + 1)
                            * ((height - 1) / (8 * maxV) + 1);
                    break;
                case 0xc4: // DHT
                    for (int p = 0; p < length; ) {
                        int id = data[p++] & 255;
                        if ((id & ~0x13) != 0 || length - p < 16) return false;
                        Huffman table = new Huffman(data, p);
                        tables[(id >>> 4) * 4 + (id & 3)] = table;
                        p += 16 + table.symbolCount;
                    }
                    break;
                case 0xdd: // DRI
                    if (length != 2) return false;
                    restartInterval = word(data, 0);
                    break;
                case 0xda: // SOS
                    if (length < 4) return false;
                    if (components == 0 || (data[0] & 255) != components) return true;
                    return checkScan(data);
                default:
                    break; // Skip metadata, quantization tables, other frame types.
            }
        }
    }

    private boolean checkScan(byte[] header) throws IOException {
        if (header.length != 4 + 2 * components) return false;
        Huffman[] dc = new Huffman[components], ac = new Huffman[components];
        int[] repeats = new int[components];
        for (int i = 0; i < components; i++) {
            int selectors = header[2 + i * 2] & 255;
            if ((selectors & ~0x33) != 0) return false;
            dc[i] = tables[selectors >>> 4];
            ac[i] = tables[4 + (selectors & 3)];
            repeats[i] = blocks[header[1 + i * 2] & 255];
            if (repeats[i] == 0) return false;
            if (dc[i] == null || ac[i] == null) return true; // Implicit tables.
        }
        int restart = 0;
        for (int mcu = 0; mcu < mcuCount; mcu++) {
            if (mcu > 0 && restartInterval != 0 && mcu % restartInterval == 0) {
                bitsLeft = 0;
                if (marker() != 0xd0 + (restart++ & 7)) return false;
            }
            for (int i = 0; i < components; i++) {
                for (int n = 0; n < repeats[i]; n++) {
                    int size = symbol(dc[i]);
                    if (size > 11) return false;
                    skipBits(size);
                    for (int k = 1; k < 64; ) {
                        int runSize = symbol(ac[i]);
                        if (runSize == 0) break; // End of block.
                        size = runSize & 15;
                        k += (runSize >>> 4) + 1; // Includes ZRL (16 zeros).
                        if (k > 64 || size > 10 || (size == 0 && runSize != 0xf0)) return false;
                        skipBits(size);
                    }
                }
            }
        }
        // Any missing entropy byte, including the tail before EOI, fails in bit().
        return true;
    }

    private int symbol(Huffman table) throws IOException {
        int code = 0, offset = table.start + 16;
        for (int i = 0; i < 16; i++) {
            code = (code << 1) | bit();
            int count = table.data[table.start + i] & 255;
            if (code < count) return table.data[offset + code] & 255;
            code -= count;
            offset += count;
        }
        throw new InvalidScan();
    }

    private void skipBits(int n) throws IOException {
        for (int i = 0; i < n; i++) bit();
    }

    private int bit() throws IOException {
        if (bitsLeft == 0) {
            currentByte = input.readUnsignedByte();
            // 0xff inside entropy data must be escaped. A marker here means
            // the current block was cut short, even if the marker is EOI.
            if (currentByte == 0xff && input.readUnsignedByte() != 0) throw new InvalidScan();
            bitsLeft = 8;
        }
        return (currentByte >>> --bitsLeft) & 1;
    }

    private int marker() throws IOException {
        if (input.readUnsignedByte() != 0xff) throw new InvalidScan();
        int value;
        do { value = input.readUnsignedByte(); } while (value == 0xff);
        return value;
    }

    private static int word(byte[] data, int p) {
        return ((data[p] & 255) << 8) | (data[p + 1] & 255);
    }

    private static final class Huffman {
        final byte[] data;
        final int start, symbolCount;

        Huffman(byte[] data, int start) throws InvalidScan {
            this.data = data;
            this.start = start;
            int count = 0;
            for (int i = 0; i < 16; i++) count += data[start + i] & 255;
            if (count > 256 || start + 16 + count > data.length) throw new InvalidScan();
            symbolCount = count;
        }
    }

    private static final class InvalidScan extends IOException { }
}
