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
package net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.overlap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.AbstractSequenceDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.FinalRealInterval;
import net.imglib2.RealInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.util.Pair;
import net.imglib2.util.ValuePair;
import net.preibisch.mvrecon.Threads;
import net.preibisch.mvrecon.fiji.spimdata.ViewExtent;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

/**
 * Which views overlap, from their extents ({@link ViewExtent}: the image box of an ordinary view, the footprint of a
 * sheared one, never its canvas box) under the current registrations.
 *
 * <p>
 * Two views overlap ({@link #overlaps(ViewId, ViewId)}, and the same in the pair generators
 * {@link #generateOverlappingPairs}, {@link #removeNonOverlappingPairsParallel} and
 * {@link #removeNonOverlappingPairsOptimized}) if
 * </p>
 * <ol>
 * <li>their bounding boxes in world coordinates overlap, each rounded to whole numbers and expanded by 1 px per side
 * ({@link #getBoundingBox(ViewExtent, AffineTransform3D)}, {@link #overlaps(BoundingBox, BoundingBox)}): the cheap
 * first pass, which is all that was tested before, and</li>
 * <li>the two extents themselves, which are parallelepipeds in world coordinates, pass the exact separating-axis test
 * with a padding of {@link #PADDING} per extent ({@link ParallelepipedOverlap#intersects(double[][], double[][], double)}).</li>
 * </ol>
 * <p>
 * The padding makes the exact test as tolerant as the first pass, so that tiles which only touch (the last pixel of
 * one and the first pixel of the next are neighbours), or have one empty pixel between them, keep their pair: a
 * bounding box is rounded (by up to half a pixel) and expanded by 1 px per side, so two boxes that overlap are less
 * than 3 px apart along every world axis, and the exact test only rejects what is more than {@code 2 * PADDING} = 3 px
 * apart along one of its axes. For boxes along the world axes (views that differ by translations and scalings) these
 * axes are the world axes, so the second test never rejects what the first accepts and the pairs are exactly those of
 * the bounding boxes. Rotated, affine-registered and sheared views lose the pairs whose bounding boxes overlap but
 * whose volumes are more than 3 px apart. All distances are in world coordinates.
 * </p>
 *
 * <p>
 * {@link #getOverlapInterval(ViewId, ViewId)} is the box around what two extents share; it knows no padding.
 * </p>
 */
public class SimpleBoundingBoxOverlap< V extends ViewId > implements OverlapDetection< V >
{
	/**
	 * The padding of each extent in the exact overlap test, in world units (px): the 1 px by which the bounding boxes
	 * of the first pass are expanded per side plus the half pixel by which they may be rounded outwards. Two extents
	 * overlap unless they are more than twice this apart along an axis of the test.
	 */
	public static final double PADDING = 1.5;

	final Map< ViewId, ViewRegistration > vrs;
	final Map< Integer, ? extends BasicViewSetup > vss;

	public SimpleBoundingBoxOverlap( final AbstractSpimData< ? extends AbstractSequenceDescription< ? extends BasicViewSetup, ?, ? > > spimData )
	{
		this.vss = spimData.getSequenceDescription().getViewSetups();
		this.vrs = spimData.getViewRegistrations().getViewRegistrations();
	}

	public SimpleBoundingBoxOverlap( final SequenceDescription sd, final ViewRegistrations vrs )
	{
		this.vss = sd.getViewSetups();
		this.vrs = vrs.getViewRegistrations();
	}

	public SimpleBoundingBoxOverlap( final Map< Integer, ? extends BasicViewSetup > viewSetups, final Map< ViewId, ViewRegistration >  vrs )
	{
		this.vss = viewSetups;
		this.vrs = vrs;
	}

