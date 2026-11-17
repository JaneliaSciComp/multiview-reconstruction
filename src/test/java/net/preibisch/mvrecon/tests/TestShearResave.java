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
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.GzipCompression;
import org.janelia.saalfeldlab.n5.N5Reader;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import bdv.ViewerSetupImgLoader;
import bdv.img.hdf5.Hdf5ImageLoader;
import bdv.img.n5.N5ImageLoader;
import ij.Macro;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransform;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.TimePoints;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.Cursor;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalRealInterval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.basictypeaccess.array.ShortArray;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.volatiles.VolatileUnsignedShortType;
import net.imglib2.util.Pair;
import net.imglib2.util.ValuePair;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.datasetmanager.DatasetCreationUtils;
import net.preibisch.mvrecon.fiji.plugin.resave.Generic_Resave_HDF5;
import net.preibisch.mvrecon.fiji.plugin.resave.ParametersResaveN5Api;
import net.preibisch.mvrecon.fiji.plugin.resave.ProgressWriterIJ;
import net.preibisch.mvrecon.fiji.plugin.resave.Resave_N5Api;
import net.preibisch.mvrecon.fiji.plugin.resave.Resave_TIFF;
import net.preibisch.mvrecon.fiji.plugin.resave.ShearPyramid;
import net.preibisch.mvrecon.fiji.plugin.resave.ShearResave;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.ActionRecord;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.ActionToSparkCli;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.AllenOMEZarrLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerSetupImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.CorrespondingInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPointLists;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunction;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.PairwiseStitchingResult;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.process.n5api.N5ApiTools;
import util.URITools;

/**
 * The resave that makes views sheared ({@link Resave_N5Api#resaveN5} with {@link ParametersResaveN5Api#shear},
 * sections 5.1 and 5.2 of the design), end to end on small synthetic raw datasets that are written to a temporary
 * directory: the raw stacks are saved as they are, with the pyramid for sheared stacks, and the new dataset serves
 * them re-indexed, with the shear on the view setups, the canvas as their size and the leftover in the calibration,
 * so that every raw pixel lands at its true position.
 */
public class TestShearResave
{
	@TempDir
	Path tempDir;

	static final String UNIT = "micrometer";

	/** the value of a raw pixel */
	interface Pixels
	{
		int value( int tp, int setup, long x, long y, long z );
	}

	/**
	 * Every pixel holds a value that identifies it, never 0: 1 ... 32767 (BigDataViewer's HDF5 loader reads 16-bit data
	 * as signed and cannot read the larger values the N5-API writes as unsigned)
	 */
	static final Pixels HASH = ( tp, setup, x, y, z ) ->
	{
		long h = x * 73856093L ^ y * 19349663L ^ z * 83492791L ^ setup * 12582917L ^ tp * 786433L;
		h ^= ( h >>> 13 );

		return 1 + ( int ) Math.floorMod( h, 32767L );
	};

	/** the translation the views of a view setup have on top of their calibration */
	static double[] translation( final int setup )
	{
		return new double[] { 7 * setup + 3, -4 * setup, 2.5 * setup };
	}

	/**
	 * An unsheared dataset on disk: raw stacks as an N5 in BigDataViewer's layout (one level), an XML next to it. Every
	 * view has its calibration and a translation.
	 *
	 * @param dir - the directory of the dataset (dataset.xml, raw.n5)
	 * @param sizes - the size of the stack of every view setup
	 * @param voxels - the voxel size of every view setup
	 * @param angles - the angle id of every view setup
	 * @param timepoints - the timepoints
	 * @param pixels - the pixel values
	 */
	static SpimData2 rawDataset( final Path dir, final long[][] sizes, final double[][] voxels, final int[] angles, final int[] timepoints, final Pixels pixels ) throws Exception
	{
		Files.createDirectories( dir );

		final File n5File = dir.resolve( "raw.n5" ).toFile();
		final N5Writer n5 = URITools.instantiateN5Writer( StorageFormat.N5, n5File.toURI() );

		for ( int setup = 0; setup < sizes.length; ++setup )
		{
			n5.createGroup( "setup" + setup );
			n5.setAttribute( "setup" + setup, "downsamplingFactors", new double[][] { { 1, 1, 1 } } );
			n5.setAttribute( "setup" + setup, "dataType", DataType.UINT16 );

			for ( final int tp : timepoints )
			{
				final ArrayImg< UnsignedShortType, ShortArray > img = ArrayImgs.unsignedShorts( sizes[ setup ] );
				final Cursor< UnsignedShortType > c = img.localizingCursor();

				while ( c.hasNext() )
				{
					c.fwd();
					c.get().set( pixels.value( tp, setup, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ) );
				}

				N5Utils.save( img, n5, "setup" + setup + "/timepoint" + tp + "/s0", new int[] { 64, 64, 16 }, new GzipCompression( 1 ) );
			}
		}

		n5.close();

		final ArrayList< ViewSetup > setups = new ArrayList<>();

		for ( int s = 0; s < sizes.length; ++s )
			setups.add( new ViewSetup( s, "setup " + s, new FinalDimensions( sizes[ s ] ), new FinalVoxelDimensions( UNIT, voxels[ s ] ), new Tile( s ), new Channel( 0 ), new Angle( angles[ s ], "angle" + angles[ s ] ), new Illumination( 0 ) ) );

		final ArrayList< TimePoint > tps = new ArrayList<>();
		for ( final int tp : timepoints )
			tps.add( new TimePoint( tp ) );

		final SequenceDescription seq = new SequenceDescription( new TimePoints( tps ), setups );
		seq.setImgLoader( new N5ImageLoader( n5File.toURI(), seq ) );

		final ViewRegistrations registrations = DatasetCreationUtils.createViewRegistrations( seq.getViewDescriptions(), minResolution( voxels ) );

		for ( final ViewRegistration r : registrations.getViewRegistrations().values() )
		{
			final double[] t = translation( r.getViewSetupId() );
			final AffineTransform3D m = new AffineTransform3D();
			m.translate( t );
			r.preconcatenateTransform( new ViewTransformAffine( "Translation", m ) );
		}

		final SpimData2 data = new SpimData2( dir.toUri(), seq, registrations, new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );

		assertTrue( new XmlIoSpimData2().save( data, dir.resolve( "dataset.xml" ).toUri() ) );

		return data;
	}

	static double minResolution( final double[][] voxels )
	{
		double min = Double.MAX_VALUE;

		for ( final double[] v : voxels )
			for ( final double d : v )
				min = Math.min( min, d );

		return min;
	}

	static List< ViewId > allViews( final SpimData2 data )
	{
		final ArrayList< ViewId > views = new ArrayList<>();

		for ( final ViewId v : data.getSequenceDescription().getViewDescriptions().keySet() )
			views.add( new ViewId( v.getTimePointId(), v.getViewSetupId() ) );

		Collections.sort( views );

		return views;
	}

