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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.gauss3.Gauss3;
import net.imglib2.cache.img.CachedCellImg;
import net.imglib2.exception.IncompatibleTypeException;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgFactory;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.cell.CellImg;
import net.imglib2.img.cell.CellImgFactory;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunction;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxMaximal;
import net.preibisch.mvrecon.process.deconvolution.DeconView;
import net.preibisch.mvrecon.process.deconvolution.DeconViewPSF.PSFTYPE;
import net.preibisch.mvrecon.process.deconvolution.DeconViews;
import net.preibisch.mvrecon.process.deconvolution.MultiViewDeconvolution;
import net.preibisch.mvrecon.process.deconvolution.MultiViewDeconvolutionSeq;
import net.preibisch.mvrecon.process.deconvolution.init.PsiInitBlurredFused;
import net.preibisch.mvrecon.process.deconvolution.init.PsiInitBlurredFusedFactory;
import net.preibisch.mvrecon.process.deconvolution.iteration.sequential.ComputeBlockSeqThreadCPUFactory;
import net.preibisch.mvrecon.process.deconvolution.normalization.AdjustInput;
import net.preibisch.mvrecon.process.deconvolution.normalization.NormalizingRandomAccessibleInterval;
import net.preibisch.mvrecon.process.deconvolution.util.PSFPreparation;
import net.preibisch.mvrecon.process.deconvolution.util.ProcessInputImages;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.blk.BlkViews;
import net.preibisch.mvrecon.process.fusion.intensity.Coefficients;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.tests.OldFusion.DeconvolutionInputs;
import net.preibisch.mvrecon.tests.OldFusion.DeconvolutionView;
import net.preibisch.mvrecon.tests.OldFusion.Difference;
import net.preibisch.simulation.imgloader.SimulatedBeadsImgLoader;

/**
 * The input of the multi-view deconvolution ({@link ProcessInputImages}: per virtual view the fused image of its
 * views, the weight and the normalized weight) and the default initialization ({@link PsiInitBlurredFused}), which
 * were ported from the old virtual fusion to the block-based fusion ({@link BlkViews}), against what the old code
 * computed.
 * <p>
 * The reference is {@link OldFusion#deconvolutionInputs}, the old input re-created from the old building blocks.
 * Before the port it was compared with the old {@code ProcessInputImages} itself, for the settings of this test:
 * all images, weights and normalized weights were identical bit for bit. The sums and the numbers of non-zero
 * pixels that the old code computed are kept here ({@link #reference}), and the re-creation is tested against
 * them.
 * <p>
 * Old and new are not bit-identical, for the reasons that {@link TestBlkViews} lists: the two tables of the
 * blending ramp (the weights differ by up to 0.003 per view), the interpolation (1e-4 of the intensity range), and
 * the positions exactly on the bounds of a view. What the deconvolution relies on is tested exactly: an image is
 * either 0 or at least 1, it is at least 1 inside the views and 0 outside of them, and a weight is 0 exactly where
 * its blending does not reach.
 * <p>
 * The dataset: four simulated views, each with another registration, as two virtual views of two views each; a
 * bounding box that cuts the views off; with and without downsampling; a negative and a positive border of the
 * blending of the deconvolution; with and without intensity adjustments.
 */
public class TestDeconvolutionInputs
{
	/** what the tests build the input with */
	private static class Setting
	{
		final double downsampling;
		final float rangeFusion, borderFusion, rangeDecon, borderDecon;
		final boolean adjustIntensities;

		/**
		 * @param downsampling - {@code Double.NaN} for none
		 * @param rangeDecon - range of the blending of the deconvolution
		 * @param borderDecon - border of the blending of the deconvolution at full resolution (the plugin divides it by the downsampling)
		 * @param adjustIntensities - with the intensity adjustments of {@link #coefficients()}
		 */
		Setting( final double downsampling, final float rangeDecon, final float borderDecon, final boolean adjustIntensities )
		{
			this.downsampling = downsampling;
			this.rangeFusion = FusionTools.defaultBlendingRange;
			this.borderFusion = FusionTools.defaultBlendingBorder;
			this.rangeDecon = rangeDecon;
			this.borderDecon = borderDecon / ( Double.isNaN( downsampling ) ? 1.0f : ( float )downsampling );
			this.adjustIntensities = adjustIntensities;
		}

		@Override
		public String toString()
		{
			return "downsampling " + downsampling + ", blending of the fusion " + rangeFusion + "/" + borderFusion + ", of the deconvolution " + rangeDecon + "/" + borderDecon + ( adjustIntensities ? ", intensities adjusted" : "" );
		}
	}

	/** the defaults of the plugin at a downsampling of 2 and without downsampling, a positive border at a downsampling of 3, intensity adjustments */
	private static final Setting[] settings = new Setting[] {
			new Setting( 2, MultiViewDeconvolution.defaultBlendingRange, MultiViewDeconvolution.defaultBlendingBorder, false ),
			new Setting( Double.NaN, MultiViewDeconvolution.defaultBlendingRange, MultiViewDeconvolution.defaultBlendingBorder, false ),
			new Setting( 3, 8, 6, false ),
			new Setting( 2, MultiViewDeconvolution.defaultBlendingRange, MultiViewDeconvolution.defaultBlendingBorder, true ) };