	/**
	 * Whether two views overlap: the bounding boxes of their extents overlap (rounded, expanded by 1 px per side) and
	 * the extents themselves pass the exact test with {@link #PADDING}, see the description of the class and
	 * {@link #overlaps(ViewExtent, AffineTransform3D, ViewExtent, AffineTransform3D)}.
	 */
	@Override
	public boolean overlaps( final V view1, final V view2 )
	{
		final ViewExtent extent1 = ViewExtent.of( vss.get( view1.getViewSetupId() ) );
		final ViewExtent extent2 = ViewExtent.of( vss.get( view2.getViewSetupId() ) );

		if ( extent1 == null )
			throw new RuntimeException( "view1 has no image size" );

		if ( extent2 == null )
			throw new RuntimeException( "view2 has no image size" );

		return overlaps( extent1, model( view1 ), extent2, model( view2 ) );
	}

	/**
	 * The smallest box along the world axes that contains what the extents of two views share, i.e. the intersection
	 * of two parallelepipeds, which is not a box itself ({@link ParallelepipedOverlap#intersectionBounds}). No padding
	 * is applied.
	 *
	 * <p>
	 * It is null exactly when the two extents share no volume: they are apart or only touch
	 * ({@link ParallelepipedOverlap#interiorsIntersect(double[][], double[][])} is false), so it can be null for two
	 * views that {@link #overlaps(ViewId, ViewId)} with its padding. If both extents are boxes along the world axes
	 * (views that differ by translations and scalings), their intersection is the intersection of their bounding
	 * boxes, and that is returned (the same numbers as before the extents were tested exactly). Two 2-D views (a single
	 * plane each) get a thickness of one plane, so that the interval has a volume: [0, 1] in z in the plane z = 0.
	 * </p>
	 */
	@Override
	public RealInterval getOverlapInterval( final V view1, final V view2 )
	{
		final ViewExtent extent1 = ViewExtent.of( vss.get( view1.getViewSetupId() ) );
		final ViewExtent extent2 = ViewExtent.of( vss.get( view2.getViewSetupId() ) );

		if ( extent1 == null )
			throw new RuntimeException( "view1 has no image size" );

		if ( extent2 == null )
			throw new RuntimeException( "view2 has no image size" );

		return getOverlapInterval( extent1, model( view1 ), extent2, model( view2 ) );
	}

	/** the current model of a view (view pixels to world coordinates) */
	private AffineTransform3D model( final V view )
	{
		final ViewRegistration vr = vrs.get( view );
		vr.updateModel();

		return vr.getModel();
	}

	/**
	 * Whether the extents of two views overlap, the test behind {@link #overlaps(ViewId, ViewId)}: first the bounding
	 * boxes of the extents in world coordinates, rounded and expanded by 1 px per side
	 * ({@link #getBoundingBox(ViewExtent, AffineTransform3D)}), then the exact test of the two parallelepipeds with a
	 * padding of {@link #PADDING} ({@link ParallelepipedOverlap#intersects(double[][], double[][], double)}).
	 *
	 * @param extent1 - the extent of the first view
	 * @param model1 - the model of the first view (view pixels to world coordinates)
	 * @param extent2 - the extent of the second view
	 * @param model2 - the model of the second view
	 * @return whether the two views overlap
	 */
	public static boolean overlaps( final ViewExtent extent1, final AffineTransform3D model1, final ViewExtent extent2, final AffineTransform3D model2 )
	{
		return overlaps( getBoundingBox( extent1, model1 ), getBoundingBox( extent2, model2 ) )
				&& ParallelepipedOverlap.intersects( extent1.corners( model1 ), extent2.corners( model2 ), PADDING );
	}

