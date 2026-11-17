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
package net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear;

import java.util.Date;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;

import bdv.ViewerImgLoader;
import bdv.ViewerSetupImgLoader;
import bdv.cache.CacheControl;
import bdv.cache.SharedQueue;
import bdv.img.cache.VolatileGlobalCellCache;
import bdv.img.n5.N5ImageLoader;
import mpicbg.spim.data.generic.sequence.AbstractSequenceDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.MultiResolutionImgLoader;
import mpicbg.spim.data.sequence.MultiResolutionSetupImgLoader;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.util.Cast;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.splitting.SplitViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;

/**
 * Serves stage-scanned ("sheared") stacks without resampling them: it wraps an image loader that holds the raw stacks
 * and serves, for every view setup that has a {@link Shear} and for every pyramid level, the <b>canvas</b> of that
 * level: plane z of the raw level shifted by {@code n * z} whole pixels, {@code n} = the shear rounded for that level,
 * padded with zeros to a box (see {@link net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry}). The pixel values
 * are the raw ones, nothing is interpolated; the small leftover of the shear is part of the view's "calibration"
 * transform and of the level transforms this loader reports.
 *
 * <ul>
 * <li>The shear of a view setup is read from the view setup ({@link Shear#of(BasicViewSetup)}), not stored in the
 * loader. A view setup without it is passed through unchanged: its {@link #getSetupImgLoader(int) setup loader}
 * forwards every call to the wrapped loader.</li>
 * <li>The wrapped loader has to be both a {@link ViewerImgLoader} and a {@link MultiResolutionImgLoader} (N5, OME-Zarr,
 * HDF5); {@link #getUnderlyingImgLoader()} gives it.</li>
 * <li>The canvas of a level is a lazily cached cell image (the same kind of image the N5 loader returns), whose cells
 * are filled by block copies from the raw level with the offset of each plane. Block-based code and prefetching
 * therefore see an ordinary cell image. The volatile version shares the cells.</li>
 * <li>Pyramid levels with a z factor that averaged planes more than 1 pixel apart are skipped
 * ({@link net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry#acceptsLevel(double[])}), so the levels of a sheared
 * view setup can be fewer than those of the wrapped loader.</li>
 * </ul>
 */
public class ShearViewerImgLoader implements ViewerImgLoader, MultiResolutionImgLoader
{
	/**
	 * The size of the cells of the canvas images of new loaders. Flat cells: a cell of k planes needs a raw range that
	 * is {@code n * (k - 1)} pixels wider than itself.
	 */
	public static int[] defaultCellSize = new int[] { 256, 256, 1 };

	final ViewerImgLoader underlyingImgLoader;

	/**
	 * The sequence description this loader belongs to, the view setups of which carry the shear
	 */
	final AbstractSequenceDescription< ?, ?, ? > sequenceDescription;

	private final ConcurrentHashMap< Integer, ShearViewerSetupImgLoader< ?, ? > > setupImgLoaders = new ConcurrentHashMap<>();

	/** messages that were logged already */
	private final Set< String > logged = ConcurrentHashMap.newKeySet();

	private int[] cellSize = defaultCellSize.clone();

	private volatile boolean isOpen = false;
	private SharedQueue queue;
	private volatile VolatileGlobalCellCache cache;
	private CacheControl.CacheControls cacheControls;

	private int requestedNumFetcherThreads = -1;
	private SharedQueue requestedSharedQueue;

	/**
	 * @param underlyingImgLoader - the loader of the raw stacks; it must also be a {@link MultiResolutionImgLoader}
	 * @param sequenceDescription - the sequence description this loader is (or will be) the image loader of; the shear
	 * 		of every view setup is read from its view setups when the setup is first asked for
	 */
	public ShearViewerImgLoader( final ViewerImgLoader underlyingImgLoader, final AbstractSequenceDescription< ?, ?, ? > sequenceDescription )
	{
		if ( underlyingImgLoader == null || sequenceDescription == null )
			throw new IllegalArgumentException( "The loader of sheared views needs an underlying image loader and a sequence description." );

		if ( !( underlyingImgLoader instanceof MultiResolutionImgLoader ) )
			throw new IllegalArgumentException( "The loader of sheared views can only wrap a multi-resolution viewer image loader (N5, OME-Zarr, HDF5), not a " + underlyingImgLoader.getClass().getSimpleName() + "." );

		this.underlyingImgLoader = underlyingImgLoader;
		this.sequenceDescription = sequenceDescription;
	}

