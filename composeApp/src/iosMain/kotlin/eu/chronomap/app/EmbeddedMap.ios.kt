package eu.chronomap.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.interop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSURL
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun EmbeddedMap(html: String) {
    val current = remember { arrayOf("") }
    UIKitView(modifier = Modifier.fillMaxSize(), factory = {
        WKWebView(CGRectMake(0.0, 0.0, 0.0, 0.0), WKWebViewConfiguration()).apply {
            scrollView.scrollEnabled = false
            scrollView.bounces = false
            scrollView.showsVerticalScrollIndicator = false
            scrollView.showsHorizontalScrollIndicator = false
            current[0] = html
            loadHTMLString(html, NSURL.URLWithString("https://maplibre.org/"))
        }
    }, update = { view ->
        if (current[0] != html) { current[0] = html; view.loadHTMLString(html, NSURL.URLWithString("https://maplibre.org/")) }
    })
}