	/**
	 * The box around what the extents of two views share, see {@link #getOverlapInterval(ViewId, ViewId)}.
	 *
	 * @param extent1 - the extent of the first view
	 * @param model1 - the model of the first view (view pixels to world coordinates)
	 * @param extent2 - the extent of the second view
	 * @param model2 - the model of the second view
	 * @return the smallest box along the world axes that contains the intersection of the two extents, null if they
	 * 		share no volume
	 */
	public static RealInterval getOverlapInterval( final ViewExtent extent1, final AffineTransform3D model1, final ViewExtent extent2, final AffineTransform3D model2 )
	{
		final RealInterval bb1 = extent1.boundingBox( model1 );
		final RealInterval bb2 = extent2.boundingBox( model2 );

		if ( !overlaps( getBoundingBox( bb1 ), getBoundingBox( bb2 ) ) )
			return null;

		final boolean is2d = extent1.box().dimension( 2 ) == 1 && extent2.box().dimension( 2 ) == 1;

		final AffineTransform3D toWorld1 = extent1.boxToWorld( model1 );
		final AffineTransform3D toWorld2 = extent2.boxToWorld( model2 );

		double[] min = new double[ bb1.numDimensions() ];
		double[] max = new double[ bb1.numDimensions() ];

		if ( isScaling( toWorld1 ) && isScaling( toWorld2 ) )
		{
			// two boxes along the world axes: what they share is the intersection of the two boxes
			for ( int d = 0; d < bb1.numDimensions(); ++d )
			{
				min[ d ] = Math.max( bb1.realMin( d ), bb2.realMin( d ) );
				max[ d ] = Math.min( bb1.realMax( d ), bb2.realMax( d ) );
			}
		}
		else
		{
			// two parallelepipeds: the bounds of the polytope they share, if it has a volume;
			// two single planes (2d) share no volume, they get the thickness of one plane
			final RealInterval box1 = is2d ? thick( extent1.box() ) : extent1.box();
			final RealInterval box2 = is2d ? thick( extent2.box() ) : extent2.box();

			if ( !ParallelepipedOverlap.interiorsIntersect( corners( box1, toWorld1 ), corners( box2, toWorld2 ) ) )
				return null;

			final RealInterval shared = ParallelepipedOverlap.intersectionBounds( box1, toWorld1, box2, toWorld2 );

			if ( shared == null )
				return null;

			shared.realMin( min );
			shared.realMax( max );
		}

		for ( int d = 0; d < bb1.numDimensions(); ++d )
		{
			// is 2d?
			if ( min[ d ] == max[ d ] && d == 2 && min[ d ] == 0 && is2d )
			{
				min[ d ] = 0.0;
				max[ d ] = 1.0;
			}
			else if ( min[ d ] == max[ d ] || max[ d ] < min[ d ] )
			{
				return null;
			}
		}

		return new FinalRealInterval( min, max );
	}

	/** whether an affine is a scaling and a translation, i.e. maps a box to a box along the axes */
	private static boolean isScaling( final AffineTransform3D t )
	{
		for ( int r = 0; r < 3; ++r )
			for ( int c = 0; c < 3; ++c )
				if ( r != c && t.get( r, c ) != 0.0 )
					return false;

		return true;
	}

	/** a single plane with the thickness of one plane: [0, 1] in z */
	private static RealInterval thick( final RealInterval box )
	{
		return new FinalRealInterval(
				new double[] { box.realMin( 0 ), box.realMin( 1 ), box.realMin( 2 ) },
				new double[] { box.realMax( 0 ), box.realMax( 1 ), box.realMin( 2 ) + 1 } );
	}

	/** the 8 corners of a box under an affine, in the order of {@link ParallelepipedOverlap} */
	private static double[][] corners( final RealInterval box, final AffineTransform3D toWorld )
	{
		final double[][] corners = new double[ 8 ][ 3 ];

		for ( int i = 0; i < 8; ++i )
		{
			for ( int d = 0; d < 3; ++d )
				corners[ i ][ d ] = ( i & ( 1 << d ) ) == 0 ? box.realMin( d ) : box.realMax( d );

			toWorld.apply( corners[ i ], corners[ i ] );
		}

		return corners;
	}

	public static boolean overlaps( final BoundingBox bb1, final BoundingBox bb2 )
	{
		for ( int d = 0; d < bb1.numDimensions(); ++d )
		{
			if (
				bb1.getMin()[ d ] < bb2.getMin()[ d ] && bb1.getMax()[ d ] < bb2.getMin()[ d ] ||
				bb1.getMin()[ d ] > bb2.getMax()[ d ] && bb1.getMax()[ d ] > bb2.getMax()[ d ] )
			{
				return false;
			}
		}

		return true;
	}

