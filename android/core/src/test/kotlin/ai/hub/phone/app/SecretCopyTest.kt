package ai.hub.phone.app

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class SecretCopyTest {
    private class Board : SecretClipboard {
        @Volatile var text: String? = null
        @Volatile var takes = true
        @Volatile var busy = 0
        private var mine: String? = null

        override fun put(text: String): Boolean {
            if (takes) this.text = text.also { mine = it }
            return takes
        }

        override fun clear(): Boolean {
            if (busy-- > 0) return false
            if (text == mine) text = null
            return true
        }
    }

    private val board = Board()
    private val copy = SecretCopy(board, CoroutineScope(Dispatchers.Default), 400.milliseconds)

    private suspend fun emptied() = withTimeout(5_000) { while (board.text != null) delay(10) }

    @Test
    fun takesItAwayAfterAWhile() = runBlocking {
        assertTrue(copy.copy("one"))
        delay(100)
        assertEquals("one", board.text)
        emptied()
    }

    @Test
    fun countsAgainFromTheNewestCopy() = runBlocking {
        copy.copy("one")
        delay(250)
        copy.copy("two")
        delay(250)
        assertEquals("two", board.text)
        emptied()
    }

    @Test
    fun leavesWhatTheUserCopiedSince() = runBlocking {
        copy.copy("one")
        board.text = "of the user"
        delay(700)
        assertEquals("of the user", board.text)
    }

    @Test
    fun triesAgainWhileAnotherProgramHoldsTheClipboard() = runBlocking {
        board.busy = 1
        copy.copy("one")
        delay(700)
        assertEquals("one", board.text)
        emptied()
    }

    @Test
    fun aCopyThatFailsKeepsTheRemovalOfTheOneBefore() = runBlocking {
        copy.copy("one")
        board.takes = false
        assertFalse(copy.copy("two"))
        assertEquals("one", board.text)
        emptied()
        assertNull(board.text)
    }
}
