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

import java.util.Collection;
import java.util.List;
import java.util.Map;

import ij.gui.GenericDialog;
import ij.plugin.PlugIn;
import mpicbg.spim.data.sequence.ViewId;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.queryXML.LoadParseQueryXML;
import net.preibisch.mvrecon.fiji.plugin.util.GUIHelper;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskStore;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskTools;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask.Plane;

/**
 * Imports masks that were made elsewhere (OME-Zarr images or Zarr arrays, 3D or 2D) and assigns them to views: one
 * mask for all selected views, one per channel, or one per view by a pattern of paths. A thin dialog on
 * {@link MaskTools#importMasks}: every mask is copied into {@code masks.zarr} next to the XML with every value that
 * is not 0 as 255 and with coarser levels made with AND, unless it lies there already and is conforming. From the
 * menu the dataset is saved afterwards; from the explorer it is saved with the explorer's Save.
 * <p>
 * Macro keys (after those of the dataset selection): {@code mask_path, assign, mask_is, downsampling_of_the_mask_in_x},
 * {@code ..._in_y}, {@code ..._in_z}; e.g. {@code mask_path=/data/masks/tissue_ch{c}.zarr assign=[One mask per channel]
 * mask_is=3D downsampling_of_the_mask_in_x=4 downsampling_of_the_mask_in_y=4 downsampling_of_the_mask_in_z=1}. The
 * texts of the choices are what macros record, so they are short and say nothing that may change.
 */
public class Import_Masks implements PlugIn
{
	/** one path; a path with {c}; a path with {t}, {s}, {c}, {a}, {i}, {x} */
	public static final String[] assignChoices = new String[] {
			"One mask for all selected views",
			"One mask per channel",
			"One mask per view" };

	/** automatic: 3D, or 2D by the names of its axes; a 2D mask is constant along its third axis */
	public static final String[] planeChoices = new String[] {
			"Automatic",
			"3D",
			"2D in XY",
			"2D in XZ",
			"2D in YZ" };

	public static String defaultPath = "";
	public static int defaultAssign = 0;
	public static int defaultPlane = 0;
	public static long[] defaultDownsampling = new long[] { 1, 1, 1 };

	@Override
	public void run( final String arg )
	{
		final LoadParseQueryXML result = new LoadParseQueryXML();

		if ( !result.queryXML( "importing masks", true, true, true, true, true ) )
			return;

		final SpimData2 data = result.getData();
		final List< ViewId > views = SpimData2.getAllViewIdsSorted( data, result.getViewSetupsToProcess(), result.getTimePointsToProcess() );

		if ( importMasks( data, views ) )
			new XmlIoSpimData2().saveWithFilename( data, result.getXMLFileName() );
	}

	/**
	 * Asks which masks to import and imports them. The dataset is changed in memory, it is not saved.
	 *
	 * @param data - the dataset
	 * @param views - the views that get masks (views that are not present are left out)
	 * @return whether masks were imported
	 */
	public static boolean importMasks( final SpimData2 data, final List< ViewId > views )
	{
		SpimData2.filterMissingViews( data, views );

		if ( views.isEmpty() )
		{
			IOFunctions.println( "No views selected, no masks to import." );
			return false;
		}

		final GenericDialog gd = new GenericDialog( "Import masks (OME-Zarr)" );

		gd.addDirectoryField( "Mask_path (OME-Zarr)", defaultPath, 60 );
		gd.addChoice( "Assign", assignChoices, assignChoices[ defaultAssign ] );
		gd.addChoice( "Mask_is", planeChoices, planeChoices[ defaultPlane ] );
		gd.addNumericField( "Downsampling_of_the_mask_in_X", defaultDownsampling[ 0 ], 0 );
		gd.addNumericField( "Downsampling_of_the_mask_in_Y", defaultDownsampling[ 1 ], 0 );
		gd.addNumericField( "Downsampling_of_the_mask_in_Z", defaultDownsampling[ 2 ], 0 );
		gd.addMessage(
				"A mask is an OME-Zarr image or a Zarr array of the size of the stored image of its view(s) (the raw stack), or of that size\n"
				+ "divided by the downsampling; 0 = invalid, anything else = valid. A 2D mask is constant along its third axis\n"
				+ "('Automatic' takes a mask as 3D, or as 2D in the plane that the names of its two axes say).\n"
				+ "The path is a Zarr container, or a group in one (/data/all.zarr/tissue). For one mask per channel or per view it is a\n"
				+ "pattern: {c} channel id, {t} timepoint id, {s} view setup id, {a} angle id, {i} illumination id, {x} tile id; {ccc} pads with zeros.\n"
				+ "Every mask is copied into " + MaskStore.CONTAINER + " next to the XML (unless it lies there already as a mask written by this software).\n"
				+ "A view has one mask: a stored mask the selected views have is replaced, their boxes are kept.",
				GUIHelper.smallStatusFont );

		gd.showDialog();

		if ( gd.wasCanceled() )
			return false;

		final String path = defaultPath = gd.getNextString().trim();
		final int assign = defaultAssign = gd.getNextChoiceIndex();
		final int plane = defaultPlane = gd.getNextChoiceIndex();
		final long[] downsampling = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
			downsampling[ d ] = Math.round( gd.getNextNumber() );

		defaultDownsampling = downsampling.clone();

		return importMasks( data, views, path, assign, plane( plane ), downsampling );
	}

