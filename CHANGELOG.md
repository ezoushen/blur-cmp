# Changelog

## [Unreleased]

## [0.16.0] — 2027-01-02

- feat: `backdropBlur` takes a `gradientMode` (`GradientBlurMode.TwoPass`, the default, or `GradientBlurMode.Layered`)
  so apps using strong radial gradients on iOS or Android 13+ can opt into the layered path to avoid axis-aligned
  streaking. A library compiled against 0.15 that calls `backdropBlur` has to be compiled again
- chore(android): a layered gradient `backdropBlur` (Android 10 to 12) no longer relies on its source being drawn
  earlier in the frame to redraw its whole halo when only part of the source updates
- fix(android): a `backdropBlur` with a gradient and a light blur, a radius of about 2.5 to 5 dp, no longer crashes the app.
  Where a stronger blur was drawn before, it showed an old picture instead. Both began with 0.12.0
- perf(android): a `backdropBlur` with a gradient blurs what is under it in one variable-width blur on Android 13 and
  later, as on iOS. On a Pixel 4a a bar with a strong blur costs about 45% less GPU time than before. Android 10 to 12
  draw as before
- perf(ios): a `backdropBlur` with a gradient draws what is under it once. Before, it did so two to six times, more often
  the stronger the blur. An app with a list that scrolls under such a bar takes about half the GPU time per frame on an
  iPhone 15. The blur now gets stronger from pixel to pixel instead of mixing a few fixed strengths, so it looks very
  slightly different

## [0.15.0] — 2026-12-28

- perf(ios): a `BlurOverlay` follows `downsampleFactor`, which only Android did before. A light blur, such as at the start
  and the end of an animated one, captured the screen at up to full resolution and could make iPhones miss frames. By
  default it now captures at most a quarter in each direction. Pass `downsampleFactor = 1f` for the old quality

## [0.14.0] — 2026-12-26

- chore: move to Compose Multiplatform 1.13.0 and Kotlin 2.4.20. Apps now need Compose Multiplatform 1.13.0, Kotlin 2.4.0,
  and on Android the Android Gradle Plugin 9.1.0 and `compileSdk` 37.1
- **breaking** (Android): the library no longer brings `androidx.appcompat` along, which it does not use. An app that gets
  it only through blur-cmp has to add it to its own dependencies

## [0.13.1] — 2026-12-26

- fix(android): a `backdropBlur` or `contentBlur` within another one no longer freezes the app on Android 10 and 11. A single
  one over a screen with many layers no longer makes it miss frames there either. Both began with 0.12.0
- fix(android): a `backdropBlur` or `contentBlur` in the same `ComposeView` as a `SurfaceView` no longer crashes the app on
  Android 10 to 13. In that case Android 10 and 11 do not blur, and on 12 and 13 `backdropBlur` does not while it or its
  source is scaled or turned

## [0.13.0] — 2026-12-26

- fix(android): a `BlurOverlay` in the same window as a `SurfaceView` also blurs the `TextureView`s in it, on Android 8 and
  later. They stayed sharp
- fix: a `backdropBlur` in another window than its source, such as in a dialog over it, shows only its content instead of
  crashing the app. Use `BlurOverlay` to blur what is under a dialog
- **breaking**: remove `BlurOverlayHost`. Put the background under a `BlurOverlay` in a `Box`, or blur it with `contentBlur`
- **breaking** (Android): remove the package `io.github.ezoushen.blur.compose`: `BlurSurface`, `VariableBlurSurface`,
  `Modifier.blur`, `blurContent` and `blurBehind`. Use `BlurOverlay`, `backdropBlur` or `contentBlur`
- **breaking** (Android): `BlurView`, `VariableBlurView` and the classes they are made of are internal, and their XML
  attributes are gone. The blurs that only they could use are removed: `RenderEffect`, RenderScript, the CPU blur and
  `HardwareBuffer` capture
- docs: say which blur to use when, and what iOS leaves out: a `BlurOverlay` there fills the window whatever its `modifier`,
  and is always live

## [0.12.0] — 2026-12-26

