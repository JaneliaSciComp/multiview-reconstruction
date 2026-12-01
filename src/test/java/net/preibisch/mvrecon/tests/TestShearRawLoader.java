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
package net.preibisch.mvrecon.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.GzipCompression;
import org.janelia.saalfeldlab.n5.N5Reader;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import bdv.BigDataViewer;
import bdv.ViewerImgLoader;
import bdv.ViewerSetupImgLoader;
import bdv.cache.CacheControl;
import bdv.img.n5.N5ImageLoader;
import bdv.tools.brightness.ConverterSetup;
import bdv.viewer.SourceAndConverter;
import ij.ImagePlus;
import ij.ImageStack;
import ij.io.FileSaver;
import ij.process.ShortProcessor;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.generic.sequence.BasicSetupImgLoader;
import mpicbg.spim.data.generic.sequence.ImgLoaderHint;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.MissingViews;
import mpicbg.spim.data.sequence.MultiResolutionImgLoader;
import mpicbg.spim.data.sequence.MultiResolutionSetupImgLoader;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.SetupImgLoader;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.TimePoints;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.Cursor;
import net.imglib2.Dimensions;
import net.imglib2.FinalDimensions;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.blocks.PrimitiveBlocks;
import net.imglib2.blocks.PrimitiveBlocks.OnFallback;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.basictypeaccess.array.ShortArray;
import net.imglib2.img.cell.AbstractCellImg;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.type.volatiles.VolatileUnsignedShortType;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.datasetmanager.DatasetCreationUtils;
import net.preibisch.mvrecon.fiji.plugin.resave.ParametersResaveN5Api;
import net.preibisch.mvrecon.fiji.plugin.resave.Resave_N5Api;
import net.preibisch.mvrecon.fiji.plugin.resave.ShearResave;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.AllenOMEZarrLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.FileMapImgLoaderLOCI;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.StackImgLoaderIJ;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.WrappedImgLoaders;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.filemap2.FileMapEntry;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.filemap2.FileMapImgLoaderLOCI2;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.flatfield.MultiResolutionFlatfieldCorrectionWrappedImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearBaseSetupImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerSetupImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.n5api.N5ApiTools;
import util.URITools;

/**
 * The loader of sheared views ({@link ShearViewerImgLoader}) around image loaders that are neither viewer nor
 * multi-resolution image loaders: a shear that is specified on a dataset as it was defined, whose images are still raw
 * files. On real 16-bit TIFF stacks in a temporary directory, read through the virtual Bio-Formats file-list loader
 * ({@link FileMapImgLoaderLOCI2}, what "define dataset" builds by default), the one that reads whole stacks
 * ({@link FileMapImgLoaderLOCI}) and the ImageJ stack loader ({@link StackImgLoaderIJ}), with views of different sizes,
 * a shear in x, a negative one in x together with one in y, an unsheared view and one whose shear is below half a
 * pixel. Every pixel holds a value that identifies it (never 0), so a canvas can be checked pixel by pixel. Also: the
 * XML round trip, the resave of such a dataset to N5 and OME-Zarr, the pyramid levels that are hidden for a shear, and
 * bases of other kinds.
 */
public class TestShearRawLoader
{
	@TempDir
	Path tempDir;

	/**
	 * Bio-Formats is asked for its readers once per stack that is opened and logs, at debug level, a stack trace for a
	 * reader that does not fit and hundreds of lines about native libraries each time: these loggers only from INFO on
	 * (if the logging is logback, as in this build; otherwise nothing is changed).
	 */
	@BeforeAll
	static void quietBioFormats()
	{
		try
		{
			final Class< ? > level = Class.forName( "ch.qos.logback.classic.Level" );

			for ( final String name : new String[] { "loci", "org.scijava.nativelib" } )
			{
				final Object logger = LoggerFactory.getLogger( name );
				logger.getClass().getMethod( "setLevel", level ).invoke( logger, level.getField( "INFO" ).get( null ) );
			}
		}
		catch ( final Throwable t )
		{}
	}

	static final String UNIT = "micrometer";

	/** the image loaders of raw files */
	enum RawFiles
	{
		/** the virtual Bio-Formats file-list loader: what the dataset definition builds by default */
		VIRTUAL( FileMapImgLoaderLOCI2.class, "spimreconstruction.filemap2" ),

		/** the Bio-Formats file-list loader that reads whole stacks (the dataset definition without virtual loading) */
		FILE_LIST( FileMapImgLoaderLOCI.class, "spimreconstruction.filelist" ),

		/** the ImageJ stack loader: files by a name pattern, their sizes and voxel sizes from the files */
		STACK_IJ( StackImgLoaderIJ.class, "spimreconstruction.stack.ij" );

		final Class< ? > loaderClass;
		final String format;

		RawFiles( final Class< ? > loaderClass, final String format )
		{
			this.loaderClass = loaderClass;
			this.format = format;
		}
	}

	/** larger than 256 px in x, so that a resave proposes more than one resolution level */
	static final long[][] SIZES = new long[][] { { 300, 200, 10 }, { 280, 260, 8 }, { 270, 150, 6 }, { 64, 48, 5 } };
	static final double[][] VOXELS = new double[][] { { 0.1, 0.1, 0.5 }, { 0.2, 0.1, 0.6 }, { 0.1, 0.1, 0.4 }, { 0.1, 0.1, 0.5 } };

	/** in x; negative in x and positive in y; none; below half a pixel per plane (sheared, but nothing is re-indexed) */
	static final double[][] SHEARS = new double[][] { { 2.4, 0 }, { -3, 1.6 }, null, { 0.3, -0.2 } };
	static final int[] TIMEPOINTS = new int[] { 0, 1 };

	/** the value of a pixel of a raw level: 1 ... 65535 */
	static int value( final int tp, final int setup, final int level, final long x, final long y, final long z )
	{
		long h = x * 73856093L ^ y * 19349663L ^ z * 83492791L ^ level * 50331653L ^ setup * 12582917L ^ tp * 786433L;
		h ^= ( h >>> 13 );

		return 1 + ( int ) Math.floorMod( h, 65535L );
	}

	static File tiff( final Path dir, final int tp, final int setup )
	{
		return dir.resolve( "stack_tp" + tp + "_setup" + setup + ".tif" ).toFile();
	}

	/** a 16-bit TIFF stack as ImageJ writes it */
	static void writeTiff( final File file, final long[] size, final int tp, final int setup )
	{
		final int w = ( int ) size[ 0 ], h = ( int ) size[ 1 ], d = ( int ) size[ 2 ];
		final ImageStack stack = new ImageStack( w, h );

		for ( int z = 0; z < d; ++z )
		{
			final short[] pixels = new short[ w * h ];

			for ( int y = 0; y < h; ++y )
				for ( int x = 0; x < w; ++x )
					pixels[ x + w * y ] = ( short ) value( tp, setup, 0, x, y, z );

			stack.addSlice( "", new ShortProcessor( w, h, pixels, null ) );
		}

		assertTrue( new FileSaver( new ImagePlus( file.getName(), stack ) ).saveAsTiffStack( file.getAbsolutePath() ) );
	}

	static double minResolution()
	{
		double min = Double.MAX_VALUE;

		for ( final double[] v : VOXELS )
			for ( final double d : v )
				min = Math.min( min, d );

		return min;
	}

