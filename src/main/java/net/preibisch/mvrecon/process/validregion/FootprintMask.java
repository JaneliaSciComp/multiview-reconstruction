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

import net.imglib2.FinalInterval;

/**
 * A mask on one pixel grid that is derived from a mask on another grid (the parent) with AND: every pixel of this
 * grid stands for a box of pixels of the parent, its footprint, and is <b>valid only if the parent is valid in the
 * whole footprint</b>. The footprint is given per dimension of the parent by a {@link Range1D} of the coordinate of
 * one dimension of this grid.
 *
 * <p>
 * This one rule is everything a stored mask needs to be looked up on any image of its view: a pyramid level (a pixel
 * stands for the mask voxels that cover the pixels of the stored image it averages; with a stored AND level of the
 * same factors that is one voxel), a level finer than the mask (the voxel that holds the pixel), an image that was
 * halved on the fly (the pixels of the level that were averaged), positions beyond the image (the border pixel), and
 * a 2D mask, which has no dimension along the axis it is constant along (the parent then has fewer dimensions than
 * this grid).
 * </p>
 */
final class FootprintMask extends SubdividingMask
{
	/** the largest block of the parent that is read at once, in pixels */
	private static final long MAX_AT_ONCE = 1 << 22;

	private final int n;
	private final BinaryMask parent;

	/** per dimension of the parent: the dimension of this grid whose coordinate decides, in ascending order */
	private final int[] axis;

	/** per dimension of the parent: the footprint of a coordinate of this grid */
	private final Range1D[] map;

	/**
	 * @param n - the number of dimensions of this grid
	 * @param parent - the mask this one is derived from; it is asked inside the footprints only
	 * @param axis - per dimension of the parent the dimension of this grid whose coordinate decides its footprint,
	 * 		in ascending order (a dimension of this grid that is not named has no influence)
	 * @param map - per dimension of the parent the footprint of a coordinate of this grid
	 */
	FootprintMask( final int n, final BinaryMask parent, final int[] axis, final Range1D[] map )
	{
		if ( axis.length != parent.numDimensions() || map.length != axis.length )
			throw new IllegalArgumentException( "A footprint is needed for each of the " + parent.numDimensions() + " dimensions of the parent." );

		for ( int j = 1; j < axis.length; ++j )
			if ( axis[ j ] <= axis[ j - 1 ] )
				throw new IllegalArgumentException( "The dimensions of a footprint must be in ascending order." );

		this.n = n;
		this.parent = parent;
		this.axis = axis.clone();
		this.map = map.clone();
	}

	@Override
	public int numDimensions()
	{
		return n;
	}

	private static long step( final long[] step, final int d )
	{
		return step == null ? 1 : step[ d ];
	}

	/** the block of the parent that holds the footprints of the pixels min + i * step */
	private void parentBlock( final long[] min, final int[] size, final long[] step, final long[] parentMin, final long[] parentMax )
	{
		for ( int j = 0; j < axis.length; ++j )
		{
			final int a = axis[ j ];

			parentMin[ j ] = map[ j ].lo( min[ a ] );
			parentMax[ j ] = map[ j ].hi( min[ a ] + ( size[ a ] - 1 ) * step( step, a ) );
		}
	}

	@Override
	protected Validity validity( final long[] min, final int[] size, final long[] step )
	{
		final long[] parentMin = new long[ axis.length ];
		final long[] parentMax = new long[ axis.length ];

		parentBlock( min, size, step, parentMin, parentMax );

		// all footprints lie in that block: if it is entirely valid or invalid, so is every pixel
		return parent.validity( new FinalInterval( parentMin, parentMax ) );
	}

	@Override
	protected boolean readable( final long[] min, final int[] size, final long[] step )
	{
		final long[] parentMin = new long[ axis.length ];
		final long[] parentMax = new long[ axis.length ];

		parentBlock( min, size, step, parentMin, parentMax );

		long total = 1;

		for ( int j = 0; j < axis.length; ++j )
		{
			total *= parentMax[ j ] - parentMin[ j ] + 1;

			if ( total > MAX_AT_ONCE )
				return false;
		}

		return true;
	}

	@Override
	public boolean isValid( final long[] position )
	{
		final long[] parentMin = new long[ axis.length ];
		final long[] parentMax = new long[ axis.length ];

		for ( int j = 0; j < axis.length; ++j )
		{
			parentMin[ j ] = map[ j ].lo( position[ axis[ j ] ] );
			parentMax[ j ] = map[ j ].hi( position[ axis[ j ] ] );
		}

		return parent.exactValidity( new FinalInterval( parentMin, parentMax ) ) == Validity.ALL_VALID;
	}