	/** the parameters of a resave to dir/name.xml and dir/name.n5 (or .ome.zarr), with the given levels (null = proposed) */
	static ParametersResaveN5Api params( final Path dir, final String name, final StorageFormat format, final int[][] factors, final Collection< Integer > setupIds )
	{
		final ParametersResaveN5Api p = new ParametersResaveN5Api();

		// (the HDF5 writer needs the directory)
		dir.toFile().mkdirs();

		p.xmlURI = dir.resolve( name + ".xml" ).toUri();
		p.n5URI = dir.resolve( name + ( format == StorageFormat.N5 ? ".n5" : format == StorageFormat.HDF5 ? ".h5" : ".ome.zarr" ) ).toUri();
		p.format = format;
		p.compression = new GzipCompression( 1 );
		p.subdivisions = new int[][] { { 32, 32, 8 } };
		p.blockSizeFactor = new int[] { 2, 2, 1 };
		p.numCellCreatorThreads = 2;
		p.useSharding = format == StorageFormat.ZARR;

		if ( factors != null )
		{
			final int[][] blockSizes = new int[ factors.length ][];
			Arrays.fill( blockSizes, new int[] { 32, 32, 8 } );

			p.subdivisions = blockSizes;
			p.proposedMipmaps = ParametersResaveN5Api.createProposedMipMaps( factors, blockSizes, setupIds );
		}

		return p;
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

	/** the raw stacks in the container of a sheared dataset, below the loader that re-indexes them */
	@SuppressWarnings( "unchecked" )
	static ViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > rawLoader( final SpimData2 data, final int setup )
	{
		return ( ViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > ) loader( data ).getUnderlyingImgLoader().getSetupImgLoader( setup );
	}

	static long roundHalfAwayFromZero( final double v )
	{
		return v < 0 ? -Math.round( -v ) : Math.round( v );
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
	 * What a sheared view setup of a result must be, checked on the dataset in memory or loaded from its XML: the shear
	 * and the raw size on the view setup, the canvas as its size, the voxel size, the calibration with the leftover
	 * and the kept translation, the raw stacks in the container with the given levels, the canvases the loader serves,
	 * and that raw pixels of every level land at their true position.
	 *
	 * @param shear - the nominal shear (sx, sy)
	 * @param rawSize - the size of the raw stack
	 * @param voxel - the voxel size the view setup must have (z = the plane spacing, if one was given)
	 * @param calScale - the scaling of the calibration (voxel size / smallest voxel size of the input)
	 * @param factors - the levels on disk
	 */
	static void assertShearedSetup( final SpimData2 data, final int setup, final double[] shear, final long[] rawSize, final double[] voxel, final double[] calScale, final int[][] factors, final int[] timepoints, final Pixels pixels )
	{
		final ViewSetup vs = data.getSequenceDescription().getViewSetups().get( setup );

		// the attribute: nominal shear and raw size
		final Shear attribute = Shear.of( vs );
		assertNotNull( attribute, "view setup " + setup + " has no shear" );
		assertEquals( shear[ 0 ], attribute.getShearX(), 0 );
		assertEquals( shear[ 1 ], attribute.getShearY(), 0 );
		assertArrayEquals( rawSize, attribute.getRawSize() );

		// the size of the view setup: the canvas of level 0, W + |n| (D - 1)
		final long[] n0 = new long[] { roundHalfAwayFromZero( shear[ 0 ] ), roundHalfAwayFromZero( shear[ 1 ] ) };
		final long[] canvas0 = new long[] { rawSize[ 0 ] + Math.abs( n0[ 0 ] ) * ( rawSize[ 2 ] - 1 ), rawSize[ 1 ] + Math.abs( n0[ 1 ] ) * ( rawSize[ 2 ] - 1 ), rawSize[ 2 ] };
		assertArrayEquals( canvas0, vs.getSize().dimensionsAsLongArray() );

		// the voxel size: z is the plane spacing
		assertArrayEquals( voxel, vs.getVoxelSize().dimensionsAsDoubleArray(), 0 );
		assertEquals( UNIT, vs.getVoxelSize().unit() );

		final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = setupLoader( data, setup );
		final ViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > raw = rawLoader( data, setup );

		assertTrue( sil.isSheared() );

		// the pyramid on disk: the raw stack with the given levels, nothing sheared or padded
		assertEquals( factors.length, raw.getMipmapResolutions().length );
		assertEquals( factors.length, sil.numMipmapLevels() );

		for ( int l = 0; l < factors.length; ++l )
		{
			assertArrayEquals( new double[] { factors[ l ][ 0 ], factors[ l ][ 1 ], factors[ l ][ 2 ] }, raw.getMipmapResolutions()[ l ], 0 );
			assertArrayEquals( raw.getMipmapResolutions()[ l ], sil.getMipmapResolutions()[ l ], 0 );
		}

		for ( final int tp : timepoints )
		{
			final ViewRegistration r = data.getViewRegistrations().getViewRegistration( new ViewId( tp, setup ) );
			r.updateModel();

			// calibration (the oldest entry) with the leftover, the translation kept
			final List< ViewTransform > list = r.getTransformList();
			assertEquals( 2, list.size() );
			assertEquals( "Translation", list.get( 0 ).getName() );
			assertEquals( "calibration", list.get( 1 ).getName() );

			final double[] t = translation( setup );
			assertArrayEquals( new double[] { 1, 0, 0, t[ 0 ], 0, 1, 0, t[ 1 ], 0, 0, 1, t[ 2 ] }, list.get( 0 ).asAffine3D().getRowPackedCopy(), 0 );

			final double[] offset0 = new double[] { n0[ 0 ] < 0 ? -n0[ 0 ] * ( rawSize[ 2 ] - 1 ) : 0, n0[ 1 ] < 0 ? -n0[ 1 ] * ( rawSize[ 2 ] - 1 ) : 0 };
			assertArrayEquals(
					new double[] {
							calScale[ 0 ], 0, calScale[ 0 ] * ( shear[ 0 ] - n0[ 0 ] ), -calScale[ 0 ] * offset0[ 0 ],
							0, calScale[ 1 ], calScale[ 1 ] * ( shear[ 1 ] - n0[ 1 ] ), -calScale[ 1 ] * offset0[ 1 ],
							0, 0, calScale[ 2 ], 0 },
					list.get( 1 ).asAffine3D().getRowPackedCopy(), 1e-12 );

			for ( int l = 0; l < factors.length; ++l )
			{
				final int[] f = factors[ l ];
				final long[] size = levelSize( rawSize, factors, l );

				final RandomAccessibleInterval< UnsignedShortType > rawImg = raw.getImage( tp, l );
				assertArrayEquals( size, rawImg.dimensionsAsLongArray(), "raw level " + l + " of view setup " + setup );

				// the shear of the level in level pixels per level plane, rounded on its own
				final long[] n = new long[] { roundHalfAwayFromZero( shear[ 0 ] * f[ 2 ] / f[ 0 ] ), roundHalfAwayFromZero( shear[ 1 ] * f[ 2 ] / f[ 1 ] ) };
				final long[] offset = new long[] { n[ 0 ] < 0 ? -n[ 0 ] * ( size[ 2 ] - 1 ) : 0, n[ 1 ] < 0 ? -n[ 1 ] * ( size[ 2 ] - 1 ) : 0 };

				final RandomAccessibleInterval< UnsignedShortType > canvas = sil.getImage( tp, l );
				assertArrayEquals( new long[] { size[ 0 ] + Math.abs( n[ 0 ] ) * ( size[ 2 ] - 1 ), size[ 1 ] + Math.abs( n[ 1 ] ) * ( size[ 2 ] - 1 ), size[ 2 ] }, canvas.dimensionsAsLongArray() );

				final AffineTransform3D levelTransform = sil.getMipmapTransforms()[ l ];
				final Cursor< UnsignedShortType > c = Views.iterable( rawImg ).localizingCursor();

				long count = 0;

				while ( c.hasNext() )
				{
					c.fwd();

					final long x = c.getLongPosition( 0 ), y = c.getLongPosition( 1 ), z = c.getLongPosition( 2 );

					// level 0 on disk is the raw stack
					if ( l == 0 )
						assertEquals( pixels.value( tp, setup, x, y, z ), c.get().get() );

					// only every 7th pixel from here on
					if ( ( count++ ) % 7 != 0 )
						continue;

					// the canvas holds the raw pixel, shifted by whole pixels
					final long[] canvasPosition = new long[] { x + n[ 0 ] * z + offset[ 0 ], y + n[ 1 ] * z + offset[ 1 ], z };
					assertEquals( c.get().get(), canvas.getAt( canvasPosition ).get() );

					// its world position through level transform and the registration of the view ...
					final double[] world = new double[] { canvasPosition[ 0 ], canvasPosition[ 1 ], canvasPosition[ 2 ] };
					levelTransform.apply( world, world );
					r.getModel().apply( world, world );

					// ... is registration * calibration * (x + sx z, y + sy z, z) of the raw position at full resolution
					final double x0 = f[ 0 ] * x + 0.5 * ( f[ 0 ] - 1 ), y0 = f[ 1 ] * y + 0.5 * ( f[ 1 ] - 1 ), z0 = f[ 2 ] * z + 0.5 * ( f[ 2 ] - 1 );
					final double[] expected = new double[] {
							calScale[ 0 ] * ( x0 + shear[ 0 ] * z0 ) + t[ 0 ],
							calScale[ 1 ] * ( y0 + shear[ 1 ] * z0 ) + t[ 1 ],
							calScale[ 2 ] * z0 + t[ 2 ] };

					assertArrayEquals( expected, world, 1e-8, "view setup " + setup + ", level " + l + ", raw level pixel (" + x + ", " + y + ", " + z + ")" );
				}

				// the rest of the canvas is padding
				long nonZero = 0;
				for ( final UnsignedShortType v : Views.iterable( canvas ) )
					if ( v.get() != 0 )
						++nonZero;

				long nonZeroRaw = 0;
				for ( final UnsignedShortType v : Views.iterable( rawImg ) )
					if ( v.get() != 0 )
						++nonZeroRaw;

				assertEquals( nonZeroRaw, nonZero );
			}
		}
	}

	/** an unsheared view setup of a result: as it was, its image the raw stack */
	static void assertUnshearedSetup( final SpimData2 data, final SpimData2 input, final int setup, final int[][] factors, final int[] timepoints, final Pixels pixels )
	{
		final ViewSetup vs = data.getSequenceDescription().getViewSetups().get( setup );
		final ViewSetup before = input.getSequenceDescription().getViewSetups().get( setup );

		assertNull( Shear.of( vs ) );
		assertArrayEquals( before.getSize().dimensionsAsLongArray(), vs.getSize().dimensionsAsLongArray() );
		assertArrayEquals( before.getVoxelSize().dimensionsAsDoubleArray(), vs.getVoxelSize().dimensionsAsDoubleArray(), 0 );
		assertFalse( setupLoader( data, setup ).isSheared() );
		assertEquals( factors.length, setupLoader( data, setup ).numMipmapLevels() );

		for ( final int tp : timepoints )
		{
			final ViewRegistration r = data.getViewRegistrations().getViewRegistration( new ViewId( tp, setup ) );
			final ViewRegistration rBefore = input.getViewRegistrations().getViewRegistration( new ViewId( tp, setup ) );

			assertEquals( rBefore.getTransformList().size(), r.getTransformList().size() );

			for ( int i = 0; i < r.getTransformList().size(); ++i )
			{
				assertEquals( rBefore.getTransformList().get( i ).getName(), r.getTransformList().get( i ).getName() );
				assertArrayEquals( rBefore.getTransformList().get( i ).asAffine3D().getRowPackedCopy(), r.getTransformList().get( i ).asAffine3D().getRowPackedCopy(), 0 );
			}

			final RandomAccessibleInterval< UnsignedShortType > img = setupLoader( data, setup ).getImage( tp, 0 );
			assertArrayEquals( before.getSize().dimensionsAsLongArray(), img.dimensionsAsLongArray() );

			final Cursor< UnsignedShortType > c = Views.iterable( img ).localizingCursor();

			while ( c.hasNext() )
			{
				c.fwd();
				assertEquals( pixels.value( tp, setup, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ), c.get().get() );
			}
		}
	}

	// the mixed dataset of the end-to-end tests: two sheared view setups with different shears (one in x with a new plane
	// spacing, one negative in x and positive in y) and an unsheared one, with different sizes and voxel sizes
	static final long[][] SIZES = new long[][] { { 96, 64, 20 }, { 80, 72, 16 }, { 64, 64, 12 } };
	static final double[][] VOXELS = new double[][] { { 0.1, 0.2, 0.5 }, { 0.2, 0.2, 0.6 }, { 0.2, 0.2, 0.6 } };
	static final int[] ANGLES = new int[] { 0, 1, 2 };
	static final int[] TIMEPOINTS = new int[] { 0, 1 };
	static final double[][] SHEARS = new double[][] { { 3.4, 0 }, { -2.3, 1.6 }, null };
	static final double PLANE_SPACING_0 = 0.4;

	// 3.4 / 8 = 0.425, 2.3 / 8 = 0.29: z may join at (8,8,2)
	static final int[][] FACTORS = new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 8, 8, 2 } };

	static Map< Integer, double[] > shearMap()
	{
		final HashMap< Integer, double[] > shear = new HashMap<>();

		for ( int s = 0; s < SHEARS.length; ++s )
			if ( SHEARS[ s ] != null )
				shear.put( s, SHEARS[ s ] );

		return shear;
	}

	/** the voxel sizes after the resave and the scaling of the calibrations (the z voxel size of view setup 0 becomes its plane spacing) */
	static double[][] voxelsAfter()
	{
		return new double[][] { { 0.1, 0.2, PLANE_SPACING_0 }, VOXELS[ 1 ], VOXELS[ 2 ] };
	}

	static double[] calScale( final int setup )
	{
		final double min = minResolution( VOXELS );
		final double[] v = VOXELS[ setup ];

		// the scaling of x and y is kept, that of z follows the plane spacing
		return new double[] { v[ 0 ] / min, v[ 1 ] / min, setup == 0 ? v[ 2 ] / min * ( PLANE_SPACING_0 / v[ 2 ] ) : v[ 2 ] / min };
	}

	static void assertResult( final SpimData2 result, final SpimData2 input, final StorageFormat format, final int[][] factors )
	{
		assertTrue( result.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );

		if ( format == StorageFormat.N5 )
			assertEquals( N5ImageLoader.class, loader( result ).getUnderlyingImgLoader().getClass() );
		else
			assertEquals( AllenOMEZarrLoader.class, loader( result ).getUnderlyingImgLoader().getClass() );

		assertSame( result.getSequenceDescription(), loader( result ).getSequenceDescription() );

		for ( int s = 0; s < SHEARS.length; ++s )
		{
			if ( SHEARS[ s ] == null )
				assertUnshearedSetup( result, input, s, factors, TIMEPOINTS, HASH );
			else
				assertShearedSetup( result, s, SHEARS[ s ], SIZES[ s ], voxelsAfter()[ s ], calScale( s ), factors, TIMEPOINTS, HASH );
		}
	}

	/** a snapshot of what a resave must not change in the dataset it is given */
	static String snapshot( final SpimData2 data )
	{
		final StringBuilder sb = new StringBuilder();

		sb.append( data.getSequenceDescription().getImgLoader().getClass().getName() ).append( '\n' );

		for ( final ViewSetup vs : data.getSequenceDescription().getViewSetupsOrdered() )
			sb.append( vs.getId() ).append( ' ' ).append( System.identityHashCode( vs ) ).append( ' ' ).append( Arrays.toString( vs.getSize().dimensionsAsLongArray() ) ).append( ' ' )
				.append( Arrays.toString( vs.getVoxelSize().dimensionsAsDoubleArray() ) ).append( ' ' ).append( new TreeMap<>( vs.getAttributes() ).keySet() ).append( ' ' ).append( Shear.of( vs ) ).append( '\n' );

		for ( final ViewId v : allViews( data ) )
		{
			final ViewRegistration r = data.getViewRegistrations().getViewRegistration( v );
			sb.append( v.getTimePointId() ).append( ',' ).append( v.getViewSetupId() ).append( ' ' ).append( System.identityHashCode( r ) );

			for ( final ViewTransform t : r.getTransformList() )
				sb.append( ' ' ).append( t.getName() ).append( Arrays.toString( t.asAffine3D().getRowPackedCopy() ) );

			sb.append( '\n' );

			final ViewInterestPointLists lists = data.getViewInterestPoints().getViewInterestPoints().get( v );

			if ( lists != null )
				for ( final String label : new TreeMap<>( lists.getHashMap() ).keySet() )
				{
					final InterestPoints list = lists.getInterestPointList( label );
					sb.append( "  " ).append( label ).append( ' ' ).append( System.identityHashCode( list ) ).append( ' ' ).append( list.getInterestPointsCopy().size() ).append( ' ' ).append( list.getCorrespondingInterestPointsCopy().size() ).append( '\n' );
				}
		}

		sb.append( data.getBoundingBoxes().getBoundingBoxes().size() ).append( ' ' ).append( data.getPointSpreadFunctions().getPointSpreadFunctions().size() ).append( ' ' )
			.append( data.getStitchingResults().getPairwiseResults().size() ).append( '\n' );

		return sb.toString();
	}

