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

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Util;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.fusion.intensity.Coefficients;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrection;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

/**
 * Where a view has data that may be used: what the per-view interface of the block-based fusion ({@link BlkViews})
 * takes the validity of a view from, so that its callers treat every view correctly without knowing what kind of
 * view it is. A region is a box and the affine transformation of the coordinates of the box to the target
 * coordinates; the {@link BlkViews#mask(ViewRegion, float[]) mask}, the
 * {@link BlkViews#blending(ViewRegion, float[], float[]) blending weight} and the
 * {@link BlkViews#image(RandomAccessibleInterval, AffineTransform3D, int, float, float, ViewRegion) image that tells
 * where it has data} of a view are evaluated on that box instead of the interval of its image:
 * <ul>
 * <li><b>an ordinary view</b>, and any image that is not a view of a dataset ({@link #ofImage}): the interval of the
 * image and the transformation of the image. Nothing differs from the methods of {@link BlkViews} that take an
 * interval, the results are identical;</li>
 * <li><b>a sheared (stage-scanned) view</b> ({@link ShearedViews}): its image is the canvas of the pyramid level it
 * was opened at, the raw stack of that level with every plane shifted by a whole number of pixels and padded with
 * zeros. The box is the valid raw box of the level (the raw box without a border of the integer shear on each
 * sheared axis, in raw pixels of the level, {@link ShearGeometry.Level#validRawBox()}) and the transformation is raw
 * level pixel &rarr; canvas pixel &rarr; target ({@link ShearedViews#rawToTarget}): what the affine fusion
 * ({@link BlkAffineFusion}) evaluates masks and weights of a sheared view with. The padding is never inside, never
 * has a weight, and no pixel is inside whose interpolation would read padding.</li>
 * </ul>
 * The image itself is always interpolated from the image as it was opened, with the transformation of the image; the
 * region only tells where the result may be used.
 * <p>
 * <b>Units.</b> The box is in pixels of the opened pyramid level (a raw pixel of a level of a sheared view has the
 * size of a canvas pixel of that level), so borders and ranges of masks and blending weights keep their meaning:
 * pixels of the opened image. The target coordinates are those of the transformation the region was made with, e.g.
 * the pixels of a (downsampled) bounding box.
 * <p>
 * <b>Masks.</b> A region can be restricted further by a mask in the target coordinates ({@link #restrictedTo}): a
 * target pixel then is inside only where the mask is not 0 as well, and has a blending weight only there.
 * {@link #of(AbstractSpimData, ViewId, double[], Interval, AffineTransform3D)} is the one place where the mask of a
 * view of a dataset is to be joined.
 * <p>
 * Instances are immutable.
 */
public class ViewRegion
{
	/** the box that holds the usable data, null if there is none */
	private final FinalInterval box;

	/** from the coordinates of the box to the target coordinates */
	private final AffineTransform3D transform;

	/** the level of a sheared view the image is the canvas of, null if the box is the interval of the image */
	private final ShearGeometry.Level shearLevel;

	/** a further restriction in target coordinates (inside where it is not 0), or null */
	private final BlockSupplier< UnsignedByteType > mask;

	private ViewRegion(
			final Interval box,
			final AffineTransform3D transform,
			final ShearGeometry.Level shearLevel,
			final BlockSupplier< UnsignedByteType > mask )
	{
		this.box = box == null ? null : new FinalInterval( box );
		this.transform = transform.copy();
		this.shearLevel = shearLevel;
		this.mask = mask;
	}

	/**
	 * The region of an image that has data everywhere (an ordinary view, a computed image): the interval of the
	 * image and its transformation. {@link BlkViews} with this region is {@link BlkViews} with the interval.
	 *
	 * @param image - the interval of the image (its min does not have to be 0)
	 * @param imageToTarget - from the pixel coordinates of the image to the target coordinates (copied)
	 * @return the region of the image
	 */
	public static ViewRegion ofImage( final Interval image, final AffineTransform3D imageToTarget )
	{
		return new ViewRegion( image, imageToTarget, null, null );
	}

	/**
	 * The region of a view of a dataset in an image of it: where the view has data that may be used. This is the
	 * entry point for views of a dataset, and <b>the one place where the mask of a view is to be joined</b> (masks
	 * belong to the dataset): the mask of the view, brought to the target coordinates as a block supplier that is 0
	 * where the view is invalid, is added with {@link #restrictedTo}; everything that asks {@link BlkViews} with the
	 * region then follows it.
	 *
	 * @param data - the dataset
	 * @param viewId - the view
	 * @param factors - the downsampling factors (fx, fy, fz) of the pyramid level the image was opened at, as
	 * 		{@code DownsampleTools.openDownsampled} reports them; (1, 1, 1) for the image at full resolution
	 * @param image - the interval of the opened image, or of an image that was computed on its pixel grid (its min
	 * 		does not have to be 0)
	 * @param imageToTarget - from the pixel coordinates of the opened image to the target coordinates, what the
	 * 		image itself is transformed with (copied)
	 * @return the region of the view: of its image ({@link #isImage()}) for an ordinary view, the valid raw box of the
	 * 		opened level for a sheared view; {@link #isEmpty()} for a sheared view that has no valid region at that
	 * 		level (it is not wider than twice its integer shear), which is logged once
	 * @throws IllegalArgumentException if the view is sheared and the image cannot be the canvas of a level with
	 * 		these factors
	 */
	public static ViewRegion of(
			final AbstractSpimData< ? > data,
			final ViewId viewId,
			final double[] factors,
			final Interval image,
			final AffineTransform3D imageToTarget )
	{
		final BasicViewDescription< ? > vd = data.getSequenceDescription().getViewDescriptions().get( viewId );

		if ( vd == null )
			throw new IllegalArgumentException( "The view " + Group.pvid( viewId ) + " is not part of the dataset." );

		final ShearGeometry.Level level = ShearedViews.level( vd.getViewSetup(), factors, image );

		// an ordinary view: its image
		if ( level == null )
			return ofImage( image, imageToTarget );

		// a sheared view: the valid raw box of the opened level, so that the padding of its image is never used
		if ( !ShearedViews.hasValidRegion( level ) )
		{
			ShearedViews.warnOnce( "WARNING: the sheared view " + Group.pvid( viewId ) + " is not used, it has no valid region at the downsampling "
					+ Util.printCoordinates( factors ) + " (" + level + "): it is not wider than twice its integer shear." );

			return new ViewRegion( null, imageToTarget, level, null );
		}

		return new ViewRegion( level.validRawBox(), ShearedViews.rawToTarget( level, image, imageToTarget ), level, null );
	}

