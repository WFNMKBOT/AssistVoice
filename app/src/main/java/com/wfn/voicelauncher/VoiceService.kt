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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import java.util.Locale

class VoiceService : Service(), TextToSpeech.OnInitListener, RecognitionListener {

    private var speechService: SpeechService? = null
    private var voskModel: Model? = null
    private lateinit var tts: TextToSpeech
    private val installedApps = mutableMapOf<String, String>()
    private val handler = Handler(Looper.getMainLooper())

    private var isAwake = false
    private val idleTimeoutMs = 120_000L

    private val sleepRunnable = Runnable {
        if (isAwake) {
            isAwake = false
            speak("Mode tidur aktif")
            sendLog("OFF (Standby panggil: 'Assisten')")
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    speechService?.setPause(true)
                    isAwake = false
                    handler.removeCallbacks(sleepRunnable)
                    sendLog("Layar mati: Mic OFF total")
                }
                Intent.ACTION_SCREEN_ON -> {
                    speechService?.setPause(false)
                    sendLog(if (isAwake) "ON -> Silakan beri perintah" else "Standby panggil: 'Assisten'")
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        tts = TextToSpeech(this, this)
        scanAllInstalledApps()
        startForegroundNotification()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(screenReceiver, filter)

        initOfflineVosk()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        sendLog(
            if (speechService == null) "Memuat mesin suara..."
            else if (isAwake) "ON! Ucapkan 'Buka [Aplikasi]'"
            else "Standby! Panggil 'Assisten' (${installedApps.size} app)"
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
            .setContentTitle("WFN Smart Assistant")
            .setContentText("Panggil 'Assisten' sekali untuk mengaktifkan")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        startForeground(1, notification)
    }

    private fun initOfflineVosk() {
        sendLog("Mengekstrak model suara offline...")
        StorageService.unpack(this, "model-id", "model",
            { model ->
                voskModel = model
                val rec = Recognizer(model, 16000.0f)
                speechService = SpeechService(rec, 16000.0f)
                speechService?.startListening(this)
                sendLog("Standby Aktif! Panggil: 'Assisten'")
            },
            { exception ->
                sendLog("Gagal memuat model: ${exception.message}")
            }
        )
    }

    override fun onPartialResult(hypothesis: String?) {
        val text = parseVoskJson(hypothesis)
        if (text.isEmpty()) return

        if (!isAwake) {
            sendLog("Standby dengar: \"$text\"")
            if (hasWakeWord(text)) {
                wakeUpAssistant()
            }
        } else {
            sendLog("ON dengar: \"$text\"")
        }
    }

    override fun onResult(hypothesis: String?) {
        val text = parseVoskJson(hypothesis)
        if (text.isEmpty()) return

        if (!isAwake) {
            sendLog("Standby hasil: \"$text\"")
            if (hasWakeWord(text)) {
                wakeUpAssistant()
            }
            return
        }

        resetIdleTimer()

        val cleanCmd = stripWakeWord(text)
        if (cleanCmd.isEmpty()) return

        if (Regex("^(tidur|matikan|istirahat|off|stop|berhenti|sleep)$").matches(cleanCmd)) {
            isAwake = false
            handler.removeCallbacks(sleepRunnable)
            speak("Siap, asisten istirahat")
            sendLog("OFF (Standby panggil: 'Assisten')")
            return
        }

        processVoiceCommand(cleanCmd)
    }

    override fun onFinalResult(hypothesis: String?) {}
    override fun onError(e: Exception?) {
        sendLog("Error audio: ${e?.message}")
    }
    override fun onTimeout() {}

    private fun wakeUpAssistant() {
        isAwake = true
        speak("Ya, siap")
        sendLog("ON! Sekarang ucapkan 'Buka [Nama Aplikasi]'")
        resetIdleTimer()
    }

    private fun resetIdleTimer() {
        handler.removeCallbacks(sleepRunnable)
        handler.postDelayed(sleepRunnable, idleTimeoutMs)
    }

    // Wake word cukup 1 kata: "Assisten" / "Assistant" / "Asisten" / "Assist"
    private fun hasWakeWord(text: String): Boolean {
        return Regex("\\b(assistant|assisten|asisten|assist|asis|exist)\\b").containsMatchIn(text)
    }

    private fun stripWakeWord(text: String): String {
        return text.replace(Regex("\\b(assistant|assisten|asisten|assist|asis|exist)\\b"), "").trim()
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
                installedApps["emel"] = pkgName
                installedApps["m l"] = pkgName
                installedApps["mobile legend"] = pkgName
                installedApps["mobile legends"] = pkgName
            }
            if (pkgName == "com.whatsapp") {
                installedApps["wa"] = pkgName
                installedApps["w a"] = pkgName
                installedApps["whatsapp"] = pkgName
                installedApps["what's up"] = pkgName
            }
            if (pkgName == "com.google.android.youtube") {
                installedApps["yt"] = pkgName
                installedApps["youtube"] = pkgName
                installedApps["you tube"] = pkgName
            }
            if (pkgName.contains("freefire") || appName.contains("free fire")) {
                installedApps["ff"] = pkgName
                installedApps["f f"] = pkgName
                installedApps["free fire"] = pkgName
            }
        }
    }

    private fun processVoiceCommand(rawInput: String) {
        val clean = rawInput
            .replace(Regex("\\b(tolong|coba|dong|deh|ya|aplikasi|apk|game)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (clean.contains("youtube") && (clean.startsWith("cari") || clean.startsWith("putar") || clean.startsWith("search"))) {
            val query = clean.replace(Regex("^(cariin|cari|putar|play|search)\\s+"), "")
                .replace(Regex("\\s+(di\\s+)?(youtube|yt)$"), "").trim()
            speak("Mencari $query di YouTube")
            val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(ytIntent)
            return
        }

        if (clean.startsWith("arah ke") || clean.startsWith("rute ke") || clean.startsWith("lokasi ")) {
            val loc = clean.replace(Regex("^(arah ke|rute ke|lokasi)\\s+"), "").trim()
            speak("Mengarahkan ke $loc")
            val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(loc)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(mapIntent)
            return
        }

        val openPrefix = Regex("^(buka|bukain|book a|book|jalankan|masuk|main|open)\\s+")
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
        unregisterReceiver(screenReceiver)
        handler.removeCallbacksAndMessages(null)
        speechService?.stop()
        speechService?.shutdown()
        voskModel?.close()
        tts.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
