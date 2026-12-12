package com.indigo.mobileobservatory.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R

internal data class IrisPromptSuggestion(@StringRes val text: Int, val target: String? = null)

private val catalogId = Regex("""(?:M|NGC|IC) *[0-9]{1,5}[A-Z]?""", RegexOption.IGNORE_CASE)

/** Match short observing intents locally. Keep catalog IDs supplied by the observer. */
internal fun irisPromptMatches(input: String, toolsEnabled: Boolean): List<IrisPromptSuggestion> {
    val text = input.trim().lowercase()
    if (text.length !in 1..32) return emptyList()
    val target = catalogId.matchEntire(text)?.value?.uppercase()?.replace(" ", "")
    if (target != null) return buildList {
        add(IrisPromptSuggestion(R.string.iris_suggest_observe_named, target))
        if (toolsEnabled) add(IrisPromptSuggestion(R.string.iris_suggest_draft_named, target))
    }
    // Match the opening words as well as complete keywords. Avoid suggesting an unrelated
    // replacement for a longer, more specific question the observer has already composed.
    val allowPrefix = text.length >= 2 || text.first() in '\u4e00'..'\u9fff'
    fun matches(vararg words: String) = words.any { it == text || (allowPrefix && it.startsWith(text)) }
    val resource = when {
        matches("叠加", "堆栈", "图像叠加", "stack", "stacking", "image stacking") -> R.string.iris_prompt_feature
        matches("对焦", "调焦", "focus", "focusing") -> R.string.iris_suggest_focus
        matches("推镜", "找星", "push to", "push-to") -> R.string.iris_suggest_push
        matches("板解", "解析", "plate solve", "plate solving") -> R.string.iris_suggest_solve
        matches("今晚", "目标", "推荐目标", "tonight", "target", "targets", "observe") ->
            if (toolsEnabled) R.string.iris_prompt_targets else R.string.iris_suggest_choose_target
        toolsEnabled && matches("天气", "云量", "今晚天气", "weather", "clouds", "forecast") -> R.string.iris_prompt_weather
        toolsEnabled && matches("彗星", "comet", "comets") -> R.string.iris_prompt_comets
        toolsEnabled && matches("新星", "nova", "novae") -> R.string.iris_prompt_novae
        matches("序列", "草稿", "拍摄序列", "sequence", "draft") ->
            if (toolsEnabled) R.string.iris_prompt_draft else R.string.iris_suggest_sequence
        else -> return emptyList()
    }
    return listOf(IrisPromptSuggestion(resource))
}

@Composable
internal fun IrisPromptSuggestions(input: String, toolsEnabled: Boolean, onPick: (String) -> Unit) {
    val matches = remember(input, toolsEnabled) { irisPromptMatches(input, toolsEnabled) }
    if (matches.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (match in matches) {
            val prompt = match.target?.let { stringResource(match.text, it) } ?: stringResource(match.text)
            if (!prompt.equals(input.trim(), ignoreCase = true)) {
                SuggestionChip(onClick = { onPick(prompt) }, label = { Text(prompt) },
                    modifier = Modifier.testTag("iris-prompt-completion"))
            }
        }
    }
}
