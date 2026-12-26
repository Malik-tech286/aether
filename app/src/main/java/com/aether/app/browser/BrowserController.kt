package com.aether.app.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.JsResult
import android.webkit.JsPromptResult
import androidx.webkit.WebViewAssetLoader
import com.aether.app.core.LocalPortProbe
import com.aether.app.data.ImageStore
import com.aether.app.data.StoredImage
import com.aether.app.workspace.WorkspaceFs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

@Serializable
data class BrowserConsoleLog(
    val level: String,
    val message: String,
    val source: String,
    val line: Int,
    val url: String = "",
    val timestamp: Long = System.currentTimeMillis(),
)

@Serializable
data class BrowserElement(
    val id: Int,
    val tag: String,
    val type: String? = null,
    val name: String? = null,
    val text: String? = null,
    val placeholder: String? = null,
    val ariaLabel: String? = null,
    val role: String? = null,
    val href: String? = null,
    val isVisible: Boolean = true,
    val isClickable: Boolean = true,
    val inViewport: Boolean = true,
    val disabled: Boolean = false,
)

@Serializable
data class BrowserState(
    val url: String,
    val title: String,
    val interactiveElements: List<BrowserElement> = emptyList(),
    val textSummary: String = "",
    val error: String? = null,
    val consoleErrorCount: Int = 0,
    val scrollY: Int = 0,
    val notices: List<String> = emptyList(),
    val visibility: String = "unknown",
    val hasFocus: Boolean = false,
    val documentVisibility: String = "unknown",
)

/**
 * One agent browser action, newest-last. Rendered as a live trail in the
 * WebPreviewSheet while the agent drives the page.
 */
@Serializable
data class BrowserActionTrack(
    val action: String,
    val detail: String,
    val ok: Boolean = true,
    val timestamp: Long = System.currentTimeMillis(),
)

/** Outcome of a sandboxed [BrowserController.evalUser] call. */
data class BrowserEvalOutcome(
    val ok: Boolean,
    val value: String?,
    val error: String?,
    val notices: List<String> = emptyList(),
)

/** Keep headless and visible browser automation consistent without hiding page dialogs. */
open class AgentWebChromeClient(private val controller: BrowserController?) : WebChromeClient() {
    override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
        controller?.reportBrowserNotice("JavaScript alert dismissed: ${message.orEmpty()}")
        result.confirm()
        return true
    }
    override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
        controller?.reportBrowserNotice("JavaScript confirm cancelled (false): ${message.orEmpty()}")
        result.cancel()
        return true
    }
    override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean {
        controller?.reportBrowserNotice("JavaScript prompt cancelled (null): ${message.orEmpty()}")
        result.cancel()
        return true
    }
    override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
        controller?.reportBrowserNotice("Before-unload dialog accepted to continue navigation: ${message.orEmpty()}")
        result.confirm()
        return true
    }
    override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
        controller?.reportBrowserNotice("Popup window blocked. Navigate its target in the current browser tab instead.")
        return false
    }
}

/**
 * Which element an action targets. Exactly one of the two is set, chosen by
 * [BrowserController.resolveElementTarget].
 */
data class ElementTarget(
    val elementId: Int?,
    val selector: String?,
    /**
     * Visible text to match, for pages whose controls have no usable id or
     * selector (a router's JavaScript UI, for example). Only used when neither
     * an id nor a selector was supplied.
     */
    val text: String? = null,
) {
    /** How this target is named in an error message. */
    val errorSubject: String
        get() = when {
            selector != null -> "Element matching '$selector'"
            text != null -> "Element showing the text '$text'"
            else -> "Element $elementId"
        }
}

/** What the page reports about its own activity: DOM mutations and requests in flight. */
/**
 * One reading of how busy the page is, across every same-origin frame.
 *
 * [hashChanges] counts hashchange/popstate events: a hash router (a router admin
 * page moving to #WIRELESS_CONFIG#0, an SPA switching views) changes the route
 * without loading a new document, so a mutation count alone cannot tell a real
 * route change from an idle page. [url] is the page's own view of where it is,
 * which updates at commit, before WebView.url does.
 */
internal data class PageActivity(
    val mutations: Int,
    val pending: Int,
    val ready: String,
    val hashChanges: Int = 0,
    val url: String = "",
)

/** Saved screenshot outcome containing workspace relative path, cache file, and size. */
data class BrowserScreenshotResult(
    val filename: String,
    val relPath: String,
    val cachedFile: File,
    val sizeBytes: Long,
    val mime: String = "image/jpeg",
)

internal data class BrowserPageCapture(val image: com.aether.app.core.ImageRef, val fullPage: Boolean, val truncated: Boolean)

/**
 * Manages headless and GUI-mirrored WebView automation for the Agent.
 *
 * Exposes methods to navigate, click indexed elements, type text, scroll,
 * evaluate JS, take screenshots, and inspect console logs/errors. Every
 * mutating action surfaces element-not-found and navigation failures instead
 * of returning a snapshot that only looks successful, and waits for page
 * loads and smooth-scroll animations to settle before reading state.
 */
