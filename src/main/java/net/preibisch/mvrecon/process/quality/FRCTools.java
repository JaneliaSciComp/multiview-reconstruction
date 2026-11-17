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
package net.preibisch.mvrecon.process.quality;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.Point;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.blocks.convert.Convert;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.ConstantUtils;
import net.imglib2.util.Pair;
import net.imglib2.util.Util;
import net.imglib2.util.ValuePair;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.blk.BlkViews;
import net.preibisch.mvrecon.process.fusion.blk.MaskedViews;
import net.preibisch.mvrecon.process.fusion.blk.ShearedViews;
import net.preibisch.mvrecon.process.fusion.blk.ViewRegion;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

public class FRCTools
{
	/** the size of the blocks in which a fused quality image is computed (fuseRAIs) */
	private static final int[] fusionBlockSize = new int[] { 32, 32, 32 };

	/** the downsampling factors of an image at full resolution: the quality images are computed on those */
	private static final double[] fullResolution = new double[] { 1, 1, 1 };

	/**
	 * Whether the quality (FRC) of views can be estimated. It cannot for sheared (stage-scanned) views yet: the FRC
	 * ({@link #computeFRC}) compares squares of neighbouring planes of the image of a view as it is loaded. The image
	 * of a sheared view is its canvas: it is padded with zeros, which a square near the slanted faces of the data
	 * would read, and its planes are shifted against each other by the leftover of the shear (up to half a pixel per
	 * plane, up to a pixel between the two planes that are compared and more for the relative FRC), which lowers
	 * their correlation by an amount that depends on the shear of the view. What is missing: squares that lie in the
	 * raw data of every plane they read, resampled through the leftover shear so that the planes show the same
	 * lateral region.
	 *
	 * @param spimData - the dataset
	 * @param viewIds - the views whose quality is to be estimated
	 * @return null if the quality of these views can be estimated, otherwise the reason why it cannot
	 */
	public static String refusal( final AbstractSpimData< ? > spimData, final Collection< ? extends ViewId > viewIds )
	{
		final ArrayList< ViewId > sheared = new ArrayList<>();

		for ( final ViewId viewId : viewIds )
			if ( ShearedViews.isSheared( viewId, spimData.getSequenceDescription().getViewDescriptions() ) )
				sheared.add( viewId );

		if ( sheared.isEmpty() )
			return null;

		return "The image quality (FRC) cannot be estimated for sheared (stage-scanned) views yet: it compares neighbouring planes of the image of a view as "
				+ "it is loaded, and the image of a sheared view is padded with zeros and its planes are shifted against each other by the leftover of the "
				+ "shear. " + sheared.size() + " of the " + viewIds.size() + " selected views are sheared (the first one: " + Group.pvid( sheared.get( 0 ) )
				+ "). Please select views that are not sheared.";
	}

	public static FRCRealRandomAccessible< FloatType > computeFRC(
			final ViewId viewId,
			final BasicImgLoader imgLoader,
			final int zStepSize,
			final int fftSize,
			final boolean relative )
	{
		IOFunctions.println( new Date( System.currentTimeMillis() ) + ": Loading view " +  Group.pvid( viewId ) + " ..." );

		final RandomAccessibleInterval input = imgLoader.getSetupImgLoader( viewId.getViewSetupId() ).getImage( viewId.getTimePointId() );
		//DisplayImage.getImagePlusInstance( input, true, "Fused, Virtual", 0, 255 ).show();

		IOFunctions.println( new Date( System.currentTimeMillis() ) + ": Computing FRC for " +  Group.pvid( viewId ) + " ..." );

		final FRCRealRandomAccessible< FloatType > frc = distributeGridFRC( input, 0.1, zStepSize, fftSize, relative, FRCRealRandomAccessible.relativeFRCDist, null );
		//DisplayImage.getImagePlusInstance( frc.getRandomAccessibleInterval(), true, "Fused, Virtual", Double.NaN, Double.NaN ).show();

		return frc;
	}

	/**
	 * Fuses images with transformations (the average with the blending of the fusion). Every image has data in its
	 * whole interval; for images that were computed on views of a dataset use
	 * {@link #fuseRAIs(AbstractSpimData, List, Collection, double, Interval, int)}.
	 *
	 * @param data - the images and their transformations to global coordinates
	 * @param downsampling - the downsampling of the bounding box, {@code Double.NaN} for none
	 * @param boundingBox - the bounding box in global coordinates
	 * @param interpolation - 1==linear, 0==nearest neighbor
	 * @return the fused image of the (downsampled) bounding box, with a min of 0, computed in blocks when it is accessed
	 */
	public static RandomAccessibleInterval< FloatType > fuseRAIs(
			final Collection< Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > > data,
			final double downsampling,
			final Interval boundingBox,
			final int interpolation )
	{
		return fuseRAIs( null, null, data, downsampling, boundingBox, interpolation );
	}

