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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockAlgoUtils;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.blocks.convert.Convert;
import net.imglib2.blocks.PrimitiveBlocks;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.position.FunctionRandomAccessible;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.ConstantUtils;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.SimulateUtil;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.blk.BlkViews;
import net.preibisch.mvrecon.process.fusion.transformed.FusedRandomAccessibleInterval;
import net.preibisch.mvrecon.process.fusion.transformed.FusedRandomAccessibleInterval.Fusion;
import net.preibisch.mvrecon.process.fusion.transformed.TransformView;
import net.preibisch.mvrecon.process.fusion.transformed.TransformWeight;
import net.preibisch.mvrecon.process.fusion.transformed.weightcombination.CombineWeightsRandomAccessibleInterval;
import net.preibisch.mvrecon.process.fusion.transformed.weightcombination.CombineWeightsRandomAccessibleInterval.CombineType;
import net.preibisch.mvrecon.tests.OldFusion.Difference;

/**
 * The per-view interface of the block-based fusion ({@link BlkViews}) against the building blocks of the old
 * virtual fusion ({@link TransformView}, {@link TransformWeight}, {@link FusedRandomAccessibleInterval}), which
 * every user of the old fusion is ported from.
 * <p>
 * The two are not bit-identical, for these reasons (measured values in the tests):
 * <ul>
 * <li>interpolation of stored images: the old code computes the position of every pixel in double, the new one
 * adds up float steps along each line of a block (so that its result also depends on the blocks, at the same
 * scale). Linear interpolation differs by up to 1e-4 of the intensity range where the image is steep, nearest
 * neighbor interpolation takes another pixel at positions within 1e-4 px of the middle between two pixels.
 * Images that are computed when they are read are sampled as the old code did it, with identical values;</li>
 * <li>the bounds of a view: for the old code a pixel is inside a view if its position in the image is strictly
 * between the first and the last pixel of every dimension (both bounding pixel planes are outside), for the new
 * code ({@code Masking}) one of the two planes is inside. Only positions exactly on a bounding plane (measured:
 * within 3e-14 px) are told apart differently, and the blending weight is 0 there for both;</li>
 * <li>the blending ramp: a table of 1001 values without interpolation (old) and of 31 values with linear
 * interpolation (new). The weights differ by up to 0.0025. Near 0 the two tables differ relatively, though: the
 * old weight is exactly 0 for the first 0.0005 of the ramp and follows the cosine (quadratic) from there, the
 * new one rises linearly over the first 1/30 of the ramp. A weighted average divides by the sum of the weights,
 * so where all views are at the very beginning of their ramps (the rim of the fused data) the proportions of
 * the views differ, and the outermost pixels have data for the new code only.</li>
 * </ul>
 */
public class TestBlkViews
{
	/** block size of the cached images of the tests: several blocks per view, not aligned with anything */
	private static final int[] blockSize = new int[] { 48, 40, 32 };

	/** tolerance of the position (in pixels of the image) at which the two implementations may tell inside from outside differently */
	private static final double boundsTolerance = 1e-3;

	private SpimData2 spimData;
	private List< ViewId > viewIds;
	private RandomAccessibleInterval< UnsignedShortType > img;

	@BeforeEach
	public void setUp()
	{
		spimData = SimulateUtil.setUp();
		viewIds = new ArrayList<>( spimData.getSequenceDescription().getViewDescriptions().keySet() );
		Collections.sort( viewIds );
		img = image( spimData, viewIds.get( 0 ) );
	}

	@SuppressWarnings( "unchecked" )
	static RandomAccessibleInterval< UnsignedShortType > image( final SpimData2 spimData, final ViewId viewId )
	{
		return ( RandomAccessibleInterval< UnsignedShortType > )spimData.getSequenceDescription().getImgLoader().getSetupImgLoader( viewId.getViewSetupId() ).getImage( viewId.getTimePointId() );
	}

	/**
	 * Transformations from the pixels of an image to a target: on the pixel grid (positions exactly on the
	 * bounds of the image), rotated with the calibration, downsampled, mirrored (the target x axis runs
	 * backwards through the image), sheared, upsampled.
	 */
	static Map< String, AffineTransform3D > transforms( final Interval img )
	{
		final Map< String, AffineTransform3D > transforms = new LinkedHashMap<>();

		final double[] c = new double[ 3 ];
		for ( int d = 0; d < 3; ++d )
			c[ d ] = ( img.min( d ) + img.max( d ) ) / 2.0;

		final AffineTransform3D grid = new AffineTransform3D();
		grid.translate( 5, -3, 2 );
		transforms.put( "translation by whole pixels", grid );

		final AffineTransform3D rotated = new AffineTransform3D();
		rotated.translate( -c[ 0 ], -c[ 1 ], -c[ 2 ] );
		rotated.scale( 1, 1, 3 );
		rotated.rotate( 0, 0.4 );
		rotated.rotate( 2, -0.15 );
		rotated.translate( c[ 0 ] + 3.3, c[ 1 ] - 2.6, c[ 2 ] + 1.2 );
		transforms.put( "calibration (1, 1, 3) and rotation", rotated );

		final AffineTransform3D downsampled = rotated.copy();
		downsampled.scale( 0.5 );
		transforms.put( "calibration and rotation, downsampled by 2", downsampled );

		final AffineTransform3D mirrored = new AffineTransform3D();
		mirrored.scale( -1, 1, 1 );
		mirrored.translate( 100.25, 0.25, -0.25 );
		transforms.put( "mirrored in x, shifted by quarter pixels", mirrored );

		final AffineTransform3D sheared = new AffineTransform3D();
		sheared.set(
				1.0, 0.0, 0.3, 4.7,
				0.1, 0.9, 0.0, -1.3,
				0.0, -0.2, 2.0, 0.6 );
		transforms.put( "sheared", sheared );

		final AffineTransform3D upsampled = new AffineTransform3D();
		upsampled.translate( -c[ 0 ], -c[ 1 ], -c[ 2 ] );
		upsampled.rotate( 1, 0.7 );
		upsampled.scale( 1.5 );
		upsampled.translate( 10.1, 20.2, 30.3 );
		transforms.put( "rotated and upsampled by 1.5", upsampled );

		return transforms;
	}

	/** @return the bounding box of the transformed image with some space around it (its min is not 0) */
	static Interval targetInterval( final Interval img, final AffineTransform3D transform )
	{
		return Intervals.expand( Intervals.smallestContainingInterval( transform.estimateBounds( img ) ), 6 );
	}

	/** how two transformed images that are 0 outside of the view and at least 1 inside differ */
	static class InsideDifference
	{
		/** pixels that are inside for both, outside for both, and inside for one only */
		long bothInside, bothOutside, onlyOld, onlyNew;

		/** of the pixels that are inside for one only: the largest distance of their position in the image to a bounding plane of the image */
		double maxDistanceToBounds;

		/** of the pixels that are inside for both: the largest difference and the range of the old values */
		double maxAbs, min = Double.MAX_VALUE, max = -Double.MAX_VALUE;

