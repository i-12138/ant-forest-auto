# 蚂蚁森林自动收能量（Ant Forest Auto）

Android 无障碍服务 + 屏幕取帧实现的支付宝蚂蚁森林自动化工具：**自动收自己 + 好友能量**，按需领取「领奖励」里「点一下就直接到账」的每日奖励，进抽奖页处理两个皮肤的签到与连抽。无需 Root、不联网、不采集账号信息。

> ⚠️ 仅供学习 Android 无障碍/图像识别技术使用。用自动化工具操作支付宝可能违反其用户协议，存在账号受限风险，请自行评估后使用。

## 1.0.95 / 1.0.96（2027-01-01）：全屏唤醒渠道自愈 + ⑤ 自动玩能量雨（游戏内实时帧）

### 1.0.95：全屏唤醒渠道 `alarm_vN` 自愈 + 持久化运行日志

隔夜定时（07:15）复盘：闹钟到点、屏幕也点亮了，但 `LaunchActivity` 只被创建（`am_create_activity`）没有 resume；
`NotificationChannel alarm2` 的重要性已被从 4(HIGH) 改成 3(DEFAULT)，SystemUI 不再输出
`Notification has fullScreenIntent; sending ...` —— 渠道重要性被降级后系统就不发全屏意图了。

- 渠道改为 `alarm_v1`、`alarm_v2`…：到点时从 v1 起检查现役渠道，重要性 < HIGH(4) 就新建下一个编号并删掉旧渠道，始终拿一个刚创建、请求 HIGH 的渠道发全屏意图通知（重试补拉前同样会换新渠道）；
- 界面「后台保活」区显示当前全屏通知渠道 + 重要性（偏低时提示「下次到点会自动换新渠道」）；
- 运行日志持久化到 `files/run_log.txt`（`Logs.java`，超过 64KB 截断保留最新），隔夜失败可直接 `run-as com.inkstone.antforest cat files/run_log.txt` 看全过程。

⚠️ 真机观察（10:34 实测）：新渠道 `alarm_v1` 创建时确实是 4，但 `nm.notify` 之后系统日志立刻出现
`updateNotificationChannelForPackage … alarm_v1 … mImportance=3` —— 华为会把这个渠道再次降为 3。
这一轮能成功靠的是广播豁免窗口里的**第一次 `startActivity` 直接 resume**（应用启动管理三项打开后 0.27s 到前台）；
全屏意图只作兜底，不能指望它在下一次降级后仍能拉起。所以「应用启动管理三项 + 电池优化白名单」仍然是前提。

### 1.0.96：⑤ 自动玩能量雨（动态画面，在 App 内实时取帧识别 + 点击）

能量雨的画面是实时下落的，adb 截图来回太慢，所以整个「看画面 → 点球」都在 App 内完成：MediaProjection 取帧 + 颜色连通域 + 无障碍手势。

| 步骤 | 做法 |
| --- | --- |
| 1. 进入 | 自家森林首页 → 打开奖励面板 → 找标题「玩一场能量雨」的行（在列表偏下，找不到就上滑最多 7 次）→ 点同行右侧药丸「去看看」（找不到药丸按 `0.815×屏宽, 行中心 y` 兜底） |
| 2. 开始 | 等「能量雨」页面（标题 + `立即开启`/`已拯救能量`/`恭喜获得`/`找更多能量` 任一）→ 点「立即开启」（控件坐标优先，兜底基准 540,1875）→ 等 3-2-1 倒计时结束，HUD 出现「已拯救能量 / 剩余时间」 |
| 3. 实时玩 | 取帧间隔临时从 200ms 调到 `Config.rainFrameGapMs=60ms`（≈16 帧/秒，球下落约 85~130 px/s）；`Pixels.findRainBalls()` 在 8px 网格上按 `g>200 && r>110 && b<130 && g-b>110 && g>=r-10` 取掩码 → 8 邻域连通域 → 格数≥25、外接框 60~280px、宽高差≤90px、中心 y≥150、排除左上角 → 按 y 从大到小排序；一帧最多点最靠下的 3 个球（`Config.rainTapsPerFrame`），点完立刻重新取帧 |
| 4. 结束 | 每 250ms 用控件文本确认 HUD 还在；连续两次（≈0.5s）读不到「已拯救能量 / 剩余时间」即判定本局结束并停手（**只有确认在游戏里才点画面**，别的页面即使有黄绿色块也绝不点）；单局上限 `Config.rainMaxMs=45s`；`finally` 里恢复 200ms 取帧间隔 |
| 5. 收尾 | 等结算页「恭喜获得」→ 读 `xg` 记日志 → 点**一次**小程序返回箭头回森林首页（结算页上的「送TA机会」不点），再确认回到自家首页 |

