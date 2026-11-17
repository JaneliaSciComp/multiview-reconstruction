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

	public static String[] shearChoices = new String[] { "Not sheared", "Shear in pixels per plane ...", "Stage step and angle ..." };
	public static String[] shearAxisChoices = new String[] { "x", "y" };

	public static boolean defaultShearPerAngle = false;
	public static double defaultShearX = 0, defaultShearY = 0, defaultPlaneSpacing = 0;
	public static double defaultStageStep = 1, defaultScanAngle = 45;
	public static int defaultShearAxis = 0;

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

		// sheared (stage-scanned) stacks: the view setups that can get a shear in this resave, those that have one keep it
		final List< ViewSetup > shearable = setupsToProcess.stream().filter( vs -> !Shear.isSheared( vs ) ).sorted().collect( Collectors.toList() );
		final boolean multipleAngles = shearable.stream().map( vs -> vs.getAngle().getId() ).distinct().count() > 1;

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

		if ( !shearable.isEmpty() )
		{
			gdp.addMessage( "" );
			gdp.addChoice( "Sheared_stacks (stage scan)", shearChoices, shearChoices[ 0 ] );

			if ( multipleAngles )
				gdp.addCheckbox( "Enter_shear_per_angle", defaultShearPerAngle );

			gdp.addMessage(
					"Stage-scanned stacks are saved as they are. The new dataset shifts every plane by a whole number of pixels when it is loaded\n" +
					"and keeps the small rest of the shear in the calibration. z is downsampled later than x and y: the downsampling factors proposed\n" +
					"above are replaced by a proposal for sheared stacks, factors that are entered are checked.\n" +
					"Interest points, PSFs, bounding boxes and stitching results of the sheared views are not carried over.", GUIHelper.smallStatusFont );
		}

		if ( shearable.size() < setupsToProcess.size() )
			gdp.addMessage(
					( setupsToProcess.size() - shearable.size() ) + " of the " + setupsToProcess.size() + " view setups are sheared (stage-scanned) already: " +
					"their raw stacks are saved again and their shear is kept.", GUIHelper.smallStatusFont );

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

		// not remembered: a later run (or a macro that does not mention it) must not shear by accident
		final int shearMode = shearable.isEmpty() ? 0 : gdp.getNextChoiceIndex();
		final boolean shearPerAngle = !shearable.isEmpty() && multipleAngles ? defaultShearPerAngle = gdp.getNextBoolean() : false;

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

		// sheared (stage-scanned) stacks: the shear of the view setups, and resolution levels that fit it
		if ( shearMode != 0 && !queryShear( n5params, shearable, shearMode, shearPerAngle ) )
			return null;

		final String levels = shearedLevels( n5params, setupsToProcess, subsampling.equals( ProposeMipmaps.getArrayString( autoMipmapSettings.getExportResolutions() ) ) );

		if ( levels != null )
		{
			IOFunctions.println( levels );

			if ( levels.startsWith( "ERROR" ) )
				return null;
		}

		if ( n5params.shear != null && !n5params.shear.isEmpty() && !confirmShear( n5params, shearable ) )
			return null;

		n5params.proposedMipmaps = createProposedMipMaps(
				n5params.resolutions,
				n5params.subdivisions,
				setupsToProcess.stream().map( vs -> vs.getId() ).collect( Collectors.toList() ) );

		return n5params;
	}

	/**
	 * Asks for the shear of the stage-scanned stacks (second dialog of {@link #getParamtersIJ}) and enters it into the
	 * parameters ({@link #shear}, {@link #planeSpacing}); the values are entered once for all view setups, or once per
	 * angle. All logic is in {@link ShearResave#putShear} and {@link ShearResave#putStageScan}.
	 *
	 * @param n5params - the parameters to fill
	 * @param shearable - the view setups that can get a shear (those that are resaved and not sheared yet), ordered
	 * @param shearMode - 1 = the shear is entered in pixels per plane, 2 = as stage step and angle (the shear then
	 * 		follows from the pixel size of each view setup)
	 * @param perAngle - whether the values are entered per angle instead of once for all view setups
	 * @return false if the dialog was cancelled or the values cannot be used
	 */
	public static boolean queryShear( final ParametersResaveN5Api n5params, final List< ViewSetup > shearable, final int shearMode, final boolean perAngle )
	{
		// the groups of view setups the values are entered for, with the suffix of their dialog fields (macro keys)
		final LinkedHashMap< String, List< ViewSetup > > groups = new LinkedHashMap<>();

		if ( perAngle )
		{
			final boolean uniqueNames =
					shearable.stream().map( vs -> key( vs.getAngle().getName() ) ).distinct().count() == shearable.stream().map( vs -> vs.getAngle().getId() ).distinct().count();

			for ( final ViewSetup vs : shearable )
				groups.computeIfAbsent( "_angle_" + ( uniqueNames ? key( vs.getAngle().getName() ) : "id" + vs.getAngle().getId() ), k -> new ArrayList<>() ).add( vs );
		}
		else
		{
			groups.put( "", shearable );
		}

		final String unit = shearable.get( 0 ).hasVoxelSize() ? shearable.get( 0 ).getVoxelSize().unit() : "unit of the voxel size";

		final GenericDialogPlus gd = new GenericDialogPlus( "Shear of the stage-scanned stacks" );

		for ( final Map.Entry< String, List< ViewSetup > > group : groups.entrySet() )
		{
			final String suffix = group.getKey();

			if ( perAngle )
				gd.addMessage( "Angle " + group.getValue().get( 0 ).getAngle().getName() + " (" + group.getValue().size() + " view setups)", new Font( Font.SANS_SERIF, Font.BOLD, 13 ) );

			if ( shearMode == 1 )
			{
				gd.addNumericField( "Shear_X" + suffix + " (pixels per plane)", defaultShearX, 4 );
				gd.addNumericField( "Shear_Y" + suffix + " (pixels per plane)", defaultShearY, 4 );
				gd.addNumericField( "Plane_spacing" + suffix + " (new z voxel size in " + unit + ", 0 = keep)", defaultPlaneSpacing, 4 );
			}
			else
			{
				gd.addNumericField( "Stage_step" + suffix + " (between two planes, in " + unit + ")", defaultStageStep, 4 );
				gd.addNumericField( "Scan_angle" + suffix + " (degrees between scan direction and optical axis)", defaultScanAngle, 3 );
				gd.addChoice( "Shear_along" + suffix, shearAxisChoices, shearAxisChoices[ defaultShearAxis ] );
			}
		}

		gd.addMessage(
				"The shear says where a pixel belongs: raw pixel (x, y, z) at x + shear x z (the same for y). A structure that stands still moves by\n" +
				"-shear pixels from plane to plane in the raw stack; a negative shear (or stage step) is for the opposite scan direction.\n" +
				( shearMode == 1
						? "The plane spacing is the distance of two planes along the optical axis (not the stage step); it becomes the z voxel size.\n"
						: "Shear = stage step x sin( angle ) / pixel size of each view; plane spacing = stage step x cos( angle ), it becomes the z voxel size.\n" ) +
				"A shear of 0 (a stage step or an angle of 0) leaves the views unsheared.", GUIHelper.smallStatusFont );

		if ( groups.size() > 5 )
			GUIHelper.addScrollBars( gd );

		gd.showDialog();

		if ( gd.wasCanceled() )
			return false;

		final HashMap< Integer, double[] > shear = new HashMap<>();
		final HashMap< Integer, Double > planeSpacing = new HashMap<>();

		for ( final List< ViewSetup > group : groups.values() )
		{
			if ( shearMode == 1 )
			{
				final double shearX = defaultShearX = gd.getNextNumber();
				final double shearY = defaultShearY = gd.getNextNumber();
				final double spacing = defaultPlaneSpacing = gd.getNextNumber();

				if ( !Double.isFinite( shearX ) || !Double.isFinite( shearY ) )
				{
					IOFunctions.println( "ERROR: the shear must be a number, but is (" + shearX + ", " + shearY + ")." );
					return false;
				}

				ShearResave.putShear( shear, planeSpacing, group, shearX, shearY, spacing );
			}
			else
			{
				final double stageStep = defaultStageStep = gd.getNextNumber();
				final double angle = defaultScanAngle = gd.getNextNumber();
				final int axis = defaultShearAxis = gd.getNextChoiceIndex();

				final String error = ShearResave.putStageScan( shear, planeSpacing, group, stageStep, angle, axis );

				if ( error != null )
				{
					IOFunctions.println( "ERROR: " + error );
					return false;
				}
			}
		}

		n5params.shear = shear;
		n5params.planeSpacing = planeSpacing;

		if ( shear.isEmpty() )
			IOFunctions.println( "The shear that was entered is 0: the views are re-saved unsheared." );

		return true;
	}

	/**
	 * The resolution levels of a resave with sheared view setups, once the dialog knows the shear. The dialog proposes
	 * its downsampling factors before the shear is entered, so: if the factors are that untouched proposal, the
	 * proposal for sheared stacks replaces them ({@link ShearPyramid#proposeMipmaps(Collection)}, what the resave
	 * proposes without a dialog; the block size of the first level is used for all levels). Factors that were entered
	 * by hand are checked against the rule for sheared stacks ({@link ShearPyramid#check}): they are used as they are
	 * if they keep it, and refused if they break it.
	 *
	 * @param n5params - the parameters: {@link #resolutions}, {@link #subdivisions}, {@link #shear} and
	 * 		{@link #planeSpacing} as entered; resolutions and subdivisions are replaced if necessary
	 * @param setupsToProcess - the view setups that are resaved, as they are in the dataset
	 * @param untouched - whether the downsampling factors are those the dialog proposed
	 * @return null if nothing is to say (always without sheared view setups), a message that starts with "ERROR" if
	 * 		the factors are refused, otherwise what was replaced
	 */
	public static String shearedLevels( final ParametersResaveN5Api n5params, final Collection< ViewSetup > setupsToProcess, final boolean untouched )
	{
		// the view setups as they will be
		final HashMap< Integer, double[] > newShears = new HashMap<>();

		if ( n5params.shear != null )
			for ( final ViewSetup vs : setupsToProcess )
			{
				final double[] s = n5params.shear.get( vs.getId() );

				if ( s != null && ( s[ 0 ] != 0 || s[ 1 ] != 0 ) && !Shear.isSheared( vs ) )
					newShears.put( vs.getId(), s );
			}

		final List< ViewSetup > setups = ShearResave.shearedSetups( setupsToProcess.stream().sorted().collect( Collectors.toList() ), newShears, n5params.planeSpacing );

		if ( !Shear.anySheared( setups ) )
			return null;

		if ( !untouched )
		{
			final String error = ShearPyramid.check( n5params.resolutions, setups );

			return error == null ? null : "ERROR: " + error;
		}

		final int[][] proposed = ShearPyramid.proposeMipmaps( setups ).get( setups.get( 0 ).getId() ).getExportResolutions();

		if ( Arrays.deepEquals( proposed, n5params.resolutions ) )
			return null;

		final int[][] blockSizes = new int[ proposed.length ][];

		for ( int level = 0; level < proposed.length; ++level )
			blockSizes[ level ] = n5params.subdivisions[ 0 ].clone();

		final String message = "Sheared stacks: the downsampling factors " + ProposeMipmaps.getArrayString( n5params.resolutions ) + " that were proposed without the shear are replaced by " +
				ProposeMipmaps.getArrayString( proposed ) + ", the proposal for sheared stacks (z is downsampled later than x and y).";

		n5params.resolutions = proposed;
		n5params.subdivisions = blockSizes;

		return message;
	}

	/**
	 * Shows what the entered shear means for the view setups ({@link ShearResave#describe}) and the downsampling
	 * factors, in the log and, when not run by a macro, in a dialog to confirm.
	 *
	 * @param n5params - the parameters with the shear
	 * @param shearable - the view setups that can get a shear
	 * @return false if the dialog was cancelled
	 */
	public static boolean confirmShear( final ParametersResaveN5Api n5params, final List< ViewSetup > shearable )
	{
		final List< String > lines = ShearResave.describe( shearable, n5params.shear, n5params.planeSpacing );
		final String factors = "Downsampling factors: " + ProposeMipmaps.getArrayString( n5params.resolutions );

		IOFunctions.println( "Sheared (stage-scanned) stacks:" );
		lines.forEach( line -> IOFunctions.println( "  " + line ) );
		IOFunctions.println( "  " + factors );

		// nothing to enter: a macro runs through
		final GenericDialogPlus gd = new GenericDialogPlus( "Sheared stacks" );

		gd.addMessage( "The views will be sheared as follows:", new Font( Font.SANS_SERIF, Font.BOLD, 13 ) );
		gd.addMessage( lines.stream().limit( 12 ).collect( Collectors.joining( "\n" ) ) + ( lines.size() > 12 ? "\n... (" + ( lines.size() - 12 ) + " more, see the log)" : "" ), GUIHelper.smallStatusFont );
		gd.addMessage( factors, GUIHelper.smallStatusFont );

		gd.showDialog();

		return !gd.wasCanceled();
	}

	/** a text as part of a dialog field name (macro key): letters, digits and underscores */
	private static String key( final String name )
	{
		return name == null ? "" : name.trim().replaceAll( "[^A-Za-z0-9]+", "_" );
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
