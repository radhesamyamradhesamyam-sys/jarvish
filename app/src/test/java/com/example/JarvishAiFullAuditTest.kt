package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ai.JarvishDataEngine
import com.example.ai.JarvishResponseFormatter
import com.example.core.JarvishEmotion
import com.example.core.JarvishGeminiBrain
import com.example.core.JarvishMindBus
import com.example.training.JarvishAdvancedKnowledgePack
import com.example.training.JarvishTrainingEngine
import com.example.ui.components.AssistantMessageSegment
import com.example.ui.components.extractSourcesBlock
import com.example.ui.components.parseAssistantSegments
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Pinned to API 36 for Robolectric 4.16.1 compatibility
class JarvishAiFullAuditTest {

    private lateinit var context: Context
    private lateinit var brain: JarvishGeminiBrain

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        brain = JarvishGeminiBrain(context)
        JarvishMindBus.clear()
    }

    @Test
    fun emotionTagExtractionAndFallbackWork() {
        val (em1, text1) = JarvishGeminiBrain.extractEmotionAndCleanText("[HAPPY] Namaste Boss!")
        assertEquals("HAPPY", em1)
        assertEquals("Namaste Boss!", text1)

        val (em2, text2) = JarvishGeminiBrain.extractEmotionAndCleanText("[UNKNOWN] Seedha jawab")
        assertEquals("NEUTRAL", em2)
        assertEquals("Seedha jawab", text2)

        assertEquals(JarvishEmotion.CARING, JarvishEmotion.fromTag("caring"))
        assertEquals("Hello Boss", JarvishGeminiBrain.stripLeadingEmotionTag("[EXCITED] Hello Boss"))
    }

    @Test
    fun respectfulGreetingAddressesBossInHinglish() {
        val hi = JarvishGeminiBrain.nextRespectfulGreeting(
            isHelloStyle = false,
            isHindiScript = false,
            isEnglish = false,
        )
        val hello = JarvishGeminiBrain.nextRespectfulGreeting(
            isHelloStyle = true,
            isHindiScript = false,
            isEnglish = false,
        )
        assertTrue("Expected Boss in greeting: $hi", hi.contains("Boss"))
        assertTrue("Expected Boss in hello greeting: $hello", hello.contains("Boss"))
    }

    @Test
    fun authAndSearchToolErrorClassificationIsAccurate() {
        // Non-retryable auth errors
        assertTrue(JarvishGeminiBrain.isNonRetryableAuthMessage("ServerException: 403 App Check token invalid"))
        assertTrue(JarvishGeminiBrain.isNonRetryableAuthMessage("HTTP 401 UNAUTHENTICATED"))
        assertTrue(JarvishGeminiBrain.isNonRetryableAuthMessage("API has not been used in project"))
        assertFalse(JarvishGeminiBrain.isNonRetryableAuthMessage("HTTP 429 quota exceeded"))

        // Generic 400 must NOT blindly disable Google Search grounding!
        assertFalse(JarvishGeminiBrain.isSearchToolConfigErrorMessage("HTTP 400 INVALID_ARGUMENT: bad temperature"))
        assertTrue(JarvishGeminiBrain.isSearchToolConfigErrorMessage("Tool google_search is not supported for this model"))
        assertTrue(JarvishGeminiBrain.isSearchToolConfigErrorMessage("grounding unsupported"))
    }

    @Test
    fun formatShortFailureReasonExplainsEveryErrorClass() {
        assertTrue(brain.formatShortFailureReason(RuntimeException("App Check 403")).contains("403"))
        assertTrue(brain.formatShortFailureReason(RuntimeException("401 unauthenticated")).contains("401"))
        assertTrue(brain.formatShortFailureReason(RuntimeException("404 model not found")).contains("404"))
        assertTrue(brain.formatShortFailureReason(RuntimeException("429 RESOURCE_EXHAUSTED")).contains("429"))
        assertTrue(brain.formatShortFailureReason(RuntimeException("503 overloaded")).contains("503"))
        assertTrue(brain.formatShortFailureReason(RuntimeException("Response blocked by safety")).contains("Safety"))
        assertTrue(brain.formatShortFailureReason(RuntimeException("UnknownHostException: unable to resolve")).contains("Network/DNS"))
    }

    @Test
    fun extractRawUserQuestionStripsMemoryAndExtraContext() {
        val wrapped = """
            [LEARNED KNOWLEDGE ABOUT BOSS & PAST LESSONS]:
            - Boss likes clean code.

            [EXTRA LIVE CONTEXT]:
            [LIVE SCREEN TEXT VISIBLE TO YOU RIGHT NOW: Settings | Wi-Fi]

            [BOSS CURRENT QUESTION]:
            TweenCraft me export setting kya rakhein?

            [Always verify current facts/news/tech via live Google Search grounding — never guess.]
        """.trimIndent()

        assertEquals(
            "TweenCraft me export setting kya rakhein?",
            brain.extractRawUserQuestion(wrapped),
        )
    }

    @Test
    fun creativeOrLogicPromptDetectionCoversHindiAndCode() {
        assertTrue(JarvishGeminiBrain.isCreativeOrLogicPrompt("ek 2d cartoon script likho"))
        assertTrue(JarvishGeminiBrain.isCreativeOrLogicPrompt("बाबूजी की पुरानी साइकिल की स्क्रिप्ट"))
        assertTrue(JarvishGeminiBrain.isCreativeOrLogicPrompt("kotlin code do calculator ka"))
        assertTrue(JarvishGeminiBrain.isCreativeOrLogicPrompt("step by step logic plan"))
        assertFalse(JarvishGeminiBrain.isCreativeOrLogicPrompt("aaj delhi ka mausam"))
    }

    @Test
    fun screenActionJsonParserNormalizesAndClampsCoordinates() {
        val normalized = JarvishGeminiBrain.parseScreenActionPlanJson(
            raw = """{"action":"MULTI_TAP","x":0.5,"y":0.5,"points":[{"x":300,"y":700},{"x":1080,"y":2400}],"durationMs":10,"spoken":"Tap kar raha hoon"}""",
            screenWidthPx = 1080,
            screenHeightPx = 2400,
        )
        assertNotNull(normalized)
        assertEquals("MULTI_TAP", normalized!!.action)
        assertEquals(40L, normalized.durationMs) // clamped min
        assertEquals(2, normalized.points.size)
        assertEquals(0.3f, normalized.points[0].first, 0.01f)
        assertEquals(0.7f, normalized.points[0].second, 0.01f)
        assertEquals(0.98f, normalized.points[1].first, 0.01f) // clamped max
        assertEquals(0.98f, normalized.points[1].second, 0.01f)

        assertNull(JarvishGeminiBrain.parseScreenActionPlanJson("not json at all"))
    }

    @Test
    fun formatterPreservesClosedAndUnclosedCodeFencesVerbatim() {
        val closed = """
            ## Logic
            **Boss**, ye raha code:
            ```python
            # comment stays intact
            x = 2 * 3
            print(x)
            ```
            - Done
        """.trimIndent()

        val cleanedClosed = JarvishResponseFormatter.cleanTextKeepingLines(closed)
        assertTrue(cleanedClosed.contains("# comment stays intact"))
        assertTrue(cleanedClosed.contains("x = 2 * 3"))
        assertTrue(cleanedClosed.contains("• Done"))
        assertFalse(cleanedClosed.contains("## Logic"))
        assertFalse(cleanedClosed.contains("**Boss**"))

        // Trailing unclosed fence during stream
        val unclosed = """
            **Boss**, code likh raha hoon:
            ```python
            # streaming comment
            a = 5 * 4
        """.trimIndent()
        val cleanedUnclosed = JarvishResponseFormatter.cleanTextKeepingLines(unclosed)
        assertTrue(cleanedUnclosed.contains("# streaming comment"))
        assertTrue(cleanedUnclosed.contains("a = 5 * 4"))
    }

    @Test
    fun voiceFormatterStripsCodeUrlsAndMarkdown() {
        val raw = """
            [HAPPY] **Boss**, yeh raha code:
            ```kotlin
            fun test() = println("secret")
            ```
            Visit https://example.com for details.
        """.trimIndent()
        val spoken = JarvishResponseFormatter.formatForVoice(raw, maxWords = 20)
        assertFalse(spoken.contains("```"))
        assertFalse(spoken.contains("https://"))
        assertFalse(spoken.contains("**"))
    }

    @Test
    fun sourcesParserSupportsBulletsMarkdownNumberedAndBlocksUnsafeSchemes() {
        val content = """
            Boss, yeh rahi taaza jankari.

            Sources:
            • Kotlin Docs — https://kotlinlang.org/docs/home.html
            1. [Android Developers](https://developer.android.com)
            - Duplicate — https://kotlinlang.org/docs/home.html
            - Unsafe — javascript:alert(1)
        """.trimIndent()

        val (body, sources) = extractSourcesBlock(content)
        assertEquals("Boss, yeh rahi taaza jankari.", body)
        assertEquals(2, sources.size)
        assertEquals("Kotlin Docs", sources[0].title)
        assertEquals("Android Developers", sources[1].title)

        val hindiHeader = "जवाब।\n\nस्रोत:\n• BBC Hindi — https://www.bbc.com/hindi"
        val (_, hiSources) = extractSourcesBlock(hindiHeader)
        assertEquals(1, hiSources.size)
    }

    @Test
    fun parseAssistantSegmentsSplitsTextAndCodeCards() {
        val msg = "Pehle samjho:\n```kotlin\nval a = 1\n```\nPhir chalao."
        val segs = parseAssistantSegments(msg)
        assertEquals(3, segs.size)
        assertTrue(segs[0] is AssistantMessageSegment.PlainText)
        assertEquals("kotlin", (segs[1] as AssistantMessageSegment.CodeBlock).language)
        assertTrue(segs[2] is AssistantMessageSegment.PlainText)
    }

    @Test
    fun mindBusLifecycleTracksRealStepsSearchAndFollowUps() {
        JarvishMindBus.begin("kotlin coroutine code", "Code & Logic")
        assertTrue(JarvishMindBus.state.value.isActive)
        assertEquals("Code & Logic", JarvishMindBus.state.value.detectedMode)

        JarvishMindBus.recordStep("gemini_think", "Soch raha hoon", "Altara Pro", done = false)
        JarvishMindBus.recordSearchActivity(listOf("kotlin coroutines", "kotlin coroutines"), sourceCount = 3)
        JarvishMindBus.recordSearchActivity(listOf("suspend fun"), sourceCount = 2) // should keep max = 3

        val mid = JarvishMindBus.state.value
        assertEquals(3, mid.sourceCount)
        assertEquals(listOf("kotlin coroutines", "suspend fun"), mid.searchQueries)

        JarvishMindBus.finish("kotlin coroutine code", "```kotlin\nfun main() {}\n```\nComplete code explanation here.", showFollowUps = true)
        val done = JarvishMindBus.state.value
        assertFalse(done.isActive)
        assertTrue(done.steps.all { it.done })
        assertTrue(done.followUpSuggestions.isNotEmpty())

        JarvishMindBus.clear()
        assertTrue(JarvishMindBus.state.value.steps.isEmpty())
    }

    @Test
    fun dataEngineNormalizesHinglishQueries() {
        assertEquals(
            "how to make cartoon 2d",
            JarvishDataEngine.normalizeSearchQuery("kartune bnana hai 2d"),
        )
        assertEquals(
            "coding learn",
            JarvishDataEngine.normalizeSearchQuery("koding sikho"),
        )
    }

    @Test
    fun knowledgePackAndRoomRagRecallAllTrainedStoriesAnd2dGuides() = runTest {
        assertTrue(JarvishAdvancedKnowledgePack.PACK_VERSION >= 4)
        val sources = JarvishAdvancedKnowledgePack.docs.map { it.source }.toSet()
        assertTrue(sources.contains("jarvish_pack_v3:raghav_madhav_mastery_story"))
        assertTrue(sources.contains("jarvish_pack_v4:babuji_purani_cycle_2d_script"))
        assertTrue(sources.contains("jarvish_pack_v4:2d_skill_apps_settings_guide"))

        val trainer = JarvishTrainingEngine.getInstance(context)
        trainer.seedPackNow()

        val babuji = trainer.tryAnswerFromTrainingVault("बाबूजी की पुरानी साइकिल की स्क्रिप्ट")
        assertNotNull(babuji)
        assertTrue(babuji!!.contains("बाबूजी") && babuji.contains("रोहन"))

        val tweencraft = trainer.tryAnswerFromTrainingVault("TweenCraft app 2D setting batao")
        assertNotNull(tweencraft)
        assertTrue(tweencraft!!.contains("TweenCraft") && tweencraft.contains("16:9"))

        val raghav = trainer.tryAnswerFromTrainingVault("राघव और माधव जी की कहानी")
        assertNotNull(raghav)
        assertTrue(raghav!!.contains("माधव") && raghav.contains("राघव"))
    }
}