- 开关：界面新增勾选「⑤ 自动玩能量雨」（`Prefs.collect_rain`，默认开）；没有入口或页面没有「立即开启」（今天已玩过）时记日志并跳过；
- 检测器阈值来自 2027-01-01 真机录到的游戏帧（一帧稳定找出 9~15 个球，结算页 0 个）；
- 实测额度：当天免费局在侦察时已用完，所以当天只能验证「找入口 → 进页面 → 没有立即开启则跳过」；整局自动玩待次日有次数时真机复跑。

## 1.0.94（2026-12-31 晚）：定时链路的兜底加固 + 界面里的「后台保活」入口

配合系统层排查（**插电脑能触发、拔线锁屏后不触发** → 见下方 1.0.93 之后的真机结论），这一版把"到点拉起"做得更耐拦，并把只能由用户手改的系统开关做成界面入口：

| 改动 | 说明 |
| --- | --- |
| 补拉不再带 `FLAG_ACTIVITY_CLEAR_TOP` | `LaunchActivity` 改为 `launchMode="singleTop"`。系统"先拦一下、第二次才放行"时，不会再把正在 resume 路上的上一个实例 `clear-task-top` 清掉；补拉只是把同一实例带到前台。 |
| 补拉节奏 4s / 最多 2 次 | 每轮 4s 轮询 `isVisible() \|\| isRunning()`；每次补拉前**先 cancel 再重发全屏意图通知**（重新触发一次 heads-up / 锁屏拉起）。唤醒锁时长 25s → 45s，覆盖全部重试窗口。 |
| 全屏通知换新渠道 `alarm2` | Android 渠道重要性创建后不可修改；新渠道固定 `IMPORTANCE_HIGH` + 锁屏可见 + `setBypassDnd(true)`，通知 `PRIORITY_MAX`、`CATEGORY_ALARM`。 |
| 界面新增「后台保活（华为 EMUI 必看）」 | ① 加入电池优化白名单（`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`）；② 打开本应用系统设置（去 `耗电详情 → 应用启动管理`）。并直接显示当前是否已在白名单里。 |
| 界面新增「清空『不做的活动』名单」 | 显示已记条数；清空后下次重新尝试之前被跳过的领取活动。 |

真机结论（EMUI Android 10，POT-AL00）：拔掉 USB、锁屏、电池供电时，系统日志出现
`hwPS_PopupBackgroundWindowHelper … INTERCEPTION_STATE: LOCKSCREEN, INTERCEPTION_TYPE: ALARM, CHECK_RESULT:DENY`、
`isNeedInterceptStart true, isAlarmIntent:true` —— 即华为「应用启动管理（自动管理）」拦截了锁屏闹钟唤起界面；
插着电脑（充电 + 刚使用过）时同一段代码可以拉起。解决：设置 → 应用 → 应用启动管理 → 森林收割机 →
关闭「自动管理」，打开「自启动 / 关联启动 / 后台活动」三项。此开关系统不开放给 App 修改，只能手动开一次；
开完后 App 内的「后台保活」页面会显示电池优化白名单状态，方便确认。

## 1.0.93（2026-12-31 傍晚）：定时任务「到点了却没反应」的真因与修复

用户设置 15:50 定时，到点后手机亮屏、弹了通知，但任务没跑。抓全量 logcat 复盘：

