package com.mm.radio.model

/**
 * 一个电台。urls 是按优先级排列的候选流地址（自动换源时按顺序尝试）。
 * uuid 是 Radio Browser 的 stationuuid，收藏夹用它做稳定 ID；
 * 内置台的 uuid 是 "seed-<slug>"。
 */
data class Station(
    val uuid: String,
    val name: String,
    val category: String, // 中文 / 日韩 / 欧美 / 其他
    val urls: List<String>,
    val bitrate: Int = 0,
    val codec: String = "",
    val fromApi: Boolean = false,
    /** 电台 logo 地址（Radio Browser 的 favicon 字段；内置台由构建时查 API 填入）。 */
    val favicon: String = "",
) {
    val primaryUrl: String get() = urls.firstOrNull().orEmpty()
    val isHls: Boolean get() = primaryUrl.contains(".m3u8", ignoreCase = true)

    /** 列表里显示的副标题，例如 "中文 · HLS · 192k 高音质" */
    val subtitle: String
        get() {
            val fmt = when {
                isHls -> "HLS"
                codec.equals("AAC+", ignoreCase = true) -> "AAC+"
                codec.equals("AAC", ignoreCase = true) -> "AAC"
                codec.equals("MP3", ignoreCase = true) -> "MP3"
                primaryUrl.endsWith(".aac", ignoreCase = true) -> "AAC"
                primaryUrl.endsWith(".mp3", ignoreCase = true) -> "MP3"
                else -> ""
            }
            val br = if (bitrate >= MIN_BITRATE_KBPS) "${bitrate}k 高音质" else if (bitrate > 0) "${bitrate}k" else ""
            return listOf(category, fmt, br).filter { it.isNotEmpty() }.joinToString(" · ")
        }

    /** 图标字：取台名第一个汉字/字母 */
    val iconChar: String get() = name.firstOrNull()?.toString() ?: "♪"

    companion object {
        const val CAT_MANDARIN = "中文"
        const val CAT_JP_KR = "日韩"
        const val CAT_WESTERN = "欧美"
        const val CAT_OTHER = "其他"
        const val CAT_FAVORITE = "收藏"

        /** “高音质”角标的显示阈值（仅展示用，不再是入选规则——码率硬规则已于 2026-12-06 取消）。 */
        const val MIN_BITRATE_KBPS = 128

        /** 旧版本缓存里的分类映射到新分类：国语改名中文，粤语/海外并入中文，英文并入欧美。 */
        fun normalizeCategory(cat: String): String = when (cat) {
            "国语", "粤语", "海外" -> CAT_MANDARIN
            "英文" -> CAT_WESTERN
            else -> cat
        }
    }
}
