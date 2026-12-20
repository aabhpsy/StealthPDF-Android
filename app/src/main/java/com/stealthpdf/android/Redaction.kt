package com.stealthpdf.android

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ScrollView
import com.stealthpdf.core.DetailKind
import com.stealthpdf.core.PersonalDetails
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Redaction that really removes. Each page with something to remove is drawn, black boxes are burned
 * into the picture, and the page is replaced by that picture, so the words under the boxes are gone
 * from the file rather than covered. Comments, bookmarks and form fields that hold the words go too,
 * and the copy is read back to check. Idea borrowed from Darkline; no code copied.
 */
object Redaction {

    /** One thing found: its page, kind, text, and boxes as fractions of the page as shown (top-left origin). */
    class Match(val page: Int, val kind: DetailKind, val text: String, val boxes: List<RectF>)

    class Result(val pages: Int, val areas: Int)

    private const val DPI = 200f
    private val RC = COSName.getPDFName("RC")
    private val SUBJ = COSName.getPDFName("Subj")
    private val POPUP = COSName.getPDFName("Popup")
    private val WIDGET = COSName.getPDFName("Widget")
    private val CO = COSName.getPDFName("CO")
    private val TU = COSName.getPDFName("TU")
    private val OPT = COSName.getPDFName("Opt")
    private val XFA = COSName.getPDFName("XFA")
    private val PIECE_INFO = COSName.getPDFName("PieceInfo")
    private val MARK_INFO = COSName.getPDFName("MarkInfo")
    private val STRUCT_PARENTS = COSName.getPDFName("StructParents")
    private val STRUCT_TREE_ROOT = COSName.getPDFName("StructTreeRoot")
    private val JAVA_SCRIPT = COSName.getPDFName("JavaScript")
    private val EMBEDDED_FILES = COSName.getPDFName("EmbeddedFiles")
    private val OPEN_ACTION = COSName.getPDFName("OpenAction")
    private val ACRO_FORM = COSName.getPDFName("AcroForm")
    private val OUTLINES = COSName.getPDFName("Outlines")
    private val RECT = COSName.getPDFName("Rect")
    private val N_NEXT = COSName.getPDFName("Next")
    private val N_FIRST = COSName.getPDFName("First")
    private val N_TITLE = COSName.getPDFName("Title")
    private val N_URI = COSName.getPDFName("URI")
    private val N_FIELDS = COSName.getPDFName("Fields")
    private val N_DV = COSName.getPDFName("DV")
    private val N_AP = COSName.getPDFName("AP")
    private val N_T = COSName.getPDFName("T")
    private val N_A = COSName.getPDFName("A")
    private val N_AA = COSName.getPDFName("AA")
    private val N_CONTENTS = COSName.getPDFName("Contents")
    private val N_FORM = COSName.getPDFName("Form")
    private val N_V = COSName.getPDFName("V")
    private const val MAX_SIDE_PX = 4000f

    // ── Finding ──────────────────────────────────────────────────────────────────────────────

    fun find(file: File, kinds: Set<DetailKind>, words: List<String>, cancelled: () -> Boolean = { false }): List<Match> {
        val found = ArrayList<Match>()
        PdfOps.open(file).use { doc ->
            for (i in 0 until doc.numberOfPages) {
                if (cancelled()) break
                val (pw, ph) = PdfOps.displaySize(doc.getPage(i))
                if (pw <= 0f || ph <= 0f) continue
                val page = doc.getPage(i)
                val (text, boxes) = readPage(doc, i, page.rotation)
                for (hit in PersonalDetails.find(text, kinds, words)) {
                    val rects = lines(boxes, hit.start, hit.end).mapNotNull { fraction(it, pw, ph) }
                    // Text outside the visible area has no box; its page is still redrawn, which removes it.
                    found += Match(i, hit.kind, text.substring(hit.start, hit.end), rects)
                }
                // Form values and comment text aren't part of the page's text: look at them too, and
                // cover the whole box they're drawn in.
                val annots = page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray
                if (annots != null) for (j in 0 until annots.size()) {
                    val a = annots.getObject(j) as? COSDictionary ?: continue
                    val value = annotationText(a) ?: continue
                    val hits = PersonalDetails.find(value, kinds, words)
                    if (hits.isEmpty()) continue
                    val r = (a.getDictionaryObject(RECT) as? COSArray)?.toFloatArray()
                    val box = if (r != null && r.size == 4) {
                        val d = PdfOps.toDisplayRect(page, floatArrayOf(min(r[0], r[2]), min(r[1], r[3]), Math.abs(r[2] - r[0]), Math.abs(r[3] - r[1])))
                        fraction(RectF(d[0], d[1], d[2], d[3]), pw, ph)
                    } else null
                    for (hit in hits) found += Match(i, hit.kind, value.substring(hit.start, hit.end), listOfNotNull(box))
                }
            }
        }
        return found
    }

