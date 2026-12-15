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
package net.preibisch.mvrecon.process.interestpointregistration.global.pointmatchcreating.strong;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import mpicbg.models.Model;
import mpicbg.models.PointMatch;
import mpicbg.models.Tile;
import mpicbg.spim.data.sequence.ViewId;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.MatchMoments;
import net.preibisch.mvrecon.process.interestpointregistration.global.CompressedMatches;
import net.preibisch.mvrecon.process.interestpointregistration.global.pointmatchcreating.PointMatchCreator;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

/**
 * The matches of a solve made from the moments of the correspondences of every pair of views (as the interest point store
 * keeps them, {@code InterestPointsZarr.getCorrespondenceMoments()}) instead of the correspondences: the compressed matches
 * of {@link CompressedMatches}, the same fits as {@link InterestPointMatchCreator} with the correspondences, without
 * loading them. The weight of a pair is the mean of its two label weights, as there (whose weights from grouping are
 * overwritten by the label weights). No link removal (the original matches are not there), the errors are the weighted RMS.
 *
 * @author Stephan Preibisch
 */
public class MomentsPointMatchCreator implements PointMatchCreator
{
	/**
	 * The correspondences of (a, labelA) to (b, labelB).
	 *
	 * @param moments - their moments in the coordinates of the solve (registered), n = 0 for a view without correspondences
	 */
	public record MomentsPair( ViewId a, String labelA, ViewId b, String labelB, MatchMoments moments ) {}

	final List< MomentsPair > pairs;
	final Map< ViewId, ? extends Map< String, Double > > labelMap;

	public MomentsPointMatchCreator( final List< MomentsPair > pairs, final Map< ViewId, ? extends Map< String, Double > > labelMap )
	{
		this.pairs = pairs;
		this.labelMap = labelMap;
	}

	@Override
	public HashSet< ViewId > getAllViews()
	{
		final HashSet< ViewId > views = new HashSet<>();
		for ( final MomentsPair pair : pairs )
		{
			views.add( pair.a() );
			views.add( pair.b() );
		}
		return views;
	}

	@Override
	public < M extends Model< M > > void assignWeights(
			final HashMap< ViewId, Tile< M > > tileMap,
			final ArrayList< Group< ViewId > > groups,
			final Collection< ViewId > fixedViews )
	{
		// the label weights are assigned with the matches
	}

	@Override
	public < M extends Model< M > > void assignPointMatches(
			final HashMap< ViewId, Tile< M > > tileMap,
			final ArrayList< Group< ViewId > > groups,
			final Collection< ViewId > fixedViews )
	{
		// one beta for all pairs: the fits do not depend on it, it only has to be at least n / 14 for every pair
		double maxN = 0;
		for ( final MomentsPair pair : pairs )
			maxN = Math.max( maxN, pair.moments().n() );
		final double beta = 2.0 * maxN;

		long connected = 0, correspondences = 0, matches = 0;
		for ( final MomentsPair pair : pairs )
		{
			final Tile< M > tileA = tileMap.get( pair.a() );
			final Tile< M > tileB = tileMap.get( pair.b() );
			final double w = ( labelMap.get( pair.a() ).get( pair.labelA() ) + labelMap.get( pair.b() ).get( pair.labelB() ) ) / 2;

			if ( pair.moments().n() == 0 || tileA == null || tileB == null || tileA == tileB || !( w > 0 ) )
				continue;

			final PointMatch[][] compressed = CompressedMatches.compress( pair.moments(), w, beta );
			tileA.addMatches( Arrays.asList( compressed[ 0 ] ) );
			tileB.addMatches( Arrays.asList( compressed[ 1 ] ) );
			tileA.addConnectedTile( tileB );
			tileB.addConnectedTile( tileA );

			++connected;
			correspondences += (long) pair.moments().n();
			matches += compressed[ 0 ].length;
		}

		IOFunctions.println( "Pairwise connection summary: " + connected + " pair(s) total, " + correspondences + " correspondences (from their stored moments, " + matches + " compressed matches)" );
	}

	@Override
	public boolean assignsCompressedMatches() { return true; }
}
