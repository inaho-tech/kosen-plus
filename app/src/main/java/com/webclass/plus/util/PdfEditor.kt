package com.webclass.plus.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.media.ExifInterface
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.rendering.PDFRenderer
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt

internal data class PdfEditPage(val source: String, val index: Int, val rotation: Int = 0) {
    val id get() = "$source#$index"
}

internal data class PdfTextEdit(val from: String, val to: String)

internal fun pdfToolFile(context: Context, extension: String): File {
    val directory = File(context.cacheDir, "pdf-tools")
    check(directory.isDirectory || directory.mkdirs()) { "作業用フォルダーを作成できませんでした" }
    return File(directory, "${UUID.randomUUID()}.$extension")
}

internal fun copyPdfInput(context: Context, uri: Uri, extension: String): File {
    val file = pdfToolFile(context, extension)
    try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        } ?: error("選んだファイルを開けませんでした")
        return file
    } catch (error: Exception) {
        file.delete()
        throw error
    }
}

internal fun readPdfPages(context: Context, file: File): List<PdfEditPage> {
    PDFBoxResourceLoader.init(context.applicationContext)
    return PDDocument.load(file).use { document ->
        require(document.currentAccessPermission.canModify()) { "このPDFでは編集が許可されていません" }
        require(document.numberOfPages > 0) { "ページのないPDFです" }
        List(document.numberOfPages) { PdfEditPage(file.path, it) }
    }
}

internal fun renderToolPage(
    context: Context,
    page: PdfEditPage,
    isImage: Boolean,
    edits: List<PdfTextEdit>
): Bitmap {
    val file = File(page.source)
    if (isImage) return decodePhoto(file, 850).rotate(page.rotation)
    PDFBoxResourceLoader.init(context.applicationContext)
    return PDDocument.load(file).use { document ->
        val pdfPage = document.getPage(page.index)
        pdfPage.rotation += page.rotation
        edits.forEach { replacePdfText(document, pdfPage, it) }
        val box = pdfPage.cropBox
        val edge = maxOf(box.width, box.height).coerceAtLeast(1f)
        PDFRenderer(document).renderImage(page.index, 1000f / edge)
    }
}

internal fun writeToolPdf(
    context: Context,
    target: Uri,
    pages: List<PdfEditPage>,
    isImage: Boolean,
    edits: Map<String, List<PdfTextEdit>>
): Int {
    require(pages.isNotEmpty()) { "保存するページがありません" }
    PDFBoxResourceLoader.init(context.applicationContext)
    val temp = pdfToolFile(context, "pdf")
    var replacements = 0
    try {
        if (isImage) {
            PDDocument().use { document ->
                pages.forEach { page ->
                    val image = decodePhoto(File(page.source), 2400).rotate(page.rotation)
                    try {
                        val box = if (image.width > image.height) {
                            PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width)
                        } else PDRectangle.A4
                        val outputPage = PDPage(box)
                        document.addPage(outputPage)
                        val ratio = minOf((box.width - 32f) / image.width, (box.height - 32f) / image.height)
                        val width = image.width * ratio
                        val height = image.height * ratio
                        val graphic = JPEGFactory.createFromImage(document, image, 0.90f)
                        PDPageContentStream(document, outputPage).use {
                            it.drawImage(graphic, (box.width - width) / 2, (box.height - height) / 2, width, height)
                        }
                    } finally {
                        image.recycle()
                    }
                }
                document.save(temp)
            }
        } else {
            PDDocument.load(File(pages.first().source)).use { document ->
                val ordered = pages.map { model ->
                    document.getPage(model.index).apply {
                        // Preserve inherited attributes when moving the page out of its original node.
                        resources = resources
                        mediaBox = mediaBox
                        cropBox = cropBox
                        rotation += model.rotation
                        edits[model.id].orEmpty().forEach { replacements += replacePdfText(document, this, it) }
                    }
                }
                if (pages.withIndex().any { (index, page) -> page.index != index }) {
                    ordered.forEach { document.pages.remove(it) }
                    ordered.forEach(document::addPage)
                }
                document.save(temp)
            }
        }
        PDDocument.load(temp).use { check(it.numberOfPages == pages.size) { "PDFのページ数が一致しません" } }
        context.contentResolver.openOutputStream(target, "wt")?.use { output ->
            temp.inputStream().use { it.copyTo(output) }
        } ?: error("保存先を開けませんでした")
        return replacements
    } finally {
        temp.delete()
    }
}

