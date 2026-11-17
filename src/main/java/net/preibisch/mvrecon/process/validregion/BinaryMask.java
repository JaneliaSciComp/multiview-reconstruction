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
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.Localizable;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessible;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.blocks.PrimitiveBlocks;
import net.imglib2.cache.img.CachedCellImg;
import net.imglib2.cache.img.CellLoader;
import net.imglib2.img.basictypeaccess.AccessFlags;
import net.imglib2.position.FunctionRandomAccessible;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.util.Intervals;
import util.Lazy;

/**
 * A binary mask on an unbounded pixel grid (any number of dimensions) that can be asked about whole blocks: a pixel is
 * valid or it is not, {@link #validity(Interval)} answers for a block without reading it where the mask knows, and
 * {@link #read(long[], int[], long[], byte[])} gives the pixels of a block at once. It is what block-based code needs
 * of a mask: the detections compute a block that is entirely valid as if there were no mask, skip a block that is
 * entirely invalid, and read the mask only for the blocks its border crosses.
 *
 * <p>
 * Masks are derived from each other without being computed: {@link #subsampled(long)} (the mask of a subsampled
 * image), {@link #mirrored(Interval)} (continued beyond a domain as a mirror-extended image is),
 * {@link #eroded(int[])} (valid where everything within a reach is valid: the pixels whose filter support is valid),
 * {@link #cached(Interval, int[])} (computed once per cell). {@link #of(RandomAccessible)} wraps any image (valid
 * where it is &gt; 0), {@link #asRandomAccessible()} gives the mask as an image again (255 valid, 0 invalid). The
 * valid region of a view, {@link ValidRegion}, is such a mask.
 * </p>
 *
 * <p>
 * Implementations are thread-safe. In the byte arrays of this class a valid pixel is 1 and an invalid one 0, in flat
 * order (the first dimension runs fastest).
 * </p>
 */
public abstract class BinaryMask implements BlockValidity
{
	/** the value of a valid pixel of a mask image (8 bit unsigned) */
	public static final int VALID = 255;

	/** the value of an invalid pixel of a mask image */
	public static final int INVALID = 0;

	/** @return the number of dimensions of the pixel grid */
	public abstract int numDimensions();

	/**
	 * @param position - a pixel
	 * @return whether the pixel is valid
	 */
	public abstract boolean isValid( long[] position );

	/**
	 * Reads the pixels {@code min + i * step}, {@code i = 0 .. size - 1} in every dimension.
	 *
	 * @param min - the first pixel
	 * @param size - the number of pixels per dimension
	 * @param step - the distance between two pixels per dimension, null = 1 (a block)
	 * @param target - is filled with 1 (valid) or 0 (invalid) in flat order, at least as long as the number of pixels
	 */
	public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
	{
		final int n = numDimensions();
		final int total = numElements( size );
		final long[] position = min.clone();
		final int[] i = new int[ n ];

		for ( int index = 0; index < total; ++index )
		{
			target[ index ] = isValid( position ) ? ( byte ) 1 : 0;

			for ( int d = 0; d < n; ++d )
			{
				if ( ++i[ d ] < size[ d ] )
				{
					position[ d ] += step == null ? 1 : step[ d ];
					break;
				}

				i[ d ] = 0;
				position[ d ] = min[ d ];
			}
		}
	}

	/**
	 * @param block - a block of pixels
	 * @param target - is filled with 1 (valid) or 0 (invalid) for every pixel of the block, in flat order
	 */
	public final void read( final Interval block, final byte[] target )
	{
		read( block.minAsLongArray(), size( block ), null, target );
	}

	/**
	 * @param block - a block of pixels
	 * @return 1 (valid) or 0 (invalid) for every pixel of the block, in flat order
	 */
	public final byte[] read( final Interval block )
	{
		final int[] size = size( block );
		final byte[] target = new byte[ numElements( size ) ];

		read( block.minAsLongArray(), size, null, target );

		return target;
	}

	/**
	 * The exact answer for a block: {@link #validity(Interval)}, and if that is {@link Validity#MIXED} the pixels of
	 * the block are read. For small blocks.
	 *
	 * @param block - a block of pixels
	 * @return {@link Validity#MIXED} only if the block has valid and invalid pixels
	 */
	public Validity exactValidity( final Interval block )
	{
		final Validity validity = validity( block );

		if ( validity != Validity.MIXED )
			return validity;

		return validity( read( block ) );
	}

