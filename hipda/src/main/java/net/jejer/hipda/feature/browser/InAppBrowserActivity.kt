package net.jejer.hipda.feature.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import net.jejer.hipda.R
import net.jejer.hipda.feature.routing.ExternalLinkOpener
import net.jejer.hipda.ui.designsystem.applyHiEdgeToEdge
import net.jejer.hipda.ui.designsystem.isSystemNightModeActive

/**
 * 应用内浏览器：用于在应用内播放 YouTube 等无法直连解析的视频页面。
 * 带顶栏（返回 / 关闭）、加载进度与错误提示，避免页面未加载时只看到空白。
 */
class InAppBrowserActivity : ComponentActivity() {

    private var webView: WebView? = null
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var root: FrameLayout? = null

    @OptIn(ExperimentalMaterial3Api::class)
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyHiEdgeToEdge(darkTheme = isSystemNightModeActive())
        val url = intent.getStringExtra(EXTRA_URL)?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        if (url == null) {
            finish()
            return
        }
        var progress by mutableFloatStateOf(0f)
        var title by mutableStateOf(intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "YouTube" })
        var error by mutableStateOf<String?>(null)

        val web = WebView(this)
        webView = web
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            // 去掉 "; wv" 标记，让站点按普通移动浏览器提供播放页。
            userAgentString = userAgentString.replace("; wv", "")
        }
        web.setBackgroundColor(0xFF000000.toInt())
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                error = null
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, err: WebResourceError) {
                if (request.isForMainFrame) error = "${err.errorCode} ${err.description}"
            }

            override fun onPageFinished(view: WebView, url: String?) {
                progress = 1f
                view.title?.takeIf { it.isNotBlank() }?.let { title = it }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress = (newProgress / 100f).coerceIn(0f, 1f)
            }

            override fun onReceivedTitle(view: WebView, t: String?) {
                t?.takeIf { it.isNotBlank() }?.let { title = it }
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreenView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                fullscreenView = view
                fullscreenCallback = callback
                root?.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }

            override fun onHideCustomView() {
                hideFullscreen()
            }
        }

        val closeLabel = getString(R.string.thread_detail_video_close)
        val failedLabel = getString(R.string.thread_detail_video_page_failed)
        setContent {
            MaterialTheme {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    topBar = {
                        TopAppBar(
                            title = { Text(title, maxLines = 1) },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = closeLabel)
                                }
                            },
                        )
                    },
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding)) {
                        if (progress < 1f) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    FrameLayout(ctx).also { container ->
                                        root = container
                                        container.addView(
                                            web,
                                            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                                        )
                                    }
                                },
                            )
                            error?.let { message ->
                                Text(
                                    text = failedLabel + "\n" + message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        onBackPressedDispatcher.addCallback(this) {
            when {
                fullscreenView != null -> hideFullscreen()
                web.canGoBack() -> web.goBack()
                else -> finish()
            }
        }
        web.loadUrl(url)
    }

    private fun hideFullscreen() {
        fullscreenView?.let { root?.removeView(it) }
        fullscreenView = null
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
    }

    override fun onPause() {
        super.onPause()
        webView?.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
    }

    override fun onDestroy() {
        hideFullscreen()
        webView?.destroy()
        webView = null
        root = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_TITLE = "extra_title"

        fun start(context: Context, url: String, title: String) {
            context.startActivity(
                Intent(context, InAppBrowserActivity::class.java)
                    .putExtra(EXTRA_URL, url)
                    .putExtra(EXTRA_TITLE, title),
            )
        }
    }
}

/**
 * YouTube 链接改由应用内浏览器打开（播放页内视频），其它链接仍交给原打开器。
 */
class YouTubeInAppBrowserOpener(
    private val context: Context,
    private val delegate: ExternalLinkOpener,
) : ExternalLinkOpener {
    override fun open(rawUrl: String): Boolean {
        val safe = net.jejer.hipda.feature.common.SafeLinkPolicy.sanitizeHttpUrl(rawUrl)
        if (safe != null && net.jejer.hipda.feature.threaddetail.media.VideoLinkResolver.isYouTubeUrl(safe)) {
            runCatching { InAppBrowserActivity.start(context, safe, "YouTube") }
            return true
        }
        return delegate.open(rawUrl)
    }
}
