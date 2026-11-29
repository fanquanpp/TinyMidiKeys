package com.fanqu.tinymidikeys.midi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * MIDI 引擎:负责与系统 USB MIDI 外设端口建立连接,双向收发 MIDI 消息。
 *
 * 工作原理:
 * - 手机处于 USB 外设(MIDI)模式时,系统会暴露一个 TYPE_USB 的虚拟 MIDI 设备;
 * - 应用通过 MidiManager 打开它并获取 MidiInputPort(发送方向)与
 *   MidiOutputPort(接收方向,docs/design.md §4.2 / protocol.md §7:接收宿主
 *   数据 = device.openOutputPort(0));
 * - 向 MidiInputPort 写入的字节流会经 USB 直接发送到电脑;
 * - MidiOutputPort.connect(receiver) 把电脑方向字节流喂给 MidiReceiver.onSend
 *   (binder 线程),拷贝后经主线程回调 Listener.onMidiMessage。
 *
 * 发送采用队列线程(docs/design.md §4.3):所有 send 只做非阻塞入队,真正的
 * port.send 在独立线程执行——宿主停止读取导致管道卡死时(MidiInputPort.send
 * 会阻塞/抛 IO),UI 线程永不阻塞;失败计数暴露给心跳 bit4 上报(protocol §5.4)。
 *
 * 连接检测采用两层机制:
 * - USB_STATE 广播(connected + midi):实时反映"已插线且 USB 用途已切换为 MIDI";
 * - MidiManager.DeviceCallback:负责实际打开/关闭端口。
 */
class MidiEngine(context: Context) : CommandLink.Transport {

    interface Listener {
        /** 连接状态变化;总是回调到主线程 */
        fun onConnectionChanged(connected: Boolean, deviceName: String?)

        /**
         * 收到电脑方向的字节(完整消息,主线程回调)。
         * msg 即本次收到的全部字节,offset 恒为 0、count = msg.size;
         * 协议解析(ch16 CC 命令)由上层交给 CommandLink 处理。
         */
        fun onMidiMessage(msg: ByteArray, offset: Int, count: Int)
    }

    companion object {
        private const val TAG = "MidiEngine"
        private const val ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE"
        private const val EXTRA_USB_CONNECTED = "connected"
        private const val EXTRA_USB_MIDI = "midi"
        private const val SEND_QUEUE_CAPACITY = 256
        private const val SEND_FAIL_WINDOW_MS = 1000L
    }

    private val appContext: Context = context.applicationContext
    private val midiManager: MidiManager? =
        appContext.getSystemService(Context.MIDI_SERVICE) as? MidiManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var listener: Listener? = null

    private val lock = Any()
    private var device: MidiDevice? = null
    private var port: MidiInputPort? = null
    private var outputPort: MidiOutputPort? = null
    private var connectedInfoId = -1
    private var connectedName: String? = null
    private var openingInfoId = -1
    private var registered = false

    // 发送队列线程状态(docs/design.md §4.3)
    private val sendQueue = LinkedBlockingQueue<ByteArray>(SEND_QUEUE_CAPACITY)

    @Volatile
    private var senderRunning = false

    private var senderThread: Thread? = null

    @Volatile
    private var lastSendFailMs = 0L

    /** 接收方向回调(binder 线程):只做判空/越界防护与拷贝,重活交主线程 */
    private val midiReceiver = object : MidiReceiver() {
        // compileSdk 34 的抽象签名是带 timestamp 的 4 参版本(API 28+)
        override fun onSend(msg: ByteArray?, offset: Int, count: Int, timestamp: Long) {
            // 按 protocol.md §7:msg/offset/length 按文档判空防越界
            if (msg == null || count <= 0 || offset < 0 || offset + count > msg.size) return
            val copy = msg.copyOfRange(offset, offset + count)
            mainHandler.post { listener?.onMidiMessage(copy, 0, copy.size) }
        }
    }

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
        startSenderThread()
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
                            // 接收方向(docs/design.md §4.2 / protocol.md §7):
                            // 失败则容错降级为仅发送,记录日志,不崩
                            val out = opened.openOutputPort(0)
                            if (out != null) {
                                out.connect(midiReceiver)
                            } else {
                                Log.w(TAG, "openOutputPort(0) 失败:降级为仅发送(电脑→手机回显不可用)")
                            }
                            device = opened
                            port = p
                            outputPort = out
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

    // ---------- 发送接口(全部线程安全:只做非阻塞入队) ----------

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

    /**
     * 入队待发消息(CommandLink.Transport)。非阻塞:队列满(管道阻塞积压)时
     * 丢弃并计失败,由心跳 bit4 上报(protocol §5.4);真正的 port.send 由
     * 发送队列线程执行,UI 线程永不阻塞。
     */
    override fun send(msg: ByteArray) {
        if (!senderRunning) return
        if (!sendQueue.offer(msg)) {
            lastSendFailMs = SystemClock.elapsedRealtime()
            Log.w(TAG, "发送队列满,丢弃消息(管道阻塞?)")
        }
    }

    /** 最近 1 秒内是否有发送失败(protocol §5.4 → CommandLink 心跳 bit4) */
    override fun sendFailedRecently(): Boolean =
        SystemClock.elapsedRealtime() - lastSendFailMs < SEND_FAIL_WINDOW_MS

    /** 发送队列线程:逐条取出并写入 MidiInputPort(docs/design.md §4.3) */
    private fun startSenderThread() {
        if (senderRunning) return
        senderRunning = true
        val t = Thread({
            while (senderRunning) {
                val msg = try {
                    sendQueue.poll(200, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    null
                } ?: continue
                // 只在锁内取端口引用,send 在锁外:管道卡死时 send 阻塞不会
                // 拖住 closeLocked(主线程断线路径)
                val p = synchronized(lock) { port }
                if (p == null) continue
                try {
                    p.send(msg, 0, msg.size)
                } catch (e: Exception) {
                    lastSendFailMs = SystemClock.elapsedRealtime()
                    Log.w(TAG, "send 失败: ${e.message}")
                }
            }
        }, "midi-sender")
        t.start()
        senderThread = t
    }

    fun close() {
        senderRunning = false // 发送线程在 ≤200ms 内自行退出
        if (registered) {
            try { appContext.unregisterReceiver(usbStateReceiver) } catch (_: Exception) {}
            registered = false
        }
        synchronized(lock) { closeLocked() }
        emit()
    }

    private fun closeLocked() {
        // 接收端口:先断开接收器再关闭(docs/design.md §4.4)
        try { outputPort?.disconnect(midiReceiver) } catch (_: Exception) {}
        try { outputPort?.close() } catch (_: Exception) {}
        try { port?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        port = null
        outputPort = null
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
