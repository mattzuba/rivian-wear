package dev.zuba.rivian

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
import androidx.wear.protolayout.LayoutElementBuilders.Layout
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.expression.VersionBuilders.VersionInfo
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.tiles.renderer.TileRenderer
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.zuba.rivian.demo.DemoBackend
import dev.zuba.rivian.demo.DemoScenarios
import dev.zuba.rivian.demo.DemoSettings
import dev.zuba.rivian.demo.InMemoryDemoSettingsStore
import dev.zuba.rivian.domain.Accent
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.Press
import dev.zuba.rivian.domain.VehicleAction
import dev.zuba.rivian.domain.VehicleViewState
import dev.zuba.rivian.domain.ViewStateReducer
import dev.zuba.rivian.testing.NOW
import dev.zuba.rivian.testing.UTC_FORMATTER
import dev.zuba.rivian.tile.NAME_CLEARANCE_DP
import dev.zuba.rivian.tile.RING_CLEARANCE_DP
import dev.zuba.rivian.tile.RING_INSET_DP
import dev.zuba.rivian.tile.RING_THICKNESS_DP
import dev.zuba.rivian.tile.rivianTileLayout
import dev.zuba.rivian.tile.tileName
import dev.zuba.rivian.ui.MainActivity
import java.io.File
import java.time.Clock
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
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

    private class Rendered(val bitmap: Bitmap, val targets: List<Rect>, val texts: List<Pair<String, Rect>>, val density: Float)

    /**
     * Renders one state on a round screen of [sizeDp] inside a real (simulated) window, so
     * that rounded clipping is drawn the way a device draws it.
     */
    private fun render(
        state: VehicleViewState,
        sizeDp: Int,
        fontScale: Float = 1f,
        accent: Accent = Accent.DEFAULT,
        renderer: VersionInfo = CURRENT_RENDERER,
    ): Rendered {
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
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(parent.width).isEqualTo(sizePx)
        assertThat(parent.height).isEqualTo(sizePx)

        val origin = IntArray(2).also { parent.getLocationInWindow(it) }
        val targets = clickableBounds(parent)
        val texts = textBounds(parent)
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
        return Rendered(round, targets, texts, density)
    }

    private fun save(bitmap: Bitmap, name: String) {
        outDir.mkdirs()
        File(outDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Colour at the middle of the ring's stroke, [clockDegrees] clockwise from 12 o'clock. */
    private fun ringPixel(rendered: Rendered, clockDegrees: Double): Int {
        val bitmap = rendered.bitmap
        val center = bitmap.width / 2.0
        val radius = center - (RING_INSET_DP + RING_THICKNESS_DP / 2f) * rendered.density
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
            for (scenario in listOf("r2_parked_hot", "r2_unlocked", "r2_climate_on", "ha_offline", "telemetry_only", "not_configured")) {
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

    private fun textBounds(root: View): List<Pair<String, Rect>> = buildList {
        walk(root) { if (it is TextView && it.text.isNotEmpty()) add(it.text.toString() to boundsIn(root, it)) }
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
