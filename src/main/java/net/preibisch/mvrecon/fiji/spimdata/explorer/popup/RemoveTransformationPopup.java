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
package net.preibisch.mvrecon.fiji.spimdata.explorer.popup;

import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;

import javax.swing.JMenu;
import javax.swing.JMenuItem;

import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.explorer.ExplorerWindow;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ViewCalibration;

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.sequence.ViewId;

public class RemoveTransformationPopup extends JMenu implements ExplorerWindowSetable
{
	public static final int askWhenMoreThan = 5;
	private static final long serialVersionUID = 5234649267634013390L;

	ExplorerWindow< ? > panel;

	protected static String[] types = new String[]{ "Latest/Newest Transformation", "First/Oldest Transformation" };

	public RemoveTransformationPopup()
	{
		super( "Remove Transformation" );

		final JMenuItem lastest = new JMenuItem( types[ 0 ] );
		final JMenuItem oldest = new JMenuItem( types[ 1 ] );

		lastest.addActionListener( new MyActionListener( 0 ) );
		oldest.addActionListener( new MyActionListener( 1 ) );

		this.add( lastest );
		this.add( oldest );
	}

	@Override
	public JMenuItem setExplorerWindow( final ExplorerWindow< ? > panel )
	{
		this.panel = panel;
		return this;
	}

	/**
	 * The warning for removing the first/oldest transformation of views: for a sheared (stage-scanned) view that is the
	 * calibration, and the leftover shear goes with it ({@link ViewCalibration}). The removal is not blocked.
	 *
	 * @param data - the dataset
	 * @param viewIds - the views whose oldest transformation was removed
	 * @return the warning, or null if none of the views is sheared
	 */
	public static String oldestRemovedWarning( final AbstractSpimData< ? > data, final Collection< ? extends ViewId > viewIds )
	{
		final Map< Integer, ? extends BasicViewSetup > setups = data.getSequenceDescription().getViewSetups();

		int numSheared = 0;
		BasicViewSetup example = null;

		for ( final ViewId viewId : viewIds )
		{
			final BasicViewSetup setup = setups.get( viewId.getViewSetupId() );

			if ( Shear.isSheared( setup ) )
			{
				++numSheared;

				if ( example == null )
					example = setup;
			}
		}

		return ViewCalibration.leftoverWarning( numSheared, example, "'Remove Transformation > " + types[ 1 ] + "'" );
	}

	public class MyActionListener implements ActionListener
	{
		final int index; // 0 == latest, 1 == first

		public MyActionListener( final int index )
		{
			this.index = index;
		}

		@Override
		public void actionPerformed( final ActionEvent e )
		{
			if ( panel == null )
			{
				IOFunctions.println( "Panel not set for " + this.getClass().getSimpleName() );
				return;
			}

			final ArrayList< ViewId > viewIds = new ArrayList<>();
			viewIds.addAll( ApplyTransformationPopup.getSelectedViews( panel ) );

			// filter not present ViewIds
			SpimData2.filterMissingViews( panel.getSpimData(), viewIds );

			final ViewRegistrations vr = panel.getSpimData().getViewRegistrations();
			final ArrayList< ViewId > unregistered = new ArrayList<>();
			for ( final ViewId viewId : viewIds )
			{
				final ViewRegistration v = vr.getViewRegistrations().get( viewId );

				// nothing left to remove, skip this view
				if (v.getTransformList().size() < 1)
					continue;

				if ( index == 0 )
					v.getTransformList().remove( 0 );
				else
					v.getTransformList().remove( v.getTransformList().size() - 1 );

				v.updateModel();
				unregistered.add( viewId );
			}

			// the oldest transformation is the calibration, which holds the leftover shear of a sheared view
			if ( index == 1 )
			{
				final String warning = oldestRemovedWarning( panel.getSpimData(), unregistered );

				if ( warning != null )
					IOFunctions.println( warning );
			}

			// data-tied removal: removing the latest transform undoes the most recent registration,
			// so purge register-interestpoints history entries whose views were all just un-registered.
			// the oldest transform is typically calibration, not a recorded registration, so skip it.
			if ( index == 0 && !unregistered.isEmpty() )
			{
				try
				{
					panel.getSpimData().getActionHistory().removeRegistrationsForViews( unregistered );
				}
				catch ( final Throwable ignore ) {}
			}

			panel.updateContent();
			final BasicBDVPopup p = panel.runningBdvPopup();
			if ( p != null )
				p.updateBDV();
		}
	}
}
