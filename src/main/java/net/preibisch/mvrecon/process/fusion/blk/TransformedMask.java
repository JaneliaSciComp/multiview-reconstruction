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

import java.util.Arrays;

import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RealInterval;
import net.imglib2.algorithm.blocks.AbstractBlockSupplier;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.blocks.transform.Transform;
import net.imglib2.algorithm.blocks.transform.Transform.Interpolation;
import net.imglib2.blocks.BlockInterval;
import net.imglib2.blocks.TempArray;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;

/**
 * The pixel mask of a view (its stored mask and its box set) in the fused image: 1 where the fused pixel may be
 * taken from the view, 0 where it may not. 8 bit throughout, nothing is interpolated.
 * <p>
 * <b>The rule.</b> A fused pixel is taken from a view only where every source pixel that contributes to its
 * interpolation is valid.
 * <ul>
 * <li><b>n-linear interpolation</b> reads the 2 x 2 x 2 cell of source pixels the position falls into. For a binary
 * mask "all of them are valid" is the minimum over that cell, so the block of the mask is eroded once by the cell
 * minimum (a pixel becomes the minimum of itself and its next neighbour in every dimension) and the transformed
 * mask is a plain lookup of the first pixel of the cell (a nearest-neighbour lookup shifted by half a pixel).</li>
 * <li><b>Nearest-neighbour interpolation</b> reads one source pixel; only its value counts.</li>
 * </ul>
 * <b>The same source positions as the image.</b> The image of the view is transformed by imglib2's block
 * transformation ({@link Transform#affine}), which computes the source position of the first pixel of every row in
 * double precision and then steps along the row in single precision, relative to the source block of the requested
 * interval. The source pixel a position belongs to therefore depends, at positions that fall onto a pixel within
 * rounding, on that arithmetic. This class repeats it step for step (the source block, the positions and the
 * rounding of {@code AbstractTransformProcessor}, {@code Affine3DProcessor} and {@code TransformLine3D} of
 * imglib2-algorithm 0.18), for the same requested interval, so that the mask looks at exactly the source pixels the
 * image interpolation reads: a pixel that is not valid never contributes, not even with a weight within rounding.
 * <p>
 * The mask is asked wherever the image is: beyond the image it has to continue its border pixels, as the image does
 * (border extension); {@code ViewMaskRegion} gives such a mask.
 */
class TransformedMask
{
	/**
	 * @param mask - the mask on the pixel grid of the image of the view that is transformed (the image that was
	 * 		opened: a pyramid level; for a sheared view its canvas), defined at every position
	 * @param transformFromSource - the transformation of that image to the fused image, the one the image itself is
	 * 		transformed with
	 * @param interpolation - the interpolation the image is transformed with
	 * @return per fused pixel 1 where all source pixels of its interpolation are valid, 0 elsewhere
	 */
	public static BlockSupplier< UnsignedByteType > create(
			final BinaryMask mask,
			final AffineTransform3D transformFromSource,
			final Interpolation interpolation )
	{
		// the inverse as the block transformation of the image computes it
		return new TransformedMaskBlockSupplier( mask, ( AffineTransform3D ) Transform.invert( transformFromSource ), interpolation );
	}

	private static class TransformedMaskBlockSupplier extends AbstractBlockSupplier< UnsignedByteType >
	{
		private final BinaryMask mask;

		private final AffineTransform3D transformToSource;

		private final Interpolation interpolation;

		private final TempArray< byte[] > tempArray;

		private final double[] pdest = new double[ 3 ];

		private final double[] psrc = new double[ 3 ];

		TransformedMaskBlockSupplier( final BinaryMask mask, final AffineTransform3D transformToSource, final Interpolation interpolation )
		{
			this.mask = mask;
			this.transformToSource = transformToSource;
			this.interpolation = interpolation;
			this.tempArray = TempArray.forPrimitiveType( BYTE );
		}

