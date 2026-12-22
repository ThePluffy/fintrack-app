package com.example

import com.example.ui.screens.helpTopics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpTopicsTest {

    private val questions = helpTopics.flatMap { it.questions }

    /** Titles and questions are the list keys of the help screen: a duplicate would crash it. */
    @Test
    fun `help topics and questions are unique`() {
        assertEquals(helpTopics.size, helpTopics.map { it.title }.toSet().size)
        assertEquals(questions.size, questions.map { it.question }.toSet().size)
    }

    @Test
    fun `every help answer stays short`() {
        val tooLong = questions.filter { it.answer.split(Regex("\\s+")).size > 50 }.map { it.question }
        assertTrue("Zu lang: $tooLong", tooLong.isEmpty())
    }
}
