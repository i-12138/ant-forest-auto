# 蚂蚁森林自动收能量（Ant Forest Auto）

Android 无障碍服务 + 屏幕取帧实现的支付宝蚂蚁森林自动化工具：**自动收自己 + 好友能量**，按需领取「领奖励」里的每日奖励、做支付宝内活动。无需 Root、不联网、不采集账号信息。

> ⚠️ 仅供学习 Android 无障碍/图像识别技术使用。用自动化工具操作支付宝可能违反其用户协议，存在账号受限风险，请自行评估后使用。

## 本次更新（1.0.x）

本次把四个遗留问题一起改掉，都是"真机上跑不通/说不清"的地方：

| 项 | 之前 | 现在 |
| --- | --- | --- |
| a 好友能量收光判定 | 固定点 4 次「一键收」、连续 3 位好友没能量才停 | 有「一键收」就一直点，**按钮消失 → 点「找能量」→ 还没有「一键收」即判定收光并停止** |
| b 步骤 ① ② | 全靠人工点设置、点授权 | **自动完成**：①后台写无障碍开关；②系统授权弹窗由本应用无障碍服务自动点「立即开始」 |
| b 省电 | 采集服务常驻、一直镜像屏幕 | 默认**只在收取期间取帧**，结束即释放；定时模式平时不做 ①②、不取帧，到点才自动执行 |
| c 三个开关 | 「每日奖励」关掉时「站内活动」也一起失效 | 三个开关**互相独立**，并在每次任务开始前从本地读回（后台/定时启动同样生效） |
| d 免锁屏 | 关闭不生效 / 桌面快捷开关另一套逻辑 | **开=免锁屏，关=恢复锁屏**：写入 + 回读校验 + 释放常亮锁 + 可当場"立即锁屏验证" |

## 功能

| 功能 | 实现方式 | 真机验证 |
| --- | --- | --- |
| 打开蚂蚁森林 | `alipays://platformapi/startapp?appId=60000002` 深链 | ✅ |
| 收自己能量 | 截屏找色识别成熟能量球（高饱和亮黄绿）→ 手势点击 | ✅ 识别/点击链路通 |
| 收好友能量 | 有「一键收」就一直点 → 按钮消失点「找能量」→ 仍无「一键收」= 好友能量收光，停止 | ✅ 一次跑通 15 位好友，12 位有能量入账 |
| 自动准备 ① | 写 `enabled_accessibility_services` + `accessibility_enabled`（需 `WRITE_SECURE_SETTINGS`） | ✅ 服务自动连上 |
| 自动准备 ② | 拉起系统 MediaProjection 授权，无障碍服务自动点「立即开始」 | ✅ 弹窗自动确认 |
| 领每日奖励 | 颜色定位底部「领奖励」圆钮 → 点「领取」类按钮（不跳转） | ✅ 每日 +5g 入账 |
| 支付宝内活动 | 点「去看看/逛一逛/去参与」→ **1.6s 内判断是否跳出支付宝**：跳出立即返回并永久跳过；没跳出则停留 6s 领取 | ✅ 逻辑已实现 |
| 省电取帧 | 任务结束 `stopService` 释放 MediaProjection，平时零取帧 | ✅ 见"省电"一节 |
| 调试取证 | 关键步骤存帧到 `Android/data/com.inkstone.antforest/files/frames/`，控件树存 `files/tree.txt` | ✅ |

## 关键技术点（都是真机踩出来的）

1. **蚂蚁森林是 Canvas + H5 混合渲染**：能量球、`找能量`、`一键收`、底部圆钮都**不在无障碍树里**，只能靠截图找色；而奖励面板是 DOM，有文本节点，可直接按文字点。
2. **Android 10 没有无障碍截图 API**（`AccessibilityService.takeScreenshot` 需要 API 30），所以用 **MediaProjection + VirtualDisplay + ImageReader** 前台服务取帧。
3. **H5 节点 `performAction(ACTION_CLICK)` 常返回 true 但无效果**，必须用 `dispatchGesture` 按坐标点。
4. **`Resources.getDisplayMetrics()` 不含导航栏**（2139 vs 2340），坐标会整体偏移一个导航栏高度 → 必须用 `getRealMetrics()`。
5. **成熟 / 未成熟能量球靠饱和度区分**：可收球 `S≈1.0 V≈0.96`（`#BAF600` 附近），未成熟或已收完的是半透明淡绿 `S≈0.45`。
6. **「一键收」收完会自动消失**，即天然的状态判断；现在这条状态被用作好友能量是否收光的唯一依据。
7. **顶部 HUD 有坑**：右上「Protect」叶子、右侧「领奖」礼盒、左侧 0g 小窗都是高饱和绿/橙色块，会被误识别成能量球，必须用固定区域排除；万一误点导致页面跳走，用「标题不含 Ant Forest 就回退 + 拉黑该坐标」兜底。
8. **森林寻宝的转盘也是画布**：页面上的「立即抽奖 / 收下奖励」在控件树里没有，只能靠颜色找那个 509×134 的大黄按钮
   （实测 bbox `(285,1582)-(794,1716)`，宽高比 3.8）。点「立即抽奖」→ 弹「恭喜抽中 10g能量」→ 按钮变「收下奖励」→
   点它回到奖励面板，再点「去抽奖」进入下一次。所以自动抽奖=**交替点同一个大黄按钮**，直到按钮消失或次数用完。
