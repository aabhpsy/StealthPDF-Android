package com.stealthpdf.android

import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDSimpleFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.pdmodel.font.PDVectorFont
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.util.Vector
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Finds lines of text already on a page and changes them.
 *
 * A line is found from the page's own drawing commands. Changing it takes those
 * commands' letters out of the page (along with any copy of the words kept for
 * screen readers) and draws the new words in the same place, in the page's own font
 * when it has every letter, or else in the closest standard font. Lines inside a
 * fixed drawing, or words that are part of a scanned picture, can only be covered.
 */
object PdfText {

    /** One editable line, in displayed page points (top-left origin). */
    class Run(
        val index: Int,
        val text: String,
        /** left, top, right, bottom */
        val box: FloatArray,
        /** Baseline start, in displayed page points. */
        val baseX: Float,
        val baseY: Float,
        /** Font size in page points. */
        val size: Float,
        /** Text colour as 0xRRGGBB. */
        val rgb: Int,
        val fontLabel: String,
        /** True when the letters come from a drawing we can't change, so new words cover them. */
        val cover: Boolean,
        internal val ops: Set<Int>,
        internal val font: PDFont?,
        internal val origin: FloatArray, // user space x, y
        internal val dir: FloatArray,    // unit vector along the baseline, user space
        internal val up: FloatArray,     // unit vector up, user space
    ) {
        /** A copy for the screen, without links into the document it came from. */
        fun forScreen() = Run(index, text, box, baseX, baseY, size, rgb, fontLabel, cover, emptySet(), null, origin, dir, up)
    }

    private class Glyph(
        val op: Int, val ch: String, val x0: Float, val y0: Float, val x1: Float,
        val size: Float, val font: PDFont?, val rgb: Int, val visible: Boolean, val flat: Boolean,
        val ux: FloatArray, val dir: FloatArray, val up: FloatArray,
    )

    /** What a removed text operator turns into: spacing that moves on just as far. */
    private class ShowOp(val name: String, val operands: List<COSBase>, val advance: Float, val fontSize: Float, val hScale: Float)

    private class Scan(page: PDPage, private val pageIndex: Int) : PDFTextStripper() {
        val glyphs = ArrayList<Glyph>()
        val shows = HashMap<Int, ShowOp>()
        private val box = page.cropBox
        private val rot = ((page.rotation % 360) + 360) % 360
        private var depth = 0
        private var count = -1
        private var topName = ""
        /** The command that was cut short by the glyph limit, if any. */
        var cutOp: Int? = null

        init { startPage = pageIndex + 1; endPage = pageIndex + 1 }

        override fun processOperator(operator: Operator, operands: MutableList<COSBase>?) {
            depth++
            val top = depth == 1
            if (top) { count++; topName = operator.name }
            val name = operator.name
            val showing = top && name in SHOW_OPS
            val before = if (showing && (name == "Tj" || name == "TJ")) runCatching { textMatrix.clone() }.getOrNull() else null
            try {
                super.processOperator(operator, operands)
            } finally {
                depth--
            }
            if (showing) {
                val start = before ?: runCatching { textLineMatrix.clone() }.getOrNull()
                val end = runCatching { textMatrix.clone() }.getOrNull()
                val ts = graphicsState.textState
                if (start != null && end != null) {
                    val a = start.scaleX; val b = start.shearY
                    val de = end.translateX - start.translateX
                    val df = end.translateY - start.translateY
                    val n2 = a * a + b * b
                    val tx = if (n2 > 1e-9f) (de * a + df * b) / n2 else 0f
                    shows[count] = ShowOp(name, ArrayList(operands ?: emptyList()), tx, ts.fontSize, ts.horizontalScaling / 100f)
                }
            }
        }

