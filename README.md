# TinyMidiKeys — 手机 USB MIDI 键盘

把 Android 手机变成一个插在电脑上的 MIDI 键盘(类兼容 USB-MIDI 外设),用于向
FL Studio / Cakewalk / Cubase / REAPER 等编曲软件录入音符——不用鼠标一个个点钢琴卷帘。

无需 Root、无第三方依赖,基于 Android 6.0+ 系统自带的 `android.media.midi` 框架。

## 功能

- **25 键钢琴键盘**(C–C,两个八度),多点触控,支持滑动换键(自动补发 Note Off/On)
- **八度切换**(C0–C6 基准,共 4 个八度区间)
- **力度**:固定值(滑杆 1–127)或"触点模式"(按得越靠下力度越大)
- **延音踏板**(CC64)
- **MIDI 通道**选择(1–16)
- **Panic 静音**按钮:一键 All Notes Off;切换八度/失焦/拔线时自动触发,防卡音
- USB 连接状态实时显示(监听 `USB_STATE` 广播 + `MidiManager` 设备回调)

## 进阶:MIDI 保活桥(解决 X Studio 录音后失效)

> **已被取代(历史方案)**:现由独立电脑端仓库 **MidiCompanion** 永久持握 MIDI
> 设备并自研卷帘录入,导出 .mid 拖入 X Studio——见 [docs/design.md](docs/design.md)。
> 共存说明:在无多客户端红利的老 Windows 栈上,MidiCompanion 运行期间其他程序
> `midiInOpen` 同一设备会失败,需先退出 MidiCompanion 再用其他 DAW 直收手机;
> 本工作流不要求 DAW 持设备(导 .mid 文件导入),通常无此需要。
> 下文保留作历史参考:本机无 loopMIDI,`tools/midi_bridge.py` 亦不存在。

X Studio 等 DAW 录音结束后会释放 MIDI 输入设备,宿主停止读取会导致 Android USB-MIDI
数据管道卡死(按键静默失效,只能重启 DAW 或重切 USB 模式恢复)。

根治方案:`tools/midi_bridge.py` 保活桥——它永久持握并读取手机的 USB MIDI 设备,
把消息转发到 loopMIDI 虚拟端口;DAW 连接该虚拟端口,永不失效。

1. 安装 [loopMIDI](https://www.tobias-erichsen.de/software/loopmidi.html)(免费虚拟 MIDI 端口驱动)
2. 运行 `tools/启动MIDI桥.bat`(保持窗口开着,或把快捷方式放进 `shell:startup` 开机自启)
3. DAW 的 MIDI 输入不再选「MIDI function」,改选 **「loopMIDI Port」**

此后手机数据流:手机 → 桥(永不释放)→ loopMIDI 虚拟端口 → DAW,录音多少次都不会卡死。

## 使用步骤

1. 手机用**数据线**(纯充电线无效)连接电脑。
2. 下拉通知栏 → USB 用途/连接方式 → 选择 **「MIDI」**。
3. 打开本应用,状态点变绿(显示"已连接:Android USB Peripheral")。
4. 在 DAW 的 MIDI 输入设备中启用 **Android USB Peripheral** 端口,即可弹奏录入。
   - FL Studio:Options → MIDI Settings → Input 列表勾选该设备
   - Cakewalk:Preferences → Project → MIDI → Devices
   - Cubase:Studio → Studio Setup → MIDI Ports
5. 卡音了就点右上角「静音」。

## 前提条件(重要)

不是所有手机都支持 USB MIDI 外设模式——这由厂商内核决定,应用无法改变:

- 快速自检:手机连电脑后,看 USB 用途菜单里**有没有「MIDI」选项**。
- 没有该选项 = 这台手机走不了这条路(可尝试其他设备,或用支持的网络 MIDI 方案)。

## 构建

### 方式一:Android Studio
直接 `Open` 本目录,同步后 `Build → Build APK(s)`。

### 方式二:命令行
```bash
# 需要 JDK 17 + Android SDK
./gradlew assembleDebug        # Windows: gradlew.bat assembleDebug
# 产物:app/build/outputs/apk/debug/app-debug.apk

# 本机一键脚本(推荐):已固定 JDK17 与 Gradle 8.9,绕开系统 PATH 上的 JDK25
tools/gradle-build.bat assembleDebug
```

### 方式三:GitHub Actions(无需本地环境)
把仓库推到 GitHub 后,Actions 会自动构建,在 run 的 Artifacts 里下载
`TinyMidiKeys-debug-apk`(已配置 `.github/workflows/build-apk.yml`)。

## 文档

- [docs/design.md](docs/design.md):TinyMidiKeys + MidiCompanion 架构设计 v1.0(电脑端卷帘 + 步进录入 + 手机遥控)
- [docs/protocol.md](docs/protocol.md):手机↔电脑控制协议规范(spec_version 1.0)
- 两份文档与 MidiCompanion 仓库 docs/ 同步维护,协议变更须两仓同时修订。

## 安装与调试

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 项目结构

```
app/src/main/java/com/fanqu/tinymidikeys/
├── MainActivity.kt      # UI 装配、状态显示、生命周期安全网
├── midi/MidiEngine.kt   # USB MIDI 端口连接 + 消息发送(线程安全)
└── ui/PianoView.kt      # 25 键多点触控钢琴控件(纯 View,不含 MIDI 逻辑)
```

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
  应用会自动重连,约 10 秒。预防:录音交给全程持握设备的 DAW(如 Cakewalk)。

## 许可证

MIT(见 [LICENSE](LICENSE))。
