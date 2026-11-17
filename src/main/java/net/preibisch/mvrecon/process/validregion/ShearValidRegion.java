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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;

/**
 * The valid region of a sheared view for the detection: the footprint of the raw stack in the canvas of a pyramid
 * level, on the image as it was opened (the canvas of that level, possibly halved on the fly). Everything is computed
 * from the geometry of the level, exactly and without reading an image.
 *
 * <p>
 * Canvas pixel (X, Y, Z) of the level holds raw pixel (X - offsetX( Z ), Y - offsetY( Z ), Z), with the plane offset
 * {@code canvasOffset + n * Z} of {@link ShearGeometry.Level#planeOffset(int, long)}, and is padding where that lies
 * outside the raw level: in plane Z the data is the rectangle {@code [offsetX( Z ), offsetX( Z ) + W - 1] x
 * [offsetY( Z ), offsetY( Z ) + H - 1]}, which moves by the integer shear from plane to plane (a staircase).
 * </p>
 *
 * <p>
 * Pixel p of an image that was halved k times along a dimension is the average of the pixels
 * {@code [max( 2^k p - (2^k - 1), 0 ), 2^k p + (2^k - 1)]} of the level (the centred 3-tap kernel applied k times,
 * the pixel before the first one being the first one). It is valid iff that whole box of level pixels is data. As the
 * plane offset is linear in Z, the data of an opened plane is again a rectangle, which {@link #plane(long, long[])}
 * gives; the three answers of {@link #validityInside(long[], long[])} are exact.
 * </p>
 */
final class ShearValidRegion extends ValidRegion
{
	/** the first pixel of the opened image */
	private final long[] imageMin;

	/** the size of the opened image */
	private final long[] imageSize;

	/** 2^halvings per dimension */
	private final long[] factor;

	/** the size of the raw level (W, H, D) */
	private final long[] rawSize;

	/** the plane offset of the level per sheared axis: offset + n * Z */
	private final long[] offset, n;

	/**
	 * @param level - the geometry of the pyramid level that was read
	 * @param halvings - how often each dimension was halved on the fly after the level was read
	 * @param image - the interval of the opened image
	 */
	ShearValidRegion( final ShearGeometry.Level level, final int[] halvings, final Interval image )
	{
		super( image );

		if ( image.numDimensions() != 3 )
			throw new IllegalArgumentException( "The image of a sheared view has three dimensions." );

		this.imageMin = image.minAsLongArray();
		this.imageSize = image.dimensionsAsLongArray();
		this.factor = new long[] { 1L << halvings[ 0 ], 1L << halvings[ 1 ], 1L << halvings[ 2 ] };
		this.rawSize = level.rawSize();
		this.offset = level.canvasOffset();
		this.n = level.integerShear();
	}

	/** @return the first level pixel that was averaged into pixel p (relative to the first pixel of the image) of dimension d */
	private long first( final int d, final long p )
	{
		return Math.max( factor[ d ] * p - ( factor[ d ] - 1 ), 0 );
	}

	/** @return the last level pixel that was averaged into pixel p of dimension d */
	private long last( final int d, final long p )
	{
		return factor[ d ] * p + ( factor[ d ] - 1 );
	}

	/**
	 * The valid pixels of one plane of the opened image, a rectangle.
	 *
	 * @param pz - the plane, relative to the first plane of the image
	 * @param rectangle - is set to { first x, last x, first y, last y } of the valid pixels of the plane, relative to
	 * 		the first pixel of the image
	 * @return whether the plane has valid pixels
	 */
	private boolean plane( final long pz, final long[] rectangle )
	{
		// the level planes that were averaged into the plane; the plane offset is linear, so its extremes are at the ends
		final long z0 = first( 2, pz );
		final long z1 = last( 2, pz );

		for ( int d = 0; d < 2; ++d )
		{
			final long o0 = offset[ d ] + n[ d ] * z0;
			final long o1 = offset[ d ] + n[ d ] * z1;

			// the level pixels that are data in all of these planes
			final long dataMin = Math.max( o0, o1 );
			final long dataMax = Math.min( o0, o1 ) + rawSize[ d ] - 1;

			// first( p ) >= dataMin and last( p ) <= dataMax
			final long f = factor[ d ];
			final long min = dataMin <= 0 ? 0 : Math.floorDiv( dataMin + f - 1 + f - 1, f );
			final long max = Math.min( Math.floorDiv( dataMax - ( f - 1 ), f ), imageSize[ d ] - 1 );

			if ( max < min )
				return false;

			rectangle[ 2 * d ] = min;
			rectangle[ 2 * d + 1 ] = max;
		}

		return true;
	}

	@Override
	protected boolean isValidInside( final long[] position )
	{
		final long[] rectangle = new long[ 4 ];

		if ( !plane( position[ 2 ] - imageMin[ 2 ], rectangle ) )
			return false;

		final long x = position[ 0 ] - imageMin[ 0 ];
		final long y = position[ 1 ] - imageMin[ 1 ];

		return x >= rectangle[ 0 ] && x <= rectangle[ 1 ] && y >= rectangle[ 2 ] && y <= rectangle[ 3 ];
	}

