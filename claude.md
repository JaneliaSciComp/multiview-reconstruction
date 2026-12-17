# Multi-View Reconstruction — Project Notes

## Project Context

Multi-view reconstruction combines multiple images of the same specimen taken from different angles/positions/illuminations into a single 3D representation. This project focuses on microscopy data, particularly **SPIM (Selective Plane Illumination Microscopy)** / light-sheet microscopy.

### Core Concepts

#### Views and Timepoints
- **View**: A single image acquisition from a specific angle, position, or illumination direction
- **ViewId**: (timepoint, viewSetup) — identifies a specific view at a specific time
- **ViewSetup**: configuration/angle for a particular view
- **Timepoint**: time index in time-lapse acquisitions

#### Interest Points
- Distinctive features detected in each view (beads, nuclei, high-contrast structures)
- Used as landmarks to establish correspondences between views
- Each interest point has: **local coordinates** (within its view), **detection ID**, and **3D position** (x, y, z)

#### Correspondences
- A match between interest points in different views representing the same physical location
- Shared **correspondence ID** across views
- Essential for computing inter-view transformations
- The InterestPointExplorer GUI is for visual inspection of these matches

#### Coordinate Systems
- **Local**: per-view coordinate system
- **Global**: shared world coordinate system
- **Local-to-Global Transform**: `AffineTransform3D` between them
- **Registration**: the process of computing those transforms from correspondences

#### Reconstruction Workflow
1. **Detect** — find features in each view
2. **Match** — find correspondences between views
3. **Register** — compute transformations to align views
4. **Fuse** — combine aligned views into a single high-quality image

### Technologies
- **ImgLib2** — N-D image processing
- **BigDataViewer (BDV)** — interactive volumetric viewer
- **SPIM Data** — XML-based multi-view dataset format
- **N5 / Zarr** — chunked, compressed n-D array storage
- **Fiji/ImageJ** — plugin host
- Java 21, Maven (`mvn compile`)

### Package Layout
- `net.preibisch.mvrecon.fiji.spimdata.interestpoints` — core IP data structures
- `net.preibisch.mvrecon.fiji.spimdata.explorer.interestpoint` — IP GUI
- `net.preibisch.mvrecon.process.interestpointregistration` — registration
- `net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation` — pairwise setup, subsets
- `net.preibisch.mvrecon.process.splitting` — oct-tree image splitting

### Interest Point Storage (Zarr v3 store, 2026-10)

All interest points of a dataset live in `interestpoints.zarr` next to the XML, one self-contained group per (label, timepoint):
- `InterestPointsZarr extends InterestPoints`: one per (view, label), what the XML and all callers use (`InterestPoints.newInstance`,
  `instantiatefromXML`; the XML text stays `tpId_X_viewSetupId_Y/label`). `VirtualFilteredInterestPoints` (a filtered label) extends it.
- `InterestPointsZarrStore`: one per dataset dir (`InterestPointsZarrStore.get( baseDir )`): groups, staging, commit, chunk cache.
- `InterestPointsN5` is static-only: the N5 layout (`interestpoints.n5/tpId_X_viewSetupId_Y/label`) that BigStitcher-Spark's
  temporary block lists and test fixtures still use; `InterestPointsN5ToZarr` reads unconverted N5 entries (read-only fallback
  of the handles), moves the entries of selected views into the store (`legacyLabels` / `legacyLists` / `moveIntoStore`: the
  ViewSetup Explorer's right-click menu Filter/Manage Interest Points > "Resave as ZARR store", multi-threaded, one (label,
  timepoint) group per batch and commit, grayed out when the selected views have nothing old, "ALL labels" when several;
  the N5 is kept) and converts a dataset (`java -cp <fat jar> ...interestpoints.InterestPointsN5ToZarr <dataset.xml>`, which
  verifies and deletes the N5). The XML save moves nothing by itself (Stephan, 2026-10-26: an explicit action, not a side effect).
  Old labels (points without response/sigma/intensity, NaN) are detected again via Filter/Manage Interest Points > "Re-detect
  interest points with attributes" (`fiji.plugin.interestpointdetection.StoredDetectionParameters.parse/preset`: the label's
  parameters string sets the static defaults of the detection dialog, label included via `presetLabel`, and the detection
  replaces the label; otherwise the dialog suggests a label none of the selected views has, `Interest_Point_Detection.suggestLabel`:
  beads, beads2, beads3, a trailing number increased; Stephan, 2026-10-27).
  The Interest Point Explorer's right-click "Set detection parameters as defaults" (2026-11-11, `InterestPointExplorerPanel.setDetectionDefaults`
  → `StoredDetectionParameters.presetAsDefaults`) is the same preset without a detection: the label default is left alone (the dialog
  suggests a new label, Stephan), a noise-floor threshold is preset as the fixed stored `t` (same detections, Stephan), a filtered label
  uses its base's string, and the log lists what the string lacked (`StoredDetectionParameters.missing`) and what was preset differently.
  `preset` also sets `DifferenceOfGUI.defaultSameMinMax = false` (never stored; a computed common range is the stored range).
  Since 2026-10-27 the strings also record `localization=`, `groupTiles=`, `groupIllums=`, `thresholdType=` (+ `noiseFactor=`),
  built in `DifferenceOfGUI.commonParameters()`; a stored grouping wins over the explorer's when a label is detected again. A
  string without `anisotropy=` is preset with what its detection used (`effectiveAnisotropy`: downsampleXY / downsampleZ for the
  old and the Spark DoG, the calibration ratio for the early scale space), not the dialog's estimate.
  BigStitcher-Spark's branch `scalespace-pr108` (commit 484b16a of 2026-10-24 plus 2026-10-27) runs on the store: detection
  tasks `stagePoints`, split-images tasks `saveStaged`, the driver's XML save commits (`InterestPointTools.addInterestPointEntries`
  registers a detected label, after `removeReferences` for an existing one), matching commits through
  `saveInterestPointsInParallel`, clear-interestpoints deletes through the lists; its per-block scratch stays an N5 group
  `interestpoints.n5/spark_tmp_*` and the container is removed when it holds nothing else; its "(Spark)" strings carry the
  `commonParameters()` tail. Build it against `mvn install -DskipTests` of this repo (main + tests jar).
  "Only in regions overlapping other views" (2026-10-27, `process.interestpointdetection.OverlappingRegions`): a checkbox of the
  detection dialog; partners = one view per other selected volume (tile, angle) of the same timepoint, the view's own channel
  preferred, whose boxes intersect; regions inside another are dropped (a neighbour tile gives one strip, not one per channel);
  the detection cells are no larger than the region (`OverlappingRegions.cellSize`, same result, a thin strip costs no whole cells);
  one detection call per region (DoG: region + 1 px, the view's intensity range once; scale space: whole image as imageInterval),
  the lists combined at 0.5 px (`combine`, new ids). `InterestPointParameters.regions` null = whole view, unchanged. Key
  `overlappingOnly=` in the strings, `overlappingOnly`/`onlyCompareOverlapTiles` in the history; BigStitcher-Spark calls the same statics.

```
interestpoints.zarr/zarr.json            root: interestpoints = "2.0.0"
<label>/tp<T>/zarr.json                  group: label, timepoint, generation K          (label percent-encoded for the file system)
<label>/tp<T>/gK/points   FLOAT32 [6, N]  x, y, z, response, sigma, intensity (NaN = unknown), all setups in setup order
<label>/tp<T>/gK/id       INT32   [1, N]
<label>/tp<T>/gK/corr     INT32   [3, M]  own detection, partner detection, consensus set; per setup, grouped by partner
<label>/tp<T>/gK/entries  INT64   [6, E]  setup, kind (0 plain, 1 filtered), points offset, count, corr offset, count
<label>/tp<T>/gK/partners INT64   [6, P]  setup, partner tp, setup, label id (attr partnerLabels), offset, count
<label>/tp<T>/gK/moments  FLOAT64 [28,P] per partner row: n, mean, scatter of the matched local positions (NaN = unknown)
staging/<millis>_<nanos>_<rnd>.stage     one per Spark task, folded in by the next commit
<label>/tp<T>/arrays/<name>/gK/...       the embeddings of the label, one table per array for all setups (see below)
```
Sharded arrays, raw + crc32c, 65,536 rows per inner chunk, 1,048,576 per shard (statics `defaultChunkRows/defaultShardRows`,
a group keeps its grid). Zarr order reverses the dimensions (`[6, N]` appears as shape `[N, 6]`). Positions are float32 (local
full-resolution pixels, exact to ~0.004 px at 32k px); `Point.l` stays double in memory.

**Writing.** The XML save (`XmlIoSpimData2.saveInterestPointsInParallel`) opens a batch, the lists stage in memory, one `commit()`
writes every (label, timepoint) that changed: new arrays `gK+1` (kept entries copied chunk by chunk, staged ones appended), the
flip of the group's `generation` under a lock file after re-reading the generation (a commit always starts from the generation on
disk, so a JVM that staged earlier merges onto others' commits; a commit that lands inside another's write window is refused, nothing
overwritten, the changes stay staged), then `gK` is deleted. No append, no compaction: a commit costs the (label, timepoint), never the dataset. Each
(view, label) owns its correspondence list (a symmetric match is stored twice), as in the N5 layout. Spark executors never
commit: `InterestPointsZarr.saveStaged( lists )` / `stagePoints(...)` write one staging file per task, the driver's XML save
folds them. Deletes (`deleteInterestPoints` = the whole entry) are staged until the next commit; a group without entries is removed.
Entries still in `interestpoints.n5` stay there across saves (a save stages only modified lists; changed correspondences of such
an entry pull its points along in the commit); "Resave as ZARR store" or the command-line conversion moves them unchanged, NaN
attributes included. `InterestPointsZarrStore.missingEntries( keys )` is the batched "is it in the store" lookup: never call
`hasEntry` per key over many keys, it relists the staging directory and re-reads the group's generation for every key it lacks.

**Text-file labels (the layout before N5, re-added read-only 2026-10-31).** XML text `interestpoints/<name>` (any name, e.g.
`interestpoints/new_tpId_0_viewSetupId_0.things`; view and label are the XML attributes), files `<name>.ip.txt` (`id x y z`,
no attributes) and `<name>.corr.txt` (missing until matched = empty list). `InterestPointsTextFiles` reads them (static, via
KeyValueAccess); `XmlIoViewInterestPoints` creates an `InterestPointsZarr( baseDir, viewId, label, textFile )` through
`InterestPoints.instantiatefromXML( baseDir, text, viewId, label, base, filter )`, a "text-backed" handle: reads store → N5 →
text files, `getXMLRepresentation()` is the file name while text-backed and `tpId_X_viewSetupId_Y/label` once the entry is
in the store. Nothing is ever written as text and the files are never deleted. A text-backed list that changed saves points
AND correspondences together (`saveTextBacked`, also in `saveStaged`: the commit can pull the points of an unconverted label
only from the N5 by key, text files have any name); an unchanged one is not touched by a save (Stephan, 2026-10-31: the same
explicit-migration policy as for N5). `XmlIoSpimData2.saveInterestPointsInParallel` ends with one batched
`InterestPointsZarr.updateTextBacked` (entries another JVM moved). "Resave as ZARR store" lists and moves text labels too
(`legacyLists` keeps text-backed candidates without an N5 container, `InterestPointsN5ToZarr.read( list )`); the command-line
`convert` is N5-only. Test `TestInterestPointStorage.testTextFileLabels`.

