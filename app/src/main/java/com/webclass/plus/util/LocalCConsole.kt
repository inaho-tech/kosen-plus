package com.webclass.plus.util

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.util.concurrent.ArrayBlockingQueue

private const val HOST = "c-runner.kosen.invalid"
private const val ORIGIN = "https://c-runner.kosen.invalid"
private const val START_PAGE = "https://c-runner.kosen.invalid/index.html"
private const val POLICY = "default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; " +
    "worker-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'"

internal sealed interface CConsoleEvent {
    data object Compiling : CConsoleEvent
    data object Running : CConsoleEvent
    data object WaitingForInput : CConsoleEvent
    data class Output(val text: String) : CConsoleEvent
    data class Completed(val compiledOnly: Boolean, val code: Int) : CConsoleEvent
    data class Failed(val message: String) : CConsoleEvent
    data object TimedOut : CConsoleEvent
    data object Stopped : CConsoleEvent
}

internal class LocalCConsole(
    private val context: Context,
    private val onEvent: (CConsoleEvent) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val initializationTimeout = Runnable { fail("実行環境を起動できませんでした。") }
    private var browser: WebView? = null
    private var request: JSONObject? = null
    private var requestId = 0
    private var ready = false
    private var waitingForInput = false
    @Volatile private var input: InputSession? = null

    fun attach(view: WebView) {
        browser = view
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            fail("Android System WebView を更新すると、この端末でCコードを実行できます。")
            return
        }
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.isFocusable = false
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.url.toString() != START_PAGE

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val uri = request.url
                val name = uri.path?.removePrefix("/").orEmpty()
                if (request.method != "GET" || uri.scheme != "https" || uri.host != HOST ||
                    uri.port != -1 || uri.query != null || !name.matches(Regex("[A-Za-z0-9_./-]+")) ||
                    name.split('/').any { it.isEmpty() || it == "." || it == ".." }
                ) {
                    return emptyResponse(403, "Forbidden")
                }
                if (!request.isForMainFrame && name.startsWith("stdin/")) {
                    val session = input?.takeIf { it.id.toString() == name.removePrefix("stdin/") }
                        ?: return emptyResponse(404, "Not Found")
                    return WebResourceResponse(
                        "application/octet-stream", null, 200, "OK", mapOf("Cache-Control" to "no-store"),
                        ByteArrayInputStream(session.read())
                    )
                }
                return try {
                    val stream = context.assets.open("c-runner/$name")
                    val mime = when (name.substringAfterLast('.')) {
                        "html" -> "text/html"
                        "js" -> "text/javascript"
                        "wasm" -> "application/wasm"
                        else -> "application/octet-stream"
                    }
                    val headers = mapOf(
                        "Content-Security-Policy" to POLICY,
                        "X-Content-Type-Options" to "nosniff"
                    )
                    WebResourceResponse(mime, if (mime.startsWith("text/")) "UTF-8" else null, 200, "OK", headers, stream)
                } catch (_: FileNotFoundException) {
                    emptyResponse(404, "Not Found")
                } catch (_: java.io.IOException) {
                    emptyResponse(500, "Asset Error")
                }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                ready = false
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) fail("実行環境を開けませんでした。")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                ready = false
                fail("C実行環境が終了しました。もう一度実行してください。")
                (view.parent as? android.view.ViewGroup)?.removeView(view)
                view.destroy()
                if (browser === view) browser = null
                return true
            }
        }
        WebViewCompat.addWebMessageListener(view, "kosenC", setOf(ORIGIN)) { _, message, _, isMainFrame, _ ->
            if (!isMainFrame) return@addWebMessageListener
            val json = runCatching { JSONObject(message.data ?: return@addWebMessageListener) }.getOrNull()
                ?: return@addWebMessageListener
            receive(json)
        }
        view.loadUrl(START_PAGE)
    }

    fun start(source: String, stdin: String, run: Boolean) {
        if (request != null) return
        val id = ++requestId
        if (run) input = InputSession(id)
        request = JSONObject()
            .put("id", id)
            .put("source", source)
            .put("stdin", stdin)
            .put("run", run)
        onEvent(CConsoleEvent.Compiling)
        if (ready) {
            send()
        } else {
            handler.removeCallbacks(initializationTimeout)
            handler.postDelayed(initializationTimeout, 20_000)
        }
    }

    fun sendInput(line: String?): Boolean {
        if (!waitingForInput) return false
        val bytes = line?.let { (it + "\n").toByteArray() } ?: ByteArray(0)
        if (input?.offer(bytes) != true) return false
        waitingForInput = false
        return true
    }

    fun stop() {
        if (request == null) return
        closeInput()
        if (ready) browser?.evaluateJavascript("globalThis.stopC()", null)
        complete(CConsoleEvent.Stopped)
    }

    fun dispose(view: WebView) {
        if (browser !== view) return
        handler.removeCallbacks(initializationTimeout)
        browser = null
        ready = false
        request = null
        closeInput()
        view.destroy()
    }

    private fun send() {
        handler.removeCallbacks(initializationTimeout)
        val json = request ?: return
        browser?.evaluateJavascript("globalThis.startC(" + json.toString() + ")", null)
    }

    private fun receive(json: JSONObject) {
        val type = json.optString("type")
        if (type == "ready") {
            ready = true
            send()
            return
        }
        if (request == null || json.optInt("id", -1) != requestId) return
        when (type) {
            "running" -> onEvent(CConsoleEvent.Running)
            "waitingForInput" -> {
                waitingForInput = true
                onEvent(CConsoleEvent.WaitingForInput)
            }
            "output" -> onEvent(CConsoleEvent.Output(json.optString("text")))
            "finished" -> complete(CConsoleEvent.Completed(json.optString("stage") == "compile", json.optInt("code")))
            "error" -> fail(json.optString("text").ifBlank { "Cコードを実行できませんでした。" })
            "timeout" -> complete(CConsoleEvent.TimedOut)
            "stopped" -> complete(CConsoleEvent.Stopped)
        }
    }

    private fun fail(message: String) = complete(CConsoleEvent.Failed(message))

    private fun complete(event: CConsoleEvent) {
        handler.removeCallbacks(initializationTimeout)
        request = null
        closeInput()
        onEvent(event)
    }

    private fun closeInput() {
        waitingForInput = false
        input?.close()
        input = null
    }

    private fun emptyResponse(code: Int, reason: String) =
        WebResourceResponse("text/plain", "UTF-8", code, reason, emptyMap(), ByteArrayInputStream(ByteArray(0)))
}

private class InputSession(val id: Int) {
    private val lines = ArrayBlockingQueue<ByteArray>(1)
    @Volatile private var closed = false

    fun offer(bytes: ByteArray): Boolean = !closed && lines.offer(bytes)

    fun read(): ByteArray {
        if (closed) return ByteArray(0)
        return try {
            lines.take()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            ByteArray(0)
        }
    }

    fun close() {
        closed = true
        lines.clear()
        lines.offer(ByteArray(0))
    }
}
