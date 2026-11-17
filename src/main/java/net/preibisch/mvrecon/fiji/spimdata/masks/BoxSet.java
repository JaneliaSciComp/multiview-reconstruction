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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import net.preibisch.mvrecon.fiji.spimdata.masks.MaskBox.Relation;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;

/**
 * The analytic mask of a view: a set of boxes ({@link MaskBox}), each additive or subtractive, each with an optional
 * affine in front of it. No other shapes.
 *
 * <p>
 * <b>Meaning, independent of the order of the boxes:</b> a pixel is valid if it lies in at least one additive box
 * (or anywhere, if the set has no additive box) and in no subtractive box. An empty set is valid everywhere.
 * </p>
 *
 * <p>
 * A box set is defined in the pixel coordinates of the stored image of the view at full resolution (the raw stack;
 * for an ordinary view the view itself), see {@link MaskBox}. It lives in the XML and in memory only; nothing is
 * stored for it next to the XML. For a pyramid level or an image that was downsampled on the fly a pixel is valid
 * only if every pixel of the stored image that was averaged into it is valid
 * ({@code process.validregion.ViewMaskRegion}).
 * </p>
 *
 * <p>
 * Instances are immutable; {@link #with(MaskBox)} and {@link #without(MaskBox)} return new sets.
 * </p>
 */
public final class BoxSet
{
	/** the set without a box: every pixel is valid */
	public static final BoxSet EMPTY = new BoxSet( Collections.emptyList() );

	private final List< MaskBox > boxes;
	private final boolean anyAdditive;

	/**
	 * @param boxes - the boxes of the set (the list is copied; their order has no meaning)
	 */
	public BoxSet( final Collection< MaskBox > boxes )
	{
		final ArrayList< MaskBox > list = new ArrayList<>( boxes.size() );
		boolean additive = false;

		for ( final MaskBox box : boxes )
		{
			if ( box == null )
				throw new IllegalArgumentException( "A box set cannot hold null." );

			list.add( box );
			additive |= box.isAdditive();
		}

		this.boxes = Collections.unmodifiableList( list );
		this.anyAdditive = additive;
	}

	/** @return the boxes of the set (not modifiable) */
	public List< MaskBox > boxes() { return boxes; }

	/** @return whether the set has no box (every pixel is valid) */
	public boolean isEmpty() { return boxes.isEmpty(); }

	/** @return the number of boxes */
	public int size() { return boxes.size(); }

	/**
	 * @param box - a box
	 * @return a set with the boxes of this one and the box (also if this set holds an equal box already)
	 */
	public BoxSet with( final MaskBox box )
	{
		final ArrayList< MaskBox > list = new ArrayList<>( boxes );
		list.add( box );

		return new BoxSet( list );
	}

	/**
	 * @param box - a box
	 * @return a set with the boxes of this one except all that equal the box; this set if it holds none
	 */
	public BoxSet without( final MaskBox box )
	{
		if ( !boxes.contains( box ) )
			return this;

		final ArrayList< MaskBox > list = new ArrayList<>( boxes );
		list.removeIf( b -> b.equals( box ) );

		return new BoxSet( list );
	}

	/**
	 * @param x - a pixel of the stored image at full resolution
	 * @param y - its y
	 * @param z - its z
	 * @return whether the pixel is valid: in at least one additive box (or anywhere, if there is none) and in no
	 * 		subtractive box
	 */
	public boolean isValid( final double x, final double y, final double z )
	{
		boolean added = !anyAdditive;

		for ( final MaskBox box : boxes )
		{
			if ( box.isAdditive() )
			{
				added = added || box.contains( x, y, z );
			}
			else if ( box.contains( x, y, z ) )
			{
				return false;
			}
		}

		return added;
	}

	/**
	 * The answer for a whole block of pixels, from box tests alone. {@link Validity#ALL_VALID} and
	 * {@link Validity#ALL_INVALID} are never wrong; {@link Validity#MIXED} is also returned for a block whose pixels
	 * are all valid or all invalid when that does not follow from one box (e.g. a block that two additive boxes cover
	 * together).
	 *
	 * @param blockMin - the first pixel of the block, in the pixel coordinates of the stored image at full resolution
	 * @param blockMax - its last pixel
	 * @return whether all, none or possibly some pixels of the block are valid
	 */
	public Validity validity( final long[] blockMin, final long[] blockMax )
	{
		boolean insideAdditive = false, touchesAdditive = false, touchesSubtractive = false;

		for ( final MaskBox box : boxes )
		{
			final Relation relation = box.relation( blockMin, blockMax );

			if ( box.isAdditive() )
			{
				insideAdditive |= relation == Relation.INSIDE;
				touchesAdditive |= relation != Relation.OUTSIDE;
			}
			else
			{
				if ( relation == Relation.INSIDE )
					return Validity.ALL_INVALID;

				touchesSubtractive |= relation != Relation.OUTSIDE;
			}
		}

		if ( anyAdditive && !touchesAdditive )
			return Validity.ALL_INVALID;

		if ( ( !anyAdditive || insideAdditive ) && !touchesSubtractive )
			return Validity.ALL_VALID;

		return Validity.MIXED;
	}

	@Override
	public boolean equals( final Object o )
	{
		return this == o || ( o instanceof BoxSet && boxes.equals( ( ( BoxSet ) o ).boxes ) );
	}

	@Override
	public int hashCode()
	{
		return boxes.hashCode();
	}

	@Override
	public String toString()
	{
		return boxes.toString();
	}
}
