package dev.zuba.rivian

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.ColorBuilders.ColorProp
import androidx.wear.protolayout.LayoutElementBuilders.Arc
import androidx.wear.protolayout.LayoutElementBuilders.ArcLine
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Layout
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.TimelineBuilders.TimelineEntry
import androidx.wear.protolayout.expression.VersionBuilders.VersionInfo
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.tiles.renderer.TileRenderer
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.zuba.rivian.demo.DemoBackend
import dev.zuba.rivian.demo.DemoGuards
import dev.zuba.rivian.demo.DemoScenarios
import dev.zuba.rivian.demo.DemoSettings
import dev.zuba.rivian.demo.InMemoryDemoSettingsStore
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.ClosureState
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.DoorPosition
import dev.zuba.rivian.domain.LockState
import dev.zuba.rivian.domain.Press
import dev.zuba.rivian.domain.SetupState
import dev.zuba.rivian.domain.TempUnit
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleData
import dev.zuba.rivian.domain.VehicleSnapshot
import dev.zuba.rivian.domain.VehicleViewState
import dev.zuba.rivian.domain.ViewStateReducer
import dev.zuba.rivian.domain.ringMark
import dev.zuba.rivian.domain.ringTip
import dev.zuba.rivian.testing.NOW
import dev.zuba.rivian.testing.UTC_FORMATTER
import dev.zuba.rivian.tile.NAME_CLEARANCE_DP
import dev.zuba.rivian.tile.RING_CLEARANCE_DP
import dev.zuba.rivian.tile.RING_INSET_DP
import dev.zuba.rivian.tile.RING_THICKNESS_DP
import dev.zuba.rivian.tile.RING_TIP_FADE_MILLIS
import dev.zuba.rivian.tile.TileModel
import dev.zuba.rivian.tile.buildTile
import dev.zuba.rivian.tile.rivianTileLayout
import dev.zuba.rivian.tile.tileName
import dev.zuba.rivian.ui.MainActivity
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers

/**
 * Renders the real tile layout with the real tile renderer, checks the battery ring pixel by
 * pixel, and writes PNG previews for layout review. This is a renderer on a development
 * machine, not a watch: it shows layout and geometry, not on-device font rendering.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TileRenderTest {

    /** The schema version of the renderer these tests draw with, as a current watch reports it. */
    private val CURRENT_RENDERER = VersionInfo.Builder().setMajor(1).setMinor(600).build()

    /** One frame of an animation. Divides the fade evenly, so a frame lands exactly on its end. */
    private val FRAME = Duration.ofMillis(15)

    init {
        // Draw through the hardware pipeline so rounded clips match a device.
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
    }

    private val outDir = File(System.getProperty("tilePreviewDir") ?: "build/outputs/tile-previews")

    private fun viewState(scenarioId: String, command: CommandStatus = CommandStatus.Idle): VehicleViewState = runBlocking {
        val clock = Clock.fixed(NOW, ZoneOffset.UTC)
        val backend = DemoBackend(clock, InMemoryDemoSettingsStore(DemoSettings(scenarioId = scenarioId, server = DemoBackend.DEMO_SERVER)))
        ViewStateReducer.reduce(backend.cached(), command, NOW, true, UTC_FORMATTER)
    }

    private class Rendered(val bitmap: Bitmap, val targets: List<Rect>, val lines: List<Pair<TextView, Rect>>, val density: Float) {
        val texts: List<Pair<String, Rect>> get() = lines.map { (view, box) -> view.text.toString() to box }
    }

    /**
     * Renders one state on a round screen of [sizeDp] inside a real (simulated) window, so
     * that rounded clipping is drawn the way a device draws it.
     *
     * @param animatedFor how long the tile's animations have run when it is captured, or null for
     *   a watch with animations turned off. Time moves only by this much, so every run draws the
     *   same frame.
     */
    private fun render(
        state: VehicleViewState,
        sizeDp: Int,
        fontScale: Float = 1f,
        accent: Accent = Accent.DEFAULT,
        renderer: VersionInfo = CURRENT_RENDERER,
        animatedFor: Duration? = null,
    ): Rendered {
        // Frames come only when the test moves the clock. Otherwise each frame of an endless
        // animation asks for the next one, and waiting for the tile to settle would never end.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(FRAME)
        // What the watch's own setting does to every app, the tile renderer included.
        ReflectionHelpers.callStaticMethod<Unit>(
            ValueAnimator::class.java, "setDurationScale",
            ReflectionHelpers.ClassParameter.from(Float::class.javaPrimitiveType, if (animatedFor == null) 0f else 1f),
        )
        RuntimeEnvironment.setQualifiers("w${sizeDp}dp-h${sizeDp}dp-round-xhdpi")
        RuntimeEnvironment.setFontScale(fontScale)
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        // No title or action bar: the tile gets the whole window, as it does on a watch.
        activity.setTheme(android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        controller.create()
        val density = activity.resources.displayMetrics.density
        val sizePx = (sizeDp * density).roundToInt()

        val device = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(sizeDp)
            .setScreenHeightDp(sizeDp)
            .setScreenDensity(density)
            .setFontScale(fontScale)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .setDevicePlatform(DeviceParametersBuilders.DEVICE_PLATFORM_WEAR_OS)
            .setRendererSchemaVersion(renderer)
            .build()
        val scope = ProtoLayoutScope()
        val actionIds = state.tileControls.filter { it.press is Press.OneTap }.associate { it.id to "a:preview-${it.id.name}" }
        val root = materialScopeWithResources(activity, scope, device, allowDynamicTheme = false) {
            rivianTileLayout(state, actionIds, "r:preview", ComponentName(activity, MainActivity::class.java), accent, tileName(state, renderer))
        }

        val parent = FrameLayout(activity)
        parent.setBackgroundColor(Color.BLACK)
        activity.setContentView(parent, FrameLayout.LayoutParams(sizePx, sizePx))
        controller.start().resume().visible()

        val renderer = TileRenderer(activity, ContextCompat.getMainExecutor(activity)) { }
        val future = renderer.inflateAsync(Layout.fromLayoutElement(root), scope.collectResources(), parent)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!future.isDone && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertThat(future.isDone).isTrue()
        assertThat(future.get()).isNotNull()
        // The first frame lays the tile out and is the animation's own start; the rest let it run.
        shadowOf(Looper.getMainLooper()).idleFor(FRAME)
        shadowOf(Looper.getMainLooper()).idleFor(animatedFor ?: FRAME)
        assertThat(parent.width).isEqualTo(sizePx)
        assertThat(parent.height).isEqualTo(sizePx)

        val origin = IntArray(2).also { parent.getLocationInWindow(it) }
        val targets = clickableBounds(parent)
        val lines = textLines(parent)
        val shot = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        var copied = -1
        PixelCopy.request(
            activity.window,
            Rect(origin[0], origin[1], origin[0] + sizePx, origin[1] + sizePx),
            shot,
            { copied = it },
            Handler(Looper.getMainLooper()),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(copied).isEqualTo(PixelCopy.SUCCESS)

        // Crop to the round screen; the corners stay transparent so the watch shape is obvious.
        val round = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = BitmapShader(shot, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        Canvas(round).drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, paint)
        controller.pause().stop().destroy()
        return Rendered(round, targets, lines, density)
    }

    private fun save(bitmap: Bitmap, name: String) {
        outDir.mkdirs()
        File(outDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Colour at the middle of the ring's stroke, or [outwardDp] from it, [clockDegrees] clockwise from 12 o'clock. */
    private fun ringPixel(rendered: Rendered, clockDegrees: Double, outwardDp: Double = 0.0): Int {
        val bitmap = rendered.bitmap
        val center = bitmap.width / 2.0
        val radius = center - (RING_INSET_DP + RING_THICKNESS_DP / 2f - outwardDp) * rendered.density
        val radians = Math.toRadians(clockDegrees)
        val x = (center + radius * sin(radians)).roundToInt().coerceIn(0, bitmap.width - 1)
        val y = (center - radius * cos(radians)).roundToInt().coerceIn(0, bitmap.height - 1)
        return bitmap.getPixel(x, y)
    }

    private fun isAmber(pixel: Int) = Color.red(pixel) > 200 && Color.green(pixel) in 130..210 && Color.blue(pixel) < 60
    private fun isTrack(pixel: Int) = !isAmber(pixel) && Color.red(pixel) in 30..90 && Color.blue(pixel) in 30..90

    @Test fun `ring geometry matches the charge at 0, 50, 80, 100 and unknown`() {
        // Sample the ring at these clock positions (degrees clockwise from 12 o'clock).
        val probes = listOf(3.0, 90.0, 177.0, 183.0, 270.0, 285.0, 291.0, 357.0)
        fun filled(scenario: String): List<Boolean> {
            val rendered = render(viewState(scenario), 228)
            for (angle in probes) {
                val pixel = ringPixel(rendered, angle)
                assertWithMessage("$scenario at $angle° is ring or track").that(isAmber(pixel) || isTrack(pixel)).isTrue()
            }
            return probes.map { isAmber(ringPixel(rendered, it)) }
        }
        //                                       3°     90°    177°   183°   270°   285°   291°   357°
        assertThat(filled("batt_0")).containsExactly(false, false, false, false, false, false, false, false).inOrder()
        assertThat(filled("batt_50")).containsExactly(true, true, true, false, false, false, false, false).inOrder()
        assertThat(filled("batt_80")).containsExactly(true, true, true, true, true, true, false, false).inOrder()
        // Full: amber all the way round, including both sides of 12 o'clock, so there is no seam.
        assertThat(filled("batt_100")).containsExactly(true, true, true, true, true, true, true, true).inOrder()
        // Unknown: the empty track, exactly like 0% on the ring; the headline tells them apart.
        assertThat(filled("batt_missing")).containsExactly(false, false, false, false, false, false, false, false).inOrder()
        assertThat(viewState("batt_0").headline).startsWith("0%")
        assertThat(viewState("batt_missing").headline).startsWith("—")
    }

    @Test fun `the full ring closes exactly at twelve o'clock`() {
        val rendered = render(viewState("batt_100"), 228)
        for (angle in listOf(0.0, 0.5, 359.5, 1.0, 359.0)) {
            assertWithMessage("at $angle°").that(isAmber(ringPixel(rendered, angle))).isTrue()
        }
    }

    // ---- The tip that pulses past the end of the charge while charging ----

    /** Of 255. The tip lies over the track in the same color, which firms up its soft outer pixels a little. */
    private val REST_TOLERANCE = 24

    private val fade = Duration.ofMillis(RING_TIP_FADE_MILLIS)

    private fun chargingState(pct: Int?) =
        viewState("r2_charging").copy(ringFraction = pct?.let { it / 100f }, headline = pct?.let { "$it%" } ?: "—")

    /** A charging tile, on a watch with the animation [animatedFor] in, or with animations turned off if null. */
    private fun charging(pct: Int?, animatedFor: Duration?, sizeDp: Int = 228, accent: Accent = Accent.DEFAULT) = render(
        chargingState(pct), sizeDp, accent = accent, animatedFor = animatedFor,
    )

    /** The same tile as [charging] with no tip at all: the ring as it was before there was one. */
    private fun withoutTip(pct: Int?, sizeDp: Int = 228, accent: Accent = Accent.DEFAULT) = render(
        chargingState(pct).copy(ringCharging = false), sizeDp, accent = accent,
    )

    private fun largestDifference(a: Rendered, b: Rendered): Int = pixels(a).zip(pixels(b)).maxOf { (p, q) ->
        maxOf(abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q)))
    }

    @Test fun `at full accent the tip is just past the charge and nowhere else`() {
        for (sizeDp in listOf(192, 204, 228)) for (pct in listOf(0, 34, 62, 98, 99)) {
            val where = "$pct% at $sizeDp dp"
            val tip = checkNotNull(ringTip(pct / 100f))
            val plain = withoutTip(pct, sizeDp)
            val full = charging(pct, Duration.ZERO, sizeDp)
            for (share in listOf(0.15f, 0.5f, 0.85f)) {
                val angle = (tip.startDegrees + tip.sweepDegrees * share).toDouble()
                assertWithMessage("$where: tip at $angle°").that(close(ringPixel(full, angle), Accent.DEFAULT.argb)).isTrue()
                assertWithMessage("$where: track at $angle° without it").that(isTrack(ringPixel(plain, angle))).isTrue()
            }
            // Every pixel that changed is on the ring and within the tip's own stretch of it.
            val size = plain.bitmap.width
            val center = size / 2.0
            val before = pixels(plain)
            val after = pixels(full)
            val changed = before.indices.filter { before[it] != after[it] }
            assertWithMessage(where).that(changed).isNotEmpty()
            for (pixel in changed) {
                val x = pixel % size + 0.5 - center
                val y = pixel / size + 0.5 - center
                val fromEdge = (center - hypot(x, y)) / plain.density
                assertWithMessage("$where: $fromEdge dp from the edge").that(fromEdge).isWithin(RING_THICKNESS_DP / 2 + 0.75).of(RING_INSET_DP + RING_THICKNESS_DP / 2.0)
                // Half a degree either way is the soft edge of one pixel.
                val pastStart = (Math.toDegrees(atan2(x, -y)) - tip.startDegrees + 720 + 0.5) % 360
                assertWithMessage("$where: $pastStart° past the end of the charge").that(pastStart).isAtMost(tip.sweepDegrees + 1.0)
            }
        }
    }

    @Test fun `the tip fades to the track color and back`() {
        val middle = checkNotNull(ringTip(0.62f)).let { (it.startDegrees + it.sweepDegrees / 2).toDouble() }
        fun tipAt(time: Duration) = ringPixel(charging(62, time), middle)
        assertThat(close(tipAt(Duration.ZERO), Accent.DEFAULT.argb)).isTrue()
        val half = tipAt(Duration.ofMillis(375))
        assertThat(Color.red(half)).isIn(Range.open(0x3A + 40, 0xFF - 40))
        assertThat(close(tipAt(fade), 0xFF3A3A38)).isTrue()
        assertThat(tipAt(fade.plusMillis(375))).isEqualTo(half)
    }

    @Test fun `at rest, and with animations turned off, a charging ring looks as it does without a tip`() {
        for (pct in listOf(0, 62, 99, 100, null)) for (accent in listOf(Accent.DEFAULT, Accent.GLACIER_WHITE)) {
            val plain = withoutTip(pct, accent = accent)
            val rests = listOf("end of the fade" to charging(pct, fade, accent = accent), "animations off" to charging(pct, null, accent = accent))
            for ((moment, tile) in rests) {
                val where = "$pct%, ${accent.label}, $moment"
                assertWithMessage("$where: largest difference").that(largestDifference(tile, plain)).isAtMost(REST_TOLERANCE)
                // Along the middle of the stroke there is no soft edge, and only rounding is left.
                for (angle in 0 until 360) {
                    val same = close(ringPixel(tile, angle + 0.5), ringPixel(plain, angle + 0.5).toLong(), tolerance = 2)
                    assertWithMessage("$where: at $angle.5° as without a tip").that(same).isTrue()
                }
            }
        }
    }

    @Test fun `a full or unknown charge has no tip to pulse`() {
        for (pct in listOf(100, null)) {
            assertWithMessage("$pct").that(pixels(charging(pct, Duration.ZERO))).isEqualTo(pixels(withoutTip(pct)))
        }
    }

    /** The colors of the ring's arcs in one layout of a tile, bottom one first. */
    private fun ringColors(entry: TimelineEntry): List<ColorProp> {
        val ring = (checkNotNull(entry.layout?.root) as Box).contents.first() as Box
        return ring.contents.flatMap { (it as Arc).contents }.map { checkNotNull((it as ArcLine).color) }
    }

    @Test fun `the stale fallback has no tip, so the pulse ends when the data goes stale`() {
        val state = viewState("r2_charging")
        val stale = runBlocking {
            val backend = DemoBackend(Clock.fixed(NOW, ZoneOffset.UTC), InMemoryDemoSettingsStore(DemoSettings(scenarioId = "r2_charging", server = DemoBackend.DEMO_SERVER)))
            ViewStateReducer.reduce(backend.cached(), CommandStatus.Idle, checkNotNull(state.staleAt), true, UTC_FORMATTER)
        }
        assertThat(state.ringCharging).isTrue()
        assertThat(stale.ringCharging).isFalse()
        assertThat(stale.ringFraction).isEqualTo(state.ringFraction)
        assertThat(stale.ringLimitFraction).isEqualTo(state.ringLimitFraction)

        val activity = Robolectric.buildActivity(Activity::class.java).get()
        val device = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(228).setScreenHeightDp(228).setScreenDensity(2f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .setDevicePlatform(DeviceParametersBuilders.DEVICE_PLATFORM_WEAR_OS)
            .setRendererSchemaVersion(CURRENT_RENDERER)
            .build()
        lateinit var entries: List<TimelineEntry>
        materialScopeWithResources(activity, ProtoLayoutScope(), device, allowDynamicTheme = false) {
            val model = TileModel(state, stale, emptyMap(), "r:preview", Accent.DEFAULT, null)
            entries = checkNotNull(buildTile(model, NOW, ComponentName(activity, MainActivity::class.java)).tileTimeline).timelineEntries
            // The scope hands back a layout, not a tile, so the tile is kept on the side.
            checkNotNull(entries.first().layout?.root)
        }
        val (live, fallback) = entries
        // Track, tip, charge, then the limit's gap and tick; only the tip has an animated color, and it rests on the track's.
        assertThat(ringColors(live).map { it.dynamicValue != null }).containsExactly(false, true, false, false, false).inOrder()
        assertThat(ringColors(live)[1].argb).isEqualTo(ringColors(live)[0].argb)
        assertThat(ringColors(fallback).map { it.dynamicValue != null }).containsExactly(false, false, false, false).inOrder()
        // The mark is drawn over everything else and is the same in both.
        for (layout in listOf(live, fallback)) {
            assertThat(ringColors(layout).takeLast(2).map { it.argb }).containsExactly(Color.BLACK, Color.WHITE).inOrder()
        }

        val end = checkNotNull(ringTip(state.ringFraction)).startDegrees.toDouble()
        assertThat(isTrack(ringPixel(render(stale, 228, animatedFor = Duration.ZERO), end + 4))).isTrue()
    }

    @Test fun `a sheet of the charging ring at full accent, halfway and at rest is written`() {
        val moments = listOf("full accent" to Duration.ZERO, "halfway" to Duration.ofMillis(375), "at rest" to fade)
        val tiles = listOf(0, 34, 62, 99).flatMap { pct ->
            moments.map { (label, time) -> "$pct%, $label" to charging(pct, time).bitmap }
        } + listOf(Accent.RIVIAN_BLUE, Accent.RED_CANYON, Accent.GLACIER_WHITE).map {
            "${it.label}, full accent" to charging(62, Duration.ZERO, accent = it).bitmap
        }
        save(contactSheet(tiles, columns = 6), "contact-sheet-charging")
    }

    // ---- The mark at the charge limit ----

    /** The default, the lightest accent, which white alone would disappear on, and the darkest. */
    private val markAccents = listOf(Accent.DEFAULT, Accent.GLACIER_WHITE, Accent.RED_CANYON)

    /** A parked vehicle at [pct], with its limit at [limit] or with no mark if null. */
    private fun limited(pct: Int, limit: Int?) =
        viewState("r2_parked_hot").copy(ringFraction = pct / 100f, ringLimitFraction = limit?.let { it / 100f }, headline = "$pct%")

    /** White in the middle and black on both sides, across the ring's thickness. */
    private fun assertMarkIsWhole(rendered: Rendered, limit: Int, where: String) {
        val mark = checkNotNull(ringMark(limit / 100f))
        val center = mark.startDegrees + mark.sweepDegrees / 2.0
        for (outward in listOf(-1.5, 0.0, 1.5)) {
            fun holds(angle: Double, argb: Long) = assertWithMessage("$where: $angle°, $outward dp from the middle of the ring")
                .that(close(ringPixel(rendered, angle, outward), argb)).isTrue()
            for (offset in listOf(-0.5, 0.0, 0.5)) holds(center + offset, 0xFFFFFFFF)
            for (offset in listOf(-1.5, 1.5)) holds(center + offset, 0xFF000000)
        }
    }

    @Test fun `the mark sits at the limit with the charge below, at and above it, and nothing else changes`() {
        // Below, exactly at and above an 80% limit, then the limits closest to the top of the ring.
        val cases = listOf(62 to 80, 80 to 80, 95 to 80, 0 to 1, 50 to 1, 50 to 99, 100 to 99)
        for (sizeDp in listOf(192, 204, 228)) for (accent in markAccents) for ((pct, limit) in cases) {
            val where = "$pct% with a limit of $limit% at $sizeDp dp, ${accent.label}"
            val mark = checkNotNull(ringMark(limit / 100f))
            val plain = render(limited(pct, null), sizeDp, accent = accent)
            val marked = render(limited(pct, limit), sizeDp, accent = accent)
            assertMarkIsWhole(marked, limit, where)

            // Right beside the mark the ring is what it was: charge or track.
            for (angle in listOf(mark.gapStartDegrees - 1.0, mark.gapStartDegrees + mark.gapSweepDegrees + 1.0)) {
                val expected = if (angle < pct * 3.6) accent.argb else 0xFF3A3A38
                assertWithMessage("$where: beside the mark at $angle°").that(close(ringPixel(marked, angle), expected)).isTrue()
            }

            // Every pixel that changed is on the ring and within the mark's own stretch of it.
            val size = plain.bitmap.width
            val center = size / 2.0
            val before = pixels(plain)
            val after = pixels(marked)
            val changed = before.indices.filter { before[it] != after[it] }
            assertWithMessage(where).that(changed).isNotEmpty()
            for (pixel in changed) {
                val x = pixel % size + 0.5 - center
                val y = pixel / size + 0.5 - center
                val fromEdge = (center - hypot(x, y)) / plain.density
                assertWithMessage("$where: $fromEdge dp from the edge").that(fromEdge).isWithin(RING_THICKNESS_DP / 2 + 0.75).of(RING_INSET_DP + RING_THICKNESS_DP / 2.0)
                // Half a degree either way is the soft edge of one pixel.
                val pastStart = (Math.toDegrees(atan2(x, -y)) - mark.gapStartDegrees + 720 + 0.5) % 360
                assertWithMessage("$where: $pastStart° past the start of the mark").that(pastStart).isAtMost(mark.gapSweepDegrees + 1.0)
            }
            assertWithMessage("$where: tap targets").that(marked.targets).isEqualTo(plain.targets)
            assertWithMessage("$where: texts").that(marked.texts).isEqualTo(plain.texts)
        }
    }

    @Test fun `the pulsing tip passes under the mark, which stays whole and still`() {
        // At 79% the tip runs from before the 80% mark to past it.
        for (sizeDp in listOf(192, 204, 228)) for (accent in markAccents) {
            val tip = checkNotNull(ringTip(0.79f))
            val mark = checkNotNull(ringMark(0.8f))
            val beforeMark = (tip.startDegrees + mark.gapStartDegrees) / 2.0
            val pastMark = (mark.gapStartDegrees + mark.gapSweepDegrees + tip.startDegrees + tip.sweepDegrees) / 2.0
            for ((moment, time, color) in listOf(Triple("full accent", Duration.ZERO, accent.argb), Triple("at rest", fade, 0xFF3A3A38))) {
                val where = "$moment at $sizeDp dp, ${accent.label}"
                val tile = charging(79, time, sizeDp, accent)
                assertMarkIsWhole(tile, 80, where)
                for (angle in listOf(beforeMark, pastMark)) {
                    assertWithMessage("$where: tip at $angle°").that(close(ringPixel(tile, angle), color)).isTrue()
                }
            }
        }
    }

    @Test fun `no mark is drawn at a limit of 100 percent, without a battery level or before setup`() {
        for (scenario in listOf("batt_100", "batt_missing", "partial_missing", "not_configured")) {
            val state = viewState(scenario)
            assertWithMessage(scenario).that(state.ringLimitFraction).isNull()
            val rendered = render(state, 228)
            for (angle in 0 until 720) {
                val pixel = ringPixel(rendered, angle / 2.0)
                assertWithMessage("$scenario at ${angle / 2.0}°").that(isAmber(pixel) || isTrack(pixel)).isTrue()
            }
        }
    }

    @Test fun `a sheet of the charge limit's mark is written`() {
        val tiles = markAccents.flatMap { accent ->
            listOf(62, 80, 95).map { "$it%, ${accent.label}" to render(limited(it, 80), 228, accent = accent).bitmap } +
                ("79% charging, full accent" to charging(79, Duration.ZERO, accent = accent).bitmap)
        } + listOf(192, 204).map { sizeDp ->
            "62% at $sizeDp dp" to Bitmap.createScaledBitmap(render(limited(62, 80), sizeDp).bitmap, 456, 456, true)
        } + listOf(1, 99).map { "50%, limit $it%" to render(limited(50, it), 228).bitmap }
        save(contactSheet(tiles, columns = 4), "contact-sheet-limit")
    }

    private fun close(pixel: Int, argb: Long, tolerance: Int = 6): Boolean {
        val want = argb.toInt()
        return listOf(Color.red(pixel) - Color.red(want), Color.green(pixel) - Color.green(want), Color.blue(pixel) - Color.blue(want))
            .all { it in -tolerance..tolerance }
    }

    /** Whether any pixel inside the ring, so not the ring itself, has this color. */
    private fun insideRingHas(rendered: Rendered, argb: Long): Boolean {
        val bitmap = rendered.bitmap
        val center = bitmap.width / 2.0
        val limit = center - (RING_INSET_DP + RING_THICKNESS_DP + 2) * rendered.density
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            if (hypot(x - center, y - center) < limit && close(bitmap.getPixel(x, y), argb)) return true
        }
        return false
    }

    @Test fun `every accent colors the ring and a running control, and a sheet of them is written`() {
        val tiles = mutableListOf<Pair<String, Bitmap>>()
        for (accent in Accent.entries) {
            // Climate running: a full-enough ring and one control filled with the accent.
            val rendered = render(viewState("r2_climate_on"), 228, accent = accent)
            assertWithMessage("${accent.label}: ring at 3°").that(close(ringPixel(rendered, 3.0), accent.argb)).isTrue()
            assertWithMessage("${accent.label}: running control").that(insideRingHas(rendered, accent.argb)).isTrue()
            if (accent != Accent.DEFAULT) {
                assertWithMessage("${accent.label}: nothing left in the default accent")
                    .that(insideRingHas(rendered, Accent.DEFAULT.argb)).isFalse()
            }
            tiles += accent.label to rendered.bitmap
        }
        save(contactSheet(tiles, columns = 6), "contact-sheet-accents")
    }

    @Test fun `a warning stays amber under every accent`() {
        // Amber is the default accent's own color, so the default proves nothing here.
        for (accent in Accent.entries - Accent.DEFAULT) {
            val rendered = render(viewState("ha_offline"), 228, accent = accent)
            assertWithMessage("${accent.label}: warning in amber").that(insideRingHas(rendered, 0xFFFFB300)).isTrue()
        }
        // Three of them beside the same tile in the default, for the eye.
        val tiles = listOf(Accent.DEFAULT, Accent.RIVIAN_BLUE, Accent.RED_CANYON, Accent.GLACIER_WHITE).map {
            it.label to render(viewState("ha_offline"), 228, accent = it).bitmap
        }
        save(contactSheet(tiles, columns = 4), "contact-sheet-accents-warning")
    }

    @Test fun `the setup button takes the accent`() {
        val rendered = render(viewState("not_configured"), 228, accent = Accent.CATALINA_COVE)
        assertThat(insideRingHas(rendered, Accent.CATALINA_COVE.argb)).isTrue()
        assertThat(insideRingHas(rendered, Accent.DEFAULT.argb)).isFalse()
    }

    @Test fun `every scenario renders at two round sizes and previews are written`() {
        for (sizeDp in listOf(204, 228)) {
            val tiles = mutableListOf<Pair<String, Bitmap>>()
            for (scenario in DemoScenarios.all) {
                val bitmap = render(viewState(scenario.id), sizeDp).bitmap
                save(bitmap, "${sizeDp}dp/${scenario.id}".replace('/', '_'))
                tiles += scenario.title to bitmap
            }
            // Command banners, which no idle scenario shows.
            val unlocked = "r2_unlocked"
            tiles += "Locking (pending)" to render(viewState(unlocked, CommandStatus.Pending(VehicleAction.LOCK, NOW)), sizeDp).bitmap
            tiles += "Not confirmed" to render(viewState("not_confirmed", CommandStatus.NotConfirmed(VehicleAction.LOCK)), sizeDp).bitmap
            tiles += "Starting climate (pending)" to render(viewState("r2_parked_hot", CommandStatus.Pending(VehicleAction.CLIMATE_START, NOW)), sizeDp).bitmap
            tiles += "Rejected" to render(viewState(unlocked, CommandStatus.Rejected(VehicleAction.LOCK, "Not available now")), sizeDp).bitmap
            save(contactSheet(tiles, columns = 6), "contact-sheet-${sizeDp}dp")
        }
        assertThat(File(outDir, "contact-sheet-228dp.png").length()).isGreaterThan(10_000L)
    }

    @Test fun `large system fonts still render`() {
        val tiles = listOf("r2_parked_hot", "r2_charging", "stale_vehicle", "ha_offline", "not_configured").map {
            it to render(viewState(it), 204, fontScale = 1.3f).bitmap
        }
        save(contactSheet(tiles, columns = 5), "contact-sheet-204dp-large-font")
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test fun `every tap target is at least 48 dp, inside the round screen, and none overlap`() {
        for (sizeDp in listOf(192, 204, 228)) {
            for (scenario in listOf("r2_parked_hot", "r2_unlocked", "r2_climate_on", "r2_charging", "frunk_open", "ha_offline", "telemetry_only", "not_configured")) {
                val rendered = render(viewState(scenario), sizeDp)
                val targets = rendered.targets
                val where = "$scenario at $sizeDp dp"
                assertWithMessage(where).that(targets).isNotEmpty()
                val min = (48 * rendered.density).roundToInt()
                val center = rendered.bitmap.width / 2.0
                for (target in targets) {
                    assertWithMessage("$where: $target width").that(target.width()).isAtLeast(min)
                    assertWithMessage("$where: $target height").that(target.height()).isAtLeast(min)
                    // All four corners of the target must be on the round screen, not cut off by it.
                    for ((x, y) in listOf(target.left to target.top, target.right to target.top, target.left to target.bottom, target.right to target.bottom)) {
                        assertWithMessage("$where: $target corner on screen").that(hypot(x - center, y - center)).isAtMost(center)
                    }
                }
                for (i in targets.indices) for (j in i + 1 until targets.size) {
                    assertWithMessage("$where: ${targets[i]} overlaps ${targets[j]}").that(Rect.intersects(targets[i], targets[j])).isFalse()
                }
            }
        }
    }

    @Test fun `a normal tile has four tap targets, a read-only one three, and setup one`() {
        // Headline (opens details), climate, lock, footer refresh.
        assertThat(render(viewState("r2_parked_hot"), 228).targets).hasSize(4)
        // Lock status only (opens details), no climate: headline, lock, refresh.
        assertThat(render(viewState("telemetry_only"), 228).targets).hasSize(3)
        // Not set up: the Set up button only.
        assertThat(render(viewState("not_configured"), 228).targets).hasSize(1)
    }

    @Test fun `no text reaches the battery ring in any state at any size`() {
        val banners = listOf(
            "r2_unlocked" to CommandStatus.Pending(VehicleAction.LOCK, NOW),
            "r2_parked_hot" to CommandStatus.Pending(VehicleAction.CLIMATE_START, NOW),
            "not_confirmed" to CommandStatus.NotConfirmed(VehicleAction.LOCK),
            "r2_unlocked" to CommandStatus.Rejected(VehicleAction.LOCK, "Not available now"),
            "r2_unlocked" to CommandStatus.Rejected(VehicleAction.LOCK, "A much longer reason than anyone planned for"),
            "r2_unlocked" to CommandStatus.Offline(VehicleAction.LOCK),
        )
        val cases = DemoScenarios.all.map { it.id to (CommandStatus.Idle as CommandStatus) } + banners
        for ((sizeDp, fontScale) in listOf(192 to 1f, 204 to 1f, 228 to 1f, 192 to 1.3f, 228 to 1.3f)) {
            for ((scenario, command) in cases) {
                val rendered = render(viewState(scenario, command), sizeDp, fontScale)
                val center = rendered.bitmap.width / 2.0
                // Everything inside the ring's inner edge is free for text.
                val limit = center - (RING_INSET_DP + RING_THICKNESS_DP) * rendered.density
                assertThat(rendered.texts).isNotEmpty()
                for ((text, box) in rendered.texts) {
                    // Use the middle band of the line: a text view's box includes empty font padding above and below.
                    val inset = box.height() / 4
                    val reach = listOf(box.top + inset, box.bottom - inset).flatMap { y -> listOf(box.left, box.right).map { x -> hypot(x - center, y - center) } }.max()
                    assertWithMessage("\"$text\" in $scenario/${command::class.simpleName} at $sizeDp dp, font x$fontScale").that(reach).isAtMost(limit)
                }
            }
        }
        RuntimeEnvironment.setFontScale(1f)
    }

    /** Checks that [text] is drawn once, on one line, with no letter cut off and all of its box clear of the ring. */
    private fun assertLineIsWhole(rendered: Rendered, text: String, where: String) {
        val (line, box) = rendered.lines.single { it.first.text.toString() == text }
        // Shortened text keeps its full string, so ask the laid-out line itself.
        val laidOut = checkNotNull(line.layout)
        assertWithMessage("$where: lines").that(laidOut.lineCount).isEqualTo(1)
        assertWithMessage("$where: letters cut off").that(laidOut.getEllipsisCount(0)).isEqualTo(0)
        val needed = line.paint.measureText(text)
        assertWithMessage("$where: width").that(box.width() - line.paddingLeft - line.paddingRight + 1f).isAtLeast(needed)

        val center = rendered.bitmap.width / 2.0
        val limit = center - (RING_INSET_DP + RING_THICKNESS_DP) * rendered.density
        val reach = listOf(box.top, box.bottom).flatMap { y -> listOf(box.left, box.right).map { x -> hypot(x - center, y - center) } }.max()
        assertWithMessage("$where: reach").that(reach).isAtMost(limit)
    }

    @Test fun `the widest charging texts are complete and clear of the ring, and a sheet of them is written`() {
        val wide = listOf("12 kW · 11:40 PM", "7.2 kW · 11:40 PM", "208 kW · 10:08 PM", "Done 10:08 PM")
        val sheet = mutableListOf<Pair<String, Bitmap>>()
        for (sizeDp in listOf(192, 204, 228)) for (fontScale in listOf(1f, 1.3f)) {
            // Under the lock state, and alone when that is not reported.
            for (text in wide) for (status in listOf("Unlocked • $text", text)) {
                val rendered = render(viewState("r2_charging").let { it.copy(status = it.status.copy(text = status)) }, sizeDp, fontScale)
                val where = "\"$status\" at $sizeDp dp, font x$fontScale"
                assertLineIsWhole(rendered, text, where)
                // The charge limit's mark is on the ring at the same time, as it is on most charging vehicles.
                assertMarkIsWhole(rendered, 80, where)
                if (status != text) sheet += "$sizeDp dp, x$fontScale" to Bitmap.createScaledBitmap(rendered.bitmap, 456, 456, true)
            }
        }
        RuntimeEnvironment.setFontScale(1f)
        save(contactSheet(sheet, columns = 4), "contact-sheet-charging-times")
    }

    /** The view state of a changed copy of a scenario's snapshot, with the actions the demo would then offer. */
    private fun viewState(snapshot: VehicleSnapshot): VehicleViewState = ViewStateReducer.reduce(
        VehicleData(SetupState.CONFIGURED, snapshot.copy(allowedActions = DemoGuards.allowed(snapshot, emptySet())), NOW, null),
        CommandStatus.Idle, NOW, true, UTC_FORMATTER,
    )

    @Test fun `the widest texts for something open are complete, clear of the ring and never amber, and a sheet of them is written`() {
        val unlocked = checkNotNull(DemoScenarios.byId("r2_unlocked").snapshot)
        val r1t = checkNotNull(DemoScenarios.byId("r1t_gen1").snapshot).copy(lockState = LockState.UNLOCKED)
        val wide = mapOf(
            "Front right open" to unlocked.copy(doors = unlocked.doors + (DoorPosition.FRONT_RIGHT to ClosureState.OPEN)),
            "Tailgate opening" to r1t.copy(rearState = ClosureState.OPENING),
        )
        val sheet = mutableListOf<Pair<String, Bitmap>>()
        for (sizeDp in listOf(192, 204, 228)) for (fontScale in listOf(1f, 1.3f)) for ((text, snapshot) in wide) {
            val where = "\"$text\" at $sizeDp dp, font x$fontScale"
            val state = viewState(snapshot)
            assertThat(state.status.parts).containsExactly("Unlocked", text).inOrder()
            // In an accent other than amber, so any amber would be a warning's.
            val rendered = render(state, sizeDp, fontScale, accent = Accent.RIVIAN_BLUE)
            assertLineIsWhole(rendered, "Unlocked", where)
            assertLineIsWhole(rendered, text, where)
            assertWithMessage("$where: separator").that(rendered.texts.filter { "•" in it.first }).isEmpty()
            assertWithMessage("$where: amber").that(insideRingHas(rendered, 0xFFFFB300)).isFalse()
            sheet += "$sizeDp dp, x$fontScale" to Bitmap.createScaledBitmap(render(state, sizeDp, fontScale).bitmap, 456, 456, true)
        }
        // Several open, one on a locked vehicle, and one that takes the charging part's place.
        val charging = checkNotNull(DemoScenarios.byId("r2_charging").snapshot).copy(frunkState = ClosureState.OPEN)
        sheet += "Several" to render(viewState("doors_all_open"), 228).bitmap
        sheet += "Locked" to render(viewState("frunk_open"), 228).bitmap
        sheet += "Charging" to render(viewState(charging), 228, animatedFor = Duration.ZERO).bitmap
        RuntimeEnvironment.setFontScale(1f)
        save(contactSheet(sheet, columns = 4), "contact-sheet-open")
    }

    @Test fun `the widest cabin temperatures are complete and clear of the ring, and a sheet of them is written`() {
        val hot = checkNotNull(DemoScenarios.byId("r2_climate_on").snapshot).copy(cabinTemp = 104)
        val wide = mapOf(
            "Cabin 104° → 72°" to hot,
            "Cabin -12° → 22°" to hot.copy(cabinTemp = -12, targetTemp = 22, tempUnit = TempUnit.CELSIUS),
        )
        val sheet = mutableListOf<Pair<String, Bitmap>>()
        for (sizeDp in listOf(192, 204, 228)) for (fontScale in listOf(1f, 1.3f)) for ((text, snapshot) in wide) {
            // Under the lock state, and alone when that is not reported.
            for (lock in listOf(LockState.UNLOCKED, null)) {
                val where = "\"$text\", $lock at $sizeDp dp, font x$fontScale"
                val state = viewState(snapshot.copy(lockState = lock))
                assertThat(state.status.parts).isEqualTo(listOfNotNull("Unlocked".takeIf { lock != null }, text))
                // In an accent other than amber, so any amber would be a warning's.
                val rendered = render(state, sizeDp, fontScale, accent = Accent.RIVIAN_BLUE)
                for (part in state.status.parts) assertLineIsWhole(rendered, part, where)
                val line = rendered.lines.single { it.first.text.toString() == text }.first
                assertWithMessage("$where: the font has an arrow").that(line.paint.hasGlyph("→")).isTrue()
                assertWithMessage("$where: amber").that(insideRingHas(rendered, 0xFFFFB300)).isFalse()
                if (lock != null) sheet += "$sizeDp dp, x$fontScale" to Bitmap.createScaledBitmap(render(state, sizeDp, fontScale).bitmap, 456, 456, true)
            }
        }
        // At the target, and one that takes the charging part's place.
        val charging = checkNotNull(DemoScenarios.byId("r2_charging").snapshot).copy(preconditioning = true, cabinTemp = 94)
        sheet += "At the target" to render(viewState(hot.copy(cabinTemp = 72)), 228).bitmap
        sheet += "Charging" to render(viewState(charging), 228, animatedFor = Duration.ZERO).bitmap
        RuntimeEnvironment.setFontScale(1f)
        save(contactSheet(sheet, columns = 4), "contact-sheet-cabin")
    }

    // ---- The vehicle's name, curved along the bottom ----
    // Curved text is not a TextView, so it is found by comparing a tile with the same tile without a name.

    private fun pixels(rendered: Rendered): IntArray {
        val size = rendered.bitmap.width
        return IntArray(size * size).also { rendered.bitmap.getPixels(it, 0, size, 0, 0, size, size) }
    }

    private fun brightness(pixel: Int) = Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)

    /**
     * Checks one tile with a name against [plain], the same tile without one: a name is there,
     * nothing else changed, and the name is clear of the ring and of everything else.
     */
    private fun assertNameIsClear(plain: Rendered, named: Rendered, where: String) {
        val size = plain.bitmap.width
        val before = pixels(plain)
        val after = pixels(named)
        val name = before.indices.filter { before[it] != after[it] }
        assertWithMessage("$where: a name is drawn").that(name).isNotEmpty()

        // Faint edges count: any pixel that is not the black background is "something else".
        val taken = BooleanArray(before.size) { brightness(before[it]) > 30 }
        // Only ever drawn on empty background, so nothing else moved, changed or was covered.
        assertWithMessage("$where: nothing but the name changed").that(name.none { taken[it] }).isTrue()

        val center = size / 2.0
        fun fromCenter(pixel: Int) = hypot(pixel % size + 0.5 - center, pixel / size + 0.5 - center)
        val ringEdge = center - (RING_INSET_DP + RING_THICKNESS_DP) * plain.density
        val ringGap = (ringEdge - name.maxOf(::fromCenter)) / plain.density
        assertWithMessage("$where: dp between the name and the ring").that(ringGap).isAtLeast(RING_CLEARANCE_DP.toDouble())

        val content = BooleanArray(before.size) { taken[it] && fromCenter(it) < ringEdge - 1 }
        val clearance = (NAME_CLEARANCE_DP * plain.density).toInt()
        val around = (-clearance..clearance).flatMap { dy ->
            (-clearance..clearance).filter { dx -> dx * dx + dy * dy < clearance * clearance }.map { dx -> dy * size + dx }
        }.toIntArray()
        val touching = name.count { pixel -> around.any { content[pixel + it] } }
        assertWithMessage("$where: name pixels within $NAME_CLEARANCE_DP dp of something else").that(touching).isEqualTo(0)
        assertWithMessage("$where: tap targets").that(named.targets).isEqualTo(plain.targets)
    }

    private val shortName = "R2"
    private val longName = "Juniper Wandering Wagons"
    private val widestName = "W".repeat(32)
    /** Narrow, tall letters: shortened, these come closest to the limit. */
    private val narrowName = "l".repeat(32)

    @Test fun `the vehicle's name moves nothing and stays clear of everything, whatever its length`() {
        // The lowest and widest a time can sit: a dated one, under a two-line status. A reading
        // from just before midnight shows it.
        val lowest = viewState("r2_charging").copy(lastReadText = "Nov 28, 10:08 PM")
        val states = DemoScenarios.all.map { viewState(it.id) }.filter { !it.needsSetup } + listOf(
            viewState("not_confirmed", CommandStatus.NotConfirmed(VehicleAction.LOCK)),
            viewState("not_confirmed", CommandStatus.NotConfirmed(VehicleAction.LOCK)).copy(lastReadText = "Nov 28, 10:08 PM", lastReadWarning = true),
        )
        // One of each arrangement. The figures and words themselves do not move the time.
        val arrangements = listOf(lowest) + states.distinctBy {
            listOf(it.status.text.contains(" • "), it.status.warning, it.lastReadText, it.tileControls.size)
        }
        assertThat(arrangements.map { it.tileControls.size }.toSet()).containsAtLeast(0, 1, 2)

        val sheet = mutableListOf<Pair<String, Bitmap>>()
        for (sizeDp in listOf(192, 204, 228)) for (fontScale in listOf(1f, 1.3f)) {
            for (state in arrangements) {
                val plain = render(state.copy(vehicleName = null), sizeDp, fontScale)
                for (name in listOf(shortName, longName, widestName, narrowName)) {
                    val named = render(state.copy(vehicleName = name), sizeDp, fontScale)
                    assertNameIsClear(plain, named, "\"$name\" with ${state.status.text}, ${state.lastReadText} at $sizeDp dp, font x$fontScale")
                    if (state === lowest && name != narrowName) sheet += "$sizeDp dp, x$fontScale" to Bitmap.createScaledBitmap(named.bitmap, 456, 456, true)
                }
            }
        }
        // The limit is worked out per size and font scale, so try the steps between those as well.
        val between = listOf(192 to 0.94f, 192 to 1.1f, 192 to 1.12f, 204 to 1.24f, 224 to 1f, 225 to 1.1f, 228 to 0.94f, 228 to 1.12f, 228 to 1.5f)
        for ((sizeDp, fontScale) in between) {
            val plain = render(lowest.copy(vehicleName = null), sizeDp, fontScale)
            for (name in listOf(widestName, narrowName)) {
                assertNameIsClear(plain, render(lowest.copy(vehicleName = name), sizeDp, fontScale), "\"$name\" at $sizeDp dp, font x$fontScale")
            }
        }
        RuntimeEnvironment.setFontScale(1f)
        save(contactSheet(sheet, columns = 6), "contact-sheet-names")
    }

    @Test fun `a renderer that cannot draw the name upright gets the tile without it`() {
        val state = viewState("r2_parked_hot")
        val nameless = state.copy(vehicleName = null)
        fun version(major: Int, minor: Int) = VersionInfo.Builder().setMajor(major).setMinor(minor).build()
        for (old in listOf(version(1, 0), version(1, 299))) {
            assertWithMessage("$old").that(pixels(render(state, 204, renderer = old))).isEqualTo(pixels(render(nameless, 204, renderer = old)))
        }
        val first = version(1, 300)
        assertNameIsClear(render(nameless, 204, renderer = first), render(state, 204, renderer = first), "$first")
    }

    @Test fun `setup never shows a name`() {
        val state = viewState("not_configured")
        assertThat(state.vehicleName).isNull()
        assertThat(tileName(state, CURRENT_RENDERER)).isNull()
    }

    /** Position of [view] inside [root], from layout only, so it works without window attachment. */
    private fun boundsIn(root: View, view: View): Rect {
        var left = 0
        var top = 0
        var current: View = view
        while (current !== root) {
            left += current.left
            top += current.top
            current = current.parent as View
        }
        return Rect(left, top, left + view.width, top + view.height)
    }

    private fun walk(view: View, visit: (View) -> Unit) {
        visit(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), visit)
    }

    private fun clickableBounds(root: View): List<Rect> = buildList {
        walk(root) { if (it.isClickable && it.hasOnClickListeners()) add(boundsIn(root, it)) }
    }

    private fun textLines(root: View): List<Pair<TextView, Rect>> = buildList {
        walk(root) { if (it is TextView && it.text.isNotEmpty()) add(it to boundsIn(root, it)) }
    }

    private fun contactSheet(tiles: List<Pair<String, Bitmap>>, columns: Int): Bitmap {
        val cell = tiles.first().second.width
        val pad = 24
        val label = 44
        val rows = (tiles.size + columns - 1) / columns
        val sheet = Bitmap.createBitmap(columns * (cell + pad) + pad, rows * (cell + pad + label) + pad, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.rgb(48, 48, 52))
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 24f; textAlign = Paint.Align.CENTER }
        tiles.forEachIndexed { index, (title, bitmap) ->
            val x = pad + (index % columns) * (cell + pad)
            val y = pad + (index / columns) * (cell + pad + label)
            canvas.drawBitmap(bitmap, x.toFloat(), y.toFloat(), null)
            canvas.drawText(title.take(26), x + cell / 2f, y + cell + 30f, text)
        }
        return sheet
    }
}
