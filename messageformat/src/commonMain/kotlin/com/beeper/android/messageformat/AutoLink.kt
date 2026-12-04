package com.beeper.android.messageformat

import androidx.compose.ui.text.AnnotatedString
import co.touchlab.kermit.Logger
import com.beeper.android.messageformat.MatrixPatterns.MATRIX_TO_LINK_PREFIX
import kotlinx.serialization.json.Json
import java.util.regex.Pattern

// Longer candidates aren't linked, because matching them can exhaust the regex engine's stack
private const val MAX_AUTO_LINK_CANDIDATE_LENGTH = 4096

private class AutoLink(val tag: String, val annotation: String, val start: Int, val end: Int)

/** [text] must already be in the builder, starting at [offset]. */
fun AnnotatedString.Builder.addAutoLinkAnnotations(text: String, offset: Int, style: MatrixBodyPreFormatStyle) {
    val links = try {
        findAutoLinks(text, style)
    } catch (e: Exception) {
        Logger.withTag("AutoLink").e("Failed to auto-link text", e)
        return
    } catch (e: StackOverflowError) {
        Logger.withTag("AutoLink").e("Failed to auto-link text", e)
        return
    }
    links.forEach { addStringAnnotation(it.tag, it.annotation, offset + it.start, offset + it.end) }
}

/** Matches within each whitespace-separated candidate of at most [MAX_AUTO_LINK_CANDIDATE_LENGTH] characters. */
private fun Pattern.findInCandidates(text: String): List<Pair<Int, Int>> {
    val matcher = matcher(text).useTransparentBounds(true).useAnchoringBounds(false)
    return buildList {
        var start = 0
        while (start < text.length) {
            while (start < text.length && text[start].isAsciiWhitespace()) start++
            var end = start
            while (end < text.length && !text[end].isAsciiWhitespace()) end++
            if (end - start in 1..MAX_AUTO_LINK_CANDIDATE_LENGTH) {
                matcher.region(start, end)
                while (matcher.find()) add(matcher.start() to matcher.end())
            }
            start = end
        }
    }
}

private fun Char.isAsciiWhitespace() = this == ' ' || this == '\t' || this == '\n' || this == '\r' || this == '\u000C'

private fun findAutoLinks(text: String, style: MatrixBodyPreFormatStyle): List<AutoLink> {
    val links = mutableListOf<AutoLink>()
    // Avoid adding overlapping links
    val linkedRanges = mutableListOf<Pair<Int, Int>>()
    fun overlapsExistingLink(start: Int, end: Int): Boolean {
        return linkedRanges.any { (existingStart, existingEnd) ->
            start < existingEnd && end > existingStart
        }
    }

    // Like LinkifyCompat, the earlier match wins when a web URL and an email address overlap: an address keeps
    // its domain from becoming a web link, a URL keeps an address-like path (Mastodon /@user@server/id) intact.
    val webUrlRanges = style.autoLinkUrlPattern?.findInCandidates(text).orEmpty()

    // Auto-linkification of email addresses
    if (style.autoLinkEmailAddressPattern != null) {
        for ((startInText, endInText) in style.autoLinkEmailAddressPattern.findInCandidates(text)) {
            if (webUrlRanges.any { (urlStart, urlEnd) -> urlStart < startInText && urlEnd > startInText && !overlapsExistingLink(urlStart, urlEnd) }) {
                continue
            }
            val emailAddress = text.substring(startInText, endInText)
            links += AutoLink(
                MatrixBodyAnnotations.MAIL_ADDRESS,
                emailAddress,
                startInText,
                endInText,
            )
            linkedRanges += startInText to endInText
        }
    }

    // Auto-linkification of matrix: URIs, which are not covered by generic web URL patterns.
    val matrixUriMatcher = MatrixPatterns.MATRIX_URI_PATTERN.matcher(text)
    while (matrixUriMatcher.find()) {
        val startInText = matrixUriMatcher.start()
        val matchedUrl = matrixUriMatcher.group()
        val url = matchedUrl.trimEnd('.', ',', ';', '!', '?', ')', ']', '}', '>')
        val endInText = startInText + url.length
        if (url.isEmpty() || overlapsExistingLink(startInText, endInText)) {
            continue
        }
        val matrixLink = MatrixPatterns.parseMatrixLink(url, isAutoLink = true) ?: continue
        val tag = when (matrixLink) {
            is MatrixToLink.UserMention -> MatrixBodyAnnotations.USER_MENTION
            is MatrixToLink.RoomLink -> MatrixBodyAnnotations.ROOM_LINK
            is MatrixToLink.MessageLink -> MatrixBodyAnnotations.MESSAGE_LINK
        }
        links += AutoLink(
            tag,
            Json.encodeToString(matrixLink),
            startInText,
            endInText,
        )
        linkedRanges += startInText to endInText
    }

    val matrixIdLinks = buildList<Triple<MatchResult, String, MatrixToLink>> {
        MatrixPatterns.ROOM_ALIAS_LINKIFY_REGEX.findAll(text).forEach { match ->
            val roomLink = MatrixToLink.RoomLink(
                roomId = match.value,
                via = null,
                rawUrl = "$MATRIX_TO_LINK_PREFIX${match.value.replace("#", "%23")}",
            )
            add(Triple(match, MatrixBodyAnnotations.ROOM_LINK, roomLink))
        }
        MatrixPatterns.USER_ID_LINKIFY_REGEX.findAll(text).forEach { match ->
            val userMention = MatrixToLink.UserMention(
                userId = match.value,
                rawUrl = "$MATRIX_TO_LINK_PREFIX${match.value}",
                isAutoLink = true,
            )
            add(Triple(match, MatrixBodyAnnotations.USER_MENTION, userMention))
        }
    }

    // Auto-linkification of hyperlinks
    for ((startInText, endInText) in webUrlRanges) {
        if (overlapsExistingLink(startInText, endInText)) {
            continue
        }
        // Android's web URL pattern matches bare domains, including the server part of room aliases and user IDs.
        // Prefer the complete ID, but keep URLs that extend beyond it intact.
        if (matrixIdLinks.any { (match) -> startInText >= match.range.first && endInText <= match.range.last + 1 }) {
            continue
        }
        val url = text.substring(startInText, endInText)
        // Handle matrix.to links specifically for user mentions and room / message links
        val matrixLink = MatrixPatterns.parseMatrixLink(url, isAutoLink = true)
        // Custom formatting of auto-linked url contents disabled for now -
        // let's call it a feature, maybe it wasn't supposed to be a link?
        val tag = when (matrixLink) {
            is MatrixToLink.UserMention -> MatrixBodyAnnotations.USER_MENTION
            is MatrixToLink.RoomLink -> MatrixBodyAnnotations.ROOM_LINK
            is MatrixToLink.MessageLink -> MatrixBodyAnnotations.MESSAGE_LINK
            null -> MatrixBodyAnnotations.WEB_LINK
        }
        links += AutoLink(
            tag,
            matrixLink?.let { Json.encodeToString(it) } ?: url,
            startInText,
            endInText,
        )
        linkedRanges += startInText to endInText
    }

    // Auto-linkify room aliases and user IDs in plaintext as well (except in code/pre blocks)
    matrixIdLinks.forEach { (match, tag, matrixLink) ->
        val startInText = match.range.first
        val endInText = match.range.last + 1
        if (overlapsExistingLink(startInText, endInText)) {
            return@forEach
        }
        links += AutoLink(
            tag,
            Json.encodeToString(matrixLink),
            startInText,
            endInText,
        )
        linkedRanges += startInText to endInText
    }
    return links
}