	/**
	 * Fuses images that were computed on views of a dataset (the average with the blending of the fusion), e.g. the
	 * quality images. An image is used, and has a weight, only where its view has data that may be used
	 * ({@link BlkViews#region}): for an ordinary view in the whole image, for a sheared (stage-scanned) view, whose
	 * image is padded with zeros, in its valid region. Note that this is about fusing: {@link #computeFRC} itself
	 * measures on the image as it is opened and is not made for sheared views (the plugin refuses them).
	 * <p>
	 * <b>Views with masks.</b> If any of the views has a mask (a stored mask, a box set, or both), the images are
	 * fused as the affine fusion fuses views with masks by default: as the <em>plain average</em> of the images, each
	 * with a weight of 1 where every pixel that its interpolation reads is valid in the mask of its view, and of 0
	 * elsewhere (a line in the log says so). Nothing of a masked pixel enters, and nothing is blended: blending
	 * towards the edge of a mask is not written yet, and a hard step in a blended weight is not used instead
	 * ({@link MaskedViews}). Without masks nothing changes.
	 *
	 * @param spimData - the dataset, or null if the images are not views of a dataset
	 * @param viewIds - for every image (in the order of {@code data}) the view it was computed on: the image has the
	 * 		interval of the image of that view at full resolution and its transformation is the one of the pixels of
	 * 		that view; null if the images are not views of a dataset
	 * @param data - the images and their transformations to global coordinates
	 * @param downsampling - the downsampling of the bounding box, {@code Double.NaN} for none
	 * @param boundingBox - the bounding box in global coordinates
	 * @param interpolation - 1==linear, 0==nearest neighbor
	 * @return the fused image of the (downsampled) bounding box, with a min of 0, computed in blocks when it is accessed
	 */
	public static RandomAccessibleInterval< FloatType > fuseRAIs(
			final AbstractSpimData< ? > spimData,
			final List< ? extends ViewId > viewIds,
			final Collection< Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > > data,
			final double downsampling,
			final Interval boundingBox,
			final int interpolation )
	{
		if ( spimData != null && viewIds != null && viewIds.size() != data.size() )
			throw new IllegalArgumentException( "The number of views is not the number of images: " + viewIds.size() + " != " + data.size() );

		final Interval bb;

		if ( !Double.isNaN( downsampling ) )
			bb = TransformVirtual.scaleBoundingBox( boundingBox, 1.0 / downsampling );
		else
			bb = boundingBox;

		final long[] dim = new long[ bb.numDimensions() ];
		bb.dimensions( dim );

		// nothing to fuse
		if ( data.isEmpty() )
			return Views.interval( ConstantUtils.constantRandomAccessible( new FloatType(), dim.length ), new FinalInterval( dim ) );

		final ArrayList< BlockSupplier< FloatType > > images = new ArrayList<>();
		final ArrayList< BlockSupplier< FloatType > > weights = new ArrayList<>();
		final ArrayList< Interval > bounds = new ArrayList<>();

		// views with masks are averaged inside their masks, without blending (as the fusion does, MaskedViews)
		final boolean anyMask = spimData instanceof SpimData2 && viewIds != null && MaskedViews.anyMask( ( ( SpimData2 ) spimData ).getViewMasks(), viewIds );

		if ( anyMask )
			IOFunctions.println( "Views with masks: the images are fused as their plain average inside the masks of the views, without blending "
					+ "(blending towards the edge of a mask is not written yet)." );

		int i = 0;

		for ( final Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > d : data )
		{
			AffineTransform3D model = d.getB();

			if ( !Double.isNaN( downsampling ) )
			{
				model = model.copy();
				TransformVirtual.scaleTransform( model, 1.0 / downsampling );
			}

			// where the image may be used: everywhere, or for an image of a view where the view has usable data
			// (the image of a sheared view is padded with zeros, a view can have a mask)
			final ViewRegion region = ( spimData == null || viewIds == null ) ?
					ViewRegion.ofImage( d.getA(), model ) : BlkViews.region( spimData, viewIds.get( i ), fullResolution, d.getA(), model, interpolation );
			++i;

			// 0 outside of the image as before; with an outside value an image that is computed when it is read (the
			// quality images are) is only computed for the fused pixels inside of it
			images.add( BlkViews.image( d.getA(), model, interpolation, Float.NEGATIVE_INFINITY, 0, region ) );

			final float[] blending = Util.getArrayFromValue( FusionTools.defaultBlendingRange, 3 );
			final float[] border = Util.getArrayFromValue( FusionTools.defaultBlendingBorder, 3 );

			// adjust both for z-scaling (anisotropy), downsampling, and registrations itself
			
			FusionTools.adjustBlending( getDimensions( d.getA() ), "", blending, border, model );

			// the plain average for views with masks: a weight of 1 where the view may be used (the mask of the
			// region, with the mask of its view), as the average of the affine fusion; otherwise the blending
			if ( anyMask )
				weights.add( BlkViews.mask( region, border ).andThen( Convert.convert( new FloatType() ) ) );
			else
				weights.add( BlkViews.blending( region, border, blending ) );

			bounds.add( BlkViews.bounds( region, border ) );
		}

		// the fused image of the bounding box (min is 0), computed in blocks when it is accessed
		return Views.zeroMin( BlkViews.cached( BlkViews.weightedAverage( images, weights, bounds ), bb, fusionBlockSize ) );
	}


