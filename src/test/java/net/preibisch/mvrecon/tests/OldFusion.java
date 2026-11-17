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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgFactory;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Util;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.process.deconvolution.MultiViewDeconvolution;
import net.preibisch.mvrecon.process.deconvolution.util.ProcessInputImages;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.blk.BlkViews;
import net.preibisch.mvrecon.process.fusion.intensity.Coefficients;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrection;
import net.preibisch.mvrecon.process.fusion.lazy.LazyFusionTools;
import net.preibisch.mvrecon.process.fusion.transformed.FusedRandomAccessibleInterval;
import net.preibisch.mvrecon.process.fusion.transformed.TransformView;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import net.preibisch.mvrecon.process.fusion.transformed.TransformWeight;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

/**
 * The reference of the comparisons of the block-based fusion with the old virtual fusion ({@link TestBlkViews},
 * {@link TestFusionPorts}, {@link TestDeconvolutionInputs}): the old fused image and the old input of the
 * deconvolution re-created from the old building blocks that stay ({@link TransformView}, {@link TransformWeight},
 * {@link FusedRandomAccessibleInterval}), without {@code FusionTools.fuseVirtual}, and the measures two images are
 * compared by.
 */
@SuppressWarnings( "deprecation" ) // the old building blocks are deprecated, they stay for BigStitcher
public class OldFusion
{
	/**
	 * What {@code FusionTools.fuseVirtual} did for {@code FusionType.AVG_BLEND} without intensity adjustments
	 * (its code): the views that overlap the bounding box, opened as the transformation asks for, each
	 * transformed with an outside value of 0 and weighted by its blending (default range and border,
	 * adjusted to the scaling of the view), averaged. A 2d dataset (all views have size 1 in z) is fused
	 * in the plane z = 0 by the 2d classes of the old fusion, which ignore z: the bounding box is set to 0 in
	 * z, as are the translations in z of registrations that are 2d apart from a scaling in z.
	 *
	 * @return the virtually fused image of the bounding box, zero-min
	 */
	public static RandomAccessibleInterval< FloatType > fuseAvgBlend(
			final BasicImgLoader imgloader,
			final Map< ViewId, ? extends AffineTransform3D > registrations,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions,
			final Collection< ? extends ViewId > views,
			final int interpolation,
			final Interval boundingBox )
	{
		if ( FusionTools.is2d( views.stream().map( v -> viewDescriptions.get( v ) ).collect( Collectors.toList() ) ) )
			return fuseViews( imgloader, inPlane( registrations, views ), viewDescriptions, views, interpolation, inPlane( boundingBox ) );
		else
			return fuseViews( imgloader, registrations, viewDescriptions, views, interpolation, boundingBox );
	}

	/**
	 * @return copies of the registrations of the views as fuseVirtual changed them for 2d views: a translation in z
	 *         of 0 if the registration is 2d apart from a scaling in z ("just scale 3d"), otherwise unchanged
	 */
	private static Map< ViewId, AffineTransform3D > inPlane( final Map< ViewId, ? extends AffineTransform3D > registrations, final Collection< ? extends ViewId > views )
	{
		final Map< ViewId, AffineTransform3D > inPlane = new HashMap<>();

		for ( final ViewId viewId : views )
		{
			final AffineTransform3D transform = registrations.get( viewId ).copy();

			boolean justScale3d = true;
			for ( int d1 = 0; d1 < 3; d1++ )
				for ( int d2 = 0; d2 < 3; d2++ )
					if ( ( d1 > 1 || d2 > 1 ) && d1 != d2 && transform.get( d1, d2 ) != 0 )
						justScale3d = false;

			if ( justScale3d )
				transform.set( 0, 2, 3 );

			inPlane.put( viewId, transform );
		}

		return inPlane;
	}

	/** @return the bounding box in x and y at z = 0 */
	private static Interval inPlane( final Interval boundingBox )
	{
		return new FinalInterval( new long[] { boundingBox.min( 0 ), boundingBox.min( 1 ), 0 }, new long[] { boundingBox.max( 0 ), boundingBox.max( 1 ), 0 } );
	}

