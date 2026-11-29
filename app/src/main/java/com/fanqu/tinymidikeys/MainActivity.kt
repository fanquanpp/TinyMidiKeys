package com.fanqu.tinymidikeys

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.fanqu.tinymidikeys.midi.CommandLink
import com.fanqu.tinymidikeys.midi.MidiEngine
import com.fanqu.tinymidikeys.ui.PianoView

class MainActivity : Activity(), PianoView.OnKeyListener {

    private lateinit var engine: MidiEngine
    private lateinit var link: CommandLink
    private lateinit var piano: PianoView
    private lateinit var statusDot: TextView
    private lateinit var statusText: TextView
    private lateinit var octLabel: TextView
    private lateinit var velLabel: TextView
    private lateinit var btnVelMode: Button
    private lateinit var btnSustain: Button
    private lateinit var velSeek: SeekBar
    private lateinit var channelSpin: Spinner

    // 卷帘控制行(默认隐藏;收到电脑心跳后显示,2.5 秒无心跳自动隐藏)
    private lateinit var rollRow: LinearLayout
    private lateinit var btnGridDown: Button
    private lateinit var lblGrid: Button
    private lateinit var btnGridUp: Button
    private lateinit var btnUndo: Button
    private lateinit var btnRest: Button
    private lateinit var btnAudition: Button
    private lateinit var lblBpm: TextView

    private var channel = 0 // 0 基:0 = MIDI 通道 1
    private var sustain = false

    // 电脑侧链接状态(渲染缓存)
    private var usbConnected = false
    private var usbName: String? = null
    private var rollState: CommandLink.RollState? = null
    private var activeNoteCount = 0 // 键盘活动音符计数 → 心跳 bit5 信息位

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 作为控制器使用时保持常亮
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        engine = MidiEngine(this)
        link = CommandLink(engine, object : CommandLink.Listener {
            override fun onRollStateChanged(state: CommandLink.RollState) {
                rollState = state
                renderRoll(state)
            }
        })
        piano = findViewById(R.id.piano)
        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        octLabel = findViewById(R.id.octLabel)
        velLabel = findViewById(R.id.velLabel)
        btnVelMode = findViewById(R.id.btnVelMode)
        btnSustain = findViewById(R.id.btnSustain)
        velSeek = findViewById(R.id.velSeek)
        channelSpin = findViewById(R.id.channelSpin)
        rollRow = findViewById(R.id.rollRow)
        btnGridDown = findViewById(R.id.btnGridDown)
        lblGrid = findViewById(R.id.lblGrid)
        btnGridUp = findViewById(R.id.btnGridUp)
        btnUndo = findViewById(R.id.btnUndo)
        btnRest = findViewById(R.id.btnRest)
        btnAudition = findViewById(R.id.btnAudition)
        lblBpm = findViewById(R.id.lblBpm)

        piano.listener = this

        // 卷帘遥控按钮(protocol.md §3.1:± = 本地档 ±1 后发绝对目标 CC112;
        // 撤销/休止/试听为脉冲类,只发按下值 127)
        btnGridDown.setOnClickListener { link.onGridStep(-1) }
        btnGridUp.setOnClickListener { link.onGridStep(+1) }
        lblGrid.setOnClickListener { showGridPicker() } // GRIDS 十档直选(design §4.6)
        btnUndo.setOnClickListener { link.onUndo() }
        btnRest.setOnClickListener { link.onRest() }
        btnAudition.setOnClickListener { link.onAuditionToggle() }

        // 八度切换:切换前先释放已按住的音符,避免旧音区卡音
        findViewById<Button>(R.id.btnOctDown).setOnClickListener {
            piano.baseNote -= 12
            engine.panic()
            updateOctaveLabel()
        }
        findViewById<Button>(R.id.btnOctUp).setOnClickListener {
            piano.baseNote += 12
            engine.panic()
            updateOctaveLabel()
        }
        updateOctaveLabel()

        // 延音踏板(CC64)
        btnSustain.setOnClickListener {
            sustain = !sustain
            engine.cc(channel, 64, if (sustain) 127 else 0)
            btnSustain.setBackgroundColor(
                getColor(if (sustain) R.color.btn_active else R.color.btn_normal)
            )
        }

