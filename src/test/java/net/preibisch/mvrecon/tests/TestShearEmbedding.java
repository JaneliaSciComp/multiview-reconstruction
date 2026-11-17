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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.sequence.ViewDescription;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.img.Img;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.WrappedImgLoaders;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.interestpointembedding.DetectionScale;
import net.preibisch.mvrecon.process.interestpointembedding.EmbeddingModel.Contract;
import net.preibisch.mvrecon.process.interestpointembedding.InterestPointEmbedding;
import net.preibisch.mvrecon.process.interestpointembedding.PatchExtractor;
import net.preibisch.mvrecon.process.interestpointembedding.PatchExtractor.Pyramid;

/**
 * The cubes that the embedding samples around the interest points of a sheared (stage-scanned) view
 * ({@link PatchExtractor}) against the cubes of the same data unsheared. As in {@link TestShearDetection}, a deskewed
 * ground-truth volume of noise and beads is written twice: as an ordinary view, and as the raw sheared stack that a
 * stage scan of it gives, served by the image loader for sheared views; both with the levels (1,1,1), (2,2,1) and
 * (4,4,1). The cube of a point of the sheared view must be the cube of the same point of the ground truth, at every
 * level, and must have no sample that was interpolated from the zero padding of the canvas.
 */
public class TestShearEmbedding
{
	@TempDir
	Path tempDir;

	static final long[] VOLUME = new long[] { 260, 56, 24 };
	static final long[] RAW = new long[] { 168, 56, 24 };
	static final int[] FACTORS = new int[] { 1, 2, 4 };
	static final String LABEL = "beads";

	/** extents 4, 8 and 16 sigma with 8 samples per edge and sigma 2: spacings of 1, 2 and 4 px, read from the levels 0, 1 and 2 */
	static Contract contract() throws Exception
	{
		return TestInterestPointEmbedding.contract( new double[] { 4, 8, 16 }, 8, 4, "fp", "detection" );
	}

	static Img< UnsignedShortType > volume()
	{
		return volume( 1.8, 1.2 );
	}

	/** the ground truth: noise and beads of the given size (sigma in px and in planes) */
	static Img< UnsignedShortType > volume( final double sigmaXY, final double sigmaZ )
	{
		return TestShearDetection.volume( VOLUME, TestShearDetection.beads( VOLUME, 150, 5 ), sigmaXY, sigmaZ, 7 );
	}

	/** the cubes of points of the one view of a dataset, given in the pixels of its image */
	static float[] cubes( final SpimData2 data, final Pyramid pyramid, final Contract contract, final List< double[] > points )
	{
		final PatchExtractor extractor = new PatchExtractor( pyramid, TestShearDetection.VOXEL, new DetectionScale( 2, 1 ), contract, false );
		final PatchExtractor.Sampler sampler = extractor.sampler();
		final float[] patches = new float[ points.size() * contract.patchSize() ];

		for ( int i = 0; i < points.size(); ++i )
			sampler.extract( new InterestPoint( i, points.get( i ) ), patches, i * contract.patchSize() );

		return patches;
	}

	static Pyramid pyramid( final SpimData2 data )
	{
		return Pyramid.of( data.getSequenceDescription().getImgLoader(), TestShearDetection.view( data ) );
	}

	/** points of the ground truth (in its pixels) whose raw pixel of the sheared stack is at least {@code margin} px inside along x */
	static List< double[] > points( final int n, final double shear, final double shift, final double margin, final long seed )
	{
		final Random rnd = new Random( seed );
		final ArrayList< double[] > points = new ArrayList<>();

		while ( points.size() < n )
		{
			final double z = 2 + rnd.nextDouble() * ( RAW[ 2 ] - 5 );
			final double rawX = margin + rnd.nextDouble() * ( RAW[ 0 ] - 1 - 2 * margin );

			points.add( new double[] { rawX + shear * z + shift, 18 + rnd.nextDouble() * 20, z } );
		}

		return points;
	}

