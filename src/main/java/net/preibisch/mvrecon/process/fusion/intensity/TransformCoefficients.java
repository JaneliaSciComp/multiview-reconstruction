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

import static net.imglib2.type.PrimitiveType.FLOAT;

import java.util.Arrays;

import net.imglib2.Dimensions;
import net.imglib2.blocks.TempArray;
import net.imglib2.util.Cast;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;

/**
 * Apply scaling and translation to {@code Coefficients} array.
 * Use {@link #line} to extract an X line segment of transformed interpolated coefficients.
 * <p>
 * For the image of a sheared (stage-scanned) view ({@link #create(Dimensions, Coefficients, ShearGeometry.Level)}) the
 * coefficient field lies over the raw stack of the pyramid level, and the image is the canvas of that level: plane z
 * of the raw level shifted by a whole number of pixels and padded with zeros. An X line of the canvas is therefore the
 * X line of the raw level shifted by the offset of its plane; outside of the raw level (in the padding) the
 * coefficients are those of the identity ({@code a = 1}, all others 0), so that the padding stays what it is. Beyond
 * the canvas, where an image that is asked there repeats its border pixels, the coefficients are those of the pixel
 * of the canvas that is repeated.
 */
class TransformCoefficients {

	private final Coefficients coefficients;
	private final int n;
	private final double[] g;
	private final double[] h;
	private final float[] sof;
	private final int[] S;
	private final TempArray<float[]>[] tempArrays;

	/** the size of the raw level of a sheared view, null for an image that is the box the coefficients lie over */
	private final long[] rawSize;

	/** the offset of plane z of the raw level in the image (the canvas): {@code shearOffset + shearStep * z}, in x and y */
	private final long[] shearOffset, shearStep;

	/** the size of the image of a sheared view, the canvas of the level */
	private final long[] canvasSize;

	private final long[] rawStart, canvasStart;

	static TransformCoefficients create(final Dimensions target, final Coefficients coefficients) {
		final int n = coefficients.numDimensions();

		final double[] scale = new double[n];
		Arrays.setAll(scale, d -> (double) target.dimension(d) / coefficients.size(d));

		// shift everything in xy by 0.5 pixels so the coefficient sits in the middle of the block
		final double[] translation = new double[n];
		Arrays.setAll(translation, d -> 0.5 * scale[d]);

		return new TransformCoefficients(scale, translation, coefficients);
	}

	/**
	 * @param target
	 * 		dimensions of the image the coefficients are applied to
	 * @param coefficients
	 * 		the coefficients
	 * @param shearLevel
	 * 		the geometry of the pyramid level the image is, if it is the image of a sheared view (the canvas of that
	 * 		level, whose first pixel is at 0); {@code null} for any other image
	 */
	static TransformCoefficients create(final Dimensions target, final Coefficients coefficients, final ShearGeometry.Level shearLevel) {
		if (shearLevel == null)
			return create(target, coefficients);

		final int n = coefficients.numDimensions();
		final long[] rawSize = shearLevel.rawSize();
		final long[] canvasSize = shearLevel.canvasSize();
		if (n != 3 || target.numDimensions() != 3)
			throw new IllegalArgumentException("The image of a sheared view has three dimensions.");
		for (int d = 0; d < 3; ++d)
			if (target.dimension(d) != canvasSize[d])
				throw new IllegalArgumentException("The image (" + Arrays.toString(target.dimensionsAsLongArray())
						+ ") is not the canvas of the level of the sheared view (" + shearLevel + ").");

		// the coefficient field lies over the raw level
		final double[] scale = new double[n];
		Arrays.setAll(scale, d -> (double) rawSize[d] / coefficients.size(d));

		final double[] translation = new double[n];
		Arrays.setAll(translation, d -> 0.5 * scale[d]);

		return new TransformCoefficients(scale, translation, coefficients, rawSize, canvasSize, shearLevel.canvasOffset(), shearLevel.integerShear());
	}

	TransformCoefficients(final double[] scale, final double[] translation, final Coefficients coefficients) {
		this(scale, translation, coefficients, null, null, null, null);
	}

	private TransformCoefficients(final double[] scale, final double[] translation, final Coefficients coefficients,
			final long[] rawSize, final long[] canvasSize, final long[] shearOffset, final long[] shearStep) {
		this.coefficients = coefficients;
		n = coefficients.numDimensions();
		g = new double[n];
		h = new double[n];
		sof = new float[n];
		S = new int[n];
		Arrays.setAll(g, d -> 1.0 / scale[d]);
		Arrays.setAll(h, d -> -translation[d] * g[d]);
		tempArrays = Cast.unchecked(new TempArray[n]);
		Arrays.setAll(tempArrays, i -> TempArray.forPrimitiveType(FLOAT));
		this.rawSize = rawSize;
		this.canvasSize = canvasSize;
		this.shearOffset = shearOffset;
		this.shearStep = shearStep;
		this.rawStart = new long[n];
		this.canvasStart = new long[n];
	}

	private TransformCoefficients(TransformCoefficients t) {
		this.coefficients = t.coefficients;
		this.n = t.n;
		this.g = t.g;
		this.h = t.h;
		this.sof = new float[n];
		this.S = new int[n];
		tempArrays = Cast.unchecked(new TempArray[n]);
		Arrays.setAll(tempArrays, i -> TempArray.forPrimitiveType(FLOAT));
		this.rawSize = t.rawSize;
		this.canvasSize = t.canvasSize;
		this.shearOffset = t.shearOffset;
		this.shearStep = t.shearStep;
		this.rawStart = new long[n];
		this.canvasStart = new long[n];
	}

