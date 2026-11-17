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

import java.util.ArrayList;
import java.util.List;

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.FinalRealInterval;
import net.imglib2.RealInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.util.Intervals;
import net.preibisch.mvrecon.fiji.spimdata.ViewExtent;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.overlap.ParallelepipedOverlap;

/**
 * How often the voxels of one view had been imaged before it: by the earlier views of the same timepoint (acquisition
 * order = setup id order) whose footprint covers them, exactly what {@link IntensityMatcher} counts while matching with
 * an {@link UnbleachFunction#bleachFactor}. A voxel imaged {@code n} times before is unbleached as
 * {@code v / (1 - bleachFactor)^n}, the same in matching, preview and fusion.
 * <p>
 * <b>The footprint</b> of an earlier view is the box that holds its data, from {@code -0.5} to {@code max + 0.5}
 * (whole pixels), under its registration: its image, or, for a sheared (stage-scanned) view, its raw stack as the
 * integer shear places it in the image ({@link ViewExtent}); never the image of a sheared view itself, which is padded
 * with zeros. By default the whole footprint of an earlier view counts as bleached by it, whether the earlier view is
 * valid there or not (a mask says which pixels of a view are used, not where the light went).
 * <p>
 * <b>Masked bleaching</b> (an option of the intensity correction, stored with the coefficients:
 * {@link Coefficients#maskedBleaching()}): an earlier view has bleached a voxel only where, in addition, the earlier
 * view is valid: the pixel of the earlier view that is closest to the voxel (the closest pixel of its raw stack, for a
 * sheared view) is looked up in its valid region at full resolution, i.e. in the mask of the earlier view (its stored
 * mask and its box set, {@code SpimData2.getViewMasks()}). A masked pixel of an earlier view has then not bleached
 * anything. For views without masks that is the footprint again, so the option changes nothing for them.
 * <p>
 * <b>Where the masks come from.</b> The methods that are given the dataset take its masks; the fusion, which holds
 * registrations and view descriptions only, hands them over ({@link #of(ViewId, AffineTransform3D, double, boolean,
 * java.util.Collection, java.util.Map, java.util.Map, ViewMasks)}). Without masks (a dataset that has none, or the
 * methods that are not given any) masked bleaching counts the footprints.
 */
public final class Bleaching {

	private final double retained;

	/**
	 * image coordinates of the view (at the level given to {@link #of}) to full-resolution pixels of the box of each
	 * earlier view (its image; the raw stack of a sheared view)
	 */
	private final AffineTransform3D[] toEarlier;

	/** footprint of each earlier view: box coordinates in [-0.5, max) */
	private final double[][] max;

	/** the size of the box of each earlier view */
	private final long[][] size;

	/**
	 * the valid pixels of the box of each earlier view, asked inside its footprint; null, or null for an earlier view:
	 * its whole footprint counts
	 */
	private final ValidPixels.OfBox[] valid;

	Bleaching(final double bleachFactor, final List<AffineTransform3D> toEarlier, final List<Dimensions> earlierDimensions) {
		this(bleachFactor, toEarlier, earlierDimensions, null);
	}

	/**
	 * @param valid
	 *            per earlier view its valid pixels (masked bleaching), or null for an earlier view whose whole
	 *            footprint counts; null: the whole footprint of every earlier view counts
	 */
	Bleaching(final double bleachFactor, final List<AffineTransform3D> toEarlier, final List<Dimensions> earlierDimensions,
			final List<ValidPixels.OfBox> valid) {
		if (!(bleachFactor > 0 && bleachFactor < 1))
			throw new IllegalArgumentException("bleachFactor must be in (0, 1), but was " + bleachFactor);
		this.retained = 1 - bleachFactor;
		this.toEarlier = toEarlier.toArray(new AffineTransform3D[0]);
		this.max = earlierDimensions.stream()
				.map(dims -> new double[] { dims.dimension(0) - 0.5, dims.dimension(1) - 0.5, dims.dimension(2) - 0.5 })
				.toArray(double[][]::new);
		this.size = earlierDimensions.stream()
				.map(dims -> new long[] { dims.dimension(0), dims.dimension(1), dims.dimension(2) })
				.toArray(long[][]::new);
		this.valid = valid == null || valid.stream().allMatch(v -> v == null) ? null : valid.toArray(new ValidPixels.OfBox[0]);
	}

	/**
	 * @param imageToGlobal
	 *            image coordinates of {@code view} to global coordinates, i.e. its registration concatenated with the
	 *            mipmap transform of the level the corrected image is built at
	 * @return the bleaching of {@code view} by the footprints of the earlier views, or null if {@code bleachFactor} is
	 *         0 or no earlier view overlaps it
	 */
	public static Bleaching of(final AbstractSpimData<?> spimData, final ViewId view, final AffineTransform3D imageToGlobal,
			final double bleachFactor) {
		return of(spimData, view, imageToGlobal, bleachFactor, false);
	}

