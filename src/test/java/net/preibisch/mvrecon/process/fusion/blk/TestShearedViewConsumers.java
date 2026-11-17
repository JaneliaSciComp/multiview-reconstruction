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
package net.preibisch.mvrecon.process.fusion.blk;

import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.CAL_Z;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.assertNothingBut;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.check;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.constant;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.copy;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.dataset;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.sideBySide;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.tile;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.unit;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.unsheared;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.views;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.world;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedViewRegions.beyondOnAShearedAxis;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedViewRegions.depth;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedViewRegions.forEachPixel;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ij.ImagePlus;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.RealLocalizable;
import net.imglib2.RealPoint;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.blocks.convert.Convert;
import net.imglib2.converter.Converters;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgFactory;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.display.imagej.ImageJFunctions;
import net.imglib2.interpolation.randomaccess.NearestNeighborInterpolatorFactory;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;
import net.imglib2.util.Pair;
import net.imglib2.util.RealSum;
import net.imglib2.util.Util;
import net.imglib2.util.ValuePair;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.ImgLib2Temp.Triple;
import net.preibisch.mvrecon.fiji.plugin.Image_Quality;
import net.preibisch.mvrecon.fiji.plugin.PSF_Assign;
import net.preibisch.mvrecon.fiji.plugin.PSF_Average;
import net.preibisch.mvrecon.fiji.plugin.interestpointdetection.DifferenceOfGaussianGUI;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunction;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxMinFilterThreshold;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxTools;
import net.preibisch.mvrecon.process.deconvolution.DeconView;
import net.preibisch.mvrecon.process.deconvolution.DeconViewPSF.PSFTYPE;
import net.preibisch.mvrecon.process.deconvolution.DeconViews;
import net.preibisch.mvrecon.process.deconvolution.MultiViewDeconvolution;
import net.preibisch.mvrecon.process.deconvolution.MultiViewDeconvolutionSeq;
import net.preibisch.mvrecon.process.deconvolution.init.PsiInitBlurredFusedFactory;
import net.preibisch.mvrecon.process.deconvolution.init.PsiInitBlurredFusedThread;
import net.preibisch.mvrecon.process.deconvolution.iteration.sequential.ComputeBlockSeqThreadCPUFactory;
import net.preibisch.mvrecon.process.deconvolution.util.PSFPreparation;
import net.preibisch.mvrecon.process.deconvolution.util.ProcessInputImages;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.ImagePortion;
import net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.Fused;
import net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.Result;
import net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.TileSpec;
import net.preibisch.mvrecon.process.fusion.intensity.Coefficients;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrection;
import net.preibisch.mvrecon.process.fusion.lazy.LazyFusionTools;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.process.psf.PSFExtraction;
import net.preibisch.mvrecon.process.quality.FRCTools;

/**
 * The users of the per-view interface of the block-based fusion with sheared (stage-scanned) views: the input of the
 * deconvolution ({@link ProcessInputImages}, with its default initialization), the PSF of a sheared view and three
 * iterations of the deconvolution end to end, the automatic bounding box ({@link BoundingBoxMinFilterThreshold}), the
 * fused group of the interactive preview of the detection, and the fusion of quality images
 * ({@link FRCTools#fuseRAIs}). On the synthetic tiles of {@link TestShearedFusion}: a sheared tile is the raw stack
 * of a stage scan, and the same data exists as an ordinary tile (the ground truth in the bounding box of the sheared
 * one). The ground truth is nowhere below 400, so the zeros of the padding of a sheared view are visible wherever
 * they would be used.
 * <p>
 * <b>What is tested.</b> For every user: where the result on the sheared tiles has data, it is the result on the
 * ordinary tiles within a stated tolerance (0.001, the precision of float, for a whole shear at full resolution,
 * where both interpolate the same pixels; the tolerances of {@link TestShearedFusion#fractionalShearAndCoarserLevels}
 * for a fractional shear and coarser levels, which interpolate between other pixels); a view has data exactly where
 * its valid region is, computed here from its definition; tiles of one constant value give that value or 0. And for
 * ordinary views the users compute, bit for bit, what they computed with the interface as it was (re-created here
 * from the methods that take an interval, which did not change).
 */
public class TestShearedViewConsumers
{
	@TempDir
	Path tempDir;

	private ExecutorService service;

	private int numDatasets = 0;

	@BeforeEach
	public void setUp()
	{
		service = DeconViews.createExecutorService();
	}

	@AfterEach
	public void tearDown()
	{
		service.shutdown();
	}

	private SpimData2 data( final List< TileSpec > tiles )
	{
		return dataset( tempDir.resolve( "dataset" + ( numDatasets++ ) ), tiles );
	}

	// ------------------------------------------------------------------------------------------------------------
	// helpers
	// ------------------------------------------------------------------------------------------------------------

	/** the views of a dataset as virtual views of the deconvolution: all in one, or each on its own */
	static List< Group< ViewDescription > > groups( final SpimData2 data, final boolean together )
	{
		final List< Group< ViewDescription > > groups = new ArrayList<>();

		if ( together )
			groups.add( new Group<>() );

		for ( final ViewId view : views( data ) )
		{
			if ( !together )
				groups.add( new Group<>() );

			groups.get( groups.size() - 1 ).getViews().add( data.getSequenceDescription().getViewDescription( view ) );
		}

		return groups;
	}

	/** the input of the deconvolution as the plugin sets it up, with the default blendings */
	private ProcessInputImages< ViewDescription > inputs( final SpimData2 data, final List< Group< ViewDescription > > groups, final Interval world, final double downsampling )
	{
		final ProcessInputImages< ViewDescription > fusion = new ProcessInputImages<>(
				data, groups, service, world, downsampling,
				true, FusionTools.defaultBlendingRange, FusionTools.defaultBlendingBorder,
				true, MultiViewDeconvolution.defaultBlendingRange, MultiViewDeconvolution.defaultBlendingBorder / ( Double.isNaN( downsampling ) ? 1.0f : ( float ) downsampling ),
				null );

		fusion.fuseGroups();
		fusion.normalizeWeights( 1.0, MultiViewDeconvolution.additionalSmoothBlending, MultiViewDeconvolution.maxDiffRange, MultiViewDeconvolution.scalingRange );

		return fusion;
	}

	static float[] floats( final RandomAccessibleInterval< FloatType > img )
	{
		final float[] data = new float[ Util.safeInt( Intervals.numElements( img ) ) ];
		int i = 0;

		for ( final FloatType t : Views.flatIterable( img ) )
			data[ i++ ] = t.get();

		return data;
	}

	static List< TileSpec > tilesOf( final Group< ViewDescription > group, final List< TileSpec > tiles )
	{
		final List< TileSpec > groupTiles = new ArrayList<>();

		for ( int s = 0; s < tiles.size(); ++s )
			for ( final ViewDescription view : group.getViews() )
				if ( view.getViewSetupId() == s )
					groupTiles.add( tiles.get( s ) );

		return groupTiles;
	}

	/** what a comparison of two images found, over the pixels that were compared */
	static class Difference
	{
		long n;
		double max, sum, sumA, sumB, sumAA, sumBB, sumAB, maxValue;

		void add( final double a, final double b )
		{
			++n;
			max = Math.max( max, Math.abs( a - b ) );
			sum += Math.abs( a - b );
			sumA += a;
			sumB += b;
			sumAA += a * a;
			sumBB += b * b;
			sumAB += a * b;
			maxValue = Math.max( maxValue, Math.max( a, b ) );
		}

		double mean() { return sum / n; }

		double correlation()
		{
			final double cov = sumAB / n - ( sumA / n ) * ( sumB / n );
			final double varA = sumAA / n - ( sumA / n ) * ( sumA / n );
			final double varB = sumBB / n - ( sumB / n ) * ( sumB / n );

			return cov / Math.sqrt( varA * varB );
		}

		@Override
		public String toString()
		{
			return n + " pixels, max difference " + max + ", mean " + mean() + ", correlation " + correlation() + " (largest value " + maxValue + ")";
		}
	}