	/**
	 * @param position - a pixel
	 * @param radius - a distance in pixels
	 * @return whether the pixel and all pixels within the radius in every dimension (a box) are valid
	 */
	public boolean isValidAround( final long[] position, final int radius )
	{
		final long[] min = new long[ position.length ];
		final long[] max = new long[ position.length ];

		for ( int d = 0; d < position.length; ++d )
		{
			min[ d ] = position[ d ] - radius;
			max[ d ] = position[ d ] + radius;
		}

		return exactValidity( new FinalInterval( min, max ) ) == Validity.ALL_VALID;
	}

	/**
	 * @return the mask as an image on the whole pixel grid, {@value #VALID} where it is valid and {@value #INVALID}
	 * 		where it is not; the image implements {@link BlockValidity}, and {@link #of(RandomAccessible)} returns this
	 * 		mask for it
	 */
	public RandomAccessible< UnsignedByteType > asRandomAccessible()
	{
		return new Accessible( this );
	}

	/**
	 * A mask from an image: a pixel is valid where the image is &gt; 0. The fast answers for blocks are those of the
	 * image if it implements {@link BlockValidity}, otherwise every block is {@link Validity#MIXED} (and is read).
	 *
	 * @param mask - an image that is defined wherever the mask is asked
	 * @return the mask; the mask itself if the image is the {@link #asRandomAccessible()} of one
	 */
	public static BinaryMask of( final RandomAccessible< ? extends RealType< ? > > mask )
	{
		if ( mask instanceof Accessible )
			return ( ( Accessible ) mask ).mask;

		return new OfRandomAccessible( mask );
	}

	/**
	 * The mask of an image that is this mask's image subsampled: pixel p of the result is pixel {@code factor * p} of
	 * this mask (no AND over the pixels in between).
	 *
	 * @param factor - the subsampling factor, the same in every dimension
	 * @return the subsampled mask (this mask for a factor of 1)
	 */
	public BinaryMask subsampled( final long factor )
	{
		if ( factor < 1 )
			throw new IllegalArgumentException( "The subsampling factor must be at least 1, but is " + factor + "." );

		return factor == 1 ? this : new Subsampled( this, factor );
	}

	/**
	 * The mask of an image that lives on a domain and is mirror-extended beyond it (the border pixel is not repeated,
	 * {@code Views.extendMirrorSingle}): inside the domain this mask, beyond it the mirrored pixel of the domain.
	 *
	 * @param domain - the domain of the image
	 * @return the mirrored mask
	 */
	public BinaryMask mirrored( final Interval domain )
	{
		return new Mirrored( this, domain );
	}

	/**
	 * The pixels around which this mask is valid everywhere: a pixel of the result is valid if this mask is valid at
	 * the pixel and at all pixels within the reach in every dimension (a box). For a filter with that reach these are
	 * the pixels whose result does not depend on any invalid pixel.
	 *
	 * @param reach - the reach per dimension in pixels, 0 or larger
	 * @return the eroded mask (this mask if the reach is 0 everywhere)
	 */
	public BinaryMask eroded( final int[] reach )
	{
		boolean none = true;

		for ( final int r : reach )
		{
			if ( r < 0 )
				throw new IllegalArgumentException( "The reach must not be negative, but is " + Arrays.toString( reach ) + "." );

			none &= r == 0;
		}

		return none ? this : new Eroded( this, reach );
	}

	/**
	 * This mask with its pixels inside a domain computed once, in cells (lazily, kept in memory while there is
	 * memory): for a mask that is costly to evaluate. A cell that this mask answers for as a whole is not read.
	 * Outside the domain the result is this mask, uncached.
	 *
	 * @param domain - the domain to cache
	 * @param cellSize - the size of the cells
	 * @return the cached mask
	 */
	public BinaryMask cached( final Interval domain, final int[] cellSize )
	{
		return new Cached( this, domain, cellSize );
	}

