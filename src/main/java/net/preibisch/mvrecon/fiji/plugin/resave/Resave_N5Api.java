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

import net.preibisch.mvrecon.fiji.spimdata.imgloaders.filemap2.FileMapImgLoaderLOCI2;
import bdv.ViewerImgLoader;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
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
import org.janelia.saalfeldlab.n5.universe.factory.StorageFormat;

import bdv.export.ExportMipmapInfo;
import bdv.export.ProgressWriter;
import bdv.img.hdf5.Hdf5ImageLoader;
import bdv.img.n5.N5ImageLoader;
import ij.IJ;
import ij.gui.GenericDialog;
import ij.ImageJ;
import ij.plugin.PlugIn;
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


	/**
	 * The views in the order given, cut into batches that are re-saved together (their compute blocks share the
	 * threads): as many views as it takes to have at least as many compute blocks as threads, since a view with fewer
	 * blocks than threads leaves threads idle (48 views of one block each on 16 threads: 16.4 s one view at a time,
	 * 2.2 s in batches; 16 views of 4 blocks: 22.0 s against 8.9 s). If the image loader may hold whole views in
	 * memory ({@code wholeViewsInMemory}; it does once one block of a view is read), the views of a batch also have to
	 * stay below half of the heap that the preloaded compute blocks leave. A batch has at least one view.
	 */
	static List< List< ViewId > > viewBatches(
			final Map< ViewId, List< long[][] > > gridByView,
			final Map< Integer, long[] > dimensions,
			final Map< Integer, DataType > dataTypes,
			final ParametersResaveN5Api n5Params,
			final long maxComputeBlockBytes,
			final boolean wholeViewsInMemory )
	{
		final int threads = Math.max( 1, n5Params.numCellCreatorThreads );
		final long budget = wholeViewsInMemory
				? Runtime.getRuntime().maxMemory() / 2 - ( n5Params.preloadComputeBlocks ? threads * maxComputeBlockBytes : 0 )
				: Long.MAX_VALUE;

		final List< List< ViewId > > batches = new ArrayList<>();
		List< ViewId > batch = new ArrayList<>();
		long bytes = 0;
		int blocks = 0;
		for ( final ViewId v : gridByView.keySet() )
		{
			final long viewBytes = Arrays.stream( dimensions.get( v.getViewSetupId() ) ).reduce( 1, ( a, b ) -> a * b ) * N5ApiTools.bytesPerPixel( dataTypes.get( v.getViewSetupId() ) );
			if ( !batch.isEmpty() && ( blocks >= threads || bytes > budget - viewBytes ) )
			{
				batches.add( batch );
				batch = new ArrayList<>();
				bytes = 0;
				blocks = 0;
			}
			batch.add( v );
			bytes += viewBytes;
			blocks += gridByView.get( v ).size();
		}
		if ( !batch.isEmpty() )
			batches.add( batch );
		return batches;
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
	 * @param inputXmlURI URI of the source/input BigStitcher XML this resave reads from; recorded in
	 *        the action history so the BigStitcher-Spark translation can emit the correct {@code -x}
	 *        (input) rather than the resaved output. May be null when unknown (e.g. initial import).
	 */
	public static SpimData2 resaveN5(
			final SpimData2 data,
			final Collection<? extends ViewId> vidsToResave,
			final ParametersResaveN5Api n5Params,
			final boolean saveXML,
			final URI inputXmlURI )
	{
		final SpimData2 sdReduced = SpimData2Tools.reduceSpimData2( data, vidsToResave.stream().collect( Collectors.toList() ) );

		final ProgressWriter progressWriter = new ProgressWriterIJ();
		progressWriter.out().println( new Date( System.currentTimeMillis() ) + ": Saving " + n5Params.n5URI );

		//final Map< Integer, ExportMipmapInfo > proposedMipmaps;
		if ( n5Params.proposedMipmaps == null )
		{
			// propose downsampling
			n5Params.proposedMipmaps = Resave_HDF5.proposeMipmaps( sdReduced.getSequenceDescription().getViewSetupsOrdered() );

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
								VoxelDimensions vx = data.getSequenceDescription().getViewDescription( viewId ).getViewSetup().getVoxelSize();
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

			// Process a few views at a time: as many as it takes to keep all threads busy (a view with fewer compute
			// blocks than threads would leave threads idle), but no more than fit into memory should the image loader
			// hold whole views (the reason for going view by view in the first place)
			// the Bio-Formats file list and the cached multi-resolution loaders (N5, Zarr, HDF5) read what is asked for;
			// any other loader may open a whole view
			final BasicImgLoader imgLoader = data.getSequenceDescription().getImgLoader();
			final boolean wholeViewsInMemory = !( imgLoader instanceof FileMapImgLoaderLOCI2 || imgLoader instanceof ViewerImgLoader );
			final List< List< ViewId > > batches = viewBatches( gridS0ByView, dimensions, dataTypes, n5Params, maxComputeBlockBytes, wholeViewsInMemory );
			IOFunctions.println( "Re-saving up to " + batches.stream().mapToInt( List::size ).max().orElse( 1 ) + " view(s) at a time (" + batches.size() + " batches for " + gridS0ByView.size() + " views)"
					+ ( wholeViewsInMemory ? ", limited by memory in case the image loader opens whole views." : "." ) );

			for ( final List< ViewId > batch : batches )
			{
				List<long[][]> viewBlocks = batch.stream().flatMap( v -> gridS0ByView.get( v ).stream() ).collect( Collectors.toList() );

				final RetryTracker<long[][]> retryTracker = RetryTracker.forGridBlocks(
						"s0 resaving tp=" + batch.get( 0 ).getTimePointId() + " setup=" + batch.get( 0 ).getViewSetupId() + ( batch.size() > 1 ? " and " + ( batch.size() - 1 ) + " more views" : "" ),
						viewBlocks.size() );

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
			if ( n5Params.resolutions != null )
			{
				final StringBuilder ds = new StringBuilder();
				for ( int d = 0; d < n5Params.resolutions.length; ++d )
				{
					if ( d > 0 ) ds.append( ';' );
					ds.append( ActionHistoryRecorder.csv( n5Params.resolutions[ d ] ) );
				}
				ActionHistoryRecorder.put( params, "downsampling", ds.toString() );
			}
			ActionHistoryRecorder.put( params, "compression", ActionHistoryRecorder.sparkCompression( n5Params.compression ) );
			ActionHistoryRecorder.put( params, "useSharding", n5Params.useSharding );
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
