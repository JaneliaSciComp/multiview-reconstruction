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

import java.util.Arrays;

import net.imglib2.Interval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;

/**
 * A fused image without data: 0 everywhere, what the combiners of the fusion return where no view has data. It is
 * the result of a fusion whose views do not reach the fused interval.
 */
class Zeros implements BlockSupplier< FloatType >
{
	private static final FloatType type = new FloatType();

	/**
	 * @param interval
	 * 		the block to copy
	 * @param dest
	 * 		{@code float[]} array to copy into.
	 */
	@Override
	public void copy( final Interval interval, final Object dest )
	{
		Arrays.fill( ( float[] ) dest, 0, Util.safeInt( Intervals.numElements( interval ) ), 0 );
	}

	@Override
	public BlockSupplier< FloatType > threadSafe()
	{
		return this;
	}

	@Override
	public BlockSupplier< FloatType > independentCopy()
	{
		return this;
	}

	@Override
	public int numDimensions()
	{
		return 3;
	}

	@Override
	public FloatType getType()
	{
		return type;
	}
}