		private TransformedMaskBlockSupplier( final TransformedMaskBlockSupplier s )
		{
			this( s.mask, s.transformToSource, s.interpolation );
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			final BlockInterval blockInterval = BlockInterval.asBlockInterval( interval );
			final long[] destPos = blockInterval.min();
			final int[] destSize = blockInterval.size();

			final byte[] valid = ( byte[] ) dest;
			final int length = Util.safeInt( Intervals.numElements( destSize ) );

			// the source block of the interval, as AbstractTransformProcessor.setTargetInterval computes it
			final RealInterval bounds = transformToSource.estimateBounds( interval );
			final long[] sourcePos = new long[ 3 ];
			final int[] sourceSize = new int[ 3 ];

			switch ( interpolation )
			{
			case NEARESTNEIGHBOR:
				Arrays.setAll( sourcePos, d -> Math.round( bounds.realMin( d ) - 0.5 ) );
				Arrays.setAll( sourceSize, d -> ( int ) ( Math.round( bounds.realMax( d ) + 0.5 ) - sourcePos[ d ] ) + 1 );
				break;
			case NLINEAR:
				Arrays.setAll( sourcePos, d -> ( long ) Math.floor( bounds.realMin( d ) - 0.5 ) );
				Arrays.setAll( sourceSize, d -> ( int ) ( ( long ) Math.floor( bounds.realMax( d ) + 0.5 ) - sourcePos[ d ] ) + 2 );
				break;
			}

			final long[] sourceMax = new long[ 3 ];
			Arrays.setAll( sourceMax, d -> sourcePos[ d ] + sourceSize[ d ] - 1 );

			// nothing of the mask near the block: no need to read it
			final Validity validity = mask.validity( new FinalInterval( sourcePos, sourceMax ) );

			if ( validity != Validity.MIXED )
			{
				Arrays.fill( valid, 0, length, validity == Validity.ALL_VALID ? ( byte ) 1 : 0 );
				return;
			}

			final int ss0 = sourceSize[ 0 ];
			final int ss1 = sourceSize[ 1 ] * ss0;
			final int sourceLength = ss1 * sourceSize[ 2 ];

			final byte[] src = tempArray.get( sourceLength );
			mask.read( sourcePos, sourceSize, null, src );

			if ( interpolation == Interpolation.NLINEAR )
				cellMinimum( src, sourceSize );

			// the source position of every pixel, as Affine3DProcessor.compute and TransformLine3D compute it
			final float d0 = transformToSource.d( 0 ).getFloatPosition( 0 );
			final float d1 = transformToSource.d( 0 ).getFloatPosition( 1 );
			final float d2 = transformToSource.d( 0 ).getFloatPosition( 2 );
			final int ds0 = destSize[ 0 ];
			final float half = interpolation == Interpolation.NEARESTNEIGHBOR ? .5f : 0f;

			pdest[ 0 ] = destPos[ 0 ];
			int i = 0;
			for ( int z = 0; z < destSize[ 2 ]; ++z )
			{
				pdest[ 2 ] = z + destPos[ 2 ];
				for ( int y = 0; y < destSize[ 1 ]; ++y )
				{
					pdest[ 1 ] = y + destPos[ 1 ];
					transformToSource.apply( pdest, psrc );
					float sf0 = ( float ) ( psrc[ 0 ] - sourcePos[ 0 ] );
					float sf1 = ( float ) ( psrc[ 1 ] - sourcePos[ 1 ] );
					float sf2 = ( float ) ( psrc[ 2 ] - sourcePos[ 2 ] );

					// nearest neighbour: the pixel the position is rounded to; n-linear: the first pixel of its cell
					if ( half != 0f )
					{
						sf0 += half;
						sf1 += half;
						sf2 += half;
					}

					for ( int x = 0; x < ds0; ++x )
					{
						final int s0 = ( int ) sf0;
						final int s1 = ( int ) sf1;
						final int s2 = ( int ) sf2;
						valid[ i++ ] = src[ s2 * ss1 + s1 * ss0 + s0 ];
						sf0 += d0;
						sf1 += d1;
						sf2 += d2;
					}
				}
			}
		}

		/**
		 * Erodes a block by the minimum over the 2 x 2 x 2 cell that starts at each pixel: a pixel becomes the
		 * minimum of itself and the next pixel in every dimension (a pixel in the last row, column or plane of the
		 * block has no next one there; the interpolation never starts a cell at those).
		 *
		 * @param data - 1 or 0 for the pixels of a block, in flat order; changed in place
		 * @param size - the size of the block
		 */
		static void cellMinimum( final byte[] data, final int[] size )
		{
			final int sx = size[ 0 ];
			final int sy = size[ 1 ];
			final int sz = size[ 2 ];
			final int plane = sx * sy;

			// in ascending order a pixel is combined with pixels that were not changed yet in the same pass
			for ( int z = 0; z < sz; ++z )
				for ( int y = 0; y < sy; ++y )
				{
					final int row = z * plane + y * sx;

					for ( int x = 0; x < sx - 1; ++x )
						data[ row + x ] &= data[ row + x + 1 ];
				}

			for ( int z = 0; z < sz; ++z )
				for ( int y = 0; y < sy - 1; ++y )
				{
					final int row = z * plane + y * sx;

					for ( int x = 0; x < sx; ++x )
						data[ row + x ] &= data[ row + x + sx ];
				}

			for ( int z = 0; z < sz - 1; ++z )
			{
				final int first = z * plane;

				for ( int j = 0; j < plane; ++j )
					data[ first + j ] &= data[ first + j + plane ];
			}
		}

		@Override
		public BlockSupplier< UnsignedByteType > independentCopy()
		{
			return new TransformedMaskBlockSupplier( this );
		}

		@Override
		public int numDimensions()
		{
			return 3;
		}

		private static final UnsignedByteType type = new UnsignedByteType();

		@Override
		public UnsignedByteType getType()
		{
			return type;
		}
	}
}
