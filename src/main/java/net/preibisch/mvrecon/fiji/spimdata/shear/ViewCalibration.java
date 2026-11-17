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
package net.preibisch.mvrecon.fiji.spimdata.shear;

import java.util.Arrays;

import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.registration.ViewTransform;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.realtransform.AffineGet;
import net.imglib2.realtransform.AffineTransform3D;

/**
 * The "calibration" of a view: the oldest entry of its transform list (the last one of
 * {@code ViewRegistration.getTransformList()}, the first that is applied), which maps the pixels of the view's image to
 * calibrated coordinates. Every place that creates or resets a calibration builds it here, so that an ordinary and a
 * sheared view are treated alike.
 *
 * <ul>
 * <li><b>Ordinary view:</b> the scaling to isotropic units, {@code voxel size / minResolution} per axis, where
 * {@code minResolution} is the smallest voxel size of the dataset (in the unit of the voxel sizes).</li>
 * <li><b>Sheared view</b> (a view setup with a {@link Shear}): the same scaling times the leftover shear of level 0
 * (nominal shear minus the whole pixels the image loader shifts each plane by, at most half a pixel per plane), with
 * the canvas offset of a negative shear taken out again in the translation column
 * ({@link ShearGeometry#calibration(double, double, double)}). It maps pixels of the level-0 canvas, which is the
 * image of a sheared view, to calibrated true (deskewed) coordinates; raw pixel (0, 0, 0) stays at (0, 0, 0). The
 * diagonal is still the scaling.</li>
 * </ul>
 *
 * Whatever removes or replaces the calibration of a sheared view removes or replaces the leftover with it; such
 * actions warn ({@link #leftoverWarning(BasicViewSetup, ViewId, String)}).
 */
public class ViewCalibration
{
	/** the name of the calibration entry in the transform list of a view */
	public static final String NAME = "calibration";

	/**
	 * The matrix of the "calibration" entry of a view for given scalings, see the class description.
	 *
	 * @param geometry - the shear of the view ({@link ShearGeometry#of(BasicViewSetup)}), or null for a view that is not
	 * 		sheared
	 * @param calX - the scaling of x: the voxel size of x divided by the smallest voxel size of the dataset
	 * @param calY - the scaling of y
	 * @param calZ - the scaling of z (for a sheared view the voxel size of z is the plane spacing along the optical axis)
	 * @return the matrix (a new instance): the plain scaling for an ordinary view, the scaling times the leftover shear
	 * 		(with the canvas offset) for a sheared one
	 */
	public static AffineTransform3D matrix( final ShearGeometry geometry, final double calX, final double calY, final double calZ )
	{
		if ( geometry != null )
			return geometry.calibration( calX, calY, calZ );

		final AffineTransform3D m = new AffineTransform3D();
		m.set( calX, 0.0f, 0.0f, 0.0f,
				0.0f, calY, 0.0f, 0.0f,
				0.0f, 0.0f, calZ, 0.0f );

		return m;
	}

	/**
	 * The matrix of the "calibration" entry of a view for given scalings, see the class description.
	 *
	 * @param setup - the view setup of the view; its shear, if it has one, is read from it
	 * @param calX - the scaling of x: the voxel size of x divided by the smallest voxel size of the dataset
	 * @param calY - the scaling of y
	 * @param calZ - the scaling of z
	 * @return the matrix (a new instance)
	 */
	public static AffineTransform3D matrix( final BasicViewSetup setup, final double calX, final double calY, final double calZ )
	{
		return matrix( ShearGeometry.of( setup ), calX, calY, calZ );
	}

	/**
	 * The matrix of the "calibration" entry of a view, see the class description.
	 *
	 * @param setup - the view setup of the view; its shear, if it has one, is read from it
	 * @param voxelSize - the voxel size of the view (for a sheared view z is the plane spacing along the optical axis)
	 * @param minResolution - the smallest voxel size of the dataset, in the unit of the voxel size (a distance of 1 in
	 * 		calibrated coordinates is that long)
	 * @return the matrix (a new instance)
	 */
	public static AffineTransform3D matrix( final BasicViewSetup setup, final VoxelDimensions voxelSize, final double minResolution )
	{
		return matrix(
				ShearGeometry.of( setup ),
				voxelSize.dimension( 0 ) / minResolution,
				voxelSize.dimension( 1 ) / minResolution,
				voxelSize.dimension( 2 ) / minResolution );
	}

	/**
	 * The "calibration" entry of a view, see the class description.
	 *
	 * @param setup - the view setup of the view; its shear, if it has one, is read from it
	 * @param voxelSize - the voxel size of the view
	 * @param minResolution - the smallest voxel size of the dataset, in the unit of the voxel size
	 * @return the transform named {@value #NAME}, to be the oldest entry of the view's transform list
	 */
	public static ViewTransform transform( final BasicViewSetup setup, final VoxelDimensions voxelSize, final double minResolution )
	{
		return new ViewTransformAffine( NAME, matrix( setup, voxelSize, minResolution ) );
	}

