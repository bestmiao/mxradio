package com.mm.radio

import android.app.TimePickerDialog
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.switchmaterial.SwitchMaterial
import com.mm.radio.data.StationRepository
import java.util.Calendar

/**
 * 定时播放设置页（1.0.11）：开关、时间、重复日期、播哪个台。
 * 样式跟详情页定时关闭那块一致：玻璃卡片、圆角、浅红选中（accent_pale #FFE4E4）。
 * 每次改动都立刻保存并重排/取消闹钟（ScheduledPlayReceiver.scheduleNext / cancel）。
 */
class ScheduledPlayActivity : AppCompatActivity() {

    private lateinit var prefs: ScheduledPlayPrefs
    private lateinit var repository: StationRepository

    private lateinit var enableSwitch: SwitchMaterial
    private lateinit var timeText: TextView
    private lateinit var nextText: TextView
    private lateinit var stationText: TextView
    private val dayChipViews = ArrayList<DayChip>()

    private class DayChip(
        val dayOfWeek: Int,
        val root: FrameLayout,
        val label: TextView,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scheduled_play)
        prefs = ScheduledPlayPrefs(this)
        repository = StationRepository(applicationContext)
        repository.load {} // 读缓存，拿台单给选台用

        enableSwitch = findViewById(R.id.scheduled_enable_switch)
        // 开关颜色改在代码里设（不用 res/color/ 的 ColorStateList 文件，避免旧
        // 源码缺文件时布局加载直接崩溃——1.0.11 定时播放打不开就是这个原因）：
        // 圆点常白；轨道开=红、关=浅灰。
        val thumbStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked),
        )
        val white = ContextCompat.getColor(this, android.R.color.white)
        enableSwitch.thumbTintList = android.content.res.ColorStateList(
            thumbStates, intArrayOf(white, white)
        )
        val trackStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked),
        )
        enableSwitch.trackTintList = android.content.res.ColorStateList(
            trackStates,
            intArrayOf(
                ContextCompat.getColor(this, R.color.accent),
                ContextCompat.getColor(this, android.R.color.darker_gray),
            )
        )
        timeText = findViewById(R.id.scheduled_time_text)
        nextText = findViewById(R.id.scheduled_next_text)
        stationText = findViewById(R.id.scheduled_station_text)

        findViewById<View>(R.id.scheduled_back).setOnClickListener { finish() }
        buildDayChips()
        refreshUi()
        // 先刷新再挂监听：避免初始 setChecked 触发一次多余的重排
        enableSwitch.setOnCheckedChangeListener { _, on ->
            prefs.enabled = on
            applySchedule()
            refreshUi()
        }
        findViewById<View>(R.id.scheduled_time_row).setOnClickListener { showTimePicker() }
        findViewById<View>(R.id.scheduled_station_row).setOnClickListener { showStationPicker() }
    }

    private fun applySchedule() {
        if (prefs.enabled) ScheduledPlayReceiver.scheduleNext(this)
        else ScheduledPlayReceiver.cancel(this)
    }

    /** 周一到周日 7 个等宽药丸，每天固定一个颜色（2026-12-10 1.0.11 彩色字体，v8 图）。 */
    private fun buildDayChips() {
        val group = findViewById<LinearLayout>(R.id.scheduled_days_row)
        val density = resources.displayMetrics.density
        val days = listOf(
            Calendar.MONDAY to "周一",
            Calendar.TUESDAY to "周二",
            Calendar.WEDNESDAY to "周三",
            Calendar.THURSDAY to "周四",
            Calendar.FRIDAY to "周五",
            Calendar.SATURDAY to "周六",
            Calendar.SUNDAY to "周日",
        )
        for ((i, day) in days.withIndex()) {
            val (dayOfWeek, labelText) = day
            val frame = FrameLayout(this).apply {
                minimumHeight = (38 * density).toInt()
                val halfGap = (3 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply {
                    marginStart = if (i == 0) 0 else halfGap
                    marginEnd = if (i == days.size - 1) 0 else halfGap
                }
                isClickable = true
                setOnClickListener {
                    prefs.setDayEnabled(dayOfWeek, !prefs.isDayEnabled(dayOfWeek))
                    applySchedule()
                    refreshUi()
                }
            }
            val label = TextView(this).apply {
                text = labelText
                gravity = Gravity.CENTER
                // 2026-12-10 1.0.11 美化：去掉字体上下多余空白，字形才真正落在药丸正中间
                includeFontPadding = false
                textSize = 13f
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
                )
            }
            frame.addView(label)
            group.addView(frame)
            dayChipViews.add(DayChip(dayOfWeek, frame, label))
        }
    }

    /** 每天固定颜色（字色 + 浅底）：周一红、周二橙、周三青、周四蓝、周五紫、周六绿、周日玫红。 */
    private fun dayColors(dayOfWeek: Int): Pair<Int, Int> = when (dayOfWeek) {
        Calendar.MONDAY -> R.color.accent to R.color.accent_pale
        Calendar.TUESDAY -> R.color.cat_orange to R.color.cat_orange_pale
        Calendar.WEDNESDAY -> R.color.cat_teal to R.color.cat_teal_pale
        Calendar.THURSDAY -> R.color.cat_blue to R.color.cat_blue_pale
        Calendar.FRIDAY -> R.color.cat_purple to R.color.cat_purple_pale
        Calendar.SATURDAY -> R.color.day_green to R.color.day_green_pale
        else -> R.color.day_rose to R.color.day_rose_pale
    }

    private fun dayPillDrawable(dayOfWeek: Int, selected: Boolean): GradientDrawable {
        val density = resources.displayMetrics.density
        val (colorRes, paleRes) = dayColors(dayOfWeek)
        val color = ContextCompat.getColor(this, colorRes)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 19 * density
            setColor(
                ContextCompat.getColor(
                    this@ScheduledPlayActivity,
                    if (selected) paleRes else R.color.glass_fill
                )
            )
            setStroke(
                (1 * density).toInt(),
                if (selected) ColorUtils.setAlphaComponent(color, 110)
                else ContextCompat.getColor(this@ScheduledPlayActivity, R.color.glass_stroke)
            )
        }
    }

    private fun refreshUi() {
        enableSwitch.isChecked = prefs.enabled
        timeText.text = "%02d:%02d".format(prefs.hour, prefs.minute)
        nextText.text = if (prefs.enabled) prefs.nextTriggerText() else "定时播放已关闭"
        for (chip in dayChipViews) {
            val selected = prefs.isDayEnabled(chip.dayOfWeek)
            chip.root.background = dayPillDrawable(chip.dayOfWeek, selected)
            chip.label.setTextColor(
                ContextCompat.getColor(this, dayColors(chip.dayOfWeek).first)
            )
            chip.label.paint.isFakeBoldText = selected
        }
        stationText.text = stationChoiceText()
    }

    /** 选台行显示：固定台名 / 上次听的台（带台名）/ 原台已删除。 */
    private fun stationChoiceText(): String {
        val fixedUuid = prefs.stationUuid
        if (fixedUuid.isEmpty()) {
            val last = prefs.lastPlayedUuid.takeIf { it.isNotEmpty() }
                ?.let { uuid -> repository.stations.firstOrNull { it.uuid == uuid } }
            return if (last != null) "上次听的台 · ${last.name}" else "上次听的台"
        }
        val station = repository.stations.firstOrNull { it.uuid == fixedUuid }
        return station?.name ?: "原台已删除 · 改播上次听的台"
    }

    private fun showTimePicker() {
        TimePickerDialog(
            this,
            { _, h, m ->
                prefs.hour = h
                prefs.minute = m
                applySchedule()
                refreshUi()
            },
            prefs.hour, prefs.minute, true
        ).show()
    }

    /** 选台：第一项“上次听的台”，后面是台单里全部台（单选对话框）。 */
    private fun showStationPicker() {
        val stations = repository.stations
        val labels = ArrayList<String>()
        val uuids = ArrayList<String>()
        val last = prefs.lastPlayedUuid.takeIf { it.isNotEmpty() }
            ?.let { uuid -> stations.firstOrNull { it.uuid == uuid } }
        labels.add(if (last != null) "上次听的台 · ${last.name}" else "上次听的台")
        uuids.add("")
        for (s in stations) {
            labels.add(s.name)
            uuids.add(s.uuid)
        }
        val checked = uuids.indexOf(prefs.stationUuid).takeIf { it >= 0 } ?: 0
        AlertDialog.Builder(this)
            .setTitle("播放电台")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                prefs.stationUuid = uuids[which]
                refreshUi()
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
