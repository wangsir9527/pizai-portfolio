package com.jev.probe.pet.fixtures

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidSmokeTest {
    @Test fun package_name_is_stable() {
        assertEquals("com.jev.probe", ApplicationProvider.getApplicationContext<Context>().packageName)
    }
}