```
15:53:00.660 device_idle_wake_from_idle: *walarm*:com.inkstone.antforest.SCHEDULED_RUN   ← 闹钟正常触发
15:53:00.940 am_create_activity com.inkstone.antforest/.LaunchActivity                     ← 第 1 次拉起：记录了但没 resume
15:53:02.630 am_finish_activity .LaunchActivity reason=clear-task-top                     ← 1.5s 后第 2 次拉起把它清掉
15:53:04.153 (第 2 个实例刚要 resume)
15:53:04.155 am_finish_activity reason=clear-task-top                                     ← 2ms 后第 3 次拉起又把它清掉
15:53:04.162 am_create_activity（第 3 个实例）...之后再没 resume → 整次定时失败
```

原因（EMUI Android 10 实测，16:02 复现对比成功用例）：

1. 闹钟把机器从 Doze 唤醒后，广播里**第一次** `startActivity(LaunchActivity)` 被系统拦下没让 resume
   （`hwPS_PopupBackgroundWindowHelper ... CHECK_RESULT:DENY`、`areBackgroundActivityStartsAllowed return false`、
   `shouldIntercept start, isNeedIntercept = true`）——它只留下一个 ActivityRecord；
2. 我们的补拉带 `FLAG_ACTIVITY_CLEAR_TOP`，作用是清掉上一条"卡住"的记录再新建一个，**第 2 次拉起能成功**（14:15 / 16:02 两次成功都是第 2 次才起来的）；
3. 但 1.0.92 的补拉间隔只有 1.5s，而第 2 个实例从创建到 resume 有时要 1.5s（刚唤醒时慢）——
   正好在它 resume 后 2ms 被下一次补拉 CLEAR_TOP 清掉，流程一行没跑；第 3 个实例又没 resume，于是彻底失败。

修复：

- `ScheduleReceiver`：先拉一次 → 每 **3.5 秒**轮询 `LaunchActivity.isVisible() || ForestEngine.isRunning()`，没起来才补拉（最多补 2 次）。
  给足 resume 时间（0.4~1.5s）再决定下一步，不再"补拉打死正在 resume 的实例"。
- 三次都没起来：撤掉挂着的全屏意图通知（以前会一直挂在通知栏），改发一条普通提醒"定时收取未能自动启动，请打开应用查看日志"。
- `LaunchActivity`：记录最近一次真正开始执行流程的时间，2 分钟内残留/重复实例直接退出，避免旧实例 resume 后再跑一遍。
- 临时验证（16:02 那次复现，1.0.92）：虽然落叶归根也是失败路径——第 1 次被拦、1.5s 补拉恰好没赶上 resume，**失败可复现**；
  修复后同场景（先点「退出程序」→ 重新打开→测试 3 分钟→锁屏）连续两次都成功拉起并跑完。

## 最新更新（1.0.92，2026-12-31 真机实测）

按用户要求把「领奖励 / 支付宝内活动」收窄成**只做点一下就到账的领取**，并修掉真机复测暴露出的三处问题：

| 项 | 现在的行为 |
| --- | --- |
| ② 领每日奖励 | 只选按钮文案为「领取 / 去领取 / 立即领取」、且**点完面板还在、画面没变暗、没跳出支付宝**的行，才算领取成功。 |
| 需要跳转的活动 | 点完若**弹出全屏活动插屏**（画布渲染的深色遮罩，如「森林寻宝 赶紧点击抽奖吧」）→ 点底部 X 关掉；若**被带到别的页面** → 用顶栏返回箭头退回面板；两种情况都判为「不是点一下就到账」，**记入「不做的活动」名单（`external_tasks`）以后不再点**。 |
| 跳出外部 App | 立刻回支付宝并记入名单；名单只记**识别到的行标题**（中文、≤16 字、无空格），识别不到标题时只跳过本次、不写名单（避免把首页横幅"当前落后 快去赚能量反超吧"之类当成活动名）。 |
| 连点都不点 | 标题里带「逛 / 看 / 参与 / 抽 / 浏览 / 寻宝」或「淘宝 / 天猫 / 点淘 / 高德 / 支付宝会员 / 会员中心 / 饿了么 / 飞猪 / 闲鱼 …」的活动直接不选（实测「去淘宝签到领红包」按钮写着「立即领取」，点了先弹插屏再跳淘宝）。 |
| 奖励面板打不开 | 找「领奖励」圆钮从 3 次增至 8 次；中途若页面还在加载或已不在森林页，先等加载 / 先回自家森林首页再重试。 |
| 去抽奖 | 只处理**两个皮肤**（`drawMaxSkins=2`，对应左右两个皮肤标签）。之前设 3，列表滚到底后同一皮肤的滚动态指纹被误判成"第 3 个皮肤"，白跑一遍。 |
| 定时唤醒 | 锁屏时 `LaunchActivity` 的 `onResume` 会被延迟，广播端误以为"界面没起来"而连拉 4~5 个实例，每个实例都各自输 PIN、各自开深链。现在用静态标记保证**同一时刻只有一个实例执行解锁/打开流程**，广播端重试最多 2 次。 |

