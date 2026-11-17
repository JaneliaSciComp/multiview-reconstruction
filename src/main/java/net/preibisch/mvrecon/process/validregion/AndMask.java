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
package net.preibisch.mvrecon.process.validregion;

import net.imglib2.Interval;

/**
 * The pixels that are valid in two masks.
 */
final class AndMask extends BinaryMask
{
	private final BinaryMask a, b;

	/**
	 * @param a - a mask
	 * @param b - a mask on the same pixel grid
	 */
	AndMask( final BinaryMask a, final BinaryMask b )
	{
		if ( a.numDimensions() != b.numDimensions() )
			throw new IllegalArgumentException( "Two masks of " + a.numDimensions() + " and " + b.numDimensions() + " dimensions cannot be combined." );

		this.a = a;
		this.b = b;
	}

	/**
	 * @param a - a mask or null
	 * @param b - a mask on the same pixel grid or null
	 * @return the pixels that are valid in both; the other one if one is null; null if both are
	 */
	static BinaryMask of( final BinaryMask a, final BinaryMask b )
	{
		return a == null ? b : b == null ? a : new AndMask( a, b );
	}

	@Override
	public int numDimensions()
	{
		return a.numDimensions();
	}

	@Override
	public boolean isValid( final long[] position )
	{
		return a.isValid( position ) && b.isValid( position );
	}

	@Override
	public Validity validity( final Interval block )
	{
		final Validity va = a.validity( block );

		if ( va == Validity.ALL_INVALID )
			return Validity.ALL_INVALID;

		final Validity vb = b.validity( block );

		if ( vb == Validity.ALL_INVALID )
			return Validity.ALL_INVALID;

		return va == Validity.ALL_VALID && vb == Validity.ALL_VALID ? Validity.ALL_VALID : Validity.MIXED;
	}

	@Override
	public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
	{
		final int total = numElements( size );

		a.read( min, size, step, target );

		boolean any = false;

		for ( int i = 0; i < total && !any; ++i )
			any = target[ i ] != 0;

		if ( !any )
			return;

		final byte[] other = new byte[ total ];
		b.read( min, size, step, other );

		for ( int i = 0; i < total; ++i )
			target[ i ] &= other[ i ];
	}
}