	/**
	 * The "calibration" entry of a view for given scalings, see the class description.
	 *
	 * @param geometry - the shear of the view, or null for a view that is not sheared
	 * @param calX - the scaling of x
	 * @param calY - the scaling of y
	 * @param calZ - the scaling of z
	 * @return the transform named {@value #NAME}, to be the oldest entry of the view's transform list
	 */
	public static ViewTransform transform( final ShearGeometry geometry, final double calX, final double calY, final double calZ )
	{
		return new ViewTransformAffine( NAME, matrix( geometry, calX, calY, calZ ) );
	}

	/**
	 * @param m - a transform
	 * @return whether it is a plain scaling, i.e. what the calibration of an ordinary view is: nothing but the diagonal
	 * 		is set (compared exactly)
	 */
	public static boolean isScaling( final AffineGet m )
	{
		for ( int r = 0; r < 3; ++r )
			for ( int c = 0; c < 4; ++c )
				if ( r != c && m.get( r, c ) != 0.0 )
					return false;

		return true;
	}

	/**
	 * @param m - a transform
	 * @return whether it is a plain translation (the identity included): its linear part is the identity (compared
	 * 		exactly)
	 */
	public static boolean isTranslation( final AffineGet m )
	{
		for ( int r = 0; r < 3; ++r )
			for ( int c = 0; c < 3; ++c )
				if ( m.get( r, c ) != ( r == c ? 1.0 : 0.0 ) )
					return false;

		return true;
	}

	/**
	 * Whether the calibration of one view setup fits the other as far as the shear is concerned: neither is sheared, or
	 * both have the same leftover shear and the same canvas offset (which is the case for equal nominal shears and
	 * equally many planes). If not, a calibration copied from one to the other carries the wrong leftover.
	 *
	 * @param a - a view setup
	 * @param b - another view setup
	 * @return whether both are unsheared or sheared alike
	 */
	public static boolean sameShear( final BasicViewSetup a, final BasicViewSetup b )
	{
		final ShearGeometry ga = ShearGeometry.of( a );
		final ShearGeometry gb = ShearGeometry.of( b );

		if ( ga == null || gb == null )
			return ga == gb;

		return Arrays.equals( ga.canvasToTrue().getRowPackedCopy(), gb.canvasToTrue().getRowPackedCopy() );
	}

	/**
	 * The warning for an action that removes or replaces the calibration of a view, and with it the leftover shear of a
	 * sheared view ("identity transform", "remove the oldest transformation", "duplicate transformations" from a view
	 * with another shear). The action is not blocked; "reset to calibration" restores the entry.
	 *
	 * @param setup - the view setup of the view
	 * @param viewId - the view (for the message), may be null
	 * @param action - what is done, e.g. "'Identity transform'"
	 * @return the warning, or null if the view setup is not sheared
	 */
	public static String leftoverWarning( final BasicViewSetup setup, final ViewId viewId, final String action )
	{
		final ShearGeometry g = ShearGeometry.of( setup );

		if ( g == null )
			return null;

		final double[] leftover = g.leftover();
		final long[] offset = g.level0().canvasOffset();

		return "WARNING: " + action + " removes or replaces the calibration of the sheared (stage-scanned) view setup " + setup.getId() +
				( viewId == null ? "" : " (timepoint " + viewId.getTimePointId() + ")" ) +
				", and with it the leftover shear of (" + Math.round( leftover[ 0 ] * 10000.0 ) / 10000.0 + ", " + Math.round( leftover[ 1 ] * 10000.0 ) / 10000.0 + ") px per plane" +
				( offset[ 0 ] != 0 || offset[ 1 ] != 0 ? " and the canvas offset of (" + offset[ 0 ] + ", " + offset[ 1 ] + ") px" : "" ) +
				". The view is displayed and fused with the wrong geometry until its calibration is reset" +
				" ('Apply Transformation' on top of 'Calibration (removes any existing transforms)').";
	}

	/**
	 * The warning of {@link #leftoverWarning(BasicViewSetup, ViewId, String)} for several views, as one message.
	 *
	 * @param numViews - the number of sheared views the action was applied to
	 * @param example - the view setup of one of them
	 * @param action - what was done, e.g. "Removing the first/oldest transformation"
	 * @return the warning, or null for no views
	 */
	public static String leftoverWarning( final int numViews, final BasicViewSetup example, final String action )
	{
		if ( numViews <= 0 )
			return null;

		return "WARNING: " + action + " removed or replaced the calibration of " + numViews + " sheared (stage-scanned) view(s)" +
				( example == null ? "" : " (e.g. view setup " + example.getId() + ")" ) +
				", and with it their leftover shear" +
				". These views are displayed and fused with the wrong geometry until their calibration is reset" +
				" ('Apply Transformation' on top of 'Calibration (removes any existing transforms)').";
	}
}
