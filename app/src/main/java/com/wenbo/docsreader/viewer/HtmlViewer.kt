package com.wenbo.docsreader.viewer

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.wenbo.docsreader.DocumentInfo
import com.wenbo.docsreader.ui.Load
import com.wenbo.docsreader.ui.rememberLoaded
import com.wenbo.docsreader.util.UriUtil
import com.wenbo.docsreader.util.ZipUtil
import java.io.File
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_HTML_BYTES = 30L * 1024 * 1024 // 30MB 封顶
private const val FILE_ORIGIN = "file://"
private const val PAGE_ERROR_MESSAGE = "页面加载失败，请检查文件是否完整"
private const val LOCAL_ORIGIN = "https://local.docsreader.invalid/"
private const val LOCAL_DOCUMENT_URL = LOCAL_ORIGIN + "index.html"
private const val HTML_MIME = "text/html"
private const val HTML_ENCODING = "utf-8"

private class LoadedHtml(val html: String, val baseUrl: String, val extraFiles: List<File>)

/**
 * 部分机型（实测 MIUI/Android 16 的 WebView 144）会把 vh/vw 视口单位错误解析为 0，
 * 即使 window.innerHeight / visualViewport 正常。使用 100vh 的固定侧边栏会只剩内边距高度。
 * 检测到视口单位异常时，把样式表与内联样式中的 vh/vw/vmin/vmax 换算成 px，并在窗口尺寸变化时重新换算；
 * 正常设备上探测通过后直接退出，不改动任何样式。
 */
