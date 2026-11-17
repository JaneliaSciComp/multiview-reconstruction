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

import net.imglib2.Interval;

/**
 * A mask that knows a lot about whole blocks and reads its pixels by cutting a block in halves until a part is
 * entirely valid, entirely invalid, or small enough to be evaluated at once. Large uniform parts therefore cost one
 * question each, and only what the border of the mask crosses is looked at pixel by pixel. The pixels of a block
 * may be {@code step} apart (the mask of a subsampled image); nothing is evaluated in between.
 */
abstract class SubdividingMask extends BinaryMask
{
	/**
	 * @param min - the first pixel
	 * @param size - the number of pixels per dimension
	 * @param step - the distance between two pixels per dimension, null = 1
	 * @return whether all, none or possibly some of the pixels {@code min + i * step}, {@code i = 0 .. size - 1} are
	 * 		valid; the first two answers are never wrong
	 */
	protected abstract Validity validity( long[] min, int[] size, long[] step );

	/**
	 * @return whether the pixels {@code min + i * step}, {@code i = 0 .. size - 1} can be evaluated at once
	 * 		({@link #readAtOnce}); a single pixel always is, whatever this returns
	 */
	protected abstract boolean readable( long[] min, int[] size, long[] step );

	/**
	 * Evaluates the pixels {@code min + i * step}, {@code i = 0 .. size - 1}: called for a single pixel, and for more
	 * pixels if they are {@link #readable}.
	 *
	 * @param target - is filled with 1 (valid) or 0 (invalid) in flat order, from index 0
	 */
	protected abstract void readAtOnce( long[] min, int[] size, long[] step, byte[] target );

	@Override
	public Validity validity( final Interval block )
	{
		return validity( block.minAsLongArray(), size( block ), null );
	}

	@Override
	public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
	{
		for ( final int s : size )
			if ( s < 1 )
				return;

		fill( min, size, step, target, size, new int[ size.length ] );
	}

	/**
	 * @param min - the first pixel of a part of the block that is read
	 * @param size - the number of pixels of the part
	 * @param step - the distance between two pixels
	 * @param target - the pixels of the whole block
	 * @param fullSize - the size of the whole block
	 * @param offset - where the part starts in the whole block
	 */
	private void fill( final long[] min, final int[] size, final long[] step, final byte[] target, final int[] fullSize, final int[] offset )
	{
		final Validity validity = validity( min, size, step );

		if ( validity != Validity.MIXED )
		{
			set( target, fullSize, offset, size, validity == Validity.ALL_VALID ? ( byte ) 1 : 0 );
			return;
		}

		final int n = size.length;

		// the dimension with the most pixels
		int longest = 0;

		for ( int d = 1; d < n; ++d )
			if ( size[ d ] > size[ longest ] )
				longest = d;

		if ( size[ longest ] == 1 || readable( min, size, step ) )
		{
			if ( Arrays.equals( size, fullSize ) )
			{
				readAtOnce( min, size, step, target );
			}
			else
			{
				final byte[] part = new byte[ numElements( size ) ];
				readAtOnce( min, size, step, part );
				paste( part, size, target, fullSize, offset );
			}

			return;
		}

		final int half = size[ longest ] / 2;

		final int[] sizeA = size.clone();
		sizeA[ longest ] = half;

		fill( min, sizeA, step, target, fullSize, offset );

		final int[] sizeB = size.clone();
		sizeB[ longest ] = size[ longest ] - half;

		final long[] minB = min.clone();
		minB[ longest ] += half * ( step == null ? 1 : step[ longest ] );

		final int[] offsetB = offset.clone();
		offsetB[ longest ] += half;

		fill( minB, sizeB, step, target, fullSize, offsetB );
	}

	/** sets a part of a block to one value */
	static void set( final byte[] target, final int[] fullSize, final int[] offset, final int[] size, final byte value )
	{
		final int n = size.length;
		final int rows = numElements( size ) / size[ 0 ];
		final int[] i = new int[ n ];

		for ( int row = 0; row < rows; ++row )
		{
			final int index = index( fullSize, offset, i );

			Arrays.fill( target, index, index + size[ 0 ], value );

			for ( int d = 1; d < n; ++d )
			{
				if ( ++i[ d ] < size[ d ] )
					break;

				i[ d ] = 0;
			}
		}
	}

	/** copies a part into a block */
	static void paste( final byte[] part, final int[] size, final byte[] target, final int[] fullSize, final int[] offset )
	{
		final int n = size.length;
		final int rows = numElements( size ) / size[ 0 ];
		final int[] i = new int[ n ];

		for ( int row = 0; row < rows; ++row )
		{
			System.arraycopy( part, row * size[ 0 ], target, index( fullSize, offset, i ), size[ 0 ] );

			for ( int d = 1; d < n; ++d )
			{
				if ( ++i[ d ] < size[ d ] )
					break;

				i[ d ] = 0;
			}
		}
	}

	/** @return the flat index of the pixel offset + i (i[ 0 ] is not used: the first pixel of the row) of a block */
	private static int index( final int[] fullSize, final int[] offset, final int[] i )
	{
		int index = 0;

		for ( int d = fullSize.length - 1; d >= 1; --d )
			index = ( index + offset[ d ] + i[ d ] ) * fullSize[ d - 1 ];

		return index + offset[ 0 ];
	}
}
