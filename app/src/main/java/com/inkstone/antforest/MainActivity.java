package com.inkstone.antforest;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;

/** 控制台：开无障碍、授截图权限、启动/停止任务、抓控件树与调试截图。 */
public class MainActivity extends Activity implements Logs.Sink {

    private static final int REQ_CAPTURE = 1001;
    private static final int REQ_NOTIF = 1002;

    private TextView statusView;
    private TextView logView;
    private ScrollView logScroll;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("森林收割机");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("森林收割机");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setPadding(0, dp(6), 0, dp(10));
        root.addView(statusView);

        root.addView(button("① 开启无障碍服务", v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Throwable t) {
                Logs.i("打开无障碍设置失败: " + t);
            }
        }));

        root.addView(button("② 授权截图（每次重启手机需重授）", v -> requestCapture()));

        root.addView(button("③ 开始收能量", v -> ForestEngine.start(getApplicationContext())));

        root.addView(button("停止", v -> ForestEngine.stop()));

        CheckBox cbFriends = new CheckBox(this);
        cbFriends.setText("收好友能量（找能量 + 一键收）");
        cbFriends.setChecked(Config.collectFriends);
        cbFriends.setOnCheckedChangeListener((b, c) -> Config.collectFriends = c);
        root.addView(cbFriends);

        CheckBox cbRewards = new CheckBox(this);
        cbRewards.setText("领「领奖励」里的每日奖励");
        cbRewards.setChecked(Config.collectRewards);
        cbRewards.setOnCheckedChangeListener((b, c) -> Config.collectRewards = c);
        root.addView(cbRewards);

        CheckBox cbTasks = new CheckBox(this);
        cbTasks.setText("做「去看看/逛一逛」跳转任务（会离开支付宝几秒）");
        cbTasks.setChecked(Config.browseTasks);
        cbTasks.setOnCheckedChangeListener((b, c) -> Config.browseTasks = c);
        root.addView(cbTasks);

        root.addView(button("抓取控件树（调试）", v -> {
            ForestAccessibilityService s = ForestAccessibilityService.get();
            if (s == null) {
                Logs.i("无障碍服务未连接");
                return;
            }
            s.dumpTree();
        }));

        root.addView(button("保存一帧调试截图（调试）", v -> saveDebugShot()));

        TextView hint = new TextView(this);
        hint.setTextSize(11);
        hint.setTextColor(Color.GRAY);
        hint.setPadding(0, dp(8), 0, dp(6));
        hint.setText("日志同时输出到 logcat（tag: AntForest）。控件树 = files/tree.txt；调试截图 = 外部私有目录 shots/。");
        root.addView(hint);

        logView = new TextView(this);
        logView.setTextSize(10);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextColor(Color.parseColor("#222222"));

        logScroll = new ScrollView(this);
        logScroll.addView(logView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(logScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        ScrollView page = new ScrollView(this);
        page.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(page);

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        }
        render();
        Logs.addSink(this);
    }

    private void requestCapture() {
        try {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
        } catch (Throwable t) {
            Logs.i("请求截图权限失败: " + t);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) {
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            Logs.i("用户拒绝了截图授权");
            return;
        }
        Intent svc = new Intent(this, ScreenCaptureService.class);
        svc.putExtra(ScreenCaptureService.EXTRA_CODE, resultCode);
        svc.putExtra(ScreenCaptureService.EXTRA_DATA, data);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
        Logs.i("截图授权成功，采集服务启动中");
        new android.os.Handler(getMainLooper()).postDelayed(
                () -> Logs.i("采集状态：" + (ScreenCaptureService.isReady() ? "已就绪" : "未就绪（可再点一次授权）")),
                2500);
    }

    private void saveDebugShot() {
        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            Logs.i("当前没有屏幕帧，先授权截图");
            return;
        }
        try {
            File dir = getExternalFilesDir("shots");
            if (dir == null) {
                dir = getFilesDir();
            }
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File f = new File(dir, "shot_" + System.currentTimeMillis() + ".png");
            FileOutputStream fos = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.close();
            Logs.i("调试截图已保存 " + f.getAbsolutePath());
        } catch (Throwable t) {
            Logs.i("保存截图失败: " + t);
        } finally {
            bmp.recycle();
        }
    }

    private Button button(String text, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private void render() {
        boolean acc = ForestAccessibilityService.get() != null;
        boolean cap = ScreenCaptureService.isReady();
        statusView.setText("无障碍：" + (acc ? "已连接" : "未连接")
                + " ｜ 屏幕采集：" + (cap ? "就绪" : "未就绪")
                + " ｜ 任务：" + (ForestEngine.isRunning() ? "运行中" : "空闲"));
        StringBuilder sb = new StringBuilder();
        for (String line : Logs.snapshot()) {
            sb.append(line).append('\n');
        }
        logView.setText(sb.toString());
        logScroll.post(() -> logScroll.fullScroll(ScrollView.FOCUS_DOWN));
    }

    @Override
    public void onLog(String line) {
        runOnUiThread(this::render);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Logs.addSink(this);
        render();
    }

    @Override
    protected void onPause() {
        super.onPause();
        Logs.removeSink(this);
    }
}
