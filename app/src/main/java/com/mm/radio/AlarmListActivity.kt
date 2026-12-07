package com.mm.radio

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mm.radio.alarm.Alarm
import com.mm.radio.alarm.AlarmRepository
import com.mm.radio.alarm.AlarmScheduler
import com.mm.radio.ui.AlarmAdapter

/**
 * 闹铃列表页：每个闹铃一行（大字时间 + 电台名/重复日期 + 开关）。
 * 开关直接开/关（保存后立即重新排程或取消）；点一行进设置页；
 * 右上角和底部都能添加新闹铃。
 */
class AlarmListActivity : AppCompatActivity() {

    private lateinit var repository: AlarmRepository
    private lateinit var adapter: AlarmAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_alarm_list)
        repository = AlarmRepository(applicationContext)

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
            layoutManager = LinearLayoutManager(this@AlarmListActivity)
            adapter = this@AlarmListActivity.adapter
        }

        findViewById<View>(R.id.alarm_list_close).setOnClickListener { finish() }
        findViewById<View>(R.id.alarm_list_add).setOnClickListener { openEdit(AlarmEditActivity.NEW_ALARM_ID) }
        findViewById<View>(R.id.alarm_add_button).setOnClickListener { openEdit(AlarmEditActivity.NEW_ALARM_ID) }
    }

    override fun onStart() {
        super.onStart()
        reload() // 从设置页回来刷新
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
