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
package net.preibisch.mvrecon.process.validregion;

import net.imglib2.Interval;

/**
 * A fast answer about a block of pixels of a binary mask: whether all of them are valid, none of them is, or both
 * occur. Code that works in blocks asks this before it reads the mask pixel by pixel: a block that is entirely valid
 * is processed as if there were no mask, a block that is entirely invalid is skipped.
 *
 * <p>
 * A mask that is handed to the detections as a {@code RandomAccessible} may implement this interface in addition
 * (the mask of a {@link ValidRegion} does); a mask that does not is read pixel by pixel.
 * </p>
 */
public interface BlockValidity
{
	/**
	 * The pixels of a block of a binary mask.
	 */
	public enum Validity
	{
		/** every pixel of the block is valid */
		ALL_VALID,

		/** no pixel of the block is valid */
		ALL_INVALID,

		/** the block has valid and invalid pixels, or it is not known without reading the pixels */
		MIXED
	}

	/**
	 * @param block - a block of pixels
	 * @return {@link Validity#ALL_VALID} or {@link Validity#ALL_INVALID} only if that is certain (these answers are
	 * 		never wrong), {@link Validity#MIXED} otherwise. Whether {@link Validity#MIXED} is exact (the block does have
	 * 		both) depends on the implementation.
	 */
	Validity validity( Interval block );
}
