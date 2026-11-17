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

import static net.imglib2.type.PrimitiveType.BYTE;
import static net.imglib2.util.Util.safeInt;

import net.imglib2.Interval;
import net.imglib2.RandomAccessible;
import net.imglib2.RealRandomAccess;
import net.imglib2.algorithm.blocks.AbstractBlockSupplier;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.blocks.transform.Transform.Interpolation;
import net.imglib2.blocks.BlockInterval;
import net.imglib2.blocks.TempArray;
import net.imglib2.interpolation.randomaccess.NLinearInterpolatorFactory;
import net.imglib2.interpolation.randomaccess.NearestNeighborInterpolatorFactory;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;

/**
 * An affine-transformed image that is sampled per target pixel: every pixel of a block is mapped into
 * the image and interpolated there, so only the pixels of the image that the interpolation needs are
 * read (1 for nearest neighbor, 8 for linear interpolation), and with a mask only for the target
 * pixels inside the mask.
 * <p>
 * This is for images that are computed when they are read. {@code Transform.affine} first copies
 * all pixels of the image that a block covers, which is the fast way for stored images, but evaluates
 * a computed image at every one of its pixels, however much the transformation scales it down.
 */
class SampledAffine
{
	/**
	 * The transformed image, sampled at every target pixel.
	 *
	 * @param image
	 * 		the image, defined everywhere (extended), 3-dimensional
	 * @param transform
	 * 		from the pixel coordinates of the image to the target coordinates (copied)
	 * @param interpolation
	 * 		nearest neighbor or n-linear
	 */
	public static BlockSupplier< FloatType > of(
			final RandomAccessible< FloatType > image,
			final AffineTransform3D transform,
			final Interpolation interpolation )
	{
		return new SampledAffineBlockSupplier( image, transform.inverse().copy(), interpolation, null, Float.NaN, 0 );
	}

	/**
	 * The transformed image, sampled at the target pixels inside a mask and constant outside of it
	 * (what {@link InsideOutside} makes of an image and a mask, without sampling outside).
	 *
	 * @param image
	 * 		the image, defined everywhere (extended), 3-dimensional
	 * @param transform
	 * 		from the pixel coordinates of the image to the target coordinates (copied)
	 * @param interpolation
	 * 		nearest neighbor or n-linear
	 * @param mask
	 * 		where the image has data ({@code != 0}), in target coordinates
	 * @param minValue
	 * 		the smallest value inside the mask, smaller values of the image are raised to it;
	 * 		{@code Float.NEGATIVE_INFINITY} or {@code Float.NaN} for no minimal value
	 * @param outsideValue
	 * 		the value outside the mask
	 */
	public static BlockSupplier< FloatType > of(
			final RandomAccessible< FloatType > image,
			final AffineTransform3D transform,
			final Interpolation interpolation,
			final BlockSupplier< UnsignedByteType > mask,
			final float minValue,
			final float outsideValue )
	{
		return new SampledAffineBlockSupplier( image, transform.inverse().copy(), interpolation, mask, minValue, outsideValue );
	}

	private static class SampledAffineBlockSupplier extends AbstractBlockSupplier< FloatType >
	{
		private final RandomAccessible< FloatType > image;

		private final AffineTransform3D transformToSource;

		private final Interpolation interpolation;

		/**
		 * constant partial differential vector of transformToSource in X.
		 */
		private final double[] d0;

		private final RealRandomAccess< FloatType > access;

		/**
		 * sample only where the mask is not 0 (if there is a mask)
		 */
		private final BlockSupplier< UnsignedByteType > mask;

		private final boolean hasMinValue;

		private final float minValue;

		private final float outsideValue;

		private final TempArray< byte[] > tempArray;

		private final double[] pdest = new double[ 3 ];

		private final double[] psrc = new double[ 3 ];

		private final double[] pos = new double[ 3 ];

		SampledAffineBlockSupplier(
				final RandomAccessible< FloatType > image,
				final AffineTransform3D transformToSource,
				final Interpolation interpolation,
				final BlockSupplier< UnsignedByteType > mask,
				final float minValue,
				final float outsideValue )
		{
			this.image = image;
			this.transformToSource = transformToSource;
			this.interpolation = interpolation;
			this.d0 = transformToSource.d( 0 ).positionAsDoubleArray();
			this.access = ( interpolation == Interpolation.NLINEAR )
					? Views.interpolate( image, new NLinearInterpolatorFactory<>() ).realRandomAccess()
					: Views.interpolate( image, new NearestNeighborInterpolatorFactory<>() ).realRandomAccess();
			this.mask = mask;
			this.hasMinValue = !Float.isNaN( minValue ) && minValue != Float.NEGATIVE_INFINITY;
			this.minValue = minValue;
			this.outsideValue = outsideValue;
			this.tempArray = TempArray.forPrimitiveType( BYTE );
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			final BlockInterval blockInterval = BlockInterval.asBlockInterval( interval );
			final long[] destPos = blockInterval.min();
			final int[] destSize = blockInterval.size();

			final float[] fdest = Cast.unchecked( dest );

			final byte[] tmpM;

			if ( mask != null )
			{
				tmpM = tempArray.get( safeInt( Intervals.numElements( destSize ) ) );
				mask.copy( interval, tmpM );
			}
			else
			{
				tmpM = null;
			}

			pdest[ 0 ] = destPos[ 0 ];
			int i = 0;
			for ( int z = 0; z < destSize[ 2 ]; ++z )
			{
				pdest[ 2 ] = z + destPos[ 2 ];
				for ( int y = 0; y < destSize[ 1 ]; ++y )
				{
					pdest[ 1 ] = y + destPos[ 1 ];
					transformToSource.apply( pdest, psrc );

					for ( int x = 0; x < destSize[ 0 ]; ++x, ++i )
					{
						if ( tmpM != null && tmpM[ i ] == 0 )
						{
							fdest[ i ] = outsideValue;
							continue;
						}

						pos[ 0 ] = psrc[ 0 ] + x * d0[ 0 ];
						pos[ 1 ] = psrc[ 1 ] + x * d0[ 1 ];
						pos[ 2 ] = psrc[ 2 ] + x * d0[ 2 ];

						access.setPosition( pos );

						final float value = access.get().get();
						fdest[ i ] = hasMinValue ? Math.max( minValue, value ) : value;
					}
				}
			}
		}

		@Override
		public BlockSupplier< FloatType > independentCopy()
		{
			return new SampledAffineBlockSupplier( image, transformToSource, interpolation, mask == null ? null : mask.independentCopy(), minValue, outsideValue );
		}

		@Override
		public int numDimensions()
		{
			return 3;
		}

		private static final FloatType type = new FloatType();

		@Override
		public FloatType getType()
		{
			return type;
		}
	}
}
