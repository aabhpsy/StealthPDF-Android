package com.stealthpdf.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.googlecode.tesseract.android.TessBaseAPI
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Offline text recognition (OCR) with Tesseract. Nothing leaves the phone: the app has no
 * internet permission, the engine runs on the phone, and language files come with the app
 * or from a file the user picks.
 *
 * "Make text searchable" reads each scanned page and writes the words it finds as invisible
 * text exactly over the printed words, the way scanners and Tesseract's own PDF output do.
 * The page looks the same; search, select and copy start working in any PDF app.
 */
object Ocr {

    /** Languages that come with the app, in the order they are offered. */
    val BUILT_IN = listOf("eng", "nep")

    /** Biggest language file we accept. The largest official "best" models are about 60 MB. */
    private const val MAX_LANGUAGE_BYTES = 80L * 1024 * 1024
    private val LANGUAGE_CODE = Regex("[A-Za-z][A-Za-z0-9_]{1,40}")

    /** Pages with at least this many letters already have real text and are left alone. */
    private const val HAS_TEXT_CHARS = 12

    /** Reading resolution: about 300 dots per inch, but never wider than this. */
    private const val DPI = 300f
    private const val MAX_SIDE_PX = 3000

    /** Only one recognition runs at a time; each one uses a lot of memory. */
    private val RUN_LOCK = Any()

    private const val PREFS = "ocr"
    private const val KEY_LANGS = "langs"

    // ---------- Language files ----------

    /** Tesseract wants the folder that contains "tessdata". */
    private fun dataRoot(ctx: Context) = File(ctx.filesDir, "ocr")
    private fun tessdata(ctx: Context) = File(dataRoot(ctx), "tessdata").apply { mkdirs() }

    /**
     * Copies the built-in languages out of the app the first time, and again after the app
     * is updated (the files may have changed). Also clears a half-finished import.
     */
    fun prepare(ctx: Context) = synchronized(RUN_LOCK) {
        val dir = tessdata(ctx)
        File(dataRoot(ctx), "import").deleteRecursively()
        val version = runCatching {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString()
        }.getOrDefault("0")
        val stamp = File(dir, ".builtin")
        val ready = stamp.exists() && stamp.readText() == version &&
            BUILT_IN.all { File(dir, "$it.traineddata").length() > 0 }
        if (ready) return@synchronized
        for (code in BUILT_IN) {
            val out = File(dir, "$code.traineddata")
            val tmp = File(dir, ".$code.tmp")
            ctx.assets.open("tessdata/$code.traineddata").use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
        }
        stamp.writeText(version)
    }

