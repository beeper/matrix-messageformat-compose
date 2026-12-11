package com.beeper.android.messageformat.composer

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.text.TextRange
import com.beeper.android.messageformat.markdown.ImagePackSource
import com.beeper.android.messageformat.markdown.MatrixInlineEntity
import com.beeper.android.messageformat.markdown.MatrixMarkdownContent
import kotlin.test.Test
import kotlin.test.assertEquals

class MatrixMarkdownTextFieldStateTest {

    private fun alice(start: Int, end: Int) = MatrixInlineEntity.UserMention(start, end, "@alice:example.org")

    private fun bob(start: Int, end: Int) = MatrixInlineEntity.UserMention(start, end, "@bob:example.org")

    private fun state(text: String = "hi @Alice there", vararg entities: MatrixInlineEntity = arrayOf(alice(3, 9))) =
        MatrixMarkdownTextFieldState(text, entities.toList())

    /** Edits as the text field does for the user's input. */
    private fun MatrixMarkdownTextFieldState.input(block: TextFieldBuffer.() -> Unit) {
        textFieldState.edit {
            block()
            with(inputTransformation) { transformInput() }
        }
    }

    private fun MatrixMarkdownTextFieldState.assertState(text: String, vararg entities: MatrixInlineEntity) {
        assertEquals(text, this.text.toString())
        assertEquals(entities.toList(), this.entities)
    }

    @Test
    fun startsFromContent() {
        val state = MatrixMarkdownTextFieldState(MatrixMarkdownContent("hi @Alice there", listOf(alice(3, 9))))
        state.assertState("hi @Alice there", alice(3, 9))
        assertEquals(TextRange(15), state.selection)
    }

    @Test
    fun typingBeforeShiftsTheEntity() {
        val state = state()
        state.edit { replace(0, 0, "oh ") }
        state.assertState("oh hi @Alice there", alice(6, 12))
    }

    @Test
    fun typingAtTheBoundariesStaysOutside() {
        val state = state()
        state.edit { replace(3, 3, "X") }
        state.assertState("hi X@Alice there", alice(4, 10))
        state.edit { replace(10, 10, "Y") }
        state.assertState("hi X@AliceY there", alice(4, 10))
    }

    @Test
    fun typingAfterLeavesTheRangeAlone() {
        val state = state()
        state.edit { replace(15, 15, "!") }
        state.assertState("hi @Alice there!", alice(3, 9))
    }

    @Test
    fun deletingIntoThePillRemovesAllOfIt() {
        val backspace = state()
        backspace.edit { replace(8, 9, ""); selection = TextRange(8) }
        backspace.assertState("hi  there")
        assertEquals(TextRange(3), backspace.textFieldState.selection)

        val forwardDelete = state()
        forwardDelete.edit { replace(3, 4, ""); selection = TextRange(3) }
        forwardDelete.assertState("hi  there")
    }

    @Test
    fun replacingPartOfThePillDropsTheRestButKeepsTypedText() {
        val state = state()
        state.edit { replace(3, 6, "x"); selection = TextRange(4) }
        state.assertState("hi x there")
        assertEquals(TextRange(4), state.textFieldState.selection)
    }

    @Test
    fun replacingASelectionContainingThePillKeepsTheTypedText() {
        val whole = state()
        whole.edit { replace(3, 9, "x"); selection = TextRange(4) }
        whole.assertState("hi x there")
        assertEquals(TextRange(4), whole.textFieldState.selection)

        val beyond = state()
        beyond.edit { replace(1, 11, "x"); selection = TextRange(2) }
        beyond.assertState("hxhere")
        assertEquals(TextRange(2), beyond.textFieldState.selection)
    }

    @Test
    fun cursorStaysAfterTextTypedOverTheEndOfAPill() {
        val state = state()
        state.edit { replace(6, 9, "x"); selection = TextRange(7) }
        state.assertState("hi x there")
        assertEquals(TextRange(4), state.textFieldState.selection)
    }

    @Test
    fun deletingAcrossThePillNeedsNoExtraDeletion() {
        val state = state()
        state.edit { replace(1, 11, "") }
        state.assertState("hhere")
    }

    @Test
    fun typingInsideDissolvesThePillIntoText() {
        val state = state()
        state.edit { replace(6, 6, "x") }
        state.assertState("hi @Alxice there")
    }

