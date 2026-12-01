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
package net.preibisch.mvrecon.fiji.plugin.resave;

import java.awt.Color;
import java.awt.Font;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.janelia.saalfeldlab.n5.Compression;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;

import bdv.export.ExportMipmapInfo;
import bdv.export.ProposeMipmaps;
import fiji.util.gui.GenericDialogPlus;
import mpicbg.spim.data.sequence.ViewSetup;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.util.GUIHelper;
import net.preibisch.mvrecon.fiji.plugin.util.PluginHelper;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.process.n5api.N5ApiTools;
import util.URITools;

public class ParametersResaveN5Api
{
	public static int defaultBlockSize = 64;
	public static int defaultBlockSizeXY = 128;

	public static boolean defaultUseSharding = true;
	public static boolean defaultPreloadComputeBlocks = true;

	public static int defaultFormat = 0; // ZARR
	public static int defaultNumThreads = Math.max( 1, Runtime.getRuntime().availableProcessors() - 1 );

	public URI xmlURI, n5URI;

	public int[] blockSizeFactor;
	public int[][] resolutions, subdivisions;
	public Map< Integer, ExportMipmapInfo > proposedMipmaps;
	public boolean useSharding = false;

	public Compression compression;
	public StorageFormat format = StorageFormat.ZARR;
	public int numCellCreatorThreads = 1;

	/**
	 * Load every compute block into memory before writing it (default). Virtual image loaders (e.g. the Bio-Formats
	 * based file-list loader) cache one plane only, so streaming re-reads every plane for every N5 block of a compute
	 * block; preloading reads each plane once but needs the memory of one compute block per thread.
	 */
	public boolean preloadComputeBlocks = true;

	/**
	 * Delete datasets of the views to re-save that already exist in the container (e.g. from an interrupted run)
	 * before writing. If false (default), the user is asked once when such datasets are found; set it to true
	 * programmatically to skip the question.
	 */
	public boolean overwriteExistingDatasets = false;

	/**
	 * True only when the parameters come from the GUI dialog ({@link #getParamtersIJ}); then, and only with a
	 * display, re-saving may ask questions (currently: whether to overwrite existing datasets). Parameters created
	 * programmatically (scripts, BigStitcher-Spark) never trigger a dialog.
	 */
	public boolean interactive = false;

	/**
	 * Sheared (stage-scanned) stacks: the nominal shear (sx, sy) per view setup id, in raw pixels of that axis per
	 * plane; raw pixel (x, y, z) belongs at (x + sx * z, y + sy * z). A view setup without an entry, or with (0, 0), is
	 * not sheared; null or empty (default) is an ordinary resave. The raw stacks are saved as they are and the new
	 * dataset serves them re-indexed, see {@link ShearResave}. A view setup that is sheared already keeps its shear
	 * (its raw stack is saved again); an entry that would change it is refused.
	 */
	public Map< Integer, double[] > shear = null;

	/**
	 * Sheared stacks: the plane spacing along the optical axis per view setup id (stage step x cos of the angle between
	 * scan direction and optical axis), in the unit of the voxel size. It becomes the z voxel size of a view setup that
	 * gets a shear in this resave; without an entry (or null, default) the z voxel size is kept.
	 */
	public Map< Integer, Double > planeSpacing = null;

	/**
	 * Sheared stacks: interest points (with correspondences and embeddings), point spread functions, bounding boxes and
	 * stitching results are not carried over for views that become sheared ({@link ShearResave#existingContent}). If
	 * such content exists, the resave is refused unless this is true (default false); with parameters from the dialog
	 * and a display the user is asked instead.
	 */
	public boolean dropExistingContent = false;

	public static URI createN5URIfromXMLURI( final URI xmlURI )
	{
		final String uriString = URITools.fromURI( xmlURI );
		return URITools.toURI( uriString.subSequence( 0, uriString.length() - 4 ) + ".n5" );
	}

