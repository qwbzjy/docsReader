package com.wenbo.docsreader.mdpdf

import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer

/**
 * Markdown → HTML 正文（不含 <html>/<head>），供 WebView 渲染后转 PDF 使用。
 * 与查看器（Markwon）的渲染能力尽量对齐：表格、删除线、图片、链接、代码块、列表。
 */
object MarkdownToHtml {

    private val extensions = listOf(TablesExtension.create(), StrikethroughExtension.create())

    private val parser: Parser = Parser.builder()
        .extensions(extensions)
        .build()

    private val renderer: HtmlRenderer = HtmlRenderer.builder()
        .extensions(extensions)
        .escapeHtml(true) // 不把 markdown 中的原始 HTML 当 HTML 渲染，避免注入
        .build()

    fun convert(markdown: String): String = renderer.render(parser.parse(markdown))
}