	/**
	 * This region restricted by a mask: a target pixel is inside only where it is inside this region and the mask is
	 * not 0, and has a blending weight only there (the weight is cut off at the edge of the mask, it does not ramp
	 * towards it). The interpolation of the image is not looked at here: the mask has to be 0 already where a pixel
	 * that the interpolation reads is invalid.
	 *
	 * @param mask - 0 where the view is invalid and any other value (1 or 255) where it is valid, in the target
	 * 		coordinates of this region, defined everywhere
	 * @return the restricted region (if this region is restricted already, by both masks)
	 */
	public ViewRegion restrictedTo( final BlockSupplier< UnsignedByteType > mask )
	{
		if ( mask == null )
			throw new IllegalArgumentException( "No mask to restrict the region to." );

		return new ViewRegion( box, transform, shearLevel, this.mask == null ? mask : Restricted.of( this.mask, mask ) );
	}

	/**
	 * @return whether the view has no data that may be used: its mask and its weight are 0 everywhere and its image
	 * 		is outside everywhere (a sheared view that is not wider than twice its integer shear at the opened level)
	 */
	public boolean isEmpty()
	{
		return box == null;
	}

	/**
	 * @return whether the box is the interval of the image and the transformation the one of the image (an ordinary
	 * 		view or an image that is not a view): validity is what {@link BlkViews} computes from the interval
	 */
	public boolean isImage()
	{
		return shearLevel == null;
	}

	/**
	 * @return the box that holds the data that may be used, in the coordinates {@link #transform()} starts from
	 * 		(pixels of the opened pyramid level): the interval of the image, or the valid raw box of the level of a
	 * 		sheared view; null if the region {@link #isEmpty()}
	 */
	public Interval box()
	{
		return box;
	}

	/**
	 * @return the transformation from the coordinates of {@link #box()} to the target coordinates (a new instance):
	 * 		the transformation of the image, or raw level pixel &rarr; canvas pixel &rarr; target for a sheared view
	 */
	public AffineTransform3D transform()
	{
		return transform.copy();
	}

	/**
	 * @return the geometry of the pyramid level the image of a sheared view is the canvas of, or null if the view is
	 * 		not sheared. It is what the intensity correction of a sheared view needs, see {@link #correctIntensities}.
	 */
	public ShearGeometry.Level shearLevel()
	{
		return shearLevel;
	}

	/**
	 * @return the mask this region is restricted to ({@link #restrictedTo}), in target coordinates, or null
	 */
	public BlockSupplier< UnsignedByteType > mask()
	{
		return mask;
	}

	/**
	 * The border of a mask or a blending weight as it is applied to this region. A negative border lets a mask or a
	 * weight reach beyond the box (see {@link BlkViews#blending(Interval, float[], float[], AffineTransform3D)});
	 * beyond the valid region of a sheared view lies padding, so on a sheared axis a border is never negative
	 * (as in the affine fusion). For any other region it is the border as given.
	 *
	 * @param border - the border in pixels per dimension (not changed)
	 * @return the border that is applied (a new array)
	 */
	public float[] border( final float[] border )
	{
		final float[] limited = border.clone();

		if ( shearLevel != null )
			ShearedViews.limitBorder( shearLevel, limited );

		return limited;
	}

	/**
	 * The image of the view with its intensity correction applied, see
	 * {@link IntensityCorrection#correct(RandomAccessibleInterval, Coefficients, ShearGeometry.Level)}: the
	 * coefficient field of a sheared view lies over its raw stack, the padding of its image is left unchanged.
	 *
	 * @param image - the image of the view as it was opened (the image this region was made for)
	 * @param coefficients - the intensity correction of the view
	 * @param <T> - the type of the image
	 * @return the corrected image, computed in blocks when it is accessed
	 */
	public < T extends NativeType< T > > RandomAccessibleInterval< FloatType > correctIntensities(
			final RandomAccessibleInterval< T > image,
			final Coefficients coefficients )
	{
		return IntensityCorrection.correct( image, coefficients, shearLevel );
	}

	@Override
	public String toString()
	{
		if ( isEmpty() )
			return "no usable data (" + shearLevel + ")";

		return ( isImage() ? "image " : "valid raw box of a sheared view (" + shearLevel + ") " ) + Util.printInterval( box ) + ( mask == null ? "" : ", restricted by a mask" );
	}
}
