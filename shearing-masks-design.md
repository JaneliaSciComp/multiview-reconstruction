# Sheared Volumes and Masks — Design

Consolidated design, agreed between Stephan Preibisch and Claude on 2026-11-16 and reviewed against the code of
multiview-reconstruction (MVR), BigStitcher-Spark and BigStitcher by nine independent reviewers on the same day.
**Nothing is implemented yet.**

This file states the design as it stands. The discussion that led to it, with every quote, alternative and the
review's findings, is kept in `shearing-masks.md`.

**How to read it.** A statement is agreed with Stephan (in the discussion, or as one of the decisions D1 to D15 taken
after the review) unless it carries one of these marks:

- **(proposed)**: a rule this document states to close a gap that the review found or that the discussion left as a
  proposal. It is Claude's resolution and has not been confirmed.
- **to define**: a detail left to the implementation.
- **open**: a fact that is still missing.

The nine reviewers read the discussion notes before the decisions were taken; this consolidated file was then
validated once more by one agent against the notes and the code, and corrected.

## 1. Scope

**Goal.** Load stage-scanned (sheared) stacks directly, without a deskew-and-resample step before import, and support
per-view masks in detection, fusion, intensity matching and display. Masks are a general feature; their typical use
is with normal, unsheared stacks.

**Validation targets.**

- **Shroff** asymmetric diSPIM: three views of one volume, two of them sheared (section 3.3). With the default
  pyramid its levels stop at (8,8,1), so it does not exercise the late z join, the extra term of the level transform
  or the coarse levels of a common schedule (section 6); those need synthetic data or a long scan.
- **VIPS-LICONN:** multi-tile, several layers in z; similar to the Shroff design. Its details are **open** (section
  15).

**Out of scope.** `../shroff-shearing` is a separate project, read only for context. pcmatch is not changed: it reads
the containers directly and would see raw sheared stacks, so sheared datasets get their embeddings from MVR or
BigStitcher-Spark.

**Order of work.**

1. Remove the old virtual fusion and the old non-rigid fusion, and move the deconvolution to the block-based fusion
   (section 13).
2. Shearing and masks on the cleaned-up code (sections 3 to 12).
3. After everything: the thin-plate-spline fusion in the GUI, with an interactive preview that has to be written.

**Working principle.** Stephan, on a resave of a dataset that already has content: "usually shearing is the first
thing to do anyway, we shouldn't plan too much for weird cases"; on other extras: "let's only do that if we actually
ever need to". So an unusual case gets the simplest safe behaviour (refuse with a message, or drop with an explicit
yes) and is done properly only when it is needed.

## 2. Terms

| Term | Meaning |
|---|---|
| Raw stack | The stored image of a view: W x H x D pixels, plane index z. |
| Shear | `sx`, `sy`: how far each plane is shifted against the previous one, in raw pixels of that axis per plane. |
| Nominal shear | The shear the dataset is defined with. A refined registration never changes it; only the explicit re-round action does (section 5.4). |
| Integer shear | The shear rounded to whole pixels, per pyramid level: `n` (level 0: `n0`). |
| Leftover | Shear minus integer shear. At level 0 it is below half a pixel per plane at definition and lives in the calibration entry; a coarser level has its own leftover (below half a level pixel per plane), carried by its level transform. |
| Canvas | The image the wrapping loader serves: the raw stack with every plane shifted by its whole number of pixels, padded with zeros to a box. Its size is the view's image size. |
| Footprint | The part of the canvas that holds data: the raw box, placed in the canvas by the integer shear (a staircase on the pixel grid, a parallelepiped as a volume). It is the view's extent for planning. |
| Valid region | Where a view's pixels may be used: the footprint, shrunk at the slanted faces so that interpolation never reads padding (section 7.1), AND the view's mask. |
| Skew | The angle by which a level's canvas grid is tilted against the true camera frame, caused by the leftover. |

## 3. Geometry and conventions

### 3.1 Why a shear is not just another affine

Trilinear interpolation of the raw stack interpolates between planes along the stage direction, not along the optical
axis. With 13.5 px between consecutive planes, structures between planes come out as ghost pairs, and a bead does not
overlap itself from plane to plane, so detection on raw sheared pixels fails. The interpolation has to happen in the
deskewed (camera) frame.

### 3.2 The approach

The shear is split in two:

- **The integer part is applied by the image loader** as pure re-indexing: plane z is shifted by `n x z` whole pixels.
  The pixel values are the raw ones; nothing is interpolated.
- **The leftover goes into the view's transforms**, so fusion interpolates once, with the existing code, on a grid
  that is axis-aligned to within half a pixel per plane.

Refining the shear later only changes the leftover; the pixel grid, the stored interest points and the pyramid stay
valid.

### 3.3 Example data (Shroff)

| View | Raw size | Pixel (µm) | Stage step | Shear along x | Plane spacing | Orientation |
|---|---|---|---|---|---|---|
| A | 2048 x 1024 x 201 | 0.0618 x 0.1236 | 1 µm | 13.52 px / plane | 0.549 µm | rotation about y +33.3° |
| B | 1408 x 704 x 201 | 0.0881 x 0.1762 | 1 µm | 6.23 px / plane | 0.836 µm | z flip, rotation about y −56.7° |
| C | 1024 x 2048 x 121 | 0.1068947 x 0.05344735 | 0.5 µm | none | 0.5 µm | — |

Shear = stage step x sin θ / pixel size, plane spacing = stage step x cos θ, θ = angle between scan direction and
optical axis (56.7° for A, 33.3° for B). All three views also have unequal pixel sizes in x and y; the conventions of
`claude.md` ("Unequal Pixel Sizes in X and Y") apply unchanged, because the canvas has the raw pixel sizes.

### 3.4 Conventions

1. **Definition and sign.** The shear is defined in the raw stack's own index space: raw pixel (x, y, z) belongs at
   X = x + sx·z, Y = y + sy·z. This is the convention of hot-knife's `--shearX` / `--shearY`. In the raw stack a
   structure that stands still moves by −s pixels from one plane to the next. Shear along x, along y, or both at once
   is supported.
2. **Rounding** is half away from zero, so a mirrored stack gets the mirrored integer shear.
3. **The integer shears are fixed.** Every level's integer shear is rounded from the nominal shear (section 6). A
   refined shear never changes them. Only the re-round action of the re-validation tool (section 5.4) does, by
   changing the stored nominal shear, as an explicit action.
4. **Origin.** Raw pixel (0, 0, 0) stays where the view's registration puts it, for either sign. With a negative
   shear the canvas is shifted so that it starts at 0 (plane 0 then sits at `|n| x (D − 1)`); that offset is taken out
   again in the transforms.
5. **The leftover is folded into the "calibration" entry** of the view's transform list. One entry, still named
   "calibration", whose matrix is calibration x leftover shear, with the canvas offset in its translation column. For
   View_A:

   ```
   1   0   -0.48   0
   0   2    0      0
   0   0    8.883  0
   ```

   The diagonal stays the scaling, so code that takes the last list entry as the calibration and reads its diagonal
   keeps working, and whatever keeps the calibration keeps the shear. "Reset to calibration" and the resave build the
   entry through one shared helper. Code that multiplies a shift by the diagonal only ("move to regular grid" in MVR,
   the tile-configuration and regular-grid actions in BigStitcher) applies the whole matrix for sheared views.
   Actions that remove or replace the calibration remove or replace the leftover with it: "identity transform",
   "remove oldest transformation", and "duplicate transformations" from a view with another shear. **(proposed)**
   They warn for a sheared view.
6. **Voxel size in z** is the plane spacing along the optical axis (stage step x cos θ), not the stage step.
7. **Flips and mirrors stay in the registrations.** The loader never reorders or mirrors planes. Planes stored in
   reverse order mean the opposite sign of the shear. **(proposed)** A mirror is never applied in the pixel frame of a
   sheared view, because it would mirror the leftover as well (an error of twice the leftover per plane); the tools
   that do so today (BigStitcher's `FlipAxes`, BigStitcher-Spark's `apply-transformation --mirror ... --applyFirst`)
   are adapted or refuse sheared views.
8. **Where the shear is stored.** The nominal shear and the raw size are stored on the view setup, where all planning
   code can read them; the loader takes them from there.

## 4. The wrapping image loader

**What it is.** A loader in the style of `SplitViewerImgLoader` that wraps an existing loader and serves the canvas of
every pyramid level, lazily.

**Origin of the idea.** The split into an integer re-indexing and a real remainder is the integer affine
decomposition prototyped in hot-knife (`LongAffineTransform`, `LongAffineRandomAccessible`). **(proposed)** For a shear along the
image axes the re-indexing is trivial and is written in MVR; the prototype is not copied. hot-knife's per-plane
transformed stack (`ViewISPIMStack`) remains the tool if a shear is ever not linear in z.

**Base loaders.** The wrapper only sits on a base that is both a `ViewerImgLoader` and a `MultiResolutionImgLoader`:
N5, OME-Zarr or HDF5, which is what the shear resave writes. Every dataset becomes sheared through that resave
(section 5), also one that is already chunked. All importers in MVR are plain loaders.

**What it serves.**

- Per level, the raw level re-indexed with that level's integer shear. The padding is **zeros**. An all-zero block
  needs no read of the raw data.
- The canvas of a raw stack W x H x D is `W + |nx| x (D − 1)` wide and `H + |ny| x (D − 1)` high. View_A: 4,848
  instead of 2,048 px wide, 42% of it data. A 10,000-plane scan with the same shear: about 142,000 px wide, 1.4% data.
- The view's size in the XML is the canvas of level 0. Each level's canvas has its own size; it is not the level-0
  size divided by the factors.
- A level transform per level (section 6.2).

**Block access.** The block-based code and BigStitcher-Spark's prefetch only work fast on cell images and a fixed set
of views; a generic re-indexed view would fall back to per-pixel access. Recommended implementation, **to define**:
the loader returns a lazily cached cell image whose cells are block copies of the base with a per-plane offset. That
satisfies the block code, the prefetch and BigDataViewer's cache hints at once.

