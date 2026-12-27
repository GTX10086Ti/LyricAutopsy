package com.lyricautopsy.app.pronunciation

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Builds the explicit external-browser intent; no INTERNET permission is needed. */
fun externalResourceViewIntent(url: String): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

class AndroidExternalLinkLauncher(
    private val context: Context,
) : ExternalLinkLauncher {
    override fun launch(url: String): ExternalLinkLaunchResult {
        val intent = externalResourceViewIntent(url)
        intent.resolveActivity(context.packageManager)
            ?: return ExternalLinkLaunchResult.NO_BROWSER
        return try {
            context.startActivity(intent)
            ExternalLinkLaunchResult.OPENED
        } catch (_: ActivityNotFoundException) {
            ExternalLinkLaunchResult.NO_BROWSER
        } catch (_: RuntimeException) {
            ExternalLinkLaunchResult.FAILED
        }
    }
}
