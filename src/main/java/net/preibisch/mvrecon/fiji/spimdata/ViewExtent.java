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
package net.preibisch.mvrecon.fiji.spimdata;

import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.registration.ViewRegistration;
import net.imglib2.Dimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RealInterval;
import net.imglib2.RealLocalizable;
import net.imglib2.realtransform.AffineTransform3D;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;

/**
 * The extent of a view for planning: where the view has data. It is a box and the affine that maps the box into the
 * pixel coordinates of the view, i.e. the coordinates the view's registration starts from ("view pixels", full
 * resolution):
 * <ul>
 * <li>an ordinary view: its image box {@code [0, size - 1]} and the identity;</li>
 * <li>a sheared (stage-scanned) view ({@link Shear}): the whole raw stack {@code [0, rawSize - 1]} and the mapping of
 * raw pixels to canvas pixels of level 0 ({@link ShearGeometry.Level#rawToCanvas()}). The image of a sheared view is the
 * canvas, the raw stack with every plane shifted by a whole number of pixels and padded with zeros to a box, and its
 * data only fills a slanted part of that box: the footprint.</li>
 * </ul>
 * <b>The footprint is the extent of a view, never the canvas box.</b> Everything that plans with the extent of a view
 * (which views overlap, the bounding box of a fusion, which interest points lie in another view, where a regular grid
 * puts its tiles) asks this class instead of taking the size of the view setup. The extent of a view is a
 * parallelepiped in world coordinates, with or without shear, so the maths is the same for both.
 *
 * <p>
 * The shear is read from the view setup ({@link Shear#of(BasicViewSetup)}), no image loader is needed. The border that
 * makes a sheared view <i>valid</i> for interpolation ({@link ShearGeometry.Level#validRawBox()}) is not part of the
 * extent, and neither are masks.
 * </p>
 *
 * <p>
 * Instances are immutable. For an ordinary view all numbers are those of the image box under the registration:
 * {@link #boundingBox(AffineTransform3D)} is {@code registration.estimateBounds( [0, size - 1] )},
 * {@link #corners(AffineTransform3D)} are the corners of the image box under the registration.
 * </p>
 */
public class ViewExtent
{
	private final FinalInterval box;

	/** box coordinates to view pixels, null for the identity */
	private final AffineTransform3D boxToView;

	/** view pixels to box coordinates (row packed), null for the identity */
	private final double[] viewToBox;

	/**
	 * @param box - the box that holds the data of the view (three dimensions)
	 * @param boxToView - the affine that maps the box into the pixel coordinates of the view, null for the identity
	 */
	public ViewExtent( final Interval box, final AffineTransform3D boxToView )
	{
		if ( box == null || box.numDimensions() != 3 )
			throw new IllegalArgumentException( "The extent of a view must have three dimensions." );

		this.box = new FinalInterval( box );

		if ( boxToView == null || boxToView.isIdentity() )
		{
			this.boxToView = null;
			this.viewToBox = null;
		}
		else
		{
			this.boxToView = boxToView.copy();
			this.viewToBox = this.boxToView.inverse().getRowPackedCopy();
		}
	}

	/**
	 * The extent of a view setup.
	 *
	 * @param setup - a view setup
	 * @return its extent: the raw stack and the integer shear of a sheared view setup, the image box and the identity
	 * 		of any other; null if the view setup is null or is not sheared and has no size
	 */
	public static ViewExtent of( final BasicViewSetup setup )
	{
		if ( setup == null )
			return null;

		final ShearGeometry geometry = ShearGeometry.of( setup );

		if ( geometry != null )
			return of( geometry );

		return setup.hasSize() ? of( setup.getSize() ) : null;
	}

	/**
	 * The extent of a view setup whose image size the caller has at hand, e.g. because it was loaded
	 * ({@link ViewSetupUtils#getSizeOrLoad}) for a view setup that has no size in the XML.
	 *
	 * @param setup - a view setup
	 * @param size - the image size of the view; it is ignored for a sheared view setup, whose extent is its raw stack
	 * @return its extent, null if the view setup is not sheared and neither {@code size} nor the view setup give a size
	 */
	public static ViewExtent of( final BasicViewSetup setup, final Dimensions size )
	{
		final ShearGeometry geometry = ShearGeometry.of( setup );

		if ( geometry != null )
			return of( geometry );

		return size != null ? of( size ) : of( setup );
	}

	/**
	 * @param size - the image size of an ordinary view
	 * @return the image box {@code [0, size - 1]} and the identity
	 */
	public static ViewExtent of( final Dimensions size )
	{
		return new ViewExtent( new FinalInterval( size ), null );
	}

