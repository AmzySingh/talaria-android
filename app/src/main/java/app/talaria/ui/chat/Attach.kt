package app.talaria.ui.chat

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import app.talaria.ui.common.PillButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.talaria.attach.Attached
import app.talaria.attach.Importer
import app.talaria.attach.Limits
import app.talaria.chat.ChatModel
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.Field
import app.talaria.ui.common.FieldDialog
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.SelectChip
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.SheetItem
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import app.talaria.attach.Chipped

class Pickers(val photos: () -> Unit, val camera: () -> Unit, val files: () -> Unit)

/** The phone's own pickers and camera app: no permission of ours is needed for any of them. */
@Composable
fun rememberPickers(onUris: (List<Uri>) -> Unit, onPhoto: (File) -> Unit, onMissing: (String) -> Unit): Pickers {
    val ctx = LocalContext.current
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Limits.PICTURES)) { if (it.isNotEmpty()) onUris(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) onUris(it) }
    var shot by rememberSaveable { mutableStateOf<String?>(null) } // the app can be closed while the camera is open
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = shot?.let { File(File(ctx.cacheDir, "camera"), it) }
        shot = null
        // Its wait ends once it is read and deleted (CameraFiles.taking), not here: a clean-up could come in between (1.11.1 r3).
        if (f != null && ok && f.length() > 0) onPhoto(f) else f?.let { app.talaria.attach.CameraFiles.done(it) }
    }
    fun tryTo(what: String, go: () -> Unit) = try { go() } catch (e: ActivityNotFoundException) { onMissing("This phone has no $what app.") }
    return Pickers(
        photos = { tryTo("photo") { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } },
        files = { tryTo("file") { files.launch(arrayOf("*/*")) } },
        camera = {
            tryTo("camera") {
                val name = java.util.UUID.randomUUID().toString() + ".jpg"
                val f = File(File(ctx.cacheDir, "camera").apply { mkdirs() }, name)
                shot = name
                app.talaria.attach.CameraFiles.waiting(ctx.cacheDir, name) // the start's clean-up leaves it until answered (1.11.1 r2)
                camera.launch(FileProvider.getUriForFile(ctx, ctx.packageName + ".camera", f))
            }
        },
    )
}

@Composable
fun AttachSheet(onDismiss: () -> Unit, onPhotos: () -> Unit, onCamera: () -> Unit, onFiles: () -> Unit, onSaved: () -> Unit) =
    Sheet(onDismiss = onDismiss, padding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 26.dp), scrolls = true) {
        SheetItem("Photos", icon = Ico.image, onClick = onPhotos)
        SheetItem("Camera", icon = Ico.camera, onClick = onCamera)
        SheetItem("File (PDF, document or text)", icon = Ico.file, onClick = onFiles)
        SheetItem("From Saved", icon = Ico.playbook, onClick = onSaved) // 1.12.1 (KEEP-6)
    }