	@SuppressWarnings( { "rawtypes", "unchecked" } )
	private static RandomAccessibleInterval< FloatType > fuseViews(
			final BasicImgLoader imgloader,
			final Map< ViewId, ? extends AffineTransform3D > registrations,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions,
			final Collection< ? extends ViewId > views,
			final int interpolation,
			final Interval bb )
	{
		final ArrayList< ViewId > viewIdsToProcess =
				LazyFusionTools.overlappingViewIds(
						bb,
						views,
						registrations,
						LazyFusionTools.assembleDimensions( views, viewDescriptions ),
						LazyFusionTools.defaultAffineExpansion );

		final ArrayList< RandomAccessibleInterval< FloatType > > images = new ArrayList<>();
		final ArrayList< RandomAccessibleInterval< FloatType > > weights = new ArrayList<>();

		Collections.sort( viewIdsToProcess );

		for ( final ViewId viewId : viewIdsToProcess )
		{
			final AffineTransform3D model = registrations.get( viewId ).copy();

			final double[] usedDownsampleFactors = new double[ 3 ];
			final RandomAccessibleInterval inputImg = DownsampleTools.openDownsampled( imgloader, viewId, model, usedDownsampleFactors );

			images.add( TransformView.transformView( inputImg, model, bb, 0, interpolation ) );

			final float[] blending = Util.getArrayFromValue( FusionTools.defaultBlendingRange, 3 );
			final float[] border = Util.getArrayFromValue( FusionTools.defaultBlendingBorder, 3 );

			FusionTools.adjustBlending( viewDescriptions.get( viewId ), blending, border, model );

			weights.add( TransformWeight.transformBlending( new FinalInterval( inputImg ), border, blending, model, bb ) );
		}

		return new FusedRandomAccessibleInterval( new FinalInterval( bb.dimensionsAsLongArray() ), FusedRandomAccessibleInterval.Fusion.AVG, images, weights );
	}

	/** A view of a virtual view of the deconvolution: what the weights and the bounds of its data are computed from. */
	public static class DeconvolutionView
	{
		/** the interval of the image as it was opened */
		public Interval image;

		/** from the pixels of the opened image to the (downsampled) global coordinates, the bounding box is in them */
		public AffineTransform3D model;

		/** blending of the fused image and of the deconvolution weight, in pixels of the opened image */
		public float[] rangeFusion, borderFusion, rangeDecon, borderDecon;
	}

	/**
	 * The input of the multi-view deconvolution as the old virtual fusion built it, copied into memory. All
	 * images have the size of the (downsampled) bounding box and start at 0.
	 */
	public static class DeconvolutionInputs< V extends ViewId >
	{
		/** the bounding box of the images in (downsampled) global coordinates */
		public Interval boundingBox;

		/** the virtual views, in the order of the lists */
		public final List< Group< V > > groups = new ArrayList<>();

		/** per virtual view: the fused image of its views, their summed weights and the weight normalized over the virtual views */
		public final List< Img< FloatType > > images = new ArrayList<>(), weights = new ArrayList<>(), normalizedWeights = new ArrayList<>();

		/** per virtual view: its views */
		public final List< List< DeconvolutionView > > views = new ArrayList<>();

		/** the (downsampled) registration of every view, which the PSFs are transformed with */
		public final Map< V, AffineTransform3D > models = new HashMap<>();
	}