		/**
		 * of the pixels that are inside for both: those whose values differ at all, and the largest distance of their
		 * position in the image to the middle between two pixels (where nearest neighbor interpolation changes the pixel)
		 */
		long differing;
		double maxDistanceToHalf;

		@Override
		public String toString()
		{
			return "inside for both: " + bothInside + ", outside for both: " + bothOutside + ", inside only old: " + onlyOld + ", inside only new: " + onlyNew +
					" (at most " + maxDistanceToBounds + " px from the bounds), max abs diff inside=" + maxAbs + " of the range [" + min + ", " + max + "]" +
					", differing inside: " + differing + " (at most " + maxDistanceToHalf + " px from the middle between two pixels)";
		}
	}

	/**
	 * @param old - zero-min, pixel 0 is the min of bb
	 * @param neu - over bb
	 * @param bb - the target interval
	 * @param img - the interval of the image
	 * @param transform - from the image to the target
	 */
	static InsideDifference compareInside(
			final RandomAccessibleInterval< FloatType > old,
			final RandomAccessibleInterval< ? extends RealType< ? > > neu,
			final Interval bb,
			final Interval img,
			final AffineTransform3D transform )
	{
		final InsideDifference diff = new InsideDifference();

		final Cursor< FloatType > a = Views.flatIterable( old ).localizingCursor();
		final Cursor< ? extends RealType< ? > > b = Views.flatIterable( neu ).cursor();

		final double[] target = new double[ 3 ];
		final double[] source = new double[ 3 ];

		while ( a.hasNext() )
		{
			final double va = a.next().getRealDouble();
			final double vb = b.next().getRealDouble();

			if ( va != 0 && vb != 0 )
			{
				++diff.bothInside;
				diff.maxAbs = Math.max( diff.maxAbs, Math.abs( va - vb ) );
				diff.min = Math.min( diff.min, va );
				diff.max = Math.max( diff.max, va );

				if ( va != vb )
				{
					++diff.differing;

					for ( int d = 0; d < 3; ++d )
						target[ d ] = a.getDoublePosition( d ) + bb.min( d );

					transform.applyInverse( source, target );

					double distance = Double.MAX_VALUE;
					for ( int d = 0; d < 3; ++d )
						distance = Math.min( distance, Math.abs( source[ d ] - Math.floor( source[ d ] ) - 0.5 ) );

					diff.maxDistanceToHalf = Math.max( diff.maxDistanceToHalf, distance );
				}
			}
			else if ( va == 0 && vb == 0 )
			{
				++diff.bothOutside;
			}
			else
			{
				if ( va != 0 )
					++diff.onlyOld;
				else
					++diff.onlyNew;

				for ( int d = 0; d < 3; ++d )
					target[ d ] = a.getDoublePosition( d ) + bb.min( d );

				transform.applyInverse( source, target );

				double distance = Double.MAX_VALUE;
				for ( int d = 0; d < 3; ++d )
					distance = Math.min( distance, Math.min( Math.abs( source[ d ] - img.min( d ) ), Math.abs( source[ d ] - img.max( d ) ) ) );

				diff.maxDistanceToBounds = Math.max( diff.maxDistanceToBounds, distance );
			}
		}

		return diff;
	}

	/**
	 * The transformed image with a minimal value inside and an outside value (what the deconvolution needs:
	 * at least 1 inside, exactly 0 outside) against {@code TransformView.transformView}, linear and nearest
	 * neighbor interpolation.
	 */
	@Test
	public void imageInsideOutside()
	{
		// the simulated image contains 0, so the minimal value matters
		assertEquals( 0, FusionTools.minMax( img )[ 0 ] );

		for ( final Map.Entry< String, AffineTransform3D > e : transforms( img ).entrySet() )
			for ( final int interpolation : new int[] { 1, 0 } )
			{
				final AffineTransform3D t = e.getValue();
				final Interval bb = targetInterval( img, t );

				final RandomAccessibleInterval< FloatType > old = TransformView.transformView( img, t, bb, 1, 0, interpolation );
				final RandomAccessibleInterval< FloatType > neu = BlkViews.cached( BlkViews.image( img, t, interpolation, 1, 0 ), bb, blockSize );

				assertArrayEquals( bb.minAsLongArray(), neu.minAsLongArray() );
				assertArrayEquals( bb.maxAsLongArray(), neu.maxAsLongArray() );

				final InsideDifference diff = compareInside( old, neu, bb, img, t );
				System.out.println( "image, " + e.getKey() + ", interpolation=" + interpolation + ": " + diff );

				assertTrue( diff.bothInside > 100000, e.getKey() );
				assertTrue( diff.bothOutside > 1000, e.getKey() );

				// the pixels that only one implementation calls inside are exactly on a bounding plane of the image (measured:
				// within 3e-14 px): none for four of the transformations, 27,673 (three pixel planes) for the translation
				// by whole pixels, 96 for the sheared one
				assertTrue( diff.maxDistanceToBounds < boundsTolerance, e.getKey() + ": " + diff );

				assertInterpolated( diff, interpolation, e.getKey() );
			}
	}

	/**
	 * Where both implementations call a pixel inside. Linear interpolation: measured at most 4.4e-5 of the intensity
	 * range (0.06 of 1..1370, the sheared transformation). Nearest neighbor: the same pixel, except for at most 7 of
	 * 2.3 million pixels, all within 2.3e-5 px of the middle between two pixels.
	 */
	private static void assertInterpolated( final InsideDifference diff, final int interpolation, final String message )
	{
		if ( interpolation == 1 )
		{
			assertTrue( diff.maxAbs <= 2e-4 * ( diff.max - diff.min ), message + ": " + diff );
		}
		else
		{
			assertTrue( diff.differing <= 1e-3 * diff.bothInside, message + ": " + diff );
			assertTrue( diff.maxDistanceToHalf < 1e-3, message + ": " + diff );
		}
	}

	/**
	 * The image is not 0 exactly where the mask is 1, and the blending weight is 0 where the mask is 0,
	 * for every pixel (they all follow the bounds rule of the fusion's mask).
	 */
	@Test
	public void imageMaskAndWeightAgree()
	{
		for ( final Map.Entry< String, AffineTransform3D > e : transforms( img ).entrySet() )
		{
			final AffineTransform3D t = e.getValue();
			final Interval bb = targetInterval( img, t );

			final Cursor< FloatType > image = Views.flatIterable( BlkViews.cached( BlkViews.image( img, t, 1, 1, 0 ), bb, blockSize ) ).cursor();
			final Cursor< UnsignedByteType > mask = Views.flatIterable( BlkViews.cached( BlkViews.mask( img, null, t ), bb, blockSize ) ).cursor();
			final Cursor< FloatType > weight = Views.flatIterable( BlkViews.cached( BlkViews.blending( img, new float[ 3 ], new float[] { 12, 12, 12 }, t ), bb, blockSize ) ).cursor();

			long inside = 0, weighted = 0;

			while ( image.hasNext() )
			{
				final float i = image.next().get();
				final int m = mask.next().get();
				final float w = weight.next().get();

				assertTrue( m == 0 || m == 1 );
				assertTrue( ( m == 1 ) == ( i >= 1 ) && ( m == 0 ) == ( i == 0 ), e.getKey() + ": mask=" + m + ", image=" + i );
				assertTrue( w >= 0 && w <= 1 && ( m == 1 || w == 0 ), e.getKey() + ": mask=" + m + ", weight=" + w );

				if ( m == 1 )
					++inside;

				if ( w > 0 )
					++weighted;
			}

			System.out.println( "image, mask and weight, " + e.getKey() + ": " + inside + " pixels inside, " + weighted + " with a weight" );

			assertTrue( inside > 100000 && weighted > 0.9 * inside && weighted <= inside, e.getKey() );
		}
	}

