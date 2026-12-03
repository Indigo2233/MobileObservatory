# 用 M45 模拟星空复测手机推镜

本例通过 Android 模拟器的后置相机输入一片坐标已知的星空。应用仍然从 Camera2 取帧、识星、解算并保存目镜对准点。固定星野适合检查操作流程，实镜支架偏移、手推中的振动和夜空曝光效果需另做现场测试。

## 启动和运行

从项目根目录运行以下 PowerShell 命令。使用能单独占用的 API 34 x86_64 测试 AVD，Android SDK 的 `emulator` 和 `adb` 应在 PATH 中。这里的 AVD 名称和端口可替换。

```powershell
$scene = (Resolve-Path 'app/src/androidTest/assets/push_to_m45_camera.png').Path.Replace('\', '/')
emulator -avd indigo-stacking-api34 -port 5584 -no-snapshot-load -no-snapshot-save -camera-back "imagefile:$scene"
```

等模拟器进入桌面后，在第二个 PowerShell 窗口运行。使用专用测试应用 ID，初始授予相机权限、关闭该应用的位置权限。

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest -PemulatorTest=true -PstellariumNonCommercial=true
$device = 'emulator-5584'
$pkg = 'com.indigo.mobileobservatory.emulatortest'
adb -s $device install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s $device install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s $device shell pm grant $pkg android.permission.CAMERA
adb -s $device shell pm revoke $pkg android.permission.ACCESS_FINE_LOCATION
adb -s $device shell pm revoke $pkg android.permission.ACCESS_COARSE_LOCATION
adb -s $device shell am instrument -w -r -e p0Camera2 true -e p0M45Sky true -e class com.indigo.mobileobservatory.ui.QuickAlignmentCamera2InstrumentedTest "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
```

这个用例从应用的星图进入目标库，选择 M45。初始没有地点或校准记录。试拍后确认目镜已居中，冻结相机画面并点选图像中心。这里用已知的星野中心代替人眼操作目镜。随后手动设置一个让 M45 和 M42 同时在地平线以上的地点，检查以下操作。

1. M45 接近中心时出现试找目镜的提示。将 Activity 退到后台，监测 Camera2 是否仍开相机。恢复到前台后仍是 M45，重新给出目镜提示之前须有一次新拍摄。
2. 点「没看到」重新定位，再从同一入口把目镜视场改为 1.5°。选择 NGC 1435（梅罗普星云）。它距这次试拍的光轴约 0.43°，在这个视场内。对星云点「没看到」，选择建议的附近亮星，按系统返回，应回到 NGC 1435。
3. 选择 M42。相机仍朝向 M45，箭头应显示约 40° 的剩余角距。打开放大星图后按系统返回，仍在 M42 的推镜任务。

测试包缓存保存实际界面。可检查 `sse-p0-merope-recovery.png` 中的恢复操作与 `sse-p0-m42-fullscreen.png` 中的全屏引导。测试从渲染后的恢复提示中采样文字与背景，要求对比度至少为 4.5:1。系统日志中的 `PushToVisual` 记录实测比值，`SseFieldWalk` 记录返回前台前后的 Camera2 使用情况。

## 输入图像

测试图的目标中心为 J2000 赤经 3.79 h、赤纬 +24.1°。用本仓库星表中的亮星做切平面投影，再为模拟器的取景旋转和缩放预补偿。1280 × 960 PNG 的单侧留黑是有意保留的相机输入布局。使用 Android Emulator 37.2.12、API 34 默认 x86_64 系统镜像核对。若其他虚拟镜头的焦距、视场或旋转不同，需按其 Camera2 实际输出核对取景。

星位取自 Astronexus HYG Database v4.1 的项目子集。该派生图按 CC BY-SA 4.0 提供。[项目星表说明](../../app/src/main/assets/THIRD_PARTY_HYG.txt) · [上游星表](https://github.com/astronexus/HYG-Database) · [许可](https://creativecommons.org/licenses/by-sa/4.0/)
