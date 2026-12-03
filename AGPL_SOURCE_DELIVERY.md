# Stellarium Web Engine 非商业版交付

本应用在 Android `WebView` 中运行 Stellarium Web Engine。当前固定上游版本：

`1fa2d3bbb19f66ebb0de6deed3090391497c8047`

上游许可证为 GNU Affero General Public License v3（AGPL-3.0）。

## 星图引擎来源

APK 使用的 `stellarium-web-engine.js`、`stellarium-web-engine.wasm`、许可证和
星表资源保存在 `app/src/stellarium/assets/stellarium/`，对应上述固定提交。
需要重新构建引擎时，从交付的 Stellarium Web Engine 源码包检出该提交，并按
上游 README 使用其声明的 Emscripten 工具链构建。发布时不得使用未记录提交的
引擎二进制文件。

本仓库在 `app/src/stellarium/assets/stellarium/` 中同时交付 Android 集成层的
`app.js`、`fov-position-angle.js`、`sky-tap.js` 和 `styles.css` 源码。星图短按识别、
目标选择/坐标刷新事件分离与视图恢复、独立有效光路跟随与过龄停止（保留拖动暂停、缩放及手指按下保护）、可保存的模拟地景显示与独立手机罗盘/陀螺仪浏览跟随、未设地点时禁用真实本地地平网格与光路跟随，以及视场四角投影与马赛克
构图、逐行/蛇形/逐列面板编号，以及渲染帧完成后的视场投影刷新属于该集成层；上述固定上游引擎二进制未作修改。

Android 集成层还会随选中的天体传递引擎给出的名称标识。推镜任务用这些标识区分月球、行星和固定坐标，自定义图心仍表示固定位置。

包含星图资源的正式构建命令为：

```powershell
.\Build.ps1 -Release -NonCommercial
```

该命令要求独立 release 密钥，并自动生成 APK 校验和与构建信息。

## 对应源码

GitHub Release 只上传 APK、SHA-256 和构建信息，不附带
`MobileObservatory_Source_*.zip` 或 `StellariumWebEngine_*.zip`。

每个 APK 的对应源码包括其构建信息中 `commit` 指向的本仓库提交（含 libusb
子模块与 `patches/libusb-android-fd.patch`、固定提交 `2b047d9` 的 MJSol'Ex
子模块），以及上文固定的 Stellarium Web Engine 上游提交。每个构建的源码标签
必须指向其构建信息中的 `commit`。
同一 Release 页面包含多个构建时，页面应分别链接各构建的源码标签。

需要离线打包时仍可执行：

```powershell
.\tools\Package-ReleaseSource.ps1
```

## 发布检查

- APK 内含 `THIRD_PARTY_STELLARIUM_WEB_ENGINE.txt`。
- APK 内含 `stellarium/LICENSE-AGPL-3.0.txt`。
- 构建命令包含 `-NonCommercial`，普通 OEM 构建不包含引擎资源。
- 引擎二进制对应上文固定提交。
- APK 的 SHA-256 与构建信息随发布提供。
- 保留上游版权与许可证声明。
- 对 APK 中其他第三方相机 SDK 的再分发条款逐项复核。

非商业分发仍受 AGPL 条款约束。当前 WebView/JavaScript Bridge 形成独立模块
边界；整个 APK 的许可范围、厂商 SDK 再分发条件和完整 Corresponding Source
范围应在正式发布前由熟悉自由软件许可证的法律专业人员复核。