	public static < V extends ViewId > BoundingBox getBoundingBox(
			final V view,
			final Map< Integer, ? extends BasicViewSetup > vss,
			final ViewRegistrations vrs )
	{
		return getBoundingBox( vss.get( view.getViewSetupId() ), vrs.getViewRegistration( view ) );
	}

	public static < V extends ViewId > RealInterval getBoundingBoxReal(
			final V view,
			final Map< Integer, ? extends BasicViewSetup > vss,
			final ViewRegistrations vrs )
	{
		return getBoundingBoxReal( vss.get( view.getViewSetupId() ), vrs.getViewRegistration( view ) );
	}

	/**
	 * @param vs - a view setup
	 * @param vr - its registration (its model is updated)
	 * @return the bounding box of the extent of the view ({@link ViewExtent}: the image box, the footprint of a sheared
	 * 		view) in world coordinates, rounded and expanded by 1 px per side; null if the view setup has no size
	 */
	public static BoundingBox getBoundingBox(
			final BasicViewSetup vs,
			final ViewRegistration vr )
	{
		final ViewExtent extent = ViewExtent.of( vs );

		if ( extent == null )
			return null;

		vr.updateModel();

		return getBoundingBox( extent, vr.getModel() );
	}

	/**
	 * @param extent - the extent of a view
	 * @param transform - the model of the view (view pixels to world coordinates)
	 * @return the bounding box of the extent in world coordinates, rounded and expanded by 1 px per side
	 */
	public static BoundingBox getBoundingBox( final ViewExtent extent, final AffineTransform3D transform )
	{
		return getBoundingBox( extent.boundingBox( transform ) );
	}

	public static BoundingBox getBoundingBox( final Dimensions dims, final AffineTransform3D transform )
	{
		return getBoundingBox( getBoundingBoxReal( dims, transform ) );
	}

	/**
	 * @param interval - a bounding box in world coordinates (three dimensions)
	 * @return the box rounded to whole numbers and expanded by 1 px per side, the box of the first pass of the overlap
	 * 		test
	 */
	public static BoundingBox getBoundingBox( final RealInterval interval )
	{
		final int[] minInt = new int[ 3 ];
		final int[] maxInt = new int[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			minInt[ d ] = (int)Math.round( interval.realMin( d ) ) - 1;
			maxInt[ d ] = (int)Math.round( interval.realMax( d ) ) + 1;
		}

		return new BoundingBox( minInt, maxInt );
	}

	/**
	 * @param vs - a view setup
	 * @param vr - its registration (its model is updated)
	 * @return the bounding box of the extent of the view ({@link ViewExtent}: the image box, the footprint of a sheared
	 * 		view) in world coordinates; null if the view setup has no size
	 */
	public static RealInterval getBoundingBoxReal(
			final BasicViewSetup vs,
			final ViewRegistration vr )
	{
		return ViewExtent.boundingBox( vs, vr );
	}

	public static RealInterval getBoundingBoxReal( final Dimensions dims, final AffineTransform3D transform )
	{
		final double[] min = new double[]{ 0, 0, 0 };
		final double[] max = new double[]{
				dims.dimension( 0 ) - 1,
				dims.dimension( 1 ) - 1,
				dims.dimension( 2 ) - 1 };

		return transform.estimateBounds( new FinalRealInterval( min, max ) );
	}

	// ==================== OPTIMIZED PARALLEL OVERLAP DETECTION ====================

	/**
	 * Pre-compute all bounding boxes for a collection of views in parallel.
	 * This is much faster than computing bounding boxes on-demand for each pair.
	 *
	 * @param views - the views to compute bounding boxes for
	 * @return a Map from ViewId to its BoundingBox
	 */
	public Map<V, BoundingBox> precomputeBoundingBoxes(final Collection<V> views)
	{

		final ForkJoinPool pool = new ForkJoinPool(Threads.numThreads());
		try
		{
			final Map<V, BoundingBox> result = pool.submit(() ->
				views.parallelStream().collect(Collectors.toConcurrentMap(
					view -> view,
					view -> {
						final BasicViewSetup vs = vss.get(view.getViewSetupId());
						final ViewRegistration vr = vrs.get(view);
						return getBoundingBox(vs, vr);
					}
				))
			).get();

			return result;
		}
		catch (final Exception e)
		{
			throw new RuntimeException("Failed to precompute bounding boxes", e);
		}
		finally
		{
			pool.shutdown();
		}
	}