    @Test
    fun pastingOverEverythingNeverCreatesMentions() {
        val state = state("@Alice", alice(0, 6))
        state.edit { replace(0, length, "ask @Alice about it") }
        state.assertState("ask @Alice about it")
    }

    @Test
    fun pastingOverAPillNeverDeletesPastedText() {
        val state = state("hi @Alice", alice(3, 9))
        state.edit { replace(0, length, "hi @Bob") }
        state.assertState("hi @Bob")
        val repeated = state("A@Alice", alice(1, 7))
        repeated.edit { replace(0, length, "@Alice") }
        repeated.assertState("@Alice", alice(0, 6))
    }

    @Test
    fun undoKeepsAPillThatStartsLikeTheUndoneText() {
        val state = state("@Alice", alice(0, 6))
        state.edit { replace(0, 0, "@") }
        state.textFieldState.undoState.undo()
        state.assertState("@Alice", alice(0, 6))
    }

    @Test
    fun undoRealignsEntities() {
        val state = state()
        state.edit { replace(0, 0, "oh ") }
        state.textFieldState.undoState.undo()
        state.assertState("hi @Alice there", alice(3, 9))
    }

    @Test
    fun undoingAnInsertedEntityDropsItAndRedoBringsItBack() {
        val state = MatrixMarkdownTextFieldState("hey @al")
        state.insertEntity(TextRange(4, 7), "@Alice", textAfter = " ") { start, end -> alice(start, end) }
        state.textFieldState.undoState.undo()
        state.assertState("hey @al")
        state.textFieldState.undoState.redo()
        state.assertState("hey @Alice ", alice(4, 10))
    }

    @Test
    fun undoingOneOfTwoEqualPillsKeepsOnlyOne() {
        val state = state("@Alice", alice(0, 6))
        state.setContent("@Alice@Alice", listOf(alice(0, 6), alice(6, 12)))
        state.textFieldState.undoState.undo()
        state.assertState("@Alice", alice(0, 6))
    }

    @Test
    fun undoingADeletedPillBringsItBack() {
        val state = state()
        state.edit { replace(8, 9, ""); selection = TextRange(8) }
        state.assertState("hi  there")
        state.textFieldState.undoState.undo()
        state.assertState("hi @Alice there", alice(3, 9))
    }

    @Test
    fun undoingADeletedPillBringsItBackAfterALotOfTyping() {
        val state = state()
        state.edit { replace(8, 9, ""); selection = TextRange(8) }
        repeat(300) { state.edit { replace(length, length, "a") } }
        // Stands in for undo, whose history holds fewer steps than this unless it merges them, as it does for typing
        state.textFieldState.edit { replace(0, length, "hi  there") }
        state.assertState("hi  there")
        state.textFieldState.edit { replace(0, length, "hi @Alice there") }
        state.assertState("hi @Alice there", alice(3, 9))
    }

    @Test
    fun undoNeverBringsBackAPillThatWasTypedOverSince() {
        val state = state("@Alice", alice(0, 6))
        state.edit { replace(3, 3, "x") }
        state.edit { replace(3, 4, "") }
        state.assertState("@Alice")
        state.edit { replace(6, 6, "!") }
        state.undoState.undo()
        state.assertState("@Alice")
    }

    @Test
    fun editRightAfterUndoStartsFromTheRealignedEntities() {
        val state = state()
        state.edit { replace(0, 0, "oh ") }
        state.textFieldState.undoState.undo()
        state.edit { replace(0, 0, "X") }
        state.assertState("Xhi @Alice there", alice(4, 10))
    }

    @Test
    fun editBypassingTheStateKeepsEntitiesInUnchangedText() {
        val state = state("@Alice", alice(0, 6))
        state.textFieldState.edit { replace(0, 0, "@") }
        state.assertState("@@Alice", alice(1, 7))
        state.textFieldState.edit { replace(3, 3, "x") }
        state.assertState("@@Axlice")
    }

    @Test
    fun wholeTextReplacementKeepsEntitiesInUnchangedText() {
        val state = state()
        state.edit { replace(0, length, "hi @Alice there!") }
        state.assertState("hi @Alice there!", alice(3, 9))
        state.edit { replace(0, length, "oh hi @Alice there!") }
        state.assertState("oh hi @Alice there!", alice(6, 12))
        state.edit { replace(0, length, "gone") }
        state.assertState("gone")
    }

