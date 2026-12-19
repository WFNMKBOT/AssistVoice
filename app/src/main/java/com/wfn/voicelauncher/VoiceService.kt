package com.wfn.voicelauncher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener as AndroidRecListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import java.util.Locale

class VoiceService : Service(), TextToSpeech.OnInitListener, VoskListener {

    private var speechService: SpeechService? = null
    private var voskModel: Model? = null
    private var idRecognizer: SpeechRecognizer? = null
    private lateinit var idIntent: Intent
    private lateinit var tts: TextToSpeech

    private val installedApps = mutableMapOf<String, String>()
    private val handler = Handler(Looper.getMainLooper())
    private var isAwake = false
    private val idleTimeoutMs = 60_000L

    private val sleepRunnable = Runnable {
        if (isAwake) goBackToStandby("Mode tidur aktif")
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    handler.removeCallbacks(sleepRunnable)
                    stopIndoListener()
                    speechService?.setPause(true)
                    isAwake = false
                    sendLog("Layar mati: Mic OFF total")
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (!isAwake) {
                        speechService?.setPause(false)
                        sendLog("Standby! Panggil: 'Computer' / 'Jarvis'")
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        tts = TextToSpeech(this, this)
        scanAllInstalledApps()
        startForegroundNotification()
        setupIndoSpeechRecognizer()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(screenReceiver, filter)

        initOfflineVosk()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        sendLog(
            if (voskModel == null) "Memuat mesin wake-word..."
            else if (isAwake) "ON (Bahasa Indonesia): Ucapkan perintah..."
            else "Standby! Panggil: 'Computer' atau 'Jarvis'"
        )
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

    private fun speak(text: String, resumeIndoAfter: Boolean = false) {
        sendLog("Asisten: $text")
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
        if (resumeIndoAfter && isAwake) {
            handler.postDelayed({ startIndoListener() }, 1200)
        }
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
            .setContentTitle("WFN Smart Assistant")
            .setContentText("Panggil 'Computer' atau 'Jarvis' untuk mengaktifkan")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        startForeground(1, notification)
    }

    // 1. VOSK OFFLINE: Dikunci hanya fokus mendeteksi Wake Word Inggris
    private fun initOfflineVosk() {
        StorageService.unpack(this, "model-id", "model",
            { model ->
                voskModel = model
                // Grammar list: Vosk hanya fokus mencocokkan kata pemicu ini -> super akurat!
                val grammar = "[\"computer\", \"jarvis\", \"assistant\", \"[unk]\"]"
                val rec = Recognizer(model, 16000.0f, grammar)
                speechService = SpeechService(rec, 16000.0f)
                speechService?.startListening(this)
                sendLog("Standby Aktif! Panggil: 'Computer' / 'Jarvis'")
            },
            { e -> sendLog("Gagal memuat model: ${e.message}") }
        )
    }

    override fun onPartialResult(hypothesis: String?) {
        if (isAwake) return
        val text = parseVoskJson(hypothesis)
        if (hasWakeWord(text)) wakeUpAssistant()
    }

    override fun onResult(hypothesis: String?) {
        if (isAwake) return
        val text = parseVoskJson(hypothesis)
        if (hasWakeWord(text)) wakeUpAssistant()
    }

    override fun onFinalResult(hypothesis: String?) {}
    override fun onError(e: Exception?) {}
    override fun onTimeout() {}

    private fun hasWakeWord(text: String): Boolean {
        return Regex("\\b(computer|jarvis|assistant)\\b").containsMatchIn(text)
    }

    private fun parseVoskJson(jsonStr: String?): String {
        if (jsonStr.isNullOrEmpty()) return ""
        return try {
            val obj = JSONObject(jsonStr)
            obj.optString("text", obj.optString("partial", "")).lowercase(Locale.ROOT).trim()
        } catch (e: Exception) {
            ""
        }
    }

    // 2. ANDROID SPEECH RECOGNIZER (id-ID): Aktif saat ON untuk Bahasa Indonesia jernih
    private fun setupIndoSpeechRecognizer() {
        idIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }

        idRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : AndroidRecListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    sendLog("ON (Indo) -> Silakan bicara...")
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    if (isAwake) {
                        handler.postDelayed({ startIndoListener() }, 400)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull() ?: return
                    sendLog("Mendengar: \"$text\"")
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull()?.lowercase(Locale.ROOT)?.trim() ?: ""
                    if (text.isNotEmpty()) {
                        sendLog("Perintah: \"$text\"")
                        resetIdleTimer()
                        processVoiceCommand(text)
                    }
                    if (isAwake) {
                        handler.postDelayed({ startIndoListener() }, 600)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun startIndoListener() {
        if (!isAwake) return
        try {
            idRecognizer?.cancel()
            idRecognizer?.startListening(idIntent)
        } catch (_: Exception) {}
    }

    private fun stopIndoListener() {
        try {
            idRecognizer?.cancel()
        } catch (_: Exception) {}
    }

    private fun wakeUpAssistant() {
        if (isAwake) return
        isAwake = true
        // Jeda mic Vosk agar mic dipakai penuh oleh recognizer Bahasa Indonesia
        speechService?.setPause(true)
        speak("Ya, siap", resumeIndoAfter = true)
        resetIdleTimer()
    }

    private fun goBackToStandby(voiceMsg: String) {
        isAwake = false
        handler.removeCallbacks(sleepRunnable)
        stopIndoListener()
        speechService?.setPause(false)
        speak(voiceMsg, resumeIndoAfter = false)
        sendLog("OFF (Standby panggil: 'Computer' / 'Jarvis')")
    }

    private fun resetIdleTimer() {
        handler.removeCallbacks(sleepRunnable)
        handler.postDelayed(sleepRunnable, idleTimeoutMs)
    }

    private fun scanAllInstalledApps() {
        installedApps.clear()
        val allApps = packageManager.getInstalledApplications(0)
        for (appInfo in allApps) {
            val pkgName = appInfo.packageName
            if (packageManager.getLaunchIntentForPackage(pkgName) == null) continue

            val appName = packageManager.getApplicationLabel(appInfo)
                .toString()
                .lowercase(Locale.ROOT)
                .trim()

            if (appName.isNotEmpty()) installedApps[appName] = pkgName

            if (pkgName.contains("mobile.legends") || appName.contains("mobile legend")) {
                installedApps["ml"] = pkgName
                installedApps["mobile legend"] = pkgName
                installedApps["mobile legends"] = pkgName
            }
            if (pkgName == "com.whatsapp") {
                installedApps["wa"] = pkgName
                installedApps["whatsapp"] = pkgName
            }
            if (pkgName == "com.google.android.youtube") {
                installedApps["yt"] = pkgName
                installedApps["youtube"] = pkgName
            }
            if (pkgName.contains("freefire") || appName.contains("free fire")) {
                installedApps["ff"] = pkgName
                installedApps["free fire"] = pkgName
            }
        }
    }

    private fun processVoiceCommand(rawInput: String) {
        if (Regex("^(tidur|matikan|istirahat|off|stop|berhenti|selesai)$").matches(rawInput)) {
            goBackToStandby("Siap, asisten istirahat")
            return
        }

        val clean = rawInput
            .replace(Regex("\\b(tolong|coba|dong|deh|ya|aplikasi|apk|game)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // Cari di YouTube
        if (clean.contains("youtube") && (clean.startsWith("cari") || clean.startsWith("putar"))) {
            val query = clean.replace(Regex("^(cariin|cari|putar)\\s+"), "")
                .replace(Regex("\\s+(di\\s+)?(youtube|yt)$"), "").trim()
            speak("Mencari $query di YouTube")
            val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(ytIntent)
            return
        }

        // Maps / Rute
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
        val openPrefix = Regex("^(buka|bukain|jalankan|masuk|main|open)\\s+")
        if (openPrefix.containsMatchIn(clean)) {
            val targetName = clean.replace(openPrefix, "").trim()
            if (targetName.isEmpty()) return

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
                speak("Aplikasi $targetName tidak ditemukan", resumeIndoAfter = true)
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
        unregisterReceiver(screenReceiver)
        handler.removeCallbacksAndMessages(null)
        stopIndoListener()
        idRecognizer?.destroy()
        speechService?.stop()
        speechService?.shutdown()
        voskModel?.close()
        tts.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
