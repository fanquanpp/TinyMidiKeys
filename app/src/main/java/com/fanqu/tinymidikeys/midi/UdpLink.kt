package com.fanqu.tinymidikeys.midi

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * WiFi/局域网传输(MCX-UDP,protocol.md §9;design.md §12.6)。
 *
 * 帧格式(二进制大端,单数据报 ≤1 MTU):
 * ```
 * 'MCX'(3B) | ver=1(1B) | type(1B:0x01 事件/0x03 探测/0x04 通告)
 * | seq uint16(仅诊断) | tstamp uint32 | count uint8 | count × 3B(status,d1,d2)
 * ```
 * - 帧内三元组即协议 §3 的原始 MIDI 消息,语义层(CC102-119/心跳/降级)与 USB
 *   逐字相同——由 MainActivity 喂给同一个 CommandLink.processBytes,本类不解析语义;
 * - 会话端口约定(§9.4):本 socket **bind 固定本地端口 50052**(对称端口,
 *   PC 回发目标确定);目标 = PC 地址:50052(端口两端常量);
 * - 发现(§9.3):向 255.255.255.255:50052 发 0x03 探测 ×3(500ms 间隔),
 *   PC 回 0x04 通告(主机名+版本+USB 在线标志),**通告来源地址即应连接的 PC IP**
 *   (自动消除 PC 多网卡歧义);广播不可达(AP 客户端隔离)时由用户手动输 IP 兜底;
 * - 优先级仲裁在 MainActivity 的路由层:USB 恒优先,本类只在 USB 断开时被路由命中;
 *   发送端永远单选,不存在双发去重问题(protocol §9.4);
 * - 线程模型(与 MidiEngine §4.3 同构):send() 只做非阻塞入队;真正的
 *   DatagramSocket.send 在发送线程执行——UDP sendto 属网络 I/O,主线程直发会触发
 *   NetworkOnMainThreadException,且链路劣化时不得卡 UI 线程;接收在独立线程
 *   阻塞 receive,回调经主线程 Handler 派发。
 */
class UdpLink(context: Context) : CommandLink.Transport {

    interface Listener {
        /** 收到 PC → 手机方向的原始 MIDI 三元组(主线程;语义同 MidiEngine.onMidiMessage) */
        fun onMidiMessage(msg: ByteArray)

        /** 发现/更新一台电脑的通告(主线程) */
        fun onAnnounce(a: Announce)

        /** 启停/目标/开关状态变化(主线程;驱动连接芯片与设置页) */
        fun onWifiStateChanged()
    }

    /** 一台被发现电脑的通告内容(protocol §9.2 0x04 载荷) */
    data class Announce(
        val address: String,   // 通告来源 IP = 应连接的 PC 地址(§9.3)
        val hostname: String,
        val version: String,
        val usbOnline: Boolean, // flags bit0:PC 当前 USB 设备在线
    )

    companion object {
        private const val TAG = "UdpLink"

        /** UDP 50052(protocol §9.1;手机 bind 固定本地端口,PC 监听端口,两端常量) */
        const val PORT = 50052
        private const val TYPE_EVENT = 0x01
        private const val TYPE_PROBE = 0x03
        private const val TYPE_ANNOUNCE = 0x04
        private const val FRAME_HEADER = 12     // 魔数3 + ver1 + type1 + seq2 + tstamp4 + count1
        private const val PROBE_BURST = 3       // §9.3:探测 ×3
        private const val PROBE_GAP_MS = 500L
        private const val REPROBE_MS = 10_000L  // 无会话时周期性再探测,保发现列表新鲜
        private const val SEND_FAIL_WINDOW_MS = 1000L
        private const val QUEUE_CAPACITY = 256
        private val BROADCAST: InetAddress by lazy {
            try { InetAddress.getByName("255.255.255.255") } catch (_: Exception) { InetAddress.getByName("0.0.0.0") }
        }
    }

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs = appContext.getSharedPreferences("wifi_link", Context.MODE_PRIVATE)

    var listener: Listener? = null

    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var running = false

    @Volatile
    private var senderRunning = false

    private var rxThread: Thread? = null
    private var senderThread: Thread? = null

