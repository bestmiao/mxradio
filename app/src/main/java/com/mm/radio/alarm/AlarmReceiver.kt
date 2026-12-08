package com.mm.radio.alarm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.mm.radio.MainActivity
import com.mm.radio.PlayerDetailActivity
import com.mm.radio.R
import com.mm.radio.RadioService
import org.json.JSONObject

/**
 * 闹铃接收器（Manifest 注册，APP 退出、被杀掉也能收到）：
 * - BOOT_COMPLETED：开机后把所有开着的闹铃重新排程（AlarmManager 的闹铃重启后会丢）。
 * - ACTION_ALARM_FIRE：到点先处理下一次排程（重复闹铃排下一次，仅一次的关掉），
 *   再启动 RadioService 播放闹铃里存的电台快照。setAlarmClock 触发时系统一般会给
 *   前台服务启动豁免；万一被拦住（抛异常），发一条通知让用户点“开始播放”
 *   （通知操作点按可以启动前台服务）。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                Log.i(TAG, "Boot completed, rescheduling alarms")
                AlarmScheduler.scheduleAll(context)
            }
            AlarmScheduler.ACTION_ALARM_FIRE -> {
                val json = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_JSON) ?: return
                val alarm = try {
                    Alarm.fromJson(JSONObject(json))
                } catch (e: Exception) {
                    null
                } ?: return
                Log.i(TAG, "Alarm fired: ${alarm.timeText} ${alarm.stationName}")
                // 先处理下一次排程（即使播放失败，下一次闹铃也不丢）
                val repo = AlarmRepository(context)
                if (alarm.daysMask == 0) {
                    // 仅一次：响完就关掉
                    repo.upsert(alarm.copy(enabled = false))
                    AlarmScheduler.cancel(context, alarm.id)
                } else {
                    AlarmScheduler.schedule(context, alarm)
                }
                startPlayback(context, alarm)
            }
        }
    }

    private fun startPlayback(context: Context, alarm: Alarm) {
        val play = Intent(context, RadioService::class.java).apply {
            action = RadioService.ACTION_PLAY_STATION
            putExtra(RadioService.EXTRA_UUID, alarm.stationUuid)
            putExtra(RadioService.EXTRA_NAME, alarm.stationName)
            putExtra(RadioService.EXTRA_CATEGORY, alarm.stationCategory)
            putStringArrayListExtra(RadioService.EXTRA_URLS, ArrayList(alarm.stationUrls))
            putExtra(RadioService.EXTRA_BITRATE, alarm.stationBitrate)
            putExtra(RadioService.EXTRA_CODEC, alarm.stationCodec)
            putExtra(RadioService.EXTRA_FAVICON, alarm.stationFavicon)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(play)
            } else {
                context.startService(play)
            }
            // 播放起来了，发一条带全屏意图的高优先级闹铃通知：锁屏/灭屏时系统直接
            // 全屏弹出播放页（带“关闭闹钟”按钮），亮屏使用中时显示为悬浮通知，点一下进播放页。
            postAlarmNotification(context, alarm)
        } catch (e: Exception) {
            Log.w(TAG, "startForegroundService failed, posting fallback notification: ${e.message}")
            postFallbackNotification(context, alarm, play)
        }
    }

    /** 闹铃通知（全屏意图）：点开是闹铃模式的播放页，右上角“闹铃 HH:mm”，底部红色“关闭闹钟”。 */
    private fun postAlarmNotification(context: Context, alarm: Alarm) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "闹铃", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val playerIntent = Intent(context, PlayerDetailActivity::class.java).apply {
                putExtra(PlayerDetailActivity.EXTRA_ALARM_MODE, true)
                putExtra(PlayerDetailActivity.EXTRA_ALARM_TIME, alarm.timeText)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val playerPi = PendingIntent.getActivity(
                context, alarm.id, playerIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("闹铃：${alarm.stationName}")
                .setContentText("正在播放，点击关闭闹钟")
                .setContentIntent(playerPi)
                .setFullScreenIntent(playerPi, true)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFY_ID_ALARM + alarm.id, n)
        } catch (e: Exception) {
            Log.w(TAG, "alarm notification failed: ${e.message}")
        }
    }

    /** 兜底通知：点“开始播放”直接起播放服务，点通知本身回主界面。 */
    private fun postFallbackNotification(context: Context, alarm: Alarm, playIntent: Intent) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "闹铃", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val playPi = PendingIntent.getForegroundService(
                context, alarm.id, playIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val openPi = PendingIntent.getActivity(
                context, alarm.id, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("闹铃：${alarm.stationName}")
                .setContentText("点“开始播放”收听")
                .setContentIntent(openPi)
                .addAction(0, "开始播放", playPi)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFY_ID_ALARM + alarm.id, n)
        } catch (e: Exception) {
            Log.w(TAG, "fallback notification failed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "AlarmReceiver"
        private const val CHANNEL_ID = "mxradio_alarm"
        private const val NOTIFY_ID_ALARM = 2000
    }
}
