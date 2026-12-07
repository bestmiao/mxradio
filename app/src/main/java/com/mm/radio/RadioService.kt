package com.mm.radio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.mm.radio.data.ArtworkLoader
import com.mm.radio.data.RadioBrowserApi
import com.mm.radio.data.StationRepository
import com.mm.radio.model.Station
import com.mm.radio.player.PlayerState
import com.mm.radio.widget.RadioWidgetProvider
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 后台播放服务：MediaSessionService + ExoPlayer。
 * - 前台服务 + 媒体通知（MediaSessionService 自动提供），切后台继续播。
 * - 自动换源（全在 Service 里跑，与界面无关，后台/锁屏也一样生效）：
 *   播不了（onPlayerError，或 8 秒内没进 READY）就自动试下一个候选地址；
 *   一个台的全部源都失败 → 自动切到列表里的下一个台继续播；
 *   整张台单都播不了才停，并在通知栏提示“播放已结束”。
 * - 耳机拔出自动暂停（ExoPlayer 的 handleAudioBecomingNoisy）。
 * - 封面：MediaSession 的标题固定为台名，封面用台的 favicon logo（缓存/下载），
 *   没有 logo 或下载失败时用 APP 图标兜底。流里的 ICY 标题（如 ADWTAG_xxx）
 *   会被拦截，不会盖掉台名。
 * - 桌面插件：台切换/播放状态变化时刷新插件。
 */