	/**
	 * Pre-compute the corners of the extents of a collection of views in world coordinates in parallel, for the
	 * exact overlap test ({@link ParallelepipedOverlap#intersects(double[][], double[][], double)}).
	 *
	 * @param views - the views to compute the corners for
	 * @return a Map from ViewId to the 8 corners of its extent ({@link ViewExtent#corners(AffineTransform3D)})
	 */
	public Map<V, double[][]> precomputeCorners(final Collection<V> views)
	{
		final ForkJoinPool pool = new ForkJoinPool(Threads.numThreads());
		try
		{
			final Map<V, double[][]> result = pool.submit(() ->
				views.parallelStream().collect(Collectors.toConcurrentMap(
					view -> view,
					view -> ViewExtent.corners(vss.get(view.getViewSetupId()), vrs.get(view))
				))
			).get();

			return result;
		}
		catch (final Exception e)
		{
			throw new RuntimeException("Failed to precompute the corners of the views", e);
		}
		finally
		{
			pool.shutdown();
		}
	}

	/**
	 * Filter overlapping pairs using pre-computed bounding boxes in parallel.
	 * This removes non-overlapping pairs from the list and returns the removed pairs.
	 * A pair overlaps if the bounding boxes overlap and the extents of the two views pass the exact test,
	 * as in {@link #overlaps(ViewId, ViewId)}; the corners of the extents are computed here.
	 *
	 * @param pairs - the pairs to check (will be modified to contain only overlapping pairs)
	 * @param boundingBoxes - pre-computed bounding boxes for all views
	 * @return the list of removed (non-overlapping) pairs
	 */
	public ArrayList<Pair<V, V>> removeNonOverlappingPairsParallel(
			final List<Pair<V, V>> pairs,
			final Map<V, BoundingBox> boundingBoxes)
	{
		return removeNonOverlappingPairsParallel(pairs, boundingBoxes, precomputeCorners(boundingBoxes.keySet()));
	}

	/**
	 * Filter overlapping pairs using pre-computed bounding boxes and corners in parallel.
	 * This removes non-overlapping pairs from the list and returns the removed pairs.
	 * A pair overlaps if the bounding boxes overlap and the extents of the two views pass the exact test
	 * with {@link #PADDING}, as in {@link #overlaps(ViewId, ViewId)}.
	 *
	 * @param pairs - the pairs to check (will be modified to contain only overlapping pairs)
	 * @param boundingBoxes - pre-computed bounding boxes for all views
	 * @param corners - pre-computed corners of the extents of all views
	 * @return the list of removed (non-overlapping) pairs
	 */
	public ArrayList<Pair<V, V>> removeNonOverlappingPairsParallel(
			final List<Pair<V, V>> pairs,
			final Map<V, BoundingBox> boundingBoxes,
			final Map<V, double[][]> corners)
	{
		final int originalSize = pairs.size();

		final ForkJoinPool pool = new ForkJoinPool(Threads.numThreads());
		try
		{
			// Parallel filter: identify overlapping pairs
			final List<Pair<V, V>> overlappingPairs = pool.submit(() ->
				pairs.parallelStream()
					.filter(pair -> {
						final BoundingBox bb1 = boundingBoxes.get(pair.getA());
						final BoundingBox bb2 = boundingBoxes.get(pair.getB());
						return bb1 != null && bb2 != null && overlaps(bb1, bb2)
								&& ParallelepipedOverlap.intersects(corners.get(pair.getA()), corners.get(pair.getB()), PADDING);
					})
					.collect(Collectors.toList())
			).get();

			// Compute removed pairs (the non-overlapping ones)
			final ArrayList<Pair<V, V>> removed = new ArrayList<>(originalSize - overlappingPairs.size());

			// Clear and replace with overlapping pairs
			// Use a set for O(1) lookup
			final java.util.Set<Pair<V, V>> overlappingSet = new java.util.HashSet<>(overlappingPairs);
			for (final Pair<V, V> pair : pairs)
			{
				if (!overlappingSet.contains(pair))
					removed.add(pair);
			}

			pairs.clear();
			pairs.addAll(overlappingPairs);


			return removed;
		}
		catch (final Exception e)
		{
			throw new RuntimeException("Failed to filter overlapping pairs", e);
		}
		finally
		{
			pool.shutdown();
		}
	}

