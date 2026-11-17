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

import java.io.File;
import java.net.URI;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import mpicbg.spim.data.sequence.VoxelDimensions;
import org.bigdataviewer.n5.N5CloudImageLoader;
import org.janelia.saalfeldlab.n5.Compression;
import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;

import bdv.ViewerImgLoader;
import bdv.export.ExportMipmapInfo;
import bdv.export.ProgressWriter;
import bdv.img.hdf5.Hdf5ImageLoader;
import bdv.img.n5.N5ImageLoader;
import ij.IJ;
import ij.Macro;
import ij.gui.GenericDialog;
import ij.ImageJ;
import ij.plugin.PlugIn;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.util.ValuePair;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.queryXML.LoadParseQueryXML;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.ActionHistoryRecorder;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.AllenOMEZarrLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.AllenOMEZarrLoader.OMEZARREntry;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.process.export.RetryTracker;
import net.preibisch.mvrecon.process.n5api.N5ApiTools;
import net.preibisch.mvrecon.process.n5api.N5ApiTools.MultiResolutionLevelInfo;
import net.preibisch.mvrecon.process.n5api.SpimData2Tools;
import util.Grid;
import util.URITools;

public class Resave_N5Api implements PlugIn
{
	@Override
	public void run(String arg)
	{
		final LoadParseQueryXML xml = new LoadParseQueryXML();

		if ( !xml.queryXML( "Resaving using N5-API (ZARR, N5, HDF5)", "Resave", true, true, true, true, true ) )
			return;

		final ParametersResaveN5Api n5params =
				ParametersResaveN5Api.getParamtersIJ( xml.getXMLURI(), xml.getViewSetupsToProcess(), null, true );

		if ( n5params == null )
			return;

		final ArrayList< ViewId > vidsToProcess = new ArrayList<>();
		for ( final TimePoint tp : xml.getTimePointsToProcess() )
			for ( final ViewSetup vs : xml.getViewSetupsToProcess() )
				vidsToProcess.add( new ViewId( tp.getId(), vs.getId() ) );

		resaveN5( xml.getData(), vidsToProcess, n5params, true, xml.getXMLURI() );
	}


	public static SpimData2 resaveN5(
			final SpimData2 data,
			final Collection<? extends ViewId> vidsToResave,
			final ParametersResaveN5Api n5Params,
			final boolean saveXML )
	{
		return resaveN5( data, vidsToResave, n5Params, saveXML, null );
	}

