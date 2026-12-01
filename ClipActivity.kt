package com.example.twdl

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle

/**
 * نشاط شفاف يظهر لجزء من الثانية: أندرويد 10+ لا يسمح إلا للتطبيق صاحب
 * النافذة الحالية بقراءة الحافظة، لذلك نأخذ التركيز لحظياً ونقرأها ثم نغلق.
 */
class ClipActivity : Activity() {

    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(0, 0)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true

        val manual = intent.getBooleanExtra(EXTRA_MANUAL, false)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = try {
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString() else null
        } catch (e: Exception) {
            null
        }

        if (!text.isNullOrBlank()) {
            VideoDownloader.handle(this, text, manual)
        } else if (manual) {
            VideoDownloader.toast(this, getString(R.string.no_link))
        }

        finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_MANUAL = "manual"
    }
}
