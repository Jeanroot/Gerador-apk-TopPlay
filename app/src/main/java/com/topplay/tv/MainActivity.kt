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
import android.webkit.JavascriptInterface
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
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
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
    private var fallbackAttempted: Boolean = false
    private val homeUrl = "https://topplay.brtvs.top/Android"

    inner class AndroidBridge {
        @JavascriptInterface
        fun playStream(url: String) {
            if (url.isBlank() || url.startsWith("blob:")) return
            runOnUiThread {
                fallbackAttempted = false
                playWithExoPlayer(url, useBrowserUa = false)
            }
        }
    }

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

        webView.addJavascriptInterface(AndroidBridge(), "AndroidPlayer")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectStreamHooks()
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url?.toString() ?: return super.shouldInterceptRequest(view, request)
                if (isStreamUrl(url)) {
                    runOnUiThread {
                        fallbackAttempted = false
                        playWithExoPlayer(url, useBrowserUa = false)
                    }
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
        if (cleanPath.contains("api.php") || cleanPath.contains("player_api.php")) return false
        val ignored = listOf(".js", ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico", ".json", ".html", ".php", ".woff", ".woff2", ".ttf", ".xml", ".txt")
        if (ignored.any { cleanPath.endsWith(it) }) return false

        if (cleanPath.endsWith(".m3u8") || cleanPath.endsWith(".mp4") || cleanPath.endsWith(".mkv") || cleanPath.endsWith(".flv")) {
            return true
        }
        if (cleanPath.endsWith(".ts") && !lastPlayedUrl.substringBefore("?").lowercase().endsWith(".m3u8")) {
            return true
        }
        val xtreamRegex = Regex(".*/(live|movie|series)/[^/]+/[^/]+/[0-9]+(\.[a-z0-9]+)?$", RegexOption.IGNORE_CASE)
        if (xtreamRegex.matches(cleanPath)) {
            return true
        }
        return false
    }

    private fun injectStreamHooks() {
        val js = """
            (function() {
                if (window.__topPlayHooksV5) return;
                window.__topPlayHooksV5 = true;

                // Remove borda nativa do Android para evitar foco duplo na TV
                var st = document.createElement('style');
                st.textContent = '*:focus, *:focus-visible { outline: none !important; -webkit-tap-highlight-color: transparent !important; }';
                document.head.appendChild(st);

                function isMediaStream(u) {
                    if (!u || typeof u !== 'string') return false;
                    var clean = u.split('?')[0].split('#')[0].toLowerCase();
                    if (clean.indexOf('api.php') !== -1 || clean.endsWith('.json') || clean.endsWith('.js') || clean.endsWith('.css') || clean.endsWith('.php')) return false;
                    if (clean.endsWith('.m3u8') || clean.endsWith('.mp4') || clean.endsWith('.mkv') || clean.endsWith('.ts')) return true;
                    if (/\/(live|movie|series)\/[^\/]+\/[^\/]+\/\d+/.test(clean)) return true;
                    return false;
                }

                var origOpen = XMLHttpRequest.prototype.open;
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__reqUrl = url;
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function() {
                    if (this.__reqUrl && isMediaStream(this.__reqUrl)) {
                        try {
                            var full = new URL(this.__reqUrl, window.location.href).href;
                            window.AndroidPlayer.playStream(full);
                            return;
                        } catch (e) {}
                    }
                    return origSend.apply(this, arguments);
                };

                var origFetch = window.fetch;
                window.fetch = function(input, init) {
                    var u = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                    if (isMediaStream(u)) {
                        try {
                            var full = new URL(u, window.location.href).href;
                            window.AndroidPlayer.playStream(full);
                            return Promise.resolve(new Response('', { status: 200 }));
                        } catch (e) {}
                    }
                    return origFetch.apply(this, arguments);
                };

                var desc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
                if (desc && desc.set) {
                    Object.defineProperty(HTMLMediaElement.prototype, 'src', {
                        set: function(val) {
                            if (val && typeof val === 'string' && !val.startsWith('blob:') && isMediaStream(val)) {
                                try {
                                    var full = new URL(val, window.location.href).href;
                                    window.AndroidPlayer.playStream(full);
                                    return;
                                } catch (e) {}
                            }
                            return desc.set.call(this, val);
                        },
                        get: desc.get
                    });
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    @OptIn(UnstableApi::class)
    private fun playWithExoPlayer(url: String, useBrowserUa: Boolean) {
        val now = System.currentTimeMillis()
        if (!useBrowserUa && url == lastPlayedUrl && (now - lastPlayedTime) < 3500) return
        lastPlayedUrl = url
        lastPlayedTime = now

        webView.evaluateJavascript(
            "document.querySelectorAll('video').forEach(function(v){ try{ v.pause(); v.removeAttribute('src'); v.load(); }catch(e){} });",
            null
        )

        releasePlayer()
        loadingSpinner.visibility = View.VISIBLE

        val userAgent = if (useBrowserUa) {
            webView.settings.userAgentString
        } else {
            "IPTVSmartersPlayer"
        }

        val dataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
            .setAllowCrossProtocolRedirects(true)

        val extractorsFactory = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2000, 25000, 1000, 2000)
            .build()

        val player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory))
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
                if (!fallbackAttempted) {
                    fallbackAttempted = true
                    playWithExoPlayer(url, useBrowserUa = true)
                } else {
                    loadingSpinner.visibility = View.GONE
                    Toast.makeText(
                        this@MainActivity,
                        "Não foi possível reproduzir (" + error.errorCodeName + ")",
                        Toast.LENGTH_LONG
                    ).show()
                }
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
        // 1º nível: Fecha o player nativo e volta para o conteúdo/episódios
        if (playerContainer.visibility == View.VISIBLE) {
            closeExoPlayer()
            return
        }
        // 2º nível: Fecha vídeo HTML5 em tela cheia se houver
        if (customView != null) {
            webView.webChromeClient?.onHideCustomView()
            return
        }

        // 3º nível: Verifica se está na tela inicial (.main-menu visível) ou dentro de uma tela de conteúdo
        val checkHomeJs = """
            (function() {
                var mainMenu = document.querySelector('.main-menu');
                var isHome = mainMenu && mainMenu.offsetParent !== null;
                if (isHome) return 'home';

                // Dispara o voltar interno do próprio Top Play (Escape / Backspace / botão voltar visível)
                document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', keyCode: 27, which: 27, bubbles: true }));
                document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Backspace', keyCode: 8, which: 8, bubbles: true }));
                var btn = document.querySelector('.config-voltar, [class*="voltar"], [class*="back"]');
                if (btn && btn.offsetParent !== null) {
                    btn.click();
                }
                return 'inside';
            })();
        """.trimIndent()

        webView.evaluateJavascript(checkHomeJs) { result ->
            if (result != null && result.contains("home")) {
                // 4º nível: Só sai do app ao apertar Voltar 2 vezes na tela inicial
                val now = System.currentTimeMillis()
                if (now - lastBackPressTime < 2000) {
                    finish()
                } else {
                    lastBackPressTime = now
                    Toast.makeText(this, "Pressione Voltar novamente para sair", Toast.LENGTH_SHORT).show()
                }
            }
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