	/**
	 * Re-saves views of a dataset through the N5-API (N5, OME-ZARR, HDF5) and returns the dataset of the re-saved views.
	 *
	 * <p>
	 * Sheared (stage-scanned) stacks: with {@link ParametersResaveN5Api#shear} the view setups named there become
	 * sheared, see {@link ShearResave}: their raw stacks are saved as they are, with resolution levels that follow the
	 * rule for sheared stacks ({@link ShearPyramid}), and the returned dataset serves them through a
	 * {@link ShearViewerImgLoader}. View setups that are sheared already are read below that loader, so that their raw
	 * stacks are saved again (never the canvas), and keep their shear. The dataset that is passed in is not changed.
	 * </p>
	 *
	 * @param inputXmlURI URI of the source/input BigStitcher XML this resave reads from; recorded in
	 *        the action history so the BigStitcher-Spark translation can emit the correct {@code -x}
	 *        (input) rather than the resaved output. May be null when unknown (e.g. initial import).
	 * @return the dataset of the re-saved views, or null if re-saving was refused, cancelled or failed (the reason is
	 *         logged): among others if the shear parameters cannot be used ({@link ShearResave#validate}), if views
	 *         that become sheared have content that is not carried over and
	 *         {@link ParametersResaveN5Api#dropExistingContent} is not set ({@link ShearResave#existingContent}), or if
	 *         a resolution level breaks the rule for sheared stacks ({@link ShearPyramid#check})
	 */
	public static SpimData2 resaveN5(
			final SpimData2 data,
			final Collection<? extends ViewId> vidsToResave,
			final ParametersResaveN5Api n5Params,
			final boolean saveXML,
			final URI inputXmlURI )
	{
		// sheared (stage-scanned) stacks: the view setups that become sheared in this resave (none in an ordinary resave)
		final String shearError = ShearResave.validate( data, vidsToResave, n5Params.shear, n5Params.planeSpacing );

		if ( shearError != null )
		{
			IOFunctions.println( "ERROR: " + shearError );
			return null;
		}

		final Map< Integer, double[] > newShears = ShearResave.newShears( data, vidsToResave, n5Params.shear );

		// what refers to the pixel grid of the views that become sheared is not carried over: only with consent
		if ( !newShears.isEmpty() && !n5Params.dropExistingContent && !dropExistingContent( data, vidsToResave, newShears.keySet(), n5Params ) )
			return null;

		final SpimData2 sdReduced;

		if ( newShears.isEmpty() )
		{
			sdReduced = SpimData2Tools.reduceSpimData2( data, vidsToResave.stream().collect( Collectors.toList() ) );
		}
		else
		{
			// new view setups (shear, canvas size, plane spacing) and registrations (calibration with the leftover shear)
			// for the sheared views; the input dataset is not touched
			sdReduced = ShearResave.shearedDataset( SpimData2Tools.reduceSpimData2( data, vidsToResave.stream().collect( Collectors.toList() ) ), newShears, n5Params.planeSpacing );

			ShearResave.describe( data.getSequenceDescription().getViewSetupsOrdered(), newShears, n5Params.planeSpacing ).forEach( line -> IOFunctions.println( "Sheared stacks: " + line ) );
		}

		final ProgressWriter progressWriter = new ProgressWriterIJ();
		progressWriter.out().println( new Date( System.currentTimeMillis() ) + ": Saving " + n5Params.n5URI );

		//final Map< Integer, ExportMipmapInfo > proposedMipmaps;
		if ( n5Params.proposedMipmaps == null )
		{
			// propose downsampling (as always, unless view setups are sheared: then z joins late, see ShearPyramid)
			n5Params.proposedMipmaps = ShearPyramid.proposeMipmaps( sdReduced.getSequenceDescription().getViewSetupsOrdered() );

			// crude overwrite of block size (should be bigger than for normal hdf5)
			n5Params.proposedMipmaps.keySet().forEach( k -> {
				ExportMipmapInfo exportMipmapInfo = n5Params.proposedMipmaps.get( k );
				for (int[] row : exportMipmapInfo.getSubdivisions())
				{
					Arrays.fill( row, ParametersResaveN5Api.defaultBlockSize );
					row[ 0 ] = ParametersResaveN5Api.defaultBlockSizeXY;
					if ( row.length >= 2 )
						row[ 1 ] = ParametersResaveN5Api.defaultBlockSizeXY;
				}
			});
		}

		// sheared stacks: no level may average planes that are more than half a pixel apart at that level
		final String levelError = ShearPyramid.check( N5ApiTools.mipMapInfoToDownsamplings( n5Params.proposedMipmaps ), sdReduced.getSequenceDescription().getViewSetupsOrdered() );

		if ( levelError != null )
		{
			IOFunctions.println( "ERROR: " + levelError );
			return null;
		}

		// save to cloud or file
		// TODO: if (n5Params.format == StorageFormat.ZARR && n5Params.useSharding) >>> USE SHARDING
		final N5Writer n5Writer = URITools.instantiateN5Writer( n5Params.format, n5Params.n5URI );

		// datasets of the views to re-save that already exist in the container (e.g. from an interrupted run):
		// creating them again fails, so ask once and delete them first; other views in the container are kept
		final List< ViewId > existingViews = new ArrayList<>();

		for ( final ViewId viewId : vidsToResave )
			if ( N5ApiTools.existsBDVView( n5Writer, viewId, n5Params.format ) )
				existingViews.add( new ViewId( viewId.getTimePointId(), viewId.getViewSetupId() ) );

		if ( !existingViews.isEmpty() )
		{
			final String existingList = existingViews.stream().limit( 10 ).map( v -> N5ApiTools.createBDVViewGroup( v, n5Params.format ) ).collect( Collectors.joining( ", " ) ) + ( existingViews.size() > 10 ? ", ..." : "" );

			// the views are read from this very container (e.g. a second "in place" resave of an N5 or OME-ZARR
			// dataset, the only resave there is for sheared views): deleting them first would destroy the images
			if ( readsFrom( data, n5Params.n5URI ) )
			{
				IOFunctions.println( "ERROR: the views to re-save are read from the container they are to be written to, " + n5Params.n5URI + " (" + existingList + "). " +
						"Re-saving would delete the images before it has read them; choose another container." );
				n5Writer.close();
				return null;
			}

			if ( !n5Params.overwriteExistingDatasets )
			{
				// no GUI (scripts, BigStitcher-Spark, headless Fiji): never ask, fail with a clear message
				if ( !n5Params.interactive || GraphicsEnvironment.isHeadless() )
				{
					IOFunctions.println( "ERROR: " + existingViews.size() + " of the " + vidsToResave.size() + " views to re-save already exist in " + n5Params.n5URI + " (" + existingList + "). " +
							"Set ParametersResaveN5Api.overwriteExistingDatasets = true to delete them first, or delete them yourself." );
					n5Writer.close();
					return null;
				}

				final GenericDialog gd = new GenericDialog( "Existing datasets" );
				gd.addMessage( existingViews.size() + " of the " + vidsToResave.size() + " views to re-save already exist in\n" + URITools.fromURI( n5Params.n5URI ) + ":\n" + existingList );
				gd.addMessage( "Overwriting deletes these datasets before re-saving; datasets of other views are kept." );
				gd.addCheckbox( "Overwrite_existing_datasets", false );
				gd.showDialog();

				if ( gd.wasCanceled() || !gd.getNextBoolean() )
				{
					IOFunctions.println( "Re-saving cancelled: " + existingViews.size() + " view(s) already exist in " + n5Params.n5URI + " (" + existingList + ")." );
					n5Writer.close();
					return null;
				}

				n5Params.overwriteExistingDatasets = true;
			}

			IOFunctions.println( "Deleting existing datasets of " + existingViews.size() + " view(s) in " + n5Params.n5URI + ": " + existingList );

			for ( final ViewId viewId : existingViews )
				N5ApiTools.removeBDVView( n5Writer, viewId, n5Params.format );
		}

		final int[] blockSize = n5Params.subdivisions[ 0 ];
		final int[] computeBlockSize = new int[ blockSize.length ];
		final Compression compression = n5Params.compression;

		for ( int d = 0; d < blockSize.length; ++d )
			computeBlockSize[ d ] = blockSize[ d ] * n5Params.blockSizeFactor[ d ];

		final HashMap<Integer, long[]> dimensions =
				N5ApiTools.assembleDimensions( data, vidsToResave );

		final int[][] downsamplings =
				N5ApiTools.mipMapInfoToDownsamplings( n5Params.proposedMipmaps );

		// Group blocks by view and process one view at a time to avoid loading
		// multiple large images into memory simultaneously (which causes OOM)
		final Map<ViewId, List<long[][]>> gridS0ByView = new LinkedHashMap<>();
		for ( final ViewId viewId : vidsToResave )
			gridS0ByView.put( viewId, N5ApiTools.assembleJobs(
					viewId,
					dimensions.get( viewId.getViewSetupId() ),
					blockSize,
					computeBlockSize ) );
		final int totalBlocksS0 = gridS0ByView.values().stream().mapToInt( List::size ).sum();

		final Map<Integer, DataType> dataTypes =
				N5ApiTools.assembleDataTypes( data, dimensions.keySet() );

		//IOFunctions.println( "Dimensions of raw images: " );
		//dimensions.forEach( ( id,dim ) -> IOFunctions.println( "ViewSetup " + id + ": " + Arrays.toString( dim )) );
		IOFunctions.println( "Downsamplings: " + Arrays.deepToString( downsamplings ) );

		// the view setups of the new dataset (looked up here: the view descriptions of a new sequence description are
		// created on first use, which must not happen in the parallel stream below)
		final Map< Integer, ? extends ViewSetup > newViewSetups = sdReduced.getSequenceDescription().getViewSetups();

		// create all datasets and write BDV metadata for all ViewIds (including downsampling) in parallel
		long time = System.currentTimeMillis();

		final Map< ViewId, MultiResolutionLevelInfo[] > viewIdToMrInfo =
				vidsToResave.parallelStream().map(
						viewId ->
						{
							final MultiResolutionLevelInfo[] mrInfo;

							if ( n5Params.format == StorageFormat.N5 )
							{
								mrInfo = N5ApiTools.setupBdvDatasetsN5(
										n5Writer,
										viewId,
										dataTypes.get( viewId.getViewSetupId() ),
										dimensions.get( viewId.getViewSetupId() ),
										compression,
										blockSize,
										downsamplings );
							}
							else if ( n5Params.format == StorageFormat.HDF5 )
							{
								mrInfo = N5ApiTools.setupBdvDatasetsHDF5(
										n5Writer,
										viewId,
										dataTypes.get( viewId.getViewSetupId() ),
										dimensions.get( viewId.getViewSetupId() ),
										compression,
										blockSize,
										downsamplings );
							}
							else
							{
								// of the new dataset: the z voxel size of a view that becomes sheared can be its plane spacing
								VoxelDimensions vx = newViewSetups.get( viewId.getViewSetupId() ).getVoxelSize();
								// 5d OME-ZARR with dimension=1 in c and t
								mrInfo = N5ApiTools.setupBdvDatasetsOMEZARR_ResaveRaw(
										n5Writer,
										viewId,
										dataTypes.get( viewId.getViewSetupId() ),
										dimensions.get( viewId.getViewSetupId() ),
										vx.dimensionsAsDoubleArray(), // resolutionS0
										vx.unit(),
										compression,
										blockSize,
										downsamplings,
										n5Params.useSharding,
										n5Params.useSharding ? computeBlockSize : null );
							}

							return new ValuePair<>( viewId, mrInfo );
						} ).collect(Collectors.toMap( e -> e.getA(), e -> e.getB() ));

		IOFunctions.println( "Created BDV-metadata, took: " + (System.currentTimeMillis() - time ) + " ms." );
		IOFunctions.println( "Number of compute blocks (s0): " + totalBlocksS0 );

		// memory needed to preload the largest compute block (per thread)
		final long maxComputeBlockBytes = gridS0ByView.entrySet().stream().mapToLong( e ->
		{
			final long bytes = N5ApiTools.bytesPerPixel( dataTypes.get( e.getKey().getViewSetupId() ) );
			return e.getValue().stream().mapToLong( gb -> Arrays.stream( gb[ 1 ] ).reduce( 1, ( a, b ) -> a * b ) * bytes ).max().orElse( 0 );
		} ).max().orElse( 0 );

		if ( n5Params.preloadComputeBlocks )
			IOFunctions.println( "Preloading compute blocks into memory: up to " + ParametersResaveN5Api.memoryString( maxComputeBlockBytes ) + " per thread, " +
					ParametersResaveN5Api.memoryString( maxComputeBlockBytes * n5Params.numCellCreatorThreads ) + " for " + n5Params.numCellCreatorThreads + " threads (max heap " +
					ParametersResaveN5Api.memoryString( Runtime.getRuntime().maxMemory() ) + ")." );
		else
			IOFunctions.println( "Streaming compute blocks from the image loader (no preloading): slow for virtual (e.g. Bio-Formats file-list) loaders, every plane is re-read for every block." );

		final AtomicInteger progress = new AtomicInteger( 0 );
		IJ.showProgress( progress.get(), totalBlocksS0 );

		//
		// Save full resolution dataset (s0)
		//
		try
		{
			final ForkJoinPool myPool = new ForkJoinPool( n5Params.numCellCreatorThreads );

			time = System.currentTimeMillis();

			// Process one view at a time so only one large image is in memory at once
			for ( final Map.Entry<ViewId, List<long[][]>> viewEntry : gridS0ByView.entrySet() )
			{
				final RetryTracker<long[][]> retryTracker = RetryTracker.forGridBlocks(
						"s0 resaving tp=" + viewEntry.getKey().getTimePointId() + " setup=" + viewEntry.getKey().getViewSetupId(),
						viewEntry.getValue().size() );

				List<long[][]> viewBlocks = viewEntry.getValue();

				do
				{
					if (!retryTracker.beginAttempt())
					{
						myPool.shutdown();
						return null;
					}

					final ArrayList< Callable< long[][] > > tasks = new ArrayList<>();

					for ( final long[][] gridBlock : viewBlocks )
						tasks.add( () ->
						{
							N5ApiTools.resaveS0Block(
									data,
									n5Writer,
									n5Params.format,
									dataTypes.get( N5ApiTools.gridBlockToViewId( gridBlock ).getViewSetupId() ),
									N5ApiTools.gridToDatasetBdv( 0, n5Params.format ),
									gridBlock,
									n5Params.preloadComputeBlocks );

							IJ.showProgress( progress.incrementAndGet(), totalBlocksS0 );

							return gridBlock.clone();
						});

					final List<Future<long[][]>> futures = myPool.invokeAll( tasks );

					// extract all blocks that failed
					final Set<long[][]> failedBlocksSet = retryTracker.processWithFutures( futures, viewBlocks );

					// Use RetryTracker to handle retry counting and removal
					if (!retryTracker.processFailures(failedBlocksSet))
					{
						myPool.shutdown();
						return null;
					}

					viewBlocks = new ArrayList<>( failedBlocksSet );
				}
				while ( viewBlocks.size() > 0 );
			}

			myPool.shutdown();
			myPool.awaitTermination(Long.MAX_VALUE, TimeUnit.HOURS);
		}
		catch (Exception e)
		{
			IOFunctions.println( "Failed to write s0 for " + n5Params.format + " '" + n5Params.n5URI + "'. Error: " + e );
			e.printStackTrace();
			return null;
		}

		IJ.showProgress( progress.getAndSet( 0 ), totalBlocksS0 );
		IOFunctions.println( "Saved level s0, took: " + (System.currentTimeMillis() - time ) + " ms." );

		//
		// Save remaining downsampling levels (s1 ... sN)
		//
		for ( int level = 1; level < downsamplings.length; ++level )
		{
			final int s = level;
			IOFunctions.println( "Downsampling level s" + s + "... " );

			final List<long[][]> allBlocks =
					vidsToResave.stream().map( viewId -> {
						final MultiResolutionLevelInfo mrInfo = viewIdToMrInfo.get(viewId)[s];
						// For sharded datasets, use shard size as computeBlockSize
						final int[] downsampleComputeBlockSize = (mrInfo.shardSize != null) ? mrInfo.shardSize : mrInfo.blockSize;
						return N5ApiTools.assembleJobs(
									viewId,
									mrInfo,
									downsampleComputeBlockSize );
					}).flatMap(List::stream).collect( Collectors.toList() );

			time = System.currentTimeMillis();

			try
			{
				final ForkJoinPool myPool = new ForkJoinPool( n5Params.numCellCreatorThreads );
				final RetryTracker<long[][]> retryTracker = RetryTracker.forGridBlocks("s" + s + " resaving", allBlocks.size());

				IOFunctions.println( "Number of compute blocks (s"+s+"): " + allBlocks.size() );
				IJ.showProgress( progress.get(), allBlocks.size() );

				do
				{
					if (!retryTracker.beginAttempt())
						return null;

					final ArrayList< Callable< long[][] > > tasks = new ArrayList<>();

					for ( final long[][] gridBlock : allBlocks )
						tasks.add( () ->
						{
							// 5D OME-ZARR CONTAINER
							if ( n5Params.format == StorageFormat.ZARR || n5Params.format == StorageFormat.ZARR2 )
							{
								N5ApiTools.writeDownsampledBlock5dOMEZARR(
										n5Writer,
										viewIdToMrInfo.get( N5ApiTools.gridBlockToViewId( gridBlock ) )[ s ], //N5ResaveTools.gridToDatasetBdv( s, StorageType.N5 ),
										viewIdToMrInfo.get( N5ApiTools.gridBlockToViewId( gridBlock ) )[ s - 1 ],//N5ResaveTools.gridToDatasetBdv( s - 1, StorageType.N5 ),
										gridBlock,
										0,
										0 );
							}
							else
							{
								N5ApiTools.writeDownsampledBlock(
									n5Writer,
									viewIdToMrInfo.get( N5ApiTools.gridBlockToViewId( gridBlock ) )[ s ], //N5ResaveTools.gridToDatasetBdv( s, StorageType.N5 ),
									viewIdToMrInfo.get( N5ApiTools.gridBlockToViewId( gridBlock ) )[ s - 1 ],//N5ResaveTools.gridToDatasetBdv( s - 1, StorageType.N5 ),
									gridBlock );
							}

							IJ.showProgress( progress.incrementAndGet(), allBlocks.size() );

							return gridBlock.clone();
						});

					final List<Future<long[][]>> futures = myPool.invokeAll( tasks );

					// extract all blocks that failed
					final Set<long[][]> failedBlocksSet = retryTracker.processWithFutures( futures, allBlocks );

					// Use RetryTracker to handle retry counting and removal
					if (!retryTracker.processFailures(failedBlocksSet))
						return null;

					// Update grid for next iteration with remaining failed blocks
					allBlocks.clear();
					allBlocks.addAll(failedBlocksSet);

				} while ( allBlocks.size() > 0 );
				
				myPool.shutdown();
				myPool.awaitTermination( Long.MAX_VALUE, TimeUnit.HOURS );

				/*
			try
			{
				myPool.submit(() -> allBlocks.parallelStream().forEach(
						gridBlock -> 
						{
							// 5D OME-ZARR CONTAINER
							if ( n5Params.format == StorageFormat.ZARR || n5Params.format == StorageFormat.ZARR2 )
							{
								N5ApiTools.writeDownsampledBlock5dOMEZARR(
										n5Writer,
										viewIdToMrInfo.get( N5ApiTools.gridBlockToViewId( gridBlock ) )[ s ], //N5ResaveTools.gridToDatasetBdv( s, StorageType.N5 ),
										viewIdToMrInfo.get( N5ApiTools.gridBlockToViewId( gridBlock ) )[ s - 1 ],//N5ResaveTools.gridToDatasetBdv( s - 1, StorageType.N5 ),
										gridBlock,
										0,
										0 );
							}
							else
							{
								N5ApiTools.writeDownsampledBlock(
									n5Writer,
									viewIdToMrInfo.get( N5ApiTools.gridBlockToViewId( gridBlock ) )[ s ], //N5ResaveTools.gridToDatasetBdv( s, StorageType.N5 ),
									viewIdToMrInfo.get( N5ApiTools.gridBlockToViewId( gridBlock ) )[ s - 1 ],//N5ResaveTools.gridToDatasetBdv( s - 1, StorageType.N5 ),
									gridBlock );
							}

							IJ.showProgress( progress.incrementAndGet(), allBlocks.size() );

							// TOOD: add re-try logic
							return gridBlock;

						} ) ).get();*/
			}
			catch (Exception e)
			{
				IOFunctions.println( "Failed to write downsample step s" + s +" for " + n5Params.format + " '" + n5Params.n5URI + "'. Error: " + e );
				e.printStackTrace();
				return null;
			}

			IJ.showProgress( progress.getAndSet( 0 ), allBlocks.size() );
			IOFunctions.println( "Resaved " + n5Params.format + " s" + s + " level, took: " + (System.currentTimeMillis() - time ) + " ms." );
		}



		if ( n5Params.format == StorageFormat.N5 && URITools.isFile( n5Params.n5URI )) // local file
		{
			// we need to init with File and not with URI, since otherwise the N5ImageLoader will trigger the exception above if this object is re-used
			// this seems to not matter when opening directly from disc...
			sdReduced.getSequenceDescription().setImgLoader( new N5ImageLoader( new File( URITools.fromURI( n5Params.n5URI ) ), sdReduced.getSequenceDescription() ) );
			n5Writer.close();
		}
		else if ( n5Params.format == StorageFormat.N5 ) // some cloud location
		{
			sdReduced.getSequenceDescription().setImgLoader(
					new N5CloudImageLoader( n5Writer, n5Params.n5URI, sdReduced.getSequenceDescription() ) );
		}
		else if ( n5Params.format == StorageFormat.ZARR || n5Params.format == StorageFormat.ZARR2 )
		{
			final Map< ViewId, OMEZARREntry > viewIdToPath = new HashMap<>();

			viewIdToMrInfo.forEach( (viewId, mrInfo ) ->
				viewIdToPath.put(
						viewId,
						new OMEZARREntry(
								mrInfo[ 0 ].dataset.substring(0, mrInfo[ 0 ].dataset.lastIndexOf( "/" ) ),
								new int[] { 0, 0 } ) )
			);

			sdReduced.getSequenceDescription().setImgLoader(
					new AllenOMEZarrLoader( n5Params.n5URI, n5Params.format, sdReduced.getSequenceDescription(), viewIdToPath ) );
		}
		else if ( n5Params.format == StorageFormat.HDF5 )
		{
			sdReduced.getSequenceDescription().setImgLoader(
					new Hdf5ImageLoader( new File( URITools.fromURI( n5Params.n5URI ) ), null, sdReduced.getSequenceDescription() ) );
			n5Writer.close();
		}
		else
			throw new RuntimeException( "There is no ImgLoader available for " + n5Params.format + ". Data is resaved, but we will not be able to load it" );

		// sheared views (those that became sheared and those that were): the container holds their raw stacks, the
		// dataset serves them re-indexed through the loader that wraps the one of the container
		final boolean sheared = Shear.anySheared( sdReduced.getSequenceDescription().getViewSetupsOrdered() );

		if ( sheared )
			sdReduced.getSequenceDescription().setImgLoader(
					new ShearViewerImgLoader( (ViewerImgLoader)sdReduced.getSequenceDescription().getImgLoader(), sdReduced.getSequenceDescription() ) );

		sdReduced.setBasePathURI( URITools.getParentURINoEx( n5Params.xmlURI ) );

		// best-effort: recording history must never abort a resave whose actual N5 data has
		// already been written (that would leave orphaned data with a stale/unwritten XML below)
		try
		{
			final LinkedHashMap<String,String> params = ActionHistoryRecorder.params();
			ActionHistoryRecorder.put( params, "inputXml", inputXmlURI );
			ActionHistoryRecorder.put( params, "n5Path", n5Params.n5URI );
			// Zarr v3 embeds the SpimData JSON into the -o container's zarr.json and writes no separate
			// xml (see XmlIoSpimData2.save), so -xo is meaningless there; only record it for formats
			// that actually produce a standalone output xml (N5, HDF5, Zarr v2).
			if ( n5Params.format != StorageFormat.ZARR )
				ActionHistoryRecorder.put( params, "xmlOut", n5Params.xmlURI );
			ActionHistoryRecorder.put( params, "storage", n5Params.format );
			// Spark expects bare "x,y,z" — Arrays.toString would yield "[x,y,z]" which picocli rejects
			ActionHistoryRecorder.put( params, "blockSize", ActionHistoryRecorder.csv( n5Params.subdivisions[ 0 ] ) );
			ActionHistoryRecorder.put( params, "blockScale", ActionHistoryRecorder.csv( n5Params.blockSizeFactor ) );
			// downsampling pyramid as Spark's -ds expects it: "1,1,1;2,2,1;4,4,2;..."
			// (with sheared views always what was written: their levels follow a rule of their own, see ShearPyramid)
			final int[][] recordedResolutions = n5Params.resolutions != null ? n5Params.resolutions : ( sheared ? downsamplings : null );
			if ( recordedResolutions != null )
			{
				final StringBuilder ds = new StringBuilder();
				for ( int d = 0; d < recordedResolutions.length; ++d )
				{
					if ( d > 0 ) ds.append( ';' );
					ds.append( ActionHistoryRecorder.csv( recordedResolutions[ d ] ) );
				}
				ActionHistoryRecorder.put( params, "downsampling", ds.toString() );
			}
			ActionHistoryRecorder.put( params, "compression", ActionHistoryRecorder.sparkCompression( n5Params.compression ) );
			ActionHistoryRecorder.put( params, "useSharding", n5Params.useSharding );
			// the shear the views got in this resave, per view setup; views that were sheared before have theirs in the input XML
			recordShear( params, newShears, n5Params.planeSpacing, n5Params.dropExistingContent );
			final ArrayList<ViewId> vidCopy = new ArrayList<>( vidsToResave );
			ActionHistoryRecorder.record(
					sdReduced,
					"resave",
					Resave_N5Api.class.getName(),
					params,
					vidCopy,
					"resave:" + n5Params.n5URI );
		}
		catch ( final Throwable t )
		{
			IOFunctions.println( "[ActionHistory] failed to record 'resave': " + t );
		}

		if ( saveXML )
		{
			progressWriter.out().println( new Date( System.currentTimeMillis() ) + ": Saving " + n5Params.xmlURI );
			new XmlIoSpimData2().save( sdReduced, n5Params.xmlURI );
		}

		progressWriter.setProgress( 1.0 );
		progressWriter.out().println( new Date( System.currentTimeMillis() ) + ": Finished saving " + n5Params.n5URI );

		return sdReduced;
	}

