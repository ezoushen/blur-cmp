# blur-cmp: Dynamic Blur Architecture Report

## 1. High-Level Architecture

```
┌─────────────────────────────────────────────────────────┐
│                    commonMain (KMP)                      │
│                                                         │
│  BlurOverlayState ──► BlurOverlayConfig                 │
│    ├── alpha: Float      ├── radius: Float              │
│    ├── isEnabled: Bool   ├── tintColorValue: Long       │
│    └── config ───────────├── tintBlendMode: BlurBlendMode│
│                          ├── tintOrder: TintOrder        │
│                          ├── downsampleFactor: Float     │
│                          ├── gradient: BlurGradientType? │
│                          └── isLive: Boolean             │
│                                                         │
│  BlurOverlay(state, modifier, onDismissRequest, content)│
└────────────────┬──────────────────────┬─────────────────┘
                 │                      │
        ┌────────▼────────┐    ┌────────▼────────┐
        │   androidMain   │    │     iosMain      │
        │  SurfaceTexture │    │  GPU Compositor  │
        │  + OpenGL Blur  │    │  CABackdropLayer │
        └─────────────────┘    └──────────────────┘
```

This report covers `BlurOverlay`. The modifiers `backdropBlur` and `contentBlur` draw inside one Compose window and
share none of the pipelines below.

For the overlay, the two platforms use **fundamentally different strategies**:
- **Android**: GPU capture (SurfaceTexture/lockHardwareCanvas) → Kawase blur (OpenGL ES 2.0) → `TextureView`. Uniform `BlurOverlay` backdrops on API 29+ blur on a GL thread (Section 2.0).
- **iOS**: Zero-copy GPU compositor capture via private `CABackdropLayer`

---

## 2. Android Pipeline

### 2.0 Off-UI-Thread Path (API 29+, uniform `BlurOverlay` backdrop)

```
  UI thread   AsyncBackdropView.onDraw → capture(): replay the windows below into the
              renderer's input Surface, at half size, with the overlay itself hidden
                       │  SurfaceTexture
                       ▼
  GL thread   BackdropRenderer: updateTexImage → Dual Kawase passes → glFinish → swap
                       │  ImageReader → HardwareBuffer → Bitmap.wrapHardwareBuffer
                       ▼
  UI thread   show(): draw the finished bitmap, then the tint
```

- `BackdropRenderers` owns the GL thread and keeps one idle renderer between overlays, until the app goes to the
  background.
- A buffer returns to its renderer only once a later one has been drawn, as the GPU may still read it.
- A changed radius blurs the last capture again. Only a live overlay, `requestUpdate()`, a new size or other windows
  below lead to another capture.
- When a render fails, for example because the GL context is lost, the overlay starts over with a new renderer. After a
  second failure in a row every overlay uses the path in Section 2.1.

Section 2.1 also applies on API 24–28 and to gradients, `TintOrder.PRE_BLUR` and windows with a `SurfaceView`, whose
picture only `PixelCopy` can get. The rest of such a window is captured as in any other, on API 26+ with its
`TextureView`s, and the copy goes beneath it or above it, as on the screen.

### 2.1 Component Stack

```
┌──────────────────────────────────────────────────────┐
│  Compose Box (BlurOverlay)                           │
│  ┌────────────────────────────────────────────────┐  │
│  │  AndroidView(BlurView)                         │  │
│  │    ├── ViewTreeObserver.OnDrawListener          │  │
│  │    │     → posts BlurController.update()        │  │
│  │    └── TextureView ← eglSwapBuffers             │  │
│  │          → then the tint, in dispatchDraw()     │  │
│  ├────────────────────────────────────────────────┤  │
│  │  AndroidView(FrameLayout > ComposeView)        │  │
│  │    └── content()  ← sharp overlay               │  │
│  │    (excluded from capture to prevent glow)      │  │
│  └────────────────────────────────────────────────┘  │
└──────────────────────────────────────────────────────┘
```

The update runs after the window has drawn, so that a capture holds the current frame. While the overlay is live,
`AndroidBlurFrameDispatcher` asks for one on every frame.

### 2.2 Per-Frame Pipeline