	/** the beads of the ground truth (in its pixels) whose raw pixel of the sheared stack is at least {@code margin} px inside along x */
	static List< double[] > beads( final double shear, final double shift, final double margin )
	{
		final ArrayList< double[] > points = new ArrayList<>();

		for ( final double[] bead : TestShearDetection.beads( VOLUME, 150, 5 ) )
		{
			final double rawX = bead[ 0 ] - shear * bead[ 2 ] - shift;

			if ( rawX >= margin && rawX <= RAW[ 0 ] - 1 - margin && bead[ 1 ] >= 18 && bead[ 1 ] <= 38 && bead[ 2 ] >= 2 && bead[ 2 ] <= RAW[ 2 ] - 3 )
				points.add( bead.clone() );
		}

		return points;
	}

	/** the points of the ground truth in the pixels of the image of the sheared view (its level-0 canvas) */
	static List< double[] > inCanvas( final List< double[] > points, final ShearGeometry geometry, final double shift )
	{
		final AffineTransform3D trueToCanvas = geometry.canvasToTrue().inverse();
		final ArrayList< double[] > canvas = new ArrayList<>();

		for ( final double[] p : points )
		{
			final double[] c = new double[ 3 ];
			trueToCanvas.apply( new double[] { p[ 0 ] - shift, p[ 1 ], p[ 2 ] }, c );
			canvas.add( c );
		}

		return canvas;
	}

	/** { number of samples that are finite in both, largest absolute difference, RMS difference, RMS of the reference around its mean } */
	static double[] compare( final float[] reference, final float[] cubes, final int from, final int to )
	{
		double max = 0, sum2 = 0, mean = 0, var = 0;
		int n = 0;

		for ( int i = from; i < to; ++i )
			if ( Float.isFinite( reference[ i ] ) && Float.isFinite( cubes[ i ] ) )
			{
				final double d = Math.abs( reference[ i ] - cubes[ i ] );
				max = Math.max( max, d );
				sum2 += d * d;
				mean += reference[ i ];
				++n;
			}

		mean /= n;

		for ( int i = from; i < to; ++i )
			if ( Float.isFinite( reference[ i ] ) && Float.isFinite( cubes[ i ] ) )
				var += ( reference[ i ] - mean ) * ( reference[ i ] - mean );

		return new double[] { n, max, Math.sqrt( sum2 / n ), Math.sqrt( var / n ) };
	}