	/** The mask against the old one (a constant image of 1 transformed with nearest neighbor and an outside value of 0, the weight of the old average fusion). */
	@Test
	public void mask()
	{
		for ( final Map.Entry< String, AffineTransform3D > e : transforms( img ).entrySet() )
		{
			final AffineTransform3D t = e.getValue();
			final Interval bb = targetInterval( img, t );

			final RandomAccessibleInterval< FloatType > imageArea = Views.interval( ConstantUtils.constantRandomAccessible( new FloatType( 1 ), 3 ), new FinalInterval( img ) );

			final RandomAccessibleInterval< FloatType > old = TransformView.transformView( imageArea, t, bb, 0, 0 );
			final RandomAccessibleInterval< UnsignedByteType > neu = BlkViews.cached( BlkViews.mask( img, null, t ), bb, blockSize );

			final InsideDifference diff = compareInside( old, neu, bb, img, t );
			System.out.println( "mask, " + e.getKey() + ": " + diff );

			assertTrue( diff.bothInside > 100000, e.getKey() );
			assertTrue( diff.maxDistanceToBounds < boundsTolerance, e.getKey() + ": " + diff );
			assertEquals( 0, diff.maxAbs );

			// a border of 3 pixels: against the old mask of the image without its 3 outermost pixels
			final float[] border = new float[] { 3, 3, 3 };
			final Interval smaller = Intervals.expand( img, -3 );

			final InsideDifference diffBorder = compareInside(
					TransformView.transformView( Views.interval( imageArea, smaller ), t, bb, 0, 0 ),
					BlkViews.cached( BlkViews.mask( img, border, t ), bb, blockSize ),
					bb, smaller, t );

			assertTrue( diffBorder.bothInside > 100000, e.getKey() );
			assertTrue( diffBorder.maxDistanceToBounds < boundsTolerance, e.getKey() + ": " + diffBorder );
		}
	}

	/**
	 * Positions exactly on the bounds of the image: of the two pixel planes that bound a dimension the mask of the
	 * fusion counts one as inside (the old code none): the last one if the target x axis runs forward through that
	 * dimension of the image, otherwise the first one. The blending weight is 0 on both.
	 */
	@Test
	public void boundingPlanes()
	{
		final long[] max = img.maxAsLongArray();
		final long[] mid = new long[] { max[ 0 ] / 2, max[ 1 ] / 2, max[ 2 ] / 2 };

		// target = image
		final AffineTransform3D forward = new AffineTransform3D();

		// target x = 200 - image x
		final AffineTransform3D backward = new AffineTransform3D();
		backward.scale( -1, 1, 1 );
		backward.translate( 200, 0, 0 );

		for ( final boolean runsForward : new boolean[] { true, false } )
		{
			final AffineTransform3D t = runsForward ? forward : backward;
			final BlockSupplier< UnsignedByteType > mask = BlkViews.mask( img, null, t );
			final BlockSupplier< FloatType > image = BlkViews.image( img, t, 1, 1, 0 );
			final BlockSupplier< FloatType > weight = BlkViews.blending( img, new float[ 3 ], new float[] { 10, 10, 10 }, t );
			final RandomAccessibleInterval< FloatType > old = TransformView.transformView( img, t, new FinalInterval( 201, 201, 201 ), 1, 0, 1 );

			// { position in the image, inside }
			final long[][] positions = new long[][] {
				{ 0, mid[ 1 ], mid[ 2 ], runsForward ? 0 : 1 },
				{ max[ 0 ], mid[ 1 ], mid[ 2 ], runsForward ? 1 : 0 },
				{ mid[ 0 ], 0, mid[ 2 ], 1 },
				{ mid[ 0 ], max[ 1 ], mid[ 2 ], 0 },
				{ mid[ 0 ], mid[ 1 ], 0, 1 },
				{ mid[ 0 ], mid[ 1 ], max[ 2 ], 0 },
				{ mid[ 0 ], mid[ 1 ], mid[ 2 ], 1 },
				{ -1, mid[ 1 ], mid[ 2 ], 0 },
				{ max[ 0 ] + 1, mid[ 1 ], mid[ 2 ], 0 },
				{ mid[ 0 ], -1, mid[ 2 ], 0 },
				{ mid[ 0 ], mid[ 1 ], max[ 2 ] + 1, 0 } };

			for ( final long[] p : positions )
			{
				final long[] target = new long[] { runsForward ? p[ 0 ] : 200 - p[ 0 ], p[ 1 ], p[ 2 ] };
				final FinalInterval pixel = new FinalInterval( target, target );
				final String where = "target x runs forward: " + runsForward + ", position in the image " + Util.printCoordinates( p );

				final byte[] m = new byte[ 1 ];
				final float[] i = new float[ 1 ];
				final float[] w = new float[ 1 ];

				mask.copy( pixel, m );
				image.copy( pixel, i );
				weight.copy( pixel, w );

				final boolean onBounds = p[ 0 ] == 0 || p[ 0 ] == max[ 0 ] || p[ 1 ] == 0 || p[ 1 ] == max[ 1 ] || p[ 2 ] == 0 || p[ 2 ] == max[ 2 ];

				assertEquals( p[ 3 ], m[ 0 ], where );
				assertEquals( p[ 3 ] == 1, i[ 0 ] >= 1, where );
				assertEquals( p[ 3 ] == 1 && !onBounds, w[ 0 ] > 0, where );

				// inside, the image is the pixel of the image
				if ( p[ 3 ] == 1 )
					assertEquals( Math.max( 1, img.getAt( p[ 0 ], p[ 1 ], p[ 2 ] ).get() ), i[ 0 ], where );

				// the old code: inside only if not on the bounds
				if ( target[ 0 ] >= 0 && target[ 1 ] >= 0 )
					assertEquals( p[ 3 ] == 1 && !onBounds, old.getAt( target ).get() >= 1, where );
			}
		}
	}

