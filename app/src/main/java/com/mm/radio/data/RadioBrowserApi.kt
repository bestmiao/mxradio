package com.mm.radio.data

import android.util.Log
import com.mm.radio.model.Station
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Radio Browser API（免费，无需 key，数据库 CC0）。
 * https://www.radio-browser.info/
 * 自动更新源：启动时拉一次，每天最多刷新一次，结果存本地。
 */
object RadioBrowserApi {
    private const val TAG = "RadioBrowserApi"
    private const val BASE = "https://de1.api.radio-browser.info"
    private const val USER_AGENT = "MusicRadio/1.0"
    private const val CONNECT_TIMEOUT = 10_000
    private const val READ_TIMEOUT = 15_000

    private fun get(path: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(BASE + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "GET $path -> ${conn.responseCode}")
                return null
            }
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } catch (e: Exception) {
            Log.w(TAG, "GET $path failed: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** 把一条 API 记录转成 Station；lastcheckok 必须为 1 才会保留。 */
    private fun parseStation(obj: org.json.JSONObject): Station? {
        return try {
            if (obj.optInt("lastcheckok", 0) != 1) return null
            val uuid = obj.optString("stationuuid").ifEmpty { return null }
            val name = obj.optString("name").trim().ifEmpty { return null }
            val url = obj.optString("url_resolved").ifEmpty { obj.optString("url") }.trim()
            if (url.isEmpty()) return null
            // 单次会话令牌地址会过期，不能当备用源
            if (url.contains("wsSession=")) return null
            val language = obj.optString("language").lowercase()
            val tags = obj.optString("tags").lowercase()
            // 只收音乐台（2026-12-06 用户要求）：tags 里有明确非音乐标签
            // （news/talk/sports/宗教等）且没有任何音乐标签 → 丢弃。
            // tags 为空 → 保留（tags 稀疏，不能靠猜删台）。
            if (isNonMusicTags(tags)) return null
            val country = obj.optString("country")
            // 分类（2026-12-06 定，2026-12-07 取消纯音乐）：国语 / 日韩 / 欧美。
            // 器乐/古典/爵士等不再单分一类，按语言/国家归类；国语含粤语 + 海外华语；其余归欧美。
            val category = when {
                language.contains("japanese") || language.contains("korean") ||
                    tags.contains("j-pop") || tags.contains("jpop") ||
                    tags.contains("k-pop") || tags.contains("kpop") ||
                    tags.contains("anime") -> Station.CAT_JP_KR
                language.contains("cantonese") || language.contains("chinese") ||
                    tags.contains("cantonese") || tags.contains("mandopop") ||
                    tags.contains("c-pop") -> Station.CAT_MANDARIN
                country == "China" || country == "Hong Kong" || country == "Taiwan" -> Station.CAT_MANDARIN
                else -> Station.CAT_WESTERN
            }
            Station(
                uuid = uuid,
                name = name,
                category = category,
                urls = listOf(url),
                bitrate = obj.optInt("bitrate", 0),
                codec = obj.optString("codec"),
                fromApi = true,
                favicon = obj.optString("favicon"),
            )
        } catch (e: Exception) {
            Log.w(TAG, "parse station failed: ${e.message}")
            null
        }
    }

    private fun parseList(json: String?): List<Station> {
        if (json.isNullOrBlank()) return emptyList()
        val out = ArrayList<Station>()
        return try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                parseStation(arr.getJSONObject(i))?.let { out.add(it) }
            }
            out
        } catch (e: Exception) {
            Log.w(TAG, "parse list failed: ${e.message}")
            emptyList()
        }
    }

    /** 非音乐判断（tags 小写串）：有非音乐标签且无任何音乐标签 → 非音乐。 */
    fun isNonMusicTags(tagsLower: String): Boolean {
        if (tagsLower.isBlank()) return false
        val tags = tagsLower.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (tags.any { it in MUSIC_TAGS }) return false
        return tags.any { it in NON_MUSIC_TAGS }
    }

    /** 明确的非音乐标签。 */
    private val NON_MUSIC_TAGS = setOf(
        "news", "talk", "sports", "sport", "religion", "religious",
        "christian", "islamic", "politics", "political", "weather",
        "traffic", "drama", "comedy", "education", "educational",
        "kids", "children", "storytelling", "audiobook", "podcast",
        "business", "finance", "health", "science", "information",
        "lifestyle", "full service",
    )
    /** 音乐标签；命中任一即当音乐台。 */
    private val MUSIC_TAGS = setOf(
        "music", "pop", "rock", "jazz", "classical", "dance",
        "electronic", "hip-hop", "hiphop", "r&b", "soul", "country",
        "folk", "metal", "punk", "indie", "k-pop", "kpop", "j-pop",
        "jpop", "anime", "mandopop", "cantopop", "c-pop", "cpop",
        "oldies", "hits", "top 40", "top40", "chillout", "ambient",
        "instrumental", "lounge", "latin", "reggae", "blues", "disco",
        "house", "techno", "trance", "edm", "lofi", "lo-fi",
        "soundtrack", "christmas", "world", "bollywood", "asian",
        "chinese pop", "hong kong music", "japanese music",
        "korean music", "taiwanese pop", "entertainment",
    )

    /** 拉中文台（国语 + 粤语），按点击量排序，各取前 200。 */
    fun fetchChineseStations(): List<Station> {
        val list = ArrayList<Station>()
        list += parseList(get("/json/stations/bylanguage/chinese?order=clickcount&reverse=true&limit=200"))
        list += parseList(get("/json/stations/bylanguage/cantonese?order=clickcount&reverse=true&limit=200"))
        // 按 uuid 去重，保留点击量高的（先返回的优先）
        return list.distinctBy { it.uuid }
    }

    /** 拉英文音乐台（取前 100，过滤为音乐类）。 */
    fun fetchEnglishStations(): List<Station> {
        val list = parseList(get("/json/stations/bylanguage/english?order=clickcount&reverse=true&limit=100"))
        return list.distinctBy { it.uuid }
    }

    /** 拉日韩台：日语 + 韩语 + k-pop / j-pop 标签。 */
    fun fetchJapaneseKoreanStations(): List<Station> {
        val list = ArrayList<Station>()
        list += parseList(get("/json/stations/bylanguage/japanese?order=clickcount&reverse=true&limit=100"))
        list += parseList(get("/json/stations/bylanguage/korean?order=clickcount&reverse=true&limit=100"))
        list += parseList(get("/json/stations/bytag/k-pop?order=clickcount&reverse=true&limit=50"))
        list += parseList(get("/json/stations/bytag/j-pop?order=clickcount&reverse=true&limit=50"))
        return list.distinctBy { it.uuid }
    }

    /** 一次拉全部分类（自动更新用）。 */
    fun fetchAllStations(): List<Station> {
        val list = ArrayList<Station>()
        list += fetchChineseStations()
        list += fetchEnglishStations()
        list += fetchJapaneseKoreanStations()
        return list.distinctBy { it.uuid }
    }

    /** 按台名搜同名台，取全部 url_resolved 做备用源（自动换源用）。 */
    fun fetchAlternates(name: String): List<String> {
        val q = URLEncoder.encode(name, "UTF-8")
        val json = get("/json/stations/search?name=$q&order=clickcount&reverse=true") ?: return emptyList()
        val out = ArrayList<String>()
        return try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                if (obj.optInt("lastcheckok", 0) != 1) continue
                val url = obj.optString("url_resolved").ifEmpty { obj.optString("url") }.trim()
                if (url.isNotEmpty() && !url.contains("wsSession=") && url !in out) out.add(url)
            }
            out
        } catch (e: Exception) {
            Log.w(TAG, "fetchAlternates failed: ${e.message}")
            emptyList()
        }
    }
}
