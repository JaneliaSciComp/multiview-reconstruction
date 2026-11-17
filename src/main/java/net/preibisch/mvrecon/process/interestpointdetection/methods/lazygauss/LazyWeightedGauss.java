/*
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

package net.preibisch.mvrecon.process.interestpointdetection.methods.lazygauss;

import java.io.File;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import bdv.util.ConstantRandomAccessible;
import ij.ImageJ;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessible;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.gauss3.Gauss3;
import net.imglib2.exception.IncompatibleTypeException;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgFactory;
import net.imglib2.img.basictypeaccess.AccessFlags;
import net.imglib2.img.display.imagej.ImageJFunctions;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoGImgLib2;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;
import util.Lazy;

/**
 * Gaussian filter Op that respects a binary mask: the Gaussian of the valid pixels only, renormalised,
 * G*(image x mask) / G*mask. A pixel is valid where the mask is &gt; 0 (the mask is binary, a weight between 0 and 1
 * is not supported); an invalid pixel of the result is 0.
 *
 * Per block (cell) the mask is asked first, so that the masked Gaussian is only computed where the border of the
 * mask crosses:
 * <ul>
 * <li>a block whose mask is valid everywhere the kernel reaches is computed by the plain Gaussian (exactly what
 * {@link LazyGauss} computes);</li>
 * <li>a block without a valid pixel is skipped, it stays 0 and the image is not read;</li>
 * <li>in the other blocks the image is read at the valid pixels only, and a pixel whose kernel support is entirely
 * valid gets G*(image x mask), which is bit-identical to the plain Gaussian there (the same values enter the same
 * sums in the same order), the other valid pixels G*(image x mask) / G*mask.</li>
 * </ul>
 * So the result at every pixel whose kernel support is valid equals the Gaussian without a mask, however the blocks
 * lie. "Valid everywhere the kernel reaches" is asked of a second mask, {@code clean}: the pixels of the image that
 * hold what an unmasked computation would hold. For an image that was read it is the mask itself; for an image that
 * was computed with a mask (the coarser octaves of a scale space) it is smaller than the mask.
 *
 * @author Stephan Saalfeld
 * @author Stephan Preibisch
 * @param <T> type of input and output
 */
public class LazyWeightedGauss<T extends RealType<T> & NativeType<T>> implements Consumer<RandomAccessibleInterval<T>>
{
	/** the blocks (of all instances) that were computed by the plain Gaussian, by the masked Gaussian, and that were skipped; for tests and logs */
	public static final AtomicLong plainBlocks = new AtomicLong(), weightedBlocks = new AtomicLong(), skippedBlocks = new AtomicLong();

	final T type;
	final private double[] sigmas;
	final private int[] reach;
	final long[] globalMin;
	final private RandomAccessible<T> source;
	final private BinaryMask valid, clean;

	public Interval processingInterval;

	/**
	 * @param min - the min of the interval that is processed (the output of {@link #accept} is relative to it)
	 * @param source - the image, extended beyond the interval
	 * @param weight - the mask, valid where it is &gt; 0, defined wherever the kernels reach
	 * @param processingInterval - the interval that is processed
	 * @param type - the type of the image
	 * @param sigmas - the sigma of the Gaussian per dimension
	 */
	public LazyWeightedGauss(
			final long[] min,
			final RandomAccessible<T> source,
			final RandomAccessible<T> weight,
			final Interval processingInterval,
			final T type,
			final double[] sigmas)
	{
		this( min, source, BinaryMask.of( weight ), null, processingInterval, type, sigmas );
	}

	/**
	 * @param min - the min of the interval that is processed (the output of {@link #accept} is relative to it)
	 * @param source - the image, extended beyond the interval; it is only read at valid pixels
	 * @param valid - the mask, defined wherever the kernels reach
	 * @param clean - the pixels of the image that hold what a computation without a mask would hold, null = the
	 * 		valid ones (an image that was read, not computed with a mask)
	 * @param processingInterval - the interval that is processed
	 * @param type - the type of the image
	 * @param sigmas - the sigma of the Gaussian per dimension
	 */
	public LazyWeightedGauss(
			final long[] min,
			final RandomAccessible<T> source,
			final BinaryMask valid,
			final BinaryMask clean,
			final Interval processingInterval,
			final T type,
			final double[] sigmas)
	{
		this.source = source;
		this.valid = valid;
		this.clean = clean == null ? valid : clean;
		this.globalMin = min;
		this.type = type;
		this.sigmas = sigmas;
		this.reach = reach( sigmas );
		this.processingInterval = processingInterval;
	}

	/**
	 * @param sigmas - the sigma of a Gaussian per dimension
	 * @return how far the kernels of {@link Gauss3} reach per dimension: the pixels p - reach .. p + reach enter the result at p
	 */
	public static int[] reach( final double[] sigmas )
	{
		final int[] reach = Gauss3.halfkernelsizes( sigmas );

		for ( int d = 0; d < reach.length; ++d )
			--reach[ d ];

		return reach;
	}

