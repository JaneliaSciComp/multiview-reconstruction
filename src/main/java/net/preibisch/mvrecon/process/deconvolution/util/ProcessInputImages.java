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
package net.preibisch.mvrecon.process.deconvolution.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import net.preibisch.mvrecon.process.fusion.intensity.Coefficients;
import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.blocks.convert.Convert;
import net.imglib2.blocks.PrimitiveBlocks;
import net.imglib2.img.ImgFactory;
import net.imglib2.img.cell.CellImgFactory;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.ConstantUtils;
import net.imglib2.util.Util;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.process.deconvolution.MultiViewDeconvolution;
import net.preibisch.mvrecon.process.deconvolution.normalization.NormalizingRandomAccessibleInterval;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.blk.BlkViews;
import net.preibisch.mvrecon.process.fusion.blk.MaskedViews;
import net.preibisch.mvrecon.process.fusion.blk.ViewRegion;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

/**
 * The input of the multi-view deconvolution, computed by the block-based fusion ({@link BlkViews}). A "virtual
 * view" of the deconvolution is a group of views of the dataset; for every group this class provides, in the
 * (downsampled) bounding box and starting at 0:
 * <ul>
 * <li>the <b>image</b>: the views of the group, transformed with linear interpolation and averaged with the
 * blending of the fusion as weights. A transformed view is at least {@link MultiViewDeconvolution#minValueImg}
 * inside its image and exactly {@link MultiViewDeconvolution#outsideValueImg} outside, so that the image of the
 * group is not 0 exactly where a view of the group has a weight: an intensity above 0 is how the deconvolution
 * tells that a virtual view has data at a pixel;</li>
 * <li>the <b>unnormalized weight</b>: the sum over the views of the group of the blending of the deconvolution,
 * which has its own range and border. That border can be negative; the weight then reaches beyond the images and
 * the outermost pixels of an image have a weight, so that the deconvolution uses all image data;</li>
 * <li>the <b>normalized weight</b> ({@link NormalizingRandomAccessibleInterval}), which the deconvolution uses: the
 * unnormalized weight, at most 1, divided by the sum of these over all virtual views where that sum exceeds 1;</li>
 * </ul>
 * and the (downsampled) registration of every view, which the PSFs are transformed with.
 * <p>
 * <b>Where a view has data</b> is asked from its region ({@link BlkViews#region}, {@link ViewRegion}), not from the
 * interval of its image. For an ordinary view that is its image. The image of a sheared (stage-scanned) view is
 * padded with zeros; such a view has data, and a weight, only in the valid region of the pyramid level it is opened
 * at (the raw stack without a border of the integer shear on the sheared axis, so that no padding is interpolated):
 * its image is exactly {@link MultiViewDeconvolution#outsideValueImg} in the padding and next to the slanted faces
 * of its data, and on a sheared axis its weights start at the faces of the valid region also for a negative border
 * (beyond them lies padding, not image data). The registration of a sheared view maps the pixels of its image (the
 * canvas) and carries the leftover shear, so a PSF that was extracted from that image is transformed with it like
 * the PSF of any other view.
 * <p>
 * <b>Views with masks are refused</b> ({@link #refusal}): masks (stored masks, box sets) are not supported in the
 * deconvolution yet. The weights of the views are blended ramps; blending towards the edge of a mask is not written,
 * and a mask is not cut into the weights as a hard step instead (the rule of the fusion). {@link #fuseGroups} throws
 * before anything is set up, the plugin asks {@link #refusal} before its dialog.
 * <p>
 * <b>How images and weights are held</b> (the choices of the dialog, {@link FusionTools.ImgDataType}). They are
 * computed in blocks of {@link MultiViewDeconvolution#cellDim} pixels when they are accessed:
 * <ul>
 * <li>virtual, what {@link #fuseGroups()} and {@link #normalizeWeights()} set up: the computed blocks of images
 * and unnormalized weights are kept only while memory allows (soft references): the garbage collector takes them
 * back whenever memory is needed, and they are computed again when they are accessed again. The normalized weights
 * are computed per pixel from the unnormalized ones at every access;</li>
 * <li>cached ({@link #cacheImages()}, {@link #cacheNormalizedWeights()}): the most recently used blocks, at most
 * {@link MultiViewDeconvolution#maxCacheSize} per image, are held in memory; a block beyond that number is dropped
 * and computed again when it is accessed again;</li>
 * <li>precomputed ({@link #copyImages()}, {@link #copyNormalizedWeights()}): the whole image is computed and
 * copied into memory up front.</li>
 * </ul>
 */
