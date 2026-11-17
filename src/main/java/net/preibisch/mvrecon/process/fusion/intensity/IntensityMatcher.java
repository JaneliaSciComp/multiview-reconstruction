/*-
 * #%L
 * Software for the reconstruction of multi-view microscopic acquisitions
 * like Selective Plane Illumination Microscopy (SPIM) Data.
 * %%
 * Copyright (C) 2012 - 2026 Multiview Reconstruction developers.
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 2 of the
 * License, or (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-2.0.html>.
 * #L%
 */
package net.preibisch.mvrecon.process.fusion.intensity;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import mpicbg.models.AffineModel1D;
import mpicbg.models.Model;
import mpicbg.models.PointMatch;
import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.FinalInterval;
import net.imglib2.FinalRealInterval;
import net.imglib2.Interval;
import net.imglib2.Localizable;
import net.imglib2.Point;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessible;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.RealInterval;
import net.imglib2.RealPoint;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.blocks.BlockInterval;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgFactory;
import net.imglib2.img.basictypeaccess.array.ArrayDataAccess;
import net.imglib2.position.FunctionRandomAccessible;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.realtransform.RealViews;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.IntType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.util.Cast;
import net.imglib2.util.IntervalIndexer;
import net.imglib2.util.Intervals;
import net.imglib2.util.LinAlgHelpers;
import net.imglib2.util.Pair;
import net.imglib2.util.ValuePair;
import net.preibisch.mvrecon.process.fusion.intensity.mpicbg.FlattenedMatches;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.overlap.ParallelepipedOverlap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.imglib2.util.Intervals.intersect;
import static net.imglib2.util.Intervals.isEmpty;
import static net.imglib2.view.fluent.RandomAccessibleIntervalView.Extension.border;
import static net.imglib2.view.fluent.RandomAccessibleIntervalView.Extension.zero;
import static net.imglib2.view.fluent.RandomAccessibleView.Interpolation.nearestNeighbor;

class IntensityMatcher {

	private static final Logger LOG = LoggerFactory.getLogger(IntensityMatcher.class);

	final AbstractSpimData<?> spimData;

	/**
	 * Transforms global coordinates into render space (which is rasterized for sampling mask and intensity voxels).
	 */
	private final AffineTransform3D renderScale;

	private final int[] numCoefficients;

	private final Map<ViewId, TileInfo> tileInfos = new ConcurrentHashMap<>();

	private final UnbleachFunction unbleach;

	/**
	 * Whether an earlier view has bleached a voxel only where it is valid ({@code true}), or wherever its footprint
	 * covers the voxel ({@code false}).
	 */
	private final boolean maskedBleaching;

	/**
	 * @param spimData
	 * @param renderScale
	 * 		at which scale to sample images. For example, {@code renderScale = 0.25} means using 4 x downsampled images.
	 * @param coefficientsSize
	 * @param unbleach
	 */
	IntensityMatcher(
			final AbstractSpimData<?> spimData,
			final double renderScale,
			final int[] coefficientsSize,
			final UnbleachFunction unbleach
	) {
		this(spimData, renderScale, coefficientsSize, unbleach, false);
	}

	/**
	 * @param spimData
	 * 		the dataset. If it is a {@code SpimData2}, the masks of its views count ({@code getViewMasks()}): a voxel
	 * 		is matched only where both views are valid, i.e. where they have data and inside their masks
	 * @param renderScale
	 * 		at which scale to sample images. For example, {@code renderScale = 0.25} means using 4 x downsampled images.
	 * @param coefficientsSize
	 * @param unbleach
	 * @param maskedBleaching
	 * 		whether an earlier view counts as having bleached a voxel only where the earlier view is valid (its
	 * 		masks count); {@code false}: wherever its footprint covers the voxel
	 */
	IntensityMatcher(
			final AbstractSpimData<?> spimData,
			final double renderScale,
			final int[] coefficientsSize,
			final UnbleachFunction unbleach,
			final boolean maskedBleaching
	) {
		this.spimData = spimData;
		this.numCoefficients = coefficientsSize;
		this.unbleach = unbleach;
		this.maskedBleaching = maskedBleaching;
		this.renderScale = new AffineTransform3D();
		this.renderScale.scale(renderScale);
	}

	IntensityMatcher(
			final AbstractSpimData<?> spimData,
			final double renderScale,
			final int[] coefficientsSize
	) {
		this(spimData, renderScale, coefficientsSize, (v, i) -> v);
	}

    /**
     * Match using RANSAC (with an {@code AffineModel1D})
     *
     * @param view1
     * @param view1Bleachers
     * @param view2
     * @param view2Bleachers
     * @param minIntensity threshold for intensities to consider for RANSAC, anything below that value will be discarded
     * @param maxIntensity threshold for intensities to consider for RANSAC, anything above that value will be discarded
     * @param minNumCandidates minimum number of (non-discarded) overlapping pixels required to consider two coefficient regions overlapping
     * @param iterations number of RANSAC iterations (only for RANSAC)
     * @param maxEpsilon maximal allowed transfer error (only for RANSAC)
     * @param minInlierRatio minimal number of inliers to number of candidates (only for RANSAC)
     * @param minNumInliers minimally required absolute number of inliers (only for RANSAC)
     * @param maxTrust reject candidates with a cost larger than maxTrust * median cost (only for RANSAC)
     * @return
     */
    public List<CoefficientMatch> match(
            final ViewId view1,
            final List<ViewId> view1Bleachers,
            final ViewId view2,
            final List<ViewId> view2Bleachers,
            final double minIntensity,
            final double maxIntensity,
            final int minNumCandidates,
            final int iterations,
            final double maxEpsilon,
            final double minInlierRatio,
            final int minNumInliers,
            final double maxTrust
    ) {
        return match(view1, view1Bleachers, view2, view2Bleachers, minIntensity, maxIntensity, minNumCandidates,
                new AffineModel1D(), iterations, maxEpsilon, minInlierRatio, minNumInliers, maxTrust);
    }

