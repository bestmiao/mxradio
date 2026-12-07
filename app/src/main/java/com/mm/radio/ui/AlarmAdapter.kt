package com.mm.radio.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.RecyclerView
import com.mm.radio.R
import com.mm.radio.alarm.Alarm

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
        holder.info.text = "${alarm.stationName} · ${alarm.repeatText}"
        // 先摘监听再设状态，避免复用时误触发回调
        holder.switch.setOnCheckedChangeListener(null)
        holder.switch.isChecked = alarm.enabled
        holder.switch.setOnCheckedChangeListener { _, checked ->
            if (checked != alarm.enabled) onToggle(alarm, checked)
        }
        holder.itemView.setOnClickListener { onClick(alarm) }
    }

    override fun getItemCount(): Int = alarms.size
}
