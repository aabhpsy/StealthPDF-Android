package com.stealthpdf.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import com.stealthpdf.core.CompressLevel
import com.stealthpdf.core.PageRef
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTerminalField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/** Everything that reads or writes PDF structure, built on PdfBox-Android (Apache 2.0). */
object PdfOps {

    enum class Security { NONE, RESTRICTED, PASSWORD }

    private fun mem() = MemoryUsageSetting.setupMixed(48L * 1024 * 1024)

    fun open(file: File, password: String? = null): PDDocument =
        if (password == null) PDDocument.load(file, mem()) else PDDocument.load(file, password, mem())

    /** Whether the file opens freely, only limits printing/copying, or needs a password. */
    fun security(file: File): Security = try {
        open(file).use { if (it.isEncrypted) Security.RESTRICTED else Security.NONE }
    } catch (e: InvalidPasswordException) {
        Security.PASSWORD
    }

    fun passwordWorks(file: File, password: String): Boolean = try {
        open(file, password).close(); true
    } catch (e: InvalidPasswordException) {
        false
    }

    fun pageCount(file: File, password: String? = null): Int = open(file, password).use { it.numberOfPages }

    /**
     * Saves a copy with the password and print/copy limits removed. The user must know the
     * password for files that need one; files that only limit printing or copying open freely.
     */
    fun removeSecurity(src: File, password: String?, dest: File) {
        open(src, password).use { doc ->
            doc.setAllSecurityToBeRemoved(true)
            doc.save(dest)
        }
    }

    /**
     * An edited copy can't keep an encryption it has no keys to re-apply. Library files have no
     * password (it was removed on import with the user's password), so the only encryption left
     * is a print/copy limit; saving an edit removes it, as the app tells the user.
     */
    private fun saveableEdit(doc: PDDocument) {
        if (doc.isEncrypted) doc.setAllSecurityToBeRemoved(true)
    }

    // ---------- Creating from scans and photos ----------

    class ScanPage(val file: File, val blackWhite: Boolean)

    /**
     * Builds a PDF from finished page images. Pages keep the photo's shape, with the long
     * side the length of an A4 page, so prints come out at a sensible size.
     */
    fun imagesToPdf(pages: List<ScanPage>, dest: File) {
        PDDocument(mem()).use { doc ->
            for (p in pages) addImagePage(doc, p)
            doc.save(dest)
        }
    }

    /** Adds image pages to the end of an existing PDF. */
    fun appendImages(target: File, pages: List<ScanPage>) {
        DocStore.replaceAtomically(target) { tmp ->
            open(target).use { doc ->
                for (p in pages) addImagePage(doc, p)
                saveableEdit(doc)
                doc.save(tmp)
            }
        }
    }

    /** Packs a black-and-white bitmap into a 1-bit gray image (1 = white), Flate-compressed. */
    private fun oneBitImage(doc: PDDocument, bmp: Bitmap): PDImageXObject {
        val w = bmp.width
        val h = bmp.height
        val rowBytes = (w + 7) / 8
        val packed = java.io.ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(packed, java.util.zip.Deflater(java.util.zip.Deflater.BEST_COMPRESSION)).use { out ->
            val px = IntArray(w)
            val row = ByteArray(rowBytes)
            for (y in 0 until h) {
                bmp.getPixels(px, 0, w, 0, y, w, 1)
                java.util.Arrays.fill(row, 0)
                for (x in 0 until w) {
                    val c = px[x]
                    val luma = (299 * ((c shr 16) and 0xFF) + 587 * ((c shr 8) and 0xFF) + 114 * (c and 0xFF)) / 1000
                    if (luma >= 128) row[x shr 3] = (row[x shr 3].toInt() or (0x80 ushr (x and 7))).toByte()
                }
                out.write(row)
            }
        }
        return PDImageXObject(
            doc, java.io.ByteArrayInputStream(packed.toByteArray()), COSName.FLATE_DECODE, w, h, 1,
            com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray.INSTANCE
        )
    }

    private fun addImagePage(doc: PDDocument, p: ScanPage) {
        val image = imageFor(doc, p)
        val longPt = 842f // A4 long side in points
        val w = image.width.toFloat()
        val h = image.height.toFloat()
        val f = longPt / max(w, h)
        val page = PDPage(PDRectangle(w * f, h * f))
        doc.addPage(page)
        PDPageContentStream(doc, page).use { cs -> cs.drawImage(image, 0f, 0f, w * f, h * f) }
    }