	void endToEnd( final StorageFormat format ) throws Exception
	{
		final Path inDir = tempDir.resolve( "in" );
		final SpimData2 input = rawDataset( inDir, SIZES, VOXELS, ANGLES, TIMEPOINTS, HASH );

		final byte[] inputXml = Files.readAllBytes( inDir.resolve( "dataset.xml" ) );
		final String inputBefore = snapshot( input );
		final int historyBefore = input.getActionHistory().size();

		final ParametersResaveN5Api p = params( tempDir.resolve( "out" ), "sheared", format, FACTORS, Arrays.asList( 0, 1, 2 ) );
		p.shear = shearMap();
		p.planeSpacing = Collections.singletonMap( 0, PLANE_SPACING_0 );

		final SpimData2 result = Resave_N5Api.resaveN5( input, allViews( input ), p, true, inDir.resolve( "dataset.xml" ).toUri() );

		assertNotNull( result );
		assertNotSame( input, result );

		// the dataset that was resaved is as it was, in memory and on disk
		assertEquals( inputBefore, snapshot( input ) );
		assertArrayEquals( inputXml, Files.readAllBytes( inDir.resolve( "dataset.xml" ) ) );
		assertEquals( N5ImageLoader.class, input.getSequenceDescription().getImgLoader().getClass() );

		// the result in memory
		assertResult( result, input, format, FACTORS );

		// the unsheared view setup is the same object as before, the sheared ones are new
		assertSame( input.getSequenceDescription().getViewSetups().get( 2 ), result.getSequenceDescription().getViewSetups().get( 2 ) );
		assertNotSame( input.getSequenceDescription().getViewSetups().get( 0 ), result.getSequenceDescription().getViewSetups().get( 0 ) );
		assertEquals( "setup 0", result.getSequenceDescription().getViewSetups().get( 0 ).getName() );
		assertEquals( 0, result.getSequenceDescription().getViewSetups().get( 0 ).getAngle().getId() );
		assertEquals( 1, result.getSequenceDescription().getViewSetups().get( 1 ).getTile().getId() );

		// the container: raw stacks (the datasets have the raw sizes, not those of the canvases)
		final N5Reader n5 = URITools.instantiateN5Reader( format, p.n5URI );

		for ( int s = 0; s < SIZES.length; ++s )
			for ( final int tp : TIMEPOINTS )
				for ( int l = 0; l < FACTORS.length; ++l )
				{
					final String dataset = N5ApiTools.createBDVPath( new ViewId( tp, s ), l, format );
					assertTrue( n5.datasetExists( dataset ), dataset );
					assertArrayEquals( levelSize( SIZES[ s ], FACTORS, l ), Arrays.copyOf( n5.getDatasetAttributes( dataset ).getDimensions(), 3 ), dataset );
				}

		n5.close();

		// a downsampled level is the average of the raw pixels: (2,2,1) of view setup 0
		final RandomAccessibleInterval< UnsignedShortType > level1 = rawLoader( result, 0 ).getImage( 1, 1 );

		for ( final long[] q : new long[][] { { 0, 0, 0 }, { 5, 7, 3 }, { 47, 31, 19 }, { 20, 2, 11 } } )
		{
			double mean = 0;
			for ( int dy = 0; dy < 2; ++dy )
				for ( int dx = 0; dx < 2; ++dx )
					mean += HASH.value( 1, 0, 2 * q[ 0 ] + dx, 2 * q[ 1 ] + dy, q[ 2 ] ) / 4.0;

			assertEquals( mean, level1.getAt( q ).get(), 1.0 );
		}

		// "the result opens": the XML that was saved, loaded again
		final String xml = new String( Files.readAllBytes( tempDir.resolve( "out" ).resolve( "sheared.xml" ) ), StandardCharsets.UTF_8 );
		assertTrue( xml.contains( "<ImageLoader format=\"shear.viewerimgloader\">" ), xml );
		assertTrue( xml.contains( "<Attributes name=\"shear\">" ), xml );

		final SpimData2 loaded = new XmlIoSpimData2().load( p.xmlURI );
		assertResult( loaded, input, format, FACTORS );

		// the action history: the resave with the shear per view setup, and what BigStitcher-Spark is to be called with
		assertEquals( historyBefore + 1, result.getActionHistory().size() );
		final ActionRecord record = result.getActionHistory().getRecords().get( result.getActionHistory().size() - 1 );

		assertEquals( "resave", record.getActionId() );
		assertEquals( "0=3.4;1=-2.3", record.getParams().get( "shearX" ) );
		assertEquals( "1=1.6", record.getParams().get( "shearY" ) );
		assertEquals( "0=0.4", record.getParams().get( "planeSpacing" ) );
		assertEquals( "1,1,1;2,2,1;4,4,1;8,8,2", record.getParams().get( "downsampling" ) );
		assertNull( record.getParams().get( "dropExistingContent" ) );
		assertEquals( format.toString(), record.getParams().get( "storage" ) );

		final List< String > lines = ActionToSparkCli.render( record, p.xmlURI.toString() );
		assertEquals( 1, lines.size() );
		final String command = lines.get( 0 );

		assertTrue( command.startsWith( "./resave -x " ), command );
		assertTrue( command.contains( " --shearX 0=3.4 --shearX 1=-2.3 --shearY 1=1.6 --planeSpacing 0=0.4" ), command );
		assertTrue( command.contains( " -ds '1,1,1;2,2,1;4,4,1;8,8,2'" ), command );
		assertFalse( command.contains( "--dropExistingContent" ), command );

		// the recorded text read back
		assertEquals( new TreeMap<>( Map.of( 0, 3.4, 1, -2.3 ) ), ShearResave.parsePerSetup( record.getParams().get( "shearX" ), null ) );

		// the history record is also in the XML
		assertEquals( "0=3.4;1=-2.3", loaded.getActionHistory().getRecords().get( loaded.getActionHistory().size() - 1 ).getParams().get( "shearX" ) );

		// writers of the served image refuse the result instead of saving the canvas
		assertNull( ShearResave.refuseSheared( input, null, "Resaving as TIFF" ) );
		assertNull( ShearResave.refuseSheared( result, Arrays.asList( new ViewId( 0, 2 ), new ViewId( 1, 2 ) ), "Resaving as TIFF" ) );

		final String refused = ShearResave.refuseSheared( result, allViews( result ), "Resaving as TIFF" );
		assertNotNull( refused );
		assertTrue( refused.startsWith( "Resaving as TIFF is not possible for sheared" ) && refused.contains( "view setup 0" ) && refused.contains( "N5 or OME-ZARR" ), refused );
		assertNotNull( ShearResave.refuseSheared( loaded, null, "Resaving as HDF5" ) );

		final File tiffDir = tempDir.resolve( "tiff" ).toFile();
		assertThrows( IllegalArgumentException.class, () -> Resave_TIFF.writeTIFF( result, allViews( result ), tiffDir.getAbsolutePath(), false, new ProgressWriterIJ() ) );
		assertFalse( tiffDir.exists() );

		final File h5 = tempDir.resolve( "canvas.h5" ).toFile();
		final Generic_Resave_HDF5.ParametersResaveHDF5 h5Params = new Generic_Resave_HDF5.ParametersResaveHDF5(
				false, null, null, tempDir.resolve( "canvas.xml" ).toFile(), h5, false, false, 1, 0, false, 0, 0, Double.NaN, Double.NaN );
		assertThrows( IllegalArgumentException.class, () -> Generic_Resave_HDF5.writeHDF5( result, h5Params, new ProgressWriterIJ() ) );
		assertFalse( h5.exists() );

		// a second resave of the sheared dataset, to the other format: raw stacks again, the shear kept, the same result
		final StorageFormat format2 = format == StorageFormat.N5 ? StorageFormat.ZARR : StorageFormat.N5;

		for ( final SpimData2 sheared : new SpimData2[] { result, loaded } )
		{
			final String name = sheared == result ? "second" : "third";
			final String before = snapshot( sheared );

			final ParametersResaveN5Api p2 = params( tempDir.resolve( "out" ), name, format2, FACTORS, Arrays.asList( 0, 1, 2 ) );

			// the shear it has may be named again, it is the same
			if ( sheared == loaded )
				p2.shear = shearMap();

			final SpimData2 again = Resave_N5Api.resaveN5( sheared, allViews( sheared ), p2, true, p.xmlURI );

			assertNotNull( again );
			assertEquals( before, snapshot( sheared ) );
			assertResult( again, input, format2, FACTORS );
			assertResult( new XmlIoSpimData2().load( p2.xmlURI ), input, format2, FACTORS );

			// nothing became sheared in this resave: the view setups are those of the first result, and no shear is recorded
			for ( int s = 0; s < SIZES.length; ++s )
				assertSame( sheared.getSequenceDescription().getViewSetups().get( s ), again.getSequenceDescription().getViewSetups().get( s ) );

			final ActionRecord record2 = again.getActionHistory().getRecords().get( again.getActionHistory().size() - 1 );
			assertEquals( "resave", record2.getActionId() );
			assertNull( record2.getParams().get( "shearX" ) );
			assertNull( record2.getParams().get( "shearY" ) );
			assertNull( record2.getParams().get( "planeSpacing" ) );

			// every level of every view is the same raw stack as in the first container
			for ( int s = 0; s < SIZES.length; ++s )
				for ( final int tp : TIMEPOINTS )
					for ( int l = 0; l < FACTORS.length; ++l )
					{
						final Cursor< UnsignedShortType > a = Views.flatIterable( rawLoader( result, s ).getImage( tp, l ) ).cursor();
						final Cursor< UnsignedShortType > b = Views.flatIterable( rawLoader( again, s ).getImage( tp, l ) ).cursor();

						assertArrayEquals( rawLoader( result, s ).getImage( tp, l ).dimensionsAsLongArray(), rawLoader( again, s ).getImage( tp, l ).dimensionsAsLongArray() );

						while ( a.hasNext() )
							assertEquals( a.next().get(), b.next().get() );
					}
		}

		// a resave cannot change the shear a view setup has
		final ParametersResaveN5Api p3 = params( tempDir.resolve( "out" ), "changed", format2, FACTORS, Arrays.asList( 0, 1, 2 ) );
		p3.shear = Collections.singletonMap( 0, new double[] { 3.5, 0 } );

		final String error = ShearResave.validate( result, allViews( result ), p3.shear, null );
		assertNotNull( error );
		assertTrue( error.contains( "View setup 0 is sheared already (3.4, 0.0 px per plane)" ), error );
		assertNull( Resave_N5Api.resaveN5( result, allViews( result ), p3, true, null ) );
		assertFalse( new File( p3.n5URI ).exists() );
		assertFalse( new File( p3.xmlURI ).exists() );

		// a resave into the container the views are read from is refused (it would delete the images before it reads
		// them), also when it is told to overwrite; the container is as it was
		final ParametersResaveN5Api same = params( tempDir.resolve( "out" ), "sheared", format, FACTORS, Arrays.asList( 0, 1, 2 ) );
		same.xmlURI = tempDir.resolve( "out" ).resolve( "same.xml" ).toUri();
		same.overwriteExistingDatasets = true;

		assertEquals( new File( p.n5URI ), new File( same.n5URI ) );
		assertNull( Resave_N5Api.resaveN5( result, allViews( result ), same, true, null ) );
		assertFalse( new File( same.xmlURI ).exists() );
		assertResult( new XmlIoSpimData2().load( p.xmlURI ), input, format, FACTORS );
	}

	/**
	 * A mixed dataset (two view setups with different shears, in x, in y, negative, one with a new plane spacing, and an
	 * unsheared one) through the programmatic API to N5, and then again to OME-Zarr
	 */
	@Test
	public void endToEndN5() throws Exception
	{
		endToEnd( StorageFormat.N5 );
	}

	/** the same to OME-Zarr (v3), and then again to N5 */
	@Test
	public void endToEndOMEZarr() throws Exception
	{
		endToEnd( StorageFormat.ZARR );
	}

