package com.mm.radio.player

import com.mm.radio.model.Station
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 播放器状态（Service 写，Activity 读）。跨进程不共享，只在 App 内用。
 */
object PlayerState {
    data class State(
        val station: Station? = null,
        val isPlaying: Boolean = false,
        val isBuffering: Boolean = false,
        val sourceIndex: Int = 0, // 当前用的第几个源（0-based）
        val sourceCount: Int = 0, // 该台候选源总数
        val error: String? = null, // 全部源都失败时的提示
        val lastUpdatedText: String = "",
        val trackTitle: String? = null, // 当前曲名（流里的 ICY/ID3 标题识别到才有）
        val trackArtist: String? = null, // 当前歌手（能解析到才有）
        val waitingForNetwork: Boolean = false, // 断网等待恢复中（有台在等续播）
        val sleepTimerEndMs: Long = 0L, // 定时关闭到期时间（elapsedRealtime 毫秒）；0 = 没定
    ) {
        /** 当前曲目显示文本，如 "周杰伦 - 晴天"；只有歌名时只显示歌名；没识别到为 null。 */
        val trackText: String?
            get() = when {
                trackTitle == null -> null
                !trackArtist.isNullOrBlank() -> "$trackArtist - $trackTitle"
                else -> trackTitle
            }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun update(transform: (State) -> State) {
        _state.value = transform(_state.value)
    }

    fun clearError() = update { it.copy(error = null) }
}
