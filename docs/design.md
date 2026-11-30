本文档与 MidiCompanion 仓库 docs/ 同步维护,协议变更须两仓同时修订
# TinyMidiKeys + MidiCompanion 架构设计 v1.0

## 文档地图

| 章节 | 内容 |
| --- | --- |
| §1 | 总体架构与目标工作流(USB/WiFi 双传输、X Studio 文件导入工作流) |
| §2 | 仓库布局(两独立仓库;2.1 TinyMidiKeys / 2.2 MidiCompanion) |
| §3 | 电脑端技术栈(Python 3.14 + PySide6_Essentials,不引 mido) |
| §4 | 手机端二次开发范围 |
| §5 | 协议摘要(全文见 [protocol.md](protocol.md),spec_version 1.2) |
| §6 | 步进录入引擎(数据模型/和弦窗口 90ms/网格切分) |
| §7 | 卷帘 UI 规格(roll.py / app.py) |
| §8 | companion.py 入口契约(--selftest 门禁) |
| §9 | 缝合与许可出处登记表 |
| §10-§11 | 实测检查记录 / 风险与未验证项 |
| §12 | v2 迭代规格(12.5 X Studio 对齐 / 12.6 连接扩展 / 12.7 打包) |
| §13 | v3 迭代规格(13.2 随身钢琴 / 13.8 简谱导出 / 13.9 协议 v1.2 增量) |
| §14 | v4 迭代规格(14.1 工具栏 / 14.4 键盘美化缝合 / 14.5 四工具编辑器 / 14.9 发布) |

配套文档:

- 协议规范:[protocol.md](protocol.md)(主本,两仓同步维护)
- 简谱导出调研:[research/jianpu-export.md](research/jianpu-export.md)
  (§0 一句话结论:自写纯标准库转换器 + jianpu-ly 可选 PDF 后端)
- LMMS 二次开发评估:[research/lmms-evaluation.md](research/lmms-evaluation.md)
  (结论先行:不建议转 LMMS,继续自研)
- 蓝牙 BLE-MIDI 结论:本文 §12.6
- 副本:TinyMidiKeys/docs/ 下 design.md / protocol.md 各存一份(同步纪律见下)

> 本文档由架构设计阶段产出,存于 `MidiCompanion/docs/design.md`,并由仓库整理员
> 复制一份到 `TinyMidiKeys/docs/design.md`。配套协议规范见同目录 `protocol.md`
> (spec_version 见该文档头部,两仓库同步维护)。**副本同步纪律:TinyMidiKeys/
> 副本仅在文件头多两行出处说明,正文与主本逐字一致;每次修订后运行
> `diff MidiCompanion/docs/design.md TinyMidiKeys/docs/design.md`(protocol.md 同)
> 校验,差异应只剩该出处头**(v2 迭代轮已按此校验并同步,2026-11-30)。
> 两仓库均采用 **MIT** 许可(LICENSE 由仓库整理员生成)。

---

## 1. 总体架构与目标工作流

```
┌───────────────────┐  USB 线(USB-MIDI 1.0 外设模式)  ┌──────────────────────────┐
│ TinyMidiKeys      │ ── ch1 音符 + ch16 命令 CC ──▶ │ MidiCompanion (Windows)  │
│ (安卓 app,Kotlin) │                                │  · WinMM 唯一永久读者     │
│ 25 键触屏键盘      │ ◀── ch16 状态回显 + 心跳 ──── │  · 步进录入引擎           │
│ 控制条 = 遥控器    │      (midiOut → openOutputPort) │  · PySide6 钢琴卷帘       │
└───────────────────┘                                │  · 导出 .mid              │
                                                     └────────────┬─────────────┘
                                                                  │ 拖入
                                                                  ▼
                                                       X Studio(填歌词,人工)
```

用户工作流(已定):手机触屏弹音符 → 电脑卷帘实时显示 + 严格 1/xx 步进占位 →
导出 .mid → 拖入 X Studio 填歌词(歌词不在本方案内;X Studio 只导入音符不导入
歌词,已调研确认)。

关键系统约束(任务材料给定,全部实测):
- **宿主停止读取会卡死 Android USB-MIDI 管道**(X Studio 录完即失效,只能重枚举
  USB 恢复)→ MidiCompanion 必须**永久持握 midiIn 并持续读取**,是唯一读者;
- WinMM 一次只允许一个程序持有 MIDI 输入设备(本机 25H2 新栈实测多客户端可行,
  但这是红利不是前提,设计不依赖);
- 电脑可用 midiOut 打开同一设备的输出方向向手机发消息(实测 midiOutOpen 双开成功;
  shortMsg 空口投递未验证,见 protocol.md §10)。

与旧方案的关系:TinyMidiKeys/README.md 提到的 `tools/midi_bridge.py` + loopMIDI
保活桥是**历史方案**(本机无 loopMIDI,该 tools/ 目录也不存在——实测
`ls TinyMidiKeys/tools` → 不存在);MidiCompanion 以「自身永久持握设备」取代桥,
以「卷帘录入 + 文件导出」取代「直灌 DAW」,X Studio 走文件导入彻底绕开其
释放设备的行为。README 桥章节应标注为已被取代(留给实现者/整理员),并补充
面向用户的共存说明(评审建议):**在无多客户端红利的老 Windows 栈上,MidiCompanion
运行期间其他程序 `midiInOpen` 同一设备会失败——需先退出 MidiCompanion 再用
其他 DAW 直收手机;本工作流不要求 DAW 持设备(导 .mid 文件导入),通常无此需要**。

## 2. 仓库布局(用户已拍板:两个独立仓库)

不做 monorepo、不做版本绑死。两仓库各自独立 git 仓库、独立版本号、独立 CHANGELOG。

### 2.1 TinyMidiKeys/(安卓仓库,原地即根)

```
TinyMidiKeys/
├── app/
│   ├── build.gradle                  # 版本唯一来源:versionCode + versionName
│   └── src/main/
│       ├── AndroidManifest.xml       # landscape 锁定、uses-feature midi required=false(现状不动)
│       ├── java/com/fanqu/tinymidikeys/
│       │   ├── MainActivity.kt       # 界面装配/生命周期安全网(现状 + 控制条扩展)
│       │   ├── midi/MidiEngine.kt    # 发送 + 重连(现状 + 接收/队列化改造)
│       │   ├── midi/CommandLink.kt   # ★新增:协议编解码/握手/心跳(纯 Kotlin,可单测)
│       │   └── ui/PianoView.kt       # 多点触控键盘(★零改动)
│       └── res/…                     # layout/values 增补控件与文案
├── gradle/ gradlew* settings.gradle local.properties
├── scripts/                          # make_icons.ps1, midi_listen.py(现有)
└── docs/                             # design.md / protocol.md(整理员复制)
    └── README.md                     # 「桥」章节标注已被 MidiCompanion 取代
```

- 包名 `com.fanqu.tinymidikeys`、Gradle 结构**不变**(门禁契约)。
- 版本策略:`versionName` 语义化 `MAJOR.MINOR.PATCH`(协议 v1.0 配套发布
  `1.1.0`,versionCode 1→2);`versionCode` 单调整数递增,与电脑端无关。
- 构建链(环境实测存在):JDK17 `C:/Atian/JavaJDK/JDK17`(本机另有 JDK25,不可用于
  Android 构建)、Gradle 8.9 `.toolchain/gradle/gradle-8.9/bin/gradle.bat`
  (wrapper distributionUrl 指向腾讯镜像,gradle-wrapper.properties 实测)、
  SDK `.toolchain/sdk`(platforms;android-34 / build-tools;34.0.0)。
- `app/build.gradle:14-15` 现值 `versionCode 1 / versionName "1.0"`(buildTypes 在
  行 18,`dependencies {}` 空、行 34-35,kotlinOptions 行 28-30——行号实测 grep -n
  校正,评审指出原引用 17-19/28-30 已过时),零第三方依赖——保持零依赖,
  CommandLink 手写,不引 ktmidi。

### 2.2 MidiCompanion/(电脑端仓库,新建)

```
MidiCompanion/
├── companion.py          # ★唯一入口;BASE_DIR 常量;--selftest;GUI 启动
├── winmm.py              # WinMM ctypes 底座(常量/槽位以 .tmp-research/winmm_v10.py 实测为准)
├── link.py               # 协议:CC 编解码、心跳/序号/握手状态机(纯逻辑)
├── engine.py             # 步进录入引擎:网格/光标/和弦窗口/撤销(纯逻辑)
├── smf.py                # SMF 编解码:缝合 montyroll smf.py(MIT,SPDX 头保留)
├── roll.py               # PySide6 卷帘控件(QPainter 自绘)
├── app.py                # 主窗口装配:工具条/键盘列/标尺/力度条
├── requirements.txt      # PySide6_Essentials==6.12.0  shiboken6==6.12.0
├── docs/design.md        # 本文档(主本)
├── docs/protocol.md      # 协议规范(主本)
├── companion_log.txt     # 运行时追加写(字面量名,gitignore)
├── README.md  LICENSE(MIT,整理员生成)  .gitignore
```

模块分层纪律(保证 `--selftest` 可行):`link.py` / `engine.py` / `smf.py`
**只依赖标准库**、不 import PySide6 / winmm / Qt;时间戳、MIDI 字节都由调用方注入。
`winmm.py` 仅在 `sys.platform == "win32"` 分支加载 `ctypes.WinDLL("winmm")`。

- 版本策略:语义化 `MAJOR.MINOR.PATCH`,起点 `1.0.0`;与安卓版本号互不绑定,
  兼容性只由协议握手决定(protocol.md §6)。
- 协议兼容约定:任一端可先行升级——MAJOR 相同才启用命令集,MINOR 只增不改,
  未知 CC 忽略,feature bit 门控新特性;改动协议必须同一提交内同步两份
  protocol.md(见 protocol.md 头部铁律)。

## 3. 电脑端技术栈(最终决定)

**PySide6_Essentials 6.12 + ctypes WinMM + 缝合 montyroll smf.py,纯 Python。**

| 项 | 决定 | 证据 |
|----|------|------|
| GUI | PySide6_Essentials 6.12.0 | 本机已装,实测 `python -c "import PySide6, PySide6.QtWidgets"` → `PySide6 6.12.0`;Python 3.14.6 实测兼容(cp310-abi3 轮子);150% 显示缩放原生 per-monitor DPI aware;中文默认字体即 Microsoft YaHei UI |
| 卷帘绘制 | QWidget.paintEvent + QPainter,网格底缓存 QPixmap、音符/光标每帧叠加 | 调研实测基准:全量重绘(88 行 + 160 网格线 + 500 音符,1280×640)平均 1.19ms,余量充足,切网格/缩放直接全量重绘,不做脏矩形 |
| MIDI | ctypes 直调 WinMM(midiIn 永久持握 + midiOut 反向) | 探针 `.tmp-research/winmm_v10.py:16` 实测 `MIM_DATA=0x3C3`、回调槽位 5×c_void_p(v8 用 0x3FF/槽位错位是反例);midiInOpen/Start/Reset/Close、midiOutOpen(手机) 全部 rc=0(调研实测) |
| SMF 导出 | **缝合 `montyroll/smf.py`(MIT)为 smf.py**,零新增依赖 | 本人本轮实测:构造 format=1/division=480 + tempo 500000 + 4/4 + Note On/Off,`toBytes→parseBytes` 往返全部保真(命令与输出见 §10 检查记录);该模块纯标准库、406 行、写回未知事件原样保留 |
| 备选(不引入) | mido 1.3.3 | 本机已装可用,但引第三方依赖;且其 wheel Requires-Dist: packaging。若 smf.py 需求超预期再评估 |
| 排除 | MIDIUtil | 实测 `.research_pkgs/MIDIUtil-1.2.1/src/midiutil/MidiFile.py:23` 硬编码 `TICKSPERQUARTERNOTE = 960`,不支持 480PPQ,决定性排除 |
| 排除 | tkinter(150% 缩放模糊、Canvas 无双缓冲、重绘 25ms)、DearPyGui(维护模式+编辑器范式弱)、Tauri(需 Rust/Node ~10GB)、Compose Desktop(JVM 桌面链)、WPF(需 .NET SDK) | 调研逐项实测/评估 |

安装纪律(实测教训):必须走阿里云镜像
`python -m pip install -i https://mirrors.aliyun.com/pypi/simple/ PySide6_Essentials shiboken6`
(直连 PyPI 大文件 30 分钟 <18MB;清华镜像对该包返回 from versions: none)。
只装 Essentials(78MB),不装完整 PySide6 元包(多拉 ~300MB WebEngine/Addons)。

线程模型:midiIn 回调(winmm 线程)只 `queue.Queue.put`;Qt 主线程 QTimer(16ms)
排空队列 → 喂 engine → 更新卷帘;midiOut 句柄独立,1 Hz 心跳束 + 状态变化即发。
回调内绝不触碰 Qt 对象、绝不调用 WinMM API。

## 4. 手机端二次开发范围(逐条)

原则:保住已端到端验证的发送链路与多点触控;新增职责集中在 midi 层与控制条。

1. **新增 `midi/CommandLink.kt`**(纯 Kotlin,零依赖):
   - 字节流切帧:把 `onSend` 收到的原始字节按状态字节还原成完整消息、处理
     running status(思路参考 android/midi-samples 的 MidiFramer.kt,Apache-2.0,
     仅参考思路自行实现);
   - ch16 CC 解析 → 回调:onGridTarget(CC112)/onUndo/onRest/onAuditionToggle/
     onHeartbeat/onVersion/onFeature;未知 CC 一律忽略;
   - 版本/降级状态机:MAJOR 相同=全功能,不同=仅音符(protocol.md §6);
   - 心跳发送:HandlerThread 上 1 Hz 连发 CC117(seq 模 16)/CC118/CC119;
     失败计数置 CC117 bit4;bit5=键盘有活动音符信息位(电脑端 UI 指示
     「手机正在弹奏」,不参与协议判定,protocol.md §3.1)。
2. **`midi/MidiEngine.kt:122-147`(tryConnect 打开回调)**:`openInputPort(0)`
   成功后(行 130-135)追加 `opened.openOutputPort(0)`(返回 null 则容错降级:
   只保留发送,记录日志,不崩);`MidiOutputPort.connect(receiver)` 接到
   CommandLink 的 MidiReceiver;**onSend 在 binder 线程回调,只做轻解析**。
3. **`midi/MidiEngine.kt:183-192`(send 同步直发)**:改为**发送队列线程**
   (`LinkedBlockingQueue` + offer 超时),发送失败计数暴露给心跳;理由:宿主
   停读时 `MidiInputPort.send` 会阻塞/抛 IO,现在 noteOn 由 UI 触控线程直调
   (MainActivity.kt:145-151 → PianoView 触控),持 `synchronized(lock)`(行 184)
   卡死会冻结触控线程。队列化后 UI 线程永不阻塞,失败经心跳上报(protocol §5.4)。
4. **`midi/MidiEngine.kt:203-211`(closeLocked)**:同时关闭输出端口;断线路径
   (行 83-90 DeviceCallback.onDeviceRemoved、行 100-112 USB_STATE)通知
   CommandLink 置离线、停心跳。
5. **`MainActivity.kt`**:装配 CommandLink 状态 → 状态灯三色(绿=握手 ok /
   黄=版本不匹配降级 / 灰=心跳超时)+ 电脑 BPM 显示(CC103)+ 当前网格档显示
   (CC102);降级时横幅提示「电脑 vX.Y 与手机 vA.B 不匹配,仅音符模式」。
6. **`activity_main.xml`**:现有状态行(行 8-55,「状态行」注释起,含
   statusDot/statusText/btnPanic——行号实测 grep -n 校正)扩为**步进行**,左段
   新增:`[网格−][档位 1/8 ▾][网格+][撤销][休止][试听]`(1/8 为默认档,
   与 §6.1 一致,示意的按钮文案即初始值),
   原 Panic 与状态文字压缩右置;现有控制行(八度/延音/力度/通道,行 57 起)与
   键盘区(weight=1,约 75% 高)**不动**。档位按钮点击弹 GRIDS 十档 AlertDialog
   直选;± 按钮按本地回显档 ±1 发 CC112 绝对目标(clamp 0-9),乐观更新、
   CC102 回显校正。手机不在线时步进按钮置灰。
7. **资源**:strings.xml/colors.xml 增补(色板沿用 colors.xml 现值,黑白键色与
   电脑卷帘同源,见 §7.3)。
8. **`app/build.gradle:14-15`**:versionCode 1→2,versionName "1.0"→"1.1"。
9. **`ui/PianoView.kt`:零改动**。多点触控/滑动换键/力度映射(行 119-154、
   196-200)已验证,任何重写都是纯风险。音符通道:手机默认 ch1;用户若用通道
   选择器改通道,电脑按「任意通道音符都收、命令仅 ch16」处理,无冲突
   (Note On 状态字节 0x9x 与 CC 0xBx 可区分);**入库时归一化为 ch1**(§6.6,
   与导出规格一致);ch16 上的音符(0x9F/0x8F)按音符放行(protocol.md §1)。
10. **不改**:minSdk 23/targetSdk 34/manifest 锁横屏/零第三方依赖。

## 5. 协议摘要(全文见 protocol.md)

- 通道:ch1 音符(不变)+ ch16 命令(CC102-119,官方 Undefined 安全区;
  原 CC70-74/80-83 撞 GM2 Sound Controller / GP 5-8,已迁移);
- 手机→电脑:CC112 网格档目标(0-9 绝对值;**域外 10-127 接收端忽略不钳位**,
  protocol.md §3.1)/113 撤销/114 休止/115 试听开关/
  117 心跳(seq+发送失败标志 bit4+键盘活动信息位 bit5)/118-119 协议 MAJOR.MINOR
  (117-119=**存活集**,号码永久冻结);
- 电脑→手机:CC102 网格回显/103 BPM−40(1 BPM 步进)/104 心跳(seq+试听位)/
  105-106 协议版本/107 feature 掩码/108-111 保留(104-106=**存活集**,号码
  永久冻结;102/103/107=状态集,降级时可忽略且不参与在线判定);
- 心跳双向 1 Hz;**在线判定只看存活集**,任一成员缺席 3 s 判离线;序号模 16
  回绕比较,跳变→全量重同步;
- 版本握手内嵌心跳:MAJOR 同=全功能,异=降级仅音符;MINOR 纯加法,
  未知 CC 忽略;feature bit 门控。

## 6. 步进录入引擎(engine.py,纯逻辑可自测)

### 6.1 数据模型

- 音符 = `(startTick, pitch, velocity, lenTicks)`,存储分辨率 **480 PPQ**
  (SMF 导出直出,不需换算);
- `GRIDS = [1, 2, 3, 4, 6, 8, 12, 16, 24, 32]`,含义 1/x 四分音符,
  `gridLen(x) = 480 // x` tick;档位索引 0-9(= CC112/CC102 取值域),
  默认档 **1/8(索引 5)**;
- **光标 A**(entry cursor,tick 整数)= 下一个空闲格的左缘,也是视觉高亮竖线
  位置;**分配指针与视觉指针合一**(见 6.3);
- 小节/拍只是显示换算(tick↔bar/beat,拍号 4/4 固定,BPM 仅影响试听调度与导出
  meta,不影响 tick 存储);
- 撤销栈 + 重做栈,LIFO;每个可撤销操作记录 `aBefore`(操作前 A),undo 时
  恢复内容并把 A 恢复到该栈深时的值;**任何新 push(录入提交/休止/整格替换/
  鼠标编辑)清空重做栈**(标准 LIFO 语义,--selftest 断言依据)。

### 6.2 和弦窗口与群组(90ms,状态机)

电脑端以 **WinMM 回调时间戳 dwParam2**(自 midiInOpen 起的毫秒)为准,不用
Python 时钟(避免回调→队列→消费的延迟偏移)。

**群组模型(评审修订,消除「至多一个开放群组」与长按重叠示例的矛盾):**

- 引擎维护一个**未决群组(pending group)列表,可同时存在多个**:
  `{t0, notes: {pitch: velocity}, ended: set, target, lockedLen}`——长按未放的
  群组保持未决,不会被新群组覆盖或丢弃(这是长按重叠场景不丢音符的前提);
- **可加入的「窗口群组」至多一个**:NoteOn 时刻从未决列表**由新到旧**扫描,
  取第一个满足「①尚无任何音符结束(全持)」且「②`t − t0 ≤ 90`」的群组;
  没有则不存在窗口群组。①保证滑音(已发生 off)不再吸后续 on,②限定 90ms;
- **提交时机唯一规则:`NoteOff` 使某群组全部音符结束时,该群组立即提交**;
  部分 off(和弦错开松键)只标记 `ended`,不提交。

事件规则:

- `NoteOn(p, v, t)`:
  - `v == 0` → 按 `NoteOff(p, t)` 处理(MIDI 惯例 vel0=NoteOff;手机端现不会
    发出——`MidiEngine.kt:155` 与 `PianoView.kt:199` 均 coerce 到 1-127,
    此为对未来新增发送源的防御性规则);
  - 有窗口群组 → p 加入该群组(p 已在其中 → **忽略重复**,保留首个力度),
    窗口锚定其 t0 不延长;
  - 无窗口群组 → 开新未决群组 `{t0=t, notes={p:v}, ended={}, target=A,
    lockedLen=当前 gridLen}`,**同时 `A += lockedLen`**(打开即占格,§6.3)。
- `NoteOff(p, t)`:路由到**最旧的**满足「p 已按下且未结束」的未决群组
  (多群组含同 pitch 时按年龄排队,与手机双指同键的 on/off 配对数一致);
  无匹配 → **忽略**(陈旧 off);标记 ended;
  该群组全部结束 → **提交**:按 target 写入整组音符(等长 `len = lockedLen`),
  旧格内容若有 → 整格替换(§6.4),push undo,从未决列表移除。提交不动 A。

该模型对全部典型输入的行为(与状态机逐条一致,--selftest 断言依据):

| 输入模式 | 行为 |
|----------|------|
| 和弦(依次按下、都保持,间隔≤90ms) | 一格多音;**最后一个音松开**时提交整组(此前各 off 只标记结束,不提交;错开松键 C-E-G 先松 G → C/E 松开时才提交) |
| 滑音/glissando(手机滑动换键 = off+on 成对,PianoView.kt:128-141) | off 先到 → 单音群组全部结束立即提交为一格;且该群组已有 ended 不再吸后续 on;新 on 开新群组 → 每键一格。滑奏安全 |
| 琶音慢(间隔>90ms) | 各自开群组成格 |
| **长按重叠**(C 长按未放,窗口过期后继续弹旋律) | G1 保持未决不丢;后续各开新群组按占格顺序落位;C 最终松开时 G1 提交**落回打开时锁定的 target**(时间轴上位于最先) |
| 同音重复 <90ms 且未释放 | 合并(忽略重复 on),一格一音 |
| 同音重复 <90ms 但已释放 | off 使 G1 全部结束即提交,on 开新群组 → 相邻两格 |
| 快速连按旋律(staccato,先 off 再下一按) | 每音一格 |
| 双指同键(产生重复 on/配对 off,PianoView.kt:185-188) | 第二个 on 忽略;第一个 off 使群组提交;第二个 off 陈旧忽略 |

