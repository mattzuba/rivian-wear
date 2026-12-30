package dev.zuba.rivian

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.ClosureState
import dev.zuba.rivian.domain.DoorPosition
import dev.zuba.rivian.domain.Opening
import dev.zuba.rivian.domain.RearKind
import dev.zuba.rivian.domain.VehicleHealth
import dev.zuba.rivian.domain.VehicleSnapshot
import dev.zuba.rivian.ui.DoorsContent
import dev.zuba.rivian.ui.VEHICLE_DRAWING_TAG
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * Draws the door screen on round screens of every size it must fit, checks where things ended up,
 * and writes PNG previews for review.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DoorsRenderTest : ScreenRenderTest() {

    /** Reports every size that fails, not only the first. */
    @get:Rule val failures = ErrorCollector()

    private val allOpen = snapshot("doors_all_open")

    /** The widest words under and over the widest drawing. */
    private val moving = allOpen.copy(frunkState = ClosureState.OPENING, rearState = ClosureState.OPENING)

    private val cases = mapOf(
        "r2_all-closed" to snapshot("r2_parked_hot"),
        "r2_all-open" to allOpen,
        "r2_one-open" to snapshot("doors_one_open"),
        "r2_one-missing" to snapshot("doors_one_missing"),
        "r2_moving" to moving,
        "r2_frunk-open" to snapshot("frunk_open"),
        "r2_nothing-but-one-door" to snapshot("doors_none").copy(
            doors = mapOf(DoorPosition.FRONT_LEFT to ClosureState.CLOSED), frunkState = null, rearState = null,
        ),
        "no-rear" to allOpen.copy(rearKind = RearKind.NONE, rearState = null),
        "r1t_all-closed" to snapshot("r1t_gen1"),
        "r1t_tailgate-open" to snapshot("r1t_tailgate_open"),
        "r1t_all-open" to allOpen.copy(rearKind = RearKind.TAILGATE),
        "r2_stale" to allOpen.copy(health = VehicleHealth.STALE),
    )

    @Test fun `every state is clear of the round edge, the vehicle and the others, at every size and font`() {
        for ((id, snapshot) in cases) for (sizeDp in listOf(192, 204, 228)) for (fontScale in listOf(1f, 1.3f)) {
            val state = viewState(snapshot)
            val openings = state.doors!!.openings
            val where = "$id at $sizeDp dp, font x$fontScale"
            onScreen({ DoorsContent(state) }, sizeDp, fontScale) { activity, density -> failures.checkSucceeds {
                save(shot(activity), "doors-screen_${id}_${sizeDp}dp_x$fontScale")
                val vehicle = compose.onNodeWithTag(VEHICLE_DRAWING_TAG).box(density)
                fun labels() = openings.associate { it.opening to compose.onNodeWithContentDescription(it.spoken).box(density) }
                val labels = labels()
                val title = compose.onNodeWithText("Doors").box(density)
                assertWithMessage("$where: the title inside the screen").that(clearance(title, sizeDp)).isAtLeast(1f)

                val all = labels.entries.map { it.key.name to it.value } + ("the vehicle" to vehicle) + ("the title" to title)
                for (i in all.indices) for (j in i + 1 until all.size) {
                    assertWithMessage("$where: ${all[i].first} over ${all[j].first}").that(all[i].second.overlaps(all[j].second)).isFalse()
                }

                fun at(opening: Opening) = labels.getValue(opening).center
                val left = listOf(at(Opening.FRONT_LEFT_DOOR), at(Opening.REAR_LEFT_DOOR))
                val right = listOf(at(Opening.FRONT_RIGHT_DOOR), at(Opening.REAR_RIGHT_DOOR))
                for (side in listOf(left, right)) assertWithMessage("$where: front above rear").that(side[0].y).isLessThan(side[1].y)
                assertWithMessage("$where: left of the vehicle").that(left.maxOf { it.x }).isLessThan(vehicle.left)
                assertWithMessage("$where: right of the vehicle").that(right.minOf { it.x }).isGreaterThan(vehicle.right)
                assertWithMessage("$where: the frunk before the nose").that(at(Opening.FRUNK).y).isLessThan(vehicle.top)
                labels[Opening.REAR]?.let { assertWithMessage("$where: the rear behind the tail").that(it.center.y).isGreaterThan(vehicle.bottom) }

                // All of it is on screen as the page opens. With a warning above it, the end may need a scroll.
                val cut = labels.filterValues { clearance(it, sizeDp) < 1f }.keys
                if (!state.status.warning) assertWithMessage("$where: cut off by the round edge").that(cut).isEmpty()
                if (cut.isNotEmpty()) {
                    compose.onNode(hasScrollToNodeAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, sizeDp * density) }
                    settle()
                    val scrolled = labels()
                    for (opening in cut) assertWithMessage("$where: $opening after scrolling").that(clearance(scrolled.getValue(opening), sizeDp)).isAtLeast(1f)
                }
            } }
        }
    }

    private fun Bitmap.has(color: Color, box: Rect, density: Float): Boolean =
        ((box.top * density).toInt() until (box.bottom * density).toInt()).any { y ->
            ((box.left * density).toInt() until (box.right * density).toInt()).any { x -> near(getPixel(x, y), color) }
        }

    /** The part of the drawing a thing is in: a side of the cabin before or behind its middle, or an end of the vehicle. */
    private fun partOf(vehicle: Rect, opening: Opening, sticksOut: Boolean): Rect {
        // The drawing is as tall as the vehicle, plus what an open rear adds. Its own coordinates run to 220 or 240.
        val unit = vehicle.height / if (sticksOut) 240 else 220
        fun rows(from: Int, to: Int, left: Float, right: Float) = Rect(left, vehicle.top + from * unit, right, vehicle.top + to * unit)
        val middle = vehicle.center.x
        return when (opening) {
            Opening.FRONT_LEFT_DOOR -> rows(70, 104, vehicle.left, middle)
            Opening.FRONT_RIGHT_DOOR -> rows(70, 104, middle, vehicle.right)
            Opening.REAR_LEFT_DOOR -> rows(104, 160, vehicle.left, middle)
            Opening.REAR_RIGHT_DOOR -> rows(104, 160, middle, vehicle.right)
            Opening.FRUNK -> rows(0, 66, vehicle.left, vehicle.right)
            Opening.REAR -> rows(185, 240, vehicle.left, vehicle.right)
        }
    }

    @Test fun `each reading is drawn and named at its own place, in the accent, and nothing else is`() {
        val closed = snapshot("r2_parked_hot")
        val readings = mapOf<Opening, (VehicleSnapshot) -> VehicleSnapshot>(
            Opening.FRONT_LEFT_DOOR to { it.copy(doors = it.doors + (DoorPosition.FRONT_LEFT to ClosureState.OPEN)) },
            Opening.FRONT_RIGHT_DOOR to { it.copy(doors = it.doors + (DoorPosition.FRONT_RIGHT to ClosureState.OPEN)) },
            Opening.REAR_LEFT_DOOR to { it.copy(doors = it.doors + (DoorPosition.REAR_LEFT to ClosureState.OPEN)) },
            Opening.REAR_RIGHT_DOOR to { it.copy(doors = it.doors + (DoorPosition.REAR_RIGHT to ClosureState.OPEN)) },
            Opening.FRUNK to { it.copy(frunkState = ClosureState.OPEN) },
            Opening.REAR to { it.copy(rearState = ClosureState.OPEN) },
        )
        assertThat(readings.keys).containsExactlyElementsIn(Opening.entries)
        for (rearKind in listOf(RearKind.LIFTGATE, RearKind.TAILGATE)) for ((opened, open) in readings) {
            val state = viewState(open(closed.copy(rearKind = rearKind)))
            onScreen({ DoorsContent(state) }, 228, 1f) { activity, density ->
                val shot = shot(activity)
                // The body stays in the middle of the screen, so a door that sticks out moves the drawing's middle.
                val vehicle = compose.onNodeWithTag(VEHICLE_DRAWING_TAG).box(density).let {
                    val half = maxOf(114 - it.left, it.right - 114)
                    Rect(114 - half, it.top, 114 + half, it.bottom)
                }
                val openings = state.doors!!.openings
                for (one in openings) {
                    val where = "$rearKind, $opened open: ${one.opening}"
                    val label = compose.onNodeWithContentDescription(one.spoken).box(density)
                    assertWithMessage("$where label").that(shot.has(ACCENT, label, density)).isEqualTo(one.opening == opened)
                    val part = partOf(vehicle, one.opening, sticksOut = opened == Opening.REAR)
                    assertWithMessage("$where drawn").that(shot.has(ACCENT, part, density)).isEqualTo(one.opening == opened)
                }
                // The same sides for the labels: front left is up and to the left.
                val center = compose.onNodeWithContentDescription(openings.single { it.opening == opened }.spoken).box(density).center
                val leftDoor = opened == Opening.FRONT_LEFT_DOOR || opened == Opening.REAR_LEFT_DOOR
                val rightDoor = opened == Opening.FRONT_RIGHT_DOOR || opened == Opening.REAR_RIGHT_DOOR
                assertWithMessage("$opened on the left").that(center.x < vehicle.left).isEqualTo(leftDoor)
                assertWithMessage("$opened on the right").that(center.x > vehicle.right).isEqualTo(rightDoor)
            }
        }
    }

    @Test fun `with everything closed or not reported the accent is used nowhere, and an open door is never amber`() {
        val whole = Rect(0f, 0f, 228f, 228f)
        for ((id, accented) in listOf("r2_parked_hot" to false, "doors_one_missing" to false, "doors_all_open" to true)) {
            val state = viewState(snapshot(id))
            onScreen({ DoorsContent(state) }, 228, 1f) { activity, density ->
                val shot = shot(activity)
                assertWithMessage("$id: the accent").that(shot.has(ACCENT, whole, density)).isEqualTo(accented)
                assertWithMessage("$id: amber").that(shot.has(AMBER, whole, density)).isFalse()
            }
        }
    }

    @Test fun `a door not reported is drawn unlike a closed one`() {
        fun door(id: String): Set<Int> {
            val state = viewState(snapshot(id))
            var colors = emptySet<Int>()
            onScreen({ DoorsContent(state) }, 228, 1f) { activity, density ->
                val shot = shot(activity)
                val vehicle = compose.onNodeWithTag(VEHICLE_DRAWING_TAG).box(density)
                val door = partOf(vehicle, Opening.FRONT_RIGHT_DOOR, sticksOut = false).let { Rect(it.right - 0.18f * vehicle.width, it.top + 8, it.right - 0.1f * vehicle.width, it.bottom - 4) }
                colors = ((door.top * density).toInt() until (door.bottom * density).toInt()).flatMap { y ->
                    ((door.left * density).toInt() until (door.right * density).toInt()).map { x -> shot.getPixel(x, y) }
                }.toSet()
            }
            return colors
        }
        val line = Color(0xFFA9A79F)
        assertThat(door("r2_parked_hot").any { near(it, line) }).isTrue()
        assertThat(door("doors_one_missing").any { near(it, line) }).isFalse()
    }

    @Test fun `light and dark accents are drawn for review`() {
        for (accent in listOf(Accent.GLACIER_WHITE, Accent.RIVIAN_BLUE, Accent.RED_CANYON, Accent.DEFAULT)) for ((id, snapshot) in mapOf("r2" to allOpen, "r1t" to allOpen.copy(rearKind = RearKind.TAILGATE))) {
            val state = viewState(snapshot)
            onScreen({ DoorsContent(state) }, 204, 1f, Color(accent.argb), Color(accent.onArgb)) { activity, density ->
                val shot = shot(activity)
                save(shot, "doors-screen_${id}_accent-${accent.name.lowercase()}")
                assertThat(shot.has(Color(accent.argb), Rect(0f, 0f, 204f, 204f), density)).isTrue()
            }
        }
    }

    @Test fun `the Doors button is drawn in Details, its icon in the accent and its words never amber`() {
        val accent = Accent.RIVIAN_BLUE
        try {
            runBlocking { context.container.accents.set(accent) }
            for (id in listOf("r2_parked_hot", "doors_all_open", "doors_one_open")) for ((sizeDp, fontScale) in listOf(192 to 1f, 192 to 1.3f, 228 to 1f)) {
                onDetailsButton("Doors", id, sizeDp, fontScale) { activity, density ->
                    val shot = shot(activity)
                    save(shot, "doors-button_${id}_${sizeDp}dp_x$fontScale")
                    val button = compose.onNodeWithText("Doors").box(density)
                    assertWithMessage("$id: accent in the button").that(shot.has(Color(accent.argb), button, density)).isTrue()
                    assertWithMessage("$id: amber in the button").that(shot.has(AMBER, button, density)).isFalse()
                }
            }
        } finally {
            runBlocking { context.container.accents.set(Accent.DEFAULT) }
        }
    }
}