	// ------------------------------------------------------------------------------------------------------------
	// ordinary views: as before
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * What {@code ProcessInputImages.fuseGroups} did before it asked the regions of the views: the same statements
	 * with the methods of {@link BlkViews} that take the interval of the image.
	 */
	@SuppressWarnings( { "rawtypes", "unchecked" } )
	static void fuseGroupsBefore(
			final SpimData2 spimData,
			final HashMap< Group< ViewDescription >, BlockSupplier< FloatType > > tImgs,
			final HashMap< Group< ViewDescription >, BlockSupplier< FloatType > > tWeights,
			final Collection< Group< ViewDescription > > groups,
			final Interval boundingBox,
			final double downsampling,
			final float[] blendingRangeFusion,
			final float[] blendingBorderFusion,
			final float[] blendingRangeDecon,
			final float[] blendingBorderDecon,
			final Map< ? extends ViewId, Coefficients > intensityAdjustments )
	{
		final Interval bb = Double.isNaN( downsampling ) ? boundingBox : TransformVirtual.scaleBoundingBox( boundingBox, 1.0 / downsampling );

		for ( final Group< ViewDescription > group : groups )
		{
			final ArrayList< BlockSupplier< FloatType > > images = new ArrayList<>();
			final ArrayList< BlockSupplier< FloatType > > weightsFusion = new ArrayList<>();
			final ArrayList< BlockSupplier< FloatType > > weightsDecon = new ArrayList<>();
			final ArrayList< Interval > boundsFusion = new ArrayList<>();
			final ArrayList< Interval > boundsDecon = new ArrayList<>();

			for ( final ViewDescription viewId : group.getViews() )
			{
				final ViewRegistration vr = spimData.getViewRegistrations().getViewRegistration( viewId );
				vr.updateModel();
				final AffineTransform3D model = vr.getModel().copy();

				if ( !Double.isNaN( downsampling ) )
					TransformVirtual.scaleTransform( model, 1.0 / downsampling );

				final double[] ds = new double[ 3 ];
				RandomAccessibleInterval inputImg = DownsampleTools.openDownsampled( spimData.getSequenceDescription().getImgLoader(), viewId, model, ds );

				if ( intensityAdjustments != null && intensityAdjustments.containsKey( viewId ) )
					inputImg = IntensityCorrection.correct( inputImg, intensityAdjustments.get( viewId ) );

				final AffineTransform3D transform = new AffineTransform3D();
				transform.setTranslation( -bb.min( 0 ), -bb.min( 1 ), -bb.min( 2 ) );
				transform.concatenate( model );

				images.add( BlkViews.image( inputImg, transform, 1, MultiViewDeconvolution.minValueImg, MultiViewDeconvolution.outsideValueImg ) );

				if ( blendingRangeFusion != null && blendingBorderFusion != null )
				{
					final float[] rangeFusion = blendingRangeFusion.clone();
					final float[] borderFusion = blendingBorderFusion.clone();

					FusionTools.adjustBlending( viewId, rangeFusion, borderFusion, model );

					weightsFusion.add( BlkViews.blending( inputImg, borderFusion, rangeFusion, transform ) );
					boundsFusion.add( BlkViews.bounds( inputImg, borderFusion, transform ) );
				}
				else
				{
					weightsFusion.add( BlkViews.mask( inputImg, null, transform ).andThen( Convert.convert( new FloatType() ) ) );
					boundsFusion.add( BlkViews.bounds( inputImg, null, transform ) );
				}

				if ( blendingRangeDecon != null && blendingBorderDecon != null )
				{
					final float[] rangeDecon = blendingRangeDecon.clone();
					final float[] borderDecon = blendingBorderDecon.clone();

					FusionTools.adjustBlending( viewId, rangeDecon, borderDecon, model );

					weightsDecon.add( BlkViews.blending( inputImg, borderDecon, rangeDecon, transform ) );
					boundsDecon.add( BlkViews.bounds( inputImg, borderDecon, transform ) );
				}
			}

			tImgs.put( group, BlkViews.weightedAverage( images, weightsFusion, boundsFusion ) );

			if ( !weightsDecon.isEmpty() )
				tWeights.put( group, BlkViews.sum( weightsDecon, boundsDecon ) );
		}
	}

	/** what {@code FRCTools.fuseRAIs} did before it asked the regions of the views */
	static float[] fuseRAIsBefore(
			final Collection< Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > > data,
			final double downsampling,
			final Interval boundingBox,
			final int interpolation )
	{
		final Interval bb = Double.isNaN( downsampling ) ? boundingBox : TransformVirtual.scaleBoundingBox( boundingBox, 1.0 / downsampling );

		final ArrayList< BlockSupplier< FloatType > > images = new ArrayList<>();
		final ArrayList< BlockSupplier< FloatType > > weights = new ArrayList<>();
		final ArrayList< Interval > bounds = new ArrayList<>();

		for ( final Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > d : data )
		{
			AffineTransform3D model = d.getB();

			if ( !Double.isNaN( downsampling ) )
			{
				model = model.copy();
				TransformVirtual.scaleTransform( model, 1.0 / downsampling );
			}

			images.add( BlkViews.image( d.getA(), model, interpolation, Float.NEGATIVE_INFINITY, 0 ) );

			final float[] blending = Util.getArrayFromValue( FusionTools.defaultBlendingRange, 3 );
			final float[] border = Util.getArrayFromValue( FusionTools.defaultBlendingBorder, 3 );

			FusionTools.adjustBlending( FRCTools.getDimensions( d.getA() ), "", blending, border, model );

			weights.add( BlkViews.blending( d.getA(), border, blending, model ) );
			bounds.add( BlkViews.bounds( d.getA(), border, model ) );
		}

		return floats( Views.zeroMin( BlkViews.cached( BlkViews.weightedAverage( images, weights, bounds ), bb, 32, 32, 32 ) ) );
	}

	/**
	 * The image of a view at full resolution as an image that is computed when it is read (as the quality images
	 * are: the raster of a function), with the registration of the view.
	 */
	static Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > computedImage( final SpimData2 data, final ViewId view )
	{
		final RandomAccessibleInterval< UnsignedShortType > image = Cast.unchecked( data.getSequenceDescription().getImgLoader().getSetupImgLoader( view.getViewSetupId() ).getImage( view.getTimePointId() ) );
		final RandomAccessibleInterval< FloatType > converted = Converters.convert( image, ( i, o ) -> o.set( i.getRealFloat() ), new FloatType() );
		final RandomAccessibleInterval< FloatType > computed = Views.interval( Views.raster( Views.interpolate( Views.extendBorder( converted ), new NearestNeighborInterpolatorFactory<>() ) ), image );

		final ViewRegistration vr = data.getViewRegistrations().getViewRegistration( view );
		vr.updateModel();

		return new ValuePair<>( computed, vr.getModel().copy() );
	}

	static List< Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > > computedImages( final SpimData2 data )
	{
		final List< Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > > images = new ArrayList<>();

		for ( final ViewId view : views( data ) )
			images.add( computedImage( data, view ) );

		return images;
	}