private val VIEWPORT_UNIT_FIX = """
(function () {
  if (window.__docsReaderVpFix) return;
  function viewport() {
    return {
      w: window.innerWidth || document.documentElement.clientWidth || 0,
      h: window.innerHeight || document.documentElement.clientHeight || 0
    };
  }
  function probe(prop, unit) {
    var el = document.createElement('div');
    el.style.cssText = 'position:fixed;left:0;top:0;visibility:hidden;' + prop + ':100' + unit;
    (document.body || document.documentElement).appendChild(el);
    var r = el.getBoundingClientRect();
    el.remove();
    return prop === 'width' ? r.width : r.height;
  }
  var vp = viewport();
  if (!vp.w || !vp.h) return;
  var brokenH = Math.abs(probe('height', 'vh') - vp.h) > 2;
  var brokenW = Math.abs(probe('width', 'vw') - vp.w) > 2;
  if (!brokenH && !brokenW) return;
  window.__docsReaderVpFix = true;

  var HAS_UNIT = /(?:\d+\.?\d*|\.\d+)[sld]?(?:vh|vw|vmin|vmax)\b/i;
  var UNIT = /(-?(?:\d+\.?\d*|\.\d+))([sld]?)(vh|vw|vmin|vmax)\b/gi;
  function convert(text) {
    if (!text || !HAS_UNIT.test(text)) return text;
    var cur = viewport();
    return text.replace(UNIT, function (match, num, pre, unit) {
      var u = unit.toLowerCase();
      var base;
      if (u === 'vh') base = cur.h;
      else if (u === 'vw') base = cur.w;
      else if (u === 'vmin') base = Math.min(cur.w, cur.h);
      else base = Math.max(cur.w, cur.h);
      return (parseFloat(num) / 100 * base) + 'px';
    });
  }

  var tracked = [];
  var seen = [];
  var busy = false;

  function trackStyle(decl) {
    if (!decl) return;
    for (var i = 0; i < seen.length; i++) {
      if (seen[i] === decl) return;
    }
    var items = [];
    for (var j = 0; j < decl.length; j++) {
      var name = decl[j];
      var value = decl.getPropertyValue(name);
      if (HAS_UNIT.test(value)) {
        items.push({ name: name, value: value, priority: decl.getPropertyPriority(name) });
      }
    }
    if (items.length) {
      seen.push(decl);
      tracked.push({ style: decl, items: items });
    }
  }
  function collectRules(list) {
    for (var i = 0; i < list.length; i++) {
      var r = list[i];
      try {
        if (r.style && (r.selectorText !== undefined || r.keyText !== undefined)) {
          trackStyle(r.style);
        } else if (r.cssRules && r.cssRules.length) {
          collectRules(r.cssRules);
        }
      } catch (e) {}
    }
  }
  function collectSheet(sheet) {
    if (!sheet) return;
    try { collectRules(sheet.cssRules); } catch (e) {}
  }
  function collectInline(root) {
    var list = [];
    if (root.nodeType === 1 && root.hasAttribute('style')) list.push(root);
    if (root.querySelectorAll) {
      var found = root.querySelectorAll('[style]');
      for (var i = 0; i < found.length; i++) list.push(found[i]);
    }
    for (var j = 0; j < list.length; j++) trackStyle(list[j].style);
  }
  function apply() {
    busy = true;
    for (var i = 0; i < tracked.length; i++) {
      var t = tracked[i];
      for (var j = 0; j < t.items.length; j++) {
        var item = t.items[j];
        try {
          t.style.setProperty(item.name, convert(item.value), item.priority);
        } catch (e) {}
      }
    }
    setTimeout(function () { busy = false; }, 0);
  }

  var sheets = document.styleSheets;
  for (var s = 0; s < sheets.length; s++) collectSheet(sheets[s]);
  collectInline(document.documentElement);
  apply();

  function watchLink(link) {
    if (link.sheet) collectSheet(link.sheet);
    link.addEventListener('load', function () { collectSheet(link.sheet); apply(); });
  }
  function refreshAdded(node) {
    if (node.nodeType !== 1) return;
    var tag = node.tagName;
    if (tag === 'STYLE') {
      collectSheet(node.sheet);
    } else if (tag === 'LINK') {
      watchLink(node);
      return;
    } else {
      collectInline(node);
      if (node.querySelectorAll) {
        var styles = node.querySelectorAll('style');
        for (var i = 0; i < styles.length; i++) collectSheet(styles[i].sheet);
        var links = node.querySelectorAll('link');
        for (var j = 0; j < links.length; j++) watchLink(links[j]);
      }
    }
  }
  if (window.MutationObserver) {
    var mo = new MutationObserver(function (muts) {
      if (busy) return;
      var before = tracked.length;
      for (var i = 0; i < muts.length; i++) {
        var added = muts[i].addedNodes;
        for (var j = 0; j < added.length; j++) refreshAdded(added[j]);
      }
      if (tracked.length !== before) apply();
    });
    mo.observe(document.documentElement, { childList: true, subtree: true });
  }

  var timer = 0;
  function reapply() {
    clearTimeout(timer);
    timer = setTimeout(apply, 120);
  }
  window.addEventListener('resize', reapply);
  window.addEventListener('orientationchange', reapply);
})();
""".trimIndent()

private var activeWebView: WebView? = null

/**
 * HTML 查看器：WebView 渲染。
 * 读取 HTML 内容后用 loadDataWithBaseURL 在本地虚拟 https 源下渲染，
 * 支持内联 CSS/JS、data: 资源和网络资源；相对路径资源请用「打开文件夹」。
 * 支持双指缩放、页内跳转、返回历史和页面自带脚本交互。
 * 注意：WebView 不提供 JavaScript 沙箱隔离，请只打开可信来源的 HTML 文件。
 */
@Composable
fun HtmlViewer(doc: DocumentInfo, onChooseFile: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val load = rememberLoaded(doc.uri) {
        withContext(Dispatchers.IO) { loadHtml(ctx, doc) }
    }
    when (load) {
        Load.Loading -> CenteredMessage {
            CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
        }
        is Load.Failure -> CenteredMessage {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(24.dp),
            ) {
                Text(
                    "无法打开 HTML：${load.message}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                if (onChooseFile != null) {
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = onChooseFile) { Text("重新选择 HTML 文件") }
                }
            }
        }
        is Load.Success -> HtmlWebView(load.value)
    }
}

