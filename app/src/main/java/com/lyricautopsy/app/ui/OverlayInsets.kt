package com.lyricautopsy.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Keep overlay content above the system navigation bar. Some full-screen
 * dialogs draw to the physical bottom even when the Activity reports a
 * navigation inset, which pushes the bottom actions off the usable screen.
 */
@Composable
fun SystemBottomSafeBox(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    var bottomPadPx by remember { mutableIntStateOf(0) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                val activity = view.context.findActivity() ?: return@onGloballyPositioned
                val navBottom = ViewCompat.getRootWindowInsets(activity.window.decorView)
                    ?.getInsets(WindowInsetsCompat.Type.navigationBars())
                    ?.bottom
                    ?: 0
                val viewLocation = IntArray(2)
                view.getLocationOnScreen(viewLocation)
                val contentBottomOnScreen =
                    viewLocation[1] + coordinates.positionInWindow().y + coordinates.size.height
                val safeBottom = activity.window.decorView.height - navBottom
                val overlap = (contentBottomOnScreen - safeBottom).toInt().coerceAtLeast(0)
                if (overlap != bottomPadPx) {
                    bottomPadPx = overlap
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = with(density) { bottomPadPx.toDp() }),
        ) {
            content()
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
