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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessible;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskDefinition;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;

/**
 * The valid region of a view on the pixel grid of an image of it as it was opened: where its pixels may be used. It is
 * either everything ({@link #isEverything()}: a view without a mask, the code then keeps its path without a mask) or a
 * binary mask that is evaluated lazily, with fast answers for whole blocks ({@link #validity(Interval)}).
 *
 * <h2>Frames and conventions</h2>
 * <ul>
 * <li><b>The image as it was opened.</b> The valid region lives on the pixels of ONE opened image
 * ({@link #interval()}): a pyramid level of the view as the image loader serves it, possibly halved on the fly
 * afterwards ({@link DownsampleTools#openAndDownsampleDetailed}, {@link DownsampleTools.Opened}). It is not defined on
 * the full-resolution pixels of the view and not in world coordinates; every level and every on-the-fly downsampling
 * has its own valid region.</li>
 * <li><b>Per pixel.</b> A pixel is valid if it holds data of the view. For a sheared (stage-scanned) view, whose image
 * is the raw stack re-indexed into a zero-padded canvas, a canvas pixel is valid iff it holds a raw pixel: the exact
 * staircase footprint of that level, computed from the shear on the view setup, nothing is read from disk. (This is
 * the valid region for the detection. Code that interpolates between planes needs the footprint shrunk by the integer
 * shear, {@code ShearGeometry.Level.validRawBox()}.)</li>
 * <li><b>On-the-fly halving.</b> A pixel of a halved image is valid only if all pixels that were averaged into it are
 * valid (the centred 3-tap kernel of {@code LazyDownsample2x}: output p from the inputs 2p - 1, 2p, 2p + 1).</li>
 * <li><b>Beyond the image</b> the valid region continues the way the detections continue the image: mirrored, without
 * repeating the border pixel ({@code Views.extendMirrorSingle}). A pixel beyond the image is as valid as the pixel
 * of the image that is read for it. So a view that is valid everywhere is valid beyond its image as well, and the
 * padding of a canvas does not become data by being mirrored.</li>
 * <li><b>Values.</b> As an image ({@link #mask()}, {@link #asRandomAccessible()}) a valid pixel is 255 and an invalid
 * one 0, 8 bit unsigned.</li>
 * </ul>
 *
 * <p>
 * The masks of a dataset (stored masks and box sets, {@link ViewMasks}) are ANDed with the footprint by
 * {@link #of(BasicViewSetup, DownsampleTools.Opened, ViewMasks, ViewId)}; a dataset without masks is not affected.
 * </p>
 */
public abstract class ValidRegion extends BinaryMask
{
	private final FinalInterval interval;
	private final BinaryMask extended;

	/**
	 * @param interval - the interval of the opened image
	 */
	protected ValidRegion( final Interval interval )
	{
		this.interval = new FinalInterval( interval );
		this.extended = new Inside().mirrored( interval );
	}

	/**
	 * @param min - the first pixel of a block inside the image
	 * @param max - its last pixel
	 * @return whether all, none or some pixels of the block are valid, see {@link BlockValidity#validity(Interval)}
	 */
	protected abstract Validity validityInside( long[] min, long[] max );

	/**
	 * @param position - a pixel of the image
	 * @return whether it is valid
	 */
	protected abstract boolean isValidInside( long[] position );

	/**
	 * Reads pixels of the image, see {@link BinaryMask#read(long[], int[], long[], byte[])}; all of them are inside the
	 * image. The default asks pixel by pixel.
	 *
	 * @param min - the first pixel
	 * @param size - the number of pixels per dimension
	 * @param step - the distance between two pixels per dimension, null = 1
	 * @param target - is filled with 1 (valid) or 0 (invalid) in flat order
	 */
	protected void readInside( final long[] min, final int[] size, final long[] step, final byte[] target )
	{
		final int n = min.length;
		final int total = numElements( size );
		final long[] position = min.clone();
		final int[] i = new int[ n ];

		for ( int index = 0; index < total; ++index )
		{
			target[ index ] = isValidInside( position ) ? ( byte ) 1 : 0;

			for ( int d = 0; d < n; ++d )
			{
				if ( ++i[ d ] < size[ d ] )
				{
					position[ d ] += step == null ? 1 : step[ d ];
					break;
				}

				i[ d ] = 0;
				position[ d ] = min[ d ];
			}
		}
	}

