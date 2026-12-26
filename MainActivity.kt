package com.screenrec

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        box.addView(TextView(this).apply {
            textSize = 16f
            text = "الإصدار 3\nشغّل الأيقونة العائمة، بعدين افتح تيك توك واضغط عليها."
        })
        box.addView(Button(this).apply { text = "🎬 شغّل الأيقونة العائمة"; setOnClickListener { float() } })
        box.addView(Button(this).apply {
            text = "إخفاء الأيقونة"
            setOnClickListener { stopService(Intent(this@MainActivity, BubbleService::class.java)) }
        })
        setContentView(box)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    private fun float() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "فعّل \"الظهور فوق التطبيقات\" وارجع اضغط الزر", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        startForegroundService(Intent(this, BubbleService::class.java))
        moveTaskToBack(true)
    }
}
