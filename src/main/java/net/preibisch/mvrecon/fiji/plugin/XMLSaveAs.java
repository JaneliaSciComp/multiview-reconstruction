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
package net.preibisch.mvrecon.fiji.plugin;

import java.net.URI;

import bdv.img.hdf5.Hdf5ImageLoader;
import bdv.img.n5.N5ImageLoader;
import fiji.util.gui.GenericDialogPlus;
import ij.plugin.PlugIn;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.queryXML.LoadParseQueryXML;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.WrappedImgLoaders;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPointLists;
import util.URITools;

public class XMLSaveAs implements PlugIn
{
	@Override
	public void run( String arg )
	{
		final LoadParseQueryXML result = new LoadParseQueryXML();

		if ( !result.queryXML( "Save XML as ...", "", false, false, false, false, false ) )
			return;

		final SpimData2 data = result.getData();
		final XmlIoSpimData2 io = result.getIO();

		final URI newXMLPath = saveAs( data, result.getXMLFileName() );

		if ( newXMLPath != null )
		{
			io.save( data, newXMLPath );

			IOFunctions.println( "Done." );
		}
	}

	/**
	 * @param imgLoader - the image loader of a dataset
	 * @return whether the XML of the dataset can be saved in another location than its image data: if the images are
	 * 		read from HDF5/N5/ZARR, also through the loader of sheared (stage-scanned) views
	 */
	public static boolean canSaveElsewhere( final BasicImgLoader imgLoader )
	{
		// a sheared dataset is asked as the same dataset unsheared
		final BasicImgLoader loader = WrappedImgLoaders.belowShear( imgLoader );

		return N5ImageLoader.class.isInstance( loader ) || Hdf5ImageLoader.class.isInstance( loader );
	}

	public static URI saveAs( final SpimData2 data, final String suggestedFileName )
	{
		if ( !canSaveElsewhere( data.getSequenceDescription().getImgLoader() ) )
		{
			IOFunctions.println( "Saving the XML in a different location than the image data currently only works when it is re-saved as HDF5/N5/ZARR -- Consider resaving. Stopping." );
			return null;
		}

		final GenericDialogPlus gd = new GenericDialogPlus( "Save BigStitcher project as ..." );
		gd.addFileField( "Dataset location (local or cloud)", URITools.appendName( data.getBasePathURI(), suggestedFileName), 120 );

		gd.showDialog();
		
		if ( gd.wasCanceled() )
			return null;

		final String uriString = gd.getNextString();
		final URI newXMLPath, newBasePath;

		newXMLPath = URITools.toURI( uriString );

		if ( !URITools.isKnownScheme( newXMLPath ) )
		{
			IOFunctions.println( "The scheme of the XML path you selected '" + newXMLPath + "' is unknown." );
			return null;
		}

		newBasePath = URITools.getParentURINoEx( newXMLPath );

		IOFunctions.println( "New XML: " + newXMLPath );
		IOFunctions.println( "New base path: " + newBasePath );

		data.setBasePathURI( newBasePath );

		// make sure interestpoints are saved to the new location as well
		for ( final ViewInterestPointLists vipl : data.getViewInterestPoints().getViewInterestPoints().values() )
			vipl.getHashMap().values().forEach( ipl ->
			{
				// first load
				ipl.getInterestPointsCopy();
				ipl.getCorrespondingInterestPointsCopy();

				// then set base dir (otherwise loading fails)
				ipl.setBasePath( newBasePath ); // also sets 'isModified' flags
			});

		// make sure PSF's are saved to the new location as well
		data.getPointSpreadFunctions().getPointSpreadFunctions().values().forEach( psf ->
		{
			// first load
			psf.load();

			// then set base dir (otherwise loading fails)
			psf.setBasePath( newBasePath );
		});

		LoadParseQueryXML.defaultXMLURI = newXMLPath.toString();

		return newXMLPath;
	}
}
