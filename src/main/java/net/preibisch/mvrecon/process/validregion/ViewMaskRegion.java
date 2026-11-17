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
package net.preibisch.mvrecon.process.validregion;

import java.util.Arrays;

import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Interval;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskDefinition;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskStore;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;

/**
 * The mask of a view (its stored mask AND its box set, {@link ViewMasks}) on the pixel grid of an image of the view,
 * evaluated when it is asked.
 *
 * <h2>Frames</h2>
 * <ul>
 * <li><b>Where masks are defined:</b> on the pixels of the stored image of the view at full resolution (the raw
 * stack), a stored mask possibly at a downsampling of it.</li>
 * <li><b>Where this mask lives:</b> on the pixels of ONE image of the view as the image loader serves it: a pyramid
 * level, possibly halved on the fly afterwards. For a sheared view that image is the canvas of the level, and the
 * mask is re-indexed onto it exactly as the image is ({@link ShearedMask}).</li>
 * <li><b>The rule:</b> a pixel is valid only if every pixel of the stored image that was averaged into it is valid:
 * the pixels {@code [f * q, f * q + f - 1]} of a pixel q of a level with the factor f, and the pixels of the level
 * that an on-the-fly halving averaged ({@link Range1D}). A stored mask is looked up in its coarsest AND level that
 * is made of whole pixels of the image level (one voxel per pixel if the mask has the image's pyramid); a level
 * finer than the mask looks up the voxel that holds the pixel. A box set is rendered from box tests.</li>
 * <li><b>Beyond the image</b> the mask continues its border pixels (border extension, what the fusion does with the
 * image). It says nothing about where a sheared view has data: in the padding of a canvas it has the value of the
 * closest raw pixel of the plane. The footprint is ANDed by {@link ValidRegion#of(BasicViewSetup,
 * net.preibisch.mvrecon.process.downsampling.DownsampleTools.Opened, ViewMasks, ViewId)}, and by the fusion through
 * the valid raw box.</li>
 * </ul>
 *
 * <p>
 * Nothing is read when the mask is made but the metadata of a stored mask.
 * </p>
 */
public final class ViewMaskRegion
{
	private ViewMaskRegion() {}

	/**
	 * The mask of a view on a pyramid level of it, as the image loader serves the level (for a sheared view its
	 * canvas).
	 *
	 * @param masks - the masks of the dataset, may be null
	 * @param view - the view
	 * @param setup - its view setup (the size of the stored image, the shear)
	 * @param levelFactors - the downsampling factors (x, y, z) of the level, whole numbers
	 * @param levelSize - the size of the image of the level in pixels
	 * @return the mask on the pixels of the level, defined at every position; null if the view has no mask
	 * @throws IllegalStateException if the data of the stored mask is gone, the stored mask does not fit the stored
	 * 		image of the view, or the factors are not whole numbers; the message names the view
	 */
	public static BinaryMask onLevel( final ViewMasks masks, final ViewId view, final BasicViewSetup setup, final double[] levelFactors, final long[] levelSize )
	{
		return of( masks, view, setup, levelFactors, levelSize, null, null );
	}

	/**
	 * The mask of a view on an image of it: a pyramid level as the image loader serves it (for a sheared view its
	 * canvas), possibly halved on the fly afterwards.
	 *
	 * @param masks - the masks of the dataset, may be null
	 * @param view - the view
	 * @param setup - its view setup (the size of the stored image, the shear)
	 * @param levelFactors - the downsampling factors (x, y, z) of the pyramid level that was read, whole numbers
	 * @param levelSize - the size of the image of that level in pixels
	 * @param halvings - how often each dimension was halved on the fly after the level was read
	 * 		({@code DownsampleTools.Opened.halvings}); null for none
	 * @param image - the interval of the image (after the halvings); null for the image of the level with a min of 0
	 * @return the mask on the pixels of the image, defined at every position (border-extended beyond the image);
	 * 		null if the view has no mask
	 * @throws IllegalStateException if the data of the stored mask is gone, the stored mask does not fit the stored
	 * 		image of the view, or the factors are not whole numbers; the message names the view
	 */
	public static BinaryMask of(
			final ViewMasks masks,
			final ViewId view,
			final BasicViewSetup setup,
			final double[] levelFactors,
			final long[] levelSize,
			final int[] halvings,
			final Interval image )
	{
		final MaskDefinition definition = masks == null ? null : masks.get( view );

		if ( definition == null || definition.isEmpty() )
			return null;

		final String name = "view (timepoint " + view.getTimePointId() + ", setup " + view.getViewSetupId() + ")";

		final long[] f = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			f[ d ] = Math.round( levelFactors[ d ] );

			if ( f[ d ] < 1 || Math.abs( levelFactors[ d ] - f[ d ] ) > 1e-6 )
				throw new IllegalStateException( "The mask of " + name + " cannot be used at the downsampling " + Arrays.toString( levelFactors ) + ": masks need whole downsampling factors." );
		}

