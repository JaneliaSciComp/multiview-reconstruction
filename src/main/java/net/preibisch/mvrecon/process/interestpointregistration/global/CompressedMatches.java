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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

import Jama.EigenvalueDecomposition;
import Jama.Matrix;
import mpicbg.models.AffineModel3D;
import mpicbg.models.IdentityModel;
import mpicbg.models.InterpolatedModel;
import mpicbg.models.Model;
import mpicbg.models.Point;
import mpicbg.models.PointMatch;
import mpicbg.models.Tile;
import mpicbg.models.TileConfiguration;
import mpicbg.models.TranslationModel3D;
import mpicbg.models.RigidModel3D;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.Threads;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.MatchMoments;

/**
 * Replaces the point matches between two tiles by 2(2d+1) (14 in 3d) that give every fit of the global optimization the same
 * model, so that an iteration costs the number of pairs instead of the number of matches. {@link #restore} puts the original
 * matches back for everything that looks at the distances of single matches (the errors, link removal), and
 * {@link #replaceAgain} replaces them again for the next solve, without the pairs whose link was removed.
 * <p>
 * mpicbg's fits see the matches of a tile only through sums up to second order of p1.l and p2.w, and p2.w is the partner
 * tile's model applied to p2.l, so per pair the sums over z = (p1.l, p2.l) are all a fit needs: affine and translation
 * weight them by w, RigidModel3D's cross-covariance by w^2 (both sides are multiplied by w), centred at the w-weighted
 * centroid. Other models (SimilarityModel3D's scale is unweighted) are not compressed, see {@link #supported}. With one weight w for all matches of a pair (the interest point, stitching and weak links have one)
 * the w^2 sums are w times the w sums, and the points below give the w sums exactly and the w^2 sums times one beta for all
 * pairs, which the rigid rotation (the top eigenvector of a matrix linear in them) does not see. Positive weights alone
 * cannot do that for pairs of different sizes (Cauchy-Schwarz: the sum of the squared weights would be too small), hence
 * the negative weights.
 * <p>
 * A pair of n matches of weight w, centroid mu and scatter sum (z - mu)(z - mu)^T = sum_k lambda_k v_k v_k^T (D = 2d axes)
 * becomes a simplex of D + 1 vertices mu + sum_k sqrt( lambda_k / n ) e_jk v_k (sum_j e_j = 0, sum_j e_j e_j^T = (D + 1) I),
 * with two matches at every vertex: weights u1 + u2 = U = n w / (D + 1) give the w sums, u1^2 + u2^2 = beta w U the w^2 sums
 * times beta. That is u1,2 = U / 2 &plusmn; sqrt( beta w U / 2 - U^2 / 4 ), real for beta &ge; n / (2 (D + 1)); beta = 2 max n.
 * Fewer cannot do this for every pair: the D + 1 vertices are needed for the rank of the sums, and a vertex with a single
 * match must have the weight beta w, which a pair with fewer than beta matches cannot give.
 */
public class CompressedMatches
{
	private final ArrayList< Tile< ? > > tiles;
	private final List< int[] > pairTiles; // the indices of the two tiles of each pair
	private final List< PointMatch[][] > compressed; // the compressed matches of each pair, for its first and its second tile
	private final ArrayList< ArrayList< PointMatch > > original = new ArrayList<>();
	private boolean replaced = false;

	private CompressedMatches( final ArrayList< Tile< ? > > tiles, final List< int[] > pairTiles, final List< PointMatch[][] > compressed )
	{
		this.tiles = tiles;
		this.pairTiles = pairTiles;
		this.compressed = compressed;
	}

