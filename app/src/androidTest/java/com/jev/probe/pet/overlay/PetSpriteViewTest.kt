package com.jev.probe.pet.overlay

import android.graphics.Matrix
import android.widget.ImageView
import androidx.test.platform.app.InstrumentationRegistry
import com.jev.probe.pet.core.PetAnimation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PetSpriteViewTest {
    @Test fun every_static_pose_and_action_is_showable_then_detach_clears_it() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val view = PetSpriteView(instrumentation.targetContext)
            PetAnimation.entries.forEach { animation ->
                view.show(animation)
                assertNotNull(animation.name, view.drawable)
            }
            view.detach()
            assertNull(view.drawable)
        }
    }

    @Test fun fixed_sprite_view_uses_uniform_matrix_and_baseline_at_viewport_foot() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val view = PetSpriteView(instrumentation.targetContext)
            view.layout(0, 0, 64, 64)
            view.show(PetAnimation.IDLE)
            assertEquals(ImageView.ScaleType.MATRIX, view.scaleType)
            val values = FloatArray(9)
            view.imageMatrix.getValues(values)
            assertEquals(values[Matrix.MSCALE_X], values[Matrix.MSCALE_Y], 0.0001f)
            assertEquals(64f, 480f * values[Matrix.MSCALE_Y] + values[Matrix.MTRANS_Y], 0.01f)
            assertEquals(32f, 256f * values[Matrix.MSCALE_X] + values[Matrix.MTRANS_X], 0.1f)
            view.detach()
        }
    }
}
