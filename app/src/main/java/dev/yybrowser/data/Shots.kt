package dev.yybrowser.data

import kotlin.math.abs
import kotlinx.serialization.Serializable

/** 自動スクリーンショットで、撮り直すまでに要る変化（文字や画像のある所のうち、新しく見えた割合） */
enum class ShotChange(val label: String, val part: Float) {
    SMALL("小さな変化でも撮る（1 割）", 0.1f),
    MEDIUM("ふつう（3 割）", 0.3f),
    LARGE("大きく変わったときだけ（6 割）", 0.6f),
}

/** 自動スクリーンショットの決まり。最後に使ったものを次の初期値にする */
@Serializable
data class ShotRule(
    /** 上限の枚数 */
    val limit: Int = 50,
    /** この秒数の間、ページが変わらないか、元のドメインに戻らなければ終える */
    val seconds: Int = 60,
    val change: ShotChange = ShotChange.MEDIUM,
) {
    companion object {
        val LIMITS = 1..500
        val SECONDS = 5..3600
    }
}

/**
 * 自動スクリーンショットの判断。画面を粗く見たもの（[Cells]）を一定の間隔で [step] に渡すと、撮るか終えるかを返す。
 *
 * 読み込みやスクロールの途中を撮らないよう、変わった後に画面が落ち着くのを待つ。動画のように
 * 落ち着かないページでは、[PATIENCE] だけ待って撮る。
 */
class ShotWatch(private val rule: ShotRule, start: Long) {
    enum class Next { WAIT, TAKE, IDLE, GONE }

    private var shot: Cells? = null
    private var before: Cells? = null
    private var changedAt: Long? = null
    /** 最後に撮ったか、ドメインを出入りした時刻 */
    private var since = start
    var away = false
        private set

    /** 終えるまでの残りの秒数 */
    fun left(now: Long) = ((since + rule.seconds * 1000L - now).coerceAtLeast(0) + 999) / 1000

    /** [cells] は、別のドメインにいるか、ページが見えていなければ null */
    fun step(now: Long, cells: Cells?, loading: Boolean): Next {
        val late = now - since >= rule.seconds * 1000L
        if (away != (cells == null)) {
            // 戻ったときに時間を過ぎていれば、もう撮らない
            if (away && late) return Next.GONE
            away = cells == null
            since = now
            before = null
            changedAt = null
            if (cells == null) return Next.WAIT
        } else if (late) return if (away) Next.GONE else Next.IDLE
        if (cells == null) return Next.WAIT
        val calm = before?.let { cells.changed(it) <= STILL } == true && !loading
        before = cells
        if (cells.blank || cells.fresh(shot) < rule.change.part) {
            changedAt = null
            return Next.WAIT
        }
        val waited = now - (changedAt ?: now.also { changedAt = it })
        if (!calm && waited < PATIENCE) return Next.WAIT
        shot = cells
        changedAt = null
        since = now
        return Next.TAKE
    }

    companion object {
        /** これより小さな動きは、落ち着いているとみなす */
        private const val STILL = 0.02f
        const val PATIENCE = 4000L
    }
}

/** 粗く写した画面。[pixels] は幅 [WIDTH] の画素（0xRRGGBB）を左上から並べたもの */
class Cells(private val pixels: IntArray) {
    private val height = pixels.size / WIDTH
    private val rows = height / EDGE

    /** 読み込む前などの、1 色だけの画面 */
    val blank by lazy { val first = mean(0, 0); each { x, y -> !differs(mean(x, y * EDGE), first) }.all { it } }

    /** 横に [BLOCKS] 個に分けた明るさを、画素の行ごとに並べたもの。縦のずれを探すのに使う */
    private val profile by lazy {
        val wide = WIDTH / BLOCKS
        IntArray(height * BLOCKS) { i ->
            (0 until wide).sumOf { x -> pixels[i / BLOCKS * WIDTH + i % BLOCKS * wide + x].let { (it shr 16 and 255) + (it shr 8 and 255) + (it and 255) } } / wide / 3
        }
    }