	/**
	 * @return the wrapped loader of the raw stacks
	 */
	public ViewerImgLoader getUnderlyingImgLoader()
	{
		return underlyingImgLoader;
	}

	/**
	 * @return the sequence description whose view setups carry the shear
	 */
	public AbstractSequenceDescription< ?, ?, ? > getSequenceDescription()
	{
		return sequenceDescription;
	}

	/**
	 * @return the size of the cells of the canvas images (a copy)
	 */
	public int[] getCellSize()
	{
		return cellSize.clone();
	}

	/**
	 * Sets the size of the cells of the canvas images that are requested from now on. Images that were handed out
	 * before keep their cells.
	 *
	 * @param cellSize - the cell size (x, y, z) in pixels
	 */
	public synchronized void setCellSize( final int[] cellSize )
	{
		if ( cellSize == null || cellSize.length != 3 || cellSize[ 0 ] < 1 || cellSize[ 1 ] < 1 || cellSize[ 2 ] < 1 )
			throw new IllegalArgumentException( "The cell size must have three positive entries." );

		this.cellSize = cellSize.clone();

		newCache();
	}

	@Override
	public ShearViewerSetupImgLoader< ?, ? > getSetupImgLoader( final int setupId )
	{
		open();

		// not computeIfAbsent: creating a setup loader asks the underlying loader, which may load other setups
		ShearViewerSetupImgLoader< ?, ? > setupImgLoader = setupImgLoaders.get( setupId );

		if ( setupImgLoader == null )
		{
			final ShearViewerSetupImgLoader< ?, ? > created = createSetupImgLoader( setupId );
			setupImgLoader = setupImgLoaders.putIfAbsent( setupId, created );

			if ( setupImgLoader == null )
				setupImgLoader = created;
		}

		return setupImgLoader;
	}

	private ShearViewerSetupImgLoader< ?, ? > createSetupImgLoader( final int setupId )
	{
		final ViewerSetupImgLoader< ?, ? > underlying = underlyingImgLoader.getSetupImgLoader( setupId );

		if ( !( underlying instanceof MultiResolutionSetupImgLoader ) )
			throw new IllegalStateException( "The setup image loader of view setup " + setupId + " (" + underlying.getClass().getSimpleName() + ") is not a multi-resolution setup image loader." );

		final BasicViewSetup setup = sequenceDescription.getViewSetups().get( setupId );
		final Shear shear = Shear.of( setup );

		// the XML lists a shear for the view setup that could not be read (the attribute is not registered)
		if ( shear == null && setup != null && setup.getAttributes().containsKey( Shear.NAME ) && setup.getAttributes().get( Shear.NAME ) == null )
			throw new IllegalStateException( "View setup " + setupId + " refers to a shear that was not read from the XML. Its attribute '" + Shear.NAME + "' is not registered (see Shear.checkAttributeRegistry()); load the dataset with XmlIoSpimData2." );

		return new ShearViewerSetupImgLoader<>( this, setupId, Cast.unchecked( underlying ), shear == null ? null : shear.geometry() );
	}

	/**
	 * Forgets the setup loaders (and with them the shear they were created with) and the cached canvas cells. To be
	 * called after the shear of a view setup was changed. Images that were handed out before keep showing the old
	 * canvas.
	 */
	public synchronized void reset()
	{
		setupImgLoaders.clear();
		logged.clear();

		newCache();
	}

	/**
	 * A new cache for the canvas cells: cells are found by (timepoint, view setup, level, index), so cells of another
	 * cell size or another shear must not be found by the images that are created from now on.
	 */
	private void newCache()
	{
		if ( isOpen )
			cache = new VolatileGlobalCellCache( queue );
	}

