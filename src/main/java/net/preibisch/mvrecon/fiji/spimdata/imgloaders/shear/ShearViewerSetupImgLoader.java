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

import bdv.ViewerSetupImgLoader;
import bdv.img.cache.SimpleCacheArrayLoader;
import mpicbg.spim.data.generic.sequence.ImgLoaderHint;
import mpicbg.spim.data.sequence.MultiResolutionSetupImgLoader;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.Dimensions;
import net.imglib2.FinalDimensions;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.Volatile;
import net.imglib2.blocks.PrimitiveBlocks;
import net.imglib2.blocks.PrimitiveBlocks.OnFallback;
import net.imglib2.blocks.SubArrayCopy;
import net.imglib2.cache.volatiles.CacheHints;
import net.imglib2.cache.volatiles.LoadingStrategy;
import net.imglib2.img.basictypeaccess.AccessFlags;
import net.imglib2.img.basictypeaccess.ArrayDataAccessFactory;
import net.imglib2.img.basictypeaccess.array.ArrayDataAccess;
import net.imglib2.img.cell.CellGrid;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.NativeType;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;

/**
 * The images of one view setup of a {@link ShearViewerImgLoader}.
 *
 * <p>
 * For a sheared view setup it serves the canvas of every accepted pyramid level
 * ({@link ShearGeometry.Level#canvasSize()}): canvas pixel (X, Y, Z) of a level is raw level pixel
 * (X - planeOffset( x, Z ), Y - planeOffset( y, Z ), Z) and 0 where that is outside the raw level. Its levels are the
 * levels of the wrapped loader that pass {@link ShearGeometry#acceptsLevel(double[])} (level 0 always does), its level
 * transforms map canvas pixels of a level to canvas pixels of level 0
 * ({@link ShearGeometry.Level#levelTransform(AffineTransform3D)}), its image size is the canvas of level 0. A level
 * whose integer shear is 0 in x and y is the raw level itself and is handed out as the wrapped loader returns it.
 * </p>
 *
 * <p>
 * For a view setup without a shear every call is forwarded to the wrapped setup loader.
 * </p>
 *
 * <p>
 * The wrapped setup loader is the one of the wrapped image loader if that is a viewer and multi-resolution setup loader
 * (N5, OME-Zarr, HDF5). Any other setup loader (raw files: the Bio-Formats file-list loaders, the stack loaders) is
 * wrapped as a {@link ShearBaseSetupImgLoader} first, which serves its image as the one level there is; the canvas of
 * such a view is filled from that image in the same way, cell by cell, the stack is never copied as a whole.
 * </p>
 *
 * <p>
 * The sizes of the raw levels are assumed to be the same at all timepoints of a view setup (as a view setup has one
 * size); they are taken from the first timepoint at which the view is not missing.
 * </p>
 */
public class ShearViewerSetupImgLoader< T extends NativeType< T >, V extends Volatile< T > & NativeType< V > > implements ViewerSetupImgLoader< T, V >, MultiResolutionSetupImgLoader< T >
{
	final ShearViewerImgLoader imgLoader;
	final int setupId;
	final ViewerSetupImgLoader< T, V > underlyingSetupImgLoader;

	/** null: the view setup is not sheared, everything is passed through */
	final ShearGeometry geometry;

	// the following are set by init() for a sheared view setup
	private volatile boolean initialized = false;
	private int[] baseLevels;
	private double[][] mipmapResolutions;
	private AffineTransform3D[] mipmapTransforms;
	private ShearGeometry.Level[] levels;
	private Dimensions[] sizes;

	/**
	 * @param imgLoader - the loader this setup loader belongs to (cache, cell size, log)
	 * @param setupId - the id of the view setup
	 * @param underlyingSetupImgLoader - the setup loader of the raw stacks, which must also be a
	 * 		{@link MultiResolutionSetupImgLoader} (any other setup loader as a {@link ShearBaseSetupImgLoader})
	 * @param geometry - the shear of the view setup, or null if it is not sheared
	 */
	public ShearViewerSetupImgLoader(
			final ShearViewerImgLoader imgLoader,
			final int setupId,
			final ViewerSetupImgLoader< T, V > underlyingSetupImgLoader,
			final ShearGeometry geometry )
	{
		if ( !( underlyingSetupImgLoader instanceof MultiResolutionSetupImgLoader ) )
			throw new IllegalArgumentException( "The underlying setup image loader must be a multi-resolution setup image loader." );

		this.imgLoader = imgLoader;
		this.setupId = setupId;
		this.underlyingSetupImgLoader = underlyingSetupImgLoader;
		this.geometry = geometry;
	}