	/**
	 * The blending weight against {@code TransformWeight.transformBlending} for a border of 0, a positive and a
	 * negative one, and a range that is larger than half the image in z (no region of weight 1).
	 */
	@Test
	public void blending()
	{
		final float[][] borders = new float[][] { { 0, 0, 0 }, { 5, 4, 2 }, { -8, -8, -3 }, { 0, 0, 0 } };
		final float[][] ranges = new float[][] { { 12, 12, 4 }, { 12, 12, 4 }, { 12, 12, 4 }, { 40, 40, 40 } };

		for ( final Map.Entry< String, AffineTransform3D > e : transforms( img ).entrySet() )
			for ( int i = 0; i < borders.length; ++i )
			{
				final AffineTransform3D t = e.getValue();

				// a negative border reaches beyond the image
				final Interval bb = Intervals.expand( targetInterval( img, t ), 20 );

				final RandomAccessibleInterval< FloatType > old = TransformWeight.transformBlending( img, borders[ i ], ranges[ i ], t, bb );
				final RandomAccessibleInterval< FloatType > neu = BlkViews.cached( BlkViews.blending( img, borders[ i ], ranges[ i ], t ), bb, blockSize );

				final Difference diff = OldFusion.compare( old, neu );
				System.out.println( "blending, " + e.getKey() + ", border=" + Util.printCoordinates( borders[ i ] ) + ", range=" + Util.printCoordinates( ranges[ i ] ) + ": " + diff );

				assertEquals( 0, diff.min );
				assertTrue( diff.max > 0.5 && diff.max <= 1, e.getKey() + ": " + diff );

				// the two tables of the ramp: measured at most 0.0025, on average at most 8e-5, correlation at least 1 - 1.4e-6
				assertTrue( diff.maxAbs < 0.003, e.getKey() + ": " + diff );
				assertTrue( diff.meanAbs < 0.0002, e.getKey() + ": " + diff );
				assertTrue( diff.correlation > 0.99999, e.getKey() + ": " + diff );
			}
	}

	/**
	 * A negative border: the weight starts to rise outside of the image, has the value of the ramp at
	 * {@code -border / range} at the first and last pixel, and is zero outside of {@code BlkViews.bounds}.
	 */
	@Test
	public void negativeBorder()
	{
		final float[] border = new float[] { -6, -6, -6 };
		final float[] range = new float[] { 24, 24, 24 };

		// the image at (5, -3, 2) of the target
		final AffineTransform3D t = transforms( img ).get( "translation by whole pixels" );
		final Interval bb = Intervals.expand( targetInterval( img, t ), 20 );

		final RandomAccessibleInterval< FloatType > weight = BlkViews.cached( BlkViews.blending( img, border, range, t ), bb, blockSize );

		final long[] mid = new long[] { 5 + img.dimension( 0 ) / 2, -3 + img.dimension( 1 ) / 2, 2 + img.dimension( 2 ) / 2 };

		// along x through the middle of the image, x is the position in the image: 6 px outside and further 0, the ramp
		// from there on, 0.25 of it at the first pixel, 1 from 18 px inside
		for ( int x = -15; x <= 30; ++x )
		{
			final double expected = ramp( ( x + 6 ) / 24.0 );

			assertEquals( expected, weight.getAt( 5 + x, mid[ 1 ], mid[ 2 ] ).get(), 0.001, "x=" + x );
			assertEquals( expected, weight.getAt( 5 + img.max( 0 ) - x, mid[ 1 ], mid[ 2 ] ).get(), 0.001, "x=" + x );
			assertEquals( expected, weight.getAt( mid[ 0 ], -3 + x, mid[ 2 ] ).get(), 0.001, "y=" + x );
			assertEquals( expected, weight.getAt( mid[ 0 ], mid[ 1 ], 2 + img.max( 2 ) - x ).get(), 0.001, "z=" + x );
		}

		assertEquals( 0, weight.getAt( 5 - 6, mid[ 1 ], mid[ 2 ] ).get() );
		assertEquals( ramp( 0.25 ), weight.getAt( 5, mid[ 1 ], mid[ 2 ] ).get(), 0.001 );
		assertTrue( weight.getAt( 5 - 3, mid[ 1 ], mid[ 2 ] ).get() > 0.03 );
		assertEquals( 1, weight.getAt( 5 + 18, mid[ 1 ], mid[ 2 ] ).get() );

		// the corner pixel of the image: the product of the three dimensions
		assertEquals( Math.pow( ramp( 0.25 ), 3 ), weight.getAt( 5, -3, 2 ).get(), 0.001 );

		// the same as the old weight
		final Difference diff = OldFusion.compare( TransformWeight.transformBlending( img, border, range, t, bb ), weight );
		System.out.println( "negative border: " + diff );
		assertTrue( diff.maxAbs < 0.003, diff.toString() );

		// a negative border that is larger than the range: the whole image has a weight of 1
		final RandomAccessibleInterval< FloatType > all = BlkViews.cached( BlkViews.blending( img, new float[] { -10, -10, -10 }, new float[] { 4, 4, 4 }, t ), bb, blockSize );
		for ( final FloatType w : Views.interval( all, Intervals.translate( img, 5, -3, 2 ) ) )
			assertEquals( 1, w.get() );

		// for every transformation: the weight is 0 outside of the bounds for this border, which the sum relies on
		for ( final Map.Entry< String, AffineTransform3D > e : transforms( img ).entrySet() )
		{
			final Interval large = Intervals.expand( targetInterval( img, e.getValue() ), 30 );
			final Interval bounds = BlkViews.bounds( img, border, e.getValue() );
			final List< BlockSupplier< FloatType > > weights = Collections.singletonList( BlkViews.blending( img, border, range, e.getValue() ) );

			final Cursor< FloatType > w = Views.flatIterable( BlkViews.cached( weights.get( 0 ), large, blockSize ) ).localizingCursor();
			final Cursor< FloatType > sum = Views.flatIterable( BlkViews.cached( BlkViews.sum( weights, Collections.singletonList( bounds ) ), large, blockSize ) ).cursor();

			long outside = 0, nonZero = 0;

			while ( w.hasNext() )
			{
				final float value = w.next().get();
				assertEquals( value, sum.next().get(), e.getKey() );

				if ( value != 0 )
					++nonZero;

				if ( !Intervals.contains( bounds, w ) )
				{
					assertEquals( 0, value, e.getKey() );
					++outside;
				}
			}

			assertTrue( outside > 1000 && nonZero > 100000, e.getKey() );

			// and it does reach beyond the bounds for no border
			assertTrue( !Intervals.contains( BlkViews.bounds( img, null, e.getValue() ), bounds ), e.getKey() );
		}
	}

	/** the cosine ramp of the blending, 0 at 0 and below, 1 at 1 and above */
	private static double ramp( final double x )
	{
		return x <= 0 ? 0 : x >= 1 ? 1 : ( Math.cos( ( 1 - x ) * Math.PI ) + 1 ) / 2;
	}