	@Override
	protected Validity validityInside( final long[] min, final long[] max )
	{
		final long[] rectangle = new long[ 4 ];

		final long x0 = min[ 0 ] - imageMin[ 0 ], x1 = max[ 0 ] - imageMin[ 0 ];
		final long y0 = min[ 1 ] - imageMin[ 1 ], y1 = max[ 1 ] - imageMin[ 1 ];

		boolean all = true;
		boolean any = false;

		for ( long pz = min[ 2 ] - imageMin[ 2 ]; pz <= max[ 2 ] - imageMin[ 2 ]; ++pz )
		{
			if ( !plane( pz, rectangle ) )
			{
				all = false;
			}
			else
			{
				// the block holds valid pixels of this plane, and only valid ones
				any |= x0 <= rectangle[ 1 ] && x1 >= rectangle[ 0 ] && y0 <= rectangle[ 3 ] && y1 >= rectangle[ 2 ];
				all &= x0 >= rectangle[ 0 ] && x1 <= rectangle[ 1 ] && y0 >= rectangle[ 2 ] && y1 <= rectangle[ 3 ];
			}

			if ( any && !all )
				return Validity.MIXED;
		}

		return all ? Validity.ALL_VALID : Validity.ALL_INVALID;
	}

	@Override
	protected void readInside( final long[] min, final int[] size, final long[] step, final byte[] target )
	{
		final long sx = step == null ? 1 : step[ 0 ];
		final long sy = step == null ? 1 : step[ 1 ];
		final long sz = step == null ? 1 : step[ 2 ];

		final long[] rectangle = new long[ 4 ];
		final int total = numElements( size );

		Arrays.fill( target, 0, total, ( byte ) 0 );

		for ( int iz = 0; iz < size[ 2 ]; ++iz )
		{
			if ( !plane( min[ 2 ] + iz * sz - imageMin[ 2 ], rectangle ) )
				continue;

			// the pixels min + i * step that lie in the rectangle of the plane
			final int[] ix = indices( min[ 0 ] - imageMin[ 0 ], sx, size[ 0 ], rectangle[ 0 ], rectangle[ 1 ] );
			final int[] iy = indices( min[ 1 ] - imageMin[ 1 ], sy, size[ 1 ], rectangle[ 2 ], rectangle[ 3 ] );

			if ( ix == null || iy == null )
				continue;

			for ( int y = iy[ 0 ]; y <= iy[ 1 ]; ++y )
			{
				final int row = ( iz * size[ 1 ] + y ) * size[ 0 ];

				Arrays.fill( target, row + ix[ 0 ], row + ix[ 1 ] + 1, ( byte ) 1 );
			}
		}
	}

	/**
	 * @return { first, last } index i of the pixels {@code min + i * step}, {@code i = 0 .. size - 1}, that lie in
	 * 		[from, to]; null if none does
	 */
	private static int[] indices( final long min, final long step, final int size, final long from, final long to )
	{
		final long first = Math.max( 0, -Math.floorDiv( min - from, step ) );
		final long last = Math.min( size - 1, Math.floorDiv( to - min, step ) );

		return last < first ? null : new int[] { ( int ) first, ( int ) last };
	}

	/**
	 * @return slabs of at most {@code maxPlanes} planes of the opened image, each with the bounding box of the valid
	 * 		pixels of its planes
	 */
	@Override
	public List< Interval > cover( final int maxPlanes )
	{
		final List< Interval > boxes = new ArrayList<>();
		final long[] rectangle = new long[ 4 ];
		final long planes = Math.max( 1, maxPlanes );

		for ( long start = 0; start < imageSize[ 2 ]; start += planes )
		{
			final long end = Math.min( start + planes, imageSize[ 2 ] ) - 1;

			long x0 = Long.MAX_VALUE, x1 = Long.MIN_VALUE, y0 = Long.MAX_VALUE, y1 = Long.MIN_VALUE, z0 = Long.MAX_VALUE, z1 = Long.MIN_VALUE;

			for ( long pz = start; pz <= end; ++pz )
			{
				if ( !plane( pz, rectangle ) )
					continue;

				x0 = Math.min( x0, rectangle[ 0 ] );
				x1 = Math.max( x1, rectangle[ 1 ] );
				y0 = Math.min( y0, rectangle[ 2 ] );
				y1 = Math.max( y1, rectangle[ 3 ] );
				z0 = Math.min( z0, pz );
				z1 = Math.max( z1, pz );
			}

			if ( z1 >= z0 )
				boxes.add( new FinalInterval(
						new long[] { imageMin[ 0 ] + x0, imageMin[ 1 ] + y0, imageMin[ 2 ] + z0 },
						new long[] { imageMin[ 0 ] + x1, imageMin[ 1 ] + y1, imageMin[ 2 ] + z1 } ) );
		}

		return boxes;
	}
}