	/** @return whether the view setup is sheared; if not, every call is forwarded to the wrapped setup loader */
	public boolean isSheared() { return geometry != null; }

	/** @return the shear of the view setup, or null if it is not sheared */
	public ShearGeometry getGeometry() { return geometry; }

	/**
	 * @return the setup loader of the raw stacks: the one of the wrapped image loader, or the
	 * 		{@link ShearBaseSetupImgLoader} around it if that is not a viewer and multi-resolution setup loader
	 */
	public ViewerSetupImgLoader< T, V > getUnderlyingSetupImgLoader() { return underlyingSetupImgLoader; }

	/**
	 * @param level - a level of this setup loader
	 * @return the level of the wrapped setup loader it is served from (they differ once a level was skipped)
	 */
	public int getUnderlyingLevel( final int level )
	{
		if ( geometry == null )
			return level;

		init();
		return baseLevels[ level ];
	}

	/**
	 * @param level - a level of this setup loader
	 * @return the geometry of the level (integer shear, canvas, mapping to raw level pixels), or null if the view setup
	 * 		is not sheared
	 */
	public ShearGeometry.Level getLevelGeometry( final int level )
	{
		if ( geometry == null )
			return null;

		init();
		return levels[ level ];
	}

	/**
	 * The levels of the wrapped setup loader that this setup loader does not serve: levels with a z factor that
	 * averaged planes which the shear of the view setup puts more than 1 pixel apart
	 * ({@link ShearGeometry#acceptsLevel(double[])}). Nothing is read and nothing is logged; it follows from the shear
	 * this setup loader was created with ({@link ShearViewerImgLoader#reset()} after the shear of a view setup was
	 * changed) and the levels the wrapped setup loader lists.
	 *
	 * @return the downsampling factors of the hidden levels, in the order of the wrapped setup loader; empty if the view
	 * 		setup is not sheared or all levels are served
	 */
	public double[][] getHiddenMipmapResolutions()
	{
		if ( geometry == null )
			return new double[ 0 ][];

		final double[][] baseResolutions = underlyingSetupImgLoader.getMipmapResolutions();
		final ArrayList< double[] > hidden = new ArrayList<>();

		for ( int b = 0; b < baseResolutions.length; ++b )
			if ( !servesBaseLevel( b, baseResolutions[ b ] ) )
				hidden.add( baseResolutions[ b ].clone() );

		return hidden.toArray( new double[ 0 ][] );
	}

	/** level 0 is the raw stack the shear is defined on; any other level has to pass the rule for existing levels */
	private boolean servesBaseLevel( final int baseLevel, final double[] factors )
	{
		return baseLevel == 0 || geometry.acceptsLevel( factors );
	}

	@SuppressWarnings( "unchecked" )
	private MultiResolutionSetupImgLoader< T > underlyingMultiResolution()
	{
		return ( MultiResolutionSetupImgLoader< T > ) underlyingSetupImgLoader;
	}

	/**
	 * The raw image of a level to read from. Of a setup loader that was wrapped to become a viewer and multi-resolution
	 * setup loader (raw files) the image that is shared by everything that only reads
	 * ({@link ShearBaseSetupImgLoader#sharedImage(int, int)}): such a loader may read a whole stack per request.
	 */
	@SuppressWarnings( "unchecked" )
	private RandomAccessibleInterval< T > rawImage( final int timepointId, final int baseLevel )
	{
		if ( underlyingSetupImgLoader instanceof ShearBaseSetupImgLoader )
			return ( ( ShearBaseSetupImgLoader< T, V > ) underlyingSetupImgLoader ).sharedImage( timepointId, baseLevel );
		else
			return underlyingSetupImgLoader.getImage( timepointId, baseLevel );
	}