        // 力度模式:固定值 / 按键纵向位置
        btnVelMode.setOnClickListener {
            piano.fixedVelocity = !piano.fixedVelocity
            velSeek.isEnabled = piano.fixedVelocity
            btnVelMode.setText(
                if (piano.fixedVelocity) R.string.vel_mode_fixed else R.string.vel_mode_touch
            )
        }
        velSeek.max = 127
        velSeek.progress = piano.velocityFixed
        velSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                piano.velocityFixed = progress
                velLabel.text = piano.velocityFixed.toString()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        velLabel.text = piano.velocityFixed.toString()

        // MIDI 通道
        val channels = (1..16).map { "通道 $it" }
        channelSpin.adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, channels)
        channelSpin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position != channel) {
                    engine.panic()
                    channel = position
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Panic:手动紧急静音
        findViewById<Button>(R.id.btnPanic).setOnClickListener {
            piano.releaseAll()
            engine.panic()
        }

        // 连接状态 + 接收方向回调
        engine.setListener(object : MidiEngine.Listener {
            override fun onConnectionChanged(connected: Boolean, deviceName: String?) {
                usbConnected = connected
                usbName = deviceName
                // 传输层就绪/断开 → CommandLink 心跳与在线状态起停(design §4.4)
                if (connected) link.start() else link.stop()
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
    }

    /** GRIDS 十档直选弹窗(design §4.6) */
    private fun showGridPicker() {
        val labels = CommandLink.GRIDS.map { CommandLink.gridLabel(it - 1) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.grid_picker_title)
            .setItems(labels) { _, which -> link.onGridPick(which) }
            .show()
    }

    private fun updateOctaveLabel() {
        val lo = piano.baseNote / 12 - 1
        octLabel.text = "C$lo – C${lo + 2}"
    }

    /** 卷帘控制行渲染(ask:心跳存活显示、2.5s 超时隐藏;降级时按钮置灰) */
    private fun renderRoll(state: CommandLink.RollState) {
        rollRow.visibility = if (state.alive) View.VISIBLE else View.GONE
        lblGrid.text = CommandLink.gridLabel(state.gridIndex)
        lblBpm.text = getString(R.string.bpm_fmt, state.bpm)
        val usable = state.alive && !state.degraded
        for (b in arrayOf(btnGridDown, btnGridUp, btnUndo, btnRest, btnAudition)) {
            b.isEnabled = usable
        }
        lblGrid.isEnabled = usable
        // 试听带 on 态底色(design §7.4),乐观翻转由 CC104 bit5 回显校正
        btnAudition.setBackgroundColor(
            getColor(if (state.auditionOn && usable) R.color.btn_active else R.color.btn_normal)
        )
        renderStatus()
    }

    /** 状态栏:状态灯三色(design §4.5)+ 卷帘连接提示(ask) */
    private fun renderStatus() {
        if (!engine.available) return
        val st = rollState
        when {
            !usbConnected -> {
                statusDot.setTextColor(getColor(R.color.red))
                statusText.setText(R.string.status_disconnected)
            }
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
            else -> {
                statusDot.setTextColor(getColor(R.color.green))
                statusText.text = getString(R.string.status_connected, usbName ?: "USB MIDI")
            }
        }
    }

    // PianoView.OnKeyListener
    override fun onNoteOn(note: Int, velocity: Int) {
        activeNoteCount++
        link.setKeyboardActive(activeNoteCount > 0) // 心跳 bit5 信息位
        engine.noteOn(channel, note, velocity)
    }

    override fun onNoteOff(note: Int) {
        if (activeNoteCount > 0) activeNoteCount--
        link.setKeyboardActive(activeNoteCount > 0)
        engine.noteOff(channel, note)
    }

    override fun onPause() {
        super.onPause()
        // 安全网:任何失焦场景(切后台、息屏)都强制释放音符,避免 DAW 里持续鸣响
        piano.releaseAll()
        engine.panic()
    }

    override fun onDestroy() {
        super.onDestroy()
        engine.setListener(null)
        engine.close()
    }
}
