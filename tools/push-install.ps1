<#
  覆盖安装「森林收割机」新版本（adb 推装）。

  为什么必须先回到「密码锁屏」状态再装：
    EMUI 的安装安全校验在「免锁屏」状态下会改要华为账号密码；
    正常的密码锁屏状态下只需要输一次锁屏 PIN，省事。

  所以本脚本的固定流程是：
    1) 读当前免锁屏状态（settings + 常亮锁）
    2) 如果免锁屏开着 → 点一次 App 里的开关关掉（顺带释放常亮锁、写回 lockscreen.disabled=0）
    3) adb 覆盖安装，自动点掉 EMUI 的 Warning / App Guard / INSTALL 三页，PIN 可自动或手输
    4) 装完把免锁屏恢复成原来的状态
    5) 重新授予 WRITE_SECURE_SETTINGS / 悬浮窗权限（升级不会清，但重装会）

  用法：
    .\tools\push-install.ps1 -Apk .\ant-forest-auto-1.0.51.apk
    .\tools\push-install.ps1 -Apk .\ant-forest-auto-1.0.51.apk -Pin 123456   # 自动输 PIN
    .\tools\push-install.ps1 -Apk .\ant-forest-auto-1.0.51.apk -DryRun       # 只看状态和计划
    .\tools\push-install.ps1 -Apk ... -NoRestore                             # 装完保持"密码锁屏"（不还原免锁屏）

  说明：-Pin 会出现在命令行历史里；不想留痕就用默认方式，安装时在手机上输 PIN。
#>
param(
    [Parameter(Mandatory = $true)][string]$Apk,
    [string]$Adb = 'adb',
    [string]$Pin = '',
    [switch]$NoRestore,
    [switch]$DryRun
)

$ErrorActionPreference = 'Continue'
$pkg = 'com.inkstone.antforest'

function Sh([string]$cmd) { & $Adb shell $cmd 2>$null }

function Get-Version {
    $line = (Sh "dumpsys package $pkg" | Select-String -Pattern 'versionName' | Select-Object -First 1)
    if (-not $line) { return '' }
    return ($line.ToString() -replace '^\s*versionName=', '').Trim()
}

# 覆盖安装同版本号时 versionName 不会变，用 lastUpdateTime 判断"这次真的装进去了"
function Get-UpdateTime {
    $line = (Sh "dumpsys package $pkg" | Select-String -Pattern 'lastUpdateTime' | Select-Object -First 1)
    if (-not $line) { return '' }
    return ($line.ToString() -replace '^\s*lastUpdateTime=', '').Trim()
}

function Get-LockState {
    $secure = (Sh 'settings get secure lockscreen.disabled' | Select-Object -First 1)
    $system = (Sh 'settings get system lockscreen.disabled' | Select-Object -First 1)
    $wake = ((Sh 'dumpsys power' | Select-String -Pattern 'antforest:keepawake' | Measure-Object).Count -gt 0)
    [pscustomobject]@{
        Secure    = "$secure".Trim()
        System    = "$system".Trim()
        KeepAwake = $wake
        On        = ($wake -or "$secure".Trim() -eq '1' -or "$system".Trim() -eq '1')
    }
}