### 6.3 光标与占格

- 打开未决群组即 `A += lockedLen`(**打开即占格**):多个未决群组各占相邻格,
  提交顺序无关,时间轴不乱:
  例:G1@A0(长按)→ G2@A0+g → G3@A0+2g;G2/G3 先提交、G1 后提交,
  落位仍是 A0/A0+g/A0+2g(§6.2 长按重叠行的依据);
- **休止(空推进)**:`A += gridLen`,push undo(undo 恢复 A);未决群组存在时
  仍允许——群组 target 保持打开时锁定值,休止空洞落在其右侧(实际使用中
  休止不会与长按同时发生);
- 提交**不动 A**;A 单调(除显式定位/undo/切网格)。

### 6.4 单击定位与替换

- 单击主网格空白:`A = floor(clickTick / gridLen) * gridLen`(命中格左缘,
  向下取整保证确定性);**允许 A 回退**(回退录入);
- 目标格已有音符的下一次提交 → **整格替换**:删除旧格全部音符(旧内容进
  undo 记录),写入新组;
- 鼠标编辑(拖动/改长/右键删/框选删)同样 push undo,undo 恢复内容,A 不动
  (导航类操作不可撤销)。

### 6.5 切网格(实时切换不崩坏)

- 切换只影响两件事:**新音符长度**(= 新 gridLen)与**光标步进**;
- 已有音符一个字节都不动;
- 光标对齐:`A = (A // gridLen_new) * gridLen_new`(floor 到新网格边界,
  光标永远落在边界上、不悬在格中);
- **未决群组的 target 与锁定长度保持打开时的值**(跨切网格的长按不重排,
  极端边界,如实文档化);
- **占格碰撞(评审补充,非仅切网格路径)**:切网格 floor 对齐(本节)、单击定位
  回退(§6.4 允许 A 任意回退)与 undo 恢复 A(§6.1)都可能把 A 拉回到某未决
  群组 target 之上,
  此时新开群组的 target 会撞上未决群组即将提交的格、经 §6.4 整格替换静默删掉
  刚提交的组。规则:新群组占格前检查 target 是否与任一未决群组的
  `[target, target+lockedLen)` 重叠;重叠则 target 顺延到「被占群组 target +
  lockedLen」之后第一个未占用格,`A` 同步落到 `target + 新 lockedLen`;
  未决群组自身永不重排。以上三条 A 回退路径均可触发,--selftest 断言三条触发
  路径(切网格/单击定位/undo)的碰撞顺延;
- 手机 CC112 发目标档(发送前本地 clamp 0-9,属合法域内行为);电脑端**合法域
  0-9,域外值(10-127)一律忽略、不钳位**(protocol.md §3.1:保留域是未来
  MINOR 的扩展路径,钳位会误读新语义);电脑端网格下拉与 CC112 同一入口。

### 6.6 其他边界(完备清单)

- 同 pitch 重复 on(手机双指同键会产生,实测 PianoView.kt:185-188 两指同键
  各发一次 on):群组内合并为一音;
- off 迟到(群组已提交后才到):忽略;on 迟到(窗口过期):开新群组;
- panic 类场景:电脑端无音源状态,monitor 直通在离线时自动关;
- **音符通道归一化**:接收按「任意通道音符都收」(§4.9),**入库一律归一化为
  ch1**——导出规格 track2 = 全部 ch1 音符,两处规格由此闭合;ch16 上的
  0x9F/0x8F 音符按音符放行,绝不与命令混淆(判定命令只看状态字节 0xBF,
  protocol.md §1);
- 试听(feature bit1):按 BPM 调度从头播放已录入音符;实时监听(bit0):
  **任意通道音符(与入库同域,§4.9)+ CC64 延音 + CC123** 不等提交直接转发
  GS Wavetable(OUT[0],独占打开失败则关闭监听并提示——实测 GS synth midiOut
  第二开返回 MMSYSERR_ALLOCATED,软件音源独占)。转发域为何含任意通道:手机
  通道选择器(`MainActivity.kt:94-105`)可选到 16,入库照收(protocol.md §1),
  监听若仅限 ch1 会出现「录入可用但监听无声」的割裂;CC64 必须转发,否则手机
  延音踏板(`MainActivity.kt:65-71` 发 CC64)在监听模式下无声失效;其余 CC
  (含 ch16 全部命令)永不转发;
- **panic / 手机离线清理(评审补充)**:手机 `panic()`(八度切换/失焦/拔线,
  `MidiEngine.kt:176-181`)向全部 16 通道广播 CC123=0 + CC64=0。电脑端语义:
  任意通道 CC123 → 视为「所有按住音符结束」——全部未决群组立即按各自锁定
  target 提交(数据保全,音符不丢、不留永久占格),并在监听打开时向 GS 转发
  CC123+CC64=0 释放挂起音;CC123 是标准通道模式消息,不属于「未知 CC 忽略」
  (protocol.md §1);手机离线(心跳超时)未决群组同样全部提交 + GS
  All Notes Off——防止拔线瞬间长按留下永久占格与 GS 挂音;
- 自动滚屏:A 超出可视区跟随;横向无限滚动,纵向 Shift+滚轮;
- 导出:format1 / PPQ480 / track1 = tempo(默认 120)+ time_signature(4/4)
  meta(与 X Studio 默认对齐——本机 `Roaming/XiaoIce/X Studio3/Config/setting.ini`
  实测 `preferences_bpm=120、beat_x=4、beat_y=4`),track2 = ch1 音符(已归一化);
  tempo/time-sig 取自界面当前值。

## 7. 卷帘 UI 规格(roll.py / app.py)

### 7.1 布局(三段式,业界一致骨架)

```
┌────────────────────────────────────────────────────────────┐
│ 工具条 h40: [▶试听 Enter][撤销][重做] │ 网格下拉(1/1…1/32) │
│   [BPM 40-239 默认120][拍号 4/4 固定][导出 .mid] │ 手机:● v1.0 │
├────────────────────────────────────────────────────────────┤
│ 标尺 h24:小节号/拍号刻度(bar 线最亮、拍线次之、细分最暗)   │
├────────┬───────────────────────────────────────────────────┤
│ 键盘列 │ 主网格区:横向无限滚动;高亮竖线=光标A+当前格底色  │
│ w64px  │ 音符=主色圆角条;幽灵音=同色40%虚线(按下中/窗口内)│
│ 竖排   │ 音高范围 C2..C6(49 行)纵向滚动,默认居中 C4      │
│ C3-C5  │ 键盘列画满可见音域,C3–C5(手机区)加亮描边;点按试听│
├────────┴───────────────────────────────────────────────────┤
│ 力度条 h28(预留,首版可留白)                              │
└────────────────────────────────────────────────────────────┘
```

- 行高 16px;默认格宽:1/16 档 56px,Ctrl+滚轮指针锚点缩放 0.5×–8×;
- 键盘列与手机键盘 C3–C5(PianoView `DEFAULT_BASE_NOTE=48`,PianoView.kt:215)
  一一对齐;左下角低音(行业惯例)。

### 7.2 交互与快捷键(ask 固定五项加粗)

| 操作 | 行为 |
|------|------|
| **左键单击空白** | **定位光标**(floor 到当前网格格左缘,§6.4) |
| 左键单击音符 | 选中该音符(不动光标);拖动=移动(吸附,按住 Alt 临时不吸附);拖右缘=改长度(最小=当前网格长) |
| 左键拖空白 | 框选 |
| **右键单击音符** | **删除**(入 undo);右键框选=删选中 |
| **空格** | **休止/空推进**(§6.3)。⚠️ 有意偏离行业「空格=播放」惯例:本工具休止是高频操作;试听改为 Enter(README 注明偏离) |
| **Backspace** | **撤销**;Ctrl+Z 同效;Ctrl+Y / Ctrl+Shift+Z 重做。Backspace 不兼任删除(Delete=删除选中) |
| **滚轮** | **横移**;Shift+滚轮=纵移;Ctrl+滚轮=缩放(指针锚点) |
| Enter | 试听播放/停止(从头,BPM 调度) |
| 方向键 | ←/→ 光标 ±1 格;↑/↓ 有选中移音符 1 格、无选中移光标行;Ctrl+↑/↓ 选中音符八度移 |
| Ctrl+A / Esc | 全选 / 取消选择 |
| Delete | 删除选中 |
| 1 / 2 | 选择工具 / 画笔工具(鼠标手动画音符,长度=当前网格,与步进录入并存) |

### 7.3 配色(深色;黑白行对比刻意拉大——对比不足是卷帘软件用户最常见抱怨)

| 元素 | 色值 |
|------|------|
| 白键行底 / 黑键行底 | `#202225` / `#141416` |
| 八度 C 横线(加粗) | `#4A5058` |
| 小节线 / 拍线 / 细分线 | `#3E444C` / `#33383F` / `#272B31` |
| 音符块 / 描边 | `#5B8DEF` / `#7FA8E0`,圆角 3px |
| 幽灵音(按下中/和弦窗口内) | 同色 40% 透明 + 虚线描边 |
| 光标竖线 + 当前格底色 | `#E8B84B` / 同色 12% |
| 选中描边 / 标尺与键盘文字 | `#FFFFFF` / `#C8CDD6` |

手机端黑白键色板(`PianoView.kt:218-221`:白 `#F3F1EC`、黑 `#17191F`、
按下 `#7FA8D9`/`#4C8DFF`)与电脑卷帘保持同一观感映射:手机白键↔电脑白键行、
手机黑键↔电脑黑键行、按下蓝 ↔ 光标/音符蓝。

### 7.4 手机端控制条(布局如 §4.6)

`[网格−][1/8 ▾][网格+][撤销][休止][试听][●BPM]…[状态灯/文字][Panic]`
—— 示意中的 1/8 即默认档(§6.1,索引 5),非版式占位;
档位±分列防单手误触;撤销/休止居拇指热区;试听带 on 态底色;
状态灯三色语义见 §4.5;电脑离线时步进按钮置灰(仅音符模式)。

## 8. companion.py 入口契约(门禁)

```python
BASE_DIR = "C:/Users/fanqu/Desktop/MIDI/MidiCompanion"   # 字面量常量
LOG_PATH = "C:/Users/fanqu/Desktop/MIDI/MidiCompanion/companion_log.txt"  # 字面量名
```

- 日志:**字面量名追加写**(每行时间戳 + 事件;设备开闭、心跳失步、降级、导出)。
  写文件遵循本机 Mimosa 安全钩子约束:不用 `open(<参数派生变量>)` 写法,
  用字面量路径常量;
- `python companion.py` → GUI(PySide6 主窗口 + MIDI 线程);设备缺失时进入
  「无设备待机」(UI 可用,轮询热插拔);
- `python companion.py --selftest` → **纯逻辑自测,退出码 0=通过**:只 import
  link/engine/smf(不 import PySide6/winmm),断言覆盖:网格换算与切网格光标
  对齐、和弦窗口状态机(和弦含错开松键=最后 off 提交、滑音、同音重复、连按、
  **长按重叠=多未决群组提交顺序与落位**、占格碰撞顺延(切网格回退/单击定位
  回退/undo 恢复 A 三条触发路径)、替换、休止、
  undo/redo 含重做栈清空、vel0=NoteOff)、协议编解码(seq 回绕、未知 CC 忽略、
  **MAJOR 降级时存活集仍判定在线**、feature 门控、**CC112 域外值忽略不钳位**、
  CC123=全音结束触发未决群组提交)、SMF 往返(临时文件在系统
  临时目录,字面量路径);
- 导出对话框默认目录 `C:/Users/fanqu/Desktop`(X Studio setting.ini 实测的
  MIDI 导入/导出路径,拖入即用)。

## 9. 缝合与许可出处(design 层面登记)

| 来源 | 许可 | 用法 |
|------|------|------|
| `acscpt/montyroll` `montyroll/smf.py`(406 行,本机副本 `.research_pkgs/montyroll-0.5.0/`) | MIT(wheel METADATA 实测 `License: MIT`) | **直接缝合**为 MidiCompanion/smf.py:保留 SPDX 头(`SPDX-License-Identifier: MIT`、`SPDX-FileCopyrightText: 2026 Heisenberg (acscpt)`)并追加出处注释(源 commit/版本 0.5.0) |
| `android/midi-samples` MidiFramer/MidiDispatcher | Apache-2.0 | 仅参考思路,CommandLink.kt 自行 Kotlin 实现;如引用注释保留归属 |
| `philburk/android-midisuite` MidiTools | Apache-2.0 | openOutputPort 接收方向/生命周期参考 |
| OpenMPT `View_pat.cpp`(TempEnterNote 5520 行起、Chord autodetect 5580-5607) | BSD-3-Clause | 仅参考步进录入/和弦窗口**交互思路**,不搬代码 |
| FamiStudio `PianoRoll.cs`(Snap/Resize 状态机) | MIT | 仅参考吸附/拖拽手感思路,不搬代码 |
| win32midi(winmm ctypes 骨架) | BSD-3-Clause | 参考结构;实际常量/槽位以自写探针 winmm_v10.py 实测为准 |
| 四大卷帘 UI 惯例(FL/Cubase/Cakewalk/SynthV 官方手册要点) | — | §7 交互/配色依据(调研记录) |

GPL 项目一律只参考思路不碰代码(本设计未引用 GPL 来源)。

## 10. 本轮实测检查记录(架构设计 ask 内本人执行)

1. `python --version` → `Python 3.14.6`;`python -c "import PySide6, PySide6.QtWidgets"` →
   `PySide6 6.12.0`;`python -c "import shiboken6"` → ok;mido 可 import(已装,不引入)。
2. 工具链存在性:`ls C:/Atian/JavaJDK/JDK17/bin/java.exe`、
   `.toolchain/gradle/gradle-8.9/bin/gradle.bat`、`.toolchain/sdk/platform-tools/adb.exe`、
   `.toolchain/sdk/platforms` → 均存在(android-34)。
3. `grep -n "ticksPerQuarterNote|quarter" MIDIUtil-1.2.1/src/midiutil/MidiFile.py` →
   第 23 行 `TICKSPERQUARTERNOTE = 960`(480PPQ 不可用,排除依据)。
4. montyroll smf.py 往返(命令 `python -I` + sys.path 注入):构造
   format=1/division=480/tempo 0x07A120(120bpm)/4/4/两音 Note On-Off →
   `toBytes → parseBytes` → header `1 480 2 tracks`、事件 tick/status/data 全部
   保真、tempo=500000、timesig=[4,2,24,8] → **ROUNDTRIP OK**。
   (首轮断言失败系本人测试输入把 meta type/length 字节混入 payload,
   更正输入后通过——库行为正确,Event.data 定义见 smf.py:39-54。)
5. 探针演进核对:`.tmp-research/winmm_v8.py:16` MIM_DATA=0x3FF(错误)vs
   `winmm_v10.py:3,16` 实测 `MIM_OPEN=0x3C1, MIM_DATA=0x3C3`、回调 5×c_void_p
   槽位(hMidiIn, wMsg, dwInstance, dwParam1, dwParam2)。
6. 源码行号核对:Read MidiEngine.kt / MainActivity.kt / PianoView.kt 全文 +
   activity_main.xml / AndroidManifest.xml / app/build.gradle / README.md。
7. (评审修订轮)行号校正:`grep -n "versionCode\|versionName\|dependencies\|kotlinOptions\|buildTypes" TinyMidiKeys/app/build.gradle`
   → `14: versionCode 1`、`15: versionName "1.0"`、`18: buildTypes`、
   `28: kotlinOptions`、`34: dependencies`;
   `grep -n "状态行\|控制行\|statusDot\|btnPanic\|PianoView" .../res/layout/activity_main.xml`
   → `8: <!-- 状态行 -->`、`20: statusDot`、`41: btnPanic`、`57: <!-- 控制行 -->`、
   `171: PianoView`。原稿引用的 17-19 / 28-30 / 15-56 据此全部更正。

## 11. 风险与未验证项(如实)

1. **电脑→手机方向未验证**(protocol.md §10):手机端接收代码未写;调研曾实测
   向手机 midiOutShortMsg 返回 rc=11(向 GS synth rc=0),根因未定位。
   实现期第一步就是端到端联调;降级方案已定:回显失效时手机降级纯本地控制,
   主工作流(手机→电脑)不受影响。
2. GS Wavetable 是软件音源独占(midiOut 第二开 MMSYSERR_ALLOCATED,实测):
   monitor 直通须独占打开 OUT[0],失败即禁用监听并提示,不得反复重试。
3. WinMM 独占纪律:伴生程序唯一永久读者是安全基线;25H2 多客户端实测成立但
   不作为设计依赖(老 Windows/驱动可能仍独占)。共存用户指引见 §1(README
   需写明:伴生运行期间其他程序 midiInOpen 会失败,先退出 MidiCompanion)。
4. Python 3.14 生态较新:后续新增第三方包先 `pip install --dry-run` 确认
   cp314/abi3 轮子存在;一律走阿里云镜像。
5. 和弦窗口 90ms 为定稿值;若联调发现手机触控→WinMM 抖动导致和弦误分格,
   调整区间 80-120ms 属 MINOR 参数变化(不改协议)。
6. X Studio 只导音符不导歌词——歌词流程明确不在本方案内(用户已定)。

---

## 12. v2 迭代规格(2026-11-30 定稿)

> **范围**:用户实测反馈驱动的第 2 轮迭代(诉求编号 R1-R11)。基线 = v1.0 已真机
> 验证的 USB 双向协议、步进引擎与卷帘(§1-§11 不变)。
> **版本矩阵**:协议 spec_version **1.0 → 1.1**(MINOR+1,为何不升 MAJOR 见
> §12.9);MidiCompanion **1.0.0 → 1.1.0**;TinyMidiKeys **1.1(versionCode 2)→
> 1.2(versionCode 3)**。本轮代号 "v2" 指**设计迭代轮次**,不是协议 MAJOR——
> 协议按铁律只允许 MINOR 增量(见 §12.9 的论证,任务书"升 v2"按
> "协议版本握手按既有规范"约束执行)。
> **行号引用**:除注明外均为 2026-11-30 本轮对两仓库工作区 Read/grep/sed 实测;
> 少数标注(盘点)的条目来自上一轮盘点结果(已抽查核对其关键行)。
> **调研支撑**:WiFi/蓝牙/音源选型与 UDP 真机实测记录(本轮调研,实测数据已并入
> §12.6)、简谱导出 `docs/research/jianpu-export.md`、LMMS 评估
> `docs/research/lmms-evaluation.md`(只调研不实施,§12.8)。
> **验收标准**:每节末附可执行检查点,§12.10 为汇总索引;联调顺序建议
> §12.1 → §12.2-12.4 → §12.5 → §12.6 → §12.7。

### 12.0 实现轮落地清单(评审第三轮新增;设计轮产出 = 本文档,代码未改)

**状态如实声明**(评审员第三轮 git status 核实,与本设计轮一致):v2 全部代码
改动**尚未落地**——R9(app.py:82-84 is_open 早退仍在、winmm.py:190-194 无
invalidate()、输出方向 app.py:126-127 / :169-177 / :660-662 未修)、R3(无
ensure_gs,grep 0 命中;文案 app.py:429-431 未改;试听/预览仍发 ch1)、R5
(MainActivity.kt:182 未修)、R6/R7/R8 剩余项均未动。**本 ask(迭代设计轮)的
产出物是设计文档;代码落地与 §12.1-R9 验收 1-5、§12.4 验收的执行属实现轮与
联调轮**,按下表清单直接施工(行号 = 评审员第三轮核验 + 本轮复核合并):

| 项 | 文件:入口(实测) | 改动 |
|---|---|---|
| R9 输入 | app.py:82-84;winmm.py:190-194 | 去 is_open 早退 → 健康校验;新增 invalidate() |
| R9 输出 | app.py:126-127 / :169-177 / :653-663 | attach 早退改校验;心跳连续 2 次失败 → close + 按名重开 |
| R3 | app.py:153-170(封装 ensure_gs)/ :425-439 / :429-431 文案 / :524-528 | 惰性开 GS + 文案改 + 预览前置 ensure |
| M4(§12.4-3) | app.py:241 / :243 / :260-263 / :437 / :639 / :566 / :621-625 | Audition 全轨 ch2 化 + stop 去 gs_all_notes_off;monitor 关/离线 = 先 stop 再 _send_all_notes_off_all |
| R5 | MainActivity.kt:182 | GRIDS.indices.map { gridLabel(it) } |
| R2 | PianoView.kt onDraw(:92-117)/ rebuildGeometry(:75-90) | 白键全标注 + 黑键 C#4(阈值 40dp) |
| R6 | roll.py:471-525;engine.py:21;app.py:56-57 / :339;CommandLink.kt:90 / :93 / :102 + 头注释;companion.py 自测构造(:271-:659) | 见 §12.5 影响清单 |
| R7 | 新增 udp_link.py / UdpLink.kt;AndroidManifest 补 INTERNET | 见 §12.6 / protocol.md §9 |
| R8 | companion.py:26-31;assets/make_ico.py(未建);README(无 netsh 命令) | 见 §12.7(评审提醒勿漏) |

实现轮完成后按 §12.10 验收索引逐条执行。§12.7 验收 1(换目录启动)在
BASE_DIR(companion.py:26-30)/ APP_VERSION(:31)/ make_ico.py / README 落地前
不可达(评审第三轮实测:dist --selftest exit 0 ×2、build_exe.bat 仓库根重跑
exit 0,均为 v1.0.0 产物基线,与 §12.7 记载一致)。

### 12.1 缺陷修复(本轮必修:R5 / R9)

#### R5:手机点击 1/xx 档位显示控件必崩

