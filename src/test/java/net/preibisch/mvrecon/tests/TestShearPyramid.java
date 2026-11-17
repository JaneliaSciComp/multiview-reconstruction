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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

import bdv.export.ExportMipmapInfo;
import bdv.export.ProposeMipmaps;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.FinalDimensions;
import net.preibisch.mvrecon.fiji.plugin.resave.Resave_HDF5;
import net.preibisch.mvrecon.fiji.plugin.resave.ShearPyramid;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;

/**
 * The resolution levels of a resave with sheared (stage-scanned) views ({@link ShearPyramid}, section 6.1 of the
 * design): z joins late, one common schedule for all views with the latest z join, the stop rule, the check of
 * entered factors; and that nothing changes without sheared views. The examples are View_A, View_B and View_C of the
 * Shroff data (section 3.3).
 */
public class TestShearPyramid
{
	static final long[] SIZE_A = new long[] { 2048, 1024, 201 };
	static final double[] VOXEL_A = new double[] { 0.0618, 0.1236, 0.549 };
	static final double SHEAR_A = 13.52;

	static final long[] SIZE_B = new long[] { 1408, 704, 201 };
	static final double[] VOXEL_B = new double[] { 0.0881, 0.1762, 0.836 };
	static final double SHEAR_B = 6.23;

	static final long[] SIZE_C = new long[] { 1024, 2048, 121 };
	static final double[] VOXEL_C = new double[] { 0.1068947, 0.05344735, 0.5 };

	/** a view setup as it is after the shear resave: the shear on it, its size the canvas (shear null = not sheared) */
	static ViewSetup setup( final List< ViewSetup > others, final int id, final long[] rawSize, final double[] voxelSize, final double[] shear )
	{
		final ViewSetup setup = new ViewSetup( id, "setup " + id, new FinalDimensions( rawSize ), new FinalVoxelDimensions( "um", voxelSize ), new Tile( id ), new Channel( 0 ), new Angle( id ), new Illumination( 0 ) );

		if ( shear != null )
			setup.setSize( new FinalDimensions( Shear.assign( others, setup, shear[ 0 ], shear[ 1 ], rawSize ).geometry().level0().canvasSize() ) );

		others.add( setup );

		return setup;
	}

	static int[][] factors( final Map< Integer, ExportMipmapInfo > mipmaps, final int setupId )
	{
		return mipmaps.get( setupId ).getExportResolutions();
	}

	static void assertFactors( final int[][] expected, final int[][] actual )
	{
		assertEquals( ProposeMipmaps.getArrayString( expected ), ProposeMipmaps.getArrayString( actual ) );
	}

	/** every z step of the schedule keeps the rule for the shear, and no earlier z step would have */
	static void assertRule( final int[][] factors, final double sx, final double sy )
	{
		final ShearGeometry g = new ShearGeometry( sx, sy, new long[] { 10, 10, 10 } );

		for ( int l = 1; l < factors.length; ++l )
		{
			// a step halves an axis or leaves it
			for ( int d = 0; d < 3; ++d )
				assertTrue( factors[ l ][ d ] == factors[ l - 1 ][ d ] || factors[ l ][ d ] == 2 * factors[ l - 1 ][ d ], ProposeMipmaps.getArrayString( factors ) );

			if ( factors[ l ][ 2 ] > factors[ l - 1 ][ 2 ] )
				assertTrue( g.mayHalveZ( factors[ l - 1 ][ 2 ], factors[ l ][ 0 ], factors[ l ][ 1 ] ), "level " + l + " of " + ProposeMipmaps.getArrayString( factors ) );
		}
	}