	/**
	 * An ordinary dataset as a dataset definition makes it: one TIFF stack per view, the view setups with the sizes of
	 * the stacks, a calibration per view.
	 *
	 * @param files - the image loader that reads the stacks
	 */
	static SpimData2 rawDataset( final Path dir, final RawFiles files ) throws Exception
	{
		Files.createDirectories( dir );

		final ArrayList< ViewSetup > setups = new ArrayList<>();

		for ( int s = 0; s < SIZES.length; ++s )
			setups.add( new ViewSetup( s, "setup " + s, new FinalDimensions( SIZES[ s ] ), new FinalVoxelDimensions( UNIT, VOXELS[ s ] ), new Tile( s ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) ) );

		final ArrayList< TimePoint > tps = new ArrayList<>();
		for ( final int tp : TIMEPOINTS )
			tps.add( new TimePoint( tp ) );

		final SequenceDescription seq = new SequenceDescription( new TimePoints( tps ), setups, null, new MissingViews( new HashSet<>() ) );

		final Map< ViewId, FileMapEntry > fileMap = new HashMap<>();

		for ( int s = 0; s < SIZES.length; ++s )
			for ( final int tp : TIMEPOINTS )
			{
				writeTiff( tiff( dir, tp, s ), SIZES[ s ], tp, s );
				fileMap.put( new ViewId( tp, s ), new FileMapEntry( tiff( dir, tp, s ), 0, 0 ) );
			}

		switch ( files )
		{
		case VIRTUAL:
			seq.setImgLoader( new FileMapImgLoaderLOCI2( fileMap, seq, false ) );
			break;
		case FILE_LIST:
			seq.setImgLoader( new FileMapImgLoaderLOCI( fileMap, seq, false ) );
			break;
		default:
			// one file per timepoint and tile, the names of timepoint and tile in the file name
			seq.setImgLoader( new StackImgLoaderIJ( dir.toFile(), "stack_tp{t}_setup{x}.tif", 1, 0, 0, 0, 1, seq ) );
		}

		final ViewRegistrations registrations = DatasetCreationUtils.createViewRegistrations( seq.getViewDescriptions(), minResolution() );

		return new SpimData2( dir.toUri(), seq, registrations, new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
	}

	/**
	 * What specifying a shear does to a dataset as far as its images are concerned: the shear and the raw size on the
	 * view setup, the canvas as its size, the calibration with the leftover, and the loader of sheared views around the
	 * image loader the dataset has.
	 */
	static void specifyShear( final SpimData2 data, final double[][] shears )
	{
		final SequenceDescription seq = data.getSequenceDescription();

		for ( int s = 0; s < shears.length; ++s )
		{
			if ( shears[ s ] == null )
				continue;

			final ViewSetup setup = seq.getViewSetups().get( s );
			final Shear shear = Shear.assign( seq.getViewSetupsOrdered(), setup, shears[ s ][ 0 ], shears[ s ][ 1 ], setup.getSize().dimensionsAsLongArray() );

			setup.setSize( new FinalDimensions( shear.geometry().level0().canvasSize() ) );
		}

		final Map< ViewId, ViewRegistration > registrations = data.getViewRegistrations().getViewRegistrations();
		registrations.putAll( DatasetCreationUtils.createViewRegistrations( seq.getViewDescriptions(), minResolution() ).getViewRegistrations() );

		seq.setImgLoader( new ShearViewerImgLoader( seq.getImgLoader(), seq ) );
	}

	static ShearViewerImgLoader loader( final SpimData2 data )
	{
		return ( ShearViewerImgLoader ) data.getSequenceDescription().getImgLoader();
	}

	@SuppressWarnings( "unchecked" )
	static ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > setupLoader( final SpimData2 data, final int setup )
	{
		return ( ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > ) loader( data ).getSetupImgLoader( setup );
	}

	static ShearGeometry geometry( final int setup )
	{
		return SHEARS[ setup ] == null ? null : new ShearGeometry( SHEARS[ setup ][ 0 ], SHEARS[ setup ][ 1 ], SIZES[ setup ] );
	}

	static List< ViewId > allViews( final SpimData2 data )
	{
		final ArrayList< ViewId > views = new ArrayList<>();

		for ( final ViewId v : data.getSequenceDescription().getViewDescriptions().keySet() )
			views.add( new ViewId( v.getTimePointId(), v.getViewSetupId() ) );

		Collections.sort( views );

		return views;
	}

	/** the value a pixel of a served image must have: the raw pixel it comes from, 0 in the padding; g == null: the raw image */
	static int expected( final ShearGeometry.Level g, final long[] rawSize, final int tp, final int setup, final int baseLevel, final long x, final long y, final long z )
	{
		final long rx = g == null ? x : x - g.planeOffset( 0, z );
		final long ry = g == null ? y : y - g.planeOffset( 1, z );

		return ( rx >= 0 && rx < rawSize[ 0 ] && ry >= 0 && ry < rawSize[ 1 ] ) ? value( tp, setup, baseLevel, rx, ry, z ) : 0;
	}

	/**
	 * Every pixel of a served image equals the raw pixel it must come from and is 0 in the padding, and every raw pixel
	 * is in it.
	 *
	 * @param g - the geometry of the level, null = the image is the raw image
	 */
	static void assertCanvas( final RandomAccessibleInterval< UnsignedShortType > img, final ShearGeometry.Level g, final long[] rawSize, final int tp, final int setup, final int baseLevel )
	{
		assertArrayEquals( g == null ? rawSize : g.canvasSize(), img.dimensionsAsLongArray(), "size of the image of view setup " + setup );
		assertArrayEquals( new long[ 3 ], img.minAsLongArray() );

		final Cursor< UnsignedShortType > c = Views.iterable( img ).localizingCursor();

		long data = 0;

		while ( c.hasNext() )
		{
			c.fwd();

			final int expected = expected( g, rawSize, tp, setup, baseLevel, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) );

			if ( expected != c.get().get() )
				fail( "setup " + setup + ", timepoint " + tp + ", level " + baseLevel + ": pixel (" + c.getLongPosition( 0 ) + ", " + c.getLongPosition( 1 ) + ", " + c.getLongPosition( 2 ) +
						") is " + c.get().get() + ", expected " + expected );

			if ( expected != 0 )
				++data;
		}

		// every raw pixel is in the canvas (no value is 0)
		assertEquals( rawSize[ 0 ] * rawSize[ 1 ] * rawSize[ 2 ], data );
	}

	/**
	 * The volatile image holds the same pixels once they are valid, and all become valid (a viewer asks again frame by
	 * frame).
	 *
	 * @param validAtOnce - whether every pixel has to be valid when it is first looked at
	 */
	static void assertVolatile( final RandomAccessibleInterval< VolatileUnsignedShortType > vimg, final ShearGeometry.Level g, final long[] rawSize, final int tp, final int setup, final int baseLevel,
			final CacheControl cacheControl, final boolean validAtOnce ) throws InterruptedException
	{
		assertArrayEquals( g == null ? rawSize : g.canvasSize(), vimg.dimensionsAsLongArray() );

		final long deadline = System.currentTimeMillis() + 60000;

		while ( true )
		{
			boolean allValid = true;

			final Cursor< VolatileUnsignedShortType > c = Views.iterable( vimg ).localizingCursor();

			while ( c.hasNext() )
			{
				c.fwd();

				if ( !c.get().isValid() )
				{
					allValid = false;
					continue;
				}

				assertEquals( expected( g, rawSize, tp, setup, baseLevel, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ), c.get().get().get() );
			}

			if ( allValid )
				break;

			assertFalse( validAtOnce, "every pixel of the volatile image of view setup " + setup + " is valid at once" );

			if ( System.currentTimeMillis() > deadline )
				fail( "the volatile image of setup " + setup + " was not loaded within a minute" );

			// the next frame of a viewer
			cacheControl.prepareNextFrame();
			Thread.sleep( 10 );
		}
	}

