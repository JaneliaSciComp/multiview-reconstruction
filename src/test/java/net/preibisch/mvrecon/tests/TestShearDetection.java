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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;

import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.GzipCompression;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import bdv.img.n5.N5ImageLoader;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.ImgLoader;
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
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessible;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.legacy.registration.bead.laplace.LaPlaceFunctions;
import net.preibisch.mvrecon.Threads;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.interestpointdetection.NoiseFloor;
import net.preibisch.mvrecon.process.interestpointdetection.OverlappingRegions;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoG;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoGImgLib2;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoGParameters;
import net.preibisch.mvrecon.process.interestpointdetection.methods.lazygauss.LazyWeightedGauss;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.DoGScaleSpace;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.ScaleSpace;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.ScaleSpaceDetectionParameters;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.ScaleSpaceParameters;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.ValidRegion;
import util.URITools;

/**
 * The detection of sheared (stage-scanned) views against the same data unsheared. A "deskewed" ground-truth volume of
 * noise and beads is written twice: as an ordinary view, and as the raw sheared stack that a stage scan of it would
 * give (plane z shifted by -shear * z; with a whole-numbered shear the pixels are copied, with a fractional one every
 * plane is resampled along x), served by the image loader for sheared views with the calibration of its shear. Both
 * detections must find in the sheared view the beads they find in the ground truth, at the same world positions, and
 * nothing along its slanted faces, where the zero padding of its canvas begins.
 */
public class TestShearDetection
{
	@TempDir
	Path tempDir;

	static final double[] VOXEL = new double[] { 0.5, 0.5, 2.0 };
	static final ViewId VIEW = new ViewId( 0, 0 );

	static final double SIGMA = 1.8;
	static final double THRESHOLD = 0.02;

	/** random bead positions in a volume, at least 12 px apart and 2 px from its faces */
	static double[][] beads( final long[] dim, final int num, final long seed )
	{
		final Random rnd = new Random( seed );
		final ArrayList< double[] > beads = new ArrayList<>();

		for ( int tries = 0; beads.size() < num && tries < 100 * num; ++tries )
		{
			final double[] c = new double[] { 2 + rnd.nextDouble() * ( dim[ 0 ] - 5 ), 2 + rnd.nextDouble() * ( dim[ 1 ] - 5 ), 2 + rnd.nextDouble() * ( dim[ 2 ] - 5 ) };

			boolean free = true;

			for ( final double[] b : beads )
				free &= Math.abs( b[ 0 ] - c[ 0 ] ) > 12 || Math.abs( b[ 1 ] - c[ 1 ] ) > 12 || Math.abs( b[ 2 ] - c[ 2 ] ) > 8;

			if ( free )
				beads.add( c );
		}

		return beads.toArray( new double[ 0 ][] );
	}

	/** the deskewed volume: noise (mean 200, std 4) and beads of 300 to 600 above it */
	static Img< UnsignedShortType > volume( final long[] dim, final double[][] beads, final double sigmaXY, final double sigmaZ, final long seed )
	{
		final float[] values = new float[ ( int ) ( dim[ 0 ] * dim[ 1 ] * dim[ 2 ] ) ];
		final Random rnd = new Random( seed );

		for ( int i = 0; i < values.length; ++i )
			values[ i ] = ( float ) ( 200 + 4 * rnd.nextGaussian() );

		final long rx = ( long ) Math.ceil( 4 * sigmaXY ), rz = ( long ) Math.ceil( 4 * sigmaZ );

		for ( final double[] c : beads )
		{
			final double amplitude = 300 + 300 * rnd.nextDouble();

			for ( long z = Math.max( 0, Math.round( c[ 2 ] ) - rz ); z <= Math.min( dim[ 2 ] - 1, Math.round( c[ 2 ] ) + rz ); ++z )
				for ( long y = Math.max( 0, Math.round( c[ 1 ] ) - rx ); y <= Math.min( dim[ 1 ] - 1, Math.round( c[ 1 ] ) + rx ); ++y )
					for ( long x = Math.max( 0, Math.round( c[ 0 ] ) - rx ); x <= Math.min( dim[ 0 ] - 1, Math.round( c[ 0 ] ) + rx ); ++x )
					{
						final double r2 = ( ( x - c[ 0 ] ) * ( x - c[ 0 ] ) + ( y - c[ 1 ] ) * ( y - c[ 1 ] ) ) / ( sigmaXY * sigmaXY ) + ( z - c[ 2 ] ) * ( z - c[ 2 ] ) / ( sigmaZ * sigmaZ );

						values[ ( int ) ( ( z * dim[ 1 ] + y ) * dim[ 0 ] + x ) ] += ( float ) ( amplitude * Math.exp( -r2 / 2 ) );
					}
		}

		final Img< UnsignedShortType > img = ArrayImgs.unsignedShorts( dim );
		int i = 0;

		for ( final UnsignedShortType t : img )
			t.set( Math.round( values[ i++ ] ) );

		return img;
	}