    /**
     * Match using RANSAC with the given model
     *
     * @param view1
     * @param view1Bleachers
     * @param view2
     * @param view2Bleachers
     * @param minIntensity threshold for intensities to consider for RANSAC, anything below that value will be discarded
     * @param maxIntensity threshold for intensities to consider for RANSAC, anything above that value will be discarded
     * @param minNumCandidates minimum number of (non-discarded) overlapping pixels required to consider two coefficient regions overlapping
     * @param ransacModel 1D model to fit with RANSAC ({@code AffineModel1D}, {@code TranslationModel1D},
     *        or any {@code InterpolatedAffineModel1D}); it is copied, the given instance is never modified
     * @param iterations number of RANSAC iterations (only for RANSAC)
     * @param maxEpsilon maximal allowed transfer error (only for RANSAC)
     * @param minInlierRatio minimal number of inliers to number of candidates (only for RANSAC)
     * @param minNumInliers minimally required absolute number of inliers (only for RANSAC)
     * @param maxTrust reject candidates with a cost larger than maxTrust * median cost (only for RANSAC)
     * @return
     */
    public List<CoefficientMatch> match(
            final ViewId view1,
            final List<ViewId> view1Bleachers,
            final ViewId view2,
            final List<ViewId> view2Bleachers,
            final double minIntensity,
            final double maxIntensity,
            final int minNumCandidates,
            final Model<?> ransacModel,
            final int iterations,
            final double maxEpsilon,
            final double minInlierRatio,
            final int minNumInliers,
            final double maxTrust
    ) {
        final IntensityMatchingFilter filter = new RansacIntensityMatchingFilter(
                ransacModel,
                iterations, maxEpsilon, minInlierRatio, minNumInliers, maxTrust);
        return match(view1, view1Bleachers, view2, view2Bleachers, minIntensity, maxIntensity, minNumCandidates, filter);
    }

    /**
     * Match using Histograms (with an {@code AffineModel1D})
     *
     * @param view1
     * @param view1Bleachers
     * @param view2
     * @param view2Bleachers
     * @param minIntensity threshold for intensities to consider for RANSAC, anything below that value will be discarded
     * @param maxIntensity threshold for intensities to consider for RANSAC, anything above that value will be discarded
     * @param minNumCandidates minimum number of (non-discarded) overlapping pixels required to consider two coefficient regions overlapping
     * @return
     */
    public List<CoefficientMatch> match(
            final ViewId view1,
            final List<ViewId> view1Bleachers,
            final ViewId view2,
            final List<ViewId> view2Bleachers,
            final double minIntensity,
            final double maxIntensity,
            final int minNumCandidates
    ) {
        return match(view1, view1Bleachers, view2, view2Bleachers, minIntensity, maxIntensity, minNumCandidates,
                new AffineModel1D());
    }

    /**
     * Match using Histograms with the given model
     *
     * @param view1
     * @param view1Bleachers
     * @param view2
     * @param view2Bleachers
     * @param minIntensity threshold for intensities to consider for RANSAC, anything below that value will be discarded
     * @param maxIntensity threshold for intensities to consider for RANSAC, anything above that value will be discarded
     * @param minNumCandidates minimum number of (non-discarded) overlapping pixels required to consider two coefficient regions overlapping
     * @param model 1D model to fit to the matched histogram quantiles ({@code AffineModel1D}, {@code TranslationModel1D},
     *        or any {@code InterpolatedAffineModel1D}); it is copied, the given instance is never modified
     * @return
     */
    public List<CoefficientMatch> match(
            final ViewId view1,
            final List<ViewId> view1Bleachers,
            final ViewId view2,
            final List<ViewId> view2Bleachers,
            final double minIntensity,
            final double maxIntensity,
            final int minNumCandidates,
            final Model<?> model
    ) {
        return match(view1, view1Bleachers, view2, view2Bleachers, minIntensity, maxIntensity, minNumCandidates,
                model, HistogramIntensityMatchingFilter.DEFAULT_NUM_SAMPLES);
    }

    /**
     * Match using Histograms with the given model and quantile sample count
     *
     * @param view1
     * @param view1Bleachers
     * @param view2
     * @param view2Bleachers
     * @param minIntensity threshold for intensities to consider for RANSAC, anything below that value will be discarded
     * @param maxIntensity threshold for intensities to consider for RANSAC, anything above that value will be discarded
     * @param minNumCandidates minimum number of (non-discarded) overlapping pixels required to consider two coefficient regions overlapping
     * @param model 1D model to fit to the matched histogram quantiles ({@code AffineModel1D}, {@code TranslationModel1D},
     *        or any {@code InterpolatedAffineModel1D}); it is copied, the given instance is never modified
     * @param numSamples number of quantile samples taken from each intensity distribution for the model fit
     * @return
     */
    public List<CoefficientMatch> match(
            final ViewId view1,
            final List<ViewId> view1Bleachers,
            final ViewId view2,
            final List<ViewId> view2Bleachers,
            final double minIntensity,
            final double maxIntensity,
            final int minNumCandidates,
            final Model<?> model,
            final int numSamples
    ) {
        final IntensityMatchingFilter filter = new HistogramIntensityMatchingFilter(model, numSamples);
        return match(view1, view1Bleachers, view2, view2Bleachers, minIntensity, maxIntensity, minNumCandidates, filter);
    }

    /**
     * Match by the ratio of the medians of the voxels both views see above {@code minIntensity} (a pure gain per
     * pair of coefficient regions, see {@link MedianIntensityMatchingFilter}).
     */
    public List<CoefficientMatch> matchMedians(
            final ViewId view1,
            final List<ViewId> view1Bleachers,
            final ViewId view2,
            final List<ViewId> view2Bleachers,
            final double minIntensity,
            final double maxIntensity,
            final int minNumCandidates
    ) {
        return match(view1, view1Bleachers, view2, view2Bleachers, minIntensity, maxIntensity, minNumCandidates,
                new MedianIntensityMatchingFilter());
    }

