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
package net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear;

import java.lang.ref.WeakReference;
import java.util.HashMap;

import bdv.ViewerSetupImgLoader;
import bdv.util.volatiles.VolatileTypeMatcher;
import mpicbg.spim.data.generic.sequence.BasicMultiResolutionSetupImgLoader;
import mpicbg.spim.data.generic.sequence.BasicSetupImgLoader;
import mpicbg.spim.data.generic.sequence.ImgLoaderHint;
import mpicbg.spim.data.sequence.MultiResolutionSetupImgLoader;
import mpicbg.spim.data.sequence.SetupImgLoader;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.Dimensions;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.Volatile;
import net.imglib2.converter.Converters;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;

/**
 * The images of one view setup of an image loader of any kind, presented as what the loader of sheared views
 * ({@link ShearViewerImgLoader}) works on: a {@link ViewerSetupImgLoader} that is also a
 * {@link MultiResolutionSetupImgLoader}. The loader of sheared views puts it around every setup image loader that is not
 * both already (the setup loaders of N5, OME-Zarr and HDF5 are, and are used as they are): the loaders of raw files
 * (the Bio-Formats file-list loaders, the stack loaders), which have one image per view and nothing else.
 *
 * <ul>
 * <li><b>Levels.</b> One level, the image of the wrapped setup loader: resolutions {@code { { 1, 1, 1 } }}, the
 * identity as its level transform. If the wrapped setup loader has levels of its own (it is a
 * {@link BasicMultiResolutionSetupImgLoader}, e.g. the one of a multi-resolution flat-field correction), these.</li>
 * <li><b>Images</b> are handed out as the wrapped setup loader returns them, a new request each time.</li>
 * <li><b>Volatile images.</b> BigDataViewer asks for a volatile type and volatile images. If the wrapped setup loader
 * has them they are passed on; otherwise the volatile type is the one that belongs to the pixel type
 * ({@link VolatileTypeMatcher}) and the volatile image is a view of the image in which every pixel is valid: nothing
 * is loaded in the background, a pixel is read when it is looked at.</li>
 * <li><b>Size and voxel size</b> are asked from the wrapped setup loader if it can tell (it is a
 * {@link SetupImgLoader}) and are null otherwise.</li>
 * </ul>
 *
 * @param <T> - the pixel type
 * @param <V> - the volatile pixel type
 */
public class ShearBaseSetupImgLoader< T extends NativeType< T >, V extends Volatile< T > & NativeType< V > > implements ViewerSetupImgLoader< T, V >, MultiResolutionSetupImgLoader< T >
{
	private final BasicSetupImgLoader< T > base;

	/** the levels of a wrapped setup loader without levels of its own; null if it has them */
	private final double[][] mipmapResolutions;
	private final AffineTransform3D[] mipmapTransforms;

	private volatile boolean volatileTypeKnown = false;
	private V volatileType;

	/** the volatile images come from the wrapped setup loader (set with the volatile type) */
	private boolean volatileFromBase;

	/** images that are read only, by (timepoint, level): kept for as long as someone holds them */
	private final HashMap< Long, WeakReference< RandomAccessibleInterval< T > > > shared = new HashMap<>();

	/**
	 * @param base - the setup image loader to present as a viewer and multi-resolution setup image loader
	 */
	public ShearBaseSetupImgLoader( final BasicSetupImgLoader< T > base )
	{
		if ( base == null )
			throw new IllegalArgumentException( "A setup image loader is needed." );

		this.base = base;

		if ( base instanceof BasicMultiResolutionSetupImgLoader )
		{
			this.mipmapResolutions = null;
			this.mipmapTransforms = null;
		}
		else
		{
			this.mipmapResolutions = new double[][] { { 1, 1, 1 } };
			this.mipmapTransforms = new AffineTransform3D[] { new AffineTransform3D() };
		}
	}

	/** @return the setup image loader that is presented */
	public BasicSetupImgLoader< T > getBaseSetupImgLoader() { return base; }

	/** @return whether the levels are those of the wrapped setup loader; if not there is one level, its image */
	public boolean hasLevelsOfBase() { return mipmapResolutions == null; }

	private BasicMultiResolutionSetupImgLoader< T > multiResolutionBase()
	{
		return ( BasicMultiResolutionSetupImgLoader< T > ) base;
	}

	private void checkLevel( final int level )
	{
		if ( level != 0 )
			throw new IndexOutOfBoundsException( "The image loader " + base.getClass().getSimpleName() + " has one resolution level, level " + level + " was asked for." );
	}

	@Override
	public RandomAccessibleInterval< T > getImage( final int timepointId, final ImgLoaderHint... hints )
	{
		return base.getImage( timepointId, hints );
	}

	@Override
	public RandomAccessibleInterval< T > getImage( final int timepointId, final int level, final ImgLoaderHint... hints )
	{
		if ( mipmapResolutions == null )
			return multiResolutionBase().getImage( timepointId, level, hints );

		checkLevel( level );

		return base.getImage( timepointId, hints );
	}

	/**
	 * The image of a (timepoint, level) for reading only, the same instance for as long as someone holds it. A loader
	 * of raw files may read a whole stack for every request; the canvases of a sheared view (the plain and the
	 * volatile one, every request for them) and the volatile views all read from this one.
	 *
	 * @param timepointId - the timepoint
	 * @param level - the level
	 * @return the image, which must not be changed
	 */
	synchronized RandomAccessibleInterval< T > sharedImage( final int timepointId, final int level )
	{
		final long key = ( ( long ) timepointId << 32 ) | ( level & 0xffffffffL );
		final WeakReference< RandomAccessibleInterval< T > > ref = shared.get( key );

		RandomAccessibleInterval< T > img = ref == null ? null : ref.get();

		if ( img == null )
		{
			// entries whose image is gone
			shared.values().removeIf( r -> r.get() == null );

			img = getImage( timepointId, level );
			shared.put( key, new WeakReference<>( img ) );
		}

		return img;
	}

