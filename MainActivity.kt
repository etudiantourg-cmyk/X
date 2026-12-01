package com.example.twdl

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast

/**
 * بدون واجهة: عند الفتح يطلب الإذن (مرة واحدة)، يشغّل الفقاعة، ثم يُغلق نفسه.
 * ويعمل أيضاً كوجهة "مشاركة": من تويتر اضغط مشاركة ثم اختر التطبيق فيبدأ التحميل مباشرة.
 */
class MainActivity : Activity() {

    private var notifStepDone = false
    private var overlayAsked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // حالة المشاركة من تويتر
        if (intent?.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            VideoDownloader.handle(this, text, manual = true)
            finish()
            return
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        } else {
            notifStepDone = true
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        notifStepDone = true
        proceed()
    }

    override fun onResume() {
        super.onResume()
        if (intent?.action == Intent.ACTION_SEND) return
        if (notifStepDone) proceed()
    }

    private fun proceed() {
        if (isFinishing) return
        if (Settings.canDrawOverlays(this)) {
            startForegroundServiceCompat()
            Toast.makeText(this, R.string.bubble_started, Toast.LENGTH_LONG).show()
            finish()
        } else if (!overlayAsked) {
            overlayAsked = true
            Toast.makeText(this, R.string.need_overlay, Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
    }

    private fun startForegroundServiceCompat() {
        val i = Intent(this, BubbleService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }
}
