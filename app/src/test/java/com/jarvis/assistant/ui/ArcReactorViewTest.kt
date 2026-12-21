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

            var visiblePixels = 0
            for (y in 0 until bitmap.height) {
                for (x in 0 until bitmap.width) {
                    if (android.graphics.Color.alpha(bitmap.getPixel(x, y)) > 0) visiblePixels++
                }
            }
            assertTrue("$mode should draw a visible glass sphere (visiblePixels=$visiblePixels)", visiblePixels > 100)
            if (mode == ArcReactorView.Mode.OFF) {
                assertTrue("OFF orb center should retain visible alpha", android.graphics.Color.alpha(bitmap.getPixel(48, 48)) > 0)
            }
            bitmap.recycle()
        }
    }
}
