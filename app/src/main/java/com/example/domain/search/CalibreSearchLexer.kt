package com.example.domain.search

import com.example.data.model.BookItem

enum class CompareOp { EQ, GT, GTE, LT, LTE }

sealed interface SearchToken {
    val negated: Boolean

    data class FreeText(
        val value: String,
        override val negated: Boolean = false
    ) : SearchToken

    data class FieldMatch(
        val field: String,
        val value: String,
        override val negated: Boolean = false
    ) : SearchToken

    data class NumericComparison(
        val field: String,
        val op: CompareOp,
        val target: Double,
        override val negated: Boolean = false
    ) : SearchToken
}

/**
 * Quoted Calibre-style query lexer & evaluator supporting:
 * - Quoted multi-word tokens: author:"Ursula K. Le Guin", tag:"sci-fi"
 * - Comparison operators: rating:>=4, rating:<3, words:>50000, chapters:>=5
 * - Negation prefix: -tag:draft, -status:cloud
 * - Field aliases: author:, authors:, tag:, tags:, series:, title:, shelf:, format:, status:, rating:, isbn:, publisher:
 */
object CalibreSearchLexer {

    fun tokenize(rawQuery: String): List<SearchToken> {
        val tokens = mutableListOf<SearchToken>()
        val input = rawQuery.trim()
        if (input.isEmpty()) return emptyList()

        var i = 0
        val n = input.length

        while (i < n) {
            while (i < n && input[i].isWhitespace()) i++
            if (i >= n) break

            var negated = false
            if (input[i] == '-' && i + 1 < n && !input[i + 1].isWhitespace()) {
                negated = true
                i++
            }

            // Read first segment up to whitespace or ':' (handling leading quote)
            if (input[i] == '"') {
                val (quoted, nextIdx) = readQuoted(input, i)
                i = nextIdx
                if (quoted.isNotBlank()) {
                    tokens += SearchToken.FreeText(quoted, negated)
                }
                continue
            }

            val start = i
            while (i < n && !input[i].isWhitespace() && input[i] != ':') {
                i++
            }
            val head = input.substring(start, i)

            if (i < n && input[i] == ':') {
                i++ // consume ':'
                val field = head.lowercase()
                if (i >= n || input[i].isWhitespace()) {
                    if (head.isNotBlank()) {
                        tokens += SearchToken.FreeText("$head:", negated)
                    }
                    continue
                }

                val value: String = if (input[i] == '"') {
                    val (quoted, nextIdx) = readQuoted(input, i)
                    i = nextIdx
                    quoted
                } else {
                    val vStart = i
                    while (i < n && !input[i].isWhitespace()) {
                        i++
                    }
                    input.substring(vStart, i)
                }

                if (value.isNotEmpty()) {
                    val numeric = parseNumericToken(field, value, negated)
                    if (numeric != null) {
                        tokens += numeric
                    } else {
                        tokens += SearchToken.FieldMatch(field, value, negated)
                    }
                }
            } else {
                if (head.isNotBlank()) {
                    tokens += SearchToken.FreeText(head, negated)
                }
            }
        }
        return tokens
    }

    private fun readQuoted(input: String, startQuoteIdx: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = startQuoteIdx + 1
        val n = input.length
        while (i < n) {
            val ch = input[i]
            if (ch == '\\' && i + 1 < n) {
                sb.append(input[i + 1])
                i += 2
            } else if (ch == '"') {
                i++
                break
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString() to i
    }

    private fun parseNumericToken(
        field: String,
        rawValue: String,
        negated: Boolean
    ): SearchToken.NumericComparison? {
        if (field !in setOf("rating", "words", "wordcount", "chapters", "progress")) {
            return null
        }
        val (op, numStr) = when {
            rawValue.startsWith(">=") -> CompareOp.GTE to rawValue.drop(2)
            rawValue.startsWith("<=") -> CompareOp.LTE to rawValue.drop(2)
            rawValue.startsWith(">") -> CompareOp.GT to rawValue.drop(1)
            rawValue.startsWith("<") -> CompareOp.LT to rawValue.drop(1)
            rawValue.startsWith("=") -> CompareOp.EQ to rawValue.drop(1)
            else -> CompareOp.EQ to rawValue
        }
        val target = numStr.toDoubleOrNull() ?: return null
        return SearchToken.NumericComparison(field, op, target, negated)
    }

    fun filterBooks(books: List<BookItem>, rawQuery: String): List<BookItem> {
        val tokens = tokenize(rawQuery)
        if (tokens.isEmpty()) return books
        return books.filter { book -> tokens.all { token -> matches(book, token) } }
    }

    private fun matches(book: BookItem, token: SearchToken): Boolean {
        val matched = when (token) {
            is SearchToken.FreeText -> {
                val needle = token.value.lowercase()
                book.title.lowercase().contains(needle) ||
                    book.authors.any { it.lowercase().contains(needle) } ||
                    book.series.lowercase().contains(needle) ||
                    book.tags.any { it.lowercase().contains(needle) } ||
                    book.isbn.lowercase().contains(needle) ||
                    book.publisher.lowercase().contains(needle) ||
                    book.shelf.lowercase().contains(needle)
            }

            is SearchToken.FieldMatch -> {
                val needle = token.value.lowercase()
                when (token.field) {
                    "author", "authors" -> book.authors.any { it.lowercase().contains(needle) }
                    "title" -> book.title.lowercase().contains(needle)
                    "tag", "tags" -> book.tags.any { it.lowercase().contains(needle) }
                    "series" -> book.series.lowercase().contains(needle)
                    "shelf" -> book.shelf.lowercase().contains(needle)
                    "format" -> book.format.lowercase().contains(needle)
                    "isbn" -> book.isbn.lowercase().contains(needle)
                    "publisher" -> book.publisher.lowercase().contains(needle)
                    "lang", "language" -> book.language.lowercase().contains(needle)
                    "status" -> when (needle) {
                        "cloud", "cloud-only", "remote" -> book.isCloudOnly
                        "local", "downloaded", "ready" -> book.hasLocalFile
                        "synced" -> book.syncedToCloud
                        "edited" -> !book.lastEditedSummary.isNullOrBlank()
                        else -> false
                    }
                    else -> book.title.lowercase().contains(needle)
                }
            }

            is SearchToken.NumericComparison -> {
                val actual = when (token.field) {
                    "rating" -> book.rating.toDouble()
                    "words", "wordcount" -> book.wordCount.toDouble()
                    "chapters" -> book.chapterCount.toDouble()
                    "progress" -> book.readingProgress * 100.0
                    else -> 0.0
                }
                when (token.op) {
                    CompareOp.EQ -> actual == token.target
                    CompareOp.GT -> actual > token.target
                    CompareOp.GTE -> actual >= token.target
                    CompareOp.LT -> actual < token.target
                    CompareOp.LTE -> actual <= token.target
                }
            }
        }
        return if (token.negated) !matched else matched
    }
}