	/**
	 * Ordinary views: the input of the deconvolution (images and weights of the virtual views, with and without
	 * blending, downsampling and intensity adjustments) and the fused quality images are, bit for bit, what they
	 * were; the bounding box and the test for views of the grouped preview give what they gave.
	 */
	@Test
	public void ordinaryViewsAsBefore()
	{
		final List< TileSpec > tiles = unsheared( sideBySide( 3.4, 0 ) );
		final SpimData2 data = data( tiles );
		final Interval world = world( tiles );
		final List< ViewId > views = views( data );

		final Map< ViewId, Coefficients > coefficients = new HashMap<>();
		coefficients.put( views.get( 0 ), new Coefficients( new double[][] { { 0.8, 1.1, 0.9, 1.2, 1.0, 1.3, 0.7, 1.05 }, { 5, -3, 0, 10, 2, -4, 6, 1 } }, 2, 2, 2 ) );

		long compared = 0;

		for ( final boolean together : new boolean[] { false, true } )
			for ( final double downsampling : new double[] { Double.NaN, 2 } )
				for ( final boolean blending : new boolean[] { true, false } )
					for ( final boolean adjust : new boolean[] { false, true } )
					{
						final List< Group< ViewDescription > > groups = groups( data, together );

						final float[] rangeFusion = blending ? new float[] { 40, 40, 40 } : null;
						final float[] borderFusion = blending ? new float[] { 0, 0, 0 } : null;
						final float[] rangeDecon = blending ? new float[] { 12, 12, 12 } : null;
						final float[] borderDecon = blending ? new float[] { -8, -8, -8 } : null;

						final HashMap< Group< ViewDescription >, BlockSupplier< FloatType > > images = new HashMap<>(), weights = new HashMap<>();
						final HashMap< Group< ViewDescription >, BlockSupplier< FloatType > > imagesBefore = new HashMap<>(), weightsBefore = new HashMap<>();

						final Interval bb = ProcessInputImages.fuseGroups(
								data, images, weights, new HashMap<>(), groups, world, downsampling, rangeFusion, borderFusion, rangeDecon, borderDecon, adjust ? coefficients : null );

						fuseGroupsBefore( data, imagesBefore, weightsBefore, groups, world, downsampling, rangeFusion, borderFusion, rangeDecon, borderDecon, adjust ? coefficients : null );

						for ( final Group< ViewDescription > group : groups )
						{
							final float[] image = copy( images.get( group ), bb );

							assertArrayEquals( copy( imagesBefore.get( group ), bb ), image );
							assertTrue( image.length - TestShearedFusion.count( image, 0 ) > 10000 );

							if ( blending )
								assertArrayEquals( copy( weightsBefore.get( group ), bb ), copy( weights.get( group ), bb ) );

							compared += image.length;
						}
					}

		assertTrue( compared > 4000000, "pixels compared: " + compared );

		// the fused quality images
		final List< Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > > computed = computedImages( data );

		for ( final double downsampling : new double[] { Double.NaN, 2 } )
		{
			final float[] before = fuseRAIsBefore( computed, downsampling, world, 1 );

			assertArrayEquals( before, floats( FRCTools.fuseRAIs( computed, downsampling, world, 1 ) ) );
			assertArrayEquals( before, floats( FRCTools.fuseRAIs( data, views, computed, downsampling, world, 1 ) ) );
			assertTrue( before.length - TestShearedFusion.count( before, 0 ) > 10000 );
		}

		assertNull( FRCTools.refusal( data, views ) );

		// the grouped preview: the bounding box from the extents of the views, the views that touch a box
		final HashMap< ViewId, Dimensions > dimensions = new HashMap<>();
		final HashMap< ViewId, AffineTransform3D > registrations = new HashMap<>();
		final List< ViewDescription > descriptions = new ArrayList<>();

		for ( final ViewId view : views )
		{
			final ViewDescription vd = data.getSequenceDescription().getViewDescription( view );
			final AffineTransform3D t = computedImage( data, view ).getB();
			t.rotate( 2, 0.3 );
			t.rotate( 0, -0.2 );

			descriptions.add( vd );
			dimensions.put( view, vd.getViewSetup().getSize() );
			registrations.put( view, t );
		}

		final BoundingBox box = Preview.box( descriptions, dimensions, registrations );
		final BoundingBox boxBefore = BoundingBoxTools.maximalBoundingBox( views, dimensions, registrations, "test" );

		assertArrayEquals( boxBefore.getMin(), box.getMin() );
		assertArrayEquals( boxBefore.getMax(), box.getMax() );

		for ( long x = box.min( 0 ) - 40; x <= box.max( 0 ) + 40; x += 20 )
			for ( long z = box.min( 2 ) - 40; z <= box.max( 2 ) + 40; z += 20 )
			{
				final Interval block = new FinalInterval( new long[] { x, 0, z }, new long[] { x + 15, 15, z + 15 } );

				assertEquals(
						LazyFusionTools.overlappingViewIds( block, views, registrations, dimensions, LazyFusionTools.defaultAffineExpansion ),
						LazyFusionTools.viewIdsWithData( block, views, registrations, data.getSequenceDescription().getViewDescriptions(), LazyFusionTools.defaultAffineExpansion ) );
			}
	}

	// ------------------------------------------------------------------------------------------------------------
	// the input of the deconvolution
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * The input of the deconvolution for sheared views, as one virtual view and as two: the images are those of the
	 * same data as ordinary views (within the tolerance) wherever they have data, they have data (a value of at least
	 * 1) exactly in the valid regions, and exactly 0 in the padding and next to the slanted faces; images of tiles of
	 * one constant value are that value or 0. The weights are 0 beyond the valid regions on a sheared axis, also
	 * with the negative border of the deconvolution, and above 0 inside. The default initialization has data where a
	 * virtual view has, with the values of the ordinary views.
	 */
	@Test
	public void deconvolutionInputs()
	{
		// shear (x, y), downsampling of the bounding box (NaN: none), tolerance of the images
		final double[][] cases = new double[][] { { 3, 0, Double.NaN, 0.001 }, { 3.4, 0, Double.NaN, 45 }, { -3, 2, 2, 80 } };

		for ( final double[] c : cases )
			for ( final boolean together : new boolean[] { false, true } )
			{
				final List< TileSpec > tiles = sideBySide( c[ 0 ], c[ 1 ] );
				final double downsampling = c[ 2 ];
				final int f = Double.isNaN( downsampling ) ? 1 : ( int ) downsampling;
				final double tolerance = c[ 3 ];
				final Interval world = world( tiles );
				final String what = "shear (" + c[ 0 ] + ", " + c[ 1 ] + "), downsampling " + downsampling + ", " + ( together ? "one virtual view" : "two virtual views" );

				final SpimData2 sheared = data( tiles );
				final SpimData2 ordinary = data( unsheared( tiles ) );
				final SpimData2 constant = data( constant( tiles, 1000 ) );

				final ProcessInputImages< ViewDescription > inputs = inputs( sheared, groups( sheared, together ), world, downsampling );
				final ProcessInputImages< ViewDescription > reference = inputs( ordinary, groups( ordinary, together ), world, downsampling );
				final ProcessInputImages< ViewDescription > constantInputs = inputs( constant, groups( constant, together ), world, downsampling );

				final Interval bb = inputs.getDownsampledBoundingBox();

				assertArrayEquals( bb.minAsLongArray(), reference.getDownsampledBoundingBox().minAsLongArray(), what );
				assertArrayEquals( bb.maxAsLongArray(), reference.getDownsampledBoundingBox().maxAsLongArray(), what );
				assertEquals( together ? 1 : 2, inputs.getGroups().size(), what );

				final List< RandomAccessibleInterval< FloatType > > images = new ArrayList<>(), normalizedWeights = new ArrayList<>();
				final List< RandomAccessibleInterval< FloatType > > referenceImages = new ArrayList<>(), referenceWeights = new ArrayList<>();

				for ( int g = 0; g < inputs.getGroups().size(); ++g )
				{
					final Group< ViewDescription > group = inputs.getGroups().get( g );
					final Group< ViewDescription > referenceGroup = reference.getGroups().get( g );
					final List< TileSpec > groupTiles = tilesOf( group, tiles );
					final String whatGroup = what + ", virtual view " + g;

					assertEquals( together ? 2 : 1, groupTiles.size(), whatGroup );

					images.add( inputs.getImages().get( group ) );
					normalizedWeights.add( inputs.getNormalizedWeights().get( group ) );
					referenceImages.add( reference.getImages().get( referenceGroup ) );
					referenceWeights.add( reference.getNormalizedWeights().get( referenceGroup ) );

					// the image: data exactly in the valid regions, and there the image of the ordinary views
					final float[] image = floats( inputs.getImages().get( group ) );

					final Result result = check( whatGroup + ", image",
							new Fused( image, bb, f ), groupTiles,
							new Fused( floats( reference.getImages().get( referenceGroup ) ), bb, f ), tolerance );

					assertTrue( result.withData > 60000 / ( f * f * f ), whatGroup + ": " + result );
					assertTrue( result.atSlantedFaces > 500 / ( f * f * f ), whatGroup + ": " + result );

					for ( final float v : image )
						if ( v != 0 && v < 1 )
							fail( whatGroup + ": the image has the value " + v + ", which is neither 0 (no data) nor at least 1 (data)" );

					// no padding, exactly
					final Fused constantImage = new Fused( floats( constantInputs.getImages().get( constantInputs.getGroups().get( g ) ) ), bb, f );

					assertNothingBut( whatGroup + ", tiles of the value 1000", constantImage, 1000 );
					check( whatGroup + ", tiles of the value 1000", constantImage, groupTiles, null, 0 );

					// the weights
					final float[] weight = floats( inputs.getUnnormalizedWeights().get( group ) );
					final float[] normalizedWeight = floats( inputs.getNormalizedWeights().get( group ) );
					final long[] n = new long[ 3 ];

					forEachPixel( bb, f, ( x, y, z, i, p ) -> {
						boolean reached = false, inside = false;

						for ( final TileSpec tile : groupTiles )
						{
							reached |= !beyondOnAShearedAxis( tile, f, p );
							inside |= tile.where( f, p[ 0 ], p[ 1 ], p[ 2 ] ) > 0 && depth( tile, f, p ) >= 0.05;
						}

						final String at = whatGroup + ", pixel (" + x + ", " + y + ", " + z + ") at " + Arrays.toString( p ) + ": ";

						if ( !reached )
						{
							++n[ 0 ];

							if ( weight[ i ] != 0 || normalizedWeight[ i ] != 0 )
								fail( at + "beyond the valid region of every view on a sheared axis, but the weights are " + weight[ i ] + " and " + normalizedWeight[ i ] );
						}

						if ( inside )
						{
							++n[ 1 ];

							if ( !( weight[ i ] > 0 && normalizedWeight[ i ] > 0 ) )
								fail( at + "inside the valid region of a view, but the weights are " + weight[ i ] + " and " + normalizedWeight[ i ] );
						}

						if ( weight[ i ] > 0 && image[ i ] == 0 )
							++n[ 2 ];

						if ( !( weight[ i ] >= 0 && weight[ i ] <= groupTiles.size() + 1e-4 && normalizedWeight[ i ] >= 0 && normalizedWeight[ i ] <= 1 + 1e-4 ) )
							fail( at + "weights " + weight[ i ] + " and " + normalizedWeight[ i ] );
					} );

					System.out.println( whatGroup + ": image " + result + "; " + n[ 0 ] + " pixels beyond the valid regions on a sheared axis (no weight), " + n[ 1 ]
							+ " inside (weight), " + n[ 2 ] + " with a weight and without data (beyond the views on the other axes)" );

					assertTrue( n[ 0 ] > 100000 / ( f * f * f ) && n[ 1 ] > 60000 / ( f * f * f ) && n[ 2 ] > 1000 / ( f * f * f ), whatGroup + ": " + Arrays.toString( n ) );
				}

				// the default initialization (before it is blurred): where a virtual view has data, the value of the ordinary views
				final Img< FloatType > psi = ArrayImgs.floats( bb.dimensionsAsLongArray() );
				final Img< FloatType > referencePsi = ArrayImgs.floats( bb.dimensionsAsLongArray() );

				final Triple< RealSum, Long, float[] > init = new PsiInitBlurredFusedThread( new ImagePortion( 0, psi.size() ), psi, images, normalizedWeights ).call();
				new PsiInitBlurredFusedThread( new ImagePortion( 0, psi.size() ), referencePsi, referenceImages, referenceWeights ).call();

				final List< float[] > imageData = new ArrayList<>();
				images.forEach( image -> imageData.add( floats( image ) ) );

				final float[] psiData = floats( psi );
				final float[] referencePsiData = floats( referencePsi );
				long withData = 0, initialized = 0;
				double maxDifference = 0;

				for ( int i = 0; i < psiData.length; ++i )
				{
					boolean hasData = false;

					for ( final float[] image : imageData )
						hasData |= image[ i ] > 0;

					if ( hasData )
						++withData;
					else
						assertEquals( 0f, psiData[ i ], what );

					if ( psiData[ i ] != 0 )
					{
						++initialized;
						assertTrue( referencePsiData[ i ] != 0, what );
						maxDifference = Math.max( maxDifference, Math.abs( psiData[ i ] - referencePsiData[ i ] ) );
					}
				}

				System.out.println( what + ": the initialization has " + initialized + " pixels (" + withData + " have data), max difference to the ordinary views " + maxDifference );

				assertEquals( withData, init.getB().longValue(), what );
				// (a pixel on a face of a valid region has data and, on a sheared axis, no weight)
				assertTrue( initialized > 0.9 * withData && initialized > 60000 / ( f * f * f ), what + ": " + initialized + " of " + withData );
				assertTrue( maxDifference <= tolerance, what + ": " + maxDifference );
			}
	}

