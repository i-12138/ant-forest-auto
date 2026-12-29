package com.inkstone.antforest;

import java.util.ArrayList;
import java.util.List;

/**
 * 能量球识别：纯 Java，输入 ARGB 像素，输出球心坐标。
 * 蚂蚁森林主场景是 Canvas 绘制，无障碍树里没有能量球节点，只能靠截图找色。
 */
public final class EnergyBallDetector {

    public static final class Ball {
        public final int x;
        public final int y;
        public final int radius;
        public final int area;

        Ball(int x, int y, int radius, int area) {
            this.x = x;
            this.y = y;
            this.radius = radius;
            this.area = area;
        }

        @Override
        public String toString() {
            return "(" + x + "," + y + " r=" + radius + " a=" + area + ")";
        }
    }

    /** 可调参数，便于按机型/主题微调。 */
    public static final class Params {
        public int sampleStep = 2;
        public float hueMin = 55f;
        public float hueMax = 175f;
        public float satMin = 0.28f;
        public float valMin = 0.35f;
        /** 只在这个纵向区间里找（0~1，避开状态栏和底部导航）。 */
        public float roiTop = 0.06f;
        public float roiBottom = 0.94f;
        /** 连通域面积下限（以原始像素计）。 */
        public int minArea = 60;
        public int maxArea = 60000;
        /** 长宽比允许范围。 */
        public float minAspect = 0.55f;
        public float maxAspect = 1.8f;
        /** 合并同心球（同一球被白色数字切开会形成多个连通域）。 */
        public int mergeDistance = 45;
    }

    private EnergyBallDetector() {
    }

    public static List<Ball> detect(int[] argb, int w, int h, Params p) {
        List<Ball> result = new ArrayList<>();
        if (argb == null || w <= 0 || h <= 0) {
            return result;
        }
        int step = Math.max(1, p.sampleStep);
        int sw = w / step;
        int sh = h / step;
        int top = (int) (sh * p.roiTop);
        int bottom = (int) (sh * p.roiBottom);

        boolean[] mask = new boolean[sw * sh];
        for (int sy = top; sy < bottom; sy++) {
            for (int sx = 0; sx < sw; sx++) {
                int c = argb[(sy * step) * w + (sx * step)];
                if (isBallColor(c, p)) {
                    mask[sy * sw + sx] = true;
                }
            }
        }

        int minArea = Math.max(6, p.minArea / (step * step));
        int maxArea = Math.max(minArea + 1, p.maxArea / (step * step));

        List<Ball> raw = new ArrayList<>();
        boolean[] seen = new boolean[mask.length];
        int[] queue = new int[mask.length];

        for (int i = 0; i < mask.length; i++) {
            if (!mask[i] || seen[i]) {
                continue;
            }
            queue[0] = i;
            int head = 0;
            int tail = 1;
            seen[i] = true;
            long sumX = 0;
            long sumY = 0;
            int count = 0;
            int minX = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int minY = Integer.MAX_VALUE;
            int maxY = Integer.MIN_VALUE;
            while (head < tail) {
                int idx = queue[head++];
                int y = idx / sw;
                int x = idx - y * sw;
                sumX += x;
                sumY += y;
                count++;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                // 4 邻域
                if (x > 0 && mask[idx - 1] && !seen[idx - 1]) { seen[idx - 1] = true; queue[tail++] = idx - 1; }
                if (x + 1 < sw && mask[idx + 1] && !seen[idx + 1]) { seen[idx + 1] = true; queue[tail++] = idx + 1; }
                if (y > 0 && mask[idx - sw] && !seen[idx - sw]) { seen[idx - sw] = true; queue[tail++] = idx - sw; }
                if (y + 1 < sh && mask[idx + sw] && !seen[idx + sw]) { seen[idx + sw] = true; queue[tail++] = idx + sw; }
            }
            if (count < minArea || count > maxArea) {
                continue;
            }
            int bw = maxX - minX + 1;
            int bh = maxY - minY + 1;
            float aspect = (float) bw / (float) bh;
            if (aspect < p.minAspect || aspect > p.maxAspect) {
                continue;
            }
            float fill = (float) count / (float) (bw * bh);
            if (fill < 0.30f) {
                continue;
            }
            int cx = (int) (sumX / count) * step;
            int cy = (int) (sumY / count) * step;
            int radius = (int) (Math.max(bw, bh) * step / 2f);
            raw.add(new Ball(cx, cy, radius, count * step * step));
        }

        // 合并彼此很近的碎片，保留面积大的
        raw.sort((a, b) -> Integer.compare(b.area, a.area));
        List<Ball> merged = new ArrayList<>();
        for (Ball b : raw) {
            boolean dup = false;
            for (Ball m : merged) {
                int dx = b.x - m.x;
                int dy = b.y - m.y;
                if (dx * dx + dy * dy < (long) p.mergeDistance * p.mergeDistance) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                merged.add(b);
            }
        }
        // 从上到下、从左到右
        merged.sort((a, b) -> a.y != b.y ? Integer.compare(a.y, b.y) : Integer.compare(a.x, b.x));
        result.addAll(merged);
        return result;
    }

    static boolean isBallColor(int color, Params p) {
        int a = (color >>> 24) & 0xFF;
        if (a < 200) {
            return false;
        }
        int r = (color >> 16) & 0xFF;
        int g = (color >> 8) & 0xFF;
        int b = color & 0xFF;

        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        float v = max / 255f;
        float s = max == 0 ? 0f : (float) (max - min) / (float) max;
        if (v < p.valMin || s < p.satMin) {
            return false;
        }
        float hue;
        int delta = max - min;
        if (delta == 0) {
            hue = 0f;
        } else if (max == r) {
            hue = 60f * (((g - b) / (float) delta) % 6f);
        } else if (max == g) {
            hue = 60f * (((b - r) / (float) delta) + 2f);
        } else {
            hue = 60f * (((r - g) / (float) delta) + 4f);
        }
        if (hue < 0) {
            hue += 360f;
        }
        return hue >= p.hueMin && hue <= p.hueMax;
    }
}
