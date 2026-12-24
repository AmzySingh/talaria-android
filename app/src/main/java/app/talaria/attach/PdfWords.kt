package app.talaria.attach

import android.annotation.SuppressLint
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.models.FormWidgetInfo
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension

/**
 * The words in a PDF, read by Android's own PDF part: the same one that draws its pages, kept up to date with the phone. Android 15 has it, and
 * 12 to 14 once their updates brought it. Other phones have none: there a PDF goes as pictures of its pages.
 */
internal interface PdfWords {
    /** [filled]: something was typed, ticked or chosen in a form on that page. It isn't among its [words], and what belongs to which question can't be told, so it is only said. */
    interface Open : AutoCloseable { val pages: Int; fun words(page: Int): String; fun filled(page: Int): Boolean = false }
    fun open(fd: ParcelFileDescriptor): Open

    companion object {
        @SuppressLint("NewApi") // lint doesn't follow the two checks into the classes
        fun ofThisPhone(): PdfWords? = when {
            Build.VERSION.SDK_INT >= 35 -> Since15
            Build.VERSION.SDK_INT >= 31 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 -> Updated
            else -> null
        }
    }

    @SuppressLint("NewApi") // only the two below use it: each has it
    private object Forms {
        fun filled(all: List<FormWidgetInfo>) = all.any { w -> when (w.widgetType) {
            FormWidgetInfo.WIDGET_TYPE_CHECKBOX, FormWidgetInfo.WIDGET_TYPE_RADIOBUTTON -> w.textValue == "true"
            FormWidgetInfo.WIDGET_TYPE_TEXTFIELD, FormWidgetInfo.WIDGET_TYPE_COMBOBOX, FormWidgetInfo.WIDGET_TYPE_LISTBOX -> !w.textValue.isNullOrBlank()
            else -> false
        } }
    }

    @RequiresApi(35) private object Since15 : PdfWords {
        override fun open(fd: ParcelFileDescriptor) = object : Open {
            private val r = PdfRenderer(fd)
            override val pages get() = r.pageCount
            private val form = r.pdfFormType != PdfRenderer.PDF_FORM_TYPE_NONE
            override fun words(page: Int) = r.openPage(page).use { p -> p.textContents.joinToString("\n") { it.text } }
            override fun filled(page: Int) = form && r.openPage(page).use { p -> Forms.filled(p.formWidgetInfos) }
            override fun close() = r.close()
        }
    }
    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13) private object Updated : PdfWords {
        override fun open(fd: ParcelFileDescriptor) = object : Open {
            private val r = PdfRendererPreV(fd)
            override val pages get() = r.pageCount
            private val form = r.pdfFormType != PdfRendererPreV.PDF_FORM_TYPE_NONE
            override fun words(page: Int) = r.openPage(page).use { p -> p.textContents.joinToString("\n") { it.text } }
            override fun filled(page: Int) = form && r.openPage(page).use { p -> Forms.filled(p.formWidgetInfos) }
            override fun close() = r.close()
        }
    }
}
