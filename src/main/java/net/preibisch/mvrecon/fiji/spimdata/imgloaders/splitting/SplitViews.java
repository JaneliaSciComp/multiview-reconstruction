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
package net.preibisch.mvrecon.fiji.spimdata.imgloaders.splitting;

import java.util.Map;
import java.util.Set;

import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.Interval;

/**
 * How the views of a split dataset relate to the views of the dataset it was split from (the underlying views),
 * whichever of the three split loaders it has.
 */
public record SplitViews( Map< Integer, Integer > new2oldSetupId, Map< Integer, Interval > newSetupId2Interval, SequenceDescription underlying )
{
	/** @return null if {@code imgLoader} is no split loader */
	public static SplitViews of( final BasicImgLoader imgLoader )
	{
		if ( imgLoader instanceof SplitViewerImgLoader l )
			return new SplitViews( l.new2oldSetupId, l.newSetupId2Interval, l.oldSD );
		if ( imgLoader instanceof SplitMultiResolutionImgLoader l )
			return new SplitViews( l.new2oldSetupId, l.newSetupId2Interval, l.oldSD );
		if ( imgLoader instanceof SplitImgLoader l )
			return new SplitViews( l.new2oldSetupId, l.newSetupId2Interval, l.oldSD );
		return null;
	}

	/** @return the view {@code splitView} is a part of, null if it is no split view */
	public ViewId underlyingView( final ViewId splitView )
	{
		final Integer old = new2oldSetupId.get( splitView.getViewSetupId() );
		return old == null ? null : new ViewId( splitView.getTimePointId(), old );
	}

	public Set< ViewId > underlyingViews()
	{
		return underlying.getViewDescriptions().keySet();
	}

	/** @return the part of its underlying view that {@code splitView} is, in the underlying view's pixels */
	public Interval interval( final ViewId splitView )
	{
		return newSetupId2Interval.get( splitView.getViewSetupId() );
	}

	public Dimensions underlyingSize( final ViewId underlyingView )
	{
		return underlying.getViewSetups().get( underlyingView.getViewSetupId() ).getSize();
	}
}