    @Test
    fun breakingOnePillLeavesOthersAligned() {
        val bob = MatrixInlineEntity.UserMention(14, 18, "@bob:example.org")
        val state = state("hi @Alice and @Bob", alice(3, 9), bob)
        state.edit { replace(4, 5, "") }
        state.assertState("hi  and @Bob", bob.moved(8, 12))
    }

    @Test
    fun insertEntityReplacesTheTriggerAndTracksTheEntity() {
        val state = MatrixMarkdownTextFieldState("hey @al")
        state.insertEntity(TextRange(4, 7), "@Alice", textAfter = " ") { start, end -> alice(start, end) }
        state.assertState("hey @Alice ", alice(4, 10))
        assertEquals(TextRange(11), state.textFieldState.selection)
    }

    @Test
    fun selectedContentHasTheEntitiesInTheSelection() {
        val state = state()
        state.edit { selection = TextRange(0, 9) }
        assertEquals(MatrixMarkdownContent("hi @Alice", listOf(alice(3, 9))), state.selectedContent())
        state.edit { selection = TextRange(10, 15) }
        assertEquals(MatrixMarkdownContent("there"), state.selectedContent())
        state.edit { selection = TextRange(5) }
        assertEquals(null, state.selectedContent())
    }

    @Test
    fun insertContentShiftsLaterEntities() {
        val state = state()
        state.edit { selection = TextRange(0) }
        state.insertContent(MatrixMarkdownContent("@Bob ", listOf(bob(0, 4))))
        state.assertState("@Bob hi @Alice there", bob(0, 4), alice(8, 14))
        assertEquals(TextRange(5), state.textFieldState.selection)
    }

    @Test
    fun insertContentOverPartOfAnEntityDropsTheRestOfIt() {
        val state = state()
        state.edit { selection = TextRange(6, 15) }
        state.insertContent(MatrixMarkdownContent("@Bob", listOf(bob(0, 4))))
        state.assertState("hi @Bob", bob(3, 7))
        assertEquals(TextRange(7), state.textFieldState.selection)
    }

    @Test
    fun entitiesFollowWhatAnAppTransformationMakesOfTheInput() {
        val state = state()
        val prefixing = InputTransformation { replace(0, 0, ">> ") }
        state.textFieldState.edit {
            replace(length, length, "!")
            with(state.inputTransformationAfter(prefixing)) { transformInput() }
        }
        state.assertState(">> hi @Alice there!", alice(6, 12))
    }

    private fun MatrixMarkdownTextFieldState.inputWithPaste(
        readPaste: (String) -> MatrixMarkdownContent?,
        block: TextFieldBuffer.() -> Unit,
    ) {
        textFieldState.edit {
            block()
            with(inputTransformationAfter(null, readPaste)) { transformInput() }
        }
    }

    @Test
    fun committedPasteOfTheSelectionInsertsTheClipContent() {
        val state = state()
        state.edit { selection = TextRange(10, 15) }
        state.inputWithPaste({ MatrixMarkdownContent("@Bob", listOf(bob(0, 4))).takeIf { _ -> it == "@Bob" } }) {
            replace(10, 15, "@Bob")
        }
        state.assertState("hi @Alice @Bob", alice(3, 9), bob(10, 14))
        assertEquals(TextRange(14), state.textFieldState.selection)
    }

    @Test
    fun committedTextOutsideTheSelectionIsNoPaste() {
        val state = MatrixMarkdownTextFieldState("hi teh")
        val read = mutableListOf<String>()
        // As a keyboard's correction replaces the word before the cursor
        state.inputWithPaste({ read += it; null }) { replace(3, 6, "the") }
        state.assertState("hi the")
        assertEquals(emptyList(), read)
    }

    @Test
    fun singleTypedCharactersAreNoPaste() {
        val state = state()
        val read = mutableListOf<String>()
        state.inputWithPaste({ read += it; MatrixMarkdownContent("x") }) { replace(length, length, "!") }
        state.assertState("hi @Alice there!", alice(3, 9))
        assertEquals(emptyList(), read)
    }

    @Test
    fun committedTextOfAnotherClipStaysAsCommitted() {
        val state = state()
        state.inputWithPaste({ null }) { replace(length, length, " ok") }
        state.assertState("hi @Alice there ok", alice(3, 9))
    }

    @Test
    fun insertEntityAddsNoTextOfItsOwn() {
        val state = MatrixMarkdownTextFieldState("hey @al")
        state.insertEntity(TextRange(4, 7), "@Alice") { start, end -> alice(start, end) }
        state.assertState("hey @Alice", alice(4, 10))
        assertEquals(TextRange(10), state.textFieldState.selection)
    }