    // What a form box or comment holds as text: a field's value, or a comment's words.
    private fun annotationText(a: COSDictionary): String? {
        if (a.getCOSName(COSName.SUBTYPE) == WIDGET) {
            var f: COSDictionary? = a
            var depth = 0
            while (f != null && depth++ < 16) {
                (f.getDictionaryObject(N_V) as? COSString)?.let { return it.string }
                f = f.getDictionaryObject(COSName.PARENT) as? COSDictionary
            }
            return null
        }
        return (a.getDictionaryObject(N_CONTENTS) as? COSString)?.string
    }

    // The page's text, and for each character its box in points on the page as shown (NaN for added spaces).
    private fun readPage(doc: PDDocument, index: Int, rotation: Int): Pair<String, FloatArray> {
        val sb = StringBuilder()
        var boxes = FloatArray(1024)
        var n = 0
        fun add(ch: Char, l: Float, t: Float, r: Float, b: Float) {
            if (4 * n + 4 > boxes.size) boxes = boxes.copyOf(boxes.size * 2)
            sb.append(ch); boxes[4 * n] = l; boxes[4 * n + 1] = t; boxes[4 * n + 2] = r; boxes[4 * n + 3] = b; n++
        }
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                for (p in textPositions ?: return) {
                    val u = p.unicode ?: continue
                    // Tall enough for capitals and tails (g, p, @), even when the font reports no height.
                    val h = max(p.heightDir, p.fontSizeInPt * 0.75f)
                    val upright = (((p.dir - rotation).roundToInt() % 360) + 360) % 360 == 0
                    if (upright) {
                        for (ch in u) add(ch, p.x, p.y - h, p.x + p.widthDirAdj, p.y + h * 0.35f)
                    } else {
                        // Turned on screen (side labels, rotated headers): a square around the glyph.
                        val sz = max(h, p.fontSizeInPt)
                        for (ch in u) add(ch, p.x - sz, p.y - sz, p.x + sz, p.y + sz)
                    }
                }
            }
            override fun writeWordSeparator() { add(' ', Float.NaN, Float.NaN, Float.NaN, Float.NaN) }
            override fun writeLineSeparator() { add(' ', Float.NaN, Float.NaN, Float.NaN, Float.NaN) }
        }
        stripper.sortByPosition = true
        stripper.startPage = index + 1
        stripper.endPage = index + 1
        stripper.getText(doc)
        return Pair(sb.toString(), boxes.copyOf(4 * n))
    }

    // One box per line the match covers, from the character boxes.
    private fun lines(b: FloatArray, start: Int, end: Int): List<RectF> {
        val out = ArrayList<RectF>()
        var cur: RectF? = null
        for (i in start until min(end, b.size / 4)) {
            if (b[4 * i].isNaN()) continue
            val c = RectF(min(b[4 * i], b[4 * i + 2]), min(b[4 * i + 1], b[4 * i + 3]), max(b[4 * i], b[4 * i + 2]), max(b[4 * i + 1], b[4 * i + 3]))
            val u = cur
            if (u != null) {
                val h = max(u.height(), c.height())
                if (Math.abs(u.centerY() - c.centerY()) < h * 0.5f) { u.union(c); continue }
                out += u
            }
            cur = c
        }
        cur?.let { out += it }
        return out
    }

    // Points to fractions of the page, with a little room around; null when nothing of it shows.
    private fun fraction(r: RectF, pw: Float, ph: Float): RectF? {
        val pad = max(0.5f, r.height() * 0.08f)
        val l = max(0f, r.left - 1f); val rr = min(pw, r.right + 1f)
        val t = max(0f, r.top - pad); val bb = min(ph, r.bottom + pad)
        if (rr <= l || bb <= t) return null
        return RectF(l / pw, t / ph, rr / pw, bb / ph)
    }

    // ── Removing ─────────────────────────────────────────────────────────────────────────────

    /** Writes [dest] from [src] with every chosen match removed, then reads it back to check. */
    fun apply(src: File, dest: File, chosen: List<Match>, hiddenDetails: Boolean): Result {
        val byPage = chosen.groupBy { it.page }.mapValues { e -> e.value.flatMap { it.boxes } }
        val texts = chosen.map { it.text }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
        var areas = 0
        PdfPages(src).use { renderer ->
            PdfOps.open(src).use { doc ->
                if (doc.isEncrypted) doc.setAllSecurityToBeRemoved(true)
                // Settings a page takes from the page tree go onto the page itself, and off the tree,
                // so a redrawn page's old resources can't stay reachable from there.
                for (p in doc.pages) {
                    p.mediaBox = p.mediaBox; p.cropBox = p.cropBox; p.rotation = p.rotation
                    p.resources = p.resources ?: PDResources()
                }
                val tree = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
                for (p in doc.pages) {
                    var parent = p.cosObject.getDictionaryObject(COSName.PARENT) as? COSDictionary
                    while (parent != null && tree.add(parent)) parent = parent.getDictionaryObject(COSName.PARENT) as? COSDictionary
                }
                for (node in tree) for (k in listOf(COSName.RESOURCES, COSName.MEDIA_BOX, COSName.CROP_BOX, COSName.ROTATE)) node.removeItem(k)

                val dropped = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
                val oldResources = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
                for ((index, boxes) in byPage) {
                    redraw(doc, renderer, index, boxes, dropped, oldResources)
                    areas += chosen.count { it.page == index }
                }
                var pages = byPage.size
                // Pages sharing resources with a redrawn page keep only what they draw; one whose
                // drawing can't be read is redrawn too, without boxes.
                if (byPage.isNotEmpty()) for (i in 0 until doc.numberOfPages) {
                    if (i in byPage) continue
                    val page = doc.getPage(i)
                    if (!keepOnlyUsed(page) && shares(page, oldResources)) { redraw(doc, renderer, i, emptyList(), dropped, oldResources); pages++; continue }
                    // A comment's drawn look that borrows a redrawn page's resources loses its look.
                    (page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { a ->
                        for (j in 0 until a.size()) (a.getObject(j) as? COSDictionary)?.let { an ->
                            if (borrowsOld(an.getDictionaryObject(N_AP), oldResources, 0)) an.removeItem(N_AP)
                        }
                    }
                }

                val skip = byPage.keys
                cleanAnnotations(doc, texts, skip)
                cleanForm(doc, dropped, texts)
                cleanOutlines(doc, texts)
                val catalog = doc.documentCatalog.cosObject
                if (pages > 0) {
                    catalog.removeItem(STRUCT_TREE_ROOT)
                    catalog.removeItem(MARK_INFO)
                    for (p in doc.pages) p.cosObject.removeItem(STRUCT_PARENTS)
                }
                val info = doc.documentInformation.cosObject
                if (hiddenDetails) {
                    for (k in info.keySet().toList()) info.removeItem(k)
                    catalog.removeItem(COSName.METADATA)
                    (catalog.getDictionaryObject(COSName.NAMES) as? COSDictionary)?.let {
                        it.removeItem(EMBEDDED_FILES); it.removeItem(JAVA_SCRIPT)
                    }
                    catalog.removeItem(OPEN_ACTION)
                    catalog.removeItem(N_AA)
                    catalog.removeItem(PIECE_INFO)
                    catalog.removeItem(COSName.getPDFName("AF"))
                    for (p in doc.pages) {
                        p.cosObject.removeItem(N_AA)
                        val pa = p.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: continue
                        for (j in pa.size() - 1 downTo 0)
                            if ((pa.getObject(j) as? COSDictionary)?.getCOSName(COSName.SUBTYPE) == COSName.getPDFName("FileAttachment")) pa.remove(j)
                    }
                } else {
                    for (k in info.keySet().toList())
                        if (containsAny((info.getDictionaryObject(k) as? COSString)?.string, texts)) info.removeItem(k)
                    (catalog.getDictionaryObject(COSName.METADATA) as? com.tom_roush.pdfbox.cos.COSStream)?.let { xmp ->
                        val text = runCatching { xmp.createInputStream().use { String(it.readBytes(), Charsets.UTF_8) } }.getOrDefault("")
                        if (containsAny(text, texts)) catalog.removeItem(COSName.METADATA)
                    }
                }
                doc.save(dest)
                if (!check(dest, byPage.keys, texts)) {
                    dest.delete()
                    throw IllegalStateException("The redacted copy was read back and some removed text was still in it, so it wasn't saved. Please report this on GitHub, without sharing the PDF.")
                }
                return Result(pages, areas)
            }
        }
    }

    private fun redraw(doc: PDDocument, renderer: PdfPages, index: Int, boxes: List<RectF>,
                       dropped: MutableSet<COSDictionary>, oldResources: MutableSet<COSBase>) {
        val page = doc.getPage(index)
        val (dw, dh) = PdfOps.displaySize(page)
        var widthPx = dw * DPI / 72f
        val longest = max(dw, dh) * DPI / 72f
        if (longest > MAX_SIDE_PX) widthPx *= MAX_SIDE_PX / longest
        val bmp = renderer.render(index, max(1, widthPx.roundToInt()))
        // Our own copy to draw on (the renderer keeps its pictures for reuse).
        val pic = bmp.copy(Bitmap.Config.ARGB_8888, true)
        try {
            val canvas = Canvas(pic)
            val black = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
            for (f in boxes) canvas.drawRect(f.left * pic.width, f.top * pic.height, f.right * pic.width, f.bottom * pic.height, black)

            // Remember what the page had: its form boxes leave the form, and its resources are watched.
            (page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { a ->
                for (j in 0 until a.size()) (a.getObject(j) as? COSDictionary)?.let { dropped += it }
            }
            (page.cosObject.getDictionaryObject(COSName.RESOURCES) as? COSDictionary)?.let { res ->
                oldResources += res
                (res.getDictionaryObject(COSName.XOBJECT) as? COSDictionary)?.let { xo ->
                    oldResources += xo
                    for (k in xo.keySet()) xo.getDictionaryObject(k)?.let { oldResources += it }
                }
            }

            pic.setHasAlpha(false)   // no see-through mask needed: the page is solid
            val jpeg = JPEGFactory.createFromImage(doc, pic, 0.9f)
            val lossless = LosslessFactory.createFromImage(doc, pic)
            // Lossless keeps text crisp; JPEG only when it saves a good deal (photos and scans).
            val img = if (jpeg.cosObject.length < lossless.cosObject.length * 0.6) jpeg else lossless

            // Everything the page had goes; it becomes one picture, upright, the size it showed at.
            val cos = page.cosObject
            for (k in cos.keySet().toList()) if (k != COSName.TYPE && k != COSName.PARENT) cos.removeItem(k)
            page.mediaBox = PDRectangle(dw, dh)
            page.cropBox = PDRectangle(dw, dh)
            page.rotation = 0
            page.resources = PDResources()
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, false).use { it.drawImage(img, 0f, 0f, dw, dh) }
        } finally {
            pic.recycle()
        }
    }

    // Gives the page its own resources with only the pictures and drawings it uses. False when its
    // drawing couldn't be read (then nothing changes).
    private fun keepOnlyUsed(page: PDPage): Boolean {
        val res = page.cosObject.getDictionaryObject(COSName.RESOURCES) as? COSDictionary ?: return true
        val xo = res.getDictionaryObject(COSName.XOBJECT) as? COSDictionary ?: return true
        val used = HashSet<COSName>()
        try {
            val parser = PDFStreamParser(page)
            parser.parse()
            var last: Any? = null
            for (t in parser.tokens) {
                if (t is Operator && t.name == "Do" && last is COSName) used += last
                last = t
            }
        } catch (e: Exception) {
            return false
        }
        // Old files let a drawing without resources of its own use the page's; leave those pages be.
        for (k in used) {
            val f = xo.getDictionaryObject(k) as? COSDictionary ?: continue
            // A drawing using the page's own resources would keep everything in them reachable.
            if (f.getCOSName(COSName.SUBTYPE) == N_FORM && (!f.containsKey(COSName.RESOURCES) || f.getDictionaryObject(COSName.RESOURCES) === res)) return false
        }
        val own = COSDictionary()
        for (k in res.keySet()) if (k != COSName.XOBJECT) own.setItem(k, res.getItem(k))
        val ownX = COSDictionary()
        for (k in xo.keySet()) if (k in used) ownX.setItem(k, xo.getItem(k))
        own.setItem(COSName.XOBJECT, ownX)
        page.cosObject.setItem(COSName.RESOURCES, own)
        return true
    }

    private fun borrowsOld(ap: COSBase?, old: Set<COSBase>, depth: Int): Boolean {
        if (ap !is COSDictionary || depth > 3) return false
        val res = ap.getDictionaryObject(COSName.RESOURCES)
        if (res != null && (res in old || (res as? COSDictionary)?.getDictionaryObject(COSName.XOBJECT) in old)) return true
        return ap.keySet().any { borrowsOld(ap.getDictionaryObject(it), old, depth + 1) }
    }

    private fun shares(page: PDPage, old: Set<COSBase>): Boolean {
        val res = page.cosObject.getDictionaryObject(COSName.RESOURCES) as? COSDictionary ?: return false
        if (res in old) return true
        val xo = res.getDictionaryObject(COSName.XOBJECT) as? COSDictionary ?: return false
        return xo in old || xo.keySet().any { xo.getDictionaryObject(it) in old }
    }

    // Comments on kept pages that quote a removed word go (and their pop-ups).
    private fun cleanAnnotations(doc: PDDocument, texts: List<String>, skip: Set<Int>) {
        if (texts.isEmpty()) return
        for (i in 0 until doc.numberOfPages) {
            if (i in skip) continue
            val annots = doc.getPage(i).cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: continue
            val gone = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
            for (j in 0 until annots.size()) {
                val a = annots.getObject(j) as? COSDictionary ?: continue
                if (a.getCOSName(COSName.SUBTYPE) != WIDGET && quotes(a, texts)) {
                    gone += a
                    (a.getDictionaryObject(POPUP) as? COSDictionary)?.let { gone += it }
                }
            }
            for (j in annots.size() - 1 downTo 0) {
                val a = annots.getObject(j) as? COSDictionary ?: continue
                if (a in gone) {
                    for (k in listOf(N_CONTENTS, RC, N_T, SUBJ, POPUP, COSName.PARENT)) a.removeItem(k)
                    annots.remove(j)
                }
            }
        }
    }

    private fun quotes(a: COSDictionary, texts: List<String>): Boolean {
        for (k in listOf(N_CONTENTS, RC, N_T, SUBJ, TU))
            if (containsAny((a.getDictionaryObject(k) as? COSString)?.string, texts)) return true
        val act = a.getDictionaryObject(N_A) as? COSDictionary
        return containsAny((act?.getDictionaryObject(N_URI) as? COSString)?.string, texts)
    }

    // Fields whose boxes were on a redrawn page leave the form; values holding a removed word go.
    private fun cleanForm(doc: PDDocument, dropped: MutableSet<COSDictionary>, texts: List<String>) {
        val acro = doc.documentCatalog.cosObject.getDictionaryObject(ACRO_FORM) as? COSDictionary ?: return
        acro.removeItem(XFA)
        (acro.getDictionaryObject(N_FIELDS) as? COSArray)?.let { prune(it, dropped, texts, 0) }
        (acro.getDictionaryObject(CO) as? COSArray)?.let { co ->
            for (j in co.size() - 1 downTo 0) if ((co.getObject(j) as? COSDictionary) in dropped) co.remove(j)
        }
    }

    private fun prune(arr: COSArray, dropped: MutableSet<COSDictionary>, texts: List<String>, depth: Int) {
        if (depth > 32) return
        for (j in arr.size() - 1 downTo 0) {
            val f = arr.getObject(j) as? COSDictionary ?: continue
            if (f in dropped) { clear(f); arr.remove(j); continue }
            (f.getDictionaryObject(COSName.KIDS) as? COSArray)?.let { kids ->
                prune(kids, dropped, texts, depth + 1)
                if (kids.size() == 0) { dropped += f; clear(f); arr.remove(j); return@let }
            }
            if (f !in dropped) {
                var cleared = false
                for (k in listOf(N_V, N_DV, OPT))
                    if (holds(f.getDictionaryObject(k), texts)) { f.removeItem(k); cleared = true }
                if (containsAny((f.getDictionaryObject(TU) as? COSString)?.string, texts)) f.removeItem(TU)
                if (cleared) {
                    f.removeItem(N_AP)
                    (f.getDictionaryObject(COSName.KIDS) as? COSArray)?.let { ks ->
                        for (x in 0 until ks.size()) (ks.getObject(x) as? COSDictionary)?.removeItem(N_AP)
                    }
                }
            }
        }
    }

    private fun clear(f: COSDictionary) {
        for (k in listOf(N_V, N_DV, COSName.KIDS, COSName.PARENT, N_AP)) f.removeItem(k)
    }

    private fun holds(item: COSBase?, texts: List<String>): Boolean = when (item) {
        is COSString -> containsAny(item.string, texts)
        is COSArray -> (0 until item.size()).any { holds(item.getObject(it), texts) }
        else -> false
    }

    // Bookmark titles keep their place but lose the removed words; links to them go.
    private fun cleanOutlines(doc: PDDocument, texts: List<String>) {
        if (texts.isEmpty()) return
        val root = doc.documentCatalog.cosObject.getDictionaryObject(OUTLINES) as? COSDictionary ?: return
        val seen = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
        val stack = ArrayDeque<COSDictionary>()
        (root.getDictionaryObject(N_FIRST) as? COSDictionary)?.let { stack.addLast(it) }
        while (stack.isNotEmpty() && seen.size < 100_000) {
            val item = stack.removeAt(stack.lastIndex)
            if (!seen.add(item)) continue
            val title = (item.getDictionaryObject(N_TITLE) as? COSString)?.string
            if (containsAny(title, texts)) {
                var t = title!!
                for (x in texts) t = t.replace(x, "[removed]", ignoreCase = true)
                item.setString(N_TITLE, t)
            }
            val act = item.getDictionaryObject(N_A) as? COSDictionary
            if (containsAny((act?.getDictionaryObject(N_URI) as? COSString)?.string, texts)) item.removeItem(N_A)
            (item.getDictionaryObject(N_NEXT) as? COSDictionary)?.let { stack.addLast(it) }
            (item.getDictionaryObject(N_FIRST) as? COSDictionary)?.let { stack.addLast(it) }
        }
    }

    // Reads the copy back: redrawn pages have no text at all, and no property or comment quotes a removed word.
    private fun check(dest: File, redrawn: Set<Int>, texts: List<String>): Boolean = try {
        PdfOps.open(dest).use { doc ->
            for (p in redrawn) {
                if (p >= doc.numberOfPages) continue
                val s = PDFTextStripper().apply { startPage = p + 1; endPage = p + 1 }.getText(doc)
                if (s.isNotBlank()) return false
            }
            val info = doc.documentInformation.cosObject
            if (info.keySet().any { containsAny((info.getDictionaryObject(it) as? COSString)?.string, texts) }) return false
            for (page in doc.pages) {
                val annots = page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: continue
                for (j in 0 until annots.size()) {
                    val a = annots.getObject(j) as? COSDictionary ?: continue
                    if (a.getCOSName(COSName.SUBTYPE) != WIDGET && quotes(a, texts)) return false
                }
            }
            true
        }
    } catch (e: Exception) {
        throw IllegalStateException("The redacted copy couldn't be read back to check it, so it wasn't saved.", e)
    }

    private fun containsAny(value: String?, texts: List<String>): Boolean =
        value != null && texts.any { value.contains(it, ignoreCase = true) }
}

