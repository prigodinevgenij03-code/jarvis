package com.jarvis.assistant.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.core.app.ApplicationProvider
import android.content.Context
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
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (mode in ArcReactorView.Mode.values()) {
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            val view = ArcReactorView(context).apply {
                animate = false
                this.mode = mode
            }
            val exact = View.MeasureSpec.makeMeasureSpec(96, View.MeasureSpec.EXACTLY)
            view.measure(exact, exact)
            view.layout(0, 0, 96, 96)
            view.draw(Canvas(bitmap))

            assertTrue("$mode should draw a visible glass sphere", android.graphics.Color.alpha(bitmap.getPixel(48, 48)) > 0)
            bitmap.recycle()
        }
    }
}
