package com.stealthpdf.android

import android.app.Activity
import android.app.AlertDialog
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.security.SecureRandom
import java.util.Collections
import java.util.IdentityHashMap

/** Which kinds of hidden information to take out. */
class HiddenOptions(
    var details: Boolean = true,      // author, title, software, dates, keywords, XMP metadata
    var attachments: Boolean = true,  // attached files and attachment comments
    var scripts: Boolean = true,      // JavaScript and actions that run or send by themselves
    var editorData: Boolean = true,   // private editor data and page thumbnails
    var comments: Boolean = false,    // notes, highlights, drawings, stamps (links and form fields stay)
)

/** What was found ([HiddenInfo.inspect]) or taken out ([HiddenInfo.clean]). */
class HiddenReport {
    var details = 0
    var attachments = 0
    var scripts = 0
    var editorData = 0
    var comments = 0
    val total get() = details + attachments + scripts + editorData + comments
    /** The copy had printing or copying limits, which an edited copy can't keep. */
    var limitsRemoved = false
}

/**
 * Remove hidden info: finds and takes out what a PDF carries without showing it, such as the
 * author's name, the making software and dates, attached files, scripts and editor leftovers,
 * before the file is shared. Works on a copy; the source is never changed. The same rules as the
 * desktop app's Tools > Remove hidden info. The idea of a "strip metadata" step comes from Darkline
 * (anomalyco/darkline); no code was copied.
 */
object HiddenInfo {
    private val commentTypes = setOf(
        "Text", "FreeText", "Line", "Square", "Circle", "Polygon", "PolyLine", "Highlight", "Underline",
        "Squiggly", "StrikeOut", "Stamp", "Caret", "Ink", "Popup", "Sound", "Redact",
    )
    private val riskyActions = setOf("JavaScript", "Launch", "ImportData", "Rendition", "SubmitForm", "GoToE")
    private val commentPersonal = listOf("T", "M", "CreationDate").map(COSName::getPDFName)
    private val annotPayload = listOf("Contents", "RC", "T", "Subj", "FS", "Popup", "M", "CreationDate", "AP", "IRT", "RT").map(COSName::getPDFName)
    private val THUMB = COSName.getPDFName("Thumb")
    private val PIECE_INFO = COSName.getPDFName("PieceInfo")
    private val LAST_MODIFIED = COSName.getPDFName("LastModified")
    private val EF = COSName.getPDFName("EF")
    private val AF = COSName.getPDFName("AF")
    private val AA = COSName.getPDFName("AA")
    private val OPEN_ACTION = COSName.getPDFName("OpenAction")
    private val JS = COSName.getPDFName("JS")
    private val NEXT = COSName.getPDFName("Next")
    private val XFA = COSName.getPDFName("XFA")
    private val NEEDS_RENDERING = COSName.getPDFName("NeedsRendering")

    /** Counts what [clean] would take out with every kind switched on, without changing anything. */
    fun inspect(file: File, password: String? = null): HiddenReport =
        PdfOps.open(file, password).use { walk(it, HiddenOptions(comments = true), remove = false) }

    /** Writes [dest] as [src] without the chosen kinds of hidden information. */
    fun clean(src: File, dest: File, options: HiddenOptions, password: String? = null): HiddenReport {
        require(src.canonicalPath != dest.canonicalPath) { "The clean copy must be a different file." }
        val tmp = File(dest.parentFile, ".${dest.name}.tmp")
        PdfOps.open(src, password).use { doc ->
            val report = walk(doc, options, remove = true)
            if (options.details) {
                // A fresh file ID, so the copy can't be matched to the original by it.
                val rnd = SecureRandom()
                doc.document.documentID = COSArray().apply {
                    add(COSString(ByteArray(16).also(rnd::nextBytes)))
                    add(COSString(ByteArray(16).also(rnd::nextBytes)))
                }
            }
            report.limitsRemoved = doc.isEncrypted
            if (doc.isEncrypted) doc.setAllSecurityToBeRemoved(true)
            try {
                doc.save(tmp)
                if (!tmp.renameTo(dest)) tmp.copyTo(dest, true)
            } finally {
                tmp.delete()
            }
            return report
        }
    }