**Seeing through the wrapper.** Code that branches on the loader's class needs an "unwrap to base" accessor, as the
split loader has: cloud fetcher threads and prefetch (`GenericLoadParseQueryXML`, `URITools`), `XMLSaveAs`,
`MissingViewsPopup`, `Switch_Attributes`, `SpimData2Tools`, the default format of the intensity coefficients.

**Flat-field correction** sits below the shear: the flat-field wrapper wraps the base and is made a viewer loader, so
it sees raw camera pixels at every level and needs no shear-aware lookup. **(proposed)** The explorer's flat-field
action inserts it there for a sheared dataset. A correction set up before the resave is baked in by it.

**Splitting.** Sheared views cannot be split for now: "Split Views" and BigStitcher-Spark's `split-images` refuse a
sheared dataset with a clear message. With it, the thin-plate-spline fusion is not available for sheared data in the
first version (it only works on split datasets). Both get a design of their own later (section 14).

## 5. The way in: the resave

### 5.1 The resave takes the shear

**Superseded on 2026-11-19 (section 16.11): the shear is specified by "Specify Shear", as the calibration is, and no
longer by the resave. What follows is the design as it was built first.**

The resave is the only way to make a dataset sheared. There is no separate "define shear" action, and BigStitcher's
"(De-)Skew Images" action is removed (`SkewImages`, `SkewImagesCommand`, `SkewImagesPopup` and its menu entry).
Datasets made with the old skew action still open, since their shear is an ordinary transform; no migration is
offered.

- **Input:** the shear in pixels per plane for x and y, or stage step, angle and pixel size, from which the dialog
  computes the shear and the plane spacing. BigStitcher-Spark's `resave` gets the same as options.
- **Output:** the raw data with the pyramid of section 6, and a new XML with the wrapping loader, the view size set to
  the canvas, the z voxel size set to the plane spacing, the nominal shear and raw size on the view setup, and the
  calibration entry rebuilt with the leftover.
- **The shear is recorded** in the action history and in its BigStitcher-Spark recipe.
- **(proposed) All entry points** get this: `Resave_N5Api`, the explorer's resave (including BigDataViewer's HDF5
  writer), `Resave_HDF5`, the automatic resave after dataset definition, and BigStitcher-Spark's `SparkResaveN5`,
  which builds the new loader itself.
- **(proposed) A second resave of a sheared dataset** writes the raw data and keeps the wrapper; it never writes the
  canvas.
- **To define:** how different shears per view are entered in one dialog or command line.

### 5.2 What happens to existing content

The shear resave is normally the first step after the dataset is defined. For a dataset that already has more:

| Content | Handling |
|---|---|
| Transform list | Kept; only the calibration entry is rebuilt. Translations (tile positions) stay correct. Anything else gets a warning that it was made for the unsheared geometry. |
| Interest points with correspondences and embeddings, PSFs, bounding boxes, stitching results | Not carried over. The GUI says what is dropped and asks; BigStitcher-Spark needs an explicit flag. |
| Intensity coefficients, display settings, action history | Kept. |

The input dataset is untouched. Interest points are not converted for now.

### 5.3 Wrapping in place (not built)

A dataset that already sits on N5, Zarr or HDF5 could be wrapped without rewriting: level 0 and the xy-only levels of
its pyramid are valid as they are. The default pyramids of all three Shroff views end at (8,8,1) and contain no level
with a z factor. This is built only if it is ever needed.

### 5.4 Re-validating the integer shears

A small tool. Stephan asked for it; its shape and its limit are **(proposed)**:

- **A check.** Per view it reports the leftover shear, in pixels per plane, that the current registration implies
  (from the linear part of the view's whole transform), and warns above 1 px per plane, where neighbouring planes no
  longer line up for the interpolation. It can also be logged after a registration.
- **An explicit "re-round" action** for such views, also used to correct a wrong sign. It rewrites no image data: the
  integer shear is only a parameter of the lazy re-indexing. It moves the pixel grid, so it converts what refers to
  it: stored interest points (exactly, a whole-pixel shift per plane), the calibration entry so that the view's total
  transform is unchanged, the view size and the footprint. Stored masks and box sets are in raw coordinates and are
  never touched.
- **To define:** PSFs (stored on the view's pixel grid); and that points detected under a wrong sign are not
  converted but detected again, since detection fails on a grid whose leftover is far above the tool's limit of 1 px
  per plane.

## 6. Pyramids

### 6.1 The schedule

Sheared views are downsampled **in x and y only**, because averaging raw planes would mix planes that are offset by
the shear. **z joins late, still in raw space:** a step may halve z only if the two planes it averages are at most
half a pixel apart at the new level, in both sheared axes:

`|sx| x fz_old / fx_new <= 0.5` and `|sy| x fz_old / fy_new <= 0.5`

This comes on top of the usual rule of the proposal (z is not downsampled while it is the coarsest axis). The pyramid
is that of the raw stack, written by the existing writer; nothing is unsheared or padded on disk.

For View_A: (1,1,1) (2,2,1) (4,4,1) (8,8,1) (16,16,1) **(32,32,2) (64,64,4) (128,128,8)**. The averaged planes are
0.42 px apart in each of the last three steps.

- **One common schedule for all views of a resave**, with the latest z join among them. It is valid for every view; a
  less sheared view keeps a few more planes, and its levels between its own z join and the common one are fully
  sheared, so detection skips them (sections 6.2 and 6.3). Per-view schedules can follow if needed.
- **(proposed) Existing levels with a z factor** are accepted if their shear is at most 1 px per level plane in both
  axes, and skipped otherwise.
- **To define:** the stop rule of the schedule. BigDataViewer's proposal stops when the largest side is at most 256,
  which drives a long scan too far. The proposal also depends on the z voxel size of the input XML.
- The first levels follow the existing proposal for unequal x and y: it doubles every axis whose voxel size is at most
  twice the smallest, so a 2:1 ratio (all Shroff views) keeps equal x and y factors. The ratio sits exactly on that
  threshold, so metadata noise can flip the first level to an x-only step.

### 6.2 Each level has its own integer shear

At a level with factors (fx, fy, fz) the shear is `sx x fz / fx` level pixels per level plane (the same for y) and is
rounded on its own. For View_A:

| Level | Shear in level px | Integer shear | Same in raw px | Leftover, raw px / plane | Skew |
|---|---|---|---|---|---|
| (1,1,1) | 13.52 | 14 | 14 | −0.48 | 3° |
| (2,2,1) | 6.76 | 7 | 14 | −0.48 | 3° |
| (4,4,1) | 3.38 | 3 | 12 | +1.52 | 10° |
| (8,8,1) | 1.69 | 2 | 16 | −2.48 | 16° |
| (16,16,1) | 0.845 | 1 | 16 | −2.48 | 16° |
| (32,32,2) and coarser | 0.845 | 1 | 16 | −2.48 | 16° |

View_B's levels have 1° to 11° up to (8,8,1). On the common schedule its level (16,16,1) and all coarser ones have
an integer shear of 0 (0.39 px per plane) and therefore the full 33° of the raw stack, above the detection limit:
View_B's detection at 16x or coarser reads level (8,8,1).

**The levels do not nest.** Level (4,4,1) is sheared by 12 raw px per plane, level 0 by 14, so it is not a
downsampled copy of level 0's canvas. Its level transform (level canvas to level-0 canvas) therefore carries a shear
term and an extra shift:

`X0 = fx·XL + (n0·fz − fx·nL)·ZL + (fx − 1)/2 + n0·(fz − 1)/2`

plus the per-level canvas offsets of a negative shear; the same for y. It is safest to build it as a composition:
offset0 · shear(n0) · standard level transform · shear(nL)⁻¹ · offsetL⁻¹.

Fusion (`DownsampleTools.openDownsampled`) and detection (`correctForDownsampling`) already apply the whole level
transform, and BigDataViewer takes general level transforms.

### 6.3 Skew, and what it means for detection

`tan(skew) = leftover in level px per plane x level pixel size / level plane spacing`. Because the integer shear of a
level is a multiple of its pixel size, coarser levels are more skewed.

- **Interpolation does not care:** neighbouring planes stay within half a level pixel. Fusion and BigDataViewer use
  every level.
- **Detection sees tilted objects.** Positions stay right; the response drops by about 1% for round objects at 16°
  and about 8% for objects three times longer in z (from the formula of section 8.4; not simulated at these angles).
- **Skew limit for detection: 20°** (a parameter; about 1.6% loss for round objects, 12% for objects three times
  longer in z). A level above the limit is not opened for detection: **(proposed)** detection opens the coarsest finer
  level within the limit and averages the remaining factor itself, which keeps that level's skew. More data is read (4x per skipped
  xy level); the log names the level and the skew. If no level is within the limit, detection runs on the requested
  level with a warning. That happens when the plane spacing is close to or below the pixel size; with the spacing equal
  to the pixel and one sheared axis, level 0 itself can reach about 27°.
- **If this becomes a problem,** the options are: detect from level 1 or 2 and downsample on the fly; store the
  coarse levels as a pyramid of the canvas; or detect on a view in which the leftover is removed by a 1-D
  interpolation along the sheared axis per plane (0° at every level, for any geometry).

### 6.4 Code that reads levels and has to be checked

`DownsampleTools` (`openAndDownsample`, which is where the skew limit goes; `openAtLowestLevel`;
`availableDownsamplings`), `PatchExtractor` (uses the factors only and has to sample its cubes through the leftover),
intensity matching (`TileInfo`, `IntensityMatcher`, `IntensityPreview`, `AutoThreshold`, `TransformCoefficients`),
`NoiseFloor`, `DoGScaleSpace.mergeDuplicates`, `OverlappingRegions`, `DisplayRawImagesPopup`,
`InteractiveAnisotropy`, `TransformationTools.computeCalibration` (it takes the scale as the column length). In
BigStitcher-Spark: its own copy of `openAndDownsample` in `SparkInterestPointDetection` (**(proposed)** replaced by
MVR's method, so the skew limit exists once) and `ViewUtil.ImgAndMipmapTransform.forBestResolution`, which chooses the
level from the whole level transform and can disagree with MVR's choice from the factors. In BigStitcher: `FastFusionTools`,
`GroupedViewAggregator`, and the stitching, which scales a shift found on a downsampled level by the factors only.

## 7. The valid region: footprint and masks

**The rule.** A pixel of a view is used only where the view is valid. In fusion that means: a fused pixel is taken
from a view only where every source pixel that contributes to its interpolation is valid.

**Where it is asked for.** Most planning code receives view setups, sizes and registrations but no loader. So the
shear is on the view setup (section 3.4), masks belong to the dataset (section 7.3), and one helper gives the valid
region and the extent of a view. Wrapping loaders contribute the coordinate mapping. For a view without shear and
without a mask the valid region is its image box, and nothing changes except the pair selection of section 7.2.

### 7.1 The valid region of a sheared view

In the canvas the footprint is a staircase: two neighbouring planes at the same position come from raw pixels a
whole integer shear apart, so near a slanted face the interpolation would read data from one plane and padding from
the other. The valid region of a sheared view is therefore **the raw box with a border of `|n_level|` pixels on the
sheared axis**, per level, evaluated analytically (`Masking`, `Blending`) with the integer shear in the transform. For
View_A that gives up about 0.7% of the width per side. In detection the neighbour test costs `|n_level| + 1` px per
slanted face. The border applies to validity only; the view's extent (section 7.2) is the whole raw box.

### 7.2 The extent of a view

**The footprint is the view's extent, never the canvas box.** The canvas box is not only wasteful; it changes results
(the weak links of the two-round global optimisation, the map-back model after registration, "move to regular grid",
BigStitcher-Spark's per-overlap quota).

- **One helper returns (box, affine) per view:** the image box and the identity for an ordinary view, the whole raw
  box and the integer shear for a sheared one. The footprint is a parallelepiped, so the existing maths holds.
- **Overlap tests are exact.** The bounding-box sweep stays as the cheap first pass; the exact test of the two
  footprints then decides (`ParallelepipedOverlap.intersects`, which exists). It applies to every view, sheared or
  not, with 1 px of padding so that tiles which only touch keep their pair. For unsheared data this changes one
  thing: rotated or affine-registered views lose the pairs whose bounding boxes intersect but whose volumes do not.
  **(proposed)** The test sits inside `SimpleBoundingBoxOverlap.overlaps()`, so that BigStitcher-Spark's matching and
  solver inherit it.
- **Sites:** the fused bounding box (`BoundingBoxMaximal`, `BoundingBoxMaximalGroupOverlap`), pair selection
  (`SimpleBoundingBoxOverlap`), the weak links (`MetaDataWeakLinkCreator`), the interest-point overlap filter
  (`TransformationTools`: a point counts if it lies inside the other view's footprint), overlap-only detection
  (`OverlappingRegions`), the views per fusion block (`fusion/blk/Overlap`, `LazyFusionTools`), the map-back,
  `RegularTranformHelpers`, deconvolution, BigStitcher-Spark (section 12.1).
- **To define:** what `OverlapDetection.getOverlapInterval` returns for two footprints, whose intersection is not a
  box.

**Consequences of the canvas size to know.**

- Stored interest point positions are float32: exact to 0.0005 px at View_A's canvas width, 0.016 px at 142,000 px
  (10,000 planes), 0.125 px at 1.4 million px (100,000 planes). That is fine up to some ten thousand planes. Beyond
  that, since sheared views cannot be split for now, only storing positions as float64 remains.
- A canvas block of k planes touches a raw range `n x (k − 1)` wider than itself: 64 planes of View_A add 882 px.
  Flat blocks avoid it, which matters for BigStitcher-Spark's block sizes.
- Code that only needs pixel values (intensity range, thresholds, previews) reads the raw image below the shear.

### 7.3 Masks

**One mask per view.** A view that has a mask uses it wherever masks are supported; there is no choice per processing
step. A mask is binary: **valid is 255, invalid is 0**, 8-bit unsigned. A view's mask can be a stored mask, a box set,
or both (stored AND boxes).

**Stored masks.**

- 3D, or 2D with its plane named (XY, XZ or YZ) and constant along the third axis.
- Defined on the stored image (the raw stack), at full resolution or a stated downsampling of it. For a sheared view
  the loader re-indexes the mask exactly as it re-indexes the image.
- Format: OME-Zarr only, 8-bit unsigned, in a `masks.zarr` next to the XML.
- Coarser levels are made with AND (a coarse voxel is valid only if every voxel it covers is) and follow the image's
  pyramid. Levels finer than the mask need no copy; the mask is looked up.
- Masks will mostly be made outside MVR. **Import** assigns them to views (one for all, per channel, or per view by a
  file pattern) and copies them into `masks.zarr`, setting every non-zero value to 255 and adding the coarser levels,
  unless the mask is already there and conforming. Also as a BigStitcher-Spark command.

**Box sets (analytic masks).**

- A set of boxes, each additive or subtractive, each with an optional affine in front of it. Each bound of a box may
  be open, so a plane range, a strip or a border is a box. No other shapes.
- Meaning, independent of the order: a pixel is valid if it lies in at least one additive box (or anywhere in the
  view, if there is none) and in no subtractive box.
- The affine is for a bounding box drawn in BigDataViewer: it is stored as the box plus the view's registration at
  that moment, so it stays on the data when the view is registered again.
- **(proposed)** Box sets are defined in raw-stack coordinates, as stored masks are.
- Made inside MVR; they wait in memory and are written when the dataset is saved, as do 2D masks made in MVR.

**In the XML.** Masks are defined once and assigned to views; "all views" or "channel 1" is one definition with many
assignments. A stored mask must fit the raw size of every view it is assigned to. **(proposed)** Assignments are per
view (setup and timepoint), not a product of two run lists.

**How a mask is evaluated.**

- A box set is rendered lazily into an 8-bit block on the pixel grid and then treated like a stored mask. Evaluating
  each box analytically would be wrong where two additive boxes touch and next to a subtractive box.
- **8 bit, without interpolation:** for a binary mask, "all contributing source pixels are valid" is the minimum over
  the 2 x 2 x 2 cell the position falls into. The mask block is eroded once by that cell minimum and the transformed
  mask is a plain lookup. With nearest-neighbour fusion only the sampled pixel's value counts.
- The lookup uses the same positions as the image interpolation, and the mask is border-extended like the image.
- Before the masks are combined, 255 is mapped to 1 (the combiners test for 1, and 255 is −1 as a Java byte).
- Used through its own affine, a coarse mask's edge loses up to one mask voxel.

**(proposed) Dataset copies carry masks.** Every place that rebuilds a dataset by hand would otherwise drop them
silently: `SplittingTools`, `Switch_Attributes`, `SpimData2Tools`, BigStitcher-Spark's `Filter_Views` and
`SplitDatasets`, BigStitcher's `SelectIlluminationPopup`. (BigStitcher-Spark's `DefineDataset` builds a new dataset
and only needs the new, empty section.) A resave to another location copies `masks.zarr`.

**To define at implementation:** the life cycle of `masks.zarr` (ids to groups, replacing and deleting a mask,
concurrent writes from Spark, an XML that lists a mask whose data is gone, older versions that drop the section on
save); a marker that makes "conforming" checkable without reading the mask; the Zarr version and dimensionality (MVR
reads and writes no 2D OME-Zarr today); the min-downsampling operator (new code); box sets at coarser levels; one
mask shared by views with different pyramids; masks on split views; an XML saved to another location; what happens
to interest points already stored in a region that is masked later; the mask in the detection label string.

**Creation tools.** First: a bounding box in BigDataViewer, added as an additive or subtractive box to the selected
views. Later: drawing, 2D masks made in MVR from a projection, combining masks, more than one mask per view, masks
derived from other data, the bounding box around the masked data.

## 8. Detection

### 8.1 What both detections do with a mask

The DoG and the scale-space DoG handle a mask in the same two steps, and both exist in the code today, though no
caller and no test uses them:

1. **Weighted blur** (`LazyWeightedGauss`): every Gaussian is computed from valid pixels only and renormalised.
2. **Rejection** (`DoGImgLib2.findPeaks`): a candidate is dropped if the mask is 0 at its centre or at any of its
   direct neighbours.

There is one mask handling and no simple-versus-advanced option. Rejection alone would not be enough: on a
zero-padded canvas the step from background to padding gives a DoG ridge about one sigma inside the data, with the
sign of bright spots and about 0.22 times the step in height.

**Made cheap per block.** A block whose mask, including the kernel halo, is entirely valid uses the plain Gauss; a
block that is entirely invalid is skipped; only blocks crossed by the border use the weighted blur. For this the mask
counts as valid beyond the image (the image is mirror-extended there), and in the scale space the criterion covers the
halos of all finer octaves. With a given intensity range, the result away from the border is identical to a detection
without a mask.

**Wiring.** The mask is passed through every driver: `DoG` and `ScaleSpace` including their region paths, the
interactive previews, and BigStitcher-Spark's detection. The intensity range is computed inside the valid region for
both detections.

### 8.2 Other code that reads pixels during detection

The review found these readers; what each does with the valid region is **(proposed)**:

- **Noise-floor threshold:** it draws its sample cells from the valid region and uses the masked blur.
- **Intensity range** in the region path and in the previews: from valid pixels.
- **Localization:** the mask is tested again after the fit has moved a peak.
- **Intensity attribute of a point:** read from valid pixels.
- **On-the-fly halving** uses a centred 3-tap kernel, so the mask is ANDed over the same taps per step.
- **BigStitcher-Spark's `--medianFilter`:** refused with a mask, or masked. **To define.**
- **CUDA:** not used when a mask is given.
- **Embedding patches** (`PatchExtractor`): a sample outside the valid region counts as "no data", as a sample outside
  the image does today.

### 8.3 Detection walks z slabs, not the canvas

The peak search and the block lists run over regions that cover the footprint: slabs of a few planes, each with its
own tight box (32 planes of View_A: 2,482 px wide, 82% data). This needs a general region source (today
`InterestPointParameters.regions` is typed for overlap-only detection) and has to be combined with overlap-only
detection, whose regions for a sheared view would otherwise be mostly empty boxes.

### 8.4 The effect of the leftover shear

Simulated with MVR's DoG (blobs of lateral sigma 2 px, matched filter, leftover 0.5 px per plane, the worst case):

| Blob height (sigma in planes) | Found | Response vs. no shear | Mean x error (px) |
|---|---|---|---|
| 1.1 | 24 of 24 | 0.991 | 0.025 |
| 3.0 | 24 of 24 | 0.930 | 0.009 |
| 6.0 | 24 of 24 (26 detections) | 0.781 | 0.009 |

Positions are unbiased. The response is about `1 / sqrt( 1 + q² / 4 )` with `q = leftover x blob height in planes /
blob width in px`. With a shear in both x and y the leftover can reach 0.71 px per plane diagonally, which roughly
doubles the loss. The threshold needs no special handling.

## 9. Fusion

### 9.1 What the valid region does per fusion type (block-based affine fusion)

| Fusion type | Sheared view | Stored mask or box set |
|---|---|---|
| Average | footprint as 0/1 weight | mask as 0/1 weight |
| Average with blending | ramp at the footprint, analytic | not offered (see below) |
| Closest pixel wins, deepest inside wins | the view never wins outside its footprint | the view never wins where its mask is 0 |
| First / last tile wins, max intensity | footprint is the mask | mask ANDed with the box mask |
| Content-based types | **to define** | **to define** (their weights blur an unmasked image) |

- **Blending towards an arbitrary mask edge is deferred** (it needs a distance to the mask edge). There is no hard
  step as a fallback. "Average with blending" is the default fusion type of the dialog, of "display fused" and of
  BigStitcher-Spark, so for views with a stored mask or a box set the dialog and BigStitcher-Spark **fall back to
  plain average with a message**; an explicit request for blending is an error. Sheared views without a mask blend
  normally.
- **(proposed)** The blending range is derived from the canvas transform and then evaluated on the raw box (the
  existing conversion assumes a rigid transform times a scaling).

### 9.2 Two "wins" rules

**Closest-pixel-wins stays exactly as it is.** Nothing changes for existing fusions.

**"Deepest inside its own view wins" is added as a second rule**, meant for sheared tiles.

- **Weight:** the existing analytic `Blending` weight with the blending range set to half the view size per axis, so
  that it never saturates. For a sheared view it is evaluated on the raw box with the integer shear in the transform.
- **Combination:** validity comes from the mask; the weight only ranks. The largest weight wins, and a valid pixel
  with weight 0 still wins if it is alone. (The weight is exactly 0 on a view's outermost pixel layer. Where two
  views share such a layer, e.g. the first plane of tiles side by side, all weights are 0 and the first view takes
  the whole overlap in that layer; a ramp that starts half a pixel outside the box would remove it. Not done.)
- **One rule per fusion run.** The two rules rank by quantities that cannot be compared. A run that mixes sheared and
  unsheared views uses "deepest inside". Both rules take validity from the footprint and the masks.
- **Names.** The dialog keeps "Pixel Closest To Its Tile Center Wins" (macros record that text) and gets a second
  entry that says what it is for, such as "Pixel Deepest Inside Its View Wins (sheared views)". BigStitcher-Spark keeps
  `CLOSEST_PIXEL_WINS` and gets a second constant.
- **When sheared views are selected,** the dialog preselects "deepest inside". Closest-pixel-wins is still allowed but
  logs a warning; BigStitcher-Spark logs the same.
- For the three Shroff views, which look at the same volume, neither "wins" rule is meaningful; the mixed case
  matters for datasets with sheared and unsheared tiles next to each other.

**Why two rules.** A deskewed stack is a parallelepiped. No distance to a centre, in any frame, puts the seam parallel
to its faces for all arrangements. "Deepest inside" keeps the seam inside the overlap in all three arrangements
(sloped for layers), but has weaknesses of its own:

| Tiles | Closest pixel wins | Deepest inside |
|---|---|---|
| side by side, across the sheared axis | mid-overlap | mid-overlap |
| side by side, along the sheared axis | mid-overlap only at the middle plane: the bisector between the two centres is a plane X = const, the overlap is slanted by the shear, so towards the first and last planes the hand-over moves to a tile border (found in the implementation, 2026-11-17) | mid-overlap, parallel to the slanted faces |
| continued along the scan | cuts the overlap at an angle: over most of the field the hand-over sits on the first or last plane of one stack | mid-overlap, parallel to the image planes |
| stacked in layers | mid-overlap | inside the overlap, but sloped along the scan |
| registered a few planes apart | unaffected | near the top and bottom faces the seam leaves mid-overlap by tens of pixels |
| of different size | can put the seam on a tile border | the smaller tile wins most of the overlap |

**Remembered fallback.** A soft minimum of the per-axis distances (1 / sum of 1 / distance to the nearest face per
axis) keeps the seam near mid-overlap for layers and for tiles of different size. It does not help near the top and
bottom faces. It needs a new analytic weight.

### 9.3 Thin-plate-spline fusion

It gets the same things in its own weight functions: the valid region looked up at the source position, "deepest
inside" next to its own closest-pixel rule, and the choice of views per block from the valid region (agreed as "the
exact choice"; a reviewer found that the deformation needs an expansion, so it can be tightened but not made exact). Its blending function needs
handling of degenerate dimensions. It is not available for sheared data in the first version (section 4).

### 9.4 Intensity coefficients in the fusion

Coefficients are applied to source blocks before the transform, with a per-axis scale over the opened level. A sheared
view needs its own lookup there (a per-plane integer offset and the raw level's size), in the affine fusion and the
previews.

## 10. Intensity matching

Nothing changes for views without shear and without masks, except the pairs of views (point 3).

1. **Only valid pixels are matched.** A sample pair is used only where both views are valid. Sampling is
   nearest-neighbour, so only the sampled pixel's mask value counts. A tissue mask does properly what the foreground
   thresholds try to do, and both can be used together.
2. **The coefficient grid lies over the raw stack,** not the canvas. `TileInfo` then needs two transforms: canvas to
   world for sampling, raw to world for the grid. The stored coefficient grid keeps its format.
3. **Pairs of views** come from the footprints with the exact test. Pairs of coefficient cells and the sampling
   interval need a bound as well; today they come from world bounding boxes, which for slanted cells of a long scan
   are far too large.
4. **Bleaching uses the footprint only by default;** an option lets masks count too. The option belongs to the
   intensity correction dialog and to the BigStitcher-Spark command. It is stored per view next to the bleach factor
   (one added field), because the fusion rebuilds the bleaching count from the stored coefficients, and the count is
   computed in three places that must agree (matcher, fusion, preview). With the option on, the count needs per-voxel
   reads of other views' masks.
5. **Thresholds, backgrounds and medians** are estimated from valid pixels, on the raw image below the shear.

The old intensity correction is already gone (commit `aebc17477`); nothing is to be done there. BigStitcher-Spark's
intensity commands on its current branch have their own pair loop, no bleaching and no "only above threshold" option;
they need their own changes.

## 11. BigDataViewer

**What exists.** BigDataViewer 10.6.12, the version MVR uses, has masked sources (`Source.getMaskedSource`,
`getInterpolatedMaskedSource`) and an alpha-weighted projector that combines overlapping sources weighted by their
masks. Nothing reads a mask from a dataset. The explorer does not use masked sources today; only the standalone
intensity viewer does.

**How it is built.** The explorer recognises its sources only as `TransformedSource` around `AbstractSpimSource`, so
masks are supplied by subclasses of `SpimSource` / `VolatileSpimSource` that override the two masked getters,
installed when the viewer is created. Wrapping the sources does not work. The modes need a projector that normalises
within a fusion group and adds across groups, so that two channels are not averaged into half brightness.

**A small "BDV properties" window** holds the display settings:

- **Display mode:** sum (default), average, average with blending, closest pixel wins, deepest inside, first tile
  wins, last tile wins. In the default sum mode no mask is applied (BigDataViewer's sum never asks for one; the zero
  padding of a sheared view adds nothing). In the other modes a view's mask is applied when it has one; without masks
  the valid region is the image box and the modes work all the same. Max intensity and content-based weights are not available this way. The blending mode
  follows the fusion: it is not available while a view with a stored mask or a box set is shown.
- **Show masks:** the mask as a source of its own, in a colour.
- **Colours:** gray or coloured, with the colour scheme (today a hidden toggle on the key C, which keeps working).
- **Intensity correction preview:** on or off, and "only above threshold" (the existing setting: voxels below the
  foreground threshold stored with a view's coefficients are left unchanged).

**Scope of the first version.** MVR's explorer; reconciled with BigDataViewer's own Sum / Avg / Custom switch; the
"wins" modes decided among the views shown and on analytic validity only; following registration changes. BigStitcher
builds its own viewer, with a maximum projector as its default, its own colour mode and its own save; it gets the
display modes when it is ported to MVR 11.

**Not built:** an on-the-fly fusion inside BigDataViewer. "Display fused" already fuses lazily with the block-based
fusion, in single-plane blocks, at one fixed resolution, into an ImageJ window.

## 12. The other repositories

### 12.1 BigStitcher-Spark

It does not simply inherit; these parts are its own code and change:

| Part | Change |
|---|---|
| `resave` | Takes the shear; builds the wrapped loader, sizes, voxel size and calibration; has the explicit flag that allows dropping existing content (section 5). |
| `detect-interestpoints` | Uses MVR's `openAndDownsample`, passes masks, drops blocks outside the footprint before creating tasks, quota from the footprint. |
| `fusion` | Views per block (`OverlappingViews`) and prefetch (`OverlappingBlocks`, `ViewUtil`) from the footprint; the second "wins" constant; the blending fallback; its thin-plate-spline method refuses sheared data. |
| `fusion --masks` | The existing coverage output is renamed and uses the footprint and the views' masks. |
| `split-images` | Refuses sheared datasets. Masks on split views are to define. |
| `filter-views` | Carries masks. (`define-dataset` builds a new dataset and only needs the new, empty section.) |
| mask import (new) | Assigns outside masks to views and copies them into `masks.zarr` (section 7.3). |
| `match-intensities`, `solve-intensities` | Own pair loop: exact pairs, valid pixels, the bleaching option. |
| `solver` | Weak links and map-back from the footprint. |
| `screenshot` | Framing and display range from the footprint. |
| `nonrigid-fusion` | Dropped (section 13). |
| `stitching` | Depends on BigStitcher (section 12.2). |
| `clear-registrations`, `apply-transformation` | Keep working with the combined calibration entry; a mirror is not applied in the pixel frame of a sheared view. |

Matching and the solver's pair selection inherit the exact overlap test through `SimpleBoundingBoxOverlap`. The fused
bounding box inherits through MVR.

### 12.2 BigStitcher

- Its "(De-)Skew Images" action is removed.
- It has to build against MVR 11 (its master pins MVR 9.1.0).
- **Stitching:** phase correlation is not expected to work well on sheared volumes; sheared tiles are aligned with
  interest points. The **cross correlation of a candidate shift is changed to use only image content**, that is,
  pixels inside the valid region of both images (`PhaseCorrelationPeak2.calculateCrossCorr`). This also benefits
  ordinary datasets with masks.
- It uses the old fusion package in two places that need a port (section 13.3).
- Its own viewer, colour mode and save get the display modes and masks when it is ported.
- Its stitching scales a shift found on a downsampled level by the factors only and has to respect a level's shear
  term, **(proposed)** or stay on levels whose integer shears nest.
- Its tile-configuration and regular-grid actions take the last transform as the calibration. With the combined entry
  they keep working, but they multiply shifts by its diagonal only and space a grid by the view size, which for a
  sheared view is the canvas (section 3.4).
- `FlipAxes` mirrors in the pixel frame and has to be adapted for sheared views (section 3.4).

## 13. Step 1: removing the old fusion code

### 13.1 What goes

- The old virtual fusion: `FusionTools.fuseVirtual` and `process/fusion/transformed` (about 4,800 lines).
- The old non-rigid fusion: `process/fusion/transformed/nonrigid` (about 3,300 lines), `LazyNonRigidFusion`, and
  `LazyAffineFusion`, which only `LazyNonRigidFusion` still uses.
- With the non-rigid fusion: the non-rigid option of the fusion and deconvolution dialogs and their listeners,
  `NonRigidParametersGUI`, `VisualizeNonRigid` and its menu entries in MVR and BigStitcher, the non-rigid parts of
  `MultiResolutionTools`, the action history's `nonrigid-fusion` recipe, and BigStitcher-Spark's `SparkNonRigidFusion`
  with its registry entry, install scripts, README and command-list test. There is no simple wrapper around the
  thin-plate-spline fusion that could replace that command.
- An old action history with a non-rigid fusion is rendered as a comment line that says the non-rigid fusion was
  removed and that the thin-plate-spline fusion on a split dataset is the non-rigid route; no command is emitted.
  (Decided by Claude during the implementation.)

### 13.2 What stays or moves

`FusionTools` is also a collection of helpers that everything uses; only its virtual-fusion parts go.
`LazyFusionTools` is used by the block-based fusion itself. `NumericAffineTransform3D` is used by the explorer's
fly-through. The helpers `TransformVirtual.scaleBoundingBox`, `adjustAllTransforms` and `scaleTransform` move to a
class that stays. `MultiResolutionTools` keeps its volatile helpers.

**The few old classes that BigStitcher uses stay in MVR until BigStitcher is ported and released.** Otherwise
BigStitcher-Spark's `stitching` would break at run time: it runs BigStitcher's phase correlation from the released
BigStitcher jar, nothing fails to compile, and no test runs the command. The order afterwards: the public replacement
in MVR, BigStitcher ported and released, BigStitcher-Spark's BigStitcher version bumped; then those classes go.

### 13.3 The ports

**First piece: a public per-view interface in `fusion/blk`.** Today the block-based fusion only returns one finished
fused image, and its building blocks are not public. The interface gives, for any image plus affine: the transformed
image with an outside value and a minimum, a weight, and a mask; plus a combiner that sums. It serves every port
below and the viewer display modes.

| User of the old code | Port |
|---|---|
| Deconvolution input (`ProcessInputImages`, the `FusedNonZero*` classes used by the default initialisation, `NormalizingRandomAccessibleInterval`) | Per view: an image that is at least 1 inside and exactly 0 outside, two blending weights (one with a negative border), their sum across a group, the caching choices of the dialog, the models for the PSFs. |
| Quality estimate (`FRCTools.fuseRAIs`) | Fuses computed images through the per-view interface. |
| Automatic bounding box (`BoundingBoxMinFilterThreshold`) | One call, replaced by the block-based fusion. |
| Interactive preview of grouped views (`DifferenceOfGUI`) | One call, replaced by the block-based fusion. Detection itself never fuses a group. |
| BigStitcher: the phase-correlation blending class and `openVirtuallyFused`, the renderer of its stitching | Ported in BigStitcher, on the per-view interface. |

"Display fused" needs no port; it already uses the block-based fusion.

**After the ports,** the features that only fuse support sheared and masked views through the shared interface. The
quality estimate (it computes on the opened view) and the PSFs refuse sheared and masked views at first.

### 13.4 Testing

No enabled test runs any of the code that is removed or ported, so the existing suite cannot show that results are
unchanged. **Every port gets a comparison of old and new output, written before the old code is deleted.** Results
cannot be bit-identical (the old blending uses a 1001-entry lookup, the new one 30 entries), so the comparison allows
a tolerance. Six example classes in MVR's test tree use the old code and are removed or ported with it;
BigStitcher-Spark builds against MVR's tests jar.

## 14. Deferred, and alternatives kept in mind

| Item | When |
|---|---|
| Blending towards an arbitrary mask edge | Later, done properly (distance to the mask edge). |
| Splitting sheared views, and the thin-plate-spline fusion on sheared data | Later, with its own design: the tile offset (x0 + n·z0), points assigned in raw coordinates, thin tiles (a 512 x 512 x 256 tile of View_A is 12.5% data), and a whole-view canvas for the thin-plate-spline fusion with landmarks in that frame. |
| Thin-plate-spline fusion in the GUI with an interactive preview | After everything else; the preview does not exist yet. |
| A non-rigid fusion from correspondences, without splitting | If needed; a thin-plate spline cannot take thousands of noisy correspondences as they are. |
| Wrapping an already chunked dataset in place | If ever needed (section 5.3). |
| Per-view pyramid schedules | If the common schedule is not enough. |
| Converting interest points in a shear resave | If needed; it is exact. |
| Soft minimum for "deepest inside" | If its seams cause issues (section 9.2). |
| Coarse levels stored as a pyramid of the canvas; detection on a leftover-corrected view | If detection at coarse levels becomes a problem (section 6.3). |
| Phase correlation on sheared tiles | Later, if at all: it is not expected to work well, and interest points are used. |
| More mask tools, more than one mask per view, masks narrowing the overlap tests | Later. |

## 15. Open

- **VIPS-LICONN details:** whether its layers are stacked straight up or offset along the scan, and whether the
  lasered surface of a layer is worse than the rest of it. If the layers are offset so that the slanted stacks line
  up, the seam between layers is flat with "deepest inside" (and with the soft-minimum fallback).
- **The blob height in the Shroff data** has not been measured; it sets how much the leftover costs in detection
  (section 8.4).
- **The items marked "to define"** in sections 4, 5, 6, 7, 8, 9 and 13 are settled when that part is implemented.

## 16. Implementation notes (run of 2026-11-16/17)

What was built on branch `shear-aniso_xy` (MVR and BigStitcher-Spark), which "to define" items were settled and how,
and what was found on the way. Sections 1 to 15 are the design; where this section says something different, the
code follows this section.

### 16.1 What is in the code

| Part | Section | Where | Tests |
|---|---|---|---|
| Public per-view interface of the block-based fusion; ports of the automatic bounding box, the grouped detection preview, the quality estimate | 13.3 | `process/fusion/blk/BlkViews` | `TestBlkViews`, `TestFusionPorts` (old against new output) |
| Deconvolution input from the block-based fusion (images, weights, initialisation); Virtual / Cached / Precompute kept | 13.3 | `process/deconvolution/util/ProcessInputImages`, `init/PsiInitBlurredFused*`, `BlkViews.cachedBounded` | `TestDeconvolutionInputs` (old against new, and three iterations end to end) |
| Old virtual fusion removed (`FusionTools.fuseVirtual`, unused helpers, weight combination classes); 21 old classes stay `@Deprecated` for BigStitcher 3.1.0 | 13.1, 13.2 | `process/fusion/transformed/**` | the suite |
| Old non-rigid fusion removed | 13.1 | (42 files gone); `ActionToSparkCli` renders a recorded `nonRigid=true` fusion as one comment line | `TestActionToSparkCliFusion` |
| Shear geometry, the view setup attribute, the wrapping loader | 3, 4, 6.2 | `fiji/spimdata/shear/{ShearGeometry, Shear, XmlIoShear}`, `fiji/spimdata/imgloaders/shear/*` | `TestShearGeometry`, `TestShearLoader` |
| Extent of a view, exact overlap tests | 7.2 | `fiji/spimdata/ViewExtent`, `SimpleBoundingBoxOverlap` + `ParallelepipedOverlap` | `TestViewExtent`, `TestExactOverlap` |
| The resave takes the shear; calibration with the leftover; pyramid schedule | 5, 6.1 | `fiji/spimdata/shear/ViewCalibration`, `fiji/plugin/resave/{ShearPyramid, ShearResave}`, `Resave_N5Api` | `TestViewCalibration`, `TestShearPyramid`, `TestShearResave` |
| Detection on the valid region (both detections), skew limit | 7.1, 8 | `process/validregion/*`, `DownsampleTools.openAndDownsampleDetailed` | `TestValidRegion`, `TestMaskedDetection`, `TestShearDetection` |
| Fusion of sheared views, "deepest inside" | 9.1, 9.2 | `process/fusion/blk/{ShearedViews, DeepestInsideWins}`, `FusionType.DEEPEST_INSIDE_WINS` | `TestShearedFusion` |
| BigStitcher-Spark: `nonrigid-fusion` removed | 12.1 | commit e2b13ee | its suite |

The table is the first pass; 16.5 to 16.9 describe what followed (loose ends, intensity matching, masks, the
per-view interface, BigStitcher-Spark), 16.10 lists what is left for a decision.

Validated on synthetic data, on one synthetic dataset through the whole chain (`TestShearPipeline`: resave, both
detections, registration, fusion, with the XML reloaded in between) and, for the resave, the loader, the calibration,
the fusion and the DoG detection, on the Shroff example (16.4). Nothing with a display (dialogs, previews, the
explorer, BigDataViewer) was tried.

### 16.2 "To define" items as settled

- **Old history with a non-rigid fusion** (13.1): one comment line, no command.
- **Padding of the exact overlap test** (7.2): 1.5 world pixels (`SimpleBoundingBoxOverlap.PADDING`), the value at
  which an axis-aligned grid keeps exactly the pairs of the bounding-box test (156,060 grid pairs compared).
- **Where the pyramid of a sheared stack stops** (6.1): BigDataViewer's rule (no side above 256 px), or earlier, when x
  or y of the raw stack would drop below 32 px (`ShearPyramid.defaultMinLateralSize`).
- **Shears per view in the resave** (5.1): one shear for all views or one per angle in the dialog; recorded and passed
  as `<setups>=<value>` (`--shearX 0-1=13.52`, repeated), likewise `--planeSpacing`; `--dropExistingContent` is the
  explicit yes of 5.2. All bounding boxes are dropped by a shear resave. The resave refuses to write into the
  container it reads from. TIFF and HDF5 resaves refuse sheared views.
- **A mask smaller than the image it is asked for** (8.1): mirrored at the image border, as the image is.
- **Views per fused block for sheared views** (9.1): the exact parallelepiped test.
- **Content-based fusion types with sheared views** (9.1): refused (they throw with a message).
- **Intensity coefficients of sheared views in the fusion** (9.4): applied through the lookup of 9.4 (16.5).
- **BigStitcher-Spark `fusion --masks`** (12.1): renamed to `--coverageMasks` / `--coverageMaskOffset`, no alias; the
  name is free for per-view masks.
- **A sheared view not wider than twice its integer shear plus one pixel at the opened level** has no valid region
  (D1) and is left out of a fusion with a warning.

### 16.3 Found on the way

Design statements that turned out wrong or incomplete:
- **Closest-pixel-wins and tiles side by side along the sheared axis** (9.2): corrected in the table.
- **"Deepest inside" on a shared outermost layer** (9.2): noted there.

Limits of what was built:
- Detection: the interactive DoG preview detects unmasked; the noise floor is NaN when no voxel has a fully valid
  support; invalid pixels of a masked Gaussian are 0. (The z slabs of 8.3 came with the second pass, 16.5.)
- Overlap: overlap-only detection (`OverlappingRegions`) of a sheared view still gets regions that are nearly the whole
  canvas; `ViewNeighbors.overlappingFor` tests without the padding; a rotated unsheared view now gets a smaller overlap
  interval than its bounding box gave, and views whose bounding boxes intersect but whose volumes do not are no longer
  partners (intended).
- Fusion: in a run that mixes sheared and unsheared views only the preselection changes (the user can still pick
  closest-pixel-wins, with a warning).
- Resave: the dialogs were run by macro only; when the new XML is saved into the folder of the input, the shared
  `interestpoints.zarr` gets the pruned correspondences.
- An HDF5 base under the wrapper is untested.

An existing bug fixed on the way: `AdjustInput.sumImg`, which normalises the PSFs of the deconvolution (BigStitcher
calls it too), counted one portion of the image twice, whichever thread started first: 1.1% too much normally and up
to 29% in about 1% of calls under load, so identical input gave different deconvolutions. Results shift slightly
(1.7e-5 of the sum in the test `sumOfAKernel`).

Existing problems seen and not changed (not part of this work): `BlkAffineFusion.init` drops 2D views with rounding
noise in z; `Blending`'s 31-entry table over-weights the first 1/30 of the ramp; `BoundingBoxMinFilterThreshold`
returns an empty box for 2D data; the grouped detection preview modifies registrations in place; the N5-API resave
to HDF5 writes values above 32767 that BigDataViewer's HDF5 loader cannot read and fails now and then with "Object
already exists" for several timepoints; the format dialog of `Resave_N5Api` is never shown.

### 16.4 The chain on the Shroff example (2026-11-17)

`ShroffShearExample` (test tree, paths as arguments; the example data was read only, copies and results outside the
repository) defines the three raw stacks as ordinary views, runs the shear resave through the plugin's path, reloads
the XML and compares with the result of the old pipeline (deskew and xy scaling in Python, then BigStitcher), whose
raw voxel -> world transforms are written down per view.

- **Signs and values:** View_A +13.52, View_B +6.23 px per plane along x, View_C none; z of the ordinary views is the
  stage step, the resave is told the plane spacing (0.549 / 0.836 um). The z flip of View_B is a registration of the
  old pipeline and does not change the sign of its shear.
- **Resave** to OME-Zarr v3: 17.5 s, 1.2 GB (the TIFFs: 1.7 GB). Levels (1,1,1) (2,2,1) (4,4,1) (8,8,1); integer shears
  A 14 / 7 / 3 / 2 (skew up to 15.6 degrees), B 6 / 3 / 2 / 1; canvas A 4848 x 1024 x 201 (42 % data), B 2608 x 704 x 201
  (54 %). Calibration of A: the worked example of 3.4 times 1.156278 (the smallest pixel of the dataset is View_C's).
- **Geometry:** raw voxel -> canvas -> calibration equals deskew + xy scaling + calibration of the old pipeline to
  1.6e-8 px (the digits of the reference), up to the constant half-pixel shift of the xy scaling. The transform that
  brings a view into the old alignment is the old registration, free of shear; a wrong sign would add a shear of 3.0
  (A) / 1.3 (B).
- **Fusion, new against old** (same box, plain average): correlation 0.992 / 0.997 / 0.996 for A / B / C alone and
  0.998 for all three at downsampling 4; 0.9955 / 0.9993 / 0.99998 / 0.9994 on a crop at full resolution; best
  translation (0, 0, 0) in all comparisons, below 0.01 px at downsampling 1 and 4. The comparison is sensitive: without
  the leftover the correlation of A's crop is 0.50, with the leftover off by 0.01 px per plane 0.950.
- **Detection** (DoG, the old label's Gaussian in physical units): away from the slanted faces 96 % of the old points
  have a new one within 2 world px (median distance 0.25 / 0.30 px); no detection outside the footprint. The old
  project has 1751 (A) / 2120 (B) points within 2 sigma of a slanted face, the DoG ridge at the zero padding of the
  deskewed stack (8.1); the new detection has 112 / 60 there.
- **Seen on the way:** a fusion at downsampling 4 reads level 0 of A and B (their coarser y pixel rules out the level
  (2,2,1)); the memory of a detection follows the canvas (6.7 GB for View_B's 0.4 GB stack at level 0: the z slabs of
  8.3 matter); adjacent raw planes of the stacks correlate best at 14.4 / 6.9 px, not at the nominal 13.52 / 6.23
  (not followed up: structure along the scan biases such an estimate, and the old registration shows no matching
  shear).

### 16.5 Second pass: loose ends, intensity matching

**Seeing through the wrapper** (section 4). `fiji/spimdata/imgloaders/WrappedImgLoaders` (`below`, `belowShear`,
`base`, `find`). The sites that branch on the loader's class use `belowShear`, not "below every wrapper": looking
through the split or flat-field loaders too would change what they do for unsheared datasets. Sites: the cloud fetcher
threads and prefetch, "save XML as", the missing-views listing, `Switch_Attributes` (the switch with timepoints works
below the shear loader and wraps again; different shears are refused), a view added to an existing XML
(`SpimData2Tools.writeSpimData`), the default format of the intensity coefficients, the explorer's defaults for split
datasets. Splitting and the explorer's flat-field action refuse sheared views before anything is changed.

**Re-validating the integer shears** (5.4). `fiji/spimdata/shear/ShearValidation`, plugin "Validate Shear
(stage-scanned views)".
- The check: the leftover shear per plane that the whole transform of a view implies (Gram-Schmidt with x as the
  reference direction), a warning above 1 px per plane (`defaultMaxLeftover`). `checkAfterRegistration` exists and is
  not called by the registration yet.
- The re-round, per view setup for all timepoints: new nominal shear (default: the true shear, the mean over
  timepoints), new canvas size, the oldest transform multiplied by the whole-pixel map so that raw pixels keep their
  world position, the points of plain labels converted exactly with their correspondences, the loader reset.
- Settled here: PSFs of the view are dropped when the grid changes (the files stay); points are dropped instead of
  converted when the old grid was off by more than 2 px per plane (`defaultMaxLeftoverForPoints`), with their filtered
  labels and the correspondences that point to them; if the integer shear stays the same only the attribute changes.
- Beyond the design: on request (`newShearIsTrue`, never the default) the leftover of the calibration is rebuilt
  instead of keeping the total transform, for a shear that was entered wrongly and that no registration has corrected.
- Not done: no entry in the explorer's menu; a running BigDataViewer keeps the old canvas.

**Embedding patches** (6.4). A sheared view's cubes are sampled in its deskewed frame, through the leftover of the
level that is read, and a sample is NaN if a pixel it interpolates is invalid. Whole-numbered shears: identical to the
unsheared view at all levels. Shear 3.4 on beads: 2 to 9 % RMS difference at sigma 4 px, up to 22 % at the coarsest
level for sigma 1.8 px (the block average of the pyramid aliases differently on the shifted planes; not geometry).

**Detection over z slabs** (8.3). `process/interestpointdetection/DetectionRegions`: a view with a valid region is
detected in slabs of 32 planes (`InterestPointParameters.slabPlanes`, 0 = off), also inside the regions of overlap-only
detection. Same points, positions within the combine distance, same responses. The memory saved was not measured.

**Intensity matching** (section 10, 9.4).
- One place asks for validity (`process/fusion/intensity/ValidPixels`, on `ValidRegion`); only valid sample pairs are
  matched; thresholds, backgrounds and medians come from valid pixels.
- `TileInfo` has two transforms for a sheared view: the model (canvas to world) samples, the grid model (raw to world)
  places the coefficient regions; the stored grid keeps its format.
- Pairs of views, of regions and the sampling box: the bounding-box test, then the exact test (without the 1.5 px
  padding of the registration's test), unless both tiles are axis-aligned, where the old path runs and the result is
  bit-identical. Each line of the sampling box is cut to the part inside both regions, so buffers follow the shared
  volume (long-scan test: 48,000 values where the bounding boxes hold 11.5 million).
- The bleaching option: `Coefficients.maskedBleaching()`, stored with the coefficients only when on (attribute
  `maskedBleaching`; absent = footprint), dialog checkbox with macro key `masked_bleaching`. Matcher, preview and
  fusion compute the count from the footprint in one way.
- The fusion and the previews apply the coefficients of a sheared view through a per-plane offset over the raw level.
- Measured on synthetic tiles: matches, thresholds and medians identical to the same stacks as ordinary views with
  the shear in the registration; a gain per tile recovered to 0.05 %; a gain step along raw x recovered as 1.5002
  (the grid over the canvas gave 1.087). The matcher as it was sampled 199,542 padding voxels in that test.
- Changes for unsheared views: rotated or affine tiles no longer list region pairs without shared volume (the matched
  voxels are the same).
- Not done: the previews were only compiled; the option with real masks is untested; BigStitcher-Spark has no flag
  for it.

### 16.6 Masks (7.3) as built

**Data model.** `fiji/spimdata/masks`: `ViewMasks` on `SpimData2` (`getViewMasks()`, never null), `MaskDefinition`
(a `StoredMask`, a `BoxSet` of `MaskBox`es, or both), assignments per view. In the XML, written only when a view has a
mask (a dataset without masks is saved byte for byte as before):

```xml
<ViewMasks>
  <Mask id="0">
    <StoredMask name="tissue" plane="XYZ" downsampling="4 4 1" />
    <Box type="additive" min="-Infinity -Infinity 3.0" max="Infinity Infinity 15.0" />
    <Box type="subtractive" min="..." max="..." affine="12 numbers" />
  </Mask>
  <Views mask="0" timepoint="0" setups="0-3" />
</ViewMasks>
```

**Stored masks.** `masks.zarr` next to the XML (`MaskStore`): Zarr v3, one group per mask with OME-Zarr 0.5 multiscales
and the marker attribute `mvr_mask` (version, plane, downsampling, levels); arrays `0`, `1`, ... are 8-bit unsigned in
the mask's own dimensionality (3D as z, y, x; 2D as the two axes of its plane; no channel or time axis). The import
(`MaskTools.importMask(s)`, plugin `Import_Masks`: one for all selected views, one per channel, one per view by a
pattern) also reads Zarr v2 / OME-Zarr 0.4, 4D and 5D arrays with singleton c and t, and plain arrays; every non-zero
value becomes 255.

**Evaluation.** `ValidRegion.of( view, opened, masks )` = footprint AND stored mask AND box set on the opened image
(levels, on-the-fly halving, sheared views); the detections take it from `InterestPointParameters.masks`. The fusion
(`BlkAffineFusion.init( ..., ViewMasks, ... )`, `MaskedViews`, `TransformedMask`) renders the mask on the opened level,
erodes it by the 2 x 2 x 2 cell minimum for n-linear interpolation (the sampled pixel for nearest neighbour) and looks
it up at the source positions of the image transform. `TransformedMask` repeats the float arithmetic of imglib2's
block transform (imglib2-algorithm 0.18); tests that require bit-identical output guard that.

**Settled here.**
- `AVG_BLEND`, `AVG_BLEND_CONTENT` and also `AVG_CONTENT` are refused for views with a mask; the fusion dialog
  preselects the plain average with a log line, "display fused" falls back to it.
- Stored masks are never overwritten or deleted implicitly, names are made unique; saving the XML elsewhere copies
  them. A mask fits a view if its size is between floor and ceil of raw size / downsampling. The AND levels are the
  pyramid levels of the views at import; a missing level only costs time.
- A mask whose data is gone throws at its first use, naming view and path (looked for again every 2 s).
- Copies: `reduceSpimData2`, a view added to an existing XML, the attribute switch and the shear resave carry masks;
  splitting and the switch of an attribute with timepoints refuse a dataset with masks; new datasets start empty.
- Masks are not recorded in the parameter strings of detections, and points detected before a mask was set stay.
- Explorer: "Masks" (add the bounding box as an additive or subtractive box, import, list, remove).

**Not done.** Nothing with a display was tried (the popup, the import dialog and its macro keys, the dialog fallback);
cloud paths; no action-history entries for mask operations; an older MVR drops the section when it saves the XML;
masks in the thin-plate-spline fusion and in BigDataViewer. (Intensity matching, quality, PSFs: 16.7; the per-view
interface: 16.8; BigStitcher-Spark: 16.9.)

### 16.7 The per-view fusion interface on sheared views; masks in intensity matching, quality and PSFs

**Found on the way.** The per-view interface of step 1 (`BlkViews`) was written before the shear work, so its
consumers took the zero padding of a sheared canvas for data. Closed with `process/fusion/blk/ViewRegion`
(`BlkViews.region( data, view, factors, image, imageToTarget )`): the box that holds the usable data of a view and its
transform (the image for an ordinary view; the valid raw box of the level for a sheared one), which the mask, the
blending weight, the bounds and the "at least 1 inside, 0 outside" image take validity from.

- **Deconvolution input:** follows the valid region (0 in the padding and at the slanted faces). Three iterations end
  to end on synthetic sheared tiles against the same data as ordinary views given the same region and weights:
  correlation 0.9995 to 0.999999998. Settled here: a negative border is 0 on a sheared axis, so the weights ramp up from
  the slanted faces.
- **PSFs of sheared views** are extracted from the canvas at full resolution and are in canvas pixels; transforming
  them with the whole model of the view (leftover included) is right (within 0.02 of the peak; 0.06 to 0.075 without
  the leftover). Locations whose patch leaves the image of a sheared view or reaches into padding are left out.
  Assigning or averaging PSFs across views with a different leftover is refused.
- **Grouped detection preview:** bounding box from the extents, images from the regions.
- **Quality (FRC):** the fused quality image uses the regions; the measurement is refused for sheared views (13.3), in
  the plugin before any dialog.
- **Thin-plate-spline fusion** throws for sheared views (it was unreachable, since splitting refuses them).

**Masks in intensity matching** (section 10): the one place that asks for validity takes the masks of the dataset, so
a sample pair is used only if both pixels are valid in their views' masks, thresholds, backgrounds and medians ignore
masked pixels, and with the bleaching option on the masked pixels of earlier views have not bleached anything (matcher,
preview and fusion agree). No public signature changed. Measured on three synthetic tiles with a corrupted, masked
region: matched bit-identically to the clean tiles with the same mask; coefficients within 7.6e-4 of the clean ones
(28 to 97 % off without the mask).

**Masks in quality and PSFs:** quality is measured only at grid locations whose FFT squares are entirely valid; PSFs
use only points whose patch is valid.

**Masks in the per-view interface:** 16.8.

### 16.8 Masks in the per-view interface

`ViewRegion.of( ..., interpolation )` joins the mask of a view by the fusion's own code (`ViewMaskRegion`,
`TransformedMask`); mask, bounds and the "inside" image of such a region follow it.

- Settled here, following 9.1 (no blending towards a mask edge, and no hard step instead): a region with a mask has no
  blending weight (`BlkViews.blending` throws), so nothing can cut a ramp silently. **The deconvolution refuses views
  with masks**, before its dialog and in `ProcessInputImages.fuseGroups`: its per-view weights are blended ramps.
- The fused quality image of views with masks is the plain average inside the masks (it is the blended average
  otherwise); the grouped detection preview already ran through the affine fusion with masks and its fallback.
- Measured: the region's mask is exactly where the affine fusion takes the view (both interpolations, two levels);
  the preview is bit-identical to the affine fusion's plain average with the same masks; the quality image agrees
  within 3.7e-4.

### 16.9 BigStitcher-Spark as built (branch `shear-aniso_xy`, section 12.1)

| Part of 12.1 | State |
|---|---|
| `resave` | `--shearX` / `--shearY` / `--planeSpacing` (`<setups>=<value>`, repeatable), `--dropExistingContent`, through MVR's helpers; identical to the GUI's resave (XML and every pixel of every level). Carries masks. |
| `detect-interestpoints` | MVR's `openAndDownsampleDetailed`; the valid region (footprint and masks) goes to both detections; no task for blocks without a valid pixel; the quota counts valid pixels; prefetch asks for the raw cells below the canvas. `--medianFilter` is refused for sheared or masked views. |
| `fusion` | Views per block, prefetch and block planning from the extent; `-f DEEPEST_INSIDE_WINS`; the masks go to MVR's fusion; without `-f` the default blending falls back to the plain average for views with masks, an explicit blended type is an error; content-based types and the thin-plate-spline method refuse sheared views, the latter also datasets with masks. Pixel for pixel what MVR's fusion gives. |
| `fusion --masks` | Now `--coverageMasks` / `--coverageMaskOffset` (no alias); uses the extent and the views' masks. |
| `split-images` | Refuses sheared datasets and datasets with masks. |
| `filter-views` | Carries masks (it dropped them: it does not go through `reduceSpimData2`). |
| mask import | New command `import-masks`: import and assign (all views, per channel, per view), add additive / subtractive boxes (view pixels or a world box), remove, list. |
| `match-intensities`, `solve-intensities` | Run the steps of MVR's intensity pipeline (the same matches; coefficients within the solver's noise), for sheared views too; new `--bleachFactor` and `--maskedBleaching`, stored with the coefficients and read back by `fusion`. |
| `solver`, `screenshot` | Map-back, framing and display range from the extent. `screenshot` does not look at masks. |
| `stitching` | Refuses sheared views (12.2); ignores masks with a warning. |
| `clear-registrations`, `apply-transformation` | Work with the combined calibration entry; a mirroring transform applied first is refused for sheared views; removing the calibration of a sheared view warns. |
| `nonrigid-fusion` | Removed. |

The shaded jar merges the registry of view setup attributes (`META-INF/json/mpicbg.spim.data.generic.base.ViewSetupAttributeIo`).
Not done: cloud paths, a real-data run, LI / OTSU thresholds of the intensity matching, `embed-interestpoints` with
masks (it warns). The branch `origin/zarrv3-intensity-updates` of BigStitcher-Spark changes the same intensity
commands and will conflict with this work.

### 16.10 Left for a decision

1. **Detections near a slanted face.** On the synthetic tiles the detections are biased along z by the masked blur:
   DoG -0.22 px on average (up to 0.54) within 6 px of a slanted face, where only 18 of 74 beads are found at all,
   +0.11 (0.19) at 6 to 12 px, +0.03 at 12 to 20 px, nothing beyond; scale space +0.13 / +0.08 / +0.01; the same beads
   in ordinary tiles are within 0.005. The rejection only asks the 3x3x3 neighbourhood (8.1). Rejecting detections
   within the kernel's reach of the face would remove the bias and the points.
2. **Closest-pixel-wins on sheared tiles** misses the middle of the overlap for tiles side by side along the sheared
   axis and for tiles that continue each other along the scan (9.2, table): keep it selectable with the warning, or
   refuse it when sheared views are fused?
3. **"Deepest inside" on a shared outermost layer** (9.2): start the ramp half a pixel outside the box?
4. **The deconvolution with masks** is refused (16.8). The alternative is a hard cut of its weights at the mask.
5. **Quality (FRC) of sheared views** is refused (13.3), although the measurement inside valid squares exists
   (16.7); it would be biased by the leftover between planes.
6. **The exact pair test of the intensity matching** has no padding, the registration's has 1.5 px (16.5).
7. **Nominal shears of the Shroff stacks:** adjacent raw planes correlate best at 14.4 / 6.9 px per plane, the
   nominal values are 13.52 / 6.23 (16.4). The old registration shows no matching shear, so this was not followed up.
8. **BigStitcher-Spark:** `origin/zarrv3-intensity-updates` changes the intensity commands that 16.9 rebuilt.

### 16.11 The shear is specified like the calibration, not by the resave (2026-11-19)

Stephan resaved the Shroff views in the GUI (from raw TIFFs: define, fix the voxel sizes, resave with the shear in
the resave dialog). Two things came out of it.

**The pyramid.** The second level was (2,2,1), not (2,1,1) for View_A / View_B and (1,2,1) for View_C, whose pixels
are 2 times longer in y, respectively in x: BigDataViewer's rule (6.1). Levels per view and "x and y downsampled
separately" were built as two questions before the resave dialog and then taken out again (Stephan: "we need a new
approach"), because every level that the resave dialog suggests before it knows the shear is wrong for a sheared
volume ("we likely cannot downsample z as early as we may want"). They are "the next thing to address", once the shear
is known before the resave opens. What was built is kept as patches in `.claude/resave-pyramid-undone` of the
checkout (ignored by git; the rule: of two lateral
axes that are due, only the finer one while the pixels are more than sqrt(2) times longer in the other axis; levels
per kind of view = voxel size + shear; the writer with levels per view setup; `<view setups>=<levels>|...` for the
history and BigStitcher-Spark). Stephan's decisions for it, to be kept: two separate dialogs, since both cases occur
on their own, (1) views that call for different levels, asked first, (2) x/y, not asked if (1) is declined and no
single schedule fits all views; a dialog lists one line per distinct schedule, never per view, and names a voxel size
only if all views of the line have it.

**The decoupling.** Stephan: "I think we should decouple shear definition from re-saving (same as we decouple
calibration). ... a new right click entry below Specify Calibration called Specify Shear (and stand-alone plugin, and
BSS command Definedataset support). It specifies the shear for all selected views. The same dialog should be available
when defining a new dataset ... we add a dropdown "Dataset_shearing" with the options Not sheared (default), same
shear for all views, define shear per view. Calibration changes to get the same type of choices instead of just a
checkbox. Print a warning if different calibrations were read per file below the three voxelsize entries." Agreed in
the discussion: the wrapping loader accepts any loader as a single level (raw TIFFs); levels that do not fit a shear
are hidden with a warning, not a reason to stop; "Specify Calibration" can rebuild the calibration transformation;
per-view values are entered per group of views, never per view; the pyramid questions stay out for now. This
reverses 5.1 ("there is no separate define shear action") and builds 5.3 ("wrapping in place").

What is built:

- **`Specify_Shear`** (plugin "Specify Shear (stage-scanned views)", explorer entry "Specify Shear ..." below "Specify
  Calibration ..."): `specify( data, views, Specification )` makes the view setups of the views sheared as the dataset
  is. No image is rewritten: `ShearResave.shearedDataset` (new view setups with shear, raw size, canvas size and plane
  spacing; calibration with the leftover) around the loader the dataset has, wrapped by the `ShearViewerImgLoader`. The
  dataset that is given is not changed; the explorer takes the new one and Save keeps it.
  - Content of the unsheared images (interest points, PSFs, bounding boxes, stitching results of those views) is only
    left behind with `dropExistingContent`; the dialog lists it and asks, a macro needs `drop_existing_content`.
  - A view setup that is sheared already gets another shear by a re-round (`ShearValidation.reRound`, what "Validate
    Shear > Set a new shear" did; that action is gone from the validation dialog). A shear cannot be removed.
  - Datasets of split views or with a flat-field correction are refused (the shear comes first).
  - Dialogs: how the shear is entered (pixels per plane with an optional plane spacing; or stage step and angle, which
    also gives the plane spacing = the z voxel size), per angle if several angles are selected; the values; a
    confirmation with what it means. The selection is the "per view": other views, other values, another call.
  - Levels of the stored images that do not fit (`ShearGeometry.acceptsLevel`) are hidden by the loader;
    `Specify_Shear.hiddenLevels` names them in the log ("2 of 4 resolution levels ({2,2,2}, {4,4,4}) of view setups 0-1
    cannot be used ... Resave the dataset to rebuild them").
  - The action history records `specify-shear` with the shear per view setup.
- **The resave** no longer asks for a shear: its dialog proposes the levels for the views as they are (sheared ones
  with their late z join, `ShearPyramid.proposeMipmaps`), says how many views are sheared, and checks levels that are
  entered. `ParametersResaveN5Api.shear` still exists for callers without a dialog (BigStitcher-Spark's
  `resave --shearX`, tests); it is the same `shearedDataset`.
- **"Specify Calibration"** has the checkbox `Rebuild_the_calibration_transformations` (on by default; a macro that
  does not name it changes no transformation, as before): `Specify_Calibration.rebuildCalibrations` replaces the
  calibration (the oldest transformation) of every view of the dataset by voxel size / smallest voxel size of the
  dataset, for a sheared view with its leftover; all other transformations are kept as they are. All views, because a
  new smallest voxel size changes the calibration of all.
- **Define dataset (automatic loader)**: `Dataset_calibration` = "Use the calibration of the files" / "Same calibration
  for all views" (the three voxel size fields) / "Define calibration per view" (a second dialog with one row per
  distinct calibration the files have, in the order of the files, prefilled; not one row per view). The warning about
  different calibrations is below the voxel size fields. A macro with the old key `modify_voxel_size?` gets "same for
  all", as before. `Dataset_shearing` = "Not sheared" / "Same shear for all views" / "Define shear per view" (per
  angle; per view setup if there is one angle) with `Define_shear_as`; the values are asked once the views exist, and
  the shear is specified after the tiles are on their grid (its spacing follows the raw stacks) and before the angles
  are rotated. HDF5 cannot hold sheared views and is refused with a shear.
- **The loader wraps any image loader** (section 4 said: only viewer + multi-resolution loaders, "otherwise re-save
  first"): `ShearViewerImgLoader( BasicImgLoader, sequenceDescription )`. N5, OME-Zarr and HDF5 are used as before;
  any other loader (the Bio-Formats file-list loaders, the stack loaders, ...) is served as one level
  (`ShearBaseSetupImgLoader`), the canvas still filled lazily. A loader that takes an image size from the view setup
  must ask `WrappedImgLoaders.rawSize( setup )` (the raw stack of a sheared view setup, its own size is the canvas);
  the file-list, Z1, DHM, SimView and SmartSPIM loaders do, and a base that still reports the canvas is refused with a
  message that names the helper. Verified by running: `FileMapImgLoaderLOCI2`, `FileMapImgLoaderLOCI`,
  `StackImgLoaderIJ`; changed by reading only: Z1, DHM, SimView, SmartSPIM (no test data).
  `describeHiddenLevels` / `getHiddenMipmapResolutions` name the levels that are hidden. Legacy loaders cache the voxel
  size at first use, so the loader's own `getVoxelSize` can still say the old z after a shear with a plane spacing; the
  view setup has the right one.
- The explorer starts BigDataViewer by itself for a sheared dataset exactly when it did for the unsheared one (it looks
  below the loader of sheared views).
- Tests: `TestSpecifyShear` (specify, XML, resave afterwards, content, changing a shear, hidden levels, the dialogs by
  macro, the calibration rebuild); `TestDefineDatasetShear` (the two choices of the dataset definition on TIFF stacks,
  with the raw files loaded directly and re-saved in the same go); `TestShearRawLoader` (the loader on raw files: file
  list, stack loader, any loader; XML; resave; hidden levels); `TestShearResave.dialogByMacro` (the resave dialog
  without a shear).