	/**
	 * The combiners over several views, registered differently: the weighted average against
	 * {@code FusedRandomAccessibleInterval}, the sum of weights against {@code CombineWeightsRandomAccessibleInterval};
	 * with and without bounds.
	 */
	@Test
	public void weightedAverageAndSum()
	{
		OldFusion.registerDifferently( spimData, viewIds );

		final List< RandomAccessibleInterval< FloatType > > oldImages = new ArrayList<>(), oldWeights = new ArrayList<>(), oldWeightsNegative = new ArrayList<>();
		final List< BlockSupplier< FloatType > > images = new ArrayList<>(), imagesInside = new ArrayList<>(), weights = new ArrayList<>(), weightsNegative = new ArrayList<>(), masks = new ArrayList<>();
		final List< Interval > bounds = new ArrayList<>(), boundsNegative = new ArrayList<>();

		final float[] border = new float[] { 0, 0, 0 };
		final float[] borderNegative = new float[] { -10, -10, -4 };
		final float[] range = new float[] { 20, 20, 7 };

		Interval bb = null;

		for ( final ViewId viewId : viewIds )
		{
			final Interval i = targetInterval( image( spimData, viewId ), model( viewId ) );
			bb = ( bb == null ) ? i : Intervals.union( bb, i );
		}

		// a part of it, so that views are cut off and some blocks see only some views
		bb = Intervals.expand( bb, new long[] { -20, 10, -15 } );

		for ( final ViewId viewId : viewIds )
		{
			final RandomAccessibleInterval< UnsignedShortType > image = image( spimData, viewId );
			final AffineTransform3D model = model( viewId );

			oldImages.add( TransformView.transformView( image, model, bb, 0, 1 ) );
			oldWeights.add( TransformWeight.transformBlending( image, border, range, model, bb ) );
			oldWeightsNegative.add( TransformWeight.transformBlending( image, borderNegative, range, model, bb ) );

			images.add( BlkViews.image( image, model, 1 ) );
			imagesInside.add( BlkViews.image( image, model, 1, Float.NEGATIVE_INFINITY, 0 ) );
			weights.add( BlkViews.blending( image, border, range, model ) );
			weightsNegative.add( BlkViews.blending( image, borderNegative, range, model ) );
			masks.add( BlkViews.mask( image, null, model ).andThen( Convert.convert( new FloatType() ) ) );
			bounds.add( BlkViews.bounds( image, null, model ) );
			boundsNegative.add( BlkViews.bounds( image, borderNegative, model ) );
		}

		final FinalInterval zeroMin = new FinalInterval( bb.dimensionsAsLongArray() );

		// weighted average
		final RandomAccessibleInterval< FloatType > oldFused = new FusedRandomAccessibleInterval( zeroMin, Fusion.AVG, oldImages, oldWeights );
		final RandomAccessibleInterval< FloatType > fused = BlkViews.cached( BlkViews.weightedAverage( images, weights, bounds ), bb, blockSize );

		// 1. with the same weights for both (the old weights as blocks) only the interpolation differs:
		// measured max abs diff 0.022 of a range of 0..1107 (2.0e-5 of it), correlation 1 - 7e-11
		final List< BlockSupplier< FloatType > > oldWeightBlocks = new ArrayList<>();
		for ( final RandomAccessibleInterval< FloatType > w : oldWeights )
			oldWeightBlocks.add( BlockSupplier.of( Views.translate( Views.extendZero( w ), bb.minAsLongArray() ), PrimitiveBlocks.OnFallback.ACCEPT ) );

		final Difference diffSameWeights = OldFusion.compare( oldFused, BlkViews.cached( BlkViews.weightedAverage( images, oldWeightBlocks, bounds ), bb, blockSize ) );
		System.out.println( "weighted average of " + viewIds.size() + " views in " + Util.printInterval( bb ) + ", the old weights for both: " + diffSameWeights );

		assertTrue( diffSameWeights.max > 500, diffSameWeights.toString() );
		assertTrue( diffSameWeights.maxRel() < 2e-4, diffSameWeights.toString() );

		// 2. with the blending of each implementation: the two tables of the ramp. All pixels: measured correlation
		// 0.99968, mean abs diff 2.1e-6 of the range, 20 of 2.3 million pixels differ by more than 1% of the range
		final Difference diff = OldFusion.compare( oldFused, fused );
		System.out.println( "weighted average, each with its blending: " + diff );

		assertTrue( diff.correlation > 0.999, diff.toString() );
		assertTrue( diff.meanRel() < 1e-5, diff.toString() );
		assertTrue( diff.numAbove1Percent < 1e-4 * diff.n, diff.toString() );

		// by the sum of the weights: where the views have weight the images agree, the pixels that differ visibly are
		// the few where all views are at the very beginning of their ramps (see the class description)
		final RandomAccessibleInterval< FloatType > sumOfWeights = BlkViews.cached( BlkViews.sum( weights, bounds ), bb, blockSize );

		// measured: 802,220 pixels, max abs diff 8.3e-4 of the range
		final Difference diffHigh = OldFusion.compare( oldFused, fused, sumOfWeights, 0.5, Double.MAX_VALUE );
		System.out.println( "weighted average, sum of weights >= 0.5: " + diffHigh );
		assertTrue( diffHigh.n > 0.3 * diff.n, diffHigh.toString() );
		assertTrue( diffHigh.maxRel() < 0.005, diffHigh.toString() );

		// measured: 247,222 pixels, max abs diff 5.8e-3 of the range
		final Difference diffMid = OldFusion.compare( oldFused, fused, sumOfWeights, 0.05, 0.5 );
		System.out.println( "weighted average, sum of weights 0.05 to 0.5: " + diffMid );
		assertTrue( diffMid.maxRel() < 0.02, diffMid.toString() );
		assertEquals( 0, diffMid.numAbove1Percent );

		// all 20 pixels that differ by more than 1% of the range are here (measured): 6 where the old weight is exactly 0
		// and the new one 1.4e-5, so that only the new image has data (up to 0.67 of the range), and 14 where the sum
		// of the weights is 0.002 to 0.009 and the two tables give the views other proportions (up to 0.12 of the range)
		final Difference diffLow = OldFusion.compare( oldFused, fused, sumOfWeights, 0, 0.05 );
		System.out.println( "weighted average, sum of weights below 0.05: " + diffLow );
		assertEquals( diff.numAbove1Percent, diffLow.numAbove1Percent );

		// the same without bounds (every view is asked for every block), and with the images that are 0 outside
		assertEquals( 0, OldFusion.compare( fused, BlkViews.cached( BlkViews.weightedAverage( images, weights, null ), bb, blockSize ) ).maxAbs );
		assertEquals( 0, OldFusion.compare( fused, BlkViews.cached( BlkViews.weightedAverage( imagesInside, weights, bounds ), bb, blockSize ) ).maxAbs );

		// the average without blending (weight = mask) has no table, and the bounds differ only in positions exactly on them:
		// the same within the interpolation
		final List< RandomAccessibleInterval< FloatType > > oldMasks = new ArrayList<>();
		for ( final ViewId viewId : viewIds )
			oldMasks.add( TransformView.transformView( Views.interval( ConstantUtils.constantRandomAccessible( new FloatType( 1 ), 3 ), new FinalInterval( image( spimData, viewId ) ) ), model( viewId ), bb, 0, 0 ) );

		final Difference diffAvg = OldFusion.compare(
				new FusedRandomAccessibleInterval( zeroMin, Fusion.AVG, oldImages, oldMasks ),
				BlkViews.cached( BlkViews.weightedAverage( images, masks, bounds ), bb, blockSize ) );
		System.out.println( "average of " + viewIds.size() + " views: " + diffAvg );
		assertTrue( diffAvg.maxRel() < 2e-4, diffAvg.toString() ); // measured 2.0e-5

		// sum of the weights, also of those that reach beyond the views
		final Difference diffSum = OldFusion.compare(
				new CombineWeightsRandomAccessibleInterval( zeroMin, oldWeights, CombineType.SUM ),
				BlkViews.cached( BlkViews.sum( weights, bounds ), bb, blockSize ) );
		System.out.println( "sum of the weights: " + diffSum );
		assertTrue( diffSum.max > 2 && diffSum.max <= 3, diffSum.toString() );
		assertTrue( diffSum.maxAbs < 0.005, diffSum.toString() );

		final RandomAccessibleInterval< FloatType > sumNegative = BlkViews.cached( BlkViews.sum( weightsNegative, boundsNegative ), bb, blockSize );
		final Difference diffSumNegative = OldFusion.compare( new CombineWeightsRandomAccessibleInterval( zeroMin, oldWeightsNegative, CombineType.SUM ), sumNegative );
		System.out.println( "sum of the weights with a negative border: " + diffSumNegative );
		assertTrue( diffSumNegative.maxAbs < 0.005, diffSumNegative.toString() );

		assertEquals( 0, OldFusion.compare( sumNegative, BlkViews.cached( BlkViews.sum( weightsNegative, null ), bb, blockSize ) ).maxAbs );

		assertThrows( IllegalArgumentException.class, () -> BlkViews.weightedAverage( images, weights.subList( 0, 1 ), null ) );
		assertThrows( IllegalArgumentException.class, () -> BlkViews.weightedAverage( images, weights, bounds.subList( 0, 1 ) ) );
		assertThrows( IllegalArgumentException.class, () -> BlkViews.sum( new ArrayList<>(), null ) );
	}

