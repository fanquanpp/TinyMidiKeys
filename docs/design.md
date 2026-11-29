本文档与 MidiCompanion 仓库 docs/ 同步维护,协议变更须两仓同时修订

# TinyMidiKeys + MidiCompanion 架构设计 v1.0

> 本文档由架构设计阶段产出,存于 `MidiCompanion/docs/design.md`,并由仓库整理员
> 复制一份到 `TinyMidiKeys/docs/design.md`。配套协议规范见同目录 `protocol.md`
> (spec_version 1.0,两仓库同步维护)。**整理员复制后应运行
> `diff MidiCompanion/docs/design.md TinyMidiKeys/docs/design.md`(protocol.md 同)
> 校验两份完全一致**——本轮未核对副本:TinyMidiKeys/docs/ 尚不存在,MidiCompanion/
> 目前仅含 docs/(评审指出,如实记录)。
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
  shortMsg 空口投递未验证,见 protocol.md §9)。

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
- **切网格占格碰撞(评审补充)**:floor 可能把 A 拉回到某未决群组 target 之上,
  此时新开群组的 target 会撞上未决群组即将提交的格、经 §6.4 整格替换静默删掉
  刚提交的组。规则:新群组占格前检查 target 是否与任一未决群组的
  `[target, target+lockedLen)` 重叠;重叠则 target 顺延到「被占群组 target +
  lockedLen」之后第一个未占用格,`A` 同步落到 `target + 新 lockedLen`;
  未决群组自身永不重排。仅切网格回退后才可能触发,--selftest 断言此角落;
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
│ 竖排   │ 音高范围 C2..C6(60 行)纵向滚动,默认居中 C4      │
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
  **长按重叠=多未决群组提交顺序与落位**、切网格占格碰撞顺延、替换、休止、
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

1. **电脑→手机方向未验证**(protocol.md §9):手机端接收代码未写;调研曾实测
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
