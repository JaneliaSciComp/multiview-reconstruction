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
package net.preibisch.mvrecon.process.fusion.lazy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import mpicbg.spim.data.SpimData;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.RealInterval;
import net.imglib2.img.basictypeaccess.AccessFlags;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.RealType;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxTools;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoGImgLib2;
import net.preibisch.mvrecon.process.interestpointregistration.TransformationTools;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.overlap.ParallelepipedOverlap;
import util.Lazy;

public class LazyFusionTools {

	public static int defaultAffineExpansion = 2;
	public static int defaultNonrigidExpansion = 50;

	public static int[] defaultBlockSize2d = new int[] { 256, 256 };
	public static int[] defaultBlockSize3d = DoGImgLib2.blockSize;

	public static <T extends RealType<T> & NativeType<T>> RandomAccessibleInterval<T> initLazy(
			final Consumer<RandomAccessibleInterval<T>> consumer,
			final Interval fusionInterval,
			final int[] blockSize,
			final T type )
	{
		final RandomAccessibleInterval<T> fused =
				Views.translate(
						Lazy.process(
								fusionInterval,
								blockSize,
								type.createVariable(),
								AccessFlags.setOf(),
								consumer ),
						// TODO: fix cache with block=1
						// TODO: nullcache
						fusionInterval.minAsLongArray() );

		return fused;
	}

	public static double estimateAnisotropy(
			final SpimData data,
			final List< ViewId > viewIds )
	{
		return TransformationTools.getAverageAnisotropyFactor( data, viewIds );
	}

	public static BoundingBox getBoundingBox(
			final SpimData2 data,
			final List< ViewId > viewIds,
			final String boundingBoxName )
			throws IllegalArgumentException
	{
		BoundingBox bb = null;

		if ( boundingBoxName == null )
		{
			bb = BoundingBoxTools.maximalBoundingBox( data, viewIds, "All Views" );
		}
		else
		{
			final List<BoundingBox> boxes = BoundingBoxTools.getAllBoundingBoxes( data, null, false );

			for ( final BoundingBox box : boxes )
				if ( box.getTitle().equals( boundingBoxName ) )
					bb = box;

			if ( bb == null )
			{
				throw new IllegalArgumentException( "Bounding box '" + boundingBoxName + "' not present in XML." );
			}
		}

		return bb;
	}

	public static HashMap< ViewId, Dimensions > assembleDimensions(
			final Collection<? extends ViewId> viewIds,
			final SpimData data )
	{
		return assembleDimensions(viewIds, data.getSequenceDescription().getViewDescriptions() );
	}

	/**
	 * The sizes of the images of the views. Note that the image of a sheared view is its canvas, which is padded with
	 * zeros: where such a view has data is told by {@link #viewBounds} and {@link #viewExtent}, not by its size.
	 */
	public static HashMap< ViewId, Dimensions > assembleDimensions(
			final Collection< ? extends ViewId > viewIds,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions )
	{
		final HashMap< ViewId, Dimensions > viewDimensions = new HashMap<>();

		for ( final ViewId viewId : viewIds )
			viewDimensions.put( viewId, viewDescriptions.get( viewId ).getViewSetup().getSize() );

		return viewDimensions;
	}

	/**
	 * The bounding box of a transformed view: the box around its extent, i.e. around where it has data. For an
	 * ordinary view the extent is the box of its image. For a sheared view ({@link ShearGeometry}) it is the raw box,
	 * placed in the image of the view (the canvas, which is padded with zeros) by the integer shear: a
	 * parallelepiped, never the box of the canvas. The bounding box of a parallelepiped is mostly empty (seen along
	 * the axes of the image it is the box of the canvas again), so for a sheared view {@link #viewExtent} has to be
	 * asked as well, see {@link #overlaps(Interval, Interval, double[][], int)}.
	 *
	 * @param setup - the view setup of the view (its size, and its shear if it has one)
	 * @param registration - the transformation from the pixel coordinates of the view (of its image at full
	 * 		resolution) to the target coordinates
	 * @param expandOverlap - by how many pixels to expand the box to be conservative, e.g. {@link #defaultAffineExpansion}
	 * @return the bounding box of the view in the target coordinates
	 */
	public static Interval viewBounds(
			final BasicViewSetup setup,
			final AffineTransform3D registration,
			final int expandOverlap )
	{
		final ShearGeometry shear = ShearGeometry.of( setup );
		final RealInterval ri;

		if ( shear == null )
		{
			ri = registration.estimateBounds( new FinalInterval( setup.getSize() ) );
		}
		else
		{
			final AffineTransform3D t = registration.copy();
			t.concatenate( shear.level0().rawToCanvas() );
			ri = t.estimateBounds( shear.level0().rawBox() );
		}

		return Intervals.expand( Intervals.largestContainedInterval( ri ), expandOverlap );
	}

