package com.mm.radio.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.RecyclerView
import com.mm.radio.R
import com.mm.radio.alarm.Alarm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 闹铃列表：大字时间 + “电台名 · 重复日期” + 开关。
 * 开关直接开/关（回调里保存 + 重新排程/取消）；点一行进设置页。
 */
class AlarmAdapter(
    private val onToggle: (Alarm, Boolean) -> Unit,
    private val onClick: (Alarm) -> Unit,
) : RecyclerView.Adapter<AlarmAdapter.VH>() {

    var alarms: List<Alarm> = emptyList()
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val time: TextView = view.findViewById(R.id.alarm_time)
        val info: TextView = view.findViewById(R.id.alarm_info)
        val switch: SwitchCompat = view.findViewById(R.id.alarm_switch)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_alarm, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val alarm = alarms[position]
        holder.time.text = alarm.timeText
        // 下次响铃时间写出来：能一眼看出闹铃排上没有（没排上就是 bug，不用等到点了才发现）
        holder.info.text = if (alarm.enabled) {
            "${alarm.stationName} · ${alarm.repeatText} · 下次 ${nextRingText(alarm)}"
        } else {
            "${alarm.stationName} · ${alarm.repeatText} · 已关闭"
        }
        // 先摘监听再设状态，避免复用时误触发回调
        holder.switch.setOnCheckedChangeListener(null)
        holder.switch.isChecked = alarm.enabled
        holder.switch.setOnCheckedChangeListener { _, checked ->
            if (checked != alarm.enabled) onToggle(alarm, checked)
        }
        holder.itemView.setOnClickListener { onClick(alarm) }
    }

    override fun getItemCount(): Int = alarms.size

    /** 下次响铃：“今天 07:30” / “明天 07:30”，再往后写 “MM-dd HH:mm”。 */
    private fun nextRingText(alarm: Alarm): String {
        val nowMs = System.currentTimeMillis()
        val next = Alarm.nextTriggerMillis(alarm, nowMs)
        val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.getDefault())
        val hmFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val hm = hmFmt.format(Date(next))
        return when (dayFmt.format(Date(next))) {
            dayFmt.format(Date(nowMs)) -> "今天 $hm"
            dayFmt.format(Date(nowMs + 24 * 60 * 60 * 1000L)) -> "明天 $hm"
            else -> SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(next))
        }
    }
}
