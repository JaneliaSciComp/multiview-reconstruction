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
package net.preibisch.mvrecon.fiji.spimdata.masks;

import java.util.Arrays;

import net.imglib2.RealInterval;
import net.imglib2.realtransform.AffineTransform3D;

/**
 * One box of a {@link BoxSet}, the analytic mask of a view: additive (pixels inside it are valid) or subtractive
 * (pixels inside it are invalid), with an optional affine in front of it.
 *
 * <h2>Frames and units</h2>
 * <ul>
 * <li><b>Pixels of the stored image.</b> A box is asked about pixels of the stored image of the view at full
 * resolution: the raw stack. For an ordinary view that is the view itself; for a sheared (stage-scanned) view it is the
 * raw stack below the loader that serves the canvas, NOT the canvas. A pixel is the point at its integer coordinates
 * (its centre).</li>
 * <li><b>Box space.</b> The bounds of the box are given in box space, which is the pixel space of the stored image
 * unless the box has an affine: then the affine maps stored-image pixels to box space. For a bounding box that was
 * drawn in world coordinates the affine is the transformation of the view's stored-image pixels to world coordinates
 * at the moment the box was added, frozen: the box stays on the data when the view is registered again.</li>
 * <li><b>Bounds.</b> A pixel lies in the box if its position in box space is {@code >= min} and {@code <= max} in
 * every dimension (closed on both sides; the unit is that of box space). Each bound may be open:
 * {@code Double.NEGATIVE_INFINITY} as a min, {@code Double.POSITIVE_INFINITY} as a max. A range of planes, a strip or
 * a border therefore is a box.</li>
 * </ul>
 *
 * <p>
 * Instances are immutable.
 * </p>
 */
public final class MaskBox
{
	/**
	 * How a block of pixels lies to a box.
	 */
	public enum Relation
	{
		/** every pixel of the block lies in the box */
		INSIDE,

		/** no pixel of the block lies in the box */
		OUTSIDE,

		/** some pixels of the block may lie in the box and some may not */
		PARTLY
	}

	private final double[] min, max;
	private final boolean additive;

	/** stored-image pixels to box space, row packed (12 values); null for the identity */
	private final double[] transform;

	/**
	 * @param min - the lower bounds of the box in box space (x, y, z); {@code Double.NEGATIVE_INFINITY} = open
	 * @param max - the upper bounds of the box in box space (x, y, z), inclusive; {@code Double.POSITIVE_INFINITY} = open
	 * @param additive - whether the pixels in the box are valid (additive) or invalid (subtractive)
	 * @param transform - the affine from the pixels of the stored image (full resolution) to box space, null for the
	 * 		identity (it is copied)
	 * @throws IllegalArgumentException if a bound is NaN, a min is larger than its max, or there are not three dimensions
	 */
	public MaskBox( final double[] min, final double[] max, final boolean additive, final AffineTransform3D transform )
	{
		if ( min == null || max == null || min.length != 3 || max.length != 3 )
			throw new IllegalArgumentException( "A mask box has three dimensions." );

		for ( int d = 0; d < 3; ++d )
			if ( Double.isNaN( min[ d ] ) || Double.isNaN( max[ d ] ) || min[ d ] > max[ d ] || min[ d ] == Double.POSITIVE_INFINITY || max[ d ] == Double.NEGATIVE_INFINITY )
				throw new IllegalArgumentException( "Not the bounds of a mask box: min " + Arrays.toString( min ) + ", max " + Arrays.toString( max ) + "." );

		this.min = min.clone();
		this.max = max.clone();
		this.additive = additive;
		this.transform = transform == null || transform.isIdentity() ? null : transform.getRowPackedCopy();
	}

	/**
	 * @param box - the bounds of the box in box space (inclusive)
	 * @param additive - whether the pixels in the box are valid (additive) or invalid (subtractive)
	 * @param transform - the affine from the pixels of the stored image to box space, null for the identity
	 * @return the box
	 */
	public static MaskBox of( final RealInterval box, final boolean additive, final AffineTransform3D transform )
	{
		return new MaskBox( box.minAsDoubleArray(), box.maxAsDoubleArray(), additive, transform );
	}