	/**
	 * What {@code ProcessInputImages.fuseGroups} and {@code normalizeWeights} did before they were ported to the
	 * block-based fusion (their code), per virtual view (a group of views):
	 * <ul>
	 * <li>the image: every view transformed with linear interpolation, at least 1 inside and exactly 0 outside
	 * ({@code TransformView}), averaged with the blending of the fusion as weights
	 * ({@code FusedRandomAccessibleInterval}); it is 0 where no view of the group has a weight;</li>
	 * <li>the weight: the sum over the views of the blending of the deconvolution, whose border can be negative
	 * ({@link #sum(List)});</li>
	 * <li>the normalized weight ({@code NormalizingRandomAccessibleInterval}, which did not change).</li>
	 * </ul>
	 * Both blendings are adjusted to the scaling of each view ({@code FusionTools.adjustBlending}).
	 *
	 * @param downsampling - {@code Double.NaN} for none
	 * @param blendingBorderDecon - the border of the weights of the deconvolution, already divided by the downsampling
	 * @param osemspeedup - of the normalized weights, 1 for none
	 * @param intensityAdjustments - the intensity adjustments of the views, or null
	 */
	@SuppressWarnings( { "rawtypes", "unchecked" } )
	public static < V extends ViewId > DeconvolutionInputs< V > deconvolutionInputs(
			final AbstractSpimData< ? > spimData,
			final List< Group< V > > groups,
			final Interval boundingBox,
			final double downsampling,
			final float blendingRangeFusion,
			final float blendingBorderFusion,
			final float blendingRangeDecon,
			final float blendingBorderDecon,
			final double osemspeedup,
			final Map< ? extends ViewId, Coefficients > intensityAdjustments )
	{
		final DeconvolutionInputs< V > inputs = new DeconvolutionInputs<>();

		final Interval bb = Double.isNaN( downsampling ) ? boundingBox : TransformVirtual.scaleBoundingBox( boundingBox, 1.0 / downsampling );
		final FinalInterval zeroMin = new FinalInterval( bb.dimensionsAsLongArray() );

		inputs.boundingBox = bb;

		final HashMap< Group< V >, RandomAccessibleInterval< FloatType > > unnormalizedWeights = new HashMap<>();

		for ( final Group< V > group : groups )
		{
			final ArrayList< RandomAccessibleInterval< FloatType > > images = new ArrayList<>();
			final ArrayList< RandomAccessibleInterval< FloatType > > weightsFusion = new ArrayList<>();
			final ArrayList< RandomAccessibleInterval< FloatType > > weightsDecon = new ArrayList<>();
			final List< DeconvolutionView > views = new ArrayList<>();

			for ( final V viewId : group.getViews() )
			{
				final BasicImgLoader imgloader = spimData.getSequenceDescription().getImgLoader();
				final ViewRegistration vr = spimData.getViewRegistrations().getViewRegistration( viewId );
				vr.updateModel();
				final AffineTransform3D model = vr.getModel().copy();

				if ( !Double.isNaN( downsampling ) )
					TransformVirtual.scaleTransform( model, 1.0 / downsampling );

				inputs.models.put( viewId, model.copy() );

				RandomAccessibleInterval inputImg = DownsampleTools.openDownsampled( imgloader, viewId, model, new double[ 3 ] );

				if ( intensityAdjustments != null && intensityAdjustments.containsKey( viewId ) )
					inputImg = IntensityCorrection.correct( inputImg, intensityAdjustments.get( viewId ) );

				images.add( TransformView.transformView( inputImg, model, bb, MultiViewDeconvolution.minValueImg, MultiViewDeconvolution.outsideValueImg, 1 ) );

				final DeconvolutionView view = new DeconvolutionView();
				view.image = new FinalInterval( inputImg );
				view.model = model;
				view.rangeFusion = Util.getArrayFromValue( blendingRangeFusion, 3 );
				view.borderFusion = Util.getArrayFromValue( blendingBorderFusion, 3 );
				view.rangeDecon = Util.getArrayFromValue( blendingRangeDecon, 3 );
				view.borderDecon = Util.getArrayFromValue( blendingBorderDecon, 3 );

				final BasicViewDescription< ? > vd = spimData.getSequenceDescription().getViewDescriptions().get( viewId );

				FusionTools.adjustBlending( vd, view.rangeFusion, view.borderFusion, model );
				FusionTools.adjustBlending( vd, view.rangeDecon, view.borderDecon, model );

				weightsFusion.add( TransformWeight.transformBlending( inputImg, view.borderFusion, view.rangeFusion, model, bb ) );
				weightsDecon.add( TransformWeight.transformBlending( inputImg, view.borderDecon, view.rangeDecon, model, bb ) );

				views.add( view );
			}

			final Img< FloatType > image = FusionTools.copyImgNoTranslation(
					new FusedRandomAccessibleInterval( zeroMin, FusedRandomAccessibleInterval.Fusion.AVG, images, weightsFusion ), new ArrayImgFactory<>( new FloatType() ), new FloatType(), null );

			final Img< FloatType > weight = sum( weightsDecon );

			inputs.groups.add( group );
			inputs.images.add( image );
			inputs.weights.add( weight );
			inputs.views.add( views );

			unnormalizedWeights.put( group, weight );
		}

		final HashMap< Group< V >, RandomAccessibleInterval< FloatType > > normalizedWeights = ProcessInputImages.normalizeWeights(
				unnormalizedWeights, inputs.groups, osemspeedup, MultiViewDeconvolution.additionalSmoothBlending, MultiViewDeconvolution.maxDiffRange, MultiViewDeconvolution.scalingRange );

		for ( final Group< V > group : inputs.groups )
			inputs.normalizedWeights.add( FusionTools.copyImgNoTranslation( normalizedWeights.get( group ), new ArrayImgFactory<>( new FloatType() ), new FloatType(), null ) );

		return inputs;
	}

