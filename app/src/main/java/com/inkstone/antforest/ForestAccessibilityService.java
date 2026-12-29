package com.inkstone.antforest;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 无障碍服务：负责截图、注入手势、遍历控件树。
 * 所有自动化动作都通过这里落地，方便统一限速与打日志。
 */
public class ForestAccessibilityService extends AccessibilityService {

    private static volatile ForestAccessibilityService instance;

    public static ForestAccessibilityService get() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Logs.i("无障碍服务已连接");
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        instance = null;
        Logs.i("无障碍服务已断开");
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 不需要事件流，靠截图与主动遍历
    }

    @Override
    public void onInterrupt() {
    }

    // ---------------------------------------------------------------- 手势

    public boolean tap(int x, int y) {
        if (x < 0 || y < 0) {
            return false;
        }
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, 45);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        try {
            return dispatchGesture(gesture, null, null);
        } catch (Throwable t) {
            Logs.i("tap 失败: " + t);
            return false;
        }
    }

    public boolean swipe(int x1, int y1, int x2, int y2, long durationMs) {
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, durationMs);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        try {
            return dispatchGesture(gesture, null, null);
        } catch (Throwable t) {
            Logs.i("swipe 失败: " + t);
            return false;
        }
    }

    // ---------------------------------------------------------------- 截图

    public Bitmap screenshot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Logs.i("系统版本低于 Android 11，无法使用无障碍截图");
            return null;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Bitmap> ref = new AtomicReference<>();
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(),
                    new TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(ScreenshotResult result) {
                            HardwareBuffer buffer = result.getHardwareBuffer();
                            try {
                                Bitmap hw = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                                if (hw != null) {
                                    ref.set(hw.copy(Bitmap.Config.ARGB_8888, false));
                                }
                            } catch (Throwable t) {
                                Logs.i("截图转换失败: " + t);
                            } finally {
                                if (buffer != null) {
                                    buffer.close();
                                }
                                latch.countDown();
                            }
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            Logs.i("截图失败 errorCode=" + errorCode);
                            latch.countDown();
                        }
                    });
        } catch (Throwable t) {
            Logs.i("takeScreenshot 异常: " + t);
            return null;
        }
        try {
            latch.await(4000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ref.get();
    }

    // ---------------------------------------------------------------- 控件树

    /** 收集所有窗口的根节点（含弹窗）。 */
    public List<AccessibilityNodeInfo> roots() {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        try {
            AccessibilityNodeInfo active = getRootInActiveWindow();
            if (active != null) {
                out.add(active);
            }
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r != null) {
                        out.add(r);
                    }
                }
            }
        } catch (Throwable t) {
            Logs.i("读取窗口失败: " + t);
        }
        return out;
    }

    /** 深度优先遍历，收集所有带文本/描述的节点。 */
    public List<AccessibilityNodeInfo> textNodes() {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        for (AccessibilityNodeInfo root : roots()) {
            dfs(root, out, 0);
        }
        return out;
    }

    private void dfs(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> out, int depth) {
        if (node == null || depth > 40) {
            return;
        }
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        if ((text != null && text.length() > 0) || (desc != null && desc.length() > 0)) {
            out.add(node);
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            try {
                dfs(node.getChild(i), out, depth + 1);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String label(AccessibilityNodeInfo node) {
        CharSequence t = node.getText();
        CharSequence d = node.getContentDescription();
        String s = (t == null ? "" : t.toString()) + " " + (d == null ? "" : d.toString());
        return s.trim();
    }

    /** 按关键字找可点击节点（含向上找可点击父节点）。 */
    public List<AccessibilityNodeInfo> findClickable(String... keywords) {
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        for (AccessibilityNodeInfo node : textNodes()) {
            String s = label(node);
            if (s.isEmpty()) {
                continue;
            }
            for (String kw : keywords) {
                if (s.contains(kw)) {
                    AccessibilityNodeInfo clickable = clickableSelfOrAncestor(node);
                    if (clickable != null) {
                        found.add(clickable);
                    }
                    break;
                }
            }
        }
        return found;
    }

    public AccessibilityNodeInfo clickableSelfOrAncestor(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i < 6 && cur != null; i++) {
            if (cur.isClickable()) {
                return cur;
            }
            cur = cur.getParent();
        }
        // 不可点击但有有效坐标：返回自身，调用方用坐标点击
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        return r.width() > 0 && r.height() > 0 ? node : null;
    }

    /** 点击节点：优先 ACTION_CLICK，失败则按坐标手势点击。 */
    public boolean click(AccessibilityNodeInfo node) {
        if (node == null) {
            return false;
        }
        if (node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true;
        }
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.width() <= 0 || r.height() <= 0) {
            return false;
        }
        return tap(r.centerX(), r.centerY());
    }

    /** 找到并点击第一个匹配关键字的节点。 */
    public boolean clickFirst(String... keywords) {
        List<AccessibilityNodeInfo> list = findClickable(keywords);
        if (list.isEmpty()) {
            return false;
        }
        AccessibilityNodeInfo node = list.get(0);
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        boolean ok = click(node);
        Logs.i("点击「" + label(node) + "」" + (ok ? "成功" : "失败") + " @ " + r.centerX() + "," + r.centerY());
        return ok;
    }

    /** 把当前界面控件树导出到应用私有目录 tree.txt（可用 adb run-as 拉取）。 */
    public String dumpTree() {
        StringBuilder sb = new StringBuilder();
        sb.append("screen=").append(getResources().getDisplayMetrics().widthPixels)
                .append("x").append(getResources().getDisplayMetrics().heightPixels).append('\n');
        for (AccessibilityNodeInfo root : roots()) {
            dumpNode(root, sb, 0);
        }
        String content = sb.toString();
        try {
            File f = new File(getFilesDir(), "tree.txt");
            FileOutputStream fos = new FileOutputStream(f);
            OutputStreamWriter w = new OutputStreamWriter(fos, StandardCharsets.UTF_8);
            w.write(content);
            w.close();
            Logs.i("控件树已写入 " + f.getAbsolutePath() + " (" + content.length() + " 字符)");
        } catch (Throwable t) {
            Logs.i("写 tree.txt 失败: " + t);
        }
        return content;
    }

    private void dumpNode(AccessibilityNodeInfo node, StringBuilder sb, int depth) {
        if (node == null || depth > 60) {
            return;
        }
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        String id = node.getViewIdResourceName();
        CharSequence t = node.getText();
        CharSequence d = node.getContentDescription();
        if ((t != null && t.length() > 0) || (d != null && d.length() > 0) || node.isClickable()) {
            for (int i = 0; i < depth; i++) {
                sb.append("  ");
            }
            sb.append(node.getClassName()).append(' ');
            sb.append('[').append(r.left).append(',').append(r.top).append("][")
                    .append(r.right).append(',').append(r.bottom).append("] ");
            if (node.isClickable()) sb.append("clickable ");
            if (t != null && t.length() > 0) sb.append("text=\"").append(t).append("\" ");
            if (d != null && d.length() > 0) sb.append("desc=\"").append(d).append("\" ");
            if (id != null) sb.append("id=").append(id);
            sb.append('\n');
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            try {
                dumpNode(node.getChild(i), sb, depth + 1);
            } catch (Throwable ignored) {
            }
        }
    }
}