	/**
	 * @param geometry - the geometry of a sheared view
	 * @return the whole raw stack and the mapping of raw pixels to canvas pixels of level 0
	 */
	public static ViewExtent of( final ShearGeometry geometry )
	{
		return new ViewExtent( geometry.level0().rawBox(), geometry.level0().rawToCanvas() );
	}

	/**
	 * @param setup - a view setup
	 * @return the size of its extent ({@link #size()}): the raw size of a sheared view setup, the image size of any
	 * 		other; null if the view setup is not sheared and has no size
	 */
	public static Dimensions size( final BasicViewSetup setup )
	{
		final ViewExtent extent = of( setup );

		return extent == null ? null : extent.size();
	}

	/**
	 * @param setup - a view setup
	 * @param registration - its registration (its model is updated)
	 * @return the 8 corners of the extent in world coordinates ({@link #corners(AffineTransform3D)}), null if the view
	 * 		setup has no extent ({@link #of(BasicViewSetup)})
	 */
	public static double[][] corners( final BasicViewSetup setup, final ViewRegistration registration )
	{
		final ViewExtent extent = of( setup );

		if ( extent == null )
			return null;

		registration.updateModel();

		return extent.corners( registration.getModel() );
	}

	/**
	 * @param setup - a view setup
	 * @param registration - its registration (its model is updated)
	 * @return the bounding box of the extent in world coordinates ({@link #boundingBox(AffineTransform3D)}), null if
	 * 		the view setup has no extent ({@link #of(BasicViewSetup)})
	 */
	public static RealInterval boundingBox( final BasicViewSetup setup, final ViewRegistration registration )
	{
		final ViewExtent extent = of( setup );

		if ( extent == null )
			return null;

		registration.updateModel();

		return extent.boundingBox( registration.getModel() );
	}

	/**
	 * @param setup - a view setup
	 * @param viewPosition - a position in the pixel coordinates of the view (canvas pixels of a sheared view)
	 * @return whether the position lies inside the extent of the view ({@link #contains(double[])}), false if the view
	 * 		setup has no extent ({@link #of(BasicViewSetup)})
	 */
	public static boolean contains( final BasicViewSetup setup, final double[] viewPosition )
	{
		final ViewExtent extent = of( setup );

		return extent != null && extent.contains( viewPosition );
	}

	/**
	 * @return the box that holds the data of the view, {@code [0, size - 1]}: the image box of an ordinary view, the
	 * 		raw stack of a sheared one. {@link #boxToView()} maps it into the pixel coordinates of the view.
	 */
	public Interval box() { return box; }

	/** @return the size of {@link #box()}: the image size of an ordinary view, the raw size of a sheared one */
	public Dimensions size() { return box; }

	/**
	 * @return whether the extent is the image box of the view, i.e. {@link #boxToView()} is the identity. That is so
	 * 		for every ordinary view (and for a sheared view whose integer shear is 0).
	 */
	public boolean isImageBox() { return boxToView == null; }

	/**
	 * @return the affine that maps {@link #box()} into the pixel coordinates of the view (a new instance): the
	 * 		identity for an ordinary view, raw pixels to canvas pixels of level 0 for a sheared one
	 */
	public AffineTransform3D boxToView()
	{
		return boxToView == null ? new AffineTransform3D() : boxToView.copy();
	}

	/**
	 * @return the affine that maps the pixel coordinates of the view into the coordinates of {@link #box()} (a new
	 * 		instance), the inverse of {@link #boxToView()}
	 */
	public AffineTransform3D viewToBox()
	{
		final AffineTransform3D t = new AffineTransform3D();

		if ( viewToBox != null )
			t.set( viewToBox );

		return t;
	}

	/**
	 * @param registration - the model of the view (view pixels to world coordinates); it is not changed
	 * @return the affine that maps {@link #box()} to world coordinates, {@code registration * boxToView} (a new
	 * 		instance; for an ordinary view a copy of the registration)
	 */
	public AffineTransform3D boxToWorld( final AffineTransform3D registration )
	{
		final AffineTransform3D t = registration.copy();

		if ( boxToView != null )
			t.concatenate( boxToView );

		return t;
	}

