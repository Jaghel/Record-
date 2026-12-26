package com.screenrec

import android.annotation.SuppressLint
import android.app.*
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.*
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

private const val RATE = 48000

private class Output(val uri: Uri, val pfd: ParcelFileDescriptor, val muxer: MediaMuxer) {
    var started = false
}

class RecorderService : Service() {
    companion object {
        @Volatile var running = false
        @Volatile var micLevel = 0
        @Volatile var innerLevel = 0
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var mic: AudioRecord? = null
    private var inner: AudioRecord? = null
    private var suppressor: NoiseSuppressor? = null
    private var video: Output? = null
    private var audio: Output? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var audioThread: Thread? = null
    private var videoThread: Thread? = null
    @Volatile private var stopping = false
    private var startUs = 0L
    private val lock = Any()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (running || intent == null) return START_NOT_STICKY
        running = true
        notifyForeground()
        try {
            start(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "ما زبط التسجيل: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notifyForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("rec", "تسجيل", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0,
            Intent(this, RecorderService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "rec").setSmallIcon(R.drawable.icon)
            .setContentTitle("عم يسجّل").setContentText("اضغط للتوقيف").setContentIntent(stop).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    @SuppressLint("MissingPermission")
    private fun start(intent: Intent) {
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data")!!
        val p = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(intent.getIntExtra("code", 0), data)!!
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stopSelf()
        }, Handler(Looper.getMainLooper()))

        val audioOnly = intent.getBooleanExtra("audioOnly", false)
        val name = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        audio = output(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            "$name.m4a", "audio/mp4", "Music/ScreenRecorder")
        if (!audioOnly) video = output(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            "$name.mp4", "video/mp4", "Movies/ScreenRecorder")

        val format = AudioFormat.Builder().setSampleRate(RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT) * 4, 16384)
        // plain MIC source, so the recorder never takes the microphone away from a live call
        mic = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(format).setBufferSizeInBytes(size).build()
        inner = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(size)
            .setAudioPlaybackCaptureConfig(AudioPlaybackCaptureConfiguration.Builder(p)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()).build()
        if (NoiseSuppressor.isAvailable())
            suppressor = NoiseSuppressor.create(mic!!.audioSessionId)?.apply { enabled = true }

        val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
        }
        audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start()
        }

        if (!audioOnly) {
            val m = resources.displayMetrics
            val w = 720
            val h = (720 * m.heightPixels / m.widthPixels) / 16 * 16
            val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 3_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            videoCodec = codec
            codec.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()
            display = p.createVirtualDisplay("rec", w, h, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)
        }

        startUs = System.nanoTime() / 1000
        mic!!.startRecording()
        inner!!.startRecording()
        audioThread = thread { recordAudio() }
        if (!audioOnly) videoThread = thread { recordVideo() }
    }

    private fun output(collection: Uri, name: String, mime: String, folder: String): Output {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        }
        val uri = contentResolver.insert(collection, values)!!
        val pfd = contentResolver.openFileDescriptor(uri, "rw")!!
        return Output(uri, pfd, MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4))
    }

    private fun recordAudio() {
        val codec = audioCodec!!
        val a = ShortArray(1024)
        val b = ShortArray(1024)
        val info = MediaCodec.BufferInfo()
        var samples = 0L
        val voice = Voice(RATE)
        val prefs = getSharedPreferences("audio", MODE_PRIVATE)
        while (!stopping) {
            val n = mic!!.read(a, 0, a.size)
            val m = inner!!.read(b, 0, b.size)
            if (n <= 0) continue
            // read every round so the sliders work while recording
            val micGain = prefs.getInt("mic", 100) / 100f
            val innerGain = prefs.getInt("inner", 100) / 100f
            val denoise = prefs.getBoolean("denoise", true)
            val clarity = prefs.getBoolean("clarity", true)
            var micPeak = 0
            var innerPeak = 0
            for (i in 0 until n) {
                val other = if (i < m) b[i].toInt() else 0
                micPeak = maxOf(micPeak, kotlin.math.abs(a[i].toInt()))
                innerPeak = maxOf(innerPeak, kotlin.math.abs(other))
                a[i] = Voice.limit(voice.process(a[i].toFloat(), denoise, clarity) * micGain + other * innerGain)
            }
            micLevel = micPeak
            innerLevel = innerPeak
            val index = codec.dequeueInputBuffer(10_000)
            if (index >= 0) {
                val buf = codec.getInputBuffer(index)!!
                buf.clear()
                buf.asShortBuffer().put(a, 0, n)
                codec.queueInputBuffer(index, 0, n * 2, startUs + samples * 1_000_000 / RATE, 0)
            }
            samples += n
            drain(codec, info, false)
        }
    }

    private fun recordVideo() {
        val info = MediaCodec.BufferInfo()
        while (!stopping) drain(videoCodec!!, info, true)
    }

    private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo, isVideo: Boolean) {
        while (true) {
            val i = codec.dequeueOutputBuffer(info, if (isVideo) 10_000 else 0)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(lock) { addTrack(codec.outputFormat, isVideo) }
                continue
            }
            if (i < 0) return
            val buf = codec.getOutputBuffer(i)!!
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                info.presentationTimeUs = maxOf(0L, info.presentationTimeUs - startUs)
                synchronized(lock) {
                    if (isVideo) {
                        video?.takeIf { it.started }?.muxer?.writeSampleData(videoTrack, buf, info)
                    } else {
                        audio?.takeIf { it.started }?.muxer?.writeSampleData(0, buf, info)
                        buf.position(info.offset)
                        video?.takeIf { it.started }?.muxer?.writeSampleData(audioTrack, buf, info)
                    }
                }
            }
            codec.releaseOutputBuffer(i, false)
        }
    }

    private var audioFormat: MediaFormat? = null
    private var videoFormat: MediaFormat? = null

    private fun addTrack(format: MediaFormat, isVideo: Boolean) {
        if (isVideo) videoFormat = format else {
            audioFormat = format
            audio?.let { it.muxer.addTrack(format); it.muxer.start(); it.started = true }
        }
        val v = video ?: return
        val vf = videoFormat ?: return
        val af = audioFormat ?: return
        if (v.started) return
        videoTrack = v.muxer.addTrack(vf)
        audioTrack = v.muxer.addTrack(af)
        v.muxer.start()
        v.started = true
        videoCodec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
    }

    private fun close(o: Output?) {
        o ?: return
        val ok = o.started && runCatching { o.muxer.stop() }.isSuccess
        runCatching { o.muxer.release() }
        runCatching { o.pfd.close() }
        if (!ok) runCatching { contentResolver.delete(o.uri, null, null) }
    }

    override fun onDestroy() {
        stopping = true
        audioThread?.join(2000)
        videoThread?.join(2000)
        runCatching { display?.release() }
        listOf(mic, inner).forEach { r -> runCatching { r?.stop() }; r?.release() }
        suppressor?.release()
        listOf(audioCodec, videoCodec).forEach { c -> runCatching { c?.stop() }; c?.release() }
        synchronized(lock) { close(video); close(audio) }
        runCatching { projection?.stop() }
        running = false
        micLevel = 0
        innerLevel = 0
        super.onDestroy()
    }
}
