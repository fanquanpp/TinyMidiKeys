# BLE-MIDI(蓝牙)连接评估文档

> 评估轮次:v2 迭代(design.md §12.6 交付物)。**结论:本轮不实现,降级为文档存档,
> 留 v1.1+ 备选**。触发重启评估的条件:用户明确需要无线但现场无法组 WiFi/热点,
> 或 Windows MIDI Services(WinRT 新栈)在目标机上普及。
>
> 诚实性注:developer.android.com 文档页本轮抓取超时,下述 Android API 细节为二手
> 结论(AOSP 通识 + 调研记录);`BluetoothGattServer.isMultipleAdvertisementSupported()`
> 未在真机执行。结论方向与两处独立调研一致,置信度中高,细节数字以实施期复核为准。

## 1. 结论与理由(为何不实现)

| 维度 | 事实 | 影响 |
|------|------|------|
| **Windows 侧(真正否决点)** | Win10/11 不把 BLE MIDI 设备暴露给 WinMM API;系统蓝牙栈只经 WinRT `Windows.Devices.Midi`(或 Windows MIDI Services)可见 | 本项目电脑端基座 = ctypes WinMM(winmm.py),**看不见配对成功的 BLE MIDI 设备**;要支持需另装 Korg BLE-MIDI 驱动 / 商店桥接应用 / Windows MIDI Services,交付链断裂 |
| Android 侧工作量 | `android.media.midi.BluetoothMidiDevice` 只是 **central(主机)角色**封装——手机连别人的 BLE MIDI 设备用;自建**外设(peripheral)角色**需手写 `BluetoothGattServer` + MIDI 协会标准 GATT 服务 + BLE-MIDI 1.0 包格式解析 | 工作量 ≈ 已实现的 UDP 方案(UdpLink.kt)3–5 倍;且 BLE-MIDI 包格式(时间戳头、串接解码、状态机)是纯新增协议代码 |
| 延迟/抖动 | BLE 连接间隔通常 7.5–30 ms,弹奏事件抖动显著 | 高于本项目实测 UDP RTT ~2ms(design §12.6),也高于 USB ~1ms;音乐录入场景抖动直接进和弦窗口(90ms)判定,劣化体验 |
| 配对摩擦 | 每台电脑首次使用要系统级配对、权限弹窗 | 与「开 app → 点一下连上」的 UDP 体验差距明显 |

## 2. 若未来实施的技术存档(备查)

### 2.1 BLE-MIDI 1.0 标准 GATT 定义(MIDI Association)

- **服务 UUID**:`03B80E5A-34DE-11DC-9E2C-CF5A090C7B91`
- **数据特征(读写/notify)UUID**:`7772E5DB-3868-4112-A1A9-F2669D106BF9`
- 手机端需以 `BluetoothGattServer` 注册上述服务并 advertise;PC 侧作为 central 订阅
  notify 才能收到音符(或反向,视方向而定,本项目手机是外设)。

### 2.2 手机端(Android)实施路径

1. `BluetoothManager` → `BluetoothGattServer` + `BluetoothLeAdvertiser`
   (需检查 `isMultipleAdvertisementSupported()`,未实测);
2. 实现 BLE-MIDI 1.0 包解码/编码:头部时间戳字节(0x80|14bit)、多消息串接、
   running status——映射到 `CommandLink.processBytes` / `MidiEngine.send` 同一语义层;
3. Android `BluetoothMidiDevice`(central 封装)不可用于本场景(方向相反);
4. 权限:API 31+ 需 `BLUETOOTH_CONNECT/BLUETOOTH_ADVERTISE` 运行时授权。

### 2.3 Windows 端三条接收路径(都不满足当前 WinMM 基座)

1. **Korg BLE-MIDI 驱动**(第三方,把 BLE MIDI 设备虚拟成普通 MIDI 设备)→
   用户需额外安装,非本项目可控;
2. **Microsoft 商店桥接应用**(如 MIDI BLE bridge 类)→ 依赖维护状态不确定;
3. **Windows MIDI Services**(新一代 WinRT/进程内 API,Win11 24H2+ 分阶段推送)
   → 电脑端需新增 WinRT 客户端通道,等价一次小版本重写传输层;待其普及后评估
   `MidiEndpoint` 直连 BLE(届时电脑端基座改动独立于手机端,协议语义层不变)。

### 2.4 重启评估的优先序建议

UDP(WiFi/热点)已覆盖「无线 + 低延迟 + 零配对」诉求;BLE 仅在
「无 WiFi 现场且 PC 侧具备 BLE MIDI 接收能力」时才有增量价值 → 优先级最低,
排在手机本地音源(v0.3,design §12.4)之后。