    /** Language codes ready to use: built-in ones first, then added ones by name. */
    fun installed(ctx: Context): List<String> {
        val codes = tessdata(ctx).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".traineddata") && it.length() > 0 }
            ?.map { it.name.removeSuffix(".traineddata") }
            ?.filter { LANGUAGE_CODE.matches(it) }
            .orEmpty()
        return BUILT_IN.filter { it in codes } + codes.filter { it !in BUILT_IN }.sortedBy { displayName(it) }
    }

    fun isBuiltIn(code: String) = code in BUILT_IN

    private val NAMES = mapOf(
        "eng" to "English", "nep" to "Nepali", "hin" to "Hindi", "mar" to "Marathi", "san" to "Sanskrit",
        "ben" to "Bengali", "tam" to "Tamil", "urd" to "Urdu", "chi_sim" to "Chinese (Simplified)",
        "chi_tra" to "Chinese (Traditional)", "jpn" to "Japanese", "kor" to "Korean", "osd" to "Page layout only",
        "Devanagari" to "Devanagari script (many languages)", "Latin" to "Latin script (many languages)",
    )

    /** A name people recognise, like "Hindi" for "hin". */
    fun displayName(code: String): String {
        NAMES[code]?.let { return it }
        if (code.first().isUpperCase()) return "$code script"
        val base = code.substringBefore('_')
        val name = runCatching { Locale(base).getDisplayLanguage(Locale.ENGLISH) }.getOrNull()
        return if (name.isNullOrBlank() || name.equals(base, ignoreCase = true)) code else name
    }

    /** The languages the user last chose, still installed. English and Nepali at first. */
    fun chosen(ctx: Context): List<String> {
        val have = installed(ctx)
        val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LANGS, null)
        val list = (saved?.split('+') ?: BUILT_IN).filter { it in have }
        return list.ifEmpty { have.take(1) }
    }

    fun setChosen(ctx: Context, codes: List<String>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LANGS, codes.joinToString("+")).apply()
    }

    /**
     * Adds a language from a Tesseract ".traineddata" file the user picked. The file is
     * checked by loading it into the engine before it is kept. Returns the language code.
     */
    fun importLanguage(ctx: Context, uri: Uri): String = synchronized(RUN_LOCK) {
        val name = DocStore.displayName(ctx, uri)
            ?: throw IllegalArgumentException("That file has no name. Pick a file that ends in .traineddata.")
        if (!name.endsWith(".traineddata")) {
            throw IllegalArgumentException("Language files end in .traineddata, like hin.traineddata. \"$name\" isn't one.")
        }
        val code = name.removeSuffix(".traineddata")
        if (!LANGUAGE_CODE.matches(code)) throw IllegalArgumentException("\"$name\" doesn't look like a Tesseract language file.")
        if (isBuiltIn(code)) throw IllegalArgumentException("${displayName(code)} is already built in.")
        DocStore.size(ctx, uri)?.let {
            if (it > MAX_LANGUAGE_BYTES) throw IllegalArgumentException("That file is too big to be a language file.")
        }

        // Check it in a separate folder first, so a bad file never sits beside the good ones.
        val trial = File(dataRoot(ctx), "import")
        trial.deleteRecursively()
        val trialData = File(trial, "tessdata").apply { mkdirs() }
        val copy = File(trialData, "$code.traineddata")
        try {
            val input = ctx.contentResolver.openInputStream(uri) ?: throw IllegalStateException("The file couldn't be opened.")
            input.use { DocStore.copyIn(it, copy, MAX_LANGUAGE_BYTES) }
            val api = TessBaseAPI()
            val works = try {
                // The same engine mode the reading uses, so a file that passes here also works there.
                api.init(trial.path, code, TessBaseAPI.OEM_LSTM_ONLY)
            } catch (e: Exception) {
                false
            } finally {
                api.recycle()
            }
            if (!works) throw IllegalArgumentException("That file isn't a language file this app can use. Try one from tessdata_fast or tessdata_best.")
            val dest = File(tessdata(ctx), "$code.traineddata")
            if (!copy.renameTo(dest)) copy.copyTo(dest, overwrite = true)
            return@synchronized code
        } finally {
            trial.deleteRecursively()
        }
    }

    /** Removes a language the user added. Built-in ones stay. */
    fun remove(ctx: Context, code: String) {
        if (isBuiltIn(code) || !LANGUAGE_CODE.matches(code)) return
        File(tessdata(ctx), "$code.traineddata").delete()
    }

    // ---------- Making a PDF searchable ----------

    /**
     * Lets the screen stop a run that is under way. Only the flag is set here; the reading
     * thread itself tells the engine to stop, so the engine is never touched from two threads.
     */
    class Cancel {
        @Volatile var requested = false
            private set
        fun request() { requested = true }
    }

    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Whether a reading run is under way anywhere in the app. */
    val isRunning: Boolean get() = running.get()

    /** The engine is built for ARM phones and tablets, which is nearly all of them. */
    val isSupported: Boolean
        get() = android.os.Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "armeabi-v7a" }

    class CancelledException : Exception("Stopped")

    class Result(val pagesRead: Int, val pagesWithText: Int, val wordsFound: Int, val text: String)

    private class Word(val text: String, val box: Rect, val endsLine: Boolean)

    /**
     * Reads every page that has no text yet and adds an invisible text layer to it.
     * [progress] gets the share done so far (0 to 1) and the page being read (1-based).
     * Nothing is saved unless the whole run finishes.
     */
    fun makeSearchable(
        ctx: Context, file: File, langs: List<String>, cancel: Cancel,
        progress: (done: Float, page: Int, total: Int) -> Unit,
    ): Result {
        if (!running.compareAndSet(false, true)) throw IllegalStateException("Text is already being read. Wait for it to finish.")
        try {
            return synchronized(RUN_LOCK) { read(ctx, file, langs, cancel, progress) }
        } finally {
            running.set(false)
        }
    }

    private fun read(
        ctx: Context, file: File, langs: List<String>, cancel: Cancel,
        progress: (done: Float, page: Int, total: Int) -> Unit,
    ): Result {
        require(langs.isNotEmpty()) { "Choose at least one language." }
        val have = installed(ctx)
        val missing = langs.filter { it !in have }
        if (missing.isNotEmpty()) throw IllegalStateException("${missing.joinToString { displayName(it) }} isn't installed any more.")

        val pageTexts = ArrayList<String>()
        var pagesRead = 0
        var wordCount = 0
        val stampBefore = file.lastModified() to file.length()
        PdfOps.open(file).use { doc ->
            val todo = pagesNeedingText(doc)
            val pagesWithText = doc.numberOfPages - todo.size
            if (todo.isEmpty()) return Result(0, pagesWithText, 0, "")

            var currentPage = 0
            var engine: TessBaseAPI? = null
            // Called on this thread while a page is read, so stopping happens here too.
            val api = TessBaseAPI { pv ->
                if (cancel.requested) engine?.stop()
                progress((currentPage + pv.percent / 100f) / todo.size, currentPage + 1, todo.size)
            }
            engine = api
            try {
                if (!api.init(dataRoot(ctx).path, langs.joinToString("+"), TessBaseAPI.OEM_LSTM_ONLY)) {
                    throw IllegalStateException("The text reader couldn't start with these languages.")
                }
                api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
                val font = glyphlessFont(ctx, doc)
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    val renderer = synchronized(PdfPages.LOCK) { PdfRenderer(pfd) }
                    try {
                        for ((n, index) in todo.withIndex()) {
                            if (cancel.requested) throw CancelledException()
                            currentPage = n
                            progress(n.toFloat() / todo.size, n + 1, todo.size)
                            val bmp = renderPage(renderer, index)
                            val widthPx = bmp.width
                            val found = try {
                                val dpi = (widthPx / pointsWide(renderer, index) * 72f).roundToInt().coerceIn(70, 600)
                                api.setVariable("user_defined_dpi", dpi.toString())
                                api.setImage(bmp)
                                readWords(api, cancel)
                            } finally {
                                bmp.recycle()
                            }
                            if (cancel.requested) throw CancelledException()
                            val pageText = api.getUTF8Text().orEmpty()
                            api.clear()
                            if (found.isNotEmpty()) {
                                addTextLayer(doc, doc.getPage(index), font, found, widthPx)
                                wordCount += found.size
                            }
                            if (pageText.isNotBlank()) pageTexts.add(pageText)
                            pagesRead++
                        }
                    } finally {
                        synchronized(PdfPages.LOCK) { renderer.close() }
                    }
                }
            } finally {
                engine = null
                api.recycle()
            }
            progress(1f, todo.size, todo.size)
            if (wordCount > 0) {
                // Something else saved this PDF meanwhile (an edit on another screen): keep that.
                if (file.lastModified() to file.length() != stampBefore) {
                    throw IllegalStateException("This PDF was changed while its text was being read, so the text wasn't added. Try again.")
                }
                if (doc.isEncrypted) doc.setAllSecurityToBeRemoved(true)
                DocStore.replaceAtomically(file) { tmp -> doc.save(tmp) }
            }
            return Result(pagesRead, pagesWithText, wordCount, pageTexts.joinToString("\n\n"))
        }
    }

    /**
     * True when most of the first pages have no text that search or copy could find, as in a
     * scan. Used to suggest making the file searchable; looks at no more than [limit] pages.
     * One blank page in a typed document, or a blank page left after reading, doesn't count.
     */
    fun lacksText(file: File, limit: Int = 6): Boolean = runCatching {
        PdfOps.open(file).use { doc ->
            val stripper = PDFTextStripper()
            val n = minOf(limit, doc.numberOfPages)
            n > 0 && (0 until n).count { i ->
                stripper.startPage = i + 1
                stripper.endPage = i + 1
                runCatching { stripper.getText(doc) }.getOrDefault("").count { !it.isWhitespace() } < HAS_TEXT_CHARS
            } * 2 > n
        }
    }.getOrDefault(false)

    /** Pages whose text can't be found yet: scans and photos. */
    private fun pagesNeedingText(doc: PDDocument): List<Int> {
        val stripper = PDFTextStripper()
        return (0 until doc.numberOfPages).filter { i ->
            stripper.startPage = i + 1
            stripper.endPage = i + 1
            val text = runCatching { stripper.getText(doc) }.getOrDefault("")
            text.count { !it.isWhitespace() } < HAS_TEXT_CHARS
        }
    }

    private fun pointsWide(renderer: PdfRenderer, index: Int): Float =
        synchronized(PdfPages.LOCK) { renderer.openPage(index).use { it.width.toFloat() } }

    /** Draws the page as it is shown (already turned) at about 300 dpi on white. */
    private fun renderPage(renderer: PdfRenderer, index: Int): Bitmap = synchronized(PdfPages.LOCK) {
        renderer.openPage(index).use { page ->
            val w = page.width.toFloat()
            val h = page.height.toFloat()
            var scale = min(DPI / 72f, MAX_SIDE_PX / max(w, h))
            var bmp: Bitmap? = null
            while (bmp == null) {
                try {
                    bmp = Bitmap.createBitmap(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()), Bitmap.Config.ARGB_8888)
                } catch (e: OutOfMemoryError) {
                    if (scale < 1.5f) throw e
                    scale *= 0.7f
                }
            }
            bmp.eraseColor(Color.WHITE)
            val m = android.graphics.Matrix().apply { postScale(scale, scale) }
            page.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
            bmp
        }
    }

    /** Runs recognition and collects each word with its box, in reading order. */
    private fun readWords(api: TessBaseAPI, cancel: Cancel): List<Word> {
        if (cancel.requested) return emptyList()
        // The hOCR call is the one the engine can stop part way through.
        api.getHOCRText(0)
        if (cancel.requested) return emptyList()
        val it = api.resultIterator ?: return emptyList()
        val out = ArrayList<Word>()
        try {
            it.begin()
            do {
                val text = it.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)?.trim()
                if (text.isNullOrEmpty()) continue
                val box = it.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                if (box.width() <= 0 || box.height() <= 0) continue
                val endsLine = it.isAtFinalElement(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE, TessBaseAPI.PageIteratorLevel.RIL_WORD)
                out.add(Word(text, box, endsLine))
            } while (it.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
        } finally {
            it.delete()
        }
        return out
    }

    // ---------- The invisible text layer ----------

    /**
     * Writes the words as invisible text (render mode 3). Each word sits on the bottom of its
     * box, as tall as the box, and is stretched to its width, so selecting it highlights the
     * printed word. The page's own drawing is wrapped in q/Q so nothing it leaves set can move
     * the text.
     */
    private fun addTextLayer(doc: PDDocument, page: PDPage, font: COSDictionary, words: List<Word>, imageWidthPx: Int) {
        val (shownW, _) = PdfOps.displaySize(page)
        val k = shownW / imageWidthPx
        val theta = Math.toRadians((((page.rotation % 360) + 360) % 360).toDouble())
        val fontName = fontResourceName(page, font)

        val sb = StringBuilder()
        sb.append("BT\n3 Tr\n")
        for (w in words) {
            val left = w.box.left * k
            val right = w.box.right * k
            val bottom = w.box.bottom * k
            val height = (w.box.bottom - w.box.top) * k
            if (height < 0.5f || right - left < 0.5f) continue
            val (x, y) = PdfOps.toUserSpace(page, left, bottom)
            val m = Matrix.getRotateInstance(theta, x, y)
            val units = w.text.length // UTF-16 units; each one is one glyph 0.5 em wide
            val stretch = (100f * (right - left) / (0.5f * height * units)).coerceIn(1f, 10000f)
            val shown = if (w.endsLine) w.text else w.text + " "
            sb.append('/').append(fontName.name).append(' ').append(num(height)).append(" Tf\n")
            sb.append(num(stretch)).append(" Tz\n")
            sb.append(num(m.scaleX)).append(' ').append(num(m.shearY)).append(' ')
                .append(num(m.shearX)).append(' ').append(num(m.scaleY)).append(' ')
                .append(num(m.translateX)).append(' ').append(num(m.translateY)).append(" Tm\n")
            sb.append('<')
            for (c in shown) sb.append(String.format(Locale.US, "%04X", c.code))
            sb.append("> Tj\n")
        }
        sb.append("ET\n")

        val parts = ArrayList<PDStream>()
        parts.add(PDStream(doc, ByteArrayInputStream("q\n".toByteArray(Charsets.US_ASCII))))
        page.contentStreams.forEach { parts.add(it) }
        parts.add(PDStream(doc, ByteArrayInputStream(("\nQ\n$sb").toByteArray(Charsets.US_ASCII)), COSName.FLATE_DECODE))
        page.setContents(parts)
    }

    private fun num(v: Float): String {
        val s = String.format(Locale.US, "%.3f", v).trimEnd('0').trimEnd('.')
        return if (s == "-0") "0" else s
    }

    /** Adds the font to the page's resources (once) and returns the name it is known by. */
    private fun fontResourceName(page: PDPage, font: COSDictionary): COSName {
        val res = page.resources ?: PDResources().also { page.resources = it }
        val resDict = res.cosObject
        val fonts = resDict.getCOSDictionary(COSName.FONT) ?: COSDictionary().also { resDict.setItem(COSName.FONT, it) }
        for (key in fonts.keySet()) {
            if (fonts.getDictionaryObject(key) === font) return key
        }
        var n = 0
        var name: COSName
        do { name = COSName.getPDFName("OCRText$n"); n++ } while (fonts.containsKey(name))
        fonts.setItem(name, font)
        return name
    }

    /**
     * A font with one empty glyph for every character, the same one Tesseract uses for its
     * searchable PDFs. Its ToUnicode map turns each 2-byte code straight back into the
     * character, so search and copy give the recognised text.
     */
    private fun glyphlessFont(ctx: Context, doc: PDDocument): COSDictionary {
        val ttf = ctx.resources.openRawResource(R.raw.ocr_glyphless_font).use { it.readBytes() }
        val fontFile = PDStream(doc, ByteArrayInputStream(ttf), COSName.FLATE_DECODE)
        fontFile.cosObject.setInt(COSName.LENGTH1, ttf.size)

        val descriptor = COSDictionary().apply {
            setItem(COSName.TYPE, COSName.FONT_DESC)
            setItem(COSName.FONT_NAME, COSName.getPDFName("GlyphLessFont"))
            setInt(COSName.ASCENT, 1000)
            setInt(COSName.CAP_HEIGHT, 1000)
            setInt(COSName.DESCENT, -1)
            setInt(COSName.FLAGS, 5)
            setItem(COSName.FONT_BBOX, COSArray().apply { for (v in intArrayOf(0, 0, 500, 1000)) add(COSInteger.get(v.toLong())) })
            setInt(COSName.ITALIC_ANGLE, 0)
            setInt(COSName.STEM_V, 80)
            setItem(COSName.FONT_FILE2, fontFile)
        }

        // Every character id maps to glyph 1.
        val gidMap = ByteArray(65536 * 2) { i -> if (i % 2 == 1) 1 else 0 }
        val cidToGid = PDStream(doc, ByteArrayInputStream(gidMap), COSName.FLATE_DECODE)

        val systemInfo = COSDictionary().apply {
            setItem(COSName.REGISTRY, COSString("Adobe"))
            setItem(COSName.ORDERING, COSString("Identity"))
            setInt(COSName.SUPPLEMENT, 0)
        }
        val cidFont = COSDictionary().apply {
            setItem(COSName.TYPE, COSName.FONT)
            setItem(COSName.SUBTYPE, COSName.CID_FONT_TYPE2)
            setItem(COSName.BASE_FONT, COSName.getPDFName("GlyphLessFont"))
            setItem(COSName.CIDSYSTEMINFO, systemInfo)
            setItem(COSName.FONT_DESC, descriptor)
            setInt(COSName.DW, 500)
            setItem(COSName.CID_TO_GID_MAP, cidToGid.cosObject)
        }
        val toUnicode = PDStream(doc, ByteArrayInputStream(TO_UNICODE.toByteArray(Charsets.US_ASCII)), COSName.FLATE_DECODE)
        return COSDictionary().apply {
            setItem(COSName.TYPE, COSName.FONT)
            setItem(COSName.SUBTYPE, COSName.TYPE0)
            setItem(COSName.BASE_FONT, COSName.getPDFName("GlyphLessFont"))
            setItem(COSName.ENCODING, COSName.IDENTITY_H)
            setItem(COSName.DESCENDANT_FONTS, COSArray().apply { add(cidFont) })
            setItem(COSName.TO_UNICODE, toUnicode.cosObject)
        }
    }

    private val TO_UNICODE = """
        /CIDInit /ProcSet findresource begin
        12 dict begin
        begincmap
        /CIDSystemInfo
        << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
        /CMapName /Adobe-Identify-UCS def
        /CMapType 2 def
        1 begincodespacerange
        <0000> <FFFF>
        endcodespacerange
        1 beginbfrange
        <0000> <FFFF> <0000>
        endbfrange
        endcmap
        CMapName currentdict /CMap defineresource pop
        end
        end
    """.trimIndent() + "\n"
}
