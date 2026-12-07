package com.mm.radio

import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.mm.radio.data.ArtworkLoader
import com.mm.radio.data.StationRepository
import com.mm.radio.model.Station
import com.mm.radio.player.PlayerState
import com.mm.radio.ui.StationAdapter
import kotlinx.coroutines.launch

/**
 * 播放详情页：点电台 / 点底部播放条进入。
 * 大封面 + 台名 + 播放控制（上一台/播放暂停/下一台）+ 喜欢。
 */
class PlayerDetailActivity : AppCompatActivity() {

    private lateinit var repository: StationRepository
    private var mediaController: MediaController? = null

    private lateinit var artworkView: ImageView
    private lateinit var iconView: TextView
    private lateinit var nameView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var sourceView: TextView
    private lateinit var timerTextView: TextView
    private lateinit var timerBtn: ImageButton
    private lateinit var playPauseBtn: ImageButton
    private lateinit var favIconView: ImageView
    private lateinit var favTextView: TextView

    companion object {
        /** 定时关闭可选时长（分钟）。 */
        private val SLEEP_TIMER_PRESETS = intArrayOf(15, 30, 60, 90)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player_detail)
        repository = StationRepository(applicationContext)

        artworkView = findViewById(R.id.detail_artwork)
        iconView = findViewById(R.id.detail_icon)
        nameView = findViewById(R.id.detail_name)
        subtitleView = findViewById(R.id.detail_subtitle)
        sourceView = findViewById(R.id.detail_source)
        timerTextView = findViewById(R.id.detail_timer_text)
        timerBtn = findViewById(R.id.detail_sleep_timer)
        playPauseBtn = findViewById(R.id.detail_play_pause)
        favIconView = findViewById(R.id.detail_fav_icon)
        favTextView = findViewById(R.id.detail_fav_text)

        findViewById<View>(R.id.detail_close).setOnClickListener { finish() }
        timerBtn.setOnClickListener { showSleepTimerDialog() }
        playPauseBtn.setOnClickListener {
            mediaController?.let { if (it.isPlaying) it.pause() else it.play() }
        }
        findViewById<View>(R.id.detail_prev).setOnClickListener {
            sendServiceAction(RadioService.ACTION_PREV_STATION)
        }
        findViewById<View>(R.id.detail_next).setOnClickListener {
            sendServiceAction(RadioService.ACTION_NEXT_STATION)
        }
        findViewById<View>(R.id.detail_fav_row).setOnClickListener { toggleFavorite() }

        lifecycleScope.launch {
            PlayerState.state.collect { state ->
                updateUi(state)
                state.error?.let {
                    Toast.makeText(this@PlayerDetailActivity, it, Toast.LENGTH_SHORT).show()
                    PlayerState.clearError()
                }
            }
        }
        connectMediaController()
    }

    private fun connectMediaController() {
        val token = SessionToken(this, ComponentName(this, RadioService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener({ mediaController = future.get() }, ContextCompat.getMainExecutor(this))
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, RadioService::class.java).apply { this.action = action }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun updateUi(state: PlayerState.State) {
        val station = state.station ?: run {
            finish()
            return
        }
        nameView.text = station.name
        // 副标题：识别到当前曲目就显示曲目（歌手 - 歌名），否则显示台的分类/格式/码率
        subtitleView.text = state.trackText ?: station.subtitle
        val sourceText = if (state.sourceCount > 1) {
            "源 ${state.sourceIndex + 1}/${state.sourceCount}"
        } else {
            "源 1/1"
        }
        val playingText = when {
            state.waitingForNetwork -> "等待网络恢复… · $sourceText"
            state.isBuffering -> "正在连接… · $sourceText"
            state.isPlaying -> "正在播放 · $sourceText"
            else -> "已暂停 · $sourceText"
        }
        sourceView.text = "$playingText · ${RadioService.updatedText(repository.lastUpdated)}"
        // 定时关闭：有定时就显示剩余时间，时钟按钮变红；没定时就隐藏。
        val remainingMs = state.sleepTimerEndMs - SystemClock.elapsedRealtime()
        if (state.sleepTimerEndMs > 0L && remainingMs > 0L) {
            val remainingMin = ((remainingMs + 59_999L) / 60_000L).toInt()
            timerTextView.text = "定时关闭：$remainingMin 分钟后停止"
            timerTextView.visibility = View.VISIBLE
            timerBtn.setColorFilter(ContextCompat.getColor(this, R.color.accent))
        } else {
            timerTextView.visibility = View.GONE
            timerBtn.setColorFilter(ContextCompat.getColor(this, R.color.text_secondary))
        }
        playPauseBtn.setImageResource(
            if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        // 大封面：有台 logo 就显示 logo，没有就显示彩色字块
        iconView.text = station.iconChar
        iconView.setBackgroundColor(StationAdapter.colorFor(station.name))
        val cached = ArtworkLoader.getCached(this, station)
        if (cached != null) {
            artworkView.setImageBitmap(cached)
            artworkView.visibility = View.VISIBLE
            iconView.visibility = View.INVISIBLE
        } else {
            artworkView.visibility = View.GONE
            iconView.visibility = View.VISIBLE
            if (station.favicon.isNotEmpty()) {
                ArtworkLoader.load(this, station, fallbackToAppIcon = false) { bmp ->
                    if (bmp != null && PlayerState.state.value.station?.uuid == station.uuid) {
                        artworkView.setImageBitmap(bmp)
                        artworkView.visibility = View.VISIBLE
                        iconView.visibility = View.INVISIBLE
                    }
                }
            }
        }
        // 喜欢状态
        val fav = repository.isFavorite(station.uuid)
        favIconView.setImageResource(
            if (fav) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        )
        favIconView.setColorFilter(
            if (fav) ContextCompat.getColor(this, R.color.accent)
            else ContextCompat.getColor(this, R.color.text_secondary)
        )
        favTextView.text = if (fav) "已加入喜欢" else "加入喜欢"
    }

    private fun toggleFavorite() {
        val station = PlayerState.state.value.station ?: return
        val fav = !repository.isFavorite(station.uuid)
        repository.setFavorite(station.uuid, fav)
        Toast.makeText(this, if (fav) "已加入喜欢" else "已取消喜欢", Toast.LENGTH_SHORT).show()
    }

    /** 定时关闭选择框：15 / 30 / 60 / 90 分钟；已定时时可取消。 */
    private fun showSleepTimerDialog() {
        val hasTimer = PlayerState.state.value.sleepTimerEndMs > 0L
        val items = mutableListOf<String>()
        SLEEP_TIMER_PRESETS.forEach { items.add("${it}分钟后停止") }
        if (hasTimer) items.add("取消定时")
        AlertDialog.Builder(this)
            .setTitle("定时关闭")
            .setItems(items.toTypedArray()) { _, which ->
                if (hasTimer && which == items.size - 1) {
                    sendServiceAction(RadioService.ACTION_CANCEL_SLEEP_TIMER)
                    Toast.makeText(this, "已取消定时", Toast.LENGTH_SHORT).show()
                } else {
                    val minutes = SLEEP_TIMER_PRESETS[which]
                    val intent = Intent(this, RadioService::class.java).apply {
                        action = RadioService.ACTION_SET_SLEEP_TIMER
                        putExtra(RadioService.EXTRA_SLEEP_MINUTES, minutes)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(intent)
                    } else {
                        startService(intent)
                    }
                    Toast.makeText(this, "已设置 ${minutes}分钟后停止", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    override fun onDestroy() {
        mediaController?.release()
        super.onDestroy()
    }
}
