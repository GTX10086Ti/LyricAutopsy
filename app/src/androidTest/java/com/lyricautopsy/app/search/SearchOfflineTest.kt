package com.lyricautopsy.app.search

import android.Manifest
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** AC5: local search adds no network capability to the installed application. */
@RunWith(AndroidJUnit4::class)
class SearchOfflineTest {
    @Test
    fun applicationDoesNotRequestInternetPermission() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val permissions = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions
            .orEmpty()

        assertFalse("INTERNET must not be requested by a local-only search", permissions.any {
            it == Manifest.permission.INTERNET
        })
    }
}
