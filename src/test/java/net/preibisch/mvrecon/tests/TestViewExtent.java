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

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.models.AffineModel3D;
import mpicbg.models.RigidModel3D;
import mpicbg.models.TranslationModel3D;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransform;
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
import net.imglib2.Cursor;
import net.imglib2.Dimensions;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalInterval;
import net.imglib2.FinalRealInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.RealInterval;
import net.imglib2.RealPoint;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.realtransform.Translation3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.datasetmanager.grid.RegularTranformHelpers;
import net.preibisch.mvrecon.fiji.datasetmanager.grid.RegularTranformHelpers.RegularTranslationParameters;
import net.preibisch.mvrecon.fiji.plugin.Apply_Transformation;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.ViewExtent;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxMaximal;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxMaximalGroupOverlap;
import net.preibisch.mvrecon.process.interestpointdetection.OverlappingRegions;
import net.preibisch.mvrecon.process.interestpointregistration.TransformationTools;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.overlap.ParallelepipedOverlap;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.overlap.SimpleBoundingBoxOverlap;

/**
 * The extent of a view ({@link ViewExtent}): the image box of an ordinary view, the footprint of a sheared view (the
 * raw stack, placed by the integer shear), never its canvas box; and the code that plans with it: the maximal bounding
 * box, the interest points that overlap another view, the regular grid, the map-back model, the regions of an
 * overlap-only detection and the centre of a view. All of it on view setups and registrations only, no image is read.
 * The overlap tests themselves are in {@link TestExactOverlap}.
 *
 * <p>
 * The sheared views are small stacks with the geometry of View_A of the design: a shear of 13.52 px per plane (integer
 * shear 14, leftover -0.48), pixels of 0.0618 x 0.1236 um and planes 0.549 um apart (calibration 1, 2, 8.883).
 * </p>
 */
public class TestViewExtent
{
	/** the raw stack of the sheared tiles */
	static final long[] RAW = new long[] { 40, 30, 12 };

	/** the shear of View_A in px per plane: integer shear 14, leftover -0.48, a canvas of 40 + 14 x 11 = 194 px */
	static final double SHEAR = 13.52;

	/** the calibration of View_A */
	static final double[] CAL = new double[] { 1, 2, 8.883 };

	static final ShearGeometry G = new ShearGeometry( SHEAR, 0, RAW );

	@TempDir
	Path tempDir;

	/** the view setups and registrations of one timepoint, built view by view; view i has the view setup i */
	static class Scene
	{
		final ArrayList< ViewSetup > setups = new ArrayList<>();
		final HashMap< Integer, ViewSetup > setupMap = new HashMap<>();
		final HashMap< ViewId, ViewRegistration > registrations = new HashMap<>();
		final ArrayList< ViewId > views = new ArrayList<>();

		/** an ordinary view of a size, the model maps its pixels to world coordinates */
		ViewId add( final long[] size, final AffineTransform3D model )
		{
			return add( plainSetup( setups.size(), size, new Angle( 0 ) ), model );
		}

		/** a sheared view: the size of the view setup is the canvas, the model maps canvas pixels to world coordinates */
		ViewId addSheared( final double sx, final double sy, final long[] raw, final AffineTransform3D model )
		{
			return add( sheared( setups, setups.size(), sx, sy, raw, new Angle( 0 ) ), model );
		}

		/** a tile with the shear and the calibration of View_A whose raw pixel (0, 0, 0) is at a world position */
		ViewId addTile( final double x, final double y, final double z )
		{
			return addSheared( SHEAR, 0, RAW, tile( G, x, y, z ) );
		}

		ViewId add( final ViewSetup setup, final AffineTransform3D model )
		{
			final ViewId view = new ViewId( 0, setup.getId() );

			setups.add( setup );
			setupMap.put( setup.getId(), setup );
			registrations.put( view, new ViewRegistration( 0, setup.getId(), model.copy() ) );
			views.add( view );

			return view;
		}

		ViewSetup setup( final ViewId view ) { return setupMap.get( view.getViewSetupId() ); }

		ViewExtent extent( final ViewId view ) { return ViewExtent.of( setup( view ) ); }

		AffineTransform3D model( final ViewId view )
		{
			final ViewRegistration r = registrations.get( view );
			r.updateModel();
			return r.getModel();
		}

		SimpleBoundingBoxOverlap< ViewId > overlap() { return new SimpleBoundingBoxOverlap<>( setupMap, registrations ); }

		/** a dataset of these view setups and registrations (the same objects), without an image loader */
		SpimData2 data()
		{
			final SequenceDescription seq = new SequenceDescription( new TimePoints( Arrays.asList( new TimePoint( 0 ) ) ), setups );

			return new SpimData2( new File( "." ).toURI(), seq, new ViewRegistrations( new ArrayList<>( registrations.values() ) ), new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
		}
	}

	static ViewSetup plainSetup( final int id, final long[] size, final Angle angle )
	{
		return new ViewSetup( id, "" + id, new FinalDimensions( size ), new FinalVoxelDimensions( "px", 1, 1, 1 ), new Tile( id ), new Channel( 0 ), angle, new Illumination( 0 ) );
	}

	/** a sheared view setup: its size is the canvas of level 0, the shear and the raw size are its attribute */
	static ViewSetup sheared( final Collection< ViewSetup > others, final int id, final double sx, final double sy, final long[] raw, final Angle angle )
	{
		final ViewSetup setup = plainSetup( id, raw, angle );
		final Shear shear = Shear.assign( others, setup, sx, sy, raw );
		setup.setSize( new FinalDimensions( shear.geometry().level0().canvasSize() ) );

		return setup;
	}

	/** the model of a sheared tile: its calibration (with the leftover shear), then a translation; raw pixel (0, 0, 0) is at (x, y, z) */
	static AffineTransform3D tile( final ShearGeometry g, final double x, final double y, final double z )
	{
		final AffineTransform3D model = g.calibration( CAL[ 0 ], CAL[ 1 ], CAL[ 2 ] );
		final AffineTransform3D translation = new AffineTransform3D();
		translation.translate( x, y, z );
		model.preConcatenate( translation );

		return model;
	}

	static AffineTransform3D translation( final double x, final double y, final double z )
	{
		final AffineTransform3D t = new AffineTransform3D();
		t.translate( x, y, z );
		return t;
	}

	static AffineTransform3D scaling( final double x, final double y, final double z )
	{
		final AffineTransform3D t = new AffineTransform3D();
		t.set( x, 0, 0, 0, 0, y, 0, 0, 0, 0, z, 0 );
		return t;
	}

	/** a rotation about x, y and z (radians), then a translation */
	static AffineTransform3D rotation( final double ax, final double ay, final double az, final double tx, final double ty, final double tz )
	{
		final AffineTransform3D t = new AffineTransform3D();
		t.rotate( 0, ax );
		t.rotate( 1, ay );
		t.rotate( 2, az );
		t.preConcatenate( translation( tx, ty, tz ) );
		return t;
	}

	/** the world position of a raw pixel of a view: where the integer shear puts it in the canvas, then the model. Written out here, not taken from the extent. */
	static double[] world( final ShearGeometry g, final AffineTransform3D model, final double x, final double y, final double z )
	{
		final long[] n = g.level0().integerShear();
		final long[] offset = g.level0().canvasOffset();
		final double[] p = new double[] { x + n[ 0 ] * z + offset[ 0 ], y + n[ 1 ] * z + offset[ 1 ], z };
		model.apply( p, p );
		return p;
	}