        override fun showGlyph(trm: Matrix, font: PDFont?, code: Int, unicode: String?, displacement: Vector) {
            if (glyphs.size >= MAX_GLYPHS) { if (cutOp == null) cutOp = count; return }
            val op = if (depth >= 1 && topName in SHOW_OPS) count else -1
            val mode = runCatching { graphicsState.textState.renderingMode }.getOrNull()
            val visible = mode != RenderingMode.NEITHER && mode != RenderingMode.NEITHER_CLIP
            val rgb = runCatching {
                (if (mode == RenderingMode.STROKE) graphicsState.strokingColor else graphicsState.nonStrokingColor).toRGB()
            }.getOrDefault(0)
            val ox = trm.translateX; val oy = trm.translateY
            val ex = displacement.x * trm.scaleX + ox
            val ey = displacement.x * trm.shearY + oy
            val upx = trm.shearX; val upy = trm.scaleY
            val size = hypot(upx, upy)
            val adv = hypot(ex - ox, ey - oy)
            val dirx = if (adv > 1e-4f) (ex - ox) / adv else trm.scaleX / max(1e-6f, hypot(trm.scaleX, trm.shearY))
            val diry = if (adv > 1e-4f) (ey - oy) / adv else trm.shearY / max(1e-6f, hypot(trm.scaleX, trm.shearY))
            val (dx0, dy0) = toDisplay(ox, oy)
            val (dx1, dy1) = toDisplay(ex, ey)
            val (dux, duy) = toDisplay(ox + upx, oy + upy)
            // Offered only when it reads left to right, upright, on screen.
            // Type 3 and vertical fonts don't measure the usual way, so their lines aren't offered.
            val plain = font != null && font !is PDType3Font && !font.isVertical
            val flat = plain && size > 0.5f && dx1 >= dx0 - 0.01f && abs(dy1 - dy0) <= 0.05f * size && (dy0 - duy) > 0.8f * size && abs(dux - dx0) < 0.3f * size
            glyphs.add(Glyph(op, unicode ?: "�", dx0, dy0, dx1, size, font, rgb, visible, flat,
                floatArrayOf(ox, oy), floatArrayOf(dirx, diry), floatArrayOf(upx / max(size, 1e-6f), upy / max(size, 1e-6f))))
        }

        /** User space to the page as shown (points, top-left origin). */
        fun toDisplay(x: Float, y: Float): Pair<Float, Float> {
            val llx = box.lowerLeftX; val lly = box.lowerLeftY; val w = box.width; val h = box.height
            return when (rot) {
                90 -> Pair(y - lly, x - llx)
                180 -> Pair(w - (x - llx), y - lly)
                270 -> Pair(h - (y - lly), w - (x - llx))
                else -> Pair(x - llx, lly + h - y)
            }
        }
    }

    private val SHOW_OPS = setOf("Tj", "TJ", "'", "\"")
    /** Enough for any real page; a page built to stall the app stops here. */
    private const val MAX_GLYPHS = 60_000

    private class Scanned(val runs: List<Run>, val shows: Map<Int, ShowOp>)

    private fun scan(doc: PDDocument, pageIndex: Int): Scanned {
        val page = doc.getPage(pageIndex)
        val s = Scan(page, pageIndex)
        s.getText(doc)
        // A line whose command was cut short would lose its unseen words, so it isn't offered.
        val cut = s.cutOp
        return Scanned(group(s.glyphs).filter { cut == null || cut !in it.ops }.mapIndexed { i, r ->
            Run(i, r.text, r.box, r.baseX, r.baseY, r.size, r.rgb, r.fontLabel, r.cover, r.ops, r.font, r.origin, r.dir, r.up)
        }, s.shows)
    }

    /** The page's editable lines. Lines the app can't place reliably are left out. */
    fun runs(doc: PDDocument, pageIndex: Int): List<Run> = scan(doc, pageIndex).runs

