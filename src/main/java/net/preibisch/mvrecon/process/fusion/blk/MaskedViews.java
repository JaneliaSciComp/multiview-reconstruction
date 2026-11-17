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

import static net.imglib2.type.PrimitiveType.BYTE;
import static net.imglib2.util.Util.safeInt;

import java.util.Collection;

import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Interval;
import net.imglib2.algorithm.blocks.AbstractBlockSupplier;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.blocks.BlockInterval;
import net.imglib2.blocks.TempArray;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;

/**
 * What the fusion has to know about views with masks (a stored mask, a box set, or both; {@link ViewMasks}).
 * <p>
 * A fused pixel is taken from a view only where every source pixel that contributes to its interpolation is valid
 * in the mask of the view ({@link TransformedMask}). What that means per fusion type:
 * <ul>
 * <li>{@link FusionType#AVG}: the mask is a 0/1 weight;</li>
 * <li>{@link FusionType#MAX_INTENSITY}, {@link FusionType#LOWEST_VIEWID_WINS},
 * {@link FusionType#HIGHEST_VIEWID_WINS}: the mask is ANDed with the mask of the image box;</li>
 * <li>{@link FusionType#CLOSEST_PIXEL_WINS}, {@link FusionType#DEEPEST_INSIDE_WINS}: the view never wins where its
 * mask is 0;</li>
 * <li>{@link FusionType#AVG_BLEND}, {@link FusionType#AVG_BLEND_CONTENT}, {@link FusionType#AVG_CONTENT}: <b>not
 * available</b> for a fusion in which any view has a mask ({@link #refusal}). Blending towards the edge of an
 * arbitrary mask needs the distance to that edge and is not written yet, and there is no hard step as a
 * replacement; the content-based weights are computed from the image without its mask.</li>
 * </ul>
 * Blending is the default of the fusion dialog and of "display fused": for views with masks they fall back to the
 * plain average with a message ({@link #dialogDefault}); asking for a type that is not available is an error.
 * Sheared views without a mask are not affected by any of this.
 * <p>
 * The per-view interface of the fusion ({@link BlkViews}, {@link ViewRegion}) follows the same rules: the region of
 * a view with a mask has the mask as a 0/1 weight and no blending weight ({@link #noBlending}).
 */
public class MaskedViews
{
	/**
	 * why a view with a mask has no blending weight in the per-view interface of the fusion
	 * ({@link BlkViews#blending(ViewRegion, float[], float[])})
	 */
	public static final String noBlending = "A view with a mask has no blending weight yet: blending towards the edge of a mask is not written, and a mask is not "
			+ "applied as a hard step inside a blended weight. Views with masks can be averaged without blending (the mask as a 0/1 weight), or their masks "
			+ "have to be removed.";

	/**
	 * @param masks - the masks of a dataset, may be null
	 * @param views - the views of a fusion
	 * @return whether any of the views has a mask
	 */
	public static boolean anyMask( final ViewMasks masks, final Collection< ? extends ViewId > views )
	{
		return masks != null && masks.anyMask( views );
	}

	/**
	 * Whether a fusion type can be used for a fusion in which a view has a mask.
	 *
	 * @param fusionType - how the views are combined
	 * @return null if the fusion type can be used with masks, otherwise the reason why it cannot
	 */
	public static String refusal( final FusionType fusionType )
	{
		if ( fusionType == FusionType.AVG_BLEND || fusionType == FusionType.AVG_BLEND_CONTENT )
			return "The fusion with blending (" + fusionType + ") is not available for views with masks yet: blending towards the edge of a mask is not written, "
					+ "and a mask is not applied as a hard step inside a blended image. Please choose another fusion type, e.g. the plain average (AVG).";

		if ( fusionType == FusionType.AVG_CONTENT )
			return "The content-based fusion (" + fusionType + ") is not available for views with masks yet: its weights are computed from the images without "
					+ "their masks. Please choose another fusion type, e.g. the plain average (AVG).";

		return null;
	}

	/**
	 * The fusion type that is used instead of one that is not available with masks.
	 *
	 * @param fusionType - how the views were to be combined
	 * @return the fusion type itself if it can be used with masks, otherwise {@link FusionType#AVG}
	 */
	public static FusionType fallback( final FusionType fusionType )
	{
		return refusal( fusionType ) == null ? fusionType : FusionType.AVG;
	}

