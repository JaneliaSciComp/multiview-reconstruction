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

import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.janelia.scicomp.n5.zstandard.ZstandardCompression;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import bdv.ViewerImgLoader;
import bdv.img.hdf5.Hdf5ImageLoader;
import bdv.img.n5.N5ImageLoader;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.MultiResolutionImgLoader;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.TimePoints;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.Cursor;
import net.imglib2.FinalDimensions;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.basictypeaccess.array.ShortArray;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.plugin.Split_Views;
import net.preibisch.mvrecon.fiji.plugin.Split_Views.InterestPointAdding;
import net.preibisch.mvrecon.fiji.plugin.Switch_Attributes;
import net.preibisch.mvrecon.fiji.plugin.XMLSaveAs;
import net.preibisch.mvrecon.fiji.plugin.queryXML.GenericLoadParseQueryXML;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.explorer.popup.FlatFieldCorrectionPopup;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.AllenOMEZarrLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.AllenOMEZarrLoader.OMEZARREntry;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.WrappedImgLoaders;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.flatfield.MultiResolutionFlatfieldCorrectionWrappedImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerSetupImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.splitting.SplitViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.n5api.N5ApiTools;
import net.preibisch.mvrecon.process.n5api.N5ApiTools.MultiResolutionLevelInfo;
import net.preibisch.mvrecon.process.n5api.SpimData2Tools;
import net.preibisch.mvrecon.process.splitting.SplittingTools;
import util.URITools;

/**
 * Seeing through the loader of sheared (stage-scanned) views: {@link WrappedImgLoaders}, and the code that branches on
 * the class of the image loader, which has to treat a sheared dataset as the same dataset unsheared. Also what is
 * refused for sheared views: splitting and the flat-field correction of the explorer.
 */
public class TestWrappedImgLoaders
{
	@TempDir
	Path tempDir;

	static SplitViewerImgLoader split( final ViewerImgLoader loader, final SequenceDescription seq )
	{
		return new SplitViewerImgLoader( loader, new HashMap<>(), new HashMap<>(), seq );
	}

