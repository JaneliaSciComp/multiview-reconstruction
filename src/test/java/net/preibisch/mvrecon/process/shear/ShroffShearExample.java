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
package net.preibisch.mvrecon.process.shear;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import org.janelia.saalfeldlab.n5.GzipCompression;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;

import Jama.Matrix;
import Jama.SingularValueDecomposition;
import ij.ImagePlus;
import ij.ImageStack;
import ij.Macro;
import ij.io.FileInfo;
import ij.io.FileSaver;
import ij.io.Opener;
import ij.io.TiffDecoder;
import ij.measure.Calibration;
import ij.process.FloatProcessor;
import mpicbg.spim.data.generic.sequence.ImgLoaderHint;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransform;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.SetupImgLoader;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.TimePoints;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.Cursor;
import net.imglib2.Dimensions;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.KDTree;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.RealPoint;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.converter.Converters;
import net.imglib2.img.Img;
import net.imglib2.img.display.imagej.ImageJFunctions;
import net.imglib2.neighborsearch.NearestNeighborSearchOnKDTree;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.datasetmanager.DatasetCreationUtils;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.plugin.interestpointdetection.DifferenceOfGUI;
import net.preibisch.mvrecon.fiji.plugin.interestpointdetection.StoredDetectionParameters;
import net.preibisch.mvrecon.fiji.plugin.Specify_Shear;
import net.preibisch.mvrecon.fiji.plugin.resave.ParametersResaveN5Api;
import net.preibisch.mvrecon.fiji.plugin.resave.Resave_N5Api;
import net.preibisch.mvrecon.fiji.plugin.resave.ShearResave;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerSetupImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxMaximal;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.blk.BlkAffineFusion;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import net.preibisch.mvrecon.process.interestpointdetection.InterestPointTools;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoG;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoGParameters;

/**
 * The chain for sheared (stage-scanned) volumes on real data: the three raw stacks of the Shroff asymmetric diSPIM
 * dataset (design section 3.3; View_A and View_B are stage scans, View_C is not), against the result of the old
 * pipeline (deskew and xy scaling in Python, then BigStitcher), whose geometry is written down in {@code transforms.md}.
 *
 * <pre>
 * ShroffShearExample &lt;raw&gt; &lt;reference&gt; &lt;output&gt; [step ...] [key=value ...]
 * </pre>
 *
 * <ul>
 * <li>{@code raw}: the folder with {@code View_A/[Channel_0/]Acquisition.tif}, {@code View_B/...}, {@code View_C/...}
 * (ImageJ TIFF stacks, 16 bit). It is only read, but use a copy: nothing here promises that no reader ever writes next
 * to a file.</li>
 * <li>{@code reference}: the folder of the old project: {@code dataset.xml} with its images and
 * {@code interestpoints.zarr}, and {@code transforms.md}. Use a copy as well (opening a project may write).</li>
 * <li>{@code output}: everything that is written: the new project {@code shroff_sheared/dataset.xml}, the fused volumes
 * in {@code fused/}.</li>
 * </ul>
 *
 * Steps (default: all, in this order; every step after the first loads the project from its XML):
 * <ol>
 * <li>{@code resave}: defines the three raw stacks as ordinary views of one project in memory (z voxel size = the stage
 * step, as the TIFFs say) and runs the shear resave through the entry point of the plugin
 * ({@link ParametersResaveN5Api#getParamtersIJ} by a macro, then {@link Resave_N5Api#resaveN5}); reports time, size,
 * pyramid, integer shears, canvases and calibrations of the project loaded back from disk. It replaces the project
 * {@code shroff_sheared} of an earlier run, with everything the later steps added to it.</li>
 * <li>{@code geometry}: sign and size of the shear from the raw planes themselves, the pixels the loader serves, raw
 * voxel -&gt; canvas -&gt; calibrated space against the first steps of {@code transforms.md}, the level transforms; then
 * the transform that puts every view into the reference alignment is added (and the bounding boxes of the old project
 * are copied, the world being the same) and the project is saved.</li>
 * <li>{@code fusion}: every view alone and all views together, new project against old project, same box and world
 * frame, plain average: correlation, difference, coverage and the best translation; what the same comparison makes of
 * a geometry that is wrong on purpose; each sheared view whole, with its slanted faces; volumes as TIFF, projections
 * as PNG.</li>
 * <li>{@code detection}: Difference-of-Gaussian on the sheared views with the parameters of the old project's label
 * (the same Gaussian in um and in planes, on the two levels of the new pyramid that are closest to the pixel of the
 * old detection), against the stored points of the old project in world coordinates; as a control the old image is
 * detected again.</li>
 * </ol>
 *
 * Options: {@code format=zarr|n5} (zarr), {@code dialog=true|false} (true: the resave's dialogs are run by a macro, which
 * needs a display; false: the parameters are set in code), {@code ds=4,16,32} (downsamplings of the fusion),
 * {@code crop=400,400,300} (size of the full-resolution crop of the fusion, 0 = none), {@code extent=8} (downsampling at
 * which each sheared view is fused whole, slanted faces included, 0 = not), {@code label=pab},
 * {@code savePoints=true|false} (true).
 */
public class ShroffShearExample
{
	/** the views, in the order of the view setups of the old project */
	static final String[] VIEW = { "A", "B", "C" };

	/** pixel size in x and y in um (pixel-size-for-raw-data.txt) */
	static final double[][] PIXEL = { { 0.0618, 0.1236 }, { 0.0881, 0.1762 }, { 0.1068947, 0.05344735 } };

	/** the z spacing the TIFFs state: the stage step for the stage scans A and B, the plane spacing for C */
	static final double[] STAGE_STEP = { 1.0, 1.0, 0.5 };

	/**
	 * the nominal shear along x in raw pixels per plane, as the old pipeline's deskew has it (step 1 of transforms.md):
	 * raw pixel (x, y, z) belongs at x + shear * z. Both are positive in the index space of the raw stack; the z flip of
	 * View_B is a registration that is applied after the deskew and stays one.
	 */
	static final double[] SHEAR_X = { 13.52, 6.23, 0 };

	/** the plane spacing along the optical axis in um (stage step x cos of the scan angle), the z voxel size of the old project */
	static final double[] PLANE_SPACING = { 0.549, 0.836, 0.5 };

	static final String UNIT = "um";

	/** the name of the transform that is added in the geometry step */
	static final String REFERENCE_NAME = "Reference alignment (calibrated space -> world of transforms.md)";

	static final String PROJECT = "shroff_sheared";

	static final ViewId[] VIEW_IDS = { new ViewId( 0, 0 ), new ViewId( 0, 1 ), new ViewId( 0, 2 ) };

	public static void main( final String[] args ) throws Exception
	{
		if ( args.length < 3 )
		{
			System.out.println( "usage: ShroffShearExample <raw folder> <reference folder> <output folder> [resave] [geometry] [fusion] [detection] [key=value ...]" );
			return;
		}

		Locale.setDefault( Locale.US );
		IOFunctions.printIJLog = false;

		final File raw = new File( args[ 0 ] ).getAbsoluteFile();
		final File reference = new File( args[ 1 ] ).getAbsoluteFile();
		final File output = new File( args[ 2 ] ).getAbsoluteFile();

		final ArrayList< String > steps = new ArrayList<>();
		final HashMap< String, String > options = new HashMap<>();

		for ( int i = 3; i < args.length; ++i )
		{
			final int eq = args[ i ].indexOf( '=' );

			if ( eq > 0 )
				options.put( args[ i ].substring( 0, eq ), args[ i ].substring( eq + 1 ) );
			else
				steps.add( args[ i ] );
		}

		if ( steps.isEmpty() )
			steps.addAll( Arrays.asList( "resave", "geometry", "fusion", "detection" ) );

		output.mkdirs();

		final File project = new File( output, PROJECT );

		log( "raw stacks: " + raw + ", reference: " + reference + ", output: " + output );
		log( "max heap " + mb( Runtime.getRuntime().maxMemory() ) + " MB, " + Runtime.getRuntime().availableProcessors() + " processors, steps " + steps + ", options " + options );

		for ( final String step : steps )
		{
			log( "" );
			log( "==================== " + step + " ====================" );

			final long t = System.currentTimeMillis();

			switch ( step )
			{
			case "resave":
				resave( raw, project, output,
						options.getOrDefault( "format", "zarr" ).equalsIgnoreCase( "n5" ) ? StorageFormat.N5 : StorageFormat.ZARR,
						Boolean.parseBoolean( options.getOrDefault( "dialog", "true" ) ) );
				break;
			case "geometry":
				geometry( raw, reference, project );
				break;
			case "fusion":
				fusion( raw, reference, project, new File( output, "fused" ),
						Arrays.stream( options.getOrDefault( "ds", "4,16,32" ).split( "," ) ).mapToInt( Integer::parseInt ).toArray(),
						Arrays.stream( options.getOrDefault( "crop", "400,400,300" ).split( "," ) ).mapToLong( Long::parseLong ).toArray(),
						Integer.parseInt( options.getOrDefault( "extent", "8" ) ) );
				break;
			case "detection":
				detection( reference, project, options.getOrDefault( "label", "pab" ), Boolean.parseBoolean( options.getOrDefault( "savePoints", "true" ) ) );
				break;
			default:
				throw new IllegalArgumentException( "unknown step '" + step + "'" );
			}

			log( "step '" + step + "' took " + seconds( t ) + " s" );
		}

		// (the image loaders keep threads)
		System.exit( 0 );
	}

	// ------------------------------------------------------------------------------------------------------------------
	// 1 + 2: definition and shear resave
	// ------------------------------------------------------------------------------------------------------------------

	/** the raw stacks as an image loader: every stack is read whole when it is asked for, one is kept */
	static class TiffStacks implements ImgLoader
	{
		final File[] files = new File[ VIEW.length ];
		final long[][] sizes = new long[ VIEW.length ][];

		private int cachedSetup = -1;
		private Img< UnsignedShortType > cached;

		TiffStacks( final File rawFolder ) throws IOException
		{
			for ( int v = 0; v < VIEW.length; ++v )
			{
				File f = new File( rawFolder, "View_" + VIEW[ v ] + "/Channel_0/Acquisition.tif" );

				if ( !f.exists() )
					f = new File( rawFolder, "View_" + VIEW[ v ] + "/Acquisition.tif" );

				if ( !f.exists() )
					throw new IOException( "no Acquisition.tif for View_" + VIEW[ v ] + " in " + rawFolder );

				final FileInfo[] info = new TiffDecoder( f.getParent() + File.separator, f.getName() ).getTiffInfo();

				if ( info == null || info.length == 0 || info[ 0 ].getBytesPerPixel() != 2 )
					throw new IOException( f + " is not a 16-bit TIFF stack" );

				files[ v ] = f;
				sizes[ v ] = new long[] { info[ 0 ].width, info[ 0 ].height, info.length > 1 ? info.length : info[ 0 ].nImages };
			}
		}

		synchronized Img< UnsignedShortType > stack( final int setup )
		{
			if ( cachedSetup != setup )
			{
				cached = null;
				cachedSetup = -1;

				final long t = System.currentTimeMillis();
				final ImagePlus imp = new Opener().openImage( files[ setup ].getAbsolutePath() );

				if ( imp == null || imp.getType() != ImagePlus.GRAY16 )
					throw new RuntimeException( "could not open " + files[ setup ] + " as a 16-bit stack" );

				cached = ImageJFunctions.wrapShort( imp );
				cachedSetup = setup;

				log( "read " + files[ setup ] + " (" + Arrays.toString( cached.dimensionsAsLongArray() ) + ") in " + seconds( t ) + " s" );
			}

			return cached;
		}

		@Override
		public SetupImgLoader< UnsignedShortType > getSetupImgLoader( final int setupId )
		{
			return new SetupImgLoader< UnsignedShortType >()
			{
				@Override
				public RandomAccessibleInterval< UnsignedShortType > getImage( final int timepointId, final ImgLoaderHint... hints )
				{
					return stack( setupId );
				}

				@Override
				public UnsignedShortType getImageType()
				{
					return new UnsignedShortType();
				}

				@Override
				public RandomAccessibleInterval< FloatType > getFloatImage( final int timepointId, final boolean normalize, final ImgLoaderHint... hints )
				{
					if ( normalize )
						throw new UnsupportedOperationException();

					return Converters.convert( ( RandomAccessibleInterval< UnsignedShortType > ) stack( setupId ), ( i, o ) -> o.set( i.get() ), new FloatType() );
				}

				@Override
				public Dimensions getImageSize( final int timepointId )
				{
					return new FinalDimensions( sizes[ setupId ] );
				}

				@Override
				public VoxelDimensions getVoxelSize( final int timepointId )
				{
					return new FinalVoxelDimensions( UNIT, PIXEL[ setupId ][ 0 ], PIXEL[ setupId ][ 1 ], STAGE_STEP[ setupId ] );
				}
			};
		}
	}

