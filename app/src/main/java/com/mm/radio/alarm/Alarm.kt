package com.mm.radio.alarm

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * 一个闹铃：到点自动播放所选电台。
 * 电台信息以快照形式存进闹铃（uuid/台名/分类/流地址/码率/格式/logo），
 * 到点触发时进程可能还没启动、台单也可能还没加载好，快照让接收器不用查仓库就能直接播。
 * daysMask：重复日期位掩码，0 = 仅一次；星期一 = 1 << 0 … 星期日 = 1 << 6。
 */
data class Alarm(
    val id: Int,
    val hour: Int, // 0-23
    val minute: Int, // 0-59
    val stationUuid: String,
    val stationName: String,
    val stationCategory: String,
    val stationUrls: List<String>,
    val stationBitrate: Int = 0,
    val stationCodec: String = "",
    val stationFavicon: String = "",
    val daysMask: Int = DAYS_WEEKDAYS,
    val enabled: Boolean = true,
) {
    /** 列表里的大字时间，如 "07:30" */
    val timeText: String get() = "%02d:%02d".format(hour, minute)

    /** 列表里的重复文案，如 "周一至周五" / "每天" / "仅一次" */
    val repeatText: String get() = formatRepeat(daysMask)

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("hour", hour)
        o.put("minute", minute)
        o.put("stationUuid", stationUuid)
        o.put("stationName", stationName)
        o.put("stationCategory", stationCategory)
        o.put("stationUrls", JSONArray(stationUrls))
        o.put("stationBitrate", stationBitrate)
        o.put("stationCodec", stationCodec)
        o.put("stationFavicon", stationFavicon)
        o.put("daysMask", daysMask)
        o.put("enabled", enabled)
        return o
    }

    companion object {
        const val DAY_MON = 1 // 1 << 0
        const val DAY_TUE = 2 // 1 << 1
        const val DAY_WED = 4 // 1 << 2
        const val DAY_THU = 8 // 1 << 3
        const val DAY_FRI = 16 // 1 << 4
        const val DAY_SAT = 32 // 1 << 5
        const val DAY_SUN = 64 // 1 << 6
        const val DAYS_WEEKDAYS = DAY_MON or DAY_TUE or DAY_WED or DAY_THU or DAY_FRI // 31
        const val DAYS_EVERYDAY = DAYS_WEEKDAYS or DAY_SAT or DAY_SUN // 127
        const val DAYS_WEEKEND = DAY_SAT or DAY_SUN // 96

        fun fromJson(o: JSONObject): Alarm? {
            return try {
                val urls = ArrayList<String>()
                val ja = o.optJSONArray("stationUrls")
                if (ja != null) for (i in 0 until ja.length()) urls.add(ja.getString(i))
                if (urls.isEmpty()) return null
                Alarm(
                    id = o.optInt("id", 0),
                    hour = o.optInt("hour", 7),
                    minute = o.optInt("minute", 30),
                    stationUuid = o.optString("stationUuid"),
                    stationName = o.optString("stationName"),
                    stationCategory = o.optString("stationCategory"),
                    stationUrls = urls,
                    stationBitrate = o.optInt("stationBitrate", 0),
                    stationCodec = o.optString("stationCodec"),
                    stationFavicon = o.optString("stationFavicon"),
                    daysMask = o.optInt("daysMask", DAYS_WEEKDAYS),
                    enabled = o.optBoolean("enabled", true),
                )
            } catch (e: Exception) {
                null
            }
        }

        /** Calendar.DAY_OF_WEEK（1=周日 … 7=周六）转 daysMask 里的位。 */
        fun dayBitForDow(dow: Int): Int = when (dow) {
            Calendar.MONDAY -> DAY_MON
            Calendar.TUESDAY -> DAY_TUE
            Calendar.WEDNESDAY -> DAY_WED
            Calendar.THURSDAY -> DAY_THU
            Calendar.FRIDAY -> DAY_FRI
            Calendar.SATURDAY -> DAY_SAT
            Calendar.SUNDAY -> DAY_SUN
            else -> 0
        }

        fun formatRepeat(mask: Int): String {
            if (mask == 0) return "仅一次"
            if (mask == DAYS_EVERYDAY) return "每天"
            if (mask == DAYS_WEEKDAYS) return "周一至周五"
            if (mask == DAYS_WEEKEND) return "周六、周日"
            val names = listOf(
                DAY_MON to "周一", DAY_TUE to "周二", DAY_WED to "周三", DAY_THU to "周四",
                DAY_FRI to "周五", DAY_SAT to "周六", DAY_SUN to "周日",
            )
            return names.filter { (bit, _) -> mask and bit != 0 }
                .joinToString("、") { it.second }
        }

        /**
         * 下一次触发时间（毫秒）。今天这个时间还没到就今天，否则找下一个符合重复日的日期；
         * 仅一次（daysMask=0）时今天过了就明天。8 天内一定能找到（重复日最迟下周同一天）。
         */
        fun nextTriggerMillis(alarm: Alarm, nowMs: Long = System.currentTimeMillis()): Long {
            val base = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            for (offset in 0..7) {
                val c = (base.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, offset) }
                if (alarm.daysMask != 0 &&
                    (alarm.daysMask and dayBitForDow(c.get(Calendar.DAY_OF_WEEK))) == 0
                ) continue
                c.set(Calendar.HOUR_OF_DAY, alarm.hour)
                c.set(Calendar.MINUTE, alarm.minute)
                if (c.timeInMillis > nowMs) return c.timeInMillis
            }
            // 正常走不到这里（重复闹铃 7 天内必有符合的日期，仅一次在 offset=1 就返回）；
            // 兜底：明天的这个时间。
            return (base.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, alarm.hour)
                set(Calendar.MINUTE, alarm.minute)
            }.timeInMillis
        }
    }
}
