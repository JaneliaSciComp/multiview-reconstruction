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
package net.preibisch.mvrecon.process.interestpointdetection;

import java.util.ArrayList;
import java.util.List;

import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.util.Intervals;
import net.preibisch.mvrecon.process.validregion.ValidRegion;

/**
 * The regions of an opened image that a detection runs over, one detection call per region (the region loops of
 * {@code DoG} and {@code ScaleSpace}): the general source of the regions that the detections take, of which the regions
 * overlapping other views ({@link OverlappingRegions}) are one kind.
 *
 * <p>
 * The other kind are the <b>slabs of a view with a valid region</b>: the image of a sheared (stage-scanned) view is a
 * zero-padded canvas of which its data, the footprint of the raw stack, is a slanted band. A detection over the whole
 * canvas walks (and, in the scale space, allocates) mostly padding; the slabs of {@link ValidRegion#cover(int)} are a
 * few planes thick each and as wide as the data of their planes. Every valid pixel lies in one slab, the detections
 * look one pixel beyond a region and read the image around it, and what two neighbouring slabs both find is combined
 * ({@link OverlappingRegions#combine}), so the points are those of a detection over the whole image.
 * </p>
 */
public class DetectionRegions
{
	/**
	 * The number of planes of a slab for views with a valid region (sheared views); 0 = no slabs, such a view is detected
	 * over its whole image (or its whole overlapping regions) at once. With many planes per slab the slabs are wide
	 * (each plane is shifted against the previous one), with few the kernels reach far beyond the slab along z.
	 */
	public static int defaultSlabPlanes = 32;

	private DetectionRegions() {}

	/**
	 * @param image - the interval of the opened image of a view
	 * @param valid - the valid region of the view on that image ({@link ValidRegion#of}), may be null
	 * @param overlapping - the regions overlapping other views if the detection is restricted to them
	 * 		({@link OverlappingRegions#intervals}), null = the whole view is detected
	 * @param slabPlanes - the number of planes of a slab, 0 = no slabs
	 * @return the regions to detect in, one detection call each; null = the whole image at once. For a view without a
	 * 		valid region (or without slabs) these are the overlapping regions as they are. For a view with a valid region
	 * 		they are the slabs that cover it, cut to the overlapping regions if there are any (a slab and an overlapping
	 * 		region that do not intersect give nothing; the list is empty if no valid pixel lies in an overlapping region)
	 */
	public static List< Interval > of( final Interval image, final ValidRegion valid, final List< Interval > overlapping, final int slabPlanes )
	{
		if ( valid == null || valid.isEverything() || slabPlanes <= 0 )
			return overlapping;

		final List< Interval > slabs = valid.cover( slabPlanes );

		if ( overlapping == null )
		{
			// one slab that is the image: nothing to gain
			if ( slabs.size() == 1 && Intervals.equals( slabs.get( 0 ), image ) )
				return null;

			return slabs;
		}

		final ArrayList< Interval > regions = new ArrayList<>();

		for ( final Interval region : overlapping )
			for ( final Interval slab : slabs )
			{
				final FinalInterval both = Intervals.intersect( region, slab );

				if ( !Intervals.isEmpty( both ) )
					regions.add( both );
			}

		return regions;
	}
}