	/**
	 * Intensity adjustments in the input of the deconvolution: the coefficient field of a sheared view lies over its
	 * raw stack, not over its padded image. With a gain that changes along x, the value of a tile of one constant
	 * value depends on the position in the raw stack alone (in the padded image that position moves by the shear
	 * from plane to plane); and where the view has no data the image stays 0.
	 */
	@Test
	public void intensityAdjustmentsOfShearedViews()
	{
		final TileSpec tile = tile( 0, 0, 0, 3.4, 0 ).constant( 1000 );
		final SpimData2 data = data( Collections.singletonList( tile ) );
		final Interval world = world( Collections.singletonList( tile ) );

		// two regions along x: gain 1 in the left half of the raw stack, 3 in the right half, offset 50
		final Map< ViewId, Coefficients > coefficients = new HashMap<>();
		coefficients.put( new ViewId( 0, 0 ), new Coefficients( new double[][] { { 1, 3 }, { 50, 50 } }, 2, 1, 1 ) );

		final ProcessInputImages< ViewDescription > inputs = new ProcessInputImages<>( data, groups( data, true ), service, world, Double.NaN, coefficients );
		inputs.fuseGroups();

		final float[] image = floats( inputs.getImages().get( inputs.getGroups().get( 0 ) ) );

		// the smallest and the largest value per position in the raw stack (in quarter pixels)
		final Map< Long, float[] > values = new HashMap<>();
		final float[] range = new float[] { Float.MAX_VALUE, -Float.MAX_VALUE };

		forEachPixel( world, 1, ( x, y, z, i, p ) -> {
			final int where = tile.where( 1, p[ 0 ], p[ 1 ], p[ 2 ] );

			if ( where < 0 )
				assertEquals( 0f, image[ i ] );

			if ( where <= 0 )
				return;

			final float[] minmax = values.computeIfAbsent( Math.round( tile.rawLevelPosition( 1, p[ 0 ], p[ 1 ], p[ 2 ] )[ 0 ] * 4 ), k -> new float[] { Float.MAX_VALUE, -Float.MAX_VALUE } );

			minmax[ 0 ] = Math.min( minmax[ 0 ], image[ i ] );
			minmax[ 1 ] = Math.max( minmax[ 1 ], image[ i ] );
			range[ 0 ] = Math.min( range[ 0 ], image[ i ] );
			range[ 1 ] = Math.max( range[ 1 ], image[ i ] );
		} );

		float maxSpread = 0;

		for ( final float[] minmax : values.values() )
			maxSpread = Math.max( maxSpread, minmax[ 1 ] - minmax[ 0 ] );

		System.out.println( "intensity adjustment of a sheared view: values " + range[ 0 ] + " to " + range[ 1 ] + ", largest spread at one position of the raw stack " + maxSpread );

		// gain 1 to 3 on the value 1000, plus 50. Between the centers of the two regions the value changes by 62.5 per pixel
		// of the raw stack: by 16 within a quarter pixel, and by up to 47 more where a fused pixel between two planes mixes
		// two raw pixels that are the integer shear (3 px) apart and the gain is not linear between them (measured: 46.5).
		// With the field over the padded image the value at one position of the raw stack would change by 1775 over the planes
		assertEquals( 1050, range[ 0 ], 1 );
		assertEquals( 3050, range[ 1 ], 1 );
		assertTrue( values.size() > 200 && maxSpread < 70, values.size() + " positions, spread " + maxSpread );
	}

	// ------------------------------------------------------------------------------------------------------------
	// the PSF of a sheared view, and the deconvolution end to end
	// ------------------------------------------------------------------------------------------------------------

	/** @return the centers of the beads of the ground truth inside the box of an unsheared tile: x, y in pixels, z in planes */
	static List< double[] > beads( final TileSpec box )
	{
		final List< double[] > beads = new ArrayList<>();

		for ( long iz = Math.floorDiv( box.offset[ 2 ], 6 ) - 1; iz <= Math.floorDiv( box.offset[ 2 ] + box.size[ 2 ], 6 ) + 1; ++iz )
			for ( long iy = Math.floorDiv( box.offset[ 1 ], 12 ) - 1; iy <= Math.floorDiv( box.offset[ 1 ] + box.size[ 1 ], 12 ) + 1; ++iy )
				for ( long ix = Math.floorDiv( box.offset[ 0 ], 12 ) - 1; ix <= Math.floorDiv( box.offset[ 0 ] + box.size[ 0 ], 12 ) + 1; ++ix )
				{
					final double[] bead = new double[] {
							( ix + 0.2 + 0.6 * unit( ix, iy, iz, 0 ) ) * 12,
							( iy + 0.2 + 0.6 * unit( ix, iy, iz, 1 ) ) * 12,
							( iz + 0.2 + 0.6 * unit( ix, iy, iz, 2 ) ) * 6 };

					boolean inside = true;

					for ( int d = 0; d < 3; ++d )
						inside &= bead[ d ] >= box.offset[ d ] && bead[ d ] <= box.offset[ d ] + box.size[ d ] - 1;

					if ( inside )
						beads.add( bead );
				}

		return beads;
	}

	/** @return the position of a ground truth position in the pixel coordinates of (the image of) a view */
	static double[] local( final SpimData2 data, final ViewId view, final double[] truth )
	{
		final ViewRegistration vr = data.getViewRegistrations().getViewRegistration( view );
		vr.updateModel();

		final double[] local = new double[ 3 ];
		vr.getModel().applyInverse( local, new double[] { truth[ 0 ], truth[ 1 ], truth[ 2 ] * CAL_Z } );

		return local;
	}

	static AffineTransform3D model( final SpimData2 data, final ViewId view )
	{
		final ViewRegistration vr = data.getViewRegistrations().getViewRegistration( view );
		vr.updateModel();

		return vr.getModel().copy();
	}

