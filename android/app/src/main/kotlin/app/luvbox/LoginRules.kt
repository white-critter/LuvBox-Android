package app.luvbox

import java.math.BigDecimal
import java.math.RoundingMode

/** What the X login screen decides from what X's page tells it. Pure, so it can be tested off the phone. */
object LoginRules {
    /**
     * Looks at a signed-in X page that found no account name before the page is opened anew.
     * A login finished inside X's page changes the page without loading it again, and what the
     * page knows of the signed-in account comes only with a page loaded after the login.
     */
    const val LOOKS_BEFORE_RELOAD = 3

    /**
     * The narrowest page X's login is laid out on. X's six boxes for a sign-in code need
     * about 384 of page width; on a narrower phone the sixth ran off the right edge.
     */
    const val MIN_PAGE_WIDTH = 400

    /** The account name in what the page's script returned ("/name" as a JSON string), or null. */
    fun handle(scriptResult: String?): String? =
        scriptResult?.let { Regex("^\"/([A-Za-z0-9_]{1,15})\"$").find(it)?.groupValues?.get(1) }

    /** Whether to open X's home page anew now: once per account, after a few looks found no name. */
    fun reload(misses: Int, reloaded: Boolean): Boolean = !reloaded && misses >= LOOKS_BEFORE_RELOAD

    /**
     * The page width X's page is given on a screen ``widthDp`` wide: [MIN_PAGE_WIDTH], shrunk to
     * fit, on a narrower screen; null where X's own page fits as it is.
     */
    fun viewport(widthDp: Float): String? {
        if (widthDp <= 0f || widthDp >= MIN_PAGE_WIDTH) return null
        val scale = BigDecimal(widthDp.toDouble() / MIN_PAGE_WIDTH).setScale(4, RoundingMode.HALF_UP)
            .stripTrailingZeros().toPlainString()
        return "width=$MIN_PAGE_WIDTH, initial-scale=$scale, minimum-scale=$scale, maximum-scale=$scale, user-scalable=no"
    }

    /**
     * A script that gives X's page the width ``content`` names and puts it back if the page
     * changes it; with null, the page gets its own width setting back and is left alone.
     * X's page has more than one width setting and the browser follows the one changed last,
     * so every one of them is set (and given back), in page order.
     */
    fun viewportScript(content: String?): String =
        "(function(c){" +
            "window.__luvboxViewport=c;" +
            "function metas(){return Array.prototype.slice.call(document.querySelectorAll('meta[name=\"viewport\"]'));}" +
            "if(!c){metas().forEach(function(m){if(m.__luvboxOwn!==undefined)" +
            "m.setAttribute('content',m.__luvboxOwn===null?'width=device-width, initial-scale=1':m.__luvboxOwn);});return;}" +
            "function keep(){" +
            "var want=window.__luvboxViewport;if(!want)return;" +
            "var all=metas();" +
            "if(!all.length){if(!document.head)return;var n=document.createElement('meta');n.name='viewport';" +
            "n.__luvboxOwn=null;document.head.appendChild(n);all=[n];}" +
            "all.forEach(function(m){if(m.__luvboxOwn===undefined)m.__luvboxOwn=m.getAttribute('content');" +
            "if(m.getAttribute('content')!==want)m.setAttribute('content',want);});" +
            "}" +
            "keep();" +
            "if(!window.__luvboxKeeper&&document.head){" +
            "window.__luvboxKeeper=new MutationObserver(keep);" +
            "window.__luvboxKeeper.observe(document.head,{childList:true,subtree:true,attributes:true,attributeFilter:['content','name']});" +
            "}" +
            "})('${content ?: ""}')"
}