	/**
	 * A view contributes to the weighted average only where it has a weight; where its weight is 0 its values do not
	 * matter, also when they are NaN (0 * NaN is NaN). The transformed image of a view continues with its border
	 * pixels outside of the view, so that a NaN at the border of a view would otherwise spread over the fused image.
	 */
	@Test
	public void nanWithoutWeight()
	{
		// two views on the pixel grid that overlap by half; the first one is NaN everywhere, the second one 7
		final Img< FloatType > nan = ArrayImgs.floats( 40, 30, 20 );
		final Img< FloatType > seven = ArrayImgs.floats( 40, 30, 20 );

		for ( final FloatType t : nan )
			t.set( Float.NaN );

		for ( final FloatType t : seven )
			t.set( 7 );

		final AffineTransform3D t1 = new AffineTransform3D();
		final AffineTransform3D t2 = new AffineTransform3D();
		t2.translate( 20, 0, 0 );

		final float[] border = new float[ 3 ];
		final float[] range = new float[] { 5, 5, 5 };

		final Interval bb = new FinalInterval( new long[] { -5, -5, -5 }, new long[] { 64, 34, 24 } );

		final RandomAccessibleInterval< FloatType > old = new FusedRandomAccessibleInterval(
				new FinalInterval( bb.dimensionsAsLongArray() ),
				Fusion.AVG,
				Arrays.asList( TransformView.transformView( nan, t1, bb, 0, 1 ), TransformView.transformView( seven, t2, bb, 0, 1 ) ),
				Arrays.asList( TransformWeight.transformBlending( nan, border, range, t1, bb ), TransformWeight.transformBlending( seven, border, range, t2, bb ) ) );

		final List< BlockSupplier< FloatType > > weights = Arrays.asList( BlkViews.blending( nan, border, range, t1 ), BlkViews.blending( seven, border, range, t2 ) );
		final List< Interval > bounds = Arrays.asList( BlkViews.bounds( nan, null, t1 ), BlkViews.bounds( seven, null, t2 ) );

		// the images as they are (NaN all around the first view), and 0 outside of the views
		for ( final boolean zeroOutside : new boolean[] { false, true } )
			for ( final boolean withBounds : new boolean[] { false, true } )
			{
				final List< BlockSupplier< FloatType > > images = zeroOutside
						? Arrays.asList( BlkViews.image( nan, t1, 1, Float.NEGATIVE_INFINITY, 0 ), BlkViews.image( seven, t2, 1, Float.NEGATIVE_INFINITY, 0 ) )
						: Arrays.asList( BlkViews.image( nan, t1, 1 ), BlkViews.image( seven, t2, 1 ) );

				final RandomAccessibleInterval< FloatType > fused = BlkViews.cached( BlkViews.weightedAverage( images, weights, withBounds ? bounds : null ), bb, 16 );

				final Difference diff = OldFusion.compare( old, fused );
				System.out.println( "a view that is NaN, 0 outside: " + zeroOutside + ", with bounds: " + withBounds + ": " + diff );

				// NaN where the first view has a weight (all but its outermost pixels), 7 where only the second one has
				assertEquals( 38 * 28 * 18, diff.nanBoth );
				assertEquals( 0, diff.nanOnlyReference + diff.nanOnlyOther );
				assertEquals( 7, diff.max );
				assertEquals( 0, diff.maxAbs, 1e-5 );

				assertTrue( Float.isNaN( fused.getAt( 30, 15, 10 ).get() ) );
				assertEquals( 7, fused.getAt( 50, 15, 10 ).get(), 1e-5 );
				assertEquals( 7, fused.getAt( 39, 15, 10 ).get(), 1e-5 ); // the last pixel of the first view: it has no weight there
				assertEquals( 0, fused.getAt( -2, 15, 10 ).get() );
			}
	}

	private AffineTransform3D model( final ViewId viewId )
	{
		spimData.getViewRegistrations().getViewRegistration( viewId ).updateModel();
		return spimData.getViewRegistrations().getViewRegistration( viewId ).getModel().copy();
	}