	// Note: the output RAI typically sits at 0,0...0 because it usually is a CachedCellImage
	// (but the actual interval to process in many blocks sits somewhere else)
	@Override
	public void accept( final RandomAccessibleInterval<T> output )
	{
		try
		{
			final int n = output.numDimensions();

			// the block and everything its kernels read
			final long[] min = new long[ n ], max = new long[ n ], boxMin = new long[ n ], boxMax = new long[ n ];
			final int[] size = new int[ n ], boxSize = new int[ n ];

			for ( int d = 0; d < n; ++d )
			{
				min[ d ] = globalMin[ d ] + output.min( d );
				max[ d ] = globalMin[ d ] + output.max( d );
				size[ d ] = (int)output.dimension( d );

				boxMin[ d ] = min[ d ] - reach[ d ];
				boxMax[ d ] = max[ d ] + reach[ d ];
				boxSize[ d ] = size[ d ] + 2 * reach[ d ];
			}

			final FinalInterval block = new FinalInterval( min, max );
			final FinalInterval box = new FinalInterval( boxMin, boxMax );

			// everything the block reads is what it would be without a mask
			if ( clean.validity( box ) == Validity.ALL_VALID )
			{
				plain( output );
				return;
			}

			// no valid pixel: the block stays 0, nothing is read
			if ( valid.validity( block ) == Validity.ALL_INVALID )
			{
				skippedBlocks.incrementAndGet();
				return;
			}

			// the mask of the box is read
			final byte[] v = valid.read( box );
			final int[] rows = rows( size, boxSize, reach );

			if ( !anyValid( v, rows, size[ 0 ] ) )
			{
				skippedBlocks.incrementAndGet();
				return;
			}

			final byte[] c = clean == valid ? v : clean.read( box );

			if ( BinaryMask.validity( c ) == Validity.ALL_VALID )
			{
				plain( output );
				return;
			}

			weighted( output, min, boxMin, size, boxSize, v, c, rows );
		}
		catch (final IncompatibleTypeException e)
		{
			throw new RuntimeException(e);
		}
	}

	/** the Gaussian without a mask, as LazyGauss computes it */
	private void plain( final RandomAccessibleInterval<T> output ) throws IncompatibleTypeException
	{
		Gauss3.gauss(sigmas, source, Views.translate( output, globalMin ), 1 );

		plainBlocks.incrementAndGet();
	}

	/**
	 * The masked Gaussian of a block the border of the mask crosses.
	 *
	 * @param v - the mask of the box (the block and what its kernels read)
	 * @param c - the clean pixels of the box
	 * @param rows - the index of the first pixel of every row of the block in the box
	 */
	private void weighted( final RandomAccessibleInterval<T> output, final long[] min, final long[] boxMin, final int[] size, final int[] boxSize, final byte[] v, final byte[] c, final int[] rows ) throws IncompatibleTypeException
	{
		final int n = size.length;

		// the image x mask and the mask over the box; the image is read at the valid pixels only
		final Img< T > sourceImg = new ArrayImgFactory<>(type).create( boxSize );
		final Img< T > weightImg = new ArrayImgFactory<>(type).create( boxSize );

		final Cursor< T > sourceCursor = sourceImg.cursor();
		final Cursor< T > weightCursor = weightImg.cursor();
		final RandomAccess< T > in = source.randomAccess();

		final long[] position = boxMin.clone();
		final int[] i = new int[ n ];
		final int boxRows = v.length / boxSize[ 0 ];

		for ( int row = 0, j = 0; row < boxRows; ++row )
		{
			boolean positioned = false;

			for ( int x = 0; x < boxSize[ 0 ]; ++x, ++j )
			{
				sourceCursor.fwd();
				weightCursor.fwd();

				if ( v[ j ] == 0 )
				{
					positioned = false;
					continue;
				}

				if ( positioned )
				{
					in.fwd( 0 );
				}
				else
				{
					position[ 0 ] = boxMin[ 0 ] + x;
					in.setPosition( position );
					positioned = true;
				}

				sourceCursor.get().set( in.get() );
				weightCursor.get().setOne();
			}

			for ( int d = 1; d < n; ++d )
			{
				if ( ++i[ d ] < boxSize[ d ] )
				{
					++position[ d ];
					break;
				}

				i[ d ] = 0;
				position[ d ] = boxMin[ d ];
			}
		}

		final RandomAccessibleInterval< T > sourceTmp = Views.translate( new ArrayImgFactory<>(type).create( size ), min );
		final RandomAccessibleInterval< T > weightTmp = Views.translate( new ArrayImgFactory<>(type).create( size ), min );

		Gauss3.gauss(sigmas, Views.translate( sourceImg, boxMin ), sourceTmp, 1 );
		Gauss3.gauss(sigmas, Views.translate( weightImg, boxMin ), weightTmp, 1 );

		// the pixels of the block whose kernel support is clean: G*(image x mask) is the plain Gaussian there
		final byte[] cleanSupport = new byte[ BinaryMask.numElements( size ) ];
		BinaryMask.erode( c, boxSize, reach, cleanSupport );

		final Cursor< T > s = Views.flatIterable( sourceTmp ).cursor();
		final Cursor< T > w = Views.flatIterable( weightTmp ).cursor();
		final Cursor< T > o = Views.flatIterable( output ).cursor();

		for ( int row = 0, k = 0; row < rows.length; ++row )
		{
			for ( int x = 0, j = rows[ row ]; x < size[ 0 ]; ++x, ++j, ++k )
			{
				final T out = o.next();
				final T sum = s.next();
				final T weight = w.next();

				// an invalid pixel stays 0
				if ( v[ j ] == 0 )
					continue;

				if ( cleanSupport[ k ] != 0 )
					out.set( sum );
				else
					out.setReal( sum.getRealDouble() / weight.getRealDouble() );
			}
		}

		weightedBlocks.incrementAndGet();
	}

