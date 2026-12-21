package com.jarvis.assistant.contacts

import android.Manifest
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContactResolverPermissionTest {
    @Test
    fun phoneStateIsOptionalAndNeverRequestedByTheContactPermissionFlow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resolver = ContactResolver(context)

        assertFalse(resolver.hasPhoneStatePermission())
        assertFalse(resolver.inCall())
        assertFalse(PermissionActivity.DEFAULT_PERMISSIONS.contains(Manifest.permission.READ_PHONE_STATE))
    }
}