9. **取帧 Bitmap 必须加锁**：`ScreenCaptureService` 的采集线程会 recycle 旧帧、主线程同时在 copy 它，
   曾导致 native 崩溃（SIGSEGV，栈顶在 `ScreenCaptureService.grab`）。现在交换与拷贝都在同一把锁内完成。
10. **无障碍树偶尔读不到标题**：服务被系统短暂解绑时 `forestTitle()` 返回 null，早期版本会因此
    「回不到自己的森林，跳过领奖励」。现在改为重开森林 + 按坐标直接打开奖励面板，不再跳过。

## 好友能量：只用按钮状态判断（本次更新 a）

```
进入好友页
  ├─ 看到「一键收」 → 点它 → 按钮消失？否 → 继续点（最多 12 次安全上限）
  │                          └ 是 → 点「找能量」
  │                                    ├─ 下一位好友出现「一键收」 → 回到上面继续
  │                                    └─ 采样 8 次（≈5.6s）仍没有「一键收」
  │                                          ⇒ 好友能量收光，整轮结束
  └─ 一开始就没有「一键收」 ⇒ 同上，收光，结束
```

要点：

- 「一键收」是否消失是**唯一**的收完判据，不再靠"点满 4 次"或"连续 3 位好友没能量"这种猜测。
- 判消失用**连续两帧都找不到**（间隔 700ms），避开收能量动画期间的瞬时消失。
- `friendRounds`（默认 30）、`oneKeyTaps`（默认 12）只是安全上限，正常流程由「找能量后没有一键收」提前结束。
- 日志会逐条打印：`[好友3] 点「一键收」@539,1392（第 2 次）`、`[好友] 点「找能量」后没有出现「一键收」 → 好友能量已收光，停止好友收取`。

## 步骤 ① ② 全自动 + 按需省电（本次更新 b）

界面上原来要人工做的两步，现在由 `AutoPrep` 负责：

### ① 无障碍服务

`WRITE_SECURE_SETTINGS` 已被授予时，直接改系统设置（无需人点开关）：

```java
Settings.Secure.putString(cr, "enabled_accessibility_services", 旧值 + ":" + 本服务组件);
Settings.Secure.putInt(cr, "accessibility_enabled", 1);
```

系统随后自己绑定服务，代码轮询最多 6 秒等 `ForestAccessibilityService.get() != null`。
没有该权限时退回「打开系统无障碍详情页」并给出一条 adb 命令，不会静默失败。

一次性授权（装上 App 后执行一次即可，重启不丢）：

```bash
adb shell pm grant com.inkstone.antforest android.permission.WRITE_SECURE_SETTINGS
```

### ② 截图授权

MediaProjection 的确认弹窗是系统 UI，应用无法绕过，但**本应用自己的无障碍服务可以点它**：
`AutoPrep.requestCaptureAuto()` 拉起弹窗后，每 500ms 扫一次控件树，只认系统 UI 包名
（`systemui` / `permissioncontroller` …）里文本匹配「立即开始 / 开始录制 / 允许 / Start / Allow」的节点并点击，
点了支付宝页面里的同名文字不会误触发。

> 若厂商 ROM 把弹窗做成了无文本的图片（个别定制系统），会自动退化为"发通知提醒点一下"，不会卡死。

### 平时不激发，到点才自动跑

| 时机 | 做什么 |
| --- | --- |
| 打开 App（定时已启用） | 只排闹钟，**不做 ①②、不取帧**（状态栏没有常驻采集通知） |
| 到点 | 唤醒锁点亮屏幕 → 后台自动完成 ① → 需要界面时拉起 `LaunchActivity` 完成 ② → 启动引擎 |
| 收取结束 | 松开唤醒锁；省电模式下 `stopService` 释放 MediaProjection，回到零取帧 |

省电开关「只在本轮收取时取帧」默认开启（`Prefs.capture_on_demand`）。关掉它就回到旧行为：
截图授权一次后采集常驻，屏幕一直在被镜像（更耗电，但省掉每次申请授权）。
实测：常驻模式下 `dumpsys media_projection` 里始终有一条活动会话；省电模式任务结束后会话消失。

