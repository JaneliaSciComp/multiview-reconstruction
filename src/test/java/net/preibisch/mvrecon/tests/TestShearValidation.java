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
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ij.Macro;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.realtransform.AffineGet;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.volatiles.VolatileUnsignedShortType;
import net.preibisch.mvrecon.fiji.plugin.Specify_Shear;
import net.preibisch.mvrecon.fiji.plugin.Validate_Shear;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerSetupImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.CorrespondingInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointFilter;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointFilter.Axis;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPointLists;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunction;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearValidation;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearValidation.Measured;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearValidation.ReRounded;
import net.preibisch.mvrecon.fiji.spimdata.shear.ViewCalibration;
import net.preibisch.mvrecon.process.interestpointdetection.InterestPointTools;

/**
 * Re-validating the integer shears ({@link ShearValidation}): the check, and the re-round with everything it converts,
 * on the dataset of {@link TestShearLoader} (raw stacks of 40 x 30 x 12 px in which every pixel identifies itself, the
 * levels (1,1,1), (2,2,1), (4,4,1), (8,8,2), two timepoints, calibration 1, 2, 5).
 */
public class TestShearValidation
{
	@TempDir
	Path tempDir;

	static final String LABEL = "beads", FILTERED = "beads_r0.5";

	/**
	 * the view setups: 0 to 6 are sheared with the nominal shear 3.4 (integer shear 3, leftover 0.4), 3 also in y; 2 is
	 * not sheared
	 */
	static final double[][] SHEARS = new double[][] { { 3.4, 0 }, { 3.4, 0 }, null, { -3.4, 6.23 }, { 3.4, 0 }, { 3.4, 0 }, { 3.4, 0 }, { 3.4, 0 } };

	/** a shear of the x axis against z in calibrated units, on top of the calibration: changes the true shear of a view by delta px per plane */
	static void addShear( final SpimData2 data, final int setup, final double delta )
	{
		for ( final int tp : TestShearLoader.TIMEPOINTS )
		{
			final ViewRegistration r = data.getViewRegistrations().getViewRegistration( tp, setup );
			final AffineGet calibration = r.getTransformList().get( r.getTransformList().size() - 1 ).asAffine3D();

			// D * Sz( delta ) * D^-1
			final AffineTransform3D shear = new AffineTransform3D();
			shear.set( delta * calibration.get( 0, 0 ) / calibration.get( 2, 2 ), 0, 2 );

			// and something that says nothing about the shear: a rotation, a uniform scaling and a translation
			final AffineTransform3D rigid = new AffineTransform3D();
			rigid.rotate( 0, 0.3 + 0.1 * tp );
			rigid.rotate( 2, -0.7 );
			rigid.scale( 1.5 );
			rigid.translate( 10, -20, 30 + tp );

			r.preconcatenateTransform( new ViewTransformAffine( "shear correction", shear ) );
			r.preconcatenateTransform( new ViewTransformAffine( "registration", rigid ) );
			r.updateModel();
		}
	}

	static AffineTransform3D model( final SpimData2 data, final ViewId view )
	{
		final ViewRegistration r = data.getViewRegistrations().getViewRegistration( view );
		r.updateModel();

		return r.getModel().copy();
	}

	@SuppressWarnings( "unchecked" )
	static ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > setupLoader( final SpimData2 data, final int setup )
	{
		return ( ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > ) TestShearLoader.loader( data ).getSetupImgLoader( setup );
	}

	/**
	 * The world positions of raw pixels of a view, of every level its loader serves: by "factors of the level: raw pixel"
	 */
	static Map< String, double[] > worldOfRawPixels( final SpimData2 data, final ViewId view )
	{
		final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = setupLoader( data, view.getViewSetupId() );
		final AffineTransform3D model = model( data, view );
		final TreeMap< String, double[] > world = new TreeMap<>();

		for ( int l = 0; l < sil.numMipmapLevels(); ++l )
		{
			final ShearGeometry.Level g = sil.getLevelGeometry( l );
			final long[] size = g.rawSize();

			// raw level pixel -> canvas of the level -> canvas of level 0 -> world
			final AffineTransform3D t = model.copy();
			t.concatenate( sil.getMipmapTransforms()[ l ] );
			t.concatenate( g.rawToCanvas() );

			for ( final long[] p : new long[][] { { 0, 0, 0 }, { size[ 0 ] - 1, 0, 0 }, { 0, size[ 1 ] - 1, size[ 2 ] - 1 }, { size[ 0 ] - 1, size[ 1 ] - 1, size[ 2 ] - 1 }, { size[ 0 ] / 2, size[ 1 ] / 3, size[ 2 ] / 2 } } )
			{
				final double[] w = new double[ 3 ];
				t.apply( new double[] { p[ 0 ], p[ 1 ], p[ 2 ] }, w );
				world.put( Arrays.toString( sil.getMipmapResolutions()[ l ] ) + ": " + Arrays.toString( p ), w );
			}
		}

		return world;
	}

	/** raw pixels are where they were, at every level that is served before and after */
	static void assertSameWorld( final Map< String, double[] > before, final Map< String, double[] > after, final double tolerance )
	{
		int compared = 0;

		for ( final Map.Entry< String, double[] > e : before.entrySet() )
		{
			if ( !after.containsKey( e.getKey() ) )
				continue;

			assertArrayEquals( e.getValue(), after.get( e.getKey() ), tolerance, e.getKey() );
			++compared;
		}

		// level 0 at least
		assertTrue( compared >= 5 );
		assertTrue( before.keySet().stream().anyMatch( k -> k.startsWith( "[1.0, 1.0, 1.0]" ) && after.containsKey( k ) ) );
	}

