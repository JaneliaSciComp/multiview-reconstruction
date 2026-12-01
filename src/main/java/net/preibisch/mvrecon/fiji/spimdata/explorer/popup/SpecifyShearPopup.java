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
import java.util.List;

import javax.swing.JMenuItem;

import mpicbg.spim.data.sequence.ViewId;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.Specify_Shear;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.explorer.ExplorerWindow;
import net.preibisch.mvrecon.fiji.spimdata.explorer.FilteredAndGroupedExplorerPanel;

/**
 * "Specify Shear ..." of the ViewSetup Explorer, below "Specify Calibration ...": the shear of the stage-scanned
 * stacks of the selected views ({@link Specify_Shear}). No image is rewritten; the dataset changes in memory and the
 * explorer's Save keeps it.
 */
public class SpecifyShearPopup extends JMenuItem implements ExplorerWindowSetable
{
	private static final long serialVersionUID = -4192383717923422971L;

	ExplorerWindow< ? > panel;

	public SpecifyShearPopup()
	{
		super( "Specify Shear ..." );

		this.addActionListener( new MyActionListener() );
	}

	@Override
	public JMenuItem setExplorerWindow( final ExplorerWindow< ? > panel )
	{
		this.panel = panel;
		return this;
	}

	public class MyActionListener implements ActionListener
	{
		@Override
		public void actionPerformed( final ActionEvent e )
		{
			if ( panel == null )
			{
				IOFunctions.println( "Panel not set for " + this.getClass().getSimpleName() );
				return;
			}

			if ( !SpimData2.class.isInstance( panel.getSpimData() ) || !FilteredAndGroupedExplorerPanel.class.isInstance( panel ) )
			{
				IOFunctions.println( "Only supported for SpimData2 objects: " + this.getClass().getSimpleName() );
				return;
			}

			final List< ViewId > viewIds = ApplyTransformationPopup.getSelectedViews( panel );

			new Thread( () ->
			{
				final SpimData2 data = ( SpimData2 ) panel.getSpimData();
				final SpimData2 sheared = Specify_Shear.specify( data, viewIds );

				if ( sheared == null )
					return;

				// view setups that became sheared: a new dataset object (their size is the canvas now)
				if ( sheared != data )
					( ( FilteredAndGroupedExplorerPanel< ? > ) panel ).setSpimData( sheared );

				panel.updateContent();

				IOFunctions.println( "The shear was specified. Save the dataset to keep it." );

				// the images changed: re-open BigDataViewer if it is running
				final BDVPopup bdvPopup = ( panel.bdvPopup() instanceof BDVPopup ) ? ( BDVPopup ) panel.bdvPopup() : null;

				if ( bdvPopup != null && bdvPopup.bdvRunning() )
					bdvPopup.reStartBDV();
			} ).start();
		}
	}
}