	/**
	 * Erodes a block of a mask: a pixel of the result is 1 if all pixels of the source within the reach in every
	 * dimension are 1.
	 *
	 * @param source - 1 or 0 for every pixel of a block, in flat order
	 * @param size - the size of that block
	 * @param reach - the reach per dimension
	 * @param target - is filled with the result for the block without a border of the reach on every side
	 * 		({@code size - 2 * reach} pixels per dimension), in flat order
	 */
	public static void erode( final byte[] source, final int[] size, final int[] reach, final byte[] target )
	{
		final int n = size.length;
		final int total = numElements( size );
		final int[] inner = new int[ n ];

		for ( int d = 0; d < n; ++d )
		{
			inner[ d ] = size[ d ] - 2 * reach[ d ];

			if ( inner[ d ] < 1 )
				throw new IllegalArgumentException( "A block of " + Arrays.toString( size ) + " pixels is too small for a reach of " + Arrays.toString( reach ) + "." );
		}

		// dimension by dimension on a copy; what a pass leaves in the border of its dimension is not part of the result
		final byte[] data = Arrays.copyOf( source, total );

		int stride = 1;

		for ( int d = 0; d < n; ++d )
		{
			final int r = reach[ d ];
			final int length = size[ d ];

			if ( r > 0 )
			{
				final int[] zeros = new int[ length + 1 ];
				final int blockLength = stride * length;

				for ( int start = 0; start < total; start += blockLength )
					for ( int offset = 0; offset < stride; ++offset )
					{
						final int first = start + offset;

						// the number of invalid pixels before each pixel of the line
						for ( int i = 0; i < length; ++i )
							zeros[ i + 1 ] = zeros[ i ] + ( data[ first + i * stride ] == 0 ? 1 : 0 );

						for ( int i = r; i < length - r; ++i )
							data[ first + i * stride ] = zeros[ i + r + 1 ] - zeros[ i - r ] == 0 ? ( byte ) 1 : 0;
					}
			}

			stride *= length;
		}

		crop( data, size, reach, inner, target );
	}

	/**
	 * @param source - a block in flat order
	 * @param size - its size
	 * @param offset - the first pixel of the part to copy
	 * @param targetSize - the size of the part to copy
	 * @param target - is filled with that part in flat order
	 */
	static void crop( final byte[] source, final int[] size, final int[] offset, final int[] targetSize, final byte[] target )
	{
		final int n = size.length;
		final int rows = numElements( targetSize ) / targetSize[ 0 ];
		final int[] i = new int[ n ];

		for ( int row = 0; row < rows; ++row )
		{
			int index = 0;
			int stride = 1;

			for ( int d = 0; d < n; ++d )
			{
				index += ( i[ d ] + offset[ d ] ) * stride;
				stride *= size[ d ];
			}

			System.arraycopy( source, index, target, row * targetSize[ 0 ], targetSize[ 0 ] );

			for ( int d = 1; d < n; ++d )
			{
				if ( ++i[ d ] < targetSize[ d ] )
					break;

				i[ d ] = 0;
			}
		}
	}

	/**
	 * @param data - 1 or 0 for the pixels of a block
	 * @return whether all, none or some of them are valid
	 */
	public static Validity validity( final byte[] data )
	{
		boolean any = false, all = true;

		for ( final byte b : data )
		{
			if ( b != 0 )
				any = true;
			else
				all = false;

			if ( any && !all )
				return Validity.MIXED;
		}

		return all ? Validity.ALL_VALID : Validity.ALL_INVALID;
	}

	/**
	 * Cuts an interval into tiles that start at its min.
	 *
	 * @param interval - the interval
	 * @param tileSize - the size of the tiles; a dimension beyond its length is not cut
	 * @return the tiles in flat order (the first dimension runs fastest); none for an empty interval
	 */
	public static List< FinalInterval > tiles( final Interval interval, final int[] tileSize )
	{
		final int n = interval.numDimensions();
		final List< FinalInterval > tiles = new ArrayList<>();

		if ( Intervals.isEmpty( interval ) )
			return tiles;

		final long[] numTiles = new long[ n ];
		final long[] tile = new long[ n ];

		for ( int d = 0; d < n; ++d )
		{
			tile[ d ] = d < tileSize.length ? Math.max( 1, tileSize[ d ] ) : interval.dimension( d );
			numTiles[ d ] = ( interval.dimension( d ) + tile[ d ] - 1 ) / tile[ d ];
		}

		final long[] i = new long[ n ];

		while ( true )
		{
			final long[] min = new long[ n ];
			final long[] max = new long[ n ];

			for ( int d = 0; d < n; ++d )
			{
				min[ d ] = interval.min( d ) + i[ d ] * tile[ d ];
				max[ d ] = Math.min( interval.max( d ), min[ d ] + tile[ d ] - 1 );
			}

			tiles.add( new FinalInterval( min, max ) );

			int d = 0;

			for ( ; d < n; ++d )
			{
				if ( ++i[ d ] < numTiles[ d ] )
					break;

				i[ d ] = 0;
			}

			if ( d == n )
				break;
		}

		return tiles;
	}

