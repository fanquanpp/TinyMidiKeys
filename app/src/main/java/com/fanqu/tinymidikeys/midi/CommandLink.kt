package com.fanqu.tinymidikeys.midi

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * 手机 ↔ 电脑(MidiCompanion)控制协议链接层。
 *
 * 协议规范:TinyMidiKeys/docs/protocol.md(spec_version 1.2,号段 CC102-119,
 * 命令通道 ch16 = 状态字节 0xBF;与 MidiCompanion/docs/protocol.md 同步维护)。
 * v1.1 增量 = MCX-UDP 传输层(protocol §9)与 CC107 bit4(UDP 能力通告);
 * v1.2 增量 = 启用空闲位 CC116 为手机→电脑光标/BPM 遥控(值域 1-5,design §13.1-P4);
 * 本层与传输无关,字节来自 USB(MidiEngine)或 WiFi(UdpLink)语义完全一致。
 *
 * 职责(docs/design.md §4.1):
 * - 接收方向字节流切帧:按状态字节还原完整消息、处理 running status
 *   (思路参考 android/midi-samples MidiFramer,Apache-2.0,自行实现);
 *   只有 ch16 的 CC 进入命令表;ch16 上的音符(0x9F/0x8F)按音符放行 = 本层忽略,
 *   判定命令只看状态字节 0xBF(protocol §1);未知 CC 一律忽略(铁律 5);
 * - 电脑 → 手机命令表(protocol §3.2):CC102 网格档位回显 / CC103 BPM(值 + 40)/
 *   CC104 心跳(bit0-3 序号,bit5 试听位)/ CC105-106 协议版本 / CC107 feature
 *   掩码(bit0 = 电脑实时监听开 → 本地合成静音仲裁,design §13.2-8;bit4 = UDP
 *   能力,仅展示诊断);108-111 保留忽略;
 * - 手机 → 电脑命令表(protocol §3.1):CC112 网格档位目标(绝对 0-9,发送前本地
 *   clamp)/ CC113 撤销 / CC114 空音 0(休止/空推进)/ CC115 试听开关(脉冲类只发
 *   127)/ CC116 光标/BPM 遥控(1=◀ 2=▶ 3=⏮ 4=BPM−1 5=BPM+1,值域外忽略)/
 *   CC117-119 心跳束(seq + 发送失败 bit4 + 键盘活动信息位 bit5);
 * - 在线判定:电脑存活集(CC104/105/106)2.5 秒内无到达判离线——协议 §5.3 定
 *   3 秒,手机端按产品要求收紧到 2.5 秒(更严格,不影响协议);
 * - 版本握手内嵌心跳:电脑 MAJOR 与本端不同 → 降级「仅音符」:忽略电脑状态集
 *   (CC102/103/107),存活集照常收发与判定(protocol §6)。
 *
 * 线程约定:实例方法全部要求主线程调用(MidiEngine/UdpLink 的 onMidiMessage
 * 主线程回调 → processBytes;start/stop 挂在连接状态回调;按钮事件在主线程),内部无锁。
 */