	/**
	 * Everything a view setup of the sheared dataset on raw files must be: one level, the canvas as its size, every raw
	 * pixel at its place, the float image, and the loader below still reading the raw stack.
	 */
	static void assertRawSetup( final SpimData2 data, final int s, final RawFiles files )
	{
		final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = setupLoader( data, s );
		final ShearGeometry g = geometry( s );
		final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( s );
		final BasicImgLoader base = loader( data ).getUnderlyingImgLoader();

		assertSame( files.loaderClass, base.getClass() );

		// the setup loader below: the one of the file loader, wrapped to be a viewer and multi-resolution setup loader
		assertTrue( sil.getUnderlyingSetupImgLoader() instanceof ShearBaseSetupImgLoader );
		assertSame( base.getSetupImgLoader( s ), ( ( ShearBaseSetupImgLoader< ?, ? > ) sil.getUnderlyingSetupImgLoader() ).getBaseSetupImgLoader() );
		assertFalse( ( ( ShearBaseSetupImgLoader< ?, ? > ) sil.getUnderlyingSetupImgLoader() ).hasLevelsOfBase() );

		assertEquals( g != null, sil.isSheared() );
		assertEquals( g, sil.getGeometry() );

		// one level
		assertEquals( 1, sil.numMipmapLevels() );
		assertEquals( 1, sil.getMipmapResolutions().length );
		assertArrayEquals( new double[] { 1, 1, 1 }, sil.getMipmapResolutions()[ 0 ], 0 );
		assertEquals( 1, sil.getMipmapTransforms().length );
		assertArrayEquals( new AffineTransform3D().getRowPackedCopy(), sil.getMipmapTransforms()[ 0 ].getRowPackedCopy(), 0 );
		assertEquals( 0, sil.getUnderlyingLevel( 0 ) );
		assertEquals( 0, sil.getHiddenMipmapResolutions().length );

		assertTrue( sil.getImageType() instanceof UnsignedShortType );
		assertTrue( sil.getVolatileImageType() instanceof VolatileUnsignedShortType );

		// the view setup: the canvas as its size, the raw size with the shear; what the loader below has to read
		final long[] canvas = g == null ? SIZES[ s ] : g.level0().canvasSize();
		assertArrayEquals( canvas, setup.getSize().dimensionsAsLongArray() );
		assertArrayEquals( SIZES[ s ], WrappedImgLoaders.rawSize( setup ).dimensionsAsLongArray() );
		assertArrayEquals( SIZES[ s ], N5ApiTools.rawDimensions( setup ) );

		if ( g == null )
			assertSame( setup.getSize(), WrappedImgLoaders.rawSize( setup ) );

		for ( final int tp : TIMEPOINTS )
		{
			// the size is the canvas, as the view setup has it
			assertArrayEquals( canvas, sil.getImageSize( tp ).dimensionsAsLongArray() );
			assertArrayEquals( canvas, sil.getImageSize( tp, 0 ).dimensionsAsLongArray() );

			// the voxel size is what the loader of the files reports: the file-list loaders that of the view setup, the
			// stack loader that of the file (which has none)
			assertArrayEquals( files == RawFiles.STACK_IJ ? new double[] { 1, 1, 1 } : VOXELS[ s ], sil.getVoxelSize( tp ).dimensionsAsDoubleArray(), 0 );

			// every raw pixel at its place, zeros around it
			final RandomAccessibleInterval< UnsignedShortType > img = sil.getImage( tp );
			assertCanvas( img, g == null ? null : g.level0(), SIZES[ s ], tp, s, 0 );
			assertCanvas( sil.getImage( tp, 0 ), g == null ? null : g.level0(), SIZES[ s ], tp, s, 0 );

			// re-indexed lazily, as a cell image that is copied as blocks
			if ( g != null && !g.level0().isIdentity() )
			{
				assertTrue( img instanceof AbstractCellImg, "the canvas is a cell image" );
				PrimitiveBlocks.of( img, OnFallback.FAIL );
			}

			// the float image
			final RandomAccessibleInterval< FloatType > floatImg = sil.getFloatImage( tp, false );
			assertArrayEquals( canvas, floatImg.dimensionsAsLongArray() );

			final Cursor< FloatType > cf = Views.flatIterable( floatImg ).cursor();
			final Cursor< UnsignedShortType > cs = Views.flatIterable( img ).cursor();

			while ( cf.hasNext() )
				assertEquals( cs.next().get(), cf.next().get(), 0 );

			// the loader of the files: it reads the raw stack, and says so
			final SetupImgLoader< ? > raw = ( ( ImgLoader ) base ).getSetupImgLoader( s );
			assertArrayEquals( SIZES[ s ], raw.getImageSize( tp ).dimensionsAsLongArray(), "the size the loader of the files reports for view setup " + s );

			@SuppressWarnings( "unchecked" )
			final RandomAccessibleInterval< UnsignedShortType > rawImg = ( RandomAccessibleInterval< UnsignedShortType > ) raw.getImage( tp );
			assertCanvas( rawImg, null, SIZES[ s ], tp, s, 0 );
		}

		assertThrows( IndexOutOfBoundsException.class, () -> sil.getUnderlyingSetupImgLoader().getImage( 0, 1 ) );
	}

	void servedAsCanvas( final RawFiles files ) throws Exception
	{
		final SpimData2 data = rawDataset( tempDir.resolve( "raw" ), files );
		final ImgLoader fileLoader = data.getSequenceDescription().getImgLoader();
		final Class< ? > baseClass = files.loaderClass;

		assertSame( baseClass, fileLoader.getClass() );
		assertFalse( fileLoader instanceof ViewerImgLoader );
		assertFalse( fileLoader instanceof MultiResolutionImgLoader );

		// the dataset as it was defined: the loader has been used (it knows the sizes of its images) before the shear is specified
		for ( int s = 0; s < SIZES.length; ++s )
		{
			assertArrayEquals( SIZES[ s ], fileLoader.getSetupImgLoader( s ).getImageSize( 0 ).dimensionsAsLongArray() );

			@SuppressWarnings( "unchecked" )
			final RandomAccessibleInterval< UnsignedShortType > img = ( RandomAccessibleInterval< UnsignedShortType > ) fileLoader.getSetupImgLoader( s ).getImage( 1 );
			assertCanvas( img, null, SIZES[ s ], 1, s, 0 );
		}

		assertNull( ShearResave.refuseSheared( data, null, "Resaving as TIFF" ) );

		specifyShear( data, SHEARS );

		// the loader of the dataset: the loader of sheared views, both kinds of loader, around the same file loader
		final ImgLoader imgLoader = data.getSequenceDescription().getImgLoader();
		assertTrue( imgLoader instanceof ShearViewerImgLoader );
		assertTrue( imgLoader instanceof ViewerImgLoader && imgLoader instanceof MultiResolutionImgLoader );
		assertSame( fileLoader, loader( data ).getUnderlyingImgLoader() );
		assertSame( data.getSequenceDescription(), loader( data ).getSequenceDescription() );

		// looking below the wrapper
		assertSame( fileLoader, WrappedImgLoaders.below( imgLoader ) );
		assertSame( fileLoader, WrappedImgLoaders.belowShear( imgLoader ) );
		assertSame( fileLoader, WrappedImgLoaders.base( imgLoader ) );
		assertSame( fileLoader, WrappedImgLoaders.find( imgLoader, baseClass ) );
		assertSame( imgLoader, WrappedImgLoaders.find( imgLoader, ShearViewerImgLoader.class ) );
		assertNull( WrappedImgLoaders.find( imgLoader, N5ImageLoader.class ) );
		assertSame( fileLoader, N5ApiTools.rawImgLoader( imgLoader ) );

		// writers of the served image refuse it
		assertNotNull( ShearResave.refuseSheared( data, null, "Resaving as TIFF" ) );
		assertNull( ShearResave.refuseSheared( data, Arrays.asList( new ViewId( 0, 2 ) ), "Resaving as TIFF" ) );

		// the canvases with small cells, off the size of the planes
		loader( data ).setCellSize( new int[] { 64, 48, 1 } );
		loader( data ).setNumFetcherThreads( 2 );

		// volatile images first, nothing is loaded yet: those of the canvases are loaded in the background, the others
		// (an unsheared view, a level that is not re-indexed) are views of the image and valid at once
		final CacheControl cacheControl = loader( data ).getCacheControl();
		assertNotNull( cacheControl );

		for ( int s = 0; s < SIZES.length; ++s )
		{
			final ShearGeometry g = geometry( s );
			final boolean reindexed = g != null && !g.level0().isIdentity();
			final RandomAccessibleInterval< VolatileUnsignedShortType > vimg = setupLoader( data, s ).getVolatileImage( 1, 0 );

			assertEquals( reindexed, vimg instanceof AbstractCellImg );
			assertVolatile( vimg, g == null ? null : g.level0(), SIZES[ s ], 1, s, 0, cacheControl, !reindexed );
		}

		for ( int s = 0; s < SIZES.length; ++s )
			assertRawSetup( data, s, files );

		// the cells the plain images loaded are valid in the volatile images at once
		for ( int s = 0; s < SIZES.length; ++s )
			assertVolatile( setupLoader( data, s ).getVolatileImage( 0, 0 ), geometry( s ) == null ? null : geometry( s ).level0(), SIZES[ s ], 0, s, 0, cacheControl, true );

		// single pixels, their place worked out by hand
		// 2.4 -> 2 px per plane: raw pixel (3, 4, 5) is shifted by 2 * 5
		assertEquals( value( 0, 0, 0, 3, 4, 5 ), setupLoader( data, 0 ).getImage( 0 ).getAt( 3 + 10, 4, 5 ).get() );
		assertEquals( 0, setupLoader( data, 0 ).getImage( 0 ).getAt( 9, 4, 5 ).get() );
		assertEquals( value( 0, 0, 0, 299, 4, 5 ), setupLoader( data, 0 ).getImage( 0 ).getAt( 309, 4, 5 ).get() );
		assertEquals( 0, setupLoader( data, 0 ).getImage( 0 ).getAt( 310, 4, 5 ).get() );
		assertArrayEquals( new long[] { 300 + 2 * 9, 200, 10 }, setupLoader( data, 0 ).getImageSize( 0 ).dimensionsAsLongArray() );
		// (-3, 1.6) -> (-3, 2) with 8 planes: plane 7 is at x = 0, plane 5 is shifted by 3 * (7 - 5) in x and 2 * 5 in y
		assertEquals( value( 1, 1, 0, 3, 4, 5 ), setupLoader( data, 1 ).getImage( 1 ).getAt( 3 + 6, 4 + 10, 5 ).get() );
		assertEquals( value( 1, 1, 0, 3, 4, 7 ), setupLoader( data, 1 ).getImage( 1 ).getAt( 3, 4 + 14, 7 ).get() );
		assertEquals( value( 1, 1, 0, 3, 4, 0 ), setupLoader( data, 1 ).getImage( 1 ).getAt( 3 + 21, 4, 0 ).get() );
		assertArrayEquals( new long[] { 280 + 3 * 7, 260 + 2 * 7, 8 }, setupLoader( data, 1 ).getImageSize( 1 ).dimensionsAsLongArray() );
		// the unsheared view and the one that is not re-indexed
		assertEquals( value( 1, 2, 0, 3, 4, 5 ), setupLoader( data, 2 ).getImage( 1 ).getAt( 3, 4, 5 ).get() );
		assertEquals( value( 1, 3, 0, 3, 4, 4 ), setupLoader( data, 3 ).getImage( 1 ).getAt( 3, 4, 4 ).get() );
		assertTrue( setupLoader( data, 3 ).isSheared() && setupLoader( data, 3 ).getLevelGeometry( 0 ).isIdentity() );

		// nothing of the one level is hidden
		assertTrue( loader( data ).describeHiddenLevels( null ).isEmpty() );
		assertEquals( 0, loader( data ).getHiddenMipmapResolutions( 0 ).length );

		// BigDataViewer builds its sources: a plain and a volatile one per view setup, with the canvas
		final ArrayList< ConverterSetup > converterSetups = new ArrayList<>();
		final ArrayList< SourceAndConverter< ? > > sources = new ArrayList<>();
		BigDataViewer.initSetups( data, converterSetups, sources );

		assertEquals( SIZES.length, sources.size() );

		for ( int s = 0; s < SIZES.length; ++s )
		{
			final SourceAndConverter< ? > source = sources.get( s );
			final long[] canvas = data.getSequenceDescription().getViewSetups().get( s ).getSize().dimensionsAsLongArray();

			assertNotNull( source.asVolatile(), "BigDataViewer has a volatile source for view setup " + s );
			assertTrue( source.getSpimSource().getType() instanceof UnsignedShortType );
			assertTrue( source.asVolatile().getSpimSource().getType() instanceof VolatileUnsignedShortType );
			assertEquals( 1, source.getSpimSource().getNumMipmapLevels() );
			assertArrayEquals( canvas, source.getSpimSource().getSource( 0, 0 ).dimensionsAsLongArray() );
			assertArrayEquals( canvas, source.asVolatile().getSpimSource().getSource( 1, 0 ).dimensionsAsLongArray() );
		}
	}