    /** 背景の色。最も多いますの色を、少しの濃淡をまとめて選ぶ */
    private val ground by lazy { each { x, y -> mean(x, y * EDGE) }.groupBy { it and 0xF0F0F0 }.maxByOrNull { it.value.size }?.value?.first() ?: 0 }

    /** [before] の同じ場所から変わった割合 */
    fun changed(before: Cells?): Float = if (before == null) 1f else compare(before, 0).second

    /** 新しく見えた割合。スクロールで動いただけの所は、変わったと数えない */
    fun fresh(before: Cells?): Float {
        val plain = changed(before)
        if (before == null || plain == 0f) return plain
        return shiftsFrom(before).minOfOrNull { shift ->
            val (new, different) = compare(before, shift)
            // 重なる所が合わなければ、スクロールではなく別の中身
            if (different <= MISMATCH) new + (1 - new) * different else plain
        }?.coerceAtMost(plain) ?: plain
    }

    /**
     * [shift] 行だけ下にあったものと比べた、前に見えていなかった割合と、重なる所のうち変わった割合。
     * 余白の多い文章でも分かるよう、変わった割合は、どちらかに文字や画像のあるますを全体として数える。
     */
    private fun compare(before: Cells, shift: Int): Pair<Float, Float> {
        var (new, different, filled) = Triple(0, 0, 0)
        each { x, y ->
            val top = y * EDGE + shift
            if (top < 0 || top + EDGE > before.height) new++ else {
                val now = mean(x, y * EDGE)
                val old = before.mean(x, top)
                if (differs(now, old)) different++
                if (differs(now, old) || differs(now, ground) || differs(old, before.ground)) filled++
            }
        }
        val all = rows * COLUMNS
        // ほとんど何もないページの小さな動きを、大きな変化としない
        return new.toFloat() / all.coerceAtLeast(1) to different / maxOf(filled.toFloat(), (all - new) / 4f, 1f)
    }

    /** 重なる所の明るさが近くなる、縦のずれ。似た行が続くページでは違う位置でも近くなるので、いくつか挙げる */
    private fun shiftsFrom(before: Cells): List<Int> {
        val shifts = height / 4 - height..before.height - height / 4
        val far = shifts.map { shift ->
            val from = maxOf(0, -shift)
            val to = minOf(height, before.height - shift)
            var sum = 0
            for (i in from * BLOCKS until to * BLOCKS) sum += abs(profile[i] - before.profile[i + shift * BLOCKS])
            sum.toFloat() / (to - from).coerceAtLeast(1)
        }
        return far.indices.filter { far[it] <= (far.getOrNull(it - 1) ?: far[it]) && far[it] <= (far.getOrNull(it + 1) ?: far[it]) }
            .sortedBy { far[it] }.take(TRIES).map { shifts.first + it }
    }

    private fun <T> each(cell: (x: Int, y: Int) -> T) = List(rows * COLUMNS) { cell(it % COLUMNS, it / COLUMNS) }

    /** 左から [x] 番目、上の画素が [top] 行目のますの、平均の色 */
    private fun mean(x: Int, top: Int): Int {
        var (r, g, b) = Triple(0, 0, 0)
        for (dy in 0 until EDGE) for (dx in 0 until EDGE) {
            val p = pixels[(top + dy) * WIDTH + x * EDGE + dx]
            r += p shr 16 and 255
            g += p shr 8 and 255
            b += p and 255
        }
        val n = EDGE * EDGE
        return (r / n shl 16) or (g / n shl 8) or b / n
    }

    private fun differs(a: Int, b: Int) = abs((a shr 16 and 255) - (b shr 16 and 255)) >= 16 || abs((a shr 8 and 255) - (b shr 8 and 255)) >= 16 || abs((a and 255) - (b and 255)) >= 16

    companion object {
        private const val COLUMNS = 32
        private const val BLOCKS = 8
        private const val TRIES = 8
        private const val MISMATCH = 0.15f
        /** ます 1 つの一辺（画素） */
        const val EDGE = 8
        const val WIDTH = COLUMNS * EDGE
    }
}