	/**
	 * @param data - a dataset
	 * @param container - the location of a container (N5, OME-ZARR, HDF5)
	 * @return whether the images of the dataset are read from that container (for sheared views: the raw stacks below
	 *         the loader that re-indexes them); false if that cannot be told
	 */
	static boolean readsFrom( final SpimData2 data, final URI container )
	{
		try
		{
			final BasicImgLoader loader = N5ApiTools.rawImgLoader( data.getSequenceDescription().getImgLoader() );

			if ( loader instanceof N5ImageLoader )
				return sameLocation( ( ( N5ImageLoader ) loader ).getN5URI(), container );
			else if ( loader instanceof Hdf5ImageLoader )
				return sameLocation( ( ( Hdf5ImageLoader ) loader ).getHdf5File().toURI(), container );
		}
		catch ( final Exception e ) {}

		return false;
	}

	private static boolean sameLocation( final URI a, final URI b ) throws Exception
	{
		if ( a == null || b == null )
			return false;

		if ( URITools.isFile( a ) && URITools.isFile( b ) )
			return new File( URITools.fromURI( a ) ).getCanonicalFile().equals( new File( URITools.fromURI( b ) ).getCanonicalFile() );

		return a.toString().replaceAll( "/+$", "" ).equals( b.toString().replaceAll( "/+$", "" ) );
	}

