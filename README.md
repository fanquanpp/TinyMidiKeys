# TinyMidiKeys — 手机 USB/WiFi MIDI 键盘 + 随身钢琴 + 卷帘遥控

把 Android 手机变成一套轻量 MIDI 生产力工具:

- **USB-MIDI 外设模式键盘**——插上电脑,以「Android USB Peripheral」设备身份向
  FL Studio / Cakewalk / Cubase / REAPER 等编曲软件弹入音符;
- **MCX-UDP WiFi 连接**——同一 WiFi/热点/局域网下经 UDP 50052 自动发现电脑,
  无 USB 也能弹奏与遥控(USB 在线恒优先,拔线自动回 WiFi);
- **随身钢琴**——不连电脑时,本地 AudioTrack 谐波合成器(6 谐波 + ADSR)直接出声;
- **卷帘遥控器**——配合电脑端 [MidiCompanion](https://github.com/fanquanpp/MidiCompanion)
  的钢琴卷帘步进录入器,手机常驻控制行可改网格档位、空音、试听、◀▶⏮ 播放线
  遥控、BPM±。

无需 Root、零第三方依赖,基于 Android 6.0+ 系统自带的 `android.media.midi` 框架。
当前版本 **v1.4.0**(versionCode 5,版本唯一来源 `app/build.gradle:14-15`)。

## 项目来历

TinyMidiKeys **不是套壳或 fork,而是从零自研的二次开发成果**:

1. **起点(自研原型,v1.0)**:最初是一个 25 键(C–C 两个八度)USB 触屏钢琴键盘,
   基于官方 `android.media.midi` 外设模式手写实现,用于向 DAW 录入音符。
   早期调研阶段只参考过若干开源项目(仅思路、未搬代码,见下方「致谢与出处」)。
2. **v1.0 → v1.2(卷帘遥控 + WiFi)**:为绕开部分 DAW(X Studio 实测)录完即释放
   MIDI 设备导致的 USB 管道卡死,配套新建电脑端 **MidiCompanion**(永久持握设备 +
   自研卷帘步进录入 + 导出 .mid);手机端新增 ch16 命令通道协议(v1.0)与
   MCX-UDP WiFi 传输 + 自动发现(v1.1),手机变身为卷帘遥控器(协议 spec_version 1.2)。
3. **v1.2 → v1.3(随身钢琴 + 播放线遥控)**:新增纯 Kotlin `LocalSynth`(AudioTrack
   低延迟流式合成,谐波+ADSR),离线也能弹;删除延音/力度控件(力度恒 100),
   控制行常驻(不依赖连接状态),新增 ◀▶⏮ 播放线遥控与试听。
4. **v1.3 → v1.4(控制常驻)**:控制行与卷帘遥控彻底常驻 + 真机回归结案,
   发布 v1.4.0。

与 **MidiCompanion**(电脑端 PySide6 卷帘步进录入器)是配套关系:手机弹奏 →
USB 或 WiFi → 电脑卷帘严格 1/xx 步进 → 导出 .mid 拖入 X Studio/Vocaloid 填歌词。
两仓独立版本号,兼容性只由协议握手决定(`docs/protocol.md` §6)。

## 功能

- **25 键钢琴键盘**(C–C 两个八度),多点触控,支持滑动换键(自动补发 Note Off/On)
- **八度切换**(C0–C6 基准,共 4 个八度区间)
- **MIDI 通道**选择(1–16)
- **USB-MIDI 外设模式**:监听 `USB_STATE` 广播 + `MidiManager` 设备回调,
  连接状态实时显示;断线/失焦/切换八度自动 Panic 防卡音
- **MCX-UDP WiFi 模式**(v1.1+):UDP 50052,开机广播 PROBE 自动发现电脑,
  USB 恒优先、WiFi 自动降级,自动来回切换
- **随身钢琴**(v1.3+):`audio/LocalSynth.kt` 纯 Kotlin AudioTrack 流式合成器,
  正弦谐波叠加(k=1..6,幅度 1/k,反混叠 <12000 Hz)+ ADSR 包络
  (Attack 4ms / Decay 120ms → Sustain 0.7 / Release),触点力度,本地声音开关,
  与电脑端监听/试听并存仲裁
- **卷帘控制行常驻**(v1.3/v1.4+):不依赖连接状态始终可见——
  网格 ±、档位直选列表、空音 0(休止)、撤销、试听开关;
  **播放线遥控 ◀▶⏮**(光标移动/回零)与 **BPM±**(CC103 回显);
  状态灯(绿=在线 / 黄=版本不匹配降级 / 灰=心跳超时)+ 电脑 BPM/网格档显示
- **Panic 静音**按钮:一键向全部 16 通道广播 All Notes Off
- **已移除**:延音踏板(CC64 控件)与力度模式(固定/触点)控件已在 v1.3 删除,
  发送侧力度恒 100(电脑端监听域的 CC64 转发不受影响,见 `docs/design.md` §13.1)

完整命令/心跳/握手协议见 [docs/protocol.md](docs/protocol.md)(spec_version 1.2)。

## 系统要求

- **Android 6.0+**(minSdk 23,`app/build.gradle:12`);`android.media.midi` 为
  API 23 起始,设备不支持 Android MIDI 时仍可安装、运行时提示
  (`app/src/main/AndroidManifest.xml:8-9` `uses-feature ... required=false`)
- **USB MIDI 外设模式依赖厂商内核**,应用无法改变。快速自检:数据线连电脑后,
  下拉通知栏 → USB 用途/连接方式,看**有没有「MIDI」选项**——没有则这台手机
  走不了 USB 外设模式(可尝试 WiFi 模式或其他设备)。
  MIUI/HyperOS 用户:该入口在「USB 连接方式」里若只有「传输文件/仅充电」,
  可尝试 `svc usb setFunctions midi` 或更换数据线/接口再试;若系统菜单始终无
  MIDI 选项,即为内核不支持。
- WiFi 模式:手机与电脑同 WiFi/热点/局域网,电脑端 MidiCompanion 需放行
  UDP 50052(防火墙命令见其 README)。

## 构建

### 方式一:Android Studio
直接 `Open` 本目录,同步后 `Build → Build APK(s)`。需 JDK 17(本机装了 JDK25 时
不要用它构建 Android 工程)。

### 方式二:命令行
```bash
# 需要 JDK 17 + Android SDK
./gradlew assembleDebug        # Windows: gradlew.bat assembleDebug
# 产物:app/build/outputs/apk/debug/app-debug.apk

# 本机一键脚本(推荐):已固定 JDK17 与 Gradle 8.9,绕开系统 PATH 上的 JDK25
tools/gradle-build.bat assembleDebug
```

### 方式三:GitHub Actions(无需本地环境)
推送到 GitHub 后 Actions 自动构建,在 run 的 Artifacts 里下载
`TinyMidiKeys-debug-apk`(已配置 `.github/workflows/build-apk.yml`)。

### 安装与调试
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 使用说明

### USB 模式(键盘直连 DAW 或 MidiCompanion)
1. 手机用**数据线**(纯充电线无效)连接电脑。
2. 下拉通知栏 → USB 用途/连接方式 → 选择 **「MIDI」**。
3. 打开本应用,状态点变绿(显示"已连接:Android USB Peripheral")。
4. 电脑端:
   - 直接录 DAW:在 DAW 的 MIDI 输入设备中启用 **Android USB Peripheral** 端口
     (FL Studio:Options → MIDI Settings → Input;Cakewalk:Preferences →
     Project → MIDI → Devices;Cubase:Studio → Studio Setup → MIDI Ports);
   - 配套卷帘录入:启动 **MidiCompanion**(`python companion.py` 或
     `dist/companion/companion.exe`),它永久持握设备、手机弹奏即入卷帘;
5. 卡音了就点右上角「静音」。

### WiFi 模式(无 USB)
1. 手机与电脑连同一 WiFi/热点;电脑端启动 MidiCompanion(首次放行 UDP 50052)。
2. 打开本应用 → 顶部连接芯片(USB·设备名 / WiFi·x.x.x.x / 无连接)→ 点击进入
   WiFi 设置页 → 自动发现列表点选电脑(或手动输入 IP)。
3. 插回 USB 会自动切回 USB;拔线自动回 WiFi。WiFi 通道不经 WinMM,天然不受
   DAW 释放设备的影响。

### 声音开关(随身钢琴)
控制行的「本地声音」开关切换 LocalSynth:开 = 手机直接出声(不连电脑也能弹);
连电脑时与电脑端监听/试听并存仲裁,详见 `docs/design.md` §13.2。

## 配套电脑软件与协议

- 电脑端卷帘步进录入器:[**MidiCompanion**](https://github.com/fanquanpp/MidiCompanion)
  (PySide6 卷帘 + WinMM,严格 1/xx 步进,导出 .mid,v0.4.0)
- 协议规范:[docs/protocol.md](docs/protocol.md)(MCX 控制协议 spec_version 1.2;
  USB-MIDI 命令通道 + MCX-UDP 传输层)
- 架构设计:[docs/design.md](docs/design.md)(两仓联合设计主文)
- **同步声明**:`docs/design.md` 与 `docs/protocol.md` 在
  [MidiCompanion/docs/](https://github.com/fanquanpp/MidiCompanion/tree/main/docs)
  各存一份主本,**同步维护、两仓同时修订**(副本同步纪律见 design.md 头部,
  每次修订后 diff 校验差异只剩出处头)。

## 致谢与出处

本项目的**代码全部自研**(零第三方依赖);以下仅为思路调研、接口参考或设计文档
引用对象,未搬运任何代码到本仓库:

- **android.media.midi 官方框架**(API 23+,Apache-2.0/AOSP)——USB 外设模式的
  系统底座;MidiFramer/MidiDispatcher 的**思路**参考自官方 sample
  (android/midi-samples,Apache-2.0),`midi/CommandLink.kt` 为自行 Kotlin 实现;
- **philburk/android-midisuite** MidiTools(Apache-2.0)——openOutputPort 接收
  方向/生命周期参考;
- **MCX-UDP 协议为自研**(自定义轻量 UDP 帧 + 广播发现 + 心跳序号,
  `midi/UdpLink.kt` / protocol.md §9);
- **LocalSynth 为自研**(纯 Kotlin AudioTrack 流式合成),实现遵循 Android 官方
  AudioTrack low-latency 最佳实践(`setPerformanceMode(PERFORMANCE_MODE_LOW_LATENCY)`);
- **早期调研参考项目(仅思路,未使用代码)**:atsushieno/resident-midi-keyboard、
  kshoji/USB-MIDI-Driver 等——调研了 USB-MIDI 外设/触屏键盘的实现思路;
- **电脑端 MidiCompanion** 的第三方出处(注:在配套仓库,不在本仓库)——
  montyroll smf.py(acscpt,MIT,直接缝合)、mido(MIT,已装未引入)、
  PySide6/Qt(LGPL/commercial)、PyInstaller(BDFL/GPL 兼容打包工具);
- **设计参考(非代码)**:X Studio(网易,卷帘 UI/交互惯例参考)、
  Synthesizer V 文档、OpenMPT/FamiStudio(步进录入与吸附手感思路)、
  Noteahead(仅数值参考)——完整出处登记见 `docs/design.md` §9。

## 架构速览

```
app/src/main/java/com/fanqu/tinymidikeys/
├── MainActivity.kt          # UI 装配、连接芯片/WiFi 设置页、生命周期安全网(515 行)
├── midi/
│   ├── MidiEngine.kt        # 传输仲裁 + USB 端口连接 + 发送队列线程 + Panic(312 行)
│   ├── CommandLink.kt       # 协议编解码/心跳/序号/版本握手(纯 Kotlin,可单测,439 行)
│   └── UdpLink.kt           # MCX-UDP:会话 socket、广播发现、收发线程(544 行)
├── audio/LocalSynth.kt      # AudioTrack 谐波+ADSR 流式合成器(407 行)
└── ui/PianoView.kt          # 25 键多点触控钢琴控件(纯 View,不含 MIDI 逻辑,235 行)
```

## 版本历史

| 版本 | 内容 |
|------|------|
| v1.0 | 自研原型发布:25 键 USB-MIDI 外设键盘(多点触控/滑动换键/八度/通道/Panic) |
| v1.1 | MCX-UDP WiFi 传输 + 自动发现,USB/WiFi 并存自动切换(协议 spec 1.1) |
| v1.2 | 控制协议 v1.2:网格档位/BPM 遥控命令全量启用;配套 MidiCompanion 联调 |
| v1.3 | 随身钢琴(LocalSynth 谐波+ADSR)+ 删除延音/力度控件 + 控制行常驻 + ◀▶⏮ 播放线遥控与试听 |
| v1.4.0(当前,versionCode 5) | 卷帘控制行常驻定稿 + 真机回归结案 |

(电脑端 MidiCompanion 独立版本,当前 v0.4.0,见其仓库。)

## 已知边界(诚实说明)

- **设备身份**:DAW 看到的永远是系统级的"Android USB Peripheral",应用层改不了
  USB VID/PID/产品名(那是 Root + configfs `f_midi` 的领域)。
- **延迟**:USB 传输本身 1–3ms,大头是触摸屏(普遍 15–30ms)。录入音符、和弦、
  参数控制完全够用;不适合要求极致实时性的快速连奏。
- **卡音**:Android MIDI 栈偶发丢包,Note Off 丢失会导致长鸣。本应用已做
  多层兜底(失焦自动 All Notes Off、断线自动 Panic、手动静音键),但无法保证
  100% 不卡音——遇到就点「静音」。
- **"连接着但没反应"(宿主释放设备导致的管道卡死)**:部分 DAW(实测 X Studio)
  录音结束后会释放 MIDI 输入设备;宿主停止读取后,Android 系统 USB-MIDI 服务的
  数据管道会卡死,后续按键被静默丢弃,应用层无报错、无法感知。
  **恢复方法:通知栏 USB 用途 → 先切「文件传输」→ 再切回「MIDI」**(或拔插数据线),
  应用会自动重连,约 10 秒。预防:用 MidiCompanion(永久持握设备)录入,或
  改走 WiFi 模式(WiFi 通道不经 WinMM,不受影响)。

## License 与免责

MIT(见 [LICENSE](LICENSE))。

本软件按"现状"提供,不附带任何明示或默示的保证。Android USB-MIDI 外设模式的
可用性取决于设备厂商内核,作者不对特定设备的兼容性作任何承诺;因使用本软件
(包括 MIDI 数据管道卡死、音频输出等)造成的任何数据或硬件后果由使用者自行承担。
