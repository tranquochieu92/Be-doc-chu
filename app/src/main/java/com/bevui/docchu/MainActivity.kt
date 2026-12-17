package com.bevui.docchu

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var sr: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var listening = false
    private var lastPartial = ""
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (need.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) requestPermissions(need, 1)
        tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts?.language = Locale("vi", "VN") }
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(r.url)
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(r: PermissionRequest) { runOnUiThread { r.grant(r.resources) } }
        }
        web.addJavascriptInterface(Bridge(), "Native")
        setContentView(web)
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    inner class Bridge {
        @JavascriptInterface fun speak(t: String) {
            h.post { tts?.stop(); tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "s") }
        }
        @JavascriptInterface fun savePhoto(b64: String) {
            Thread {
                var ok = false
                try {
                    val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    val name = "TuyetLam_" + System.currentTimeMillis() + ".jpg"
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        val v = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, name)
                            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/TuyetLam")
                        }
                        val u = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                        if (u != null) { contentResolver.openOutputStream(u)?.use { it.write(bytes) }; ok = true }
                    } else {
                        val d = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES)
                        java.io.File(d, name).writeBytes(bytes); ok = true
                    }
                } catch (e: Exception) {}
                h.post { web.evaluateJavascript("window.onSaved&&window.onSaved($ok)", null) }
            }.start()
        }
        @JavascriptInterface fun startListen() {
            h.post { if (!listening) { listening = true; lastPartial = ""; mute(true); begin() } }
        }
        @JavascriptInterface fun stopListen() {
            h.post {
                listening = false; lastPartial = ""; mute(false)
                try { sr?.cancel() } catch (e: Exception) {}
            }
        }
    }

    // Tắt tiếng "bíp" của bộ nhận dạng mỗi lần mở lại
    private fun mute(on: Boolean) {
        try {
            val a = getSystemService(AUDIO_SERVICE) as AudioManager
            val d = if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
            a.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, d, 0)
            a.adjustStreamVolume(AudioManager.STREAM_SYSTEM, d, 0)
        } catch (e: Exception) {}
    }

    private fun send(t: String, final: Boolean) =
        web.evaluateJavascript("window.onSpeech(${JSONObject.quote(t)},$final)", null)

    private fun again(ms: Long) { if (listening) h.postDelayed({ if (listening) begin() }, ms) }

    private fun flush() {
        if (lastPartial.isNotBlank()) { send(lastPartial, true) }
        lastPartial = ""
    }

    private fun begin() {
        if (!listening) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            web.evaluateJavascript("window.onNoSpeech&&window.onNoSpeech()", null); return
        }
        if (sr == null) {
            sr = SpeechRecognizer.createSpeechRecognizer(this)
            sr!!.setRecognitionListener(object : RecognitionListener {
                override fun onResults(r: Bundle?) {
                    val t = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!t.isNullOrBlank()) { send(t, true); lastPartial = "" } else flush()
                    again(20)
                }
                override fun onPartialResults(p: Bundle?) {
                    p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let {
                        if (it.isNotBlank()) { lastPartial = it; send(it, false) }
                    }
                }
                override fun onError(e: Int) {
                    flush()
                    when (e) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> again(20)
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> { listening = false }
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                            try { sr?.cancel() } catch (x: Exception) {}
                            again(500)
                        }
                        else -> again(400)
                    }
                }
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(t: Int, p: Bundle?) {}
            })
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // Cho bé nghỉ lâu mà mic không tự ngắt
            putExtra("android.speech.extras.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", 15000L)
            putExtra("android.speech.extras.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS", 15000L)
            putExtra("android.speech.extras.SPEECH_INPUT_MINIMUM_LENGTH_MILLIS", 15000L)
        }
        try { sr!!.startListening(i) } catch (e: Exception) { again(400) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty()) web.post { web.reload() }
    }

    override fun onPause() {
        listening = false; mute(false)
        try { sr?.cancel() } catch (e: Exception) {}
        super.onPause()
    }

    override fun onDestroy() {
        listening = false; mute(false)
        sr?.destroy(); tts?.shutdown()
        super.onDestroy()
    }
}
