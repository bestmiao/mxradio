package com.mm.radio.tile

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.mm.radio.MainActivity
import com.mm.radio.R
import com.mm.radio.RadioService
import com.mm.radio.player.PlayerState

/**
 * 下拉磁贴（1.0.15）：通知栏下拉一键播放/暂停，不用打开 APP。
 * - 正在播/已暂停（有当前台）：点一下切换播放暂停，磁贴亮起表示在播，
 *   副标题显示台名。
 * - 没在播（还没选台）：点一下打开 APP 选台（磁贴本身不知道播哪个台）。
 * 状态刷新：面板打开时 onStartListening 读一次；播放状态变化时
 * RadioService 调 requestUpdate 让系统重新绑定刷新（ACTIVE_TILE）。
 */
class RadioTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val state = PlayerState.state.value
        if (state.station != null) {
            // 服务已在前台运行，直接发切换命令（不新建前台服务，不受后台启动限制）
            val intent = Intent(this, RadioService::class.java).apply {
                action = RadioService.ACTION_TOGGLE
            }
            try {
                startService(intent)
            } catch (e: Exception) {
                openApp()
            }
            // 状态变化后 RadioService 会 requestUpdate；这里先乐观刷新一次
            updateTile(forcePlaying = !state.isPlaying)
        } else {
            openApp()
        }
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile(forcePlaying: Boolean? = null) {
        val tile = qsTile ?: return
        val state = PlayerState.state.value
        val playing = forcePlaying ?: state.isPlaying
        tile.label = "My Radio"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_radio_tile)
        tile.state = if (playing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = state.station?.name ?: "点开选台"
        }
        tile.updateTile()
    }

    companion object {
        /** 播放状态/台变化时调：让系统重新绑定磁贴刷新状态（磁贴没添加时静默无事）。 */
        fun requestUpdate(context: Context) {
            try {
                requestListeningState(
                    context,
                    ComponentName(context, RadioTileService::class.java)
                )
            } catch (e: Exception) {
                // 磁贴未添加/系统不支持：忽略
            }
        }
    }
}
