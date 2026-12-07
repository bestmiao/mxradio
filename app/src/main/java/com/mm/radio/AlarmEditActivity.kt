package com.mm.radio

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mm.radio.alarm.Alarm
import com.mm.radio.alarm.AlarmRepository
import com.mm.radio.alarm.AlarmScheduler
import com.mm.radio.data.StationRepository
import com.mm.radio.model.Station
import com.mm.radio.ui.AlarmStationAdapter

/**
 * 设置闹铃页：上面调时间（小时/分钟），中间自选电台（列出全部电台，点哪个就选哪个，
 * 选中项打勾），下面选周一到周日重复（一个都不选 = 仅一次），底部红色保存 + 删除闹铃。
 * 新建默认 07:30、周一至周五、第一个电台；编辑时读出已有闹铃。
 */
class AlarmEditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ALARM_ID = "alarm_id"
        const val NEW_ALARM_ID = -1
    }

    private lateinit var alarmRepo: AlarmRepository
    private lateinit var stationRepo: StationRepository
    private lateinit var stationAdapter: AlarmStationAdapter

    private var alarmId: Int = NEW_ALARM_ID
    private var existing: Alarm? = null
    private var selectedStation: Station? = null
    private var daysMask: Int = Alarm.DAYS_WEEKDAYS

    private lateinit var hourPicker: NumberPicker
    private lateinit var minutePicker: NumberPicker
    private val dayChipViews = ArrayList<DayChip>()

    private class DayChip(
        val bit: Int,
        val root: FrameLayout,
        val label: TextView,
    )

    private val dayDefs = listOf(
        Alarm.DAY_MON to "一", Alarm.DAY_TUE to "二", Alarm.DAY_WED to "三",
        Alarm.DAY_THU to "四", Alarm.DAY_FRI to "五", Alarm.DAY_SAT to "六",
        Alarm.DAY_SUN to "日",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_alarm_edit)
        alarmRepo = AlarmRepository(applicationContext)
        stationRepo = StationRepository(applicationContext)

        alarmId = intent.getIntExtra(EXTRA_ALARM_ID, NEW_ALARM_ID)
        existing = if (alarmId != NEW_ALARM_ID) alarmRepo.get(alarmId) else null
        if (alarmId != NEW_ALARM_ID && existing == null) {
            Toast.makeText(this, "闹铃不存在", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        hourPicker = findViewById(R.id.alarm_hour_picker)
        minutePicker = findViewById(R.id.alarm_minute_picker)
        setupPickers()

        stationAdapter = AlarmStationAdapter { station ->
            selectedStation = station
            stationAdapter.selectedUuid = station.uuid
        }
        findViewById<RecyclerView>(R.id.alarm_station_list).apply {
            layoutManager = LinearLayoutManager(this@AlarmEditActivity)
            adapter = this@AlarmEditActivity.stationAdapter
        }
        stationRepo.load { runOnUiThread { refreshStationList() } }

        buildDayChips()

        val alarm = existing
        if (alarm != null) {
            hourPicker.value = alarm.hour
            minutePicker.value = alarm.minute
            daysMask = alarm.daysMask
            selectedStation = Station(
                uuid = alarm.stationUuid, name = alarm.stationName,
                category = alarm.stationCategory, urls = alarm.stationUrls,
                bitrate = alarm.stationBitrate, codec = alarm.stationCodec,
                favicon = alarm.stationFavicon,
            )
            stationAdapter.selectedUuid = alarm.stationUuid
            findViewById<View>(R.id.alarm_delete_button).visibility = View.VISIBLE
        } else {
            hourPicker.value = 7
            minutePicker.value = 30
            daysMask = Alarm.DAYS_WEEKDAYS
        }
        updateDayChips()

        findViewById<View>(R.id.alarm_edit_close).setOnClickListener { finish() }
        findViewById<View>(R.id.alarm_edit_save_top).setOnClickListener { save() }
        findViewById<View>(R.id.alarm_save_button).setOnClickListener { save() }
        findViewById<View>(R.id.alarm_delete_button).setOnClickListener { delete() }
    }

    private fun setupPickers() {
        hourPicker.minValue = 0
        hourPicker.maxValue = 23
        hourPicker.displayedValues = Array(24) { "%02d".format(it) }
        hourPicker.wrapSelectorWheel = true
        minutePicker.minValue = 0
        minutePicker.maxValue = 59
        minutePicker.displayedValues = Array(60) { "%02d".format(it) }
        minutePicker.wrapSelectorWheel = true
        // 时间数字加深：NumberPicker 上下两行默认很淡，在白卡片上几乎看不见（2026-12-07 真机反馈）。
        // 直接改内部滚轮画笔的颜色，任何主题下都一样深；淡化是画笔透明度，底色深了上下行就是深灰、能看清。
        for (picker in listOf(hourPicker, minutePicker)) {
            try {
                val field = NumberPicker::class.java.getDeclaredField("mSelectorWheelPaint")
                field.isAccessible = true
                (field.get(picker) as? android.graphics.Paint)?.color =
                    ContextCompat.getColor(this, R.color.text_primary)
            } catch (_: Exception) {
                // 不同系统版本字段名可能不同，失败就保持默认
            }
        }
    }

    /** 电台列表：仓库的全部电台；编辑的闹铃所选的台如果已不在台单里（下架了），
     *  把快照补到最前面，保证选中项可见、可改。 */
    private fun refreshStationList() {
        val list = stationRepo.stations.toMutableList()
        val sel = selectedStation
        if (sel != null && list.none { it.uuid == sel.uuid }) {
            list.add(0, sel)
        }
        stationAdapter.stations = list
        if (selectedStation == null && list.isNotEmpty()) {
            selectedStation = list.first()
            stationAdapter.selectedUuid = list.first().uuid
        }
    }

    /** 重复日 chips：7 个等宽药丸，选中浅红底 + 粗字，未选中玻璃底。 */
    private fun buildDayChips() {
        val group = findViewById<LinearLayout>(R.id.alarm_repeat_days)
        val density = resources.displayMetrics.density
        for ((i, def) in dayDefs.withIndex()) {
            val (bit, text) = def
            val frame = FrameLayout(this).apply {
                minimumHeight = (38 * density).toInt()
                val halfGap = (4 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply {
                    marginStart = if (i == 0) 0 else halfGap
                    marginEnd = if (i == dayDefs.size - 1) 0 else halfGap
                }
                isClickable = true
                setOnClickListener {
                    daysMask = daysMask xor bit
                    updateDayChips()
                }
            }
            val label = TextView(this).apply {
                this.text = text
                gravity = Gravity.CENTER
                textSize = 15f
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
                )
            }
            frame.addView(label)
            group.addView(frame)
            dayChipViews.add(DayChip(bit, frame, label))
        }
    }

    private fun updateDayChips() {
        for (chip in dayChipViews) {
            val selected = daysMask and chip.bit != 0
            chip.root.background = dayPillDrawable(selected)
            chip.label.setTextColor(
                if (selected) Color.BLACK
                else ContextCompat.getColor(this, R.color.text_primary)
            )
            chip.label.paint.isFakeBoldText = selected
        }
    }

    private fun dayPillDrawable(selected: Boolean): GradientDrawable {
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 19 * density
            setColor(
                ContextCompat.getColor(
                    this@AlarmEditActivity,
                    if (selected) R.color.accent_pale else R.color.glass_fill
                )
            )
            setStroke(
                (1 * density).toInt(),
                ContextCompat.getColor(this@AlarmEditActivity, R.color.glass_stroke)
            )
        }
    }

    private fun save() {
        val station = selectedStation
        if (station == null) {
            Toast.makeText(this, "暂无电台可选", Toast.LENGTH_SHORT).show()
            return
        }
        val old = existing
        val alarm = Alarm(
            id = old?.id ?: alarmRepo.nextId(),
            hour = hourPicker.value,
            minute = minutePicker.value,
            stationUuid = station.uuid,
            stationName = station.name,
            stationCategory = station.category,
            stationUrls = station.urls,
            stationBitrate = station.bitrate,
            stationCodec = station.codec,
            stationFavicon = station.favicon,
            daysMask = daysMask,
            enabled = old?.enabled ?: true,
        )
        alarmRepo.upsert(alarm)
        if (alarm.enabled) {
            AlarmScheduler.schedule(this, alarm)
        }
        Toast.makeText(this, "闹铃已保存", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun delete() {
        val old = existing ?: return
        AlarmScheduler.cancel(this, old.id)
        alarmRepo.delete(old.id)
        Toast.makeText(this, "已删除闹铃", Toast.LENGTH_SHORT).show()
        finish()
    }
}
