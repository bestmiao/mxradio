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
 * 自动更新：启动时若上次成功更新在最近一个 6 小时整点（00:00 / 06:00 / 12:00 / 18:00）
 * 之前，在后台拉 Radio Browser，合并后写缓存；失败静默，下次启动再试。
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
        if (isRefreshDue()) {
            refreshInBackground(onStationsChanged)
        }
    }

    /**
     * 到刷新的时间了吗：上次成功刷新是否在最近一个 6 小时整点边界（00:00 / 06:00 / 12:00 / 18:00）之前。
     * 每天最多刷 4 次；失败不记时间（lastUpdated 只在刷新成功后写），下次启动再试。
     * 用设备本地时区的整点（用户要求“从凌晨 00:00 开始”）。
     */
    private fun isRefreshDue(nowMs: Long = System.currentTimeMillis()): Boolean {
        val windowHours = (REFRESH_INTERVAL_MS / 3_600_000L).toInt()
        val boundary = java.util.Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, (get(java.util.Calendar.HOUR_OF_DAY) / windowHours) * windowHours)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        return lastUpdated < boundary
    }

    fun refreshInBackground(onStationsChanged: () -> Unit) {
        Thread {
            try {
                val apiStations = RadioBrowserApi.fetchAllStations()
                if (apiStations.isEmpty()) {
                    Log.w(TAG, "API returned no stations, keep current list")
                    return@Thread
                }
                // 一直失效的内置台去掉：全部候选地址都被 Radio Browser 判定失效，
                // 且上次刷新时也已失效（连续两次确认，避免一次误判删掉好台）。
                // 只清确认失效的；API 没返回的台不作判断，留着。
                val deadUrls = RadioBrowserApi.deadStreamUrls()
                val deadOnce = prefs.getStringSet(KEY_DEAD_ONCE, emptySet())?.toSet() ?: emptySet()
                val allDeadUuids = SeedStations.all.filter { s ->
                    s.urls.isNotEmpty() && s.urls.all { normalizeUrl(it) in deadUrls }
                }.map { it.uuid }.toSet()
                val toRemove = allDeadUuids.intersect(deadOnce)
                if (toRemove.isNotEmpty()) {
                    // 收藏里也一起清掉，免得 喜欢 里留着点不开的空条目
                    val favs = favorites().toMutableSet()
                    if (favs.removeAll(toRemove)) {
                        prefs.edit().putStringSet(KEY_FAVORITES, favs).apply()
                    }
                    Log.i(TAG, "Removed persistently dead seed stations: $toRemove")
                }
                prefs.edit().putStringSet(KEY_DEAD_ONCE, allDeadUuids).apply()
                val seeds = SeedStations.all.filterNot { it.uuid in toRemove }
                val merged = merge(seeds, apiStations)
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
     * 新闻台：按台名 + 地址判断（RadioBrowserApi.isNewsStation），刷新和读缓存都拦——
     * 1.0.5 的教训：旧缓存里的新闻台（1.0.3 加过滤之前合并进来的）读进来时从不过滤，
     * 一直留到现在；从 1.0.6 起，读缓存时也按同一规则清掉。
     * 非音乐台在 RadioBrowserApi.parseStation 里就拦住了（Station 不存 tags），
     * 内置台则在 SeedStations.kt 里人工审计过；码率不再设限
     * （≥128 kbps 硬规则已于 2026-12-06 取消）。
     */
    private fun isExcluded(s: Station): Boolean {
        if (BlockedStations.isBlocked(s)) return true
        if (RadioBrowserApi.isNewsStation(s.name, "", s.primaryUrl)) return true
        if (s.urls.any { it.contains("wsSession=") }) return true
        return false
    }

    /**
     * 合并：API 台优先补充新台；同名台把 API 地址并进候选列表（自动换源用）；
     * 内置台的分类/信息保留。
     * 排除名单里的台（地域限制下架 / 非音乐）永远不进列表，刷新也加不回来。
     * 2026-12-07 1.0.9：同名之外再按流地址去重——内置台中文名和 API 英文名不同时
     * （如内置“香港电台第二台”与 API “RTHK Radio 2”，流地址同为 stm2.rthk.hk/radio2），
     * 只按名字认会把同一个台列两遍；地址命中即合并进内置台（保留内置 uuid/台名/分类）。
     * 2026-12-07 1.0.10：名字比对改用归一化台名（去空格 + 去“高清/HD”后缀）——
     * API 拉回的“891线上音乐台 高清”与内置“891 线上音乐台”只差空格和后缀，
     * 旧的精确比对认不出来，就当新台又加一条，喜欢里出现重复。
     */
    private fun merge(seed: List<Station>, api: List<Station>): List<Station> {
        val byUuid = LinkedHashMap<String, Station>()
        val byName = HashMap<String, Station>()
        val byUrl = HashMap<String, Station>()
        fun index(s: Station) {
            byUuid[s.uuid] = s
            byName[normalizeNameKey(s.name)] = s
            for (u in s.urls) byUrl.putIfAbsent(normalizeUrl(u), s)
        }
        for (s in seed) {
            if (isExcluded(s)) continue
            index(s)
        }
        for (a in api) {
            if (isExcluded(a)) continue
            val station = a.copy(category = Station.normalizeCategory(a.category))
            val sameName = byName[normalizeNameKey(station.name)]
            // 地址匹配：byUrl 里存的是旧对象，用 byUuid 解析到最新合并结果，避免丢地址
            val sameUrl = station.urls.firstNotNullOfOrNull { byUrl[normalizeUrl(it)] }
                ?.let { byUuid[it.uuid] }
            val target = sameName ?: sameUrl
            if (target != null) {
                // 同名或同地址：把新地址并进候选列表（去重，最多 4 个）
                val urls = (target.urls + station.urls).distinct().take(4)
                index(target.copy(urls = urls))
            } else if (!byUuid.containsKey(station.uuid)) {
                index(station)
            }
        }
        return byUuid.values.toList()
    }

    /**
     * 台名归一化（去重用）：小写 + 去掉全部空白（含全角空格）+ 去掉“高清/HD”画质后缀。
     * 2026-12-07 1.0.10：刷新时 API 拉回的“891线上音乐台 高清”与内置“891 线上音乐台”
     * 只差空格和后缀，旧的精确名字比对认不出来，就当新台又加一条，喜欢里出现重复。
     */
    private fun normalizeNameKey(name: String): String {
        return name.lowercase()
            .replace(Regex("[\\s　]+"), "")
            .replace("高清", "")
            .replace("hd", "")
    }

    /**
     * 流地址归一化（去重用）：host 小写 + 去掉尾部斜杠和查询串，不含协议——
     * 同一条流 http/https 只是写法不同，算同一地址（2026-12-07 1.0.10）。
     * 只去掉查询串不影响区分——同一 host+路径不同查询串的流在现有台单里不存在；
     * 端口保留（不同端口视为不同地址）。
     */
    private fun normalizeUrl(url: String): String {
        val raw = url.trim().lowercase()
        return try {
            val u = java.net.URI(raw)
            val host = u.host ?: return raw.substringAfter("://").split("?")[0].trimEnd('/')
            val port = if (u.port != -1) ":${u.port}" else ""
            val path = (u.path ?: "").trimEnd('/')
            "$host$port$path"
        } catch (e: Exception) {
            raw.substringAfter("://").split("?")[0].trimEnd('/')
        }
    }

    /**
     * 列表内去重（读缓存用）：同一台只留第一条，多余条目的地址并进第一条的候选列表。
     * 2026-12-07 1.0.10：旧缓存里已经有重复条目（刷新合并之前攒下的），读缓存时不清掉，
     * 喜欢里会一直显示两条，要等下次刷新才合并；读进来时就按名字 + 地址各认一次。
     */
    private fun dedupeStations(list: List<Station>): List<Station> {
        val kept = LinkedHashMap<String, Station>()
        val byName = HashMap<String, String>()
        val byUrl = HashMap<String, String>()
        for (s in list) {
            val nameKey = normalizeNameKey(s.name)
            val urlKeys = s.urls.map { normalizeUrl(it) }
            val existingUuid = byName[nameKey]
                ?: urlKeys.firstNotNullOfOrNull { byUrl[it] }
            if (existingUuid != null) {
                val target = kept[existingUuid]!!
                val urls = (target.urls + s.urls).distinct().take(4)
                kept[existingUuid] = target.copy(urls = urls)
                for (u in urlKeys) byUrl.putIfAbsent(u, existingUuid)
            } else {
                kept[s.uuid] = s
                byName[nameKey] = s.uuid
                for (u in urlKeys) byUrl.putIfAbsent(u, s.uuid)
            }
        }
        return kept.values.toList()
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
            if (list.isNotEmpty()) stations = dedupeStations(list) // 旧缓存里的重复条目读进来就清掉（1.0.10）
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
        /** 上次刷新时全部候选地址都被 Radio Browser 判定失效的内置台 uuid：连续两次才去掉，避免一次误判删掉好台。 */
        private const val KEY_DEAD_ONCE = "dead_once_uuids"
        /** 台单刷新窗口：6 小时，锚点 00:00 / 06:00 / 12:00 / 18:00（2026-12-07 用户要求，从凌晨 00:00 开始）。
         *  判断不用流逝时长，见 isRefreshDue：上次成功刷新在最近一个整点边界之前才刷。 */
        const val REFRESH_INTERVAL_MS = 6L * 60 * 60 * 1000
    }
}