/**
 * WRITE-13: what is pasted into the box, or put there by the keyboard. Words go in as ever, and with words nothing else does. A picture is attached to the
 * message, as one from + is; the words stay. [answer]: the box is drawn as a question's. Nothing is taken from the clipboard but on the owner's Paste.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun Modifier.takesPictures(model: ChatModel, answer: Boolean, say: (String) -> Unit): Modifier = contentReceiver { content ->
    val letGo = lent(content); val clip = content.clipEntry.clipData; val items = List(clip.itemCount) { clip.getItemAt(it) }
    val words = items.firstOrNull { !it.text.isNullOrEmpty() }; val uris = items.mapNotNull { it.uri }; val no = model.noPicture()
    when {
        no == "" || content.source == TransferableContent.Source.DragAndDrop -> null.also { letGo() } // locked; nothing is dropped into it ([takesNoDrops])
        words != null -> { letGo(); content.consume { it !== words } }
        uris.isEmpty() -> null.also { letGo() }
        answer || no != null -> null.also { letGo(); say(no ?: "A picture can't go with an answer.") }
        else -> null.also { model.attachPasted(uris, letGo) }
    }
}

/** What gives back the keyboard's permission to read what it put in. Compose has asked for it and leaves it in the extras; nobody gives it back before it is forgotten. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Suppress("DEPRECATION") // the typed one is Android 13's
private fun lent(content: TransferableContent): () -> Unit {
    val by = runCatching { content.platformTransferableContent?.extras?.getParcelable<android.view.inputmethod.InputContentInfo>("EXTRA_INPUT_CONTENT_INFO") }.getOrNull() ?: return {}
    return { runCatching { by.releasePermission() } }
}

/** What will go with the message, each with a way to take it off again. Above the box, before anything is sent. [onPages]: a PDF was tapped ([PagesSheet]). */
@Composable
fun AttachBar(model: ChatModel, busy: Boolean = false, onPages: (key: String) -> Unit) {
    val chips = remember(model.files) { Chipped.of(model.files) }
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("attachBar"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            chips.forEach { c -> androidx.compose.runtime.key(c.key) { Chip(model, c) { onPages(c.key) } } }
            if (model.attaching > 0) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Spinner(T.gold, 18.dp) }
                IconTap(onClick = { model.stopAttaching() }, label = "Stop reading it", saysName = false, modifier = Modifier.testTag("attachStop")) { StrokeIcon(Ico.cross, T.text2, 14.dp) }
            }
        }
        if (busy) Text("Attachments can be sent when this task finishes.", color = T.text2, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp).testTag("attachWaits"))
        val documents = model.files.filter { it.words || it.left != null }
        // Never so tall that the box itself has no room left; it scrolls.
        if (documents.isNotEmpty()) Column(Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState()).padding(horizontal = 4.dp).testTag("attachWords")) {
            if (documents.any { it.words }) Text("Only the words of a document go, not its pictures and charts.", color = T.text3, fontFamily = Inter, fontSize = 12.sp)
            // The pages of one PDF have the same said of them: once, for as long as one of them is there.
            documents.distinctBy { it.file ?: if (it.kind == Attached.Kind.Picture) it.name.substringBeforeLast(", page ") to it.left else it.id }.forEach { a ->
                a.left?.let { Text("${Chipped(listOf(a)).name}: $it", color = T.text2, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) }
                if (model.canBePictures(a)) PillButton("Send ${a.name} as pictures", { model.asPictures(a) }, height = 48.dp, fontSize = 13f, enabled = model.attaching == 0, modifier = Modifier.padding(top = 4.dp).testTag("asPictures"))
            }
        }
        if (model.files.any { it.kind == Attached.Kind.Picture }) Text(
            "Not every model can see pictures. It can take a while.",
            color = T.text3, fontFamily = Inter, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp).testTag("attachNote"),
        )
    }
}