	@Override
	protected void readAtOnce( final long[] min, final int[] size, final long[] step, final byte[] target )
	{
		final int m = axis.length;

		// the footprint of every pixel per dimension of the parent, relative to the block of the parent that is read
		final long[] parentMin = new long[ m ];
		final int[] parentSize = new int[ m ];
		final int[][] lo = new int[ m ][];
		final int[][] hi = new int[ m ][];

		for ( int j = 0; j < m; ++j )
		{
			final int a = axis[ j ];
			final int count = size[ a ];
			final long s = step( step, a );

			final long first = map[ j ].lo( min[ a ] );
			final long last = map[ j ].hi( min[ a ] + ( count - 1 ) * s );

			parentMin[ j ] = first;
			parentSize[ j ] = ( int ) ( last - first + 1 );

			lo[ j ] = new int[ count ];
			hi[ j ] = new int[ count ];

			for ( int i = 0; i < count; ++i )
			{
				lo[ j ][ i ] = ( int ) ( map[ j ].lo( min[ a ] + i * s ) - first );
				hi[ j ][ i ] = ( int ) ( map[ j ].hi( min[ a ] + i * s ) - first );
			}
		}

		byte[] data = new byte[ numElements( parentSize ) ];
		parent.read( parentMin, parentSize, null, data );

		// AND over the footprints, one dimension after the other
		final int[] current = parentSize.clone();

		for ( int j = 0; j < m; ++j )
		{
			data = reduce( data, current, j, lo[ j ], hi[ j ] );
			current[ j ] = lo[ j ].length;
		}

		// the dimensions of this grid that the parent does not have: the same value along them
		if ( m == n )
		{
			System.arraycopy( data, 0, target, 0, numElements( size ) );
			return;
		}

		final int[] stride = new int[ n ];
		int s = 1;

		for ( int j = 0; j < m; ++j )
		{
			stride[ axis[ j ] ] = s;
			s *= current[ j ];
		}

		final int total = numElements( size );
		final int[] i = new int[ n ];

		int source = 0;

		for ( int index = 0; index < total; ++index )
		{
			target[ index ] = data[ source ];

			for ( int d = 0; d < n; ++d )
			{
				if ( ++i[ d ] < size[ d ] )
				{
					source += stride[ d ];
					break;
				}

				source -= ( size[ d ] - 1 ) * stride[ d ];
				i[ d ] = 0;
			}
		}
	}

	/**
	 * AND over ranges along one dimension of a block.
	 *
	 * @param data - 1 or 0 for the pixels of a block, in flat order
	 * @param size - the size of the block
	 * @param j - the dimension
	 * @param lo - per pixel of the result along that dimension: the first pixel of the block it stands for
	 * @param hi - the last one
	 * @return the block with {@code lo.length} pixels along the dimension: 1 where all pixels of the range are 1
	 */
	private static byte[] reduce( final byte[] data, final int[] size, final int j, final int[] lo, final int[] hi )
	{
		final int count = lo.length;
		final int length = size[ j ];

		boolean identity = count == length;
		boolean single = true;

		for ( int i = 0; i < count; ++i )
		{
			identity = identity && lo[ i ] == i && hi[ i ] == i;
			single &= lo[ i ] == hi[ i ];
		}

		if ( identity )
			return data;

		int stride = 1;

		for ( int k = 0; k < j; ++k )
			stride *= size[ k ];

		int outer = 1;

		for ( int k = j + 1; k < size.length; ++k )
			outer *= size[ k ];

		final byte[] out = new byte[ stride * count * outer ];

		if ( single )
		{
			for ( int o = 0; o < outer; ++o )
				for ( int i = 0; i < count; ++i )
					System.arraycopy( data, ( o * length + lo[ i ] ) * stride, out, ( o * count + i ) * stride, stride );

			return out;
		}

		// the number of invalid pixels before each pixel of a line
		final int[] zeros = new int[ length + 1 ];

		for ( int o = 0; o < outer; ++o )
			for ( int q = 0; q < stride; ++q )
			{
				final int from = o * length * stride + q;
				final int to = o * count * stride + q;

				for ( int t = 0; t < length; ++t )
					zeros[ t + 1 ] = zeros[ t ] + ( data[ from + t * stride ] == 0 ? 1 : 0 );

				for ( int i = 0; i < count; ++i )
					out[ to + i * stride ] = zeros[ hi[ i ] + 1 ] - zeros[ lo[ i ] ] == 0 ? ( byte ) 1 : 0;
			}

		return out;
	}
}
