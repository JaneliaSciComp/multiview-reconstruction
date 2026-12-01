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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.GzipCompression;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.janelia.scicomp.n5.zstandard.ZstandardCompression;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import bdv.ViewerImgLoader;
import bdv.ViewerSetupImgLoader;
import bdv.cache.CacheControl;
import bdv.img.n5.N5ImageLoader;
import mpicbg.spim.data.generic.base.Entity;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.MultiResolutionImgLoader;
import mpicbg.spim.data.sequence.MultiResolutionSetupImgLoader;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.TimePoints;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.Cursor;
import net.imglib2.FinalDimensions;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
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
import net.imglib2.util.Intervals;
import net.imglib2.util.ValuePair;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.plugin.Switch_Attributes;
import net.preibisch.mvrecon.fiji.plugin.queryXML.GenericLoadParseQueryXML;
import net.preibisch.mvrecon.fiji.spimdata.EmptyEntity;
import net.preibisch.mvrecon.fiji.spimdata.GroupedViews;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.AllenOMEZarrLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.AllenOMEZarrLoader.OMEZARREntry;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerSetupImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.chromaticabberation.DetectChromaticAbberation;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.process.n5api.N5ApiTools;
import net.preibisch.mvrecon.process.n5api.N5ApiTools.MultiResolutionLevelInfo;
import net.preibisch.mvrecon.process.n5api.SpimData2Tools;
import util.URITools;

/**
 * The shear of stage-scanned stacks on the view setup ({@link Shear}) and the image loader that serves the re-indexed
 * stacks ({@link ShearViewerImgLoader}), on a small N5 dataset in BigDataViewer's layout that is written to a temporary
 * directory: raw stacks of 40 x 30 x 12 px with the levels (1,1,1), (2,2,1), (4,4,1) and (8,8,2), two timepoints. Every
 * pixel of every level holds a value that identifies it (never 0), so a canvas can be checked pixel by pixel.
 */
public class TestShearLoader
{
	@TempDir
	Path tempDir;

