package com.example.twdl

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import android.widget.Toast
import android.widget.TextView
import kotlin.math.abs

/**
 * خدمة أمامية: ترسم الفقاعة العائمة وتراقب الحافظة.
 *  - انسخ رابط تغريدة  -> يبدأ التحميل تلقائياً
 *  - اضغط الفقاعة      -> تحميل من الحافظة الآن
 *  - اسحبها            -> تتنقل وتلتصق بحافة الشاشة
 *  - اسحبها إلى أسفل الشاشة -> تظهر سلة، وأسقطها عليها لإزالة الفقاعة
 *  - ضغطة مطوّلة       -> إغلاق الفقاعة
 */
class BubbleService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var cm: ClipboardManager
    private var bubble: ImageView? = null
    private var trashTarget: TextView? = null
    private lateinit var params: WindowManager.LayoutParams

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { onClipChanged() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        startAsForeground()
        showBubble()
        cm.addPrimaryClipChangedListener(clipListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try { cm.removePrimaryClipChangedListener(clipListener) } catch (_: Exception) {}
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
        hideTrashTarget()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- الحافظة

    private fun onClipChanged() {
        // أندرويد 9 وأقل: القراءة المباشرة تعمل في الخلفية
        val text = try {
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString() else null
        } catch (e: Exception) {
            null
        }

        if (!text.isNullOrBlank()) {
            VideoDownloader.handle(this, text, manual = false)
        } else {
            // أندرويد 10+: نستعمل النشاط الشفاف لقراءة الحافظة
            openClipReader(manual = false)
        }
    }

    private fun openClipReader(manual: Boolean) {
        val i = Intent(this, ClipActivity::class.java)
            .putExtra(ClipActivity.EXTRA_MANUAL, manual)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        try { startActivity(i) } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- الفقاعة

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun showBubble() {
        val size = dp(56)
        val view = ImageView(this).apply {
            setBackgroundResource(R.drawable.bubble_bg)
            setImageResource(R.drawable.ic_download)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            alpha = 0.88f
            elevation = dp(6).toFloat()
        }

        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        params = WindowManager.LayoutParams(
            size, size, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = resources.displayMetrics.heightPixels / 3
        }

        view.setOnTouchListener(DragListener(size))
        wm.addView(view, params)
        bubble = view
    }

    private inner class DragListener(private val size: Int) : View.OnTouchListener {
        private val slop = ViewConfiguration.get(this@BubbleService).scaledTouchSlop
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var moved = false
        private var downTime = 0L

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = e.rawX
                    touchY = e.rawY
                    moved = false
                    downTime = e.eventTime
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - touchX).toInt()
                    val dy = (e.rawY - touchY).toInt()
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (moved) {
                        params.x = startX + dx
                        params.y = startY + dy
                        try { wm.updateViewLayout(v, params) } catch (_: Exception) {}
                        showTrashTarget()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    when {
                        moved -> {
                            val droppedInTrash = e.rawY >= resources.displayMetrics.heightPixels - dp(120)
                            hideTrashTarget()
                            if (droppedInTrash) dismissBubble() else snapToEdge(v)
                        }
                        e.eventTime - downTime > 700 -> {
                            Toast.makeText(this@BubbleService, R.string.bubble_closed, Toast.LENGTH_SHORT).show()
                            stopSelf()
                        }
                        else -> openClipReader(manual = true)
                    }
                }
                else -> return false
            }
            return true
        }

        private fun snapToEdge(v: View) {
            val screenW = resources.displayMetrics.widthPixels
            val target = if (params.x + size / 2 < screenW / 2) 0 else screenW - size
            ValueAnimator.ofInt(params.x, target).apply {
                duration = 180
                addUpdateListener {
                    params.x = it.animatedValue as Int
                    try { wm.updateViewLayout(v, params) } catch (_: Exception) {}
                }
                start()
            }
        }
    }

    /** إظهار هدف إزالة واضح أسفل الشاشة أثناء سحب الفقاعة. */
    private fun showTrashTarget() {
        if (trashTarget != null) return
        val target = TextView(this).apply {
            text = "🗑  إزالة"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                setColor(0xEE30343B.toInt())
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), 0xFFAAAAAA.toInt())
            }
            elevation = dp(12).toFloat()
        }
        val p = WindowManager.LayoutParams(
            dp(132), dp(56),
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(28)
        }
        try {
            wm.addView(target, p)
            trashTarget = target
        } catch (_: Exception) {
            trashTarget = null
        }
    }

    private fun hideTrashTarget() {
        trashTarget?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        trashTarget = null
    }

    /** إزالة الفقاعة وإيقاف خدمة المراقبة كما يحدث عند إسقاط فقاعة ماسنجر في سلة الإزالة. */
    private fun dismissBubble() {
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
        Toast.makeText(this, "تمت إزالة الأيقونة العائمة", Toast.LENGTH_SHORT).show()
        stopSelf()
    }

    // ---------------------------------------------------------------- الإشعار

    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }

        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, BubbleService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)

        val notif = builder
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.notif_stop), stopIntent).build())
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    companion object {
        const val ACTION_STOP = "com.example.twdl.STOP"
        private const val CHANNEL_ID = "bubble"
        private const val NOTIF_ID = 1
    }
}