	/**
	 * @param registration - the model of the view (view pixels to world coordinates); it is not changed
	 * @return the affine that maps world coordinates into the coordinates of {@link #box()}, the inverse of
	 * 		{@link #boxToWorld(AffineTransform3D)} (a new instance; for an ordinary view a copy of the inverse of the
	 * 		registration). A world position lies inside the extent if its image lies inside {@link #box()}.
	 */
	public AffineTransform3D worldToBox( final AffineTransform3D registration )
	{
		// inverse() is the linked inverse of the registration, not a copy
		final AffineTransform3D t = registration.inverse().copy();

		if ( viewToBox != null )
			t.preConcatenate( viewToBox() );

		return t;
	}

	/**
	 * The 8 corners of the extent in the pixel coordinates of the view. Corner i has the minimum (bit clear) or the
	 * maximum (bit set) of the box in x (bit 0), y (bit 1) and z (bit 2), so the corners 1, 2 and 4 are the ends of the
	 * edges that leave corner 0 along x, y and z: the order of {@code ParallelepipedOverlap}.
	 *
	 * @return the 8 corners in view pixels
	 */
	public double[][] corners()
	{
		final double[][] corners = new double[ 8 ][ 3 ];

		for ( int i = 0; i < 8; ++i )
		{
			for ( int d = 0; d < 3; ++d )
				corners[ i ][ d ] = ( i & ( 1 << d ) ) == 0 ? box.min( d ) : box.max( d );

			if ( boxToView != null )
				boxToView.apply( corners[ i ], corners[ i ] );
		}

		return corners;
	}

	/**
	 * The 8 corners of the extent in world coordinates, in the order of {@link #corners()}. The extent is the
	 * parallelepiped they span.
	 *
	 * @param registration - the model of the view (view pixels to world coordinates)
	 * @return the 8 corners in world coordinates
	 */
	public double[][] corners( final AffineTransform3D registration )
	{
		final double[][] corners = corners();

		for ( int i = 0; i < 8; ++i )
			registration.apply( corners[ i ], corners[ i ] );

		return corners;
	}

	/**
	 * The bounding box of the extent in world coordinates: the smallest box along the world axes that contains the
	 * extent.
	 *
	 * @param registration - the model of the view (view pixels to world coordinates)
	 * @return the bounding box in world coordinates
	 */
	public RealInterval boundingBox( final AffineTransform3D registration )
	{
		return ( boxToView == null ? registration : boxToWorld( registration ) ).estimateBounds( box );
	}

	/**
	 * @param viewPosition - a position in the pixel coordinates of the view (canvas pixels of a sheared view)
	 * @return whether the position lies inside the extent (the borders belong to it)
	 */
	public boolean contains( final double[] viewPosition )
	{
		return contains( viewPosition[ 0 ], viewPosition[ 1 ], viewPosition[ 2 ] );
	}

	/**
	 * @param viewPosition - a position in the pixel coordinates of the view (canvas pixels of a sheared view)
	 * @return whether the position lies inside the extent (the borders belong to it)
	 */
	public boolean contains( final RealLocalizable viewPosition )
	{
		return contains( viewPosition.getDoublePosition( 0 ), viewPosition.getDoublePosition( 1 ), viewPosition.getDoublePosition( 2 ) );
	}

	/**
	 * Whether a position in the pixel coordinates of the view lies inside the extent: inside the image box of an
	 * ordinary view, inside the footprint of a sheared one (a position in the padding of the canvas is outside). The
	 * borders belong to the extent.
	 *
	 * @param x - the position in view pixels
	 * @param y - the position in view pixels
	 * @param z - the position in view pixels
	 * @return whether the position lies inside the extent
	 */
	public boolean contains( final double x, final double y, final double z )
	{
		final double bx, by, bz;

		if ( viewToBox == null )
		{
			bx = x;
			by = y;
			bz = z;
		}
		else
		{
			bx = viewToBox[ 0 ] * x + viewToBox[ 1 ] * y + viewToBox[ 2 ] * z + viewToBox[ 3 ];
			by = viewToBox[ 4 ] * x + viewToBox[ 5 ] * y + viewToBox[ 6 ] * z + viewToBox[ 7 ];
			bz = viewToBox[ 8 ] * x + viewToBox[ 9 ] * y + viewToBox[ 10 ] * z + viewToBox[ 11 ];
		}

		return bx >= box.min( 0 ) && bx <= box.max( 0 ) && by >= box.min( 1 ) && by <= box.max( 1 ) && bz >= box.min( 2 ) && bz <= box.max( 2 );
	}

	@Override
	public String toString()
	{
		return "extent " + box.dimension( 0 ) + "x" + box.dimension( 1 ) + "x" + box.dimension( 2 ) + ( boxToView == null ? " (image box)" : ", box to view pixels " + boxToView );
	}
}