**Reading.** staged → staging file → the group's index (cached per JVM, its generation compared with the disk at most every
`generationCheckMillis` = 2 s, so a group another JVM rewrote is picked up; a missing chunk triggers one reload). An XML entry
with data in neither the store nor the N5 throws; a plain list stored under a filtered label's name, or the other way round,
throws. Decoded chunks are cached per store, bounded by `chunkCacheBytes` (256 MB, `-Dmvr.interestpoints.cacheBytes=0` = off);
it matters on Spark executors whose tasks re-create their lists, not in Fiji.

**Interest points the XML lists without data (`MissingInterestPoints`, 2026-11-14).** An XML that outlived its containers, or the
entries of some views (Stephan's `SparkTest/IP`: `beads` in all 7 views, no `interestpoints.n5`, no generation in the store):
every read throws ("No ... are stored for ... although the XML lists the label"). Stephan: it must not crash, but offer to remove
the detections from the XML or to detect them again with the recorded parameters preset.
- Found without reading: `InterestPointsZarr.withoutData( lists )` (nothing in memory, then one `missingEntries` per store, and
  only for the keys it lacks `InterestPointsN5ToZarr.contains` / `InterestPointsTextFiles.exists`); `MissingInterestPoints.find(
  vip, views, labels )` gives label → views (a filtered label is looked at with the labels it filters), `describe` the log lines,
  `remove( data, entries )` takes them out of the dataset in memory: the label, its filtered labels, the correspondences of ALL
  other lists that point to them (`CorrespondenceTools.removeCorrespondencesTo`: the entry's own correspondences are gone, so the
  other lists are looked at, through `getCorrespondingViews()` = the store's partner index, no read unless they point there; a
  re-detection gives new ids, so stale references would name other points), and the history of a label that is gone everywhere.
  `removeCorrespondencesForViewLabel` falls back to that for an entry without data, so the explorer's Delete and a detection that
  overwrites the label (`removeReferences`) work on it too. Nothing is written until the XML is saved.
- GUI: `explorer.interestpoint.MissingInterestPointsDialog`: `check( data, views, labels, panel, operation )` logs and returns
  false if something is missing, and with an explorer panel, a display and no macro asks per label (`offer`): "Re-detect ..."
  (`StoredDetectionParameters.preset` + `DetectInterestPointsPopup.detect`, only if the recorded string is a detection),
  "Remove from XML", "Not now". Callers: the Interest Point Explorer (its table is painted from `getValueAt`, where the unguarded
  counts of `#Corresponding`/`#Correspondences` threw on the EDT: all counts go through `count( label, supplier )`, a failed
  label is not read again until the selection or the data changes, its cells read "missing" / "no data stored", the panel asks
  once per label via `invokeLater`, right-click "Fix missing interest points ..." asks again), `EmbedInterestPointsPopup` (before
  the save), `Interest_Point_Registration.register` (after the basic dialog; `currentPanel` is set by `RegisterInterestPointsPopup`
  as `Interest_Point_Detection.currentPanel`; plugin and macro: log only). "Re-detect interest points with attributes" lists such
  a label as "(no points stored)".
- `Embed_Interest_Points.embed` returns false for a label without data, and an embedding that fails (e.g. a label without detection
  parameters) removes the array it created if it got no rows; `InterestPointArrays.namesByLabel` names only arrays with rows (the
  two failed attempts of 2026-11-14 left empty `rotation-invariant` arrays that counted as "[1 embedding]"), and the Interest Point
  Explorer's `withArrays` skips them as well (it had shown `thinned-out` with "embedding 'rotation-invariant' 64-D (0/7 views)" while
  the registration dialog showed no embeddings, Stephan 2026-11-14: one rule for both, an array without rows is no embedding).
  `thinned-out` itself could not be embedded then: its string "thinned-out 'nuclei', kept range ..." is no detection (since
  2026-11-16 the detection of a derived label's points is looked up, see "Embedding a label that was derived from another one").
- The store's commit does not remove a group directory that only holds `arrays/` (no generation): the arrays may belong to points
  that are still in the N5, so the leftover `beads/tp0/arrays` of such a dataset stays.
- Tests `TestMissingInterestPoints` (XML copied without its store; one view's entry removed from the store; the table model without
  a panel; embedding; the registration run by a macro).

**Embeddings in memory until Save, and dropped when their points go (2026-11-14).** Stephan: writing the rows as they are computed
"is not clean", they are to be held in memory like the interest points until Save is clicked; a re-detection deletes the old
embeddings ("simple and clean"), and the stale ones go from disk with the Save.
- `StagedInterestPointArrays`, one per `InterestPointsZarrStore` (`store.stagedArrays`): arrays defined here (new, kept for the
  same model, or `replace` another model's) with the rows per setup; arrays removed as a whole; per (label, timepoint) the setups
  whose rows go from every array of the group. Every reader of `InterestPointArrays` (`attributes`, `list`, `rows`, `read` and so
  `vectors`, `names`, `namesByLabel`) lays it over the store, so the explorer's column, the registration dialog and the matcher
  work on embeddings that are not saved yet. Rows computed after a removal are kept (`rows` wins over the group's removed setups).
- Written by `InterestPointArrays.commit( store )` (`flush` until the layout below), called from
  `XmlIoSpimData2.saveInterestPointsInParallel` after the commit of the points (NOT from `store.commit()`: "Resave as ZARR store"
  commits too and must not write embeddings or delete rows of points that are not saved). An array defined without rows is not
  created; `store.ensureContainer()` for a dataset whose points are all in the N5. Kept and written again by the next save if
  writing fails. The stores of lists with another base path are committed as well.
- Staging API: `stageArray( ..., replace )` (returns whether nothing was held before), `stageSetup`, `stageRemove`, `forgetStaged`,
  `stageRemoveRows`, `hasStaged`; `InterestPointEmbedding.stageArray` / `stage` are `prepareArray` / `write` in memory, used by
  `Embed_Interest_Points.embed` (GUI and plugin; a failed embedding takes its definition back). `prepareArray` / `write` /
  `createArray` / `writeSetup` / `remove` are for a writer without shared memory (BigStitcher-Spark's tasks), see the layout below.
- Rows are dropped in two places, both explicit: `InterestPointTools.removeReferences` (a label is overwritten: GUI detection,
  filter dialogs, BigStitcher-Spark's driver; the log names the embeddings) and `InterestPointsZarrStore.remove( key )` (an
  entry is deleted). NOT in `setInterestPoints`: tried, a list that gets points and then has an array written directly without
  a dataset save in between (tests, pcmatch-style writers) had its rows hidden by the stale mark. Tools that put new points
  under an existing label without `removeReferences` (thin-out and the like) therefore leave stale rows, as they leave stale
  correspondences; the count check still refuses them.
- Memory: a 64-D model holds about 260 bytes per point until the save. Not saved = gone, like unsaved points.
- Test `TestInterestPointEmbedding.embeddingsAreSavedWithTheDataset`. BigStitcher-Spark: its driver's XML save commits what
  `removeReferences` staged.

**Embeddings as one table per array, written like the points (2026-11-14, late).** Stephan: "we should save embeddings the same
way we save interestpoints, sharding across views." Until then every view was an array of its own (`setup<S>/{id, values}`,
pcmatch's layout), sharded with 65,536 rows per inner chunk and no compression, so each view took at least one whole chunk on
disk whatever its rows (16.7 MB for 64-D: 114 MB per array for the 7 views / 4,905 points of `SparkTest/IP`, 169 KB of vectors
per view), and that padding was the time of a save (32 ms per view; 2,000 views x 300 points: 65 s and about 34 GB; written in
parallel 21 s; with chunks sized to the rows 10 s, parallel or not).
```
<label>/tp<T>/arrays/<name>/zarr.json           columns D, dtype float32, meta, layout, generation K
<label>/tp<T>/arrays/<name>/gK/values   FLOAT32 [D, N]  the rows of all setups, in setup order
<label>/tp<T>/arrays/<name>/gK/id       INT32   [1, N]  the ids of the points the rows belong to
<label>/tp<T>/arrays/<name>/gK/entries  INT64   [3, E]  setup, offset, count
staging/<millis>_<nanos>_<rnd>.rows             the rows of one setup written directly (a Spark task), folded in by the next commit
<label>/tp<T>/arrays/<name>/setup<S>/{id, values}   tables per setup: pcmatch's layout and Java's until 2026-11-14, read only
```
- `InterestPointArraysOnDisk`, one per store (`store.arraysOnDisk`): layout, staging files, commit. Sharded, raw + crc32c, 4,096
  rows per inner chunk and 65,536 per shard (`InterestPointArrays.defaultChunkRows/defaultShardRows`: 1 MB / 16.7 MB at 64-D; an
  array keeps its grid; smaller than the points' grid because a row is about ten points and the last chunk is stored whole).
- The commit is the points' commit, per array (`InterestPointArrays.commit( store )`, called by the dataset save): the arrays
  changed in memory, those with staging files, and every array of a (label, timepoint) with removed setups; `gK+1` from the kept
  entries of `gK` (copied as contiguous ranges, in pieces of 8 chunks), the rows in memory and the latest staging file per setup;
  the flip of `generation` in the array's `zarr.json` under `commit.lock` after re-reading it (a commit that another process
  overtook is refused, its new generation removed, everything stays held); then `gK`, the folded staging files and the tables per
  setup that were replaced or are stale are deleted. An array left without rows is removed; staging files of an array that no
  longer exists are dropped. It reuses the store's `ArrayWriter`, `arrayAttrs`, `writeLongs` / `readLongs`, `readAttributes`.
- Reading a setup: rows in memory, else nothing if the view or the array is marked in memory, else the latest staging file, else
  the tables of the setup, else its entry of the generation. A fresh N5 reader per read; the generation is read from the array's
  `zarr.json` every time and only the index of a generation (immutable) is kept per JVM; no chunk cache; the staging directory is
  listed at most every `generationCheckMillis`; a read that a commit overtakes is repeated once.
- Tables per setup are never written (except fixtures, `writeSetupTables`) and a save does not move them (the explicit-migration
  rule, as for N5 points): they stay until the setup's rows are written anew or go stale. Where a setup has tables and an entry,
  the tables are its rows (a commit that writes a setup deletes its tables, so tables can only be newer: another writer's).
  There is no action that moves the old tables and none is planned (Stephan, 2026-11-14: it is early, not many embeddings are
  around); computing the embeddings again is what compacts an old array.
- Direct writers (no shared memory with the JVM that saves): `createArray` writes the array's `zarr.json`, `writeSetup` one
  staging file that every reader takes as the setup's rows at once, `remove` deletes directly (staging files included).
  BigStitcher-Spark's `embed-interestpoints` needed no change: `prepareArray` on the driver, `write` in the tasks, the driver's
  XML save commits. Its `TestInterestPointEmbedding` and `TestEmbeddings` pass (2026-11-14: its compiled test classes run on
  this repo's classes, not rebuilt or installed).
- A view marked stale in memory hides and removes everything the store holds for it, staging files written after the mark
  included; only rows staged in memory afterwards are kept.
- pcmatch: Java reads what pcmatch writes; pcmatch cannot read an array Java wrote until it knows `gK` + `entries`, and what
  its reader does with these extra children of an array was not checked.
- Measured (64-D, local SSD, 8 threads): 2,000 views x 300 points: commit from memory 0.2-0.4 s and 156 MB; one view again +
  commit 0.3 s; 2,000 staging files written in parallel 0.8 s + commit 1.0 s; reading all views back 2.4 s; 50 views x 100,000
  points: 1.3-1.5 s, 1.3 GB. Copy of `SparkTest/IP`: `rotation-invariant` 119 MB -> 2.1 MB after computing it again + Save (53 ms),
  the vectors identical to those of the old tables; `local-embedding` (stale, untouched) stays as 7 tables.
- Tests `TestInterestPointArrays` (`writeArray` = `createArray` + `writeSetup` + commit with 4 rows per chunk;
  `rowsWrittenDirectlyAreCommitted`, `keptRowsAreCopied`, `tablesPerSetupAreReadAndReplaced`, `rowsOfReplacedPointsGoWithTheCommit`),
  `TestInterestPointEmbedding.embeddingsAreSavedWithTheDataset` (`InterestPointArrays.rowsInStore` = what the store holds).

**Embedding a label that was derived from another one (`DetectionOrigin`, 2026-11-16).** Stephan embedded `thinned-out` and
got "has no DoG detection parameters ... A filtered label is embedded through its base label": "why can't it infer the
necessary parameters recursively from its parent(s)?" A thinned-out label is no filtered label (`VirtualFilteredInterestPoints`,
followed to its base since the beginning) but a plain label with copies of the points (positions and attributes kept,
`InterestPoint.derive`); only its parameters string says where they came from. `fiji.plugin.interestpointdetection.DetectionOrigin`
finds the detection of such points, from two sources:
- **Recorded in the label (Stephan agreed, 2026-11-16).** The tools that make a label from the points of another one write
  the detection of the points behind what they say: `thinned-out 'nuclei', kept range from 0.0 to 25.0 | detection: DOG s=...`
  (`DetectionOrigin.DETECTION` = " | detection: ", `derivedParameters( lists, sourceLabel, description )`, called before the
  new label is added to the view): `ThinOut`, `RelativeThinOut`, `InteractiveProjections` ("manually removed detections from
  'X'"), `CreateInterestPointsFromCorrespondences` ("correspondences from 'X'"), `InterestPointTools.addFilteredInterestPointsCopy`
  ("filtered from 'X': ... (copied)", set per view after `addInterestPoints`). The label then does not depend on what
  happens to its source (detected again, removed). What is recorded is `detection( lists, source )`: the source's own
  recorded detection, its detection string, or what its chain leads to if that verifies (below); nothing if the points
  were not detected or their detection is not known, the string is then as before. A filtered label records nothing, it
  follows its base as it is. `description( s )` / `recordedDetection( s )` split such a string.
- **By name, for labels made before.** `sourceLabel( parameters )` is the label the description names; `of( lists, label )`
  follows a label within its view (a filtered label to its base; a label that records a detection ends the chain; one that
  names a label leads there, `byName`) to a label that does neither: `DetectionOrigin( label, parameters, derived, byName )`,
  `chain()` = "'thinned-out' <- 'nuclei'"; it throws for a label on the way that the view lacks and for a circle. A name is
  not a detection, so parameters found `byName` only count while every point of the label is a point of the label the
  chain ends in (`pointsAmong`, positions as float32, whatever happened to the labels in between): `detection()` gives null
  otherwise, `InterestPointEmbedding.checkDerived` refuses with the counts and both sigmas. Needed at once: `thinned-out`
  of `SparkTest/IP` (6,039 points, sigma attribute 3.869 px) was thinned out on 2026-11-01 from a `nuclei` detected with
  s=1.93 at downsampling 2, and `nuclei` was detected again on 2026-11-14 with s=1.36 at downsampling 4 (4,905 points,
  5.458 px): none of its points is a point of `nuclei` now, and following the name alone sampled the cubes at 5.458 px
  without a word (the first version did). That label stays refused: the parameters of its detection are recorded nowhere.
- `InterestPointEmbedding.prepare` takes the `DetectionScale` from `DetectionOrigin.of( lists, base ).parameters()` and checks
  only if `byName`. The label is embedded itself (its points, rows under its name), so a point gets the vector it has as a
  point of the detected label: verified on a copy of `SparkTest/IP` with a label thinned out from today's `nuclei` (4,665
  points, vectors identical to the stored ones of `nuclei`, max difference 0.0).
- A derived label is no detection for the rest: `StoredDetectionParameters.parse` is null for it (first token), so it is not
  offered by "Re-detect interest points with attributes" and "Set detection parameters as defaults" still says it has none
  (it follows filtered labels only; could use `recordedDetection` now, not done). One side effect: `Filter_Detections.thresholdOf`
  (the threshold ramp's preset) finds the `t=` of the recorded detection in such a label, where it found none before.
- BigStitcher-Spark's `embed-interestpoints` gets it through `InterestPointEmbedding.embedView` once built against this; it
  has no deriving tools of its own.
- Test `TestInterestPointEmbedding.derivedLabelsUseTheDetectionOfTheirPoints` (the real `ThinOut` and filtered copy, labels
  as made before, a mix, the source detected again / removed, tools run on stale or undetected labels, gone, a circle, save
  and load), `TestInterestPointStorage.testFilteredLabelCopy`.

**Remove embeddings (Interest Point Explorer, 2026-11-16).** Stephan: right-click > "Remove embeddings" > the ones that exist
and ALL, deleted from disk only when Save is clicked. It acts on the selected views, as "Delete" in the same menu (Stephan
approved the plan that said so): the rows of these views go from the chosen array, the other views keep theirs (all views
selected then read "(4/7 views)"; only the views without rows selected read "(0/1 views)" and the submenu is gray), and an
array no view has rows for is removed by the save.
- Staging: `StagedArray.removedSetups` (per array; the group's `removedSetups` are every array's, for replaced points),
  `StagedInterestPointArrays.removeRows( label, tp, name, setups )`, `storeRowsCount` is false for them, the commit passes
  the union of both sets to `commitArray` as `stale`. `InterestPointArrays.stageRemoveRows( baseDir, label, tp, name, setups )`
  returns the setups that had rows; `viewsWithRows( vip, views, label )` = array name → the views with rows (what the
  submenu lists; a filtered label has its base's; a stale array counts).
- `InterestPointTools.removeEmbeddings( data, views, label, names )` (null = all) is the operation, GUI-free: per (store,
  base label, timepoint), the log, and the history: once no view of the dataset has rows of the array for the base label
  (`viewsWithRows` over all views), `ActionHistory.removeEmbeddings( labels, arrayName )` drops the `embed-interestpoints`
  records of that array (label = the base or a label that filters it; `ActionHistory.EMBED_INTERESTPOINTS`, which
  `Embed_Interest_Points.ACTION_ID` now is). All or nothing, not per view as `removeRegistrationsForViews`: only
  `register-interestpoints` records get their views back when the XML is loaded (`XmlIoActionHistory.actionFromXml`), an
  embedding record that was loaded lists none, so it cannot be narrowed (first written per view, which passed the tests
  on records made in the session and did nothing on the copy of `SparkTest/IP`). A record whose views partly lost the
  embedding therefore still names all of them.
- GUI: `InterestPointExplorerPanel.fillRemoveEmbeddings()` / `removeEmbeddings( names )`, for all selected rows; ALL only
  when there are several (as "Resave as ZARR store"); no confirmation (Delete has none). The submenu is filled by
  `invokeLater` from `popupMenuWillBecomeVisible`: the look and feel shows a component popup from an AWT event listener,
  i.e. before the table's own mouse listener has selected the row under the mouse (`selectRowForPopup`), so anything in
  the popup that depends on the selected row cannot be computed in `popupMenuWillBecomeVisible` itself.
- Tests: `TestInterestPointArrays.rowsOfOneArrayAreRemovedWithTheCommit`, `TestInterestPointEmbedding.embeddingsAreRemovedForTheGivenViews`
  and `.removeEmbeddingsMenuOfTheExplorer`, which builds the real `InterestPointExplorerPanel` without a window: a stub
  `FilteredAndGroupedExplorer` + `FilteredAndGroupedExplorerPanel` (nine empty methods; the class sets `IOFunctions.printIJLog`
  and `currentInstance`, the test puts both back) and calls the listeners of the menu entries. A filtered label that is
  saved needs `setParameters` (the XML writer refuses a null attribute, and the XML of the save that failed there could
  not be parsed afterwards: "Premature end of file").
- Copy of `SparkTest/IP` (2026-11-16): `local-embedding` removed for two views + Save: their two tables per setup go
  (243.9 -> 209.8 MB), the other five stay as tables; ALL for all views + Save: both arrays gone, 5.3 MB, the 4,905 points
  untouched, the `rotation-invariant` record gone from the history.

**Per-point arrays and matching on them (embeddings, 2026-10-29).** A writer may keep rows about the store's points next to the
generations, keyed by point id: `<label>/tp<T>/arrays/<name>/zarr.json` (`columns` D, `dtype` float32, the writer's `meta` with
`model.fingerprint`) and `setup<S>/{id, values}` (int32 [N, 1], float32 [N, D]; pcmatch's `embed` writes one 64-D unit vector
per point as `embedding` (named `descriptor` until 2026-10-29); further tables in `setup<S>` are ignored, pcmatch wrote a `loc` table until 2026-10-29; these tables per setup are pcmatch's layout, Java writes one table per array since 2026-11-14, see above). Read by
`InterestPointArrays` (`attributes`, `read`, `join`, `vectors( lists, label, name )`): a filtered label reads its base
label's rows; rows are joined by id, and the array must have exactly one row per point of the (base) label in the view (another
number of rows, or a point without a row = the label was detected again and the ids name other points: the view fails with "run
pcmatch embed again"; no positions are compared, Stephan's decision of 2026-10-29: a re-detection changes the number of points;
the count is the base label's, so pcmatch embeds all points of the base even when asked for a filtered label); a NaN row = no
vector. A fresh N5 reader per read (pcmatch swaps a setup's tables in place). A commit of the points leaves `arrays/` alone, removing the label removes it with its timepoint
group. The matcher on these rows is `pairwise.methods.embeddings.EmbeddingsMatcher` (KD-tree radius query in the registered frame,
inclusive at the radius, so the tree is asked for `Math.nextUp( radius )` and the squared distance tested; one cosine per pair
accumulated in double; a single neighbour is a candidate if cos > smin (the minimal cosine similarity, 0.3 by default; a dialog slider and `--minSimilarity` since 2026-10-29 late); otherwise best/second: candidate if cos > smin and
(1 - best) < ratio x (1 - second), ratio 0.85; one candidate per point of A at most, direction matters) wrapped by
`EmbeddingsPairwise( rp, EmbeddingsParameters( model, searchRadius, ratio, smin, arrayName ), viewInterestPoints )`: it reads the
vectors through the labels' handles (the count check needs the base label's points; note that the lists a matcher gets carry
the registered coordinates, `applyTransformation` derives a point whose `getL()` is global), checks that both views' arrays have one width and one `model.fingerprint`, drops
points without a vector, skips the pair when fewer than max(model, RANSAC) min matches of either view have a partner within the
radius, then RANSAC as BigStitcher-Spark's LOAD_CANDIDATES. GUI: `EmbeddingsGUI` ("Embedding Cosine Similarity", until 2026-10-31 "Embeddings (stored per-point vectors, pcmatch)"; since 2026-10-31 the registration dialog's default algorithm when the selected views have stored embeddings and none was chosen yet in the session, `Interest_Point_Registration.defaultAlgorithm` -1 = none yet, `EmbeddingsGUI.hasEmbeddings`; since 2026-11-14 the dialog's label choice
shows " [N embeddings]" after every label with stored embeddings (N = its per-point arrays in the selected views, a filtered label
its base's, `InterestPointArrays.namesByLabel` → `numEmbeddings` / `withEmbeddings`; an array counts whether or not it covers the
views, `prepareQuery` checks that), the suggested matcher comes with the first complete label that has embeddings (`labelDefault`;
a label remembered from elsewhere gives way), and `defaultAlgorithm` / `defaultLabel` are only set when the dialog is confirmed, so
the suggestion follows the data until then. Choice texts are what macros record and what ImageJ compares (no match = "not a valid
choice" and the default in Fiji, silently the first entry in headless Fiji), so a macro gets the labels without the note
(`interest_points=beads` goes on working) and a recorded "beads [2 embeddings]" is mapped to its label (`itemsForMacro`, `labelOf`;
test `TestInterestPointEmbedding.registrationDialogByMacro` runs ImageJ's dialog in a "Run$_" thread); also since 2026-10-31 `PairwiseGUI.prepareQuery` returns a boolean and the registration stops before its parameter dialog when it is false: `EmbeddingsGUI.prepareQuery` offers only the arrays that hold one row per point of the (base) label in EVERY selected view, and if none does it lists the views with missing or stale rows in the log and returns false, Stephan: a dialog that cannot be completed is confusing:
model, "Limit search radius" + radius (off by default, Stephan: it works great without; 500 px when on, as the geometric descriptor dialog; off = every point of the other view is a possible partner, `Double.POSITIVE_INFINITY`, no KD-tree), ratio, a choice of the stored embeddings the selected labels have (`PairwiseGUI.prepareQuery` runs before
`addQuery` with the views and labels, `InterestPointArrays.names`; none = the dialog cannot be completed), RANSAC; grouped views
refused); Spark `match-interestpoints -m EMBEDDINGS [--searchRadius R] [--descriptorRatio 0.85] [--arrayName x]` (no radius = no limit,
as for PRECISE_TRANSLATION; `--arrayName` only when the labels have several arrays, the one array they have is used otherwise: it is the registration's uncertainty, about 20 px
for a well pre-registered dataset, 300-500 for large translations); the action history maps `searchRadius`, `descriptorRatio` and
`arrayName` (`ActionToSparkCli`). Verified 2026-10-29 against pcmatch's reference candidates on
`~/Documents/pcmatch_data/ds1_java_matching` (1,825 at R = 20, 3,769 at R = 300, id for id over the 11 pairs) and the embryo pair of
`embryo_detect` (filtered label `ss-iso_r0.008`, rows under the base `ss-iso`, points still in the N5: 60,341 candidates at R = 500,
none stale; reading 0.2 s, matching 6-8 s, RANSAC 190 s at 10,000 iterations on 60k candidates). Tests: `TestInterestPointArrays`,
`TestEmbeddingsMatcher`, `TestEmbeddingsPairwise`; BigStitcher-Spark `TestEmbeddings`.

**Computing the embeddings in Java (`process.interestpointembedding`, 2026-10-30).** What `pcmatch embed` does, in MVR: "Embed
Interest Points (ONNX model) ..." of the ViewSetup Explorer (Processing, directly below "Detect Interest Points", Stephan's choice of
2026-10-30) / Plugins > BigStitcher > Interest Points > Tools (`Embed_Interest_Points`, `EmbedInterestPointsPopup`; action
`embed-interestpoints`, rendered by `ActionToSparkCli` as the BigStitcher-Spark command of that name; since 2026-11-14 nothing is
written until the dataset is saved, see "Embeddings in memory until Save" below: the explorer entries no longer save the dataset
first, unsaved detections can be embedded; the plugin from the menu saves the XML when it is done, which writes the rows)
writes the per-point array of a label with a model, and the matcher above reads it. The model is pcmatch's ONNX export
(`pcmatch export-onnx`: `x.onnx` plus the sidecar `x.onnx.json` with the fingerprint, the `DescriptorConfig` and the tensor contract),
behind a thin abstraction: `EmbeddingModel` (the `Contract` from the sidecar, `embed( patches, n )`, `load( Path )`) with one backend,
`JavaOnnxEmbeddingModel` = `OnnxModel` (the file read as protobuf wire format, no protobuf-java) + `OnnxEvaluator` (an interpreter of
the operator set such exports use: the standardisation as elementwise/reduce ops, 3-D Conv/Relu/MaxPool, Gemm, L2 normalisation,
Shape/Reshape/Expand/Concat/Where/Cast..., float32, `SUPPORTED_OPS`; anything else, or an unsupported form such as grouped or
strided convolutions, is refused in the constructor by name: such a model needs an ONNX Runtime backend behind the same interface,
not yet written). Its convolution is im2col with one array per tap and a fresh accumulator, because the C2 JIT of JDK 21 vectorizes
a stride-1 loop only when the loads and stores are provably aligned (an invariant offset between two arrays runs scalar, 4x slower,
measured); ~500 points/s per thread for the 5 x 16^3 -> 64 model (PyTorch's CPU path 880). `PatchExtractor` samples the cubes
exactly as pcmatch's `patches.extract_multiscale` (`SCALESPACE_TASK_onnx.md` section 3): `DetectionScale.of( label, parameters,
voxelSize )` gives the detection sigma `s x downsampleXY` and the level the DoG ran at (`StoredDetectionParameters`, the legacy
`downsampleXYIndex` 0/-1 via `DownsampleTools.downsampleFactor` of the XML's voxel size, pcmatch's `LEARNED` strings); a point's
sigma is the label's, or `max( own, label's )` quantised to 2^(1/12) when every point of the view has one (scale space); per extent
`k` the spacing `k sigma / patch` px, the pyramid level = the finest whose xy factor fits, never finer than the detection's level
(`read_floor` "detection"); the grid is isotropic in physical units (voxel-size ratios), trilinear, NaN outside `[0, size - 1]`; the
levels' half-voxel offsets are ignored as in pcmatch. `InterestPointEmbedding.embedView( data, view, label, model, blockSize,
service )` embeds all points of the base label in blocks (one `Sampler` per thread; `prepare` + `blocks` + `embed`);
`embedViews( data, views, label, model, blockSize, service, viewsInFlight, consumer )` is the GUI's path: the blocks of `viewsInFlight`
views (dialog "Views in parallel", default the number of threads) are in one pool at a time, so that single-block views (a few
hundred points) keep all threads busy, a view's rows go to the consumer (the writer) on the calling thread as soon as its last block
is done and the next view is admitted (an `ExecutorCompletionService` over the blocks; `viewsInFlight` bounds the memory, the points
and opened images of that many views); a Spark task embeds its one view with `embedView`. `prepareArray` creates the array or replaces
one of another model/width whole (the matcher refuses mixed fingerprints anyway), `write` stores a setup's rows
(`InterestPointArrays.createArray` / `writeSetup` / `remove`; since 2026-11-14 a staging file that the save of the dataset moves into the array's one table, see "Embeddings as one table per array"; a setup is replaced whole; the meta
is pcmatch's: `model.{config, file, fingerprint, onnx}`, `writer`, `date`, `point_sigma`). Verified 2026-10-30 against pcmatch's
fixtures: ds1 `beads` (256 points) and the embryo `ss-iso_r0.008` (255 points, per-point sigma 12.7..181 px, levels 3-5): identical
NaN masks, levels and spacings, cubes within 1e-4 relative, vectors within 3e-5 of pcmatch's own and 2.5e-4 of its stored GPU rows
(TF32), and the matcher gives the same 158 candidates / 116 inliers on Java's rows of ds1 as on pcmatch's (with pcmatch's voxel
override 0.45 0.45 2.0; the XML's 1.1 1.1 3.512 is a wrong calibration and changes the rows, as pcmatch documents). Tests:
`TestOnnxEvaluator` (a tiny encoder written by `TestOnnxModels` in the wire format, against a direct computation; the real model
on the fixture when present), `TestInterestPointEmbedding` (scale, levels, cubes on a synthetic image, the chain on the simulated
beads, replacement, several views on one pool, filtered label, the plugin with a tiny ONNX model); BigStitcher-Spark
`TestInterestPointEmbedding`. **Models on the Hugging Face Hub (`ModelHub`, 2026-10-30).** Several models will exist (translation
invariant, rotation invariant, static grid matching); Stephan hosts them on the hub himself, one public repository per model holding
the `.onnx`, its `.onnx.json` sidecar and a model card tagged `bigstitcher` (the first: `JaneliaSciComp/bigstitcher-embedding-translation-stack64`,
MIT, the stack64 export; uploaded under Stephan's account on 2026-10-30 and moved into the JaneliaSciComp organisation he created on
2026-10-31; the hub redirects the old name, and `resolve` names a model as the hub does, so old URIs resolve to the new name). `ModelHub` needs nothing but
the JDK's HTTP client: `list( namespaces, timeout )` asks `/api/models?author=<ns>&filter=bigstitcher` for each of `defaultNamespaces`
(`JaneliaSciComp` only, since the move on 2026-10-31) and `/api/models/<repo>?blobs=true` per repository (its commit `sha`, the files with sizes and the
sha256 of LFS files; gated repositories are skipped), one `HubModel( repo, revision, file, size, sha256, sidecarSize )` per `.onnx` with a
sidecar; `resolve( uri, cacheDir, timeout )` pins `hf://<ns>/<name>[@<revision>][/<file>]` to a commit (revision "main" by default, the
only `.onnx` if no file; a pinned URI whose model is cached is answered from the cache's `hub.json` without the hub); `download( model,
cacheDir, timeout )` fetches `/<repo>/resolve/<revision>/<file>` (one redirect) and the sidecar into `<cache>/<ns>/<name>/<revision>/`
through a part file moved in atomically (safe for several processes on a shared cache), verifies size and sha256, checks the sidecar
is a contract and writes `hub.json`; a model already there and verified costs no request; `localModel( spec, cacheDir, timeout )` turns
a path or a URI into `Local( path, spec )` where spec is the pinned URI (or the absolute path), which the action history records as
`model` and `ActionToSparkCli` passes to `--model`. The cache is `~/.bigstitcher/models` or the system property `bigstitcher.models`.
GUI (Stephan 2026-10-31 late): the explorer's "Compute Interest Point Embeddings" is a submenu with "Translation invariant (Hugging
Face) ..." (the hub's models tagged `translation-invariant`, `HubModel.tags` from the model card and kept in `hub.json`, plus such
cached models the hub no longer lists; a "Model" choice whose text is "name (namespace)" and nothing else, since macros record it: no
"cached", no commit, only an older cached revision next to the hub's current one carries its commit; a hyperlink to the organisation's
page; default array name `translation-invariant`), "Rotation invariant (Hugging Face) ..." (2026-11-13: the same for the tag
`rotation-invariant`, `ModelHub.ROTATION_INVARIANT`, default array `rotation-invariant`; the first such model is
`JaneliaSciComp/bigstitcher-embedding-rotinv-stack64`, rotation and mirror invariant, fingerprint `861ed356...`, for views rotated or
mirrored against each other, matched with a rigid or affine model; it has the tensor contract, the operators and the sampling of the
translation model -- the standardisation masks a sphere inside the graph, the cubes are sampled along the view's own axes -- so the
entry is all MVR needed) and "Local model ..." (file field, default array `local-embedding`); each entry
remembers its own array name and hub model and says in one line which data its kind of model is for (`Embed_Interest_Points.Source`,
`hint`), plugins.config has the three under Interest Points > Tools (plugin arg
"translation"/"rotation"/"local"); no model of the kind on the hub or in the cache = a log line, no dialog; `Embed_Interest_Points.embed( data, views, label, String modelSpec, arrayName, blockSize,
viewsInFlight )` downloads on demand. BigStitcher-Spark: `--model hf://...` is pinned on the driver, every executor downloads once into
`--modelCache` (default as above; nodes without internet get a path). Tests `TestModelHub` (a loopback `FakeHub` serving the three API
answers and the redirecting downloads: URIs, listing by tag and sidecar, pinned resolve, cache hits without requests, a damaged cached
file re-downloaded, wrong bytes refused by sha256, the plugin with a hub model, the listing by kind with a fake model of each; and
the two repositories on the real hub when reachable, with the fingerprints of their current models), `TestOnnxEvaluator` (pcmatch's
ds1 fixtures of the first translation model and of the rotation-invariant one, when on the machine), BigStitcher-Spark
`TestInterestPointEmbedding` (an `hf://` run against the fake hub). Verified 2026-10-30 on ds1: the rows
from the hub model are bit-identical to those from the local file. On 2026-11-13 the translation repository's model was replaced by
the one trained with the multi-view data (`..._mv911_...`, fingerprint `05c9b9bf...`; the first upload, `6844e0e3...`, stays offered
from the cache where it was downloaded, told apart by its commit `d90228e`), and rows stored under the old fingerprint are rows of
another model.

Design and the staging format follow PR 108 (Lila, 2026-09); its global append-only arrays with compaction were replaced by
per-(label, timepoint) groups (Stephan, 2026-10-23: fewer moving parts; whole-label changes dominate; a few test views go into
a separate label). Test: `TestInterestPointsZarr`, `TestInterestPointStorage`.

## InterestPointExplorer GUI

Visualizes interest points + correspondences over BDV. Used for visualization, correspondence inspection, registration QC, and interactive analysis.

### Screen vs World Space
- **World**: 3D global coords
- **Screen**: 2D + depth after the viewer transform. `gPos[0]`, `gPos[1]` = x/y on screen; `gPos[2]` = signed distance from current viewing plane (drives coloring/filtering).

### Visualization Strategy
- Points on the **current viewing plane** (within plane thickness) appear RED
- Points farther from the plane fade with exponential decay
- **Filter mode**: only points within plane thickness are drawn (perf optimization for dense data)
- **Color coding**: each view gets a distinct color; matched correspondences share colors

### Coloring Formulas
- Per-view hue: `0.15 + (viewSetupId * 0.11) % 0.40` (range yellow-green → cyan), sat 0.7, brightness 0.8
- Correspondence-shared hue (overrides per-view when matched): `0.15 + (corrId * 0.17) % 0.70`, sat 0.8, brightness 0.9
- Current-plane highlight: RED for `|gPos[2]| < planeThickness` (when not in filter mode)

### Sliders (range 0–100, paired with editable text fields)

All three sliders have text fields that:
- Display values with 2-decimal precision
- Accept values **outside** the slider range (slider position clamps; model accepts the typed value)
- Update on Enter **or** focus loss

| Slider | Default | Formula | Notes |
|--------|---------|---------|-------|
| Point Size | 30 | `scale = 10^((s-30)/85)`, pixel = `scale * 3.0` | range ≈ 1.3–20 px on slider |
| Plane Thickness | 50 | `100 * (s/100)^5` | s=0 → 0, s=50 → 3.13, s=100 → 100 |
| Distance Fade | 50 | `(s/100)^3` | ≥ 1.0 enters filter mode |

In normal fade mode: `alpha = 255 * exp(-distance * fadeFactor * 0.3)`.
In filter mode (fade ≥ 1.0): background tints light red, only points within plane thickness draw, all alpha = 255.

### Shapes
- 0: filled circle (default, standard IPs)
- 1: `+` cross (first view in 2-view correspondence) — drawn 2× base size
- 2: `×` diagonal (second view in 2-view correspondence) — drawn 2× base size

### Key Files
- `InterestPointOverlay.java` — `InterestPointSource` interface, `getColor()`, `drawOverlays()`, `drawCross()`, `drawDiagonalCross()`
- `InterestPointTableModel.java` — implements `InterestPointSource`, holds slider state (`pointSizeScale`, `planeThickness`, `distanceFade`, `filterMode`); each setter calls `bdvPopup.updateBDV()`. Column "Attributes" (`LabelAttributes`, `computeAttributes`): which of DoG response / intensity / sigma the points of a label store (NaN = unknown), short in the cell ("resp, int, sigma", "none (old)", "int only", "mixed"), spelled out in the tooltip; after a "+" the embeddings of the label (its per-point arrays: `withArrays`, `InterestPointArrays.list`/`rows`; a filtered label shows its base's): "embedding 64-D" when every selected view has one row per point of the base label, "(1/4 views)" otherwise, the array's name only when it is not `InterestPointArrays.EMBEDDING` ("embedding 'descriptor' 64-D"). An old label (none, some, or views that differ) and an incomplete array are drawn in dark red by `MyRenderer` with a tooltip that says what is missing
- `InterestPointExplorerPanel.java` — slider + text-field UI
- `src/main/resources/mvr/InterestPointHelp.html` — F1 help content

### `InterestPointSource` Interface (essence)
```java
HashMap<? extends ViewId, ? extends Collection<? extends RealLocalizable>> getLocalCoordinates(int t);
void   getLocalToGlobalTransform(ViewId v, int t, AffineTransform3D out);
int    getCorrespondenceColorId(ViewId v, int detectionId, int t);
int    getShapeType(ViewId v, int t);
double getDistanceFade();
boolean isFilterMode();
double getPointSizeScale();
double getPlaneThickness();
```

### Lesson: Text-Field ↔ Slider Circular Updates

When a text field types a value outside the slider's clamped range, naively updating the slider triggers its `ChangeListener`, which then overwrites the typed value. Fix:

1. Apply typed value to **model first** (so the model holds the unclamped value).
2. Compute clamped slider position.
3. **Temporarily detach all `ChangeListener`s** from the slider, call `setValue`, then re-attach.
4. Trigger updates on both `ActionListener` (Enter) **and** `FocusListener.focusLost`.

### Lesson: Filter-Mode Transparency Bug

Plane thickness "stopped working" above ~10 px in filter mode because exponential decay was still applied — points farther than ~10 px were nearly invisible. Fix: when `isFilterMode()`, skip decay and set `alpha = 255` for all rendered points (and skip points outside plane thickness entirely as a perf optimization).

### Lesson: F1 Help Focus

F1 didn't fire until the user clicked the table because the panel wasn't focusable. Fix: `setFocusable(true)`, request focus on mouse enter/press, attach the F1 listener to **both** panel and table, and accept both `KeyEvent.VK_F1` and keycode 112 (some envs differ).

## Registration & Subset Detection

`PairwiseSetup` (`...pairwise.constellation.PairwiseSetup`) sets up pairwise view comparisons. Workflow:
1. `definePairs()` — create all pairs to compare
2. `removeNonOverlappingPairs()` — optional filtering
3. `reorderPairs()` — optional consistent ordering
4. `detectSubsets()` — connected-components grouping
5. `sortSubsets()` — optional ordering

### `detectSubsets` Algorithm
Iterates pairs, maintaining two parallel `ArrayList`s: `vSets` (HashSets of views) and `pairSets` (lists of pairs). For each pair (a, b):
- Neither view in any set → new set with both views and the pair
- Only `a` in a set → add `b` and the pair to that set
- Only `b` in a set → add `a` and the pair to that set
- Both in the same set → add the pair
- Both in different sets → **merge** the two sets

After pair iteration: views not in any pair get their own singleton subsets, then groups force-merge subsets containing grouped views, then precursors are converted into `Subset` objects.

### Lesson: `detectSubsets` Merge Bug (2025-12-03)

When both views were already in **different** sets, the original code called `mergeSets()` but **forgot to add the triggering pair** to the merged set. Result: the pair connecting two previously-separate subsets was silently dropped.

```java
else // both present in different sets
{
    mergeSets(vSets, pairSets, i1, i2);
    pairSets.get(pairSets.size() - 1).add(pair);  // FIX: was missing
}
```

`mergeSets` removes the old sets and **appends the merged set at the end** of both `vSets` and `pairSets` — so the merged set is always at index `pairSets.size() - 1`. The Javadoc and inline comments now document this invariant.

**Why it was hard to spot**: every other branch of the conditional correctly added the pair. The merge branch was the only one that didn't, and the bug only manifested when a pair connected previously-disconnected groups.

### Compressed Point Matches in the Global Optimization (2026-12-07, branch `solver-compressed-matches`)
`global.CompressedMatches`: before every solve of `GlobalOpt` and `GlobalOptIterative` (so also both rounds of
`GlobalOptTwoRound`) the matches of every pair of tiles are replaced by 14 (2(2d+1)) that give every fit the same model, and
`restore( tc )` puts the originals back after each solve (`CompressedMatches.Configuration` exposes `updateErrors`): for the
link removal and its convergence check, which look at the distances of single matches, and to hand back the original
matches. The final errors of every solve (`GlobalOpt` and `GlobalOptIterative`, compressed, original or from moments) are
avg/min/max over the tiles of the weighted RMS, sqrt( sum w d^2 / sum w ) (`GlobalOpt.rmsErrors`, exact on compressed matches;
since 2026-12-16, before: the mean distance, about 9 % lower for Gaussian residuals); the lines after each round of a
link-removing solve keep the mean distance that its thresholds compare. With link removal, `replaceAgain()` swaps the
compressed matches back in before the next solve, without the pairs whose tiles are no longer connected (no recompression:
beta stays valid when pairs go). No flag; this in-memory compression writes nothing (the moments stored with the
correspondences, below, are written by the store's commit). Until 2026-12-15 only solves without link
removal were compressed (an `IterativeConvergenceStrategy.removesLinks()` decided it, removed again). Why 14 and negative weights: mpicbg's `RigidModel3D.fit`
weights its cross-covariance by w^2 (both sides times w), affine/translation by w; a simplex of 2d+1 vertices around the
pair's centroid with two matches per vertex (u1 + u2 = n w / 7, u1^2 + u2^2 = beta w times that, one weight negative) matches
the w sums exactly and the w^2 sums times one global beta = 2 max n (the rotation does not see it). 7 equal positive weights
(the plain simplex, enough for w-weighted fits such as all of mpicbg's 2D models: 2d+1 = 5) cannot, because the w^2 factor
would be n/7, different per pair; a vertex with a single match needs the weight beta w, more than a pair with n < beta has.
Until 2026-12-15 it was 25 (8d+1: a centroid point plus +a w / -a w families along the principal axes): same fits, 4.09 ->
3.85 ms per iteration with 14 in the benchmark below, the small pairs' points no longer far outside the data. All pairs or none: skipped (logged) for
another model (`supported`: affine, rigid, translation, identity, interpolated of these; not similarity), a pair whose matches
have several weights or are not shared in both directions, or when it does not at least halve the matches. During the
iterations the mean distance is that of the compressed matches (2.40 vs 2.26 px in the benchmark), so the plateau stop
may come at another iteration; the fits are the same. Benchmark (432 tiles, 1,080 pairs x 5,000, 8 threads, 300 iterations):
257 -> 7.8 ms per iteration, compression 1.1 s; at equal iterations compressed vs original 0.41 px apart, two compressed
runs (tile order is shuffled) 0.71 px.
Test `CompressedMatchesTest` (fits of five models identical on partners with different counts and weights, restore, GlobalOpt;
GlobalOptIterative with one wrong link: removed, and the result is the fit of the remaining original matches).

**Moments of the correspondences in the store (2026-12-15, same branch).** The compression only needs per pair n, the mean
and the scatter of z = (p, q) (`MatchMoments`, Welford), and they transform exactly with affine registrations, so a solve
need not load the correspondences. `InterestPointsZarrStore.commitGroup` writes `gK/moments` (FLOAT64 [28, P], aligned with
`partners`, local coordinates) and recomputes an entry's rows when its points or correspondences changed, a partner's points
changed in the same commit, or the old generation had none (so the first commit of a group after the upgrade computes all;
otherwise copied). Partner points: this commit's own data for the same group, else `points( key )`, else the N5; a filtered
label (no points of its own) gets NaN. Stale like the correspondences when a partner's points change in a later commit of
another group. ~30 ns per correspondence. Read: `InterestPointsZarr.getCorrespondenceMoments()` (null for unsaved changes,
text/N5 entries, NaN rows, old generations) / `store.moments( key )`. Solve: `MomentsPointMatchCreator( List< MomentsPair >,
labelMap )` (moments already in the solve's frame, `MatchMoments.transformed( regA, regB )`) compresses per view pair with
one beta (the fit does not depend on beta, so pairs with different weights may share a pair of tiles, which
`CompressedMatches.compress` refuses); weight = mean of the two label weights (as `InterestPointMatchCreator`, whose
weights from grouping are overwritten by the label weights in `assignPointMatches`). `PointMatchCreator.assignsCompressedMatches()`:
`GlobalOpt` then neither compresses nor restores, `GlobalOptIterative` refuses it (link removal needs single
matches: load the correspondences). A solve with a per-point filter loads the correspondences, filters, and the in-memory
compression applies as before. Not wired yet: BigStitcher-Spark's `Solver.setupPointMatchesFromInterestPoints` and the
GUI. Tests `TestCorrespondenceMoments`, `CompressedMatchesTest.momentsGiveTheFitOfTheOriginalMatches`.

### Lesson: Overlap Fast Path Ignored the Registration Type (2026-11-02)
`Interest_Point_Registration.identifySubsets` has a fast path for `SimpleBoundingBoxOverlap` (commit f95db0765, 2026-02-23)
that creates only the overlapping pairs (`SimpleBoundingBoxOverlap.generateOverlappingPairs`) instead of `definePairs()` +
`removeNonOverlappingPairs()`. It skipped the range of the registration type (`AllToAllRange.getRangeComparator()`: same
timepoint for "Register timepoints individually", the reference timepoint, all), so a time series registered per timepoint
compared all timepoints with each other (Stephan's C. elegans embryo, 198 views: 19,503 pairs instead of 99). Since the
merge of 2026-11-09 the fast path is master's `PairwiseSetup.defineOverlappingPairs( overlapDetection )` (commit d5e1669da):
`AllToAllRange` overrides it, takes the overlapping pairs from the sweep-and-prune `SimpleBoundingBoxOverlap.generateOverlappingPairs(
views, groups )` / `overlappingIndexPairs` and then removes the pairs outside the range, any other setup or overlap detection
runs `definePairs()` + `removeNonOverlappingPairs()`; the range-aware generator overload of 2026-11-02 is gone. BigStitcher-Spark's
`AbstractRegistration.identifySubsets` never had the fast path. Test `TestIdentifySubsets` compares both paths for all three
registration types.

### Lesson: A Merge That Kept One Side's Whole File (2026-11-14)
The merge of `scalespace` into master (60168248c, 2026-11-09) conflicted in `identifySubsets` and was resolved by keeping
master's `Interest_Point_Registration.java` whole, which also dropped every non-conflicting change of the branch in that file:
the `EmbeddingsGUI` entry of `staticPairwiseAlgorithms` (the registration dialog no longer offered "Embedding Cosine
Similarity"), `defaultAlgorithm = -1` with the embeddings default, the `prepareQuery` call and the `AlignmentLog.restricted`
sites. Nothing failed to compile and no test noticed. Restored on 2026-11-14; `TestInterestPointEmbedding` now asserts that
the dialog offers the matcher. After a merge with conflicts, `git show --remerge-diff <merge>` shows what the resolution
changed against the automatic merge: every hunk outside the conflict markers is a change that was dropped.

## Performance: Large Datasets (100K+ Views)

The registration workflow was optimized for 100K+ views. Key bottlenecks were in `TransformationTools.java` and `Subset.java`.

### Optimizations

#### 1. Parallel Interest-Point Loading (`TransformationTools.getAllInterestPoints`)
Was sequential. Now uses `ForkJoinPool(Threads.numThreads())` + `parallelStream()` + `Collectors.toConcurrentMap()`. No fallback — if parallel I/O fails, sequential would too.

#### 2. Pre-Computed Group Membership (`filterForOverlappingInterestPoints`)
Was: `for (Group g : groups) if (g.contains(a) && g.contains(b)) skip;` — O(g) per pair.
Now: pre-compute a `HashSet<Pair<ViewId,ViewId>> sameGroupPairs` once (O(g·k²) where k = avg group size), then O(1) lookup per pair.

#### 3. Parallel Overlap Filtering
Outer loop over views is now a `parallelStream()` inside a `ForkJoinPool`. Each view's `overlappingPoints` list is independent.

#### 4. Optimized `Subset.getGroupedPairs`
Was O(p · g²) (iterated all groups × groups for each pair).
Now: build `Map<V, List<Integer>> viewToGroupIndices` once, then for each pair iterate only `groupsA × groupsB` (O(p · k²) with k ≈ 1–2 typical groups per view). Uses canonical (min, max) ordering to dedupe pairs without bidirectional `HashSet` checks.

### Complexity Summary

| Operation | Before | After |
|-----------|--------|-------|
| Interest-point loading | O(n) sequential | O(n / threads) parallel |
| Group-membership check | O(g) per pair | O(1) lookup |
| Overlap filtering | O(n) sequential | O(n / threads) parallel |
| `getGroupedPairs` | O(p · g²) | O(p · k²) where k ≈ 1–2 |

### Potential Next Optimization
`LoadCorrespondencesPairwise.match()` calls `ipA.getCorrespondingInterestPointsCopy()`, which lazily opens an N5 reader, reads attrs, opens the dataset, and iterates correspondences — per pair. Even with `computePairs()` parallelized, each pair triggers I/O. A bulk parallel pre-load before `computePairs()` would amortize this.

### Alignment Log (2026-11-02)
`process.interestpointregistration.AlignmentLog.restricted` (the "Large dataset" dialog's "Restrict alignment log outputs",
`Data_Explorer.showAdvancedOptionsDialog`, also shown by BigStitcher; off by default) = summaries only: no line per view,
pair, group or solver iteration, whatever the three caps (`maxPerPairLog`, `maxPerPairCorrLog`, `maxPerViewTransformLog`)
say; the caps bound the same lines when it is off. It also turns off mpicbg's `TileUtil.optimizeConcurrently` verbose flag
(one stdout line per iteration). Gated sites: `Interest_Point_Registration` (removed views, remaining points, grouping, fixed
and reference views), `InterestPointMatchCreator`, `PairwiseResult`, `TransformationTools.printAndSummarizeTransformations`,
`GlobalOpt`/`GlobalOptIterative` (progress and per-iteration errors, printed once at the end), `GlobalOptTwoRound`,
`MaxErrorLinkRemoval`. Test `TestAlignmentLog`. BigStitcher-Spark has no flag for it yet.

## RGLDM Descriptor Matching (2026-09)

- `RGLDMMatcher` compared every descriptor pair through `SubsetMatcher`/`SquareDistance`, allocating 16 lists per pair.
  That distance is a nearest-neighbor problem in which every descriptor contributes one 9-D "subset vector" per 3-subset of
  its neighbors; `SubsetVectorMatching` solves it exactly (same candidates, `RGLDMMatcherTest`). No radius: `FlatKDTree`
  (primitive arrays, component-major leaves; when pruning fails it degrades into a vectorized scan instead of pointer
  chasing, so it also beats brute force at 4-5 neighbors; at 6+ brute force wins). Radius: 3-D radius query on B, then
  brute force over the in-radius points, or the tree with an owner filter once the radius admits a large share of B
  (thresholds in `preferTree`, e.g. radius 2000 on ExpID99). Ball tree, PCA rotation, projection window and a 3-D
  partial-distance index were all measured and are not better: the descriptors' intrinsic dimension is the full dimension.
  `DescriptorSearch` (GUI pulldown, `RGLDMParameters`, `--descriptorSearch` in BigStitcher-Spark) selects the strategy,
  LEGACY keeps the old loop.
- Benchmarks (not in the build): `tools/rgldm-bench.sh` + `rgldm-chart.py` (decision maps `tools/rgldm-decision*.svg`),
  `tools/match_benchmark.sh` (Spark A/B of the match stage via the pipeline script); numbers in `tools/bench-*.tsv` and the benchmark logs on the share. Never judge interest point reads
  through the Mac SMB mount ("Bad file descriptor"); run on a node.
- Layout: `RGLDMMatcher` builds the descriptors and dispatches; the old loop is `rgldm.legacy.RGLDMLegacy` (reference
  implementation for the test), the fast paths are `rgldm.subsetvector` (`SubsetVectorMatching` public, the strategies
  `FlatTreeSearch` / `BruteForceSearch` and `BestMatches` package-private).
- Search radius and the ratio test (2026-11-13): the radius never cut the descriptors' neighbors (the descriptors are built
  from the whole lists before the radius is looked at; it only limits which B points an A point is compared with), but the
  second-best of the ratio test also came from inside the radius and an A point with a single B point in the radius was
  dropped. A radius below about twice the spacing of the points therefore lost nearly all candidates, the true partners
  first (synthetic cloud, 46 px spacing, 3 px shift, 1,560 shared points: 9 candidates at radius 10, 79 at 20, 1,331 at 100,
  1,278 without a radius). Now the only B point in the radius is a candidate without the ratio test (as `EmbeddingsMatcher`;
  1,561 candidates / 1,559 correct at radius 10), in `SubsetVectorMatching` (`minSubsetDistance`; the searchers are only
  asked for two or more B points) and `RGLDMLegacy` alike. No absolute threshold guards it, `differenceThreshold` stays
  `Float.MAX_VALUE` (Stephan, 2026-11-13: no intuition for a number): the distance is in px², its scale is the localization
  noise² for a true pair with an intact neighborhood (about 1 px² at 0.5 px jitter, 25 at 2 px) and the point spacing² for
  a wrong one, and a true pair whose neighborhood lost or gained a detection is as far as a wrong one (14-78 % of the true
  lone pairs above 100 px² in the simulation), so any threshold removes what the rule recovers; RANSAC removes the wrong
  lone pairs (0.3-30 % of the lone ones). Test `RGLDMMatcherTest.onlyPointInRadiusIsCandidate`. BigStitcher-Spark inherits
  it (`--searchRadius` of PRECISE_TRANSLATION) once built against this.
- Geometric hashing (2026-10-10): `GeometricHasher` takes the second-best from a *different* B point. With redundancy r
  every point has C = (3+r choose 3) descriptors in one tree, and the C+1 nearest descriptors of a query always contain
  one of another point, so the per-descriptor ratio test is no longer vetoed by another descriptor of the nearest point
  (RGLDM's C+1 construction, applied per descriptor). Synthetic clouds, n=2000, 5 px jitter, r=2: before 174 candidates /
  152 correct, now 179 / 155; identical at r=0. Folding the C queries of an A point into one min-over-all-pairs distance
  per B point (RGLDM's definition) was tried and is much worse for these 6-D descriptors: the second-best point also gets
  the minimum over C² pairs and the ratio test then rejects most true matches at realistic noise (34 / 33 in the same
  setting). `GeometricHasherTest` checks the implementation against a brute-force evaluation of the definition at 0.3
  and 5 px jitter. Both matchers compare squared descriptor distances, so `ratioOfDistance` is a ratio of squared
  distances (RGLDM default 3, GH default 10).
- FRGLDM (`fastrgldm` package, `FRGLDMGUI`, `--method FAST_TRANSLATION` in BigStitcher-Spark) was removed on 2026-09-30
  together with its descriptor `TranslationInvariantLocalCoordinateSystemPointDescriptor`, whose `localize(double[])` had
  filled only 6 of 9 components since 2017. RGLDM in AUTO mode is faster and exact. BigStitcher-Spark's `scalespace-pr108`
  (mvr 10.0.0-SNAPSHOT) no longer references the removed classes; a BigStitcher-Spark branch that still offers `--method
  FAST_TRANSLATION` must map it to RGLDM/AUTO (or drop it) before it bumps its multiview-reconstruction dependency past 9.0.13.

## BDV Performance — Use Batch APIs

### Lesson: Per-Source Calls Don't Scale

Opening a 12,903-view dataset in Data_Explorer used to take **6+ minutes** before the GUI appeared. Per-source visibility/coloring calls each fire event listeners (~28 ms × 12K sources = ~6 minutes of pure event dispatch).

Switching to BDV's batch APIs brought it to **<1 s**.

### `ViewerState` Batch API (visibility)
Recommended by BDV's author Tobias Pietzsch.
- Access via `bdv.getViewer().state()`
- `state.setSourcesActive(Collection<SourceAndConverter>, boolean)` — batch activate/deactivate
- Use `synchronized(state)` when iterating sources

### `ConverterSetups` API (coloring)
- Access via `bdv.getViewerFrame().getConverterSetups()` — **not** `bdv.getSetupAssignments()`
- `cs.getConverterSetup(SourceAndConverter)` → call `setup.setColor(ARGBType)`

### Pattern
```java
// Visibility
ViewerState state = bdv.getViewer().state();
List<SourceAndConverter<?>> active = new ArrayList<>();
synchronized (state) {
    BDVUtils.forEachAbstractSpimSource(state.getSources(), (soc, src) -> {
        if (activeSetupIds.contains(src.getSetupId())) active.add(soc);
    });
}
List<SourceAndConverter<?>> inactive = new ArrayList<>(state.getSources());
inactive.removeAll(active);
state.setSourcesActive(inactive, false);
state.setSourcesActive(active, true);

// Coloring
ConverterSetups cs = bdv.getViewerFrame().getConverterSetups();
synchronized (state) {
    for (SourceAndConverter<?> soc : state.getSources()) {
        ConverterSetup s = cs.getConverterSetup(soc);
        if (s != null) s.setColor(color);
    }
}
```

### `util/BDVTools.java`
Consolidated batch helpers: `setFusedModeSimple`, `setVisibleSourcesBatch`, `whiteSourcesBatch`, `colorSourcesBatch`, `colorByFactors`, `resetBDVManualTransformations`, `getBDVTimePointIndex`, `getBDVSourceIndex`. Older per-source helpers (`whiteSources`, `sameColorSources`) kept for compatibility but deprecated.

### Avoid
- `bdv.getSetupAssignments().getConverterSetups()` — old API
- `VisibilityAndGrouping.setSourceActive(int, boolean)` — per-source, slow
- Direct `new N5ZarrWriter(...)` — use `URITools.instantiateN5Writer()`

References:
- [`ViewerState`](https://github.com/bigdataviewer/bigdataviewer-core/blob/master/src/main/java/bdv/viewer/ViewerState.java)
- [`ConverterSetups`](https://github.com/bigdataviewer/bigdataviewer-core/blob/master/src/main/java/bdv/viewer/ConverterSetups.java)

## Brightness Settings in the XML (`DisplaySettings`, 2026-11-11)

`fiji.spimdata.displaysettings.DisplaySettings` on `SpimData2` (`getDisplaySettings()`, never null): per view setup the displayed
range (min, max) and the limits of the brightness sliders (rangeMin, rangeMax) as last adjusted in BigDataViewer. No colors
(Stephan: the explorer colors the sources itself); nothing per timepoint (BDV has one converter per setup). XML
(`XmlIoDisplaySettings`, written only when not empty): one element per distinct range, setups as runs,
`<DisplaySettings><DisplayRange min= max= rangeMin= rangeMax= setups="0-99,104"/></DisplaySettings>`.
- **Save**: `FilteredAndGroupedExplorerPanel.saveXML` → `captureDisplaySettings()` → `explorer.bdv.BDVDisplaySettings.capture`
  from the running BDV's `SetupAssignments` (range from the `ConverterSetup`, limits from its `MinMaxGroup`); only with the
  explicit Save, setups BDV does not show keep what they have, no BDV = unchanged. An explorer that overrides `saveXML`
  without calling super (check BigStitcher's) must call `captureDisplaySettings()` itself.
- **Open** (`BDVPopup.createBDV`): after `tryLoadSettings` / `initBrightness`, `BDVDisplaySettings.apply`: the stored ranges win
  over the estimate and over the ranges of a `settings.xml` sidecar (its transform and bookmarks stay); the setups of one
  range get a brightness group of their own (moved only when they are not in one already), setups without an entry stay estimated.
- **Lazy BDV** (`LazyBDVPopup.syncSources`, one group and one range by design): the stored range of a setup is used when
  nothing is on screen and no range was carried forward (before the histogram sample), with its limits; the ranges of
  deselected sources are put into the `DisplaySettings` so that the next Save has them.
- `SpimData2Tools.reduceSpimData2` carries the settings along. Test `TestDisplaySettings` (XML round trip, capture/apply on a
  `SetupAssignments` without a viewer); Stephan tried it in the explorer on 2026-11-11: works.

## N5 / Zarr Export

### Two Workflows
- **Fusion Export** (`ExportN5Api.java`): blends multiple views into a single fused volume per timepoint/channel, or one combined 5D OME-ZARR `[x,y,z,c,t]` container. Used for final visualization and downstream analysis.
- **Resave** (`Resave_N5Api.java`): per-view re-export to N5 / HDF5 / Zarr **preserving the original view structure**. Multi-resolution pyramids per view, BDV-compatible XML metadata. For Zarr, **always** uses 5D OME-ZARR (3D expanded to `[x,y,z,c=1,t=1]`). Used for converting legacy formats or producing cloud-compatible copies.
  Since 2026-11-04 `N5ApiTools.resaveS0Block( ..., preloadBlock )` copies each compute block into memory first (`copyBlockToMemory`:
  the virtual Bio-Formats file-list loader caches one plane and `N5Utils.saveBlock` traverses the planes once per N5 block, so
  streaming re-read every plane hundreds of times; the dialog shows the memory per thread, `preloadComputeBlocks`), and datasets of
  the views that already exist are deleted after one question in the GUI (`existsBDVView` / `removeBDVView`; programmatic callers get
  an error naming `ParametersResaveN5Api.overwriteExistingDatasets`). BigStitcher-Spark's `resave` mirrors both since 2026-11-05
  (`--no-preloadComputeBlocks`, `--overwriteExistingDatasets`, a memory line per task; test `TestSparkResaveLocal`).

**Key distinction**: fusion = one fused volume; resaving = separate per-view volumes.

### Lesson: Always Use `URITools.instantiateN5Writer`
Direct `new N5ZarrWriter(path)` is missing GsonBuilder configuration (including `CoordinateTransformationAdapter`), correct boolean flags for Zarr compatibility, and proper URI handling.

```java
// Correct
N5Writer writer = util.URITools.instantiateN5Writer(
    StorageFormat.ZARR, outputPath.toURI());
```

### Zarr v3 Sharding

Sharding groups multiple inner blocks (e.g., 32³) into larger shards (e.g., 128³) stored in a single file, reducing metadata overhead for cloud storage. Shards must be written as **complete units**.

#### Critical: `Grid.create(dimensions, computeBlockSize, blockSize)`
- `computeBlockSize`: write granularity (size of each write op)
- `blockSize`: inner chunk size in metadata
- **With sharding**: `computeBlockSize = shardSize`, `blockSize` = inner chunk size
- **Without sharding**: `computeBlockSize = blockSize`

#### `MultiResolutionLevelInfo` (`N5ApiTools.java`)
Holds per-level metadata: dimensions, blockSize, downsampling factors, dataset path, dataType, and `shardSize` (null = no sharding).

**Shard size is constant across all pyramid levels** (s0, s1, s2, …). Do not scale with downsampling factors.

For OME-ZARR, sharding metadata expands 3D → 5D `[x,y,z,c,t]`.

#### Lesson: Inverted Ternary Bug (5D OME-ZARR Sharding)
Was: `(useSharding) ? null : shardSize5D` — the operator was inverted, so sharding mode passed `null`. Fix: `(useSharding) ? shardSize5D : null`.

#### Lesson: Downsampled-Levels Shard Size
Originally s1+ levels passed `blockSize` instead of `shardSize` to `assembleJobs()`. `Grid.create()` then made multiple small blocks instead of shard-sized ones, scattering data to wrong positions inside shards. Symptom: "wild" visualization — top-left quadrant for z<64, bottom-right for z≥64. Fix: pass `mrInfo.shardSize` (resave) or `this.shardSize` (fusion) when sharding.

#### Lesson: Zarr v3 Dimensions Reading
`getAttribute(DIMENSIONS_KEY)` returns `null` in Zarr v3 because dimensions live in `zarr.json` as `shape`, not as a separate attribute. Use `getDatasetAttributes(ds).getDimensions()` instead.

#### Lesson: Sharding State Leaked Into HDF5/N5 Export (2026-09-03)
`ExportN5Api.useSharding` defaults to `defaultUseSharding` (true) and was only assigned inside the OME-ZARR dialog branch of `queryParameters()`. For HDF5/N5 it stayed true, `shardSize` was computed for any format, and `setupMultiResolutionPyramid()` created the dataset with `blockSize = shardSize` (e.g. 256x256x128) while blocks were addressed in units of the real block size (64x64x32). HDF5 failed with `selection + offset not within extent` for every block whose grid offset times the shard size left the volume. Fix: reset `useSharding=false`/`shardSize=null` right after the format is chosen, compute `shardSize` only for `StorageFormat.ZARR`, and guard `exportImage()` the same way.

#### Lesson: HDF5 Cannot Delete Empty Blocks at the Boundary (2026-09-03)
`N5Utils.saveNonEmptyBlock()` asks the writer to `deleteBlock()` for chunks that contain only the default value. `N5HDF5Writer.deleteChunk()` (n5-hdf5 3.0.0) emulates deletion by writing a zero block of the **full** block size, which at the dataset boundary fails with `selection + offset not within extent`. It only shows up when a boundary chunk of a downsampled level (or a resaved view) is entirely background, e.g. one channel not covering a corner of the fused volume. Fix: `N5ApiTools.saveNonEmptyBlock()` wraps the call and uses `N5Utils.saveBlock()` (all blocks, cropped) when the writer is an `N5HDF5Writer`. Use this helper instead of `N5Utils.saveNonEmptyBlock()` directly. Upstream fix would be to crop the empty block in `deleteChunk()`.

#### ZARR v2 Support
All ZARR (v3) format checks are paired with `|| StorageFormat.ZARR2` (11 sites: `Resave_N5Api`, `ExportN5Api`, `N5ApiTools`). v3-specific features (sharding dialogs/code paths) are intentionally excluded for v2.

### Gotchas Summary
1. `N5Utils.saveBlock()` **doesn't buffer** — we must hand it complete shard-sized chunks
2. Always use `URITools.instantiateN5Writer()`
3. OME-ZARR sharding metadata must be 5D-expanded
4. Don't scale `shardSize` across pyramid levels
5. `computeBlockSize = shardSize` is critical for shard-aware writing

### Test Status
`TestN5Zarr` multi-resolution sharding tests fail with NPE at `PaddedRawBlockCodec.encode()` (via `writeDownsampledBlock` → `N5Utils.saveNonEmptyBlock`). Production GUI export works. Hypothesis: test-specific parameter init issue.

## Block-Based Fusion (`process.fusion.blk`)

`BlkAffineFusion.init` pre-filters the views against the fusion interval (`Overlap.filter`), builds one image and one weight or
mask `BlockSupplier` per remaining view, combines them (`WeightedAverage`, `MaxIntensity`, `LowestViewIdWins`, `HighestViewIdWins`,
`ClosestPixelWins`) and converts to the output type (`convertToOutputType`, shared with `BlkThinPlateSplineFusion`).

### GUI Fusion: Affine or TPS (2026-12-03)
`Image_Fusion` runs `BlkAffineFusion` or, for a split dataset (`SplitViewerImgLoader`), `SplitImgLoaderThinPlateSplineFusion.init`
(dialog "Fusion_method" + "TPS_correspondences", both only shown for split datasets; recorded as Spark `fusion -fm THIN_PLATE_SPLINE
[--tpsCorrespondenceLabel]`). The old interest-point non-rigid (`LazyNonRigidFusion`, `NonRigidParametersGUI`) is gone from the fusion
dialog; deconvolution and "Visualize Non-Rigid" still use it. TPS: no content-based fusion; the GUI's downsampling goes in through
`init`'s new last parameter. `BlkThinPlateSplineFusion.init` builds the TPS (`setupTps`) and the displacement fields
(`DisplacementFields.sample`, single-threaded in imglib2-algorithm) one view per thread (2026-12-04; they were sequential, which
only the GUI noticed: BigStitcher-Spark builds the fields itself with `DisplacementFieldN5Tools.writeDisplacementFieldBlock` and
enters at `initWithLoadedDfields`). A few large views still leave cores idle. Test `ParallelTpsInitTest`.

**Intensity and flatfield of a split dataset are the unsplit views' (2026-12-03).**`IntensityAdjustments` of a split dataset (`split`,
a `SplitViews` = new2oldSetupId, intervals, unsplit `SequenceDescription`, from any of the three split loaders) is keyed by the
unsplit views: set by `SplittingTools` (`ofUnsplit`: the coefficients and container of the dataset it splits) and on every XML load
(`XmlIoSpimData2` → `setSplit`, the container is read for the unsplit views). `getCoefficients()` / `get` give a split view its unsplit
view's field for its part (`Coefficients.forPart`: a frame in units of the image size, so it holds at every pyramid level;
`TransformCoefficients.create` honours it, not written by `CoefficientsIO`), so affine fusion and the preview need nothing;
`getUnsplitCoefficients` is what the TPS gets. `put`/`remove`/`save` take unsplit views. A split of a split keeps none. Flatfields
need nothing: the flatfield loader sits below the split loader and both fusions open the images through it. BigStitcher-Spark's
`SplitDatasets` still writes `new IntensityAdjustments()` (fine once the XML is loaded, but the coefficients are not referenced).
Test `SplitIntensityTest`.

### Lesson: A Fusion Group Outside of the Bounding Box (2026-12-03)
The combiners take the number of dimensions from `images.get( 0 )`, so a fusion without any overlapping view threw
`IndexOutOfBoundsException: Index 0 out of bounds for length 0` (Stephan, Fiji with 9.0.12: a saved bounding box and a fusion
group, i.e. a timepoint/channel or a single view, that lies outside of it; "Currently Selected Views" / "All Views" cannot
cause it). `FusionTools.fuseVirtual` returned a constant-zero image there ("nothing to save..."), the rewrite lost the case.
Now `init` logs a warning and returns `Background.of( n )` (zeros) through the same conversion as any fused image, so the
empty image is the background of the other groups. `BlkThinPlateSplineFusion` had its own guard (`emptyBlockSupplier`, the
zero of the output type). Test `TestFusion.testFusionOutsideOfAllViews` (all fusion types).

### Lesson: The Minimum of the 8/16 Bit Range Was Not Subtracted (2026-12-03)
`convertToOutputType` replaces `RealUnsignedByteConverter` / `RealUnsignedShortConverter` by `LinearRange` (`value * scale +
offset`); the offset was `-min / (max - min)`, without the scale, since 2024-10-01. With a minimum other than 0 every fused
value was too high by `min * 65535 / (max - min)` (min 40, max 240: 67.3 gave 22063 instead of 8956), in the GUI and in
BigStitcher-Spark's `--minIntensity`; unnoticed because the dialog's default minimum is 0. Now `-min * scale`. The blocks
compute in float, so the result may differ from the converter by one gray level. Test `TestFusion.testIntensityRange`.

## 4D / 5D OME-ZARR Import

Axis order: TCZYX (in metadata) / XYZCT (data dimensions, reversed).

`OMEZARREntry.indices`:
- 3D: `null` or `[]`
- 4D: `[channelId]`
- 5D: `[channelId, timepointId]`

`AllenOMEZarrLoader.extract3DVolume()` slices dims `3 .. 3+len-1` from the back:
```java
RandomAccessibleInterval<T> out = omeZarrVolume;
for (int d = 3 + indices.length - 1; d >= 3; --d)
    out = Views.hyperSlice(out, d, indices[d - 3]);
```

### Lesson: Slice Dimension for 4D
`AllenOMEZarrLoader.java:119` — for 4D, slice **dimension 3**, not 4. (The 5D code path slices 4 then 3, but 4D only has dimensions 0..3.)

### `OMEZARR.java` Behavior
- Splits sizeC and sizeT init (4D has only sizeC)
- Allows 4D in dimension checks
- Smart fallbacks:
  - 4D with sizeC=1 → treat as 3D with pattern-based channels
  - 5D with sizeC=1 and sizeT=1 → treat as 3D with pattern-based views

Use case: multi-channel single-timepoint microscopy (e.g., multi-color fluorescence).

**Export not implemented** — import only. Fusion export creates 5D `[x,y,z,c=1,t=1]` which works for round-trips.

### XML Examples
```xml
<zgroup setup="0" tp="0" path="dataset.zarr" indicies="[0]"/>      <!-- 4D, channel 0 -->
<zgroup setup="1" tp="0" path="dataset.zarr" indicies="[1]"/>      <!-- 4D, channel 1 -->
<zgroup setup="0" tp="0" path="dataset.zarr" indicies="[0 0]"/>    <!-- 5D, c=0 t=0 -->
<zgroup setup="0" tp="1" path="dataset.zarr" indicies="[0 1]"/>    <!-- 5D, c=0 t=1 -->
```

## Oct-Tree Adaptive Image Splitting

Adaptively subdivides large images into tiles based on interest-point correspondence density. Regions with many correspondences (potential conflicts / multiple consensus sets) are split into smaller tiles; regions with few correspondences stay large. Useful for very large datasets where registration quality varies spatially.

### Files (`net.preibisch.mvrecon.process.splitting`)
- `SplitOctTree.java` — main algorithm
- `OctTreeSplitCriterion.java` — interface
- `CrossViewCorrespondenceCriterion.java` — simple count-based
- `ConsensusSetCriterion.java` — multi-consensus RANSAC-aware
- `SplitDistributeEvenly.java` — alternative uniform grid splitting
- `SplittingTools.java` — entry point utilities

### `OctTreeSplitCriterion` Interface
```java
List<SplitCorrespondence> loadCorrespondences(ViewId viewId);   // once per view
boolean shouldSplit(List<SplitCorrespondence> corrs);
default boolean canMerge(List<SplitCorrespondence> corrs);      // default: !shouldSplit
```

`SplitCorrespondence`:
- `double[] location` — local coords (for spatial partitioning)
- `int detectionId` — unique within the view
- `String corrViewKey` — `"timepointId_setupId"`
- `int consensusSetId` — RANSAC consensus set, or -1 for single-consensus mode

### Criteria
- **CrossViewCorrespondenceCriterion**: split when unique cross-view detections > threshold (default 20)
- **ConsensusSetCriterion** (multi-consensus): stop splitting when **either** unique detections ≤ threshold (default 12) **or** all corresponding views have correspondences from only one consensus set. Continue only if detections > threshold AND any view has > 1 consensus set.
  - Tolerance modes: `TOLERANCE_NONE`, `TOLERANCE_PERCENTAGE` (X% from other sets allowed), `TOLERANCE_COUNT` (N from other sets allowed)

**Why multi-consensus matters**: when RANSAC finds multiple transformation models in a view pair, that region likely contains parts of the sample that moved differently. Splitting isolates them for separate registration.

### Algorithm

#### Recursive Correspondence Partitioning
O(n log n) instead of naive O(n × intervals):
1. Load correspondences once per view at the start
2. As intervals split, partition correspondences (don't re-query)
3. Per dimension at split point `p` with overlap `minStepSize`:
   - `loc[d] < p - minStepSize` → lower child only
   - `loc[d] >= p + minStepSize` → upper child only
   - else → **both** children (overlap region)

#### Tile Overlap
All tiles overlap by `minStepSize` to support fake corresponding-point generation at boundaries and proper stitching post-processing.

#### Block Re-Merging
After splitting, adjacent blocks can be merged back if `canMerge` permits:
1. Full merge: 8 octants → parent
2. Half-space merges: 4 + 4 along each dim
3. Quadrant merges: 2 + 2 + 2 + 2
4. Individual octant merges within each octant

#### `minSplitLevels`
Force minimum split operations regardless of correspondence count:
- 0: fully adaptive (may not split at all)
- 1: at least once (up to 8 tiles)
- 2: at least twice (up to 64 tiles)

Validated upfront against tile-size constraints to prevent impossible configurations.

### Static vs Instance
- **Instance**: sequential, accumulates statistics. `splitter.setCurrentContext(viewId, tpId); splitter.split(input)`.
- **Static**: parallel-safe, returns `SplitStatistics`. `SplitOctTree.splitStatic(input, viewId, criterion, minStepSize, minSizeMultiplier, enableMerge, minSplitLevels)`.

### GUI
Standard `GenericDialog` flow:
```java
SplitOctTree.setupGUI(gd, data, minStepSize);  // criterion + parameters
gd.showDialog();
SplitOctTree splitter = SplitOctTree.queryGUI(gd, data, minStepSize);
```
Features: per-dimension min tile-size sliders (X, Y, Z), criterion choice, IP-label multi-select, tolerance mode for multi-consensus.

### Default Grouping for Split Datasets
When opening a Split dataset in Data Explorer:
- **Group Tiles** is ON by default
- **Group Illuminations** is OFF by default

Detected via `isSplitDataset()` checking for `SplitViewerImgLoader` / `SplitMultiResolutionImgLoader`.

## Data Explorer (plugin `Data_Explorer`)

Closing the ViewSetup Explorer it opened brings the XML chooser back (`ViewSetupExplorer.setOnQuit`, run at the end of `quit()`
in a new plugin thread; what BigStitcher's `StitchingExplorer.quit()` does; Stephan 2026-11-01). Explorers opened elsewhere
(`Split_Views`) have no `onQuit` and do nothing on close.

## House Rules

- **Never commit without explicit user consent.**
- Branch state: read `git status` / `git log` — don't rely on stale notes here.
- Build: `mvn compile`. Java 21 (`maven-enforcer-plugin` requires JDK 21+).
