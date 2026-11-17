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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import mpicbg.models.PointMatch;
import mpicbg.models.Tile;
import mpicbg.models.TranslationModel3D;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.Dimensions;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalRealInterval;
import net.imglib2.RealInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.util.Pair;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.interestpointregistration.TransformationTools;
import net.preibisch.mvrecon.process.interestpointregistration.ViewNeighbors;
import net.preibisch.mvrecon.process.interestpointregistration.global.pointmatchcreating.weak.MetaDataWeakLinkCreator;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.AllToAll;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.PairwiseSetup;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.overlap.ParallelepipedOverlap;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.overlap.SimpleBoundingBoxOverlap;
import net.preibisch.mvrecon.tests.TestViewExtent.Scene;

/**
 * The exact overlap test of {@link SimpleBoundingBoxOverlap}: the bounding boxes of the extents of two views are the
 * first pass, the separating-axis test of the two extents (with a padding) decides. And what follows from it: the box
 * around what two views share ({@code getOverlapInterval}) and the weak links of the two-round global optimisation.
 *
 * <p>
 * The references do not use the code under test: the tests as they were before (the bounding boxes of the image boxes,
 * copied here), samples of one extent that are tested against the faces of the other ({@link Body#distanceTo}), and
 * the vertices of the intersection of two extents from all triples of their face planes ({@link #sharedBounds}). The
 * sheared views are those of {@link TestViewExtent}.
 * </p>
 */
public class TestExactOverlap
{
	static final long[] RAW = TestViewExtent.RAW;
	static final double SHEAR = TestViewExtent.SHEAR;
	static final double[] CAL = TestViewExtent.CAL;

	// ------------------------------------------------------------------------------------------------------------
	// the tests as they were before the extents were tested exactly: the bounding boxes of the image boxes
	// ------------------------------------------------------------------------------------------------------------

	/** the bounding box of an image box in world coordinates, rounded and expanded by 1 px per side: { min, max } */
	static int[][] oldBox( final Dimensions dims, final AffineTransform3D transform )
	{
		final RealInterval interval = oldBoxReal( dims, transform );

		final int[] minInt = new int[ 3 ];
		final int[] maxInt = new int[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			minInt[ d ] = (int)Math.round( interval.realMin( d ) ) - 1;
			maxInt[ d ] = (int)Math.round( interval.realMax( d ) ) + 1;
		}

		return new int[][] { minInt, maxInt };
	}

	static RealInterval oldBoxReal( final Dimensions dims, final AffineTransform3D transform )
	{
		return transform.estimateBounds( new FinalRealInterval( new double[] { 0, 0, 0 }, new double[] { dims.dimension( 0 ) - 1, dims.dimension( 1 ) - 1, dims.dimension( 2 ) - 1 } ) );
	}

	static boolean oldOverlaps( final int[][] bb1, final int[][] bb2 )
	{
		for ( int d = 0; d < 3; ++d )
			if ( bb1[ 0 ][ d ] < bb2[ 0 ][ d ] && bb1[ 1 ][ d ] < bb2[ 0 ][ d ] || bb1[ 0 ][ d ] > bb2[ 1 ][ d ] && bb1[ 1 ][ d ] > bb2[ 1 ][ d ] )
				return false;

		return true;
	}

	/** whether two views overlapped: the bounding boxes of their image boxes (the size of the view setup, the canvas of a sheared view) */
	static boolean oldOverlaps( final Scene s, final ViewId a, final ViewId b )
	{
		return oldOverlaps( oldBox( s.setup( a ).getSize(), s.model( a ) ), oldBox( s.setup( b ).getSize(), s.model( b ) ) );
	}

	/** the overlap interval of two views as it was: the intersection of the bounding boxes of their image boxes */
	static RealInterval oldInterval( final Scene s, final ViewId a, final ViewId b )
	{
		final Dimensions size1 = s.setup( a ).getSize(), size2 = s.setup( b ).getSize();
		final RealInterval bb1 = oldBoxReal( size1, s.model( a ) );
		final RealInterval bb2 = oldBoxReal( size2, s.model( b ) );

		final double[] min = new double[ 3 ];
		final double[] max = new double[ 3 ];

		if ( !oldOverlaps( s, a, b ) )
			return null;

		for ( int d = 0; d < 3; ++d )
		{
			min[ d ] = Math.max( bb1.realMin( d ), bb2.realMin( d ) );
			max[ d ] = Math.min( bb1.realMax( d ), bb2.realMax( d ) );

			if ( min[ d ] == max[ d ] && d == 2 && min[ d ] == 0 && size1.dimension( 2 ) == 1 && size2.dimension( 2 ) == 1 )
			{
				min[ d ] = 0.0;
				max[ d ] = 1.0;
			}
			else if ( min[ d ] == max[ d ] || max[ d ] < min[ d ] )
			{
				return null;
			}
		}

		return new FinalRealInterval( min, max );
	}

	static String key( final ViewId a, final ViewId b )
	{
		return Math.min( a.getViewSetupId(), b.getViewSetupId() ) + "-" + Math.max( a.getViewSetupId(), b.getViewSetupId() );
	}

	static Set< String > keys( final List< Pair< ViewId, ViewId > > pairs )
	{
		final Set< String > keys = new TreeSet<>();

		for ( final Pair< ViewId, ViewId > pair : pairs )
			assertTrue( keys.add( key( pair.getA(), pair.getB() ) ), "a pair twice" );

		return keys;
	}

	static Set< String > oldPairs( final Scene s )
	{
		final Set< String > keys = new TreeSet<>();

		for ( int a = 0; a < s.views.size() - 1; ++a )
			for ( int b = a + 1; b < s.views.size(); ++b )
				if ( oldOverlaps( s, s.views.get( a ), s.views.get( b ) ) )
					keys.add( key( s.views.get( a ), s.views.get( b ) ) );

		return keys;
	}

	/**
	 * The pairs of views that overlap, asked in every way there is: {@code overlaps()} for every pair, the generator
	 * of the sweep, the removal from all pairs (what BigStitcher-Spark calls), the fast path of the pairwise setups and
	 * the sequential removal. All have to agree.
	 */
	static Set< String > pairs( final Scene s )
	{
		final SimpleBoundingBoxOverlap< ViewId > overlap = s.overlap();
		final Set< String > direct = new TreeSet<>();

		for ( int a = 0; a < s.views.size() - 1; ++a )
			for ( int b = a + 1; b < s.views.size(); ++b )
			{
				final boolean overlaps = overlap.overlaps( s.views.get( a ), s.views.get( b ) );

				assertEquals( overlaps, overlap.overlaps( s.views.get( b ), s.views.get( a ) ), "overlaps() is symmetric" );

				if ( overlaps )
					direct.add( key( s.views.get( a ), s.views.get( b ) ) );
			}

		assertEquals( direct, keys( overlap.generateOverlappingPairs( s.views, new ArrayList< Group< ViewId > >() ) ), "generateOverlappingPairs()" );

		final PairwiseSetup< ViewId > removing = new AllToAll<>( new ArrayList<>( s.views ), new HashSet<>() );
		removing.definePairs();
		removing.removeNonOverlappingPairs( overlap );
		assertEquals( direct, keys( removing.getPairs() ), "definePairs() + removeNonOverlappingPairs()" );

		final PairwiseSetup< ViewId > fast = new AllToAll<>( new ArrayList<>( s.views ), new HashSet<>() );
		fast.defineOverlappingPairs( overlap );
		assertEquals( direct, keys( fast.getPairs() ), "defineOverlappingPairs()" );

		final List< Pair< ViewId, ViewId > > all = AllToAll.allPairs( s.views, new ArrayList< Group< ViewId > >() );
		PairwiseSetup.removeNonOverlappingPairs( all, overlap );
		assertEquals( direct, keys( all ), "the sequential removal" );

		return direct;
	}