	/** the loaders of a chain, one at a time, to the base, below the shear only, and by type */
	@Test
	public void chain() throws Exception
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, new double[][] { { 2, 0 }, null } );
		final SequenceDescription seq = data.getSequenceDescription();

		final ShearViewerImgLoader shear = TestShearLoader.loader( data );
		final N5ImageLoader n5 = ( N5ImageLoader ) shear.getUnderlyingImgLoader();

		assertSame( n5, WrappedImgLoaders.below( shear ) );
		assertNull( WrappedImgLoaders.below( n5 ) );
		assertNull( WrappedImgLoaders.below( null ) );

		assertSame( n5, WrappedImgLoaders.base( shear ) );
		assertSame( n5, WrappedImgLoaders.base( n5 ) );
		assertNull( WrappedImgLoaders.base( null ) );

		assertSame( n5, WrappedImgLoaders.belowShear( shear ) );
		assertSame( n5, WrappedImgLoaders.belowShear( n5 ) );
		assertNull( WrappedImgLoaders.belowShear( null ) );

		assertSame( shear, WrappedImgLoaders.find( shear, ShearViewerImgLoader.class ) );
		assertSame( n5, WrappedImgLoaders.find( shear, N5ImageLoader.class ) );
		assertSame( shear, WrappedImgLoaders.find( shear, ViewerImgLoader.class ) );
		assertNull( WrappedImgLoaders.find( shear, Hdf5ImageLoader.class ) );
		assertNull( WrappedImgLoaders.find( n5, ShearViewerImgLoader.class ) );
		assertNull( WrappedImgLoaders.find( null, N5ImageLoader.class ) );

		// split views of sheared views (not offered, but a chain): only the shear loader at the top is "the same dataset unsheared"
		final SplitViewerImgLoader split = split( shear, seq );

		assertSame( shear, WrappedImgLoaders.below( split ) );
		assertSame( n5, WrappedImgLoaders.base( split ) );
		assertSame( split, WrappedImgLoaders.belowShear( split ) );
		assertSame( shear, WrappedImgLoaders.find( split, ShearViewerImgLoader.class ) );
		assertSame( n5, WrappedImgLoaders.find( split, N5ImageLoader.class ) );

		// sheared views of split views
		final ShearViewerImgLoader shearOfSplit = new ShearViewerImgLoader( split( n5, seq ), seq );

		assertTrue( WrappedImgLoaders.belowShear( shearOfSplit ) instanceof SplitViewerImgLoader );
		assertSame( n5, WrappedImgLoaders.base( shearOfSplit ) );

		// a flat-field correction
		final MultiResolutionFlatfieldCorrectionWrappedImgLoader flat = new MultiResolutionFlatfieldCorrectionWrappedImgLoader( ( MultiResolutionImgLoader ) n5, false );

		assertSame( n5, WrappedImgLoaders.below( flat ) );
		assertSame( n5, WrappedImgLoaders.base( flat ) );
		assertSame( flat, WrappedImgLoaders.belowShear( flat ) );

		// what the resave reads from
		assertSame( n5, N5ApiTools.rawImgLoader( shear ) );
		assertSame( n5, N5ApiTools.rawImgLoader( n5 ) );
	}

	/**
	 * Code that branches on the class of the image loader does for a sheared dataset what it does for the dataset
	 * below the loader of the sheared views: the container of the fetcher threads and the prefetch, "save XML as", the
	 * default format of the intensity coefficients, the explorer's defaults for split datasets
	 */
	@Test
	public void asTheSameDatasetUnsheared() throws Exception
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, new double[][] { { 2, 0 }, null } );
		final SequenceDescription seq = data.getSequenceDescription();

		final ShearViewerImgLoader shear = TestShearLoader.loader( data );
		final N5ImageLoader n5 = ( N5ImageLoader ) shear.getUnderlyingImgLoader();
		final URI container = n5.getN5URI();

		assertNotNull( container );

		// the container whose loader the fetcher threads and the prefetch reach
		assertEquals( container, GenericLoadParseQueryXML.containerURI( n5 ) );
		assertEquals( container, GenericLoadParseQueryXML.containerURI( shear ) );
		assertEquals( container, GenericLoadParseQueryXML.containerURI( split( n5, seq ) ) );
		assertEquals( container, GenericLoadParseQueryXML.containerURI( split( split( n5, seq ), seq ) ) );
		assertEquals( container, GenericLoadParseQueryXML.containerURI( split( shear, seq ) ) );
		assertEquals( container, GenericLoadParseQueryXML.containerURI( new ShearViewerImgLoader( split( n5, seq ), seq ) ) );

		// as before: not through a loader that passes neither on
		assertNull( GenericLoadParseQueryXML.containerURI( new MultiResolutionFlatfieldCorrectionWrappedImgLoader( ( MultiResolutionImgLoader ) n5, false ) ) );
		assertNull( GenericLoadParseQueryXML.containerURI( null ) );

		// fetcher threads and prefetch reach the loader of the raw stacks
		assertTrue( URITools.setNumFetcherThreads( shear, 2 ) );
		assertTrue( URITools.prefetch( n5, 2 ) );
		assertTrue( URITools.prefetch( shear, 2 ) );
		assertTrue( URITools.prefetch( split( shear, seq ), 2 ) );
		assertNotNull( shear.prefetch( 1 ) );
		assertNotNull( split( shear, seq ).prefetch( 1 ) );

		// "save XML as": N5 / HDF5 datasets, sheared or not; split datasets as before not
		assertTrue( XMLSaveAs.canSaveElsewhere( n5 ) );
		assertTrue( XMLSaveAs.canSaveElsewhere( shear ) );
		assertFalse( XMLSaveAs.canSaveElsewhere( split( n5, seq ) ) );
		assertFalse( XMLSaveAs.canSaveElsewhere( split( shear, seq ) ) );
		assertFalse( XMLSaveAs.canSaveElsewhere( null ) );

		// the format of the intensity coefficients is the dataset's own
		assertEquals( StorageFormat.N5, IntensityAdjustments.defaultFormat( n5 ) );
		assertEquals( StorageFormat.N5, IntensityAdjustments.defaultFormat( shear ) );
		assertEquals( IntensityAdjustments.defaultFormat( split( n5, seq ) ), IntensityAdjustments.defaultFormat( split( shear, seq ) ) );

		final SpimData2 zarr = omeZarrDataset( tempDir.resolve( "zarr" ), new double[][] { { 3.4, 0 }, { 3.4, 0 } } );
		final ShearViewerImgLoader shearedZarr = TestShearLoader.loader( zarr );

		assertEquals( StorageFormat.ZARR, IntensityAdjustments.defaultFormat( shearedZarr ) );
		assertEquals( StorageFormat.ZARR, IntensityAdjustments.defaultFormat( shearedZarr.getUnderlyingImgLoader() ) );
		assertEquals( ( ( AllenOMEZarrLoader ) shearedZarr.getUnderlyingImgLoader() ).getN5URI(), GenericLoadParseQueryXML.containerURI( shearedZarr ) );
		assertTrue( XMLSaveAs.canSaveElsewhere( shearedZarr ) );
	}

	/**
	 * A dataset of two angles (view setups 0, 1) and two timepoints on OME-Zarr, as the resave writes it, with the pixel
	 * values of {@link TestShearLoader}; its view setups are sheared as given (null = not).
	 */
	static SpimData2 omeZarrDataset( final Path dir, final double[][] shears ) throws Exception
	{
		Files.createDirectories( dir );

		final int[][] downsamplings = new int[][] { { 1, 1, 1 }, { 2, 2, 1 } };
		final File zarr = dir.resolve( "dataset.ome.zarr" ).toFile();
		final N5Writer writer = URITools.instantiateN5Writer( StorageFormat.ZARR, zarr.toURI() );
		final Map< ViewId, OMEZARREntry > paths = new HashMap<>();

		for ( int setup = 0; setup < shears.length; ++setup )
			for ( final int tp : TestShearLoader.TIMEPOINTS )
			{
				final ViewId viewId = new ViewId( tp, setup );
				final MultiResolutionLevelInfo[] mrInfo = N5ApiTools.setupBdvDatasetsOMEZARR_ResaveRaw(
						writer, viewId, DataType.UINT16, TestShearLoader.RAW, TestShearLoader.VOXEL, "micrometer", new ZstandardCompression(), new int[] { 16, 16, 8 }, downsamplings, false, null );

				for ( int level = 0; level < mrInfo.length; ++level )
				{
					final ArrayImg< UnsignedShortType, ShortArray > img = ArrayImgs.unsignedShorts( Arrays.copyOf( mrInfo[ level ].dimensions, 3 ) );
					final Cursor< UnsignedShortType > c = img.localizingCursor();

					while ( c.hasNext() )
					{
						c.fwd();
						c.get().set( TestShearLoader.value( tp, setup, level, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ) );
					}

					N5Utils.saveBlock( Views.addDimension( Views.addDimension( img, 0, 0 ), 0, 0 ), writer, mrInfo[ level ].dataset, new long[ 5 ] );
				}

				paths.put( viewId, new OMEZARREntry( mrInfo[ 0 ].dataset.substring( 0, mrInfo[ 0 ].dataset.lastIndexOf( "/" ) ), new int[] { 0, 0 } ) );
			}

		writer.close();

		final VoxelDimensions voxelSize = new FinalVoxelDimensions( "micrometer", TestShearLoader.VOXEL );
		final ArrayList< ViewSetup > setups = new ArrayList<>();

		for ( int s = 0; s < shears.length; ++s )
		{
			final ViewSetup setup = new ViewSetup( s, "setup " + s, new FinalDimensions( TestShearLoader.RAW ), voxelSize, new Tile( 0 ), new Channel( 0 ), new Angle( s ), new Illumination( 0 ) );

			if ( shears[ s ] != null )
				setup.setSize( new FinalDimensions( Shear.assign( setups, setup, shears[ s ][ 0 ], shears[ s ][ 1 ], TestShearLoader.RAW ).geometry().level0().canvasSize() ) );

			setups.add( setup );
		}

		final SequenceDescription seq = new SequenceDescription( new TimePoints( Arrays.asList( new TimePoint( 0 ), new TimePoint( 1 ) ) ), setups );
		final AllenOMEZarrLoader zarrLoader = new AllenOMEZarrLoader( zarr.toURI(), StorageFormat.ZARR, seq, paths );

		seq.setImgLoader( Shear.anySheared( setups ) ? new ShearViewerImgLoader( zarrLoader, seq ) : zarrLoader );

		final ArrayList< ViewRegistration > registrations = new ArrayList<>();
		for ( final ViewSetup setup : setups )
			for ( final int tp : TestShearLoader.TIMEPOINTS )
				registrations.add( new ViewRegistration( tp, setup.getId() ) );

		return new SpimData2( dir.toUri(), seq, new ViewRegistrations( registrations ), new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
	}

	/**
	 * Switching an attribute with the timepoints works for OME-Zarr datasets only, and so it does for a sheared OME-Zarr
	 * dataset: the new dataset is sheared, its views show the images of the views they were made of; it is refused if
	 * the view setups that become the timepoints of one view setup have different shears. Switching two attributes
	 * keeps the loader of the raw stacks, the loader of sheared views reads the new view setups.
	 */
	@Test
	public void switchAttributes() throws Exception
	{
		final double[] shear = new double[] { 3.4, 0 };
		final SpimData2 data = omeZarrDataset( tempDir.resolve( "a" ), new double[][] { shear, shear } );

		// angle <-> timepoint
		final SpimData2 switched = Switch_Attributes.switchAttributes( data, 0, 4 );

		assertNotNull( switched );
		assertTrue( switched.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );

		final ShearViewerImgLoader loader = TestShearLoader.loader( switched );

		assertTrue( loader.getUnderlyingImgLoader() instanceof AllenOMEZarrLoader );
		assertNotSame( TestShearLoader.loader( data ).getUnderlyingImgLoader(), loader.getUnderlyingImgLoader() );
		assertSame( switched.getSequenceDescription(), loader.getSequenceDescription() );
		assertEquals( 2, switched.getSequenceDescription().getViewSetups().size() );

		final ShearGeometry g = new ShearGeometry( shear[ 0 ], shear[ 1 ], TestShearLoader.RAW );

		for ( int k = 0; k < 2; ++k )
		{
			// view setup k of the new dataset is the old timepoint k (its angle is named after it)
			final ViewSetup setup = switched.getSequenceDescription().getViewSetups().get( k );

			assertEquals( k, setup.getAngle().getId() );
			assertEquals( g, ShearGeometry.of( setup ) );
			assertArrayEquals( g.level0().canvasSize(), setup.getSize().dimensionsAsLongArray() );

			@SuppressWarnings( "unchecked" )
			final ShearViewerSetupImgLoader< UnsignedShortType, ? > sil = ( ShearViewerSetupImgLoader< UnsignedShortType, ? > ) loader.getSetupImgLoader( k );

			assertTrue( sil.isSheared() );

			// its timepoint a is the old angle a, i.e. the old view (timepoint k, view setup a)
			for ( int a = 0; a < 2; ++a )
				for ( int l = 0; l < sil.numMipmapLevels(); ++l )
					TestShearLoader.assertCanvas( sil.getImage( a, l ), sil.getLevelGeometry( l ), k, a, sil.getUnderlyingLevel( l ) );
		}

		// the same paths as for the same dataset without a shear
		final SpimData2 plain = omeZarrDataset( tempDir.resolve( "b" ), new double[][] { null, null } );
		final SpimData2 switchedPlain = Switch_Attributes.switchAttributes( plain, 0, 4 );

		assertTrue( switchedPlain.getSequenceDescription().getImgLoader() instanceof AllenOMEZarrLoader );

		final Map< ViewId, OMEZARREntry > paths = ( ( AllenOMEZarrLoader ) loader.getUnderlyingImgLoader() ).getViewIdToPath();
		final Map< ViewId, OMEZARREntry > plainPaths = ( ( AllenOMEZarrLoader ) switchedPlain.getSequenceDescription().getImgLoader() ).getViewIdToPath();

		assertEquals( plainPaths.keySet(), paths.keySet() );

		for ( final ViewId view : paths.keySet() )
			assertEquals( plainPaths.get( view ).getPath(), paths.get( view ).getPath() );

		// different shears in the view setups that would become the timepoints of one view setup: refused, as different sizes are
		final SpimData2 different = omeZarrDataset( tempDir.resolve( "c" ), new double[][] { { 3.4, 0 }, { 3.4, 0.1 } } );

		assertNull( Switch_Attributes.switchAttributes( different, 0, 4 ) );

		// a dataset that is not on OME-Zarr: refused, sheared or not
		final SpimData2 n5 = TestShearLoader.dataset( tempDir, new double[][] { { 2, 0 }, { 2, 0 } } );

		assertNull( Switch_Attributes.switchAttributes( n5, 1, 4 ) );

		// two attributes: the loader of sheared views reads the shears of the new view setups
		final SpimData2 tiles = Switch_Attributes.switchAttributes( n5, 1, 3 );

		assertNotNull( tiles );
		assertSame( tiles.getSequenceDescription(), TestShearLoader.loader( tiles ).getSequenceDescription() );
		assertSame( TestShearLoader.loader( n5 ).getUnderlyingImgLoader(), TestShearLoader.loader( tiles ).getUnderlyingImgLoader() );
		TestShearLoader.assertSetup( tiles, 1, new double[] { 2, 0 } );
	}

	/**
	 * A view that is added to the XML of an existing dataset (as the fusion does when it saves into a dataset): the
	 * sheared views of that dataset are still served by the loader of sheared views afterwards. For OME-Zarr the loader
	 * of the existing dataset was cast to the OME-Zarr loader.
	 */
	@Test
	public void viewAddedToAShearedDataset() throws Exception
	{
		final VoxelDimensions voxelSize = new FinalVoxelDimensions( "um", TestShearLoader.VOXEL );
		final SpimData2Tools.InstantiateViewSetup instantiate = ( viewId, tpExists, d, existing ) ->
				new ViewSetup( viewId.getViewSetupId(), "fused", d, voxelSize, new Tile( 50 ), new Channel( 50 ), new Angle( 50 ), new Illumination( 50 ) );

		// N5
		final SpimData2 n5 = TestShearLoader.dataset( tempDir, new double[][] { { 2, 0 }, null } );
		final URI n5URI = ( ( N5ImageLoader ) TestShearLoader.loader( n5 ).getUnderlyingImgLoader() ).getN5URI();
		final URI xml = tempDir.resolve( "dataset.xml" ).toUri();

		assertTrue( new XmlIoSpimData2().save( n5, xml ) );
		assertNotNull( SpimData2Tools.writeSpimData( new ViewId( 0, 7 ), StorageFormat.N5, new long[] { 10, 11, 12 }, n5URI, xml, null, instantiate ) );

		SpimData2 loaded = new XmlIoSpimData2().load( xml );

		assertTrue( loaded.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );
		assertTrue( TestShearLoader.loader( loaded ).getUnderlyingImgLoader() instanceof N5ImageLoader );
		assertEquals( 3, loaded.getSequenceDescription().getViewSetups().size() );
		assertTrue( Shear.isSheared( loaded.getSequenceDescription().getViewSetups().get( 0 ) ) );
		assertFalse( Shear.isSheared( loaded.getSequenceDescription().getViewSetups().get( 7 ) ) );
		assertArrayEquals( new long[] { 10, 11, 12 }, loaded.getSequenceDescription().getViewSetups().get( 7 ).getSize().dimensionsAsLongArray() );
		TestShearLoader.assertSetup( loaded, 0, new double[] { 2, 0 } );

		// OME-Zarr
		final SpimData2 zarr = omeZarrDataset( tempDir.resolve( "zarr" ), new double[][] { { 3.4, 0 }, null } );
		final AllenOMEZarrLoader zarrLoader = ( AllenOMEZarrLoader ) TestShearLoader.loader( zarr ).getUnderlyingImgLoader();
		final URI zarrXml = tempDir.resolve( "zarr" ).resolve( "dataset.xml" ).toUri();

		assertTrue( new XmlIoSpimData2().save( zarr, zarrXml ) );
		assertNotNull( SpimData2Tools.writeSpimData( new ViewId( 0, 7 ), StorageFormat.ZARR, new long[] { 10, 11, 12 }, zarrLoader.getN5URI(), zarrXml, new OMEZARREntry( "fused.zarr", new int[] { 0, 0 } ), instantiate ) );

		loaded = new XmlIoSpimData2().load( zarrXml );

		assertTrue( loaded.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );

		final AllenOMEZarrLoader loadedZarr = ( AllenOMEZarrLoader ) TestShearLoader.loader( loaded ).getUnderlyingImgLoader();

		assertEquals( "fused.zarr", loadedZarr.getViewIdToPath().get( new ViewId( 0, 7 ) ).getPath() );
		assertEquals( zarrLoader.getViewIdToPath().get( new ViewId( 1, 0 ) ).getPath(), loadedZarr.getViewIdToPath().get( new ViewId( 1, 0 ) ).getPath() );
		assertTrue( Shear.isSheared( loaded.getSequenceDescription().getViewSetups().get( 0 ) ) );

		@SuppressWarnings( "unchecked" )
		final ShearViewerSetupImgLoader< UnsignedShortType, ? > sil = ( ShearViewerSetupImgLoader< UnsignedShortType, ? > ) TestShearLoader.loader( loaded ).getSetupImgLoader( 0 );

		TestShearLoader.assertCanvas( sil.getImage( 1, 0 ), sil.getLevelGeometry( 0 ), 1, 0, 0 );
	}

	/**
	 * Sheared views cannot be split: the tools and the plugin stop with a message before anything is changed
	 */
	@Test
	public void splittingRefusesShearedViews() throws Exception
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, new double[][] { null, { 2, 0 }, null } );
		final Object loader = data.getSequenceDescription().getImgLoader();

		final String refusal = SplittingTools.refuseSheared( data );

		assertNotNull( refusal );
		assertTrue( refusal.contains( "view setup 1" ), refusal );
		assertTrue( refusal.contains( "1 of 3" ), refusal );

		// nothing is needed to be refused, and nothing is changed
		final IllegalArgumentException e = assertThrows( IllegalArgumentException.class, () -> SplittingTools.splitImages( data, null, false, InterestPointAdding.NONE, 100, 20, 500, 0.5, 20 ) );

		assertEquals( refusal, e.getMessage() );
		assertSame( loader, data.getSequenceDescription().getImgLoader() );
		assertEquals( 3, data.getSequenceDescription().getViewSetups().size() );

		assertThrows( IllegalArgumentException.class, () -> SplittingTools.processSetupStatic( data.getSequenceDescription().getViewSetups().get( 1 ), null, 0, 1, null, null, data, false, InterestPointAdding.NONE, "x", 0, 0, 0, 0, 0, 0, "", null ) );

		// the plugin: no dialog, no result
		assertTrue( Split_Views.refuseSheared( data ) );
		assertFalse( Split_Views.split( data, tempDir.resolve( "split.xml" ).toUri() ) );
		assertFalse( Split_Views.split( data, tempDir.resolve( "split.xml" ).toUri(), null, false, InterestPointAdding.NONE, 100, 20, 500, 0.5, 20, false ) );
		assertFalse( Files.exists( tempDir.resolve( "split.xml" ) ) );
		assertSame( loader, data.getSequenceDescription().getImgLoader() );

		// a dataset without sheared views is not refused, whatever its loader
		Files.createDirectories( tempDir.resolve( "plain" ) );
		final SpimData2 plain = TestShearLoader.dataset( tempDir.resolve( "plain" ), new double[][] { null, null } );

		assertNull( SplittingTools.refuseSheared( plain ) );
		assertFalse( Split_Views.refuseSheared( plain ) );
	}

	/**
	 * The flat-field correction of the explorer wraps the image loader of the dataset: refused for a dataset with
	 * sheared views
	 */
	@Test
	public void flatFieldRefusesShearedViews() throws Exception
	{
		final SpimData2 data = TestShearLoader.dataset( tempDir, new double[][] { null, { 2, 0 }, { -3.4, 1 } } );
		final String refusal = FlatFieldCorrectionPopup.refuseSheared( data );

		assertNotNull( refusal );
		assertTrue( refusal.contains( "2 sheared view setup(s)" ), refusal );
		assertTrue( refusal.contains( "BEFORE" ), refusal );

		Files.createDirectories( tempDir.resolve( "plain" ) );
		assertNull( FlatFieldCorrectionPopup.refuseSheared( TestShearLoader.dataset( tempDir.resolve( "plain" ), new double[][] { null, null } ) ) );
	}
}
