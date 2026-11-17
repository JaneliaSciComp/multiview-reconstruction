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
package net.preibisch.mvrecon.process.fusion.blk;

import static net.imglib2.algorithm.blocks.transform.Transform.Interpolation.NEARESTNEIGHBOR;
import static net.imglib2.algorithm.blocks.transform.Transform.Interpolation.NLINEAR;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.FinalInterval;
import net.imglib2.FinalRealInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockAlgoUtils;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.blocks.convert.Convert;
import net.imglib2.algorithm.blocks.transform.Transform;
import net.imglib2.algorithm.blocks.transform.Transform.Interpolation;
import net.imglib2.blocks.PrimitiveBlocks;
import net.imglib2.cache.img.CachedCellImg;
import net.imglib2.cache.img.ReadOnlyCachedCellImgFactory;
import net.imglib2.cache.img.ReadOnlyCachedCellImgOptions;
import net.imglib2.cache.img.optional.CacheOptions.CacheType;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.lazy.LazyFusionTools;

/**
 * What the block-based fusion ({@link BlkAffineFusion}) does per view, for any 3-dimensional image with
 * an affine transformation: the transformed {@link #image(RandomAccessibleInterval, AffineTransform3D, int) image},
 * its {@link #blending blending weight} and its {@link #mask mask}, and combiners over the views
 * ({@link #weightedAverage weighted average}, {@link #sum sum}). The image can be an image of a dataset
 * or a computed one; {@link BlkAffineFusion} itself opens the views of a dataset and returns the
 * finished fused image.
 * <p>
 * <b>Coordinates.</b> Every method takes the affine transformation from the pixel coordinates of the
 * image (the coordinates of the {@code RandomAccessibleInterval}, whose min does not have to be 0) to
 * the target coordinates. The returned {@code BlockSupplier}s are defined everywhere in the target
 * coordinates, they have no interval and no offset: {@code copy( interval, dest )} delivers any block of
 * them, {@link #cached} any interval as an image. (To get what {@link BlkAffineFusion} returns, an
 * image that starts at 0 at the min of a bounding box, preconcatenate the translation by the negative min
 * of the bounding box to the transformations.)
 * <p>
 * <b>Inside and outside.</b> Where a view has data is defined by {@code Masking}, the mask of the
 * fusion, for the image, the mask and (with a border of 0) the blending weight alike: a target pixel is
 * inside if its position in the image lies within the min and the max pixel of the image in every
 * dimension. Of the two pixel planes that bound a dimension one counts as inside and one as outside
 * (the max plane is inside if the target x axis runs forward through that dimension of the image,
 * otherwise the min plane); the old virtual fusion counted both as outside. The blending weight is 0
 * on both planes. A dimension of size 1 (the z of a 2-dimensional image) is inside at its one pixel
 * plane and for less than a pixel beyond it.
 */
public class BlkViews
{
	/**
	 * The transformed image as the fusion uses it: interpolated from the image, which continues
	 * with its border pixels outside of its interval. It has a value everywhere and does not tell
	 * where the image is, so it is combined with a weight or a mask that is 0 outside the image
	 * (e.g. by {@link #weightedAverage}), or see
	 * {@link #image(RandomAccessibleInterval, AffineTransform3D, int, float, float)}.
	 * <p>
	 * Stored images ({@code ArrayImg}, {@code CellImg}, ... and the usual views of them, what
	 * {@code PrimitiveBlocks} can copy) are copied and transformed in blocks as in the fusion; ask
	 * for blocks of a moderate size (e.g. through {@link #cached} or {@code BlockSupplier.tile}), since a
	 * block of the target copies all pixels of the image it covers. Any other image, in particular
	 * one that is computed when it is read, is sampled per target pixel instead, so that only the
	 * pixels the interpolation needs are computed (as the old virtual fusion did); the two ways
	 * agree within the precision of the interpolation.
	 *
	 * @param img
	 * 		the image, 3-dimensional (a 2-dimensional image has size 1 in z), any {@code RealType}, min does not need to be 0
	 * @param transform
	 * 		from the pixel coordinates of {@code img} to the target coordinates (copied)
	 * @param interpolation
	 * 		1==linear, 0==nearest neighbor (as for {@link BlkAffineFusion})
	 * @param <T>
	 * 		type of the image
	 *
	 * @return the transformed image in target coordinates
	 */
	public static < T extends RealType< T > > BlockSupplier< FloatType > image(
			final RandomAccessibleInterval< T > img,
			final AffineTransform3D transform,
			final int interpolation )
	{
		final BlockSupplier< FloatType > blocks = ( img.getType() instanceof NativeType ) ? storedBlocks( Cast.unchecked( img ) ) : null;

		if ( blocks != null )
			return blocks.andThen( Transform.affine( transform, interpolationMethod( interpolation ) ) );
		else
			return SampledAffine.of( Views.extendBorder( FusionTools.convertInput( img ) ), transform, interpolationMethod( interpolation ) );
	}