	/**
	 * What {@code ProcessInputImages} computed for the settings before it was ported (commit b01b2aa1f), over both
	 * virtual views: { sum of the images, number of their pixels that are not 0, sum of the weights, number of their
	 * pixels that are not 0, sum of the normalized weights }.
	 */
	private static final double[][] reference = new double[][] {
			{ 1991468.3693358898, 249813, 254829.2820604868, 342954, 144822.60563827376 },
			{ 1.5901926182704687E7, 1976968, 2996941.6503290753, 2697618, 1397520.0806732005 },
			{ 597242.9177981615, 74725, 15024.019973789338, 51859, 13417.454325645227 },
			{ 2210221.117061734, 249813, 254829.2820604868, 342954, 144822.60563827376 } };

	/** tolerance of a position in pixels of a view, for telling inside from outside */
	private static final double tolerance = 1e-3;

	/** the old blending weight is exactly 0 for the first 0.0005 of its ramp (the first of the 1001 entries of its table) */
	private static final double zeroOfOldRamp = 0.0005;

	private SpimData2 spimData;
	private List< ViewId > viewIds;
	private List< Group< ViewDescription > > groups;
	private Interval boundingBox;
	private ExecutorService service;

	@BeforeEach
	public void setUp()
	{
		spimData = SpimData2.convert( SimulatedBeadsImgLoader.spimdataExample( new int[] { 0, 45, 90, 135 }, 0, 200, new double[] { 1, 1, 3 }, new FinalInterval( 128, 128, 50 ) ) );
		viewIds = new ArrayList<>( spimData.getSequenceDescription().getViewDescriptions().keySet() );
		Collections.sort( viewIds );

		// the simulated views are all at the same place
		OldFusion.registerDifferently( spimData, viewIds );

		// that gave the fourth view the transformation of the first one
		final AffineTransform3D t = new AffineTransform3D();
		t.rotate( 1, -0.2 );
		t.translate( -14.6, 21.3, 9.4 );
		spimData.getViewRegistrations().getViewRegistration( viewIds.get( 3 ) ).preconcatenateTransform( new ViewTransformAffine( "test: fourth view", t ) );

		// two virtual views of two views each
		groups = new ArrayList<>();

		for ( int i = 0; i < viewIds.size(); i += 2 )
		{
			final Group< ViewDescription > group = new Group<>();
			group.getViews().add( spimData.getSequenceDescription().getViewDescription( viewIds.get( i ) ) );
			group.getViews().add( spimData.getSequenceDescription().getViewDescription( viewIds.get( i + 1 ) ) );
			groups.add( group );
		}

		// a part of the bounding box of all views, so that views are cut off
		boundingBox = Intervals.expand( new BoundingBoxMaximal( viewIds, spimData ).estimate( "max" ), new long[] { -10, -20, -15 } );

		service = DeconViews.createExecutorService();
	}

	@AfterEach
	public void tearDown()
	{
		service.shutdown();
	}

	/** intensity adjustments of the first and the third view: 2x2x2 regions with a gain and an offset each (some offsets are negative) */
	private Map< ViewId, Coefficients > coefficients()
	{
		final Map< ViewId, Coefficients > coefficients = new HashMap<>();

		coefficients.put( viewIds.get( 0 ), new Coefficients( new double[][] { { 0.8, 1.1, 0.9, 1.2, 1.0, 1.3, 0.7, 1.05 }, { 5, -3, 0, 10, 2, -4, 6, 1 } }, 2, 2, 2 ) );
		coefficients.put( viewIds.get( 2 ), new Coefficients( new double[][] { { 1.2, 0.9, 1.0, 0.75, 1.1, 0.95, 1.15, 0.85 }, { -2, 4, 8, 0, -5, 3, 1, 7 } }, 2, 2, 2 ) );

		return coefficients;
	}

	/** the input as the old code built it */
	private DeconvolutionInputs< ViewDescription > oldInputs( final Setting s )
	{
		return OldFusion.deconvolutionInputs(
				spimData, groups, boundingBox, s.downsampling, s.rangeFusion, s.borderFusion, s.rangeDecon, s.borderDecon, 1.0, s.adjustIntensities ? coefficients() : null );
	}

	/** the ported class as the plugin sets it up: virtual images and weights, nothing is computed yet */
	private ProcessInputImages< ViewDescription > newInputs( final Setting s )
	{
		final ProcessInputImages< ViewDescription > fusion = new ProcessInputImages<>(
				spimData, groups, service, boundingBox, s.downsampling, true, s.rangeFusion, s.borderFusion, true, s.rangeDecon, s.borderDecon, s.adjustIntensities ? coefficients() : null );

		fusion.fuseGroups();
		fusion.normalizeWeights( 1.0, MultiViewDeconvolution.additionalSmoothBlending, MultiViewDeconvolution.maxDiffRange, MultiViewDeconvolution.scalingRange );

		return fusion;
	}

	private static double sum( final RandomAccessibleInterval< FloatType > img )
	{
		double sum = 0;

		for ( final FloatType t : Views.flatIterable( img ) )
			sum += t.getRealDouble();

		return sum;
	}

	private static long numNonZero( final RandomAccessibleInterval< FloatType > img )
	{
		long n = 0;

		for ( final FloatType t : Views.flatIterable( img ) )
			if ( t.get() != 0 )
				++n;

		return n;
	}

	private static Img< FloatType > copy( final RandomAccessibleInterval< FloatType > img )
	{
		return FusionTools.copyImgNoTranslation( img, new ArrayImgFactory<>( new FloatType() ), new FloatType(), null );
	}

