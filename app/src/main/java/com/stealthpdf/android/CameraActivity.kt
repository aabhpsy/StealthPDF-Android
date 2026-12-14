package com.stealthpdf.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Paint
import android.graphics.Path
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Gravity
import android.view.OrientationEventListener
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.stealthpdf.core.EdgeDetector
import com.stealthpdf.core.GrayImage
import com.stealthpdf.core.Quad
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * The scanner camera: a live preview that outlines the page it sees, a shutter for as many
 * pages as needed, and a torch for dim rooms. Photos go straight to the review screen.
 */
class CameraActivity : Activity(), TextureView.SurfaceTextureListener {

    private lateinit var texture: TextureView
    private lateinit var overlay: PageOutline
    private lateinit var shutter: Button
    private lateinit var doneBtn: Button
    private lateinit var torchBtn: Button
    private lateinit var hint: TextView
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private lateinit var thumb: ImageView
    private var thumbToken = 0
    private lateinit var container: FrameLayout

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var previewSize: Size? = null
    private var sensorOrientation = 90
    private var jpegOrientation = 90
    private var torchOn = false
    private var hasFlash = false
    /** True when the lens can focus on its own (fixed-focus cameras skip the focus step). */
    private var canFocus = false
    private var capturing = false
    private var counter = 0
    private var opening = false
    /** Bumped on every stop, so a camera that opens after a pause/resume is recognized as stale. */
    private var generation = 0
    private var resumed = false
    private var cameraDenied = false
    private var single = false

    private val shots = ArrayList<File>()
    private lateinit var sessionDir: File
    private var target: String? = null
    private lateinit var orientation: OrientationEventListener

    private val detectExec = Executors.newSingleThreadExecutor()
    private val detecting = AtomicBoolean(false)
    private val detectTick = object : Runnable {
        override fun run() {
            sampleForOutline()
            Ui.main.postDelayed(this, 450)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        routeBack()
        target = intent.getStringExtra(ReviewActivity.EXTRA_TARGET)
        single = intent.getBooleanExtra(EXTRA_SINGLE, false)
        // A one-off signature photo isn't a scan, so it never shows up as an unsaved draft.
        val prefix = if (single) "photo_" else ScanDrafts.PREFIX
        val home = if (single) DocStore.tmpDir(this) else DocStore.draftDir(this)
        // A scan saved before an update may name the old folder; the app has moved it to [home] by now.
        sessionDir = savedInstanceState?.getString("dir")?.let { File(home, File(it).name) }
            ?: File(home, prefix + System.currentTimeMillis())
        // Held before the folder exists, so the library never mistakes it for an empty draft.
        if (!single) ScanDrafts.hold(sessionDir)
        sessionDir.mkdirs()
        if (!single) ScanDrafts.setTarget(sessionDir, target)
        savedInstanceState?.getStringArrayList("shots")?.let { list -> shots.addAll(list.map { File(sessionDir, File(it).name) }.filter { it.exists() }) }

        counter = shots.size + (sessionDir.list()?.size ?: 0)
        container = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        texture = TextureView(this)
        texture.surfaceTextureListener = this
        overlay = PageOutline(this)
        container.addView(texture, FrameLayout.LayoutParams(-1, -1))
        container.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        val top = hbox(10) {
            addWrap(roundButton("Close", R.drawable.ic_close) { confirmClose() })
            addWeighted(View(context))
            torchBtn = roundButton("Light", R.drawable.ic_flash_off) { toggleTorch() }
            addWrap(torchBtn)
        }
        // Says plainly where the pages go: one new PDF, or the file they are being added to.
        thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundRect(Color.WHITE, dp(4).toFloat())
            clipToOutline = true
            visibility = View.GONE
            contentDescription = "Last page taken"
        }
        bannerText = label("", 14f, color = Color.WHITE).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        banner = hbox(0) {
            background = roundRect(0x99000000.toInt(), dp(18).toFloat())
            setPadding(dp(8), dp(6), dp(14), dp(6))
            gravity = Gravity.CENTER_VERTICAL
            addView(thumb, LinearLayout.LayoutParams(dp(30), dp(40)).apply { marginEnd = dp(10) })
            val icon = ImageView(context).apply {
                setImageResource(R.drawable.ic_picture_as_pdf)
                imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            }
            addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
            addWeighted(bannerText)
            setOnClickListener { finishScanning() }
            if (single) visibility = View.GONE
        }
        val topArea = vbox(10) {
            addFill(top)
            addView(banner, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(4) })
        }
        container.addView(topArea, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        hint = label(if (single) "Sign on plain white paper, then fill the frame with your signature" else "Hold the page flat and fill the frame", 14f, color = Color.WHITE).apply {
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            gravity = Gravity.CENTER
        }
        val bottom = vbox(14) {
            addFill(hint, 6)
            addFill(hbox {
                addWeighted(roundButton("Photos", R.drawable.ic_photo_library) { pickPhotos() }.apply { if (single) visibility = View.INVISIBLE })
                shutter = Button(context).apply {
                    text = ""
                    background = roundRect(Color.WHITE, dp(36).toFloat(), Ui.ACCENT, dp(5))
                    setOnClickListener { takePicture() }
                    contentDescription = "Take picture"
                    pressMotion()
                }
                addView(shutter, LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginStart = dp(16); marginEnd = dp(16) })
                doneBtn = roundButton("Done", R.drawable.ic_check) { finishScanning() }
                if (single) doneBtn.visibility = View.INVISIBLE
                addWeighted(doneBtn)
            })
        }
        container.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(container)
        fitSystemBars()
        updateDone()
        if (!single) tipOnce("camera", R.drawable.ic_document_scanner, "Scanning tips", listOf(
            R.drawable.ic_crop_free to "A teal outline shows the page it found. Tap the round button to take it.",
            R.drawable.ic_flash_on to "In dim light, turn on the light at the top.",
            R.drawable.ic_picture_as_pdf to "Every page you take goes into the same PDF. The bar at the top counts them.",
            R.drawable.ic_check to "Tap Done when you have them all. You'll check the pages, then save them in one go.",
        ))