	/**
	 * Replaces the matches of all tiles if every pair of connected tiles has its matches in both directions (sharing their
	 * points, as Tile.connect or PointMatch.flip make them) with one weight, and if that at least halves the matches.
	 *
	 * @param tilesIn - the tiles of the optimization
	 * @return what restores the original matches, or null if nothing was replaced
	 */
	public static CompressedMatches compress( final Collection< ? extends Tile< ? > > tilesIn )
	{
		final long t0 = System.currentTimeMillis();
		final ArrayList< Tile< ? > > tiles = new ArrayList<>( tilesIn );
		final HashMap< Tile< ? >, Integer > index = new HashMap<>();
		long numMatches = 0;

		for ( int i = 0; i < tiles.size(); ++i )
		{
			if ( !supported( tiles.get( i ).getModel() ) )
				return notCompressed( "the model " + tiles.get( i ).getModel().getClass().getSimpleName() + " is not supported" );

			index.put( tiles.get( i ), i );
			numMatches += tiles.get( i ).getMatches().size();
		}

		// the points each tile transforms
		final List< Set< Point > > own = parallel( tiles.size(), i ->
		{
			final Set< Point > points = Collections.newSetFromMap( new IdentityHashMap<>() );
			for ( final PointMatch m : tiles.get( i ).getMatches() )
				points.add( m.getP1() );
			return points;
		} );

		// the matches of each tile by partner tile (null if a match points to no connected tile)
		final List< Map< Tile< ? >, ArrayList< PointMatch > > > byPartner = parallel( tiles.size(), i ->
		{
			final Tile< ? > tile = tiles.get( i );
			final HashMap< Tile< ? >, ArrayList< PointMatch > > map = new HashMap<>();
			Tile< ? > last = null;

			for ( final PointMatch m : tile.getMatches() )
			{
				Tile< ? > partner = null;

				if ( last != null && own.get( index.get( last ) ).contains( m.getP2() ) )
					partner = last;
				else
					for ( final Tile< ? > t : tile.getConnectedTiles() )
						if ( t != tile && index.containsKey( t ) && own.get( index.get( t ) ).contains( m.getP2() ) )
						{
							partner = t;
							break;
						}

				if ( partner == null )
					return null;

				map.computeIfAbsent( partner, t -> new ArrayList<>() ).add( m );
				last = partner;
			}
			return map;
		} );

		if ( byPartner.contains( null ) )
			return notCompressed( "a match points to no other tile" );

		// every pair once, from the tile with the lower index
		final ArrayList< ArrayList< PointMatch > > pairs = new ArrayList<>();
		final ArrayList< int[] > pairTiles = new ArrayList<>();
		int maxN = 0;

		for ( int i = 0; i < tiles.size(); ++i )
			for ( final Map.Entry< Tile< ? >, ArrayList< PointMatch > > e : byPartner.get( i ).entrySet() )
			{
				final int j = index.get( e.getKey() );
				final ArrayList< PointMatch > ab = e.getValue();
				final ArrayList< PointMatch > ba = byPartner.get( j ).get( tiles.get( i ) );

				if ( ba == null || ba.size() != ab.size() )
					return notCompressed( "the matches of two tiles differ between the directions" );

				final double w = ab.get( 0 ).getWeight();
				if ( !( w > 0 ) || !oneWeight( ab, w ) || !oneWeight( ba, w ) )
					return notCompressed( "the matches of two tiles have different weights" );

				if ( j > i )
				{
					pairs.add( ab );
					pairTiles.add( new int[] { i, j } );
					maxN = Math.max( maxN, ab.size() );
				}
			}

		final int dim = pairs.isEmpty() ? 0 : pairs.get( 0 ).get( 0 ).getP1().getL().length;
		final long numCompressed = 2L * pairs.size() * ( 4 * dim + 2 );

		if ( 2 * numCompressed > numMatches )
			return null; // not worth it (e.g. stitching or weak links with a few matches per pair)

		final double beta = 2.0 * maxN;
		final List< PointMatch[][] > compressed = parallel( pairs.size(), p -> compress( pairs.get( p ), beta ) );

		final CompressedMatches result = new CompressedMatches( tiles, pairTiles, compressed );
		result.replaceAgain();

		IOFunctions.println( "(" + new Date( System.currentTimeMillis() ) + "): Replaced " + numMatches + " matches of " +
				pairs.size() + " pairs of tiles by " + numCompressed + " with the same sums (same fits) in " +
				( System.currentTimeMillis() - t0 ) + " ms." );

		return result;
	}