	/** @return the interval of the opened image this valid region belongs to */
	public Interval interval()
	{
		return interval;
	}

	/**
	 * @return whether every pixel is valid, i.e. the view has no mask: callers keep the code path without a mask
	 */
	public boolean isEverything()
	{
		return false;
	}

	/**
	 * Boxes that together hold all valid pixels of the image, as tight as the valid region allows: for a sheared view
	 * slabs of planes, each with the bounding box of the data of its planes.
	 *
	 * @param maxPlanes - the largest number of planes (last dimension) of a box
	 * @return the boxes, in the order of their planes; they do not overlap, and a slab without a valid pixel has none
	 */
	public List< Interval > cover( final int maxPlanes )
	{
		final List< Interval > boxes = new ArrayList<>();
		boxes.add( interval );

		return boxes;
	}

	/**
	 * @return the mask of the opened image: {@value BinaryMask#VALID} where it is valid and {@value BinaryMask#INVALID}
	 * 		where it is not, computed when it is read
	 */
	public RandomAccessibleInterval< UnsignedByteType > mask()
	{
		return Views.interval( asRandomAccessible(), interval );
	}

	@Override
	public int numDimensions()
	{
		return interval.numDimensions();
	}

	@Override
	public Validity validity( final Interval block )
	{
		return extended.validity( block );
	}

	@Override
	public boolean isValid( final long[] position )
	{
		return extended.isValid( position );
	}

	@Override
	public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
	{
		extended.read( min, size, step, target );
	}

	/**
	 * The valid region inside the image, which {@link BinaryMask#mirrored(Interval)} continues beyond it.
	 */
	private final class Inside extends BinaryMask
	{
		@Override
		public int numDimensions()
		{
			return interval.numDimensions();
		}

		@Override
		public Validity validity( final Interval block )
		{
			return validityInside( block.minAsLongArray(), block.maxAsLongArray() );
		}

		@Override
		public boolean isValid( final long[] position )
		{
			return isValidInside( position );
		}

		@Override
		public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
		{
			readInside( min, size, step, target );
		}
	}

	/**
	 * @param interval - the interval of an opened image
	 * @return the valid region of a view without a mask: every pixel is valid
	 */
	public static ValidRegion everything( final Interval interval )
	{
		return new Everything( interval );
	}

	/**
	 * The valid region of a view on an image of it that {@link DownsampleTools#openAndDownsampleDetailed} opened.
	 *
	 * @param setup - the view setup of the view (its shear)
	 * @param opened - the opened image and how it came about
	 * @return the valid region of the view on that image; {@link #isEverything()} for a view without a mask (today: a
	 * 		view that is not sheared, or a level of a sheared view whose canvas has no padding: its integer shear is 0)
	 * @throws IllegalStateException if the view is sheared and the image of the level is not the canvas of its shear
	 */
	public static ValidRegion of( final BasicViewSetup setup, final DownsampleTools.Opened opened )
	{
		final Interval image = new FinalInterval( opened.img );
		final ShearGeometry.Level level = shearLevel( setup, opened.levelFactors, opened.levelSize );

		if ( level == null )
			return everything( image );

		// the canvas is the raw level itself (no integer shear, or a single plane): no padding
		if ( level.isIdentity() || opened.levelSize[ 2 ] == 1 )
			return everything( image );

		return new ShearValidRegion( level, opened.halvings, image );
	}

	/**
	 * The geometry of the pyramid level of a sheared view that an image was read at.
	 *
	 * @param setup - the view setup of the view (its shear)
	 * @param levelFactors - the downsampling factors of the level
	 * @param levelSize - the size of the image of the level as the image loader serves it: the canvas
	 * @return the geometry of the level, null if the view is not sheared
	 * @throws IllegalStateException if the view is sheared and the image of the level is not the canvas of its shear
	 */
	static ShearGeometry.Level shearLevel( final BasicViewSetup setup, final double[] levelFactors, final long[] levelSize )
	{
		final Shear shear = Shear.of( setup );

		if ( shear == null )
			return null;

		final ShearGeometry geometry = shear.geometry();

		// the size of the raw level follows from the canvas the loader serves and the integer shear of the level
		final long[] integerShear = geometry.level( levelFactors, levelSize ).integerShear();
		final long[] rawLevelSize = levelSize.clone();

		for ( int d = 0; d < 2; ++d )
			rawLevelSize[ d ] -= Math.abs( integerShear[ d ] ) * ( levelSize[ 2 ] - 1 );

		// it has to be the raw size divided by the factors (image loaders round up or down)
		final long[] rawSize = geometry.rawSize();

		for ( int d = 0; d < 3; ++d )
			if ( rawLevelSize[ d ] < 1 || Math.abs( rawLevelSize[ d ] - rawSize[ d ] / levelFactors[ d ] ) >= 1.0 )
				throw new IllegalStateException( "The image of view setup " + setup.getId() + " at the downsampling " + Arrays.toString( levelFactors ) + " " + Arrays.toString( levelSize ) +
						" is not the canvas of its shear (" + geometry + "). Is the view served by the image loader for sheared views?" );

		return geometry.level( levelFactors, rawLevelSize );
	}

