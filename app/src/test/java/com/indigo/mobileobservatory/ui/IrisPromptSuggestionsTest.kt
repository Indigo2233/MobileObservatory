package com.indigo.mobileobservatory.ui

import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.ui.components.irisPromptMatches
import org.junit.Assert.*
import org.junit.Test

class IrisPromptSuggestionsTest {
    @Test fun offerOnlineQueriesOnlyWhenTheProviderSupportsTools() {
        for ((input, suggestion) in listOf("云量" to R.string.iris_prompt_weather,
            "comet" to R.string.iris_prompt_comets, "新星" to R.string.iris_prompt_novae)) {
            assertEquals(suggestion, irisPromptMatches(input, true).single().text)
            assertTrue(irisPromptMatches(input, false).isEmpty())
        }
        assertTrue(irisPromptMatches("彗星 29P 现在在哪里", true).isEmpty())
    }

    @Test fun observingPromptsKeepTheEnteredCatalogIdentifier() {
        val choices = irisPromptMatches("ngc 7000", true)
        assertEquals(listOf(R.string.iris_suggest_observe_named, R.string.iris_suggest_draft_named), choices.map { it.text })
        assertTrue(choices.all { it.target == "NGC7000" })
        assertEquals(listOf(R.string.iris_suggest_observe_named), irisPromptMatches("M42", false).map { it.text })
    }

    @Test fun shortChineseAndEnglishInputsCompleteWithoutReplacingDetailedQuestions() {
        assertEquals(R.string.iris_suggest_focus, irisPromptMatches("对", true).single().text)
        assertEquals(R.string.iris_suggest_focus, irisPromptMatches("fo", true).single().text)
        assertEquals(R.string.iris_suggest_sequence, irisPromptMatches("草稿", false).single().text)
        assertTrue(irisPromptMatches("I want to image M42 and M31 together", true).isEmpty())
        assertTrue(irisPromptMatches(" ", true).isEmpty())
    }
}