```
     Choreographer frame
            │
            ▼
  ┌──────────────────┐
  │ live and visible │──No──► skip (hold last frame)
  └────────┬─────────┘
           │ Yes
           ▼
  ┌────────────────────────────────────────────────────┐
  │ 1. CAPTURE (SurfaceTextureCapture, API 26+)        │
  │                                                    │
  │    DecorView                                       │
  │    ┌──────────────────────────┐                    │
  │    │  StatusBar               │                    │
  │    │  ComposeContent          │                    │
  │    │    ├─ the screen below   │  ◄── captured      │
  │    │    ├─ BlurView           │  ◄── skipped       │
  │    │    │   (isCapturing=true │      (returns in   │
  │    │    │    → draw() returns)│       draw())      │
  │    │    └─ ContentOverlay     │  ◄── hidden        │
  │    │       (alpha 0 during    │      (excludedView)│
  │    │        capture)          │                    │
  │    └──────────────────────────┘                    │
  │                                                    │
  │    Canvas setup:                                   │
  │      scale(1/downsample, 1/downsample)             │
  │      translate(-blurViewX, -blurViewY)             │
  │      sourceView.draw(surface.lockHardwareCanvas()) │
  │                                                    │
  │    Output: external GL texture (270×585 @ 4x)      │
  │                                                    │
  │    DecorViewCapture fills a Bitmap instead: on     │
  │    API 24–25, for stacked windows (PixelCopy) and  │
  │    without external GL textures.                   │
  └────────────────────┬───────────────────────────────┘
                       │
                       ▼
  ┌────────────────────────────────────────────────────┐
  │ 2. ADAPTIVE DOWNSAMPLE                             │
  │                                                    │
  │    effectiveDownsample = lerp(1.0, config.factor,  │
  │                               radius / 16.0)      │
  │                                                    │
  │    radius=0  → factor=1.0 (sharp, no pixelation)   │
  │    radius=8  → factor=2.5 (half-scaled)            │
  │    radius=16 → factor=4.0 (full downsample)        │
  │    radius>16 → factor=4.0 (clamped)                │
  └────────────────────┬───────────────────────────────┘
                       │
                       ▼
  ┌────────────────────────────────────────────────────┐
  │ 3. TINT (configurable via TintOrder)              │
  │                                                    │
  │    POST_BLUR (default): tint drawn over the        │
  │      blurred frame — matches Apple style           │
  │    PRE_BLUR: tint baked into the capture before    │
  │      blur — creates softer diffused look           │
  └────────────────────┬───────────────────────────────┘
                       │
                       ▼
  ┌────────────────────────────────────────────────────┐
  │ 4. BLUR (OpenGL ES 2.0 — Dual Kawase)             │
  │                                                    │
  │    Input: the external texture, or an uploaded     │
  │    Bitmap                                          │
  │                                                    │
  │    ┌─── Downsample passes ───┐                     │
  │    │  tex[0] ──5-tap──► tex[1]  (W/2 × H/2)      │
  │    │  tex[1] ──5-tap──► tex[2]  (W/4 × H/4)      │
  │    │  tex[2] ──5-tap──► tex[3]  (W/8 × H/8)      │
  │    │         ...N iterations                       │
  │    └──────────────────────────┘                     │
  │    ┌─── Upsample passes ────┐                      │
  │    │  tex[N] ──8-tap──► tex[N-1]  (upscale)       │
  │    │  tex[N-1]──8-tap──► tex[N-2]                  │
  │    │         ...back to tex[0]                     │
  │    └──────────────────────────┘                     │
  │                                                    │
  │    eglSwapBuffers → TextureView                    │
  │    (glReadPixels → Bitmap while it has no surface) │
  └────────────────────┬───────────────────────────────┘
                       │
                       ▼
  ┌────────────────────────────────────────────────────┐
  │ 5. RENDER (BlurView)                               │
  │                                                    │
  │    the TextureView, or drawBitmap(blurred)         │
  │    if (POST_BLUR) drawPostBlurTint(canvas) on top  │
  └────────────────────────────────────────────────────┘
```

**Overlays over other windows.** Drawing a window never includes the windows behind it, and Android has no public API
that returns the finished screen without asking the user. So an overlay over other windows captures each of them and
puts them together in their order. The path in Section 2.0 draws them; this one copies them with `PixelCopy`, and overlays
with the same bounds share the copies. Secure and DRM-protected content cannot be captured on either path.

### 2.3 Dual Kawase Blur Detail

