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

import java.util.Objects;

/**
 * The definition of a mask: a stored mask ({@link StoredMask}), a box set ({@link BoxSet}), or both. A pixel is
 * valid if it is valid in the stored mask AND in the box set; a part that is missing is valid everywhere.
 *
 * <p>
 * A definition says nothing about views. {@link ViewMasks} assigns definitions to views, so that one definition
 * serves many views ("all views", "channel 1"). Both parts are defined on the stored image of a view (the raw stack)
 * at full resolution, see {@link StoredMask} and {@link MaskBox}.
 * </p>
 *
 * <p>
 * Instances are immutable; the {@code with...} methods return new definitions.
 * </p>
 */
public final class MaskDefinition
{
	private final StoredMask stored;
	private final BoxSet boxes;

	/**
	 * @param stored - the stored mask, null for none
	 * @param boxes - the box set, null or empty for none
	 */
	public MaskDefinition( final StoredMask stored, final BoxSet boxes )
	{
		this.stored = stored;
		this.boxes = boxes == null ? BoxSet.EMPTY : boxes;
	}

	/** @return the stored mask, null if the definition has none */
	public StoredMask stored() { return stored; }

	/** @return the box set, never null; empty if the definition has none */
	public BoxSet boxes() { return boxes; }

	/** @return whether the definition has a stored mask */
	public boolean hasStored() { return stored != null; }

	/** @return whether the definition has boxes */
	public boolean hasBoxes() { return !boxes.isEmpty(); }

	/** @return whether the definition has neither a stored mask nor a box: every pixel is valid, it is no mask */
	public boolean isEmpty() { return stored == null && boxes.isEmpty(); }

	/**
	 * @param stored - a stored mask, null for none
	 * @return this definition with that stored mask (its boxes are kept)
	 */
	public MaskDefinition withStored( final StoredMask stored )
	{
		return new MaskDefinition( stored, boxes );
	}

	/**
	 * @param boxes - a box set, null or empty for none
	 * @return this definition with that box set (its stored mask is kept)
	 */
	public MaskDefinition withBoxes( final BoxSet boxes )
	{
		return new MaskDefinition( stored, boxes );
	}

	@Override
	public boolean equals( final Object o )
	{
		if ( this == o )
			return true;

		if ( !( o instanceof MaskDefinition ) )
			return false;

		final MaskDefinition m = ( MaskDefinition ) o;

		return Objects.equals( stored, m.stored ) && boxes.equals( m.boxes );
	}

	@Override
	public int hashCode()
	{
		return 31 * Objects.hashCode( stored ) + boxes.hashCode();
	}

	@Override
	public String toString()
	{
		if ( isEmpty() )
			return "no mask";

		return ( stored == null ? "" : stored.toString() ) + ( stored != null && !boxes.isEmpty() ? " AND " : "" ) + ( boxes.isEmpty() ? "" : boxes.size() + " box(es) " + boxes );
	}
}
