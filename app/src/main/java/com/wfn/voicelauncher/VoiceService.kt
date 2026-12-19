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

    // Status ON/OFF Perintah
    private var isAwake = false
    private val sleepRunnable = Runnable {
        isAwake = false
        sendLog("OFF (Standby panggil: 'Assist Wahyu')")
    }

    // Matikan mic otomatis saat layar mati, nyalakan saat layar hidup
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    speechService?.setPause(true)
                    isAwake = false
                    sendLog("Layar mati: Mic OFF total (Hemat Baterai)")
                }
                Intent.ACTION_SCREEN_ON -> {
                    speechService?.setPause(false)
                    sendLog("Standby panggil: 'Assist Wahyu'")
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
            .setContentTitle("WFN Smart Standby")
            .setContentText("Panggil 'Assist Wahyu' untuk mengaktifkan")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        startForeground(1, notification)
    }

    private fun initOfflineVosk() {
        sendLog("Menyiapkan mesin wake-word offline...")
        StorageService.unpack(this, "model-id", "model",
            { model ->
                voskModel = model
                val rec = Recognizer(model, 16000.0f)
                speechService = SpeechService(rec, 16000.0f)
                speechService?.startListening(this)
                sendLog("Standby Hemat Daya. Panggil: 'Assist Wahyu'")
            },
            { exception ->
                sendLog("Gagal memuat model suara: ${exception.message}")
            }
        )
    }

    override fun onPartialResult(hypothesis: String?) {
        val text = parseVoskJson(hypothesis)
        if (text.isEmpty()) return

        // Cek pemicu "assist wahyu" / "asis wahyu"
        if (!isAwake && hasWakeWord(text)) {
            wakeUpAssistant()
            val afterWake = stripWakeWord(text)
            if (afterWake.length > 3) {
                sendLog("ON -> Mendengar: $afterWake")
            }
        } else if (isAwake) {
            sendLog("ON -> Mendengar: $text")
        }
    }

    override fun onResult(hypothesis: String?) {
        val text = parseVoskJson(hypothesis)
        if (text.isEmpty()) return

        if (hasWakeWord(text)) {
            val commandPart = stripWakeWord(text)
            if (commandPart.isEmpty()) {
                // User hanya bilang "Assist Wahyu" lalu jeda
                wakeUpAssistant()
                speak("Ya?")
            } else {
                // User langsung menyambung: "Assist Wahyu buka ML"
                processVoiceCommand(commandPart)
                goBackToSleep()
            }
            return
        }

        if (isAwake) {
            processVoiceCommand(text)
            goBackToSleep()
        }
    }

    override fun onFinalResult(hypothesis: String?) {}
    override fun onError(e: Exception?) {
        sendLog("Error audio: ${e?.message}")
    }
    override fun onTimeout() {}

    private fun wakeUpAssistant() {
        isAwake = true
        sendLog("ON! Silakan ucapkan perintah (6 detik)...")
        handler.removeCallbacks(sleepRunnable)
        handler.postDelayed(sleepRunnable, 6000) // Otomatis OFF lagi setelah 6 detik
    }

    private fun goBackToSleep() {
        handler.removeCallbacks(sleepRunnable)
        handler.postDelayed(sleepRunnable, 1000)
    }

    private fun hasWakeWord(text: String): Boolean {
        return Regex("\\b(assist|asis|asisten)\\s+wahyu\\b").containsMatchIn(text)
    }

    private fun stripWakeWord(text: String): String {
        return text.replace(Regex(".*\\b(assist|asis|asisten)\\s+wahyu\\b"), "").trim()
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
        val clean = rawInput
            .replace(Regex("\\b(tolong|coba|dong|deh|ya|aplikasi|apk|game)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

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

        if (clean.startsWith("arah ke") || clean.startsWith("rute ke") || clean.startsWith("lokasi ")) {
            val loc = clean.replace(Regex("^(arah ke|rute ke|lokasi)\\s+"), "").trim()
            speak("Mengarahkan ke $loc")
            val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(loc)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(mapIntent)
            return
        }

        val targetName = clean.replace(Regex("^(buka|bukain|jalankan|masuk|main)\\s+"), "").trim()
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