	/** @return what {@link #reference} holds */
	private static double[] sums( final DeconvolutionInputs< ViewDescription > inputs )
	{
		final double[] sums = new double[ 5 ];

		for ( int g = 0; g < inputs.groups.size(); ++g )
		{
			sums[ 0 ] += sum( inputs.images.get( g ) );
			sums[ 1 ] += numNonZero( inputs.images.get( g ) );
			sums[ 2 ] += sum( inputs.weights.get( g ) );
			sums[ 3 ] += numNonZero( inputs.weights.get( g ) );
			sums[ 4 ] += sum( inputs.normalizedWeights.get( g ) );
		}

		return sums;
	}

	/**
	 * Where a pixel of the bounding box is in a view, for one of its two blendings: the smallest distance, over
	 * the dimensions, from where the blending starts ({@code border} pixels inside the image, outside of it for a
	 * negative border) to the position of the pixel in the image, in pixels and relative to the range of the
	 * blending. It is negative where the blending does not reach. For a border of 0 it is the distance to the
	 * bounds of the image.
	 */
	private static class Position
	{
		private final double[] global = new double[ 3 ];
		private final double[] local = new double[ 3 ];

		double distance, relativeDistance;

		void set( final DeconvolutionView view, final Interval boundingBox, final Cursor< ? > pixel, final float[] border, final float[] range )
		{
			for ( int d = 0; d < 3; ++d )
				global[ d ] = pixel.getDoublePosition( d ) + boundingBox.min( d );

			view.model.applyInverse( local, global );

			distance = Double.MAX_VALUE;
			relativeDistance = Double.MAX_VALUE;

			for ( int d = 0; d < 3; ++d )
			{
				final double dist = Math.min( local[ d ] - view.image.min( d ), view.image.max( d ) - local[ d ] ) - border[ d ];

				distance = Math.min( distance, dist );
				relativeDistance = Math.min( relativeDistance, dist / range[ d ] );
			}
		}
	}

	/** the sum of the blending weights of the fusion over the views of a virtual view, as the block-based fusion computes them */
	private static RandomAccessibleInterval< FloatType > sumOfFusionWeights( final List< DeconvolutionView > views, final Interval boundingBox )
	{
		final List< BlockSupplier< FloatType > > weights = new ArrayList<>();

		for ( final DeconvolutionView view : views )
			weights.add( BlkViews.blending( view.image, view.borderFusion, view.rangeFusion, view.model ) );

		return Views.zeroMin( BlkViews.cached( BlkViews.sum( weights, null ), boundingBox, 64 ) );
	}

	/**
	 * The images, the weights and the normalized weights of the virtual views against the old ones, and the
	 * properties the deconvolution relies on.
	 */
	@Test
	public void imagesAndWeights()
	{
		for ( int s = 0; s < settings.length; ++s )
		{
			final Setting setting = settings[ s ];
			final DeconvolutionInputs< ViewDescription > old = oldInputs( setting );

			// the re-created old input is what the code before the port computed
			final double[] sums = sums( old );
			System.out.println( setting + ", bounding box " + Util.printInterval( old.boundingBox ) + ": sums of the old input " + Arrays.toString( sums ) );

			assertEquals( reference[ s ][ 0 ], sums[ 0 ], 1e-6 * reference[ s ][ 0 ], setting.toString() );
			assertEquals( reference[ s ][ 1 ], sums[ 1 ], setting.toString() );
			assertEquals( reference[ s ][ 2 ], sums[ 2 ], 1e-6 * reference[ s ][ 2 ], setting.toString() );
			assertEquals( reference[ s ][ 3 ], sums[ 3 ], setting.toString() );
			assertEquals( reference[ s ][ 4 ], sums[ 4 ], 1e-6 * reference[ s ][ 4 ], setting.toString() );

			final ProcessInputImages< ViewDescription > fusion = newInputs( setting );

			assertArrayEquals( old.boundingBox.minAsLongArray(), fusion.getDownsampledBoundingBox().minAsLongArray() );
			assertArrayEquals( old.boundingBox.maxAsLongArray(), fusion.getDownsampledBoundingBox().maxAsLongArray() );
			assertEquals( old.groups, fusion.getGroups() );

			// the registrations that the PSFs are transformed with
			assertEquals( viewIds.size(), fusion.getDownsampledModels().size() );
			for ( final ViewDescription view : old.models.keySet() )
				assertArrayEquals( old.models.get( view ).getRowPackedCopy(), fusion.getDownsampledModels().get( view ).getRowPackedCopy(), setting + ", " + Group.pvid( view ) );

			for ( int g = 0; g < old.groups.size(); ++g )
			{
				final Group< ViewDescription > group = old.groups.get( g );
				final String name = "virtual view " + g + ", " + setting;

				final RandomAccessibleInterval< FloatType > image = fusion.getImages().get( group );
				final RandomAccessibleInterval< FloatType > weight = fusion.getUnnormalizedWeights().get( group );
				final RandomAccessibleInterval< FloatType > normalizedWeight = fusion.getNormalizedWeights().get( group );

				for ( final RandomAccessibleInterval< FloatType > img : Arrays.asList( image, weight, normalizedWeight ) )
				{
					assertArrayEquals( new long[ 3 ], img.minAsLongArray(), name );
					assertArrayEquals( old.boundingBox.dimensionsAsLongArray(), img.dimensionsAsLongArray(), name );
				}

				assertImage( name, old.images.get( g ), copy( image ), old.views.get( g ), old.boundingBox );
				assertWeight( name, old.weights.get( g ), copy( weight ), old.views.get( g ), old.boundingBox );
				assertNormalizedWeight( name, old.normalizedWeights.get( g ), copy( normalizedWeight ), copy( weight ) );
			}
		}
	}