	/** the 8 world positions of the corners of a raw stack */
	static List< double[] > footprintCorners( final ShearGeometry g, final AffineTransform3D model )
	{
		final long[] raw = g.rawSize();
		final List< double[] > corners = new ArrayList<>();

		for ( int i = 0; i < 8; ++i )
			corners.add( world( g, model, ( i & 1 ) == 0 ? 0 : raw[ 0 ] - 1, ( i & 2 ) == 0 ? 0 : raw[ 1 ] - 1, ( i & 4 ) == 0 ? 0 : raw[ 2 ] - 1 ) );

		return corners;
	}

	/** the 8 world positions of the corners of an image box [0, size - 1] */
	static List< double[] > boxCorners( final Dimensions size, final AffineTransform3D model )
	{
		final List< double[] > corners = new ArrayList<>();

		for ( int i = 0; i < 8; ++i )
		{
			final double[] p = new double[] { ( i & 1 ) == 0 ? 0 : size.dimension( 0 ) - 1, ( i & 2 ) == 0 ? 0 : size.dimension( 1 ) - 1, ( i & 4 ) == 0 ? 0 : size.dimension( 2 ) - 1 };
			model.apply( p, p );
			corners.add( p );
		}

		return corners;
	}

	/** { min, max } of positions */
	static double[][] bounds( final Collection< double[] > points )
	{
		final double[] min = new double[] { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE };
		final double[] max = new double[] { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };

		for ( final double[] p : points )
			for ( int d = 0; d < 3; ++d )
			{
				min[ d ] = Math.min( min[ d ], p[ d ] );
				max[ d ] = Math.max( max[ d ], p[ d ] );
			}

		return new double[][] { min, max };
	}

	static double[] minMax( final RealInterval interval )
	{
		return new double[] { interval.realMin( 0 ), interval.realMin( 1 ), interval.realMin( 2 ), interval.realMax( 0 ), interval.realMax( 1 ), interval.realMax( 2 ) };
	}

	static double[] flat( final double[][] points )
	{
		final double[] flat = new double[ points.length * 3 ];

		for ( int i = 0; i < points.length; ++i )
			System.arraycopy( points[ i ], 0, flat, 3 * i, 3 );

		return flat;
	}

	static int[] floor( final double[] v ) { return new int[] { ( int ) Math.floor( v[ 0 ] ), ( int ) Math.floor( v[ 1 ] ), ( int ) Math.floor( v[ 2 ] ) }; }

	static int[] ceil( final double[] v ) { return new int[] { ( int ) Math.ceil( v[ 0 ] ), ( int ) Math.ceil( v[ 1 ] ), ( int ) Math.ceil( v[ 2 ] ) }; }

