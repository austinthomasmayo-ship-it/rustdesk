package com.carriez.flutter_hbb

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Insets
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory

object PocketAgent {
    private var fullScreen = false

    fun register(activity: Activity, engine: FlutterEngine) {
        val messenger = engine.dartExecutor.binaryMessenger
        engine.platformViewsController.registry.registerViewFactory("pocketagent/web", AgentWebViewFactory(messenger))
        MethodChannel(messenger, "pocketagent").setMethodCallHandler { call, result ->
            if (call.method == "full_screen") {
                setFullScreen(activity, call.arguments == true)
                result.success(null)
            } else {
                result.notImplemented()
            }
        }
    }

    // Flutter reads the camera cutout as padding, and RustDesk's touch mapping depends on that same
    // value. Hiding the cutout from Flutter keeps the picture and the touches lined up.
    private fun setFullScreen(activity: Activity, on: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        fullScreen = on
        activity.window.attributes = activity.window.attributes.apply {
            layoutInDisplayCutoutMode = if (on) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
        }
        val view = activity.findViewById<View>(FlutterActivity.FLUTTER_VIEW_ID) ?: return
        view.setOnApplyWindowInsetsListener { v, insets ->
            v.onApplyWindowInsets(
                if (!fullScreen) insets
                else WindowInsets.Builder(insets)
                    .setDisplayCutout(null)
                    .setInsets(WindowInsets.Type.displayCutout(), Insets.NONE)
                    .build()
            )
        }
        view.requestApplyInsets()
    }
}

private class AgentWebViewFactory(private val messenger: BinaryMessenger) :
    PlatformViewFactory(StandardMessageCodec.INSTANCE) {
    override fun create(context: Context, viewId: Int, args: Any?): PlatformView =
        AgentWebView(context, messenger, viewId, (args as Map<*, *>)["host"] as String)
}

@SuppressLint("SetJavaScriptEnabled")
private class AgentWebView(context: Context, messenger: BinaryMessenger, id: Int, private val host: String) :
    PlatformView, MethodChannel.MethodCallHandler {
    private val channel = MethodChannel(messenger, "pocketagent/web_$id")
    private val main = Handler(Looper.getMainLooper())
    private val web = WebView(context)

    init {
        channel.setMethodCallHandler(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.addJavascriptInterface(Bridge(), "PocketNative")
        web.webViewClient = object : WebViewClient() {
            // Only your own PC is ever shown in here. Any other link opens in the browser.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.scheme == "https" && url.host.equals(host, ignoreCase = true)) return false
                if (url.scheme == "https" && request.hasGesture()) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        view.context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) = CookieManager.getInstance().flush()

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) channel.invokeMethod("failed", error.description.toString())
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) channel.invokeMethod("failed", "Error ${response.statusCode}")
            }
        }
        web.loadUrl(Uri.Builder().scheme("https").encodedAuthority(host).path("/").build().toString())
    }

    override fun getView(): View = web

    override fun onMethodCall(call: io.flutter.plugin.common.MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "back" -> web.evaluateJavascript("!!(window.pocketBack && window.pocketBack())") { result.success(it == "true") }
            "ask" -> {
                val x = call.argument<Int>("x") ?: 0
                val y = call.argument<Int>("y") ?: 0
                web.evaluateJavascript("window.pocketAsk && window.pocketAsk($x, $y)") { result.success(null) }
            }
            else -> result.notImplemented()
        }
    }

    override fun dispose() {
        channel.setMethodCallHandler(null)
        web.destroy()
    }

    // The page calls these on a background thread; Flutter needs the main one.
    private inner class Bridge {
        @JavascriptInterface
        fun openDesktop(address: String) = send("open_desktop", address)

        @JavascriptInterface
        fun openRustDesk() = send("open_rustdesk", null)

        @JavascriptInterface
        fun changeAddress() = send("change_address", null)

        private fun send(method: String, value: String?) {
            main.post { channel.invokeMethod(method, value) }
        }
    }
}
