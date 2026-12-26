package com.lyricautopsy.app

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import dagger.hilt.android.testing.HiltTestApplication

class LyricAutopsyTestRunner : AndroidJUnitRunner() {
    override fun newApplication(
        cl: ClassLoader?,
        className: String?,
        context: Context?,
    ): Application = super.newApplication(cl, HiltTestApplication::class.java.name, context)

    /**
     * Ticket 04: the app requests POST_NOTIFICATIONS on launch. Grant it before
     * any test activity starts so the system permission dialog cannot cover the
     * UI a test drives; notification tests still assert the granted state.
     */
    override fun onStart() {
        // Ticket 08: a separate denial check revokes POST_NOTIFICATIONS before
        // launching instrumentation (revoking inside the test process kills it).
        // Honour that pre-revoked state instead of granting it back.
        val keepDenied = runCatching {
            InstrumentationRegistry.getArguments()
                .getString("keepNotificationsDenied") == "true"
        }.getOrDefault(false)
        if (!keepDenied) {
            // Grant before the test suite runs: the app requests the permission
            // when its activity launches.
            grantNotificationPermissionForTests()
        }
        super.onStart()
    }

    private fun grantNotificationPermissionForTests() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        val packageName = targetContext.packageName
        if (targetContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            return
        }
        runCatching {
            uiAutomation.grantRuntimePermission(packageName, permission)
        }
    }
}