	/**
	 * Whole-numbered shears, positive and negative (the canvas then has an offset): the canvas of every level holds
	 * the ground truth pixel by pixel inside the footprint, so the cubes are the cubes of the ground truth, sample by
	 * sample, at all three levels; a sample is NaN exactly where one of the pixels it is interpolated from is padding.
	 */
	@Test
	public void wholeNumberedShear() throws Exception
	{
		final Img< UnsignedShortType > volume = volume();
		final SpimData2 truth = TestShearDetection.dataset( tempDir.resolve( "truth" ), volume, FACTORS, Double.NaN, 0 );
		final Contract contract = contract();
		final int size = contract.patchSize(), cube = size / 3;

		for ( final double shear : new double[] { 4, -4 } )
		{
			// raw pixel (x, y, z) is the ground truth at x + shear * z + shift
			final double shift = shear < 0 ? -shear * ( RAW[ 2 ] - 1 ) : 0;
			final SpimData2 sheared = TestShearDetection.dataset( tempDir.resolve( "sheared" + ( int ) shear ), TestShearDetection.rawStack( volume, RAW, shear, shift ), FACTORS, shear, 0 );
			final ShearGeometry geometry = ShearGeometry.of( TestShearDetection.view( sheared ).getViewSetup() );
			final Pyramid pyramid = pyramid( sheared );

			assertTrue( pyramid.isSheared() );
			assertEquals( 3, pyramid.numLevels() );
			assertNotNull( pyramid.valid( 0 ) );
			assertFalse( pyramid( truth ).isSheared() );
			assertNull( pyramid( truth ).valid( 0 ) );

			// points well inside, and points at the slanted faces
			final List< double[] > points = points( 40, shear, shift, 24, 11 );
			points.addAll( points( 40, shear, shift, 0, 12 ) );

			final float[] reference = cubes( truth, pyramid( truth ), contract, points );
			final float[] cubes = cubes( sheared, pyramid, contract, inCanvas( points, geometry, shift ) );

			int finite = 0, padding = 0;

			for ( int i = 0; i < cubes.length; ++i )
			{
				if ( Float.isNaN( cubes[ i ] ) )
				{
					// the ground truth is larger than the stack: there it has data
					if ( Float.isFinite( reference[ i ] ) )
						++padding;

					continue;
				}

				// never a value that the padding went into
				assertTrue( Float.isFinite( reference[ i ] ) );
				assertEquals( reference[ i ], cubes[ i ], 1e-2, "shear " + shear + ", point " + i / size + ", extent " + ( i % size ) / cube + ", sample " + i % cube );
				++finite;
			}

			assertTrue( finite > 0.7 * cubes.length, finite + " of " + cubes.length );
			assertTrue( padding > 1000, "samples at the slanted faces: " + padding );

			// the points well inside: every sample of the two finest cubes (the coarsest reaches beyond the first and last plane)
			for ( int p = 0; p < 40; ++p )
				for ( int i = 0; i < 2 * cube; ++i )
					assertTrue( Float.isFinite( cubes[ p * size + i ] ), "point " + p + ", sample " + i );

			// the finest cube (level 0, 1 px and a quarter of a plane apart): NaN exactly where a pixel it reads is padding
			final AffineTransform3D trueToCanvas = geometry.canvasToTrue().inverse();
			final long[] canvasSize = geometry.level0().canvasSize();
			final long n = geometry.level0().integerShear( 0 ), offset = geometry.level0().canvasOffset()[ 0 ];

			for ( int p = 0; p < points.size(); ++p )
				for ( int iz = 0; iz < 8; ++iz )
					for ( int iy = 0; iy < 8; ++iy )
						for ( int ix = 0; ix < 8; ++ix )
						{
							final double[] c = new double[ 3 ];
							trueToCanvas.apply( new double[] { points.get( p )[ 0 ] - shift + ( ix - 3.5 ), points.get( p )[ 1 ] + ( iy - 3.5 ), points.get( p )[ 2 ] + ( iz - 3.5 ) * 0.25 }, c );

							boolean valid = c[ 0 ] >= 0 && c[ 0 ] <= canvasSize[ 0 ] - 1 && c[ 1 ] >= 0 && c[ 1 ] <= canvasSize[ 1 ] - 1 && c[ 2 ] >= 0 && c[ 2 ] <= canvasSize[ 2 ] - 1;

							final long x0 = ( long ) Math.floor( c[ 0 ] ), z0 = ( long ) Math.floor( c[ 2 ] );

							for ( long z = z0; valid && z <= ( c[ 2 ] > z0 ? z0 + 1 : z0 ); ++z )
								for ( long x = x0; x <= ( c[ 0 ] > x0 ? x0 + 1 : x0 ); ++x )
									valid &= x - n * z - offset >= 0 && x - n * z - offset <= RAW[ 0 ] - 1;

							assertEquals( valid, Float.isFinite( cubes[ p * size + ( iz * 8 + iy ) * 8 + ix ] ), "shear " + shear + ", point " + p + ", sample " + ix + ", " + iy + ", " + iz );
						}
		}
	}

