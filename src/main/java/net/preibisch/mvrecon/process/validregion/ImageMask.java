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
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.blocks.PrimitiveBlocks;
import net.imglib2.type.numeric.integer.UnsignedByteType;

/**
 * A binary mask that is an 8-bit image, e.g. one level of a stored mask: a pixel is valid where the image is not 0
 * (a stored mask holds 255 for valid and 0 for invalid). It is defined on the interval of the image only; whoever
 * asks beyond it has to say what lies there ({@link FootprintMask} clamps).
 *
 * <p>
 * The answers for whole blocks ({@link #validity(Interval)}) come from a summary that is built while the mask is
 * used: the image is cut into cells, and of every cell that was asked about it is remembered whether all, none or
 * some of its pixels are valid. A cell is read once for that (from an image that is cached anyway); a block that
 * touches very many cells is not looked at and answered with {@link Validity#MIXED}.
 * </p>
 */
public final class ImageMask extends BinaryMask
{
	/** a block that touches more cells than this is answered with {@link Validity#MIXED} without looking */
	private static final int MAX_CELLS_PER_QUERY = 1 << 15;

	/** the summary has at most this many cells; a larger image gets larger cells */
	private static final long MAX_CELLS = 1 << 24;

	private static final byte UNKNOWN = 0, ALL_VALID = 1, ALL_INVALID = 2, MIXED = 3;

	private final RandomAccessibleInterval< UnsignedByteType > img;
	private final PrimitiveBlocks< UnsignedByteType > blocks;
	private final int n;
	private final long[] min, max;

	/** the size of a cell of the summary, the number of cells per dimension, and what is known about each cell */
	private final int cell;
	private final int[] cells;
	private final byte[] summary;

	/**
	 * @param img - the image of the mask (2 or 3 dimensions, any min): 0 = invalid, anything else = valid
	 */
	public ImageMask( final RandomAccessibleInterval< UnsignedByteType > img )
	{
		this.img = img;
		this.blocks = PrimitiveBlocks.of( img ).threadSafe();
		this.n = img.numDimensions();
		this.min = img.minAsLongArray();
		this.max = img.maxAsLongArray();

		int c = 32;

		while ( numCells( c ) > MAX_CELLS )
			c *= 2;

		this.cell = c;
		this.cells = new int[ n ];

		for ( int d = 0; d < n; ++d )
			cells[ d ] = ( int ) ( ( img.dimension( d ) + cell - 1 ) / cell );

		this.summary = new byte[ ( int ) numCells( c ) ];
	}

	private long numCells( final int c )
	{
		long total = 1;

		for ( int d = 0; d < n; ++d )
			total *= ( img.dimension( d ) + c - 1 ) / c;

		return total;
	}

	/** @return the interval of the image; the mask is defined there only */
	public Interval interval()
	{
		return new FinalInterval( min, max );
	}

	@Override
	public int numDimensions()
	{
		return n;
	}

	@Override
	public boolean isValid( final long[] position )
	{
		final RandomAccess< UnsignedByteType > ra = img.randomAccess();
		ra.setPosition( position );

		return ra.get().get() != 0;
	}

	@Override
	public Validity validity( final Interval block )
	{
		final int[] first = new int[ n ];
		final int[] last = new int[ n ];

		long count = 1;

		for ( int d = 0; d < n; ++d )
		{
			first[ d ] = ( int ) ( ( block.min( d ) - min[ d ] ) / cell );
			last[ d ] = ( int ) ( ( block.max( d ) - min[ d ] ) / cell );
			count *= last[ d ] - first[ d ] + 1;
		}

		if ( count > MAX_CELLS_PER_QUERY )
			return Validity.MIXED;

		final int[] c = first.clone();

		boolean all = true, any = false;

		while ( true )
		{
			final byte state = cell( c );

			if ( state == MIXED )
				return Validity.MIXED;

			if ( state == ALL_VALID )
				any = true;
			else
				all = false;

			if ( any && !all )
				return Validity.MIXED;

			int d = 0;

			for ( ; d < n; ++d )
			{
				if ( ++c[ d ] <= last[ d ] )
					break;

				c[ d ] = first[ d ];
			}

			if ( d == n )
				break;
		}

		return all ? Validity.ALL_VALID : Validity.ALL_INVALID;
	}

	/** @return what is known about a cell of the summary; it is read if nothing is known yet */
	private byte cell( final int[] c )
	{
		int index = 0;

		for ( int d = n - 1; d >= 0; --d )
			index = index * cells[ d ] + c[ d ];

		byte state = summary[ index ];

		if ( state != UNKNOWN )
			return state;

		final long[] cellMin = new long[ n ];
		final int[] size = new int[ n ];

		for ( int d = 0; d < n; ++d )
		{
			cellMin[ d ] = min[ d ] + ( long ) c[ d ] * cell;
			size[ d ] = ( int ) ( Math.min( cellMin[ d ] + cell - 1, max[ d ] ) - cellMin[ d ] + 1 );
		}

		final byte[] data = new byte[ numElements( size ) ];
		blocks.copy( cellMin, data, size );

		boolean all = true, any = false;

		for ( final byte b : data )
		{
			if ( b != 0 )
				any = true;
			else
				all = false;

			if ( any && !all )
				break;
		}

		state = all ? ALL_VALID : any ? MIXED : ALL_INVALID;

		// two threads may get here for one cell, they write the same value
		summary[ index ] = state;

		return state;
	}

	@Override
	public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
	{
		boolean dense = true;

		if ( step != null )
			for ( final long s : step )
				dense &= s == 1;

		final int total = numElements( size );

		if ( dense )
		{
			blocks.copy( min, target, size );

			// the image holds 255 for valid
			for ( int i = 0; i < total; ++i )
				if ( target[ i ] != 0 )
					target[ i ] = 1;

			return;
		}

		final RandomAccess< UnsignedByteType > ra = img.randomAccess();
		final int[] i = new int[ n ];

		ra.setPosition( min );

		for ( int index = 0; index < total; ++index )
		{
			target[ index ] = ra.get().get() != 0 ? ( byte ) 1 : 0;

			for ( int d = 0; d < n; ++d )
			{
				if ( ++i[ d ] < size[ d ] )
				{
					ra.move( step[ d ], d );
					break;
				}

				i[ d ] = 0;
				ra.setPosition( min[ d ], d );
			}
		}
	}

	@Override
	public String toString()
	{
		return "image mask " + Arrays.toString( min ) + " - " + Arrays.toString( max );
	}
}
