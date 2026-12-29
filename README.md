# 蚂蚁森林自动收能量（Ant Forest Auto）

Android 无障碍服务 + 屏幕取帧实现的支付宝蚂蚁森林自动化工具：**自动收自己 + 好友能量**，并领取「领奖励」里支付宝内活动的奖励。无需 Root、不联网、不采集账号信息。

> ⚠️ 仅供学习 Android 无障碍/图像识别技术使用。用自动化工具操作支付宝可能违反其用户协议，存在账号受限风险，请自行评估后使用。

## 功能

| 功能 | 实现方式 | 真机验证 |
| --- | --- | --- |
| 打开蚂蚁森林 | `alipays://platformapi/startapp?appId=60000002` 深链 | ✅ |
| 收自己能量 | 截屏找色识别成熟能量球（高饱和亮黄绿）→ 手势点击 | ✅ 识别/点击链路通 |
| 收好友能量 | 颜色定位「找能量」→ 反复点「一键收」（收完按钮自动消失）→ 再「找能量」 | ✅ 一次跑通 15 位好友，12 位有能量入账 |
| 领每日奖励 | 颜色定位底部「领奖励」圆钮 → 点「领取」 | ✅ 每日 +5g 入账 |
| 活动奖励 | 点「去看看/逛一逛/去参与」→ **1.6s 内判断是否跳出支付宝**：跳出立即返回并永久跳过；没跳出则停留 6s 领取 | ✅ 逻辑已实现 |
| 调试取证 | 关键步骤存帧到 `Android/data/com.inkstone.antforest/files/frames/`，控件树存 `files/tree.txt` | ✅ |

## 关键技术点（都是真机踩出来的）

1. **蚂蚁森林是 Canvas + H5 混合渲染**：能量球、`找能量`、`一键收`、底部圆钮都**不在无障碍树里**，只能靠截图找色；而奖励面板是 DOM，有文本节点，可直接按文字点。
2. **Android 10 没有无障碍截图 API**（`AccessibilityService.takeScreenshot` 需要 API 30），所以用 **MediaProjection + VirtualDisplay + ImageReader** 前台服务取帧。
3. **H5 节点 `performAction(ACTION_CLICK)` 常返回 true 但无效果**，必须用 `dispatchGesture` 按坐标点。
4. **`Resources.getDisplayMetrics()` 不含导航栏**（2139 vs 2340），坐标会整体偏移一个导航栏高度 → 必须用 `getRealMetrics()`。
5. **成熟 / 未成熟能量球靠饱和度区分**：可收球 `S≈1.0 V≈0.96`（`#BAF600` 附近），未成熟或已收完的是半透明淡绿 `S≈0.45`。
6. **「一键收」收完会自动消失**，即天然的状态判断，不需要识别颜色深浅。
7. **顶部 HUD 有坑**：右上「Protect」叶子、右侧「领奖」礼盒、左侧 0g 小窗都是高饱和绿/橙色块，会被误识别成能量球，必须用固定区域排除；万一误点导致页面跳走，用「标题不含 Ant Forest 就回退 + 拉黑该坐标」兜底。
8. **森林寻宝的转盘也是画布**：页面上的「立即抽奖 / 收下奖励」在控件树里没有，只能靠颜色找那个 509×134 的大黄按钮
   （实测 bbox `(285,1582)-(794,1716)`，宽高比 3.8）。点「立即抽奖」→ 弹「恭喜抽中 10g能量」→ 按钮变「收下奖励」→
   点它回到奖励面板，再点「去抽奖」进入下一次。所以自动抽奖=**交替点同一个大黄按钮**，直到按钮消失或次数用完。
9. **取帧 Bitmap 必须加锁**：`ScreenCaptureService` 的采集线程会 recycle 旧帧、主线程同时在 copy 它，
   曾导致 native 崩溃（SIGSEGV，栈顶在 `ScreenCaptureService.grab`）。现在交换与拷贝都在同一把锁内完成。
10. **无障碍树偶尔读不到标题**：服务被系统短暂解绑时 `forestTitle()` 返回 null，早期版本会因此
   「回不到自己的森林，跳过领奖励」。现在改为重开森林 + 按坐标直接打开奖励面板，不再跳过。

## 构建

代码全部通过 GitHub Actions 云端构建，产物在 Actions 的 artifact 里：

