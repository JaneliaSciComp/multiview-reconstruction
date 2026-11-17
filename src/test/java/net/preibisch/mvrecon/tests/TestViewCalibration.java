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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import mpicbg.spim.data.SpimData;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.TimePoints;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.FinalDimensions;
import net.imglib2.realtransform.AffineTransform3D;
import net.preibisch.mvrecon.fiji.datasetmanager.DatasetCreationUtils;
import net.preibisch.mvrecon.fiji.plugin.Apply_Transformation;
import net.preibisch.mvrecon.fiji.plugin.Duplicate_Transformation;
import net.preibisch.mvrecon.fiji.spimdata.explorer.popup.RemoveTransformationPopup;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.shear.ViewCalibration;
import net.preibisch.mvrecon.headless.definedataset.DefineDataSet;

/**
 * The "calibration" entry of a view ({@link ViewCalibration}, section 3.4 point 5 of the design): one helper for every
 * place that creates or resets it. Ordinary views get exactly what they got before, sheared views the scaling times
 * the leftover shear; and the actions that remove or replace the calibration warn for sheared views.
 */
public class TestViewCalibration
{
	static final long[] SIZE_A = new long[] { 2048, 1024, 201 };
	static final double[] VOXEL_A = new double[] { 0.0618, 0.1236, 0.549 };
	static final double SHEAR_A = 13.52;

	/** the protected method of the headless dataset definitions */
	static class Headless extends DefineDataSet
	{
		static ViewRegistrations registrations( final Map< ViewId, ViewDescription > views, final double minResolution )
		{
			return createViewRegistrations( views, minResolution );
		}
	}

	/** what all three places computed before there was a helper */
	static AffineTransform3D before( final double[] voxelSize, final double minResolution )
	{
		final double calX = voxelSize[ 0 ] / minResolution;
		final double calY = voxelSize[ 1 ] / minResolution;
		final double calZ = voxelSize[ 2 ] / minResolution;

		final AffineTransform3D m = new AffineTransform3D();
		m.set( calX, 0.0f, 0.0f, 0.0f,
				0.0f, calY, 0.0f, 0.0f,
				0.0f, 0.0f, calZ, 0.0f );

		return m;
	}

	/**
	 * Setup 0: an ordinary view; setup 1: an ordinary view with a tile location and other voxel sizes; setup 2: View_A,
	 * sheared by 13.52 px per plane; setup 3: the mirrored View_A (-13.52), with a tile location; setup 4: sheared in y.
	 */
	static SpimData dataset()
	{
		final List< ViewSetup > setups = new ArrayList<>();

		setups.add( new ViewSetup( 0, "setup 0", new FinalDimensions( 512, 256, 100 ), new FinalVoxelDimensions( "um", 0.3, 0.3, 1.7 ), new Tile( 0 ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) ) );
		setups.add( new ViewSetup( 1, "setup 1", new FinalDimensions( 512, 256, 100 ), new FinalVoxelDimensions( "um", 0.4, 0.2, 0.9 ), new Tile( 1, "tile 1", new double[] { 12.5, -3, 40 } ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) ) );

		final ViewSetup a = new ViewSetup( 2, "View_A", new FinalDimensions( SIZE_A ), new FinalVoxelDimensions( "um", VOXEL_A ), new Tile( 2 ), new Channel( 0 ), new Angle( 1 ), new Illumination( 0 ) );
		a.setSize( new FinalDimensions( Shear.assign( setups, a, SHEAR_A, 0, SIZE_A ).geometry().level0().canvasSize() ) );
		setups.add( a );

		final ViewSetup mirrored = new ViewSetup( 3, "View_A mirrored", new FinalDimensions( SIZE_A ), new FinalVoxelDimensions( "um", VOXEL_A ), new Tile( 3, "tile 3", new double[] { 5, 6, 7 } ), new Channel( 0 ), new Angle( 1 ), new Illumination( 0 ) );
		mirrored.setSize( new FinalDimensions( Shear.assign( setups, mirrored, -SHEAR_A, 0, SIZE_A ).geometry().level0().canvasSize() ) );
		setups.add( mirrored );

		final ViewSetup y = new ViewSetup( 4, "sheared in y", new FinalDimensions( SIZE_A ), new FinalVoxelDimensions( "um", VOXEL_A ), new Tile( 4 ), new Channel( 0 ), new Angle( 1 ), new Illumination( 0 ) );
		y.setSize( new FinalDimensions( Shear.assign( setups, y, 0, 6.23, SIZE_A ).geometry().level0().canvasSize() ) );
		setups.add( y );

		final SequenceDescription seq = new SequenceDescription( new TimePoints( Arrays.asList( new TimePoint( 0 ), new TimePoint( 1 ) ) ), setups );

		return new SpimData( ( java.io.File ) null, seq, new ViewRegistrations( new ArrayList<>() ) );
	}