	/**
	 * The sum of weights as the old code computed it ({@code CombineWeightsRandomAccessibleInterval} with
	 * {@code CombineType.SUM}, which was removed with the old virtual fusion): added up in double, stored as float.
	 *
	 * @param weights - images of the same size
	 * @return their sum, copied into memory, zero-min
	 */
	public static Img< FloatType > sum( final List< ? extends RandomAccessibleInterval< FloatType > > weights )
	{
		final Img< FloatType > sum = ArrayImgs.floats( weights.get( 0 ).dimensionsAsLongArray() );
		final List< Cursor< FloatType > > w = new ArrayList<>();

		for ( final RandomAccessibleInterval< FloatType > weight : weights )
			w.add( Views.flatIterable( FusionTools.copyImgNoTranslation( weight, new ArrayImgFactory<>( new FloatType() ), new FloatType(), null ) ).cursor() );

		for ( final FloatType s : sum )
		{
			double sumW = 0;

			for ( final Cursor< FloatType > c : w )
				sumW += c.next().getRealDouble();

			s.set( ( float )sumW );
		}

		return sum;
	}

	/**
	 * The sum of the blending weights of the block-based fusion for the views that
	 * {@link #fuseAvgBlend(BasicImgLoader, Map, Map, Collection, int, Interval)} fuses: how much weight the
	 * fused pixels have (for a 2d dataset in the plane z = 0, {@code FusionTools.adjustFor2d}).
	 *
	 * @return the sum of the weights in the bounding box, zero-min
	 */
	@SuppressWarnings( "rawtypes" )
	public static RandomAccessibleInterval< FloatType > sumOfBlendingWeights(
			final BasicImgLoader imgloader,
			final Map< ViewId, ? extends AffineTransform3D > allRegistrations,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions,
			final Collection< ? extends ViewId > views,
			final Interval boundingBox )
	{
		// as the ported code does it
		final Map< ViewId, AffineTransform3D > registrations = new HashMap<>();
		for ( final ViewId viewId : views )
			registrations.put( viewId, allRegistrations.get( viewId ).copy() );

		final Interval bb = FusionTools.adjustFor2d( views, viewDescriptions, registrations, boundingBox );

		final List< BlockSupplier< FloatType > > weights = new ArrayList<>();

		for ( final ViewId viewId : views )
		{
			final AffineTransform3D model = registrations.get( viewId ).copy();
			final RandomAccessibleInterval inputImg = DownsampleTools.openDownsampled( imgloader, viewId, model );

			final float[] blending = Util.getArrayFromValue( FusionTools.defaultBlendingRange, 3 );
			final float[] border = Util.getArrayFromValue( FusionTools.defaultBlendingBorder, 3 );

			FusionTools.adjustBlending( viewDescriptions.get( viewId ), blending, border, model );

			weights.add( BlkViews.blending( new FinalInterval( inputImg ), border, blending, model ) );
		}

		return Views.zeroMin( BlkViews.cached( BlkViews.sum( weights, null ), bb, 64 ) );
	}

