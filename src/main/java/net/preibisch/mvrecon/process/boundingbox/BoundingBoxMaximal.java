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
package net.preibisch.mvrecon.process.boundingbox;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.AbstractSequenceDescription;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.FinalRealInterval;
import net.imglib2.RealInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.ViewExtent;
import net.preibisch.mvrecon.fiji.spimdata.ViewSetupUtils;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

/**
 * The bounding box around all views: the box around the corners of their extents ({@link ViewExtent}) in world
 * coordinates. The extent of an ordinary view is its image box; the extent of a sheared view is its footprint (the raw
 * stack, placed by the integer shear), not the canvas box that is its image size.
 */
public class BoundingBoxMaximal implements BoundingBoxEstimation
{
	final Collection< ViewId > views;
	public final HashMap< ViewId, Dimensions > dimensions;
	final HashMap< ViewId, AffineTransform3D > registrations;

	/** the extents of the views, which this bounding box is the box around (made from a dataset: the footprints of its sheared views) */
	final HashMap< ViewId, ViewExtent > extents;

	public static boolean ignoreMissingViews = false;

	public BoundingBoxMaximal(
			final Collection< ? extends ViewId > views,
			final AbstractSpimData< ? extends AbstractSequenceDescription< ?, ?, ? extends ImgLoader > > data )
	{
		this.views = new ArrayList<>();
		this.dimensions = new HashMap<>();
		this.registrations = new HashMap<>();
		this.extents = new HashMap<>();

		this.views.addAll( views );

		if ( !ignoreMissingViews )
			SpimData2.filterMissingViews( data, this.views );

		for ( final ViewId viewId : this.views )
		{
			final BasicViewDescription< ? > vd = data.getSequenceDescription().getViewDescriptions().get( viewId );
			dimensions.put( viewId, ViewSetupUtils.getSizeOrLoad( vd.getViewSetup(), vd.getTimePoint(), data.getSequenceDescription().getImgLoader() ) );

			// the image box, for a sheared view the raw stack and the integer shear
			extents.put( viewId, ViewExtent.of( vd.getViewSetup(), dimensions.get( viewId ) ) );

			data.getViewRegistrations().getViewRegistration( vd ).updateModel();
			registrations.put( viewId, data.getViewRegistrations().getViewRegistration( vd ).getModel() );
		}
	}

	/**
	 * The bounding box around image boxes of the given sizes. The view setups are not known here, so a sheared view
	 * would be taken with its canvas box; use {@link #BoundingBoxMaximal(Collection, AbstractSpimData)} or
	 * {@link #computeMaxBoundingBox} with the extents of the views for a dataset that has sheared views.
	 */
	public BoundingBoxMaximal(
			final Collection< ? extends ViewId > views,
			final HashMap< ? extends ViewId, Dimensions > dimensions,
			final HashMap< ? extends ViewId, AffineTransform3D > registrations )
	{
		this.dimensions = new HashMap<>();
		this.dimensions.putAll( dimensions );

		this.registrations = new HashMap<>();
		this.registrations.putAll( registrations );

		this.views = new ArrayList<>();
		this.views.addAll( views );

		this.extents = new HashMap<>();
		for ( final Map.Entry< ViewId, Dimensions > entry : this.dimensions.entrySet() )
			if ( entry.getValue() != null )
				this.extents.put( entry.getKey(), ViewExtent.of( entry.getValue() ) );
	}

	@Override
	public BoundingBox estimate( final String title )
	{
		final double[] minBB = new double[ 3 ];
		final double[] maxBB = new double[ 3 ];

		for ( int d = 0; d < minBB.length; ++d )
		{
			minBB[ d ] = Double.MAX_VALUE;
			maxBB[ d ] = -Double.MAX_VALUE;
		}

		computeMaxBoundingBox( views, extents, registrations, minBB, maxBB );

		final BoundingBox maxsized = new BoundingBox( title, approximateLowerBound( minBB ), approximateUpperBound( maxBB ) );

		return maxsized;
	}

	public static int[] approximateLowerBound( final double[] min )
	{
		final int[] lowerBound = new int[ min.length ];

		for ( int d = 0; d < min.length; ++d )
			lowerBound[ d ] = (int)Math.round( Math.floor( min[ d ] ) );

		return lowerBound;
	}

