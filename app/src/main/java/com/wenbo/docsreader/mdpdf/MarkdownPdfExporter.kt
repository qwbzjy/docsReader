package com.wenbo.docsreader.mdpdf

import android.content.Context
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import com.wenbo.docsreader.DocumentInfo
import com.wenbo.docsreader.ooxml.HtmlShell
import com.wenbo.docsreader.util.MarkdownLoad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 打印用 A4 分辨率（dpi）。 */
private const val PDF_DPI = 300

/** 打印版额外 CSS：分页控制 + 打印友好的字号/行距。 */
private const val PRINT_CSS = """
    body { font-size: 14px; line-height: 1.65; padding: 16mm 14mm; color: #111; }
    h1, h2, h3, h4, h5, h6 { page-break-after: avoid; }
    p, li { page-break-inside: avoid; }
    pre, blockquote, table, img { page-break-inside: avoid; }
    img { max-width: 100%; }
    table { border-collapse: collapse; }
    th, td { border: 1px solid #c7cdd4; padding: 4px 8px; }
    code { background: #f4f5f7; padding: 0 3px; border-radius: 3px; }
    pre code { display: block; padding: 8px 10px; white-space: pre-wrap; }
"""

/**
 * Markdown 导出 PDF：Markdown → HTML → WebView 打印。
 * 走系统打印框架（默认「保存为 PDF」），图片/表格/链接由 WebView 完整渲染。
 */
object MarkdownPdfExporter {

    suspend fun export(ctx: Context, doc: DocumentInfo) {
        val markdown = MarkdownLoad.load(ctx, doc)
        val body = withContext(Dispatchers.Default) { MarkdownToHtml.convert(markdown) }
        val html = HtmlShell.wrap(body, PRINT_CSS, doc.name)
        withContext(Dispatchers.Main) { print(ctx, doc, html) }
    }

    private fun print(ctx: Context, doc: DocumentInfo, html: String) {
        val web = WebView(ctx)
        web.settings.javaScriptEnabled = false
        web.settings.allowFileAccess = true // 读取 TreeResources 改写出的 file:// 图片
        web.setBackgroundColor(0xFFFFFFFF.toInt())

        // createPrintDocumentAdapter 返回的适配器会强持有 WebView，打印期间不会回收
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val v = view ?: return
                // 按打印宽度排一次版，确保分页正确
                val pageWpx = Math.round(PrintAttributes.MediaSize.ISO_A4.widthMils * PDF_DPI / 1000f)
                v.measure(
                    View.MeasureSpec.makeMeasureSpec(pageWpx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                v.layout(0, 0, v.measuredWidth, v.measuredHeight)

                val attrs = PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                    .setResolution(PrintAttributes.Resolution("pdf", "pdf", PDF_DPI, PDF_DPI))
                    .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .build()

                val manager = ctx.getSystemService(Context.PRINT_SERVICE) as PrintManager
                manager.print(doc.name, v.createPrintDocumentAdapter(doc.name), attrs)
            }
        }
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }
}