class RadioService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentStation: Station? = null
    private var candidates: List<String> = emptyList()
    private var candidateIndex = 0
    private var readyTimeout: Runnable? = null
    private var startTimeMs = 0L
    /** 自动切台链：本轮因“全部源失败”而跳过的台（防整单循环）；手动选台/手动切台时清空。 */
    private val autoFailChain = LinkedHashSet<String>()
    /** 当前台的规范元数据（标题=台名）。封面下载好后会带上 artworkData 再更新一次。 */
    private var canonicalMetadata: MediaMetadata? = null
    /** ICY 垃圾标题防循环：上次处理过的垃圾标题 + 时间（同一标题 120 秒内只处理一次）。 */
    private var lastIcyRevertTitle: String? = null
    private var lastIcyRevertMs = 0L

    companion object {
        private const val TAG = "RadioService"
        const val ACTION_PLAY_STATION = "com.mm.radio.PLAY_STATION"
        const val ACTION_TOGGLE = "com.mm.radio.TOGGLE"
        const val ACTION_NEXT_STATION = "com.mm.radio.NEXT_STATION"
        const val ACTION_PREV_STATION = "com.mm.radio.PREV_STATION"
        const val EXTRA_UUID = "uuid"
        const val EXTRA_NAME = "name"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_URLS = "urls"
        const val EXTRA_BITRATE = "bitrate"
        const val EXTRA_CODEC = "codec"
        const val EXTRA_FAVICON = "favicon"
        private const val READY_TIMEOUT_MS = 8_000L // 8 秒没 READY 就当播不了，换源（用户定：5 秒太紧、15 秒太久，8 秒正好）
        private const val ICY_REVERT_COOLDOWN_MS = 120_000L // 同一 ICY 垃圾标题 120 秒内只处理一次
        private const val CHANNEL_ID = "mxradio_playback" // 播放已结束通知的渠道
        private const val NOTIFY_ID_ENDED = 1001

        /** "自动更新于今天" 这种文案用：传上次更新时间戳，返回今天/昨天/x天前。 */
        fun updatedText(lastUpdated: Long): String {
            if (lastUpdated <= 0L) return "自动更新于首次启动"
            val now = System.currentTimeMillis()
            val diffDays = (now - lastUpdated) / (24 * 60 * 60 * 1000)
            return when (diffDays) {
                0L -> "自动更新于今天"
                1L -> "自动更新于昨天"
                else -> "自动更新于 ${diffDays}天前"
            }
        }

        fun todayText(): String =
            SimpleDateFormat("M月d日", Locale.CHINA).format(Date())
    }

    override fun onCreate() {
        super.onCreate()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        // 缓冲加大（2026-12-06 用户要求：播放更流畅，起播慢 1–2 秒可以接受）：
        // Media3 默认 min/max 50s、起播 2.5s、重缓冲后 5s；这里改成
        // min 60s / max 120s / 起播 5s / 重缓冲后 10s——网络抖动时不断流。
        // HLS 直播的实际缓冲还受播放列表窗口限制；MP3/AAC 直播流吃满 120s。
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                60_000,  // minBufferMs：至少攒 60 秒音频才认为缓冲够
                120_000, // maxBufferMs：最多攒 120 秒（约 1–5 MB，内存无压力）
                5_000,   // bufferForPlaybackMs：起播前先攒 5 秒（起播慢约 1–2 秒）
                10_000   // bufferForPlaybackAfterRebufferMs：卡住后攒够 10 秒再续播
            )
            .build()
        player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true) // 自动处理音频焦点
            .setHandleAudioBecomingNoisy(true) // 耳机拔出自动暂停
            .build().apply {
                addListener(playerListener)
            }
        mediaSession = MediaSession.Builder(this, player!!).build()
        Log.i(TAG, "Service created")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_PLAY_STATION -> {
                autoFailChain.clear() // 手动选台：重新开始一轮
                val station = Station(
                    uuid = intent.getStringExtra(EXTRA_UUID).orEmpty(),
                    name = intent.getStringExtra(EXTRA_NAME).orEmpty(),
                    category = intent.getStringExtra(EXTRA_CATEGORY).orEmpty(),
                    urls = intent.getStringArrayListExtra(EXTRA_URLS)?.toList() ?: emptyList(),
                    bitrate = intent.getIntExtra(EXTRA_BITRATE, 0),
                    codec = intent.getStringExtra(EXTRA_CODEC).orEmpty(),
                    favicon = intent.getStringExtra(EXTRA_FAVICON).orEmpty(),
                )
                playStation(station)
            }
            ACTION_TOGGLE -> togglePlayPause()
            ACTION_NEXT_STATION -> playAdjacent(1)
            ACTION_PREV_STATION -> playAdjacent(-1)
        }
        return START_STICKY
    }

    /** 对外：播放指定台（Activity 调 startService 发 Intent；暂停/恢复调 toggle）。 */
    fun playStation(station: Station) {
        if (station.urls.isEmpty()) {
            PlayerState.update { it.copy(error = "该电台没有可用地址") }
            return
        }
        currentStation = station
        candidates = station.urls
        candidateIndex = 0
        // 初始封面：缓存有台 logo 就用台 logo；没有就先用 APP 图标兜底（不留空白），
        // favicon 下载好后再换成台 logo。
        canonicalMetadata = buildMetadata(
            station,
            cachedArtworkBytes(station) ?: appIconBytes()
        )
        PlayerState.clearError()
        PlayerState.update {
            it.copy(
                station = station, isPlaying = false, isBuffering = true,
                sourceIndex = 0, sourceCount = candidates.size,
                trackTitle = null, trackArtist = null
            )
        }
        trySource(0)
        // 封面：缓存没有时后台下载，好了就更新元数据 + 插件
        if (ArtworkLoader.getCached(this, station) == null) {
            ArtworkLoader.load(this, station) { bmp ->
                if (currentStation?.uuid == station.uuid && bmp != null) {
                    canonicalMetadata = buildMetadata(station, bitmapToPngBytes(bmp))
                    // Media3 1.4.1 没有 Player.setMediaMetadata：只能把当前源重挂一次，
                    // 让新元数据（台 logo）进通知/插件。只在 logo 刚下载好时触发一次，
                    // 缓存命中时不走这里，所以之后切回这个台不会再重启。
                    trySource(candidateIndex)
                    RadioWidgetProvider.updateAll(this)
                }
            }
        }
        RadioWidgetProvider.updateAll(this)
        // 同名台可能还有更多备用地址，后台补拉一次（不阻塞播放）
        Thread {
            try {
                val alternates = RadioBrowserApi.fetchAlternates(station.name)
                if (alternates.isNotEmpty()) {
                    val merged = (candidates + alternates).distinct().take(5)
                    if (merged.size > candidates.size) {
                        candidates = merged
                        PlayerState.update { it.copy(sourceCount = merged.size) }
                        Log.i(TAG, "Alternates for ${station.name}: ${merged.size} candidates")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchAlternates failed: ${e.message}")
            }
        }.start()
    }

    /** 桌面插件/通知栏的上/下一台：在当前台单里按顺序切，循环。手动切台清空自动失败链。 */
    private fun playAdjacent(delta: Int) {
        autoFailChain.clear()
        val current = currentStation ?: return
        val repo = StationRepository(applicationContext)
        repo.load {}
        val list = repo.stations
        if (list.isEmpty()) return
        val idx = list.indexOfFirst { it.uuid == current.uuid }
        if (idx < 0) {
            playStation(list.first())
            return
        }
        val next = list[(idx + delta + list.size) % list.size]
        playStation(next)
    }

    /** 自动切台时找下一个台（按台单顺序，循环）；找不到返回 null。 */
    private fun nextStationAfter(current: Station?): Station? {
        val repo = StationRepository(applicationContext)
        repo.load {}
        val list = repo.stations
        if (list.isEmpty()) return null
        if (current == null) return list.first()
        val idx = list.indexOfFirst { it.uuid == current.uuid }
        if (idx < 0) return list.first()
        return list[(idx + 1) % list.size]
    }

    /** 播放已结束的通知（整张台单都播不了时发；点通知回到主界面）。 */
    private fun notifyPlaybackEnded() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "播放状态", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val intent = Intent(this, MainActivity::class.java)
            val pi = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("MXRadio")
                .setContentText("全部电台都播不了，播放已结束")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFY_ID_ENDED, n)
        } catch (e: Exception) {
            Log.w(TAG, "notify playback ended failed: ${e.message}")
        }
    }

    fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying) {
            p.pause()
        } else if (currentStation != null) {
            p.play()
        }
    }

    fun stop() {
        cancelReadyTimeout()
        player?.stop()
        currentStation = null
        canonicalMetadata = null
        PlayerState.update {
            it.copy(
                station = null, isPlaying = false, isBuffering = false,
                trackTitle = null, trackArtist = null
            )
        }
        RadioWidgetProvider.updateAll(this)
    }

    /** 规范元数据：标题永远是台名（不让流里的 ICY 标题盖掉），封面是台 logo 或 APP 图标。 */
    private fun buildMetadata(station: Station, artworkBytes: ByteArray?): MediaMetadata {
        val builder = MediaMetadata.Builder()
            .setTitle(station.name)
            .setArtist("${station.category} · MXRadio")
        if (artworkBytes != null) {
            builder.setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        }
        return builder.build()
    }

    /**
     * 流标题是不是像文件标签的垃圾（如 ADWTAG_165000）：
     * 无空格、全大写字母/数字/下划线/连字符/点、且含数字、长度 ≥ 6。
     * 正常歌名（带空格、中文、大小写混合）一律放行。
     */
    private fun looksLikeFileTag(title: String): Boolean {
        if (title.contains(' ') || title.length < 6) return false
        if (!title.matches(Regex("[A-Z0-9_\\-.]+" ))) return false
        return title.any { it.isDigit() }
    }

    /**
     * 把流标题解析成（歌手，歌名）；解析不出或明显是广告/台内通知时返回 null。
     * 常见格式：
     * - "Artist - Title"（绝大多数台，如 Only Hits、SomaFM、Capital）
     * - "Title ~ Artist ~ Album ~ ..."（Virgin Radio Italy 的 ~ 分隔格式）
     * - "ADWTAG_155000 - Artist - Title"（Only Hits 在标题前加的广告标签，先去掉）
     * - "Title - Artist"（少数古典/公共台是这个顺序）。
     * 只有歌名、没有歌手时返回 (null, 歌名)。
     */
    private fun parseTrackTitle(raw: String): Pair<String?, String>? {
        var title = raw.trim()
        if (title.isEmpty()) return null
        // 去掉开头的广告标签：ADWTAG_155000 - ...
        title = title.replace(Regex("^[A-Z]{2,}_\\d+\\s*-\\s*"), "")
        // 广告/链接/台内通知不是歌：直接不要
        val lower = title.lowercase()
        if (title.contains("http://") || title.contains("https://") || title.contains("www.")) return null
        if (lower.startsWith("tracklist:") || lower.startsWith("listen live") ||
            lower.startsWith("advertisement") || lower.startsWith("ad break")
        ) return null
        // 多段用 " | " 拼在一起时只取第一段（如 Frisky 的 "A - B | C - D | ..."）
        title = title.split(" | ").firstOrNull()?.trim().orEmpty()
        if (title.isEmpty()) return null
        val dash = title.split(" - ", limit = 2)
        if (dash.size == 2 && dash[0].isNotBlank() && dash[1].isNotBlank()) {
            val artist = dash[0].trim()
            val track = dash[1].trim()
            // 歌手看起来像域名（discover.com 这种广告）就不要
            if (artist.matches(Regex("(?i)[a-z0-9\\-]+\\.(com|fm|net|org|de|it|nl|fr|co|io)\\b.*"))) return null
            return artist to track
        }
        val tilde = title.split("~").map { it.trim() }.filter { it.isNotEmpty() }
        if (tilde.size >= 2) return tilde[0] to tilde[1]
        return null to title
    }

    /** 缓存里已有的封面图字节（没有则 null；下载是异步的，由 ArtworkLoader.load 回填）。 */
    private fun cachedArtworkBytes(station: Station): ByteArray? {
        val bmp = ArtworkLoader.getCached(this, station) ?: return null
        return bitmapToPngBytes(bmp)
    }

    /** APP 图标的 PNG 字节（兜底封面）。 */
    private fun appIconBytes(): ByteArray? {
        val bmp = ArtworkLoader.appIconBitmap(this) ?: return null
        return bitmapToPngBytes(bmp)
    }

    private fun bitmapToPngBytes(bmp: Bitmap): ByteArray? {
        return try {
            ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
                out.toByteArray()
            }
        } catch (e: Exception) {
            Log.w(TAG, "bitmap to bytes failed: ${e.message}")
            null
        }
    }

    private fun trySource(index: Int) {
        val p = player ?: return
        if (index >= candidates.size) {
            // 一个台的全部候选都失败：自动切到列表里的下一个台继续播；
            // 整张台单都试过一遍才停，并在通知栏提示。
            // （全在 Service 里跑：onPlayerError / 8 秒 READY 超时都挂在 Service 的
            // 播放器上，后台、锁屏、切到别的 APP 时照样触发，不依赖界面。）
            cancelReadyTimeout()
            p.stop()
            val failed = currentStation
            if (failed != null) autoFailChain.add(failed.uuid)
            val next = nextStationAfter(failed)
            if (next == null || autoFailChain.contains(next.uuid)) {
                Log.w(TAG, "All stations failed (${autoFailChain.size} tried), stopping")
                autoFailChain.clear()
                PlayerState.update {
                    it.copy(isPlaying = false, isBuffering = false, error = "全部电台都播不了")
                }
                notifyPlaybackEnded()
                return
            }
            Log.i(TAG, "All ${candidates.size} sources failed for ${failed?.name}, auto-advancing to ${next.name}")
            playStation(next)
            return
        }
        candidateIndex = index
        val url = candidates[index]
        Log.i(TAG, "Trying source ${index + 1}/${candidates.size}: $url")
        PlayerState.update { it.copy(sourceIndex = index, sourceCount = candidates.size, isBuffering = true) }
        val mediaItem = MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(canonicalMetadata ?: MediaMetadata.Builder().setTitle(currentStation?.name).build())
            .build()
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("MusicRadio/1.0")
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setAllowCrossProtocolRedirects(true)
        val source = if (url.contains(".m3u8", ignoreCase = true)) {
            HlsMediaSource.Factory(httpFactory).createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(httpFactory).createMediaSource(mediaItem)
        }
        startTimeMs = System.currentTimeMillis()
        p.setMediaSource(source)
        p.prepare()
        p.play()
        scheduleReadyTimeout()
    }

    private fun scheduleReadyTimeout() {
        cancelReadyTimeout()
        val r = Runnable {
            val p = player ?: return@Runnable
            if (p.playbackState != Player.STATE_READY) {
                Log.w(TAG, "Source ${candidateIndex + 1} not READY in ${READY_TIMEOUT_MS}ms, trying next")
                trySource(candidateIndex + 1)
            }
        }
        readyTimeout = r
        mainHandler.postDelayed(r, READY_TIMEOUT_MS)
    }

    private fun cancelReadyTimeout() {
        readyTimeout?.let { mainHandler.removeCallbacks(it) }
        readyTimeout = null
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            val p = player ?: return
            when (state) {
                Player.STATE_READY -> {
                    cancelReadyTimeout()
                    PlayerState.update { it.copy(isPlaying = p.isPlaying, isBuffering = false) }
                    Log.i(TAG, "READY source ${candidateIndex + 1}/${candidates.size} in ${System.currentTimeMillis() - startTimeMs}ms")
                }
                Player.STATE_BUFFERING -> {
                    PlayerState.update { it.copy(isBuffering = true) }
                }
                Player.STATE_IDLE, Player.STATE_ENDED -> {
                    if (state == Player.STATE_ENDED) {
                        // 直播流不该结束；当作断流，换源重试
                        Log.w(TAG, "Stream ended unexpectedly, trying next source")
                        trySource(candidateIndex + 1)
                    }
                }
            }
            RadioWidgetProvider.updateAll(this@RadioService)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            PlayerState.update { it.copy(isPlaying = isPlaying, isBuffering = false) }
            RadioWidgetProvider.updateAll(this@RadioService)
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            // 流里的 ICY 标题（如 ADWTAG_165000...）会盖掉台名：只处理像文件标签的
            // 垃圾标题（无空格、全大写/数字/下划线、带数字），正常歌名放行（有用信息）。
            // Media3 没有直接改元数据的 API，只能重挂当前源；同一垃圾标题 120 秒内
            // 只处理一次，避免流反复送同一个标签时不停重启。
            val station = currentStation ?: return
            val title = mediaMetadata.title?.toString().orEmpty()
            if (title.isNotEmpty() && title != station.name && looksLikeFileTag(title)) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (title == lastIcyRevertTitle && now - lastIcyRevertMs < ICY_REVERT_COOLDOWN_MS) return
                lastIcyRevertTitle = title
                lastIcyRevertMs = now
                Log.i(TAG, "ICY file-tag title '$title' replaced with station name '${station.name}'")
                trySource(candidateIndex)
                return
            }
            // 当前曲目识别（免费路径：流的 ICY/ID3 标题，不用付费指纹服务）：
            // 标题是台名说明流没送曲名——不清除已识别的曲目（重挂源时标题会短暂变回台名；
            // 曲目只在切台/停止时清除）。
            if (title.isEmpty() || title == station.name) return
            val parsed = parseTrackTitle(title) ?: return
            val current = PlayerState.state.value
            if (current.trackTitle != parsed.second || current.trackArtist != parsed.first) {
                Log.i(TAG, "Now playing: ${parsed.first} - ${parsed.second}")
                PlayerState.update {
                    it.copy(
                        trackArtist = parsed.first,
                        trackTitle = parsed.second
                    )
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "Player error on source ${candidateIndex + 1}: ${error.message}")
            // 自动换下一个源
            trySource(candidateIndex + 1)
        }
    }

    override fun onDestroy() {
        cancelReadyTimeout()
        mediaSession?.release()
        player?.release()
        mediaSession = null
        player = null
        super.onDestroy()
    }
}
