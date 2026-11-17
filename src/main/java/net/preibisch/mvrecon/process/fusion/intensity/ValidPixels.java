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

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.util.ConstantUtils;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.spimdata.ViewExtent;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;
import net.preibisch.mvrecon.process.validregion.ValidRegion;

/**
 * Which pixels of a view the intensity correction may use. Everything here asks {@link ValidRegion}, in this one
 * place, so that whatever makes a pixel invalid (the zero padding of a sheared view; masks) applies to the matching,
 * to the thresholds and to the bleaching alike. A view all of whose pixels are valid ({@link ValidRegion#isEverything()})
 * gives {@code null} everywhere here, and the code that asked keeps its path without a mask.
 */
final class ValidPixels {

	/** how many pixels of a valid region are read at once by {@link #values} */
	private static final int[] TILE = { 256, 256, 16 };

	private ValidPixels() {}

	/**
	 * The valid region of an image of a view that was read from a pyramid level as it is (not downsampled further).
	 *
	 * @param vd
	 * 		the view
	 * @param image
	 * 		the image of the level as the image loader serves it; only its interval is used
	 * @param level
	 * 		the pyramid level
	 * @param factors
	 * 		the downsampling factors of the level
	 * @param levelTransform
	 * 		the transform of the level to the full-resolution pixels of the view
	 *
	 * @return the valid region on the pixel grid of {@code image}, or {@code null} if every pixel is valid
	 */
	static ValidRegion of(
			final BasicViewDescription<?> vd,
			final RandomAccessibleInterval<?> image,
			final int level,
			final double[] factors,
			final AffineTransform3D levelTransform
	) {
		final DownsampleTools.Opened opened = new DownsampleTools.Opened(
				image, levelTransform, level, factors.clone(), image.dimensionsAsLongArray(), new int[image.numDimensions()]);
		final ValidRegion valid = ValidRegion.of(vd, opened);
		return valid.isEverything() ? null : valid;
	}

	/**
	 * The valid region of a view at full resolution, to be asked per pixel of the box of its extent (the image box;
	 * the raw stack of a sheared view). No image is opened.
	 *
	 * @param vd
	 * 		the view
	 * @param extent
	 * 		the extent of the view
	 *
	 * @return the valid pixels of the box of {@code extent}, or {@code null} if every pixel of the view is valid
	 */
	static OfBox ofBox(final BasicViewDescription<?> vd, final ViewExtent extent) {
		// the image of the view at full resolution: the box of the extent, for a sheared view the canvas
		final ShearGeometry shear = ShearGeometry.of(vd.getViewSetup());
		final Interval image = shear == null ? extent.box() : shear.level0().canvasBox();
		final ValidRegion valid = of(
				vd,
				Views.interval(ConstantUtils.constantRandomAccessible(new UnsignedByteType(), image.numDimensions()), image),
				0, new double[] { 1, 1, 1 }, new AffineTransform3D());
		return valid == null ? null : new OfBox(valid, extent);
	}

	/**
	 * The valid region of a view at full resolution, asked at the pixels of the box of its extent: a pixel of the
	 * raw stack of a sheared view is looked up at the pixel of the canvas that holds it. Thread-safe.
	 */
	static final class OfBox {

		private final ValidRegion valid;

		/** box pixel to image pixel: whole numbers, row packed; null for the identity */
		private final long[] boxToImage;

		private OfBox(final ValidRegion valid, final ViewExtent extent) {
			this.valid = valid;
			if (extent.isImageBox()) {
				boxToImage = null;
			} else {
				final double[] m = extent.boxToView().getRowPackedCopy();
				boxToImage = new long[m.length];
				for (int i = 0; i < m.length; ++i) {
					boxToImage[i] = Math.round(m[i]);
					if (boxToImage[i] != m[i])
						throw new IllegalArgumentException("The extent of a view places its box on whole pixels of the image, but its transform is " + extent.boxToView());
				}
			}
		}

