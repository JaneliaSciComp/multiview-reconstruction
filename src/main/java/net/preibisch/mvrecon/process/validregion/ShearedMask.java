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

import java.util.Arrays;

import net.imglib2.FinalInterval;
import net.imglib2.Interval;

/**
 * A mask of the raw stack of a sheared (stage-scanned) view, re-indexed onto the canvas exactly as the image loader
 * re-indexes the image: canvas pixel (X, Y, Z) of a pyramid level holds raw pixel
 * {@code (X - offsetX( Z ), Y - offsetY( Z ), Z)} of that level, with the plane offset
 * {@code canvasOffset + integerShear * Z} ({@code ShearGeometry.Level.planeOffset}). Nothing is interpolated.
 *
 * <p>
 * The parent is the mask on the pixel grid of the raw level and has to be defined at every position (beyond the raw
 * level it continues its border pixels). So this mask says nothing about the padding of the canvas: there it has the
 * value of the closest raw pixel of the plane. Where the canvas holds data is the footprint, which is a separate
 * question ({@link ShearValidRegion}, or the valid raw box of the fusion).
 * </p>
 */
final class ShearedMask extends BinaryMask
{
	private final BinaryMask parent;

	/** the plane offset per sheared axis: offset + n * Z */
	private final long[] offset, n;

	/** the number of planes of the level */
	private final long planes;

	/**
	 * @param parent - the mask on the pixel grid of the raw level (three dimensions), defined everywhere
	 * @param canvasOffset - the offset of plane 0 in the canvas of the level (x, y)
	 * @param integerShear - the integer shear of the level (x, y) in pixels per plane
	 * @param planes - the number of planes of the level
	 */
	ShearedMask( final BinaryMask parent, final long[] canvasOffset, final long[] integerShear, final long planes )
	{
		this.parent = parent;
		this.offset = Arrays.copyOf( canvasOffset, 2 );
		this.n = Arrays.copyOf( integerShear, 2 );
		this.planes = planes;
	}

	/** @return the offset of plane z along x (d = 0) or y (d = 1); beyond the planes that of the first or last plane */
	private long planeOffset( final int d, final long z )
	{
		return offset[ d ] + n[ d ] * Math.min( Math.max( z, 0 ), planes - 1 );
	}

	@Override
	public int numDimensions()
	{
		return 3;
	}

	@Override
	public boolean isValid( final long[] position )
	{
		final long z = position[ 2 ];

		return parent.isValid( new long[] { position[ 0 ] - planeOffset( 0, z ), position[ 1 ] - planeOffset( 1, z ), z } );
	}

	@Override
	public Validity validity( final Interval block )
	{
		final long[] min = block.minAsLongArray();
		final long[] max = block.maxAsLongArray();

		// the plane offset is linear in z: its extremes are at the first and the last plane of the block
		for ( int d = 0; d < 2; ++d )
		{
			final long o0 = planeOffset( d, block.min( 2 ) );
			final long o1 = planeOffset( d, block.max( 2 ) );

			min[ d ] -= Math.max( o0, o1 );
			max[ d ] -= Math.min( o0, o1 );
		}

		// the raw pixels of all planes lie in that box: if it is entirely valid or invalid, so is the block
		return parent.validity( new FinalInterval( min, max ) );
	}

	@Override
	public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
	{
		final long sz = step == null ? 1 : step[ 2 ];
		final int planeSize = size[ 0 ] * size[ 1 ];

		final int[] rawSize = new int[] { size[ 0 ], size[ 1 ], 1 };
		final long[] rawStep = step == null ? null : new long[] { step[ 0 ], step[ 1 ], 1 };
		final long[] rawMin = new long[ 3 ];

		final byte[] plane = size[ 2 ] == 1 ? target : new byte[ planeSize ];

		for ( int iz = 0; iz < size[ 2 ]; ++iz )
		{
			final long z = min[ 2 ] + iz * sz;

			rawMin[ 0 ] = min[ 0 ] - planeOffset( 0, z );
			rawMin[ 1 ] = min[ 1 ] - planeOffset( 1, z );
			rawMin[ 2 ] = z;

			parent.read( rawMin, rawSize, rawStep, plane );

			if ( plane != target )
				System.arraycopy( plane, 0, target, iz * planeSize, planeSize );
		}
	}
}