    private fun group(glyphs: List<Glyph>): List<Run> {
        // 1. Consecutive letters on one baseline make a line piece.
        val pieces = ArrayList<MutableList<Glyph>>()
        var cur: MutableList<Glyph>? = null
        for (g in glyphs) {
            val last = cur?.lastOrNull()
            val joins = last != null && abs(g.y0 - last.y0) < 0.3f * last.size && abs(g.size - last.size) < 0.2f * last.size &&
                g.x0 - last.x1 > -0.5f * last.size && g.x0 - last.x1 < 1.5f * last.size && g.visible == last.visible
            if (joins) cur!!.add(g) else { cur = arrayListOf(g); pieces.add(cur) }
        }
        // 2. Pieces drawn by the same command belong together, so a command is changed whole.
        val parent = IntArray(pieces.size) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        val byOp = HashMap<Int, Int>()
        pieces.forEachIndexed { i, p ->
            for (g in p) if (g.op >= 0) {
                val other = byOp[g.op]
                if (other == null) byOp[g.op] = i else parent[find(i)] = find(other)
            }
        }
        val groups = LinkedHashMap<Int, MutableList<Glyph>>()
        pieces.forEachIndexed { i, p -> groups.getOrPut(find(i)) { ArrayList() }.addAll(p) }

        val out = ArrayList<Run>()
        for (gs in groups.values) {
            if (gs.any { !it.flat }) continue
            val first = gs.first()
            // A group spanning several lines can't be retyped as one line.
            if (gs.any { abs(it.y0 - first.y0) > 0.3f * first.size }) continue
            val sorted = gs.sortedBy { it.x0 }
            val sb = StringBuilder()
            var prev: Glyph? = null
            for (g in sorted) {
                if (prev != null && g.x0 - prev.x1 > 0.25f * prev.size && !sb.endsWith(" ") && !g.ch.startsWith(" ")) sb.append(' ')
                sb.append(g.ch)
                prev = g
            }
            val text = sb.toString().trim()
            if (text.isEmpty() || '�' in text) continue
            val size = gs.map { it.size }.sorted()[gs.size / 2]
            val left = sorted.first().x0
            val right = sorted.maxOf { it.x1 }
            val base = first.y0
            val ops = gs.mapNotNull { if (it.op >= 0) it.op else null }.toSet()
            val visible = gs.any { it.visible }
            val fromForm = gs.any { it.op < 0 }
            val start = sorted.first()
            val font = first.font
            out.add(Run(
                index = out.size, text = text,
                box = floatArrayOf(left, base - 0.8f * size, right, base + 0.25f * size),
                baseX = left, baseY = base, size = size, rgb = first.rgb and 0xFFFFFF,
                fontLabel = font?.let { cleanName(it) } ?: "",
                cover = fromForm || !visible,
                ops = if (fromForm) emptySet() else ops,
                font = font, origin = start.ux, dir = start.dir, up = start.up,
            ))
        }
        // The same words drawn twice in one place (a common way to fake bold) show as one line.
        // Changing that line takes out both drawings.
        val kept = ArrayList<Run>()
        val byText = HashMap<String, MutableList<Int>>()
        for (r in out) {
            val same = byText.getOrPut(r.text) { ArrayList() }
            val i = same.firstOrNull { overlap(kept[it].box, r.box) > 0.8f } ?: -1
            if (i < 0) { same.add(kept.size); kept.add(r); continue }
            val k = kept[i]
            kept[i] = Run(k.index, k.text, k.box, k.baseX, k.baseY, k.size, k.rgb, k.fontLabel, k.cover || r.cover, k.ops + r.ops, k.font, k.origin, k.dir, k.up)
        }
        return kept.mapIndexed { i, r -> Run(i, r.text, r.box, r.baseX, r.baseY, r.size, r.rgb, r.fontLabel, r.cover, r.ops, r.font, r.origin, r.dir, r.up) }
    }

    private fun overlap(a: FloatArray, b: FloatArray): Float {
        val w = min(a[2], b[2]) - max(a[0], b[0]); val h = min(a[3], b[3]) - max(a[1], b[1])
        if (w <= 0 || h <= 0) return 0f
        val area = min((a[2] - a[0]) * (a[3] - a[1]), (b[2] - b[0]) * (b[3] - b[1]))
        return if (area <= 0) 0f else w * h / area
    }

