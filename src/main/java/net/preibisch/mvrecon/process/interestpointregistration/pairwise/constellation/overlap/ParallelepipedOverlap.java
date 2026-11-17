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
package net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.overlap;

import java.util.ArrayList;
import java.util.List;

import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.registration.ViewRegistration;
import net.imglib2.Dimensions;
import net.imglib2.FinalRealInterval;
import net.imglib2.RealInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.preibisch.mvrecon.fiji.spimdata.ViewExtent;

/**
 * Tight overlap test for two affine-transformed voxel cubes (parallelepipeds in world space)
 * via the 3-D Separating Axis Theorem (SAT). Used as a narrow-phase refinement on top of
 * {@link SimpleBoundingBoxOverlap}'s AABB broad phase.
 *
 * SAT for two convex parallelepipeds checks 15 candidate separating axes:
 * <ul>
 *   <li>3 face normals from each box (= 6) — cross products of edge pairs at corner 0.</li>
 *   <li>9 edge-cross-products (3 from A × 3 from B).</li>
 * </ul>
 * For each axis, project all 8 corners of each box and compare the resulting 1-D intervals.
 * Near-zero-length axes (parallel edges, 2-D views, etc.) are skipped — those degeneracies
 * never separate the volumes.
 *
 * Three questions are answered with these axes: do the two closed parallelepipeds intersect
 * ({@link #intersects(double[][], double[][])}, touching counts), do they come close to each other
 * ({@link #intersects(double[][], double[][], double)}, the test with a padding that selects the pairs of views), and
 * do they share a volume ({@link #interiorsIntersect(double[][], double[][])}, touching does not count).
 * {@link #intersectionBounds} gives the box around what two parallelepipeds share.
 */
public class ParallelepipedOverlap
{
	private static final double EPS = 1e-12;

	/** relative slack of the test with a padding, so that rounding never separates what is exactly 2 x padding apart */
	private static final double RELATIVE_SLACK = 1e-9;

	/** the 6 faces of a parallelepiped as loops of corners (corner i: bit 0 = x, bit 1 = y, bit 2 = z) */
	private static final int[][] FACES = {
			{ 0, 2, 6, 4 }, { 1, 3, 7, 5 },
			{ 0, 1, 5, 4 }, { 2, 3, 7, 6 },
			{ 0, 1, 3, 2 }, { 4, 5, 7, 6 } };

	private ParallelepipedOverlap() {}

	/**
	 * The 8 world-space corners of the extent of a view ({@link ViewExtent}) transformed by the view's
	 * registration affine: the corners of the voxel cube {@code [0..d-1]^3} of an ordinary view, the
	 * corners of the footprint (the raw stack, placed by the integer shear) of a sheared view, never
	 * those of its canvas. Returns {@code null} if the view setup has no size.
	 */
	public static double[][] corners( final BasicViewSetup vs, final ViewRegistration vr )
	{
		return ViewExtent.corners( vs, vr );
	}

	public static double[][] corners( final Dimensions dims, final AffineTransform3D transform )
	{
		final double dx = dims.dimension( 0 ) - 1;
		final double dy = dims.dimension( 1 ) - 1;
		final double dz = dims.dimension( 2 ) - 1;
		// Corner i: bit 0 = x, bit 1 = y, bit 2 = z.
		final double[][] src = {
				{ 0,  0,  0  }, { dx, 0,  0  }, { 0,  dy, 0  }, { dx, dy, 0  },
				{ 0,  0,  dz }, { dx, 0,  dz }, { 0,  dy, dz }, { dx, dy, dz }
		};
		final double[][] out = new double[ 8 ][ 3 ];
		for ( int i = 0; i < 8; ++i )
			transform.apply( src[ i ], out[ i ] );
		return out;
	}

	/**
	 * 3-D SAT for two parallelepipeds given by their 8 world-space corners. Corner ordering
	 * must match {@link #corners(Dimensions, AffineTransform3D)}: corners 1, 2, 4 are the
	 * edges from corner 0 along x, y, z respectively.
	 */
	public static boolean intersects( final double[][] a, final double[][] b )
	{
		return !separated( a, b, 0.0, false );
	}