	static double[] matrix( final ViewRegistration r )
	{
		return r.getModel().getRowPackedCopy();
	}

	/**
	 * Ordinary views: the helper, the dataset definitions and "reset to calibration" give bit for bit what they gave
	 */
	@Test
	public void ordinaryViewsAreUnchanged()
	{
		final SpimData data = dataset();
		final SequenceDescription seq = data.getSequenceDescription();
		final double minResolution = 0.0618;

		assertEquals( 0.0618, DatasetCreationUtils.minResolution( seq, seq.getViewDescriptions().keySet() ), 0 );

		final ViewRegistrations defined = DatasetCreationUtils.createViewRegistrations( seq.getViewDescriptions(), minResolution );
		final ViewRegistrations headless = Headless.registrations( seq.getViewDescriptions(), minResolution );

		for ( final int setup : new int[] { 0, 1 } )
		{
			final ViewSetup vs = seq.getViewSetups().get( setup );
			final double[] voxel = vs.getVoxelSize().dimensionsAsDoubleArray();
			final double[] expected = before( voxel, minResolution ).getRowPackedCopy();

			assertArrayEquals( expected, ViewCalibration.matrix( vs, vs.getVoxelSize(), minResolution ).getRowPackedCopy(), 0 );
			assertArrayEquals( expected, ViewCalibration.matrix( vs, voxel[ 0 ] / minResolution, voxel[ 1 ] / minResolution, voxel[ 2 ] / minResolution ).getRowPackedCopy(), 0 );
			assertArrayEquals( expected, ViewCalibration.matrix( ( ShearGeometry ) null, voxel[ 0 ] / minResolution, voxel[ 1 ] / minResolution, voxel[ 2 ] / minResolution ).getRowPackedCopy(), 0 );
			assertArrayEquals( expected, ViewCalibration.transform( vs, vs.getVoxelSize(), minResolution ).asAffine3D().getRowPackedCopy(), 0 );
			assertEquals( "calibration", ViewCalibration.transform( vs, vs.getVoxelSize(), minResolution ).getName() );

			for ( final int tp : new int[] { 0, 1 } )
			{
				final ViewId viewId = new ViewId( tp, setup );

				// the dataset definition: the calibration is the oldest (last) entry, a tile location comes after it
				final ViewRegistration r = defined.getViewRegistration( viewId );
				final int n = r.getTransformList().size();

				assertEquals( setup == 1 ? 2 : 1, n );
				assertEquals( "calibration", r.getTransformList().get( n - 1 ).getName() );
				assertArrayEquals( expected, r.getTransformList().get( n - 1 ).asAffine3D().getRowPackedCopy(), 0 );

				if ( setup == 1 )
				{
					// the tile location in units of the smallest voxel size, as before
					assertEquals( "Translation", r.getTransformList().get( 0 ).getName() );
					assertArrayEquals(
							new double[] { 1, 0, 0, 12.5 / 0.4 * ( 0.4 / minResolution ), 0, 1, 0, -3 / 0.2 * ( 0.2 / minResolution ), 0, 0, 1, 40 / 0.9 * ( 0.9 / minResolution ) },
							r.getTransformList().get( 0 ).asAffine3D().getRowPackedCopy(), 0 );
				}

				// the headless dataset definition: the calibration only
				final ViewRegistration h = headless.getViewRegistration( viewId );
				assertEquals( 1, h.getTransformList().size() );
				assertEquals( "calibration", h.getTransformList().get( 0 ).getName() );
				assertArrayEquals( expected, matrix( h ), 0 );

				// "reset to calibration" removes what there is and puts the calibration back
				data.getViewRegistrations().getViewRegistrations().put( viewId, r );
				Apply_Transformation.setModelToCalibration( data, viewId, minResolution );

				assertEquals( 1, r.getTransformList().size() );
				assertEquals( "calibration", r.getTransformList().get( 0 ).getName() );
				assertArrayEquals( expected, matrix( r ), 0 );

				// no warnings for ordinary views
				assertNull( ViewCalibration.leftoverWarning( vs, viewId, "'Identity transform'" ) );
			}
		}

		assertNull( RemoveTransformationPopup.oldestRemovedWarning( data, Arrays.asList( new ViewId( 0, 0 ), new ViewId( 1, 1 ) ) ) );
	}

