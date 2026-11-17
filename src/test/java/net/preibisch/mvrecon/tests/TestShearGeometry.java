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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import bdv.util.MipmapTransforms;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import net.imglib2.Interval;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.util.Intervals;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;

/**
 * The maths of sheared (stage-scanned) stacks, {@link ShearGeometry}: the numbers of the design (shearing-masks-design.md,
 * sections 3.4, 6.1, 6.2, 6.3, 7.1 for View_A and View_B of the Shroff example data), and that the chain canvas pixel
 * -&gt; level transform -&gt; calibration gives the true position for both signs and both axes.
 */
public class TestShearGeometry
{
	/** View_A: 2048 x 1024 x 201 raw, shear 13.52 px / plane along x, pixel 0.0618 x 0.1236 um, plane spacing 0.549 um */
	static final long[] SIZE_A = new long[] { 2048, 1024, 201 };
	static final double[] VOXEL_A = new double[] { 0.0618, 0.1236, 0.549 };
	static final double SHEAR_A = 13.52;

	/** View_B: 1408 x 704 x 201 raw, shear 6.23 px / plane along x, pixel 0.0881 x 0.1762 um, plane spacing 0.836 um */
	static final long[] SIZE_B = new long[] { 1408, 704, 201 };
	static final double[] VOXEL_B = new double[] { 0.0881, 0.1762, 0.836 };
	static final double SHEAR_B = 6.23;

	/** the size of a raw level as a writer that rounds up would make it */
	static long[] levelSize( final long[] rawSize, final double[] f )
	{
		return new long[] {
				( long ) Math.ceil( rawSize[ 0 ] / f[ 0 ] ),
				( long ) Math.ceil( rawSize[ 1 ] / f[ 1 ] ),
				( long ) Math.ceil( rawSize[ 2 ] / f[ 2 ] ) };
	}

	static ShearGeometry.Level level( final ShearGeometry g, final double... f )
	{
		return g.level( f, levelSize( g.rawSize(), f ) );
	}

	@Test
	public void roundingIsHalfAwayFromZero()
	{
		assertEquals( 2, ShearGeometry.roundHalfAwayFromZero( 1.5 ) );
		assertEquals( -2, ShearGeometry.roundHalfAwayFromZero( -1.5 ) );
		assertEquals( 1, ShearGeometry.roundHalfAwayFromZero( 0.5 ) );
		assertEquals( -1, ShearGeometry.roundHalfAwayFromZero( -0.5 ) );
		assertEquals( 3, ShearGeometry.roundHalfAwayFromZero( 2.5 ) );
		assertEquals( -3, ShearGeometry.roundHalfAwayFromZero( -2.5 ) );

		// not Math.round, which rounds half up
		assertEquals( -1, Math.round( -1.5 ) );
		assertEquals( -2, Math.round( -2.5 ) );

		assertEquals( 0, ShearGeometry.roundHalfAwayFromZero( 0.0 ) );
		assertEquals( 0, ShearGeometry.roundHalfAwayFromZero( -0.0 ) );
		assertEquals( 0, ShearGeometry.roundHalfAwayFromZero( 0.49999999999999994 ) );
		assertEquals( 0, ShearGeometry.roundHalfAwayFromZero( -0.49999999999999994 ) );
		assertEquals( 1, ShearGeometry.roundHalfAwayFromZero( 1.4999 ) );
		assertEquals( -1, ShearGeometry.roundHalfAwayFromZero( -1.4999 ) );
		assertEquals( 14, ShearGeometry.roundHalfAwayFromZero( 13.52 ) );
		assertEquals( -14, ShearGeometry.roundHalfAwayFromZero( -13.52 ) );

		// a level of a stack with a shear of +-3 / +-1 / +-5 at (2,2,1): +-1.5, +-0.5, +-2.5 level px per plane
		for ( final double[] sn : new double[][] { { 3, 2 }, { 1, 1 }, { 5, 3 } } )
			for ( final int sign : new int[] { 1, -1 } )
			{
				final ShearGeometry g = new ShearGeometry( sign * sn[ 0 ], -sign * sn[ 0 ], new long[] { 64, 64, 10 } );
				final ShearGeometry.Level l = level( g, 2, 2, 1 );

				assertEquals( sign * sn[ 0 ] / 2, l.shear()[ 0 ], 0 );
				assertEquals( ( long ) ( sign * sn[ 1 ] ), l.integerShear( 0 ) );
				assertEquals( ( long ) ( -sign * sn[ 1 ] ), l.integerShear( 1 ) );
			}
	}