	/**
	 * A fractional shear (3.4 px per plane; the levels have the integer shears 3, 2 and 1 and the leftovers 0.4, -0.3
	 * and -0.15) and a fractional position of the stack: every plane of the raw stack is the ground truth resampled
	 * along x, and the blocks that its levels average are not the blocks of the levels of the ground truth, so the cubes
	 * agree up to that resampling, at every level: closely for structures that every level samples well (beads of sigma
	 * 4 px), less so for structures smaller than the pixels of a level (beads of sigma 1.8 px at the level (4,4,1), which
	 * aliases them). Sampled as if the canvas were the true frame (the leftover and the level transforms ignored) they
	 * do not agree.
	 */
	@Test
	public void fractionalShear() throws Exception
	{
		final double shear = 3.4, shift = 0.3;

		// { sigma of the beads in px, largest RMS difference relative to the RMS of the cubes around their mean, per level }
		for ( final double[] beads : new double[][] { { 4.0, 0.06, 0.06, 0.15 }, { 1.8, 0.08, 0.10, 0.30 } } )
		{
		final Img< UnsignedShortType > volume = volume( beads[ 0 ], beads[ 0 ] / 1.5 );
		final SpimData2 truth = TestShearDetection.dataset( tempDir.resolve( "truth" + beads[ 0 ] ), volume, FACTORS, Double.NaN, 0 );
		final SpimData2 sheared = TestShearDetection.dataset( tempDir.resolve( "sheared" + beads[ 0 ] ), TestShearDetection.rawStack( volume, RAW, shear, shift ), FACTORS, shear, 0 );
		final ShearGeometry geometry = ShearGeometry.of( TestShearDetection.view( sheared ).getViewSetup() );
		final Contract contract = contract();
		final int size = contract.patchSize(), cube = size / 3;

		// the beads, where the cubes have structure (elsewhere they hold noise)
		final List< double[] > points = beads( shear, shift, 24 );
		final List< double[] > canvas = inCanvas( points, geometry, shift );

		assertTrue( points.size() >= 20, "beads inside: " + points.size() );

		final float[] reference = cubes( truth, pyramid( truth ), contract, points );
		final float[] cubes = cubes( sheared, pyramid( sheared ), contract, canvas );

		// the canvas as if it were an ordinary image: what the extractor did before it knew sheared views
		final ShearViewerImgLoader loader = WrappedImgLoaders.find( sheared.getSequenceDescription().getImgLoader(), ShearViewerImgLoader.class );
		final Pyramid naive = new Pyramid(
				loader.getSetupImgLoader( 0 ).getMipmapResolutions(),
				level -> ( RandomAccessibleInterval< ? > ) loader.getSetupImgLoader( 0 ).getImage( 0, level ) );

		final float[] naiveCubes = cubes( sheared, naive, contract, canvas );

		for ( int c = 0; c < 3; ++c )
		{
			double n = 0, max = 0, rms2 = 0, signal2 = 0, naiveRms2 = 0;

			for ( int p = 0; p < points.size(); ++p )
			{
				final double[] d = compare( reference, cubes, p * size + c * cube, p * size + ( c + 1 ) * cube );
				final double[] dNaive = compare( reference, naiveCubes, p * size + c * cube, p * size + ( c + 1 ) * cube );

				n += d[ 0 ];
				max = Math.max( max, d[ 1 ] );
				rms2 += d[ 2 ] * d[ 2 ] / points.size();
				signal2 += d[ 3 ] * d[ 3 ] / points.size();
				naiveRms2 += dNaive[ 2 ] * dNaive[ 2 ] / points.size();
			}

			final double rms = Math.sqrt( rms2 ), signal = Math.sqrt( signal2 ), naiveRms = Math.sqrt( naiveRms2 );

			System.out.println( "fractional shear, beads of sigma " + beads[ 0 ] + " px, extent " + contract.extents()[ c ] + " (level " + c + "): " + ( long ) n + " samples, RMS difference " + rms + " (largest " + max + ") = " + rms / signal + " of the RMS of the cubes around their mean (" + signal + "); ignoring the leftover and the level transforms: RMS difference " + naiveRms );

			// the two finest cubes lie inside the stack
			if ( c < 2 )
				assertEquals( points.size() * cube, ( long ) n );

			assertTrue( rms < beads[ 1 + c ] * signal, "beads of sigma " + beads[ 0 ] + ", extent " + c + ": RMS difference " + rms + ", signal " + signal );
			assertTrue( rms < 0.5 * naiveRms, "beads of sigma " + beads[ 0 ] + ", extent " + c + ": RMS difference " + rms + ", naive " + naiveRms );
		}
		}
	}

