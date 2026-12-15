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
package net.preibisch.mvrecon.process.interestpointregistration.global;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import mpicbg.models.Affine3D;
import mpicbg.models.AffineModel3D;
import mpicbg.models.InterpolatedAffineModel3D;
import mpicbg.models.Model;
import mpicbg.models.Point;
import mpicbg.models.PointMatch;
import mpicbg.models.RigidModel3D;
import mpicbg.models.SimilarityModel3D;
import mpicbg.models.Tile;
import mpicbg.models.TranslationModel3D;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.util.Pair;
import net.preibisch.mvrecon.process.interestpointregistration.global.convergence.ConvergenceStrategy;
import net.preibisch.mvrecon.process.interestpointregistration.global.convergence.SimpleIterativeConvergenceStrategy;
import net.preibisch.mvrecon.process.interestpointregistration.global.linkremoval.MaxErrorLinkRemoval;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.MatchMoments;
import net.preibisch.mvrecon.process.interestpointregistration.global.pointmatchcreating.PointMatchCreator;
import net.preibisch.mvrecon.process.interestpointregistration.global.pointmatchcreating.strong.MomentsPointMatchCreator;
import net.preibisch.mvrecon.process.interestpointregistration.global.pointmatchcreating.strong.MomentsPointMatchCreator.MomentsPair;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

public class CompressedMatchesTest
{
	@SuppressWarnings( "unchecked" )
	static final List< Supplier< Model< ? > > > models = Arrays.asList(
			AffineModel3D::new,
			RigidModel3D::new,
			TranslationModel3D::new,
			() -> new InterpolatedAffineModel3D<>( new RigidModel3D(), new TranslationModel3D(), 0.1 ),
			() -> new InterpolatedAffineModel3D<>( new AffineModel3D(), new RigidModel3D(), 0.1 ) );

	/** n matches from a to b: b = a rotated a little, shifted, plus noise; coordinates around 20,000 px */
	static ArrayList< PointMatch > matches( final Random rnd, final int n, final double w )
	{
		final AffineModel3D t = new AffineModel3D();
		final double c = Math.cos( 0.05 ), s = Math.sin( 0.05 );
		t.set( c, -s, 0, 37, s, c, 0, -12, 0, 0, 1, 5 );

		final ArrayList< PointMatch > list = new ArrayList<>();
		for ( int i = 0; i < n; ++i )
		{
			final double[] a = { 20000 + 800 * rnd.nextDouble(), 15000 + 2000 * rnd.nextDouble(), 300 * rnd.nextDouble() };
			final double[] b = t.apply( a );
			for ( int d = 0; d < 3; ++d )
				b[ d ] += 2 * rnd.nextGaussian();
			list.add( new PointMatch( new Point( a ), new Point( b ), w ) );
		}
		return list;
	}

	static void connect( final Tile< ? > a, final Tile< ? > b, final ArrayList< PointMatch > ab )
	{
		a.addMatches( ab );
		b.addMatches( PointMatch.flip( ab ) );
		a.addConnectedTile( b );
		b.addConnectedTile( a );
	}

	static double[] fit( final Supplier< Model< ? > > supplier, final Collection< PointMatch > matches ) throws Exception
	{
		final Model< ? > model = supplier.get();
		model.fit( matches );
		final double[] m = new double[ 12 ];
		( ( Affine3D< ? > ) model ).toArray( m );
		return m;
	}

	static double tolerance( final double expected ) { return 1e-9 * Math.max( 1, Math.abs( expected ) ); }

