package com.fanqu.tinymidikeys

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.fanqu.tinymidikeys.audio.LocalSynth
import com.fanqu.tinymidikeys.midi.CommandLink
import com.fanqu.tinymidikeys.midi.MidiEngine
import com.fanqu.tinymidikeys.midi.UdpLink
import com.fanqu.tinymidikeys.ui.PianoView

class MainActivity : Activity(), PianoView.OnKeyListener {

    private lateinit var engine: MidiEngine
    private lateinit var udp: UdpLink
    private lateinit var link: CommandLink
    private lateinit var piano: PianoView
    private lateinit var statusDot: TextView
    private lateinit var statusText: TextView
    private lateinit var octLabel: TextView
    private lateinit var btnLocalSound: Button
    private lateinit var channelSpin: Spinner

    // 随身钢琴(P5 §13.2):本地 AudioTrack 合成器;构造与开关读取必须先于首次
    // renderRoll(§13.0 顺序硬约束①,renderRoll 内含 synth.setMuted)
    private lateinit var synth: LocalSynth
    private var localSoundOn = true // 本地声音开关(prefs key local_sound,默认开)

    // 连接芯片:「USB·设备名 / WiFi·x.x.x.x / 无连接」,点击进 WiFi 设置(design §12.6)
    private lateinit var chipConn: Button

    // 卷帘控制行(常驻显示,不依赖连接状态 §13.1-P2;降级时逐钮置灰)
    private lateinit var rollRow: LinearLayout
    private lateinit var btnGridDown: Button
    private lateinit var lblGrid: Button
    private lateinit var btnGridUp: Button
    private lateinit var btnUndo: Button
    private lateinit var btnRest: Button
    private lateinit var btnAudition: Button
    private lateinit var btnCursorLeft: Button
    private lateinit var btnCursorRight: Button
    private lateinit var btnCursorHome: Button
    private lateinit var btnBpmDown: Button
    private lateinit var btnBpmUp: Button
    private lateinit var lblBpm: TextView

    // WiFi 设置弹窗(通告列表动态刷新)
    private var wifiDialog: AlertDialog? = null
    private var wifiAdapter: ArrayAdapter<String>? = null
    private var wifiIps: List<String> = emptyList()
    private var wifiStateView: TextView? = null

    private var channel = 0 // 0 基:0 = MIDI 通道 1

    // BPM± 长按连发(§13.1-P4):点击 ±1,按住 400ms 后以 80ms 间隔连发
    private val bpmRepeatHandler = Handler(Looper.getMainLooper())
    private var bpmRepeat: Runnable? = null
    private var bpmRepeatFired = false

    // 电脑侧链接状态(渲染缓存)
    private var usbConnected = false
    private var usbName: String? = null
    private var rollState: CommandLink.RollState? = null
    private var activeNoteCount = 0 // 键盘活动音符计数 → 心跳 bit5 信息位

