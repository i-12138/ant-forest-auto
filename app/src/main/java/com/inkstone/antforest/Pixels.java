package com.inkstone.antforest;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;

/** 像素/颜色小工具，用于判断按钮状态。 */
public final class Pixels {

    private Pixels() {
    }

    /** 在 bitmap 的 rect 内统计满足 HSV 条件的像素占比。 */
    public static float ratio(Bitmap bmp, Rect rect, float hueMin, float hueMax,
                              float satMin, float valMin) {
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
                int c = bmp.getPixel(x, y);
                Color.colorToHSV(c, hsv);
                total++;
                if (hsv[0] >= hueMin && hsv[0] <= hueMax && hsv[1] >= satMin && hsv[2] >= valMin) {
                    hit++;
                }
            }
        }
        return total == 0 ? 0f : (float) hit / total;
    }

    /** 「一键收」按钮是否处于可点的亮黄色状态。 */
    public static boolean isOneKeyCollectActive(Bitmap bmp, int cx, int cy, float scale) {
        int halfW = (int) (110 * scale);
        int halfH = (int) (28 * scale);
        Rect r = new Rect(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
        return ratio(bmp, r, 36f, 62f, 0.55f, 0.85f) > 0.35f;
    }

    /** 「找能量」药丸是否在（橙色）。 */
    public static boolean isFindEnergyPresent(Bitmap bmp, int cx, int cy, float scale) {
        int halfW = (int) (100 * scale);
        int halfH = (int) (30 * scale);
        Rect r = new Rect(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
        return ratio(bmp, r, 12f, 40f, 0.60f, 0.70f) > 0.25f;
    }
}