	/** every fit of every tile is the same on the compressed matches, for partners with different counts and weights */
	@Test
	public void fitsAreTheSame() throws Exception
	{
		final Random rnd = new Random( 42 );
		final ArrayList< Tile< AffineModel3D > > tiles = new ArrayList<>();
		for ( int i = 0; i < 4; ++i )
		{
			final AffineModel3D m = new AffineModel3D();
			m.set( 1 + 0.01 * i, 0.02, -0.01 * i, 100 * i, -0.02, 1, 0.003, -50 * i, 0.01, 0, 0.99, 7 * i );
			tiles.add( new Tile<>( m ) );
		}

		connect( tiles.get( 0 ), tiles.get( 1 ), matches( rnd, 500, 1.0 ) );
		connect( tiles.get( 0 ), tiles.get( 2 ), matches( rnd, 40, 2.5 ) );
		connect( tiles.get( 1 ), tiles.get( 2 ), matches( rnd, 3000, 1.0 ) );
		connect( tiles.get( 2 ), tiles.get( 3 ), matches( rnd, 7, 0.3 ) ); // fewer than the compressed ones
		connect( tiles.get( 0 ), tiles.get( 3 ), matches( rnd, 120, 4.0 ) );

		tiles.forEach( Tile::apply );

		final ArrayList< HashSet< PointMatch > > before = new ArrayList<>();
		final ArrayList< double[][] > expected = new ArrayList<>();
		for ( final Tile< ? > tile : tiles )
		{
			before.add( new HashSet<>( tile.getMatches() ) );
			final double[][] e = new double[ models.size() ][];
			for ( int m = 0; m < models.size(); ++m )
				e[ m ] = fit( models.get( m ), tile.getMatches() );
			expected.add( e );
		}

		final CompressedMatches compressed = CompressedMatches.compress( tiles );
		assertNotNull( compressed );

		for ( int t = 0; t < tiles.size(); ++t )
		{
			assertEquals( 14 * tiles.get( t ).getConnectedTiles().size(), tiles.get( t ).getMatches().size() );

			for ( int m = 0; m < models.size(); ++m )
			{
				final double[] actual = fit( models.get( m ), tiles.get( t ).getMatches() );
				for ( int k = 0; k < 12; ++k )
					assertEquals( expected.get( t )[ m ][ k ], actual[ k ], tolerance( expected.get( t )[ m ][ k ] ), "tile " + t + ", model " + m + ", entry " + k );
			}
		}

		final CompressedMatches.Configuration tc = new CompressedMatches.Configuration();
		tc.addTiles( tiles );
		compressed.restore( tc );

		for ( int t = 0; t < tiles.size(); ++t )
			assertEquals( before.get( t ), new HashSet<>( tiles.get( t ).getMatches() ) );

		// the errors are those of the original matches
		double mean = 0;
		for ( final Tile< ? > tile : tiles )
			mean += PointMatch.meanDistance( tile.getMatches() );
		assertEquals( mean / tiles.size(), tc.getError(), 1e-9 );
	}

	/** not compressed: a model whose fit uses other sums, or one weight per pair not given */
	@Test
	public void notCompressed()
	{
		final Random rnd = new Random( 7 );

		final Tile< SimilarityModel3D > a = new Tile<>( new SimilarityModel3D() ), b = new Tile<>( new SimilarityModel3D() );
		connect( a, b, matches( rnd, 500, 1.0 ) );
		assertNull( CompressedMatches.compress( Arrays.asList( a, b ) ) );

		final Tile< RigidModel3D > c = new Tile<>( new RigidModel3D() ), d = new Tile<>( new RigidModel3D() );
		final ArrayList< PointMatch > cd = matches( rnd, 500, 1.0 );
		cd.get( 3 ).setWeight( 0, 2.0 );
		connect( c, d, cd );
		assertNull( CompressedMatches.compress( Arrays.asList( c, d ) ) );
		assertEquals( 500, c.getMatches().size() );
	}

