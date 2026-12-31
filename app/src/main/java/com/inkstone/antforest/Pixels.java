package com.inkstone.antforest;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Rect;

import java.util.ArrayList;
import java.util.List;

/** 像素/颜色工具：按颜色找按钮、判断按钮状态。 */
public final class Pixels {

    private Pixels() {
    }

    /** 在区域里按 HSV 条件找出所有连通块，按面积从大到小返回其外接矩形。 */
    public static List<Rect> blobs(Bitmap bmp, Rect area,
                                   float hueMin, float hueMax,
                                   float satMin, float satMax, float valMin,
                                   int minAreaPx, int step) {
        List<Rect> out = new ArrayList<>();
        if (bmp == null) {
            return out;
        }
        int x0 = Math.max(0, area.left);
        int y0 = Math.max(0, area.top);
        int x1 = Math.min(bmp.getWidth(), area.right);
        int y1 = Math.min(bmp.getHeight(), area.bottom);
        if (x1 <= x0 || y1 <= y0) {
            return out;
        }
        int st = Math.max(1, step);
        int sw = (x1 - x0) / st;
        int sh = (y1 - y0) / st;
        if (sw <= 2 || sh <= 2) {
            return out;
        }
        boolean[] mask = new boolean[sw * sh];
        float[] hsv = new float[3];
        for (int j = 0; j < sh; j++) {
            for (int i = 0; i < sw; i++) {
                int c = bmp.getPixel(x0 + i * st, y0 + j * st);
                Color.colorToHSV(c, hsv);
                if (hsv[0] >= hueMin && hsv[0] <= hueMax
                        && hsv[1] >= satMin && hsv[1] <= satMax && hsv[2] >= valMin) {
                    mask[j * sw + i] = true;
                }
            }
        }
        int minCells = Math.max(4, minAreaPx / (st * st));
        boolean[] seen = new boolean[mask.length];
        int[] queue = new int[mask.length];
        for (int i = 0; i < mask.length; i++) {
            if (!mask[i] || seen[i]) {
                continue;
            }
            int head = 0;
            int tail = 1;
            queue[0] = i;
            seen[i] = true;
            int count = 0;
            int minX = Integer.MAX_VALUE, maxX = -1, minY = Integer.MAX_VALUE, maxY = -1;
            while (head < tail) {
                int idx = queue[head++];
                int y = idx / sw;
                int x = idx - y * sw;
                count++;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                if (x > 0 && mask[idx - 1] && !seen[idx - 1]) { seen[idx - 1] = true; queue[tail++] = idx - 1; }
                if (x + 1 < sw && mask[idx + 1] && !seen[idx + 1]) { seen[idx + 1] = true; queue[tail++] = idx + 1; }
                if (y > 0 && mask[idx - sw] && !seen[idx - sw]) { seen[idx - sw] = true; queue[tail++] = idx - sw; }
                if (y + 1 < sh && mask[idx + sw] && !seen[idx + sw]) { seen[idx + sw] = true; queue[tail++] = idx + sw; }
            }
            if (count >= minCells) {
                out.add(new Rect(x0 + minX * st, y0 + minY * st,
                        x0 + (maxX + 1) * st, y0 + (maxY + 1) * st));
            }
        }
        out.sort((a, b) -> Integer.compare(b.width() * b.height(), a.width() * a.height()));
        return out;
    }

    /**
     * 两张截图的差异比例（0~1），只看纵向 topRatio~bottomRatio 这一段（默认取转盘主体区域）。
     * 用来判断"点皮肤标签后画面是否真的换了"——皮肤标签是画布画的，控件树里没有文字。
     */
    public static float diffRatio(Bitmap a, Bitmap b, int step, float topRatio, float bottomRatio) {
        if (a == null || b == null) {
            return 1f;
        }
        int w = Math.min(a.getWidth(), b.getWidth());
        int h = Math.min(a.getHeight(), b.getHeight());
        int y0 = (int) (h * topRatio);
        int y1 = (int) (h * bottomRatio);
        int st = Math.max(1, step);
        int differ = 0;
        int total = 0;
        for (int y = y0; y < y1; y += st) {
            for (int x = 0; x < w; x += st) {
                int p = a.getPixel(x, y);
                int q = b.getPixel(x, y);
                int dr = Math.abs(((p >> 16) & 0xFF) - ((q >> 16) & 0xFF));
                int dg = Math.abs(((p >> 8) & 0xFF) - ((q >> 8) & 0xFF));
                int db = Math.abs((p & 0xFF) - (q & 0xFF));
                total++;
                if (dr + dg + db > 60) {
                    differ++;
                }
            }
        }
        return total == 0 ? 0f : (float) differ / total;
    }

