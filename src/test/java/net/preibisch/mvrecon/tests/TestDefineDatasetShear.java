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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ij.IJ;
import ij.ImagePlus;
import ij.ImageStack;
import ij.Macro;
import ij.process.ShortProcessor;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.type.numeric.RealType;
import net.preibisch.mvrecon.fiji.datasetmanager.FileListDatasetDefinition;
import net.preibisch.mvrecon.fiji.plugin.Specify_Shear;
import net.preibisch.mvrecon.fiji.plugin.resave.ParametersResaveN5Api;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.WrappedImgLoaders;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.shear.ViewCalibration;

/**
 * The dataset definition ("Automatic Loader") with its choices for the calibration and for stage-scanned stacks,
 * run by macros on three small TIFF stacks (skipped without a display): the calibration of the files, the same for
 * all views (also by the macro key that existed before the choice), per calibration of the files; no shear, the same
 * shear for all views, a shear per angle; with the raw files loaded directly and re-saved in the same go.
 */
public class TestDefineDatasetShear
{
	@TempDir
	Path tempDir;

	static final int[][] SIZES = new int[][] { { 48, 40, 12 }, { 40, 32, 10 }, { 36, 44, 9 } };

	/** the value of a raw pixel, never 0 */
	static int value( final int view, final long x, final long y, final long z )
	{
		return 1 + ( int ) ( ( x * 7 + y * 131 + z * 1009 + view * 10007 ) % 60000 );
	}

	/** three 16-bit stacks View_0.tif, View_1.tif, View_2.tif with different sizes and pixel sizes */
	static void writeStacks( final Path dir ) throws Exception
	{
		Files.createDirectories( dir );

		for ( int v = 0; v < SIZES.length; ++v )
		{
			final int w = SIZES[ v ][ 0 ], h = SIZES[ v ][ 1 ], d = SIZES[ v ][ 2 ];
			final ImageStack stack = new ImageStack( w, h );

			for ( int z = 0; z < d; ++z )
			{
				final short[] pixels = new short[ w * h ];

				for ( int y = 0; y < h; ++y )
					for ( int x = 0; x < w; ++x )
						pixels[ y * w + x ] = ( short ) value( v, x, y, z );

				stack.addSlice( new ShortProcessor( w, h, pixels, null ) );
			}

			final ImagePlus imp = new ImagePlus( "View_" + v, stack );
			imp.getCalibration().pixelWidth = imp.getCalibration().pixelHeight = 0.2 + 0.1 * v;
			imp.getCalibration().pixelDepth = 1.0;
			imp.getCalibration().setUnit( "um" );

			IJ.saveAsTiff( imp, dir.resolve( "View_" + v + ".tif" ).toString() );
		}
	}

	/** runs the dialogs of the dataset definition by a macro, as a plugin thread */
	static SpimData2 define( final String options ) throws Exception
	{
		final SpimData2[] result = new SpimData2[ 1 ];
		final Throwable[] error = new Throwable[ 1 ];

		final Thread thread = new Thread( () -> {
			try
			{
				Macro.setOptions( options );
				result[ 0 ] = new FileListDatasetDefinition().createDataset( "dataset.xml" );
			}
			catch ( final Throwable t )
			{
				error[ 0 ] = t;
			}
			finally
			{
				Macro.setOptions( null );
			}
		}, "Run$_define" );

		thread.start();
		thread.join();

		if ( error[ 0 ] != null )
			throw new RuntimeException( error[ 0 ] );

		return result[ 0 ];
	}

	static String base( final Path raw, final Path out, final String storage )
	{
		return "file=[Choose via wildcard expression] path=" + raw.resolve( "View_*.tif" ) + " exclude=0 pattern_0=Angles"
				+ " move_tiles_to_grid_(per_angle)?=[Do not move Tiles to Grid (use Metadata if available)]"
				+ " how_to_store_input_images=[" + storage + "] load_raw_data_virtually"
				+ " metadata_save_path=" + out + " image_data_save_path=" + out;
	}

	static final String RAW = "Load raw data directly (no resaving)";

	static double[] voxel( final SpimData2 data, final int setup )
	{
		return data.getSequenceDescription().getViewSetups().get( setup ).getVoxelSize().dimensionsAsDoubleArray();
	}