	/**
	 * @param imageToGlobal
	 *            image coordinates of {@code view} to global coordinates, i.e. its registration concatenated with the
	 *            mipmap transform of the level the corrected image is built at (for a sheared view the image is the
	 *            canvas of that level)
	 * @param maskedBleaching
	 *            whether an earlier view has bleached a voxel only where the earlier view is valid, see the description
	 *            of the class ({@link Coefficients#maskedBleaching()} of the coefficients that are applied); the masks
	 *            are those of {@code spimData}, if it is a {@code SpimData2}
	 * @return the bleaching of {@code view}, or null if {@code bleachFactor} is 0 or no earlier view overlaps it
	 */
	public static Bleaching of(final AbstractSpimData<?> spimData, final ViewId view, final AffineTransform3D imageToGlobal,
			final double bleachFactor, final boolean maskedBleaching) {
		if (bleachFactor == 0)
			return null;

		final ViewMasks masks = maskedBleaching ? ValidPixels.masksOf(spimData) : null;
		final java.util.Map<ViewId, ? extends BasicViewDescription<?>> viewDescriptions = spimData.getSequenceDescription().getViewDescriptions();
		final Footprint footprint = new Footprint(viewDescriptions.get(view), model(spimData, view));
		final List<AffineTransform3D> toEarlier = new ArrayList<>();
		final List<Dimensions> earlierDimensions = new ArrayList<>();
		final List<ValidPixels.OfBox> valid = new ArrayList<>();
		for (final BasicViewDescription<?> vd : viewDescriptions.values()) {
			if (!vd.isPresent() || vd.getTimePointId() != view.getTimePointId() || vd.getViewSetupId() >= view.getViewSetupId())
				continue;
			final Footprint earlier = new Footprint(vd, model(spimData, vd));
			if (!footprint.overlaps(earlier))
				continue;
			toEarlier.add(earlier.fromImage(imageToGlobal));
			earlierDimensions.add(earlier.extent.size());
			valid.add(maskedBleaching ? ValidPixels.ofBox(vd, earlier.extent, masks) : null);
		}
		return toEarlier.isEmpty() ? null : new Bleaching(bleachFactor, toEarlier, earlierDimensions, valid);
	}

	/**
	 * As {@link #of(AbstractSpimData, ViewId, AffineTransform3D, double)}, from the registrations and sizes a fusion
	 * holds: the earlier views are those of {@code views} (the views being fused; an earlier view that is not among
	 * them is not counted). The footprint of a view is its image of the given size; for sheared views use
	 * {@link #of(ViewId, AffineTransform3D, double, boolean, java.util.Collection, java.util.Map, java.util.Map)}.
	 */
	public static Bleaching of(final ViewId view, final AffineTransform3D imageToGlobal, final double bleachFactor,
			final java.util.Collection<? extends ViewId> views,
			final java.util.Map<ViewId, ? extends AffineTransform3D> registrations,
			final java.util.Map<ViewId, ? extends Dimensions> dimensions) {
		if (bleachFactor == 0)
			return null;

		final RealInterval bounds = globalBounds(registrations.get(view), dimensions.get(view));
		final List<AffineTransform3D> toEarlier = new ArrayList<>();
		final List<Dimensions> earlierDimensions = new ArrayList<>();
		for (final ViewId v : views) {
			if (v.getTimePointId() != view.getTimePointId() || v.getViewSetupId() >= view.getViewSetupId())
				continue;
			if (Intervals.isEmpty(Intervals.intersect(bounds, globalBounds(registrations.get(v), dimensions.get(v)))))
				continue;
			final AffineTransform3D t = registrations.get(v).inverse().copy(); // inverse() may be a cached object: copy it
			t.concatenate(imageToGlobal);
			toEarlier.add(t);
			earlierDimensions.add(dimensions.get(v));
		}
		return toEarlier.isEmpty() ? null : new Bleaching(bleachFactor, toEarlier, earlierDimensions);
	}

