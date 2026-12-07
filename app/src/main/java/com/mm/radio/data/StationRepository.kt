package com.mm.radio.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.mm.radio.model.Station
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 台单仓库：内置台 + 本地缓存的 API 台单合并；收藏夹用 SharedPreferences 存 uuid。
 * 自动更新：启动时若上次更新超过 24 小时，在后台拉 Radio Browser，合并后写缓存。
 */
class StationRepository(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("radio_prefs", Context.MODE_PRIVATE)
    private val cacheFile = File(context.filesDir, "stations_cache.json")

    @Volatile
    var stations: List<Station> = SeedStations.all.filterNot { isExcluded(it) }
        private set

    @Volatile
    var lastUpdated: Long = prefs.getLong(KEY_LAST_UPDATED, 0L)
        private set

    /** 收藏的 uuid 集合 */
    fun favorites(): Set<String> =
        prefs.getStringSet(KEY_FAVORITES, emptySet())?.toSet() ?: emptySet()

    fun isFavorite(uuid: String): Boolean = favorites().contains(uuid)

    fun setFavorite(uuid: String, fav: Boolean) {
        val set = favorites().toMutableSet()
        if (fav) set.add(uuid) else set.remove(uuid)
        prefs.edit().putStringSet(KEY_FAVORITES, set).apply()
    }

    /** 启动时调用：先读缓存，再决定是否后台刷新。回调在主线程触发。 */
    fun load(onStationsChanged: () -> Unit) {
        loadCache()
        onStationsChanged()
        if (System.currentTimeMillis() - lastUpdated > REFRESH_INTERVAL_MS) {
            refreshInBackground(onStationsChanged)
        }
    }

    fun refreshInBackground(onStationsChanged: () -> Unit) {
        Thread {
            try {
                val apiStations = RadioBrowserApi.fetchAllStations()
                if (apiStations.isEmpty()) {
                    Log.w(TAG, "API returned no stations, keep current list")
                    return@Thread
                }
                val merged = merge(SeedStations.all, apiStations)
                stations = merged
                saveCache(merged)
                lastUpdated = System.currentTimeMillis()
                prefs.edit().putLong(KEY_LAST_UPDATED, lastUpdated).apply()
                onStationsChanged()
                Log.i(TAG, "Refreshed stations: ${merged.size} total (${apiStations.size} from API)")
            } catch (e: Exception) {
                Log.w(TAG, "Refresh failed: ${e.message}")
            }
        }.start()
    }

    /**
     * 排除规则（刷新/缓存/内置都走这里）：
     * 地域排除名单（BlockedStations，中国大陆/香港播不了的台）。
     * 非音乐台在 RadioBrowserApi.parseStation 里就拦住了（Station 不存 tags），
     * 内置台则在 SeedStations.kt 里人工审计过；码率不再设限
     * （≥128 kbps 硬规则已于 2026-12-06 取消）。
     */
    private fun isExcluded(s: Station): Boolean {
        return BlockedStations.isBlocked(s)
    }

    /**
     * 合并：API 台优先补充新台；同名台把 API 地址并进候选列表（自动换源用）；
     * 内置台的分类/信息保留。
     * 排除名单里的台（地域限制下架 / 非音乐）永远不进列表，刷新也加不回来。
     */
    private fun merge(seed: List<Station>, api: List<Station>): List<Station> {
        val byUuid = LinkedHashMap<String, Station>()
        val byName = HashMap<String, Station>()
        for (s in seed) {
            if (isExcluded(s)) continue
            byUuid[s.uuid] = s
            byName[s.name.lowercase()] = s
        }
        for (a in api) {
            if (isExcluded(a)) continue
            val station = a.copy(category = Station.normalizeCategory(a.category))
            val sameName = byName[station.name.lowercase()]
            if (sameName != null) {
                // 同名：把新地址并进候选列表（去重，最多 4 个）
                val urls = (sameName.urls + station.urls).distinct().take(4)
                val merged = sameName.copy(urls = urls)
                byUuid[sameName.uuid] = merged
                byName[sameName.name.lowercase()] = merged
            } else if (!byUuid.containsKey(station.uuid)) {
                byUuid[station.uuid] = station
                byName[station.name.lowercase()] = station
            }
        }
        return byUuid.values.toList()
    }

    private fun loadCache() {
        try {
            if (!cacheFile.exists()) return
            val json = cacheFile.readText()
            val arr = JSONArray(json)
            val list = ArrayList<Station>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val urls = ArrayList<String>()
                val ja = o.optJSONArray("urls")
                if (ja != null) for (j in 0 until ja.length()) urls.add(ja.getString(j))
                if (urls.isEmpty()) continue
                val station = Station(
                    uuid = o.optString("uuid"),
                    name = o.optString("name"),
                    category = Station.normalizeCategory(o.optString("category")),
                    urls = urls,
                    bitrate = o.optInt("bitrate", 0),
                    codec = o.optString("codec"),
                    fromApi = o.optBoolean("fromApi", false),
                    favicon = o.optString("favicon"),
                )
                // 旧缓存里可能还有已下架的台（地域限制 / 非音乐 / 已取消的纯音乐分类），读进来时一并排除
                if (isExcluded(station)) continue
                if (station.category == "纯音乐") continue // 纯音乐分类已取消（2026-12-07），旧缓存里的该类台不再显示
                list.add(station)
            }
            if (list.isNotEmpty()) stations = list
        } catch (e: Exception) {
            Log.w(TAG, "loadCache failed: ${e.message}")
        }
    }

    private fun saveCache(list: List<Station>) {
        try {
            val arr = JSONArray()
            for (s in list) {
                val o = JSONObject()
                o.put("uuid", s.uuid)
                o.put("name", s.name)
                o.put("category", s.category)
                o.put("urls", JSONArray(s.urls))
                o.put("bitrate", s.bitrate)
                o.put("codec", s.codec)
                o.put("fromApi", s.fromApi)
                o.put("favicon", s.favicon)
                arr.put(o)
            }
            cacheFile.writeText(arr.toString())
        } catch (e: Exception) {
            Log.w(TAG, "saveCache failed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "StationRepository"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_LAST_UPDATED = "last_updated"
        const val REFRESH_INTERVAL_MS = 24L * 60 * 60 * 1000 // 每天最多刷新一次
    }
}
