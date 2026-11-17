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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;

import org.junit.jupiter.api.Test;

import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessible;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.gauss3.Gauss3;
import net.imglib2.converter.Converters;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.position.FunctionRandomAccessible;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.ConstantUtils;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.Threads;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.interestpointdetection.NoiseFloor;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoGImgLib2;
import net.preibisch.mvrecon.process.interestpointdetection.methods.lazygauss.LazyGauss;
import net.preibisch.mvrecon.process.interestpointdetection.methods.lazygauss.LazyWeightedGauss;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.DoGScaleSpace;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.DoGScaleSpace.Octave;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.ScaleSpaceParameters;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;
import net.preibisch.mvrecon.process.validregion.ValidRegion;
import util.ImgLib2Tools;

/**
 * The detections (DoG and scale-space DoG) with a mask, on images in memory: a mask that is valid everywhere changes
 * nothing; a mask with a hole changes nothing beyond the reach of the kernels and gives no points in or next to the
 * hole; the fast answers of a mask for blocks do not change a result; and the image is only read at valid pixels.
 */
public class TestMaskedDetection
{
	static final double SIGMA = 1.8;
	static final double THRESHOLD = 0.004;

	/** noise (mean 100, std 4) with beads (sigma 2, up to 600 above the background), also at the borders */
	public static Img< FloatType > beads( final long[] dim, final int numBeads, final long seed )
	{
		final Img< FloatType > img = ArrayImgs.floats( dim );
		final Random rnd = new Random( seed );

		for ( final FloatType t : img )
			t.set( ( float ) ( 100 + 4 * rnd.nextGaussian() ) );

		final RandomAccess< FloatType > ra = img.randomAccess();

		for ( int b = 0; b < numBeads; ++b )
		{
			final double[] c = new double[] { rnd.nextDouble() * ( dim[ 0 ] - 1 ), rnd.nextDouble() * ( dim[ 1 ] - 1 ), rnd.nextDouble() * ( dim[ 2 ] - 1 ) };
			final double amplitude = 200 + 400 * rnd.nextDouble();

			for ( long z = Math.max( 0, Math.round( c[ 2 ] ) - 8 ); z <= Math.min( dim[ 2 ] - 1, Math.round( c[ 2 ] ) + 8 ); ++z )
				for ( long y = Math.max( 0, Math.round( c[ 1 ] ) - 8 ); y <= Math.min( dim[ 1 ] - 1, Math.round( c[ 1 ] ) + 8 ); ++y )
					for ( long x = Math.max( 0, Math.round( c[ 0 ] ) - 8 ); x <= Math.min( dim[ 0 ] - 1, Math.round( c[ 0 ] ) + 8 ); ++x )
					{
						final double r2 = ( x - c[ 0 ] ) * ( x - c[ 0 ] ) + ( y - c[ 1 ] ) * ( y - c[ 1 ] ) + ( z - c[ 2 ] ) * ( z - c[ 2 ] );

						ra.setPosition( new long[] { x, y, z } );
						ra.get().set( ra.get().get() + ( float ) ( amplitude * Math.exp( -r2 / 8.0 ) ) );
					}
		}

		return img;
	}

	/** the same points with the same attributes, bit by bit, in the same order */
	public static void assertSamePoints( final List< InterestPoint > expected, final List< InterestPoint > actual, final String what )
	{
		assertEquals( expected.size(), actual.size(), what + ": number of points" );

		for ( int i = 0; i < expected.size(); ++i )
			assertSamePoint( expected.get( i ), actual.get( i ), what + ", point " + i );
	}

	public static void assertSamePoint( final InterestPoint e, final InterestPoint a, final String what )
	{
		assertEquals( e.getId(), a.getId(), what + ": id" );

		for ( int d = 0; d < 3; ++d )
			assertEquals( Double.doubleToLongBits( e.getL()[ d ] ), Double.doubleToLongBits( a.getL()[ d ] ), what + ": position " + d + " (" + e.getL()[ d ] + " vs " + a.getL()[ d ] + ")" );

		assertEquals( Float.floatToIntBits( e.getResponse() ), Float.floatToIntBits( a.getResponse() ), what + ": response" );
		assertEquals( Float.floatToIntBits( e.getSigma() ), Float.floatToIntBits( a.getSigma() ), what + ": sigma" );
		assertEquals( Float.floatToIntBits( e.getIntensity() ), Float.floatToIntBits( a.getIntensity() ), what + ": intensity" );
	}

