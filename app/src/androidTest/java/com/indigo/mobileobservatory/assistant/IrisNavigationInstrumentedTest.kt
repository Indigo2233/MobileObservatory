package com.indigo.mobileobservatory.assistant

import android.content.res.Configuration
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.sequence.SequenceFeature
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class IrisNavigationInstrumentedTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun inLocale(locale: Locale) = app.createConfigurationContext(
        Configuration(app.resources.configuration).apply { setLocale(locale) }
    )

    @Test fun localizedContextGuidesButtonsAndRestoredCardsUseTheSameResources() = runBlocking {
        val zh = inLocale(Locale.SIMPLIFIED_CHINESE)
        val en = inLocale(Locale.ENGLISH)
        val english = IrisTools(en)
        val chinese = IrisTools(zh)
        for ((ctx, tools) in listOf(zh to chinese, en to english)) {
            val isZh = ctx === zh
            val other = if (isZh) english else chinese
            val directory = tools.navigationContext(ctx.getString(R.string.star_map))
            assertTrue(directory.contains(if (isZh) "UI zh-CN, workspace: 星图" else "UI en, workspace: Star map"))
            assertTrue(directory.contains(if (isZh) "工具 → 实时叠加" else "Tools → Live stacking"))
            assertTrue(directory.contains(if (isZh) "影像 → 后期叠加" else "Media → Post stacking"))
            assertEquals(SequenceFeature.ENABLED, directory.contains(ctx.getString(R.string.iris_open_saved_sequence)))
            for (feature in IrisFeature.entries) {
                val result = tools.call("find_feature", JSONObject().put("feature", feature.name), "topic")
                if (feature == IrisFeature.SEQUENCE && !SequenceFeature.ENABLED) {
                    assertTrue(result.output.has("error"))
                    continue
                }
                val action = result.actions.single()
                assertEquals(ctx.getString(feature.title), action.label)
                assertEquals(action.label, result.output.getString("entry"))
                assertTrue(result.output.getString("path").endsWith(action.label))
                assertTrue(directory.contains(action.label))
                val guide = result.output.getString("guide")
                assertEquals(isZh, guide.any { it in '\u4e00'..'\u9fff' })
                if (feature == IrisFeature.PLATE_SOLVE) assertTrue(guide.contains("D20/D50"))
                val restored = other.restoreAction(requireNotNull(action.topicReference()))
                assertNotNull(restored)
                assertNotEquals(action.label, restored!!.label)
            }
            val draft = tools.call("read_draft", JSONObject(), "topic").output
            assertEquals(SequenceFeature.ENABLED, draft.has("open_button"))
            if (SequenceFeature.ENABLED) assertEquals(ctx.getString(R.string.iris_open_saved_sequence), draft.getString("open_button"))
        }
    }

    @Test fun legacyPathsFollowTheCurrentUiWithoutRewritingUserMessagesCodeOrLinks() {
        val zh = IrisMenuPaths(inLocale(Locale.SIMPLIFIED_CHINESE))
        val en = IrisMenuPaths(inLocale(Locale.ENGLISH))
        val old = IrisMessage("assistant", "**实时叠加**：Tools > Live stacking。\n后期叠加：Media > Post stacking。")
        val visible = zh.forDisplay(old)
        assertEquals("**实时叠加**：工具 → 实时叠加。\n后期叠加：影像 → 后期叠加。", visible.text)
        assertEquals(old.text.replace(" > ", " → "), en.forDisplay(visible).text)
        assertEquals(en.forDisplay(visible).text, en.forDisplay(old).text)
        assertSame(visible, zh.forDisplay(visible))
        assertEquals("星图 → 目标库", zh.forDisplay(old.copy(text = "Star map > Targets")).text)
        assertEquals("Tools > Live stacking", old.text.substringAfter("：").substringBefore("。"))
        val user = old.copy(role = "user")
        assertSame(user, zh.forDisplay(user))
        val other = old.copy(text = "Tools and Media\n`Media > Post stacking`\n~~~\nTools > Live stacking\n~~~\n" +
            "[Tools > Live stacking](https://example.test)\nMyTools > Live stacking\nTools > Live stackings")
        assertSame(other, zh.forDisplay(other))
    }
}