	/**
	 * Images that are not stored arrays at 0: a translated image (min is not 0) gives what the image at 0 gives, and a
	 * computed image (it is sampled per target pixel, as the old code did it) what the same pixels in an array give
	 * (they are copied and transformed in blocks).
	 */
	@Test
	public void anyImage()
	{
		final AffineTransform3D t = transforms( img ).get( "calibration (1, 1, 3) and rotation" );
		final Interval bb = targetInterval( img, t );

		final RandomAccessibleInterval< FloatType > reference = BlkViews.cached( BlkViews.image( img, t, 1, 1, 0 ), bb, blockSize );

		// the same image at another place, the transformation takes it back
		final long[] offset = new long[] { 70, -30, 11 };
		final AffineTransform3D tTranslated = t.copy();
		final AffineTransform3D back = new AffineTransform3D();
		back.translate( -offset[ 0 ], -offset[ 1 ], -offset[ 2 ] );
		tTranslated.concatenate( back );

		final RandomAccessibleInterval< UnsignedShortType > translated = Views.translate( img, offset );

		final Difference diffTranslated = OldFusion.compare( reference, BlkViews.cached( BlkViews.image( translated, tTranslated, 1, 1, 0 ), bb, blockSize ) );
		System.out.println( "translated image: " + diffTranslated );
		assertTrue( diffTranslated.max > 1000, diffTranslated.toString() );
		assertTrue( diffTranslated.maxRel() < 1e-5, diffTranslated.toString() ); // measured 0

		assertEquals( 0, OldFusion.compare(
				BlkViews.cached( BlkViews.mask( img, null, t ), bb, blockSize ),
				BlkViews.cached( BlkViews.mask( translated, null, tTranslated ), bb, blockSize ) ).maxAbs );

		final Difference diffWeight = OldFusion.compare(
				BlkViews.cached( BlkViews.blending( img, new float[ 3 ], new float[] { 12, 12, 12 }, t ), bb, blockSize ),
				BlkViews.cached( BlkViews.blending( translated, new float[ 3 ], new float[] { 12, 12, 12 }, tTranslated ), bb, blockSize ) );
		assertTrue( diffWeight.maxAbs < 1e-5, diffWeight.toString() );

		// a computed image: no array behind it, every pixel is a function of its position
		final RandomAccessibleInterval< FloatType > computed = Views.interval(
				new FunctionRandomAccessible< FloatType >( 3, ( pos, value ) -> value.set( 5 + pos.getIntPosition( 0 ) + 2 * pos.getIntPosition( 1 ) * pos.getIntPosition( 2 ) ), FloatType::new ),
				img );

		final Img< FloatType > stored = ArrayImgs.floats( img.dimensionsAsLongArray() );
		final Cursor< FloatType > from = Views.flatIterable( computed ).cursor();
		for ( final FloatType to : stored )
			to.set( from.next() );

		for ( final int interpolation : new int[] { 1, 0 } )
		{
			// with a minimal and an outside value, and as it is (defined everywhere)
			for ( final boolean inside : new boolean[] { true, false } )
			{
				final Difference diffComputed = OldFusion.compare(
						BlkViews.cached( inside ? BlkViews.image( stored, t, interpolation, 1, 0 ) : BlkViews.image( stored, t, interpolation ), bb, blockSize ),
						BlkViews.cached( inside ? BlkViews.image( computed, t, interpolation, 1, 0 ) : BlkViews.image( computed, t, interpolation ), bb, blockSize ) );
				System.out.println( "computed image against the stored one, interpolation=" + interpolation + ", inside/outside=" + inside + ": " + diffComputed );

				assertTrue( diffComputed.max > 1000, diffComputed.toString() );

				// linear interpolation: measured 5.6e-7 of the range at most; nearest neighbor: another pixel for at most 11 of 6.5 million pixels
				if ( interpolation == 1 )
					assertTrue( diffComputed.maxRel() < 2e-4, diffComputed.toString() );
				else
					assertTrue( diffComputed.numAbove1Percent < 1e-5 * diffComputed.n && diffComputed.meanRel() < 1e-6, diffComputed.toString() );
			}

			// the computed image is what the old code gives for it: measured identical values, the same pixels inside
			final InsideDifference diffOld = compareInside(
					TransformView.transformView( computed, t, bb, 1, 0, interpolation ),
					BlkViews.cached( BlkViews.image( computed, t, interpolation, 1, 0 ), bb, blockSize ),
					bb, img, t );
			System.out.println( "computed image against the old code, interpolation=" + interpolation + ": " + diffOld );
			assertTrue( diffOld.bothInside > 100000 && diffOld.maxDistanceToBounds < boundsTolerance, diffOld.toString() );
			assertInterpolated( diffOld, interpolation, "computed image" );
		}
	}

	/** The transformation is copied: changing it afterwards changes neither image nor mask nor weight. */
	@Test
	public void transformIsCopied()
	{
		final AffineTransform3D t = transforms( img ).get( "sheared" ).copy();
		final Interval interval = new FinalInterval( new long[] { 10, 5, 20 }, new long[] { 70, 50, 60 } );

		final RandomAccessibleInterval< FloatType > computed = Views.interval(
				new FunctionRandomAccessible< FloatType >( 3, ( pos, value ) -> value.set( 5 + pos.getIntPosition( 0 ) + 2 * pos.getIntPosition( 1 ) * pos.getIntPosition( 2 ) ), FloatType::new ),
				img );

		final List< BlockSupplier< ? > > blocks = Arrays.asList(
				BlkViews.image( img, t, 1 ),
				BlkViews.image( img, t, 1, 1, 0 ),
				BlkViews.image( computed, t, 1 ),
				BlkViews.image( computed, t, 0, 1, 0 ),
				BlkViews.mask( img, null, t ),
				BlkViews.blending( img, new float[ 3 ], new float[] { 12, 12, 12 }, t ) );

		final List< RandomAccessibleInterval< ? extends RealType< ? > > > before = new ArrayList<>();
		for ( final BlockSupplier< ? > b : blocks )
			before.add( copy( b, interval ) );

		t.scale( 2 );
		t.translate( 50, -20, 10 );

		for ( int i = 0; i < blocks.size(); ++i )
		{
			final Difference diff = OldFusion.compare( before.get( i ), copy( blocks.get( i ), interval ) );

			assertTrue( diff.max > 0.5, "blocks " + i );
			assertEquals( 0, diff.maxAbs, "blocks " + i );
		}
	}

	@SuppressWarnings( { "unchecked", "rawtypes" } )
	private static RandomAccessibleInterval< ? extends RealType< ? > > copy( final BlockSupplier< ? > blocks, final Interval interval )
	{
		return ( RandomAccessibleInterval )BlockAlgoUtils.arrayImg( ( BlockSupplier )blocks, interval );
	}