	/**
	 * The virtual Bio-Formats file-list loader (what the dataset definition builds by default), below the loader of
	 * sheared views
	 */
	@Test
	public void virtualFileListLoader() throws Exception
	{
		servedAsCanvas( RawFiles.VIRTUAL );
	}

	/**
	 * The Bio-Formats file-list loader that reads whole stacks, below the loader of sheared views
	 */
	@Test
	public void fileListLoader() throws Exception
	{
		servedAsCanvas( RawFiles.FILE_LIST );
	}

	/**
	 * The ImageJ stack loader, which takes the sizes of its images from the files, below the loader of sheared views
	 */
	@Test
	public void stackLoader() throws Exception
	{
		servedAsCanvas( RawFiles.STACK_IJ );
	}

	void xmlRoundTrip( final RawFiles files ) throws Exception
	{
		final SpimData2 data = rawDataset( tempDir.resolve( "raw" ), files );
		final Class< ? > baseClass = files.loaderClass;

		specifyShear( data, SHEARS );

		final URI xml = tempDir.resolve( "raw" ).resolve( "dataset.xml" ).toUri();
		assertTrue( new XmlIoSpimData2().save( data, xml ) );

		// the XML names the loader of sheared views and, inside, the loader of the files
		final String text = new String( Files.readAllBytes( tempDir.resolve( "raw" ).resolve( "dataset.xml" ) ), StandardCharsets.UTF_8 );
		final int shearLoader = text.indexOf( "<ImageLoader format=\"shear.viewerimgloader\">" );
		final int fileLoader = text.indexOf( "<ImageLoader format=\"" + files.format + "\"" );

		assertTrue( shearLoader >= 0, text );
		assertTrue( fileLoader > shearLoader, text );
		assertTrue( text.contains( files == RawFiles.STACK_IJ ? "stack_tp{t}_setup{x}.tif" : "stack_tp1_setup2.tif" ), text );
		assertTrue( text.contains( "<Attributes name=\"shear\">" ), text );
		assertTrue( text.contains( "<nominalShear>-3.0 1.6</nominalShear>" ), text );
		assertTrue( text.contains( "<rawSize>300 200 10</rawSize>" ), text );

		// the sizes of the view setups in the XML are the canvases
		assertTrue( text.contains( "<size>318 200 10</size>" ), text );
		assertTrue( text.contains( "<size>301 274 8</size>" ), text );

		final SpimData2 loaded = new XmlIoSpimData2().load( xml );

		assertTrue( loaded.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );
		assertNotSame( loader( data ), loader( loaded ) );
		assertSame( baseClass, loader( loaded ).getUnderlyingImgLoader().getClass() );
		assertNotSame( loader( data ).getUnderlyingImgLoader(), loader( loaded ).getUnderlyingImgLoader() );
		assertSame( loaded.getSequenceDescription(), loader( loaded ).getSequenceDescription() );

		for ( int s = 0; s < SIZES.length; ++s )
		{
			final ViewSetup before = data.getSequenceDescription().getViewSetups().get( s );
			final ViewSetup after = loaded.getSequenceDescription().getViewSetups().get( s );

			assertArrayEquals( before.getSize().dimensionsAsLongArray(), after.getSize().dimensionsAsLongArray() );
			assertEquals( ShearGeometry.of( before ), ShearGeometry.of( after ) );

			// the same pixels: the loader that was built from the XML reads the raw stacks
			assertRawSetup( loaded, s, files );

			for ( final int tp : TIMEPOINTS )
			{
				final Cursor< UnsignedShortType > a = Views.flatIterable( setupLoader( data, s ).getImage( tp ) ).cursor();
				final Cursor< UnsignedShortType > b = Views.flatIterable( setupLoader( loaded, s ).getImage( tp ) ).cursor();

				while ( a.hasNext() )
					assertEquals( a.next().get(), b.next().get() );

				// the calibration with the leftover
				assertArrayEquals(
						data.getViewRegistrations().getViewRegistration( tp, s ).getModel().getRowPackedCopy(),
						loaded.getViewRegistrations().getViewRegistration( tp, s ).getModel().getRowPackedCopy(), 0 );
			}
		}
	}

	/** XML round trip of a sheared dataset on raw files (the virtual loader) */
	@Test
	public void xmlRoundTripVirtualFileList() throws Exception
	{
		xmlRoundTrip( RawFiles.VIRTUAL );
	}

	/** XML round trip of a sheared dataset on raw files (the loader that reads whole stacks) */
	@Test
	public void xmlRoundTripFileList() throws Exception
	{
		xmlRoundTrip( RawFiles.FILE_LIST );
	}

	/** XML round trip of a sheared dataset on raw files (the ImageJ stack loader) */
	@Test
	public void xmlRoundTripStackLoader() throws Exception
	{
		xmlRoundTrip( RawFiles.STACK_IJ );
	}

	/** the parameters of a resave to dir/name.xml and dir/name.n5 (or .ome.zarr) with the levels the resave proposes */
	static ParametersResaveN5Api params( final Path dir, final String name, final StorageFormat format )
	{
		final ParametersResaveN5Api p = new ParametersResaveN5Api();

		dir.toFile().mkdirs();

		p.xmlURI = dir.resolve( name + ".xml" ).toUri();
		p.n5URI = dir.resolve( name + ( format == StorageFormat.N5 ? ".n5" : ".ome.zarr" ) ).toUri();
		p.format = format;
		p.compression = new GzipCompression( 1 );
		p.subdivisions = new int[][] { { 32, 32, 8 } };

		// large compute blocks: the loader that reads whole stacks reads one per compute block
		p.blockSizeFactor = new int[] { 8, 8, 2 };
		p.numCellCreatorThreads = 2;
		p.useSharding = format == StorageFormat.ZARR;

		return p;
	}

	/** the size the writer gives a level: the size of the previous one divided by the relative factors, rounded down */
	static long[] levelSize( final long[] rawSize, final int[][] factors, final int level )
	{
		final long[] size = rawSize.clone();

		for ( int l = 1; l <= level; ++l )
			for ( int d = 0; d < 3; ++d )
				size[ d ] /= factors[ l ][ d ] / factors[ l - 1 ][ d ];

		return size;
	}

