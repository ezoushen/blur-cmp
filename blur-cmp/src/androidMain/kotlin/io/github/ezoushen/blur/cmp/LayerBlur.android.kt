package io.github.ezoushen.blur.cmp

import android.os.Build

internal actual val hasBlurEffect: Boolean get() = usesBlurEffect

/** Tests turn this off to blur as Android 10 and 11 do. */
internal var usesBlurEffect: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

internal actual val blursWithoutEffect: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

internal actual val blursReducedCopies: Boolean = true
