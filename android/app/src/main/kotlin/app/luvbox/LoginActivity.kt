package app.luvbox

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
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

    private var status by mutableStateOf(WAITING)
    private var canConnect by mutableStateOf(false)

    /** How much of the page has arrived, of 100. */
    private var arrived by mutableIntStateOf(0)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(AndroidColor.TRANSPARENT), SystemBarStyle.dark(AndroidColor.TRANSPARENT))
        super.onCreate(savedInstanceState)
        // Back (button or gesture) goes back inside X's pages first.
        onBackPressedDispatcher.addCallback(this) { if (web.canGoBack()) web.goBack() else finish() }

        web = WebView(this)
        // A page is told the height of its window only when the view holding it is given one:
        // left to size itself, X's login page takes the screen to be 0 high and draws nothing.
        web.layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        // Dark until X's page has drawn, like the screen around it.
        web.setBackgroundColor(Luv.window.toArgb())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) = refresh()
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = refresh()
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
                            Text("X 로그인", style = Luv.section)
                            Text(status, style = Luv.small, color = if (canConnect) Luv.accentText else Luv.textMuted)
                        }
                        LuvButton("닫기", { finish() }, tone = Tone.Ghost, compact = true)
                        LuvButton("연결", { finishWithLogin() }, tone = Tone.Primary, enabled = canConnect, compact = true)
                    }
                    if (arrived in 0..99) {
                        LuvProgress(arrived / 100f, Modifier.height(2.dp))
                    } else {
                        Box(Modifier.fillMaxWidth().height(2.dp).background(Luv.line))
                    }
                    AndroidView(factory = { web }, modifier = Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
        web.loadUrl(if (cookie("auth_token") == null) "https://x.com/i/flow/login" else "https://x.com/home")
    }

    private fun refresh() {
        timer.removeCallbacksAndMessages(null)
        if (isFinishing || isDestroyed) return
        val user = userId()
        if (cookie("auth_token") == null || user == null) {
            handle = ""
            canConnect = false
            status = WAITING
            return
        }
        if (user != handleUser) {
            // Another account signed in inside this screen: its name must be read again.
            handle = ""
            handleUser = user
            canConnect = false
        }
        status = if (handle.isEmpty()) "로그인을 확인하는 중입니다." else "로그인 확인됨 (@$handle). ‘연결’을 눌러 주세요."
        // Only X's own page is asked; a page reached through a link could claim any name.
        val page = android.net.Uri.parse(web.url ?: "")
        if (page.scheme != "https" || page.host != "x.com") {
            if (handle.isEmpty()) timer.postDelayed({ refresh() }, 1000)
            return
        }
        // The page itself knows which account is signed in.
        web.evaluateJavascript(FIND_HANDLE) { value ->
            val found = value.trim('"').trim('/')
            if (userId() != user) {
                refresh()
            } else if (found.matches(Regex("[A-Za-z0-9_]{1,15}"))) {
                handle = found
                canConnect = true
                status = "로그인 확인됨 (@$handle). ‘연결’을 눌러 주세요."
            } else if (handle.isEmpty()) {
                // The page fills in after it reports "finished"; look again shortly.
                timer.postDelayed({ refresh() }, 1000)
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
        web.destroy()
        super.onDestroy()
    }

    companion object {
        private const val WAITING = "X에 로그인해 주세요."
        private const val FIND_HANDLE =
            "(function(){try{" +
                "var a=document.querySelector('a[data-testid=\"AppTabBar_Profile_Link\"]');" +
                "if(a)return a.getAttribute('href');" +
                "var s=window.__INITIAL_STATE__;var id=s&&s.session&&s.session.user_id;" +
                "var u=id&&s.entities&&s.entities.users&&s.entities.users.entities[id];" +
                "return u&&u.screen_name?'/'+u.screen_name:'';" +
                "}catch(e){return '';}})()"

        /** Forget the browser's copy once the engine keeps the login in protected form. */
        fun forgetBrowserLogin() {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            // What X's pages kept for themselves goes with it.
            WebStorage.getInstance().deleteAllData()
        }
    }
}