	/**
	 * Sheared stacks: whether the content of the views that become sheared that is not carried over
	 * ({@link ShearResave#existingContent}) may be left behind. Without such content: yes. Otherwise, with parameters
	 * from the dialog: run by a macro (with or without a display) the macro has to have the key
	 * {@code drop_existing_content}; with a display the user is asked by a dialog that lists the content (and records
	 * that key). In all other cases the answer is no, with a message that names
	 * {@link ParametersResaveN5Api#dropExistingContent}.
	 *
	 * @param data - the dataset that is resaved
	 * @param vidsToResave - the views that are resaved
	 * @param shearedSetups - the ids of the view setups that become sheared
	 * @param n5Params - the parameters; {@link ParametersResaveN5Api#dropExistingContent} is set if the user agrees
	 * @return whether the resave may go on
	 */
	private static boolean dropExistingContent(
			final SpimData2 data,
			final Collection< ? extends ViewId > vidsToResave,
			final Collection< Integer > shearedSetups,
			final ParametersResaveN5Api n5Params )
	{
		final List< String > content = ShearResave.existingContent( data, vidsToResave, shearedSetups );

		if ( content.isEmpty() )
			return true;

		final String message = "The views that become sheared have content that refers to their unsheared images and is not carried over to the sheared dataset: " + String.join( "; ", content ) + ".";

		// run by a macro (with or without a display): the explicit key, which is what the dialog below records
		final String macroOptions = n5Params.interactive ? Macro.getOptions() : null;

		if ( macroOptions != null )
		{
			if ( ( " " + macroOptions.toLowerCase() + " " ).contains( " drop_existing_content " ) )
			{
				n5Params.dropExistingContent = true;
				return true;
			}

			IOFunctions.println( "ERROR: " + message + " Add the key 'drop_existing_content' to the macro to re-save without it." );
			return false;
		}

		// no GUI (scripts, BigStitcher-Spark, headless Fiji): never ask, fail with a clear message
		if ( !n5Params.interactive || GraphicsEnvironment.isHeadless() )
		{
			IOFunctions.println( "ERROR: " + message + " Set ParametersResaveN5Api.dropExistingContent = true to re-save without it, or re-save a dataset that does not have it yet." );
			return false;
		}

		final GenericDialog gd = new GenericDialog( "Existing content of the sheared views" );
		gd.addMessage( "The views that become sheared have content that refers to their unsheared images.\nIt is NOT carried over to the sheared dataset:\n \n" + String.join( "\n", content ) );
		gd.addMessage( "The dataset that is re-saved is not changed." );
		gd.addCheckbox( "Drop_existing_content", false );
		gd.showDialog();

		if ( gd.wasCanceled() || !gd.getNextBoolean() )
		{
			IOFunctions.println( "Re-saving cancelled: " + message );
			return false;
		}

		n5Params.dropExistingContent = true;

		return true;
	}