	/**
	 * As {@link #of(AbstractSpimData, ViewId, AffineTransform3D, double, boolean)}, from the registrations and view
	 * descriptions a fusion holds: the earlier views are those of {@code views} (the views being fused; an earlier
	 * view that is not among them is not counted). The footprint of a view is taken from its view setup
	 * ({@link ViewExtent}): its image, the raw stack of a sheared view.
	 * <p>
	 * This method knows no masks: with {@code maskedBleaching} it counts the footprints, as for a dataset without
	 * masks. A fusion of a dataset that has masks uses {@link #of(ViewId, AffineTransform3D, double, boolean,
	 * java.util.Collection, java.util.Map, java.util.Map, ViewMasks)}.
	 *
	 * @param imageToGlobal
	 *            image coordinates of {@code view} (of the image the coefficients are applied to) to the coordinates the
	 *            {@code registrations} map to
	 * @param maskedBleaching
	 *            whether an earlier view has bleached a voxel only where the earlier view is valid, see the description
	 *            of the class ({@link Coefficients#maskedBleaching()} of the coefficients that are applied)
	 * @param registrations
	 *            full-resolution pixels of each view to the coordinates of the fusion
	 * @param viewDescriptions
	 *            the descriptions of (at least) the views
	 */
	public static Bleaching of(final ViewId view, final AffineTransform3D imageToGlobal, final double bleachFactor,
			final boolean maskedBleaching,
			final java.util.Collection<? extends ViewId> views,
			final java.util.Map<ViewId, ? extends AffineTransform3D> registrations,
			final java.util.Map<ViewId, ? extends BasicViewDescription<?>> viewDescriptions) {
		return of(view, imageToGlobal, bleachFactor, maskedBleaching, views, registrations, viewDescriptions, null);
	}

	/**
	 * As {@link #of(AbstractSpimData, ViewId, AffineTransform3D, double, boolean)}, from the registrations, the view
	 * descriptions and the masks a fusion holds: the earlier views are those of {@code views} (the views being fused;
	 * an earlier view that is not among them is not counted). The footprint of a view is taken from its view setup
	 * ({@link ViewExtent}): its image, the raw stack of a sheared view.
	 *
	 * @param imageToGlobal
	 *            image coordinates of {@code view} (of the image the coefficients are applied to) to the coordinates the
	 *            {@code registrations} map to
	 * @param maskedBleaching
	 *            whether an earlier view has bleached a voxel only where the earlier view is valid, see the description
	 *            of the class ({@link Coefficients#maskedBleaching()} of the coefficients that are applied)
	 * @param registrations
	 *            full-resolution pixels of each view to the coordinates of the fusion
	 * @param viewDescriptions
	 *            the descriptions of (at least) the views
	 * @param masks
	 *            the masks of the dataset ({@code SpimData2.getViewMasks()}), which count with {@code maskedBleaching}
	 *            only; null for a dataset without masks
	 * @return the bleaching of {@code view}, or null if {@code bleachFactor} is 0 or no earlier view overlaps it
	 */
	public static Bleaching of(final ViewId view, final AffineTransform3D imageToGlobal, final double bleachFactor,
			final boolean maskedBleaching,
			final java.util.Collection<? extends ViewId> views,
			final java.util.Map<ViewId, ? extends AffineTransform3D> registrations,
			final java.util.Map<ViewId, ? extends BasicViewDescription<?>> viewDescriptions,
			final ViewMasks masks) {
		if (bleachFactor == 0)
			return null;

		final Footprint footprint = new Footprint(viewDescriptions.get(view), registrations.get(view));
		final List<AffineTransform3D> toEarlier = new ArrayList<>();
		final List<Dimensions> earlierDimensions = new ArrayList<>();
		final List<ValidPixels.OfBox> valid = new ArrayList<>();
		for (final ViewId v : views) {
			if (v.getTimePointId() != view.getTimePointId() || v.getViewSetupId() >= view.getViewSetupId())
				continue;
			final BasicViewDescription<?> vd = viewDescriptions.get(v);
			final Footprint earlier = new Footprint(vd, registrations.get(v));
			if (!footprint.overlaps(earlier))
				continue;
			toEarlier.add(earlier.fromImage(imageToGlobal));
			earlierDimensions.add(earlier.extent.size());
			valid.add(maskedBleaching ? ValidPixels.ofBox(vd, earlier.extent, masks) : null);
		}
		return toEarlier.isEmpty() ? null : new Bleaching(bleachFactor, toEarlier, earlierDimensions, valid);
	}

	/**
	 * The footprint of a view in global coordinates: the box of its extent from -0.5 to max + 0.5 under its model.
	 */
	private static final class Footprint {

		final ViewExtent extent;
		final AffineTransform3D model;
		private final RealInterval bounds;
		private double[][] corners;

		Footprint(final BasicViewDescription<?> vd, final AffineTransform3D model) {
			this.extent = ViewExtent.of(vd.getViewSetup());
			if (extent == null)
				throw new IllegalStateException("The view (tp=" + vd.getTimePointId() + ", setup=" + vd.getViewSetupId() + ") has no size.");
			this.model = model;
			this.bounds = globalBounds(extent.isImageBox() ? model : extent.boxToWorld(model), extent.size());
		}