		/**
		 * @param x
		 * 		a pixel of the box of the extent
		 * @param y
		 * 		a pixel of the box of the extent
		 * @param z
		 * 		a pixel of the box of the extent
		 *
		 * @return whether the pixel is valid
		 */
		boolean isValid(final long x, final long y, final long z) {
			final long[] position = new long[3];
			if (boxToImage == null) {
				position[0] = x;
				position[1] = y;
				position[2] = z;
			} else {
				final long[] m = boxToImage;
				position[0] = m[0] * x + m[1] * y + m[2] * z + m[3];
				position[1] = m[4] * x + m[5] * y + m[6] * z + m[7];
				position[2] = m[8] * x + m[9] * y + m[10] * z + m[11];
			}
			return valid.isValid(position);
		}
	}

	/**
	 * The values of the valid pixels of an image, for statistics that do not care where a value is (a threshold, a
	 * percentile, a median).
	 *
	 * @param image
	 * 		the image
	 * @param valid
	 * 		its valid region ({@link #of}), {@code null} = every pixel is valid
	 *
	 * @return the image itself if every pixel is valid; otherwise the valid pixels, read in blocks (a block without
	 * 		a valid pixel is not read)
	 */
	static <T> Iterable<T> values(final RandomAccessibleInterval<T> image, final ValidRegion valid) {
		if (valid == null)
			return image;
		return () -> new ValidIterator<>(image, valid);
	}

	/**
	 * Walks the valid pixels of an image block by block: the boxes that hold the valid pixels
	 * ({@link ValidRegion#cover(int)}), cut into tiles.
	 */
	private static final class ValidIterator<T> implements Iterator<T> {

		private final RandomAccessibleInterval<T> image;
		private final ValidRegion valid;
		private final Iterator<Interval> boxes;
		private Iterator<FinalInterval> tiles;

		/** the pixels of the current tile in flat order, and which of them are valid (null = all of them) */
		private Cursor<T> cursor;
		private byte[] mask;
		private long size;

		/** the pixel the cursor is at, and the next valid pixel of the tile ({@code size} if there is none) */
		private long cursorIndex;
		private long index;

		ValidIterator(final RandomAccessibleInterval<T> image, final ValidRegion valid) {
			this.image = image;
			this.valid = valid;
			final List<Interval> cover = valid.cover(TILE[2]);
			this.boxes = cover.iterator();
			seek();
		}

		/** @return whether there is another tile with valid pixels, which then is the current one */
		private boolean nextTile() {
			while (true) {
				while (tiles == null || !tiles.hasNext()) {
					if (!boxes.hasNext())
						return false;
					final Interval box = Intervals.intersect(boxes.next(), image);
					if (Intervals.isEmpty(box))
						continue;
					tiles = BinaryMask.tiles(box, TILE).iterator();
				}
				final FinalInterval tile = tiles.next();
				final Validity validity = valid.validity(tile);
				if (validity == Validity.ALL_INVALID)
					continue;
				mask = validity == Validity.ALL_VALID ? null : valid.read(tile);
				// a new cursor per tile: the value that was handed out last belongs to the cursor of its tile
				cursor = Views.flatIterable(Views.interval(image, tile)).cursor();
				size = Intervals.numElements(tile);
				cursorIndex = -1;
				index = 0;
				return true;
			}
		}

		/** moves {@link #index} to the next valid pixel, of the current tile or of the tiles that follow */
		private void seek() {
			while (true) {
				if (cursor != null) {
					while (index < size && mask != null && mask[(int) index] == 0)
						++index;
					if (index < size)
						return;
				}
				if (!nextTile()) {
					cursor = null;
					return;
				}
			}
		}

		@Override
		public boolean hasNext() {
			return cursor != null;
		}

		@Override
		public T next() {
			if (cursor == null)
				throw new NoSuchElementException();
			cursor.jumpFwd(index - cursorIndex);
			cursorIndex = index;
			final T value = cursor.get();
			++index;
			seek();
			return value;
		}
	}
}