    private fun walk(doc: PDDocument, o: HiddenOptions, remove: Boolean): HiddenReport {
        val r = HiddenReport()
        val catalog = doc.documentCatalog.cosObject

        if (o.details) {
            (doc.document.trailer.getDictionaryObject(COSName.INFO) as? COSDictionary)?.let { info ->
                for (key in info.keySet().toList()) {
                    val v = info.getDictionaryObject(key)
                    val blank = v == null || (v is COSString && v.string.isBlank())
                    val counts = !blank && key.name != "CreationDate" && key.name != "ModDate"
                    if (counts) r.details++
                    if (remove) info.removeItem(key)
                }
            }
        }

        var attachmentsListed = 0
        var scriptsListed = 0
        (catalog.getDictionaryObject(COSName.NAMES) as? COSDictionary)?.let { names ->
            if (o.attachments) attachmentsListed += drop(names, COSName.EMBEDDED_FILES, remove)
            if (o.scripts) scriptsListed += drop(names, COSName.JAVA_SCRIPT, remove)
        }
        if (o.scripts) (catalog.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary)?.let { acro ->
            if (acro.containsKey(XFA)) { scriptsListed++; if (remove) { acro.removeItem(XFA); catalog.removeItem(NEEDS_RENDERING) } }
        }

        // Pages: comments, attachment comments, thumbnails.
        val dropped: MutableSet<COSDictionary> = Collections.newSetFromMap(IdentityHashMap())
        for (page in doc.pages) {
            val pd = page.cosObject
            if (o.editorData && pd.containsKey(THUMB)) { r.editorData++; if (remove) pd.removeItem(THUMB) }
            val annots = pd.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: continue
            for (i in annots.size() - 1 downTo 0) {
                val a = annots.getObject(i) as? COSDictionary ?: continue
                val subtype = (a.getDictionaryObject(COSName.SUBTYPE) as? COSName)?.name ?: ""
                val isAttachment = subtype == "FileAttachment"
                val isComment = subtype in commentTypes
                if (o.details && isComment) {
                    var had = false
                    for (k in commentPersonal) if (a.containsKey(k)) { had = true; if (remove) a.removeItem(k) }
                    if (had) r.details++
                }
                if ((o.attachments && isAttachment) || (o.comments && isComment)) {
                    if (isAttachment) attachmentsListed++ else if (subtype != "Popup") r.comments++
                    if (remove) {
                        for (k in annotPayload) a.removeItem(k)
                        annots.remove(i)
                        dropped.add(a)
                    }
                }
            }
        }
        // A popup belongs to its comment: when the comment went, its popup goes too.
        if (remove && dropped.isNotEmpty()) for (page in doc.pages) {
            val annots = page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: continue
            for (i in annots.size() - 1 downTo 0) {
                val a = annots.getObject(i) as? COSDictionary ?: continue
                if ((a.getDictionaryObject(COSName.SUBTYPE) as? COSName)?.name == "Popup" &&
                    (a.getDictionaryObject(COSName.PARENT) as? COSDictionary)?.let { it in dropped } == true) annots.remove(i)
            }
        }

        // Everything else lives in dictionaries anywhere in the file: visit each one reachable
        // from the trailer once. Keys taken out are not followed.
        var embedded = 0
        val seen: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        val stack = ArrayDeque<COSBase>()
        stack.addLast(doc.document.trailer)
        while (stack.isNotEmpty()) {
            var item = stack.removeLast()
            if (item is COSObject) item = item.`object` ?: continue
            if (item !is COSDictionary && item !is COSArray) continue   // leaf values hold nothing to visit
            if (!seen.add(item)) continue
            when (item) {
                is COSDictionary -> {
                    val d = item
                    if (o.details && d.containsKey(COSName.METADATA)) { r.details++; if (remove) d.removeItem(COSName.METADATA) }
                    if (o.editorData) {
                        if (d.containsKey(PIECE_INFO)) { r.editorData++; if (remove) d.removeItem(PIECE_INFO) }
                        if (remove) d.removeItem(LAST_MODIFIED)
                    }
                    if (o.attachments) {
                        if (d.containsKey(EF)) { embedded++; if (remove) d.removeItem(EF) }
                        (d.getDictionaryObject(AF) as? COSArray)?.let { embedded = maxOf(embedded, it.size()); if (remove) d.removeItem(AF) }
                    }
                    if (o.scripts) {
                        if (d.containsKey(AA)) { r.scripts++; if (remove) d.removeItem(AA) }
                        for (key in listOf(OPEN_ACTION, COSName.A)) {
                            val act = d.getDictionaryObject(key) as? COSDictionary ?: continue
                            if (isRisky(act, 0, Collections.newSetFromMap(IdentityHashMap()))) { r.scripts++; if (remove) d.removeItem(key) }
                        }
                        if (remove && (d.getDictionaryObject(COSName.S) as? COSName)?.name == "JavaScript") d.removeItem(JS)
                    }
                    for (v in d.values) stack.addLast(v)
                }
                is COSArray -> for (j in 0 until item.size()) stack.addLast(item.get(j))
                else -> {}
            }
        }
        r.attachments = maxOf(attachmentsListed, embedded)
        r.scripts += scriptsListed
        return r
    }