    private fun imageFor(doc: PDDocument, p: ScanPage): PDImageXObject {
        if (p.blackWhite) {
            // Black-and-white pages are stored as 1 bit per pixel, which keeps them small.
            val bmp = BitmapFactory.decodeFile(p.file.path)
            if (bmp != null) {
                try {
                    return oneBitImage(doc, bmp)
                } finally {
                    bmp.recycle()
                }
            }
        }
        return p.file.inputStream().use { JPEGFactory.createFromStream(doc, it) }
    }

    // ---------- Page arrangement ----------

    /** Writes the pages in the order and turns of [plan]; pages left out are dropped. */
    fun applyPlan(file: File, plan: List<PageRef>, password: String? = null) {
        DocStore.replaceAtomically(file) { tmp ->
            open(file, password).use { doc ->
                val originals = (0 until doc.numberOfPages).map { doc.getPage(it) }
                // Pin inherited settings on each page so moving it can't lose them.
                for (p in originals) pinInherited(p)
                for (i in doc.numberOfPages - 1 downTo 0) doc.removePage(i)
                for (ref in plan) {
                    val page = originals[ref.source]
                    page.rotation = ((page.rotation + ref.rotation) % 360 + 360) % 360
                    doc.addPage(page)
                }
                saveableEdit(doc)
                doc.save(tmp)
            }
        }
    }

    private fun pinInherited(p: PDPage) {
        p.mediaBox = p.mediaBox
        p.cropBox = p.cropBox
        p.resources = p.resources ?: PDResources()
        p.rotation = p.rotation
    }

    /** Copies the chosen pages (0-based, in order) into a new file. */
    fun extract(src: File, pages: List<Int>, dest: File, password: String? = null) {
        open(src, password).use { doc ->
            PDDocument(mem()).use { out ->
                for (i in pages) {
                    val p = doc.getPage(i)
                    pinInherited(p)
                    out.importPage(p)
                }
                out.save(dest)
            }
        }
    }

    fun merge(sources: List<File>, dest: File) {
        val m = PDFMergerUtility()
        for (s in sources) m.addSource(s)
        m.destinationFileName = dest.path
        m.mergeDocuments(mem())
    }

    /** Appends every page of [other] to the end of [target]. */
    fun appendPdf(target: File, other: File) {
        DocStore.replaceAtomically(target) { tmp ->
            open(target).use { doc ->
                open(other).use { add -> PDFMergerUtility().appendDocument(doc, add) }
                saveableEdit(doc)
                doc.save(tmp)
            }
        }
    }

    // ---------- Compression ----------

    class CompressResult(val before: Long, val after: Long, val kept: Boolean, val imagesChanged: Int)

    /**
     * Shrinks large images to the level's resolution and re-encodes them as JPEG. Images with
     * transparency, masks or 1-bit color are left alone. Writes [dest] only when the result is
     * really smaller; otherwise the original is kept and [CompressResult.kept] is false.
     */
    fun compress(src: File, dest: File, level: CompressLevel, password: String? = null): CompressResult {
        val before = src.length()
        var changed = 0
        val tmp = File(dest.parentFile, ".${dest.name}.tmp")
        open(src, password).use { doc ->
            val done = HashMap<COSBase, PDImageXObject>()
            for (page in doc.pages) {
                val box = page.cropBox
                val pw = box.width.toDouble()
                val ph = box.height.toDouble()
                val res = page.resources ?: continue
                changed += shrinkImages(doc, res, pw, ph, level, done, HashSet())
            }
            saveableEdit(doc)
            try { doc.save(tmp) } catch (e: Exception) { tmp.delete(); throw e }
        }
        val after = tmp.length()
        return if (changed > 0 && CompressLevel.worthKeeping(before, after)) {
            if (!tmp.renameTo(dest)) { tmp.copyTo(dest, true); tmp.delete() }
            CompressResult(before, after, true, changed)
        } else {
            tmp.delete()
            CompressResult(before, after, false, changed)
        }
    }