	// ------------------------------------------------------------------------------------------------------------
	// brute force
	// ------------------------------------------------------------------------------------------------------------

	/** the extent of a view in world coordinates, from the view setup and the shear geometry (not from the code under test) */
	static class Body
	{
		final double[] min = new double[ 3 ], max = new double[ 3 ];
		final AffineTransform3D toWorld, toBox;

		/** the lengths of the rows of the linear part of toBox and of the columns of that of toWorld */
		final double[] rowNorm = new double[ 3 ], colNorm = new double[ 3 ];

		Body( final long[] size, final AffineTransform3D boxToWorld )
		{
			this.toWorld = boxToWorld.copy();
			this.toBox = boxToWorld.inverse().copy();

			for ( int d = 0; d < 3; ++d )
			{
				max[ d ] = size[ d ] - 1;
				rowNorm[ d ] = Math.sqrt( toBox.get( d, 0 ) * toBox.get( d, 0 ) + toBox.get( d, 1 ) * toBox.get( d, 1 ) + toBox.get( d, 2 ) * toBox.get( d, 2 ) );
				colNorm[ d ] = Math.sqrt( toWorld.get( 0, d ) * toWorld.get( 0, d ) + toWorld.get( 1, d ) * toWorld.get( 1, d ) + toWorld.get( 2, d ) * toWorld.get( 2, d ) );
			}
		}

		/** the image box of an ordinary view, the raw stack of a sheared view where the integer shear puts it in the canvas */
		static Body of( final Scene s, final ViewId view )
		{
			final ViewSetup setup = s.setup( view );
			final ShearGeometry g = ShearGeometry.of( setup );
			final AffineTransform3D toWorld = s.model( view ).copy();

			if ( g != null )
				toWorld.concatenate( g.level0().rawToCanvas() );

			return new Body( g != null ? g.rawSize() : setup.getSize().dimensionsAsLongArray(), toWorld );
		}

		/**
		 * @return how far a world position is outside of the body: the largest distance to one of its three pairs of
		 * 		faces, measured along the normal of the faces in world units; 0 for a position inside or on a face
		 */
		double outside( final double[] world )
		{
			final double[] box = new double[ 3 ];
			toBox.apply( world, box );

			double outside = 0;

			for ( int d = 0; d < 3; ++d )
				outside = Math.max( outside, Math.max( min[ d ] - box[ d ], box[ d ] - max[ d ] ) / rowNorm[ d ] );

			return outside;
		}

		/**
		 * Samples this body so that neighbouring samples are at most {@code step} world px apart along every edge (any
		 * point of the body is then within 1.5 x step of a sample) and returns the smallest {@link #outside} of a
		 * sample with respect to the other body: 0 if a sample lies in the other body, so that the two intersect.
		 */
		double distanceTo( final Body other, final double step )
		{
			final int[] n = new int[ 3 ];

			for ( int d = 0; d < 3; ++d )
				n[ d ] = Math.max( 1, ( int ) Math.ceil( ( max[ d ] - min[ d ] ) * colNorm[ d ] / step ) );

			final double[] box = new double[ 3 ], world = new double[ 3 ];
			double best = Double.MAX_VALUE;

			for ( int z = 0; z <= n[ 2 ]; ++z )
			{
				box[ 2 ] = min[ 2 ] + z * ( max[ 2 ] - min[ 2 ] ) / n[ 2 ];

				for ( int y = 0; y <= n[ 1 ]; ++y )
				{
					box[ 1 ] = min[ 1 ] + y * ( max[ 1 ] - min[ 1 ] ) / n[ 1 ];

					for ( int x = 0; x <= n[ 0 ]; ++x )
					{
						box[ 0 ] = min[ 0 ] + x * ( max[ 0 ] - min[ 0 ] ) / n[ 0 ];
						toWorld.apply( box, world );

						best = Math.min( best, other.outside( world ) );

						if ( best == 0 )
							return 0;
					}
				}
			}

			return best;
		}
	}

	/** a sample of one body lies in the other (up to rounding): the two intersect */
	static final double INSIDE = 1e-9;