class BrowserController(
    private val appContext: Context,
    private val imageStore: ImageStore,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    // Mirror reference if WebPreviewSheet is open
    private var activeWebViewRef: WeakReference<WebView>? = null
    private var headlessWebView: WebView? = null

    // Real window for the background browser, so it renders while nobody watches.
    private val offscreen = OffscreenBrowserHost(appContext)

    // Ring buffer of console logs (capped)
    private val consoleLogs = CopyOnWriteArrayList<BrowserConsoleLog>()
    private val pendingNotices = mutableListOf<String>()

    fun reportBrowserNotice(message: String) {
        synchronized(pendingNotices) {
            pendingNotices += message.take(2_000)
            while (pendingNotices.size > 20) pendingNotices.removeAt(0)
        }
        recordConsoleMessage(ConsoleMessage(message.take(2_000), "browser automation", 0, ConsoleMessage.MessageLevel.WARNING))
    }

    private fun takeNotices(): List<String> = synchronized(pendingNotices) {
        pendingNotices.toList().also { pendingNotices.clear() }
    }
    private val logLock = Any()
    @Volatile
    private var lastLoggedMessage: String? = null
    @Volatile
    private var lastLoggedTimestamp: Long = 0L

    // Current workspace reference for resolving local HTML files/assets
    @Volatile
    var currentWorkspace: WorkspaceFs? = null

    /** Workspace-relative path of the HTML served as the current base document, if any. */
    @Volatile
    private var baseUrlPath: String? = null

    /**
     * Serves workspace pages to every WebView (headless and preview sheet)
     * under https://aether.workspace/... via request interception: no
     * sockets, and every local page is a real navigation with real history.
     * The handler owns the WHOLE host so same-origin fetch('/...') and XHR
     * resolve too.
     */
    private val assetLoader = WebViewAssetLoader.Builder()
        .setDomain(WorkspacePathHandler.HOST)
        .addPathHandler(
            "/",
            WorkspacePathHandler(
                workspaceProvider = { currentWorkspace },
                rootDocProvider = { baseUrlPath },
            ),
        )
        .build()

    /**
     * Routes a WebView request through the workspace asset loader. Wired into
     * BOTH the headless client and the preview sheet's client; returns null
     * for hosts the loader does not own so callers fall through to default
     * loading.
     */
    fun prepareWorkspacePreview(path: String, workspace: WorkspaceFs) {
        val relative = normalizeWorkspacePath(path, workspace.shellRoot?.absolutePath)
            ?: throw IllegalArgumentException("Unsupported workspace preview path")
        require(workspace.resolve(relative).isFile) { "Workspace preview file is unavailable" }
        currentWorkspace = workspace
        baseUrlPath = relative
    }

    fun interceptWorkspaceRequest(url: android.net.Uri?): WebResourceResponse? {
        if (url?.host != WorkspacePathHandler.HOST) return null
        return assetLoader.shouldInterceptRequest(url)
    }

    /**
     * Takes ownership of the preview sheet's WebView when the sheet closes,
     * so agent page state and history survive the sheet. Replaces (and
     * destroys) any previous background WebView.
     */
    fun adoptWebView(wv: WebView) {
        activeWebViewRef?.clear()
        activeWebViewRef = null
        val adoptedUrl = runCatching { wv.url }.getOrNull()
        if (adoptedUrl.isNullOrBlank() || adoptedUrl == "about:blank") {
            // Never overwrite active headless state with an uninitialized or blank view
            mainHandler.post {
                runCatching {
                    (wv.parent as? android.view.ViewGroup)?.removeView(wv)
                    wv.destroy()
                }
            }
            return
        }
        val old = headlessWebView
        headlessWebView = wv
        if (old != null && old !== wv) {
            mainHandler.post {
                runCatching {
                    (old.parent as? android.view.ViewGroup)?.removeView(old)
                    old.destroy()
                }
            }
        }
        // The sheet is gone; move the adopted view into the offscreen window so
        // it keeps rendering for screenshots.
        mainHandler.post {
            if (headlessWebView !== wv) return@post
            runCatching { (wv.parent as? android.view.ViewGroup)?.removeView(wv) }
            offscreen.host(wv)
        }
    }

    /**
     * Navigation lifecycle of the active view. Fed by the headless client's
     * callbacks and by the preview sheet forwarding its own, so actions can
     * wait for a real document instead of guessing from `WebView.url`.
     */
    private val loadTracker = PageLoadTracker()

    // Agent activity trail, newest last, capped; drives the WebPreviewSheet banner.
    private val trackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _actionTrack = MutableStateFlow<List<BrowserActionTrack>>(emptyList())
    val actionTrack: StateFlow<List<BrowserActionTrack>> = _actionTrack
    private val _isAgentControlling = MutableStateFlow(false)
    val isAgentControlling: StateFlow<Boolean> = _isAgentControlling
    private var controlIdleJob: Job? = null

    /** How long the "agent is controlling" banner stays up after the last action. */
    private val controlIdleResetMs = 10_000L

    private fun track(action: String, detail: String, ok: Boolean = true) {
        _actionTrack.value = (_actionTrack.value + BrowserActionTrack(action, detail, ok)).takeLast(MAX_TRACK)
        _isAgentControlling.value = true
        controlIdleJob?.cancel()
        controlIdleJob = trackScope.launch {
            delay(controlIdleResetMs)
            _isAgentControlling.value = false
        }
    }

    /** Clears the visible trail (does not affect page state). */
    fun clearTrack() {
        _actionTrack.value = emptyList()
        _isAgentControlling.value = false
        controlIdleJob?.cancel()
    }

    /**
     * Binds the visible WebPreviewSheet WebView so user can watch agent actions.
     */
    fun bindActiveWebView(webView: WebView) {
        activeWebViewRef = WeakReference(webView)
        // The preview sheet has its own WebViewClient, so a main-frame download
        // there is invisible to us unless we set the listener ourselves; without
        // it an attachment navigation looks like a successful, unchanged page.
        runCatching { webView.setDownloadListener(downloadListener) }
    }

    fun unbindActiveWebView(webView: WebView) {
        if (activeWebViewRef?.get() == webView) {
            activeWebViewRef = null
        }
    }

    suspend fun close() = withContext(Dispatchers.Main) {
        controlIdleJob?.cancel()
        trackScope.cancel()
        listOfNotNull(headlessWebView, activeWebViewRef?.get()).distinct().forEach { view ->
            runCatching { (view.parent as? android.view.ViewGroup)?.removeView(view); view.destroy() }
        }
        headlessWebView = null
        activeWebViewRef = null
        offscreen.close()
        _isAgentControlling.value = false
    }

    /** Returns active browser URL if initialized or navigating. */
    fun getActiveUrl(): String? {
        return activeWebViewRef?.get()?.url ?: headlessWebView?.url
    }

    /**
     * Renders the WebView's own back/forward list for tests and diagnostics:
     * the entries a history step is judged against are otherwise invisible, and
     * a duplicate entry is exactly what makes a step look like it never moved.
     */
    internal suspend fun debugHistoryDump(): String = withContext(Dispatchers.Main) {
        runCatching {
            val list = getOrCreateWebView().copyBackForwardList() ?: return@runCatching "no list"
            (0 until list.size).joinToString(" | ") { i ->
                val item = list.getItemAtIndex(i)
                val mark = if (i == list.currentIndex) "*" else ""
                "$mark${item?.url?.substringAfterLast('/')}"
            }
        }.getOrElse { "unavailable: ${it.message}" }
    }

    private suspend fun currentUrl(): String? = withContext(Dispatchers.Main) {
        runCatching { getOrCreateWebView().url }.getOrNull()
    }

    private suspend fun getOrCreateWebView(): WebView = withContext(Dispatchers.Main) {
        activeWebViewRef?.get()?.let { return@withContext it }
        headlessWebView?.let { return@withContext it }

        val wv = WebView(appContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.userAgentString = "${settings.userAgentString} AetherAgent/1.0"
            // Ensure headless webview has layout bounds for screenshots/rendering
            layout(0, 0, 1080, 1920)

            settings.setSupportMultipleWindows(true)
            settings.javaScriptCanOpenWindowsAutomatically = true
            // A router or other device UI logs in once and keeps a session
            // cookie; accept and share it across the pages the agent visits.
            runCatching {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            }
            webChromeClient = object : AgentWebChromeClient(this@BrowserController) {
                override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                    recordConsoleMessage(msg, url.orEmpty())
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: android.webkit.RenderProcessGoneDetail?,
                ): Boolean {
                    if (headlessWebView === view) {
                        headlessWebView = null
                    }
                    if (activeWebViewRef?.get() === view) {
                        activeWebViewRef = null
                    }
                    runCatching {
                        (view?.parent as? android.view.ViewGroup)?.removeView(view)
                        view?.destroy()
                    }
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    notePageStarted()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    notePageFinished(url)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: android.webkit.WebResourceError?,
                ) {
                    super.onReceivedError(view, request, error)
                    // A main-frame failure still replaces the page with an error
                    // document, so the wait must end here; the reason is worth
                    // reporting instead of a silent error page.
                    if (request?.isForMainFrame == true) {
                        notePageError(error?.description?.toString())
                    }
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    return request?.let { interceptWorkspaceRequest(it.url) }
                        ?: super.shouldInterceptRequest(view, request)
                }
            }

            setDownloadListener(downloadListener)
        }
        headlessWebView = wv
        offscreen.host(wv)
        wv.loadUrl("about:blank")
        wv
    }

    /**
     * Navigation lifecycle hooks. The headless client calls them directly; the
     * preview sheet forwards its own client's callbacks, so an action driven
     * against the visible WebView gets the same honest load signals as one
     * against the headless view.
     */
    fun notePageStarted() {
        loadTracker.onStarted()
    }

    fun notePageFinished(url: String?) {
        loadTracker.onFinished(url)
    }

    fun notePageError(description: String?) {
        loadTracker.onError(description)
    }

    /** Drops the previous action's download report before a new navigation. */
    private fun clearDownloadReport() {
        loadTracker.clearDownload()
    }

    /**
     * Main-frame responses the WebView refuses to render as a page (an
     * attachment download, for instance) produce no document at all, and the
     * navigation used to be reported as a success showing the previous page.
     * Recording the reason lets navigate() say what actually happened.
     */
    private val downloadListener = DownloadListener { url, _, contentDisposition, mimeType, _ ->
        loadTracker.onDownload(
            buildString {
                append(mimeType.ifBlank { "unknown content type" })
                val name = contentDisposition
                    ?.substringAfter("filename=", "")
                    ?.trim()
                    ?.trim('"')
                    .orEmpty()
                if (name.isNotEmpty()) append(" named \"").append(name).append('"')
                append(" from ").append(url.take(120))
            },
        )
    }

    /** Reads the URL of the document actually on screen, not the provisional one. */
    private suspend fun committedPageUrl(): String? =
        readDocumentProbe()?.url ?: currentUrl()

    /**
     * Asks the page itself where it is and whether it is done loading.
     * `WebView.url` reports a navigation's TARGET as soon as it starts, so it
     * cannot tell a still-loading page from a displayed one; `location.href`
     * only moves when the new document commits.
     */
    private suspend fun readDocumentProbe(): PageLoadTracker.DocumentProbe? {
        // Timeout around the JS round trip only: a page that answers slowly must
        // not stall the poll loop, and the callbacks decide instead when the
        // page says nothing at all.
        val raw = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
            runCatching { evalRaw(DOCUMENT_PROBE_SCRIPT) }.getOrNull()
        } ?: return null
        return runCatching {
            val decoded = decodeJsJson(raw) ?: return@runCatching null
            val obj = jsJson.parseToJsonElement(decoded).jsonObject
            PageLoadTracker.DocumentProbe(
                url = obj["href"]?.let { (it as? JsonPrimitive)?.contentOrNull },
                ready = obj["ready"]?.let { (it as? JsonPrimitive)?.booleanOrNull } == true,
            )
        }.getOrNull()
    }

    /** Outcome of waiting for the navigation an action triggered. */
    private data class NavigationOutcome(
        val started: Boolean,
        val settled: Boolean,
        val error: String? = null,
        val download: String? = null,
    )

    /**
     * Waits for the navigation triggered by the last action: first for it to
     * begin, then for its document to commit and finish loading. The page probe
     * is only spent when the client callbacks have nothing to report (a WebView
     * whose client is not ours), because it costs a JS round trip per poll.
     *
     * [generationBefore] is passed in rather than read here: a caller that
     * triggers a navigation has to capture the baseline BEFORE its own call,
     * since onPageStarted can fire before that call returns.
     */
    private suspend fun awaitNavigation(
        generationBefore: Int,
        urlBefore: String?,
        detectMs: Long = 2_500,
        finishMs: Long = 15_000,
    ): NavigationOutcome {
        var probe: PageLoadTracker.DocumentProbe? = null

        var started = PageLoadTracker.didStart(loadTracker.snapshot(probe), generationBefore, urlBefore)
        var detectWaited = 0L
        while (!started && detectWaited < detectMs && !loadTracker.hasDownload) {
            delay(POLL_MS)
            detectWaited += POLL_MS
            if (loadTracker.currentGeneration > generationBefore) {
                started = true
                break
            }
            probe = readDocumentProbe() ?: probe
            started = PageLoadTracker.didStart(loadTracker.snapshot(probe), generationBefore, urlBefore)
        }
        // A download explains itself and no document is coming, started or not.
        if (loadTracker.hasDownload) {
            return NavigationOutcome(
                started = started,
                settled = false,
                error = loadTracker.snapshot().error,
                download = loadTracker.takeDownload(),
            )
        }
        if (!started) {
            return NavigationOutcome(started = false, settled = false, error = loadTracker.snapshot().error, download = null)
        }

        var settled = PageLoadTracker.isSettled(loadTracker.snapshot(probe), generationBefore, urlBefore)
        var finishWaited = 0L
        while (!settled && finishWaited < finishMs && !loadTracker.hasDownload) {
            delay(POLL_MS)
            finishWaited += POLL_MS
            if (loadTracker.snapshot().let { PageLoadTracker.isSettled(it, generationBefore, urlBefore) }) {
                settled = true
                break
            }
            probe = readDocumentProbe() ?: probe
            settled = PageLoadTracker.isSettled(loadTracker.snapshot(probe), generationBefore, urlBefore)
        }
        val snapshot = loadTracker.snapshot(probe)
        return NavigationOutcome(
            started = true,
            settled = settled,
            error = snapshot.error,
            download = loadTracker.takeDownload(),
        )
    }

    /**
     * Waits for a navigation that is still in flight to finish, so an action
     * does not act on a page whose history entry does not exist yet (see
     * [back]). Bounded: a wedged load must not hang the tool.
     */
    private suspend fun awaitPendingLoad(maxMs: Long = 8_000) {
        var waited = 0L
        while (loadTracker.isLoading && waited < maxMs) {
            delay(POLL_MS)
            waited += POLL_MS
        }
    }

    /**
     * Carries what the wait learned into the reported state: a load error the
     * page hit, a download where a page should have been, and an honest "this
     * may not be the page you asked for" when the navigation never finished
     * settling.
     */
    private fun BrowserState.withLoadNote(outcome: NavigationOutcome): BrowserState {
        val notes = listOfNotNull(
            outcome.download?.let {
                "the browser received a download ($it) instead of a page, so the page did not change"
            },
            outcome.error?.let { "the page reported a load error: $it" },
            if (outcome.started && !outcome.settled && outcome.download == null) {
                "the page was still loading when this state was read, so it may be incomplete " +
                    "or still show the previous document"
            } else {
                null
            },
        )
        if (notes.isEmpty()) return this
        return copy(error = listOfNotNull(error, notes.joinToString("; ")).joinToString("; "))
    }

    /**
     * Smooth-scroll animations race the snapshot; wait until scrollY reads
     * the same twice in a row before reporting state.
     */
    private suspend fun awaitScrollSettle(maxMs: Long = 1_500) {
        var last = -1
        withTimeoutOrNull(maxMs) {
            while (isActive) {
                val y = evalRaw("String(Math.round(window.scrollY || 0))").trim('"').toIntOrNull() ?: 0
                if (y == last) return@withTimeoutOrNull
                last = y
                delay(150)
            }
        }
    }

    /**
     * Settle sequence after a mutating action: catch navigation, then scroll.
     * The baseline is captured here, before the caller's action could have
     * started one.
     */
    private suspend fun awaitSettle(generationBefore: Int, urlBefore: String?): NavigationOutcome {
        val probeBefore = readQuietProbe()
        var outcome = awaitNavigation(generationBefore, urlBefore)
        // A JavaScript-driven page (a router's UI, an SPA) changes without any
        // navigation at all, so wait for its own DOM work and in-flight
        // requests to go quiet instead of guessing a fixed delay.
        if (!outcome.started) {
            val quiet = awaitDomQuiet()
            // A hash router swaps the route without a navigation and sometimes
            // without a DOM mutation either. Counting that as a page change is
            // what stops a real route change being reported as "nothing
            // happened" (on-device QA: a router menu click moved the page to
            // #WIRELESS_CONFIG#0 and the tool called it a no-op).
            if (routeChanged(probeBefore, quiet, urlBefore)) {
                outcome = outcome.copy(started = true, settled = true)
            }
        }
        awaitScrollSettle()
        persistCookies()
        return outcome
    }

    /** True when the page's route moved on: a hash change, or a different document URL. */
    private fun routeChanged(before: PageActivity?, after: PageActivity?, urlBefore: String?): Boolean {
        if (before == null || after == null) return false
        if (after.hashChanges > before.hashChanges) return true
        if (after.url.isBlank()) return false
        if (urlBefore.isNullOrBlank()) return before.url != after.url
        return after.url != urlBefore
    }

    /**
     * Waits until the page's own hash changes, which is how a hash router
     * announces that it moved to another view. Bounded, because a router that
     * refuses the route must not hang the action.
     */
    private suspend fun awaitRouteChange(before: PageActivity?, maxMs: Long = 3_000) {
        var waited = 0L
        while (waited < maxMs) {
            val now = readQuietProbe()
            if (before != null && now != null && now.hashChanges > before.hashChanges) return
            delay(POLL_MS)
            waited += POLL_MS
        }
    }

    /**
     * True when [target] addresses the document already on screen and only its
     * fragment differs, which is a route change inside one document rather than
     * a navigation.
     */
    private fun isFragmentOnlyChange(before: String?, target: String): Boolean {
        if (before.isNullOrBlank() || target.isBlank()) return false
        if (before == target) return false
        if (target.indexOf('#') < 0) return false
        return before.substringBefore('#') == target.substringBefore('#')
    }

    /**
     * One read of the page's own activity counters. The page installs a
     * MutationObserver and wraps fetch/XHR the first time it is probed (see
     * [QUIET_PROBE_SCRIPT]); every later probe reports how many DOM mutations
     * have happened and how many requests are still in flight.
     */
    private suspend fun readQuietProbe(): PageActivity? {
        val decoded = decodeJsJson(evalRaw(QUIET_PROBE_SCRIPT)) ?: return null
        return runCatching {
            val obj = jsJson.parseToJsonElement(decoded).jsonObject
            val ok = obj["ok"]?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: false
            if (!ok) {
                null
            } else {
                PageActivity(
                    mutations = obj["mutations"]?.jsonPrimitive?.intOrNull ?: 0,
                    pending = obj["pending"]?.jsonPrimitive?.intOrNull ?: 0,
                    ready = obj["ready"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    hashChanges = obj["hashChanges"]?.jsonPrimitive?.intOrNull ?: 0,
                    url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }
        }.getOrNull()
    }

    /**
     * Waits until the page stops changing: no new DOM mutations and no request
     * in flight for [quietMs], bounded by [maxMs]. Returns the last reading, or
     * null when the page cannot answer the probe.
     */
    private suspend fun awaitDomQuiet(maxMs: Long = 4_000, quietMs: Long = 300): PageActivity? {
        var last = readQuietProbe() ?: return null
        var stableSince = System.currentTimeMillis()
        val deadline = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < deadline) {
            delay(120)
            val now = readQuietProbe() ?: return last
            if (now.mutations != last.mutations || now.pending > 0) {
                stableSince = System.currentTimeMillis()
            } else if (System.currentTimeMillis() - stableSince >= quietMs) {
                return now
            }
            last = now
        }
        return last
    }

    /**
     * Writes the WebView cookie store to disk. A router login lives in a
     * session cookie, and the store is only guaranteed to be on disk after a
     * flush, so a session survives the process being killed between tool calls.
     */
    private suspend fun persistCookies() {
        withContext(Dispatchers.Main) {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    /**
     * Navigate to an external URL, a localhost dev server, or a workspace
     * HTML file. Local files are served under the fixed asset origin
     * https://aether.workspace/ws/... by WebViewAssetLoader: no sockets,
     * real navigation entries, and relative links/forms/assets that behave
     * like a normal site.
     */
    suspend fun navigate(url: String, workspace: WorkspaceFs?): BrowserState {
        val detail = url.take(120)
        track("navigate", detail)
        try {
            currentWorkspace = workspace
            val target = url.trim()

            // Validate local paths before touching the WebView.
            val localUrl: String? = if (isWorkspaceFileTarget(target)) {
                val (_, suffix) = splitLocalTarget(target)
                val rel = normalizeWorkspacePath(target, workspace?.shellRoot?.absolutePath)
                    ?: throw IllegalArgumentException(
                        "Unsupported local path '$target'. Use a workspace-relative path like " +
                            "'index.html' or 'docs/about.html'; file:// and absolute paths must point " +
                            "inside the active workspace."
                    )
                if (workspace == null) {
                    throw IllegalArgumentException("No active workspace is set, cannot open '$rel'.")
                }
                val node = runCatching { workspace.resolve(rel) }.getOrNull()
                if (node == null || !node.exists) {
                    throw IllegalArgumentException(
                        "Workspace file not found: $rel (workspace: ${workspace.displayPath})"
                    )
                }
                baseUrlPath = rel
                BrowserController.localFileUrl(rel) + suffix
            } else null

            // The document on screen BEFORE the load, read from the page: a
            // provisional wv.url can already be the target, which would make
            // the new document look like the one we started on.
            val before = committedPageUrl()
            clearDownloadReport()
            val effective = localUrl ?: LocalPortProbe.normalizeLocalUrl(target)
            // A hash router moves between views inside one document. Loading the
            // same URL with only a different fragment is a no-op in some WebViews
            // and a full reload in others; setting the fragment from the page is
            // the one form every WebView treats as the route change it is.
            if (isFragmentOnlyChange(before, effective)) {
                val probeBefore = readQuietProbe()
                evalRaw(
                    "try { window.location.hash = " +
                        jsJson.encodeToString(effective.substringAfter('#', "")) +
                        "; } catch (e) {}",
                )
                awaitRouteChange(probeBefore)
                awaitDomQuiet(3_000)
                awaitScrollSettle()
                persistCookies()
                val routeState = extractState()
                return routeState.copy(
                    notices = routeState.notices +
                        ("moved within the page to #" + effective.substringAfter('#', "")),
                )
            }
            val generationBefore = loadTracker.currentGeneration
            withContext(Dispatchers.Main) {
                val wv = getOrCreateWebView()
                if (localUrl != null) {
                    wv.loadUrl(localUrl)
                } else {
                    baseUrlPath = null
                    wv.loadUrl(effective)
                }
            }
            val outcome = awaitNavigation(generationBefore, before, detectMs = 2_500, finishMs = NAVIGATE_TIMEOUT_MS)
            // A download is a failure whether or not a navigation was observed:
            // either way no document is coming and the browser still shows the
            // previous page. Reporting that as a successful navigate is the bug
            // this check exists for.
            if (outcome.download != null || !outcome.started) {
                track("navigate", detail, ok = false)
                throw IllegalStateException(describeFailedNavigation(target, outcome))
            }
            awaitDomQuiet(3_000)
            awaitScrollSettle()
            persistCookies()
            return extractState().withLoadNote(outcome)
        } catch (e: Exception) {
            track("navigate", detail, ok = false)
            throw e
        }
    }

    /**
     * Why nothing loaded. A URL the WebView hands to a download, a scheme it
     * refuses to render, or a request that never left the device all end the
     * same way: no document, so reporting the previous page as the result is a
     * lie (on-device QA: an octet-stream with Content-Disposition: attachment
     * "navigated" successfully twice, with the old page in the result and no
     * request in the server log).
     */
    private fun describeFailedNavigation(target: String, outcome: NavigationOutcome): String {
        val download = outcome.download
        return if (download != null) {
            "The browser did not open '$target': the response was a download ($download), " +
                "which WebView does not display. The page did not change."
        } else {
            "The browser never started loading '$target', so nothing changed. WebView refuses " +
                "some targets outright (downloads, mailto:/intent:/blob: schemes, unsupported " +
                "content types) and reports no error for them. Check the URL and how the server " +
                "answers it (an attachment or non-page content type will not open here)."
        }
    }

    /**
     * Local-file targets: scheme-less paths, "./"-relative forms, and file://
     * URIs. Everything else (http/https, scheme-less localhost:PORT dev
     * servers) is treated as an external URL and never rewritten.
     */
    private fun isWorkspaceFileTarget(target: String): Boolean {
        if (target.startsWith("localhost:") || target.startsWith("127.0.0.1:")) return false
        if (target.contains("://") && !target.startsWith("file://")) return false
        return true
    }

    /**
     * Click an interactive element by its assigned index or CSS selector.
     * Throws when the element is missing so the agent knows nothing happened.
     * A supplied selector wins over a supplied id (see [resolveElementTarget]).
     */
    suspend fun click(
        elementId: Int? = null,
        selector: String? = null,
        text: String? = null,
        jsSnippet: String? = null,
    ): BrowserState {
        val snippet = jsSnippet?.takeIf { it.isNotBlank() }
        val target = if (snippet != null) {
            // The snippet finds (or clicks) the element itself, so no lookup target.
            ElementTarget(elementId = null, selector = null)
        } else {
            resolveElementTarget(elementId, selector, text)
                ?: throw IllegalArgumentException(
                    "Provide an element id, a CSS selector, the visible text of the control, or a js snippet.",
                )
        }
        val detail = when {
            snippet != null -> "js=" + snippet.replace('\n', ' ').take(60)
            !target.selector.isNullOrBlank() -> target.selector.orEmpty().take(80)
            !target.text.isNullOrBlank() -> "text=" + target.text.orEmpty().take(60)
            else -> "#" + target.elementId
        }
        track("click", detail)
        val js = if (snippet != null) buildJsClickJs(snippet) else buildClickJs(target)

        // Read where the page is BEFORE the click: a click that navigates must
        // be waited out, and a click that does not must not be.
        val before = committedPageUrl()
        val generationBefore = loadTracker.currentGeneration
        val probeBefore = readQuietProbe()
        try {
            val raw = evalRaw(js)
            val error = parseActionError(raw)
            if (error != null) {
                track("click", detail, ok = false)
                throw IllegalStateException(error)
            }
            val outcome = awaitSettle(generationBefore, before)
            var state = withActionNote(extractState(), raw, elementId, target)
            // A click on a JavaScript-driven page can succeed and still change
            // nothing visible. Say so instead of letting the agent retry blind
            // (on-device QA: a router UI ignored a click and the tool reported
            // an ordinary success).
            if (!outcome.started && probeBefore != null) {
                val probeAfter = readQuietProbe()
                if (probeAfter != null && probeAfter.mutations == probeBefore.mutations) {
                    state = state.copy(
                        error = listOfNotNull(
                            state.error,
                            "no page change after the click: no navigation and no DOM mutation. " +
                                "On a JavaScript-driven page, call the site's own handler with browser_eval " +
                                "(browser_get_logs shows any JS error)",
                        ).joinToString("; "),
                    )
                }
            }
            return state.withLoadNote(outcome).withRouteNote(before)
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            track("click", detail, ok = false)
            throw e
        }
    }

    /**
     * Says where a hash router moved to. The URL in the state already shows the
     * new route; this names the change so a route-only move is not mistaken for
     * a page that never changed.
     */
    private fun BrowserState.withRouteNote(before: String?): BrowserState {
        if (before.isNullOrBlank() || before == url) return this
        if (before.substringBefore('#') != url.substringBefore('#')) return this
        val route = url.substringAfter('#', "")
        if (route.isBlank()) return this
        return copy(notices = notices + "hash route changed to #$route")
    }

    /**
     * Type text into an input or textarea element. Throws when the target is
     * missing or not an input-like element.
     */
    suspend fun type(text: String, elementId: Int? = null, selector: String? = null, clearFirst: Boolean = false): BrowserState {
        val target = resolveElementTarget(elementId, selector)
            ?: throw IllegalArgumentException("Either elementId or selector must be provided.")
        val detail = buildString {
            append(target.selector?.take(40) ?: "#${target.elementId}")
            append(" \"").append(text.take(40)).append('"')
        }
        track("type", detail)
        val js = buildTypeJs(target, text, clearFirst)

        val before = committedPageUrl()
        val generationBefore = loadTracker.currentGeneration
        try {
            val raw = evalRaw(js)
            val error = parseActionError(raw)
            if (error != null) {
                track("type", detail, ok = false)
                throw IllegalStateException(error)
            }
            val outcome = awaitSettle(generationBefore, before)
            return withActionNote(extractState(), raw, elementId, target).withLoadNote(outcome)
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            track("type", detail, ok = false)
            throw e
        }
    }

    /**
     * Carries the page's own warning (a disabled control) and the
     * selector-over-id note into the returned state, which is already rendered
     * with them.
     */
    private fun withActionNote(
        state: BrowserState,
        raw: String,
        elementId: Int?,
        target: ElementTarget,
    ): BrowserState {
        val override = if (target.selector != null && elementId != null) {
            "selector used; id $elementId ignored"
        } else {
            null
        }
        val note = listOfNotNull(
            parseActionWarning(raw),
            parseActionMatched(raw)?.let { "clicked $it" },
            override,
        ).joinToString("; ")
        if (note.isEmpty()) return state
        return state.copy(error = listOfNotNull(state.error, note).joinToString("; "))
    }

    /**
     * Scroll viewport or specific element.
     */
    suspend fun scroll(direction: String = "down", amountPx: Int = 500): BrowserState {
        track("scroll", "$direction ${amountPx}px")
        val dy = if (direction.equals("up", true)) -amountPx else amountPx
        val dx = if (direction.equals("left", true)) -amountPx else if (direction.equals("right", true)) amountPx else 0
        val js = "window.scrollBy({ top: $dy, left: $dx, behavior: 'instant' });"
        evalRaw(js)
        awaitScrollSettle()
        return extractState()
    }

    /**
     * Go back in WebView history. If a step lands on a 301/302 redirect that
     * bounces back to the starting page, retries up to [MAX_HISTORY_STEPS] times.
     *
     * Two things must hold before a step is judged, or the retry walks backwards
     * through entries the caller never asked to skip (on-device QA, 2026-09-17:
     * navigate → click a link → back landed on an entry older than the page just
     * left, because the landing was read while the step was still loading and
     * every `Apage.html?...` compared as the same document):
     *
     *  - the current navigation is finished first, so a page whose document has
     *    not committed yet cannot make goBack() skip past it;
     *  - the landing is only judged once its own load has SETTLED, and only a
     *    settled landing back on the starting page is treated as a bounce.
     */
    suspend fun back(): BrowserState = historyStep(
        action = "back",
        canStep = { it.canGoBack() },
        step = { it.goBackOrForward(-1) },
    )

    /**
     * Go forward in WebView history. Same rules as [back].
     */
    suspend fun forward(): BrowserState = historyStep(
        action = "forward",
        canStep = { it.canGoForward() },
        step = { it.goBackOrForward(1) },
    )

    /** Shared body of [back] and [forward]; see [back] for why each guard exists. */
    private suspend fun historyStep(
        action: String,
        canStep: (WebView) -> Boolean,
        step: (WebView) -> Unit,
    ): BrowserState {
        val back = action == "back"
        track(action, "history")
        awaitPendingLoad()

        // The WebView's own back/forward list is the only reliable account of
        // where a step landed: it is authoritative about the entry, whereas
        // asking the page (or wv.url) while a navigation is still in flight
        // reports the document being left behind. That stale read is what made
        // every step look unmoved and retried until history ran out.
        val start = historyPosition()
            ?: throw IllegalStateException("The browser has no history to step through yet.")
        val canGo = withContext(Dispatchers.Main) { canStep(getOrCreateWebView()) }
        if (!canGo) {
            throw IllegalStateException(
                if (back) "No previous page in history." else "No next page in history.",
            )
        }
        val startUrl = start.url ?: committedPageUrl().orEmpty()
        // A bounce steps to the entry behind the one we are on, so the target
        // always advances by one from the CURRENT entry on each attempt.
        var targetIndex = targetHistoryIndex(start.index, back)
        var attempts = 0

        while (true) {
            attempts++
            val from = historyPosition() ?: start
            targetIndex = targetHistoryIndex(from.index, back)
            // Baseline BEFORE the step: onPageStarted can fire before the call
            // returns, and a baseline taken afterwards would miss the very
            // navigation the step caused.
            val baseline = loadTracker.currentGeneration
            withContext(Dispatchers.Main) { step(getOrCreateWebView()) }

            val reached = awaitHistoryIndex(targetIndex)
            val position = historyPosition() ?: from
            val outcome = awaitNavigation(baseline, startUrl, detectMs = 2_500, finishMs = 8_000)
            val canStepFurther = withContext(Dispatchers.Main) { canStep(getOrCreateWebView()) }

            when (val decision = decideHistoryStep(
                startUrl = startUrl,
                targetIndex = targetIndex,
                position = position,
                reachedTarget = reached,
                back = back,
                attempts = attempts,
                maxAttempts = MAX_HISTORY_STEPS,
                canStepFurther = canStepFurther,
            )) {
                is HistoryStepOutcome.Landed -> {
                    awaitScrollSettle()
                    return extractState().withLoadNote(outcome)
                }

                is HistoryStepOutcome.Correct -> {
                    // The step overshot the intended entry; walk it back so the
                    // caller gets the page one step away, not two.
                    val landed = awaitLandOnIndex(decision.index)
                    awaitScrollSettle()
                    return extractState().withLoadNote(if (landed) outcome else outcome.copy(
                        error = "The browser skipped the requested history entry and could not restore it. The displayed page is not the requested destination."))
                }

                HistoryStepOutcome.Bounce -> Unit // Step again from the new position.

                is HistoryStepOutcome.Stalled -> {
                    awaitScrollSettle()
                    return extractState().withLoadNote(outcome.copy(error = outcome.error ?: decision.reason))
                }
            }
        }
    }

    /** Where the WebView stands in its own back/forward list, or null if unavailable. */
    private suspend fun historyPosition(): HistoryPosition? = withContext(Dispatchers.Main) {
        runCatching {
            val list = getOrCreateWebView().copyBackForwardList() ?: return@runCatching null
            val index = list.currentIndex
            HistoryPosition(
                index = index,
                size = list.size,
                url = list.getItemAtIndex(index)?.url,
            )
        }.getOrNull()
    }

    /**
     * Waits for the back/forward list to arrive at [index]. Returns true when
     * the list was OBSERVED there, even if it has since moved off it: a
     * redirecting entry is visited and then leaves again on its own, and that
     * visit is what proves the entry was consumed. Bounded, so a step that
     * never lands cannot hang the tool.
     */
    private suspend fun awaitHistoryIndex(index: Int, timeoutMs: Long = 5_000): Boolean {
        var waited = 0L
        var observed = false
        while (waited < timeoutMs) {
            if (historyPosition()?.index == index) observed = true
            // Settled: nothing more will change within the remaining budget.
            if (observed && !loadTracker.isLoading) return true
            delay(POLL_MS)
            waited += POLL_MS
        }
        return observed || historyPosition()?.index == index
    }

    /** Steps until [index] is the current entry, within the history-step budget. */
    private suspend fun awaitLandOnIndex(index: Int): Boolean {
        val current = historyPosition() ?: return false
        if (current.index == index) return true
        // Browser navigation can skip script-created entries. The page history
        // API addresses the exact offset instead of applying that UI heuristic.
        withContext(Dispatchers.Main) {
            getOrCreateWebView().evaluateJavascript("history.go(${index - current.index});", null)
        }
        awaitHistoryIndex(index, timeoutMs = 3_000)
        return historyPosition()?.index == index
    }

    /**
     * Reload the current page in place. Console logs are preserved.
     */
    suspend fun refresh(): BrowserState {
        track("refresh", "reload")
        val before = committedPageUrl()
        val generationBefore = loadTracker.currentGeneration
        withContext(Dispatchers.Main) { getOrCreateWebView().reload() }
        val outcome = awaitSettle(generationBefore, before)
        return extractState().withLoadNote(outcome)
    }

    /**
     * Blocks until a condition holds. Conditions: "selector" (CSS selector
     * exists and is visible), "text" (string present in body text),
     * "url_contains" (substring of the URL).
     */
    suspend fun waitFor(condition: String, value: String, timeoutMs: Long = 5_000): BrowserState {
        track("wait", "$condition=${value.take(60)}")
        val capped = timeoutMs.coerceIn(250, 30_000)
        val predicate = when (condition.lowercase()) {
            "selector" -> {
                val sel = json.encodeToString(value)
                "(function(){ const el = document.querySelector($sel); if (!el) return false; const r = el.getBoundingClientRect(); const s = window.getComputedStyle(el); return s.display !== 'none' && s.visibility !== 'hidden' && r.width > 0 && r.height > 0; })()"
            }
            "text" -> {
                val txt = json.encodeToString(value)
                "((document.body ? (document.body.innerText || '') : '').indexOf($txt) !== -1)"
            }
            "url_contains" -> {
                val txt = json.encodeToString(value)
                "window.location.href.indexOf($txt) !== -1"
            }
            else -> throw IllegalArgumentException("Unknown condition '$condition'. Use selector, text, or url_contains.")
        }
        val js = "(function(){ try { return JSON.stringify({ ok: true, hit: !!($predicate) }); } catch(e) { return JSON.stringify({ ok: false, error: String(e) }); } })()"
        val deadline = System.currentTimeMillis() + capped
        while (System.currentTimeMillis() < deadline) {
            when (val hit = parsePredicateHit(evalRaw(js))) {
                true -> {
                    awaitScrollSettle()
                    return extractState()
                }
                false -> delay(250)
                null -> throw IllegalStateException("Wait condition script failed on this page.")
            }
        }
        track("wait", "$condition=${value.take(60)}", ok = false)
        throw IllegalStateException("Timed out after ${capped}ms waiting for $condition '$value'.")
    }

    /**
     * Cheap read of the current URL and title. Read from the page itself:
     * getUrl() reports "about:blank" for synthetic loads, while
     * window.location.href always reflects where the page really is.
     */
    suspend fun getUrl(): Pair<String, String> {
        val raw = evalRaw(
            "(function(){ try { return JSON.stringify({ href: String(window.location.href || ''), title: String(document.title || '') }); } catch (e) { return ''; } })()"
        )
        val parsed = runCatching {
            val decoded = decodeJsJson(raw)
            if (decoded.isNullOrBlank()) return@runCatching null
            val obj = jsJson.parseToJsonElement(decoded).jsonObject
            val href = obj["href"]?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val title = obj["title"]?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            href to title
        }.getOrNull()
        val (url, title) = parsed ?: withContext(Dispatchers.Main) {
            val wv = getOrCreateWebView()
            (wv.url.orEmpty() to wv.title.orEmpty())
        }
        track("url", url.take(80))
        return url to title
    }

    /**
     * Evaluates JavaScript in the page inside a sandboxed synchronous wrapper:
     * the completion value (or an explicit `return`) is the result, and both
     * runtime throws and syntax errors surface as [BrowserEvalOutcome.error]
     * instead of a bare null. If the code returns a Promise, the result is
     * staged into window.__aetherAsync by the page and polled here, so
     * `await`-style async evals work up to [awaitPromiseMs].
     */
    suspend fun evalUser(code: String, awaitPromiseMs: Long = 20_000): BrowserEvalOutcome {
        val detail = code.replace('\n', ' ').take(80)
        return try {
            var outcome = parseEvalOutcome(evalRaw(buildEvalJs(code)))
            if (outcome.ok && outcome.value == PROMISE_SENTINEL) {
                outcome = awaitStagedPromise(awaitPromiseMs)
            }
            track("eval", detail, ok = outcome.ok)
            outcome.copy(notices = takeNotices())
        } catch (e: Exception) {
            track("eval", detail, ok = false)
            BrowserEvalOutcome(false, null, e.message ?: "Evaluation failed", notices = takeNotices())
        }
    }

    /**
     * Polls for the value a staged promise parked in the page.
     *
     * The page has to say whether the staging happened AT ALL: a promise that
     * never settles and a page that navigated away mid-await both leave
     * `__aetherAsync` null, and the old "null means still pending" test spun
     * for the full timeout on the second case even though the navigation had
     * already succeeded (on-device QA, 2026-09-17: a JS-dispatched click left
     * browser_eval reporting "Promise did not settle within 10000ms" while
     * browser_get_url showed the new page).
     */
    private suspend fun awaitStagedPromise(timeoutMs: Long): BrowserEvalOutcome {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val raw = evalRaw(STAGED_PROMISE_PROBE_SCRIPT)
            val staged = parseEvalOutcome(raw)
            if (staged.ok && staged.value != PROMISE_SENTINEL) return staged
            if (!staged.ok) return staged
            delay(150)
        }
        return BrowserEvalOutcome(false, null, "Promise did not settle within ${timeoutMs}ms")
    }

    fun recordConsoleMessage(msg: ConsoleMessage?, currentUrl: String? = null) {
        msg ?: return
        val level = when (msg.messageLevel()) {
            ConsoleMessage.MessageLevel.ERROR -> "ERROR"
            ConsoleMessage.MessageLevel.WARNING -> "WARN"
            ConsoleMessage.MessageLevel.DEBUG -> "DEBUG"
            else -> "LOG"
        }
        val sourceUrl = currentUrl ?: getActiveUrl().orEmpty()
        val text = msg.message().orEmpty()
        val src = msg.sourceId().orEmpty()
        val line = msg.lineNumber()

        val signature = "$level:$text:$src:$line"
        val now = System.currentTimeMillis()
        synchronized(logLock) {
            if (signature == lastLoggedMessage && (now - lastLoggedTimestamp) < 150L) {
                // Deduplicate identical duplicate dispatches from simultaneous webview clients
                return
            }
            lastLoggedMessage = signature
            lastLoggedTimestamp = now

            consoleLogs.add(
                BrowserConsoleLog(
                    level = level,
                    message = text,
                    source = src,
                    line = line,
                    url = sourceUrl,
                )
            )
            if (consoleLogs.size > MAX_LOGS) {
                consoleLogs.removeAt(0)
            }
        }
    }

    private suspend fun unwedgeWebView(wv: WebView) = withContext(Dispatchers.Main) {
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                wv.webViewRenderProcess?.terminate()
            }
        }
        runCatching {
            wv.stopLoading()
            wv.settings.javaScriptEnabled = false
            wv.loadUrl("about:blank")
            wv.settings.javaScriptEnabled = true
        }
        if (headlessWebView === wv) {
            headlessWebView = null
        }
        if (activeWebViewRef?.get() === wv) {
            activeWebViewRef = null
        }
        runCatching {
            (wv.parent as? android.view.ViewGroup)?.removeView(wv)
            wv.destroy()
        }
    }

    private suspend fun evalRawOn(wv: WebView, code: String, timeoutMs: Long = 10_000): String = withContext(Dispatchers.Main) {
        // url can briefly be null during history navigation. Loading a blank
        // page here cancelled that navigation and created a fresh history entry.
        val deferred = CompletableDeferred<String>()
        wv.evaluateJavascript(code) { result ->
            deferred.complete(result ?: "null")
        }
        val res = withTimeoutOrNull(timeoutMs) {
            deferred.await()
        }
        if (res == null) {
            unwedgeWebView(wv)
            throw IllegalStateException("JavaScript execution timed out after ${timeoutMs}ms (infinite loop or hang). Render process terminated.")
        }
        res
    }

    private suspend fun evalRaw(code: String): String = withContext(Dispatchers.Main) {
        val view = getOrCreateWebView()
        val hidden = !view.isAttachedToWindow || !view.isShown || view.windowVisibility != View.VISIBLE
        evalRawOn(view, "window.__aetherSurfaceHidden=$hidden;\n" + HIDDEN_SCROLL_SCRIPT)
        evalRawOn(view, code)
    }

    /** Ask Android to resolve the user's browser without impersonating the shell package. */
    suspend fun openExternal(url: String) = withContext(Dispatchers.Main) {
        val uri = android.net.Uri.parse(url)
        require(uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()) {
            "Use an absolute http or https URL"
        }
        appContext.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
            .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private var readCaptureHost: WeakReference<android.view.ViewGroup>? = null

    /** Chat can render a public page behind its own UI, without a workspace write or app screenshot. */
    fun bindReadCaptureHost(host: android.view.ViewGroup) { readCaptureHost = WeakReference(host) }
    fun unbindReadCaptureHost(host: android.view.ViewGroup) {
        if (readCaptureHost?.get() === host) readCaptureHost = null
    }

    internal suspend fun captureReadPage(fullPage: Boolean): BrowserPageCapture = withContext(Dispatchers.Main) {
        val view = getOrCreateWebView()
        val host = readCaptureHost?.get()
        val needsHost = view.parent == null
        if (needsHost) check(host != null && host.isAttachedToWindow && host.isShown && host.hasWindowFocus()) {
            "Keep the unlocked app visible to capture a rendered page. No screenshot was captured."
        }
        val oldWidth = view.width.coerceAtLeast(1)
        val oldHeight = view.height.coerceAtLeast(1)
        val oldLayer = view.layerType
        val oldAccessibility = view.importantForAccessibility
        val oldFocusable = view.isFocusable
        val oldTouchFocusable = view.isFocusableInTouchMode
        val oldPreRaster = view.settings.offscreenPreRaster
        val oldParams = view.layoutParams
        val width = oldWidth.coerceIn(320, 1440)
        var height = oldHeight.coerceIn(320, 2560)
        var fullHeight = height
        try {
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            view.isFocusable = false; view.isFocusableInTouchMode = false
            view.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            view.settings.offscreenPreRaster = true
            // Index zero puts this page below the Compose content, never over the conversation.
            if (needsHost) host!!.addView(view, 0, android.widget.FrameLayout.LayoutParams(width, height))
            requireVisibleCapture(view)
            evalRawOn(view, "window.__aetherSurfaceHidden=false; window.scrollTo(0,0);")
            view.scrollTo(0, 0)
            if (fullPage) {
                val raw = evalRawOn(view, "Math.ceil(Math.max(document.body ? document.body.scrollHeight : 0, document.documentElement.scrollHeight) * (window.devicePixelRatio || 1))")
                fullHeight = raw.toDoubleOrNull()?.toInt()?.coerceAtLeast(height) ?: height
                height = fullHeight.coerceAtMost(minOf(8192, 8_000_000 / width))
            }
            if (needsHost) view.layoutParams = android.widget.FrameLayout.LayoutParams(width, height)
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            awaitCaptureFrame(view, visibleImagesOnly = true)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(android.graphics.Color.WHITE)
                view.draw(canvas)
                // A detached/blank compositor frame is a capture failure, never visual evidence.
                val sample = Bitmap.createScaledBitmap(bitmap, 64, 64, true)
                val colors = IntArray(64 * 64)
                sample.getPixels(colors, 0, 64, 0, 0, 64, 64); sample.recycle()
                check(colors.any { it != colors[0] }) { "The browser produced an empty frame. No screenshot was attached." }
                val sourceUrl = view.url.orEmpty()
                val caption = "${if (fullPage) "Full-page" else "Viewport"} screenshot: ${view.title.orEmpty()}"
                val ref = withContext(Dispatchers.IO) { imageStore.savePageCapture(bitmap, sourceUrl, caption) }
                BrowserPageCapture(ref, fullPage, fullPage && fullHeight > height)
            } finally { bitmap.recycle() }
        } finally {
            if (needsHost) (view.parent as? android.view.ViewGroup)?.removeView(view)
            if (oldParams != null) view.layoutParams = oldParams
            view.measure(View.MeasureSpec.makeMeasureSpec(oldWidth, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(oldHeight, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, oldWidth, oldHeight)
            view.setLayerType(oldLayer, null)
            view.settings.offscreenPreRaster = oldPreRaster
            view.importantForAccessibility = oldAccessibility
            view.isFocusable = oldFocusable; view.isFocusableInTouchMode = oldTouchFocusable
        }
    }

    private fun requireVisibleCapture(view: WebView) {
        check(view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE) {
            "The page is in the browser preview, which is not drawn while Aether is in the background. Retry when Aether is on screen or the preview is closed. No image was captured."
        }
    }

    private suspend fun awaitCaptureFrame(view: WebView, visibleImagesOnly: Boolean = false) {
        requireVisibleCapture(view)
        val ready = withTimeoutOrNull(5_000) {
            while (isActive) {
                requireVisibleCapture(view)
                val raw = evalRawOn(view, """
                    (function(){return document.visibilityState === 'visible' && document.readyState === 'complete' &&
                      (!document.fonts || document.fonts.status === 'loaded') &&
                      Array.from(document.images).every(function(i){
                        if (i.complete) return true;
                        var r=i.getBoundingClientRect();
                        return $visibleImagesOnly && (r.bottom <= 0 || r.top >= window.innerHeight || r.right <= 0 || r.left >= window.innerWidth);
                      }) &&
                      (!document.getAnimations || !document.getAnimations().some(function(a){
                        var t=a.effect && a.effect.getComputedTiming();
                        return a.playState === 'running' && t && isFinite(t.endTime);
                      }));})()
                """.trimIndent())
                if (raw == "true") return@withTimeoutOrNull true
                delay(100)
            }
            false
        } == true
        check(ready) { "Page is hidden, loading, or still animating. Wait for a visible stable page and retry; no image was captured." }
        val frame = CompletableDeferred<Unit>()
        view.postVisualStateCallback(System.nanoTime(), object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) { frame.complete(Unit) }
        })
        check(withTimeoutOrNull(2_000) { frame.await(); true } == true) {
            "Browser did not produce a rendered frame. Retry the screenshot; no image was captured."
        }
        requireVisibleCapture(view)
    }

    /**
     * Captures a screenshot of the current page as a JPEG, saves it into the workspace
     * under `.aether/screenshots/{timestamp}.jpg`, and copies it to ImageStore for chat viewing.
     */
    suspend fun screenshot(workspace: WorkspaceFs? = currentWorkspace): BrowserScreenshotResult? = withContext(Dispatchers.Main) {
        val wv = getOrCreateWebView()
        awaitCaptureFrame(wv)
        runCatching {
            val width = wv.width.takeIf { it > 0 } ?: 1080
            val height = wv.height.takeIf { it > 0 } ?: 1920
            if (wv.width <= 0 || wv.height <= 0) {
                wv.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                wv.layout(0, 0, width, height)
            }

            // Query DOM scroll offset and DPR directly on the captured WebView instance
            val (domScrollX, domScrollY, dpr) = runCatching {
                val raw = evalRawOn(
                    wv,
                    "(function(){ try { return JSON.stringify({ " +
                        "x: Number(window.scrollX || window.pageXOffset || 0), " +
                        "y: Number(window.scrollY || window.pageYOffset || 0), " +
                        "dpr: Number(window.devicePixelRatio || 1) " +
                        "}); } catch(e) { return ''; } })()"
                )
                val decoded = decodeJsJson(raw) ?: raw
                val obj = jsJson.parseToJsonElement(decoded).jsonObject
                Triple(
                    obj["x"]?.let { (it as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() } ?: 0.0,
                    obj["y"]?.let { (it as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() } ?: 0.0,
                    obj["dpr"]?.let { (it as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() }?.takeIf { it > 0.0 }
                        ?: appContext.resources.displayMetrics.density.toDouble(),
                )
            }.getOrDefault(
                Triple(0.0, 0.0, appContext.resources.displayMetrics.density.toDouble())
            )

            val (scrollXPx, scrollYPx) = computeScreenshotScrollPixels(domScrollX, domScrollY, dpr)

            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)

            val prevLayer = wv.layerType
            try {
                // Force synchronous software rasterization of current DOM state
                wv.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                val saveCount = canvas.save()
                canvas.translate(-scrollXPx.toFloat(), -scrollYPx.toFloat())
                wv.draw(canvas)
                canvas.restoreToCount(saveCount)
            } finally {
                wv.setLayerType(prevLayer, null)
            }

            val jpegBytes = ByteArrayOutputStream().use { baos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, baos)
                baos.toByteArray()
            }
            bitmap.recycle()

            val filename = formatScreenshotFilename()
            val workspaceRelPath = "$SCREENSHOTS_DIR/$filename"

            // 1. Save directly to active workspace under .aether/screenshots/{timestamp}.jpg
            val targetWs = workspace ?: currentWorkspace
            if (targetWs != null) {
                val node = targetWs.resolve(workspaceRelPath)
                node.writeBytes(jpegBytes)
            }

            // 2. Cache copy into ImageStore dir for chat transcript rendering and vision inspection
            val cachedFile = File(imageStore.imagesDir, filename)
            withContext(Dispatchers.IO) {
                cachedFile.writeBytes(jpegBytes)
            }

            track("screenshot", filename)
            BrowserScreenshotResult(
                filename = filename,
                relPath = workspaceRelPath,
                cachedFile = cachedFile,
                sizeBytes = jpegBytes.size.toLong(),
                mime = "image/jpeg",
            )
        }.onFailure { track("screenshot", "failed: ${it.message.orEmpty().take(60)}", ok = false) }.getOrThrow()
    }

    /**
     * Retrieves recent console logs. Filter by level and/or a substring of the
     * page URL or script source.
     */
    fun getLogs(levelFilter: String? = null, sourceFilter: String? = null, clear: Boolean = false): List<BrowserConsoleLog> = synchronized(logLock) {
        track("logs", buildString {
            append(levelFilter?.uppercase()?.take(12) ?: "all")
            if (!sourceFilter.isNullOrBlank()) append(", src~")
            if (clear) append(", clear")
        })
        var list = if (levelFilter.isNullOrBlank()) {
            consoleLogs.toList()
        } else {
            consoleLogs.filter { it.level.equals(levelFilter, ignoreCase = true) }
        }
        if (!sourceFilter.isNullOrBlank()) {
            list = list.filter {
                it.url.contains(sourceFilter, ignoreCase = true) ||
                        it.source.contains(sourceFilter, ignoreCase = true)
            }
        }
        if (clear) {
            if (levelFilter.isNullOrBlank() && sourceFilter.isNullOrBlank()) {
                consoleLogs.clear()
            } else {
                consoleLogs.removeAll(list.toSet())
            }
        }
        list
    }

    /**
     * Extracts interactive elements, DOM summary, page title, and URL.
     */
    /**
     * Compact read of the page for the agent: the controls it can act on, with
     * their names, values and state, instead of the full DOM index or a
     * hand-written eval for every site. Read-only.
     */
    suspend fun pageSummary(): String {
        track("page", "summary")
        val raw = evalRaw(BrowserPageSummary.SCRIPT)
        return (decodeJsJson(raw) ?: raw).trim()
    }

    suspend fun extractState(): BrowserState {
        val rawJson = evalRaw(DOM_INDEXING_SCRIPT)
        return runCatching {
            val clean = decodeJsJson(rawJson) ?: rawJson
            json.decodeFromString<BrowserState>(clean)
        }.getOrElse {
            BrowserState(
                url = currentUrl().orEmpty(),
                title = "",
                error = "Failed to parse DOM state: ${it.message}",
            )
        }.copy(notices = takeNotices())
    }

    companion object {
        // Hidden WebViews do not advance smooth scroll animations reliably.
        // Keep page behavior intact while visible; normalize only hidden tool actions.
        private val HIDDEN_SCROLL_SCRIPT = """
            (function(){
              if(window.__aetherHiddenScroll){window.__aetherUpdateScroll();return;}
              window.__aetherHiddenScroll=true;
              var style=document.createElement('style');
              style.setAttribute('data-aether-scroll','');
              (document.head || document.documentElement).appendChild(style);
              function hidden(){return document.hidden || window.__aetherSurfaceHidden;}
              function update(){style.textContent=hidden() ? '*{scroll-behavior:auto!important}' : '';}
              window.__aetherUpdateScroll=update;
              document.addEventListener('visibilitychange',update); update();
              function wrap(owner,name){
                var original=owner[name]; if(typeof original!=='function') return;
                owner[name]=function(){
                  var args=Array.prototype.slice.call(arguments);
                  if(hidden()) {
                    if(args[0] && typeof args[0]==='object') args[0]=Object.assign({},args[0],{behavior:'instant'});
                    else if(name==='scrollIntoView') args[0]={block:args[0]===false?'end':'start',behavior:'instant'};
                    else args=[{left:Number(args[0]||0),top:Number(args[1]||0),behavior:'instant'}];
                  }
                  return original.apply(this,args);
                };
              }
              ['scroll','scrollTo','scrollBy'].forEach(function(n){wrap(window,n);wrap(Element.prototype,n);});
              wrap(Element.prototype,'scrollIntoView');
            })();
        """.trimIndent()
        /** Trail entries kept in memory for the WebPreviewSheet activity panel. */
        private const val MAX_TRACK = 50

        private const val MAX_LOGS = 200

        /** Marker returned by eval when the result is a promise being awaited. */
        const val PROMISE_SENTINEL = "__aether_promise__"

        /** How often an action re-checks whether the page has committed/finished. */
        private const val POLL_MS = 100L

        /**
         * Cap on the in-page probe. It is a JS round trip, so a page that
         * answers slowly must not make the poll loop wait on it indefinitely:
         * a missing probe just means the client callbacks decide instead.
         */
        private const val PROBE_TIMEOUT_MS = 3_000L

        /** How long a browser_navigate waits for its document to finish loading. */
        private const val NAVIGATE_TIMEOUT_MS = 20_000L

        /** Redirect-bounce retries in back()/forward() before giving up. */
        private const val MAX_HISTORY_STEPS = 5

        /** The in-page view of a document: where it is, and whether it is done. */
        private val DOCUMENT_PROBE_SCRIPT =
            "(function(){ try { return JSON.stringify({ " +
                "href: String(window.location.href || ''), " +
                "ready: document.readyState === 'complete' }); } catch (e) { return ''; } })()"

        /**
         * Activity counters for a page that changes without navigating. The
         * first probe installs a MutationObserver and wraps fetch/XHR; later
         * probes report the totals, so a caller can wait for the page to go
         * quiet instead of guessing a delay. Install is idempotent and lives in
         * the document, so a navigation starts from zero again.
         */
        internal val QUIET_PROBE_SCRIPT = """
            (function(){
              try {
                var q = window.__aetherQuiet;
                if (!q) {
                  q = { mutations: 0, pending: 0, hashChanges: 0 };
                  window.__aetherQuiet = q;
                  try {
                    var of = window.fetch;
                    if (typeof of === 'function') {
                      window.fetch = function(){
                        q.pending++;
                        var p;
                        try { p = of.apply(this, arguments); }
                        catch (e) { q.pending--; throw e; }
                        try {
                          Promise.resolve(p).then(function(){ q.pending--; }, function(){ q.pending--; });
                        } catch (e) { q.pending--; }
                        return p;
                      };
                    }
                  } catch (e) {}
                  try {
                    var send = XMLHttpRequest.prototype.send;
                    XMLHttpRequest.prototype.send = function(){
                      q.pending++;
                      var x = this;
                      var done = function(){ q.pending--; };
                      try { x.addEventListener('loadend', done, { once: true }); } catch (e) {}
                      try { return send.apply(this, arguments); }
                      catch (e) { q.pending--; throw e; }
                    };
                  } catch (e) {}
                  // A hash router (a router admin page, an SPA) changes the route
                  // with no navigation and sometimes with no DOM mutation.
                  try { window.addEventListener('hashchange', function(){ q.hashChanges++; }); } catch (e) {}
                  try { window.addEventListener('popstate', function(){ q.hashChanges++; }); } catch (e) {}
                }
                if (typeof q.walk !== 'function') {
                  // Every same-origin document is observed, not only the top one:
                  // a page that renders its menu inside a frame would otherwise
                  // look idle while the frame rebuilds itself.
                  q.watch = function(doc){
                    try {
                      if (!doc || doc.__aetherWatched) return;
                      doc.__aetherWatched = true;
                      new MutationObserver(function(){ q.mutations++; })
                        .observe(doc.documentElement || doc,
                          { subtree: true, childList: true, attributes: true, characterData: true });
                    } catch (e) {}
                  };
                  q.walk = function(win, depth){
                    try {
                      q.watch(win.document);
                      var fs = win.frames || [];
                      for (var i = 0; i < fs.length && depth < 4; i++) {
                        try { q.walk(fs[i], depth + 1); } catch (e) {}
                      }
                    } catch (e) {}
                  };
                }
                q.walk(window, 0);
                return JSON.stringify({ ok: true, mutations: q.mutations, pending: q.pending,
                                        hashChanges: q.hashChanges, url: String(window.location.href || ''),
                                        ready: String(document.readyState || '') });
              } catch (e) { return JSON.stringify({ ok: false, error: String(e && e.message || e) }); }
            })()
        """.trimIndent()

        fun computeScreenshotScrollPixels(
            domScrollX: Double,
            domScrollY: Double,
            dpr: Double,
        ): Pair<Int, Int> {
            val safeDpr = if (dpr.isFinite() && dpr > 0.0) dpr else 1.0
            val safeX = if (domScrollX.isFinite()) domScrollX else 0.0
            val safeY = if (domScrollY.isFinite()) domScrollY else 0.0
            return Pair((safeX * safeDpr).roundToInt(), (safeY * safeDpr).roundToInt())
        }

        /**
         * Picks the target for an element action when both an id and a selector
         * were supplied: the SELECTOR wins.
         *
         * An id only means anything for the page state it was indexed from, and
         * ids are reassigned on every DOM read. Passing a stale id together
         * with a selector used to be decided silently in favour of the id,
         * which turned a correct selector call into "Element with id 0 not
         * found" with no way to tell the selector had been ignored (on-device
         * QA, 2026-09-17). A selector is re-resolved in the page, so it is the
         * one to trust; the action result says the id was ignored. Null means
         * neither was supplied and the caller must reject the call.
         */
        fun resolveElementTarget(elementId: Int?, selector: String?, text: String? = null): ElementTarget? {
            val sel = selector?.takeIf { it.isNotBlank() }
            val txt = text?.takeIf { it.isNotBlank() }
            return when {
                sel != null -> ElementTarget(elementId = null, selector = sel)
                txt != null -> ElementTarget(elementId = null, selector = null, text = txt)
                elementId != null -> ElementTarget(elementId = elementId, selector = null)
                else -> null
            }
        }

        /**
         * Page script for one click. Pure, so the action contract (which
         * lookup is used, and how a disabled control is reported) is testable
         * without a WebView.
         */
        fun buildClickJs(target: ElementTarget): String = """
            (function() {
                ${elementLookupJs(target)}
                const __label = (el.tagName || '').toLowerCase() +
                    (el.innerText ? ' "' + String(el.innerText).replace(/\s+/g, ' ').trim().slice(0, 60) + '"' : '');
                el.scrollIntoView({ behavior: 'instant', block: 'center' });
                el.focus();
                // Router and other plain-JS UIs listen for pointer/mouse events,
                // not for Element.click(): dispatch the real sequence first, then
                // the DOM click so both kinds of handler run.
                const __mouse = { bubbles: true, cancelable: true, composed: true, view: window, button: 0, buttons: 1 };
                try { el.dispatchEvent(new PointerEvent('pointerdown', __mouse)); } catch (e) {}
                try { el.dispatchEvent(new MouseEvent('mousedown', __mouse)); } catch (e) {}
                try { el.dispatchEvent(new PointerEvent('pointerup', __mouse)); } catch (e) {}
                try { el.dispatchEvent(new MouseEvent('mouseup', __mouse)); } catch (e) {}
                el.click();
                return { ok: true$DISABLED_WARNING_JS, matched: __label };
            })();
        """.trimIndent()

        /**
         * Page script for a click driven by the caller's own JavaScript.
         *
         * The snippet runs first and may do anything the page needs: find an
         * element by whatever rule the page really uses, open a collapsed menu,
         * or dispatch the site's own handler. What it returns decides the rest:
         * an Element is clicked with the full pointer/mouse/click sequence, a
         * string is treated as a CSS selector for the element to click, and
         * anything else (a snippet that clicked by itself) is left alone. That
         * covers the pages no generic text or selector lookup can address,
         * without the agent having to hand-write the event sequence.
         */
        fun buildJsClickJs(snippet: String): String = """
            (function() {
                let __result = null;
                try {
                    __result = (function(){ $snippet })();
                } catch (e) {
                    return { ok: false, error: 'the js snippet threw: ' + String(e && e.message || e) };
                }
                let el = null;
                if (__result && __result.nodeType === 1) el = __result;
                else if (typeof __result === 'string' && __result.trim()) {
                    try { el = document.querySelector(__result.trim()); } catch (e) { el = null; }
                }
                if (!el) return { ok: true, matched: '(the js snippet ran; it clicked by itself)' };
                const __label = (el.tagName || '').toLowerCase() +
                    (el.innerText ? ' "' + String(el.innerText).replace(/\s+/g, ' ').trim().slice(0, 60) + '"' : '');
                el.scrollIntoView({ behavior: 'instant', block: 'center' });
                el.focus();
                const __mouse = { bubbles: true, cancelable: true, composed: true, view: window, button: 0, buttons: 1 };
                try { el.dispatchEvent(new PointerEvent('pointerdown', __mouse)); } catch (e) {}
                try { el.dispatchEvent(new MouseEvent('mousedown', __mouse)); } catch (e) {}
                try { el.dispatchEvent(new PointerEvent('pointerup', __mouse)); } catch (e) {}
                try { el.dispatchEvent(new MouseEvent('mouseup', __mouse)); } catch (e) {}
                el.click();
                return { ok: true$DISABLED_WARNING_JS, matched: __label };
            })();
        """.trimIndent()

        /**
         * Page script that types [text] into the target. Pure for the same
         * reason as [buildClickJs].
         */
        fun buildTypeJs(target: ElementTarget, text: String, clearFirst: Boolean): String {
            val encodedText = jsJson.encodeToString(text)
            // JSON-encoded so a selector with quotes/backslashes cannot break
            // the generated script.
            val notTextField = jsJson.encodeToString("${target.errorSubject} is a <")
            return """
                (function() {
                    ${elementLookupJs(target)}
                    const tag = (el.tagName || '').toLowerCase();
                    if (tag !== 'input' && tag !== 'textarea' && tag !== 'select' && el.isContentEditable !== true) {
                        return { ok: false, error: $notTextField + tag + ", not a text field." };
                    }
                    el.scrollIntoView({ behavior: 'instant', block: 'center' });
                    el.focus();
                    ${if (clearFirst) "el.value = '';" else ""}
                    el.value = (el.value || '') + $encodedText;
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                    return { ok: true$DISABLED_WARNING_JS };
                })();
            """.trimIndent()
        }

        /** Lookup prologue: selector, then visible text, then id. */
        private fun elementLookupJs(target: ElementTarget): String {
            val wantedText = target.text
            if (target.selector == null && wantedText != null) {
                val literal = jsJson.encodeToString(wantedText)
                val notFound = jsJson.encodeToString(
                    "No element on the page shows the text '$wantedText'. " +
                        "Re-run browser_get_dom to see what the page actually shows.",
                )
                return """
                    const __want = String($literal).replace(/\s+/g, ' ').trim().toLowerCase();
                    const __norm = (s) => String(s == null ? '' : s).replace(/\s+/g, ' ').trim().toLowerCase();
                    // Every same-origin document, frames included: a router UI that
                    // renders its menu inside a frame is invisible to a top-document
                    // query, which is how a real menu item came back "not found".
                    const __docs = (function(){
                      const out = [];
                      const walk = function(win, depth){
                        try {
                          if (!win.document || depth > 4) return;
                          out.push(win.document);
                          const frames = win.frames || [];
                          for (let i = 0; i < frames.length; i++) {
                            try { walk(frames[i], depth + 1); } catch (e) {}
                          }
                        } catch (e) {}
                      };
                      walk(window, 0);
                      return out;
                    })();
                    const __visible = function(node){
                      try {
                        const rect = node.getBoundingClientRect();
                        const view = node.ownerDocument.defaultView;
                        const style = view.getComputedStyle(node);
                        return style.display !== 'none' && style.visibility !== 'hidden' &&
                          (rect.width > 0 || rect.height > 0);
                      } catch (e) { return false; }
                    };
                    const __textOf = function(node){
                      return __norm(node.innerText || node.textContent || '');
                    };
                    const __altOf = function(node){
                      if (!node.getAttribute) return '';
                      return __norm(node.getAttribute('aria-label') || node.getAttribute('title') ||
                        node.getAttribute('value') || node.getAttribute('placeholder') ||
                        node.getAttribute('alt') || '');
                    };
                    let __hit = null, __best = Infinity;
                    const __scan = function(nodes){
                      for (const __c of nodes) {
                        const __own = __textOf(__c);
                        const __other = __altOf(__c);
                        if (!__own && !__other) continue;
                        let __rank = -1;
                        if (__own === __want || __other === __want) __rank = 0;
                        else if (__own.startsWith(__want) || __other.startsWith(__want)) __rank = 1;
                        else if (__own.indexOf(__want) !== -1 || __other.indexOf(__want) !== -1) __rank = 2;
                        if (__rank < 0) continue;
                        // Closest match first, then a visible control, then the
                        // smallest node carrying the text: the control itself, not
                        // the container that holds half the page.
                        const __len = Math.min(__own.length || 9999, __other.length || 9999);
                        const __total = __rank * 10000000 + (__visible(__c) ? 0 : 1000000) + __len;
                        if (__total < __best) { __best = __total; __hit = __c; }
                      }
                    };
                    const __controlSelector = 'a,button,input,select,textarea,summary,label,li,td,th,div,span,p,img,[role],[onclick],[tabindex]';
                    for (const __d of __docs) {
                      if (__hit && __best < 1000000) break;
                      try { __scan(__d.querySelectorAll(__controlSelector)); } catch (e) {}
                    }
                    if (!__hit) {
                      // Last resort: a custom element that carries the text but
                      // matches none of the usual control selectors.
                      for (const __d of __docs) {
                        try { __scan(Array.from(__d.querySelectorAll('*')).slice(0, 8000)); } catch (e) {}
                      }
                    }
                    if (!__hit) return { ok: false, error: $notFound };
                    let __el = __hit;
                    for (let __i = 0; __i < 4; __i++) {
                        const __tag = (__el.tagName || '').toLowerCase();
                        const __role = (__el.getAttribute('role') || '').toLowerCase();
                        if (__tag === 'a' || __tag === 'button' || __tag === 'input' || __tag === 'summary' ||
                            __role === 'button' || __role === 'link' || __role === 'tab' || __role === 'menuitem' ||
                            __el.hasAttribute('onclick')) break;
                        const __parent = __el.parentElement;
                        if (!__parent || __parent === __el.ownerDocument.body) break;
                        __el = __parent;
                    }
                    const el = __el;
                """.trimIndent()
            }
            val selector = target.selector
            if (selector != null) {
                val missing = jsJson.encodeToString(
                    "No element matches selector '$selector'. Re-run browser_get_dom for fresh ids.",
                )
                return "const el = document.querySelector(${jsJson.encodeToString(selector)});\n" +
                    "if (!el) return { ok: false, error: $missing };"
            }
            val missing = jsJson.encodeToString(
                "Element with id ${target.elementId} not found. The page re-rendered; " +
                    "re-run browser_get_dom for fresh ids.",
            )
            return "const el = document.querySelector('[data-aether-id=\"${target.elementId}\"]');\n" +
                "if (!el) return { ok: false, error: $missing };"
        }

        /**
         * Page-script fragment appended to an action's success envelope. A
         * disabled control swallows the interaction by design, so the action
         * used to come back as an ordinary-looking success with nothing
         * changed and the agent retried blind (on-device QA, 2026-09-17). The
         * action is still dispatched normally; only the reporting changes.
         */
        private const val DISABLED_WARNING_JS =
            ", warning: (el.disabled === true || el.getAttribute('aria-disabled') === 'true')" +
                " ? 'element is disabled, so this action most likely did nothing' : null"

        /**
         * Builds the stable URL for a workspace-relative HTML file. Used by
         * both the agent's navigate() and the preview sheet's own load path so
         * both share one origin and one, clean history stack.
         */
        fun localFileUrl(rel: String): String {
            val served = rel.split('/').joinToString("/") { seg ->
                java.net.URLEncoder.encode(seg, "UTF-8")
            }
            return "https://${WorkspacePathHandler.HOST}${WorkspacePathHandler.PATH_PREFIX}$served"
        }

        fun splitLocalTarget(target: String): Pair<String, String> {
            val trimmed = target.trim()
            val queryIdx = trimmed.indexOf('?').takeIf { it >= 0 } ?: trimmed.length
            val hashIdx = trimmed.indexOf('#').takeIf { it >= 0 } ?: trimmed.length
            val splitIdx = minOf(queryIdx, hashIdx)
            val pathPart = trimmed.substring(0, splitIdx)
            val suffix = trimmed.substring(splitIdx)
            return Pair(pathPart, suffix)
        }

        /**
         * Maps a browser_navigate target to a workspace-relative HTML path.
         * Accepts plain names ("index.html"), "./"-relative forms, file:// URIs
         * under the workspace root, and absolute paths under the workspace root
         * (real-directory workspaces only). Returns null for anything it must
         * not rewrite: external URLs, paths outside the workspace, traversal,
         * and non-HTML files. Pure for tests.
         */
        fun normalizeWorkspacePath(target: String, rootPath: String?): String? {
            val (pathOnly, _) = splitLocalTarget(target)
            var rel = pathOnly.removePrefix("file://")
            while (rel.startsWith("./")) rel = rel.substring(2)
            if (rel.startsWith("/")) {
                val root = rootPath?.trimEnd('/') ?: return null
                if (!rel.startsWith("$root/")) return null
                rel = rel.substring(root.length)
            }
            rel = rel.trim().trimStart('/')
            if (rel.isBlank()) return null
            if (!rel.endsWith(".html", true) && !rel.endsWith(".htm", true)) return null
            for (seg in rel.split('/')) {
                if (seg == ".." || seg == "\\") return null
            }
            return rel
        }

        /**
         * Builds the sandboxed eval script for [code]. evaluateJavascript does
         * not await promises, so when the code yields a thenable, its result
         * is staged into window.__aetherAsync ([PROMISE_SENTINEL] signals the
         * Kotlin side to poll) and settled errors still come back as
         * {ok:false, error}. The sync path is unchanged:
         *
         * 1. `eval(code)` first: completion value, so bare trailing
         *    expressions like `2+2` work and side effects run once.
         * 2. On SyntaxError (e.g. an explicit `return` statement, which eval
         *    rejects), retry via `new Function(code)`, which allows `return`.
         * 3. Anything else that throws, including genuine syntax errors (which
         *    fail BOTH passes), comes back as {ok:false, error: message}.
         */
        fun buildEvalJs(code: String): String {
            val literal = jsJson.encodeToString(code)
            return """
                (function() {
                    $STAGE_PROMISE_FN
                    function __stageOf(v) {
                        const staged = __aetherStage(v);
                        return staged === null ? null : JSON.stringify({ ok: true, value: "$PROMISE_SENTINEL" });
                    }
                    try {
                        let __v = eval($literal);
                        const __s = __stageOf(__v);
                        if (__s !== null) return __s;
                        return JSON.stringify({ ok: true, value: __aetherSafe(__v) });
                    } catch (e) {
                        if (e instanceof SyntaxError) {
                            try {
                                const __AsyncFunction = (function() {
                                    try { return Object.getPrototypeOf(async function(){}).constructor; } catch(_) { return null; }
                                })() || Function;
                                const __f = (typeof __AsyncFunction === 'function' && __AsyncFunction !== Function)
                                    ? new __AsyncFunction($literal)
                                    : new Function($literal);
                                const __r = __f.call(window);
                                const __s = __stageOf(__r);
                                if (__s !== null) return __s;
                                return JSON.stringify({ ok: true, value: __aetherSafe(__r) });
                            } catch (e2) {
                                return JSON.stringify({ ok: false, error: String(e2 && e2.message || e2) });
                            }
                        }
                        return JSON.stringify({ ok: false, error: String(e && e.message || e) });
                    }
                })();
            """.trimIndent()
        }

        /**
         * Page-side helper: when [v] is a thenable, park its settlement in
         * window.__aetherAsync and return the envelope string; otherwise
         * null. evaluateJavascript never awaits promises on its own.
         *
         * `__aetherAsyncActive` marks the parking as belonging to THIS
         * document, so the poll can tell "the promise has not settled yet" from
         * "the document that held it is gone".
         */
        private val STAGE_PROMISE_FN = """
            function __aetherSafe(v) {
                try {
                    if (v === undefined || v === null) return null;
                    const t = typeof v;
                    if (t === 'string' || t === 'number' || t === 'boolean') return v;
                    if (t === 'function') return '[function ' + (v.name || 'anonymous') + ']';
                    if (t === 'symbol' || t === 'bigint') return String(v);
                    if (typeof Blob !== 'undefined' && v instanceof Blob) {
                        return { __type: 'Blob', size: v.size, type: String(v.type || '') };
                    }
                    if (typeof ArrayBuffer !== 'undefined' &&
                        (v instanceof ArrayBuffer || ArrayBuffer.isView(v))) {
                        return { __type: 'ArrayBuffer', bytes: v.byteLength || 0 };
                    }
                    if (typeof Element !== 'undefined' && v instanceof Element) {
                        return { __type: 'Element', tag: String(v.tagName || '').toLowerCase(),
                                 html: String(v.outerHTML || '').slice(0, 4000) };
                    }
                    if (typeof Map !== 'undefined' && v instanceof Map) {
                        return { __type: 'Map', entries: Array.from(v.entries()).slice(0, 100) };
                    }
                    if (typeof Set !== 'undefined' && v instanceof Set) {
                        return { __type: 'Set', values: Array.from(v.values()).slice(0, 100) };
                    }
                    const seen = new WeakSet();
                    return JSON.parse(JSON.stringify(v, function(k, val) {
                        if (val && typeof val === 'object') {
                            if (seen.has(val)) return '[circular]';
                            seen.add(val);
                        }
                        if (typeof val === 'function') return '[function]';
                        return val;
                    }));
                } catch (e) {
                    try { return String(v); } catch (e2) { return '[unserializable]'; }
                }
            }
            function __aetherStage(v) {
                // A fetch() result is a Response, and JSON.stringify turns it
                // into {}: read its body instead, so `return fetch(url)` comes
                // back with the status, headers and text (a router's CGI call).
                if (typeof Response !== 'undefined' && v instanceof Response) {
                    window.__aetherAsync = null;
                    window.__aetherAsyncActive = true;
                    Promise.resolve().then(function() { return v.text(); }).then(
                        function(body) {
                            let parsed = body;
                            try { parsed = JSON.parse(body); } catch (e) {}
                            const headers = {};
                            try { v.headers.forEach(function(val, key) { headers[key] = val; }); } catch (e) {}
                            window.__aetherAsync = JSON.stringify({ ok: true, value: {
                                __type: 'Response', status: v.status, ok: v.ok, url: String(v.url || ''),
                                headers: headers, body: __aetherSafe(parsed) } });
                            window.__aetherAsyncActive = false;
                        },
                        function(pe) {
                            window.__aetherAsync = JSON.stringify({ ok: false, error: String(pe && pe.message || pe) });
                            window.__aetherAsyncActive = false;
                        }
                    );
                    return { ok: true, value: "$PROMISE_SENTINEL" };
                }
                if (v !== undefined && v !== null && typeof v.then === 'function') {
                    window.__aetherAsync = null;
                    window.__aetherAsyncActive = true;
                    Promise.resolve(v).then(
                        function(pv) {
                            try {
                                window.__aetherAsync = JSON.stringify({ ok: true, value: __aetherSafe(pv) });
                            } catch (e) {
                                window.__aetherAsync = JSON.stringify({ ok: false, error: String(e && e.message || e) });
                            }
                            window.__aetherAsyncActive = false;
                        },
                        function(pe) {
                            window.__aetherAsync = JSON.stringify({ ok: false, error: String(pe && pe.message || pe) });
                            window.__aetherAsyncActive = false;
                        }
                    );
                    return { ok: true, value: "$PROMISE_SENTINEL" };
                }
                return null;
            }
        """.trimIndent()

        /**
         * Poll script for [BrowserController.awaitStagedPromise]: the settled
         * value once it exists, a still-pending marker while the staging is
         * live in this document, and a clean failure when the document that
         * started the promise is no longer the one running (README: a
         * navigation away is not a pending promise).
         */
        internal val STAGED_PROMISE_PROBE_SCRIPT = """
            (function(){
                try {
                    if (typeof window.__aetherAsync === 'string') return String(window.__aetherAsync);
                    if (window.__aetherAsyncActive !== true) {
                        return JSON.stringify({ ok: false, error: "the page navigated away before the promise settled" });
                    }
                    return JSON.stringify({ ok: true, value: "$PROMISE_SENTINEL" });
                } catch (e) { return JSON.stringify({ ok: false, error: String(e) }); }
            })();
        """.trimIndent()

        private val jsJson = Json { isLenient = true; ignoreUnknownKeys = true }

        /**
         * evaluateJavascript may return a JSON string literal (quoted) when the
         * page code itself returned a string; unwrap that layer.
         */
        fun decodeJsJson(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
                return runCatching { jsJson.decodeFromString<String>(trimmed) }.getOrNull()
            }
            return trimmed.ifEmpty { null }
        }

        /** Parses a sandboxed eval envelope into [BrowserEvalOutcome]. */
        fun parseEvalOutcome(raw: String): BrowserEvalOutcome {
            val decoded = decodeJsJson(raw)
                ?: return BrowserEvalOutcome(false, null, "No result returned from evaluation.")
            return runCatching {
                val obj = jsJson.parseToJsonElement(decoded).jsonObject
                val ok = obj["ok"]?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: false
                if (ok) {
                    val v = obj["value"]
                    val rendered = when {
                        v == null || v is JsonNull -> "null"
                        v is JsonPrimitive -> v.content
                        else -> v.toString()
                    }
                    BrowserEvalOutcome(true, rendered, null)
                } else {
                    val err = obj["error"]?.let { (it as? JsonPrimitive)?.contentOrNull } ?: "Unknown error"
                    BrowserEvalOutcome(false, null, err)
                }
            }.getOrElse {
                // The page returned something non-envelope (raw expression); pass it through as the value.
                BrowserEvalOutcome(true, decoded, null)
            }
        }

        /** Extracts the element an action matched, so the agent sees what it hit. */
        fun parseActionMatched(raw: String): String? {
            val decoded = decodeJsJson(raw) ?: return null
            return runCatching {
                val obj = jsJson.parseToJsonElement(decoded).jsonObject
                obj["matched"]?.let { (it as? JsonPrimitive)?.contentOrNull?.takeIf { m -> m.isNotBlank() } }
            }.getOrNull()
        }

        /** Extracts the error message from a {ok:false,error} action envelope, or null on success. */
        fun parseActionError(raw: String): String? {
            val decoded = decodeJsJson(raw) ?: return "No response from page script."
            return runCatching {
                val obj = jsJson.parseToJsonElement(decoded).jsonObject
                val ok = obj["ok"]?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: false
                if (ok) null
                else obj["error"]?.let { (it as? JsonPrimitive)?.contentOrNull } ?: "Unknown page script failure."
            }.getOrElse { null } // non-envelope result (shouldn't happen) = treat as success
        }

        /**
         * Extracts the warning from a {ok:true,warning} action envelope, or
         * null when the action had nothing to report. Separate from
         * [parseActionError] because the action DID happen: it just most
         * likely had no effect.
         */
        fun parseActionWarning(raw: String): String? {
            val decoded = decodeJsJson(raw) ?: return null
            return runCatching {
                val obj = jsJson.parseToJsonElement(decoded).jsonObject
                val ok = obj["ok"]?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: false
                if (!ok) null
                else obj["warning"]?.let { (it as? JsonPrimitive)?.contentOrNull?.takeIf { w -> w.isNotBlank() } }
            }.getOrNull()
        }

        /**
         * Parses a {ok, hit} predicate envelope: true/false when the condition
         * evaluated, null when the script itself threw.
         */
        fun parsePredicateHit(raw: String): Boolean? {
            val decoded = decodeJsJson(raw) ?: return null
            return runCatching {
                val obj = jsJson.parseToJsonElement(decoded).jsonObject
                val ok = obj["ok"]?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: false
                if (!ok) null
                else obj["hit"]?.let { (it as? JsonPrimitive)?.booleanOrNull } == true
            }.getOrElse { null }
        }

        const val SCREENSHOTS_DIR = ".aether/screenshots"

        /** Generates a screenshot file name formatted with the current timestamp. */
        fun formatScreenshotFilename(timestampMillis: Long = System.currentTimeMillis()): String {
            val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            return "${sdf.format(Date(timestampMillis))}.jpg"
        }

        /**
         * Robust DOM indexing and interactive element extractor script.
         * Assigns `data-aether-id` to clickable and input elements and generates compact summary.
         */
        val DOM_INDEXING_SCRIPT = """
            (function() {
                try {
                    let idCounter = 1;
                    const elements = [];
                    const interactiveSelectors = 'a, button, input, textarea, select, [role="button"], [role="link"], [role="checkbox"], [role="menuitem"], [role="tab"], [tabindex]:not([tabindex="-1"]), [onclick]';

                    const nodes = document.querySelectorAll(interactiveSelectors);
                    nodes.forEach(el => {
                        // Check visibility
                        const rect = el.getBoundingClientRect();
                        const style = window.getComputedStyle(el);
                        const isVisible = style.display !== 'none' &&
                                          style.visibility !== 'hidden' &&
                                          parseFloat(style.opacity || '1') > 0 &&
                                          (rect.width > 0 || rect.height > 0 || el.tagName === 'INPUT');

                        if (isVisible) {
                            const aetherId = idCounter++;
                            el.setAttribute('data-aether-id', String(aetherId));
                            const inViewport = rect.top < window.innerHeight && rect.bottom > 0 &&
                                               rect.left < window.innerWidth && rect.right > 0;
                            const disabled = el.disabled === true || el.getAttribute('aria-disabled') === 'true';

                            elements.push({
                                id: aetherId,
                                tag: el.tagName.toLowerCase(),
                                type: el.getAttribute('type'),
                                name: el.getAttribute('name'),
                                text: (el.innerText || el.textContent || '').trim().substring(0, 100),
                                placeholder: el.getAttribute('placeholder'),
                                ariaLabel: el.getAttribute('aria-label'),
                                role: el.getAttribute('role'),
                                href: el.getAttribute('href'),
                                isVisible: true,
                                isClickable: true,
                                inViewport: inViewport,
                                disabled: disabled
                            });
                        }
                    });

                    // Body readable text extract
                    const bodyText = (document.body ? (document.body.innerText || '') : '')
                        .split('\n')
                        .map(l => l.trim())
                        .filter(l => l.length > 0)
                        .slice(0, 40)
                        .join('\n');

                    return JSON.stringify({
                        url: window.location.href,
                        title: document.title || '',
                        interactiveElements: elements.slice(0, 120),
                        textSummary: bodyText.substring(0, 2000),
                        consoleErrorCount: 0,
                        scrollY: Math.round(window.scrollY || 0),
                        visibility: window.__aetherSurfaceHidden ? 'hidden' : document.visibilityState,
                        documentVisibility: document.visibilityState,
                        hasFocus: document.hasFocus()
                    });
                } catch (e) {
                    return JSON.stringify({
                        url: window.location.href || '',
                        title: document.title || '',
                        interactiveElements: [],
                        textSummary: '',
                        error: String(e)
                    });
                }
            })();
        """.trimIndent()
    }
}