	/**
	 * The smallest and the largest value of the valid pixels of an image, computed in tiles: a tile without a valid
	 * pixel is not read, and in the other tiles only the valid pixels are.
	 *
	 * @param img - the image
	 * @param mask - which of its pixels are valid
	 * @param tileSize - the size of the tiles (e.g. the cells of the image)
	 * @param service - the executor, one task per tile
	 * @return { min, max } of the valid pixels; { Float.MAX_VALUE, -Float.MAX_VALUE } if no pixel is valid (as
	 * 		{@code FusionTools.minMax} for an empty image)
	 */
	public static < T extends RealType< T > > float[] minMax( final RandomAccessibleInterval< T > img, final BinaryMask mask, final int[] tileSize, final ExecutorService service )
	{
		final int n = img.numDimensions();
		final List< Callable< float[] > > tasks = new ArrayList<>();

		for ( final FinalInterval tile : tiles( img, tileSize ) )
		{
			tasks.add( () ->
			{
				final Validity validity = mask.validity( tile );

				if ( validity == Validity.ALL_INVALID )
					return null;

				final byte[] valid = validity == Validity.ALL_VALID ? null : mask.read( tile );
				final RandomAccess< T > ra = img.randomAccess();
				final long[] position = tile.minAsLongArray();
				final int[] size = size( tile );
				final int rows = numElements( size ) / size[ 0 ];
				final int[] i = new int[ n ];

				float min = Float.MAX_VALUE;
				float max = -Float.MAX_VALUE;

				for ( int row = 0; row < rows; ++row )
				{
					final int first = row * size[ 0 ];

					// the runs of valid pixels of the row, nothing else is read
					for ( int x = 0; x < size[ 0 ]; ++x )
					{
						if ( valid != null && valid[ first + x ] == 0 )
							continue;

						position[ 0 ] = tile.min( 0 ) + x;
						ra.setPosition( position );

						while ( true )
						{
							final float v = ra.get().getRealFloat();

							min = Math.min( min, v );
							max = Math.max( max, v );

							// the pixel the run ends at is invalid or beyond the tile, the loop skips it
							if ( ++x >= size[ 0 ] || ( valid != null && valid[ first + x ] == 0 ) )
								break;

							ra.fwd( 0 );
						}
					}

					for ( int d = 1; d < n; ++d )
					{
						if ( ++i[ d ] < size[ d ] )
						{
							++position[ d ];
							break;
						}

						i[ d ] = 0;
						position[ d ] = tile.min( d );
					}
				}

				return new float[] { min, max };
			} );
		}

		float min = Float.MAX_VALUE;
		float max = -Float.MAX_VALUE;

		try
		{
			for ( final Future< float[] > future : service.invokeAll( tasks ) )
			{
				final float[] minmax = future.get();

				if ( minmax != null )
				{
					min = Math.min( min, minmax[ 0 ] );
					max = Math.max( max, minmax[ 1 ] );
				}
			}
		}
		catch ( final Exception e )
		{
			throw new RuntimeException( "Could not compute the intensity range of the valid pixels: " + e, e );
		}

		return new float[] { min, max };
	}

	/**
	 * The approximate smallest and largest value of the valid pixels of an image, from random pixels (what
	 * {@code FusionTools.minMaxApprox1} does for an image without a mask): random pixels are drawn until
	 * {@code numPixels} valid ones were read or 100 times as many were drawn.
	 *
	 * @param img - the image
	 * @param mask - which of its pixels are valid
	 * @param rnd - the random numbers
	 * @param numPixels - the number of valid pixels to read
	 * @return { min, max } of the valid pixels that were read; { Double.MAX_VALUE, -Double.MAX_VALUE } if none was found
	 */
	public static < T extends RealType< T > > double[] minMaxApprox( final RandomAccessibleInterval< T > img, final BinaryMask mask, final Random rnd, final int numPixels )
	{
		final int n = img.numDimensions();
		final RandomAccess< T > ra = img.randomAccess();
		final long[] position = new long[ n ];

		double min = Double.MAX_VALUE;
		double max = -Double.MAX_VALUE;

		int read = 0;

		for ( long i = 0; i < 100L * numPixels && read < numPixels; ++i )
		{
			for ( int d = 0; d < n; ++d )
				position[ d ] = img.min( d ) + ( long ) ( rnd.nextDouble() * img.dimension( d ) );

			if ( !mask.isValid( position ) )
				continue;

			ra.setPosition( position );

			final double v = ra.get().getRealDouble();

			min = Math.min( min, v );
			max = Math.max( max, v );

			++read;
		}

		return new double[] { min, max };
	}