## 三个开关的界限（本次更新 c）

| 开关 | 只管什么 | 关掉之后 |
| --- | --- | --- |
| ① 收好友能量 | 「找能量」+「一键收」这一整条好友链路 | 只收自己的森林，不点「找能量」 |
| ② 领每日奖励 | 奖励面板里点了**直接到账、不离开面板**的「领取 / 立即领取」 | 一个「领取」都不点 |
| ③ 做支付宝内活动 | 「去看看 / 逛一逛 / 去参与 / 去抽奖」这类会跳页的活动；跳出支付宝立即返回并拉黑 | 不点任何会跳转的项 |

- ②③ **都关** → 整个奖励面板都不打开（省时间也省流量）。
- 只开 ③ → 面板照开，但只做活动，不领每日奖励。
- 判定规则很直白：`label.contains("领取")` 且不含「去看看/逛一逛/去参与/去抽奖」= 每日奖励；其余 = 站内活动。
- 之前"勾选不起作用"的真因：`Config` 是静态字段，只有 `MainActivity.onCreate` 会从 `SharedPreferences` 读；
  **定时/后台拉起的进程是新进程，读不到就用了默认值（全 true）**。现在 `ForestEngine.start()` 第一步就
  `Prefs.loadIntoConfig(ctx)`，并在日志里打印本轮实际生效的四个开关。

## 免锁屏开关：开=免锁屏，关=恢复锁屏（本次更新 d）

开关分两层实现，程序按设备实际情况自动选择，界面会显示当前用的是哪一层：

| 层 | 触发条件 | 做法 | 效果 |
| --- | --- | --- | --- |
| 系统开关 | **设备未设锁屏密码** | 写 `lockscreen.disabled=1`（**`Settings.System` 才是 AOSP 读取的位置**，同时写 `Settings.Secure` 兼容个别 ROM）+ 回读校验 | 屏幕该熄就熄（最省电），唤醒不用解锁 |
| 常亮锁 | **设备设有锁屏密码** | 启动 `KeepAwakeService` 持有 `SCREEN_BRIGHT_WAKE_LOCK` | 屏幕不熄灭就不进锁屏，到点自然不用解锁 |

关闭开关时两者都撤销：`lockscreen.disabled` 写回 0（System + Secure）、**立刻释放常亮锁**，
屏幕恢复正常熄灭 → 再唤醒必须输入密码。

| 操作 | 实际动作 |
| --- | --- |
| 打开（无密码） | 写 System/Secure 两个键 → 回读校验 → `requestDismissKeyguard` 收起当前锁屏 |
| 打开（有密码） | 启动常亮锁（系统开关此时必定被忽略，不再假装生效） |
| 关闭 | 两键写 0 + 释放常亮锁 + 同步本机状态；界面提示"唤醒需要输入密码" |

- 旧版"没实现"的三个真因：① 只写了 `Settings.Secure`，而 AOSP 读的是 `Settings.System`；
  ② 有锁屏密码时 `lockscreen.disabled` 被 `LockPatternUtils#isLockScreenDisabled` 直接忽略，没有退路；
  ③ 关闭时不释放常亮锁、桌面快捷开关还走另一套逻辑。
- 界面显示：`当前状态 + 生效方式（系统开关/常亮锁）+ lockscreen.disabled 的 System/Secure 值 + 设备密码：有/无`。
- 「立即锁屏验证」按钮（`GLOBAL_ACTION_LOCK_SCREEN`，Android 9+）关闭免锁屏后当场锁屏，立刻确认是否要密码。
- `LockToggleActivity`（桌面快捷开关）已补进 `AndroidManifest.xml`（之前没注册，点了没反应），并与主界面共用 `NoLock`。
- 开机后 `ScheduleReceiver` 会调 `NoLock.restoreOnBoot()`：有密码的机器重新拿常亮锁，避免重启后又要解锁。
- 有密码的机器用常亮锁，屏幕会一直亮（更耗电）；想彻底免锁屏且省电，只能把锁屏密码改成「无」。

### 真机三连踩坑（2026-12-29 POT-AL00 / EMUI 10 实测）

在带锁屏 PIN 的机器上把开关点开/点开一遍，日志依次暴露了三个真问题，都已修掉：

```
1) 免锁屏：写 Settings.System 失败 java.lang.IllegalArgumentException:
   You cannot change private secure settings.       ← 旧版写的 Settings.Secure 根本没人读
2) W ActivityManager: Unable to start service Intent { cmp=.../.KeepAwakeService } U=0: not found
                                                    ← 常亮锁服务没在 AndroidManifest 里注册
3) 旧逻辑只写设置、不释放常亮锁，关闭后屏幕照样不熄 → 看起来"开关没反应"
```