private fun decodePhoto(file: File, maxEdge: Int): Bitmap {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(file)) { decoder, info, _ ->
            val size = info.size
            val scale = (maxEdge.toFloat() / maxOf(size.width, size.height)).coerceAtMost(1f)
            decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize((size.width * scale).roundToInt().coerceAtLeast(1), (size.height * scale).roundToInt().coerceAtLeast(1))
        }
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > maxEdge) {
        options.inSampleSize *= 2
    }
    options.inJustDecodeBounds = false
    var bitmap = BitmapFactory.decodeFile(file.path, options) ?: error("画像を読み込めませんでした")
    val orientation = runCatching {
        ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    return when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> bitmap.transform(Matrix().apply { setScale(-1f, 1f) })
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> bitmap.transform(Matrix().apply { setScale(1f, -1f) })
        ExifInterface.ORIENTATION_TRANSPOSE -> bitmap.transform(Matrix().apply { setRotate(90f); postScale(-1f, 1f) })
        ExifInterface.ORIENTATION_TRANSVERSE -> bitmap.transform(Matrix().apply { setRotate(270f); postScale(-1f, 1f) })
        ExifInterface.ORIENTATION_ROTATE_90 -> bitmap.rotate(90)
        ExifInterface.ORIENTATION_ROTATE_180 -> bitmap.rotate(180)
        ExifInterface.ORIENTATION_ROTATE_270 -> bitmap.rotate(270)
        else -> bitmap
    }
}

private fun Bitmap.rotate(degrees: Int): Bitmap =
    if (degrees % 360 == 0) this else transform(Matrix().apply { postRotate(degrees.toFloat()) })

private fun Bitmap.transform(matrix: Matrix): Bitmap {
    val result = Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
    if (result !== this) recycle()
    return result
}

private fun replacePdfText(document: PDDocument, page: PDPage, edit: PdfTextEdit): Int {
    val parser = PDFStreamParser(page)
    parser.parse()
    val tokens = parser.tokens
    val fontStack = mutableListOf<PDFont?>()
    var font: PDFont? = null
    var replacements = 0
    var operandStart = 0
    for (index in tokens.indices) {
        val operator = tokens[index] as? Operator ?: continue
        val operand = tokens.getOrNull(operandStart)
        when (operator.name) {
            "q" -> fontStack.add(font)
            "Q" -> font = fontStack.removeLastOrNull()
            "Tf" -> font = (operand as? COSName)?.let { page.resources?.getFont(it) }
            "Tj", "'", "\"" -> {
                val textIndex = if (operator.name == "\"") operandStart + 2 else operandStart
                val previous = tokens.getOrNull(textIndex) as? COSString
                if (previous != null && font != null) {
                    font.replaceIn(previous, edit)?.let { (changed, count) ->
                        tokens[textIndex] = changed
                        replacements += count
                    }
                }
            }
            "TJ" -> {
                val array = operand as? COSArray
                val activeFont = font
                if (array != null && activeFont != null) {
                    val parts = (0 until array.size()).map { array.get(it) }
                    val updated = COSArray()
                    var countInParts = 0
                    parts.forEach { part ->
                        val replacement = (part as? COSString)?.let { activeFont.replaceIn(it, edit) }
                        updated.add(replacement?.first ?: part)
                        countInParts += replacement?.second ?: 0
                    }
                    val joined = (0 until array.size()).mapNotNull { array.getObject(it) as? COSString }
                        .joinToString("") { activeFont.decode(it) ?: "\u0000" }
                    if (countInParts > 0) {
                        tokens[operandStart] = updated
                        replacements += countInParts
                    } else if (joined == edit.from) {
                        activeFont.encodeReplacement(edit.to)?.let {
                            val replacement = COSArray()
                            replacement.add(COSString(it))
                            tokens[operandStart] = replacement
                            replacements++
                        }
                    }
                }
            }
        }
        operandStart = index + 1
    }
    if (replacements > 0) {
        val stream = PDStream(document)
        stream.createOutputStream(COSName.FLATE_DECODE).use {
            ContentStreamWriter(it).writeTokens(tokens)
        }
        page.setContents(stream)
    }
    return replacements
}

private fun PDFont.replaceIn(original: COSString, edit: PdfTextEdit): Pair<COSString, Int>? {
    if (edit.from.isEmpty()) return null
    val decoded = decode(original) ?: return null
    if ('\u0000' in decoded || !decoded.contains(edit.from)) return null
    val parts = decoded.split(edit.from)
    val encoded = encodeReplacement(parts.joinToString(edit.to)) ?: return null
    return COSString(encoded) to (parts.size - 1)
}

private fun PDFont.encodeReplacement(text: String): ByteArray? = try {
    encode(text).takeIf { decode(COSString(it)) == text }
} catch (_: IllegalArgumentException) {
    null
} catch (_: IOException) {
    null
}

private fun PDFont.decode(text: COSString): String? = try {
    val source = ByteArrayInputStream(text.bytes)
    buildString {
        while (source.available() > 0) {
            append(toUnicode(readCode(source)) ?: "\u0000")
        }
    }
} catch (_: IOException) {
    null
}