    private fun shrinkImages(
        doc: PDDocument, res: PDResources, pageW: Double, pageH: Double, level: CompressLevel,
        done: HashMap<COSBase, PDImageXObject>, seenForms: HashSet<COSBase>
    ): Int {
        var count = 0
        for (name in res.xObjectNames.toList()) {
            val xo = try { res.getXObject(name) } catch (_: Exception) { null } ?: continue
            if (xo is PDFormXObject) {
                val key = xo.cosObject
                if (seenForms.add(key)) {
                    val inner = xo.resources
                    if (inner != null) count += shrinkImages(doc, inner, pageW, pageH, level, done, seenForms)
                }
                continue
            }
            if (xo !is PDImageXObject) continue
            val key: COSBase = xo.cosObject
            val already = done[key]
            if (already != null) { res.put(name, already); continue }
            val replacement = try { shrinkOne(doc, xo, pageW, pageH, level) } catch (_: Throwable) { null }
            if (replacement != null) {
                done[key] = replacement
                res.put(name, replacement)
                count++
            }
        }
        return count
    }

    private fun shrinkOne(doc: PDDocument, img: PDImageXObject, pageW: Double, pageH: Double, level: CompressLevel): PDImageXObject? {
        if (img.isStencil || img.bitsPerComponent == 1) return null
        if (img.softMask != null || img.mask != null) return null
        if (img.cosObject.containsKey(COSName.SMASK) || img.cosObject.containsKey(COSName.MASK)) return null
        val w = img.width
        val h = img.height
        if (w.toLong() * h < 200_000) return null // icons and logos: not worth touching
        // Match the image's orientation to the page's, so a turned picture isn't over-shrunk.
        val (pw, ph) = if ((w > h) == (pageW > pageH)) Pair(pageW, pageH) else Pair(pageH, pageW)
        val target = CompressLevel.targetPixels(w, h, pw, ph, level.maxDpi)
        val isJpeg = img.suffix == "jpg"
        val bytesPerPixel = img.cosObject.getLong(COSName.LENGTH).toDouble() / (w.toDouble() * h)
        // Already a modest JPEG at a fitting size: re-encoding would only blur it.
        if (target == null && isJpeg && bytesPerPixel < 0.35) return null

        val bmp = img.image ?: return null
        val scaled = if (target != null) Bitmap.createScaledBitmap(bmp, target.first, target.second, true) else bmp
        val opaque = if (scaled.hasAlpha()) {
            val o = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
            Canvas(o).apply { drawColor(Color.WHITE); drawBitmap(scaled, 0f, 0f, null) }
            o
        } else scaled
        val out = JPEGFactory.createFromImage(doc, opaque, level.jpegQuality / 100f)
        if (opaque !== scaled) opaque.recycle()
        if (scaled !== bmp) scaled.recycle()
        bmp.recycle()
        val newLen = out.cosObject.getLong(COSName.LENGTH)
        val oldLen = img.cosObject.getLong(COSName.LENGTH)
        return if (oldLen > 0 && newLen in 1 until oldLen) out else null
    }

    // ---------- Forms ----------

    enum class FieldKind { TEXT, CHECKBOX, RADIO, CHOICE }

    class FormField(
        val name: String,
        val label: String,
        val kind: FieldKind,
        val page: Int,
        /** Widget rectangle in PDF user space: x, y, width, height. */
        val rect: FloatArray,
        var value: String,
        val options: List<String>,
        /** For check boxes and radio buttons: the value meaning "on" for this widget. */
        val onValue: String,
        val multiline: Boolean,
        val readOnly: Boolean,
        /** Where the widget shows on the displayed page, as fractions 0..1: left, top, right, bottom. */
        val box: FloatArray
    )

    /** [pageSizes] are each page's displayed width and height in points. */
    class FormInfo(val fields: List<FormField>, val hasXfa: Boolean, val pageSizes: List<Pair<Float, Float>>)