private fun loadHtml(ctx: Context, doc: DocumentInfo): LoadedHtml {
    val total = UriUtil.size(ctx, doc.uri)
    if (total > MAX_HTML_BYTES) throw IOException("文件过大，请选择不超过 30MB 的 HTML")
    val dir = File(ctx.cacheDir, "html/" + ZipUtil.uriHash(doc.uri))
    ZipUtil.cleanDir(dir)
    if (!dir.mkdirs() && !dir.isDirectory) throw IOException("无法创建 HTML 缓存目录")
    // 文件名去除路径分隔符等非法字符，避免写穿缓存目录
    val safeName = doc.name
        .replace(Regex("[/\\\\:*?\"<>|\\n\\r\\t]"), "_")
        .takeIf { it.isNotBlank() && it != "." && it != ".." }
        ?: "page.html"
    val file = File(dir, safeName)
    val raw = ctx.contentResolver.openInputStream(doc.uri)?.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var copied = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            copied += n
            if (copied > MAX_HTML_BYTES) {
                throw IOException("文件过大，请选择不超过 30MB 的 HTML")
            }
            out.write(buf, 0, n)
        }
        out.toByteArray()
    } ?: throw IOException("无法打开文件流")
    if (raw.isEmpty()) throw IOException("HTML 文件为空")
    val html = UriUtil.decodeSmart(raw)
    val sample = html.take(4096).lowercase()
    val looksHtml = sample.contains("<html") || sample.contains("<!doctype html") ||
        sample.contains("<head") || sample.contains("<body") || sample.contains("<div") ||
        sample.contains("<p>") || sample.contains("<p ") || sample.contains("<meta") ||
        sample.contains("<title") || sample.contains("<h1") || sample.contains("<!--") ||
        sample.contains("<script") || sample.contains("<table")
    if (!looksHtml) throw IOException("文件内容不是有效的 HTML 页面")
    // 保留一份缓存文件用于本地资源拦截和相对路径。
    file.writeBytes(raw)
    val extraFiles = dir.listFiles()?.filter { it.isFile && it != file }.orEmpty()
    return LoadedHtml(html, LOCAL_ORIGIN, extraFiles)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun HtmlWebView(loaded: LoadedHtml) {
    val ctx = LocalContext.current
    var canGoBack by remember(loaded) { mutableStateOf(false) }
    var loadFailed by remember(loaded) { mutableStateOf(false) }
    BackHandler(enabled = canGoBack) {
        activeWebView?.takeIf { it.canGoBack() }?.goBack()
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                WebView(c).apply {
                    activeWebView = this
                    setBackgroundColor(0xFFFFFFFF.toInt())
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        javaScriptCanOpenWindowsAutomatically = false
                        setSupportMultipleWindows(false)
                        builtInZoomControls = true
                        displayZoomControls = false
                        setSupportZoom(true)
                        textZoom = 100
                    }
                    CookieManager.getInstance().setAcceptCookie(false)
                    settings.userAgentString = "${settings.userAgentString} DocsReader/1.0"
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): android.webkit.WebResourceResponse? = null

                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest,
                        ): Boolean = handleNavigation(c, request.url)

                        @Deprecated("Deprecated in Java")
                        override fun shouldOverrideUrlLoading(view: WebView?, raw: String?): Boolean {
                            val target = raw?.let(Uri::parse) ?: return true
                            return handleNavigation(c, target)
                        }

                        override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: android.graphics.Bitmap?) {
                            loadFailed = false
                        }

                        override fun onPageFinished(view: WebView?, pageUrl: String?) {
                            canGoBack = view?.canGoBack() == true
                            view?.evaluateJavascript(VIEWPORT_UNIT_FIX, null)
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: android.webkit.WebResourceError?,
                        ) {
                            if (request?.isForMainFrame == true) loadFailed = true
                        }
                    }
                }
            },
            update = { web ->
                val key = loaded.html.length.toString() + ":" + loaded.baseUrl
                if (web.tag != key) {
                    activeWebView = web
                    canGoBack = false
                    loadFailed = false
                    web.tag = key
                    web.loadDataWithBaseURL(loaded.baseUrl, loaded.html, HTML_MIME, HTML_ENCODING, null)
                }
            },
            onRelease = { web ->
                if (activeWebView === web) activeWebView = null
                web.stopLoading()
                web.destroy()
            },
        )
        if (loadFailed) {
            CenteredMessage {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        PAGE_ERROR_MESSAGE,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            }
        }
    }
}

