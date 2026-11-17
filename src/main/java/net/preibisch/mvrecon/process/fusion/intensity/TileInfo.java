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
package net.preibisch.mvrecon.process.fusion.intensity;

import java.util.Arrays;

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.generic.sequence.BasicSetupImgLoader;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.MultiResolutionSetupImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.util.Cast;
import net.preibisch.mvrecon.fiji.spimdata.ViewExtent;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.validregion.ValidRegion;

/**
 * Holds sizes and transformations related to one view (a {@code ViewId} from a
 * {@code AbstractSpimData}) that is split into coefficient-regions.
 * <p>
 * The coefficient regions lie over the <em>grid box</em> of the view, the box that holds its data: the image itself,
 * or, for a sheared (stage-scanned) view, its raw stack ({@link ViewExtent}). The image of a sheared view is the
 * canvas, the raw stack with every plane shifted by a whole number of pixels and padded with zeros; so such a view
 * has two transforms: {@link #model} (canvas to world) places the pixels that are sampled, {@link #gridModel} (raw
 * stack to world, the integer shear in front of the model) places the coefficient regions. For every other view the
 * two are the same, and so are {@link #dimensions} and {@link #gridDimensions}.
 * <p>
 * Used by {@link IntensityMatcher}.
 */
class TileInfo {

	final int[] numCoeffs;

	/**
	 * Image dimensions (at full resolution); for a sheared view those of the canvas
	 */
	final Dimensions dimensions;

	/**
	 * Image-to-world transform (at full resolution); it places the pixels that are sampled
	 */
	final AffineTransform3D model;

	/**
	 * Where the view has data: its image box, or the raw stack of a sheared view, with the transform into image
	 * coordinates
	 */
	final ViewExtent extent;

	/**
	 * Dimensions of the box the coefficient regions lie over (at full resolution): {@link #dimensions}, for a
	 * sheared view the dimensions of its raw stack
	 */
	final Dimensions gridDimensions;

	/**
	 * Grid-box-to-world transform (at full resolution): {@link #model}, for a sheared view
	 * {@code model * (raw stack to canvas)}. It places the coefficient regions and the footprint of the view.
	 */
	final AffineTransform3D gridModel;

	/**
	 * coefficient coordinate to coefficient region center in grid box coordinates (image coordinates; raw stack
	 * coordinates of a sheared view)
	 */
	final AffineTransform3D coeffCenterTransform;

	/**
	 * coefficient coordinate to min bound of coefficient region in grid box coordinates
	 */
	final AffineTransform3D coeffBoundsTransform;

	/**
	 * coefficient coordinate to min bound of coefficient region in world coordinates
	 * (i.e., {@code gridModel * coeffBoundsTransform})
	 */
	final AffineTransform3D coeffBoundsToWorldTransform;

	/**
	 * [0,1] to grid box in world coordinates
	 * (i.e., map 0 to 0, 1 to gridDimensions[d], then map to world coordinates
	 */
	final AffineTransform3D unitBoundsToWorldTransform;

	/**
	 * Whether {@link #gridModel} maps the axes of the grid box onto the axes of the world (scalings, flips,
	 * permutations of the axes, and a translation): the coefficient regions and the footprint of the view are then
	 * boxes along the world axes, and their bounding boxes are exact.
	 */
	final boolean axisAligned;

	private final MultiResolutionSetupImgLoader<?> setupImgLoader;
	private final int timepointId;
	private final BasicViewDescription<?> viewDescription;

	/**
	 * the masks of the dataset (a view that has a mask is valid only inside it), or null for a dataset without masks
	 */
	private final ViewMasks masks;

