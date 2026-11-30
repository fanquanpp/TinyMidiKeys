package com.fanqu.tinymidikeys.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 随身钢琴本地合成器(design §13.2):不当 MIDI 时本地发声,纯 Kotlin AudioTrack
 * 流式合成,零第三方依赖(AudioTrack 为 android.media API,minSdk 23 即有 Builder)。
 *
 * 架构(§13.2-2):
 * - 后台单线程 "synth-audio"(daemon)懒启动——首次 noteOn 且未静音时创建;
 *   主线程只向 ConcurrentLinkedQueue 投递命令(NoteOn/NoteOff/AllOff/SetMuted/Shutdown),
 *   线程每个混音块排空命令队列再混音,无锁;线程内禁止任何主线程/UI 触碰
 *   (与 MidiEngine 发送线程同纪律)。
 * - 输出:44100 Hz / PCM 16bit / 单声道流式;缓冲以**字节**统一比较
 *   (getMinBufferSize 返回字节,2048 帧 × 2B ≈ 46ms;混音块 512 帧 ≈ 11.6ms)。
 * - 波形:正弦 wavetable 2048 float 建表一次;每声部每谐波独立相位累加器;
 *   谐波 k=1..6 幅度 1/k,仅保留 f×k < 12000 Hz(反混叠)。
 * - 包络:ADSR——Attack 4ms 线性 / Decay 120ms 线性降至 Sustain 0.7 / Release
 *   指数 ×0.9985/样本,结束条件 = 幅度 < 1e-4(约 6135 样本 ≈ 139ms,非固定时长),
 *   另有末段 3ms 线性收尾保底;释放起点幅度 < 1e-4 直接归零。
 *   无延音踏板语义(P1 已删 CC64 控件,本地合成不实现踏板,§13.2-11)。
 * - 力度与总线:单声幅度 = (vel/127)^1.5;总线增益 0.6/sqrt(max(1, activeVoices)),
 *   再 tanh 软限幅(防和弦削波)。
 * - 并存仲裁(§13.2-8):本地静音 ⇔ 开关关 || (电脑心跳存活 && 电脑监听开),
 *   由 MainActivity.renderRoll 经 [setMuted] 下达;静音判断收在本类内部,
 *   MainActivity 不持有 mute 副本。setMuted false→true 统一 30ms 线性 AllOff 斜坡
 *   收音(不是瞬时归零);本地声音开关持久化(key local_sound)在 MainActivity。
 * - logcat(§13.2-9):tag "Synth",仅记 start/mute 翻转/偷音限频计数/shutdown,
 *   逐音符不打日志。
 */
class LocalSynth {

    companion object {
        private const val TAG = "Synth"

        private const val SAMPLE_RATE = 44100
        private const val VOICES = 16                 // 复音 16 声部(≥8 达标,§13.2-3)
        private const val HARMONICS = 6               // 谐波 k=1..6(§13.2-4)
        private const val HARMONIC_FREQ_MAX = 12000f  // 反混叠:仅保留 f×k < 12000 Hz
        private const val WAVTABLE_SIZE = 2048        // 正弦 wavetable(建表一次)
        private const val BLOCK_FRAMES = 512          // 混音块 ≈11.6ms @44100
        private const val MIN_BUFFER_FRAMES = 2048    // ≈46ms;缓冲域统一为字节(×2B)

        // ADSR(§13.2-5,样本数 @44100)
        private const val ATTACK_SAMPLES = 176        // 4ms 线性
        private const val ATTACK_STEP = 1f / ATTACK_SAMPLES
        private const val DECAY_SAMPLES = 5292        // 120ms 线性降至 Sustain
        private const val SUSTAIN_LEVEL = 0.7f
        private const val DECAY_STEP = (1f - SUSTAIN_LEVEL) / DECAY_SAMPLES
        private const val RELEASE_FACTOR = 0.9985f    // 指数衰减系数/样本
        private const val RELEASE_SAMPLES = 6135      // 到 1e-4 约 6135 样本 ≈ 139ms
        private const val RELEASE_TAIL = 132          // 末段 3ms 线性收尾保底
        private const val RELEASE_END_AMP = 1e-4f     // 结束阈值(非固定时长回收)
        private const val KILL_SAMPLES = 132          // AllOff 30ms 线性斜坡

        private const val BUS_HEADROOM = 0.6f         // 总线增益分子(§13.2-6)

        // 包络阶段
        private const val ST_ATTACK = 0
        private const val ST_DECAY = 1
        private const val ST_SUSTAIN = 2
        private const val ST_RELEASE = 3
        private const val ST_KILLRAMP = 4
    }