- **现象**(用户实测):点击卷帘控制行的档位显示控件(非 ± 按钮)应用崩溃。
- **根因**(已静态定位,无需 logcat):`MainActivity.kt:182`
  `val labels = CommandLink.GRIDS.map { CommandLink.gridLabel(it - 1) }.toTypedArray()`
  —— `it` 遍历的是 GRIDS 的**分母值** `[1,2,3,4,6,8,12,16,24,32]`(CommandLink.kt:89),
  `it-1` 却被当作**下标**传给 `gridLabel`(CommandLink.kt:102
  `fun gridLabel(index: Int): String = "1/${GRIDS[index]}"`)。分母 12/16/24/32 →
  下标 11/15/23/31,超出 `GRIDS.size=10` → `ArrayIndexOutOfBoundsException`;
  异常发生在构造 labels 数组阶段、`AlertDialog.show()` 之前,故点击必崩
  (入口 `MainActivity.kt:89 lblGrid.setOnClickListener { showGridPicker() }`)。
  附带缺陷:即使不崩,分母 6/8 也会被错标成 "1/8"、"1/16"(把稀疏分母当稠密下标)。
- **修复**:`CommandLink.GRIDS.indices.map { CommandLink.gridLabel(it) }.toTypedArray()`;
  `link.onGridPick(which)`(CommandLink.kt:327-332)的 which 本就是弹窗条目序号 =
  GRIDS 下标,无需改。标签文案随 §12.5 的音符时值命名表同步替换。
- **验收(手机)**:
  1. 装新版 debug 包(构建命令见 §2.1),USB 在线时点 1/xx 显示控件 → 弹出 10 项
     直选列表,**不崩**;
  2. 逐项选择 → 电脑网格下拉与手机回显(CC102)同步;± 按钮与域外忽略路径
     (protocol.md §3.1)不回归。

#### R9:USB 重枚举后 WinMM 输入句柄僵死

- **现象**(用户实测,上轮遗留):手机 USB 重枚举后电脑端收不到任何输入,只能重启进程。
- **根因**(已定位):`app.py:82-84` `poll_devices` 开头
  `if self.midi_in.is_open: return` 早退;`winmm.py:190-194`
  `is_open = handle is not None` 只查内存句柄;重枚举时 `MIM_CLOSE` 回调不触发
  (用户实测),于是现有兜底链(`app.py:109-110` 入队标记 → `_drain`
  app.py:538-543 → `close_input` app.py:113-118)整条死路,句柄永不重开。
- **修复**(轮询改校验设备数量/名称,不依赖 is_open;所需原语
  `midi_in_count`/`midi_in_names` 已备好于 winmm.py:136-152):
  1. `poll_devices`(1 s 轮询,app.py:374-377,POLL_MS=1000 app.py:51)去掉
     is_open 早退,改为**健康校验**:`names = winmm.midi_in_names()`;健康 ⇔
     `len(names) > 0 and self.in_name in names`(in_name 记录于 app.py:70/90);
  2. 不健康 → 日志 `midiIn stale (re-enum?), in_name=…` → winmm.py 新增
     `invalidate()`:`midi_in.close()` 尽力调用(rc 忽略)并强制 `handle=None`,
     随后同一 tick 内按名称优先重开(`names.index(self.in_name)`,查不到则 dev 0);
  3. **输出方向同修(评审 M2)**:midiOut 句柄与 midiIn 同属被替换的 USB 设备
     实例,重枚举后同样失效且现状永不自愈——`attach_phone_out` 在
     `phone_out.is_open` 时早退(app.py:126-127),`send_phone` 只计失败
     (app.py:171-177),`_heartbeat` 失败仅写日志(app.py:660-662),无任何重开
     路径 → 重枚举后心跳/CC102/CC103 回显发不出去,手机按 ALIVE_TIMEOUT_MS
     2.5 s(CommandLink.kt:97)判电脑离线、卷帘控制行隐藏,遥控全失效。规格:
     phone_out 健康校验 = 轮询时 `winmm.midi_out_names()` 不含原设备名,或心跳
     连续 2 次发送失败 → `phone_out.close()` + 按 `find_out_device(in_name)`
     重开(重开目标仍以输入设备名为锚,与 attach 现状一致 app.py:129-132;
     原语 midi_out_names/find_out_device 已备好于 winmm.py:155/168);
  4. **重开护栏(评审建议采纳)**:无设备时(`midi_in_count() <= 0` / 输出枚举
     为空)跳过重开、仅在状态翻转时记一条日志(保留 app.py:84-85 现状
     `num <= 0` 早退语义),防每秒 open failed 刷屏 companion_log.txt;
  5. 关闭/重开只发生在 Qt 定时器线程(与现状一致),WinMM 回调线程纪律不变
     (protocol.md §8);绝不因修复引入"释放设备"的新路径——设备仍在时永久持握
     原则(§1)不破;
  6. `preferred_in_id` 语义保留。
  (M2 的输出方向僵死为同一根因的代码路径推断,本轮未真机复测,如实标注——
  验收第 5 条即为此而设。)
- **验收(两端联调)**:
  1. 手机 USB-MIDI 模式连接、companion 运行、音符正常入库(基线);
  2. 手机切走 USB 模式再切回(MIUI:`svc usb setFunctions`,单一 midi 自动带 adb)
     → **3 s 内**日志出现 stale + reopen 行,弹琴音符重新入库,无需重启进程;
  3. 完全拔线 → 状态离线(protocol.md §5.3 清理语义照旧);重插 → 自动重开;
  4. USB 全程不动时行为零变化(回归门);
  5. **重枚举后输出方向恢复(评审 M2)**:步骤 2 重枚举后,手机卷帘控制行
     3 s 内重新出现(电脑心跳恢复可达),电脑改网格 → 手机 1/xx 显示随 CC102
     回显更新;拔线期间日志无逐秒刷屏(护栏生效)。

### 12.2 电脑端卷帘 UI(R1)

改动点全部在 roll.py/app.py(行号为 2026-11-30 实测):

1. **键盘列加大 + 全音名**(用户诉求;X Studio 的 C-only 惯例被 ask 显式覆盖):
   - `KEY_W` 64→80(roll.py:22;X Studio 键盘列约 78px/1707px 截宽);
   - 白键逐键标注「音名字母 + 八度号」(C4/D4/E4/…,八度约定 `pitch//12-1` 与现状
     一致,roll.py:180);
   - 黑键同样标注(`C#4` 式,ASCII `#`),字号约白键的 0.75×,黑底用提亮灰
     (建议 0xFF9AA0AA);若实现时拥挤,允许常量 `SHOW_BLACK_LABELS = False` 一键关
     (白键全标注为硬性验收项,黑键标注为可选);
   - 绘制入口:`_ensure_bg` 键盘列段 roll.py:164-182(现状仅 `pitch % 12 == 0` 时
     标 "C{oct}",roll.py:177-181,Segoe UI 7 号)。
2. **键盘列随滚动跟随(根因修复)**:`_ensure_bg` 的 QPixmap 缓存键只含
   `(width, height)`(roll.py:145-146),scroll_x/scroll_y 被烘焙进背景——滚轮
   纵移(roll.py:465-466)与 follow_cursor(roll.py:127-139)改滚动后背景全是
   陈旧像素,这就是「卷帘键盘不跟随滚动」的直接根因(盘点与本轮读码一致)。
   **修复:缓存键加入 `(scroll_x, scroll_y)`**;全量重绘实测 1.19ms(§3),预算
   充足;键盘列改每帧绘制亦可,验收不看实现。
3. **垂直滚动条**:主网格区右缘加 QScrollBar,与 scroll_y/max_scroll_y 双向同步
   (滚轮/拖拽/follow_cursor 更新滑块;拖滑块更新 scroll_y 并重绘);水平滚动条
   列 P2(滚轮横移已有,roll.py:468-469)。样式参照 X Studio 双轴滚动条。
4. **垂直自动跟随与手动滚动冲突的仲裁(评审 M5,必读)**:现状 follow_cursor 在
   locate/undo/redo/rest/方向键后都把 scroll_y 拉回编辑行居中(roll.py:135-138),
   而手动 Shift+滚轮纵移(roll.py:464-465)不抑制跟随——用户手动滚到别的音区看
   内容,下一次空格/撤销/单击定位立即被拽回;v2 新增拖滚动条路径后冲突面更大。
   规格:RollView 新增 `suppress_follow` 标志——**置位**:手动纵向滚动(Shift+
   滚轮、拖垂直滚动条);**解除并跟随**:录入提交(和弦 commit)/休止/撤销/重做/
   切网格这类改变数据或光标格位置的操作;**不解除(纯导航不拽)**:←/→ 定位、
   ↑/↓ 移行、单击空白定位。follow_cursor 的横向跟随不受该标志影响(横向维持
   现状语义)。此条让验收第 6 条可客观判定。
5. **resize 全适配**:新增 `RollView.resizeEvent`:重钳 scroll(roll.py:122-125
   `_clamp_scroll` 已有)、失效背景缓存、update();不允许越界绘制/滚动区错位
   (现状无任何 resizeEvent,MainWindow.resize(1280,760) app.py:281,实测)。
6. **工具栏统一**(用户诉求「按钮大小不一」):现状 app.py:299-357 文本 QAction
   (新建/打开/保存/撤销/重做/休止/导出 MID)与 QCheckBox(监听)/QPushButton
   (试听)/QComboBox/QSpinBox 混排、无任何尺寸统一(实测;全文件仅
   app.py:313-314 一处 setShortcut、app.py:714-717 _make_label)。改为:
   动作类统一 QToolButton(固定高 28、min-width 一致、统一 QSS 含 hover 态),
   监听/试听改 checkable QToolButton,下拉/SpinBox 固定高 26;分组加分隔线
   (文件 | 编辑 | 监听/试听 | 网格 | BPM | 拍号 | 导出 | 手机状态),
   对齐 X Studio「等尺寸钮 + 组间竖分隔线」惯例。
7. **细节打磨**:配色沿用 §7.3 色板;间距统一;悬停态 QSS;整体对照 X Studio
   截图观感。行底色双灰/C 粗线/标尺刻度/右键删音等已定版项不动。

**验收(电脑,可执行)**:
1. 纵向滚轮 → 键盘列音名与行底色逐像素跟随,无残影(旧版必现的错位消失);
2. 连续录入使编辑行越过视口上下缘 → 键盘列与视口自动跟随(follow_cursor 路径,
   roll.py:127-139);
3. 窗口从 1280×760 拖到极小/极大 → 无越界、无错位,滚动自动钳位;
4. 工具栏全部控件等高(目测 28px 档),悬停有反馈;
5. 每个白键可见「字母+八度」标注(黑键标注按实现开关,不强制);
6. **跟随仲裁(评审 M5)**:手动滚到低音区后按空格(休止)→ 视口自动跟随回
   编辑行;手动滚离后按 ←/→ 或单击空白定位 → 视口**不**被拽回(suppress_follow
   状态可判定);拖垂直滚动条到底再录入提交 → 跟随恢复。

### 12.3 手机端琴键全音名(R2)

- 现状(实测):PianoView 白键仅 `i % 7 == 0` 画 "C{oct}"(PianoView.kt:102-109),
  黑键循环完全无文字(PianoView.kt:112-116);labelPaint 于 PianoView.kt:60-63
  (灰 0xFF8A8F98),字号 `keyWidth*0.22` 设于 rebuildGeometry(PianoView.kt:89);
  `keyWidth = w/15`(PianoView.kt:81),黑键宽 `bw = keyWidth*0.62`
  (PianoView.kt:83,实测更正:初版写 :85),黑键高 0.62h(PianoView.kt:82)。