	/** interest points with attributes for a view, a filtered label of them, and a PSF */
	static void addContent( final SpimData2 data, final ViewId view )
	{
		final Random rnd = new Random( 17 * view.getViewSetupId() + view.getTimePointId() );
		final long[] size = data.getSequenceDescription().getViewSetups().get( view.getViewSetupId() ).getSize().dimensionsAsLongArray();
		final ArrayList< InterestPoint > points = new ArrayList<>();

		for ( int i = 0; i < 25; ++i )
			points.add( new InterestPoint( 3 * i + 1, new double[] { rnd.nextDouble() * ( size[ 0 ] - 1 ), rnd.nextDouble() * ( size[ 1 ] - 1 ), rnd.nextDouble() * ( size[ 2 ] - 1 ) }, rnd.nextFloat(), 1.5f + rnd.nextFloat(), 100 * rnd.nextFloat() ) );

		final InterestPoints list = InterestPoints.newInstance( data.getBasePathURI(), view, LABEL );
		list.setInterestPoints( points );
		list.setCorrespondingInterestPoints( new ArrayList<>() );
		list.setParameters( "DOG s=1.8 t=0.008 downsampleX=1 downsampleY=1 downsampleZ=1" );

		data.getViewInterestPoints().getViewInterestPointLists( view ).addInterestPointList( LABEL, list );

		assertTrue( InterestPointTools.addFilteredInterestPoints( data, FILTERED, LABEL, InterestPointFilter.of( Axis.RESPONSE, 0.5, Double.NaN ), Collections.singletonList( view ) ) );

		data.getPointSpreadFunctions().addPSF( view, new PointSpreadFunction( data, view, ArrayImgs.floats( 3, 3, 3 ) ) );
	}

	/** correspondences between the first n points of the label of two views, in both lists */
	static void addCorrespondences( final SpimData2 data, final ViewId a, final ViewId b, final int n )
	{
		for ( final ViewId[] pair : new ViewId[][] { { a, b }, { b, a } } )
		{
			final InterestPoints list = data.getViewInterestPoints().getViewInterestPointLists( pair[ 0 ] ).getInterestPointList( LABEL );
			final ArrayList< CorrespondingInterestPoints > correspondences = new ArrayList<>( list.getCorrespondingInterestPointsCopy() );

			for ( int i = 0; i < n; ++i )
				correspondences.add( new CorrespondingInterestPoints( 3 * i + 1, pair[ 1 ], LABEL, 3 * i + 1 ) );

			list.setCorrespondingInterestPoints( correspondences );
		}
	}

	static InterestPoints list( final SpimData2 data, final ViewId view, final String label )
	{
		final ViewInterestPointLists lists = data.getViewInterestPoints().getViewInterestPoints().get( view );

		return lists == null ? null : lists.getInterestPointList( label );
	}

	/** the world positions of the points of a label of a view, by id */
	static Map< Integer, double[] > worldOfPoints( final SpimData2 data, final ViewId view, final String label )
	{
		final AffineTransform3D model = model( data, view );
		final TreeMap< Integer, double[] > world = new TreeMap<>();

		for ( final InterestPoint p : list( data, view, label ).getInterestPointsCopy().values() )
		{
			final double[] w = new double[ 3 ];
			model.apply( p.getL(), w );
			world.put( p.getId(), w );
		}

		return world;
	}

	static String correspondences( final SpimData2 data, final ViewId view, final String label )
	{
		final ArrayList< String > all = new ArrayList<>();

		for ( final CorrespondingInterestPoints c : list( data, view, label ).getCorrespondingInterestPointsCopy() )
			all.add( c.getDetectionId() + ">" + c.getCorrespondingViewId().getTimePointId() + "," + c.getCorrespondingViewId().getViewSetupId() + "/" + c.getCorrespodingLabel() + ":" + c.getCorrespondingDetectionId() );

		Collections.sort( all );

		return all.toString();
	}

	static double[] leftover( final SpimData2 data, final int tp, final int setup )
	{
		return ShearValidation.measure( data, new ViewId( tp, setup ) ).leftover;
	}

	/**
	 * The leftover that a transform implies: only its linear part counts, and neither the position, the orientation, a
	 * uniform scaling, a mirror nor the scaling of the axes changes it; it does not depend on how the list of
	 * transforms is built.
	 */
	@Test
	public void leftoverOfATransform()
	{
		final Random rnd = new Random( 3 );

		for ( int i = 0; i < 200; ++i )
		{
			final double lx = 6 * rnd.nextDouble() - 3, ly = 6 * rnd.nextDouble() - 3;

			// the leftover, the scaling of the axes, then anything rigid
			final AffineTransform3D shear = new AffineTransform3D();
			shear.set( 1, 0, lx, -17, 0, 1, ly, 4, 0, 0, 1, 0 );

			final AffineTransform3D scaling = new AffineTransform3D();
			scaling.set( 0.5 + rnd.nextDouble(), 0, 0, 0, 0, 0.5 + 3 * rnd.nextDouble(), 0, 0, 0, 0, ( i % 3 == 0 ? -1 : 1 ) * ( 1 + 8 * rnd.nextDouble() ), 0 );

			final AffineTransform3D rigid = new AffineTransform3D();
			rigid.rotate( 0, 7 * rnd.nextDouble() );
			rigid.rotate( 1, 7 * rnd.nextDouble() );
			rigid.rotate( 2, 7 * rnd.nextDouble() );
			rigid.scale( 0.2 + 3 * rnd.nextDouble() );
			rigid.translate( 100 * rnd.nextDouble(), -50, 3 );

			final AffineTransform3D model = rigid.copy();
			model.concatenate( scaling );
			model.concatenate( shear );

			assertArrayEquals( new double[] { lx, ly }, ShearValidation.leftover( model ), 1e-9 );

			// as a list of transforms, in two ways
			final ViewRegistration a = new ViewRegistration( 0, 0 );
			a.preconcatenateTransform( new ViewTransformAffine( "calibration", shear ) );
			a.preconcatenateTransform( new ViewTransformAffine( "scaling", scaling ) );
			a.preconcatenateTransform( new ViewTransformAffine( "rigid", rigid ) );

			final AffineTransform3D calibration = scaling.copy();
			calibration.concatenate( shear );

			final ViewRegistration b = new ViewRegistration( 0, 0 );
			b.preconcatenateTransform( new ViewTransformAffine( "calibration", calibration ) );
			b.preconcatenateTransform( new ViewTransformAffine( "rigid", rigid ) );

			assertArrayEquals( new double[] { lx, ly }, ShearValidation.leftover( ShearValidation.model( a ) ), 1e-9 );
			assertArrayEquals( ShearValidation.leftover( ShearValidation.model( a ) ), ShearValidation.leftover( ShearValidation.model( b ) ), 1e-9 );
			assertArrayEquals( model.getRowPackedCopy(), ShearValidation.model( b ).getRowPackedCopy(), 1e-9 );
		}

		// no shear
		assertArrayEquals( new double[] { 0, 0 }, ShearValidation.leftover( new AffineTransform3D() ), 0 );
	}

