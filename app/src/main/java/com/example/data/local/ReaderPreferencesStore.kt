package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.readerDataStore: DataStore<Preferences> by preferencesDataStore(name = "folio_reader_prefs")

enum class ReaderTheme(
    val label: String,
    val bgHex: String,
    val fgHex: String,
    val linkHex: String,
    val surfaceColorValue: Long,
    val onSurfaceColorValue: Long,
    val accentColorValue: Long
) {
    LIGHT(
        label = "Paper",
        bgHex = "#FAF8F4",
        fgHex = "#1E1B18",
        linkHex = "#A64B2A",
        surfaceColorValue = 0xFFFAF8F4,
        onSurfaceColorValue = 0xFF1E1B18,
        accentColorValue = 0xFFA64B2A
    ),
    SEPIA(
        label = "Sepia",
        bgHex = "#F4ECD8",
        fgHex = "#3B2E1E",
        linkHex = "#8B4513",
        surfaceColorValue = 0xFFF4ECD8,
        onSurfaceColorValue = 0xFF3B2E1E,
        accentColorValue = 0xFF8B4513
    ),
    FOREST(
        label = "Forest",
        bgHex = "#16241C",
        fgHex = "#DCE8DD",
        linkHex = "#7AC79A",
        surfaceColorValue = 0xFF16241C,
        onSurfaceColorValue = 0xFFDCE8DD,
        accentColorValue = 0xFF7AC79A
    ),
    CHARCOAL(
        label = "Slate",
        bgHex = "#22252A",
        fgHex = "#E4E6EB",
        linkHex = "#82B1FF",
        surfaceColorValue = 0xFF22252A,
        onSurfaceColorValue = 0xFFE4E6EB,
        accentColorValue = 0xFF82B1FF
    ),
    DARK(
        label = "Midnight",
        bgHex = "#0F0F12",
        fgHex = "#DEDEDE",
        linkHex = "#E07A5F",
        surfaceColorValue = 0xFF0F0F12,
        onSurfaceColorValue = 0xFFDEDEDE,
        accentColorValue = 0xFFE07A5F
    );

    companion object {
        fun fromName(name: String?): ReaderTheme =
            entries.firstOrNull { it.name == name } ?: SEPIA
    }
}

enum class ReaderFontFamily(val label: String, val cssValue: String?) {
    PUBLISHER("Publisher", null),
    SERIF("Serif", "Georgia, 'Noto Serif', serif"),
    SANS("Sans", "system-ui, -apple-system, 'Noto Sans', sans-serif"),
    MONO("Mono", "'Courier New', monospace");

    companion object {
        fun fromName(name: String?): ReaderFontFamily =
            entries.firstOrNull { it.name == name } ?: SERIF
    }
}

enum class ReaderTextAlign(val label: String, val cssValue: String) {
    LEFT("Left", "left"),
    JUSTIFY("Justify", "justify");

    companion object {
        fun fromName(name: String?): ReaderTextAlign =
            entries.firstOrNull { it.name == name } ?: JUSTIFY
    }
}

data class ReaderTypographySettings(
    val theme: ReaderTheme = ReaderTheme.SEPIA,
    val fontFamily: ReaderFontFamily = ReaderFontFamily.SERIF,
    val fontSizeSp: Int = 18,
    val lineHeight: Float = 1.6f,
    val horizontalMarginDp: Int = 20,
    val textAlign: ReaderTextAlign = ReaderTextAlign.JUSTIFY,
    val showReaderChromeTipSeen: Boolean = false
)

data class ReaderBookmark(
    val chapterIndex: Int,
    val chapterTitle: String,
    val relativePath: String,
    val createdAtMillis: Long
)

/**
 * Persists BookFlow-inspired reading themes, typography, per-book last chapter,
 * and per-book bookmarks offline via DataStore Preferences.
 */
class ReaderPreferencesStore(private val context: Context) {

    private val keyTheme = stringPreferencesKey("reader_theme")
    private val keyFont = stringPreferencesKey("reader_font_family")
    private val keyFontSize = intPreferencesKey("reader_font_size_sp")
    private val keyLineHeight = floatPreferencesKey("reader_line_height")
    private val keyMargin = intPreferencesKey("reader_margin_dp")
    private val keyAlign = stringPreferencesKey("reader_text_align")
    private val keyTipSeen = booleanPreferencesKey("reader_chrome_tip_seen")

    private fun lastChapterKey(bookId: String) = intPreferencesKey("last_chapter_$bookId")
    private fun bookmarksKey(bookId: String) = stringPreferencesKey("bookmarks_$bookId")

