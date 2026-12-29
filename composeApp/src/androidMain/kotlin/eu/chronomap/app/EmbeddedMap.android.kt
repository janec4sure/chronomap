package eu.chronomap.app

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.Color

@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun EmbeddedMap(html: String) {
    val holder = remember { arrayOfNulls<WebView>(1) }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
        WebView(context).apply {
            setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.loadsImagesAutomatically = true
            settings.blockNetworkLoads = false
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN,
                    android.view.MotionEvent.ACTION_MOVE -> view.parent?.requestDisallowInterceptTouchEvent(true)
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL -> view.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
            webViewClient = WebViewClient()
            tag = html
            loadDataWithBaseURL("https://maplibre.org/", html, "text/html", "UTF-8", null)
            holder[0] = this
        }
    }, update = { view ->
        if (view.tag != html) { view.tag = html; view.loadDataWithBaseURL("https://maplibre.org/", html, "text/html", "UTF-8", null) }
    })
    DisposableEffect(Unit) { onDispose { holder[0]?.apply { stopLoading(); loadUrl("about:blank"); destroy() }; holder[0] = null } }
}