真机复测（1.0.91，2026-12-31）：

- **定时链路 ✅**：13:48 在界面点「测试：3 分钟后触发一次」→ `am force-stop` 支付宝 → 按电源键熄屏锁屏；13:51:22 闹钟到点 →
  `LaunchActivity` 在锁屏上出现 → 自动输 PIN 解锁 → 复用上一轮录屏会话取帧 → 由前台界面打开森林深链（支付宝冷启动）→ 引擎启动跑完全程 → 结束自动锁屏。
  日志：`定时任务到点：唤醒屏幕并拉起定时唤醒界面` → `[自动解锁] 解锁成功（确认键）` → `已恢复取帧（复用原录屏会话）` → `定时唤醒：已由前台界面打开蚂蚁森林深链` → `任务开始` → `任务结束：已锁屏恢复待机（成功）`。
- **好友收光 ✅**：点「找能量」后直接出现「找能量共获得」结算页 → 判定收光 → 顶栏返回箭头回好友页 → 回首页（不再带起外部 App）。
- **抽奖 ✅**：两个皮肤都识别到「每日签到 已完成」、剩余 0 次 → 返回箭头回森林首页（当天次数已用完，未连抽）。
- **奖励 ✅**：面板只挑出「去淘宝签到领红包 / 立即领取」一条 → 点击后弹出活动插屏 → 关插屏、记入名单、本轮不再点它。
- **注意**：所有支付宝内的返回一律用小程序顶栏返回箭头（`content-desc="Back"`），**不再用系统返回键** —— 系统返回在森林首页会直接退出蚂蚁森林。

## 历史更新（1.0.x）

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
| 领每日奖励 | 颜色定位底部「领奖励」圆钮 → 只点「领取 / 立即领取」；点完弹插屏 / 跳页面 / 跳出支付宝的一律判失败、跳过并记入「不做的活动」 | ✅ 见「最新更新（1.0.92）」 |
| 支付宝内活动 | **已取消**：浏览/跳转型活动（去看看 / 逛一逛 / 去参与）不再参与，连点都不点 | — |
| 自动玩能量雨（⑤） | 奖励面板「玩一场能量雨」→ 立即开启 → 取帧间隔临时 60ms，颜色连通域找下落球 → 手势逐个点击 → 结算页读分并返回（不点送好友） | 🔄 见「1.0.95 / 1.0.96」 |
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

## 每天第一次进森林：自动跳过宣传页（1.0.72）

每天首次打开蚂蚁森林，首页经常先弹宣传页/活动页，样式不固定。现在的处理是**先判断卡在哪，再对症处理**：

```
每轮（最多 8 轮）：
  isForestHome()?                         → 通过：能识别到「找能量」药丸或「领奖励」圆钮
  ├─ 已跳出支付宝（包名不是 Alipay）      → back 一次；还在别的应用就 openForest() 重新走深链
  └─ 仍在支付宝里                         → closePopups()：
        · 文案白名单：关闭 / 关闭广告 / 跳过 / 跳过广告 / 我知道了 / 稍后再说 / 暂不 / 残忍拒绝…
        · content-desc 为「关闭 / close / dismiss / skip」的图标按钮
        · 都没命中 → 按返回；再没有 → 点右上角「跳过」兜底坐标 (1000,140)
8 轮后仍未回首页 → 最后再 openForest() 一次并复检
```