	/** the calibration (the oldest transformation) of every view is what its voxel size says */
	static void assertCalibrations( final SpimData2 data )
	{
		double min = Double.MAX_VALUE;

		for ( final ViewSetup setup : data.getSequenceDescription().getViewSetupsOrdered() )
			for ( int d = 0; d < 3; ++d )
				min = Math.min( min, setup.getVoxelSize().dimension( d ) );

		for ( final ViewRegistration r : data.getViewRegistrations().getViewRegistrationsOrdered() )
		{
			final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( r.getViewSetupId() );
			final double[] expected = ViewCalibration.matrix( setup, setup.getVoxelSize(), min ).getRowPackedCopy();

			assertArrayEquals( expected, r.getTransformList().get( r.getTransformList().size() - 1 ).asAffine3D().getRowPackedCopy(), 1e-9, "view setup " + setup.getId() );
		}
	}

	/** every raw pixel of a view is served at its place (shifted by whole pixels per plane if the view is sheared), the rest is 0 */
	@SuppressWarnings( { "unchecked", "rawtypes" } )
	static void assertPixels( final SpimData2 data, final int view, final double[] shear )
	{
		final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( view );
		final int w = SIZES[ view ][ 0 ], h = SIZES[ view ][ 1 ], d = SIZES[ view ][ 2 ];

		final RandomAccessibleInterval< ? > img = ( ( ImgLoader ) data.getSequenceDescription().getImgLoader() ).getSetupImgLoader( view ).getImage( 0 );
		final RandomAccess< RealType > access = ( RandomAccess ) img.randomAccess();

		final ShearGeometry.Level level;

		if ( shear == null )
		{
			assertNull( Shear.of( setup ) );
			assertArrayEquals( new long[] { w, h, d }, setup.getSize().dimensionsAsLongArray() );
			level = null;
		}
		else
		{
			final Shear s = Shear.of( setup );
			assertNotNull( s, "view setup " + view );
			assertEquals( shear[ 0 ], s.getShearX(), 1e-9 );
			assertEquals( shear[ 1 ], s.getShearY(), 1e-9 );
			assertArrayEquals( new long[] { w, h, d }, s.getRawSize() );

			level = s.geometry().level0();
			assertArrayEquals( level.canvasSize(), setup.getSize().dimensionsAsLongArray() );
		}

		assertArrayEquals( setup.getSize().dimensionsAsLongArray(), img.dimensionsAsLongArray() );

		long sum = 0, expectedSum = 0;

		for ( int z = 0; z < d; ++z )
			for ( int y = 0; y < h; ++y )
				for ( int x = 0; x < w; ++x )
				{
					access.setPosition( new long[] { x + ( level == null ? 0 : level.planeOffset( 0, z ) ), y + ( level == null ? 0 : level.planeOffset( 1, z ) ), z } );
					assertEquals( value( view, x, y, z ), ( int ) access.get().getRealDouble(), "view " + view + " at " + x + ", " + y + ", " + z );
					expectedSum += value( view, x, y, z );
				}

		// nothing but the raw pixels: the padding is 0
		for ( final Object t : net.imglib2.view.Views.iterable( ( RandomAccessibleInterval ) img ) )
			sum += ( long ) ( ( RealType ) t ).getRealDouble();

		assertEquals( expectedSum, sum );
	}