    /** 混音命令(§13.2-2);主线程投递,音频线程排空 */
    private sealed class Cmd
    private class CmdNoteOn(val note: Int, val velocity: Int) : Cmd()
    private class CmdNoteOff(val note: Int) : Cmd()
    private class CmdSetMuted(val muted: Boolean) : Cmd()
    private object CmdAllOff : Cmd()
    private object CmdShutdown : Cmd()

    /** 单声部:谐波相位独立累加 + ADSR 状态 */
    private class Voice {
        var active = false
        var note = 0
        var velAmp = 0f        // (vel/127)^1.5
        var stage = ST_ATTACK
        var env = 0f           // 包络幅度 0..1
        var age = 0            // 活跃样本龄(偷音:最早 Attack)
        var relPos = 0         // Release 已历样本
        var killPos = 0        // KILLRAMP 已历样本
        var killEnv0 = 0f      // 斜坡起点幅度(精确 30ms 线性)
        var harmonicCount = 0  // 经反混叠过滤后的谐波数
        val phase = FloatArray(HARMONICS)
        val phaseStep = FloatArray(HARMONICS)
        val harmAmp = FloatArray(HARMONICS)
    }

    // ---- 主线程可见状态 ----
    private val queue = ConcurrentLinkedQueue<Cmd>()
    private val voices = Array(VOICES) { Voice() }

    @Volatile
    private var muted = false // 静音权威态:noteOn 入口门(MainActivity 不持有副本)

    @Volatile
    private var running = false

    @Volatile
    private var thread: Thread? = null

    // ---- 音频线程私有状态 ----
    private val wavtable = FloatArray(WAVTABLE_SIZE).also { t ->
        for (i in t.indices) t[i] = sin(2.0 * PI * i / WAVTABLE_SIZE).toFloat()
    }
    private var stealCount = 0
    private var lastStealLogMs = 0L

    // ---------- 主线程 API ----------

    /** 音符开。静音时忽略(§13.2-7/-8);首次未静音 noteOn 懒启动音频线程 */
    fun noteOn(note: Int, velocity: Int) {
        if (muted) return
        ensureThread()
        queue.offer(CmdNoteOn(note.coerceIn(0, 127), velocity.coerceIn(1, 127)))
    }

    /** 音符关 */
    fun noteOff(note: Int) {
        if (thread == null) return
        queue.offer(CmdNoteOff(note.coerceIn(0, 127)))
    }

    /** 全部音符收音(onPause 止损 §13.2-10;经 30ms 线性斜坡,非瞬时归零) */
    fun allNotesOff() {
        if (thread == null) return
        queue.offer(CmdAllOff)
    }

    /**
     * 并存仲裁下达口(§13.2-8):muted = 开关关 || (电脑存活 && 电脑监听开)。
     * false→true 的任何路径都投递 SetMuted 命令 → 音频线程统一执行 30ms 线性
     * AllOff 斜坡收音,已按住的音不会本地继续鸣响至自然释放。
     */
    fun setMuted(m: Boolean) {
        if (m == muted) return
        muted = m
        Log.i(TAG, "mute -> $m") // 静音翻转日志(§13.2-9)
        if (thread != null) queue.offer(CmdSetMuted(m))
    }

    /** 终止:onDestroy 调用(§13.2-10)。停线程并释放 AudioTrack */
    fun shutdown() {
        val t = thread ?: return
        queue.offer(CmdShutdown)
        thread = null
        t.join(1000)
    }

