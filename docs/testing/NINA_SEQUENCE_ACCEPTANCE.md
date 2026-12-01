# NINA sequence compatibility acceptance

## 2026-12-01 手机序列回归

- Android 14 模拟器的强制停止测试使用 12 张虚拟曝光。系统结束应用进程时，2 张 FITS 已落盘，第 3 张已派发。重启进入序列后，页面提示核查第 3 张，并生成 9 张补拍草稿。准备草稿到再次按开始之间，没有产生新会话或图像。
- 前台服务仪器测试覆盖 Activity 进入后台、本次通知停止本次会话、旧通知无法停止新的会话，以及结束时移除通知。运行环境为 API 34，长期锁屏耗电和厂商后台策略留待实机验证。
- 从 [N.I.N.A. 的 v3.2 回归序列](https://github.com/isbeorn/nina/blob/5160395/NINA.Test/Sequencer/Serialization/LegacySequences/v3.2/master-3.2-all-sequence-entities.sequence.json) 导入并导出，逐项比较 JSON 值、对象字段、数组顺序与引用均相同。这个用例验证文件读写，设备指令执行仍有能力边界。


本清单用于记录桌面 NINA、Android 真机与手机竖屏之间的序列兼容性证据。每次验收记录以下信息：

- 应用提交、APK SHA-256、签名证书指纹；
- 手机型号、Android 版本、屏幕分辨率、显示大小和字体缩放；
- NINA 版本、序列文件名和原始文件 SHA-256；
- 每个检查项的通过、失败或无法执行状态；
- 脱敏后的原始文件、导出文件、截图和日志位置。

## 自动化基线

### 2026-11-28 开发构建验收

本轮使用 Android 14（API 34、x86_64）模拟器和本机 N.I.N.A. 3.2.0.9001，Advanced API 版本为 2.2.15.2。桌面侧通过 `POST /v2/api/sequence/load` 加载序列，通过 `GET /v2/api/sequence/state` 读取解析结果。设备动作在 Android 模拟器中执行。

| 检查 | 实测结果 |
|---|---|
| JVM 回归 | 模拟器构建配置下，297 个测试类共 1,634 项全部通过，其中序列包 80 项。覆盖重复启动、曝光期间停止与跳过、条件超时、设备恢复后重试、结束区出错、写入失败、旧文件兼容和帧数计算。 |
| Android 仪器测试 | 9 项全部通过。覆盖竖屏编辑、桌面文件读写、工具页端到端拍摄、预览相机拒绝科学曝光、虚拟架台 GOTO 到位、连续拍摄及中断恢复。工具页生成的两张 FITS 各 158,400 字节，均通过 2,880 字节块对齐检查。 |
| 连续曝光与中断恢复 | 虚拟相机连续保存 120 帧。逐一核对文件名与清单后开始第二次拍摄，在至少 3 帧后取消运行作用域并重建运行器。测试构造了清单缺少最后一帧、清单引用已缺失文件、目录包含未写完临时文件三种情况。恢复数量与实际 FITS 数量一致，从 FITS 头找回了遗漏帧的滤镜和曝光时间。恢复后设备保持空闲。 |
| 竖屏拍摄入口 | 在 320 dpi 模拟器上使用 360 dp 和 412 dp 宽度，各覆盖 100% 和 200% 字体。四种配置均可从工具页启动序列，完成两帧拍摄并返回工具页。六层编辑器的自动化检查使用 360×640 dp 视口。 |
| 桌面原文件 → Android → 桌面 | 模拟器导入桌面 `test.json` 并导出新文件。两份 JSON 的全部字段、数组顺序及引用一致。Advanced API 重新加载后，三区、冷却和回温参数及整个 `Response` 与初次加载一致。原文件 SHA-256 为 `52d822af0af96b7065333d9bace07341fd201c8c8d870d288282ca8eb80faba7`。 |
| Android 拍摄计划 → 桌面 | 桌面识别开始导星、每帧抖动、2 次循环、0.5 秒 LIGHT 曝光、增益 180、偏置 10、2×2 合并和结束时停止导星。Ha 保存在 Android 文件与图像头中。桌面滤镜轮报告 `Connected=false`、可用滤镜为空，切换指令的 `Filter` 返回 `null`。实际槽位映射待联机核对。 |

本轮证据保存在本地 `bin/validation/sequence-enablement/`。N6 仍需使用实际设备验证连续曝光、掉线重连、架台停止、导星和中天翻转。下文的复杂桌面文件、真机屏幕与夜间观测项目保留各自的验收条件。

两个开发包的构建标识为 `main-eaac88aa7144-dirty`，版本为 1.0.13，构建号为 67。已用 apksigner 验证两个包的签名，证书 SHA-256 均为 `bc4b926780ae1826eb2b66c3c2bea99a546bac91f5bc9f6274547680cc86c374`。

| 开发包 | SHA-256 | 验证 |
|---|---|---|
| x86 / x86_64 模拟器 | `804a6010af2204fec41bcb71645bbc101c232b065d040619b6ae481ee5a154b5` | 交付包与完成 9 项仪器测试的安装包哈希一致。 |
| arm64-v8a | `ef5ae97174d4f4e813555a8560da9955ca7503582f1efd9c9b3cf5578400af0f` | 构建、签名与包内 ABI 已验证。硬件运行待 N6。 |

### ARM64 手机并装包与单目标验证

`Build.ps1 -NonCommercial -PhoneSequenceTest` 生成独立安装包，应用名为靛空台·序列测试，包名为 `com.indigo.mobileobservatory.sequencetest`。该包启用序列和实际设备适配器，数据目录与正式版分开。版本为 1.0.13-sequence，构建号为 67，最低 Android 版本为 8.0。APK 的 SHA-256 为 `fa59d07cd535f655cb8888227387ac47db559804b27808db584a16d9d0a8c42d`。

在支持 ARM64 转译的 Android 14 模拟器上先安装正式版，再安装上述 ARM64 文件。两个包同时存在。测试包冷启动成功，并从工具页进入了序列编辑器。相机未连接时，预检指出曝光缺少设备；继续启动后，序列暂停在曝光指令，计数为 0/1。停止操作返回已停止状态。

使用手机构建配置运行的 81 项序列 JVM 测试全部通过。新增 M31 单目标测试用虚拟设备执行同一条简单序列，覆盖制冷、GOTO、居中、自动对焦、开始导星、抖动、L 滤镜 3×30 秒、Ha 滤镜 3×60 秒和结束收尾。测试核对 6 张 FITS 的滤镜、曝光时间和 LIGHT 类型，以及停止导星、停跟踪、回温和关盖后的状态。曝光时长是模拟计划参数，虚拟设备使用加速计时。真实设备的指向精度、板解闭环、导星质量、持续长曝光与中天翻转仍需联机验收。

### 2026-11-28 序列手机包独立代码审查

CodexReview 审查编号为 `cr-20261128-171256-4563cc`。审查范围为 `main` 基线 `eaac88aa7144` 之上的序列变更。最终审查快照为 `bd161fd3089d`，包含 33 个文件。快照使用独立 Git 索引生成。APK 从共享工作区构建，工作区已有的 QHY 驱动修改不在此次序列审查范围内。Rust 专项检查确认范围中没有 Rust、Cargo 或 JNI 文件变更。

| 轮次 | 发现与处置 |
|---|---|
| 第一轮 | 修复 QHY 帧时钟单位导致的曝光超时和 FITS `DATE-OBS` 错误。流式相机以主机单调时钟检查收帧时序，以接收时刻减去曝光时间估算 UTC 开始时刻。单帧相机使用采集请求的 UTC 时刻。另修复抖动稳定判定过早的问题。 |
| 第二轮 | 修复 `IDENTITY` 导星算法在微小修正脉冲下的抖动超时。序列在连续三次测量均满足各轴残差和修正位移阈值、导星任务空闲时继续曝光。 |
| 第三轮 | 审查状态为 `completed`，剩余问题 0 项。审查快照也包含曝光与跟踪、导星命令互斥，以及 HFR 直接采样两项本地修复。 |

修订版为 `bin/Installer/sequence-reviewed/IndigoObservatory_sequence_phone.apk`，版本 1.0.13-sequence，构建号 67，SHA-256 为 `3aafd8ef4c5ff1b7a332fd3fc6f67563bf68c5485725ac11cbe7cf8f9e478331`。签名与旧序列测试版一致。在支持 ARM64 转译的 Android 14 模拟器上覆盖安装、冷启动后，已安装文件与交付 APK 的哈希一致。

手机配置的 1,640 项 JVM 测试全部通过，跳过 0 项。模拟器上的 7 项仪器测试全部通过，覆盖 120 帧虚拟连续采集、中断恢复、桌面原始序列文件往返和竖屏编辑。用于导入的桌面夹具是 N.I.N.A. 保存的 `test.json`。Advanced API 的 `sequence/state` 响应单独用于核对解析结果。原始审查结果、测试与签名记录位于 `bin/validation/sequence-enablement/codexreview/`。实体设备连续长曝光、板解居中、导星和中天翻转仍待联机验收。

### 命令与夹具

在桌面 N.I.N.A. 中打开测试用会话并启用 Advanced API 后，可以用以下命令加载 Android 导出的 UTF-8 文件并核对当前序列。加载操作会替换桌面当前打开的序列。

```powershell
$api = 'http://localhost:1888/v2/api'
$file = 'bin/validation/sequence-enablement/android-sequence.json'
$load = Invoke-RestMethod -Method Post -Uri "$api/sequence/load" -InFile $file -ContentType 'application/json'
if (-not $load.Success) { throw $load.Error }
$state = Invoke-RestMethod "$api/sequence/state"
if (-not $state.Success) { throw $state.Error }
$state.Response | ConvertTo-Json -Depth 64
```

执行以下命令：

```powershell
.\gradlew.bat testDebugUnitTest --tests "com.indigo.mobileobservatory.sequence.*"
.\gradlew.bat compileDebugAndroidTestKotlin -PemulatorTest=true -PsequenceEnabled=true
```

`NinaCompatibilityAcceptanceTest` 使用手写夹具
`app/src/test/resources/sequence/nina-retained-nodes.json`，覆盖复杂文件往返、表达式原文、`$id`/`$ref`、五层嵌套、循环计数、深层编辑、链接模板、外部脚本、连接、符号、圆顶、安全监视器、平场向导、开关和子帧 ROI。

`SequencePortraitUsabilityTest` 使用 360×640 dp 竖屏视口，滚动到第六层指令集，打开该层的添加面板，添加消息框，再滚动到结束区。连接 Android 设备后可单独执行：

```powershell
$env:ANDROID_SERIAL = '<device-serial>'
.\gradlew.bat connectedDebugAndroidTest `
  -PemulatorTest=true `
  -PsequenceEnabled=true `
  '-Pandroid.testInstrumentationRunnerArguments.class=com.indigo.mobileobservatory.ui.SequencePortraitUsabilityTest'
```

## 验收文件

在当前 NINA 版本中创建一份文件，至少包含以下结构：

1. 开始区：连接设备、打开圆顶、等待安全、外部脚本、符号定义。
2. 目标区：两个深空目标、智能曝光、两层循环条件、中天翻转触发器、抖动触发器。
3. 任一数值字段使用符号表达式，例如曝光时间 `ExposureSeconds * 2`。
4. 一个链接模板容器。
5. 一个平场向导节点。
6. 一个带明确 `X`、`Y`、`Width`、`Height` 和 binning 的子帧曝光节点。
7. 至少六层嵌套指令集，最深层包含一个普通曝光和一个保留节点。
8. 结束区：关闭圆顶或断开设备。

保留 NINA 生成的原始文件。手机和 NINA 每次保存均使用新文件名，便于逐步比较。

## NINA 到手机再回到 NINA

1. 在 NINA 中打开原始文件，确认全部节点、目标、条件和触发器可见。
2. 将文件复制到真机，通过应用的导入功能打开。
3. 检查预检列表：表达式和保留节点均有明确问题项；普通可执行节点不受这些问题项影响。
4. 展开每类保留节点，核对路径、名称、表达式、ROI 和厂商扩展字段。
5. 修改最深层普通曝光的时间，在同一层添加批注，保存并导出为新文件。
6. 用 NINA 打开手机导出文件，核对三区、两个目标、所有嵌套层级、条件、触发器和普通曝光修改。
7. 核对以下字段保持完整：
   - 所有保留节点的 `$type`；
   - 原始 `$id` 和指向它们的 `$ref`；
   - 表达式对象、`Definition` 和数值快照；
   - 外部脚本路径及参数；
   - 链接模板引用；
   - 平场向导参数；
   - 子帧 ROI 的 `X`、`Y`、`Width`、`Height` 和 binning；
   - 应用未识别的扩展属性和数组。
8. 在 NINA 中另存一次，再次导入手机，重复第 4 项和第 7 项。

通过标准：NINA 两次打开均无反序列化错误；应用修改的已知字段符合预期；上述保留字段逐项一致。

## 手机到 NINA 再回到手机

1. 在手机中新建高级序列，建立开始、目标、结束三区和至少三层嵌套。
   - 导出 JSON 中根节点包含全局 `Triggers`；开始、目标、结束三区只包含 `Items`，不包含区级 `Conditions` 或 `Triggers`。
2. 添加循环条件、智能曝光、中天翻转和抖动触发器，填写目标坐标与位置角。
3. 导出文件，在 NINA 中打开，核对结构、参数、图像类型、滤镜、增益、偏置和 binning。
4. 在 NINA 中添加一个外部脚本、一个链接模板和一个子帧曝光，另存为新文件。
5. 将新文件导回手机，确认新增节点出现，预检问题明确，原有手机节点仍可编辑。
6. 再次导出并用 NINA 打开，确认新增节点及其字段保持完整。

通过标准：两个方向均能连续完成打开、编辑、保存和再次打开；节点顺序、父子关系和参数保持一致。

## 表达式运行行为

1. 打开含 `ExposureSeconds * 2` 的文件，确认预检将对应节点标为含表达式。
2. 启动序列，确认运行到该节点时暂停，当前节点定位准确，提示包含表达式暂不支持的信息。
3. 点击跳过当前，确认后续普通曝光继续执行。
4. 保存并导出，确认表达式 `Definition`、表达式对象和数值快照保持完整。

通过标准：预检与运行时指向同一节点；跳过只影响当前节点；后续节点完成；表达式原文完整。

## 保留节点运行行为

按下表逐项执行。每项均在其后放置一个一秒普通曝光。

| 类别 | 代表节点 | 检查 |
|---|---|---|
| 圆顶 | `OpenDomeShutter` | 暂停、节点名准确、跳过后曝光执行 |
| 安全监视器 | `WaitUntilSafe` | 暂停、跳过后曝光执行 |
| 连接 | `ConnectEquipment` | 暂停、选择项字段保留 |
| 符号 | `Constant`、`Variable` | 暂停、名称和值保留 |
| 外部脚本 | `ExternalScript` | 暂停、路径和参数保留 |
| 链接模板 | `LinkedTemplateContainer` | 整个容器保留、跳过后同级节点执行 |
| 平场向导 | `AutoExposureFlat` | 暂停、直方图参数保留 |
| 子帧 ROI | `TakeSubframeExposure` | 暂停、ROI 与 binning 保留 |

通过标准：每个节点均可识别、保存和导出；运行时暂停；跳过后同级后续节点继续。

## 手机竖屏深层嵌套

分别使用 360 dp 和 412 dp 宽度执行，系统导航模式至少覆盖手势导航。字体缩放使用 100% 和 200%。

1. 打开六层嵌套文件，保持全部层级展开。
2. 点击全部折叠，确认嵌套内容隐藏且结束区可快速到达；点击全部展开，确认六层结构恢复。
3. 从顶部滚动到第六层，记录完整屏幕滑动次数。
4. 展开最深层普通曝光，依次编辑曝光、增益和 binning。软键盘显示时保存、折叠和添加入口保持可触达。
5. 在第六层点击添加指令，确认底部面板完整展开，搜索框、显示暂不可执行指令和结果列表可见。
6. 搜索并添加消息框，确认插入到第六层，面板关闭后仍停留在相邻位置。
7. 折叠第三层，确认其后代隐藏；再次展开并滚动到第六层。
8. 滚动到结束区并添加一条批注。
9. 启动序列，运行到深层节点时检查当前节点定位；手动滚动后检查返回当前节点入口。
10. 保存、退出页面、重新打开，确认展开状态、节点顺序和编辑结果。

通过标准：全部操作无需旋转屏幕；控件无重叠或截断；软键盘不会遮挡提交操作；添加面板无需二次拖动即可使用；最深层和结束区均可通过滚动到达。记录滑动次数，作为后续压缩树形布局的比较基线。

## 结果记录

| 项目 | 结果 | 证据或问题 |
|---|---|---|
| NINA → 手机 → NINA |  |  |
| 手机 → NINA → 手机 |  |  |
| 表达式预检、暂停和跳过 |  |  |
| 保留节点逐类运行 |  |  |
| 子帧 ROI 字段完整性 |  |  |
| 360 dp、100% 字体 |  |  |
| 360 dp、200% 字体 |  |  |
| 412 dp、100% 字体 |  |  |
| 412 dp、200% 字体 |  |  |