	/**
	 * Records the shear that view setups got in a resave in the parameters of its action history record, as
	 * BigStitcher-Spark's {@code resave} is to take it ({@code ActionToSparkCli} renders the keys as the options of the
	 * same name): {@code shearX} and {@code shearY} hold the nominal shear in raw pixels per plane, {@code planeSpacing}
	 * the new z voxel size, each per view setup in the form of {@link ShearResave#formatPerSetup(Map)}, e.g.
	 * {@code 0-1=13.52;2-3=6.23} (view setups that are not named are not sheared along that axis, or keep their z voxel
	 * size); {@code dropExistingContent=true} if the resave was allowed to leave content of those views behind.
	 *
	 * @param params - the parameters of the record, added to
	 * @param newShears - view setup id to the nominal shear (sx, sy) of the view setups that became sheared
	 * @param planeSpacing - view setup id to the new z voxel size, may be null
	 * @param dropExistingContent - {@link ParametersResaveN5Api#dropExistingContent}
	 */
	public static void recordShear(
			final LinkedHashMap< String, String > params,
			final Map< Integer, double[] > newShears,
			final Map< Integer, Double > planeSpacing,
			final boolean dropExistingContent )
	{
		if ( newShears == null || newShears.isEmpty() )
			return;

		final TreeMap< Integer, Double > shearX = new TreeMap<>();
		final TreeMap< Integer, Double > shearY = new TreeMap<>();
		final TreeMap< Integer, Double > spacing = new TreeMap<>();

		for ( final Map.Entry< Integer, double[] > e : newShears.entrySet() )
		{
			if ( e.getValue()[ 0 ] != 0 )
				shearX.put( e.getKey(), e.getValue()[ 0 ] );

			if ( e.getValue()[ 1 ] != 0 )
				shearY.put( e.getKey(), e.getValue()[ 1 ] );

			if ( planeSpacing != null && planeSpacing.get( e.getKey() ) != null )
				spacing.put( e.getKey(), planeSpacing.get( e.getKey() ) );
		}

		ActionHistoryRecorder.put( params, "shearX", ShearResave.formatPerSetup( shearX ) );
		ActionHistoryRecorder.put( params, "shearY", ShearResave.formatPerSetup( shearY ) );
		ActionHistoryRecorder.put( params, "planeSpacing", ShearResave.formatPerSetup( spacing ) );

		if ( dropExistingContent )
			ActionHistoryRecorder.put( params, "dropExistingContent", true );
	}

	public static void main(String[] args)
	{
		List<long[][]> grid = Grid.create( new long[] { 500, 500 }, new int[] { 400, 400 }, new int[] { 200, 200 } );

		grid.forEach( b -> {
			System.out.println( Arrays.toString( b[0]));
			System.out.println( Arrays.toString( b[1]));
			System.out.println( Arrays.toString( b[2]));
			System.out.println();
		});

		new ImageJ();
		new Resave_N5Api().run( null );
	}
}