	@Test
	public void calibration() throws Exception
	{
		assumeFalse( GraphicsEnvironment.isHeadless() );

		final Path raw = tempDir.resolve( "raw" ), out = tempDir.resolve( "out" );
		writeStacks( raw );
		Files.createDirectories( out );

		// as the files say
		SpimData2 data = define( base( raw, out, RAW ) );
		assertNotNull( data );
		assertEquals( 3, data.getSequenceDescription().getViewSetupsOrdered().size() );

		final double[][] read = new double[][] { voxel( data, 0 ), voxel( data, 1 ), voxel( data, 2 ) };
		assertFalse( java.util.Arrays.equals( read[ 0 ], read[ 1 ] ) );
		assertCalibrations( data );

		for ( int v = 0; v < 3; ++v )
			assertPixels( data, v, null );

		// the same calibration for all views, by the choice and by the key of older macros
		for ( final String key : new String[] { "dataset_calibration=[" + FileListDatasetDefinition.calibrationChoices[ 1 ] + "]", "modify_voxel_size?" } )
		{
			data = define( base( raw, out, RAW ) + " " + key + " voxel_size_x=0.25 voxel_size_y=0.5 voxel_size_z=2 voxel_size_unit=um" );
			assertNotNull( data, key );

			for ( int v = 0; v < 3; ++v )
				assertArrayEquals( new double[] { 0.25, 0.5, 2 }, voxel( data, v ), 0, key );

			assertCalibrations( data );
		}

		// the choice wins over the old key, and without either the values of the fields are not used
		data = define( base( raw, out, RAW ) + " dataset_calibration=[" + FileListDatasetDefinition.calibrationChoices[ 0 ] + "] modify_voxel_size? voxel_size_x=0.25 voxel_size_y=0.5 voxel_size_z=2" );
		assertArrayEquals( read[ 1 ], voxel( data, 1 ), 0 );
		data = define( base( raw, out, RAW ) + " voxel_size_x=0.25 voxel_size_y=0.5 voxel_size_z=2" );
		assertArrayEquals( read[ 1 ], voxel( data, 1 ), 0 );

		// per calibration of the files: three files with three calibrations, in the order of the files
		assertEquals( 3, new java.util.HashSet<>( java.util.Arrays.asList( java.util.Arrays.toString( read[ 0 ] ), java.util.Arrays.toString( read[ 1 ] ), java.util.Arrays.toString( read[ 2 ] ) ) ).size() );

		data = define( base( raw, out, RAW ) + " dataset_calibration=[" + FileListDatasetDefinition.calibrationChoices[ 2 ] + "]"
				+ " voxel_size_x_1=0.0618 voxel_size_y_1=0.1236 voxel_size_z_1=1"
				+ " voxel_size_x_2=0.0881 voxel_size_y_2=0.1762 voxel_size_z_2=1"
				+ " voxel_size_x_3=0.1068947 voxel_size_y_3=0.05344735 voxel_size_z_3=0.5 voxel_size_unit=um" );
		assertNotNull( data );
		assertArrayEquals( new double[] { 0.0618, 0.1236, 1 }, voxel( data, 0 ), 0 );
		assertArrayEquals( new double[] { 0.0881, 0.1762, 1 }, voxel( data, 1 ), 0 );
		assertArrayEquals( new double[] { 0.1068947, 0.05344735, 0.5 }, voxel( data, 2 ), 0 );
		assertEquals( "um", data.getSequenceDescription().getViewSetups().get( 2 ).getVoxelSize().unit() );
		assertCalibrations( data );

		// (a row that is not named keeps the calibration of its files)
		data = define( base( raw, out, RAW ) + " dataset_calibration=[" + FileListDatasetDefinition.calibrationChoices[ 2 ] + "] voxel_size_x_2=0.0881 voxel_size_y_2=0.1762 voxel_size_z_2=1" );
		assertArrayEquals( read[ 0 ], voxel( data, 0 ), 0 );
		assertArrayEquals( new double[] { 0.0881, 0.1762, 1 }, voxel( data, 1 ), 0 );

		// nothing was written next to the images
		assertEquals( 3, Files.list( raw ).count() );
	}