	static final long[] RAW = new long[] { 40, 30, 12 };
	static final double[][] FACTORS = new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 2 } };
	static final int[] TIMEPOINTS = new int[] { 0, 1 };
	static final double[] VOXEL = new double[] { 0.1, 0.2, 0.5 };

	/**
	 * The shears of the view setups (x, y) in px per plane, null = the view setup is not sheared: whole and fractional
	 * numbers, both signs, x, y and both. With (8,8,2): 3.4 gives 0.85 px per level plane (kept), 13.52 gives 3.38 (skipped).
	 */
	static final double[][] SHEARS = new double[][] {
		{ 2, 0 }, { -2, 0 }, { 0, 3 }, { 0, -3 }, { 2, -1 }, { -3, 2 },
		{ 3.4, 0 }, { 13.52, 0 }, { -13.52, 0 }, { -3.4, 6.23 }, { 1, 0 }, { 0.3, -0.2 },
		null,
		{ 2, 0 } };

	/** the value of a pixel of a raw level: 1 ... 65535 */
	static int value( final int tp, final int setup, final int level, final long x, final long y, final long z )
	{
		long h = x * 73856093L ^ y * 19349663L ^ z * 83492791L ^ level * 50331653L ^ setup * 12582917L ^ tp * 786433L;
		h ^= ( h >>> 13 );

		return 1 + ( int ) Math.floorMod( h, 65535L );
	}

	static long[] levelSize( final int level )
	{
		return new long[] {
				( long ) Math.ceil( RAW[ 0 ] / FACTORS[ level ][ 0 ] ),
				( long ) Math.ceil( RAW[ 1 ] / FACTORS[ level ][ 1 ] ),
				( long ) Math.ceil( RAW[ 2 ] / FACTORS[ level ][ 2 ] ) };
	}

	/** writes the raw stacks of all view setups as an N5 in BigDataViewer's layout */
	static void writeN5( final File n5File, final int numSetups )
	{
		final N5Writer n5 = URITools.instantiateN5Writer( StorageFormat.N5, n5File.toURI() );

		for ( int setup = 0; setup < numSetups; ++setup )
		{
			n5.createGroup( "setup" + setup );
			n5.setAttribute( "setup" + setup, "downsamplingFactors", FACTORS );
			n5.setAttribute( "setup" + setup, "dataType", DataType.UINT16 );

			for ( final int tp : TIMEPOINTS )
				for ( int level = 0; level < FACTORS.length; ++level )
				{
					final ArrayImg< UnsignedShortType, ShortArray > img = ArrayImgs.unsignedShorts( levelSize( level ) );
					final Cursor< UnsignedShortType > c = img.localizingCursor();

					while ( c.hasNext() )
					{
						c.fwd();
						c.get().set( value( tp, setup, level, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ) );
					}

					N5Utils.save( img, n5, "setup" + setup + "/timepoint" + tp + "/s" + level, new int[] { 16, 16, 8 }, new GzipCompression() );
				}
		}

		n5.close();
	}

	/**
	 * A dataset whose view setups have the given shears (null = none), on a newly written N5 in {@code dir}. The size
	 * of a sheared view setup is the canvas of level 0, its "calibration" the one of the geometry.
	 */
	static SpimData2 dataset( final Path dir, final double[][] shears )
	{
		final File n5File = dir.resolve( "dataset.n5" ).toFile();
		writeN5( n5File, shears.length );

		final VoxelDimensions voxelSize = new FinalVoxelDimensions( "um", VOXEL );
		final ArrayList< ViewSetup > setups = new ArrayList<>();

		for ( int s = 0; s < shears.length; ++s )
		{
			// two channels per tile
			final ViewSetup setup = new ViewSetup( s, "setup " + s, new FinalDimensions( RAW ), voxelSize, new Tile( s / 2 ), new Channel( s % 2 ), new Angle( 0 ), new Illumination( 0 ) );

			if ( shears[ s ] != null )
			{
				final Shear shear = Shear.assign( setups, setup, shears[ s ][ 0 ], shears[ s ][ 1 ], RAW );
				setup.setSize( new FinalDimensions( shear.geometry().level0().canvasSize() ) );
			}

			setups.add( setup );
		}

		final ArrayList< TimePoint > timepoints = new ArrayList<>();
		for ( final int tp : TIMEPOINTS )
			timepoints.add( new TimePoint( tp ) );

		final SequenceDescription seq = new SequenceDescription( new TimePoints( timepoints ), setups );
		seq.setImgLoader( new ShearViewerImgLoader( new N5ImageLoader( n5File.toURI(), seq ), seq ) );

		final ArrayList< ViewRegistration > registrations = new ArrayList<>();

		for ( final ViewSetup setup : setups )
			for ( final int tp : TIMEPOINTS )
			{
				final ShearGeometry g = ShearGeometry.of( setup );
				final AffineTransform3D calibration = ( g == null ? new ShearGeometry( 0, 0, RAW ) : g ).calibration( voxelSize, VOXEL[ 0 ] );

				final ViewRegistration r = new ViewRegistration( tp, setup.getId() );
				r.preconcatenateTransform( new ViewTransformAffine( "calibration", calibration ) );
				registrations.add( r );
			}

		return new SpimData2( dir.toUri(), seq, new ViewRegistrations( registrations ), new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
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

	/** the levels of the base loader a sheared view setup must serve */
	static List< Integer > acceptedLevels( final double[] shear )
	{
		final ShearGeometry g = new ShearGeometry( shear[ 0 ], shear[ 1 ], RAW );
		final List< Integer > levels = new ArrayList<>();

		for ( int l = 0; l < FACTORS.length; ++l )
			if ( l == 0 || g.acceptsLevel( FACTORS[ l ] ) )
				levels.add( l );

		return levels;
	}

	/**
	 * Every canvas pixel equals the raw pixel it must come from and is 0 in the padding.
	 *
	 * @return the number of pixels that hold data
	 */
	static long assertCanvas( final RandomAccessibleInterval< UnsignedShortType > img, final ShearGeometry.Level g, final int tp, final int setup, final int baseLevel )
	{
		assertArrayEquals( g.canvasSize(), img.dimensionsAsLongArray() );
		assertArrayEquals( new long[ 3 ], img.minAsLongArray() );

		final long[] raw = g.rawSize();
		final Cursor< UnsignedShortType > c = Views.iterable( img ).localizingCursor();

		long data = 0;

		while ( c.hasNext() )
		{
			c.fwd();

			final long z = c.getLongPosition( 2 );
			final long x = c.getLongPosition( 0 ) - g.planeOffset( 0, z );
			final long y = c.getLongPosition( 1 ) - g.planeOffset( 1, z );

			final boolean inside = x >= 0 && x < raw[ 0 ] && y >= 0 && y < raw[ 1 ];
			final int expected = inside ? value( tp, setup, baseLevel, x, y, z ) : 0;

			if ( expected != c.get().get() )
				fail( "setup " + setup + ", timepoint " + tp + ", level " + baseLevel + ": canvas pixel (" + c.getLongPosition( 0 ) + ", " + c.getLongPosition( 1 ) + ", " + z +
						") is " + c.get().get() + ", expected " + expected + ( inside ? " (raw pixel " + x + ", " + y + ", " + z + ")" : " (padding)" ) );

			if ( inside )
				++data;
		}

		// every raw pixel is in the canvas
		assertEquals( raw[ 0 ] * raw[ 1 ] * raw[ 2 ], data );

		return data;
	}

	static void assertRaw( final RandomAccessibleInterval< UnsignedShortType > img, final int tp, final int setup, final int level )
	{
		assertArrayEquals( levelSize( level ), img.dimensionsAsLongArray() );

		final Cursor< UnsignedShortType > c = Views.iterable( img ).localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();
			assertEquals( value( tp, setup, level, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ), c.get().get() );
		}
	}

	/** all levels of all timepoints of one view setup: levels, sizes, transforms and every pixel */
	static void assertSetup( final SpimData2 data, final int setup, final double[] shear )
	{
		final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = setupLoader( data, setup );
		final ViewerSetupImgLoader< ?, ? > base = ( ViewerSetupImgLoader< ?, ? > ) loader( data ).getUnderlyingImgLoader().getSetupImgLoader( setup );

		assertTrue( sil.getImageType() instanceof UnsignedShortType );
		assertTrue( sil.getVolatileImageType() instanceof VolatileUnsignedShortType );

		if ( shear == null )
		{
			// passed through unchanged
			assertFalse( sil.isSheared() );
			assertNull( sil.getGeometry() );
			assertNull( sil.getLevelGeometry( 0 ) );
			assertSame( base, sil.getUnderlyingSetupImgLoader() );
			assertEquals( FACTORS.length, sil.numMipmapLevels() );
			assertSame( base.getMipmapResolutions(), sil.getMipmapResolutions() );
			assertSame( base.getMipmapTransforms(), sil.getMipmapTransforms() );

			for ( final int tp : TIMEPOINTS )
			{
				assertArrayEquals( RAW, sil.getImageSize( tp ).dimensionsAsLongArray() );
				assertRaw( sil.getImage( tp ), tp, setup, 0 );

				for ( int l = 0; l < FACTORS.length; ++l )
				{
					assertEquals( 3, sil.getUnderlyingLevel( 3 ) );
					assertArrayEquals( levelSize( l ), sil.getImageSize( tp, l ).dimensionsAsLongArray() );
					assertRaw( sil.getImage( tp, l ), tp, setup, l );
					assertSame( base.getImage( tp, l ).getClass(), sil.getImage( tp, l ).getClass() );
					assertSame( base.getVolatileImage( tp, l ).getClass(), sil.getVolatileImage( tp, l ).getClass() );
				}
			}

			return;
		}

		final ShearGeometry g = new ShearGeometry( shear[ 0 ], shear[ 1 ], RAW );
		final List< Integer > levels = acceptedLevels( shear );

		assertTrue( sil.isSheared() );
		assertEquals( g, sil.getGeometry() );
		assertEquals( levels.size(), sil.numMipmapLevels() );
		assertEquals( levels.size(), sil.getMipmapResolutions().length );
		assertEquals( levels.size(), sil.getMipmapTransforms().length );

		for ( int l = 0; l < levels.size(); ++l )
		{
			final int b = levels.get( l );
			final ShearGeometry.Level level = g.level( FACTORS[ b ], levelSize( b ) );

			assertEquals( b, sil.getUnderlyingLevel( l ) );
			assertArrayEquals( FACTORS[ b ], sil.getMipmapResolutions()[ l ], 0 );

			// sizes and level transforms agree with the geometry
			assertArrayEquals( level.canvasSize(), sil.getLevelGeometry( l ).canvasSize() );
			assertArrayEquals( level.integerShear(), sil.getLevelGeometry( l ).integerShear() );
			assertArrayEquals( level.levelTransform( base.getMipmapTransforms()[ b ] ).getRowPackedCopy(), sil.getMipmapTransforms()[ l ].getRowPackedCopy(), 0 );
			assertArrayEquals( level.levelTransform().getRowPackedCopy(), sil.getMipmapTransforms()[ l ].getRowPackedCopy(), 1e-12 );

			for ( final int tp : TIMEPOINTS )
			{
				assertArrayEquals( level.canvasSize(), sil.getImageSize( tp, l ).dimensionsAsLongArray() );

				final RandomAccessibleInterval< UnsignedShortType > img = sil.getImage( tp, l );
				assertCanvas( img, level, tp, setup, b );

				// a level whose integer shear is 0 is the raw level, handed out as the base loader returns it
				if ( level.isIdentity() )
					assertSame( base.getImage( tp, b ).getClass(), img.getClass() );
				else
					assertTrue( img instanceof AbstractCellImg );
			}
		}

		for ( final int tp : TIMEPOINTS )
		{
			// the image size is the canvas of level 0, which is what the view setup has
			assertArrayEquals( g.level0().canvasSize(), sil.getImageSize( tp ).dimensionsAsLongArray() );
			assertArrayEquals( data.getSequenceDescription().getViewSetups().get( setup ).getSize().dimensionsAsLongArray(), sil.getImageSize( tp ).dimensionsAsLongArray() );
			assertCanvas( sil.getImage( tp ), g.level0(), tp, setup, 0 );
		}

		assertNull( sil.getVoxelSize( 0 ) ); // forwarded, the N5 loader has none
	}

	/**
	 * Positive and negative, whole and fractional shears in x, in y and in both; a view setup without a shear next to
	 * sheared ones; a level with a z factor that is kept (3.4, 2, ...) or skipped (13.52, 3, ...)
	 */
	@Test
	public void canvasOfEveryLevel()
	{
		final SpimData2 data = dataset( tempDir, SHEARS );

		for ( int s = 0; s < SHEARS.length; ++s )
			assertSetup( data, s, SHEARS[ s ] );

		// single pixels, their place worked out by hand: raw pixel (3, 4, 5) of 12 planes
		// 13.52 -> 14 px per plane: shifted by 14 * 5
		assertEquals( value( 0, 7, 0, 3, 4, 5 ), setupLoader( data, 7 ).getImage( 0, 0 ).getAt( 3 + 70, 4, 5 ).get() );
		assertEquals( 0, setupLoader( data, 7 ).getImage( 0, 0 ).getAt( 69, 4, 5 ).get() );
		assertEquals( value( 0, 7, 0, 0, 4, 5 ), setupLoader( data, 7 ).getImage( 0, 0 ).getAt( 70, 4, 5 ).get() );
		assertEquals( value( 0, 7, 0, 39, 4, 5 ), setupLoader( data, 7 ).getImage( 0, 0 ).getAt( 109, 4, 5 ).get() );
		assertEquals( 0, setupLoader( data, 7 ).getImage( 0, 0 ).getAt( 110, 4, 5 ).get() );
		// its level (2,2,1): 6.76 -> 7 px per plane
		assertEquals( value( 1, 7, 1, 3, 4, 5 ), setupLoader( data, 7 ).getImage( 1, 1 ).getAt( 3 + 35, 4, 5 ).get() );
		// its level (4,4,1): 3.38 -> 3 px per plane
		assertEquals( value( 1, 7, 2, 3, 4, 5 ), setupLoader( data, 7 ).getImage( 1, 2 ).getAt( 3 + 15, 4, 5 ).get() );
		// -13.52 -> -14: plane 11 is at 0, plane 5 is shifted by 14 * (11 - 5)
		assertEquals( value( 0, 8, 0, 3, 4, 5 ), setupLoader( data, 8 ).getImage( 0, 0 ).getAt( 3 + 84, 4, 5 ).get() );
		assertEquals( value( 0, 8, 0, 3, 4, 11 ), setupLoader( data, 8 ).getImage( 0, 0 ).getAt( 3, 4, 11 ).get() );
		assertEquals( value( 0, 8, 0, 3, 4, 0 ), setupLoader( data, 8 ).getImage( 0, 0 ).getAt( 3 + 154, 4, 0 ).get() );
		// (0, 3) and (0, -3) along y
		assertEquals( value( 0, 2, 0, 3, 4, 5 ), setupLoader( data, 2 ).getImage( 0, 0 ).getAt( 3, 4 + 15, 5 ).get() );
		assertEquals( value( 0, 3, 0, 3, 4, 5 ), setupLoader( data, 3 ).getImage( 0, 0 ).getAt( 3, 4 + 18, 5 ).get() );
		// (-3.4, 6.23) -> (-3, 6)
		assertEquals( value( 1, 9, 0, 3, 4, 5 ), setupLoader( data, 9 ).getImage( 1, 0 ).getAt( 3 + 18, 4 + 30, 5 ).get() );
		// the view setup without a shear
		assertEquals( value( 1, 12, 0, 3, 4, 5 ), setupLoader( data, 12 ).getImage( 1, 0 ).getAt( 3, 4, 5 ).get() );

		// the level with the z factor: kept or skipped
		assertEquals( Arrays.asList( 0, 1, 2, 3 ), acceptedLevels( new double[] { 3.4, 0 } ) );
		assertEquals( Arrays.asList( 0, 1, 2 ), acceptedLevels( new double[] { 13.52, 0 } ) );
		assertEquals( Arrays.asList( 0, 1, 2, 3 ), acceptedLevels( new double[] { -2, 0 } ) );
		assertEquals( Arrays.asList( 0, 1, 2 ), acceptedLevels( new double[] { -3.4, 6.23 } ) );

		assertEquals( 4, setupLoader( data, 6 ).numMipmapLevels() ); // 3.4
		assertEquals( 3, setupLoader( data, 7 ).numMipmapLevels() ); // 13.52
		assertArrayEquals( new long[] { 40 + 14 * 11, 30, 12 }, setupLoader( data, 7 ).getImageSize( 0 ).dimensionsAsLongArray() );
		assertArrayEquals( new long[] { 40 + 3 * 11, 30 + 6 * 11, 12 }, setupLoader( data, 9 ).getImageSize( 1 ).dimensionsAsLongArray() );

		// shear 1: level 0 and (2,2,1) are re-indexed (1 and 0.5 -> 1 px per plane), (4,4,1) and (8,8,2) are the raw levels
		assertFalse( setupLoader( data, 10 ).getLevelGeometry( 1 ).isIdentity() );
		assertTrue( setupLoader( data, 10 ).getLevelGeometry( 2 ).isIdentity() );
		assertTrue( setupLoader( data, 10 ).getLevelGeometry( 3 ).isIdentity() );

		// a shear below half a pixel: every level is the raw level, but the view setup is sheared (the calibration has the leftover)
		assertTrue( setupLoader( data, 11 ).isSheared() );
		assertTrue( setupLoader( data, 11 ).getLevelGeometry( 0 ).isIdentity() );

		// the loader as the two kinds of loader it is
		final ImgLoader imgLoader = data.getSequenceDescription().getImgLoader();
		assertTrue( imgLoader instanceof ViewerImgLoader && imgLoader instanceof MultiResolutionImgLoader );
		assertSame( setupLoader( data, 3 ), ( ( ViewerImgLoader ) imgLoader ).getSetupImgLoader( 3 ) );
		assertSame( setupLoader( data, 3 ), ( ( MultiResolutionImgLoader ) imgLoader ).getSetupImgLoader( 3 ) );
		assertTrue( loader( data ).getUnderlyingImgLoader() instanceof N5ImageLoader );
		assertSame( data.getSequenceDescription(), loader( data ).getSequenceDescription() );

		// float images through the default conversion of the interface
		final MultiResolutionSetupImgLoader< UnsignedShortType > sil = setupLoader( data, 5 );
		final ShearGeometry.Level level1 = setupLoader( data, 5 ).getLevelGeometry( 1 );
		final RandomAccessibleInterval< FloatType > floatImg = sil.getFloatImage( 1, 1, false );
		final RandomAccessibleInterval< UnsignedShortType > shortImg = sil.getImage( 1, 1 );

		assertArrayEquals( level1.canvasSize(), floatImg.dimensionsAsLongArray() );

		final Cursor< FloatType > cf = Views.flatIterable( floatImg ).cursor();
		final Cursor< UnsignedShortType > cs = Views.flatIterable( shortImg ).cursor();

		while ( cf.hasNext() )
			assertEquals( cs.next().get(), cf.next().get(), 0 );

		assertArrayEquals( g( 5 ).level0().canvasSize(), sil.getFloatImage( 0, false ).dimensionsAsLongArray() );
	}

	static ShearGeometry g( final int setup )
	{
		return new ShearGeometry( SHEARS[ setup ][ 0 ], SHEARS[ setup ][ 1 ], RAW );
	}

	/**
	 * Cells of other sizes than the default: several cells per plane (borders of cells inside the data and inside the
	 * padding), and cells of several planes
	 */
	@Test
	public void cellSizes()
	{
		final double[][] shears = new double[][] { { 2, -1 }, { -13.52, 0 }, { -3.4, 6.23 }, { 0, 3 } };
		final SpimData2 data = dataset( tempDir, shears );

		assertArrayEquals( new int[] { 256, 256, 1 }, ShearViewerImgLoader.defaultCellSize );
		assertArrayEquals( ShearViewerImgLoader.defaultCellSize, loader( data ).getCellSize() );

		// an image with the default cells that is handed out before the cell size changes, and not read yet
		final RandomAccessibleInterval< UnsignedShortType > before = setupLoader( data, 1 ).getImage( 0, 0 );

		for ( final int[] cellSize : new int[][] { { 16, 16, 1 }, { 7, 5, 1 }, { 7, 5, 3 }, { 64, 3, 5 }, { 1000, 1000, 1000 }, { 1, 1, 1 } } )
		{
			loader( data ).setCellSize( cellSize );
			assertArrayEquals( cellSize, loader( data ).getCellSize() );

			for ( int s = 0; s < shears.length; ++s )
			{
				final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = setupLoader( data, s );

				for ( int l = 0; l < sil.numMipmapLevels(); ++l )
				{
					final RandomAccessibleInterval< UnsignedShortType > img = sil.getImage( 1, l );

					assertCanvas( img, sil.getLevelGeometry( l ), 1, s, sil.getUnderlyingLevel( l ) );

					if ( !sil.getLevelGeometry( l ).isIdentity() )
					{
						final int[] cellDimensions = new int[ 3 ];
						( ( AbstractCellImg< ?, ?, ?, ? > ) img ).getCellGrid().cellDimensions( cellDimensions );

						assertArrayEquals( cellSize, cellDimensions );
					}
				}
			}
		}

		// it keeps its cells, also next to cells of other sizes for the same view and level
		assertCanvas( setupLoader( data, 1 ).getImage( 0, 0 ), setupLoader( data, 1 ).getLevelGeometry( 0 ), 0, 1, 0 );
		assertCanvas( before, setupLoader( data, 1 ).getLevelGeometry( 0 ), 0, 1, 0 );

		assertThrows( IllegalArgumentException.class, () -> loader( data ).setCellSize( new int[] { 16, 16 } ) );
		assertThrows( IllegalArgumentException.class, () -> loader( data ).setCellSize( new int[] { 16, 0, 1 } ) );
	}

	/**
	 * Block access (the block-based fusion, BigStitcher-Spark's prefetch) sees an ordinary cell image: no fallback to
	 * per-pixel access, and the same data
	 */
	@Test
	public void blockAccess()
	{
		final double[][] shears = new double[][] { { 3.4, 0 }, { -3, 2 }, null };
		final SpimData2 data = dataset( tempDir, shears );

		loader( data ).setCellSize( new int[] { 16, 16, 1 } );

		for ( int s = 0; s < shears.length; ++s )
		{
			final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = setupLoader( data, s );

			for ( int l = 0; l < sil.numMipmapLevels(); ++l )
			{
				final RandomAccessibleInterval< UnsignedShortType > img = sil.getImage( 0, l );
				final int[] size = Intervals.dimensionsAsIntArray( img );

				assertTrue( img instanceof AbstractCellImg, "the served image is a cell image" );

				// OnFallback.FAIL: throws if the image could only be copied pixel by pixel
				final PrimitiveBlocks< UnsignedShortType > blocks = PrimitiveBlocks.of( img, OnFallback.FAIL );
				final short[] all = new short[ ( int ) Intervals.numElements( size ) ];
				blocks.copy( new long[ 3 ], all, size );

				final short[] viaSupplier = new short[ all.length ];
				BlockSupplier.of( img ).copy( img, viaSupplier );

				// a block that crosses cells and planes, off the cell grid
				final int[] blockSize = new int[] { Math.min( 21, size[ 0 ] - 1 ), Math.min( 13, size[ 1 ] - 1 ), Math.min( 5, size[ 2 ] - 1 ) };
				final long[] blockMin = new long[] { size[ 0 ] - blockSize[ 0 ], size[ 1 ] - blockSize[ 1 ], size[ 2 ] - blockSize[ 2 ] };
				final short[] block = new short[ ( int ) Intervals.numElements( blockSize ) ];
				blocks.copy( blockMin, block, blockSize );

				final ShearGeometry.Level g = sil.getLevelGeometry( l );
				final int b = sil.getUnderlyingLevel( l );
				final long[] raw = levelSize( b );

				int i = 0;

				for ( int z = 0; z < size[ 2 ]; ++z )
					for ( int y = 0; y < size[ 1 ]; ++y )
						for ( int x = 0; x < size[ 0 ]; ++x )
						{
							final long rx = g == null ? x : x - g.planeOffset( 0, z );
							final long ry = g == null ? y : y - g.planeOffset( 1, z );

							final int expected = ( rx >= 0 && rx < raw[ 0 ] && ry >= 0 && ry < raw[ 1 ] ) ? value( 0, s, b, rx, ry, z ) : 0;

							assertEquals( expected, all[ i ] & 0xffff );
							assertEquals( expected, viaSupplier[ i ] & 0xffff );

							if ( x >= blockMin[ 0 ] && y >= blockMin[ 1 ] && z >= blockMin[ 2 ] )
								assertEquals( expected, block[ ( int ) ( ( x - blockMin[ 0 ] ) + blockSize[ 0 ] * ( ( y - blockMin[ 1 ] ) + blockSize[ 1 ] * ( z - blockMin[ 2 ] ) ) ) ] & 0xffff );

							++i;
						}
			}
		}
	}

	/**
	 * Volatile access (BigDataViewer) returns the same data once it is loaded, through the cache control of the loader
	 */
	@Test
	public void volatileAccess() throws InterruptedException
	{
		final double[][] shears = new double[][] { { 13.52, 0 }, { -3, 2 }, null, { 1, 0 } };
		final SpimData2 data = dataset( tempDir, shears );

		loader( data ).setNumFetcherThreads( 2 );
		loader( data ).setCellSize( new int[] { 32, 32, 1 } );

		final CacheControl cacheControl = loader( data ).getCacheControl();
		assertNotNull( cacheControl );
		assertSame( cacheControl, loader( data ).getCacheControl() );

		for ( int s = 0; s < shears.length; ++s )
		{
			final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = setupLoader( data, s );

			for ( int l = 0; l < sil.numMipmapLevels(); ++l )
			{
				// first the volatile image, nothing is loaded yet
				final RandomAccessibleInterval< VolatileUnsignedShortType > vimg = sil.getVolatileImage( 1, l );
				final int b = sil.getUnderlyingLevel( l );
				final ShearGeometry.Level g = sil.getLevelGeometry( l );

				if ( g != null )
					assertArrayEquals( g.canvasSize(), vimg.dimensionsAsLongArray() );

				if ( g != null && !g.isIdentity() )
					assertTrue( vimg instanceof AbstractCellImg );

				final long[] raw = levelSize( b );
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

						final long z = c.getLongPosition( 2 );
						final long x = c.getLongPosition( 0 ) - ( g == null ? 0 : g.planeOffset( 0, z ) );
						final long y = c.getLongPosition( 1 ) - ( g == null ? 0 : g.planeOffset( 1, z ) );

						final int expected = ( x >= 0 && x < raw[ 0 ] && y >= 0 && y < raw[ 1 ] ) ? value( 1, s, b, x, y, z ) : 0;

						assertEquals( expected, c.get().get().get() );
					}

					if ( allValid )
						break;

					if ( System.currentTimeMillis() > deadline )
						fail( "the volatile image of setup " + s + ", level " + l + " was not loaded within a minute" );

					// the next frame of a viewer
					cacheControl.prepareNextFrame();
					Thread.sleep( 10 );
				}

				// the plain image shares the cells: the same data
				final Cursor< UnsignedShortType > ci = Views.flatIterable( sil.getImage( 1, l ) ).cursor();
				final Cursor< VolatileUnsignedShortType > cv = Views.flatIterable( sil.getVolatileImage( 1, l ) ).cursor();

				while ( ci.hasNext() )
				{
					final int expected = ci.next().get();
					final VolatileUnsignedShortType v = cv.next();

					assertTrue( v.isValid(), "cells that the plain image loaded are valid in the volatile image at once" );
					assertEquals( expected, v.get().get() );
				}
			}
		}
	}

	/**
	 * The shear as an attribute of the view setup: the accessor, sharing by value, and the code that walks over the
	 * attributes of view setups
	 */
	@Test
	public void attributeOfTheViewSetup()
	{
		final SpimData2 data = dataset( tempDir, SHEARS );
		final SequenceDescription seq = data.getSequenceDescription();
		final Map< Integer, ViewSetup > setups = new HashMap<>( seq.getViewSetups() );

		for ( int s = 0; s < SHEARS.length; ++s )
		{
			final Shear shear = Shear.of( setups.get( s ) );

			if ( SHEARS[ s ] == null )
			{
				assertNull( shear );
				assertNull( ShearGeometry.of( setups.get( s ) ) );
				assertFalse( Shear.isSheared( setups.get( s ) ) );
				assertFalse( setups.get( s ).getAttributes().containsKey( Shear.NAME ) );
			}
			else
			{
				assertEquals( SHEARS[ s ][ 0 ], shear.getShearX(), 0 );
				assertEquals( SHEARS[ s ][ 1 ], shear.getShearY(), 0 );
				assertArrayEquals( RAW, shear.getRawSize() );
				assertEquals( g( s ), ShearGeometry.of( setups.get( s ) ) );
				assertTrue( Shear.isSheared( setups.get( s ) ) );
				assertSame( shear, setups.get( s ).getAttributes().get( Shear.NAME ) );

				// what spim_data's own accessor gives (through the annotation index)
				assertSame( shear, setups.get( s ).getAttribute( Shear.class ) );
			}
		}

		assertNull( Shear.of( null ) );
		assertTrue( Shear.anySheared( seq.getViewSetupsOrdered() ) );

		// equal values share one instance, ids are the smallest free ones
		assertSame( Shear.of( setups.get( 0 ) ), Shear.of( setups.get( 13 ) ) );
		assertEquals( 0, Shear.of( setups.get( 0 ) ).getId() );
		assertEquals( 1, Shear.of( setups.get( 1 ) ).getId() );
		assertEquals( 11, Shear.of( setups.get( 11 ) ).getId() );

		final Set< Integer > ids = new HashSet<>();
		for ( final ViewSetup setup : setups.values() )
			if ( Shear.of( setup ) != null )
				ids.add( Shear.of( setup ).getId() );
		assertEquals( 12, ids.size() );

		// a placeholder entity under the same name is no shear
		final ViewSetup placeholder = new ViewSetup( 100, null, new FinalDimensions( RAW ), null, new Tile( 0 ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );
		placeholder.getAttributes().put( Shear.NAME, new EmptyEntity( 0, Shear.NAME ) );
		assertNull( Shear.of( placeholder ) );

		// set, replace, remove
		Shear.set( placeholder, new Shear( 7, 1.5, -2.5, RAW ) );
		assertEquals( 7, Shear.of( placeholder ).getId() );
		assertTrue( Shear.of( placeholder ).hasValues( 1.5, -2.5, RAW ) );
		assertEquals( 7, Shear.remove( placeholder ).getId() );
		assertNull( Shear.of( placeholder ) );
		assertNull( Shear.remove( placeholder ) );
		Shear.set( placeholder, null );
		assertFalse( placeholder.getAttributes().containsKey( Shear.NAME ) );

		assertThrows( IllegalArgumentException.class, () -> new Shear( 0, Double.NaN, 0, RAW ) );
		assertThrows( IllegalArgumentException.class, () -> new Shear( 0, 1, 0, new long[] { 1, 2 } ) );

		// the dialog that opens a dataset neither lists nor queries the shear, and stores no placeholder for the unsheared view setup
		final ArrayList< String > attributes = GenericLoadParseQueryXML.getAttributes( data, null );
		assertEquals( Arrays.asList( "angle", "channel", "illumination", "tile" ), attributes );

		// grouping ignores the shear: the two channels of a tile (setups 2k and 2k + 1) are one group whatever their shears are
		final List< ViewDescription > views = new ArrayList<>();
		for ( final ViewSetup setup : seq.getViewSetupsOrdered() )
			views.add( seq.getViewDescription( 0, setup.getId() ) );

		final Set< Class< ? extends Entity > > byChannel = new HashSet<>();
		byChannel.add( Channel.class );

		final List< Group< ViewDescription > > groups = Group.combineBy( views, byChannel );

		assertEquals( SHEARS.length / 2, groups.size() );
		for ( final Group< ViewDescription > group : groups )
		{
			assertEquals( 2, group.size() );

			final List< ViewDescription > sorted = Group.getViewsSorted( group.getViews() );
			assertEquals( sorted.get( 0 ).getViewSetupId() + 1, sorted.get( 1 ).getViewSetupId() );
			assertEquals( 0, sorted.get( 0 ).getViewSetupId() % 2 );
		}

		// as without any shear
		final Set< Class< ? extends Entity > > byTile = new HashSet<>();
		byTile.add( Tile.class );

		assertEquals( 2, Group.combineBy( views, byTile ).size() );
		assertEquals( SHEARS.length / 2, Group.splitBy( views, byTile ).size() );
		assertEquals( SHEARS.length / 2, Group.groupByChannel( new ArrayList< ViewId >( views ), seq ).size() );
		assertEquals( SHEARS.length / 2, GroupedViews.groupByChannel( new ArrayList< ViewId >( views ), seq ).size() );

		// two channels of all tiles are compared for chromatic aberration, sheared or not
		assertEquals( SHEARS.length / 2, DetectChromaticAbberation.identifyViewIdPairs( data, new ArrayList< ViewId >( views ), new ValuePair<>( new Channel( 0 ), new Channel( 1 ) ) ).size() );

		// a reduced dataset keeps the view setups and so their shears
		final SpimData2 reduced = SpimData2Tools.reduceSpimData2( data, Arrays.asList( new ViewId( 0, 7 ), new ViewId( 0, 12 ) ) );
		assertEquals( SHEARS[ 7 ][ 0 ], Shear.of( reduced.getSequenceDescription().getViewSetups().get( 7 ) ).getShearX(), 0 );
		assertNull( Shear.of( reduced.getSequenceDescription().getViewSetups().get( 12 ) ) );

		// switching attributes builds new view setups: sheared views stay sheared
		final SpimData2 switched = Switch_Attributes.switchAttributes( data, 1, 3 ); // channel <-> tile
		assertNotNull( switched );

		for ( int s = 0; s < SHEARS.length; ++s )
		{
			final ViewSetup setup = switched.getSequenceDescription().getViewSetups().get( s );

			assertNotSame( setups.get( s ), setup );
			assertEquals( s % 2, setup.getTile().getId() );
			assertEquals( s / 2, setup.getChannel().getId() );
			assertSame( Shear.of( setups.get( s ) ), Shear.of( setup ) );
		}
	}

	/**
	 * XML round trip: a dataset with the shear loader and the attribute, saved and loaded with XmlIoSpimData2, gives the
	 * same shears, images, sizes and transforms
	 */
	@Test
	public void xmlRoundTrip() throws Exception
	{
		final SpimData2 data = dataset( tempDir, SHEARS );
		final URI xml = tempDir.resolve( "dataset.xml" ).toUri();

		assertTrue( new XmlIoSpimData2().save( data, xml ) );

		final String text = new String( Files.readAllBytes( tempDir.resolve( "dataset.xml" ) ), StandardCharsets.UTF_8 );

		assertTrue( text.contains( "<ImageLoader format=\"shear.viewerimgloader\">" ), text );
		assertTrue( text.contains( "<ImageLoader format=\"bdv.n5\"" ) );
		assertTrue( text.contains( "<Attributes name=\"shear\">" ) );
		assertTrue( text.contains( "<nominalShear>13.52 0.0</nominalShear>" ) );
		assertTrue( text.contains( "<nominalShear>-3.4 6.23</nominalShear>" ) );
		assertTrue( text.contains( "<rawSize>40 30 12</rawSize>" ) );
		assertTrue( text.contains( "<shear>7</shear>" ) );

		final SpimData2 loaded = new XmlIoSpimData2().load( xml );

		assertTrue( loaded.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );
		assertNotSame( loader( data ), loader( loaded ) );
		assertTrue( loader( loaded ).getUnderlyingImgLoader() instanceof N5ImageLoader );
		assertSame( loaded.getSequenceDescription(), loader( loaded ).getSequenceDescription() );

		for ( int s = 0; s < SHEARS.length; ++s )
		{
			final ViewSetup before = data.getSequenceDescription().getViewSetups().get( s );
			final ViewSetup after = loaded.getSequenceDescription().getViewSetups().get( s );

			assertArrayEquals( before.getSize().dimensionsAsLongArray(), after.getSize().dimensionsAsLongArray() );

			if ( SHEARS[ s ] == null )
			{
				assertNull( Shear.of( after ) );
				assertFalse( after.getAttributes().containsKey( Shear.NAME ) );
			}
			else
			{
				assertNotSame( Shear.of( before ), Shear.of( after ) );
				assertEquals( Shear.of( before ).getId(), Shear.of( after ).getId() );
				assertTrue( Shear.of( after ).hasValues( SHEARS[ s ][ 0 ], SHEARS[ s ][ 1 ], RAW ) );
				assertEquals( ShearGeometry.of( before ), ShearGeometry.of( after ) );
			}

			// the other attributes
			assertEquals( before.getTile().getId(), after.getTile().getId() );
			assertEquals( before.getChannel().getId(), after.getChannel().getId() );

			// the same images, sizes and transforms
			assertSetup( loaded, s, SHEARS[ s ] );

			final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > a = setupLoader( data, s ), b = setupLoader( loaded, s );

			assertEquals( a.numMipmapLevels(), b.numMipmapLevels() );

			for ( int l = 0; l < a.numMipmapLevels(); ++l )
			{
				assertArrayEquals( a.getMipmapResolutions()[ l ], b.getMipmapResolutions()[ l ], 0 );
				assertArrayEquals( a.getMipmapTransforms()[ l ].getRowPackedCopy(), b.getMipmapTransforms()[ l ].getRowPackedCopy(), 0 );
				assertArrayEquals( a.getImageSize( 0, l ).dimensionsAsLongArray(), b.getImageSize( 0, l ).dimensionsAsLongArray() );

				final Cursor< UnsignedShortType > ca = Views.flatIterable( a.getImage( 1, l ) ).cursor();
				final Cursor< UnsignedShortType > cb = Views.flatIterable( b.getImage( 1, l ) ).cursor();

				while ( ca.hasNext() )
					assertEquals( ca.next().get(), cb.next().get() );
			}

			// the calibration with the leftover
			for ( final int tp : TIMEPOINTS )
				assertArrayEquals(
						data.getViewRegistrations().getViewRegistration( tp, s ).getModel().getRowPackedCopy(),
						loaded.getViewRegistrations().getViewRegistration( tp, s ).getModel().getRowPackedCopy(), 0 );
		}

		// shared shears are shared again
		assertSame( Shear.of( loaded.getSequenceDescription().getViewSetups().get( 0 ) ), Shear.of( loaded.getSequenceDescription().getViewSetups().get( 13 ) ) );

		// saved again: the same XML
		final URI xml2 = tempDir.resolve( "dataset2.xml" ).toUri();
		assertTrue( new XmlIoSpimData2().save( loaded, xml2 ) );
		assertEquals( text, new String( Files.readAllBytes( tempDir.resolve( "dataset2.xml" ) ), StandardCharsets.UTF_8 ) );
	}

	/**
	 * A dataset without any shear loads, saves and behaves as before: no attribute, no element in the XML, and the
	 * wrapping loader hands out what the wrapped loader does
	 */
	@Test
	public void datasetWithoutShear() throws Exception
	{
		final SpimData2 data = dataset( tempDir, new double[][] { null, null } );

		assertFalse( Shear.anySheared( data.getSequenceDescription().getViewSetupsOrdered() ) );

		for ( int s = 0; s < 2; ++s )
			assertSetup( data, s, null );

		// the plain N5 dataset
		final SequenceDescription seq = data.getSequenceDescription();
		seq.setImgLoader( ( ImgLoader ) loader( data ).getUnderlyingImgLoader() );

		final URI xml = tempDir.resolve( "plain.xml" ).toUri();
		assertTrue( new XmlIoSpimData2().save( data, xml ) );

		final String text = new String( Files.readAllBytes( tempDir.resolve( "plain.xml" ) ), StandardCharsets.UTF_8 );
		assertFalse( text.toLowerCase().contains( "shear" ), text );

		final SpimData2 loaded = new XmlIoSpimData2().load( xml );

		assertTrue( loaded.getSequenceDescription().getImgLoader() instanceof N5ImageLoader );
		assertEquals( new HashSet<>( Arrays.asList( "angle", "channel", "illumination", "tile" ) ), loaded.getSequenceDescription().getViewSetups().get( 0 ).getAttributes().keySet() );
		assertEquals( Arrays.asList( "angle", "channel", "illumination", "tile" ), GenericLoadParseQueryXML.getAttributes( loaded, null ) );
	}

	/**
	 * The OME-Zarr loader as the wrapped loader (5-D arrays, of which the loader hands out 3-D slices): the same
	 * canvases, copied as blocks, and the XML round trip with its element nested
	 */
	@Test
	@SuppressWarnings( "unchecked" )
	public void omeZarrAsWrappedLoader() throws Exception
	{
		final double[][] shears = new double[][] { { 3.4, 0 }, { -2, 3 }, null, { 13.52, 0 } };
		final int[][] downsamplings = new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 2 } };

		// the raw stacks as 5-D OME-Zarr, written as the resave writes them
		final File zarr = tempDir.resolve( "dataset.ome.zarr" ).toFile();
		final N5Writer writer = URITools.instantiateN5Writer( StorageFormat.ZARR, zarr.toURI() );
		final Map< ViewId, OMEZARREntry > paths = new HashMap<>();
		final long[][] levelSizes = new long[ downsamplings.length ][];

		for ( int setup = 0; setup < shears.length; ++setup )
			for ( final int tp : TIMEPOINTS )
			{
				final ViewId viewId = new ViewId( tp, setup );
				final MultiResolutionLevelInfo[] mrInfo = N5ApiTools.setupBdvDatasetsOMEZARR_ResaveRaw(
						writer, viewId, DataType.UINT16, RAW, VOXEL, "micrometer", new ZstandardCompression(), new int[] { 16, 16, 8 }, downsamplings, false, null );

				for ( int level = 0; level < mrInfo.length; ++level )
				{
					levelSizes[ level ] = Arrays.copyOf( mrInfo[ level ].dimensions, 3 );

					final ArrayImg< UnsignedShortType, ShortArray > img = ArrayImgs.unsignedShorts( levelSizes[ level ] );
					final Cursor< UnsignedShortType > c = img.localizingCursor();

					while ( c.hasNext() )
					{
						c.fwd();
						c.get().set( value( tp, setup, level, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ) );
					}

					N5Utils.saveBlock( Views.addDimension( Views.addDimension( img, 0, 0 ), 0, 0 ), writer, mrInfo[ level ].dataset, new long[ 5 ] );
				}

				paths.put( viewId, new OMEZARREntry( mrInfo[ 0 ].dataset.substring( 0, mrInfo[ 0 ].dataset.lastIndexOf( "/" ) ), new int[] { 0, 0 } ) );
			}

		writer.close();

		final VoxelDimensions voxelSize = new FinalVoxelDimensions( "micrometer", VOXEL );
		final ArrayList< ViewSetup > setups = new ArrayList<>();

		for ( int s = 0; s < shears.length; ++s )
		{
			final ViewSetup setup = new ViewSetup( s, "setup " + s, new FinalDimensions( RAW ), voxelSize, new Tile( s ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );

			if ( shears[ s ] != null )
				setup.setSize( new FinalDimensions( Shear.assign( setups, setup, shears[ s ][ 0 ], shears[ s ][ 1 ], RAW ).geometry().level0().canvasSize() ) );

			setups.add( setup );
		}

		final SequenceDescription seq = new SequenceDescription( new TimePoints( Arrays.asList( new TimePoint( 0 ), new TimePoint( 1 ) ) ), setups );
		seq.setImgLoader( new ShearViewerImgLoader( new AllenOMEZarrLoader( zarr.toURI(), StorageFormat.ZARR, seq, paths ), seq ) );

		final ArrayList< ViewRegistration > registrations = new ArrayList<>();
		for ( final ViewSetup setup : setups )
			for ( final int tp : TIMEPOINTS )
				registrations.add( new ViewRegistration( tp, setup.getId() ) );

		final SpimData2 data = new SpimData2( tempDir.toUri(), seq, new ViewRegistrations( registrations ), new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );

		loader( data ).setCellSize( new int[] { 16, 16, 1 } );

		final URI xml = tempDir.resolve( "omezarr.xml" ).toUri();
		assertTrue( new XmlIoSpimData2().save( data, xml ) );

		final String text = new String( Files.readAllBytes( tempDir.resolve( "omezarr.xml" ) ), StandardCharsets.UTF_8 );
		assertTrue( text.contains( "<ImageLoader format=\"shear.viewerimgloader\">" ), text );
		assertTrue( text.contains( "<ImageLoader format=\"bdv.multimg.zarr\"" ), text );

		final SpimData2 loaded = new XmlIoSpimData2().load( xml );
		assertTrue( loader( loaded ).getUnderlyingImgLoader() instanceof AllenOMEZarrLoader );
		loader( loaded ).setCellSize( new int[] { 7, 5, 2 } );

		for ( final SpimData2 d : new SpimData2[] { data, loaded } )
			for ( int s = 0; s < shears.length; ++s )
			{
				final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = setupLoader( d, s );
				final ViewerSetupImgLoader< ?, ? > base = ( ViewerSetupImgLoader< ?, ? > ) loader( d ).getUnderlyingImgLoader().getSetupImgLoader( s );

				// the raw images are copied as blocks, not pixel by pixel
				PrimitiveBlocks.of( ( ( MultiResolutionSetupImgLoader< UnsignedShortType > ) base ).getImage( 0, 0 ), OnFallback.FAIL );

				assertEquals( shears[ s ] == null ? 4 : acceptedLevels( shears[ s ] ).size(), sil.numMipmapLevels() );
				assertEquals( shears[ s ] != null && shears[ s ][ 0 ] == 13.52 ? 3 : 4, sil.numMipmapLevels() );

				for ( int l = 0; l < sil.numMipmapLevels(); ++l )
				{
					final int b = sil.getUnderlyingLevel( l );

					assertArrayEquals( FACTORS[ b ], sil.getMipmapResolutions()[ l ], 0 );

					for ( final int tp : TIMEPOINTS )
					{
						final RandomAccessibleInterval< UnsignedShortType > img = sil.getImage( tp, l );

						if ( shears[ s ] == null )
						{
							assertArrayEquals( levelSizes[ b ], img.dimensionsAsLongArray() );
							assertEquals( value( tp, s, b, 2, 1, 3 ), img.getAt( 2, 1, 3 ).get() );
							continue;
						}

						final ShearGeometry.Level level = new ShearGeometry( shears[ s ][ 0 ], shears[ s ][ 1 ], RAW ).level( FACTORS[ b ], levelSizes[ b ] );

						assertArrayEquals( level.canvasSize(), sil.getImageSize( tp, l ).dimensionsAsLongArray() );
						assertArrayEquals( level.levelTransform().getRowPackedCopy(), sil.getMipmapTransforms()[ l ].getRowPackedCopy(), 1e-12 );
						assertCanvas( img, level, tp, s, b );

						if ( !level.isIdentity() )
							PrimitiveBlocks.of( img, OnFallback.FAIL );
					}
				}
			}
	}

	/**
	 * What the loader refuses
	 */
	@Test
	public void refusals() throws Exception
	{
		final SpimData2 data = dataset( tempDir, new double[][] { { 2, 0 }, null } );
		final SequenceDescription seq = data.getSequenceDescription();

		final ViewSetup setup1 = seq.getViewSetups().get( 1 );

		// a raw size that is not the size of the image
		Shear.set( setup1, new Shear( 5, 2, 0, new long[] { 41, 30, 12 } ) );
		loader( data ).reset();
		assertThrows( IllegalStateException.class, () -> setupLoader( data, 1 ).numMipmapLevels() );

		// after the shear of a view setup changed (and its size with it) and the loader was reset
		Shear.set( setup1, new Shear( 5, -4, 0, RAW ) );
		setup1.setSize( new FinalDimensions( ShearGeometry.of( setup1 ).level0().canvasSize() ) );
		loader( data ).reset();
		assertSetup( data, 1, new double[] { -4, 0 } );
		assertSetup( data, 0, new double[] { 2, 0 } );

		Shear.remove( setup1 );
		setup1.setSize( new FinalDimensions( RAW ) );
		loader( data ).reset();
		assertSetup( data, 1, null );

		// a shear the XML lists but that was not read (its attribute was not registered): no silent pass-through
		setup1.getAttributes().put( Shear.NAME, null );
		loader( data ).reset();
		assertThrows( IllegalStateException.class, () -> setupLoader( data, 1 ) );

		// two different shears with one id cannot be saved (the XML lists shears by id), the same values can
		Shear.remove( setup1 );
		Shear.checkIds( seq.getViewSetups().values() );
		Shear.set( setup1, new Shear( 0, 2, 0, RAW ) );
		Shear.checkIds( seq.getViewSetups().values() );
		Shear.set( setup1, new Shear( 0, 3, 0, RAW ) );
		assertThrows( IllegalStateException.class, () -> Shear.checkIds( seq.getViewSetups().values() ) );
		assertFalse( new XmlIoSpimData2().save( data, tempDir.resolve( "refused.xml" ).toUri() ) );
		assertFalse( Files.exists( tempDir.resolve( "refused.xml" ) ) );

		// ... and an XML that exists is not touched
		Shear.remove( setup1 );
		assertTrue( new XmlIoSpimData2().save( data, tempDir.resolve( "kept.xml" ).toUri() ) );
		final byte[] kept = Files.readAllBytes( tempDir.resolve( "kept.xml" ) );
		assertTrue( kept.length > 0 );

		Shear.set( setup1, new Shear( 0, 3, 0, RAW ) );
		assertFalse( new XmlIoSpimData2().save( data, tempDir.resolve( "kept.xml" ).toUri() ) );
		assertArrayEquals( kept, Files.readAllBytes( tempDir.resolve( "kept.xml" ) ) );
		Shear.remove( setup1 );

		assertThrows( IllegalArgumentException.class, () -> new ShearViewerImgLoader( null, seq ) );
		assertThrows( IllegalArgumentException.class, () -> new ShearViewerImgLoader( loader( data ).getUnderlyingImgLoader(), null ) );

		// the registry of view setup attributes is complete in this build
		Shear.checkAttributeRegistry();
	}
}