	public static URI createOMEZARRURIfromXMLURI( final URI xmlURI )
	{
		final String uriString = URITools.fromURI( xmlURI );
		return URITools.toURI( uriString.subSequence( 0, uriString.length() - 4 ) + ".ome.zarr" );
	}

	public static ParametersResaveN5Api getParamtersIJ(
			final URI xmlURI,
			final Collection< ViewSetup > setupsToProcess,
			final StorageFormat format, // if null, ask for format
			final boolean askForPaths )
	{
		final URI n5URI = createN5URIfromXMLURI( xmlURI );

		return getParamtersIJ( xmlURI, n5URI, setupsToProcess, format, askForPaths );
	}

	public static ParametersResaveN5Api getParamtersIJ(
			final URI xmlURI,
			final URI n5URI,
			final Collection< ViewSetup > setupsToProcess,
			final StorageFormat format, // if null, ask for format
			final boolean askForPaths )
	{
		if ( setupsToProcess == null || setupsToProcess.isEmpty() )
		{
			IOFunctions.println( "ERROR: no view setups to process. Dataset may be empty or incorrectly detected." );
			return null;
		}

		final ParametersResaveN5Api n5params = new ParametersResaveN5Api();
		n5params.interactive = true;

		// what was proposed so far, unless view setups are sheared (stage-scanned) already: then z joins late, see ShearPyramid
		final Map< Integer, ExportMipmapInfo > perSetupExportMipmapInfo = ShearPyramid.proposeMipmaps( setupsToProcess ); //xml.getViewSetupsToProcess() );
		final int firstviewSetupId = setupsToProcess.iterator().next().getId();// xml.getData().getSequenceDescription().getViewSetupsOrdered().get( 0 ).getId();
		final ExportMipmapInfo autoMipmapSettings = perSetupExportMipmapInfo.get( firstviewSetupId );

		// block size should be bigger than hdf5, and all the same
		for ( final int[] row : autoMipmapSettings.getSubdivisions() )
		{
			Arrays.fill( row, defaultBlockSize );
			row[ 0 ] = ParametersResaveN5Api.defaultBlockSizeXY;
			if ( row.length >= 2 )
				row[ 1 ] = ParametersResaveN5Api.defaultBlockSizeXY;
		}

		// the images that are saved (for a view setup that is sheared already its raw stack, not the canvas)
		final long[] maxDimensions = N5ApiTools.rawDimensions( setupsToProcess.iterator().next() );

		setupsToProcess.forEach( viewSetup ->
		{
			final long[] dimensions = N5ApiTools.rawDimensions( viewSetup );

			for ( int d = 0; d < maxDimensions.length; ++d )
				maxDimensions[ d ] = Math.max( maxDimensions[ d ], dimensions[ d ] );
		} );

		// sheared (stage-scanned) stacks keep their shear: it is specified before the resave ("Specify Shear"), so the
		// levels that are proposed here fit it
		final long numSheared = setupsToProcess.stream().filter( vs -> Shear.isSheared( vs ) ).count();

		final int[] blockSizeFactor = new int[ maxDimensions.length ];
		Arrays.setAll( blockSizeFactor, i -> 1 );

		for ( int d = 0; d < 2; ++d )
		{
			final long dim = maxDimensions[ d ];
			final int bs = autoMipmapSettings.getSubdivisions()[ 0 ][ 0 ];

			blockSizeFactor[ d ] = (int)( dim / bs + Math.min( 1, dim%bs ) );
		}

		// we need to ask for the format first, because the parameters depend on it
		if ( format == null )
		{
			final GenericDialogPlus gdFormat = new GenericDialogPlus( "Choose Format" );

			final String[] options = N5ApiTools.exportOptions();
			gdFormat.addChoice( "Format for raw data", options, options[ defaultFormat ] );

			n5params.format = StorageFormat.values()[ defaultFormat = gdFormat.getNextChoiceIndex() ];
		}
		else
		{
			n5params.format = format;
		}

		final GenericDialogPlus gdp = new GenericDialogPlus( "Options" );

		gdp.addMessage( "N5 API saving options", new Font( Font.SANS_SERIF, Font.BOLD, 13 ) );

		// Zarr v3 sharding dialog
		if ( n5params.format == StorageFormat.ZARR ) // v3
		{
			gdp.addCheckbox( "Enable_sharding", defaultUseSharding );
			gdp.addMessage(
					"Sharding groups multiple blocks [a.k.a. chunks] into larger files, reducing the\n" +
					"number of files significantly. Recommended for large datasets (>1TB) or cloud storage.\n" +
					"Note: Shard size is a multiple of block size and defined by the compute block size factor.",
					GUIHelper.smallStatusFont );
		}

		PluginHelper.addCompression( gdp, true );

		gdp.addStringField( "Downsampling_factors", ProposeMipmaps.getArrayString( autoMipmapSettings.getExportResolutions() ), 40 );
		gdp.addStringField( "Block_size (for all images)", ProposeMipmaps.getArrayString( autoMipmapSettings.getSubdivisions() ), 40 );

		gdp.addSlider( "Compute_block_size_factor_X", 1, 128, blockSizeFactor[ 0 ] );
		gdp.addSlider( "Compute_block_size_factor_Y", 1, 128, blockSizeFactor[ 1 ] );
		gdp.addSlider( "Compute_block_size_factor_Z", 1, 128, blockSizeFactor[ 2 ] );
		gdp.addMessage(
				"Defines how many blocks are written at once; e.g. for 4,4,1 & blockSize 128,128,64 threads write 512,512,64 chunks (optionally as shards).\n" +
				"For optimal performance, the size in XY is as large as each XY plane, as usually entire planes must be read.", GUIHelper.smallStatusFont );
		gdp.addMessage( "Max dimensions of the images that will be re-saved: " + Arrays.toString( maxDimensions ), GUIHelper.smallStatusFont, Color.red );
		gdp.addNumericField( "Number_of_threads (CPUs:" + Runtime.getRuntime().availableProcessors() + ")", defaultNumThreads, 0 );

		// memory needed to preload one compute block with the default values above (16 bit assumed; the exact numbers are printed when re-saving starts)
		long computeBlockPixels = 1;
		for ( int d = 0; d < maxDimensions.length; ++d )
			computeBlockPixels *= Math.min( maxDimensions[ d ], (long)autoMipmapSettings.getSubdivisions()[ 0 ][ d ] * blockSizeFactor[ d ] );
		final long computeBlockBytes = computeBlockPixels * 2;

		gdp.addCheckbox( "Preload_compute_blocks_into_memory", defaultPreloadComputeBlocks );
		gdp.addMessage(
				"Reads every image plane exactly once, but needs the memory of one compute block (block size x compute block size factor)\n" +
				"per thread: with the values above about " + memoryString( computeBlockBytes ) + " per thread at 16 bit, " + memoryString( computeBlockBytes * defaultNumThreads ) + " for " + defaultNumThreads + " threads\n" +
				"(max heap " + memoryString( Runtime.getRuntime().maxMemory() ) + "). Lower the compute block size factor or the number of threads to save memory.\n" +
				"Turn off only for in-memory or well-cached image loaders: with virtual loaders (e.g. the Bio-Formats based file list)\n" +
				"streaming re-reads every plane for every block and is extremely slow.", GUIHelper.smallStatusFont );

		if ( numSheared > 0 )
			gdp.addMessage(
					numSheared + " of the " + setupsToProcess.size() + " view setups are sheared (stage-scanned): their raw stacks are saved as they are and their shear is kept.\n" +
					"z is downsampled later than x and y, so that no level averages planes that are more than half a pixel apart; factors that are entered are checked.", GUIHelper.smallStatusFont );

		if ( askForPaths )
		{
			gdp.addMessage( "" );
			gdp.addDirectoryField( "XML_path", URITools.fromURI( xmlURI ), 65 );
			gdp.addDirectoryField( "Dataset_path", URITools.fromURI( n5URI ), 65 );
		}

		gdp.showDialog();

		if (gdp.wasCanceled())
			return null;

		// Zarr v3 sharding dialog
		if ( n5params.format == StorageFormat.ZARR ) // v3
			n5params.useSharding = defaultUseSharding = gdp.getNextBoolean();
		else
			n5params.useSharding = false;

		n5params.compression = PluginHelper.parseCompression( gdp );

		final String subsampling = gdp.getNextString();
		final String chunkSizes = gdp.getNextString();

		final int blockSizeFactorX = Math.max( 1, (int)Math.round( gdp.getNextNumber() ) );
		final int blockSizeFactorY = Math.max( 1, (int)Math.round( gdp.getNextNumber() ) );
		final int blockSizeFactorZ = Math.max( 1, (int)Math.round( gdp.getNextNumber() ) );

		n5params.blockSizeFactor = new int[] { blockSizeFactorX, blockSizeFactorY, blockSizeFactorZ };
		n5params.numCellCreatorThreads = defaultNumThreads = Math.max( 1, (int)Math.round( gdp.getNextNumber() ) );
		n5params.preloadComputeBlocks = defaultPreloadComputeBlocks = gdp.getNextBoolean();

		if ( askForPaths )
		{
			n5params.xmlURI = URITools.toURI( gdp.getNextString() );
			n5params.n5URI = URITools.toURI( gdp.getNextString() );

			IOFunctions.println( "XML & metadata path: " + n5params.xmlURI );
			IOFunctions.println( "Image data path: " + n5params.n5URI );
		}
		else
		{
			n5params.xmlURI = xmlURI;
			n5params.n5URI = n5URI;
		}

		n5params.resolutions = PluginHelper.parseResolutionsString( subsampling );
		n5params.subdivisions = PluginHelper.parseResolutionsString( chunkSizes );

		if ( n5params.resolutions.length == 0 )
		{
			IOFunctions.println( "Cannot parse downsampling factors " + subsampling );
			return null;
		}

		if ( n5params.subdivisions.length == 0 )
		{
			IOFunctions.println( "Cannot parse block sizes " + chunkSizes );
			return null;
		}
		else if ( n5params.resolutions.length != n5params.subdivisions.length )
		{
			IOFunctions.println( "downsampling factors and block sizes must have the same number of elements" );
			return null;
		}

		// sheared (stage-scanned) stacks: no level may average planes that are more than half a pixel apart
		final String levelError = ShearPyramid.check( n5params.resolutions, setupsToProcess );

		if ( levelError != null )
		{
			IOFunctions.println( "ERROR: " + levelError );
			return null;
		}

		n5params.proposedMipmaps = createProposedMipMaps(
				n5params.resolutions,
				n5params.subdivisions,
				setupsToProcess.stream().map( vs -> vs.getId() ).collect( Collectors.toList() ) );

		return n5params;
	}

	public static String memoryString( final long bytes )
	{
		if ( bytes >= 1024l * 1024l * 1024l )
			return String.format( "%.1f GB", bytes / ( 1024.0 * 1024.0 * 1024.0 ) );
		else
			return String.format( "%.0f MB", bytes / ( 1024.0 * 1024.0 ) );
	}

	public static Map< Integer, ExportMipmapInfo > createProposedMipMaps(
			final int[][] resolutions,
			final int[][] subdivisions,
			final Collection< Integer > setupIds )
	{
		final Map< Integer, ExportMipmapInfo > proposedMipmaps = new HashMap<>();

		final ExportMipmapInfo mipmapInfo = new ExportMipmapInfo( resolutions, subdivisions );
		for ( final int setupId : setupIds )
			proposedMipmaps.put( setupId, mipmapInfo );

		return proposedMipmaps;
	}
}
