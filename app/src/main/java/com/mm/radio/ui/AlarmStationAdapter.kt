package com.mm.radio.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.mm.radio.R
import com.mm.radio.data.ArtworkLoader
import com.mm.radio.model.Station

/**
 * 设置闹铃里的选台列表：全部电台，点哪个就选哪个，选中项打红色 ✓。
 * 台标复用主列表的逻辑（有 logo 显示 logo，没有显示彩色字块）。
 */
class AlarmStationAdapter(
    private val onSelect: (Station) -> Unit,
) : RecyclerView.Adapter<AlarmStationAdapter.VH>() {

    var stations: List<Station> = emptyList()
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    var selectedUuid: String? = null
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val icon: TextView = view.findViewById(R.id.alarm_station_icon)
        val logo: ImageView = view.findViewById(R.id.alarm_station_logo)
        val name: TextView = view.findViewById(R.id.alarm_station_name)
        val subtitle: TextView = view.findViewById(R.id.alarm_station_subtitle)
        val check: TextView = view.findViewById(R.id.alarm_station_check)
        val ring: ImageView = view.findViewById(R.id.alarm_station_ring)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_alarm_station, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val station = stations[position]
        val selected = station.uuid == selectedUuid
        holder.icon.text = station.iconChar
        holder.icon.setBackgroundColor(StationAdapter.colorFor(station.name))
        val cached = ArtworkLoader.getCached(holder.itemView.context, station)
        if (cached != null) {
            holder.logo.setImageBitmap(cached)
            holder.logo.visibility = View.VISIBLE
            holder.icon.visibility = View.INVISIBLE
        } else {
            holder.logo.visibility = View.GONE
            holder.icon.visibility = View.VISIBLE
            if (station.favicon.isNotEmpty()) {
                ArtworkLoader.load(holder.itemView.context, station, maxDim = 128, fallbackToAppIcon = false) { bmp ->
                    if (bmp != null && holder.bindingAdapterPosition == position &&
                        stations.getOrNull(position)?.uuid == station.uuid
                    ) {
                        holder.logo.setImageBitmap(bmp)
                        holder.logo.visibility = View.VISIBLE
                        holder.icon.visibility = View.INVISIBLE
                    }
                }
            }
        }
        holder.name.text = station.name
        holder.subtitle.text = station.subtitle
        holder.check.visibility = if (selected) View.VISIBLE else View.GONE
        holder.ring.visibility = if (selected) View.GONE else View.VISIBLE
        holder.itemView.setOnClickListener { onSelect(station) }
    }

    override fun getItemCount(): Int = stations.size
}
