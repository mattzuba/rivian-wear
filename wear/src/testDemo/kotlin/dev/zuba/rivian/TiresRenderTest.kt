package dev.zuba.rivian

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.google.common.truth.Truth.assertWithMessage
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.PressureUnit
import dev.zuba.rivian.domain.TirePosition
import dev.zuba.rivian.domain.TireStatus
import dev.zuba.rivian.ui.TiresContent
import dev.zuba.rivian.ui.VEHICLE_DRAWING_TAG
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * Draws the tire screen on round screens of every size it must fit, checks where things ended
 * up, and writes PNG previews for review. Like [TileRenderTest], this is a renderer on a
 * development machine, not a watch.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TiresRenderTest : ScreenRenderTest() {

    /** Everything as wide and as tall as it can be: three digits, and a verdict of two words on every tire. */
    private val worst = snapshot("r1t_gen1").copy(
        tireUnit = PressureUnit.KPA,
        tirePressures = TirePosition.entries.associateWith { 288.0 },
        tireStatuses = TirePosition.entries.associateWith { TireStatus.WARNING_HARD },
    )
    private val punctures = worst.copy(tireStatuses = TirePosition.entries.associateWith { TireStatus.WARNING_PUNCTURE })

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
            onScreen({ TiresContent(state) }, sizeDp, fontScale) { activity, density ->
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
            onScreen({ TiresContent(state) }, sizeDp, fontScale) { _, density ->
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
        for ((id, warned) in listOf("r2_parked_hot" to null, "tires_warning" to TirePosition.REAR_LEFT, "tires_puncture" to TirePosition.FRONT_RIGHT)) {
            val state = viewState(snapshot(id))
            onScreen({ TiresContent(state) }, 228, 1f) { activity, density ->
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

    @Test fun `the Tires button is drawn in Details`() {
        for (id in listOf("r2_parked_hot", "tires_warning", "tires_puncture")) for ((sizeDp, fontScale) in listOf(192 to 1f, 192 to 1.3f, 228 to 1f)) {
            onDetailsButton("Tires", id, sizeDp, fontScale) { activity, _ -> save(shot(activity), "tires-button_${id}_${sizeDp}dp_x$fontScale") }
        }
    }

    @Test fun `the Tires button's icon takes the accent, and its warning stays amber`() {
        // The default accent is the warning's own amber, so only another one can tell them apart.
        val accent = Color(Accent.RIVIAN_BLUE.argb)
        try {
            runBlocking { context.container.accents.set(Accent.RIVIAN_BLUE) }
            for ((id, warned) in listOf("r2_parked_hot" to false, "tires_warning" to true)) onDetailsButton("Tires", id, 228, 1f) { activity, density ->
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