	/** the helper itself: box and affine of ordinary and sheared view setups, corners, bounding box, containment */
	@Test
	public void extentOfOrdinaryAndShearedViews()
	{
		// an ordinary view: its image box and the identity
		final BasicViewSetup ordinary = new BasicViewSetup( 0, "0", new FinalDimensions( 100, 80, 30 ), new FinalVoxelDimensions( "px", 1, 1, 1 ) );
		final ViewExtent o = ViewExtent.of( ordinary );

		assertTrue( o.isImageBox() );
		assertArrayEquals( new long[] { 0, 0, 0 }, Intervals.minAsLongArray( o.box() ) );
		assertArrayEquals( new long[] { 99, 79, 29 }, Intervals.maxAsLongArray( o.box() ) );
		assertArrayEquals( new long[] { 100, 80, 30 }, o.size().dimensionsAsLongArray() );
		assertArrayEquals( new long[] { 100, 80, 30 }, ViewExtent.size( ordinary ).dimensionsAsLongArray() );
		assertArrayEquals( new AffineTransform3D().getRowPackedCopy(), o.boxToView().getRowPackedCopy(), 0 );
		assertArrayEquals( new AffineTransform3D().getRowPackedCopy(), o.viewToBox().getRowPackedCopy(), 0 );

		// under a registration: exactly the numbers of the image box, as they were computed before there were extents
		final AffineTransform3D model = rotation( 0.3, -0.2, 1.1, 12.5, -7.25, 3 );
		model.concatenate( scaling( 1, 1.5, 3.512 ) );

		assertArrayEquals( flat( ParallelepipedOverlap.corners( ordinary.getSize(), model ) ), flat( o.corners( model ) ), 0 );
		assertArrayEquals( minMax( model.estimateBounds( new FinalRealInterval( new double[] { 0, 0, 0 }, new double[] { 99, 79, 29 } ) ) ), minMax( o.boundingBox( model ) ), 0 );
		assertArrayEquals( minMax( SimpleBoundingBoxOverlap.getBoundingBoxReal( ordinary.getSize(), model ) ), minMax( o.boundingBox( model ) ), 0 );
		assertArrayEquals( model.getRowPackedCopy(), o.boxToWorld( model ).getRowPackedCopy(), 0 );
		assertArrayEquals( model.inverse().getRowPackedCopy(), o.worldToBox( model ).getRowPackedCopy(), 0 );

		// the corners in the order of ParallelepipedOverlap: 1, 2 and 4 are the ends of the edges along x, y and z
		assertArrayEquals( new double[] { 0, 0, 0, 99, 0, 0, 0, 79, 0, 99, 79, 0, 0, 0, 29, 99, 0, 29, 0, 79, 29, 99, 79, 29 }, flat( o.corners() ), 0 );

		// the borders belong to the extent
		assertTrue( o.contains( 0, 0, 0 ) );
		assertTrue( o.contains( new double[] { 99, 79, 29 } ) );
		assertTrue( o.contains( new RealPoint( 50.5, 3.25, 28.75 ) ) );
		assertFalse( o.contains( 99.001, 79, 29 ) );
		assertFalse( o.contains( 5, -0.001, 5 ) );
		assertFalse( o.contains( new double[] { 5, 5, 29.5 } ) );
		assertTrue( ViewExtent.contains( ordinary, new double[] { 99, 79, 29 } ) );
		assertFalse( ViewExtent.contains( ordinary, new double[] { 100, 79, 29 } ) );

		// a view setup without a size has no extent, unless the caller has the size at hand
		final BasicViewSetup noSize = new BasicViewSetup( 1, "1", null, null );

		assertNull( ViewExtent.of( noSize ) );
		assertNull( ViewExtent.of( ( BasicViewSetup ) null ) );
		assertNull( ViewExtent.size( noSize ) );
		assertNull( ViewExtent.corners( noSize, new ViewRegistration( 0, 1 ) ) );
		assertNull( ViewExtent.boundingBox( noSize, new ViewRegistration( 0, 1 ) ) );
		assertFalse( ViewExtent.contains( noSize, new double[] { 0, 0, 0 } ) );
		assertArrayEquals( new long[] { 7, 8, 9 }, ViewExtent.of( noSize, new FinalDimensions( 7, 8, 9 ) ).size().dimensionsAsLongArray() );
		assertArrayEquals( new long[] { 7, 8, 9 }, ViewExtent.of( ordinary, new FinalDimensions( 7, 8, 9 ) ).size().dimensionsAsLongArray() );
		assertArrayEquals( new long[] { 100, 80, 30 }, ViewExtent.of( ordinary, null ).size().dimensionsAsLongArray() );

		// a sheared view: the whole raw stack and the mapping of raw pixels to canvas pixels of level 0
		final ViewSetup sheared = sheared( new ArrayList<>(), 2, SHEAR, 0, RAW, new Angle( 0 ) );
		final ViewExtent s = ViewExtent.of( sheared );

		assertArrayEquals( new long[] { 194, 30, 12 }, sheared.getSize().dimensionsAsLongArray() );
		assertFalse( s.isImageBox() );
		assertArrayEquals( RAW, s.size().dimensionsAsLongArray() );
		assertArrayEquals( RAW, ViewExtent.size( sheared ).dimensionsAsLongArray() );
		assertArrayEquals( new long[] { 39, 29, 11 }, Intervals.maxAsLongArray( s.box() ) );
		assertArrayEquals( G.level0().rawToCanvas().getRowPackedCopy(), s.boxToView().getRowPackedCopy(), 0 );
		assertArrayEquals( G.level0().canvasToRaw().getRowPackedCopy(), s.viewToBox().getRowPackedCopy(), 0 );
		assertArrayEquals( RAW, ViewExtent.of( G ).size().dimensionsAsLongArray() );

		// a size the caller has at hand is that of the canvas, it is not the extent
		assertArrayEquals( RAW, ViewExtent.of( sheared, sheared.getSize() ).size().dimensionsAsLongArray() );

		// the corners in canvas pixels: the raw box, plane z shifted by 14 z
		assertArrayEquals( new double[] { 0, 0, 0, 39, 0, 0, 0, 29, 0, 39, 29, 0, 154, 0, 11, 193, 0, 11, 154, 29, 11, 193, 29, 11 }, flat( s.corners() ), 0 );

		// in its own pixels the footprint spans the canvas, which is its bounding box
		assertArrayEquals( new double[] { 0, 0, 0, 193, 29, 11 }, minMax( s.boundingBox( new AffineTransform3D() ) ), 0 );

		// between two planes the footprint is the parallelepiped: plane 0.5 holds data from x = 7 to x = 46
		assertTrue( s.contains( 7, 0, 0.5 ) );
		assertTrue( s.contains( 46, 29, 0.5 ) );
		assertFalse( s.contains( 6.9, 0, 0.5 ) );
		assertFalse( s.contains( 46.1, 0, 0.5 ) );
		assertFalse( s.contains( 20, 0, 11.01 ) );
		assertTrue( ViewExtent.contains( sheared, new double[] { 193, 29, 11 } ) );
		assertFalse( ViewExtent.contains( sheared, new double[] { 193, 29, 0 } ) );

		// under a registration: the corners and the bounding box are those of the raw stack in the canvas
		final ViewRegistration registration = new ViewRegistration( 0, 2, model );

		assertArrayEquals( flat( footprintCorners( G, model ).toArray( new double[ 0 ][] ) ), flat( s.corners( model ) ), 1e-9 );
		assertArrayEquals( flat( s.corners( model ) ), flat( ViewExtent.corners( sheared, registration ) ), 0 );
		assertArrayEquals( flat( s.corners( model ) ), flat( ParallelepipedOverlap.corners( sheared, registration ) ), 0 );

		final double[][] expected = bounds( footprintCorners( G, model ) );

		assertArrayEquals( new double[] { expected[ 0 ][ 0 ], expected[ 0 ][ 1 ], expected[ 0 ][ 2 ], expected[ 1 ][ 0 ], expected[ 1 ][ 1 ], expected[ 1 ][ 2 ] }, minMax( s.boundingBox( model ) ), 1e-9 );
		assertArrayEquals( minMax( s.boundingBox( model ) ), minMax( ViewExtent.boundingBox( sheared, registration ) ), 0 );
		assertArrayEquals( minMax( s.boundingBox( model ) ), minMax( SimpleBoundingBoxOverlap.getBoundingBoxReal( sheared, registration ) ), 0 );

		// world to box and back
		final double[] p = new double[] { 17, 4, 9 }, q = new double[ 3 ];
		s.boxToWorld( model ).apply( p, q );
		assertArrayEquals( world( G, model, 17, 4, 9 ), q, 1e-9 );
		s.worldToBox( model ).apply( q, q );
		assertArrayEquals( p, q, 1e-9 );

		// shears of both signs along x, y and both: a canvas pixel is inside exactly if it is a raw pixel, the padding is outside
		for ( final double[] shear : new double[][] { { SHEAR, 0 }, { -SHEAR, 0 }, { 0, 6.23 }, { 0, -6.23 }, { 3.4, -2 }, { -1.5, 2.5 }, { 1, 0 } } )
		{
			final long[] raw = new long[] { 9, 7, 5 };
			final ShearGeometry g = new ShearGeometry( shear[ 0 ], shear[ 1 ], raw );
			final ViewSetup setup = sheared( new ArrayList<>(), 3, shear[ 0 ], shear[ 1 ], raw, new Angle( 0 ) );
			final ViewExtent e = ViewExtent.of( setup );
			final long[] canvas = g.level0().canvasSize();

			assertArrayEquals( canvas, setup.getSize().dimensionsAsLongArray() );
			assertArrayEquals( new double[] { 0, 0, 0, canvas[ 0 ] - 1, canvas[ 1 ] - 1, canvas[ 2 ] - 1 }, minMax( e.boundingBox( new AffineTransform3D() ) ), 0 );

			long inside = 0;

			for ( long z = 0; z < canvas[ 2 ]; ++z )
				for ( long y = 0; y < canvas[ 1 ]; ++y )
					for ( long x = 0; x < canvas[ 0 ]; ++x )
					{
						final long rawX = x - g.level0().planeOffset( 0, z ), rawY = y - g.level0().planeOffset( 1, z );
						final boolean isRaw = rawX >= 0 && rawX < raw[ 0 ] && rawY >= 0 && rawY < raw[ 1 ];

						assertEquals( isRaw, e.contains( x, y, z ), "shear " + Arrays.toString( shear ) + ", canvas pixel " + x + ", " + y + ", " + z );

						if ( isRaw )
							++inside;
					}

			assertEquals( raw[ 0 ] * raw[ 1 ] * raw[ 2 ], inside );
			assertTrue( inside < canvas[ 0 ] * canvas[ 1 ] * canvas[ 2 ], "the canvas has padding" );

			// raw pixel (0, 0, 0) is where the canvas offset puts it
			assertArrayEquals( new double[] { g.level0().canvasOffset()[ 0 ], g.level0().canvasOffset()[ 1 ], 0 }, e.corners()[ 0 ], 0 );
		}

		// a shear below half a pixel per plane: the integer shear is 0, the canvas is the raw stack
		final ViewSetup small = sheared( new ArrayList<>(), 4, 0.3, -0.2, RAW, new Angle( 0 ) );

		assertTrue( ViewExtent.of( small ).isImageBox() );
		assertArrayEquals( RAW, small.getSize().dimensionsAsLongArray() );
		assertArrayEquals( RAW, ViewExtent.of( small ).size().dimensionsAsLongArray() );
	}

	/**
	 * With the image loader: the image of a view (the canvas of a sheared one) holds data exactly inside the extent of
	 * the view, on the dataset of {@link TestShearLoader} (raw stacks of 40 x 30 x 12 px without a 0, shears of both
	 * signs along x, y and both, one view setup without a shear).
	 */
	@Test
	public void theImageOfAViewHoldsDataExactlyInsideItsExtent()
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, TestShearLoader.SHEARS );
		final List< double[] > corners = new ArrayList<>();
		final List< ViewId > views = new ArrayList<>();

