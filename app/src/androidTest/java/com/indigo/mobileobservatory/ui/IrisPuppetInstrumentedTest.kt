package com.indigo.mobileobservatory.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.assistant.IrisModelFrames
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.indigo.mobileobservatory.ui.components.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class IrisPuppetInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private fun playerWithClips() = IrisPlayback(
        IrisMotionClips.load(InstrumentationRegistry.getInstrumentation().targetContext.assets)
    )

    @Test fun greetingControlsPlayEveryOriginalFrameWithTheSmileHold() {
        val player = playerWithClips()
        compose.setContent {
            Column {
                IrisPuppetButton(player, false)
                IrisPlaybackControl(player)
            }
        }
        compose.onNodeWithTag("iris-puppet").performClick()
        compose.onNodeWithTag("iris-motion-pause").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(player.paused)
            player.advance()
            assertEquals(0, player.frame)
        }
        compose.onNodeWithTag("iris-motion-pause").performClick()
        compose.runOnIdle {
            var duration = 0L
            for (frame in 0..26) {
                assertEquals(frame, player.frame)
                val dwell = player.frameMillis
                assertEquals(if (frame == 14) 800L else 80L, dwell)
                duration += dwell
                player.advance()
            }
            assertEquals(2880L, duration)
            assertEquals(IrisMotion.IDLE, player.motion)
            assertEquals(6, player.frame)
        }
        compose.onNodeWithTag("iris-puppet").performClick()
        compose.runOnIdle { assertEquals(IrisMotion.GREET, player.motion); assertEquals(0, player.frame) }
    }

    @Test fun modelDrawsDistinctOriginalExpressionsAndRedNightColors() {
        val player = playerWithClips()
        val red = mutableStateOf(false)
        compose.setContent {
            IrisPortrait(red.value, Modifier.size(100.dp, 132.dp).background(Color.Black).testTag("art"),
                playback = player)
        }
        val modeled = SemanticsMatcher.expectValue(IrisArtSourceKey, IrisArtSource.MODEL)
        compose.waitUntil(10_000) { compose.onAllNodes(modeled).fetchSemanticsNodes().isNotEmpty() }
        val portrait = compose.onNode(modeled)
        val poster = portrait.captureToImage().asAndroidBitmap()
        for ((motion, poses) in mapOf(
            IrisMotion.THINK to listOf(27, 28),
            IrisMotion.REPLY to listOf(14, 29, 30),
            IrisMotion.ERROR to listOf(31, 32)
        )) {
            compose.runOnIdle { player.play(motion) }
            var previous = poster
            for (pose in poses) {
                compose.runOnIdle {
                    while (player.motion == motion && player.frame != pose) player.advance()
                    assertEquals("Authored pose in ${motion.name}", pose, player.frame)
                }
                val visible = portrait.captureToImage().asAndroidBitmap()
                assertFalse("Pose $pose changes the resting image", poster.sameAs(visible))
                assertFalse("Different poses have visibly distinct artwork", previous.sameAs(visible))
                previous = visible
            }
        }
        compose.runOnIdle { red.value = true }
        val night = portrait.captureToImage().asAndroidBitmap()
        var illuminated = 0
        for (y in 0 until night.height step 3) for (x in 0 until night.width step 3) {
            val pixel = night.getPixel(x, y)
            assertEquals(0, pixel and 0x00ffff)
            if (android.graphics.Color.red(pixel) > 20) illuminated++
        }
        assertTrue("The original silhouette remains visible in red light", illuminated > 50)
    }

    @Test fun playbackClockAdvancesPausesResumesAndHonorsReducedMotion() {
        val player = playerWithClips()
        var scale = 1f
        compose.mainClock.autoAdvance = false
        compose.setContent {
            IrisPlaybackClock(player) { scale }
            Column {
                IrisPuppetButton(player, false)
                IrisPlaybackControl(player)
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("iris-puppet").performClick()
        compose.mainClock.advanceTimeBy(350)
        val reached = compose.runOnIdle { player.frame }
        assertTrue("The production clock must visibly advance", reached in 1..9)
        compose.onNodeWithTag("iris-motion-pause").performClick()
        compose.mainClock.advanceTimeBy(500)
        val held = compose.runOnIdle { assertTrue(player.paused); player.frame }
        assertEquals(reached, held)
        compose.onNodeWithTag("iris-motion-pause").performClick()
        compose.mainClock.advanceTimeBy(350)
        compose.runOnIdle {
            assertTrue("Resuming continues from the held frame", player.frame > held)
            scale = 0f
            player.play(IrisMotion.REPLY)
        }
        compose.mainClock.advanceTimeBy(300)
        compose.runOnIdle { assertEquals(IrisMotion.IDLE, player.motion); assertEquals(6, player.frame) }
    }

    @Test fun modelSpinnerKeepsTheGazeAndUsesTheOriginalBlinkOnEveryThirdTurn() {
        val player = playerWithClips()
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val model = requireNotNull(IrisModelFrames.load(assets))
        val atlas = assets.open("iris/iris.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        fun modelPixels(pose: Int): Bitmap {
            val rect = Rect().also { model.source(pose, atlas.width, atlas.height, it) }
            return Bitmap.createBitmap(atlas, rect.left, rect.top, rect.width(), rect.height())
        }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                IrisPortrait(false, Modifier.size(122.dp, 160.dp).background(Color.Black), playback = player)
            }
        }
        val modeled = SemanticsMatcher.expectValue(IrisArtSourceKey, IrisArtSource.MODEL)
        compose.waitUntil(10_000) { compose.onAllNodes(modeled).fetchSemanticsNodes().isNotEmpty() }
        val portrait = compose.onNode(modeled)
        val poster = portrait.captureToImage().asAndroidBitmap()
        val belowIndicator = poster.height * 36 / 100
        fun pose(motion: IrisMotion, index: Int): Bitmap {
            compose.runOnIdle {
                player.play(motion)
                while (player.motion == motion && player.frame != index) player.advance()
                assertEquals(index, player.frame)
            }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            return portrait.captureToImage().asAndroidBitmap()
        }
        fun regionMatches(a: Bitmap, b: Bitmap, start: Int, end: Int): Boolean {
            val left = IntArray(a.width)
            val right = IntArray(b.width)
            for (row in start until end) {
                a.getPixels(left, 0, a.width, 0, row, a.width, 1)
                b.getPixels(right, 0, b.width, 0, row, b.width, 1)
                if (!left.contentEquals(right)) return false
            }
            return true
        }
        val spin = listOf(27, 28, 33, 34, 35, 36, 37, 38)
        val third = listOf(27, 28, 33, 39, 40, 41, 37, 38)
        val clip = requireNotNull(player.clips?.get(IrisMotion.THINK))
        assertTrue(clip.loop)
        assertEquals(spin + spin + third, clip.beats.map { it.frame })
        assertTrue(clip.beats.all { it.millis == 120L })
        var previous = poster
        for (frame in spin) {
            val current = pose(IrisMotion.THINK, frame)
            assertTrue("Only the indicator moves at pose $frame",
                regionMatches(poster, current, belowIndicator, current.height))
            assertFalse(regionMatches(previous, current, 0, belowIndicator))
            previous = current
        }
        for ((thinkingFrame, originalFrame) in listOf(39 to 11, 40 to 12, 41 to 16)) {
            val blink = pose(IrisMotion.THINK, thinkingFrame)
            val source = pose(IrisMotion.GREET, originalFrame)
            val raw = modelPixels(thinkingFrame)
            val original = modelPixels(originalFrame)
            assertTrue("The face uses original blink pose $originalFrame",
                regionMatches(original, raw, raw.height * 36 / 100, raw.height))
            assertFalse("The active model visibly blinks",
                regionMatches(poster, blink, belowIndicator, blink.height))
            assertFalse(regionMatches(source, blink, 0, belowIndicator))
        }
    }

    @Test fun thinkingLoopsWhileTheRequestIsInFlightAndStopsWhenItFinishes() {
        val player = playerWithClips()
        val pending = mutableStateOf(true)
        var scale = 1f
        compose.mainClock.autoAdvance = false
        compose.setContent {
            IrisPlaybackClock(player, requestInFlight = { pending.value }, motionScale = { scale })
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { player.play(IrisMotion.THINK) }
        compose.mainClock.advanceTimeBy(6200)
        val afterTwoClips = compose.runOnIdle { assertEquals(IrisMotion.THINK, player.motion); player.frame }
        compose.mainClock.advanceTimeBy(150)
        compose.runOnIdle {
            assertNotEquals(afterTwoClips, player.frame)
            pending.value = false
        }
        compose.mainClock.advanceTimeBy(300)
        compose.runOnIdle {
            assertEquals(IrisMotion.IDLE, player.motion)
            pending.value = true
            scale = 0f
            player.play(IrisMotion.THINK)
        }
        compose.mainClock.advanceTimeBy(4000)
        compose.runOnIdle {
            assertEquals("Reduced motion shows a static in-flight indicator", 27, player.frame)
            pending.value = false
            player.play(IrisMotion.REPLY)
        }
        compose.mainClock.advanceTimeBy(300)
        compose.runOnIdle { assertEquals(IrisMotion.IDLE, player.motion); assertEquals(6, player.frame) }
    }

    @Test fun losingTheForegroundCancelsAnActiveClip() {
        val player = playerWithClips()
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { IrisPlaybackClock(player) }
        }
        compose.runOnIdle {
            player.play(IrisMotion.THINK)
            assertEquals(IrisMotion.THINK, player.motion)
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            assertEquals(IrisMotion.IDLE, player.motion)
            assertEquals(6, player.frame)
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            assertEquals(IrisMotion.IDLE, player.motion)
        }
    }
}