    /**
     *
     * @param view1
     * @param view1Bleachers
     * @param view2
     * @param view2Bleachers
     * @param minIntensity threshold for intensities to consider for RANSAC, anything below that value will be discarded
     * @param maxIntensity threshold for intensities to consider for RANSAC, anything above that value will be discarded
     * @param minNumCandidates minimum number of (non-discarded) overlapping pixels required to consider two coefficient regions overlapping
     * @param filter {@link RansacIntensityMatchingFilter} or {@link HistogramIntensityMatchingFilter}
     * @return
     */
    public List<CoefficientMatch> match(
            final ViewId view1,
            final List<ViewId> view1Bleachers,
            final ViewId view2,
            final List<ViewId> view2Bleachers,
            final double minIntensity,
            final double maxIntensity,
            final int minNumCandidates,
            final IntensityMatchingFilter filter
    ) {
        final TileInfo t1 = getTileInfo(view1);
        final TileInfo t2 = getTileInfo(view2);

        // Find the overlap between the ViewIds (in global coordinates).
        // This is where we need to look for overlapping CoefficientRegions.
        final RealInterval overlap = getOverlap(t1, t2);
        if (Intervals.isEmpty(overlap))
            return Collections.emptyList();

        // Bounding boxes are exact only for tiles whose footprint and CoefficientRegions are boxes along the
        // global axes. Those of any other tile (rotated, affine-registered, sheared) are parallelepipeds, whose
        // bounding boxes can be far larger than they are (a sheared tile of a long scan), so for such tiles what
        // the bounding boxes select is tested exactly: the tiles, their CoefficientRegions, and the pairs of them.
        final boolean exact = !(t1.axisAligned && t2.axisAligned);
        final double[][] footprint1 = exact ? t1.footprintCorners() : null;
        final double[][] footprint2 = exact ? t2.footprintCorners() : null;
        if (exact && !ParallelepipedOverlap.intersects(footprint1, footprint2))
            return Collections.emptyList();

        // Now find out for which CoefficientRegions (transformed into global
        // coordinates) the intersection with overlap is non-empty. Those are
        // candidate regions for matching between tiles.
        final List<CoefficientRegion> r1s = overlappingCoefficientRegions(t1, overlap, footprint2);
        final List<CoefficientRegion> r2s = overlappingCoefficientRegions(t2, overlap, footprint1);

        // Find intersecting CoefficientRegion pairs.
        final List<Pair<CoefficientRegion, CoefficientRegion>> pairs = new ArrayList<>();
        for (final CoefficientRegion r1 : r1s) {
            for (final CoefficientRegion r2 : r2s) {
                if (!isEmpty(intersect(r1.wbounds, r2.wbounds))
                        && (!exact || ParallelepipedOverlap.intersects(r1.corners, r2.corners))) {
                    pairs.add(new ValuePair<>(r1, r2));
                }
            }
        }

        LOG.debug("found {} CoefficientRegions of t1 in overlap.", r1s.size());
        LOG.debug("found {} CoefficientRegions of t2 in overlap.", r2s.size());
        LOG.debug("found {} CoefficientRegion pairs.", pairs.size());

        final List<RandomAccess<UnsignedByteType>> view1BleacherMasks = view1Bleachers.stream()
                .map(this::scaleBleacher)
                .map(RandomAccessible::randomAccess)
                .collect(Collectors.toList());
        final List<RandomAccess<UnsignedByteType>> view2BleacherMasks = view2Bleachers.stream()
                .map(this::scaleBleacher)
                .map(RandomAccessible::randomAccess)
                .collect(Collectors.toList());

        // Next steps:
        // [ ] blk optimizations? E.g., render and match single line from both coefficient masks?

        final int mipmapLevel1 = bestMipmapLevel(renderScale, t1);
        final int mipmapLevel2 = bestMatchingMipmapLevel(renderScale, t2, getPixelSize(t1, mipmapToRenderCoordinates(t1, mipmapLevel1, renderScale)));
        LOG.debug("using mipmapLevel {} for t1, mipmapLevel {} for t2", mipmapLevel1, mipmapLevel2);

        final RandomAccessible<? extends RealType<?>> scaledTile1 = Cast.unchecked(scaleTile(t1, mipmapLevel1, renderScale));
        final RandomAccessible<? extends RealType<?>> scaledTile2 = Cast.unchecked(scaleTile(t2, mipmapLevel2, renderScale));

        // Where the sampled voxels of the tiles are valid; null for a tile all of whose voxels are
        // (a sheared tile is not valid in the padding of its image, a tile with a mask only inside it)
        final RandomAccessible<UnsignedByteType> scaledValid1 = scaleValidRegion(t1, mipmapLevel1, renderScale);
        final RandomAccessible<UnsignedByteType> scaledValid2 = scaleValidRegion(t2, mipmapLevel2, renderScale);

        final List<CoefficientMatch> coefficientMatches = new ArrayList<>();
        for (final Pair<CoefficientRegion, CoefficientRegion> pair : pairs) {
            final CoefficientRegion r1 = pair.getA();
            final CoefficientRegion r2 = pair.getB();

            final FinalRealInterval intersection = intersect(r1.wbounds, r2.wbounds);
            final FinalRealInterval scaledIntersection = renderScale.estimateBounds(intersection);
            final Interval renderInterval = Intervals.smallestContainingInterval(scaledIntersection);

            // The voxels of the render grid to look at, line by line. Boxes along the global axes share
            // their renderInterval; for other regions that box is tightened, and of each line only the
            // voxels that can lie in both regions are looked at.
            final SampleLines lines = exact
                    ? SampleLines.tight(renderInterval, renderScale, t1, r1, t2, r2)
                    : SampleLines.all(renderInterval);
            final FlattenedMatches flatCandidates = new FlattenedMatches(1, lines.capacity());
            flatCandidates.setWeighted(false);
//			final List<PointMatch> candidates = new ArrayList<>(numElements);

            final RandomAccessible<UnsignedByteType> mask1 = scaleTileCoefficient(renderScale, t1, r1.index);
            final RandomAccessible<UnsignedByteType> mask2 = scaleTileCoefficient(renderScale, t2, r2.index);

            final RandomAccess<UnsignedByteType> raMask1 = mask1.randomAccess();
            final RandomAccess<UnsignedByteType> raMask2 = mask2.randomAccess();
            final RandomAccess<? extends RealType<?>> raTile1 = scaledTile1.randomAccess();
            final RandomAccess<? extends RealType<?>> raTile2 = scaledTile2.randomAccess();
            final RandomAccess<UnsignedByteType> raValid1 = scaledValid1 == null ? null : scaledValid1.randomAccess();
            final RandomAccess<UnsignedByteType> raValid2 = scaledValid2 == null ? null : scaledValid2.randomAccess();

            final boolean hasMinIntensity = Double.isFinite( minIntensity );
            final boolean hasMaxIntensity = Double.isFinite( maxIntensity );

            // flat iteration order (x runs fastest), as the Cursors over renderInterval had it
            final long[] position = new long[3];
            final long[] range = new long[2];
            final Point pos = Point.wrap(position);
            for (long line = 0; line < lines.numLines(); ++line) {
                lines.range(line, range);
                if (range[0] > range[1])
                    continue;
                lines.setLine(line, position);
                for (long x = range[0]; x <= range[1]; ++x) {
                    position[0] = x;
                    final boolean m1 = raMask1.setPositionAndGet(pos).get() != 0;
                    final boolean m2 = raMask2.setPositionAndGet(pos).get() != 0;
                    if (m1 && m2) {
                        // a voxel is used only where both tiles are valid (nearest neighbour: the sampled voxels)
                        if (raValid1 != null && raValid1.setPositionAndGet(pos).get() == 0)
                            continue;
                        if (raValid2 != null && raValid2.setPositionAndGet(pos).get() == 0)
                            continue;

                        raTile1.setPosition(pos);
                        double p = raTile1.get().getRealDouble();
                        if ( ( hasMinIntensity && p < minIntensity ) || ( hasMaxIntensity && p > maxIntensity ) )
                            continue;

                        raTile2.setPosition(pos);
                        double q = raTile2.get().getRealDouble();
                        if ( ( hasMinIntensity && q < minIntensity ) || ( hasMaxIntensity && q > maxIntensity ) )
                            continue;

                        int numBleaches1 = 0;
                        for (final RandomAccess<UnsignedByteType> b : view1BleacherMasks) {
                            if (b.setPositionAndGet(pos).get() != 0)
                                ++numBleaches1;
                        }
                        p = unbleach.unbleach(p, numBleaches1);

                        int numBleaches2 = 0;
                        for (final RandomAccess<UnsignedByteType> b : view2BleacherMasks) {
                            if (b.setPositionAndGet(pos).get() != 0)
                                ++numBleaches2;
                        }
                        q = unbleach.unbleach(q, numBleaches2);

                        flatCandidates.put(p, q, 1);
                    }
                }
            }
            flatCandidates.flip();

            final List<PointMatch> reducedMatches = new ArrayList<>();
            if (flatCandidates.size() > minNumCandidates) {
                filter.filter(flatCandidates, reducedMatches);
                if (reducedMatches.isEmpty()) {
                    LOG.debug("({}, {}) not matched", r1.index, r2.index);
                } else {
                    LOG.debug("({}, {}) matched: {}", r1.index, r2.index, filter.model());
                }
            }
            coefficientMatches.add(new CoefficientMatch(r1.index, r2.index, flatCandidates.size(), reducedMatches));
        }
        return coefficientMatches;
    }