	/**
	 * The resave of a dataset that is sheared already and whose images are raw files, without shear parameters: the
	 * container holds the raw stacks with the pyramid the resave proposes, the result is sheared as before and serves
	 * the same canvas.
	 */
	void resave( final RawFiles files, final StorageFormat format ) throws Exception
	{
		final SpimData2 data = rawDataset( tempDir.resolve( "raw" ), files );
		specifyShear( data, SHEARS );

		final ImgLoader loaderBefore = data.getSequenceDescription().getImgLoader();
		final ParametersResaveN5Api p = params( tempDir.resolve( "out" ), "resaved", format );

		assertNull( p.shear );
		assertNull( p.proposedMipmaps );

		final SpimData2 result = Resave_N5Api.resaveN5( data, allViews( data ), p, true );

		assertNotNull( result, "the resave of the sheared dataset on raw files" );
		assertNotSame( data, result );

		// the dataset that was resaved is as it was
		assertSame( loaderBefore, data.getSequenceDescription().getImgLoader() );

		for ( int s = 0; s < SIZES.length; ++s )
			assertEquals( geometry( s ), ShearGeometry.of( data.getSequenceDescription().getViewSetups().get( s ) ) );

		// the pyramid that was proposed: more than one level, the first is the raw stack
		assertNotNull( p.proposedMipmaps );
		final int[][] factors = N5ApiTools.mipMapInfoToDownsamplings( p.proposedMipmaps );

		assertTrue( factors.length >= 2, "the resave proposes a pyramid: " + Arrays.deepToString( factors ) );
		assertArrayEquals( new int[] { 1, 1, 1 }, factors[ 0 ] );

		// the container: raw stacks (the datasets have the raw sizes, not those of the canvases) with these levels
		final N5Reader n5 = URITools.instantiateN5Reader( format, p.n5URI );

		for ( int s = 0; s < SIZES.length; ++s )
			for ( final int tp : TIMEPOINTS )
				for ( int l = 0; l < factors.length; ++l )
				{
					final String dataset = N5ApiTools.createBDVPath( new ViewId( tp, s ), l, format );
					assertTrue( n5.datasetExists( dataset ), dataset );
					assertArrayEquals( levelSize( SIZES[ s ], factors, l ), Arrays.copyOf( n5.getDatasetAttributes( dataset ).getDimensions(), 3 ), dataset );
				}

		n5.close();

		for ( final SpimData2 d : new SpimData2[] { result, new XmlIoSpimData2().load( p.xmlURI ) } )
		{
			// still sheared, now around the loader of the container
			assertTrue( d.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );
			assertSame( format == StorageFormat.N5 ? N5ImageLoader.class : AllenOMEZarrLoader.class, loader( d ).getUnderlyingImgLoader().getClass() );
			assertSame( d.getSequenceDescription(), loader( d ).getSequenceDescription() );
			assertTrue( loader( d ).describeHiddenLevels( null ).isEmpty() );

			for ( int s = 0; s < SIZES.length; ++s )
			{
				final ViewSetup setup = d.getSequenceDescription().getViewSetups().get( s );
				final ShearGeometry g = geometry( s );
				final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = setupLoader( d, s );

				@SuppressWarnings( "unchecked" )
				final ViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > raw = ( ViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > ) loader( d ).getUnderlyingImgLoader().getSetupImgLoader( s );

				// the shear, the raw size and the canvas as before
				assertEquals( g, ShearGeometry.of( setup ) );
				assertArrayEquals( data.getSequenceDescription().getViewSetups().get( s ).getSize().dimensionsAsLongArray(), setup.getSize().dimensionsAsLongArray() );
				assertSame( raw, sil.getUnderlyingSetupImgLoader() );

				// the levels of the container, all served
				assertEquals( factors.length, raw.numMipmapLevels() );
				assertEquals( factors.length, sil.numMipmapLevels() );

				for ( int l = 0; l < factors.length; ++l )
					assertArrayEquals( new double[] { factors[ l ][ 0 ], factors[ l ][ 1 ], factors[ l ][ 2 ] }, sil.getMipmapResolutions()[ l ], 0 );

				for ( final int tp : TIMEPOINTS )
				{
					// level 0 in the container is the raw stack, pixel by pixel
					assertCanvas( raw.getImage( tp, 0 ), null, SIZES[ s ], tp, s, 0 );

					// the same canvas as the dataset on the files serves
					assertCanvas( sil.getImage( tp, 0 ), g == null ? null : g.level0(), SIZES[ s ], tp, s, 0 );

					final Cursor< UnsignedShortType > a = Views.flatIterable( setupLoader( data, s ).getImage( tp ) ).cursor();
					final Cursor< UnsignedShortType > b = Views.flatIterable( sil.getImage( tp ) ).cursor();

					while ( a.hasNext() )
						assertEquals( a.next().get(), b.next().get() );

					// the registrations are kept
					assertArrayEquals(
							data.getViewRegistrations().getViewRegistration( tp, s ).getModel().getRowPackedCopy(),
							d.getViewRegistrations().getViewRegistration( tp, s ).getModel().getRowPackedCopy(), 0 );
				}

				// a downsampled level is the average of the raw pixels, and its canvas holds it re-indexed with its own shear
				final int[] f = factors[ 1 ];
				final RandomAccessibleInterval< UnsignedShortType > level1 = raw.getImage( 1, 1 );
				assertArrayEquals( levelSize( SIZES[ s ], factors, 1 ), level1.dimensionsAsLongArray() );

				for ( final long[] q : new long[][] { { 0, 0, 0 }, { 5, 7, 1 }, { 20, 2, 2 } } )
				{
					double mean = 0;

					for ( int dz = 0; dz < f[ 2 ]; ++dz )
						for ( int dy = 0; dy < f[ 1 ]; ++dy )
							for ( int dx = 0; dx < f[ 0 ]; ++dx )
								mean += value( 1, s, 0, f[ 0 ] * q[ 0 ] + dx, f[ 1 ] * q[ 1 ] + dy, f[ 2 ] * q[ 2 ] + dz ) / ( double ) ( f[ 0 ] * f[ 1 ] * f[ 2 ] );

					assertEquals( mean, level1.getAt( q ).get(), 1.0 );

					final ShearGeometry.Level g1 = sil.getLevelGeometry( 1 );
					final long[] canvasPosition = g1 == null ? q : new long[] { q[ 0 ] + g1.planeOffset( 0, q[ 2 ] ), q[ 1 ] + g1.planeOffset( 1, q[ 2 ] ), q[ 2 ] };

					assertEquals( level1.getAt( q ).get(), sil.getImage( 1, 1 ).getAt( canvasPosition ).get() );
				}
			}
		}
	}

	/** the virtual loader (what the dataset definition builds), to N5 */
	@Test
	public void resaveToN5() throws Exception
	{
		resave( RawFiles.VIRTUAL, StorageFormat.N5 );
	}

	/** the virtual loader, to OME-Zarr */
	@Test
	public void resaveToOMEZarr() throws Exception
	{
		resave( RawFiles.VIRTUAL, StorageFormat.ZARR );
	}

	/** the loader that reads whole stacks, to N5 */
	@Test
	public void resaveFileListToN5() throws Exception
	{
		resave( RawFiles.FILE_LIST, StorageFormat.N5 );
	}

