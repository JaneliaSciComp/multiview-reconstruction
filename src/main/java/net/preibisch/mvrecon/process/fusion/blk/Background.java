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

import static net.imglib2.util.Util.safeInt;

import java.util.Arrays;

import net.imglib2.Interval;
import net.imglib2.algorithm.blocks.AbstractBlockSupplier;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;

/**
 * The fused image that no view contributes to: zero everywhere, which is what the combiners
 * ({@link WeightedAverage}, {@link MaxIntensity}, ...) give for a block that no view overlaps.
 * They cannot be created without a view.
 */
class Background
{
	public static BlockSupplier< FloatType > of( final int numDimensions )
	{
		return new BackgroundBlockSupplier( numDimensions );
	}

	private static class BackgroundBlockSupplier extends AbstractBlockSupplier< FloatType >
	{
		private static final FloatType type = new FloatType();

		private final int numDimensions;

		BackgroundBlockSupplier( final int numDimensions )
		{
			this.numDimensions = numDimensions;
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			final float[] fdest = Cast.unchecked( dest );
			Arrays.fill( fdest, 0, safeInt( Intervals.numElements( interval ) ), 0 );
		}

		@Override
		public BlockSupplier< FloatType > independentCopy()
		{
			// no state
			return this;
		}

		@Override
		public int numDimensions()
		{
			return numDimensions;
		}

		@Override
		public FloatType getType()
		{
			return type;
		}
	}
}