		for ( final ViewSetup setup : data.getSequenceDescription().getViewSetupsOrdered() )
		{
			final double[] shear = TestShearLoader.SHEARS[ setup.getId() ];
			final ViewExtent extent = ViewExtent.of( setup );

			assertArrayEquals( TestShearLoader.RAW, extent.size().dimensionsAsLongArray() );
			assertEquals( shear == null || ( Math.abs( shear[ 0 ] ) < 0.5 && Math.abs( shear[ 1 ] ) < 0.5 ), extent.isImageBox(), "view setup " + setup.getId() );

			@SuppressWarnings( "unchecked" )
			final RandomAccessibleInterval< UnsignedShortType > img = ( RandomAccessibleInterval< UnsignedShortType > ) data.getSequenceDescription().getImgLoader().getSetupImgLoader( setup.getId() ).getImage( 0 );

			// the image has the size of the view setup, the canvas
			assertArrayEquals( setup.getSize().dimensionsAsLongArray(), img.dimensionsAsLongArray() );

			final Cursor< UnsignedShortType > c = Views.iterable( img ).localizingCursor();
			long inside = 0;

			while ( c.hasNext() )
			{
				c.fwd();

				final boolean hasData = c.get().get() != 0;

				assertEquals( hasData, extent.contains( c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ),
						"view setup " + setup.getId() + ", pixel " + c.getLongPosition( 0 ) + ", " + c.getLongPosition( 1 ) + ", " + c.getLongPosition( 2 ) );

				if ( hasData )
					++inside;
			}

			assertEquals( TestShearLoader.RAW[ 0 ] * TestShearLoader.RAW[ 1 ] * TestShearLoader.RAW[ 2 ], inside );

			// the corners of the raw stack in world coordinates
			final ViewId view = new ViewId( 0, setup.getId() );
			data.getViewRegistrations().getViewRegistration( view ).updateModel();
			final AffineTransform3D model = data.getViewRegistrations().getViewRegistration( view ).getModel();

			views.add( view );
			corners.addAll( shear == null ? boxCorners( setup.getSize(), model ) : footprintCorners( new ShearGeometry( shear[ 0 ], shear[ 1 ], TestShearLoader.RAW ), model ) );
		}

		// the maximal bounding box of the dataset is the box around the raw stacks, not around the canvases: every stack
		// has its pixel (0, 0, 0) at the origin, and the calibration takes the leftover shear and the offset of the canvas out
		final BoundingBox bb = new BoundingBoxMaximal( views, data ).estimate( "extents" );

		assertArrayEquals( floor( bounds( corners )[ 0 ] ), bb.getMin() );
		assertArrayEquals( ceil( bounds( corners )[ 1 ] ), bb.getMax() );

		// 13.52 px per plane over 11 planes to either side of the 40 px (39 + 148.72), 6.23 px per plane in y (voxel size 2)
		assertArrayEquals( new int[] { -149, -66, 0 }, bb.getMin() );
		assertArrayEquals( new int[] { 188, 196, 55 }, bb.getMax() );

		// all stacks share the volume at the origin
		final SimpleBoundingBoxOverlap< ViewId > overlap = new SimpleBoundingBoxOverlap<>( data );