	/**
	 * Reads the levels of the wrapped loader once: which are accepted, their sizes, and the level transforms.
	 */
	private void init()
	{
		if ( initialized )
			return;

		synchronized ( this )
		{
			if ( initialized )
				return;

			final double[][] baseResolutions = underlyingSetupImgLoader.getMipmapResolutions();
			final AffineTransform3D[] baseTransforms = underlyingSetupImgLoader.getMipmapTransforms();
			final int timepointId = imgLoader.firstAvailableTimepointId( setupId );

			final ArrayList< Integer > accepted = new ArrayList<>();

			for ( int b = 0; b < baseResolutions.length; ++b )
			{
				if ( servesBaseLevel( b, baseResolutions[ b ] ) )
					accepted.add( b );
				else
					imgLoader.logOnce( "Sheared views: the pyramid level " + Arrays.toString( baseResolutions[ b ] ) + " is skipped for views with a shear of (" +
							geometry.shearX() + ", " + geometry.shearY() + ") px/plane, it averaged planes that are more than 1 px apart." );
			}

			final int numLevels = accepted.size();

			final int[] baseLevels = new int[ numLevels ];
			final double[][] mipmapResolutions = new double[ numLevels ][];
			final AffineTransform3D[] mipmapTransforms = new AffineTransform3D[ numLevels ];
			final ShearGeometry.Level[] levels = new ShearGeometry.Level[ numLevels ];
			final Dimensions[] sizes = new Dimensions[ numLevels ];

			for ( int l = 0; l < numLevels; ++l )
			{
				final int b = accepted.get( l );
				final long[] rawLevelSize = rawLevelSize( timepointId, b );

				if ( b == 0 && !Arrays.equals( rawLevelSize, geometry.rawSize() ) )
					throw new IllegalStateException( "The raw size stored with the shear of view setup " + setupId + " " + Arrays.toString( geometry.rawSize() ) +
							" is not the size of its image " + Arrays.toString( rawLevelSize ) + " as the image loader below the loader of sheared views reports it" +
							( Arrays.equals( rawLevelSize, geometry.level0().canvasSize() ) && !geometry.level0().isIdentity() ?
									" (that is the size of the view setup: an image loader that takes the size of its images from the view setup has to use WrappedImgLoaders.rawSize)" : "" ) + "." );

				baseLevels[ l ] = b;
				mipmapResolutions[ l ] = baseResolutions[ b ].clone();
				levels[ l ] = geometry.level( baseResolutions[ b ], rawLevelSize );
				mipmapTransforms[ l ] = levels[ l ].levelTransform( baseTransforms[ b ] );
				sizes[ l ] = new FinalDimensions( levels[ l ].canvasSize() );
			}

			imgLoader.cache().ensureNumPriorities( numLevels );

			this.baseLevels = baseLevels;
			this.mipmapResolutions = mipmapResolutions;
			this.mipmapTransforms = mipmapTransforms;
			this.levels = levels;
			this.sizes = sizes;

			initialized = true;
		}
	}

	/** the size of a raw level as the wrapped loader reports it, from the image itself if it does not */
	private long[] rawLevelSize( final int timepointId, final int baseLevel )
	{
		final Dimensions size = underlyingMultiResolution().getImageSize( timepointId, baseLevel );

		if ( size != null )
			return size.dimensionsAsLongArray();
		else
			return rawImage( timepointId, baseLevel ).dimensionsAsLongArray();
	}

	@Override
	public RandomAccessibleInterval< T > getImage( final int timepointId, final ImgLoaderHint... hints )
	{
		if ( geometry == null )
			return underlyingSetupImgLoader.getImage( timepointId, hints );

		return getImage( timepointId, 0, hints );
	}

	@Override
	public RandomAccessibleInterval< T > getImage( final int timepointId, final int level, final ImgLoaderHint... hints )
	{
		if ( geometry == null )
			return underlyingSetupImgLoader.getImage( timepointId, level, hints );

		init();

		if ( levels[ level ].isIdentity() )
			return underlyingSetupImgLoader.getImage( timepointId, baseLevels[ level ], hints );

		return createCanvas( timepointId, level, LoadingStrategy.BLOCKING, getImageType() );
	}

	@Override
	public RandomAccessibleInterval< V > getVolatileImage( final int timepointId, final int level, final ImgLoaderHint... hints )
	{
		if ( geometry == null )
			return underlyingSetupImgLoader.getVolatileImage( timepointId, level, hints );

		init();

		if ( levels[ level ].isIdentity() )
			return underlyingSetupImgLoader.getVolatileImage( timepointId, baseLevels[ level ], hints );

		final V volatileType = getVolatileImageType();

		if ( volatileType == null )
			throw new UnsupportedOperationException( "The images of view setup " + setupId + " have no volatile type." );

		return createCanvas( timepointId, level, LoadingStrategy.BUDGETED, volatileType );
	}

