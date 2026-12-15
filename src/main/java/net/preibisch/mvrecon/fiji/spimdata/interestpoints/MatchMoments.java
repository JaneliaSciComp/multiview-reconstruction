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
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-2.0.html>.
 * #L%
 */
package net.preibisch.mvrecon.fiji.spimdata.interestpoints;

import net.imglib2.realtransform.AffineGet;

/**
 * The count, mean and scatter (the sum of the outer products of the deviations from the mean) of the matches of one pair,
 * each match a point z = (p, q) of 2d coordinates. That is all a fit of an affine, rigid or translation model sees of
 * matches that share one weight (see {@code CompressedMatches}). The interest point store keeps them per partner of an
 * entry (d = 3, local coordinates of both views), so that a solve does not need to load the correspondences.
 *
 * @author Stephan Preibisch
 */
public class MatchMoments
{
	/** values of a stored row (d = 3): n, the mean (6), the upper triangle of the scatter (21) */
	public static final int ROW = 28;

	private final int d;
	private double n = 0;
	private final double[] mean;
	private final double[][] scatter;

	/** @param d - the dimensionality of the points (2d coordinates per match) */
	public MatchMoments( final int d )
	{
		this.d = d;
		this.mean = new double[ 2 * d ];
		this.scatter = new double[ 2 * d ][ 2 * d ];
	}

	public int numDimensions() { return d; }

	/** @return the number of matches */
	public double n() { return n; }

	/** @return the mean of z = (p, q), not a copy */
	public double[] mean() { return mean; }

	/** @return the scatter of z = (p, q) (symmetric), not a copy */
	public double[][] scatter() { return scatter; }

	/** Adds the match (p, q) (Welford's update). */
	public void add( final double[] p, final double[] q )
	{
		final int dd = 2 * d;
		final double[] delta = new double[ dd ];
		++n;

		for ( int k = 0; k < dd; ++k )
			delta[ k ] = ( k < d ? p[ k ] : q[ k - d ] ) - mean[ k ];

		final double f = ( n - 1 ) / n;
		for ( int r = 0; r < dd; ++r )
		{
			mean[ r ] += delta[ r ] / n;
			for ( int c = r; c < dd; ++c )
				scatter[ c ][ r ] = ( scatter[ r ][ c ] += f * delta[ r ] * delta[ c ] );
		}
	}

	/**
	 * @param a - applied to p
	 * @param b - applied to q
	 * @return the moments of the transformed matches (exact for affine transformations)
	 */
	public MatchMoments transformed( final AffineGet a, final AffineGet b )
	{
		final int dd = 2 * d;
		final double[][] m = new double[ dd ][ dd ];
		final double[] t = new double[ dd ];
		for ( int r = 0; r < d; ++r )
		{
			for ( int c = 0; c < d; ++c )
			{
				m[ r ][ c ] = a.get( r, c );
				m[ r + d ][ c + d ] = b.get( r, c );
			}
			t[ r ] = a.get( r, d );
			t[ r + d ] = b.get( r, d );
		}

		final MatchMoments out = new MatchMoments( d );
		out.n = n;

		final double[][] ms = new double[ dd ][ dd ];
		for ( int r = 0; r < dd; ++r )
		{
			out.mean[ r ] = t[ r ];
			for ( int k = 0; k < dd; ++k )
			{
				out.mean[ r ] += m[ r ][ k ] * mean[ k ];
				for ( int c = 0; c < dd; ++c )
					ms[ r ][ c ] += m[ r ][ k ] * scatter[ k ][ c ];
			}
		}

		for ( int r = 0; r < dd; ++r )
			for ( int c = r; c < dd; ++c )
			{
				double s = 0;
				for ( int k = 0; k < dd; ++k )
					s += ms[ r ][ k ] * m[ c ][ k ];
				out.scatter[ r ][ c ] = out.scatter[ c ][ r ] = s;
			}

		return out;
	}

	/** @return the stored row (d = 3), see {@link #ROW} */
	public double[] toRow()
	{
		if ( d != 3 )
			throw new IllegalStateException( "only moments of 3d matches are stored" );

		final double[] row = new double[ ROW ];
		row[ 0 ] = n;
		System.arraycopy( mean, 0, row, 1, 6 );
		int i = 7;
		for ( int r = 0; r < 6; ++r )
			for ( int c = r; c < 6; ++c )
				row[ i++ ] = scatter[ r ][ c ];
		return row;
	}

	/** @return the moments of a stored row (d = 3), see {@link #ROW} */
	public static MatchMoments ofRow( final double[] row )
	{
		final MatchMoments m = new MatchMoments( 3 );
		m.n = row[ 0 ];
		System.arraycopy( row, 1, m.mean, 0, 6 );
		int i = 7;
		for ( int r = 0; r < 6; ++r )
			for ( int c = r; c < 6; ++c )
				m.scatter[ r ][ c ] = m.scatter[ c ][ r ] = row[ i++ ];
		return m;
	}
}