	/**
	 * The geometry alone, on a ground truth that is linear in x, y and z (8 per px of x): resampling a plane along x,
	 * averaging blocks of any alignment and interpolating are exact for it, so the cubes of the sheared view must be the
	 * cubes of the ground truth at every level up to the rounding of the stored pixels (half a unit per value), for
	 * fractional shears of both signs, for a shear whose leftover is half a pixel at the coarsest level (2), and for one
	 * that is all leftover (0.3: the canvas is the raw stack). A position that is off by a tenth of a pixel would show.
	 */
	@Test
	public void linearImage() throws Exception
	{
		final Img< UnsignedShortType > volume = net.imglib2.img.array.ArrayImgs.unsignedShorts( VOLUME );
		final net.imglib2.Cursor< UnsignedShortType > cursor = volume.localizingCursor();

		while ( cursor.hasNext() )
		{
			cursor.fwd();
			cursor.get().set( 8 * cursor.getIntPosition( 0 ) + 10 * cursor.getIntPosition( 1 ) + 100 * cursor.getIntPosition( 2 ) );
		}

		final SpimData2 truth = TestShearDetection.dataset( tempDir.resolve( "truth" ), volume, FACTORS, Double.NaN, 0 );
		final Contract contract = contract();
		final int size = contract.patchSize(), cube = size / 3;

		// { shear, where raw pixel 0 is in the ground truth }
		for ( final double[] s : new double[][] { { 3.4, 0.3 }, { -3.4, 3.4 * ( RAW[ 2 ] - 1 ) + 0.3 }, { 2, 0 }, { 0.3, 5.25 } } )
		{
			final double shear = s[ 0 ], shift = s[ 1 ];
			final SpimData2 sheared = TestShearDetection.dataset( tempDir.resolve( "sheared" + shear ), TestShearDetection.rawStack( volume, RAW, shear, shift ), FACTORS, shear, 0 );
			final ShearGeometry geometry = ShearGeometry.of( TestShearDetection.view( sheared ).getViewSetup() );

			final List< double[] > points = points( 60, shear, shift, 10, 51 );

			final float[] reference = cubes( truth, pyramid( truth ), contract, points );
			final float[] cubes = cubes( sheared, pyramid( sheared ), contract, inCanvas( points, geometry, shift ) );

			for ( int c = 0; c < 3; ++c )
			{
				double max = 0;
				long n = 0;

				for ( int p = 0; p < points.size(); ++p )
				{
					final double[] d = compare( reference, cubes, p * size + c * cube, p * size + ( c + 1 ) * cube );

					n += ( long ) d[ 0 ];
					max = Math.max( max, d[ 1 ] );
				}

				System.out.println( "linear image, shear " + shear + ", extent " + contract.extents()[ c ] + " (level " + c + "): " + n + " samples, largest difference " + max + " (8 per px of x)" );

				assertTrue( n > 0.5 * points.size() * cube, "shear " + shear + ", extent " + c + ": " + n + " samples" );
				assertTrue( max <= 0.75, "shear " + shear + ", extent " + c + ": largest difference " + max );
			}
		}
	}

