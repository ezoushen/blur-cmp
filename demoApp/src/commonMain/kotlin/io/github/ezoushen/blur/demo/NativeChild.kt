package io.github.ezoushen.blur.demo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Opens a full-screen screen of the system over the app: a view controller presented by the app's own on iOS, an
 * activity on Android. It has to cover an open blur overlay completely.
 */
expect fun presentNativeChildScreen()

@Composable
fun NativeChildScreen(onClose: () -> Unit) = Box(Modifier.fillMaxSize().background(patch("Yellow")), Alignment.Center) {
    Column(Modifier.widthIn(max = 420.dp).padding(28.dp), Arrangement.spacedBy(14.dp)) {
        Say("A system screen", Type.display)
        Say("It covers the dialog and its blur. If you can see any of them, something is wrong.")
        Button("Close", Modifier.padding(top = 8.dp), onClick = onClose)
    }
}