	/**
	 * The extent of a transformed view whose data does not fill the box of its image, i.e. of a sheared view: the 8
	 * corners of the raw box, placed in the canvas by the integer shear and transformed to the target coordinates, a
	 * parallelepiped (in the order of {@link ParallelepipedOverlap#corners(Dimensions, AffineTransform3D)}).
	 *
	 * @param setup - the view setup of the view
	 * @param registration - the transformation from the pixel coordinates of the view (of its image at full
	 * 		resolution) to the target coordinates
	 * @return the corners of the extent in the target coordinates, or null for a view that is not sheared (its extent
	 * 		is the box of its image, the bounding box of the view decides)
	 */
	public static double[][] viewExtent(
			final BasicViewSetup setup,
			final AffineTransform3D registration )
	{
		final ShearGeometry shear = ShearGeometry.of( setup );

		if ( shear == null )
			return null;

		final AffineTransform3D t = registration.copy();
		t.concatenate( shear.level0().rawToCanvas() );

		return ParallelepipedOverlap.corners( new FinalDimensions( shear.rawSize() ), t );
	}

	/**
	 * The bounding boxes of the transformed views, see {@link #viewBounds(BasicViewSetup, AffineTransform3D, int)}.
	 * For views that are not sheared they are the boxes that
	 * {@link #overlappingViewIds(Interval, Collection, Map, Map, int)} computes from the sizes of the views.
	 *
	 * @param viewIds - the views
	 * @param viewRegistrations - the transformations of (at least) these views to the target coordinates
	 * @param viewDescriptions - the descriptions of (at least) these views
	 * @param expandOverlap - by how many pixels to expand the boxes to be conservative
	 * @return the bounding box of each view in the target coordinates
	 */
	public static HashMap< ViewId, Interval > assembleBounds(
			final Collection< ? extends ViewId > viewIds,
			final Map< ? extends ViewId, ? extends AffineTransform3D > viewRegistrations,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions,
			final int expandOverlap )
	{
		final HashMap< ViewId, Interval > viewBounds = new HashMap<>();

		for ( final ViewId viewId : viewIds )
			viewBounds.put( viewId, viewBounds( viewDescriptions.get( viewId ).getViewSetup(), viewRegistrations.get( viewId ), expandOverlap ) );

		return viewBounds;
	}

	/**
	 * The extents of the transformed views that are sheared, see {@link #viewExtent(BasicViewSetup, AffineTransform3D)}.
	 *
	 * @param viewIds - the views
	 * @param viewRegistrations - the transformations of (at least) these views to the target coordinates
	 * @param viewDescriptions - the descriptions of (at least) these views
	 * @return the corners of the extent of each sheared view in the target coordinates (no entry for other views)
	 */
	public static HashMap< ViewId, double[][] > assembleExtents(
			final Collection< ? extends ViewId > viewIds,
			final Map< ? extends ViewId, ? extends AffineTransform3D > viewRegistrations,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions )
	{
		final HashMap< ViewId, double[][] > viewExtents = new HashMap<>();

		for ( final ViewId viewId : viewIds )
		{
			final double[][] extent = viewExtent( viewDescriptions.get( viewId ).getViewSetup(), viewRegistrations.get( viewId ) );

			if ( extent != null )
				viewExtents.put( viewId, extent );
		}

		return viewExtents;
	}

