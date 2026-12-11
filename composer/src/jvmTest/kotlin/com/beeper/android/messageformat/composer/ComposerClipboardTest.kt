package com.beeper.android.messageformat.composer

import com.beeper.android.messageformat.markdown.MarkdownFeature
import com.beeper.android.messageformat.markdown.MatrixInlineEntity
import com.beeper.android.messageformat.markdown.MatrixMarkdownContent
import com.beeper.android.messageformat.markdown.MatrixMarkdownParser
import kotlin.test.Test
import kotlin.test.assertEquals

class ComposerClipboardTest {

    private val parser = MatrixMarkdownParser(MarkdownFeature.ALL)

    @Test
    fun composerClipKeepsItsEntities() {
        val content = MatrixMarkdownContent(
            "**hi** @Alice @room",
            listOf(MatrixInlineEntity.UserMention(7, 13, "@alice:example.org"), MatrixInlineEntity.RoomMention(14, 19)),
        )
        val clip = composerClipEntry(content)
        assertEquals("**hi** @Alice @room", clip.readText())
        assertEquals(null, clip.readHtml())
        assertEquals(content, clip.readComposerContent(parser))
    }

    @Test
    fun composerClipWithoutEntitiesIsPlainText() {
        assertEquals(null, composerClipEntry(MatrixMarkdownContent("**hi**")).readComposerContent(parser))
    }

    @Test
    fun committedPasteOfAFormattedClipIsItsContent() {
        val clip = messageClipEntry("hi there", "<strong>hi</strong> there")
        assertEquals(MatrixMarkdownContent("**hi** there"), clip.readCommittedPaste("hi there", parser, true) { it })
        assertEquals(null, clip.readCommittedPaste("hi", parser, true) { it })
    }

    @Test
    fun committedPasteOfAnUnformattedClipStaysAsCommitted() {
        val clip = messageClipEntry("hi there", html = null)
        assertEquals(null, clip.readCommittedPaste("hi there", parser, true) { it })
    }

    @Test
    fun messageHtmlPastesAsMarkdown() {
        val clip = messageClipEntry("hi @room", "<strong>hi</strong> @room")
        assertEquals("hi @room", clip.readText())
        assertEquals(MatrixMarkdownContent("**hi** @room"), clip.readComposerContent(parser))
    }

    @Test
    fun messageHtmlKeepsARoomMentionOnlyIfTheMessageHasOne() {
        val clip = messageClipEntry("hi @room", "<strong>hi</strong> @room", roomMention = true)
        assertEquals(
            MatrixMarkdownContent("**hi** @room", listOf(MatrixInlineEntity.RoomMention(7, 12))),
            clip.readComposerContent(parser),
        )
    }

    @Test
    fun messageWithoutHtmlKeepsItsRoomMention() {
        val clip = messageClipEntry("2*3 @room", html = null, roomMention = true)
        assertEquals(
            MatrixMarkdownContent("2*3 @room", listOf(MatrixInlineEntity.RoomMention(4, 9))),
            clip.readComposerContent(parser),
        )
        assertEquals(MatrixMarkdownContent("2*3 @room"), messageClipEntry("2*3 @room", html = null).readComposerContent(parser))
    }

    @Test
    fun roomMentionsArePastedOnlyIfAllowed() {
        val composerClip = composerClipEntry(MatrixMarkdownContent("hi @room", listOf(MatrixInlineEntity.RoomMention(3, 8))))
        assertEquals(MatrixMarkdownContent("hi @room"), composerClip.readComposerContent(parser, allowRoomMention = false))
        val messageClip = messageClipEntry("hi @room", "hi @room", roomMention = true)
        assertEquals(MatrixMarkdownContent("hi @room"), messageClip.readComposerContent(parser, allowRoomMention = false))
    }

    @Test
    fun roomMentionsShownDifferentlyArePastedAsText() {
        val composerClip = composerClipEntry(MatrixMarkdownContent("hi @everyone", listOf(MatrixInlineEntity.RoomMention(3, 12))))
        assertEquals(MatrixMarkdownContent("hi @everyone"), composerClip.readComposerContent(parser))
        assertEquals(MatrixMarkdownContent("hi @everyone"), messageClipEntry("hi @everyone", html = null, roomMention = true).readComposerContent(parser))
    }

    @Test
    fun pastedUserMentionsKeepTheirContentTextUnlessResolvedOtherwise() {
        val mention = MatrixInlineEntity.UserMention(3, 9, "@alice:example.org", contentText = "Alice")
        val clip = composerClipEntry(MatrixMarkdownContent("hi @Alice", listOf(mention)))
        assertEquals(MatrixMarkdownContent("hi @Alice", listOf(mention)), clip.readComposerContent(parser))
        assertEquals(MatrixMarkdownContent("hi @Alice"), clip.readComposerContent(parser) { null })
    }

    @Test
    fun oversizedMessageHtmlPastesItsPlainText() {
        val html = "<b>" + "a".repeat(64 * 1024) + "</b>"
        val clip = clipEntry("hi", html, mapOf("com.beeper.android.messageformat.room_mention.v1" to "false"))
        assertEquals(MatrixMarkdownContent("hi"), clip.readComposerContent(parser))
    }

    @Test
    fun otherAppsHtmlIsLeftToThePlainPaste() {
        assertEquals(null, clipEntry("hi", html = "<b>hi</b>", extras = emptyMap()).readComposerContent(parser))
    }

    @Test
    fun plainClipIsLeftToThePlainPaste() {
        assertEquals(null, clipEntry("hi", html = null, extras = emptyMap()).readComposerContent(parser))
    }
}