	/**
	 * A range along one dimension, open in the two others: a range of planes (d = 2), a strip, a border.
	 *
	 * @param d - the dimension (0 = x, 1 = y, 2 = z)
	 * @param from - the first pixel of the range; {@code Double.NEGATIVE_INFINITY} = open
	 * @param to - the last pixel of the range (inclusive); {@code Double.POSITIVE_INFINITY} = open
	 * @param additive - whether the pixels in the range are valid (additive) or invalid (subtractive)
	 * @return the box, in the pixel coordinates of the stored image
	 */
	public static MaskBox range( final int d, final double from, final double to, final boolean additive )
	{
		final double[] min = new double[] { Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
		final double[] max = new double[] { Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY };

		min[ d ] = from;
		max[ d ] = to;

		return new MaskBox( min, max, additive, null );
	}

	/** @return whether the pixels in the box are valid (additive); otherwise they are invalid (subtractive) */
	public boolean isAdditive() { return additive; }

	/** @return the lower bounds of the box in box space (a copy); {@code Double.NEGATIVE_INFINITY} = open */
	public double[] min() { return min.clone(); }

	/** @return the upper bounds of the box in box space, inclusive (a copy); {@code Double.POSITIVE_INFINITY} = open */
	public double[] max() { return max.clone(); }

	/** @return whether the box has an affine in front of it (box space is not the pixel space of the stored image) */
	public boolean hasTransform() { return transform != null; }

	/** @return the affine from the pixels of the stored image to box space (a new instance), null for the identity */
	public AffineTransform3D transform()
	{
		if ( transform == null )
			return null;

		final AffineTransform3D t = new AffineTransform3D();
		t.set( transform );

		return t;
	}

	/**
	 * @param x - a position in the pixel coordinates of the stored image (full resolution)
	 * @param y - its y
	 * @param z - its z
	 * @return whether the position lies in the box
	 */
	public boolean contains( final double x, final double y, final double z )
	{
		if ( transform == null )
			return x >= min[ 0 ] && x <= max[ 0 ] && y >= min[ 1 ] && y <= max[ 1 ] && z >= min[ 2 ] && z <= max[ 2 ];

		for ( int d = 0; d < 3; ++d )
		{
			final double v = transform[ 4 * d ] * x + transform[ 4 * d + 1 ] * y + transform[ 4 * d + 2 ] * z + transform[ 4 * d + 3 ];

			// written so that a NaN is not in the box
			if ( !( v >= min[ d ] && v <= max[ d ] ) )
				return false;
		}

		return true;
	}

	/**
	 * How a block of pixels of the stored image lies to the box. {@link Relation#INSIDE} and {@link Relation#OUTSIDE}
	 * are never wrong; for a box with an affine {@link Relation#PARTLY} may also be returned for a block that is
	 * outside (it is decided from the bounding box of the block in box space).
	 *
	 * @param blockMin - the first pixel of the block, in the pixel coordinates of the stored image
	 * @param blockMax - its last pixel
	 * @return how the block lies to the box
	 */
	public Relation relation( final long[] blockMin, final long[] blockMax )
	{
		boolean inside = true;

		if ( transform == null )
		{
			for ( int d = 0; d < 3; ++d )
			{
				if ( blockMax[ d ] < min[ d ] || blockMin[ d ] > max[ d ] )
					return Relation.OUTSIDE;

				inside &= blockMin[ d ] >= min[ d ] && blockMax[ d ] <= max[ d ];
			}

			return inside ? Relation.INSIDE : Relation.PARTLY;
		}

		// the box is convex: the block is inside if its corners are, and outside if all corners are beyond one face
		final boolean[] allBelow = new boolean[] { true, true, true };
		final boolean[] allAbove = new boolean[] { true, true, true };

		for ( int corner = 0; corner < 8; ++corner )
		{
			final double x = ( corner & 1 ) == 0 ? blockMin[ 0 ] : blockMax[ 0 ];
			final double y = ( corner & 2 ) == 0 ? blockMin[ 1 ] : blockMax[ 1 ];
			final double z = ( corner & 4 ) == 0 ? blockMin[ 2 ] : blockMax[ 2 ];

			for ( int d = 0; d < 3; ++d )
			{
				final double v = transform[ 4 * d ] * x + transform[ 4 * d + 1 ] * y + transform[ 4 * d + 2 ] * z + transform[ 4 * d + 3 ];

				final boolean below = v < min[ d ];
				final boolean above = v > max[ d ];

				allBelow[ d ] &= below;
				allAbove[ d ] &= above;
				inside &= !below && !above && !Double.isNaN( v );
			}
		}

		if ( inside )
			return Relation.INSIDE;

		for ( int d = 0; d < 3; ++d )
			if ( allBelow[ d ] || allAbove[ d ] )
				return Relation.OUTSIDE;

		return Relation.PARTLY;
	}

	@Override
	public boolean equals( final Object o )
	{
		if ( this == o )
			return true;

		if ( !( o instanceof MaskBox ) )
			return false;

		final MaskBox b = ( MaskBox ) o;

		return additive == b.additive && Arrays.equals( min, b.min ) && Arrays.equals( max, b.max ) && Arrays.equals( transform, b.transform );
	}

	@Override
	public int hashCode()
	{
		return 31 * ( 31 * ( 31 * Arrays.hashCode( min ) + Arrays.hashCode( max ) ) + Arrays.hashCode( transform ) ) + ( additive ? 1 : 0 );
	}

	@Override
	public String toString()
	{
		return ( additive ? "additive" : "subtractive" ) + " box " + Arrays.toString( min ) + " - " + Arrays.toString( max ) + ( transform == null ? "" : " behind the affine " + Arrays.toString( transform ) );
	}
}
