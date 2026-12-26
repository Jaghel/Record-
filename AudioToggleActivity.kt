package com.screenrec

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

// one tap on the icon starts recording, the next tap stops it
class AudioToggleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (AudioService.running) {
            stopService(Intent(this, AudioService::class.java))
            finish()
        } else if (RecorderService.running) {
            Toast.makeText(this, "تسجيل الشاشة شغّال", Toast.LENGTH_SHORT).show()
            finish()
        } else if (hasMic()) {
            record()
        } else {
            val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
            requestPermissions(needed.toTypedArray(), 1)
        }
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun record() {
        startForegroundService(Intent(this, AudioService::class.java))
        finish()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (hasMic()) record() else finish()
    }
}