	/**
	 * The test of {@link #intersects(double[][], double[][])} with a padding: true unless one of the 15 axes
	 * separates the two parallelepipeds by more than {@code 2 * padding}, measured along that axis in the units of the
	 * corners (world coordinates). In other words each parallelepiped is grown by {@code padding} along every axis
	 * that is tested. With a padding of 0 this is {@link #intersects(double[][], double[][])}.
	 *
	 * <p>
	 * For two boxes along the world axes the 15 axes are the world axes, so the test is: the gap between the two boxes
	 * is at most {@code 2 * padding} in x, in y and in z, which is the test of two bounding boxes that are each
	 * expanded by {@code padding}. In general the gap along any axis is at most the distance of the two
	 * parallelepipeds, so everything closer than {@code 2 * padding} passes, and (as for boxes) two parallelepipeds
	 * that face each other with a corner or an edge pass up to a somewhat larger distance.
	 * </p>
	 *
	 * @param a - the 8 corners of the first parallelepiped, in the order of {@link #corners(Dimensions, AffineTransform3D)}
	 * @param b - the 8 corners of the second parallelepiped
	 * @param padding - by how much each parallelepiped is grown, 0 or larger
	 * @return whether the padded parallelepipeds intersect
	 */
	public static boolean intersects( final double[][] a, final double[][] b, final double padding )
	{
		return !separated( a, b, Math.max( 0.0, 2.0 * padding ), false );
	}

	/**
	 * Whether two parallelepipeds share a volume: true unless one of the 15 axes separates them or they only touch
	 * along it. Two parallelepipeds that share a face, an edge or a corner intersect
	 * ({@link #intersects(double[][], double[][])}), but their interiors do not. A flat parallelepiped (a 2-D view)
	 * has no interior, so it shares no volume with anything.
	 *
	 * @param a - the 8 corners of the first parallelepiped, in the order of {@link #corners(Dimensions, AffineTransform3D)}
	 * @param b - the 8 corners of the second parallelepiped
	 * @return whether the interiors of the two parallelepipeds intersect
	 */
	public static boolean interiorsIntersect( final double[][] a, final double[][] b )
	{
		return !isFlat( a ) && !isFlat( b ) && !separated( a, b, 0.0, true );
	}

	/** whether the three edges at corner 0 span no volume */
	private static boolean isFlat( final double[][] corners )
	{
		final double[] e0 = sub( corners[ 1 ], corners[ 0 ] );
		final double[] normal = cross( sub( corners[ 2 ], corners[ 0 ] ), sub( corners[ 4 ], corners[ 0 ] ) );

		return Math.abs( e0[ 0 ] * normal[ 0 ] + e0[ 1 ] * normal[ 1 ] + e0[ 2 ] * normal[ 2 ] ) < EPS;
	}

	/**
	 * The smallest box along the world axes that contains the intersection of two parallelepipeds. Each parallelepiped
	 * is given as a box and the affine that maps the box to world coordinates (for a view: the box of its
	 * {@link ViewExtent} and {@link ViewExtent#boxToWorld(AffineTransform3D)}).
	 *
	 * <p>
	 * The intersection of two parallelepipeds is a convex polytope, not a box. Each of its vertices lies on a face of
	 * one of the two, inside the other, so the faces of A are clipped by the six half-spaces of B and the faces of B
	 * by those of A (polygon clipping, done in the coordinates of the clipping box, where its half-spaces are the
	 * bounds of the box), and the bounds of all vertices that remain are returned. A box may be flat (a 2-D view), the
	 * affines have to be invertible.
	 * </p>
	 *
	 * @param boxA - the box of the first parallelepiped
	 * @param aToWorld - the affine that maps {@code boxA} to world coordinates
	 * @param boxB - the box of the second parallelepiped
	 * @param bToWorld - the affine that maps {@code boxB} to world coordinates
	 * @return the bounds of the intersection in world coordinates, null if the two do not intersect. Two that only
	 * 		touch give the bounds of what they have in common (a face, an edge, a point) or null, as rounding decides;
	 * 		{@link #interiorsIntersect(double[][], double[][])} says whether there is a volume.
	 */
	public static RealInterval intersectionBounds( final RealInterval boxA, final AffineTransform3D aToWorld, final RealInterval boxB, final AffineTransform3D bToWorld )
	{
		final double[] min = new double[] { Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY };
		final double[] max = new double[] { Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };

		final boolean facesOfA = clipFaces( boxA, aToWorld, boxB, bToWorld, min, max );
		final boolean facesOfB = clipFaces( boxB, bToWorld, boxA, aToWorld, min, max );

		return facesOfA || facesOfB ? new FinalRealInterval( min, max ) : null;
	}