    companion object {
        private const val PREFS_UI = "tinymidi_prefs"
        private const val KEY_LOCAL_SOUND = "local_sound" // 默认 true(§13.2-7)
        private const val BPM_REPEAT_DELAY_MS = 400L
        private const val BPM_REPEAT_INTERVAL_MS = 80L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 作为控制器使用时保持常亮
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        engine = MidiEngine(this)
        udp = UdpLink(this)
        // 随身钢琴(P5):构造与本地声音开关读取必须先于首次 renderRoll(§13.0 硬约束①)
        synth = LocalSynth()
        localSoundOn = getSharedPreferences(PREFS_UI, MODE_PRIVATE)
            .getBoolean(KEY_LOCAL_SOUND, true)
        // 出站单路仲裁(protocol §9.4):USB 会话活着 → 恒走 midiOut;否则 WiFi 会话
        // 活跃 → 走 UDP。发送端永远单选,不存在双发去重问题;USB 恢复自动切回。
        link = CommandLink(object : CommandLink.Transport {
            override fun send(msg: ByteArray) {
                if (engine.isConnected) engine.send(msg) else udp.send(msg)
            }

            override fun sendFailedRecently(): Boolean =
                if (engine.isConnected) engine.sendFailedRecently() else udp.sendFailedRecently()
        }, object : CommandLink.Listener {
            override fun onRollStateChanged(state: CommandLink.RollState) {
                rollState = state
                renderRoll(state)
            }
        })
        piano = findViewById(R.id.piano)
        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        chipConn = findViewById(R.id.chipConn)
        octLabel = findViewById(R.id.octLabel)
        btnLocalSound = findViewById(R.id.btnLocalSound)
        channelSpin = findViewById(R.id.channelSpin)
        rollRow = findViewById(R.id.rollRow)
        btnGridDown = findViewById(R.id.btnGridDown)
        lblGrid = findViewById(R.id.lblGrid)
        btnGridUp = findViewById(R.id.btnGridUp)
        btnUndo = findViewById(R.id.btnUndo)
        btnRest = findViewById(R.id.btnRest)
        btnAudition = findViewById(R.id.btnAudition)
        btnCursorLeft = findViewById(R.id.btnCursorLeft)
        btnCursorRight = findViewById(R.id.btnCursorRight)
        btnCursorHome = findViewById(R.id.btnCursorHome)
        btnBpmDown = findViewById(R.id.btnBpmDown)
        btnBpmUp = findViewById(R.id.btnBpmUp)
        lblBpm = findViewById(R.id.lblBpm)

        piano.listener = this

        // WiFi/局域网传输回调:入站与 USB 同构地喂协议层;状态变化刷新芯片/设置页
        udp.listener = object : UdpLink.Listener {
            override fun onMidiMessage(msg: ByteArray) {
                link.processBytes(msg, 0, msg.size)
            }

            override fun onAnnounce(a: UdpLink.Announce) {
                refreshWifiDialog()
            }

            override fun onWifiStateChanged() {
                syncLink()
                renderStatus()
                refreshWifiDialog()
            }
        }

        // 卷帘遥控按钮(protocol.md §3.1:± = 本地档 ±1 后发绝对目标 CC112;
        // 空音 0/撤销/试听为脉冲类,只发按下值 127;常驻可点,未连接时发送静默丢弃)
        btnGridDown.setOnClickListener { link.onGridStep(-1) }
        btnGridUp.setOnClickListener { link.onGridStep(+1) }
        lblGrid.setOnClickListener { showGridPicker() } // GRIDS 十档直选(design §4.6)
        btnUndo.setOnClickListener { link.onUndo() }
        btnRest.setOnClickListener { link.onRest() } // 空音 0:CC114,空占一格(§13.1-P3)
        btnAudition.setOnClickListener { link.onAuditionToggle() }
        // 播放线遥控(§13.1-P4,协议 CC116 v1.2 值域 1-3):◀ 左移一格 / ▶ 右移一格 / ⏮ 回开头
        btnCursorLeft.setOnClickListener { link.onCursorOp(CommandLink.CURSOR_OP_LEFT) }
        btnCursorRight.setOnClickListener { link.onCursorOp(CommandLink.CURSOR_OP_RIGHT) }
        btnCursorHome.setOnClickListener { link.onCursorOp(CommandLink.CURSOR_OP_HOME) }
        // BPM±(CC116 值 4/5):点击 ±1,按住 400ms 后 80ms 连发(§13.1-P4)
        attachBpmRepeat(btnBpmDown, -1)
        attachBpmRepeat(btnBpmUp, +1)

        // 连接芯片 → WiFi 设置页(IP 列表 + 手动输入 + 状态,design §12.6 UX)
        chipConn.setOnClickListener { showWifiSetup() }

        // 八度切换:切换前先释放已按住的音符,避免旧音区卡音
        findViewById<Button>(R.id.btnOctDown).setOnClickListener {
            piano.baseNote -= 12
            outPanic()
            updateOctaveLabel()
        }
        findViewById<Button>(R.id.btnOctUp).setOnClickListener {
            piano.baseNote += 12
            outPanic()
            updateOctaveLabel()
        }
        updateOctaveLabel()

        // 本地声音开关(P5 §13.2-7):默认开;关 = 立即 30ms 斜坡收音 + 后续 noteOn 忽略
        btnLocalSound.setOnClickListener {
            localSoundOn = !localSoundOn
            getSharedPreferences(PREFS_UI, MODE_PRIVATE).edit()
                .putBoolean(KEY_LOCAL_SOUND, localSoundOn).apply()
            renderLocalSound()
            applySynthMute()
        }
        renderLocalSound()

        // MIDI 通道
        val channels = (1..16).map { "通道 $it" }
        channelSpin.adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, channels)
        channelSpin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position != channel) {
                    outPanic()
                    channel = position
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Panic:手动紧急静音
        findViewById<Button>(R.id.btnPanic).setOnClickListener {
            piano.releaseAll()
            outPanic()
        }

        // 连接状态 + 接收方向回调
        engine.setListener(object : MidiEngine.Listener {
            override fun onConnectionChanged(connected: Boolean, deviceName: String?) {
                usbConnected = connected
                usbName = deviceName
                // 传输层就绪/断开 → CommandLink 心跳与在线状态起停(design §4.4;
                // WiFi 会话在线时不随 USB 断开而停,由 syncLink 统一仲裁)
                syncLink()
                renderStatus()
            }

            override fun onMidiMessage(msg: ByteArray, offset: Int, count: Int) {
                // 主线程:原始字节交给协议层切帧解析(ch16 CC 命令表)
                link.processBytes(msg, offset, count)
            }
        })

        if (!engine.available) {
            statusDot.setTextColor(getColor(R.color.red))
            statusText.setText(R.string.status_unsupported)
        } else {
            engine.start()
        }
        // WiFi 开关持久化:重启自动恢复传输(discovery 自动探测,§9.3)
        if (udp.enabled) udp.start()
        syncLink()
        // 常驻控制行首帧渲染(§13.0 P2×P5 交叉):emit 仅在 start/stop/状态变化时触发,
        // 从未连接时没有任何回调 → 显式渲染一次,保证常驻行的文案与可用态在首帧就位;
        // 首渲染须把 state 同时写入 rollState(renderStatus 直读该字段)。若上面 syncLink
        // 已触发真实状态回调则不覆盖(rollState 已就位)。
        if (rollState == null) {
            val initial = CommandLink.RollState(
                alive = false, everAlive = false, degraded = false,
                pcMajor = 0, pcMinor = 0,
                gridIndex = CommandLink.DEFAULT_GRID_INDEX,
                bpm = CommandLink.DEFAULT_BPM,
                auditionOn = false, monitorOn = false
            )
            rollState = initial
            renderRoll(initial)
        }
    }

    /** 链路起停:USB 或 WiFi 任一就绪即启动 CommandLink(心跳与在线判定与传输无关) */
    private fun syncLink() {
        if (engine.isConnected || udp.isSessionActive) link.start() else link.stop()
    }

    // ---- 音符/CC 出站路由(与心跳同一仲裁:USB 在线走 midiOut,否则 WiFi)----

    private fun outNoteOn(note: Int, velocity: Int) {
        if (engine.isConnected) engine.noteOn(channel, note, velocity)
        else udp.noteOn(channel, note, velocity)
    }

    private fun outNoteOff(note: Int) {
        if (engine.isConnected) engine.noteOff(channel, note)
        else udp.noteOff(channel, note)
    }

    private fun outPanic() {
        if (engine.isConnected) engine.panic() else udp.panic()
    }

    /** GRIDS 十档直选弹窗(design §4.6) */
    private fun showGridPicker() {
        // R5 修复:GRIDS 的元素是分母值不是下标——旧代码 gridLabel(it-1) 把分母
        // 12/16/24/32 当下标(>GRIDS.size=10)→ ArrayIndexOutOfBoundsException,
        // 点击 1/xx 显示控件必崩;且分母 6/8 会被错标成 1/8、1/16。
        // 正确:遍历下标;which(条目序号 = GRIDS 下标)直接喂 onGridPick(CommandLink.kt)。
        val labels = CommandLink.GRIDS.indices.map { CommandLink.gridLabel(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.grid_picker_title)
            .setItems(labels) { _, which -> link.onGridPick(which) }
            .show()
    }

    // ---- WiFi 设置页(design §12.6:发现列表 + 手动 IP 兜底 + 状态)----

    private fun showWifiSetup() {
        if (wifiDialog?.isShowing == true) return
        val view = layoutInflater.inflate(R.layout.dialog_wifi, null)
        val sw = view.findViewById<Switch>(R.id.wifiSwitch)
        val list = view.findViewById<ListView>(R.id.wifiList)
        val ipInput = view.findViewById<EditText>(R.id.wifiIpInput)
        wifiStateView = view.findViewById(R.id.wifiState)

        wifiAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList())
        list.adapter = wifiAdapter
        list.setOnItemClickListener { _, _, pos, _ ->
            if (pos in wifiIps.indices) udp.setTarget(wifiIps[pos])
        }
        sw.isChecked = udp.enabled
        sw.setOnCheckedChangeListener { _, checked -> udp.setEnabled(checked) }
        view.findViewById<Button>(R.id.btnWifiRescan).setOnClickListener { udp.rescan() }
        view.findViewById<Button>(R.id.btnWifiConnect).setOnClickListener {
            val ip = ipInput.text.toString().trim()
            if (ip.isEmpty()) {
                Toast.makeText(this, R.string.wifi_ip_empty, Toast.LENGTH_SHORT).show()
            } else {
                udp.setTarget(ip)
            }
        }
        view.findViewById<Button>(R.id.btnWifiDisconnect).setOnClickListener { udp.clearTarget() }

        wifiDialog = AlertDialog.Builder(this)
            .setTitle(R.string.wifi_title)
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        refreshWifiDialog()
        udp.probeBurst() // 打开设置页即刷新一轮发现(§9.3)
    }

    private fun refreshWifiDialog() {
        val d = wifiDialog ?: return
        if (!d.isShowing) return
        val snaps = udp.announceSnapshot()
        wifiIps = snaps.map { it.address }
        val items = snaps.map { a ->
            "${a.hostname} · ${a.address} · v${a.version}" + if (a.usbOnline) " · USB在线" else ""
        }
        wifiAdapter?.clear()
        if (items.isNotEmpty()) wifiAdapter?.addAll(items)
        wifiAdapter?.notifyDataSetChanged()
        wifiStateView?.text = wifiStateText()
    }

    private fun wifiStateText(): String = when {
        !udp.enabled -> getString(R.string.wifi_state_off)
        udp.isSessionActive ->
            if (rollState?.alive == true) getString(R.string.wifi_state_online, udp.sessionTarget ?: "")
            else getString(R.string.wifi_state_waiting, udp.sessionTarget ?: "")
        else -> getString(R.string.wifi_state_discovering) + "(已发现 ${udp.announceSnapshot().size} 台)"
    }

    private fun updateOctaveLabel() {
        val lo = piano.baseNote / 12 - 1
        octLabel.text = "C$lo – C${lo + 2}"
    }

    /**
     * 卷帘控制行渲染(§13.1-P2:常驻显示,不再随 alive 显隐;降级时按钮置灰)。
     * 未连接时按钮可用——发送经 canCommand 门(running && !degraded),无目标静默丢弃。
     */
    private fun renderRoll(state: CommandLink.RollState) {
        lblGrid.text = CommandLink.gridLabel(state.gridIndex) + " ▾"
        lblBpm.text = getString(R.string.bpm_fmt, state.bpm)
        // 未连接可点、降级才置灰(降级 = 仅音符模式,protocol §6)
        val usable = !state.degraded
        for (b in arrayOf(
            btnGridDown, btnGridUp, btnUndo, btnRest, btnAudition,
            btnCursorLeft, btnCursorRight, btnCursorHome, btnBpmDown, btnBpmUp
        )) {
            b.isEnabled = usable
        }
        lblGrid.isEnabled = usable
        // 试听带 on 态底色(design §7.4),乐观翻转由 CC104 bit5 回显校正
        btnAudition.setBackgroundColor(
            getColor(if (state.auditionOn && usable) R.color.btn_active else R.color.btn_normal)
        )
        // 并存仲裁(§13.2-8):本地静音 ⇔ 开关关 || (电脑心跳存活 && 电脑监听开)
        // ——监听开着时电脑 GS 已直通发声,本地再响必然双声 + 延迟差拍;
        //   电脑在线但监听关时 GS 无声,本地照常发声(弹琴不无声)
        synth.setMuted(!localSoundOn || (state.alive && state.monitorOn))
        renderStatus()
    }

    /** 本地声音开关按钮态(文案 + on 态底色,§13.2-7) */
    private fun renderLocalSound() {
        btnLocalSound.setText(if (localSoundOn) R.string.local_sound_on else R.string.local_sound_off)
        btnLocalSound.setBackgroundColor(
            getColor(if (localSoundOn) R.color.btn_active else R.color.btn_normal)
        )
    }

    /** 并存仲裁下达(§13.2-8):开关与 renderRoll 两条路径共用,静音判断收在 Synth 内 */
    private fun applySynthMute() {
        val st = rollState
        synth.setMuted(!localSoundOn || (st != null && st.alive && st.monitorOn))
    }

    /**
     * BPM± 长按连发(§13.1-P4):点击 ±1;按住 400ms 后以 80ms 间隔连发
     * (Handler postDelayed,View 无自动重复),抬起/取消时移除回调。
     * 每拍仍是一条独立 CC116,电脑端逐条钳 40-239 并经 CC103 回显校正。
     */
    private fun attachBpmRepeat(btn: Button, delta: Int) {
        btn.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    bpmRepeatFired = false
                    val repeat = object : Runnable {
                        override fun run() {
                            link.onBpmStep(delta)
                            bpmRepeatFired = true
                            bpmRepeatHandler.postDelayed(this, BPM_REPEAT_INTERVAL_MS)
                        }
                    }
                    bpmRepeat = repeat
                    bpmRepeatHandler.postDelayed(repeat, BPM_REPEAT_DELAY_MS)
                    false // 不消费触摸:按钮按下态与点击路径照常
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    bpmRepeat?.let { bpmRepeatHandler.removeCallbacks(it) }
                    bpmRepeat = null
                    false
                }
                else -> false
            }
        }
        btn.setOnClickListener {
            if (!bpmRepeatFired) link.onBpmStep(delta) // 连发已覆盖时抑制抬手多余一拍
        }
    }

    /** 状态栏:状态灯三色(design §4.5)+ 连接芯片(USB/WiFi/无连接) */
    private fun renderStatus() {
        if (!engine.available) return
        val st = rollState
        when {
            st != null && st.alive && st.degraded -> {
                // 版本握手失配 → 降级仅音符模式(design §4.5 / protocol §6)
                statusDot.setTextColor(getColor(R.color.yellow))
                statusText.text = getString(
                    R.string.status_version_mismatch,
                    "v${st.pcMajor}.${st.pcMinor}",
                    "v${CommandLink.PROTOCOL_MAJOR}.${CommandLink.PROTOCOL_MINOR}"
                )
            }
            st != null && st.alive -> {
                statusDot.setTextColor(getColor(R.color.green))
                statusText.setText(R.string.status_roll_connected)
            }
            st != null && st.everAlive -> {
                // 心跳曾到达后超时:电脑伴生程序未运行/未读取(protocol §5.3)
                statusDot.setTextColor(getColor(R.color.text_hint))
                statusText.setText(R.string.status_companion_offline)
            }
            engine.isConnected -> {
                statusDot.setTextColor(getColor(R.color.green))
                statusText.text = getString(R.string.status_connected, usbName ?: "USB MIDI")
            }
            udp.isSessionActive -> {
                statusDot.setTextColor(getColor(R.color.text_hint))
                statusText.text = getString(R.string.status_wifi_waiting, udp.sessionTarget ?: "")
            }
            else -> {
                statusDot.setTextColor(getColor(R.color.red))
                statusText.setText(R.string.status_disconnected)
            }
        }
        renderChip()
    }

    /** 连接芯片文案:USB·设备名 / WiFi·IP / WiFi·未连接 / 无连接(§12.6 UX) */
    private fun renderChip() {
        chipConn.text = when {
            engine.isConnected -> "USB·" + (usbName ?: "MIDI").take(10)
            udp.isSessionActive -> "WiFi·" + (udp.sessionTarget ?: "")
            udp.enabled -> getString(R.string.chip_wifi_idle)
            else -> getString(R.string.chip_none)
        }
    }

    // PianoView.OnKeyListener
    override fun onNoteOn(note: Int, velocity: Int) {
        activeNoteCount++
        link.setKeyboardActive(activeNoteCount > 0) // 心跳 bit5 信息位
        synth.noteOn(note, velocity) // 随身钢琴本地发声(P5;静音判断收在 Synth 内部)
        outNoteOn(note, velocity)
    }

    override fun onNoteOff(note: Int) {
        if (activeNoteCount > 0) activeNoteCount--
        link.setKeyboardActive(activeNoteCount > 0)
        synth.noteOff(note)
        outNoteOff(note)
    }

    override fun onPause() {
        super.onPause()
        // 安全网:任何失焦场景(切后台、息屏)都强制释放音符,避免 DAW 里持续鸣响;
        // 本地合成同步 30ms 线性斜坡收音(P5 止损 §13.2-10)
        piano.releaseAll()
        synth.allNotesOff()
        outPanic()
    }

    override fun onDestroy() {
        super.onDestroy()
        bpmRepeat?.let { bpmRepeatHandler.removeCallbacks(it) }
        bpmRepeat = null
        engine.setListener(null)
        synth.shutdown() // 停 "synth-audio" 线程 + release AudioTrack(P5 §13.2-10)
        udp.stop()
        engine.close()
    }
}