修完后的实测（21:09–21:10）：

| 操作 | `settings get secure lockscreen.disabled` | 常亮锁 | 界面状态 |
| --- | --- | --- | --- |
| 点「开」 | 1 | `SCREEN_BRIGHT_WAKE_LOCK 'antforest:keepawake'` 已持有 | 已开启（常亮锁模式）｜常亮锁：运行中 |
| 点「关」 | 0 | 0 个 antforest 唤醒锁 | 已关闭：锁屏已恢复，唤醒需要输入密码 |

关闭后按电源键熄屏 → 再唤醒：`mWakefulness=Asleep` → `isStatusBarKeyguard=true`（PIN 键盘弹出），
即"关闭就是恢复密码解锁"确实成立。

### ② 的另一个真机坑：差点点到对话框标题

系统弹窗结构是「标题 TextView + 说明 TextView + DENY/ALLOW 两个 Button」。早期按"文本包含"匹配，
先命中的是标题 `Allow 森林收割机 to record/project the screen?`（不可点），
日志写着"已自动点击"但采集始终不就绪。现在要求 **可点击 + 文案 ≤16 字 + 白名单精确匹配 + 排除 DENY/CANCEL**，
并打印命中的真实按钮文案：

```
[自动准备] ② 已自动点击系统弹窗按钮「ALLOW」
采集状态：已就绪
```



## 构建

代码全部通过 GitHub Actions 云端构建，产物在 Actions 的 artifact 里：

- 推送 `main` 触发构建 → `gradle assembleDebug` → 上传 APK
- **版本号自动递增**：`versionCode = 1000 + GITHUB_RUN_NUMBER`，`versionName = 1.0.<run_number>`
- **固定签名**：首次构建由 CI 用 `keytool` 生成 `app/antforest.jks` 并提交回仓库，之后所有构建签名一致，可直接覆盖安装/升级

## 状态栏图标（免锁屏指示）

运行时若采集服务在前台，常驻通知图标会跟随「免锁屏」状态：

| 免锁屏 | 图标 | 通知外观 |
| --- | --- | --- |
| 开启 | 琥珀色实心圆（`ic_stat_on`，`#FFC107`） | `setColorized(true)` + `setColor(琥珀)`，标题带「· 免锁屏」 |
| 关闭 | 白色圆环（`ic_stat_off`） | 普通样式，标题「森林收割机运行中」 |

切换开关时会调用 `ScreenCaptureService.refreshNotification()` 立即刷新，无需重启采集服务。
（省电模式下任务结束采集服务会退出，通知随之消失，这是预期行为。）

### 真机实测（HUAWEI POT-AL00 / EMUI Android 10）

| 状态 | 通知对象 | 状态栏实际像素 |
| --- | --- | --- |
| 免锁屏开启 | `icon=drawable/ic_stat_on`、`color=0xffffc107` | 图标为**琥珀色带星形**；状态栏内黄色像素 306 个（x 407–428） |
| 免锁屏关闭 | `icon=drawable/ic_stat_off`、`color=0xffffffff` | 图标为**白色圆环**；黄色像素 0 个 |

结论：EMUI 10 不会把彩色小图标强行染白，琥珀/白两种状态肉眼可辨。
（`adb shell dumpsys notification --noredact | grep ic_stat_` 可直接核对。）

## 在 EMUI 上安装 APK（绕过华为安装检查）

EMUI 会在 `com.android.packageinstaller` 里插入一层「App Guard」安全提示页（`About App Guard` / `INSTALL` / `CANCEL`），
点 INSTALL 才能继续。可用的辅助手段（实测）：

```bash
# 关掉「未知来源」确认与 ADB 安装校验
adb shell settings put global verifier_verify_adb_installs 0
adb shell settings put global install_non_market_apps 1

# 禁用华为应用市场（其安装分发/风险检查服务随之失效；可恢复）
adb shell pm disable-user --user 0 com.huawei.appmarket    # 恢复：pm enable com.huawei.appmarket
```

如果出现 `Failure calling service package: Failed transaction`，说明包管理服务被中断的安装会话卡住，
**重启手机即可恢复**（重启后需重新授权截图）。

### 升级安装：先回到「密码锁屏」再装（重要）

EMUI 的安装安全校验在两种锁屏状态下要的东西不一样：

| 安装时的锁屏状态 | 校验要求 |
| --- | --- |
| 密码/图案锁屏（`lockscreen.disabled=0`） | 只输一次**锁屏 PIN** 即可 |
| 免锁屏（`lockscreen.disabled=1` 或常亮锁模式） | 改要**华为账号密码**，多一道麻烦 |

所以升级流程固定为「先恢复密码锁屏 → 装 → 装完还原免锁屏」，已脚本化：