	/**
	 * @param x - a coordinate
	 * @param min - the first pixel of a domain
	 * @param max - its last pixel
	 * @return the pixel of the domain that a mirror extension (the border pixel is not repeated) reads at x
	 */
	public static long mirror( final long x, final long min, final long max )
	{
		if ( x >= min && x <= max )
			return x;

		final long size1 = max - min;

		if ( size1 == 0 )
			return min;

		final long period = 2 * size1;

		long m = Math.floorMod( x - min, period );

		if ( m > size1 )
			m = period - m;

		return min + m;
	}

	/**
	 * The range of pixels of a domain that a mirror extension reads for a range of coordinates (the smallest range
	 * that holds them; it is exact unless the coordinates reach beyond the domain by more than its size).
	 *
	 * @param x0 - the first coordinate
	 * @param x1 - the last coordinate
	 * @param min - the first pixel of the domain
	 * @param max - its last pixel
	 * @return { first, last } pixel of the domain
	 */
	public static long[] mirroredRange( final long x0, final long x1, final long min, final long max )
	{
		if ( x0 >= min && x1 <= max )
			return new long[] { x0, x1 };

		final long size1 = max - min;

		// mirrored more than once
		if ( size1 == 0 || x0 < min - size1 || x1 > max + size1 )
			return new long[] { min, max };

		long lo = Long.MAX_VALUE;
		long hi = Long.MIN_VALUE;

		// the part inside
		if ( x1 >= min && x0 <= max )
		{
			lo = Math.max( x0, min );
			hi = Math.min( x1, max );
		}

		// the part below, mirrored at the first pixel
		if ( x0 < min )
		{
			lo = Math.min( lo, 2 * min - Math.min( x1, min - 1 ) );
			hi = Math.max( hi, 2 * min - x0 );
		}

		// the part above, mirrored at the last pixel
		if ( x1 > max )
		{
			lo = Math.min( lo, 2 * max - x1 );
			hi = Math.max( hi, 2 * max - Math.max( x0, max + 1 ) );
		}

		return new long[] { lo, hi };
	}

	/** @return the size of a block per dimension */
	public static int[] size( final Interval block )
	{
		final int[] size = new int[ block.numDimensions() ];

		for ( int d = 0; d < size.length; ++d )
		{
			final long s = block.dimension( d );

			if ( s < 0 || s > Integer.MAX_VALUE )
				throw new IllegalArgumentException( "A block of " + Arrays.toString( block.dimensionsAsLongArray() ) + " pixels cannot be read at once." );

			size[ d ] = ( int ) s;
		}

		return size;
	}

	/** @return the number of pixels of a block of that size */
	public static int numElements( final int[] size )
	{
		long total = 1;

		for ( final int s : size )
			total *= s;

		if ( total > Integer.MAX_VALUE )
			throw new IllegalArgumentException( "A block of " + Arrays.toString( size ) + " pixels cannot be read at once." );

		return ( int ) total;
	}

	/**
	 * The mask as an image.
	 */
	private static final class Accessible extends FunctionRandomAccessible< UnsignedByteType > implements BlockValidity
	{
		private final BinaryMask mask;

		Accessible( final BinaryMask mask )
		{
			super( mask.numDimensions(), function( mask ), UnsignedByteType::new );

			this.mask = mask;
		}

		private static Supplier< BiConsumer< Localizable, ? super UnsignedByteType > > function( final BinaryMask mask )
		{
			return () ->
			{
				final long[] position = new long[ mask.numDimensions() ];

				return ( l, t ) ->
				{
					l.localize( position );
					t.set( mask.isValid( position ) ? VALID : INVALID );
				};
			};
		}

		@Override
		public Validity validity( final Interval block )
		{
			return mask.validity( block );
		}
	}

