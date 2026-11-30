package com.example.engine.epub

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.net.URLDecoder

object WorkspaceWebViewHelper {

    const val VIRTUAL_HOST = "appassets.androidplatform.net"

    fun buildVirtualUrl(relativePath: String, revision: Int = 0): String {
        val clean = relativePath.trimStart('/')
        return "https://$VIRTUAL_HOST/workspace/$clean?rev=$revision"
    }

    fun configureAndAttachClient(
        webView: WebView,
        workspaceDir: File,
        injectedCssProvider: (() -> String?)? = null,
        onInternalLinkClicked: ((relativePath: String) -> Unit)? = null
    ) {
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler(
                "/workspace/",
                WorkspacePathHandler(workspaceDir, injectedCssProvider)
            )
            .build()

        webView.settings.apply {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            loadsImagesAutomatically = true
            blockNetworkImage = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            defaultTextEncodingName = "UTF-8"
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val url = request.url
                if (!url.host.equals(VIRTUAL_HOST, ignoreCase = true)) {
                    // Block all external network traffic inside sandboxed preview/reader
                    return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
                val cleanUri = Uri.Builder()
                    .scheme(url.scheme)
                    .authority(url.authority)
                    .encodedPath(url.encodedPath)
                    .build()
                return assetLoader.shouldInterceptRequest(cleanUri)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return true
                if (!url.host.equals(VIRTUAL_HOST, ignoreCase = true)) {
                    return true
                }
                val path = url.path.orEmpty().removePrefix("/workspace/").trimStart('/')
                if (onInternalLinkClicked != null && path.isNotBlank()) {
                    val lower = path.substringBefore('#').lowercase()
                    if (lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm")) {
                        onInternalLinkClicked(path.substringBefore('#'))
                        return true
                    }
                }
                return false
            }
        }
    }

    private class WorkspacePathHandler(
        private val workspaceDir: File,
        private val injectedCssProvider: (() -> String?)?
    ) : WebViewAssetLoader.PathHandler {

        override fun handle(path: String): WebResourceResponse? {
            if (!workspaceDir.exists()) return null
            val decodedRel = runCatching {
                URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
            }.getOrDefault(path).trimStart('/')

            val file = resolveWorkspaceFileSafely(workspaceDir, decodedRel) ?: return null
            if (!file.exists() || !file.isFile) return null

            val ext = file.extension.lowercase()
            val mime = mimeTypeForExtension(ext)
            val isText = ext in setOf("xhtml", "html", "htm", "css", "svg", "xml", "ncx", "opf")

            if (ext in setOf("xhtml", "html", "htm") && injectedCssProvider != null) {
                val css = injectedCssProvider.invoke()
                if (!css.isNullOrBlank()) {
                    val rawText = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
                    val styled = injectCssInMemory(rawText, css)
                    return WebResourceResponse(
                        mime,
                        "UTF-8",
                        ByteArrayInputStream(styled.toByteArray(Charsets.UTF_8))
                    )
                }
            }

            return runCatching {
                WebResourceResponse(
                    mime,
                    if (isText) "UTF-8" else null,
                    FileInputStream(file)
                )
            }.getOrNull()
        }

        private fun resolveWorkspaceFileSafely(root: File, relPath: String): File? {
            val direct = runCatching { EpubEngine.safeResolve(root, relPath) }.getOrNull()
            if (direct != null && direct.exists() && direct.isFile) return direct

            // Case-insensitive fallback inside root for EPUBs with mismatched link casing
            val canonicalRoot = root.canonicalPath
            val matched = root.walkTopDown().firstOrNull { f ->
                if (!f.isFile) return@firstOrNull false
                val rel = f.canonicalPath.removePrefix(canonicalRoot).trimStart(File.separatorChar).replace(File.separatorChar, '/')
                rel.equals(relPath, ignoreCase = true)
            } ?: return direct

            return runCatching {
                val rel = matched.canonicalPath.removePrefix(canonicalRoot).trimStart(File.separatorChar).replace(File.separatorChar, '/')
                EpubEngine.safeResolve(root, rel)
            }.getOrNull()
        }

        private fun injectCssInMemory(markup: String, css: String): String {
            // Keep CSS strictly valid for application/xhtml+xml using CDATA-free safe CSS
            val safeCss = css.replace("<", "").replace(">", "").replace("&", "")
            val styleBlock = "<style id=\"folio-studio-runtime-style\">$safeCss</style>"
            return when {
                markup.contains("</head>", ignoreCase = true) -> {
                    markup.replaceFirst(Regex("</head>", RegexOption.IGNORE_CASE), "$styleBlock\n</head>")
                }
                markup.contains("<body", ignoreCase = true) -> {
                    markup.replaceFirst(Regex("<body", RegexOption.IGNORE_CASE), "<head>$styleBlock</head><body")
                }
                else -> "$styleBlock\n$markup"
            }
        }

        private fun mimeTypeForExtension(ext: String): String = when (ext) {
            "xhtml" -> "application/xhtml+xml"
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "xml", "ncx", "opf" -> "application/xml"
            else -> "application/octet-stream"
        }
    }
}