- 规格:
  1. **白键逐键标注** `C/D/E/F/G/A/B + 八度号`(如 C4),位置沿用现有底部基线
     (PianoView.kt:104-108),八度约定 `note/12-1` 不变(与电脑卷帘一致);
  2. **黑键标注** `C#4` 式(ASCII # + 八度),字号 `keyWidth*0.16`,画在黑键矩形
     内底部,颜色提亮(建议 0xFF9AA0AA);降级阈值可判定(评审建议采纳):当
     `keyWidth × density < 40dp` 时黑键降级为只标 `#字母`(不带八度;验收下限:
     黑键有可见区分标注,不强制带八度;K60U 实机 15 白键横屏远超该阈值,不触发);
  3. 布局不拥挤:标签在 onDraw 内绘制,不参与触控 hit-test;25 键横屏(15 白键)
     keyWidth 充裕,不改键数/键宽/触控逻辑(§4.9 的 PianoView 零改动纪律按需
     放宽到「仅 onDraw/labelPaint 增量」,多点触控/滑动换键/力度映射不动)。
- **验收(手机)**:真机截图检查:两个八度 25 键内全部白键显示「字母+八度」、
  全部黑键显示升号名;八度交界(C3/C4)标注正确无重叠;多点触控、滑动换键、
  力度不变(回归)。

### 12.4 声音(R3)与休止(R4)

**R3 声音——发声全部由电脑端承担,本轮实现;手机本地音源只评估(结论:不做)。**

现状缺口(全部实测):
- 直通转发代码**已存在**:任意通道音符 monitor_on 时 send_gs(app.py:558-559)、
  CC64 延音(:573-575)、CC123 清理(:563-568);手机离线自动关监听
  (app.py:636-643,实测 `chk_monitor.setChecked(False)`);
- 真正缺口:①GS 音源不自动打开——电脑琴键预览 `_preview_note`(app.py:524-528)
  直接 send_gs,而 send_gs 在 gs_out 未开时静默跳过(app.py:178-181)→ 不开监听
  时点琴键无声;②监听开关 `_toggle_monitor`(app.py:425-439)打开失败弹窗后
  **永不自动重试**(open_gs docstring app.py:150-152 明文);③monitor 默认 False
  (app.py:285)。

规格:
1. 新增 `ensure_gs()` 惰性开音源(封装 open_gs app.py:153-170):在
   ①监听开关 ON(现路径)与 ②电脑琴键预览 `_preview_note` 发声前 两个入口调用;
   gs 已开直接返回 True;
2. 失败 UX 分级:监听开关路径保留现有 QMessageBox(GS 独占提示,app.py:427-432),
   **文案同步改(评审建议采纳)**:现文案「监听已关闭,不会自动重试」
   (app.py:429-431)与本规格「不闩死」矛盾,改为「GS 打开失败(可能被其他
   程序占用);稍后重试或先关闭占用程序」;预览路径失败只走状态栏提示
   (「GS 打开失败(独占占用),反馈声不可用」),不弹窗;不闩死——每次
   ensure_gs 再试(open_gs 本身一次一试,不循环重试,遵守 §11.2 独占纪律);
3. **三轨共用 GS 句柄的冲突仲裁(评审 M4;第三轮评审修订,消除规格自相矛盾)**:
   监听直通(app.py:558-559)、试听回放(app.py:260-264)、琴键预览
   (app.py:524-528)现都发 ch1(0x90/0x80)同一 GS 句柄——两个冲突:①监听
   开着时,手机同 pitch 的 NoteOff 会掐掉试听/预览正在响的音(同通道同音);
   ②monitor 关/手机离线路径的 gs_all_notes_off(app.py:437、639)会灭掉正在
   播放的试听音,而 Audition 定时器未停(app.py:237-247 只在 stop 里清
   _sounding),后续事件继续发,行为不可预期。v2 规格(逐条可施工):
   a. **Audition 全轨改 ch2**:start/_tick/stop 中的 0x90/0x80(app.py:241、
      :260-263)全部改 0x91/0x81;**琴键预览同改 ch2**(_preview_note
      app.py:524-528 发 0x91/0x81);监听直通保持手机原始通道(protocol.md §1
      任意通道);
   b. **audition.stop() 只清 ch2(评审第三轮 ②)**:stop 现逐音发 0x80 并调
      gs_all_notes_off(app.py:243 实测)——ch2 化后逐音清理改 0x81,并
      **移除 :243 的 gs_all_notes_off 调用**(否则监听 ON 时停止试听会以
      CC123+CC64 清 ch0,把监听直通挂音灭掉,违反「清理不越通道域」);stop
      后监听域(ch0 及手机实际通道)不受影响;
   c. **监听域定义(评审第三轮 ③)**:监听直通转发手机**任意通道**
      (protocol.md §1),故监听域 = 全部 16 通道;
   d. **monitor 关/手机离线的清理顺序**:先 `audition.stop()`(清 ch2 + 停
      定时器)→ 再 **`_send_all_notes_off_all()`(16 通道 CC123+CC64=0,复用
      现有 app.py:621-625)**——兜底覆盖非默认通道挂音,不产生「灭了播放中
      试听音但定时器还在发」的悬空态;
   e. **现状更正(评审第三轮 ①)**:初版「gs_all_notes_off 自身保持全通道
      CC123 兜底不变」与现状不符,废除——实测 gs_all_notes_off **仅发 ch0**
      (app.py:183-187 调 send_all_notes_off(0)/send_sustain_off(0),
      winmm.py:260-265 默认 channel=0);16 通道扫描是独立的
      _send_all_notes_off_all(app.py:621-625,现仅 panic 路径 app.py:566
      调用);本条 d 即把该 16 通道扫描复用到监听清理路径;panic 路径(:566)
      语义不变;
4. 监听语义不变:ON = 手机任意通道音符 + CC64 + CC123 即时转发 GS(不等提交);
   OFF/手机离线 = 上述通道域清理(§6.6);
5. **手机本地音源评估(只评估,不实施)**:FluidSynth Android(NDK+CMake 交叉
   编译 + SF2 资产 + AAudio 回调自写)与 Sonivox eas-midi(murkymark/eas-midi,
   AAR+JNI,内嵌音色免 SF2)两条路径均需 NDK,违反 TinyMidiKeys「零第三方依赖」
   原则(app/build.gradle 注释明示);触发条件 = 用户明确提出「没连电脑也要能
   弹着玩」时启动 v0.3 计划,首选 Sonivox 路径。

**验收(两端联调)**:
1. 电脑:不开监听,点键盘列任一白键 → GS 即刻发声(反馈声);
2. 手机经 USB 在线,电脑勾选监听 → 手机按键即响(不等提交)、抬手即停;
   手机延音(CC64)在监听模式有效;
3. GS 被其他程序占用:开监听 → 弹窗并回落;点琴键 → 状态栏提示,不崩;
4. 手机离线 → 监听自动关闭 + 挂起音释放(app.py:636-643 现状,回归验证);
5. **叠加不互掐(评审 M4,按第三轮修订验收)**:监听 ON、手机按住音的同时按
   Enter 试听 → 试听音(ch2)不被手机 NoteOff 掐断;停止试听(再次 Enter /
   自然结束)→ 只清 ch2,监听直通挂音(手机实际通道)不被灭、监听不中断;
   关监听/手机离线 → 先停试听再 16 通道 CC123+CC64=0(_send_all_notes_off_all),
   任意通道无残留挂音、无悬空定时器。

**R4 休止——链路已全通,本轮确认 + 易用性收尾。**
现状(全部实测):布局按钮 activity_main.xml:136-150;
`btnRest.setOnClickListener { link.onRest() }`(MainActivity.kt:91)→
`onRest()` 发 CC114=127(CommandLink.kt:339-341,canCommand 门控)→
link.py:114 解码 → app.py:614-616 `_rest()`(app.py:404-407)→
`engine.rest()`(engine.py:228-235:A += gridLen 并入撤销栈);电脑 Space 同效
(roll.py:474-478);卷帘行离线时**整行隐藏**(rollRow GONE,MainActivity.kt:198,
实测更正:非置灰),降级时才逐钮置灰(MainActivity.kt:201-204)——离线不可见不可用
= 正确语义:休止必须推进电脑端引擎。
收尾项:
1. 按钮 tooltip/长按提示统一文案「空占一格,光标推进」;
2. 电脑端休止视觉反馈确认:光标高亮列右移一格(opPerformed "rest" →
   follow_cursor,roll.py:474-477);格内休止记号图形列 P2 可选,不影响数据;
3. 撤销闭合:手机撤销(CC113)与电脑 Ctrl+Z 都能撤销休止(rest 已入撤销栈,
   engine.py:231-234)。

**验收**:
1. 手机在线点「休止」→ 电脑光标推进一格、无音符;
2. 手机「撤销」→ 光标退回;电脑 Ctrl+Z 同效;
3. 手机离线时卷帘控制行整行隐藏不可点(MainActivity.kt:198 GONE;降级才逐钮置灰
   MainActivity.kt:201-204——措辞按实测更正,回归)。

### 12.5 X Studio 对齐(R6)

**网格语义:改标签不改数据/协议**(调研结论,逐档换算已核):
两端同显 "1/8" 但物理格长差 4 倍——本项目 GRIDS 含义「每拍 x 格」
(engine.py:20 注释、grid_len=PPQ//x engine.py:30-36),X Studio 的 "1/8 音符"
是音符时值命名(=每拍 2 格 = 本项目索引 1)。**修标签**:档位索引与 CC112/CC102
取值域一字不动(GRIDS、engine.set_grid、protocol.md §3.1 语义全不变),仅把
`_grid_label`(app.py:56-57)与 `CommandLink.gridLabel`(CommandLink.kt:102)
换成两端共用的音符时值命名表:

| 索引(CC112/CC102) | 0 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 |
|---|---|---|---|---|---|---|---|---|---|---|
| GRIDS(每拍格数) | 1 | 2 | 3 | 4 | 6 | 8 | 12 | 16 | 24 | 32 |
| 新标签·短式(手机) | 1/4 | 1/8 | 1/3 | 1/16 | 1/6 | 1/32 | 1/12 | 1/64 | 1/24 | 1/128 |
| PC 下拉·长式 | 1/4 音符 | 1/8 音符 | 1/3 三连 | 1/16 音符 | 1/6 三连 | 1/32 音符 | 1/12 三连 | 1/64 音符 | 1/24 三连 | 1/128 音符 |

(直分档标签的音符分母 = 4×GRIDS 值,如索引 5→"1/32 音符"=60tick;三连档按每拍
1/x 记。短式与长式同源一表,两端一致。本项目十档 ⊇ X Studio 六直分档,是超集。)

**默认档**:`DEFAULT_GRID_INDEX` 5→1(engine.py:21、CommandLink.kt:90;PC 下拉
初始值 app.py:339 随动)。理由:X Studio 工具栏默认 "1/8"(截图)=索引 1
(240tick);用户「格子太细」预期错位的根因即现状索引 5=60tick(相当于 X Studio
的 1/32 音符)。工程以 tick 存储,改默认档不破坏旧工程。
**--selftest 影响清单(评审 M1,设计初版断言错误,已更正)**:`Engine()` 默认档
被大量测试**隐式依赖**——companion.py 内 **23 处 `Engine()` 调用**(实测
`grep -o "Engine()" | wc -l` = 23:22 处 `= Engine()` 构造 + :517 assert 内
1 处,区间 :271-:659;第三轮评审口径一致),其中 _t_grid_switch(:270-292,
注释明写 "default 1/8, cell = 60
ticks",断言 cursor==60)、_t_single_note_commit、_t_chord_group、
_t_slow_arpeggio、_t_glissando、_t_same_pitch_repeat、_t_staccato、
_t_two_finger_same_key、_t_vel0_noteoff、_t_long_press_overlap、
_t_grid_switch_collision、_t_replace、_t_rest、_t_undo_redo、_t_panic_commit
等约 15 组断言硬编码 60/120/180 tick 预期值,默认改 1 后全部失败 → §12.7
验收 2 直接不达标。**采用方案:测试侧显式构造**——上述引擎行为测试统一改
`Engine(grid_index=5)`(构造已支持显式档位,改动机械集中),engine.py:21 默认
改 1 供生产路径(app.py `Engine()` 构造)使用;companion.py:271 的 "default
1/8, cell = 60 ticks" 注释同步更新。**§12.7 验收 2 的 --selftest 退出码 0 必须
在该改动落地后全量重跑。**(替代方案「engine 保持 5、仅 UI/协议入口传 1」不
采用:两端初始态分叉,手机离线时显示错档。)

**快捷键重排**(roll.py:471-525 现状实测后重排;★=冲突修复):

| 键 | v2 行为 | 现状 |
|---|---|---|
| 1 / 2 | ★ 切网格→索引 0 / 1(=1/4、1/8 音符) | ★Key_1/Key_2=选择/画笔工具(roll.py:518-521),让位 |
| 3 / 4 / 5 / 6 | 切网格→索引 3 / 5 / 7 / 9(=1/16、1/32、1/64、1/128) | 未占用 |
| ~ | 吸附开关:新增 `self.snap`(默认 True);`_snap`(roll.py:296-299)与移动的 Alt 临时绕过(roll.py:389-391)都先看它——生效 = snap 且非 Alt | 无常开开关 |
| Ctrl+Z / Ctrl+Y / Ctrl+Shift+Z | 撤销/重做(保留 roll.py:478-487);act_redo 补 Ctrl+Y(app.py:317-319 现无);Ctrl+N/O/S 补到新建/打开/保存(app.py:302-310;全文件现唯一 setShortcut 是 Ctrl+Z,app.py:313-314) | 部分有 |
| Backspace / Delete | ★ 均为「删除选中」,无选中不动作;Backspace 不再撤销 | ★Backspace=撤销(roll.py:478-482)与 X Studio 冲突;Delete 删除(roll.py:513-517)保留 |
| F1 / F2 | 选择工具 / 画笔工具(接管原 1/2) | 无 |
| Space | 休止(保留;**有意偏离** X Studio Space=播放,§7.2 已注明,试听仍 Enter) | 休止 |
| Shift+↑/↓ | 选中音符/编辑行 ±12 半音(升降八度);Ctrl+↑/↓ 保留同效(roll.py:497-506 加 Shift 分支) | 仅 Ctrl+↑/↓ |
| 其余(←/→、Ctrl+A、Esc、Enter) | 保留现状(roll.py:488-512) | — |

P2(本轮可选,不验收):F3 橡皮独立工具、F4 分割、Ctrl+C/V/X/D 剪贴板/克隆
(调研已给规格,余力再做)。**通用性**:除键位外不做任何 DAW 特判;协议层零
改动,对其他 DAW 保持通用 MIDI 兼容。

**验收(电脑为主,两端联调)**:
1. 按 1-6 → 网格切换,PC 下拉与手机回显(CC102)同步显示新命名标签;
2. 按 ~ → 吸附关:画笔放置落在非格线位置;再按 ~ → 恢复吸附;Alt 拖动仍临时绕过;
3. Backspace 删除选中音符,选中为空时无动作;Ctrl+Z 撤销、Ctrl+Y 重做;
4. 1/2 不再切工具;F1/F2 切工具;
5. Ctrl+N/O/S 触发新建/打开/保存;Shift+↑/↓ 八度移动选中音符。

### 12.6 连接扩展(R7)

**实现:MCX-UDP 自定义轻协议(同 WiFi/热点/局域网),与 USB 并存,USB 恒优先。**
选型与实测依据(本轮调研,真机打通):RTP-MIDI(RFC 6295)与 ipMIDI 弃——两端
均为自有代码,互通收益为零/ipMIDI 是内核驱动形态不可复用;自定义 UDP 两端各
~100 行,零依赖(手机 build.gradle 零依赖原则)。实测:同网段 PC↔手机 UDP 双向
RTT ~2ms(手机 wlan2=10.98.62.99 与 PC 10.98.62.187 同处 /24,ping 2ms 0 丢包);
**跨网段 PC→手机直发仅首包到达(1/3)→ 协议必须「手机先发起、PC 向最后来源
地址回发」**;PC 多网卡(实测 4 个地址)→ 广播探测让回复包源地址自动告诉手机
该连哪个 IP。传输层规格全文见 protocol.md §9(v1.1 新增),要点:

- 帧格式(二进制大端):魔数 'MCX'(3B)| ver=1 | type(0x01 事件 / 0x03 探测 /
  0x04 通告)| seq uint16(仅诊断丢包/乱序,不重传不重排)| tstamp uint32 |
  count uint8 | count × 3B(status,d1,d2 原始 MIDI 三元组)。语义层零改动:
  帧内三元组直接喂现有 link.py 管道与 CommandLink.processBytes,CC 号段、心跳
  1 Hz、模 16 序号、降级规则全部原样;端口 UDP 50052(PC 可配置,手机常量);
- **电脑端**(新增 MidiCompanion/udp_link.py):监听线程 bind("0.0.0.0", 50052)
  (常量字面量,遵守 §8 的 Mimosa 写法纪律);收到 0x01 → 与 WinMM 回调同构
  `queue.put(三元组)`(app.py:100-110 模式),link.py/engine.py 不感知来源;
  收到 0x03 探测 → 回 0x04 通告(主机名+APP_VERSION+USB 在线标志)到来源地址;
  seq 只做丢包计数;状态栏显示本机候选 IP 全列表(实测多网卡 4 地址)+ 对端
  addr + 丢包 n;「UDP 在线但 60 s 零包」→ 状态栏防火墙自检提示;
- **防火墙配套**(实测:开发机 python.exe 有旧放行规则,exe 首跑必弹提示,
  用户点拒绝则 UDP 静默全断):README/发布说明必须写明放行命令(需管理员):
  `netsh advfirewall firewall add rule name="MidiCompanion UDP" dir=in action=allow protocol=UDP localport=50052 profile=any`;
- **出站单路仲裁(评审 M3,必读)**:现状心跳束/CC102/CC103 只经 midiOut 发送
  (_heartbeat app.py:653-663、_send_state_echo :665-672),UDP 出站未定义——
  不补则 WiFi 模式手机 2.5 s 判电脑离线(遥控残废),双发则两路心跳交错使模 16
  序号 delta 混乱 → 反复失步/重同步风暴。规格:**PC→手机出站与手机→PC 入站
  对称单选**——USB 会话活着 → 全部出站走 midiOut(现状);否则 UDP 会话活跃 →
  全部出站经 UDP 发往**手机会话 socket 的实际源地址:端口**(取自最近一次
  recvfrom 来源;收到手机任一帧前 PC 不主动发);两路都可达时 USB 优先;切换
  瞬间以「最新到达的入站路径」为准,**绝不双发**。实现点:send_phone 加仲裁层
  包住 midiOut/UDP 两条物理 send(心跳/回显调用方不变 app.py:653-672);
- **手机会话端口约定**:UdpLink 用单一会话 socket **bind 固定本地端口 50052**
  (对称端口:PC 回发目标确定、手机侧网络行为可预期);PC 回发目标一律取
  recvfrom 实际来源(不硬编码端口),与 §9.3 手机先发起规则一致;
- **手机端**(TinyMidiKeys):AndroidManifest 补
  `<uses-permission android:name="android.permission.INTERNET"/>`(实测当前只有
  uses-feature,无任何权限声明,不加则 DatagramSocket 直接失败);新增
  midi/UdpLink.kt 实现 CommandLink.Transport 接口(MidiEngine.kt:39-40 现由
  MidiEngine 实现同一接口,send/sendFailedRecently 语义照搬,MidiEngine.kt:242-252
  的队列化发送模式复用);CommandLink/MidiEngine/卷帘 UI 零改动;
  发现 = 开机/无 USB 时发 PROBE 255.255.255.255:50052 ×3(500ms 间隔)→ 列出
  ANNOUNCE → 一键连接,手动 IP 输入兜底(AP 客户端隔离时广播不可达,那时手动
  同样不可达,只能换网);心跳超时复用 ALIVE_TIMEOUT_MS=2500(CommandLink.kt:97);
- **优先级与切换**:`usbMidiMode && port!=null`(MidiEngine.kt:101-109)→ 恒走
  USB;否则 UDP 会话在线 → WiFi;发送端永远单选,无双发去重问题;USB 恢复自动
  切回;UX = 键盘页顶部连接芯片「USB·设备名 / WiFi·x.x.x.x / 无连接」,点击进
  WiFi 设置页(IP 列表+手动输入+状态)。WiFi 通道不经 WinMM 输入,天然不受
  R9 缺陷影响(但不替代 R9 修复)。

**蓝牙:明确降级为文档,本轮不实现(调研结论)。**
- Android 侧可行但无现成外设 API:android.media.midi.BluetoothMidiDevice 是
  central 角色封装;自建外设需 BluetoothGattServer + MIDI 协会标准 UUID
  (服务 03B80E5A-34DE-11DC-9E2C-CF5A090C7B91 / 数据特征
  7772E5DB-3868-4112-A1A9-F2669D106BF9)+ BLE-MIDI 1.0 包格式,工作量 ≈ UDP
  方案 3-5 倍(developer.android.com 原文档页本轮超时未复核,结论标注二手 +
  AOSP 通识;isMultipleAdvertisementSupported() 未跑);
- **Windows 侧是真正否决点**:Win10/11 不把 BLE MIDI 设备暴露给 WinMM(只经
  WinRT Windows.Devices.Midi + 系统配对服务可见),本项目 WinMM 基座看不见
  配对成功的 BLE 设备,用户需另装 Korg 驱动 / 商店桥接应用 / Windows MIDI
  Services;叠加 BLE 配对摩擦与 10-30ms 抖动(> 实测 UDP 2ms);
- **交付物:docs/ble-midi.md**(实现轮写出,存档上述 GATT UUID 与 Windows
  三条接收路径,留 v1.1+ 备选;本文档即其提纲)。

**验收(两端联调,按序)**:
1. 回归:仅 USB 时全流程与 v1.0 一致;
2. 同一 WiFi(无 USB):手机自动发现列表出现电脑 → 连接 → 卷帘行亮、按键入库、
   电脑回显(网格/BPM/试听态)到手机;
3. 会话中插 USB → 芯片自动切 USB;拔 USB → 自动回 WiFi(同网段时);
4. 断 WiFi 且无 USB → 芯片「无连接」、两端心跳判离线;
5. 状态栏丢包计数随 WiFi 劣化增加;
6. 防火墙:干净环境首跑 exe → 提示流程可用;按 README 命令放行后 UDP 恢复。

### 12.7 打包(R8,按本轮实测执行)

实测结论(本轮已完成并验证,如实):
- PyInstaller 6.22.3 + Python 3.14.6 兼容,`--onedir --windowed`,冷构建 43 s
  exit 0;产物 dist/companion/companion.exe(启动器 2.2 MB)+ _internal 共
  103 MB;两次启动实测(tasklist 见进程,companion_log.txt 写入
  `midiIn opened dev 0` / `gui start v1.0.0`);PySide6 plugins/platforms 齐备
  (qwindows.dll 等);mido 未入包(import 面仅 PySide6 + 本地模块);
- 命令模板(build_exe.bat 已固化,exit 0):`python -m PyInstaller --noconfirm
  --onedir --windowed --name companion --icon <绝对路径>/assets/companion.ico
  --specpath MidiCompanion --workpath MidiCompanion/build/pyinstaller
  --distpath MidiCompanion/dist MidiCompanion/companion.py`;
- 图标:assets/companion.ico 已由手机
  TinyMidiKeys/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png(192×192)经
  Pillow 生成(16/24/32/48/64/128 六尺寸,回读校验 format=ICO);
- 已实测的两个坑(已写进 build_exe.bat 注释):--specpath 下图标必须绝对路径
  (相对路径拼成 MidiCompanion/MidiCompanion/… 报 FileNotFound);bat 的 %~dp0
  末尾反斜杠吞参(需剥离,LF 行尾下 ^ 续行也会碎)。

v2 剩余任务:
1. **BASE_DIR 冻结感知**(实测缺陷:companion.py:26-30 硬编码开发机路径,exe 的
   日志/工程/导出/自测仍读写该目录,数据意义不可移植):`sys.frozen` 时从
   `sys.executable` 所在目录推导 BASE_DIR;open() 调用点保持
   `os.path.join(常量, "字面量名")` 形态(§8 的 Mimosa 纪律,推导结果仍是
   模块级常量,钩子实测放行该形态);
2. APP_VERSION "1.0.0"→"1.1.0"(companion.py:31),打包产物同版;
3. 图标生成脚本固化 assets/make_ico.py(Pillow 仅 dev 依赖,不进运行时
   requirements.txt);
4. README 补:防火墙放行命令(§12.6)、onedir 103 MB 形态说明、未签名产物可能
   被 SmartScreen/杀软拦(未验证风险,如实标注);
5. 不做(本轮明确):--onefile(启动更慢体积更大,未测)、安装器、代码签名。
   (评审第三轮实测状态:dist --selftest exit 0 ×2、build_exe.bat 仓库根重跑
   exit 0,均为 v1.0.0 产物基线;上述 5 项全部未落地——BASE_DIR :26-30、
   APP_VERSION :31、assets/ 无 make_ico.py、README 无防火墙命令——**实现轮
   勿漏**,验收 1 在其落地前不可达。)

**验收**:
1. dist 产物**移动/换目录后**仍可启动(companion.exe 双击),日志/工程文件落在
   exe 同级目录(BASE_DIR 修复生效);
2. `companion.exe --selftest` 退出码 0(**§12.5 默认档/自测构造改动与 §12.9
   feature 断言改动落地后必须全量重跑**,不是沿用旧产物);
3. 资源管理器/任务栏显示图标;
4. build_exe.bat 一键重跑 exit 0。

### 12.8 调研交付引用(R10 简谱 / R11 LMMS,不实施)

- **R10 数字简谱导出**:`docs/research/jianpu-export.md`(《MIDI → 数字简谱导出:
  调研与分阶段实施计划》)——结论:自写 ~300 行纯标准库 jianpu.py,可选
  jianpu-ly(Apache-2.0)作印刷级 PDF 后端;本轮只调研,实施排 v1.2+;
- **R11 LMMS 二次开发**:`docs/research/lmms-evaluation.md`(《LMMS 二次开发
  替代自研电脑端——评估报告》)——结论:**不建议转 LMMS(GPL-2.0 许可冲突 +
  构建链成本),继续自研 MidiCompanion**,可选吸收「导出对接 LMMS」混合增强;
  本轮采纳,零代码动作;
- 两份调研仅存于 MidiCompanion/docs/research/(电脑端关切,不随 design/protocol
  同步到手机仓;手机仓 design 副本引用主仓路径即可)。

### 12.9 版本与协议增量摘要(传输层全文见 protocol.md §9)

- **协议 spec_version 1.0 → 1.1(MINOR+1),MAJOR 保持 1**。增量 = ①新增 UDP
  传输层(§12.6);②CC107 feature 掩码启用保留 bit4 = UDP 能力通告(保留字段
  新值,铁律 2 的 MINOR 增量)。**明确不升 MAJOR(即不做"协议 v2.0")**:铁律 1
  只限「已占用控制器号的语义变更」;UDP 是纯新增传输,若升 MAJOR,新旧两端在
  USB 上将互相降级为仅音符模式,恰是握手设计要避免的破坏。任务书"升 v2"按其
  括注「协议版本握手按既有规范」执行为 MINOR 增量;设计轮次代号 v2 与此区分。
  两端 PROTOCOL_MINOR 常量(link.py:24、CommandLink.kt:93)0→1,随心跳
  CC106/CC119 上报;CommandLink.kt 头注释的 spec_version 文案(现写 1.0,实测)
  随常量同步更新;
- **CC107 bit4 的自测耦合(评审建议采纳)**:companion.py:596 实测断言
  (`grep -n "0b0111"` = 596;初版写 :597,第三轮评审更正采纳)
  `FEATURE_KNOWN_MASK == 0b0111`——实现时 `FEATURE_UDP = 1 << 4` 新常量并入
  KNOWN_MASK(=0b10111,语义 = 本端可识别位)并**同步更新该断言**;发送掩码
  0x7F 不变(bit4 在其内)。若实现选择 KNOWN_MASK 不并入,则 FEATURE_UDP 须
  独立拼入发送侧——二选一,断言与实现必须一致,否则 --selftest 失败;
- **软件版本**:MidiCompanion APP_VERSION 1.0.0→1.1.0(companion.py:31);
  TinyMidiKeys versionCode 2→3、versionName "1.1"→"1.2"(app/build.gradle:14-15
  现值实测 versionCode 2 / versionName "1.1");
- 互通矩阵:新 PC(1.1)+ 旧手机(1.0)→ MAJOR 同,USB 全功能,旧手机忽略
  CC107 bit4;新手机(1.2)+ 旧 PC(1.0)→ USB 全功能,UDP 探测无应答自动放弃,
  仅 USB 可用——任一端先行升级不破坏另一端(§2.2 兼容约定成立);
- 协议改动按铁律 4 在同一逻辑变更内同步两份 protocol.md(本轮已同步,见文档头)。

### 12.10 验收清单索引(联调测试员用)

| 需求 | 验收检查点位置 |
|---|---|
| R5 手机弹窗崩溃修复 | §12.1-R5(手机,2 条) |
| R9 WinMM 重枚举修复(输入+输出方向) | §12.1-R9(联调,5 条) |
| R1 电脑卷帘 UI | §12.2(电脑,6 条) |
| R2 手机琴键全音名 | §12.3(手机,1 条) |
| R3 声音 / R4 休止 | §12.4(联调 5 条 + 3 条) |
| R6 X Studio 对齐 | §12.5(联调,5 条) |
| R7 WiFi UDP / BLE 降级 | §12.6(联调,6 条;BLE 只验文档存在) |
| R8 打包 | §12.7(4 条) |
| R10/R11 | 仅验 docs/research/ 两文档存在(§12.8),无实施验收 |

### 12.11 风险与未验证项(v2 轮,如实)

1. UDP 广播自动发现仅验证到「PC 本机网卡定向广播收发」;**跨真机广播、AP 客户端
   隔离场景未测**;本轮 UDP 实测环境是手机 wlan2 与 PC 同处 10.98.62.0/24,正式
   部署须在用户家庭 WiFi 复测发现+连接(手动 IP 兜底不可用时只能换网);
2. 防火墙:开发机 python.exe 有旧放行规则,开发期测不出 exe 首跑提示流程;须在
   打包产物/干净 profile 上验证(§12.6/§12.7);
3. BLE 结论部分未复核:developer.android.com 文档页超时;
   isMultipleAdvertisementSupported() 未跑(§12.6);
4. 手机本地音源仅评估未实现(§12.4);简谱/LMMS 只调研(§12.8);
5. R5 修复与 R2 音名需真机回归;R9 需真实重枚举复测;默认档改索引 1 后
   「默认更细」的用户习惯变化需在发布说明注明;
6. 打包体积 103 MB(onedir)接受;杀软误报为未验证风险;BASE_DIR 冻结感知的
   实现在 §12.7,完成前 exe 数据路径不可移植(实测);
7. R9 输出方向僵死(评审 M2)为同一根因的代码路径推断(attach 早退
   app.py:126-127、失败仅计数 :171-177、心跳失败仅日志 :660-662,本轮实测),
   未真机复测,验收第 5 条覆盖;R5/R2 修复与 R9 真实重枚举的真机回归仍待
   实现轮执行(§12.10)。
## 13. v3 迭代规格(2026-11-30 定稿)

> **范围**:用户第 3 轮迭代诉求 P1-P12(编号沿用任务书)。基线 = v2 已真机/桌面
> 交付的 v1.1.0(电脑端)/ v1.2(versionCode 3)(手机端),§1-§12 不变。
> **版本矩阵**:协议 spec_version **1.1 → 1.2**(MINOR+1,论证见 §13.9,全文见
> protocol.md §11 变更历史);MidiCompanion **1.1.0 → 1.2.0**;TinyMidiKeys
> **1.2(versionCode 3)→ 1.3(versionCode 4)**。双仓库独立发版,版本不绑死,
> 仅协议握手约束兼容。代号 "v3" 指设计迭代轮次,不是协议 MAJOR。
> **行号引用**:除注明「盘点」外,均为 2026-11-30 本设计轮对两仓库工作区
> Read/grep/命令实测(§13.0 前的基线命令与输出见 §13.9 末)。
> **验收口径(本轮硬约束:不做任何手机端检测)**:手机端条目(P1-P5)的验收 =
> ①代码审查清单(逐条给出审查点)②构建门禁 `tools/gradle-build.bat assembleDebug`
> 退出码 0;不做 adb/截屏/真机回归,真机听感与触控体验顺延到下一轮用户实测。
> 桌面端条目(P6-P11)验收 = `python companion.py --selftest` / `--smoke` 全绿 +
> GUI 截图/日志/进程检查照常执行。
> **调研支撑**:简谱导出 `docs/research/jianpu-export.md`(第一阶段工作量小,
> 本轮实施,§13.8);协议空闲位盘点 = protocol.md §2/§3.1(手机→电脑方向唯一
> 可分配位 CC116,117-119 心跳永久冻结)。

### 13.0 实现轮落地清单(设计轮产出 = 本文档 + protocol.md v1.2,代码未改)

| 项 | 文件:入口(实测) | 改动 |
|---|---|---|
| P1 | activity_main.xml:251-302;strings.xml:5/8-9;MainActivity.kt:33-36/:59/:95-98/:153-160/:162-180/:247-250;PianoView.kt:45/:48-51/:146/:157/:217-221 | 删除延音按钮与力度三件套及全部引用;力度恒 100 |
| P2 | activity_main.xml:81;MainActivity.kt:334-348;CommandLink.kt:326 | 卷帘控制行常驻;canCommand 去 alive 门;初始渲染一次 |
| P3 | strings.xml:21-22;protocol.md §3.1 114 行 | 文案「休止」→「空音 0」,语义/CC114 一字不动 |
| P4 | CommandLink.kt:67-74/:329-360;MainActivity.kt:130-135;link.py:32-39/:96-125;app.py:723-805;两份 protocol.md | 新 CC116 光标/BPM 遥控(1-5),手机发送 + 电脑接收 |
| P5 | 新增 audio/LocalSynth.kt;MainActivity.kt:400-410/:412-417/:419-424;CommandLink.kt:270/:53-62 | AudioTrack 流式合成器 + 本地声音开关 + 并存仲裁 |
| P6 | roll.py:291-300;engine.py:245-250;app.py:973-1021 | 播放线/试听线/光标格钳制 ≥KEY_W;set_cursor_tick 钳 ≥0;--smoke 断言 |
| P7 | roll.py ROW_H 全部 26 处 grep 清单(§13.4)+ 缓存键加 row_h;app.py:421-488 | 行高缩放(1-4 个八度可见)+「聚焦」按钮 |
| P8 | roll.py:195-242(键盘列绘制段) | 行高增大、立体渐变、按压态 overlay、黑白强对比 |
| P9 | roll.py:220-242(C 键段)/:319-331(标尺段) | C 键浅红圆点;标尺增强拍位数字(标尺本体已存在,如实) |
| P10 | app.py:421-488/:949-956 | QAction 全部改 QToolButton.setDefaultAction;加 ⏮◀▶;「休止」→「空音 0」 |
| P11 | 新增 jianpu.py;companion.py --selftest;app.py:483-485 | Phase A 转换器 + Phase B「导出简谱」(理由见 §13.8) |
| P12 | 两仓库 git/gh | 提交全部改动 → 版本号 → 远端 → tag → Release(§13.10) |

### 13.1 手机端控制行重排(P1 删延音/力度 + P2 常驻 + P3 空音0 + P4 发送侧)

#### P1:删除「延音」按钮与「力度」控件及其全部引用(盘点确认两者仍在)

删除清单(全部实测行号):
- **布局** `activity_main.xml`:btnSustain(:251-266)、btnVelMode(:268-283)、
  velSeek(:285-292)、velLabel(:294-302)——四件都在控制行 LinearLayout
  (:199-309)内;删除后该行剩 八度−(:208-222)/octLabel(:224-233)/八度+
  (:235-249)/channelSpin(:304-308),空出的位置放本地声音开关(§13.2)。
- **文案** `strings.xml`:删 :5 `sustain`(「延音」)、:8 `vel_mode_fixed`
  (「力度:固定」)、:9 `vel_mode_touch`(「力度:触点」)。
- **MainActivity.kt**:字段 :33-36(velLabel/btnVelMode/btnSustain/velSeek)、
  :59 `sustain` 状态位、findViewById :95-98、延音点击逻辑 :153-160(发 CC64
  127/0)、力度模式点击逻辑 :162-180;`outCc`(:247-250)唯一调用点就是延音
  (:156),随之删除。
- **PianoView.kt**::45 `fixedVelocity`、:48-51 `velocityFixed`、:217-221
  `velocityAt`(触点位置映射);调用点 :146/:157 改传常量
  `VELOCITY_DEFAULT = 100`(companion object 新增,与现默认值一致,不引入
  行为惊喜);`OnKeyListener` 接口(:26-29)的 velocity 参数保留(协议层不动)。
- **残留清理(评审补充,全部实测)**:PianoView.kt:18 类 KDoc 的力度行
  (「力度:固定值,或“按键纵向位置映射力度”…」)与 :44 `velocityAt`
  上方 KDoc 一并删除;MainActivity.kt:14 `import android.widget.SeekBar`
  将成无用 import,删除;activity_main.xml:198 行注释「八度 / 延音 /
  力度 / 通道」改「八度 / 本地声音 / 通道」;`isBlackNote`(:223-226)
  唯一调用点在 `velocityAt`(:219),删除后成死代码,一并删除。
  **如实更正(对评审建议的核对结论)**:`blackHeight`(:76/:88)**不是**
  死代码——rebuildGeometry :92 仍用它作黑键矩形高度,仅 :219 调用点随
  velocityAt 消失,变量保留。

**CC64 不受影响**:延音控件删除只影响手机发送侧;电脑端监听域的 CC64 转发
(app.py:759-762)与 CC123 清理语义(protocol.md §1)原样保留——未来接真实
MIDI 控制器或恢复控件都不动协议。

#### P2:卷帘控制行常驻(不依赖连接状态)

- **布局** `activity_main.xml:81`:删除 `android:visibility="gone"`,rollRow
  (:75-196)默认可见。
- **renderRoll** `MainActivity.kt:334-348`::335
  `rollRow.visibility = if (state.alive) VISIBLE else GONE` 删除(恒 VISIBLE,
  连 tie 都不再设置);:338 `usable = state.alive && !state.degraded` 改为
  `usable = !state.degraded`——**未连接可点、降级才置灰**(protocol.md §6:
  降级 = 仅音符模式,此时置灰是协议要求;未连接时按钮可用是本轮诉求)。
  lblGrid/lblBpm 显示乐观本地值(state.gridIndex/state.bpm,离线 = 默认
  1/8、BPM 120,CommandLink.kt:100-101)。
- **CommandLink 发送门** `CommandLink.kt:326`:
  `canCommand() = running && alive && !degraded` 改为
  **`canCommand() = running && !degraded`**(去掉 alive)。全部命令方法
  (onGridStep/onGridPick/onUndo/onRest/onAuditionToggle + §13.1-P4 新增两个)
  共用此门。语义分层:
  1. `running == false`(无任何传输:无 USB 且无 UDP 会话)→ 点击**静默无操作**
     (连乐观更新也不做——否则离线改了档位、上线又被 CC102 回显弹回,体验割裂);
  2. `running == true && !alive`(传输就绪但未收到电脑心跳)→ **发送照常,
     乐观本地更新以 `everAlive` 为门**:UDP 无目标时 `UdpLink.send` 天然
     静默丢弃(UdpLink.kt:375 `val t = target ?: return`),USB 场景发送
     队列在无人读取时安全积压/丢弃(MidiEngine.kt:242-248,失败计入心跳
     bit4);电脑端在它视角手机未在线时有自己的 commands_enabled 门
     (app.py:787),不会误执行。乐观更新门(评审瞬态建议采纳,统一规则):
     `everAlive == true`(曾收到心跳,回显校正必然会来)→ onGridStep/
     onGridPick/onAuditionToggle/onBpmStep 照旧做乐观本地更新;`everAlive ==
     false`(从未收到心跳,如 USB 插着但伴生程序没开)→ **只发送,不做
     乐观更新**——否则试听钮点亮后无 CC104 bit5 回显校正、要悬到上线才灭
     (CommandLink.kt:357 现状乐观翻转),网格档位同理无 CC102 校正;
  3. `degraded == true` → 置灰 + 不发(protocol §6)。
  **未连接点击 = 静默,不弹 Toast**(状态行 statusText 已持续展示连接状态,
  连点弹 Toast 是噪音;此为「静默/轻提示」二选一的明确取舍)。
- **初始渲染与构造顺序(P2×P5 交叉,评审建议采纳)**:emit 仅在
  start/stop/状态变化时触发(CommandLink.kt:146-162),从未连接时没有任何
  回调 → `MainActivity.onCreate` 在 findViewById 之后显式调用一次
  `renderRoll(初始 RollState(alive=false, everAlive=false, degraded=false,
  pcMajor=0, pcMinor=0, gridIndex=DEFAULT_GRID_INDEX, bpm=DEFAULT_BPM,
  auditionOn=false, monitorOn=false))`,保证常驻行的文案与可用态在首帧
  就位(不再依赖 XML 默认值与心跳)。**顺序硬约束**:①synth 对象构造与
  SharedPreferences(key `local_sound`)读取必须先于这次首次 renderRoll
  (renderRoll 内含 `synth.setMuted(...)` 与本地开关文案,§13.2-7/-8,
  否则 lateinit NPE 或首帧静音态错误);②这次初始 renderRoll 须把 state
  同时写入 `this.rollState` 字段(MainActivity.kt:64;现有路径由
  CommandLink.Listener :85-88 赋值,直调 renderRoll 不经它,renderStatus
  :353 会读到 null 走错分支)。

#### P3:「休止」文案与语义确认为「空音 0」

- `strings.xml:21` `rest`「休止」→「空音0」;:22 `rest_hint`「空占一格,
  光标推进」→「空音 0(简谱休止符):空占一格,光标推进」(btnRest 的
  tooltipText/contentDescription 引用即随之更新,activity_main.xml:167-168)。
- **语义/协议零改动**:按钮仍发 CC114(CommandLink.kt:351-353 onRest→
  canCommand 门),电脑端 `engine.rest()`(engine.py:236-243:A += gridLen
  并入撤销栈)。protocol.md §3.1 的 114 行补注「手机端 UI 名『空音 0』」
  (纯文档澄清,取值与方向语义一字不动,已随 v1.2 改)。

#### P4 发送侧:播放线遥控 ◀/▶/⏮ 与 BPM± 按钮

- **协议编码(v1.2 新命令,号段空闲位 CC116 值域)**:
  `1=◀ 左移一格 / 2=▶ 右移一格 / 3=⏮ 回 tick 0 / 4=BPM−1 / 5=BPM+1`,
  0=抬起忽略,6-127 保留忽略不钳位(全文见 protocol.md §3.1 116 行)。
  手机→电脑方向号段内唯一空闲位即 CC116(112-115 已占,117-119 心跳冻结,
  protocol.md §2 号段余量注);三个光标动作 + BPM± 用**单号值域编码**,
  避免 MAJOR 重编,也避免为 BPM 另找不存在的新号。
- **CommandLink.kt**:常量区(:67-74)加
  `const val CC_CURSOR_CTRL = 116`;方法区(:329-360)加
  `fun onCursorOp(op: Int)`(op∈1..3 → sendCc(CC_CURSOR_CTRL, op))与
  `fun onBpmStep(delta: Int)`(delta∈-1..1 → 值 4/5),均走 canCommand 门。
- **布局(activity_main.xml rollRow 内,按任务书分组顺序)**:
  `网格− | 1/8▾ | 网格+ | 空音0 | ◀ | ▶ | ⏮ | 试听 | BPM− | BPM 120 | BPM+`。
  现有 lblBpm(:187-195,TextView weight=1 靠右)改为 BPM−(btnBpmDown)/
  lblBpm/BPM+(btnBpmUp)紧凑三件套,仍置于行尾;全部按钮统一
  textSize 11sp、paddingStart/End 6dp、minWidth 0dp(现按钮 10dp/11sp,
  收紧以容纳 11 个元素;控件的 contentDescription 全部用 string 资源,
  ◀/▶/⏮ 分别「光标左移一格/右移一格/回开头」)。**降级自由度**:若实现时
  在 640dp 以下横屏宽度仍放不下(单行裁切),允许 BPM−/数值/BPM+ 独立成
  第二行(仍常驻);验收以「常驻可见、无横向裁切、按钮尺寸一致」为准,
  单行/两行不作为验收项。
- **MainActivity.kt**(:130-135 区):btnCursorLeft→`link.onCursorOp(1)`、
  btnCursorRight→`link.onCursorOp(2)`、btnCursorHome→`link.onCursorOp(3)`;
  BPM± 长按连发:点击 ±1,按住 400ms 后以 80ms 间隔连发(Handler
  postDelayed 实现,View 无自动重复),抬起/取消时 removeCallbacks——
  每拍仍是一条独立 CC116,电脑端逐条钳 40-239 并经 CC103 回显校正
  (手机端 lblBpm 乐观 ±1,与网格档位的乐观更新同模式,同样受 §13.1-P2
  的 everAlive 门约束:neverAlive 只发不翻本地显示)。

**验收(手机端:代码审查 + 构建门禁,本轮不做真机检测)**:
1. 构建门禁:`tools/gradle-build.bat assembleDebug` 退出码 0,产物
   app/build/outputs/apk/debug/app-debug.apk 更新;
2. 代码审查:`grep -rniE "sustain|velSeek|velMode|velocityFixed|fixedVelocity|velLabel" TinyMidiKeys/app/src` 允许例外**仅两处**——MidiEngine.kt:233
   与 UdpLink.kt:413 的「Sustain Off」注释(均为 CC64/All Notes Off 的
   MIDI 标准通道模式语义,非控件引用;实测基线现状恰为这两处 + 待删
   控件引用,评审指出的 UdpLink.kt:413 已入例外),其余 0 命中;
3. 代码审查:activity_main.xml 无 btnSustain/btnVelMode/velSeek/velLabel
   节点(:198 行注释改为「八度 / 本地声音 / 通道」);rollRow 无
   `visibility="gone"`;**res/ 全目录**(strings.xml + 各 layout xml)
   无「延音」「力度:」字样(评审建议扩大范围;现状实测
   res/values/strings.xml:5/:8-9 两处);PianoView.kt:18/:44 力度 KDoc、
   MainActivity.kt:14 SeekBar import、PianoView.kt isBlackNote 残留 0 命中;
   「空音0」按钮存在且 contentDescription 为新 rest_hint;
4. 代码审查:canCommand 门为 `running && !degraded`;onCursorOp/onBpmStep
   值域 1-3 / ±1,超域不发;sendCc 仍 `value.coerceIn(0,127)`
   (CommandLink.kt:310);乐观更新均有 everAlive 门(grid/audition/bpm);
5. 代码审查:未连接(running=false)时全部遥控按钮逐 id 枚举验收——旧
   btnGridDown/lblGrid/btnGridUp/btnUndo/btnRest/btnAudition(6 个)+
   新 btnCursorLeft/btnCursorRight/btnCursorHome/btnBpmDown/btnBpmUp
   (5 个,评审计数更正)全部 isEnabled,点击路径不抛异常、不弹 Toast、
   不做乐观更新;另 btnLocalSound(控制行)同样可用且默认态 = 开。

### 13.2 随身钢琴(P5):纯 Kotlin AudioTrack 流式合成,无 NDK

盘点确认:全 src grep 无任何音频合成代码(仅 "pcm" 子串误命中 pcMajor/pcMinor);
build.gradle:33-34 零第三方依赖注释——合成器必须纯系统 API。
新增单文件 `TinyMidiKeys/app/src/main/java/com/fanqu/tinymidikeys/audio/LocalSynth.kt`
(~250 行,零依赖,AudioTrack 为 android.media API,minSdk 23 即有 Builder)。

**架构与参数(逐条可实施)**:
1. **输出**:44100 Hz、`ENCODING_PCM_16BIT`、`CHANNEL_OUT_MONO`、流式模式;
   `AudioTrack.Builder` 构建,`setPerformanceMode(PERFORMANCE_MODE_LOW_LATENCY)`
   仅 `Build.VERSION.SDK_INT >= 26` 时调用(API 26 起才有,须守卫);
   **缓冲单位统一(评审建议采纳)**:`getMinBufferSize(44100, MONO, 16BIT)`
   返回**字节**,而帧数是 16bit 单声道每帧 2 字节——统一以字节比较:
   `max(getMinBufferSize(...), 2048 * 2) 字节`(2048 帧 ≈ 46ms),混音块
   512 帧(≈11.6ms,`write(block, WRITE_BLOCKING)` 按帧计),杜绝实现期
   字节/帧单位错配导致缓冲过大或过小。
2. **后台线程**:单线程 `"synth-audio"`(daemon),懒启动——首次 noteOn 且
   开关为开时创建;主线程只投递命令(ConcurrentLinkedQueue<Cmd>,Cmd =
   NoteOn/NoteOff/AllOff/SetMuted/Shutdown),线程每块排空命令队列再混音,
   无锁;线程内禁止任何主线程/UI 触碰(与 MidiEngine 发送线程同纪律,
   MidiEngine.kt:254-279 样板)。
3. **复音**:16 声部(≥8 达标),定长声部数组;全忙时偷「最早进入 Release」
   的声部,无 Release 声部则偷最早 Attack 的(voice stealing);偷音计数
   上报 logcat(限频 1 条/秒)。
4. **波形(谐波叠加)**:正弦 wavetable 2048 float(建表一次),每声部每
   谐波独立相位累加器;谐波 k=1..6,幅度 1/k(基波 1.0,软化锯齿);
   **反混叠上限**:仅保留 f×k < 12000 Hz 的谐波(44100 Nyquist 22050,
   12 kHz 上限兼顾亮度与算力);每样本每声部 ≤6 次 wavetable 查表,
   16 复音满载 ≈4.2M 次/秒,现代 ARM 占用为个位数百分比(设计预算,未实测,
   如实标注)。
5. **包络(ADSR)**:Attack 4ms 线性;Decay 120ms 线性降至 Sustain 0.7;
   Sustain 保持;**Release = 指数 ×0.9985/样本 @44100,结束条件 = 幅度
   < 1e-4 阈值(约 6135 样本 ≈ 139ms),不是固定时长回收**——实测修订
   (评审采纳):初稿「90ms(×0.9995)后归零」在数学上自相矛盾,
   0.9995^3969 ≈ 0.137,90ms 时声部仍有约 14% 幅度,此刻归零必咔哒;
   降到 1e-4 需 ≈18417 样本 ≈ 418ms;故改「阈值结束 + ×0.9985 系数」,
   并加**末段 3ms 线性收尾**保底(阈值未达也已无声)。释放起点幅度
   < 1e-4 直接归零。无延音踏板语义(P1 已删 CC64 控件,本地合成不实现
   踏板)。
6. **力度与总线**:单声幅度 = (vel/127)^1.5;混音总线增益
   `g = 0.6 / sqrt(max(1, activeVoices))`,再 tanh 软限幅(防和弦削波)。
7. **本地声音开关(默认开)**:控制行新增「声音:开/关」按钮(btnLocalSound,
   控制行八度+ 与 channelSpin 之间);SharedPreferences 持久化
   (key `local_sound`,默认 true),重启恢复。关 = 立即 AllOff(**30ms
   线性斜坡渐变到 0,每样本线性递减,不是瞬时归零**,评审明确要求)+
   后续 noteOn 忽略;开 = 恢复接收。
8. **并存仲裁(连接电脑时本地与 GS 监听的策略,本设计拍板)**:
   **本地静音 ⇔ 开关关 || (电脑心跳存活 && 电脑监听开)**。
   - 依据:监听开着时电脑 GS 在实时直通发声(app.py:733-739),手机再本地
     发声必然双声 + 延迟差拍;而「电脑在线但监听关」时 GS 无声,若仅按
     连接状态静音手机会「弹琴无声」;
   - 实现:CommandLink 解析 CC107 bit0(protocol.md §3.2 bit0=实时监听,
     v1.0 起就在心跳束里发,app.py:848-849 `FEATURE_MONITOR` 条件置位;
     现状 CommandLink.kt:270 对 CC_FEATURE 是 `Unit` 忽略)→
     `RollState` 新增 `monitorOn` 字段(CommandLink.kt:53-62 快照 +
     :367-371 emit,`dispatch` 的 CC_FEATURE 分支加 `!degraded` 门与 §6
     一致);MainActivity.renderRoll 里
     `synth.setMuted(!localSoundOn || (state.alive && state.monitorOn))`;
   - 降级模式的已知权衡:MAJOR 失配时 CC107 被忽略(protocol §6),monitorOn
     按未知=false 处理 → 本地发声;若此时电脑恰开监听会短暂双声。可接受
     (降级是异常态),如实登记 §13.12;
   - **静音翻转即收音(评审建议采纳)**:`setMuted` 从 false→true 的任何
     路径(手动开关关闭、心跳 bit0 点亮监听)不只门控后续 noteOn,还统一
     执行 **30ms 线性 AllOff 斜坡**(同 §13.2-7)——否则翻转瞬间手机已
     按住的音会本地继续鸣响至自然释放,与 GS 直通短暂双声;监听翻转经
     下一秒心跳束生效(≤1s 延迟),不做专门命令。
9. **logcat**:tag `Synth`;仅记:start(采样率/缓冲/perf mode)、mute 翻转、
   voice-overflow 限频计数、shutdown。**逐音符不打日志**。
10. **挂载点**:`MainActivity.onNoteOn/onNoteOff`(:400-410)在 `outNoteOn/
    outNoteOff` 旁加 `synth.noteOn(note, velocity)` / `synth.noteOff(note)`
    (静音判断收在 Synth 内部,MainActivity 不持有 mute 副本,免状态漂移);
    **onPause 止损**(:412-417,现 releaseAll+outPanic)追加
    `synth.allNotesOff()`(30ms 线性斜坡收尾,同 §13.2-7);**onDestroy**
    (:419-424)追加 `synth.shutdown()`(停线程 + release AudioTrack);
    onResume 无需动作(线程常驻,静音时写零块,CPU 可忽略)。
11. **不做**:立体声/声像、延音踏板、音色切换、录音回放、NDK/SF2/AAudio
    (v2 §12.4-5 的 Sonivox 评估结论不推翻——本轮走纯 Kotlin,不引任何库)。

**验收(手机端:代码审查 + 构建门禁,本轮不做真机检测;听感顺延)**:
1. 构建门禁同 §13.1 验收 1(assembleDebug exit 0);
2. 代码审查:LocalSynth.kt 无任何第三方 import(仅 android.media/os/util);
   AudioTrack 参数与 §13.2-1 一致(缓冲以字节统一:max(minBuf, 2048*2));
   声部数常量 16;谐波 6、f×k<12000;
   ADSR 四段常量在位;Release 结束条件 = 幅度阈值 <1e-4(非固定时长)+
   末段 3ms 线性收尾;AllOff 为 30ms 线性斜坡(§13.2-5/-7);
3. 代码审查:命令队列 ConcurrentLinkedQueue,主线程无锁直投;线程名
   "synth-audio";onPause 调 allNotesOff、onDestroy 调 shutdown
   (MainActivity.kt:412-424 扩展后);
4. 代码审查:并存仲裁表达式与 §13.2-8 一致;CC107 bit0 解析带 !degraded 门;
   RollState.monitorOn 字段与 emit 路径在位;setMuted false→true 的两条路径
   (手动开关/心跳 bit0)都触发 30ms 线性 AllOff 斜坡;
5. 代码审查:logcat 全部 tag "Synth",无逐音符日志;开关持久化 key
   `local_sound` 默认 true。

### 13.3 电脑端:播放线遥控接收(P4 接收侧)+ 播放线越界修复(P6)

#### P4 接收侧(手机 CC116 → 电脑光标/BPM)

- **link.py**:常量区(:32-39)加 `CC_CURSOR_CTRL = 116`
  (`CC_PHONE_FEATURE_RESERVED` :36 的预留意向注释同步作废改写);
  `decode_command`(:96-125)加分支:
  `cc == CC_CURSOR_CTRL and value in (1,2,3,4,5) → ("cursor_op", value)`,
  其余取值(0、6-127)→ None 忽略不钳位(铁律 5/保留域规则);
  docstring 的返回形态表同步。
- **app.py `_route_message`**(:763-805):`cursor_op` 分支加在既有
  grid_target/undo/rest/audition_toggle 旁,**同一握手门内**(:787
  `if not self._link.commands_enabled(now): return` 注释「112-115」改
  「112-116」):
  - 1 → `engine.set_cursor_tick(engine.cursor - engine.grid_len())`
  - 2 → `engine.set_cursor_tick(engine.cursor + engine.grid_len())`
  - 3 → `engine.set_cursor_tick(0)`
  - 4 → `self._bpm_step(-1)`;5 → `self._bpm_step(+1)`
  光标类后接 `self.roll.follow_cursor()`(与键盘 ←/→ 完全同款:纯导航,
  **不**解除 suppress_follow,roll.py:575-582 样板)+ `opPerformed.emit("locate")`
  等价的 `_sync_enabled_state()`;`_bpm_step(delta)`(新私有方法):
  `self.spin_bpm.setValue(clamp(self.bpm+delta, MIN_BPM, MAX_BPM))`——
  setValue 触发 `_on_bpm_changed`(:578-580)→ `_send_state_echo()`
  (CC103 回显,app.py:871-878),钳 40-239 由 QSpinBox range(:476)
  天然保证;每个分支 log_event("phone cursor left/right/home"、
  "phone bpm ±1 → n")。
- **双传输天然覆盖**:UDP 入站经 `_on_udp_triples`(:807-813)入同一
  io.queue → `_drain`(:707-721)→ 同一 `_route_message`;USB 与 WiFi 无需
  任何额外分支。

#### P6:播放线越界修复(光标线 x 恒 ≥ 键盘列右边界)

实测定位(本轮复核):光标线 roll.py:295 `QRect(int(cx)-1, RULER_H, 2, ...)`
—— cursor=0 且 scroll_x=0 时 cx=80=KEY_W,2px 线占 x∈[79,81),左端 1px
压进键盘列(键盘列占 x∈[0,80));时间线有 `if x >= KEY_W` 防护(:262)
而光标线(:295)、试听 playhead 线(:297-300)、光标格高亮(:294)均无;
光标被滚出视口左侧时 cx 为负(裁剪不可见)。

修复(三处钳制 + 一处引擎钳制):
1. roll.py 新增 helper:
   `def playline_x(self, tick) -> int: return max(KEY_W, int(self.tick_to_x(tick)) - 1)`;
2. 光标线 :295 改 `p.fillRect(QRect(self.playline_x(g.cursor), RULER_H, 2,
   h - RULER_H), COL_CURSOR)`;
3. 试听线 :299-300 改 `px = max(float(KEY_W), self.tick_to_x(self.playhead))`;
4. 光标格高亮 :294 的 x0 改 `max(cx, float(KEY_W))`;
5. **engine.set_cursor_tick 钳 ≥0**(:249 `self.cursor = max(0,
   (int(tick)//step)*step)`):现状键盘 ← 在 cursor=0 时会得负光标
   (roll.py:576),负光标会让 P6 的钳制把线钉在键盘右缘、视觉上像
   cursor=0,误导;tick 域本就是 [0,∞),钳 0 同时修 ←/▶/⏮ 三条路径。
   ⏮(tick 0)floor 后即 0,天然合法。
6. **初始可见性**:cursor=0、scroll_x=0 → 线画在 x=KEY_W..KEY_W+2,贴键盘
   列右缘、完全可见(修复前 1px 被吃);--smoke 增加断言:
   `roll.playline_x(0) == KEY_W`,以及对任意 scroll_x/zoom 组合
   `roll.playline_x(roll.engine.cursor) >= KEY_W`。

**验收(桌面,本轮执行)**:
1. `python companion.py --selftest` 全绿(含新增 CC116 decode/值域断言);
2. `python companion.py --smoke`(offscreen)退出码 0,含 playline_x 断言
   与 set_cursor_tick(0) 后 `engine.cursor == 0`、cursor−grid_len 钳 0 断言;
3. GUI 截图:启动后(cursor=0)光标线贴键盘列右缘可见、无 1px 压键;
   光标滚出视口左缘时线钉在右缘不越界。

### 13.4 电脑端琴键缩放 + 聚焦(P7)

- **行高缩放控件**:工具栏网格组旁加 QLabel「琴键」+ QComboBox
  `combo_keys`,选项 = 「1 个八度 / 2 个八度 / 3 个八度 / 4 个八度」,
  **默认 2 个八度**(1280×760 窗口下 row_h≈29px,直接回应「琴键太小」;
  现 ROW_H=16 恒定,roll.py:21)。实现:roll.py 的 `ROW_H` 改名
  `DEFAULT_ROW_H = 16` 保留,`RollView` 新增实例属性 `self.row_h`(默认
  由 app.py 初始选择驱动);切档:`row_h = max(8, grid_h() // (12*n + 1))`
  (n=1..4 → 13/25/37/49 行),随后 `_clamp_scroll()` + `self._bg = None`
  (背景缓存失效)+ `update()` + `viewportChanged.emit()`(滚动条同步,
  RollPane._sync_bars 既有机制 roll.py:678-688)。
  **背景缓存键防御(评审建议采纳)**:缓存键(roll.py:200,现为
  width/height/scroll_x/scroll_y)加入 `self.row_h`——一行改动,任何未来
  路径漏掉切档时显式 `self._bg = None` 都不会复用旧行高背景。
  **ROW_H 全部引用点改 self.row_h**(实测 `grep -n "ROW_H" roll.py` 共
  **26 处**,评审指出初版清单漏 4 处,已补全)::21(定义,改
  `DEFAULT_ROW_H = 16` 保留)、:115(_center_vertically)、:119(max_scroll_y)、
  :132/:136(y_to_pitch/pitch_to_y)、:185/:187(follow_cursor 纵移)、
  :210-216(_ensure_bg 网格行段)、:222-241(_ensure_bg 键盘列段,含
  :223/:227/:231/:236/:241)、:277(已提交音符矩形)、**:288(pending/ghost
  幽灵音矩形,初版漏)**、:294(光标格高亮)、**:307(拖动 move/resize
  预览矩形,初版漏)**、:459(mouseMove d_pitch)、**:516/:517(_notes_in_rect
  框选命中矩形,初版漏;漏改则高行高下框选选不中音符)**、:535(wheel
  Shift 分支)、:647(RollPane vbar 单步)。
  **与现有滚动的冲突处理**:suppress_follow 状态**不**因切档改变;切档后
  follow_cursor 按新 row_h 居中(既有逻辑自然适配);4 档在极矮窗口下
  row_h 钳 8px 下限,可能仍需纵向滚动(max_scroll_y>0),滚动条机制不变。
- **「聚焦」按钮**:工具栏加 QToolButton「聚焦」(P10 统一尺寸),调
  RollView 新方法 `focus_content()`:
  - 横向锚点 = 选中音符区间中点(有选中时:`min(start)`..`max(start+len)`)
    否则光标 tick;`scroll_x = anchor*ppt - (width-KEY_W)/2`;
  - 纵向锚点 = 选中音符平均 pitch(有选中时)否则 edit_row;居中公式同
    follow_cursor 的纵移(roll.py:183-188);
  - 钳制 + 重绘;**不修改 suppress_follow**(纯导航语义,与 ←/→ 同类,
    12.2-4 仲裁表一致);无音符无选中时等价「居中到光标/编辑行」。
- **验收(桌面)**:
  1. --smoke:切 4 个档位后 `0 <= scroll_y <= max_scroll_y()` 恒成立、
     bg 重建不崩;focus_content() 在「有选中/仅光标」两种态下 scroll_x/y
     落在合法域;替换完成后 `grep -n "ROW_H" roll.py` 仅命中 :21 的
     DEFAULT_ROW_H 定义,其余 0 命中(评审要求的机械核对门,防漏改
     :288/:307/:516/:517 类点位);
  2. GUI 截图:2 个八度档下键名清晰可读(约 2 倍于现状行高);点「聚焦」
     → 视口跳到选中音符/光标居中;纵向滚动条随档位出现/消失正常;
     幽灵音/拖动预览/框选在新行高下与行对齐(不按 16px 绘制)。

### 13.5 电脑端琴键真实感渲染(P8)

改动全部在 `_ensure_bg` 键盘列段(roll.py:218-242)与 paintEvent overlay;
配色常量区(:55-64)更新:

1. **黑白键强对比 + 行高增大**:白键 `#FAF8F3`,黑键 `#0B0D11`(比现状
   #17191F 更深,与白键对比度拉开);分隔线 `#23262B`;黑键块保持
   `x=2..KEY_W-6` 缩进样式(:227),行高由 P7 默认 29px 承担「变大」;
2. **立体渐变**(行高 ≥20px 时启用,row_h<20 回退纯色防小行噪):
   白键纵向 QLinearGradient `#FBFAF7 → #E7E4DC` + 底缘 1px `#C9C5BB`
   阴影线;黑键纵向 `#2A2E38 → #0B0D11` + 顶缘 1px `#3A4048` 高光;
   渐变随行 y 现算(逐行 setBrush,QPixmap 缓存机制不变——渐变烘进背景,
   性能同 v2 实测预算);
3. **按压态**:previewNote 已有完整信号链(键盘列按下/滑动/抬起
   roll.py:382-388/:436-441/:487-489,现只发声不改绘制)→ `RollView` 新增
   `self.pressed_pitch`,在 preview 发射点同步赋值/清空;按压高亮画在
   **paintEvent overlay**(不进背景缓存,免整帧失效):pressed 行键块上叠
   40% 蓝(`QColor(91,141,239,102)` 同 COL_GHOST),实现取「同色半透明
   叠加」一种,验收看「按住键盘列任一键该键变色、抬起恢复」;
4. **音名标注**(:232-242)保留全音名(白键 字母+八度、黑键 0.75× 字号,
   SHOW_BLACK_LABELS=True),文字色随新底色微调:白键文字 `#2E3238`
   (现 #3A3F46)、黑键文字维持 `#9AA0AA`。

**验收(桌面)**:GUI 截图目测黑白对比明显强于旧版、白键/黑键有上下渐变、
按住键盘列键块变色抬起恢复;`--smoke` exit 0(overlay 绘制路径不崩)。

### 13.6 C 键红点与小节标尺(P9,含与诉求不符处的如实处置)

- **C(do)键浅红圆点(确认缺失,新增)**:`_ensure_bg` 键盘列循环内
  (:220-242)对 `pitch % 12 == 0` 的行新增:实心圆 `QColor("#D96A6A")`
  (浅红)、半径 3px、圆心 `(10, y + row_h//2)`,每个 C 行一个(C2..C6
  共 5 个),烘进背景缓存(随滚动移动,缓存键机制不变,roll.py:200);
  与 C3-C5 accent 描边(:228-231)并存不冲突(点在左缘,描边是外框)。
- **小节标尺:如实更正——已存在,本轮为增强而非新增**(盘点与本轮读码
  一致):paintEvent :319-331 已有小节竖线 + 小节号(bar+1)+ 拍位刻度
  `range(1,4)`。用户诉求「缺标尺」与代码不符,可能所指为:①拍位**数字**
  (现无,只有刻度短线);②旧版本观感记忆。本轮增强:在拍位刻度旁绘制
  拍位数字 2/3/4(拍 1 与小节号重合不画),QFont Segoe UI 7、色 `#6B7078`;
  小节号与刻度本体不动。**阈值如实更正(评审采纳)**:初稿的
  「BEAT_TICKS * ppt >= 40px 才绘制」在整个缩放域恒成立——实测
  BASE_PX_PER_TICK = 56/30 ≈ 1.867px/tick(roll.py:29-30),
  BEAT_TICKS×ppt = 448px@ZOOM_MIN 0.5 / 896px@zoom1 / 7168px@zoom8,
  数字永不隐藏;40px 判断仅作为防御性护栏保留(防未来 BASE 常量改动),
  不作为「隐藏」行为的依据。
- **验收(桌面)**:GUI 截图:每个 C 键左缘浅红圆点可见(C2..C6 共 5 个,
  随滚动正确移动);拍位数字 2/3/4 **恒显**(整个缩放域,评审更正后的
  可达口径);`--smoke` exit 0。

### 13.7 电脑端工具栏统一与同步控制(P10)

- **尺寸统一补全**:TOOLBAR_QSS(:56-72)只覆盖 QToolButton/QComboBox/
  QSpinBox,而新建/打开/保存/撤销/重做/休止/导出 MID 是 QAction
  (:427-452/:483-485),走 QToolBar 默认渲染 → 尺寸不一的根因。修法:
  全部动作类改 **QToolButton + setDefaultAction(QAction)** 形态
  (QAction 保留——shortcut/triggered/disabled 联动不动,QSS 自动生效,
  `_sync_enabled_state` :536-538 的 setEnabled 经 action 穿透到按钮);
- **新增同步控制**(与手机控制行同语义):
  - ⏮/◀/▶ 三个 QToolButton(checkable=False),置于试听旁,统一调
    `MainWindow._cursor_op(op)` 私有方法(P4 接收侧同一实现复用,避免
    两份代码):3→`engine.set_cursor_tick(0)`、1→cursor−grid_len、
    2→cursor+grid_len,后接 `roll.follow_cursor()` +
    `_sync_enabled_state()`(纯导航,不解除 suppress_follow);
  - act_rest 文案「休止」→「空音 0」(:449-450,tooltip 同步「空音 0
    (简谱休止符):空占一格,光标推进(Space 同效)」)——与手机 P3
    文案对齐;
  - BPM± 不加(PC 已有 QSpinBox 精确输入,:474-479;±1 按钮无增益)。
- **分组**:新建/打开/保存 | 撤销/重做/空音0 | ⏮◀▶ | 监听/试听 | 琴键档 |
  网格 | BPM | 拍号 | 导出 MID/导出简谱 | 手机状态(分隔线机制已有)。

**验收(桌面)**:GUI 截图:工具栏全部按钮等高(28px QSS 档),无 QAction
默认渲染的小按钮;点 ⏮◀▶ 光标移动与键盘 ←/→ 及手机 CC116 命令行为一致
(纯导航、不拽 suppress_follow);Ctrl+Z/Y/N/O/S 快捷键不回归;
`--smoke` exit 0。

### 13.8 简谱导出(P11):第一阶段(Phase A+B)本轮实现

**判断:工作量小,本轮实现「导出简谱」按钮。** 依据
`docs/research/jianpu-export.md` 实测结论:
- Phase A = 新文件 `jianpu.py` 纯标准库 ~300 行、零新增 pip 依赖(§0 一句话
  结论、§4 依赖声明「全部阶段零新增 pip 依赖」);
- 验收可自动化:Phase A 断言并入 `--selftest`(§4-A-4),Phase B 仅 GUI 手测
  (§4 里程碑表);
- 有 midi2pdf(MIT)完整算法可对照 + jianpu-ly(Apache-2.0)sdist 本地已下载
  实测过(§5 检查记录 2a-2d),规则风险已被上一轮调研消化;
- Phase C(应用内预览)/D(PDF,需 LilyPond,本机未装)/E(exe BASE_DIR)
  明确**不在本轮**(Phase E 的固定字面量导出目录可写性问题,v2 的
  BASE_DIR 冻结修复已把 exe 数据目录指向 exe 旁,风险进一步降低,仍列
  §13.12)。

**Phase A(`jianpu.py`,纪律与 engine.py 相同:不 import PySide6/winmm/
link/smf,只吃元组)**:
1. `convert(notes, bpm, *, key="auto", resolution=8, chord_policy="melody")
   -> JianpuScore`;入参 = `engine.sorted_notes()` 输出
   `(startTick, pitch, vel, lenTicks)`(engine.py:120-129 只读视图);
2. 内部 6 步固定顺序(§4-A-2):同音重叠修剪 → gap→休止 → 量化时值表
   (§3.3 表,×480 tick)→ 跨小节拆分+`~`tie+末小节补 0(§3.5,jianpu-ly
   会硬校验)→ pitch→(digit,accidental,oct_shift)(§3.1/§3.2,自然音位
   [0,2,4,5,7,9,11],黑键取下方自然音加 #/b,自动选调=最少临时升降号+
   复杂度权重表)→ 和弦按 (start,len) 精确分组(§3.6,不同长组不入和弦
   token,取最高音计数告警);
3. `JianpuScore.to_text()` → **jianpu-ly 输入语法**(`1=X` / `4/4` / `4=120`
   头,§3.9 决策:一份格式双用途,Phase D 免费获得);
4. 写盘走 Mimosa 钩子合规形态:仿 `companion.py:88-107`
   `_write_literal_export` 三连兜底链 → `jianpu.txt / jianpu_2.txt /
   jianpu_3.txt`,`open(os.path.join(BASE_DIR, "jianpu.txt"), "x",
   encoding="utf-8")`(字面量名;注意写盘函数放 companion.py/app.py 层,
   jianpu.py 只产字符串,与 build_song_smf/export_mid_bytes 分层一致,
   companion.py:66-85/:88-107);
5. `--selftest` 新增段(模式照 SMF 自测):音高表断言(1=C:60→`1`、61→`#1`、
   62→`2`、72→`1'`、48→`1,`;1=F:70→`4`)、时值表断言(480→`1`、960→
   `1 -`、1920→`1 - - -`、720→`1.`、240→`1\`)、跨小节拆分+tie 断言、
   末小节补 0 断言、和弦分组断言、自动选调断言(C 大调五声 → 1=C)。

**Phase B(app.py)**:
1. 工具栏「导出简谱」QToolButton(与「导出 MID」:483-485 并排,尺寸随
   P10 统一);
2. 选项 QDialog:调号下拉(C..B + 自动,默认自动)、量化精度(1/8、1/16、
   1/32,默认 1/8)、单声部(取最高音,默认)/和弦堆叠 单选;确定后
   `jianpu.convert(engine.sorted_notes(), self.bpm, ...)` → `to_text()` →
   字面量兜底链写盘 → statusBar + QMessageBox 提示路径与告警计数
   (被和弦策略忽略音数),完整仿 `_export_mid`(app.py:660-673 现行号,
   调研文档所引 :494-507 已漂移,实现时按现行号定位);
3. 导出结果弹窗附一行:「用 jianpu-ly 转 PDF 需安装 LilyPond(未检测到则
   仅落 txt)」——如实提示,Phase D 不在本轮。

**验收(桌面,本轮执行)**:
1. `python companion.py --selftest` 全绿(含简谱新断言段,退出码 0);
2. GUI 手测:空工程导出 → 仅休止的 txt 可生成;录入 C 大调旋律(含跨小节
   长音)→ txt 头 `1=C`、小节完整、人眼可读;改调 1=G → 头行变化;
   重名兜底链 jianpu.txt→_2→_3 生效;
3. `python companion.py --smoke` exit 0(导出对话框不参与 smoke,回归不崩)。

### 13.9 版本与协议增量摘要(v1.2,全文见 protocol.md §3.1/§11)

- **协议 spec_version 1.1 → 1.2(MINOR+1),MAJOR 保持 1**。增量 = 启用
  空闲位 **CC116** 为手机→电脑光标/BPM 遥控(值域 1-5,protocol.md §3.1)。
  铁律映射:未动任何已占用号语义 → 铁律 1 不触发;新号值域 = 纯新增 →
  铁律 2(MINOR+1);CC116 原「预留:手机 feature 掩码」意向在同一变更内
  改写作废(protocol.md §3.1,盘点确认 v1.0/v1.1 从未实装该意向,零兼容
  负担);117-119/104-106 心跳冻结不动(铁律 7);旧端收 CC116 →
  `decode_command` 返回 None 忽略(link.py:125 兜底),前向兼容成立(铁律 5)。
- **两端常量**:`link.py:24 PROTOCOL_MINOR = 1 → 2`;
  `CommandLink.kt:103 PROTOCOL_MINOR = 1 → 2`;随心跳 CC106/CC119 上报;
  CommandLink.kt 头注释 spec_version 文案(:10,:12)随常量同步。
- **自测耦合(companion.py,实现轮必改,否则 --selftest 失败)**:
  :555 `(106,1)` → `(106,2)`;:608 `PROTOCOL_MINOR == 1` → `== 2`;
  新增 CC116 decode 断言(1/2/3/4/5 通过、0/6/127 → None);
  :607 `FEATURE_KNOWN_MASK == 0b10111` 与 :685 `(107, 0b10111)` 不受
  v1.2 影响不变。
- **互通矩阵**:新 PC(1.2)+ 旧手机(协议 1.1)→ MAJOR 同全功能,旧手机
  不发 CC116,无感知;新手机(v1.3/协议 1.2)+ 旧 PC(1.1)→ MAJOR 同
  全功能,旧 PC 忽略 CC116,◀▶⏮/BPM± 按钮按下无效果(静默,升级提示由
  两端 UI 版本号显示承担)——任一端先行升级不破坏另一端。
- **CC107 bit0 的新消费者(非协议变更)**:手机端 P5 开始**读** bit0
  (监听开 → 本地静音仲裁,§13.2-8)。bit0 自 v1.0 起定义并发送,属
  「既有字段的终端侧启用」,不触发任何铁律;降级模式下手机忽略 CC107
  (protocol §6),仲裁按「未开监听」处理,已登记 §13.12。
- **文档同步(铁律 4)**:两份 protocol.md 已在同一逻辑变更内同步升 1.2,
  两份 design.md 同步追加本 §13(本轮设计轮已改毕,见文档头;同步脚本见
  末尾「设计轮实测检查记录」)。
- **软件版本**:MidiCompanion APP_VERSION "1.1.0"→"1.2.0"(companion.py:37);
  TinyMidiKeys versionCode 3→4、versionName "1.2"→"1.3"
  (app/build.gradle:14-15 现值实测 versionCode 3 / versionName "1.2")。

### 13.10 远程发布步骤(P12,gh 已登录 fanquanpp,repo+workflow 权限)

前置事实(本轮实测):两仓库 git 干净(MidiCompanion a9b19bf、TinyMidiKeys
b09b1b5)、均无 remote、无 tag;`du -sm dist/companion` = **103 MB**
(exe 2,225,417 B + _internal;任务书所写 94 MB 与实测不符,以实测为准);
APK app-debug.apk 实测 886,254 B;git 全局 user.name/email 未配置。

按序执行(两仓库各自独立,不做版本绑死):
1. **构建产物**(发布现场产出,产物不入库):
   - 电脑端:`MidiCompanion/build_exe.bat`(exit 0,产物 dist/companion/,
     v1.2.0);打包 zip:`dist/MidiCompanion-v1.2.0.zip`(内含 companion/
     目录与图标);
   - 手机端:`tools/gradle-build.bat assembleDebug`(exit 0,产物
     app/build/outputs/apk/debug/app-debug.apk,发布名
     `TinyMidiKeys-v1.3-debug.apk`);
2. **提交全部改动(评审指缺,必做)**:两仓工作区现状均有未提交的
   docs/design.md + docs/protocol.md 修改(基线 a9b19bf / b09b1b5,本轮
   `git status` 实测),实现轮还将产生代码与版本号改动——`gh repo create
   --source . --push` 推的是**当前分支**,**必须先提交**:`git config user.name
   fanquanpp && git config user.email fanquanpp@users.noreply.github.com`
   (全局未配置,仅 repo 本地,两仓各一次)→ `git add -A && git commit -m
   "v3 迭代:控制行常驻/空音0/播放线遥控/随身钢琴/琴键缩放聚焦/简谱导出"`
   (提交含全部文档 + 代码 + 版本号改动;后续步骤的 tag 必须指向该提交,
   否则远端与 Release 是不含 v3 内容的旧基线);
3. **建远端并推送**:
   `gh repo create TinyMidiKeys --public --source . --push --description
   "Android USB-MIDI 键盘 + 步进录入遥控(配套 MidiCompanion)"`;
   `gh repo create MidiCompanion --public --source . --push --description
   "Windows 步进钢琴卷帘 + 手机 MIDI 遥控伴生程序(PySide6)"`
   (--source . --push 自动添加 origin 并推当前分支 = 步骤 2 的提交);
4. **tag + Release**(MIT,README 已在库内;tag 打在步骤 2 提交上):
   - TinyMidiKeys:`git tag v1.3 && git push origin v1.3` →
     `gh release create v1.3 TinyMidiKeys-v1.3-debug.apk --title
     "TinyMidiKeys v1.3" --notes <RELEASE_NOTES>`;
   - MidiCompanion:`git tag v1.2.0 && git push origin v1.2.0` →
     `gh release create v1.2.0 MidiCompanion-v1.2.0.zip --title
     "MidiCompanion v1.2.0" --notes <RELEASE_NOTES>`;
5. **Release notes 必含**:协议 v1.2(CC116)说明;◀▶⏮/BPM± 需两端成对
   升级(旧对端静默忽略,仅音符模式不受影响);电脑端防火墙放行命令
   (protocol.md §9.6 netsh 命令);USB MIDI 使用指引(手机 USB 用途切
   MIDI);未签名产物 SmartScreen 风险提示;103 MB onedir 形态说明;
   简谱导出 txt 说明(Phase D PDF 需自装 LilyPond)。

**验收(发布轮执行,设计轮不跑 gh 写操作)**:gh repo view 两仓库 Public
可见、Release 附件可下载、tag 指向对应提交;附件字节数与本地产物一致。
(设计轮已核实的只有基线:`git log --oneline -1`/`git status --porcelain`/
`git remote -v`/`git tag` = 干净/无 remote/无 tag,以及 gh CLI 登录态为
任务书给定。)

### 13.11 验收清单索引(联调测试员用)

| 需求 | 验收检查点位置 | 本轮可执行性 |
|---|---|---|
| P1 删延音/力度 | §13.1 验收 1-3 | 构建+审查(手机检测豁免) |
| P2 控制行常驻 | §13.1 验收 4-5 | 构建+审查(同上) |
| P3 空音0 | §13.1 验收 3 + §13.7 截图 | 构建+审查+桌面截图 |
| P4 播放线遥控 | §13.1 验收 4-5 + §13.3 验收 1-3 | 桌面全可执行;真机联调顺延 |
| P5 随身钢琴 | §13.2 验收 1-5 | 构建+审查;听感顺延 |
| P6 播放线边界 | §13.3 验收 1-3 | 桌面全可执行 |
| P7 缩放+聚焦 | §13.4 验收 1-2 | 桌面全可执行 |
| P8 真实感渲染 | §13.5 验收 | 桌面截图 |
| P9 红点+标尺 | §13.6 验收 | 桌面截图 |
| P10 工具栏统一 | §13.7 验收 | 桌面截图 |
| P11 简谱导出 | §13.8 验收 1-3 | 桌面全可执行 |
| P12 发布 | §13.10 验收 | 发布轮执行(gh 写操作) |

联调顺序建议:§13.1 → §13.2 → §13.3 → §13.4-13.7 → §13.8 → §13.9 全量
--selftest 重跑 → §13.10。

### 13.12 风险与未验证项(v3 轮,如实)

1. **手机端全部条目未经真机验证**(本轮硬约束不做手机端检测):P5 合成器的
   CPU 占用(§13.2-4 为设计预算)、AudioTrack 实际延迟、控制行单行排布在
   实机宽度下的表现(§13.1-P4 降级自由度)、常驻行的误触率——全部顺延到
   下一轮用户实测;
2. CC116 启用后手机→电脑方向号段余量为零(protocol.md §2),未来新命令
   只能走保留值域扩展或 MAJOR+1;BPM± 与光标遥控共用单号值域是为此权衡;
3. 降级模式下 CC107 被忽略 → P5 并存仲裁在「降级 + 电脑开监听」时双声
   (§13.2-8 已登记,异常态可接受);
4. `engine.set_cursor_tick` 钳 ≥0(P6-5)是既有行为变更(原允许负光标),
   --selftest 若有依赖负光标的断言需同步修正(实现轮全量重跑确认;本轮
   grep 未见断言依赖,但未逐条排查 25 项测试内部值);
5. jianpu 转换器的「伪和弦」丢音有计数告警但属已知设计债(调研 §6);
   LilyPond 未装,Phase D 未实现;导出 txt 的 BASE_DIR 在只读安装目录的
   失败路径未测(exe 旁目录通常可写,风险低);
6. dist 体积实测 103 MB(任务书 94 MB 与实测不符,以实测为准);GitHub
   Release 单文件上限 2 GB,zip 体积未实测(发布轮核实);
7. 上轮遗留「WiFi 弹窗文案问题」未在本轮输入中给出具体现象,盘点全量核对
   未发现错别字/未定义引用(strings.xml:28-40、dialog_wifi、MainActivity
   :271-326)——若用户仍有具体文案诉求需补述,本轮未改动该区域;
8. P5 的 wavetable 查表混音在低端机(如 API 23 老设备)上的实时性未验证,
   实现轮若 CPU 超预算,降级路径 = 谐波 6→4(常量一处)。

### 13.13 设计轮实测检查记录(本轮命令与输出)

1. `python companion.py --selftest` → 末尾 `SELFTEST PASS`,exit 0(25 项
   基线,v1.1.0);
2. `diff MidiCompanion/docs/protocol.md TinyMidiKeys/docs/protocol.md` 与
   `diff ...design.md`:两仓副本仅差 TinyMidiKeys 侧头部 2 行
   (「本文档与 MidiCompanion 仓库 docs/ 同步维护…」+ 空行),正文一致;
3. `du -sm dist/companion` = 103;`ls -l companion.exe` = 2,225,417 B;
   APK = 886,254 B;`git tag`(两仓)均空;`git remote -v` 均空;
   `git log --oneline -1` = a9b19bf / b09b1b5;
4. 关键行号复核(Read):MainActivity.kt(全 425 行)、CommandLink.kt(全
   372 行)、activity_main.xml(全 319 行)、strings.xml(全 43 行)、
   PianoView.kt(全 254 行)、MidiEngine.kt(全 313 行)、UdpLink.kt
   (send :374-383)、app/build.gradle、roll.py(全 688 行)、link.py
   (全 291 行)、engine.py(set_cursor_tick :245-250)、app.py(工具栏
   :421-488、路由 :707-933、smoke :973-1021)、companion.py(:58-107、
   版本常量 :26-37)、protocol.md(全)、jianpu-export.md(全)、
   selftest 断言 grep(:555/:607-608/:683-685)。
5. 独立评审轮复核(2026-11-30,五条必改全部实测核实后修订):
   `python -I -c` 计算 0.9995^3969 = 0.1374(90ms=3969 样本)、到 1e-4 需
   18416 样本 ≈ 418ms、BASE_PX_PER_TICK = 1.8667、BEAT 间距
   448/896/7168px@zoom 0.5/1/8(拍位数字阈值恒成立);`grep -n "ROW_H"
   roll.py` = 26 处(漏 :288/:307/:516/:517);`grep -rniE
   "sustain|velSeek|velMode|velocityFixed|fixedVelocity|velLabel" app/src`
   例外确认 = MidiEngine.kt:233 + UdpLink.kt:413;
   `grep -n "isBlackNote|blackHeight" PianoView.kt` 确认 isBlackNote 唯一
   调用 :219、blackHeight 仍被 rebuildGeometry :92 使用(评审
   blackHeight 死代码说法部分不成立,文档已如实更正)。
6. 独立评审第二轮复核(2026-11-30,一条必改 + 三条建议核实后修订):
   `grep -n "当前 = " protocol.md` 实测 :80 CC119 与 :95 CC106 仍写
   「当前 = 1(v1.1 起…)」→ 与 :3 spec_version 1.2 矛盾,两格已改
   「当前 = 2(v1.2 起;1.1 为 1,v1.0 为 0)」;陈旧行号 `sed -n` 逐条
   核实并刷新——MainActivity.kt:238(engine.noteOn 经 outNoteOn,:249 实为
   outCc 的 udp 分支)、:99/:186-194(通道选择器)、MidiEngine.kt:230-235
   (panic,原引 :176-181 实为 openOutputPort 块)、:242-248(入队)/
   :270(port.send),protocol.md :24/:37/:38/:44 四处已改;
   §13.2-1 缓冲单位统一(getMinBufferSize 返回字节,2048 帧×2B)与
   §13.2-8 setMuted 翻转即 30ms 斜坡收音(评审建议采纳)。

---

## 14. v4 迭代规格(2026-11-30 定稿)

> **范围**:用户第 4 轮迭代诉求 F1-F9(编号沿用任务书)。基线 = 迭代三已
> 交付并发布(电脑端 v0.3.0 Release/APP_VERSION 1.2.0,手机端 v1.3.0
> Release/versionCode 4,均已装机)。§1-§13 不变。
> **行号引用**:2026-11-30 本设计轮与独立评审轮对两仓库 Read/grep/命令
> 实测(评审轮修正了 HEAD 前移带来的漂移,见 §14.0);工作区状态盘点见
> §14.0。
> **协议**:v4 无新增 CC/值域/传输语义(F5 编辑为纯电脑端本地功能,F2 为纯
> 手机端布局改动),protocol.md **维持 spec_version 1.2 不升版**;两仓
> protocol.md 本轮零改动。任务书中"CC84/85/86 播放线遥控"经全仓 grep
> `CC8[456]` 零命中实为 **CC116**(link.py:37 CC_CURSOR_CTRL=116,
> protocol.md §3.1 :78),按落盘事实结案,不构成协议变更。
> **版本矩阵**:MidiCompanion **1.2.0 → 1.3.0**;TinyMidiKeys
> **1.3(versionCode 4)→ 1.4(versionCode 5)**;协议握手不变。
> **验收口径(本轮恢复全量真机测试,较 v3 收紧)**:桌面端每条目 = 代码 +
> `python companion.py --selftest` / `--smoke` 全绿 + QT_QPA_PLATFORM=
> offscreen PrintWindow 截图人工比对;手机端每条目 = 代码 +
> `tools/gradle-build.bat assembleDebug` 退出码 0 + **adb 真机安装/截屏/
> input tap 实测**(Redmi K60 Ultra,延续迭代二/三全量真机要求)。
> **独立性口径(F7)**:两端各自"拔线可用"是验收项,不是口号——逐条给出
> 拔线场景操作步骤(§14.7)。

### 14.0 基线盘点(本轮实测:git log/status/diff + 逐文件 Read/grep;独立评审轮修订)

两仓 HEAD 与工作区(实测命令:`git -C <repo> log --oneline -3`、
`git -C <repo> status --short`、`wc -l <files>`;**评审轮复核 2026-11-30
22:20**:两仓 HEAD 已前移——MidiCompanion **2eecd19** "v0.3 电脑端迭代:
琴键缩放聚焦/真实感/C键红点/小节标尺/播放线边界"、TinyMidiKeys **411507f**
"v1.3 手机端迭代:随身钢琴+控制常驻+播放线遥控";`git rev-parse origin/master
HEAD` 两仓均相同(已推送);MidiCompanion 工作区仅剩 `M docs/design.md`
(即本 §14 增补),TinyMidiKeys 工作区干净):

| 仓库 | HEAD(= origin/master) | 工作区 |
|---|---|---|
| MidiCompanion | **2eecd19** "v0.3 电脑端迭代…" | 仅 M docs/design.md(本节) |
| TinyMidiKeys | **411507f** "v1.3 手机端迭代…" | 干净 |

**迭代三成果已全部提交进 HEAD**(2eecd19 含 roll.py:85 COL_C_DOT 红点、
jianpu.py、CC116;411507f 含 LocalSynth.kt/控制行常驻);远端与 Release
现状见 §14.9(F9 按既有仓库口径重写)。

F2 结论(实测;**评审轮以产物与真机证据复核后修订**):控制行常驻**已随
411507f 构建进 07:42 的 app-debug.apk 并已发布、已装机**——证据链:
①`aapt dump xmltree app-debug.apk res/layout/activity_main.xml`(build-tools
34.0.0)显示静态布局:line=85 的 rollRow LinearLayout 内含 **11 个 Button**,
全 APK 该布局共 16 个 Button,无 visibility 动态控制节点;
②`dexdump -d classes3.dex`(MainActivity 所在 dex,`Class descriptor:
'Lcom/fanqu/tinymidikeys/MainActivity;'` @dex3)全 dex 文本
`grep -c setVisibility` = **0**,renderRoll 方法体仅 setText/setEnabled;
③真机(adb devices: a5c4e730)`dumpsys package com.fanqu.tinymidikeys`:
versionCode=4 / versionName=1.3 / **lastUpdateTime=2026-11-30 20:27:29**;
④`cmp` 本地 app-debug.apk 与 Release v1.3.0 资产 TinyMidiKeys-v1.3.0-debug.apk
**逐字节相同**(877,952 B)。源代码侧(activity_main.xml:74-284 静态
rollRow、MainActivity.kt:359-388 renderRoll 只置灰、CommandLink.kt:357
canCommand 无 alive 门、`grep .visibility MainActivity.kt` 零命中)与产物
一致。**因此"根因 = 手机跑旧 APK"的最初断言被推翻**:若 20:27 装的
就是该包,常驻布局应已生效。症状真实存在,真实根因未定位——候选:用户
观察的是更早的会话/记忆、或该包在某场景下仍表现异常(如连接态某路径
触发布局变化)。**F2 收口改为:先复现、再下结论**(§14.2),不得按
"仅重装即可"结案。

### 14.1 F1 电脑端工具栏溢出(固定两行 + 最小宽度强制)

**根因(实测)**:app.py:432 `tb.setFixedHeight(42)` 单行 QToolBar;
TOOLBAR_QSS(app.py:58-74)`min-width: 52px; padding: 0 10px`。现有控件
23 个(12 QToolButton + 4 QLabel + combo_keys/combo_grid/spin_bpm +
导出×2 + lbl_phone),逐个按 min-width 累加 ≈1700px+;1280 宽窗口可用
~1264px → 右侧"导出 MID / 导出简谱 / 手机:--"被裁。QToolBar 默认不换行
不折叠,超出即丢(与盘点一致:app.py:431-434 + :439-532 共 26 处
addWidget/addSeparator)。

**方案:固定两行,不许动态增减行、不做自适应折叠**(自适应仅在 <1280px
时仍裁切,违背 F1"任何窗口宽度下全部按钮可用";1280 是最低支持宽度,
两行在 1280 下核算有余量,见下):

```
第 1 行(工程/撤销/步进/光标):新建 | 打开 | 保存 ‖ 撤销 | 重做 | 空音0 ‖ ⏮ ◀ ▶
第 2 行(监听/视图/参数/工具/导出):监听 | 试听 ‖ 琴键[2▾] 聚焦 ‖ 网格[1/8▾] BPM[120] 拍号[4/4▾] ‖ [选中][画笔][橡皮][分割] ‖ 导出MID | 导出简谱 ‖ 手机:-- 
```

实现:
1. `self.addToolBarBreak()` 后 `self.addToolBar("edit")` 建第二行 `tb2`,
   同样 `setMovable(False)`、`setFixedHeight(40)`(第 1 行保持 42;两行
   合计 82px,roll 区 setMinimumSize(640,360) 不变)。
2. QSS 收紧:QToolButton `min-width: 44px; padding: 0 8px`(app.py:61);
   ⏮◀▶ 与 §14.5 四个工具按钮走新类
   `QToolButton[iconBtn="true"] { min-width: 28px; padding: 0 4px; }`
   (_tool_button 加 icon 参数 setProperty)。
3. **最小宽度强制(评审必改)**:app.py:401 仅 `self.resize(1280, 760)`,
   无 setMinimumWidth——用户缩窗 <1280 时固定两行必然再裁,与 F1"任何
   窗口宽度下全部按钮可用"矛盾。实现:`self.setMinimumWidth(1280)`
   (MainWindow.__init__,resize 前);随之 --smoke 既有 resize 极值断言
   (app.py:1173 `win.resize(700, 380)`,run_smoke 函数体内)改为 resize 后断言
   `win.width() >= 1280`(钳制生效)。
4. **1280px 无遮挡核算(评审必改:按 QSS 盒模型重算)**:QSS min-width
   作用于**内容盒**,左右 padding 8×2 + 边框 1×2 需另加——两字文字钮
   实宽 ≈ max(44, 文本) + 16 + 2 ≈ **62px**(非 44px),icon 钮 ≈ 28+8+2
   = 38px。重算(实测口径,ppt 由实现轮以 --smoke geometry 断言兜底):
   第 1 行 = 6×62 + 3×38 + 6×6 ≈ **522px**;
   第 2 行 = 监听/试听/聚焦/吸附/导出MID 5×62=310 + 导出简谱(4字)≈72
   + 琴键 38+77 + 网格 38+103 + BPM 38+117(含上下钮) + 拍号 38+89
   + 工具组 4×38=152 + lbl_phone 80 + 8×6 separators ≈ **1202px**
   < 1264px(1280 窗口去边框),**余量仅 ~62px**——任何字体渲染偏差都可能
   裁掉"手机:--"。两个防线:①--smoke 在 offscreen 1280×800 下断言
   第 2 行每个子控件 `geometry().right() <= toolbar.width()-4`
   (**硬门,不达标即失败**);②若断言失败,预案按序:iconBtn 类再收窄
   (28→24)、lbl_phone 移入状态栏(statusBar 永久件,app.py 已有
   lbl_udp 先例)、导出 MID/简谱合一个带菜单的 QToolButton。
5. 拍号由纯 QLabel(app.py:518 `_make_label("拍号 4/4")`)改 QComboBox
   (§14.5 之末),行高不变。
6. 工具组 4 个编辑按钮(§14.5)放第 2 行末段前,X Studio 截图样式:
   icon-only 28×28 互斥 checkable,与 F1/F2/F3/F4 快捷键并存(快捷键 =
   同一 QAction 的 shortcut;F3/F4 全仓 grep 零占用,实测无冲突)。

验收:
- [ ] MainWindow setMinimumWidth(1280) 生效:--smoke(app.py:1173
      resize(700,380) 处)后断言实际宽度 ≥1280;
- [ ] --smoke 两行 geometry 断言(offscreen 1280×800)通过(硬门);
- [ ] PrintWindow 截图 1280 宽与 1920 宽各一张,第 2 行末尾"手机:--"
      完整可见(人工比对);
- [ ] `python companion.py --selftest` / `--smoke` 全绿(本轮已预跑:
      `python companion.py --selftest` = SELFTEST PASS 退出码 0;
      `QT_QPA_PLATFORM=offscreen python companion.py --smoke` = 退出码 0;
      实现轮改码后须重跑留档)。

### 14.2 F2 手机端控制行常驻收口(先复现症状,再定位根因)

**口径修订(评审必改)**:常驻布局已随 411507f 构建、发布、装机
(证据链见 §14.0:APK 内 rollRow 静态 11 Button、dex 零 setVisibility、
真机 20:27 已装 v1.3、本地包与 Release 资产逐字节相同)。"旧 APK"
假设不成立,**症状真实存在但根因未定位**。本轮收口按"复现优先"执行:

1. **复现(第一优先)**:真机 a5c4e730 上以当前已装包
   (versionCode 4,lastUpdateTime 2026-11-30 20:27:29)冷启动 →
   `adb exec-out screencap` 截图 → 人工核对 rollRow 是否可见;
   再插 USB 连接电脑 → 截图 → 比对是否"连接后新增一行"。
   - 若**无法复现**(常驻已生效):向用户确认其观察场景(会话时间/版本),
     F2 以"已生效 + 复现失败记录"结案,留档两张截图;
   - 若**复现成功**:按截图定位异常路径(如某连接态代码改了布局、
     rollRow 被挤出屏等),再修。
2. **显隐逻辑审查清单(三项零命中为过,本轮已在产物/源码双侧核实)**:
   ① MainActivity.kt 无任何 `.visibility` 赋值;② renderRoll(:359-388)
   只 `isEnabled` 置灰;③ CommandLink.kt:357 canCommand 无 alive 门;
   ④ APK dex(classes3,MainActivity 所在)零 setVisibility 调用。
3. **3200px 横屏宽度核算(评审修订:density 实测 560 非 480)**:
   `adb shell wm density` = **560**(缩放 3.5),`wm size` = 1440x3200,
   可用宽度 = 3200/3.5 ≈ **914dp**(不是最初文档的 1050dp)。按实际标签
   (网格−/1/8▾/网格+/空音0/◀/▶/⏮/试听/BPM−/BPM 120/BPM+,11sp 中文
   ≈15dp/字、数字 ≈8dp/字 + paddingH 12dp/钮)最坏组合(1/128▾ +
   BPM 239)逐项累加 ≈ **586dp** < 914dp,**单行成立,余量 ~328dp**。
   **lblBpm 有 `layout_weight="1"`(activity_main.xml:258-262 实测,
   宽 0dp 吃掉行内全部余量)是本行不溢出的主要保险**——BPM 标签伸缩
   吸收差值,其余按钮 wrap_content 不受字体偏差影响。结论:保持单行
   (行数恒 1,天然满足"不许动态增减行");留档本次 560dpi 核算。

验收(真机,全量):
- [ ] 复现轮截图两张(未连接/已连接)留档,并给出明确结论
      (复现失败→结案记录;复现成功→根因定位记录);
- [ ] 若出修复代码:`tools/gradle-build.bat assembleDebug` 退出码 0 +
      adb install -r + 重复复现流程验证修复;
- [ ] 未连接时点击「试听」无崩溃无发声(logcat 无 FATAL)。

### 14.3 F3 C 音红点复查(定位修订:代码已在最新 exe 中,视觉太弱是主因)

**定位结论(评审轮实测修订,原"旧 exe 不含红点代码"的表述被推翻)**:
红点代码**已随 2eecd19 提交进 HEAD**(roll.py:85 COL_C_DOT、:307-310
drawEllipse 实测在位),且**17:03 构建的 dist/companion/companion.exe
内嵌 PYZ 已含红点代码**——实测:解析 build/pyinstaller/companion/PYZ-00.pyz
(mtime 17:03)TOC,`marshal.loads` 后 zlib 解压 roll 模块(60,565 字节),
`b'D96A6A'` 命中 **1 次**。评审轮曾断言该 exe 与 Release v0.3.0 的
MidiCompanion-v0.3.0-win64.zip 内 exe 同一构建,**本轮未能复验**
(42MB 下载网速 ~5-12KB/s,35 分钟未完成已放弃);本地 17:03 构建
PYZ 已直接证实(D96A6A ×1 / roll 模块 60,565 字节),zip 同一性留待
网络良好时复验或由实现轮按本节验收口径确认。
**因此"用户运行的 exe 根本不含红点代码"不成立**:真实根因只能是
①视觉太弱(3px 半径 #D96A6A 在 ≥20px 行高下确实偏弱,C3-C5 的
COL_KEY_ACCENT 蓝框 :304-306 同键叠画分散注意),或 ②用户运行了
17:03 之前的更早 exe(无法证实)。**实现轮动作:先确认用户实际运行的
exe 版本(构建时间/Release 下载记录),再按下方方案修复视觉**。
修复方案本身不受根因修订影响,保留:

修复(全部烘入 _ensure_bg 缓存,roll.py:247-324):
1. 半径 3 → 4,色 #D96A6A → **#E05A4E**(对比度提高);仍只画
   `pitch % 12 == 0` 的白键 C(pitch_to_y 白键行),圆心 x=10、y 行居中。
2. 加 1px 深描边 `QPen(QColor("#7A2E28"), 1)`,浅底深边白键上可辨;
   同键 accent 蓝框让位——`pitch % 12 == 0` 时跳过 :304-306 的
   drawRect(消除同键叠画)。
3. 绘制顺序固定为:渐变 → 键描边 → accent → **红点** → 音名文本
   (几何上红点 x=10 与右对齐文本不相交,顺序调整属防御,防将来
   label 改左对齐遮挡)。

验收:
- [ ] offscreen PrintWindow 截图:红点在 C2..C6 每个 C 键可见、无蓝框
      叠画;琴键 2 八度(默认)与 4 八度(row_h 最小)各一张人工比对;
- [ ] 确认用户实际运行的 exe 版本(构建时间/下载记录)并留档;
- [ ] 新 exe 发布后用户复验;`--selftest`/`--smoke` 全绿。

### 14.4 F4 钢琴键盘美化(JDXI-Editor 绘制缝合 + Noteahead 参数翻译)

**选型(候选许可证本轮实测)**:`gh api repos/<repo> --jq .license.spdx_id`
逐个验证——markxbrooks/JDXI-Editor = **MIT**(LICENSE 文件实测:内容含
"MIT License … Copyright (c) 2025 Mark Brooks");ouestlabs/audio-ui =
MIT(220★);clinuxrulz/tool-kitty = Unlicense;juzzlin/Noteahead 与
pedrolcl/VMPK = GPL-3.0(**只可读参数不搬代码**);OpenNBS = GPL-3.0。
**缝合主源 = JDXI-Editor**(MIT,纯 PySide6 QPainter,与本项目同栈;
jdxi_editor/ui/widgets/piano/key.py 232 行本轮已全文读取,绘制段
:177-204 渐变、:41-44 按压高亮条、:46 描边);**视觉增强参数 =
Noteahead VirtualKeyboard.qml**(GPL → 只翻译数值不复制代码,走 §9
"GPL 仅参考思路"先例)。

**缝合方案(改 roll.py:278-324 _ensure_bg 键盘列段,不改控件结构)**:

| 项 | 现值(roll.py 实测) | 改为(出处) |
|---|---|---|
| 白键渐变 | 2-stop COL_KEY_W_TOP→W_BOT(:289-294) | 4-stop:顶缘 ×1.12 暗缘、8% 处 ×1.02、中段 #FFF、底 #F0F0F0(Noteahead 数值);按下 ×1.22/1.10 |
| 黑键渐变 | 2-stop COL_KEY_B_TOP→COL_KEY_BLACK(:287-288) | 4-stop #333→#000→#111 + 底部 2px #000 投影层(Noteahead);按下顶 #505050(JDXI key.py:26-27) |
| 键缝 | COL_KEY_DIVIDER 单色底块(:277) | 白键间 1px #5F5F5F 暗缝 + 相邻 1px 白 α0.6 亮缝成对(Noteahead) |
| 黑键几何 | 黑键与白键同高整行块(:283-285) | **骑缝真黑键**:高 = row_h×0.62、宽 = 白键宽×0.62(ouestlabs audio-ui piano.ts 布局数学,MIT),画在两白键交界处,底下垫 α0.3 黑投影;row_h<20px 时回退现整行块(与渐变降级共用阈值) |
| 键描边 | 无 | 1px QColor(60,60,60)(JDXI key.py:46) |
| 按压反馈 | pressed_pitch 整键变色 overlay(:384-397 paintEvent) | 保留 overlay + 叠加键底 4px QColor(255,0,0,100) 高亮条(JDXI key.py:41-44);P8 语义不变 |
| C 标注 | 音名文本 :314-318 + 红点(§14.3) | 保留;红点色备选 JDXI MIDDLE_C_COLOR #D0473B(经 §14.3 深描边后视觉同级,实现轮二选一) |

不回归约束(逐项验收):行高缩放(octaves_visible 1-4,roll.py:142-157)、
聚焦(focus_content :716)、音名标注(白键全标/黑键 SHOW_BLACK_LABELS :80)、
红点(§14.3)、键盘列点击试听(mousePressEvent :484-491)、按压 overlay
(pressed_pitch)、_bg_key 缓存键(roll.py:254-257 含 row_h)继续生效;
黑键骑缝几何**不新增缓存键维度**。

验收:
- [ ] offscreen PrintWindow 截图 row_h 三档(≈96/48/20),立体感人工
      比对照 PianoView.kt 色板(白 #F3F1EC / 黑 #17191F,:221-224)不低于;
- [ ] 键盘列点击试听、C 红点、音名、缩放、聚焦逐项操作回归通过;
- [ ] §9 缝合表登记:JDXI-Editor(MIT,搬绘制参数)、ouestlabs/audio-ui
      (MIT,搬布局数学)、Noteahead(GPL,仅数值翻译不搬代码)。

### 14.5 F5 完整编辑器(四工具 UI + engine.split_note + 选区增强)

**关键定位(实测)**:画笔/框选/移动/改长**已全部实现**——roll.py:497-505
画笔、:517-521 框选、:566-577 移动、:579-585 改长;engine.py:282 add_note /
:295 delete_notes / :304 move_notes / :325 resize_note 全带撤销
(_push_undo,moves_cursor=False)。用户"不能鼠标放音符"的根因是**零 UI
入口**:工具仅 F1/F2 快捷键切换(roll.py:679-682),工具栏无编辑工具按钮。
F5 = 补 UI 入口 + 新增橡皮/分割 + engine.split_note + Shift 加选。

实现顺序(依赖序):
1. **engine.split_note(note, at_tick)**(engine.py 新方法,~25 行):
   note ∈ self.notes 且 `start+min_len < at_tick < start+len-min_len`
   (min_len = engine.grid_len(),切点由调用方先吸附)→ 删旧、加
   `(start,pitch,vel,at-start)` 与 `(at,pitch,vel,end-at)` 两新音;
   **单条 undo 原子项** `_push_undo(added=[左,右], removed=[旧],
   moves_cursor=False)`(engine.py:363-368 现有语义直接满足"一次
   Ctrl+Z 整体还原");切点不合法返回 None,调用方状态栏提示不弹窗。
   selftest 断言:split 后 notes 数 +1、覆盖时长不变、undo 一次还原、
   redo 一次回到两半。
2. **roll.py 工具扩展**:`self.tool`(:111)取值扩为
   "select"|"paint"|"erase"|"split";mousePressEvent(:481)加 erase 分支
   (命中即 engine.delete_notes + selection.difference_update,复用右键
   :524-530 路径)与 split 分支(_hit_note → _snap(点击 tick,:468)→
   钳入合法内区间 → engine.split_note;None 时 statusMessage);
   mouseMoveEvent 加 erase 拖删(沿途 _hit_note 实时删,无需矩形);
   右键快删/rubdel 框删保留不动(:532/:598-603)。
3. **app.py 工具栏 4 按钮**(第 2 行,§14.1):QAction("选中/画笔/橡皮/
   分割")→ 4 个互斥 checkable QToolButton(**经 _tool_button(defaultAction=…)
   走现有 QSS 路径,与现有按钮样式一致**;QActionGroup 互斥),checked →
   `roll.tool`;快捷键 F1/F2 保留(roll.py:679-682),F3=橡皮、F4=分割
   (QAction shortcut;F3/F4 全仓 grep 零占用,实测无冲突);
   按钮 checked 态与 roll.tool 双向同步。
4. **Shift 加选**:mousePressEvent :508-511 Ctrl 对称差旁补
   `elif mods & ShiftModifier: self.selection.add(note)`;Ctrl 对称差、
   空点清选区(:518-519)、Ctrl+A/Escape(:703-706)维持。
5. **拖拽阈值**:move/resize 引入 `QApplication.startDragDistance()`:
   |dx|+|dy| 未超阈值不置 moved、不画预览;paint/erase/split 无阈值
   (按下即生效,X Studio 同)。
6. **编辑发声(与监听转发共存)**:画笔落音时经 `_preview_note`
   (app.py:806-818,GS ch2,懒开 GS)发一声并 300ms 自动 off
   (QTimer,独占失败静默不阻塞编辑);erase 不发声、split 不发声
   (切分非新音高);监听开关与编辑互不依赖。手机录入与鼠标编辑混用:
   未决群组 PendingGroup(engine.py:64-82)语义不动,undo 栈混排 LIFO
   还原(现状天然支持,如实登记)。
7. **与步进提交的竞态(评审补充,登记为已知行为 + 缓解)**:
   engine._commit_group(engine.py:219-232)整格替换按**值**删除与
   [lo,hi) 相交的旧音符;若用户正拖拽某音符而手机步进提交落同一格,
   旧音符被按值删除,松手时 move_notes(engine.py:307-311
   `if n not in self.notes: continue`)**静默 no-op**,且 roll.selection
   残留陈旧元组。缓解(实现轮):在 opPerformed 提交路径后统一
   `self.selection = {n for n in self.selection if n in self.engine.notes}`
   (一次蒸馏,覆盖 move/resize/split/外部提交全部路径);竞态本身不改
   _commit_group 语义,登记 §14.10。

验收:
- [ ] selftest 断言 split_note 四条(见 1)全过;
- [ ] --smoke 增补纯逻辑断言:erase 后 notes 数减一、split 后 undo 还原;
- [ ] offscreen PrintWindow:第 2 行四工具按钮互斥 checked 态截图;
- [ ] 开发机手测:画笔拖 3 音 → Ctrl+Z 一次全消;分割 1 拍音 →
      Ctrl+Z → 还原;画笔落音有声(监听关/开两种状态各测一次);
- [ ] F7 独立性:全程无手机连接完成上述操作(§14.7)。

### 14.6 F6 滚轮纵向 + 明确分割线

**滚轮方向翻转(实测确认现状相反)**:roll.py:633-646 wheelEvent——
Ctrl=缩放(:636-641 保留)、Shift=纵向、**普通=横向**(:645
set_scroll_x)。改为:**普通滚轮 = 纵向** `set_scroll_y(..., user=True)`
(走 :195-204,user=True 置 suppress_follow 暂停纵向自动跟随,数据变更
经 follow_data_change :215-219 恢复——机制原样复用,仅换分支);
**Shift+滚轮 = 横向**
`set_scroll_x(self.scroll_x + (d.y() + d.x()) / 120 * 60)`(保留现
:645 的 d.y()+d.x() 合式,兼容倾斜滚轮)。底部横向滚动条已存在
(RollPane.hbar :779-782)、纵向 vbar :778,无需新增。
**已知行为(登记,非本轮引入)**:follow_cursor(roll.py:221-241)的
水平分量在每次 locate(键盘 ←/→、标尺点击、光标类 CC116)时会覆盖
手动横向滚动——纵向已对称解决(suppress_follow),横向无对应机制;
若"手动横滚优先"体验要成立,可考虑对称的 suppress 机制,本轮登记为
已知行为,不强制实现。

**分割线三条(视觉规格,均 1px)**:
1. 键盘列右缘竖线:_ensure_bg 键盘列绘制末尾(roll.py:324 p.end() 前)
   `fillRect(KEY_W-1, RULER_H, 1, h-RULER_H)` 色用 COL_BAR(#3E444C)
   烘入缓存;
2. 标尺底缘整宽横线:现 :432 只画键盘列那 1px(`fillRect(0, RULER_H-1,
   KEY_W, 1)`),扩为整宽 `fillRect(0, RULER_H-1, w, 1)`(paintEvent
   标尺段尾,不烘缓存——标尺本就每帧重画);
3. 工具栏底缘:TOOLBAR_QSS(app.py:59)QToolBar 加
   `border-bottom: 1px solid #3A3F46`,两行工具栏各自生效。

验收:
- [ ] 手测:普通滚轮 = 上下移(suppress_follow 生效,光标/录入后
      follow_data_change 恢复跟随);Shift+滚轮 = 左右移;
- [ ] PrintWindow 截图:工具栏/键盘列/标尺三条边界线清晰可辨;
- [ ] Ctrl+滚轮缩放回归不破;`--selftest`/`--smoke` 全绿。

### 14.7 F7 两程序独立性(解耦清单,逐点实测)

**电脑端现状:已基本独立**(实证):所有功能(新建/编辑/试听/导出 MID/
导出简谱/网格/BPM)不依赖手机——monitor_on 只是转发开关(app.py:632-647),
UdpLink 永远在听(app.py:542-548 "always listening"),lbl_phone 显示
"手机:--"仅为状态。残留连接依赖逐点核查:

| # | 依赖点 | 现状(实测) | 处置 |
|---|---|---|---|
| 1 | 编辑发声 | _preview_note(app.py:806-818)只走 GS,不看手机 | 不动(已独立) |
| 2 | 撤销/重做/空音 | engine 纯本地;CC113/114 仅手机→电脑方向 | 不动 |
| 3 | 试听 Audition | io 直发 GS,与 phone_out 无关 | 不动 |
| 4 | 导出 MID/简谱 | smf.py/jianpu.py 纯本地 | 不动 |
| 5 | 心跳/降级 UI | _link.online 仅影响 lbl_phone 文案与 monitor 自动关(app.py:988-995) | 不动(属"增强而非必需") |
| 6 | 画笔落音发声(§14.5-6 新增) | — | 实现时走 GS-only 路径,不得 require 手机在线 |

电脑端独立验收:**拔线全流程**(实现轮执行)——不插手机冷启动 exe →
新建工程 → 画笔放 8 音 → 分割/移动/改长/删除 → 试听有声 → 导出 MID +
导出简谱(两文件落盘非空)→ 全程零报错。设计轮仅核查代码路径,
**未实际跑此流程,如实声明**。

**手机端现状:随身钢琴已独立**(实证):LocalSynth.kt 本地合成,
MainActivity.kt:483-491 onNoteOn → synth.noteOn 本地发声 + outNoteOn
上报(两路并行互不阻塞),:393-397 setMuted 仲裁 =
`!localSoundOn || (alive && monitorOn)`——未连接时 alive=false,本地
照常发声;控制行常驻(§14.2)。**需解耦点:无**——连接只是增强(电脑
监听发声、卷帘遥控、BPM 同步)。手机端独立验收:**拔线全流程**——
不连任何设备冷启动 → 弹奏有本地声音 → 八度切换正常 → 控制行可见可点
(发送静默)→ logcat 零 FATAL。

### 14.8 F8 迭代三遗留复查(盘点结论:三项已提交进 HEAD 并发布,零项需补码)

| 遗留项 | 盘点结论(实测) | v4 动作 |
|---|---|---|
| 简谱导出 | **已实现**:jianpu.py 369 行(PPQ=480 对齐 engine、auto_key 少升降号择调、DURATION_TABLE 全时长)、companion.py:130 export_jianpu_text(jianpu.txt/_2/_3 链)、app.py 导出对话框、selftest 含 jianpu 断言 | 随 1.3.0 发布;"拔线导出简谱落盘非空"入 §14.7 验收 |
| 播放线遥控 | **已实现,协议为 CC116 而非任务书 CC84/85/86**(全仓 grep `CC8[456]` 零命中;link.py:37 CC_CURSOR_CTRL=116 值域 1-5;protocol.md §3.1 :78;app.py:933-962 _cursor_op/_bpm_step;手机 CommandLink.kt onCursorOp + ◀▶⏮/BPM± 按钮) | 任务书条目按 CC116 口径结案;随新 APK 真机验证(§14.2) |
| 随身钢琴 | **已实现**:audio/LocalSynth.kt(AudioTrack 流式,30ms 斜坡收音)+ MainActivity 本地发声/仲裁 + PianoView 力度恒 100(VELOCITY_DEFAULT) | 随新 APK 真机验证(§14.7 手机端拔线流程) |
| 迭代三存量 | **已全部提交进 HEAD 并推送**(2eecd19 / 411507f,§14.0),且已随 v0.3.0 / v1.3.0 Release 发布 | 无需补;F9(§14.9)转为增量发版 |

### 14.9 F9 发布(基于既有仓库/远端/Release,增量发版;评审必改后重写)

**现状(评审轮实测,推翻本节最初"新建仓库"假设)**:两仓 origin 已配置
且已推送——`git rev-parse origin/master HEAD`:MidiCompanion
2eecd19==2eecd19、TinyMidiKeys 411507f==411507f;`gh release list`:
MidiCompanion **v0.3.0**(资产 MidiCompanion-v0.3.0-win64.zip,
42,191,148 B)、TinyMidiKeys **v1.3.0**(资产 TinyMidiKeys-v1.3.0-debug.apk,
877,952 B,与本地 07:42 包 `cmp` 逐字节相同);两仓 license 均为
MIT(`gh repo view --json licenseInfo` 实测)。**注意命名对应关系**:
既有 Release 标题 v0.3.0 对应 APP_VERSION=1.2.0(companion.py:39),
本轮 v1.3.0 tag 将首次"Release 名 == APP_VERSION";在 README/Release
说明中注明 v0.3.0↔1.2.0 对应关系,避免用户混淆。

顺序(基于既有仓库,增量发版):
1. **提交 §14 增补**:MidiCompanion 工作区仅剩 `M docs/design.md`
   (本节),`git add docs/design.md && git commit`("v4 迭代规格定稿")
   → push。TinyMidiKeys 无待提交改动。
2. 开发 v4(§14.1-§14.7)→ 两仓门禁全绿 → 提交 → push。
3. 发版:MidiCompanion bump APP_VERSION 1.2.0→**1.3.0**(companion.py:39)
   → `build_exe.bat` → tag **v1.3.0** → `gh release create v1.3.0` 附
   dist/companion 打包 zip(说明中注明 v0.3.0↔1.2.0 对应);
   TinyMidiKeys bump 1.3→**1.4** / versionCode 4→5(app/build.gradle:14-15)
   → `tools/gradle-build.bat assembleDebug` → tag **v1.4** →
   `gh release create v1.4` 附 APK。
4. 双仓 README 互相指向,声明"独立可用,连接增强"。

验收:
- [ ] `gh release view v1.3.0 -R fanquanpp/MidiCompanion` 有 zip 资产;
- [ ] `gh release view v1.4 -R fanquanpp/TinyMidiKeys` 有 APK 资产;
- [ ] 新 APK / 新 exe 可从 Release 下载安装并过 §14.2/§14.7 验收;
- [ ] Release 说明含 v0.3.0↔1.2.0 对应关系注记。

### 14.10 风险与未验证项(如实)

1. **本文档全部行号引用未经实现轮复核**——v3 轮教训(§13 末陈旧行号评审
   条)同样适用:实现轮动手前按 §14.0 同款命令逐条复核,漂移则改文档。
   (本轮评审已证实其必要性:两仓 HEAD 在设计轮与评审轮之间前移一次。)
2. §14.2 单行宽度核算基于 dp 估算(按实测 560dpi 重算,余量 ~328dp),
   **未经真机渲染实测**;若真机溢出,回退方案 = rollRow 拆两行**固定**
   (行数恒 2,仍满足"不许动态增减行"),实现轮按截图裁决。
3. §14.4 黑键骑缝几何涉及 _ensure_bg 大改,回归面宽(按压 overlay、
   previewNote、音名、红点)——若工作量超预期,降级 = 保持整行块几何、
   只换 4-stop 渐变 + 键缝 + 描边(JDXI 参数),立体感仍显著提升,如实登记。
   上游色值以实际上游源码为准(本轮已从上游抓取核对:按压黑键渐变
   QColor(80,80,80)→(40,40,40) 即 #505050→#282828,MIDDLE_C_COLOR
   上游实值 "#d0473b" 与文档一致)。
4. §14.5-6 画笔发声 300ms auto-off QTimer 与 GS 独占交互未实测——
   ensure_gs 失败则静默不发声、不阻塞编辑(与 _preview_note 现状一致)。
5. **§14.5-7 竞态(登记为已知行为)**:手机步进提交(_commit_group,
   engine.py:219-232)按值删除与 [lo,hi) 相交的旧音符;用户拖拽中的
   音符若被删除,松手 move_notes 静默 no-op、selection 残留陈旧元组。
   缓解 = 提交路径后统一蒸馏 selection(§14.5-7);竞态本身不改语义。
6. **门禁执行状态(如实)**:设计轮+评审轮已执行 `python
   companion.py --selftest`(SELFTEST PASS,退出码 0)与
   `QT_QPA_PLATFORM=offscreen python companion.py --smoke`(退出码 0,
   靠 assert 无 PASS 字样);adb 实测设备 a5c4e730/密度 560/已装
   versionCode 4;gh 实测远端/许可证/Release 资产。**未执行**:
   gradle assembleDebug、真机安装新包、gh release create、真机复现
   F2 症状(均属实现轮/F9 写操作,本轮只验证了可执行性前提)。
7. 拍号 QComboBox(§14.1-5)仅改 UI 选择与 meta/标尺拍线分组展示,
   engine.TIME_SIG 编辑语义本轮不动(如任务书未再要求,不扩)。