	/**
	 * The mask of an image: valid where it is &gt; 0.
	 */
	private static final class OfRandomAccessible extends BinaryMask
	{
		private final RandomAccessible< ? extends RealType< ? > > mask;

		OfRandomAccessible( final RandomAccessible< ? extends RealType< ? > > mask )
		{
			this.mask = mask;
		}

		@Override
		public int numDimensions()
		{
			return mask.numDimensions();
		}

		@Override
		public Validity validity( final Interval block )
		{
			return mask instanceof BlockValidity ? ( ( BlockValidity ) mask ).validity( block ) : Validity.MIXED;
		}

		@Override
		public boolean isValid( final long[] position )
		{
			final RandomAccess< ? extends RealType< ? > > ra = mask.randomAccess();
			ra.setPosition( position );

			return ra.get().getRealDouble() > 0;
		}

		@Override
		public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
		{
			final int n = numDimensions();
			final int total = numElements( size );
			final RandomAccess< ? extends RealType< ? > > ra = mask.randomAccess();
			final int[] i = new int[ n ];

			ra.setPosition( min );

			for ( int index = 0; index < total; ++index )
			{
				target[ index ] = ra.get().getRealDouble() > 0 ? ( byte ) 1 : 0;

				for ( int d = 0; d < n; ++d )
				{
					if ( ++i[ d ] < size[ d ] )
					{
						ra.move( step == null ? 1 : step[ d ], d );
						break;
					}

					i[ d ] = 0;
					ra.setPosition( min[ d ], d );
				}
			}
		}
	}

	/**
	 * Pixel p is pixel factor * p of the parent.
	 */
	private static final class Subsampled extends BinaryMask
	{
		private final BinaryMask parent;
		private final long factor;

		Subsampled( final BinaryMask parent, final long factor )
		{
			this.parent = parent;
			this.factor = factor;
		}

		@Override
		public int numDimensions()
		{
			return parent.numDimensions();
		}

		@Override
		public Validity validity( final Interval block )
		{
			final long[] min = block.minAsLongArray();
			final long[] max = block.maxAsLongArray();

			for ( int d = 0; d < min.length; ++d )
			{
				min[ d ] *= factor;
				max[ d ] *= factor;
			}

			// all pixels in between as well: MIXED may be an entirely valid or invalid block
			return parent.validity( new FinalInterval( min, max ) );
		}

		@Override
		public boolean isValid( final long[] position )
		{
			final long[] p = new long[ position.length ];

			for ( int d = 0; d < p.length; ++d )
				p[ d ] = position[ d ] * factor;

			return parent.isValid( p );
		}

		@Override
		public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
		{
			final long[] parentMin = new long[ min.length ];
			final long[] parentStep = new long[ min.length ];

			for ( int d = 0; d < min.length; ++d )
			{
				parentMin[ d ] = min[ d ] * factor;
				parentStep[ d ] = ( step == null ? 1 : step[ d ] ) * factor;
			}

			parent.read( parentMin, size, parentStep, target );
		}
	}

	/**
	 * Beyond a domain the mirrored pixel of the domain.
	 */
	private static final class Mirrored extends BinaryMask
	{
		private final BinaryMask parent;
		private final long[] domainMin, domainMax;

		Mirrored( final BinaryMask parent, final Interval domain )
		{
			if ( Intervals.isEmpty( domain ) )
				throw new IllegalArgumentException( "A mask cannot be mirrored at an empty domain." );

			this.parent = parent;
			this.domainMin = domain.minAsLongArray();
			this.domainMax = domain.maxAsLongArray();
		}

		@Override
		public int numDimensions()
		{
			return parent.numDimensions();
		}

		@Override
		public Validity validity( final Interval block )
		{
			final int n = domainMin.length;
			final long[] min = new long[ n ];
			final long[] max = new long[ n ];

			for ( int d = 0; d < n; ++d )
			{
				final long[] range = mirroredRange( block.min( d ), block.max( d ), domainMin[ d ], domainMax[ d ] );

				min[ d ] = range[ 0 ];
				max[ d ] = range[ 1 ];
			}

			return parent.validity( new FinalInterval( min, max ) );
		}

		@Override
		public boolean isValid( final long[] position )
		{
			final long[] p = new long[ position.length ];

			for ( int d = 0; d < p.length; ++d )
				p[ d ] = mirror( position[ d ], domainMin[ d ], domainMax[ d ] );

			return parent.isValid( p );
		}

