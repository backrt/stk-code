// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** ISO/IEC 18004 Model 2, byte mode, versions 1–6, error correction level M. */
public final class QrCodeEncoder {
    private static final int[] DATA_CODEWORDS = {16, 28, 44, 64, 86, 108};
    private static final int[] BLOCKS = {1, 1, 1, 2, 2, 4};
    private static final int[] EC_CODEWORDS = {10, 16, 26, 18, 24, 16};

    private QrCodeEncoder() {}

    /** Returns rows from top to bottom. Draw it with a four-module quiet zone. */
    public static boolean[][] encode(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        boolean eci = !StandardCharsets.US_ASCII.newEncoder().canEncode(text);
        int version = 1;
        long required = (eci ? 12 : 0) + 12 + 8L * bytes.length;
        while (version <= DATA_CODEWORDS.length && required > DATA_CODEWORDS[version - 1] * 8) {
            version++;
        }
        if (version > DATA_CODEWORDS.length) throw new IllegalArgumentException("QR content too long");

        Bits bits = new Bits(DATA_CODEWORDS[version - 1]);
        if (eci) {
            bits.append(7, 4);
            bits.append(26, 8); // ECI assignment for UTF-8
        }
        bits.append(4, 4);
        bits.append(bytes.length, 8);
        for (byte value : bytes) bits.append(value & 255, 8);
        bits.append(0, Math.min(4, bits.data.length * 8 - bits.length));
        bits.append(0, (8 - bits.length % 8) % 8);
        for (int pad = 0xec; bits.length < bits.data.length * 8; pad ^= 0xfd) {
            bits.append(pad, 8);
        }

        byte[] codewords = interleave(bits.data, BLOCKS[version - 1], EC_CODEWORDS[version - 1]);
        Symbol symbol = new Symbol(version);
        symbol.place(codewords);
        boolean[][] best = null;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            symbol.applyMask(mask);
            symbol.format(mask);
            int penalty = symbol.penalty();
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                best = new boolean[symbol.size][];
                for (int y = 0; y < symbol.size; y++) best[y] = symbol.modules[y].clone();
            }
            symbol.applyMask(mask);
        }
        return best;
    }

    private static final class Bits {
        final byte[] data;
        int length;

        Bits(int capacity) { data = new byte[capacity]; }

        void append(int value, int width) {
            for (int i = width - 1; i >= 0; i--, length++) {
                data[length / 8] |= ((value >>> i) & 1) << (7 - length % 8);
            }
        }
    }

    private static byte[] interleave(byte[] data, int blocks, int ecCount) {
        // Versions 1–6 at level M have equal-length blocks.
        int dataCount = data.length / blocks;
        byte[] result = new byte[data.length + blocks * ecCount];
        int[] generator = new int[ecCount];
        generator[ecCount - 1] = 1;
        for (int root = 1, i = 0; i < ecCount; i++, root = multiply(root, 2)) {
            for (int j = 0; j < ecCount; j++) {
                generator[j] = multiply(generator[j], root);
                if (j + 1 < ecCount) generator[j] ^= generator[j + 1];
            }
        }
        for (int block = 0; block < blocks; block++) {
            int[] remainder = new int[ecCount];
            for (int i = 0; i < dataCount; i++) {
                byte value = data[block * dataCount + i];
                result[i * blocks + block] = value;
                int factor = (value & 255) ^ remainder[0];
                System.arraycopy(remainder, 1, remainder, 0, ecCount - 1);
                remainder[ecCount - 1] = 0;
                for (int j = 0; j < ecCount; j++) remainder[j] ^= multiply(generator[j], factor);
            }
            for (int i = 0; i < ecCount; i++) result[data.length + i * blocks + block] = (byte) remainder[i];
        }
        return result;
    }

    private static int multiply(int a, int b) {
        int result = 0;
        while (b != 0) {
            if ((b & 1) != 0) result ^= a;
            a <<= 1;
            if ((a & 256) != 0) a ^= 0x11d;
            b >>>= 1;
        }
        return result;
    }

    private static final class Symbol {
        final int size;
        final boolean[][] modules;
        final boolean[][] function;

        Symbol(int version) {
            size = 17 + 4 * version;
            modules = new boolean[size][size];
            function = new boolean[size][size];
            for (int i = 0; i < size; i++) {
                set(6, i, i % 2 == 0);
                set(i, 6, i % 2 == 0);
            }
            finder(3, 3);
            finder(size - 4, 3);
            finder(3, size - 4);
            if (version > 1) {
                int center = size - 7;
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        set(center + dx, center + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
                    }
                }
            }
            format(0); // Reserve the format modules before placing data.
        }

        private void set(int x, int y, boolean dark) {
            modules[y][x] = dark;
            function[y][x] = true;
        }

        private void finder(int x, int y) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dx = -4; dx <= 4; dx++) {
                    int px = x + dx, py = y + dy;
                    if (px < 0 || px >= size || py < 0 || py >= size) continue;
                    int distance = Math.max(Math.abs(dx), Math.abs(dy));
                    set(px, py, distance != 2 && distance != 4);
                }
            }
        }

        void format(int mask) {
            // Level M is 00. BCH(15,5) with generator 0x537 and format mask 0x5412.
            int remainder = mask << 10;
            for (int bit = 14; bit >= 10; bit--) {
                if (bit(remainder, bit)) remainder ^= 0x537 << (bit - 10);
            }
            int info = ((mask << 10) | remainder) ^ 0x5412;
            for (int i = 0; i <= 5; i++) set(8, i, bit(info, i));
            set(8, 7, bit(info, 6));
            set(8, 8, bit(info, 7));
            set(7, 8, bit(info, 8));
            for (int i = 9; i < 15; i++) set(14 - i, 8, bit(info, i));
            for (int i = 0; i < 8; i++) set(size - 1 - i, 8, bit(info, i));
            for (int i = 8; i < 15; i++) set(8, size - 15 + i, bit(info, i));
            set(8, size - 8, true);
        }

        void place(byte[] codewords) {
            int index = 0;
            for (int right = size - 1; right > 0; right -= 2) {
                if (right == 6) right--;
                boolean up = ((right + 1) & 2) == 0;
                for (int row = 0; row < size; row++) {
                    int y = up ? size - 1 - row : row;
                    for (int x = right; x >= right - 1; x--) {
                        if (function[y][x]) continue;
                        if (index < codewords.length * 8) {
                            modules[y][x] = bit(codewords[index / 8], 7 - index % 8);
                            index++;
                        }
                    }
                }
            }
            if (index != codewords.length * 8) throw new AssertionError("QR data placement");
        }

        void applyMask(int mask) {
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    if (!function[y][x] && masking(mask, x, y)) modules[y][x] = !modules[y][x];
                }
            }
        }

        private static boolean masking(int mask, int x, int y) {
            switch (mask) {
                case 0: return (x + y) % 2 == 0;
                case 1: return y % 2 == 0;
                case 2: return x % 3 == 0;
                case 3: return (x + y) % 3 == 0;
                case 4: return (y / 2 + x / 3) % 2 == 0;
                case 5: return x * y % 2 + x * y % 3 == 0;
                case 6: return (x * y % 2 + x * y % 3) % 2 == 0;
                case 7: return ((x + y) % 2 + x * y % 3) % 2 == 0;
                default: throw new IllegalArgumentException("QR mask");
            }
        }

        int penalty() {
            int score = 0, dark = 0;
            int[] runs = new int[size + 2];
            for (int y = 0; y < size; y++) {
                score += linePenalty(y, false, runs) + linePenalty(y, true, runs);
                for (int x = 0; x < size; x++) {
                    boolean value = modules[y][x];
                    if (value) dark++;
                    if (x > 0 && y > 0 && value == modules[y - 1][x] &&
                            value == modules[y][x - 1] && value == modules[y - 1][x - 1]) score += 3;
                }
            }
            return score + 10 * (Math.abs(dark * 20 - size * size * 10) / (size * size));
        }

        private int linePenalty(int line, boolean vertical, int[] runs) {
            Arrays.fill(runs, 0);
            boolean dark = false;
            int last = 0;
            for (int i = 0; i < size; i++) {
                boolean value = vertical ? modules[i][line] : modules[line][i];
                if (value != dark) {
                    last++;
                    dark = value;
                }
                runs[last]++;
            }
            int score = 0;
            for (int i = 0; i <= last; i++) if (runs[i] >= 5) score += runs[i] - 2;
            runs[0] += size;
            if (dark) last++;
            runs[last] += size;
            for (int i = 1; i + 5 <= last; i += 2) {
                int unit = runs[i];
                if (runs[i + 1] == unit && runs[i + 2] == 3 * unit &&
                        runs[i + 3] == unit && runs[i + 4] == unit) {
                    if (runs[i - 1] >= 4 * unit && runs[i + 5] >= unit) score += 40;
                    if (runs[i + 5] >= 4 * unit && runs[i - 1] >= unit) score += 40;
                }
            }
            return score;
        }
    }

    private static boolean bit(int word, int index) { return ((word >>> index) & 1) != 0; }
}
