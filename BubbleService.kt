package com.screenrec

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import kotlin.math.abs

// the floating icon that stays on top of other apps
class BubbleService : Service() {
    private lateinit var wm: WindowManager
    private var bubble: TextView? = null
    private var panel: LinearLayout? = null
    private var meters: TextView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var since = 0L

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "close" || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (bubble != null) return START_NOT_STICKY
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("bubble", "الأيقونة العائمة", NotificationManager.IMPORTANCE_LOW))
        val close = PendingIntent.getService(this, 3,
            Intent(this, BubbleService::class.java).setAction("close"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "bubble").setSmallIcon(R.drawable.mic)
            .setContentTitle("الأيقونة العائمة شغّالة").setContentText("اضغط لإخفائها").setContentIntent(close).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(3, n)
        wm = getSystemService(WindowManager::class.java)
        showBubble()
        handler.post(tick)
        return START_NOT_STICKY
    }

    private fun params(x: Int, y: Int) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).also {
        it.gravity = Gravity.TOP or Gravity.LEFT
        it.x = x
        it.y = y
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun round(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        val view = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(Color.WHITE)
            width = dp(58)
            height = dp(58)
        }
        val p = params(dp(8), dp(200))
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        p.x = startX + dx.toInt()
                        p.y = startY + dy.toInt()
                        wm.updateViewLayout(view, p)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) togglePanel()
            }
            true
        }
        bubble = view
        wm.addView(view, p)
        refresh()
    }

    private fun recording() = RecorderService.running || AudioService.running

    private fun refresh() {
        val view = bubble ?: return
        if (recording()) {
            if (since == 0L) since = SystemClock.elapsedRealtime()
            val s = (SystemClock.elapsedRealtime() - since) / 1000
            view.text = "⏺\n%02d:%02d".format(s / 60, s % 60)
            view.background = round(Color.parseColor("#E6C0102A"), 29)
        } else {
            since = 0L
            view.text = "🎬"
            view.background = round(Color.parseColor("#CC222222"), 29)
        }
        meters?.text = if (RecorderService.running)
            "مستوى صوتي: ${bar(RecorderService.micLevel)}\nمستوى الطرف التاني: ${bar(RecorderService.innerLevel)}"
        else "المؤشرات بتظهر أثناء التسجيل"
    }

    private fun bar(level: Int) = if (level < 100) "صامت ⚠️" else "▮".repeat(minOf(10, 1 + level / 1500))

    private fun togglePanel() {
        panel?.let { wm.removeView(it); panel = null; meters = null; return }
        val prefs = getSharedPreferences("audio", Context.MODE_PRIVATE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = round(Color.parseColor("#F2181818"), 18)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            minimumWidth = dp(260)
        }
        fun button(label: String, action: () -> Unit) = box.addView(Button(this).apply {
            text = label
            setOnClickListener { action() }
        })
        fun label(value: String) = TextView(this).apply { text = value; setTextColor(Color.WHITE) }
        fun slider(title: String, key: String) {
            box.addView(label(title))
            box.addView(SeekBar(this).apply {
                max = 200
                progress = prefs.getInt(key, 100)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) {
                        prefs.edit().putInt(key, v).apply()
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            })
        }
        fun switch(title: String, key: String) = box.addView(CheckBox(this).apply {
            text = title
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean(key, true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply() }
        })

        if (recording()) {
            button("⏹ وقّف التسجيل") {
                stopService(Intent(this, RecorderService::class.java))
                stopService(Intent(this, AudioService::class.java))
                togglePanel()
            }
        } else {
            button("⏺ سجّل الشاشة") { ask(false) }
            button("🎙 صوت الطرفين فقط") { ask(true) }
        }
        slider("قوة صوتي", "mic")
        slider("قوة صوت الطرف التاني", "inner")
        switch("عزل الضجيج", "denoise")
        switch("توضيح الصوت", "clarity")
        meters = label("")
        box.addView(meters)
        button("✖ إغلاق القائمة") { togglePanel() }
        panel = box
        wm.addView(box, params(dp(40), dp(80)))
        refresh()
    }

    private fun ask(audioOnly: Boolean) {
        togglePanel()
        startActivity(Intent(this, CaptureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("audioOnly", audioOnly))
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        panel?.let { wm.removeView(it) }
        bubble?.let { wm.removeView(it) }
        panel = null
        bubble = null
        super.onDestroy()
    }
}