	/**
	 * Whether a view can have data in a target block: its bounding box intersects the block, and, if the view has an
	 * extent that does not fill its bounding box (a sheared view), the extent intersects the block as well (exactly,
	 * {@link ParallelepipedOverlap#intersects(double[][], double[][])}). So a sheared view is not asked for a block
	 * that only the padding of its image reaches.
	 *
	 * @param targetBlock - the block in the target coordinates
	 * @param viewBounds - the bounding box of the view, see {@link #viewBounds} (already expanded)
	 * @param viewExtent - the extent of the view, see {@link #viewExtent}, or null
	 * @param expandOverlap - by how many pixels the block is expanded for the test against the extent, to be conservative
	 * @return whether the block has to ask the view
	 */
	public static boolean overlaps(
			final Interval targetBlock,
			final Interval viewBounds,
			final double[][] viewExtent,
			final int expandOverlap )
	{
		if ( !overlaps( targetBlock, viewBounds ) )
			return false;

		if ( viewExtent == null || targetBlock.numDimensions() < 3 )
			return true;

		final double[] min = new double[ 3 ];
		final double[] max = new double[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			min[ d ] = targetBlock.min( d ) - expandOverlap;
			max[ d ] = targetBlock.max( d ) + expandOverlap;
		}

		return ParallelepipedOverlap.intersects( viewExtent, boxCorners( min, max ) );
	}

	/**
	 * @param min - the min of a box
	 * @param max - the max of a box
	 * @return the 8 corners of the box, in the order of {@link ParallelepipedOverlap#corners(Dimensions, AffineTransform3D)}
	 * 		(bit 0 of the index = x, bit 1 = y, bit 2 = z)
	 */
	public static double[][] boxCorners( final double[] min, final double[] max )
	{
		final double[][] corners = new double[ 8 ][ 3 ];

		for ( int i = 0; i < 8; ++i )
			for ( int d = 0; d < 3; ++d )
				corners[ i ][ d ] = ( ( i >> d ) & 1 ) == 0 ? min[ d ] : max[ d ];

		return corners;
	}

	/**
	 * Which views a target block has to ask: those that can have data in it, see
	 * {@link #overlaps(Interval, Interval, double[][], int)}. For views that are not sheared this is what
	 * {@link #overlappingViewIds(Interval, Collection, Map, Map, int)} returns.
	 *
	 * @param targetBlock - the block in the target coordinates
	 * @param allViewIds - the views to choose from
	 * @param viewRegistrations - the transformations of (at least) these views to the target coordinates
	 * @param viewDescriptions - the descriptions of (at least) these views
	 * @param expandOverlap - by how many pixels to expand the views to be conservative, e.g. {@link #defaultAffineExpansion}
	 * @return the views that can have data in the block, in the order of {@code allViewIds}
	 */
	public static final ArrayList< ViewId > viewIdsWithData(
			final Interval targetBlock,
			final Collection< ? extends ViewId > allViewIds,
			final Map< ? extends ViewId, ? extends AffineTransform3D > viewRegistrations,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions,
			final int expandOverlap )
	{
		final ArrayList< ViewId > overlappingViewIds = new ArrayList<>();

		for ( final ViewId viewId : allViewIds )
		{
			final BasicViewSetup setup = viewDescriptions.get( viewId ).getViewSetup();
			final AffineTransform3D t = viewRegistrations.get( viewId );

			if ( overlaps( targetBlock, viewBounds( setup, t, expandOverlap ), viewExtent( setup, t ), expandOverlap ) )
				overlappingViewIds.add( viewId );
		}

		return overlappingViewIds;
	}

	/**
	 * Which views a target block has to ask, from the sizes of the views: the box of the image of each view is
	 * transformed. For a sheared view that is the box of its canvas, far more than its data; use
	 * {@link #viewIdsWithData(Interval, Collection, Map, Map, int)} where views can be sheared.
	 */
	public static final ArrayList< ViewId > overlappingViewIds(
			final Interval targetBlock,
			final Collection< ? extends ViewId > allViewIds,
			final Map< ? extends ViewId, ? extends AffineTransform3D > viewRegistrations,
			final Map< ? extends ViewId, ? extends Dimensions > viewDimensions,
			final int expandOverlap )
	{
		final ArrayList< ViewId > overlappingViewIds = new ArrayList<>();

		for ( final ViewId viewId : allViewIds )
		{
			// expand to be conservative ...
			final AffineTransform3D t = viewRegistrations.get( viewId );
			final Dimensions dim = viewDimensions.get( viewId );
			final RealInterval ri = t.estimateBounds( new FinalInterval( dim ) );
			final Interval boundingBoxLocal = Intervals.largestContainedInterval( ri );
			final Interval bounds = Intervals.expand( boundingBoxLocal, expandOverlap );

			if ( overlaps( targetBlock, bounds ) )
				overlappingViewIds.add( viewId );
		}

		return overlappingViewIds;
	}

	public static boolean overlaps( final Interval interval1, final Interval interval2 )
	{
		return !Intervals.isEmpty( Intervals.intersect( interval1, interval2 ) );
	}

}