	/** A 2-dimensional image (size 1 in z): image, mask and blending against the old code, which has its own 2d classes. */
	@Test
	public void image2d()
	{
		final RandomAccessibleInterval< UnsignedShortType > img2d = Views.interval( img, new FinalInterval( new long[] { 0, 0, 20 }, new long[] { img.max( 0 ), img.max( 1 ), 20 } ) );
		final Img< UnsignedShortType > plane = ArrayImgs.unsignedShorts( img.dimension( 0 ), img.dimension( 1 ), 1 );
		final Cursor< UnsignedShortType > from = Views.flatIterable( img2d ).cursor();
		for ( final UnsignedShortType to : plane )
			to.set( from.next() );

		final AffineTransform3D t = new AffineTransform3D();
		t.rotate( 2, 0.3 );
		t.scale( 0.8, 0.8, 1 );
		t.translate( 7.3, -4.1, 0 );

		final Interval bounds = Intervals.smallestContainingInterval( t.estimateBounds( plane ) );
		final Interval bb = new FinalInterval( new long[] { bounds.min( 0 ) - 5, bounds.min( 1 ) - 5, 0 }, new long[] { bounds.max( 0 ) + 5, bounds.max( 1 ) + 5, 0 } );

		final InsideDifference diff = compareInside(
				TransformView.transformView( plane, t, bb, 1, 0, 1 ),
				BlkViews.cached( BlkViews.image( plane, t, 1, 1, 0 ), bb, blockSize ),
				bb, new FinalInterval( new long[] { 0, 0, -1000 }, new long[] { plane.max( 0 ), plane.max( 1 ), 1000 } ), t );
		System.out.println( "2d image: " + diff );
		assertTrue( diff.bothInside > 5000, diff.toString() );
		assertTrue( diff.maxDistanceToBounds < boundsTolerance, diff.toString() );
		assertInterpolated( diff, 1, "2d image" );

		final float[] border = new float[] { 2, 2, 2 };
		final float[] range = new float[] { 15, 15, 15 };

		final Difference diffWeight = OldFusion.compare(
				TransformWeight.transformBlending( plane, border, range, t, bb ),
				BlkViews.cached( BlkViews.blending( plane, border, range, t ), bb, blockSize ) );
		System.out.println( "2d blending: " + diffWeight );
		assertEquals( 1, diffWeight.max );
		assertTrue( diffWeight.maxAbs < 0.003, diffWeight.toString() );

		// the plane above has no data
		final Interval above = Intervals.translate( bb, 0, 0, 1 );
		assertEquals( 0, FusionTools.minMax( BlkViews.cached( BlkViews.image( plane, t, 1, 1, 0 ), above, blockSize ) )[ 1 ] );
		assertEquals( 0, FusionTools.minMax( BlkViews.cached( BlkViews.blending( plane, border, range, t ), above, blockSize ) )[ 1 ] );
	}

	/** {@code cached} shows the interval that is asked for, wherever it is, and computes it in blocks. */
	@Test
	public void cached()
	{
		final AffineTransform3D t = transforms( img ).get( "sheared" );
		final BlockSupplier< FloatType > blocks = BlkViews.image( img, t, 1, 1, 0 );

		final Interval interval = new FinalInterval( new long[] { 13, -7, 21 }, new long[] { 90, 60, 75 } );
		final RandomAccessibleInterval< FloatType > image = BlkViews.cached( blocks, interval, 32 );

		assertArrayEquals( interval.minAsLongArray(), image.minAsLongArray() );
		assertArrayEquals( interval.maxAsLongArray(), image.maxAsLongArray() );

		// the same interval copied as one block: the interpolation adds up float steps along the lines of a block, so
		// the blocks matter a little (measured: 6.4e-5 of the range at most)
		final Difference diff = OldFusion.compare( BlockAlgoUtils.arrayImg( blocks, interval ), image );
		System.out.println( "one block against blocks of 32: " + diff );
		assertTrue( diff.max > 500, diff.toString() );
		assertTrue( diff.maxRel() < 2e-4, diff.toString() );

		// an interval at 0 (other blocks)
		final Interval zeroMin = new FinalInterval( 50, 40, 30 );
		final RandomAccessibleInterval< FloatType > imageZeroMin = BlkViews.cached( blocks, zeroMin, 32 );
		assertArrayEquals( new long[ 3 ], imageZeroMin.minAsLongArray() );
		assertArrayEquals( zeroMin.maxAsLongArray(), imageZeroMin.maxAsLongArray() );

		final Interval both = Intervals.intersect( interval, zeroMin );
		assertTrue( OldFusion.compare( Views.interval( image, both ), Views.interval( imageZeroMin, both ) ).maxRel() < 2e-4 );
	}

	/**
	 * {@code cachedBounded} shows the same image and holds on to the blocks it computed: with room for all blocks
	 * each one is computed once, however often it is read; with room for fewer, blocks are computed again.
	 */
	@Test
	public void cachedBounded()
	{
		final AffineTransform3D t = transforms( img ).get( "sheared" );
		final BlockSupplier< FloatType > blocks = BlkViews.image( img, t, 1, 1, 0 );

		final Interval interval = new FinalInterval( new long[] { 13, -7, 21 }, new long[] { 90, 60, 75 } );
		final RandomAccessibleInterval< FloatType > image = BlkViews.cached( blocks, interval, 32 );

		long numBlocks = 1;
		for ( int d = 0; d < 3; ++d )
			numBlocks *= ( interval.dimension( d ) + 31 ) / 32;

		final AtomicInteger computed = new AtomicInteger();
		final RandomAccessibleInterval< FloatType > held = BlkViews.cachedBounded( new Counting( blocks, computed ), interval, 1000, 32 );

		assertArrayEquals( interval.minAsLongArray(), held.minAsLongArray() );
		assertArrayEquals( interval.maxAsLongArray(), held.maxAsLongArray() );
		assertEquals( 0, computed.get() );

		// read twice
		for ( int i = 0; i < 2; ++i )
		{
			final Difference diff = OldFusion.compare( image, held );
			assertTrue( diff.max > 500, diff.toString() );
			assertEquals( 0, diff.maxAbs );
		}

		assertEquals( numBlocks, computed.get() );

		// room for one block
		computed.set( 0 );
		assertEquals( 0, OldFusion.compare( image, BlkViews.cachedBounded( new Counting( blocks, computed ), interval, 1, 32 ) ).maxAbs );
		assertTrue( computed.get() >= numBlocks );

		// an interval at 0
		final Interval zeroMin = new FinalInterval( 50, 40, 30 );
		final RandomAccessibleInterval< FloatType > heldZeroMin = BlkViews.cachedBounded( blocks, zeroMin, 1000, 32 );
		assertArrayEquals( new long[ 3 ], heldZeroMin.minAsLongArray() );
		assertEquals( 0, OldFusion.compare( BlkViews.cached( blocks, zeroMin, 32 ), heldZeroMin ).maxAbs );
	}

	/** counts the blocks that are computed */
	private static class Counting implements BlockSupplier< FloatType >
	{
		private final BlockSupplier< FloatType > blocks;

		private final AtomicInteger count;

		Counting( final BlockSupplier< FloatType > blocks, final AtomicInteger count )
		{
			this.blocks = blocks;
			this.count = count;
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			count.incrementAndGet();
			blocks.copy( interval, dest );
		}

		@Override
		public BlockSupplier< FloatType > threadSafe()
		{
			return new Counting( blocks.threadSafe(), count );
		}

		@Override
		public BlockSupplier< FloatType > independentCopy()
		{
			return new Counting( blocks.independentCopy(), count );
		}

		@Override
		public int numDimensions()
		{
			return blocks.numDimensions();
		}

		@Override
		public FloatType getType()
		{
			return blocks.getType();
		}
	}
}
