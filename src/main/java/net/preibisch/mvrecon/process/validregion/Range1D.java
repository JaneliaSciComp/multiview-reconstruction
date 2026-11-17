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

/**
 * Along one dimension: which pixels {@code [lo( p ), hi( p )]} of a finer (or another) grid pixel p of a grid stands
 * for, its footprint. Both ends never decrease with p, and the footprints of neighbouring pixels touch or overlap, so
 * that the footprint of a range of pixels is the range from the lo of its first to the hi of its last pixel.
 *
 * <p>
 * The mappings between the grids of a view are of this kind and are chained with {@link #then(Range1D)}: a pixel of
 * an image that was halved on the fly to the pixels of the pyramid level that were averaged into it
 * ({@link #halved}), a pixel of a pyramid level to the pixels of the stored image ({@link #blocks}), a pixel of the
 * stored image to the voxel of a coarser mask that holds it ({@link #voxel}), a position beyond an image to the
 * border pixel that is read for it ({@link #clamp}).
 * </p>
 */
interface Range1D
{
	/** @return the first pixel of the footprint of pixel p */
	long lo( long p );

	/** @return the last pixel of the footprint of pixel p */
	long hi( long p );

	/**
	 * @param next - a mapping of the pixels this one maps to
	 * @return the footprint of a pixel in the grid that {@code next} maps to
	 */
	default Range1D then( final Range1D next )
	{
		final Range1D first = this;

		return new Range1D()
		{
			@Override
			public long lo( final long p ) { return next.lo( first.lo( p ) ); }

			@Override
			public long hi( final long p ) { return next.hi( first.hi( p ) ); }
		};
	}

	/**
	 * @param offset - a shift
	 * @return pixel p is pixel p + offset
	 */
	static Range1D shift( final long offset )
	{
		return new Range1D()
		{
			@Override
			public long lo( final long p ) { return p + offset; }

			@Override
			public long hi( final long p ) { return p + offset; }
		};
	}

	/**
	 * Border extension.
	 *
	 * @param min - the first pixel of a domain
	 * @param max - its last pixel
	 * @return pixel p is itself inside the domain and the closest pixel of the domain beyond it
	 */
	static Range1D clamp( final long min, final long max )
	{
		return new Range1D()
		{
			@Override
			public long lo( final long p ) { return p < min ? min : p > max ? max : p; }

			@Override
			public long hi( final long p ) { return p < min ? min : p > max ? max : p; }
		};
	}

	/**
	 * The pixels that were averaged into a pixel of an image that was halved on the fly: every halving is the
	 * centred 3-tap kernel of {@code LazyDownsample2x} (pixel p from the pixels 2p - 1, 2p, 2p + 1; the pixel before
	 * the first one is the first one).
	 *
	 * @param halvings - how often the dimension was halved
	 * @param size - the number of pixels of the dimension before it was halved
	 * @return pixel p (0 or larger) of the halved image to the pixels {@code [max( 2^k p - (2^k - 1), 0 ),
	 * 		min( 2^k p + (2^k - 1), size - 1 )]}
	 */
	static Range1D halved( final int halvings, final long size )
	{
		final long factor = 1L << halvings;

		return new Range1D()
		{
			@Override
			public long lo( final long p ) { return Math.min( Math.max( factor * p - ( factor - 1 ), 0 ), size - 1 ); }

			@Override
			public long hi( final long p ) { return Math.min( factor * p + ( factor - 1 ), size - 1 ); }
		};
	}

	/**
	 * The pixels that were averaged into a pixel of a pyramid level.
	 *
	 * @param factor - the downsampling factor of the level along the dimension
	 * @param size - the number of pixels of the full-resolution image along the dimension
	 * @return pixel q (0 or larger) of the level to the pixels {@code [factor * q, factor * q + factor - 1]} of the
	 * 		full-resolution image, not beyond its last pixel
	 */
	static Range1D blocks( final long factor, final long size )
	{
		return new Range1D()
		{
			@Override
			public long lo( final long q ) { return Math.min( factor * q, size - 1 ); }

			@Override
			public long hi( final long q ) { return Math.min( factor * q + factor - 1, size - 1 ); }
		};
	}

	/**
	 * The voxel of a coarser grid that holds a pixel.
	 *
	 * @param factor - the downsampling factor of the coarser grid along the dimension
	 * @param size - the number of voxels of the coarser grid along the dimension
	 * @return pixel r (0 or larger) to voxel {@code r / factor}; a pixel beyond the last voxel to the last voxel
	 */
	static Range1D voxel( final long factor, final long size )
	{
		return new Range1D()
		{
			@Override
			public long lo( final long r ) { return Math.min( Math.max( Math.floorDiv( r, factor ), 0 ), size - 1 ); }

			@Override
			public long hi( final long r ) { return Math.min( Math.max( Math.floorDiv( r, factor ), 0 ), size - 1 ); }
		};
	}
}