- feat: `backdropBlur` and `contentBlur` take a `tintBlendMode`, one of the 12 `BlurBlendMode`s, for their tint. `contentBlur`
  has a new overload with a tint, whose strength is its alpha times `progress`; it colours only what the content covers. A library compiled
  against 0.11 that calls `backdropBlur` has to be compiled again
- feat(android): `backdropBlur` and `contentBlur` also blur on Android 10 and 11. The blur is part of the frame it is shown
  in, as on newer versions, so it stays in step with what moves under it
- perf(android): a `backdropBlur` with a gradient takes about 40% less GPU work on Android 12+, and looks the same. Its
  lightest blur ran at full size and cost as much as all the others together. On a Pixel 4a, two such blurs over scrolling
  content missed a fifth of all frames and now miss none
- perf: a `backdropBlur` with a gradient keeps its masks and its tint between draws instead of building them again each
  time. With four blurs on one screen, a Pixel 4a spends about a quarter less time per frame drawing on the UI thread
- fix(android): a tint with `TintOrder.PRE_BLUR` shows in every overlay and blur view on Android 10 and up, in all blend
  modes. Most of them drew no tint before, and those that did on Android 12+ had a rim of plain tint along their edges

## [0.11.2] — 2026-12-25

- perf(android): `PrewarmBlurOverlay` prepares the blur modifiers in small steps between the app's own frames, so that the
  first launch after an install or update no longer freezes for a moment. The preparation as a whole takes longer

## [0.11.1] — 2026-12-24

- perf(android): draw the source of a `backdropBlur` with a gradient once per frame instead of once per blur level, so
  that scrolling under one misses fewer frames. Dense text under a strong blur comes out slightly darker than in 0.11.0,
  closer to an exact blur
- fix: a `backdropBlur` that changes from an even blur to a gradient no longer keeps the even blur on top

## [0.11.0] — 2026-12-24

- feat: `Modifier.contentBlur` blurs an element itself, `Modifier.backdropBlur` the part of the screen under it, evenly or
  along a gradient (Android 12+, iOS)
- feat: `PrewarmBlurOverlay` prepares the first overlay and the first use of both modifiers while the app is idle
- feat: `BlurGradientType.verticalTopToBottom` takes an easing
- perf(android): render uniform window backdrops off the UI thread with one renderer kept warm between overlays, over
  any number of windows (API 29+)
- perf(ios): show each overlay on a surface kept from the last one, and load its fonts from the host
- fix(android): report readiness for an overlay that opens at radius 0, and again when it moves over other windows
- fix(android): capture nothing while a live overlay is at radius 0
- fix(android): capture again under a static overlay when a `TextureView` below draws its first frame
- fix(ios): capture light blurs at a finer scale, so an overlay no longer opens on a pixelated screen
- fix(ios): capture nothing at radius 0
- fix(ios): report readiness once the overlay content has drawn
- fix: enabling an overlay no longer reports the readiness of its hidden state

## [0.10.3] — 2026-08-04

- feat(android): let `BlurOverlay` register its hosting capture source automatically
- fix(android): coalesce legacy registrations without duplicating backdrop layers
- test(android): cover three-window automatic stacked blur capture

## [0.10.2] — 2026-08-04

- feat: register custom dialog windows for automatic stacked backdrop capture
- fix(android): preserve readiness when lower registered dialogs are removed
- fix(android): clear pooled PixelCopy destinations before capture

## [0.10.1] — 2026-08-01

- fix: expose backdrop readiness on every platform
- fix(android): preserve capture sources for stacked overlay composition
- fix(android): keep blur geometry stable while the radius animates

## [0.10.0] — 2026-07-30

- Raise Android minSdk to 24 so every supported device has reliable
  `SurfaceView` capture through `PixelCopy`.
- fix(android): compose sibling and nested blur overlays from every lower layer
- fix(android): retain SurfaceView frames until asynchronous window capture completes
- feat(android): register pre-36 SurfaceView compositor order for exact replay
- test(android): cover independent bounds, three-layer composition, and per-layer liveness

## [0.9.3] — 2026-07-23

- fix(ios): balance nested ComposeVC appearance transitions
- feat(ios): touch pass-through via BlurOverlayState.isInteractionEnabled
- fix(demo): hide window-mode dialog on Android — iOS-only