/** Asks what to look for, shows what was found, and saves a redacted copy in the library. */
fun Activity.redactDialog(f: File, done: (File?) -> Unit) {
    val pad = dp(20)
    val box = vbox(pad)
    box.addView(label("Find words and personal details to remove for good. They're taken out of the file, not just covered, and saved as a copy.", 14f))
    val words = EditText(this).apply {
        hint = "Words or names to remove (comma separated)"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    }
    box.addView(words)
    val kinds = listOf(
        Triple(DetailKind.EMAIL, "Email addresses", true), Triple(DetailKind.PHONE, "Phone numbers", true),
        Triple(DetailKind.CARD, "Card numbers", true), Triple(DetailKind.BANK_ACCOUNT, "Bank account numbers (IBAN)", true),
        Triple(DetailKind.DATE, "Dates", false), Triple(DetailKind.WEB_ADDRESS, "Web addresses", false))
    val checks = kinds.map { (_, text, on) -> CheckBox(this).apply { this.text = text; isChecked = on }.also { box.addView(it) } }
    AlertDialog.Builder(this)
        .setTitle("Redact")
        .setView(ScrollView(this).apply { addView(box) })
        .setPositiveButton("Find") { _, _ ->
            val chosen = kinds.indices.filter { checks[it].isChecked }.map { kinds[it].first }.toMutableSet()
            val typed = words.text.toString().split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (typed.isNotEmpty()) chosen += DetailKind.WORDS
            if (chosen.isEmpty()) { toast("Type some words or tick a kind of detail first."); done(null); return@setPositiveButton }
            busy("Searching the pages…", { Redaction.find(f, chosen, typed) }) { r ->
                r.onFailure { info("Couldn't search this PDF", it.friendly()); done(null) }
                r.onSuccess { found -> pickAndRedact(f, found, done) }
            }
        }
        .setNegativeButton("Cancel") { _, _ -> done(null) }
        .setOnCancelListener { done(null) }
        .show()
}