	/** the position and the sigma of a point, bit by bit */
	static String key( final InterestPoint p )
	{
		return Double.doubleToLongBits( p.getL()[ 0 ] ) + "," + Double.doubleToLongBits( p.getL()[ 1 ] ) + "," + Double.doubleToLongBits( p.getL()[ 2 ] ) + "," + Float.floatToIntBits( p.getSigma() );
	}

	static HashMap< String, InterestPoint > byPosition( final List< InterestPoint > points )
	{
		final HashMap< String, InterestPoint > map = new HashMap<>();

		for ( final InterestPoint p : points )
			map.put( key( p ), p );

		return map;
	}

	/** the largest distance per dimension between a position and a box, 0 inside the box */
	static double distance( final double[] l, final Interval box )
	{
		double distance = 0;

		for ( int d = 0; d < 3; ++d )
			distance = Math.max( distance, Math.max( box.min( d ) - l[ d ], l[ d ] - box.max( d ) ) );

		return Math.max( 0, distance );
	}

	static void resetCounters()
	{
		LazyWeightedGauss.plainBlocks.set( 0 );
		LazyWeightedGauss.weightedBlocks.set( 0 );
		LazyWeightedGauss.skippedBlocks.set( 0 );
	}

	/**
	 * A mask that is valid everywhere gives exactly the result without a mask, with and without localization, on the
	 * whole image (its borders included) and on a part of it: the same points, positions, responses, intensities and
	 * ids; whether the mask answers for blocks (the valid region of a view) or is an image that has to be read. Every
	 * block is computed by the plain Gaussian.
	 */
	@Test
	public void allValidMaskIsNoMask()
	{
		final Img< FloatType > img = beads( new long[] { 130, 110, 60 }, 100, 3 );
		final FinalInterval interval = new FinalInterval( img );
		final FinalInterval part = new FinalInterval( new long[] { 20, 0, 11 }, new long[] { 113, 89, 59 } );
		final RandomAccessible< FloatType > extended = Views.extendMirrorSingle( img );
		final ExecutorService service = Threads.createFixedExecutorService( 4 );

		final RandomAccessible< UnsignedByteType > fast = ValidRegion.everything( img ).asRandomAccessible();
		final RandomAccessible< UnsignedByteType > image = ConstantUtils.constantRandomAccessible( new UnsignedByteType( 1 ), 3 );

		resetCounters();

		for ( final int localization : new int[] { 1, 0 } )
			for ( final Interval where : new Interval[] { interval, part } )
			{
				final String what = "DoG, localization " + localization + ", " + ( where == interval ? "whole image" : "part" );

				final List< InterestPoint > none = DoGImgLib2.computeDoG( extended, null, where, SIGMA, THRESHOLD, localization, true, true, Double.NaN, Double.NaN, service );
				final List< InterestPoint > withFast = DoGImgLib2.computeDoG( extended, fast, where, SIGMA, THRESHOLD, localization, true, true, Double.NaN, Double.NaN, service );
				final List< InterestPoint > withImage = DoGImgLib2.computeDoG( extended, image, where, SIGMA, THRESHOLD, localization, true, true, Double.NaN, Double.NaN, service );

				IOFunctions.println( what + ": " + none.size() + " points" );

				assertTrue( none.size() > 100, what );
				assertSamePoints( none, withFast, what + ", valid region" );
				assertSamePoints( none, withImage, what + ", mask image" );
			}

		// the scale space
		final float[] minmax = FusionTools.minMax( img, service );

		for ( final int localization : new int[] { 1, 0 } )
			for ( final Interval where : localization == 1 ? new Interval[] { interval, part } : new Interval[] { interval } )
			{
				final String what = "scale space, localization " + localization + ", " + ( where == interval ? "whole image" : "part" );

				final ScaleSpaceParameters p = new ScaleSpaceParameters( SIGMA, THRESHOLD );
				p.minIntensity = minmax[ 0 ];
				p.maxIntensity = minmax[ 1 ];
				p.findMin = true;
				p.localization = localization;
				p.cellSize = new int[] { 48, 48, 32 };

				final List< InterestPoint > none = DoGScaleSpace.computeDoGScaleSpace( extended, interval, where, null, p, service );
				final List< InterestPoint > withFast = DoGScaleSpace.computeDoGScaleSpace( extended, interval, where, fast, p, service );
				final List< InterestPoint > withImage = DoGScaleSpace.computeDoGScaleSpace( extended, interval, where, image, p, service );

				IOFunctions.println( what + ": " + none.size() + " points" );

				assertTrue( none.size() > 100, what );
				assertSamePoints( none, withFast, what + ", valid region" );
				assertSamePoints( none, withImage, what + ", mask image" );
			}

		assertTrue( LazyWeightedGauss.plainBlocks.get() > 0 );
		assertEquals( 0, LazyWeightedGauss.weightedBlocks.get(), "no block needs the masked Gaussian" );
		assertEquals( 0, LazyWeightedGauss.skippedBlocks.get() );

		service.shutdown();
	}

