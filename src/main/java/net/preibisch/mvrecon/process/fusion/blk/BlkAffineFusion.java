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

import static net.imglib2.algorithm.blocks.transform.Transform.Interpolation.NEARESTNEIGHBOR;
import static net.imglib2.algorithm.blocks.transform.Transform.Interpolation.NLINEAR;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessible;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.blocks.ClampType;
import net.imglib2.algorithm.blocks.convert.Convert;
import net.imglib2.algorithm.blocks.transform.Transform;
import net.imglib2.algorithm.blocks.transform.Transform.Interpolation;
import net.imglib2.converter.Converter;
import net.imglib2.converter.RealUnsignedByteConverter;
import net.imglib2.converter.RealUnsignedShortConverter;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Util;
import net.imglib2.view.IntervalView;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.intensity.Coefficients;
import net.preibisch.mvrecon.process.fusion.intensity.FastLinearIntensityMap;
import net.preibisch.mvrecon.process.fusion.lazy.LazyFusionTools;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.ViewMaskRegion;

public class BlkAffineFusion
{
	/**
	 * TODO javadoc
	 * <p>
	 * Sheared (stage-scanned) views, whose images are padded with zeros, are fused from their valid region only, see
	 * {@link ShearedViews}; they can be mixed with other views, and every fusion type but the content-based ones
	 * (which are refused with an {@code IllegalArgumentException}) can be used. Intensity adjustments are applied to
	 * them as to other views: the coefficient field of a sheared view lies over its raw stack. If no view overlaps
	 * the {@code fusionInterval}, the result is an image without data (0 everywhere).
	 * <p>
	 * This method fuses without the masks of a dataset; {@link #init(Converter, BasicImgLoader, Collection, Map, Map,
	 * FusionType, double, Map, int, Map, ViewMasks, Interval, RealType, int[])} takes them.
	 *
	 * @param converter
	 * 		converts from FloatType to the output type. Maybe null,
	 * 		in which case a default converter (clamp to output type range) is used.
	 * @param imgloader
	 * 		the imgloader to fetch raw data
	 * @param viewIds
	 * 		which viewids to fuse
	 * @param viewRegistrations
	 * 		the registrations (must include anisotropy and downsampling if desired)
	 * @param viewDescriptions
	 * 		TODO
	 * @param fusionType
	 * 		how to combine pixels
	 * @param anisotropyFactor
	 * @param interpolationMethod
	 * 		1==linear, 0==nearest neighbor
	 * @param intensityAdjustments
	 * 		intensity adjustments, can be null
	 * @param fusionInterval
	 * 		TODO
	 * @param type
	 * 		instance of the output type
	 * @param blockSize
	 * 		TODO
	 * @param <T>
	 * 		output type
	 *
	 * @return
	 */
	public static < T extends RealType< T > & NativeType< T > > BlockSupplier< T > init(
			final Converter< FloatType, T > converter,
			final BasicImgLoader imgloader,
			final Collection< ? extends ViewId > viewIds,
			final Map< ViewId, ? extends AffineTransform3D > viewRegistrations,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions,
			final FusionType fusionType,
			final double anisotropyFactor, // can be Double.NAN, only for content-based fusion
			final int interpolationMethod,
			final Map< ViewId, Coefficients > intensityAdjustments,
			final Interval fusionInterval,
			final T type,
			final int[] blockSize )
	{
		return init( converter, imgloader, viewIds, viewRegistrations, viewDescriptions, fusionType, anisotropyFactor, null, interpolationMethod,
				intensityAdjustments, null,
				fusionInterval, type, blockSize );
	}

	public static < T extends RealType< T > & NativeType< T > > BlockSupplier< T > initWithIntensityCoefficients(
			final Converter< FloatType, T > converter,
			final BasicImgLoader imgloader,
			final Collection< ? extends ViewId > viewIds,
			final Map< ViewId, ? extends AffineTransform3D > viewRegistrations,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions,
			final FusionType fusionType,
			final double anisotropyFactor, // can be Double.NAN, only for content-based fusion
			final Map< Integer, Integer > fusionMap, // old setupId > new setupId for fusion order, only makes sense with FusionType.FIRST_LOW or FusionType.FIRST_HIGH
			final int interpolationMethod,
			final Map< ViewId, Coefficients > intensityAdjustments,
			final Interval fusionInterval,
			final T type,
			final int[] blockSize )
	{
		return init( converter, imgloader, viewIds, viewRegistrations, viewDescriptions, fusionType, anisotropyFactor, fusionMap, interpolationMethod,
				intensityAdjustments, null,
				fusionInterval, type, blockSize );
	}

