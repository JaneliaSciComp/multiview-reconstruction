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
package net.preibisch.mvrecon.process.fusion.blk;

import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.Interval;
import net.imglib2.realtransform.AffineTransform3D;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;

/**
 * What the fusion has to know about sheared (stage-scanned) views, see {@link ShearGeometry}.
 * <p>
 * The image of a sheared view is its canvas: the raw stack with every plane shifted by a whole number of pixels
 * (the integer shear of the pyramid level, times the plane index) and padded with zeros to a box. The image is
 * interpolated from the canvas like any other image, but <em>where</em> the view has data is not the box of that
 * image: it is the raw box of the opened level, a parallelepiped in the canvas, and the pixels of the view may only
 * be used in its <b>valid region</b>, the raw box without a border of the integer shear on each sheared axis
 * ({@link ShearGeometry.Level#validRawBox()}). Two neighbouring planes of the canvas hold, at the same position,
 * raw pixels a whole integer shear apart, so closer to a slanted face the interpolation would mix the data of one
 * plane with the padding of the other. Masks, blending weights and distances of a sheared view are therefore
 * evaluated on the valid raw box, with the transformation raw level pixel &rarr; canvas pixel &rarr; fused image
 * ({@link #rawToTarget}); which views a block has to ask is decided from the whole raw box, the extent of the view
 * ({@code LazyFusionTools.viewBounds} and {@code viewExtent}).
 * <p>
 * Not available for sheared views yet: the content-based fusion types ({@link #refusal}), whose weights are computed
 * from the padded canvas, and intensity correction coefficients, which the fusion does not apply to sheared views.
 */
public class ShearedViews
{
	/**
	 * What is logged when {@link FusionType#CLOSEST_PIXEL_WINS} is used with sheared views (it is allowed).
	 */
	public static final String closestPixelWinsWarning =
			"WARNING: 'Pixel Closest To Its Tile Center Wins' (CLOSEST_PIXEL_WINS) is used with sheared views. Tiles that continue each other along "
			+ "the scan direction will hand over at their first or last planes over most of the field, not in the middle of their overlap. "
			+ "'Pixel Deepest Inside Its View Wins' (DEEPEST_INSIDE_WINS) is made for sheared tiles.";

	/**
	 * What is logged when a fusion is asked to apply intensity correction coefficients to sheared views.
	 */
	public static final String intensityCoefficientsWarning =
			"WARNING: intensity correction coefficients are not applied to sheared views yet. The sheared views are fused without them.";

	/** the warnings that were logged since the last {@link #resetWarnings()} */
	private static final Set< String > warned = ConcurrentHashMap.newKeySet();

	/**
	 * @param viewIds - the views of a fusion
	 * @param viewDescriptions - the descriptions of (at least) these views
	 * @return whether any of the views is sheared, i.e. its view setup has a {@link Shear}
	 */
	public static boolean anySheared(
			final Collection< ? extends ViewId > viewIds,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions )
	{
		for ( final ViewId viewId : viewIds )
			if ( isSheared( viewId, viewDescriptions ) )
				return true;

		return false;
	}

	/**
	 * @param viewId - a view
	 * @param viewDescriptions - the descriptions of (at least) this view
	 * @return whether the view is sheared, i.e. its view setup has a {@link Shear}
	 */
	public static boolean isSheared(
			final ViewId viewId,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions )
	{
		final BasicViewDescription< ? > vd = viewDescriptions.get( viewId );

		return vd != null && Shear.isSheared( vd.getViewSetup() );
	}

	/**
	 * Whether a fusion type can be used for a fusion that contains sheared views. The content-based types cannot:
	 * their weights are computed from the image the loader serves, the canvas, whose zero padding they would blur
	 * into the data.
	 *
	 * @param fusionType - how the views are combined
	 * @return null if the fusion type can be used with sheared views, otherwise the reason why it cannot
	 */
	public static String refusal( final FusionType fusionType )
	{
		if ( fusionType == FusionType.AVG_CONTENT || fusionType == FusionType.AVG_BLEND_CONTENT )
			return "The content-based fusion (" + fusionType + ") is not available for sheared views yet: its weights are computed from the images as "
					+ "they are loaded, and those of sheared views are padded with zeros. Please choose another fusion type.";

		return null;
	}