	/**
	 * Sheared views: the calibration is the scaling times the leftover shear, with the canvas offset of a negative
	 * shear in its translation column; for View_A the matrix of the design
	 */
	@Test
	public void shearedViews()
	{
		final SpimData data = dataset();
		final SequenceDescription seq = data.getSequenceDescription();
		final double minResolution = DatasetCreationUtils.minResolution( seq, seq.getViewDescriptions().keySet() );

		final ViewSetup a = seq.getViewSetups().get( 2 );
		final ViewSetup mirrored = seq.getViewSetups().get( 3 );
		final ViewSetup y = seq.getViewSetups().get( 4 );

		// 1   0   -0.48   0
		// 0   2    0      0
		// 0   0    8.883  0
		final AffineTransform3D calA = ViewCalibration.matrix( a, a.getVoxelSize(), minResolution );
		assertArrayEquals( new double[] { 1, 0, -0.48, 0, 0, 2, 0, 0, 0, 0, 8.883, 0 }, calA.getRowPackedCopy(), 0.001 );
		assertArrayEquals( ShearGeometry.of( a ).calibration( a.getVoxelSize(), minResolution ).getRowPackedCopy(), calA.getRowPackedCopy(), 0 );

		// the diagonal is exactly the scaling of an ordinary view
		final AffineTransform3D scaling = before( VOXEL_A, minResolution );
		for ( int d = 0; d < 3; ++d )
			assertEquals( scaling.get( d, d ), calA.get( d, d ), 0 );

		// the mirrored stack: +0.48, and the canvas starts 14 * 200 = 2800 px before raw pixel (0,0,0)
		final AffineTransform3D calMirrored = ViewCalibration.matrix( mirrored, mirrored.getVoxelSize(), minResolution );
		assertArrayEquals( new double[] { 1, 0, 0.48, -2800, 0, 2, 0, 0, 0, 0, 8.883, 0 }, calMirrored.getRowPackedCopy(), 0.001 );

		// 6.23 -> 6 px per plane in y, leftover 0.23 times the scaling 2 of y
		final AffineTransform3D calY = ViewCalibration.matrix( y, y.getVoxelSize(), minResolution );
		assertArrayEquals( new double[] { 1, 0, 0, 0, 0, 2, 0.46, 0, 0, 0, 8.883, 0 }, calY.getRowPackedCopy(), 0.001 );

		final ViewRegistrations defined = DatasetCreationUtils.createViewRegistrations( seq.getViewDescriptions(), minResolution );
		final ViewRegistrations headless = Headless.registrations( seq.getViewDescriptions(), minResolution );

		for ( final ViewSetup vs : new ViewSetup[] { a, mirrored, y } )
		{
			final AffineTransform3D expected = ViewCalibration.matrix( vs, vs.getVoxelSize(), minResolution );
			final ShearGeometry g = ShearGeometry.of( vs );
			final ViewId viewId = new ViewId( 1, vs.getId() );

			// raw pixel (x, y, z) is at canvas (x + n z + offset): the calibration puts it at scaling * (x + s z, y + s z, z)
			final double[] raw = new double[] { 100, 37, 150 };
			final double[] p = new double[ 3 ];
			g.level0().rawToCanvas().apply( raw, p );
			expected.apply( p, p );
			final double[] truePosition = new double[] { raw[ 0 ] + g.shearX() * raw[ 2 ], raw[ 1 ] + g.shearY() * raw[ 2 ], raw[ 2 ] };
			scaling.apply( truePosition, truePosition );
			assertArrayEquals( truePosition, p, 1e-9 );

			// dataset definitions (a sheared view comes out of a resave, but whoever calls them gets the right entry)
			final ViewRegistration r = defined.getViewRegistration( viewId );
			final int n = r.getTransformList().size();

			assertEquals( vs == mirrored ? 2 : 1, n );
			assertEquals( "calibration", r.getTransformList().get( n - 1 ).getName() );
			assertArrayEquals( expected.getRowPackedCopy(), r.getTransformList().get( n - 1 ).asAffine3D().getRowPackedCopy(), 0 );
			assertArrayEquals( expected.getRowPackedCopy(), matrix( headless.getViewRegistration( viewId ) ), 0 );

			if ( vs == mirrored )
				assertArrayEquals(
						new double[] { 1, 0, 0, 5 / VOXEL_A[ 0 ] * ( VOXEL_A[ 0 ] / minResolution ), 0, 1, 0, 6 / VOXEL_A[ 1 ] * ( VOXEL_A[ 1 ] / minResolution ), 0, 0, 1, 7 / VOXEL_A[ 2 ] * ( VOXEL_A[ 2 ] / minResolution ) },
						r.getTransformList().get( 0 ).asAffine3D().getRowPackedCopy(), 0 );

			// "reset to calibration" puts the leftover back
			final AffineTransform3D rotation = new AffineTransform3D();
			rotation.rotate( 1, 0.3 );
			r.preconcatenateTransform( new ViewTransformAffine( "rotation", rotation ) );

			data.getViewRegistrations().getViewRegistrations().put( viewId, r );
			Apply_Transformation.setModelToCalibration( data, viewId, minResolution );

			assertEquals( 1, r.getTransformList().size() );
			assertEquals( "calibration", r.getTransformList().get( 0 ).getName() );
			assertArrayEquals( expected.getRowPackedCopy(), matrix( r ), 0 );
		}
	}