- 推送 `main` 触发构建 → `gradle assembleDebug` → 上传 APK
- **版本号自动递增**：`versionCode = 1000 + GITHUB_RUN_NUMBER`，`versionName = 1.0.<run_number>`
- **固定签名**：首次构建由 CI 用 `keytool` 生成 `app/antforest.jks` 并提交回仓库，之后所有构建签名一致，可直接覆盖安装/升级

## 状态栏图标（免锁屏指示）

运行时的常驻通知图标会跟随「免锁屏」状态：

| 免锁屏 | 图标 | 通知外观 |
| --- | --- | --- |
| 开启 | 琥珀色实心圆（`ic_stat_on`，`#FFC107`） | `setColorized(true)` + `setColor(琥珀)`，标题带「· 免锁屏」 |
| 关闭 | 白色圆环（`ic_stat_off`） | 普通样式，标题「森林收割机运行中」 |

切换开关时会调用 `ScreenCaptureService.refreshNotification()` 立即刷新，无需重启采集服务。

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
**重启手机即可恢复**（重启后需重新授权截图权限）。

## 使用

1. 安装 APK，打开「森林收割机」
2. `① 开启无障碍服务` → 在系统设置里勾选「森林收割机」
3. `② 授权截图` → 允许录屏（**每次重启手机需重新授权**）
4. `③ 开始收能量`

运行期间保持亮屏、不要锁屏（MediaProjection 在锁屏下无法取帧）。

## 目录结构

```
app/src/main/java/com/inkstone/antforest/
├── MainActivity.java              # 控制台：权限、启动/停止、调试入口
├── ScreenCaptureService.java      # MediaProjection 前台服务取帧
├── ForestAccessibilityService.java# 手势注入 + 控件树遍历 + 页面判断
├── ForestEngine.java              # 主流程状态机
├── EnergyBallDetector.java        # 能量球连通域检测
├── Pixels.java                    # 颜色连通块定位按钮
├── Config.java                    # 坐标/阈值/开关
└── Logs.java                      # logcat + 界面日志
```

## 日志

```bash
adb logcat -s AntForest:I          # 运行日志
adb shell ls /sdcard/Android/data/com.inkstone.antforest/files/frames/   # 调试帧
adb shell cat /sdcard/Android/data/com.inkstone.antforest/files/tree.txt # 控件树（需先点按钮导出）
```

## 定时任务（带随机延迟）

App 首页「定时收取」区域：

1. 点「设定每天执行时间」选一个基准时间（如 07:05）
2. 填「随机延迟上限」（默认 15 分钟）
3. 勾选「启用定时」

实际执行时刻 = **基准时间 + 0~N 分钟随机延迟**，每天重新抽取，避免固定秒级触发被风控识别。实现要点：

- `AlarmManager.setExactAndAllowWhileIdle` + `BroadcastReceiver`；开机（`BOOT_COMPLETED`）后自动恢复计划
- 到点由 `LaunchActivity` 亮屏并请求解锁：锁屏状态下 MediaProjection 取不到画面，必须先解锁
- 无障碍或截图授权失效时发通知提醒人工处理，不静默失败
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
   `ForestEngine.start()`，**完全不启动任何 Activity**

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

**前提**：设备在到点时处于解锁状态（靠 Smart Lock 维持），且悬浮窗权限已授予。
若到点仍锁屏，程序会发通知提醒，不会静默失败。


## 真机验证记录（HUAWEI POT-AL00，Android 10，1080×2340）

| 项目 | 结果 |
| --- | --- |
| 深链打开蚂蚁森林 | ✅ 1 次调用即进入 |
| 好友能量收取 | ✅ 单轮 15 位好友、12 位有能量入账；1v1 能量 307g → 366g |
| 一键收状态判断 | ✅ 收完后按钮自动消失，识别为「无可收」并切换下一位 |
| 每日奖励「领取」 | ✅ 点击后变「已领取」，1v1 能量 366g → 371g（+5g） |
| 站内活动 | ✅ 点「去看看」进入神奇鱼塘、停留后返回，未跳出支付宝 |
| 站外活动 | ✅ 淘宝类项目被识别并跳过（早期版本误点曾跳到闲鱼，已修复） |
| 累计收益 | 约 40 分钟内 1v1 能量 307g → 511g |

## 已知限制

- 锁屏状态下 MediaProjection 无法取帧，需保持亮屏（可配合 `adb shell svc power stayon usb`）。
- 手机重启后需重新授权截图权限。
- 活动面板每行按钮文案相同（如多个「立即领取」），去重依赖「文案 + 行位置」。
- 若某天自己森林与好友都没有成熟能量，本轮会快速结束（日志显示可用 0），属正常。

