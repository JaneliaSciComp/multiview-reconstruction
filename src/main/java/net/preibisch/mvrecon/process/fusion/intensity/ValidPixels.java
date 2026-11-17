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

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.cache.img.CellLoader;
import net.imglib2.img.basictypeaccess.AccessFlags;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.util.ConstantUtils;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.ViewExtent;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;
import net.preibisch.mvrecon.process.validregion.ValidRegion;
import util.Lazy;

/**
 * Which pixels of a view the intensity correction may use. Everything here asks {@link ValidRegion}, in this one
 * place, so that whatever makes a pixel invalid (the zero padding of a sheared view; the mask of a view, its stored
 * mask and its box set) applies to the matching, to the thresholds and to the bleaching alike. A view all of whose
 * pixels are valid ({@link ValidRegion#isEverything()}: it is not sheared and has no mask) gives {@code null}
 * everywhere here, and the code that asked keeps its path without a mask.
 * <p>
 * The masks are those of the dataset ({@link #masksOf}); {@code null} masks mean a dataset without masks, for which
 * the valid region of a view is its footprint.
 */
final class ValidPixels {

	/** how many pixels of a valid region are read at once by {@link #values} */
	private static final int[] TILE = { 256, 256, 16 };

	/** the cells in which the valid region of a view with a mask is rendered for {@link #image} */
	private static final int[] CELL = { 64, 64, 16 };

	private ValidPixels() {}

	/**
	 * The masks of the views of a dataset.
	 *
	 * @param spimData
	 * 		the dataset
	 *
	 * @return its masks ({@code SpimData2.getViewMasks()}); {@code null} for a dataset that cannot have any (it is no
	 * 		{@code SpimData2})
	 */
	static ViewMasks masksOf(final AbstractSpimData<?> spimData) {
		return spimData instanceof SpimData2 ? ((SpimData2) spimData).getViewMasks() : null;
	}

	/**
	 * The valid region of an image of a view that was read from a pyramid level as it is (not downsampled further):
	 * where the view has data (the footprint of a sheared view) and where its mask is valid. A pixel of a coarser
	 * level is valid only if every pixel of the stored image that was averaged into it is valid.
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
	 * @param masks
	 * 		the masks of the dataset ({@link #masksOf}), {@code null} for none
	 *
	 * @return the valid region on the pixel grid of {@code image}, or {@code null} if every pixel is valid
	 *
	 * @throws IllegalStateException
	 * 		if the data of the stored mask of the view is gone or the mask does not fit the view (the message names
	 * 		the view)
	 */
	static ValidRegion of(
			final BasicViewDescription<?> vd,
			final RandomAccessibleInterval<?> image,
			final int level,
			final double[] factors,
			final AffineTransform3D levelTransform,
			final ViewMasks masks
	) {
		final DownsampleTools.Opened opened = new DownsampleTools.Opened(
				image, levelTransform, level, factors.clone(), image.dimensionsAsLongArray(), new int[image.numDimensions()]);
		final ValidRegion valid = ValidRegion.of(vd, opened, masks);
		return valid.isEverything() ? null : valid;
	}

	/**
	 * @param vd
	 * 		a view
	 * @param masks
	 * 		the masks of the dataset ({@link #masksOf}), {@code null} for none
	 *
	 * @return whether the view has a mask (a stored mask, a box set or both)
	 */
	static boolean hasMask(final BasicViewDescription<?> vd, final ViewMasks masks) {
		return masks != null && masks.hasMask(vd);
	}