        orientation = object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                val device = ((o + 45) / 90 * 90) % 360
                jpegOrientation = (sensorOrientation + device) % 360
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList("shots", ArrayList(shots.map { it.path }))
        outState.putString("dir", sessionDir.path)
    }

    private fun roundButton(text: String, icon: Int, onClick: (View) -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        val d = context.getDrawable(icon)!!.mutate()
        d.setBounds(0, 0, dp(20), dp(20))
        setCompoundDrawablesRelative(d, null, null, null)
        compoundDrawablePadding = dp(6)
        compoundDrawableTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        setTextColor(Color.WHITE)
        textSize = 14f
        pressMotion()
        background = roundRect(0x66000000, dp(20).toFloat())
        setPadding(dp(14), 0, dp(14), 0)
        minHeight = dp(40); minimumHeight = dp(40)
        setOnClickListener(onClick)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (orientation.canDetectOrientation()) orientation.enable()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            // Ask once; after a "no" the Photos button still works and we don't keep asking.
            if (!cameraDenied) requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
            return
        }
        startCamera()
    }

    override fun onPause() {
        resumed = false
        Ui.main.removeCallbacks(detectTick)
        orientation.disable()
        stopCamera()
        super.onPause()
    }

    @Deprecated("Framework API")
    override fun onBackPressed() = confirmClose()

    /** Leaving with pages taken asks first, so a stray tap never throws scans away. */
    private fun confirmClose() {
        if (single || shots.isEmpty()) { finish(); return }
        val n = shots.size
        android.app.AlertDialog.Builder(this)
            .setTitle(if (n == 1) "Save the page you took?" else "Save the $n pages you took?")
            .setMessage(if (target != null) "They'll be added to \"${targetName()}\"." else "They'll go into one PDF.")
            .setPositiveButton("Check and save") { _, _ -> finishScanning() }
            .setNegativeButton("Discard") { _, _ -> ScanDrafts.discard(this, shots); shots.clear(); finish() }
            .setNeutralButton("Keep scanning", null)
            .show()
    }

    private fun targetName() = target?.let { File(it).nameWithoutExtension } ?: ""

    override fun onDestroy() {
        if (!single) ScanDrafts.release(sessionDir)
        if (!single && isFinishing) {
            // Nothing taken: the empty folder isn't a draft.
            if (shots.isEmpty() && sessionDir.list { _, n -> n.endsWith(".jpg") }.isNullOrEmpty()) sessionDir.deleteRecursively()
        }
        (thumb.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { thumb.setImageDrawable(null); it.recycle() }
        detectExec.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // onResume runs right after this and starts the camera when allowed.
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            cameraDenied = true
            hint.text = "Camera access is off. You can still bring in photos with the Photos button, or allow the camera in Settings."
            shutter.isEnabled = false
        }
    }

    // ---------- Camera ----------

    private fun startCamera() {
        if (cameraThread == null) {
            cameraThread = HandlerThread("camera").also { it.start() }
            cameraHandler = Handler(cameraThread!!.looper)
        }
        if (texture.isAvailable) openCamera() // otherwise onSurfaceTextureAvailable will
        Ui.main.removeCallbacks(detectTick)
        Ui.main.postDelayed(detectTick, 800)
    }

    private fun stopCamera() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { reader?.close() }
        session = null; device = null; reader = null
        generation++
        opening = false
        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
        capturing = false
        if (::shutter.isInitialized) shutter.isEnabled = true
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (device != null || opening) return
        val mgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        try {
            val id = mgr.cameraIdList.firstOrNull {
                mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: mgr.cameraIdList.firstOrNull() ?: run { cameraMissing(); return }
            val ch = mgr.getCameraCharacteristics(id)
            sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            jpegOrientation = sensorOrientation
            hasFlash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            canFocus = (ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f &&
                ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true
            torchBtn.visibility = if (hasFlash) View.VISIBLE else View.GONE
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: run { cameraMissing(); return }

            val jpegSizes = map.getOutputSizes(ImageFormat.JPEG).toList()
            val photo = pickSize(jpegSizes, 13_000_000L, null)
            val preview = pickSize(map.getOutputSizes(SurfaceTexture::class.java).toList(), 1920L * 1440, photo)
            previewSize = preview
            layoutPreview(preview)

            reader = ImageReader.newInstance(photo.width, photo.height, ImageFormat.JPEG, 2).apply {
                setOnImageAvailableListener({ r -> saveImage(r) }, cameraHandler)
            }
            opening = true
            val gen = generation
            // State callbacks run on the main thread so they still arrive after onPause.
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (gen != generation) {
                        // Opened for an earlier screen session that has since stopped.
                        camera.close()
                        if (resumed && device == null && !opening && texture.isAvailable && cameraHandler != null) openCamera()
                        return
                    }
                    opening = false
                    if (!resumed || cameraHandler == null || reader == null) { camera.close(); return }
                    device = camera; startPreview()
                }
                override fun onDisconnected(camera: CameraDevice) {
                    if (gen == generation) opening = false
                    camera.close(); if (device === camera) device = null
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    if (gen == generation) opening = false
                    camera.close(); if (device === camera) device = null
                    if (gen != generation) return
                    hint.text = "The camera is busy or unavailable. Close other camera apps and try again."
                }
            }, Ui.main)
        } catch (e: CameraAccessException) {
            opening = false; cameraMissing()
        } catch (e: SecurityException) {
            opening = false; cameraMissing()
        }
    }

    private fun cameraMissing() {
        hint.text = "No camera could be opened. You can bring in photos with the Photos button."
        shutter.isEnabled = false
    }

    /** Largest size not above [maxArea], preferring the photo's 4:3-ish shape. */
    private fun pickSize(sizes: List<Size>, maxArea: Long, match: Size?): Size {
        val ratio = match?.let { it.width.toDouble() / it.height } ?: (4.0 / 3.0)
        val fitting = sizes.filter { it.width.toLong() * it.height <= maxArea }.ifEmpty { sizes }
        val sameShape = fitting.filter { abs(it.width.toDouble() / it.height - ratio) < 0.04 }
        return (sameShape.ifEmpty { fitting }).maxBy { it.width.toLong() * it.height }
    }

    /** The phone stays upright here, so the sideways sensor image is shown tall. */
    private fun layoutPreview(size: Size) {
        Ui.main.post {
            val w = container.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val h = (w.toLong() * size.width / size.height).toInt()
            val lp = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
            texture.layoutParams = lp
            overlay.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        }
    }

    private fun startPreview() {
        val dev = device ?: return
        val st = texture.surfaceTexture ?: return
        val size = previewSize ?: return
        st.setDefaultBufferSize(size.width, size.height)
        val surface = Surface(st)
        val jpeg = reader?.surface ?: return
        try {
            @Suppress("DEPRECATION")
            dev.createCaptureSession(listOf(surface, jpeg), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    session = s
                    repeatPreview(surface)
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    Ui.main.post { hint.text = "The camera couldn't start. Try again." }
                }
            }, cameraHandler)
        } catch (e: Exception) {
            hint.text = "The camera couldn't start. Try again."
        }
    }

    private var previewSurface: Surface? = null

    private fun previewRequest(dev: CameraDevice, surface: Surface, trigger: Int? = null) =
        dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(surface)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            set(CaptureRequest.FLASH_MODE, if (torchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            if (trigger != null) set(CaptureRequest.CONTROL_AF_TRIGGER, trigger)
        }

    private fun repeatPreview(surface: Surface? = previewSurface, watch: CameraCaptureSession.CaptureCallback? = null) {
        val dev = device ?: return
        val s = session ?: return
        surface ?: return
        previewSurface = surface
        try {
            s.setRepeatingRequest(previewRequest(dev, surface).build(), watch, cameraHandler)
        } catch (_: Exception) {
        }
    }

    /** Lets go of the focus held for a shot, so the camera keeps focusing as it moves. */
    private fun releaseFocus() {
        val dev = device ?: return
        val s = session ?: return
        val surface = previewSurface ?: return
        runCatching { s.capture(previewRequest(dev, surface, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL).build(), null, cameraHandler) }
        repeatPreview()
    }

    private fun toggleTorch() {
        torchOn = !torchOn
        val d = getDrawable(if (torchOn) R.drawable.ic_flash_on else R.drawable.ic_flash_off)!!.mutate()
        d.setBounds(0, 0, dp(20), dp(20))
        torchBtn.setCompoundDrawablesRelative(d, null, null, null)
        torchBtn.contentDescription = if (torchOn) "Light on" else "Light off"
        cameraHandler?.post { repeatPreview() }
    }

    private fun takePicture() {
        val dev = device ?: return
        val s = session ?: return
        if (reader == null || capturing) return
        capturing = true
        shutter.isEnabled = false
        val surface = previewSurface
        val handler = cameraHandler
        if (!canFocus || surface == null || handler == null) { shoot(); return }
        // Focus on the page and hold it there before the picture, so text comes out sharp.
        // Waits at most a little over a second; a camera that never reports focus still shoots.
        var done = false
        val go = Runnable { if (!done) { done = true; Ui.main.post { if (capturing && device === dev) shoot() } } }
        try {
            repeatPreview(surface, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(cs: CameraCaptureSession, req: CaptureRequest, res: TotalCaptureResult) {
                    val af = res.get(CaptureResult.CONTROL_AF_STATE) ?: return
                    if (af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED || af == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) {
                        handler.removeCallbacks(go); go.run()
                    }
                }
            })
            s.capture(previewRequest(dev, surface, CaptureRequest.CONTROL_AF_TRIGGER_START).build(), null, handler)
            handler.postDelayed(go, 1200)
        } catch (e: Exception) {
            done = true
            handler.removeCallbacks(go)
            shoot()
        }
    }

    private fun shoot() {
        val dev = device
        val s = session
        val r = reader
        if (dev == null || s == null || r == null) { capturing = false; shutter.isEnabled = true; return }
        overlay.flash()
        try {
            val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            b.addTarget(r.surface)
            previewSurface?.let { b.addTarget(it) }
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.FLASH_MODE, if (torchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            b.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
            b.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(cs: CameraCaptureSession, req: CaptureRequest, res: TotalCaptureResult) = releaseFocus()
                override fun onCaptureFailed(cs: CameraCaptureSession, req: CaptureRequest, f: CaptureFailure) {
                    releaseFocus()
                    Ui.main.post {
                        capturing = false
                        shutter.isEnabled = true
                        toast("Couldn't take the picture. Try again.")
                    }
                }
            }, cameraHandler)
        } catch (e: Exception) {
            releaseFocus()
            capturing = false
            shutter.isEnabled = true
            toast("Couldn't take the picture. Try again.")
        }
    }

    private fun saveImage(r: ImageReader) {
        val img = r.acquireNextImage() ?: return
        sessionDir.mkdirs()
        val f = File(sessionDir, "page_%03d.jpg".format(++counter))
        try {
            val buf = img.planes[0].buffer
            val bytes = ByteArray(buf.remaining())
            buf.get(bytes)
            f.writeBytes(bytes)
        } catch (e: Exception) {
            Ui.main.post {
                capturing = false
                shutter.isEnabled = true
                toast("Couldn't save the picture. Try again.")
            }
            return
        } finally {
            img.close()
        }
        Ui.main.post {
            if (single) {
                // Taking one picture for a signature: hand it straight back.
                setResult(RESULT_OK, Intent().putExtra(EXTRA_PHOTO, f.path))
                finish()
                return@post
            }
            shots.add(f)
            capturing = false
            shutter.isEnabled = true
            updateDone()
        }
    }

    private fun updateDone() {
        val n = shots.size
        doneBtn.text = if (n == 0) "Done" else "Done ($n)"
        doneBtn.isEnabled = n > 0
        doneBtn.alpha = if (n == 0) 0.5f else 1f
        if (n > 0) hint.text = "Page $n added. Take the next one, or tap Done to save them all."
        if (single) return
        val pages = if (n == 1) "1 page" else "$n pages"
        bannerText.text = when {
            target != null && n == 0 -> "Adding pages to \"${targetName()}\""
            target != null -> "Adding to \"${targetName()}\" · $pages"
            n == 0 -> "All pages go into one PDF"
            else -> "One PDF · $pages"
        }
        banner.contentDescription = bannerText.text.toString() + if (n > 0) ". Tap to check and save." else ""
        showLastThumb()
    }

    private fun showLastThumb() {
        val last = shots.lastOrNull()
        val token = ++thumbToken
        if (last == null) { thumb.visibility = View.GONE; return }
        background({ ScanProcessor.decodeUpright(last, dp(80)) }) { r ->
            val bmp = r.getOrNull() ?: return@background
            if (token != thumbToken) { bmp.recycle(); return@background }
            val old = (thumb.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            thumb.setImageBitmap(bmp)
            old?.recycle()
            if (thumb.visibility != View.VISIBLE) { thumb.visibility = View.VISIBLE; thumb.alpha = 0f; thumb.animate().alpha(1f).setDuration(180).start() }
            else { thumb.scaleX = 0.8f; thumb.scaleY = 0.8f; thumb.animate().scaleX(1f).scaleY(1f).setDuration(180).start() }
        }
    }

    private fun finishScanning() {
        if (shots.isEmpty()) return
        ReviewActivity.start(this, shots.toList(), target)
        finish()
    }

    // ---------- Photos from the gallery ----------

    private fun pickPhotos() {
        startActivityForResult(Imports.pickIntent(imagesOnly = true), Imports.REQ_PICK)
    }

    @Deprecated("Framework API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != Imports.REQ_PICK || resultCode != RESULT_OK) return
        val uris = Imports.urisFrom(data)
        busy("Bringing photos in…", { Imports.copyIn(this, uris) }) { r ->
            val inc = r.getOrNull() ?: return@busy
            inc.leftOutNote()?.let { toast(it) }
            if (inc.images.isEmpty()) { toast("No photos were chosen."); return@busy }
            // Picked photos join this scan's folder, so an unsaved draft keeps them too.
            val moved = inc.images.map { f ->
                val dest = File(sessionDir, "page_%03d.jpg".format(++counter))
                if (f.renameTo(dest)) dest else runCatching { f.copyTo(dest, overwrite = true); f.delete(); dest }.getOrDefault(f)
            }
            inc.images.firstOrNull()?.parentFile?.delete()
            shots.addAll(moved)
            ReviewActivity.start(this, shots.toList(), target)
            finish()
        }
    }

    // ---------- Live page outline ----------

    private fun sampleForOutline() {
        if (!texture.isAvailable || detecting.get() || device == null) return
        val w = texture.width
        val h = texture.height
        if (w <= 0 || h <= 0) return
        val sw = 240
        val sh = (240L * h / w).toInt()
        val bmp: Bitmap = texture.getBitmap(sw, sh) ?: return
        detecting.set(true)
        detectExec.execute {
            try {
                val px = IntArray(sw * sh)
                bmp.getPixels(px, 0, sw, 0, 0, sw, sh)
                bmp.recycle()
                val q = EdgeDetector.detect(GrayImage.fromArgb(px, sw, sh))
                Ui.main.post { overlay.show(q?.scaled(1.0 / sw)) }
            } catch (_: Throwable) {
            } finally {
                detecting.set(false)
            }
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (cameraHandler != null && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
    }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture) = true
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    /** Draws the page outline over the preview, in coordinates scaled 0..1 by width. */
    private class PageOutline(ctx: Context) : View(ctx) {
        private var quad: Quad? = null
        private var flashAlpha = 0
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = ctx.dp(3).toFloat(); color = Ui.ACCENT
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x331E8C7E }
        private val white = Paint().apply { color = Color.WHITE }

        fun show(q: Quad?) { quad = q; invalidate() }

        fun flash() {
            flashAlpha = 180
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val q = quad
            if (q != null) {
                val s = width.toFloat()
                val p = Path()
                p.moveTo((q.tl.x * s).toFloat(), (q.tl.y * s).toFloat())
                p.lineTo((q.tr.x * s).toFloat(), (q.tr.y * s).toFloat())
                p.lineTo((q.br.x * s).toFloat(), (q.br.y * s).toFloat())
                p.lineTo((q.bl.x * s).toFloat(), (q.bl.y * s).toFloat())
                p.close()
                canvas.drawPath(p, fill)
                canvas.drawPath(p, stroke)
            }
            if (flashAlpha > 0) {
                white.alpha = flashAlpha
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), white)
                flashAlpha -= 45
                postInvalidateOnAnimation()
            }
        }
    }

    companion object {
        /** Take one picture and return its path, for making a signature from paper. */
        const val EXTRA_SINGLE = "single_photo"
        const val EXTRA_PHOTO = "photo"
    }
}