	private static Interpolation interpolationMethod( final int interpolation )
	{
		return ( interpolation == 1 ) ? NLINEAR : NEARESTNEIGHBOR;
	}

	/**
	 * @return the image, extended by its border pixels, as float blocks if it can be copied in blocks
	 *         (a stored image of one of the standard types), otherwise {@code null}
	 */
	private static < T extends NativeType< T > > BlockSupplier< FloatType > storedBlocks( final RandomAccessibleInterval< T > img )
	{
		try
		{
			return BlockSupplier.of( Views.extendBorder( img ), PrimitiveBlocks.OnFallback.FAIL ).andThen( Convert.convert( new FloatType() ) );
		}
		catch ( final IllegalArgumentException e )
		{
			// not a view of a stored image that PrimitiveBlocks understands, or not a type that can be converted in blocks
			return null;
		}
	}

	/**
	 * The transformed image that tells where it has data: inside the image (see {@link #mask}, with
	 * a border of 0) the interpolated value, which is at least {@code minValue}, outside the image
	 * exactly {@code outsideValue}. With e.g. a minimal value of 1 and an outside value of 0, every
	 * pixel that is not 0 is image data. Inside, only pixels of the image are interpolated. An image
	 * that is computed when it is read is only computed for the target pixels inside.
	 *
	 * @param img
	 * 		the image, 3-dimensional (a 2-dimensional image has size 1 in z), any {@code RealType}, min does not need to be 0
	 * @param transform
	 * 		from the pixel coordinates of {@code img} to the target coordinates (copied)
	 * @param interpolation
	 * 		1==linear, 0==nearest neighbor (as for {@link BlkAffineFusion})
	 * @param minValue
	 * 		the smallest value inside the image, smaller interpolated values are raised to it;
	 * 		{@code Float.NEGATIVE_INFINITY} (or {@code Float.NaN}) for no minimal value
	 * @param outsideValue
	 * 		the value outside the image
	 * @param <T>
	 * 		type of the image
	 *
	 * @return the transformed image in target coordinates
	 */
	public static < T extends RealType< T > > BlockSupplier< FloatType > image(
			final RandomAccessibleInterval< T > img,
			final AffineTransform3D transform,
			final int interpolation,
			final float minValue,
			final float outsideValue )
	{
		final BlockSupplier< UnsignedByteType > mask = mask( img, null, transform );
		final BlockSupplier< FloatType > blocks = ( img.getType() instanceof NativeType ) ? storedBlocks( Cast.unchecked( img ) ) : null;

		if ( blocks != null )
			return InsideOutside.of( blocks.andThen( Transform.affine( transform, interpolationMethod( interpolation ) ) ), mask, minValue, outsideValue );
		else
			return SampledAffine.of( Views.extendBorder( FusionTools.convertInput( img ) ), transform, interpolationMethod( interpolation ), mask, minValue, outsideValue );
	}

	/**
	 * The blending weight of a transformed image, {@code 0 <= w <= 1}: 0 for the outermost
	 * {@code border} pixels of the image and outside of it, then rising to 1 over {@code range}
	 * pixels (a cosine ramp, the product over the dimensions), and 1 further inside.
	 * <p>
	 * The border can be negative: the weight then starts to rise {@code -border} pixels outside of
	 * the image and has reached {@code w( -border / range )} at its first and last pixel (1 if
	 * {@code -border >= range}), so that all of the image has a weight. Outside of the image such a
	 * weight belongs to no image data, {@link #bounds} takes it into account. A dimension of size 1
	 * (the z of a 2-dimensional image) has no border and no ramp: there the weight is the one of the
	 * other dimensions where the image is inside (see the class description) and 0 elsewhere.
	 * <p>
	 * Border and range are in pixels of the image; {@code FusionTools.adjustBlending} converts values
	 * meant in target pixels.
	 *
	 * @param interval
	 * 		the interval of the image (e.g. the image itself)
	 * @param border
	 * 		pixels at the border of the image without weight, per dimension; can be negative
	 * @param range
	 * 		length of the ramp in pixels, per dimension
	 * @param transform
	 * 		from the pixel coordinates of the image to the target coordinates (copied)
	 *
	 * @return the blending weight in target coordinates
	 */
	public static BlockSupplier< FloatType > blending(
			final Interval interval,
			final float[] border,
			final float[] range,
			final AffineTransform3D transform )
	{
		return Blending.create( interval, border, range, transform );
	}