	/**
	 * Two fused images (average with blending) of the old and of the block-based fusion differ by the two tables
	 * of the blending ramp (see {@link TestBlkViews}): the weights differ by up to 0.003, and the weighted average
	 * divides by the sum of the weights, so the smaller that sum, the more the fused value can differ. Asserts the
	 * largest difference relative to the intensity range of the old image by the sum of the weights: below 0.005
	 * where the sum is at least 0.5, below 0.02 from 0.1 to 0.5, below 0.1 from 0.01 to 0.1, and that no pixel with
	 * a sum of at least 0.1 differs by more than 1% of the range. Below 0.01, at the rim of the fused data where all
	 * views are at the very beginning of their ramps, there is no bound: the proportions of the views differ, and the
	 * outermost pixels have data in the new image only (the old weight is exactly 0 for the first 0.0005 of the ramp).
	 *
	 * @param name - what is compared, for the output
	 * @param old - the old fused image
	 * @param neu - the new fused image, same size
	 * @param sumOfWeights - the sum of the blending weights of the views, same size
	 * @return the difference over all pixels
	 */
	public static Difference assertFusedAlike(
			final String name,
			final RandomAccessibleInterval< ? extends RealType< ? > > old,
			final RandomAccessibleInterval< ? extends RealType< ? > > neu,
			final RandomAccessibleInterval< ? extends RealType< ? > > sumOfWeights )
	{
		final Difference all = compare( old, neu );
		final Difference high = compare( old, neu, sumOfWeights, 0.5, Double.MAX_VALUE );
		final Difference mid = compare( old, neu, sumOfWeights, 0.1, 0.5 );
		final Difference low = compare( old, neu, sumOfWeights, 0.01, 0.1 );
		final Difference rim = compare( old, neu, sumOfWeights, -1, 0.01 );

		System.out.println( name + ": " + all );
		System.out.println( name + ", by the sum of the weights (pixels, max abs diff relative to the range, pixels differing by > 1% of the range): " +
				">= 0.5: " + high.n + ", " + high.maxRel() + ", " + high.numAbove1Percent +
				"; 0.1 to 0.5: " + mid.n + ", " + mid.maxRel() + ", " + mid.numAbove1Percent +
				"; 0.01 to 0.1: " + low.n + ", " + low.maxRel() + ", " + low.numAbove1Percent +
				"; below 0.01: " + rim.n + ", " + rim.maxRel() + ", " + rim.numAbove1Percent );

		assertTrue( high.maxRel() < 0.005, name + ": " + high );
		assertTrue( mid.maxRel() < 0.02, name + ": " + mid );
		assertTrue( low.maxRel() < 0.1, name + ": " + low );
		assertEquals( 0, high.numAbove1Percent + mid.numAbove1Percent, name );
		assertEquals( all.n, high.n + mid.n + low.n + rim.n, name );

		return all;
	}

	/**
	 * Gives the views of a dataset (the simulated ones are registered by their calibration only, all at the
	 * same place) different transformations: rotations about different axes around the center of the views and
	 * translations by fractions of a pixel, so that the views overlap partly and no pixel grid lines up.
	 */
	public static void registerDifferently( final SpimData2 spimData, final List< ViewId > viewIds )
	{
		final double[][] axisAngleShift = new double[][] {
			{ 2, 0.10, 3.3, -2.6, 1.2 },
			{ 0, -0.35, -11.4, 7.7, 5.5 },
			{ 1, 0.60, 20.2, -9.1, -6.3 } };

		for ( int i = 0; i < viewIds.size(); ++i )
		{
			final ViewId viewId = viewIds.get( i );
			final double[] p = axisAngleShift[ i % axisAngleShift.length ];

			spimData.getViewRegistrations().getViewRegistration( viewId ).updateModel();
			final AffineTransform3D model = spimData.getViewRegistrations().getViewRegistration( viewId ).getModel();
			final double[] center = new double[ 3 ];
			final long[] size = spimData.getSequenceDescription().getViewDescription( viewId ).getViewSetup().getSize().dimensionsAsLongArray();
			model.apply( new double[] { ( size[ 0 ] - 1 ) / 2.0, ( size[ 1 ] - 1 ) / 2.0, ( size[ 2 ] - 1 ) / 2.0 }, center );

			final AffineTransform3D t = new AffineTransform3D();
			t.translate( -center[ 0 ], -center[ 1 ], -center[ 2 ] );
			t.rotate( ( int )p[ 0 ], p[ 1 ] );
			t.translate( center[ 0 ] + p[ 2 ], center[ 1 ] + p[ 3 ], center[ 2 ] + p[ 4 ] );

			spimData.getViewRegistrations().getViewRegistration( viewId ).preconcatenateTransform( new ViewTransformAffine( "test: view " + i, t ) );
			spimData.getViewRegistrations().getViewRegistration( viewId ).updateModel();
		}
	}

	/** how two images of the same size differ */
	public static class Difference
	{
		/** number of pixels */
		public long n;

		/** Pearson correlation of the two images */
		public double correlation;

		/** max and mean absolute difference */
		public double maxAbs, meanAbs;

		/** the intensity range of the first image (the reference) */
		public double min, max;

		/** number of pixels that differ by more than 1% of the intensity range of the reference */
		public long numAbove1Percent;

		/** pixels that are NaN in both images, only in the reference, only in the other one; they are not part of the other measures */
		public long nanBoth, nanOnlyReference, nanOnlyOther;

		public double range() { return max - min; }

		/** @return max absolute difference relative to the intensity range of the reference */
		public double maxRel() { return maxAbs / range(); }