	/**
	 * @param setupId - a view setup
	 * @return the id of the first timepoint at which the view setup is not missing (the first timepoint if it is
	 * 		missing everywhere). The sizes of the pyramid levels of a view setup are taken from this timepoint.
	 */
	int firstAvailableTimepointId( final int setupId )
	{
		final Set< ViewId > missing = sequenceDescription.getMissingViews() == null ? null : sequenceDescription.getMissingViews().getMissingViews();

		for ( final TimePoint tp : sequenceDescription.getTimePoints().getTimePointsOrdered() )
			if ( missing == null || !missing.contains( new ViewId( tp.getId(), setupId ) ) )
				return tp.getId();

		return sequenceDescription.getTimePoints().getTimePointsOrdered().get( 0 ).getId();
	}

	/**
	 * Logs a message once per loader.
	 */
	void logOnce( final String message )
	{
		if ( logged.add( message ) )
			IOFunctions.println( "(" + new Date( System.currentTimeMillis() ) + "): " + message );
	}

	/**
	 * @return the cache of the canvas cells of all view setups, timepoints and levels
	 */
	VolatileGlobalCellCache cache()
	{
		open();
		return cache;
	}

	int[] cellSize()
	{
		return cellSize;
	}

	private void open()
	{
		if ( !isOpen )
		{
			synchronized ( this )
			{
				if ( isOpen )
					return;

				final int numFetcherThreads = requestedNumFetcherThreads >= 0
						? requestedNumFetcherThreads
						: Math.max( 1, Runtime.getRuntime().availableProcessors() );

				if ( requestedSharedQueue != null )
				{
					queue = requestedSharedQueue;
				}
				else
				{
					queue = new SharedQueue( numFetcherThreads );

					// one pool of fetcher threads for the canvas cells and for the images that are passed through
					// (no effect if the underlying loader is in use already)
					underlyingImgLoader.setCreatedSharedQueue( queue );
				}

				cache = new VolatileGlobalCellCache( queue );

				isOpen = true;
			}
		}
	}

	/**
	 * Touches the metadata of the wrapped loader in advance (N5 and OME-Zarr), as the split loader does.
	 *
	 * @param parallelism - the number of threads
	 * @return represents completion of the prefetching, or null if the wrapped loader does not support it
	 */
	public Future< Void > prefetch( final int parallelism )
	{
		if ( N5ImageLoader.class.isInstance( underlyingImgLoader ) )
			return ( ( N5ImageLoader ) underlyingImgLoader ).prefetch( parallelism );
		else if ( SplitViewerImgLoader.class.isInstance( underlyingImgLoader ) )
			return ( ( SplitViewerImgLoader ) underlyingImgLoader ).prefetch( parallelism );
		else
			return null;
	}

	@Override
	public synchronized void setNumFetcherThreads( final int n )
	{
		requestedNumFetcherThreads = n;
		underlyingImgLoader.setNumFetcherThreads( n );
	}

	@Override
	public synchronized void setCreatedSharedQueue( final SharedQueue createdSharedQueue )
	{
		requestedSharedQueue = createdSharedQueue;
		underlyingImgLoader.setCreatedSharedQueue( createdSharedQueue );
	}

	/**
	 * @return a cache control for the canvas cells of this loader and for the cache of the wrapped loader, whose
	 * 		volatile images are served for view setups and levels that are passed through
	 */
	@Override
	public CacheControl getCacheControl()
	{
		open();

		synchronized ( this )
		{
			if ( cacheControls == null )
			{
				// the queue of the canvas cells (for the next frame its pending requests become prefetch requests,
				// which is all the cache of the cells does as well)
				final CacheControl.CacheControls controls = new CacheControl.CacheControls();
				controls.addCacheControl( queue );

				final CacheControl underlying = underlyingImgLoader.getCacheControl();

				if ( underlying != null )
					controls.addCacheControl( underlying );

				cacheControls = controls;
			}

			return cacheControls;
		}
	}
}
