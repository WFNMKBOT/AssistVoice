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
    private var isListening = false

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        tts = TextToSpeech(this, this)
        scanAllInstalledApps()
        initSpeechRecognizer()
        startListeningDelayed(500)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale("id", "ID")
        }
    }

    private fun sendLog(msg: String) {
        val i = Intent("WFN_VOICE_LOG").apply {
            putExtra("log", msg)
            setPackage(packageName)
        }
        sendBroadcast(i)
    }

    private fun speak(text: String) {
        sendLog("Asisten: $text")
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
            .setContentTitle("WFN Voice Aktif (${installedApps.size} App)")
            .setContentText("Ucapkan 'Buka ML' atau 'Buka YouTube'")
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
        sendLog("Terdeteksi ${resolveInfos.size} aplikasi di HP.")
    }

    private fun initSpeechRecognizer() {
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                sendLog("Mikrofon standby... Silakan ngomong!")
            }
            override fun onBeginningOfSpeech() {
                sendLog("Mendeteksi suara...")
            }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isListening = false
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!partial.isNullOrEmpty()) {
                    sendLog("Mendengar: ${partial[0]}...")
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                isListening = false
                sendLog("Standby ulang (kode: $error)...")
                startListeningDelayed(1200)
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!matches.isNullOrEmpty()) {
                    val spoken = matches[0]
                    sendLog("Terdengar: \"$spoken\"")
                    processVoiceCommand(spoken)
                }
                startListeningDelayed(1200)
            }
        })
    }

    private fun startListeningDelayed(delayMs: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (!isListening) {
                try {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    }
                    speechRecognizer?.startListening(intent)
                } catch (e: Exception) {
                    sendLog("Error start mic: ${e.message}")
                    initSpeechRecognizer()
                    startListeningDelayed(1500)
                }
            }
        }, delayMs)
    }

    private fun processVoiceCommand(rawInput: String) {
        val clean = rawInput.lowercase(Locale.ROOT)
            .replace(Regex("^(halo|hallo|asisten|wfn|hey)\\s+"), "")
            .replace(Regex("\\b(tolong|coba|dong|deh|ya|aplikasi|apk|game)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // 1. Cari di YouTube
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

        // 2. Maps
        if (clean.startsWith("arah ke") || clean.startsWith("rute ke") || clean.startsWith("lokasi ")) {
            val loc = clean.replace(Regex("^(arah ke|rute ke|lokasi)\\s+"), "").trim()
            speak("Mengarahkan ke $loc")
            val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(loc)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(mapIntent)
            return
        }

        // 3. Buka Aplikasi Apa Saja (wajib diawali kata buka/bukain/jalankan/main)
        if (Regex("^(buka|bukain|jalankan|masuk|main)\\s+").containsMatchIn(clean)) {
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
            } else {
                speak("Aplikasi $targetName tidak ditemukan")
            }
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