    val settingsFlow: Flow<ReaderTypographySettings> = context.readerDataStore.data.map { prefs ->
        ReaderTypographySettings(
            theme = ReaderTheme.fromName(prefs[keyTheme]),
            fontFamily = ReaderFontFamily.fromName(prefs[keyFont]),
            fontSizeSp = (prefs[keyFontSize] ?: 18).coerceIn(13, 30),
            lineHeight = (prefs[keyLineHeight] ?: 1.6f).coerceIn(1.2f, 2.2f),
            horizontalMarginDp = (prefs[keyMargin] ?: 20).coerceIn(8, 44),
            textAlign = ReaderTextAlign.fromName(prefs[keyAlign]),
            showReaderChromeTipSeen = prefs[keyTipSeen] ?: false
        )
    }

    suspend fun updateSettings(transform: (ReaderTypographySettings) -> ReaderTypographySettings) {
        context.readerDataStore.edit { prefs ->
            val current = ReaderTypographySettings(
                theme = ReaderTheme.fromName(prefs[keyTheme]),
                fontFamily = ReaderFontFamily.fromName(prefs[keyFont]),
                fontSizeSp = (prefs[keyFontSize] ?: 18).coerceIn(13, 30),
                lineHeight = (prefs[keyLineHeight] ?: 1.6f).coerceIn(1.2f, 2.2f),
                horizontalMarginDp = (prefs[keyMargin] ?: 20).coerceIn(8, 44),
                textAlign = ReaderTextAlign.fromName(prefs[keyAlign]),
                showReaderChromeTipSeen = prefs[keyTipSeen] ?: false
            )
            val next = transform(current)
            prefs[keyTheme] = next.theme.name
            prefs[keyFont] = next.fontFamily.name
            prefs[keyFontSize] = next.fontSizeSp.coerceIn(13, 30)
            prefs[keyLineHeight] = next.lineHeight.coerceIn(1.2f, 2.2f)
            prefs[keyMargin] = next.horizontalMarginDp.coerceIn(8, 44)
            prefs[keyAlign] = next.textAlign.name
            prefs[keyTipSeen] = next.showReaderChromeTipSeen
        }
    }

    fun observeLastChapter(bookId: String): Flow<Int> =
        context.readerDataStore.data.map { prefs ->
            (prefs[lastChapterKey(bookId)] ?: 0).coerceAtLeast(0)
        }

    suspend fun saveLastChapter(bookId: String, chapterIndex: Int) {
        context.readerDataStore.edit { prefs ->
            prefs[lastChapterKey(bookId)] = chapterIndex.coerceAtLeast(0)
        }
    }

    fun observeBookmarks(bookId: String): Flow<List<ReaderBookmark>> =
        context.readerDataStore.data.map { prefs ->
            parseBookmarksJson(prefs[bookmarksKey(bookId)])
        }

    suspend fun toggleBookmark(
        bookId: String,
        chapterIndex: Int,
        chapterTitle: String,
        relativePath: String
    ): Boolean {
        var added = false
        context.readerDataStore.edit { prefs ->
            val current = parseBookmarksJson(prefs[bookmarksKey(bookId)]).toMutableList()
            val existingIdx = current.indexOfFirst { it.chapterIndex == chapterIndex }
            if (existingIdx >= 0) {
                current.removeAt(existingIdx)
                added = false
            } else {
                current.add(
                    ReaderBookmark(
                        chapterIndex = chapterIndex,
                        chapterTitle = chapterTitle,
                        relativePath = relativePath,
                        createdAtMillis = System.currentTimeMillis()
                    )
                )
                current.sortBy { it.chapterIndex }
                added = true
            }
            prefs[bookmarksKey(bookId)] = encodeBookmarksJson(current)
        }
        return added
    }

    suspend fun removeBookmark(bookId: String, chapterIndex: Int) {
        context.readerDataStore.edit { prefs ->
            val filtered = parseBookmarksJson(prefs[bookmarksKey(bookId)])
                .filterNot { it.chapterIndex == chapterIndex }
            prefs[bookmarksKey(bookId)] = encodeBookmarksJson(filtered)
        }
    }

    private fun parseBookmarksJson(raw: String?): List<ReaderBookmark> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        ReaderBookmark(
                            chapterIndex = obj.optInt("chapterIndex", 0),
                            chapterTitle = obj.optString("chapterTitle", "Chapter"),
                            relativePath = obj.optString("relativePath", ""),
                            createdAtMillis = obj.optLong("createdAtMillis", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeBookmarksJson(items: List<ReaderBookmark>): String {
        val arr = JSONArray()
        items.forEach { b ->
            arr.put(
                JSONObject().apply {
                    put("chapterIndex", b.chapterIndex)
                    put("chapterTitle", b.chapterTitle)
                    put("relativePath", b.relativePath)
                    put("createdAtMillis", b.createdAtMillis)
                }
            )
        }
        return arr.toString()
    }
}