    fun cleanName(f: PDFont): String = (f.name ?: "").substringAfter('+').ifEmpty { "Unnamed font" }

    // ---------- Changing text ----------

    /** A change asked for on screen: line [index] (which read [text]) now reads [newText]. */
    class Change(val index: Int, val text: String, val box: FloatArray, val newText: String)

    /** How a changed line gets drawn back. */
    class Drawn(
        val change: Change, val run: Run,
        /** The font to draw with, or null to draw the words as a picture. */
        val font: PDFont?, val usedOwnFont: Boolean,
    )

    /**
     * Takes the changed lines' letters out of the page. Returns what to draw back, and
     * a note for each change that couldn't be made.
     */
    fun remove(doc: PDDocument, pageIndex: Int, changes: List<Change>, problems: MutableList<String>): List<Drawn> {
        val scanned = scan(doc, pageIndex)
        val all = scanned.runs
        val drawn = ArrayList<Drawn>()
        val removeOps = HashSet<Int>()
        for (c in changes) {
            val r = all.getOrNull(c.index)?.takeIf { it.text == c.text && sameBox(it.box, c.box) }
                ?: all.firstOrNull { it.text == c.text && sameBox(it.box, c.box) }
            if (r == null) { problems.add("“${c.text.take(40)}” couldn't be changed because the page moved under it."); continue }
            removeOps.addAll(r.ops)
            val own = r.font?.takeIf { ownFontWorks(it, c.newText) }
            drawn.add(Drawn(c, r, own ?: standardFont(r.font, c.newText), own != null))
        }
        if (removeOps.isNotEmpty()) rewrite(doc, doc.getPage(pageIndex), removeOps, scanned.shows)
        return drawn
    }

    private val WORD_KEYS = listOf("ActualText", "Alt", "E").map { COSName.getPDFName(it) }

    private fun sameBox(a: FloatArray, b: FloatArray) = (0..3).all { abs(a[it] - b[it]) < 1f }

