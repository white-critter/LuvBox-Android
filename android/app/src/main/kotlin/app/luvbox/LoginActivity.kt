package app.luvbox

import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.os.bundleOf

/**
 * The person signs in to X themself in the app's own browser. This screen only
 * notices that a login exists and for which account, then hands it to the
 * engine to keep. The login value is never shown, logged or stored here.
 */
class LoginActivity : ComponentActivity() {
    private lateinit var web: WebView
    private lateinit var state: TextView
    private lateinit var connect: Button
    private val timer = Handler(Looper.getMainLooper())
    private var handle = ""

    /** The signed-in user the handle was read for; another user means another handle. */
    private var handleUser = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Back (button or gesture) goes back inside X's pages first.
        onBackPressedDispatcher.addCallback(this) { if (web.canGoBack()) web.goBack() else finish() }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        state = TextView(this).apply {
            text = WAITING
            setPadding(24, 16, 24, 16)
        }
        connect = Button(this).apply {
            text = "연결"
            isEnabled = false
            setOnClickListener { finishWithLogin() }
        }
        val close = Button(this).apply {
            text = "닫기"
            setOnClickListener { finish() }
        }
        bar.addView(state, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(connect, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        bar.addView(close, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) = refresh()
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = refresh()
        }
        root.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
        web.loadUrl(if (cookie("auth_token") == null) "https://x.com/i/flow/login" else "https://x.com/home")
    }

    private fun refresh() {
        timer.removeCallbacksAndMessages(null)
        if (isFinishing || isDestroyed) return
        val user = userId()
        if (cookie("auth_token") == null || user == null) {
            handle = ""
            connect.isEnabled = false
            state.text = WAITING
            return
        }
        if (user != handleUser) {
            // Another account signed in inside this screen: its name must be read again.
            handle = ""
            handleUser = user
            connect.isEnabled = false
        }
        state.text = if (handle.isEmpty()) "로그인을 확인하는 중입니다." else "로그인 확인됨 (@$handle). ‘연결’을 눌러 주세요."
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
                connect.isEnabled = true
                state.text = "로그인 확인됨 (@$handle). ‘연결’을 눌러 주세요."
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
        }
    }
}
