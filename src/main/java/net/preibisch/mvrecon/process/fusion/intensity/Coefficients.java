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

import java.io.Serializable;
import java.util.Arrays;
import net.imglib2.Dimensions;
import net.imglib2.Interval;
import net.imglib2.util.IntervalIndexer;
import net.imglib2.util.Intervals;

import static net.imglib2.util.Util.safeInt;

/**
 * Holds flattened coefficient array and dimensions.
 */
public class Coefficients implements Serializable {

	private final int[] size;
	private final int[] strides;

	/**
	 * {@code flattenedCoefficients[i]} holds the flattened array of the i-the coefficient.
	 * That is, for linear map {@code y=a*x+b}, {@code flattenedCoefficients[0]} holds all the {@code a}s and
	 * {@code flattenedCoefficients[1]} holds all the {@code b}s.
	 */
	final double[][] flattenedCoefficients;

	/**
	 * The lowest intensity the correction applies to. {@link Double#NaN} (the default)
	 * means every voxel is corrected.
	 */
	private final double threshold;

	/**
	 * Fraction of intensity lost each time a voxel was imaged before (0 = no bleaching), see {@link Bleaching}.
	 */
	private final double bleachFactor;

	/** Where the voxels of the view were imaged before; set per image by the caller, never stored. */
	private final transient Bleaching bleaching;

	/**
	 * Where the field lies relative to the image it is applied to, in units of that image's size: it starts at
	 * {@code frameMin} and is {@code frameSize} images large. null = the field spans the image (the default). Lets
	 * the field of a whole view correct a part of it (a split view), at any resolution level. Not written by CoefficientsIO.
	 */
	private final double[] frameMin, frameSize;

	public Coefficients(
			final double[][] coefficients,
			final int... fieldDimensions) {

		if (coefficients == null)
			throw new NullPointerException();

		final int numCoefficients = coefficients.length;
		if (numCoefficients == 0)
			throw new IllegalArgumentException();

		final int numElements = safeInt(Intervals.numElements(fieldDimensions));
		for (final double[] coefficient : coefficients)
			if (coefficient.length != numElements)
				throw new IllegalArgumentException();

		size = fieldDimensions.clone();
		strides = IntervalIndexer.createAllocationSteps(size);
		flattenedCoefficients = new double[numCoefficients][];
		Arrays.setAll(flattenedCoefficients, i -> coefficients[i].clone());
		threshold = Double.NaN;
		bleachFactor = 0;
		bleaching = null;
		frameMin = frameSize = null;
	}

	private Coefficients(final Coefficients other, final double threshold, final double bleachFactor,
			final Bleaching bleaching) {
		this(other, threshold, bleachFactor, bleaching, other.frameMin, other.frameSize);
	}

	private Coefficients(final Coefficients other, final double threshold, final double bleachFactor,
			final Bleaching bleaching, final double[] frameMin, final double[] frameSize) {
		this.size = other.size;
		this.strides = other.strides;
		this.flattenedCoefficients = other.flattenedCoefficients;
		this.threshold = threshold;
		this.bleachFactor = bleachFactor;
		this.bleaching = bleaching;
		this.frameMin = frameMin;
		this.frameSize = frameSize;
	}

	/**
	 * @return a view of these coefficients (a field over a whole image) for the part {@code part} of that image
	 *         ({@code imageSize} large, at the same resolution); null part = the whole image
	 */
	public Coefficients forPart(final Interval part, final Dimensions imageSize) {
		if (part == null)
			return new Coefficients(this, threshold, bleachFactor, bleaching, null, null);
		final int n = part.numDimensions();
		final double[] min = new double[n];
		final double[] size = new double[n];
		for (int d = 0; d < n; ++d) {
			min[d] = -(double) part.min(d) / part.dimension(d);
			size[d] = (double) imageSize.dimension(d) / part.dimension(d);
		}
		return new Coefficients(this, threshold, bleachFactor, bleaching, min, size);
	}

	/** @return see {@link #forPart}, null = the field spans the image */
	double[] frameMin() {
		return frameMin;
	}

	/** @return see {@link #forPart}, null = the field spans the image */
	double[] frameSize() {
		return frameSize;
	}

	/**
	 * @return the lowest intensity the correction applies to; voxels below it are left
	 *         unchanged. {@link Double#NaN} means every voxel is corrected.
	 */
	public double threshold() {
		return threshold;
	}

	/**
	 * @return a view of these coefficients that only applies to intensities {@code >= threshold}
	 *         (pass {@link Double#NaN} to correct every voxel)
	 */
	public Coefficients withThreshold(final double threshold) {
		return new Coefficients(this, threshold, bleachFactor, bleaching);
	}

	/**
	 * @return the fraction of intensity lost each time a voxel was imaged before, which the intensities these
	 *         coefficients were matched on were corrected for (0 = none)
	 */
	public double bleachFactor() {
		return bleachFactor;
	}

	/**
	 * @return a view of these coefficients that applies to intensities unbleached with {@code bleachFactor}
	 */
	public Coefficients withBleachFactor(final double bleachFactor) {
		if (!(bleachFactor >= 0 && bleachFactor < 1))
			throw new IllegalArgumentException("bleachFactor must be in [0, 1), but was " + bleachFactor);
		return new Coefficients(this, threshold, bleachFactor, bleaching);
	}

	/** @return where the voxels of the image were imaged before, or null (not stored) */
	public Bleaching bleaching() {
		return bleaching;
	}

	/**
	 * @return a view of these coefficients that first unbleaches every voxel by {@code bleaching} (built for the image
	 *         these coefficients are applied to, at its resolution level); null = no unbleaching. Only meaningful when
	 *         {@link #bleachFactor()} is the factor the bleaching was built with.
	 */
	public Coefficients withBleaching(final Bleaching bleaching) {
		return new Coefficients(this, threshold, bleachFactor, bleaching);
	}

	int size(final int d) {
		return size[d];
	}

	int stride(final int d) {
		return strides[d];
	}

	int numDimensions() {
		return size.length;
	}

	int numCoefficients() {
		return flattenedCoefficients.length;
	}
}
