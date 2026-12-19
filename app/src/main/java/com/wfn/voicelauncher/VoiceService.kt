package com.wfn.voicelauncher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import java.util.Locale

class VoiceService : Service(), TextToSpeech.OnInitListener {

    private var speechRecognizer: SpeechRecognizer? = null
    private lateinit var tts: TextToSpeech
    private val installedApps = mutableMapOf<String, String>()
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        tts = TextToSpeech(this, this)
        scanAllInstalledApps()
        initAndStartListening()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale("id", "ID")
        }
    }

    private fun speak(text: String) {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
    }

    private fun startForegroundNotification() {
        val channelId = "wfn_voice_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "WFN Voice Standby",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("WFN Voice Aktif")
            .setContentText("Ucapkan 'Halo buka [nama aplikasi]'")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        startForeground(1, notification)
    }

    private fun scanAllInstalledApps() {
        installedApps.clear()
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = packageManager.queryIntentActivities(mainIntent, 0)
        for (info in resolveInfos) {
            val appName = info.loadLabel(packageManager).toString().lowercase(Locale.ROOT).trim()
            val pkgName = info.activityInfo.packageName
            installedApps[appName] = pkgName

            if (pkgName.contains("mobile.legends")) installedApps["ml"] = pkgName
            if (pkgName == "com.whatsapp") installedApps["wa"] = pkgName
            if (pkgName == "com.google.android.youtube") installedApps["yt"] = pkgName
            if (pkgName.contains("freefire")) installedApps["ff"] = pkgName
            if (pkgName == "com.instagram.android") installedApps["ig"] = pkgName
        }
    }

    private fun initAndStartListening() {
        handler.post {
            try {
                speechRecognizer?.destroy()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}

                    override fun onError(error: Int) {
                        // Otomatis restart dengar lagi jika timeout / hening
                        restartListening(400)
                    }

                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        if (!matches.isNullOrEmpty()) {
                            processVoiceCommand(matches[0])
                        }
                        restartListening(600)
                    }
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
                }
                speechRecognizer?.startListening(intent)
            } catch (e: Exception) {
                restartListening(1000)
            }
        }
    }

    private fun restartListening(delayMs: Long) {
        handler.postDelayed({ initAndStartListening() }, delayMs)
    }

    private fun processVoiceCommand(rawInput: String) {
        val text = rawInput.lowercase(Locale.ROOT).trim()

        // Wajib diawali kata pemicu (wake word) agar tidak salah eksekusi obrolan biasa
        val wakeRegex = Regex("^(halo|hallo|asisten|wfn|hey)\\s+")
        if (!wakeRegex.containsMatchIn(text)) return

        val clean = text
            .replace(wakeRegex, "")
            .replace(Regex("\\b(tolong|coba|dong|deh|ya|aplikasi|apk|game)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // Cari di YouTube: "halo cari [x] di youtube"
        if (clean.contains("youtube") && (clean.startsWith("cari") || clean.startsWith("putar"))) {
            val query = clean.replace(Regex("^(cariin|cari|putar|play)\\s+"), "")
                .replace(Regex("\\s+(di\\s+)?(youtube|yt)$"), "").trim()
            speak("Mencari $query di YouTube")
            val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(ytIntent)
            return
        }

        // Maps: "halo arah ke [lokasi]"
        if (clean.startsWith("arah ke") || clean.startsWith("rute ke") || clean.startsWith("lokasi ")) {
            val loc = clean.replace(Regex("^(arah ke|rute ke|lokasi)\\s+"), "").trim()
            speak("Mengarahkan ke $loc")
            val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(loc)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(mapIntent)
            return
        }

        // Buka Aplikasi Apa Saja
        val targetName = clean.replace(Regex("^(buka|bukain|jalankan|masuk|main)\\s+"), "").trim()
        val exactPkg = installedApps[targetName]
        if (exactPkg != null) {
            launchPackage(targetName, exactPkg)
            return
        }

        val partialMatch = installedApps.entries.firstOrNull {
            it.key.contains(targetName) || targetName.contains(it.key)
        }
        if (partialMatch != null) {
            launchPackage(partialMatch.key, partialMatch.value)
        }
    }

    private fun launchPackage(name: String, pkg: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchIntent != null) {
            speak("Membuka $name")
            startActivity(launchIntent)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        speechRecognizer?.destroy()
        tts.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