	/**
	 * The fused image of a virtual view against the old one, and where it has data.
	 * <p>
	 * Measured over the settings and virtual views: correlation 0.9974 to 0.9997, mean absolute difference 2.5e-6 to
	 * 5.1e-5 of the intensity range; 10 to 209 pixels (at most 0.1%) differ by more than 1% of the range, by up to 48% of
	 * it, all of them where the sum of the blending weights of the views is below 0.1 and most where it is below 0.01:
	 * the rim of the data of the virtual view, where its views are at the very beginning of their ramps and the two
	 * tables give them other proportions (see {@link OldFusion#assertFusedAlike}; these views are small against the
	 * blending range of 40 px, downsampled no pixel has a sum of weights of 0.5). 38 to 729 pixels (at most 0.3% of those
	 * with data) have data only in the new image, none only in the old one.
	 */
	private static void assertImage(
			final String name,
			final Img< FloatType > old,
			final Img< FloatType > image,
			final List< DeconvolutionView > views,
			final Interval boundingBox )
	{
		final Difference diff = OldFusion.assertFusedAlike( name + ", image", old, image, sumOfFusionWeights( views, boundingBox ) );

		assertTrue( diff.n > 50000 && diff.max > 500, diff.toString() );
		assertTrue( diff.correlation > 0.995, diff.toString() );
		assertTrue( diff.meanRel() < 2e-4, diff.toString() );
		assertTrue( diff.numAbove1Percent < 2e-3 * diff.n, diff.toString() );

		final Cursor< FloatType > o = old.localizingCursor();
		final Cursor< FloatType > n = image.cursor();
		final Position position = new Position();

		long data = 0, noData = 0, onlyOld = 0, onlyNew = 0, inside = 0, outside = 0;

		while ( o.hasNext() )
		{
			final float oldValue = o.next().get();
			final float value = n.next().get();

			// either no data, or at least the minimal value
			assertTrue( value == MultiViewDeconvolution.outsideValueImg || value >= MultiViewDeconvolution.minValueImg, name + ": " + value );

			// how far inside of a view the pixel is, for the view it is deepest inside of (negative: outside of all views)
			double distance = -Double.MAX_VALUE, relativeDistance = -Double.MAX_VALUE;

			for ( final DeconvolutionView view : views )
			{
				position.set( view, boundingBox, o, view.borderFusion, view.rangeFusion );

				distance = Math.max( distance, position.distance );
				relativeDistance = Math.max( relativeDistance, position.relativeDistance );
			}

			// inside of a view there is data, outside of all views there is none
			if ( distance > tolerance )
			{
				assertTrue( value >= MultiViewDeconvolution.minValueImg, name + ": " + value + " at " + Util.printCoordinates( o ) );
				++inside;
			}
			else if ( distance < -tolerance )
			{
				assertEquals( MultiViewDeconvolution.outsideValueImg, value, name + " at " + Util.printCoordinates( o ) );
				++outside;
			}

			if ( value != 0 )
				++data;
			else
				++noData;

			if ( oldValue != 0 && value == 0 )
			{
				++onlyOld;
			}
			else if ( oldValue == 0 && value != 0 )
			{
				// in every view the pixel is inside of, it is where the old blending weight is still 0
				assertTrue( relativeDistance < zeroOfOldRamp + 1e-4, name + ": " + relativeDistance + " at " + Util.printCoordinates( o ) );
				++onlyNew;
			}
		}

		System.out.println( name + ", image: " + data + " pixels with data, " + noData + " without; with data only in the old image: " + onlyOld + ", only in the new one: " + onlyNew +
				"; " + inside + " pixels inside of a view, " + outside + " outside of all views" );

		assertTrue( inside > 20000 && outside > 3000, name );

		// no pixel lost its data, and the new image has data for a few pixels more (where the old weight is still 0)
		assertEquals( 0, onlyOld, name );
		assertTrue( onlyNew < 0.01 * data, name );
	}