```
  Downsample shader: 5 taps weighted average
  ┌───────────────────────────┐
  │     ○   ○                 │    ○ = weight 1x
  │       ●                   │    ● = center (weight 4x)
  │     ○   ○                 │
  │  sum = center*4 + 4 corners│
  │  gl_FragColor = sum / 8   │
  └───────────────────────────┘

  Upsample shader: 8 taps (none at the center)
  ┌───────────────────────────┐
  │       ○                   │
  │     ◉   ◉                 │    ◉ = weight 2x
  │   ○       ○               │    ○ = weight 1x
  │     ◉   ◉                 │
  │       ○                   │
  │  gl_FragColor = sum / 12  │
  └───────────────────────────┘

  Iteration count from radius (logarithmic):
    floatIter = log2(radius / BASE_SIGMA)
    iterations = floor(floatIter)  ← clamped [1, 8]
    offset = radius / 2^iterations ← clamped [0.5, 2.0]

  Example: radius=20
    log2(20) ≈ 4.32
    iterations = 4  (16x downsample + 16x upsample)
    offset = 20/16 = 1.25  (interpolates within level)
```

### 2.4 Alpha Transition Strategy

```
  ┌─────────────────────────────────────────────────┐
  │     FADE-IN (alpha 0→1): isLive = ON            │
  │                                                 │
  │     Blur covers background → dirty flag         │
  │     side-effect is invisible to user.           │
  │     Fresh frames captured each tick.            │
  │                                                 │
  │     FADE-OUT (alpha 1→0): isLive = OFF          │
  │                                                 │
  │     Blur holds last captured frame.             │
  │     Background Compose animations stay live     │
  │     because sourceView.draw() is NOT called.    │
  │                                                 │
  │     Root cause of the freeze bug:               │
  │     sourceView.draw(softwareCanvas) clears      │
  │     PFLAG_DIRTY_MASK on all child Views.        │
  │     View.setAlpha() only calls                  │
  │     damageInParent() — it does NOT set           │
  │     PFLAG_INVALIDATED. So HWUI never            │
  │     re-records display lists → animations       │
  │     appear frozen.                              │
  └─────────────────────────────────────────────────┘

  Timeline:
  alpha:  1.0 ──────────► 0.5 ──────────► 0.0 ──► 0.5 ──► 1.0
  isLive: ON              OFF             OFF      ON       ON
  frame:  [live capture]  [holds frame]   [off]    [live]   [live]
               ◄── fade out ──►               ◄── fade in ──►
```

---

## 3. iOS Pipeline

### 3.1 Component Stack (default: fully-integrated, single window)

The default `BlurOverlay` hosts the backdrop **and** the
content together inside one plain-native container `UIViewController`, added as a
single child VC of the host root VC. No second `UIWindow`, no `makeKeyAndVisible`.

```
  UIWindowScene
  ┌──────────────────────────────────────────────────┐
  │  App UIWindow (windowLevel = Normal)             │
  │  ┌────────────────────────────────────────────┐  │
  │  │  RootVC.view                               │  │
  │  │  ┌──────────────────────────────────────┐  │  │
  │  │  │  CMP MetalView                       │  │  │
  │  │  │    └── the screen below              │  │  │
  │  │  ├──────────────────────────────────────┤  │  │
  │  │  │  Container VC.view (plain, clear)    │  │  │ ← ONE child VC of RootVC
  │  │  │  ┌──────────────────────────────┐    │  │  │
  │  │  │  │ Blur Container (alpha-ctrl)  │    │  │  │
  │  │  │  │  ├ (opt) Pre-blend Backdrop  │    │  │  │
  │  │  │  │  │    └ tintLayer (ColorDodge)│   │  │  │
  │  │  │  │  ├ BackdropView              │    │  │  │
  │  │  │  │  │    └ CABackdropLayer      │    │  │  │
  │  │  │  │  │        filters:[blur(16)] │    │  │  │
  │  │  │  │  └ Tint UIView (Normal)      │    │  │  │
  │  │  │  ├──────────────────────────────┤    │  │  │
  │  │  │  │ ComposeUIViewController      │    │  │  │ ← content(), sharp,
  │  │  │  │   (opaque=false)             │    │  │  │   opaque=false, sibling
  │  │  │  │   └── content()              │    │  │  │   ABOVE the backdrop
  │  │  │  └──────────────────────────────┘    │  │  │
  │  │  └──────────────────────────────────────┘  │  │
  │  └────────────────────────────────────────────┘  │
  └──────────────────────────────────────────────────┘
```