	/**
	 * The fusion of views of a dataset that may have masks ({@link ViewMasks}: stored masks and box sets, one mask
	 * per view), otherwise as the other {@code init} methods: without masks ({@code masks} null, or no view of
	 * {@code viewIds} has one) the result is the same, bit for bit.
	 * <p>
	 * <b>What a mask does.</b> A fused pixel is taken from a view only where every source pixel that contributes to
	 * its interpolation is valid in the mask of the view: with n-linear interpolation the 2 x 2 x 2 source pixels
	 * around the position, with nearest-neighbour interpolation the one that is sampled ({@link TransformedMask};
	 * the mask is looked up on the pyramid level the view is opened at, {@code ViewMaskRegion}). The mask of a view
	 * is ANDed with the mask of its image box (for a sheared view its valid raw box) and used per fusion type as
	 * {@link MaskedViews} says: a 0/1 weight for the average, the mask of the "tile wins" and maximum types, and a
	 * view never wins a pixel where its mask is 0. Intensity adjustments are applied as without masks; only for
	 * coefficients that were computed with masked bleaching ({@link Coefficients#maskedBleaching()}) the masks also
	 * say which voxels the earlier views have bleached, as they did in the matching.
	 * <p>
	 * <b>Refused</b> with an {@code IllegalArgumentException} if any view of {@code viewIds} has a mask:
	 * {@link FusionType#AVG_BLEND}, {@link FusionType#AVG_BLEND_CONTENT} and {@link FusionType#AVG_CONTENT}
	 * ({@link MaskedViews#refusal}); blending towards the edge of a mask is not written yet and no hard step is
	 * used instead.
	 *
	 * @param converter
	 * 		converts from FloatType to the output type. Maybe null,
	 * 		in which case a default converter (clamp to output type range) is used.
	 * @param imgloader
	 * 		the imgloader to fetch raw data
	 * @param viewIds
	 * 		which viewids to fuse
	 * @param viewRegistrations
	 * 		the registrations (must include anisotropy and downsampling if desired)
	 * @param viewDescriptions
	 * 		the descriptions of (at least) these views
	 * @param fusionType
	 * 		how to combine pixels
	 * @param anisotropyFactor
	 * 		can be Double.NaN, only for content-based fusion
	 * @param fusionMap
	 * 		old setupId to new setupId for the fusion order of the "tile wins" types, may be null
	 * @param interpolationMethod
	 * 		1==linear, 0==nearest neighbor
	 * @param intensityAdjustmentCoefficients
	 * 		intensity adjustments, can be null
	 * @param masks
	 * 		the masks of the dataset ({@code SpimData2.getViewMasks()}), can be null
	 * @param fusionInterval
	 * 		the interval to fuse, in the coordinates the registrations map to
	 * @param type
	 * 		instance of the output type
	 * @param blockSize
	 * 		not used
	 * @param <T>
	 * 		output type
	 *
	 * @return the fused image, as blocks that start at 0 at the min of the {@code fusionInterval}
	 * @throws IllegalStateException
	 * 		if the data of a stored mask is gone or a stored mask does not fit its view (the message names the view)
	 */
	public static < T extends RealType< T > & NativeType< T > > BlockSupplier< T > init(
			final Converter< FloatType, T > converter,
			final BasicImgLoader imgloader,
			final Collection< ? extends ViewId > viewIds,
			final Map< ViewId, ? extends AffineTransform3D > viewRegistrations,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions,
			final FusionType fusionType,
			final double anisotropyFactor, // can be Double.NAN, only for content-based fusion
			// TODO: replace with Comparator<Integer>
			final Map< Integer, Integer > fusionMap, // old setupId > new setupId for fusion order, only makes sense with FusionType.FIRST_LOW or FusionType.FIRST_HIGH
			final int interpolationMethod,
			final Map< ViewId, Coefficients > intensityAdjustmentCoefficients,
			final ViewMasks masks, // the masks of the dataset, can be null
			final Interval fusionInterval,
			final T type,
			final int[] blockSize )
	{
		// go through the views and check if they are all 2-dimensional
		final boolean is2d = is2d( viewIds, viewDescriptions );

		final HashMap< ViewId, Dimensions > viewDimensions = LazyFusionTools.assembleDimensions( viewIds, viewDescriptions );
		final Interpolation interpolation = ( interpolationMethod == 1 ) ? NLINEAR : NEARESTNEIGHBOR;

		// to be able to use the "lowest ViewId" wins strategy
		final List< ? extends ViewId > sortedViewIds = new ArrayList<>( viewIds );

		if ( fusionMap == null || fusionMap.size() == 0 )
			Collections.sort( sortedViewIds );
		else
			Collections.sort( sortedViewIds, (c1,c2) -> Integer.compare( fusionMap.get( c1.getViewSetupId() ), fusionMap.get( c2.getViewSetupId() ) ) );

		// sheared views: their images (canvases) are padded with zeros, see ShearedViews
		if ( ShearedViews.anySheared( viewIds, viewDescriptions ) )
		{
			final String refused = ShearedViews.refusal( fusionType );

			if ( refused != null )
				throw new IllegalArgumentException( refused );

			if ( fusionType == FusionType.CLOSEST_PIXEL_WINS )
				ShearedViews.warnOnce( ShearedViews.closestPixelWinsWarning );
		}

		// views with masks (stored masks, box sets): no blending towards the edge of a mask yet, see MaskedViews
		if ( MaskedViews.anyMask( masks, viewIds ) )
		{
			final String refused = MaskedViews.refusal( fusionType );

			if ( refused != null )
				throw new IllegalArgumentException( refused );
		}

		// Which views to process (use un-altered bounding box and registrations).
		// Final filtering happens per Cell.
		// Here we just pre-filter everything outside the fusionInterval.
		// A view is asked where its extent is: for a sheared view the raw box in the canvas, a
		// parallelepiped, not the box of the canvas, so that it is not opened where it has no data.
		final List< ? extends ViewId > overlappingViewIds =
				overlap( sortedViewIds, viewRegistrations, viewDescriptions, is2d ).filter( fusionInterval ).getViewIds();

		// the views that are fused: those of overlappingViewIds that have data that can be used
		final List< ViewId > fusedViewIds = new ArrayList<>( overlappingViewIds.size() );

		final List< BlockSupplier< FloatType > > images = new ArrayList<>( overlappingViewIds.size() );
		final List< BlockSupplier< FloatType > > weights = new ArrayList<>( overlappingViewIds.size() );
		final List< BlockSupplier< UnsignedByteType > > viewMasks = new ArrayList<>( overlappingViewIds.size() );

		for ( final ViewId viewId : overlappingViewIds )
		{
			final AffineTransform3D model = viewRegistrations.get( viewId ).copy();

			// this modifies the model so it maps from a smaller image to the global coordinate space,
			// which applies for the image itself as well as the weights since they also use the smaller
			// input image as reference
			final double[] usedDownsampleFactors = new double[ 3 ];
			RandomAccessibleInterval inputImg = DownsampleTools.openDownsampled( imgloader, viewId, model, usedDownsampleFactors );

			final AffineTransform3D transform = concatenateBoundingBoxOffset( model, fusionInterval );

			// Where the view has data that may be used, as a box and the transformation of its coordinates
			// to the fused image: mask, blending and distance are evaluated on it. It is the image itself,
			// except for a sheared view: its image is the canvas of the opened pyramid level (which is what
			// is interpolated), its data the raw box of that level, and its valid region the raw box without
			// a border of the integer shear of that level, so that no padding is ever interpolated.
			final ShearGeometry.Level shearLevel = ShearedViews.level( viewDescriptions.get( viewId ).getViewSetup(), usedDownsampleFactors, inputImg );
			final Interval box;
			final AffineTransform3D boxTransform;

			if ( shearLevel == null )
			{
				box = inputImg;
				boxTransform = transform;
			}
			else
			{
				if ( !ShearedViews.hasValidRegion( shearLevel ) )
				{
					IOFunctions.println( "WARNING: the sheared view " + Group.pvid( viewId ) + " is left out of the fusion, it has no valid region at the downsampling "
							+ Util.printCoordinates( usedDownsampleFactors ) + " (" + shearLevel + "): it is not wider than twice its integer shear." );
					continue;
				}

				box = shearLevel.validRawBox();
				boxTransform = ShearedViews.rawToTarget( shearLevel, inputImg, transform );
			}

			fusedViewIds.add( viewId );

			// The mask of the view (stored mask AND box set), if it has one: 1 where every source pixel of the
			// interpolation of a fused pixel is valid. It lives on the pixels of the opened image (for a sheared
			// view the canvas of the level, onto which the mask of the raw stack is re-indexed as the image is) and
			// is transformed like the image; where the view has data at all is the box above.
			final BinaryMask pixelMask = masks == null ? null
					: ViewMaskRegion.of( masks, viewId, viewDescriptions.get( viewId ).getViewSetup(), usedDownsampleFactors, inputImg.dimensionsAsLongArray(), null, inputImg );
			final BlockSupplier< UnsignedByteType > viewMask = pixelMask == null ? null : TransformedMask.create( pixelMask, transform, interpolation );

			final Coefficients stored = intensityAdjustmentCoefficients == null ? null : intensityAdjustmentCoefficients.get( viewId );

			// coefficients matched on unbleached intensities apply to unbleached intensities (as the preview does it):
			// model maps the opened (downsampled) image to global. Which voxels the earlier views have bleached is
			// counted as the matching counted it: by the footprints of the views (for a sheared view its raw stack,
			// not its padded image), or only where the earlier views are valid (inside their masks), as stored
			// with the coefficients
			final Coefficients coefficients = stored == null || stored.bleachFactor() == 0 ? stored
					: stored.withBleaching( net.preibisch.mvrecon.process.fusion.intensity.Bleaching.of( viewId, model,
							stored.bleachFactor(), stored.maskedBleaching(), sortedViewIds, viewRegistrations, viewDescriptions, masks ) );

			// the coefficient field of a sheared view lies over the raw stack of the opened level, its image is
			// the canvas of that level: the coefficients are looked up with the offset of each plane (shearLevel)
			final BlockSupplier< FloatType > viewBlocks = transformedBlocks(
					Cast.unchecked( inputImg ),
					coefficients,
					shearLevel,
					transform, interpolation );
			images.add( viewBlocks );

			// instantiate blending if necessary
			final float[] blending = Util.getArrayFromValue( FusionTools.defaultBlendingRange, 3 );
			final float[] border = Util.getArrayFromValue( FusionTools.defaultBlendingBorder, 3 );

			// adjust both for z-scaling (anisotropy), downsampling, and registrations itself
			// (for a sheared view too from the transformation of its image, the canvas: the conversion reads
			// the transformation as a rigid one times a scaling, which the integer shear is not; the range
			// is then applied on the raw box, where the ramp starts at the border of the valid region)
			FusionTools.adjustBlending( viewDimensions.get( viewId ), Group.pvid( viewId ), blending, border, model );

			if ( shearLevel != null )
				ShearedViews.limitBorder( shearLevel, border );

			// adjust content-based for downsampling
			final double[] sigma1 = Util.getArrayFromValue( ContentBased.defaultContentBasedSigma1, 3 );
			final double[] sigma2 = Util.getArrayFromValue( ContentBased.defaultContentBasedSigma2, 3 );
			FusionTools.adjustContentBased( viewDescriptions.get( viewId ), sigma1, sigma2, usedDownsampleFactors, anisotropyFactor );

			switch ( fusionType )
			{
			case AVG:
				// the mask of a view is a 0/1 weight
				weights.add( masked( Masking.create( box, border, boxTransform ), viewMask ).andThen( Convert.convert( new FloatType() ) ) );
				break;
			case AVG_BLEND:
				weights.add( Blending.create( box, border, blending, boxTransform ) );
				break;
			case MAX_INTENSITY:
			case LOWEST_VIEWID_WINS:
				viewMasks.add( masked( Masking.create( box, border, boxTransform ), viewMask ) );
				break;
			case HIGHEST_VIEWID_WINS:
				viewMasks.add( masked( Masking.create( box, border, boxTransform ), viewMask ) );
				break;
			case CLOSEST_PIXEL_WINS:
				// squared distance to the view center in fused coordinates; smallest distance wins
				// (a view never wins where its mask is 0: its distance is infinite there, as outside its box)
				weights.add( viewMask == null ? Distance.create( box, boxTransform ) : MaskedViews.where( Distance.create( box, boxTransform ), viewMask, Float.POSITIVE_INFINITY ) );
				break;
			case DEEPEST_INSIDE_WINS:
				// how deep inside its view a pixel is; among the views that are valid (mask) the deepest wins
				viewMasks.add( masked( Masking.create( box, border, boxTransform ), viewMask ) );
				weights.add( DeepestInsideWins.weight( box, border, boxTransform ) );
				break;
			case AVG_BLEND_CONTENT:
				final BlockSupplier< FloatType > cb1 = ContentBased.create( inputImg, sigma1, sigma2, ContentBased.defaultScale );

				final BlockSupplier< FloatType > cbTransformed1 =
						cb1.andThen( Transform.affine( transform, Interpolation.NLINEAR ) );

				final BlockSupplier<FloatType> blend =
						Blending.create( inputImg, border, blending, transform );

				weights.add( MultiplicativeCombiner.create( cbTransformed1, blend ));
				break;
			case AVG_CONTENT:
				final BlockSupplier< FloatType > cb2 = ContentBased.create( inputImg, sigma1, sigma2, ContentBased.defaultScale );

				final BlockSupplier< FloatType > cbTransformed2 =
						cb2.andThen( Transform.affine( transform, Interpolation.NLINEAR ) );

				final BlockSupplier<FloatType> avg =
						Masking.create( inputImg, border, transform ).andThen( Convert.convert( new FloatType() ) );

				weights.add( MultiplicativeCombiner.create( cbTransformed2, avg ));
				break;
			default:
				// should never happen
				throw new IllegalStateException();
			}
		}

		// no view has data in the fusionInterval (the combiners need at least one view)
		if ( fusedViewIds.isEmpty() )
			return convertToOutputType( new Zeros(), converter, type );

		// which of the fused views a block has to ask, relative to the fusionInterval
		final Overlap overlap = overlap( fusedViewIds, viewRegistrations, viewDescriptions, is2d )
				.offset( fusionInterval.minAsLongArray() );

		final BlockSupplier< FloatType > floatBlocks;
		switch ( fusionType )
		{
		case AVG:
		case AVG_CONTENT:
		case AVG_BLEND_CONTENT:
		case AVG_BLEND:
			floatBlocks = WeightedAverage.of( images, weights, overlap );
			break;
		case MAX_INTENSITY:
			floatBlocks = MaxIntensity.of( images, viewMasks, overlap );
			break;
		case LOWEST_VIEWID_WINS:
			floatBlocks = LowestViewIdWins.of( images, viewMasks, overlap );
			break;
		case HIGHEST_VIEWID_WINS:
			floatBlocks = HighestViewIdWins.of( images, viewMasks, overlap );
			break;
		case CLOSEST_PIXEL_WINS:
			floatBlocks = ClosestPixelWins.of( images, weights, overlap );
			break;
		case DEEPEST_INSIDE_WINS:
			floatBlocks = DeepestInsideWins.of( images, viewMasks, weights, overlap );
			break;
		default:
			// should never happen
			throw new IllegalStateException();
		}

		final BlockSupplier< T > blocks = convertToOutputType(
				floatBlocks,
				converter, type )
				.tile( 32 );

		System.out.println( Util.printInterval( new FinalInterval( fusionInterval.dimensionsAsLongArray() ) ) );

		return blocks;
		//return BlockAlgoUtils.cellImg( blocks, fusionInterval.dimensionsAsLongArray(), blockSize );
	}