	/**
	 * The raw stack a stage scan of the volume gives: raw pixel (x, y, z) is the volume at x + shear * z + shift,
	 * linearly interpolated along x (a copy for a whole-numbered shear and shift).
	 *
	 * @param shift - where raw pixel (0, 0, 0) is in the volume along x
	 */
	static Img< UnsignedShortType > rawStack( final Img< UnsignedShortType > volume, final long[] raw, final double shear, final double shift )
	{
		final Img< UnsignedShortType > stack = ArrayImgs.unsignedShorts( raw );
		final RandomAccess< UnsignedShortType > in = Views.extendBorder( volume ).randomAccess();
		final Cursor< UnsignedShortType > out = stack.localizingCursor();

		while ( out.hasNext() )
		{
			out.fwd();

			final double x = out.getLongPosition( 0 ) + shear * out.getLongPosition( 2 ) + shift;
			final long x0 = ( long ) Math.floor( x );
			final double a = x - x0;

			in.setPosition( new long[] { x0, out.getLongPosition( 1 ), out.getLongPosition( 2 ) } );
			final double v0 = in.get().get();
			in.fwd( 0 );
			final double v1 = in.get().get();

			out.get().set( ( int ) Math.round( a == 0 ? v0 : ( 1 - a ) * v0 + a * v1 ) );
		}

		return stack;
	}

	/** a pyramid level: the mean of blocks of fx x fy pixels (complete blocks only) */
	static Img< UnsignedShortType > level( final Img< UnsignedShortType > img, final int f )
	{
		if ( f == 1 )
			return img;

		final Img< UnsignedShortType > level = ArrayImgs.unsignedShorts( img.dimension( 0 ) / f, img.dimension( 1 ) / f, img.dimension( 2 ) );
		final RandomAccess< UnsignedShortType > in = img.randomAccess();
		final Cursor< UnsignedShortType > out = level.localizingCursor();

		while ( out.hasNext() )
		{
			out.fwd();

			double sum = 0;

			for ( int dy = 0; dy < f; ++dy )
				for ( int dx = 0; dx < f; ++dx )
				{
					in.setPosition( new long[] { out.getLongPosition( 0 ) * f + dx, out.getLongPosition( 1 ) * f + dy, out.getLongPosition( 2 ) } );
					sum += in.get().get();
				}

			out.get().set( ( int ) Math.round( sum / ( f * f ) ) );
		}

		return level;
	}