	public static int[] approximateUpperBound( final double[] max )
	{
		final int[] upperBound = new int[ max.length ];

		for ( int d = 0; d < max.length; ++d )
			upperBound[ d ] = (int)Math.round( Math.ceil( max[ d ] ) );

		return upperBound;
	}

	/**
	 * The box around the extents of the views in world coordinates: around the corners of the image box of an ordinary
	 * view, around the corners of the footprint of a sheared view.
	 *
	 * @param viewIds - view ids to process
	 * @param extents - map vid to the extent of the view ({@link ViewExtent#of(mpicbg.spim.data.generic.sequence.BasicViewSetup)})
	 * @param registrations - map vid to registrations
	 * @param minBB - lower bounds to fill
	 * @param maxBB - upper bounds to fill
	 */
	public static void computeMaxBoundingBox(
			final Collection< ViewId > viewIds,
			final Map< ViewId, ViewExtent > extents,
			final Map< ViewId, AffineTransform3D > registrations,
			final double[] minBB, final double[] maxBB )
	{
		for ( int d = 0; d < minBB.length; ++d )
		{
			minBB[ d ] = Double.MAX_VALUE;
			maxBB[ d ] = -Double.MAX_VALUE;
		}

		for ( final ViewId viewId : viewIds )
		{
			final ViewExtent extent = extents.get( viewId );

			if ( extent == null )
			{
				IOFunctions.println( "ERROR: ViewID"  + Group.pvid( viewId ) + " is not present in dimensions for MaximumBoundingBox.computeMaxBoundingBox()" );
				continue;
			}

			if ( !registrations.containsKey( viewId ) )
			{
				IOFunctions.println( "ERROR: ViewID"  + Group.pvid( viewId ) + " is not present in registrations for MaximumBoundingBox.computeMaxBoundingBox()" );
				continue;
			}

			final RealInterval interval = extent.boundingBox( registrations.get( viewId ) );

			for ( int d = 0; d < minBB.length; ++d )
			{
				minBB[ d ] = Math.min( minBB[ d ], interval.realMin( d ) );
				maxBB[ d ] = Math.max( maxBB[ d ], interval.realMax( d ) );
			}
		}
	}

	/**
	 * The box around image boxes of the given sizes, see {@link #computeMaxBoundingBox} for the extents of views.
	 *
	 * @param viewIds - view ids to process
	 * @param dimensions - map vid to dimensions
	 * @param registrations - map vid to registrations
	 * @param minBB - lower bounds to fill
	 * @param maxBB - upper bounds to fill
	 */
	public static void computeMaxBoundingBoxDimensions(
			final Collection< ViewId > viewIds,
			final HashMap< ViewId, Dimensions > dimensions,
			final HashMap< ViewId, AffineTransform3D > registrations,
			final double[] minBB, final double[] maxBB )
	{
		for ( int d = 0; d < minBB.length; ++d )
		{
			minBB[ d ] = Double.MAX_VALUE;
			maxBB[ d ] = -Double.MAX_VALUE;
		}

		for ( final ViewId viewId : viewIds )
		{
			if ( !dimensions.containsKey( viewId ) )
			{
				IOFunctions.println( "ERROR: ViewID"  + Group.pvid( viewId ) + " is not present in dimensions for MaximumBoundingBox.computeMaxBoundingBoxDimensions()" );
				continue;
			}

			if ( !registrations.containsKey( viewId ) )
			{
				IOFunctions.println( "ERROR: ViewID"  + Group.pvid( viewId ) + " is not present in registrations for MaximumBoundingBox.computeMaxBoundingBoxDimensions()" );
				continue;
			}

			final Dimensions size = dimensions.get( viewId );
			final double[] min = new double[]{ 0, 0, 0 };
			final double[] max = new double[]{
					size.dimension( 0 ) - 1,
					size.dimension( 1 ) - 1,
					size.dimension( 2 ) - 1 };

			final FinalRealInterval interval = registrations.get( viewId ).estimateBounds( new FinalRealInterval( min, max ) );
			
			for ( int d = 0; d < minBB.length; ++d )
			{
				minBB[ d ] = Math.min( minBB[ d ], interval.realMin( d ) );
				maxBB[ d ] = Math.max( maxBB[ d ], interval.realMax( d ) );
			}
		}
	}
}
