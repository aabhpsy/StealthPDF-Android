package com.stealthpdf.android

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        DocStore.moveOldDrafts(this)
        PhoneCopy.watch(this)
        // Clear leftovers from earlier runs, off the main thread.
        Thread({ DocStore.sweepCaches(this) }, "cache-sweep").apply { priority = Thread.MIN_PRIORITY }.start()
    }
}