		@Override
		public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
		{
			final int n = domainMin.length;

			boolean inside = true;
			boolean dense = true;

			for ( int d = 0; d < n; ++d )
			{
				final long s = step == null ? 1 : step[ d ];

				inside &= min[ d ] >= domainMin[ d ] && min[ d ] + ( size[ d ] - 1 ) * s <= domainMax[ d ];
				dense &= s == 1;
			}

			if ( inside )
			{
				parent.read( min, size, step, target );
				return;
			}

			if ( !dense )
			{
				super.read( min, size, step, target );
				return;
			}

			// the pixel of the domain for every pixel of the block per dimension, and the block of the domain that holds them
			final int[][] offset = new int[ n ][];
			final long[] innerMin = new long[ n ];
			final int[] innerSize = new int[ n ];

			int stride = 1;

			for ( int d = 0; d < n; ++d )
			{
				final long[] index = new long[ size[ d ] ];

				long lo = Long.MAX_VALUE;
				long hi = Long.MIN_VALUE;

				for ( int i = 0; i < size[ d ]; ++i )
				{
					index[ i ] = mirror( min[ d ] + i, domainMin[ d ], domainMax[ d ] );
					lo = Math.min( lo, index[ i ] );
					hi = Math.max( hi, index[ i ] );
				}

				innerMin[ d ] = lo;
				innerSize[ d ] = ( int ) ( hi - lo + 1 );
				offset[ d ] = new int[ size[ d ] ];

				for ( int i = 0; i < size[ d ]; ++i )
					offset[ d ][ i ] = ( int ) ( index[ i ] - lo ) * stride;

				stride *= innerSize[ d ];
			}

			final byte[] inner = new byte[ numElements( innerSize ) ];
			parent.read( innerMin, innerSize, null, inner );

			final int total = numElements( size );
			final int[] i = new int[ n ];

			int sum = 0;

			for ( int d = 0; d < n; ++d )
				sum += offset[ d ][ 0 ];

			for ( int index = 0; index < total; ++index )
			{
				target[ index ] = inner[ sum ];

				for ( int d = 0; d < n; ++d )
				{
					sum -= offset[ d ][ i[ d ] ];

					if ( ++i[ d ] < size[ d ] )
					{
						sum += offset[ d ][ i[ d ] ];
						break;
					}

					i[ d ] = 0;
					sum += offset[ d ][ 0 ];
				}
			}
		}
	}

	/**
	 * Valid where the parent is valid within a reach.
	 */
	private static final class Eroded extends BinaryMask
	{
		private final BinaryMask parent;
		private final int[] reach;
		private final long[] border;

		Eroded( final BinaryMask parent, final int[] reach )
		{
			this.parent = parent;
			this.reach = reach.clone();
			this.border = new long[ reach.length ];

			for ( int d = 0; d < reach.length; ++d )
				border[ d ] = reach[ d ];
		}

		@Override
		public int numDimensions()
		{
			return parent.numDimensions();
		}

		@Override
		public Validity validity( final Interval block )
		{
			if ( parent.validity( Intervals.expand( block, border ) ) == Validity.ALL_VALID )
				return Validity.ALL_VALID;

			// every pixel of the block is invalid itself
			if ( parent.validity( block ) == Validity.ALL_INVALID )
				return Validity.ALL_INVALID;

			return Validity.MIXED;
		}

		@Override
		public boolean isValid( final long[] position )
		{
			final long[] min = new long[ position.length ];
			final long[] max = new long[ position.length ];

			for ( int d = 0; d < position.length; ++d )
			{
				min[ d ] = position[ d ] - reach[ d ];
				max[ d ] = position[ d ] + reach[ d ];
			}

			return parent.exactValidity( new FinalInterval( min, max ) ) == Validity.ALL_VALID;
		}

