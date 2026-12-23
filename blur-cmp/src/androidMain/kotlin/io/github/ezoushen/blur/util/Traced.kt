package io.github.ezoushen.blur.util

import android.os.Trace

/** Names a span in the system trace, so a slow frame can be attributed to one step. */
internal inline fun <T> traced(name: String, block: () -> T): T {
    Trace.beginSection(name)
    try {
        return block()
    } finally {
        Trace.endSection()
    }
}