    private static RandomAccessible<UnsignedByteType> scaleTileCoefficient(final AffineTransform3D renderScale, final TileInfo tile, final int coeff) {
		final int[] coeffPos = new int[3];
		IntervalIndexer.indexToPosition(coeff, tile.numCoeffs, coeffPos);
		return scaleTileCoefficient(renderScale, tile, coeffPos);
	}

	private static RandomAccessible<UnsignedByteType> scaleTileCoefficient(final AffineTransform3D renderScale, final TileInfo tile, final int[] coeffPos) {
		final AffineTransform3D scaleToGrid = new AffineTransform3D();
		scaleToGrid.set(tile.coeffBoundsToWorldTransform.inverse());
		scaleToGrid.concatenate(renderScale.inverse());
		final Supplier<BiConsumer<Localizable, ? super UnsignedByteType>> supplier = () -> {
			final RealPoint gridRealPos = new RealPoint(3);
			return (pos, value) -> {
				scaleToGrid.apply(pos, gridRealPos);
				for (int d = 0; d < 3; ++d) {
					if (coeffPos[d] != (int) Math.floor(gridRealPos.getDoublePosition(d))) {
						value.set(0);
						return;
					}
				}
				value.set(1);
			};
		};
		return new FunctionRandomAccessible<>(3, supplier, UnsignedByteType::new);
	}

	private static RandomAccessible<UnsignedByteType> scaleTileBounds(final AffineTransform3D renderScale, final TileInfo tile) {
		final AffineTransform3D scaleToUnit = new AffineTransform3D();
		scaleToUnit.set(tile.unitBoundsToWorldTransform.inverse());
		scaleToUnit.concatenate(renderScale.inverse());
		final Supplier<BiConsumer<Localizable, ? super UnsignedByteType>> supplier = () -> {
			final RealPoint gridRealPos = new RealPoint(3);
			return (pos, value) -> {
				scaleToUnit.apply(pos, gridRealPos);
				for (int d = 0; d < 3; ++d) {
					if (0 != (int) Math.floor(gridRealPos.getDoublePosition(d))) {
						value.set(0);
						return;
					}
				}
				value.set(1);
			};
		};
		return new FunctionRandomAccessible<>(3, supplier, UnsignedByteType::new);
	}

	/**
	 * Where an earlier view has bleached, on the render grid: 1 where the footprint of the view covers the voxel
	 * (its grid box from {@code -0.5} to {@code max + 0.5}: the image of an ordinary view, the raw stack of a sheared
	 * one, never the padding of its canvas), 0 elsewhere; the mask of the view does not count. With masked
	 * bleaching, the pixel of the view that is closest to the voxel (the closest pixel of the raw stack, for a
	 * sheared view) has to be valid in the mask of the view as well; without masks that is the footprint again.
	 *
	 * @param bleacher
	 * 		the earlier view
	 *
	 * @return mask of the voxels that {@code bleacher} has bleached
	 */
	RandomAccessible<UnsignedByteType> scaleBleacher(final ViewId bleacher) {
		final TileInfo tile = getTileInfo(bleacher);
		final ValidPixels.OfBox valid = maskedBleaching ? tile.getValidPixels() : null;
		return valid == null ? scaleTileBounds(renderScale, tile) : scaleTileBounds(renderScale, tile, valid);
	}

