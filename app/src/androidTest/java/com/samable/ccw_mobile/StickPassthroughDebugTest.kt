package com.samable.ccw_mobile

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import com.samable.ccw_mobile.ui.creation.CreationPlayActivity
import org.junit.Test
import java.io.File

/** 临时排查用：注入真实双指事件，验证「按住摇杆 + 另一指点画面」能否穿透到 WebView。 */
class StickPassthroughDebugTest {

    private val stickX = 338f
    private val stickY = 713f
    private val buttonX = 1230f
    private val buttonY = 704f

    @Test
    fun tapWhileHoldingStick() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val dir = File(ctx.getExternalFilesDir(null), "stick_debug").apply { mkdirs() }

        ctx.startActivity(
            Intent(ctx, CreationPlayActivity::class.java)
                .putExtra("creationOid", "660f694423ee015071d1e182")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        Thread.sleep(15000)
        shot(dir, "0_loaded.png")

        // 场景一：手指 0 按住摇杆，手指 1 点「游戏」
        val t0 = SystemClock.uptimeMillis()
        inject(inst, MotionEvent.ACTION_DOWN, t0, listOf(stickX to stickY))
        Thread.sleep(400)
        inject(inst, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t0, listOf(stickX to stickY, buttonX to buttonY))
        Thread.sleep(200)
        inject(inst, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t0, listOf(stickX to stickY, buttonX to buttonY))
        Thread.sleep(150)
        inject(inst, MotionEvent.ACTION_UP, t0, listOf(stickX to stickY))
        Thread.sleep(1500)
        shot(dir, "1_after_multitouch.png")

        // 场景二：单指点「游戏」做对照
        val t1 = SystemClock.uptimeMillis()
        inject(inst, MotionEvent.ACTION_DOWN, t1, listOf(buttonX to buttonY))
        Thread.sleep(150)
        inject(inst, MotionEvent.ACTION_UP, t1, listOf(buttonX to buttonY))
        Thread.sleep(1500)
        shot(dir, "2_after_single.png")
    }

    private fun inject(inst: android.app.Instrumentation, action: Int, downTime: Long, points: List<Pair<Float, Float>>) {
        val props = arrayOfNulls<MotionEvent.PointerProperties>(points.size)
        val coords = arrayOfNulls<MotionEvent.PointerCoords>(points.size)
        points.forEachIndexed { i, (x, y) ->
            props[i] = MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER }
            coords[i] = MotionEvent.PointerCoords().apply { this.x = x; this.y = y }
        }
        val ev = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), action, points.size, props, coords,
            0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        inst.sendPointerSync(ev)
        ev.recycle()
    }

    private fun shot(dir: File, name: String) {
        val bmp: Bitmap? = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(dir, name).outputStream().use { out -> bmp!!.compress(Bitmap.CompressFormat.PNG, 100, out) }
        android.util.Log.d("StickDebug", "saved $name ${bmp?.width}x${bmp?.height}")
    }
}