A modal presented from `RootVC` (same app window) covers `content()` correctly,
and there is no `keyWindow` mutation, so stacked overlays each sample the right
backdrop. The container **must** be a plain `UIViewController` — a
`ComposeUIViewController`'s view is itself a Metal surface, and nesting the
backdrop inside it would stop the backdrop capturing (commit `5136288`).

**Separated mode (opt-in, `LocalBlurOverlayPlatformContext.contentWindow`).**
When a caller needs true window isolation it supplies its own `UIWindow`;
blur-cmp adds the backdrop to that window at index 0 and renders `content()`
inline in the caller's composition (same window, host composition preserved).
`PlatformDialogManager`-style callers use this at `UIWindowLevelAlert`. (The
pre-0.9 default was a third, now-removed "hybrid" model that put the backdrop in
the app window but `content()` in a separate `windowLevel = Normal + 1` window —
which is why a modal presented from the app window rendered *under* the overlay.)

### 3.2 How CABackdropLayer Works

```
  GPU Compositor (WindowServer / backboardd)
  ┌────────────────────────────────────────────────┐
  │                                                │
  │  Layer tree compositing order (back to front): │
  │                                                │
  │  1. MetalView surface (background)             │
  │        ↓ rendered pixels                       │
  │  2. CABackdropLayer                            │
  │        ↓ captures layers BELOW it              │
  │        ↓ applies CAFilter pipeline             │
  │        ↓ gaussianBlur(inputRadius=16)          │
  │        ↓ outputs blurred pixels                │
  │  3. tintLayer (post-blur color overlay)        │
  │  4. Content ComposeVC (sharp overlay, above)   │
  │                                                │
  │  ALL happens in the GPU compositor.            │
  │  Zero CPU copies. Zero bitmap allocations.     │
  │  Real-time at 120fps with no cost.             │
  └────────────────────────────────────────────────┘
```

### 3.3 BackdropLayer Extraction

```
  UIVisualEffectView(UIBlurEffect(.light))
  ┌──────────────────────────────────────┐
  │  subviews:                           │
  │    [0] _UIVisualEffectBackdropView   │ ◄── extracted
  │         .layer = CABackdropLayer     │
  │         .layer.filters = [           │
  │           gaussianBlur(inputRadius)  │ ◄── template copied
  │         ]                            │
  │    [1] _UIVisualEffectSubview        │
  │    [2] _UIVisualEffectContentView    │
  └──────────────────────────────────────┘

  IosBackdropLayerProvider:
    1. Create throwaway UIVisualEffectView
    2. Walk subviews → find "BackdropView"
    3. Extract gaussianBlur CAFilter template
    4. Store filterClass (NSObjectMeta) for variable blur

  IosBlurState:
    5. Take the BackdropView of another UIVisualEffectView,
       removeFromSuperview() → re-parent into our container
```

### 3.4 Tint Modes (controlled by TintOrder)

```
  POST_BLUR (default — matches Apple UIVisualEffectView):
  ┌──────────────────────────────┐
  │  BackdropView (blurred)      │
  ├──────────────────────────────┤
  │  Tint UIView, above it       │  ← tint drawn AFTER blur
  │    .layer.backgroundColor    │
  │    .layer.compositingFilter  │
  └──────────────────────────────┘

  PRE_BLUR (opt-in — softer diffused look):
  ┌──────────────────────────────┐
  │  Pre-blend BackdropView      │  ← 2nd extracted backdrop
  │    .filters = [blur(r=0)]    │     (captures raw, no blur)
  │    └── tintLayer             │  ← tint composited on raw pixels
  │         .compositingFilter   │     THEN the main backdrop blurs
  │      = "colorDodgeBlendMode" │     the already-tinted result
  ├──────────────────────────────┤
  │  Main BackdropView (blurred) │
  │    .filters = [blur(r=16)]   │
  └──────────────────────────────┘
```

---

## 4. Platform Comparison

Target support from the Kotlin 2.4.20 / Compose Multiplatform 1.13.0 line is
Android release, iosArm64, and iosSimulatorArm64. Apple x86_64 simulator
artifacts are not published because Compose Multiplatform has not supported
that target since 1.11.0.