	/**
	 * The three raw stacks as ordinary (unsheared) views of one project, as they are before the shear resave: one angle
	 * per view, one timepoint, the voxel sizes of the acquisition with z = the stage step (which is what the TIFFs and
	 * the microscope say; the resave is told the plane spacing), every view with its calibration only.
	 */
	static SpimData2 define( final File rawFolder, final File project ) throws IOException
	{
		final TiffStacks loader = new TiffStacks( rawFolder );
		final ArrayList< ViewSetup > setups = new ArrayList<>();

		for ( int v = 0; v < VIEW.length; ++v )
			setups.add( new ViewSetup( v, "View_" + VIEW[ v ], new FinalDimensions( loader.sizes[ v ] ),
					new FinalVoxelDimensions( UNIT, PIXEL[ v ][ 0 ], PIXEL[ v ][ 1 ], STAGE_STEP[ v ] ),
					new Tile( 0 ), new Channel( 0 ), new Angle( v, VIEW[ v ] ), new Illumination( 0 ) ) );

		final SequenceDescription seq = new SequenceDescription( new TimePoints( Collections.singletonList( new TimePoint( 0 ) ) ), setups );
		seq.setImgLoader( loader );

		final double minResolution = DatasetCreationUtils.minResolution( seq, seq.getViewDescriptions().keySet() );
		final ViewRegistrations registrations = DatasetCreationUtils.createViewRegistrations( seq.getViewDescriptions(), minResolution );

		for ( int v = 0; v < VIEW.length; ++v )
			log( "defined view setup " + v + " (View_" + VIEW[ v ] + "): " + Arrays.toString( loader.sizes[ v ] ) + " px, voxel size " +
					PIXEL[ v ][ 0 ] + " x " + PIXEL[ v ][ 1 ] + " x " + STAGE_STEP[ v ] + " " + UNIT + ", calibration " + matrix( affine( registrations.getViewRegistration( VIEW_IDS[ v ] ).getTransformList().get( 0 ) ) ) );

		log( "smallest voxel size of the dataset: " + minResolution + " " + UNIT + " (a distance of 1 in calibrated coordinates)" );

		return new SpimData2( project.toURI(), seq, registrations, new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
	}

	static void resave( final File rawFolder, final File project, final File output, final StorageFormat format, final boolean dialog ) throws Exception
	{
		final SpimData2 raw = define( rawFolder, project );

		final File xmlFile = new File( project, "dataset.xml" );
		final File container = new File( project, format == StorageFormat.N5 ? "dataset.n5" : "dataset.ome.zarr" );

		// a previous run of this step (only ever inside the output folder)
		if ( project.exists() )
		{
			if ( !project.toPath().startsWith( output.toPath() ) )
				throw new IllegalStateException();

			log( "removing the project of a previous run: " + project );
			deleteRecursively( project.toPath() );
		}

		project.mkdirs();

		final List< ViewId > views = Arrays.asList( VIEW_IDS );
		final ParametersResaveN5Api[] params = new ParametersResaveN5Api[ 1 ];
		final SpimData2[] result = new SpimData2[ 1 ];
		final Throwable[] error = new Throwable[ 1 ];
		final long[] time = new long[ 1 ];

		if ( dialog )
		{
			// The GUI's way since 2026-11-19: "Specify Shear" on the dataset as it is (the raw TIFFs), then a resave that
			// asks for no shear. Both run by macros. The shear in pixels per plane and the plane spacing, per angle; a
			// shear of 0 leaves a view unsheared.
			final StringBuilder shearMacro = new StringBuilder( "define_shear_as=[" + Specify_Shear.modes[ 0 ] + "] enter_shear_per_angle" );

			for ( int v = 0; v < VIEW.length; ++v )
			{
				final String a = VIEW[ v ].toLowerCase();
				shearMacro.append( " shear_x_angle_" + a + "=" + SHEAR_X[ v ] + " shear_y_angle_" + a + "=0 plane_spacing_angle_" + a + "=" + ( SHEAR_X[ v ] == 0 ? 0 : PLANE_SPACING[ v ] ) );
			}

			// (the two checkboxes are on in the dialog; a macro has to name a checkbox for it to be on)
			final String resaveMacro = "enable_sharding preload_compute_blocks_into_memory";

			log( "the dialogs of 'Specify Shear' are run by the macro: " + shearMacro );
			log( "the dialog of the resave is run by the macro: " + resaveMacro );

			// ImageJ hands macro options to plugin threads only
			final Thread thread = new Thread( () -> {
				try
				{
					Macro.setOptions( shearMacro.toString() );

					final SpimData2 sheared = Specify_Shear.specify( raw, views );

					if ( sheared == null )
						throw new RuntimeException( "'Specify Shear' did not specify the shear (see the log above)" );

					Macro.setOptions( resaveMacro );

					params[ 0 ] = ParametersResaveN5Api.getParamtersIJ( xmlFile.toURI(), container.toURI(), sheared.getSequenceDescription().getViewSetupsOrdered(), format, false );

					if ( params[ 0 ] != null )
					{
						describe( params[ 0 ] );
						time[ 0 ] = System.currentTimeMillis();
						result[ 0 ] = Resave_N5Api.resaveN5( sheared, views, params[ 0 ], true, null );
						time[ 0 ] = System.currentTimeMillis() - time[ 0 ];
					}
				}
				catch ( final Throwable t )
				{
					error[ 0 ] = t;
				}
				finally
				{
					Macro.setOptions( null );
				}
			}, "Run$_shear_resave" );

			thread.start();
			thread.join();

			if ( error[ 0 ] != null )
				throw new RuntimeException( error[ 0 ] );
		}
		else
		{
			final ParametersResaveN5Api p = new ParametersResaveN5Api();

			p.xmlURI = xmlFile.toURI();
			p.n5URI = container.toURI();
			p.format = format;
			p.compression = new GzipCompression( 1 );
			p.subdivisions = new int[][] { { ParametersResaveN5Api.defaultBlockSizeXY, ParametersResaveN5Api.defaultBlockSizeXY, ParametersResaveN5Api.defaultBlockSize } };
			p.blockSizeFactor = new int[] { 16, 16, 1 };
			p.numCellCreatorThreads = ParametersResaveN5Api.defaultNumThreads;
			p.useSharding = format == StorageFormat.ZARR;
			p.shear = new HashMap<>();
			p.planeSpacing = new HashMap<>();

			for ( int v = 0; v < VIEW.length; ++v )
				ShearResave.putShear( p.shear, p.planeSpacing, Collections.singletonList( raw.getSequenceDescription().getViewSetups().get( v ) ), SHEAR_X[ v ], 0, PLANE_SPACING[ v ] );

			params[ 0 ] = p;
			describe( p );
			time[ 0 ] = System.currentTimeMillis();
			result[ 0 ] = Resave_N5Api.resaveN5( raw, views, p, true, null );
			time[ 0 ] = System.currentTimeMillis() - time[ 0 ];
		}

		if ( params[ 0 ] == null )
			throw new RuntimeException( "the dialog of the resave returned no parameters (see the log above)" );

		if ( result[ 0 ] == null )
			throw new RuntimeException( "the shear resave failed (see the log above)" );

		final long[] size = sizeOnDisk( container.toPath() );
		long rawBytes = 0;

		for ( final File f : ( ( TiffStacks ) raw.getSequenceDescription().getImgLoader() ).files )
			rawBytes += f.length();

		log( "shear resave to " + container + " (" + format + "): " + ( time[ 0 ] / 1000.0 ) + " s, " + mb( size[ 0 ] ) + " MB in " + size[ 1 ] + " files (the raw TIFFs: " + mb( rawBytes ) + " MB)" );

		// from here on only what is on disk
		final SpimData2 data = new XmlIoSpimData2().load( xmlFile.toURI() );

		describe( data );
	}

	static void describe( final ParametersResaveN5Api p )
	{
		log( "parameters of the resave: format " + p.format + ", sharding " + p.useSharding + ", compression " + ( p.compression == null ? null : p.compression.getClass().getSimpleName() ) +
				", block size " + Arrays.deepToString( p.subdivisions ) + ", compute block size factor " + Arrays.toString( p.blockSizeFactor ) + ", threads " + p.numCellCreatorThreads +
				", preload " + p.preloadComputeBlocks + ", levels " + ( p.resolutions == null ? "(proposed by the resave)" : Arrays.deepToString( p.resolutions ) ) );
		log( "  shear " + ( p.shear == null ? null : p.shear.entrySet().stream().map( e -> e.getKey() + "=" + Arrays.toString( e.getValue() ) ).collect( Collectors.joining( ", " ) ) ) + ", plane spacing " + p.planeSpacing );
	}

	/** what the project on disk says about its views: sizes, shear, levels with their integer shears and canvases, calibration */
	static void describe( final SpimData2 data )
	{
		final double minResolution = DatasetCreationUtils.minResolution( data.getSequenceDescription(), data.getSequenceDescription().getViewDescriptions().keySet() );

		log( "image loader of the project: " + data.getSequenceDescription().getImgLoader().getClass().getName() +
				( data.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader ? " around " + ( ( ShearViewerImgLoader ) data.getSequenceDescription().getImgLoader() ).getUnderlyingImgLoader().getClass().getName() : "" ) );
		log( "smallest voxel size of the project: " + minResolution + " " + UNIT );

		for ( int v = 0; v < VIEW.length; ++v )
		{
			final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( v );
			final Shear shear = Shear.of( setup );
			final double[] voxel = setup.getVoxelSize().dimensionsAsDoubleArray();

			log( "view setup " + v + " (" + setup.getName() + "): size " + Arrays.toString( setup.getSize().dimensionsAsLongArray() ) + ", voxel size " + Arrays.toString( voxel ) + " " + setup.getVoxelSize().unit() + ", " + ( shear == null ? "not sheared" : shear.toString() ) );

			if ( shear != null )
			{
				final ShearGeometry g = shear.geometry();
				final long[] raw = g.rawSize(), canvas = g.level0().canvasSize();

				log( "  integer shear of level 0 " + Arrays.toString( g.level0().integerShear() ) + ", leftover " + Arrays.toString( g.leftover() ) + " px per plane, canvas offset " + Arrays.toString( g.level0().canvasOffset() ) +
						", canvas " + Arrays.toString( canvas ) + " (" + String.format( "%.1f", 100.0 * raw[ 0 ] * raw[ 1 ] / ( canvas[ 0 ] * canvas[ 1 ] ) ) + "% of it data)" );
			}

			if ( data.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader )
			{
				final ShearViewerSetupImgLoader< ?, ? > sl = ( ( ShearViewerImgLoader ) data.getSequenceDescription().getImgLoader() ).getSetupImgLoader( v );
				final double[][] factors = sl.getMipmapResolutions();

				for ( int level = 0; level < factors.length; ++level )
				{
					final long[] size = sl.getImageSize( 0, level ).dimensionsAsLongArray();

					if ( sl.isSheared() )
					{
						final ShearGeometry.Level g = sl.getLevelGeometry( level );

						log( String.format( "  level %d %s: raw %s, shear %.4f level px per plane -> integer shear %d (= %.2f raw px per plane, leftover %+.2f raw px), canvas %s, skew %.1f deg",
								level, Arrays.toString( factors[ level ] ), Arrays.toString( g.rawSize() ), g.shear()[ 0 ], g.integerShear( 0 ), g.integerShearRaw()[ 0 ], g.leftoverRaw()[ 0 ], Arrays.toString( size ), g.skew( voxel ) ) );
					}
					else
					{
						log( "  level " + level + " " + Arrays.toString( factors[ level ] ) + ": size " + Arrays.toString( size ) );
					}
				}
			}

			final List< ViewTransform > list = data.getViewRegistrations().getViewRegistration( VIEW_IDS[ v ] ).getTransformList();

			for ( final ViewTransform t : list )
				log( "  transform '" + t.getName() + "': " + matrix( affine( t ) ) );

			// the calibration this example expects, computed here from the numbers of the acquisition alone
			final AffineTransform3D expected = expectedCalibration( v, minResolution );
			final AffineTransform3D calibration = affine( list.get( list.size() - 1 ) );

			log( "  calibration expected from the acquisition (pixel / " + minResolution + ", leftover " + SHEAR_X[ v ] + " - " + roundHalfAwayFromZero( SHEAR_X[ v ] ) + "): " + matrix( expected ) + ", largest difference " + maxDifference( expected, calibration ) );

			if ( v == 0 )
			{
				// the worked example of the design (section 3.4.5) is in units of View_A's own x pixel
				final double f = PIXEL[ 0 ][ 0 ] / minResolution;

				log( String.format( "  the design's example (1, 0, -0.48, 0; 0, 2, 0, 0; 0, 0, 8.883, 0) times %.6f (0.0618 / %s): %.4f, 0, %.4f, 0; 0, %.4f, 0, 0; 0, 0, %.4f, 0", f, minResolution, f, -0.48 * f, 2 * f, 8.883 * f ) );
			}
		}
	}

	/** calibration x leftover shear of a view, from the numbers of the acquisition */
	static AffineTransform3D expectedCalibration( final int v, final double minResolution )
	{
		final double fx = PIXEL[ v ][ 0 ] / minResolution, fy = PIXEL[ v ][ 1 ] / minResolution, fz = PLANE_SPACING[ v ] / minResolution;
		final double leftover = SHEAR_X[ v ] - roundHalfAwayFromZero( SHEAR_X[ v ] );

		final AffineTransform3D t = new AffineTransform3D();
		t.set( fx, 0, fx * leftover, 0, 0, fy, 0, 0, 0, 0, fz, 0 );

		return t;
	}

	static long roundHalfAwayFromZero( final double v )
	{
		return v < 0 ? -Math.round( -v ) : Math.round( v );
	}

	// ------------------------------------------------------------------------------------------------------------------
	// 3: geometry
	// ------------------------------------------------------------------------------------------------------------------

	/** transforms.md: per view the affine raw voxel -> world, and the single steps in the order they are applied */
	static class Reference
	{
		final AffineTransform3D[] rawToWorld = new AffineTransform3D[ VIEW.length ];
		final List< List< String > > names = new ArrayList<>();
		final List< List< AffineTransform3D > > steps = new ArrayList<>();

		Reference( final File file ) throws IOException
		{
			for ( int v = 0; v < VIEW.length; ++v )
			{
				names.add( new ArrayList<>() );
				steps.add( new ArrayList<>() );
			}

			final Pattern step = Pattern.compile( "^\\d+\\.\\s+(.*):\\s+`([^`]+)`\\s*$" );

			int view = -1;
			boolean concatenated = false;

			for ( final String line : Files.readAllLines( file.toPath(), StandardCharsets.UTF_8 ) )
			{
				if ( line.startsWith( "###" ) )
				{
					view = -1;

					for ( int v = 0; v < VIEW.length; ++v )
						if ( line.contains( "(View_" + VIEW[ v ] + ")" ) )
							view = v;

					concatenated = line.contains( "concatenated" );
				}
				else if ( view >= 0 && concatenated && !line.trim().isEmpty() )
				{
					rawToWorld[ view ] = parse( line );
					view = -1;
				}
				else if ( view >= 0 && !concatenated )
				{
					final Matcher m = step.matcher( line );

					if ( m.matches() )
					{
						names.get( view ).add( m.group( 1 ) );
						steps.get( view ).add( parse( m.group( 2 ) ) );
					}
				}
			}

			for ( int v = 0; v < VIEW.length; ++v )
				if ( rawToWorld[ v ] == null || steps.get( v ).isEmpty() )
					throw new IOException( "could not read the transformations of View_" + VIEW[ v ] + " from " + file );
		}

		private static AffineTransform3D parse( final String text )
		{
			final double[] values = Arrays.stream( text.trim().split( "\\s*,\\s*" ) ).mapToDouble( Double::parseDouble ).toArray();

			if ( values.length != 12 )
				throw new IllegalArgumentException( "not 12 values: " + text );

			final AffineTransform3D t = new AffineTransform3D();
			t.set( values );

			return t;
		}

		/** the number of leading steps that lead to the calibrated space: deskew, xy scaling, calibration */
		int numCalibrationSteps( final int view )
		{
			int n = 0;

			for ( final String name : names.get( view ) )
				if ( name.startsWith( "deskew" ) || name.startsWith( "xy scaling" ) || name.startsWith( "calibration" ) )
					++n;
				else
					break;

			return n;
		}

		/** the steps [from, to) as one transform */
		AffineTransform3D concatenate( final int view, final int from, final int to )
		{
			final AffineTransform3D t = new AffineTransform3D();

			for ( int i = from; i < to; ++i )
				t.preConcatenate( steps.get( view ).get( i ) );

			return t;
		}
	}

	static void geometry( final File rawFolder, final File referenceFolder, final File project ) throws Exception
	{
		final URI xml = new File( project, "dataset.xml" ).toURI();
		final SpimData2 data = new XmlIoSpimData2().load( xml );
		final Reference reference = new Reference( new File( referenceFolder, "transforms.md" ) );
		final TiffStacks raw = new TiffStacks( rawFolder );
		final double minResolution = DatasetCreationUtils.minResolution( data.getSequenceDescription(), data.getSequenceDescription().getViewDescriptions().keySet() );

		SpimData2 old = null;

		try
		{
			old = new XmlIoSpimData2().load( new File( referenceFolder, "dataset.xml" ).toURI() );
		}
		catch ( final Exception e )
		{
			log( "the old project could not be loaded (" + e + "), its registrations are not compared with transforms.md" );
		}

		log( "units: raw voxel = 0-based pixel index of the raw stack, pixel centre at the integer; calibrated space and world in pixels of " + minResolution + " " + UNIT + "." );
		log( "known difference between the two calibrated spaces: the old pipeline scales x and y about pixel CENTRES in a frame whose first pixel covers [0, 1) scaled, so raw pixel 0 lands at ((fx - 1) / 2, (fy - 1) / 2);" );
		log( "  the calibration of the new project scales about the centre of raw pixel 0, which stays at (0, 0, 0). The two differ by that constant translation and by nothing else." );

		for ( int v = 0; v < VIEW.length; ++v )
		{
			log( "" );
			log( "---- View_" + VIEW[ v ] + " ----" );

			final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( v );
			final ShearGeometry g = ShearGeometry.of( setup );
			final long[] size = g == null ? setup.getSize().dimensionsAsLongArray() : g.rawSize();

			if ( !Arrays.equals( size, raw.sizes[ v ] ) )
				throw new IllegalStateException( "raw size " + Arrays.toString( size ) + " of the project is not the size of the TIFF " + Arrays.toString( raw.sizes[ v ] ) );

			final AffineTransform3D rawToCanvas = g == null ? new AffineTransform3D() : g.level0().rawToCanvas();
			final ViewRegistration registration = data.getViewRegistrations().getViewRegistration( VIEW_IDS[ v ] );
			final List< ViewTransform > list = registration.getTransformList();
			final AffineTransform3D calibration = affine( list.get( list.size() - 1 ) );

			if ( !list.get( list.size() - 1 ).getName().equals( "calibration" ) )
				throw new IllegalStateException( "the oldest transform of the view is not its calibration" );

			log( "nominal shear " + SHEAR_X[ v ] + " px per plane along x" + ( g == null ? " (not sheared)" : ", integer shear " + g.level0().integerShear( 0 ) + ", leftover " + g.leftover()[ 0 ] + ", raw -> canvas " + matrix( rawToCanvas ) ) );
			log( "calibration (canvas -> calibrated space): " + matrix( calibration ) );

			// (a) the shear as the raw planes themselves show it
			final Img< UnsignedShortType > stack = raw.stack( v );

			log( "(a) shear measured on the raw stack: plane z against plane z + k read d px to the left, correlation over 4 plane pairs in the middle of the stack. A structure that stands still moves by -shear" );
			log( "    from plane to plane, so the best d / k is the shear in the definition raw (x, y, z) belongs at x + shear * z: nominal " + SHEAR_X[ v ] );

			for ( final int lag : new int[] { 1, 2, 4 } )
			{
				final double[] measured = planeShift( stack, lag, 64 );

				log( String.format( "    k = %d: best d = %+d (%.3f interpolated) = %.3f px per plane, correlation %.4f; at d = 0: %.4f, at d = %+d (the opposite sign): %.4f",
						lag, ( int ) measured[ 0 ], measured[ 1 ], measured[ 1 ] / lag, measured[ 2 ], measured[ 3 ], -( int ) measured[ 0 ], measured[ 4 ] ) );
			}

			// (b) the pixels the loader serves: the raw pixel at its canvas position, zeros beside the footprint
			loaderCheck( data, v, stack, size );

			// (c) raw voxel -> canvas -> calibrated space, against deskew, xy scaling and calibration of transforms.md
			final int numCalibrationSteps = reference.numCalibrationSteps( v );
			final AffineTransform3D referenceCalibrated = reference.concatenate( v, 0, numCalibrationSteps );
			final AffineTransform3D referenceRegistration = reference.concatenate( v, numCalibrationSteps, reference.steps.get( v ).size() );

			log( "(c) transforms.md: steps to the calibrated space: " + reference.names.get( v ).subList( 0, numCalibrationSteps ).stream().map( n -> n.replaceAll( ":.*", "" ) ).collect( Collectors.joining( " | " ) ) + " = " + matrix( referenceCalibrated ) );

			final AffineTransform3D newCalibrated = calibration.copy();
			newCalibrated.concatenate( rawToCanvas );

			final double fx = PIXEL[ v ][ 0 ] / minResolution, fy = PIXEL[ v ][ 1 ] / minResolution;
			final double[] expectedOffset = new double[] { ( fx - 1 ) / 2, ( fy - 1 ) / 2, 0 };

			log( String.format( "    expected constant difference (old - new): ((fx - 1) / 2, (fy - 1) / 2, 0) = (%.6f, %.6f, 0)", expectedOffset[ 0 ], expectedOffset[ 1 ] ) );

			final List< double[] > voxels = testVoxels( size );
			double worst = 0;

			for ( int i = 0; i < voxels.size(); ++i )
			{
				final double[] p = voxels.get( i ), canvas = new double[ 3 ], cNew = new double[ 3 ], cOld = new double[ 3 ];

				rawToCanvas.apply( p, canvas );
				newCalibrated.apply( p, cNew );
				referenceCalibrated.apply( p, cOld );

				// what the canvas position has to be, without ShearGeometry
				final double expectedCanvasX = p[ 0 ] + roundHalfAwayFromZero( SHEAR_X[ v ] ) * p[ 2 ];

				if ( Math.abs( canvas[ 0 ] - expectedCanvasX ) > 1e-9 || canvas[ 1 ] != p[ 1 ] || canvas[ 2 ] != p[ 2 ] )
					throw new IllegalStateException( "canvas position " + Arrays.toString( canvas ) + " of raw voxel " + Arrays.toString( p ) );

				double residual = 0;

				for ( int d = 0; d < 3; ++d )
					residual = Math.max( residual, Math.abs( cOld[ d ] - cNew[ d ] - expectedOffset[ d ] ) );

				worst = Math.max( worst, residual );

				if ( i < 12 )
					log( String.format( "    raw %-22s canvas %-24s calibrated new (%.4f, %.4f, %.4f) old (%.4f, %.4f, %.4f) old - new (%.6f, %.6f, %.6f)",
							point( p ), point( canvas ), cNew[ 0 ], cNew[ 1 ], cNew[ 2 ], cOld[ 0 ], cOld[ 1 ], cOld[ 2 ], cOld[ 0 ] - cNew[ 0 ], cOld[ 1 ] - cNew[ 1 ], cOld[ 2 ] - cNew[ 2 ] ) );
			}

			log( String.format( "    %d raw voxels (corners, centre, points on %d planes): largest deviation of (old - new) from the expected constant = %.3e calibrated px", voxels.size(), 7, worst ) );

			// (d) the level transforms the loader reports
			levelCheck( data, v, calibration, minResolution );

			// (e) the transform that puts the view into the reference alignment
			final AffineTransform3D t = reference.rawToWorld[ v ].copy();
			t.concatenate( newCalibrated.inverse() );

			final AffineTransform3D offset = new AffineTransform3D();
			offset.setTranslation( expectedOffset );
			final AffineTransform3D expectedT = referenceRegistration.copy();
			expectedT.concatenate( offset );

			log( "(e) T = (raw -> world of transforms.md) x (raw -> calibrated space)^-1 = " + matrix( t ) );
			log( "    the old registration (steps " + ( numCalibrationSteps + 1 ) + " to " + reference.steps.get( v ).size() + " of transforms.md) x translation by the constant above = " + matrix( expectedT ) );
			log( String.format( "    largest difference of the two: %.3e in the linear part, %.3e px in the translation", maxLinearDifference( t, expectedT ), maxTranslationDifference( t, expectedT ) ) );
			log( "    T:                    " + decomposition( t ) );
			log( "    old registration:     " + decomposition( referenceRegistration ) );
			log( "    old AffineModel3D:    " + decomposition( reference.steps.get( v ).get( reference.steps.get( v ).size() - 1 ) ) );

			if ( SHEAR_X[ v ] != 0 )
			{
				final double fz = PLANE_SPACING[ v ] / minResolution;

				log( String.format( "    for scale: a shear of the wrong sign would show in T as a shear xz of %.3f, a missing leftover as %.4f, an integer shear off by one as %.4f",
						2 * SHEAR_X[ v ] * fx / fz, Math.abs( SHEAR_X[ v ] - roundHalfAwayFromZero( SHEAR_X[ v ] ) ) * fx / fz, fx / fz ) );
			}

			// consistency of the reference itself
			final AffineTransform3D allSteps = reference.concatenate( v, 0, reference.steps.get( v ).size() );
			log( String.format( "    transforms.md: its single steps concatenated against its one matrix: largest distance of the 8 corners %.3e world px", maxCornerDistance( allSteps, reference.rawToWorld[ v ], size ) ) );

			if ( old != null )
			{
				final ViewRegistration oldRegistration = old.getViewRegistrations().getViewRegistration( VIEW_IDS[ v ] );
				oldRegistration.updateModel();

				final AffineTransform3D viaXml = oldRegistration.getModel().copy();
				viaXml.concatenate( reference.concatenate( v, 0, numCalibrationSteps - 1 ) );

				log( String.format( "    old dataset.xml: its registration x (deskew, xy scaling) against the matrix of transforms.md: largest distance of the 8 corners %.3e world px", maxCornerDistance( viaXml, reference.rawToWorld[ v ], size ) ) );
			}

			// replace what an earlier run of this step added
			final ArrayList< ViewTransform > kept = new ArrayList<>();

			for ( final ViewTransform transform : list )
				if ( !transform.getName().equals( REFERENCE_NAME ) )
					kept.add( transform );

			if ( kept.size() != 1 )
				log( "WARNING: View_" + VIEW[ v ] + " has " + kept.size() + " transforms besides the reference alignment, expected was the calibration alone" );

			list.clear();
			list.addAll( kept );
			registration.preconcatenateTransform( new ViewTransformAffine( REFERENCE_NAME, t ) );
			registration.updateModel();

			final AffineTransform3D rawToWorld = registration.getModel().copy();
			rawToWorld.concatenate( rawToCanvas );

			log( String.format( "    with T: raw voxel -> canvas -> registration of the project against the matrix of transforms.md: largest distance over %d raw voxels %.3e world px", voxels.size(), maxDistance( rawToWorld, reference.rawToWorld[ v ], voxels ) ) );

			// (f) the extent of the view for planning: the footprint of the raw stack, not the box of the canvas
			final BoundingBox estimated = new BoundingBoxMaximal( Collections.singletonList( VIEW_IDS[ v ] ), data ).estimate( "extent" );
			final long[] canvasSize = setup.getSize().dimensionsAsLongArray();

			log( "(f) bounding box of the view in the world: BoundingBoxMaximal " + interval( estimated ) + "; the raw stack through the matrix of transforms.md " + boundingBox( reference.rawToWorld[ v ], size ) +
					( g == null ? "" : "; the box of the canvas would give " + boundingBox( registration.getModel(), canvasSize ) ) +
					( old == null ? "" : "; the image of the old project (the deskewed, padded stack) gives " + interval( new BoundingBoxMaximal( Collections.singletonList( VIEW_IDS[ v ] ), old ).estimate( "extent" ) ) ) );
		}

		// the bounding boxes of the old project mean the same in the new one: the world is the same
		if ( old != null )
			for ( final BoundingBox box : old.getBoundingBoxes().getBoundingBoxes() )
				if ( data.getBoundingBoxes().getBoundingBoxes().stream().noneMatch( b -> b.getTitle().equals( box.getTitle() ) ) )
				{
					data.getBoundingBoxes().addBoundingBox( new BoundingBox( box.getTitle(), box.getMin().clone(), box.getMax().clone() ) );
					log( "" );
					log( "copied the bounding box '" + box.getTitle() + "' " + interval( box ) + " of the old project" );
				}

		log( "" );
		log( "bounding box of all views in the world: BoundingBoxMaximal of the new project " + interval( new BoundingBoxMaximal( Arrays.asList( VIEW_IDS ), data ).estimate( "extent" ) ) +
				( old == null ? "" : ", of the old project " + interval( new BoundingBoxMaximal( Arrays.asList( VIEW_IDS ), old ).estimate( "extent" ) ) ) );

		if ( !new XmlIoSpimData2().save( data, xml ) )
			throw new RuntimeException( "could not save " + xml );

		log( "" );
		log( "saved the project in the reference alignment: " + new File( project, "dataset.xml" ) );

		final SpimData2 reloaded = new XmlIoSpimData2().load( xml );

		for ( int v = 0; v < VIEW.length; ++v )
			for ( final ViewTransform t : reloaded.getViewRegistrations().getViewRegistration( VIEW_IDS[ v ] ).getTransformList() )
				log( "  View_" + VIEW[ v ] + ", loaded back: '" + t.getName() + "': " + matrix( affine( t ) ) );
	}

	/** corners, centre and points on several planes of a raw stack */
	static List< double[] > testVoxels( final long[] size )
	{
		final ArrayList< double[] > voxels = new ArrayList<>();
		final double w = size[ 0 ] - 1, h = size[ 1 ] - 1, d = size[ 2 ] - 1;

		for ( int i = 0; i < 8; ++i )
			voxels.add( new double[] { ( i & 1 ) * w, ( ( i >> 1 ) & 1 ) * h, ( ( i >> 2 ) & 1 ) * d } );

		voxels.add( new double[] { Math.floor( w / 2 ), Math.floor( h / 2 ), Math.floor( d / 2 ) } );

		for ( final double z : new double[] { 0, 1, Math.floor( d / 4 ), Math.floor( d / 2 ), Math.floor( 3 * d / 4 ), d - 1, d } )
		{
			voxels.add( new double[] { Math.floor( w / 4 ), Math.floor( h / 3 ), z } );
			voxels.add( new double[] { Math.floor( 3 * w / 4 ), Math.floor( 2 * h / 3 ), z } );
		}

		return voxels;
	}

	/**
	 * The shift in x between raw planes that are {@code lag} planes apart: for d in [-range, range] the correlation of
	 * plane z with plane z + lag read d pixels to the left, {@code raw( x, y, z )} against
	 * {@code raw( x - d, y, z + lag )}, averaged over plane pairs in the middle of the stack. A structure at the true
	 * position X is at x = X - shear * z in plane z, so the best d is lag times the shear. (What the planes correlate
	 * best at also depends on the specimen and on the axis of the point spread function; the sign is what this shows.)
	 *
	 * @return best d, the same interpolated (parabola through its neighbours), the correlation at the best d, at 0 and
	 * 		at minus the best d, the number of plane pairs
	 */
	static double[] planeShift( final Img< UnsignedShortType > stack, final int lag, final int range )
	{
		final int w = ( int ) stack.dimension( 0 ), h = ( int ) stack.dimension( 1 ), depth = ( int ) stack.dimension( 2 );
		final int[] planes = new int[] { depth / 4, depth / 2 - 1, depth / 2, 3 * depth / 4 };

		final double[] correlation = new double[ 2 * range + 1 ];

		for ( final int z : planes )
		{
			final int[] a = plane( stack, z ), b = plane( stack, z + lag );

			IntStream.rangeClosed( -range, range ).parallel().forEach( d -> {
				double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0;
				long n = 0;

				// the same pixels of plane z for every d
				for ( int y = 0; y < h; y += 2 )
					for ( int x = range; x < w - range; ++x )
					{
						final double va = a[ y * w + x ], vb = b[ y * w + x - d ];

						sa += va;
						sb += vb;
						saa += va * va;
						sbb += vb * vb;
						sab += va * vb;
						++n;
					}

				synchronized ( correlation )
				{
					correlation[ d + range ] += pearson( n, sa, sb, saa, sbb, sab ) / planes.length;
				}
			} );
		}

		int best = 0;

		for ( int i = 0; i < correlation.length; ++i )
			if ( correlation[ i ] > correlation[ best ] )
				best = i;

		double interpolated = best - range;

		if ( best > 0 && best < correlation.length - 1 )
			interpolated += parabola( correlation[ best - 1 ], correlation[ best ], correlation[ best + 1 ] );

		return new double[] { best - range, interpolated, correlation[ best ], correlation[ range ], correlation[ 2 * range - best ], planes.length };
	}

	static int[] plane( final Img< UnsignedShortType > stack, final int z )
	{
		final int[] values = new int[ ( int ) ( stack.dimension( 0 ) * stack.dimension( 1 ) ) ];
		final Cursor< UnsignedShortType > c = Views.flatIterable( Views.hyperSlice( stack, 2, z ) ).cursor();

		for ( int i = 0; i < values.length; ++i )
			values[ i ] = c.next().get();

		return values;
	}

	/** the offset of the extremum of the parabola through three equally spaced values, relative to the middle one */
	static double parabola( final double left, final double middle, final double right )
	{
		final double curvature = left - 2 * middle + right;

		return curvature == 0 ? 0 : 0.5 * ( left - right ) / curvature;
	}

	static double pearson( final double n, final double sa, final double sb, final double saa, final double sbb, final double sab )
	{
		final double va = saa - sa * sa / n, vb = sbb - sb * sb / n;

		return va <= 0 || vb <= 0 ? 0 : ( sab - sa * sb / n ) / Math.sqrt( va * vb );
	}

	/**
	 * The image the loader of the project serves at full resolution against the raw stack: every raw voxel must be at
	 * canvas x + n * z (n = the nominal shear rounded half away from zero, no ShearGeometry involved), and the canvas
	 * must be 0 beside the footprint.
	 */
	@SuppressWarnings( "unchecked" )
	static void loaderCheck( final SpimData2 data, final int v, final Img< UnsignedShortType > stack, final long[] size )
	{
		final RandomAccessibleInterval< UnsignedShortType > image = ( RandomAccessibleInterval< UnsignedShortType > ) data.getSequenceDescription().getImgLoader().getSetupImgLoader( v ).getImage( 0 );
		final long n = roundHalfAwayFromZero( SHEAR_X[ v ] );
		final long[] expectedSize = new long[] { size[ 0 ] + Math.abs( n ) * ( size[ 2 ] - 1 ), size[ 1 ], size[ 2 ] };

		if ( !Arrays.equals( expectedSize, image.dimensionsAsLongArray() ) )
			throw new IllegalStateException( "the image of the loader has the size " + Arrays.toString( image.dimensionsAsLongArray() ) + ", expected was " + Arrays.toString( expectedSize ) );

		final RandomAccess< UnsignedShortType > canvas = image.randomAccess();
		final RandomAccess< UnsignedShortType > raw = stack.randomAccess();
		final Random rnd = new Random( 17 + v );

		int compared = 0, different = 0, zeroRaw = 0, padding = 0, paddingNotZero = 0;

		for ( int i = 0; i < 20000; ++i )
		{
			final long x = rnd.nextInt( ( int ) size[ 0 ] ), y = rnd.nextInt( ( int ) size[ 1 ] ), z = rnd.nextInt( ( int ) size[ 2 ] );

			raw.setPosition( new long[] { x, y, z } );
			canvas.setPosition( new long[] { x + n * z, y, z } );

			++compared;

			if ( raw.get().get() != canvas.get().get() )
				++different;

			if ( raw.get().get() == 0 )
				++zeroRaw;

			// beside the footprint, on either side of the raw plane
			if ( n != 0 )
			{
				final long left = n * z, right = expectedSize[ 0 ] - size[ 0 ] - n * z;
				final long cx = rnd.nextBoolean() && left > 0 || right == 0 ? rnd.nextInt( ( int ) Math.max( 1, left ) ) : n * z + size[ 0 ] + rnd.nextInt( ( int ) Math.max( 1, right ) );

				if ( cx < n * z || cx >= n * z + size[ 0 ] )
				{
					canvas.setPosition( new long[] { cx, y, z } );
					++padding;

					if ( canvas.get().get() != 0 )
						++paddingNotZero;
				}
			}
		}

		log( "(b) loader at full resolution, image " + Arrays.toString( image.dimensionsAsLongArray() ) + ": " + compared + " random raw voxels read at canvas (x + " + n + " z, y, z): " + different + " differ (" + zeroRaw + " of the raw values are 0); " +
				padding + " canvas pixels beside the footprint: " + paddingNotZero + " are not 0" );

		// the coarser levels against the levels of the container below the loader, and the volatile images BigDataViewer shows
		if ( !( data.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader ) )
			return;

		final ShearViewerSetupImgLoader< UnsignedShortType, ? > sl = ( ShearViewerSetupImgLoader< UnsignedShortType, ? > ) ( ( ShearViewerImgLoader ) data.getSequenceDescription().getImgLoader() ).getSetupImgLoader( v );
		final StringBuilder line = new StringBuilder();

		for ( int level = 1; level < sl.numMipmapLevels(); ++level )
		{
			final RandomAccessibleInterval< UnsignedShortType > canvasLevel = sl.getImage( 0, level );
			final RandomAccessibleInterval< UnsignedShortType > rawLevel = sl.getUnderlyingSetupImgLoader().getImage( 0, sl.getUnderlyingLevel( level ) );
			final long nL = roundHalfAwayFromZero( SHEAR_X[ v ] * sl.getMipmapResolutions()[ level ][ 2 ] / sl.getMipmapResolutions()[ level ][ 0 ] );

			final RandomAccess< UnsignedShortType > c = canvasLevel.randomAccess(), r = rawLevel.randomAccess();
			int differ = 0;

			for ( int i = 0; i < 5000; ++i )
			{
				final long x = rnd.nextInt( ( int ) rawLevel.dimension( 0 ) ), y = rnd.nextInt( ( int ) rawLevel.dimension( 1 ) ), z = rnd.nextInt( ( int ) rawLevel.dimension( 2 ) );

				r.setPosition( new long[] { x, y, z } );
				c.setPosition( new long[] { x + nL * z, y, z } );

				if ( r.get().get() != c.get().get() )
					++differ;
			}

			final boolean volatileSize = Arrays.equals( sl.getVolatileImage( 0, level ).dimensionsAsLongArray(), canvasLevel.dimensionsAsLongArray() );

			line.append( " level " + level + " (integer shear " + nL + ", canvas " + Arrays.toString( canvasLevel.dimensionsAsLongArray() ) + "): " + differ + " of 5000 differ" + ( volatileSize ? "" : ", the VOLATILE IMAGE HAS ANOTHER SIZE" ) + ";" );
		}

		log( "    coarser levels, raw level voxels read at canvas (x + n z, y, z) of the level:" + line );
	}

	/**
	 * The level transforms of the loader: the centre of pixel p of the raw level L is at the raw position
	 * {@code f * p + (f - 1) / 2}; its calibrated position through the canvas of the level and the level transform
	 * must be the calibrated (deskewed, scaled) position of that raw position.
	 */
	static void levelCheck( final SpimData2 data, final int v, final AffineTransform3D calibration, final double minResolution )
	{
		if ( !( data.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader ) )
			return;

		final ShearViewerSetupImgLoader< ?, ? > sl = ( ( ShearViewerImgLoader ) data.getSequenceDescription().getImgLoader() ).getSetupImgLoader( v );
		final double[][] factors = sl.getMipmapResolutions();
		final AffineTransform3D[] transforms = sl.getMipmapTransforms();

		final double fx = PIXEL[ v ][ 0 ] / minResolution, fy = PIXEL[ v ][ 1 ] / minResolution, fz = PLANE_SPACING[ v ] / minResolution;
		final StringBuilder line = new StringBuilder();
		double worst = 0;

		for ( int level = 0; level < factors.length; ++level )
		{
			final long[] canvasSize = sl.getImageSize( 0, level ).dimensionsAsLongArray();
			final long[] rawSize = sl.isSheared() ? sl.getLevelGeometry( level ).rawSize() : canvasSize;
			final long n = sl.isSheared() ? sl.getLevelGeometry( level ).integerShear( 0 ) : 0;

			// what the integer shear of the level has to be
			final long expectedN = roundHalfAwayFromZero( SHEAR_X[ v ] * factors[ level ][ 2 ] / factors[ level ][ 0 ] );

			if ( n != expectedN )
				throw new IllegalStateException( "level " + level + ": integer shear " + n + ", expected " + expectedN );

			double levelWorst = 0;

			for ( final double[] p : testVoxels( rawSize ) )
			{
				// canvas of the level -> canvas of level 0 -> calibrated space
				final double[] c = new double[] { p[ 0 ] + n * p[ 2 ], p[ 1 ], p[ 2 ] }, c0 = new double[ 3 ], q = new double[ 3 ];
				transforms[ level ].apply( c, c0 );
				calibration.apply( c0, q );

				// the raw position of the centre of the level pixel, deskewed and scaled
				final double x = factors[ level ][ 0 ] * p[ 0 ] + ( factors[ level ][ 0 ] - 1 ) / 2;
				final double y = factors[ level ][ 1 ] * p[ 1 ] + ( factors[ level ][ 1 ] - 1 ) / 2;
				final double z = factors[ level ][ 2 ] * p[ 2 ] + ( factors[ level ][ 2 ] - 1 ) / 2;

				levelWorst = Math.max( levelWorst, Math.abs( q[ 0 ] - fx * ( x + SHEAR_X[ v ] * z ) ) );
				levelWorst = Math.max( levelWorst, Math.abs( q[ 1 ] - fy * y ) );
				levelWorst = Math.max( levelWorst, Math.abs( q[ 2 ] - fz * z ) );
			}

			line.append( String.format( " %s n=%d %.1e", Arrays.toString( factors[ level ] ).replace( " ", "" ), n, levelWorst ) );
			worst = Math.max( worst, levelWorst );
		}

		log( "(d) level transforms: raw level pixel -> canvas of the level -> level transform -> calibration, against the deskewed and scaled centre of that pixel; largest error per level in calibrated px:" + line );
		log( String.format( "    largest over all %d levels: %.3e calibrated px", factors.length, worst ) );
	}

	/**
	 * Rotation, scaling and shear of the linear part L of a transform: L = R x S with a rotation R (times a mirror of
	 * z if the determinant is negative) and the symmetric stretch S, whose principal scalings are the singular values;
	 * and L = Q x U with U upper triangular, whose diagonal is the scaling of the axes and whose off-diagonal entries,
	 * divided by the diagonal, are the shears (the tangent of the shear angle; 0 for rotation x scaling).
	 */
	static String decomposition( final AffineTransform3D t )
	{
		final double[][] l = new double[ 3 ][ 3 ];

		for ( int r = 0; r < 3; ++r )
			for ( int c = 0; c < 3; ++c )
				l[ r ][ c ] = t.get( r, c );

		final Matrix m = new Matrix( l );
		final SingularValueDecomposition svd = m.svd();
		final double[] s = svd.getSingularValues();

		Matrix rotation = svd.getU().times( svd.getV().transpose() );
		final boolean mirror = rotation.det() < 0;

		if ( mirror )
			rotation = rotation.times( new Matrix( new double[][] { { 1, 0, 0 }, { 0, 1, 0 }, { 0, 0, -1 } } ) );

		double angle = Math.toDegrees( Math.acos( Math.max( -1, Math.min( 1, ( rotation.trace() - 1 ) / 2 ) ) ) );
		final double[] axis = new double[] { rotation.get( 2, 1 ) - rotation.get( 1, 2 ), rotation.get( 0, 2 ) - rotation.get( 2, 0 ), rotation.get( 1, 0 ) - rotation.get( 0, 1 ) };
		final double norm = Math.sqrt( axis[ 0 ] * axis[ 0 ] + axis[ 1 ] * axis[ 1 ] + axis[ 2 ] * axis[ 2 ] );

		if ( norm > 1e-12 )
		{
			int largest = 0;

			for ( int d = 1; d < 3; ++d )
				if ( Math.abs( axis[ d ] ) > Math.abs( axis[ largest ] ) )
					largest = d;

			// the axis with its largest component positive
			final double sign = axis[ largest ] < 0 ? -1 : 1;
			angle *= sign;

			for ( int d = 0; d < 3; ++d )
				axis[ d ] *= sign / norm;
		}

		// Gram-Schmidt on the columns: L = Q x U
		final double[][] a = new double[ 3 ][ 3 ];

		for ( int c = 0; c < 3; ++c )
			for ( int r = 0; r < 3; ++r )
				a[ c ][ r ] = l[ r ][ c ];

		final double u00 = norm( a[ 0 ] );
		final double[] q0 = scale( a[ 0 ], 1 / u00 );
		final double u01 = dot( q0, a[ 1 ] );
		final double[] b1 = subtract( a[ 1 ], scale( q0, u01 ) );
		final double u11 = norm( b1 );
		final double[] q1 = scale( b1, 1 / u11 );
		final double u02 = dot( q0, a[ 2 ] ), u12 = dot( q1, a[ 2 ] );
		final double u22 = norm( subtract( subtract( a[ 2 ], scale( q0, u02 ) ), scale( q1, u12 ) ) );

		return String.format( "det %.5f, rotation %.3f deg about (%.3f, %.3f, %.3f)%s, principal scalings %.5f %.5f %.5f, axis scalings %.5f %.5f %.5f, shear xy %.5f xz %.5f yz %.5f",
				m.det(), angle, axis[ 0 ], axis[ 1 ], axis[ 2 ], mirror ? " after a mirror of z" : "", s[ 0 ], s[ 1 ], s[ 2 ], u00, u11, u22, u01 / u11, u02 / u22, u12 / u22 );
	}

	static double norm( final double[] a ) { return Math.sqrt( dot( a, a ) ); }
	static double dot( final double[] a, final double[] b ) { return a[ 0 ] * b[ 0 ] + a[ 1 ] * b[ 1 ] + a[ 2 ] * b[ 2 ]; }
	static double[] scale( final double[] a, final double s ) { return new double[] { a[ 0 ] * s, a[ 1 ] * s, a[ 2 ] * s }; }
	static double[] subtract( final double[] a, final double[] b ) { return new double[] { a[ 0 ] - b[ 0 ], a[ 1 ] - b[ 1 ], a[ 2 ] - b[ 2 ] }; }

	static double maxDifference( final AffineTransform3D a, final AffineTransform3D b )
	{
		return Math.max( maxLinearDifference( a, b ), maxTranslationDifference( a, b ) );
	}

	static double maxLinearDifference( final AffineTransform3D a, final AffineTransform3D b )
	{
		double max = 0;

		for ( int r = 0; r < 3; ++r )
			for ( int c = 0; c < 3; ++c )
				max = Math.max( max, Math.abs( a.get( r, c ) - b.get( r, c ) ) );

		return max;
	}

	static double maxTranslationDifference( final AffineTransform3D a, final AffineTransform3D b )
	{
		double max = 0;

		for ( int r = 0; r < 3; ++r )
			max = Math.max( max, Math.abs( a.get( r, 3 ) - b.get( r, 3 ) ) );

		return max;
	}

	/** the bounding box of a box [0, size - 1] under a transform */
	static String boundingBox( final AffineTransform3D t, final long[] size )
	{
		final double[] min = new double[] { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE }, max = new double[] { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
		final double[] w = new double[ 3 ];

		for ( final double[] corner : testVoxels( size ).subList( 0, 8 ) )
		{
			t.apply( corner, w );

			for ( int d = 0; d < 3; ++d )
			{
				min[ d ] = Math.min( min[ d ], w[ d ] );
				max[ d ] = Math.max( max[ d ], w[ d ] );
			}
		}

		return String.format( "[%.1f, %.1f, %.1f] .. [%.1f, %.1f, %.1f]", min[ 0 ], min[ 1 ], min[ 2 ], max[ 0 ], max[ 1 ], max[ 2 ] );
	}

	static double maxCornerDistance( final AffineTransform3D a, final AffineTransform3D b, final long[] size )
	{
		return maxDistance( a, b, testVoxels( size ).subList( 0, 8 ) );
	}

	static double maxDistance( final AffineTransform3D a, final AffineTransform3D b, final List< double[] > points )
	{
		double max = 0;
		final double[] pa = new double[ 3 ], pb = new double[ 3 ];

		for ( final double[] p : points )
		{
			a.apply( p, pa );
			b.apply( p, pb );

			max = Math.max( max, Math.sqrt( ( pa[ 0 ] - pb[ 0 ] ) * ( pa[ 0 ] - pb[ 0 ] ) + ( pa[ 1 ] - pb[ 1 ] ) * ( pa[ 1 ] - pb[ 1 ] ) + ( pa[ 2 ] - pb[ 2 ] ) * ( pa[ 2 ] - pb[ 2 ] ) ) );
		}

		return max;
	}

	// ------------------------------------------------------------------------------------------------------------------
	// 4: fusion
	// ------------------------------------------------------------------------------------------------------------------

	/** the project in the reference alignment, as the geometry step saved it */
	static SpimData2 loadAligned( final File project ) throws Exception
	{
		final SpimData2 data = new XmlIoSpimData2().load( new File( project, "dataset.xml" ).toURI() );

		for ( final ViewId view : VIEW_IDS )
			if ( !data.getViewRegistrations().getViewRegistration( view ).getTransformList().get( 0 ).getName().equals( REFERENCE_NAME ) )
				throw new IllegalStateException( "the project is not in the reference alignment yet, run the step 'geometry' first" );

		return data;
	}

	static void fusion( final File rawFolder, final File referenceFolder, final File project, final File folder, final int[] downsamplings, final long[] crop, final int extentDownsampling ) throws Exception
	{
		final SpimData2 data = loadAligned( project );
		final SpimData2 old = new XmlIoSpimData2().load( new File( referenceFolder, "dataset.xml" ).toURI() );

		log( "old project: image loader " + old.getSequenceDescription().getImgLoader().getClass().getName() + ", views " + old.getSequenceDescription().getViewDescriptions().keySet().stream().map( v -> "(" + v.getTimePointId() + "," + v.getViewSetupId() + ")" ).sorted().collect( Collectors.joining( " " ) ) );

		// the region: the bounding box of the old project (it is the volume of View_C), in world pixels
		Interval world = null;

		for ( final BoundingBox box : old.getBoundingBoxes().getBoundingBoxes() )
			if ( world == null )
			{
				world = new FinalInterval( box );
				log( "region to fuse: the bounding box '" + box.getTitle() + "' of the old project, " + interval( world ) + " world px" );
			}

		if ( world == null )
		{
			final long[] size = old.getSequenceDescription().getViewSetups().get( 2 ).getSize().dimensionsAsLongArray();
			final double z = old.getViewRegistrations().getViewRegistration( VIEW_IDS[ 2 ] ).getTransformList().get( 1 ).asAffine3D().get( 2, 2 );

			world = new FinalInterval( new long[] { 0, 0, 0 }, new long[] { size[ 0 ] - 1, size[ 1 ] - 1, Math.round( ( size[ 2 ] - 1 ) * z ) } );
			log( "region to fuse: the volume of View_C in the old project, " + interval( world ) + " world px" );
		}

		folder.mkdirs();

		final ArrayList< String > summary = new ArrayList<>();
		summary.add( "what\tdownsampling\tsize\tpearson\tmeanAbsDiff/range\tmeanAbsDiff/robustRange\tbothHaveData\tonlyNew(fractionOfUnion)\tonlyOld(fractionOfUnion)\tbestShift(px)\tbestShift(worldPx)\tsubpixelShift(worldPx)\tpearsonAtBestShift\tpearsonAtZeroShift(sampled)\tslopeNewVsOld" );

		final double worldPixel = old.getSequenceDescription().getViewSetups().get( 0 ).getVoxelSize().dimension( 0 );

		// every view alone and all together
		final ArrayList< List< ViewId > > sets = new ArrayList<>();
		final ArrayList< String > names = new ArrayList<>();

		for ( int v = 0; v < VIEW.length; ++v )
		{
			sets.add( Collections.singletonList( VIEW_IDS[ v ] ) );
			names.add( VIEW[ v ] );
		}

		sets.add( Arrays.asList( VIEW_IDS ) );
		names.add( "all" );

		for ( final int ds : downsamplings )
			fuseAndCompare( data, old, world, ds, new File( folder, "ds" + ds ), "whole region", worldPixel, summary, sets, names, null );

		if ( crop.length == 3 && crop[ 0 ] > 0 )
		{
			// full resolution, a box in the middle of the region
			final long[] min = new long[ 3 ], max = new long[ 3 ];

			for ( int d = 0; d < 3; ++d )
			{
				min[ d ] = ( world.min( d ) + world.max( d ) ) / 2 - crop[ d ] / 2;
				max[ d ] = min[ d ] + crop[ d ] - 1;
			}

			final Interval cropped = new FinalInterval( min, max );

			fuseAndCompare( data, old, cropped, 1, new File( folder, "crop_ds1" ), "crop", worldPixel, summary, sets, names, null );
			sensitivity( data, old, cropped );
		}

		if ( extentDownsampling > 0 )
		{
			// the region above lies inside the sheared views; their slanted faces only show when a whole view is fused
			final TiffStacks raw = new TiffStacks( rawFolder );

			for ( int v = 0; v < VIEW.length; ++v )
			{
				final ShearGeometry g = ShearGeometry.of( data.getSequenceDescription().getViewSetups().get( v ) );

				if ( g == null )
					continue;

				final ViewRegistration registration = data.getViewRegistrations().getViewRegistration( VIEW_IDS[ v ] );
				registration.updateModel();

				final AffineTransform3D rawToWorld = registration.getModel().copy();
				rawToWorld.concatenate( g.level0().rawToCanvas() );

				final long[] min = new long[] { Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE }, max = new long[] { Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE };
				final double[] w = new double[ 3 ];

				for ( final double[] corner : testVoxels( g.rawSize() ).subList( 0, 8 ) )
				{
					rawToWorld.apply( corner, w );

					for ( int d = 0; d < 3; ++d )
					{
						min[ d ] = Math.min( min[ d ], ( long ) Math.floor( w[ d ] ) - 2 * extentDownsampling );
						max[ d ] = Math.max( max[ d ], ( long ) Math.ceil( w[ d ] ) + 2 * extentDownsampling );
					}
				}

				// the smallest value of the raw stack: an interpolated pixel below it has read padding
				int rawMin = Integer.MAX_VALUE;

				for ( final UnsignedShortType t : raw.stack( v ) )
					rawMin = Math.min( rawMin, t.get() );

				log( "" );
				log( "the whole of View_" + VIEW[ v ] + ": the bounding box of its raw stack in the world, " + interval( new FinalInterval( min, max ) ) + "; the smallest value of the raw stack is " + rawMin );

				fuseAndCompare( data, old, new FinalInterval( min, max ), extentDownsampling, new File( folder, "extent_" + VIEW[ v ] + "_ds" + extentDownsampling ), "whole view", worldPixel, summary,
						Collections.singletonList( Collections.singletonList( VIEW_IDS[ v ] ) ), Collections.singletonList( VIEW[ v ] ), new double[] { rawMin } );
			}
		}

		Files.write( new File( folder, "summary.tsv" ).toPath(), summary, StandardCharsets.UTF_8 );

		log( "" );
		log( "fused volumes, projections and summary.tsv are in " + folder );
	}

	/**
	 * @param rawMin - per set of views the smallest value of the raw data, or null: fused pixels with data below it have
	 * 		interpolated padding (zeros) into the data
	 */
	static void fuseAndCompare(
			final SpimData2 data, final SpimData2 old, final Interval world, final int ds, final File folder, final String what, final double worldPixel, final List< String > summary,
			final List< List< ViewId > > sets, final List< String > names, final double[] rawMin ) throws Exception
	{
		folder.mkdirs();

		final Interval box = FusionTools.createDownsampledBoundingBox( world, ds ).getA();
		final int[] dim = new int[] { ( int ) box.dimension( 0 ), ( int ) box.dimension( 1 ), ( int ) box.dimension( 2 ) };

		log( "" );
		log( "---- " + what + " " + interval( world ) + " at downsampling " + ds + ": fused box " + interval( box ) + ", " + dim[ 0 ] + " x " + dim[ 1 ] + " x " + dim[ 2 ] + " px, plain average, linear interpolation ----" );

		for ( int i = 0; i < sets.size(); ++i )
		{
			final long t0 = System.currentTimeMillis();
			final float[] fusedNew = fuse( data, sets.get( i ), null, box, ds, "new " + names.get( i ) );
			final long t1 = System.currentTimeMillis();
			final float[] fusedOld = fuse( old, sets.get( i ), null, box, ds, "old " + names.get( i ) );
			final long t2 = System.currentTimeMillis();

			log( String.format( "%s, ds %d: fused new in %.1f s, old in %.1f s", names.get( i ), ds, ( t1 - t0 ) / 1000.0, ( t2 - t1 ) / 1000.0 ) );

			final Comparison c = report( fusedNew, fusedOld, dim, ds );

			summary.add( String.format( "%s, %s\t%d\t%dx%dx%d\t%.5f\t%.5f\t%.5f\t%d\t%d (%.4f)\t%d (%.4f)\t%d,%d,%d\t%d,%d,%d\t%.2f,%.2f,%.2f\t%.5f\t%.5f\t%.4f",
					names.get( i ), what, ds, dim[ 0 ], dim[ 1 ], dim[ 2 ], c.pearson, c.meanAbsDifference / ( c.max - c.min ), c.meanAbsDifference / ( c.high - c.low ), c.both,
					c.onlyNew, c.onlyNew / ( double ) c.union(), c.onlyOld, c.onlyOld / ( double ) c.union(), c.shift.d[ 0 ], c.shift.d[ 1 ], c.shift.d[ 2 ], c.shift.d[ 0 ] * ds, c.shift.d[ 1 ] * ds, c.shift.d[ 2 ] * ds,
					c.shift.subpixel[ 0 ] * ds, c.shift.subpixel[ 1 ] * ds, c.shift.subpixel[ 2 ] * ds, c.shift.best, c.shift.atZero, c.slope ) );

			if ( rawMin != null )
			{
				// (half a grey value of room for the rounding of the old pipeline's 16-bit images)
				final double threshold = rawMin[ i ] - 0.5;
				long darkNew = 0, darkOld = 0, dataNew = 0, dataOld = 0;

				for ( int j = 0; j < fusedNew.length; ++j )
				{
					if ( fusedNew[ j ] > 0 )
					{
						++dataNew;

						if ( fusedNew[ j ] < threshold )
							++darkNew;
					}

					if ( fusedOld[ j ] > 0 )
					{
						++dataOld;

						if ( fusedOld[ j ] < threshold )
							++darkOld;
					}
				}

				log( String.format( "  pixels with data that are darker than the darkest raw pixel (%.0f), i.e. that were interpolated with padding: new %d of %d (%.5f), old %d of %d (%.5f)",
						rawMin[ i ], darkNew, dataNew, darkNew / ( double ) Math.max( 1, dataNew ), darkOld, dataOld, darkOld / ( double ) Math.max( 1, dataOld ) ) );
			}

			saveTiff( fusedNew, dim, new File( folder, "new_" + names.get( i ) + ".tif" ), worldPixel * ds );
			saveTiff( fusedOld, dim, new File( folder, "old_" + names.get( i ) + ".tif" ), worldPixel * ds );

			saveProjections( fusedNew, fusedOld, dim, folder, names.get( i ) );
		}
	}

	/** compares two fused volumes of the same box and logs what was found */
	static Comparison report( final float[] fusedNew, final float[] fusedOld, final int[] dim, final int ds )
	{
		final Comparison c = compare( fusedNew, fusedOld, dim );

		// every third pixel: a stride of two would always hit the same phase of an image that was upsampled by two
		final Shift shift = c.shift = bestShift( fusedNew, fusedOld, dim, 3, dim[ 0 ] > 200 ? 3 : 1 );

		log( String.format( "  pixels with data: both %d, only new %d (%.4f of the union), only old %d (%.4f of the union)", c.both, c.onlyNew, c.onlyNew / ( double ) c.union(), c.onlyOld, c.onlyOld / ( double ) c.union() ) );
		log( String.format( "  where both have data: Pearson correlation %.5f, mean |new - old| = %.3f = %.5f of the intensity range of the old volume there (%.1f .. %.1f), %.5f of its 0.1%% .. 99.9%% range (%.1f .. %.1f); mean new %.2f, mean old %.2f, slope new against old %.4f",
				c.pearson, c.meanAbsDifference, c.meanAbsDifference / ( c.max - c.min ), c.min, c.max, c.meanAbsDifference / ( c.high - c.low ), c.low, c.high, c.meanNew, c.meanOld, c.slope ) );
		log( String.format( "  best integer translation (new( p ) against old( p + d ), d within +-3 px, every %s pixel): d = (%d, %d, %d) fused px = (%d, %d, %d) world px; interpolated (%.3f, %.3f, %.3f) fused px = (%.2f, %.2f, %.2f) world px; correlation %.5f there, %.5f at d = 0",
				shift.stride == 1 ? "" : "third", shift.d[ 0 ], shift.d[ 1 ], shift.d[ 2 ], shift.d[ 0 ] * ds, shift.d[ 1 ] * ds, shift.d[ 2 ] * ds,
				shift.subpixel[ 0 ], shift.subpixel[ 1 ], shift.subpixel[ 2 ], shift.subpixel[ 0 ] * ds, shift.subpixel[ 1 ] * ds, shift.subpixel[ 2 ] * ds, shift.best, shift.atZero ) );

		return c;
	}

	/**
	 * What the comparison of the fused volumes makes of a wrong geometry: View_A alone at full resolution over the crop,
	 * old project against the new one with (1) the leftover shear taken out of its calibration, (2) a leftover that is
	 * wrong by 0.01 px per plane, (3) the whole view moved by one world pixel in x.
	 */
	static void sensitivity( final SpimData2 data, final SpimData2 old, final Interval world ) throws Exception
	{
		final ViewId view = VIEW_IDS[ 0 ];
		final List< ViewId > views = Collections.singletonList( view );
		final int[] dim = new int[] { ( int ) world.dimension( 0 ), ( int ) world.dimension( 1 ), ( int ) world.dimension( 2 ) };

		final List< ViewTransform > list = data.getViewRegistrations().getViewRegistration( view ).getTransformList();

		if ( list.size() != 2 )
			throw new IllegalStateException( "expected the reference alignment and the calibration" );

		final AffineTransform3D t = affine( list.get( 0 ) ), calibration = affine( list.get( 1 ) );

		log( "" );
		log( "---- what the comparison makes of a wrong geometry: View_A alone, crop " + interval( world ) + " at full resolution ----" );

		final float[] fusedOld = fuse( old, views, null, world, 1, "old A" );

		final String[] names = {
				"the leftover shear (" + calibration.get( 0, 2 ) / calibration.get( 0, 0 ) + " px per plane) taken out of the calibration",
				"a leftover shear that is wrong by +0.01 px per plane",
				"the view moved by +1 world px in x" };

		for ( int i = 0; i < names.length; ++i )
		{
			final AffineTransform3D c = calibration.copy(), model = new AffineTransform3D();

			if ( i == 0 )
				c.set( 0, 0, 2 );
			else if ( i == 1 )
				c.set( calibration.get( 0, 2 ) + 0.01 * calibration.get( 0, 0 ), 0, 2 );
			else
				model.translate( 1, 0, 0 );

			model.concatenate( t );
			model.concatenate( c );

			final HashMap< ViewId, AffineTransform3D > models = new HashMap<>();
			models.put( view, model );

			log( names[ i ] + ":" );
			report( fuse( data, views, models, world, 1, "new A" ), fusedOld, dim, 1 );
		}
	}

	/**
	 * Fuses views of a project over a box (of the downsampled world) with the block-based affine fusion, plain average.
	 *
	 * @param models - the registrations of the views (image of the view to world, at full resolution), null = those of the project
	 */
	static float[] fuse( final SpimData2 data, final List< ViewId > views, final Map< ViewId, AffineTransform3D > models, final Interval box, final int ds, final String what ) throws Exception
	{
		final HashMap< ViewId, AffineTransform3D > registrations = models == null
				? TransformVirtual.adjustAllTransforms( views, data.getViewRegistrations().getViewRegistrations(), Double.NaN, ds == 1 ? Double.NaN : ds )
				: TransformVirtual.adjustAllTransforms( models, Double.NaN, ds == 1 ? Double.NaN : ds );

		// which level the fusion reads for every view
		for ( final ViewId view : views )
		{
			final double[] factors = new double[ 3 ];
			final RandomAccessibleInterval< ? > img = DownsampleTools.openDownsampled( data.getSequenceDescription().getImgLoader(), view, registrations.get( view ).copy(), factors );

			log( "  " + what + ": view setup " + view.getViewSetupId() + " is read at the level " + Arrays.toString( factors ) + ", image " + Arrays.toString( img.dimensionsAsLongArray() ) );
		}

		final BlockSupplier< FloatType > blocks = BlkAffineFusion.init(
				null,
				data.getSequenceDescription().getImgLoader(),
				views,
				registrations,
				data.getSequenceDescription().getViewDescriptions(),
				FusionType.AVG,
				Double.NaN,
				1,
				null,
				box,
				new FloatType(),
				new int[] { 128, 128, 64 } ).threadSafe();

		final int w = ( int ) box.dimension( 0 ), h = ( int ) box.dimension( 1 ), depth = ( int ) box.dimension( 2 );
		final float[] fused = new float[ w * h * depth ];

		final int[] blockSize = new int[] { 128, 128, 64 };
		final ArrayList< Callable< Void > > tasks = new ArrayList<>();

		for ( int z = 0; z < depth; z += blockSize[ 2 ] )
			for ( int y = 0; y < h; y += blockSize[ 1 ] )
				for ( int x = 0; x < w; x += blockSize[ 0 ] )
				{
					final int x0 = x, y0 = y, z0 = z;
					final int bw = Math.min( blockSize[ 0 ], w - x ), bh = Math.min( blockSize[ 1 ], h - y ), bd = Math.min( blockSize[ 2 ], depth - z );

					tasks.add( () -> {
						final float[] block = new float[ bw * bh * bd ];
						blocks.copy( new FinalInterval( new long[] { x0, y0, z0 }, new long[] { x0 + bw - 1, y0 + bh - 1, z0 + bd - 1 } ), block );

						for ( int bz = 0; bz < bd; ++bz )
							for ( int by = 0; by < bh; ++by )
								System.arraycopy( block, ( bz * bh + by ) * bw, fused, ( ( z0 + bz ) * h + y0 + by ) * w + x0, bw );

						return null;
					} );
				}

		final ExecutorService service = Executors.newFixedThreadPool( Math.max( 1, Runtime.getRuntime().availableProcessors() - 1 ) );

		try
		{
			for ( final Future< Void > f : service.invokeAll( tasks ) )
				f.get();
		}
		finally
		{
			service.shutdown();
		}

		return fused;
	}

	static class Comparison
	{
		long both, onlyNew, onlyOld;
		double pearson, meanAbsDifference, min, max, low, high, meanNew, meanOld, slope;
		Shift shift;

		long union() { return Math.max( 1, both + onlyNew + onlyOld ); }
	}

	/** a pixel has data where it is above 0 (the camera offset keeps real data above 0, padding and "no view" are 0) */
	static Comparison compare( final float[] fusedNew, final float[] fusedOld, final int[] dim )
	{
		final Comparison c = new Comparison();

		double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0, sd = 0;
		double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;

		final ArrayList< Float > sample = new ArrayList<>();
		final int every = Math.max( 1, fusedNew.length / 2000000 );

		for ( int i = 0; i < fusedNew.length; ++i )
		{
			final float a = fusedNew[ i ], b = fusedOld[ i ];

			if ( a > 0 && b > 0 )
			{
				++c.both;
				sa += a;
				sb += b;
				saa += ( double ) a * a;
				sbb += ( double ) b * b;
				sab += ( double ) a * b;
				sd += Math.abs( a - b );
				min = Math.min( min, b );
				max = Math.max( max, b );

				if ( i % every == 0 )
					sample.add( b );
			}
			else if ( a > 0 )
				++c.onlyNew;
			else if ( b > 0 )
				++c.onlyOld;
		}

		if ( c.both == 0 )
			return c;

		final double n = c.both;

		c.pearson = pearson( n, sa, sb, saa, sbb, sab );
		c.meanAbsDifference = sd / n;
		c.min = min;
		c.max = max;
		c.meanNew = sa / n;
		c.meanOld = sb / n;
		c.slope = ( sab - sa * sb / n ) / ( sbb - sb * sb / n );

		Collections.sort( sample );
		c.low = sample.get( ( int ) ( 0.001 * ( sample.size() - 1 ) ) );
		c.high = sample.get( ( int ) ( 0.999 * ( sample.size() - 1 ) ) );

		return c;
	}

	static class Shift
	{
		int[] d = new int[ 3 ];
		double[] subpixel = new double[ 3 ];
		double best, atZero;
		int stride;
	}

	/**
	 * The integer translation d within +-range that maximizes the correlation of new( p ) with old( p + d ) over the
	 * pixels p (every stride-th in each dimension) where both have data, and its interpolation per axis.
	 */
	static Shift bestShift( final float[] fusedNew, final float[] fusedOld, final int[] dim, final int range, final int stride )
	{
		final int side = 2 * range + 1;
		final double[] correlation = new double[ side * side * side ];

		IntStream.range( 0, correlation.length ).parallel().forEach( index -> {
			final int dx = index % side - range, dy = ( index / side ) % side - range, dz = index / ( side * side ) - range;

			correlation[ index ] = correlation( fusedNew, fusedOld, dim, dx, dy, dz, range, stride );
		} );

		int bestIndex = 0;

		for ( int i = 0; i < correlation.length; ++i )
			if ( correlation[ i ] > correlation[ bestIndex ] )
				bestIndex = i;

		final Shift shift = new Shift();

		shift.stride = stride;
		shift.d = new int[] { bestIndex % side - range, ( bestIndex / side ) % side - range, bestIndex / ( side * side ) - range };
		shift.best = correlation[ bestIndex ];
		shift.atZero = correlation[ ( range * side + range ) * side + range ];

		final int[] step = new int[] { 1, side, side * side };

		for ( int d = 0; d < 3; ++d )
		{
			shift.subpixel[ d ] = shift.d[ d ];

			if ( Math.abs( shift.d[ d ] ) < range )
				shift.subpixel[ d ] += parabola( correlation[ bestIndex - step[ d ] ], correlation[ bestIndex ], correlation[ bestIndex + step[ d ] ] );
		}

		return shift;
	}

	static double correlation( final float[] fusedNew, final float[] fusedOld, final int[] dim, final int dx, final int dy, final int dz, final int margin, final int stride )
	{
		double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0;
		long n = 0;

		for ( int z = margin; z < dim[ 2 ] - margin; z += stride )
			for ( int y = margin; y < dim[ 1 ] - margin; y += stride )
			{
				final int row = ( z * dim[ 1 ] + y ) * dim[ 0 ];
				final int shifted = ( ( z + dz ) * dim[ 1 ] + y + dy ) * dim[ 0 ] + dx;

				for ( int x = margin; x < dim[ 0 ] - margin; x += stride )
				{
					final float a = fusedNew[ row + x ], b = fusedOld[ shifted + x ];

					if ( a > 0 && b > 0 )
					{
						sa += a;
						sb += b;
						saa += ( double ) a * a;
						sbb += ( double ) b * b;
						sab += ( double ) a * b;
						++n;
					}
				}
			}

		return n < 100 ? 0 : pearson( n, sa, sb, saa, sbb, sab );
	}

	static void saveTiff( final float[] data, final int[] dim, final File file, final double pixelSize )
	{
		final ImageStack stack = new ImageStack( dim[ 0 ], dim[ 1 ] );

		for ( int z = 0; z < dim[ 2 ]; ++z )
			stack.addSlice( new FloatProcessor( dim[ 0 ], dim[ 1 ], Arrays.copyOfRange( data, z * dim[ 0 ] * dim[ 1 ], ( z + 1 ) * dim[ 0 ] * dim[ 1 ] ) ) );

		final ImagePlus imp = new ImagePlus( file.getName(), stack );
		final Calibration calibration = imp.getCalibration();

		calibration.pixelWidth = calibration.pixelHeight = calibration.pixelDepth = pixelSize;
		calibration.setUnit( UNIT );

		if ( dim[ 2 ] > 1 )
			new FileSaver( imp ).saveAsTiffStack( file.getAbsolutePath() );
		else
			new FileSaver( imp ).saveAsTiff( file.getAbsolutePath() );
	}

	/**
	 * Maximum projections along z and along y of both volumes, each alone (grey) and as an overlay (new magenta, old
	 * green, so that equal volumes give grey); shown is the range from the 1st to the 99.8th percentile of the old
	 * projection (of its pixels with data).
	 */
	static void saveProjections( final float[] fusedNew, final float[] fusedOld, final int[] dim, final File folder, final String name ) throws IOException
	{
		for ( final int axis : new int[] { 2, 1 } )
		{
			final int w = dim[ 0 ], h = axis == 2 ? dim[ 1 ] : dim[ 2 ];
			final float[] a = projection( fusedNew, dim, axis ), b = projection( fusedOld, dim, axis );

			final float[] sorted = b.clone();
			Arrays.sort( sorted );

			int first = 0;

			while ( first < sorted.length - 1 && !( sorted[ first ] > 0 ) )
				++first;

			final double min = sorted[ first + ( int ) ( 0.01 * ( sorted.length - 1 - first ) ) ];
			final double max = Math.max( min + 1, sorted[ first + ( int ) ( 0.998 * ( sorted.length - 1 - first ) ) ] );

			final BufferedImage imageNew = new BufferedImage( w, h, BufferedImage.TYPE_INT_RGB );
			final BufferedImage imageOld = new BufferedImage( w, h, BufferedImage.TYPE_INT_RGB );
			final BufferedImage overlay = new BufferedImage( w, h, BufferedImage.TYPE_INT_RGB );

			for ( int y = 0; y < h; ++y )
				for ( int x = 0; x < w; ++x )
				{
					final int va = a[ y * w + x ] > 0 ? ( int ) Math.max( 0, Math.min( 255, 255 * ( a[ y * w + x ] - min ) / ( max - min ) ) ) : 0;
					final int vb = b[ y * w + x ] > 0 ? ( int ) Math.max( 0, Math.min( 255, 255 * ( b[ y * w + x ] - min ) / ( max - min ) ) ) : 0;

					imageNew.setRGB( x, y, va << 16 | va << 8 | va );
					imageOld.setRGB( x, y, vb << 16 | vb << 8 | vb );
					overlay.setRGB( x, y, va << 16 | vb << 8 | va );
				}

			final String suffix = axis == 2 ? "maxZ" : "maxY";

			ImageIO.write( imageNew, "png", new File( folder, name + "_" + suffix + "_new.png" ) );
			ImageIO.write( imageOld, "png", new File( folder, name + "_" + suffix + "_old.png" ) );
			ImageIO.write( overlay, "png", new File( folder, name + "_" + suffix + "_overlay_new-magenta_old-green.png" ) );
		}
	}

	static float[] projection( final float[] data, final int[] dim, final int axis )
	{
		final int w = dim[ 0 ], h = axis == 2 ? dim[ 1 ] : dim[ 2 ];
		final float[] projection = new float[ w * h ];

		for ( int z = 0; z < dim[ 2 ]; ++z )
			for ( int y = 0; y < dim[ 1 ]; ++y )
			{
				final int row = ( z * dim[ 1 ] + y ) * dim[ 0 ];
				final int target = ( axis == 2 ? y : z ) * w;

				for ( int x = 0; x < w; ++x )
					projection[ target + x ] = Math.max( projection[ target + x ], data[ row + x ] );
			}

		return projection;
	}

	// ------------------------------------------------------------------------------------------------------------------
	// 5: detection
	// ------------------------------------------------------------------------------------------------------------------

	static void detection( final File referenceFolder, final File project, final String label, final boolean savePoints ) throws Exception
	{
		final SpimData2 data = loadAligned( project );
		final SpimData2 old = new XmlIoSpimData2().load( new File( referenceFolder, "dataset.xml" ).toURI() );

		final ShearViewerImgLoader loader = ( ShearViewerImgLoader ) data.getSequenceDescription().getImgLoader();

		// label -> view -> points and parameters
		final HashMap< String, HashMap< ViewId, List< InterestPoint > > > detected = new HashMap<>();
		final HashMap< String, HashMap< ViewId, String > > parameters = new HashMap<>();

		for ( int v = 0; v < VIEW.length; ++v )
		{
			final ViewId view = VIEW_IDS[ v ];
			final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( v );
			final ShearGeometry g = ShearGeometry.of( setup );

			if ( g == null )
				continue;

			log( "" );
			log( "---- View_" + VIEW[ v ] + " ----" );

			final InterestPoints oldList = old.getViewInterestPoints().getViewInterestPointLists( view ).getInterestPointList( label );
			final StoredDetectionParameters stored = oldList == null ? null : StoredDetectionParameters.parse( oldList.getParameters() );

			if ( stored == null || stored.scaleSpace() || stored.downsampling() == null )
			{
				log( "the label '" + label + "' of the old project is no Difference-of-Gaussian detection for this view (" + ( oldList == null ? "no such label" : oldList.getParameters() ) + "), skipped" );
				continue;
			}

			log( "old project, label '" + label + "': " + oldList.getParameters() );

			// the pixel the old detection ran on, and the sigma in um
			final double[] oldVoxel = old.getSequenceDescription().getViewSetups().get( v ).getVoxelSize().dimensionsAsDoubleArray();
			final double oldPixel = oldVoxel[ 0 ] * stored.downsampling()[ 0 ];
			final double[] voxel = setup.getVoxelSize().dimensionsAsDoubleArray();
			final double fine = Math.min( voxel[ 0 ], voxel[ 1 ] );

			log( String.format( "  it ran on pixels of %.5f x %.5f x %.4f um (downsampling %s of %.8f um): sigma %.3f px = %.4f um laterally, %.3f planes in z (sigma x downsampling / anisotropy)",
					oldPixel, oldVoxel[ 1 ] * stored.downsampling()[ 1 ], oldVoxel[ 2 ] * stored.downsampling()[ 2 ], Arrays.toString( stored.downsampling() ), oldVoxel[ 0 ],
					stored.sigma(), stored.sigma() * oldPixel, stored.sigma() * stored.downsampling()[ 0 ] / stored.anisotropy() ) );

			// the levels of the new pyramid: the old pixel was square, the new one is not. Two choices, both within the skew
			// limit of the detection and without downsampling in z (the old detection kept all planes): the level whose
			// FINER lateral pixel is closest to the old pixel, and the one whose COARSER lateral pixel is.
			final ShearViewerSetupImgLoader< ?, ? > sl = loader.getSetupImgLoader( v );
			final double[][] factors = sl.getMipmapResolutions();

			int closestFiner = -1, closestCoarser = -1;

			for ( int level = 0; level < factors.length; ++level )
			{
				final double finer = Math.min( voxel[ 0 ] * factors[ level ][ 0 ], voxel[ 1 ] * factors[ level ][ 1 ] );
				final double coarser = Math.max( voxel[ 0 ] * factors[ level ][ 0 ], voxel[ 1 ] * factors[ level ][ 1 ] );
				final double skew = sl.getLevelGeometry( level ).skew( voxel );
				final boolean usable = factors[ level ][ 2 ] == 1 && skew <= DownsampleTools.defaultMaxDetectionSkew;

				log( String.format( "  level %s: lateral pixel %.4f x %.4f um (%.2f and %.2f x the old one), skew %.1f deg%s", Arrays.toString( factors[ level ] ), voxel[ 0 ] * factors[ level ][ 0 ], voxel[ 1 ] * factors[ level ][ 1 ],
						voxel[ 0 ] * factors[ level ][ 0 ] / oldPixel, voxel[ 1 ] * factors[ level ][ 1 ] / oldPixel, skew,
						usable ? "" : factors[ level ][ 2 ] != 1 ? " (z is downsampled)" : " (above the skew limit of " + DownsampleTools.defaultMaxDetectionSkew + " deg)" ) );

				if ( !usable )
					continue;

				if ( closestFiner < 0 || Math.abs( Math.log( finer / oldPixel ) ) < Math.abs( Math.log( Math.min( voxel[ 0 ] * factors[ closestFiner ][ 0 ], voxel[ 1 ] * factors[ closestFiner ][ 1 ] ) / oldPixel ) ) )
					closestFiner = level;

				if ( closestCoarser < 0 || Math.abs( Math.log( coarser / oldPixel ) ) < Math.abs( Math.log( Math.max( voxel[ 0 ] * factors[ closestCoarser ][ 0 ], voxel[ 1 ] * factors[ closestCoarser ][ 1 ] ) / oldPixel ) ) )
					closestCoarser = level;
			}

			// the stored points of the old project in the world
			final ViewRegistration registration = data.getViewRegistrations().getViewRegistration( view );
			registration.updateModel();

			final ViewRegistration oldRegistration = old.getViewRegistrations().getViewRegistration( view );
			oldRegistration.updateModel();

			final ArrayList< InterestPoint > oldPoints = new ArrayList<>( oldList.getInterestPointsCopy().values() );
			final List< double[] > worldOld = world( oldPoints, oldRegistration.getModel() );

			// Where the stored points are in the raw stack. The image of the old project is the deskewed stack padded with
			// zeros, and the old detection knew no valid region: the step from the specimen to the padding at a slanted
			// face gives a ridge in the DoG about one sigma inside the data (design 8.1). The band: 2 sigma along the
			// normal of the slanted face, which is tilted against the image plane by the shear angle (tan = shear x pixel
			// / plane spacing), with the sigma of the detection in that direction; expressed in raw pixels along x.
			final AffineTransform3D worldToRaw = g.level0().canvasToRaw();
			worldToRaw.concatenate( registration.getModel().inverse() );

			final double theta = Math.atan( Math.abs( g.shearX() ) * voxel[ 0 ] / voxel[ 2 ] );
			final double sigmaLateral = stored.sigma() * oldPixel, sigmaAxial = stored.sigma() * stored.downsampling()[ 0 ] / stored.anisotropy() * voxel[ 2 ];
			final double sigmaNormal = Math.hypot( sigmaLateral * Math.cos( theta ), sigmaAxial * Math.sin( theta ) );
			final double band = 2 * sigmaNormal / ( voxel[ 0 ] * Math.cos( theta ) );
			final boolean[] oldInside = inside( worldOld, worldToRaw, g.rawSize()[ 0 ], band );

			log( String.format( "the slanted faces are tilted by %.1f deg against the optical axis; sigma of the detection along their normal %.3f um; 2 sigma along the normal = %.1f raw px along x", Math.toDegrees( theta ), sigmaNormal, band ) );
			log( String.format( "stored points of the old project within these %.1f raw px of a slanted face of the raw stack (or beyond it): %d of %d (%.4f), median response %.4f; the others: median response %.4f; the threshold was %s",
					band, count( oldInside, false ), oldPoints.size(), count( oldInside, false ) / ( double ) oldPoints.size(), medianResponse( oldPoints, oldInside, false ), medianResponse( oldPoints, oldInside, true ), stored.threshold() ) );

			// control: today's detection on the old (deskewed, scaled) image with the old parameters, against the stored points
			List< double[] > worldAgain = null;

			try
			{
				final DoGParameters control = new DoGParameters( Collections.singletonList( old.getSequenceDescription().getViewDescription( view ) ), ( ImgLoader ) old.getSequenceDescription().getImgLoader(), stored.sigma(), stored.threshold() );

				control.downsampling = stored.downsampling();
				control.localization = stored.localization() < 0 ? 1 : stored.localization();
				control.findMin = stored.findMin();
				control.findMax = stored.findMax();
				control.minIntensity = stored.minIntensity();
				control.maxIntensity = stored.maxIntensity();
				control.anisotropyZ = stored.anisotropy();

				final long tc = System.currentTimeMillis();
				final List< InterestPoint > again = DoG.findInterestPoints( control ).get( view );

				if ( again != null )
				{
					log( String.format( "control: today's detection on the image of the OLD project with the old parameters: %d interest points in %.1f s", again.size(), ( System.currentTimeMillis() - tc ) / 1000.0 ) );
					worldAgain = world( again, oldRegistration.getModel() );

					compareSets( "control (old image, detected again)", worldAgain, "stored points of the old project", worldOld );

					// what today's detection finds in the old image beyond the stored points: in which planes?
					final double[] distance = nearest( worldAgain, worldOld, new int[ worldAgain.size() ] );
					final ArrayList< Double > planes = new ArrayList<>();

					for ( int i = 0; i < distance.length; ++i )
						if ( distance[ i ] > 0.01 )
							planes.add( again.get( i ).getL()[ 2 ] );

					Collections.sort( planes );

					if ( !planes.isEmpty() )
						log( String.format( "    the %d control points that are not stored points lie in the planes %.1f .. %.1f of the old image (10%% %.1f, median %.1f, 90%% %.1f)",
								planes.size(), planes.get( 0 ), planes.get( planes.size() - 1 ), planes.get( ( int ) ( 0.1 * ( planes.size() - 1 ) ) ), planes.get( planes.size() / 2 ), planes.get( ( int ) ( 0.9 * ( planes.size() - 1 ) ) ) ) );
				}
			}
			catch ( final Exception e )
			{
				log( "control detection on the old project failed: " + e );
			}

			final int[] levels = closestFiner == closestCoarser ? new int[] { closestFiner } : new int[] { closestFiner, closestCoarser };

			for ( int i = 0; i < levels.length; ++i )
			{
				final int level = levels[ i ];
				final String newLabel = i == 0 ? label : label + "_finer";

				final long[] downsampling = new long[] { Math.round( factors[ level ][ 0 ] ), Math.round( factors[ level ][ 1 ] ), Math.round( factors[ level ][ 2 ] ) };
				final double pixel = Math.min( voxel[ 0 ] * downsampling[ 0 ], voxel[ 1 ] * downsampling[ 1 ] );

				// the same Gaussian in um laterally and in planes in z
				final double sigma = stored.sigma() * oldPixel / pixel;
				final double anisotropy = stored.anisotropy() * oldVoxel[ 0 ] / fine;

				final ViewDescription vd = data.getSequenceDescription().getViewDescription( view );
				final DoGParameters dog = new DoGParameters( Collections.singletonList( vd ), loader, sigma, stored.threshold() );

				dog.downsampling = downsampling;
				dog.localization = stored.localization() < 0 ? 1 : stored.localization();
				dog.findMin = stored.findMin();
				dog.findMax = stored.findMax();
				dog.minIntensity = stored.minIntensity();
				dog.maxIntensity = stored.maxIntensity();
				dog.anisotropyZ = anisotropy;

				final String parameterString = "DOG s=" + sigma + " t=" + stored.threshold() + " min=" + dog.findMin + " max=" + dog.findMax +
						" downsampleX=" + downsampling[ 0 ] + " downsampleY=" + downsampling[ 1 ] + " downsampleZ=" + downsampling[ 2 ] + " anisotropy=" + anisotropy +
						" minIntensity=" + dog.minIntensity + " maxIntensity=" + dog.maxIntensity + " localization=" + DifferenceOfGUI.localizationKey( dog.localization ) +
						" groupTiles=false groupIllums=false overlappingOnly=false thresholdType=fixed";

				log( "" );
				log( String.format( "new project, %s (label '%s'): downsampling %s (level %d, lateral pixel %.4f x %.4f um), sigma %.4f px = %.4f um, z anisotropy %.4f (sigma in z %.3f planes), threshold %s, intensity range %s .. %s, localization %s",
						i == 0 ? "the level whose finer lateral pixel is closest to the old pixel" : "the level whose coarser lateral pixel is closest to the old pixel", newLabel,
						Arrays.toString( downsampling ), level, voxel[ 0 ] * downsampling[ 0 ], voxel[ 1 ] * downsampling[ 1 ], sigma, sigma * pixel, anisotropy, sigma * ( pixel / fine ) / anisotropy,
						stored.threshold(), dog.minIntensity, dog.maxIntensity, DifferenceOfGUI.localizationKey( dog.localization ) ) );
				log( "  recorded as: " + parameterString );

				final MemoryWatch memory = new MemoryWatch();
				final long t = System.currentTimeMillis();

				final List< InterestPoint > points = DoG.findInterestPoints( dog ).get( view );

				final double time = ( System.currentTimeMillis() - t ) / 1000.0;
				memory.stop();

				if ( points == null )
					throw new RuntimeException( "the detection of View_" + VIEW[ v ] + " failed (see the log above)" );

				log( String.format( "detection of View_%s at %s: %d interest points in %.1f s; heap in use before %d MB, largest heap in use during the detection %d MB (sampled every 20 ms, includes garbage), sum of the peaks of the heap pools %d MB",
						VIEW[ v ], Arrays.toString( downsampling ), points.size(), time, mb( memory.before ), mb( memory.peak.get() ), mb( memory.poolPeaks() ) ) );

				// positions are pixels of the level-0 canvas: where are they in the raw stack?
				final long[] raw = g.rawSize();
				final long n = g.level0().integerShear( 0 );
				final AffineTransform3D canvasToRaw = g.level0().canvasToRaw();

				int outside = 0, inBorder = 0;
				double farthest = 0;

				for ( final InterestPoint p : points )
				{
					final double[] r = new double[ 3 ];
					canvasToRaw.apply( p.getL(), r );

					double beyond = 0;

					for ( int d = 0; d < 3; ++d )
						beyond = Math.max( beyond, Math.max( -r[ d ], r[ d ] - ( raw[ d ] - 1 ) ) );

					if ( beyond > 0 )
					{
						++outside;
						farthest = Math.max( farthest, beyond );
					}
					else if ( r[ 0 ] < Math.abs( n ) || r[ 0 ] > raw[ 0 ] - 1 - Math.abs( n ) )
						++inBorder;
				}

				log( "  outside the footprint of the raw stack (raw box [0, size - 1], positions through canvas -> raw of level 0): " + outside + ( outside > 0 ? " (by up to " + farthest + " raw px)" : "" ) +
						"; inside it but within " + Math.abs( n ) + " raw px of a slanted face: " + inBorder );

				final List< double[] > worldNew = world( points, registration.getModel() );
				final boolean[] newInside = inside( worldNew, worldToRaw, g.rawSize()[ 0 ], band );

				log( String.format( "  within %.1f raw px of a slanted face: %d of %d (%.4f), median response %.4f; the others: median response %.4f",
						band, count( newInside, false ), points.size(), count( newInside, false ) / ( double ) points.size(), medianResponse( points, newInside, false ), medianResponse( points, newInside, true ) ) );

				compareSets( "new detection of View_" + VIEW[ v ] + " at " + Arrays.toString( downsampling ), worldNew, "stored points of the old project", worldOld );
				compareInside( worldNew, newInside, worldOld, oldInside );
				diagnose( points, worldNew, oldPoints, worldOld, worldToRaw, g.rawSize() );

				if ( worldAgain != null )
					compareSets( "new detection of View_" + VIEW[ v ] + " at " + Arrays.toString( downsampling ), worldNew, "control (old image, detected again)", worldAgain );

				detected.computeIfAbsent( newLabel, l -> new HashMap<>() ).put( view, points );
				parameters.computeIfAbsent( newLabel, l -> new HashMap<>() ).put( view, parameterString );
			}
		}

		if ( savePoints && !detected.isEmpty() )
		{
			for ( final String newLabel : detected.keySet() )
				for ( final Map.Entry< ViewId, List< InterestPoint > > e : detected.get( newLabel ).entrySet() )
				{
					final HashMap< ViewId, List< InterestPoint > > one = new HashMap<>();
					one.put( e.getKey(), e.getValue() );

					InterestPointTools.addInterestPoints( data, newLabel, one, parameters.get( newLabel ).get( e.getKey() ) );
				}

			final URI xml = new File( project, "dataset.xml" ).toURI();

			if ( !new XmlIoSpimData2().save( data, xml ) )
				throw new RuntimeException( "could not save " + xml );

			log( "" );
			log( "saved the detections as the label(s) " + detected.keySet() + " of the project " + new File( project, "dataset.xml" ) );

			final SpimData2 reloaded = new XmlIoSpimData2().load( xml );

			for ( final String newLabel : detected.keySet() )
				for ( final ViewId view : detected.get( newLabel ).keySet() )
					log( "  loaded back: view setup " + view.getViewSetupId() + ", label '" + newLabel + "': " + reloaded.getViewInterestPoints().getViewInterestPointLists( view ).getInterestPointList( newLabel ).getInterestPointsCopy().size() + " points" );
		}
	}

	static List< double[] > world( final Collection< InterestPoint > points, final AffineTransform3D model )
	{
		final ArrayList< double[] > world = new ArrayList<>();

		for ( final InterestPoint p : points )
		{
			final double[] w = new double[ 3 ];
			model.apply( p.getL(), w );
			world.add( w );
		}

		return world;
	}

	/** the two sets in world pixels: how many points of each have a point of the other within 2 and 5 px, the distances and the mean offset of mutual partners */
	static void compareSets( final String nameA, final List< double[] > a, final String nameB, final List< double[] > b )
	{
		if ( a.isEmpty() || b.isEmpty() )
		{
			log( "  " + nameA + ": " + a.size() + " points, " + nameB + ": " + b.size() + " points; nothing to compare" );
			return;
		}

		final int[] nearestOfA = new int[ a.size() ], nearestOfB = new int[ b.size() ];
		final double[] distanceA = nearest( a, b, nearestOfA ), distanceB = nearest( b, a, nearestOfB );

		log( "  " + nameA + ": " + a.size() + " points; " + nameB + ": " + b.size() + " points" );
		log( String.format( "    of the first set a partner in the second within 2 px: %.4f, within 5 px: %.4f; of the second set a partner in the first within 2 px: %.4f, within 5 px: %.4f",
				fraction( distanceA, 2 ), fraction( distanceA, 5 ), fraction( distanceB, 2 ), fraction( distanceB, 5 ) ) );

		// mutual nearest neighbours within 5 px
		final ArrayList< Double > distances = new ArrayList<>();
		final double[] offset = new double[ 3 ];

		for ( int i = 0; i < a.size(); ++i )
			if ( distanceA[ i ] <= 5 && nearestOfB[ nearestOfA[ i ] ] == i )
			{
				distances.add( distanceA[ i ] );

				for ( int d = 0; d < 3; ++d )
					offset[ d ] += a.get( i )[ d ] - b.get( nearestOfA[ i ] )[ d ];
			}

		Collections.sort( distances );

		if ( distances.isEmpty() )
			log( "    no mutual partners within 5 px" );
		else
			log( String.format( "    %d mutual partners within 5 px: median distance %.3f px, 90%% within %.3f px, mean offset first - second (%.3f, %.3f, %.3f) world px",
					distances.size(), distances.get( distances.size() / 2 ), distances.get( ( int ) ( 0.9 * ( distances.size() - 1 ) ) ),
					offset[ 0 ] / distances.size(), offset[ 1 ] / distances.size(), offset[ 2 ] / distances.size() ) );
	}

	/** for every point of a the distance to the nearest point of b (and its index) */
	static double[] nearest( final List< double[] > a, final List< double[] > b, final int[] index )
	{
		final ArrayList< Integer > indices = new ArrayList<>();
		final ArrayList< RealPoint > positions = new ArrayList<>();

		for ( int i = 0; i < b.size(); ++i )
		{
			indices.add( i );
			positions.add( new RealPoint( b.get( i ) ) );
		}

		final NearestNeighborSearchOnKDTree< Integer > search = new NearestNeighborSearchOnKDTree<>( new KDTree<>( indices, positions ) );
		final double[] distance = new double[ a.size() ];

		for ( int i = 0; i < a.size(); ++i )
		{
			search.search( new RealPoint( a.get( i ) ) );
			distance[ i ] = search.getDistance();
			index[ i ] = search.getSampler().get();
		}

		return distance;
	}

	/** which of the points (world) are farther than band raw pixels inside both slanted faces of the raw stack (sheared along x) */
	static boolean[] inside( final List< double[] > world, final AffineTransform3D worldToRaw, final long width, final double band )
	{
		final boolean[] inside = new boolean[ world.size() ];
		final double[] raw = new double[ 3 ];

		for ( int i = 0; i < inside.length; ++i )
		{
			worldToRaw.apply( world.get( i ), raw );
			inside[ i ] = raw[ 0 ] >= band && raw[ 0 ] <= width - 1 - band;
		}

		return inside;
	}

	static int count( final boolean[] flags, final boolean value )
	{
		int n = 0;

		for ( final boolean f : flags )
			if ( f == value )
				++n;

		return n;
	}

	static double medianResponse( final List< InterestPoint > points, final boolean[] flags, final boolean value )
	{
		final ArrayList< Float > responses = new ArrayList<>();

		for ( int i = 0; i < flags.length; ++i )
			if ( flags[ i ] == value )
				responses.add( Math.abs( points.get( i ).getResponse() ) );

		Collections.sort( responses );

		return responses.isEmpty() ? Double.NaN : responses.get( responses.size() / 2 );
	}

	/** as compareSets, counted only for the points of each set that are away from the slanted faces (their partners may be anywhere) */
	static void compareInside( final List< double[] > a, final boolean[] insideA, final List< double[] > b, final boolean[] insideB )
	{
		if ( a.isEmpty() || b.isEmpty() )
			return;

		final double[] distanceA = nearest( a, b, new int[ a.size() ] ), distanceB = nearest( b, a, new int[ b.size() ] );
		final int[] withinA = new int[ 2 ], withinB = new int[ 2 ];
		int numA = 0, numB = 0;

		for ( int i = 0; i < distanceA.length; ++i )
			if ( insideA[ i ] )
			{
				++numA;
				withinA[ 0 ] += distanceA[ i ] <= 2 ? 1 : 0;
				withinA[ 1 ] += distanceA[ i ] <= 5 ? 1 : 0;
			}

		for ( int i = 0; i < distanceB.length; ++i )
			if ( insideB[ i ] )
			{
				++numB;
				withinB[ 0 ] += distanceB[ i ] <= 2 ? 1 : 0;
				withinB[ 1 ] += distanceB[ i ] <= 5 ? 1 : 0;
			}

		log( String.format( "    only the points away from the slanted faces: of the %d of the first set a partner in the second within 2 px: %.4f, within 5 px: %.4f; of the %d of the second set a partner in the first within 2 px: %.4f, within 5 px: %.4f",
				numA, withinA[ 0 ] / ( double ) Math.max( 1, numA ), withinA[ 1 ] / ( double ) Math.max( 1, numA ), numB, withinB[ 0 ] / ( double ) Math.max( 1, numB ), withinB[ 1 ] / ( double ) Math.max( 1, numB ) ) );
	}

	/**
	 * Where the two sets differ: the DoG responses of partners (new / old), the responses of the points with and
	 * without a partner, and which share of the old points has no new partner within 5 px along each axis of the raw
	 * stack (in ten equal parts of the stack).
	 */
	static void diagnose( final List< InterestPoint > pointsNew, final List< double[] > worldNew, final List< InterestPoint > pointsOld, final List< double[] > worldOld, final AffineTransform3D worldToRaw, final long[] rawSize )
	{
		if ( pointsNew.isEmpty() || pointsOld.isEmpty() )
			return;

		final int[] nearestOfNew = new int[ worldNew.size() ], nearestOfOld = new int[ worldOld.size() ];
		final double[] distanceNew = nearest( worldNew, worldOld, nearestOfNew ), distanceOld = nearest( worldOld, worldNew, nearestOfOld );

		final ArrayList< Double > ratios = new ArrayList<>();

		for ( int i = 0; i < distanceNew.length; ++i )
			if ( distanceNew[ i ] <= 2 && nearestOfOld[ nearestOfNew[ i ] ] == i )
				ratios.add( ( double ) pointsNew.get( i ).getResponse() / pointsOld.get( nearestOfNew[ i ] ).getResponse() );

		Collections.sort( ratios );

		if ( !ratios.isEmpty() )
			log( String.format( "    DoG response new / old of the %d mutual partners within 2 px: median %.4f, 10%% %.4f, 90%% %.4f", ratios.size(),
					ratios.get( ratios.size() / 2 ), ratios.get( ( int ) ( 0.1 * ( ratios.size() - 1 ) ) ), ratios.get( ( int ) ( 0.9 * ( ratios.size() - 1 ) ) ) ) );

		final boolean[] oldHasPartner = new boolean[ distanceOld.length ], newHasPartner = new boolean[ distanceNew.length ];

		for ( int i = 0; i < distanceOld.length; ++i )
			oldHasPartner[ i ] = distanceOld[ i ] <= 5;

		for ( int i = 0; i < distanceNew.length; ++i )
			newHasPartner[ i ] = distanceNew[ i ] <= 5;

		log( String.format( "    median DoG response: old points with a new partner within 5 px %.4f, without %.4f; new points with an old partner %.4f, without %.4f",
				medianResponse( pointsOld, oldHasPartner, true ), medianResponse( pointsOld, oldHasPartner, false ), medianResponse( pointsNew, newHasPartner, true ), medianResponse( pointsNew, newHasPartner, false ) ) );

		for ( final boolean oldSet : new boolean[] { true, false } )
		{
			final List< double[] > world = oldSet ? worldOld : worldNew;
			final boolean[] hasPartner = oldSet ? oldHasPartner : newHasPartner;

			final int[][] all = new int[ 3 ][ 10 ], without = new int[ 3 ][ 10 ];
			final double[] raw = new double[ 3 ];

			for ( int i = 0; i < hasPartner.length; ++i )
			{
				worldToRaw.apply( world.get( i ), raw );

				for ( int d = 0; d < 3; ++d )
				{
					final int bin = ( int ) Math.max( 0, Math.min( 9, Math.floor( 10 * raw[ d ] / rawSize[ d ] ) ) );

					++all[ d ][ bin ];

					if ( !hasPartner[ i ] )
						++without[ d ][ bin ];
				}
			}

			// (x is the sheared axis; y and z are flat, as they should be)
			for ( int d = 0; d < 3; ++d )
			{
				final StringBuilder line = new StringBuilder();

				for ( int bin = 0; bin < 10; ++bin )
					line.append( String.format( " %.2f (%d)", without[ d ][ bin ] / ( double ) Math.max( 1, all[ d ][ bin ] ), all[ d ][ bin ] ) );

				log( "    share of the " + ( oldSet ? "old points without a new" : "new points without an old" ) + " partner within 5 px, along raw " + "xyz".charAt( d ) + " in tenths of the stack (number of points):" + line );
			}
		}
	}

	static double fraction( final double[] distances, final double within )
	{
		int n = 0;

		for ( final double d : distances )
			if ( d <= within )
				++n;

		return n / ( double ) distances.length;
	}

	/** the heap in use while something runs, sampled every 20 ms, and the peaks of the heap pools */
	static class MemoryWatch
	{
		final long before;
		final AtomicLong peak = new AtomicLong();
		private volatile boolean running = true;
		private final Thread thread;

		MemoryWatch()
		{
			System.gc();

			before = used();
			peak.set( before );

			for ( final MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans() )
				pool.resetPeakUsage();

			thread = new Thread( () -> {
				while ( running )
				{
					peak.accumulateAndGet( used(), Math::max );

					try
					{
						Thread.sleep( 20 );
					}
					catch ( final InterruptedException e )
					{
						return;
					}
				}
			}, "memory watch" );

			thread.setDaemon( true );
			thread.start();
		}

		static long used()
		{
			return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
		}

		void stop() throws InterruptedException
		{
			running = false;
			thread.join();
		}

		long poolPeaks()
		{
			long sum = 0;

			for ( final MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans() )
				if ( pool.getType() == MemoryType.HEAP )
					sum += pool.getPeakUsage().getUsed();

			return sum;
		}
	}

	// ------------------------------------------------------------------------------------------------------------------

	static void log( final String message )
	{
		System.out.println( "[shroff] " + message );
	}

	static AffineTransform3D affine( final ViewTransform t )
	{
		final AffineTransform3D a = new AffineTransform3D();
		a.set( t.asAffine3D().getRowPackedCopy() );

		return a;
	}

	static String matrix( final AffineTransform3D t )
	{
		final double[] m = t.getRowPackedCopy();
		final StringBuilder s = new StringBuilder( "(" );

		for ( int i = 0; i < 12; ++i )
			s.append( i == 0 ? "" : i % 4 == 0 ? "; " : ", " ).append( m[ i ] == Math.rint( m[ i ] ) && Math.abs( m[ i ] ) < 1e9 ? String.valueOf( ( long ) m[ i ] ) : String.format( "%.9g", m[ i ] ) );

		return s.append( ")" ).toString();
	}

	static String point( final double[] p )
	{
		return "(" + Arrays.stream( p ).mapToObj( v -> v == Math.rint( v ) ? String.valueOf( ( long ) v ) : String.format( "%.3f", v ) ).collect( Collectors.joining( ", " ) ) + ")";
	}

	static String interval( final Interval i )
	{
		return Arrays.toString( i.minAsLongArray() ) + " .. " + Arrays.toString( i.maxAsLongArray() );
	}

	static long mb( final long bytes )
	{
		return Math.round( bytes / ( 1024.0 * 1024.0 ) );
	}

	static String seconds( final long since )
	{
		return String.format( "%.1f", ( System.currentTimeMillis() - since ) / 1000.0 );
	}

	/** bytes and number of files below a path */
	static long[] sizeOnDisk( final Path path ) throws IOException
	{
		final long[] size = new long[ 2 ];

		try ( Stream< Path > files = Files.walk( path ) )
		{
			files.filter( Files::isRegularFile ).forEach( f -> {
				size[ 0 ] += f.toFile().length();
				++size[ 1 ];
			} );
		}

		return size;
	}

	static void deleteRecursively( final Path path ) throws IOException
	{
		try ( Stream< Path > files = Files.walk( path ) )
		{
			for ( final Path f : files.sorted( Collections.reverseOrder() ).collect( Collectors.toList() ) )
				Files.delete( f );
		}
	}
}