    private fun ensureThread() {
        if (thread != null) return
        running = true
        val t = Thread({ audioLoop() }, "synth-audio")
        t.isDaemon = true
        t.start()
        thread = t
    }

    // ---------- 音频线程 ----------

    private fun audioLoop() {
        // 缓冲以字节统一比较(§13.2-1):getMinBufferSize 返回字节;16bit 单声道每帧 2B
        val minBufBytes = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufBytes = maxOf(minBufBytes, MIN_BUFFER_FRAMES * 2)
        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME) // 低延迟乐器惯例用途
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufBytes)
        if (Build.VERSION.SDK_INT >= 26) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        val track: AudioTrack
        try {
            track = builder.build()
            track.play()
        } catch (e: Exception) {
            Log.e(TAG, "AudioTrack init/play failed: ${e.message}")
            running = false
            thread = null
            return
        }
        Log.i(
            TAG,
            "start rate=$SAMPLE_RATE bufBytes=$bufBytes perf=" +
                if (Build.VERSION.SDK_INT >= 26) "low-latency" else "default"
        )
        val block = ShortArray(BLOCK_FRAMES)
        while (running) {
            drainCommands()
            if (!running) break
            mixBlock(block)
            try {
                track.write(block, 0, BLOCK_FRAMES, AudioTrack.WRITE_BLOCKING)
            } catch (e: Exception) {
                Log.e(TAG, "write failed: ${e.message}")
                break
            }
        }
        try { track.stop() } catch (_: Exception) {}
        try { track.release() } catch (_: Exception) {}
        Log.i(TAG, "shutdown")
        running = false
        thread = null
    }

    private fun drainCommands() {
        while (true) {
            val c = queue.poll() ?: return
            when (c) {
                is CmdNoteOn -> startVoice(c.note, c.velocity)
                is CmdNoteOff -> releaseVoice(c.note)
                is CmdSetMuted -> if (c.muted) killAll() // false→true 统一斜坡收音(§13.2-8)
                is CmdAllOff -> killAll()                // onPause 止损同款斜坡
                is CmdShutdown -> running = false
            }
        }
    }

    private fun startVoice(note: Int, velocity: Int) {
        val v = freeVoice() ?: stealVoice() ?: return
        v.active = true
        v.note = note
        v.velAmp = (velocity / 127.0).pow(1.5).toFloat()
        v.stage = ST_ATTACK
        v.env = 0f
        v.age = 0
        v.relPos = 0
        v.killPos = 0
        val f = 440.0 * 2.0.pow((note - 69) / 12.0) // MIDI note → Hz(A4=69)
        var k = 0
        for (h in 1..HARMONICS) {
            val hf = f * h
            if (hf >= HARMONIC_FREQ_MAX) break // 反混叠:f×k < 12000 Hz
            v.harmAmp[k] = 1f / h              // 幅度 1/k(软化锯齿)
            v.phase[k] = 0f
            v.phaseStep[k] = (hf * WAVTABLE_SIZE / SAMPLE_RATE).toFloat()
            k++
        }
        v.harmonicCount = k
    }

    private fun freeVoice(): Voice? {
        for (v in voices) if (!v.active) return v
        return null
    }

    /** 偷音(§13.2-3):优先「最早进入 Release」的声部;无 Release 则偷最早 Attack 的 */
    private fun stealVoice(): Voice? {
        var victim: Voice? = null
        var bestRel = -1
        for (v in voices) {
            if (v.active && v.stage == ST_RELEASE && v.relPos > bestRel) {
                bestRel = v.relPos
                victim = v
            }
        }
        if (victim == null) {
            var bestAge = -1
            for (v in voices) {
                if (v.active && v.age > bestAge) {
                    bestAge = v.age
                    victim = v
                }
            }
        }
        if (victim != null) registerSteal()
        return victim
    }

    /** 偷音计数上报 logcat,限频 1 条/秒(§13.2-3/-9) */
    private fun registerSteal() {
        stealCount++
        val now = SystemClock.elapsedRealtime()
        if (now - lastStealLogMs >= 1000) {
            Log.w(TAG, "voice steal x$stealCount (polyphony overflow)")
            stealCount = 0
            lastStealLogMs = now
        }
    }

    /** NoteOff → 同音符所有未释放声部进入 Release;起点幅度低于阈值直接归零 */
    private fun releaseVoice(note: Int) {
        for (v in voices) {
            if (!v.active || v.note != note) continue
            if (v.stage == ST_RELEASE || v.stage == ST_KILLRAMP) continue
            if (v.env < RELEASE_END_AMP) {
                v.active = false
            } else {
                v.stage = ST_RELEASE
                v.relPos = 0
            }
        }
    }

    /** AllOff(30ms 线性斜坡收尾,§13.2-7/-8):记录起点幅度,线性渐变到 0 */
    private fun killAll() {
        for (v in voices) {
            if (!v.active || v.stage == ST_KILLRAMP) continue
            v.stage = ST_KILLRAMP
            v.killPos = 0
            v.killEnv0 = v.env
        }
    }

    /** 声部包络推进一步;返回 false = 声部结束(可回收) */
    private fun advanceEnv(v: Voice): Boolean {
        v.age++
        when (v.stage) {
            ST_ATTACK -> {
                v.env += ATTACK_STEP
                if (v.env >= 1f) {
                    v.env = 1f
                    v.stage = ST_DECAY
                }
            }
            ST_DECAY -> {
                v.env -= DECAY_STEP
                if (v.env <= SUSTAIN_LEVEL) {
                    v.env = SUSTAIN_LEVEL
                    v.stage = ST_SUSTAIN
                }
            }
            ST_SUSTAIN -> Unit
            ST_RELEASE -> {
                v.relPos++
                v.env *= RELEASE_FACTOR // 指数 ×0.9985/样本
                // 结束条件 = 幅度阈值(非固定时长);末段 3ms 线性收尾保底(§13.2-5)
                if (v.env < RELEASE_END_AMP || v.relPos >= RELEASE_SAMPLES) return false
            }
            ST_KILLRAMP -> {
                v.killPos++
                if (v.killPos >= KILL_SAMPLES) return false
                v.env = v.killEnv0 * (KILL_SAMPLES - v.killPos).toFloat() / KILL_SAMPLES
            }
        }
        return true
    }

    /** 混音一块(512 帧)。静音态/无活动声部 → 写零块(线程常驻,CPU 可忽略,§13.2-8) */
    private fun mixBlock(block: ShortArray) {
        var activeCount = 0
        for (v in voices) if (v.active) activeCount++
        if (activeCount == 0) {
            java.util.Arrays.fill(block, 0.toShort())
            return
        }
        // 总线增益 g = 0.6 / sqrt(max(1, activeVoices))(§13.2-6;此分支 activeCount ≥ 1)
        val bus = (BUS_HEADROOM / sqrt(activeCount.toFloat())).toDouble()
        for (i in 0 until BLOCK_FRAMES) {
            var s = 0.0
            for (v in voices) {
                if (!v.active) continue
                if (!advanceEnv(v)) {
                    v.active = false
                    continue
                }
                var sample = 0f
                var h = 0
                while (h < v.harmonicCount) {
                    val idx = v.phase[h].toInt() and (WAVTABLE_SIZE - 1)
                    sample += v.harmAmp[h] * wavtable[idx]
                    v.phase[h] += v.phaseStep[h]
                    if (v.phase[h] >= WAVTABLE_SIZE) v.phase[h] = v.phase[h] - WAVTABLE_SIZE
                    h++
                }
                // Release 末段 3ms 线性收尾:有效幅度按剩余样本线性归零(保底无咔哒)
                var amp = v.env
                if (v.stage == ST_RELEASE) {
                    val remaining = RELEASE_SAMPLES - v.relPos
                    if (remaining < RELEASE_TAIL) {
                        amp *= remaining.toFloat() / RELEASE_TAIL
                    }
                }
                s += sample * amp * v.velAmp
            }
            val limited = tanh(s * bus) // tanh 软限幅(防和弦削波)
            block[i] = (limited * 32767.0).toInt().toShort()
        }
    }
}