	/** @return the index of the first pixel of every row (first dimension) of a block in the flat array of the box that is larger by the border on every side */
	private static int[] rows( final int[] size, final int[] boxSize, final int[] border )
	{
		final int n = size.length;
		final int[] rows = new int[ BinaryMask.numElements( size ) / size[ 0 ] ];
		final int[] i = new int[ n ];

		for ( int row = 0; row < rows.length; ++row )
		{
			int index = 0;
			int stride = 1;

			for ( int d = 0; d < n; ++d )
			{
				index += ( i[ d ] + border[ d ] ) * stride;
				stride *= boxSize[ d ];
			}

			rows[ row ] = index;

			for ( int d = 1; d < n; ++d )
			{
				if ( ++i[ d ] < size[ d ] )
					break;

				i[ d ] = 0;
			}
		}

		return rows;
	}

	private static boolean anyValid( final byte[] v, final int[] rows, final int length )
	{
		for ( final int first : rows )
			for ( int j = first; j < first + length; ++j )
				if ( v[ j ] != 0 )
					return true;

		return false;
	}

	public static final <T extends RealType<T> & NativeType<T>> RandomAccessibleInterval<T> init(
			final RandomAccessible< T > input,
			final RandomAccessible< T > mask,
			final Interval processingInterval,
			final T type,
			final double[] sigma,
			final int[] blockSize )
	{
		return init( input, BinaryMask.of( mask ), null, processingInterval, type, sigma, blockSize );
	}

	/**
	 * The lazy masked Gaussian of an image over an interval, see the class description.
	 *
	 * @param input - the image, extended beyond the interval; it is only read at valid pixels
	 * @param valid - the mask, defined wherever the kernels reach
	 * @param clean - the pixels of the image that hold what a computation without a mask would hold, null = the valid ones
	 * @param processingInterval - the interval of the result
	 * @param type - the type of the image
	 * @param sigma - the sigma of the Gaussian per dimension
	 * @param blockSize - the size of the blocks (cells) the result is computed in
	 * @return the Gaussian, computed block by block when it is read
	 */
	public static final <T extends RealType<T> & NativeType<T>> RandomAccessibleInterval<T> init(
			final RandomAccessible< T > input,
			final BinaryMask valid,
			final BinaryMask clean,
			final Interval processingInterval,
			final T type,
			final double[] sigma,
			final int[] blockSize )
	{
		final long[] min = processingInterval.minAsLongArray();

		final LazyWeightedGauss< T > weightedgauss =
				new LazyWeightedGauss<>(
						min,
						input,//Views.extendMirrorSingle( input ),
						valid,//Views.extendZero( mask ),
						clean,
						processingInterval,
						type.createVariable(),
						sigma );

		final RandomAccessibleInterval<T> gauss = Views.translate( Lazy.process( processingInterval, blockSize, type.createVariable(), AccessFlags.setOf(), weightedgauss ), min );

		return gauss;
	}

	public static void main( String[] args )
	{
		new ImageJ();

		final RandomAccessibleInterval< FloatType > raw =
				IOFunctions.openAs32BitArrayImg( new File( "/Users/preibischs/Documents/Microscopy/SPIM/HisYFP-SPIM/spim_TL18_Angle0.tif"));

		final RandomAccessibleInterval< FloatType > inputCropped = Views.interval( raw, Intervals.expand(raw, new long[] {-200, -200, -20}) );

		final RandomAccessibleInterval< FloatType > mask =
				Views.interval(new ConstantRandomAccessible< FloatType >( new FloatType( 1 ), inputCropped.numDimensions() ), inputCropped );

		ImageJFunctions.show( inputCropped );

		RandomAccessibleInterval<FloatType> gauss = LazyWeightedGauss.init(
				Views.extendMirrorSingle( inputCropped ),
				Views.extendZero( mask ),
				new FinalInterval(inputCropped),
				new FloatType(),
				new double[] { 2.0, 2.0, 2.0},
				DoGImgLib2.blockSize );

		ImageJFunctions.show( gauss );
	}
}
