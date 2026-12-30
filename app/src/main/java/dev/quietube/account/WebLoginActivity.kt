package dev.quietube.account

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.*
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import dev.quietube.data.Outcome
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Not exported; no JS bridge, file access, cookie result extras or WebView debugging. */
@AndroidEntryPoint
class WebLoginActivity : ComponentActivity() {
    @Inject lateinit var sessions: EncryptedSessionStore
    @Inject lateinit var client: InnerTubeClient
    private var browser: WebView? = null
    private var capturing = false
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        WebView.setWebContentsDebuggingEnabled(false)
        val layout = FrameLayout(this).apply { setBackgroundColor(Color.rgb(16, 18, 21)) }
        ViewCompat.setOnApplyWindowInsetsListener(layout) { view, insets ->
            val padding = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            insets
        }
        setContentView(layout)
        lifecycleScope.launch {
            clearLoginData(this@WebLoginActivity)
            if (isFinishing) return@launch
            val web = WebView(this@WebLoginActivity)
            browser = web
            // Keep WebView's own user agent: Google refused sign-in on the owner's Pixel when this claimed to be desktop Chrome.
            web.settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true
                allowFileAccess = false; allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
            }
            CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(web, true) }
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    return !WebLoginUrls.allowed(request.url.scheme, request.url.host)
                }
                override fun onPageFinished(view: WebView, url: String) {
                    if (capturing || Uri.parse(url).host !in setOf("www.youtube.com", "m.youtube.com", "youtube.com")) return
                    val header = CookieManager.getInstance().getCookie("https://www.youtube.com") ?: return
                    val cookies = try { SessionCookies.fromHeader(header) } catch (_: Exception) { return }
                    val expectedRevision = sessions.status.value.revision
                    capturing = true
                    lifecycleScope.launch {
                        try {
                            when (val validation = client.validate(cookies)) {
                                is Outcome.Success -> {
                                    if (sessions.status.value.revision == expectedRevision) client.clear()
                                    if (!sessions.saveIfRevision(validation.value, expectedRevision)) {
                                        capturing = false; notify("The session changed. Go back and try again.")
                                        return@launch
                                    }
                                    browser?.stopLoading(); browser?.clearCache(true)
                                    clearLoginData(this@WebLoginActivity)
                                    setResult(Activity.RESULT_OK); finish()
                                }
                                is Outcome.Failure -> { capturing = false; notify("Could not verify the YouTube session yet. Finish signing in, or go back and try Device-code sign-in.") }
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { capturing = false; notify("Could not securely save this session. Go back and try again.") }
                    }
                }
            }
            layout.addView(web, FrameLayout.LayoutParams(-1, -1))
            web.loadUrl(WebLoginUrls.START)
        }
    }
    private fun notify(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    override fun onDestroy() {
        browser?.let { web ->
            web.stopLoading(); web.clearHistory(); web.clearCache(true)
            (web.parent as? ViewGroup)?.removeView(web); web.destroy()
        }
        CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
        WebStorage.getInstance().deleteAllData()
        super.onDestroy()
    }
}

internal suspend fun clearLoginData(context: Context) {
    WebStorage.getInstance().deleteAllData()
    WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
    suspendCancellableCoroutine { continuation ->
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            if (continuation.isActive) continuation.resume(Unit)
        }
    }
}

internal object WebLoginUrls {
    // Returns through YouTube's own sign-in handler, so YouTube sets its session cookies before the page is read.
    const val START = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Ddesktop%26next%3D%252F"
    // Google passes some regions through hosts such as accounts.google.co.uk.
    private val REGIONAL_ACCOUNTS = Regex("accounts\\.google\\.(com?\\.)?[a-z]{2}")
    fun allowed(scheme: String?, host: String?): Boolean = scheme == "https" && host != null &&
        (listOf("youtube.com", "google.com").any { host == it || host.endsWith(".$it") } || REGIONAL_ACCOUNTS.matches(host))
}