		/** first the bounding boxes, then the two footprints themselves (which are parallelepipeds) */
		boolean overlaps(final Footprint other) {
			return !Intervals.isEmpty(Intervals.intersect(bounds, other.bounds))
					&& ParallelepipedOverlap.intersects(corners(), other.corners());
		}

		private double[][] corners() {
			if (corners == null) {
				final AffineTransform3D boxToGlobal = extent.isImageBox() ? model : extent.boxToWorld(model);
				final Dimensions dims = extent.size();
				corners = new double[8][3];
				for (int i = 0; i < 8; ++i) {
					for (int d = 0; d < 3; ++d)
						corners[i][d] = (i & (1 << d)) == 0 ? -0.5 : dims.dimension(d) - 0.5;
					boxToGlobal.apply(corners[i], corners[i]);
				}
			}
			return corners;
		}

		/** @return image coordinates (placed by {@code imageToGlobal}) to the coordinates of the box of this view */
		AffineTransform3D fromImage(final AffineTransform3D imageToGlobal) {
			// for an ordinary view the cached inverse of the model, copied (it is recomputed in place whenever the model is updated)
			final AffineTransform3D t = extent.worldToBox(model);
			t.concatenate(imageToGlobal);
			return t;
		}
	}

	private static AffineTransform3D model(final AbstractSpimData<?> spimData, final ViewId view) {
		final ViewRegistration reg = spimData.getViewRegistrations().getViewRegistration(view);
		reg.updateModel();
		return reg.getModel();
	}

	private static RealInterval globalBounds(final AffineTransform3D model, final Dimensions dims) {
		final double[] min = { -0.5, -0.5, -0.5 };
		final double[] max = { dims.dimension(0) - 0.5, dims.dimension(1) - 0.5, dims.dimension(2) - 0.5 };
		return model.estimateBounds(new FinalRealInterval(min, max));
	}

	/** @return the number of earlier views */
	int size() {
		return toEarlier.length;
	}

	/** @return the factor that unbleaches a voxel imaged {@code n} times before */
	double gain(final int n) {
		return Math.pow(retained, -n);
	}

	/**
	 * Sets {@code count[i]} to the number of earlier views covering image voxel {@code start + (i, 0, 0)},
	 * {@code 0 <= i < len}. A footprint intersects a line in one interval, so this costs one solve per earlier view
	 * (and, with masked bleaching, one lookup per voxel of that interval for an earlier view that has a valid region).
	 */
	void countLine(final long[] start, final int len, final int[] count) {
		java.util.Arrays.fill(count, 0, len, 0);
		for (int j = 0; j < toEarlier.length; ++j) {
			final AffineTransform3D t = toEarlier[j];
			double lo = Double.NEGATIVE_INFINITY, hi = Double.POSITIVE_INFINITY; // i in [lo, hi)
			for (int d = 0; d < 3; ++d) {
				final double q0 = t.get(d, 0) * start[0] + t.get(d, 1) * start[1] + t.get(d, 2) * start[2] + t.get(d, 3);
				final double dq = t.get(d, 0);
				if (dq == 0) {
					if (q0 < -0.5 || q0 >= max[j][d]) {
						lo = hi = 0;
						break;
					}
				} else {
					final double a = (-0.5 - q0) / dq, b = (max[j][d] - q0) / dq;
					lo = Math.max(lo, Math.min(a, b));
					hi = Math.min(hi, Math.max(a, b));
				}
			}
			final int from = (int) Math.max(0, Math.ceil(lo));
			final int to = (int) Math.min(len, Math.ceil(hi));
			final ValidPixels.OfBox v = valid == null ? null : valid[j];
			if (v == null) {
				for (int i = from; i < to; ++i)
					++count[i];
			} else {
				// inside the footprint: the pixel of the earlier view that is closest to the voxel has to be valid
				if (from >= to)
					continue;
				final ValidPixels.OfBox.Lookup lookup = v.lookup();
				final long[] pixel = new long[3];
				for (int i = from; i < to; ++i) {
					for (int d = 0; d < 3; ++d) {
						final double q = t.get(d, 0) * (start[0] + i) + t.get(d, 1) * start[1] + t.get(d, 2) * start[2] + t.get(d, 3);
						pixel[d] = Math.min(size[j][d] - 1, Math.max(0, Math.round(q)));
					}
					if (lookup.isValid(pixel[0], pixel[1], pixel[2]))
						++count[i];
				}
			}
		}
	}
}
