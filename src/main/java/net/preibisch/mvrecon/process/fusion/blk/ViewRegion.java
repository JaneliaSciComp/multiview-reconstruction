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
import net.imglib2.algorithm.blocks.transform.Transform.Interpolation;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Util;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.fusion.intensity.Coefficients;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrection;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.ViewMaskRegion;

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
 * <p>
 * <b>The mask of a view</b> (its stored mask and its box set, {@link ViewMasks}) is joined in one place,
 * {@link #of(AbstractSpimData, ViewId, double[], Interval, AffineTransform3D, int)}: the region of a view that has a
 * mask is restricted to it, evaluated as the affine fusion ({@link BlkAffineFusion}) evaluates it, by the same code.
 * The mask is rendered on the pixels of the opened image ({@link ViewMaskRegion}; for a sheared view on its canvas,
 * re-indexed as the image is) and looked up at the source positions of the transformation of the image
 * ({@link TransformedMask}): a target pixel is inside only where every pixel that contributes to its interpolation
 * is valid, with n-linear interpolation the 2 x 2 x 2 pixels around the position, with nearest-neighbour
 * interpolation the one that is sampled. That is why such a region knows the interpolation it was made for
 * ({@link #viewMaskInterpolation()}). The mask of the region, its bounds and the image that tells where it has data
 * follow the mask of the view. A <em>blending weight</em> does not exist for such a region ({@link #hasViewMask()};
 * {@link BlkViews#blending(ViewRegion, float[], float[])} throws): blending towards the edge of a mask is not
 * written yet, and the mask of a view is never applied as a hard step in a blended weight instead (as in the
 * fusion, {@link MaskedViews}). A view without a mask, in any dataset, has exactly the region it has without this.
 * <p>
 * The lookup repeats the arithmetic of the block transformation of stored images, so of those no pixel that is not
 * valid ever contributes. An image that is computed when it is read is sampled per target pixel in double precision
 * instead ({@link BlkViews#image}): where a position falls onto a pixel (n-linear) or onto the middle between two
 * pixels (nearest neighbour) within the precision of float, the two can decide differently, and the pixel next to
 * the edge of the mask can then enter (for n-linear interpolation with a weight within that precision).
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

	/**
	 * the interpolation the mask of the view was joined for (1 = n-linear, 0 = nearest neighbour), -1 if the mask of
	 * a view is not part of {@link #mask}
	 */
	private final int viewMaskInterpolation;

	private ViewRegion(
			final Interval box,
			final AffineTransform3D transform,
			final ShearGeometry.Level shearLevel,
			final BlockSupplier< UnsignedByteType > mask )
	{
		this( box, transform, shearLevel, mask, -1 );
	}

	private ViewRegion(
			final Interval box,
			final AffineTransform3D transform,
			final ShearGeometry.Level shearLevel,
			final BlockSupplier< UnsignedByteType > mask,
			final int viewMaskInterpolation )
	{
		this.box = box == null ? null : new FinalInterval( box );
		this.transform = transform.copy();
		this.shearLevel = shearLevel;
		this.mask = mask;
		this.viewMaskInterpolation = viewMaskInterpolation;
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
	 * The region of a view of a dataset in an image of it that is transformed with n-linear interpolation:
	 * {@link #of(AbstractSpimData, ViewId, double[], Interval, AffineTransform3D, int)} with the interpolation 1.
	 * Without a mask of the view the interpolation makes no difference. With one this is the conservative choice:
	 * the mask for n-linear interpolation also holds for an image that is sampled with nearest-neighbour
	 * interpolation, which then loses up to a pixel at the edge of the mask.
	 *
	 * @param data - the dataset
	 * @param viewId - the view
	 * @param factors - the downsampling factors (fx, fy, fz) of the pyramid level the image was opened at, as
	 * 		{@code DownsampleTools.openDownsampled} reports them; (1, 1, 1) for the image at full resolution
	 * @param image - the interval of the opened image, or of an image that was computed on its pixel grid (its min
	 * 		does not have to be 0)
	 * @param imageToTarget - from the pixel coordinates of the opened image to the target coordinates, what the
	 * 		image itself is transformed with (copied)
	 * @return the region of the view, see the method with the interpolation
	 * @throws IllegalArgumentException if the view is sheared and the image cannot be the canvas of a level with
	 * 		these factors
	 * @throws IllegalStateException if the view has a mask that cannot be used, see the method with the interpolation
	 */
	public static ViewRegion of(
			final AbstractSpimData< ? > data,
			final ViewId viewId,
			final double[] factors,
			final Interval image,
			final AffineTransform3D imageToTarget )
	{
		return of( data, viewId, factors, image, imageToTarget, 1 );
	}

	/**
	 * The region of a view of a dataset in an image of it: where the view has data that may be used. This is the
	 * entry point for views of a dataset, and <b>the one place where the mask of a view is joined</b> (masks belong
	 * to the dataset, {@code SpimData2.getViewMasks()}): the region of a view that has a mask (a stored mask, a box
	 * set, or both) is restricted to it, see the class description; everything that asks {@link BlkViews} with the
	 * region then follows it. The mask is evaluated as in {@link BlkAffineFusion}, by the same code
	 * ({@link ViewMaskRegion}, {@link TransformedMask}). For a view without a mask, in a dataset without masks or
	 * with masks of other views, the region is the one without any of this.
	 *
	 * @param data - the dataset
	 * @param viewId - the view
	 * @param factors - the downsampling factors (fx, fy, fz) of the pyramid level the image was opened at, as
	 * 		{@code DownsampleTools.openDownsampled} reports them; (1, 1, 1) for the image at full resolution
	 * @param image - the interval of the opened image, or of an image that was computed on its pixel grid (its min
	 * 		does not have to be 0)
	 * @param imageToTarget - from the pixel coordinates of the opened image to the target coordinates, what the
	 * 		image itself is transformed with (copied)
	 * @param interpolation - the interpolation the image is transformed with: 1==linear, 0==nearest neighbor (as for
	 * 		{@link BlkAffineFusion}). It decides which pixels of the image have to be valid in the mask of the view
	 * 		for a target pixel to be inside; without a mask it is not used
	 * @return the region of the view: of its image ({@link #isImage()}) for an ordinary view, the valid raw box of the
	 * 		opened level for a sheared view, restricted to the mask of the view if it has one ({@link #hasViewMask()});
	 * 		{@link #isEmpty()} for a sheared view that has no valid region at that level (it is not wider than twice
	 * 		its integer shear), which is logged once
	 * @throws IllegalArgumentException if the view is sheared and the image cannot be the canvas of a level with
	 * 		these factors
	 * @throws IllegalStateException if the view has a mask and the data of its stored mask is gone, the stored mask
	 * 		does not fit the view, or the factors are not whole numbers (the message names the view)
	 */
	public static ViewRegion of(
			final AbstractSpimData< ? > data,
			final ViewId viewId,
			final double[] factors,
			final Interval image,
			final AffineTransform3D imageToTarget,
			final int interpolation )
	{
		final BasicViewDescription< ? > vd = data.getSequenceDescription().getViewDescriptions().get( viewId );

		if ( vd == null )
			throw new IllegalArgumentException( "The view " + Group.pvid( viewId ) + " is not part of the dataset." );

		final ShearGeometry.Level level = ShearedViews.level( vd.getViewSetup(), factors, image );

		final ViewRegion region;

		// an ordinary view: its image
		if ( level == null )
		{
			region = ofImage( image, imageToTarget );
		}
		else
		{
			// a sheared view: the valid raw box of the opened level, so that the padding of its image is never used
			if ( !ShearedViews.hasValidRegion( level ) )
			{
				ShearedViews.warnOnce( "WARNING: the sheared view " + Group.pvid( viewId ) + " is not used, it has no valid region at the downsampling "
						+ Util.printCoordinates( factors ) + " (" + level + "): it is not wider than twice its integer shear." );

				return new ViewRegion( null, imageToTarget, level, null );
			}

			region = new ViewRegion( level.validRawBox(), ShearedViews.rawToTarget( level, image, imageToTarget ), level, null );
		}

		// The mask of the view (stored mask AND box set), if it has one, as the affine fusion joins it: it lives on
		// the pixels of the opened image (for a sheared view the canvas of the level, onto which the mask of the raw
		// stack is re-indexed as the image is), is 1 where every source pixel of the interpolation of a target pixel
		// is valid, and is transformed like the image; where the view has data at all is the box above.
		final ViewMasks masks = ( data instanceof SpimData2 ) ? ( ( SpimData2 ) data ).getViewMasks() : null;
		final BinaryMask pixelMask = masks == null ? null
				: ViewMaskRegion.of( masks, viewId, vd.getViewSetup(), factors, image.dimensionsAsLongArray(), null, image );

		if ( pixelMask == null )
			return region;

		final boolean linear = ( interpolation == 1 );

		return new ViewRegion(
				region.box, region.transform, region.shearLevel,
				TransformedMask.create( pixelMask, imageToTarget, linear ? Interpolation.NLINEAR : Interpolation.NEARESTNEIGHBOR ),
				linear ? 1 : 0 );
	}

	/**
	 * This region restricted by a mask: a target pixel is inside only where it is inside this region and the mask is
	 * not 0, and has a blending weight only there (the weight is cut off at the edge of the mask, it does not ramp
	 * towards it). The interpolation of the image is not looked at here: the mask has to be 0 already where a pixel
	 * that the interpolation reads is invalid.
	 * <p>
	 * This is for a restriction that the caller defines and answers for. The mask of a view of a dataset is joined
	 * by {@link #of(AbstractSpimData, ViewId, double[], Interval, AffineTransform3D, int)}; a region that carries one
	 * ({@link #hasViewMask()}) has no blending weight, with or without a further restriction.
	 *
	 * @param mask - 0 where the view is invalid and any other value (1 or 255) where it is valid, in the target
	 * 		coordinates of this region, defined everywhere
	 * @return the restricted region (if this region is restricted already, by both masks)
	 */
	public ViewRegion restrictedTo( final BlockSupplier< UnsignedByteType > mask )
	{
		if ( mask == null )
			throw new IllegalArgumentException( "No mask to restrict the region to." );

		return new ViewRegion( box, transform, shearLevel, this.mask == null ? mask : Restricted.of( this.mask, mask ), viewMaskInterpolation );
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
	 * @return the mask this region is restricted to, in target coordinates, or null: the mask of the view
	 * 		({@link #hasViewMask()}), the masks of {@link #restrictedTo}, or all of them
	 */
	public BlockSupplier< UnsignedByteType > mask()
	{
		return mask;
	}

	/**
	 * @return whether the view has a mask (a stored mask, a box set, or both) that this region is restricted to, see
	 * 		{@link #of(AbstractSpimData, ViewId, double[], Interval, AffineTransform3D, int)}. Such a region has a
	 * 		mask, bounds and an image that tells where it has data, but no blending weight
	 * 		({@link BlkViews#blending(ViewRegion, float[], float[])} throws)
	 */
	public boolean hasViewMask()
	{
		return viewMaskInterpolation >= 0;
	}

	/**
	 * @return the interpolation the mask of the view was joined for: 1 (n-linear: a target pixel is inside where the
	 * 		2 x 2 x 2 pixels around its position in the image are valid) or 0 (nearest neighbour: where the pixel
	 * 		that is sampled is valid); -1 if the region is not restricted to a mask of the view
	 */
	public int viewMaskInterpolation()
	{
		return viewMaskInterpolation;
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

		return ( isImage() ? "image " : "valid raw box of a sheared view (" + shearLevel + ") " ) + Util.printInterval( box )
				+ ( mask == null ? "" : hasViewMask() ? ", restricted by the mask of the view" : ", restricted by a mask" );
	}
}
