package com.wfn.voicelauncher

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var speechRecognizer: SpeechRecognizer
    private lateinit var tts: TextToSpeech
    private lateinit var tvStatus: TextView
    private lateinit var tvAppCount: TextView
    private lateinit var btnSpeak: Button

    // Map<NamaAplikasiLowercase, PackageName>
    private val installedApps = mutableMapOf<String, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvAppCount = findViewById(R.id.tvAppCount)
        btnSpeak = findViewById(R.id.btnSpeak)

        tts = TextToSpeech(this, this)
        scanAllInstalledApps()
        setupSpeechRecognizer()

        btnSpeak.setOnClickListener {
            checkPermissionAndListen()
        }

        // Otomatis mulai mendengarkan begitu aplikasi dibuka
        checkPermissionAndListen()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale("id", "ID")
        }
    }

    private fun speak(text: String) {
        tvStatus.text = text
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
    }

    // 1. SCAN SEMUA APLIKASI DI HP OTOMATIS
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

            // Alias populer otomatis
            if (pkgName.contains("mobile.legends")) installedApps["ml"] = pkgName
            if (pkgName == "com.whatsapp") installedApps["wa"] = pkgName
            if (pkgName == "com.google.android.youtube") installedApps["yt"] = pkgName
            if (pkgName.contains("freefire")) installedApps["ff"] = pkgName
            if (pkgName == "com.instagram.android") installedApps["ig"] = pkgName
        }
        tvAppCount.text = "${resolveInfos.size} aplikasi siap dipanggil"
    }

    private fun checkPermissionAndListen() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
        } else {
            startListening()
        }
    }

    private fun startListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
        }
        speechRecognizer.startListening(intent)
    }

    private fun setupSpeechRecognizer() {
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                tvStatus.text = "Mendengarkan... silakan ucapkan perintah"
                btnSpeak.text = "MENDENGARKAN..."
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                btnSpeak.text = "TAP & BICARA"
            }
            override fun onError(error: Int) {
                btnSpeak.text = "TAP & BICARA"
                tvStatus.text = "Suara tidak tertangkap, tap tombol untuk ulangi."
            }
            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!matches.isNullOrEmpty()) {
                    processVoiceCommand(matches[0])
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    // 2. PARSER & EKSEKUTOR PERINTAH DETAIL
    private fun processVoiceCommand(rawInput: String) {
        val clean = rawInput.lowercase(Locale.ROOT)
            .replace(Regex("\\b(tolong|coba|dong|deh|ya|aplikasi|apk|game)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // Cari di YouTube: "cari [x] di youtube"
        if (clean.contains("youtube") && (clean.startsWith("cari") || clean.startsWith("putar"))) {
            val query = clean.replace(Regex("^(cariin|cari|putar|play)\\s+"), "")
                .replace(Regex("\\s+(di\\s+)?(youtube|yt)$"), "").trim()
            speak("Mencari $query di YouTube")
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")))
            return
        }

        // Maps / Rute: "arah ke [lokasi]"
        if (clean.startsWith("arah ke") || clean.startsWith("rute ke") || clean.startsWith("lokasi ")) {
            val loc = clean.replace(Regex("^(arah ke|rute ke|lokasi)\\s+"), "").trim()
            speak("Mengarahkan ke $loc")
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(loc)}")))
            return
        }

        // Buka Aplikasi Apa Saja di HP
        val targetName = clean.replace(Regex("^(buka|bukain|jalankan|masuk|main)\\s+"), "").trim()

        // 1. Cek kecocokan persis
        val exactPkg = installedApps[targetName]
        if (exactPkg != null) {
            launchPackage(targetName, exactPkg)
            return
        }

        // 2. Cek kecocokan sebagian (misal bilang "mobile legend" tanpa "s")
        val partialMatch = installedApps.entries.firstOrNull {
            it.key.contains(targetName) || targetName.contains(it.key)
        }
        if (partialMatch != null) {
            launchPackage(partialMatch.key, partialMatch.value)
            return
        }

        speak("Perintah '$rawInput' tidak ditemukan di daftar aplikasi.")
    }

    private fun launchPackage(name: String, pkg: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent != null) {
            speak("Membuka $name")
            startActivity(launchIntent)
        } else {
            speak("Gagal membuka $name")
        }
    }

    override fun onDestroy() {
        speechRecognizer.destroy()
        tts.shutdown()
        super.onDestroy()
    }
}
