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
import static net.imglib2.type.PrimitiveType.FLOAT;
import static net.imglib2.util.Util.safeInt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import net.imglib2.Interval;
import net.imglib2.algorithm.blocks.AbstractBlockSupplier;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.blocks.BlockInterval;
import net.imglib2.blocks.TempArray;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;

class DeepestInsideWins
{
	/**
	 * Per pixel, the view in which the pixel lies deepest inside wins: among the views that are valid at the pixel
	 * (their {@code mask} is 1), the one with the largest {@code weight}.
	 * <p>
	 * Validity comes from the masks alone, the weights only rank. So a view that is valid with a weight of 0 still
	 * wins a pixel where no other view is valid (the weight of {@link #weight} is exactly 0 on the outermost pixel
	 * layer of a view, which a single tile must not lose), and a weight where the mask is 0 counts for nothing. Of
	 * views with the same weight the first one (in the order of the lists) wins; that includes an outermost pixel
	 * layer that views share (e.g. the first plane of two tiles side by side), where the weights of all of them are 0.
	 * Where no view is valid the result is 0.
	 *
	 * @param images
	 * 		the transformed images
	 * @param masks
	 * 		where each view is valid (1) or not (0), see {@link Masking}
	 * @param weights
	 * 		how deep inside its view a pixel is, {@code >= 0}, see {@link #weight}
	 * @param overlap
	 * 		which views a block has to ask
	 */
	public static BlockSupplier< FloatType > of(
			final List< BlockSupplier< FloatType > > images,
			final List< BlockSupplier< UnsignedByteType > > masks,
			final List< BlockSupplier< FloatType > > weights,
			final Overlap overlap )
	{
		return new DeepestInsideWinsBlockSupplier( images, masks, weights, overlap );
	}

	/**
	 * How deep inside a view a pixel is: the blending weight ({@link Blending}) of the view with a blending range of
	 * half its size per dimension, so that it rises from 0 at the faces of {@code interval} to 1 at its center and
	 * never saturates before. It is the product over the dimensions.
	 * <p>
	 * A dimension of one or two pixels (a 2d image, a stack of one or two planes) has no inside: it gets no ramp,
	 * the weight is the one of the other dimensions across it, so that such views are still ranked by the dimensions
	 * that have an inside.
	 *
	 * @param interval
	 * 		the box of the view (for a sheared view its valid raw box)
	 * @param border
	 * 		pixels at the faces of the box without weight, per dimension (the border of the mask of the view)
	 * @param transform
	 * 		from the coordinates of {@code interval} to the target coordinates
	 */
	public static BlockSupplier< FloatType > weight(
			final Interval interval,
			final float[] border,
			final AffineTransform3D transform )
	{
		return Blending.create( interval, border, range( interval, border ), transform );
	}

	/**
	 * @return the blending range of {@link #weight}: per dimension half the size of the interval within the border,
	 *         0 (no ramp) for a dimension of one or two pixels
	 */
	static float[] range( final Interval interval, final float[] border )
	{
		final float[] range = new float[ interval.numDimensions() ];

		for ( int d = 0; d < range.length; ++d )
		{
			final long dim = interval.dimension( d );

			range[ d ] = ( dim <= 2 ) ? 0 : Math.max( 0, ( dim - 1 ) / 2.0f - border[ d ] );
		}

		return range;
	}

	private static class DeepestInsideWinsBlockSupplier extends AbstractBlockSupplier< FloatType >
	{
		private final int numDimensions;

		private final List< BlockSupplier< FloatType > > images;

		private final List< BlockSupplier< UnsignedByteType > > masks;

		private final List< BlockSupplier< FloatType > > weights;

		private final Overlap overlap;

		private final TempArray< byte[] > tempArrayM;

		private final TempArray< float[] >[] tempArrays;

		DeepestInsideWinsBlockSupplier(
				final List< BlockSupplier< FloatType > > images,
				final List< BlockSupplier< UnsignedByteType > > masks,
				final List< BlockSupplier< FloatType > > weights,
				final Overlap overlap )
		{
			this.numDimensions = images.get( 0 ).numDimensions();
			this.images = images;
			this.masks = masks;
			this.weights = weights;
			this.overlap = overlap;
			tempArrayM = TempArray.forPrimitiveType( BYTE );
			tempArrays = Cast.unchecked( new TempArray[ 3 ] );
			Arrays.setAll( tempArrays, i -> TempArray.forPrimitiveType( FLOAT ) );
		}

		private DeepestInsideWinsBlockSupplier( final DeepestInsideWinsBlockSupplier s )
		{
			numDimensions = s.numDimensions;
			images = new ArrayList<>( s.images.size() );
			masks = new ArrayList<>( s.masks.size() );
			weights = new ArrayList<>( s.weights.size() );
			s.images.forEach( i -> images.add( i.independentCopy() ) );
			s.masks.forEach( i -> masks.add( i.independentCopy() ) );
			s.weights.forEach( i -> weights.add( i.independentCopy() ) );
			overlap = s.overlap;
			tempArrayM = TempArray.forPrimitiveType( BYTE );
			tempArrays = Cast.unchecked( new TempArray[ 3 ] );
			Arrays.setAll( tempArrays, i -> TempArray.forPrimitiveType( FLOAT ) );
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			final BlockInterval blockInterval = BlockInterval.asBlockInterval( interval );
			final long[] srcPos = blockInterval.min();
			final int[] size = blockInterval.size();

			final int len = safeInt( Intervals.numElements( size ) );
			final byte[] tmpM = tempArrayM.get( len );
			final float[] tmpI = tempArrays[ 0 ].get( len );
			final float[] tmpW = tempArrays[ 1 ].get( len );
			final float[] maxW = tempArrays[ 2 ].get( len );
			final float[] fdest = Cast.unchecked( dest );

			// maxW < 0: no view is valid at this pixel yet (weights are >= 0)
			Arrays.fill( fdest, 0, len, 0 );
			Arrays.fill( maxW, 0, len, -1 );

			final long[] srcMax = new long[ srcPos.length ];
			Arrays.setAll( srcMax, d -> srcPos[ d ] + size[ d ] - 1 );
			final int[] overlapping = overlap.getOverlappingViewIndices( srcPos, srcMax );
			for ( int i : overlapping )
			{
				masks.get( i ).copy( blockInterval, tmpM );

				boolean anyValid = false;
				for ( int x = 0; x < len && !anyValid; ++x )
					anyValid = ( tmpM[ x ] == 1 );

				// the view has no data in this block
				if ( !anyValid )
					continue;

				weights.get( i ).copy( blockInterval, tmpW );
				images.get( i ).copy( blockInterval, tmpI );
				for ( int x = 0; x < len; ++x )
				{
					if ( tmpM[ x ] == 1 )
					{
						// anything that is not a positive weight ranks last, but is still valid
						final float w = ( tmpW[ x ] > 0 ) ? tmpW[ x ] : 0;

						// the first of equal weights wins
						if ( w > maxW[ x ] )
						{
							maxW[ x ] = w;
							fdest[ x ] = tmpI[ x ];
						}
					}
				}
			}
		}

		@Override
		public BlockSupplier< FloatType > independentCopy()
		{
			return new DeepestInsideWinsBlockSupplier( this );
		}

		@Override
		public int numDimensions()
		{
			return numDimensions;
		}

		private static final FloatType type = new FloatType();

		@Override
		public FloatType getType()
		{
			return type;
		}
	}
}