	/**
	 * View_A and View_B as they are (201 planes): BigDataViewer's stop rule ends both at (8,8,1), before z could join
	 * (section 1 of the design: "with the default pyramid its levels stop at (8,8,1)")
	 */
	@Test
	public void viewAAndViewB()
	{
		final int[][] expected = new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 } };

		final List< ViewSetup > a = new ArrayList<>();
		setup( a, 0, SIZE_A, VOXEL_A, new double[] { SHEAR_A, 0 } );
		assertFactors( expected, factors( ShearPyramid.proposeMipmaps( a ), 0 ) );

		final List< ViewSetup > b = new ArrayList<>();
		setup( b, 0, SIZE_B, VOXEL_B, new double[] { SHEAR_B, 0 } );
		assertFactors( expected, factors( ShearPyramid.proposeMipmaps( b ), 0 ) );

		// the raw size counts, not the size of the view setup (the canvas, 4848 px wide for View_A)
		assertArrayEquals( new long[] { 4848, 1024, 201 }, a.get( 0 ).getSize().dimensionsAsLongArray() );
		assertArrayEquals( SIZE_A, ShearPyramid.rawSize( a.get( 0 ) ) );

		// and the same with the low-level function
		assertFactors( expected, ShearPyramid.proposeFactors( SIZE_A, VOXEL_A, Collections.singletonList( new double[] { SHEAR_A, 0 } ), ShearPyramid.defaultMinLateralSize ) );
		assertFactors( expected, ShearPyramid.proposeFactors( SIZE_B, VOXEL_B, Collections.singletonList( new double[] { SHEAR_B, 0 } ), ShearPyramid.defaultMinLateralSize ) );
	}

	/**
	 * Longer scans of View_A and View_B, where z has to join: late, when the planes a step averages are at most half a
	 * pixel apart at the new level (13.52 / 32 = 0.42 px for View_A, 6.23 / 16 = 0.39 px for View_B), and then with
	 * every step. View_A's pixels are twice as large in y as in x, so BigDataViewer's proposal continues with x alone
	 * where the design's text has (32,32,2): the rule is what counts.
	 */
	@Test
	public void lateZJoin()
	{
		final long[] longA = new long[] { 2048, 1024, 2000 };
		final long[] longB = new long[] { 1408, 704, 2000 };

		final List< ViewSetup > a = new ArrayList<>();
		setup( a, 0, longA, VOXEL_A, new double[] { SHEAR_A, 0 } );
		final int[][] factorsA = factors( ShearPyramid.proposeMipmaps( a ), 0 );

		assertFactors( new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 1 }, { 32, 16, 2 }, { 64, 32, 4 } }, factorsA );
		assertRule( factorsA, SHEAR_A, 0 );

		// the negative shear and a shear along y behave the same
		final List< ViewSetup > aNegative = new ArrayList<>();
		setup( aNegative, 0, longA, VOXEL_A, new double[] { -SHEAR_A, 0 } );
		assertFactors( factorsA, factors( ShearPyramid.proposeMipmaps( aNegative ), 0 ) );

		final List< ViewSetup > b = new ArrayList<>();
		setup( b, 0, longB, VOXEL_B, new double[] { SHEAR_B, 0 } );
		final int[][] factorsB = factors( ShearPyramid.proposeMipmaps( b ), 0 );

		// 6.23 / 16 = 0.39: one level earlier than View_A; (32,32,4) would leave 22 px in y
		assertFactors( new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 2 } }, factorsB );
		assertRule( factorsB, SHEAR_B, 0 );

		// equal pixels in x and y: the schedule of the design's text, (32,32,2) after (16,16,1)
		final int[][] isotropic = ShearPyramid.proposeFactors( new long[] { 2048, 2048, 2000 }, new double[] { 0.0618, 0.0618, 0.549 }, Collections.singletonList( new double[] { SHEAR_A, 0 } ), 32 );
		assertFactors( new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 1 }, { 32, 32, 2 }, { 64, 64, 4 } }, isotropic );

		// a shear in both axes: both have to allow the step
		final int[][] both = ShearPyramid.proposeFactors( new long[] { 2048, 2048, 2000 }, new double[] { 0.0618, 0.0618, 0.549 }, Collections.singletonList( new double[] { 3, -13.52 } ), 32 );
		assertFactors( isotropic, both );
		assertRule( both, 3, -13.52 );

		// without the shear z would have joined two levels earlier
		final int[][] unsheared = ShearPyramid.proposeFactors( new long[] { 2048, 2048, 2000 }, new double[] { 0.0618, 0.0618, 0.549 }, Collections.emptyList(), 0 );
		assertArrayEquals( new int[] { 16, 16, 2 }, unsheared[ 4 ] );
	}

	/**
	 * A mixed set (View_A, View_B and the unsheared View_C, 2000 planes each): one schedule for all, valid for every
	 * sheared view, with the latest z join among them (View_A's)
	 */
	@Test
	public void commonSchedule()
	{
		final List< ViewSetup > setups = new ArrayList<>();
		setup( setups, 3, new long[] { 1024, 2048, 2000 }, VOXEL_C, null );
		setup( setups, 7, new long[] { 1408, 704, 2000 }, VOXEL_B, new double[] { SHEAR_B, 0 } );
		setup( setups, 5, new long[] { 2048, 1024, 2000 }, VOXEL_A, new double[] { SHEAR_A, 0 } );

		final Map< Integer, ExportMipmapInfo > mipmaps = ShearPyramid.proposeMipmaps( setups );

		// one schedule for all (what the writer and the dialog take, whichever view setup they ask for)
		assertEquals( 3, mipmaps.size() );
		assertSame( mipmaps.get( 3 ), mipmaps.get( 5 ) );
		assertSame( mipmaps.get( 3 ), mipmaps.get( 7 ) );

		final int[][] common = factors( mipmaps, 3 );
		assertEquals( common.length, mipmaps.get( 3 ).getSubdivisions().length );

		// valid for both sheared views
		assertRule( common, SHEAR_A, 0 );
		assertRule( common, SHEAR_B, 0 );
		assertNull( ShearPyramid.check( common, setups ) );

		// View_B alone joins at (16,16,2); together with View_A not before the x factor 32
		final int[] firstZ = Arrays.stream( common ).filter( f -> f[ 2 ] > 1 ).findFirst().get();
		assertTrue( firstZ[ 0 ] >= 32, ProposeMipmaps.getArrayString( common ) );

		final List< ViewSetup > onlyB = new ArrayList<>();
		setup( onlyB, 7, new long[] { 1408, 704, 2000 }, VOXEL_B, new double[] { SHEAR_B, 0 } );
		assertArrayEquals( new int[] { 16, 16, 2 }, Arrays.stream( factors( ShearPyramid.proposeMipmaps( onlyB ), 7 ) ).filter( f -> f[ 2 ] > 1 ).findFirst().get() );

		// it is the longest of the schedules of the three view setups, z held back by View_A in each of them
		final List< double[] > shears = Arrays.asList( new double[] { SHEAR_B, 0 }, new double[] { SHEAR_A, 0 } );
		int longest = 0;
		for ( final ViewSetup setup : setups )
			longest = Math.max( longest, ShearPyramid.proposeFactors( ShearPyramid.rawSize( setup ), setup.getVoxelSize().dimensionsAsDoubleArray(), shears, 32 ).length );
		assertEquals( longest, common.length );

		// the unsheared View_C alone gets what it always got
		final List< ViewSetup > onlyC = new ArrayList<>();
		setup( onlyC, 3, new long[] { 1024, 2048, 2000 }, VOXEL_C, null );
		assertFactors( ProposeMipmaps.proposeMipmaps( onlyC.get( 0 ) ).getExportResolutions(), factors( ShearPyramid.proposeMipmaps( onlyC ), 3 ) );

		// the Shroff views as they are: (1,1,1) ... (8,8,1) for all three
		final List< ViewSetup > shroff = new ArrayList<>();
		setup( shroff, 0, SIZE_A, VOXEL_A, new double[] { SHEAR_A, 0 } );
		setup( shroff, 1, SIZE_B, VOXEL_B, new double[] { SHEAR_B, 0 } );
		setup( shroff, 2, SIZE_C, VOXEL_C, null );
		assertFactors( new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 } }, factors( ShearPyramid.proposeMipmaps( shroff ), 2 ) );

		// a view with few planes next to a long scan: no level that leaves it without a plane
		final List< ViewSetup > thin = new ArrayList<>();
		setup( thin, 0, new long[] { 2048, 2048, 4000 }, new double[] { 1, 1, 1 }, new double[] { 1.5, 0 } );
		setup( thin, 1, new long[] { 2048, 2048, 3 }, new double[] { 1, 1, 1 }, null );
		final int[][] thinFactors = factors( ShearPyramid.proposeMipmaps( thin ), 0 );
		assertTrue( thinFactors[ thinFactors.length - 1 ][ 2 ] <= 2, ProposeMipmaps.getArrayString( thinFactors ) );
		assertTrue( thinFactors.length >= 3, ProposeMipmaps.getArrayString( thinFactors ) );
	}

	/**
	 * The stop rule: BigDataViewer's (no side longer than 256 px), or earlier, before a level with fewer than 32 px in
	 * x or y. A 2048 x 2048 x 10,000 scan with View_A's shear ends at 32 x 64 x 2500 instead of 2 x 4 x 156.
	 */
	@Test
	public void stopRule()
	{
		assertEquals( 32, ShearPyramid.defaultMinLateralSize );

		final long[] size = new long[] { 2048, 2048, 10000 };
		final List< double[] > shear = Collections.singletonList( new double[] { SHEAR_A, 0 } );

		final List< ViewSetup > setups = new ArrayList<>();
		setup( setups, 0, size, VOXEL_A, new double[] { SHEAR_A, 0 } );
		final int[][] factors = factors( ShearPyramid.proposeMipmaps( setups ), 0 );

		assertFactors( new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 1 }, { 32, 16, 2 }, { 64, 32, 4 } }, factors );
		assertFactors( factors, ShearPyramid.proposeFactors( size, VOXEL_A, shear, 32 ) );

		// only BigDataViewer's rule: down to 2 x 4 pixels
		final int[][] bdvRule = ShearPyramid.proposeFactors( size, VOXEL_A, shear, 0 );
		assertArrayEquals( new int[] { 1024, 512, 64 }, bdvRule[ bdvRule.length - 1 ] );
		assertRule( bdvRule, SHEAR_A, 0 );

		// the limit as a parameter
		assertArrayEquals( new int[] { 32, 16, 2 }, ShearPyramid.proposeFactors( size, VOXEL_A, shear, 64 )[ 5 ] );
		assertEquals( 6, ShearPyramid.proposeFactors( size, VOXEL_A, shear, 64 ).length );
		assertFactors( factors, factors( ShearPyramid.proposeMipmaps( setups, 32 ), 0 ) );
		assertEquals( 6, factors( ShearPyramid.proposeMipmaps( setups, 64 ), 0 ).length );

		// no level has fewer than 32 px in x or y, for any size
		final Random rnd = new Random( 35 );

		for ( int i = 0; i < 200; ++i )
		{
			final long[] s = new long[] { 40 + rnd.nextInt( 4000 ), 40 + rnd.nextInt( 4000 ), 1 + rnd.nextInt( 20000 ) };
			final double[] v = new double[] { 0.05 + rnd.nextDouble(), 0.05 + rnd.nextDouble(), 0.05 + 3 * rnd.nextDouble() };
			final double[] sh = new double[] { 30 * ( rnd.nextDouble() - 0.5 ), rnd.nextBoolean() ? 0 : 30 * ( rnd.nextDouble() - 0.5 ) };

			final int[][] f = ShearPyramid.proposeFactors( s, v, Collections.singletonList( sh ), 32 );

			assertArrayEquals( new int[] { 1, 1, 1 }, f[ 0 ] );
			assertRule( f, sh[ 0 ], sh[ 1 ] );

			for ( int l = 1; l < f.length; ++l )
				assertTrue( s[ 0 ] / f[ l ][ 0 ] >= 32 && s[ 1 ] / f[ l ][ 1 ] >= 32, Arrays.toString( s ) + " " + ProposeMipmaps.getArrayString( f ) );

			// it ends as BigDataViewer's rule ends it, or because the next level would be too small in x or y
			final int[] last = f[ f.length - 1 ];
			final boolean bdvStop = Math.max( Math.max( s[ 0 ] / last[ 0 ], s[ 1 ] / last[ 1 ] ), Math.max( 1, s[ 2 ] / last[ 2 ] ) ) <= ShearPyramid.MAX_SIZE;
			assertTrue( bdvStop || s[ 0 ] / last[ 0 ] < 64 || s[ 1 ] / last[ 1 ] < 64, Arrays.toString( s ) + " " + ProposeMipmaps.getArrayString( f ) );
		}
	}

	/**
	 * Without sheared view setups the proposal is exactly what it was: {@code Resave_HDF5.proposeMipmaps}, factors and
	 * block sizes, per view setup. And the loop that proposes for sheared sets is BigDataViewer's when there is no
	 * shear and no limit for x and y.
	 */
	@Test
	public void unshearedUnchanged()
	{
		final Random rnd = new Random( 7 );
		final List< ViewSetup > setups = new ArrayList<>();

		setup( setups, 0, SIZE_C, VOXEL_C, null );
		setup( setups, 1, SIZE_A, VOXEL_A, null );
		setup( setups, 2, new long[] { 2048, 2048, 10000 }, VOXEL_A, null );
		setup( setups, 3, new long[] { 512, 512, 1 }, new double[] { 1, 1, 1 }, null );
		setup( setups, 4, new long[] { 300, 200, 100 }, new double[] { 5, 5, 1 }, null );

		for ( int i = 5; i < 60; ++i )
			setup( setups, i,
					new long[] { 1 + rnd.nextInt( 5000 ), 1 + rnd.nextInt( 5000 ), 1 + rnd.nextInt( rnd.nextBoolean() ? 3 : 3000 ) },
					new double[] { 0.05 + rnd.nextDouble(), 0.05 + rnd.nextDouble(), 0.05 + 3 * rnd.nextDouble() }, null );

		final Map< Integer, ExportMipmapInfo > expected = Resave_HDF5.proposeMipmaps( setups );
		final Map< Integer, ExportMipmapInfo > actual = ShearPyramid.proposeMipmaps( setups );

		assertEquals( expected.keySet(), actual.keySet() );

		for ( final ViewSetup setup : setups )
		{
			assertTrue( Arrays.deepEquals( expected.get( setup.getId() ).getExportResolutions(), actual.get( setup.getId() ).getExportResolutions() ) );
			assertTrue( Arrays.deepEquals( expected.get( setup.getId() ).getSubdivisions(), actual.get( setup.getId() ).getSubdivisions() ) );

			// the same loop
			assertFactors(
					ProposeMipmaps.proposeMipmaps( setup ).getExportResolutions(),
					ShearPyramid.proposeFactors( setup.getSize().dimensionsAsLongArray(), setup.getVoxelSize().dimensionsAsDoubleArray(), Collections.emptyList(), 0 ) );
		}

		// user-entered factors are never refused without sheared view setups
		assertNull( ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 2, 2, 2 }, { 4, 4, 16 } }, setups ) );
		assertNull( ShearPyramid.check( null, setups ) );
	}

	/**
	 * Entered factors: a level that averages planes of a sheared view setup that are more than half a pixel apart at
	 * that level is refused, with a message that names the level and the view setup
	 */
	@Test
	public void refusedLevels()
	{
		final List< ViewSetup > setups = new ArrayList<>();
		setup( setups, 2, SIZE_C, VOXEL_C, null );
		setup( setups, 4, SIZE_B, VOXEL_B, new double[] { SHEAR_B, 0 } );
		setup( setups, 9, SIZE_A, VOXEL_A, new double[] { SHEAR_A, 0 } );

		// the proposal is fine, and so is the design's schedule for View_A
		assertNull( ShearPyramid.check( factors( ShearPyramid.proposeMipmaps( setups ), 2 ), setups ) );
		assertNull( ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 1 }, { 32, 32, 2 }, { 64, 64, 4 }, { 128, 128, 8 } }, setups ) );

		// BigDataViewer's schedule for an isotropic stack: (2,2,2) averages planes 13.52 / 2 = 6.76 px apart for View_A
		// (and 3.1 px for View_B: the view setup with the smallest id that breaks the rule is named)
		String message = ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 2, 2, 2 }, { 4, 4, 4 } }, setups );
		assertNotNull( message );
		assertTrue( message.contains( "{2,2,2}" ) && message.contains( "level 1" ), message );
		assertTrue( message.contains( "view setup 4" ) && message.contains( "6.23" ), message );
		assertFalse( message.contains( "view setup 9" ), message );

		// fine for View_B (6.23 / 16 = 0.39), not for View_A (13.52 / 16 = 0.845)
		message = ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 2 } }, setups );
		assertNotNull( message );
		assertTrue( message.contains( "{16,16,2}" ) && message.contains( "level 4" ), message );
		assertTrue( message.contains( "view setup 9" ) && message.contains( "13.52" ) && message.contains( "0.845" ), message );
		assertTrue( message.contains( "in x" ), message );

		assertNull( ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 1 }, { 16, 16, 2 } }, setups.subList( 0, 2 ) ) );

		// the second z step is too early: 13.52 * 2 / 32 = 0.845
		message = ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 32, 32, 2 }, { 32, 32, 4 } }, setups );
		assertNotNull( message );
		assertTrue( message.contains( "{32,32,4}" ) && message.contains( "level 2" ) && message.contains( "view setup 9" ), message );

		// a step that takes four planes at once: the outermost are three raw planes apart, 13.52 * 3 / 64 = 0.63
		message = ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 64, 64, 4 } }, setups );
		assertNotNull( message );
		assertTrue( message.contains( "{64,64,4}" ) && message.contains( "view setup 9" ), message );
		assertNull( ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 128, 128, 4 } }, setups ) );

		// exactly half a pixel is allowed (as ShearGeometry.mayHalveZ)
		final List< ViewSetup > four = new ArrayList<>();
		setup( four, 0, SIZE_A, VOXEL_A, new double[] { 0, -4 } );
		assertNull( ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 8, 8, 2 } }, four ) );
		message = ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 8, 4, 2 } }, four );
		assertNotNull( message );
		assertTrue( message.contains( "in y" ) && message.contains( "view setup 0" ), message );

		// levels that only downsample x and y are always fine
		assertNull( ShearPyramid.check( new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 2, 1 }, { 64, 64, 1 } }, setups ) );
	}
}