```
  ┌─────────────────────┬──────────────────────┬──────────────────────┐
  │                     │      ANDROID         │        iOS           │
  ├─────────────────────┼──────────────────────┼──────────────────────┤
  │ Capture method      │ sourceView.draw()    │ CABackdropLayer      │
  │                     │ (hardware canvas,    │ (GPU compositor)     │
  │                     │ API 26+)             │                      │
  ├─────────────────────┼──────────────────────┼──────────────────────┤
  │ Blur engine         │ OpenGL ES 2.0        │ CAFilter (Metal)     │
  │                     │ Dual Kawase shader   │ gaussianBlur /       │
  │                     │                      │ variableBlur         │
  ├─────────────────────┼──────────────────────┼──────────────────────┤
  │ CPU copies          │ 0; up to 2 when      │ 0 (zero-copy)        │
  │                     │ captured as a Bitmap │                      │
  ├─────────────────────┼──────────────────────┼──────────────────────┤
  │ Content overlay     │ ComposeView in       │ Nested ComposeVC in  │
  │                     │ FrameLayout          │ container VC, same   │
  │                     │ (excludedView)       │ window (opaque=false)│
  ├─────────────────────┼──────────────────────┼──────────────────────┤
  │ Tint (POST_BLUR)    │ drawn on the canvas  │ Tint view above the  │
  │                     │ over the blur        │ backdrop view        │
  ├─────────────────────┼──────────────────────┼──────────────────────┤
  │ Tint (PRE_BLUR)     │ drawn on the capture │ 2nd BackdropView     │
  │                     │ before blur pass     │ with compositingFilter│
  │                     │                      │ before main blur     │
  ├─────────────────────┼──────────────────────┼──────────────────────┤
  │ Alpha control       │ view.alpha on        │ container.setAlpha() │
  │                     │ BlurView + fade-     │ on blur container    │
  │                     │ direction gating     │ (no freeze issue)    │
  ├─────────────────────┼──────────────────────┼──────────────────────┤
  │ Variable blur       │ VariableBlurView     │ variableBlur CAFilter│
  │                     │ + VariableOpenGLBlur │ + CGImage mask       │
  ├─────────────────────┼──────────────────────┼──────────────────────┤
  │ Frame trigger       │ Choreographer while  │ Automatic (GPU       │
  │                     │ live, else a request │ compositor, always   │
  │                     │                      │ live)                │
  └─────────────────────┴──────────────────────┴──────────────────────┘
```

---

## 5. Data Flow Summary

```
  ┌────────────┐    state.config    ┌───────────────────┐
  │ User Code  │ ─────────────────► │ BlurOverlayState  │
  │            │    state.alpha     │  .config           │
  │            │ ─────────────────► │  .alpha            │
  └────────────┘                    │  .isEnabled        │
                                    └────────┬──────────┘
                                             │
                          ┌──────────────────┼──────────────────┐
                          │                  │                  │
                     ANDROID             commonMain            iOS
                          │                  │                  │
                          ▼                  │                  ▼
                 ┌────────────────┐          │         ┌───────────────┐
                 │ GradientMapper │          │         │ applyConfig() │
                 │  → BlurConfig  │          │         │  → CAFilter   │
                 │  → BlurGradient│          │         │  → tintLayer  │
                 └───────┬────────┘          │         └───────┬───────┘
                         │                   │                 │
                         ▼                   │                 ▼
                 ┌───────────────┐           │         ┌───────────────┐
                 │ BlurView      │           │         │CABackdropLayer│
                 │  .setBlurConfig│          │         │  .filters =   │
                 │  .setIsLive   │           │         │  [gaussianBlur│
                 └───────┬───────┘           │         │   (radius)]   │
                         │                   │         └───────────────┘
                         ▼                   │
                 ┌───────────────┐           │
                 │BlurController │           │
                 │ .update():    │           │
                 │  capture+blur │           │
                 │ .drawPostBlur │           │
                 │  Tint()       │           │
                 └───────────────┘           │
```

The key takeaway: iOS gets blur "for free" at the GPU compositor level via private API extraction from `UIVisualEffectView`, while Android implements the full capture→blur→render pipeline using SurfaceTexture GPU capture (API 26+) or software canvas fallback, OpenGL ES 2.0 Dual Kawase shaders with shared downsample chain optimization, and two-flag dirty tracking (`configDirty`/`contentDirty`) to avoid redundant work. Tint order (`TintOrder.POST_BLUR`/`PRE_BLUR`) is configurable on both platforms, defaulting to post-blur (industry standard, matching Apple's UIVisualEffectView).
