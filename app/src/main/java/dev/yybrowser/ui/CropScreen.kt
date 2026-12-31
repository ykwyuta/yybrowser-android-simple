package dev.yybrowser.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size as GeoSize
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.yybrowser.images.Area
import dev.yybrowser.images.Crop
import dev.yybrowser.images.Frame
import dev.yybrowser.images.Picture
import dev.yybrowser.images.Saved
import dev.yybrowser.images.saveShared
import dev.yybrowser.web.Browser
import java.nio.ByteBuffer
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** そのまま端末に保存した画像から、トリミングするものを選ぶ画面。 */
@Composable
fun SavedScreen(browser: Browser, back: () -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val saved by produceState<List<Saved>?>(null, version) { value = withContext(Dispatchers.IO) { runCatching { Saved.list(context) }.getOrDefault(emptyList()) } }
    var editing by remember { mutableStateOf<Saved?>(null) }
    val scroll = remember { LazyGridState() }
    editing?.let { item ->
        CropScreen(browser, { item.read(context) }, { editing = null }, {
            saveShared(browser.app, image = true, it.name, it.mime, item.dir) { out -> out.write(it.bytes) }
        }) { version++ }
        return
    }
    LaunchedEffect(version) { if (version > 0) scroll.scrollToItem(0) }
    Page("トリミングする画像を選ぶ", back) {
        val all = saved
        if (all == null) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        else if (all.isEmpty()) Text("まだありません。ページの画像を長押しして、ギャラリーに保存したものが、ここに並びます。", Modifier.padding(20.dp))
        else LazyVerticalGrid(
            GridCells.Adaptive(110.dp), Modifier.fillMaxSize(), scroll,
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(all, { it.uri.toString() }) { item ->
                val image by produceState<ImageBitmap?>(null, item.uri) {
                    value = withContext(Dispatchers.IO) { runCatching { context.contentResolver.loadThumbnail(item.uri, Size(400, 400), null).asImageBitmap() }.getOrNull() }
                }
                Box(Modifier.aspectRatio(1f).background(Color.Gray).clickable(onClickLabel = "トリミング") { editing = item }) {
                    image?.let { Image(it, item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        ?: Text(item.name, Modifier.padding(8.dp), Color.White, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** 編集する画像。[preview] は画面に出すために縮めたもの、[width]・[height] は元の大きさ。 */
private class Source(val picture: Picture, val preview: ImageBitmap, val width: Int, val height: Int, val animated: Boolean)

/** 選べる縦横比（幅÷高さ） */
private val RATIOS = listOf("1:1" to 1f, "4:3" to 4f / 3, "3:4" to 3f / 4, "16:9" to 16f / 9, "9:16" to 9f / 16)

/** 切り取る枠の形。[ratio] が null なら自由な形 */
private data class Shape(val label: String, val ratio: Float?)

/**
 * 画像を切り取る画面。「自由」では枠をつまんで動かす。縦横比を決めると、枠は動かさずに画像のほうを
 * 動かして拡大縮小し、枠からはみ出た所を捨てる。元の画像は変えず、切り取ったものを [save] で別の画像として保存する。
 * [read] と [save] は、画面とは別のスレッドで呼ぶ。
 */
@Composable
fun CropScreen(browser: Browser, read: () -> Picture, back: () -> Unit, save: (Picture) -> Unit, onSaved: () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var shape by remember { mutableStateOf(Shape("自由", null)) }
    var frame by remember { mutableStateOf<Frame?>(null) }
    var asking by remember { mutableStateOf(false) }
    val editing by produceState<Source?>(null) {
        try {
            value = withContext(Dispatchers.IO) { open(read()) }.also { frame = Frame.largest(it.width.toFloat(), it.height.toFloat(), null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "開けません"
        } catch (e: OutOfMemoryError) {
            error = "画像が大きすぎて開けません"
        }
    }
    // 保存している間に戻ると、済んだかどうか分からなくなる
    val leave = { if (!busy) back() }
    BackHandler(onBack = leave)
    val e = editing
    val f = frame
    val area = if (e == null || f == null) null else f.pixels(e.width, e.height, shape.ratio)
    Page("トリミング", leave, {
        Button({
            busy = true
            browser.scope.launch {
                try {
                    withContext(Dispatchers.IO) { save(Crop.cut(e!!.picture.name, e.picture.mime, e.picture.bytes, area!!)) }
                    browser.notice("別の画像として保存しました")
                    onSaved()
                    back()
                } catch (x: CancellationException) {
                    throw x
                } catch (x: Exception) {
                    browser.notice("保存できません: ${x.message}")
                } catch (x: OutOfMemoryError) {
                    browser.notice("保存できません: 画像が大きすぎます")
                } finally {
                    busy = false
                }
            }
        }, Modifier.padding(end = 8.dp), enabled = !busy && area != null && area != Area(0, 0, e!!.width, e.height)) { Text(if (busy) "保存中…" else "別の画像として保存") }
    }) {
        if (e == null || f == null || area == null) Box(Modifier.fillMaxSize(), Alignment.Center) { error?.let { Text(it, Modifier.padding(20.dp)) } ?: CircularProgressIndicator() }
        else Column(Modifier.fillMaxSize()) {
            val (w, h) = e.width.toFloat() to e.height.toFloat()
            fun choose(s: Shape) {
                shape = s
                // 「自由」にしたときは、今の枠から続ける
                if (s.ratio != null) frame = Frame.largest(w, h, s.ratio)
            }
            val canvas = Modifier.fillMaxWidth().weight(1f)
            if (shape.ratio == null) Cropper(e, f, !busy, canvas) { frame = it } else {
                Positioner(e, f, !busy, canvas) { change -> frame = change(frame ?: f) }
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    val most = Frame.largest(w, h, f.width / f.height).width
                    val zoom = (most / f.width).coerceIn(1f, Frame.MAX_ZOOM)
                    Text("拡大 %.1f 倍".format(zoom), Modifier.width(88.dp), style = MaterialTheme.typography.bodySmall)
                    Slider(zoom, { to -> frame = f.zoom(to / zoom, (f.left + f.right) / 2, (f.top + f.bottom) / 2, w, h) }, Modifier.weight(1f), !busy, 1f..Frame.MAX_ZOOM)
                }
            }
            Text(
                if (shape.ratio == null) "枠の角・辺・中をつまんで動かします" else "画像を動かして位置を、2 本の指かつまみで大きさを決めます",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
            if (e.animated) Text("動く画像です。最初の 1 コマだけを保存します。", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            Text("${area.width}×${area.height}（元は ${e.width}×${e.height}）", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
                val shapes = listOf(Shape("自由", null)) + RATIOS.map { (label, r) -> Shape(label, r) } + Shape("元の比率", w / h)
                for (s in shapes) FilterChip(shape == s, { choose(s) }, { Text(s.label) }, enabled = !busy)
                val own = shape !in shapes
                FilterChip(own, { asking = true }, { Text(if (own) shape.label else "比率を入力") }, enabled = !busy)
            }
            if (asking) RatioDialog({ asking = false }) { asking = false; choose(it) }
        }
    }
}

@Composable
private fun RatioDialog(close: () -> Unit, done: (Shape) -> Unit) {
    var width by remember { mutableStateOf("") }
    var height by remember { mutableStateOf("") }
    val ratio = Crop.ratio(width, height)
    Dialog("縦横比", close, "決める", { done(Shape("$width:$height", ratio)) }, enabled = ratio != null) {
        Text("比でも、ピクセル数（1080 と 1350 など）でもかまいません。画像の大きさは変えず、縦横比だけに使います。", Modifier.padding(bottom = 8.dp))
        Field(width, { width = it.trim() }, "幅", keyboard = KeyboardType.Decimal)
        Field(height, { height = it.trim() }, "高さ", keyboard = KeyboardType.Decimal)
        if (ratio == null && width.isNotEmpty() && height.isNotEmpty()) Text("1:20 から 20:1 までの数字を入れてください", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

private fun open(p: Picture): Source {
    var (width, height) = 0 to 0
    var animated = false
    val bitmap: Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(p.bytes))) { d, info, _ ->
        width = info.size.width
        height = info.size.height
        animated = info.isAnimated
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val scale = 2048f / maxOf(width, height)
        if (scale < 1) d.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
    }
    return Source(p, bitmap.asImageBitmap(), width, height, animated)
}

/** 画像の上に枠を重ね、角・辺・中をつまんで動かせるようにする。 */
@Composable
private fun Cropper(e: Source, frame: Frame, enabled: Boolean, modifier: Modifier, onChange: (Frame) -> Unit) = BoxWithConstraints(modifier, Alignment.Center) {
    val density = LocalDensity.current
    val margin = with(density) { 24.dp.toPx() }
    val reach = with(density) { 28.dp.toPx() }
    val (boxW, boxH) = constraints.maxWidth.toFloat() to constraints.maxHeight.toFloat()
    // 端の枠もつまめるよう、周りを空ける。左右は「戻る」の操作と重ならないよう、広めにする
    val side = with(density) { 36.dp.toPx() }
    val scale = min((boxW - 2 * side) / e.width, (boxH - 2 * margin) / e.height).coerceAtLeast(1e-4f)
    val origin = Offset((boxW - e.width * scale) / 2, (boxH - e.height * scale) / 2)
    val current by rememberUpdatedState(frame)
    val change by rememberUpdatedState(onChange)
    Canvas(
        // 「戻る」の操作を止められるのは、合わせて 200dp の高さまで。つまむ所だけにする
        listOf(frame.top, (frame.top + frame.bottom) / 2, frame.bottom).fold(Modifier.fillMaxSize()) { m, y ->
            m.systemGestureExclusion { Rect(0f, origin.y + y * scale - reach, boxW, origin.y + y * scale + reach) }
        }.then(
            if (!enabled) Modifier else Modifier.pointerInput(scale, origin) {
                var start = current
                var grip: Pair<Int, Int>? = null
                var moved = Offset.Zero
                detectDragGestures(
                    onDragStart = { at ->
                        start = current
                        moved = Offset.Zero
                        val x = Frame.side(at.x, origin.x + start.left * scale, origin.x + start.right * scale, reach)
                        val y = Frame.side(at.y, origin.y + start.top * scale, origin.y + start.bottom * scale, reach)
                        grip = if (x == null || y == null) null else x to y
                    },
                ) { event, by ->
                    val (x, y) = grip ?: return@detectDragGestures
                    event.consume()
                    // 端で止まった後に戻しても指とずれないよう、つまんだときの枠から計算する
                    moved += by
                    change(start.drag(x, y, moved.x / scale, moved.y / scale, e.width.toFloat(), e.height.toFloat(), reach / scale))
                }
            },
        ),
    ) {
        drawPicture(e, origin, scale)
        drawFrame(origin + Offset(frame.left, frame.top) * scale, GeoSize(frame.width * scale, frame.height * scale), handles = true)
    }
}

/** 枠を固定し、画像を動かして拡大縮小する。画像はいつも枠を覆う。 */
@Composable
private fun Positioner(e: Source, frame: Frame, enabled: Boolean, modifier: Modifier, change: ((Frame) -> Frame) -> Unit) = BoxWithConstraints(modifier.clipToBounds(), Alignment.Center) {
    val margin = with(LocalDensity.current) { 24.dp.toPx() }
    val (boxW, boxH) = constraints.maxWidth.toFloat() to constraints.maxHeight.toFloat()
    val ratio = frame.width / frame.height
    val shownW = min(boxW - 2 * margin, (boxH - 2 * margin) * ratio).coerceAtLeast(1f)
    val shown = GeoSize(shownW, shownW / ratio)
    val corner = Offset((boxW - shown.width) / 2, (boxH - shown.height) / 2)
    val update by rememberUpdatedState(change)
    val place by rememberUpdatedState(corner to shownW)
    Canvas(
        Modifier.fillMaxSize().then(
            if (!enabled) Modifier else Modifier.pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    update { f ->
                        val (from, width) = place
                        val scale = width / f.width
                        val (w, h) = e.width.toFloat() to e.height.toFloat()
                        val at = (centroid - from) / scale
                        f.at(f.left - pan.x / scale, f.top - pan.y / scale, w, h).let { it.zoom(zoom, it.left + at.x, it.top + at.y, w, h) }
                    }
                }
            },
        ),
    ) {
        val scale = shown.width / frame.width
        drawPicture(e, corner - Offset(frame.left, frame.top) * scale, scale)
        drawFrame(corner, shown, handles = false)
    }
}

private fun DrawScope.drawPicture(e: Source, origin: Offset, scale: Float) = withTransform({
    translate(origin.x, origin.y)
    scale(e.width * scale / e.preview.width, e.height * scale / e.preview.height, Offset.Zero)
}) { drawImage(e.preview) }

/** 枠の外を暗くし、枠と目安の線を引く。 */
private fun DrawScope.drawFrame(corner: Offset, rect: GeoSize, handles: Boolean) {
    val (l, t) = corner
    val (r, b) = l + rect.width to t + rect.height
    clipRect(l, t, r, b, ClipOp.Difference) { drawRect(Color.Black.copy(alpha = 0.6f)) }
    val thin = 1.dp.toPx()
    for (i in 1..2) {
        val (x, y) = l + (r - l) * i / 3 to t + (b - t) * i / 3
        drawLine(Color.White.copy(alpha = 0.5f), Offset(x, t), Offset(x, b), thin)
        drawLine(Color.White.copy(alpha = 0.5f), Offset(l, y), Offset(r, y), thin)
    }
    // 明るい画像の上でも見えるよう、黒で縁取る
    drawRect(Color.Black, Offset(l, t), rect, style = Stroke(4.dp.toPx()))
    drawRect(Color.White, Offset(l, t), rect, style = Stroke(2.dp.toPx()))
    if (!handles) return
    val arm = min(18.dp.toPx(), min(r - l, b - t) / 3)
    for ((width, color) in listOf(7.dp to Color.Black, 5.dp to Color.White)) {
        for ((x, dx) in listOf(l to arm, r to -arm)) for ((y, dy) in listOf(t to arm, b to -arm)) {
            drawLine(color, Offset(x, y), Offset(x + dx, y), width.toPx(), StrokeCap.Square)
            drawLine(color, Offset(x, y), Offset(x, y + dy), width.toPx(), StrokeCap.Square)
        }
    }
}
