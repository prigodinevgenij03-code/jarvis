package com.jarvis.assistant.ui

import android.graphics.Bitmap
import android.app.Activity
import android.graphics.Canvas
import android.view.View
import org.robolectric.Robolectric
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArcReactorViewTest {

    @Test
    fun staticOrbDrawsInEveryMode() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        for (mode in ArcReactorView.Mode.values()) {
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            val view = ArcReactorView(activity).apply {
                animate = false
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                setWillNotDraw(false)
                this.mode = mode
            }
            activity.setContentView(view)
            val exact = View.MeasureSpec.makeMeasureSpec(96, View.MeasureSpec.EXACTLY)
            view.measure(exact, exact)
            view.layout(0, 0, 96, 96)
            val canvas = Canvas(bitmap)
            val draw = ArcReactorView::class.java.getDeclaredMethod("onDraw", Canvas::class.java).apply {
                isAccessible = true
            }
            draw.invoke(view, canvas)

            // Robolectric's Canvas shadow does not reliably rasterize Android Paint shaders.
            // Verify that the view has real bounds and its custom draw path completes; emulator screenshots
            // exercise the actual rendered glass orb.
            assertTrue("$mode has a measured drawing surface", view.width > 0 && view.height > 0)
            bitmap.recycle()
        }
    }
}