	/** a mask on [0, size - 1] with a box-shaped hole, mirrored beyond the image, that answers for blocks */
	static class Hole extends BinaryMask
	{
		final Interval hole;

		Hole( final Interval hole )
		{
			this.hole = hole;
		}

		@Override
		public int numDimensions()
		{
			return 3;
		}

		@Override
		public Validity validity( final Interval block )
		{
			if ( Intervals.isEmpty( Intervals.intersect( block, hole ) ) )
				return Validity.ALL_VALID;

			return Intervals.contains( hole, block ) ? Validity.ALL_INVALID : Validity.MIXED;
		}

		@Override
		public boolean isValid( final long[] position )
		{
			for ( int d = 0; d < 3; ++d )
				if ( position[ d ] < hole.min( d ) || position[ d ] > hole.max( d ) )
					return true;

			return false;
		}
	}

	/**
	 * A Gaussian with a mask that has a hole, pixel by pixel: 0 in the hole, bit-identical to the Gaussian without a
	 * mask wherever the kernel does not reach the hole (in the blocks that are computed with the mask as well), and the
	 * renormalised Gaussian of the valid pixels in between. Blocks inside the hole are skipped.
	 */
	@Test
	public void gaussianWithHole() throws Exception
	{
		final Img< FloatType > img = beads( new long[] { 160, 140, 64 }, 100, 5 );
		final FinalInterval interval = new FinalInterval( img );
		final FinalInterval hole = new FinalInterval( new long[] { 60, 60, 14 }, new long[] { 100, 100, 50 } );
		final BinaryMask mask = new Hole( hole ).mirrored( interval );

		final RandomAccessible< FloatType > normalized = ImgLib2Tools.normalizeVirtual( Views.extendMirrorSingle( img ), 0, 800 );
		final int[] blockSize = new int[] { 32, 32, 16 };

		for ( final double[] sigma : new double[][] { { 2.3, 2.3, 2.3 }, { 2.9, 2.9, 0.0 }, { 1.2, 3.1, 1.7 } } )
		{
			final int[] reach = LazyWeightedGauss.reach( sigma );
			final long[] border = new long[] { reach[ 0 ], reach[ 1 ], reach[ 2 ] };

			resetCounters();

			final RandomAccessibleInterval< FloatType > plain = LazyGauss.init( normalized, interval, new FloatType(), sigma, blockSize );
			final RandomAccessibleInterval< FloatType > masked = LazyWeightedGauss.init( normalized, mask, null, interval, new FloatType(), sigma, blockSize );

			// the definition, on the whole image at once: G*(image x mask) / G*mask
			final RandomAccessible< FloatType > maskFloat = Converters.convert( mask.asRandomAccessible(), ( i, o ) -> o.set( i.get() > 0 ? 1 : 0 ), new FloatType() );
			final RandomAccessible< FloatType > product = Converters.convert( normalized, maskFloat, ( a, b, o ) -> o.set( a.get() * b.get() ), new FloatType() );
			final Img< FloatType > sum = ArrayImgs.floats( img.dimensionsAsLongArray() ), weight = ArrayImgs.floats( img.dimensionsAsLongArray() );

			Gauss3.gauss( sigma, product, sum );
			Gauss3.gauss( sigma, maskFloat, weight );

			final Cursor< FloatType > p = Views.flatIterable( plain ).cursor(), m = Views.flatIterable( masked ).localizingCursor(), s = sum.cursor(), w = weight.cursor();
			final long[] position = new long[ 3 ];
			long identical = 0, renormalised = 0, inHole = 0;

			while ( m.hasNext() )
			{
				final float vp = p.next().get(), vm = m.next().get(), vs = s.next().get(), vw = w.next().get();
				m.localize( position );

				final FinalInterval support = Intervals.expand( new FinalInterval( position, position ), border );

				if ( Intervals.contains( hole, m ) )
				{
					assertEquals( 0.0f, vm );
					++inHole;
				}
				else if ( Intervals.isEmpty( Intervals.intersect( support, hole ) ) )
				{
					assertEquals( Float.floatToIntBits( vp ), Float.floatToIntBits( vm ), "the kernel does not reach the hole at " + java.util.Arrays.toString( position ) );
					++identical;
				}
				else
				{
					assertEquals( vs / vw, vm, 1e-5f * Math.max( 1, Math.abs( vs / vw ) ), "the renormalised Gaussian at " + java.util.Arrays.toString( position ) );
					++renormalised;
				}
			}

			IOFunctions.println( "sigma " + java.util.Arrays.toString( sigma ) + ": " + identical + " pixels identical, " + renormalised + " renormalised, " + inHole + " in the hole; blocks: " +
					LazyWeightedGauss.plainBlocks.get() + " plain, " + LazyWeightedGauss.weightedBlocks.get() + " masked, " + LazyWeightedGauss.skippedBlocks.get() + " skipped" );

			assertTrue( identical > 0 && renormalised > 0 && inHole > 0 );
			assertTrue( LazyWeightedGauss.plainBlocks.get() > 0 && LazyWeightedGauss.weightedBlocks.get() > 0 );

			// the blocks 64..95 x 64..95 x 16..47 lie in the hole (a block is computed once unless the cache dropped it)
			assertTrue( LazyWeightedGauss.skippedBlocks.get() >= 2 );
			assertTrue( LazyWeightedGauss.plainBlocks.get() + LazyWeightedGauss.weightedBlocks.get() + LazyWeightedGauss.skippedBlocks.get() >= 5 * 5 * 4 );
		}
	}

