# ADR-004: Edge-Aware Guided Depth & Linear-Light Circular Disc Bokeh

- **Status:** Accepted
- **Affected Component:** `app/src/main/java/com/potret/app/depth/DepthEngine.kt`

## Context

Depth Anything V2 Small (INT8 ONNX) outputs a coarse 364x364 depth map. Naive Gaussian blurring directly from coarse depth causes subject halo bleeding, jagged hair cutouts, and dull, flat background highlights.

## Decision

1. **Edge-Aware Guided Filter (He, Sun, Tang):** Upsample and snap the 364x364 AI depth map onto actual RGB luminance boundaries at 640px resolution so hair, glasses, and clothing silhouettes remain crisp.
2. **Auto-Subject Detection:** In Portrait mode without a manual tap, locate the 88th-percentile foreground depth in the central portrait zone and compute its centroid so focus locks reliably onto the person while ignoring tiny outliers.
3. **Linear-Light 28-Tap Vogel Golden-Angle Circular Disc Bokeh:**
   - Run the bokeh blur pass on a ~960px working buffer converted to pseudo-linear light (`v^2 → circular disc → sqrt`) so bright specular highlights bloom into creamy circular bokeh orbs with a subtle optical rim weight.
   - Enforce a **halo-free depth occlusion rule**: when shading a background pixel, reject sharp foreground samples closer than the center pixel so the sharp subject never bleeds a glowing halo into the blurred background, while still permitting out-of-focus foreground elements to feather softly over background edges.
   - Apply an inverse-aperture curve (`f/1.4` to `f/16`) with a natural depth-of-field dead zone and softer foreground falloff.
4. **Full-Resolution Strip Compositing:** Composite the bokeh background with 100% full-resolution sharp subject pixels in horizontal strips using smooth S-curve feathering so memory stays bounded and subject sharpness is untouched.

## Consequences

- Produces optical-looking portrait depth separation with crisp edges and creamy specular orbs on CPU (4 Oryon threads) without requiring deprecated NNAPI.