	/**
	 * The fusion type that a dialog (or "display fused") starts from: its usual default, unless views with masks
	 * are selected and the default is not available for them; then the plain average.
	 *
	 * @param defaultType - the default fusion type
	 * @param anyMask - whether any of the selected views has a mask
	 * @return the fusion type to preselect or to use
	 */
	public static FusionType dialogDefault( final FusionType defaultType, final boolean anyMask )
	{
		return anyMask ? fallback( defaultType ) : defaultType;
	}

	/**
	 * @param wanted - the fusion type that is not available with masks
	 * @param used - the fusion type that is used instead
	 * @return what to log when a default is replaced
	 */
	public static String fallbackMessage( final FusionType wanted, final FusionType used )
	{
		return "Views with masks are selected: " + wanted + " is not available for them yet (blending towards the edge of a mask is not written), " + used + " is used instead.";
	}

	/**
	 * @param a - a mask of a view in the fused image (0 or 1)
	 * @param b - another mask of the view (0 or 1)
	 * @return 1 where both are 1
	 */
	static BlockSupplier< UnsignedByteType > and( final BlockSupplier< UnsignedByteType > a, final BlockSupplier< UnsignedByteType > b )
	{
		return new AndBlockSupplier( a, b );
	}

	/**
	 * @param values - a weight or a distance of a view in the fused image
	 * @param mask - a mask of the view (0 or 1)
	 * @param invalid - the value where the mask is 0: 0 for a weight (the view does not contribute),
	 * 		{@code Float.POSITIVE_INFINITY} for a distance (the view never wins)
	 * @return the values where the mask is 1, {@code invalid} elsewhere
	 */
	static BlockSupplier< FloatType > where( final BlockSupplier< FloatType > values, final BlockSupplier< UnsignedByteType > mask, final float invalid )
	{
		return new WhereBlockSupplier( values, mask, invalid );
	}

	private static class AndBlockSupplier extends AbstractBlockSupplier< UnsignedByteType >
	{
		private final BlockSupplier< UnsignedByteType > a, b;

		private final TempArray< byte[] > tempArray = TempArray.forPrimitiveType( BYTE );

		AndBlockSupplier( final BlockSupplier< UnsignedByteType > a, final BlockSupplier< UnsignedByteType > b )
		{
			this.a = a;
			this.b = b;
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			final int len = safeInt( Intervals.numElements( BlockInterval.asBlockInterval( interval ).size() ) );
			final byte[] valid = Cast.unchecked( dest );
			final byte[] tmp = tempArray.get( len );

			a.copy( interval, valid );
			b.copy( interval, tmp );

			for ( int x = 0; x < len; ++x )
				valid[ x ] &= tmp[ x ];
		}

		@Override
		public BlockSupplier< UnsignedByteType > independentCopy()
		{
			return new AndBlockSupplier( a.independentCopy(), b.independentCopy() );
		}

		@Override
		public int numDimensions()
		{
			return a.numDimensions();
		}

		@Override
		public UnsignedByteType getType()
		{
			return a.getType();
		}
	}

	private static class WhereBlockSupplier extends AbstractBlockSupplier< FloatType >
	{
		private final BlockSupplier< FloatType > values;

		private final BlockSupplier< UnsignedByteType > mask;

		private final float invalid;

		private final TempArray< byte[] > tempArray = TempArray.forPrimitiveType( BYTE );

		WhereBlockSupplier( final BlockSupplier< FloatType > values, final BlockSupplier< UnsignedByteType > mask, final float invalid )
		{
			this.values = values;
			this.mask = mask;
			this.invalid = invalid;
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			final int len = safeInt( Intervals.numElements( BlockInterval.asBlockInterval( interval ).size() ) );
			final float[] fdest = Cast.unchecked( dest );
			final byte[] tmp = tempArray.get( len );

			values.copy( interval, fdest );
			mask.copy( interval, tmp );

			for ( int x = 0; x < len; ++x )
				if ( tmp[ x ] == 0 )
					fdest[ x ] = invalid;
		}

		@Override
		public BlockSupplier< FloatType > independentCopy()
		{
			return new WhereBlockSupplier( values.independentCopy(), mask.independentCopy(), invalid );
		}

		@Override
		public int numDimensions()
		{
			return values.numDimensions();
		}

		@Override
		public FloatType getType()
		{
			return values.getType();
		}
	}
}
