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
package net.preibisch.mvrecon.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.MultiResolutionImgLoader;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.Cursor;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessible;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.Threads;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.downsampling.Downsample;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.BlockValidity;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;
import net.preibisch.mvrecon.process.validregion.ValidRegion;

/**
 * The valid region of a view ({@link ValidRegion}) and the masks derived from it ({@link BinaryMask}), against brute
 * force: the masks of images, their subsampling, mirroring, erosion and caching, the fast answers for blocks, and the
 * footprint of a sheared view in the canvas of a pyramid level, also after on-the-fly halving and beyond the image.
 */
public class TestValidRegion
{
	/** a random mask with large valid and invalid parts (blobs of 6 px), 1 = valid */
	static byte[] randomMask( final int[] size, final long seed, final double validFraction )
	{
		final Random rnd = new Random( seed );
		final int[] coarse = new int[] { size[ 0 ] / 6 + 1, size[ 1 ] / 6 + 1, size[ 2 ] / 6 + 1 };
		final boolean[] c = new boolean[ coarse[ 0 ] * coarse[ 1 ] * coarse[ 2 ] ];

		for ( int i = 0; i < c.length; ++i )
			c[ i ] = rnd.nextDouble() < validFraction;

		final byte[] mask = new byte[ size[ 0 ] * size[ 1 ] * size[ 2 ] ];

		for ( int z = 0; z < size[ 2 ]; ++z )
			for ( int y = 0; y < size[ 1 ]; ++y )
				for ( int x = 0; x < size[ 0 ]; ++x )
					mask[ ( z * size[ 1 ] + y ) * size[ 0 ] + x ] = c[ ( ( z / 6 ) * coarse[ 1 ] + y / 6 ) * coarse[ 0 ] + x / 6 ] ? ( byte ) 1 : 0;

		return mask;
	}

	/** the value of a mask of that size at a position, mirrored beyond it */
	static boolean at( final byte[] mask, final int[] size, final long x, final long y, final long z )
	{
		final long mx = BinaryMask.mirror( x, 0, size[ 0 ] - 1 );
		final long my = BinaryMask.mirror( y, 0, size[ 1 ] - 1 );
		final long mz = BinaryMask.mirror( z, 0, size[ 2 ] - 1 );

		return mask[ ( int ) ( ( mz * size[ 1 ] + my ) * size[ 0 ] + mx ) ] != 0;
	}

	static Validity bruteValidity( final byte[] mask, final int[] size, final Interval block )
	{
		boolean any = false, all = true;

		for ( long z = block.min( 2 ); z <= block.max( 2 ); ++z )
			for ( long y = block.min( 1 ); y <= block.max( 1 ); ++y )
				for ( long x = block.min( 0 ); x <= block.max( 0 ); ++x )
				{
					if ( at( mask, size, x, y, z ) )
						any = true;
					else
						all = false;
				}

		return all ? Validity.ALL_VALID : any ? Validity.MIXED : Validity.ALL_INVALID;
	}

	static FinalInterval randomBlock( final Random rnd, final int[] size, final int margin, final int maxSize )
	{
		final long[] min = new long[ 3 ], max = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			min[ d ] = -margin + rnd.nextInt( size[ d ] + 2 * margin );
			max[ d ] = min[ d ] + rnd.nextInt( maxSize );
		}