	/**
	 * The check: the leftover of a freshly defined view is the one of its nominal shear; a registration that changes
	 * the shear shows up; views above the limit are reported, also by the short form for after a registration
	 */
	@Test
	public void check() throws Exception
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, SHEARS );
		final List< ViewId > all = new ArrayList<>( data.getSequenceDescription().getViewDescriptions().keySet() );

		// as defined: the leftover of the calibration, nothing above the limit; the unsheared view setup is not part of it
		List< Measured > measured = ShearValidation.check( data, all );

		assertEquals( 2 * 7, measured.size() );

		for ( final Measured m : measured )
		{
			final double[] shear = SHEARS[ m.view.getViewSetupId() ];
			final ShearGeometry g = new ShearGeometry( shear[ 0 ], shear[ 1 ], TestShearLoader.RAW );

			assertArrayEquals( shear, m.nominalShear, 0 );
			assertArrayEquals( g.level0().integerShear(), m.integerShear );
			assertArrayEquals( g.leftover(), m.leftover, 1e-12 );
			assertArrayEquals( shear, m.trueShear(), 1e-12 );
			assertFalse( m.exceeds( ShearValidation.defaultMaxLeftover ) );
		}

		assertNull( ShearValidation.measure( data, new ViewId( 0, 2 ) ) );
		assertEquals( 0, ShearValidation.checkAfterRegistration( data, all ) );
		assertEquals( Arrays.asList( 0, 1, 3, 4, 5, 6, 7 ), ShearValidation.shearedSetups( data, null ) );
		assertEquals( Arrays.asList( 1, 3 ), ShearValidation.shearedSetups( data, Arrays.asList( new ViewId( 1, 3 ), new ViewId( 0, 2 ), new ViewId( 0, 1 ) ) ) );

		// registrations that found other shears: 2.1 (leftover -0.9, below the limit) and -3.4 (the wrong sign: -6.4)
		addShear( data, 4, -1.3 );
		addShear( data, 5, -6.8 );

		assertArrayEquals( new double[] { -0.9, 0 }, leftover( data, 0, 4 ), 1e-9 );
		assertArrayEquals( new double[] { -0.9, 0 }, leftover( data, 1, 4 ), 1e-9 );
		assertArrayEquals( new double[] { -6.4, 0 }, leftover( data, 1, 5 ), 1e-9 );
		assertArrayEquals( new double[] { 2.1, 0 }, ShearValidation.trueShear( data, 4 ), 1e-9 );
		assertArrayEquals( new double[] { -3.4, 0 }, ShearValidation.trueShear( data, 5 ), 1e-9 );
		assertNull( ShearValidation.trueShear( data, 2 ) );

		measured = ShearValidation.check( data, all, 1.0, false );

		assertEquals( Arrays.asList( 5 ), ShearValidation.setupsAbove( measured, 1.0 ) );
		assertEquals( Arrays.asList( 4, 5 ), ShearValidation.setupsAbove( measured, 0.8 ) );
		assertEquals( 2, ShearValidation.checkAfterRegistration( data, all ) );
		assertEquals( 1, ShearValidation.checkAfterRegistration( data, Arrays.asList( new ViewId( 0, 5 ), new ViewId( 0, 4 ), new ViewId( 0, 2 ) ) ) );

		// nothing was changed by checking
		assertEquals( 3, data.getViewRegistrations().getViewRegistration( 0, 5 ).getTransformList().size() );
		assertTrue( Shear.of( data.getSequenceDescription().getViewSetups().get( 5 ) ).hasValues( 3.4, 0, TestShearLoader.RAW ) );
	}

	/**
	 * The re-round that keeps the total transform, to a shear with the same integer (3.4 to 2.6), to another integer
	 * (3.4 to 4.4), in y for a view with a negative shear in x, and to the true shear that a registration implies: raw pixels and
	 * interest points stay where they are in the world, the image is the re-indexing of the new shear, the check
	 * reports the new leftover; then the XML round trip.
	 */
	@Test
	public void reRound() throws Exception
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, SHEARS );
		final int[] setups = new int[] { 0, 1, 2, 3, 4, 7 };

		// a registration of view setup 4 that found the shear 2.1 instead of 3.4
		addShear( data, 4, -1.3 );

		for ( final int s : setups )
			for ( final int tp : TestShearLoader.TIMEPOINTS )
				addContent( data, new ViewId( tp, s ) );

		for ( final int s : new int[] { 0, 1, 3, 4, 7 } )
			addCorrespondences( data, new ViewId( 0, s ), new ViewId( 0, 2 ), 10 );

		addCorrespondences( data, new ViewId( 1, 1 ), new ViewId( 1, 3 ), 7 );

		// everything before
		final Map< ViewId, Map< String, double[] > > rawBefore = new HashMap<>();
		final Map< ViewId, Map< Integer, double[] > > pointsBefore = new HashMap<>();
		final Map< ViewId, Map< Integer, InterestPoint > > localBefore = new HashMap<>();
		final Map< ViewId, String > correspondencesBefore = new HashMap<>(), filteredBefore = new HashMap<>();
		final Map< ViewId, double[] > modelBefore = new HashMap<>();

		for ( final int s : setups )
			for ( final int tp : TestShearLoader.TIMEPOINTS )
			{
				final ViewId view = new ViewId( tp, s );

				if ( SHEARS[ s ] != null )
					rawBefore.put( view, worldOfRawPixels( data, view ) );

				pointsBefore.put( view, worldOfPoints( data, view, LABEL ) );
				localBefore.put( view, list( data, view, LABEL ).getInterestPointsCopy() );
				correspondencesBefore.put( view, correspondences( data, view, LABEL ) );
				filteredBefore.put( view, list( data, view, FILTERED ).getInterestPointsCopy().keySet().toString() );
				modelBefore.put( view, model( data, view ).getRowPackedCopy() );
			}

		final Shear sharedBefore = Shear.of( data.getSequenceDescription().getViewSetups().get( 7 ) );
		assertSame( sharedBefore, Shear.of( data.getSequenceDescription().getViewSetups().get( 0 ) ) );

		// 0: the same integer shear; 1: another one; 3: both axes; 4: its true shear (no entry)
		final Map< Integer, double[] > newShears = new HashMap<>();
		newShears.put( 0, new double[] { 2.6, 0 } );
		newShears.put( 1, new double[] { 4.4, 0 } );
		newShears.put( 3, new double[] { -2.7, 6.6 } );

		final List< ReRounded > results = ShearValidation.reRound( data, Arrays.asList( 4, 0, 3, 1 ), newShears, false, ShearValidation.defaultMaxLeftoverForPoints );

		assertEquals( 4, results.size() );

		final double[][] expected = new double[][] { { 2.6, 0 }, { 4.4, 0 }, null, { -2.7, 6.6 }, { 2.1, 0 }, null, null, { 3.4, 0 } };
		final boolean[] gridChanges = new boolean[] { false, true, false, true, true, false, false, false };

		for ( final ReRounded r : results )
		{
			assertArrayEquals( SHEARS[ r.setupId ], r.oldShear, 0 );
			assertArrayEquals( expected[ r.setupId ], r.newShear, 1e-9 );
			assertEquals( gridChanges[ r.setupId ], r.gridChanged, "view setup " + r.setupId );
			assertFalse( r.calibrationRebuilt );
			assertEquals( 2, r.views.size() );
			assertTrue( r.pointsDropped.isEmpty() );
			assertEquals( r.gridChanged ? 2 : 0, r.listsConverted );
			assertEquals( r.gridChanged ? 2 : 0, r.psfsDropped.size() );
		}

		// the true shear of view setup 4, as it is stored now
		expected[ 4 ] = results.get( 3 ).newShear;
		assertEquals( 4, results.get( 3 ).setupId );

		for ( final int s : setups )
		{
			final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( s );

			if ( SHEARS[ s ] == null )
			{
				assertNull( Shear.of( setup ) );
				assertArrayEquals( TestShearLoader.RAW, setup.getSize().dimensionsAsLongArray() );
			}
			else
			{
				// the attribute, the size and the images: the canvas of the new shear at every level
				final ShearGeometry g = new ShearGeometry( expected[ s ][ 0 ], expected[ s ][ 1 ], TestShearLoader.RAW );

				assertTrue( Shear.of( setup ).hasValues( expected[ s ][ 0 ], expected[ s ][ 1 ], TestShearLoader.RAW ), "view setup " + s );
				assertArrayEquals( g.level0().canvasSize(), setup.getSize().dimensionsAsLongArray() );

				TestShearLoader.assertSetup( data, s, expected[ s ] );
			}

			for ( final int tp : TestShearLoader.TIMEPOINTS )
			{
				final ViewId view = new ViewId( tp, s );
				final String at = "view setup " + s + ", timepoint " + tp;

				// every raw pixel and every interest point is where it was (the points are held as they are stored: float32)
				if ( SHEARS[ s ] != null )
					assertSameWorld( rawBefore.get( view ), worldOfRawPixels( data, view ), 1e-9 );

				final Map< Integer, double[] > points = worldOfPoints( data, view, LABEL );

				assertEquals( pointsBefore.get( view ).keySet(), points.keySet() );

				for ( final int id : points.keySet() )
					assertArrayEquals( pointsBefore.get( view ).get( id ), points.get( id ), 1e-4, at + ", point " + id );

				// ids, attributes, correspondences and the filtered label stay
				final Map< Integer, InterestPoint > local = list( data, view, LABEL ).getInterestPointsCopy();

				for ( final InterestPoint before : localBefore.get( view ).values() )
				{
					final InterestPoint after = local.get( before.getId() );

					assertEquals( before.getResponse(), after.getResponse(), 0 );
					assertEquals( before.getSigma(), after.getSigma(), 0 );
					assertEquals( before.getIntensity(), after.getIntensity(), 0 );
					assertEquals( before.getL()[ 2 ], after.getL()[ 2 ], 0 );

					if ( !gridChanges[ s ] )
						assertArrayEquals( before.getL(), after.getL(), 0 );
				}

				assertEquals( correspondencesBefore.get( view ), correspondences( data, view, LABEL ), at );
				assertEquals( filteredBefore.get( view ), list( data, view, FILTERED ).getInterestPointsCopy().keySet().toString() );
				assertEquals( "DOG s=1.8 t=0.008 downsampleX=1 downsampleY=1 downsampleZ=1", list( data, view, LABEL ).getParameters() );

				// the PSFs of a pixel grid that changed are gone
				assertEquals( !gridChanges[ s ], data.getPointSpreadFunctions().getPointSpreadFunctions().containsKey( view ), at );

				// without a new pixel grid the transforms are untouched
				if ( !gridChanges[ s ] )
					assertArrayEquals( modelBefore.get( view ), model( data, view ).getRowPackedCopy(), 0 );
			}
		}

		// the whole-pixel shift per plane of the points: X' = X + (n' - n) * Z + (offset' - offset)
		for ( final InterestPoint before : localBefore.get( new ViewId( 1, 1 ) ).values() )
		{
			final InterestPoint after = list( data, new ViewId( 1, 1 ), LABEL ).getInterestPointsCopy().get( before.getId() );

			assertArrayEquals( new double[] { ( float ) ( before.getL()[ 0 ] + ( 4 - 3 ) * before.getL()[ 2 ] ), before.getL()[ 1 ], before.getL()[ 2 ] }, after.getL(), 0 );
		}

		// y of view setup 3: integer shear 6 -> 7, the canvas offset of x (negative shear, -3 -> -3) stays
		for ( final InterestPoint before : localBefore.get( new ViewId( 0, 3 ) ).values() )
		{
			final InterestPoint after = list( data, new ViewId( 0, 3 ), LABEL ).getInterestPointsCopy().get( before.getId() );

			assertArrayEquals( new double[] { before.getL()[ 0 ], ( float ) ( before.getL()[ 1 ] + ( 7 - 6 ) * before.getL()[ 2 ] ), before.getL()[ 2 ] }, after.getL(), 0 );
		}

		// the check afterwards: the transforms still say what they said, against the new integer shears
		assertArrayEquals( new double[] { 0.4, 0 }, leftover( data, 0, 0 ), 1e-9 );  // 3.4 - 3 (the nominal shear is 2.6 now)
		assertArrayEquals( new double[] { -0.6, 0 }, leftover( data, 1, 1 ), 1e-9 ); // 3.4 - 4
		assertArrayEquals( new double[] { -0.4, -0.77 }, leftover( data, 0, 3 ), 1e-9 ); // -3.4 + 3, 6.23 - 7
		assertArrayEquals( new double[] { 0.1, 0 }, leftover( data, 1, 4 ), 1e-9 );  // 2.1 - 2: re-rounded to its true shear
		assertArrayEquals( new double[] { 2.1, 0 }, ShearValidation.measure( data, new ViewId( 0, 4 ) ).trueShear(), 1e-9 );
		assertArrayEquals( new double[] { 0.4, 0 }, leftover( data, 0, 7 ), 1e-12 );

		// the calibration of a converted view is still named so, the transforms on top of it are untouched
		final ViewRegistration r4 = data.getViewRegistrations().getViewRegistration( 0, 4 );
		assertEquals( 3, r4.getTransformList().size() );
		assertEquals( ViewCalibration.NAME, r4.getTransformList().get( 2 ).getName() );
		assertEquals( "shear correction", r4.getTransformList().get( 1 ).getName() );

		// the view setup that was not re-rounded keeps the shear it shared with the others
		assertSame( sharedBefore, Shear.of( data.getSequenceDescription().getViewSetups().get( 7 ) ) );
		assertNotSame( sharedBefore, Shear.of( data.getSequenceDescription().getViewSetups().get( 0 ) ) );
		Shear.checkIds( data.getSequenceDescription().getViewSetups().values() );

		// ---- XML round trip ----
		final URI xml = tempDir.resolve( "dataset.xml" ).toUri();
		assertTrue( new XmlIoSpimData2().save( data, xml ) );

		final SpimData2 loaded = new XmlIoSpimData2().load( xml );

		for ( final int s : setups )
		{
			final ViewSetup before = data.getSequenceDescription().getViewSetups().get( s ), after = loaded.getSequenceDescription().getViewSetups().get( s );

			assertArrayEquals( before.getSize().dimensionsAsLongArray(), after.getSize().dimensionsAsLongArray() );
			assertEquals( ShearGeometry.of( before ), ShearGeometry.of( after ) );

			if ( SHEARS[ s ] != null )
				TestShearLoader.assertSetup( loaded, s, expected[ s ] );

			for ( final int tp : TestShearLoader.TIMEPOINTS )
			{
				final ViewId view = new ViewId( tp, s );

				assertArrayEquals( model( data, view ).getRowPackedCopy(), model( loaded, view ).getRowPackedCopy(), 0 );

				if ( SHEARS[ s ] != null )
					assertSameWorld( rawBefore.get( view ), worldOfRawPixels( loaded, view ), 1e-9 );

				// the points as they were stored: float32
				final Map< Integer, double[] > points = worldOfPoints( loaded, view, LABEL );

				assertEquals( pointsBefore.get( view ).keySet(), points.keySet() );

				for ( final int id : points.keySet() )
					assertArrayEquals( pointsBefore.get( view ).get( id ), points.get( id ), 1e-3 );

				assertEquals( correspondencesBefore.get( view ), correspondences( loaded, view, LABEL ) );
				assertEquals( filteredBefore.get( view ), list( loaded, view, FILTERED ).getInterestPointsCopy().keySet().toString() );
				assertEquals( !gridChanges[ s ], loaded.getPointSpreadFunctions().getPointSpreadFunctions().containsKey( view ) );
			}
		}

		// and the check on the loaded dataset
		assertArrayEquals( new double[] { -0.6, 0 }, leftover( loaded, 1, 1 ), 1e-9 );
		assertEquals( 0, ShearValidation.checkAfterRegistration( loaded, null ) );
	}

	/**
	 * A wrong sign that a registration has corrected: the check complains, the re-round to the true shear turns the
	 * integer shear around and keeps every raw pixel where it is; the interest points, which were detected on a pixel
	 * grid that was off by 6.4 px per plane, are not converted but removed with what points to them.
	 */
	@Test
	public void wrongSignCorrectedByTheRegistration() throws Exception
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, SHEARS );

		// the stack is sheared by -3.4, and the registration knows
		addShear( data, 5, -6.8 );

		for ( final int s : new int[] { 2, 5 } )
			for ( final int tp : TestShearLoader.TIMEPOINTS )
				addContent( data, new ViewId( tp, s ) );

		addCorrespondences( data, new ViewId( 0, 5 ), new ViewId( 0, 2 ), 10 );
		addCorrespondences( data, new ViewId( 1, 2 ), new ViewId( 0, 2 ), 4 );

		final List< ViewId > all = new ArrayList<>( data.getSequenceDescription().getViewDescriptions().keySet() );
		final List< Measured > measured = ShearValidation.check( data, all );

		assertEquals( Arrays.asList( 5 ), ShearValidation.setupsAbove( measured, ShearValidation.defaultMaxLeftover ) );
		assertArrayEquals( new double[] { -6.4, 0 }, leftover( data, 0, 5 ), 1e-9 );

		final Map< String, double[] > raw0 = worldOfRawPixels( data, new ViewId( 0, 5 ) ), raw1 = worldOfRawPixels( data, new ViewId( 1, 5 ) );

		final List< ReRounded > results = ShearValidation.reRound( data, Arrays.asList( 5 ) );

		assertEquals( 1, results.size() );

		final ReRounded r = results.get( 0 );

		assertArrayEquals( new double[] { -3.4, 0 }, r.newShear, 1e-9 );
		assertArrayEquals( new long[] { 3, 0 }, r.oldIntegerShear );
		assertArrayEquals( new long[] { -3, 0 }, r.newIntegerShear );
		assertTrue( r.gridChanged );
		assertEquals( 0, r.listsConverted );
		assertEquals( 2, r.pointsDropped.size() );
		assertEquals( 2, r.psfsDropped.size() );

		// the image: the canvas of the negative shear, plane 0 at 3 * 11 = 33
		final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( 5 );

		assertArrayEquals( new long[] { 40 + 3 * 11, 30, 12 }, setup.getSize().dimensionsAsLongArray() );
		assertArrayEquals( new long[] { 33, 0, 0 }, ShearGeometry.of( setup ).level0().canvasOffset() );
		TestShearLoader.assertSetup( data, 5, r.newShear );

		// every raw pixel is where it was, and the check is content
		assertSameWorld( raw0, worldOfRawPixels( data, new ViewId( 0, 5 ) ), 1e-9 );
		assertSameWorld( raw1, worldOfRawPixels( data, new ViewId( 1, 5 ) ), 1e-9 );
		assertArrayEquals( new double[] { -0.4, 0 }, leftover( data, 0, 5 ), 1e-9 );
		assertEquals( 0, ShearValidation.checkAfterRegistration( data, all ) );

		// the points of the view setup are gone, with their filtered label, their PSFs and the correspondences to them
		for ( final int tp : TestShearLoader.TIMEPOINTS )
		{
			assertNull( list( data, new ViewId( tp, 5 ), LABEL ) );
			assertNull( list( data, new ViewId( tp, 5 ), FILTERED ) );
			assertFalse( data.getPointSpreadFunctions().getPointSpreadFunctions().containsKey( new ViewId( tp, 5 ) ) );
		}

		assertEquals( 4, list( data, new ViewId( 0, 2 ), LABEL ).getCorrespondingInterestPointsCopy().size() );
		assertEquals( 25, list( data, new ViewId( 0, 2 ), LABEL ).getInterestPointsCopy().size() );
		assertTrue( data.getPointSpreadFunctions().getPointSpreadFunctions().containsKey( new ViewId( 0, 2 ) ) );

		// saved and loaded
		final URI xml = tempDir.resolve( "dataset.xml" ).toUri();
		assertTrue( new XmlIoSpimData2().save( data, xml ) );

		final SpimData2 loaded = new XmlIoSpimData2().load( xml );

		assertTrue( Shear.of( loaded.getSequenceDescription().getViewSetups().get( 5 ) ).hasValues( r.newShear[ 0 ], r.newShear[ 1 ], TestShearLoader.RAW ) );
		assertNull( list( loaded, new ViewId( 0, 5 ), LABEL ) );
		assertSameWorld( raw0, worldOfRawPixels( loaded, new ViewId( 0, 5 ) ), 1e-9 );
		TestShearLoader.assertSetup( loaded, 5, r.newShear );
	}

	/**
	 * A shear that was entered with the wrong sign and that nothing has corrected: the check has nothing to say. The
	 * re-round with the right shear, told that it is the true one, gives the dataset that would have been defined with
	 * it: size, calibration, images; and the transformations on top of the calibration are kept.
	 */
	@Test
	public void wrongSignEntered() throws Exception
	{
		Files.createDirectories( tempDir.resolve( "wrong" ) );
		Files.createDirectories( tempDir.resolve( "right" ) );

		final SpimData2 data = TestShearLoader.dataset( tempDir.resolve( "wrong" ), SHEARS );

		final double[][] right = SHEARS.clone();
		right[ 6 ] = new double[] { -3.4, 0 };

		final SpimData2 reference = TestShearLoader.dataset( tempDir.resolve( "right" ), right );

		// a tile position on top of the calibration, in both
		final AffineTransform3D position = new AffineTransform3D();
		position.translate( 120, -40, 7 );

		for ( final SpimData2 d : Arrays.asList( data, reference ) )
			for ( final int tp : TestShearLoader.TIMEPOINTS )
			{
				d.getViewRegistrations().getViewRegistration( tp, 6 ).preconcatenateTransform( new ViewTransformAffine( "position", position ) );
				d.getViewRegistrations().getViewRegistration( tp, 6 ).updateModel();
			}

		for ( final int tp : TestShearLoader.TIMEPOINTS )
			addContent( data, new ViewId( tp, 6 ) );

		// nothing to see in the transforms
		assertArrayEquals( new double[] { 0.4, 0 }, leftover( data, 0, 6 ), 1e-12 );
		assertEquals( 0, ShearValidation.checkAfterRegistration( data, null ) );

		final Map< String, double[] > rawBefore = worldOfRawPixels( data, new ViewId( 0, 6 ) );

		final List< ReRounded > results = ShearValidation.reRound( data, Arrays.asList( 6 ), Collections.singletonMap( 6, new double[] { -3.4, 0 } ), true, ShearValidation.defaultMaxLeftoverForPoints );

		assertTrue( results.get( 0 ).calibrationRebuilt );
		assertTrue( results.get( 0 ).gridChanged );

		// as defined with -3.4
		final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( 6 ), expected = reference.getSequenceDescription().getViewSetups().get( 6 );

		assertEquals( ShearGeometry.of( expected ), ShearGeometry.of( setup ) );
		assertArrayEquals( expected.getSize().dimensionsAsLongArray(), setup.getSize().dimensionsAsLongArray() );
		TestShearLoader.assertSetup( data, 6, right[ 6 ] );

		for ( final int tp : TestShearLoader.TIMEPOINTS )
		{
			final ViewRegistration a = data.getViewRegistrations().getViewRegistration( tp, 6 ), b = reference.getViewRegistrations().getViewRegistration( tp, 6 );

			assertEquals( 2, a.getTransformList().size() );
			assertEquals( "position", a.getTransformList().get( 0 ).getName() );
			assertEquals( ViewCalibration.NAME, a.getTransformList().get( 1 ).getName() );
			assertArrayEquals( b.getTransformList().get( 1 ).asAffine3D().getRowPackedCopy(), a.getTransformList().get( 1 ).asAffine3D().getRowPackedCopy(), 0 );
			assertArrayEquals( model( reference, new ViewId( tp, 6 ) ).getRowPackedCopy(), model( data, new ViewId( tp, 6 ) ).getRowPackedCopy(), 0 );

			// the points were detected on a pixel grid that was off by -3.4 - 3 = -6.4 px per plane
			assertNull( list( data, new ViewId( tp, 6 ), LABEL ) );
		}

		assertEquals( worldOfRawPixels( reference, new ViewId( 0, 6 ) ).keySet(), worldOfRawPixels( data, new ViewId( 0, 6 ) ).keySet() );
		assertSameWorld( worldOfRawPixels( reference, new ViewId( 0, 6 ) ), worldOfRawPixels( data, new ViewId( 0, 6 ) ), 1e-12 );
		assertArrayEquals( new double[] { -0.4, 0 }, leftover( data, 0, 6 ), 1e-12 );

		// the raw pixels moved: plane 0 stays, the last plane by (-3.4 - 3.4) * 11 px along x
		final Map< String, double[] > rawAfter = worldOfRawPixels( data, new ViewId( 0, 6 ) );

		assertArrayEquals( rawBefore.get( "[1.0, 1.0, 1.0]: [0, 0, 0]" ), rawAfter.get( "[1.0, 1.0, 1.0]: [0, 0, 0]" ), 1e-12 );
		assertEquals( rawBefore.get( "[1.0, 1.0, 1.0]: [39, 29, 11]" )[ 0 ] - 6.8 * 11, rawAfter.get( "[1.0, 1.0, 1.0]: [39, 29, 11]" )[ 0 ], 1e-9 );

		// the same without a change of the integer shear: only the leftover of the calibration is rebuilt (3.4 -> 2.6), the points stay
		for ( final int tp : TestShearLoader.TIMEPOINTS )
			addContent( data, new ViewId( tp, 4 ) );

		final Map< Integer, InterestPoint > before = list( data, new ViewId( 0, 4 ), LABEL ).getInterestPointsCopy();
		final ReRounded same = ShearValidation.reRound( data, Arrays.asList( 4 ), Collections.singletonMap( 4, new double[] { 2.6, 0 } ), true, ShearValidation.defaultMaxLeftoverForPoints ).get( 0 );

		assertFalse( same.gridChanged );
		assertArrayEquals( new double[] { -0.4, 0 }, leftover( data, 0, 4 ), 1e-12 );
		assertArrayEquals( new ShearGeometry( 2.6, 0, TestShearLoader.RAW ).calibration( 1, 2, data.getViewRegistrations().getViewRegistration( 0, 4 ).getModel().get( 2, 2 ) ).getRowPackedCopy(), model( data, new ViewId( 0, 4 ) ).getRowPackedCopy(), 0 );

		for ( final InterestPoint p : before.values() )
			assertArrayEquals( p.getL(), list( data, new ViewId( 0, 4 ), LABEL ).getInterestPointsCopy().get( p.getId() ).getL(), 0 );

		assertTrue( data.getPointSpreadFunctions().getPointSpreadFunctions().containsKey( new ViewId( 0, 4 ) ) );
	}

	/**
	 * What is refused, before anything is changed; and a sanity limit of the interest points that is set by the caller
	 */
	@Test
	public void refusalsAndLimits() throws Exception
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, SHEARS );

		for ( final int tp : TestShearLoader.TIMEPOINTS )
			addContent( data, new ViewId( tp, 1 ) );

		final double[] modelBefore = model( data, new ViewId( 0, 1 ) ).getRowPackedCopy();

		// not sheared, unknown, not a shear: view setup 1 comes first and must not have been touched
		assertThrows( IllegalArgumentException.class, () -> ShearValidation.reRound( data, Arrays.asList( 1, 2 ), Collections.singletonMap( 1, new double[] { 5.2, 0 } ), false, 2 ) );
		assertThrows( IllegalArgumentException.class, () -> ShearValidation.reRound( data, Arrays.asList( 1, 99 ), Collections.singletonMap( 1, new double[] { 5.2, 0 } ), false, 2 ) );
		assertThrows( IllegalArgumentException.class, () -> ShearValidation.reRound( data, Arrays.asList( 1 ), Collections.singletonMap( 1, new double[] { Double.NaN, 0 } ), false, 2 ) );

		assertTrue( Shear.of( data.getSequenceDescription().getViewSetups().get( 1 ) ).hasValues( 3.4, 0, TestShearLoader.RAW ) );
		assertArrayEquals( modelBefore, model( data, new ViewId( 0, 1 ) ).getRowPackedCopy(), 0 );
		assertEquals( 25, list( data, new ViewId( 0, 1 ), LABEL ).getInterestPointsCopy().size() );

		// the old pixel grid was off by 0.4 px per plane: with a limit below that the points are dropped, not converted
		final ReRounded r = ShearValidation.reRound( data, Arrays.asList( 1 ), Collections.singletonMap( 1, new double[] { 5.2, 0 } ), false, 0.3 ).get( 0 );

		assertEquals( 0, r.listsConverted );
		assertEquals( 2, r.pointsDropped.size() );
		assertNull( list( data, new ViewId( 0, 1 ), LABEL ) );
		assertArrayEquals( new double[] { 3.4 - 5, 0 }, leftover( data, 0, 1 ), 1e-9 );
	}

	/** runs the dialog of the plugin by a macro, as a plugin thread */
	static boolean validateByMacro( final String options, final SpimData2 data, final Collection< ? extends ViewId > views ) throws Exception
	{
		final boolean[] result = new boolean[ 1 ];
		final Throwable[] error = new Throwable[ 1 ];

		final Thread thread = new Thread( () -> {
			try
			{
				Macro.setOptions( options );
				result[ 0 ] = Validate_Shear.validate( data, views );
			}
			catch ( final Throwable t )
			{
				error[ 0 ] = t;
			}
			finally
			{
				Macro.setOptions( null );
			}
		}, "Run$_validate" );

		thread.start();
		thread.join();

		if ( error[ 0 ] != null )
			throw new RuntimeException( error[ 0 ] );

		return result[ 0 ];
	}

	/**
	 * The plugin, run by macros (skipped without a display): the check alone changes nothing; the re-round of the views
	 * above the limit; a new shear for the selected views
	 */
	@Test
	public void pluginByMacro() throws Exception
	{
		assumeFalse( GraphicsEnvironment.isHeadless() );

		final SpimData2 data = TestShearLoader.dataset( tempDir, SHEARS );
		final List< ViewId > all = new ArrayList<>( data.getSequenceDescription().getViewDescriptions().keySet() );

		addShear( data, 5, -6.8 );
		addShear( data, 4, -1.3 );

		final int action = Validate_Shear.defaultAction;
		final double warn = Validate_Shear.defaultMaxLeftover, drop = Validate_Shear.defaultMaxLeftoverForPoints, x = Specify_Shear.defaultShearX, y = Specify_Shear.defaultShearY;
		final boolean isTrue = Specify_Shear.defaultNewShearIsTrue;
		final int mode = Specify_Shear.defaultMode;

		try
		{
			// a macro that names no action: the check only
			assertFalse( validateByMacro( "warn_above=1", data, all ) );
			assertTrue( Shear.of( data.getSequenceDescription().getViewSetups().get( 5 ) ).hasValues( 3.4, 0, TestShearLoader.RAW ) );

			// the views above 1 px per plane: view setup 5 (-6.4), not view setup 4 (-0.9)
			assertTrue( validateByMacro( "warn_above=1 action=[" + Validate_Shear.actions[ Validate_Shear.REROUND_ABOVE ] + "] drop_interest_points_above=2", data, all ) );
			assertArrayEquals( new long[] { -3, 0 }, ShearGeometry.of( data.getSequenceDescription().getViewSetups().get( 5 ) ).level0().integerShear() );
			assertTrue( Shear.of( data.getSequenceDescription().getViewSetups().get( 4 ) ).hasValues( 3.4, 0, TestShearLoader.RAW ) );
			assertArrayEquals( new double[] { -0.4, 0 }, leftover( data, 0, 5 ), 1e-9 );

			// nothing is above the limit any more
			assertFalse( validateByMacro( "warn_above=1 action=[" + Validate_Shear.actions[ Validate_Shear.REROUND_ABOVE ] + "]", data, all ) );

			// with a lower limit: view setup 4, to its true shear 2.1
			assertTrue( validateByMacro( "warn_above=0.8 action=[" + Validate_Shear.actions[ Validate_Shear.REROUND_ABOVE ] + "]", data, all ) );
			assertArrayEquals( new long[] { 2, 0 }, ShearGeometry.of( data.getSequenceDescription().getViewSetups().get( 4 ) ).level0().integerShear() );

			// a new shear for selected views, as the true one: that is "Specify Shear" now, which re-rounds view setups
			// that are sheared already (the dialog of the validation no longer offers it)
			final List< ViewId > selected = Arrays.asList( new ViewId( 0, 0 ), new ViewId( 1, 0 ) );

			final Specify_Shear.Specification specification = TestSpecifyShear.queryByMacro(
					"define_shear_as=[Shear in pixels per plane] shear_x=-3.4 shear_y=1.2 plane_spacing=0 new_shear_corrects_the_calibration", data, selected );

			assertNotNull( specification );
			assertTrue( specification.newShearIsTrue );
			assertSame( data, Specify_Shear.specify( data, selected, specification ) );
			assertTrue( Shear.of( data.getSequenceDescription().getViewSetups().get( 0 ) ).hasValues( -3.4, 1.2, TestShearLoader.RAW ) );
			assertTrue( Shear.of( data.getSequenceDescription().getViewSetups().get( 1 ) ).hasValues( 3.4, 0, TestShearLoader.RAW ) );
			assertArrayEquals( new double[] { -0.4, 0.2 }, leftover( data, 1, 0 ), 1e-9 );
			TestShearLoader.assertSetup( data, 0, new double[] { -3.4, 1.2 } );

			// only views that are not sheared: nothing to do, no dialog
			assertFalse( validateByMacro( "action=[" + Validate_Shear.actions[ Validate_Shear.REROUND_ALL ] + "]", data, Arrays.asList( new ViewId( 0, 2 ) ) ) );
		}
		finally
		{
			Validate_Shear.defaultAction = action;
			Validate_Shear.defaultMaxLeftover = warn;
			Validate_Shear.defaultMaxLeftoverForPoints = drop;
			Specify_Shear.defaultShearX = x;
			Specify_Shear.defaultShearY = y;
			Specify_Shear.defaultNewShearIsTrue = isTrue;
			Specify_Shear.defaultMode = mode;
		}
	}

	/** the programmatic form of the plugin, which needs no display */
	@Test
	public void pluginWithoutDialog() throws Exception
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, SHEARS );
		final List< ViewId > all = new ArrayList<>( data.getSequenceDescription().getViewDescriptions().keySet() );

		addShear( data, 5, -6.8 );

		assertFalse( Validate_Shear.validate( data, all, Validate_Shear.CHECK, 1.0, 2.0, new double[ 2 ], false ) );
		assertTrue( Validate_Shear.validate( data, all, Validate_Shear.REROUND_ABOVE, 1.0, 2.0, new double[ 2 ], false ) );
		assertArrayEquals( new long[] { -3, 0 }, ShearGeometry.of( data.getSequenceDescription().getViewSetups().get( 5 ) ).level0().integerShear() );
		assertFalse( Validate_Shear.validate( data, all, Validate_Shear.REROUND_ABOVE, 1.0, 2.0, new double[ 2 ], false ) );

		// all sheared view setups to their true shear: the integer shears are what they are, nothing moves
		assertTrue( Validate_Shear.validate( data, all, Validate_Shear.REROUND_ALL, 1.0, 2.0, new double[ 2 ], false ) );
		assertArrayEquals( new long[] { 3, 0 }, ShearGeometry.of( data.getSequenceDescription().getViewSetups().get( 0 ) ).level0().integerShear() );
		assertNotNull( Shear.of( data.getSequenceDescription().getViewSetups().get( 3 ) ) );
		assertArrayEquals( new double[] { -3.4, 6.23 }, ShearGeometry.of( data.getSequenceDescription().getViewSetups().get( 3 ) ).shear(), 1e-9 );
	}
}
