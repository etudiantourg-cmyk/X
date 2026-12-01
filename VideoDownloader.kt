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
import java.net.URLDecoder

/**
 * يدعم روابط فيديو X عبر fxtwitter/vxtwitter،
 * وروابط فيديو Facebook العامة التي تسمح صفحتها بإظهار رابط MP4 مباشر.
 */
object VideoDownloader {

    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36"

    private val TWEET_REGEX = Regex(
        """(?<![A-Za-z0-9-])(?:twitter|x|fxtwitter|vxtwitter|fixupx)\.com/([^/\s?]+)/(?:web/)?status(?:es)?/(\d+)""",
        RegexOption.IGNORE_CASE
    )

    private val FACEBOOK_REGEX = Regex(
        """https?://(?:(?:www|m|mbasic)\.)?facebook\.com/(?:watch/?\?(?:[^\s#]*&)?v=\d+|[^\s?#]+/videos/\d+|reel/\d+|share/v/[^\s?#]+|share/r/[^\s?#]+)(?:[^\s]*)?|https?://fb\.watch/[^\s?#]+""",
        RegexOption.IGNORE_CASE
    )

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var lastId = ""
    @Volatile private var lastTime = 0L

    /** @param manual true عند الضغط على الفقاعة أو مشاركة الرابط */
    fun handle(ctx: Context, text: String, manual: Boolean) {
        val app = ctx.applicationContext
        val facebookUrl = FACEBOOK_REGEX.find(text)?.value?.trimEnd('.', ',', ')', ']', '!')
        if (facebookUrl != null) {
            val now = System.currentTimeMillis()
            val key = "facebook:$facebookUrl"
            if (!manual && key == lastId && now - lastTime < 20_000) return
            lastId = key
            lastTime = now
            toast(app, app.getString(R.string.searching))
            Thread {
                try {
                    val urls = fetchFacebookVideoUrls(facebookUrl)
                    if (urls.isEmpty()) {
                        toast(app, "تعذر العثور على فيديو عام قابل للتنزيل. قد يكون الفيديو خاصاً أو يتطلب تسجيل الدخول.")
                    } else {
                        urls.distinct().forEachIndexed { i, u ->
                            enqueue(app, u, "facebook_${System.currentTimeMillis()}_${i + 1}", i, urls.size)
                        }
                        toast(app, app.getString(R.string.started))
                    }
                } catch (e: Exception) {
                    toast(app, "تعذر تحميل فيديو Facebook: ${e.message ?: "خطأ غير معروف"}")
                }
            }.start()
            return
        }

        val m = TWEET_REGEX.find(text)
        if (m == null) {
            if (manual) toast(app, app.getString(R.string.no_link))
            return
        }
        val user = m.groupValues[1]
        val id = m.groupValues[2]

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
                    urls.forEachIndexed { i, u -> enqueue(app, u, "twitter_$id", i, urls.size) }
                    toast(app, app.getString(R.string.started))
                }
            } catch (e: Exception) {
                toast(app, app.getString(R.string.error) + ": " + (e.message ?: ""))
            }
        }.start()
    }

    private fun fetchVideoUrls(user: String, id: String): List<String> {
        var lastError: Exception? = null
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

    /**
     * استخراج مباشر محدود للفيديوهات العامة فقط؛ لا يتجاوز الخصوصية ولا يستخدم
     * ملفات تعريف ارتباط أو بيانات تسجيل دخول. قد لا تعمل بعض صفحات Facebook
     * التي تُحمّل الفيديو ديناميكياً أو تفرض تسجيل الدخول.
     */
    private fun fetchFacebookVideoUrls(pageUrl: String): List<String> {
        val html = httpGet(pageUrl, referer = "https://www.facebook.com/")
        val patterns = listOf(
            Regex(""""(?:playable_url_quality_hd|playable_url|browser_native_hd_url|browser_native_sd_url|hd_src|sd_src)"\\s*:\\s*"((?:\\\\.|[^"\\\\])+)"""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+property=["']og:video(?::url)?["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:video(?::url)?["']""", RegexOption.IGNORE_CASE)
        )
        val found = linkedSetOf<String>()
        for (pattern in patterns) {
            for (match in pattern.findAll(html)) {
                val raw = match.groupValues[1]
                val decoded = decodeFacebookValue(raw)
                if (decoded.startsWith("https://") &&
                    (decoded.contains(".mp4", true) || decoded.contains("fbcdn.net", true))) {
                    found.add(decoded)
                }
            }
        }
        return found.toList()
    }

    private fun decodeFacebookValue(value: String): String {
        var s = value
            .replace("\\\\/", "/")
            .replace("\\\\u0025", "%", true)
            .replace("\\\\u0026", "&", true)
            .replace("\\\\u003d", "=", true)
            .replace("\\\\u002f", "/", true)
            .replace("&amp;", "&")
            .replace("\\\\", "")
        s = s.replace("\\/", "/")
        return try { URLDecoder.decode(s, "UTF-8").let { decoded ->
            // إبقاء معاملات الرابط كما هي إذا كان فك الترميز سيغير رابطاً صالحاً.
            if (decoded.startsWith("https://")) decoded else s
        } } catch (_: Exception) { s }
    }

    private fun httpGet(url: String, referer: String? = null): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 15_000
        c.readTimeout = 25_000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept", "text/html,application/json,video/*,*/*;q=0.8")
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        if (referer != null) c.setRequestProperty("Referer", referer)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun enqueue(ctx: Context, url: String, id: String, index: Int, total: Int) {
        val name = if (total > 1) "${id}_${index + 1}.mp4" else "$id.mp4"
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setMimeType("video/mp4")
            .addRequestHeader("User-Agent", UA)
            .addRequestHeader("Referer", "https://www.facebook.com/")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_MOVIES, "TwitterDL/$name")
        dm.enqueue(req)
    }

    fun toast(ctx: Context, msg: String) {
        main.post { Toast.makeText(ctx.applicationContext, msg, Toast.LENGTH_LONG).show() }
    }
}
