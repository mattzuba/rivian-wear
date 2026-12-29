package dev.zuba.rivian

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect as AndroidRect
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.zuba.rivian.demo.DemoBackend
import dev.zuba.rivian.demo.DemoScenarios
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.PressureUnit
import dev.zuba.rivian.domain.SetupState
import dev.zuba.rivian.domain.TirePosition
import dev.zuba.rivian.domain.TireStatus
import dev.zuba.rivian.domain.VehicleData
import dev.zuba.rivian.domain.VehicleSnapshot
import dev.zuba.rivian.domain.VehicleViewState
import dev.zuba.rivian.domain.ViewStateReducer
import dev.zuba.rivian.testing.NOW
import dev.zuba.rivian.testing.UTC_FORMATTER
import dev.zuba.rivian.ui.MainActivity
import dev.zuba.rivian.ui.TiresContent
import dev.zuba.rivian.ui.VEHICLE_DRAWING_TAG
import java.io.File
import java.time.Duration
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * Draws the tire screen on round screens of every size it must fit, checks where things ended
 * up, and writes PNG previews for review. Like [TileRenderTest], this is a renderer on a
 * development machine, not a watch.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TiresRenderTest {

    @get:Rule val compose = createEmptyComposeRule()

    private val outDir = File(System.getProperty("tilePreviewDir") ?: "build/outputs/tile-previews")

    init {
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
    }

    /** An accent no other part of the screen could be mistaken for, and the fixed color of warnings. */
    private val ACCENT = Color.Magenta
    private val AMBER = Color(0xFFFFB300)

    private fun Int.toColor() = Color(this)

    @After fun resetFont() = RuntimeEnvironment.setFontScale(1f)

    private fun viewState(snapshot: VehicleSnapshot): VehicleViewState =
        ViewStateReducer.reduce(VehicleData(SetupState.CONFIGURED, snapshot, lastReadAt = NOW), CommandStatus.Idle, NOW, true, UTC_FORMATTER)

    private fun snapshot(id: String): VehicleSnapshot = DemoScenarios.byId(id).also { assertThat(it.id).isEqualTo(id) }.snapshot!!

    /** Everything as wide and as tall as it can be: three digits, and a verdict of two words on every tire. */
    private val worst = snapshot("r1t_gen1").copy(
        tireUnit = PressureUnit.KPA,
        tirePressures = TirePosition.entries.associateWith { 288.0 },
        tireStatuses = TirePosition.entries.associateWith { TireStatus.WARNING_HARD },
    )
    private val punctures = worst.copy(tireStatuses = TirePosition.entries.associateWith { TireStatus.WARNING_PUNCTURE })

    private fun screen(sizeDp: Int, fontScale: Float) {
        RuntimeEnvironment.setQualifiers("w${sizeDp}dp-h${sizeDp}dp-round-xhdpi")
        RuntimeEnvironment.setFontScale(fontScale)
    }

    private fun settle() = repeat(10) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        compose.waitForIdle()
    }

    /** Draws the tire screen alone, as it opens, and hands it to [check] with the screen's density. */
    private fun onTireScreen(state: VehicleViewState, sizeDp: Int, fontScale: Float, check: (Activity, Float) -> Unit) {
        screen(sizeDp, fontScale)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java)
        val activity = controller.get()
        activity.setTheme(android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        controller.create()
        activity.setContent {
            MaterialTheme(MaterialTheme.colorScheme.copy(primary = ACCENT, background = Color.Black, onBackground = Color.White)) {
                AppScaffold { TiresContent(state) }
            }
        }
        controller.start().resume().visible()
        settle()
        val density = activity.resources.displayMetrics.density
        assertThat(activity.window.decorView.width).isEqualTo((sizeDp * density).toInt())
        check(activity, density)
        controller.pause().stop().destroy()
    }

    /** The screen as it looks now. */
    private fun shot(activity: Activity): Bitmap {
        val view = activity.window.decorView
        val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        var copied = -1
        PixelCopy.request(activity.window, AndroidRect(0, 0, view.width, view.height), shot, { copied = it }, Handler(Looper.getMainLooper()))
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(copied).isEqualTo(PixelCopy.SUCCESS)
        return shot
    }

    /** Writes [shot] as the round screen it is; the corners stay transparent, so the watch's shape is obvious. */
    private fun save(shot: Bitmap, name: String) {
        val round = Bitmap.createBitmap(shot.width, shot.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(shot, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        Canvas(round).drawCircle(shot.width / 2f, shot.height / 2f, shot.width / 2f, paint)
        outDir.mkdirs()
        File(outDir, "$name.png").outputStream().use { round.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Where a node is on the screen, in dp. */
    private fun SemanticsNodeInteraction.box(density: Float): Rect = fetchSemanticsNode().run {
        // The whole node, not only the part that is visible.
        Rect(positionInRoot, Offset(positionInRoot.x + size.width, positionInRoot.y + size.height))
    }.let { Rect(it.left / density, it.top / density, it.right / density, it.bottom / density) }

    /** The least distance in dp between the corners of [box] and the edge of a round screen. */
    private fun clearance(box: Rect, sizeDp: Int): Float {
        val center = sizeDp / 2f
        return center - listOf(box.topLeft, box.topRight, box.bottomLeft, box.bottomRight).maxOf { hypot(it.x - center, it.y - center) }
    }

    @Test fun `every figure is clear of the round edge, the vehicle and the others, at every size and font`() {
        val cases = mapOf(
            "r2" to snapshot("r2_parked_hot"), "r1t" to snapshot("r1t_gen1"), "warning" to snapshot("tires_warning"),
            "puncture" to snapshot("tires_puncture"), "bar" to snapshot("tires_bar"), "stale" to snapshot("stale_vehicle"),
            "worst" to worst, "punctures" to punctures,
        )
        for ((id, snapshot) in cases) for (sizeDp in listOf(192, 204, 228)) for (fontScale in listOf(1f, 1.3f)) {
            val state = viewState(snapshot)
            val tires = state.tires!!
            val where = "$id at $sizeDp dp, font x$fontScale"
            onTireScreen(state, sizeDp, fontScale) { activity, density ->
                save(shot(activity), "tires-screen_${id}_${sizeDp}dp_x$fontScale")
                val vehicle = compose.onNodeWithTag(VEHICLE_DRAWING_TAG).box(density)
                val labels = tires.tires.map { it to compose.onNodeWithContentDescription(it.spoken).box(density) }
                val title = compose.onNodeWithText(tires.title).box(density)
                assertWithMessage("$where: the title above the vehicle").that(title.bottom).isAtMost(vehicle.top)
                assertWithMessage("$where: the title inside the screen").that(clearance(title, sizeDp)).isAtLeast(1f)
                // On screen as the page opens, without scrolling.
                assertWithMessage("$where: the vehicle inside the screen").that(clearance(vehicle, sizeDp)).isAtLeast(1f)
                for ((tire, box) in labels) {
                    assertWithMessage("$where: ${tire.spoken} inside the screen").that(clearance(box, sizeDp)).isAtLeast(1f)
                    assertWithMessage("$where: ${tire.spoken} over the vehicle").that(box.overlaps(vehicle)).isFalse()
                    assertWithMessage("$where: ${tire.spoken} over the title").that(box.overlaps(title)).isFalse()
                }
                for (i in labels.indices) for (j in i + 1 until labels.size) {
                    assertWithMessage("$where: ${labels[i].first.spoken} over ${labels[j].first.spoken}").that(labels[i].second.overlaps(labels[j].second)).isFalse()
                }
                val (frontLeft, frontRight, rearLeft, rearRight) = labels.map { it.second.center }
                assertWithMessage("$where: front above rear").that(maxOf(frontLeft.y, frontRight.y)).isLessThan(minOf(rearLeft.y, rearRight.y))
                assertWithMessage("$where: left beside right").that(maxOf(frontLeft.x, rearLeft.x)).isLessThan(minOf(frontRight.x, rearRight.x))
            }
        }
    }

    @Test fun `a verdict is never broken in the middle of a word`() {
        fun heights(status: TireStatus, sizeDp: Int, fontScale: Float): List<Float> {
            val state = viewState(worst.copy(tireStatuses = TirePosition.entries.associateWith { status }))
            var heights = emptyList<Float>()
            onTireScreen(state, sizeDp, fontScale) { _, density ->
                heights = state.tires!!.tires.map { compose.onNodeWithContentDescription(it.spoken).box(density).height }
            }
            return heights
        }
        for (sizeDp in listOf(192, 204, 228)) for (fontScale in listOf(1f, 1.3f)) {
            // "Check" is short enough for one line anywhere, so "Puncture" must be no taller.
            assertWithMessage("$sizeDp dp, font x$fontScale")
                .that(heights(TireStatus.WARNING_PUNCTURE, sizeDp, fontScale)).isEqualTo(heights(TireStatus.WARNING_SOFT, sizeDp, fontScale))
        }
    }

    @Test fun `only a warned tire is amber, and the accent is used nowhere`() {
        fun near(pixel: Int, color: Color) = pixel.toColor().let {
            abs(it.red - color.red) < 0.03f && abs(it.green - color.green) < 0.03f && abs(it.blue - color.blue) < 0.03f
        }
        for ((id, warned) in listOf("r2_parked_hot" to null, "tires_warning" to TirePosition.REAR_LEFT, "tires_puncture" to TirePosition.FRONT_RIGHT)) {
            val state = viewState(snapshot(id))
            onTireScreen(state, 228, 1f) { activity, density ->
                val shot = shot(activity)
                val vehicle = compose.onNodeWithTag(VEHICLE_DRAWING_TAG).box(density)
                for (tire in state.tires!!.tires) {
                    val label = compose.onNodeWithContentDescription(tire.spoken).box(density)
                    // The outer half of the wheel, which the body does not cover, level with its label.
                    val x = if (label.center.x < vehicle.center.x) vehicle.left + 3 else vehicle.right - 3
                    val wheel = shot.getPixel((x * density).toInt(), (label.center.y * density).toInt())
                    assertWithMessage("$id: ${tire.position} wheel in amber").that(near(wheel, AMBER)).isEqualTo(tire.position == warned)
                    val words = (label.top * density).toInt() until (label.bottom * density).toInt()
                    val amber = words.any { y -> ((label.left * density).toInt() until (label.right * density).toInt()).any { near(shot.getPixel(it, y), AMBER) } }
                    assertWithMessage("$id: ${tire.position} label in amber").that(amber).isEqualTo(tire.position == warned)
                }
                val accented = (0 until shot.height).any { y -> (0 until shot.width).any { near(shot.getPixel(it, y), ACCENT) } }
                assertWithMessage("$id: the accent on screen").that(accented).isFalse()
            }
        }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val backend = context.container.repository as DemoBackend

    /** Opens Details with the whole Tires button on screen. */
    private fun onTiresButton(id: String, sizeDp: Int, fontScale: Float, check: (Activity, Float) -> Unit) {
        screen(sizeDp, fontScale)
        runBlocking { backend.selectScenario(id) }
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            // A watch has no action bar; this simulated device adds one.
            scenario.onActivity { it.actionBar?.hide() }
            settle()
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Tires"))
            // That leaves the button at the bottom edge. Bring it up to where it can be seen whole.
            compose.onNode(hasScrollToNodeAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, sizeDp * 0.6f) }
            settle()
            lateinit var activity: Activity
            scenario.onActivity { activity = it }
            check(activity, activity.resources.displayMetrics.density)
        }
    }

    @Test fun `the Tires button is drawn in Details`() {
        for (id in listOf("r2_parked_hot", "tires_warning", "tires_puncture")) for ((sizeDp, fontScale) in listOf(192 to 1f, 192 to 1.3f, 228 to 1f)) {
            onTiresButton(id, sizeDp, fontScale) { activity, _ -> save(shot(activity), "tires-button_${id}_${sizeDp}dp_x$fontScale") }
        }
    }

    @Test fun `the Tires button's icon takes the accent, and its warning stays amber`() {
        // The default accent is the warning's own amber, so only another one can tell them apart.
        val accent = Color(Accent.RIVIAN_BLUE.argb)
        fun near(pixel: Int, color: Color) = pixel.toColor().let {
            abs(it.red - color.red) < 0.03f && abs(it.green - color.green) < 0.03f && abs(it.blue - color.blue) < 0.03f
        }
        try {
            runBlocking { context.container.accents.set(Accent.RIVIAN_BLUE) }
            for ((id, warned) in listOf("r2_parked_hot" to false, "tires_warning" to true)) onTiresButton(id, 228, 1f) { activity, density ->
                val shot = shot(activity)
                save(shot, "tires-button_${id}_228dp_x1.0_blue")
                val button = compose.onNodeWithText("Tires").box(density)
                fun count(color: Color) = ((button.top * density).toInt() until (button.bottom * density).toInt()).sumOf { y ->
                    ((button.left * density).toInt() until (button.right * density).toInt()).count { near(shot.getPixel(it, y), color) }
                }
                assertWithMessage("$id: accent in the button").that(count(accent)).isGreaterThan(100)
                assertWithMessage("$id: amber in the button").that(count(AMBER) > 0).isEqualTo(warned)
            }
        } finally {
            runBlocking { context.container.accents.set(Accent.DEFAULT) }
        }
    }
}
