package com.mm.radio.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.mm.radio.R
import com.mm.radio.model.Station
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 电台封面（logo）加载器。
 * 来源（按优先级）：
 * 1) APK 里打包的台标（assets/artwork/<uuid>.png，构建时从 favicon 下载转换而来，
 *    离线可用，不依赖手机网络——2026-12-07 用户反馈台标不显示，原因是手机网络
 *    够不到很多 favicon 域名，改为打包进安装包）；
 * 2) 磁盘缓存（cacheDir/artwork/<uuid>.png，API 新台下载后写入）；
 * 3) 联网下载 station.favicon。
 * 没有 logo 或下载失败时，列表行保留彩色首字色块（永不留空）；通知/插件用 APP 图标兜底。
 */
object ArtworkLoader {
    private const val TAG = "ArtworkLoader"
    private const val MAX_DIM = 512 // 通知/桌面插件用的封面最大边
    private const val CONNECT_TIMEOUT = 8_000
    private const val READ_TIMEOUT = 10_000
    private const val MAX_BYTES = 2 * 1024 * 1024

    private val mainHandler = Handler(Looper.getMainLooper())

    private fun artworkDir(context: Context): File =
        File(context.cacheDir, "artwork").apply { if (!exists()) mkdirs() }

    private fun cacheFile(context: Context, station: Station): File {
        val safe = station.uuid.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(artworkDir(context), "$safe.png")
    }

    /** 同步读缓存（命中返回 Bitmap，未命中返回 null）。先读磁盘缓存，再读 APK 打包的台标。 */
    fun getCached(context: Context, station: Station): Bitmap? {
        val f = cacheFile(context, station)
        if (f.exists()) {
            try {
                BitmapFactory.decodeFile(f.absolutePath)?.let { return it }
            } catch (e: Exception) {
                Log.w(TAG, "decode cached artwork failed: ${e.message}")
            }
        }
        return getBundled(context, station)
    }

    /** APK 里打包的台标（assets/artwork/<uuid>.png）；没有返回 null。 */
    fun getBundled(context: Context, station: Station): Bitmap? {
        val safe = station.uuid.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return try {
            context.assets.open("artwork/$safe.png").use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            null
        }
    }

    /** APP 图标（珊瑚红声波）做兜底封面。 */
    fun appIconBitmap(context: Context): Bitmap? {
        return try {
            BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher)
        } catch (e: Exception) {
            Log.w(TAG, "decode app icon failed: ${e.message}")
            null
        }
    }

    /**
     * 取封面 Bitmap（缓存优先，否则后台下载；失败则用 APP 图标）。
     * 回调在主线程。maxDim 控制最大边（通知用 512，桌面插件用 256 更省）。
     * fallbackToAppIcon=false 时下载失败返回 null（列表行用：失败就保留彩色字块）。
     */
    fun load(
        context: Context,
        station: Station,
        maxDim: Int = MAX_DIM,
        fallbackToAppIcon: Boolean = true,
        onReady: (Bitmap?) -> Unit,
    ) {
        getCached(context, station)?.let {
            onReady(it)
            return
        }
        val appContext = context.applicationContext
        Thread {
            var bmp: Bitmap? = null
            val url = station.favicon.trim()
            if (url.isNotEmpty()) {
                bmp = downloadBitmap(url, maxDim)
                if (bmp != null) {
                    val bitmap = bmp
                    // 写缓存
                    try {
                        FileOutputStream(cacheFile(appContext, station)).use {
                            bitmap.compress(Bitmap.CompressFormat.PNG, 90, it)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "save artwork cache failed: ${e.message}")
                    }
                }
            }
            if (bmp == null && fallbackToAppIcon) {
                // 兜底：APP 图标
                bmp = appIconBitmap(appContext)?.let { scaleDown(it, maxDim) }
            }
            val result = bmp
            mainHandler.post { onReady(result) }
        }.start()
    }

    private fun downloadBitmap(urlStr: String, maxDim: Int): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", "MusicRadio/1.0")
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                instanceFollowRedirects = true
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val contentType = conn.contentType.orEmpty().lowercase()
            // 只接受图片（有些 favicon 地址返回 html/404 页面）
            if (!contentType.startsWith("image/") && !contentType.contains("icon")) {
                Log.w(TAG, "favicon not an image: $urlStr ($contentType)")
                return null
            }
            val bytes = conn.inputStream.use { it.readBytes().take(MAX_BYTES).toByteArray() }
            if (bytes.isEmpty()) return null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            var sample = 1
            while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (e: Exception) {
            Log.w(TAG, "download artwork failed ($urlStr): ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun scaleDown(bmp: Bitmap, maxDim: Int): Bitmap {
        if (bmp.width <= maxDim && bmp.height <= maxDim) return bmp
        val scale = maxDim.toFloat() / maxOf(bmp.width, bmp.height)
        val w = (bmp.width * scale).toInt().coerceAtLeast(1)
        val h = (bmp.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bmp, w, h, true)
    }
}
