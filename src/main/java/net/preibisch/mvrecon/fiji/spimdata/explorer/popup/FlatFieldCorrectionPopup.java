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

import java.awt.Dimension;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.File;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

import javax.swing.JComponent;
import javax.swing.JMenuItem;

import fiji.util.gui.GenericDialogPlus;
import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.MultiResolutionImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.util.Pair;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.explorer.ExplorerWindow;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.flatfield.DefaultFlatfieldCorrectionWrappedImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.flatfield.FlatfieldCorrectionWrappedImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.flatfield.LazyLoadingFlatFieldCorrectionMap;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.flatfield.MultiResolutionFlatfieldCorrectionWrappedImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;

public class FlatFieldCorrectionPopup extends JMenuItem implements ExplorerWindowSetable
{

	private static final long serialVersionUID = 950277697000203629L;
	private ExplorerWindow< ? > panel;

	public FlatFieldCorrectionPopup()
	{
		super( "Flatfield Correction (experimental) ..." );
		addActionListener( new MyActionListener() );
	}

	@Override
	public JComponent setExplorerWindow( ExplorerWindow< ? > panel )
	{
		this.panel = panel;
		return this;
	}

	/**
	 * The flat-field correction cannot be set up on a dataset with sheared (stage-scanned) views: this action wraps
	 * the image loader of the dataset, which for such a dataset serves the re-indexed, zero-padded canvas and not the
	 * camera frames the bright and dark images belong to (and the wrapper is no viewer loader, so it cannot be put
	 * below the loader of the sheared views either). A flat-field correction that was set up BEFORE the views were
	 * resaved as sheared is part of the resaved pixels and needs nothing.
	 *
	 * @param data - the dataset the flat-field correction is asked for
	 * @return null if the dataset has no sheared view (the correction can be set up), otherwise the message to refuse
	 * 		with
	 */
	public static String refuseSheared( final AbstractSpimData< ? > data )
	{
		final ArrayList< Integer > sheared = new ArrayList<>();

		for ( final BasicViewSetup setup : data.getSequenceDescription().getViewSetupsOrdered() )
			if ( Shear.isSheared( setup ) )
				sheared.add( setup.getId() );

		if ( sheared.isEmpty() )
			return null;

		return "The flat-field correction cannot be set up on a dataset with sheared (stage-scanned) views (" + sheared.size() + " sheared view setup(s), e.g. view setup " + sheared.get( 0 ) +
				"): it would correct their re-indexed, zero-padded images instead of the camera frames. " +
				"Set up the flat-field correction on the original dataset BEFORE resaving it as sheared; the resave then saves the corrected pixels. Nothing was changed.";
	}

	private class MyActionListener implements ActionListener
	{