	/**
	 * A valid region ({@link #of}) as an image, for code that looks it up pixel by pixel.
	 * <p>
	 * The footprint of a sheared view is computed from its shear whenever a pixel is asked for
	 * ({@link ValidRegion#mask()}). A valid region that has a mask in it is costly to ask pixel by pixel (a stored
	 * mask is read, a box set is tested box by box), so it is rendered: in cells, each when one of its pixels is
	 * asked for first, and kept while there is memory. The pixels are the same either way.
	 *
	 * @param valid
	 * 		the valid region
	 * @param masked
	 * 		whether the view has a mask ({@link #hasMask})
	 *
	 * @return the image on the interval of the valid region: 0 where a pixel is invalid, another value where it is
	 * 		valid
	 */
	static RandomAccessibleInterval<UnsignedByteType> image(final ValidRegion valid, final boolean masked) {
		if (!masked)
			return valid.mask();

		final Interval interval = valid.interval();
		final int n = interval.numDimensions();
		final long[] min = interval.minAsLongArray();
		final int[] cellSize = new int[n];
		boolean zeroMin = true;
		for (int d = 0; d < n; ++d) {
			cellSize[d] = (int) Math.max(1, Math.min(CELL[Math.min(d, CELL.length - 1)], interval.dimension(d)));
			zeroMin &= min[d] == 0;
		}

		final CellLoader<UnsignedByteType> loader = cell -> {
			final long[] cellMin = cell.minAsLongArray();
			final int[] size = new int[n];
			for (int d = 0; d < n; ++d) {
				cellMin[d] += min[d];
				size[d] = (int) cell.dimension(d);
			}
			// 1 = valid, 0 = invalid, in the flat order of the cell
			valid.read(cellMin, size, null, (byte[]) cell.getStorageArray());
		};

		final RandomAccessibleInterval<UnsignedByteType> rendered = Lazy.createImg(
				new FinalInterval(interval.dimensionsAsLongArray()), cellSize, new UnsignedByteType(), AccessFlags.setOf(), loader);
		return zeroMin ? rendered : Views.translate(rendered, min);
	}

	/**
	 * The valid region of a view at full resolution, to be asked per pixel of the box of its extent (the image box;
	 * the raw stack of a sheared view). No image is opened; of a stored mask only what is asked for is read.
	 *
	 * @param vd
	 * 		the view
	 * @param extent
	 * 		the extent of the view
	 * @param masks
	 * 		the masks of the dataset ({@link #masksOf}), {@code null} for none
	 *
	 * @return the valid pixels of the box of {@code extent}, or {@code null} if every pixel of the view is valid
	 */
	static OfBox ofBox(final BasicViewDescription<?> vd, final ViewExtent extent, final ViewMasks masks) {
		// the image of the view at full resolution: the box of the extent, for a sheared view the canvas
		final ShearGeometry shear = ShearGeometry.of(vd.getViewSetup());
		final Interval image = shear == null ? extent.box() : shear.level0().canvasBox();
		final ValidRegion valid = of(
				vd,
				Views.interval(ConstantUtils.constantRandomAccessible(new UnsignedByteType(), image.numDimensions()), image),
				0, new double[] { 1, 1, 1 }, new AffineTransform3D(), masks);
		return valid == null ? null : new OfBox(image(valid, hasMask(vd, masks)), extent);
	}

	/**
	 * The valid region of a view at full resolution, asked at the pixels of the box of its extent: a pixel of the
	 * raw stack of a sheared view is looked up at the pixel of the canvas that holds it. Thread-safe; the pixels are
	 * asked through a {@link #lookup()}, one per thread.
	 */
	static final class OfBox {

		/** the valid region on the pixels of the image of the view at full resolution: 0 = invalid */
		private final RandomAccessibleInterval<UnsignedByteType> valid;

		/** box pixel to image pixel: whole numbers, row packed; null for the identity */
		private final long[] boxToImage;

		private OfBox(final RandomAccessibleInterval<UnsignedByteType> valid, final ViewExtent extent) {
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
		 * @return a lookup of the valid pixels, for one thread
		 */
		Lookup lookup() {
			return new Lookup();
		}

		/**
		 * Asks pixels of the box of the extent one after the other. Not thread-safe.
		 */
		final class Lookup {

			private final RandomAccess<UnsignedByteType> access = valid.randomAccess();

			private final long[] position = new long[3];

			private Lookup() {}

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
				return access.setPositionAndGet(position).get() != 0;
			}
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