	/**
	 * Puts the original matches back, applies the models to them and updates the errors of the configuration. Does nothing
	 * if they are back already.
	 *
	 * @param tc - the configuration of the tiles
	 */
	public void restore( final Configuration tc )
	{
		if ( !replaced )
			return;

		replaced = false;

		parallel( tiles.size(), i ->
		{
			final Tile< ? > tile = tiles.get( i );
			tile.getMatches().clear();
			tile.getMatches().addAll( original.get( i ) );
			tile.apply();
			return null;
		} );

		original.clear();
		tc.updateErrors();
	}

	/**
	 * Replaces the matches of the tiles by the compressed ones again after {@link #restore}, without the pairs whose tiles are
	 * no longer connected (a link removed in between; beta stays valid for the pairs that are left). Does nothing if they are
	 * replaced already.
	 */
	public void replaceAgain()
	{
		if ( replaced )
			return;

		replaced = true;

		final ArrayList< ArrayList< PointMatch > > matches = new ArrayList<>();
		for ( int i = 0; i < tiles.size(); ++i )
			matches.add( new ArrayList<>() );

		for ( int p = 0; p < pairTiles.size(); ++p )
		{
			final int i = pairTiles.get( p )[ 0 ], j = pairTiles.get( p )[ 1 ];
			if ( tiles.get( i ).getConnectedTiles().contains( tiles.get( j ) ) )
			{
				matches.get( i ).addAll( Arrays.asList( compressed.get( p )[ 0 ] ) );
				matches.get( j ).addAll( Arrays.asList( compressed.get( p )[ 1 ] ) );
			}
		}

		original.addAll( parallel( tiles.size(), i ->
		{
			final Tile< ? > tile = tiles.get( i );
			final ArrayList< PointMatch > before = new ArrayList<>( tile.getMatches() );
			tile.getMatches().clear();
			tile.getMatches().addAll( matches.get( i ) );
			tile.apply();
			return before;
		} ) );
	}

	/**
	 * @param matches - the matches of tile A to tile B, one weight
	 * @param beta - the factor of the w^2 sums, larger than the number of matches
	 * @return the matches for A and those for B (the same points, flipped)
	 */
	protected static PointMatch[][] compress( final List< PointMatch > matches, final double beta )
	{
		final MatchMoments moments = new MatchMoments( matches.get( 0 ).getP1().getL().length );
		for ( final PointMatch m : matches )
			moments.add( m.getP1().getL(), m.getP2().getL() );

		return compress( moments, matches.get( 0 ).getWeight(), beta );
	}

	/**
	 * The compressed matches of a pair from the moments of its matches; the union of such sets of several pairs with one
	 * beta gives the fits of the union of their matches, also when the pairs have different weights.
	 *
	 * @param moments - the moments of the matches of tile A to tile B (n &gt; 0)
	 * @param w - the weight of these matches (&gt; 0)
	 * @param beta - the factor of the w^2 sums, the same for all pairs of a solve and at least n / 14 (3d) for every pair
	 * @return the matches for A and those for B (the same points, flipped)
	 */
	public static PointMatch[][] compress( final MatchMoments moments, final double w, final double beta )
	{
		final double n = moments.n();
		final int d = moments.numDimensions();
		final int dd = 2 * d;
		final double[] mu = moments.mean();
		final double[][] scatter = moments.scatter();
		final double[] z = new double[ dd ];

		final EigenvalueDecomposition evd = new Matrix( scatter ).eig();
		final double[] lambda = evd.getRealEigenvalues();
		final double[][] v = evd.getV().getArray();

		// a simplex of dd + 1 vertices around mu with sum e_j = 0 and sum e_j e_j^T = (dd + 1) I (Helmert basis of 1^perp)
		final int nv = dd + 1;
		final double[][] e = new double[ nv ][ dd ];
		for ( int k = 1; k <= dd; ++k )
		{
			final double h = Math.sqrt( nv / ( k * ( k + 1.0 ) ) );
			for ( int j = 0; j < k; ++j )
				e[ j ][ k - 1 ] = h;
			e[ k ][ k - 1 ] = -k * h;
		}

		// two matches per vertex: u1 + u2 = U gives the w-sums, u1^2 + u2^2 = beta w U the w^2-sums times beta
		final double U = n * w / nv;
		final double r = Math.sqrt( beta * w * U / 2 - U * U / 4 );

		final PointMatch[][] out = new PointMatch[ 2 ][ 2 * nv ];
		int i = 0;
		for ( int j = 0; j < nv; ++j )
		{
			for ( int c = 0; c < dd; ++c )
			{
				z[ c ] = mu[ c ];
				for ( int k = 0; k < dd; ++k )
					z[ c ] += Math.sqrt( Math.max( 0, lambda[ k ] ) / n ) * e[ j ][ k ] * v[ c ][ k ];
			}

			add( out, i++, z, d, U / 2 + r );
			add( out, i++, z, d, U / 2 - r );
		}

		return out;
	}