		// the raw level: for a sheared view the canvas without its padding
		final ShearGeometry.Level shear = ValidRegion.shearLevel( setup, levelFactors, levelSize );
		final long[] rawLevelSize = shear == null ? levelSize.clone() : shear.rawSize();

		// the stored image at full resolution
		final long[] rawSize = rawSize( setup, f, rawLevelSize );

		// per axis: a pixel of the raw level (any position: the border pixel beyond it) to its pixels of the stored image
		final Range1D[] toRaw = new Range1D[ 3 ];

		for ( int d = 0; d < 3; ++d )
			toRaw[ d ] = Range1D.clamp( 0, rawLevelSize[ d ] - 1 ).then( Range1D.blocks( f[ d ], rawSize[ d ] ) );

		// the opened image to the level it was read from
		final boolean sheared = shear != null && !shear.isIdentity() && levelSize[ 2 ] > 1;
		final Range1D[] toLevel = toLevel( levelSize, halvings, image );

		// for a view that is not sheared the raw level is the level: one mapping from the opened image to the stored image
		if ( !sheared && toLevel != null )
			for ( int d = 0; d < 3; ++d )
				toRaw[ d ] = toLevel[ d ].then( toRaw[ d ] );

		BinaryMask mask = null;

		if ( definition.hasBoxes() )
			mask = new BoxSetMask( definition.boxes(), toRaw );

		if ( definition.hasStored() )
			mask = AndMask.of( mask, stored( masks, definition.stored(), name, f, rawSize, toRaw ) );

		if ( sheared )
		{
			mask = new ShearedMask( mask, shear.canvasOffset(), shear.integerShear(), rawLevelSize[ 2 ] );

			if ( toLevel != null )
				mask = new FootprintMask( 3, mask, new int[] { 0, 1, 2 }, toLevel );
		}

		return mask;
	}

	/**
	 * @return per dimension the pixels of the level that a pixel of the opened image stands for (any position: the
	 * 		border pixel beyond the image); null if the opened image is the image of the level with a min of 0
	 */
	private static Range1D[] toLevel( final long[] levelSize, final int[] halvings, final Interval image )
	{
		boolean identity = true;

		for ( int d = 0; d < 3; ++d )
			identity &= ( halvings == null || halvings[ d ] == 0 ) && ( image == null || image.min( d ) == 0 );

		if ( identity )
			return null;

		final Range1D[] toLevel = new Range1D[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			final int k = halvings == null ? 0 : halvings[ d ];
			final long min = image == null ? 0 : image.min( d );
			final long size = image == null ? levelSize[ d ] >> k : image.dimension( d );

			toLevel[ d ] = Range1D.shift( -min ).then( Range1D.clamp( 0, Math.max( size, 1 ) - 1 ) ).then( Range1D.halved( k, levelSize[ d ] ) );
		}

		return toLevel;
	}

	/**
	 * @return the size of the stored image of a view at full resolution: the raw size of a sheared view, the size of
	 * 		the view setup of any other; for a view setup without a size the size of the level times its factors
	 */
	private static long[] rawSize( final BasicViewSetup setup, final long[] f, final long[] rawLevelSize )
	{
		final ShearGeometry geometry = ShearGeometry.of( setup );

		if ( geometry != null )
			return geometry.rawSize();

		if ( setup.hasSize() )
			return setup.getSize().dimensionsAsLongArray();

		final long[] size = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
			size[ d ] = rawLevelSize[ d ] * f[ d ];

		return size;
	}

	/** the stored mask on a grid whose pixels stand for the pixels {@code toRaw} of the stored image */
	private static BinaryMask stored( final ViewMasks masks, final StoredMask stored, final String view, final long[] f, final long[] rawSize, final Range1D[] toRaw )
	{
		final MaskStore.Levels levels;

		try
		{
			levels = masks.levels( stored );
		}
		catch ( final IllegalStateException e )
		{
			throw new IllegalStateException( "The mask '" + stored.name() + "' of " + view + " cannot be used, although the XML lists it. " + e.getMessage(), e );
		}

		if ( !stored.fits( levels.size( 0 ), rawSize ) )
			throw new IllegalStateException( "The " + stored + " of " + view + " has the size " + Arrays.toString( stored.plane().fromXYZ( levels.size( 0 ) ) ) + ". That does not fit the stored image of the view, "
					+ Arrays.toString( rawSize ) + " pixels (x, y, z), at the downsampling " + Arrays.toString( stored.downsampling() ) + " of the mask." );

		// the coarsest level of the mask that is made of whole pixels of the image level
		final int level = levels.levelFor( f );
		final long[] factors = levels.absoluteFactors( level );
		final long[] size = levels.size( level );

		final int[] axes = stored.plane().axes();
		final Range1D[] toVoxel = new Range1D[ axes.length ];

		for ( int j = 0; j < axes.length; ++j )
			toVoxel[ j ] = toRaw[ axes[ j ] ].then( Range1D.voxel( factors[ axes[ j ] ], size[ axes[ j ] ] ) );

		return new FootprintMask( 3, levels.level( level ), axes, toVoxel );
	}
}