    /** 区域里某颜色的占比（0~1），用于判断按钮是否处于可点状态。 */
    public static float ratio(Bitmap bmp, Rect rect,
                              float hueMin, float hueMax, float satMin, float valMin) {
        if (bmp == null) {
            return 0f;
        }
        int left = Math.max(0, rect.left);
        int top = Math.max(0, rect.top);
        int right = Math.min(bmp.getWidth(), rect.right);
        int bottom = Math.min(bmp.getHeight(), rect.bottom);
        if (right <= left || bottom <= top) {
            return 0f;
        }
        int hit = 0;
        int total = 0;
        float[] hsv = new float[3];
        for (int y = top; y < bottom; y += 2) {
            for (int x = left; x < right; x += 2) {
                Color.colorToHSV(bmp.getPixel(x, y), hsv);
                total++;
                if (hsv[0] >= hueMin && hsv[0] <= hueMax
                        && hsv[1] >= satMin && hsv[2] >= valMin) {
                    hit++;
                }
            }
        }
        return total == 0 ? 0f : (float) hit / total;
    }

    /** 橙色「找能量」药丸中心；找不到返回 null。 */
    public static Point findEnergyButton(Bitmap bmp, int w, int h) {
        Rect area = new Rect((int) (w * 0.55), (int) (h * 0.58), w, (int) (h * 0.76));
        List<Rect> found = blobs(bmp, area, 12f, 42f, 0.55f, 1.0f, 0.65f, 6000, 3);
        if (found.isEmpty()) {
            return null;
        }
        Rect r = found.get(0);
        if (r.width() < r.height() * 2) {
            return null;
        }
        return new Point(r.centerX(), r.centerY());
    }

    /** 亮黄色「一键收」按钮中心；不存在（已收完）返回 null。 */
    public static Point findOneKeyButton(Bitmap bmp, int w, int h) {
        Rect area = new Rect((int) (w * 0.20), (int) (h * 0.52), (int) (w * 0.80), (int) (h * 0.66));
        List<Rect> found = blobs(bmp, area, 36f, 62f, 0.55f, 1.0f, 0.85f, 6000, 3);
        if (found.isEmpty()) {
            return null;
        }
        Rect r = found.get(0);
        if (r.width() < r.height() * 1.6) {
            return null;
        }
        return new Point(r.centerX(), r.centerY());
    }

    /** 底部左侧第三个白色圆钮（领奖励）中心；找不到返回 null。 */
    public static Point findRewardIcon(Bitmap bmp, int w, int h) {
        Rect area = new Rect(0, (int) (h * 0.60), (int) (w * 0.55), (int) (h * 0.75));
        List<Rect> circles = blobs(bmp, area, 0f, 360f, 0f, 0.22f, 0.85f, 1500, 2);
        if (circles.size() < 3) {
            return null;
        }
        List<Rect> row = new ArrayList<>();
        for (Rect r : circles) {
            if (r.width() > 60 && r.width() < 220 && r.height() > 60 && r.height() < 220) {
                row.add(r);
            }
        }
        if (row.size() < 3) {
            return null;
        }
        row.sort((a, b) -> Integer.compare(a.centerX(), b.centerX()));
        Rect target = row.get(2);
        return new Point(target.centerX(), target.centerY());
    }

    /**
     * 抽奖结果弹层（"恭喜抽中 10g 能量" + 一颗占满屏幕中央的大能量球）是否盖在页面上。
     * 实测：弹层出现时中央区域亮黄绿占比 ≈0.43，正常抽奖页只有 ≈0.07。
     */
    public static boolean isDrawRewardOverlay(Bitmap bmp, int w, int h) {
        if (bmp == null) {
            return false;
        }
        int x0 = (int) (w * 0.22);
        int x1 = (int) (w * 0.78);
        int y0 = (int) (h * 0.34);
        int y1 = (int) (h * 0.64);
        int hit = 0;
        int tot = 0;
        float[] hsv = new float[3];
        for (int y = y0; y < y1; y += 4) {
            for (int x = x0; x < x1; x += 4) {
                Color.colorToHSV(bmp.getPixel(x, y), hsv);
                tot++;
                if (hsv[0] >= 60f && hsv[0] <= 115f && hsv[1] > 0.60f && hsv[2] > 0.75f) {
                    hit++;
                }
            }
        }
        return tot > 0 && (float) hit / tot > 0.25f;
    }