/**
 * 根页面和同目录相对资源经本地虚拟 https 域名提供；固定合成层和脚本在非 file:// 页面里表现正常。
 * 绝对 file:// 与为空的本地请求不应暴露其他应用数据。
 */
private fun serveLocalResource(
    target: Uri?,
    cacheDir: File?,
): android.webkit.WebResourceResponse? {
    if (target == null || cacheDir == null) return null
    val origin = target.toString()
    if (!origin.startsWith(LOCAL_ORIGIN)) return null
    val relative = origin.removePrefix(LOCAL_ORIGIN)
        .substringBefore('#')
        .substringBefore('?')
    val decoded = runCatching {
        java.net.URLDecoder.decode(relative.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(relative)
    // 虚拟域名的根路径 / 直接返回源 HTML；其余路径按缓存目录内相对文件提供。
    if (decoded.isEmpty() || decoded.equals("index.html", ignoreCase = true)) {
        val entry = cacheDir.listFiles()?.firstOrNull { it.isFile && it.extension.lowercase() in setOf("html", "htm") }
            ?: return android.webkit.WebResourceResponse(
                "text/plain", "utf-8", 404, "Not Found", emptyMap(),
                java.io.ByteArrayInputStream(ByteArray(0)),
            )
        return android.webkit.WebResourceResponse(
            "text/html", "utf-8", 200, "OK", mapOf("Cache-Control" to "no-store"), entry.inputStream(),
        )
    }
    val file = File(cacheDir, decoded).canonicalFile
    val root = cacheDir.canonicalFile
    val inside = file.path == root.path || file.path.startsWith(root.path + File.separator)
    if (!inside || !file.isFile) {
        return android.webkit.WebResourceResponse(
            "text/plain", "utf-8", 404, "Not Found",
            emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)),
        )
    }
    val mime = android.webkit.MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"
    return android.webkit.WebResourceResponse(
        mime, if (mime.startsWith("text/") || mime.contains("javascript")) "utf-8" else null,
        200, "OK", emptyMap(), file.inputStream(),
    )
}

/** 处理页面内链接：同文档锚点、同目录本地资源在 WebView 内打开；外部链接交给系统浏览器。 */
private fun handleNavigation(ctx: Context, target: Uri): Boolean {
    val raw = target.toString()
    when (target.scheme?.lowercase()) {
        null, "", "file" -> {
            if (target.scheme.isNullOrEmpty() || raw.startsWith("#")) return false
            showToast(ctx, "不支持打开本地文件链接")
            return true
        }
        "https" -> {
            if (raw.startsWith(LOCAL_ORIGIN)) return false
            openExternal(ctx, target)
            return true
        }
        "http" -> {
            openExternal(ctx, target)
            return true
        }
        "mailto", "tel", "sms" -> {
            openExternal(ctx, target)
            return true
        }
        else -> {
            showToast(ctx, "不支持打开 ${target.scheme} 链接")
            return true
        }
    }
}

internal fun isWithinDirectory(current: File, target: File): Boolean {
    val currentDir = current.parentFile?.canonicalPath ?: return false
    val targetDir = target.parentFile?.canonicalPath ?: return false
    return targetDir == currentDir || targetDir.startsWith(currentDir + File.separator)
}

private fun parseFileUri(uri: Uri): File? = runCatching {
    val raw = uri.toString()
    if (!raw.startsWith(FILE_ORIGIN)) return null
    val path = URI(raw).path ?: return null
    File(path)
}.getOrNull()

private fun openExternal(ctx: Context, target: Uri) {
    val intent = Intent(Intent.ACTION_VIEW, target).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { ctx.startActivity(intent) }.onFailure {
        showToast(ctx, "没有可打开该链接的应用")
    }
}

private fun showToast(ctx: Context, message: String) {
    Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
}

@Composable
private fun CenteredMessage(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}