	/**
	 * The table of section 6.2 (and the skews of 6.3) for View_A
	 */
	@Test
	public void tableOfViewA()
	{
		final ShearGeometry g = new ShearGeometry( SHEAR_A, 0, SIZE_A );

		final double[][] factors = new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 1 }, { 32, 32, 2 }, { 64, 64, 4 }, { 128, 128, 8 } };
		final double[] levelShear = new double[] { 13.52, 6.76, 3.38, 1.69, 0.845, 0.845, 0.845, 0.845 };
		final long[] integerShear = new long[] { 14, 7, 3, 2, 1, 1, 1, 1 };
		final double[] sameInRaw = new double[] { 14, 14, 12, 16, 16, 16, 16, 16 };
		final double[] leftoverRaw = new double[] { -0.48, -0.48, 1.52, -2.48, -2.48, -2.48, -2.48, -2.48 };
		final long[] skew = new long[] { 3, 3, 10, 16, 16, 16, 16, 16 };

		for ( int i = 0; i < factors.length; ++i )
		{
			final ShearGeometry.Level l = level( g, factors[ i ] );
			final String msg = "level " + i;

			assertEquals( levelShear[ i ], l.shear()[ 0 ], 1e-12, msg );
			assertEquals( 0.0, l.shear()[ 1 ], 0, msg );
			assertEquals( integerShear[ i ], l.integerShear( 0 ), msg );
			assertEquals( 0, l.integerShear( 1 ), msg );
			assertArrayEquals( new long[] { integerShear[ i ], 0 }, l.integerShear(), msg );
			assertEquals( sameInRaw[ i ], l.integerShearRaw()[ 0 ], 1e-12, msg );
			assertEquals( leftoverRaw[ i ], l.leftoverRaw()[ 0 ], 1e-12, msg );
			assertEquals( 0.0, l.leftoverRaw()[ 1 ], 0, msg );
			assertEquals( levelShear[ i ] - integerShear[ i ], l.leftover()[ 0 ], 1e-12, msg );
			assertTrue( Math.abs( l.leftover()[ 0 ] ) <= 0.5, msg );
			assertFalse( l.isIdentity(), msg );

			// about 3, 3, 10, 16, 16, 16 degrees
			assertEquals( skew[ i ], Math.round( l.skew( VOXEL_A ) ), msg );
			assertEquals( l.skew( VOXEL_A ), Math.abs( l.skew( VOXEL_A, 0 ) ), 1e-12, msg );
			assertEquals( 0.0, l.skew( VOXEL_A, 1 ), 0, msg );
			assertEquals( l.skew( VOXEL_A ), l.skew( new FinalVoxelDimensions( "um", VOXEL_A ) ), 0, msg );

			// tan( skew ) = leftover in level px per plane x level pixel size / level plane spacing
			assertEquals(
					( levelShear[ i ] - integerShear[ i ] ) * VOXEL_A[ 0 ] * factors[ i ][ 0 ] / ( VOXEL_A[ 2 ] * factors[ i ][ 2 ] ),
					Math.tan( Math.toRadians( l.skew( VOXEL_A, 0 ) ) ), 1e-12, msg );

			// the canvas
			final long[] size = levelSize( SIZE_A, factors[ i ] );
			assertArrayEquals( size, l.rawSize(), msg );
			assertArrayEquals( new long[] { size[ 0 ] + integerShear[ i ] * ( size[ 2 ] - 1 ), size[ 1 ], size[ 2 ] }, l.canvasSize(), msg );
			assertArrayEquals( new long[] { 0, 0, 0 }, l.canvasOffset(), msg );
		}

		// the canvas of level 0: 4,848 instead of 2,048 px wide, 42% of it data
		assertArrayEquals( new long[] { 4848, 1024, 201 }, g.level0().canvasSize() );
		assertEquals( 0.42, 2048.0 / g.level0().canvasSize()[ 0 ], 0.005 );
		assertArrayEquals( new double[] { 1, 1, 1 }, g.level0().factors(), 0 );
		assertArrayEquals( SIZE_A, g.level0().rawSize() );
		assertArrayEquals( new double[] { -0.48, 0 }, g.leftover(), 1e-12 );

		// a 10,000-plane scan with the same shear: about 142,000 px wide, 1.4% data
		final ShearGeometry longScan = new ShearGeometry( SHEAR_A, 0, new long[] { 2048, 1024, 10000 } );
		assertEquals( 2048 + 14 * 9999, longScan.level0().canvasSize()[ 0 ] );
		assertEquals( 0.014, 2048.0 / longScan.level0().canvasSize()[ 0 ], 0.0005 );

		// the valid region gives up about 0.7% of the width per side
		assertEquals( 0.007, 14.0 / 2048, 0.0005 );
		assertArrayEquals( new long[] { 14, 0, 0 }, g.level0().validRawBox().minAsLongArray() );
		assertArrayEquals( new long[] { 2047 - 14, 1023, 200 }, g.level0().validRawBox().maxAsLongArray() );
	}

	/**
	 * Section 6.2: View_B's levels have 1 to 11 degrees up to (8,8,1); its level (16,16,1) has an integer shear of 0
	 * (0.39 px per plane) and therefore the full 33 degrees of the raw stack
	 */
	@Test
	public void levelsOfViewB()
	{
		final ShearGeometry g = new ShearGeometry( SHEAR_B, 0, SIZE_B );

		final long[] integerShear = new long[] { 6, 3, 2, 1 };
		final long[] skew = new long[] { 1, 1, 11, 11 };

		for ( int i = 0; i < 4; ++i )
		{
			final double f = 1 << i;
			final ShearGeometry.Level l = level( g, f, f, 1 );

			assertEquals( integerShear[ i ], l.integerShear( 0 ) );
			assertEquals( skew[ i ], Math.round( l.skew( VOXEL_B ) ) );
		}

		final ShearGeometry.Level l16 = level( g, 16, 16, 1 );

		assertEquals( 0.39, l16.shear()[ 0 ], 0.005 );
		assertEquals( 0, l16.integerShear( 0 ) );
		assertTrue( l16.isIdentity() );
		assertEquals( 33, Math.round( l16.skew( VOXEL_B ) ) );
		assertArrayEquals( l16.rawSize(), l16.canvasSize() );

		// an identity level: the canvas is the raw level
		final AffineTransform3D id = new AffineTransform3D();
		assertArrayEquals( id.getRowPackedCopy(), l16.rawToCanvas().getRowPackedCopy(), 0 );
		assertArrayEquals( id.getRowPackedCopy(), l16.canvasToRaw().getRowPackedCopy(), 0 );
	}

	/** x and y double with every step, z joins as soon as the rule of section 6.1 allows it */
	static List< double[] > schedule( final ShearGeometry g, final int numLevels )
	{
		final List< double[] > levels = new ArrayList<>();

		double[] f = new double[] { 1, 1, 1 };
		levels.add( f );

		while ( levels.size() < numLevels )
		{
			final double fx = f[ 0 ] * 2, fy = f[ 1 ] * 2;

			f = new double[] { fx, fy, g.mayHalveZ( f[ 2 ], fx, fy ) ? f[ 2 ] * 2 : f[ 2 ] };
			levels.add( f );
		}

		return levels;
	}

	/**
	 * Section 6.1: (1,1,1) (2,2,1) (4,4,1) (8,8,1) (16,16,1) (32,32,2) (64,64,4) (128,128,8) for View_A, the averaged
	 * planes are 0.42 px apart in each of the last three steps
	 */
	@Test
	public void zJoinSchedule()
	{
		final ShearGeometry a = new ShearGeometry( SHEAR_A, 0, SIZE_A );

		final double[][] expected = new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 1 }, { 32, 32, 2 }, { 64, 64, 4 }, { 128, 128, 8 } };
		final List< double[] > schedule = schedule( a, expected.length );

		for ( int i = 0; i < expected.length; ++i )
		{
			assertArrayEquals( expected[ i ], schedule.get( i ), 0, "level " + i );

			// every level of the schedule is accepted when it is read
			assertTrue( a.acceptsLevel( schedule.get( i ) ), "level " + i );
		}

		assertEquals( 0.42, SHEAR_A * 1 / 32, 0.005 );
		assertEquals( 0.42, SHEAR_A * 2 / 64, 0.005 );
		assertEquals( 0.42, SHEAR_A * 4 / 128, 0.005 );

		assertFalse( a.mayHalveZ( 1, 2, 2 ) );
		assertFalse( a.mayHalveZ( 1, 16, 16 ) ); // 0.845 px
		assertTrue( a.mayHalveZ( 1, 32, 32 ) ); // 0.4225 px
		assertFalse( a.mayHalveZ( 2, 32, 32 ) );
		assertTrue( a.mayHalveZ( 2, 64, 64 ) );

		// the same for the mirrored stack, and for a shear along y
		final ShearGeometry mirrored = new ShearGeometry( -SHEAR_A, 0, SIZE_A );
		final ShearGeometry alongY = new ShearGeometry( 0, SHEAR_A, SIZE_A );

		for ( int i = 0; i < expected.length; ++i )
		{
			assertArrayEquals( expected[ i ], schedule( mirrored, expected.length ).get( i ), 0 );
			assertArrayEquals( expected[ i ], schedule( alongY, expected.length ).get( i ), 0 );
		}

		// both axes have to allow it: x after (16,16), y after (32,32)
		final ShearGeometry both = new ShearGeometry( 6.0, -13.52, SIZE_A );
		assertTrue( new ShearGeometry( 6.0, 0, SIZE_A ).mayHalveZ( 1, 16, 16 ) );
		assertFalse( both.mayHalveZ( 1, 16, 16 ) );
		assertTrue( both.mayHalveZ( 1, 32, 32 ) );

		// exactly half a pixel is allowed
		assertTrue( new ShearGeometry( 8, 0, SIZE_A ).mayHalveZ( 1, 16, 16 ) );
		assertFalse( new ShearGeometry( 8.001, 0, SIZE_A ).mayHalveZ( 1, 16, 16 ) );

		// View_B on its own joins one step earlier, the common schedule is the later one
		assertArrayEquals( new double[] { 16, 16, 2 }, schedule( new ShearGeometry( SHEAR_B, 0, SIZE_B ), 5 ).get( 4 ), 0 );

		// no shear: z may always join (the usual rule of the proposal decides)
		assertTrue( new ShearGeometry( 0, 0, SIZE_A ).mayHalveZ( 1, 2, 2 ) );
	}

	/**
	 * Section 6.1: existing levels with a z factor are accepted if their shear is at most 1 px per level plane in both axes
	 */
	@Test
	public void acceptanceOfExistingLevels()
	{
		final ShearGeometry a = new ShearGeometry( SHEAR_A, 0, SIZE_A );

		// without a z factor always
		assertTrue( a.acceptsLevel( new double[] { 1, 1, 1 } ) );
		assertTrue( a.acceptsLevel( new double[] { 2, 2, 1 } ) );
		assertTrue( a.acceptsLevel( new double[] { 128, 128, 1 } ) );
		assertTrue( a.acceptsLevel( new double[] { 2, 1, 1 } ) );

		assertFalse( a.acceptsLevel( new double[] { 2, 2, 2 } ) ); // 13.52 px per level plane
		assertFalse( a.acceptsLevel( new double[] { 4, 4, 2 } ) ); // 6.76
		assertFalse( a.acceptsLevel( new double[] { 16, 16, 2 } ) ); // 1.69
		assertTrue( a.acceptsLevel( new double[] { 32, 32, 2 } ) ); // 0.845
		assertFalse( a.acceptsLevel( new double[] { 32, 32, 4 } ) ); // 1.69
		assertTrue( a.acceptsLevel( new double[] { 64, 64, 4 } ) );

		// both signs, both axes
		assertFalse( new ShearGeometry( -SHEAR_A, 0, SIZE_A ).acceptsLevel( new double[] { 16, 16, 2 } ) );
		assertTrue( new ShearGeometry( -SHEAR_A, 0, SIZE_A ).acceptsLevel( new double[] { 32, 32, 2 } ) );
		assertFalse( new ShearGeometry( 0, 5, SIZE_A ).acceptsLevel( new double[] { 8, 8, 2 } ) ); // 1.25
		assertTrue( new ShearGeometry( 0, 5, SIZE_A ).acceptsLevel( new double[] { 16, 16, 2 } ) ); // 0.625
		assertFalse( new ShearGeometry( 3, -5, SIZE_A ).acceptsLevel( new double[] { 8, 8, 2 } ) );
		assertFalse( new ShearGeometry( 5, 3, SIZE_A ).acceptsLevel( new double[] { 8, 8, 2 } ) );
		assertTrue( new ShearGeometry( 3, -3, SIZE_A ).acceptsLevel( new double[] { 8, 8, 2 } ) ); // 0.75

		// exactly 1 px is accepted; the factors of x and y count separately
		assertTrue( new ShearGeometry( 4, 0, SIZE_A ).acceptsLevel( new double[] { 8, 8, 2 } ) );
		assertFalse( new ShearGeometry( 4, 4, SIZE_A ).acceptsLevel( new double[] { 8, 4, 2 } ) );

		// no shear: everything
		assertTrue( new ShearGeometry( 0, 0, SIZE_A ).acceptsLevel( new double[] { 2, 2, 2 } ) );
	}

	/**
	 * Section 3.4, point 5: the "calibration" of View_A
	 */
	@Test
	public void calibrationOfViewA()
	{
		final ShearGeometry g = new ShearGeometry( SHEAR_A, 0, SIZE_A );

		final double min = VOXEL_A[ 0 ];
		final AffineTransform3D cal = g.calibration( VOXEL_A[ 0 ] / min, VOXEL_A[ 1 ] / min, VOXEL_A[ 2 ] / min );

		// 1   0   -0.48   0
		// 0   2    0      0
		// 0   0    8.883  0
		assertArrayEquals(
				new double[] {
						1, 0, -0.48, 0,
						0, 2, 0, 0,
						0, 0, 8.883, 0 },
				cal.getRowPackedCopy(), 0.001 );

		// the diagonal is exactly the scaling, the entries of the unsheared axis exactly 0
		assertEquals( 1.0, cal.get( 0, 0 ), 0 );
		assertEquals( 2.0, cal.get( 1, 1 ), 0 );
		assertEquals( VOXEL_A[ 2 ] / min, cal.get( 2, 2 ), 0 );
		assertEquals( 0.0, cal.get( 1, 2 ), 0 );
		assertEquals( 0.0, cal.get( 0, 3 ), 0 );

		assertArrayEquals( cal.getRowPackedCopy(), g.calibration( new FinalVoxelDimensions( "um", VOXEL_A ), min ).getRowPackedCopy(), 0 );

		// calibration scaling times leftover shear
		final AffineTransform3D scaling = new AffineTransform3D();
		scaling.set( 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, VOXEL_A[ 2 ] / min, 0 );
		scaling.concatenate( g.canvasToTrue() );
		assertArrayEquals( scaling.getRowPackedCopy(), cal.getRowPackedCopy(), 1e-12 );

		// raw pixel (0,0,0) keeps its place, for either sign and both axes
		for ( final double[] s : new double[][] { { SHEAR_A, 0 }, { -SHEAR_A, 0 }, { 0, -3.4 }, { -13.52, 6.23 }, { -0.6, -0.4 } } )
		{
			final ShearGeometry gs = new ShearGeometry( s[ 0 ], s[ 1 ], SIZE_A );
			final double[] origin = new double[ 3 ];

			gs.level0().rawToCanvas().apply( new double[ 3 ], origin );
			gs.calibration( 1, 2, 8.883 ).apply( origin, origin );

			assertArrayEquals( new double[ 3 ], origin, 1e-9 );

			// the leftover is below half a pixel per plane
			assertTrue( Math.abs( gs.leftover()[ 0 ] ) <= 0.5 && Math.abs( gs.leftover()[ 1 ] ) <= 0.5 );
		}

		// the mirrored stack: the canvas offset is taken out again in the translation column
		final ShearGeometry mirrored = new ShearGeometry( -SHEAR_A, 0, SIZE_A );

		assertArrayEquals(
				new double[] {
						1, 0, 0.48, -2800,
						0, 2, 0, 0,
						0, 0, 8.883, 0 },
				mirrored.calibration( 1, 2, 8.883 ).getRowPackedCopy(), 1e-9 );

		// no shear: the plain scaling
		assertArrayEquals(
				new double[] { 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 8.883, 0 },
				new ShearGeometry( 0, 0, SIZE_A ).calibration( 1, 2, 8.883 ).getRowPackedCopy(), 0 );
	}

	/**
	 * Negative shears and shear in y: the canvas starts at 0, plane 0 sits at |n| x (D - 1), the mirrored stack gets the
	 * mirrored integer shear at every level
	 */
	@Test
	public void negativeShearAndShearInY()
	{
		final ShearGeometry neg = new ShearGeometry( -SHEAR_A, 0, SIZE_A );

		assertEquals( -14, neg.level0().integerShear( 0 ) );
		assertArrayEquals( new long[] { 4848, 1024, 201 }, neg.level0().canvasSize() );
		assertArrayEquals( new long[] { 2800, 0, 0 }, neg.level0().canvasOffset() );
		assertEquals( 2800, neg.level0().planeOffset( 0, 0 ) );
		assertEquals( 0, neg.level0().planeOffset( 0, 200 ) );
		assertEquals( 0, neg.level0().planeOffset( 1, 77 ) );
		assertArrayEquals( new double[] { 0.48, 0 }, neg.leftover(), 1e-12 );

		final ShearGeometry pos = new ShearGeometry( SHEAR_A, 0, SIZE_A );

		assertEquals( 0, pos.level0().planeOffset( 0, 0 ) );
		assertEquals( 2800, pos.level0().planeOffset( 0, 200 ) );

		for ( final double[] f : new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 1 }, { 32, 32, 2 }, { 3, 5, 1 } } )
		{
			final ShearGeometry.Level p = level( pos, f ), n = level( neg, f );

			assertEquals( -p.integerShear( 0 ), n.integerShear( 0 ) );
			assertArrayEquals( p.canvasSize(), n.canvasSize() );
			assertEquals( p.integerShear( 0 ) * ( p.rawSize()[ 2 ] - 1 ), n.canvasOffset()[ 0 ] );
			assertEquals( p.skew( VOXEL_A ), n.skew( VOXEL_A ), 1e-12 );
			assertEquals( -p.skew( VOXEL_A, 0 ), n.skew( VOXEL_A, 0 ), 1e-12 );
		}

		// shear in y, and in both: each axis on its own
		final ShearGeometry y = new ShearGeometry( 0, -6.23, SIZE_B );

		assertArrayEquals( new long[] { 0, -6 }, y.level0().integerShear() );
		assertArrayEquals( new long[] { 1408, 704 + 6 * 200, 201 }, y.level0().canvasSize() );
		assertArrayEquals( new long[] { 0, 1200, 0 }, y.level0().canvasOffset() );

		final ShearGeometry both = new ShearGeometry( 13.52, -6.23, SIZE_A );
		final ShearGeometry.Level l = level( both, 4, 2, 1 );

		assertArrayEquals( new double[] { 3.38, -3.115 }, l.shear(), 1e-12 );
		assertArrayEquals( new long[] { 3, -3 }, l.integerShear() );
		assertArrayEquals( new long[] { 512 + 3 * 200, 512 + 3 * 200, 201 }, l.canvasSize() );
		assertArrayEquals( new long[] { 0, 600, 0 }, l.canvasOffset() );
		assertArrayEquals( new double[] { 12, -6 }, l.integerShearRaw(), 1e-12 );
		assertArrayEquals( new double[] { 1.52, -0.23 }, l.leftoverRaw(), 1e-12 );

		// the skew of both axes combined
		final double tx = 0.38 * VOXEL_A[ 0 ] * 4 / VOXEL_A[ 2 ], ty = -0.115 * VOXEL_A[ 1 ] * 2 / VOXEL_A[ 2 ];
		assertEquals( Math.toDegrees( Math.atan( Math.hypot( tx, ty ) ) ), l.skew( VOXEL_A ), 1e-9 );
		assertEquals( Math.toDegrees( Math.atan( tx ) ), l.skew( VOXEL_A, 0 ), 1e-9 );
		assertEquals( Math.toDegrees( Math.atan( ty ) ), l.skew( VOXEL_A, 1 ), 1e-9 );

		// the mapping raw <-> canvas is whole numbers
		assertArrayEquals( new double[] { 1, 0, 3, 0, 0, 1, -3, 600, 0, 0, 1, 0 }, l.rawToCanvas().getRowPackedCopy(), 0 );
		assertArrayEquals( new double[] { 1, 0, -3, 0, 0, 1, 3, -600, 0, 0, 1, 0 }, l.canvasToRaw().getRowPackedCopy(), 0 );
	}

	/**
	 * Section 6.2: the level transform built as a composition equals
	 * X0 = fx XL + (n0 fz - fx nL) ZL + (fx - 1)/2 + n0 (fz - 1)/2 for positive shears
	 */
	@Test
	public void levelTransformEqualsTheFormula()
	{
		for ( final double[] s : new double[][] { { SHEAR_A, 0 }, { 0, SHEAR_B }, { SHEAR_A, SHEAR_B }, { 3.4, 0.2 }, { 0.5, 1.5 }, { 0, 0 } } )
		{
			final ShearGeometry g = new ShearGeometry( s[ 0 ], s[ 1 ], SIZE_A );
			final long[] n0 = g.level0().integerShear();

			for ( final double[] f : new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 1 }, { 32, 32, 2 }, { 64, 64, 4 }, { 4, 2, 1 }, { 8, 4, 2 }, { 3, 5, 7 } } )
			{
				final ShearGeometry.Level l = level( g, f );
				final long[] nL = l.integerShear();

				final AffineTransform3D expected = new AffineTransform3D();
				expected.set(
						f[ 0 ], 0, n0[ 0 ] * f[ 2 ] - f[ 0 ] * nL[ 0 ], ( f[ 0 ] - 1 ) / 2 + n0[ 0 ] * ( f[ 2 ] - 1 ) / 2,
						0, f[ 1 ], n0[ 1 ] * f[ 2 ] - f[ 1 ] * nL[ 1 ], ( f[ 1 ] - 1 ) / 2 + n0[ 1 ] * ( f[ 2 ] - 1 ) / 2,
						0, 0, f[ 2 ], ( f[ 2 ] - 1 ) / 2 );

				assertArrayEquals( expected.getRowPackedCopy(), l.levelTransform().getRowPackedCopy(), 1e-9 );

				// with the standard transform of the raw level handed in (what the base loader reports)
				assertArrayEquals( expected.getRowPackedCopy(), l.levelTransform( l.rawLevelTransform() ).getRowPackedCopy(), 1e-9 );
				assertArrayEquals( MipmapTransforms.getMipmapTransformDefault( f ).getRowPackedCopy(), l.rawLevelTransform().getRowPackedCopy(), 0 );
			}

			// level 0: the identity
			assertArrayEquals( new AffineTransform3D().getRowPackedCopy(), g.level0().levelTransform().getRowPackedCopy(), 0 );
		}

		// the levels do not nest: level (4,4,1) of View_A is sheared by 12 raw px per plane, level 0 by 14
		final ShearGeometry.Level l4 = level( new ShearGeometry( SHEAR_A, 0, SIZE_A ), 4, 4, 1 );
		assertEquals( 14 - 4 * 3, l4.levelTransform().get( 0, 2 ), 0 );

		// with the offsets of a negative shear: the composition offset0 * shear(n0) * standard * shear(nL)^-1 * offsetL^-1
		final ShearGeometry neg = new ShearGeometry( -SHEAR_A, 0, SIZE_A );
		final ShearGeometry.Level n4 = level( neg, 4, 4, 1 );

		final AffineTransform3D composed = new AffineTransform3D();
		final AffineTransform3D t = new AffineTransform3D();

		t.set( 1, 0, 0, 2800, 0, 1, 0, 0, 0, 0, 1, 0 ); // offset0
		composed.concatenate( t );
		t.set( 1, 0, -14, 0, 0, 1, 0, 0, 0, 0, 1, 0 ); // shear( n0 )
		composed.concatenate( t );
		t.set( 4, 0, 0, 1.5, 0, 4, 0, 1.5, 0, 0, 1, 0 ); // the standard level transform
		composed.concatenate( t );
		t.set( 1, 0, 3, 0, 0, 1, 0, 0, 0, 0, 1, 0 ); // shear( nL )^-1, nL = -3
		composed.concatenate( t );
		t.set( 1, 0, 0, -600, 0, 1, 0, 0, 0, 0, 1, 0 ); // offsetL^-1
		composed.concatenate( t );

		assertArrayEquals( new long[] { 600, 0, 0 }, n4.canvasOffset() );
		assertArrayEquals( composed.getRowPackedCopy(), n4.levelTransform().getRowPackedCopy(), 1e-9 );
	}

	/**
	 * The chain reproduces the true geometry: for raw pixels at every level, (level canvas pixel) -&gt; level transform
	 * -&gt; calibration equals calibration * (x + sx z, y + sy z, z) of the corresponding raw level-0 position, for random
	 * shears of both signs in x, y and both, random sizes and levels.
	 */
	@Test
	public void chainReproducesTheTrueGeometry()
	{
		final Random rnd = new Random( 3478 );

		final double[][] factors = new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 1 }, { 32, 32, 2 }, { 64, 64, 4 }, { 2, 1, 1 }, { 4, 2, 2 }, { 8, 8, 8 }, { 3, 5, 2 } };

		for ( int run = 0; run < 500; ++run )
		{
			// x only, y only, both; both signs; also exactly on a half and whole numbers
			final int kind = run % 5;
			double sx = kind == 1 ? 0 : ( rnd.nextDouble() - 0.5 ) * 40;
			double sy = kind == 0 ? 0 : ( rnd.nextDouble() - 0.5 ) * 40;

			if ( kind == 3 )
			{
				sx = Math.round( sx * 2 ) / 2.0;
				sy = Math.round( sy * 2 ) / 2.0;
			}

			final long[] rawSize = new long[] { 20 + rnd.nextInt( 3000 ), 20 + rnd.nextInt( 3000 ), 1 + rnd.nextInt( 400 ) };
			final ShearGeometry g = new ShearGeometry( sx, sy, rawSize );

			final double[] calScale = new double[] { 1 + rnd.nextDouble(), 1 + rnd.nextDouble(), 1 + 9 * rnd.nextDouble() };
			final AffineTransform3D calibration = g.calibration( calScale[ 0 ], calScale[ 1 ], calScale[ 2 ] );

			final ShearGeometry.Level level0 = g.level0();

			for ( final double[] f : factors )
			{
				// the size of the level as the base loader reports it: rounded up or down
				final long[] size = new long[ 3 ];

				for ( int d = 0; d < 3; ++d )
					size[ d ] = Math.max( 1, rnd.nextBoolean() ? ( long ) Math.ceil( rawSize[ d ] / f[ d ] ) : ( long ) Math.floor( rawSize[ d ] / f[ d ] ) );

				final ShearGeometry.Level level = g.level( f, size );

				final AffineTransform3D rawToCanvas = level.rawToCanvas();
				final AffineTransform3D levelTransform = level.levelTransform();
				final AffineTransform3D rawLevelTransform = level.rawLevelTransform();
				final long[] canvasSize = level.canvasSize();

				// every level rounds on its own
				assertEquals( ShearGeometry.roundHalfAwayFromZero( sx * f[ 2 ] / f[ 0 ] ), level.integerShear( 0 ) );
				assertEquals( ShearGeometry.roundHalfAwayFromZero( sy * f[ 2 ] / f[ 1 ] ), level.integerShear( 1 ) );
				assertTrue( Math.abs( level.leftover()[ 0 ] ) <= 0.5 && Math.abs( level.leftover()[ 1 ] ) <= 0.5 );

				for ( int i = 0; i < 12; ++i )
				{
					// corners first, then random pixels
					final long[] p = new long[ 3 ];

					for ( int d = 0; d < 3; ++d )
						p[ d ] = i < 8 ? ( ( i >> d ) & 1 ) * ( size[ d ] - 1 ) : ( long ) ( rnd.nextDouble() * size[ d ] );

					final double[] raw = new double[] { p[ 0 ], p[ 1 ], p[ 2 ] };
					final double[] canvas = new double[ 3 ];

					rawToCanvas.apply( raw, canvas );

					// a whole pixel of the canvas, inside it, and shifted as the loader shifts the plane
					for ( int d = 0; d < 3; ++d )
					{
						assertEquals( Math.rint( canvas[ d ] ), canvas[ d ], 0 );
						assertTrue( canvas[ d ] >= 0 && canvas[ d ] <= canvasSize[ d ] - 1 );
					}

					assertEquals( p[ 0 ] + level.planeOffset( 0, p[ 2 ] ), canvas[ 0 ], 0 );
					assertEquals( p[ 1 ] + level.planeOffset( 1, p[ 2 ] ), canvas[ 1 ], 0 );

					final double[] back = new double[ 3 ];
					level.canvasToRaw().apply( canvas, back );
					assertArrayEquals( raw, back, 0 );

					// level canvas pixel -> level-0 canvas -> calibrated
					final double[] world = new double[ 3 ];
					levelTransform.apply( canvas, world );
					calibration.apply( world, world );

					// the raw level-0 position of the raw level pixel, and where it truly is
					final double[] raw0 = new double[ 3 ];
					rawLevelTransform.apply( raw, raw0 );

					final double[] expected = new double[] {
							calScale[ 0 ] * ( raw0[ 0 ] + sx * raw0[ 2 ] ),
							calScale[ 1 ] * ( raw0[ 1 ] + sy * raw0[ 2 ] ),
							calScale[ 2 ] * raw0[ 2 ] };

					for ( int d = 0; d < 3; ++d )
						assertEquals( expected[ d ], world[ d ], 1e-9 * ( 1 + Math.abs( expected[ d ] ) ), "shear (" + sx + ", " + sy + "), level " + Arrays.toString( f ) );

					// the same through the pixel frame of level 0
					final double[] deskewed = new double[ 3 ];
					levelTransform.apply( canvas, deskewed );
					g.canvasToTrue().apply( deskewed, deskewed );

					assertEquals( raw0[ 0 ] + sx * raw0[ 2 ], deskewed[ 0 ], 1e-9 * ( 1 + Math.abs( deskewed[ 0 ] ) ) );
					assertEquals( raw0[ 1 ] + sy * raw0[ 2 ], deskewed[ 1 ], 1e-9 * ( 1 + Math.abs( deskewed[ 1 ] ) ) );
					assertEquals( raw0[ 2 ], deskewed[ 2 ], 1e-9 * ( 1 + Math.abs( deskewed[ 2 ] ) ) );
				}

				// the canvas is tight: the first and the last plane touch its two ends
				for ( int d = 0; d < 2; ++d )
				{
					final long first = level.planeOffset( d, 0 ), last = level.planeOffset( d, size[ 2 ] - 1 );

					assertEquals( 0, Math.min( first, last ) );
					assertEquals( canvasSize[ d ] - size[ d ], Math.max( first, last ) );
				}
			}

			assertArrayEquals( new AffineTransform3D().getRowPackedCopy(), level0.levelTransform().getRowPackedCopy(), 0 );
		}
	}

	/**
	 * Sections 7.1 and 7.2: the extent is the whole raw box with the integer shear, the valid region the raw box with a
	 * border of |n_level| px on each sheared axis
	 */
	@Test
	public void extentAndValidRegion()
	{
		final ShearGeometry g = new ShearGeometry( SHEAR_A, -SHEAR_B, SIZE_A );

		for ( final double[] f : new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 32, 32, 2 } } )
		{
			final ShearGeometry.Level l = level( g, f );
			final long[] size = l.rawSize();
			final long nx = Math.abs( l.integerShear( 0 ) ), ny = Math.abs( l.integerShear( 1 ) );

			final Interval extent = l.rawBox();
			assertArrayEquals( new long[ 3 ], extent.minAsLongArray() );
			assertArrayEquals( new long[] { size[ 0 ] - 1, size[ 1 ] - 1, size[ 2 ] - 1 }, extent.maxAsLongArray() );

			final Interval valid = l.validRawBox();
			assertArrayEquals( new long[] { nx, ny, 0 }, valid.minAsLongArray() );
			assertArrayEquals( new long[] { size[ 0 ] - 1 - nx, size[ 1 ] - 1 - ny, size[ 2 ] - 1 }, valid.maxAsLongArray() );
			assertTrue( Intervals.contains( extent, valid ) );

			final Interval canvas = l.canvasBox();
			assertArrayEquals( new long[ 3 ], canvas.minAsLongArray() );
			assertArrayEquals( l.canvasSize(), canvas.dimensionsAsLongArray() );

			// inside the valid region the neighbours in z of a canvas pixel are data: canvas (X, Y, Z +- 1) is raw (x -+ nx, ...)
			final AffineTransform3D toRaw = l.canvasToRaw();
			final AffineTransform3D toCanvas = l.rawToCanvas();

			for ( final long[] corner : new long[][] { valid.minAsLongArray(), valid.maxAsLongArray() } )
				for ( final int dz : new int[] { -1, 1 } )
				{
					final double[] c = new double[ 3 ];
					toCanvas.apply( new double[] { corner[ 0 ], corner[ 1 ], size[ 2 ] / 2 }, c );
					c[ 2 ] += dz;
					toRaw.apply( c, c );

					assertTrue( c[ 0 ] >= 0 && c[ 0 ] <= size[ 0 ] - 1 && c[ 1 ] >= 0 && c[ 1 ] <= size[ 1 ] - 1 );
				}
		}

		// a level narrower than twice its integer shear has no valid region
		assertTrue( Intervals.isEmpty( new ShearGeometry( 14, 0, new long[] { 20, 20, 5 } ).level0().validRawBox() ) );
		assertFalse( Intervals.isEmpty( new ShearGeometry( 14, 0, new long[] { 29, 20, 5 } ).level0().validRawBox() ) );

		// no shear: the image box
		final ShearGeometry.Level plain = new ShearGeometry( 0, 0, SIZE_A ).level0();
		assertTrue( Intervals.equals( plain.rawBox(), plain.validRawBox() ) );
		assertTrue( Intervals.equals( plain.rawBox(), plain.canvasBox() ) );
		assertTrue( plain.isIdentity() );
	}

	@Test
	public void argumentsAndEquality()
	{
		assertThrows( IllegalArgumentException.class, () -> new ShearGeometry( Double.NaN, 0, SIZE_A ) );
		assertThrows( IllegalArgumentException.class, () -> new ShearGeometry( 1, Double.POSITIVE_INFINITY, SIZE_A ) );
		assertThrows( IllegalArgumentException.class, () -> new ShearGeometry( 1, 0, new long[] { 10, 10 } ) );
		assertThrows( IllegalArgumentException.class, () -> new ShearGeometry( 1, 0, new long[] { 10, 0, 10 } ) );
		assertThrows( IllegalArgumentException.class, () -> new ShearGeometry( 1, 0, SIZE_A ).level( new double[] { 2, 0, 1 }, SIZE_A ) );
		assertThrows( IllegalArgumentException.class, () -> new ShearGeometry( 1, 0, SIZE_A ).level( new double[] { 2, 2, 1 }, new long[] { 5, 5, 0 } ) );

		final ShearGeometry a = new ShearGeometry( SHEAR_A, 0, SIZE_A );

		assertEquals( a, new ShearGeometry( SHEAR_A, 0, SIZE_A.clone() ) );
		assertEquals( a.hashCode(), new ShearGeometry( SHEAR_A, 0, SIZE_A.clone() ).hashCode() );
		assertFalse( a.equals( new ShearGeometry( SHEAR_A, 0.1, SIZE_A ) ) );
		assertFalse( a.equals( new ShearGeometry( SHEAR_A, 0, SIZE_B ) ) );

		// the raw size is copied in and out
		final long[] size = SIZE_A.clone();
		final ShearGeometry g = new ShearGeometry( 1, 2, size );
		size[ 0 ] = 1;
		g.rawSize()[ 1 ] = 1;
		assertArrayEquals( SIZE_A, g.rawSize() );
		assertArrayEquals( new double[] { 1, 2 }, g.shear(), 0 );
		assertEquals( 1, g.shearX(), 0 );
		assertEquals( 2, g.shearY(), 0 );
	}
}