    /**
     * 活动插屏 / 大弹层（半透明黑色蒙层盖住整个页面）是否出现。
     * 实测（2026-12-31）：蚂蚁森林里点某些「立即领取」会弹出画布渲染的「森林寻宝 赶紧点击抽奖吧」插屏，
     * 整屏明显变暗（暗像素占比 ≈0.51），而首页/奖励面板/抽奖页都只有 0.01~0.04。
     * 插屏的关闭 X 不在控件树里（画布画的），只能靠画面识别 + 固定坐标点击。
     */
    public static boolean isDarkOverlay(Bitmap bmp) {
        if (bmp == null) {
            return false;
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int x0 = (int) (w * 0.04);
        int x1 = (int) (w * 0.96);
        int y0 = (int) (h * 0.15);
        int y1 = (int) (h * 0.92);
        int dark = 0;
        int tot = 0;
        for (int y = y0; y < y1; y += 12) {
            for (int x = x0; x < x1; x += 12) {
                int c = bmp.getPixel(x, y);
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int mx = Math.max(r, Math.max(g, b));
                tot++;
                if (mx < 95) {
                    dark++;
                }
            }
        }
        return tot > 0 && dark * 100 / tot > 28;
    }

    /**
     * 画面指纹：在抽奖页主体区域（纵向 14%~64%）取 10x16 网格采样，
     * 用来判断"点皮肤标签后画面是否真的换了"。
     */
    public static int[] signature(Bitmap bmp) {
        if (bmp == null) {
            return new int[0];
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] out = new int[10 * 16];
        int k = 0;
        for (int gy = 0; gy < 16; gy++) {
            int y = (int) (h * (0.14 + 0.50 * (gy + 0.5) / 16));
            for (int gx = 0; gx < 10; gx++) {
                int x = (int) (w * (0.05 + 0.90 * (gx + 0.5) / 10));
                out[k++] = bmp.getPixel(Math.min(w - 1, x), Math.min(h - 1, y)) & 0xFFFFFF;
            }
        }
        return out;
    }

    /** 两个画面指纹的平均通道差（0~1）。同皮肤 ≈0.01~0.03，不同皮肤 ≈0.22。 */
    public static float signatureDiff(int[] a, int[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) {
            return 1f;
        }
        long sum = 0;
        for (int i = 0; i < a.length; i++) {
            int p = a[i];
            int q = b[i];
            sum += Math.abs(((p >> 16) & 0xFF) - ((q >> 16) & 0xFF))
                    + Math.abs(((p >> 8) & 0xFF) - ((q >> 8) & 0xFF))
                    + Math.abs((p & 0xFF) - (q & 0xFF));
        }
        return sum / (float) (a.length * 3 * 255);
    }

    /**
     * 抽奖页（森林首页「1t」挂件进去的那页）下半部的大黄按钮中心；没有则返回 null。
     *
     * 实测两处都一样：底部任务面板里的「去抽奖」bbox 约 (285,1600)-(795,1760)（宽 510、高 160、宽高比 3.2），
     * 主页面上的「立即抽奖」比它更扁一点。这里只要求"亮黄、够宽、够扁"，两者都能命中。
     */
    public static Point findBigYellowButton(Bitmap bmp, int w, int h) {
        Rect area = new Rect((int) (w * 0.10), (int) (h * 0.55), (int) (w * 0.90), (int) (h * 0.82));
        List<Rect> found = blobs(bmp, area, 40f, 62f, 0.60f, 1.0f, 0.85f, 15000, 3);
        for (Rect r : found) {
            float aspect = r.height() == 0 ? 0 : (float) r.width() / r.height();
            if (r.width() > w * 0.25 && r.width() < w * 0.90
                    && r.height() > h * 0.03 && r.height() < h * 0.12
                    && aspect > 2.2f) {
                return new Point(r.centerX(), r.centerY());
            }
        }
        return null;
    }
}
