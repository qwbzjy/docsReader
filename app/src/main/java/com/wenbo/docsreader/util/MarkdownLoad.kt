package com.wenbo.docsreader.util

import android.content.Context
import com.wenbo.docsreader.DocumentInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 读取 markdown 正文并把相对路径图片改写为 file:// 缓存路径（查看与转 PDF 共用）。 */
object MarkdownLoad {

    private const val MAX_BYTES = 4L * 1024 * 1024

    suspend fun load(ctx: Context, doc: DocumentInfo): String = withContext(Dispatchers.IO) {
        val text = UriUtil.decodeSmart(UriUtil.readBytes(ctx, doc.uri, MAX_BYTES))
        TreeResources.rewriteMarkdown(ctx, text, doc.treeUri, doc.uri, ZipUtil.uriHash(doc.uri))
    }
}
