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
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import com.google.common.truth.Truth.assertThat
import dev.zuba.rivian.demo.DemoBackend
import dev.zuba.rivian.demo.DemoScenarios
import dev.zuba.rivian.domain.CommandStatus
import dev.zuba.rivian.domain.SetupState
import dev.zuba.rivian.domain.VehicleData
import dev.zuba.rivian.domain.VehicleSnapshot
import dev.zuba.rivian.domain.VehicleViewState
import dev.zuba.rivian.domain.ViewStateReducer
import dev.zuba.rivian.testing.NOW
import dev.zuba.rivian.testing.UTC_FORMATTER
import dev.zuba.rivian.ui.MainActivity
import java.io.File
import java.time.Duration
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Draws one of the app's screens on a round screen of a given size, and says where things ended
 * up. Like [TileRenderTest], this is a renderer on a development machine, not a watch.
 */
abstract class ScreenRenderTest {

    @get:Rule val compose = createEmptyComposeRule()

    private val outDir = File(System.getProperty("tilePreviewDir") ?: "build/outputs/tile-previews")

    init {
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
    }

    /** An accent no other part of the screen could be mistaken for, and the fixed color of warnings. */
    protected val ACCENT = Color.Magenta
    protected val AMBER = Color(0xFFFFB300)

    private fun Int.toColor() = Color(this)

    @After fun resetFont() = RuntimeEnvironment.setFontScale(1f)

    protected fun viewState(snapshot: VehicleSnapshot): VehicleViewState =
        ViewStateReducer.reduce(VehicleData(SetupState.CONFIGURED, snapshot, lastReadAt = NOW), CommandStatus.Idle, NOW, true, UTC_FORMATTER)

    protected fun snapshot(id: String): VehicleSnapshot = DemoScenarios.byId(id).also { assertThat(it.id).isEqualTo(id) }.snapshot!!

    protected fun screen(sizeDp: Int, fontScale: Float) {
        RuntimeEnvironment.setQualifiers("w${sizeDp}dp-h${sizeDp}dp-round-xhdpi")
        RuntimeEnvironment.setFontScale(fontScale)
    }

    protected fun settle() = repeat(10) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        compose.waitForIdle()
    }

    /** Draws [content] alone, as it opens, and hands it to [check] with the screen's density. */
    protected fun onScreen(
        content: @Composable () -> Unit,
        sizeDp: Int,
        fontScale: Float,
        accent: Color = ACCENT,
        onAccent: Color = Color.Black,
        check: (Activity, Float) -> Unit,
    ) {
        screen(sizeDp, fontScale)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java)
        val activity = controller.get()
        activity.setTheme(android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        controller.create()
        activity.setContent {
            MaterialTheme(
                MaterialTheme.colorScheme.copy(primary = accent, onPrimary = onAccent, background = Color.Black, onBackground = Color.White),
            ) {
                AppScaffold { content() }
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
    protected fun shot(activity: Activity): Bitmap {
        val view = activity.window.decorView
        val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        var copied = -1
        PixelCopy.request(activity.window, AndroidRect(0, 0, view.width, view.height), shot, { copied = it }, Handler(Looper.getMainLooper()))
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(copied).isEqualTo(PixelCopy.SUCCESS)
        return shot
    }

    /** Writes [shot] as the round screen it is; the corners stay transparent, so the watch's shape is obvious. */
    protected fun save(shot: Bitmap, name: String) {
        val round = Bitmap.createBitmap(shot.width, shot.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(shot, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        Canvas(round).drawCircle(shot.width / 2f, shot.height / 2f, shot.width / 2f, paint)
        outDir.mkdirs()
        File(outDir, "$name.png").outputStream().use { round.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Where a node is on the screen, in dp. */
    protected fun SemanticsNodeInteraction.box(density: Float): Rect = fetchSemanticsNode().run {
        // The whole node, not only the part that is visible.
        Rect(positionInRoot, Offset(positionInRoot.x + size.width, positionInRoot.y + size.height))
    }.let { Rect(it.left / density, it.top / density, it.right / density, it.bottom / density) }

    /** The least distance in dp between the corners of [box] and the edge of a round screen. */
    protected fun clearance(box: Rect, sizeDp: Int): Float {
        val center = sizeDp / 2f
        return center - listOf(box.topLeft, box.topRight, box.bottomLeft, box.bottomRight).maxOf { hypot(it.x - center, it.y - center) }
    }

    protected fun near(pixel: Int, color: Color) = pixel.toColor().let {
        abs(it.red - color.red) < 0.03f && abs(it.green - color.green) < 0.03f && abs(it.blue - color.blue) < 0.03f
    }

    protected val context: Context = ApplicationProvider.getApplicationContext()
    protected val backend = context.container.repository as DemoBackend

    /** Opens Details with the whole button called [name] on screen. */
    protected fun onDetailsButton(name: String, id: String, sizeDp: Int, fontScale: Float, check: (Activity, Float) -> Unit) {
        screen(sizeDp, fontScale)
        runBlocking { backend.selectScenario(id) }
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            // A watch has no action bar; this simulated device adds one.
            scenario.onActivity { it.actionBar?.hide() }
            settle()
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(name))
            settle()
            lateinit var activity: Activity
            scenario.onActivity { activity = it }
            val density = activity.resources.displayMetrics.density
            // That leaves the button at an edge. Bring it to the middle, where it can be seen whole.
            val off = (compose.onNodeWithText(name).box(density).center.y - sizeDp / 2f) * density
            compose.onNode(hasScrollToNodeAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, off) }
            settle()
            check(activity, density)
        }
    }
}