		for ( final ViewId a : views )
			for ( final ViewId b : views )
				if ( a != b )
				{
					assertTrue( overlap.overlaps( a, b ) );
					assertNotNull( overlap.getOverlapInterval( a, b ) );
				}
	}

	/** the maximal bounding box is the box around the corners of the extents, the overlap of groups the intersection of their bounding boxes */
	@Test
	public void fusedBoundingBoxIsTheBoxAroundTheFootprints()
	{
		// two sheared tiles and an ordinary view, all rotated about y by the angle that lays the scan flat (the footprints
		// become slabs along x) and a little about z: the canvas boxes reach far beyond the footprints in z
		final Scene scene = new Scene();
		final AffineTransform3D rotation = rotation( 0, Math.toRadians( 33.3 ), Math.toRadians( 10 ), 5.5, 0, 0 );

		for ( final double x : new double[] { 0, 36 } )
		{
			final AffineTransform3D model = tile( G, x, 0, 0 );
			model.preConcatenate( rotation );
			scene.addSheared( SHEAR, 0, RAW, model );
		}

		final AffineTransform3D ordinary = scaling( 1, 2, 3 );
		ordinary.preConcatenate( rotation );
		final ViewId box = scene.add( new long[] { 50, 20, 10 }, ordinary );

		final SpimData2 data = scene.data();

		final List< double[] > corners = new ArrayList<>();
		corners.addAll( footprintCorners( G, scene.model( scene.views.get( 0 ) ) ) );
		corners.addAll( footprintCorners( G, scene.model( scene.views.get( 1 ) ) ) );
		corners.addAll( boxCorners( scene.setup( box ).getSize(), scene.model( box ) ) );

		final BoundingBox bb = new BoundingBoxMaximal( scene.views, data ).estimate( "extents" );

		assertArrayEquals( floor( bounds( corners )[ 0 ] ), bb.getMin() );
		assertArrayEquals( ceil( bounds( corners )[ 1 ] ), bb.getMax() );

		// the box around the canvas boxes, which is what the sizes of the view setups give, is larger
		final HashMap< ViewId, Dimensions > sizes = new HashMap<>();
		final HashMap< ViewId, AffineTransform3D > models = new HashMap<>();

		for ( final ViewId view : scene.views )
		{
			sizes.put( view, scene.setup( view ).getSize() );
			models.put( view, scene.model( view ) );
		}

		final BoundingBox canvases = new BoundingBoxMaximal( scene.views, sizes, models ).estimate( "canvases" );

		assertTrue( Intervals.contains( canvases, bb ) );
		assertTrue( canvases.dimension( 2 ) > bb.dimension( 2 ) + 50 && Intervals.numElements( canvases ) > 1.5 * Intervals.numElements( bb ),
				"the box around the canvas boxes is much larger: " + Arrays.toString( canvases.dimensionsAsLongArray() ) + " and " + Arrays.toString( bb.dimensionsAsLongArray() ) );

		// the static method with the extents gives the same box as the dataset
		final HashMap< ViewId, ViewExtent > extents = new HashMap<>();
		scene.views.forEach( view -> extents.put( view, scene.extent( view ) ) );

		final double[] min = new double[ 3 ], max = new double[ 3 ];
		BoundingBoxMaximal.computeMaxBoundingBox( scene.views, extents, models, min, max );

		assertArrayEquals( bounds( corners )[ 0 ], min, 1e-9 );
		assertArrayEquals( bounds( corners )[ 1 ], max, 1e-9 );

		// ordinary views only: the box around the image boxes, the numbers of the sizes
		final Scene plain = new Scene();
		plain.add( new long[] { 100, 80, 30 }, rotation( 0.1, 0.2, 0.3, 0, 0, 0 ) );
		plain.add( new long[] { 60, 90, 20 }, translation( 70.5, -12.25, 3 ) );

		final HashMap< ViewId, Dimensions > plainSizes = new HashMap<>();
		final HashMap< ViewId, AffineTransform3D > plainModels = new HashMap<>();
		final double[] oldMin = new double[ 3 ], oldMax = new double[ 3 ];

		for ( final ViewId view : plain.views )
		{
			plainSizes.put( view, plain.setup( view ).getSize() );
			plainModels.put( view, plain.model( view ) );
		}

		BoundingBoxMaximal.computeMaxBoundingBoxDimensions( plain.views, plainSizes, plainModels, oldMin, oldMax );

		final BoundingBox plainBox = new BoundingBoxMaximal( plain.views, plain.data() ).estimate( "plain" );

		assertArrayEquals( BoundingBoxMaximal.approximateLowerBound( oldMin ), plainBox.getMin() );
		assertArrayEquals( BoundingBoxMaximal.approximateUpperBound( oldMax ), plainBox.getMax() );
		assertArrayEquals( plainBox.getMin(), new BoundingBoxMaximal( plain.views, plainSizes, plainModels ).estimate( "plain" ).getMin() );
		assertArrayEquals( plainBox.getMax(), new BoundingBoxMaximal( plain.views, plainSizes, plainModels ).estimate( "plain" ).getMax() );

		// what two groups share: two sheared tiles 36 px apart along the shear. Their footprints span x = 0 ... 187.72 and
		// x = 36 ... 223.72 in world coordinates (39 + 13.52 x 11), their canvas boxes reach 5.28 px further (0.48 x 11)
		final Scene row = new Scene();
		row.addTile( 0, 0, 0 );
		row.addTile( 36, 0, 0 );

		final List< List< ViewId > > groups = Arrays.asList( Arrays.asList( row.views.get( 0 ) ), Arrays.asList( row.views.get( 1 ) ) );
		final BoundingBox shared = new BoundingBoxMaximalGroupOverlap<>( groups, row.data() ).estimate( "shared" );

		assertArrayEquals( new int[] { 36, 0, 0 }, shared.getMin() );
		assertArrayEquals( new int[] { 188, 58, 98 }, shared.getMax() );
	}

	/** the interest points of a view that overlap another view lie inside that view's footprint, not just inside its canvas box */
	@Test
	public void interestPointFilterCountsPointsInsideTheFootprint()
	{
		// three sheared tiles 36 px apart along the shear: 4 px of the 40 px wide raw stacks overlap
		final Scene scene = new Scene();

		for ( int i = 0; i < 3; ++i )
			scene.addTile( 36 * i, 0, 0 );

		final SpimData2 data = scene.data();
		final Map< ViewId, ViewDescription > descriptions = data.getSequenceDescription().getViewDescriptions();

		// the same raw positions in every tile (none on a face of a footprint)
		final double[] xs = new double[] { 1, 2.75, 10, 20, 30, 35.5, 36.25, 37.5, 39 };
		final List< double[] > raw = new ArrayList<>();

		for ( final double x : xs )
			for ( final double y : new double[] { 3, 15.5 } )
				for ( final double z : new double[] { 0.5, 5.5, 10.5 } )
					raw.add( new double[] { x, y, z } );

		// the raw x positions that the filter keeps per tile: tile i + 1 covers x >= 36 of tile i, tile i - 1 covers x <= 3
		final double[][] kept = new double[][] { { 36.25, 37.5, 39 }, { 1, 2.75, 36.25, 37.5, 39 }, { 1, 2.75 } };

		final Map< ViewId, HashMap< String, Collection< InterestPoint > > > points = points( scene, raw );
		TransformationTools.filterForOverlappingInterestPoints( points, new HashSet<>(), scene.registrations, descriptions );

		for ( int i = 0; i < 3; ++i )
			assertEquals( xsOf( kept[ i ] ), keptX( points.get( scene.views.get( i ) ).get( "beads" ), raw ), "tile " + i );

		// the canvas box of a neighbour holds many more of the points: those would have been kept before
		int inCanvasOfAnother = 0, keptNow = 0;

		for ( final ViewId view : scene.views )
		{
			keptNow += points.get( view ).get( "beads" ).size();

			for ( final double[] r : raw )
			{
				final double[] w = world( G, scene.model( view ), r[ 0 ], r[ 1 ], r[ 2 ] );
				boolean inside = false;

				for ( final ViewId other : scene.views )
					if ( !other.equals( view ) )
					{
						final double[] c = new double[ 3 ];
						scene.model( other ).inverse().apply( w, c );
						inside |= Intervals.contains( new FinalInterval( scene.setup( other ).getSize() ), new RealPoint( c ) );
					}

				if ( inside )
					++inCanvasOfAnother;
			}
		}

		assertEquals( 6 * ( 3 + 5 + 2 ), keptNow );
		assertTrue( inCanvasOfAnother > 2 * keptNow, inCanvasOfAnother + " points lie in the canvas box of another tile, " + keptNow + " in its footprint" );

		// views of one group are not tested against each other: tile 0 keeps nothing, tile 1 what tile 2 covers
		final Map< ViewId, HashMap< String, Collection< InterestPoint > > > grouped = points( scene, raw );
		final Set< Group< ViewId > > groups = new HashSet<>();
		groups.add( new Group<>( Arrays.asList( scene.views.get( 0 ), scene.views.get( 1 ) ) ) );

		TransformationTools.filterForOverlappingInterestPoints( grouped, groups, scene.registrations, descriptions );

		assertEquals( xsOf(), keptX( grouped.get( scene.views.get( 0 ) ).get( "beads" ), raw ) );
		assertEquals( xsOf( 36.25, 37.5, 39 ), keptX( grouped.get( scene.views.get( 1 ) ).get( "beads" ), raw ) );
		assertEquals( xsOf( 1, 2.75 ), keptX( grouped.get( scene.views.get( 2 ) ).get( "beads" ), raw ) );

		// ordinary views: the points inside the image box of another view, as before. The reference is the test as it was:
		// the point in the pixels of the other view, inside [0, size - 1]
		final Scene plain = new Scene();
		plain.add( new long[] { 100, 80, 30 }, scaling( 1, 1, 3.512 ) );
		plain.add( new long[] { 100, 80, 30 }, concatenate( translation( 90.5, 3.25, -7 ), scaling( 1, 1, 3.512 ) ) );
		plain.add( new long[] { 60, 90, 20 }, concatenate( rotation( 0, 0, 0.4, 30, 60, 10 ), scaling( 1, 1, 3.512 ) ) );
		plain.add( new long[] { 60, 90, 20 }, translation( 500, 500, 500 ) );

		final Random rnd = new Random( 44 );
		final Map< ViewId, HashMap< String, Collection< InterestPoint > > > plainPoints = new HashMap<>();
		final Map< ViewId, Set< Integer > > expected = new HashMap<>();

		for ( final ViewId view : plain.views )
		{
			final List< InterestPoint > list = new ArrayList<>();
			final Set< Integer > ids = new TreeSet<>();
			final Dimensions size = plain.setup( view ).getSize();

			for ( int id = 0; id < 400; ++id )
			{
				final double[] w = new double[] { rnd.nextDouble() * ( size.dimension( 0 ) - 1 ), rnd.nextDouble() * ( size.dimension( 1 ) - 1 ), rnd.nextDouble() * ( size.dimension( 2 ) - 1 ) };
				plain.model( view ).apply( w, w );
				list.add( new InterestPoint( id, w ) );

				for ( final ViewId other : plain.views )
					if ( !other.equals( view ) )
					{
						final double[] c = new double[ 3 ];
						plain.model( other ).inverse().apply( w, c );

						if ( Intervals.contains( new FinalInterval( plain.setup( other ).getSize() ), new RealPoint( c ) ) )
							ids.add( id );
					}
			}

			final HashMap< String, Collection< InterestPoint > > labels = new HashMap<>();
			labels.put( "beads", list );
			plainPoints.put( view, labels );
			expected.put( view, ids );
		}

		TransformationTools.filterForOverlappingInterestPoints( plainPoints, new HashSet<>(), plain.registrations, plain.data().getSequenceDescription().getViewDescriptions() );

		int total = 0;

		for ( final ViewId view : plain.views )
		{
			final Set< Integer > ids = new TreeSet<>();
			plainPoints.get( view ).get( "beads" ).forEach( p -> ids.add( p.getId() ) );

			assertEquals( expected.get( view ), ids, "view " + view.getViewSetupId() );
			total += ids.size();
		}

		assertTrue( total > 50 && total < 1200, "some points overlap, most do not: " + total );
		assertTrue( plainPoints.get( plain.views.get( 3 ) ).get( "beads" ).isEmpty(), "the view far away overlaps nothing" );
	}

	static AffineTransform3D concatenate( final AffineTransform3D outer, final AffineTransform3D inner )
	{
		final AffineTransform3D t = outer.copy();
		t.concatenate( inner );
		return t;
	}

	/** the interest points of every tile at the given raw positions, in world coordinates; the id is the index of the position */
	static Map< ViewId, HashMap< String, Collection< InterestPoint > > > points( final Scene scene, final List< double[] > raw )
	{
		final Map< ViewId, HashMap< String, Collection< InterestPoint > > > points = new HashMap<>();

		for ( final ViewId view : scene.views )
		{
			final List< InterestPoint > list = new ArrayList<>();

			for ( int id = 0; id < raw.size(); ++id )
				list.add( new InterestPoint( id, world( G, scene.model( view ), raw.get( id )[ 0 ], raw.get( id )[ 1 ], raw.get( id )[ 2 ] ) ) );

			final HashMap< String, Collection< InterestPoint > > labels = new HashMap<>();
			labels.put( "beads", list );
			points.put( view, labels );
		}

		return points;
	}

	static Set< Double > xsOf( final double... xs )
	{
		final Set< Double > set = new TreeSet<>();

		for ( final double x : xs )
			set.add( x );

		return set;
	}

	/** the raw x positions of the points that were kept; all y and z positions of an x are kept or dropped together */
	static Set< Double > keptX( final Collection< InterestPoint > kept, final List< double[] > raw )
	{
		final Map< Double, Integer > count = new HashMap<>();

		for ( final InterestPoint p : kept )
			count.merge( raw.get( p.getId() )[ 0 ], 1, Integer::sum );

		for ( final Map.Entry< Double, Integer > entry : count.entrySet() )
			assertEquals( 6, entry.getValue().intValue(), "all 6 points at raw x = " + entry.getKey() );

		return new TreeSet<>( count.keySet() );
	}

	/** "move to regular grid": tiles are spaced by the raw size and the whole calibration matrix is applied to the shift */
	@Test
	public void regularGridSpacesShearedTilesByTheirRawSize()
	{
		for ( final double sign : new double[] { 1, -1 } )
		{
			final ShearGeometry g = new ShearGeometry( sign * SHEAR, 0, RAW );
			final AffineTransform3D calibration = g.calibration( CAL[ 0 ], CAL[ 1 ], CAL[ 2 ] );

			// 2 x 2 tiles with 10% overlap: 0.9 x 40 = 36 px apart in x, 0.9 x 30 = 27 px (54 in world coordinates) in y;
			// spaced by the canvas they would be 0.9 x 194 = 174.6 px apart
			Scene scene = grid( 4, sign * SHEAR );
			RegularTranformHelpers.applyToSpimData( scene.data(), groups( scene ), parameters( new int[] { 2, 2, 1 }, false ), false );

			for ( int i = 0; i < 4; ++i )
			{
				final ViewId view = scene.views.get( i );
				final List< ViewTransform > list = scene.registrations.get( view ).getTransformList();

				assertEquals( 2, list.size() );
				assertEquals( "Translation to Regular Grid", list.get( 0 ).getName() );
				assertArrayEquals( calibration.getRowPackedCopy(), list.get( 1 ).asAffine3D().getRowPackedCopy(), 0 );
				assertArrayEquals( new double[] { 1, 0, 0, 36 * ( i % 2 ), 0, 1, 0, 54 * ( i / 2 ), 0, 0, 1, 0 }, list.get( 0 ).asAffine3D().getRowPackedCopy(), 1e-9 );

				// raw pixel (0, 0, 0) of every tile is at its position in the grid, for either sign of the shear
				assertArrayEquals( new double[] { 36 * ( i % 2 ), 54 * ( i / 2 ), 0 }, world( g, scene.model( view ), 0, 0, 0 ), 1e-9 );
			}

			// neighbours in the grid overlap by 4 px of their raw stacks, the diagonal ones too
			final SimpleBoundingBoxOverlap< ViewId > overlap = scene.overlap();
			assertNotNull( overlap.getOverlapInterval( scene.views.get( 0 ), scene.views.get( 1 ) ) );
			assertNotNull( overlap.getOverlapInterval( scene.views.get( 0 ), scene.views.get( 3 ) ) );

			// two tiles on top of each other: the shift of 0.9 x 12 = 10.8 planes goes through the whole calibration
			// matrix, which carries the leftover shear (-0.48 px per plane for the positive shear), not only its diagonal
			scene = grid( 2, sign * SHEAR );
			RegularTranformHelpers.applyToSpimData( scene.data(), groups( scene ), parameters( new int[] { 1, 1, 2 }, false ), false );

			assertArrayEquals( new double[] { 0, 0, 0 }, world( g, scene.model( scene.views.get( 0 ) ), 0, 0, 0 ), 1e-9 );
			assertArrayEquals( new double[] { sign * -0.48 * 10.8, 0, 8.883 * 10.8 }, world( g, scene.model( scene.views.get( 1 ) ), 0, 0, 0 ), 1e-9 );

			// a centered grid (the rotation of the metadata is kept; these views have none): the centres of the
			// footprints are centered on the origin, i.e. raw pixel (20, 15, 6) of the four tiles on average
			scene = grid( 4, sign * SHEAR );
			RegularTranformHelpers.applyToSpimData( scene.data(), groups( scene ), parameters( new int[] { 2, 2, 1 }, true ), false );

			final double[] mean = new double[ 3 ];

			for ( int i = 0; i < 4; ++i )
			{
				final double[] center = world( g, scene.model( scene.views.get( i ) ), 20, 15, 6 );

				for ( int d = 0; d < 3; ++d )
					mean[ d ] += center[ d ] / 4;

				assertArrayEquals( new double[] { 36 * ( i % 2 ) - 18, 54 * ( i / 2 ) - 27, 0 }, center, 1e-9 );
			}

			assertArrayEquals( new double[] { 0, 0, 0 }, mean, 1e-9 );
		}

		// the helpers: the size of the grid and the translation of a view
		final ViewSetup sheared = sheared( new ArrayList<>(), 0, SHEAR, 0, RAW, new Angle( 0 ) );
		final ViewSetup ordinary = plainSetup( 1, new long[] { 100, 80, 30 }, new Angle( 0 ) );

		assertArrayEquals( RAW, RegularTranformHelpers.gridSize( sheared ).dimensionsAsLongArray() );
		assertArrayEquals( new long[] { 100, 80, 30 }, RegularTranformHelpers.gridSize( ordinary ).dimensionsAsLongArray() );

		// ordinary views: the numbers of before, the shift times the diagonal of the calibration
		final AffineTransform3D calibration = scaling( 1, 1.5, 3.512 );

		for ( final boolean keepRotation : new boolean[] { false, true } )
		{
			final Scene scene = new Scene();

			for ( int i = 0; i < 6; ++i )
				scene.add( new long[] { 101, 80, 31 }, calibration );

			final RegularTranslationParameters parameters = parameters( new int[] { 3, 2, 1 }, keepRotation );
			final List< Translation3D > positions = RegularTranformHelpers.generateRegularGrid( parameters, new FinalDimensions( 101, 80, 31 ) );

			RegularTranformHelpers.applyToSpimData( scene.data(), groups( scene ), parameters, false );

			for ( int i = 0; i < 6; ++i )
			{
				final double[] expected = new double[] {
						1, 0, 0, positions.get( i ).getTranslation( 0 ) * 1,
						0, 1, 0, positions.get( i ).getTranslation( 1 ) * 1.5,
						0, 0, 1, positions.get( i ).getTranslation( 2 ) * 3.512 };

				assertArrayEquals( expected, scene.registrations.get( scene.views.get( i ) ).getTransformList().get( 0 ).asAffine3D().getRowPackedCopy(), 0 );
				assertArrayEquals( expected, RegularTranformHelpers.gridTranslation( positions.get( i ), calibration, scene.setup( scene.views.get( i ) ), keepRotation ).getRowPackedCopy(), 0 );
			}

			// 0.9 x 101 px apart in x
			assertEquals( 90.9, positions.get( 1 ).getTranslation( 0 ) - positions.get( 0 ).getTranslation( 0 ), 1e-9 );
		}
	}

	/** n sheared tiles that only have their calibration */
	static Scene grid( final int n, final double shear )
	{
		final Scene scene = new Scene();
		final ShearGeometry g = new ShearGeometry( shear, 0, RAW );

		for ( int i = 0; i < n; ++i )
			scene.addSheared( shear, 0, RAW, g.calibration( CAL[ 0 ], CAL[ 1 ], CAL[ 2 ] ) );

		return scene;
	}

	static List< Group< ViewDescription > > groups( final Scene scene )
	{
		final SequenceDescription seq = scene.data().getSequenceDescription();
		final List< Group< ViewDescription > > groups = new ArrayList<>();

		for ( final ViewId view : scene.views )
			groups.add( new Group<>( seq.getViewDescription( view ) ) );

		return groups;
	}

	static RegularTranslationParameters parameters( final int[] steps, final boolean keepRotation )
	{
		final RegularTranslationParameters parameters = new RegularTranslationParameters();
		parameters.nDimensions = 3;
		parameters.nSteps = steps;
		parameters.overlaps = new double[] { 0.1, 0.1, 0.1 };
		parameters.dimensionOrder = new int[] { 0, 1, 2 };
		parameters.alternating = new boolean[] { false, false, false };
		parameters.increasing = new boolean[] { true, true, true };
		parameters.keepRotation = keepRotation;

		return parameters;
	}

	/** the map-back model is fitted to the top corners of the footprint, not to those of the canvas */
	@Test
	public void mapBackUsesTheCornersOfTheFootprint()
	{
		// what the registration computed for the view: a rotation and a shift
		final AffineModel3D computed = new AffineModel3D();
		final double[] m = rotation( 0.02, -0.03, 0.05, 4, -2, 7 ).getRowPackedCopy();
		computed.set( m[ 0 ], m[ 1 ], m[ 2 ], m[ 3 ], m[ 4 ], m[ 5 ], m[ 6 ], m[ 7 ], m[ 8 ], m[ 9 ], m[ 10 ], m[ 11 ] );

		for ( final double sign : new double[] { 1, -1 } )
		{
			final ShearGeometry g = new ShearGeometry( sign * SHEAR, 0, RAW );
			final ViewSetup setup = sheared( new ArrayList<>(), 0, sign * SHEAR, 0, RAW, new Angle( 0 ) );
			final AffineTransform3D registration = tile( g, 100, 50, -20 );

			// a translation maps the centre of the four corners back: the corners of the first raw plane, which the stack
			// spans from 0 to its size (40 and 30), where the integer shear puts that plane in the canvas
			final double[] before = new double[ 3 ], after = new double[ 3 ];

			for ( final double[] corner : new double[][] { { 0, 0 }, { 40, 0 }, { 0, 30 }, { 40, 30 } } )
			{
				final double[] w = world( g, registration, corner[ 0 ], corner[ 1 ], 0 );
				final double[] c = computed.apply( w );

				for ( int d = 0; d < 3; ++d )
				{
					before[ d ] += w[ d ] / 4;
					after[ d ] += c[ d ] / 4;
				}
			}

			final AffineTransform3D mapBack = TransformationTools.computeMapBackModel( ViewExtent.of( setup ), registration, computed, new TranslationModel3D() );

			assertArrayEquals( new double[] { 1, 0, 0, before[ 0 ] - after[ 0 ], 0, 1, 0, before[ 1 ] - after[ 1 ], 0, 0, 1, before[ 2 ] - after[ 2 ] }, mapBack.getRowPackedCopy(), 1e-9 );

			// the corners of the canvas (194 px wide) give another model
			final AffineTransform3D canvas = TransformationTools.computeMapBackModel( setup.getSize(), registration, computed, new TranslationModel3D() );

			assertTrue( Math.abs( canvas.get( 1, 3 ) - mapBack.get( 1, 3 ) ) > 1, "mapped back with the canvas: " + canvas + ", with the footprint: " + mapBack );

			// the size a caller has at hand (the canvas) is not the extent of a sheared view
			assertArrayEquals( mapBack.getRowPackedCopy(), TransformationTools.computeMapBackModel( ViewExtent.of( setup, setup.getSize() ), registration, computed, new TranslationModel3D() ).getRowPackedCopy(), 0 );
		}

		// an ordinary view: the model of its size, as before
		final ViewSetup ordinary = plainSetup( 1, new long[] { 100, 80, 30 }, new Angle( 0 ) );
		final AffineTransform3D registration = concatenate( translation( 10, 20, 30 ), scaling( 1, 1, 3.512 ) );

		assertArrayEquals(
				TransformationTools.computeMapBackModel( ordinary.getSize(), registration, computed, new TranslationModel3D() ).getRowPackedCopy(),
				TransformationTools.computeMapBackModel( ViewExtent.of( ordinary ), registration, computed, new TranslationModel3D() ).getRowPackedCopy(), 0 );
		assertArrayEquals(
				TransformationTools.computeMapBackModel( ordinary.getSize(), registration, computed, new RigidModel3D() ).getRowPackedCopy(),
				TransformationTools.computeMapBackModel( ViewExtent.of( ordinary, ordinary.getSize() ), registration, computed, new RigidModel3D() ).getRowPackedCopy(), 0 );
	}

	/** overlap-only detection: the partners are the views whose footprints overlap, a region is the box of the partner's footprint */
	@Test
	public void overlappingRegionsUseTheFootprintOfThePartner()
	{
		// a row of sheared tiles 36 px apart, and a tile 6 planes further along the optical axis, whose canvas box and
		// even the bounding box of its footprint overlap those of tile 0, but whose footprint does not
		final Scene scene = new Scene();

		for ( int i = 0; i < 4; ++i )
			scene.addTile( 36 * i, 0, 0 );

		final ViewId layer = scene.addTile( 0, 0, 6 * CAL[ 2 ] );
		final List< ViewId > unrotated = new ArrayList<>( scene.views );

		// a tile that is rotated against tile 0 and reaches into it (its raw pixel (5, 5, 0) lies inside tile 0)
		final AffineTransform3D rotated = tile( G, 0, 0, 0 );
		rotated.preConcatenate( rotation( 0, Math.toRadians( 20 ), 0, 30, 10, 5 ) );
		final ViewId turned = scene.addSheared( SHEAR, 0, RAW, rotated );

		final SpimData2 data = scene.data();
		final ViewId tile0 = scene.views.get( 0 );

		assertTrue( scene.extent( tile0 ).contains( viewPixels( scene.model( tile0 ), world( G, rotated, 5, 5, 0 ) ) ) );

		assertEquals( Arrays.asList( scene.views.get( 1 ), turned ), OverlappingRegions.overlapping( data, tile0, scene.views ) );
		assertEquals( Arrays.asList( tile0, scene.views.get( 2 ) ), OverlappingRegions.overlapping( data, scene.views.get( 1 ), unrotated ) );
		assertTrue( OverlappingRegions.overlapping( data, layer, unrotated ).isEmpty() );

		// the bounding boxes alone would have made all of them partners of tile 0
		for ( final ViewId view : scene.views )
			if ( !view.equals( tile0 ) )
				assertTrue( SimpleBoundingBoxOverlap.overlaps(
						SimpleBoundingBoxOverlap.getBoundingBox( scene.setup( tile0 ).getSize(), scene.model( tile0 ) ),
						SimpleBoundingBoxOverlap.getBoundingBox( scene.setup( view ).getSize(), scene.model( view ) ) ), "canvas boxes of tile 0 and view " + view.getViewSetupId() );

		// the region of tile 0 that the rotated tile covers: the box around the 8 corners of that tile's footprint in the
		// canvas of tile 0, cut to the canvas
		final Interval image = new FinalInterval( scene.setup( tile0 ).getSize() );
		final AffineTransform3D toTile0 = scene.model( tile0 ).inverse().copy();
		final List< double[] > corners = footprintCorners( G, scene.model( turned ) );
		corners.forEach( c -> toTile0.apply( c, c ) );

		final double[][] b = bounds( corners );
		final Interval expected = Intervals.intersect( new FinalInterval(
				new long[] { ( long ) Math.floor( b[ 0 ][ 0 ] ), ( long ) Math.floor( b[ 0 ][ 1 ] ), ( long ) Math.floor( b[ 0 ][ 2 ] ) },
				new long[] { ( long ) Math.ceil( b[ 1 ][ 0 ] ), ( long ) Math.ceil( b[ 1 ][ 1 ] ), ( long ) Math.ceil( b[ 1 ][ 2 ] ) } ), image );

		final Interval region = OverlappingRegions.intersection( data, tile0, turned, image, new AffineTransform3D() );

		assertArrayEquals( Intervals.minAsLongArray( expected ), Intervals.minAsLongArray( region ) );
		assertArrayEquals( Intervals.maxAsLongArray( expected ), Intervals.maxAsLongArray( region ) );

		// the box around the canvas of the rotated tile is larger
		final List< double[] > canvasCorners = boxCorners( scene.setup( turned ).getSize(), scene.model( turned ) );
		canvasCorners.forEach( c -> toTile0.apply( c, c ) );

		assertTrue( bounds( canvasCorners )[ 0 ][ 2 ] < b[ 0 ][ 2 ] - 2 || bounds( canvasCorners )[ 1 ][ 2 ] > b[ 1 ][ 2 ] + 2, "the canvas of the rotated tile reaches further in z" );

		// the neighbour in the row: its footprint spans the canvas of tile 0 from x = 36 on
		final Interval neighbour = OverlappingRegions.intersection( data, tile0, scene.views.get( 1 ), image, new AffineTransform3D() );

		assertArrayEquals( new long[] { 36, 0, 0 }, Intervals.minAsLongArray( neighbour ) );
		assertArrayEquals( new long[] { 193, 29, 11 }, Intervals.maxAsLongArray( neighbour ) );
	}

	/** the centre a view is rotated about ("apply axis" of the dataset definitions) is the centre of its footprint */
	@Test
	public void centreOfAShearedViewIsTheCentreOfItsFootprint()
	{
		for ( final double sign : new double[] { 1, -1 } )
		{
			final ShearGeometry g = new ShearGeometry( sign * SHEAR, 0, RAW );
			final Angle angle = new Angle( 0, "90", 90, new double[] { 1, 0, 0 } );

			Scene scene = new Scene();
			final ViewId sheared = scene.add( sheared( scene.setups, 0, sign * SHEAR, 0, RAW, angle ), g.calibration( CAL[ 0 ], CAL[ 1 ], CAL[ 2 ] ) );
			final ViewId ordinary = scene.add( plainSetup( 1, new long[] { 100, 80, 31 }, angle ), scaling( 1, 1, 3 ) );

			Apply_Transformation.applyAxis( scene.data() );

			// the "Center view" translation: half the raw size (20, 15, 6) where the integer shear puts it in the canvas,
			// 20 + 14 x 6 = 104 for the positive shear and 20 - 14 x 6 + 154 = 90 for the negative one
			List< ViewTransform > list = scene.registrations.get( sheared ).getTransformList();

			assertEquals( 3, list.size() );
			assertEquals( "Center view", list.get( 1 ).getName() );
			assertArrayEquals( new double[] { 1, 0, 0, sign > 0 ? -104 : -90, 0, 1, 0, -15, 0, 0, 1, -6 }, list.get( 1 ).asAffine3D().getRowPackedCopy(), 0 );

			// an ordinary view: half its size, as before
			list = scene.registrations.get( ordinary ).getTransformList();

			assertEquals( "Center view", list.get( 1 ).getName() );
			assertArrayEquals( new double[] { 1, 0, 0, -50, 0, 1, 0, -40, 0, 0, 1, -15 }, list.get( 1 ).asAffine3D().getRowPackedCopy(), 0 );

			// rotating the views of an angle about their common centre: the centre of the footprint ends up at the origin
			scene = new Scene();
			final ViewId single = scene.add( sheared( scene.setups, 0, sign * SHEAR, 0, RAW, angle ), tile( g, 100, 50, 25 ) );

			Apply_Transformation.applyAxisGrouped( scene.data() );

			final double[] center = new double[ 3 ];

			for ( int i = 0; i < 8; ++i )
			{
				final double[] w = world( g, scene.model( single ), ( i & 1 ) == 0 ? 0 : RAW[ 0 ], ( i & 2 ) == 0 ? 0 : RAW[ 1 ], ( i & 4 ) == 0 ? 0 : RAW[ 2 ] );

				for ( int d = 0; d < 3; ++d )
					center[ d ] += w[ d ] / 8;
			}

			assertArrayEquals( new double[] { 0, 0, 0 }, center, 1e-9 );
			assertTrue( Math.abs( scene.model( single ).get( 1, 2 ) ) > 1, "the view was rotated about x" );
		}
	}

	/** a world position in the pixels of a view */
	static double[] viewPixels( final AffineTransform3D model, final double[] world )
	{
		final double[] p = new double[ 3 ];
		model.inverse().apply( world, p );
		return p;
	}
}