	// the pyramid of the test of hidden levels: several levels with a z factor
	static final long[] RAW = new long[] { 64, 48, 16 };
	static final double[][] FACTORS = new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 2 }, { 16, 16, 2 }, { 16, 16, 4 }, { 16, 16, 8 } };

	static long[] pyramidLevelSize( final int level )
	{
		return new long[] {
				( long ) Math.ceil( RAW[ 0 ] / FACTORS[ level ][ 0 ] ),
				( long ) Math.ceil( RAW[ 1 ] / FACTORS[ level ][ 1 ] ),
				( long ) Math.ceil( RAW[ 2 ] / FACTORS[ level ][ 2 ] ) };
	}

	/** raw stacks of RAW with the levels FACTORS as an N5 in BigDataViewer's layout, one timepoint */
	static void writePyramid( final File n5File, final int numSetups )
	{
		final N5Writer n5 = URITools.instantiateN5Writer( StorageFormat.N5, n5File.toURI() );

		for ( int setup = 0; setup < numSetups; ++setup )
		{
			n5.createGroup( "setup" + setup );
			n5.setAttribute( "setup" + setup, "downsamplingFactors", FACTORS );
			n5.setAttribute( "setup" + setup, "dataType", DataType.UINT16 );

			for ( int level = 0; level < FACTORS.length; ++level )
			{
				final ArrayImg< UnsignedShortType, ShortArray > img = ArrayImgs.unsignedShorts( pyramidLevelSize( level ) );
				final Cursor< UnsignedShortType > c = img.localizingCursor();

				while ( c.hasNext() )
				{
					c.fwd();
					c.get().set( value( 0, setup, level, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ) );
				}

				N5Utils.save( img, n5, "setup" + setup + "/timepoint0/s" + level, new int[] { 16, 16, 8 }, new GzipCompression() );
			}
		}

		n5.close();
	}

	/** a dataset on that N5 whose view setups have the given shears (null = none) */
	static SequenceDescription pyramidSequence( final File n5File, final double[][] shears )
	{
		writePyramid( n5File, shears.length );

		final ArrayList< ViewSetup > setups = new ArrayList<>();

		for ( int s = 0; s < shears.length; ++s )
		{
			final ViewSetup setup = new ViewSetup( s, "setup " + s, new FinalDimensions( RAW ), new FinalVoxelDimensions( UNIT, 0.1, 0.1, 0.5 ), new Tile( s ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );

			if ( shears[ s ] != null )
			{
				final Shear shear = Shear.assign( setups, setup, shears[ s ][ 0 ], shears[ s ][ 1 ], RAW );
				setup.setSize( new FinalDimensions( shear.geometry().level0().canvasSize() ) );
			}

			setups.add( setup );
		}

		return new SequenceDescription( new TimePoints( Collections.singletonList( new TimePoint( 0 ) ) ), setups );
	}

	/** the levels a view setup with that shear must serve, and every pixel of them */
	static void assertServedLevels( final ShearViewerImgLoader loader, final int s, final double[] shear, final int... servedBaseLevels )
	{
		@SuppressWarnings( "unchecked" )
		final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = ( ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > ) loader.getSetupImgLoader( s );
		final ShearGeometry g = shear == null ? null : new ShearGeometry( shear[ 0 ], shear[ 1 ], RAW );

		assertEquals( servedBaseLevels.length, sil.numMipmapLevels(), "levels of view setup " + s );
		assertEquals( servedBaseLevels.length, sil.getMipmapResolutions().length );
		assertEquals( servedBaseLevels.length, sil.getMipmapTransforms().length );
		assertEquals( FACTORS.length, sil.getUnderlyingSetupImgLoader().numMipmapLevels() );

		for ( int l = 0; l < servedBaseLevels.length; ++l )
		{
			final int b = servedBaseLevels[ l ];

			assertEquals( b, sil.getUnderlyingLevel( l ) );
			assertArrayEquals( FACTORS[ b ], sil.getMipmapResolutions()[ l ], 0 );

			final ShearGeometry.Level level = g == null ? null : g.level( FACTORS[ b ], pyramidLevelSize( b ) );

			if ( level != null )
				assertArrayEquals( level.levelTransform().getRowPackedCopy(), sil.getMipmapTransforms()[ l ].getRowPackedCopy(), 1e-12 );

			assertCanvas( sil.getImage( 0, l ), level, pyramidLevelSize( b ), 0, s, b );
		}

		// what is hidden is the rest
		final double[][] hidden = sil.getHiddenMipmapResolutions();
		assertEquals( FACTORS.length - servedBaseLevels.length, hidden.length );

		int h = 0;

		for ( int b = 0; b < FACTORS.length; ++b )
		{
			final int level = b;

			if ( Arrays.stream( servedBaseLevels ).noneMatch( served -> served == level ) )
				assertArrayEquals( FACTORS[ b ], hidden[ h++ ], 0 );
		}

		assertArrayEquals( hidden, loader.getHiddenMipmapResolutions( s ) );
	}

	/**
	 * Levels of a pyramid that do not fit the shear of a view setup (they averaged planes that the shear puts more than
	 * 1 pixel apart) are not served, and the loader says which, in a few lines for many view setups
	 */
	@Test
	public void hiddenLevels() throws Exception
	{
		// |s| * fz / fx <= 1 for a level with a z factor:
		// 13.52: (8,8,2) 3.38, (16,16,2) 1.69, (16,16,4) 3.38, (16,16,8) 6.76 -> all four hidden
		// 3:     (8,8,2) 0.75, (16,16,2) 0.375, (16,16,4) 0.75, (16,16,8) 1.5 -> the last one hidden
		// (0,-1) in y: at most 0.5 -> nothing hidden
		final double[][] shears = new double[][] { { 13.52, 0 }, { 13.52, 0 }, { 3, 0 }, null, { 0, -1 }, { -13.52, 0 }, { 3, 0 }, { 13.52, 0 } };

		final File n5File = tempDir.resolve( "pyramid.n5" ).toFile();
		final SequenceDescription seq = pyramidSequence( n5File, shears );
		final ShearViewerImgLoader loader = new ShearViewerImgLoader( new N5ImageLoader( n5File.toURI(), seq ), seq );
		seq.setImgLoader( loader );

		// asking for the hidden levels reads no image and needs no sizes
		assertEquals( 4, loader.getHiddenMipmapResolutions( 0 ).length );
		assertArrayEquals( new double[] { 8, 8, 2 }, loader.getHiddenMipmapResolutions( 0 )[ 0 ], 0 );
		assertArrayEquals( new double[] { 16, 16, 8 }, loader.getHiddenMipmapResolutions( 0 )[ 3 ], 0 );
		assertEquals( 0, loader.getHiddenMipmapResolutions( 3 ).length );

		assertServedLevels( loader, 0, shears[ 0 ], 0, 1, 2 );
		assertServedLevels( loader, 1, shears[ 1 ], 0, 1, 2 );
		assertServedLevels( loader, 2, shears[ 2 ], 0, 1, 2, 3, 4, 5 );
		assertServedLevels( loader, 3, shears[ 3 ], 0, 1, 2, 3, 4, 5, 6 );
		assertServedLevels( loader, 4, shears[ 4 ], 0, 1, 2, 3, 4, 5, 6 );
		assertServedLevels( loader, 5, shears[ 5 ], 0, 1, 2 );
		assertServedLevels( loader, 6, shears[ 6 ], 0, 1, 2, 3, 4, 5 );
		assertServedLevels( loader, 7, shears[ 7 ], 0, 1, 2 );

		// the lines for the log: one per set of hidden levels, the view setups as ranges
		final String four = "Sheared views: 4 of 7 resolution levels of view setups 0-1, 5, 7 cannot be used with their shear ({8,8,2}, {16,16,2}, {16,16,4}, {16,16,8}: " +
				"they average planes that are more than 1 pixel apart) and are hidden; resave the dataset to rebuild them.";
		final String one = "Sheared views: 1 of 7 resolution levels of view setups 2, 6 cannot be used with their shear ({16,16,8}: " +
				"it averages planes that are more than 1 pixel apart) and is hidden; resave the dataset to rebuild it.";

		assertEquals( Arrays.asList( four, one ), loader.describeHiddenLevels( null ) );
		assertEquals( loader.describeHiddenLevels( null ), loader.describeHiddenLevels( seq.getViewSetups().keySet() ) );

		// some of the view setups
		assertEquals(
				Arrays.asList( "Sheared views: 4 of 7 resolution levels of view setup 5 cannot be used with its shear ({8,8,2}, {16,16,2}, {16,16,4}, {16,16,8}: " +
						"they average planes that are more than 1 pixel apart) and are hidden; resave the dataset to rebuild them." ),
				loader.describeHiddenLevels( Arrays.asList( 3, 5, 4 ) ) );
		assertEquals(
				Arrays.asList( "Sheared views: 1 of 7 resolution levels of view setup 6 cannot be used with its shear ({16,16,8}: " +
						"it averages planes that are more than 1 pixel apart) and is hidden; resave the dataset to rebuild it." ),
				loader.describeHiddenLevels( Collections.singleton( 6 ) ) );

		// nothing hidden: nothing to say
		assertTrue( loader.describeHiddenLevels( Arrays.asList( 3, 4 ) ).isEmpty() );
		assertTrue( loader.describeHiddenLevels( Collections.emptyList() ).isEmpty() );

		// a thousand view setups with two shears give two lines
		final double[][] many = new double[ 1000 ][];

		for ( int s = 0; s < many.length; ++s )
			many[ s ] = s < 600 ? new double[] { 13.52, 0 } : new double[] { 3, 0 };

		final ArrayList< ViewSetup > manySetups = new ArrayList<>();

		for ( int s = 0; s < many.length; ++s )
		{
			// (they all read the levels of view setup 0 to 7 of the container: only the lists of levels are asked)
			final ViewSetup setup = new ViewSetup( s, null, new FinalDimensions( RAW ), new FinalVoxelDimensions( UNIT, 0.1, 0.1, 0.5 ), new Tile( s ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );
			Shear.assign( manySetups, setup, many[ s ][ 0 ], many[ s ][ 1 ], RAW );
			manySetups.add( setup );
		}

		final SequenceDescription manySeq = new SequenceDescription( new TimePoints( Collections.singletonList( new TimePoint( 0 ) ) ), manySetups );
		final ShearViewerImgLoader manyLoader = new ShearViewerImgLoader( new LevelsOnly( many.length ), manySeq );
		final List< String > lines = manyLoader.describeHiddenLevels( null );

		assertEquals( 2, lines.size() );
		assertTrue( lines.get( 0 ).startsWith( "Sheared views: 4 of 7 resolution levels of view setups 0-599 cannot be used with their shear ({8,8,2}, " ), lines.get( 0 ) );
		assertTrue( lines.get( 1 ).startsWith( "Sheared views: 1 of 7 resolution levels of view setups 600-999 cannot be used with their shear ({16,16,8}: " ), lines.get( 1 ) );

		// no image was asked for
		assertEquals( 0, ( ( LevelsOnly ) manyLoader.getUnderlyingImgLoader() ).images.get() );

		// after the shear of a view setup changed and the loader was reset
		Shear.assign( seq.getViewSetupsOrdered(), seq.getViewSetups().get( 6 ), 13.52, 0, RAW );
		assertEquals( 1, loader.getHiddenMipmapResolutions( 6 ).length );
		loader.reset();
		assertEquals( 4, loader.getHiddenMipmapResolutions( 6 ).length );
		assertTrue( loader.describeHiddenLevels( null ).get( 0 ).contains( "view setups 0-1, 5-7 " ), loader.describeHiddenLevels( null ).get( 0 ) );
		assertEquals( 2, loader.describeHiddenLevels( null ).size() );
	}

	/** a multi-resolution loader that only lists the levels FACTORS and counts the images that are asked for */
	static class LevelsOnly implements MultiResolutionImgLoader
	{
		final int numSetups;
		final AtomicInteger images = new AtomicInteger();

		LevelsOnly( final int numSetups )
		{
			this.numSetups = numSetups;
		}

		@Override
		public MultiResolutionSetupImgLoader< UnsignedShortType > getSetupImgLoader( final int setupId )
		{
			return new MultiResolutionSetupImgLoader< UnsignedShortType >()
			{
				@Override
				public RandomAccessibleInterval< UnsignedShortType > getImage( final int timepointId, final int level, final ImgLoaderHint... hints )
				{
					images.incrementAndGet();
					return ArrayImgs.unsignedShorts( pyramidLevelSize( level ) );
				}

				@Override
				public RandomAccessibleInterval< UnsignedShortType > getImage( final int timepointId, final ImgLoaderHint... hints )
				{
					return getImage( timepointId, 0, hints );
				}

				@Override
				public double[][] getMipmapResolutions() { return FACTORS; }

				@Override
				public AffineTransform3D[] getMipmapTransforms()
				{
					final AffineTransform3D[] transforms = new AffineTransform3D[ FACTORS.length ];
					Arrays.setAll( transforms, i -> new AffineTransform3D() );
					return transforms;
				}

				@Override
				public int numMipmapLevels() { return FACTORS.length; }

				@Override
				public UnsignedShortType getImageType() { return new UnsignedShortType(); }

				@Override
				public Dimensions getImageSize( final int timepointId, final int level )
				{
					images.incrementAndGet();
					return new FinalDimensions( pyramidLevelSize( level ) );
				}

				@Override
				public VoxelDimensions getVoxelSize( final int timepointId ) { return null; }
			};
		}
	}

	/**
	 * A base whose levels all fit reports nothing; a multi-resolution loader that is no viewer loader (here the
	 * multi-resolution flat-field correction, switched off, around the N5 loader) is served with its levels, the hidden
	 * ones left out, and gets volatile images
	 */
	@Test
	public void multiResolutionBaseThatIsNoViewerLoader() throws Exception
	{
		final double[][] shears = new double[][] { { 0, -1 }, { 13.52, 0 }, null, { 0.2, 0 } };

		final File n5File = tempDir.resolve( "pyramid.n5" ).toFile();
		final SequenceDescription seq = pyramidSequence( n5File, shears );

		final MultiResolutionFlatfieldCorrectionWrappedImgLoader flatfield = new MultiResolutionFlatfieldCorrectionWrappedImgLoader( new N5ImageLoader( n5File.toURI(), seq ), false );
		flatfield.setActive( false );

		assertFalse( flatfield instanceof ViewerImgLoader );

		final ShearViewerImgLoader loader = new ShearViewerImgLoader( flatfield, seq );
		seq.setImgLoader( loader );

		assertSame( flatfield, loader.getUnderlyingImgLoader() );
		assertSame( flatfield, WrappedImgLoaders.belowShear( loader ) );
		assertTrue( WrappedImgLoaders.base( loader ) instanceof N5ImageLoader );

		assertServedLevels( loader, 0, shears[ 0 ], 0, 1, 2, 3, 4, 5, 6 );
		assertServedLevels( loader, 1, shears[ 1 ], 0, 1, 2 );
		assertServedLevels( loader, 2, shears[ 2 ], 0, 1, 2, 3, 4, 5, 6 );
		assertServedLevels( loader, 3, shears[ 3 ], 0, 1, 2, 3, 4, 5, 6 );

		assertEquals(
				Arrays.asList( "Sheared views: 4 of 7 resolution levels of view setup 1 cannot be used with its shear ({8,8,2}, {16,16,2}, {16,16,4}, {16,16,8}: " +
						"they average planes that are more than 1 pixel apart) and are hidden; resave the dataset to rebuild them." ),
				loader.describeHiddenLevels( null ) );

		// a view setup whose levels all fit, and an unsheared one: nothing to report
		assertTrue( loader.describeHiddenLevels( Arrays.asList( 0, 2, 3 ) ).isEmpty() );

		final CacheControl cacheControl = loader.getCacheControl();

		for ( int s = 0; s < shears.length; ++s )
		{
			@SuppressWarnings( "unchecked" )
			final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = ( ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > ) loader.getSetupImgLoader( s );
			final ShearGeometry g = shears[ s ] == null ? null : new ShearGeometry( shears[ s ][ 0 ], shears[ s ][ 1 ], RAW );

			assertTrue( sil.getUnderlyingSetupImgLoader() instanceof ShearBaseSetupImgLoader );
			assertTrue( ( ( ShearBaseSetupImgLoader< ?, ? > ) sil.getUnderlyingSetupImgLoader() ).hasLevelsOfBase() );
			assertTrue( sil.getVolatileImageType() instanceof VolatileUnsignedShortType );

			for ( int l = 0; l < sil.numMipmapLevels(); ++l )
			{
				final int b = sil.getUnderlyingLevel( l );
				final ShearGeometry.Level level = g == null ? null : g.level( FACTORS[ b ], pyramidLevelSize( b ) );

				// (a canvas is loaded in the background, unless the plain image has loaded its cells; anything else is valid at once)
				assertVolatile( sil.getVolatileImage( 0, l ), level, pyramidLevelSize( b ), 0, s, b, cacheControl, level == null || level.isIdentity() );
				assertArrayEquals( level == null ? pyramidLevelSize( b ) : level.canvasSize(), sil.getImageSize( 0, l ).dimensionsAsLongArray() );
			}
		}

		// the same dataset straight on the N5 loader: all levels of every view setup that fit, nothing else changes
		final SequenceDescription seq2 = pyramidSequence( tempDir.resolve( "pyramid2.n5" ).toFile(), shears );
		final ShearViewerImgLoader direct = new ShearViewerImgLoader( new N5ImageLoader( tempDir.resolve( "pyramid2.n5" ).toFile().toURI(), seq2 ), seq2 );

		assertEquals( loader.describeHiddenLevels( null ), direct.describeHiddenLevels( null ) );
		assertFalse( direct.getSetupImgLoader( 1 ).getUnderlyingSetupImgLoader() instanceof ShearBaseSetupImgLoader );
	}

	/** stacks in memory behind nothing but a BasicImgLoader, which counts how often a stack is asked for */
	static class Counting implements BasicImgLoader
	{
		final long[][] sizes;
		final AtomicInteger[] requests;

		Counting( final long[][] sizes )
		{
			this.sizes = sizes;
			this.requests = new AtomicInteger[ sizes.length ];
			Arrays.setAll( requests, i -> new AtomicInteger() );
		}

		@Override
		public BasicSetupImgLoader< UnsignedShortType > getSetupImgLoader( final int setupId )
		{
			return new BasicSetupImgLoader< UnsignedShortType >()
			{
				@Override
				public RandomAccessibleInterval< UnsignedShortType > getImage( final int timepointId, final ImgLoaderHint... hints )
				{
					requests[ setupId ].incrementAndGet();

					// a new stack for every request, as a loader of files reads it
					final ArrayImg< UnsignedShortType, ShortArray > img = ArrayImgs.unsignedShorts( sizes[ setupId ] );
					final Cursor< UnsignedShortType > c = img.localizingCursor();

					while ( c.hasNext() )
					{
						c.fwd();
						c.get().set( value( timepointId, setupId, 0, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ) );
					}

					return img;
				}

				@Override
				public UnsignedShortType getImageType() { return new UnsignedShortType(); }
			};
		}
	}

	static SequenceDescription memorySequence( final long[][] sizes, final double[][] shears )
	{
		final ArrayList< ViewSetup > setups = new ArrayList<>();

		for ( int s = 0; s < sizes.length; ++s )
		{
			final ViewSetup setup = new ViewSetup( s, "setup " + s, new FinalDimensions( sizes[ s ] ), new FinalVoxelDimensions( UNIT, 0.1, 0.1, 0.5 ), new Tile( s ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );

			if ( shears[ s ] != null )
			{
				final Shear shear = Shear.assign( setups, setup, shears[ s ][ 0 ], shears[ s ][ 1 ], sizes[ s ] );
				setup.setSize( new FinalDimensions( shear.geometry().level0().canvasSize() ) );
			}

			setups.add( setup );
		}

		return new SequenceDescription( new TimePoints( Collections.singletonList( new TimePoint( 0 ) ) ), setups );
	}

	/**
	 * Any image loader: one that is nothing but a BasicImgLoader (no sizes, no voxel sizes, no float images) is served
	 * as one level as well, and a stack it reads is shared by everything that only reads from it: it is never read
	 * once per canvas, let alone per cell
	 */
	@Test
	public void anyImgLoader() throws Exception
	{
		final long[][] sizes = new long[][] { { 50, 40, 9 }, { 30, 20, 4 } };
		final double[][] shears = new double[][] { { -2.4, 3 }, null };

		final Counting counting = new Counting( sizes );
		final SequenceDescription seq = memorySequence( sizes, shears );
		final ShearViewerImgLoader loader = new ShearViewerImgLoader( counting, seq );
		seq.setImgLoader( loader );

		loader.setCellSize( new int[] { 16, 16, 1 } );
		loader.setNumFetcherThreads( 2 );

		@SuppressWarnings( "unchecked" )
		final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sheared = ( ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > ) loader.getSetupImgLoader( 0 );
		@SuppressWarnings( "unchecked" )
		final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > plain = ( ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > ) loader.getSetupImgLoader( 1 );

		final ShearGeometry.Level g = new ShearGeometry( -2.4, 3, sizes[ 0 ] ).level0();

		assertEquals( 0, counting.requests[ 0 ].get() );

		// the canvas: its size comes from the stack itself (the loader cannot tell), the image is not read cell by cell
		assertEquals( 1, sheared.numMipmapLevels() );
		assertArrayEquals( g.canvasSize(), sheared.getImageSize( 0 ).dimensionsAsLongArray() );
		assertArrayEquals( new long[] { 50 + 2 * 8, 40 + 3 * 8, 9 }, g.canvasSize() );
		assertNull( sheared.getVoxelSize( 0 ) );

		final RandomAccessibleInterval< UnsignedShortType > canvas = sheared.getImage( 0 );
		assertTrue( canvas instanceof AbstractCellImg );
		assertCanvas( canvas, g, sizes[ 0 ], 0, 0, 0 );

		// one stack for the size, and at most one more for the many cells of the canvas (if the first one was let go)
		final int afterFirstCanvas = counting.requests[ 0 ].get();
		assertTrue( afterFirstCanvas >= 1 && afterFirstCanvas <= 2, afterFirstCanvas + " stacks were read" );

		// while that canvas is in use: other canvases of the view (other cells, the volatile one) read from the same stack
		loader.setCellSize( new int[] { 7, 5, 2 } );
		assertCanvas( sheared.getImage( 0 ), g, sizes[ 0 ], 0, 0, 0 );
		assertVolatile( sheared.getVolatileImage( 0, 0 ), g, sizes[ 0 ], 0, 0, 0, loader.getCacheControl(), true );

		loader.setCellSize( new int[] { 32, 3, 1 } );
		assertVolatile( sheared.getVolatileImage( 0, 0 ), g, sizes[ 0 ], 0, 0, 0, loader.getCacheControl(), false );
		assertCanvas( sheared.getImage( 0, 0 ), g, sizes[ 0 ], 0, 0, 0 );

		assertEquals( afterFirstCanvas, counting.requests[ 0 ].get() );

		// (the first canvas is in use until here)
		assertEquals( value( 0, 0, 0, 0, 0, 8 ), canvas.getAt( 0, 3 * 8, 8 ).get() );

		// float images through the conversion of the interface
		final RandomAccessibleInterval< FloatType > floatImg = sheared.getFloatImage( 0, false );
		assertEquals( value( 0, 0, 0, 0, 0, 8 ), floatImg.getAt( 0, 3 * 8, 8 ).get(), 0 );

		// the unsheared view setup: passed through, a new request each time, as the loader hands it out
		assertFalse( plain.isSheared() );
		assertNull( plain.getImageSize( 0 ) );
		assertCanvas( plain.getImage( 0 ), null, sizes[ 1 ], 0, 1, 0 );
		assertCanvas( plain.getImage( 0, 0 ), null, sizes[ 1 ], 0, 1, 0 );
		assertEquals( 2, counting.requests[ 1 ].get() );
		assertVolatile( plain.getVolatileImage( 0, 0 ), null, sizes[ 1 ], 0, 1, 0, loader.getCacheControl(), true );
		assertEquals( value( 0, 1, 0, 3, 4, 2 ), plain.getFloatImage( 0, false ).getAt( 3, 4, 2 ).get(), 0 );

		// it cannot be the loader of sheared views itself
		assertThrows( IllegalArgumentException.class, () -> new ShearViewerImgLoader( ( BasicImgLoader ) loader, seq ) );
		assertThrows( IllegalArgumentException.class, () -> new ShearViewerImgLoader( ( BasicImgLoader ) null, seq ) );
		assertThrows( IllegalArgumentException.class, () -> new ShearViewerImgLoader( counting, null ) );
	}

	/**
	 * A loader below the loader of sheared views that takes the size of its images from the view setup, and so reports
	 * the canvas, is refused with a message that says what to do
	 */
	@Test
	public void sizeFromTheViewSetupIsRefused()
	{
		final long[][] sizes = new long[][] { { 50, 40, 9 } };
		final SequenceDescription seq = memorySequence( sizes, new double[][] { { 2, 0 } } );
		final Counting counting = new Counting( sizes );

		final ImgLoader sizeFromSetup = new ImgLoader()
		{
			@Override
			public SetupImgLoader< UnsignedShortType > getSetupImgLoader( final int setupId )
			{
				return new SetupImgLoader< UnsignedShortType >()
				{
					@Override
					public RandomAccessibleInterval< UnsignedShortType > getImage( final int timepointId, final ImgLoaderHint... hints )
					{
						return counting.getSetupImgLoader( setupId ).getImage( timepointId, hints );
					}

					@Override
					public UnsignedShortType getImageType() { return new UnsignedShortType(); }

					@Override
					public RandomAccessibleInterval< FloatType > getFloatImage( final int timepointId, final boolean normalize, final ImgLoaderHint... hints ) { return null; }

					// not the raw size: the size of the view setup, which is the canvas
					@Override
					public Dimensions getImageSize( final int timepointId ) { return seq.getViewSetups().get( setupId ).getSize(); }

					@Override
					public VoxelDimensions getVoxelSize( final int timepointId ) { return seq.getViewSetups().get( setupId ).getVoxelSize(); }
				};
			}
		};

		final ShearViewerImgLoader loader = new ShearViewerImgLoader( sizeFromSetup, seq );

		final IllegalStateException e = assertThrows( IllegalStateException.class, () -> loader.getSetupImgLoader( 0 ).numMipmapLevels() );
		assertTrue( e.getMessage().contains( "[50, 40, 9]" ) && e.getMessage().contains( "[66, 40, 9]" ) && e.getMessage().contains( "WrappedImgLoaders.rawSize" ), e.getMessage() );

		// no image was read to find that out
		assertEquals( 0, counting.requests[ 0 ].get() );
	}
}