	public static FinalDimensions getDimensions( final Interval interval )
	{
		final long[] dim = new long[ interval.numDimensions() ];

		for ( int d = 0; d < dim.length; ++d )
			dim[ d ] = interval.dimension( d );

		return new FinalDimensions( dim );
	}

	public static FRCRealRandomAccessible< FloatType > fixedGridFRC( final RandomAccessibleInterval< FloatType > input, final int distanceXY, final int distanceZ, final int fhtSqSize, final boolean relative, final int zMinDist, final ExecutorService service )
	{
		final ArrayList< Point > locations = new ArrayList<>();

		final ArrayList< Pair< Long, Long > > xyPositions = fixedGridXY( input, distanceXY );

		for ( int z = zMinDist; z < input.dimension( 2 ) - zMinDist; z += distanceZ )
			for ( final Pair< Long, Long > xy : xyPositions )
				locations.add( new Point( xy.getA(), xy.getB(), z ) );

		return new FRCRealRandomAccessible<>( input, locations, fhtSqSize, relative, service );
	}

	public static FRCRealRandomAccessible< FloatType > distributeGridFRC( final RandomAccessibleInterval< FloatType > input, final double overlapTolerance, final int distanceZ, final int fhtSqSize, final boolean relative, final int zMinDist, final ExecutorService service )
	{
		return new FRCRealRandomAccessible<>( input, distributeGridLocations( input, overlapTolerance, distanceZ, fhtSqSize, zMinDist ), fhtSqSize, relative, service );
	}

	/**
	 * @return the locations at which {@link #distributeGridFRC} measures the quality of an image: squares distributed
	 * 		over xy, in every {@code distanceZ}-th plane from {@code zMinDist} on
	 */
	public static ArrayList< Point > distributeGridLocations( final Interval input, final double overlapTolerance, final int distanceZ, final int fhtSqSize, final int zMinDist )
	{
		final ArrayList< Point > locations = new ArrayList<>();

		final ArrayList< Pair< Long, Long > > xyPositions = distributeSquaresXY( input, fhtSqSize, overlapTolerance );

		
		for ( int z = zMinDist; z < input.dimension( 2 ) - zMinDist; z += distanceZ )
			for ( final Pair< Long, Long > xy : xyPositions )
				locations.add( new Point( xy.getA(), xy.getB(), z ) );

		return locations;
	}

