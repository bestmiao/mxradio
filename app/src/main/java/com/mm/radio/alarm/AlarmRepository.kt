package com.mm.radio.alarm

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * 闹铃存储：SharedPreferences 里一个 JSON 数组（与收藏夹存 uuid 的方式一致，
 * 都是 radio_prefs 风格的本地存储，只是闹铃单独一个 prefs 文件）。
 * 列表按时间排序（小时、分钟）。
 */
class AlarmRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadAlarms(): List<Alarm> {
        val raw = prefs.getString(KEY_ALARMS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<Alarm>()
            for (i in 0 until arr.length()) {
                Alarm.fromJson(arr.getJSONObject(i))?.let { list.add(it) }
            }
            list.sortedWith(compareBy({ it.hour }, { it.minute }))
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveAlarms(list: List<Alarm>) {
        val arr = JSONArray()
        for (a in list) arr.put(a.toJson())
        prefs.edit().putString(KEY_ALARMS, arr.toString()).apply()
    }

    fun upsert(alarm: Alarm) {
        val list = loadAlarms().toMutableList()
        val idx = list.indexOfFirst { it.id == alarm.id }
        if (idx >= 0) list[idx] = alarm else list.add(alarm)
        saveAlarms(list)
    }

    fun delete(id: Int) {
        saveAlarms(loadAlarms().filter { it.id != id })
    }

    fun get(id: Int): Alarm? = loadAlarms().firstOrNull { it.id == id }

    /** 自增 ID（PendingIntent 的 requestCode 也用它，闹铃之间不会串）。 */
    fun nextId(): Int {
        val id = prefs.getInt(KEY_NEXT_ID, 1)
        prefs.edit().putInt(KEY_NEXT_ID, id + 1).apply()
        return id
    }

    companion object {
        private const val PREFS_NAME = "alarm_prefs"
        private const val KEY_ALARMS = "alarms"
        private const val KEY_NEXT_ID = "next_alarm_id"
    }
}
