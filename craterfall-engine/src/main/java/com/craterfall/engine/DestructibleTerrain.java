package com.craterfall.engine;

import com.craterfall.model.GameEnums.MapPreset;
import com.craterfall.model.WeaponSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

public class DestructibleTerrain {
    public static final byte CELL_AIR = 0;
    public static final byte CELL_TOPSOIL = 1;
    public static final byte CELL_ROCK = 2;
    public static final byte CELL_BEDROCK = 3;

    public final int width = WeaponSpec.WORLD_WIDTH;
    public final int height = WeaponSpec.WORLD_HEIGHT;
    public final byte[] cells;

    public DestructibleTerrain() {
        this.cells = new byte[width * height];
    }

    public static DestructibleTerrain generate(MapPreset preset, long seed) {
        DestructibleTerrain terrain = new DestructibleTerrain();
        terrain.generatePreset(preset, seed);
        return terrain;
    }

    private static final class Mulberry32 {
        private int state;

        Mulberry32(int seed) {
            this.state = seed;
        }

        double nextDouble() {
            state += 0x6D2B79F5;
            int t = state;
            t = (t ^ (t >>> 15)) * (t | 1);
            t ^= t + (t ^ (t >>> 7)) * (t | 61);
            long unsigned = (t ^ (t >>> 14)) & 0xFFFFFFFFL;
            return unsigned / 4294967296.0;
        }
    }

    public void generatePreset(MapPreset preset, long seed) {
        Mulberry32 rand = new Mulberry32((int) seed);
        double p1 = rand.nextDouble() * Math.PI * 2;
        double p2 = rand.nextDouble() * Math.PI * 2;
        double p3 = rand.nextDouble() * Math.PI * 2;

        Arrays.fill(cells, CELL_AIR);

        for (int x = 0; x < width; x++) {
            double nx = (double) x / width;
            double surfaceY = 220;

            if (preset == MapPreset.ALPINE_RIDGE) {
                double ridge = Math.sin(nx * Math.PI) * -75.0;
                double hills = Math.sin(nx * 7 + p1) * 26.0
                        + Math.sin(nx * 15 + p2) * 12.0
                        + Math.cos(nx * 29 + p3) * 5.0;
                surfaceY = 245.0 + ridge + hills;
            } else if (preset == MapPreset.CANYON_ARCH) {
                double canyon = Math.pow(Math.abs(nx - 0.5) * 2.0, 1.8) * -95.0;
                double noise = Math.sin(nx * 10 + p1) * 18.0 + Math.cos(nx * 22 + p2) * 7.0;
                surfaceY = 268.0 + canyon + noise;
            } else if (preset == MapPreset.TWIN_PEAKS) {
                double peakLeft = Math.exp(-Math.pow((nx - 0.28) / 0.14, 2)) * -105.0;
                double peakRight = Math.exp(-Math.pow((nx - 0.72) / 0.14, 2)) * -105.0;
                double noise = Math.sin(nx * 12 + p1) * 14.0 + Math.cos(nx * 26 + p2) * 6.0;
                surfaceY = 258.0 + peakLeft + peakRight + noise;
            } else if (preset == MapPreset.SUNKEN_FORTRESS) {
                double walls = 0;
                if ((nx > 0.18 && nx < 0.24) || (nx > 0.76 && nx < 0.82)) {
                    walls = -58.0;
                } else if (nx > 0.44 && nx < 0.56) {
                    walls = -44.0;
                }
                double base = Math.sin(nx * 8 + p1) * 12.0 + Math.cos(nx * 20 + p3) * 4.0;
                surfaceY = 248.0 + walls + base;
            }

            int clampedTop = Math.max(70, Math.min(height - 28, (int) Math.round(surfaceY)));
            for (int y = clampedTop; y < height; y++) {
                if (y >= height - 8) {
                    cells[y * width + x] = CELL_BEDROCK;
                } else if (y < clampedTop + 4) {
                    cells[y * width + x] = CELL_TOPSOIL;
                } else {
                    cells[y * width + x] = CELL_ROCK;
                }
            }
        }

        if (preset == MapPreset.CANYON_ARCH) {
            int centerX = (int) Math.floor(width * 0.5);
            for (int x = centerX - 65; x <= centerX + 65; x++) {
                double dx = (double) (x - centerX) / 65.0;
                int archTop = (int) Math.round(168.0 + dx * dx * 32.0);
                int archThickness = (int) Math.round(16.0 - dx * dx * 4.0);
                for (int y = archTop; y < archTop + archThickness; y++) {
                    if (y >= 0 && y < height - 8) {
                        cells[y * width + x] = y < archTop + 3 ? CELL_TOPSOIL : CELL_ROCK;
                    }
                }
            }
        }
    }

    public byte getCell(double x, double y) {
        int ix = (int) Math.floor(x);
        int iy = (int) Math.floor(y);
        if (ix < 0 || ix >= width) return CELL_AIR;
        if (iy < 0) return CELL_AIR;
        if (iy >= height) return CELL_BEDROCK;
        return cells[iy * width + ix];
    }

    public boolean isSolid(double x, double y) {
        return getCell(x, y) != CELL_AIR;
    }

    public int carveCrater(double cx, double cy, int radius) {
        int r = Math.max(1, radius);
        int rSq = r * r;
        int minX = Math.max(0, (int) Math.floor(cx - r));
        int maxX = Math.min(width - 1, (int) Math.ceil(cx + r));
        int minY = Math.max(0, (int) Math.floor(cy - r));
        int maxY = Math.min(height - 9, (int) Math.ceil(cy + r));

        int destroyed = 0;
        for (int y = minY; y <= maxY; y++) {
            double dy = y - cy;
            for (int x = minX; x <= maxX; x++) {
                double dx = x - cx;
                if (dx * dx + dy * dy <= rSq) {
                    int idx = y * width + x;
                    if (cells[idx] != CELL_AIR && cells[idx] != CELL_BEDROCK) {
                        cells[idx] = CELL_AIR;
                        destroyed++;
                    }
                }
            }
        }
        return destroyed;
    }

    public int findSurfaceY(double x) {
        int ix = Math.max(0, Math.min(width - 1, (int) Math.floor(x)));
        for (int y = 0; y < height; y++) {
            if (cells[y * width + ix] != CELL_AIR) {
                return y;
            }
        }
        return height - 8;
    }

    public String encodeRLE() {
        List<Integer> runs = new ArrayList<>();
        int len = cells.length;
        int i = 0;
        while (i < len) {
            int val = cells[i] & 3;
            int count = 1;
            while (i + count < len && (cells[i + count] & 3) == val && count < 16383) {
                count++;
            }
            runs.add((count << 2) | val);
            i += count;
        }

        byte[] bytes = new byte[runs.size() * 2];
        for (int r = 0; r < runs.size(); r++) {
            int packed = runs.get(r);
            bytes[r * 2] = (byte) (packed & 0xFF);
            bytes[r * 2 + 1] = (byte) ((packed >> 8) & 0xFF);
        }
        return Base64.getEncoder().encodeToString(bytes);
    }
}