	/**
	 * A view that is not sheared: the pyramid with the valid region of the view gives the very floats of the pyramid
	 * without. And a sheared view setup whose images do not come from the loader of sheared views is refused.
	 */
	@Test
	public void otherViews() throws Exception
	{
		final Img< UnsignedShortType > volume = volume();
		final SpimData2 truth = TestShearDetection.dataset( tempDir.resolve( "truth" ), volume, FACTORS, Double.NaN, 0 );
		final Contract contract = contract();

		final List< double[] > points = points( 30, 0, 0, 0, 31 );
		points.add( new double[] { 1.5, 2.25, 0.5 } );
		points.add( new double[] { 258.75, 54, 23 } );

		final ViewDescription vd = TestShearDetection.view( truth );
		final float[] a = cubes( truth, Pyramid.of( truth.getSequenceDescription().getImgLoader(), vd ), contract, points );
		final float[] b = cubes( truth, Pyramid.of( truth.getSequenceDescription().getImgLoader(), TestShearDetection.VIEW ), contract, points );

		assertTrue( Arrays.equals( a, b ) );

		int nan = 0;
		for ( final float v : a )
			if ( Float.isNaN( v ) )
				++nan;

		assertTrue( nan > 0 && nan < a.length / 2 );

		// a dataset served by the loader of sheared views is recognised by the view alone
		final SpimData2 sheared = TestShearDetection.dataset( tempDir.resolve( "sheared" ), TestShearDetection.rawStack( volume, RAW, 4, 0 ), FACTORS, 4, 0 );

		assertTrue( Pyramid.of( sheared.getSequenceDescription().getImgLoader(), TestShearDetection.VIEW ).isSheared() );

		// the raw stacks below it are not the images of the sheared view
		final ShearViewerImgLoader loader = ( ShearViewerImgLoader ) sheared.getSequenceDescription().getImgLoader();

		assertThrows( IllegalArgumentException.class, () -> Pyramid.of( loader.getUnderlyingImgLoader(), TestShearDetection.view( sheared ) ) );
	}

	/**
	 * Through the embedding itself: the rows of the points of a sheared view are the rows of the same points of the
	 * ground truth (a model that takes the mean of the finite samples of every cube)
	 */
	@Test
	public void embedding() throws Exception
	{
		final double shear = 4;

		final Img< UnsignedShortType > volume = volume();
		final SpimData2 truth = TestShearDetection.dataset( tempDir.resolve( "truth" ), volume, FACTORS, Double.NaN, 0 );
		final SpimData2 sheared = TestShearDetection.dataset( tempDir.resolve( "sheared" ), TestShearDetection.rawStack( volume, RAW, shear, 0 ), FACTORS, shear, 0 );
		final ShearGeometry geometry = ShearGeometry.of( TestShearDetection.view( sheared ).getViewSetup() );

		final List< double[] > points = points( 50, shear, 0, 40, 41 );
		final List< double[] > canvas = inCanvas( points, geometry, 0 );

		for ( final SpimData2 data : new SpimData2[] { truth, sheared } )
		{
			final ArrayList< InterestPoint > list = new ArrayList<>();

			for ( int i = 0; i < points.size(); ++i )
				list.add( new InterestPoint( i, data == truth ? points.get( i ) : canvas.get( i ) ) );

			final InterestPoints ips = InterestPoints.newInstance( data.getBasePathURI(), TestShearDetection.VIEW, LABEL );
			ips.setInterestPoints( list );
			ips.setCorrespondingInterestPoints( new ArrayList<>() );
			ips.setParameters( "DOG s=2.0 t=0.008 downsampleX=1 downsampleY=1 downsampleZ=1" );

			data.getViewInterestPoints().getViewInterestPointLists( TestShearDetection.VIEW ).addInterestPointList( LABEL, ips );
		}

		final TestInterestPointEmbedding.MeanModel model = new TestInterestPointEmbedding.MeanModel( contract() );

		final InterestPointEmbedding.Result a = InterestPointEmbedding.embedView( truth, TestShearDetection.VIEW, LABEL, model, 16, null );
		final InterestPointEmbedding.Result b = InterestPointEmbedding.embedView( sheared, TestShearDetection.VIEW, LABEL, model, 16, null );

		assertArrayEquals( a.ids(), b.ids() );
		assertEquals( 50, b.size() );

		// the cubes are the same, sample by sample (the coarsest reaches beyond the first and last plane for both alike)
		assertArrayEquals( a.values(), b.values(), 1e-5f );
	}
}
