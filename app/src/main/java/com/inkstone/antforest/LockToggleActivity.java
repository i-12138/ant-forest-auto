package com.inkstone.antforest;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Toast;

/**
 * 桌面快捷开关：点一下切换「免锁屏」，再点一下关闭。
 * 没有界面，点完即退，只弹一个 Toast 告诉你当前状态。
 */
public class LockToggleActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        if (KeepAwakeService.isRunning()) {
            KeepAwakeService.stop(this);
            toast("免锁屏：已关闭，屏幕会正常自动熄灭");
        } else {
            KeepAwakeService.start(this);
            toast("免锁屏：已开启，屏幕不会自动熄灭（定时任务可用）");
        }
        finish();
    }

    private void toast(String text) {
        try {
            Toast.makeText(this, text, Toast.LENGTH_LONG).show();
            Logs.i(text);
        } catch (Throwable ignored) {
        }
    }
}