	/**
	 * The weight of a virtual view (the sum of the blending weights of its two views) against the old one, and where
	 * it is 0.
	 * <p>
	 * Measured: the two tables of the ramp differ by up to 0.0029 for the sum of two views, on average by up to 3.1e-4;
	 * correlation 1 - 7e-7 and better. 0 to 251 pixels are not 0 only in the new weight (below 1e-4 each), none only in
	 * the old one.
	 */
	private static void assertWeight(
			final String name,
			final Img< FloatType > old,
			final Img< FloatType > weight,
			final List< DeconvolutionView > views,
			final Interval boundingBox )
	{
		final Difference diff = OldFusion.compare( old, weight );
		System.out.println( name + ", weight: " + diff );

		assertEquals( 0, diff.min );
		assertTrue( diff.max > 1 && diff.max <= 2, diff.toString() );
		assertTrue( diff.maxAbs < 0.005, diff.toString() );
		assertTrue( diff.meanAbs < 5e-4, diff.toString() );
		assertTrue( diff.correlation > 0.999999, diff.toString() );

		final Cursor< FloatType > o = old.localizingCursor();
		final Cursor< FloatType > n = weight.cursor();
		final Position position = new Position();

		long onlyOld = 0, onlyNew = 0, reached = 0, notReached = 0;

		while ( o.hasNext() )
		{
			final float oldValue = o.next().get();
			final float value = n.next().get();

			// how far the blending of a view reaches beyond the pixel, for the view that reaches furthest (negative: none does)
			double distance = -Double.MAX_VALUE;

			for ( final DeconvolutionView view : views )
			{
				position.set( view, boundingBox, o, view.borderDecon, view.rangeDecon );
				distance = Math.max( distance, position.distance );
			}

			if ( distance > tolerance )
			{
				assertTrue( value > 0, name + " at " + Util.printCoordinates( o ) );
				++reached;
			}
			else if ( distance < -tolerance )
			{
				assertEquals( 0, value, name + " at " + Util.printCoordinates( o ) );
				++notReached;
			}

			if ( oldValue != 0 && value == 0 )
			{
				++onlyOld;
			}
			else if ( oldValue == 0 && value != 0 )
			{
				// the very beginning of the ramp, where the old weight is still 0
				assertTrue( value < 1e-4, name + ": " + value + " at " + Util.printCoordinates( o ) );
				++onlyNew;
			}
		}

		System.out.println( name + ", weight: the blending reaches " + reached + " pixels and does not reach " + notReached + "; not 0 only in the old weight: " + onlyOld + ", only in the new one: " + onlyNew );

		assertTrue( reached > 20000 && notReached > 1000, name );
		assertEquals( 0, onlyOld, name );
		assertTrue( onlyNew < 0.01 * reached, name );
	}

	/** The normalized weight, which the deconvolution uses, against the old one. Measured: they differ by up to 0.0023. */
	private static void assertNormalizedWeight(
			final String name,
			final Img< FloatType > old,
			final Img< FloatType > normalizedWeight,
			final Img< FloatType > weight )
	{
		final Difference diff = OldFusion.compare( old, normalizedWeight );
		System.out.println( name + ", normalized weight: " + diff );

		assertEquals( 0, diff.min );
		assertTrue( diff.max > 0.9 && diff.max <= 1, diff.toString() );
		assertTrue( diff.maxAbs < 0.005, diff.toString() );
		assertTrue( diff.correlation > 0.999999, diff.toString() );

		// it is 0 exactly where the weight is 0, and at most 1
		final Cursor< FloatType > w = weight.cursor();

		for ( final FloatType n : normalizedWeight )
		{
			assertEquals( w.next().get() != 0, n.get() != 0, name );
			assertTrue( n.get() >= 0 && n.get() <= 1, name );
		}
	}

	/**
	 * Virtual, cached and precomputed images and weights (the choices of the dialog) have the same values; they
	 * differ in how they are held.
	 */
	@Test
	public void heldAsChosen()
	{
		final ProcessInputImages< ViewDescription > fusion = newInputs( settings[ 0 ] );
		final List< Group< ViewDescription > > groups = fusion.getGroups();

		final List< Img< FloatType > > images = new ArrayList<>(), weights = new ArrayList<>(), normalizedWeights = new ArrayList<>();

		// virtual: computed in blocks that are kept while memory allows, the normalized weights per pixel
		for ( final Group< ViewDescription > group : groups )
		{
			assertTrue( fusion.getImages().get( group ) instanceof CachedCellImg );
			assertTrue( fusion.getUnnormalizedWeights().get( group ) instanceof CachedCellImg );
			assertTrue( fusion.getNormalizedWeights().get( group ) instanceof NormalizingRandomAccessibleInterval );

			images.add( copy( fusion.getImages().get( group ) ) );
			weights.add( copy( fusion.getUnnormalizedWeights().get( group ) ) );
			normalizedWeights.add( copy( fusion.getNormalizedWeights().get( group ) ) );

			assertTrue( FusionTools.minMax( images.get( images.size() - 1 ) )[ 1 ] > 500 );
			assertTrue( FusionTools.minMax( weights.get( weights.size() - 1 ) )[ 1 ] > 1 );
			assertTrue( FusionTools.minMax( normalizedWeights.get( normalizedWeights.size() - 1 ) )[ 1 ] > 0.9 );
		}

		// cached: blocks that are held; only two of them at a time (the others are computed again), and all of them
		for ( final int maxCacheSize : new int[] { 2, MultiViewDeconvolution.maxCacheSize } )
		{
			fusion.cacheImages( MultiViewDeconvolution.cellDim, maxCacheSize );
			fusion.cacheUnnormalizedWeights( MultiViewDeconvolution.cellDim, maxCacheSize );
			fusion.cacheNormalizedWeights( MultiViewDeconvolution.cellDim, maxCacheSize );

			for ( int g = 0; g < groups.size(); ++g )
			{
				assertTrue( fusion.getImages().get( groups.get( g ) ) instanceof CachedCellImg );
				assertTrue( fusion.getUnnormalizedWeights().get( groups.get( g ) ) instanceof CachedCellImg );
				assertTrue( fusion.getNormalizedWeights().get( groups.get( g ) ) instanceof CachedCellImg );

				assertEquals( 0, OldFusion.compare( images.get( g ), fusion.getImages().get( groups.get( g ) ) ).maxAbs );
				assertEquals( 0, OldFusion.compare( weights.get( g ), fusion.getUnnormalizedWeights().get( groups.get( g ) ) ).maxAbs );
				assertEquals( 0, OldFusion.compare( normalizedWeights.get( g ), fusion.getNormalizedWeights().get( groups.get( g ) ) ).maxAbs );
			}
		}

		// precomputed: copies in memory
		fusion.copyImages( new CellImgFactory<>( new FloatType(), 64 ) );
		fusion.copyUnnormalizedWeights( new CellImgFactory<>( new FloatType(), 64 ) );
		fusion.copyNormalizedWeights( new CellImgFactory<>( new FloatType(), 64 ) );

		for ( int g = 0; g < groups.size(); ++g )
		{
			assertTrue( fusion.getImages().get( groups.get( g ) ) instanceof CellImg );
			assertTrue( fusion.getUnnormalizedWeights().get( groups.get( g ) ) instanceof CellImg );
			assertTrue( fusion.getNormalizedWeights().get( groups.get( g ) ) instanceof CellImg );

			assertEquals( 0, OldFusion.compare( images.get( g ), fusion.getImages().get( groups.get( g ) ) ).maxAbs );
			assertEquals( 0, OldFusion.compare( weights.get( g ), fusion.getUnnormalizedWeights().get( groups.get( g ) ) ).maxAbs );
			assertEquals( 0, OldFusion.compare( normalizedWeights.get( g ), fusion.getNormalizedWeights().get( groups.get( g ) ) ).maxAbs );
		}
	}