    @Test
    fun insertEntityOverACutPillLandsWhereThePillWas() {
        val state = state()
        val emote = { start: Int, end: Int -> MatrixInlineEntity.InlineImage.customEmote(start, end, "cat", "mxc://x/cat") }
        state.insertEntity(TextRange(5, 12), ":cat:", textAfter = " ", entity = emote)
        state.assertState("hi :cat: ere", emote(3, 8))
        assertEquals(TextRange(9), state.textFieldState.selection)
    }

    @Test
    fun insertEntityInsideAPillGoesNextToIt() {
        val state = state()
        state.insertEntity(TextRange(5), "@Bob", textAfter = " ") { start, end -> MatrixInlineEntity.UserMention(start, end, "@bob:x") }
        state.assertState("hi @Bob @Alice there", MatrixInlineEntity.UserMention(3, 7, "@bob:x"), alice(8, 14))
    }

    @Test
    fun setContentReplacesTextEntitiesAndSelection() {
        val state = state()
        state.setContent("yo @Bob", listOf(MatrixInlineEntity.UserMention(3, 7, "@bob:example.org")), TextRange(1))
        state.assertState("yo @Bob", MatrixInlineEntity.UserMention(3, 7, "@bob:example.org"))
        assertEquals(TextRange(1), state.textFieldState.selection)
        state.setContent("")
        state.assertState("")
    }

    @Test
    fun cursorSnapsOutOfPills() {
        val state = state()
        state.edit { selection = TextRange(5) }
        assertEquals(TextRange(3), state.textFieldState.selection)
        state.edit { selection = TextRange(7) }
        assertEquals(TextRange(9), state.textFieldState.selection)
    }

    @Test
    fun updateEntitiesKeepsTextSelectionAndUndo() {
        val emote = MatrixInlineEntity.InlineImage.customEmote(3, 8, "cat", "mxc://x/cat")
        val state = state("hi :cat: there", emote, alice(9, 14))
        state.edit { replace(14, 14, "!") }
        state.edit { selection = TextRange(2) }
        val undoBefore = state.undoState.canUndo

        state.updateEntities { if (it is MatrixInlineEntity.InlineImage) it.copy(image = it.image.copy(width = 200, height = 100)) else it }

        state.assertState("hi :cat: there!", emote.copy(image = emote.image.copy(width = 200, height = 100)), alice(9, 14))
        assertEquals(TextRange(2), state.selection)
        assertEquals(undoBefore, state.undoState.canUndo)
        state.edit { replace(0, 0, "oh ") }
        state.assertState("oh hi :cat: there!", emote.copy(start = 6, end = 11, image = emote.image.copy(width = 200, height = 100)), alice(12, 17))
    }

    @Test
    fun updatedEntitiesSurviveUndoAndRedo() {
        val state = state("hi ", *emptyArray())
        state.insertEntity(TextRange(3), ":cat:", textAfter = " ") { start, end -> MatrixInlineEntity.InlineImage.customEmote(start, end, "cat", "mxc://x/cat") }
        state.input { replace(length, length, "x") }
        state.updateEntities { if (it is MatrixInlineEntity.InlineImage) it.copy(image = it.image.copy(width = 200, height = 100)) else it }
        val sized = MatrixInlineEntity.InlineImage.customEmote(3, 8, "cat", "mxc://x/cat", width = 200, height = 100)

        state.textFieldState.undoState.undo()
        state.assertState("hi :cat: ", sized)
        state.textFieldState.undoState.redo()
        state.assertState("hi :cat: x", sized)
    }

    @Test
    fun saverRestoresTextEntitiesAndSelection() {
        val entities = listOf(
            MatrixInlineEntity.UserMention(0, 6, "@alice:example.org", contentText = "Alice A."),
            MatrixInlineEntity.RoomMention(7, 12),
            MatrixInlineEntity.InlineImage.customEmote(
                13,
                18,
                "cat",
                "mxc://x/cat",
                pack = ImagePackSource("!room:example.org", "cats", listOf("emoticon")),
                body = "A cat",
                width = 200,
                height = 100,
                packInfo = "{\"mimetype\":\"image/png\",\"w\":200,\"h\":100}",
            ),
        )
        val state = MatrixMarkdownTextFieldState("@Alice @room :cat: hi", entities)
        state.edit { selection = TextRange(19, 21) }

        val saved = with(MatrixMarkdownTextFieldState.Saver) { SaverScope { true }.save(state) }
        val restored = MatrixMarkdownTextFieldState.Saver.restore(saved!!)!!

        restored.assertState("@Alice @room :cat: hi", *entities.toTypedArray())
        assertEquals(TextRange(19, 21), restored.selection)
    }

