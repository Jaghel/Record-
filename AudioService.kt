package com.screenrec

import android.app.*
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AudioService : Service() {
    companion object { @Volatile var running = false }

    private var recorder: MediaRecorder? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (running || intent == null) return START_NOT_STICKY
        running = true
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("rec", "تسجيل", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 1,
                Intent(this, AudioService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
            startForeground(2, Notification.Builder(this, "rec").setSmallIcon(R.drawable.mic)
                .setContentTitle("عم يسجّل الصوت").setContentText("اضغط للتوقيف").setContentIntent(stop).build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            record()
            Toast.makeText(this, "🎙 بلّش التسجيل", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "ما زبط التسجيل: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun record() {
        val name = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.m4a")
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/ScreenRecorder")
        }
        uri = contentResolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        pfd = contentResolver.openFileDescriptor(uri!!, "rw")
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        recorder = r
        // VOICE_RECOGNITION keeps the phone's own voice processing light and clear
        r.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioSamplingRate(48000)
        r.setAudioEncodingBitRate(96000)
        r.setOutputFile(pfd!!.fileDescriptor)
        r.prepare()
        r.start()
        started = true
    }

    override fun onDestroy() {
        val ok = started && runCatching { recorder?.stop() }.isSuccess
        recorder?.release()
        runCatching { pfd?.close() }
        if (!ok) uri?.let { runCatching { contentResolver.delete(it, null, null) } }
        else Toast.makeText(this, "انحفظ بمجلد Music/ScreenRecorder", Toast.LENGTH_LONG).show()
        running = false
        super.onDestroy()
    }
}