class CommandLink(
    private val transport: Transport,
    private val listener: Listener,
) {

    interface Transport {
        /** 发送一条完整 MIDI 消息(非阻塞;MidiEngine 经发送队列线程投递) */
        fun send(msg: ByteArray)

        /** 最近 1 秒内是否有发送失败(protocol §5.4 → 心跳 CC117 bit4) */
        fun sendFailedRecently(): Boolean
    }

    interface Listener {
        /** 链接状态变化;驱动卷帘控制行显隐 / 按钮可用性 / 状态栏文案 */
        fun onRollStateChanged(state: RollState)
    }

    /** 电脑侧链接状态快照 */
    data class RollState(
        val alive: Boolean,      // 心跳存活(2.5s 内有存活集到达)
        val everAlive: Boolean,  // 本次连接以来收到过心跳(区分「伴生未运行/未读取」)
        val degraded: Boolean,   // 协议 MAJOR 失配 → 仅音符模式
        val pcMajor: Int,
        val pcMinor: Int,
        val gridIndex: Int,      // 当前档位(乐观本地值,CC102 回显校正)
        val bpm: Int,            // CC103 还原后的 BPM(40-239)
        val auditionOn: Boolean, // CC104 bit5 回显(试听开启中)
        val monitorOn: Boolean,  // CC107 bit0:电脑实时监听开(本地合成静音仲裁,§13.2-8)
    )

    companion object {
        const val CMD_CHANNEL = 15 // ch16(0 基),命令状态字节 0xBF

        // ---- 手机 → 电脑(protocol §3.1)----
        const val CC_GRID_TARGET = 112     // 网格档位目标(绝对 0-9;域外值仅电脑侧定义)
        const val CC_UNDO = 113            // 撤销脉冲(127)
        const val CC_REST = 114            // 空音 0/空推进脉冲(127;手机 UI 名,§13.1-P3)
        const val CC_AUDITION_TOGGLE = 115 // 试听开关脉冲(127)
        const val CC_CURSOR_CTRL = 116     // 光标/BPM 遥控(值域 1-5,§13.1-P4;0/6-127 忽略)
        const val CC_TX_HEARTBEAT = 117    // 手机心跳(存活集)
        const val CC_TX_MAJOR = 118
        const val CC_TX_MINOR = 119

        // CC116 值域(protocol §3.1 v1.2):1=◀ 左移一格 2=▶ 右移一格 3=⏮ 回 tick 0
        // 4=BPM−1 5=BPM+1;0=抬起忽略;6-127 保留,接收端忽略不钳位
        const val CURSOR_OP_LEFT = 1
        const val CURSOR_OP_RIGHT = 2
        const val CURSOR_OP_HOME = 3
        const val CURSOR_OP_BPM_DOWN = 4
        const val CURSOR_OP_BPM_UP = 5

        // ---- 电脑 → 手机(protocol §3.2)----
        const val CC_GRID_ECHO = 102     // 网格档位回显(状态集,降级忽略)
        const val CC_BPM = 103           // BPM − 40(状态集,降级忽略)
        const val CC_RX_HEARTBEAT = 104  // 电脑心跳(存活集)
        const val CC_RX_MAJOR = 105      // 电脑协议 MAJOR(存活集)
        const val CC_RX_MINOR = 106      // 电脑协议 MINOR(存活集)
        const val CC_FEATURE = 107       // feature 掩码(bit0=电脑实时监听;bit4=UDP 能力)

        /** CC107 bit0 = 实时监听(GS Wavetable 直通)开 → 本地合成静音仲裁(§13.2-8) */
        const val FEATURE_MONITOR_BIT = 0x01

        // ---- 心跳值位域 ----
        const val HB_SEQ_MASK = 0x0F       // bit0-3:序号(模 16 回绕)
        const val HB_FLAG_SEND_FAIL = 0x10 // bit4:最近 1 秒发送失败(管道阻塞)
        const val HB_FLAG_KEYBOARD = 0x20  // bit5:键盘有活动音符(信息位,不参与协议判定)
        const val HB_FLAG_AUDITION = 0x20  // bit5(电脑→手机方向):试听开启中

        /** 网格表:1/x 四分音符,档位索引 0-9(design §6.1) */
        val GRIDS = intArrayOf(1, 2, 3, 4, 6, 8, 12, 16, 24, 32)

        /**
         * 音符时值命名表(design §12.5):短式标签,与 PC 下拉长式同源一表;
         * 索引 = CC112/CC102 取值域,与 GRIDS 一一对应,一字不动。
         */
        val GRID_LABELS = arrayOf(
            "1/4", "1/8", "1/3", "1/16", "1/6", "1/32", "1/12", "1/64", "1/24", "1/128"
        )
        const val DEFAULT_GRID_INDEX = 1 // 默认档 1/8 音符 = 240 tick(design §12.5 对齐 X Studio)
        const val DEFAULT_BPM = 120
        const val PROTOCOL_MAJOR = 1
        const val PROTOCOL_MINOR = 2 // v1.2:启用空闲位 CC116 光标/BPM 遥控(design §13.9)

        /** 心跳超时:2.5 秒无存活集判离线(ask 定稿;协议 §5.3 为 3s,此处收紧) */
        const val ALIVE_TIMEOUT_MS = 2500L

        private const val TICK_MS = 500L          // 500ms 节拍:超时检测每拍,心跳束隔拍(1 Hz)
        private const val PULSE_ON = 127          // 脉冲类命令按下值;0 = 抬起,忽略
        private const val SEND_FAIL_WINDOW_MS = 1000L

        /** 档位短标签(§12.5 表);越界防御:返回「?」而不是抛异常 */
        fun gridLabel(index: Int): String =
            if (index in GRID_LABELS.indices) GRID_LABELS[index] else "?"
    }

    private val handler = Handler(Looper.getMainLooper())

    // ---- 会话状态(主线程独占) ----
    private var running = false
    private var alive = false
    private var everAlive = false
    private var degraded = false
    private var pcMajor = 0
    private var pcMinor = 0
    private var gridIndex = DEFAULT_GRID_INDEX
    private var bpm = DEFAULT_BPM
    private var auditionOn = false
    private var monitorOn = false
    private var keyboardActive = false
    private var rxSynced = false
    private var rxSeq = 0
    private var txSeq = 0
    private var tickCount = 0L
    private var lastHeartbeatMs = 0L

    // ---- 接收切帧状态 ----
    private var rxStatus = 0
    private var rxRunningStatus = false
    private var rxExpected = 0
    private var rxCount = 0
    private val rxData = IntArray(2)

    // ---------- 生命周期 ----------

    /** 传输层就绪(MidiEngine 连接成功):开始心跳发送与超时监测 */
    fun start() {
        if (running) return
        running = true
        resetSession()
        sendHeartbeatBundle() // 立即发一束,让电脑尽快感知手机在线
        handler.post(tickRunnable)
        emit()
    }

    /** 传输层断开:停心跳、清状态(UI 回到未连接) */
    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(tickRunnable)
        resetSession()
        emit()
    }

    private fun resetSession() {
        alive = false
        everAlive = false
        degraded = false
        pcMajor = 0
        pcMinor = 0
        gridIndex = DEFAULT_GRID_INDEX
        bpm = DEFAULT_BPM
        auditionOn = false
        monitorOn = false
        rxSynced = false
        rxSeq = 0
        rxStatus = 0
        rxRunningStatus = false
        rxExpected = 0
        rxCount = 0
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            tickCount++
            if (alive && SystemClock.elapsedRealtime() - lastHeartbeatMs > ALIVE_TIMEOUT_MS) {
                // 存活集超时 → 判离线;下次心跳到达时按新会话重同步序号(protocol §5.3)
                alive = false
                rxSynced = false
                emit()
            }
            if (tickCount % 2 == 0L) sendHeartbeatBundle() // 500ms 节拍 → 1 Hz 心跳束
            handler.postDelayed(this, TICK_MS)
        }
    }

    // ---------- 接收:字节流 → 协议 ----------

    /**
     * 喂入电脑方向原始字节(主线程)。按状态字节切帧还原完整消息,处理
     * running status;只有 ch16 的 CC 进入命令表。系统实时字节(0xF8-0xFF)
     * 不清 running status,系统公共/SysEx(0xF0-0xF7)清之(MIDI 1.0 规范)。
     */
    fun processBytes(msg: ByteArray, offset: Int, count: Int) {
        if (!running) return
        if (offset < 0 || count < 0 || offset + count > msg.size) return
        var i = offset
        val end = offset + count
        while (i < end) {
            val b = msg[i].toInt() and 0xFF
            i++
            when {
                b >= 0xF8 -> Unit // 系统实时:穿透,不清 running status
                b >= 0xF0 -> {    // 系统公共 / SysEx:清 running status
                    rxRunningStatus = false
                    rxStatus = b
                    rxCount = 0
                    rxExpected = when (b) {
                        0xF2 -> 2
                        0xF1, 0xF3 -> 1
                        else -> 0
                    }
                }
                b and 0x80 != 0 -> { // 通道语音状态字节
                    rxStatus = b
                    rxRunningStatus = true
                    rxExpected = if (b and 0xF0 == 0xC0 || b and 0xF0 == 0xD0) 1 else 2
                    rxCount = 0
                }
                rxRunningStatus -> { // 数据字节(running status 沿用上一通道语音状态)
                    if (rxExpected > 0 && rxCount < rxExpected) {
                        rxData[rxCount++] = b
                        if (rxCount == rxExpected) {
                            dispatch(rxStatus, rxData[0], rxData[1])
                            rxCount = 0 // running status 保持,可续后续消息
                        }
                    }
                    // 越界数据字节:忽略
                }
                else -> Unit // 无主数据字节:忽略
            }
        }
    }

    private fun dispatch(status: Int, d1: Int, d2: Int) {
        if (status and 0xF0 != 0xB0) return        // 只认 CC;音符(含 ch16 的 0x9F/0x8F)按音符放行
        if (status and 0x0F != CMD_CHANNEL) return // 命令仅 ch16(protocol §1)
        when (d1) {
            CC_RX_HEARTBEAT -> onPcHeartbeat(d2)
            CC_RX_MAJOR -> {
                pcMajor = d2
                updateDegraded()
            }
            CC_RX_MINOR -> {
                pcMinor = d2
                emit()
            }
            CC_GRID_ECHO -> if (!degraded && d2 in GRIDS.indices) {
                if (d2 != gridIndex) { // 回显校正(乐观更新后对齐,design §4.6)
                    gridIndex = d2
                    emit()
                }
            }
            CC_BPM -> if (!degraded) {
                val v = (d2 + 40).coerceIn(40, 239) // protocol §3.2:值 = BPM − 40
                if (v != bpm) {
                    bpm = v
                    emit()
                }
            }
            CC_FEATURE -> if (!degraded) {
                // bit0 = 电脑实时监听开(§13.2-8 并存仲裁);bit4=UDP 能力仅诊断,本端忽略。
                // 降级时忽略 CC107(protocol §6),monitorOn 按未知=false 处理(§13.12 已登记)
                val m = d2 and FEATURE_MONITOR_BIT != 0
                if (m != monitorOn) {
                    monitorOn = m
                    emit()
                }
            }
            else -> Unit            // 未知 CC 一律忽略(铁律 5;含保留 108-111)
        }
    }

    private fun updateDegraded() {
        // pcMajor == 0 = 尚未收到,不视为失配
        val d = pcMajor in 1..127 && pcMajor != PROTOCOL_MAJOR
        if (d != degraded) {
            degraded = d
            emit()
        }
    }

    private fun onPcHeartbeat(value: Int) {
        val changed = !alive
        alive = true
        everAlive = true
        lastHeartbeatMs = SystemClock.elapsedRealtime()
        auditionOn = value and HB_FLAG_AUDITION != 0 // bit5 = 试听开启中
        val seq = value and HB_SEQ_MASK
        if (rxSynced) {
            val delta = (seq - rxSeq) and HB_SEQ_MASK
            // delta == 1 正常推进;delta == 0 重复/重发忽略;跳变 → 失步,
            // 以新序号为基线重同步(protocol §5.1/§5.2,电脑 1 Hz 全量重发,无需请求)
            if (delta != 0) rxSeq = seq
        } else {
            rxSeq = seq
            rxSynced = true
        }
        if (changed) emit()
    }

    // ---------- 发送:命令与心跳 ----------

    private fun sendCc(cc: Int, value: Int) {
        transport.send(
            byteArrayOf(
                (0xB0 or CMD_CHANNEL).toByte(),
                cc.toByte(),
                value.coerceIn(0, 127).toByte()
            )
        )
    }

    private fun sendHeartbeatBundle() {
        txSeq = (txSeq + 1) and HB_SEQ_MASK
        var v = txSeq
        if (transport.sendFailedRecently()) v = v or HB_FLAG_SEND_FAIL // §5.4 发送失败上报
        if (keyboardActive) v = v or HB_FLAG_KEYBOARD                  // bit5 信息位:键盘有活动音符
        sendCc(CC_TX_HEARTBEAT, v)
        sendCc(CC_TX_MAJOR, PROTOCOL_MAJOR)
        sendCc(CC_TX_MINOR, PROTOCOL_MINOR)
    }

    /**
     * 命令发送门(§13.1-P2:控制行常驻,未连接可点):
     * running && !degraded——去掉 alive 门,传输就绪即发;电脑未在线时发送静默
     * 丢弃(UdpLink 无目标即 return / MidiEngine 队列积压计失败),不会误执行
     * (电脑端有自己的 commands_enabled 门)。降级 = 仅音符模式,protocol §6。
     */
    private fun canCommand(): Boolean = running && !degraded

    /** 网格 ± 步进:按本地档位 ±1 后发绝对目标 CC112(本地 clamp 0-9,合法域内行为) */
    fun onGridStep(delta: Int) {
        if (!canCommand()) return
        val target = (gridIndex + delta).coerceIn(0, GRIDS.size - 1)
        if (target == gridIndex) return
        if (everAlive) {
            // 乐观更新门(§13.1-P2):曾收到心跳才有 CC102 回显校正;neverAlive 只发不翻,
            // 否则离线改了档位、上线又被回显弹回
            gridIndex = target
            emit()
        }
        sendCc(CC_GRID_TARGET, target)
    }

    /** 快选弹窗直选档位:发绝对目标 CC112 */
    fun onGridPick(index: Int) {
        if (!canCommand()) return
        if (index !in GRIDS.indices) return
        if (everAlive) { // 乐观更新门同 onGridStep(§13.1-P2)
            gridIndex = index
            emit()
        }
        sendCc(CC_GRID_TARGET, index)
    }

    fun onUndo() {
        if (canCommand()) sendCc(CC_UNDO, PULSE_ON)
    }

    fun onRest() {
        if (canCommand()) sendCc(CC_REST, PULSE_ON)
    }

    fun onAuditionToggle() {
        if (!canCommand()) return
        if (everAlive) {
            // 乐观翻转门(§13.1-P2):neverAlive 时无 CC104 bit5 回显校正,翻上去要悬到上线才灭
            auditionOn = !auditionOn
            emit()
        }
        sendCc(CC_AUDITION_TOGGLE, PULSE_ON)
    }

    /**
     * 播放线遥控(§13.1-P4,协议 CC116 v1.2):op = CURSOR_OP_LEFT/RIGHT/HOME(1-3),
     * 值域外一律不发(0/6-127 为保留域,protocol §3.1)。导航类操作,无乐观本地状态。
     */
    fun onCursorOp(op: Int) {
        if (!canCommand()) return
        if (op !in CURSOR_OP_LEFT..CURSOR_OP_HOME) return
        sendCc(CC_CURSOR_CTRL, op)
    }

    /**
     * BPM ±1(§13.1-P4,CC116 值 4/5):delta ∈ -1..1。乐观本地 ±1(显示层)受
     * everAlive 门约束——neverAlive 只发不翻,等 CC103 回显校正;电脑端逐条钳 40-239。
     */
    fun onBpmStep(delta: Int) {
        if (!canCommand()) return
        if (delta !in -1..1 || delta == 0) return
        sendCc(CC_CURSOR_CTRL, if (delta < 0) CURSOR_OP_BPM_DOWN else CURSOR_OP_BPM_UP)
        if (everAlive) {
            bpm = (bpm + delta).coerceIn(40, 239)
            emit()
        }
    }

    /** 键盘是否有活动音符(心跳 bit5 信息位,电脑端仅 UI 指示) */
    fun setKeyboardActive(active: Boolean) {
        keyboardActive = active
    }

    private fun emit() {
        listener.onRollStateChanged(
            RollState(
                alive, everAlive, degraded, pcMajor, pcMinor,
                gridIndex, bpm, auditionOn, monitorOn
            )
        )
    }
}
