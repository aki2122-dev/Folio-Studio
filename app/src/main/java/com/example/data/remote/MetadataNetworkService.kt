package com.example.data.remote

import android.util.Xml
import com.example.data.local.OpdsCredentialStore
import com.example.data.model.MetadataCandidate
import com.example.data.model.OpdsFeedEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Real network integrations for:
 * 1. Open Library Search API (metadata & cover lookup)
 * 2. Google Books Public Volumes API (metadata & cover lookup)
 * 3. OPDS 1.2 / Calibre Content Server Atom/XML Feed Parser & EPUB downloader
 *    backed by EncryptedSharedPreferences + OkHttp 401 Basic/Digest Authenticator.
 */
class MetadataNetworkService(
    private val credentialStore: OpdsCredentialStore
) {
    private val publicClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun searchOnlineMetadata(
        title: String,
        author: String = "",
        isbn: String = ""
    ): Result<List<MetadataCandidate>> = withContext(Dispatchers.IO) {
        try {
            val candidates = mutableListOf<MetadataCandidate>()
            candidates += fetchOpenLibrary(title, author, isbn)
            candidates += fetchGoogleBooks(title, author, isbn)
            Result.success(candidates)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun fetchOpenLibrary(title: String, author: String, isbn: String): List<MetadataCandidate> {
        val query = buildString {
            if (isbn.isNotBlank()) {
                append("isbn=").append(URLEncoder.encode(isbn.trim(), "UTF-8"))
            } else {
                append("title=").append(URLEncoder.encode(title.trim(), "UTF-8"))
                if (author.isNotBlank()) {
                    append("&author=").append(URLEncoder.encode(author.trim(), "UTF-8"))
                }
            }
            append("&limit=5")
        }
        val req = Request.Builder()
            .url("https://openlibrary.org/search.json?$query")
            .header("User-Agent", "FolioStudioAndroid/1.0")
            .build()
        return runCatching {
            publicClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string() ?: return emptyList()
                val root = JSONObject(body)
                val docs = root.optJSONArray("docs") ?: return emptyList()
                val out = mutableListOf<MetadataCandidate>()
                for (i in 0 until docs.length()) {
                    val doc = docs.optJSONObject(i) ?: continue
                    val docTitle = doc.optString("title").ifBlank { continue }
                    val authorsJson = doc.optJSONArray("author_name")
                    val authors = buildList {
                        if (authorsJson != null) {
                            for (a in 0 until authorsJson.length()) {
                                authorsJson.optString(a).takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                    }
                    val pubJson = doc.optJSONArray("publisher")
                    val publisher = pubJson?.optString(0)?.takeIf { it.isNotBlank() }
                    val isbnJson = doc.optJSONArray("isbn")
                    val foundIsbn = isbnJson?.optString(0)?.takeIf { it.isNotBlank() }
                    val subjectsJson = doc.optJSONArray("subject")
                    val tags = buildList {
                        if (subjectsJson != null) {
                            for (s in 0 until minOf(subjectsJson.length(), 6)) {
                                subjectsJson.optString(s).takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                    }
                    val coverId = doc.optInt("cover_i", 0)
                    val coverUrl = if (coverId > 0) {
                        "https://covers.openlibrary.org/b/id/$coverId-L.jpg"
                    } else null
                    val langJson = doc.optJSONArray("language")
                    val lang = langJson?.optString(0)?.takeIf { it.isNotBlank() }

                    out += MetadataCandidate(
                        source = "Open Library",
                        title = docTitle,
                        authors = authors,
                        publisher = publisher,
                        isbn = foundIsbn,
                        description = doc.optJSONArray("first_sentence")?.optString(0)?.takeIf { it.isNotBlank() },
                        tags = tags,
                        coverUrl = coverUrl,
                        language = lang
                    )
                }
                out
            }
        }.getOrDefault(emptyList())
    }

    private fun fetchGoogleBooks(title: String, author: String, isbn: String): List<MetadataCandidate> {
        val rawQ = when {
            isbn.isNotBlank() -> "isbn:${isbn.trim()}"
            author.isNotBlank() -> "intitle:${title.trim()}+inauthor:${author.trim()}"
            else -> title.trim()
        }
        val url = "https://www.googleapis.com/books/v1/volumes?q=${URLEncoder.encode(rawQ, "UTF-8")}&maxResults=5"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "FolioStudioAndroid/1.0")
            .build()
        return runCatching {
            publicClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string() ?: return emptyList()
                val root = JSONObject(body)
                val items = root.optJSONArray("items") ?: return emptyList()
                val out = mutableListOf<MetadataCandidate>()
                for (i in 0 until items.length()) {
                    val info = items.optJSONObject(i)?.optJSONObject("volumeInfo") ?: continue
                    val volTitle = info.optString("title").ifBlank { continue }
                    val authorsJson = info.optJSONArray("authors")
                    val authors = buildList {
                        if (authorsJson != null) {
                            for (a in 0 until authorsJson.length()) {
                                authorsJson.optString(a).takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                    }
                    val catsJson = info.optJSONArray("categories")
                    val tags = buildList {
                        if (catsJson != null) {
                            for (c in 0 until minOf(catsJson.length(), 6)) {
                                catsJson.optString(c).takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                    }
                    val idsJson = info.optJSONArray("industryIdentifiers")
                    var foundIsbn: String? = null
                    if (idsJson != null) {
                        for (k in 0 until idsJson.length()) {
                            val obj = idsJson.optJSONObject(k) ?: continue
                            val type = obj.optString("type")
                            if (type == "ISBN_13" || (foundIsbn == null && type == "ISBN_10")) {
                                foundIsbn = obj.optString("identifier").takeIf { it.isNotBlank() }
                            }
                        }
                    }
                    val rawThumb = info.optJSONObject("imageLinks")?.optString("thumbnail")
                    val coverUrl = rawThumb?.replace("http://", "https://")?.takeIf { it.isNotBlank() }

                    out += MetadataCandidate(
                        source = "Google Books",
                        title = volTitle,
                        authors = authors,
                        publisher = info.optString("publisher").takeIf { it.isNotBlank() },
                        isbn = foundIsbn,
                        description = info.optString("description").takeIf { it.isNotBlank() },
                        tags = tags,
                        coverUrl = coverUrl,
                        language = info.optString("language").takeIf { it.isNotBlank() }
                    )
                }
                out
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Fetches and parses an OPDS 1.2 Atom XML feed (Calibre Content Server, Standard Ebooks, etc.)
     * using an OkHttp 401 Authenticator backed by EncryptedSharedPreferences.
     */
    suspend fun fetchOpdsFeed(
        connectionId: String,
        feedUrl: String
    ): Result<List<OpdsFeedEntry>> = withContext(Dispatchers.IO) {
        try {
            val client = buildClientForConnection(connectionId)
            val request = Request.Builder()
                .url(feedUrl)
                .header("Accept", "application/atom+xml, application/xml, text/xml")
                .header("User-Agent", "FolioStudioAndroid/1.0")
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code == 401) {
                    return@withContext Result.failure(
                        IllegalStateException("401 Unauthorized: Update local credentials for this OPDS server.")
                    )
                }
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("OPDS server returned HTTP ${response.code}.")
                    )
                }
                val xml = response.body?.string() ?: ""
                val entries = parseOpdsAtomXml(xml, feedUrl)
                Result.success(entries)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadOpdsEpub(
        connectionId: String?,
        epubUrl: String,
        targetFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val client = if (connectionId != null) buildClientForConnection(connectionId) else publicClient
            val req = Request.Builder()
                .url(epubUrl)
                .header("User-Agent", "FolioStudioAndroid/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Download failed with HTTP ${resp.code}")
                    )
                }
                val body = resp.body ?: return@withContext Result.failure(
                    IllegalStateException("Empty download body")
                )
                targetFile.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output)
                    }
                }
                Result.success(targetFile)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildClientForConnection(connectionId: String): OkHttpClient {
        return publicClient.newBuilder()
            .authenticator(credentialStore.buildAuthenticator(connectionId))
            .build()
    }

    private fun parseOpdsAtomXml(xml: String, baseUrl: String): List<OpdsFeedEntry> {
        val entries = mutableListOf<OpdsFeedEntry>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(xml.reader())

        var inEntry = false
        var inAuthor = false
        var title = ""
        var author = ""
        var summary = ""
        var language: String? = null
        var epubUrl: String? = null
        var coverUrl: String? = null
        val categories = mutableListOf<String>()
        var currentTag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.substringAfter(':').lowercase()
                    currentTag = tag
                    when (tag) {
                        "entry" -> {
                            inEntry = true
                            title = ""
                            author = ""
                            summary = ""
                            language = null
                            epubUrl = null
                            coverUrl = null
                            categories.clear()
                        }
                        "author" -> if (inEntry) inAuthor = true
                        "category" -> if (inEntry) {
                            val label = parser.getAttributeValue(null, "label")
                                ?: parser.getAttributeValue(null, "term")
                            if (!label.isNullOrBlank()) categories += label.trim()
                        }
                        "link" -> if (inEntry) {
                            val href = parser.getAttributeValue(null, "href").orEmpty()
                            val type = parser.getAttributeValue(null, "type").orEmpty()
                            val rel = parser.getAttributeValue(null, "rel").orEmpty()
                            if (href.isNotBlank()) {
                                val resolved = resolveUrl(baseUrl, href)
                                if (type.contains("epub+zip", ignoreCase = true) ||
                                    href.endsWith(".epub", ignoreCase = true)
                                ) {
                                    if (epubUrl == null) epubUrl = resolved
                                } else if (rel.contains("image", ignoreCase = true) ||
                                    rel.contains("thumbnail", ignoreCase = true) ||
                                    type.startsWith("image/", ignoreCase = true)
                                ) {
                                    if (coverUrl == null) coverUrl = resolved
                                }
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (inEntry && text.isNotEmpty()) {
                        when {
                            inAuthor && currentTag == "name" -> {
                                author = if (author.isBlank()) text else "$author, $text"
                            }
                            currentTag == "title" -> if (title.isBlank()) title = text
                            currentTag == "summary" || currentTag == "content" -> {
                                if (summary.isBlank()) summary = text.replace(Regex("<[^>]+>"), "").trim()
                            }
                            currentTag == "language" -> language = text
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name.substringAfter(':').lowercase()
                    if (tag == "author") inAuthor = false
                    if (tag == "entry" && inEntry) {
                        inEntry = false
                        if (title.isNotBlank()) {
                            entries += OpdsFeedEntry(
                                title = title,
                                author = author.ifBlank { "Unknown Author" },
                                summary = summary,
                                epubDownloadUrl = epubUrl,
                                coverUrl = coverUrl,
                                categories = categories.distinct(),
                                language = language
                            )
                        }
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }
        return entries
    }

    private fun resolveUrl(baseUrl: String, href: String): String {
        return runCatching {
            URI(baseUrl).resolve(href).toString()
        }.getOrDefault(href)
    }
}