## [0.9.2] — 2026-06-18

- fix: layout constraints on API < 31

## [0.9.1] — 2026-06-16

- fix(android): exclude overlay content via alpha, not visibility, so IME keeps focus
- test(demo): window-mode (separated) dialog scenario

## [0.9.0] — 2026-06-12

- feat(ios): integrated single-window BlurOverlay (replaces hybrid window)
- test(demo): present-on-top scenarios for integrated BlurOverlay
- docs: update iOS architecture to single-window integrated stack

## [0.8.2] — 2026-05-21

- feat: add `BackdropBlurDialog` + auto-wrap `BlurOverlay`

## [0.8.1] — 2026-05-21

- fix: hide BlurView until first GL frame to avoid cold-mount black flash

## [0.8.0] — 2026-05-20

- chore: migrate to Kotlin 2.3 / Compose Multiplatform 1.11

## [0.7.2] — 2026-05-21

- Backport of BackdropBlurDialog on 0.7.x line

## [0.7.1] — 2026-05-21

- fix: hide BlurView until first GL frame to avoid cold-mount black flash

## [0.7.0] — 2026-05-06

- perf: AUTO -> SURFACE_TEXTURE capture when API 26+ and OES extension available
- feat: persist GL program binaries across launches (`GL_OES_get_program_binary`)
- fix: backdrop blur lifecycle, EGL context loss, shader prewarm

## [0.6.0] — 2026-03-29

- feat: add `BlurOverlayPlatformContext` CompositionLocal for platform-specific config
- feat(ios): support injected window via `LocalBlurOverlayPlatformContext`

## [0.5.4] — 2026-03-28

- fix: revert to UIWindow approach for proper CABackdropLayer blur

## [0.5.3] — 2026-03-28

- fix: use UIKitView interop for iOS blur instead of separate UIWindow

## [0.5.2] — 2026-03-27

- fix: remove radius check from iOS early return to prevent crash

## [0.5.1] — 2026-03-26

- fix: use Kawase pipeline for backdrop blur to avoid ANR on complex hierarchies

## [0.5.0] — 2026-03-24

- feat: add TintOrder (POST_BLUR / PRE_BLUR) to BlurOverlayConfig
- feat: route iOS tint by TintOrder
- refactor: rename overlayColor → tintColor across all APIs
- docs: rewrite performance-analysis.md as final project report

## [0.4.0] — 2026-03-23

- perf: shared downsample chain and direct pyramid write (38% faster)
- feat: BrowserStack E2E test scripts for real device profiling
- feat: RenderNode + RenderEffect blur for API 31+ (zero-copy GPU)
- feat: SurfaceTexture GPU capture (API 26+)
- feat: TextureView output for TBDR GPUs (PowerVR)
- feat: `isLive` toggle and build-config-gated perf instrumentation
- refactor: two-flag dirty tracking (configDirty / contentDirty)

## [0.3.0] — 2026-03-17

- feat: animate both radius and tint alpha in Transition demo
- fix: scale downsample factor with blur radius for smooth transitions

## [0.2.5] — 2026-03-17

- Fixes and polish for alpha transitions on both platforms

## [0.2.4] — 2026-03-17

- Minor bugfixes for alpha fade animation

## [0.2.3] — 2026-03-17

- Additional alpha transition fixes

## [0.2.2] — 2026-03-17

- feat: add alpha property to BlurOverlayState for cross-platform fade animation
- fix: pre-blur tint pipeline and alpha transition support
- perf: publish to Maven Central and GitHub Packages in single invocation

## [0.2.1] — 2026-03-17

- fix: inline blur-core into androidMain to eliminate unresolvable transitive dependency

## [0.2.0] — 2026-03-17

- feat: add GitHub Packages publishing alongside Maven Central
- fix: add developer email and fix SCM connection URL for Maven Central validation

## [0.1.0] — 2026-03-16

- Initial release
- Real-time backdrop blur via OpenGL Dual Kawase (Android) and CABackdropLayer (iOS)
- Uniform and variable blur with linear/radial gradients
- 12 blend modes for tint compositing
- Maven Central publishing
