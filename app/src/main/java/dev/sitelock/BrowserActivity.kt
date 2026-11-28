package dev.sitelock

import android.app.Activity
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.text.Html
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * Minimal browser that only navigates to allowlisted sites. Subresources (images,
 * CDNs, fonts) and iframes load from anywhere so pages render; only top-level
 * navigation is restricted. Non-web links (tel:, mailto:) go to other apps.
 */
class BrowserActivity : Activity() {

    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // target=_blank opens in this same view, where it is still filtered.
            setSupportMultipleWindows(false)
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                return !navigate(request.url)
            }

            // Backstop for navigations shouldOverrideUrlLoading doesn't see (e.g. form POSTs).
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                val uri = Uri.parse(url)
                if (isWeb(uri) && !Policy.isAllowed(this@BrowserActivity, uri.host)) {
                    view.stopLoading()
                    showBlocked(uri)
                }
            }
        }

        if (savedInstanceState != null) web.restoreState(savedInstanceState) else open(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Simple back handling is enough here")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun open(intent: Intent?) {
        val uri = intent?.data
        if (uri != null && isWeb(uri)) {
            if (Policy.isAllowed(this, uri.host)) web.loadUrl(uri.toString()) else showBlocked(uri)
        } else {
            showHome()
        }
    }

    /** Returns true if the WebView should load [uri] itself. */
    private fun navigate(uri: Uri): Boolean {
        if (uri.scheme == "sitelock") {
            if (uri.host == "pin") uri.lastPathSegment?.let(::pinShortcut) else showHome()
            return false
        }
        if (!isWeb(uri)) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            return false
        }
        if (Policy.isAllowed(this, uri.host)) return true
        showBlocked(uri)
        return false
    }

    private fun isWeb(uri: Uri) = uri.scheme == "http" || uri.scheme == "https"

    private fun showHome() {
        val links = Policy.sites(this).joinToString("") {
            val host = Policy.hostOf(it)
            val url = Html.escapeHtml(Policy.urlFor(this, host))
            val h = Html.escapeHtml(host)
            "<li><a href=\"$url\">$h</a> <a class=\"pin\" href=\"sitelock://pin/$h\">+ Home screen</a></li>"
        }.ifEmpty { "<li>No sites allowed yet.</li>" }
        showPage("Allowed sites", "<ul>$links</ul>")
    }

    private fun showBlocked(uri: Uri) {
        val host = Html.escapeHtml(uri.host ?: uri.toString())
        showPage("Not allowed", "<p><b>$host</b> isn't on the allowlist.</p><p><a href=\"sitelock://home\">Allowed sites</a></p>")
    }

    /** Asks the launcher to pin a home-screen shortcut that opens [host] in Sites. */
    private fun pinShortcut(host: String) {
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(Policy.urlFor(this, host)), this, BrowserActivity::class.java)
        val shortcut = ShortcutInfo.Builder(this, host)
            .setShortLabel(host.removePrefix("www.").substringBefore('.'))
            .setLongLabel(host)
            .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
            .setIntent(open)
            .build()
        getSystemService(ShortcutManager::class.java).requestPinShortcut(shortcut, null)
    }

    private fun showPage(title: String, body: String) {
        val html = """
            <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
              :root { color-scheme: light dark; }
              body { font: 18px/1.5 sans-serif; margin: 24px 16px; }
              li { margin: 12px 0; }
              .pin { margin-left: 12px; font-size: 14px; opacity: 0.7; }
            </style>
            <h2>$title</h2>$body
        """.trimIndent()
        web.loadDataWithBaseURL("sitelock://home", html, "text/html", "utf-8", null)
    }
}
