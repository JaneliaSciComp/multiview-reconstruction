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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;

import bdv.ViewerImgLoader;
import bdv.ViewerSetupImgLoader;
import bdv.cache.CacheControl;
import bdv.cache.SharedQueue;
import bdv.img.cache.VolatileGlobalCellCache;
import bdv.img.n5.N5ImageLoader;
import mpicbg.spim.data.generic.sequence.AbstractSequenceDescription;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.generic.sequence.BasicSetupImgLoader;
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
 * <li>The wrapped loader can be any image loader; {@link #getUnderlyingImgLoader()} gives it. The setup loaders of a
 * loader that is both a {@link ViewerImgLoader} and a {@link MultiResolutionImgLoader} (N5, OME-Zarr, HDF5) are used as
 * they are, with all their pyramid levels. The setup loaders of any other loader (raw files: the Bio-Formats file-list
 * loaders, the stack loaders; a shear can be specified on a dataset as it was defined) are served as one level, the
 * raw stack (with their own levels, should they have any), see {@link ShearBaseSetupImgLoader}. Such a loader must
 * read the raw stack, although the size of a sheared view setup is the canvas: a loader that takes the size of its
 * images from the view setup uses
 * {@link net.preibisch.mvrecon.fiji.spimdata.imgloaders.WrappedImgLoaders#rawSize(BasicViewSetup)}.</li>
 * <li>The canvas of a level is a lazily cached cell image (the same kind of image the N5 loader returns), whose cells
 * are filled by block copies from the raw level with the offset of each plane. Block-based code and prefetching
 * therefore see an ordinary cell image. The volatile version shares the cells.</li>
 * <li>Pyramid levels with a z factor that averaged planes more than 1 pixel apart are skipped
 * ({@link net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry#acceptsLevel(double[])}), so the levels of a sheared
 * view setup can be fewer than those of the wrapped loader. {@link #getHiddenMipmapResolutions(int)} lists them,
 * {@link #describeHiddenLevels(Collection)} says it in a few lines for many view setups.</li>
 * </ul>
 */
public class ShearViewerImgLoader implements ViewerImgLoader, MultiResolutionImgLoader
{
	/**
	 * The size of the cells of the canvas images of new loaders. Flat cells: a cell of k planes needs a raw range that
	 * is {@code n * (k - 1)} pixels wider than itself.
	 */
	public static int[] defaultCellSize = new int[] { 256, 256, 1 };

	final BasicImgLoader underlyingImgLoader;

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
	 * @param underlyingImgLoader - the loader of the raw stacks (N5, OME-Zarr, HDF5 or any other viewer image loader)
	 * @param sequenceDescription - the sequence description this loader is (or will be) the image loader of; the shear
	 * 		of every view setup is read from its view setups when the setup is first asked for
	 */
	public ShearViewerImgLoader( final ViewerImgLoader underlyingImgLoader, final AbstractSequenceDescription< ?, ?, ? > sequenceDescription )
	{
		this( ( BasicImgLoader ) underlyingImgLoader, sequenceDescription );
	}

	/**
	 * @param underlyingImgLoader - the loader of the raw stacks, of any kind: a multi-resolution viewer image loader
	 * 		(N5, OME-Zarr, HDF5) is served with its pyramid, any other loader (raw files) as one level
	 * @param sequenceDescription - the sequence description this loader is (or will be) the image loader of; the shear
	 * 		of every view setup is read from its view setups when the setup is first asked for
	 */
	public ShearViewerImgLoader( final BasicImgLoader underlyingImgLoader, final AbstractSequenceDescription< ?, ?, ? > sequenceDescription )
	{
		if ( underlyingImgLoader == null || sequenceDescription == null )
			throw new IllegalArgumentException( "The loader of sheared views needs an underlying image loader and a sequence description." );

		// it would re-index the canvas of the loader below, whose size is not the raw size of the shear
		if ( underlyingImgLoader instanceof ShearViewerImgLoader )
			throw new IllegalArgumentException( "The image loader is the loader of sheared views already; it cannot be wrapped by another one (reset() makes it follow a changed shear)." );

		this.underlyingImgLoader = underlyingImgLoader;
		this.sequenceDescription = sequenceDescription;
	}

	/**
	 * @return the wrapped loader of the raw stacks
	 */
	public BasicImgLoader getUnderlyingImgLoader()
	{
		return underlyingImgLoader;
	}

	/** the wrapped loader as a viewer image loader (fetcher threads, queue, cache control), null if it is none */
	private ViewerImgLoader underlyingViewerImgLoader()
	{
		return underlyingImgLoader instanceof ViewerImgLoader ? ( ViewerImgLoader ) underlyingImgLoader : null;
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
		final BasicSetupImgLoader< ? > base = underlyingImgLoader.getSetupImgLoader( setupId );

		if ( base == null )
			throw new IllegalStateException( "The image loader that the sheared views wrap (" + underlyingImgLoader.getClass().getSimpleName() + ") has no setup image loader for view setup " + setupId + "." );

		// a viewer and multi-resolution setup loader (N5, OME-Zarr, HDF5) as it is; any other with what it has: its one
		// image as the only level (raw files), or its levels without volatile images
		final ViewerSetupImgLoader< ?, ? > underlying = base instanceof ViewerSetupImgLoader && base instanceof MultiResolutionSetupImgLoader
				? ( ViewerSetupImgLoader< ?, ? > ) base
				: new ShearBaseSetupImgLoader<>( Cast.unchecked( base ) );

		final BasicViewSetup setup = sequenceDescription.getViewSetups().get( setupId );
		final Shear shear = Shear.of( setup );

		// the XML lists a shear for the view setup that could not be read (the attribute is not registered)
		if ( shear == null && setup != null && setup.getAttributes().containsKey( Shear.NAME ) && setup.getAttributes().get( Shear.NAME ) == null )
			throw new IllegalStateException( "View setup " + setupId + " refers to a shear that was not read from the XML. Its attribute '" + Shear.NAME + "' is not registered (see Shear.checkAttributeRegistry()); load the dataset with XmlIoSpimData2." );

		return new ShearViewerSetupImgLoader<>( this, setupId, Cast.unchecked( underlying ), shear == null ? null : shear.geometry() );
	}

	/**
	 * The pyramid levels of the wrapped loader that are hidden for a view setup: levels with a z factor that averaged
	 * planes which the shear of the view setup puts more than 1 pixel apart
	 * ({@link ShearViewerSetupImgLoader#getHiddenMipmapResolutions()}). It follows from the shear the setup loader was
	 * created with: call {@link #reset()} after the shear of a view setup was changed.
	 *
	 * @param setupId - a view setup
	 * @return the downsampling factors of its hidden levels; empty if it is not sheared or all levels are served
	 */
	public double[][] getHiddenMipmapResolutions( final int setupId )
	{
		return getSetupImgLoader( setupId ).getHiddenMipmapResolutions();
	}

	/**
	 * Says in a few lines which pyramid levels of the wrapped loader are hidden for which view setups
	 * ({@link #getHiddenMipmapResolutions(int)}): one line for all view setups that have the same number of levels below
	 * and the same hidden ones, e.g.
	 *
	 * <pre>
	 * Sheared views: 3 of 6 resolution levels of view setups 0-1 cannot be used with their shear ({16,16,2}, {32,32,4}, {64,64,8}: they average planes that are more than 1 pixel apart) and are hidden; resave the dataset to rebuild them.
	 * </pre>
	 *
	 * Nothing is logged here, the caller prints the lines. The levels of every view setup are asked from the wrapped
	 * loader, images are not opened.
	 *
	 * @param setupIds - the ids of the view setups to look at, null = all view setups of the sequence description
	 * @return the lines; empty if no level of these view setups is hidden
	 */
	public List< String > describeHiddenLevels( final Collection< Integer > setupIds )
	{
		final TreeSet< Integer > ids = new TreeSet<>( setupIds != null ? setupIds : sequenceDescription.getViewSetups().keySet() );

		// (number of levels below, hidden levels) -> view setups, in the order of the first view setup
		final LinkedHashMap< String, List< Integer > > groups = new LinkedHashMap<>();
		final LinkedHashMap< String, double[][] > hiddenOfGroup = new LinkedHashMap<>();
		final LinkedHashMap< String, Integer > levelsOfGroup = new LinkedHashMap<>();

		for ( final int id : ids )
		{
			final ShearViewerSetupImgLoader< ?, ? > setupImgLoader = getSetupImgLoader( id );
			final double[][] hidden = setupImgLoader.getHiddenMipmapResolutions();

			if ( hidden.length == 0 )
				continue;

			final int numLevels = setupImgLoader.getUnderlyingSetupImgLoader().numMipmapLevels();
			final String key = numLevels + ":" + Arrays.deepToString( hidden );

			groups.computeIfAbsent( key, k -> new ArrayList<>() ).add( id );
			hiddenOfGroup.putIfAbsent( key, hidden );
			levelsOfGroup.putIfAbsent( key, numLevels );
		}

		final ArrayList< String > lines = new ArrayList<>();

		for ( final Map.Entry< String, List< Integer > > group : groups.entrySet() )
		{
			final double[][] hidden = hiddenOfGroup.get( group.getKey() );
			final boolean oneSetup = group.getValue().size() == 1;
			final boolean oneLevel = hidden.length == 1;

			final StringBuilder factors = new StringBuilder();

			for ( final double[] f : hidden )
				factors.append( factors.length() == 0 ? "" : ", " ).append( factorsToString( f ) );

			lines.add( "Sheared views: " + hidden.length + " of " + levelsOfGroup.get( group.getKey() ) + " resolution levels of view setup" + ( oneSetup ? " " : "s " ) + rangesToString( group.getValue() ) +
					" cannot be used with " + ( oneSetup ? "its" : "their" ) + " shear (" + factors + ": " + ( oneLevel ? "it averages" : "they average" ) + " planes that are more than 1 pixel apart) and " +
					( oneLevel ? "is" : "are" ) + " hidden; resave the dataset to rebuild " + ( oneLevel ? "it" : "them" ) + "." );
		}

		return lines;
	}

	/** {16,16,2}; factors that are not whole numbers as they are */
	private static String factorsToString( final double[] factors )
	{
		final StringBuilder s = new StringBuilder( "{" );

		for ( int d = 0; d < factors.length; ++d )
		{
			if ( d > 0 )
				s.append( "," );

			if ( factors[ d ] == Math.rint( factors[ d ] ) && Math.abs( factors[ d ] ) < 1e15 )
				s.append( ( long ) factors[ d ] );
			else
				s.append( factors[ d ] );
		}

		return s.append( "}" ).toString();
	}

	/** ascending ids as ids and ranges: 0-3, 8, 10-11 */
	private static String rangesToString( final List< Integer > ascendingIds )
	{
		final StringBuilder s = new StringBuilder();

		for ( int i = 0; i < ascendingIds.size(); )
		{
			int j = i;

			while ( j + 1 < ascendingIds.size() && ascendingIds.get( j + 1 ) == ascendingIds.get( j ) + 1 )
				++j;

			if ( s.length() > 0 )
				s.append( ", " );

			s.append( ascendingIds.get( i ) );

			if ( j > i )
				s.append( "-" ).append( ascendingIds.get( j ) );

			i = j + 1;
		}

		return s.toString();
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
					if ( underlyingViewerImgLoader() != null )
						underlyingViewerImgLoader().setCreatedSharedQueue( queue );
				}

				cache = new VolatileGlobalCellCache( queue );

				isOpen = true;
			}
		}
	}

	/**
	 * Touches the metadata of the wrapped loader in advance (N5 and OME-Zarr), as the split loader does. There is nothing
	 * to do for other loaders.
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

		if ( underlyingViewerImgLoader() != null )
			underlyingViewerImgLoader().setNumFetcherThreads( n );
	}

	@Override
	public synchronized void setCreatedSharedQueue( final SharedQueue createdSharedQueue )
	{
		requestedSharedQueue = createdSharedQueue;

		if ( underlyingViewerImgLoader() != null )
			underlyingViewerImgLoader().setCreatedSharedQueue( createdSharedQueue );
	}

	/**
	 * @return a cache control for the canvas cells of this loader and for the cache of the wrapped loader (if it is a
	 * 		viewer image loader), whose volatile images are served for view setups and levels that are passed through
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

				final CacheControl underlying = underlyingViewerImgLoader() == null ? null : underlyingViewerImgLoader().getCacheControl();

				if ( underlying != null )
					controls.addCacheControl( underlying );

				cacheControls = controls;
			}

			return cacheControls;
		}
	}
}