```powershell
# 只看当前状态和计划
.\tools\push-install.ps1 -Apk .\ant-forest-auto-1.0.51.apk -DryRun

# 真正安装（自动点 CONTINUE / 勾选风险确认 / INSTALL；PIN 可自动输）
.\tools\push-install.ps1 -Apk .\ant-forest-auto-1.0.51.apk -Pin ******
```

脚本做的事：

1. 读 `settings get secure|system lockscreen.disabled` + `antforest:keepawake` 判断免锁屏是否生效；
2. 若生效 → 点一次 App 内的「切换免锁屏」关掉（走 App 自己的逻辑，同时释放常亮锁）；
3. `pm install -r`，并用 uiautomator 自动点掉 `CONTINUE`、勾选“我了解风险”、点 `INSTALL`、自动输 PIN；
4. 用 `lastUpdateTime` 变化确认真的装进去了（覆盖同版本号时 `versionName` 不会变）；
5. 装完把免锁屏恢复成原状态，并补回 `WRITE_SECURE_SETTINGS` 与悬浮窗权限。

实测（2026-12-29 21:22）：`versionName=1.0.51`、`lastUpdateTime=21:22:54`，
`/data/local/tmp/push_install.log` 输出 `Success`。

### 为什么不做「应用存一个 PIN，开关时自动改系统锁屏密码」

这个思路能省一次输入，但在 Android 10 上做不到，而且不安全：

- 清除/重设锁屏凭据的唯一编程接口是 `DevicePolicyManager.resetPassword` / `setPasswordQuality`，
  从 Android 8 起**只对 Device Owner / Profile Owner 开放**，普通设备管理器调用抛 `SecurityException`；
- 成为 Device Owner 需要 `adb shell dpm set-device-owner`，且要求设备**没有任何账号**——
  已登录华为账号的机器会直接失败（`already some accounts on the device`），要清机重配；
- `settings put secure lockscreen.disabled` 属系统私有键，第三方即使有 `WRITE_SECURE_SETTINGS`
  也会被拒（实测 `IllegalArgumentException: You cannot change private secure settings.`）；
- 把锁屏 PIN 明文存进 `SharedPreferences` 属于把设备凭据落盘，而本应用 `allowBackup="true"`，
  会被云备份带走；用「省一次输入」换这个风险不划算。

因此默认方案保持：**有密码 → 常亮锁保证不用解锁；升级时用上面的脚本把状态临时切回密码锁屏**。
如果确实想要「应用自己改锁屏密码」，唯一可行形态是 Device Owner 模式（需清机 + `dpm set-device-owner`），
可以再单独做一条受 `isDeviceOwnerApp` 保护的分支。

## 「假常亮」：两条路线与真机实测（1.0.54）

思路是让系统认为屏幕亮着（因此不上锁），但面板尽量不耗电；有触摸/靠近再恢复。严格区分两条路：

### A 路：`PROXIMITY_SCREEN_OFF_WAKE_LOCK`（真·面板熄屏）

第三方能拿到的唯一「面板关、系统仍 Awake」入口（通话贴脸熄屏那套）。实测：

```
[实验] 系统声明支持 PROXIMITY_SCREEN_OFF = true
[实验] 已获取 proximity 熄屏锁 15000ms（标签 antforest:fakeoff）
mWakefulness=Awake
mProximityPositive=false
mLock:153925396 PROXIMITY_SCREEN_OFF_WAKE_LOCK 'antforest:fakeoff' ACQ=-3s210ms (uid=10241 ...)
Display Power: state=ON
```

结论：**这台 ROM 允许第三方持锁**，但语义是「距离传感器被遮挡才熄屏、拿开就亮」——
手机摆在桌上时 `mProximityPositive=false`，面板照常亮。所以它是「贴脸/口袋熄屏」，
**不能当作整夜省电的假常亮**。（App 内「实验A」可随时复验。）

### B 路：常亮锁 + 亮度压到最低（已接入免锁屏）

系统照常认为屏幕亮着（`mWakefulness=Awake`、不上锁），把 `Settings.System.SCREEN_BRIGHTNESS` 压到 0，
面板仍通电但背光几乎不发光；距离传感器「靠近→离开」视为有人要用，恢复原亮度。实测数据：

| 状态 | `settings get system screen_brightness` | `dumpsys display` 的 `mScreenBrightness` |
| --- | --- | --- |
| 正常 | 75 | 2941 |
| 压暗 | 0 | **156（≈正常的 5%）** |
| 恢复 | 75 | 2941 |

日志：`[假常亮] 屏幕压暗 75 → 0，结果=true` / `[假常亮] 亮度恢复 → 75，结果=true`。

已接入的运行逻辑：