    // 会话目标(PC addr:50052);主线程写,setTarget 时快照进 Out 队列项
    @Volatile
    private var target: InetSocketAddress? = null

    /** 发现列表(ip → 最新通告;主线程访问) */
    private val announces = LinkedHashMap<String, Announce>()

    // 发送队列(UI/协议线程只入队;设计 §4.3 同款)
    private class Out(val bytes: ByteArray, val to: InetAddress)

    private val txQueue = LinkedBlockingQueue<Out>(QUEUE_CAPACITY)
    private var txSeq = 0
    private var rxSeq = -1

    /** bind 完成标志(主线程 UI 状态用;IO 线程置位) */
    @Volatile
    private var bindOk = false

    /** 丢包诊断计数(seq 跳变累计,仅状态展示,不参与协议判定) */
    @Volatile
    var dropped = 0
        private set

    @Volatile
    private var lastSendFailMs = 0L

    // ---------- 开关与会话(UI 设置项,SharedPreferences 持久化) ----------

    /** WiFi 模式开关(设置里开关;重启后自动恢复) */
    val enabled: Boolean
        get() = prefs.getBoolean("enabled", false)

    /** 开/关 WiFi 传输(关 = 停 socket 与线程、清会话目标) */
    fun setEnabled(on: Boolean) {
        diag("setEnabled($on) called, was=${prefs.getBoolean("enabled", false)}")
        if (prefs.getBoolean("enabled", false) == on && running == on) return
        prefs.edit().putBoolean("enabled", on).apply()
        if (on) start() else stop()
    }

    /** 当前会话目标 IP(null = 未建立会话) */
    val sessionTarget: String?
        get() = target?.address?.hostAddress

    /** 会话是否已配置(传输已启动且目标已选;PC 可达性由 CommandLink 心跳存活判定) */
    val isSessionActive: Boolean
        get() = running && bindOk && target != null

    /** 手动输 IP / 点通告连接(非法输入静默拒绝并通知状态) */
    fun setTarget(ip: String) {
        val t = ip.trim()
        if (!isValidIpv4(t)) {
            Log.w(TAG, "非法 IP: $t")
            notifyState()
            return
        }
        val addr = try {
            // 数字点分 IPv4:getByName 走本地解析快速路径,无 DNS 网络操作
            InetAddress.getByName(t)
        } catch (e: Exception) {
            Log.w(TAG, "解析失败: $t (${e.message})")
            notifyState()
            return
        }
        target = InetSocketAddress(addr, PORT)
        prefs.edit().putString("last_ip", t).apply()
        mainHandler.removeCallbacks(reprobeRunnable)
        notifyState()
    }

    /** 断开会话(保持开关与发现列表) */
    fun clearTarget() {
        target = null
        if (running) mainHandler.postDelayed(reprobeRunnable, REPROBE_MS)
        notifyState()
    }

    private fun isValidIpv4(s: String): Boolean {
        val m = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(s) ?: return false
        return m.groupValues.drop(1).all { (it.toIntOrNull() ?: 256) in 0..255 }
    }

    /** 发现列表快照(主线程) */
    fun announceSnapshot(): List<Announce> = ArrayList(announces.values)

    // ---------- 生命周期 ----------