	/**
	 * A dataset of one view on a new N5 (BigDataViewer's layout) with the levels (f, f, 1) for the given factors.
	 *
	 * @param stack - the image of the view (the raw stack of a sheared view)
	 * @param shear - the shear along x in px per plane, NaN = the view is not sheared
	 * @param shiftX - for a view that is not sheared: where its pixel 0 is along x (in pixels)
	 */
	static SpimData2 dataset( final Path dir, final Img< UnsignedShortType > stack, final int[] factors, final double shear, final double shiftX ) throws Exception
	{
		Files.createDirectories( dir );

		final File n5File = dir.resolve( "dataset.n5" ).toFile();
		final N5Writer n5 = URITools.instantiateN5Writer( StorageFormat.N5, n5File.toURI() );

		final double[][] downsamplingFactors = new double[ factors.length ][];

		for ( int l = 0; l < factors.length; ++l )
			downsamplingFactors[ l ] = new double[] { factors[ l ], factors[ l ], 1 };

		n5.createGroup( "setup0" );
		n5.setAttribute( "setup0", "downsamplingFactors", downsamplingFactors );
		n5.setAttribute( "setup0", "dataType", DataType.UINT16 );

		for ( int l = 0; l < factors.length; ++l )
			N5Utils.save( level( stack, factors[ l ] ), n5, "setup0/timepoint0/s" + l, new int[] { 64, 64, 16 }, new GzipCompression() );

		n5.close();

		final VoxelDimensions voxelSize = new FinalVoxelDimensions( "um", VOXEL );
		final long[] raw = stack.dimensionsAsLongArray();
		final ViewSetup setup = new ViewSetup( 0, "setup 0", new FinalDimensions( raw ), voxelSize, new Tile( 0 ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );
		final ArrayList< ViewSetup > setups = new ArrayList<>();
		final AffineTransform3D calibration = new AffineTransform3D();

		if ( Double.isNaN( shear ) )
		{
			calibration.set(
					VOXEL[ 0 ] / VOXEL[ 0 ], 0, 0, shiftX * VOXEL[ 0 ] / VOXEL[ 0 ],
					0, VOXEL[ 1 ] / VOXEL[ 0 ], 0, 0,
					0, 0, VOXEL[ 2 ] / VOXEL[ 0 ], 0 );
		}
		else
		{
			final Shear s = Shear.assign( setups, setup, shear, 0, raw );
			setup.setSize( new FinalDimensions( s.geometry().level0().canvasSize() ) );
			calibration.set( s.geometry().calibration( voxelSize, VOXEL[ 0 ] ) );
		}

		setups.add( setup );

		final SequenceDescription seq = new SequenceDescription( new TimePoints( Collections.singletonList( new TimePoint( 0 ) ) ), setups );
		final N5ImageLoader n5Loader = new N5ImageLoader( n5File.toURI(), seq );

		seq.setImgLoader( Double.isNaN( shear ) ? n5Loader : new ShearViewerImgLoader( n5Loader, seq ) );

		final ViewRegistration registration = new ViewRegistration( 0, 0 );
		registration.preconcatenateTransform( new ViewTransformAffine( "calibration", calibration ) );

		return new SpimData2( dir.toUri(), seq, new ViewRegistrations( Collections.singletonList( registration ) ), new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
	}

	static ViewDescription view( final SpimData2 data )
	{
		return data.getSequenceDescription().getViewDescription( VIEW );
	}

	static AffineTransform3D model( final SpimData2 data )
	{
		final ViewRegistration r = data.getViewRegistrations().getViewRegistration( VIEW );
		r.updateModel();

		return r.getModel();
	}

	static List< InterestPoint > dog( final SpimData2 data, final long[] downsampling, final double threshold, final int localization, final double min, final double max, final boolean regions )
	{
		final DoGParameters p = new DoGParameters( Collections.singletonList( view( data ) ), ( ImgLoader ) data.getSequenceDescription().getImgLoader(), SIGMA, threshold );

		p.downsampling = downsampling;
		p.localization = localization;
		p.minIntensity = min;
		p.maxIntensity = max;

		if ( regions )
			p.regions = wholeView( data );

		return DoG.findInterestPoints( p ).get( VIEW );
	}

	/** regions for the path of the detections that runs region by region: the whole opened image as the only region */
	static OverlappingRegions wholeView( final SpimData2 data )
	{
		return new OverlappingRegions( data, new HashMap<>() )
		{
			@Override
			public List< Interval > intervals( final ViewId view, final Interval imageInterval, final AffineTransform3D mipmapTransform )
			{
				return Collections.singletonList( imageInterval );
			}
		};
	}

	static List< InterestPoint > scaleSpace( final SpimData2 data, final long[] downsampling, final double threshold, final double min, final double max, final boolean regions )
	{
		final ScaleSpaceDetectionParameters p = new ScaleSpaceDetectionParameters( Collections.singletonList( view( data ) ), ( ImgLoader ) data.getSequenceDescription().getImgLoader() );

		p.downsampling = downsampling;
		p.minIntensity = min;
		p.maxIntensity = max;
		p.scaleSpace.sigmaMin = SIGMA;
		p.scaleSpace.threshold = threshold;
		p.scaleSpace.octaves = 2;

		if ( regions )
			p.regions = wholeView( data );

		return ScaleSpace.findInterestPoints( p ).get( VIEW );
	}

	/** the world position of a point of a view */
	static double[] world( final AffineTransform3D model, final InterestPoint p )
	{
		final double[] w = new double[ 3 ];
		model.apply( p.getL(), w );

		return w;
	}

	/**
	 * @return the point whose world position is closest to a world position in pixels of the view (world x and y are
	 * 		pixels, world z is 4 per plane), null if the list is empty
	 */
	static InterestPoint nearest( final List< InterestPoint > points, final AffineTransform3D model, final double[] w )
	{
		InterestPoint best = null;
		double bestDistance = Double.MAX_VALUE;

		for ( final InterestPoint p : points )
		{
			final double d = distance( world( model, p ), w );

			if ( d < bestDistance )
			{
				bestDistance = d;
				best = p;
			}
		}

		return best;
	}

	/** the distance of two world positions in pixels of the views: world x and y are pixels, world z is 4 per plane */
	static double distance( final double[] a, final double[] b )
	{
		final double dz = ( a[ 2 ] - b[ 2 ] ) / ( VOXEL[ 2 ] / VOXEL[ 0 ] );

		return Math.sqrt( ( a[ 0 ] - b[ 0 ] ) * ( a[ 0 ] - b[ 0 ] ) + ( a[ 1 ] - b[ 1 ] ) * ( a[ 1 ] - b[ 1 ] ) + dz * dz );
	}

	/** the valid region of the view of a (sheared) dataset as the detection opens it */
	static ValidRegion validRegion( final SpimData2 data, final long[] downsampling )
	{
		return ValidRegion.of( view( data ), DownsampleTools.openAndDownsampleDetailed( data.getSequenceDescription().getImgLoader(), view( data ), downsampling, false ) );
	}

	/** the pixel of the opened image of a view a point lies at */
	static long[] pixel( final InterestPoint p, final long[] downsampling )
	{
		return new long[] { Math.round( p.getL()[ 0 ] / downsampling[ 0 ] ), Math.round( p.getL()[ 1 ] / downsampling[ 1 ] ), Math.round( p.getL()[ 2 ] / downsampling[ 2 ] ) };
	}

	/** how far the two Gaussians of the DoG reach */
	static int reach()
	{
		final double[][] sigmas = DoGImgLib2.computeSigmas( ( float ) SIGMA, 3 ).getA();

		return Math.max( LazyWeightedGauss.reach( sigmas[ 0 ] )[ 0 ], LazyWeightedGauss.reach( sigmas[ 1 ] )[ 0 ] );
	}

	/**
	 * A whole-numbered shear: the canvas of the sheared view holds the ground truth pixel by pixel inside the footprint
	 * of the raw stack, in the same coordinates. So wherever everything a point depends on lies in the footprint, the
	 * sheared view must give the very point of the ground truth, bit by bit (DoG without localization, also when both
	 * are halved on the fly); with localization and for the scale space every point of the sheared view is a point of
	 * the ground truth and every point of the ground truth that lies well inside the footprint is found; there is no
	 * point along the slanted faces, where a detection without the mask has many. The intensity range of the sheared
	 * view is the range of its raw stack, its noise floor the one of the ground truth.
	 */
	@Test
	public void wholeNumberedShear() throws Exception
	{
		final long[] raw = new long[] { 160, 96, 64 };
		final int shear = 3;

		// the canvas of the raw stack is the ground-truth volume
		final long[] dim = new long[] { raw[ 0 ] + shear * ( raw[ 2 ] - 1 ), raw[ 1 ], raw[ 2 ] };
		final double[][] beads = beads( dim, 90, 21 );
		final Img< UnsignedShortType > volume = volume( dim, beads, 2.0, 1.3, 22 );
		final Img< UnsignedShortType > stack = rawStack( volume, raw, shear, 0 );

		final SpimData2 truth = dataset( tempDir.resolve( "truth" ), volume, new int[] { 1 }, Double.NaN, 0 );
		final SpimData2 sheared = dataset( tempDir.resolve( "sheared" ), stack, new int[] { 1 }, shear, 0 );

		assertArrayEquals( dim, view( sheared ).getViewSetup().getSize().dimensionsAsLongArray() );
		assertArrayEquals( model( truth ).getRowPackedCopy(), model( sheared ).getRowPackedCopy(), 0.0, "the same calibration, the shear has no leftover" );

		final ExecutorService service = Threads.createFixedExecutorService( 4 );
		final long[] full = new long[] { 1, 1, 1 };
		final int reach = reach();

		// the intensity range of the sheared view: of its raw stack (the padding is 0)
		final float[] range = FusionTools.minMax( stack, service );
		final DownsampleTools.Opened opened = DownsampleTools.openAndDownsampleDetailed( sheared.getSequenceDescription().getImgLoader(), view( sheared ), full, false );
		final ValidRegion valid = ValidRegion.of( view( sheared ), opened );

		assertFalse( valid.isEverything() );
		assertTrue( ValidRegion.of( view( truth ), DownsampleTools.openAndDownsampleDetailed( truth.getSequenceDescription().getImgLoader(), view( truth ), full, false ) ).isEverything() );

		@SuppressWarnings( "unchecked" )
		final float[] ofCanvas = FusionTools.minMax( opened.img, service );
		@SuppressWarnings( "unchecked" )
		final float[] ofValid = BinaryMask.minMax( opened.img, valid, DoGImgLib2.blockSize, service );

		assertEquals( 0.0f, ofCanvas[ 0 ], "the canvas is padded with zeros" );
		assertArrayEquals( range, ofValid );
		assertTrue( range[ 0 ] > 150 );

		// the values of a sheared view are read below its canvas
		assertSame( ( ( ShearViewerImgLoader ) sheared.getSequenceDescription().getImgLoader() ).getUnderlyingImgLoader(), ValidRegion.valuesLoader( sheared.getSequenceDescription().getImgLoader(), VIEW ) );
		assertSame( truth.getSequenceDescription().getImgLoader(), ValidRegion.valuesLoader( truth.getSequenceDescription().getImgLoader(), VIEW ) );

		//
		// DoG without localization: exactly the points of the ground truth wherever the kernels around a pixel and its
		// direct neighbours stay inside the footprint; at full resolution and halved on the fly in x and y
		//
		for ( final long[] ds : new long[][] { full, { 2, 2, 1 } } )
		{
			final ValidRegion v = validRegion( sheared, ds );
			final List< InterestPoint > t = dog( truth, ds, 0.01, 0, range[ 0 ], range[ 1 ], false );
			final List< InterestPoint > s = dog( sheared, ds, 0.01, 0, range[ 0 ], range[ 1 ], false );
			final HashMap< String, InterestPoint > ofSheared = TestMaskedDetection.byPosition( s );

			int identical = 0;

			for ( final InterestPoint p : t )
				if ( v.isValidAround( pixel( p, ds ), reach + 1 ) )
				{
					final InterestPoint q = ofSheared.get( TestMaskedDetection.key( p ) );

					if ( q == null )
						fail( "downsampling " + java.util.Arrays.toString( ds ) + ": a point of the ground truth inside the footprint is missing in the sheared view: " + java.util.Arrays.toString( p.getL() ) );

					assertEquals( Float.floatToIntBits( p.getResponse() ), Float.floatToIntBits( q.getResponse() ) );
					assertEquals( Float.floatToIntBits( p.getIntensity() ), Float.floatToIntBits( q.getIntensity() ) );
					++identical;
				}

			// every point of the sheared view has valid neighbours: at least |shear| + 1 pixels from a slanted face
			for ( final InterestPoint p : s )
				assertTrue( v.isValidAround( pixel( p, ds ), 1 ) );

			IOFunctions.println( "DoG without localization at " + java.util.Arrays.toString( ds ) + ": " + t.size() + " points in the ground truth, " + s.size() + " in the sheared view, " + identical + " inside the footprint are identical" );

			assertTrue( identical >= ( ds == full ? 15 : 5 ), "points inside the footprint: " + identical );
		}

		//
		// DoG and scale space with localization: the points of the sheared view are points of the ground truth, the
		// points of the ground truth well inside the footprint are found, and the range the driver computes is the one
		// of the raw stack
		//
		final AffineTransform3D modelTruth = model( truth ), modelSheared = model( sheared );

		for ( final boolean scaleSpace : new boolean[] { false, true } )
		{
			final String name = scaleSpace ? "scale space" : "DoG";

			final List< InterestPoint > t = scaleSpace ? scaleSpace( truth, full, THRESHOLD, range[ 0 ], range[ 1 ], false ) : dog( truth, full, THRESHOLD, 1, range[ 0 ], range[ 1 ], false );
			final List< InterestPoint > s = scaleSpace ? scaleSpace( sheared, full, THRESHOLD, range[ 0 ], range[ 1 ], false ) : dog( sheared, full, THRESHOLD, 1, range[ 0 ], range[ 1 ], false );

			// the range of the valid pixels, computed by the driver
			final List< InterestPoint > ownRange = scaleSpace ? scaleSpace( sheared, full, THRESHOLD, Double.NaN, Double.NaN, false ) : dog( sheared, full, THRESHOLD, 1, Double.NaN, Double.NaN, false );
			TestMaskedDetection.assertSamePoints( s, ownRange, name + ": the range of the sheared view is the range of its raw stack" );

			// the path of the regions with the whole view as the region: the same points (with new ids)
			final List< InterestPoint > inRegion = scaleSpace ? scaleSpace( sheared, full, THRESHOLD, Double.NaN, Double.NaN, true ) : dog( sheared, full, THRESHOLD, 1, Double.NaN, Double.NaN, true );
			assertEquals( TestMaskedDetection.byPosition( s ).keySet(), TestMaskedDetection.byPosition( inRegion ).keySet(), name + ": detected as a region" );

			double maxDistance = 0, maxResponse = 0;
			int found = 0, inside = 0;

			for ( final InterestPoint p : s )
			{
				final InterestPoint q = nearest( t, modelTruth, world( modelSheared, p ) );

				assertTrue( valid.isValidAround( pixel( p, full ), 1 ), name + ": a point next to the padding" );
				assertTrue( q != null && distance( world( modelSheared, p ), world( modelTruth, q ) ) < 0.5, name + ": a point of the sheared view that the ground truth does not have: " + java.util.Arrays.toString( p.getL() ) );
			}

			for ( final InterestPoint p : t )
			{
				// well inside the footprint: the bead (3 sigma) and the localization
				if ( !valid.isValidAround( pixel( p, full ), 6 ) )
					continue;

				++inside;

				final InterestPoint q = nearest( s, modelSheared, world( modelTruth, p ) );

				if ( q == null || distance( world( modelSheared, q ), world( modelTruth, p ) ) > 0.5 )
					fail( name + ": a point of the ground truth inside the footprint is missing in the sheared view: " + java.util.Arrays.toString( p.getL() ) );

				maxDistance = Math.max( maxDistance, distance( world( modelSheared, q ), world( modelTruth, p ) ) );
				maxResponse = Math.max( maxResponse, Math.abs( q.getResponse() / p.getResponse() - 1 ) );

				assertEquals( p.getSigma(), q.getSigma(), 0.05 * p.getSigma(), name + ": sigma" );
				assertEquals( p.getIntensity(), q.getIntensity(), 0.02 * p.getIntensity(), name + ": intensity" );

				++found;
			}

			IOFunctions.println( name + ": " + t.size() + " points in the ground truth, " + inside + " of them well inside the footprint; " + s.size() + " in the sheared view, all of them in the ground truth; largest difference of the " + found +
					" inside: " + maxDistance + " px, response " + ( 100 * maxResponse ) + "%" );

			assertTrue( found >= 15 && s.size() >= found );
			assertTrue( maxDistance < 0.05, name + ": positions differ by " + maxDistance );
			assertTrue( maxResponse < 0.02, name + ": responses differ by " + maxResponse );

			// without the mask the step to the padding is detected all along the slanted faces
			@SuppressWarnings( { "rawtypes", "unchecked" } )
			final RandomAccessible canvas = Views.extendMirrorSingle( ( RandomAccessibleInterval ) opened.img );
			final List< InterestPoint > noMask;

			if ( scaleSpace )
			{
				final ScaleSpaceParameters p = new ScaleSpaceParameters( SIGMA, THRESHOLD );
				p.minIntensity = range[ 0 ];
				p.maxIntensity = range[ 1 ];
				p.octaves = 2;
				p.anisotropy = ScaleSpace.anisotropy( view( sheared ), opened.mipmapTransform, Double.NaN );

				noMask = DoGScaleSpace.computeDoGScaleSpace( canvas, new FinalInterval( opened.img ), new FinalInterval( opened.img ), null, p, service );
			}
			else
			{
				noMask = DoGImgLib2.computeDoG( canvas, null, new FinalInterval( opened.img ), SIGMA, THRESHOLD, 1, false, true, range[ 0 ], range[ 1 ], service );
			}

			int atFaces = 0;

			for ( final InterestPoint p : noMask )
			{
				final InterestPoint q = nearest( t, modelTruth, world( modelSheared, p ) );

				if ( q == null || distance( world( modelSheared, p ), world( modelTruth, q ) ) > 1.0 )
					++atFaces;
			}

			IOFunctions.println( name + " WITHOUT the mask: " + noMask.size() + " points on the canvas, " + atFaces + " of them are no point of the ground truth (the step to the padding); with the mask: " + s.size() + " points, none of them" );

			assertTrue( atFaces >= 20, name + ": without the mask the slanted faces are detected: " + atFaces );
		}

		//
		// the noise floor of the sheared view is the one of the ground truth
		//
		final NoiseFloor.Pooled floorTruth = NoiseFloor.estimate( truth.getSequenceDescription().getImgLoader(), Collections.singletonList( view( truth ) ), full, SIGMA, LaPlaceFunctions.computeK( 4 ),
				( vd, m ) -> DownsampleTools.anisotropyDoG( vd, m, Double.NaN ), Double.NaN, Double.NaN, NoiseFloor.defaultNumBlocks, new int[] { 32, 32, 16 }, NoiseFloor.defaultSeed, service );
		final NoiseFloor.Pooled floorSheared = NoiseFloor.estimate( sheared.getSequenceDescription().getImgLoader(), Collections.singletonList( view( sheared ) ), full, SIGMA, LaPlaceFunctions.computeK( 4 ),
				( vd, m ) -> DownsampleTools.anisotropyDoG( vd, m, Double.NaN ), Double.NaN, Double.NaN, NoiseFloor.defaultNumBlocks, new int[] { 32, 32, 16 }, NoiseFloor.defaultSeed, service );

		// as the detection would estimate it without the valid region: random blocks of the canvas, the step to the padding in them
		@SuppressWarnings( "unchecked" )
		final NoiseFloor.Estimate floorCanvas = NoiseFloor.estimate( opened.img, range[ 0 ], range[ 1 ], SIGMA, LaPlaceFunctions.computeK( 4 ), null, NoiseFloor.defaultNumBlocks, new int[] { 32, 32, 16 }, NoiseFloor.defaultSeed, service );

		IOFunctions.println( "noise floor of the ground truth: " + floorTruth.perView.get( VIEW ) + "\nnoise floor of the sheared view: " + floorSheared.perView.get( VIEW ) + "\nnoise floor of its canvas without the valid region: " + floorCanvas );

		// the two are not the same voxels (the volume is larger than the stack that was cut from it, and so is its range)
		assertEquals( floorTruth.floor(), floorSheared.floor(), 0.1 * floorTruth.floor(), "the noise floor of the sheared view" );
		assertEquals( 16, floorSheared.perView.get( VIEW ).numBlocks );
		assertTrue( floorSheared.perView.get( VIEW ).numSamples > 20000 );

		// without the valid region the estimate is of the step to the padding, not of the noise
		assertTrue( floorCanvas.floor > 1.5 * floorTruth.floor() );

		// the same voxels: the ground truth with the valid region of the sheared view (the footprint as a mask) gives
		// exactly the floor of the sheared view, the padding has no part in it
		@SuppressWarnings( "unchecked" )
		final NoiseFloor.Estimate sameVoxels = NoiseFloor.estimate( DownsampleTools.openAndDownsample( truth.getSequenceDescription().getImgLoader(), view( truth ), full, false ).getA(), valid, range[ 0 ], range[ 1 ], SIGMA, LaPlaceFunctions.computeK( 4 ), null,
				NoiseFloor.defaultNumBlocks, new int[] { 32, 32, 16 }, NoiseFloor.defaultSeed, service );

		assertEquals( sameVoxels.floor, floorSheared.floor(), 0.0, "the noise floor of the same voxels of the ground truth" );
		assertEquals( sameVoxels.numSamples, floorSheared.perView.get( VIEW ).numSamples );

		service.shutdown();
	}

	/**
	 * A fractional shear (-2.6 px per plane, the loader shifts by -3 and 0.4 px per plane are left to the calibration),
	 * every plane of the raw stack resampled along x: the sheared view gives the beads of the ground truth at their
	 * world positions (through the calibrations of the two views), with nearly the same response, and nothing else.
	 */
	@Test
	public void fractionalShear() throws Exception
	{
		final long[] raw = new long[] { 120, 72, 40 };
		final double shear = -2.6;

		// raw pixel (0, 0, 0) lies at 'shift' in the volume, so that the last plane starts at 0
		final double shift = -shear * ( raw[ 2 ] - 1 );
		final long[] dim = new long[] { raw[ 0 ] + ( long ) Math.ceil( shift ) + 2, raw[ 1 ], raw[ 2 ] };
		final double[][] beads = beads( dim, 70, 31 );
		final Img< UnsignedShortType > volume = volume( dim, beads, 2.0, 1.3, 32 );
		final Img< UnsignedShortType > stack = rawStack( volume, raw, shear, shift );

		// world x = 0 is raw pixel (0, 0, 0) for both
		final SpimData2 truth = dataset( tempDir.resolve( "truth" ), volume, new int[] { 1 }, Double.NaN, -shift );
		final SpimData2 sheared = dataset( tempDir.resolve( "sheared" ), stack, new int[] { 1 }, shear, 0 );

		final ShearGeometry geometry = ShearGeometry.of( view( sheared ).getViewSetup() );

		assertArrayEquals( new long[] { -3, 0 }, geometry.level0().integerShear() );
		assertEquals( 0.4, geometry.leftover()[ 0 ], 1e-12 );
		assertEquals( 5.71, geometry.level0().skew( VOXEL ), 0.01, "the skew of the canvas" );

		final ExecutorService service = Threads.createFixedExecutorService( 4 );
		final long[] full = new long[] { 1, 1, 1 };
		final float[] range = FusionTools.minMax( stack, service );
		final ValidRegion valid = validRegion( sheared, full );
		final AffineTransform3D modelTruth = model( truth ), modelSheared = model( sheared );

		for ( final boolean scaleSpace : new boolean[] { false, true } )
		{
			final String name = scaleSpace ? "scale space" : "DoG";

			final List< InterestPoint > t = scaleSpace ? scaleSpace( truth, full, THRESHOLD, range[ 0 ], range[ 1 ], false ) : dog( truth, full, THRESHOLD, 1, range[ 0 ], range[ 1 ], false );
			final List< InterestPoint > s = scaleSpace ? scaleSpace( sheared, full, THRESHOLD, Double.NaN, Double.NaN, false ) : dog( sheared, full, THRESHOLD, 1, Double.NaN, Double.NaN, false );

			double maxDistance = 0, sumDistance = 0, minResponse = Double.MAX_VALUE, maxResponse = 0, sumResponse = 0;
			final double[] bias = new double[ 3 ];
			int found = 0, inside = 0;

			for ( final InterestPoint p : s )
			{
				final InterestPoint q = nearest( t, modelTruth, world( modelSheared, p ) );

				assertTrue( valid.isValidAround( pixel( p, full ), 1 ), name + ": a point next to the padding" );
				assertTrue( q != null && distance( world( modelSheared, p ), world( modelTruth, q ) ) < 0.5, name + ": a point of the sheared view that the ground truth does not have: " + java.util.Arrays.toString( p.getL() ) );
			}

			for ( final InterestPoint p : t )
			{
				// where the point of the ground truth is in the canvas of the sheared view
				final double[] w = world( modelTruth, p ), c = new double[ 3 ];
				modelSheared.applyInverse( c, w );

				if ( !valid.isValidAround( new long[] { Math.round( c[ 0 ] ), Math.round( c[ 1 ] ), Math.round( c[ 2 ] ) }, 6 ) )
					continue;

				++inside;

				final InterestPoint q = nearest( s, modelSheared, w );

				if ( q == null || distance( world( modelSheared, q ), w ) > 0.5 )
					fail( name + ": a point of the ground truth inside the footprint is missing in the sheared view: " + java.util.Arrays.toString( p.getL() ) );

				final double[] v = world( modelSheared, q );
				final double d = distance( v, w );

				maxDistance = Math.max( maxDistance, d );
				sumDistance += d;

				for ( int i = 0; i < 3; ++i )
					bias[ i ] += v[ i ] - w[ i ];

				final double ratio = q.getResponse() / p.getResponse();

				minResponse = Math.min( minResponse, ratio );
				maxResponse = Math.max( maxResponse, ratio );
				sumResponse += ratio;

				++found;
			}

			IOFunctions.println( name + ", shear " + shear + ": " + t.size() + " points in the ground truth, " + inside + " of them well inside the footprint; " + s.size() + " in the sheared view, all of them in the ground truth. The " + found +
					" inside: distance mean " + ( sumDistance / found ) + " px, max " + maxDistance + " px, mean offset (" + ( bias[ 0 ] / found ) + ", " + ( bias[ 1 ] / found ) + ", " + ( bias[ 2 ] / found / 4 ) + ") px; response sheared / truth mean " +
					( sumResponse / found ) + ", " + minResponse + " .. " + maxResponse );

			// the fit of the scale space (in space and scale, without a blur along z at the fine levels) is less exact
			assertTrue( found >= 15 && s.size() >= found );
			assertTrue( maxDistance < ( scaleSpace ? 0.3 : 0.15 ), name + ": positions differ by " + maxDistance );
			assertTrue( sumDistance / found < 0.1, name + ": positions differ by " + ( sumDistance / found ) + " on average" );
			assertTrue( Math.abs( bias[ 0 ] / found ) < 0.03 && Math.abs( bias[ 1 ] / found ) < 0.03 && Math.abs( bias[ 2 ] / found / 4 ) < 0.03, name + ": the positions are biased" );
			assertTrue( minResponse > 0.93 && maxResponse < 1.03, name + ": responses " + minResponse + " .. " + maxResponse );
		}

		service.shutdown();
	}

	/**
	 * The skew limit of the detection. A shear of 6 px per plane with the levels (1,1,1), (2,2,1) and (4,4,1): level
	 * (4,4,1) rounds its 1.5 px to 2 and is skewed by 26.6 degrees, the others are not skewed. Asked for (4,4,1), the
	 * detection reads level (2,2,1) and halves it on the fly, and finds the beads at their positions; with a limit
	 * above the skew, and for every request within the limit, it reads the level it always read.
	 */
	@Test
	public void skewLimit() throws Exception
	{
		final long[] raw = new long[] { 240, 160, 32 };
		final int shear = 6;

		final long[] dim = new long[] { raw[ 0 ] + shear * ( raw[ 2 ] - 1 ), raw[ 1 ], raw[ 2 ] };
		final double[][] beads = beads( new long[] { dim[ 0 ] / 2, dim[ 1 ] / 2, dim[ 2 ] }, 50, 41 );

		// far apart, and 6 px wide: 1.5 px at (4,4,1)
		for ( final double[] b : beads )
		{
			b[ 0 ] *= 2;
			b[ 1 ] *= 2;
		}

		final Img< UnsignedShortType > volume = volume( dim, beads, 6.0, 1.3, 42 );
		final Img< UnsignedShortType > stack = rawStack( volume, raw, shear, 0 );

		final SpimData2 truth = dataset( tempDir.resolve( "truth" ), volume, new int[] { 1, 2, 4 }, Double.NaN, 0 );
		final SpimData2 sheared = dataset( tempDir.resolve( "sheared" ), stack, new int[] { 1, 2, 4 }, shear, 0 );

		final ShearViewerImgLoader loader = ( ShearViewerImgLoader ) sheared.getSequenceDescription().getImgLoader();

		assertEquals( 0.0, loader.getSetupImgLoader( 0 ).getLevelGeometry( 0 ).skew( VOXEL ), 1e-9 );
		assertEquals( 0.0, loader.getSetupImgLoader( 0 ).getLevelGeometry( 1 ).skew( VOXEL ), 1e-9 );
		assertEquals( 26.565, loader.getSetupImgLoader( 0 ).getLevelGeometry( 2 ).skew( VOXEL ), 1e-3 );
		assertEquals( 20.0, DownsampleTools.defaultMaxDetectionSkew, 0.0 );

		final long[] ds = new long[] { 4, 4, 1 };

		// (4,4,1) is too skewed: level (2,2,1), halved in x and y
		final DownsampleTools.Opened opened = DownsampleTools.openAndDownsampleDetailed( loader, view( sheared ), ds, false );

		assertEquals( 1, opened.level );
		assertArrayEquals( new double[] { 2, 2, 1 }, opened.levelFactors );
		assertArrayEquals( new int[] { 1, 1, 0 }, opened.halvings );
		assertArrayEquals( loader.getSetupImgLoader( 0 ).getImageSize( 0, 1 ).dimensionsAsLongArray(), opened.levelSize );
		assertArrayEquals( new long[] { opened.levelSize[ 0 ] / 2, opened.levelSize[ 1 ] / 2, opened.levelSize[ 2 ] }, opened.img.dimensionsAsLongArray() );

		// its transform: the transform of level (2,2,1), which carries no shear, and the halving
		final AffineTransform3D expected = loader.getSetupImgLoader( 0 ).getMipmapTransforms()[ 1 ].copy();
		expected.concatenate( scale( 2, 2, 1 ) );
		assertArrayEquals( expected.getRowPackedCopy(), opened.mipmapTransform.getRowPackedCopy(), 0.0 );
		assertArrayEquals( expected.getRowPackedCopy(), DownsampleTools.getMipMapTransform( loader, view( sheared ), ds ).getRowPackedCopy(), 0.0 );
		assertArrayEquals( expected.getRowPackedCopy(), DownsampleTools.openAndDownsample( loader, view( sheared ), ds, false ).getB().getRowPackedCopy(), 0.0 );

		// requests within the limit, and the view that is not sheared, read the level they always read
		assertEquals( 1, DownsampleTools.openAndDownsampleDetailed( loader, view( sheared ), new long[] { 2, 2, 1 }, false ).level );
		assertEquals( 0, DownsampleTools.openAndDownsampleDetailed( loader, view( sheared ), new long[] { 1, 1, 1 }, false ).level );
		assertArrayEquals( new int[] { 0, 0, 1 }, DownsampleTools.openAndDownsampleDetailed( loader, view( sheared ), new long[] { 2, 2, 2 }, false ).halvings );
		assertEquals( 2, DownsampleTools.openAndDownsampleDetailed( truth.getSequenceDescription().getImgLoader(), view( truth ), ds, false ).level );
		assertEquals( 2, DownsampleTools.levelWithinSkewLimit( truth.getSequenceDescription().getImgLoader(), view( truth ), 2, 20, true ) );
		assertEquals( 1, DownsampleTools.levelWithinSkewLimit( loader, view( sheared ), 2, 20, true ) );
		assertEquals( 2, DownsampleTools.levelWithinSkewLimit( loader, view( sheared ), 2, 27, true ) );

		// no level within the limit: the requested one, with a warning
		assertEquals( 2, DownsampleTools.levelWithinSkewLimit( loader, view( sheared ), 2, -1, true ) );

		final ExecutorService service = Threads.createFixedExecutorService( 4 );
		final float[] range = FusionTools.minMax( stack, service );
		final AffineTransform3D modelTruth = model( truth ), modelSheared = model( sheared );
		final ValidRegion valid = ValidRegion.of( view( sheared ), opened );

		assertFalse( valid.isEverything() );

		for ( final double limit : new double[] { 20, 30 } )
		{
			DownsampleTools.defaultMaxDetectionSkew = limit;

			try
			{
				// with a limit of 30 degrees the skewed level (4,4,1) itself is read
				assertEquals( limit == 20 ? 1 : 2, DownsampleTools.openAndDownsampleDetailed( loader, view( sheared ), ds, false ).level );

				for ( final boolean scaleSpace : new boolean[] { false, true } )
				{
					final String name = ( scaleSpace ? "scale space" : "DoG" ) + " at (4,4,1), skew limit " + limit;
					final List< InterestPoint > s = scaleSpace ? scaleSpace( sheared, ds, 0.01, range[ 0 ], range[ 1 ], false ) : dog( sheared, ds, 0.01, 1, range[ 0 ], range[ 1 ], false );

					// every bead that lies well inside the raw stack is found at its position (the world position of volume pixel p is the one of the ground truth)
					double maxDistance = 0, sumDistance = 0;
					int inside = 0;

					for ( final double[] b : beads )
					{
						final double x = b[ 0 ] - shear * b[ 2 ];

						if ( x < 30 || x > raw[ 0 ] - 31 || b[ 1 ] < 30 || b[ 1 ] > raw[ 1 ] - 31 || b[ 2 ] < 4 || b[ 2 ] > raw[ 2 ] - 5 )
							continue;

						final double[] w = new double[ 3 ];
						modelTruth.apply( b, w );

						final InterestPoint q = nearest( s, modelSheared, w );

						if ( q == null || distance( world( modelSheared, q ), w ) > 1.5 )
							fail( name + ": the bead at " + java.util.Arrays.toString( b ) + " is not found, the closest point is " + ( q == null ? "none" : java.util.Arrays.toString( world( modelSheared, q ) ) + " for " + java.util.Arrays.toString( w ) ) );

						maxDistance = Math.max( maxDistance, distance( world( modelSheared, q ), w ) );
						sumDistance += distance( world( modelSheared, q ), w );
						++inside;
					}

					// and nothing but beads
					int noBead = 0;

					for ( final InterestPoint p : s )
					{
						double nearest = Double.MAX_VALUE;

						for ( final double[] b : beads )
						{
							final double[] w = new double[ 3 ];
							modelTruth.apply( b, w );
							nearest = Math.min( nearest, distance( world( modelSheared, p ), w ) );
						}

						if ( nearest > 3 )
							++noBead;
					}

					IOFunctions.println( name + ": " + s.size() + " points, " + inside + " beads well inside the stack found within " + maxDistance + " px (mean " + ( sumDistance / inside ) + " px) of their positions, " + noBead + " points are no bead" );

					assertTrue( inside >= 10, name + ": beads inside " + inside );
					assertEquals( 0, noBead, name + ": points that are no bead" );
				}
			}
			finally
			{
				DownsampleTools.defaultMaxDetectionSkew = 20.0;
			}
		}

		service.shutdown();
	}

	static AffineTransform3D scale( final double x, final double y, final double z )
	{
		final AffineTransform3D t = new AffineTransform3D();
		t.set( x, 0, 0, 0, 0, y, 0, 0, 0, 0, z, 0 );

		return t;
	}
}
