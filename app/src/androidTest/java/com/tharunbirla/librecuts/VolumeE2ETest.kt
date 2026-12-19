package com.tharunbirla.librecuts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.material.slider.Slider
import com.tharunbirla.librecuts.models.EditOperation
import com.tharunbirla.librecuts.models.clipVolume
import com.tharunbirla.librecuts.models.masterVolume
import com.tharunbirla.librecuts.services.ExportService
import com.tharunbirla.librecuts.viewmodels.VideoEditingViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Verification harness (lives only on the verify/ branch, not part of the pull request).
 * Drives the real editor on a device: clip Volume panel, Overall Volume slider, preview gain,
 * undo/redo, split, and a real export through the app's own FFmpeg. Exported files and
 * screenshots are left in the app's external files dir for the workflow to pull and measure.
 */
@RunWith(AndroidJUnit4::class)
class VolumeE2ETest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val outDir: File by lazy { File(context.getExternalFilesDir(null), "volume-e2e").apply { mkdirs() } }
    private lateinit var mainVideo: File
    private lateinit var secondVideo: File
    private lateinit var music: File

    @Before
    fun setUp() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, "android.permission.POST_NOTIFICATIONS")
        }
        mainVideo = copyAsset("e2e_main.mp4")
        secondVideo = copyAsset("e2e_second.mp4")
        music = copyAsset("e2e_music.m4a")
    }

    // ── Scenario 1: one clip, clip volume ───────────────────────────────────

    @Test
    fun clipVolume_previewUndoMuteAndExport() {
        run {
            val activity = launchEditor()
            val viewModel = activity.viewModel()
            waitForClips(activity, 1)
            screenshot("10_editor_loaded")

            selectClip(activity, 0)
            screenshot("11_clip_toolbar_with_volume_button")
            tap(activity.findViewById(R.id.btnVideoVolume))
            waitUntil("volume panel visible") { activity.findViewById<View>(R.id.volumeEditingToolbar).visibility == View.VISIBLE }
            onMain {
                assertEquals(View.GONE, activity.findViewById<View>(R.id.videoEditingToolbar).visibility)
                assertEquals(1.0f, activity.findViewById<Slider>(R.id.sliderClipVolume).value, 0.001f)
                assertEquals("100%", activity.findViewById<TextView>(R.id.tvClipVolumeValue).text.toString())
            }
            screenshot("12_clip_volume_panel_100")

            // Drag from 100% to 50%: heard live, saved only on release, one undo step
            val slider = activity.findViewById<Slider>(R.id.sliderClipVolume)
            val undoBefore = viewModel.undoStack.value.size
            touch(slider, MotionEvent.ACTION_DOWN, 1.0f)
            touch(slider, MotionEvent.ACTION_MOVE, 0.75f)
            touch(slider, MotionEvent.ACTION_MOVE, 0.5f)
            onMain {
                assertEquals("50%", activity.findViewById<TextView>(R.id.tvClipVolumeValue).text.toString())
                assertEquals("preview follows the drag", 0.5f, activity.player().volume, 0.001f)
                assertEquals("nothing saved mid-drag", 1.0f, viewModel.ops().clipVolume(0), 0.001f)
                assertEquals("no undo step mid-drag", undoBefore, viewModel.undoStack.value.size)
            }
            screenshot("13_clip_volume_dragging_50")
            touch(slider, MotionEvent.ACTION_UP, 0.5f)
            waitUntil("clip volume saved at 50%") { viewModel.ops().clipVolume(0) == 0.5f }
            settle()
            onMain {
                assertEquals("one undo step per drag", undoBefore + 1, viewModel.undoStack.value.size)
                assertEquals(0.5f, activity.player().volume, 0.001f)
                assertTrue(viewModel.ops().any { it is EditOperation.VolumeMain })
            }

            // Tap straight to 150%: one undo step, preview amplified through LoudnessEnhancer
            tapSlider(slider, 1.5f)
            waitUntil("clip volume saved at 150%") { viewModel.ops().clipVolume(0) == 1.5f }
            settle()
            onMain {
                assertEquals("one undo step per tap", undoBefore + 2, viewModel.undoStack.value.size)
                assertEquals(1.0f, activity.player().volume, 0.001f)
                val enhancer = activity.enhancer()
                assertTrue("LoudnessEnhancer enabled above 100%", enhancer != null && enhancer.enabled)
                assertEquals(352f, enhancer!!.targetGain, 3f)
            }
            screenshot("14_clip_volume_150")

            // Undo and redo refresh the open panel and the preview
            tap(activity.findViewById(R.id.btnUndo))
            waitUntil("undo back to 50%") { viewModel.ops().clipVolume(0) == 0.5f }
            settle()
            onMain {
                assertEquals(0.5f, slider.value, 0.001f)
                assertEquals("50%", activity.findViewById<TextView>(R.id.tvClipVolumeValue).text.toString())
                assertEquals(0.5f, activity.player().volume, 0.001f)
                assertFalse("enhancer off at or below 100%", activity.enhancer()!!.enabled)
            }
            tap(activity.findViewById(R.id.btnRedo))
            waitUntil("redo to 150%") { viewModel.ops().clipVolume(0) == 1.5f }
            tap(activity.findViewById(R.id.btnUndo))
            waitUntil("undo back to 50% again") { viewModel.ops().clipVolume(0) == 0.5f }
            settle()

            // Top-bar mute: silences the preview, unmute returns to the clip's volume
            tap(activity.findViewById(R.id.btnMute))
            waitUntil("muted") { viewModel.ops().any { it is EditOperation.MuteAudio } }
            settle()
            onMain { assertEquals(0f, activity.player().volume, 0.001f) }
            screenshot("15_muted")
            tap(activity.findViewById(R.id.btnMute))
            waitUntil("unmuted") { viewModel.ops().none { it is EditOperation.MuteAudio } }
            settle()
            onMain { assertEquals(0.5f, activity.player().volume, 0.001f) }

            tap(activity.findViewById(R.id.btnCloseVolumeSheet))
            waitUntil("panel closed, clip toolbar back") {
                activity.findViewById<View>(R.id.volumeEditingToolbar).visibility == View.GONE &&
                    activity.findViewById<View>(R.id.videoEditingToolbar).visibility == View.VISIBLE
            }

            export(activity, "single_clip50.mp4")
        }
    }

    // ── Scenario 2: one clip, overall volume from Export Settings ───────────

    @Test
    fun overallVolume_fromExportSettingsAndExport() {
        run {
            val activity = launchEditor()
            val viewModel = activity.viewModel()
            waitForClips(activity, 1)

            // Save is disabled until the project has an edit; give it a harmless one
            // (the dropdown shares that gate), then remove it again through the slider path.
            selectClip(activity, 0)
            tap(activity.findViewById(R.id.btnVideoVolume))
            waitUntil("volume panel visible") { activity.findViewById<View>(R.id.volumeEditingToolbar).visibility == View.VISIBLE }
            tapSlider(activity.findViewById(R.id.sliderClipVolume), 0.95f)
            waitUntil("clip at 95%") { viewModel.ops().clipVolume(0) == 0.95f }
            settle()
            tap(activity.findViewById(R.id.btnCloseVolumeSheet))
            settle()

            tap(activity.findViewById(R.id.btnSaveDropdown))
            onDialogView(R.id.sliderMasterVolume) { view ->
                val slider = view as Slider
                assertEquals(1.0f, slider.value, 0.001f)
            }
            screenshot("20_export_settings_overall_volume_100")
            onDialogView(R.id.sliderMasterVolume) { view -> dispatchTapOnSlider(view as Slider, 1.5f) }
            waitUntil("overall volume saved at 150%") { viewModel.ops().masterVolume() == 1.5f }
            settle()
            onDialogView(R.id.tvMasterVolumeValue) { view -> assertEquals("150%", (view as TextView).text.toString()) }
            onMain {
                // 0.95 clip x 1.5 overall = 1.425 -> +3.08 dB
                assertEquals(1.0f, activity.player().volume, 0.001f)
                val enhancer = activity.enhancer()
                assertTrue(enhancer != null && enhancer.enabled)
                assertEquals(308f, enhancer!!.targetGain, 3f)
            }
            screenshot("21_export_settings_overall_volume_150")
            onDialogView(R.id.btnCloseSheet) { view -> dispatchTap(view) }
            settle()

            // Back to 100% on the clip removes its operation; overall volume alone remains
            selectClip(activity, 0)
            tap(activity.findViewById(R.id.btnVideoVolume))
            waitUntil("volume panel visible") { activity.findViewById<View>(R.id.volumeEditingToolbar).visibility == View.VISIBLE }
            tapSlider(activity.findViewById(R.id.sliderClipVolume), 1.0f)
            waitUntil("clip back at 100%") { viewModel.ops().none { it is EditOperation.VolumeMain } }
            settle()
            onMain { assertEquals(listOf("MasterVolume"), viewModel.ops().map { it.javaClass.simpleName }) }
            tap(activity.findViewById(R.id.btnCloseVolumeSheet))
            settle()

            export(activity, "single_overall150.mp4")
        }
    }

    // ── Scenario 3: two clips, per-clip volume, preview per clip, split ─────

    @Test
    fun twoClips_volumeFollowsTheClipAndExport() {
        run {
            val activity = launchEditor()
            val viewModel = activity.viewModel()
            waitForClips(activity, 1)

            onMain {
                val method = activity.javaClass.getDeclaredMethod("processMergeVideoUris", List::class.java)
                method.isAccessible = true
                method.invoke(activity, listOf(Uri.fromFile(secondVideo)))
            }
            waitForClips(activity, 2)
            screenshot("30_two_clips")

            selectClip(activity, 1)
            tap(activity.findViewById(R.id.btnVideoVolume))
            waitUntil("volume panel visible") { activity.findViewById<View>(R.id.volumeEditingToolbar).visibility == View.VISIBLE }
            tapSlider(activity.findViewById(R.id.sliderClipVolume), 2.0f)
            waitUntil("clip 2 saved at 200%") { viewModel.ops().clipVolume(1) == 2.0f }
            settle()
            onMain {
                assertEquals(1.0f, viewModel.ops().clipVolume(0), 0.001f)
                assertEquals("200%", activity.findViewById<TextView>(R.id.tvClipVolumeValue).text.toString())
                // Playhead is still on clip 1, which is untouched
                assertEquals(1.0f, activity.player().volume, 0.001f)
                assertTrue(activity.enhancer()?.enabled != true)
            }
            screenshot("31_clip2_volume_200")
            tap(activity.findViewById(R.id.btnCloseVolumeSheet))
            settle()

            // Move the playhead into clip 2: the preview gain switches to that clip's 200%
            seekTo(activity, 8000L)
            waitUntil("preview amplified inside clip 2") { activity.enhancer()?.enabled == true }
            onMain { assertEquals(602f, activity.enhancer()!!.targetGain, 3f) }

            // A boost that was given up on after repeated failures must come back once the
            // player settles again. Put the activity in exactly that state, then seek.
            onMain {
                val release = activity.javaClass.getDeclaredMethod("releasePreviewLoudnessEnhancer")
                release.isAccessible = true
                release.invoke(activity)
                activity.setPrivateField("previewAmplificationFailures", 5)
                assertNull(activity.enhancer())
                assertEquals(2.0f, activity.privateField<Float>("lastPreviewGain"), 0.001f)
            }
            step("given-up boost: seek inside clip 2")
            seekTo(activity, 8500L)
            waitUntil("given-up boost retried after the player settled") { activity.enhancer()?.enabled == true }
            onMain { assertEquals(602f, activity.enhancer()!!.targetGain, 3f) }

            seekTo(activity, 2000L)
            waitUntil("preview back to normal inside clip 1") { activity.enhancer()?.enabled == false }
            onMain { assertEquals(1.0f, activity.player().volume, 0.001f) }

            // Split clip 2 at the playhead: both halves keep 200%
            seekTo(activity, 9000L)
            settle()
            if (onMainGet { activity.selectedVideoIndex() } != 1) selectClip(activity, 1)
            tap(activity.findViewById(R.id.btnVideoSplit))
            waitForClips(activity, 3)
            onMain {
                assertEquals(listOf(1.0f, 2.0f, 2.0f), (0..2).map { viewModel.ops().clipVolume(it) })
            }
            screenshot("32_after_split")

            export(activity, "two_clips_clip2_200_split.mp4")
        }
    }

    // ── Scenario 4: a clip under a music track ──────────────────────────────

    @Test
    fun clipUnderMusicTrack_previewAndExport() {
        run {
            val activity = launchEditor()
            val viewModel = activity.viewModel()
            waitForClips(activity, 1)

            onMain {
                val method = activity.javaClass.getDeclaredMethod("processAudioSelected", Uri::class.java)
                method.isAccessible = true
                method.invoke(activity, Uri.fromFile(music))
            }
            waitUntil("music track added") { viewModel.ops().any { it is EditOperation.AddBackgroundAudio } }
            settle(2000)
            screenshot("40_music_track_added")
            export(activity, "music_control.mp4")

            selectClip(activity, 0)
            tap(activity.findViewById(R.id.btnVideoVolume))
            waitUntil("volume panel visible") { activity.findViewById<View>(R.id.volumeEditingToolbar).visibility == View.VISIBLE }
            tapSlider(activity.findViewById(R.id.sliderClipVolume), 0.5f)
            waitUntil("clip saved at 50%") { viewModel.ops().clipVolume(0) == 0.5f }
            settle(2500) // the player re-prepares and reports its tracks

            // The preview plays one audio track. Clip volume must apply only when that track is the clip's own.
            val groupId = onMainGet {
                activity.player().currentTracks.groups
                    .firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }?.mediaTrackGroup?.id
            }
            Log.i(TAG, "AUDIBLE audio group id under a music track: $groupId")
            File(outDir, "audible-audio-group.txt").writeText(groupId.toString())
            assertTrue("merged sources prefix their group ids: $groupId", groupId != null && Regex("^\\d+:.*").matches(groupId))
            val clipIsAudible = groupId!!.startsWith("0:")
            onMain { assertEquals(if (clipIsAudible) 0.5f else 1.0f, activity.player().volume, 0.001f) }
            screenshot("41_clip50_under_music")

            tap(activity.findViewById(R.id.btnCloseVolumeSheet))
            settle()
            export(activity, "music_clip50.mp4")
        }
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun copyAsset(name: String): File {
        val dir = File(context.filesDir, "e2e").apply { mkdirs() }
        val file = File(dir, name)
        instrumentation.context.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    /** Plain startActivity: ActivityScenario waits for an idle main thread, which this editor may never give. */
    private fun launchEditor(): VideoEditingActivity {
        step("launch editor")
        val intent = Intent(context, VideoEditingActivity::class.java)
            .putExtra("VIDEO_URI", Uri.fromFile(mainVideo))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        val ref = AtomicReference<VideoEditingActivity>()
        waitUntil("editor resumed", 60_000) {
            ref.set(resumedActivities().filterIsInstance<VideoEditingActivity>().firstOrNull())
            ref.get() != null
        }
        return ref.get()
    }

    private fun resumedActivities() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)

    @After
    fun tearDown() {
        onMain { resumedActivities().forEach { it.finish() } }
        SystemClock.sleep(2000)
    }

    private fun VideoEditingActivity.viewModel() = ViewModelProvider(this)[VideoEditingViewModel::class.java]
    private fun VideoEditingViewModel.ops(): List<EditOperation> = project.value?.operations ?: emptyList()

    @Suppress("UNCHECKED_CAST")
    private fun <T> VideoEditingActivity.privateField(name: String): T {
        val field = VideoEditingActivity::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(this) as T
    }

    private fun VideoEditingActivity.setPrivateField(name: String, value: Any?) {
        val field = VideoEditingActivity::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(this, value)
    }

    private fun VideoEditingActivity.player(): ExoPlayer = privateField("player")
    private fun VideoEditingActivity.enhancer(): LoudnessEnhancer? = privateField("previewLoudnessEnhancer")
    private fun VideoEditingActivity.selectedVideoIndex(): Int? = privateField("selectedVideoIndex")
    private fun VideoEditingActivity.segmentViews(): List<View> = privateField("activeSegmentViews")

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun <T> onMainGet(block: () -> T): T {
        val ref = AtomicReference<T>()
        instrumentation.runOnMainSync { ref.set(block()) }
        return ref.get()
    }

    /** The editor keeps animating, so waiting for an idle main thread can block forever. */
    private fun settle(ms: Long = 500) {
        SystemClock.sleep(ms)
        onMain { }
    }

    private fun step(message: String) {
        Log.i(TAG, "STEP $message")
    }

    private fun waitUntil(what: String, timeoutMs: Long = 30_000, condition: () -> Boolean) {
        Log.i(TAG, "WAIT $what")
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMainGet { runCatching(condition).getOrDefault(false) }) return
            SystemClock.sleep(100)
        }
        screenshot("FAILED_${what.replace(Regex("[^A-Za-z0-9]+"), "_")}")
        throw AssertionError("Timed out waiting for: $what")
    }

    private fun waitForClips(activity: VideoEditingActivity, count: Int) {
        step("waiting for $count clip(s)")
        waitUntil("$count clip(s) on the timeline", 90_000) {
            activity.privateField<Boolean>("isVideoLoaded") &&
                activity.segmentViews().size == count &&
                activity.findViewById<View>(R.id.loadingScreen).visibility != View.VISIBLE
        }
        settle()
    }

    private fun selectClip(activity: VideoEditingActivity, index: Int) {
        step("select clip $index")
        val alreadySelected = onMainGet {
            activity.selectedVideoIndex() == index && activity.findViewById<View>(R.id.videoEditingToolbar).visibility == View.VISIBLE
        }
        // Tapping a selected clip deselects it
        if (!alreadySelected) tap(onMainGet { activity.segmentViews()[index] })
        waitUntil("clip $index selected") {
            activity.selectedVideoIndex() == index &&
                activity.findViewById<View>(R.id.videoEditingToolbar).visibility == View.VISIBLE
        }
        settle()
    }

    private fun seekTo(activity: VideoEditingActivity, globalMs: Long) {
        onMain {
            val method = activity.javaClass.declaredMethods.first { it.name == "seekToGlobalPosition" && it.parameterTypes.size == 2 }
            method.isAccessible = true
            method.invoke(activity, globalMs, true)
        }
    }

    private fun dispatch(view: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        view.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun dispatchTap(view: View) {
        dispatch(view, MotionEvent.ACTION_DOWN, view.width / 2f, view.height / 2f)
        dispatch(view, MotionEvent.ACTION_UP, view.width / 2f, view.height / 2f)
    }

    private fun tap(view: View) {
        onMain {
            assertTrue("view is shown: ${view.resources.getResourceEntryName(view.id.takeIf { it != View.NO_ID } ?: R.id.loadingScreen)}", view.isShown)
            dispatchTap(view)
        }
        settle(250)
    }

    private fun sliderX(slider: Slider, value: Float): Float =
        slider.trackSidePadding + (value - slider.valueFrom) / (slider.valueTo - slider.valueFrom) * slider.trackWidth

    private fun touch(slider: Slider, action: Int, value: Float) {
        onMain { dispatch(slider, action, sliderX(slider, value), slider.height / 2f) }
        settle(150)
    }

    private fun dispatchTapOnSlider(slider: Slider, value: Float) {
        dispatch(slider, MotionEvent.ACTION_DOWN, sliderX(slider, value), slider.height / 2f)
        dispatch(slider, MotionEvent.ACTION_UP, sliderX(slider, value), slider.height / 2f)
    }

    private fun tapSlider(slider: Slider, value: Float) {
        onMain {
            assertTrue("slider is shown", slider.isShown)
            dispatchTapOnSlider(slider, value)
        }
        settle(250)
    }

    /** Runs [block] on a view that lives in the Export Settings bottom sheet (a separate window). */
    private fun onDialogView(id: Int, block: (View) -> Unit) {
        waitUntil("bottom sheet view ${context.resources.getResourceEntryName(id)}") { findInAnyWindow(id) != null }
        settle(600) // let the sheet finish sliding up
        onMain { block(findInAnyWindow(id)!!) }
        settle(250)
    }

    @Suppress("UNCHECKED_CAST")
    private fun findInAnyWindow(id: Int): View? {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        val field = global.getDeclaredField("mViews")
        field.isAccessible = true
        val roots = field.get(instance) as List<View>
        return roots.asReversed().firstNotNullOfOrNull { root -> root.findViewById<View>(id)?.takeIf { it.isShown } }
    }

    private fun screenshot(name: String) {
        try {
            SystemClock.sleep(400)
            val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
            File(outDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
            Log.w(TAG, "screenshot $name failed: ${e.message}")
        }
    }

    /** Taps the real Save button and waits for ExportService to finish, then keeps a copy of the result. */
    private fun export(activity: VideoEditingActivity, fileName: String) {
        step("export $fileName")
        val latch = CountDownLatch(1)
        val savedUri = AtomicReference<String?>()
        val error = AtomicReference<String?>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                when (intent?.action) {
                    ExportService.ACTION_EXPORT_SUCCESS -> savedUri.set(intent.getStringExtra(ExportService.EXTRA_SAVED_URI))
                    ExportService.ACTION_EXPORT_FAILURE -> error.set(intent.getStringExtra(ExportService.EXTRA_ERROR) ?: "unknown error")
                    else -> return
                }
                latch.countDown()
            }
        }
        val filter = IntentFilter().apply {
            addAction(ExportService.ACTION_EXPORT_SUCCESS)
            addAction(ExportService.ACTION_EXPORT_FAILURE)
        }
        LocalBroadcastManager.getInstance(context).registerReceiver(receiver, filter)
        try {
            onMain {
                val command = activity.viewModel().buildConsolidatedFFmpegCommand(
                    activity.privateField<File>("tempInputFile").absolutePath, "OUT", null, activity
                )
                Log.i(TAG, "EXPORT $fileName COMMAND: $command")
                File(outDir, "$fileName.command.txt").writeText(command ?: "null")
            }
            tap(activity.findViewById(R.id.btnSaveText))
            assertTrue("export of $fileName finished within 5 minutes", latch.await(5, TimeUnit.MINUTES))
            assertNull("export of $fileName failed: ${error.get()?.take(3000)}", error.get())
            val uri = Uri.parse(savedUri.get())
            context.contentResolver.openInputStream(uri)!!.use { input ->
                File(outDir, fileName).outputStream().use { input.copyTo(it) }
            }
            Log.i(TAG, "EXPORT $fileName saved from $uri (${File(outDir, fileName).length()} bytes)")
            waitUntil("export screen closed") { !activity.viewModel().uiState.value.isExporting }
            settle()
            screenshot("export_done_${fileName.removeSuffix(".mp4")}")
        } finally {
            LocalBroadcastManager.getInstance(context).unregisterReceiver(receiver)
        }
    }

    private companion object {
        const val TAG = "VolumeE2E"
    }
}
