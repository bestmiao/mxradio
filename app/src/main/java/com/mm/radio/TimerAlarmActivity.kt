package com.mm.radio

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mm.radio.alarm.Alarm
import com.mm.radio.alarm.AlarmRepository
import com.mm.radio.alarm.AlarmScheduler
import com.mm.radio.player.PlayerState
import com.mm.radio.ui.AlarmAdapter
import kotlinx.coroutines.launch

/**
 * 定时与闹铃页（2026-12-07 1.0.10 合并设计，入口在主界面标题栏右上角的闹铃图标）：
 * 上面是定时关闭（15/30/60/90 分钟，点一个就定；已定时显示剩余时间 + 取消定时），
 * 下面是闹铃列表（大字时间 + 电台名·重复日期 + 开关，点一行进设置页）。
 * 定时逻辑在 RadioService 里（倒计时跑在 Service，黑屏/后台也生效），这里只负责
 * 读 PlayerState.state 里的 sleepTimerEndMs 显示、发设定/取消的 Intent。
 */
class TimerAlarmActivity : AppCompatActivity() {

    companion object {
        /** 定时关闭可选时长（分钟），与详情页旧版一致。 */
        private val SLEEP_TIMER_PRESETS = intArrayOf(15, 30, 60, 90)
    }

    private lateinit var repository: AlarmRepository
    private lateinit var adapter: AlarmAdapter

    private lateinit var timerStatusRow: View
    private lateinit var timerStatusText: TextView
    private val timerChipViews = ArrayList<TimerChip>()

    private class TimerChip(
        val minutes: Int,
        val root: FrameLayout,
        val label: TextView,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_timer_alarm)
        repository = AlarmRepository(applicationContext)

        buildTimerChips()
        timerStatusRow = findViewById(R.id.timer_status_row)
        timerStatusText = findViewById(R.id.timer_status_text)
        findViewById<View>(R.id.timer_cancel_text).setOnClickListener { cancelTimer() }

        adapter = AlarmAdapter(
            onToggle = { alarm, checked ->
                val updated = alarm.copy(enabled = checked)
                repository.upsert(updated)
                if (checked) {
                    AlarmScheduler.schedule(this, updated)
                    Toast.makeText(this, "闹铃已开启", Toast.LENGTH_SHORT).show()
                } else {
                    AlarmScheduler.cancel(this, alarm.id)
                    Toast.makeText(this, "闹铃已关闭", Toast.LENGTH_SHORT).show()
                }
                reload()
            },
            onClick = { alarm -> openEdit(alarm.id) }
        )
        findViewById<RecyclerView>(R.id.alarm_list).apply {
            layoutManager = LinearLayoutManager(this@TimerAlarmActivity)
            adapter = this@TimerAlarmActivity.adapter
        }

        findViewById<View>(R.id.timer_alarm_close).setOnClickListener { finish() }
        findViewById<View>(R.id.alarm_add_button).setOnClickListener { openEdit(AlarmEditActivity.NEW_ALARM_ID) }

        // 定时状态跟着 PlayerState 走：Service 每 30 秒推一次，剩余分钟自己算。
        lifecycleScope.launch {
            PlayerState.state.collect { state -> updateTimerUi(state.sleepTimerEndMs) }
        }
    }

    override fun onStart() {
        super.onStart()
        reload() // 从设置页回来刷新
    }

    /** 定时关闭选项：4 个等宽药丸，选中浅红底 + 粗字，未选中玻璃底（与闹铃重复日 chips 同一套样式）。 */
    private fun buildTimerChips() {
        val group = findViewById<LinearLayout>(R.id.timer_options)
        val density = resources.displayMetrics.density
        for ((i, minutes) in SLEEP_TIMER_PRESETS.withIndex()) {
            val frame = FrameLayout(this).apply {
                minimumHeight = (38 * density).toInt()
                val halfGap = (4 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply {
                    marginStart = if (i == 0) 0 else halfGap
                    marginEnd = if (i == SLEEP_TIMER_PRESETS.size - 1) 0 else halfGap
                }
                isClickable = true
                setOnClickListener { setTimer(minutes) }
            }
            val label = TextView(this).apply {
                text = "$minutes 分钟"
                gravity = Gravity.CENTER
                textSize = 15f
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
                )
            }
            frame.addView(label)
            group.addView(frame)
            timerChipViews.add(TimerChip(minutes, frame, label))
        }
    }

    private fun updateTimerChips(selectedMinutes: Int) {
        for (chip in timerChipViews) {
            val selected = chip.minutes == selectedMinutes
            chip.root.background = timerPillDrawable(selected)
            chip.label.setTextColor(
                if (selected) Color.BLACK
                else ContextCompat.getColor(this, R.color.text_primary)
            )
            chip.label.paint.isFakeBoldText = selected
        }
    }

    private fun timerPillDrawable(selected: Boolean): GradientDrawable {
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 19 * density
            setColor(
                ContextCompat.getColor(
                    this@TimerAlarmActivity,
                    if (selected) R.color.accent_pale else R.color.glass_fill
                )
            )
            setStroke(
                (1 * density).toInt(),
                ContextCompat.getColor(this@TimerAlarmActivity, R.color.glass_stroke)
            )
        }
    }

    /**
     * 按 Service 里的到期时间刷新定时区：有定时就显示“X 分钟后停止播放”+ 取消定时，
     * 没定时就不显示倒计时行。选项高亮只在剩余分钟正好等于某个档位时亮（刚定上时）；
     * 时间走过去、剩余分钟不再等于档位时，倒计时行是唯一准数，不再硬亮某个选项。
     */
    private fun updateTimerUi(sleepTimerEndMs: Long) {
        val remainingMs = sleepTimerEndMs - SystemClock.elapsedRealtime()
        if (sleepTimerEndMs > 0L && remainingMs > 0L) {
            val remainingMin = ((remainingMs + 59_999L) / 60_000L).toInt()
            timerStatusText.text = "$remainingMin 分钟后停止播放"
            timerStatusRow.visibility = View.VISIBLE
            val match = SLEEP_TIMER_PRESETS.firstOrNull { it == remainingMin } ?: -1
            updateTimerChips(match)
        } else {
            timerStatusRow.visibility = View.GONE
            updateTimerChips(-1)
        }
    }

    private fun setTimer(minutes: Int) {
        val intent = Intent(this, RadioService::class.java).apply {
            action = RadioService.ACTION_SET_SLEEP_TIMER
            putExtra(RadioService.EXTRA_SLEEP_MINUTES, minutes)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        Toast.makeText(this, "已设置 ${minutes}分钟后停止", Toast.LENGTH_SHORT).show()
    }

    private fun cancelTimer() {
        val intent = Intent(this, RadioService::class.java).apply {
            action = RadioService.ACTION_CANCEL_SLEEP_TIMER
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        Toast.makeText(this, "已取消定时", Toast.LENGTH_SHORT).show()
    }

    private fun reload() {
        val list = repository.loadAlarms()
        adapter.alarms = list
        findViewById<TextView>(R.id.alarm_empty_hint).visibility =
            if (list.isEmpty()) View.VISIBLE else View.GONE
        findViewById<RecyclerView>(R.id.alarm_list).visibility =
            if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openEdit(alarmId: Int) {
        val intent = Intent(this, AlarmEditActivity::class.java).apply {
            putExtra(AlarmEditActivity.EXTRA_ALARM_ID, alarmId)
        }
        startActivity(intent)
    }
}
