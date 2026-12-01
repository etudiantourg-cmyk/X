package com.example.twdl

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * يستخرج رابط الفيديو من رابط التغريدة (عبر واجهات fxtwitter ثم vxtwitter)
 * ثم يسلّمه إلى DownloadManager الخاص بالنظام.
 */
object VideoDownloader {

    private const val UA = "Mozilla/5.0 (Linux; Android 13) TwitterDL/1.0"

    private val TWEET_REGEX = Regex(
        """(?<![A-Za-z0-9-])(?:twitter|x|fxtwitter|vxtwitter|fixupx)\.com/([^/\s?]+)/(?:web/)?status(?:es)?/(\d+)""",
        RegexOption.IGNORE_CASE
    )

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var lastId = ""
    @Volatile private var lastTime = 0L

    /** @param manual true عند الضغط على الفقاعة (يُظهر رسالة إذا لم يوجد رابط) */
    fun handle(ctx: Context, text: String, manual: Boolean) {
        val app = ctx.applicationContext
        val m = TWEET_REGEX.find(text)
        if (m == null) {
            if (manual) toast(app, app.getString(R.string.no_link))
            return
        }
        val user = m.groupValues[1]
        val id = m.groupValues[2]

        // منع التحميل المزدوج لنفس الرابط خلال 20 ثانية
        val now = System.currentTimeMillis()
        if (!manual && id == lastId && now - lastTime < 20_000) return
        lastId = id
        lastTime = now

        toast(app, app.getString(R.string.searching))
        Thread {
            try {
                val urls = fetchVideoUrls(user, id)
                if (urls.isEmpty()) {
                    toast(app, app.getString(R.string.no_video))
                } else {
                    urls.forEachIndexed { i, u -> enqueue(app, u, id, i, urls.size) }
                    toast(app, app.getString(R.string.started))
                }
            } catch (e: Exception) {
                toast(app, app.getString(R.string.error) + ": " + (e.message ?: ""))
            }
        }.start()
    }

    private fun fetchVideoUrls(user: String, id: String): List<String> {
        var lastError: Exception? = null

        // 1) fxtwitter
        try {
            val json = JSONObject(httpGet("https://api.fxtwitter.com/$user/status/$id"))
            val videos = json.optJSONObject("tweet")?.optJSONObject("media")?.optJSONArray("videos")
            val out = mutableListOf<String>()
            if (videos != null) {
                for (i in 0 until videos.length()) {
                    val u = videos.getJSONObject(i).optString("url")
                    if (u.isNotEmpty()) out.add(u)
                }
            }
            if (out.isNotEmpty()) return out
        } catch (e: Exception) {
            lastError = e
        }

        // 2) vxtwitter (احتياطي)
        try {
            val json = JSONObject(httpGet("https://api.vxtwitter.com/$user/status/$id"))
            val media = json.optJSONArray("media_extended")
            val out = mutableListOf<String>()
            if (media != null) {
                for (i in 0 until media.length()) {
                    val item = media.getJSONObject(i)
                    val type = item.optString("type")
                    if (type == "video" || type == "gif") {
                        val u = item.optString("url")
                        if (u.isNotEmpty()) out.add(u)
                    }
                }
            }
            return out
        } catch (e: Exception) {
            if (lastError != null) throw lastError
            throw e
        }
    }

    private fun httpGet(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", UA)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun enqueue(ctx: Context, url: String, id: String, index: Int, total: Int) {
        val name = if (total > 1) "twitter_${id}_${index + 1}.mp4" else "twitter_$id.mp4"
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setMimeType("video/mp4")
            .addRequestHeader("User-Agent", UA)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_MOVIES, "TwitterDL/$name")
        dm.enqueue(req)
    }

    fun toast(ctx: Context, msg: String) {
        main.post { Toast.makeText(ctx.applicationContext, msg, Toast.LENGTH_SHORT).show() }
    }
}
