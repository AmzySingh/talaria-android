package app.talaria.ui.chat

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.talaria.attach.Pic
import app.talaria.attach.SentPictures
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** 0.0.9: the pictures of a message that are open full screen, kept by the chat and not by the row they were opened from: that changes when its task ends. */
internal class OpenPictures(val sent: SentPictures, pictures: List<Pic> = emptyList(), at: Int = 0) {
    var pictures by mutableStateOf(pictures); private set
    var at = at; internal set
    fun open(all: List<Pic>, i: Int) { at = i; pictures = all }
    fun close() { pictures = emptyList() }
}
internal val LocalOpenPictures = compositionLocalOf<OpenPictures?> { null }

@Composable
internal fun rememberOpenPictures(sent: SentPictures): OpenPictures = rememberSaveable(sent, saver = listSaver(
    { o -> listOf("${o.at}") + o.pictures.map { "${it.hash} ${it.w} ${it.h}" } },
    { l -> OpenPictures(sent, l.drop(1).map { p -> p.split(' ').let { Pic(it[0], it[1].toInt(), it[2].toInt()) } }, l[0].toInt()) })) { OpenPictures(sent) }

/** "Picture 2 of 5" for a screen reader; one alone is "Picture". */
private fun spoken(i: Int, of: Int) = if (of == 1) "Picture" else "Picture ${i + 1} of $of"

private val ONE = 220.dp
private val TILE = 96.dp
private val GAP = 6.dp
private const val TILES = 3
/** Android's touch target: a picture of any shape can be tapped. */
private val LEAST = 48.dp

/** Room for one picture in its own shape, never drawn much larger than it is. Known before it is read: nothing moves when it comes. */
internal fun roomFor(p: Pic, widest: Dp): Pair<Dp, Dp> {
    val most = minOf(ONE, widest)
    val scale = minOf(most.value / p.w, ONE.value / p.h, 1f)
    return (p.w * scale).dp.coerceIn(minOf(LEAST, most), most) to (p.h * scale).dp.coerceIn(LEAST, ONE)
}

/** Above the words of a message: its picture, or a row of up to three, the last of which says how many more there are. */
@Composable
internal fun MessagePictures(pictures: List<Pic>, open: OpenPictures, modifier: Modifier = Modifier) = BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
    if (pictures.size == 1) { val (w, h) = roomFor(pictures[0], maxWidth); Preview(pictures[0], w, h, spoken(0, 1), open) { open.open(pictures, 0) } }
    else Row(Modifier.testTag("pictures"), horizontalArrangement = Arrangement.spacedBy(GAP)) {
        val size = minOf(TILE, (this@BoxWithConstraints.maxWidth - GAP * (TILES - 1)) / TILES)
        val more = pictures.size - TILES
        pictures.take(TILES).forEachIndexed { i, p ->
            Preview(p, size, size, spoken(i, pictures.size), open, more = if (i == TILES - 1 && more > 0) more else 0) { open.open(pictures, i) }
        }
    }
}

@Composable
private fun Preview(p: Pic, width: Dp, height: Dp, said: String, open: OpenPictures, more: Int = 0, onOpen: () -> Unit) {
    val (w, h) = with(LocalDensity.current) { width.roundToPx().coerceAtLeast(1) to height.roundToPx().coerceAtLeast(1) }
    val locked = LocalLocked.current // behind the lock none is read or drawn
    var drawn by remember(p.hash, w, h) { mutableStateOf(open.sent.preview(p, w, h)) }
    LaunchedEffect(p.hash, w, h, locked) { if (drawn == null && !locked) drawn = open.sent.makePreview(p, w, h) }
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.size(width, height).clip(shape).background(T.surface3).border(1.dp, T.line, shape).clickable(role = Role.Button, onClick = onOpen).semantics { contentDescription = said }.testTag("picture"), contentAlignment = Alignment.Center) {
        if (!locked) drawn?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (more > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.67f)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            Text("+$more", color = Color.White, fontFamily = Inter, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, modifier = Modifier.testTag("pictureMore"))
        }
    }
}