	/**
	 * The actions that remove or replace the calibration, and with it the leftover shear, are not blocked, but warn
	 * for a sheared view: "identity transform", "remove the oldest transformation", and "duplicate transformations"
	 * between views that are sheared differently
	 */
	@Test
	public void warnings()
	{
		final SpimData data = dataset();
		final SequenceDescription seq = data.getSequenceDescription();
		final double minResolution = 0.0618;

		data.getViewRegistrations().getViewRegistrations().putAll( DatasetCreationUtils.createViewRegistrations( seq.getViewDescriptions(), minResolution ).getViewRegistrations() );

		final ViewSetup ordinary = seq.getViewSetups().get( 0 );
		final ViewSetup a = seq.getViewSetups().get( 2 );
		final ViewSetup mirrored = seq.getViewSetups().get( 3 );
		final ViewSetup y = seq.getViewSetups().get( 4 );

		// identity transform: done for both, with a warning for the sheared view that names it, the leftover and the way back
		Apply_Transformation.setModelToIdentity( data, new ViewId( 0, 0 ) );
		Apply_Transformation.setModelToIdentity( data, new ViewId( 0, 2 ) );
		Apply_Transformation.setModelToIdentity( data, new ViewId( 0, 3 ) );

		for ( final int setup : new int[] { 0, 2, 3 } )
		{
			assertTrue( data.getViewRegistrations().getViewRegistration( new ViewId( 0, setup ) ).getTransformList().isEmpty() );
			assertTrue( data.getViewRegistrations().getViewRegistration( new ViewId( 0, setup ) ).getModel().isIdentity() );
		}

		assertNull( ViewCalibration.leftoverWarning( ordinary, new ViewId( 0, 0 ), "'Identity transform'" ) );
		assertNull( ViewCalibration.leftoverWarning( null, new ViewId( 0, 0 ), "'Identity transform'" ) );

		String warning = ViewCalibration.leftoverWarning( a, new ViewId( 0, 2 ), "'Identity transform'" );
		assertNotNull( warning );
		assertTrue( warning.startsWith( "WARNING: 'Identity transform'" ), warning );
		assertTrue( warning.contains( "view setup 2" ) && warning.contains( "timepoint 0" ) && warning.contains( "leftover shear" ) && warning.contains( "-0.48" ), warning );
		assertTrue( warning.contains( "Calibration (removes any existing transforms)" ), warning );
		assertFalse( warning.contains( "canvas offset" ), warning );

		warning = ViewCalibration.leftoverWarning( mirrored, null, "'Identity transform'" );
		assertTrue( warning.contains( "view setup 3" ) && warning.contains( "canvas offset of (2800, 0)" ), warning );

		// remove the oldest transformation: one warning for the sheared views among the selected ones
		assertNull( RemoveTransformationPopup.oldestRemovedWarning( data, Arrays.asList( new ViewId( 0, 0 ), new ViewId( 0, 1 ), new ViewId( 1, 1 ) ) ) );

		warning = RemoveTransformationPopup.oldestRemovedWarning( data, Arrays.asList( new ViewId( 0, 0 ), new ViewId( 1, 3 ), new ViewId( 0, 2 ), new ViewId( 1, 2 ) ) );
		assertNotNull( warning );
		assertTrue( warning.startsWith( "WARNING" ) && warning.contains( "First/Oldest Transformation" ) && warning.contains( "3 sheared" ) && warning.contains( "view setup 3" ), warning );

		// duplicate transformations: only when the calibration is among them and the views are sheared differently
		assertTrue( ViewCalibration.sameShear( ordinary, seq.getViewSetups().get( 1 ) ) );
		assertTrue( ViewCalibration.sameShear( a, a ) );
		assertFalse( ViewCalibration.sameShear( a, ordinary ) );
		assertFalse( ViewCalibration.sameShear( ordinary, a ) );
		assertFalse( ViewCalibration.sameShear( a, mirrored ) );
		assertFalse( ViewCalibration.sameShear( a, y ) );

		// the same shear and number of planes, another width: the same leftover and canvas offset
		final List< ViewSetup > others = new ArrayList<>();
		final ViewSetup wider = new ViewSetup( 9, "wider", new FinalDimensions( 100, 100, 100 ), new FinalVoxelDimensions( "um", VOXEL_A ), new Tile( 9 ), new Channel( 0 ), new Angle( 1 ), new Illumination( 0 ) );
		Shear.assign( others, wider, -SHEAR_A, 0, new long[] { 4096, 512, 201 } );
		assertTrue( ViewCalibration.sameShear( mirrored, wider ) );
		final ViewSetup fewer = new ViewSetup( 10, "fewer planes", new FinalDimensions( 100, 100, 100 ), new FinalVoxelDimensions( "um", VOXEL_A ), new Tile( 9 ), new Channel( 0 ), new Angle( 1 ), new Illumination( 0 ) );
		Shear.assign( others, fewer, -SHEAR_A, 0, new long[] { 2048, 1024, 100 } );
		assertFalse( ViewCalibration.sameShear( mirrored, fewer ) );

		final ViewId target = new ViewId( 1, 2 );

		assertNull( Duplicate_Transformation.differentShearWarning( 0, 3, ordinary, seq.getViewSetups().get( 1 ), target ) );
		assertNull( Duplicate_Transformation.differentShearWarning( 0, 3, a, a, target ) );
		assertNull( Duplicate_Transformation.differentShearWarning( 2, 3, ordinary, a, target ) ); // the latest two of three: not the calibration

		warning = Duplicate_Transformation.differentShearWarning( 0, 3, ordinary, a, target );
		assertNotNull( warning );
		assertTrue( warning.startsWith( "WARNING: 'Duplicate Transformations' from view setup 0, which is not sheared," ), warning );
		assertTrue( warning.contains( "view setup 2" ) && warning.contains( "timepoint 1" ) && warning.contains( "leftover shear" ), warning );

		warning = Duplicate_Transformation.differentShearWarning( 3, 3, mirrored, a, target );
		assertTrue( warning.contains( "from view setup 3, which has another shear," ), warning );

		warning = Duplicate_Transformation.differentShearWarning( 0, 1, a, ordinary, new ViewId( 0, 0 ) );
		assertNotNull( warning );
		assertTrue( warning.startsWith( "WARNING" ) && warning.contains( "view setup 2 to view setup 0" ) && warning.contains( "not sheared" ), warning );

		// what counts as a calibration and as a translation
		final AffineTransform3D m = new AffineTransform3D();
		assertTrue( ViewCalibration.isScaling( m ) && ViewCalibration.isTranslation( m ) );
		m.set( 3.5, 0, 0 );
		assertTrue( ViewCalibration.isScaling( m ) && !ViewCalibration.isTranslation( m ) );
		m.set( 1e-9, 0, 2 );
		assertFalse( ViewCalibration.isScaling( m ) );
		m.identity();
		m.set( -4, 1, 3 );
		assertTrue( !ViewCalibration.isScaling( m ) && ViewCalibration.isTranslation( m ) );
		assertFalse( ViewCalibration.isScaling( ViewCalibration.matrix( a, 1, 2, 3 ) ) );
		assertTrue( ViewCalibration.isScaling( ViewCalibration.matrix( ordinary, 1, 2, 3 ) ) );
	}
}