	void line(final long[] start, final int len0, final int coeff_index, final float[] target) {
		if (rawSize == null)
			line(start, len0, coeff_index, target, 0);
		else
			shearedLine(start, len0, coeff_index, target);
	}

	/**
	 * A line of the canvas of a sheared level: the pixels that hold raw pixels get the coefficients of those, the
	 * padding the identity. A pixel beyond the canvas gets the coefficients of the pixel of the canvas that is closest
	 * to it: an image that is asked beyond its bounds repeats its border pixels there.
	 */
	private void shearedLine(final long[] start, final int len0, final int coeff_index, final float[] target) {

		// the line of the canvas that the line shows, and the part [first, last] of the line that lies in the canvas
		final long z = Math.min(Math.max(start[2], 0), canvasSize[2] - 1);
		final long canvasY = Math.min(Math.max(start[1], 0), canvasSize[1] - 1);
		final long first = Math.max(0, -start[0]);
		final long last = Math.min(len0 - 1, canvasSize[0] - 1 - start[0]);

		if (last < first) {
			// all of the line is beyond the canvas in x: it repeats the first or the last pixel of the line of the canvas
			canvasStart[0] = start[0] < 0 ? 0 : canvasSize[0] - 1;
			canvasStart[1] = canvasY;
			canvasStart[2] = z;
			shearedLine(canvasStart, 1, coeff_index, target);
			Arrays.fill(target, 1, len0, target[0]);
			return;
		}

		// pixel i of the line holds the raw pixel (x + i, y, z), if there is one
		final long x = start[0] - (shearOffset[0] + shearStep[0] * z);
		final long y = canvasY - (shearOffset[1] + shearStep[1] * z);

		// the part [from, to) of the line that holds raw pixels
		final long from = y < 0 || y >= rawSize[1] ? last + 1 : Math.min(last + 1, Math.max(first, -x));
		final long to = Math.max(from, Math.min(last + 1, rawSize[0] - x));

		final float identity = coeff_index == 0 ? 1 : 0;
		Arrays.fill(target, (int) first, (int) from, identity);
		Arrays.fill(target, (int) to, (int) last + 1, identity);

		if (to > from) {
			rawStart[0] = x + from;
			rawStart[1] = y;
			rawStart[2] = z;
			line(rawStart, (int) (to - from), coeff_index, target, (int) from);
		}

		// beyond the canvas in x
		Arrays.fill(target, 0, (int) first, target[(int) first]);
		Arrays.fill(target, (int) last + 1, len0, target[(int) last]);
	}

	/**
	 * @param offset
	 * 		the line is written to {@code target[offset]} ... {@code target[offset + len0 - 1]}
	 */
	private void line(final long[] start, final int len0, final int coeff_index, final float[] target, final int offset) {

		final double[] coeff = coefficients.flattenedCoefficients[coeff_index];

		for (int d = 0; d < n; ++d) {
			sof[d] = (float) (g[d] * start[d] + h[d]);
			S[d] = (int) Math.floor(sof[d]);
		}
		final int Smax = (int) Math.floor(len0 * g[0] + sof[0]) + 1;
		final int L0 = Smax - S[0] + 1;

		// interpolate all dimensions > 0 into tmp array
		final float[] tmp = tempArrays[0].get(L0);
		int o = 0;
		for (int d = 1; d < n; ++d) {
			final int posd = Math.min(Math.max(S[d], 0), coefficients.size(d) - 1);
			o += coefficients.stride(d) * posd;
		}
		interpolate_coeff_line(1, L0, coeff, tmp, o);

		// interpolate in dim0 into target array
		float s0f = sof[0] - S[0];
		final float step = (float) g[0];
		for (int x = 0; x < len0; ++x) {
			final int s0 = (int) s0f;
			final float r0 = s0f - s0;
			final float a0 = tmp[s0];
			final float a1 = tmp[s0 + 1];
			target[offset + x] = a0 + r0 * (a1 - a0);
			s0f += step;
		}
	}

	private void interpolate_coeff_line(final int d, final int L0, final double[] coeff, final float[] dest, final int o) {
		if (d < n) {
			interpolate_coeff_line(d + 1, L0, coeff, dest, o);
			if (S[d] >= 0 && S[d] <= coefficients.size(d) - 2) {
				final float[] tmp = tempArrays[d].get(L0);
				interpolate_coeff_line(d + 1, L0, coeff, tmp, o + coefficients.stride(d));
				final float r = sof[d] - S[d];
				interpolate(dest, tmp, r, L0);
			}
		} else {
			padded_coeff_line(S[0], L0, coeff, dest, o);
		}
	}

	private void padded_coeff_line(final int x0, final int len, final double[] coeff, final float[] dest, final int o) {
		final int w = coefficients.size(0);
		final int pad_left = Math.max(0, Math.min(len, -x0));
		final int pad_right = Math.max(0, Math.min(len, x0 + len - w));
		final int copy_len = len - pad_left - pad_right;

		if (pad_left > 0) {
			Arrays.fill(dest, 0, pad_left, (float) coeff[o]);
		}
		if (copy_len > 0) {
			for (int i = 0; i < copy_len; ++i) {
				dest[pad_left + i] = (float) coeff[o + x0 + pad_left + i];
			}
		}
		if (pad_right > 0) {
			Arrays.fill(dest, len - pad_right, len, (float) coeff[o + w - 1]);
		}
	}

	// elements a[i] are set to (1-r) * a[i] + r * b[i]
	private void interpolate(final float[] a, final float[] b, final float r, final int len) {
		for (int i = 0; i < len; ++i) {
			a[i] += r * (b[i] - a[i]);
		}
	}

	TransformCoefficients independentCopy() {
		return new TransformCoefficients(this);
	}

	int numDimensions() {
		return n;
	}
}