	/**
	 * Without blending (the plugin always blends): the image of a virtual view is the plain average of its views
	 * that have data at a pixel, and every view has a weight of 1 everywhere.
	 */
	@Test
	public void withoutBlending()
	{
		final Setting s = settings[ 0 ];

		final ProcessInputImages< ViewDescription > fusion = new ProcessInputImages<>(
				spimData, groups, service, boundingBox, s.downsampling, false, Float.NaN, Float.NaN, false, Float.NaN, Float.NaN, null );

		fusion.fuseGroups();
		fusion.normalizeWeights();

		// for the geometry of the views
		final DeconvolutionInputs< ViewDescription > old = oldInputs( s );

		for ( int g = 0; g < old.groups.size(); ++g )
		{
			// the views of the virtual view, each alone
			final List< Cursor< FloatType > > views = new ArrayList<>();

			for ( final DeconvolutionView view : old.views.get( g ) )
				views.add( Views.flatIterable( BlkViews.cached(
						BlkViews.image( TestBlkViews.image( spimData, viewIds.get( 2 * g + views.size() ) ), view.model, 1, MultiViewDeconvolution.minValueImg, MultiViewDeconvolution.outsideValueImg ),
						old.boundingBox, MultiViewDeconvolution.cellDim ) ).cursor() );

			long one = 0, both = 0, none = 0;

			for ( final FloatType fused : Views.flatIterable( fusion.getImages().get( old.groups.get( g ) ) ) )
			{
				double sum = 0;
				int n = 0;

				for ( final Cursor< FloatType > view : views )
				{
					final float value = view.next().get();

					if ( value != 0 )
					{
						sum += value;
						++n;
					}
				}

				assertEquals( n == 0 ? 0 : sum / n, fused.get(), 1e-4 * Math.max( 1, sum ) );

				if ( n == 0 )
					++none;
				else if ( n == 1 )
					++one;
				else
					++both;
			}

			System.out.println( "without blending, virtual view " + g + ": " + none + " pixels without data, " + one + " with data of one view, " + both + " of both" );
			assertTrue( none > 3000 && one > 20000 && both > 20000 );

			// two views with a weight of 1 each; the two virtual views, each limited to 1, share a pixel: 1/2
			assertArrayEquals( new float[] { 2, 2 }, FusionTools.minMax( fusion.getUnnormalizedWeights().get( old.groups.get( g ) ) ) );
			assertArrayEquals( new float[] { 0.5f, 0.5f }, FusionTools.minMax( fusion.getNormalizedWeights().get( old.groups.get( g ) ) ) );
		}
	}

	/** a Gaussian as the PSF of a view */
	private static ArrayImg< FloatType, ? > gaussian( final long[] size, final double[] sigma )
	{
		final ArrayImg< FloatType, ? > psf = ArrayImgs.floats( size );
		final Cursor< FloatType > c = psf.localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();

			double e = 0;
			for ( int d = 0; d < 3; ++d )
			{
				final double x = ( c.getDoublePosition( d ) - ( size[ d ] - 1 ) / 2.0 ) / sigma[ d ];
				e += x * x;
			}

			c.get().set( ( float )Math.exp( -e / 2 ) );
		}

