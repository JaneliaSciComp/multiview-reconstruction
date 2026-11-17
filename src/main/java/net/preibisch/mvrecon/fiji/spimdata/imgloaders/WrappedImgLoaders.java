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
package net.preibisch.mvrecon.fiji.spimdata.imgloaders;

import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.flatfield.FlatfieldCorrectionWrappedImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.splitting.SplitImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.splitting.SplitMultiResolutionImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.splitting.SplitViewerImgLoader;

/**
 * Seeing through image loaders that wrap another image loader. A dataset's image loader may be a chain: the loader of
 * sheared (stage-scanned) views ({@link ShearViewerImgLoader}), of split views ({@link SplitViewerImgLoader},
 * {@link SplitMultiResolutionImgLoader}, {@link SplitImgLoader}) or of a flat-field correction
 * ({@link FlatfieldCorrectionWrappedImgLoader}) around the loader that reads the stored images (N5, OME-Zarr, HDF5,
 * files). Code that branches on the class of the image loader ({@code instanceof N5ImageLoader}, a cast to
 * {@code AllenOMEZarrLoader}) asks here instead of testing the top of the chain.
 *
 * <ul>
 * <li>{@link #belowShear(BasicImgLoader)}: the loader of the same dataset if it were not sheared. The loader of sheared
 * views changes neither which container the images come from nor which views there are, so whatever asks "is this an
 * N5 / OME-Zarr / HDF5 dataset" has to treat a sheared dataset as the dataset below that loader. This is what most
 * code wants.</li>
 * <li>{@link #base(BasicImgLoader)}: the loader below ALL wrapping loaders, the one that reads the stored images. Mind
 * that the view setups of a split dataset are not the view setups of that loader.</li>
 * <li>{@link #find(BasicImgLoader, Class)}: the first loader of a type in the chain, from the top.</li>
 * </ul>
 */
public class WrappedImgLoaders
{
	private WrappedImgLoaders() {}

	/**
	 * @param imgLoader - an image loader, may be null
	 * @return the image loader it wraps, or null if it is not a wrapping loader (the loader of sheared views, of split
	 * 		views or of a flat-field correction)
	 */
	public static BasicImgLoader below( final BasicImgLoader imgLoader )
	{
		if ( imgLoader instanceof ShearViewerImgLoader )
			return ( ( ShearViewerImgLoader ) imgLoader ).getUnderlyingImgLoader();
		else if ( imgLoader instanceof SplitViewerImgLoader )
			return ( ( SplitViewerImgLoader ) imgLoader ).getUnderlyingImgLoader();
		else if ( imgLoader instanceof SplitMultiResolutionImgLoader )
			return ( ( SplitMultiResolutionImgLoader ) imgLoader ).getUnderlyingImgLoader();
		else if ( imgLoader instanceof SplitImgLoader )
			return ( ( SplitImgLoader ) imgLoader ).getUnderlyingImgLoader();
		else if ( imgLoader instanceof FlatfieldCorrectionWrappedImgLoader )
			return ( ( FlatfieldCorrectionWrappedImgLoader< ? > ) imgLoader ).getWrappedImgLoder();
		else
			return null;
	}

	/**
	 * The base loader below any wrapping loaders: the one that reads the stored images.
	 *
	 * @param imgLoader - the image loader of a dataset, may be null
	 * @return the loader below all loaders of sheared views, split views and flat-field corrections; the loader itself
	 * 		if it wraps nothing
	 */
	public static BasicImgLoader base( final BasicImgLoader imgLoader )
	{
		BasicImgLoader base = imgLoader;

		for ( BasicImgLoader below = below( base ); below != null; below = below( base ) )
			base = below;

		return base;
	}

	/**
	 * The image loader of the same dataset if it were not sheared: the loader below the loader of sheared
	 * (stage-scanned) views, which holds the raw stacks. Code that branches on the class of the image loader uses it,
	 * so that a sheared dataset is treated as the same dataset unsheared. Other wrapping loaders (split views,
	 * flat-field correction) are not looked through; they are what the unsheared dataset has as well.
	 *
	 * @param imgLoader - the image loader of a dataset, may be null
	 * @return the loader the {@link ShearViewerImgLoader} wraps if the loader is one, otherwise the loader itself
	 */
	public static BasicImgLoader belowShear( final BasicImgLoader imgLoader )
	{
		BasicImgLoader loader = imgLoader;

		while ( loader instanceof ShearViewerImgLoader )
			loader = ( ( ShearViewerImgLoader ) loader ).getUnderlyingImgLoader();

		return loader;
	}

	/**
	 * @param imgLoader - the image loader of a dataset, may be null
	 * @param type - the type of loader that is looked for
	 * @param <L> - that type
	 * @return the first loader of that type in the chain of wrapping loaders, starting with the loader itself; null if
	 * 		there is none
	 */
	public static < L > L find( final BasicImgLoader imgLoader, final Class< L > type )
	{
		for ( BasicImgLoader loader = imgLoader; loader != null; loader = below( loader ) )
			if ( type.isInstance( loader ) )
				return type.cast( loader );

		return null;
	}
}