	/**
	 * GlobalOptIterative with link removal: the link with wrong matches is removed (decided on the original matches), and the
	 * next solve, on the compressed matches without that pair, gives the fit of the remaining original matches
	 */
	@Test
	public void linkRemovalSeesTheOriginalMatches() throws Exception
	{
		final Random rnd = new Random( 5 );
		final ViewId v0 = new ViewId( 0, 0 ), v1 = new ViewId( 0, 1 ), v2 = new ViewId( 0, 2 ), v3 = new ViewId( 0, 3 );
		final ArrayList< PointMatch > m20 = matches( rnd, 2000, 1.0 ), m21 = matches( rnd, 150, 1.0 ), m23 = matches( rnd, 500, 1.0 );
		for ( final PointMatch m : m23 )
			m.getP2().getL()[ 0 ] += 200; // wrong
		final ArrayList< PointMatch > m30 = new ArrayList<>(); // two fixed views, consistent
		for ( final PointMatch m : matches( rnd, 500, 1.0 ) )
			m30.add( new PointMatch( new Point( m.getP1().getL().clone() ), new Point( m.getP1().getL().clone() ), 1.0 ) );

		final ArrayList< PointMatch > good = new ArrayList<>( m20 );
		good.addAll( m21 );
		final double[] expected = fit( models.get( 3 ), good );

		final PointMatchCreator pmc = new PointMatchCreator()
		{
			@Override
			public HashSet< ViewId > getAllViews() { return new HashSet<>( Arrays.asList( v0, v1, v2, v3 ) ); }

			@Override
			public < M extends Model< M > > void assignWeights( HashMap< ViewId, Tile< M > > tileMap, ArrayList< Group< ViewId > > groups, Collection< ViewId > fixedViews ) {}

			@Override
			public < M extends Model< M > > void assignPointMatches( HashMap< ViewId, Tile< M > > tileMap, ArrayList< Group< ViewId > > groups, Collection< ViewId > fixedViews )
			{
				connect( tileMap.get( v2 ), tileMap.get( v0 ), m20 );
				connect( tileMap.get( v2 ), tileMap.get( v1 ), m21 );
				connect( tileMap.get( v2 ), tileMap.get( v3 ), m23 );
				connect( tileMap.get( v3 ), tileMap.get( v0 ), m30 );
			}
		};

		final ArrayList< Pair< Group< ViewId >, Group< ViewId > > > removed = new ArrayList<>();
		final HashMap< ViewId, Tile< InterpolatedAffineModel3D< RigidModel3D, TranslationModel3D > > > tiles = GlobalOptIterative.computeTiles(
				new InterpolatedAffineModel3D<>( new RigidModel3D(), new TranslationModel3D(), 0.1 ),
				false, pmc, new SimpleIterativeConvergenceStrategy( 0.0, 300, 50, 2.0, 20.0 ), new MaxErrorLinkRemoval(), removed,
				Arrays.asList( v0, v1, v3 ), new ArrayList<>(), false );

		assertEquals( 1, removed.size() );
		assertEquals( new HashSet<>( Arrays.asList( v2, v3 ) ), new HashSet<>( Arrays.asList(
				removed.get( 0 ).getA().iterator().next(), removed.get( 0 ).getB().iterator().next() ) ) );

		final double[] actual = new double[ 12 ];
		tiles.get( v2 ).getModel().toArray( actual );
		for ( int k = 0; k < 12; ++k )
			assertEquals( expected[ k ], actual[ k ], tolerance( expected[ k ] ), "entry " + k );

		// the original matches are back, without the removed link
		assertEquals( 2150, tiles.get( v2 ).getMatches().size() );
		assertEquals( 500, tiles.get( v3 ).getMatches().size() );
	}

	/** GlobalOpt with two fixed views and one free one: the result is one fit of all its original matches */
	@Test
	public void globalOptGivesTheFitOfTheOriginalMatches() throws Exception
	{
		final Random rnd = new Random( 3 );
		final ViewId v0 = new ViewId( 0, 0 ), v1 = new ViewId( 0, 1 ), v2 = new ViewId( 0, 2 );
		final ArrayList< PointMatch > m20 = matches( rnd, 2000, 1.0 ), m21 = matches( rnd, 150, 3.0 );

		final ArrayList< PointMatch > all = new ArrayList<>( m20 );
		all.addAll( m21 );
		final double[] expected = fit( models.get( 3 ), all );

		final PointMatchCreator pmc = new PointMatchCreator()
		{
			@Override
			public HashSet< ViewId > getAllViews() { return new HashSet<>( Arrays.asList( v0, v1, v2 ) ); }

			@Override
			public < M extends Model< M > > void assignWeights( HashMap< ViewId, Tile< M > > tileMap, ArrayList< Group< ViewId > > groups, Collection< ViewId > fixedViews ) {}

			@Override
			public < M extends Model< M > > void assignPointMatches( HashMap< ViewId, Tile< M > > tileMap, ArrayList< Group< ViewId > > groups, Collection< ViewId > fixedViews )
			{
				connect( tileMap.get( v2 ), tileMap.get( v0 ), m20 );
				connect( tileMap.get( v2 ), tileMap.get( v1 ), m21 );
			}
		};

		final HashMap< ViewId, Tile< InterpolatedAffineModel3D< RigidModel3D, TranslationModel3D > > > tiles = GlobalOpt.computeTiles(
				new InterpolatedAffineModel3D<>( new RigidModel3D(), new TranslationModel3D(), 0.1 ),
				false, pmc, new ConvergenceStrategy( 0.0, 300, 50 ), Arrays.asList( v0, v1 ), new ArrayList<>(), false );

		final double[] actual = new double[ 12 ];
		tiles.get( v2 ).getModel().toArray( actual );
		for ( int k = 0; k < 12; ++k )
			assertEquals( expected[ k ], actual[ k ], tolerance( expected[ k ] ), "entry " + k );

		assertEquals( 2150, tiles.get( v2 ).getMatches().size() );
		assertEquals( PointMatch.meanDistance( tiles.get( v2 ).getMatches() ), tiles.get( v2 ).getDistance(), 1e-9 );
	}

