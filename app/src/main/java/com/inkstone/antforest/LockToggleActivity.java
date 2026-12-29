package com.inkstone.antforest;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Toast;

/**
 * 桌面快捷开关：点一下切换「免锁屏」，再点一下关闭。
 * 与主界面共用 {@link NoLock} 这一套逻辑（写 secure 设置 + 回读校验 + 释放常亮锁），
 * 不再一边改锁屏设置、一边开常亮锁导致状态对不上。
 */
public class LockToggleActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        boolean turnOn = !NoLock.isOn(this);
        NoLock.Result r = NoLock.set(this, turnOn);
        if (turnOn && r.ok) {
            AutoPrep.dismissKeyguardIfLocked(this);
        }
        ScreenCaptureService.refreshNotification(this);
        toast(r.text);
        finish();
    }

    private void toast(String text) {
        try {
            Toast.makeText(this, text, Toast.LENGTH_LONG).show();
            Logs.i("免锁屏快捷开关：" + text.replace('\n', ' '));
        } catch (Throwable ignored) {
        }
    }
}