硬约束：**只点"点了就消失"的关闭类按钮**，绝不点「立即体验 / 去逛逛 / 查看详情」这类会把人带走的按钮。

### 踩过的两个坑（真机日志）

1. **拿标题判断"在不在森林页"**：`forestTitle()` 无障碍树抖动时返回 null，
   于是"在森林页、只是被弹窗盖住"被误判成"离开森林"，程序一路按返回，最后停在支付宝首页，
   抽奖被迫跳过（23:32 日志：连续 4 次 `当前不在森林页（com.eg.android.AlipayGphone），先返回`）。
   现在 `isForestHome()` **只看包名 + 画面元素**，不再依赖标题。
2. **把"不在森林页"当成"被弹窗挡住"**：在支付宝页面上点了个 Close 图标，8 轮原地打转。
   现在先分两支：跳出支付宝 → 返回/重开；仍在支付宝 → 才去关弹窗。

修复后实测（23:39，1.0.72）：

```
23:39:22  [首页检查] 找能量=false 领奖励=false → 被挡住了
23:39:23  [去抽奖前] 已跳出支付宝（com.inkstone.antforest），先返回
23:39:34  [首页检查] 找能量=true 领奖励=false → 在首页
23:39:35  [抽奖] 点森林首页右上角「1t」挂件 @915,455
23:39:42  [抽奖] 当前：进入时剩余 1 次 → 第 1 次抽奖后剩余 0 次
23:39:52  [抽奖] 两个皮肤标签都试过，只有一个皮肤 → 已返回森林页
```

## 四个开关的界限（1.0.66：④ 走独立抽奖页）

| 开关 | 只管什么 | 关掉之后 |
| --- | --- | --- |
| ① 收好友能量 | 「找能量」+「一键收」这一整条好友链路 | 只收自己的森林，不点「找能量」 |
| ② 领每日奖励 | 奖励面板里点了**直接到账、不离开面板**的「领取 / 立即领取」；弹插屏 / 跳页面 / 跳外部 App 的不算，记入「不做的活动」 | 不打开奖励面板，一个「领取」都不点 |
| ~~③ 做支付宝内活动~~ | **1.0.90 起已移除**：浏览/跳转型活动一律不做 | — |
| ④ 去抽奖 | 森林首页右上角「1t」挂件 → 独立抽奖页 → 点页内大黄按钮连抽，直到「还有 N 次机会」为 0 或不再减少 | 完全不进抽奖页 |

- ② 关 → 奖励面板不打开；④ 与面板无关，单独开关。（原 ③ 站内活动开关已删除，配置里的 `browse_tasks` 不再生效。）
- 分类规则：含「领取」且不带跳转词 → ②；其余（去看看 / 逛一逛 / 去参与）→ ③。
- 之前"勾选不起作用"的真因：`Config` 是静态字段，只有 `MainActivity.onCreate` 会从 `SharedPreferences` 读；
  **定时/后台拉起的进程是新进程，读不到就用了默认值（全 true）**。现在 `ForestEngine.start()` 第一步就
  `Prefs.loadIntoConfig(ctx)`，并在日志里打印本轮实际生效的开关。

### ④ 去抽奖：入口踩错两次的复盘（真机截图定位）

1. **第一次（1.0.64）**：在「领奖励」面板里按「去抽奖」文字找入口 —— 那个面板里根本没有抽奖，
   等于空转。用户指出"今天明明还有 3 次机会"，截图一看：机会显示在**森林首页右上角的绿色「1t」挂件**上
   （红色角标「3次」+「还剩48天」+「还剩 N 天」）。
2. **第二次（1.0.66）**：改为点挂件进独立页。整页是画布渲染，DOM 里能读到的是文案：
   `还有 N 次机会` / `一键连抽3次` / `每日签到` …，而按钮（`立即抽奖`、`去抽奖`、大「抽」球）都不在控件树里，
   只能靠颜色定位。

实测链路（2026-12-29 22:47–22:58，1080×2340）：

