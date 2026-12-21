// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class QrCodeEncoderTest {
    private static final int[] FORMAT_M = {0x5412, 0x5125, 0x5e7c, 0x5b4b,
            0x45f9, 0x40ce, 0x4f97, 0x4aa0};
    private static final int[] DATA = {16, 28, 44, 64, 86, 108};
    private static final int[] TOTAL = {26, 44, 70, 100, 134, 172};
    private static final int[] BLOCKS = {1, 1, 1, 2, 2, 4};

    public static void main(String[] args) throws IOException {
        String url = "http://192.168.1.23:8765";
        String play = "http://192.168.255.255:8775/play";
        String[] texts = {"HELLO WORLD", url, play, "手机扫码当手柄", ""};
        int[] versions = {1, 2, 3, 2, 1};
        for (int i = 0; i < texts.length; i++) {
            boolean[][] matrix = QrCodeEncoder.encode(texts[i]);
            check(matrix.length == 17 + 4 * versions[i], "Wrong version");
            check(decode(matrix).equals(texts[i]), "Round-trip failed for " + texts[i]);
            if (args.length == 1) writePgm(matrix, Paths.get(args[0], "qr-" + i + ".pgm"));
        }
        boolean[][] hello = QrCodeEncoder.encode(texts[0]);
        byte[] expected = {0x40, (byte) 0xb4, (byte) 0x84, 0x54, (byte) 0xc4, (byte) 0xc4,
            (byte) 0xf2, 0x05, 0x74, (byte) 0xf5, 0x24, (byte) 0xc4, 0x40, (byte) 0xec, 0x11, (byte) 0xec};
        check(Arrays.equals(expected, Arrays.copyOf(readCodewords(hello), expected.length)),
                "HELLO WORLD byte-mode vector");
        for (int i = 0; i < DATA.length; i++) {
            String max = new String(new char[DATA[i] - 2]).replace('\0', 'x');
            boolean[][] matrix = QrCodeEncoder.encode(max);
            check(matrix.length == 21 + 4 * i && decode(matrix).equals(max), "Capacity boundary " + (i + 1));
        }
        try {
            QrCodeEncoder.encode(new String(new char[107]));
            throw new AssertionError("Oversized input accepted");
        } catch (IllegalArgumentException expectedFailure) {
            System.out.println("QR format, byte-mode vector, RS syndromes and round trips passed (versions 1–6)");
        }
    }

    private static byte[] readCodewords(boolean[][] matrix) {
        int n = matrix.length;
        int version = (n - 17) / 4;
        int primary = 0, secondary = 0;
        for (int i = 0; i < 15; i++) {
            boolean main;
            if (i <= 5) main = matrix[i][8];
            else if (i <= 7) main = matrix[i + 1][8];
            else if (i == 8) main = matrix[8][7];
            else main = matrix[8][14 - i];
            if (main) primary |= 1 << i;
            boolean other = i < 8 ? matrix[8][n - 1 - i] : matrix[n - 15 + i][8];
            if (other) secondary |= 1 << i;
        }
        int mask = -1;
        for (int i = 0; i < FORMAT_M.length; i++) if (primary == FORMAT_M[i]) mask = i;
        check(mask >= 0 && primary == secondary, "Format information mismatch");
        check(matrix[n - 8][8], "Fixed dark module");
        for (int i = 8; i < n - 8; i++) {
            check(matrix[6][i] == (i % 2 == 0) && matrix[i][6] == (i % 2 == 0), "Timing");
        }
        checkFinder(matrix, 0, 0);
        checkFinder(matrix, n - 7, 0);
        checkFinder(matrix, 0, n - 7);
        if (version > 1) {
            for (int y = n - 9; y <= n - 5; y++) {
                for (int x = n - 9; x <= n - 5; x++) {
                    boolean expected = x == n - 9 || x == n - 5 || y == n - 9 || y == n - 5 ||
                            (x == n - 7 && y == n - 7);
                    check(matrix[y][x] == expected, "Alignment");
                }
            }
        }
        List<Integer> columns = new ArrayList<>();
        for (int x = n - 1; x >= 0; x--) if (x != 6) columns.add(x);
        byte[] codewords = new byte[TOTAL[version - 1]];
        int bits = 0;
        for (int i = 0; i < columns.size(); i += 2) {
            for (int j = 0; j < n; j++) {
                int y = i % 4 == 0 ? n - 1 - j : j;
                for (int x : columns.subList(i, i + 2)) {
                    if (isReserved(n, x, y)) continue;
                    boolean bit = matrix[y][x] ^ unmask(mask, x, y);
                    if (bits < codewords.length * 8) {
                        if (bit) codewords[bits / 8] |= 128 >>> (bits % 8);
                    } else {
                        check(!bit, "Nonzero remainder bit");
                    }
                    bits++;
                }
            }
        }
        check(bits - codewords.length * 8 == (version == 1 ? 0 : 7), "Remainder bit count");
        return codewords;
    }

    private static boolean isReserved(int size, int x, int y) {
        return (x <= 8 && y <= 8) || (x >= size - 8 && y <= 8) ||
                (x <= 8 && y >= size - 8) || x == 6 || y == 6 ||
                (size > 21 && x >= size - 9 && x <= size - 5 && y >= size - 9 && y <= size - 5);
    }

    private static boolean unmask(int mask, int x, int y) {
        int product = x * y;
        int[] values = {(x + y) & 1, y & 1, x % 3, (x + y) % 3,
                (y / 2 + x / 3) & 1, (product & 1) + product % 3,
                (product + product % 3) & 1, (x + y + product % 3) & 1};
        return values[mask] == 0;
    }

    private static void checkFinder(boolean[][] matrix, int left, int top) {
        for (int y = -1; y <= 7; y++) {
            for (int x = -1; x <= 7; x++) {
                int col = left + x, row = top + y;
                if (row < 0 || col < 0 || row >= matrix.length || col >= matrix.length) continue;
                boolean expected = x >= 0 && x < 7 && y >= 0 && y < 7 &&
                        (x == 0 || x == 6 || y == 0 || y == 6 || (x >= 2 && x <= 4 && y >= 2 && y <= 4));
                check(matrix[row][col] == expected, "Finder and separator");
            }
        }
    }

    private static String decode(boolean[][] matrix) {
        byte[] words = readCodewords(matrix);
        int version = (matrix.length - 21) / 4;
        int blockCount = BLOCKS[version], dataLength = DATA[version];
        byte[] message = new byte[dataLength];
        for (int block = 0; block < blockCount; block++) {
            verifySyndromes(words, block, blockCount, (words.length - dataLength) / blockCount);
            for (int i = 0; i < dataLength / blockCount; i++) {
                message[block * (dataLength / blockCount) + i] = words[block + i * blockCount];
            }
        }
        Reader stream = new Reader(message);
        int mode = stream.read(4);
        if (mode == 7) {
            check(stream.read(8) == 26, "UTF-8 ECI");
            mode = stream.read(4);
        }
        check(mode == 4, "Byte mode");
        byte[] payload = new byte[stream.read(8)];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) stream.read(8);
        check(stream.read(4) == 0, "Terminator");
        while (stream.offset % 8 != 0) check(stream.read(1) == 0, "Alignment padding");
        for (int pad = 236; stream.offset < message.length * 8; pad = 253 - pad) {
            check(stream.read(8) == pad, "Data padding");
        }
        return new String(payload, StandardCharsets.UTF_8);
    }

    // A valid RS block evaluates to zero at each generator root.
    private static void verifySyndromes(byte[] words, int block, int stride, int parity) {
        int[] exp = new int[255], log = new int[256];
        for (int i = 0, value = 1; i < 255; i++) {
            exp[i] = value;
            log[value] = i;
            value *= 2;
            if (value > 255) value ^= 285;
        }
        for (int root = 0; root < parity; root++) {
            int sum = 0;
            for (int i = block; i < words.length; i += stride) {
                sum = (sum == 0 ? 0 : exp[(log[sum] + root) % 255]) ^ (words[i] & 255);
            }
            check(sum == 0, "Reed–Solomon syndrome " + root);
        }
    }

    private static final class Reader {
        final byte[] data;
        int offset;
        Reader(byte[] data) { this.data = data; }
        int read(int bits) {
            int value = 0;
            for (int i = 0; i < bits; i++, offset++) {
                value = (value << 1) | ((data[offset / 8] >>> (7 - offset % 8)) & 1);
            }
            return value;
        }
    }

    private static void writePgm(boolean[][] matrix, Path file) throws IOException {
        int scale = 8, width = (matrix.length + 8) * scale;
        byte[] header = ("P5\n" + width + " " + width + "\n255\n").getBytes(StandardCharsets.US_ASCII);
        byte[] image = Arrays.copyOf(header, header.length + width * width);
        Arrays.fill(image, header.length, image.length, (byte) 255);
        for (int y = 0; y < matrix.length; y++) {
            for (int x = 0; x < matrix.length; x++) {
                if (!matrix[y][x]) continue;
                for (int i = 0; i < scale; i++) {
                    int start = header.length + ((y + 4) * scale + i) * width + (x + 4) * scale;
                    Arrays.fill(image, start, start + scale, (byte) 0);
                }
            }
        }
        Files.write(file, image);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