	private static RandomAccessible<UnsignedByteType> scaleTileBounds(final AffineTransform3D renderScale, final TileInfo tile, final ValidPixels.OfBox valid) {
		final AffineTransform3D scaleToUnit = new AffineTransform3D();
		scaleToUnit.set(tile.unitBoundsToWorldTransform.inverse());
		scaleToUnit.concatenate(renderScale.inverse());
		final long[] size = tile.gridDimensions.dimensionsAsLongArray();
		final Supplier<BiConsumer<Localizable, ? super UnsignedByteType>> supplier = () -> {
			final RealPoint gridRealPos = new RealPoint(3);
			final long[] pixel = new long[3];
			final ValidPixels.OfBox.Lookup lookup = valid.lookup();
			return (pos, value) -> {
				scaleToUnit.apply(pos, gridRealPos);
				for (int d = 0; d < 3; ++d) {
					final double u = gridRealPos.getDoublePosition(d);
					if (0 != (int) Math.floor(u)) {
						value.set(0);
						return;
					}
					// u in [0, 1) is the grid box from -0.5 to max + 0.5: the closest pixel
					pixel[d] = Math.min(size[d] - 1, (long) Math.floor(u * size[d]));
				}
				value.set(lookup.isValid(pixel[0], pixel[1], pixel[2]) ? 1 : 0);
			};
		};
		return new FunctionRandomAccessible<>(3, supplier, UnsignedByteType::new);
	}

	/**
	 * Return the valid region of the image of the {@code tile} at the specified {@code renderScale}, looked up as
	 * {@link #scaleTile} looks up the image: the value at a voxel of the render grid is the validity of the image
	 * voxel that is sampled there (nearest neighbour). Beyond the image, where {@code scaleTile} repeats the border
	 * of the image, nothing is valid.
	 *
	 * @param tile
	 * 		tile to take the valid region from
	 * @param mipmapLevel
	 * 		resolution level of the source image
	 * @param renderScale
	 * 		transforms global coordinates to coordinates of the returned RandomAccessible
	 *
	 * @return transformed valid region (0 where the sampled voxel is not valid), or {@code null} if every voxel of
	 * 		the image is valid
	 */
	private static RandomAccessible<UnsignedByteType> scaleValidRegion(final TileInfo tile, final int mipmapLevel, final AffineTransform3D renderScale) {
		final RandomAccessibleInterval<UnsignedByteType> valid = tile.getValidMask(mipmapLevel);
		if (valid == null)
			return null;
		final AffineTransform3D transform = mipmapToRenderCoordinates(tile, mipmapLevel, renderScale);
		return RealViews.affine(valid.view()
						.extend(zero()).interpolate(nearestNeighbor()),
				transform);
	}

	/**
	 * The voxels of the render grid at which a pair of coefficient regions is sampled: the lines (along x) of an
	 * interval, and of each line the first and the last voxel to look at. The lines are in flat order (y runs faster
	 * than z). The part of a line is computed when it is asked for; nothing is kept per line.
	 */
	static final class SampleLines {

		private final Interval interval;

		private final long numLines;

		/**
		 * render grid to the coefficient grids of the two tiles (row packed) and the positions of the two regions
		 * in them; null: every line whole
		 */
		private final double[][] toGrid;
		private final long[][] cell;

		private final long numVoxels;

		private SampleLines(final Interval interval, final long numLines, final double[][] toGrid, final long[][] cell) {
			this.interval = interval;
			this.numLines = numLines;
			this.toGrid = toGrid;
			this.cell = cell;

			if (toGrid == null) {
				this.numVoxels = numLines == 0 ? 0 : Intervals.numElements(interval);
			} else {
				long n = 0;
				final long[] range = new long[2];
				for (long line = 0; line < numLines; ++line) {
					range(line, range);
					if (range[1] >= range[0])
						n += range[1] - range[0] + 1;
				}
				this.numVoxels = n;
			}
		}

		/**
		 * Every voxel of {@code interval}.
		 */
		static SampleLines all(final Interval interval) {
			return new SampleLines(interval, interval.dimension(1) * interval.dimension(2), null, null);
		}

		/**
		 * The voxels at which two coefficient regions that are not boxes along the global axes can overlap. The
		 * bounding box of a slanted region is far larger than the region, and so is the intersection of two such
		 * boxes; here the box is the one around what the two regions (parallelepipeds) share, and each line of it
		 * is cut to the voxels that lie in both regions. The cut is conservative (one voxel more at either end):
		 * whether a voxel lies in a region is still decided voxel by voxel, by the masks of the regions.
		 *
		 * @param renderInterval
		 * 		the intersection of the bounding boxes of the two regions on the render grid
		 * @param renderScale
		 * 		transforms global coordinates to the render grid
		 */
		static SampleLines tight(
				final Interval renderInterval,
				final AffineTransform3D renderScale,
				final TileInfo t1,
				final CoefficientRegion r1,
				final TileInfo t2,
				final CoefficientRegion r2
		) {
			final SampleLines none = new SampleLines(renderInterval, 0, null, null);

			// the box around what the two regions share, in global coordinates
			final RealInterval shared = ParallelepipedOverlap.intersectionBounds(
					unitCube(r1.position), t1.coeffBoundsToWorldTransform,
					unitCube(r2.position), t2.coeffBoundsToWorldTransform);
			if (shared == null)
				return none;

			// on the render grid, with a margin against rounding, and never more than renderInterval
			final RealInterval scaled = renderScale.estimateBounds(shared);
			final long[] min = new long[3];
			final long[] max = new long[3];
			for (int d = 0; d < 3; ++d) {
				min[d] = Math.max(renderInterval.min(d), (long) Math.floor(scaled.realMin(d) - MARGIN));
				max[d] = Math.min(renderInterval.max(d), (long) Math.ceil(scaled.realMax(d) + MARGIN));
				if (min[d] > max[d])
					return none;
			}
			final Interval interval = new FinalInterval(min, max);

			// render grid to the coefficient grids of the two tiles, as the masks of the regions compute it
			final double[][] toGrid = { toGrid(t1, renderScale).getRowPackedCopy(), toGrid(t2, renderScale).getRowPackedCopy() };
			final long[][] cell = { r1.position, r2.position };

			return new SampleLines(interval, interval.dimension(1) * interval.dimension(2), toGrid, cell);
		}