	@Test
	public void shearing() throws Exception
	{
		assumeFalse( GraphicsEnvironment.isHeadless() );

		final Path raw = tempDir.resolve( "raw" ), out = tempDir.resolve( "out" );
		writeStacks( raw );
		Files.createDirectories( out );

		final int mode = Specify_Shear.defaultMode, axis = Specify_Shear.defaultAxis;
		final double x = Specify_Shear.defaultShearX, y = Specify_Shear.defaultShearY, spacing = Specify_Shear.defaultPlaneSpacing;
		final double step = Specify_Shear.defaultStageStep, angle = Specify_Shear.defaultScanAngle;
		final int threads = ParametersResaveN5Api.defaultNumThreads;

		final String pixels = " define_shear_as=[" + Specify_Shear.modes[ 0 ] + "]";

		try
		{
			// not sheared unless the macro says so (also if it names values of a shear)
			SpimData2 data = define( base( raw, out, RAW ) + " shear_x=3.4 shear_y=0" );
			assertNotNull( data );
			assertFalse( data.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );

			// the same shear for all views, on the raw files as they are
			data = define( base( raw, out, RAW ) + " dataset_shearing=[" + FileListDatasetDefinition.shearingChoices[ 1 ] + "]" + pixels + " shear_x=3.4 shear_y=-1.2 plane_spacing=0.4" );
			assertNotNull( data );
			assertTrue( data.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );
			assertFalse( WrappedImgLoaders.belowShear( data.getSequenceDescription().getImgLoader() ) instanceof ShearViewerImgLoader );

			for ( int v = 0; v < 3; ++v )
			{
				assertPixels( data, v, new double[] { 3.4, -1.2 } );
				assertEquals( 0.4, voxel( data, v )[ 2 ], 0 );
			}
			assertCalibrations( data );

			// it survives the XML
			assertTrue( new XmlIoSpimData2().save( data, out.resolve( "sheared.xml" ).toUri() ) );
			final SpimData2 loaded = new XmlIoSpimData2().load( out.resolve( "sheared.xml" ).toUri() );
			for ( int v = 0; v < 3; ++v )
				assertPixels( loaded, v, new double[] { 3.4, -1.2 } );

			// a shear per view: per angle, one of them not sheared; with the calibration per view in the same definition
			final String perAngle = " dataset_shearing=[" + FileListDatasetDefinition.shearingChoices[ 2 ] + "]" + pixels
					+ " shear_x_angle_0=3.4 shear_y_angle_0=0 plane_spacing_angle_0=0.4"
					+ " shear_x_angle_1=-2.3 shear_y_angle_1=1.6 plane_spacing_angle_1=0"
					+ " shear_x_angle_2=0 shear_y_angle_2=0 plane_spacing_angle_2=0";

			data = define( base( raw, out, RAW ) + perAngle + " dataset_calibration=[" + FileListDatasetDefinition.calibrationChoices[ 2 ] + "]"
					+ " voxel_size_x_1=0.1 voxel_size_y_1=0.2 voxel_size_z_1=0.5 voxel_size_x_2=0.2 voxel_size_y_2=0.2 voxel_size_z_2=0.6 voxel_size_x_3=0.2 voxel_size_y_3=0.2 voxel_size_z_3=0.6 voxel_size_unit=um" );
			assertNotNull( data );
			assertPixels( data, 0, new double[] { 3.4, 0 } );
			assertPixels( data, 1, new double[] { -2.3, 1.6 } );
			assertPixels( data, 2, null );
			assertArrayEquals( new double[] { 0.1, 0.2, 0.4 }, voxel( data, 0 ), 0 );
			assertArrayEquals( new double[] { 0.2, 0.2, 0.6 }, voxel( data, 1 ), 0 );
			assertCalibrations( data );

			// stage step and angle: the shear follows from the pixel size of every view
			data = define( base( raw, out, RAW ) + " dataset_shearing=[" + FileListDatasetDefinition.shearingChoices[ 1 ] + "] define_shear_as=[" + Specify_Shear.modes[ 1 ] + "] stage_step=1 scan_angle=30 shear_along=x"
					+ " dataset_calibration=[" + FileListDatasetDefinition.calibrationChoices[ 1 ] + "] voxel_size_x=0.25 voxel_size_y=0.25 voxel_size_z=1 voxel_size_unit=um" );
			assertNotNull( data );
			for ( int v = 0; v < 3; ++v )
			{
				assertPixels( data, v, new double[] { 0.5 / 0.25, 0 } );
				assertEquals( Math.cos( Math.toRadians( 30 ) ), voxel( data, v )[ 2 ], 1e-12 );
			}

			// a shear and a resave in the same definition: the raw stacks in the container, the dataset sheared
			final Path n5Out = tempDir.resolve( "n5" );
			Files.createDirectories( n5Out );

			data = define( base( raw, n5Out, "Re-save as multiresolution N5" ) + perAngle + " number_of_threads=2" );
			assertNotNull( data );
			assertTrue( data.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );
			assertEquals( bdv.img.n5.N5ImageLoader.class, WrappedImgLoaders.belowShear( data.getSequenceDescription().getImgLoader() ).getClass() );
			assertPixels( data, 0, new double[] { 3.4, 0 } );
			assertPixels( data, 1, new double[] { -2.3, 1.6 } );
			assertPixels( data, 2, null );

			// HDF5 cannot hold sheared views: refused before anything is written
			final Path h5Out = tempDir.resolve( "h5" );
			Files.createDirectories( h5Out );

			assertNull( define( base( raw, h5Out, "Re-save as multiresolution HDF5" ) + perAngle ) );
			assertEquals( 0, new File( h5Out.toString() ).list().length );

			// nothing was written next to the images
			assertEquals( 3, Files.list( raw ).count() );
		}
		finally
		{
			Specify_Shear.defaultMode = mode;
			Specify_Shear.defaultAxis = axis;
			Specify_Shear.defaultShearX = x;
			Specify_Shear.defaultShearY = y;
			Specify_Shear.defaultPlaneSpacing = spacing;
			Specify_Shear.defaultStageStep = step;
			Specify_Shear.defaultScanAngle = angle;
			ParametersResaveN5Api.defaultNumThreads = threads;
		}
	}
}