	/**
	 * Create a TileInfo for the given ViewId
	 *
	 * @param coefficientsSize
	 * 		dimensions of the coefficients field
	 * @param spimData
	 * 		spimdata that provides images and registration, and, if it is a {@code SpimData2}, the masks of the views
	 * @param view
	 * 		ViewId that the new TileInfo represents
	 */
	TileInfo(final int[] coefficientsSize, final AbstractSpimData<?> spimData, final ViewId view) {
		this.numCoeffs = coefficientsSize;
		this.masks = ValidPixels.masksOf(spimData);

		final BasicImgLoader imgLoader = spimData.getSequenceDescription().getImgLoader();
		final BasicSetupImgLoader<?> sil = imgLoader.getSetupImgLoader(view.getViewSetupId());
		if (!(sil instanceof MultiResolutionSetupImgLoader)) {
			throw new IllegalArgumentException();
		}
		setupImgLoader = Cast.unchecked(sil);
		timepointId = view.getTimePointId();
		viewDescription = spimData.getSequenceDescription().getViewDescriptions().get(view);
		this.dimensions = setupImgLoader.getImageSize(timepointId);
		this.model = spimData.getViewRegistrations().getViewRegistration(view).getModel();

		// a sheared view: the coefficient regions lie over its raw stack, which the integer shear places in the image
		final BasicViewSetup setup = spimData.getSequenceDescription().getViewSetups().get(view.getViewSetupId());
		final ShearGeometry shear = ShearGeometry.of(setup);
		if (shear == null) {
			extent = ViewExtent.of(dimensions);
			gridDimensions = dimensions;
			gridModel = model;
		} else {
			if (!Arrays.equals(shear.level0().canvasSize(), dimensions.dimensionsAsLongArray()))
				throw new IllegalStateException("The image of the sheared view (tp=" + view.getTimePointId() + ", setup=" + view.getViewSetupId()
						+ ") has the size " + Arrays.toString(dimensions.dimensionsAsLongArray()) + ", which is not the canvas of its shear ("
						+ shear + "): is the image loader the one that serves sheared views (ShearViewerImgLoader)?");
			extent = ViewExtent.of(shear);
			gridDimensions = extent.size();
			gridModel = extent.boxToWorld(model);
		}

		final double[] scale = new double[numCoeffs.length];
		Arrays.setAll(scale, d -> (double) gridDimensions.dimension(d) / numCoeffs[d]);

		coeffCenterTransform = new AffineTransform3D();
		coeffCenterTransform.set(
				scale[0], 0, 0, scale[0] * 0.5 - 0.5,
				0, scale[1], 0, scale[1] * 0.5 - 0.5,
				0, 0, scale[2], scale[2] * 0.5 - 0.5
		);

		coeffBoundsTransform = new AffineTransform3D();
		coeffBoundsTransform.set(
				scale[0], 0, 0, -0.5,
				0, scale[1], 0, -0.5,
				0, 0, scale[2], -0.5
		);

		coeffBoundsToWorldTransform = new AffineTransform3D();
		coeffBoundsToWorldTransform.set(gridModel);
		coeffBoundsToWorldTransform.concatenate(coeffBoundsTransform);

		final AffineTransform3D unitBoundsTransform = new AffineTransform3D();
		Arrays.setAll(scale, d -> (double) gridDimensions.dimension(d));
		unitBoundsTransform.set(
				scale[0], 0, 0, -0.5,
				0, scale[1], 0, -0.5,
				0, 0, scale[2], -0.5
		);

		unitBoundsToWorldTransform = new AffineTransform3D();
		unitBoundsToWorldTransform.set(gridModel);
		unitBoundsToWorldTransform.concatenate(unitBoundsTransform);

		axisAligned = isAxisAligned(gridModel);
	}

	/**
	 * @return whether every row and every column of the linear part of {@code transform} has exactly one entry that
	 * 		is not 0, i.e. the transform maps a box along the axes to a box along the axes
	 */
	static boolean isAxisAligned(final AffineTransform3D transform) {
		for (int r = 0; r < 3; ++r) {
			int inRow = 0, inColumn = 0;
			for (int c = 0; c < 3; ++c) {
				if (transform.get(r, c) != 0)
					++inRow;
				if (transform.get(c, r) != 0)
					++inColumn;
			}
			if (inRow != 1 || inColumn != 1)
				return false;
		}
		return true;
	}

