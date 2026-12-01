package com.topplay.tv

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import java.io.ByteArrayInputStream

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private lateinit var playerContainer: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var loadingSpinner: ProgressBar
    private var exoPlayer: ExoPlayer? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var rootContainer: FrameLayout

    private var lastPlayedUrl: String = ""
    private var lastPlayedTime: Long = 0L
    private var lastBackPressTime: Long = 0L
    private val homeUrl = "https://topplay.brtvs.top/Android"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUI()

        rootContainer = FrameLayout(this)
        rootContainer.setBackgroundColor(Color.BLACK)

        webView = WebView(this)
        webView.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        playerContainer = FrameLayout(this)
        playerContainer.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        playerContainer.setBackgroundColor(Color.BLACK)
        playerContainer.visibility = View.GONE

        playerView = PlayerView(this)
        playerView.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        playerView.useController = true
        playerView.keepScreenOn = true

        loadingSpinner = ProgressBar(this)
        val spinnerParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        spinnerParams.gravity = Gravity.CENTER
        loadingSpinner.layoutParams = spinnerParams
        loadingSpinner.visibility = View.GONE

        playerContainer.addView(playerView)
        playerContainer.addView(loadingSpinner)

        rootContainer.addView(webView)
        rootContainer.addView(playerContainer)
        setContentView(rootContainer)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        // Remove "Mobile" para o site abrir no modo TV/Desktop com suporte a temporadas, episódios e controle remoto
        settings.userAgentString = settings.userAgentString.replace("Mobile", "")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectTvNavigationHelper()
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url?.toString() ?: return super.shouldInterceptRequest(view, request)
                if (isStreamUrl(url)) {
                    val headers = request.requestHeaders ?: emptyMap()
                    runOnUiThread {
                        playWithExoPlayer(url, headers)
                    }
                    // Bloqueia a conexão duplicada no WebView para liberar a conexão única do canal ao vivo para o ExoPlayer
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) { callback?.onCustomViewHidden(); return }
                customView = view
                customViewCallback = callback
                webView.visibility = View.GONE
                rootContainer.addView(customView)
                hideSystemUI()
            }
            override fun onHideCustomView() {
                customView?.let { rootContainer.removeView(it); customView = null }
                customViewCallback?.onCustomViewHidden()
                webView.visibility = View.VISIBLE
                hideSystemUI()
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleSmartBack()
            }
        })

        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.requestFocus()
        webView.loadUrl(homeUrl)
    }

    private fun isStreamUrl(url: String): Boolean {
        val cleanPath = url.substringBefore("?").substringBefore("#").lowercase()
        val ignored = listOf(".js", ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico", ".json", ".html", ".php", ".woff", ".woff2", ".ttf", ".xml", ".txt")
        if (ignored.any { cleanPath.endsWith(it) }) return false

        if (cleanPath.endsWith(".m3u8") || cleanPath.endsWith(".mp4") || cleanPath.endsWith(".mkv") || cleanPath.endsWith(".flv")) {
            return true
        }
        // Canais ao vivo em MPEG-TS (.ts direto ou rota /live/ sem extensão)
        if (cleanPath.endsWith(".ts") && !lastPlayedUrl.substringBefore("?").lowercase().endsWith(".m3u8")) {
            return true
        }
        if (cleanPath.contains("/live/") && cleanPath.substringAfterLast("/").all { it.isDigit() } && cleanPath.substringAfterLast("/").isNotEmpty()) {
            return true
        }
        return false
    }

    private fun injectTvNavigationHelper() {
        val js = """
            (function() {
                if (window.__tvNavInjected) return;
                window.__tvNavInjected = true;
                function makeFocusable() {
                    var selectors = 'button, a, select, [role="button"], [onclick], .season, .episode, [class*="season"], [class*="temporada"], [class*="episode"], [class*="episodio"], [class*="card"], [class*="item"]';
                    document.querySelectorAll(selectors).forEach(function(el) {
                        if (!el.hasAttribute('tabindex')) {
                            el.setAttribute('tabindex', '0');
                        }
                    });
                }
                makeFocusable();
                var observer = new MutationObserver(makeFocusable);
                observer.observe(document.body, { childList: true, subtree: true });

                document.addEventListener('keydown', function(e) {
                    if (e.key === 'Enter' || e.keyCode === 13 || e.keyCode === 23) {
                        var active = document.activeElement;
                        if (active && active !== document.body && active.tagName !== 'INPUT' && active.tagName !== 'SELECT') {
                            active.click();
                        }
                    }
                }, true);
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    @OptIn(UnstableApi::class)
    private fun playWithExoPlayer(url: String, headers: Map<String, String>) {
        val now = System.currentTimeMillis()
        if (url == lastPlayedUrl && (now - lastPlayedTime) < 3500) return
        lastPlayedUrl = url
        lastPlayedTime = now

        webView.evaluateJavascript(
            "document.querySelectorAll('video').forEach(function(v){ try{ v.pause(); v.removeAttribute('src'); v.load(); }catch(e){} });",
            null
        )

        releasePlayer()
        loadingSpinner.visibility = View.VISIBLE

        val reqHeaders = HashMap<String, String>()
        headers["Referer"]?.let { reqHeaders["Referer"] = it }
        headers["Origin"]?.let { reqHeaders["Origin"] = it }
        val cookie = CookieManager.getInstance().getCookie(url)
        if (!cookie.isNullOrEmpty()) {
            reqHeaders["Cookie"] = cookie
        }
        val userAgent = headers["User-Agent"] ?: webView.settings.userAgentString

        val dataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(reqHeaders)

        // Buffer rápido para canais ao vivo abrirem instantaneamente
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2500, 20000, 1000, 2000)
            .build()

        val player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> loadingSpinner.visibility = View.VISIBLE
                    Player.STATE_READY -> loadingSpinner.visibility = View.GONE
                    Player.STATE_ENDED -> closeExoPlayer()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                loadingSpinner.visibility = View.GONE
                Toast.makeText(this@MainActivity, "Reconectando stream...", Toast.LENGTH_SHORT).show()
                player.prepare()
                player.playWhenReady = true
            }
        })

        exoPlayer = player
        playerView.player = player
        playerContainer.visibility = View.VISIBLE
        playerView.requestFocus()

        val mediaItem = MediaItem.fromUri(Uri.parse(url))
        player.setMediaItem(mediaItem)
        player.prepare()
        player.playWhenReady = true
        hideSystemUI()
    }

    private fun closeExoPlayer() {
        releasePlayer()
        lastPlayedUrl = ""
        playerContainer.visibility = View.GONE
        loadingSpinner.visibility = View.GONE
        webView.requestFocus()
        hideSystemUI()
    }

    private fun releasePlayer() {
        exoPlayer?.release()
        exoPlayer = null
        playerView.player = null
    }

    private fun handleSmartBack() {
        // 1º nível: Se o vídeo nativo está aberto, fecha o player e volta para o conteúdo/episódios
        if (playerContainer.visibility == View.VISIBLE) {
            closeExoPlayer()
            return
        }
        // 2º nível: Se o vídeo HTML5 fullscreen está aberto, sai da tela cheia
        if (customView != null) {
            webView.webChromeClient?.onHideCustomView()
            return
        }
        // 3º nível: Navega de volta dentro do app (Conteúdo/Episódios -> Tela Inicial)
        if (webView.canGoBack()) {
            webView.goBack()
            return
        }

        // Verifica se há modal/tela de conteúdo aberta dentro do SPA e dispara voltar interno antes de sair
        val backInAppJs = """
            (function() {
                var backBtn = document.querySelector('[class*="back"], [class*="voltar"], [aria-label*="Back"], [aria-label*="Voltar"], .btn-back');
                if (backBtn && backBtn.offsetParent !== null) {
                    backBtn.click();
                    return 'clicked';
                }
                document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', keyCode: 27, bubbles: true }));
                return 'esc';
            })();
        """.trimIndent()
        webView.evaluateJavascript(backInAppJs, null)

        // 4º nível: Exige 2 cliques em Voltar na tela inicial para encerrar o aplicativo
        val now = System.currentTimeMillis()
        if (now - lastBackPressTime < 2000) {
            finish()
        } else {
            lastBackPressTime = now
            Toast.makeText(this, "Pressione Voltar novamente para sair", Toast.LENGTH_SHORT).show()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            handleSmartBack()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun hideSystemUI() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        )
    }

    override fun onPause() {
        super.onPause()
        exoPlayer?.pause()
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }
}