		return new FinalInterval( min, max );
	}

	/** a fast answer must be right; MIXED is always allowed */
	static void assertNeverWrong( final Validity expected, final Validity answer, final String what )
	{
		if ( answer != Validity.MIXED )
			assertEquals( expected, answer, what );
	}

	@Test
	public void mirror()
	{
		// Views.extendMirrorSingle of [3, 7]
		final Img< UnsignedByteType > img = ArrayImgs.unsignedBytes( 5 );
		int v = 3;

		for ( final UnsignedByteType t : img )
			t.set( v++ );

		final RandomAccess< UnsignedByteType > ra = Views.extendMirrorSingle( Views.translate( img, 3 ) ).randomAccess();

		for ( long x = -30; x <= 40; ++x )
		{
			ra.setPosition( x, 0 );
			assertEquals( ra.get().get(), BinaryMask.mirror( x, 3, 7 ), "x = " + x );
		}

		assertEquals( 5, BinaryMask.mirror( 12, 5, 5 ) );

		final Random rnd = new Random( 1 );

		for ( int i = 0; i < 2000; ++i )
		{
			final long min = rnd.nextInt( 10 ) - 5, max = min + rnd.nextInt( 12 );
			final long x0 = min - 30 + rnd.nextInt( 60 ), x1 = x0 + rnd.nextInt( 20 );
			final long[] range = BinaryMask.mirroredRange( x0, x1, min, max );

			long lo = Long.MAX_VALUE, hi = Long.MIN_VALUE;

			for ( long x = x0; x <= x1; ++x )
			{
				lo = Math.min( lo, BinaryMask.mirror( x, min, max ) );
				hi = Math.max( hi, BinaryMask.mirror( x, min, max ) );
			}

			// it holds all mirrored pixels, and is exact as long as nothing is mirrored twice
			assertTrue( range[ 0 ] <= lo && range[ 1 ] >= hi && range[ 0 ] >= min && range[ 1 ] <= max );

			if ( x0 >= min - ( max - min ) && x1 <= max + ( max - min ) && max > min )
				assertArrayEquals( new long[] { lo, hi }, range );
		}
	}

	/**
	 * The mask of an image and the masks derived from it against brute force: reading blocks (also with a step and
	 * beyond the image), the erosion, subsampling, the cache, and that a fast answer for a block is never wrong.
	 */
	@Test
	public void binaryMasks()
	{
		final int[] size = new int[] { 41, 34, 23 };
		final byte[] data = randomMask( size, 7, 0.75 );
		final Img< UnsignedByteType > img = ArrayImgs.unsignedBytes( size[ 0 ], size[ 1 ], size[ 2 ] );

		int index = 0;

		for ( final UnsignedByteType t : img )
			t.set( data[ index++ ] != 0 ? 255 : 0 );

		// the mask of an image, mirrored beyond it by the image itself and by the mask
		final BinaryMask ofImage = BinaryMask.of( Views.extendMirrorSingle( img ) );
		final BinaryMask mirrored = BinaryMask.of( Views.extendZero( img ) ).mirrored( img );
		final Random rnd = new Random( 11 );

		assertEquals( 3, ofImage.numDimensions() );
		assertSame( ofImage, BinaryMask.of( ofImage.asRandomAccessible() ) );
		assertTrue( ofImage.asRandomAccessible() instanceof BlockValidity );

		for ( final BinaryMask mask : new BinaryMask[] { ofImage, mirrored } )
		{
			for ( int i = 0; i < 300; ++i )
			{
				final FinalInterval block = randomBlock( rnd, size, 30, 14 );
				final byte[] read = mask.read( block );
				final RandomAccess< UnsignedByteType > ra = mask.asRandomAccessible().randomAccess();

				int j = 0;

				for ( long z = block.min( 2 ); z <= block.max( 2 ); ++z )
					for ( long y = block.min( 1 ); y <= block.max( 1 ); ++y )
						for ( long x = block.min( 0 ); x <= block.max( 0 ); ++x, ++j )
						{
							final boolean expected = at( data, size, x, y, z );

							assertEquals( expected, read[ j ] != 0 );
							assertEquals( expected, mask.isValid( new long[] { x, y, z } ) );

							ra.setPosition( new long[] { x, y, z } );
							assertEquals( expected ? 255 : 0, ra.get().get() );
						}

				final Validity expected = bruteValidity( data, size, block );

				assertNeverWrong( expected, mask.validity( block ), "block" );
				assertEquals( expected, mask.exactValidity( block ) );
			}
		}

		// with a step
		final byte[] stepped = new byte[ 5 * 4 * 3 ];
		mirrored.read( new long[] { -7, 2, -3 }, new int[] { 5, 4, 3 }, new long[] { 3, 2, 5 }, stepped );

		for ( int z = 0, j = 0; z < 3; ++z )
			for ( int y = 0; y < 4; ++y )
				for ( int x = 0; x < 5; ++x, ++j )
					assertEquals( at( data, size, -7 + 3 * x, 2 + 2 * y, -3 + 5 * z ), stepped[ j ] != 0 );

		// erosion, subsampling and both, cached or not
		final int[] reach = new int[] { 2, 0, 3 };
		final FinalInterval domain = new FinalInterval( new long[] { 0, 0, 0 }, new long[] { 19, 16, 10 } );

		final BinaryMask eroded = mirrored.eroded( reach );
		final BinaryMask subsampled = mirrored.subsampled( 2 );
		final BinaryMask next = mirrored.eroded( reach ).subsampled( 2 ).cached( domain, new int[] { 8, 8, 4 } ).mirrored( domain );
		final BinaryMask nextUncached = mirrored.eroded( reach ).subsampled( 2 ).mirrored( domain );

		assertSame( mirrored, mirrored.eroded( new int[ 3 ] ) );
		assertSame( mirrored, mirrored.subsampled( 1 ) );

		for ( int i = 0; i < 200; ++i )
		{
			final FinalInterval block = randomBlock( rnd, size, 12, 12 );
			final byte[] e = eroded.read( block );
			final byte[] s = subsampled.read( block );
			final byte[] n = next.read( block );

			assertArrayEquals( n, nextUncached.read( block ) );

			boolean anyE = false, allE = true, anyS = false, allS = true, anyN = false, allN = true;
			int j = 0;

			for ( long z = block.min( 2 ); z <= block.max( 2 ); ++z )
				for ( long y = block.min( 1 ); y <= block.max( 1 ); ++y )
					for ( long x = block.min( 0 ); x <= block.max( 0 ); ++x, ++j )
					{
						final boolean expectedE = bruteValidity( data, size, new FinalInterval( new long[] { x - 2, y, z - 3 }, new long[] { x + 2, y, z + 3 } ) ) == Validity.ALL_VALID;
						final boolean expectedS = at( data, size, 2 * x, 2 * y, 2 * z );

						// the next octave: every second eroded pixel inside its domain, mirrored beyond
						final long mx = BinaryMask.mirror( x, 0, 19 ), my = BinaryMask.mirror( y, 0, 16 ), mz = BinaryMask.mirror( z, 0, 10 );
						final boolean expectedN = bruteValidity( data, size, new FinalInterval( new long[] { 2 * mx - 2, 2 * my, 2 * mz - 3 }, new long[] { 2 * mx + 2, 2 * my, 2 * mz + 3 } ) ) == Validity.ALL_VALID;

						assertEquals( expectedE, e[ j ] != 0 );
						assertEquals( expectedS, s[ j ] != 0 );
						assertEquals( expectedN, n[ j ] != 0, "next octave at " + x + ", " + y + ", " + z );

						assertEquals( expectedE, eroded.isValid( new long[] { x, y, z } ) );
						assertEquals( expectedN, next.isValid( new long[] { x, y, z } ) );

						anyE |= expectedE; allE &= expectedE;
						anyS |= expectedS; allS &= expectedS;
						anyN |= expectedN; allN &= expectedN;
					}

			assertNeverWrong( allE ? Validity.ALL_VALID : anyE ? Validity.MIXED : Validity.ALL_INVALID, eroded.validity( block ), "eroded" );
			assertNeverWrong( allS ? Validity.ALL_VALID : anyS ? Validity.MIXED : Validity.ALL_INVALID, subsampled.validity( block ), "subsampled" );
			assertNeverWrong( allN ? Validity.ALL_VALID : anyN ? Validity.MIXED : Validity.ALL_INVALID, next.validity( block ), "next octave" );
		}

		// the erosion of a block
		final byte[] block = mirrored.read( new FinalInterval( new long[] { 3, 4, 5 }, new long[] { 22, 19, 16 } ) );
		final byte[] erodedBlock = new byte[ 16 * 16 * 6 ];
		BinaryMask.erode( block, new int[] { 20, 16, 12 }, reach, erodedBlock );
		assertArrayEquals( eroded.read( new FinalInterval( new long[] { 5, 4, 8 }, new long[] { 20, 19, 13 } ) ), erodedBlock );

		// tiles cover an interval once
		final FinalInterval interval = new FinalInterval( new long[] { -3, 5, 2 }, new long[] { 30, 21, 9 } );
		long covered = 0;

		for ( final FinalInterval tile : BinaryMask.tiles( interval, new int[] { 16, 7 } ) )
		{
			assertTrue( Intervals.contains( interval, tile ) );
			assertEquals( 8, tile.dimension( 2 ), "a dimension without a tile size is not cut" );
			covered += Intervals.numElements( tile );
		}

		assertEquals( Intervals.numElements( interval ), covered );
		assertEquals( 3 * 3, BinaryMask.tiles( interval, new int[] { 16, 7 } ).size() );
	}

	/**
	 * The intensity range of the valid pixels: the valid pixels only, and nothing else is read.
	 */
	@Test
	public void minMaxOfValidPixels()
	{
		final int[] size = new int[] { 50, 40, 30 };
		final byte[] data = randomMask( size, 3, 0.4 );
		final Img< FloatType > img = ArrayImgs.floats( size[ 0 ], size[ 1 ], size[ 2 ] );
		final Random rnd = new Random( 5 );

		float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
		int index = 0;

		for ( final FloatType t : img )
		{
			// the invalid pixels hold values far outside the range of the valid ones
			if ( data[ index++ ] != 0 )
			{
				t.set( 100 + rnd.nextFloat() * 50 );
				min = Math.min( min, t.get() );
				max = Math.max( max, t.get() );
			}
			else
			{
				t.set( rnd.nextBoolean() ? -1000 : 1000 );
			}
		}

		// reading an invalid pixel fails
		final RandomAccessible< FloatType > guarded = new net.imglib2.position.FunctionRandomAccessible<>( 3, ( l, t ) ->
		{
			final boolean valid = data[ ( l.getIntPosition( 2 ) * size[ 1 ] + l.getIntPosition( 1 ) ) * size[ 0 ] + l.getIntPosition( 0 ) ] != 0;

			if ( !valid )
				throw new IllegalStateException( "An invalid pixel was read." );

			t.set( img.getAt( l ) );
		}, FloatType::new );

		final ExecutorService service = Threads.createFixedExecutorService( 4 );
		final BinaryMask mask = BinaryMask.of( Views.extendZero( ArrayImgs.unsignedBytes( data, size[ 0 ], size[ 1 ], size[ 2 ] ) ) );

		assertArrayEquals( new float[] { min, max }, BinaryMask.minMax( Views.interval( guarded, img ), mask, new int[] { 16, 16, 8 }, service ) );

		// no valid pixel: as an empty image
		assertArrayEquals( new float[] { Float.MAX_VALUE, -Float.MAX_VALUE }, BinaryMask.minMax( img, BinaryMask.of( ArrayImgs.unsignedBytes( size[ 0 ], size[ 1 ], size[ 2 ] ) ), new int[] { 16, 16, 8 }, service ) );

		// everything valid: the range of the image
		final float[] all = FusionTools.minMax( img, service );
		assertArrayEquals( all, BinaryMask.minMax( img, ValidRegion.everything( img ), new int[] { 16, 16, 8 }, service ) );

		final double[] approx = BinaryMask.minMaxApprox( Views.interval( guarded, img ), mask, new Random( 1 ), 2000 );
		assertTrue( approx[ 0 ] >= min && approx[ 1 ] <= max && approx[ 1 ] - approx[ 0 ] > 0.9 * ( max - min ) );

		service.shutdown();
	}

	/** a view setup with a shear */
	static ViewSetup setup( final double sx, final double sy, final long[] raw )
	{
		final ViewSetup setup = new ViewSetup( 0, "setup", new FinalDimensions( raw ), new FinalVoxelDimensions( "um", 1, 1, 1 ), new Tile( 0 ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );
		final List< ViewSetup > setups = new ArrayList<>();
		setups.add( setup );

		Shear.assign( setups, setup, sx, sy, raw );

		return setup;
	}

	/** the footprint of the raw level in the canvas of the level, pixel by pixel: 1 where the canvas holds a raw pixel */
	static byte[] footprint( final ShearGeometry.Level level )
	{
		final long[] canvas = level.canvasSize();
		final long[] raw = level.rawSize();
		final byte[] valid = new byte[ ( int ) ( canvas[ 0 ] * canvas[ 1 ] * canvas[ 2 ] ) ];

		for ( int z = 0; z < raw[ 2 ]; ++z )
			for ( int y = 0; y < raw[ 1 ]; ++y )
				for ( int x = 0; x < raw[ 0 ]; ++x )
					valid[ ( int ) ( ( z * canvas[ 1 ] + y + level.planeOffset( 1, z ) ) * canvas[ 0 ] + x + level.planeOffset( 0, z ) ) ] = 1;

		return valid;
	}

	/** halves a mask along a dimension as the on-the-fly downsampling halves an image: pixel p from 2p - 1 (the first pixel for p = 0), 2p and 2p + 1, valid if all three are */
	static byte[] halve( final byte[] mask, final int[] size, final int d )
	{
		final int[] halved = size.clone();
		halved[ d ] = size[ d ] / 2;

		final byte[] result = new byte[ halved[ 0 ] * halved[ 1 ] * halved[ 2 ] ];
		final int[] p = new int[ 3 ], q = new int[ 3 ];

		for ( p[ 2 ] = 0; p[ 2 ] < halved[ 2 ]; ++p[ 2 ] )
			for ( p[ 1 ] = 0; p[ 1 ] < halved[ 1 ]; ++p[ 1 ] )
				for ( p[ 0 ] = 0; p[ 0 ] < halved[ 0 ]; ++p[ 0 ] )
				{
					boolean valid = true;

					for ( int tap = -1; tap <= 1; ++tap )
					{
						q[ 0 ] = p[ 0 ];
						q[ 1 ] = p[ 1 ];
						q[ 2 ] = p[ 2 ];
						q[ d ] = Math.max( 0, 2 * p[ d ] + tap );

						valid &= mask[ ( q[ 2 ] * size[ 1 ] + q[ 1 ] ) * size[ 0 ] + q[ 0 ] ] != 0;
					}

					result[ ( p[ 2 ] * halved[ 1 ] + p[ 1 ] ) * halved[ 0 ] + p[ 0 ] ] = valid ? ( byte ) 1 : 0;
				}

		System.arraycopy( halved, 0, size, 0, 3 );

		return result;
	}

	/**
	 * The valid region of a sheared view on an opened image against the footprint built pixel by pixel: every pixel,
	 * the three answers for blocks (exact), reading with a step, beyond the image, and the cover by slabs. Shears in
	 * x, y and both, both signs, levels with factors, and images halved on the fly.
	 */
	@Test
	public void shearFootprint()
	{
		final long[] raw = new long[] { 37, 26, 13 };

		// shear x, shear y, factors of the level, raw size of the level, halvings on the fly
		final double[][][] cases = new double[][][] {
			{ { 3, 0 }, { 1, 1, 1 }, { 37, 26, 13 }, { 0, 0, 0 } },
			{ { -3, 0 }, { 1, 1, 1 }, { 37, 26, 13 }, { 0, 0, 0 } },
			{ { 0, 2 }, { 1, 1, 1 }, { 37, 26, 13 }, { 0, 0, 0 } },
			{ { 2.4, -1.3 }, { 1, 1, 1 }, { 37, 26, 13 }, { 0, 0, 0 } },
			{ { -4, 3 }, { 1, 1, 1 }, { 37, 26, 13 }, { 1, 0, 0 } },
			{ { 3, 0 }, { 1, 1, 1 }, { 37, 26, 13 }, { 2, 1, 0 } },
			{ { 3, -2 }, { 1, 1, 1 }, { 37, 26, 13 }, { 1, 1, 1 } },
			{ { -3, 0 }, { 1, 1, 1 }, { 37, 26, 13 }, { 0, 0, 2 } },
			{ { 13.52, 0 }, { 2, 2, 1 }, { 19, 13, 13 }, { 0, 0, 0 } },
			{ { 13.52, 0 }, { 2, 2, 1 }, { 19, 13, 13 }, { 1, 1, 0 } },
			{ { -6.23, 5 }, { 4, 4, 1 }, { 10, 7, 13 }, { 1, 0, 1 } },
			{ { 3.4, 0 }, { 8, 8, 2 }, { 5, 4, 7 }, { 0, 0, 0 } } };

		final Random rnd = new Random( 17 );

		for ( final double[][] c : cases )
		{
			final String name = "shear (" + c[ 0 ][ 0 ] + ", " + c[ 0 ][ 1 ] + "), level " + java.util.Arrays.toString( c[ 1 ] ) + ", halved " + java.util.Arrays.toString( c[ 3 ] );
			final ViewSetup setup = setup( c[ 0 ][ 0 ], c[ 0 ][ 1 ], raw );
			final ShearGeometry.Level level = ShearGeometry.of( setup ).level( c[ 1 ], new long[] { ( long ) c[ 2 ][ 0 ], ( long ) c[ 2 ][ 1 ], ( long ) c[ 2 ][ 2 ] } );
			final int[] halvings = new int[] { ( int ) c[ 3 ][ 0 ], ( int ) c[ 3 ][ 1 ], ( int ) c[ 3 ][ 2 ] };

			// brute force: the footprint, halved as the image is (x first, then y, then z)
			final int[] size = new int[] { ( int ) level.canvasSize()[ 0 ], ( int ) level.canvasSize()[ 1 ], ( int ) level.canvasSize()[ 2 ] };
			byte[] expected = footprint( level );

			for ( int d = 0; d < 3; ++d )
				for ( int h = 0; h < halvings[ d ]; ++h )
					expected = halve( expected, size, d );

			final ValidRegion valid = ValidRegion.of( setup, new DownsampleTools.Opened( ArrayImgs.unsignedBytes( size[ 0 ], size[ 1 ], size[ 2 ] ), new AffineTransform3D(), 0, c[ 1 ], level.canvasSize(), halvings ) );

			assertFalse( valid.isEverything(), name );
			assertEquals( new FinalInterval( new long[ 3 ], new long[] { size[ 0 ] - 1, size[ 1 ] - 1, size[ 2 ] - 1 } ), new FinalInterval( valid.interval() ), name );

			// every pixel, by the block and one by one, and as an image
			assertArrayEquals( expected, valid.read( valid.interval() ), name );

			final Cursor< UnsignedByteType > mask = Views.flatIterable( valid.mask() ).cursor();
			long numValid = 0;

			for ( int z = 0, j = 0; z < size[ 2 ]; ++z )
				for ( int y = 0; y < size[ 1 ]; ++y )
					for ( int x = 0; x < size[ 0 ]; ++x, ++j )
					{
						assertEquals( expected[ j ] != 0, valid.isValid( new long[] { x, y, z } ), name );
						assertEquals( expected[ j ] != 0 ? 255 : 0, mask.next().get(), name );
						numValid += expected[ j ];
					}

			assertTrue( numValid > 0, name );

			// blocks, inside and beyond the image: the answer is exact, the pixels are those of the mirrored image
			for ( int i = 0; i < 400; ++i )
			{
				final FinalInterval block = randomBlock( rnd, size, i < 200 ? 0 : 9, 9 );
				final Validity answer = valid.validity( block );
				final Validity brute = bruteValidity( expected, size, block );

				if ( Intervals.contains( valid.interval(), block ) )
					assertEquals( brute, answer, name + ", block " + net.imglib2.util.Util.printInterval( block ) );
				else
					assertNeverWrong( brute, answer, name );

				final byte[] read = valid.read( block );
				int j = 0;

				for ( long z = block.min( 2 ); z <= block.max( 2 ); ++z )
					for ( long y = block.min( 1 ); y <= block.max( 1 ); ++y )
						for ( long x = block.min( 0 ); x <= block.max( 0 ); ++x, ++j )
							assertEquals( at( expected, size, x, y, z ), read[ j ] != 0, name );
			}

			// with a step (the mask of a coarser octave)
			final int[] count = new int[] { ( size[ 0 ] + 2 ) / 3, ( size[ 1 ] + 1 ) / 2, ( size[ 2 ] + 1 ) / 2 };
			final byte[] stepped = new byte[ count[ 0 ] * count[ 1 ] * count[ 2 ] ];
			valid.read( new long[ 3 ], count, new long[] { 3, 2, 2 }, stepped );

			final int[] common = new int[] { ( size[ 0 ] + 1 ) / 2, ( size[ 1 ] + 1 ) / 2, ( size[ 2 ] + 1 ) / 2 };
			final byte[] every2nd = new byte[ common[ 0 ] * common[ 1 ] * common[ 2 ] ];
			valid.subsampled( 2 ).read( new long[ 3 ], common, null, every2nd );

			for ( int z = 0, j = 0; z < count[ 2 ]; ++z )
				for ( int y = 0; y < count[ 1 ]; ++y )
					for ( int x = 0; x < count[ 0 ]; ++x, ++j )
						assertEquals( at( expected, size, 3 * x, 2 * y, 2 * z ), stepped[ j ] != 0, name );

			for ( int z = 0, j = 0; z < common[ 2 ]; ++z )
				for ( int y = 0; y < common[ 1 ]; ++y )
					for ( int x = 0; x < common[ 0 ]; ++x, ++j )
						assertEquals( at( expected, size, 2 * x, 2 * y, 2 * z ), every2nd[ j ] != 0, name );

			// the cover: slabs of at most 4 planes that hold every valid pixel and are as small as possible
			final List< Interval > cover = valid.cover( 4 );
			long inCover = 0;
			long previousMaxZ = -1;

			for ( final Interval box : cover )
			{
				assertTrue( box.dimension( 2 ) <= 4 && box.min( 2 ) > previousMaxZ && Intervals.contains( valid.interval(), box ), name );
				previousMaxZ = box.max( 2 );

				final long[] min = new long[] { Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE }, max = new long[] { Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE };

				for ( long z = box.min( 2 ); z <= box.max( 2 ); ++z )
					for ( long y = 0; y < size[ 1 ]; ++y )
						for ( long x = 0; x < size[ 0 ]; ++x )
							if ( at( expected, size, x, y, z ) )
							{
								++inCover;

								final long[] p = new long[] { x, y, z };

								for ( int d = 0; d < 3; ++d )
								{
									min[ d ] = Math.min( min[ d ], p[ d ] );
									max[ d ] = Math.max( max[ d ], p[ d ] );
								}
							}

				assertEquals( new FinalInterval( min, max ), new FinalInterval( box ), name + ": a box is the bounding box of the valid pixels of its planes" );
			}

			assertEquals( numValid, inCover, name + ": the cover holds every valid pixel" );
		}
	}

	/**
	 * The valid region of views as the image loader for sheared views serves them and as the detection opens them, on
	 * the dataset of {@link TestShearLoader} (every raw pixel holds a value that is never 0, the padding is 0): for
	 * every sheared view setup and several downsamplings (pyramid levels, levels that are halved on the fly in x, y or
	 * z, a level that is skipped), a pixel of the opened image is valid iff no padding was averaged into it.
	 */
	@Test
	public void validRegionOfOpenedViews( @TempDir final Path tempDir )
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, TestShearLoader.SHEARS );
		final long[][] downsamplings = new long[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 2 }, { 2, 2, 2 }, { 4, 2, 1 }, { 2, 1, 4 }, { 8, 8, 4 } };

		int masks = 0, withInvalid = 0;

		for ( int s = 0; s < TestShearLoader.SHEARS.length; ++s )
		{
			final ViewDescription vd = data.getSequenceDescription().getViewDescription( 0, s );

			for ( final long[] ds : downsamplings )
			{
				final String name = "view setup " + s + " at " + java.util.Arrays.toString( ds );
				final DownsampleTools.Opened opened = DownsampleTools.openAndDownsampleDetailed( data.getSequenceDescription().getImgLoader(), vd, ds, false );
				final ValidRegion valid = ValidRegion.of( vd, opened );

				assertEquals( new FinalInterval( opened.img ), new FinalInterval( valid.interval() ), name );

				// 1 where the level that was read holds data, halved as the image was: 1 only where no padding entered
				@SuppressWarnings( "unchecked" )
				final RandomAccessibleInterval< UnsignedShortType > level = ( RandomAccessibleInterval< UnsignedShortType > ) ( ( MultiResolutionImgLoader ) data.getSequenceDescription().getImgLoader() ).getSetupImgLoader( s ).getImage( 0, opened.level );
				final Img< FloatType > indicator = ArrayImgs.floats( level.dimensionsAsLongArray() );
				final Cursor< UnsignedShortType > in = Views.flatIterable( level ).cursor();

				for ( final FloatType t : indicator )
					t.set( in.next().get() != 0 ? 1 : 0 );

				final RandomAccessibleInterval< FloatType > halved = Downsample.downsample( indicator, new long[] {
						Math.round( ds[ 0 ] / opened.levelFactors[ 0 ] ), Math.round( ds[ 1 ] / opened.levelFactors[ 1 ] ), Math.round( ds[ 2 ] / opened.levelFactors[ 2 ] ) } );

				assertEquals( new FinalInterval( halved ), new FinalInterval( valid.interval() ), name );

				final byte[] mask = valid.read( valid.interval() );
				final Cursor< FloatType > expected = Views.flatIterable( halved ).cursor();
				boolean invalid = false;

				for ( int i = 0; i < mask.length; ++i )
				{
					final boolean e = expected.next().get() == 1.0f;

					assertEquals( e, mask[ i ] != 0, name + ", pixel " + i );
					invalid |= !e;
				}

				// no mask exactly where the canvas of the level is the raw level
				assertEquals( invalid, !valid.isEverything(), name );

				if ( !valid.isEverything() )
					++masks;

				if ( invalid )
					++withInvalid;
			}
		}

		assertTrue( masks > 50 && masks == withInvalid, masks + " masks" );
	}

	/**
	 * A view without a shear, and a level of a sheared view whose integer shear is 0, are valid everywhere: no mask.
	 */
	@Test
	public void everything()
	{
		final long[] raw = new long[] { 37, 26, 13 };
		final Img< UnsignedByteType > img = ArrayImgs.unsignedBytes( 37, 26, 13 );

		final ViewSetup unsheared = new ViewSetup( 0, "setup", new FinalDimensions( raw ), new FinalVoxelDimensions( "um", 1, 1, 1 ), new Tile( 0 ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );
		final ValidRegion all = ValidRegion.of( unsheared, new DownsampleTools.Opened( img, new AffineTransform3D(), 0, new double[] { 1, 1, 1 }, raw, new int[ 3 ] ) );

		assertTrue( all.isEverything() );
		assertNull( ValidRegion.detectionMask( all ) );
		assertEquals( Validity.ALL_VALID, all.validity( new FinalInterval( new long[] { -100, -5, 3 }, new long[] { 200, 4, 30 } ) ) );
		assertTrue( all.isValid( new long[] { -4, 100, 2 } ) );
		assertEquals( 1, all.cover( 4 ).size() );
		assertEquals( 255, all.mask().getAt( 3, 4, 5 ).get() );

		// a shear of 0.3 px per plane is not re-indexed at all
		final ValidRegion small = ValidRegion.of( setup( 0.3, -0.2, raw ), new DownsampleTools.Opened( img, new AffineTransform3D(), 0, new double[] { 1, 1, 1 }, raw, new int[ 3 ] ) );
		assertTrue( small.isEverything() );

		// a sheared view has a mask
		final long[] canvas = ShearGeometry.of( setup( 3, 0, raw ) ).level0().canvasSize();
		final ValidRegion sheared = ValidRegion.of( setup( 3, 0, raw ), new DownsampleTools.Opened( ArrayImgs.unsignedBytes( canvas ), new AffineTransform3D(), 0, new double[] { 1, 1, 1 }, canvas, new int[ 3 ] ) );
		assertFalse( sheared.isEverything() );
		assertNotEquals( null, ValidRegion.detectionMask( sheared ) );
		assertSame( sheared, BinaryMask.of( ValidRegion.detectionMask( sheared ) ) );

		// the image of a sheared view has to be its canvas: the raw stack itself is refused
		assertThrows( IllegalStateException.class, () -> ValidRegion.of( setup( 3, 0, raw ), new DownsampleTools.Opened( img, new AffineTransform3D(), 0, new double[] { 1, 1, 1 }, raw, new int[ 3 ] ) ) );
	}
}