    fun readForm(file: File, password: String? = null): FormInfo = open(file, password).use { doc ->
        val sizes = doc.pages.map { displaySize(it) }
        val form = doc.documentCatalog.acroForm ?: return FormInfo(emptyList(), false, sizes)
        val xfa = form.hasXFA()
        val pageIndex = HashMap<COSBase, Int>()
        doc.pages.forEachIndexed { i, p -> pageIndex[p.cosObject] = i }
        val out = ArrayList<FormField>()
        for (field in form.fieldTree) {
            if (field !is PDTerminalField) continue
            val kind = when (field) {
                is PDTextField -> FieldKind.TEXT
                is PDCheckBox -> FieldKind.CHECKBOX
                is PDRadioButton -> FieldKind.RADIO
                is PDChoice -> FieldKind.CHOICE
                else -> null
            } ?: continue
            val options = (field as? PDChoice)?.optionsDisplayValues ?: emptyList()
            for (w in field.widgets) {
                val pIdx = w.page?.cosObject?.let { pageIndex[it] }
                    ?: findWidgetPage(doc, w.cosObject) ?: continue
                val r = w.rectangle ?: continue
                val page = doc.getPage(pIdx)
                val (dw, dh) = sizes[pIdx]
                val d = toDisplayRect(page, floatArrayOf(r.lowerLeftX, r.lowerLeftY, r.width, r.height))
                val onValue = when (field) {
                    is PDCheckBox -> field.onValue ?: "Yes"
                    is PDRadioButton -> w.appearance?.normalAppearance?.subDictionary?.keys
                        ?.map { it.name }?.firstOrNull { it != "Off" } ?: ""
                    else -> ""
                }
                out.add(
                    FormField(
                        name = field.fullyQualifiedName ?: continue,
                        label = field.alternateFieldName?.takeIf { it.isNotBlank() } ?: field.partialName ?: "Field",
                        kind = kind,
                        page = pIdx,
                        rect = floatArrayOf(r.lowerLeftX, r.lowerLeftY, r.width, r.height),
                        value = field.valueAsString ?: "",
                        options = options,
                        onValue = onValue,
                        multiline = (field as? PDTextField)?.isMultiline == true,
                        readOnly = field.isReadOnly,
                        box = floatArrayOf(d[0] / dw, d[1] / dh, d[2] / dw, d[3] / dh)
                    )
                )
            }
        }
        FormInfo(out, xfa, sizes)
    }

    private fun findWidgetPage(doc: PDDocument, widget: COSBase): Int? {
        doc.pages.forEachIndexed { i, p ->
            if (p.annotations.any { it.cosObject == widget }) return i
        }
        return null
    }

    // ---------- Fill & sign: text, signatures, field values ----------

    sealed class Mark(val page: Int) {
        /** Text anchored at its baseline-left, in displayed page points (top-left origin). */
        class Text(page: Int, val u: Float, val v: Float, val text: String, val sizePt: Float, val color: Int) : Mark(page)
        /** A picture (signature) placed in displayed page points, top-left origin. */
        class Picture(page: Int, val u: Float, val v: Float, val w: Float, val h: Float, val file: File) : Mark(page)
        /** A line already on the page, retyped. [paper] is the page colour, used where old words can only be covered. */
        class Replace(page: Int, val change: PdfText.Change, val paper: Int) : Mark(page)
        /** A rubber stamp placed in displayed page points, top-left origin. */
        class Stamp(page: Int, val u: Float, val v: Float, val w: Float, val h: Float, val label: String, val date: String?, val color: Int) : Mark(page)
    }

