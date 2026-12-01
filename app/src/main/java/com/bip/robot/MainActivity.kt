package com.bip.robot

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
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

    private lateinit var webView: WebView
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var started = false

    private val host = "appassets.androidplatform.net"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        webView = WebView(this)
        setContentView(webView)
        setupWebView()
        setupTts()

        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isEmpty()) startApp() else requestPermissions(need.toTypedArray(), 100)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        startApp() // izin verilmese de sayfa açılır, kamera/mikrofon mesajını kendisi gösterir
    }

    private fun startApp() {
        if (started) return
        started = true
        webView.loadUrl("https://$host/assets/index.html")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val loader = WebViewAssetLoader.Builder()
            .setDomain(host)
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
        }
        webView.setBackgroundColor(0xFF1D2B2F.toInt())

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == host) return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url))
                } catch (_: Exception) {
                }
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    if (request.origin.host != host) {
                        request.deny()
                        return@runOnUiThread
                    }
                    val ok = request.resources.filter { res ->
                        when (res) {
                            PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                                checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                            PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            else -> false
                        }
                    }
                    if (ok.isEmpty()) request.deny() else request.grant(ok.toTypedArray())
                }
            }
        }

        webView.addJavascriptInterface(Bridge(), "AndroidBridge")
    }

    /* ---------- Konuşma tanıma ---------- */

    private fun js(code: String) {
        webView.evaluateJavascript(code, null)
    }

    private fun fireStt(type: String, text: String) {
        js("window.__stt&&window.__stt(${JSONObject.quote(type)},${JSONObject.quote(text)})")
    }

    private fun startStt(lang: String) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            fireStt("error", "audio-capture")
            fireStt("end", "")
            return
        }
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            private fun first(b: android.os.Bundle?): String =
                b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

            override fun onReadyForSpeech(params: Bundle?) = fireStt("start", "")
            override fun onPartialResults(partialResults: Bundle?) {
                val t = first(partialResults)
                if (t.isNotEmpty()) fireStt("partial", t)
            }

            override fun onResults(results: Bundle?) {
                val t = first(results)
                if (t.isNotEmpty()) fireStt("final", t)
                fireStt("end", "")
            }

            override fun onError(error: Int) {
                val code = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "no-speech"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "not-allowed"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network"
                    else -> "aborted"
                }
                fireStt("error", code)
                fireStt("end", "")
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        r.startListening(intent)
    }

    /* ---------- Sesli okuma ---------- */

    private fun fireTts(type: String, id: String) {
        js("window.__tts&&window.__tts(${JSONObject.quote(type)},$id)")
    }

    private fun setupTts() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) {
                        runOnUiThread { fireTts("start", utteranceId) }
                    }

                    override fun onDone(utteranceId: String) {
                        runOnUiThread { fireTts("end", utteranceId) }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String) {
                        runOnUiThread { fireTts("error", utteranceId) }
                    }

                    override fun onError(utteranceId: String, errorCode: Int) {
                        runOnUiThread { fireTts("error", utteranceId) }
                    }
                })
            }
        }
    }

    /* ---------- Sayfa ile köprü ---------- */

    inner class Bridge {
        @JavascriptInterface
        fun startListening(lang: String) {
            runOnUiThread { startStt(lang) }
        }

        @JavascriptInterface
        fun stopListening() {
            runOnUiThread { recognizer?.stopListening() }
        }

        @JavascriptInterface
        fun abortListening() {
            runOnUiThread {
                recognizer?.cancel()
                fireStt("end", "")
            }
        }

        @JavascriptInterface
        fun speak(text: String, lang: String, pitch: Double, rate: Double, id: Int) {
            runOnUiThread {
                val t = tts
                if (t == null || !ttsReady) {
                    fireTts("error", id.toString())
                    return@runOnUiThread
                }
                t.language = Locale.forLanguageTag(lang)
                t.setPitch(pitch.toFloat())
                t.setSpeechRate(rate.toFloat())
                t.speak(text, TextToSpeech.QUEUE_ADD, null, id.toString())
            }
        }

        @JavascriptInterface
        fun stopSpeak() {
            runOnUiThread { tts?.stop() }
        }
    }

    override fun onPause() {
        super.onPause()
        if (recognizer != null) {
            recognizer?.cancel()
            fireStt("end", "")
        }
        tts?.stop()
        js("window.speechSynthesis&&speechSynthesis.cancel()")
        webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        tts?.shutdown()
        webView.destroy()
        super.onDestroy()
    }
}