	/**
	 * The DoG with a mask that has a hole: no point in the hole or next to it (its pixel and all direct neighbours are
	 * valid), the points farther from the hole than the kernels reach (plus the 12 pixels the localization can move a
	 * peak and read around it) are exactly those without a mask, and a mask that answers for blocks gives exactly what
	 * the same mask as an image gives. Without the mask there are points in the hole.
	 */
	@Test
	public void dogWithHole()
	{
		final Img< FloatType > img = beads( new long[] { 160, 140, 64 }, 150, 7 );
		final FinalInterval interval = new FinalInterval( img );
		final FinalInterval hole = new FinalInterval( new long[] { 60, 60, 14 }, new long[] { 100, 100, 50 } );
		final BinaryMask mask = new Hole( hole ).mirrored( interval );
		final RandomAccessible< FloatType > extended = Views.extendMirrorSingle( img );
		final ExecutorService service = Threads.createFixedExecutorService( 4 );
		final int[] blockSize = new int[] { 32, 32, 16 };

		// the same mask as an image that has to be read
		final Img< UnsignedByteType > maskImg = ArrayImgs.unsignedBytes( img.dimensionsAsLongArray() );
		final Cursor< UnsignedByteType > c = maskImg.localizingCursor();

		while ( c.hasNext() )
			c.next().set( Intervals.contains( hole, c ) ? 0 : 255 );

		// the kernels of the DoG
		final double[][] sigmas = DoGImgLib2.computeSigmas( ( float ) SIGMA, 3 ).getA();
		final int reach = Math.max( LazyWeightedGauss.reach( sigmas[ 0 ] )[ 0 ], LazyWeightedGauss.reach( sigmas[ 1 ] )[ 0 ] );
		final double far = reach + 12;

		for ( final int localization : new int[] { 1, 0 } )
		{
			final List< InterestPoint > none = DoGImgLib2.computeDoG( extended, null, interval, SIGMA, THRESHOLD, localization, true, true, 0, 800, blockSize, service, null, null, false, 0 );
			final List< InterestPoint > masked = DoGImgLib2.computeDoG( extended, mask.asRandomAccessible(), interval, SIGMA, THRESHOLD, localization, true, true, 0, 800, blockSize, service, null, null, false, 0 );
			final List< InterestPoint > maskedImage = DoGImgLib2.computeDoG( extended, Views.extendMirrorSingle( maskImg ), interval, SIGMA, THRESHOLD, localization, true, true, 0, 800, blockSize, service, null, null, false, 0 );

			assertSamePoints( masked, maskedImage, "a mask that answers for blocks and the same mask as an image" );

			final HashMap< String, InterestPoint > unmasked = byPosition( none ), withMask = byPosition( masked );
			int inHole = 0, farPoints = 0, nearHole = 0;

			for ( final InterestPoint p : none )
			{
				if ( distance( p.getL(), hole ) == 0 )
					++inHole;

				if ( distance( p.getL(), hole ) > far )
				{
					final InterestPoint q = withMask.get( key( p ) );

					if ( q == null )
						fail( "a point far from the hole is missing with the mask: " + java.util.Arrays.toString( p.getL() ) );

					// the ids differ, fewer points are found with the mask
					assertEquals( Float.floatToIntBits( p.getResponse() ), Float.floatToIntBits( q.getResponse() ) );
					assertEquals( Float.floatToIntBits( p.getIntensity() ), Float.floatToIntBits( q.getIntensity() ) );
					++farPoints;
				}
			}

			for ( final InterestPoint p : masked )
			{
				// its pixel and all direct neighbours are valid: the hole is at least 2 pixels away in one dimension
				assertTrue( distance( new double[] { Math.round( p.getL()[ 0 ] ), Math.round( p.getL()[ 1 ] ), Math.round( p.getL()[ 2 ] ) }, hole ) >= 2, "a point in or next to the hole: " + java.util.Arrays.toString( p.getL() ) );
				assertTrue( Float.isFinite( p.getIntensity() ) );

				if ( distance( p.getL(), hole ) > far )
					assertTrue( unmasked.containsKey( key( p ) ), "a point far from the hole that does not exist without the mask: " + java.util.Arrays.toString( p.getL() ) );
				else
					++nearHole;
			}

			IOFunctions.println( "DoG with a hole, localization " + localization + ": " + none.size() + " points without a mask (" + inHole + " in the hole), " + masked.size() + " with; " + farPoints + " far from the hole are identical, " + nearHole + " within " + far + " px of it" );

			assertTrue( inHole > 5 && farPoints > 100 && nearHole > 5 );
		}

		service.shutdown();
	}

