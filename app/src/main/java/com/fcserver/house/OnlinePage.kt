package com.fcserver.house

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

internal fun isServerUri(uri: Uri): Boolean {
    val origin = Uri.parse(SERVER_ORIGIN)
    return uri.scheme == origin.scheme && uri.host == origin.host && uri.port == origin.port && uri.userInfo == null
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun OnlinePage(path: String, close: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val browser = remember { WebView(context) }
    var files by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    var multi by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(12)) { uris ->
        files?.onReceiveValue(if (uris.isEmpty()) null else (if (multi) uris else uris.take(1)).toTypedArray())
        files = null
    }
    DisposableEffect(browser) {
        browser.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
        }
        browser.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams,
            ): Boolean {
                files?.onReceiveValue(null)
                files = callback
                multi = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                try {
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                } catch (_: android.content.ActivityNotFoundException) {
                    files?.onReceiveValue(null)
                    files = null
                }
                return true
            }
        }
        browser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !isServerUri(request.url)

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (isServerUri(request.url) || request.url.scheme in setOf("data", "blob")) return null
                return WebResourceResponse("text/plain", "UTF-8", null)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
                if (request.isForMainFrame) error = true
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) error = true
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!isServerUri(Uri.parse(url))) return
                view.evaluateJavascript(
                    """(() => {
                        const style = document.createElement('style');
                        style.textContent = '.app-shell > .van-nav-bar__placeholder, .app-shell > .van-nav-bar { display:none!important }';
                        document.head.appendChild(style);
                    })();""".trimIndent(),
                    null,
                )
            }
        }
        onDispose {
            files?.onReceiveValue(null)
            (browser.parent as? ViewGroup)?.removeView(browser)
            browser.destroy()
        }
    }
    LaunchedEffect(path) {
        error = false
        browser.loadUrl("$SERVER_ORIGIN$path")
    }
    BackHandler {
        if (!error && browser.canGoBack()) browser.goBack() else close()
    }
    Column(modifier) {
        if (error) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("这个页面需要网络连接。")
                Button(onClick = {
                    error = false
                    browser.loadUrl("$SERVER_ORIGIN$path")
                }, shape = ButtonShape) { Text("重试") }
            }
        } else {
            AndroidView(factory = { browser }, modifier = Modifier.fillMaxSize())
        }
    }
}