@Composable
private fun Chip(model: ChatModel, c: Chipped, onLook: () -> Unit) {
    val a = c.first
    Row(
        Modifier.heightIn(min = 56.dp).widthIn(max = 240.dp).clip(T.row).background(T.surface).border(1.dp, T.line, T.row)
            .then(if (c.isPdf) Modifier.clickable(role = Role.Button, onClickLabel = "See its pages", onClick = onLook) else Modifier).padding(start = 6.dp).testTag("attached"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (a.kind == Attached.Kind.Picture) {
            val thumb by thumbOf(model, a, 120)
            // A page is mostly white: without an edge it would run into a light chip.
            Box(Modifier.size(44.dp).clip(T.small).background(T.surface3)) { thumb?.let { Image(it, null, Modifier.size(44.dp), contentScale = ContentScale.Crop) }; if (c.isPdf) Box(Modifier.size(44.dp).border(1.dp, T.lineTap, T.small)) }
        }
        Column(Modifier.weight(1f, fill = false)) {
            Text(c.name, color = T.text, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when { c.isPdf -> c.which; a.kind == Attached.Kind.Picture -> "Goes as a picture"; else -> "${if (a.words) "Words only" else "Text"}, ${if (a.bytes < 1000) "${a.bytes} bytes" else "${a.bytes / 1000} kB"}" },
                color = T.text3, fontFamily = Inter, fontSize = 12.sp, maxLines = if (c.isPdf) 3 else 1, overflow = TextOverflow.Ellipsis) // which pages: never cut in large text
        }
        IconTap(onClick = { model.detach(c.items) }, label = "Remove ${c.name}") { StrokeIcon(Ico.cross, T.text2, 14.dp) }
    }
}

/** 0.0.10: the pages of a PDF ([Chipped.key]) that go with the message, each with a way to take it off. The last one gone, also with its message, it closes. */
@Composable
internal fun PagesSheet(model: ChatModel, key: String, onDismiss: () -> Unit) {
    val pdf = remember(model.files) { Chipped.of(model.files) }.firstOrNull { it.key == key }
    if (pdf != null) PagesSheet(model, pdf, onDismiss) else LaunchedEffect(key) { onDismiss() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PagesSheet(model: ChatModel, c: Chipped, onDismiss: () -> Unit) = Sheet(onDismiss = onDismiss, padding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 26.dp), scrolls = true) {
    Text(c.name, color = T.text, fontFamily = Inter, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
    Text(c.going, color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.padding(bottom = 12.dp).testTag("pagesGoing"))
    val measurer = rememberTextMeasurer(); val density = LocalDensity.current; val said = TextStyle(fontFamily = Inter, fontSize = 13.sp)
    // Each as wide as the longest of their names and its cross need, or more: three beside each other on a phone, fewer in large text.
    val need = remember(c, density) { with(density) { c.items.maxOf { measurer.measure("Page ${it.page}", said).size.width }.toDp() } + 48.dp + 6.dp }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("pdfSheet")) {
        val wide = maxWidth; val across = ((wide + 12.dp) / (maxOf(need, 100.dp) + 12.dp)).toInt().coerceAtLeast(1)
        val each = minOf((wide - 12.dp * (across - 1)) / across - 0.5.dp, maxOf(need, 160.dp)) // half a dp less: rounded up, the last of a row would fall to the next
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            c.items.forEach { a ->
                androidx.compose.runtime.key(a.id) {
                    Column(Modifier.width(each).testTag("pdfPage-${a.page}")) {
                        val picture by thumbOf(model, a, 360)
                        Box(Modifier.fillMaxWidth().aspectRatio(0.72f).clip(T.small).background(T.surface3).border(1.dp, T.lineTap, T.small)) { picture?.let { Image(it, null, Modifier.fillMaxSize().padding(1.dp), contentScale = ContentScale.Fit) } }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Page ${a.page}", color = T.text2, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f).padding(start = 6.dp))
                            IconTap(onClick = { model.detach(a) }, label = "Remove page ${a.page}") { StrokeIcon(Ico.cross, T.text2, 14.dp) }
                        }
                    }
                }
            }
        }
    }
}

@android.annotation.SuppressLint("ProduceStateDoesNotAssignValue") // it does: lint doesn't see through withContext
@Composable
private fun thumbOf(model: ChatModel, a: Attached, side: Int) = produceState<ImageBitmap?>(null, a.id) { value = withContext(Dispatchers.IO) { thumb(model, a, side) } }

/** Our own JPEG, read small: its shorter side about [side] pixels or more. */
private fun thumb(model: ChatModel, a: Attached, side: Int): ImageBitmap? = runCatching {
    val b = model.picture(a) ?: return null
    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
    o.inJustDecodeBounds = false; o.inSampleSize = maxOf(1, minOf(o.outWidth, o.outHeight) / side)
    android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)?.asImageBitmap()
}.getOrNull()

/**
 * A file with more in it than goes along by itself: never cut in silence. 0.0.10: one tap chooses; any other pages are typed under "Other pages…".
 */