public class ProcessInputImages< V extends ViewId >
{
	final AbstractSpimData< ? > spimData;
	final ArrayList< Group< V > > groups;
	final Interval bb;
	Interval downsampledBB;
	final ExecutorService service;
	final double downsampling;
	final boolean useWeightsFusion, useWeightsDecon;
	final float blendingRangeFusion, blendingBorderFusion, blendingRangeDeconvolution, blendingBorderDeconvolution;

	final HashMap< Group< V >, BlockSupplier< FloatType > > imageBlocks, unnormalizedWeightBlocks;
	final HashMap< Group< V >, RandomAccessibleInterval< FloatType > > images;
	final HashMap< Group< V >, RandomAccessibleInterval< FloatType > > unnormalizedWeights, normalizedWeights;
	final HashMap< V, AffineTransform3D > models;
	final Map< ? extends ViewId, Coefficients > intensityAdjustments;

	/**
	 * @param spimData - the dataset
	 * @param groups - the virtual views of the deconvolution, each a group of views (views that are missing are removed)
	 * @param service - computes the copies ({@link #copyImages()}, ...)
	 * @param bb - the bounding box in global coordinates
	 * @param downsampling - the downsampling of the bounding box, {@code Double.NaN} for none
	 * @param useWeightsFusion - whether the views of a group are averaged with a blending; if not, the image of
	 * 		the group is the plain average of the views that have data at a pixel
	 * @param blendingRangeFusion - range of that blending in pixels of the (downsampled) bounding box
	 * @param blendingBorderFusion - border of that blending in pixels of the (downsampled) bounding box
	 * @param useWeightsDecon - whether the weight of a view is a blending; if not, every view has a weight of 1 everywhere
	 * @param blendingRangeDeconvolution - range of that blending in pixels of the (downsampled) bounding box
	 * @param blendingBorderDeconvolution - border of that blending in pixels of the (downsampled) bounding box, can be negative
	 * @param intensityAdjustments - the intensity adjustments of the views, or null
	 */
	public ProcessInputImages(
			final AbstractSpimData< ? > spimData,
			final Collection< Group< V > > groups,
			final ExecutorService service,
			final Interval bb,
			final double downsampling,
			final boolean useWeightsFusion,
			final float blendingRangeFusion,
			final float blendingBorderFusion,
			final boolean useWeightsDecon,
			final float blendingRangeDeconvolution,
			final float blendingBorderDeconvolution,
			final Map< ? extends ViewId, Coefficients > intensityAdjustments )
	{
		this.spimData = spimData;
		this.groups = SpimData2.filterGroupsForMissingViews( spimData, groups );
		this.service = service;
		this.bb = bb;
		this.downsampling = downsampling;
		this.useWeightsFusion = useWeightsFusion;
		this.blendingRangeFusion = blendingRangeFusion;
		this.blendingBorderFusion = blendingBorderFusion;
		this.useWeightsDecon = useWeightsDecon;
		this.blendingRangeDeconvolution = blendingRangeDeconvolution;
		this.blendingBorderDeconvolution = blendingBorderDeconvolution;
		this.intensityAdjustments = intensityAdjustments;

		this.imageBlocks = new HashMap<>();
		this.unnormalizedWeightBlocks = new HashMap<>();
		this.images = new HashMap<>();
		this.unnormalizedWeights = new HashMap<>();
		this.normalizedWeights = new HashMap<>();
		this.models = new HashMap<>();

		IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): Remaining groups: " + this.groups.size() );
	}

	public ProcessInputImages(
			final AbstractSpimData< ? > spimData,
			final Collection< Group< V > > groups,
			final ExecutorService service,
			final Interval bb,
			final double downsampling,
			final Map< ? extends ViewId, Coefficients > intensityAdjustments )
	{
		this(
				spimData, groups, service, bb, downsampling,
				true, FusionTools.defaultBlendingRange, FusionTools.defaultBlendingBorder,
				true, MultiViewDeconvolution.defaultBlendingRange, MultiViewDeconvolution.defaultBlendingBorder,
				intensityAdjustments );
	}

	public ProcessInputImages(
			final AbstractSpimData< ? > spimData,
			final Collection< Group< V > > groups,
			final ExecutorService service,
			final Interval bb,
			final Map< ? extends ViewId, Coefficients > intensityAdjustments )
	{
		this( spimData, groups, service, bb, Double.NaN, intensityAdjustments );
	}

	public ArrayList< Group< V > > getGroups() { return groups; }
	public Interval getBoundingBox() { return bb; }
	public Interval getDownsampledBoundingBox() { return downsampledBB; }
	public HashMap< V, AffineTransform3D > getDownsampledModels() { return models; }
	public HashMap< Group< V >, RandomAccessibleInterval< FloatType > > getImages() { return images; }
	public HashMap< Group< V >, RandomAccessibleInterval< FloatType > > getNormalizedWeights() { return normalizedWeights; }
	public HashMap< Group< V >, RandomAccessibleInterval< FloatType > > getUnnormalizedWeights() { return unnormalizedWeights; }

	/**
	 * Sets up the image and the unnormalized weight of every group (virtual, see the class description) and the
	 * downsampled registrations of the views. Nothing is computed yet.
	 */
	public void fuseGroups()
	{
		this.downsampledBB = fuseGroups(
				spimData,
				imageBlocks,
				unnormalizedWeightBlocks,
				models,
				groups,
				bb,
				downsampling,
				useWeightsFusion ? Util.getArrayFromValue( blendingRangeFusion, 3 ) : null,
				useWeightsFusion ? Util.getArrayFromValue( blendingBorderFusion, 3 ) : null,
				useWeightsDecon ? Util.getArrayFromValue( blendingRangeDeconvolution, 3 ) : null,
				useWeightsDecon ? Util.getArrayFromValue( blendingBorderDeconvolution, 3 ) : null,
				intensityAdjustments );

		final Interval interval = FusionTools.getFusedZeroMinInterval( downsampledBB );

		for ( final Group< V > group : groups )
		{
			images.put( group, BlkViews.cached( imageBlocks.get( group ), interval, MultiViewDeconvolution.cellDim ) );
			unnormalizedWeights.put( group, BlkViews.cached( unnormalizedWeightBlocks.get( group ), interval, MultiViewDeconvolution.cellDim ) );
		}
	}

	public void cacheImages( final int cellDim, final int maxCacheSize ) { cacheBlocks( groups, downsampledBB, cellDim, maxCacheSize, imageBlocks, images ); }
	public void cacheImages() { cacheImages( MultiViewDeconvolution.cellDim, MultiViewDeconvolution.maxCacheSize ); }

	public void copyImages( final ImgFactory< FloatType > imgFactory ) { copyRandomAccessibleInterval( groups, service, imgFactory, images ); }
	public void copyImages() { copyImages( new CellImgFactory<>( MultiViewDeconvolution.cellDim ) ); }

	public void cacheUnnormalizedWeights( final int cellDim, final int maxCacheSize ) { cacheBlocks( groups, downsampledBB, cellDim, maxCacheSize, unnormalizedWeightBlocks, unnormalizedWeights ); }
	public void cacheUnnormalizedWeights() { cacheUnnormalizedWeights( MultiViewDeconvolution.cellDim, MultiViewDeconvolution.maxCacheSize ); }

	public void copyUnnormalizedWeights( final ImgFactory< FloatType > imgFactory ) { copyRandomAccessibleInterval( groups, service, imgFactory, unnormalizedWeights ); }
	public void copyUnnormalizedWeights() { copyUnnormalizedWeights( new CellImgFactory<>( MultiViewDeconvolution.cellDim ) ); }

	public void cacheNormalizedWeights( final int cellDim, final int maxCacheSize ) { cacheRandomAccessibleInterval( groups, cellDim, maxCacheSize, normalizedWeights ); }
	public void cacheNormalizedWeights() { cacheNormalizedWeights( MultiViewDeconvolution.cellDim, MultiViewDeconvolution.maxCacheSize ); }

	public void copyNormalizedWeights( final ImgFactory< FloatType > imgFactory ) { copyRandomAccessibleInterval( groups, service, imgFactory, normalizedWeights ); }
	public void copyNormalizedWeights() { copyNormalizedWeights( new CellImgFactory<>( MultiViewDeconvolution.cellDim ) ); }

	public void normalizeWeights() { normalizeWeights( 1.0 ); }
	public void normalizeWeights( final double osemspeedup )
	{
		normalizeWeights(
				osemspeedup,
				MultiViewDeconvolution.additionalSmoothBlending,
				MultiViewDeconvolution.maxDiffRange,
				MultiViewDeconvolution.scalingRange );
	}

	/**
	 * Sets up the normalized weights (virtual, see the class description). They read the unnormalized weights as
	 * these are held when this is called.
	 */
	public void normalizeWeights(
			final double osemspeedup,
			final boolean additionalSmoothBlending,
			final float maxDiffRange,
			final float scalingRange )
	{
		normalizedWeights.putAll(
			normalizeWeights(
				unnormalizedWeights,
				groups,
				osemspeedup,
				additionalSmoothBlending,
				maxDiffRange,
				scalingRange ) );
	}

	public static < V extends ViewId > HashMap< Group< V >, RandomAccessibleInterval< FloatType > > normalizeWeights(
			final HashMap< Group< V >, RandomAccessibleInterval< FloatType > > unnormalizedWeights,
			final List< Group< V > > groups,
			final double osemspeedup,
			final boolean additionalSmoothBlending,
			final float maxDiffRange,
			final float scalingRange )
	{
		final HashMap< Group< V >, RandomAccessibleInterval< FloatType > > normalizedWeights = new HashMap<>();
		final ArrayList< RandomAccessibleInterval< FloatType > > originalWeights = new ArrayList<>();

		// ordered as in the group list
		for ( int i = 0; i < groups.size(); ++i )
			originalWeights.add( unnormalizedWeights.get( groups.get( i ) ) );

		// normalizes the weights (sum == 1) and applies osem-speedup if wanted
		for ( int i = 0; i < groups.size(); ++i )
		{
			final Group< V > group = groups.get( i );

			normalizedWeights.put( group,
				new NormalizingRandomAccessibleInterval< FloatType >(
					unnormalizedWeights.get( group ),
					i,
					originalWeights,
					osemspeedup,
					additionalSmoothBlending,
					maxDiffRange,
					scalingRange,
					new FloatType() ) );
		}

		return normalizedWeights;
	}

	/**
	 * Replaces the images of the groups by images that are computed in blocks, of which the most recently used
	 * ones are held in memory ({@link BlkViews#cachedBounded}).
	 *
	 * @param groups - the groups
	 * @param boundingBox - the (downsampled) bounding box of the images
	 * @param cellDim - the size of the blocks
	 * @param maxCacheSize - the number of blocks that are held per image
	 * @param blocks - what the image of each group is computed from, in the bounding box with its min at 0
	 * @param images - the images to replace (those of groups without blocks are left alone)
	 */
	private static < V extends ViewId > void cacheBlocks(
			final Collection< Group< V > > groups,
			final Interval boundingBox,
			final int cellDim,
			final int maxCacheSize,
			final HashMap< Group< V >, BlockSupplier< FloatType > > blocks,
			final HashMap< Group< V >, RandomAccessibleInterval< FloatType > > images )
	{
		for ( final Group< V > group : groups )
		{
			if ( !blocks.containsKey( group ) )
				continue;

			images.put( group, BlkViews.cachedBounded( blocks.get( group ), FusionTools.getFusedZeroMinInterval( boundingBox ), maxCacheSize, cellDim ) );
		}
	}

	public static < V extends ViewId > void cacheRandomAccessibleInterval(
			final Collection< Group< V > > groups,
			final int cellDim,
			final int maxCacheSize,
			final HashMap< Group< V >, RandomAccessibleInterval< FloatType > > images )
	{
		for ( final Group< V > group : groups )
		{
			if ( !images.containsKey( group ) )
				continue;

			images.put( group, FusionTools.cacheRandomAccessibleInterval( images.get( group ), maxCacheSize, new FloatType(), cellDim ) );
		}
	}

	public static < V extends ViewId > void copyRandomAccessibleInterval(
			final Collection< Group< V > > groups,
			final ExecutorService service,
			final ImgFactory< FloatType > factory,
			final HashMap< Group< V >, RandomAccessibleInterval< FloatType > > images )
	{
		for ( final Group< V > group : groups )
		{
			if ( !images.containsKey( group ) )
				continue;

			images.put( group, FusionTools.copyImg( images.get( group ), factory, new FloatType(), service ) );
		}
	}

	/**
	 * Whether views can be deconvolved. They cannot if any of them has a mask (a stored mask, a box set, or both):
	 * masks are not supported in the deconvolution yet. The weights of its views are blended ramps, blending
	 * towards the edge of a mask is not written, and a mask is not cut into the weights as a hard step instead (as
	 * the fusion refuses its blended types for views with masks, {@link MaskedViews#refusal}).
	 *
	 * @param spimData - the dataset
	 * @param viewIds - the views that are to be deconvolved
	 * @return null if these views can be deconvolved, otherwise the reason why they cannot
	 */
	public static String refusal( final AbstractSpimData< ? > spimData, final Collection< ? extends ViewId > viewIds )
	{
		final ViewMasks masks = ( spimData instanceof SpimData2 ) ? ( ( SpimData2 ) spimData ).getViewMasks() : null;

		if ( !MaskedViews.anyMask( masks, viewIds ) )
			return null;

		final ArrayList< ViewId > masked = new ArrayList<>();

		for ( final ViewId viewId : viewIds )
			if ( masks.hasMask( viewId ) )
				masked.add( viewId );

		return "Masks are not supported in the (multi-view) deconvolution yet: the weights of its views are blended, blending towards the edge of a mask is not "
				+ "written, and a mask is not applied as a hard step in the weights instead. " + masked.size() + " of the " + viewIds.size() + " selected views "
				+ "have a mask (the first one: " + Group.pvid( masked.get( 0 ) ) + "). To deconvolve these views, their masks would have to be removed "
				+ "(ViewSetup Explorer: Masks > Remove masks of selected views).";
	}

	/**
	 * Sets up, for every group, what its image and its unnormalized weight are computed from (see the class
	 * description): blocks in the coordinates of the (downsampled) bounding box, with its min at 0.
	 *
	 * @param spimData - the dataset
	 * @param tImgs - is filled with the image of every group
	 * @param tWeights - is filled with the unnormalized weight of every group
	 * @param models - is filled with the (downsampled) registration of every view
	 * @param groups - the virtual views
	 * @param boundingBox - the bounding box in global coordinates
	 * @param downsampling - the downsampling of the bounding box, {@code Double.NaN} for none
	 * @param blendingRangeFusion - range of the blending that the views of a group are averaged with, in pixels of
	 * 		the (downsampled) bounding box; null (or a null border) for the plain average of the views that have data
	 * @param blendingBorderFusion - its border
	 * @param blendingRangeDecon - range of the blending that is the weight of a view, in pixels of the
	 * 		(downsampled) bounding box; null (or a null border) for a weight of 1 everywhere
	 * @param blendingBorderDecon - its border, can be negative
	 * @param intensityAdjustments - the intensity adjustments of the views, or null
	 * @param <V> - the views
	 * @return the (downsampled) bounding box
	 * @throws IllegalArgumentException if a view of the groups has a mask ({@link #refusal}); nothing is set up then
	 */
	public static < V extends ViewId > Interval fuseGroups(
			final AbstractSpimData< ? > spimData,
			final HashMap< Group< V >, BlockSupplier< FloatType > > tImgs,
			final HashMap< Group< V >, BlockSupplier< FloatType > > tWeights,
			final HashMap< V, AffineTransform3D > models,
			final Collection< Group< V > > groups,
			final Interval boundingBox,
			final double downsampling,
			final float[] blendingRangeFusion,
			final float[] blendingBorderFusion,
			final float[] blendingRangeDecon,
			final float[] blendingBorderDecon,
			final Map< ? extends ViewId, Coefficients > intensityAdjustments )
	{
		// views with masks: not supported yet (no blending towards the edge of a mask, and no hard step instead)
		final ArrayList< ViewId > allViews = new ArrayList<>();

		for ( final Group< V > group : groups )
			allViews.addAll( group.getViews() );

		final String refused = refusal( spimData, allViews );

		if ( refused != null )
			throw new IllegalArgumentException( refused );

		int i = 0;

		// scale the bounding box if necessary
		final Interval bb;
		if ( !Double.isNaN( downsampling ) )
			bb = TransformVirtual.scaleBoundingBox( boundingBox, 1.0 / downsampling );
		else
			bb = boundingBox;

		for ( final Group< V > group : groups )
		{
			IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): Transforming group " + (++i) + " of " + groups.size() + " (group=" + group + ")" );

			final ArrayList< BlockSupplier< FloatType > > images = new ArrayList<>();
			final ArrayList< BlockSupplier< FloatType > > weightsFusion = new ArrayList<>();
			final ArrayList< BlockSupplier< FloatType > > weightsDecon = new ArrayList<>();
			final ArrayList< Interval > boundsFusion = new ArrayList<>();
			final ArrayList< Interval > boundsDecon = new ArrayList<>();

			for ( final V viewId : group.getViews() )
			{
				final BasicImgLoader imgloader = spimData.getSequenceDescription().getImgLoader();
				final ViewRegistration vr = spimData.getViewRegistrations().getViewRegistration( viewId );
				vr.updateModel();
				final AffineTransform3D model = vr.getModel().copy();

				// adjust the model for downsampling
				if ( !Double.isNaN( downsampling ) )
					TransformVirtual.scaleTransform( model, 1.0 / downsampling );

				// we need to add a copy here since below the model might be modified for downsampled opening
				models.put( viewId, model.copy() );

				// this modifies the model so it maps from a smaller image to the global coordinate space,
				// which applies for the image itself as well as the weights since they also use the smaller
				// input image as reference
				final double[] ds = new double[ 3 ];
				RandomAccessibleInterval inputImg = DownsampleTools.openDownsampled( imgloader, viewId, model, ds );

				System.out.println( "Used downsampling: " + Util.printCoordinates( ds ) );

				// from the pixels of the opened image to the bounding box, whose min is 0 for the deconvolution
				final AffineTransform3D transform = new AffineTransform3D();
				transform.setTranslation( -bb.min( 0 ), -bb.min( 1 ), -bb.min( 2 ) );
				transform.concatenate( model );

				// where the view has data that may be used: its image, or for a sheared view (whose image is padded
				// with zeros) the valid region of the opened level. Image, weights and bounds are taken from it.
				// (the image is interpolated linearly; views with masks were refused above)
				final ViewRegion region = BlkViews.region( spimData, viewId, ds, inputImg, transform, 1 );

				if ( intensityAdjustments != null && intensityAdjustments.containsKey( viewId ) )
					inputImg = region.correctIntensities( inputImg, intensityAdjustments.get( viewId ) );

				images.add( BlkViews.image( inputImg, transform, 1, MultiViewDeconvolution.minValueImg, MultiViewDeconvolution.outsideValueImg, region ) );

				if ( blendingRangeFusion != null && blendingBorderFusion != null )
				{
					// we need a different blending when virtually fusing the images since a negative
					// value would actually lead to artifacts there
					final float[] rangeFusion = blendingRangeFusion.clone();
					final float[] borderFusion = blendingBorderFusion.clone();

					// adjust both for z-scaling (anisotropy), downsampling, and registrations itself
					FusionTools.adjustBlending( spimData.getSequenceDescription().getViewDescriptions().get( viewId ), rangeFusion, borderFusion, model );

					weightsFusion.add( BlkViews.blending( region, borderFusion, rangeFusion ) );
					boundsFusion.add( BlkViews.bounds( region, borderFusion ) );
				}
				else
				{
					// the average of the views that have data
					weightsFusion.add( BlkViews.mask( region, null ).andThen( Convert.convert( new FloatType() ) ) );
					boundsFusion.add( BlkViews.bounds( region, null ) );
				}

				if ( blendingRangeDecon != null && blendingBorderDecon != null )
				{
					// however, to then run the deconvolution with this data, we want negative values
					// to maximize the usage of image data
					final float[] rangeDecon = blendingRangeDecon.clone();
					final float[] borderDecon = blendingBorderDecon.clone();

					// adjust both for z-scaling (anisotropy), downsampling, and registrations itself
					FusionTools.adjustBlending( spimData.getSequenceDescription().getViewDescriptions().get( viewId ), rangeDecon, borderDecon, model );

					// (a sheared view has no weight beyond its valid region on a sheared axis: there lies padding)
					weightsDecon.add( BlkViews.blending( region, borderDecon, rangeDecon ) );
					boundsDecon.add( BlkViews.bounds( region, borderDecon ) );
				}
			}

			// the fused image per group
			tImgs.put( group, BlkViews.weightedAverage( images, weightsFusion, boundsFusion ) );

			// the weights used for deconvolution per group: the sum over its views (without a blending 1 everywhere for each of them)
			if ( weightsDecon.isEmpty() )
				tWeights.put( group, BlockSupplier.of( ConstantUtils.constantRandomAccessible( new FloatType( group.getViews().size() ), bb.numDimensions() ), PrimitiveBlocks.OnFallback.ACCEPT ) );
			else
				tWeights.put( group, BlkViews.sum( weightsDecon, boundsDecon ) );
		}

		return bb;
	}
}
