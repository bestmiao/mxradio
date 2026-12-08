package com.mm.radio

import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.mm.radio.data.ArtworkLoader
import com.mm.radio.data.StationRepository
import com.mm.radio.player.PlayerState
import com.mm.radio.ui.StationAdapter
import kotlinx.coroutines.launch

/**
 * 播放详情页：点电台 / 点底部播放条进入。
 * 大封面 + 台名 + 播放控制（上一台/播放暂停/下一台）+ 喜欢。
 * 闹铃模式（闹铃响起时全屏弹出）：右上角显示“闹铃 HH:mm”徽章，底部多一个红色
 * “关闭闹钟”按钮，点一下彻底停播；锁屏上也能显示。
 */
class PlayerDetailActivity : AppCompatActivity() {

    companion object {
        /** 闹铃模式：从 AlarmReceiver 的全屏通知进来。 */
        const val EXTRA_ALARM_MODE = "alarm_mode"
        /** 闹铃时间，如 "07:30"，显示在徽章上。 */
        const val EXTRA_ALARM_TIME = "alarm_time"
    }

    private lateinit var repository: StationRepository
    private var mediaController: MediaController? = null

    private lateinit var artworkView: ImageView
    private lateinit var iconView: TextView
    private lateinit var nameView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var sourceView: TextView
    private lateinit var playPauseBtn: ImageButton
    private lateinit var favIconView: ImageView
    private lateinit var favTextView: TextView

    /** 闹铃模式：true = 这次是闹铃响起弹出的全屏播放页。 */
    private var isAlarmMode = false
    /** 闹铃模式下是否已经见过一次台（用来区分“播放还没开始”和“已经停播”）。 */
    private var hasSeenStation = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player_detail)
        repository = StationRepository(applicationContext)

        isAlarmMode = intent.getBooleanExtra(EXTRA_ALARM_MODE, false)
        val alarmTime = intent.getStringExtra(EXTRA_ALARM_TIME).orEmpty()

        artworkView = findViewById(R.id.detail_artwork)
        iconView = findViewById(R.id.detail_icon)
        nameView = findViewById(R.id.detail_name)
        subtitleView = findViewById(R.id.detail_subtitle)
        sourceView = findViewById(R.id.detail_source)
        playPauseBtn = findViewById(R.id.detail_play_pause)
        favIconView = findViewById(R.id.detail_fav_icon)
        favTextView = findViewById(R.id.detail_fav_text)

        if (isAlarmMode) {
            // 锁屏上也能显示 + 亮屏（API 27+ 用方法，API 26 用窗口标志兜底）。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            } else {
                @Suppress("DEPRECATION")
                window.addFlags(
                    android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        or android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                )
            }
            // 闹铃徽章 + 关闭闹钟按钮只在闹铃模式显示。
            val badge = findViewById<TextView>(R.id.detail_alarm_badge)
            badge.text = if (alarmTime.isNotEmpty()) "闹铃 $alarmTime" else "闹铃"
            badge.visibility = View.VISIBLE
            findViewById<View>(R.id.detail_stop_alarm).visibility = View.VISIBLE
            findViewById<View>(R.id.detail_stop_hint).visibility = View.VISIBLE
            // 闹铃模式下 20 秒还没开始播（台一直没来，多半是播失败了），直接关掉，别卡在空白页。
            lifecycleScope.launch {
                kotlinx.coroutines.delay(20000)
                if (!hasSeenStation && !isFinishing) finish()
            }
        }

        findViewById<View>(R.id.detail_close).setOnClickListener { finish() }
        findViewById<View>(R.id.detail_stop_alarm).setOnClickListener {
            // 关闭闹钟 = 彻底停播（不是暂停），停完关掉本页。
            sendServiceAction(RadioService.ACTION_STOP)
            finish()
        }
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
            // 闹铃模式刚打开时播放还没开始（台还没来），别急着关，等一下；
            // 一旦见过台、后来又没了（点了关闭闹钟、停播了），再关。
            if (isAlarmMode && !hasSeenStation) return
            finish()
            return
        }
        hasSeenStation = true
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
        // 立即刷新红心图标和文字：只改仓库不发 PlayerState，updateUi 不会自动跑，不补这行红心就一直不变（2026-12-07 真机反馈）
        updateUi(PlayerState.state.value)
        Toast.makeText(this, if (fav) "已加入喜欢" else "已取消喜欢", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        mediaController?.release()
        super.onDestroy()
    }
}
