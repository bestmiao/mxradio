package com.mm.radio

import android.content.Context
import android.content.SharedPreferences
import java.util.Calendar

/**
 * 定时播放设置：独立 prefs 文件 scheduled_play，不动收藏（radio_prefs）
 * 和台单缓存。默认：关闭、07:40、周一到周五、播“上次听的台”。
 *
 * 已知限制（2026-12-09 的教训：用户早上 07:30 的闹钟没响过，疑似后台被杀）：
 * AlarmManager.setAlarmClock 虽然是系统时钟可见、最抗后台清理的闹钟形式，
 * 且不需要 SCHEDULE_EXACT_ALARM 权限，但 ColorOS 等国产 ROM 仍可能限制
 * 自启动 / 后台运行，导致到点收不到广播或服务起不来。到点不响时，要去系统
 * 设置里给 MXRadio 开启“自启动”和“后台运行允许”。这条也写在设置页底部提示里。
 */
class ScheduledPlayPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    var hour: Int
        get() = prefs.getInt(KEY_HOUR, DEFAULT_HOUR)
        set(v) = prefs.edit().putInt(KEY_HOUR, v).apply()

    var minute: Int
        get() = prefs.getInt(KEY_MINUTE, DEFAULT_MINUTE)
        set(v) = prefs.edit().putInt(KEY_MINUTE, v).apply()

    /** 重复日期位掩码：bit 0 = 周一 … bit 6 = 周日；默认周一到周五（0b00011111）。 */
    var daysMask: Int
        get() = prefs.getInt(KEY_DAYS_MASK, DEFAULT_DAYS_MASK)
        set(v) = prefs.edit().putInt(KEY_DAYS_MASK, v).apply()

    /** 固定要播的台 uuid；空 = 播“上次听的台”。 */
    var stationUuid: String
        get() = prefs.getString(KEY_STATION_UUID, "").orEmpty()
        set(v) = prefs.edit().putString(KEY_STATION_UUID, v).apply()

    /** 上次听过的台 uuid（RadioService 每次播台时记；只读，不由界面改）。 */
    val lastPlayedUuid: String
        get() = prefs.getString(KEY_LAST_PLAYED_UUID, "").orEmpty()

    fun recordLastPlayed(uuid: String) {
        if (uuid.isEmpty()) return
        prefs.edit().putString(KEY_LAST_PLAYED_UUID, uuid).apply()
    }

    fun isDayEnabled(dayOfWeek: Int): Boolean =
        daysMask and (1 shl dayIndex(dayOfWeek)) != 0

    fun setDayEnabled(dayOfWeek: Int, on: Boolean) {
        val bit = 1 shl dayIndex(dayOfWeek)
        daysMask = if (on) daysMask or bit else daysMask and bit.inv()
    }

    /** 下一次触发时间（毫秒）；未开启或没选任何日期时返回 null。 */
    fun nextTriggerMillis(nowMs: Long = System.currentTimeMillis()): Long? {
        if (!enabled) return null
        val mask = daysMask
        if (mask == 0) return null
        val base = Calendar.getInstance().apply { timeInMillis = nowMs }
        for (offset in 0..7) {
            val c = (base.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, offset)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (c.timeInMillis <= nowMs) continue
            if (mask and (1 shl dayIndex(c.get(Calendar.DAY_OF_WEEK))) != 0) {
                return c.timeInMillis
            }
        }
        return null
    }

    /** 下次播放文案，如“下次明天 07:40 · 周五”；没选日期时返回“请选择重复日期”。 */
    fun nextTriggerText(nowMs: Long = System.currentTimeMillis()): String {
        val next = nextTriggerMillis(nowMs) ?: return "请选择重复日期"
        val cal = Calendar.getInstance().apply { timeInMillis = next }
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val dayDiff = daysBetween(nowCal, cal)
        val dayLabel = when (dayDiff) {
            0 -> "今天"
            1 -> "明天"
            2 -> "后天"
            else -> weekdayName(cal.get(Calendar.DAY_OF_WEEK))
        }
        val time = "%02d:%02d".format(hour, minute)
        return "下次$dayLabel $time · ${weekdayName(cal.get(Calendar.DAY_OF_WEEK))}"
    }

    /** Calendar.DAY_OF_WEEK（周日=1 … 周六=7）→ 位掩码下标（周一=0 … 周日=6）。 */
    private fun dayIndex(dayOfWeek: Int): Int = (dayOfWeek + 5) % 7

    private fun weekdayName(dayOfWeek: Int): String = when (dayOfWeek) {
        Calendar.MONDAY -> "周一"
        Calendar.TUESDAY -> "周二"
        Calendar.WEDNESDAY -> "周三"
        Calendar.THURSDAY -> "周四"
        Calendar.FRIDAY -> "周五"
        Calendar.SATURDAY -> "周六"
        else -> "周日"
    }

    private fun daysBetween(from: Calendar, to: Calendar): Int {
        fun atMidnight(c: Calendar) = (c.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return ((atMidnight(to).timeInMillis - atMidnight(from).timeInMillis) / 86_400_000L).toInt()
    }

    companion object {
        const val PREFS_NAME = "scheduled_play"
        const val DEFAULT_HOUR = 7
        const val DEFAULT_MINUTE = 40
        /** 周一到周五：bit 0–4 置位。 */
        const val DEFAULT_DAYS_MASK = 0b00011111

        private const val KEY_ENABLED = "enabled"
        private const val KEY_HOUR = "hour"
        private const val KEY_MINUTE = "minute"
        private const val KEY_DAYS_MASK = "days_mask"
        private const val KEY_STATION_UUID = "station_uuid"
        private const val KEY_LAST_PLAYED_UUID = "last_played_uuid"
    }
}