	/**
	 * The valid region of a view of a dataset with masks on an image of it that
	 * {@link DownsampleTools#openAndDownsampleDetailed} opened: where the view has data (the footprint of a sheared
	 * view, {@link #of(BasicViewSetup, DownsampleTools.Opened)}) AND where its mask is valid (its stored mask and
	 * its box set, {@link ViewMaskRegion}). A pixel of the opened image is valid only if every pixel of the stored
	 * image that was averaged into it is valid.
	 *
	 * @param setup - the view setup of the view (its shear, the size of its stored image)
	 * @param opened - the opened image and how it came about
	 * @param masks - the masks of the dataset ({@code SpimData2.getViewMasks()}), null for none
	 * @param view - the view (timepoint and view setup): masks are assigned per view
	 * @return the valid region of the view on that image; for a view without a mask exactly what
	 * 		{@link #of(BasicViewSetup, DownsampleTools.Opened)} returns
	 * @throws IllegalStateException if the view is sheared and the image is not its canvas, if the data of its
	 * 		stored mask is gone, or if the stored mask does not fit the view (the message names the view)
	 */
	public static ValidRegion of( final BasicViewSetup setup, final DownsampleTools.Opened opened, final ViewMasks masks, final ViewId view )
	{
		final ValidRegion footprint = of( setup, opened );

		if ( masks == null || view == null || !masks.hasMask( view ) )
			return footprint;

		final Interval image = new FinalInterval( opened.img );
		final BinaryMask mask = ViewMaskRegion.of( masks, view, setup, opened.levelFactors, opened.levelSize, opened.halvings, image );

		return mask == null ? footprint : new Masked( image, footprint, mask );
	}

	/**
	 * The valid region of a view of a dataset with masks on an image of it, see
	 * {@link #of(BasicViewSetup, DownsampleTools.Opened, ViewMasks, ViewId)}.
	 *
	 * @param vd - the view
	 * @param opened - the opened image and how it came about
	 * @param masks - the masks of the dataset ({@code SpimData2.getViewMasks()}), null for none
	 * @return the valid region of the view on that image: its footprint AND its mask
	 */
	public static ValidRegion of( final BasicViewDescription< ? > vd, final DownsampleTools.Opened opened, final ViewMasks masks )
	{
		return of( vd.getViewSetup(), opened, masks, vd );
	}

	/**
	 * The valid region of a view on an image of it that {@link DownsampleTools#openAndDownsampleDetailed} opened.
	 *
	 * @param vd - the view
	 * @param opened - the opened image and how it came about
	 * @return the valid region of the view on that image, see {@link #of(BasicViewSetup, DownsampleTools.Opened)}
	 */
	public static ValidRegion of( final BasicViewDescription< ? > vd, final DownsampleTools.Opened opened )
	{
		return of( vd.getViewSetup(), opened );
	}

	/**
	 * For the log: why a view is not valid everywhere.
	 *
	 * @param vd - a view
	 * @param masks - the masks of the dataset, null for none
	 * @return that the view is sheared, what its mask is, or both
	 */
	public static String describe( final BasicViewDescription< ? > vd, final ViewMasks masks )
	{
		final String sheared = "a sheared view: the footprint of the raw stack in the image";
		final MaskDefinition definition = masks == null ? null : masks.get( vd );

		if ( definition == null )
			return sheared;

		return ( Shear.isSheared( vd.getViewSetup() ) ? sheared + "; " : "" ) + "its mask: " + definition;
	}

