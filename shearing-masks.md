# Sheared Volumes and Masks — Design Notes (discussion record)

**The design as it stands is in `shearing-masks-design.md`.** This file is the record of the discussion: every
quote, alternative and the review's findings, in the order they came up. Sections 3 to 15 contain statements that
sections 16 and 17 override.

Notes of the design discussion between Stephan and Claude on 2026-11-16 (branch `shear-aniso_xy`).
**Reviewed against the code on 2026-11-16 by nine independent reviewers: section 16 lists what is wrong,
missing or incomplete in sections 3 to 15, and section 17 the decisions that follow. Where they differ, section 16
holds.**

**Nothing of this is implemented.** Stephan: "Let's just discuss it at that point, don't do anything", "one point at a time".

Each statement is marked by how it was established:

- **Agreed** — Stephan said so.
- **Proposed** — Claude's proposal, not yet confirmed.
- **Read** — read in the code. **Simulated** — run on synthetic data. **Derived** — worked out on paper, not run.

## 1. Goal

Load stage-scanned (sheared) stacks directly, without the deskew-and-resample step before import, and support
per-view masks in detection and fusion. Masks are wanted in general, not only for shearing (Stephan: "would add a
lot of useful capabilities").

### Validation targets (Agreed)

- **Shroff** asymmetric diSPIM (below): three views of one volume, two of them sheared.
- **VIPS-LICONN:** Stephan: "multi-tile and several layers in z (it is 'lasered away' then scanned)". Tiles side by
  side, continued along the scan and stacked in layers all matter for it. Its geometry (scan and shear direction,
  whether the layers are offset along the scan) is not known to Claude yet.

### Example data (Shroff asymmetric diSPIM, `../shroff-shearing`, `/Users/preibischs/SparkTest/Shroff`)

| View | Raw size | Pixel (µm) | Stage step | Shear along x | Slice spacing | Orientation |
|---|---|---|---|---|---|---|
| A | 2048 x 1024 x 201 | 0.0618 x 0.1236 | 1 µm | 13.52 px / slice | 0.549 µm | rotation about y +33.3° |
| B | 1408 x 704 x 201 | 0.0881 x 0.1762 | 1 µm | 6.23 px / slice | 0.836 µm | z flip, rotation about y −56.7° |
| C | 1024 x 2048 x 121 | 0.1068947 x 0.05344735 | 0.5 µm | none | 0.5 µm | — |

Shear = stage step x sin θ, slice spacing = stage step x cos θ, θ = angle between scan direction and optical axis
(56.7° for A, 33.3° for B). All three views also have unequal pixel sizes in x and y (see `claude.md`,
"Unequal Pixel Sizes in X and Y").

### What exists today

- `scale_xy.py --shear` (shroff-shearing, a separate project: context only, read-only, out of scope here) deskews and
  resamples to isotropic TIFFs before import: one interpolation there, a second one in fusion.
- BigStitcher's "(De-)Skew Images" (`net/preibisch/stitcher/arrangement/SkewImages.java`) adds a shear affine to the
  registrations and leaves the pixels raw.
- MVR branch `shearing` (`a5b6a19b3`, 2024-12-16): an empty `ShearingImgLoader` skeleton, nothing to reuse.

## 2. Why a shear is not just another affine

Trilinear interpolation of the raw stack interpolates between slices along the stage direction, not along the optical
axis. In View_A consecutive slices are offset by 13.52 px, well above the lateral resolution, so structures between
planes come out as ghost pairs, and a bead does not overlap itself from slice to slice (detection on raw sheared
pixels fails). The correct interpolation is in the deskewed (camera) frame. (Derived)

## 3. Loading: integer shear in the loader, remainder in the transforms

**Agreed:** the integer-decomposition idea from `hot-knife` ("definitely (2)"), a new wrapping image loader, and the
remaining shear in the transformation chain.

- **Loader:** a wrapping image loader in the style of the split-image loader. It serves the raw stack re-indexed by
  an integer shear per plane (14 px for View_A's 13.52, 6 px for View_B's 6.23): raw pixel values, lazily, no
  interpolation. The enlarged, re-indexed image is called the **canvas** below; the part of it that holds data (a
  parallelepiped) is the **footprint**.
- **Remainder:** the leftover (−0.48 and +0.23 px per plane, always below 0.5) goes into the view's transform chain as
  a small shear next to the calibration.
- **Fusion** then interpolates once with the existing code, including the block-based path; the leftover is below half
  a pixel per plane, so there is no ghosting.
- **Refining the shear later** (e.g. 13.52 to 13.8) only changes the small transform; stored interest points stay valid.
- **Shear along x and along y, also both at the same time** (Agreed: "we should support both, even both at the same
  time"). Each plane is then shifted by an integer number of pixels in x and in y; the leftover is below 0.5 px per
  plane per axis, up to 0.71 px per plane diagonally. By the loss formula of section 4 that is about twice the
  response loss of the simulated worst case (Derived, not simulated). The footprint stays a parallelepiped.

**Proposed:**

- Shear geometry (px per slice, or stage step and angle) stored per view setup in the XML; the voxel size z is the
  true slice spacing.
- Write the single-axis re-indexing in MVR; do not copy the `hot-knife` prototype (general matrix decomposition, bugs).
- The per-plane variant of `hot-knife` stays the tool if a shear is ever not linear in z (fitted per-plane shifts).

### The wrapping loader

**Stephan, 2026-11-16:** it should be similar to the `SplitViewerImgLoader`, which also wraps existing views, and
support only bases that are a `MultiResolutionImgLoader` and a `ViewerImgLoader` (OME-Zarr, N5, HDF5); "otherwise,
re-save first". Claude agrees with the restriction:

- **Read:** in MVR only BigDataViewer's N5 and HDF5 loaders, `AllenOMEZarrLoader` (extends `N5ImageLoader`) and the
  split viewer loader are such loaders. All importers (Bio-Formats file list, stacks, SmartSPIM, MicroManager, Z1,
  SimView, DHM) are plain `ImgLoader`s, and so are the flat-field wrappers.
- The pyramid of a sheared view must follow the rules of section 7, and only a resave can write it.
- Re-indexed blocks cross many planes at different offsets; chunked, cached data serves that well, a plane-wise or
  whole-image loader does not (cf. the resave lesson in `claude.md`: the file-list loader caches one plane).
- One loader instead of three: the split loader needs nine classes for its three kinds of bases.
- BigDataViewer needs the lazy, multi-resolution access anyway.

**Agreed** (2026-11-16; a consequence of the restriction: the resave comes before the wrapper, but must already know
the shear to write the right pyramid; Stephan: "we always know"):

- **The resave takes the shear** (dialog fields; BigStitcher-Spark `resave` options): it writes the raw data with the
  pyramid schedule of section 7 and puts the wrapping loader and the leftover transform into the new XML. **It is the
  only way in for now.**
- **No separate "Define shear" action.** Stephan, 2026-11-16: "I do not think 'define shear' makes much sense, it
  would anyways need to re-write the data?" This replaces the explorer action of section 8.
- **BigStitcher-Spark:** the shear options belong to `resave`, not to `define-dataset` (whose XML has a plain loader).
- **Remembered for later:** wrapping in place would not need the data rewritten. The loader only re-indexes, so
  level 0 and the xy-only levels of an existing pyramid are valid as they are; only the levels from the z join on
  break the z rule (16 and coarser for a standard pyramid of View_A). For large sheared data that already sits on
  Zarr, N5 or HDF5, the cheap way in would be "wrap in place and write only the missing coarse levels" (they are
  tiny and derive from the last valid level, not from level 0), instead of resaving everything. Stephan: "let's only
  do that if we actually ever need to."

**Proposed, not yet confirmed:**

- **Flat-field correction** is done by a wrapping loader that corrects each pixel on the fly with a bright and a dark
  image in camera pixels (`FlatFieldCorrectedRandomAccessibleInterval`). A canvas pixel (X, Y, Z) comes from camera
  pixel (X − n x Z, Y), so the correction has to use the raw pixel. **Agreed (Stephan, 2026-11-16):** this is
  supported on sheared datasets with its own implementation, not refused: "The downsample pyramid only contains
  integer shears, so the field can be applied correctly per z layer. It would need its own implementation though. But
  worth it I would say." Every level has an integer shear, so every canvas pixel of every level has one exact raw
  pixel, and the bright and dark images (downsampled to the level as today) are looked up there, shifted by
  n_level x Z per plane. (Claude had proposed to refuse and correct before the resave; a correction set up before the
  resave is still baked in by it.) Where the lookup lives (a shear-aware flat-field wrapper on top, or inside the shear
  loader) is left to the implementation; it has to work with the viewer loader.
- **Splitting** a sheared dataset: see section 9 (the split cuts the raw stack below the shear, not the canvas).

### What is in `hot-knife` (Read, by a subagent; nothing was built or run)

1. **Per-plane transformed stack**, in use: `org/janelia/saalfeldlab/ispim/ViewISPIMStack.java`. Each plane gets a 2-D
   transform (camera affine + shift of shear x plane index); the planes are combined with imglib2's
   `Interpolant` + `LinearRealRandomAccessibleStackInterpolatorFactory` into a `RealRandomAccessible`. Interpolates
   once: bilinear in the plane, linear between planes along the true z axis. About 20 lines of stock imglib2.
   Lazy per block through `ispim/imglib2/VirtualRasterDataLoader.java`.
2. **Integer affine decomposition**, a prototype (Stephan Saalfeld, commit 80fca16, 2020-08-31):
   `net/imglib2/realtransform/LongAffineTransform.java` (`decomposeRealLong`), `LongAffineRandomAccessible.java`,
   `RealViewsExtension.java` (`affineReal`), demo `ShearTest`. The affine is split into an integer matrix applied as
   pure re-indexing and a real remainder for the interpolator. Not in imglib2-realtransform 4.0.5. Known problems:
   stdout prints, `bestScale` can stay 0 (division by zero), `setPosition(int[])` ignores its argument,
   `set(template)` copies only n values, `isIdentity()` is wrong, `decomposeRealLong` has no unit test, no bounding
   box and no out-of-bounds handling. BSD-2 header (the ispim files are GPL 2).

## 4. Detection with a leftover shear

Stephan's question: how does the small remaining shear affect DoG detections?

**Simulated** (scratch `ResidualShear.java`, MVR's DoG, blobs of lateral sigma 2 px, matched DoG, 24 blobs per case,
leftover 0.5 px per plane = worst case):

| Blob height (sigma in planes) | Found | Response vs. no shear | Mean x error (px) |
|---|---|---|---|
| 1.1 | 24 of 24 | 0.991 | 0.025 |
| 3.0 | 24 of 24 | 0.930 | 0.009 |
| 6.0 | 24 of 24 (26 detections) | 0.781 | 0.009 |

- Positions are unbiased: the DoG is symmetric and the subpixel fit (imglib2 `SubpixelLocalization`) is a full 3-D
  quadratic. Mapping the detection through the leftover shear gives the true position.
- View_A's actual leftover (−0.48) gives the same within 1.5 percentage points (0.992 / 0.935 / 0.794).
- The loss depends on how far the leftover moves the blob sideways over its own height relative to its width:
  response ≈ 1 / sqrt( 1 + q² / 4 ) with q = r x sigma_z / sigma_x (r = leftover in px per plane, sigma_z in planes,
  sigma_x in px); it gives 0.936 and 0.80 for rows 2 and 3. For small q the loss is about q² / 8. At 6 planes blobs
  start to split (two extra detections).
- Not measured: the actual blob height in the Shroff data (expected one to two planes).

**Proposed:** each pyramid level rounds its own integer shear, so the leftover stays below 0.5 px per plane; detect at
a level where blobs are one to three planes tall (loss under about 7%). The threshold needs no special handling.

## 5. Masks

### Agreed

- **Masks are binary.** Stephan: "I think I want a binary mask."
- **A fused pixel is used only where the mask comes back as 1**, i.e. where all source pixels that contribute to its
  interpolation are inside the mask. An interpolated mask value between 0 and 1 means the interpolated image value
  already mixes valid and masked pixels, so it is not used as a weight. This is what the box mask does today
  (`Masking`: 1 only within `[border, dim-1-border]` of the source). Cost: up to one pixel at the mask edge.
- **No distance transform for sheared views.** A distance transform is needed only for an arbitrary mask combined
  with a blended average. Blending is hardly used these days; it is mostly closest-pixel-wins or first/last tile wins.
- **Detection keeps one mask handling** (weighted blur plus rejection, made cheap per block), with no simple/advanced
  option: section 5a.

### What is already there (Read)

- **Detection:** `DoGImgLib2.computeDoG( input, mask, ... )` and `DoGScaleSpace.computeDoGScaleSpace( ..., mask, ... )`
  both take a mask and use it in the same way (section 5a). The drivers `DoG.java` and `ScaleSpace.java` pass `null`:
  the masks exist in the core, they are not wired through.
- **Fusion** (`BlkAffineFusion.init`): each view's weight is assembled from building blocks: `Masking` (box mask),
  `Blending` (ramp), `ContentBased`, `Distance`, combined by `MultiplicativeCombiner`, then `WeightedAverage`,
  `MaxIntensity`, `LowestViewIdWins`, `HighestViewIdWins`, `ClosestPixelWins`.
- `Masking` and `Blending` are **analytic** functions of (box, border, affine), not computed from pixels. The integer
  re-indexing is itself an affine, so the raw box plus the re-indexing gives the exact slanted footprint, including a
  blending ramp at the slanted faces. The shear footprint needs no mask image in fusion.

### 5a. Masks in detection

Stephan's question: the scale space uses masks only to reject points, the DoG uses them to detect accurately close to
the edges; should the DoG get the simple reject-masking too, so that the user can choose simple or advanced?

**Read:** both detections already do the same two things with a mask, the scale space is not reject-only (its Javadoc,
"peaks are only accepted where mask > 0", describes only the second step):

1. **Weighted blur** (`lazygauss/LazyWeightedGauss`, used for both Gaussians of the DoG and for every level of every
   octave of the scale space): `G * (image x mask) / G * mask`, i.e. the blur uses valid pixels only and is
   renormalised; where `G * mask` is 0 the input pixel is copied. Two Gaussian convolutions per level instead of one.
2. **Rejection** (`DoGImgLib2.findPeaks`, shared by both): a candidate is dropped if the mask is `<= 0` at its
   centre or at any pixel of its 3x3x3 neighbourhood. In the scale space the mask of an octave is the full-resolution
   mask subsampled by the octave's factor.

The DoG core also computes its automatic min/max inside the mask; the scale space takes the intensity range from its
driver (`FusionTools.minMax`), which would need the masked version.

**Derived:** rejection alone is not enough on a canvas padded with zeros. The step from the background to the padding
gives a DoG ridge about one sigma inside the data, with the sign of bright spots and an amplitude of about 0.24 x the
step height in normalised intensity, whatever the sigma (e.g. background 100 on a range of 2000: 0.012, at or above
common thresholds). The 1-px rejection does not reach it. The weighted blur returns a constant for a constant
background, so it has no such ridge.

**Agreed** (Stephan: "it sounds good what you proposed, accepted"): no user option for simple or advanced mask
handling, and no reject-only mode. Keep the weighted blur and make it cheap per block: a block whose mask (plus kernel
halo) is all 1 uses the plain Gauss (same result up to float rounding, and identical to a detection without a mask), a
block whose mask is all 0 is skipped. The weighted blur then only runs along the footprint's border, and the empty
corners of the canvas cost nothing in the blocked path. The intensity range is computed inside the mask for both
detections (the scale-space driver needs the masked min/max).

### What a mask does per fusion type (Derived)

| Fusion type | Sheared view | Arbitrary binary mask |
|---|---|---|
| Closest pixel wins (to be replaced, section 6) | footprint: the view never wins outside | mask 0: the view never wins there |
| First / last tile wins, max intensity | footprint is the mask | mask ANDed with the box mask |
| Average | footprint as 0/1 weight | mask as 0/1 weight |
| Average with blending | analytic ramp at the slanted faces | distance transform needed |

**Agreed:** blending with an arbitrary mask is done properly (a ramp towards the mask edge, which needs the distance
transform) or not at all: no hard step at the mask edge as a fallback. Stephan: "It's fine to just not support it for
now and add that later." Until then the blended fusion types are not offered for views with an arbitrary mask; the
analytic shear footprint is not affected.

### Effort (Claude's estimate, relative to the xy-anisotropy change)

| Piece | Effort | Why |
|---|---|---|
| Shear footprint in the main fusion, masks wired into detection | much smaller | analytic weights; the drivers only pass a parameter |
| Binary masks in the main fusion, incl. BigStitcher-Spark | smaller | one more block per view |
| The other fusion paths | comparable, can be deferred | `BlkThinPlateSplineFusion` (+ `tps/MaskingFunction3D`), `fusion/transformed/nonrigid/NonRigidTools`, `deconvolution/util/ProcessInputImages`, `fusion/FusionTools` each compute their own weights |
| Code that reads pixels without weights | comparable | content-based weights, intensity matching (`IntensityMatcher`), min/max estimation and pyramid downsampling would treat padded zeros as data |
| Where masks come from | the largest | storage next to the XML, creation tools, display in BigDataViewer |

**Proposed:**

- Order: (1) an optional "valid region" on the image loader, used by detection and the main fusion: all the shear
  support needs; (2) stored masks per view as a separate feature on the same hook.
- For the shear loader, fill the padding with the nearest valid pixel of each row instead of zeros (cheap in integer
  space); this reduces the "reads pixels without weights" row.

Superseded: Claude first proposed weight maps from 0 to 1 instead of binary masks. Stephan chose binary.

## 6. Which view wins: "deepest inside its own view" replaces closest-pixel-wins

### Agreed

- Tiles continued **along the scan direction** will occur, next to tiles side by side and layers in height.
- "The pixel deepest inside its own view wins" **replaces** closest-pixel-wins. Bit-identical fusion output for
  existing data is not required (Stephan: "it's fine to be replaced").

### How closest-pixel-wins works today (Read)

`Distance`: the squared Euclidean distance in fused coordinates from the fused pixel to the view's centre mapped
through the whole transform chain; `+infinity` outside `[0, dim-1]` of the source (tested in source coordinates).
`ClosestPixelWins`: the smallest distance wins, strict `<`, so the first view wins ties.

For a sheared view the centre of the canvas and the centre of the raw stack are the same point in the fused volume
(an affine maps a centre to a centre), and the distance is the physical distance to the centre of the deskewed volume.
With `a`, `b` the position in the image plane and `s` the stage travel, both from the centre:

- fused distance² = `a² + b² + s² + 2·a·s·sin θ`
- raw-stack distance² = `a² + b² + s²`

### Why no distance to the centre works (Derived)

A deskewed stack is a parallelepiped: top and bottom faces horizontal (they contain the scan direction and y), end
faces = first and last image plane, tilted. The seam between two tiles is the plane halfway between the centres,
perpendicular to the shift in the frame the distance is measured in.

| Tiles shifted | Fused distance (today) | Raw-stack distance |
|---|---|---|
| sideways (y) | mid-overlap | mid-overlap |
| in height (layers) | mid-overlap | cuts the overlap at an angle |
| along the scan | cuts the overlap at an angle | mid-overlap |

"At an angle": the seam is inside the overlap only in a narrow band; elsewhere one view wins the whole overlap and
the hand-over sits on the first or last valid plane of the other. Example, View_A geometry, two scans overlapping by
20 µm: the band is about ±12 µm of the 127 µm camera field.

The along-scan shift and the height shift are perpendicular to each other, the faces they cross are not. No centre
distance (in any frame, any ellipsoidal metric) puts the seam parallel to both pairs of faces. So there is also no
exact generalization that keeps today's formula for unsheared views.

### The new rule (Agreed: the product of the per-axis depths, for now)

- **Weight:** the existing analytic `Blending` weight with the blending range set to half the view size per axis, so
  that it never saturates. With the default range (`FusionTools.defaultBlendingRange` = 40 px) the weight is 1
  everywhere deeper inside and two views would tie in any overlap wider than twice the range. The ramp is a lookup
  table (30 entries), so it is cheap.
- **Combination:** the largest weight wins (`ClosestPixelWins` with the comparison reversed); weight 0 outside the
  footprint or where the mask is 0.
- **Sheared views:** evaluated on the raw box with the integer shear in the transform, as for the mask.
- **Effort:** small: one combiner, the fusion type in the dialog and in BigStitcher-Spark, no new weight code.

Where the seam ends up (Derived):

| Tiles shifted | Seam |
|---|---|
| sideways (y) | mid-overlap |
| along the scan | mid-overlap, parallel to the image planes |
| in height (layers) | inside the overlap, but sloped from one face to the other along the scan |

The slope for layers comes from the stagger: stacked sheared volumes are offset along the scan, so near one view's
end face the other view is preferred.

Compared with closest-pixel-wins (Derived):

- **Identical:** equal tiles shifted along their own axes (the regular mosaic), including where four tiles meet.
- **Registered tiles a few pixels off the grid:** the seam moves by a few pixels.
- **Diagonal shifts, brick patterns:** a curved seam through the overlap instead of a straight one between the centres.
- **Tiles of different size:** closest-pixel-wins can put the seam on a tile border (tiles of 1000 and 300 px
  overlapping by 100: the small tile wins the whole overlap); the new rule keeps it inside the overlap, about a quarter
  of the way in from the small tile's border, so the small tile wins about three quarters of the overlap (relative
  ranges favour the smaller tile; corrected after the review, section 16.2.3).

Alternatives looked at (Derived):

- **Plain distance to the nearest face** (the true distance to the footprint's border): mid-overlap for layers too,
  but all tiles of a mosaic share the top and bottom faces, so near those both views have the same value and the seam
  jumps to one tile's border. Not usable as is.
- **Soft minimum of the per-axis distances** (1 / sum of 1 / distance): close to mid-overlap in all three arrangements
  and for tiles of different size, no ties; needs new weight code. **The fallback to come back to if the seams of the
  product rule cause issues** (see below).

### The seam between layers: product or soft minimum (decided: product for now)

Two layers, the upper one being the lower one moved straight up (same stage start). Because the stacks are slanted,
the lower stack's top is offset along the scan against the upper stack's bottom; the two overlap in a thin slab that
ends at the lower stack's end face on one side and at the upper stack's end face on the other (Derived; View_A
geometry with layers 60 µm apart: slab 9.5 µm thick, 109 µm long, stagger 91 µm).

- **Product of the per-axis depths** (the `Blending` weight): close to a stack's end face its weight goes to 0, so the
  other layer wins the whole thickness of the slab there. The seam rises from one face of the slab to the other over
  the slab's length and is at mid-height only in the middle. In a mosaic this repeats with every tile along the scan:
  the layer-to-layer seam is a wave through the full thickness of the overlap, and in places a layer is used right up
  to its top or bottom face.
- **Soft minimum:** the nearest face dominates, so the seam stays near mid-height and bends only close to the stacks'
  end faces (within about the slab's thickness).

If the acquisition offsets each layer along the scan so that the slanted stacks line up, there is no stagger and both
rules give a flat seam at mid-height.

**Agreed:** the product for now. Stephan, 2026-11-16: "product is fine for now. but remember your suggestion in case
issues arise later."

**Remembered fallback:** if the layer-to-layer seams turn out to be a problem (a visible wave along the scan, or
layers used right up to their top or bottom face, e.g. a lasered surface), switch to the soft minimum: weight =
1 / (sum over the three axes of 1 / distance to the nearest face along that axis), distances perpendicular to the
faces in fused pixels. It needs one new analytic weight (style of `Masking`) instead of the `Blending` reuse, gives the
same seams as closest-pixel-wins on a regular grid, and also keeps the seam near mid-overlap for tiles of different
size. Claude had recommended it because layers are a main case for VIPS-LICONN.

For the Shroff views closest-pixel-wins is not meaningful in any metric: the three views look at the same volume, so
their centres nearly coincide (as far as Claude understands the dataset). The rule matters for tiled stage scans.

## 7. Pyramids

**Agreed:** sheared views are downsampled in x and y only (Stephan: "we only downsample in YX"). Averaging raw planes
would mix planes that are offset by the shear. The pyramid is that of the raw stack, so an ordinary writer makes it;
the loader re-indexes each level lazily. z joins late, still in raw space, once neighbouring planes are at most half
a pixel apart (Stephan: "late raw z join it is!"); the schedule is under "Details" below.

### Each level has its own integer shear (Derived)

At a level with xy factor f the shear is s / f level pixels per plane and is rounded on its own. View_A (s = 13.52 raw
px per plane, 0.0618 µm pixels, 0.549 µm plane spacing):

| Level f | Shear in level px | Integer shear | = raw px | Leftover, raw px / plane | Leftover, level px / plane | Skew of the grid |
|---|---|---|---|---|---|---|
| 1 | 13.52 | 14 | 14 | −0.48 | −0.48 | 3° |
| 2 | 6.76 | 7 | 14 | −0.48 | −0.24 | 3° |
| 4 | 3.38 | 3 | 12 | +1.52 | +0.38 | 10° |
| 8 | 1.69 | 2 | 16 | −2.48 | −0.31 | 16° |
| 16 | 0.845 | 1 | 16 | −2.48 | −0.155 | 16° |
| 32 | 0.42 | 0 | 0 | +13.52 | +0.42 | 57° (the raw stack) |

- **The levels do not nest.** Level 4 (12 raw px per plane) is not a downsampled copy of level 0's canvas (14); it is
  sheared against it by 2 raw px per plane. The level's transform (level canvas to level-0 canvas) therefore carries a
  shear term, `n0 x fz − fx x nL` full-resolution pixels per level plane, next to the usual scale and half-pixel
  offset. The alternatives (rounding each plane's shift on its own, or downsampling the canvas) give plane-to-plane
  jitter or need the canvas stored.
- **Read:** fusion (`DownsampleTools.openDownsampled`: `m.concatenate( level transform )`) and detection
  (`correctForDownsampling`: `t.apply`) use the level's whole affine, so positions stay right; `DownsampleTools.scale`
  reads the diagonal for scales only. BigDataViewer takes general affines. **To audit:** `PatchExtractor` (uses the
  factors only, and must sample its cubes through the leftover shear), intensity matching (`TileInfo`,
  `IntensityMatcher`, `IntensityPreview`), the split-image and flat-field loaders, `SplittingTools`,
  `DisplayRawImagesPopup`, `InteractiveAnisotropy`.
- **The grid gets more skewed with each coarser level**, because the integer shear of level f is a multiple of f raw
  pixels. Interpolation does not care (neighbouring planes stay within half a level pixel): fusion and BigDataViewer
  are fine at every level. Axis-aligned filters see tilted objects: by the formula of section 4 a round object loses
  0.4% DoG response at level 4, 1% at 8 and 16, and 20% at 32; an object three times longer in z loses 3% and 8% at 4
  and 8/16 (not simulated at these angles). A scale space opened at level 1 or 2 is not affected, its octaves
  subsample the same grid.

### Details (Agreed where marked, otherwise proposed and not yet confirmed)

- **A tool to re-validate the integer shears** (Stephan's addition, 2026-11-16: "maybe we need a little tool to
  re-validate integer shears? Just in case it changes too much?"). Proposed shape: (1) a check that reports, per view,
  the leftover shear in px per plane that its current registration implies (from the linear part of the view's whole
  transform, e.g. the off-diagonal of a QR decomposition, so it does not depend on how the transform list is built)
  and warns above a limit (proposal: 1 px per plane, where neighbouring planes no longer line up for the
  interpolation); it can also be logged after a registration. (2) An explicit "re-round" action for such views. It
  rewrites no image data: the integer shear is only a parameter of the lazy re-indexing, level 0 and the pyramid stay
  as they are (a level that now breaks the z rule is skipped). It does move the pixel grid, so it converts what refers
  to it, exactly: stored interest points by X' = X + (n' − n) x Z (the same in y), the leftover transform so that the
  view's total transform is unchanged, the analytic footprint. An explicit migration, never a side effect.
- **The integer shears are part of the loader's definition (Agreed, 2026-11-16):** the loader stores the nominal shear (px per plane in x
  and y), every level's integer shear is rounded from it, and the true shear lives in the transform chain. Refining
  the shear must never change the pixel grid that stored interest points refer to. Example: nominal 13.52 gives 14 at
  level 0 and a leftover of −0.48 in the transforms; if the true shear turns out to be 13.8, or even 14.6, only the
  leftover changes (−0.2, +0.6) and the loader keeps 14. Any affine registration refines the shear this way without
  knowing about it. Changing the nominal shear itself is re-defining the dataset (points and masks are then invalid).
- **Detection accepts the skew up to a limit (Agreed for now, 2026-11-16:** "sounds good for now. Note as an option
  for improvement if it yields issues"**).** Options to come back to if detection at coarse levels turns out to be a
  problem: open level 1 or 2 (3° skew) and downsample on the fly; the stored canvas levels of "Remembered
  alternative" below (3° at every level); or, the most general one, detect on a view in which the leftover shear is
  removed by a 1-D linear interpolation along the sheared axis per plane (0° at every level and for every geometry,
  at the price of a slight, plane-dependent blur; detections are mapped back through the leftover shear).
  **What the limit does** (explained 2026-11-16): tan(skew) = leftover in level px per plane x level pixel size /
  plane spacing. Above the limit the level is not opened for detection; detection opens the coarsest finer level that
  is within the limit and averages the remaining factor itself, which keeps that level's skew. Same detections,
  mapped back exactly, but more data is read (4x per skipped xy level); the log names the level and the skew. If no
  level is within the limit, detection runs on the requested level with a warning: that happens when the plane
  spacing is close to the pixel size, where level 0 itself can reach atan( 0.5 x pixel / spacing ), up to 27°.
  20° is a judgment and a parameter: about 1.6% response loss for round objects and 12% for objects three times
  longer in z; View_A's schedule has 3° to 16°, View_B's 1° to 11°. A shear of exactly 12.0 px per plane with
  View_A's voxels would have 0° at levels 1 to 4 and 24° from level 8 on, so its detection at 8x or coarser would
  read level 4. Detection normally opens the pyramid level that matches the requested
  downsampling. For a sheared view it does the same as long as the level's skew is below a limit (proposal: 20°, about
  1.6% response loss for round objects); a level above the limit is not used, detection opens the next finer level
  and downsamples the rest itself. For View_A every level of the agreed schedule passes (3° to 16°); a hand-entered
  level such as (32,32,1) (57°) would not. The limit is on the skew and not on "integer shear 0" (Claude's first
  wording), because a view with a small shear, below half a pixel per plane, has integer shear 0 at every level and is
  fine. Fusion and BigDataViewer use every level. The log states the skew.
- **The resave dialog** proposes the schedule below for sheared views.
- **z joins late, still in raw space (Agreed, 2026-11-16;** chosen over storing unsheared levels, so that long scans
  do not keep all their planes at the coarse levels**).** Once the pixels are so coarse that two neighbouring raw planes are offset by at most half
  a pixel, they are averaged as in any pyramid: no unshearing, no padding, the ordinary writer, only a different level
  schedule. Condition for halving z in a step: s x fz_old / fx_new <= 0.5. View_A:
  (1,1,1) (2,2,1) (4,4,1) (8,8,1) (16,16,1) **(32,32,2) (64,64,4) (128,128,8)** ...; the averaged planes are 0.42 px
  apart in each of these steps. From the join on the shear per level plane stays at 0.845 px, so the integer shear
  stays 1 and the skew stays 16° (a level (32,32,1) would have integer shear 0 and the raw 57°). z joins one to two
  levels later than isotropy would ask for (xy factor 2 s versus s / tan θ, a ratio of 2 tan θ), so the coarse levels
  have at most 2 to 4 times more planes than an isotropic pyramid.
- **Levels with a z factor** in an existing pyramid are accepted if their shear is at most 1 px per level plane (the
  planes averaged were then at most half a pixel apart), skipped otherwise.
- Each level has its own analytic footprint (the raw level's box and its integer shear).

### Unequal x and y factors on top of shearing

Stephan, 2026-11-16: the pyramid "can be xy-anisotropic on top of shearing". A level has factors (fx, fy, fz) that may
all differ, and the shear may be along x, along y or both (sx, sy in raw pixels per raw plane). Every rule of this
section holds per sheared axis, with that axis's own factor (Derived):

- **Shear at a level:** `sx x fz / fx` level pixels per level plane in x, `sy x fz / fy` in y; each is rounded to its
  own integer shear. The level number f of the table above is the factor of the sheared axis.
- **Shear terms of the level transform:** `n0x x fz − fx x nLx` in x and `n0y x fz − fy x nLy` in y.
- **z may be halved in a step** only if the two planes it averages are at most half a pixel apart in **both** axes:
  `|sx| x fz_old / fx_new <= 0.5` and `|sy| x fz_old / fy_new <= 0.5`. This comes on top of the usual rule of the
  proposal (z is not downsampled while it is the coarsest axis), which matters for small shear angles.
- **An existing level with a z factor** is accepted if the shear is at most 1 px per level plane in both axes.
- **Skew:** per axis, leftover in raw pixels of that axis x its pixel size / plane spacing.
- If the shear runs along the coarser lateral axis, whose factor lags behind, z joins correspondingly later.

**Read:** today's proposal (`Resave_HDF5.proposeMipmaps` → BigDataViewer's `ProposeMipmaps`) doubles every axis whose
voxel size is at most twice the smallest. A 2:1 ratio between x and y (all three Shroff views) therefore keeps equal x
and y factors, (2,2,1), (4,4,1), ...; a larger ratio starts with steps in the finer axis only, e.g. (2,1,1). The
factors are also a free text field. Detection needs nothing new: the canvas has the raw pixel sizes, so the
conventions of the xy-anisotropy work (`claude.md`) apply as they are.

### Remembered alternative

Store coarse levels as a pyramid of the **canvas** (written from the sheared view of a fine level, downsampled in x,
y and z as usual); the fine levels stay raw. Stephan's version (2026-11-16): keep the raw xy-only levels and store
unsheared levels from the level on where z is downsampled; they are much bigger in extent but mostly empty, which
costs little (empty blocks are not stored). Such levels have plain scales as level transforms and a skew of 3°. The
price: a shear-aware pyramid writer, two kinds of levels in the loader, and stored levels that are no longer a
pyramid of the stored level 0 (other tools reading the container see raw fine levels and deskewed coarse ones).
Compared with the late raw z join it only buys the smaller skew at coarse levels (3° instead of 16°) and z one to
two levels earlier. To come back to if detection at coarse levels becomes a problem.

Stephan's summary of the plan as it stands (2026-11-16): "we always store just xy downsamplings, and remember the
integer-shear-shift per level + an affine mipmap transform to map it into the s0 integer transform."

## 8. BigStitcher, BigStitcher-Spark, pcmatch

**Agreed:** "any old de-skewing just goes away" (Stephan, 2026-11-16): BigStitcher's "(De-)Skew Images" action
(`SkewImages`, `SkewImagesCommand`) is removed.

**Out of scope:** `../shroff-shearing` is a different project. Stephan shared it for context only, read-only; nothing
in this design changes it or says anything about its preprocessing steps.

**Agreed** (Stephan, 2026-11-16: "I agree to 1-5 above"; the Spark entry point is refined in section 3, "The
wrapping loader"):

- **How a view is declared sheared:** ~~an explicit "Define shear ..." action in the explorer, options of
  `define-dataset` in BigStitcher-Spark~~ superseded the same day: the shear (px per plane in x and y, or stage step
  and angle) is given to the resave, in the GUI and in BigStitcher-Spark (section 3, "The wrapping loader").
- **Datasets made with the old skew action** still open (their shear is an ordinary affine in the registrations);
  no migration is offered.
- **pcmatch needs no change:** it reads the containers directly and would see the raw sheared stacks, while the points
  are in canvas pixels. Sheared datasets get their embeddings from MVR / BigStitcher-Spark only (`PatchExtractor`,
  through the loader and the leftover shear).
- **Command line:** the constant `CLOSEST_PIXEL_WINS` keeps its name so that scripts go on working; only its
  description changes to the new rule.
- **BigStitcher** must build against MVR 11 first (its master pinned MVR 9.1.0 when checked earlier in this session).
  Its phase-correlation stitching would need the footprint, otherwise the empty corners of the canvas enter the
  correlation (not read in the code in this session). Sheared tiles are aligned with interest points at first, phase
  correlation later.

**Agreed (2026-11-16):**

- **Only for views with a shear loader in their chain.** Stephan: "we only need that if any imageloader in the chain
  of imageloaders is a shearing transform (correct?)". Correct: for every other view the footprint is its box and
  nothing changes, the code path stays today's. The question "does this view have a valid region other than its box"
  is the valid-region hook of section 5; wrapping loaders forward it (a split tile of a sheared view: its tile box
  intersected with the sheared raw box, i.e. two analytic box masks ANDed). Stored masks later use the same hook.
- **BigStitcher-Spark planning uses the footprint, not the canvas box.** Efficiency only, results are the same.
  Detection lays blocks over the view and runs one task per block; on the canvas most blocks are empty (View_A 58%, a
  10,000-plane scan about 98%). The agreed shortcut makes an empty block cheap, but its task is still scheduled, so
  the driver drops the blocks that do not touch the footprint (a geometric test) before creating tasks. In the same
  way the bounding box of the fused volume and the list of views per output block come from the footprints. The
  resave is not affected (it works on the raw blocks). Part of the canvas-size topic.

Commands that inherit the design through MVR without changes of their own: matching, solver, the affine fusion
(block-based path), the headless screenshots.

## 9. Canvas size

"Canvas" = the image the wrapping loader serves: the axis-aligned bounding box, in the view's own pixel grid, of the
raw stack after every plane has been shifted by its whole number of pixels. It is the image size the loader reports
and the XML `<size>`. It is not the bounding box of the fusion, which is a box in world space. The canvas is
`W + |nx| x (D − 1)` wide (and `H + |ny| x (D − 1)` high with a shear in y) for a raw stack of W x H x D. View_A: 4848 instead of 2048 px wide, 42% of it data. A 10,000-plane scan with the same shear: about
142,000 px wide, 1.4% data. The canvas is virtual (lazy, nothing stored), so its size only matters where code takes
the image box for the view's extent or walks over all of it.

**Agreed** (Stephan, 2026-11-16: "yes, great!"; the principle: the footprint is the view's extent, never the canvas
box; this includes the exact pair test for every view, sheared or not):

- **Extent in space.** Every site that plans with a view's extent already takes a box and an affine (the view's size
  and its registration): the fused bounding box (`BoundingBoxMaximal`, `BoundingBoxMaximalGroupOverlap`), which views
  overlap (`SimpleBoundingBoxOverlap`, `ParallelepipedOverlap` / `ViewNeighbors`: an exact test for two
  parallelepipeds that already exists), the overlap filter for interest points (`TransformationTools`), overlap-only
  detection (`OverlappingRegions`), the views per fusion block and the weights (`BlkAffineFusion`, `FusionTools`,
  `LazyFusionTools`), deconvolution, splitting, BigStitcher-Spark. One helper returns (box, affine) per view: the
  image box and the identity for an ordinary view, the raw box and the integer shear for a sheared one; the sites put
  that affine in front of the registration. The footprint is still a parallelepiped, so the existing maths holds.
  Without it nothing is wrong, only wasteful: pairs compared that do not overlap, a fused box with empty margins,
  views loaded where they contribute nothing.
  **To be done properly (Stephan, 2026-11-16):** "for interest point registration it would be great to really check
  the data, not the entire bounding box. we learned from tiled stitching of VIPS that taking the bounding adds tons of
  unnecessary tests. Same for fusion I presume." So the tests are exact on the footprints, not on bounding boxes:
  - **Read, today:** pair selection for registration (`SimpleBoundingBoxOverlap`) and the views per fusion block
    (`fusion/blk/Overlap`) compare axis-aligned bounding boxes in world space of the transformed image boxes
    (`estimateBounds`), which over-counts for anything slanted or rotated. The interest-point overlap filter
    (`TransformationTools`) pre-selects view pairs the same way, but its per-point test is already exact (the point
    is mapped into the other view's pixels and tested against its image interval).
  - **Pair selection:** the bounding-box sweep stays as the cheap first pass (it scales to 100,000 views), then the
    exact test of the two footprints decides (`ParallelepipedOverlap.intersects`, a separating-axis test that exists
    and is used by `ViewNeighbors`).
  - **Interest-point overlap filter and overlap-only detection:** a point counts as overlapping if it lies inside the
    other view's footprint (mapped into its raw pixels, tested against the raw box).
  - **Fusion:** the views of an output block are those whose footprint intersects the block (box against
    parallelepiped, the same test); the fused bounding box is the box around the footprints' corners; the analytic
    masks decide per pixel as agreed.
  - The exact pair test applies to every view, not only sheared ones. For axis-aligned tiles it gives what
    the boxes give; rotated or affine-registered views lose the pairs whose boxes do not really intersect.
  - Later, stored masks can narrow this further through the same hook.
- **Detection walks z slabs, not the canvas.** The peak search and the block lists run over regions that cover the
  footprint: slabs of a few planes, each with its own tight box (32 planes of View_A: 2482 px wide, 82% data). The
  mechanism exists (`InterestPointParameters.regions`, one detection call per region, results combined, from the
  overlap-only detection).
- **Whole-image readers go below the shear.** The intensity range and anything else that only needs the pixel values
  reads the raw image through the valid-region hook (same values, no padding). Previews that open a whole view in
  ImageJ (interactive DoG, "display raw images") would hold the canvas (2.4x the memory for View_A); they show the
  raw stack or a slab.
- **Splitting cuts the raw stack, below the shear** (shear of split of base), not the canvas. Each tile is then a
  small sheared view of its own: small canvas, mostly data, and it nests across the pyramid levels as the split
  loader requires. Tiles cut from the canvas would be axis-aligned at level 0 only, because the levels' canvases do
  not nest (section 7). The split action on a sheared dataset therefore inserts itself below the shear loader.
  (This replaces "split of shear of base" in section 3.)

**Consequences to know (Derived):**

- **Stored positions are float32** (interest point store, `claude.md`): exact to 0.0005 px at View_A's canvas width,
  0.016 px at 142,000 px (10,000 planes), 0.125 px at 1.4 million px (100,000 planes). Fine up to some ten thousand
  planes; beyond that such a scan has to be split (previous point) or the store needs float64.
- **Block shape.** A canvas block of k planes touches a raw x range that is `n x (k − 1)` wider than the block: 64
  planes of View_A add 882 px, so a block 256 px wide reads 4.4 times its width. The chunk cache hides most of it;
  flat blocks (few planes) avoid it, which matters for the BigStitcher-Spark block sizes.
- **The XML `<size>` of a sheared setup** is the canvas size of level 0; each level's canvas has its own size (not
  the level-0 size divided by the factors).

## 10. Sign and mirror conventions

**Agreed** (Stephan, 2026-11-16: "agreed on all"), including the separate "shear" entry of point 4:

1. **Definition and sign.** The shear is two numbers, `sx` and `sy`, in raw pixels of that axis per plane, defined in
   the raw stack's own index space: the deskewed position of raw pixel (x, y, z) is X = x + sx·z, Y = y + sy·z. This
   is the convention of hot-knife's `--shearX` / `--shearY` ("e.g. -13"). Seen in the raw stack, a structure that
   stands still in the camera frame moves by −s pixels from one plane to the next.
2. **Rounding** is half away from zero, so that a mirrored stack gets the mirrored integer shear (`Math.round` gives 2
   and −1 for ±1.5).
3. **Origin.** Raw pixel (0, 0, 0) stays where the view's registration puts it, whatever the sign. For a negative
   shear the canvas is shifted so that it starts at 0 (plane 0 then sits at `|n| x (D − 1)`); that offset is taken out
   again in the view's transforms, per level in the level transform.
4. **Where the leftover lives.** In an entry of its own, "shear", in the view's transform list, applied first (before
   the calibration, so last in the list), in pixel units: the leftover shear per plane and the offset of point 3.
   **Read:** a "calibration" entry is created in three places (`DatasetCreationUtils.createViewRegistrations`,
   `Apply_Transformation.setModelToCalibration` = "reset to calibration", `headless/definedataset/DefineDataSet`), and
   `RemoveTransformationPopup` removes the oldest entry ("typically calibration"). The three creators must also create
   the "shear" entry for a sheared view, from the loader's nominal shear, or a reset would silently lose it (0.48 px
   per plane is 96 px over View_A's 200 planes). The alternative, folding it into the "calibration" entry, is less
   visible in the Registration Explorer and gives the re-validation tool no entry of its own to adjust.
5. **Voxel size in z** of a sheared view is the plane spacing along the optical axis (stage step x cos θ), not the
   stage step (View_A: 0.549 µm for a 1 µm step). The resave dialog can take stage step, angle and pixel size and
   compute both the shear and this spacing.
6. **Flips and mirrors stay in the registrations.** View_B's z flip is an ordinary transform; the loader never
   reorders or mirrors planes. Planes stored in reverse order simply mean the opposite sign of the nominal shear.
7. **A wrong sign costs no rewrite.** The raw data and the pyramid do not depend on the sign (the late z join depends
   on |s| only); it is corrected with the re-validation tool of section 7. A wrong sign is easy to see: the shear
   doubles instead of cancelling.

## 11. Where masks come from

### Agreed (Stephan, 2026-11-16)

- **Two kinds besides the loader's footprint:** analytic masks and stored masks.
- **One mask per view for now.** No labels and no choice per processing step: a view that has a mask uses it wherever
  masks are supported.
- **Stored masks are 3D or 2D (XY, XZ, YZ)** and have a resolution. "The mask would have the size of raw stacks."
- **Format:** OME-Zarr only, 8-bit unsigned.
- **`masks.zarr` next to the XML.**
- **Masks will mostly be created outside MVR.** MVR needs an import that assigns them to views: one per view, one for
  all views, or one per channel.
- **Inside MVR only analytic and 2D masks are made;** both wait in memory and are written when the dataset is saved.
- **First tool:** a bounding box in BigDataViewer.
- **Downsampled masks are created** ("I guess so").
- **The typical use is with normal stacks,** not sheared ones.
- **Import copies** the mask into `masks.zarr`, "unless it is already in masks.zarr and conforming" (OME-Zarr, 8-bit
  unsigned, values 0 and 255, the right size, the coarser levels present). The copy sets every non-zero value to 255
  and adds the coarser levels, so the dataset is self-contained and the pyramid is guaranteed.
- **Valid is 255, invalid is 0** (Stephan: "I think we should set the mask to 255. Then we can also do all
  transformations in 8bit, saving tons of memory and potentially compute."). Claude agrees: a transformed mask block
  is 1 byte per voxel instead of 4; with 255 an 8-bit interpolation result still tells "all valid" from "almost all"
  (with 1 it would round at one half); it is ImageJ's convention for binary masks and displays at full contrast; and it
  leaves room for graded weights (0 to 255) later without a new format, e.g. a stored ramp for blended fusion.
  Wherever the earlier sections say "the mask comes back as 1", the stored value is 255.

### Agreed in detail

Claude's proposals, confirmed by Stephan on 2026-11-16 ("sounds good! stored masks: yes; XML yes; coarser: yes").
This covers the box set with its order-independent meaning, its evaluation through the pixel grid, its combination
with a stored mask, the coordinates of stored masks, the definitions and assignments in the XML, the AND for the
coarser levels, and the 8-bit lookup.

- **What an analytic mask may be:** a **set of boxes**, each with an optional affine in front of it and each either
  **additive or subtractive** (Stephan, 2026-11-16: "a set of 'single boxes with an optional transform, nothing
  else'? This way one can remove a block or two in the middle, keep the rest. It should maybe also be additive or
  subtractive, makes some descriptions much easier"). No other shapes. Each bound of a box may be open, so a plane
  range, a strip or a border is a box. The affine is there for the BigDataViewer bounding box: a box drawn in world
  space is not axis-aligned in a rotated view, so it is stored as the box plus the view's registration at that moment
  (it then stays on the data when the view is registered again). Meaning and evaluation:
  - **Meaning, independent of the order:** a pixel is valid if it lies in at least one additive box (or anywhere in
    the view, if the set has no additive box) and in no subtractive box. Only subtractive boxes = "everything but
    these"; only additive ones = "only these"; subtraction always wins. (An ordered list, where a later box overrides
    an earlier one, could also add something back inside a removed region, but is harder to read.)
  - **Evaluation through the same path as a stored mask:** the set is rendered lazily into an 8-bit block on the
    pixel grid (box tests, nothing is read) and then goes through the cell-minimum lookup below. Evaluating each box
    analytically and combining the results would be wrong at the borders: a position between two additive boxes that
    touch has valid pixels on both sides but lies inside neither box, and a subtractive box must also invalidate the
    positions whose interpolation reads from inside it. One code path, exact for any combination. The view's own box
    and the shear footprint stay analytic (`Masking`). Detection tests a block against the boxes first and renders
    only when the block is neither clearly inside nor clearly outside.
  - **Together with a stored mask:** as both end up as 8-bit blocks, a view's valid region can be its stored mask
    (if any) AND its box set (if any), still one mask per view. E.g. a tissue mask minus a box around a bubble.
- **A 2D mask** is a 2D array with its plane named (XY, XZ or YZ) and is constant along the third axis.
- **Coordinates of a stored mask:** those of the stored image (the raw stack), at full resolution or at a stated
  downsampling of it. For a normal stack that is the view itself. For a sheared view the shear loader re-indexes the
  mask exactly as it re-indexes the image (whole pixels, a binary mask stays binary); the re-validation tool then
  never touches masks. This replaces Claude's first proposal (the re-indexed grid, as for interest points), because
  masks come from outside tools, which see the stored raw data, and an XY mask is a camera-field mask.
- **One mask for many views:** masks are defined once and assigned to views. The XML holds the definitions (id, kind,
  path or the numbers of the box) and the assignments as runs of setups and timepoints, as the display settings do
  ("setups=0-99,104"). "All views" or "channel 1" is one line. A stored mask must fit the size of every view it is
  assigned to (checked on assignment). A BigDataViewer bounding box for many views is one box with one frozen affine
  per view.
- **Import:** takes OME-Zarr masks from outside and assigns them (one for all, per channel or per view by a file
  pattern). Also as a BigStitcher-Spark command for large masks.
- **Downsampled masks:** yes, for image levels coarser than the mask itself; without them a coarse overview would
  read the whole fine mask. They are made with AND (a coarse voxel is valid only if every voxel it covers is), which
  is the pyramid version of "use a pixel only where the mask is 1". The levels follow the image's pyramid factors and
  are stored as the levels of the OME-Zarr multiscale. Levels finer than the mask need no copy, the mask is looked up.
  Used through its own affine, a mask's edge loses up to one mask voxel (conservative).
- **Evaluating a stored mask in 8 bit, without interpolation (Stephan's summary, 2026-11-16:** "if one mask pixel in
  the 2x2x2 neighborhood is not 255 we return that, and we know not use that 'interpolated' pixel"**).** The 2 x 2 x 2
  neighbourhood is the eight source pixels the linear interpolation of the image reads at that position; if the image
  is fused with nearest-neighbour interpolation, only the nearest pixel's mask value counts. For a binary mask, "all source pixels that contribute
  to the interpolation are valid" is the minimum over the 2 x 2 x 2 cell the position falls into. So the mask block is
  eroded once by that cell minimum (byte operations), and the transformed mask is a plain lookup of the cell (nearest
  neighbour with a half-pixel shift): 8 bit throughout, exact, one read per fused pixel instead of eight with
  weights. If a mask is interpolated in 8 bit instead, the result is rounded and compared with 255 (an invalid
  neighbour with less than 0.2% weight then slips through); never truncated, which would reject fully valid pixels
  whenever the float weights sum to just under 1.

### Later

Drawing masks, 2D masks made in MVR from a projection, combining masks, more than one mask per view, masks derived
from other data, the bounding box around the masked data, blended fusion with stored masks (section 5).

### Who uses them (from the earlier sections)

Detection (weighted blur, rejection, block shortcut), the block-based fusion (ANDed into the masks and weights), the
intensity range, later the overlap tests. Separate topics: BigDataViewer display, intensity matching, the other
fusion paths.

## 12. BigDataViewer support for masks

Stephan, 2026-11-16: "Tobias Pietzsch said he implemented it already, is that true?" **Yes (Read,** in
bigdataviewer-core 10.6.12, the version MVR resolves, with imglib2 8.0.0**):**

- **Masked sources.** `bdv.viewer.Source` has `getMaskedSource( t, level )` and `getInterpolatedMaskedSource( t,
  level, method )`. They return pixels of imglib2's `net.imglib2.type.mask.Masked` type: a value plus a mask between
  0 and 1. By default the mask is 1 everywhere.
- **Sources of a dataset** (`bdv.AbstractSpimSource`) return mask 1 inside the image and 0 outside, with a masked
  interpolation at the border (`MaskUtils.extendAndInterpolateMasked`, `MaskedClampingNLinearInterpolatorFactory`).
- **Rendering.** `AlphaWeightedAccumulateProjectorARGB` asks for the masked sources
  (`AccumulateProjectorFactory.requiresMaskedSources()`) and combines overlapping sources weighted by their masks. The
  default projector (sum) does not use masks.
- **MVR already uses it:** `process/fusion/intensity/ClosestViewSource` wraps a source and sets its mask to 0 wherever
  another view's centre is closer, so that BigDataViewer shows the seams of `CLOSEST_PIXEL_WINS` live
  (`IntensityCorrectionViewer`, `IntensityPreview`, with the alpha-weighted projector).

What is not there: nothing reads a mask from a dataset. The display mechanism exists, the connection to our masks is
ours to make.

**Agreed (Stephan, 2026-11-16):** "let's add the apply masks you suggested for now. It should also work without
masks, just allowing us to do different fusion modes, the ones that work." So the explorer's BigDataViewer gets a
display mode: the usual sum (default), or shown as average, deepest inside, first tile wins or last tile wins
(blending when needed). A view's mask is applied when it has one; without masks the valid region is the image box,
and the modes work all the same. Max intensity and content-based weights are not available this way. Only the viewer
mode for now, no on-the-fly fusion inside BigDataViewer. Not confirmed for now: "show masks" as a source of its own.

**Also agreed (Stephan, 2026-11-16):**

- **"Show masks" as a separate coloured source: yes.**
- **A small extra window "BDV properties"** holds these settings, "to not lose overview": the display mode, "show
  masks", and the coloured / gray mode the explorer has today. **Read:** that mode is the `colorMode` flag of the
  explorer panels, toggled only by the key C in the table (`addColorMode`; pressing it again cycles through five
  colour schemes, `colorOffset`), and applied by `ViewSetupExplorerPanel.updateBDV` (`BDVTools.colorByFactors`,
  `colorSourcesBatch`, `whiteSourcesBatch`). The window makes it visible; the key keeps working.
- **Average with blending is a display mode too** (Stephan: "please add blending to the display mode"): each view
  fades out towards its borders, with the fusion's blending weight as the mask. **For a view with a stored mask or a
  box set the viewer follows the fusion:** the blending mode is not available while such a view is shown (greyed out,
  or falling back to plain average, with a short message), because the blended fusion is not offered for such views
  either (section 5: no hard step at a mask edge, proper blending towards a mask edge is deferred). Stephan,
  2026-11-16: "that is too inconsistent, let's do 1. Follow the fusion" (after first choosing a hard edge with a
  warning). Sheared views and views without masks are not affected.
- **The "BDV properties" window therefore offers:** display mode (sum, average, average with blending, deepest
  inside, first tile wins, last tile wins), show masks (on / off), colours (gray or coloured, with the scheme), and
  the intensity correction preview (on / off, only above the threshold; added with section 13).
  "Only above the threshold" is the existing setting of the intensity correction (the fusion dialog's "Correct only
  above stored threshold", BigStitcher-Spark's `--intensityMaskBelowThreshold`): voxels below the foreground threshold
  stored with a view's coefficients are left unchanged, because the correction was fitted on foreground only. Stephan
  on keeping it as a checkbox in the window: "sounds good!"
- "all other things we are in agreement" (Stephan): the details below stand.

**Details (Claude's proposal, the first point now agreed as above):**

- **"Apply masks" in the explorer's BigDataViewer** (a toggle): the sources are wrapped, in the way of
  `ClosestViewSource`, so that their mask is the view's valid region (shear footprint, box set, stored mask with
  255 as 1), and the alpha-weighted projector is switched on. The viewer then shows exactly the data the processing
  uses. Off by default: the look changes (overlapping views are averaged instead of summed) and masked pixel types
  cost some speed.
- **"Show masks":** the mask as a source of its own, in a colour, to check it against the data.
- **Which fusion strategy the viewer shows** (Stephan, 2026-11-16: "so under apply masks, we cannot use any fusion
  strategy, right?"). **Read:** the alpha-weighted projector computes one thing, the mask-weighted average of the
  sources' colours, sum( colour x mask ) / sum( mask ). With the valid region as the mask, "apply masks" therefore
  shows the average fusion. Other strategies are shown by putting the strategy into each source's mask:
  average with blending = valid region x blending weight; deepest inside, first or last tile wins = valid region,
  and 0 where another view wins (what `ClosestViewSource` does today for closest-pixel-wins). Not possible this way:
  max intensity (it depends on the pixel values and would need a projector of its own) and, in practice, the
  content-based weights. Proposal: the toggle comes with a choice "show as: average / deepest inside / first tile /
  last tile wins" (blending when it is needed); with a "wins" rule every region appears in the colour of its view,
  which shows the seams.
- **Speed against fusing on the fly** (Stephan's question, 2026-11-16; Claude's reasoning, not measured). **Read:**
  today's "display fused" (`DisplayFusedImagesPopup`) fuses lazily with `BlkAffineFusion` at one fixed downsampling
  into an ImageJ virtual stack. For browsing, masked rendering in BigDataViewer should be much faster: it computes
  only the 2D slice on screen, at screen resolution, from the matching pyramid level, coarse first; the lazy fusion
  computes whole 3D blocks at one resolution (a 1000 x 1000 screen is about a million pixels per view on screen in
  the viewer, against about 60 blocks of 128 x 128 x 64 = 67 million fused voxels) and blocks until they are done.
  The lazy fusion wins when blocks are revisited (they are cached, scrolling inside a block is free), when very many
  views are on screen (the viewer makes a full-screen pass per source, the fusion touches only the views of a block),
  and in what it shows: the real fusion code with every strategy and intensity correction, in data values rather
  than averaged display colours. Masks cost little in either: one byte read per pixel in the fusion, some overhead
  of the masked pixel types in the viewer.
- **The bounding box tool** (the agreed first creation tool) uses BigDataViewer's existing box dialog and adds an
  additive or a subtractive box to the selected views.
- **Later:** the same wrapping can preview which view wins in the fusion, masks included.
- **To follow the new fusion rule:** `ClosestViewSource` mirrors `blk.Distance`; when "deepest inside" replaces
  closest-pixel-wins (section 6) it has to mirror the new weight, or the preview shows seams the fusion no longer
  makes.

## 13. Intensity matching

**Read (how it works today,** `process/fusion/intensity`**):**

- Each view carries a grid of coefficients (`TileInfo`: the image size divided into `numCoeffs` cells, under the
  view's registration). Pairs of views are those whose world bounding boxes intersect
  (`IntensityCorrectionPipeline.overlappingPairs`).
- For a pair, `IntensityMatcher.match` renders both views into a common grid at a render scale, with
  nearest-neighbour sampling, and collects intensity pairs where a pixel lies in a coefficient cell of each view and
  both intensities are inside the per-view thresholds ("only where both are foreground", `IntensityThresholds`,
  `AutoThreshold`). A filter (RANSAC, histogram, median) turns them into matches; `IntensitySolver` solves for the
  coefficients; the fusion applies them (`TransformCoefficients`, `FastLinearIntensityMap`).
- Bleaching: views acquired earlier that overlap a region count as having bleached it (`scaleTileBounds`, the unit
  box of the earlier view).
- The preview (`IntensityPreview`, `IntensityCorrectionViewer`, `ClosestViewSource`) shows the corrected views as
  closest-pixel-wins would fuse them.

**The old intensity correction** (Stephan, 2026-11-16: "there is still an old intensity correction in there that I'd
like to remove entirely"). **Read:** its code is already gone. Commit `aebc17477` of 2026-11-04 ("replace the legacy
intensity adjustment with the coefficient pipeline", on master and on this branch) deleted
`process/fusion/intensityadjust` (`IntensityAdjuster`, `IntensityAdjustmentTools`). What is left of it:

- **Old names on the new code:** the `IntensityAdjustments` section of `SpimData2` (it now holds the coefficients),
  the plugins `Intensity_Adjustment` ("Adjust Intensities") and `RemoveIntensity_Adjustment` ("Remove Intensitiy
  Adjustments", with the typo, in `plugins.config`), `IntensityAdjustmentPopup`, the `adjustIntensities` option of the
  fusion and deconvolution dialogs.
- **A reader for the old XML form:** `XmlIoIntensityAdjustments` still reads one affine mapping per view
  (y = m x + t) from older XMLs and turns it into coefficients.

Settled: nothing to do. Stephan, 2026-11-16: "then it's all good, Lila merged already."

**Agreed** (Stephan, 2026-11-16: "yes, it should be included fully as you suggest too"), with the bleaching point
turned into an option:

- **Only valid pixels are matched.** A pair of samples is used only where both views are valid (shear footprint, box
  set, stored mask). Sampling is nearest-neighbour, so only the mask value of the sampled pixel counts. Today the
  padding of a sheared view would be sampled as data unless the thresholds happen to exclude it. A tissue mask also
  does what the foreground thresholds try to do, and both can be used together.
- **The coefficient grid lies over the raw stack, not the canvas.** `TileInfo` takes the footprint (the raw box with
  the integer shear in front of the registration, the helper of section 9) for the image size. Over the canvas most
  cells of a long scan would be empty, and the correction belongs to camera coordinates and planes anyway
  (illumination, bleaching). The fusion applies the coefficients through the same affine. The stored coefficients
  keep their format.
- **Pairs of views** come from the footprints with the exact test (section 9), not from bounding boxes.
- **Bleaching uses the footprint only by default; an option lets masks count too** (Stephan: "can we make this an
  option, default as you suggest?"). Default: a mask says which pixels to trust, the light still passed through the
  masked part of an earlier view, so the whole footprint of the earlier view bleaches. With the option on, only the
  valid region of the earlier view (footprint and mask) counts as having bleached. The option belongs to the
  intensity correction dialog and to the BigStitcher-Spark command, and is recorded with the parameters.
- **Thresholds** are estimated from valid pixels (the raw image below the shear, the mask applied).
- **Level selection** (`bestMipmapLevel`, `mipmapToRenderCoordinates`, `getPixelSize`) must cope with level
  transforms that carry a shear term (already on the audit list of section 7).
- **The preview follows the fusion and moves into the "BDV properties" window** (Stephan: "intensity preview should
  also be part of the BDV display window"): the new "deepest inside" rule and the valid regions, through the source
  wrapping of the display modes (section 12) instead of its own `ClosestViewSource`. **Read:** today the preview is
  switched on from the explorer's intensity menu (it then relies on BigDataViewer's blend mode: Sum, Avg, or Custom
  for the closest view), the standalone `IntensityCorrectionViewer` toggles it with the key C, and it has an "ignore
  threshold" setting (correct every voxel, or only those above the threshold stored with the coefficients).
- **Nothing changes** for views without shear and without masks.

## 14. The other fusion paths

**Read (the fusion code and who calls it,** in MVR, BigStitcher-Spark and BigStitcher; 2026-11-16**):**

| Path | Code | Kind | Used by |
|---|---|---|---|
| Affine fusion | `fusion/blk/BlkAffineFusion` | new, block-based | the fusion plugin, "display fused", the exports, BigStitcher-Spark's fusion |
| Thin-plate-spline fusion | `fusion/blk/BlkThinPlateSplineFusion`, `SplitImgLoaderThinPlateSplineFusion`, `blk/tps/*` (`MaskingFunction3D`, `BlendingFunction3D`, `DistanceFunction3D`), `DisplacementFieldN5Tools` | new, block-based | BigStitcher-Spark's fusion (the GUI fusion plugin does not reference it) |
| Old virtual fusion | `FusionTools.fuseVirtual`, `fusion/transformed/*` | old | `lazy/LazyAffineFusion`, detection on grouped views (`DifferenceOfGUI`), the automatic bounding box (`BoundingBoxMinFilterThreshold`), `QualityGUI`, the deconvolution input, `MultiResolutionTools`; BigStitcher-Spark `ViewUtil` and `SparkFusion` (imports); BigStitcher (phase correlation, `FlipAxes`, `SkewImages`, `DisplayOverlapTestPopup`) |
| Old non-rigid fusion | `fusion/transformed/nonrigid/NonRigidTools`, `lazy/LazyNonRigidFusion` | old, on top of the old virtual fusion | the fusion plugin's non-rigid option, `VisualizeNonRigid`, `BDVFlyThrough`, BigStitcher-Spark's `SparkNonRigidFusion` |
| Deconvolution input | `deconvolution/util/ProcessInputImages` | built on the old virtual fusion | the deconvolution plugin |

`FusionTools` is also a collection of helpers that everything uses (`minMax`, `createDownsampledBoundingBox`, the
blending defaults, `adjustBlending`); "removing the old virtual fusion" cannot mean deleting that class.

**Agreed (Stephan, 2026-11-16: "Thin-plate-spline fusion getting the same three changes as the affine fusion: yes"):**

- **Thin-plate-spline fusion gets the same three things as the affine fusion,** in its own weight functions: the valid
  region (the footprint test in raw coordinates, the stored mask looked up at the source position), "deepest inside"
  in place of its closest-pixel-wins (`DistanceFunction3D`), and the exact choice of views per block. It already
  computes the source position of every fused pixel, so each of these is a lookup at that position.
- **Everything else is the old virtual fusion or sits on it** and gets neither masks nor shear. Until its fate is
  decided (the last topic), these features refuse a sheared view or a view with a mask with a clear message: the
  non-rigid fusion, the deconvolution, detection on grouped views, the automatic bounding box, the quality estimate.
- **The last topic therefore starts from this table:** for each user of the old code, port it to the block-based
  code or drop it.

## 15. Removing the old virtual fusion and the old non-rigid fusion

**Agreed (Stephan, 2026-11-16):** "let's remove Old virtual fusion and Old non-rigid fusion all together. And let's
base deconvolution on the new, block-based fusion."

**Read (size and users):**

- **Code that goes:** `fusion/transformed` without `nonrigid` about 4,800 lines, `fusion/transformed/nonrigid` about
  3,300, `fusion/lazy` about 730, and the virtual-fusion parts of `FusionTools` (1,374 lines in all, mostly helpers
  that stay).
- **Users that really fuse with the old code and need a port to `BlkAffineFusion`:** detection on grouped views
  (`DifferenceOfGUI`, one `fuseVirtual` call), the automatic bounding box (`BoundingBoxMinFilterThreshold`, one
  call), one branch of `DisplayFusedImagesPopup`, and the deconvolution input (`ProcessInputImages`, 397 lines of a
  6,150-line package: `TransformView`, `TransformWeight`, `CombineWeightsRandomAccessibleInterval`; the rest of the
  deconvolution consumes plain images).
- **Users of three small helpers only** (`TransformVirtual.scaleBoundingBox`, `adjustAllTransforms`,
  `scaleTransform`): `FusionGUI`, `DeconvolutionGUI`, `QualityGUI`, `Image_Fusion`,
  `SplitImgLoaderThinPlateSplineFusion`, BigStitcher-Spark's `SparkFusion`. The helpers move to a class that stays.
- **Goes with the non-rigid fusion:** the non-rigid option of the fusion plugin and `NonRigidParametersGUI`,
  `VisualizeNonRigid`, the non-rigid part of `MultiResolutionTools` and `BDVFlyThrough`, `LazyNonRigidFusion`
  (`LazyAffineFusion` is then unused too), and BigStitcher-Spark's `SparkNonRigidFusion` (1,225 lines, built on
  `NonRigidTools`).
- **BigStitcher** references the old package in two files (the phase-correlation blending class and
  `DisplayOverlapTestPopup.openVirtuallyFused`, the renderer of its stitching); see section 16.4 for what that means
  for the order of the removal. (Corrected after the review; the notes first said four files.)
- **Tests:** `TestFusion` (3 tests) and `NonRigidExample` (1 test) touch this code; the deconvolution has example
  programs but no test of its results.

**Is it too big for the shear rewrite? (Claude's assessment, not yet confirmed):** not too big, but it is a different
kind of change, and it should come **first and separately**, not woven into the shear work:

- It saves work: every feature left on the old code would need a guard that refuses sheared or masked views, and the
  new hooks (footprint, masks, the new "wins" rule) are then written once, for the block-based code only.
- It must not change results for existing data, which is easiest to check on its own (the suite before and after,
  fused outputs compared).
- The riskiest part is the deconvolution input, because nothing tests deconvolution results today; a comparison of old
  and new input images and weights on the simulated dataset should be written before the old code is deleted.

**Agreed (Stephan, 2026-11-16):**

- **Removal first** ("Removal first, great!"): the old code goes, and the deconvolution moves to the block-based
  fusion, as a separate step before the shear and mask work.
- **The GUI gets the thin-plate-spline fusion and an interactive preview, after everything else** ("The GUI should
  get the thin-plate-spline fusion and an interactive preview that already exists. We can do this after everything").
  **Read:** the only interactive non-rigid preview Claude found is `VisualizeNonRigid` with
  `fiji/plugin/interactive/MultiResolutionTools`, which is built on the old non-rigid code and goes with it; no
  thin-plate-spline preview was found in MVR or BigStitcher-Spark on the current branches. Stephan: "it is one of
  the tests tobias wrote in MVR I believe, called playground or something". **Searched (2026-11-16), not found:**
  Tobias Pietzsch's "Playground" tests in MVR, on every branch of the local clone, are all for the intensity
  correction (`src/test/.../process/fusion/intensity`: `IntensityPlayground`, `IntensityVisualizationPlayground` and
  `ApplyCoefficientsPlayground` open BigDataViewer; `CoefficientsPlayground`, `GlobalAlignmentPlayground`,
  `BleachingOverlapPlayground`, `HistogramPlayground`). The thin-plate-spline classes under
  `src/test/.../process/fusion/tps` (`TpsDemo`, `TestTPSFusion`, `TestTPSDfieldFusion`, `TPSAssessQualityStepsize`,
  `TestBlkThinPlateSplineFusion`) are by Stephan Preibisch and John Bogovic and do not open BigDataViewer. Nothing
  in BigStitcher-Spark or elsewhere in the workspace; imglib2-algorithm's master on GitHub has the displacement-field
  code in its main sources but no test directory for it. **Settled (Stephan, 2026-11-16):** "There is
  TestTPSFusion ... but only shows the CellImg as ImageJ image. I guess that's it, no interactive preview yet." So
  the interactive preview does not exist and is written with the GUI work, after everything else.
- **`SparkNonRigidFusion` is dropped for now,** "unless there is a simple wrapper for the thin-plate-spline fusion
  that makes sense".

**Is there a simple wrapper? (Read, and Claude's answer: no, drop it):**

- The two take different inputs. `SparkNonRigidFusion` fuses an ordinary dataset from corresponding interest points
  (`-ip`), with a smooth deformation (moving least squares on a grid of affine models, `NonRigidTools`), and has its
  own output options. The thin-plate-spline fusion (`SparkFusion -fm THIN_PLATE_SPLINE`) "requires a split dataset
  with at least 2x2x2 split views": its landmarks come from the registrations of the split tiles
  (`SplitImgLoaderThinPlateSplineFusion`: split centres, midpoints, nails).
- The core is general: `BlkThinPlateSplineFusion.init` takes a set of landmarks per view (`tps/Landmarks`). A version
  "from correspondences" is therefore possible, but it is not a wrapper: the landmarks would have to be built from the
  correspondences (that logic lives in the old non-rigid package), and a thin-plate spline passes exactly through
  every landmark and its solve grows with the cube of their number, so thousands of noisy correspondences per view
  cannot be fed in as they are; they would have to be thinned or averaged first, which is a design of its own.
- So the non-rigid route is the split dataset with the thin-plate-spline fusion; "from correspondences" can be added
  later if non-rigid fusion without splitting is needed.

## 16. Review of these notes against the code (2026-11-16)

Nine independent reviewers read these notes against MVR, BigStitcher-Spark and BigStitcher, three per area (loader /
pyramids / canvas / conventions; detection / masks / fusion / viewer / intensity; removal / other repositories). They
were read-only and did not see each other's work. A finding below was reported by at least two of them unless marked
"(1)"; "(checked)" means Claude re-read the code or redid the calculation. **Where this section and sections 3 to 15
differ, this section holds.** Nothing here has been decided by Stephan yet; the decisions it raises are listed in
section 17.

### 16.1 What the review confirmed

The numbers and formulas (the level table and the z-join schedule of section 7, the response formula and losses, the
canvas sizes, the float32 steps, the seam examples); the description of the detection masks, of the fusion building
blocks, of the masked sources in BigDataViewer 10.6.12 and of the intensity matcher; that the writer can write
xy-only and late-z-join pyramids in N5, HDF5 and OME-Zarr; that a wrapping loader in the style of the split loader can
be built and that Spark tasks reload the XML (no loader is serialised); that a 30-entry interpolated blending lookup
with a range of half the view is strictly monotone; that the cell-minimum lookup fits the block transforms; the sizes
of the code to remove.

### 16.2 Wrong in the design, and the correction

1. **The shear footprint is a staircase, not the sheared box** (all three mask reviewers; checked). Two neighbouring
   canvas planes at the same X come from raw x positions a whole integer shear apart. Between two planes the
   interpolation reads both, so near a slanted face one plane is data and the other padding, while the analytic test
   on the raw box still passes. The band is up to `|n_level|` px wide per slanted face (14 px for View_A at level 0),
   also for nearest-neighbour sampling and for the intensity matcher. In detection the 3x3x3 rejection costs
   `|n_level| + 1` px per slanted face (that loss is physical: the deskewed z neighbour has no data there). So
   sections 5, 6 and 11 are wrong where they say the raw box plus the integer shear is exact and costs one pixel.
   Either `Masking` / `Blending` get a border of `|n_level|` on the sheared axis (analytic, conservative, about 0.7%
   of View_A's width per side), or the footprint is rendered into the 8-bit grid and goes through the cell-minimum
   path like a box set (exact).
2. **"Deepest inside" cannot treat weight 0 as "not valid"** (all three; `Blending.java` returns exactly 0 on the
   outermost pixel layer). A single tile would lose its first and last plane and its outer rows; a 2-plane stack would
   vanish. The combiner takes validity from the byte mask and uses the weight only to rank (a valid pixel with weight
   0 still wins if it is alone). `tps/BlendingFunction3D` has no handling of degenerate dimensions.
3. **The product rule bends seams in more cases than section 6 says** (two reviewers; checked). (a) Two side-by-side
   tiles registered a few planes apart in z: near the top and bottom faces the seam leaves mid-overlap by tens of
   pixels (205 px overlap, 3 planes offset: 61 px at the first plane, 34 at the third, 8 at the seventeenth); "the
   seam moves by a few pixels" holds in the interior only. Claude's check: the soft minimum is no better there (91,
   61, 5 px at the same planes); closest-pixel-wins does not have this at all. (b) Tiles of different size: the
   **smaller** tile wins most of the overlap (section 6 said the larger); a 201-plane scan continued by a
   2,001-plane scan with 20 planes overlap hands over 1.8 planes inside the short scan. The soft minimum, with
   absolute distances, fixes (b).
4. **The level transform needs one more term** (all three loader reviewers; checked):
   X0 = fx·XL + (n0·fz − fx·nL)·ZL + (fx − 1)/2 + n0·(fz − 1)/2, plus the per-level canvas offsets of a negative
   shear. The last term is 0 for xy-only levels and 7, 21, 49 full-resolution px for View_A at fz = 2, 4, 8. Safest is
   to define the level transform as the composition offset0 · shear(n0) · standard level transform · shear(nL)⁻¹ ·
   offsetL⁻¹.
5. **"Without the footprint nothing is wrong, only wasteful" is false** (two to three reviewers per site). The image
   box changes results in: the weak links of the two-round global optimisation
   (`MetaDataWeakLinkCreator`: corners of `OverlapDetection.getOverlapInterval`, checked; also Spark `Solver` and
   BigStitcher), the map-back model after registration (fitted to the corners of the image box), "move to regular
   grid" (spacing = (1 − overlap) x view size: 4,363 instead of 1,843 px for View_A at 10%), Spark's
   `--maxSpotsPerOverlap` quota, BigStitcher's phase correlation crop. The exact pair test also has no counterpart
   for `getOverlapInterval` (the intersection of two parallelepipeds is not a box): it has to be defined. Today's
   boxes are padded by 1 px per side, so tiles that only touch keep their pair today and would lose it.
6. **The viewer display modes cannot be built by wrapping sources** (all three). Only the standalone
   `IntensityCorrectionViewer` uses masked sources and the alpha-weighted projector. The explorer preview
   (`IntensityPreview`) deliberately swaps the image loader, zeroes losing voxels in the pixel data and keeps the plain
   sum as BigDataViewer's "Custom" blend mode (checked), because the explorer finds its sources only as
   `TransformedSource` around `AbstractSpimSource` (`BDVUtils`, `BDVTools`, `BDVPopup`, `LazyBDVPopup`, overlays, and
   hard casts in BigStitcher). What fits: subclasses of `bdv.SpimSource` / `VolatileSpimSource` that override the two
   masked getters, installed when the viewer is created. Further: BigDataViewer already has a user-facing blend mode
   Sum / Avg / Custom (key U) that the display mode must be reconciled with; the plain sum never applies a mask, so
   for a sheared view the footprint cannot be a toggle; the alpha-weighted projector averages across channels as well
   (two channels at half brightness), so "average" and "wins" need a projector that normalises within a fusion group
   and adds across groups; "wins" must be decided among the views shown and must follow registration changes (the
   existing geometry is cached and never invalidated); with stored masks a "wins" mask reads other views' mask data on
   the render thread. **BigStitcher builds its own viewer** (`BDVPopupStitching`, `LazyBDVPopupStitching`) with a
   maximum projector as its default, its own colour mode and a `saveXML` that does not call super; nothing added to
   MVR's `BDVPopup` reaches it.
7. **Intensity coefficients are applied to source blocks before the transform** (all three; `TransformCoefficients`
   is a per-axis scale over the opened level's size). There is no affine to put the shear in front of. A sheared view
   needs its own lookup (per-plane integer offset, the raw level's size), as the flat field does, at five sites
   (`BlkAffineFusion`, `BlkThinPlateSplineFusion`, `IntensityPreview`, `VisualizeIntensityCorrection`,
   `IntensityCorrection`). `TileInfo` needs two models (canvas to world for sampling, raw to world for the grid). The
   bleaching count is computed in three places that must agree (matcher, fusion, preview); the fusion rebuilds it from
   the stored coefficients, so the "masks count" option has to be stored per view next to `bleachFactor` (a format
   addition), and "masks count" needs per-voxel reads of other views' masks. The matcher allocates its buffers for the
   world bounding box of each coefficient cell, which for slanted cells of a long scan is about 18 GB per cell pair.
8. **The speed comparison of section 12 was wrong** (two reviewers; checked). "Display fused" uses blocks of
   256 x 256 x 1, so a 1000 x 1000 slice is about 16 blocks and one million voxels, the same order as the viewer. What
   remains true: fixed resolution, blocking, axis-aligned slices only.
9. **Facts stated as read that are wrong.**
   - The default pyramids of all three Shroff views end at (8,8,1) (`ProposeMipmaps` stops when the largest side is
     <= 256) and contain no level with a z factor. Wrapping them in place would lose nothing, and the Shroff data does
     not exercise the late z join. The proposed schedule needs its own stop rule. The proposal the dialog shows
     depends on the z voxel size of the input XML (with z = the stage step, BigDataViewer's own proposal for a long
     scan is the agreed schedule).
   - Section 7 "for View_A the first level is x only": no, a 2:1 ratio gives (2,2,1); the ratio sits exactly on the
     threshold (2.0), so metadata noise can flip it. (Corrected in place.)
   - `MultiResolutionFlatfieldCorrectionWrappedImgLoader` is a multi-resolution loader (not a viewer loader), and the
     explorer's flat-field action wraps whatever loader the dataset has: on a sheared dataset it would put today's
     wrapper on top, correcting in canvas coordinates.
   - `--intensityMaskBelowThreshold` and bleaching do not exist on BigStitcher-Spark's `shear-aniso_xy`, only on
     `origin/zarrv3-intensity-updates`; `SparkIntensityMatching` has its own pair loop and one fixed threshold.
   - BigStitcher references the old fusion package in two files, not four (section 16.4).
   - `TestFusion` has two tests and they test `BlkAffineFusion`; `NonRigidExample`'s test is disabled.
   - Section 13: the matcher uses one lower limit per pair (the higher of the two views'), its level selection already
     uses the whole level affine, and the explorer preview is toggled by the key I (there is no menu entry; "ignore
     threshold" exists only in the standalone viewer).
   - Section 5a: the ridge is 0.22 x the step for the code's k = 2^(1/4); 0.24 is the limit.
   - Section 6: `Masking` and `Distance` are half-open at one end (an integer-aligned view loses one pixel layer on
     one side per axis today); the thin-plate-spline path measures its distance in source pixel indices, not in fused
     coordinates.
   - Section 8: View_A's canvas is 58% empty. (Corrected in place.)
10. **Contradictions inside the notes.** Section 7 says both that changing the nominal shear makes points and masks
    invalid and that the re-round action converts them (and section 10 point 7 fixes a wrong sign with it). The skew
    limit is stated twice ("the coarsest finer level within the limit" and "the next finer level"). Where the shear is
    stored is stated two ways (on the view setup in section 3, in the loader in section 7). The valid-region hook on
    the loader is "Proposed" in section 5 and used as agreed later. The padding value is undecided although several
    arguments assume zeros. Section 8 still describes a split tile as "two analytic box masks ANDed", the order that
    section 9 replaced. Section 14 lets the features on the old code refuse sheared views, section 15 ports them
    without saying whether they then support them.

### 16.3 What the notes did not see

**The transform list.** At least six sites take the last entry to be the calibration and read its diagonal as the
scales: `RegularTranformHelpers` (checked), BigStitcher's `TileConfigurationHelpers` and `PreviewRegularGridPanel`,
Spark's `clear-registrations` (`--keep N`, `--index 0` = "usually the calibration"). Both splitters append "Image
Splitting" as the last entry and the thin-plate-spline fusion throws if it is not last. More resets than the three
creators: "identity transform", `Duplicate_Transformation`. Two of the three "calibration" creators never see a
sheared view (they run at dataset definition on plain loaders); the creator that matters is the resave. A mirror
applied in the pixel frame (BigStitcher's `FlipAxes`, Spark's `apply-transformation --mirror ... --applyFirst`) also
mirrors the leftover shear: an error of twice the leftover per plane (190 px over View_A's stack) that the
re-validation tool would not flag.

**The resave.** It writes one pyramid for all views (`N5ApiTools.mipMapInfoToDownsamplings`: "use it for all",
checked; one text field in the dialog, one `-ds` in Spark), while the schedule depends on each view's shear (View_A
joins z at 32, View_B at 16, View_C has none; with View_A's schedule View_B's coarse levels are fully sheared). It
carries sizes, voxel sizes, registrations and interest points over unchanged: a shear resave must set the size to the
canvas, set the z voxel size, rebuild the calibration, and convert or refuse existing interest points, registrations
and PSFs. There are several entry points and two writers (`Resave_N5Api`, `ResavePopup` incl. BigDataViewer's HDF5
writer, `Resave_HDF5`, the automatic resave of `FileListDatasetDefinition`, Spark's `SparkResaveN5`, which builds the
new loader itself). A second resave of a sheared dataset would write the canvas. The shear has to go into the action
history and its Spark recipe. Different shears per view have to be entered somehow.

**Splitting.** Both splitters (MVR `SplittingTools`, Spark `SplitDatasets`) wrap the top loader, so today they would
build split of shear. For shear of split the tile translation is not the interval minimum (it is x0 + n·z0, y0, z0
plus the canvas offsets), and interest points and split criteria must be assigned in raw coordinates. "Mostly data"
holds only for thin tiles: a 512 x 512 x 256 tile of View_A is 12.5% data, 50% needs at most 37 planes. And the
thin-plate-spline fusion requires the split loader on top, fuses the underlying loader's image (the raw sheared
stack, the ghosting case of section 2) and builds landmarks in underlying pixels: it does not work with shear of
split as described. It is the only non-rigid route after the removal, and VIPS-LICONN is multi-tile. `isSplitDataset`
has the same top-loader test.

**The wrapping loader.** Code that branches on the loader's class needs to see through the wrapper: cloud fetcher
threads and prefetch (`GenericLoadParseQueryXML`, `URITools`), `XMLSaveAs`, `MissingViewsPopup`, `Switch_Attributes`,
`SpimData2Tools` (a hard cast), the default format of the intensity coefficients. `BlockSupplier.of` accelerates only
a fixed set of image and view types and otherwise falls back to per-pixel access; Spark's prefetch expects a cell
image. A lazily cached cell image whose cells are block copies of the base satisfies the block code, the prefetch and
BigDataViewer's cache hints at once (one reviewer's suggestion, the others only named the problem).

**Where the footprint can be asked for.** Many planning functions receive view setups, sizes and registrations but no
loader: `SimpleBoundingBoxOverlap`, `ParallelepipedOverlap.corners`, `filterForOverlappingInterestPoints`,
`BoundingBoxMaximal`, `blk/Overlap`, `LazyFusionTools`, `Bleaching.of`, and their callers in Spark and BigStitcher. A
hook on the loader is unreachable there, and a loader cannot see masks assigned in an XML section that is read after
it. So the shear (nominal value, raw size) has to be readable from the view setup, and stored masks and box sets
belong to the dataset, with the loader chain contributing the footprint and the coordinate mapping.

**Detection.** More code reads pixels than the notes list: the noise-floor threshold (16 random cells of the whole
image, unmasked blur; on a canvas most cells are padding and the floor is NaN, and a nearest-pixel fill of the
padding defeats its only guard), the intensity range in the region path and in the previews, the interpolated
intensity attribute of a point, the localization (it may move a peak up to 10 times without testing the mask again),
the on-the-fly halving (a centred 3-tap kernel, so the mask has to be ANDed over the same taps), Spark's
`--medianFilter`. With a mask the CUDA Gauss is silently not used. "Identical to a detection without a mask" needs the
mask to count as valid beyond the image (the image is mirror-extended, the code's mask convention is zero), a
criterion over the halos of all finer octaves in the scale space, and a given intensity range. No test and no caller
uses the mask path of either detection today. `InterestPointParameters.regions` is typed as `OverlappingRegions`
(partner views), not a general region list, and an overlap region of a sheared view is a box that is mostly empty, so
slabs and overlap-only detection have to be combined. Embedding patches (`PatchExtractor`) call a sample "outside"
only beyond the image box: padding and masked pixels would enter as data.

**Fusion.** The content-based types are missing from the table of section 5 and blur an unmasked image (refuse them
with masks or give them the normalised blur). "Average with blending" is the default fusion type of the dialog, of
"display fused" and of Spark, so "not offered for views with a mask" hits every masked dataset by default. The
combiners test the mask byte `== 1`, and 255 is −1 as a Java byte: one convention is needed (map to 1 before
combining). `adjustBlending` derives the range from a rigid-times-scaling reading of the transform and would be wrong
if handed the raw box with the integer shear. The mask must be border-extended like the image.

**Masks.** Every place that rebuilds a `SpimData2` by hand would drop a new section silently: `SplittingTools`,
`Switch_Attributes`, `SpimData2Tools`, Spark's `Filter_Views`, `SplitDatasets` and `DefineDataset`, BigStitcher's
`SelectIlluminationPopup` (the split already drops the intensity coefficients this way); after a filter or a split,
detection and fusion would run unmasked without an error. Not defined: masks on split views (which ids, who crops),
the life cycle of `masks.zarr` (ids to groups, replacing, deleting, concurrent Spark writes, an XML saved elsewhere, an
XML that lists a mask whose data is gone, older versions that drop the section on save), a marker that makes
"conforming" checkable without reading the mask, the Zarr version and dimensionality (MVR reads and writes no 2D
OME-Zarr today), a min-downsampling operator (imglib2-algorithm has averaging only), what "the image's pyramid
factors" means for one mask shared by views with different pyramids, the coordinate system of box sets on sheared
views (raw coordinates, as for stored masks), box sets at coarser levels, points already stored in a region that is
masked later, the mask in the label string. The display settings have runs of setups only, no timepoints; two run
lists are a cross product and cannot express one mask per view of a time series.

**BigStitcher-Spark does not simply inherit.** Its affine fusion has its own planning (`OverlappingViews`,
`OverlappingBlocks` / `ViewUtil` with its own level choice from the whole level transform, which can disagree with
MVR's choice from the factors once levels carry a shear term), its own coverage masks (`fusion --masks`, painting the
image box; the name collides with the new feature), its own detection driver (a private copy of
`openAndDownsample`, its own block grid and quota, null masks), its own splitter, its own resave, its own intensity
pair loop, its own screenshot framing and display range. Matching and the solver inherit only if the exact test sits
inside `SimpleBoundingBoxOverlap.overlaps()` (Spark never calls the fast path). `split-images`, `filter-views`,
`clear-registrations`, `apply-transformation` and `stitching` are affected and were not mentioned.

**BigStitcher.** Beyond building against MVR 11: its stitching scales a shift found on a downsampled level by the
factors only (it ignores a level's shear term), its regular-grid and tile-configuration actions assume the last
transform is the calibration, its phase correlation crops the image-box overlap, and it has its own viewer, colour
mode and save.

### 16.4 The removal step is larger than section 15 says

- **BigStitcher-Spark's `stitching` would break at run time.** It runs BigStitcher's phase correlation from the
  released BigStitcher 3.1.0 jar; every phase correlation uses MVR's `transformed.weights.BlendingRealRandomAccessible`
  and pairs with different non-translation parts are rendered by `DisplayOverlapTestPopup.openVirtuallyFused` with the
  old fusion classes. Spark still compiles, and no test runs the command. The order has to be: a public replacement
  in MVR, BigStitcher ported and released, Spark's BigStitcher version bumped; or those classes stay until then.
- **BigStitcher** has two real users of the old package (the phase-correlation blending class and
  `openVirtuallyFused`, which is the renderer of the stitching, not a debug popup), registers `VisualizeNonRigid`, and
  its skew action is `SkewImages`, `SkewImagesCommand`, `SkewImagesPopup` and a menu entry.
- **The deconvolution** depends on the old package in more places (`FusedNonZeroRandomAccess` /
  `FusedNonZeroRandomAccessibleInterval`, used by the default initialisation `PsiInitBlurredFused`;
  `NormalizingRandomAccessibleInterval`; the non-rigid parameters in `DeconvolutionGUI`). It needs per view an image
  that is at least 1 inside and exactly 0 outside, two blending weights (one with a negative border), their sum
  across a group, the three caching choices of its dialog and the downsampled models for the PSFs. `BlkAffineFusion`
  offers none of this as it is: `init` returns one fused image, its blending is fixed, its building blocks are
  package-private and there is no sum combiner. Results cannot be bit-identical (a 1001-entry against a 30-entry
  blending lookup); the comparison has to allow a tolerance.
- **The quality estimate really fuses with the old code** (`FRCTools.fuseRAIs`, called by `Image_Quality`); it fuses
  computed images, which `BlkAffineFusion.init` cannot take.
- **One public per-view interface in `fusion/blk`** (a transformed image with outside value and minimum, a weight, a
  mask, for any image plus affine) would serve the deconvolution, the quality estimate, BigStitcher's stitching
  renderer and the viewer display modes. It is the natural first piece of the removal.
- **No port needed:** "display fused" (its old call is commented out). Detection on grouped views is only the
  interactive preview (`getGroupedImagePlusForInteractive`); detection itself never fuses a group.
- **Classes that must stay or move:** `LazyFusionTools` (used by the block-based fusion itself; only
  `LazyAffineFusion`, already unused, and `LazyNonRigidFusion` go), `NumericAffineTransform3D` (the explorer's
  fly-through smooths its camera path with it), the `TransformVirtual` helpers, `MultiResolutionTools`' volatile
  helpers (used by `InteractiveAnisotropy`).
- **Attachments of the non-rigid fusion not listed:** the action history (the `nonrigid-fusion` recipe and its gate in
  `ActionToSparkCli`, the recording in `Image_Fusion`, keys in `ExportN5Api`), the dialog listeners, the explorer
  menu entries in MVR and BigStitcher, Spark's command registry, install scripts, README and command-list test.
- **Tests.** No enabled test runs any code that is removed or ported, so the suite cannot show that results are
  unchanged; every port needs its own comparison. Six example classes in MVR's test tree stop compiling, and Spark
  builds against MVR's tests jar.

## 17. Open points

### Decisions raised by the review (section 16): all decided on 2026-11-16

D2, D5, D7, D9 and D10 were discussed one by one and are written out under "Decided after the review" below (D10
differently from the recommendation in the table). For the others Stephan accepted the recommendations in the table
as they stand: "i think the rest is good to go" (D1, D3, D4, D6, D8, D11, D12, D13, D14, D15).

| # | Question | Recommendation |
|---|---|---|
| D1 | The shear footprint is a staircase (16.2.1): a border of `|n_level|` px on the sheared axis, or the footprint rendered into the 8-bit grid and sent through the cell-minimum path? | The border: analytic, about 0.7% of View_A's width per side. |
| D2 | The leftover shear in the transform list: a "shear" entry of its own (agreed in section 10) or folded into the "calibration" entry, i.e. one entry whose matrix is calibration x leftover shear (for View_A rows `1 0 −0.48 0`, `0 2 0 0`, `0 0 8.883 0`; the diagonal stays the scaling)? | Fold it in. At least six sites in three repositories take the last entry as the calibration and read its diagonal as the scales; with the leftover folded in they keep working and nothing can drop it. |
| D3 | Where the shear is stored: on the view setup (readable wherever sizes and registrations are) or only in the loader? | On the view setup (nominal shear and raw size); the loader takes it from there. |
| D4 | The pyramid schedule when views differ in shear: one per setup, or one common schedule with the latest z join of all views? | The common schedule at first (valid for every view; a less sheared view keeps a few more planes and detection skips its coarse levels by the skew limit). |
| D5 | Splitting a sheared dataset, and with it the thin-plate-spline fusion (16.3): design it now or refuse it at first? | Refuse splitting of sheared datasets in the first version; design "split and thin-plate-spline on sheared data" as its own step. |
| D6 | "Average with blending" is the default fusion type, and it is not offered for views with a mask: what happens? | The dialog and Spark fall back to plain average for such views with a message; an explicit request for blending is an error. |
| D7 | "Deepest inside" bends seams near the top and bottom faces of every registered mosaic and favours the smaller of two unequal tiles (16.2.3); closest-pixel-wins has neither problem, but fails for sheared tiles. Still replace closest-pixel-wins? | Do not replace it. Keep closest-pixel-wins as it is and add "deepest inside" as a second rule for sheared tiles. This reverses the agreement of section 6. |
| D8 | The viewer display modes need source subclasses, a projector that averages within a fusion group, and BigStitcher has its own viewer (16.2.6): scope of the first version? | MVR's explorer first, reconciled with BigDataViewer's own Sum / Avg / Custom switch, "wins" modes on analytic validity only; BigStitcher when it is ported to MVR 11. |
| D9 | The padding value of the canvas: zeros, or the nearest valid pixel of the row (proposed in section 5)? | Zeros. The masks do the work; a filled padding defeats the noise floor's guard and shows as streaks in the default sum display. |
| D10 | A shear resave of a dataset that already has interest points, registrations or PSFs: convert them or refuse? | Refuse at first, with a message; conversion of points is exact and can follow. |
| D11 | Flat field on sheared data: a shear-aware lookup on top (agreed in section 3) or the flat-field wrapper below the shear, made a viewer loader? | Below the shear: it then sees raw camera pixels at every level and needs no shear-aware lookup. |
| D12 | After the ports of section 15, do the grouped preview, the automatic bounding box, the quality estimate and the deconvolution support sheared and masked views, or refuse them at first? | Those that only fuse get it through the shared per-view interface; the quality estimate (FRC on the opened view) and the PSFs refuse at first. |
| D13 | The removal against BigStitcher-Spark's `stitching` (16.4): keep the few old classes BigStitcher uses until BigStitcher is ported and released, or port and release first? | Keep them until then. |
| D14 | BigStitcher-Spark's fusion already has `--masks` (coverage masks from the image box): rename it? | Yes, and make it use the footprint and the views' masks. |
| D15 | The exact pair test drops tiles that only touch (today's boxes are padded by 1 px per side): keep the padding? | Yes, keep 1 px. |

Smaller points that need a rule when the work is done, not a decision now: what `getOverlapInterval` returns for two
footprints; mirrors on sheared views (never in the pixel frame); what an old action history with a non-rigid fusion
renders after the removal; mask assignments as per-view entries; how different shears per view are entered in the
resave; the stop rule of the proposed pyramid schedule; which contradictions of 16.2.10 to resolve which way
(re-round converts points and never touches masks; the skew limit takes the coarsest finer level within the limit).

### Decided after the review

- **Accepted as recommended in the table above:** D1 (the shear footprint gets a border of `|n_level|` px on the
  sheared axis), D3 (the nominal shear and the raw size are stored on the view setup, the loader takes them from
  there), D4 (one common pyramid schedule with the latest z join of all views, at first), D6 (for views with a mask
  the dialog and Spark fall back from "average with blending" to plain average with a message; an explicit request
  for blending is an error), D8 (the viewer display modes in MVR's explorer first, reconciled with BigDataViewer's
  Sum / Avg / Custom switch, "wins" modes on analytic validity only; BigStitcher when it is ported to MVR 11), D11
  (the flat-field wrapper sits below the shear and becomes a viewer loader; this replaces the shear-aware lookup of
  section 3), D12 (ported features that only fuse support sheared and masked views through the shared per-view
  interface; the quality estimate and the PSFs refuse them at first), D13 (the few old classes BigStitcher uses stay
  in MVR until BigStitcher is ported and released), D14 (BigStitcher-Spark's existing `--masks` is renamed and uses
  the footprint and the views' masks), D15 (the exact pair test keeps 1 px of padding).

- **D2: the leftover shear is folded into the "calibration" entry** (Stephan, 2026-11-16: "yeah, D2 is fine"). One
  entry, still named "calibration", whose matrix is calibration x leftover shear, with the canvas offset of a
  negative shear in its translation column. Its diagonal stays the scaling. This replaces point 4 of section 10 (a
  "shear" entry of its own). "Reset to calibration" and the resave build it through one shared helper; the
  re-validation tool adjusts this entry; code that multiplies a shift by the diagonal only (e.g. "move to regular
  grid") should apply the whole matrix for sheared views.
- **D5: no splitting of sheared views for now** (Stephan, 2026-11-16: "later is fine"). "Split Views" and
  BigStitcher-Spark's `split-images` refuse a sheared dataset with a clear message, and with them the
  thin-plate-spline fusion is not available for sheared data in the first version (it only works on split datasets).
  Splitting sheared data, and the thin-plate-spline fusion on it, get a design of their own later: how a split
  sheared dataset presents itself (the tile offset x0 + n x z0, points assigned in raw coordinates, thin tiles), and
  which image the thin-plate-spline fusion reads (a whole-view canvas of the underlying view, with landmarks in that
  frame). Unsheared datasets are not affected.
- **D7: closest-pixel-wins stays, "deepest inside" is added as a second rule** (Stephan, 2026-11-16: "D7 sounds
  good, we just need to make sure it's clear that it is different for sheared views (which could be combined with
  non-sheared views in one dataset, e.g. shroff)"). This reverses "replaces" in section 6: nothing changes for
  existing fusions, and `ClosestViewSource` keeps mirroring `blk.Distance`. How the difference is made clear
  (Claude's proposal, confirmed by Stephan: "ok!"):
  - **One rule per fusion run.** The two rules rank by different quantities (distance to the centre, depth inside
    the view), which cannot be compared, so all views of a run use the same rule. A run that mixes sheared and
    unsheared views is fused with "deepest inside".
  - **Both rules take validity from the footprint and the masks;** they differ only in how valid pixels are ranked.
  - **Names:** the dialog keeps "Pixel Closest To Its Tile Center Wins" (macros record this text) and gets a second
    entry that says what it is for, e.g. "Pixel Deepest Inside Its View Wins (sheared views)"; BigStitcher-Spark keeps
    `CLOSEST_PIXEL_WINS` and gets a second constant.
  - **When sheared views are selected:** the dialog preselects "deepest inside"; choosing closest-pixel-wins is
    allowed but logs a warning that tiles continued along the scan will hand over at their first or last planes
    (section 6). BigStitcher-Spark logs the same warning.
  - **The viewer** offers both as display modes.
  - For the three Shroff views, which look at the same volume, neither "wins" rule is meaningful (section 6).
- **D9: the padding of the canvas is zeros** (Stephan, 2026-11-16: "agreed"). Claude's earlier proposal to fill it
  with the nearest valid pixel of each row (section 5) is withdrawn. Every step uses the valid region, so the padding
  should never be read as data; where code forgets the mask, zeros fail visibly and are excluded by the existing
  guards (the noise floor drops the sampled minimum, the intensity thresholds exclude them, the viewer's sum adds
  nothing), while a filled padding would pass as data and show as streaks. An all-zero block needs no read of the
  raw data.
- **D10: a shear resave keeps what stays valid and drops the rest only with an explicit yes** (Stephan, 2026-11-16:
  "that sounds good. usually shearing is the first thing to do anyway, we shouldn't plan too much for weird cases").
  It replaces Claude's "refuse". Transforms: the list is kept and only the calibration entry is rebuilt; translations
  (tile positions from metadata) stay correct; anything else in the list gets a warning that it was made for the
  unsheared geometry. Interest points with their correspondences and embeddings, PSFs, bounding boxes and stitching
  results are not carried over: the GUI says what is dropped and asks, BigStitcher-Spark needs an explicit flag; the
  input dataset is untouched. Intensity coefficients, display settings and the history are kept. No conversion of
  interest points for now, and no further handling of unusual cases: the shear resave is normally the first step
  after the dataset is defined.

- **Phase-correlation stitching and sheared volumes** (Stephan, 2026-11-16): "I forgot about stitching with phase
  correlation all together. It won't work well with sheared volumes, at least phase correlation doesn't. But we need
  to update the cross correlation part to only look at the image content. That is a change for BigStitcher." So:
  the phase correlation itself is not expected to work well on sheared volumes (they are aligned with interest
  points, section 8), and BigStitcher's cross correlation of a candidate shift is changed to use only image content,
  i.e. pixels inside the valid region of both images (footprint and masks). **Read:** that cross correlation is
  `PhaseCorrelationPeak2.calculateCrossCorr` (it crops the overlap of the two image intervals, requires
  `minOverlapPx` pixels and calls `PhaseCorrelation2Util.getCorrelation`), run for all peaks by
  `PhaseCorrelation2Util.calculateCrossCorrParallel`; today it has no weights or masks. This is a BigStitcher change
  and joins the BigStitcher work of sections 8 and 16.4.

### Open from the discussion

- **VIPS-LICONN geometry:** Stephan, 2026-11-16: its plane spacing relative to the pixel size is not known, "but
  similar to shroff's design". Claude's reading: the skew at level 0 is then small as for the Shroff views (about
  3°), so the case "no level within the limit" (section 7) is not expected, and the layer analysis of section 6,
  derived with View_A's geometry, is a fair guess. Still unknown: are the layers stacked straight up or offset along
  the scan; is the lasered surface of a layer worse than the rest of it? Stephan: "I don't have them now".
- **Deferred (agreed):** blending towards an arbitrary mask edge (distance transform), section 5; the
  thin-plate-spline fusion in the GUI with an interactive preview, after everything else (section 15).

### Order of work (agreed, with the review's additions)

1. Removal of the old virtual fusion and the old non-rigid fusion, with the deconvolution on the block-based fusion.
   The review adds: a public per-view interface in `fusion/blk` first, a comparison test for every port, and the
   dependency of BigStitcher-Spark's `stitching` on BigStitcher (section 16.4).
2. Shearing and masks on the cleaned-up code.
3. After everything: the thin-plate-spline fusion in the GUI with an interactive preview.