# 点一下 App 内的「切换免锁屏」开关（走 App 自己的逻辑，保证 Prefs 与系统状态一致）
function Switch-NoLock {
    Sh "am start -n $pkg/.MainActivity" | Out-Null
    Start-Sleep -Seconds 2
    for ($i = 0; $i -lt 4; $i++) {
        Sh 'input swipe 540 1800 540 700 300' | Out-Null
        Start-Sleep -Milliseconds 600
    }
    Sh 'uiautomator dump /sdcard/push_install.xml' | Out-Null
    $xml = (Sh 'cat /sdcard/push_install.xml') -join "`n"
    $m = [regex]::Match($xml, '<node[^>]*text="[^"]*切换免锁屏[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if (-not $m.Success) {
        Write-Host '  ! 没找到「切换免锁屏」按钮，请手动点一下 App 里的开关' -ForegroundColor Yellow
        return $false
    }
    $cx = [int](([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2)
    $cy = [int](([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2)
    Sh "input tap $cx $cy" | Out-Null
    Start-Sleep -Seconds 2
    return $true
}

# 处理 EMUI 安装流程里的三页：Warning(CONTINUE) → App Guard(勾选 + INSTALL) → 锁屏 PIN
function Handle-InstallDialogs([string]$beforeTime) {
    for ($i = 0; $i -lt 25; $i++) {
        Start-Sleep -Seconds 3
        if ($beforeTime -and (Get-UpdateTime) -ne $beforeTime) { return }   # 已经装进去了
        Sh 'uiautomator dump /sdcard/push_install.xml' | Out-Null
        $xml = (Sh 'cat /sdcard/push_install.xml') -join "`n"
        if (-not $xml) { continue }

        if ($xml -match 'Enter lock screen PIN|输入锁屏|Enter PIN') {
            if ($Pin) {
                Sh "input text $Pin" | Out-Null
                Start-Sleep -Milliseconds 400
                Sh 'input keyevent 66' | Out-Null
                Write-Host '  已自动输入锁屏 PIN' -ForegroundColor DarkGray
            } else {
                Write-Host '  >>> 请在手机上输入锁屏 PIN 并确认' -ForegroundColor Yellow
            }
            continue
        }

        $btn = [regex]::Match($xml, '<node[^>]*text="(CONTINUE|INSTALL)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
        if ($btn.Success) {
            $label = $btn.Groups[1].Value
            $bx = [int](([int]$btn.Groups[2].Value + [int]$btn.Groups[4].Value) / 2)
            $by = [int](([int]$btn.Groups[3].Value + [int]$btn.Groups[5].Value) / 2)
            # App Guard 页要求先勾选"我了解风险"，否则 INSTALL 点不动
            if ($label -eq 'INSTALL') {
                $cb = [regex]::Match($xml, '<node[^>]*class="android.widget.CheckBox"[^>]*checked="false"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
                if ($cb.Success) {
                    $qx = [int](([int]$cb.Groups[1].Value + [int]$cb.Groups[3].Value) / 2)
                    $qy = [int](([int]$cb.Groups[2].Value + [int]$cb.Groups[4].Value) / 2)
                    Sh "input tap $qx $qy" | Out-Null
                    Write-Host '  已勾选"我了解风险"' -ForegroundColor DarkGray
                    Start-Sleep -Milliseconds 800
                }
            }
            Sh "input tap $bx $by" | Out-Null
            Write-Host "  点击 $label" -ForegroundColor DarkGray
        }
    }
}

# ---------------------------------------------------------------- main

if (-not (Test-Path $Apk)) { throw "找不到 APK: $Apk" }
& $Adb devices | Out-Null
$serial = (& $Adb devices) | Select-String -Pattern '\sdevice$' | Select-Object -First 1
if (-not $serial) { throw '没有已授权的设备（adb devices 为空或 unauthorized）' }

$apkVersion = [regex]::Match((Split-Path $Apk -Leaf), '(\d+\.\d+\.\d+)').Groups[1].Value
$before = Get-Version
$lock = Get-LockState

Write-Host "设备: $($serial.Line.Trim())"
Write-Host "当前版本: $before    目标 APK: $(Split-Path $Apk -Leaf)  (版本 $apkVersion)"
Write-Host ("免锁屏: {0}  [lockscreen.disabled Secure={1} System={2} 常亮锁={3}]" -f `
        ($(if ($lock.On) { '开启' } else { '关闭' })), $lock.Secure, $lock.System, $lock.KeepAwake)

if ($DryRun) {
    Write-Host ''
    Write-Host '计划（DryRun，不做任何改动）:'
    if ($lock.On) { Write-Host '  1) 先点一次「切换免锁屏」→ 回到密码锁屏（这样安装只需要输 PIN）' }
    else { Write-Host '  1) 当前已是密码锁屏，安装时只需要输 PIN —— 不用切换' }
    Write-Host '  2) adb 覆盖安装（自动点 CONTINUE / 勾选 / INSTALL）'
    Write-Host ('  3) 装完{0}' -f ($(if ($lock.On -and -not $NoRestore) { '把免锁屏恢复成开启' } else { '保持密码锁屏' })))
    Write-Host '  4) 重新授予 WRITE_SECURE_SETTINGS、悬浮窗权限'
    return
}

if ($lock.On) {
    Write-Host '1) 先把免锁屏切回「密码锁屏」…' -ForegroundColor Cyan
    if (-not (Switch-NoLock)) { throw '免锁屏没能关掉，先手动关一次再重跑（否则安装会要华为账号密码）' }
    $lock2 = Get-LockState
    if ($lock2.On) { throw '免锁屏状态仍未关闭，已中止安装' }
    Write-Host '   已回到密码锁屏' -ForegroundColor Green
} else {
    Write-Host '1) 当前就是密码锁屏，直接安装（只需输 PIN）' -ForegroundColor Cyan
}

Write-Host '2) 唤醒并解锁屏幕…' -ForegroundColor Cyan
Sh 'svc power stayon true' | Out-Null
Sh 'input keyevent KEYCODE_WAKEUP' | Out-Null
Start-Sleep -Milliseconds 800
$locked = ((Sh 'dumpsys window' | Select-String -Pattern 'isStatusBarKeyguard=true' | Measure-Object).Count -gt 0)
if ($locked) {
    Sh 'input swipe 540 1800 540 500 250' | Out-Null
    Start-Sleep -Milliseconds 1200
    if ($Pin) {
        Sh "input text $Pin" | Out-Null
        Start-Sleep -Milliseconds 400
        Sh 'input keyevent 66' | Out-Null
        Start-Sleep -Seconds 2
        Write-Host '   已用 PIN 解锁' -ForegroundColor DarkGray
    } else {
        Write-Host '   >>> 请在手机上输入 PIN 解锁（安装界面在熄屏时点不到）' -ForegroundColor Yellow
        Start-Sleep -Seconds 6
    }
}

Write-Host '3) 覆盖安装…' -ForegroundColor Cyan
$beforeTime = Get-UpdateTime
& $Adb push $Apk /data/local/tmp/push_install.apk | Out-Null
Sh 'nohup pm install -r -t /data/local/tmp/push_install.apk > /data/local/tmp/push_install.log 2>&1 &' | Out-Null
Handle-InstallDialogs $beforeTime
$after = Get-Version
$afterTime = Get-UpdateTime
if (-not $after -or $afterTime -eq $beforeTime) {
    Write-Host '   ! 安装可能没完成，最后几行日志：' -ForegroundColor Yellow
    Sh 'cat /data/local/tmp/push_install.log' | Select-Object -Last 3 | ForEach-Object { "     $_" }
    throw '安装失败或未生效（lastUpdateTime 没变）'
}
Write-Host "   版本：$before -> $after（更新于 $afterTime）" -ForegroundColor Green

Write-Host '4) 处理免锁屏状态…' -ForegroundColor Cyan
if ($lock.On -and -not $NoRestore) {
    $cur = Get-LockState
    if (-not $cur.On) {
        Switch-NoLock | Out-Null
        $restored = Get-LockState
        Write-Host ('   已恢复免锁屏：{0}' -f $(if ($restored.On) { '开启' } else { '未生效（请在 App 里确认）' }))
    }
} else {
    Write-Host '   保持密码锁屏（未开启免锁屏）'
}

Write-Host '5) 补授权限…' -ForegroundColor Cyan
Sh "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS" | Out-Null
Sh "appops set $pkg SYSTEM_ALERT_WINDOW allow" | Out-Null
Sh "am start -n $pkg/.MainActivity" | Out-Null
Write-Host '完成。' -ForegroundColor Green