	/**
	 * GlobalOpt on matches made from stored moments (local coordinates, transformed by the registrations): the fit of all
	 * original matches, also for two pairs of views with different label weights in one pair of tiles (a group), which
	 * CompressedMatches.compress refuses; the errors are the weighted RMS of the original matches
	 */
	@Test
	public void momentsGiveTheFitOfTheOriginalMatches() throws Exception
	{
		final Random rnd = new Random( 11 );
		final ViewId v0 = new ViewId( 0, 0 ), v1 = new ViewId( 0, 1 ), v2 = new ViewId( 0, 2 );
		final HashMap< ViewId, AffineTransform3D > registrations = new HashMap<>();
		for ( final ViewId v : Arrays.asList( v0, v1, v2 ) )
		{
			final AffineTransform3D r = new AffineTransform3D();
			r.set( 1.1, 0.01 * v.getViewSetupId(), 0, -1000 * v.getViewSetupId(), 0, 1.1, 0.02, 300, 0, 0, 3.5, 17 );
			registrations.put( v, r );
		}

		final HashMap< ViewId, Map< String, Double > > labelMap = new HashMap<>();
		labelMap.put( v0, Map.of( "beads", 1.0 ) );
		labelMap.put( v1, Map.of( "nuclei", 5.0 ) );
		labelMap.put( v2, Map.of( "beads", 1.0, "nuclei", 1.0 ) );

		// local coordinates: the matches of matches() taken back through the registrations
		final ArrayList< PointMatch > all = new ArrayList<>();
		final List< MomentsPair > pairs = new ArrayList<>();
		for ( final Object[] pair : new Object[][] { { v0, "beads", 2000, 1.0 }, { v1, "nuclei", 150, 3.0 } } )
		{
			final ViewId partner = ( ViewId ) pair[ 0 ];
			final MatchMoments local = new MatchMoments( 3 );
			for ( final PointMatch m : matches( rnd, ( int ) pair[ 2 ], 1.0 ) )
			{
				final double[] a = new double[ 3 ], b = new double[ 3 ];
				registrations.get( v2 ).applyInverse( a, m.getP1().getL() );
				registrations.get( partner ).applyInverse( b, m.getP2().getL() );
				local.add( a, b );
				all.add( new PointMatch( new Point( m.getP1().getL() ), new Point( m.getP2().getL() ), ( double ) pair[ 3 ] ) );
			}
			pairs.add( new MomentsPair( v2, ( String ) pair[ 1 ], partner, ( String ) pair[ 1 ], local.transformed( registrations.get( v2 ), registrations.get( partner ) ) ) );
		}
		final double[] expected = fit( models.get( 3 ), all );

		final HashMap< ViewId, Tile< InterpolatedAffineModel3D< RigidModel3D, TranslationModel3D > > > tiles = GlobalOpt.computeTiles(
				new InterpolatedAffineModel3D<>( new RigidModel3D(), new TranslationModel3D(), 0.1 ),
				false, new MomentsPointMatchCreator( pairs, labelMap ), new ConvergenceStrategy( 0.0, 300, 50 ),
				Arrays.asList( v0 ), Arrays.asList( new Group<>( Arrays.asList( v0, v1 ) ) ), false );

		final double[] actual = new double[ 12 ];
		tiles.get( v2 ).getModel().toArray( actual );
		for ( int k = 0; k < 12; ++k )
			assertEquals( expected[ k ], actual[ k ], 1e-7 * Math.max( 1, Math.abs( expected[ k ] ) ), "entry " + k );

		assertEquals( 2 * 14, tiles.get( v2 ).getMatches().size() );

		double sum = 0, weights = 0;
		for ( final PointMatch m : all )
		{
			m.apply( tiles.get( v2 ).getModel() );
			sum += m.getWeight() * m.getDistance() * m.getDistance();
			weights += m.getWeight();
		}
		assertEquals( Math.sqrt( sum / weights ), CompressedMatches.rmsErrors( Arrays.asList( tiles.get( v2 ) ) )[ 1 ], 1e-6 );
	}
}