		return psf;
	}

	/** the PSFs of the virtual views: a Gaussian per view, transformed with the downsampled registrations */
	private List< ArrayImg< FloatType, ? > > psfs( final ProcessInputImages< ViewDescription > fusion )
	{
		for ( final ViewId viewId : viewIds )
			spimData.getPointSpreadFunctions().addPSF( viewId, new PointSpreadFunction( spimData, viewId, gaussian( new long[] { 15, 15, 15 }, new double[] { 1.6, 1.6, 2.4 } ) ) );

		final HashMap< Group< ViewDescription >, ArrayImg< FloatType, ? > > transformed = PSFPreparation.loadGroupTransformPSFs( spimData.getPointSpreadFunctions(), fusion, false );

		final List< ArrayImg< FloatType, ? > > psfs = new ArrayList<>();

		for ( final Group< ViewDescription > group : fusion.getGroups() )
			psfs.add( transformed.get( group ) );

		return psfs;
	}

	/** the virtual views of the deconvolution for images and normalized weights, with (copies of) the PSFs */
	private List< DeconView > deconViews(
			final List< ? extends RandomAccessibleInterval< FloatType > > images,
			final List< ? extends RandomAccessibleInterval< FloatType > > normalizedWeights,
			final List< ArrayImg< FloatType, ? > > psfs,
			final int[] blockSize )
	{
		final List< DeconView > views = new ArrayList<>();

		for ( int g = 0; g < images.size(); ++g )
		{
			final DeconView view = new DeconView( service, images.get( g ), normalizedWeights.get( g ), psfs.get( g ).copy(), PSFTYPE.INDEPENDENT, blockSize, 1, true );

			assertTrue( view.getNumBlocks() > 1 );
			views.add( view );
		}

		return views;
	}

	/** @return the images and the normalized weights of the virtual views, in their order */
	private static List< List< RandomAccessibleInterval< FloatType > > > imagesAndNormalizedWeights( final ProcessInputImages< ViewDescription > fusion )
	{
		final List< RandomAccessibleInterval< FloatType > > images = new ArrayList<>(), normalizedWeights = new ArrayList<>();

		for ( final Group< ViewDescription > group : fusion.getGroups() )
		{
			images.add( fusion.getImages().get( group ) );
			normalizedWeights.add( fusion.getNormalizedWeights().get( group ) );
		}

		return Arrays.asList( images, normalizedWeights );
	}

	/**
	 * The default initialization of the deconvolved image, the blurred fusion of the virtual views
	 * ({@code PsiInitBlurredFused}; it fused with a subclass of the old virtual fusion): against its definition, and
	 * on the old input against what the old code computed.
	 */
	@Test
	public void blurredFusedInitialization() throws IncompatibleTypeException
	{
		final Setting s = settings[ 0 ];
		final ProcessInputImages< ViewDescription > fusion = newInputs( s );
		final DeconvolutionInputs< ViewDescription > old = oldInputs( s );

		final List< List< RandomAccessibleInterval< FloatType > > > input = imagesAndNormalizedWeights( fusion );
		final List< ArrayImg< FloatType, ? > > psfs = psfs( fusion );
		final int[] blockSize = new int[] { 64, 64, 64 };
		final long[] dim = old.images.get( 0 ).dimensionsAsLongArray();

		for ( final boolean oldInput : new boolean[] { true, false } )
		{
			final List< DeconView > views = oldInput ? deconViews( old.images, old.normalizedWeights, psfs, blockSize ) : deconViews( input.get( 0 ), input.get( 1 ), psfs, blockSize );

			// a deconvolved image in cells, as the plugin has it, and in one array
			for ( final Img< FloatType > psi : Arrays.asList( new CellImgFactory<>( new FloatType(), 64 ).create( dim ), ArrayImgs.floats( dim ) ) )
			{
				final PsiInitBlurredFused init = new PsiInitBlurredFused();

				assertTrue( init.runInitialization( psi, views, service ) );

				// the definition: the average of the views with data (an intensity above 0), weighted by their weights, blurred
				final Img< FloatType > expected = ArrayImgs.floats( dim );
				final float[] max = new float[ views.size() ];
				double sum = 0;
				long count = 0;

				final List< Cursor< FloatType > > i = new ArrayList<>(), w = new ArrayList<>();

				for ( final DeconView view : views )
				{
					i.add( Views.flatIterable( view.getImage() ).cursor() );
					w.add( Views.flatIterable( view.getWeight() ).cursor() );
				}

				for ( final FloatType e : expected )
				{
					double sumI = 0, sumW = 0, sumViews = 0;
					int numViews = 0;

					for ( int j = 0; j < views.size(); ++j )
					{
						final double intensity = i.get( j ).next().getRealDouble();
						final double weight = w.get( j ).next().getRealDouble();

						if ( intensity > 0 )
						{
							sumI += intensity * weight;
							sumW += weight;
							max[ j ] = Math.max( max[ j ], ( float )intensity );
							sumViews += intensity;
							++numViews;
						}
					}

					e.set( sumW > 0 ? ( float )( sumI / sumW ) : 0 );

					if ( numViews > 0 )
					{
						sum += sumViews / numViews;
						++count;
					}
				}

				final double sumFused = sum( expected );

				Gauss3.gauss( Util.getArrayFromValue( 5.0, 3 ), Views.extendMirrorSingle( expected ), expected );

				final Difference diff = OldFusion.compare( expected, psi );
				System.out.println( "blurred fused initialization, " + ( oldInput ? "old" : "new" ) + " input, " + psi.getClass().getSimpleName() + ": average " + init.getAvg() + ", max " + Arrays.toString( init.getMax() ) +
						", " + count + " pixels with data, sum before the blur " + sumFused + ", after it " + sum( psi ) + "; against the definition: " + diff );

				assertEquals( 0, diff.maxAbs );
				assertEquals( sum / count, init.getAvg(), 1e-9 * init.getAvg() );
				assertArrayEquals( max, init.getMax() );

				// what the old initialization (with FusedNonZeroRandomAccessibleInterval, commit b01b2aa1f) computed on the old input
				if ( oldInput )
				{
					assertEquals( 7.5875111243779445, init.getAvg(), 1e-6 );
					assertArrayEquals( new float[] { 1265.4775f, 1433.8452f }, init.getMax(), 1e-3f );
					assertEquals( 164304, count );
					assertEquals( 1265850.6968752146, sumFused, 1 );
					assertEquals( 1279784.6077833273, sum( psi ), 10 );
				}
			}
		}

		// no view has data: no initialization
		final Img< FloatType > empty = ArrayImgs.floats( dim );
		assertFalse( new PsiInitBlurredFused().runInitialization( ArrayImgs.floats( dim ), deconViews( Collections.nCopies( 2, empty ), old.normalizedWeights, psfs, blockSize ), service ) );
	}

	/**
	 * The sum that the PSFs of the deconvolution are normalized with ({@code AdjustInput.sumImg}, computed in portions
	 * by several threads) is the sum of the pixels, every time. It counted one portion twice, the one whose thread
	 * happened to start first: measured on a PSF as the ones of this test, 1.1% too much in most calls and, with other
	 * threads busy, up to 29% too much in about one call of a hundred. So the deconvolution of the same input gave
	 * one of several results, which the comparison of {@link #deconvolution()} ran into.
	 */
	@Test
	public void sumOfAKernel()
	{
		final ArrayImg< FloatType, ? > kernel = gaussian( new long[] { 9, 9, 9 }, new double[] { 1.2, 1.2, 1.6 } );
		final double sum = sum( kernel );

		assertTrue( sum > 30 );

		for ( int i = 0; i < 200; ++i )
			assertEquals( sum, AdjustInput.sumImg( kernel ), 1e-9 * sum );

		AdjustInput.normToSum1( kernel );
		assertEquals( 1, sum( kernel ), 1e-6 );
	}

	/**
	 * End to end: three iterations of the deconvolution with the old input and with the new one, with the same PSFs,
	 * initialization and parameters.
	 */
	@Test
	public void deconvolution()
	{
		final Setting s = settings[ 0 ];
		final ProcessInputImages< ViewDescription > fusion = newInputs( s );
		final DeconvolutionInputs< ViewDescription > old = oldInputs( s );

		final List< List< RandomAccessibleInterval< FloatType > > > input = imagesAndNormalizedWeights( fusion );
		final List< ArrayImg< FloatType, ? > > psfs = psfs( fusion );
		final int[] blockSize = new int[] { 64, 64, 64 };

		final List< Img< FloatType > > deconvolved = new ArrayList<>();

		for ( final boolean oldInput : new boolean[] { true, false } )
		{
			final DeconViews views = new DeconViews( oldInput ? deconViews( old.images, old.normalizedWeights, psfs, blockSize ) : deconViews( input.get( 0 ), input.get( 1 ), psfs, blockSize ), service );

			final MultiViewDeconvolution< ? > decon = new MultiViewDeconvolutionSeq(
					views, 3, new PsiInitBlurredFusedFactory(), new ComputeBlockSeqThreadCPUFactory( service, 0.0006f, blockSize, new ArrayImgFactory<>( new FloatType() ) ), new ArrayImgFactory<>( new FloatType() ) );

			assertTrue( decon.initWasSuccessful() );
			decon.runIterations();

			deconvolved.add( decon.getPSI() );
		}

		final Img< FloatType > oldPsi = deconvolved.get( 0 );
		final Img< FloatType > psi = deconvolved.get( 1 );

		System.out.println( "deconvolved with the old input: sum " + sum( oldPsi ) + ", min and max " + Arrays.toString( FusionTools.minMax( oldPsi ) ) +
				", at (20, 20, 20) " + oldPsi.getAt( 20, 20, 20 ).get() + ", at (30, 40, 25) " + oldPsi.getAt( 30, 40, 25 ).get() );

		// what the old code computed (commit b01b2aa1f: its ProcessInputImages and its initialization) with the sum of the
		// PSFs as it is now, see sumOfAKernel(). With the sum as it was, the old code gave a sum of 1361038.44 in most
		// runs and 1360542.27 in some: its deconvolution was not reproducible
		assertEquals( 1361062.286290998, sum( oldPsi ), 1e-4 * 1361062.286290998 );
		assertEquals( 1006.02216, FusionTools.minMax( oldPsi )[ 1 ], 0.1 );
		assertEquals( 0.5547033, oldPsi.getAt( 20, 20, 20 ).get(), 1e-4 );
		assertEquals( 4.5524817, oldPsi.getAt( 30, 40, 25 ).get(), 1e-3 );

		// measured: correlation 0.99974, mean absolute difference 4.9e-5 of the range; 114 of 230,206 pixels differ by more
		// than 1% of the range (by up to 9.2% of it), the sums by 7.6e-4. The deconvolution sharpens the beads, also at the
		// rim of the virtual views, where the fused images differ (see assertImage)
		final Difference diff = OldFusion.compare( oldPsi, psi );
		System.out.println( "deconvolved, the new input against the old one: " + diff + "; sum " + sum( psi ) );

		assertTrue( diff.n > 200000 && diff.max > 900, diff.toString() );
		assertTrue( diff.correlation > 0.999, diff.toString() );
		assertTrue( diff.meanRel() < 2e-4, diff.toString() );
		assertTrue( diff.numAbove1Percent < 2e-3 * diff.n, diff.toString() );
		assertEquals( sum( oldPsi ), sum( psi ), 5e-3 * sum( oldPsi ) );
	}
}
