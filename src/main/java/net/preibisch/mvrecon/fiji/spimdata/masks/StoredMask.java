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

/**
 * A stored mask as a view's mask definition refers to it: the name of its group in the dataset's {@code masks.zarr}
 * ({@link MaskStore}), whether it is 3D or 2D with which plane, and at which downsampling of the stored image it is
 * defined.
 *
 * <h2>Frames and units</h2>
 * <ul>
 * <li>A stored mask is defined on the <b>stored image of a view</b> (the raw stack; for an ordinary view the view
 * itself; for a sheared view NOT the canvas), at full resolution or at a stated downsampling of it.</li>
 * <li><b>Downsampling</b>: whole factors (x, y, z) of at least 1. Voxel v of the mask stands for the pixels
 * {@code [f * v, f * v + f - 1]} of the stored image per axis, as a pyramid level of an image does. A mask therefore
 * fits a stored image of W x H x D pixels if its size along every axis it has lies between {@code floor( W / f )} and
 * {@code ceil( W / f )} ({@link #fits(long[], long[])}); pixels beyond the last voxel take the value of the last
 * voxel.</li>
 * <li><b>2D masks</b> name their plane ({@link Plane#XY}, {@link Plane#XZ} or {@link Plane#YZ}) and are constant
 * along the third axis, whose downsampling factor has no meaning (it is stored as 1).</li>
 * <li><b>Values</b>: 8 bit unsigned, 255 = valid, 0 = invalid.</li>
 * </ul>
 *
 * <p>
 * Instances are immutable.
 * </p>
 */
public final class StoredMask
{
	/**
	 * The axes of a stored mask: all three, or the two of a plane (the mask is then constant along the third).
	 */
	public enum Plane
	{
		/** a 3D mask */
		XYZ( 0, 1, 2 ),

		/** a 2D mask in the plane of x and y, constant along z */
		XY( 0, 1 ),

		/** a 2D mask in the plane of x and z, constant along y */
		XZ( 0, 2 ),

		/** a 2D mask in the plane of y and z, constant along x */
		YZ( 1, 2 );

		private final int[] axes;

		Plane( final int... axes )
		{
			this.axes = axes;
		}

		/** @return the axes of the mask (0 = x, 1 = y, 2 = z), in the order of the dimensions of its arrays */
		public int[] axes() { return axes.clone(); }

		/** @return the number of dimensions of the mask (3 or 2) */
		public int numDimensions() { return axes.length; }

		/**
		 * @param axis - an axis of the stored image (0 = x, 1 = y, 2 = z)
		 * @return the dimension of the mask's arrays that runs along the axis, -1 if the mask is constant along it
		 */
		public int dimensionOf( final int axis )
		{
			for ( int i = 0; i < axes.length; ++i )
				if ( axes[ i ] == axis )
					return i;

			return -1;
		}

		/**
		 * @param values - one value per dimension of the mask's arrays
		 * @param missing - the value of the axis the mask is constant along
		 * @return the values per axis (x, y, z)
		 */
		public long[] toXYZ( final long[] values, final long missing )
		{
			final long[] xyz = new long[] { missing, missing, missing };

			for ( int i = 0; i < axes.length; ++i )
				xyz[ axes[ i ] ] = values[ i ];

			return xyz;
		}

		/**
		 * @param xyz - one value per axis (x, y, z)
		 * @return the values of the axes of the mask, in the order of the dimensions of its arrays
		 */
		public long[] fromXYZ( final long[] xyz )
		{
			final long[] values = new long[ axes.length ];

			for ( int i = 0; i < axes.length; ++i )
				values[ i ] = xyz[ axes[ i ] ];

			return values;
		}
	}

	private final String name;
	private final Plane plane;
	private final long[] downsampling;

	/**
	 * @param name - the name of the mask: its group in the dataset's {@code masks.zarr}
	 * @param plane - {@link Plane#XYZ} for a 3D mask, otherwise the plane of a 2D mask
	 * @param downsampling - the downsampling (x, y, z) of the stored image the mask is defined at, whole factors of
	 * 		at least 1; null for full resolution. The factor of the axis a 2D mask is constant along is ignored.
	 */
	public StoredMask( final String name, final Plane plane, final long[] downsampling )
	{
		if ( name == null || name.trim().isEmpty() )
			throw new IllegalArgumentException( "A stored mask needs a name." );

		if ( plane == null )
			throw new IllegalArgumentException( "A stored mask is 3D (XYZ) or has a plane (XY, XZ, YZ)." );

		this.name = name;
		this.plane = plane;
		this.downsampling = new long[] { 1, 1, 1 };

		if ( downsampling != null )
		{
			if ( downsampling.length != 3 )
				throw new IllegalArgumentException( "The downsampling of a mask has three factors (x, y, z), not " + Arrays.toString( downsampling ) + "." );

			for ( int d = 0; d < 3; ++d )
			{
				if ( plane.dimensionOf( d ) < 0 )
					continue;

				if ( downsampling[ d ] < 1 )
					throw new IllegalArgumentException( "The downsampling of a mask must be at least 1 per axis, not " + Arrays.toString( downsampling ) + "." );

				this.downsampling[ d ] = downsampling[ d ];
			}
		}
	}

	/** @return the name of the mask: its group in the dataset's {@code masks.zarr} */
	public String name() { return name; }

	/** @return {@link Plane#XYZ} for a 3D mask, otherwise the plane of a 2D mask */
	public Plane plane() { return plane; }

	/** @return the downsampling (x, y, z) of the stored image the mask is defined at (a copy; 1 for the axis a 2D mask is constant along) */
	public long[] downsampling() { return downsampling.clone(); }

	/**
	 * Whether a mask of a given size fits a stored image, see the class description.
	 *
	 * @param maskSize - the size of the mask per axis (x, y, z); the entry of the axis a 2D mask is constant along is ignored
	 * @param rawSize - the size of the stored image at full resolution (W, H, D)
	 * @return whether the mask covers the stored image at its downsampling
	 */
	public boolean fits( final long[] maskSize, final long[] rawSize )
	{
		for ( int d = 0; d < 3; ++d )
		{
			if ( plane.dimensionOf( d ) < 0 )
				continue;

			final long f = downsampling[ d ];

			if ( maskSize[ d ] < Math.max( 1, rawSize[ d ] / f ) || maskSize[ d ] > ( rawSize[ d ] + f - 1 ) / f )
				return false;
		}

		return true;
	}

	@Override
	public boolean equals( final Object o )
	{
		if ( this == o )
			return true;

		if ( !( o instanceof StoredMask ) )
			return false;

		final StoredMask m = ( StoredMask ) o;

		return name.equals( m.name ) && plane == m.plane && Arrays.equals( downsampling, m.downsampling );
	}

	@Override
	public int hashCode()
	{
		return 31 * ( 31 * name.hashCode() + plane.hashCode() ) + Arrays.hashCode( downsampling );
	}

	@Override
	public String toString()
	{
		return "stored mask '" + name + "' (" + ( plane == Plane.XYZ ? "3D" : "2D " + plane ) + ", downsampling " + Arrays.toString( downsampling ) + ")";
	}
}
