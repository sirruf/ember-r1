package io.github.sirruf.ember.ui

import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import androidx.compose.ui.geometry.Offset
import android.annotation.SuppressLint
import android.net.ConnectivityManager
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.sirruf.ember.wifi.Portal

/**
 * Sign-in page of a Wi-Fi network. The whole launcher process is bound to that network while the page is open:
 * the network has no internet yet, so Android would otherwise send the page over the cellular data instead.
 * After every loaded page Android checks the network again; once it has internet the screen closes (PortalDone).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PortalScreen(portal: Portal?, wheel: Int, onLoaded: () -> Unit) {
    val context = LocalContext.current
    val cm = remember { context.getSystemService(ConnectivityManager::class.java) }
    val network = portal?.network
    // Bind before the WebView below makes its first request; unbind when the screen goes.
    remember(network) { if (network != null) cm.bindProcessToNetwork(network) }
    DisposableEffect(network) { onDispose { cm.bindProcessToNetwork(null) } }
    // The launcher window ignores the keyboard (adjustNothing); here it shrinks above it, so the WebView keeps the
    // focused field in view.
    val window = (context as? android.app.Activity)?.window
    DisposableEffect(window) {
        window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose { window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING) }
    }

    var status by remember { mutableStateOf(t("portal.opening_the_networks_page")) }
    var web by remember { mutableStateOf<WebView?>(null) }
    val step = with(LocalDensity.current) { 140.dp.toPx() }.toInt()
    var lastWheel by remember { mutableStateOf(wheel) }
    LaunchedEffect(wheel) { web?.scrollBy(0, (wheel - lastWheel) * step); lastWheel = wheel }

    OsScale { Column(Modifier.fillMaxSize().background(Os.Void).padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OsTitle(t("portal.sign_in"), "// " + (portal?.ssid ?: "Wi-Fi"), Modifier.padding(start = 6.dp), style = OsType.Title.copy(fontSize = 20.sp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth().weight(1f).border(1.dp, Os.Signal).padding(1.dp).background(Color.White)) {
                if (portal == null) {
                    OsText(t("portal.the_network_no_longer"), OsType.Label, Modifier.align(Alignment.Center).padding(20.dp), color = Color.Black)
                } else AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.apply {
                                javaScriptEnabled = true // portals are forms with scripts
                                domStorageEnabled = true
                                allowFileAccess = false
                                allowContentAccess = false
                                javaScriptCanOpenWindowsAutomatically = false
                                setSupportMultipleWindows(false)
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                setGeolocationEnabled(false)
                                isAlgorithmicDarkeningAllowed = false // the launcher is dark; the portal keeps its own look
                            }
                            setBackgroundColor(android.graphics.Color.WHITE)
                            CookieManager.getInstance().setAcceptCookie(true)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    // Only web pages; tel:, intent:, market: and the like go nowhere.
                                    val scheme = request.url.scheme?.lowercase()
                                    return scheme != "http" && scheme != "https"
                                }
                                override fun onPageFinished(view: WebView, url: String) {
                                    status = view.title?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: (request(url))
                                    onLoaded()
                                }
                                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                                    // Never accept a bad certificate: it is exactly how a fake hotspot steals passwords.
                                    handler.cancel()
                                    status = t("portal.unsafe_certificate_at_page", "url" to hostOf(error.url))
                                }
                            }
                            loadUrl(portal.url)
                            web = this
                        }
                    },
                    onRelease = { it.stopLoading(); it.destroy(); web = null },
                )
            }
            OsText("> " + status, OsType.Small, Modifier.padding(horizontal = 6.dp), color = Os.Ash, lines = 2)
            OsHint(t("portal.wheel_scroll_swipe_from"), Modifier.padding(horizontal = 6.dp))
        }
    } }
}

private fun hostOf(url: String?): String = runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: "?"

private fun request(url: String): String = hostOf(url)
