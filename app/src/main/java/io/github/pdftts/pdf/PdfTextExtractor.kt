package io.github.pdftts.pdf

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import io.github.pdftts.text.PdfTextCleaner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Text of a PDF, cleaned and split into paragraphs per page. */
data class PdfText(
    val title: String,
    val pageCount: Int,
    /** paragraphs[page] = list of paragraphs on that page */
    val paragraphs: List<List<String>>,
    /** Pages that yielded no text (likely scanned images). */
    val pagesWithoutText: Int,
)

/** User-facing extraction failures. */
class PdfLoadException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Extracts readable text from a PDF using PdfBox-Android (Apache PDFBox port).
 *
 * Design notes:
 *  - The document is first copied to a cache file so PDFBox gets random access
 *    and we don't depend on the content provider staying open.
 *  - [MemoryUsageSetting.setupMixed] keeps PDFBox's parse buffers bounded; large
 *    documents spill to temp files instead of exhausting the Java heap.
 *  - Pages are extracted one at a time with progress + cancellation.
 *  - Scanned (image-only) PDFs have no text layer; that's detected and reported
 *    clearly rather than playing silence. OCR is out of scope (see README).
 */
class PdfTextExtractor(private val context: Context) {

    @Volatile private var pdfBoxReady = false

    suspend fun extract(uri: Uri, onProgress: (pagesDone: Int, pageCount: Int) -> Unit): PdfText =
        withContext(Dispatchers.IO) {
            if (!pdfBoxReady) {
                PDFBoxResourceLoader.init(context.applicationContext)
                pdfBoxReady = true
            }
            val displayName = queryDisplayName(uri)
            val file = copyToCache(uri)
            try {
                val document = try {
                    PDDocument.load(file, MemoryUsageSetting.setupMixed(MAX_MAIN_MEMORY_BYTES))
                } catch (e: InvalidPasswordException) {
                    throw PdfLoadException("This PDF is password-protected. Remove the password and try again.", e)
                } catch (e: IOException) {
                    throw PdfLoadException("This file could not be read as a PDF (it may be damaged).", e)
                }
                document.use { doc ->
                    val pageCount = doc.numberOfPages
                    if (pageCount == 0) throw PdfLoadException("This PDF has no pages.")
                    val stripper = PDFTextStripper().apply {
                        // Content-stream order follows the author's reading order in well-formed PDFs
                        // and handles multi-column layouts better than position sorting.
                        sortByPosition = false
                        lineSeparator = "\n"
                        paragraphEnd = "\n\n"
                    }
                    val rawPages = ArrayList<String>(pageCount)
                    for (page in 1..pageCount) {
                        ensureActive()
                        stripper.startPage = page
                        stripper.endPage = page
                        rawPages += try {
                            stripper.getText(doc)
                        } catch (e: IOException) {
                            "" // one broken page shouldn't fail the whole document
                        }
                        onProgress(page, pageCount)
                    }
                    val paragraphs = PdfTextCleaner.cleanDocument(rawPages)
                    val emptyPages = paragraphs.count { it.isEmpty() }
                    if (emptyPages == pageCount) {
                        throw PdfLoadException(
                            "No selectable text found. This looks like a scanned PDF (pages are images). " +
                                "Run it through an OCR tool first, then open the OCR'd PDF.",
                        )
                    }
                    val metaTitle = doc.documentInformation?.title?.trim().orEmpty()
                    PdfText(
                        title = metaTitle.takeIf { it.length in 3..120 } ?: displayName,
                        pageCount = pageCount,
                        paragraphs = paragraphs,
                        pagesWithoutText = emptyPages,
                    )
                }
            } finally {
                file.delete()
            }
        }

    private fun copyToCache(uri: Uri): File {
        val dir = File(context.cacheDir, "pdf").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // leftovers from a previous crash
        val file = File(dir, "current.pdf")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw PdfLoadException("Could not open the file.")
            input.use { src -> file.outputStream().use { src.copyTo(it, 1 shl 16) } }
        } catch (e: SecurityException) {
            throw PdfLoadException("Permission to read this file was lost. Please open it again.", e)
        } catch (e: java.io.FileNotFoundException) {
            throw PdfLoadException("The file no longer exists.", e)
        }
        return file
    }

    private fun queryDisplayName(uri: Uri): String {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "Document"
        return name.removeSuffix(".pdf").removeSuffix(".PDF")
    }

    private companion object {
        const val MAX_MAIN_MEMORY_BYTES = 48L * 1024 * 1024
    }
}