	/**
	 * Clips the 6 faces of a parallelepiped (a box and its affine to world) by another one and extends min and max by
	 * the vertices that remain, in world coordinates.
	 *
	 * @return whether anything remained
	 */
	private static boolean clipFaces( final RealInterval box, final AffineTransform3D toWorld, final RealInterval clipBox, final AffineTransform3D clipToWorld, final double[] min, final double[] max )
	{
		// the coordinates of the box to those of the clipping box, where the clipping half-spaces are its bounds
		// (inverse() is the linked inverse, not a copy)
		final AffineTransform3D toClip = clipToWorld.inverse().copy();
		toClip.concatenate( toWorld );

		final double[][] corners = new double[ 8 ][ 3 ];

		for ( int i = 0; i < 8; ++i )
		{
			for ( int d = 0; d < 3; ++d )
				corners[ i ][ d ] = ( i & ( 1 << d ) ) == 0 ? box.realMin( d ) : box.realMax( d );

			toClip.apply( corners[ i ], corners[ i ] );
		}

		final double[] world = new double[ 3 ];
		boolean any = false;

		for ( final int[] face : FACES )
		{
			List< double[] > polygon = new ArrayList<>( 10 );

			for ( final int corner : face )
				polygon.add( corners[ corner ] );

			for ( int d = 0; d < 3 && !polygon.isEmpty(); ++d )
			{
				polygon = clip( polygon, d, clipBox.realMin( d ), true );
				polygon = clip( polygon, d, clipBox.realMax( d ), false );
			}

			for ( final double[] vertex : polygon )
			{
				clipToWorld.apply( vertex, world );

				for ( int d = 0; d < 3; ++d )
				{
					min[ d ] = Math.min( min[ d ], world[ d ] );
					max[ d ] = Math.max( max[ d ], world[ d ] );
				}

				any = true;
			}
		}

		return any;
	}

	/**
	 * Clips a polygon (a closed loop of vertices) by the half-space {@code x[d] >= bound} (lower) or
	 * {@code x[d] <= bound} (upper), Sutherland-Hodgman. A vertex on the bound is inside; a vertex that is created on
	 * the bound has exactly that coordinate.
	 */
	private static List< double[] > clip( final List< double[] > polygon, final int d, final double bound, final boolean lower )
	{
		final int n = polygon.size();
		final List< double[] > clipped = new ArrayList<>( n + 1 );

		for ( int i = 0; i < n; ++i )
		{
			final double[] current = polygon.get( i );
			final double[] previous = polygon.get( ( i + n - 1 ) % n );

			final boolean currentInside = lower ? current[ d ] >= bound : current[ d ] <= bound;
			final boolean previousInside = lower ? previous[ d ] >= bound : previous[ d ] <= bound;

			if ( currentInside != previousInside )
			{
				// the edge crosses the bound
				final double t = ( bound - previous[ d ] ) / ( current[ d ] - previous[ d ] );
				final double[] crossing = new double[ 3 ];

				for ( int e = 0; e < 3; ++e )
					crossing[ e ] = previous[ e ] + t * ( current[ e ] - previous[ e ] );

				crossing[ d ] = bound;
				clipped.add( crossing );
			}

			if ( currentInside )
				clipped.add( current );
		}

		return clipped;
	}