	/**
	 * The scale space with a mask that has a hole. Every Gaussian level of every octave is bit-identical to the one
	 * without a mask at all pixels whose kernel support is clean (everything it was computed from, through the finer
	 * octaves, is valid) and 0 at invalid pixels; no point lies in or next to the hole in its octave; the points
	 * farther from the hole than everything they depend on are exactly those without a mask; the mask as an image gives
	 * the same.
	 */
	@Test
	public void scaleSpaceWithHole()
	{
		final Img< FloatType > img = beads( new long[] { 176, 144, 80 }, 200, 9 );
		final FinalInterval interval = new FinalInterval( img );
		final FinalInterval hole = new FinalInterval( new long[] { 0, 50, 10 }, new long[] { 40, 90, 50 } );
		final BinaryMask mask = new Hole( hole ).mirrored( interval );
		final RandomAccessible< FloatType > extended = Views.extendMirrorSingle( img );
		final ExecutorService service = Threads.createFixedExecutorService( 4 );

		final Img< UnsignedByteType > maskImg = ArrayImgs.unsignedBytes( img.dimensionsAsLongArray() );
		final Cursor< UnsignedByteType > c = maskImg.localizingCursor();

		while ( c.hasNext() )
			c.next().set( Intervals.contains( hole, c ) ? 0 : 255 );

		final ScaleSpaceParameters p = new ScaleSpaceParameters( SIGMA, THRESHOLD );
		p.minIntensity = 0;
		p.maxIntensity = 800;
		p.findMin = true;
		p.octaves = 3;
		p.cellSize = new int[] { 32, 32, 16 };

		// the levels
		final boolean silent = DoGImgLib2.silent;
		DoGImgLib2.silent = true;

		final List< Octave > without = DoGScaleSpace.buildScaleSpace( extended, interval, interval, null, p, service );
		final List< Octave > with = DoGScaleSpace.buildScaleSpace( extended, interval, interval, mask.asRandomAccessible(), p, service );

		assertEquals( 3, with.size() );

		// how far a point of an octave depends on the image, in pixels of the image
		final double[] far = new double[ with.size() ];
		double handOver = 0;

		for ( int o = 0; o < with.size(); ++o )
		{
			final Octave a = without.get( o ), b = with.get( o );
			long clean = 0, invalid = 0, other = 0;
			int maxReach = 0;

			for ( int level = 0; level < p.steps + 3; ++level )
			{
				final double[] sigma = new double[] { b.sigmaDiff[ 0 ][ level ], b.sigmaDiff[ 1 ][ level ], b.sigmaDiff[ 2 ][ level ] };

				// the input of a coarser octave is its first level as it is
				final int[] reach = o > 0 && level == 0 ? new int[ 3 ] : LazyWeightedGauss.reach( sigma );
				maxReach = Math.max( maxReach, Math.max( reach[ 0 ], Math.max( reach[ 1 ], reach[ 2 ] ) ) );

				final Interval region = b.gauss.get( level );
				final byte[] cleanSupport = b.clean.eroded( reach ).read( region );
				final byte[] valid = b.valid.read( region );

				final Cursor< FloatType > ca = Views.flatIterable( Views.interval( a.gauss.get( level ), region ) ).cursor();
				final Cursor< FloatType > cb = Views.flatIterable( b.gauss.get( level ) ).cursor();

				for ( int i = 0; cb.hasNext(); ++i )
				{
					final float va = ca.next().get(), vb = cb.next().get();

					if ( valid[ i ] == 0 )
					{
						assertEquals( 0.0f, vb, "octave " + o + ", level " + level + ": an invalid pixel" );
						++invalid;
					}
					else if ( cleanSupport[ i ] != 0 )
					{
						assertEquals( Float.floatToIntBits( va ), Float.floatToIntBits( vb ), "octave " + o + ", level " + level + ": a pixel whose kernel support is clean" );
						++clean;
					}
					else
					{
						++other;
					}
				}
			}

			IOFunctions.println( "octave " + o + ": " + clean + " values identical to the scale space without a mask, " + other + " near the hole, " + invalid + " invalid" );

			assertTrue( clean > 0 && other > 0 && invalid > 0 );

			// a point: the kernels, the 12 pixels of the localization, and the hand-over levels of the finer octaves
			far[ o ] = handOver + b.f * ( maxReach + 12 );

			final int[] reachS = LazyWeightedGauss.reach( new double[] { b.sigmaDiff[ 0 ][ p.steps ], b.sigmaDiff[ 1 ][ p.steps ], b.sigmaDiff[ 2 ][ p.steps ] } );
			handOver += b.f * reachS[ 0 ];
		}

		DoGImgLib2.silent = silent;

		// the points
		final List< InterestPoint > none = DoGScaleSpace.computeDoGScaleSpace( extended, interval, interval, null, p, service );
		final List< InterestPoint > masked = DoGScaleSpace.computeDoGScaleSpace( extended, interval, interval, mask.asRandomAccessible(), p, service );
		final List< InterestPoint > maskedImage = DoGScaleSpace.computeDoGScaleSpace( extended, interval, interval, Views.extendMirrorSingle( maskImg ), p, service );

		assertSamePoints( masked, maskedImage, "a mask that answers for blocks and the same mask as an image" );

		final HashMap< String, InterestPoint > unmasked = byPosition( none ), withMask = byPosition( masked );
		final int[] farPoints = new int[ far.length ];
		int inHole = 0;

		for ( final InterestPoint point : none )
		{
			// the octave from the sigma; a refined level below 1 reads as the octave before, so the reach of the next one is taken
			final int o = DoGScaleSpace.octaveOf( point.getSigma(), p.sigmaMin );
			final double reach = far[ Math.min( o + 1, far.length - 1 ) ];

			if ( distance( point.getL(), hole ) == 0 )
				++inHole;

			if ( distance( point.getL(), hole ) > reach )
			{
				final InterestPoint q = withMask.get( key( point ) );

				if ( q == null )
					fail( "a point of octave " + o + " far from the hole is missing with the mask: " + java.util.Arrays.toString( point.getL() ) );

				assertEquals( Float.floatToIntBits( point.getResponse() ), Float.floatToIntBits( q.getResponse() ) );
				assertEquals( Float.floatToIntBits( point.getIntensity() ), Float.floatToIntBits( q.getIntensity() ) );
				++farPoints[ o ];
			}
		}

		for ( final InterestPoint point : masked )
		{
			final int o = DoGScaleSpace.octaveOf( point.getSigma(), p.sigmaMin );
			final long f = 1L << o;

			// the pixel of its octave and all direct neighbours are valid: the pixels f * ( q - 1 ) .. f * ( q + 1 ) of the image
			final double[] pixel = new double[] { f * Math.round( point.getL()[ 0 ] / f ), f * Math.round( point.getL()[ 1 ] / f ), f * Math.round( point.getL()[ 2 ] / f ) };

			assertTrue( distance( pixel, hole ) > f, "a point of octave " + o + " in or next to the hole: " + java.util.Arrays.toString( point.getL() ) );
			assertTrue( Float.isFinite( point.getIntensity() ) );

			if ( distance( point.getL(), hole ) > far[ Math.min( o + 1, far.length - 1 ) ] )
				assertTrue( unmasked.containsKey( key( point ) ), "a point far from the hole that does not exist without the mask: " + java.util.Arrays.toString( point.getL() ) );
		}

		IOFunctions.println( "scale space with a hole: " + none.size() + " points without a mask (" + inHole + " in the hole), " + masked.size() + " with; identical far from the hole per octave: " + java.util.Arrays.toString( farPoints ) + " (farther than " + java.util.Arrays.toString( far ) + " px)" );

		assertTrue( inHole > 5 && farPoints[ 0 ] > 100 );

		service.shutdown();
	}