	/**
	 * The canvas of a level as a cell image backed by the cache of the loader. The plain and the volatile image of a
	 * (timepoint, level) share their cells.
	 */
	private < S extends NativeType< S >, A extends ArrayDataAccess< A > > RandomAccessibleInterval< S > createCanvas( final int timepointId, final int level, final LoadingStrategy loadingStrategy, final S type )
	{
		// (a loader of any kind can be below: its pixels have to be stored in arrays to be copied into the cells)
		final Object imageType = getImageType();

		if ( !( imageType instanceof NativeType ) )
			throw new UnsupportedOperationException( "The images of view setup " + setupId + " have the pixel type " + ( imageType == null ? "null" : imageType.getClass().getSimpleName() ) +
					", which the loader of sheared views cannot re-index (it is not a native type)." );

		final int priority = levels.length - 1 - level;
		final CacheHints cacheHints = new CacheHints( loadingStrategy, priority, false );
		final int[] cellSize = imgLoader.cellSize().clone();
		final CellGrid grid = new CellGrid( levels[ level ].canvasSize(), cellSize );

		return imgLoader.cache().createImg( grid, timepointId, setupId, level, cacheHints, new CanvasCellLoader< A >( timepointId, level, cellSize ), type );
	}

	/**
	 * Fills the cells of the canvas of one (timepoint, level): for every plane of the cell, the part of the raw plane
	 * that falls into the cell is copied as one block; the rest of the cell stays 0. A cell that holds only padding
	 * does not read the raw image.
	 */
	private class CanvasCellLoader< A extends ArrayDataAccess< A > > implements SimpleCacheArrayLoader< A >
	{
		private final int timepointId;
		private final int level;
		private final int[] cellSize;
		private final ShearGeometry.Level g;
		private final A access;

		// the raw level is opened when the first cell with data is loaded
		private volatile PrimitiveBlocks< T > blocks;
		private long[] actualSize;

		// held for as long as this loader lives (the image a loader of raw files shares among its readers is kept only
		// while someone holds it)
		@SuppressWarnings( "unused" )
		private RandomAccessibleInterval< T > heldRawImage;

		CanvasCellLoader( final int timepointId, final int level, final int[] cellSize )
		{
			this.timepointId = timepointId;
			this.level = level;
			this.cellSize = cellSize;
			this.g = levels[ level ];
			this.access = ArrayDataAccessFactory.get( getImageType().getNativeTypeFactory().getPrimitiveType(), AccessFlags.setOf( AccessFlags.VOLATILE ) );
		}

		private PrimitiveBlocks< T > blocks()
		{
			if ( blocks == null )
			{
				synchronized ( this )
				{
					if ( blocks != null )
						return blocks;

					RandomAccessibleInterval< T > raw = rawImage( timepointId, baseLevels[ level ] );
					heldRawImage = raw;

					if ( !Views.isZeroMin( raw ) )
						raw = Views.zeroMin( raw );

					// what the raw image of this timepoint really holds
					actualSize = raw.dimensionsAsLongArray();

					if ( !Arrays.equals( actualSize, g.rawSize() ) )
						imgLoader.logOnce( "WARNING: the image of view setup " + setupId + ", timepoint " + timepointId + ", level " + Arrays.toString( g.factors() ) +
								" has the size " + Arrays.toString( actualSize ) + ", expected was " + Arrays.toString( g.rawSize() ) + ". Pixels that are missing are 0." );

					PrimitiveBlocks< T > b;

					try
					{
						b = PrimitiveBlocks.of( raw, OnFallback.FAIL );
					}
					catch ( final IllegalArgumentException e )
					{
						imgLoader.logOnce( "WARNING: the images of the loader that the sheared views wrap cannot be copied as blocks, they are copied pixel by pixel (slow): " + e.getMessage() );
						b = PrimitiveBlocks.of( raw, OnFallback.ACCEPT );
					}

					blocks = b.threadSafe();
				}
			}

			return blocks;
		}