	/** the PSF at locations of an image, extracted as the plugin does it: from the image as it is loaded */
	@SuppressWarnings( { "rawtypes", "unchecked" } )
	static PSFExtraction< FloatType > extract( final RandomAccessibleInterval< UnsignedShortType > image, final Collection< RealLocalizable > locations, final long[] size )
	{
		return new PSFExtraction< FloatType >( ( RandomAccessibleInterval ) image, locations, new FloatType(), size );
	}

	/**
	 * Compares two transformed PSFs over the box around their centers that both have, without its two outermost
	 * pixels in x and y: a transformed PSF is 0 beyond the extracted one, and the leftover of a shear moves that
	 * edge by up to a pixel in the outer planes.
	 */
	static Difference comparePSFs( final RandomAccessibleInterval< FloatType > a, final RandomAccessibleInterval< FloatType > b )
	{
		final long[] size = new long[ 3 ], offsetA = new long[ 3 ], offsetB = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			size[ d ] = Math.min( a.dimension( d ), b.dimension( d ) ) - ( d < 2 ? 4 : 0 );
			offsetA[ d ] = ( a.dimension( d ) - size[ d ] ) / 2;
			offsetB[ d ] = ( b.dimension( d ) - size[ d ] ) / 2;
		}

		final Difference diff = new Difference();
		final RandomAccess< FloatType > ra = a.randomAccess(), rb = b.randomAccess();

		for ( long z = 0; z < size[ 2 ]; ++z )
			for ( long y = 0; y < size[ 1 ]; ++y )
				for ( long x = 0; x < size[ 0 ]; ++x )
					diff.add(
							ra.setPositionAndGet( x + offsetA[ 0 ], y + offsetA[ 1 ], z + offsetA[ 2 ] ).get(),
							rb.setPositionAndGet( x + offsetB[ 0 ], y + offsetB[ 1 ], z + offsetB[ 2 ] ).get() );