		@Override
		public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
		{
			final int n = reach.length;

			// the block that holds all pixels that are asked for, and its border
			final int[] denseSize = new int[ n ];
			final int[] boxSize = new int[ n ];
			final long[] boxMin = new long[ n ];

			boolean dense = true;

			for ( int d = 0; d < n; ++d )
			{
				final long s = step == null ? 1 : step[ d ];

				denseSize[ d ] = ( int ) ( ( size[ d ] - 1 ) * s + 1 );
				boxSize[ d ] = denseSize[ d ] + 2 * reach[ d ];
				boxMin[ d ] = min[ d ] - reach[ d ];
				dense &= s == 1;
			}

			final byte[] box = new byte[ numElements( boxSize ) ];
			parent.read( boxMin, boxSize, null, box );

			if ( dense )
			{
				erode( box, boxSize, reach, target );
				return;
			}

			final byte[] eroded = new byte[ numElements( denseSize ) ];
			erode( box, boxSize, reach, eroded );

			final int total = numElements( size );
			final int[] i = new int[ n ];
			final int[] stride = new int[ n ];

			int s = 1;

			for ( int d = 0; d < n; ++d )
			{
				stride[ d ] = ( int ) ( s * step[ d ] );
				s *= denseSize[ d ];
			}

			int source = 0;

			for ( int index = 0; index < total; ++index )
			{
				target[ index ] = eroded[ source ];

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
	}

	/**
	 * The parent, computed once per cell inside a domain.
	 */
	private static final class Cached extends BinaryMask
	{
		private final BinaryMask parent;
		private final long[] domainMin, domainMax;
		private final CachedCellImg< UnsignedByteType, ? > img;
		private final PrimitiveBlocks< UnsignedByteType > blocks;

		Cached( final BinaryMask parent, final Interval domain, final int[] cellSize )
		{
			if ( Intervals.isEmpty( domain ) )
				throw new IllegalArgumentException( "A mask cannot be cached on an empty domain." );

			final int n = domain.numDimensions();
			final int[] cell = new int[ n ];

			for ( int d = 0; d < n; ++d )
				cell[ d ] = ( int ) Math.max( 1, Math.min( cellSize[ Math.min( d, cellSize.length - 1 ) ], domain.dimension( d ) ) );

			this.parent = parent;
			this.domainMin = domain.minAsLongArray();
			this.domainMax = domain.maxAsLongArray();

			final CellLoader< UnsignedByteType > loader = c ->
			{
				final byte[] data = ( byte[] ) c.getStorageArray();
				final long[] min = c.minAsLongArray();
				final long[] max = c.maxAsLongArray();

				for ( int d = 0; d < n; ++d )
				{
					min[ d ] += domainMin[ d ];
					max[ d ] += domainMin[ d ];
				}

				final FinalInterval block = new FinalInterval( min, max );
				final Validity validity = parent.validity( block );

				// a new cell is all 0
				if ( validity == Validity.ALL_VALID )
					Arrays.fill( data, ( byte ) 1 );
				else if ( validity == Validity.MIXED )
					parent.read( min, size( block ), null, data );
			};

			this.img = Lazy.createImg( new FinalInterval( domain.dimensionsAsLongArray() ), cell, new UnsignedByteType(), AccessFlags.setOf(), loader );
			this.blocks = PrimitiveBlocks.of( img ).threadSafe();
		}

		@Override
		public int numDimensions()
		{
			return parent.numDimensions();
		}

		@Override
		public Validity validity( final Interval block )
		{
			return parent.validity( block );
		}

		@Override
		public boolean isValid( final long[] position )
		{
			final long[] p = new long[ position.length ];

			for ( int d = 0; d < p.length; ++d )
			{
				if ( position[ d ] < domainMin[ d ] || position[ d ] > domainMax[ d ] )
					return parent.isValid( position );

				p[ d ] = position[ d ] - domainMin[ d ];
			}

			final RandomAccess< UnsignedByteType > ra = img.randomAccess();
			ra.setPosition( p );

			return ra.get().get() != 0;
		}

		@Override
		public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
		{
			final int n = domainMin.length;
			final long[] p = new long[ n ];

			boolean dense = true;

			for ( int d = 0; d < n; ++d )
			{
				final long s = step == null ? 1 : step[ d ];

				if ( min[ d ] < domainMin[ d ] || min[ d ] + ( size[ d ] - 1 ) * s > domainMax[ d ] )
				{
					parent.read( min, size, step, target );
					return;
				}

				p[ d ] = min[ d ] - domainMin[ d ];
				dense &= s == 1;
			}

			if ( dense )
			{
				blocks.copy( p, target, size );
				return;
			}

			final int total = numElements( size );
			final RandomAccess< UnsignedByteType > ra = img.randomAccess();
			final int[] i = new int[ n ];

			ra.setPosition( p );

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
					ra.setPosition( p[ d ], d );
				}
			}
		}
	}
}