    @Test
    fun steppingIntoAPillFromItsEdgeCrossesIt() {
        val state = state()
        state.edit { selection = TextRange(9) }
        state.edit { selection = TextRange(8) }
        assertEquals(TextRange(3), state.textFieldState.selection)
        state.edit { selection = TextRange(4) }
        assertEquals(TextRange(9), state.textFieldState.selection)
    }

    @Test
    fun selectionEndingInsideAPillGrowsToCoverIt() {
        val state = state()
        state.edit { selection = TextRange(1, 5) }
        assertEquals(TextRange(1, 9), state.textFieldState.selection)
        state.edit { selection = TextRange(12, 7) }
        assertEquals(TextRange(12, 3), state.textFieldState.selection)
        state.edit { selection = TextRange(7, 12) }
        assertEquals(TextRange(3, 12), state.textFieldState.selection)
    }

    @Test
    fun selectionInsideAPillCoversAllOfIt() {
        val state = state()
        state.edit { selection = TextRange(9) }
        state.edit { selection = TextRange(5, 8) }
        assertEquals(TextRange(3, 9), state.textFieldState.selection)
        state.edit { selection = TextRange(7, 4) }
        assertEquals(TextRange(9, 3), state.textFieldState.selection)
    }

    @Test
    fun selectionEndSteppingIntoAPillFromItsEdgeCrossesIt() {
        val state = state()
        state.edit { selection = TextRange(1, 3) }
        state.edit { selection = TextRange(1, 4) }
        assertEquals(TextRange(1, 9), state.textFieldState.selection)
        state.edit { selection = TextRange(1, 8) }
        assertEquals(TextRange(1, 3), state.textFieldState.selection)

        state.edit { selection = TextRange(12, 9) }
        state.edit { selection = TextRange(12, 8) }
        assertEquals(TextRange(12, 3), state.textFieldState.selection)
        state.edit { selection = TextRange(12, 4) }
        assertEquals(TextRange(12, 9), state.textFieldState.selection)
    }

    @Test
    fun selectionEndDraggedInsideAPillKeepsCoveringIt() {
        val state = state()
        state.input { selection = TextRange(1, 8) }
        assertEquals(TextRange(1, 9), state.textFieldState.selection)
        state.input { selection = TextRange(1, 8) }
        assertEquals(TextRange(1, 9), state.textFieldState.selection)
        state.input { selection = TextRange(1, 4) }
        assertEquals(TextRange(1, 9), state.textFieldState.selection)
        state.input { selection = TextRange(1, 3) }
        assertEquals(TextRange(1, 3), state.textFieldState.selection)
    }

    @Test
    fun selectionEndSteppedByKeyIntoAPillFromItsEdgeCrossesIt() {
        val state = state()
        state.navigatingByKey = true
        state.input { selection = TextRange(1, 9) }
        state.input { selection = TextRange(1, 8) }
        assertEquals(TextRange(1, 3), state.textFieldState.selection)
        state.input { selection = TextRange(1, 4) }
        assertEquals(TextRange(1, 9), state.textFieldState.selection)
    }

    @Test
    fun selectionCoveringOnlyAPillShrinksToACursor() {
        val state = state()
        state.edit { selection = TextRange(3, 9) }
        state.edit { selection = TextRange(3, 8) }
        assertEquals(TextRange(3), state.textFieldState.selection)
        state.edit { selection = TextRange(9) }
        state.edit { selection = TextRange(9, 8) }
        assertEquals(TextRange(9, 3), state.textFieldState.selection)
    }

    @Test
    fun selectionOutsidePillsIsLeftAlone() {
        val state = state()
        state.edit { selection = TextRange(0, 3) }
        assertEquals(TextRange(0, 3), state.textFieldState.selection)
        state.edit { selection = TextRange(3, 9) }
        assertEquals(TextRange(3, 9), state.textFieldState.selection)
        state.edit { selection = TextRange(15, 9) }
        assertEquals(TextRange(15, 9), state.textFieldState.selection)
    }
}
