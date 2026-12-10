package com.mm.radio

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.mm.radio.data.StationRepository

/**
 * 定时播放触发器：到点（默认工作日 07:40）自动打开电台播放。
 *
 * - 用 AlarmManager.setAlarmClock：闹钟会显示在系统时钟里，是最抗后台清理的
 *   形式，且不需要 SCHEDULE_EXACT_ALARM 权限（setAlarmClock 不受该权限限制）。
 * - 触发后立刻排下一次；开机（BOOT_COMPLETED）后重排。
 * - 播哪个台：固定台优先 → 上次听的台 → 台单第一个；固定/上次的台已被删
 *   就顺延到下一候选（不在台单里就跳过）。
 *
 * 已知限制（2026-12-09 的教训：用户早上 07:30 的闹钟没响过，疑似后台被杀）：
 * ColorOS 等国产 ROM 可能限制自启动 / 后台运行——即使闹钟响了，广播收不到
 * 或 startForegroundService 起不来，照样播不出。到点不响时，要去系统设置里
 * 给 MXRadio 开启“自启动”和“后台运行允许”。这条也写在设置页底部提示里。
 */
class ScheduledPlayReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            ACTION_SCHEDULED_PLAY -> {
                // 开关可能在排好闹钟之后被关掉： stale 的闹钟到点先校验一次
                if (!ScheduledPlayPrefs(app).enabled) return
                // 先排下一次（排闹钟失败也不影响这次播放）
                scheduleNext(app)
                playScheduledStation(app)
            }
            Intent.ACTION_BOOT_COMPLETED -> {
                // 开机重排：闹钟不跨重启，关机再开必须重新排
                scheduleNext(app)
            }
        }
    }

    /** 解析要播的台并用前台服务播起来（复用 RadioService 的冷启动占位前台逻辑）。 */
    private fun playScheduledStation(context: Context) {
        val prefs = ScheduledPlayPrefs(context)
        val repo = StationRepository(context)
        repo.load {} // 先读缓存，台单立即可用（loadCache 是同步的）
        val list = repo.stations
        if (list.isEmpty()) {
            Log.w(TAG, "Scheduled play: station list empty, skip")
            return
        }
        val fixed = prefs.stationUuid.takeIf { it.isNotEmpty() }
            ?.let { uuid -> list.firstOrNull { it.uuid == uuid } }
        val last = prefs.lastPlayedUuid.takeIf { it.isNotEmpty() }
            ?.let { uuid -> list.firstOrNull { it.uuid == uuid } }
        val station = fixed ?: last ?: list.first()
        Log.i(TAG, "Scheduled play: playing ${station.name}")
        val intent = Intent(context, RadioService::class.java).apply {
            action = RadioService.ACTION_PLAY_STATION
            putExtra(RadioService.EXTRA_UUID, station.uuid)
            putExtra(RadioService.EXTRA_NAME, station.name)
            putExtra(RadioService.EXTRA_CATEGORY, station.category)
            putStringArrayListExtra(RadioService.EXTRA_URLS, ArrayList(station.urls))
            putExtra(RadioService.EXTRA_BITRATE, station.bitrate)
            putExtra(RadioService.EXTRA_CODEC, station.codec)
            putExtra(RadioService.EXTRA_FAVICON, station.favicon)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    companion object {
        private const val TAG = "ScheduledPlay"
        const val ACTION_SCHEDULED_PLAY = "com.mm.radio.SCHEDULED_PLAY"
        private const val REQUEST_CODE_TRIGGER = 7001
        private const val REQUEST_CODE_SHOW_APP = 7002

        private fun triggerPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, ScheduledPlayReceiver::class.java).apply {
                action = ACTION_SCHEDULED_PLAY
            }
            return PendingIntent.getBroadcast(
                context, REQUEST_CODE_TRIGGER, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /** 系统时钟里点闹钟打开的入口：回到主界面。 */
        private fun showAppPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
            return PendingIntent.getActivity(
                context, REQUEST_CODE_SHOW_APP, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /** 按当前设置排下一次；未开启或没选日期时取消已排的闹钟。 */
        fun scheduleNext(context: Context) {
            val prefs = ScheduledPlayPrefs(context.applicationContext)
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = triggerPendingIntent(context)
            val next = prefs.nextTriggerMillis()
            if (next == null) {
                am.cancel(pi)
                return
            }
            am.setAlarmClock(AlarmManager.AlarmClockInfo(next, showAppPendingIntent(context)), pi)
            Log.i(TAG, "Next scheduled play at $next")
        }

        fun cancel(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            am.cancel(triggerPendingIntent(context))
        }
    }
}
