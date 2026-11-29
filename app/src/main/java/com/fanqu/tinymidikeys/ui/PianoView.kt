package com.fanqu.tinymidikeys.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View

/**
 * 两个八度(25 键,C 到高音 C)的钢琴键盘控件。
 *
 * - 多点触控:每个手指独立对应一个音符(维护 pointerId → note 映射);
 * - 滑动换键(连奏/刮奏):手指滑到新键时自动补发前一个音符的 Note Off 和新音符的 Note On,
 *   避免音符堆叠或漏松;
 * - 力度:固定值,或"按键纵向位置映射"(按得越靠下力度越大,模拟真实键盘的力度层次);
 * - 控件只产生音符事件,通过回调交给上层(MidiEngine),自身不依赖 MIDI API。
 */
class PianoView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    interface OnKeyListener {
        fun onNoteOn(note: Int, velocity: Int)
        fun onNoteOff(note: Int)
    }

    var listener: OnKeyListener? = null

    /** 键盘最左端 C 的 MIDI 音符号(自动收敛到合法范围) */
    var baseNote: Int = DEFAULT_BASE_NOTE
        set(value) {
            val clamped = value.coerceIn(MIN_BASE_NOTE, MAX_BASE_NOTE)
            if (clamped != field) {
                releaseAll()
                field = clamped
                invalidate()
            }
        }

    /** true = 固定力度;false = 按键纵向位置映射力度 */
    var fixedVelocity = true

    /** 固定力度值(1–127) */
    var velocityFixed = 100
        set(value) {
            field = value.coerceIn(1, 127)
        }

    private val pointers = SparseArray<Int>() // pointerId -> MIDI note
    private val activeNotes = HashSet<Int>()

    private val blackRects = ArrayList<RectF>()
    private val blackNotes = ArrayList<Int>()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = 0xFF8A8F98.toInt()
    }

    // 黑键音名标注(design §12.3):黑底提亮灰,字号 = 白键 × 0.75(0.16/0.22)
    private val blackLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = 0xFF9AA0AA.toInt()
    }
    private val linePaint = Paint().apply {
        color = 0xFF262B36.toInt()
        strokeWidth = resources.displayMetrics.density
    }

    private var keyWidth = 0f
    private var blackHeight = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGeometry(w.toFloat(), h.toFloat())
    }

    private fun rebuildGeometry(w: Float, h: Float) {
        blackRects.clear()
        blackNotes.clear()
        if (w <= 0f || h <= 0f) return
        keyWidth = w / WHITE_KEY_COUNT
        blackHeight = h * 0.62f
        val bw = keyWidth * 0.62f
        for (b in BLACK_BOUNDARIES) {
            val left = (b * keyWidth - bw / 2f).coerceAtLeast(0f)
            blackRects.add(RectF(left, 0f, left + bw, blackHeight))
            blackNotes.add(whiteNote(b - 1) + 1)
        }
        labelPaint.textSize = keyWidth * 0.22f
        blackLabelPaint.textSize = keyWidth * 0.16f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val h = height.toFloat()
        // 白键
        for (i in 0 until WHITE_KEY_COUNT) {
            val note = whiteNote(i)
            fillPaint.color = if (note in activeNotes) COLOR_WHITE_PRESSED else COLOR_WHITE
            val left = i * keyWidth
            canvas.drawRect(left, 0f, left + keyWidth, h, fillPaint)
            if (i > 0) canvas.drawLine(left, 0f, left, h, linePaint)
            // 全音名标注(design §12.3):每个白键「字母 + 八度号」,如 C4/D4/E4
            canvas.drawText(
                noteLabel(note),
                left + keyWidth / 2f,
                h - keyWidth * 0.15f,
                labelPaint
            )
        }
        // 黑键
        // 降级阈值(design §12.3):键宽 < 40dp 时黑键只标「#字母」不带八度,
        // 保底有可见区分标注;K60U 横屏 15 白键远超该阈值,不触发
        val blackFullLabel = keyWidth >= 40f * resources.displayMetrics.density
        for (idx in blackRects.indices) {
            fillPaint.color =
                if (blackNotes[idx] in activeNotes) COLOR_BLACK_PRESSED else COLOR_BLACK
            val r = blackRects[idx]
            canvas.drawRoundRect(r, 8f, 8f, fillPaint)
            val note = blackNotes[idx]
            val name = NOTE_NAMES[note % 12]
            val text =
                if (blackFullLabel) noteLabel(note)
                else "#${name.removeSuffix("#")}"
            canvas.drawText(
                text,
                r.centerX(),
                r.bottom - r.width() * 0.12f,
                blackLabelPaint
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                val note = noteAt(event.getX(i), event.getY(i))
                if (note >= 0) {
                    noteOn(event.getPointerId(i), note, velocityAt(event.getY(i), note))
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    val note = noteAt(event.getX(i), event.getY(i))
                    val held = pointers.get(id, -1)
                    if (note != held) {
                        if (held >= 0) noteOff(held)
                        if (note >= 0) {
                            noteOn(id, note, velocityAt(event.getY(i), note))
                        } else {
                            pointers.delete(id)
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(event.actionIndex)
                val held = pointers.get(id, -1)
                pointers.delete(id)
                if (held >= 0) noteOff(held)
            }
            MotionEvent.ACTION_CANCEL -> releaseAll()
            else -> return false
        }
        invalidate()
        return true
    }

    /** 强制释放所有音符(切换八度、失焦、断线等场景由外部调用) */
    fun releaseAll() {
        if (pointers.size() == 0 && activeNotes.isEmpty()) return
        for (i in 0 until pointers.size()) {
            val n = pointers.valueAt(i)
            if (n >= 0) noteOff(n)
        }
        pointers.clear()
        activeNotes.clear()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        releaseAll()
        super.onDetachedFromWindow()
    }

    // ---------- 几何与命中 ----------

    private fun noteAt(x: Float, y: Float): Int {
        if (x < 0f || x >= width || y < 0f || y >= height) return -1
        // 黑键在上层,先命中
        for (idx in blackRects.indices) {
            if (blackRects[idx].contains(x, y)) return blackNotes[idx]
        }
        val wi = (x / keyWidth).toInt().coerceIn(0, WHITE_KEY_COUNT - 1)
        return whiteNote(wi)
    }

    private fun noteOn(id: Int, note: Int, velocity: Int) {
        pointers.put(id, note)
        activeNotes.add(note)
        listener?.onNoteOn(note, velocity)
    }

    private fun noteOff(note: Int) {
        activeNotes.remove(note)
        listener?.onNoteOff(note)
    }

    private fun velocityAt(y: Float, note: Int): Int {
        if (fixedVelocity) return velocityFixed
        val frac = if (isBlackNote(note)) y / blackHeight else y / height
        return (40 + frac * 87).toInt().coerceIn(1, 127)
    }

    private fun isBlackNote(note: Int): Boolean {
        val semitone = (note - baseNote) % 12
        return semitone == 1 || semitone == 3 || semitone == 6 || semitone == 8 || semitone == 10
    }

    private fun whiteNote(whiteIndex: Int): Int {
        val major = intArrayOf(0, 2, 4, 5, 7, 9, 11)
        return baseNote + 12 * (whiteIndex / 7) + major[whiteIndex % 7]
    }

    companion object {
        private const val WHITE_KEY_COUNT = 15 // 两个八度 + 结尾 C
        private val BLACK_BOUNDARIES = intArrayOf(1, 2, 4, 5, 6, 8, 9, 11, 12, 13)
        private const val DEFAULT_BASE_NOTE = 48 // C3
        private const val MIN_BASE_NOTE = 12     // C0
        private const val MAX_BASE_NOTE = 84     // C6(键盘顶到 C8)
        private const val COLOR_WHITE = 0xFFF3F1EC.toInt()
        private const val COLOR_WHITE_PRESSED = 0xFF7FA8D9.toInt()
        private const val COLOR_BLACK = 0xFF17191F.toInt()
        private const val COLOR_BLACK_PRESSED = 0xFF4C8DFF.toInt()

        /** 12 半音音名表(八度约定 note/12-1,与电脑卷帘一致,design §12.3) */
        private val NOTE_NAMES = arrayOf(
            "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"
        )

        /** 全音名标签:音名字母 + 八度号,如 C4 / C#4 */
        private fun noteLabel(note: Int): String =
            NOTE_NAMES[note % 12] + (note / 12 - 1)
    }
}