		/**
		 * The voxels of a line to look at.
		 *
		 * @param line
		 * 		index of the line
		 * @param range
		 * 		is set to the first and the last voxel (their x); the last is smaller than the first if there is none
		 */
		void range(final long line, final long[] range) {
			final long min = interval.min(0), max = interval.max(0);
			if (toGrid == null) {
				range[0] = min;
				range[1] = max;
				return;
			}

			final long ny = interval.dimension(1);
			final long y = interval.min(1) + line % ny;
			final long z = interval.min(2) + line / ny;
			final double width = interval.dimension(0);

			// the part [lo, hi] of the line that lies in both regions: region c of a tile is where
			// c <= g(x) < c + 1 in every dimension of its coefficient grid, g(x) = a * x + b along the line
			double lo = min, hi = max;
			for (int t = 0; t < 2 && lo <= hi; ++t) {
				final double[] m = toGrid[t];
				for (int d = 0; d < 3 && lo <= hi; ++d) {
					final double a = m[4 * d];
					final double b = m[4 * d + 1] * y + m[4 * d + 2] * z + m[4 * d + 3];
					final double c = cell[t][d];
					if (Math.abs(a) * width < FLAT) {
						// the line does not move through the regions in this dimension: all of it or none
						final double g = a * min + b;
						if (g < c - MARGIN || g > c + 1 + MARGIN)
							hi = lo - 1;
					} else {
						final double x0 = (c - b) / a, x1 = (c + 1 - b) / a;
						lo = Math.max(lo, Math.min(x0, x1));
						hi = Math.min(hi, Math.max(x0, x1));
					}
				}
			}

			if (lo <= hi) {
				// one voxel more at either end: the masks of the regions decide
				range[0] = Math.max(min, (long) Math.ceil(lo) - 1);
				range[1] = Math.min(max, (long) Math.floor(hi) + 1);
			} else {
				range[0] = 0;
				range[1] = -1;
			}
		}

		/** by how much boxes and lines are widened against rounding, in voxels of the render grid and in coefficient regions */
		private static final double MARGIN = 1e-3;

		/** a line that moves less than this (in coefficient regions) through a dimension of a coefficient grid does not cross its regions */
		private static final double FLAT = 1e-6;

		private static RealInterval unitCube(final long[] position) {
			return new FinalRealInterval(
					new double[] {position[0], position[1], position[2]},
					new double[] {position[0] + 1, position[1] + 1, position[2] + 1});
		}

		private static AffineTransform3D toGrid(final TileInfo tile, final AffineTransform3D renderScale) {
			final AffineTransform3D scaleToGrid = new AffineTransform3D();
			scaleToGrid.set(tile.coeffBoundsToWorldTransform.inverse());
			scaleToGrid.concatenate(renderScale.inverse());
			return scaleToGrid;
		}

		long numLines() {
			return numLines;
		}

		/** sets y and z of {@code position} to those of a line */
		void setLine(final long line, final long[] position) {
			final long ny = interval.dimension(1);
			position[1] = interval.min(1) + line % ny;
			position[2] = interval.min(2) + line / ny;
		}

		/** @return the number of voxels of all lines */
		long numVoxels() {
			return numVoxels;
		}

		/**
		 * @return the number of voxels of all lines, which bounds the number of voxels the two regions share
		 */
		int capacity() {
			if (numVoxels > Integer.MAX_VALUE - 8)
				throw new IllegalStateException("Two coefficient regions overlap in " + numVoxels + " voxels of the render grid, too many to match. Please use a smaller render scale or more coefficients.");
			return (int) numVoxels;
		}
	}

	private static RandomAccessible<IntType> scaleTileCoefficients(final AffineTransform3D renderScale, final TileInfo tile) {
		final AffineTransform3D scaleToGrid = new AffineTransform3D();
		scaleToGrid.set(tile.coeffBoundsToWorldTransform.inverse());
		scaleToGrid.concatenate(renderScale.inverse());
		final Supplier<BiConsumer<Localizable, ? super IntType>> supplier = () -> {
			final int[] cpos = new int[3];
			final BiConsumer<Localizable, int[]> toCoeffGrid = toGrid(scaleToGrid);
			return (pos, value) -> {
				toCoeffGrid.accept(pos, cpos);
				for (int d = 0; d < 3; ++d) {
					if (cpos[d] < 0 || cpos[d] >= tile.numCoeffs[d]) {
						value.set(-1);
						return;
					}
				}
				final int ci = IntervalIndexer.positionToIndex(cpos, tile.numCoeffs);
				value.set(ci);
			};
		};
		return new FunctionRandomAccessible<>(3, supplier, IntType::new);
	}

	private static BiConsumer<Localizable, int[]> toGrid(AffineTransform3D toGridTransform) {
		final RealPoint gridRealPos = new RealPoint(3);
		return (pos, cpos) -> {
			toGridTransform.apply(pos, gridRealPos);
			cpos[0] = (int) Math.floor(gridRealPos.getDoublePosition(0));
			cpos[1] = (int) Math.floor(gridRealPos.getDoublePosition(1));
			cpos[2] = (int) Math.floor(gridRealPos.getDoublePosition(2));
		};
	}

	TileInfo getTileInfo(final ViewId viewId) {
		return tileInfos.computeIfAbsent(viewId, v -> new TileInfo(numCoefficients, spimData, v));
	}

	/**
	 * Return a linearly interpolated view of the {@code tile} at the specified {@code renderScale}.
	 *
	 * @param tile
	 * 		tile to take the source image from
	 * @param mipmapLevel
	 * 		resolution level of the source image to use
	 * @param renderScale
	 * 		transforms global coordinates to coordinates of the returned RandomAccessible
	 *
	 * @return transformed view
	 */
	private static RandomAccessible<?> scaleTile(final TileInfo tile, final int mipmapLevel, final AffineTransform3D renderScale) {
		final AffineTransform3D transform = mipmapToRenderCoordinates(tile, mipmapLevel, renderScale);
		// nearest neighbour, NOT nLinear: interpolation is for rendering. Smoothing both views
		// onto the render grid biases the intensity DISTRIBUTIONS the matcher measures (it also
		// used to round every sample, since the interpolation ran in the integer pixel type).
		return RealViews.affine(tile.getImage(mipmapLevel).view()
						.extend(border()).interpolate(nearestNeighbor()),
				transform);
	}

