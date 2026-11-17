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

import java.util.Arrays;

import net.imglib2.Interval;
import net.imglib2.algorithm.blocks.AbstractBlockSupplier;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.blocks.BlockInterval;
import net.imglib2.blocks.TempArray;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Intervals;

/**
 * A mask or a weight of a view that is restricted by a further mask: what it was where the mask is not 0, and 0
 * where the mask is 0. This is how the mask of a {@link ViewRegion} ({@link ViewRegion#restrictedTo}) is ANDed with
 * the mask of its box and cuts off its blending weight.
 */
class Restricted
{
	/**
	 * @param blocks
	 * 		a mask ({@code UnsignedByteType}) or a weight ({@code FloatType}), defined everywhere
	 * @param mask
	 * 		where {@code blocks} is kept ({@code != 0}, e.g. 1 or 255), defined everywhere in the same coordinates
	 * @param <T>
	 * 		{@code UnsignedByteType} or {@code FloatType}
	 *
	 * @return {@code blocks} where the mask is not 0, and 0 elsewhere
	 */
	public static < T extends NativeType< T > > BlockSupplier< T > of(
			final BlockSupplier< T > blocks,
			final BlockSupplier< UnsignedByteType > mask )
	{
		if ( !( blocks.getType() instanceof UnsignedByteType ) && !( blocks.getType() instanceof FloatType ) )
			throw new IllegalArgumentException( "Only masks (UnsignedByteType) and weights (FloatType) can be restricted, not " + blocks.getType().getClass().getSimpleName() + "." );

		return new RestrictedBlockSupplier<>( blocks, mask );
	}

	private static class RestrictedBlockSupplier< T extends NativeType< T > > extends AbstractBlockSupplier< T >
	{
		private final BlockSupplier< T > blocks;

		private final BlockSupplier< UnsignedByteType > mask;

		private final TempArray< byte[] > tempArray;

		RestrictedBlockSupplier(
				final BlockSupplier< T > blocks,
				final BlockSupplier< UnsignedByteType > mask )
		{
			this.blocks = blocks;
			this.mask = mask;
			tempArray = TempArray.forPrimitiveType( BYTE );
		}

		private RestrictedBlockSupplier( final RestrictedBlockSupplier< T > s )
		{
			blocks = s.blocks.independentCopy();
			mask = s.mask.independentCopy();
			tempArray = TempArray.forPrimitiveType( BYTE );
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			final int len = safeInt( Intervals.numElements( BlockInterval.asBlockInterval( interval ).size() ) );
			final byte[] tmpM = tempArray.get( len );

			mask.copy( interval, tmpM );

			// a block that the mask excludes does not need the blocks
			boolean anyInside = false;
			for ( int x = 0; x < len; ++x )
				if ( tmpM[ x ] != 0 )
				{
					anyInside = true;
					break;
				}

			if ( dest instanceof float[] )
			{
				final float[] fdest = ( float[] ) dest;

				if ( !anyInside )
				{
					Arrays.fill( fdest, 0, len, 0 );
					return;
				}

				blocks.copy( interval, fdest );

				for ( int x = 0; x < len; ++x )
					if ( tmpM[ x ] == 0 )
						fdest[ x ] = 0;
			}
			else
			{
				final byte[] bdest = ( byte[] ) dest;

				if ( !anyInside )
				{
					Arrays.fill( bdest, 0, len, ( byte ) 0 );
					return;
				}

				blocks.copy( interval, bdest );

				for ( int x = 0; x < len; ++x )
					if ( tmpM[ x ] == 0 )
						bdest[ x ] = 0;
			}
		}

		@Override
		public BlockSupplier< T > independentCopy()
		{
			return new RestrictedBlockSupplier<>( this );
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