	/**
	 * The 8 corners of the footprint of the view in world coordinates: the grid box from {@code -0.5} to
	 * {@code max + 0.5} (whole pixels, as {@link IntensityMatcher#getBounds}) under {@link #gridModel}. Corner
	 * {@code i} has the max of the box in x, y, z where bit 0, 1, 2 of {@code i} is set, the order of
	 * {@code ParallelepipedOverlap}.
	 */
	double[][] footprintCorners() {
		final double[][] corners = new double[8][3];
		for (int i = 0; i < 8; ++i) {
			for (int d = 0; d < 3; ++d)
				corners[i][d] = (i & (1 << d)) == 0 ? -0.5 : gridDimensions.dimension(d) - 0.5;
			gridModel.apply(corners[i], corners[i]);
		}
		return corners;
	}

	/**
	 * The 8 corners of a coefficient region in world coordinates, in the order of {@link #footprintCorners()}.
	 *
	 * @param coeffPos
	 * 		position of the coefficient region in the coefficient field
	 */
	double[][] coefficientCorners(final long[] coeffPos) {
		final double[][] corners = new double[8][3];
		for (int i = 0; i < 8; ++i) {
			for (int d = 0; d < 3; ++d)
				corners[i][d] = (i & (1 << d)) == 0 ? coeffPos[d] : coeffPos[d] + 1;
			coeffBoundsToWorldTransform.apply(corners[i], corners[i]);
		}
		return corners;
	}

	/**
	 * The valid region of the image of a resolution level: where its pixels may be used ({@link ValidRegion}; for a
	 * sheared view the pixels of the canvas that hold data; for a view with a mask, in addition, the pixels its mask
	 * calls valid, at a coarser level those that average no pixel the mask calls invalid).
	 *
	 * @param mipmapLevel
	 * 		resolution level of the image
	 *
	 * @return the valid region on the pixel grid of {@link #getImage(int) the image of the level}, or {@code null} if
	 * 		every pixel is valid
	 */
	ValidRegion getValidRegion(final int mipmapLevel) {
		return ValidPixels.of(viewDescription, getImage(mipmapLevel), mipmapLevel,
				getMipmapResolutions()[mipmapLevel], getMipmapTransforms()[mipmapLevel], masks);
	}

	/**
	 * {@link #getValidRegion(int) The valid region of the image of a resolution level} as an image, for lookups voxel
	 * by voxel (the valid region of a view with a mask is rendered in cells for that, {@link ValidPixels#image}).
	 *
	 * @param mipmapLevel
	 * 		resolution level of the image
	 *
	 * @return 0 where a pixel of {@link #getImage(int) the image of the level} is not valid and another value where it
	 * 		is, or {@code null} if every pixel is valid
	 */
	RandomAccessibleInterval<UnsignedByteType> getValidMask(final int mipmapLevel) {
		final ValidRegion valid = getValidRegion(mipmapLevel);
		return valid == null ? null : ValidPixels.image(valid, ValidPixels.hasMask(viewDescription, masks));
	}

	/**
	 * @return where the pixels of the view may be used (its mask), asked per pixel of the grid box at full resolution;
	 * 		or {@code null} if every pixel of the grid box is valid
	 */
	ValidPixels.OfBox getValidPixels() {
		return ValidPixels.ofBox(viewDescription, extent, masks);
	}

	/**
	 * Get the subsampling factors, indexed by resolution level and dimension.
	 * For example, a subsampling factor of 2 means the respective resolution
	 * level is scaled by 0.5 in the respective dimension.
	 *
	 * @return subsampling factors, indexed by resolution level and dimension.
	 */
	double[][] getMipmapResolutions() {
		return setupImgLoader.getMipmapResolutions();
	}

	/**
	 * Get the transformation from coordinates of the sub-sampled image of a a
	 * resolution level to coordinates of the full resolution image. The array
	 * of transforms is indexed by resolution level.
	 *
	 * @return array with one transformation for each mipmap level.
	 */
	AffineTransform3D[] getMipmapTransforms() {
		return setupImgLoader.getMipmapTransforms();
	}

	/**
	 * Get number of resolution levels.
	 *
	 * @return number of resolution levels.
	 */
	int numMipmapLevels() {
		return setupImgLoader.numMipmapLevels();
	}

	<T extends RealType<T>> RandomAccessibleInterval<T> getImage(final int mipmapLevel) {
		return Cast.unchecked(setupImgLoader.getImage(timepointId, mipmapLevel));
	}
}