| 步骤 | 证据 |
| --- | --- |
| 首页挂件 | 绿色 1t + 红角标「3次」+「还剩48天」@ ≈(915,455) |
| 进页 | DOM 出现 `还有 3 次机会` |
| 触发抽奖 | 点大黄按钮 @(540,1680) 一次即连抽：`还有3次机会` → `还有0次机会` |
| 返回 | 「返回森林」@ ≈(120,1340)，或系统返回键 |
| 识别器校验 | 用同一套 HSV 参数在真实截图跑连通域：bbox `(285,1599)-(795,1731)`、510×132、宽高比 3.86、中心 `(540,1665)` → 命中 |

App 内日志（1.0.66，22:58，当天 3 次已用完的情况下）：

```
[抽奖] 点森林首页右上角「1t」挂件 @915,455
[抽奖] 已进入抽奖页，剩余 0 次（null）
[抽奖] 今天没有抽奖机会，退出
[抽奖] 已返回森林页
```

实现要点：

- 只在自己森林里操作（先 `ensureOwnForest()`），点挂件后必须能读到「还有 N 次机会」才继续，读不到就放弃，
  避免在别的页面乱点；
- 读次数兼容两种 DOM 写法：`还有3次机会` 单节点，或 `还有` / `3` / `次机会` 三节点；
- 每次点击后对比次数，**减少才继续**；为 0 或不再减少即退出（一次连抽会用完剩余次数）；
- `Pixels.findBigYellowButton()` 只在下半屏找"亮黄、够宽、够扁"的块，天然兼容 `立即抽奖` 与 `去抽奖` 两个位置。

## 锁屏策略：不做免锁屏，只做到点自动解锁（1.0.58 起）

> 1.0.54–1.0.57 曾提供「免锁屏 / 常亮锁」开关：无密码时写 `lockscreen.disabled`，
> 有密码时改用常亮锁让屏幕不熄灭。**1.0.58 已整体移除** —— 既然能自动输 PIN，
> 就没必要再为了"不用解锁"而让屏幕常亮或改系统锁屏设置：
>
> - 屏幕该熄就熄，待机耗电与普通手机一致；
> - 到点由无障碍服务点亮屏幕 → 上滑 → 逐个点击锁屏键盘输入本机保存的 PIN → 开始收取 → 跑完锁回去。
>
> 详细机制与实测见下文「到点自动解锁」。以下老结论保留作复盘：`lockscreen.disabled` 在 AOSP 里读的是
> `Settings.System`（不是 Secure），且 `LockPatternUtils#isLockScreenDisabled` 遇到安全锁屏会直接返回 false；
> 本机 EMUI 甚至拒绝第三方写该键 —— 这也是最终放弃这条路的原因之一。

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

## 状态栏图标

采集服务在前台时会显示常驻通知「森林收割机运行中」，用白色圆环图标（`ic_stat_off`）。
免锁屏移除后不再做琥珀/白双色区分；省电模式下任务结束采集服务退出，通知随之消失，属预期行为。
（`adb shell dumpsys notification --noredact | grep ic_stat_` 可核对图标。）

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

### 为什么不做「开关时自动改系统锁屏密码」

改成「清空密码 / 用存的 PIN 设回密码」在 Android 10 上做不到：

- 清除或重设锁屏凭据的唯一编程接口是 `DevicePolicyManager.resetPassword` / `setPasswordQuality`，
  从 Android 8 起**只对 Device Owner / Profile Owner 开放**，普通设备管理器调用抛 `SecurityException`；
- 成为 Device Owner 需要 `adb shell dpm set-device-owner`，且要求设备**没有任何账号**——
  已登录华为账号的机器会直接失败（`already some accounts on the device`），要清机重配；
- `settings put secure lockscreen.disabled` 属系统私有键，第三方即使有 `WRITE_SECURE_SETTINGS`
  也会被拒（实测 `IllegalArgumentException: You cannot change private secure settings.`）。

所以最终方案是「不动系统锁屏设置，只到点自己输一次 PIN」。代价是要把 PIN 存在本机（用户已确认接受），
因此做了这些收敛：`allowBackup="false"`（不进云备份）、界面可一键清除、建议用本机专用 PIN。

## 附：「假常亮」两条路线与实测（实验，1.0.54）

> 这一节的代码保留为**调试实验**（主界面的「实验A / 实验B」按钮），不再参与正式流程。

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