- 打开免锁屏（常亮锁）→ 立刻压暗 + 开始监听距离传感器；
- 手靠近再离开 → 恢复亮度（即"解除欺骗"）；
- 收取任务开始前 → 恢复亮度（识别、手势、人看都正常）；任务结束 → 若免锁屏仍开着则重新压暗；
- 关闭免锁屏 / 服务销毁 → **一定**恢复原亮度，不会把用户屏幕留在最暗。

压暗需要一次 adb 授权：

```bash
adb shell appops set com.inkstone.antforest WRITE_SETTINGS allow
```

### 想更省电：把常亮限制在定时窗口内

B 路已经把背光这块大头压掉了，但面板仍通电。要把耗电降到接近锁屏水平，
是让常亮锁只在「到点前 N 分钟 → 任务结束」这段窗口内持有（其余时间正常锁屏）。
这一步不依赖任何 hack，需要的话可以再加一个开关。

## 真锁屏 + 到点自动输 PIN 解锁（1.0.56，最省电）

前两种「免锁屏」都是让屏幕别锁上；这一种反过来：**平时就和普通手机一样真锁屏**（屏幕正常熄灭、
耗电和待机一致），到点那一刻由无障碍服务把 PIN 打进锁屏键盘，解完自动跑，跑完再锁回去。

### 为什么不伪造距离传感器

`PROXIMITY_SCREEN_OFF_WAKE_LOCK` 的判定值由 **system_server 自己**订阅 sensorservice 得到。

```
0x00000004) proximity-tmd3702 | ams | type: android.sensor.proximity(8)
21:11:08  pid=1598 uid=1000  package=huawei.com.android.server.policy.HwScreenOnProximityLock
21:33:23  pid=1598 uid=1000  package=com.android.server.display.AutomaticBrightnessController
cmd sensorservice  →  只有 get-uid-state / set-uid-state，没有 inject
```

App 侧没有注入 API，连 shell 也没有入口，要伪造只能 root 改 HAL。所以走「真解锁」这条合法路径。

### 实现

`KeyguardUnlock`：点亮屏幕 → 若停在「滑动解锁」先上滑 → 在锁屏键盘上逐位点击 PIN
（同屏多个同数字节点时取最靠下的键盘键）→ 校验 `isKeyguardLocked()`，失败最多重试 3 次。

- `ScheduleReceiver` 到点先尝试自动解锁，成功则后台直启引擎（完全不碰界面），失败才退回唤醒界面；
- `ForestEngine` 收尾时若该模式开启，调用 `GLOBAL_ACTION_LOCK_SCREEN` 把屏幕锁回去；
- 界面：PIN 输入框 + 保存/清除 + 「到点自动解锁」开关 + 「测试：锁屏 → 5 秒后自动解锁」；
- 开启该模式时会自动关掉免锁屏（常亮锁），两者互斥。

### 真机自测日志（2026-12-29 21:45，POT-AL00）

```
21:45:11  自测：先锁屏
21:45:16  [自动解锁] 已点亮屏幕
21:45:16  [自动解锁] 没看到 PIN 键盘，上滑一次
21:45:19  [自动解锁] 已输入 PIN（第 1 次），等待校验
21:45:20  [自动解锁] 解锁成功
21:45:20  [自动解锁] 自测结果：成功解锁
```

PC 侧同步采样 `dumpsys window`：T+3s / T+6s `isStatusBarKeyguard=true`，T+9s 起 `false` ——
从锁屏到解锁约 9 秒（含 5 秒等待），一次输入即成功。

### 安全与边界

- PIN 只存本机 `SharedPreferences`，`manifest` 已改 `allowBackup="false"`（不进云备份），界面可一键清除；
  建议把它设成**这台手机专用的锁屏 PIN**（不要和支付密码、华为账号密码相同）。
- 只支持**数字 PIN**；图案解锁、混合密码不支持。
- 依赖无障碍服务（手势注入）；锁屏键盘的控件文案随 ROM 变化，个别机型可能需要微调。




## 使用

1. 安装 APK，打开「森林收割机」
2. （一次性）授予两个系统级权限，让 ①② 能全自动：
   ```bash
   adb shell pm grant com.inkstone.antforest android.permission.WRITE_SECURE_SETTINGS
   adb shell appops set com.inkstone.antforest SYSTEM_ALERT_WINDOW allow   # 定时后台拉起界面
   ```
3. 点「**一键自动准备 ① + ② 并立即收取**」→ 无障碍自动开启、截图授权弹窗自动确认、随即开始收取
4. 需要每天自动跑：勾「启用定时」→ 设定时间 → 授权后平时不用管

界面上仍保留「① 手动」「② 手动」两个备用按钮（例如某次自动点击被 ROM 拦下时用）。

## 目录结构

