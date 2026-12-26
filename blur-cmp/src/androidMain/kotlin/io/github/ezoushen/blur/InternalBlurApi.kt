package io.github.ezoushen.blur

/** Marks what the blurs are made of. It is public only because it always was, and will become internal. */
@RequiresOptIn(
    message = "Part of how blur-cmp blurs, and internal in a later version. Use BlurOverlay, or Modifier.backdropBlur inside a screen.",
    level = RequiresOptIn.Level.WARNING,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
annotation class InternalBlurApi