### B 路：常亮锁 + 亮度压到最低（实验）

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

## 到点自动输 PIN 解锁（1.0.58 起唯一的锁屏策略）

**平时就和普通手机一样真锁屏**（屏幕正常熄灭、耗电与待机一致），到点那一刻由无障碍服务把 PIN
打进锁屏键盘，解完自动跑，跑完再锁回去。没有"免锁屏/常亮锁"开关，保存 PIN 即生效。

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
- `ForestEngine` 收尾时调用 `GLOBAL_ACTION_LOCK_SCREEN` 把屏幕锁回去，回到普通待机；
- 界面：PIN 输入框 + 保存/清除 + 「立即锁屏」+「测试：锁屏 → 5 秒后自动解锁」，没有额外开关。

### 真机自测日志（2026-12-29 22:01，1.0.58，POT-AL00）

```
22:01:04  [自动解锁] 自测开始：先锁屏，然后 5000ms 后自动解锁
22:01:04  立即锁屏：已发出锁屏指令
22:01:09  [自动解锁] 已点亮屏幕
22:01:09  [自动解锁] 没看到 PIN 键盘，上滑一次
22:01:12  [自动解锁] 已输入 PIN（第 1 次），等待校验
22:01:13  [自动解锁] 解锁成功
```

PC 侧同步采样：T+3s `mWakefulness=Asleep` + `isStatusBarKeyguard=true`（屏幕真的熄了），
T+6s 被点亮，T+9s 起 `isStatusBarKeyguard=false` —— 从熄屏到解锁约 9 秒，一次输入即成功。

### 安全与边界

- PIN 只存本机 `SharedPreferences`，`manifest` 已改 `allowBackup="false"`（不进云备份），界面可一键清除；
  建议把它设成**这台手机专用的锁屏 PIN**（不要和支付密码、华为账号密码相同）。
- 只支持**数字 PIN**；图案解锁、混合密码不支持。
- 依赖无障碍服务（手势注入）；锁屏键盘的控件文案随 ROM 变化，个别机型可能需要微调。
- 应用升级会由系统清掉无障碍授权；`AutoPrep.ensureAccessibility()` 会在到点时自动重新开启。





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
├── MainActivity.java              # 控制台：自动准备、三个开关、定时、PIN、调试
├── AutoPrep.java                  # 步骤 ① 无障碍 + ② 截图授权 的自动完成
├── KeyguardUnlock.java            # 到点自动解锁：点亮 → 上滑 → 逐位点击 PIN
├── NoLock.java                    # 小工具：立即锁屏 / 打开锁屏设置
├── Scheduler.java                 # 每日定时（基准时间 + 随机延迟）
├── ScheduleReceiver.java          # 到点触发：先自动解锁，能后台直启就直启
├── LaunchActivity.java            # 定时唤醒界面：解锁 → 自动准备 ①② → 跑引擎
├── ScreenCaptureService.java      # MediaProjection 前台服务取帧（可随时释放）
├── ForestAccessibilityService.java# 手势注入 + 控件树遍历 + 页面判断
├── ForestEngine.java              # 主流程状态机
├── EnergyBallDetector.java        # 能量球连通域检测
├── Pixels.java                    # 颜色连通块定位按钮
├── Config.java                    # 坐标/阈值/开关
├── Prefs.java                     # 开关、PIN、定时持久化（含 loadIntoConfig）
├── FakeScreen.java                # 假常亮实验（PROXIMITY / 亮度压制）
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
- 活动面板每行按钮文案相同（如多个「立即领取」），标题从控件树取；面板盖在首页上时首页的文字节点也在树里，靠「同为中文、≤16 字、无空格、与按钮同一行、在按钮左侧」过滤。个别行标题读不出来时只跳过本次、不写名单。
- 「不做的活动」名单存在 `shared_prefs/antforest.xml` 的 `external_tasks`；想重新尝试某个活动，清除应用数据或删掉这一项即可（同一活动若标题改了会被当成新活动再试一次）。
- 若某天自己森林与好友都没有成熟能量，本轮会快速结束（日志显示可用 0），属正常。
