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

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;

import mpicbg.spim.data.sequence.ViewId;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.Import_Masks;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.fiji.spimdata.explorer.ExplorerWindow;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskTools;

/**
 * The masks of the selected views in the ViewSetup Explorer: a defined bounding box is added to them as an additive
 * or as a subtractive box (in world coordinates as the views are registered now, see {@link MaskTools#addWorldBox}),
 * masks made elsewhere are imported ({@link Import_Masks}), the masks are listed in the log, or removed. Everything
 * changes the dataset in memory; the explorer's Save writes it.
 */
public class MasksPopup extends JMenu implements ExplorerWindowSetable
{
	private static final long serialVersionUID = -2731837469243918753L;

	ExplorerWindow< ? > panel = null;

	public MasksPopup()
	{
		super( "Masks" );

		final JMenu additive = new JMenu( "Add bounding box as additive box (valid inside)" );
		final JMenu subtractive = new JMenu( "Add bounding box as subtractive box (invalid inside)" );
		final JMenuItem importMasks = new JMenuItem( "Import masks (OME-Zarr) ..." );
		final JMenuItem list = new JMenuItem( "List masks of selected views" );
		final JMenuItem remove = new JMenuItem( "Remove masks of selected views" );

		additive.addMenuListener( new BoundingBoxes( additive, true ) );
		subtractive.addMenuListener( new BoundingBoxes( subtractive, false ) );

		importMasks.addActionListener( e -> run( ( data, views ) -> Import_Masks.importMasks( data, views ) ) );

		list.addActionListener( e -> run( ( data, views ) ->
		{
			final List< String > lines = MaskTools.describe( data, views );

			if ( lines.isEmpty() )
				IOFunctions.println( "None of the " + views.size() + " selected view(s) has a mask." );
			else
				lines.forEach( line -> IOFunctions.println( "Mask of " + line ) );
		} ) );

		remove.addActionListener( e -> run( ( data, views ) ->
			IOFunctions.println( "Removed the masks of " + MaskTools.removeMasks( data, views ) + " of the " + views.size() + " selected view(s) (stored masks stay in masks.zarr). Save the dataset to keep the change." ) ) );

		this.add( additive );
		this.add( subtractive );
		this.add( importMasks );
		this.add( list );
		this.add( remove );
	}

	@Override
	public JComponent setExplorerWindow( final ExplorerWindow< ? > panel )
	{
		this.panel = panel;
		return this;
	}

	private interface Action
	{
		void run( SpimData2 data, List< ViewId > views );
	}

	/** runs an action on the selected views that are present, in a new thread */
	private void run( final Action action )
	{
		if ( panel == null )
		{
			IOFunctions.println( "Panel not set for " + this.getClass().getSimpleName() );
			return;
		}

		if ( !SpimData2.class.isInstance( panel.getSpimData() ) )
		{
			IOFunctions.println( "Only supported for SpimData2 objects: " + this.getClass().getSimpleName() );
			return;
		}

		final ArrayList< ViewId > views = new ArrayList<>();
		views.addAll( ApplyTransformationPopup.getSelectedViews( panel ) );

		new Thread( () ->
		{
			try
			{
				action.run( ( SpimData2 ) panel.getSpimData(), views );
			}
			catch ( final RuntimeException e )
			{
				IOFunctions.println( "Could not change the masks: " + e.getMessage() );
			}
		} ).start();
	}

	/** fills a menu with the bounding boxes that are defined when it opens */
	private class BoundingBoxes implements MenuListener
	{
		final JMenu menu;
		final boolean additive;

		BoundingBoxes( final JMenu menu, final boolean additive )
		{
			this.menu = menu;
			this.additive = additive;
		}

		@Override
		public void menuSelected( final MenuEvent e )
		{
			menu.removeAll();

			if ( panel == null || !SpimData2.class.isInstance( panel.getSpimData() ) )
				return;

			final List< BoundingBox > boxes = ( ( SpimData2 ) panel.getSpimData() ).getBoundingBoxes().getBoundingBoxes();

			if ( boxes == null || boxes.isEmpty() )
			{
				final JMenuItem item = new JMenuItem( "No bounding box defined (Define Bounding Box ...)" );
				item.setForeground( Color.GRAY );
				menu.add( item );
				return;
			}

			for ( final BoundingBox box : boxes )
			{
				final JMenuItem item = new JMenuItem( box.getTitle() + " [" + box.dimension( 0 ) + "x" + box.dimension( 1 ) + "x" + box.dimension( 2 ) + "px]" );

				item.addActionListener( a -> run( ( data, views ) ->
				{
					MaskTools.addWorldBox( data, views, box, additive );

					IOFunctions.println( "Added the bounding box '" + box.getTitle() + "' as " + ( additive ? "an additive" : "a subtractive" ) + " box to the masks of " + views.size()
							+ " view(s), as they are registered now. Save the dataset to keep the change." );
				} ) );

				menu.add( item );
			}
		}

		@Override
		public void menuDeselected( final MenuEvent e ) {}

		@Override
		public void menuCanceled( final MenuEvent e ) {}
	}
}