	/**
	 * To HDF5, written through the N5-API: the loader of sheared views around BigDataViewer's HDF5 loader. (One
	 * timepoint only: with several, the writer creates the HDF5 metadata of a view setup from all its views at once,
	 * which can collide; that has nothing to do with the shear.)
	 */
	@Test
	public void hdf5() throws Exception
	{
		final long[][] sizes = new long[][] { SIZES[ 0 ], SIZES[ 2 ] };
		final double[][] voxels = new double[][] { VOXELS[ 0 ], VOXELS[ 2 ] };
		final int[] timepoints = new int[] { 0 };

		final SpimData2 input = rawDataset( tempDir.resolve( "in" ), sizes, voxels, new int[] { 0, 1 }, timepoints, HASH );

		final ParametersResaveN5Api p = params( tempDir.resolve( "out" ), "sheared", StorageFormat.HDF5, FACTORS, Arrays.asList( 0, 1 ) );
		p.shear = Collections.singletonMap( 0, SHEARS[ 0 ] );
		p.planeSpacing = Collections.singletonMap( 0, PLANE_SPACING_0 );

		final SpimData2 result = Resave_N5Api.resaveN5( input, allViews( input ), p, true, null );
		assertNotNull( result );

		for ( final SpimData2 data : new SpimData2[] { result, new XmlIoSpimData2().load( p.xmlURI ) } )
		{
			assertTrue( data.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );
			assertEquals( Hdf5ImageLoader.class, loader( data ).getUnderlyingImgLoader().getClass() );

			assertShearedSetup( data, 0, SHEARS[ 0 ], SIZES[ 0 ], voxelsAfter()[ 0 ], calScale( 0 ), FACTORS, timepoints, HASH );
			assertUnshearedSetup( data, input, 1, FACTORS, timepoints, HASH );
		}
	}