    private fun rewrite(doc: PDDocument, page: PDPage, remove: Set<Int>, shows: Map<Int, ShowOp>) {
        val parser = PDFStreamParser(page)
        parser.parse()
        val tokens = parser.tokens
        val out = ArrayList<Any>(tokens.size)
        val pending = ArrayList<Any>()
        // Open marked-content sections (index of the BDC operator in out, or -1 for BMC).
        val open = ArrayList<Int>()
        val strip = HashSet<Int>()
        var count = -1
        for (t in tokens) {
            if (t !is Operator) { pending.add(t); continue }
            count++
            val show = shows[count]
            when (t.name) {
                "BDC" -> {
                    // Only the usual "/Tag props BDC" form is touched later.
                    val usual = pending.size == 2 && pending[0] is COSName
                    out.addAll(pending); out.add(t); pending.clear()
                    open.add(if (usual) out.size - 1 else -1); continue
                }
                "BMC" -> open.add(-1)
                "EMC" -> if (open.isNotEmpty()) open.removeAt(open.size - 1)
            }
            if (count in remove && show != null && t.name == show.name) {
                // Sections around removed words may carry a copy of them for screen readers; those go too.
                open.filter { it >= 0 }.forEach { strip.add(it) }
                // Keep the pen where it was: same move, no letters.
                val k = show.fontSize * show.hScale
                val n = if (abs(k) > 1e-6f) -show.advance * 1000f / k else 0f
                if (t.name == "\"" && pending.size >= 2) {
                    out.add(pending[0]); out.add(Operator.getOperator("Tw"))
                    out.add(pending[1]); out.add(Operator.getOperator("Tc"))
                }
                if (t.name == "'" || t.name == "\"") out.add(Operator.getOperator("T*"))
                out.add(COSArray().apply { if (abs(n) > 1e-4f) add(COSFloat(n)) })
                out.add(Operator.getOperator("TJ"))
            } else {
                out.addAll(pending); out.add(t)
            }
            pending.clear()
        }
        out.addAll(pending)
        // The section stays (layers and tags keep working); only its stored copy of the words goes.
        for (i in strip) {
            if ((out[i - 2] as COSName) == COSName.getPDFName("OC")) continue
            val props = when (val p = out[i - 1]) {
                is COSDictionary -> p
                is COSName -> runCatching { page.resources?.getProperties(p)?.cosObject }.getOrNull()
                else -> null
            } ?: continue
            if (WORD_KEYS.none { props.containsKey(it) }) continue
            val copy = COSDictionary(props)
            WORD_KEYS.forEach { copy.removeItem(it) }
            out[i - 1] = copy
        }
        val stream = PDStream(doc)
        stream.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(out) }
        page.setContents(stream)
    }

    /** The page's own font, when it's in the file and has every letter of [text]. */
    private fun ownFontWorks(f: PDFont, text: String): Boolean = runCatching {
        if (f is PDType3Font || !f.isEmbedded || f.isDamaged) return false
        val bytes = f.encode(text)
        val input = ByteArrayInputStream(bytes)
        val sb = StringBuilder()
        while (input.available() > 0) {
            val code = f.readCode(input)
            val ok = when (f) {
                is PDVectorFont -> f.hasGlyph(code)
                is PDSimpleFont -> f.encoding?.getName(code)?.let { it != ".notdef" && f.hasGlyph(it) } == true
                else -> false
            }
            if (!ok) return false
            sb.append(f.toUnicode(code) ?: return false)
        }
        // The codes must read back as the typed letters, or the wrong glyphs would show.
        sb.toString() == text
    }.getOrDefault(false)

    /** The closest of the fonts every PDF reader has, or null if none can show [text]. */
    fun standardFont(orig: PDFont?, text: String): PDFont? {
        val name = orig?.let { cleanName(it) }?.lowercase() ?: ""
        val d = runCatching { orig?.fontDescriptor }.getOrNull()
        val fixed = d?.isFixedPitch == true || Regex("courier|mono|consol|typewriter").containsMatchIn(name)
        val serif = d?.isSerif == true || Regex("times|serif|georgia|cambria|garamond|book|minion|palatino|roman|baskerville|caslon").containsMatchIn(name.replace("sans", ""))
        val bold = Regex("bold|black|heavy|semibold|demi").containsMatchIn(name) || (d?.fontWeight ?: 0f) >= 600f || d?.isForceBold == true
        val italic = Regex("italic|oblique").containsMatchIn(name) || d?.isItalic == true || abs(d?.italicAngle ?: 0f) > 0.5f
        val f = when {
            fixed -> if (bold && italic) PDType1Font.COURIER_BOLD_OBLIQUE else if (bold) PDType1Font.COURIER_BOLD else if (italic) PDType1Font.COURIER_OBLIQUE else PDType1Font.COURIER
            serif -> if (bold && italic) PDType1Font.TIMES_BOLD_ITALIC else if (bold) PDType1Font.TIMES_BOLD else if (italic) PDType1Font.TIMES_ITALIC else PDType1Font.TIMES_ROMAN
            else -> if (bold && italic) PDType1Font.HELVETICA_BOLD_OBLIQUE else if (bold) PDType1Font.HELVETICA_BOLD else if (italic) PDType1Font.HELVETICA_OBLIQUE else PDType1Font.HELVETICA
        }
        return if (runCatching { f.encode(text); true }.getOrDefault(false)) f else null
    }

    /** The text matrix that puts new words on the old line's baseline, in user space. */
    fun matrixFor(r: Run): Matrix = Matrix(r.dir[0], r.dir[1], r.up[0], r.up[1], r.origin[0], r.origin[1])

    /** Font size in user space for the new words. */
    fun userSize(r: Run): Float = r.size
}