	/**
	 * @param choice - an index of {@link #planeChoices}
	 * @return null for automatic, otherwise the plane
	 */
	public static Plane plane( final int choice )
	{
		switch ( choice )
		{
		case 1: return Plane.XYZ;
		case 2: return Plane.XY;
		case 3: return Plane.XZ;
		case 4: return Plane.YZ;
		default: return null;
		}
	}

	/**
	 * Whether a path fits the way the masks are to be assigned.
	 *
	 * @param path - the path of the mask, or a pattern
	 * @param assign - an index of {@link #assignChoices}: 0 = one mask for all views, 1 = one per channel, 2 = one per view
	 * @return null if it does, otherwise what is wrong
	 */
	public static String checkPath( final String path, final int assign )
	{
		if ( path == null || path.trim().isEmpty() )
			return "No path of a mask was given.";

		final boolean placeholders = path.matches( ".*\\{(t+|s+|c+|a+|i+|x+)\\}.*" );
		final boolean channel = path.matches( ".*\\{c+\\}.*" );
		final boolean others = path.matches( ".*\\{(t+|s+|a+|i+|x+)\\}.*" );

		if ( assign == 0 && placeholders )
			return "'" + path + "' is a pattern, but one mask for all selected views was asked for. Give the path of one mask, or choose one mask per channel or per view.";

		if ( assign == 1 && ( !channel || others ) )
			return "One mask per channel needs a path with {c} (the id of the channel) and no other placeholder, e.g. /data/masks/tissue_ch{c}.zarr; got '" + path + "'.";

		if ( assign == 2 && !placeholders )
			return "One mask per view needs a path with placeholders ({t} timepoint id, {s} view setup id, {c}, {a}, {i}, {x}), e.g. /data/masks/tp{t}_setup{s}.zarr; got '" + path + "'.";

		return null;
	}

	/**
	 * Imports masks without a dialog; what cannot be imported is logged. See {@link MaskTools#importMasks}.
	 *
	 * @param data - the dataset; it is changed in memory and not saved
	 * @param views - the views that get masks
	 * @param path - the path of the mask, or a pattern of paths
	 * @param assign - an index of {@link #assignChoices}: 0 = one mask for all views, 1 = one per channel, 2 = one per view
	 * @param plane - {@link Plane#XYZ} for 3D masks, the plane of 2D masks; null to take it from each mask
	 * @param downsampling - the downsampling (x, y, z) of the stored image the masks are defined at; null for full resolution
	 * @return whether the masks were imported
	 */
	public static boolean importMasks( final SpimData2 data, final Collection< ? extends ViewId > views, final String path, final int assign, final Plane plane, final long[] downsampling )
	{
		final String wrong = checkPath( path, assign );

		if ( wrong != null )
		{
			IOFunctions.println( wrong );
			return false;
		}

		try
		{
			final Map< String, StoredMask > imported = MaskTools.importMasks( data, views, path, plane, downsampling );

			IOFunctions.println( "Imported " + imported.size() + " mask(s) for " + views.size() + " view(s). Save the dataset to keep the assignment." );

			return true;
		}
		catch ( final IllegalArgumentException | IllegalStateException e )
		{
			IOFunctions.println( "Could not import the mask(s): " + e.getMessage() );
			return false;
		}
	}
}
