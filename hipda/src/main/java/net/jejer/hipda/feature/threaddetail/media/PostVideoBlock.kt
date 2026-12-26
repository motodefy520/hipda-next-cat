package net.jejer.hipda.feature.threaddetail.media

import android.annotation.SuppressLint
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import net.jejer.hipda.R
import net.jejer.hipda.ui.designsystem.HiShapeTokens
import net.jejer.hipda.ui.designsystem.state.HiLoadingSpinner

private val ALLOWED_VIDEO_HOSTS: Map<VideoPlatform, List<String>> = mapOf(
    VideoPlatform.BILIBILI to listOf("bilibili.com", "b23.tv", "bilivideo.com", "hdslb.com"),
    VideoPlatform.YOUTUBE to listOf("youtube.com", "youtu.be", "youtube-nocookie.com", "googlevideo.com", "ytimg.com"),
    VideoPlatform.YOUKU to listOf("youku.com", "ykimg.com"),
    VideoPlatform.TENCENT to listOf("qq.com", "gtimg.com"),
    VideoPlatform.VIMEO to listOf("vimeo.com", "vimeocdn.com"),
    VideoPlatform.DAILYMOTION to listOf("dailymotion.com", "dmcdn.net", "dai.ly"),
    VideoPlatform.ACFUN to listOf("acfun.cn", "acimg.cn"),
    VideoPlatform.XIGUA to listOf("ixigua.com", "byteimg.com", "bytedance.com"),
)

/** Inline video player rendered directly inside post content using an embedded WebView. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PostVideoBlock(
    video: VideoEmbed,
    onOpenExternal: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var loading by remember(video.embedUrl) { mutableStateOf(true) }
    var failed by remember(video.embedUrl) { mutableStateOf(false) }
    val webViewRef = remember(video.embedUrl) { mutableStateOf<WebView?>(null) }
    val playerDescription = stringResource(R.string.thread_detail_video_player_desc, video.platform.displayName)
    val errorText = stringResource(R.string.thread_detail_video_load_failed)
    val allowedHosts = remember(video.platform) { ALLOWED_VIDEO_HOSTS[video.platform].orEmpty() }

    DisposableEffect(lifecycleOwner, video.embedUrl) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> webViewRef.value?.onPause()
                Lifecycle.Event.ON_RESUME -> webViewRef.value?.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            webViewRef.value?.let { webView ->
                runCatching {
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.destroy()
                }
            }
            webViewRef.value = null
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth().aspectRatio(16f / 9f).semantics { contentDescription = playerDescription },
        shape = HiShapeTokens.Medium,
        color = Color.Black,
    ) {
        Box(Modifier.fillMaxSize()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                        overScrollMode = View.OVER_SCROLL_NEVER
                        isFocusable = true
                        isFocusableInTouchMode = true
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            mediaPlaybackRequiresUserGesture = true
                            loadWithOverviewMode = true
                            useWideViewPort = true
                            builtInZoomControls = false
                            displayZoomControls = false
                            setSupportZoom(false)
                            allowFileAccess = false
                            allowContentAccess = false
                            javaScriptCanOpenWindowsAutomatically = false
                            setSupportMultipleWindows(false)
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                if (request == null) return true
                                if (!request.isForMainFrame) return false
                                val targetHost = request.url.host?.lowercase().orEmpty()
                                val allowed = allowedHosts.any { domain ->
                                    targetHost == domain || targetHost.endsWith(".$domain")
                                }
                                return !allowed
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                loading = false
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?,
                            ) {
                                if (request?.isForMainFrame == true) {
                                    loading = false
                                    failed = true
                                }
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?,
                            ): Boolean {
                                loading = false
                                failed = true
                                return true
                            }
                        }
                        webChromeClient = WebChromeClient()
                        webViewRef.value = this
                        loadUrl(video.embedUrl)
                    }
                },
            )
            if (loading && !failed) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    HiLoadingSpinner(modifier = Modifier.size(28.dp), strokeWidth = 2.dp, color = Color.White)
                }
            }
            if (failed) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.72f))
                        .clickable(role = Role.Button) { onOpenExternal(video.originalUrl) }
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}