	/**
	 * Generate overlapping pairs directly without creating all n^2 pairs first (see {@link #overlappingIndexPairs(List, List, double)}):
	 * the sweep over the bounding boxes finds the candidates, the exact test of the extents with {@link #PADDING}
	 * decides, as in {@link #overlaps(ViewId, ViewId)}.
	 *
	 * @param views - list of views to generate pairs from
	 * @param groups - groups (views in same group are skipped)
	 * @return list of overlapping pairs only, (views[a], views[b]) with a &lt; b in the order of a double loop over views
	 */
	public List<Pair<V, V>> generateOverlappingPairs(
			final List<V> views,
			final Collection<? extends Group<V>> groups)
	{
		if (views.size() < 2) return new ArrayList<>();

		final Map<V, BoundingBox> boundingBoxes = precomputeBoundingBoxes(views);
		final Map<V, double[][]> corners = precomputeCorners(views);

		// Pre-compute group membership for O(1) lookup
		final Map<V, Set<Integer>> viewToGroups = new HashMap<>();
		int groupIdx = 0;
		for (final Group<V> group : groups)
		{
			final int idx = groupIdx++;
			for (final V view : group.getViews())
				viewToGroups.computeIfAbsent(view, k -> new HashSet<>()).add(idx);
		}
		final Set<Integer> emptySet = Collections.emptySet();

		final ArrayList<Pair<V, V>> overlappingPairs = new ArrayList<>();
		for (final long ab : overlappingIndexPairs(
				views.stream().map(boundingBoxes::get).collect(Collectors.toList()),
				views.stream().map(corners::get).collect(Collectors.toList()),
				PADDING))
		{
			final V viewIdA = views.get((int)(ab >>> 32));
			final V viewIdB = views.get((int)ab);

			// skip if both in same group
			final Set<Integer> groupsB = viewToGroups.getOrDefault(viewIdB, emptySet);
			if (viewToGroups.getOrDefault(viewIdA, emptySet).stream().noneMatch(groupsB::contains))
				overlappingPairs.add(new ValuePair<>(viewIdA, viewIdB));
		}

		return overlappingPairs;
	}

	/**
	 * All index pairs (a, b), a &lt; b, of boxes that {@link #overlaps(BoundingBox, BoundingBox)}, encoded as
	 * {@code (long)a << 32 | b} and sorted, i.e. in the order of a double loop. Null boxes overlap nothing.
	 *
	 * Sweep and prune: the boxes are sorted by their min along the axis on which they are spread out the most, and a box
	 * is only compared to the boxes that start before it ends along that axis. O(n log n + n*s) for s boxes per slab
	 * instead of O(n^2), which matters for split datasets with 10^4 - 10^5 views.
	 *
	 * @param boxes - the bounding boxes, may contain null
	 * @return the sorted encoded index pairs
	 */
	public static long[] overlappingIndexPairs(final List<BoundingBox> boxes)
	{
		return overlappingIndexPairs(boxes, null, 0);
	}

