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
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;

/**
 * An image that tells where it has data: inside a mask the image, optionally raised to a minimal
 * value, outside the mask one constant value. With the mask of {@link Masking} and e.g. a minimal
 * value of 1 and an outside value of 0, every pixel that is not 0 is image data.
 */
class InsideOutside
{
	/**
	 * @param image
	 * 		the (transformed) image, defined everywhere
	 * @param mask
	 * 		where the image has data ({@code != 0})
	 * @param minValue
	 * 		the smallest value inside the mask, smaller values of the image are raised to it;
	 * 		{@code Float.NEGATIVE_INFINITY} or {@code Float.NaN} for no minimal value
	 * @param outsideValue
	 * 		the value outside the mask
	 */
	public static BlockSupplier< FloatType > of(
			final BlockSupplier< FloatType > image,
			final BlockSupplier< UnsignedByteType > mask,
			final float minValue,
			final float outsideValue )
	{
		return new InsideOutsideBlockSupplier( image, mask, minValue, outsideValue );
	}

	private static class InsideOutsideBlockSupplier extends AbstractBlockSupplier< FloatType >
	{
		private final BlockSupplier< FloatType > image;

		private final BlockSupplier< UnsignedByteType > mask;

		private final boolean hasMinValue;

		private final float minValue;

		private final float outsideValue;

		private final TempArray< byte[] > tempArray;

		InsideOutsideBlockSupplier(
				final BlockSupplier< FloatType > image,
				final BlockSupplier< UnsignedByteType > mask,
				final float minValue,
				final float outsideValue )
		{
			this.image = image;
			this.mask = mask;
			this.hasMinValue = !Float.isNaN( minValue ) && minValue != Float.NEGATIVE_INFINITY;
			this.minValue = minValue;
			this.outsideValue = outsideValue;
			tempArray = TempArray.forPrimitiveType( BYTE );
		}

		private InsideOutsideBlockSupplier( final InsideOutsideBlockSupplier s )
		{
			image = s.image.independentCopy();
			mask = s.mask.independentCopy();
			hasMinValue = s.hasMinValue;
			minValue = s.minValue;
			outsideValue = s.outsideValue;
			tempArray = TempArray.forPrimitiveType( BYTE );
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			final int len = safeInt( Intervals.numElements( BlockInterval.asBlockInterval( interval ).size() ) );
			final byte[] tmpM = tempArray.get( len );
			final float[] fdest = Cast.unchecked( dest );

			mask.copy( interval, tmpM );

			// a block without any data does not need the image
			boolean anyInside = false;
			for ( int x = 0; x < len; ++x )
				if ( tmpM[ x ] != 0 )
				{
					anyInside = true;
					break;
				}

			if ( !anyInside )
			{
				Arrays.fill( fdest, 0, len, outsideValue );
				return;
			}

			image.copy( interval, fdest );

			if ( hasMinValue )
			{
				for ( int x = 0; x < len; ++x )
					fdest[ x ] = ( tmpM[ x ] == 0 ) ? outsideValue : Math.max( minValue, fdest[ x ] );
			}
			else
			{
				for ( int x = 0; x < len; ++x )
					if ( tmpM[ x ] == 0 )
						fdest[ x ] = outsideValue;
			}
		}

		@Override
		public BlockSupplier< FloatType > independentCopy()
		{
			return new InsideOutsideBlockSupplier( this );
		}

		@Override
		public int numDimensions()
		{
			return image.numDimensions();
		}

		private static final FloatType type = new FloatType();

		@Override
		public FloatType getType()
		{
			return type;
		}
	}
}