	/**
	 * Whether one of the 15 axes separates the two parallelepipeds: by more than {@code distance} (in the units of the
	 * corners), or, if {@code touchingSeparates}, by 0 or more.
	 */
	private static boolean separated( final double[][] a, final double[][] b, final double distance, final boolean touchingSeparates )
	{
		final double[] eA0 = sub( a[ 1 ], a[ 0 ] );
		final double[] eA1 = sub( a[ 2 ], a[ 0 ] );
		final double[] eA2 = sub( a[ 4 ], a[ 0 ] );
		final double[] eB0 = sub( b[ 1 ], b[ 0 ] );
		final double[] eB1 = sub( b[ 2 ], b[ 0 ] );
		final double[] eB2 = sub( b[ 4 ], b[ 0 ] );

		// 3 face normals from A
		if ( separated( a, b, cross( eA0, eA1 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eA0, eA2 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eA1, eA2 ), distance, touchingSeparates ) ) return true;
		// 3 face normals from B
		if ( separated( a, b, cross( eB0, eB1 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eB0, eB2 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eB1, eB2 ), distance, touchingSeparates ) ) return true;
		// 9 edge × edge
		if ( separated( a, b, cross( eA0, eB0 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eA0, eB1 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eA0, eB2 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eA1, eB0 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eA1, eB1 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eA1, eB2 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eA2, eB0 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eA2, eB1 ), distance, touchingSeparates ) ) return true;
		if ( separated( a, b, cross( eA2, eB2 ), distance, touchingSeparates ) ) return true;
		return false;
	}

	/** Returns true iff the corner-projections of A and B onto {@code axis} are disjoint and, for a
	 *  {@code distance} above 0, more than that apart (if {@code touchingSeparates}: disjoint or touching).
	 *  Degenerate (near-zero-length) axes return false (cannot separate). */
	private static boolean separated( final double[][] a, final double[][] b, final double[] axis, final double distance, final boolean touchingSeparates )
	{
		final double len2 = axis[ 0 ] * axis[ 0 ] + axis[ 1 ] * axis[ 1 ] + axis[ 2 ] * axis[ 2 ];
		if ( len2 < EPS )
			return false;
		double minA = Double.POSITIVE_INFINITY, maxA = Double.NEGATIVE_INFINITY;
		for ( int i = 0; i < 8; ++i )
		{
			final double p = a[ i ][ 0 ] * axis[ 0 ] + a[ i ][ 1 ] * axis[ 1 ] + a[ i ][ 2 ] * axis[ 2 ];
			if ( p < minA ) minA = p;
			if ( p > maxA ) maxA = p;
		}
		double minB = Double.POSITIVE_INFINITY, maxB = Double.NEGATIVE_INFINITY;
		for ( int i = 0; i < 8; ++i )
		{
			final double p = b[ i ][ 0 ] * axis[ 0 ] + b[ i ][ 1 ] * axis[ 1 ] + b[ i ][ 2 ] * axis[ 2 ];
			if ( p < minB ) minB = p;
			if ( p > maxB ) maxB = p;
		}
		if ( touchingSeparates )
			return maxA <= minB || maxB <= minA;
		if ( distance <= 0 )
			return maxA < minB || maxB < minA;
		// the projections are in units of the length of the axis; the slack is relative to the numbers that are
		// subtracted, so that rounding never separates two that are exactly the distance apart
		final double gap = Math.max( minB - maxA, minA - maxB );
		final double magnitude = Math.max( Math.max( Math.abs( minA ), Math.abs( maxA ) ), Math.max( Math.abs( minB ), Math.abs( maxB ) ) );
		return gap > distance * Math.sqrt( len2 ) + RELATIVE_SLACK * magnitude;
	}

	private static double[] sub( final double[] u, final double[] v )
	{
		return new double[] { u[ 0 ] - v[ 0 ], u[ 1 ] - v[ 1 ], u[ 2 ] - v[ 2 ] };
	}

	private static double[] cross( final double[] u, final double[] v )
	{
		return new double[] {
				u[ 1 ] * v[ 2 ] - u[ 2 ] * v[ 1 ],
				u[ 2 ] * v[ 0 ] - u[ 0 ] * v[ 2 ],
				u[ 0 ] * v[ 1 ] - u[ 1 ] * v[ 0 ]
		};
	}
}
