package app.luvbox

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.os.bundleOf

/**
 * The person signs in to X themself in the app's own browser. This screen only
 * notices that a login exists and for which account, then hands it to the
 * engine to keep. The login value is never shown, logged or stored here.
 */
class LoginActivity : ComponentActivity() {
    private lateinit var web: WebView
    private val timer = Handler(Looper.getMainLooper())
    private var handle = ""

    /** The signed-in user the handle was read for; another user means another handle. */
    private var handleUser = ""

    /** Looks at X's page that found no name for [handleUser], and whether its page was already opened anew. */
    private var misses = 0
    private var reloaded = false

    /** The page width X's page is given here; null where its own fits the screen. */
    private var viewport: String? = null

    private var status by mutableStateOf(WAITING)
    private var canConnect by mutableStateOf(false)

    /** How much of the page has arrived, of 100. */
    private var arrived by mutableIntStateOf(0)

    /** X's page did not arrive (no internet, say); the screen says so in its own words. */
    private var failed by mutableStateOf(false)

    /** The page being loaded now has failed; a load that ends without this clears [failed]. */
    private var loadFailed = false

    /** ‘다시 시도’ was pressed and its page is still on the way; a second press would cut the first short. */
    private var retrying by mutableStateOf(false)

    /** X's page has drawn something; until then the screen says it is on its way. */
    private var pageShown by mutableStateOf(false)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(AndroidColor.TRANSPARENT), SystemBarStyle.dark(AndroidColor.TRANSPARENT))
        super.onCreate(savedInstanceState)
        web = try {
            WebView(this)
        } catch (error: RuntimeException) {
            // The phone's part for showing web pages is missing or being updated right now.
            Log.w("LuvBoxLogin", "no web view", error)
            Toast.makeText(this, UNAVAILABLE, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        // Back (button or gesture) goes back inside X's pages first.
        onBackPressedDispatcher.addCallback(this) { if (web.canGoBack()) web.goBack() else finish() }

        // A page is told the height of its window only when the view holding it is given one:
        // left to size itself, X's login page takes the screen to be 0 high and draws nothing.
        web.layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        // Dark until X's page has drawn, like the screen around it.
        web.setBackgroundColor(Luv.window.toArgb())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // A page's own width setting counts, so X's page can be given a wider one on a narrow
        // phone (see [fitPage]); a page without one is shown whole.
        web.settings.useWideViewPort = true
        web.settings.loadWithOverviewMode = true
        web.addOnLayoutChangeListener { view, left, _, right, _, _, _, _, _ ->
            // Also after the phone was turned or its display size changed.
            val next = LoginRules.viewport((right - left) / view.resources.displayMetrics.density)
            if (next != viewport) {
                viewport = next
                fitPage(restore = next == null)
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            // A link to an address only another app can open leads nowhere here; it is left
            // alone rather than shown as a page that did not arrive.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame && request.url.scheme?.lowercase() !in WEB_SCHEMES

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                loadFailed = false
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                pageShown = true
                fitPage()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                // Only the page itself; a picture or a script of it that failed does not count.
                if (!request.isForMainFrame) return
                loadFailed = true
                failed = true
                retrying = false
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!loadFailed) failed = false
                pageShown = true
                retrying = false
                fitPage()
                refresh()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // The phone took the page's process away (memory ran short, or its web part was updated
                // just now). Left unanswered it would take the whole app along.
                Log.w("LuvBoxLogin", "the page's process is gone, crashed: ${detail.didCrash()}")
                Toast.makeText(this@LoginActivity, UNAVAILABLE, Toast.LENGTH_LONG).show()
                finish()
                return true
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                fitPage()
                refresh()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                arrived = newProgress
            }
        }

        setContent {
            LuvTheme {
                // The bars at the screen's edges and the keyboard stay clear of X's page.
                Column(Modifier.fillMaxSize().background(Luv.window).safeDrawingPadding()) {
                    Row(
                        Modifier.fillMaxWidth().background(Luv.windowTop).padding(start = Luv.pageMargin, end = Luv.gapSmall),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f).padding(vertical = Luv.gapSmall)) {
                            LuvHeading("X 로그인")
                            // Read out when it changes: it is what says the login was noticed.
                            Text(
                                if (failed) FAILED else status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = Luv.small, color = if (canConnect) Luv.accentText else Luv.textMuted
                            )
                        }
                        LuvButton("닫기", { finish() }, tone = Tone.Ghost, compact = true)
                        LuvButton("연결", { finishWithLogin() }, tone = Tone.Primary, enabled = canConnect, compact = true)
                    }
                    if (arrived in 0..99) {
                        LuvProgress(arrived / 100f, Modifier.height(2.dp))
                    } else {
                        Box(Modifier.fillMaxWidth().height(2.dp).background(Luv.line))
                    }
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        AndroidView(
                            factory = { web }, modifier = Modifier.fillMaxSize(),
                            // The browser's own error page stays out of sight and out of a screen reader's way.
                            update = { it.visibility = if (failed) View.INVISIBLE else View.VISIBLE }
                        )
                        if (!pageShown && !failed) {
                            // Covers the empty page until X's own has drawn: opening it can take a while.
                            Column(
                                Modifier.fillMaxSize().background(Luv.window).padding(horizontal = Luv.pageMargin * 2),
                                verticalArrangement = Arrangement.spacedBy(Luv.gap, Alignment.CenterVertically),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    "X 로그인 화면을 여는 중입니다.",
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    color = Luv.textMuted, textAlign = TextAlign.Center
                                )
                                LuvProgress(null, Modifier.widthIn(max = 200.dp))
                            }
                        }
                        if (failed) {
                            Column(
                                Modifier.fillMaxSize().padding(horizontal = Luv.pageMargin * 2),
                                verticalArrangement = Arrangement.spacedBy(Luv.gap, Alignment.CenterVertically),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    "인터넷 연결을 확인한 뒤 ‘다시 시도’를 눌러 주세요.",
                                    color = Luv.textMuted, textAlign = TextAlign.Center
                                )
                                LuvButton(
                                    "다시 시도", { retrying = true; web.loadUrl(start()) },
                                    tone = Tone.Primary, enabled = !retrying
                                )
                            }
                        }
                    }
                }
            }
        }
        // A login left in the browser by a logout that could not take it goes first; X's login
        // then opens whatever the browser still answers while it is being forgotten.
        web.loadUrl(if (forgetLeftLogin(this)) LOGIN else start())
    }

    /** Where this screen begins: X's login, or its home when the browser is already logged in. */
    private fun start(): String = if (cookie("auth_token") == null) LOGIN else HOME

    /**
     * On a phone narrower than X's page needs, X's page is laid out wider and shrunk to fit:
     * otherwise the boxes for a sign-in code run off the right edge. X's own pages only.
     */
    private fun fitPage(restore: Boolean = false) {
        // A screen that became wide enough gives the page its own width back, once.
        if (viewport == null && !restore) return
        if (!onXsOwnPage()) return
        web.evaluateJavascript(LoginRules.viewportScript(viewport), null)
    }

    /** Whether the page shown is X's own; a page reached through a link could claim anything. */
    private fun onXsOwnPage(): Boolean {
        val page = android.net.Uri.parse(web.url ?: "")
        return page.scheme == "https" && page.host == "x.com"
    }

    private fun refresh() {
        timer.removeCallbacksAndMessages(null)
        if (isFinishing || isDestroyed) return
        val user = userId()
        if (cookie("auth_token") == null || user == null) {
            handle = ""
            // Signed out: the same account signing in again here is looked for afresh (and may be reloaded).
            handleUser = ""
            canConnect = false
            status = WAITING
            return
        }
        if (user != handleUser) {
            // Another account signed in inside this screen: its name must be read again.
            handle = ""
            handleUser = user
            canConnect = false
            misses = 0
            reloaded = false
        }
        status = if (handle.isEmpty()) "로그인을 확인하는 중입니다." else "로그인 확인됨 (@$handle). ‘연결’을 눌러 주세요."
        // Only X's own page is asked; a page reached through a link could claim any name.
        if (!onXsOwnPage()) {
            if (handle.isEmpty()) timer.postDelayed({ refresh() }, 1000)
            return
        }
        // The page itself knows which account is signed in.
        web.evaluateJavascript(FIND_HANDLE) { value ->
            val found = LoginRules.handle(value)
            if (isFinishing || isDestroyed) {
                return@evaluateJavascript
            } else if (userId() != user) {
                refresh()
            } else if (found != null) {
                handle = found
                canConnect = true
                status = "로그인 확인됨 (@$handle). ‘연결’을 눌러 주세요."
            } else if (handle.isEmpty()) {
                misses++
                if (LoginRules.reload(misses, reloaded)) {
                    // The login was finished inside the page, which still knows only the time before it
                    // (and a phone's X page has no link to the account): a page opened now names it.
                    reloaded = true
                    web.loadUrl(HOME)
                } else {
                    // The page fills in after it reports "finished"; look again shortly.
                    timer.postDelayed({ refresh() }, 1000)
                }
            }
        }
    }

    private fun finishWithLogin() {
        val token = cookie("auth_token")
        val user = userId()
        if (token == null || user == null || handle.isEmpty() || user != handleUser) {
            refresh()
            return
        }
        // The main screen hands this to the engine; it stays inside the app.
        setResult(
            RESULT_OK,
            android.content.Intent().putExtras(
                bundleOf(
                    EngineService.EXTRA_TOKEN to token,
                    EngineService.EXTRA_USER_ID to user,
                    EngineService.EXTRA_HANDLE to handle,
                )
            )
        )
        finish()
    }

    private fun userId(): String? =
        cookie("twid")?.let { Regex("u(?:%3D|=)([1-9][0-9]{0,31})").find(it)?.groupValues?.get(1) }

    private fun cookie(name: String): String? =
        CookieManager.getInstance().getCookie("https://x.com")
            ?.split(";")
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("$name=") }
            ?.substringAfter("=")
            ?.takeIf { it.isNotEmpty() }

    override fun onDestroy() {
        timer.removeCallbacksAndMessages(null)
        // Not there when the phone could not make one (see onCreate).
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    companion object {
        private const val WAITING = "X에 로그인해 주세요."
        private const val FAILED = "X 화면을 열지 못했습니다."
        private const val UNAVAILABLE = "지금은 X 로그인 화면을 열 수 없습니다. 잠시 뒤 다시 해 주세요."
        private const val HOME = "https://x.com/home"
        private const val LOGIN = "https://x.com/i/flow/login"

        /** What a page is opened with here; any other kind of address belongs to another app. */
        private val WEB_SCHEMES = setOf("http", "https", "about")
        private const val FIND_HANDLE =
            "(function(){try{" +
                "var a=document.querySelector('a[data-testid=\"AppTabBar_Profile_Link\"]');" +
                "if(a)return a.getAttribute('href');" +
                "var s=window.__INITIAL_STATE__;var id=s&&s.session&&s.session.user_id;" +
                "var u=id&&s.entities&&s.entities.users&&s.entities.users.entities[id];" +
                "return u&&u.screen_name?'/'+u.screen_name:'';" +
                "}catch(e){return '';}})()"

        private const val STATE = "login_screen"
        private const val FORGET_LATER = "forget_browser_login"

        /**
         * Forget the browser's copy once the engine keeps the login in protected form, or after a
         * logout. With the phone's part for web pages missing or being updated it cannot be done
         * now: the next login screen does it before X's page opens.
         */
        fun forgetBrowserLogin(context: Context) {
            val state = context.getSharedPreferences(STATE, Context.MODE_PRIVATE)
            try {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                // What X's pages kept for themselves goes with it.
                WebStorage.getInstance().deleteAllData()
                state.edit().remove(FORGET_LATER).apply()
            } catch (error: RuntimeException) {
                Log.w("LuvBoxLogin", "browser login kept until the next login screen", error)
                state.edit().putBoolean(FORGET_LATER, true).apply()
            }
        }

        /** A login a logout could not take from the browser goes now; true when it did. */
        private fun forgetLeftLogin(context: Context): Boolean {
            if (!context.getSharedPreferences(STATE, Context.MODE_PRIVATE).getBoolean(FORGET_LATER, false)) return false
            forgetBrowserLogin(context)
            return true
        }
    }
}