    /**
     * 启动 WiFi 传输。socket 创建/bind **必须离开主线程**:Android 默认线程策略对
     * 主线程网络操作抛 NetworkOnMainThreadException(本机实测:主线程 bind 被吞成
     * 静默失败,传输永远起不来)——与 MidiEngine 发送队列线程(设计 §4.3)同纪律。
     */
    @Synchronized
    fun start() {
        if (running) return
        running = true
        diag("start() called")
        Log.i(TAG, "start:开启 WiFi 传输(bind $PORT)")
        senderRunning = true
        val t = Thread({
            val s: DatagramSocket? = tryBind()
            if (s == null) {
                running = false
                senderRunning = false
                bindOk = false
                mainHandler.post { notifyState() }
                return@Thread
            }
            socket = s
            bindOk = true
            diag("bind OK, sender loop begin")
            Log.i(TAG, "bind $PORT ok")
            // 恢复上次会话目标(重启后 WiFi 会话自动待命;可达性由心跳判定)
            val lastIp = prefs.getString("last_ip", null)
            if (lastIp != null && isValidIpv4(lastIp)) {
                try {
                    target = InetSocketAddress(InetAddress.getByName(lastIp), PORT)
                    Log.i(TAG, "恢复会话目标 $lastIp:$PORT")
                } catch (_: Exception) {}
            }
            // 发送队列线程主体(出站全部经此线程,主线程只入队)
            while (senderRunning) {
                val out = try {
                    txQueue.poll(200, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    null
                } ?: continue
                try {
                    s.send(DatagramPacket(out.bytes, out.bytes.size, out.to, PORT))
                } catch (e: Exception) {
                    lastSendFailMs = SystemClock.elapsedRealtime()
                    Log.w(TAG, "send 失败: ${e.message}")
                }
            }
        }, "udp-io")
        t.start()
        senderThread = t
        startRx()
        mainHandler.post {
            probeBurst()
            if (target == null) mainHandler.postDelayed(reprobeRunnable, REPROBE_MS)
            notifyState()
        }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        Log.i(TAG, "stop:关闭 WiFi 传输")
        mainHandler.removeCallbacks(reprobeRunnable)
        senderRunning = false
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        target = null
        bindOk = false
        notifyState()
    }

    /**
     * bind 降级阶梯(联调诊断 + 真机兼容):
     * 1) §9.4 对称端口:0.0.0.0:50052(首选);
     * 2) WiFi 网卡具体 IPv4:50052(个别 ROM 对通配 bind 收紧);
     * 3) 通配临时端口(功能等价:protocol §9.3 PC 回发一律取 recvfrom 来源地址,
     *    不硬编码手机端口;固定端口是「可预期性」约定而非协议必要条件)。
     * 每级失败原因写入 diag,便于定位 ROM 限制(本机曾测得 EPERM)。
     */
    private fun tryBind(): DatagramSocket? {
        // 1) 0.0.0.0:50052
        try {
            return DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(PORT))
            }.also { diag("bind 0.0.0.0:$PORT OK") }
        } catch (e: Exception) {
            diag("bind 0.0.0.0:$PORT FAIL ${e.javaClass.simpleName}: ${e.message}")
        }
        // 2) WiFi 网卡 IPv4:50052
        try {
            val ip4 = wifiIPv4()
            diag("wifi IPv4=$ip4")
            if (ip4 != null) {
                return DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(ip4, PORT))
                }.also { diag("bind $ip4:$PORT OK") }
            }
        } catch (e: Exception) {
            diag("bind wifiIP:$PORT FAIL ${e.javaClass.simpleName}: ${e.message}")
        }
        // 3) 通配 + 临时端口
        try {
            return DatagramSocket(0).apply {
                reuseAddress = true
            }.also { diag("bind ephemeral OK localPort=${it.localPort}") }
        } catch (e: Exception) {
            diag("bind ephemeral FAIL ${e.javaClass.simpleName}: ${e.message}")
        }
        return null
    }

    private fun wifiIPv4(): InetAddress? {
        val all = java.net.NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nif -> nif.inetAddresses.asSequence().map { nif.name to it } }
            .filter { (_, a) -> a is java.net.Inet4Address && !a.isAnyLocalAddress }
            .toList()
        // 优先 wlan*(物理 WiFi),避开 VPN/热点虚拟网卡(如 172.19.0.1 隧道)
        return all.firstOrNull { (name, _) -> name.startsWith("wlan") }?.second
            ?: all.firstOrNull()?.second
    }

    /** 手机全部 wlan IPv4(探测子网定向广播用;无则空) */
    private fun wlanIPv4s(): List<Pair<InetAddress, InetAddress?>> {
        // (地址, 该网段的定向广播地址)
        val out = ArrayList<Pair<InetAddress, InetAddress?>>()
        try {
            for (nif in java.net.NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                if (!nif.name.startsWith("wlan")) continue
                for (ia in nif.interfaceAddresses) {
                    val a = ia.address
                    if (a is java.net.Inet4Address && !a.isAnyLocalAddress) {
                        out.add(a to ia.broadcast)
                    }
                }
            }
        } catch (_: Exception) {}
        return out
    }

    private fun startRx() {
        val t = Thread({
            val buf = ByteArray(2048)
            var errors = 0
            while (running) {
                val s = socket
                if (s == null) {
                    if (bindOk || !running) break // bind 失败终局,或已 stop
                    try { Thread.sleep(20) } catch (_: InterruptedException) { break }
                    continue
                }
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    s.receive(pkt)
                    errors = 0
                } catch (e: SocketException) {
                    break // stop() 关 socket 的正常退出路径
                } catch (e: Exception) {
                    if (++errors > 50) break // 防异常风暴
                    try { Thread.sleep(100) } catch (_: InterruptedException) { break }
                    continue
                }
                handlePacket(buf, pkt.length, pkt.address)
            }
        }, "udp-rx")
        t.start()
        rxThread = t
    }

    // ---------- 帧构造与发送 ----------

    /** 12 字节帧头 + count×3 载荷区(大端);仅主线程调用 */
    private fun header(type: Int, count: Int): ByteArray {
        val b = ByteArray(FRAME_HEADER + count * 3)
        b[0] = 'M'.code.toByte(); b[1] = 'C'.code.toByte(); b[2] = 'X'.code.toByte()
        b[3] = 1 // ver
        b[4] = type.toByte()
        txSeq = (txSeq + 1) and 0xFFFF
        b[5] = (txSeq shr 8).toByte(); b[6] = txSeq.toByte()
        val ts = SystemClock.elapsedRealtime().toLong() and 0xFFFFFFFFL
        b[7] = (ts shr 24).toByte(); b[8] = (ts shr 16).toByte()
        b[9] = (ts shr 8).toByte(); b[10] = ts.toByte()
        b[11] = count.toByte()
        return b
    }

    /** CommandLink.Transport:非阻塞入队(队列满 = 链路积压,计失败由心跳 bit4 上报) */
    override fun send(msg: ByteArray) {
        val t = target ?: return // 无会话:静默丢弃(USB 优先路径未命中本类)
        val n = msg.size / 3
        if (n == 0 || n > 127) return
        val frame = header(TYPE_EVENT, n)
        System.arraycopy(msg, 0, frame, FRAME_HEADER, n * 3)
        if (!txQueue.offer(Out(frame, t.address))) {
            lastSendFailMs = SystemClock.elapsedRealtime()
        }
    }

    override fun sendFailedRecently(): Boolean =
        SystemClock.elapsedRealtime() - lastSendFailMs < SEND_FAIL_WINDOW_MS

    /** 音符/CC 直发入口(MainActivity 在 USB 断开时路由到本类) */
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

    /** 紧急静音:与 MidiEngine.panic 同语义(全 16 通道 All Notes Off + Sustain Off) */
    fun panic() {
        for (ch in 0..15) {
            cc(ch, 123, 0)
            cc(ch, 64, 0)
        }
    }

    // ---------- 探测与通告 ----------

    private val reprobeRunnable = object : Runnable {
        override fun run() {
            if (!running || target != null) return
            sendProbe()
            mainHandler.postDelayed(this, REPROBE_MS)
        }
    }

    /** 探测突发 ×3 @500ms(§9.3);手动刷新时先清旧列表 */
    fun probeBurst() {
        for (k in 0 until PROBE_BURST) {
            mainHandler.postDelayed({ if (running) sendProbe() }, k * PROBE_GAP_MS)
        }
    }

    /** 设置页「重新探测」:清列表 + 探测突发 */
    fun rescan() {
        announces.clear()
        notifyState()
        probeBurst()
    }

    private fun sendProbe() {
        if (!running) return
        val frame = header(TYPE_PROBE, 0) // count=0,探测载荷为空(§9.2)
        // 受限广播 255.255.255.255(§9.3)+ 每张 wlan 网卡的子网定向广播:
        // 手机开 VPN 时受限广播会被默认路由吸进隧道,定向广播经 WiFi 路由可达
        diag("sendProbe enqueue")
        if (!txQueue.offer(Out(frame, BROADCAST))) {
            Log.w(TAG, "探测队列满")
        }
        for ((addr, bc) in wlanIPv4s()) {
            if (bc != null && txQueue.offer(Out(frame, bc))) {
                diag("sendProbe subnet-bc -> ${bc.hostAddress}")
            } else if (bc == null) {
                // 无广播地址:向网段 .255 兜底构造
                val h = addr.hostAddress ?: continue
                val subnet = h.substringBeforeLast('.') + ".255"
                try {
                    txQueue.offer(Out(frame, InetAddress.getByName(subnet)))
                    diag("sendProbe .255 -> $subnet")
                } catch (_: Exception) {}
            }
        }
    }

    // ---------- 接收解析 ----------

    private fun handlePacket(buf: ByteArray, len: Int, from: InetAddress) {
        if (len < FRAME_HEADER) return
        if (buf[0] != 'M'.code.toByte() || buf[1] != 'C'.code.toByte() || buf[2] != 'X'.code.toByte()) return
        if (buf[3].toInt() != 1) return // ver 不符:忽略(前向:未知版本不解析)
        val type = buf[4].toInt() and 0xFF
        val seq = ((buf[5].toInt() and 0xFF) shl 8) or (buf[6].toInt() and 0xFF)
        if (rxSeq >= 0) {
            val d = (seq - rxSeq) and 0xFFFF
            if (d in 2..1023) dropped += d - 1 // seq 跳变诊断计数(§9.2,不做重传)
        }
        rxSeq = seq
        val count = buf[11].toInt() and 0xFF
        when (type) {
            TYPE_EVENT -> {
                val msgs = ArrayList<ByteArray>(count)
                var i = FRAME_HEADER
                var ok = true
                for (k in 0 until count) {
                    if (i + 3 > len) { ok = false; break }
                    msgs.add(byteArrayOf(buf[i], buf[i + 1], buf[i + 2]))
                    i += 3
                }
                if (!ok || msgs.isEmpty()) return
                mainHandler.post {
                    val l = listener ?: return@post
                    for (m in msgs) l.onMidiMessage(m)
                }
            }
            TYPE_ANNOUNCE -> {
                // 载荷(§9.2):hostname_len u8 + hostname + ver_len u8 + version + flags u8 + rsv u8
                val end = FRAME_HEADER + count
                if (count < 4 || end > len) return
                var i = FRAME_HEADER
                val hl = buf[i].toInt() and 0xFF; i++
                if (hl > 32 || i + hl > end) return
                val host = String(buf, i, hl, Charsets.UTF_8); i += hl
                if (i >= end) return
                val vl = buf[i].toInt() and 0xFF; i++
                if (vl > 16 || i + vl > end) return
                val ver = String(buf, i, vl, Charsets.UTF_8); i += vl
                if (i >= end) return
                val flags = buf[i].toInt() and 0xFF
                val ip = from.hostAddress ?: return
                val a = Announce(ip, host, ver, flags and 0x01 != 0)
                mainHandler.post {
                    announces[ip] = a // 来源地址即应连接的 PC 地址(§9.3)
                    listener?.onAnnounce(a)
                }
            }
            else -> Unit // 未知帧型:忽略(前向兼容,铁律 5 精神)
        }
    }

    private fun notifyState() {
        mainHandler.post { listener?.onWifiStateChanged() }
    }

    /**
     * 文件诊断(临时,联调用):MIUI 抑制三方 app logcat 时,把关键转折写到
     * app **内部**私有文件目录(run-as 可直读);外部存储在部分 MIUI 上
     * getExternalFilesDir 不可靠。交付前随联调收尾评估是否移除。
     */
    private fun diag(msg: String) {
        try {
            val f = java.io.File(appContext.filesDir, "udp_diag.txt")
            if (f.length() > 262_144L) f.delete() // 上限 256KB,防长期探测刷盘
            f.appendText("${SystemClock.elapsedRealtime()} $msg\n")
        } catch (_: Exception) {}
    }

    init {
        diag("UdpLink constructed, pref enabled=${prefs.getBoolean("enabled", false)}")
    }
}