	/**
	 * @param boxMask - where a view has data that may be used, in the fused image (0 or 1)
	 * @param viewMask - the mask of the view in the fused image (0 or 1), null for a view without a mask
	 * @return the mask of the box, ANDed with the mask of the view if it has one
	 */
	private static BlockSupplier< UnsignedByteType > masked( final BlockSupplier< UnsignedByteType > boxMask, final BlockSupplier< UnsignedByteType > viewMask )
	{
		return viewMask == null ? boxMask : MaskedViews.and( boxMask, viewMask );
	}

	/**
	 * Which views a block has to ask, in the (un-altered) coordinates the registrations map to: those whose bounding
	 * box, expanded by {@link LazyFusionTools#defaultAffineExpansion}, it intersects. The bounding box of a view is the
	 * one of its extent ({@link LazyFusionTools#viewBounds}); a sheared view, whose extent is a parallelepiped in an
	 * image that is padded with zeros, is only asked by the blocks that intersect that extent
	 * ({@link LazyFusionTools#viewExtent}).
	 *
	 * @param viewIds
	 * 		the views in the order of the fusion
	 * @param viewRegistrations
	 * 		the registrations of the views
	 * @param viewDescriptions
	 * 		the descriptions of the views
	 * @param is2d
	 * 		whether all views are 2-dimensional (z is then not tested)
	 */
	static Overlap overlap(
			final List< ? extends ViewId > viewIds,
			final Map< ViewId, ? extends AffineTransform3D > viewRegistrations,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions,
			final boolean is2d )
	{
		return new Overlap(
				viewIds,
				LazyFusionTools.assembleBounds( viewIds, viewRegistrations, viewDescriptions, 0 ),
				LazyFusionTools.defaultAffineExpansion,
				is2d ? 2 : 3,
				LazyFusionTools.assembleExtents( viewIds, viewRegistrations, viewDescriptions ) );
	}