@Composable
fun PdfPages(importer: Importer) {
    if (LocalLocked.current) return
    val ask = importer.ask ?: return
    var words by rememberSaveable(ask) { mutableStateOf(ask.asWords) }
    val choices = remember(ask, words) { ask.choices(words) }
    /** Which of [choices]; [OTHER]: what is typed. Asked again for pages that aren't one of them: those, typed. */
    var chosen by rememberSaveable(ask) { mutableStateOf(choices.indexOf(ask.from..ask.to)) }
    var from by rememberSaveable(ask) { mutableStateOf("${ask.from}") }
    var to by rememberSaveable(ask) { mutableStateOf("${ask.to}") }
    var typed by rememberSaveable(ask) { mutableStateOf(chosen == OTHER) }
    val many = ask.piece.many; val first = many.replaceFirstChar { it.uppercase() }
    val pick = choices.getOrNull(chosen)
    val a = if (pick != null) pick.first else from.trim().toIntOrNull(); val b = if (pick != null) pick.last else to.trim().toIntOrNull()
    val wrong = when {
        a == null || b == null || a < 1 || b > ask.pages || a > b -> "$first from 1 to ${ask.pages}."
        !words && b - a + 1 > Limits.PDF_PAGES -> "At most ${Limits.PDF_PAGES} pages at a time."
        else -> null
    }
    /** As words or as pictures: the first choice of that one, or what was typed, no more of it than goes. */
    fun go(asWords: Boolean) {
        if (words == asWords) return
        words = asWords
        if (chosen != OTHER) chosen = 0 else if (!asWords && a != null && b != null && b - a >= Limits.PDF_PAGES) to = "${a + Limits.PDF_PAGES - 1}"
    }
    // A dialog, not a sheet: Back while a sheet slides up can hide it without an answer, and then nothing could be sent.
    FieldDialog("Which $many?", { importer.answer(null) }, Modifier.testTag("pdfPages"), tapOutside = false) {
        val about = ask.about?.let { (if (it.startsWith("with ")) " " else ", ") + it }.orEmpty()
        val how = if (!words) "Each goes as a picture, ${Limits.PDF_PAGES} at most." else "Only the words go, not pictures and charts." + if (ask.fits in 2 until ask.pages) " $first 1 to ${ask.fits} fit." else ""
        Text("“${ask.name}” has ${ask.pages} $many$about. $how", color = T.text2, fontFamily = Inter, fontSize = 15.sp)
        if (ask.words && ask.pictures) ButtonRow(Modifier.selectableGroup()) {
            SelectChip("As words", words, { go(true) }, Modifier.testTag("pdfWords"), height = 48.dp)
            SelectChip("As pictures", !words, { go(false) }, Modifier.testTag("pdfPictures"), height = 48.dp)
        }
        if (ask.pages > 1) ButtonRow(Modifier.selectableGroup()) {
            choices.forEachIndexed { i, r ->
                SelectChip(if (r.first == r.last) "${ask.piece.one.replaceFirstChar { it.uppercase() }} ${r.first}" else "${r.first} to ${r.last}", chosen == i, { chosen = i }, Modifier.testTag("pdfChoice-$i"), height = 48.dp)
            }
            SelectChip("Other $many…", chosen == OTHER, { if (!typed) { from = "$a"; to = "$b"; typed = true }; chosen = OTHER }, Modifier.testTag("pdfOther"), height = 48.dp)
        }
        if (pick == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("From", from, { from = it }, keyboard = KeyboardType.Number, modifier = Modifier.weight(1f).testTag("pdfFrom"))
            Field("To", to, { to = it }, keyboard = KeyboardType.Number, modifier = Modifier.weight(1f).testTag("pdfTo"))
        }
        (wrong ?: ask.wrong)?.let { app.talaria.ui.common.Warning(it) }
        ButtonRow {
            PillButton("Attach", { if (wrong == null) importer.answer(a!!..b!!, words) }, filled = true, fill = T.gold, height = 44.dp, enabled = wrong == null, modifier = Modifier.testTag("pdfAttach"))
            PillButton("Cancel", { importer.answer(null) }, height = 44.dp)
        }
    }
}
private const val OTHER = -1