		return diff;
	}

	/** three iterations of the deconvolution of one virtual view: its image, its (normalized) weight and its transformed PSF */
	private float[] deconvolve( final float[] image, final float[] weight, final ArrayImg< FloatType, ? > psf, final long[] dim )
	{
		final int[] blockSize = new int[] { 64, 64, 64 };

		final DeconView view = new DeconView( service, ArrayImgs.floats( image.clone(), dim ), ArrayImgs.floats( weight.clone(), dim ), psf.copy(), PSFTYPE.INDEPENDENT, blockSize, 1, true );

		assertTrue( view.getNumBlocks() > 0 );

		final MultiViewDeconvolution< ? > decon = new MultiViewDeconvolutionSeq(
				new DeconViews( Collections.singletonList( view ), service ), 3, new PsiInitBlurredFusedFactory(),
				new ComputeBlockSeqThreadCPUFactory( service, 0.0006f, blockSize, new ArrayImgFactory<>( new FloatType() ) ), new ArrayImgFactory<>( new FloatType() ) );

		assertTrue( decon.initWasSuccessful() );
		decon.runIterations();

		return floats( decon.getPSI() );
	}

	/**
	 * The PSF of a sheared view, and the deconvolution with it, end to end.
	 * <p>
	 * The PSF is extracted at the interest points of the view from its image, the canvas, and is in the pixel
	 * coordinates of that image, in which a point appears sheared by the leftover of the shear. Locations whose
	 * neighbourhood reaches into the padding are left out (checked against the pixels: the ground truth is nowhere
	 * 0). Transformed with the model of the view, which carries the leftover, it is the transformed PSF of the same
	 * data as an ordinary view, extracted at the same beads; transformed without the leftover it is not.
	 * <p>
	 * Three iterations of the deconvolution of the sheared view with its PSF give what they give for the ordinary
	 * data with the PSF of the ordinary view, when that has data in the same region (the valid region of the sheared
	 * view) and the same weights. The whole ordinary view has more data around that region and other weights, so its
	 * deconvolution only agrees away from the faces.
	 */
	@Test
	public void psfAndDeconvolution() throws Exception
	{
		final ViewId view = new ViewId( 0, 0 );
		final long[] size = new long[] { 13, 13, 5 };

		// shear, tolerance of the transformed PSF (its maximum is 1), the smallest difference without the leftover,
		// the smallest correlation and the largest mean difference (relative to the largest value) of the deconvolved images.
		// Measured: PSF 6.8e-5 / 0.019 / 0.023 (without the leftover 0.060 / 0.075, with the locations in the padding 0.061 to 0.079);
		// deconvolved: correlation 0.999999998 / 0.99975 / 0.99952, mean difference 0.013 / 4.4 / 5.5 of values up to 2660
		final double[][] cases = new double[][] { { 3, 1e-3, 0, 0.9999, 0.0001 }, { 3.4, 0.03, 0.045, 0.999, 0.005 }, { 2.5, 0.03, 0.05, 0.999, 0.005 } };

		for ( final double[] c : cases )
		{
			final TileSpec tile = new TileSpec( new long[] { 0, 0, 0 }, new long[] { 80, 48, 20 }, new double[] { c[ 0 ], 0 }, Double.NaN );
			final String what = "shear " + c[ 0 ];

			final SpimData2 sheared = data( Collections.singletonList( tile ) );
			final SpimData2 ordinary = data( Collections.singletonList( tile.unsheared() ) );
			final Interval world = world( Collections.singletonList( tile ) );

			final RandomAccessibleInterval< UnsignedShortType > canvas = Cast.unchecked( sheared.getSequenceDescription().getImgLoader().getSetupImgLoader( 0 ).getImage( 0 ) );
			final RandomAccessibleInterval< UnsignedShortType > image = Cast.unchecked( ordinary.getSequenceDescription().getImgLoader().getSetupImgLoader( 0 ).getImage( 0 ) );

			// the beads of the ground truth as locations in the image of the sheared view
			final List< RealLocalizable > points = new ArrayList<>();
			final IdentityHashMap< RealLocalizable, double[] > beadOf = new IdentityHashMap<>();

			for ( final double[] bead : beads( tile.unsheared() ) )
			{
				final double[] l = local( sheared, view, bead );

				if ( l[ 0 ] >= 0 && l[ 0 ] <= canvas.max( 0 ) && l[ 1 ] >= 0 && l[ 1 ] <= canvas.max( 1 ) && l[ 2 ] >= 0 && l[ 2 ] <= canvas.max( 2 ) )
				{
					final RealPoint point = new RealPoint( l );
					points.add( point );
					beadOf.put( point, bead );
				}
			}

			// the locations that are used: those whose neighbourhood holds data only
			final List< RealLocalizable > usable = PSFExtraction.usablePoints( sheared, view, points, size );
			final IdentityHashMap< RealLocalizable, Boolean > isUsable = new IdentityHashMap<>();
			usable.forEach( p -> isUsable.put( p, true ) );

			final RandomAccess< UnsignedShortType > pixels = canvas.randomAccess();
			long inPadding = 0, beyondTheImage = 0;

			for ( final RealLocalizable point : points )
			{
				final long[] min = new long[ 3 ], max = new long[ 3 ];
				boolean insideImage = true;

				for ( int d = 0; d < 3; ++d )
				{
					min[ d ] = ( long ) Math.floor( point.getDoublePosition( d ) - size[ d ] / 2 );
					max[ d ] = ( long ) Math.ceil( point.getDoublePosition( d ) + size[ d ] - 1 - size[ d ] / 2 );
					insideImage &= min[ d ] >= 0 && max[ d ] <= canvas.max( d );
				}

				// the padding is 0, the ground truth is not
				boolean allData = insideImage;

				for ( long z = min[ 2 ]; z <= max[ 2 ] && allData; ++z )
					for ( long y = min[ 1 ]; y <= max[ 1 ] && allData; ++y )
						for ( long x = min[ 0 ]; x <= max[ 0 ] && allData; ++x )
							allData = pixels.setPositionAndGet( x, y, z ).get() != 0;

				assertEquals( allData, isUsable.containsKey( point ), what + ", location " + point );

				if ( !insideImage )
					++beyondTheImage;
				else if ( !allData )
					++inPadding;
			}

			System.out.println( what + ": " + points.size() + " beads in the image of the sheared view, " + usable.size() + " used for the PSF, " + inPadding
					+ " reach into the padding, " + beyondTheImage + " beyond the image" );

			assertTrue( usable.size() >= 10 && inPadding >= 10, what + ": " + usable.size() + ", " + inPadding );

			// an ordinary view uses all locations
			assertEquals( points.size(), PSFExtraction.usablePoints( ordinary, view, points, size ).size() );

			// the PSF of the sheared view, as the plugin extracts it: from its interest points
			final ArrayList< InterestPoint > interestPoints = new ArrayList<>();

			for ( int i = 0; i < points.size(); ++i )
				interestPoints.add( new InterestPoint( i, points.get( i ).positionAsDoubleArray() ) );

			final InterestPoints list = InterestPoints.newInstance( sheared.getBasePathURI(), view, "beads" );
			list.setInterestPoints( interestPoints );
			list.setCorrespondingInterestPoints( new ArrayList<>() );
			sheared.getViewInterestPoints().getViewInterestPointLists( view ).addInterestPointList( "beads", list );

			final PSFExtraction< FloatType > psfSheared = new PSFExtraction<>( sheared, view, "beads", false, new FloatType(), size );
			assertTrue( psfSheared.hadDetections() );

			// the PSF of the same beads in the ordinary view
			final List< RealLocalizable > sameBeads = new ArrayList<>();
			usable.forEach( p -> sameBeads.add( new RealPoint( local( ordinary, view, beadOf.get( p ) ) ) ) );

			final PSFExtraction< FloatType > psfOrdinary = extract( image, sameBeads, size );

			// transformed with the models of the views
			final ArrayImg< FloatType, ? > transformedOrdinary = psfOrdinary.getTransformedNormalizedPSF( model( ordinary, view ) );
			final Difference psf = comparePSFs( psfSheared.getTransformedNormalizedPSF( model( sheared, view ) ), transformedOrdinary );

			// what it would be: without the leftover of the shear, and with all locations inside the image
			final Difference withoutLeftover = comparePSFs( psfSheared.getTransformedNormalizedPSF( model( ordinary, view ) ), transformedOrdinary );

			final List< RealLocalizable > allInside = new ArrayList<>();

			for ( final RealLocalizable point : points )
				if ( point.getDoublePosition( 2 ) >= 3 && point.getDoublePosition( 2 ) <= canvas.max( 2 ) - 3 )
					allInside.add( point );

			final Difference withPadding = comparePSFs( extract( canvas, allInside, size ).getTransformedNormalizedPSF( model( sheared, view ) ), transformedOrdinary );

			System.out.println( what + ": transformed PSF of the sheared view against the ordinary view: " + psf );
			System.out.println( what + ": transformed without the leftover: " + withoutLeftover );
			System.out.println( what + ": extracted at all " + allInside.size() + " locations, also those that reach into the padding: " + withPadding );

			assertTrue( psf.n > 800 && psf.maxValue > 0.9, what + ": " + psf );
			assertTrue( psf.max <= c[ 1 ], what + ": " + psf );
			assertTrue( withoutLeftover.max >= c[ 2 ], what + ": " + withoutLeftover );
			assertTrue( withPadding.max > 2 * Math.max( psf.max, 0.01 ) && withPadding.max > 0.05, what + ": " + withPadding );

			// the deconvolution with these PSFs
			sheared.getPointSpreadFunctions().addPSF( view, new PointSpreadFunction( sheared, view, psfSheared.getPSF() ) );
			ordinary.getPointSpreadFunctions().addPSF( view, new PointSpreadFunction( ordinary, view, psfOrdinary.getPSF() ) );

			final ProcessInputImages< ViewDescription > inputs = inputs( sheared, groups( sheared, true ), world, Double.NaN );
			final ProcessInputImages< ViewDescription > inputsOrdinary = inputs( ordinary, groups( ordinary, true ), world, Double.NaN );
			final Group< ViewDescription > group = inputs.getGroups().get( 0 );
			final Group< ViewDescription > groupOrdinary = inputsOrdinary.getGroups().get( 0 );
			final long[] dim = inputs.getDownsampledBoundingBox().dimensionsAsLongArray();

			final float[] imageSheared = floats( inputs.getImages().get( group ) );
			final float[] weightSheared = floats( inputs.getNormalizedWeights().get( group ) );
			final float[] imageOrdinary = floats( inputsOrdinary.getImages().get( groupOrdinary ) );
			final float[] weightOrdinary = floats( inputsOrdinary.getNormalizedWeights().get( groupOrdinary ) );

			final ArrayImg< FloatType, ? > kernelSheared = PSFPreparation.loadGroupTransformPSFs( sheared.getPointSpreadFunctions(), inputs, false ).get( group );
			final ArrayImg< FloatType, ? > kernelOrdinary = PSFPreparation.loadGroupTransformPSFs( ordinary.getPointSpreadFunctions(), inputsOrdinary, false ).get( groupOrdinary );

			// the same deconvolution with ordinary data: the image of the ordinary view where the sheared view has data,
			// the weight of the sheared view (an ordinary view of that shape would have it), the PSF of the ordinary view
			final float[] sameRegion = imageOrdinary.clone();

			for ( int i = 0; i < sameRegion.length; ++i )
				if ( imageSheared[ i ] == 0 )
					sameRegion[ i ] = 0;

			final float[] deconvolved = deconvolve( imageSheared, weightSheared, kernelSheared, dim );
			final float[] deconvolvedSameRegion = deconvolve( sameRegion, weightSheared, kernelOrdinary, dim );
			final float[] deconvolvedOrdinary = deconvolve( imageOrdinary, weightOrdinary, kernelOrdinary, dim );

			final Difference same = new Difference(), inside = new Difference(), changed = new Difference();

			forEachPixel( world, 1, ( x, y, z, i, p ) -> {
				if ( imageSheared[ i ] == 0 )
					return;

				same.add( deconvolved[ i ], deconvolvedSameRegion[ i ] );
				changed.add( deconvolved[ i ], imageSheared[ i ] );

				// the whole ordinary view has other data around the valid region of the sheared view, and other weights: away from its faces
				if ( tile.depth( 1, 0, p[ 0 ], p[ 1 ], p[ 2 ] ) >= 10 && tile.depth( 1, 1, p[ 0 ], p[ 1 ], p[ 2 ] ) >= 10 && tile.depth( 1, 2, p[ 0 ], p[ 1 ], p[ 2 ] ) >= 4 )
					inside.add( deconvolved[ i ], deconvolvedOrdinary[ i ] );
			} );

			System.out.println( what + ": deconvolved, the sheared view against the ordinary data in the same region with the same weights: " + same );
			System.out.println( what + ": deconvolved, against the whole ordinary view, 10 px and 4 planes inside the valid region: " + inside );
			System.out.println( what + ": what three iterations changed, deconvolved against the input image: " + changed );

			assertTrue( same.n > 100000 && same.maxValue > 2000, what + ": " + same );
			assertTrue( same.correlation() >= c[ 3 ], what + ": " + same );
			assertTrue( same.mean() <= c[ 4 ] * same.maxValue, what + ": " + same );

			// the comparison is sensitive: the deconvolution changed the image by far more than the two differ
			assertTrue( changed.mean() > 5 * same.mean(), what + ": " + changed );

			assertTrue( inside.n > 20000, what + ": " + inside );
			assertTrue( inside.correlation() >= 0.95, what + ": " + inside );
		}
	}

	/**
	 * A PSF is in the pixel coordinates of its view: it fits views with the same leftover of the shear only, and
	 * PSFs of views with different leftovers are not averaged.
	 */
	@Test
	public void psfsOfViewsWithDifferentShear()
	{
		// leftovers 0.4, 0.4, -0.5, 0 (a whole shear) and no shear
		final List< TileSpec > tiles = Arrays.asList( tile( 0, 0, 0, 3.4, 0 ), tile( 40, 0, 0, 5.4, 0 ), tile( 0, 0, 0, 2.5, 0 ), tile( 0, 0, 0, 3, 0 ), tile( 0, 0, 0 ) );
		final SpimData2 data = data( tiles );
		final List< ViewId > views = views( data );

		final boolean[][] same = new boolean[][] {
				{ true, true, false, false, false },
				{ true, true, false, false, false },
				{ false, false, true, false, false },
				{ false, false, false, true, true },
				{ false, false, false, true, true } };

		for ( int a = 0; a < views.size(); ++a )
			for ( int b = 0; b < views.size(); ++b )
			{
				assertEquals( same[ a ][ b ], PSFExtraction.samePixelFrame(
						data.getSequenceDescription().getViewDescription( views.get( a ) ).getViewSetup(),
						data.getSequenceDescription().getViewDescription( views.get( b ) ).getViewSetup() ), a + ", " + b );

				assertEquals( same[ a ][ b ], PSF_Assign.canAssign( data, views.get( a ), views.get( b ), "test" ), a + ", " + b );
			}

		assertArrayEquals( new double[] { 3.4 - 3, 0 }, PSFExtraction.pixelFrameShear( data.getSequenceDescription().getViewDescription( views.get( 0 ) ).getViewSetup() ), 1e-12 );
		assertArrayEquals( new double[] { -0.5, 0 }, PSFExtraction.pixelFrameShear( data.getSequenceDescription().getViewDescription( views.get( 2 ) ).getViewSetup() ), 1e-12 );
		assertArrayEquals( new double[] { 0, 0 }, PSFExtraction.pixelFrameShear( data.getSequenceDescription().getViewDescription( views.get( 4 ) ).getViewSetup() ), 0 );

		final ArrayImg< FloatType, ? > psf = ArrayImgs.floats( 5, 5, 5 );
		psf.getAt( 2, 2, 2 ).set( 1 );

		for ( final ViewId view : views )
			data.getPointSpreadFunctions().addPSF( view, new PointSpreadFunction( data, view, psf ) );

		assertNotNull( PSF_Average.averagePSF( data, views.subList( 0, 2 ) ) );
		assertNotNull( PSF_Average.averagePSF( data, views.subList( 3, 5 ) ) );
		assertNull( PSF_Average.averagePSF( data, views.subList( 1, 3 ) ) );
		assertNull( PSF_Average.averagePSF( data, views ) );
	}

	// ------------------------------------------------------------------------------------------------------------
	// the automatic bounding box
	// ------------------------------------------------------------------------------------------------------------

	/** a tile that shows a block of the value 2000 (given in the ground truth) on a background of 300 */
	static TileSpec withObject( final TileSpec tile, final double[] min, final double[] max )
	{
		return new TileSpec( tile.offset, tile.size, tile.shear, Double.NaN )
		{
			@Override
			int value( final long x, final long y, final long z )
			{
				final double[] p = new double[] { offset[ 0 ] + x + sx() * z, offset[ 1 ] + y + sy() * z, offset[ 2 ] + z };

				for ( int d = 0; d < 3; ++d )
					if ( p[ d ] < min[ d ] || p[ d ] > max[ d ] )
						return 300;

				return 2000;
			}

			@Override
			TileSpec unsheared()
			{
				return shear == null ? this : withObject( super.unsheared(), min, max );
			}
		};
	}

	/**
	 * The automatic bounding box (minimum filter and threshold on the fused views): an object that lies in the data
	 * of one sheared tile and in the padding of the other. The padding is no data, so the object keeps its
	 * intensity and its bounding box is the one found on the same data as ordinary views, within 2 fused pixels.
	 * (Averaged with the padding of the other tile, as the interval of its image suggests, the object is darker.)
	 */
	@Test
	public void automaticBoundingBox()
	{
		// x, y in pixels, z in planes: in the data of the second tile (at x = 40), beyond the data of the first one in its planes
		final double[] min = new double[] { 78, 10, 1 };
		final double[] max = new double[] { 96, 28, 5 };

		final List< TileSpec > tiles = new ArrayList<>();
		sideBySide( 3.4, 0 ).forEach( tile -> tiles.add( withObject( tile, min, max ) ) );

		final SpimData2 sheared = data( tiles );
		final SpimData2 ordinary = data( unsheared( tiles ) );

		// what the interval of the image of the first tile says at the center of the object: data (its padding, raised to the minimal value)
		final Interval world = world( tiles );
		final TestShearedViewRegions.Opened first = new TestShearedViewRegions.Opened( sheared, views( sheared ).get( 0 ), world, 1 );
		final TestShearedViewRegions.Opened second = new TestShearedViewRegions.Opened( sheared, views( sheared ).get( 1 ), world, 1 );
		final Interval center = new FinalInterval( new long[] { 87 - world.min( 0 ), 19 - world.min( 1 ), Math.round( 3 * CAL_Z ) - world.min( 2 ) }, new long[] { 87 - world.min( 0 ), 19 - world.min( 1 ), Math.round( 3 * CAL_Z ) - world.min( 2 ) } );
		final float[] value = new float[ 1 ];

		BlkViews.image( first.image, first.transform, 1, 1, 0 ).copy( center, value );
		assertEquals( 1f, value[ 0 ] );
		BlkViews.image( first.image, first.transform, 1, 1, 0, first.region ).copy( center, value );
		assertEquals( 0f, value[ 0 ] );
		BlkViews.image( second.image, second.transform, 1, 1, 0, second.region ).copy( center, value );
		assertEquals( 2000f, value[ 0 ], 0.01 );

		for ( final int downsampling : new int[] { 1, 2 } )
		{
			final BoundingBoxMinFilterThreshold estimation = new BoundingBoxMinFilterThreshold( sheared, service, views( sheared ), new ArrayImgFactory<>( new FloatType() ), 50, 4, false, downsampling );
			final BoundingBoxMinFilterThreshold estimationOrdinary = new BoundingBoxMinFilterThreshold( ordinary, service, views( ordinary ), new ArrayImgFactory<>( new FloatType() ), 50, 4, false, downsampling );

			final BoundingBox box = estimation.estimate( "sheared" );
			final BoundingBox boxOrdinary = estimationOrdinary.estimate( "ordinary" );

			System.out.println( "automatic bounding box, downsampling " + downsampling + ": sheared " + box + " (intensities " + estimation.getMinIntensity() + " to " + estimation.getMaxIntensity()
					+ "), ordinary " + boxOrdinary + " (" + estimationOrdinary.getMinIntensity() + " to " + estimationOrdinary.getMaxIntensity() + ")" );

			assertNotNull( box );
			assertNotNull( boxOrdinary );
			assertEquals( 0, estimation.getMinIntensity() );
			assertEquals( 2000, estimation.getMaxIntensity(), 0.01 );

			for ( int d = 0; d < 3; ++d )
			{
				final double scale = d == 2 ? CAL_Z : 1;

				assertEquals( boxOrdinary.min( d ), box.min( d ), 2 * downsampling, "min of dimension " + d );
				assertEquals( boxOrdinary.max( d ), box.max( d ), 2 * downsampling, "max of dimension " + d );

				// the object, with the extra space the estimation adds on both sides (6 px)
				assertEquals( min[ d ] * scale - 6, box.min( d ), 4 + 2 * downsampling, "min of dimension " + d );
				assertEquals( max[ d ] * scale + 6, box.max( d ), 4 + 2 * downsampling, "max of dimension " + d );
			}
		}
	}

	// ------------------------------------------------------------------------------------------------------------
	// the grouped preview of the detection
	// ------------------------------------------------------------------------------------------------------------

	/** the dialog of the detection that fuses a group for its interactive preview, without the dialog that selects the group */
	private static class Preview extends DifferenceOfGaussianGUI
	{
		final Group< ViewDescription > group = new Group<>();

		// what the fusion was asked for
		Map< ViewId, AffineTransform3D > registrations;
		Interval boundingBox;

		Preview( final SpimData2 data, final List< ViewId > viewIds )
		{
			super( data, viewIds );

			for ( final ViewId viewId : viewIds )
				group.getViews().add( data.getSequenceDescription().getViewDescription( viewId ) );

			this.downsampling = new long[] { 1, 1, 1 };
			this.anisotropyZ = 1.0;
			this.minIntensity = 0;
			this.maxIntensity = 3000;
			this.fuseFrom = 0;
			this.fuseTo = 100;
		}

		@Override
		protected Group< ViewDescription > getGroupSelection( final String dialogHeader, final String text, final List< Group< ViewDescription > > groups )
		{
			return group;
		}

		@Override
		protected RandomAccessibleInterval< FloatType > fuseGroup(
				final ImgLoader imgLoader,
				final Map< ViewId, AffineTransform3D > registrations,
				final Map< ViewId, ViewDescription > viewDescriptions,
				final Collection< ? extends ViewId > views,
				final Interval boundingBox )
		{
			this.registrations = new HashMap<>();
			registrations.forEach( ( viewId, t ) -> this.registrations.put( viewId, t.copy() ) );
			this.boundingBox = new FinalInterval( boundingBox );

			return super.fuseGroup( imgLoader, registrations, viewDescriptions, views, boundingBox );
		}

		/** @return the fused image of the group as the preview shows it */
		RandomAccessibleInterval< FloatType > open()
		{
			final ImagePlus imp = getGroupedImagePlusForInteractive( "test" );

			assertNotNull( imp );

			return imp.getStackSize() == 1 ? Views.addDimension( ImageJFunctions.wrapFloat( imp ), 0, 0 ) : ImageJFunctions.wrapFloat( imp );
		}

		static BoundingBox box( final Collection< ViewDescription > views, final Map< ViewId, Dimensions > dimensions, final Map< ViewId, AffineTransform3D > registrations )
		{
			return maximalBoundingBox( views, dimensions, registrations, "test" );
		}
	}

	/**
	 * The fused group of the interactive preview of the detection: for a whole shear it is, wherever it has data,
	 * the preview of the same data as ordinary views (0.001), and it has data exactly in the valid regions; for a
	 * fractional shear tiles of one constant value give that value or 0. The bounding box of the preview is the one
	 * around the data of the views (their extents), not around their padded images.
	 */
	@Test
	public void groupedPreview()
	{
		final List< TileSpec > tiles = sideBySide( 3, 0 );
		final SpimData2 sheared = data( tiles );
		final SpimData2 ordinary = data( unsheared( tiles ) );
		final List< ViewId > views = views( sheared );

		// the registrations (the preview changes their models until they are updated again)
		final List< AffineTransform3D > models = new ArrayList<>();
		views.forEach( view -> models.add( model( sheared, view ) ) );

		final Preview preview = new Preview( sheared, views );
		final Preview previewOrdinary = new Preview( ordinary, views( ordinary ) );

		final RandomAccessibleInterval< FloatType > fused = preview.open();
		final RandomAccessibleInterval< FloatType > fusedOrdinary = previewOrdinary.open();

		assertArrayEquals( previewOrdinary.boundingBox.minAsLongArray(), preview.boundingBox.minAsLongArray() );
		assertArrayEquals( previewOrdinary.boundingBox.maxAsLongArray(), preview.boundingBox.maxAsLongArray() );
		assertArrayEquals( fusedOrdinary.dimensionsAsLongArray(), fused.dimensionsAsLongArray() );
		assertArrayEquals( preview.boundingBox.dimensionsAsLongArray(), fused.dimensionsAsLongArray() );

		final float[] data = floats( fused );
		final float[] dataOrdinary = floats( fusedOrdinary );
		final long[] dim = fused.dimensionsAsLongArray();
		final long[] n = new long[ 2 ];
		final double[] q = new double[ 3 ], l = new double[ 3 ], w = new double[ 3 ];
		double maxDifference = 0;
		int i = 0;

		for ( long z = 0; z < dim[ 2 ]; ++z )
			for ( long y = 0; y < dim[ 1 ]; ++y )
				for ( long x = 0; x < dim[ 0 ]; ++x, ++i )
				{
					// where the pixel lies in the views: fused image -> pixels of the view -> ground truth
					q[ 0 ] = x + preview.boundingBox.min( 0 );
					q[ 1 ] = y + preview.boundingBox.min( 1 );
					q[ 2 ] = z + preview.boundingBox.min( 2 );

					int where = -1;

					for ( int v = 0; v < views.size(); ++v )
					{
						preview.registrations.get( views.get( v ) ).applyInverse( l, q );
						models.get( v ).apply( l, w );
						where = Math.max( where, tiles.get( v ).where( 1, w[ 0 ], w[ 1 ], w[ 2 ] / CAL_Z ) );
					}

					final String at = "pixel (" + x + ", " + y + ", " + z + "): ";

					if ( where < 0 )
					{
						++n[ 0 ];
						assertEquals( 0f, data[ i ], at + "outside the valid region of every view" );
					}
					else if ( where > 0 )
					{
						++n[ 1 ];
						assertTrue( data[ i ] != 0, at + "inside the valid region of a view, but without data" );
					}

					if ( data[ i ] != 0 )
					{
						assertTrue( dataOrdinary[ i ] != 0, at + "the ordinary views have no data" );
						maxDifference = Math.max( maxDifference, Math.abs( data[ i ] - dataOrdinary[ i ] ) );
					}
				}

		System.out.println( "grouped preview " + Util.printInterval( preview.boundingBox ) + ": " + n[ 1 ] + " pixels inside the valid regions, " + n[ 0 ]
				+ " outside, max difference to the ordinary views " + maxDifference );

		assertTrue( n[ 0 ] > 10000 && n[ 1 ] > 30000, Arrays.toString( n ) );
		assertTrue( maxDifference <= 0.001, "max difference " + maxDifference );

		// a fractional shear: no padding in the fused group
		final SpimData2 constant = data( constant( sideBySide( 3.4, 0 ), 1000 ) );
		final float[] constantData = floats( new Preview( constant, views( constant ) ).open() );
		long withData = 0;

		for ( final float v : constantData )
		{
			if ( v != 0 && Math.abs( v - 1000 ) > 0.01 )
				fail( "the preview of tiles of the value 1000 has the value " + v + ": padding was fused" );

			if ( v != 0 )
				++withData;
		}

		assertTrue( withData > 30000, "pixels with data: " + withData );

		// the bounding box: around the data of the views. Under a rotation the box around their padded images is larger
		final SpimData2 rotated = data( sideBySide( 3.4, 0 ) );
		final HashMap< ViewId, Dimensions > dimensions = new HashMap<>();
		final HashMap< ViewId, AffineTransform3D > registrations = new HashMap<>();
		final List< ViewDescription > descriptions = new ArrayList<>();

		for ( final ViewId view : views( rotated ) )
		{
			final ViewDescription vd = rotated.getSequenceDescription().getViewDescription( view );
			final AffineTransform3D t = model( rotated, view );
			t.rotate( 1, 0.6 );

			descriptions.add( vd );
			dimensions.put( view, vd.getViewSetup().getSize() );
			registrations.put( view, t );
		}

		final BoundingBox box = Preview.box( descriptions, dimensions, registrations );
		final BoundingBox ofTheImages = BoundingBoxTools.maximalBoundingBox( views( rotated ), dimensions, registrations, "test" );

		System.out.println( "bounding box of two rotated sheared views: " + box + ", of their padded images: " + ofTheImages );

		assertTrue( Intervals.contains( ofTheImages, box ) );
		assertTrue( Intervals.numElements( box ) < 0.9 * Intervals.numElements( ofTheImages ) );
	}

	// ------------------------------------------------------------------------------------------------------------
	// the quality estimate
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * The fusion of images that were computed on views (the quality images): an image of a sheared view is used in
	 * the valid region of the view only, and the fused image is the one of the same data as ordinary views. The
	 * estimation of the quality itself (the FRC on the image of a view as it is loaded) refuses sheared views.
	 */
	@Test
	public void qualityImages()
	{
		for ( final double[] c : new double[][] { { 3, 0.001 }, { 3.4, 45 } } )
		{
			final List< TileSpec > tiles = sideBySide( c[ 0 ], 0 );
			final Interval world = world( tiles );
			final String what = "fused quality images, shear " + c[ 0 ];

			final SpimData2 sheared = data( tiles );
			final SpimData2 ordinary = data( unsheared( tiles ) );
			final SpimData2 constant = data( constant( tiles, 1000 ) );

			final float[] fused = floats( FRCTools.fuseRAIs( sheared, views( sheared ), computedImages( sheared ), Double.NaN, world, 1 ) );
			final float[] fusedOrdinary = floats( FRCTools.fuseRAIs( ordinary, views( ordinary ), computedImages( ordinary ), Double.NaN, world, 1 ) );

			final Result result = check( what, new Fused( fused, world, 1 ), tiles, new Fused( fusedOrdinary, world, 1 ), c[ 1 ] );
			System.out.println( what + ": " + result );

			assertTrue( result.withData > 100000 && result.atSlantedFaces > 1000, what + ": " + result );

			// as images that are not views of a dataset, the padding is data: values between 0 and the ground truth
			final float[] asImages = floats( FRCTools.fuseRAIs( computedImages( sheared ), Double.NaN, world, 1 ) );
			long differ = 0;

			for ( int i = 0; i < fused.length; ++i )
				if ( asImages[ i ] != fused[ i ] )
					++differ;

			assertTrue( differ > 10000, what + ": " + differ + " pixels differ" );

			// no padding, exactly, also in a downsampled bounding box
			for ( final double downsampling : new double[] { Double.NaN, 2 } )
			{
				final float[] constantFused = floats( FRCTools.fuseRAIs( constant, views( constant ), computedImages( constant ), downsampling, world, 1 ) );
				long withData = 0;

				for ( final float v : constantFused )
				{
					if ( v != 0 && Math.abs( v - 1000 ) > 0.01 )
						fail( what + ", downsampling " + downsampling + ": tiles of the value 1000 give the value " + v + ": padding was fused" );

					if ( v != 0 )
						++withData;
				}

				assertTrue( withData > ( Double.isNaN( downsampling ) ? 100000 : 12000 ), what + ": " + withData );
			}

			// the estimation itself
			assertNotNull( FRCTools.refusal( sheared, views( sheared ) ) );
			assertNull( FRCTools.refusal( ordinary, views( ordinary ) ) );
			assertFalse( Image_Quality.estimateFRC( sheared, views( sheared ) ) );
		}
	}
}