    // An action is risky when it, or any action after it in its /Next chain, is.
    // Each action is looked at once, so a crafted chain that repeats itself can't run away.
    private fun isRisky(act: COSDictionary, depth: Int, seen: MutableSet<COSDictionary>): Boolean {
        if (depth > 32) return true
        if (!seen.add(act)) return false
        if ((act.getDictionaryObject(COSName.S) as? COSName)?.name in riskyActions) return true
        return when (val next = act.getDictionaryObject(NEXT)) {
            is COSDictionary -> isRisky(next, depth + 1, seen)
            is COSArray -> (0 until next.size()).any { (next.getObject(it) as? COSDictionary)?.let { n -> isRisky(n, depth + 1, seen) } == true }
            else -> false
        }
    }

    private fun drop(parent: COSDictionary, key: COSName, remove: Boolean): Int {
        if (!parent.containsKey(key)) return 0
        val n = countNameTree(parent.getDictionaryObject(key) as? COSDictionary, 0, Collections.newSetFromMap(IdentityHashMap()))
        if (remove) parent.removeItem(key)
        return maxOf(1, n)
    }

    private fun countNameTree(node: COSDictionary?, depth: Int, seen: MutableSet<COSDictionary>): Int {
        if (node == null || depth > 32 || !seen.add(node)) return 0
        var n = (node.getDictionaryObject(COSName.NAMES) as? COSArray)?.size()?.div(2) ?: 0
        (node.getDictionaryObject(COSName.KIDS) as? COSArray)?.let { kids ->
            for (i in 0 until kids.size()) n += countNameTree(kids.getObject(i) as? COSDictionary, depth + 1, seen)
        }
        return n
    }
}

/**
 * Checks [f] for hidden info, lets the person tick what to take out, and saves a clean copy in the
 * library. [done] gets the new file, or null when nothing was saved.
 */
fun Activity.hiddenInfoDialog(f: File, done: (File?) -> Unit) {
    busy("Checking for hidden info…", { HiddenInfo.inspect(f) }) { r ->
        r.onFailure { info("Couldn't check this PDF", it.friendly()); done(null) }
        r.onSuccess { found ->
            if (found.total == 0) {
                info("No hidden info found", "This PDF has no author or software details, attachments, scripts, editor leftovers or comments to take out.")
                done(null)
                return@onSuccess
            }
            fun line(what: String, n: Int) = if (n == 0) "$what (none found)" else "$what ($n found)"
            val labels = arrayOf(
                line("Author, title, software and dates", found.details),
                line("Attached files", found.attachments),
                line("Scripts and automatic actions", found.scripts),
                line("Editor leftovers", found.editorData),
                line("Comments and markup", found.comments),
            )
            // Comments are usually wanted, so they stay unless ticked.
            // Details stay ticked even when none are counted: dates and the file ID are cleared with them.
            val checked = booleanArrayOf(true, found.attachments > 0, found.scripts > 0, found.editorData > 0, false)
            AlertDialog.Builder(this)
                .setTitle(if (found.total == 0) "No hidden info found" else "Take out hidden info")
                .setMultiChoiceItems(labels, checked) { _, which, on -> checked[which] = on }
                .setPositiveButton("Save clean copy") { _, _ ->
                    val opts = HiddenOptions(checked[0], checked[1], checked[2], checked[3], checked[4])
                    if (checked.none { it }) { toast("Nothing was ticked, so no copy was saved."); done(null); return@setPositiveButton }
                    busy("Saving a clean copy…", {
                        val out = DocStore.newFile(this, f.nameWithoutExtension + " (clean)")
                        try { Pair(HiddenInfo.clean(f, out, opts), out) } catch (e: Exception) { out.delete(); throw e }
                    }) { res ->
                        res.onSuccess { (rep, out) ->
                            info("Clean copy saved",
                                "Took out ${rep.total} hidden item${if (rep.total == 1) "" else "s"} and saved \"${out.nameWithoutExtension}\". " +
                                    "The original is unchanged. Share the clean copy instead. What shows on the pages is not touched." +
                                    if (rep.limitsRemoved) " The original's printing and copying limits are not kept in the copy." else "")
                            done(out)
                        }.onFailure { info("Couldn't clean this PDF", it.friendly()); done(null) }
                    }
                }
                .setNegativeButton("Cancel") { _, _ -> done(null) }
                .setOnCancelListener { done(null) }   // Back or a tap outside
                .show()
        }
    }
}