	/**
	 * Find the mipmap level with {@link #getPixelSize pixel-size} closest to {@code targetPixelSize}.
	 *
	 * @param renderScale
	 * 		transforms global coordinates to target coordinates (where pixel-size is measured).
	 * @param tile
	 * 		tile to take mipmap levels from
	 * @param targetPixelSize
	 * 		desired pixel size
	 *
	 * @return mipmap level index
	 */
	private static int bestMatchingMipmapLevel(final AffineTransform3D renderScale, final TileInfo tile, final double targetPixelSize) {
		int bestLevel = 0;
		double bestDiff = Double.POSITIVE_INFINITY;
		for (int l = 0; l < tile.numMipmapLevels(); l++) {
			final double pixelSize = getPixelSize(tile, mipmapToRenderCoordinates(tile, l, renderScale));
			final double diff = Math.abs(targetPixelSize - pixelSize);
			if (diff < bestDiff) {
				bestDiff = diff;
				bestLevel = l;
			}
		}
		return bestLevel;
	}

	// TODO: Think about this again!
	//
	//       What is a good mipmap level to use? Closest to render resolution. Better too coarse then too fine.
	//       What about anisotropy?
	//       What about adding our own downsampling on top of the existing mipmap
	//
	//       For now, I just take the smallest side lengths of a transformed source voxel in render space.
	//       That should be larger than 1, but as small as possible.

	/**
	 * Find the mipmap level with smallest {@link #getPixelSize pixel-size} larger than 1.
	 *
	 * @param tile
	 * 		tile to take mipmap levels from
	 * @param renderTransform
	 * 		transforms global coordinates to target coordinates (where pixel-size is measured).
	 *
	 * @return mipmap level index
	 */
	private static int bestMipmapLevel(final AffineTransform3D renderTransform, final TileInfo tile) {
		final float acceptedError = 0.02f;
		int bestLevel = 0;
		double bestSize = 0;
		for (int i = 0; i < tile.numMipmapLevels(); i++) {
			final AffineTransform3D transform = mipmapToRenderCoordinates(tile, i, renderTransform);
			final double pixelSize = getPixelSize(tile, transform);
			if (bestSize < (1 - acceptedError) && pixelSize > bestSize) {
				bestSize = pixelSize;
				bestLevel = i;
			} else if (pixelSize > (1 - acceptedError) && pixelSize < bestSize) {
				bestSize = pixelSize;
				bestLevel = i;
			}
		}
		return bestLevel;
	}

	/**
	 * Compute the pixel size at the given transform. That is, when moving by 1
	 * in each dimension of the source space, how far do we move (at least) in
	 * the target space of the transform.
	 */
	private static double getPixelSize(final AffineTransform3D model) {
		final double[] step = getStepSize(model);
		return Math.min(step[0], Math.min(step[1], step[2]));
	}

	/**
	 * Compute the pixel size of a mipmap level of the {@code tile} at the given transform of that level: the
	 * {@link #getPixelSize(AffineTransform3D) pixel size at the transform}; except for a sheared tile, whose image
	 * (the canvas of the level) steps along z by a slanted vector, the plane spacing plus what is left of the shear
	 * at that level. For such a tile the distance of two planes is taken instead of the length of that step, which
	 * is the pixel size of the deskewed stack.
	 */
	private static double getPixelSize(final TileInfo tile, final AffineTransform3D model) {
		if (tile.extent.isImageBox())
			return getPixelSize(model);

		final double[] step = getStepSize(model);
		final double[] x = {model.get(0, 0), model.get(1, 0), model.get(2, 0)};
		final double[] y = {model.get(0, 1), model.get(1, 1), model.get(2, 1)};
		final double[] z = {model.get(0, 2), model.get(1, 2), model.get(2, 2)};
		final double[] normal = new double[3];
		LinAlgHelpers.cross(x, y, normal);
		final double area = LinAlgHelpers.length(normal);
		final double planeSpacing = area > 0 ? Math.abs(LinAlgHelpers.dot(z, normal)) / area : step[2];
		return Math.min(step[0], Math.min(step[1], planeSpacing));
	}

	/**
	 * Compute the projected voxel size at the given transform. That is, when
	 * moving by 1 in each dimension of the source space, how far do we move in
	 * the target space of the transform.
	 */
	// TODO: This is copied from DownsampleTools. Make DownsampleTools::getStepSize public?
	private static double[] getStepSize(final AffineTransform3D model) {
		final double[] size = new double[3];
		final double[] tmp = new double[3];
		for (int d = 0; d < 3; ++d) {
			for (int i = 0; i < 3; ++i)
				tmp[i] = model.get(i, d);
			size[d] = LinAlgHelpers.length(tmp);
		}
		return size;
	}

	/**
	 * Compute the transform from the given {@code mipmapLevel} of the {@code
	 * tile} into render space, where {@code renderTransform} transforms global
	 * coordinates into render coordinates.
	 * <p>
	 * The returned transform is concatenated by first transforming the given
	 * mipmap level into full resolution tile coordinates, then applying the
	 * tile's model to transform into global coordinates, then applying {@code
	 * renderTransform} to transform into render coordinates.
	 *
	 * @param tile
	 * 		tile to take the source image from
	 * @param mipmapLevel
	 * 		resolution level of the source image to use
	 * @param renderTransform
	 * 		transforms global coordinates to render coordinates
	 *
	 * @return transform from mipmap to render coordinates
	 */
	private static AffineTransform3D mipmapToRenderCoordinates(final TileInfo tile, final int mipmapLevel, final AffineTransform3D renderTransform) {
		final AffineTransform3D transform = new AffineTransform3D();
		transform.set(renderTransform);
		transform.concatenate(tile.model);
		transform.concatenate(tile.getMipmapTransforms()[mipmapLevel]);
		return transform;
	}

	/**
	 * Loop over num of coefficient regions.
	 * Use {@code IntervalIndexer} to get un-flattened coordinate c.
	 * Make (c,c+1) interval and transform to world coordinates.
	 * Intersect with {@code bounds} and collect overlapping coefficients into List.
	 * <p>
	 * If {@code otherFootprint} is given (tiles that are not boxes along the global axes), a region whose bounding
	 * box intersects {@code bounds} is collected only if the region itself intersects that footprint, and it is
	 * collected with its corners.
	 */
	private static List<CoefficientRegion> overlappingCoefficientRegions(
			final TileInfo tile,
			final RealInterval bounds, // in world coordinates
			final double[][] otherFootprint // corners of the footprint of the other tile in world coordinates, or null
	) {
		final int ncoeff = (int) Intervals.numElements(tile.numCoeffs);
		final long[] cmin = new long[3];
		final int[] csize = {2, 2, 2}; // cbounds is used as a RealInterval and we want cmax[d] == cmin[d] + 1
		final Interval cbounds = BlockInterval.wrap(cmin, csize);

		final List<CoefficientRegion> coefficientRegions = new ArrayList<>();
		for (int i = 0; i < ncoeff; ++i) {
			IntervalIndexer.indexToPosition(i, tile.numCoeffs, cmin);
			final FinalRealInterval wbounds = tile.coeffBoundsToWorldTransform.estimateBounds(cbounds);
			if (!isEmpty(intersect(bounds, wbounds))) {
				if (otherFootprint == null) {
					coefficientRegions.add(new CoefficientRegion(i, wbounds));
				} else {
					final double[][] corners = tile.coefficientCorners(cmin);
					if (ParallelepipedOverlap.intersects(corners, otherFootprint))
						coefficientRegions.add(new CoefficientRegion(i, wbounds, cmin.clone(), corners));
				}
			}
		}
		return coefficientRegions;
	}

