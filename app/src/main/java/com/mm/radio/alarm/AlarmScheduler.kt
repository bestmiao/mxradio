package com.mm.radio.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.mm.radio.MainActivity

/**
 * 闹铃排程：AlarmManager.setAlarmClock（闹钟专用 API）。
 * - 不用 SCHEDULE_EXACT_ALARM 权限也能精确触发，休眠（Doze）下照样响；
 * - 触发时系统给 APP 一个临时前台服务启动豁免，接收器里可以直接起播放服务；
 * - 状态栏会显示闹铃图标，点图标回到主界面（AlarmClockInfo 的 showIntent）。
 * 闹铃的 PendingIntent 用显式 Intent 指到 AlarmReceiver（不用 intent-filter），
 * requestCode = 闹铃 ID，闹铃之间不会串；排程前先取消旧的，避免改时间后响两次。
 */
object AlarmScheduler {

    const val ACTION_ALARM_FIRE = "com.mm.radio.ALARM_FIRE"
    const val EXTRA_ALARM_JSON = "alarm_json"

    fun schedule(context: Context, alarm: Alarm) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        cancel(context, alarm.id) // 先清掉旧的，避免重复排程
        if (!alarm.enabled) return
        val trigger = Alarm.nextTriggerMillis(alarm)
        val fireIntent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_ALARM_FIRE
            putExtra(EXTRA_ALARM_JSON, alarm.toJson().toString())
        }
        val firePi = PendingIntent.getBroadcast(
            context, alarm.id, fireIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val showIntent = Intent(context, MainActivity::class.java)
        val showPi = PendingIntent.getActivity(
            context, alarm.id, showIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(trigger, showPi), firePi)
        } catch (e: SecurityException) {
            // 兜底：万一精确闹铃权限没拿到（旧版本升级、个别系统），也别崩溃，
            // 改用非精确闹铃（可能晚几分钟响），并记一条日志。
            android.util.Log.w("AlarmScheduler", "setAlarmClock denied, fallback to inexact: ${e.message}")
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, firePi)
        }
    }

    fun cancel(context: Context, alarmId: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val fireIntent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_ALARM_FIRE
        }
        val firePi = PendingIntent.getBroadcast(
            context, alarmId, fireIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(firePi)
        firePi.cancel()
    }

    /** 开机后用：把所有开着的闹铃重新排一遍。 */
    fun scheduleAll(context: Context) {
        AlarmRepository(context).loadAlarms().forEach { schedule(context, it) }
    }
}