	/**
	 * The bounds of what two bodies share, from the vertices of that polytope: every three of the 12 face planes of the
	 * two bodies meet in a point, which is a vertex if it lies in both bodies. (The code under test clips the faces of
	 * one body by the other.)
	 *
	 * @return { min, max }, null if no vertex was found
	 */
	static double[][] sharedBounds( final Body a, final Body b )
	{
		final double[][] normal = new double[ 12 ][];
		final double[] distance = new double[ 12 ];
		int planes = 0;

		for ( final Body body : new Body[] { a, b } )
			for ( int d = 0; d < 3; ++d )
				for ( final double bound : new double[] { body.min[ d ], body.max[ d ] } )
				{
					// the plane box[ d ] = bound in world coordinates: normal . p = distance
					normal[ planes ] = new double[] { body.toBox.get( d, 0 ), body.toBox.get( d, 1 ), body.toBox.get( d, 2 ) };
					distance[ planes++ ] = bound - body.toBox.get( d, 3 );
				}

		final double[] min = new double[] { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE };
		final double[] max = new double[] { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
		boolean any = false;

		for ( int i = 0; i < 10; ++i )
			for ( int j = i + 1; j < 11; ++j )
				for ( int k = j + 1; k < 12; ++k )
				{
					final double[] jk = cross( normal[ j ], normal[ k ] ), ki = cross( normal[ k ], normal[ i ] ), ij = cross( normal[ i ], normal[ j ] );
					final double det = dot( normal[ i ], jk );

					if ( Math.abs( det ) < 1e-9 * length( normal[ i ] ) * length( normal[ j ] ) * length( normal[ k ] ) )
						continue;

					final double[] p = new double[ 3 ];

					for ( int d = 0; d < 3; ++d )
						p[ d ] = ( distance[ i ] * jk[ d ] + distance[ j ] * ki[ d ] + distance[ k ] * ij[ d ] ) / det;

					if ( a.outside( p ) < 1e-7 && b.outside( p ) < 1e-7 )
					{
						any = true;

						for ( int d = 0; d < 3; ++d )
						{
							min[ d ] = Math.min( min[ d ], p[ d ] );
							max[ d ] = Math.max( max[ d ], p[ d ] );
						}
					}
				}

		return any ? new double[][] { min, max } : null;
	}

	static double[] cross( final double[] u, final double[] v )
	{
		return new double[] { u[ 1 ] * v[ 2 ] - u[ 2 ] * v[ 1 ], u[ 2 ] * v[ 0 ] - u[ 0 ] * v[ 2 ], u[ 0 ] * v[ 1 ] - u[ 1 ] * v[ 0 ] };
	}

	static double dot( final double[] u, final double[] v ) { return u[ 0 ] * v[ 0 ] + u[ 1 ] * v[ 1 ] + u[ 2 ] * v[ 2 ]; }

	static double length( final double[] u ) { return Math.sqrt( dot( u, u ) ); }

	/** the bounds without those of a flat polytope (two bodies that only touch share no volume) */
	static double[][] withVolume( final double[][] bounds )
	{
		if ( bounds == null )
			return null;

		for ( int d = 0; d < 3; ++d )
			if ( bounds[ 1 ][ d ] - bounds[ 0 ][ d ] < 1e-6 )
				return null;

		return bounds;
	}

	static void assertInterval( final double[][] expected, final RealInterval interval, final double delta, final String message )
	{
		if ( expected == null )
		{
			assertNull( interval, message );
			return;
		}

		assertNotNull( interval, message );
		assertArrayEquals( expected[ 0 ], interval.minAsDoubleArray(), delta, message );
		assertArrayEquals( expected[ 1 ], interval.maxAsDoubleArray(), delta, message );
	}

	static double[][] minMax( final RealInterval interval )
	{
		return interval == null ? null : new double[][] { interval.minAsDoubleArray(), interval.maxAsDoubleArray() };
	}

	// ------------------------------------------------------------------------------------------------------------
	// the scenes
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * Sheared tiles (the shear of View_A along x): a row along the shear, a second row, tile 0 continued along the
	 * scan, and tile 0 again in further layers along the optical axis.
	 */
	static Scene shearedTiles()
	{
		final Scene scene = new Scene();

		// 0 - 4: a row along the shear, 36 px apart (the raw stacks are 40 px wide, their canvases 194 px)
		for ( int i = 0; i < 5; ++i )
			scene.addTile( 36 * i, 0, 0 );

		// 5, 6: the next row, 27 raw px (54 px in world coordinates) further in y
		scene.addTile( 0, 54, 0 );
		scene.addTile( 36, 54, 0 );

		// 7 - 9: tile 0 continued along the scan (a plane is 13.52 px in x and 8.883 px in z further than the one before):
		// by 10 planes (two planes shared), by 11 planes (one plane shared, the stacks touch) and by 16 planes (apart)
		for ( final int planes : new int[] { 10, 11, 16 } )
			scene.addTile( SHEAR * planes, 0, CAL[ 2 ] * planes );

		// 10, 11: tile 0 in another layer, 2 and 6 planes along the optical axis (the footprint of the latter is 81 px
		// away from that of tile 0 in every plane they have in common)
		scene.addTile( 0, 0, 2 * CAL[ 2 ] );
		scene.addTile( 0, 0, 6 * CAL[ 2 ] );

		return scene;
	}

	static boolean overlaps( final Scene s, final int a, final int b )
	{
		return s.overlap().overlaps( s.views.get( a ), s.views.get( b ) );
	}

	static RealInterval interval( final Scene s, final int a, final int b )
	{
		return s.overlap().getOverlapInterval( s.views.get( a ), s.views.get( b ) );
	}

	static AffineTransform3D randomRotation( final Random rnd, final double maxAngle, final double maxShift )
	{
		return TestViewExtent.rotation(
				( 2 * rnd.nextDouble() - 1 ) * maxAngle, ( 2 * rnd.nextDouble() - 1 ) * maxAngle, ( 2 * rnd.nextDouble() - 1 ) * maxAngle,
				( 2 * rnd.nextDouble() - 1 ) * maxShift, ( 2 * rnd.nextDouble() - 1 ) * maxShift, ( 2 * rnd.nextDouble() - 1 ) * maxShift );
	}

	/**
	 * Two random views near each other: sheared along x, y or both with either sign or not at all, calibrated, shifted
	 * (by up to 60, 25 and 30 px times {@code spread}) and sometimes rotated.
	 */
	static Scene randomShearedPair( final Random rnd, final double spread )
	{
		final Scene s = new Scene();

		for ( int v = 0; v < 2; ++v )
		{
			final long[] raw = new long[] { 12 + rnd.nextInt( 12 ), 10 + rnd.nextInt( 10 ), 4 + rnd.nextInt( 5 ) };
			final double[] shear = new double[ 2 ];

			for ( int d = 0; d < 2; ++d )
				shear[ d ] = rnd.nextInt( 3 ) == 0 ? 0 : ( rnd.nextBoolean() ? 1 : -1 ) * ( 0.6 + 13 * rnd.nextDouble() );

			if ( v == 0 && shear[ 0 ] == 0 && shear[ 1 ] == 0 )
				shear[ 0 ] = 6.23;

			final AffineTransform3D model = new ShearGeometry( shear[ 0 ], shear[ 1 ], raw ).calibration( 1, 1 + rnd.nextDouble(), 2 + 6 * rnd.nextDouble() );

			if ( rnd.nextInt( 3 ) == 0 )
				model.preConcatenate( randomRotation( rnd, 0.5, 0 ) );

			model.preConcatenate( TestViewExtent.translation( ( 2 * rnd.nextDouble() - 1 ) * 60 * spread, ( 2 * rnd.nextDouble() - 1 ) * 25 * spread, ( 2 * rnd.nextDouble() - 1 ) * 30 * spread ) );

			if ( shear[ 0 ] == 0 && shear[ 1 ] == 0 )
				s.add( raw, model );
			else
				s.addSheared( shear[ 0 ], shear[ 1 ], raw, model );
		}

		return s;
	}

	// ------------------------------------------------------------------------------------------------------------
	// the tests
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * Tiles along the world axes that differ by translations (and scalings): the pairs are exactly those of the
	 * bounding boxes, as before. Grids with every kind of gap between the tiles (overlapping, touching, one and two
	 * pixels apart, and positions around the limit of the rounded boxes), with and without a calibration, at whole
	 * and at fractional positions; and random boxes.
	 */
	@Test
	public void axisAlignedTilesKeepThePairsOfTheirBoundingBoxes()
	{
		final long[] size = new long[] { 100, 80, 20 };

		// whole pixels: tiles that just touch (the last pixel of one and the first pixel of the next are neighbours,
		// 1 px apart) and tiles with one empty pixel in between keep their pair, with two empty pixels they have none
		for ( int d = 0; d < 3; ++d )
			for ( int gap = 1; gap <= 3; ++gap )
			{
				final double[] shift = new double[ 3 ], diagonal = new double[ 3 ];

				for ( int e = 0; e < 3; ++e )
				{
					shift[ e ] = e == d ? size[ e ] - 1 + gap : 0;
					diagonal[ e ] = size[ e ] - 1 + gap;
				}

				final Scene scene = new Scene();
				scene.add( size, new AffineTransform3D() );
				scene.add( size, TestViewExtent.translation( shift[ 0 ], shift[ 1 ], shift[ 2 ] ) );
				scene.add( size, TestViewExtent.translation( diagonal[ 0 ], diagonal[ 1 ], diagonal[ 2 ] ) );

				assertEquals( gap <= 2, oldOverlaps( scene, scene.views.get( 0 ), scene.views.get( 1 ) ) );
				assertEquals( gap <= 2, overlaps( scene, 0, 1 ), "tiles " + gap + " px apart along dimension " + d );
				assertEquals( gap <= 2, overlaps( scene, 0, 2 ), "tiles " + gap + " px apart along the diagonal" );
				assertEquals( oldPairs( scene ), pairs( scene ) );

				// touching tiles share no volume
				assertNull( interval( scene, 0, 1 ) );
			}

		// the gap in world px between the last pixel of a tile and the first pixel of its neighbour in the grid
		final double[] gaps = new double[] { -9.5, 0, 0.5, 1, 1.5, 2, 2.25, 2.49, 2.5, 2.51, 2.75, 2.99, 3, 3.01, 3.5, 4, 10 };

		int scenes = 0, pairs = 0, apart = 0;

		for ( final double[] cal : new double[][] { { 1, 1, 1 }, { 1, 1, 3.512 }, { 0.5, 1.25, 2.7 } } )
			for ( final double origin : new double[] { 0, 0.25, 0.5, 0.75, 1.0 / 3 } )
				for ( final double gapX : gaps )
					for ( final double gapY : new double[] { -8, 1, 2.5, 3 } )
					{
						// 3 x 3 x 2 tiles
						final Scene scene = new Scene();

						for ( int k = 0; k < 2; ++k )
							for ( int j = 0; j < 3; ++j )
								for ( int i = 0; i < 3; ++i )
									scene.add( size, TestViewExtent.concatenate(
											TestViewExtent.translation(
													origin + i * ( cal[ 0 ] * ( size[ 0 ] - 1 ) + gapX ),
													origin + j * ( cal[ 1 ] * ( size[ 1 ] - 1 ) + gapY ),
													origin + k * ( cal[ 2 ] * ( size[ 2 ] - 1 ) + 2 ) ),
											TestViewExtent.scaling( cal[ 0 ], cal[ 1 ], cal[ 2 ] ) ) );

						final SimpleBoundingBoxOverlap< ViewId > overlap = scene.overlap();

						for ( int a = 0; a < scene.views.size() - 1; ++a )
							for ( int b = a + 1; b < scene.views.size(); ++b )
							{
								final boolean old = oldOverlaps( scene, scene.views.get( a ), scene.views.get( b ) );

								assertEquals( old, overlap.overlaps( scene.views.get( a ), scene.views.get( b ) ),
										"calibration " + Arrays.toString( cal ) + ", origin " + origin + ", gaps " + gapX + " and " + gapY + ", tiles " + a + " and " + b );

								if ( old )
									++pairs;
								else
									++apart;
							}

						// the generators for some of the grids
						if ( scenes++ % 37 == 0 )
							assertEquals( oldPairs( scene ), pairs( scene ) );
					}

		assertTrue( pairs > 20000 && apart > 20000, pairs + " pairs, " + apart + " pairs of tiles that do not overlap" );

		// random boxes: any size, scaled (also mirrored) and shifted, half of them on a raster of quarter pixels with
		// whole scalings, where the rounding of the boxes matters most
		final Random rnd = new Random( 7 );
		final Scene random = new Scene();

		for ( int i = 0; i < 300; ++i )
		{
			final long[] s = new long[] { 10 + rnd.nextInt( 50 ), 10 + rnd.nextInt( 50 ), 5 + rnd.nextInt( 30 ) };
			final double[] scale = new double[ 3 ], shift = new double[ 3 ];

			for ( int d = 0; d < 3; ++d )
			{
				if ( i % 2 == 0 )
				{
					scale[ d ] = new double[] { 1, 1, 2, 3, -1 }[ rnd.nextInt( 5 ) ];
					shift[ d ] = Math.round( rnd.nextDouble() * 250 * 4 ) / 4.0;
				}
				else
				{
					scale[ d ] = ( rnd.nextInt( 4 ) == 0 ? -1 : 1 ) * ( 0.5 + 2 * rnd.nextDouble() );
					shift[ d ] = rnd.nextDouble() * 250;
				}
			}

			random.add( s, TestViewExtent.concatenate( TestViewExtent.translation( shift[ 0 ], shift[ 1 ], shift[ 2 ] ), TestViewExtent.scaling( scale[ 0 ], scale[ 1 ], scale[ 2 ] ) ) );
		}

		final Set< String > randomPairs = pairs( random );

		assertEquals( oldPairs( random ), randomPairs );
		assertTrue( randomPairs.size() > 500 && randomPairs.size() < 40000, randomPairs.size() + " of 44850 pairs overlap" );

		// boxes turned by quarter turns are boxes along the world axes as well (the rotations are not exact to the last bit)
		final Scene turned = new Scene();

		for ( int i = 0; i < 200; ++i )
		{
			final AffineTransform3D model = new AffineTransform3D();

			for ( int turns = rnd.nextInt( 3 ); turns > 0; --turns )
				model.rotate( rnd.nextInt( 3 ), ( 1 + rnd.nextInt( 3 ) ) * Math.PI / 2 );

			model.preConcatenate( TestViewExtent.translation( Math.round( rnd.nextDouble() * 120 * 4 ) / 4.0, Math.round( rnd.nextDouble() * 120 * 4 ) / 4.0, Math.round( rnd.nextDouble() * 120 * 4 ) / 4.0 ) );
			turned.add( new long[] { 10 + rnd.nextInt( 50 ), 10 + rnd.nextInt( 50 ), 5 + rnd.nextInt( 30 ) }, model );
		}

		final Set< String > turnedPairs = pairs( turned );

		assertEquals( oldPairs( turned ), turnedPairs );
		assertTrue( turnedPairs.size() > 500 && turnedPairs.size() < 19000, turnedPairs.size() + " of 19900 pairs overlap" );
	}

	/**
	 * Rotated views lose the pairs whose bounding boxes overlap but whose volumes do not. Everything that is close
	 * keeps its pair, nothing that is further apart than the padding allows has one.
	 */
	@Test
	public void rotatedViewsLoseThePairsOfTheirBoundingBoxes()
	{
		// a box, and a second one that is turned by 45 degrees about its centre and sits off the corner of the first:
		// its bounding box reaches over that corner (x and y from 89 to 229), the box itself is 35 px away from it
		final long[] size = new long[] { 100, 100, 10 };
		final AffineTransform3D turned = new AffineTransform3D();
		turned.translate( -49.5, -49.5, 0 );
		turned.rotate( 2, Math.PI / 4 );

		Scene scene = new Scene();
		scene.add( size, new AffineTransform3D() );
		scene.add( size, TestViewExtent.concatenate( TestViewExtent.translation( 159, 159, 0 ), turned ) );

		assertTrue( oldOverlaps( scene, scene.views.get( 0 ), scene.views.get( 1 ) ) );
		assertFalse( overlaps( scene, 0, 1 ) );
		assertNull( interval( scene, 0, 1 ) );
		assertTrue( pairs( scene ).isEmpty() );

		// 30 px closer in x and y the corner of the first box is inside the turned one
		scene = new Scene();
		scene.add( size, new AffineTransform3D() );
		scene.add( size, TestViewExtent.concatenate( TestViewExtent.translation( 129, 129, 0 ), turned ) );

		assertTrue( overlaps( scene, 0, 1 ) );
		assertEquals( 1, pairs( scene ).size() );

		// what they share is a triangle at the corner (99, 99) of the first box, cut off by an edge of the turned one
		// (its centre is at 129, 129 and its edges are 49.5 x sqrt( 2 ) = 70 px from it along x and y): x + y = 188
		final double cut = 2 * 129 - 49.5 * Math.sqrt( 2 ) - 99;

		assertEquals( 89, cut, 0.01 );
		assertInterval( new double[][] { { cut, cut, 0 }, { 99, 99, 9 } }, interval( scene, 0, 1 ), 1e-9, "the triangle at the corner" );

		// random boxes that are rotated and shifted against each other
		final Random rnd = new Random( 11 );
		int lost = 0, both = 0, none = 0;

		for ( int i = 0; i < 120; ++i )
		{
			final Scene s = new Scene();
			final ViewId a = s.add( new long[] { 20 + rnd.nextInt( 30 ), 15 + rnd.nextInt( 25 ), 8 + rnd.nextInt( 12 ) }, randomRotation( rnd, Math.PI, 0 ) );
			final ViewId b = s.add( new long[] { 20 + rnd.nextInt( 30 ), 15 + rnd.nextInt( 25 ), 8 + rnd.nextInt( 12 ) }, randomRotation( rnd, Math.PI, 45 ) );

			final boolean overlaps = s.overlap().overlaps( a, b );
			final boolean old = oldOverlaps( s, a, b );
			final double distance = Math.min( Body.of( s, a ).distanceTo( Body.of( s, b ), 0.5 ), Body.of( s, b ).distanceTo( Body.of( s, a ), 0.5 ) );

			// a point of one box that is within 1 px of all faces of the other is less than 2 px away from it
			if ( distance <= 1 )
				assertTrue( overlaps, "two boxes that are " + distance + " px apart" );

			// two boxes pass the exact test only if one comes within the padding (3 px) of all faces of the other;
			// the samples are up to 0.75 px from any point
			if ( overlaps )
				assertTrue( distance <= 3.8, "two boxes that are " + distance + " px apart" );

			// never a pair that the bounding boxes did not have
			if ( overlaps )
				assertTrue( old );

			assertEquals( overlaps ? 1 : 0, pairs( s ).size() );

			if ( overlaps )
				++both;
			else if ( old )
				++lost;
			else
				++none;
		}

		assertTrue( lost >= 5 && both >= 20 && none >= 5, lost + " pairs lost, " + both + " kept, " + none + " never were pairs" );
	}

	/**
	 * Sheared tiles side by side, continued along the scan and stacked in layers overlap or not as their footprints
	 * do: there are pairs whose canvas boxes intersect while their footprints are far apart, never the other way round.
	 */
	@Test
	public void shearedTilesOverlapAsTheirFootprintsDo()
	{
		final Scene scene = shearedTiles();
		final Set< String > pairs = pairs( scene );

		// along the shear: neighbours overlap by 4 px. The canvas of a tile is 194 px wide, so the canvas boxes of all
		// five tiles of the row intersect, but the footprints of tiles that are not neighbours are 33 px apart along x
		// (18 px across the gap between their slanted faces)
		for ( int a = 0; a < 5; ++a )
			for ( int b = a + 1; b < 5; ++b )
			{
				assertEquals( b == a + 1, pairs.contains( a + "-" + b ), "tiles " + a + " and " + b + " of the row" );
				assertTrue( oldOverlaps( scene, scene.views.get( a ), scene.views.get( b ) ), "canvas boxes of tiles " + a + " and " + b + " of the row" );
			}

		// the next row: the neighbour in y and the diagonal one
		assertTrue( pairs.contains( "0-5" ) );
		assertTrue( pairs.contains( "0-6" ) );
		assertTrue( pairs.contains( "1-5" ) );
		assertFalse( pairs.contains( "2-5" ) );

		// continued along the scan: two shared planes, one shared plane (the stacks touch, which keeps the pair), apart
		assertTrue( pairs.contains( "0-7" ) );
		assertTrue( pairs.contains( "0-8" ) );
		assertFalse( pairs.contains( "0-9" ) );

		// layers: two planes along the optical axis the footprints still overlap; six planes along it they are 81 px
		// apart in every plane, although the canvas boxes and even the bounding boxes of the footprints intersect
		assertTrue( pairs.contains( "0-10" ) );
		assertFalse( pairs.contains( "0-11" ) );
		assertTrue( oldOverlaps( scene, scene.views.get( 0 ), scene.views.get( 11 ) ) );
		assertTrue( SimpleBoundingBoxOverlap.overlaps(
				SimpleBoundingBoxOverlap.getBoundingBox( scene.setup( scene.views.get( 0 ) ), scene.registrations.get( scene.views.get( 0 ) ) ),
				SimpleBoundingBoxOverlap.getBoundingBox( scene.setup( scene.views.get( 11 ) ), scene.registrations.get( scene.views.get( 11 ) ) ) ) );

		// every pair against the footprints themselves: samples of one raw stack inside the other
		final SpimData2 data = scene.data();
		final Map< ViewId, Set< ViewId > > neighbours = ViewNeighbors.overlappingViews( data, scene.views );
		int canvasOnly = 0, intersecting = 0;

		for ( int a = 0; a < scene.views.size() - 1; ++a )
			for ( int b = a + 1; b < scene.views.size(); ++b )
			{
				final ViewId viewA = scene.views.get( a ), viewB = scene.views.get( b );
				final boolean overlaps = pairs.contains( a + "-" + b );
				final double distance = Body.of( scene, viewA ).distanceTo( Body.of( scene, viewB ), 1.0 );

				if ( distance < INSIDE )
				{
					assertTrue( overlaps, "the footprints of tiles " + a + " and " + b + " intersect" );
					++intersecting;
				}

				if ( overlaps )
					assertTrue( distance <= 3 + 1.5 + 0.1, "the footprints of tiles " + a + " and " + b + " are " + distance + " px apart" );

				// never a pair without intersecting canvas boxes
				if ( overlaps )
					assertTrue( oldOverlaps( scene, viewA, viewB ) );
				else if ( oldOverlaps( scene, viewA, viewB ) )
					++canvasOnly;

				// the neighbours of the explorer are these pairs; its query for some views asks without the padding
				assertEquals( overlaps, neighbours.get( viewA ).contains( viewB ) );
				assertEquals( overlaps, neighbours.get( viewB ).contains( viewA ) );

				final boolean touches = ViewNeighbors.overlappingFor( data, Arrays.asList( viewA ), scene.views ).contains( viewB );

				assertEquals( distance < INSIDE, touches, "the footprints of tiles " + a + " and " + b + " intersect" );
			}

		assertTrue( intersecting >= 10 && canvasOnly >= 15, intersecting + " pairs of footprints intersect, " + canvasOnly + " more pairs of canvas boxes do" );

		// random pairs: shears of either sign along x, y or both, different stacks and calibrations, rotations
		final Random rnd = new Random( 5 );
		int both = 0, lost = 0, none = 0;

		for ( int i = 0; i < 200; ++i )
		{
			final Scene s = randomShearedPair( rnd, 1 );
			final ViewId a = s.views.get( 0 ), b = s.views.get( 1 );

			final boolean overlaps = s.overlap().overlaps( a, b );
			final boolean old = oldOverlaps( s, a, b );
			final double distance = Body.of( s, a ).distanceTo( Body.of( s, b ), 0.5 );

			if ( distance < INSIDE )
				assertTrue( overlaps, "pair " + i + ": the footprints intersect" );

			if ( overlaps )
				assertTrue( distance <= 3.8, "pair " + i + ": the footprints are " + distance + " px apart" );

			if ( overlaps )
				assertTrue( old, "pair " + i + ": never a pair without intersecting canvas boxes" );

			assertEquals( overlaps ? 1 : 0, pairs( s ).size() );

			if ( overlaps )
				++both;
			else if ( old )
				++lost;
			else
				++none;
		}

		assertTrue( both >= 20 && lost >= 20, both + " pairs of footprints overlap, " + lost + " more pairs of canvas boxes do, " + none + " pairs are apart" );
	}

	/**
	 * {@code getOverlapInterval}: the box around what two extents share. For boxes along the world axes the numbers of
	 * before; for rotated and sheared views the bounds of the polytope; null exactly when there is no volume.
	 */
	@Test
	public void overlapIntervalIsTheBoxAroundWhatTwoExtentsShare()
	{
		// boxes along the world axes: the intersection of the two bounding boxes, to the last bit as it was
		final long[] size = new long[] { 100, 80, 20 };
		int intervals = 0, nulls = 0;

		for ( final double[] cal : new double[][] { { 1, 1, 1 }, { 0.5, 1.25, 3.512 } } )
			for ( final double origin : new double[] { 0, 0.25, 1.0 / 3 } )
				for ( final double gap : new double[] { -9.5, -0.5, 0, 0.5, 1, 2, 2.5, 3, 4 } )
				{
					final Scene scene = new Scene();

					for ( int k = 0; k < 2; ++k )
						for ( int j = 0; j < 2; ++j )
							for ( int i = 0; i < 3; ++i )
								scene.add( size, TestViewExtent.concatenate(
										TestViewExtent.translation(
												origin + i * ( cal[ 0 ] * ( size[ 0 ] - 1 ) + gap ),
												origin + j * ( cal[ 1 ] * ( size[ 1 ] - 1 ) - 7.25 ),
												origin + k * ( cal[ 2 ] * ( size[ 2 ] - 1 ) + gap ) ),
										TestViewExtent.scaling( cal[ 0 ], cal[ 1 ], cal[ 2 ] ) ) );

					for ( int a = 0; a < scene.views.size() - 1; ++a )
						for ( int b = a + 1; b < scene.views.size(); ++b )
						{
							final RealInterval old = oldInterval( scene, scene.views.get( a ), scene.views.get( b ) );

							assertInterval( minMax( old ), interval( scene, a, b ), 0, "calibration " + Arrays.toString( cal ) + ", origin " + origin + ", gap " + gap + ", tiles " + a + " and " + b );

							if ( old == null )
								++nulls;
							else
								++intervals;
						}
				}

		assertTrue( intervals > 500 && nulls > 500, intervals + " intervals, " + nulls + " pairs without one" );

		// 2d: two single planes in the plane z = 0 share an area, which gets a thickness of 1
		Scene scene = new Scene();
		scene.add( new long[] { 100, 80, 1 }, new AffineTransform3D() );
		scene.add( new long[] { 100, 80, 1 }, TestViewExtent.translation( 90.5, 10, 0 ) );
		scene.add( new long[] { 100, 80, 1 }, TestViewExtent.translation( 90.5, 10, 5 ) );
		scene.add( new long[] { 100, 80, 20 }, TestViewExtent.translation( 10, 10, -5 ) );

		assertInterval( new double[][] { { 90.5, 10, 0 }, { 99, 79, 1 } }, interval( scene, 0, 1 ), 0, "two planes" );

		for ( int a = 0; a < 3; ++a )
			for ( int b = a + 1; b < 4; ++b )
				assertInterval( minMax( oldInterval( scene, scene.views.get( a ), scene.views.get( b ) ) ), interval( scene, a, b ), 0, "2d, views " + a + " and " + b );

		// two planes that are rotated against each other in their plane: the bounds of the area, with the same thickness
		scene = new Scene();
		scene.add( new long[] { 100, 100, 1 }, new AffineTransform3D() );

		final AffineTransform3D turned = new AffineTransform3D();
		turned.translate( -49.5, -49.5, 0 );
		turned.rotate( 2, Math.PI / 4 );

		scene.add( new long[] { 100, 100, 1 }, TestViewExtent.concatenate( TestViewExtent.translation( 129, 129, 0 ), turned ) );

		final double cut = 2 * 129 - 49.5 * Math.sqrt( 2 ) - 99;

		assertInterval( new double[][] { { cut, cut, 0 }, { 99, 99, 1 } }, interval( scene, 0, 1 ), 1e-9, "two planes, one turned" );

		// sheared tiles: the bounds of what the footprints share
		scene = shearedTiles();

		// neighbours along the shear share x = 36 ... 39 of tile 0 in every plane: up to 39 + 13.52 x 11 in world coordinates
		assertInterval( new double[][] { { 36, 0, 0 }, { 39 + SHEAR * 11, 58, CAL[ 2 ] * 11 } }, interval( scene, 0, 1 ), 1e-9, "neighbours along the shear" );

		// the neighbour in y shares y = 27 ... 29 (54 ... 58 in world coordinates), the diagonal one both
		assertInterval( new double[][] { { 0, 54, 0 }, { 39 + SHEAR * 11, 58, CAL[ 2 ] * 11 } }, interval( scene, 0, 5 ), 1e-9, "neighbours in y" );
		assertInterval( new double[][] { { 36, 54, 0 }, { 39 + SHEAR * 11, 58, CAL[ 2 ] * 11 } }, interval( scene, 0, 6 ), 1e-9, "diagonal neighbours" );

		// continued along the scan by 10 planes: the planes 10 and 11 of tile 0
		assertInterval( new double[][] { { SHEAR * 10, 0, CAL[ 2 ] * 10 }, { 39 + SHEAR * 11, 58, CAL[ 2 ] * 11 } }, interval( scene, 0, 7 ), 1e-9, "continued along the scan" );

		// one shared plane: the stacks touch, they overlap (with the padding) but share no volume
		assertTrue( overlaps( scene, 0, 8 ) );
		assertNull( interval( scene, 0, 8 ) );

		// the layer 2 planes along the optical axis: in the planes 2 ... 11 of tile 0 its pixels x = 0 ... 39 - 2 x 13.52
		assertInterval( new double[][] { { SHEAR * 2, 0, CAL[ 2 ] * 2 }, { 39 - SHEAR * 2 + SHEAR * 11, 58, CAL[ 2 ] * 11 } }, interval( scene, 0, 10 ), 1e-9, "the next layer" );

		// canvas boxes that intersect while the footprints do not: no interval
		assertNull( interval( scene, 0, 2 ) );
		assertNull( interval( scene, 0, 4 ) );
		assertNull( interval( scene, 0, 11 ) );
		assertNotNull( oldInterval( scene, scene.views.get( 0 ), scene.views.get( 11 ) ) );

		// all pairs of the tiles against the vertices of what their footprints share; null if that has no volume
		for ( int a = 0; a < scene.views.size() - 1; ++a )
			for ( int b = a + 1; b < scene.views.size(); ++b )
			{
				final ViewId viewA = scene.views.get( a ), viewB = scene.views.get( b );
				final RealInterval interval = interval( scene, a, b );

				assertInterval( withVolume( sharedBounds( Body.of( scene, viewA ), Body.of( scene, viewB ) ) ), interval, 1e-6, "tiles " + a + " and " + b );
				assertInterval( minMax( interval ), interval( scene, b, a ), 1e-9, "tiles " + b + " and " + a );
				assertInterval( minMax( interval ), SimpleBoundingBoxOverlap.getOverlapInterval( scene.extent( viewA ), scene.model( viewA ), scene.extent( viewB ), scene.model( viewB ) ), 0, "the static method" );

				// null exactly when the footprints share no volume
				assertEquals( interval != null, ParallelepipedOverlap.interiorsIntersect( scene.extent( viewA ).corners( scene.model( viewA ) ), scene.extent( viewB ).corners( scene.model( viewB ) ) ) );

				// and only views that overlap have one
				if ( interval != null )
					assertTrue( overlaps( scene, a, b ) );
			}

		// random pairs: rotated boxes, and sheared, calibrated and rotated views
		final Random rnd = new Random( 3 );
		int shared = 0, apart = 0, smaller = 0;

		for ( int i = 0; i < 400; ++i )
		{
			final Scene s;

			if ( i % 2 == 0 )
			{
				s = new Scene();
				s.add( new long[] { 20 + rnd.nextInt( 30 ), 15 + rnd.nextInt( 25 ), 8 + rnd.nextInt( 12 ) }, randomRotation( rnd, Math.PI, 0 ) );
				s.add( new long[] { 20 + rnd.nextInt( 30 ), 15 + rnd.nextInt( 25 ), 8 + rnd.nextInt( 12 ) }, randomRotation( rnd, Math.PI, 25 ) );
			}
			else
			{
				s = randomShearedPair( rnd, 0.4 );
			}

			final ViewId a = s.views.get( 0 ), b = s.views.get( 1 );
			final Body bodyA = Body.of( s, a ), bodyB = Body.of( s, b );
			final RealInterval interval = s.overlap().getOverlapInterval( a, b );

			assertInterval( sharedBounds( bodyA, bodyB ), interval, 1e-6, "pair " + i );
			assertEquals( interval != null, ParallelepipedOverlap.interiorsIntersect( s.extent( a ).corners( s.model( a ) ), s.extent( b ).corners( s.model( b ) ) ), "pair " + i );

			if ( interval == null )
			{
				++apart;
				continue;
			}

			++shared;
			assertTrue( s.overlap().overlaps( a, b ), "pair " + i );

			// it lies inside the bounding boxes of both extents, and is usually smaller than their intersection
			final RealInterval boxA = s.extent( a ).boundingBox( s.model( a ) ), boxB = s.extent( b ).boundingBox( s.model( b ) );
			double volume = 1, boxes = 1;

			for ( int d = 0; d < 3; ++d )
			{
				assertTrue( interval.realMin( d ) >= Math.max( boxA.realMin( d ), boxB.realMin( d ) ) - 1e-9, "pair " + i );
				assertTrue( interval.realMax( d ) <= Math.min( boxA.realMax( d ), boxB.realMax( d ) ) + 1e-9, "pair " + i );

				volume *= interval.realMax( d ) - interval.realMin( d );
				boxes *= Math.min( boxA.realMax( d ), boxB.realMax( d ) ) - Math.max( boxA.realMin( d ), boxB.realMin( d ) );
			}

			if ( volume < 0.9 * boxes )
				++smaller;
		}

		assertTrue( shared >= 80 && apart >= 40 && smaller >= 40, shared + " pairs share a volume, " + apart + " do not; " + smaller + " intervals are smaller than the intersection of the bounding boxes" );

		// the geometry on its own: a box inside another one, the same box twice, a box and a plane through it
		final RealInterval outer = new FinalRealInterval( new double[] { 0, 0, 0 }, new double[] { 99, 79, 29 } );
		final RealInterval inner = new FinalRealInterval( new double[] { 0, 0, 0 }, new double[] { 9, 9, 9 } );
		final RealInterval plane = new FinalRealInterval( new double[] { 0, 0, 0 }, new double[] { 199, 199, 0 } );
		final AffineTransform3D identity = new AffineTransform3D();

		assertInterval( new double[][] { { 20, 30, 10 }, { 29, 39, 19 } }, ParallelepipedOverlap.intersectionBounds( outer, identity, inner, TestViewExtent.translation( 20, 30, 10 ) ), 0, "a box inside another" );
		assertInterval( new double[][] { { 20, 30, 10 }, { 29, 39, 19 } }, ParallelepipedOverlap.intersectionBounds( inner, TestViewExtent.translation( 20, 30, 10 ), outer, identity ), 0, "a box inside another" );
		assertInterval( new double[][] { { 0, 0, 0 }, { 99, 79, 29 } }, ParallelepipedOverlap.intersectionBounds( outer, identity, outer, identity ), 0, "the same box" );
		assertInterval( new double[][] { { 0, 0, 12.5 }, { 99, 79, 12.5 } }, ParallelepipedOverlap.intersectionBounds( outer, identity, plane, TestViewExtent.translation( -50, -50, 12.5 ) ), 0, "a plane through a box" );
		assertNull( ParallelepipedOverlap.intersectionBounds( outer, identity, inner, TestViewExtent.translation( 200, 0, 0 ) ) );

		// touching, and without a volume: two boxes that share a face intersect, but not their interiors; a plane has none
		final double[][] box = ParallelepipedOverlap.corners( new FinalDimensions( 100, 80, 30 ), identity );
		final double[][] next = ParallelepipedOverlap.corners( new FinalDimensions( 100, 80, 30 ), TestViewExtent.translation( 99, 0, 0 ) );
		final double[][] into = ParallelepipedOverlap.corners( new FinalDimensions( 100, 80, 30 ), TestViewExtent.translation( 98.5, 0, 0 ) );
		final double[][] further = ParallelepipedOverlap.corners( new FinalDimensions( 100, 80, 30 ), TestViewExtent.translation( 102.5, 0, 0 ) );
		final double[][] flat = ParallelepipedOverlap.corners( new FinalDimensions( 200, 200, 1 ), TestViewExtent.translation( -50, -50, 12.5 ) );

		assertTrue( ParallelepipedOverlap.intersects( box, next ) );
		assertFalse( ParallelepipedOverlap.interiorsIntersect( box, next ) );
		assertTrue( ParallelepipedOverlap.interiorsIntersect( box, into ) );
		assertTrue( ParallelepipedOverlap.interiorsIntersect( box, box ) );
		assertTrue( ParallelepipedOverlap.intersects( box, flat ) );
		assertFalse( ParallelepipedOverlap.interiorsIntersect( box, flat ) );
		assertFalse( ParallelepipedOverlap.interiorsIntersect( flat, flat ) );

		// the padding: 3.5 px between the last and the first pixel is more than twice 1.5 px, but not more than twice 2 px
		assertFalse( ParallelepipedOverlap.intersects( box, further ) );
		assertFalse( ParallelepipedOverlap.intersects( box, further, 0 ) );
		assertFalse( ParallelepipedOverlap.intersects( box, further, 1.5 ) );
		assertTrue( ParallelepipedOverlap.intersects( box, further, 1.75 ) );
		assertTrue( ParallelepipedOverlap.intersects( box, further, 2 ) );
	}

	/**
	 * The weak links of the two-round global optimisation ({@code MetaDataWeakLinkCreator}) connect the views that
	 * share a volume, with the corners of the box around it as point matches.
	 */
	@Test
	public void weakLinksConnectViewsWhoseFootprintsShareAVolume()
	{
		// three tiles of a row, a layer 6 planes along the optical axis, and tile 0 continued by 11 planes (it touches)
		final Scene scene = new Scene();

		for ( int i = 0; i < 3; ++i )
			scene.addTile( 36 * i, 0, 0 );

		scene.addTile( 0, 0, 6 * CAL[ 2 ] );
		scene.addTile( SHEAR * 11, 0, CAL[ 2 ] * 11 );

		// the first round moved every view a little
		final HashMap< ViewId, Tile< TranslationModel3D > > round1 = new HashMap<>(), round2 = new HashMap<>();
		final ArrayList< Group< ViewId > > groups = new ArrayList<>();

		for ( int i = 0; i < scene.views.size(); ++i )
		{
			final TranslationModel3D moved = new TranslationModel3D();
			moved.set( 1 + i, -0.5 * i, 0.25 * i );

			round1.put( scene.views.get( i ), new Tile<>( moved ) );
			round2.put( scene.views.get( i ), new Tile<>( new TranslationModel3D() ) );
			groups.add( new Group<>( scene.views.get( i ) ) );
		}

		new MetaDataWeakLinkCreator<>( round1, scene.overlap(), scene.registrations ).assignPointMatches( round2, groups, new ArrayList<>() );

		// the neighbours of the row are linked, nothing else: not the tiles whose canvas boxes intersect, not the ones that touch
		final Set< String > links = new TreeSet<>();

		for ( int a = 0; a < scene.views.size() - 1; ++a )
			for ( int b = a + 1; b < scene.views.size(); ++b )
			{
				final boolean linked = round2.get( scene.views.get( a ) ).getConnectedTiles().contains( round2.get( scene.views.get( b ) ) );

				assertEquals( linked, round2.get( scene.views.get( b ) ).getConnectedTiles().contains( round2.get( scene.views.get( a ) ) ) );
				assertEquals( interval( scene, a, b ) != null, linked, "tiles " + a + " and " + b );

				if ( linked )
					links.add( a + "-" + b );
			}

		assertEquals( new TreeSet<>( Arrays.asList( "0-1", "1-2" ) ), links );
		assertTrue( overlaps( scene, 0, 4 ) && overlaps( scene, 1, 4 ), "the continued tile touches tiles 0 and 1" );
		assertTrue( oldOverlaps( scene, scene.views.get( 0 ), scene.views.get( 2 ) ) && oldOverlaps( scene, scene.views.get( 0 ), scene.views.get( 3 ) ) );

		// the matches of tile 0: the corners of the box around what tiles 0 and 1 share, as the first round moved each
		// (tile 0 by 1, 0, 0 and tile 1 by 2, -0.5, 0.25)
		final double[][] corners = TransformationTools.cubeFor( new FinalRealInterval( new double[] { 36, 0, 0 }, new double[] { 39 + SHEAR * 11, 58, CAL[ 2 ] * 11 } ) );
		final List< PointMatch > matches = new ArrayList<>( round2.get( scene.views.get( 0 ) ).getMatches() );

		assertEquals( 8, matches.size() );
		assertEquals( 16, round2.get( scene.views.get( 1 ) ).getMatches().size() );

		for ( final double[] c : corners )
		{
			int found = 0;

			for ( final PointMatch match : matches )
			{
				final double[] p = match.getP1().getL(), q = match.getP2().getL();
				double difference = 0;

				for ( int d = 0; d < 3; ++d )
					difference = Math.max( difference, Math.max( Math.abs( p[ d ] - ( c[ d ] + new double[] { 1, 0, 0 }[ d ] ) ), Math.abs( q[ d ] - ( c[ d ] + new double[] { 2, -0.5, 0.25 }[ d ] ) ) ) );

				if ( difference < 1e-9 )
					++found;
			}

			assertEquals( 1, found, "the match of the corner " + Arrays.toString( c ) );
		}
	}

	/** the sweep over the bounding boxes stays the first pass: 100,000 views in a grid, and sheared tiles against overlaps() */
	@Test
	public void pairsOfManyViews()
	{
		// 100 x 100 x 10 tiles of 64 x 64 x 32 px with 10% overlap: every tile overlaps its 26 neighbours
		final int[] n = new int[] { 100, 100, 10 };
		final long[] size = new long[] { 64, 64, 32 };
		final Scene grid = new Scene();

		for ( int k = 0; k < n[ 2 ]; ++k )
			for ( int j = 0; j < n[ 1 ]; ++j )
				for ( int i = 0; i < n[ 0 ]; ++i )
					grid.add( size, TestViewExtent.translation( 0.9 * size[ 0 ] * i, 0.9 * size[ 1 ] * j, 0.9 * size[ 2 ] * k ) );

		long time = System.currentTimeMillis();
		final List< Pair< ViewId, ViewId > > pairs = grid.overlap().generateOverlappingPairs( grid.views, new ArrayList< Group< ViewId > >() );
		time = System.currentTimeMillis() - time;

		System.out.println( "TestExactOverlap: " + pairs.size() + " pairs of " + grid.views.size() + " views in " + time + " ms" );

		assertEquals( ( ( 3L * n[ 0 ] - 2 ) * ( 3L * n[ 1 ] - 2 ) * ( 3L * n[ 2 ] - 2 ) - ( long ) n[ 0 ] * n[ 1 ] * n[ 2 ] ) / 2, pairs.size() );
		assertTrue( time < 120000, "the pairs of 100,000 views took " + time + " ms" );

		// 12 x 6 x 6 sheared tiles, 36 px apart along the shear, 54 px in y and 6 planes along the optical axis
		final Scene sheared = new Scene();

		for ( int k = 0; k < 6; ++k )
			for ( int j = 0; j < 6; ++j )
				for ( int i = 0; i < 12; ++i )
					sheared.addTile( 36 * i, 54 * j, 6 * CAL[ 2 ] * k );

		final SimpleBoundingBoxOverlap< ViewId > overlap = sheared.overlap();
		final Set< String > expected = new TreeSet<>();
		int boxes = 0;

		for ( int a = 0; a < sheared.views.size() - 1; ++a )
			for ( int b = a + 1; b < sheared.views.size(); ++b )
			{
				if ( overlap.overlaps( sheared.views.get( a ), sheared.views.get( b ) ) )
					expected.add( key( sheared.views.get( a ), sheared.views.get( b ) ) );

				if ( oldOverlaps( sheared, sheared.views.get( a ), sheared.views.get( b ) ) )
					++boxes;
			}

		assertEquals( expected, keys( overlap.generateOverlappingPairs( sheared.views, new ArrayList< Group< ViewId > >() ) ) );
		assertTrue( expected.size() > 1000 && boxes > 4 * expected.size(), expected.size() + " pairs of footprints, " + boxes + " pairs of canvas boxes" );
	}
}