	/**
	 * The quality of a view of a dataset, as {@link #computeFRC(ViewId, BasicImgLoader, int, int, boolean)} computes
	 * it, but measured only where the view is valid: at the locations of the grid at which every pixel that the
	 * measurement reads holds data of the view (not the zero padding of the image of a sheared view) and lies inside
	 * the mask of the view (its stored mask and its box set), see {@link FRCRealRandomAccessible#measurable}. The
	 * quality image has, at every pixel, the value of the nearest location that was measured (0 everywhere if none
	 * could be). For a view that is not sheared and has no mask the result is the one of the method without the
	 * dataset.
	 *
	 * @param spimData - the dataset (the image loader, the shear of the view setup, the masks)
	 * @param viewId - the view
	 * @param zStepSize - the distance in z between two measured planes
	 * @param fftSize - the size of the squares the Fourier ring correlation is computed on
	 * @param relative - whether the relative quality is measured
	 * @return the quality of the view
	 */
	public static FRCRealRandomAccessible< FloatType > computeFRC(
			final net.preibisch.mvrecon.fiji.spimdata.SpimData2 spimData,
			final ViewId viewId,
			final int zStepSize,
			final int fftSize,
			final boolean relative )
	{
		IOFunctions.println( new Date( System.currentTimeMillis() ) + ": Loading view " +  Group.pvid( viewId ) + " ..." );

		final RandomAccessibleInterval input = spimData.getSequenceDescription().getImgLoader().getSetupImgLoader( viewId.getViewSetupId() ).getImage( viewId.getTimePointId() );

		IOFunctions.println( new Date( System.currentTimeMillis() ) + ": Computing FRC for " +  Group.pvid( viewId ) + " ..." );

		// the grid of the method without the dataset, of which only the locations in the valid region are measured
		final ArrayList< Point > locations = distributeGridLocations( input, 0.1, zStepSize, fftSize, FRCRealRandomAccessible.relativeFRCDist );

		return new FRCRealRandomAccessible< FloatType >( input, FRCRealRandomAccessible.measurable( spimData, viewId, input, locations, fftSize, relative ), fftSize, relative, null );
	}

	public static ArrayList< Pair< Long, Long > > fixedGridXY( final Interval interval, final long distance )
	{
		final long lx = interval.dimension( 0 );
		final long ly = interval.dimension( 1 );

		System.out.println( "lx: " + lx );
		System.out.println( "ly: " + ly );

		long sqX = Math.max( 1, lx / distance );
		if ( lx % distance > 0 ) ++sqX;

		long sqY = Math.max( 1, ly / distance );
		if ( ly % distance > 0 ) ++sqY;

		System.out.println( "SquaresX: " + sqX );
		System.out.println( "SquaresY: " + sqY );

		final ArrayList< Long > xPos = getLocations( sqX, lx );
		final ArrayList< Long > yPos = getLocations( sqY, ly );

		final ArrayList< Pair< Long, Long > > list = new ArrayList<>();

		for ( final long x : xPos )
			System.out.println( x );

		System.out.println();

		for ( final long y : yPos )
			System.out.println( y );

		for ( int y = 0; y < yPos.size(); ++y )
			for ( int x = 0; x < xPos.size(); ++x )
				list.add( new ValuePair< Long, Long >( xPos.get( x ) + interval.min( 0 ), yPos.get( y ) + interval.min( 1 ) ) );

		return list;
	}

	public static ArrayList< Pair< Long, Long > > distributeSquaresXY( final Interval interval, final long length, final double overlapTolerance )
	{
		final long lx = interval.dimension( 0 );
		final long ly = interval.dimension( 1 );

		System.out.println( "lx: " + lx );
		System.out.println( "ly: " + ly );

		long sqX = lx / length;
		final long modX = lx % length;

		long sqY = ly / length;
		final long modY = ly % length;

		System.out.println( "sqX: " + sqX + " modX: " + modX + " relX: " + (double)modX / (double)length );
		System.out.println( "sqY: " + sqY + " modY: " + modX + " relY: " + (double)modY / (double)length );

		if ( (double)modX / (double)length >= overlapTolerance || sqX == 0 )
			++sqX;

		if ( (double)modY / (double)length >= overlapTolerance || sqY == 0 )
			++sqY;

		System.out.println( "SquaresX: " + sqX );
		System.out.println( "SquaresY: " + sqY );

		final ArrayList< Long > xPos = getLocations( sqX, lx );
		final ArrayList< Long > yPos = getLocations( sqY, ly );

		for ( final long x : xPos )
			System.out.println( x );

		System.out.println();

		for ( final long y : yPos )
			System.out.println( y );

		final ArrayList< Pair< Long, Long > > list = new ArrayList<>();

		for ( int y = 0; y < yPos.size(); ++y )
			for ( int x = 0; x < xPos.size(); ++x )
				list.add( new ValuePair< Long, Long >( xPos.get( x ) + interval.min( 0 ), yPos.get( y ) + interval.min( 1 ) ) );

		return list;
	}

	protected static final ArrayList< Long > getLocations( final long numSq, final long imgSize )
	{
		final ArrayList< Long > pos = new ArrayList<>();

		final double dist = (double)imgSize / (double)numSq;
		final double inc = (double)imgSize / ( numSq * 2.0 );

		for ( int i = 0; i < numSq; ++i )
			pos.add( Math.round( inc + i * dist ) );

		return pos;
	}

}