	protected static < T extends NativeType< T > > BlockSupplier< T > convertToOutputType(
			final BlockSupplier< FloatType > floatBlocks,
			final Converter< FloatType, T > converter,
			final T type )
	{
		if ( converter == null )
		{
			return floatBlocks.andThen( Convert.convert( type, ClampType.CLAMP ) );
		}
		else if ( converter instanceof RealUnsignedByteConverter )
		{
			final RealUnsignedByteConverter< ? > c = Cast.unchecked( converter );
			final double min = c.getMin();
			final double max = c.getMax();
			final float scale = ( float ) ( 255.0 / ( max - min ) );
			final float offset = ( float ) ( -min / ( max - min ) );
			return floatBlocks
					.andThen( LinearRange.linearRange( scale, offset ) )
					.andThen( Convert.convert( type, ClampType.CLAMP ) );
		}
		else if ( converter instanceof RealUnsignedShortConverter )
		{
			final RealUnsignedShortConverter< ? > c = Cast.unchecked( converter );
			final double min = c.getMin();
			final double max = c.getMax();
			final float scale = ( float ) ( 65535.0 / ( max - min ) );
			final float offset = ( float ) ( -min / ( max - min ) );
			return floatBlocks
					.andThen( LinearRange.linearRange( scale, offset ) )
					.andThen( Convert.convert( type, ClampType.CLAMP ) );
		}
		else
		{
			return floatBlocks.andThen( Convert.convert( type, () -> converter ) );
		}
	}

