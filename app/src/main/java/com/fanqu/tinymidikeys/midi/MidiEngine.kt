package com.fanqu.tinymidikeys.midi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * MIDI 引擎:负责与系统 USB MIDI 外设端口建立连接并发送 MIDI 消息。
 *
 * 工作原理:
 * - 手机处于 USB 外设(MIDI)模式时,系统会暴露一个 TYPE_USB 的虚拟 MIDI 设备;
 * - 应用通过 MidiManager 打开它并获取 MidiInputPort;
 * - 向 MidiInputPort 写入的字节流会经 USB 直接发送到电脑(参考
 *   MystrixMidiEmulator 的 UsbMidiBridge:发送 = MidiInputPort.send)。
 *
 * 连接检测采用两层机制:
 * - USB_STATE 广播(connected + midi):实时反映"已插线且 USB 用途已切换为 MIDI";
 * - MidiManager.DeviceCallback:负责实际打开/关闭端口。
 */
class MidiEngine(context: Context) {

    interface Listener {
        /** 连接状态变化;总是回调到主线程 */
        fun onConnectionChanged(connected: Boolean, deviceName: String?)
    }

    companion object {
        private const val TAG = "MidiEngine"
        private const val ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE"
        private const val EXTRA_USB_CONNECTED = "connected"
        private const val EXTRA_USB_MIDI = "midi"
    }

    private val appContext: Context = context.applicationContext
    private val midiManager: MidiManager? =
        appContext.getSystemService(Context.MIDI_SERVICE) as? MidiManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var listener: Listener? = null

    private val lock = Any()
    private var device: MidiDevice? = null
    private var port: MidiInputPort? = null
    private var connectedInfoId = -1
    private var connectedName: String? = null
    private var openingInfoId = -1
    private var registered = false

    @Volatile
    var usbMidiMode = false
        private set

    /** 手机端是否支持 Android MIDI API(API 23+ 且厂商未裁剪) */
    val available: Boolean get() = midiManager != null

    /** 当前是否已打开可用的发送端口 */
    val isConnected: Boolean get() = synchronized(lock) { port != null }

    fun setListener(l: Listener?) {
        listener = l
    }

    fun start() {
        val manager = midiManager ?: return
        if (registered) return
        registered = true

        appContext.registerReceiver(usbStateReceiver, IntentFilter(ACTION_USB_STATE))

        manager.registerDeviceCallback(object : MidiManager.DeviceCallback() {
            override fun onDeviceAdded(info: MidiDeviceInfo) {
                tryConnect(info)
            }

            override fun onDeviceRemoved(info: MidiDeviceInfo) {
                synchronized(lock) {
                    if (info.id == connectedInfoId || info.id == openingInfoId) {
                        closeLocked()
                    }
                }
                emit()
            }
        }, mainHandler)

        // 应用启动前若已处于 MIDI 模式,先枚举一次已有设备
        for (info in manager.devices) {
            tryConnect(info)
        }
        emit()
    }

    private val usbStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_USB_STATE) return
            val connected = intent.getBooleanExtra(EXTRA_USB_CONNECTED, false)
            val midi = intent.getBooleanExtra(EXTRA_USB_MIDI, false)
            usbMidiMode = connected && midi
            if (!usbMidiMode) {
                // 线被拔掉或 USB 模式被切走:兜底发一次 All Notes Off,防止卡音
                panic()
            }
            emit()
        }
    }

    private fun tryConnect(info: MidiDeviceInfo) {
        val manager = midiManager ?: return
        if (info.type != MidiDeviceInfo.TYPE_USB) return
        val name = info.properties.getString(MidiDeviceInfo.PROPERTY_NAME)
        synchronized(lock) {
            if (connectedInfoId != -1 || openingInfoId != -1) return
            openingInfoId = info.id
        }
        manager.openDevice(info, MidiManager.OnDeviceOpenedListener { opened ->
            synchronized(lock) {
                if (openingInfoId != info.id) {
                    // 打开期间状态已变化,丢弃结果
                    try { opened?.close() } catch (_: Exception) {}
                } else {
                    openingInfoId = -1
                    if (opened != null) {
                        val p = opened.openInputPort(0)
                        if (p != null) {
                            device = opened
                            port = p
                            connectedInfoId = info.id
                            connectedName = name
                        } else {
                            Log.w(TAG, "openInputPort(0) 失败")
                            try { opened.close() } catch (_: Exception) {}
                        }
                    } else {
                        Log.w(TAG, "openDevice 失败")
                    }
                }
            }
            emit()
        }, mainHandler)
    }

    // ---------- 发送接口(全部线程安全) ----------

    fun noteOn(ch: Int, note: Int, velocity: Int) {
        send(byteArrayOf(
            (0x90 or (ch and 0x0F)).toByte(),
            note.coerceIn(0, 127).toByte(),
            velocity.coerceIn(1, 127).toByte()
        ))
    }

    fun noteOff(ch: Int, note: Int) {
        send(byteArrayOf(
            (0x80 or (ch and 0x0F)).toByte(),
            note.coerceIn(0, 127).toByte(),
            0x40
        ))
    }

    fun cc(ch: Int, controller: Int, value: Int) {
        send(byteArrayOf(
            (0xB0 or (ch and 0x0F)).toByte(),
            controller.coerceIn(0, 127).toByte(),
            value.coerceIn(0, 127).toByte()
        ))
    }

    /** 紧急停止:向全部 16 个通道发送 All Notes Off,并抬起延音踏板 */
    fun panic() {
        for (ch in 0..15) {
            cc(ch, 123, 0) // All Notes Off
            cc(ch, 64, 0)  // Sustain Off
        }
    }

    fun send(msg: ByteArray) {
        synchronized(lock) {
            val p = port ?: return
            try {
                p.send(msg, 0, msg.size)
            } catch (e: Exception) {
                Log.w(TAG, "send 失败: ${e.message}")
            }
        }
    }

    fun close() {
        if (registered) {
            try { appContext.unregisterReceiver(usbStateReceiver) } catch (_: Exception) {}
            registered = false
        }
        synchronized(lock) { closeLocked() }
        emit()
    }

    private fun closeLocked() {
        try { port?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        port = null
        device = null
        connectedInfoId = -1
        connectedName = null
        openingInfoId = -1
    }

    private fun emit() {
        mainHandler.post {
            val connected = isConnected
            val name = synchronized(lock) { connectedName }
            listener?.onConnectionChanged(connected, name)
        }
    }
}