	/**
	 * All index pairs (a, b), a &lt; b, of boxes that {@link #overlaps(BoundingBox, BoundingBox)} and whose
	 * parallelepipeds pass the exact test ({@link ParallelepipedOverlap#intersects(double[][], double[][], double)}),
	 * encoded and sorted as by {@link #overlappingIndexPairs(List)}. The sweep over the boxes is the cheap first pass
	 * (it scales to 10^5 views), the exact test is only run for the pairs of boxes that overlap.
	 *
	 * @param boxes - the bounding boxes, may contain null
	 * @param corners - for every box the 8 corners of the parallelepiped it bounds, null for no exact test
	 * @param padding - the padding of the exact test
	 * @return the sorted encoded index pairs
	 */
	public static long[] overlappingIndexPairs(final List<BoundingBox> boxes, final List<double[][]> corners, final double padding)
	{
		final int[] valid = IntStream.range(0, boxes.size()).filter(i -> boxes.get(i) != null).toArray();
		if (valid.length < 2) return new long[0];

		// sweep axis: the one where the extent of all boxes holds the most average box widths
		final int numDimensions = boxes.get(valid[0]).numDimensions();
		int axis = 0;
		double maxSlabs = -1;
		for (int d = 0; d < numDimensions; ++d)
		{
			long min = Long.MAX_VALUE, max = Long.MIN_VALUE, sumWidth = 0;
			for (final int i : valid)
			{
				final BoundingBox bb = boxes.get(i);
				min = Math.min(min, bb.getMin()[d]);
				max = Math.max(max, bb.getMax()[d]);
				sumWidth += bb.getMax()[d] - bb.getMin()[d] + 1;
			}
			final double slabs = (max - min + 1) * (double)valid.length / sumWidth;
			if (slabs > maxSlabs) { maxSlabs = slabs; axis = d; }
		}

		final int sweepAxis = axis;
		final int[] order = Arrays.stream(valid).boxed()
				.sorted(Comparator.comparingInt(i -> boxes.get(i).getMin()[sweepAxis]))
				.mapToInt(Integer::intValue).toArray();
		final int[] sortedMin = Arrays.stream(order).map(i -> boxes.get(i).getMin()[sweepAxis]).toArray();

		final ForkJoinPool pool = new ForkJoinPool(Threads.numThreads());
		try
		{
			return pool.submit(() ->
				IntStream.range(0, order.length).parallel().boxed().flatMapToLong(p -> {
					final int a = order[p];
					final BoundingBox bbA = boxes.get(a);
					final int maxA = bbA.getMax()[sweepAxis];
					final LongStream.Builder pairs = LongStream.builder();

					// sortedMin[q] >= sortedMin[p], so min <= max along the sweep axis holds for all q in this range
					for (int q = p + 1; q < order.length && sortedMin[q] <= maxA; ++q)
					{
						final int b = order[q];
						if (overlaps(bbA, boxes.get(b)) && (corners == null || ParallelepipedOverlap.intersects(corners.get(a), corners.get(b), padding)))
							pairs.add(a < b ? (long)a << 32 | b : (long)b << 32 | a);
					}
					return pairs.build();
				}).sorted().toArray()
			).get();
		}
		catch (final Exception e)
		{
			throw new RuntimeException("Failed to generate overlapping pairs", e);
		}
		finally
		{
			pool.shutdown();
		}
	}

	/**
	 * Combined method: pre-compute bounding boxes and filter pairs in parallel.
	 * This is the most efficient approach for large datasets.
	 *
	 * @param pairs - the pairs to check (will be modified to contain only overlapping pairs)
	 * @param views - all views involved (used for pre-computing bounding boxes)
	 * @return the list of removed (non-overlapping) pairs
	 */
	public ArrayList<Pair<V, V>> removeNonOverlappingPairsOptimized(
			final List<Pair<V, V>> pairs,
			final Collection<V> views)
	{
		// Step 1: Pre-compute all bounding boxes and the corners of the extents in parallel
		final Map<V, BoundingBox> boundingBoxes = precomputeBoundingBoxes(views);
		final Map<V, double[][]> corners = precomputeCorners(views);

		// Step 2: Filter pairs in parallel using pre-computed bounding boxes and corners
		return removeNonOverlappingPairsParallel(pairs, boundingBoxes, corners);
	}
}