	private static < T extends NativeType< T > > BlockSupplier< FloatType > transformedBlocks(
			final RandomAccessibleInterval< T > inputImg,
			final Coefficients coefficients,
			final ShearGeometry.Level shearLevel, // the level inputImg is the canvas of, null for a view that is not sheared
			final AffineTransform3D transform,
			final Interpolation interpolation )
	{
		BlockSupplier< FloatType > blocks = BlockSupplier.of( extendInput( inputImg ) )
				.andThen( Convert.convert( new FloatType() ) );
		if ( coefficients != null )
			blocks = blocks.andThen( FastLinearIntensityMap.linearIntensityMap( coefficients, inputImg, shearLevel ) );
		return blocks.andThen( Transform.affine( transform, interpolation ) );
	}

	protected static < T extends NativeType< T > > RandomAccessible< T > extendInput(
			final RandomAccessible< T > input )
	{
		if ( input instanceof IntervalView )
		{
			return extendInput( ( ( IntervalView< T > ) input ).getSource() );
		}
//		else if ( input instanceof MixedTransformView )
//		{
//			final MixedTransformView< T > view = ( MixedTransformView< T > ) input;
//			return new MixedTransformView<>( extendInput( view.getSource() ), view.getTransformToSource() );
//		}
		else if ( input instanceof RandomAccessibleInterval )
		{
			return Views.extendBorder( ( RandomAccessibleInterval< T > ) input );
		}
		else
		{
			// must already be extended then ...
			return input;
		}
	}

	private static AffineTransform3D concatenateBoundingBoxOffset(
			final AffineTransform3D transformFromSource,
			final Interval boundingBoxInTarget )
	{
		final AffineTransform3D t = new AffineTransform3D();
		t.setTranslation(
				-boundingBoxInTarget.min( 0 ),
				-boundingBoxInTarget.min( 1 ),
				-boundingBoxInTarget.min( 2 ) );
		t.concatenate( transformFromSource );
		return t;
	}

	public static boolean is2d( final Collection< ? extends ViewId > viewIds, final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions )
	{
		return viewIds.stream()
		.map( viewDescriptions::get )
		.map( BasicViewDescription::getViewSetup )
		.filter( BasicViewSetup::hasSize )
		.allMatch( vs -> vs.getSize().dimension( 2 ) == 1 );
	}

}