	/**
	 * The errors of a solve whose tiles hold compressed matches only (no originals to restore): the weighted RMS distance
	 * of each tile's matches, sqrt( sum w d^2 / sum w ), which the compressed matches give exactly; the mean distance that
	 * {@link TileConfiguration#getError()} reports would be that of the compressed matches.
	 *
	 * @param tiles - the tiles, their models applied
	 * @return min, average and max over the tiles
	 */
	public static double[] rmsErrors( final Collection< ? extends Tile< ? > > tiles )
	{
		double min = Double.MAX_VALUE, sum = 0, max = 0;
		for ( final Tile< ? > tile : tiles )
		{
			tile.updateCost();
			final double rms = Math.sqrt( Math.max( 0, tile.getCost() ) );
			min = Math.min( min, rms );
			max = Math.max( max, rms );
			sum += rms;
		}
		return new double[] { tiles.isEmpty() ? 0 : min, tiles.isEmpty() ? 0 : sum / tiles.size(), max };
	}

	private static void add( final PointMatch[][] out, final int i, final double[] z, final int d, final double weight )
	{
		final Point pa = new Point( Arrays.copyOfRange( z, 0, d ) );
		final Point pb = new Point( Arrays.copyOfRange( z, d, 2 * d ) );
		out[ 0 ][ i ] = new PointMatch( pa, pb, weight );
		out[ 1 ][ i ] = new PointMatch( pb, pa, weight );
	}

	/**
	 * @param model - a tile's model
	 * @return whether its fit sees the matches only through the sums that the compressed matches keep
	 */
	public static boolean supported( final Model< ? > model )
	{
		if ( model instanceof InterpolatedModel )
			return supported( ( ( InterpolatedModel< ?, ?, ? > ) model ).getA() ) && supported( ( ( InterpolatedModel< ?, ?, ? > ) model ).getB() );

		return model instanceof AffineModel3D || model instanceof RigidModel3D || model instanceof TranslationModel3D || model instanceof IdentityModel;
	}

	private static boolean oneWeight( final List< PointMatch > matches, final double w )
	{
		for ( final PointMatch m : matches )
			if ( m.getWeight() != w )
				return false;
		return true;
	}

	private static CompressedMatches notCompressed( final String why )
	{
		IOFunctions.println( "(" + new Date( System.currentTimeMillis() ) + "): Matches not compressed: " + why + "." );
		return null;
	}

	private static < T > List< T > parallel( final int n, final IntFunction< T > f )
	{
		final ForkJoinPool pool = new ForkJoinPool( Threads.numThreads() );
		try
		{
			return pool.submit( () -> IntStream.range( 0, n ).parallel().mapToObj( f ).toList() ).get();
		}
		catch ( final Exception e )
		{
			throw new RuntimeException( e );
		}
		finally
		{
			pool.shutdown();
		}
	}

	/**
	 * A TileConfiguration whose errors can be updated after the matches of its tiles were exchanged.
	 */
	public static class Configuration extends TileConfiguration
	{
		private static final long serialVersionUID = 1L;

		@Override
		public void updateErrors()
		{
			final ThreadPoolExecutor executor = ( ThreadPoolExecutor ) Threads.createFixedExecutorService();
			try
			{
				updateErrors( executor );
			}
			finally
			{
				executor.shutdown();
			}
		}
	}
}