	@Override
	public T getImageType()
	{
		return base.getImageType();
	}

	private void initVolatileType()
	{
		if ( volatileTypeKnown )
			return;

		synchronized ( this )
		{
			if ( volatileTypeKnown )
				return;

			V type = null;
			boolean fromBase = false;

			if ( base instanceof ViewerSetupImgLoader )
			{
				type = Cast.unchecked( ( ( ViewerSetupImgLoader< ?, ? > ) base ).getVolatileImageType() );
				fromBase = type != null;
			}

			if ( type == null )
			{
				final Object imageType = base.getImageType();

				if ( imageType instanceof NativeType )
					type = Cast.unchecked( VolatileTypeMatcher.getVolatileTypeForType( Cast.unchecked( imageType ) ) );
			}

			volatileType = type;
			volatileFromBase = fromBase;
			volatileTypeKnown = true;
		}
	}

	/**
	 * @return the volatile type of the wrapped setup loader if it has one, otherwise the volatile type that belongs to
	 * 		its pixel type; null if there is none for that pixel type (BigDataViewer then shows the plain images only)
	 */
	@Override
	public V getVolatileImageType()
	{
		initVolatileType();

		return volatileType;
	}

	/**
	 * @return the volatile image of the wrapped setup loader if it has volatile images, otherwise a view of the image
	 * 		in which every pixel is valid
	 * @throws UnsupportedOperationException if there is no volatile type for the pixel type
	 */
	@Override
	public RandomAccessibleInterval< V > getVolatileImage( final int timepointId, final int level, final ImgLoaderHint... hints )
	{
		initVolatileType();

		if ( volatileFromBase )
			return Cast.unchecked( ( ( ViewerSetupImgLoader< ?, ? > ) base ).getVolatileImage( timepointId, level, hints ) );

		if ( volatileType == null )
			throw new UnsupportedOperationException( "There is no volatile type for images of type " + ( base.getImageType() == null ? "null" : base.getImageType().getClass().getSimpleName() ) + "." );

		if ( mipmapResolutions != null )
			checkLevel( level );

		return Converters.convert(
				sharedImage( timepointId, level ),
				( in, out ) -> {
					out.get().set( in );
					out.setValid( true );
				},
				volatileType.createVariable() );
	}

	@Override
	public RandomAccessibleInterval< FloatType > getFloatImage( final int timepointId, final boolean normalize, final ImgLoaderHint... hints )
	{
		// the conversion of the wrapped setup loader, if it has one
		if ( base instanceof SetupImgLoader )
			return ( ( SetupImgLoader< T > ) base ).getFloatImage( timepointId, normalize, hints );

		return MultiResolutionSetupImgLoader.super.getFloatImage( timepointId, normalize, hints );
	}

	@Override
	public RandomAccessibleInterval< FloatType > getFloatImage( final int timepointId, final int level, final boolean normalize, final ImgLoaderHint... hints )
	{
		if ( base instanceof MultiResolutionSetupImgLoader )
			return ( ( MultiResolutionSetupImgLoader< T > ) base ).getFloatImage( timepointId, level, normalize, hints );

		if ( mipmapResolutions != null )
		{
			checkLevel( level );

			if ( base instanceof SetupImgLoader )
				return ( ( SetupImgLoader< T > ) base ).getFloatImage( timepointId, normalize, hints );
		}

		return MultiResolutionSetupImgLoader.super.getFloatImage( timepointId, level, normalize, hints );
	}

	/**
	 * @return the size of the image as the wrapped setup loader reports it, null if it does not
	 */
	@Override
	public Dimensions getImageSize( final int timepointId )
	{
		return base instanceof SetupImgLoader ? ( ( SetupImgLoader< T > ) base ).getImageSize( timepointId ) : null;
	}

	/**
	 * @return the size of the image of a level as the wrapped setup loader reports it, null if it does not
	 */
	@Override
	public Dimensions getImageSize( final int timepointId, final int level )
	{
		if ( base instanceof MultiResolutionSetupImgLoader )
			return ( ( MultiResolutionSetupImgLoader< T > ) base ).getImageSize( timepointId, level );

		if ( mipmapResolutions != null )
			checkLevel( level );

		return level == 0 ? getImageSize( timepointId ) : null;
	}

	/**
	 * @return the voxel size as the wrapped setup loader reports it, null if it does not
	 */
	@Override
	public VoxelDimensions getVoxelSize( final int timepointId )
	{
		return base instanceof SetupImgLoader ? ( ( SetupImgLoader< T > ) base ).getVoxelSize( timepointId ) : null;
	}

	@Override
	public double[][] getMipmapResolutions()
	{
		return mipmapResolutions == null ? multiResolutionBase().getMipmapResolutions() : mipmapResolutions;
	}

	@Override
	public AffineTransform3D[] getMipmapTransforms()
	{
		return mipmapTransforms == null ? multiResolutionBase().getMipmapTransforms() : mipmapTransforms;
	}

	@Override
	public int numMipmapLevels()
	{
		return mipmapResolutions == null ? multiResolutionBase().numMipmapLevels() : 1;
	}
}