		@Override
		public void actionPerformed(ActionEvent e)
		{
			new Thread( () -> {
				SpimData2 data = null;

				if ( panel.getSpimData() instanceof SpimData2 )
					data = (SpimData2) panel.getSpimData();

				if ( data == null )
					return;

				// sheared views: refused (see refuseSheared)
				final String refusal = refuseSheared( data );

				if ( refusal != null )
				{
					IOFunctions.println( refusal );
					return;
				}

				final boolean alreadyFF = ( data.getSequenceDescription()
						.getImgLoader() instanceof FlatfieldCorrectionWrappedImgLoader< ? > );

				final ArrayList< Illumination > illums = SpimData2.getAllInstancesOfEntitySorted( data,
						data.getSequenceDescription().getViewDescriptions().keySet(), Illumination.class );
				final ArrayList< Channel > channels = SpimData2.getAllInstancesOfEntitySorted( data,
						data.getSequenceDescription().getViewDescriptions().keySet(), Channel.class );

				final GenericDialogPlus gdp = new GenericDialogPlus( "Flatfield Correction" );

				gdp.addCheckbox( "set_active", alreadyFF
						? ( (FlatfieldCorrectionWrappedImgLoader< ? >) data.getSequenceDescription().getImgLoader() )
								.isActive()
						: true );
				gdp.addCheckbox( "cache_corrected_images", alreadyFF
						? ( (FlatfieldCorrectionWrappedImgLoader< ? >) data.getSequenceDescription().getImgLoader() )
								.isCached()
						: true );

				Map< ViewId, Pair< File, File > > fileMap = null;
				if ( alreadyFF )
					fileMap = ( (LazyLoadingFlatFieldCorrectionMap< ImgLoader >) data.getSequenceDescription()
							.getImgLoader() ).getFileMap();

				for ( Channel c : channels )
					for ( Illumination ill : illums )
					{
						String bright = "";
						String dark = "";
						if ( alreadyFF )
						{
							ViewId anyViewId = data.getSequenceDescription().getViewDescriptions().values().stream()
									.filter( vd -> {
										return vd.getViewSetup().getChannel() == c
												&& vd.getViewSetup().getIllumination() == ill;
									} ).findAny().orElseGet( null );

							if ( anyViewId != null )
								if ( fileMap.containsKey( anyViewId ) )
								{
									Pair< File, File > files = fileMap.get( anyViewId );
									if ( files.getA() != null )
										bright = files.getA().getAbsolutePath();
									if ( files.getB() != null )
										dark = files.getB().getAbsolutePath();
								}
						}
						gdp.addMessage( "Channel: " + c.getName() + ", Illumination: " + ill.getName() + ":" );
						gdp.addFileField( "Bright_Image", bright );
						gdp.addFileField( "Dark_Image", dark );
					}

				gdp.showDialog();
				if ( gdp.wasCanceled() )
					return;

				final boolean activate = gdp.getNextBoolean();
				final boolean cache = gdp.getNextBoolean();

				final FlatfieldCorrectionWrappedImgLoader< ? extends ImgLoader > ffIL;
				if ( alreadyFF )
					ffIL = (FlatfieldCorrectionWrappedImgLoader< ImgLoader >) data.getSequenceDescription()
							.getImgLoader();
				else if ( data.getSequenceDescription().getImgLoader() instanceof MultiResolutionImgLoader )
					ffIL = new MultiResolutionFlatfieldCorrectionWrappedImgLoader(
							(MultiResolutionImgLoader) data.getSequenceDescription().getImgLoader(), cache );
				else
					ffIL = new DefaultFlatfieldCorrectionWrappedImgLoader( data.getSequenceDescription().getImgLoader(),
							cache );

				for ( Channel c : channels )
					for ( Illumination ill : illums )
					{
						String lightPath = gdp.getNextString();
						String darkPath = gdp.getNextString();
						File lightFile = !lightPath.equals( "" ) ? new File( lightPath ) : null;
						File darkFile = !darkPath.equals( "" ) ? new File( darkPath ) : null;

						data.getSequenceDescription().getViewDescriptions().entrySet().forEach( el -> {
							if ( el.getValue().getViewSetup().getChannel() == c
									&& el.getValue().getViewSetup().getIllumination() == ill )
							{
								ffIL.setBrightImage( el.getKey(), lightFile );
								ffIL.setDarkImage( el.getKey(), darkFile );
							}
						} );
					}

				ffIL.setActive( activate );
				ffIL.setCached( cache );

				data.getSequenceDescription().setImgLoader( ffIL );
				gdp.dispose();

				final BDVPopup bdvPop = ( panel.bdvPopup() instanceof BDVPopup ) ? (BDVPopup) panel.bdvPopup() : null;
				if ( bdvPop != null && bdvPop.bdvRunning() )
				{
					// we have to close and re-open BDV for the changed
					// ImgLoader to be recognized
					Dimension oldSize = bdvPop.getBDV().getViewerFrame().getSize();
					final Point oldLoc = bdvPop.getBDV().getViewerFrame().getLocation();
					final CountDownLatch latch = new CountDownLatch( 1 );

					final Thread closeTask = new Thread( () -> {
						bdvPop.closeBDV();
						latch.countDown();
					} );
					closeTask.start();

					try
					{
						latch.await();
					}
					catch ( InterruptedException e1 )
					{
						e1.printStackTrace();
					}

					final CountDownLatch latch2 = new CountDownLatch( 1 );
					new Thread( () -> {
						bdvPop.setBDV( BDVPopup.createBDV( panel ) );
						latch2.countDown();
					} ).start();

					try
					{
						latch2.await();
					}
					catch ( InterruptedException e1 )
					{
						e1.printStackTrace();
					}

					bdvPop.getBDV().getViewerFrame().setSize( oldSize );
					bdvPop.getBDV().getViewerFrame().setLocation( oldLoc );
				}

				panel.updateContent();

			} ).start();

//			WrapBasicImgLoader.wrapImgLoaderIfNecessary( data );
//			BigDataViewer.initSetups( data,bdv.getSetupAssignments().getConverterSetups(), (List< SourceAndConverter<?> >) (Object) bdv.getViewer().getState().getSources() );
		}
	}
}