private fun Activity.pickAndRedact(f: File, found: List<Redaction.Match>, done: (File?) -> Unit) {
    if (found.isEmpty()) {
        info("Nothing found", "Nothing matched. Scanned pages need Make text searchable first, so their words can be found.")
        done(null); return
    }
    val labels = found.map { m ->
        val t = m.text.replace('\n', ' ')
        "Page ${m.page + 1} · ${m.kind.label} · ${if (t.length > 40) t.take(18) + "…" + t.takeLast(18) else t}"
    }.toTypedArray()
    val checked = BooleanArray(found.size) { true }
    val pages = found.map { it.page }.distinct().size
    AlertDialog.Builder(this)
        .setTitle("Remove ${found.size} on $pages page${if (pages == 1) "" else "s"}?")
        .setMultiChoiceItems(labels, checked) { _, which, on -> checked[which] = on }
        .setPositiveButton("Remove and save copy") { _, _ ->
            val chosen = found.filterIndexed { i, _ -> checked[i] }
            if (chosen.isEmpty()) { toast("Nothing was ticked, so no copy was saved."); done(null); return@setPositiveButton }
            busy("Redacting…", {
                // Built and checked outside the library first, so an unchecked copy never lands there.
                val temp = File(cacheDir, "redact-${System.nanoTime()}.pdf")
                try {
                    val r = Redaction.apply(f, temp, chosen, hiddenDetails = true)
                    val out = DocStore.newFile(this, f.nameWithoutExtension + " (redacted)")
                    try { temp.copyTo(out, overwrite = true) } catch (e: Throwable) { out.delete(); throw e }
                    Pair(r, out)
                } finally {
                    temp.delete()
                }
            }) { res ->
                res.onSuccess { (r, out) ->
                    info("Redacted copy saved",
                        "Removed ${r.areas} area${if (r.areas == 1) "" else "s"} on ${r.pages} page${if (r.pages == 1) "" else "s"} and saved \"${out.nameWithoutExtension}\". " +
                            "The copy was read back and no text is left on those pages. Those pages are now pictures, so their text can't be copied. " +
                            "Author, attached files and scripts were taken out too. The original is unchanged.")
                    done(out)
                }.onFailure { info("Couldn't redact this PDF", it.friendly()); done(null) }
            }
        }
        .setNegativeButton("Cancel") { _, _ -> done(null) }
        .setOnCancelListener { done(null) }
        .show()
}
