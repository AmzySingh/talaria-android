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

/** What will go with the message, each with a way to take it off again. Above the box, before anything is sent. */
@Composable
fun AttachBar(model: ChatModel, busy: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("attachBar"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            model.files.forEach { a -> androidx.compose.runtime.key(a.id) { Chip(model, a) } }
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
            documents.distinctBy { if (it.kind == Attached.Kind.Picture) it.name.substringBeforeLast(", page ") to it.left else it.id }.forEach { a ->
                a.left?.let { Text("${a.name}: $it", color = T.text2, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) }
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
private fun Chip(model: ChatModel, a: Attached) {
    Row(
        Modifier.heightIn(min = 56.dp).widthIn(max = 240.dp).clip(T.row).background(T.surface).border(1.dp, T.line, T.row).padding(start = 6.dp).testTag("attached"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (a.kind == Attached.Kind.Picture) {
            @android.annotation.SuppressLint("ProduceStateDoesNotAssignValue") // it does: lint doesn't see through withContext
            val thumb by produceState<ImageBitmap?>(null, a.id) { value = withContext(Dispatchers.IO) { thumb(model, a) } }
            Box(Modifier.size(44.dp).clip(T.small).background(T.surface3)) { thumb?.let { Image(it, null, Modifier.size(44.dp), contentScale = ContentScale.Crop) } }
        }
        Column(Modifier.weight(1f, fill = false)) {
            Text(a.name, color = T.text, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (a.kind == Attached.Kind.Picture) "Goes as a picture" else "${if (a.words) "Words only" else "Text"}, ${if (a.bytes < 1000) "${a.bytes} bytes" else "${a.bytes / 1000} kB"}", color = T.text3, fontFamily = Inter, fontSize = 12.sp, maxLines = 1)
        }
        IconTap(onClick = { model.detach(a) }, label = "Remove ${a.name}") { StrokeIcon(Ico.cross, T.text2, 14.dp) }
    }
}

/** Our own JPEG, read small. */
private fun thumb(model: ChatModel, a: Attached): ImageBitmap? = runCatching {
    val b = model.picture(a) ?: return null
    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
    o.inJustDecodeBounds = false; o.inSampleSize = maxOf(1, minOf(o.outWidth, o.outHeight) / 120)
    android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)?.asImageBitmap()
}.getOrNull()

/** A file with more in it than goes along by itself: never cut in silence. */
@Composable
fun PdfPages(importer: Importer) {
    if (LocalLocked.current) return
    val ask = importer.ask ?: return
    var from by rememberSaveable(ask) { mutableStateOf("${ask.from}") }
    var to by rememberSaveable(ask) { mutableStateOf("${ask.to}") }
    var words by rememberSaveable(ask) { mutableStateOf(ask.asWords) }
    val many = ask.piece.many; val first = many.replaceFirstChar { it.uppercase() }
    val a = from.trim().toIntOrNull(); val b = to.trim().toIntOrNull()
    val wrong = when {
        a == null || b == null || a < 1 || b > ask.pages || a > b -> "$first from 1 to ${ask.pages}."
        !words && b - a + 1 > Limits.PDF_PAGES -> "At most ${Limits.PDF_PAGES} pages at a time."
        else -> null
    }
    // A dialog, not a sheet: Back while a sheet slides up can hide it without an answer, and then nothing could be sent.
    FieldDialog("Which $many?", { importer.answer(null) }, Modifier.testTag("pdfPages"), tapOutside = false) {
        val about = ask.about?.let { (if (it.startsWith("with ")) " " else ", ") + it }.orEmpty()
        val how = if (!words) "Each goes as a picture, ${Limits.PDF_PAGES} at most." else "Only the words go, not pictures and charts." + if (ask.fits > 1) " $first 1 to ${ask.fits} fit." else ""
        Text("“${ask.name}” has ${ask.pages} $many$about. $how", color = T.text2, fontFamily = Inter, fontSize = 15.sp)
        if (ask.words && ask.pictures) ButtonRow {
            SelectChip("As words", words, { words = true }, Modifier.testTag("pdfWords"), height = 48.dp)
            SelectChip("As pictures", !words, { words = false; if (a != null && b != null && b - a >= Limits.PDF_PAGES) to = "${a + Limits.PDF_PAGES - 1}" }, Modifier.testTag("pdfPictures"), height = 48.dp)
        }
        Field("From", from, { from = it }, keyboard = KeyboardType.Number, modifier = Modifier.testTag("pdfFrom"))
        Field("To", to, { to = it }, keyboard = KeyboardType.Number, modifier = Modifier.testTag("pdfTo"))
        (wrong ?: ask.wrong)?.let { app.talaria.ui.common.Warning(it) }
        ButtonRow {
            PillButton("Attach", { if (wrong == null) importer.answer(a!!..b!!, words) }, filled = true, fill = T.gold, height = 44.dp, enabled = wrong == null, modifier = Modifier.testTag("pdfAttach"))
            PillButton("Cancel", { importer.answer(null) }, height = 44.dp)
        }
    }
}