	/**
	 * The mask of a transformed image: 1 inside the image, 0 for its outermost {@code border} pixels
	 * and outside of it. This is the mask the fusion uses, see the class description for the pixels
	 * exactly at the bounds of the image.
	 *
	 * @param interval
	 * 		the interval of the image (e.g. the image itself)
	 * @param border
	 * 		pixels at the border of the image that are masked out, per dimension; {@code null} for none
	 * @param transform
	 * 		from the pixel coordinates of the image to the target coordinates (copied)
	 *
	 * @return the mask (0 or 1) in target coordinates
	 */
	public static BlockSupplier< UnsignedByteType > mask(
			final Interval interval,
			final float[] border,
			final AffineTransform3D transform )
	{
		return Masking.create( interval, border == null ? new float[ interval.numDimensions() ] : border, transform );
	}

	/**
	 * The bounding box of a transformed image in target coordinates, with a margin: outside of it
	 * the mask and the blending weight of the image are 0. The combiners use it to leave out the
	 * views that a block does not touch.
	 *
	 * @param interval
	 * 		the interval of the image (e.g. the image itself)
	 * @param border
	 * 		the border of the blending weight if it is negative in any dimension (the weight then
	 * 		reaches beyond the image), otherwise it can be {@code null}
	 * @param transform
	 * 		from the pixel coordinates of the image to the target coordinates
	 *
	 * @return the bounding box in target coordinates
	 */
	public static Interval bounds(
			final Interval interval,
			final float[] border,
			final AffineTransform3D transform )
	{
		final double[] min = interval.minAsDoubleArray();
		final double[] max = interval.maxAsDoubleArray();

		if ( border != null )
			for ( int d = 0; d < min.length; ++d )
				if ( border[ d ] < 0 )
				{
					min[ d ] += border[ d ];
					max[ d ] -= border[ d ];
				}

		return Intervals.expand(
				Intervals.smallestContainingInterval( transform.estimateBounds( new FinalRealInterval( min, max ) ) ),
				LazyFusionTools.defaultAffineExpansion );
	}

	/**
	 * The weighted average of the images of several views, {@code sum( w_i * image_i ) / sum( w_i )}
	 * per pixel, and 0 where no view has a weight (as {@link BlkAffineFusion} computes it). A view
	 * contributes only where its weight is not 0, there its image can have any value (also NaN).
	 *
	 * @param images
	 * 		the transformed images, see {@link #image(RandomAccessibleInterval, AffineTransform3D, int)}
	 * @param weights
	 * 		the weight of each image, e.g. {@link #blending} (or {@link #mask} converted to float)
	 * @param bounds
	 * 		the {@link #bounds} of each view: a view is left out of the blocks that do not intersect
	 * 		its bounds, there its weight has to be 0; {@code null} to ask every view for every block
	 *
	 * @return the weighted average in target coordinates
	 */
	public static BlockSupplier< FloatType > weightedAverage(
			final List< BlockSupplier< FloatType > > images,
			final List< BlockSupplier< FloatType > > weights,
			final List< ? extends Interval > bounds )
	{
		if ( images.isEmpty() )
			throw new IllegalArgumentException( "No images to average." );

		if ( images.size() != weights.size() )
			throw new IllegalArgumentException( "Images and weights do not have the same size: " + images.size() + " != " + weights.size() );

		return WeightedAverage.of( new ArrayList<>( images ), new ArrayList<>( weights ), overlap( images.size(), bounds ) );
	}

	/**
	 * The sum of several {@code BlockSupplier}s per pixel, e.g. of the weights of all views.
	 *
	 * @param blocks
	 * 		what to add up, e.g. the {@link #blending} weights of the views
	 * @param bounds
	 * 		the {@link #bounds} of each view: a view is left out of the blocks that do not intersect
	 * 		its bounds, there it has to be 0; {@code null} to ask every view for every block
	 *
	 * @return the sum in target coordinates
	 */
	public static BlockSupplier< FloatType > sum(
			final List< BlockSupplier< FloatType > > blocks,
			final List< ? extends Interval > bounds )
	{
		if ( blocks.isEmpty() )
			throw new IllegalArgumentException( "Nothing to add up." );

		return Sum.of( new ArrayList<>( blocks ), overlap( blocks.size(), bounds ) );
	}

	/**
	 * An interval of a {@code BlockSupplier} as an image that is computed when it is accessed, in
	 * blocks that are kept while memory allows (a {@code CachedCellImg} with soft references,
	 * as "Display fused" uses it). Nothing is computed by this call; the image can be used like a
	 * virtual one or copied (e.g. {@code FusionTools.copyImg}); see {@link #cachedBounded} for an
	 * image that holds on to its blocks.
	 *
	 * @param blocks
	 * 		e.g. a transformed image, a weight or a fused image
	 * @param interval
	 * 		the interval of {@code blocks} to show, in its (the target) coordinates
	 * @param blockSize
	 * 		the size of the blocks that are computed and kept (extended or truncated to the number of dimensions)
	 * @param <T>
	 * 		type of the blocks
	 *
	 * @return the image over {@code interval} (its min is the min of {@code interval})
	 */
	public static < T extends NativeType< T > > RandomAccessibleInterval< T > cached(
			final BlockSupplier< T > blocks,
			final Interval interval,
			final int... blockSize )
	{
		return cellImg( blocks, interval, ReadOnlyCachedCellImgOptions.options().cellDimensions( blockSize ) );
	}