    /**
     * Writes typed text, signatures and form values into the PDF.
     * [lockFields] flattens the form so the filled values show everywhere and can't change.
     */
    fun applyFillSign(
        file: File, marks: List<Mark>, values: Map<String, String>, lockFields: Boolean, password: String? = null
    ): List<String> {
        val problems = ArrayList<String>()
        DocStore.replaceAtomically(file) { tmp ->
            open(file, password).use { doc ->
                // Retyped lines first, while the page is exactly as it was shown.
                for ((pageIdx, rs) in marks.filterIsInstance<Mark.Replace>().groupBy { it.page }) {
                    val page = doc.getPage(pageIdx)
                    val drawn = try {
                        PdfText.remove(doc, pageIdx, rs.map { it.change }, problems)
                    } catch (e: Exception) {
                        problems.add("The text changes on page ${pageIdx + 1} couldn't be made. The rest was saved.")
                        continue
                    }
                    if (drawn.isEmpty()) continue
                    val paper = rs.associate { it.change to it.paper }
                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        for (d in drawn) drawReplacement(doc, page, cs, d, paper[d.change] ?: Color.WHITE, problems)
                    }
                }
                val form = doc.documentCatalog.acroForm
                if (form != null && values.isNotEmpty()) {
                    for ((name, value) in values) {
                        val f = form.getField(name) ?: continue
                        try {
                            setFieldValue(f, value)
                        } catch (e: Exception) {
                            problems.add("${f.partialName}: this field's font can't show those letters. Use Add text instead.")
                        }
                    }
                }
                if (form != null && lockFields && form.fields.isNotEmpty()) {
                    try {
                        val all = ArrayList<PDField>()
                        form.fieldTree.forEach { all.add(it) }
                        form.flatten(all, true)
                    } catch (e: Exception) {
                        problems.add("The form couldn't be locked; its fields stay editable.")
                    }
                }
                for ((pageIdx, pageMarks) in marks.filter { it !is Mark.Replace }.groupBy { it.page }) {
                    val page = doc.getPage(pageIdx)
                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        for (m in pageMarks) drawMark(doc, page, cs, m)
                    }
                }
                saveableEdit(doc)
                doc.save(tmp)
            }
        }
        return problems
    }

    private fun setFieldValue(f: PDField, value: String) {
        when (f) {
            is PDCheckBox -> if (value.isNotEmpty() && value != "Off") f.check() else f.unCheck()
            is PDRadioButton -> if (value.isEmpty()) f.setValue("Off") else f.setValue(value)
            is PDChoice -> f.setValue(value)
            else -> f.setValue(value)
        }
    }

    /** Maps a point on the page as shown on screen (top-left origin, points) into PDF user space. */
    fun toUserSpace(page: PDPage, u: Float, v: Float): Pair<Float, Float> {
        val box = page.cropBox
        val llx = box.lowerLeftX
        val lly = box.lowerLeftY
        val w = box.width
        val h = box.height
        return when (((page.rotation % 360) + 360) % 360) {
            90 -> Pair(llx + v, lly + u)
            180 -> Pair(llx + w - u, lly + v)
            270 -> Pair(llx + w - v, lly + h - u)
            else -> Pair(llx + u, lly + h - v)
        }
    }

    /** The page's size as shown on screen (width and height swap for sideways pages). */
    fun displaySize(page: PDPage): Pair<Float, Float> {
        val box = page.cropBox
        val rot = ((page.rotation % 360) + 360) % 360
        return if (rot == 90 || rot == 270) Pair(box.height, box.width) else Pair(box.width, box.height)
    }

    /** Maps a PDF user-space rectangle to the on-screen page (left, top, right, bottom in points). */
    fun toDisplayRect(page: PDPage, r: FloatArray): FloatArray {
        val box = page.cropBox
        val llx = box.lowerLeftX; val lly = box.lowerLeftY; val w = box.width; val h = box.height
        val rot = ((page.rotation % 360) + 360) % 360
        fun map(x: Float, y: Float): Pair<Float, Float> = when (rot) {
            90 -> Pair(y - lly, x - llx)
            180 -> Pair(w - (x - llx), y - lly)
            270 -> Pair(h - (y - lly), w - (x - llx))
            else -> Pair(x - llx, lly + h - y)
        }
        val a = map(r[0], r[1])
        val b = map(r[0] + r[2], r[1] + r[3])
        return floatArrayOf(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
    }

    private fun drawMark(doc: PDDocument, page: PDPage, cs: PDPageContentStream, m: Mark) {
        val rot = ((page.rotation % 360) + 360) % 360
        val theta = Math.toRadians(rot.toDouble())
        when (m) {
            is Mark.Text -> {
                val font = PDType1Font.HELVETICA
                val latin = runCatching { font.encode(m.text); true }.getOrDefault(false)
                if (latin) {
                    val (x, y) = toUserSpace(page, m.u, m.v)
                    cs.beginText()
                    cs.setFont(font, m.sizePt)
                    cs.setNonStrokingColor(Color.red(m.color), Color.green(m.color), Color.blue(m.color))
                    cs.setTextMatrix(Matrix.getRotateInstance(theta, x, y))
                    cs.showText(m.text)
                    cs.endText()
                } else {
                    // Scripts like Devanagari need proper shaping; let Android draw them as a sharp image.
                    val (bmp, wPt, hPt, ascentPt) = renderText(m.text, m.sizePt, m.color)
                    val img = LosslessFactory.createFromImage(doc, bmp)
                    bmp.recycle()
                    drawPicture(page, cs, img, m.u, m.v - ascentPt, wPt, hPt, theta)
                }
            }
            is Mark.Picture -> {
                val bmp = BitmapFactory.decodeFile(m.file.path) ?: return
                val img = LosslessFactory.createFromImage(doc, bmp)
                bmp.recycle()
                drawPicture(page, cs, img, m.u, m.v, m.w, m.h, theta)
            }
            is Mark.Stamp -> {
                val bmp = StampArt.bitmap(m.label, m.date, m.color, m.w, m.h)
                val img = LosslessFactory.createFromImage(doc, bmp)
                bmp.recycle()
                drawPicture(page, cs, img, m.u, m.v, m.w, m.h, theta)
            }
            is Mark.Replace -> Unit // drawn by drawReplacement
        }
    }

    /** Draws a retyped line where the old one was. */
    private fun drawReplacement(doc: PDDocument, page: PDPage, cs: PDPageContentStream, d: PdfText.Drawn, paper: Int, problems: MutableList<String>) {
        val r = d.run
        val theta = Math.toRadians((((page.rotation % 360) + 360) % 360).toDouble())
        if (r.cover) {
            // These letters can't be taken out, so the page colour goes over them.
            problems.add("“${r.text.take(40)}” was covered, not removed: it's part of the page's picture or a fixed drawing, so the old words are still in the file underneath.")
            val (x0, y0) = toUserSpace(page, r.box[0] - 0.5f, r.box[1] - 0.5f)
            val (x1, y1) = toUserSpace(page, r.box[2] + 0.5f, r.box[3] + 0.5f)
            cs.setNonStrokingColor(Color.red(paper), Color.green(paper), Color.blue(paper))
            cs.addRect(minOf(x0, x1), minOf(y0, y1), kotlin.math.abs(x1 - x0), kotlin.math.abs(y1 - y0))
            cs.fill()
        }
        val text = d.change.newText
        if (text.isEmpty()) return
        val rgb = r.rgb
        val font = d.font
        if (font != null) {
            var inText = false
            try {
                cs.beginText(); inText = true
                cs.setFont(font, PdfText.userSize(r))
                cs.setNonStrokingColor((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
                cs.setTextMatrix(PdfText.matrixFor(r))
                cs.showText(text)
                cs.endText(); inText = false
                if (!d.usedOwnFont) problems.add("“${text.take(40)}” uses ${font.name}, the closest standard font, because the page's own font isn't in the file or lacks some of those letters.")
                return
            } catch (e: Exception) {
                if (inText) runCatching { cs.endText() }
            }
        }
        // No font can show these letters, so Android draws them as a sharp picture.
        val (bmp, wPt, hPt, ascentPt) = renderText(text, r.size, 0xFF000000.toInt() or rgb)
        val img = LosslessFactory.createFromImage(doc, bmp)
        bmp.recycle()
        drawPicture(page, cs, img, r.baseX, r.baseY - ascentPt, wPt, hPt, theta)
    }

    /** Draws [img] so it fills the on-screen rectangle (u, v, w, h) upright, whatever the page's turn. */
    private fun drawPicture(page: PDPage, cs: PDPageContentStream, img: PDImageXObject, u: Float, v: Float, w: Float, h: Float, theta: Double) {
        val (x, y) = toUserSpace(page, u, v + h) // bottom-left of the picture as seen
        val m = Matrix.getRotateInstance(theta, x, y)
        m.scale(w, h)
        cs.drawImage(img, m)
    }

    private data class TextImage(val bmp: Bitmap, val wPt: Float, val hPt: Float, val ascentPt: Float)

    private fun renderText(text: String, sizePt: Float, color: Int): TextImage {
        val scale = 4f // 4 pixels per point is about 288 dpi
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = sizePt * scale
            typeface = Typeface.SANS_SERIF
        }
        val fm = paint.fontMetrics
        val wPx = max(1, paint.measureText(text).roundToInt() + 2)
        val hPx = max(1, (fm.descent - fm.ascent).roundToInt() + 2)
        val bmp = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawText(text, 1f, -fm.ascent + 1, paint)
        return TextImage(bmp, wPx / scale, hPx / scale, (-fm.ascent + 1) / scale)
    }
}