	/**
	 * The geometry of the pyramid level of a sheared view that an image was opened at. It follows from the
	 * downsampling factors and the size of the image alone: the integer shear of a level is the rounded shear of
	 * its factors, and the canvas of a raw level of W x H x D pixels is {@code W + |nx| * (D - 1)} wide and
	 * {@code H + |ny| * (D - 1)} high.
	 *
	 * @param setup - the view setup of the view
	 * @param factors - the downsampling factors (fx, fy, fz) the image was opened at, as
	 * 		{@code DownsampleTools.openDownsampled} reports them
	 * @param image - the size of the opened image, the canvas of that level
	 * @return the geometry of the level, or null if the view setup is not sheared
	 * @throws IllegalArgumentException if the image cannot be the canvas of a level with these factors
	 */
	public static ShearGeometry.Level level( final BasicViewSetup setup, final double[] factors, final Dimensions image )
	{
		final ShearGeometry geometry = ShearGeometry.of( setup );

		if ( geometry == null )
			return null;

		// the integer shear of a level does not depend on its size
		final long[] n = geometry.level( factors, new long[] { 1, 1, 1 } ).integerShear();

		final long planes = image.dimension( 2 );
		final long[] rawLevelSize = new long[] {
				image.dimension( 0 ) - Math.abs( n[ 0 ] ) * ( planes - 1 ),
				image.dimension( 1 ) - Math.abs( n[ 1 ] ) * ( planes - 1 ),
				planes };

		final boolean isLevel0 = factors[ 0 ] == 1.0 && factors[ 1 ] == 1.0 && factors[ 2 ] == 1.0;

		if ( rawLevelSize[ 0 ] < 1 || rawLevelSize[ 1 ] < 1 || ( isLevel0 && !Arrays.equals( rawLevelSize, geometry.rawSize() ) ) )
			throw new IllegalArgumentException(
					"The image of the sheared view setup " + setup.getId() + " (" + geometry + "), opened at the downsampling " + Arrays.toString( factors ) + ", has the size "
					+ Arrays.toString( image.dimensionsAsLongArray() ) + ". That is not the canvas of that level"
					+ ( isLevel0 ? " " + Arrays.toString( geometry.level0().canvasSize() ) : "" ) + ": is the image loader the one that serves sheared views (ShearViewerImgLoader)?" );

		return geometry.level( factors, rawLevelSize );
	}

	/**
	 * Whether the valid region of a level has a volume. It has none if the raw level is not at least two pixels
	 * wider than twice its integer shear on a sheared axis; such a view cannot be interpolated anywhere without
	 * reading padding.
	 *
	 * @param level - the level of a sheared view
	 * @return whether pixels of the level can be used
	 */
	public static boolean hasValidRegion( final ShearGeometry.Level level )
	{
		final Interval valid = level.validRawBox();

		for ( int d = 0; d < 2; ++d )
			if ( valid.dimension( d ) < ( level.integerShear( d ) == 0 ? 1 : 2 ) )
				return false;

		return valid.dimension( 2 ) >= 1;
	}

	/**
	 * The transformation from the raw pixels of a level of a sheared view to the target coordinates: raw level pixel
	 * &rarr; canvas pixel (the integer shear, {@link ShearGeometry.Level#rawToCanvas()}) &rarr; target. Together with
	 * {@link ShearGeometry.Level#validRawBox()} it is what the mask, the blending weight and the distance of a sheared
	 * view are evaluated with, and together with {@link ShearGeometry.Level#rawBox()} it is the extent of the view.
	 *
	 * @param level - the level the image of the view was opened at, see {@link #level}
	 * @param image - the interval of the opened image, the canvas of that level (its min does not have to be 0)
	 * @param imageToTarget - from the pixel coordinates of the opened image to the target coordinates, what the image
	 * 		itself is transformed with (not changed)
	 * @return the transformation from raw level pixels to target coordinates (a new instance)
	 */
	public static AffineTransform3D rawToTarget( final ShearGeometry.Level level, final Interval image, final AffineTransform3D imageToTarget )
	{
		final AffineTransform3D t = level.rawToCanvas();
		t.translate( image.minAsDoubleArray() );
		t.preConcatenate( imageToTarget );

		return t;
	}

	/**
	 * The border of the masks and weights of a sheared view: as given, but never negative on a sheared axis. A
	 * negative border lets a view reach beyond its image (its border pixels are repeated there); beyond the valid
	 * region of a sheared view lies padding.
	 *
	 * @param level - the level the image of the view was opened at
	 * @param border - the border in pixels per dimension (changed)
	 */
	static void limitBorder( final ShearGeometry.Level level, final float[] border )
	{
		for ( int d = 0; d < 2; ++d )
			if ( level.integerShear( d ) != 0 && !( border[ d ] >= 0 ) )
				border[ d ] = 0;
	}

	/**
	 * Logs a message once: again only after {@link #resetWarnings()}. The fusion is set up once per fused image (and
	 * by BigStitcher-Spark once per block), its warnings about sheared views are of interest once per run.
	 *
	 * @param message - what to log
	 * @return whether it was logged now
	 */
	public static boolean warnOnce( final String message )
	{
		if ( !warned.add( message ) )
			return false;

		IOFunctions.println( message );

		return true;
	}

	/**
	 * Forgets which warnings were logged ({@link #warnOnce(String)}), to be called when a new fusion run starts.
	 */
	public static void resetWarnings()
	{
		warned.clear();
	}
}