	/**
	 * A known structure lands at its true position: a Gaussian blob that is round in the true (deskewed) frame, written
	 * as the raw stack a stage scan gives of it. In every level of the result the centre of mass of the canvas, mapped
	 * through level transform and registration, is where registration * calibration puts the true centre of the blob.
	 * The levels are those the resave proposes for sheared stacks, and they differ from the unsheared proposal.
	 */
	@Test
	public void structureAtTruePosition() throws Exception
	{
		final long[] size = new long[] { 520, 260, 24 };
		final double[] voxel = new double[] { 1, 1, 2 };
		final double[] shear = new double[] { 1.5, -0.6 };

		// the blob in true coordinates (raw pixels of x, y and planes)
		final double[] centre = new double[] { 271.3, 118.6, 11.4 };
		final double sigma = 9, sigmaZ = 2.5;

		final Pixels blob = ( tp, setup, x, y, z ) ->
		{
			final double dx = x + shear[ 0 ] * z - centre[ 0 ];
			final double dy = y + shear[ 1 ] * z - centre[ 1 ];
			final double dz = z - centre[ 2 ];

			return ( int ) Math.round( 60000 * Math.exp( -( dx * dx + dy * dy ) / ( 2 * sigma * sigma ) - dz * dz / ( 2 * sigmaZ * sigmaZ ) ) );
		};

		final SpimData2 input = rawDataset( tempDir.resolve( "in" ), new long[][] { size }, new double[][] { voxel }, new int[] { 0 }, new int[] { 0 }, blob );

		// the unsheared proposal joins z at once, (2,2,2); 1.5 / 2 = 0.75 px is too far, 1.5 / 4 = 0.375 px is fine
		assertEquals( "{ {1,1,1}, {2,2,2}, {4,4,4} }", bdv.export.ProposeMipmaps.getArrayString( ShearPyramid.proposeMipmaps( input.getSequenceDescription().getViewSetupsOrdered() ).get( 0 ).getExportResolutions() ) );
		final int[][] factors = new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 2 } };

		for ( final StorageFormat format : new StorageFormat[] { StorageFormat.N5, StorageFormat.ZARR } )
		{
			// no levels given: proposed
			final ParametersResaveN5Api p = params( tempDir.resolve( "out" ), "blob-" + format, format, null, null );
			p.shear = Collections.singletonMap( 0, shear );

			final SpimData2 result = Resave_N5Api.resaveN5( input, allViews( input ), p, true, null );
			assertNotNull( result );

			final ViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > raw = rawLoader( result, 0 );
			assertEquals( factors.length, raw.getMipmapResolutions().length );

			for ( int l = 0; l < factors.length; ++l )
				assertArrayEquals( new double[] { factors[ l ][ 0 ], factors[ l ][ 1 ], factors[ l ][ 2 ] }, raw.getMipmapResolutions()[ l ], 0 );

			// the levels that were written are recorded although none were given
			final ActionRecord record = result.getActionHistory().getRecords().get( result.getActionHistory().size() - 1 );
			assertEquals( "1,1,1;2,2,1;4,4,2", record.getParams().get( "downsampling" ) );
			assertEquals( "0=1.5", record.getParams().get( "shearX" ) );
			assertEquals( "0=-0.6", record.getParams().get( "shearY" ) );
			assertNull( record.getParams().get( "planeSpacing" ) );

			// the z voxel size is kept without a plane spacing
			assertArrayEquals( voxel, result.getSequenceDescription().getViewSetups().get( 0 ).getVoxelSize().dimensionsAsDoubleArray(), 0 );

			for ( final SpimData2 data : new SpimData2[] { result, new XmlIoSpimData2().load( p.xmlURI ) } )
			{
				final ViewRegistration r = data.getViewRegistrations().getViewRegistration( new ViewId( 0, 0 ) );
				r.updateModel();

				// where the centre of the blob belongs: registration * calibration * true position
				final double[] t = translation( 0 );
				final double[] expected = new double[] { centre[ 0 ] + t[ 0 ], centre[ 1 ] + t[ 1 ], 2 * centre[ 2 ] + t[ 2 ] };

				final ShearViewerSetupImgLoader< UnsignedShortType, VolatileUnsignedShortType > sil = setupLoader( data, 0 );
				assertEquals( factors.length, sil.numMipmapLevels() );

				for ( int l = 0; l < factors.length; ++l )
				{
					final AffineTransform3D toWorld = r.getModel().copy();
					toWorld.concatenate( sil.getMipmapTransforms()[ l ] );

					final Cursor< UnsignedShortType > c = Views.iterable( sil.getImage( 0, l ) ).localizingCursor();
					final double[] sum = new double[ 3 ];
					final double[] position = new double[ 3 ];
					double weight = 0;

					while ( c.hasNext() )
					{
						final int v = c.next().get();

						if ( v == 0 )
							continue;

						c.localize( position );
						toWorld.apply( position, position );

						for ( int d = 0; d < 3; ++d )
							sum[ d ] += v * position[ d ];

						weight += v;
					}

					assertTrue( weight > 0 );

					// to a thousandth of a pixel, at every level (the differences are about 1e-5)
					assertEquals( expected[ 0 ], sum[ 0 ] / weight, 0.001, format + ", level " + l + ", x" );
					assertEquals( expected[ 1 ], sum[ 1 ] / weight, 0.001, format + ", level " + l + ", y" );
					assertEquals( expected[ 2 ], sum[ 2 ] / weight, 0.001, format + ", level " + l + ", z" );
				}
			}
		}

		// entered levels that break the rule are refused: nothing is written
		final ParametersResaveN5Api p = params( tempDir.resolve( "out" ), "refused", StorageFormat.N5, new int[][] { { 1, 1, 1 }, { 2, 2, 2 } }, Arrays.asList( 0 ) );
		p.shear = Collections.singletonMap( 0, shear );

		assertNull( Resave_N5Api.resaveN5( input, allViews( input ), p, true, null ) );
		assertFalse( new File( p.n5URI ).exists() );
		assertFalse( new File( p.xmlURI ).exists() );

		// without the shear the same levels are what they always were
		final ParametersResaveN5Api unsheared = params( tempDir.resolve( "out" ), "unsheared", StorageFormat.N5, null, null );
		final SpimData2 plain = Resave_N5Api.resaveN5( input, allViews( input ), unsheared, true, null );

		assertNotNull( plain );
		assertEquals( N5ImageLoader.class, plain.getSequenceDescription().getImgLoader().getClass() );
		assertSame( input.getSequenceDescription().getViewSetups().get( 0 ), plain.getSequenceDescription().getViewSetups().get( 0 ) );
		assertSame( input.getViewRegistrations().getViewRegistration( new ViewId( 0, 0 ) ), plain.getViewRegistrations().getViewRegistration( new ViewId( 0, 0 ) ) );
		assertArrayEquals( new double[][] { { 1, 1, 1 }, { 2, 2, 2 }, { 4, 4, 4 } }, ( ( N5ImageLoader ) plain.getSequenceDescription().getImgLoader() ).getSetupImgLoader( 0 ).getMipmapResolutions() );

		final ActionRecord plainRecord = plain.getActionHistory().getRecords().get( plain.getActionHistory().size() - 1 );
		assertNull( plainRecord.getParams().get( "shearX" ) );
		assertNull( plainRecord.getParams().get( "downsampling" ) );
		assertFalse( ActionToSparkCli.render( plainRecord, null ).get( 0 ).contains( "--shear" ) );
	}

	static void addInterestPoints( final SpimData2 data, final ViewId viewId, final String label, final int n )
	{
		final ArrayList< InterestPoint > points = new ArrayList<>();

		for ( int i = 0; i < n; ++i )
			points.add( new InterestPoint( i, new double[] { 3 + i, 5 + 2 * i, 1 + i % 7 } ) );

		final InterestPoints list = InterestPoints.newInstance( data.getBasePathURI(), viewId, label );
		list.setInterestPoints( points );
		list.setCorrespondingInterestPoints( new ArrayList<>() );
		list.setParameters( "test points" );

		data.getViewInterestPoints().getViewInterestPointLists( viewId ).addInterestPointList( label, list );
	}

	/** n correspondences between the first n points of a label of two views, in both lists */
	static void addCorrespondences( final SpimData2 data, final ViewId a, final ViewId b, final String label, final int n )
	{
		for ( final Pair< ViewId, ViewId > pair : Arrays.asList( new ValuePair<>( a, b ), new ValuePair<>( b, a ) ) )
		{
			final InterestPoints list = data.getViewInterestPoints().getViewInterestPointLists( pair.getA() ).getInterestPointList( label );
			final ArrayList< CorrespondingInterestPoints > correspondences = new ArrayList<>( list.getCorrespondingInterestPointsCopy() );

			for ( int i = 0; i < n; ++i )
				correspondences.add( new CorrespondingInterestPoints( i, pair.getB(), label, i ) );

			list.setCorrespondingInterestPoints( correspondences );
		}
	}

	static Set< String > partners( final InterestPoints list )
	{
		return list.getCorrespondingInterestPointsCopy().stream().map( c -> c.getCorrespondingViewId().getTimePointId() + "," + c.getCorrespondingViewId().getViewSetupId() ).collect( Collectors.toSet() );
	}

	/**
	 * Existing content (section 5.2): interest points, PSFs, bounding boxes and stitching results are not carried over
	 * for views that become sheared. The API refuses unless it is told to drop them; then the sheared views have no
	 * interest points, the other views keep theirs without the correspondences to the sheared views, and the dataset
	 * that was resaved keeps everything. Without such content nothing is asked for.
	 */
	@Test
	public void existingContent() throws Exception
	{
		// view setups 0 and 1 become sheared, 2 and 3 do not
		final long[][] sizes = new long[][] { { 48, 40, 10 }, { 48, 40, 10 }, { 48, 40, 10 }, { 48, 40, 10 } };
		final double[][] voxels = new double[][] { { 0.2, 0.2, 0.5 }, { 0.2, 0.2, 0.5 }, { 0.2, 0.2, 0.5 }, { 0.2, 0.2, 0.5 } };
		final int[] timepoints = new int[] { 0 };

		final Path inDir = tempDir.resolve( "in" );
		final SpimData2 input = rawDataset( inDir, sizes, voxels, new int[] { 0, 0, 1, 1 }, timepoints, HASH );
		final URI inputXml = inDir.resolve( "dataset.xml" ).toUri();

		final Map< Integer, double[] > shear = new HashMap<>();
		shear.put( 0, new double[] { 2, 0 } );
		shear.put( 1, new double[] { 2, 0 } );

		final int[][] factors = new int[][] { { 1, 1, 1 }, { 2, 2, 1 } };

		// nothing there: no need to say anything
		assertTrue( ShearResave.existingContent( input, allViews( input ), shear.keySet() ).isEmpty() );

		// interest points 'beads' in all views, 'nuclei' in views 1 and 3; correspondences 0-1, 0-2, 1-2, 2-3 ('beads')
		for ( int s = 0; s < 4; ++s )
			addInterestPoints( input, new ViewId( 0, s ), "beads", 20 );

		addInterestPoints( input, new ViewId( 0, 1 ), "nuclei", 8 );
		addInterestPoints( input, new ViewId( 0, 3 ), "nuclei", 8 );

		addCorrespondences( input, new ViewId( 0, 0 ), new ViewId( 0, 1 ), "beads", 5 );
		addCorrespondences( input, new ViewId( 0, 0 ), new ViewId( 0, 2 ), "beads", 6 );
		addCorrespondences( input, new ViewId( 0, 1 ), new ViewId( 0, 2 ), "beads", 7 );
		addCorrespondences( input, new ViewId( 0, 2 ), new ViewId( 0, 3 ), "beads", 9 );

		// content of unsheared views only is no reason to refuse
		assertTrue( new XmlIoSpimData2().save( input, inputXml ) );
		assertTrue( ShearResave.existingContent( input, allViews( input ), Collections.emptySet() ).isEmpty() );

		List< String > content = ShearResave.existingContent( input, allViews( input ), shear.keySet() );
		assertEquals( Arrays.asList(
				"the interest points 'beads' of 2 view(s), with their correspondences and embeddings",
				"the interest points 'nuclei' of 1 view(s), with their correspondences and embeddings" ), content );

		// the programmatic API refuses, and writes nothing
		final ParametersResaveN5Api refused = params( tempDir.resolve( "out" ), "refused", StorageFormat.N5, factors, Arrays.asList( 0, 1, 2, 3 ) );
		refused.shear = shear;

		assertNull( Resave_N5Api.resaveN5( input, allViews( input ), refused, true, inputXml ) );
		assertFalse( new File( refused.n5URI ).exists() );
		assertFalse( new File( refused.xmlURI ).exists() );

		// resaving only the unsheared views, or all without a shear, is not refused
		final ParametersResaveN5Api unsheared = params( tempDir.resolve( "out" ), "unsheared", StorageFormat.N5, factors, Arrays.asList( 0, 1, 2, 3 ) );
		final SpimData2 plain = Resave_N5Api.resaveN5( input, allViews( input ), unsheared, false, inputXml );
		assertNotNull( plain );
		assertSame( input.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, 0 ) ), plain.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, 0 ) ) );

		// more content, in memory: a PSF of a sheared and of an unsheared view, two bounding boxes, three stitching results
		input.getPointSpreadFunctions().addPSF( new ViewId( 0, 1 ), new PointSpreadFunction( input, new ViewId( 0, 1 ), ArrayImgs.floats( 3, 3, 3 ) ) );
		input.getPointSpreadFunctions().addPSF( new ViewId( 0, 2 ), new PointSpreadFunction( input, new ViewId( 0, 2 ), ArrayImgs.floats( 3, 3, 3 ) ) );
		input.getBoundingBoxes().addBoundingBox( new BoundingBox( "all", new int[] { 0, 0, 0 }, new int[] { 100, 100, 50 } ) );
		input.getBoundingBoxes().addBoundingBox( new BoundingBox( "small", new int[] { 10, 10, 10 }, new int[] { 20, 20, 20 } ) );

		for ( final int[] pair : new int[][] { { 0, 1 }, { 1, 2 }, { 2, 3 } } )
		{
			final Pair< Group< ViewId >, Group< ViewId > > key = new ValuePair<>( new Group<>( new ViewId( 0, pair[ 0 ] ) ), new Group<>( new ViewId( 0, pair[ 1 ] ) ) );
			input.getStitchingResults().setPairwiseResultForPair( key, new PairwiseStitchingResult<>( key, new FinalRealInterval( new double[ 3 ], new double[] { 10, 10, 10 } ), new AffineTransform3D(), 0.9, 1.0 ) );
		}

		content = ShearResave.existingContent( input, allViews( input ), shear.keySet() );
		assertEquals( Arrays.asList(
				"the interest points 'beads' of 2 view(s), with their correspondences and embeddings",
				"the interest points 'nuclei' of 1 view(s), with their correspondences and embeddings",
				"the point spread functions of 1 view(s)",
				"2 bounding box(es): 'all', 'small'",
				"2 pairwise stitching result(s)" ), content );

		final String inputBefore = snapshot( input );
		final List< InterestPoints > inputLists = new ArrayList<>();
		for ( int s = 0; s < 4; ++s )
			inputLists.add( input.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, s ) ).getInterestPointList( "beads" ) );

		// with the flag: dropped for the sheared views
		final Path outDir = tempDir.resolve( "elsewhere" );
		final ParametersResaveN5Api p = params( outDir, "sheared", StorageFormat.N5, factors, Arrays.asList( 0, 1, 2, 3 ) );
		p.shear = shear;
		p.dropExistingContent = true;

		final SpimData2 result = Resave_N5Api.resaveN5( input, allViews( input ), p, false, inputXml );
		assertNotNull( result );

		// the input: all as it was, the very same lists
		assertEquals( inputBefore, snapshot( input ) );
		for ( int s = 0; s < 4; ++s )
			assertSame( inputLists.get( s ), input.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, s ) ).getInterestPointList( "beads" ) );
		assertEquals( new HashSet<>( Arrays.asList( "0,0", "0,1", "0,3" ) ), partners( inputLists.get( 2 ) ) );
		assertEquals( 2, input.getBoundingBoxes().getBoundingBoxes().size() );
		assertEquals( 3, input.getStitchingResults().getPairwiseResults().size() );
		assertEquals( 2, input.getPointSpreadFunctions().getPointSpreadFunctions().size() );

		// the result: no interest points for the sheared views
		final Map< ViewId, ViewInterestPointLists > lists = result.getViewInterestPoints().getViewInterestPoints();

		assertTrue( lists.get( new ViewId( 0, 0 ) ) == null || lists.get( new ViewId( 0, 0 ) ).getHashMap().isEmpty() );
		assertTrue( lists.get( new ViewId( 0, 1 ) ) == null || lists.get( new ViewId( 0, 1 ) ).getHashMap().isEmpty() );

		// view 2 pointed to the sheared views: its lists are copies without those correspondences (9 to view 3 remain)
		final InterestPoints beads2 = lists.get( new ViewId( 0, 2 ) ).getInterestPointList( "beads" );
		assertNotSame( inputLists.get( 2 ), beads2 );
		assertEquals( 20, beads2.getInterestPointsCopy().size() );
		assertEquals( 9, beads2.getCorrespondingInterestPointsCopy().size() );
		assertEquals( Collections.singleton( "0,3" ), partners( beads2 ) );
		assertEquals( "test points", beads2.getParameters() );

		// view 3 did not: its lists are those of the input, as in every resave
		assertSame( input.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, 3 ) ), lists.get( new ViewId( 0, 3 ) ) );
		assertEquals( new HashSet<>( Arrays.asList( "beads", "nuclei" ) ), lists.get( new ViewId( 0, 3 ) ).getHashMap().keySet() );

		// no bounding boxes, no PSFs (as after every resave), the stitching result of the unsheared pair
		assertTrue( result.getBoundingBoxes().getBoundingBoxes().isEmpty() );
		assertTrue( result.getPointSpreadFunctions().getPointSpreadFunctions().isEmpty() );
		assertEquals( 1, result.getStitchingResults().getPairwiseResults().size() );
		assertEquals( 2, result.getStitchingResults().getPairwiseResults().keySet().iterator().next().getA().getViews().iterator().next().getViewSetupId() );

		// kept: intensity coefficients, display settings and the action history (with the resave and its flag)
		assertSame( input.getIntensityAdjustments(), result.getIntensityAdjustments() );
		assertSame( input.getDisplaySettings(), result.getDisplaySettings() );

		final ActionRecord record = result.getActionHistory().getRecords().get( result.getActionHistory().size() - 1 );
		assertEquals( "0-1=2.0", record.getParams().get( "shearX" ) );
		assertNull( record.getParams().get( "shearY" ) );
		assertEquals( "true", record.getParams().get( "dropExistingContent" ) );
		assertTrue( ActionToSparkCli.render( record, null ).get( 0 ).contains( " --shearX 0-1=2.0 --dropExistingContent" ), ActionToSparkCli.render( record, null ).get( 0 ) );

		// the images are sheared and the dataset opens: saved the way the explorer saves a dataset at a new location
		for ( final ViewInterestPointLists l : result.getViewInterestPoints().getViewInterestPoints().values() )
			for ( final InterestPoints list : l.getHashMap().values() )
			{
				list.getInterestPointsCopy();
				list.getCorrespondingInterestPointsCopy();
				list.setBasePath( outDir.toUri() );
			}

		assertTrue( new XmlIoSpimData2().save( result, p.xmlURI ) );

		final SpimData2 loaded = new XmlIoSpimData2().load( p.xmlURI );
		assertTrue( loaded.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );
		assertNotNull( Shear.of( loaded.getSequenceDescription().getViewSetups().get( 0 ) ) );
		assertSame( Shear.of( loaded.getSequenceDescription().getViewSetups().get( 0 ) ), Shear.of( loaded.getSequenceDescription().getViewSetups().get( 1 ) ) );
		assertNull( Shear.of( loaded.getSequenceDescription().getViewSetups().get( 2 ) ) );

		final Map< ViewId, ViewInterestPointLists > loadedLists = loaded.getViewInterestPoints().getViewInterestPoints();
		assertTrue( loadedLists.get( new ViewId( 0, 0 ) ) == null || loadedLists.get( new ViewId( 0, 0 ) ).getHashMap().isEmpty() );
		assertTrue( loadedLists.get( new ViewId( 0, 1 ) ) == null || loadedLists.get( new ViewId( 0, 1 ) ).getHashMap().isEmpty() );
		assertEquals( 20, loadedLists.get( new ViewId( 0, 2 ) ).getInterestPointList( "beads" ).getInterestPointsCopy().size() );
		assertEquals( Collections.singleton( "0,3" ), partners( loadedLists.get( new ViewId( 0, 2 ) ).getInterestPointList( "beads" ) ) );
		assertEquals( Collections.singleton( "0,2" ), partners( loadedLists.get( new ViewId( 0, 3 ) ).getInterestPointList( "beads" ) ) );
		assertEquals( 8, loadedLists.get( new ViewId( 0, 3 ) ).getInterestPointList( "nuclei" ).getInterestPointsCopy().size() );

		// the dataset that was resaved, read from its XML again: every list and every correspondence is there
		final SpimData2 reloaded = new XmlIoSpimData2().load( inputXml );
		final Map< ViewId, ViewInterestPointLists > reloadedLists = reloaded.getViewInterestPoints().getViewInterestPoints();

		for ( int s = 0; s < 4; ++s )
			assertEquals( 20, reloadedLists.get( new ViewId( 0, s ) ).getInterestPointList( "beads" ).getInterestPointsCopy().size() );

		assertEquals( new HashSet<>( Arrays.asList( "0,1", "0,2" ) ), partners( reloadedLists.get( new ViewId( 0, 0 ) ).getInterestPointList( "beads" ) ) );
		assertEquals( new HashSet<>( Arrays.asList( "0,0", "0,2" ) ), partners( reloadedLists.get( new ViewId( 0, 1 ) ).getInterestPointList( "beads" ) ) );
		assertEquals( new HashSet<>( Arrays.asList( "0,0", "0,1", "0,3" ) ), partners( reloadedLists.get( new ViewId( 0, 2 ) ).getInterestPointList( "beads" ) ) );
		assertEquals( 22, reloadedLists.get( new ViewId( 0, 2 ) ).getInterestPointList( "beads" ).getCorrespondingInterestPointsCopy().size() );
		assertEquals( 8, reloadedLists.get( new ViewId( 0, 1 ) ).getInterestPointList( "nuclei" ).getInterestPointsCopy().size() );
		assertNull( Shear.of( reloaded.getSequenceDescription().getViewSetups().get( 0 ) ) );
		assertEquals( N5ImageLoader.class, reloaded.getSequenceDescription().getImgLoader().getClass() );
	}

	/**
	 * The parameters: what is refused, which view setups become sheared, the shear from stage step and angle (the
	 * values of the Shroff views), and the text form of values per view setup
	 */
	@Test
	public void parameters() throws Exception
	{
		final SpimData2 input = rawDataset( tempDir.resolve( "in" ), new long[][] { { 32, 32, 8 }, { 32, 32, 8 }, { 32, 32, 8 } }, new double[][] { { 0.2, 0.2, 0.5 }, { 0.2, 0.2, 0.5 }, { 0.2, 0.2, 0.5 } }, new int[] { 0, 1, 1 }, new int[] { 0 }, HASH );
		final List< ViewId > views = allViews( input );
		final List< ViewId > firstTwo = views.subList( 0, 2 );

		// nothing given: an ordinary resave
		assertNull( ShearResave.validate( input, views, null, null ) );
		assertTrue( ShearResave.newShears( input, views, null ).isEmpty() );
		assertTrue( ShearResave.newShears( input, views, new HashMap<>() ).isEmpty() );

		final Map< Integer, double[] > shear = new HashMap<>();
		shear.put( 0, new double[] { 2.5, 0 } );
		shear.put( 1, new double[] { 0, 0 } ); // not sheared
		shear.put( 2, new double[] { 0, -1.5 } );
		shear.put( 17, new double[] { 1, 1 } ); // no such view setup: ignored

		assertNull( ShearResave.validate( input, views, shear, null ) );
		assertEquals( new HashSet<>( Arrays.asList( 0, 2 ) ), ShearResave.newShears( input, views, shear ).keySet() );
		assertEquals( Collections.singleton( 0 ), ShearResave.newShears( input, firstTwo, shear ).keySet() );
		assertArrayEquals( new double[] { 0, -1.5 }, ShearResave.newShears( input, views, shear ).get( 2 ), 0 );

		// plane spacings: only for view setups that get a shear, and positive
		assertNull( ShearResave.validate( input, views, shear, Collections.singletonMap( 2, 0.3 ) ) );
		assertNull( ShearResave.validate( input, firstTwo, shear, Collections.singletonMap( 2, 0.3 ) ) );
		assertTrue( ShearResave.validate( input, views, shear, Collections.singletonMap( 1, 0.3 ) ).contains( "view setup 1, which gets no shear" ) );
		assertTrue( ShearResave.validate( input, views, null, Collections.singletonMap( 0, 0.3 ) ).contains( "view setup 0, which gets no shear" ) );
		assertTrue( ShearResave.validate( input, views, shear, Collections.singletonMap( 0, -0.3 ) ).contains( "must be a positive number" ) );
		assertTrue( ShearResave.validate( input, views, shear, Collections.singletonMap( 0, Double.NaN ) ).contains( "must be a positive number" ) );

		// shears that are no shears
		assertTrue( ShearResave.validate( input, views, Collections.singletonMap( 0, new double[] { 1 } ), null ).contains( "two finite numbers" ) );
		assertTrue( ShearResave.validate( input, views, Collections.singletonMap( 0, new double[] { 1, Double.POSITIVE_INFINITY } ), null ).contains( "two finite numbers" ) );
		assertTrue( ShearResave.validate( input, views, Collections.singletonMap( 0, null ), null ).contains( "two finite numbers" ) );

		// the API refuses them
		final ParametersResaveN5Api p = params( tempDir.resolve( "out" ), "refused", StorageFormat.N5, null, null );
		p.shear = shear;
		p.planeSpacing = Collections.singletonMap( 1, 0.3 );
		assertNull( Resave_N5Api.resaveN5( input, views, p, true, null ) );
		assertFalse( new File( p.n5URI ).exists() );

		// stage step and angle: the Shroff views (section 3.3 of the design)
		assertEquals( 13.52, ShearResave.shear( 1, 56.7, 0.0618 ), 0.01 );
		assertEquals( 0.549, ShearResave.planeSpacing( 1, 56.7 ), 0.0005 );
		assertEquals( 6.23, ShearResave.shear( 1, 33.3, 0.0881 ), 0.01 );
		assertEquals( 0.836, ShearResave.planeSpacing( 1, 33.3 ), 0.0005 );
		assertEquals( -13.52, ShearResave.shear( -1, 56.7, 0.0618 ), 0.01 );
		assertEquals( 0.549, ShearResave.planeSpacing( -1, 56.7 ), 0.0005 );
		assertEquals( -13.52, ShearResave.shear( 1, -56.7, 0.0618 ), 0.01 );

		// for a group of view setups: each with its own pixel size along the sheared axis
		final List< ViewSetup > a = new ArrayList<>();
		a.add( new ViewSetup( 0, "A", new FinalDimensions( 2048, 1024, 201 ), new FinalVoxelDimensions( "um", 0.0618, 0.1236, 1.0 ), new Tile( 0 ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) ) );
		a.add( new ViewSetup( 1, "B", new FinalDimensions( 1408, 704, 201 ), new FinalVoxelDimensions( "um", 0.0881, 0.1762, 1.0 ), new Tile( 0 ), new Channel( 0 ), new Angle( 1 ), new Illumination( 0 ) ) );

		final Map< Integer, double[] > stageShear = new HashMap<>();
		final Map< Integer, Double > stageSpacing = new HashMap<>();

		assertNull( ShearResave.putStageScan( stageShear, stageSpacing, a, 1.0, 56.7, 0 ) );
		assertEquals( 13.52, stageShear.get( 0 )[ 0 ], 0.01 );
		assertEquals( 0, stageShear.get( 0 )[ 1 ], 0 );
		assertEquals( 1.0 * Math.sin( Math.toRadians( 56.7 ) ) / 0.0881, stageShear.get( 1 )[ 0 ], 1e-12 );
		assertEquals( 0.549, stageSpacing.get( 0 ), 0.0005 );
		assertEquals( stageSpacing.get( 0 ), stageSpacing.get( 1 ), 0 );

		// along y: the pixel size of y
		stageShear.clear();
		stageSpacing.clear();
		assertNull( ShearResave.putStageScan( stageShear, stageSpacing, a.subList( 0, 1 ), 1.0, 56.7, 1 ) );
		assertArrayEquals( new double[] { 0, 13.52 / 2 }, stageShear.get( 0 ), 0.005 );

		// no step or no angle: not sheared; an angle of 90 degrees or more is refused
		stageShear.clear();
		stageSpacing.clear();
		assertNull( ShearResave.putStageScan( stageShear, stageSpacing, a, 0, 56.7, 0 ) );
		assertNull( ShearResave.putStageScan( stageShear, stageSpacing, a, 1, 0, 0 ) );
		assertNotNull( ShearResave.putStageScan( stageShear, stageSpacing, a, 1, 90, 0 ) );
		assertTrue( stageShear.isEmpty() && stageSpacing.isEmpty() );

		// in pixels per plane: the same for all view setups of the group, the plane spacing only if given
		ShearResave.putShear( stageShear, stageSpacing, a, 0, 0, 0.5 );
		assertTrue( stageShear.isEmpty() && stageSpacing.isEmpty() );
		ShearResave.putShear( stageShear, stageSpacing, a, 13.52, 0, 0 );
		assertEquals( 2, stageShear.size() );
		assertTrue( stageSpacing.isEmpty() );
		ShearResave.putShear( stageShear, stageSpacing, a.subList( 1, 2 ), 6.23, 0, 0.836 );
		assertArrayEquals( new double[] { 6.23, 0 }, stageShear.get( 1 ), 0 );
		assertEquals( Collections.singletonMap( 1, 0.836 ), stageSpacing );

		// what is shown for it (View_A: 14 whole pixels, leftover -0.48, canvas 4848 px wide)
		final List< String > lines = ShearResave.describe( a, stageShear, stageSpacing );
		assertEquals( 2, lines.size() );
		assertEquals( "View setup 0: shear (13.52, 0.0) px per plane = (14, 0) whole pixels + leftover (-0.48, 0.0); z voxel size 1.0 um (kept); image size 2048x1024x201 -> 4848x1024x201", lines.get( 0 ) );
		assertEquals( "View setup 1: shear (6.23, 0.0) px per plane = (6, 0) whole pixels + leftover (0.23, 0.0); plane spacing (z voxel size) 0.836 um, was 1.0; image size 1408x704x201 -> 2608x704x201", lines.get( 1 ) );

		// the view setups as they will be: the sheared ones are copies, the others the same objects
		final List< ViewSetup > sheared = ShearResave.shearedSetups( a, Collections.singletonMap( 1, new double[] { 6.23, 0 } ), stageSpacing );
		assertSame( a.get( 0 ), sheared.get( 0 ) );
		assertNotSame( a.get( 1 ), sheared.get( 1 ) );
		assertNull( Shear.of( a.get( 1 ) ) );
		assertArrayEquals( new long[] { 1408, 704, 201 }, a.get( 1 ).getSize().dimensionsAsLongArray() );
		assertArrayEquals( new long[] { 2608, 704, 201 }, sheared.get( 1 ).getSize().dimensionsAsLongArray() );
		assertArrayEquals( new double[] { 0.0881, 0.1762, 0.836 }, sheared.get( 1 ).getVoxelSize().dimensionsAsDoubleArray(), 0 );
		assertEquals( new ShearGeometry( 6.23, 0, new long[] { 1408, 704, 201 } ), ShearGeometry.of( sheared.get( 1 ) ) );

		// values per view setup as text, for the action history and the command line
		final Map< Integer, Double > values = new TreeMap<>();
		for ( final int id : new int[] { 0, 1, 2, 3, 8 } )
			values.put( id, 13.52 );
		for ( final int id : new int[] { 4, 5, 6, 7 } )
			values.put( id, -6.23 );
		values.put( 12, 0.1 + 0.2 );

		final String text = ShearResave.formatPerSetup( values );
		assertEquals( "0-3,8=13.52;4-7=-6.23;12=0.30000000000000004", text );
		assertEquals( values, ShearResave.parsePerSetup( text, null ) );
		assertNull( ShearResave.formatPerSetup( new HashMap<>() ) );
		assertNull( ShearResave.formatPerSetup( null ) );
		assertTrue( ShearResave.parsePerSetup( null, null ).isEmpty() );
		assertTrue( ShearResave.parsePerSetup( " ", null ).isEmpty() );

		// just a value: for all view setups
		assertEquals( new TreeMap<>( Map.of( 3, -13.52, 5, -13.52 ) ), ShearResave.parsePerSetup( "-13.52", Arrays.asList( 3, 5 ) ) );
		assertEquals( new TreeMap<>( Map.of( 0, 1.5, 1, 1.5, 4, 2.0 ) ), ShearResave.parsePerSetup( " 0 - 1 = 1.5 ; 4=2 ", null ) );

		assertThrows( IllegalArgumentException.class, () -> ShearResave.parsePerSetup( "13.52", null ) );
		assertThrows( IllegalArgumentException.class, () -> ShearResave.parsePerSetup( "0-1=a", null ) );
		assertThrows( IllegalArgumentException.class, () -> ShearResave.parsePerSetup( "3-1=2", null ) );
		assertThrows( IllegalArgumentException.class, () -> ShearResave.parsePerSetup( "0-2=1;2=3", null ) );

		// the record of a resave: axes without a shear and view setups without a plane spacing are left out
		final LinkedHashMap< String, String > params = new LinkedHashMap<>();
		Resave_N5Api.recordShear( params, new TreeMap<>( Map.of( 0, new double[] { 13.52, 0 }, 1, new double[] { 13.52, 0 }, 4, new double[] { 0, -2 } ) ), Collections.singletonMap( 4, 0.7 ), true );
		assertEquals( "{shearX=0-1=13.52, shearY=4=-2.0, planeSpacing=4=0.7, dropExistingContent=true}", params.toString() );

		params.clear();
		Resave_N5Api.recordShear( params, new TreeMap<>(), Collections.singletonMap( 4, 0.7 ), true );
		assertTrue( params.isEmpty() );
	}

	/**
	 * What the dialog does with its downsampling factors once the shear is known (no dialog needed): factors that keep
	 * the rule for sheared stacks are used as they are, the untouched proposal that breaks it is replaced by the
	 * proposal for sheared stacks, factors entered by hand that break it are refused
	 */
	@Test
	public void levelsOfTheDialog()
	{
		final List< ViewSetup > setups = new ArrayList<>();
		setups.add( new ViewSetup( 0, "A", new FinalDimensions( 2048, 1024, 2000 ), new FinalVoxelDimensions( "um", 0.0618, 0.1236, 1.0 ), new Tile( 0 ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) ) );
		setups.add( new ViewSetup( 1, "C", new FinalDimensions( 1024, 2048, 2000 ), new FinalVoxelDimensions( "um", 0.1068947, 0.05344735, 0.5 ), new Tile( 0 ), new Channel( 0 ), new Angle( 1 ), new Illumination( 0 ) ) );

		// what a dialog proposes before it knows about a shear (View_C's proposal: z joins at (16,16,2))
		final int[][] proposed = ShearPyramid.proposeMipmaps( setups ).get( 1 ).getExportResolutions();
		assertArrayEquals( new int[] { 16, 16, 2 }, proposed[ 4 ] );
		final int[][] blockSizes = new int[ proposed.length ][];
		Arrays.fill( blockSizes, new int[] { 128, 128, 64 } );

		final ParametersResaveN5Api p = new ParametersResaveN5Api();
		p.resolutions = proposed;
		p.subdivisions = blockSizes;

		// no shear: nothing to say, nothing changes
		assertNull( ParametersResaveN5Api.shearedLevels( p, setups, true ) );
		assertNull( ParametersResaveN5Api.shearedLevels( p, setups, false ) );
		assertSame( proposed, p.resolutions );

		// View_A becomes sheared: the proposal joins z too early, it is replaced
		p.shear = Collections.singletonMap( 0, new double[] { 13.52, 0 } );
		p.planeSpacing = Collections.singletonMap( 0, 0.549 );

		assertNotNull( ShearPyramid.check( proposed, ShearResave.shearedSetups( setups, p.shear, p.planeSpacing ) ) );

		String message = ParametersResaveN5Api.shearedLevels( p, setups, true );
		assertNotNull( message );
		assertFalse( message.startsWith( "ERROR" ), message );
		assertTrue( message.contains( bdv.export.ProposeMipmaps.getArrayString( proposed ) ) && message.contains( bdv.export.ProposeMipmaps.getArrayString( p.resolutions ) ), message );

		final List< ViewSetup > sheared = ShearResave.shearedSetups( setups, p.shear, p.planeSpacing );
		assertTrue( Arrays.deepEquals( ShearPyramid.proposeMipmaps( sheared ).get( 0 ).getExportResolutions(), p.resolutions ) );
		assertFalse( Arrays.deepEquals( proposed, p.resolutions ) );
		assertNull( ShearPyramid.check( p.resolutions, sheared ) );

		// one block size per level, the one of the first level
		assertEquals( p.resolutions.length, p.subdivisions.length );
		for ( final int[] blockSize : p.subdivisions )
			assertArrayEquals( new int[] { 128, 128, 64 }, blockSize );

		// the view setups of the dataset are not touched by any of this
		assertNull( Shear.of( setups.get( 0 ) ) );
		assertArrayEquals( new long[] { 2048, 1024, 2000 }, setups.get( 0 ).getSize().dimensionsAsLongArray() );

		// the same factors entered by hand: refused, and left as they are
		p.resolutions = proposed;
		p.subdivisions = blockSizes;

		message = ParametersResaveN5Api.shearedLevels( p, setups, false );
		assertNotNull( message );
		assertTrue( message.startsWith( "ERROR: The resolution level" ) && message.contains( "view setup 0" ), message );
		assertSame( proposed, p.resolutions );

		// entered factors that keep the rule are used as they are
		final int[][] valid = new int[][] { { 1, 1, 1 }, { 4, 4, 1 }, { 32, 32, 2 } };
		p.resolutions = valid;
		p.subdivisions = new int[][] { { 64, 64, 64 }, { 64, 64, 64 }, { 32, 32, 32 } };

		assertNull( ParametersResaveN5Api.shearedLevels( p, setups, false ) );
		assertSame( valid, p.resolutions );
		assertEquals( 32, p.subdivisions[ 2 ][ 0 ] );

		// an untouched proposal is replaced by the proposal for sheared stacks even if it keeps the rule: the dialog and
		// a resave without one give the same levels (here View_A's own proposal, made with the stage step as z voxel size)
		final int[][] proposedA = ShearPyramid.proposeMipmaps( setups ).get( 0 ).getExportResolutions();
		assertNull( ShearPyramid.check( proposedA, sheared ) );
		p.resolutions = proposedA;
		p.subdivisions = blockSizes;

		message = ParametersResaveN5Api.shearedLevels( p, setups, true );
		assertNotNull( message );
		assertFalse( message.startsWith( "ERROR" ), message );
		assertTrue( Arrays.deepEquals( ShearPyramid.proposeMipmaps( sheared ).get( 0 ).getExportResolutions(), p.resolutions ) );

		// and nothing is replaced if it is that proposal already (a dataset whose views are sheared already)
		final int[][] proposedSheared = p.resolutions;
		assertNull( ParametersResaveN5Api.shearedLevels( p, setups, true ) );
		assertSame( proposedSheared, p.resolutions );
	}

	/** runs the dialogs of the resave by a macro, as a plugin thread */
	static ParametersResaveN5Api dialogByMacro( final String options, final URI xml, final URI n5, final Collection< ViewSetup > setups ) throws Exception
	{
		final ParametersResaveN5Api[] result = new ParametersResaveN5Api[ 1 ];
		final Throwable[] error = new Throwable[ 1 ];

		final Thread thread = new Thread( () -> {
			try
			{
				Macro.setOptions( options );
				result[ 0 ] = ParametersResaveN5Api.getParamtersIJ( xml, n5, setups, StorageFormat.N5, false );
			}
			catch ( final Throwable t )
			{
				error[ 0 ] = t;
			}
			finally
			{
				Macro.setOptions( null );
			}
		}, "Run$_resave" );

		thread.start();
		thread.join();

		if ( error[ 0 ] != null )
			throw new RuntimeException( error[ 0 ] );

		return result[ 0 ];
	}

	/**
	 * ImageJ's dialogs, run by macros (skipped without a display): no shear unless the macro says so; the shear in
	 * pixels per plane for all views; stage step and angle per angle (the two sheared Shroff views and the unsheared
	 * one); the downsampling factors; and the key that allows dropping existing content
	 */
	@Test
	public void dialogByMacro() throws Exception
	{
		assumeFalse( GraphicsEnvironment.isHeadless() );

		// the Shroff views with 2000 planes, View_C first (it has the smallest id)
		final long[][] sizes = new long[][] { { 1024, 2048, 2000 }, { 2048, 1024, 2000 }, { 1408, 704, 2000 } };
		final double[][] voxels = new double[][] { { 0.1068947, 0.05344735, 0.5 }, { 0.0618, 0.1236, 1.0 }, { 0.0881, 0.1762, 1.0 } };
		final String[] angles = new String[] { "C", "A", "B" };

		final ArrayList< ViewSetup > setups = new ArrayList<>();
		for ( int s = 0; s < 3; ++s )
			setups.add( new ViewSetup( s, "View_" + angles[ s ], new FinalDimensions( sizes[ s ] ), new FinalVoxelDimensions( "um", voxels[ s ] ), new Tile( 0 ), new Channel( 0 ), new Angle( s, angles[ s ] ), new Illumination( 0 ) ) );

		final URI xml = tempDir.resolve( "dataset.xml" ).toUri();
		final URI n5 = tempDir.resolve( "dataset.n5" ).toUri();

		final boolean perAngle = ParametersResaveN5Api.defaultShearPerAngle;
		final double shearX = ParametersResaveN5Api.defaultShearX, shearY = ParametersResaveN5Api.defaultShearY, spacing = ParametersResaveN5Api.defaultPlaneSpacing;
		final double step = ParametersResaveN5Api.defaultStageStep, angle = ParametersResaveN5Api.defaultScanAngle;
		final int axis = ParametersResaveN5Api.defaultShearAxis;
		final int threads = ParametersResaveN5Api.defaultNumThreads;
		final boolean preload = ParametersResaveN5Api.defaultPreloadComputeBlocks;

		try
		{
			// a macro that says nothing about a shear: none, and the factors that were always proposed
			ParametersResaveN5Api p = dialogByMacro( "number_of_threads=2", xml, n5, setups );
			assertNotNull( p );
			assertNull( p.shear );
			assertNull( p.planeSpacing );
			assertFalse( p.dropExistingContent );
			assertTrue( p.interactive );
			assertEquals( 2, p.numCellCreatorThreads );
			assertTrue( Arrays.deepEquals( bdv.export.ProposeMipmaps.proposeMipmaps( setups.get( 0 ) ).getExportResolutions(), p.resolutions ) );

			// (without a shear z joins before the x factor 32)
			assertTrue( Arrays.stream( p.resolutions ).filter( f -> f[ 2 ] > 1 ).findFirst().get()[ 0 ] < 32 );

			// the shear in pixels per plane, for all views
			p = dialogByMacro( "sheared_stacks=[Shear in pixels per plane ...] shear_x=13.52 shear_y=-0.25 plane_spacing=0.549", xml, n5, setups );
			assertNotNull( p );
			assertEquals( new HashSet<>( Arrays.asList( 0, 1, 2 ) ), p.shear.keySet() );
			for ( int s = 0; s < 3; ++s )
			{
				assertArrayEquals( new double[] { 13.52, -0.25 }, p.shear.get( s ), 0 );
				assertEquals( 0.549, p.planeSpacing.get( s ), 0 );
			}

			// the proposal of the dialog, made before the shear was known, was replaced: no level breaks the rule
			final List< ViewSetup > sheared = ShearResave.shearedSetups( setups, p.shear, p.planeSpacing );
			assertNull( ShearPyramid.check( p.resolutions, sheared ) );
			assertTrue( Arrays.deepEquals( ShearPyramid.proposeMipmaps( sheared ).get( 0 ).getExportResolutions(), p.resolutions ) );
			assertEquals( p.resolutions.length, p.subdivisions.length );
			assertArrayEquals( new int[] { ParametersResaveN5Api.defaultBlockSizeXY, ParametersResaveN5Api.defaultBlockSizeXY, ParametersResaveN5Api.defaultBlockSize }, p.subdivisions[ p.subdivisions.length - 1 ] );
			assertTrue( Arrays.deepEquals( p.resolutions, p.proposedMipmaps.get( 2 ).getExportResolutions() ) );

			// without a plane spacing the z voxel size is kept
			p = dialogByMacro( "sheared_stacks=[Shear in pixels per plane ...] shear_x=2 shear_y=0 plane_spacing=0", xml, n5, setups );
			assertEquals( 3, p.shear.size() );
			assertTrue( p.planeSpacing.isEmpty() );

			// a shear of 0: not sheared
			p = dialogByMacro( "sheared_stacks=[Shear in pixels per plane ...] shear_x=0 shear_y=0 plane_spacing=0", xml, n5, setups );
			assertNotNull( p );
			assertTrue( p.shear.isEmpty() );

			// stage step and angle, per angle: View_A (56.7 degrees), View_B (33.3 degrees), View_C not sheared
			p = dialogByMacro(
					"sheared_stacks=[Stage step and angle ...] enter_shear_per_angle " +
					"stage_step_angle_c=0 scan_angle_angle_c=0 shear_along_angle_c=x " +
					"stage_step_angle_a=1 scan_angle_angle_a=56.7 shear_along_angle_a=x " +
					"stage_step_angle_b=1 scan_angle_angle_b=33.3 shear_along_angle_b=x", xml, n5, setups );

			assertNotNull( p );
			assertEquals( new HashSet<>( Arrays.asList( 1, 2 ) ), p.shear.keySet() );
			assertEquals( 13.52, p.shear.get( 1 )[ 0 ], 0.01 );
			assertEquals( 6.23, p.shear.get( 2 )[ 0 ], 0.01 );
			assertEquals( 0, p.shear.get( 1 )[ 1 ], 0 );
			assertEquals( 0.549, p.planeSpacing.get( 1 ), 0.0005 );
			assertEquals( 0.836, p.planeSpacing.get( 2 ), 0.0005 );
			assertEquals( new HashSet<>( Arrays.asList( 1, 2 ) ), p.planeSpacing.keySet() );

			// one schedule for all three, z joins with View_A's rule
			final List< ViewSetup > shroff = ShearResave.shearedSetups( setups, p.shear, p.planeSpacing );
			assertNull( ShearPyramid.check( p.resolutions, shroff ) );
			final int[] firstZ = Arrays.stream( p.resolutions ).filter( f -> f[ 2 ] > 1 ).findFirst().get();
			assertTrue( firstZ[ 0 ] >= 32, bdv.export.ProposeMipmaps.getArrayString( p.resolutions ) );

			// factors entered by hand that keep the rule are used as they are ...
			p = dialogByMacro( "downsampling_factors=[{ {1,1,1}, {2,2,1}, {32,32,2} }] block_size=[{ {64,64,32}, {64,64,32}, {32,32,32} }] sheared_stacks=[Shear in pixels per plane ...] shear_x=13.52 shear_y=0 plane_spacing=0", xml, n5, setups );
			assertNotNull( p );
			assertTrue( Arrays.deepEquals( new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 32, 32, 2 } }, p.resolutions ) );
			assertTrue( Arrays.deepEquals( new int[][] { { 64, 64, 32 }, { 64, 64, 32 }, { 32, 32, 32 } }, p.subdivisions ) );

			// ... and refused if they break it
			assertNull( dialogByMacro( "downsampling_factors=[{ {1,1,1}, {2,2,2} }] block_size=[{ {64,64,32}, {64,64,32} }] sheared_stacks=[Shear in pixels per plane ...] shear_x=13.52 shear_y=0 plane_spacing=0", xml, n5, setups ) );

			// without a shear the same factors are fine, as always
			p = dialogByMacro( "downsampling_factors=[{ {1,1,1}, {2,2,2} }] block_size=[{ {64,64,32}, {64,64,32} }]", xml, n5, setups );
			assertNotNull( p );
			assertTrue( Arrays.deepEquals( new int[][] { { 1, 1, 1 }, { 2, 2, 2 } }, p.resolutions ) );
			assertNull( p.shear );
		}
		finally
		{
			ParametersResaveN5Api.defaultShearPerAngle = perAngle;
			ParametersResaveN5Api.defaultShearX = shearX;
			ParametersResaveN5Api.defaultShearY = shearY;
			ParametersResaveN5Api.defaultPlaneSpacing = spacing;
			ParametersResaveN5Api.defaultStageStep = step;
			ParametersResaveN5Api.defaultScanAngle = angle;
			ParametersResaveN5Api.defaultShearAxis = axis;
			ParametersResaveN5Api.defaultNumThreads = threads;
			ParametersResaveN5Api.defaultPreloadComputeBlocks = preload;
		}
	}

	/**
	 * The whole dialog path by a macro (skipped without a display): parameters from the dialog and the resave, which
	 * asks before it drops existing content; in a macro that is the key {@code drop_existing_content}
	 */
	@Test
	public void resaveByMacro() throws Exception
	{
		assumeFalse( GraphicsEnvironment.isHeadless() );

		final long[][] sizes = new long[][] { { 48, 40, 10 }, { 48, 40, 10 } };
		final double[][] voxels = new double[][] { { 0.2, 0.2, 0.5 }, { 0.2, 0.2, 0.5 } };

		final SpimData2 input = rawDataset( tempDir.resolve( "in" ), sizes, voxels, new int[] { 0, 0 }, new int[] { 0 }, HASH );
		addInterestPoints( input, new ViewId( 0, 0 ), "beads", 10 );

		final Collection< ViewSetup > setups = new ArrayList<>( input.getSequenceDescription().getViewSetupsOrdered() );

		final double shearX = ParametersResaveN5Api.defaultShearX, shearY = ParametersResaveN5Api.defaultShearY, spacing = ParametersResaveN5Api.defaultPlaneSpacing;
		final boolean preload = ParametersResaveN5Api.defaultPreloadComputeBlocks;

		try
		{
			for ( final boolean drop : new boolean[] { false, true } )
			{
				final URI xml = tempDir.resolve( "out" ).resolve( "macro" + drop + ".xml" ).toUri();
				final URI n5 = tempDir.resolve( "out" ).resolve( "macro" + drop + ".n5" ).toUri();

				final String options = "sheared_stacks=[Shear in pixels per plane ...] shear_x=-2 shear_y=0 plane_spacing=0.4 compute_block_size_factor_x=1 compute_block_size_factor_y=1" + ( drop ? " drop_existing_content" : "" );

				final SpimData2[] result = new SpimData2[ 1 ];
				final Throwable[] error = new Throwable[ 1 ];

				final Thread thread = new Thread( () -> {
					try
					{
						Macro.setOptions( options );

						final ParametersResaveN5Api p = ParametersResaveN5Api.getParamtersIJ( xml, n5, setups, StorageFormat.N5, false );
						assertNotNull( p );
						assertFalse( p.dropExistingContent );

						result[ 0 ] = Resave_N5Api.resaveN5( input, allViews( input ), p, true, null );

						assertEquals( drop, p.dropExistingContent );
					}
					catch ( final Throwable t )
					{
						error[ 0 ] = t;
					}
					finally
					{
						Macro.setOptions( null );
					}
				}, "Run$_resave" );

				thread.start();
				thread.join();

				if ( error[ 0 ] != null )
					throw new RuntimeException( error[ 0 ] );

				if ( !drop )
				{
					// the macro does not agree to dropping the interest points: nothing is written
					assertNull( result[ 0 ] );
					assertFalse( new File( n5 ).exists() );
					continue;
				}

				assertNotNull( result[ 0 ] );

				final int[][] factors = N5ApiTools.mipMapInfoToDownsamplings( ShearPyramid.proposeMipmaps( setups ) );

				for ( int s = 0; s < 2; ++s )
					assertShearedSetup( result[ 0 ], s, new double[] { -2, 0 }, sizes[ s ], new double[] { 0.2, 0.2, 0.4 }, new double[] { 1, 1, 0.5 / 0.2 * ( 0.4 / 0.5 ) }, factors, new int[] { 0 }, HASH );

				assertTrue( result[ 0 ].getViewInterestPoints().getViewInterestPoints().get( new ViewId( 0, 0 ) ) == null );
				assertEquals( 1, input.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, 0 ) ).getHashMap().size() );

				final ActionRecord record = result[ 0 ].getActionHistory().getRecords().get( result[ 0 ].getActionHistory().size() - 1 );
				assertEquals( "0-1=-2.0", record.getParams().get( "shearX" ) );
				assertEquals( "0-1=0.4", record.getParams().get( "planeSpacing" ) );
				assertEquals( "true", record.getParams().get( "dropExistingContent" ) );
			}
		}
		finally
		{
			ParametersResaveN5Api.defaultShearX = shearX;
			ParametersResaveN5Api.defaultShearY = shearY;
			ParametersResaveN5Api.defaultPlaneSpacing = spacing;
			ParametersResaveN5Api.defaultPreloadComputeBlocks = preload;
		}
	}

	/**
	 * A view whose transformations are not just the calibration and translations (or that has none): the calibration is
	 * rebuilt where there is one, the rest is kept, the leftover goes in as a new calibration where there is none
	 */
	@Test
	public void registrations()
	{
		final ShearGeometry g = new ShearGeometry( -2.3, 1.6, new long[] { 80, 72, 16 } );

		final AffineTransform3D calibration = new AffineTransform3D();
		calibration.set( 1.5, 0, 0 );
		calibration.set( 2, 1, 1 );
		calibration.set( 6, 2, 2 );

		final AffineTransform3D translation = new AffineTransform3D();
		translation.translate( 10, 20, 30 );

		final AffineTransform3D rotation = new AffineTransform3D();
		rotation.rotate( 2, 0.4 );

		// calibration, translation: rebuilt, with the new plane spacing (a third of the old z voxel size), nothing to note
		ViewRegistration r = new ViewRegistration( 3, 7 );
		r.preconcatenateTransform( new ViewTransformAffine( "calibration", calibration ) );
		r.preconcatenateTransform( new ViewTransformAffine( "Translation", translation ) );

		boolean[] notes = new boolean[ 2 ];
		ViewRegistration sheared = ShearResave.shearedRegistration( r, g, 1.0 / 3.0, notes );

		assertArrayEquals( new boolean[] { false, false }, notes );
		assertEquals( 3, sheared.getTimePointId() );
		assertEquals( 7, sheared.getViewSetupId() );
		assertEquals( 2, sheared.getTransformList().size() );
		assertEquals( "calibration", sheared.getTransformList().get( 1 ).getName() );
		assertArrayEquals( g.calibration( 1.5, 2, 6 / 3.0 ).getRowPackedCopy(), sheared.getTransformList().get( 1 ).asAffine3D().getRowPackedCopy(), 1e-12 );
		assertArrayEquals( translation.getRowPackedCopy(), sheared.getTransformList().get( 0 ).asAffine3D().getRowPackedCopy(), 0 );

		// the model is the concatenation of the new list
		final AffineTransform3D model = translation.copy();
		model.concatenate( g.calibration( 1.5, 2, 2 ) );
		assertArrayEquals( model.getRowPackedCopy(), sheared.getModel().getRowPackedCopy(), 1e-12 );

		// the given registration is not touched
		assertEquals( 2, r.getTransformList().size() );
		assertArrayEquals( calibration.getRowPackedCopy(), r.getTransformList().get( 1 ).asAffine3D().getRowPackedCopy(), 0 );
		assertNotSame( r.getTransformList().get( 0 ), sheared.getTransformList().get( 0 ) );

		// a rotation on top: kept, but noted (it was made for the unsheared geometry)
		r.preconcatenateTransform( new ViewTransformAffine( "rotation", rotation ) );
		notes = new boolean[ 2 ];
		sheared = ShearResave.shearedRegistration( r, g, 1, notes );

		assertArrayEquals( new boolean[] { false, true }, notes );
		assertEquals( 3, sheared.getTransformList().size() );
		assertArrayEquals( rotation.getRowPackedCopy(), sheared.getTransformList().get( 0 ).asAffine3D().getRowPackedCopy(), 0 );
		assertArrayEquals( g.calibration( 1.5, 2, 6 ).getRowPackedCopy(), sheared.getTransformList().get( 2 ).asAffine3D().getRowPackedCopy(), 0 );

		// no transformations at all: the leftover alone, nothing to note
		notes = new boolean[ 2 ];
		sheared = ShearResave.shearedRegistration( new ViewRegistration( 0, 0 ), g, 1, notes );

		assertArrayEquals( new boolean[] { false, false }, notes );
		assertEquals( 1, sheared.getTransformList().size() );
		assertEquals( "calibration", sheared.getTransformList().get( 0 ).getName() );
		assertArrayEquals( g.calibration( 1, 1, 1 ).getRowPackedCopy(), sheared.getModel().getRowPackedCopy(), 0 );

		// the oldest transformation is no calibration: the leftover is added in front of it, and that is noted
		r = new ViewRegistration( 0, 0 );
		r.preconcatenateTransform( new ViewTransformAffine( "rotation", rotation ) );
		notes = new boolean[ 2 ];
		sheared = ShearResave.shearedRegistration( r, g, 1, notes );

		assertArrayEquals( new boolean[] { true, true }, notes );
		assertEquals( 2, sheared.getTransformList().size() );
		assertEquals( "rotation", sheared.getTransformList().get( 0 ).getName() );
		assertEquals( "calibration", sheared.getTransformList().get( 1 ).getName() );
		assertArrayEquals( g.calibration( 1, 1, 1 ).getRowPackedCopy(), sheared.getTransformList().get( 1 ).asAffine3D().getRowPackedCopy(), 0 );
	}
}