```
app/src/main/java/com/inkstone/antforest/
├── MainActivity.java              # 控制台：自动准备、三个开关、定时、免锁屏、调试
├── AutoPrep.java                  # 步骤 ① 无障碍 + ② 截图授权 的自动完成
├── NoLock.java                    # 免锁屏：写入 + 回读校验 + 恢复锁屏
├── Scheduler.java                 # 每日定时（基准时间 + 随机延迟）
├── ScheduleReceiver.java          # 到点触发：先点亮屏幕，能后台直启就直启
├── LaunchActivity.java            # 定时唤醒界面：解锁 → 自动准备 ①② → 跑引擎
├── ScreenCaptureService.java      # MediaProjection 前台服务取帧（可随时释放）
├── ForestAccessibilityService.java# 手势注入 + 控件树遍历 + 页面判断
├── ForestEngine.java              # 主流程状态机
├── EnergyBallDetector.java        # 能量球连通域检测
├── Pixels.java                    # 颜色连通块定位按钮
├── Config.java                    # 坐标/阈值/开关
├── Prefs.java                     # 开关与定时持久化（含 loadIntoConfig）
├── KeepAwakeService.java          # 常亮锁（旧方案，关闭免锁屏时会主动释放）
├── LockToggleActivity.java        # 桌面快捷开关（切换免锁屏）
└── Logs.java                      # logcat + 界面日志
```

## 日志

```bash
adb logcat -s AntForest:I          # 运行日志
adb shell ls /sdcard/Android/data/com.inkstone.antforest/files/frames/   # 调试帧
adb shell cat /sdcard/Android/data/com.inkstone.antforest/files/tree.txt # 控件树（需先点按钮导出）
```

开跑时会打印本轮实际生效的开关，便于确认勾选是否真的起作用：

```
本轮开关：收好友=开 每日奖励=关 站内活动=开 省电取帧=开
[奖励] 本次范围：每日奖励=不做，支付宝内活动=做
```

## 定时任务（带随机延迟）

App 首页「定时收取」区域：

1. 点「设定每天执行时间」选一个基准时间（如 07:05）
2. 填「随机延迟上限」（默认 15 分钟）
3. 勾选「启用定时」

实际执行时刻 = **基准时间 + 0~N 分钟随机延迟**，每天重新抽取，避免固定秒级触发被风控识别。实现要点：

- `AlarmManager.setExactAndAllowWhileIdle` + `BroadcastReceiver`（`goAsync` 里做自动准备，避免阻塞广播）；开机（`BOOT_COMPLETED`）后自动恢复计划
- **平时零占用**：不取帧、不做 ①②、屏幕正常熄灭。到点由 `LaunchActivity` 亮屏并请求解锁
- 到点先尝试**后台直接启动引擎**（未锁屏 + 无障碍 + 采集都就绪，完全不碰界面）；否则拉起界面完成 ②
- 无障碍或截图授权失效时发通知提醒，不静默失败
- 不论本次成功与否，都会立刻安排第二天的计划

### 定时链路实测（EMUI / Android 10）

| 环节 | 结果 |
| --- | --- |
| 精确闹钟到点（11:21 / 11:29 / 11:38 / 11:46 / 12:27 共 5 次） | ✅ 秒级准时，日志「定时任务到点」 |
| 自动排下一天 | ✅ 每次触发后立刻写入「下次定时：12-30 …」 |
| 唤醒锁点亮屏幕 | ✅ `mWakefulness` 由 Asleep 变 Awake |
| 全屏意图通知 | ✅ 锁屏上可见「定时收取开始」 |
| **锁屏状态下自动执行** | ✅ **已打通**（见下） |

### 让「锁屏 + 定时」跑通的三件事

一开始到点只发出通知、拉不起界面。系统日志 `canShowActivityWhileKeyguardShowing false` 说明根因是
**Android 10 的后台启动 Activity 限制**，与有没有锁屏密码无关（实测清空 PIN、甚至
`locksettings set-disabled true` 都无效）。最终用三件套解决：

1. **免锁屏开关（应用界面内）**：写入 `Settings.Secure#lockscreen.disabled=1`，直接关掉系统锁屏。
   **屏幕该熄就熄（省电）**，唤醒时不再要求解锁/滑动。需要：
   - `WRITE_SECURE_SETTINGS` 权限（`adb shell pm grant com.inkstone.antforest android.permission.WRITE_SECURE_SETTINGS`）
   - **设备未设置锁屏密码**（AOSP 规则：有安全锁屏时系统会忽略该开关，界面上会明确提示）

   定时到点时引擎会临时持有一把带超时的常亮锁（默认 8 分钟）用于取帧，任务结束立刻松开，
   其余时间不额外耗电。
