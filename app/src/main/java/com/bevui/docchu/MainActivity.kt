package com.bevui.docchu

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var sr: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var listening = false
    private var lastPartial = ""
    private val h = Handler(Looper.getMainLooper())

    // ---- Camera gốc của Android (ổn định hơn camera trong WebView) ----
    @Volatile private var camState = "off"
    @Volatile private var lastFrame: String? = null
    @Volatile private var frameSeq = 0
    private var lastFrameT = 0L
    private val camExec = Executors.newSingleThreadExecutor()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
        askPerms()
    }

    private fun askPerms() {
        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()
        if (need.isNotEmpty()) requestPermissions(need, 1) else startNativeCamera()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startNativeCamera()
        else { camState = "denied"; showSettingsDialog() }
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            (camState == "off" || camState == "denied" || camState.startsWith("error"))) startNativeCamera()
    }

    private fun showSettingsDialog() {
        try {
            android.app.AlertDialog.Builder(this)
                .setTitle("Cần quyền camera")
                .setMessage("Game cần camera để bé chơi bằng động tác. Bấm \"Mở cài đặt\" → Quyền → Camera → Cho phép, rồi quay lại game.")
                .setPositiveButton("Mở cài đặt") { _, _ -> openAppSettings() }
                .setNegativeButton("Để sau", null)
                .show()
        } catch (e: Exception) {}
    }

    private fun openAppSettings() {
        try {
            val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (e: Exception) {}
    }

    private fun startNativeCamera() {
        if (camState == "on" || camState == "starting") return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { camState = "denied"; return }
        camState = "starting"
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            try {
                val provider = f.get()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(camExec) { img -> processFrame(img) }
                provider.unbindAll()
                try {
                    provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
                } catch (e: Exception) {
                    provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                }
                camState = "on"
            } catch (e: Exception) {
                camState = "error:" + (e.message ?: "")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun processFrame(img: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastFrameT >= 60) {
                lastFrameT = now
                var bmp = img.toBitmap()
                val m = Matrix()
                m.postRotate(img.imageInfo.rotationDegrees.toFloat())
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                val w = 320
                val hh = (w.toFloat() * bmp.height / bmp.width).toInt()
                bmp = Bitmap.createScaledBitmap(bmp, w, hh, true)
                val bos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                lastFrame = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                frameSeq++
            }
        } catch (e: Exception) {
        } finally {
            img.close()
        }
    }

    inner class Bridge {
        @JavascriptInterface fun speak(t: String) {
            h.post { tts?.stop(); tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "s") }
        }
        @JavascriptInterface fun startCamera() { h.post { startNativeCamera() } }
        @JavascriptInterface fun cameraState(): String = camState
        @JavascriptInterface fun frame(last: Int): String {
            val s = frameSeq
            val f = lastFrame
            return if (f != null && s != last) "$s|$f" else ""
        }
        @JavascriptInterface fun openSettings() { h.post { openAppSettings() } }
        @JavascriptInterface fun savePhoto(b64: String) {
            Thread {
                var ok = false
                try {
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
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
            putExtra("android.speech.extras.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", 15000L)
            putExtra("android.speech.extras.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS", 15000L)
            putExtra("android.speech.extras.SPEECH_INPUT_MINIMUM_LENGTH_MILLIS", 15000L)
        }
        try { sr!!.startListening(i) } catch (e: Exception) { again(400) }
    }

    override fun onPause() {
        listening = false; mute(false)
        try { sr?.cancel() } catch (e: Exception) {}
        super.onPause()
    }

    override fun onDestroy() {
        listening = false; mute(false)
        sr?.destroy(); tts?.shutdown(); camExec.shutdown()
        super.onDestroy()
    }
}
