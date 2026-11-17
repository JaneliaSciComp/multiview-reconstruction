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
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;

/**
 * The plain sum of several {@code BlockSupplier<FloatType>}, e.g. of the weights of all views.
 * Views that do not overlap a block (see {@link Overlap}) are not asked and contribute 0.
 */
class Sum
{
	public static BlockSupplier< FloatType > of(
			final List< BlockSupplier< FloatType > > blocks,
			final Overlap overlap )
	{
		return new SumBlockSupplier( blocks, overlap );
	}

	private static class SumBlockSupplier extends AbstractBlockSupplier< FloatType >
	{
		private final int numDimensions;

		private final List< BlockSupplier< FloatType > > blocks;

		private final Overlap overlap;

		private final TempArray< float[] > tempArray;

		SumBlockSupplier(
				final List< BlockSupplier< FloatType > > blocks,
				final Overlap overlap )
		{
			this.numDimensions = blocks.get( 0 ).numDimensions();
			this.blocks = blocks;
			this.overlap = overlap;
			tempArray = TempArray.forPrimitiveType( FLOAT );
		}

		private SumBlockSupplier( final SumBlockSupplier s )
		{
			numDimensions = s.numDimensions;
			blocks = new ArrayList<>( s.blocks.size() );
			s.blocks.forEach( i -> blocks.add( i.independentCopy() ) );
			overlap = s.overlap;
			tempArray = TempArray.forPrimitiveType( FLOAT );
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			final BlockInterval blockInterval = BlockInterval.asBlockInterval( interval );
			final long[] srcPos = blockInterval.min();
			final int[] size = blockInterval.size();

			final int len = safeInt( Intervals.numElements( size ) );
			final float[] tmp = tempArray.get( len );

			final float[] fdest = Cast.unchecked( dest );
			Arrays.fill( fdest, 0, len, 0 );

			final long[] srcMax = new long[ srcPos.length ];
			Arrays.setAll( srcMax, d -> srcPos[ d ] + size[ d ] - 1 );
			final int[] overlapping = overlap.getOverlappingViewIndices( srcPos, srcMax );
			for ( int i : overlapping )
			{
				blocks.get( i ).copy( interval, tmp );
				for ( int x = 0; x < len; ++x )
					fdest[ x ] += tmp[ x ];
			}
		}

		@Override
		public BlockSupplier< FloatType > independentCopy()
		{
			return new SumBlockSupplier( this );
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