2. **悬浮窗权限 `SYSTEM_ALERT_WINDOW`**：这是 Android 10 后台启动 Activity 的合法豁免项
   （`adb shell appops set com.inkstone.antforest SYSTEM_ALERT_WINDOW allow`，或设置里手动开「显示在其他应用上层」）
3. **到点直接启引擎**：`ScheduleReceiver` 里判断「未锁屏 + 无障碍已连 + 采集就绪」后直接
   `ForestEngine.start()`，**完全不启动任何 Activity**；缺条件时才拉起 `LaunchActivity` 做 ②

实测（2026-12-29，无锁屏密码 + 免锁屏开启）：

```
13:00:00  定时任务到点 → 到点状态：锁屏=false 无障碍=true 采集=true → 直接启动引擎
13:00:14  已用深链打开蚂蚁森林        # 屏幕此前是 Asleep，被唤醒锁点亮
```

熄屏/唤醒验证：`mWakefulness=Asleep`（正常熄屏，且 App 不持有任何唤醒锁）→ 唤醒后
`isStatusBarKeyguard=false`（无锁屏界面）。

只开「免锁屏」、关掉 Smart Lock、不插电的实测日志（2026-12-29 12:42）：

```
12:42:00.046  定时任务到点，唤醒屏幕执行
12:42:00.067  到点状态：锁屏=false 无障碍=true 采集=true
12:42:00.088  已在广播内直接启动引擎（无需界面）
12:42:00.099  已用深链打开蚂蚁森林
```

免锁屏开关的两个方向也都实测过：点一下日志 `免锁屏：已关闭`、唤醒锁释放；
再点一下 `免锁屏：已开启`、`SCREEN_BRIGHT_WAKE_LOCK 'antforest:keepawake'` 重新持有。

实测日志（2026-12-29 12:27）：

```
12:27:00.040  定时任务到点，唤醒屏幕执行
12:27:00.065  到点状态：锁屏=false 无障碍=true 采集=true
12:27:00.100  已在广播内直接启动引擎（无需界面）
12:27:00.170  下次定时：12-30 12:27（基准 12:27 + 随机 0 分钟）
12:27:14.521  已用深链打开蚂蚁森林      ← 后台成功拉起支付宝并开始收取
```

**前提**：设备在到点时处于解锁状态（靠免锁屏或 Smart Lock 维持），且悬浮窗权限已授予。
若到点仍锁屏，程序会请求解锁、必要时发通知提醒，不会静默失败。

## 真机验证记录（HUAWEI POT-AL00，Android 10，1080×2340）

| 项目 | 结果 |
| --- | --- |
| 深链打开蚂蚁森林 | ✅ 1 次调用即进入 |
| 好友能量收取 | ✅ 单轮 15 位好友、12 位有能量入账；1v1 能量 307g → 366g |
| 一键收状态判断 | ✅ 收完后按钮自动消失，识别为"收光"并停止 |
| 每日奖励「领取」 | ✅ 点击后变「已领取」，1v1 能量 366g → 371g（+5g） |
| 站内活动 | ✅ 点「去看看」进入神奇鱼塘、停留后返回，未跳出支付宝 |
| 站外活动 | ✅ 淘宝类项目被识别并跳过（早期版本误点曾跳到闲鱼，已修复） |
| 累计收益 | 约 40 分钟内 1v1 能量 307g → 511g |
| ① 无障碍自动开启 | ✅ 点「一键自动准备」后 0.3s 写入并连上（`enabled_accessibility_services` 已有本服务） |
| ② 截图弹窗自动确认 | ✅ 命中按钮「ALLOW」，1s 内 `TYPE_SCREEN_CAPTURE` 会话建立、采集就绪 |
| 好友收光判定（新规则） | ✅ 21:17 实测：点「一键收」2 次 → 按钮消失 → 点「找能量」→ 仍无「一键收」→ 判定收光并结束（整轮 43s） |
| 省电取帧 | ✅ 任务结束日志「省电：释放屏幕采集」→ `dumpsys media_projection` 无会话 |

## 已知限制

- **没授予 `WRITE_SECURE_SETTINGS` 时，① 无法全自动**（Android 不允许应用自己打开无障碍服务），
  界面会打开设置页并给出 adb 命令，属预期行为。
- **② 的自动确认依赖系统弹窗有可读文本**；极少数 ROM 用图片弹窗时需要人工点一下「立即开始」。
- 手机重启后 MediaProjection 授权失效；省电模式下下次定时会自动重新申请（走 ②），常驻模式需手动重授权。
- 锁屏状态下 MediaProjection 无法取帧，需保持亮屏（免锁屏 + 定时到点自动点亮是推荐组合）。
- 活动面板每行按钮文案相同（如多个「立即领取」），去重依赖「文案 + 行位置」。
- 若某天自己森林与好友都没有成熟能量，本轮会快速结束（日志显示可用 0），属正常。
