package com.wenbo.docsreader

import com.wenbo.docsreader.mdpdf.MarkdownToHtml
import org.junit.Assert.assertTrue
import org.junit.Test

/** Markdown → HTML（转 PDF 前处理，纯 JVM）。 */
class MarkdownToHtmlTest {

    @Test
    fun headingsListsAndCode() {
        val html = MarkdownToHtml.convert("# 标题\n\n- a\n- b\n\n`inline`")
        assertTrue(html.contains("<h1>标题</h1>"))
        assertTrue(html.contains("<li>a</li>"))
        assertTrue(html.contains("<li>b</li>"))
        assertTrue(html.contains("<code>inline</code>"))
    }

    @Test
    fun gfmTable() {
        val html = MarkdownToHtml.convert("| a | b |\n|---|---|\n| 1 | 2 |")
        assertTrue(html.contains("<table>"))
        assertTrue(html.contains("<th>a</th>"))
        assertTrue(html.contains("<td>1</td>"))
        assertTrue(html.contains("<td>2</td>"))
    }

    @Test
    fun strikethrough() {
        val html = MarkdownToHtml.convert("~~删除~~ 普通")
        assertTrue(html.contains("<del>删除</del>"))
        assertTrue(html.contains("普通"))
    }

    @Test
    fun imageAndLink() {
        val html = MarkdownToHtml.convert("![alt](file:///a/b.png)  [链接](https://x.com)")
        assertTrue(html.contains("<img src=\"file:///a/b.png\" alt=\"alt\" />"))
        assertTrue(html.contains("<a href=\"https://x.com\">链接</a>"))
    }

    @Test
    fun rawHtmlIsEscaped() {
        // 转 PDF 的 HTML 不应把 markdown 里的原始 HTML 当标签渲染
        val html = MarkdownToHtml.convert("<script>alert(1)</script>")
        assertTrue(html.contains("&lt;script&gt;"))
        assertTrue(!html.contains("<script>"))
    }
}