	/**
	 * As {@link #cached}, but the image holds on to the blocks it computed: the {@code maxNumBlocks}
	 * most recently used blocks stay in memory as long as the image is used (strong references),
	 * whatever memory is needed elsewhere. A block beyond that number is dropped and computed again
	 * when it is accessed again. The image needs at most {@code maxNumBlocks} blocks of memory; with
	 * at least as many as it has blocks, everything is computed once.
	 *
	 * @param blocks
	 * 		e.g. a transformed image, a weight or a fused image
	 * @param interval
	 * 		the interval of {@code blocks} to show, in its (the target) coordinates
	 * @param maxNumBlocks
	 * 		the number of blocks that are held
	 * @param blockSize
	 * 		the size of the blocks that are computed and held (extended or truncated to the number of dimensions)
	 * @param <T>
	 * 		type of the blocks
	 *
	 * @return the image over {@code interval} (its min is the min of {@code interval})
	 */
	public static < T extends NativeType< T > > RandomAccessibleInterval< T > cachedBounded(
			final BlockSupplier< T > blocks,
			final Interval interval,
			final long maxNumBlocks,
			final int... blockSize )
	{
		return cellImg( blocks, interval, ReadOnlyCachedCellImgOptions.options().cellDimensions( blockSize ).cacheType( CacheType.BOUNDED ).maxCacheSize( maxNumBlocks ) );
	}

	/**
	 * @return {@code interval} of {@code blocks} as a {@code CachedCellImg} with these options (the size of the cells, the cache)
	 */
	private static < T extends NativeType< T > > RandomAccessibleInterval< T > cellImg(
			final BlockSupplier< T > blocks,
			final Interval interval,
			final ReadOnlyCachedCellImgOptions options )
	{
		final long[] min = interval.minAsLongArray();

		boolean isZeroMin = true;
		for ( final long m : min )
			isZeroMin &= ( m == 0 );

		// the cells of a CachedCellImg start at 0
		final CachedCellImg< T, ? > img = new ReadOnlyCachedCellImgFactory().create(
				interval.dimensionsAsLongArray(),
				blocks.getType(),
				BlockAlgoUtils.cellLoader( isZeroMin ? blocks : new Translated<>( blocks, min ) ),
				options );

		return isZeroMin ? img : Views.translate( img, min );
	}

	/**
	 * @return for each block the views it has to ask: those whose bounds it intersects, or all
	 */
	private static Overlap overlap( final int numViews, final List< ? extends Interval > bounds )
	{
		if ( bounds != null && bounds.size() != numViews )
			throw new IllegalArgumentException( "The number of bounds is not the number of views: " + bounds.size() + " != " + numViews );

		// Overlap is made for the views of a dataset, here a view is its index in the lists
		final List< ViewId > ids = new ArrayList<>( numViews );
		final Map< ViewId, Interval > viewBounds = new HashMap<>();

		for ( int i = 0; i < numViews; ++i )
		{
			final ViewId id = new ViewId( 0, i );
			ids.add( id );
			viewBounds.put( id, bounds == null ? everywhere : bounds.get( i ) );
		}

		return new Overlap( ids, viewBounds, 0, 3 );
	}

	private static final Interval everywhere = new FinalInterval(
			new long[] { Long.MIN_VALUE / 2, Long.MIN_VALUE / 2, Long.MIN_VALUE / 2 },
			new long[] { Long.MAX_VALUE / 2, Long.MAX_VALUE / 2, Long.MAX_VALUE / 2 } );

	/**
	 * A {@code BlockSupplier} seen from another origin: block {@code interval} of this is block
	 * {@code interval + offset} of the source.
	 */
	private static class Translated< T extends NativeType< T > > implements BlockSupplier< T >
	{
		private final BlockSupplier< T > blocks;

		private final long[] offset;

		Translated( final BlockSupplier< T > blocks, final long[] offset )
		{
			this.blocks = blocks;
			this.offset = offset;
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			blocks.copy( Intervals.translate( interval, offset ), dest );
		}

		@Override
		public BlockSupplier< T > threadSafe()
		{
			return new Translated<>( blocks.threadSafe(), offset );
		}

		@Override
		public BlockSupplier< T > independentCopy()
		{
			return new Translated<>( blocks.independentCopy(), offset );
		}

		@Override
		public int numDimensions()
		{
			return blocks.numDimensions();
		}

		@Override
		public T getType()
		{
			return blocks.getType();
		}
	}
}