		/** @return mean absolute difference relative to the intensity range of the reference */
		public double meanRel() { return meanAbs / range(); }

		@Override
		public String toString()
		{
			return "n=" + n + ", range=[" + min + ", " + max + "], correlation=" + correlation +
					", max abs diff=" + maxAbs + " (" + maxRel() + " of the range), mean abs diff=" + meanAbs + " (" + meanRel() + " of the range)" +
					", pixels differing by > 1% of the range: " + numAbove1Percent +
					( nanBoth + nanOnlyReference + nanOnlyOther == 0 ? "" : ", NaN in both: " + nanBoth + ", only in the reference: " + nanOnlyReference + ", only in the other: " + nanOnlyOther );
		}
	}

	/**
	 * @param reference - an image
	 * @param other - an image of the same size (their mins can differ)
	 * @return how they differ
	 */
	public static Difference compare(
			final RandomAccessibleInterval< ? extends RealType< ? > > reference,
			final RandomAccessibleInterval< ? extends RealType< ? > > other )
	{
		return compare( reference, other, null, 0, 0 );
	}

	/**
	 * @param reference - an image
	 * @param other - an image of the same size (their mins can differ)
	 * @param weight - an image of the same size that selects the pixels to compare, or null for all pixels
	 * @param minWeight - pixels with {@code minWeight <= weight < maxWeight} are compared
	 * @param maxWeight - see minWeight
	 * @return how they differ in the selected pixels ({@code n} is their number; the range is the one of all pixels of the reference)
	 */
	public static Difference compare(
			final RandomAccessibleInterval< ? extends RealType< ? > > reference,
			final RandomAccessibleInterval< ? extends RealType< ? > > other,
			final RandomAccessibleInterval< ? extends RealType< ? > > weight,
			final double minWeight,
			final double maxWeight )
	{
		if ( !Arrays.equals( reference.dimensionsAsLongArray(), other.dimensionsAsLongArray() ) )
			throw new IllegalArgumentException( "The images differ in size: " + Util.printInterval( reference ) + " and " + Util.printInterval( other ) );

		final Difference diff = new Difference();
		diff.min = Double.MAX_VALUE;
		diff.max = -Double.MAX_VALUE;

		// two passes: the range of the reference first
		for ( final RealType< ? > t : Views.flatIterable( reference ) )
		{
			final double v = t.getRealDouble();

			if ( Double.isNaN( v ) )
				continue;

			diff.min = Math.min( diff.min, v );
			diff.max = Math.max( diff.max, v );
		}

		final double onePercent = 0.01 * diff.range();

		final Cursor< ? extends RealType< ? > > a = Views.flatIterable( reference ).cursor();
		final Cursor< ? extends RealType< ? > > b = Views.flatIterable( other ).cursor();
		final Cursor< ? extends RealType< ? > > w = ( weight == null ) ? null : Views.flatIterable( weight ).cursor();

		double sumA = 0, sumB = 0, sumAA = 0, sumBB = 0, sumAB = 0, sumAbs = 0;

		while ( a.hasNext() )
		{
			final double va = a.next().getRealDouble();
			final double vb = b.next().getRealDouble();

			if ( w != null )
			{
				final double vw = w.next().getRealDouble();

				if ( vw < minWeight || vw >= maxWeight )
					continue;
			}

			if ( Double.isNaN( va ) || Double.isNaN( vb ) )
			{
				if ( Double.isNaN( va ) && Double.isNaN( vb ) )
					++diff.nanBoth;
				else if ( Double.isNaN( va ) )
					++diff.nanOnlyReference;
				else
					++diff.nanOnlyOther;

				continue;
			}

			final double d = Math.abs( va - vb );

			sumA += va;
			sumB += vb;
			sumAA += va * va;
			sumBB += vb * vb;
			sumAB += va * vb;
			sumAbs += d;

			diff.maxAbs = Math.max( diff.maxAbs, d );

			if ( d > onePercent )
				++diff.numAbove1Percent;

			++diff.n;
		}

		final double covariance = sumAB / diff.n - ( sumA / diff.n ) * ( sumB / diff.n );
		final double varA = sumAA / diff.n - ( sumA / diff.n ) * ( sumA / diff.n );
		final double varB = sumBB / diff.n - ( sumB / diff.n ) * ( sumB / diff.n );

		diff.correlation = covariance / Math.sqrt( varA * varB );
		diff.meanAbs = sumAbs / diff.n;

		return diff;
	}
}