/** The pictures of one message on black. Swipe for the next, pinch or tap twice to look closer. They can only be looked at: nothing here shares or saves one. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun FullScreenPictures(open: OpenPictures) {
    if (open.pictures.isEmpty() || LocalLocked.current) return
    val here = open.pictures.filter(open.sent::isHere)
    if (here.isEmpty()) { LaunchedEffect(open.pictures) { open.close() }; return }
    app.talaria.ui.common.CoversTheChat()
    Dialog(open::close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = androidx.compose.ui.platform.LocalView.current
        LaunchedEffect(view) { (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { w -> androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).apply { isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false } } }
        val pager = rememberPagerState(initialPage = open.at.coerceIn(0, here.lastIndex)) { here.size }
        LaunchedEffect(pager.currentPage) { open.at = pager.currentPage }
        Column(Modifier.fillMaxSize().background(Color.Black).semantics { testTagsAsResourceId = app.talaria.BuildConfig.ALLOW_LOCAL_HTTP }.systemBarsPadding()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).testTag("pictureFull")) {
            Row(Modifier.fillMaxWidth().heightIn(min = BAR).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconTap(open::close, "Close", Modifier.testTag("pictureClose")) { StrokeIcon(Ico.cross, Color.White, 20.dp) }
                Text(if (here.size > 1) "${pager.currentPage.coerceAtMost(here.lastIndex) + 1} of ${here.size}" else "", color = Color.White, fontFamily = Inter, fontSize = 15.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).testTag("pictureCount"))
                Spacer(Modifier.size(48.dp))
            }
            // One at a time in memory, and the next only while it is being swiped in.
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().testTag("picturePager"), beyondViewportPageCount = 0, key = { "${here.getOrNull(it)?.hash} $it" }) { i -> here.getOrNull(i)?.let { Whole(it, spoken(i, here.size), open.sent) } }
            if (LocalConfiguration.current.screenHeightDp >= 480) Spacer(Modifier.size(BAR)) // in the middle of the screen, where there is room
        }
    }
}
private val BAR = 56.dp

/** How close it is looked at, and which part of it. */
private class Closer {
    var scale by mutableFloatStateOf(1f); private set
    var offset by mutableStateOf(Offset.Zero); private set
    var room = IntSize.Zero
    /** The picture as it lies in the [room] at its first size. */
    var fits = IntSize.Zero

    /** [by] times closer around [at] (from the middle of the room), and moved by [pan]: never away from the screen. */
    fun move(by: Float, at: Offset, pan: Offset) {
        val next = (scale * by).coerceIn(1f, CLOSEST).let { if (it < 1.01f) 1f else it }; val real = next / scale
        val to = (offset - at) * real + at + pan
        fun edge(picture: Int, room: Int) = ((picture * next - room) / 2).coerceAtLeast(0f)
        val (x, y) = edge(fits.width, room.width) to edge(fits.height, room.height)
        scale = next; offset = if (next == 1f) Offset.Zero else Offset(to.x.coerceIn(-x, x), to.y.coerceIn(-y, y))
    }
    fun twice(at: Offset) = move(if (scale > 1f) 1f / scale else TWICE, at, Offset.Zero)
    fun middle() = Offset(room.width / 2f, room.height / 2f)
    companion object { const val CLOSEST = 6f; const val TWICE = 2.5f }
}

@Composable
private fun Whole(p: Pic, said: String, sent: SentPictures) = BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
    var drawn by remember(p.hash) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(p.hash) { if (drawn == null) drawn = sent.whole(p) }
    val room = IntSize(constraints.maxWidth, constraints.maxHeight)
    val closer = remember(p.hash, room) { Closer().also { c -> // the phone was turned: seen whole again
        val s = minOf(room.width.toFloat() / p.w, room.height.toFloat() / p.h); c.room = room; c.fits = IntSize((p.w * s).toInt(), (p.h * s).toInt()) } }
    Box(Modifier.fillMaxSize()
        .pointerInput(closer) { detectTapGestures(onDoubleTap = { closer.twice(it - closer.middle()) }) }
        .pointerInput(closer) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val e = awaitPointerEvent()
                    // One finger on a picture seen whole is the swipe to the next one.
                    if (closer.scale > 1f || e.changes.count { it.pressed } > 1) {
                        val centre = e.calculateCentroid(useCurrent = false)
                        if (centre != Offset.Unspecified) closer.move(e.calculateZoom(), centre - closer.middle(), e.calculatePan())
                        e.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (e.changes.any { it.pressed })
            }
        }
        .semantics { contentDescription = said; role = Role.Image }.testTag("pictureWhole"), contentAlignment = Alignment.Center) {
        drawn?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer { scaleX = closer.scale; scaleY = closer.scale; translationX = closer.offset.x; translationY = closer.offset.y }, contentScale = ContentScale.Fit) }
    }
}
