package com.radha.ai

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Foreground service that listens for "Hey Radha" / "हे राधा" using Android's SpeechRecognizer.
 * Note: Unlike a dedicated DSP hotword engine (e.g., Siri/Bixby or Porcupine), Android's
 * SpeechRecognizer runs in restarted sessions and is best used while plugged in or actively needed.
 */
class RadhaWakeService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var paused = false

    private val wakePhrases = listOf(
        "hey radha", "hi radha", "ok radha", "okay radha", "hello radha", "sun radha", "o radha",
        "हे राधा", "हाय राधा", "ओके राधा", "हॅलो राधा", "अरे राधा", "ओ राधा", "सुनो राधा", "ऐक राधा",
        "राधा"
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                paused = true
                destroyRecognizer()
                return START_STICKY
            }
            ACTION_RESUME -> {
                paused = false
                if (active) scheduleRestart(400)
                return START_STICKY
            }
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        active = true
        paused = false
        isRunning = true
        scheduleRestart(300)
        return START_STICKY
    }

    override fun onDestroy() {
        active = false
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        super.onDestroy()
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!active || paused) return
        handler.removeCallbacks(restartRunnable)
        handler.postDelayed(restartRunnable, delayMs)
    }

    private val restartRunnable = Runnable {
        if (active && !paused) startListeningOnce()
    }

    private fun getLangTag(): String {
        val prefs = getSharedPreferences("radha", Context.MODE_PRIVATE)
        val idx = prefs.getInt("lang", 0).coerceIn(0, 2)
        return arrayOf("en-IN", "mr-IN", "hi-IN")[idx]
    }

    private fun startListeningOnce() {
        if (!active || paused) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            stopSelf()
            return
        }
        destroyRecognizer()
        try {
            val r = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = r
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    checkWakeMatch(matches, isFinal = false)
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val matched = checkWakeMatch(matches, isFinal = true)
                    if (!matched) scheduleRestart(600)
                }
                override fun onError(error: Int) {
                    val delay = when (error) {
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                            stopSelf(); return
                        }
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> 2500L
                        else -> 800L
                    }
                    scheduleRestart(delay)
                }
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, getLangTag())
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            r.startListening(intent)
        } catch (_: Exception) {
            scheduleRestart(1500)
        }
    }

    private fun checkWakeMatch(matches: ArrayList<String>?, isFinal: Boolean): Boolean {
        if (matches.isNullOrEmpty() || !active || paused) return false
        for (raw in matches) {
            val trimmed = raw.trim()
            val lower = trimmed.lowercase(Locale.getDefault())
            for (phrase in wakePhrases) {
                val pLower = phrase.lowercase(Locale.getDefault())
                // Require standalone "राधा" at start or inside a short utterance to avoid false triggers.
                val idx = lower.indexOf(pLower)
                if (idx >= 0) {
                    if (phrase == "राधा" && !isFinal && trimmed.length > 18) continue
                    val command = trimmed.substring(idx + pLower.length).trim(' ', ',', '.', '!', '?')
                    if (!isFinal && command.isNotEmpty() && command.length < 4) {
                        // Wait for final result when user is still speaking the command.
                        return false
                    }
                    onWakeDetected(command)
                    return true
                }
            }
        }
        return false
    }

    private fun onWakeDetected(command: String) {
        paused = true
        destroyRecognizer()
        val launch = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (command.length >= 2) {
            launch.putExtra(EXTRA_COMMAND, command)
        } else {
            launch.putExtra("listen", true)
        }
        try {
            startActivity(launch)
        } catch (_: Exception) {
            paused = false
            scheduleRestart(1000)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "RADHA AI Wake Listening",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps RADHA AI ready for 'Hey Radha' / 'हे राधा' voice activation"
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("listen", true)
        val openPi = PendingIntent.getActivity(
            this, 1, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, RadhaWakeService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 2, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("RADHA AI Active")
            .setContentText("Say 'Hey Radha' / 'हे राधा' or tap to talk")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "Ask", openPi).build())
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "radha_wake_channel"
        private const val NOTIF_ID = 4201
        const val ACTION_STOP = "com.radha.ai.WAKE_STOP"
        const val ACTION_PAUSE = "com.radha.ai.WAKE_PAUSE"
        const val ACTION_RESUME = "com.radha.ai.WAKE_RESUME"
        const val EXTRA_COMMAND = "wake_command"

        @Volatile
        var isRunning = false
            private set

        fun start(context: Context) {
            val i = Intent(context, RadhaWakeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i)
            else context.startService(i)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RadhaWakeService::class.java))
        }

        fun pause(context: Context) {
            if (!isRunning) return
            context.startService(Intent(context, RadhaWakeService::class.java).setAction(ACTION_PAUSE))
        }

        fun resume(context: Context) {
            if (!isRunning) return
            context.startService(Intent(context, RadhaWakeService::class.java).setAction(ACTION_RESUME))
        }
    }
}
