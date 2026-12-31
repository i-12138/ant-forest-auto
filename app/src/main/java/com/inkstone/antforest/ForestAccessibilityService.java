package com.inkstone.antforest;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 无障碍服务：注入手势 + 遍历控件树 + 页面判断。
 * 截图不在这里做（Android 10 没有无障碍截图 API），见 ScreenCaptureService。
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

    public boolean back() {
        return performGlobalAction(GLOBAL_ACTION_BACK);
    }

    public boolean home() {
        return performGlobalAction(GLOBAL_ACTION_HOME);
    }

    /** 立即熄屏上锁（Android 9+）：用来验证"关闭免锁屏后是否要密码"。 */
    public boolean lockScreen() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                boolean ok = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
                Logs.i("立即锁屏：" + (ok ? "已发出锁屏指令" : "系统拒绝"));
                return ok;
            }
            Logs.i("立即锁屏：系统版本低于 Android 9，不支持该动作");
            return false;
        } catch (Throwable t) {
            Logs.i("立即锁屏失败: " + t);
            return false;
        }
    }

    // ---------------------------------------------------------------- 控件树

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

    public static String label(AccessibilityNodeInfo node) {
        CharSequence t = node.getText();
        CharSequence d = node.getContentDescription();
        String s = (t == null ? "" : t.toString()) + " " + (d == null ? "" : d.toString());
        return s.trim();
    }

    /** 当前前台包名（优先取活动窗口，取不到再在窗口列表里找最上层的应用窗口）。 */
    public String activePackage() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                String p = root.getPackageName().toString();
                if (!p.isEmpty()) {
                    return p;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) {
                for (AccessibilityWindowInfo w : ws) {
                    if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
                        continue;
                    }
                    if (!w.isActive()) {
                        continue;
                    }
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r != null && r.getPackageName() != null) {
                        return r.getPackageName().toString();
                    }
                }
                for (AccessibilityWindowInfo w : ws) {
                    if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
                        continue;
                    }
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r != null && r.getPackageName() != null) {
                        return r.getPackageName().toString();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 设备真实屏幕高度（像素），用于区分顶栏与内容区。 */
    public int screenHeight() {
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        try {
            android.view.WindowManager wm =
                    (android.view.WindowManager) getSystemService(android.content.Context.WINDOW_SERVICE);
            if (wm != null) {
                wm.getDefaultDisplay().getRealMetrics(dm);
                return dm.heightPixels;
            }
        } catch (Throwable ignored) {
        }
        return getResources().getDisplayMetrics().heightPixels;
    }

    /**
     * 通过系统「最近任务」把目标应用切回前台。
     *
     * 为什么必须这样：Android 10 起后台应用不能 startActivity（实测 EMUI 日志
     * areBackgroundActivityStartsAllowed return false，深链和中转界面都会被拦），
     * 但无障碍服务可以打开最近任务并点目标应用的任务卡片 —— 这是引擎在后台时
     * 唯一能自动回到支付宝的路。
     *
     * @param keywords 任务卡片标题里包含任一关键字即可（如 "Alipay Ant Forest" / "Alipay"）
     */
    public boolean openFromRecents(String... keywords) {
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) {
            return false;
        }
        for (int i = 0; i < 6; i++) {
            try {
                Thread.sleep(650);
            } catch (InterruptedException e) {
                return false;
            }
            for (AccessibilityNodeInfo n : textNodes()) {
                String t = label(n);
                if (t.isEmpty()) {
                    continue;
                }
                boolean hit = false;
                for (String k : keywords) {
                    if (k != null && !k.isEmpty() && t.contains(k)) {
                        hit = true;
                        break;
                    }
                }
                if (!hit) {
                    continue;
                }
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                // 只要整张任务卡片（大矩形），不要卡片上的小角标/小按钮
                if (r.width() < 280 || r.height() < 300) {
                    continue;
                }
                int tx = r.centerX();
                int ty = r.top + Math.min(280, r.height() / 4);
                if (tap(tx, ty)) {
                    Logs.i("[最近任务] 点任务卡片「" + t + "」@" + tx + "," + ty);
                    return true;
                }
            }
        }
        // 没找到卡片：停留在最近任务界面，由上层决定下一步
        return false;
    }

    /** 文本/描述精确等于 text 且坐标有效（真的显示在屏幕上）的第一个节点，找不到返回 null。 */    public AccessibilityNodeInfo findVisibleExact(String text) {
        for (AccessibilityNodeInfo n : textNodes()) {
            String t = n.getText() == null ? "" : n.getText().toString().trim();
            String d = n.getContentDescription() == null ? "" : n.getContentDescription().toString().trim();
            if (!t.equals(text) && !d.equals(text)) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() > 0 && r.height() > 0) {
                return n;
            }
        }
        return null;
    }

    public boolean isAlipayForeground() {
        String p = activePackage();
        return p.contains("Alipay");
    }

    /** 当前界面文本/描述里是否出现关键字（H5 页面渲染出来的文字可以直接判断页面状态）。 */
    public boolean hasText(String kw) {
        for (AccessibilityNodeInfo n : textNodes()) {
            if (label(n).contains(kw)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 点支付宝小程序顶栏左上角的「返回」箭头（content-desc = Back）。
     * 只在小程序内部页面里点：不会退出支付宝；好友页 / 结算页点它都是往回退一层。
     * 注意：在蚂蚁森林首页（根页面）点它会退出整个蚂蚁森林回到支付宝首页，所以调用方要自己判断。
     */
    public boolean tapBackArrow() {
        int h = screenHeight();
        for (AccessibilityNodeInfo n : textNodes()) {
            CharSequence d = n.getContentDescription();
            if (d == null) {
                continue;
            }
            String s = d.toString().trim();
            if (!s.equalsIgnoreCase("Back") && !s.equals("返回")) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0 || r.centerY() > h * 0.15 || r.centerX() > h * 0.15) {
                continue;
            }
            if (tap(r.centerX(), r.centerY())) {
                Logs.i("[返回箭头] 点小程序返回 @" + r.centerX() + "," + r.centerY());
                return true;
            }
        }
        return false;
    }

    /** 返回包含 "Ant Forest" 的标题文本，找不到返回 null。 */
    public String forestTitle() {
        for (AccessibilityNodeInfo n : textNodes()) {
            String s = label(n);
            if (s.contains("Ant Forest")) {
                return s;
            }
        }
        return null;
    }

    public boolean isForestPage() {
        return forestTitle() != null && isAlipayForeground();
    }

    /** 是否在某位好友的森林里（标题形如 "xxx's Ant Forest"）。 */
    public boolean isFriendForest() {
        String t = forestTitle();
        return t != null && t.contains("'s Ant Forest");
    }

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
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        return r.width() > 0 && r.height() > 0 ? node : null;
    }

    /**
     * 点击节点。H5 页面里 performAction(ACTION_CLICK) 常返回 true 但不生效，
     * 所以优先用坐标手势点击；只有拿不到有效坐标时才退回 ACTION_CLICK。
     */
    public boolean click(AccessibilityNodeInfo node) {
        if (node == null) {
            return false;
        }
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.width() > 0 && r.height() > 0) {
            return tap(r.centerX(), r.centerY());
        }
        return node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    public boolean clickFirst(String... keywords) {
        List<AccessibilityNodeInfo> list = findClickable(keywords);
        if (list.isEmpty()) {
            return false;
        }
        AccessibilityNodeInfo node = list.get(0);
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        boolean ok = click(node);
        Logs.i("点击「" + label(node) + "」" + (ok ? "成功" : "失败")
                + " @" + r.centerX() + "," + r.centerY());
        return ok;
    }

    /** 关掉挡路的安全提示/活动弹窗（只点安全的确认类按钮）。 */
    public boolean dismissPopups() {
        // 先走严格白名单（关闭/跳过/我知道了…），没有再退回原来的宽松匹配
        // 注意：「关闭奖励弹窗」是奖励面板自己的右上角 X（点了会把整个面板关掉），
        // 不能当成普通弹窗来点，需要关面板时显式调用 closeRewardPanel()。
        return closePopups()
                || clickFirst("我知道了", "知道了", "稍后再说", "以后再说", "暂不");
    }

    /** 点奖励面板右上角的 X（content-desc「关闭奖励弹窗」）把面板关掉。 */
    public boolean closeRewardPanel() {
        for (AccessibilityNodeInfo n : textNodes()) {
            if (!label(n).contains("关闭奖励弹窗")) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) {
                continue;
            }
            if (tap(r.centerX(), r.centerY())) {
                Logs.i("[面板] 点 X 关闭奖励面板 @" + r.centerX() + "," + r.centerY());
                return true;
            }
        }
        return false;
    }

    /**
     * 宣传页 / 活动弹窗的「关闭、跳过」按钮白名单。
     * 只认这些"点了就消失"的文案；「立即体验」「去逛逛」「查看详情」这类会跳走的词一律不碰。
     */
    private static final String[] DISMISS_TEXTS = {
            "关闭", "关闭广告", "关闭弹窗", "跳过", "跳过广告", "跳过该广告", "跳过 >",
            "我知道了", "知道了", "稍后再说", "以后再说", "下次再说", "暂不", "暂不开启",
            "残忍拒绝", "不了谢谢", "不了，谢谢"
    };

    /**
     * 关闭当前的宣传页/弹窗。返回 true 表示点到了某个「关闭/跳过」类控件。
     *
     * 顺序：文案白名单 → content-desc 是关闭/close 的图标按钮。
     * 两者都没有时返回 false，由上层决定按返回还是重开。
     *
     * 真机踩坑（2026-12-31）：支付宝小程序的顶栏右侧有一个 content-desc="Close"
     * 的关闭图标（[933,108][1055,198]，点它会把整个蚂蚁森林关掉、退回支付宝首页，
     * 之后在支付宝首页上乱点就会拉起闲鱼/淘宝等外部程序）。
     * 所以顶栏区域（屏幕高度前 10%）内的控件只允许「跳过」类文案，其余一律不点。
     */
    public boolean closePopups() {
        int h = screenHeight();
        int topBarBottom = (int) (h * 0.10);
        // 1) 文案白名单（短文案，避免把长句里的"关闭"当按钮）
        for (AccessibilityNodeInfo n : textNodes()) {
            String t = label(n).trim();
            if (t.isEmpty() || t.length() > 10) {
                continue;
            }
            boolean hit = false;
            for (String w : DISMISS_TEXTS) {
                if (t.equals(w)) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) {
                continue;
            }
            if (r.centerY() < topBarBottom && !t.startsWith("跳过")) {
                continue;   // 顶栏里只认「跳过」，避免误点小程序自身的关闭/返回
            }
            if (tap(r.centerX(), r.centerY())) {
                Logs.i("[弹窗] 点「" + t + "」@" + r.centerX() + "," + r.centerY());
                return true;
            }
        }
        // 2) 关闭图标（content-desc）：只认内容区里的，顶栏（小程序自带的 Close）绝不点
        for (AccessibilityNodeInfo n : textNodes()) {
            CharSequence d = n.getContentDescription();
            if (d == null) {
                continue;
            }
            String desc = d.toString().trim().toLowerCase();
            if (!desc.equals("关闭") && !desc.equals("close") && !desc.equals("dismiss")
                    && !desc.equals("skip") && !desc.equals("×") && !desc.equals("x")) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) {
                continue;
            }
            if (r.centerY() < topBarBottom) {
                continue;   // 顶栏图标：可能是支付宝小程序自身的关闭/返回按钮
            }
            if (tap(r.centerX(), r.centerY())) {
                Logs.i("[弹窗] 点关闭图标（desc=" + d + "）@" + r.centerX() + "," + r.centerY());
                return true;
            }
        }
        return false;
    }

    /** 读取某个标签下方最近的纯数字（例如「我的活力值」下面的数值）。找不到返回 -1。 */
    public int readNumberBelow(String anchor) {
        int anchorY = -1;
        for (AccessibilityNodeInfo n : textNodes()) {
            if (label(n).contains(anchor)) {
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                anchorY = r.centerY();
                break;
            }
        }
        if (anchorY < 0) {
            return -1;
        }
        int bestY = Integer.MAX_VALUE;
        int value = -1;
        for (AccessibilityNodeInfo n : textNodes()) {
            CharSequence cs = n.getText();
            String t = cs == null ? "" : cs.toString().trim();
            if (!t.matches("\\d{1,7}")) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.centerY() > anchorY && r.centerY() < anchorY + 500 && r.centerY() < bestY) {
                bestY = r.centerY();
                value = Integer.parseInt(t);
            }
        }
        return value;
    }

    /** 导出控件树到 files/tree.txt。 */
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
            if (node.isClickable()) {
                sb.append("clickable ");
            }
            if (t != null && t.length() > 0) {
                sb.append("text=\"").append(t).append("\" ");
            }
            if (d != null && d.length() > 0) {
                sb.append("desc=\"").append(d).append("\" ");
            }
            if (id != null) {
                sb.append("id=").append(id);
            }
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
