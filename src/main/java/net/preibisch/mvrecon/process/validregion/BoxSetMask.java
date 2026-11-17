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

import net.preibisch.mvrecon.fiji.spimdata.masks.BoxSet;

/**
 * A box set ({@link BoxSet}) as a mask on a pixel grid of the view: rendered when it is read, from box tests alone,
 * nothing is stored and nothing is read.
 *
 * <p>
 * The box set is defined on the pixels of the stored image at full resolution. A pixel of the grid of this mask (a
 * pyramid level, possibly halved on the fly) stands for a box of those pixels, its footprint, which the three
 * {@link Range1D} give per dimension, and it is <b>valid only if every pixel of its footprint is valid</b> in the
 * box set. Whole blocks are answered from the boxes ({@link BoxSet#validity}); a pixel whose footprint the border of
 * a box crosses is decided pixel by pixel of the stored image, so the result is exact, also where two additive boxes
 * touch and next to a subtractive box.
 * </p>
 */
final class BoxSetMask extends SubdividingMask
{
	private final BoxSet boxes;

	/** per dimension: a pixel of this grid to its pixels of the stored image at full resolution */
	private final Range1D[] toRaw;

	/**
	 * @param boxes - the box set, in the pixel coordinates of the stored image at full resolution
	 * @param toRaw - per dimension (x, y, z): the pixels of the stored image a pixel of this grid stands for
	 */
	BoxSetMask( final BoxSet boxes, final Range1D[] toRaw )
	{
		this.boxes = boxes;
		this.toRaw = toRaw.clone();
	}

	@Override
	public int numDimensions()
	{
		return 3;
	}

	@Override
	protected Validity validity( final long[] min, final int[] size, final long[] step )
	{
		final long[] rawMin = new long[ 3 ];
		final long[] rawMax = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			rawMin[ d ] = toRaw[ d ].lo( min[ d ] );
			rawMax[ d ] = toRaw[ d ].hi( min[ d ] + ( size[ d ] - 1 ) * ( step == null ? 1 : step[ d ] ) );
		}

		return boxes.validity( rawMin, rawMax );
	}

	@Override
	protected boolean readable( final long[] min, final int[] size, final long[] step )
	{
		// only single pixels are evaluated: larger parts are cut further
		return false;
	}

	@Override
	protected void readAtOnce( final long[] min, final int[] size, final long[] step, final byte[] target )
	{
		target[ 0 ] = isValid( min ) ? ( byte ) 1 : 0;
	}

	@Override
	public boolean isValid( final long[] position )
	{
		final long[] rawMin = new long[ 3 ];
		final long[] rawMax = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			rawMin[ d ] = toRaw[ d ].lo( position[ d ] );
			rawMax[ d ] = toRaw[ d ].hi( position[ d ] );
		}

		return allValid( rawMin, rawMax );
	}

	/** @return whether every pixel of a box of the stored image is valid */
	private boolean allValid( final long[] rawMin, final long[] rawMax )
	{
		final Validity validity = boxes.validity( rawMin, rawMax );

		if ( validity != Validity.MIXED )
			return validity == Validity.ALL_VALID;

		int longest = 0;

		for ( int d = 1; d < 3; ++d )
			if ( rawMax[ d ] - rawMin[ d ] > rawMax[ longest ] - rawMin[ longest ] )
				longest = d;

		if ( rawMax[ longest ] == rawMin[ longest ] )
			return boxes.isValid( rawMin[ 0 ], rawMin[ 1 ], rawMin[ 2 ] );

		final long middle = rawMin[ longest ] + ( rawMax[ longest ] - rawMin[ longest ] ) / 2;

		final long[] maxA = rawMax.clone();
		maxA[ longest ] = middle;

		if ( !allValid( rawMin, maxA ) )
			return false;

		final long[] minB = rawMin.clone();
		minB[ longest ] = middle + 1;

		return allValid( minB, rawMax );
	}
}
