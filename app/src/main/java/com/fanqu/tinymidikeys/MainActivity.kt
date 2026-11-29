package com.fanqu.tinymidikeys

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.fanqu.tinymidikeys.midi.MidiEngine
import com.fanqu.tinymidikeys.ui.PianoView

class MainActivity : Activity(), PianoView.OnKeyListener {

    private lateinit var engine: MidiEngine
    private lateinit var piano: PianoView
    private lateinit var statusDot: TextView
    private lateinit var statusText: TextView
    private lateinit var octLabel: TextView
    private lateinit var velLabel: TextView
    private lateinit var btnVelMode: Button
    private lateinit var btnSustain: Button
    private lateinit var velSeek: SeekBar
    private lateinit var channelSpin: Spinner

    private var channel = 0 // 0 基:0 = MIDI 通道 1
    private var sustain = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 作为控制器使用时保持常亮
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        engine = MidiEngine(this)
        piano = findViewById(R.id.piano)
        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        octLabel = findViewById(R.id.octLabel)
        velLabel = findViewById(R.id.velLabel)
        btnVelMode = findViewById(R.id.btnVelMode)
        btnSustain = findViewById(R.id.btnSustain)
        velSeek = findViewById(R.id.velSeek)
        channelSpin = findViewById(R.id.channelSpin)

        piano.listener = this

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

        // 连接状态回调
        engine.setListener(object : MidiEngine.Listener {
            override fun onConnectionChanged(connected: Boolean, deviceName: String?) {
                updateStatus(connected, deviceName)
            }
        })

        if (!engine.available) {
            statusDot.setTextColor(getColor(R.color.red))
            statusText.setText(R.string.status_unsupported)
        } else {
            engine.start()
        }
    }

    private fun updateOctaveLabel() {
        val lo = piano.baseNote / 12 - 1
        octLabel.text = "C$lo – C${lo + 2}"
    }

    private fun updateStatus(connected: Boolean, deviceName: String?) {
        if (!engine.available) return
        if (connected) {
            statusDot.setTextColor(getColor(R.color.green))
            statusText.text = getString(R.string.status_connected, deviceName ?: "USB MIDI")
        } else {
            statusDot.setTextColor(getColor(R.color.red))
            statusText.setText(R.string.status_disconnected)
        }
    }

    // PianoView.OnKeyListener
    override fun onNoteOn(note: Int, velocity: Int) {
        engine.noteOn(channel, note, velocity)
    }

    override fun onNoteOff(note: Int) {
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
        engine.close()
    }
}