		@Override
		public A loadArray( final long[] gridPosition, final int[] cellDimensions )
		{
			// zeros
			final A array = access.createArray( ( int ) Intervals.numElements( cellDimensions ) );
			final Object data = array.getCurrentStorageArray();

			final long cellMinX = gridPosition[ 0 ] * cellSize[ 0 ];
			final long cellMinY = gridPosition[ 1 ] * cellSize[ 1 ];
			final long cellMinZ = gridPosition[ 2 ] * cellSize[ 2 ];

			final long[] rawSize = g.rawSize();

			final long[] srcPos = new long[ 3 ];
			final int[] size = new int[] { 0, 0, 1 };
			final int[] zero = new int[ 3 ];
			final int[] destPos = new int[ 3 ];

			Object tmp = null;
			int tmpLength = 0;

			for ( int dz = 0; dz < cellDimensions[ 2 ]; ++dz )
			{
				final long z = cellMinZ + dz;

				// canvas = raw + planeOffset: the part of the raw plane that falls into the cell
				final long ox = g.planeOffset( 0, z );
				final long oy = g.planeOffset( 1, z );

				final long x0 = Math.max( cellMinX - ox, 0 );
				final long y0 = Math.max( cellMinY - oy, 0 );
				long x1 = Math.min( cellMinX + cellDimensions[ 0 ] - 1 - ox, rawSize[ 0 ] - 1 );
				long y1 = Math.min( cellMinY + cellDimensions[ 1 ] - 1 - oy, rawSize[ 1 ] - 1 );

				// only padding in this plane of the cell
				if ( x1 < x0 || y1 < y0 )
					continue;

				final PrimitiveBlocks< T > blocks = blocks();

				x1 = Math.min( x1, actualSize[ 0 ] - 1 );
				y1 = Math.min( y1, actualSize[ 1 ] - 1 );

				if ( x1 < x0 || y1 < y0 || z > actualSize[ 2 ] - 1 )
					continue;

				srcPos[ 0 ] = x0;
				srcPos[ 1 ] = y0;
				srcPos[ 2 ] = z;

				size[ 0 ] = ( int ) ( x1 - x0 + 1 );
				size[ 1 ] = ( int ) ( y1 - y0 + 1 );

				if ( cellDimensions[ 2 ] == 1 && size[ 0 ] == cellDimensions[ 0 ] && size[ 1 ] == cellDimensions[ 1 ] )
				{
					// the plane fills the (flat) cell
					blocks.copy( srcPos, data, size );
				}
				else
				{
					final int length = size[ 0 ] * size[ 1 ];

					if ( tmp == null || tmpLength < length )
					{
						tmpLength = Math.max( length, ( int ) Math.min( cellDimensions[ 0 ], rawSize[ 0 ] ) * ( int ) Math.min( cellDimensions[ 1 ], rawSize[ 1 ] ) );
						tmp = access.createArray( tmpLength ).getCurrentStorageArray();
					}

					blocks.copy( srcPos, tmp, size );

					destPos[ 0 ] = ( int ) ( x0 + ox - cellMinX );
					destPos[ 1 ] = ( int ) ( y0 + oy - cellMinY );
					destPos[ 2 ] = dz;

					// row segments of the plane into the cell
					SubArrayCopy.copy( tmp, size, zero, data, cellDimensions, destPos, size );
				}
			}

			return array;
		}
	}

	@Override
	public T getImageType()
	{
		return underlyingSetupImgLoader.getImageType();
	}

	@Override
	public V getVolatileImageType()
	{
		return underlyingSetupImgLoader.getVolatileImageType();
	}

	/**
	 * @return the size of the level-0 canvas for a sheared view setup (what the view setup has as its size), otherwise
	 * 		what the wrapped loader reports
	 */
	@Override
	public Dimensions getImageSize( final int timepointId )
	{
		if ( geometry == null )
			return underlyingMultiResolution().getImageSize( timepointId );

		return getImageSize( timepointId, 0 );
	}

	/**
	 * @return the size of the canvas of the level for a sheared view setup (it is not the level-0 canvas divided by
	 * 		the factors), otherwise what the wrapped loader reports
	 */
	@Override
	public Dimensions getImageSize( final int timepointId, final int level )
	{
		if ( geometry == null )
			return underlyingMultiResolution().getImageSize( timepointId, level );

		init();
		return sizes[ level ];
	}

	/**
	 * @return the voxel size the wrapped loader reports, null if it reports none. The z voxel size of a sheared view is
	 * 		the plane spacing along the optical axis: that is what the view setup has and what a container written by the
	 * 		resave reports; a loader of raw files that reads the voxel size from the file reports what the file says
	 */
	@Override
	public VoxelDimensions getVoxelSize( final int timepointId )
	{
		return underlyingMultiResolution().getVoxelSize( timepointId );
	}

	/**
	 * @return the downsampling factors of the levels that are served: for a sheared view setup those of the wrapped
	 * 		loader that pass {@link ShearGeometry#acceptsLevel(double[])}
	 */
	@Override
	public double[][] getMipmapResolutions()
	{
		if ( geometry == null )
			return underlyingSetupImgLoader.getMipmapResolutions();

		init();
		return mipmapResolutions;
	}

	/**
	 * @return for a sheared view setup the transforms from canvas pixels of a level to canvas pixels of level 0
	 * 		({@link ShearGeometry.Level#levelTransform(AffineTransform3D)}); they carry a shear term
	 */
	@Override
	public AffineTransform3D[] getMipmapTransforms()
	{
		if ( geometry == null )
			return underlyingSetupImgLoader.getMipmapTransforms();

		init();
		return mipmapTransforms;
	}

	@Override
	public int numMipmapLevels()
	{
		if ( geometry == null )
			return underlyingSetupImgLoader.numMipmapLevels();

		init();
		return levels.length;
	}
}
