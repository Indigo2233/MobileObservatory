package com.indigo.mobileobservatory.ui

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.core.graphics.ColorUtils
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.recording.MediaCategory
import com.indigo.mobileobservatory.recording.MediaLibrary
import com.indigo.mobileobservatory.ui.screens.PlayerScreen
import com.indigo.mobileobservatory.ui.theme.MobileObservatoryTheme
import com.indigo.mobileobservatory.ui.screens.mediaVideoViewIntent
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaLibraryInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private var externalVideo: File? = null

    @Before fun fixtures() { root = File(context.cacheDir, "media-library-${UUID.randomUUID()}").apply { check(mkdirs()) } }
    @After fun cleanUp() { root.deleteRecursively(); externalVideo?.delete() }

    @Test fun importAndPostStackingAreDistinctAdjacentLibraryActions() {
        val imported = AtomicInteger(); val stacked = AtomicInteger()
        compose.setContent { MaterialTheme {
            PlayerScreen(File(root, "recordings"), File(root, "captures"), isWorkspace = true,
                initialCategory = MediaCategory.RECENT, onBack = {},
                onImport = { imported.incrementAndGet() }, onPostStack = { stacked.incrementAndGet() })
        } }
        compose.onNodeWithTag("media-import").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, imported.get()); assertEquals(0, stacked.get()) }
        compose.onNodeWithTag("media-post-stack").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, imported.get()); assertEquals(1, stacked.get()) }
    }

    @Test fun exportedPngOpensDirectlyThenReturnsToCallingTask() {
        val result = File(root, "captures/JPG/stack-live-fixture.png").apply { parentFile!!.mkdirs() }
        val bitmap = Bitmap.createBitmap(8, 6, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xffa07040.toInt())
        result.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }; bitmap.recycle()
        File(result.parentFile, "ordinary.jpg").writeBytes(byteArrayOf(1))
        File(result.parentFile, "stack-live-fixture.json").writeText("{}")
        val returned = AtomicInteger()
        compose.setContent { MaterialTheme {
            PlayerScreen(File(root, "recordings"), File(root, "captures"),
                initialFile = result, initialCategory = MediaCategory.STACK_RESULTS, onBack = { returned.incrementAndGet() })
        } }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(context.getString(R.string.image_desc)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(context.getString(R.string.image_desc)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.back)).performClick()
        compose.runOnIdle { assertEquals(1, returned.get()) }
    }

    @Test fun resultsLibraryFindsExportWithoutShowingOrdinaryImagesOrSidecars() {
        val result = File(root, "captures/JPG/stack-live-fixture.png").apply {
            parentFile!!.mkdirs(); writeBytes(byteArrayOf(1))
        }
        File(result.parentFile, "ordinary.jpg").writeBytes(byteArrayOf(1))
        File(result.parentFile, "stack-live-fixture.json").writeText("{}")
        compose.setContent { MaterialTheme {
            PlayerScreen(File(root, "recordings"), File(root, "captures"),
                initialCategory = MediaCategory.STACK_RESULTS, onBack = {})
        } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(result.name).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(context.getString(R.string.media_category_results)).assertIsSelected()
        compose.onNodeWithText(result.name).assertIsDisplayed()
        compose.onNodeWithText("ordinary.jpg").assertDoesNotExist()
        compose.onNodeWithText("stack-live-fixture.json").assertDoesNotExist()
    }

    @Test fun fileListExcludesActiveRecordingAndKeepsStackActionInTheFileMenu() {
        val folder = File(root, "recordings/SER").apply { mkdirs() }
        val ready = File(folder, "finished.ser").apply { writeBytes(byteArrayOf(1)) }
        val active = File(folder, "recording-now.ser").apply { writeBytes(byteArrayOf(2)) }
        val selected = AtomicReference<File?>()
        assertEquals(listOf(ready.name), MediaLibrary.list(File(root, "recordings"), File(root, "captures"), MediaCategory.SER_PSER, active).map { it.name })
        compose.setContent { MaterialTheme {
            PlayerScreen(File(root, "recordings"), File(root, "captures"), onStackFile = { selected.set(it) },
                excludeFile = active, onBack = {})
        } }
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(ready.name).fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: Throwable) {
            println("Media fixture exists=${ready.exists()}; index=${MediaLibrary.list(File(root, "recordings"), File(root, "captures"), MediaCategory.SER_PSER, active).map { it.name }}")
            println(compose.onRoot(useUnmergedTree = true).printToString())
            throw failure
        }
        compose.onNodeWithText(active.name).assertDoesNotExist()
        compose.onNodeWithTag("media-file-menu-${ready.name}").performClick()
        compose.onNodeWithText(context.getString(R.string.media_stack_action)).assertIsDisplayed()
        compose.onNodeWithTag("media-stack-${ready.name}").performClick()
        assertEquals(ready.absolutePath, selected.get()?.absolutePath)
        assertTrue(active.isFile)
    }

    private fun visibleRow(name: String): Boolean = compose.onAllNodesWithText(name, useUnmergedTree = true)
        .fetchSemanticsNodes().any { !it.boundsInRoot.isEmpty }

    @Test fun libraryOwnsItsBackgroundAndMaintainsReadableRowsAcrossThemes() {
        val folder = File(root, "captures/JPG").apply { check(mkdirs()) }
        val files = List(6) { index ->
            File(folder, "M42-2026-01-15-${101 + index}.jpg").apply {
                writeBytes(ByteArray(4096))
                check(setLastModified(1_768_500_000_000L - 60_000L * index))
            }
        }
        val mode = mutableIntStateOf(0)
        compose.setContent {
            val theme = mode.intValue
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (theme == 3) 2f else 1f)) {
                val content: @Composable () -> Unit = {
                    PlayerScreen(File(root, "recordings"), File(root, "captures"),
                        initialCategory = MediaCategory.PHOTOS, onBack = {})
                }
                if (theme == 0) MaterialTheme(content = content)
                else MobileObservatoryTheme(redNightMode = theme == 2, content = content)
            }
        }

        listOf("light", "dark", "red", "double").forEachIndexed { index, name ->
            compose.runOnIdle { mode.intValue = index }
            compose.waitUntil(15_000) { visibleRow(files.first().name) }
            compose.onNodeWithTag("media-category-PHOTOS").assertIsSelected().assertIsDisplayed()
            compose.onNodeWithTag("media-category-RECENT").assertIsNotSelected()
            val resultTab = compose.onNodeWithTag("media-category-STACK_RESULTS")
            if (index == 0 || context.resources.configuration.locales[0].language == "zh" &&
                context.resources.configuration.screenWidthDp >= 360) resultTab.assertIsDisplayed()
            for (node in listOf(
                compose.onNodeWithText(files.first().name, useUnmergedTree = true),
                compose.onNodeWithText(context.getString(R.string.media_library_title), useUnmergedTree = true),
                compose.onNodeWithText(context.getString(R.string.media_category_photos), useUnmergedTree = true)
            )) {
                val ink = node.assertIsDisplayed().captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
                val pixels = IntArray(ink.width * ink.height)
                ink.getPixels(pixels, 0, ink.width, 0, 0, ink.width, ink.height)
                val colors = pixels.asIterable().groupingBy { it }.eachCount()
                val background = colors.maxBy { it.value }.key
                val contrast = colors.filterValues { it >= 3 }.keys.maxOf { ColorUtils.calculateContrast(it, background) }
                assertTrue("$name contrast $contrast", contrast >= 4.5)
            }
            val image = compose.onNodeWithTag("media-browser").captureToImage().asAndroidBitmap()
            File(context.cacheDir, "media-browser-$name.png").outputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    @Test fun singleAndBatchTrashKeepTheListNearTheDeletedRows() {
        val recordings = File(root, "recordings")
        val folder = File(root, "captures/JPG").apply { check(mkdirs()) }
        val files = List(40) { index ->
            File(folder, "capture-${index}.jpg").apply {
                writeBytes(byteArrayOf(1))
                check(setLastModified(1_700_000_000_000L - index * 1000L))
            }
        }
        compose.setContent { MaterialTheme {
            PlayerScreen(recordings, File(root, "captures"), initialCategory = MediaCategory.PHOTOS, onBack = {})
        } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(files.first().name).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("media-file-list").performScrollToIndex(16)
        compose.onNodeWithTag("media-file-menu-${files[16].name}").performClick()
        compose.onNodeWithText(context.getString(R.string.media_move_to_trash)).performClick()
        compose.onNodeWithTag("media-confirm-trash").performClick()
        val trash = File(recordings, ".trash")
        compose.waitUntil(10_000) { !files[16].exists() && File(trash, files[16].name).isFile }
        // LazyColumn retains prefetched nodes, including their last bounds. Check the current
        // data via its key index and the actual viewport, not the existence of cached text nodes.
        fun checkAnchor(firstSurvivor: Int) {
            compose.waitUntil(10_000) {
                val list = compose.onNodeWithTag("media-file-list").fetchSemanticsNode().config
                val indexOf = list[SemanticsProperties.IndexForKey]
                val scroll = list[SemanticsProperties.VerticalScrollAxisRange].value()
                (16 until firstSurvivor).all { indexOf(files[it].absolutePath) < 0 } &&
                    indexOf(files[firstSurvivor].absolutePath) == 16 && scroll >= 15f && scroll < 17f
            }
            compose.onNodeWithText(files[firstSurvivor].name).assertIsDisplayed()
            compose.onNodeWithTag("media-file-menu-${files[firstSurvivor].name}").assertIsDisplayed().assertIsEnabled()
        }
        checkAnchor(17)

        compose.onNodeWithText(files[17].name).performTouchInput { longClick() }
        compose.onNodeWithText(files[18].name).performClick()
        compose.onNodeWithTag("media-batch-trash").performClick()
        compose.onNodeWithText(context.getString(R.string.media_move_selected, 2)).assertIsDisplayed()
        compose.onNodeWithTag("media-confirm-trash").performClick()
        compose.waitUntil(10_000) {
            files.slice(16..18).all { !it.exists() && File(trash, it.name).isFile } &&
                compose.onAllNodesWithTag("media-batch-trash").fetchSemanticsNodes().isEmpty()
        }
        checkAnchor(19)
    }

    @Test fun mp4UsesProviderContentUriWithReadOnlyGrantAndReadableOriginalBytes() {
        val video = File(context.getExternalFilesDir("recordings"), "qa-${UUID.randomUUID()}.mp4")
        externalVideo = video
        val bytes = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
        video.writeBytes(bytes)
        val intent = mediaVideoViewIntent(context, video)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("video/mp4", intent.type)
        assertEquals("content", intent.data!!.scheme)
        assertEquals("${context.packageName}.fileprovider", intent.data!!.authority)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val readBack = context.contentResolver.openInputStream(intent.data!!)!!.use { it.readBytes() }
        assertArrayEquals(bytes, readBack)
    }
}