	static class CoefficientRegion {

		final int index;
		final RealInterval wbounds;

		/** position of the region in the coefficient field; only for tiles that are tested exactly */
		final long[] position;

		/** the 8 corners of the region in world coordinates; only for tiles that are tested exactly */
		final double[][] corners;

		CoefficientRegion(final int index, final RealInterval wbounds) {
			this(index, wbounds, null, null);
		}

		CoefficientRegion(final int index, final RealInterval wbounds, final long[] position, final double[][] corners) {
			this.index = index;
			this.wbounds = wbounds;
			this.position = position;
			this.corners = corners;
		}

		@Override
		public String toString() {
			return "CoefficientRegion{index=" + index + ", wbounds=" + wbounds + '}';
		}
	}

	/**
	 * A matched pair of coefficient regions between two tiles.
	 * <p>
	 * Comprises the flattened indices of the matches coefficients in both
	 * tiles, the number of overlapping voxels used to estimate the intensity
	 * model, and a collection of point-matches that minimally describe the
	 * model (i.e., two matches for 1D affine intensity model).
	 */
	public static class CoefficientMatch implements Serializable {

		private final int coeff1;
		private final int coeff2;
		private final int numVoxels;
		private final Collection<PointMatch> matches;

		/**
		 * @param coeff1
		 * 		flattened index of matched coefficient in first tile
		 * @param coeff2
		 * 		flattened index of matched coefficient in second tile
		 * @param numVoxels
		 * 		number of overlapping voxels used to estimate the model
		 * @param matches
		 * 		reduced matches (describe the model)
		 */
		CoefficientMatch(final int coeff1, final int coeff2, final int numVoxels, final Collection<PointMatch> matches) {
			this.coeff1 = coeff1;
			this.coeff2 = coeff2;
			this.numVoxels = numVoxels;
			this.matches = matches;
		}

		/**
		 * @return flattened index of the matched coefficient in the first tile
		 */
		public int coeff1() {
			return coeff1;
		}

		/**
		 * @return flattened index of the matched coefficient in the second tile
		 */
		public int coeff2() {
			return coeff2;
		}

		/**
		 * @return the number of overlapping voxels used in the model estimation
		 */
		public int numVoxels() {
			return numVoxels;
		}

		/**
		 * @return point matches minimally describing the model
		 */
		public Collection<PointMatch> matches() {
			return matches;
		}
	}

	// --- - - -  -  -   -   U T I L   -   -  -  - - - ---


	/**
	 * Returns the bounding interval of the specified {@code views} in global coordinates.
	 */
	static RealInterval getOverlap(final TileInfo tile1, final TileInfo tile2) {
		return intersect(getBounds(tile1), getBounds(tile2));
	}

	/**
	 * Returns the bounding interval of the specified {@code view} in global coordinates.
	 * This assumes the bounding box in images space is from min-0.5 to max+0.5.
	 * <p>
	 * It is the bounding interval of the footprint of the view: of its image, for a sheared view of its raw stack
	 * as the integer shear places it in the image (the canvas), never of the padded canvas.
	 */
	static RealInterval getBounds(final TileInfo tile) {
		return tile.gridModel.estimateBounds(imageBounds(tile.gridDimensions));
	}

	/**
	 * Convert integer {@code dimensions} into a bounding box {@code RealInterval} from
	 * {@code -0.5} to {@code max + 0.5} in every dimension.
	 */
	static RealInterval imageBounds(final Dimensions dimensions) {
		final int n = dimensions.numDimensions();
		final double[] min = new double[n];
		final double[] max = new double[n];
		Arrays.fill(min, -0.5);
		Arrays.setAll(max, d -> dimensions.dimension(d) - 0.5);
		return FinalRealInterval.wrap(min, max);
	}

	static <T extends NativeType<T>> ArrayImg<T, ?> copyToArrayImg(final BlockSupplier<T> blocks, final Interval interval) {
		final ArrayImg<T, ?> img = new ArrayImgFactory<>(blocks.getType()).create(interval);
		final Object data = ((ArrayDataAccess<?>) img.update(null)).getCurrentStorageArray();
		blocks.copy(interval, data);
		return img;
	}


	// ┌---------------------------
	// │          DEBUG

	RandomAccessible<UnsignedByteType> scaleTileCoefficient(final TileInfo tile, final int... coeffPos) {
		return scaleTileCoefficient(renderScale, tile, coeffPos);
	}

	RandomAccessible<IntType> scaleTileCoefficients(final TileInfo tile) {
		return scaleTileCoefficients(renderScale, tile);
	}

	<T> RandomAccessible<T> scaleTileImage(final TileInfo tile, final int mipmapLevel) {
		return Cast.unchecked(scaleTile(tile, mipmapLevel, renderScale));
	}

	int bestMipmapLevel(final TileInfo tile) {
		return bestMipmapLevel(renderScale, tile);
	}

	static RealInterval getCoefficientWorldBoundingBox(TileInfo tile, final int... coeffPos) {
		if (tile.numCoeffs.length != coeffPos.length)
			throw new IllegalArgumentException();
		final int n = coeffPos.length;
		final double[] cmin = new double[n];
		final double[] cmax = new double[n];
		Arrays.setAll(cmin, d -> coeffPos[d]);
		Arrays.setAll(cmax, d -> coeffPos[d] + 1);
		return tile.coeffBoundsToWorldTransform.estimateBounds(FinalRealInterval.wrap(cmin, cmax));
	}

	// │          DEBUG
	// └---------------------------
}