	/**
	 * A canvas that is mostly padding (a strongly sheared stack): the image is read at valid pixels only (reading an
	 * invalid one fails here), by the intensity range, the DoG, the scale space and the noise floor, and only the
	 * blocks that hold data are computed.
	 */
	@Test
	public void onlyValidPixelsAreReadAndComputed()
	{
		// a raw stack of 96 x 64 x 96 sheared by 5 px per plane: a canvas of 571 x 64 x 96, 83% of it padding
		final long[] raw = new long[] { 96, 64, 96 };
		final int n = 5;
		final long[] canvas = new long[] { raw[ 0 ] + n * ( raw[ 2 ] - 1 ), raw[ 1 ], raw[ 2 ] };
		final FinalInterval interval = new FinalInterval( canvas );

		// the deskewed volume the stack was cut from: the canvas holds it inside the footprint of the stack
		final Img< FloatType > volume = beads( canvas, 600, 13 );

		final ValidRegion valid = ValidRegion.of( TestValidRegion.setup( n, 0, raw ), new net.preibisch.mvrecon.process.downsampling.DownsampleTools.Opened(
				ArrayImgs.unsignedBytes( canvas ), new net.imglib2.realtransform.AffineTransform3D(), 0, new double[] { 1, 1, 1 }, canvas, new int[ 3 ] ) );

		// the canvas; reading its padding fails
		final RandomAccessible< FloatType > guarded = new FunctionRandomAccessible<>( 3, ( l, t ) ->
		{
			final long x = l.getLongPosition( 0 ) - n * l.getLongPosition( 2 );

			if ( x < 0 || x >= raw[ 0 ] )
				throw new IllegalStateException( "The padding was read at " + l );

			t.set( volume.getAt( l ) );
		}, FloatType::new );

		final RandomAccessibleInterval< FloatType > image = Views.interval( guarded, interval );
		final RandomAccessible< FloatType > extended = Views.extendMirrorSingle( image );
		final ExecutorService service = Threads.createFixedExecutorService( 4 );
		final int[] blockSize = new int[] { 32, 32, 8 };

		// the cells of that size that hold data, and the range of the data
		int withData = 0, cells = 0;

		for ( final FinalInterval cell : BinaryMask.tiles( interval, blockSize ) )
		{
			++cells;

			if ( valid.validity( cell ) != Validity.ALL_INVALID )
				++withData;
		}

		float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
		final Cursor< FloatType > cursor = volume.localizingCursor();
		final long[] position = new long[ 3 ];

		while ( cursor.hasNext() )
		{
			final float v = cursor.next().get();
			cursor.localize( position );

			if ( valid.isValid( position ) )
			{
				min = Math.min( min, v );
				max = Math.max( max, v );
			}
		}

		final float[] minmax = BinaryMask.minMax( image, valid, blockSize, service );

		assertEquals( min, minmax[ 0 ] );
		assertEquals( max, minmax[ 1 ] );

		// the DoG: two Gaussians, computed in the cells with data only
		final double[][] sigmas = DoGImgLib2.computeSigmas( ( float ) SIGMA, 3 ).getA();
		final int reach = Math.max( LazyWeightedGauss.reach( sigmas[ 0 ] )[ 0 ], LazyWeightedGauss.reach( sigmas[ 1 ] )[ 0 ] );

		resetCounters();

		final List< InterestPoint > dog = DoGImgLib2.computeDoG( extended, valid.asRandomAccessible(), interval, SIGMA, 0.02, 1, false, true, Double.NaN, Double.NaN, blockSize, service, null, null, false, 0 );
		final long computed = LazyWeightedGauss.plainBlocks.get() + LazyWeightedGauss.weightedBlocks.get(), skipped = LazyWeightedGauss.skippedBlocks.get();

		IOFunctions.println( "a canvas of " + cells + " cells, " + withData + " with data: the DoG found " + dog.size() + " points and computed " + LazyWeightedGauss.plainBlocks.get() + " plain and " +
				LazyWeightedGauss.weightedBlocks.get() + " masked Gaussian blocks, " + skipped + " were asked for without data" );

		assertTrue( withData < cells / 3 );
		assertTrue( computed > 0 && computed <= 2L * withData, computed + " blocks computed, " + withData + " cells hold data" );
		assertTrue( skipped <= 4, "next to no block without data is asked for: " + skipped );

		for ( final InterestPoint p : dog )
			assertTrue( valid.isValidAround( new long[] { Math.round( p.getL()[ 0 ] ), Math.round( p.getL()[ 1 ] ), Math.round( p.getL()[ 2 ] ) }, 1 ) );

		// the points of the volume itself (no mask, the same range), without localization: where everything a point
		// depends on (the kernels around its pixel and its direct neighbours) lies in the footprint, the canvas gives
		// exactly that point
		final List< InterestPoint > ofCanvas = DoGImgLib2.computeDoG( extended, valid.asRandomAccessible(), interval, SIGMA, 0.02, 0, false, true, min, max, blockSize, service, null, null, false, 0 );
		final List< InterestPoint > ofVolume = DoGImgLib2.computeDoG( Views.extendMirrorSingle( volume ), null, interval, SIGMA, 0.02, 0, false, true, min, max, blockSize, service, null, null, false, 0 );
		final HashMap< String, InterestPoint > canvasPoints = byPosition( ofCanvas );
		int inside = 0;

		for ( final InterestPoint p : ofVolume )
		{
			final long[] q = new long[] { Math.round( p.getL()[ 0 ] ), Math.round( p.getL()[ 1 ] ), Math.round( p.getL()[ 2 ] ) };

			if ( valid.isValidAround( q, reach + 1 ) )
			{
				final InterestPoint c = canvasPoints.get( key( p ) );

				if ( c == null )
					fail( "a point inside the footprint is missing: " + java.util.Arrays.toString( p.getL() ) );

				assertEquals( Float.floatToIntBits( p.getResponse() ), Float.floatToIntBits( c.getResponse() ) );
				assertEquals( Float.floatToIntBits( p.getIntensity() ), Float.floatToIntBits( c.getIntensity() ) );
				++inside;
			}
		}

		for ( final InterestPoint p : ofCanvas )
			assertTrue( valid.isValidAround( new long[] { Math.round( p.getL()[ 0 ] ), Math.round( p.getL()[ 1 ] ), Math.round( p.getL()[ 2 ] ) }, 1 ) );

		IOFunctions.println( inside + " points well inside the footprint are identical to those of the volume it was cut from (" + ofVolume.size() + " in the volume, " + ofCanvas.size() + " in the canvas)" );

		assertTrue( inside >= 10, "points well inside the footprint: " + inside );

		// the scale space
		resetCounters();

		final ScaleSpaceParameters p = new ScaleSpaceParameters( SIGMA, 0.02 );
		p.minIntensity = minmax[ 0 ];
		p.maxIntensity = minmax[ 1 ];
		p.cellSize = blockSize;

		final List< InterestPoint > scaleSpace = DoGScaleSpace.computeDoGScaleSpace( extended, interval, interval, valid.asRandomAccessible(), p, service );
		final long computedScaleSpace = LazyWeightedGauss.plainBlocks.get() + LazyWeightedGauss.weightedBlocks.get();

		IOFunctions.println( "the scale space found " + scaleSpace.size() + " points and computed " + LazyWeightedGauss.plainBlocks.get() + " plain and " + LazyWeightedGauss.weightedBlocks.get() + " masked Gaussian blocks, " +
				LazyWeightedGauss.skippedBlocks.get() + " were asked for without data" );

		assertTrue( scaleSpace.size() >= 20, "the beads are found: " + scaleSpace.size() );

		// octave 0 has steps + 3 = 7 Gaussian levels in the cells with data, the coarser octaves add a fraction of that:
		// far fewer blocks than the 7 levels of the whole canvas
		assertTrue( computedScaleSpace <= 10L * withData, computedScaleSpace + " blocks computed, " + withData + " cells hold data" );
		assertTrue( computedScaleSpace < 7L * cells / 2 );

		// the noise floor: of the data, as the volume the stack was cut from gives it (a volume of noise alone: with
		// 600 beads the floor is the texture of the beads, which differs from block to block)
		final Img< FloatType > sparse = beads( canvas, 0, 17 );

		final RandomAccessible< FloatType > guardedSparse = new FunctionRandomAccessible<>( 3, ( l, t ) ->
		{
			final long x = l.getLongPosition( 0 ) - n * l.getLongPosition( 2 );

			if ( x < 0 || x >= raw[ 0 ] )
				throw new IllegalStateException( "The padding was read at " + l );

			t.set( sparse.getAt( l ) );
		}, FloatType::new );

		final NoiseFloor.Estimate floor = NoiseFloor.estimate( Views.interval( guardedSparse, interval ), valid, 0, 800, SIGMA, 1.189207115, null, 16, new int[] { 32, 32, 16 }, 42, service );
		final NoiseFloor.Estimate ofWholeVolume = NoiseFloor.estimate( sparse, 0, 800, SIGMA, 1.189207115, null, 16, new int[] { 32, 32, 16 }, 42, service );

		IOFunctions.println( "noise floor of the canvas " + floor + ", of the volume it was cut from " + ofWholeVolume );

		assertEquals( 16, floor.numBlocks );
		assertTrue( floor.numSamples > 10000, "voxels: " + floor.numSamples );
		assertEquals( ofWholeVolume.floor, floor.floor, 0.03 * ofWholeVolume.floor );

		service.shutdown();
	}
}