	/**
	 * The mask to hand to a detection for a valid region.
	 *
	 * @param valid - the valid region of the opened image
	 * @return null if every pixel is valid (the detection without a mask), otherwise the mask on the whole pixel grid
	 * 		({@link #asRandomAccessible()})
	 */
	public static RandomAccessible< UnsignedByteType > detectionMask( final ValidRegion valid )
	{
		return valid == null || valid.isEverything() ? null : valid.asRandomAccessible();
	}

	/**
	 * The image loader to read the pixel VALUES of a view from when their positions do not matter (an intensity range
	 * from the coarsest level, a histogram): for a sheared view the loader of the raw stacks below the loader that
	 * serves the canvas, which has the same values without the zero padding. Otherwise the loader itself.
	 *
	 * @param imgLoader - the image loader of the dataset
	 * @param view - the view
	 * @return the image loader to read the values of the view from
	 */
	public static ImgLoader valuesLoader( final ImgLoader imgLoader, final ViewId view )
	{
		if ( imgLoader instanceof ShearViewerImgLoader )
		{
			final ShearViewerImgLoader loader = ( ShearViewerImgLoader ) imgLoader;

			// the loader of the raw stacks is a multi-resolution image loader as well (the wrapper refuses anything else)
			if ( loader.getSetupImgLoader( view.getViewSetupId() ).isSheared() && loader.getUnderlyingImgLoader() instanceof ImgLoader )
				return ( ImgLoader ) loader.getUnderlyingImgLoader();
		}

		return imgLoader;
	}

	/**
	 * The footprint of a view AND its mask.
	 */
	private static final class Masked extends ValidRegion
	{
		private final ValidRegion footprint;
		private final BinaryMask mask;

		/**
		 * @param image - the interval of the opened image
		 * @param footprint - where the view has data on that image
		 * @param mask - the mask of the view on that image
		 */
		Masked( final Interval image, final ValidRegion footprint, final BinaryMask mask )
		{
			super( image );

			this.footprint = footprint;
			this.mask = mask;
		}

		@Override
		public List< Interval > cover( final int maxPlanes )
		{
			return footprint.cover( maxPlanes );
		}

		@Override
		protected Validity validityInside( final long[] min, final long[] max )
		{
			final Validity data = footprint.isEverything() ? Validity.ALL_VALID : footprint.validityInside( min, max );

			if ( data == Validity.ALL_INVALID )
				return Validity.ALL_INVALID;

			final Validity valid = mask.validity( new FinalInterval( min, max ) );

			if ( valid == Validity.ALL_INVALID )
				return Validity.ALL_INVALID;

			return data == Validity.ALL_VALID && valid == Validity.ALL_VALID ? Validity.ALL_VALID : Validity.MIXED;
		}

		@Override
		protected boolean isValidInside( final long[] position )
		{
			return ( footprint.isEverything() || footprint.isValidInside( position ) ) && mask.isValid( position );
		}

		@Override
		protected void readInside( final long[] min, final int[] size, final long[] step, final byte[] target )
		{
			final int total = numElements( size );

			if ( footprint.isEverything() )
			{
				mask.read( min, size, step, target );
				return;
			}

			footprint.readInside( min, size, step, target );

			boolean any = false;

			for ( int i = 0; i < total && !any; ++i )
				any = target[ i ] != 0;

			if ( !any )
				return;

			final byte[] valid = new byte[ total ];
			mask.read( min, size, step, valid );

			for ( int i = 0; i < total; ++i )
				target[ i ] &= valid[ i ];
		}
	}

	/**
	 * Every pixel is valid.
	 */
	private static final class Everything extends ValidRegion
	{
		Everything( final Interval interval )
		{
			super( interval );
		}

		@Override
		public boolean isEverything()
		{
			return true;
		}

		@Override
		public Validity validity( final Interval block )
		{
			return Validity.ALL_VALID;
		}

		@Override
		public boolean isValid( final long[] position )
		{
			return true;
		}

		@Override
		public void read( final long[] min, final int[] size, final long[] step, final byte[] target )
		{
			Arrays.fill( target, 0, numElements( size ), ( byte ) 1 );
		}

		@Override
		protected Validity validityInside( final long[] min, final long[] max )
		{
			return Validity.ALL_VALID;
		}

		@Override
		protected boolean isValidInside( final long[] position )
		{
			return true;
		}
	}
}
