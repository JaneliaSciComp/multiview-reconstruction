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
package net.preibisch.mvrecon.process.downsampling;

import java.util.Date;
import java.util.List;

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.MultiResolutionImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.util.LinAlgHelpers;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Pair;
import net.imglib2.util.Util;
import net.imglib2.util.ValuePair;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerSetupImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.process.downsampling.lazy.LazyDownsample2x;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoGImgLib2;

public class DownsampleTools
{
	protected static final int[] ds = { 1, 2, 4, 8, 16, 32, 64, 128 };

	/**
	 * The skew limit of the detection in degrees: {@link #openAndDownsample(BasicImgLoader, ViewId, long[], boolean)}
	 * does not read a pyramid level of a sheared view whose canvas grid is tilted against the camera frame by more than
	 * this ({@code ShearGeometry.Level.skew}), see {@link #levelWithinSkewLimit}. Fusion and display use every level.
	 */
	public static double defaultMaxDetectionSkew = 20.0;

	/**
	 * A view as {@link #openAndDownsampleDetailed} opened it: the image and its transform to full resolution as
	 * {@link #openAndDownsample(BasicImgLoader, ViewId, long[], boolean)} returns them, and how the image came about
	 * (the pyramid level that was read and how often every dimension was halved on the fly after that), which is what
	 * the valid region of the opened image needs ({@code ValidRegion.of}).
	 */
	public static class Opened
	{
		/** the opened image (null if only the transform was asked for) */
		@SuppressWarnings( "rawtypes" )
		public final RandomAccessibleInterval img;

		/** the transform of the opened image to the full-resolution pixels of the view */
		public final AffineTransform3D mipmapTransform;

		/** the pyramid level that was read (0 for an image loader without a pyramid) */
		public final int level;

		/** the downsampling factors of that level */
		public final double[] levelFactors;

		/** the size of the image of that level as it was read (null if only the transform was asked for) */
		public final long[] levelSize;

		/**
		 * how often each dimension was halved on the fly after the level was read. Every halving is a centred 3-tap
		 * kernel ({@link LazyDownsample2x}): pixel p of the result is the average of the pixels 2p - 1, 2p and 2p + 1
		 * (weights 1/4, 1/2, 1/4; the pixel before the first one is the first one), and the result has half as many
		 * pixels (rounded down). x is halved first, then y, then z.
		 */
		public final int[] halvings;

		/**
		 * @param img - the opened image
		 * @param mipmapTransform - its transform to the full-resolution pixels of the view
		 * @param level - the pyramid level that was read
		 * @param levelFactors - the downsampling factors of that level
		 * @param levelSize - the size of the image of that level
		 * @param halvings - how often each dimension was halved on the fly
		 */
		@SuppressWarnings( "rawtypes" )
		public Opened( final RandomAccessibleInterval img, final AffineTransform3D mipmapTransform, final int level, final double[] levelFactors, final long[] levelSize, final int[] halvings )
		{
			this.img = img;
			this.mipmapTransform = mipmapTransform;
			this.level = level;
			this.levelFactors = levelFactors;
			this.levelSize = levelSize;
			this.halvings = halvings;
		}
	}

	/**
	 * Opens the image at an appropriate resolution for the provided transformation and concatenates an extra transform 
	 * 
	 * @param imgLoader - the img loader
	 * @param viewId - the view id
	 * @param m - WILL BE MODIFIED IF OPENED DOWNSAMPLED
	 * @return - opened image
	 */
	@SuppressWarnings("rawtypes")
	public static RandomAccessibleInterval openDownsampled( final BasicImgLoader imgLoader, final ViewId viewId, final AffineTransform3D m )
	{
		return openDownsampled( imgLoader, viewId, m, null );
	}

	/**
	 * Opens the image at an appropriate resolution for the provided transformation and concatenates an extra transform 
	 * 
	 * @param imgLoader - the img loader
	 * @param viewId - the view id
	 * @param m - WILL BE MODIFIED IF OPENED DOWNSAMPLED
	 * @param usedDownsampleFactors - which downsample factors were used to open the image (important for weights etc)
	 * @return - opened image
	 */
	@SuppressWarnings("rawtypes")
	public static RandomAccessibleInterval openDownsampled( final BasicImgLoader imgLoader, final ViewId viewId, final AffineTransform3D m, final double[] usedDownsampleFactors )
	{
		final Pair< RandomAccessibleInterval, AffineTransform3D > opened = openDownsampled2( imgLoader, viewId, m, usedDownsampleFactors );

		// concatenate the downsampling transformation model to the affine transform
		if ( opened.getB() != null )
			m.concatenate( opened.getB() );

		return opened.getA();
	}
	
	/**
	 * Opens the image at an appropriate resolution for the provided transformation and concatenates an extra transform 
	 * 
	 * @param imgLoader - the img loader
	 * @param viewId - the view id
	 * @param m - NOT modified
	 * @param usedDownsampleFactors - which downsample factors were used to open the image (important for weights etc)
	 * @return - opened image and the affine transform that needs to be concatenated
	 */
	@SuppressWarnings("rawtypes")
	public static Pair< RandomAccessibleInterval, AffineTransform3D > openDownsampled2( final BasicImgLoader imgLoader, final ViewId viewId, final AffineTransform3D m, final double[] usedDownsampleFactors )
	{
		// have to go from input to output
		// https://github.com/bigdataviewer/bigdataviewer-core/blob/master/src/main/java/bdv/util/MipmapTransforms.java

		// pre-init downsample factors
		if ( usedDownsampleFactors != null )
			for ( int d = 0; d < usedDownsampleFactors.length; ++d )
				usedDownsampleFactors[ d ] = 1.0;

		if ( MultiResolutionImgLoader.class.isInstance( imgLoader ) )
		{
			final MultiResolutionImgLoader mrImgLoader = ( MultiResolutionImgLoader )imgLoader;
			final double[][] mipmapResolutions = mrImgLoader.getSetupImgLoader( viewId.getViewSetupId() ).getMipmapResolutions();

			// best possible step size in the output image when using original data
			final double[] sizeMaxResolution = getStepSize( m );

			//System.out.println( Util.printCoordinates( sizeMaxResolution ) );
			float acceptedError = 0.02f;

			// assuming that this is the best one
			int bestLevel = 0;
			double bestScaling = 0;

			// find the best level
			for ( int level = 0; level < mipmapResolutions.length; ++level )
			{
				final double[] factors = mipmapResolutions[ level ];

				final AffineTransform3D s = new AffineTransform3D();
				s.set(
					factors[ 0 ], 0.0, 0.0, 0.0,
					0.0, factors[ 1 ], 0.0, 0.0,
					0.0, 0.0, factors[ 2 ], 0.0 );
	
				//System.out.println( "testing scale: " + s );
	
				AffineTransform3D model = m.copy();
				model.concatenate( s );

				final double[] size = getStepSize( model );

				boolean isValid = true;
				
				for ( int d = 0; d < 3; ++d )
					if ( !( size[ d ] < 1.0 + acceptedError || Util.isApproxEqual( size[ d ], sizeMaxResolution[ d ], acceptedError ) ) )
						isValid = false;

				if ( isValid )
				{
					final double totalScale = factors[ 0 ] * factors[ 1 ] * factors[ 2 ];
					
					if ( totalScale > bestScaling )
					{
						bestScaling = totalScale;
						bestLevel = level;
					}
				}
				//System.out.println( Util.printCoordinates( size ) + " valid: " + isValid + " bestScaling: " + bestScaling  );
			}

			// now done in the more specific code above
			// concatenate the downsampling transformation model to the affine transform
			// m.concatenate( mrImgLoader.getSetupImgLoader( viewId.getViewSetupId() ).getMipmapTransforms()[ bestLevel ] );

			//System.out.println( "Choosing resolution level s" + bestLevel + ": (" + mipmapResolutions[ bestLevel ][ 0 ] + " x " + mipmapResolutions[ bestLevel ][ 1 ] + " x " + mipmapResolutions[ bestLevel ][ 2 ] + ")" );

			if ( usedDownsampleFactors != null && usedDownsampleFactors.length >= mipmapResolutions[ bestLevel ].length )
				for ( int d = 0; d < mipmapResolutions[ bestLevel ].length; ++d )
					usedDownsampleFactors[ d ] = mipmapResolutions[ bestLevel ][ d ];

			/*
			IOFunctions.println(
					"(" + new Date(System.currentTimeMillis()) + "): "
					+ "Requesting Img from ImgLoader (tp=" + viewId.getTimePointId() + ", setup=" + viewId.getViewSetupId() + "), using level=" + bestLevel + ", [" + mipmapResolutions[ bestLevel ][ 0 ] + " x " + mipmapResolutions[ bestLevel ][ 1 ] + " x " + mipmapResolutions[ bestLevel ][ 2 ] + "]" );
			*/

			return new ValuePair<>(
					mrImgLoader.getSetupImgLoader( viewId.getViewSetupId() ).getImage( viewId.getTimePointId(), bestLevel ),
					mrImgLoader.getSetupImgLoader( viewId.getViewSetupId() ).getMipmapTransforms()[ bestLevel ] );
		}
		else
		{
			/*
			IOFunctions.println(
					"(" + new Date(System.currentTimeMillis()) + "): "
					+ "Requesting Img from ImgLoader (tp=" + viewId.getTimePointId() + ", setup=" + viewId.getViewSetupId() + "), using level=" + 0 + ", [1 x 1 x 1]" );
			*/

			return new ValuePair<>( imgLoader.getSetupImgLoader( viewId.getViewSetupId() ).getImage( viewId.getTimePointId() ), null );
		}
	}

	private static double[] getStepSize( final AffineTransform3D model )
	{
		final double[] size = new double[ 3 ];
		final double[] tmp = new double[ 3 ];
		for ( int d = 0; d < 3; ++d )
		{
			for ( int i = 0; i < 3; ++i )
				tmp[ i ] = model.get( i, d );
			size[ d ] = LinAlgHelpers.length( tmp );
		}
		return size;
	}

	private static double length( final double[] a, final double[] b )
	{
		double l = 0;

		for ( int j = 0; j < a.length; ++j )
			l += ( a[ j ] - b[ j ] ) * ( a[ j ] - b[ j ] );

		return Math.sqrt( l );
	}

	/**
	 * For double-based downsampling Double.NaN means no downsampling to avoid unnecessary computations, here we return a String for that number that
	 * says "None" if it is Double.NaN
	 * 
	 * @param downsampling - the downsampling, Double.NaN means 1.0
	 * @return - a String describing it
	 */
	public static String printDownsampling( final double downsampling )
	{
		if ( Double.isNaN( downsampling ) )
			return "None";
		else
			return Double.toString( downsampling );
	}

	public static String[] availableDownsamplings( final AbstractSpimData< ? > data, final ViewId viewId )
	{
		final String[] dsStrings;

		if (MultiResolutionImgLoader.class.isInstance( data.getSequenceDescription().getImgLoader() ))
		{
			final MultiResolutionImgLoader mrImgLoader = (MultiResolutionImgLoader) data.getSequenceDescription().getImgLoader();
			final double[][] mipmapResolutions = mrImgLoader.getSetupImgLoader( viewId.getViewSetupId()).getMipmapResolutions();
			dsStrings = new String[mipmapResolutions.length];
			
			for (int i = 0; i<mipmapResolutions.length; i++)
			{
				final String fx = ((Long)Math.round( mipmapResolutions[i][0] )).toString(); 
				final String fy = ((Long)Math.round( mipmapResolutions[i][1] )).toString(); 
				final String fz = ((Long)Math.round( mipmapResolutions[i][2] )).toString();
				final String dsString = String.join( ", ", fx, fy, fz );
				dsStrings[i] = dsString;
			}
		}
		else
		{
			dsStrings = new String[]{ "1, 1, 1" };
		}

		return dsStrings;
	}

	public static long[] parseDownsampleChoice( final String dsChoice )
	{
		final long[] downSamplingFactors = new long[ 3 ];
		final String[] choiceSplit = dsChoice.split( ", " );
		downSamplingFactors[0] = Long.parseLong( choiceSplit[0] );
		downSamplingFactors[1] = Long.parseLong( choiceSplit[1] );
		downSamplingFactors[2] = Long.parseLong( choiceSplit[2] );
		
		return downSamplingFactors;
	}

	/**
	 * Maps detections of an opened (downsampled) image with square pixels to full resolution, see
	 * {@link #correctForDownsampling(List, AffineTransform3D, VoxelDimensions)} (voxel size unknown)
	 *
	 * @param ips - the detections, changed in place
	 * @param t - the transform of the opened image to full resolution (openAndDownsample)
	 */
	public static void correctForDownsampling( final List< ? extends InterestPoint > ips, final AffineTransform3D t )
	{
		correctForDownsampling( ips, t, null );
	}

	/**
	 * Maps detections of an opened (downsampled) image to full resolution: the positions with the transform, the sigma
	 * from pixels of the reference axis of the opened image to full-resolution pixels of the finer lateral axis of the
	 * view ({@link #sigmaScale}). For equal pixel sizes and equal downsampling in x and y that is the downsampling in x.
	 *
	 * @param ips - the detections, changed in place
	 * @param t - the transform of the opened image to full resolution (openAndDownsample)
	 * @param voxelSize - the voxel size of the view at full resolution, null = square pixels
	 */
	public static void correctForDownsampling( final List< ? extends InterestPoint > ips, final AffineTransform3D t, final VoxelDimensions voxelSize )
	{
		IOFunctions.println("(" + new Date(System.currentTimeMillis()) + "): Correcting coordinates for downsampling using AffineTransform: " + t );

		if ( ips == null || ips.size() == 0 )
		{
			IOFunctions.println("(" + new Date(System.currentTimeMillis()) + "): WARNING: List is empty." );
			return;
		}

		final double[] tmp = new double[ ips.get( 0 ).getL().length ];

		// the sigma of the detections: from the reference axis of the opened image to the finer lateral axis at full resolution (the offset does not matter)
		final double sigmaScale = sigmaScale( voxelSize, t );

		for ( final InterestPoint ip : ips )
		{
			t.apply( ip.getL(), tmp );

			ip.getL()[ 0 ] = tmp[ 0 ];
			ip.getL()[ 1 ] = tmp[ 1 ];
			ip.getL()[ 2 ] = tmp[ 2 ];

			t.apply( ip.getW(), tmp );

			ip.getW()[ 0 ] = tmp[ 0 ];
			ip.getW()[ 1 ] = tmp[ 1 ];
			ip.getW()[ 2 ] = tmp[ 2 ];

			if ( !Double.isNaN( ip.getSigma() ) )
				ip.setSigma( (float)( ip.getSigma() * sigmaScale ) );
		}
	}

	/** @return the voxel size of the view per dimension, { 1, 1, 1 } if it has none */
	public static double[] voxelSize( final BasicViewDescription< ? > vd )
	{
		return voxelSize( vd.getViewSetup().hasVoxelSize() ? vd.getViewSetup().getVoxelSize() : null );
	}

	/** @return the voxel size per dimension, { 1, 1, 1 } for null */
	public static double[] voxelSize( final VoxelDimensions voxelSize )
	{
		return voxelSize == null ? new double[] { 1.0, 1.0, 1.0 } : new double[] { voxelSize.dimension( 0 ), voxelSize.dimension( 1 ), voxelSize.dimension( 2 ) };
	}

	/** @return the scaling of a mipmap transform per dimension (the absolute values of its diagonal) */
	public static double[] scale( final AffineTransform3D mipmapTransform )
	{
		return new double[] { Math.abs( mipmapTransform.get( 0, 0 ) ), Math.abs( mipmapTransform.get( 1, 1 ) ), Math.abs( mipmapTransform.get( 2, 2 ) ) };
	}

	/**
	 * The reference axis of an opened (downsampled) image: its finer lateral axis, the one the sigma of a detection
	 * refers to. The pixel sizes in x and y of a view may differ (either one can be the coarser), and so may the
	 * downsampling in x and y.
	 *
	 * @param voxelSize - the voxel size of the view at full resolution per dimension
	 * @param scale - the downsampling of the opened image per dimension (the diagonal of its mipmap transform)
	 * @return 0 (x) or 1 (y): the lateral axis with the smaller pixel in the opened image, x if they are equal
	 */
	public static int referenceAxis( final double[] voxelSize, final double[] scale )
	{
		return voxelSize[ 1 ] * scale[ 1 ] < voxelSize[ 0 ] * scale[ 0 ] ? 1 : 0;
	}

	/**
	 * The factor between the sigma of a detection in the opened (downsampled) image and its stored sigma: the first is
	 * in pixels of the reference axis of the opened image ({@link #referenceAxis}), the second in full-resolution pixels
	 * of the finer lateral axis of the view. For equal pixel sizes and equal downsampling in x and y it is the
	 * downsampling in x.
	 *
	 * @param voxelSize - the voxel size of the view at full resolution per dimension
	 * @param scale - the downsampling of the opened image per dimension (the diagonal of its mipmap transform)
	 * @return scale_ref * ( voxel_ref / min( voxel_x, voxel_y ) )
	 */
	public static double sigmaScale( final double[] voxelSize, final double[] scale )
	{
		final int r = referenceAxis( voxelSize, scale );

		// the ratio as its own quotient: exactly 1 when the reference axis is the finer one at full resolution too
		return scale[ r ] * ( voxelSize[ r ] / Math.min( voxelSize[ 0 ], voxelSize[ 1 ] ) );
	}

	/** {@link #sigmaScale(double[], double[])} for a voxel size (null = square pixels) and the mipmap transform of the opened image */
	public static double sigmaScale( final VoxelDimensions voxelSize, final AffineTransform3D mipmapTransform )
	{
		return sigmaScale( voxelSize( voxelSize ), scale( mipmapTransform ) );
	}

	/** {@link #sigmaScale(double[], double[])} for a view and the mipmap transform of the opened image */
	public static double sigmaScale( final BasicViewDescription< ? > vd, final AffineTransform3D mipmapTransform )
	{
		return sigmaScale( voxelSize( vd ), scale( mipmapTransform ) );
	}

	/**
	 * The voxel size of an opened (downsampled) image per dimension relative to its reference axis, the finer lateral
	 * one ({@link #referenceAxis}): the anisotropy the Gaussians of a detection compensate so that they are isotropic in
	 * physical units (the sigma in dimension d is sigma / anisotropy[ d ], DoGImgLib2.computeDoG and DoGScaleSpace; the
	 * sigma itself is in pixels of the reference axis). The lateral ratio always comes from the calibration. For equal
	 * pixel sizes and equal downsampling in x and y the reference is x and the result { 1, 1, (anisotropyZ * sz) / sx }.
	 *
	 * @param vd - the view (its calibration)
	 * @param mipmapTransform - the transform of the opened image to full resolution (openAndDownsample)
	 * @param anisotropyZ - z voxel / finer lateral voxel at FULL resolution as estimated by the user (the PSF blurs z more than the calibration says), NaN = the ratio of the calibration
	 * @return { ox / oref, oy / oref, (anisotropyZ * sz) / sref * ( min( vx, vy ) / vref ) } with v = the voxel size, s = the
	 *         diagonal of the mipmap transform, o = v * s the voxel size of the opened image and ref its finer lateral axis
	 */
	public static double[] anisotropy( final BasicViewDescription< ? > vd, final AffineTransform3D mipmapTransform, final double anisotropyZ )
	{
		final double[] v = voxelSize( vd );
		final double[] s = scale( mipmapTransform );

		final int r = referenceAxis( v, s );
		final double vFine = Math.min( v[ 0 ], v[ 1 ] );

		final double a = Double.isNaN( anisotropyZ ) ? v[ 2 ] / vFine : anisotropyZ;

		// written so that equal pixel sizes and downsampling in x and y give the doubles they always gave (the last factor is exactly 1 then)
		return new double[] {
				r == 0 ? 1.0 : ( v[ 0 ] * s[ 0 ] ) / ( v[ 1 ] * s[ 1 ] ),
				r == 1 ? 1.0 : ( v[ 1 ] * s[ 1 ] ) / ( v[ 0 ] * s[ 0 ] ),
				( a * s[ 2 ] ) / s[ r ] * ( vFine / v[ r ] ) };
	}

	/**
	 * The anisotropy the Difference-of-Gaussian compensates. With a z anisotropy it is {@link #anisotropy}. Without one
	 * (NaN) the Gaussians are as wide in pixels of z as in pixels of the reference axis, but laterally they still follow
	 * the calibration; null (isotropic in pixels) when the pixels of the opened image are equal in x and y, which is
	 * what a Difference-of-Gaussian without a z anisotropy always did.
	 *
	 * @param vd - the view (its calibration)
	 * @param mipmapTransform - the transform of the opened image to full resolution (openAndDownsample)
	 * @param anisotropyZ - z voxel / finer lateral voxel at FULL resolution, NaN = none
	 * @return the voxel size of the opened image per dimension relative to its reference axis, or null
	 */
	public static double[] anisotropyDoG( final BasicViewDescription< ? > vd, final AffineTransform3D mipmapTransform, final double anisotropyZ )
	{
		if ( !Double.isNaN( anisotropyZ ) )
			return anisotropy( vd, mipmapTransform, anisotropyZ );

		final double[] anisotropy = anisotropy( vd, mipmapTransform, 1.0 );

		if ( anisotropy[ 0 ] == 1.0 && anisotropy[ 1 ] == 1.0 )
			return null;

		anisotropy[ 2 ] = 1.0;

		return anisotropy;
	}

	public static int downsampleFactor( final int downsampleXY, final int downsampleZ, final VoxelDimensions v )
	{
		final double calXY = Math.min( v.dimension( 0 ), v.dimension( 1 ) );
		final double calZ = v.dimension( 2 ) * downsampleZ;
		final double log2ratio = Math.log( calZ / calXY ) / Math.log( 2 );

		final double exp2;

		if ( downsampleXY == 0 )
			exp2 = Math.pow( 2, Math.floor( log2ratio ) );
		else
			exp2 = Math.pow( 2, Math.ceil( log2ratio ) );

		// in some cases of extreme calibrations exp2 can be smaller than 0.5, which would case exceptions downstream
		return Math.max(1, (int)Math.round( exp2 ) );
	}

	@SuppressWarnings("rawtypes")
	public static RandomAccessibleInterval openAtLowestLevel(
			final ImgLoader imgLoader,
			final ViewId view )
	{
		return openAtLowestLevel( imgLoader, view, null );
	}

	@SuppressWarnings("rawtypes")
	public static RandomAccessibleInterval openAtLowestLevel(
			final ImgLoader imgLoader,
			final ViewId view,
			final AffineTransform3D t )
	{
		final RandomAccessibleInterval input;

		if ( MultiResolutionImgLoader.class.isInstance( imgLoader ) )
		{
			final MultiResolutionImgLoader mrImgLoader = ( MultiResolutionImgLoader ) imgLoader;
			final double[][] mipmapResolutions = mrImgLoader.getSetupImgLoader( view.getViewSetupId() ).getMipmapResolutions();
			final int bestLevel = findLowestResolutionLevel( mrImgLoader, view );

			IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): Loading level " + Util.printCoordinates( mipmapResolutions[ bestLevel ] ) );

			input = mrImgLoader.getSetupImgLoader( view.getViewSetupId() ).getImage( view.getTimePointId(), bestLevel );
			if ( t != null )
				t.set( mrImgLoader.getSetupImgLoader( view.getViewSetupId() ).getMipmapTransforms()[ bestLevel ] );
		}
		else
		{
			IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): Loading full-resolution images :( " );

			input = imgLoader.getSetupImgLoader( view.getViewSetupId() ).getImage( view.getTimePointId() );
			if ( t != null )
				t.identity();
		}

		return input;
	}

	public static int findLowestResolutionLevel( final MultiResolutionImgLoader mrImgLoader, final ViewId view )
	{
		final double[][] mipmapResolutions = mrImgLoader.getSetupImgLoader( view.getViewSetupId() ).getMipmapResolutions();

		int maxMul = Integer.MIN_VALUE;
		int bestLevel = -1;

		for ( int i = 0; i < mipmapResolutions.length; ++i )
		{
			int mul = 1;

			for ( int d = 0; d < mipmapResolutions[ i ].length; ++d )
				mul *= mipmapResolutions[ i ][ d ];

			if ( mul > maxMul )
			{
				maxMul = mul;
				bestLevel = i;
			}
		}

		return bestLevel;
	}

	/**
	 * Returns the mipmap transform if you were to open that ViewId with this ImgLoader at the specified downsample factors
	 * 
	 * @param imgLoader the imgloader
	 * @param vd the view id
	 * @param downsampleFactors - specify which downsampling in each dimension (e.g. 1,2,4,8 )
	 * @return the mipmap transform
	 */
	public static AffineTransform3D getMipMapTransform(
			final BasicImgLoader imgLoader,
			final ViewId vd,
			final long[] downsampleFactors )
	{
		final AffineTransform3D mmt = new AffineTransform3D();

		open( imgLoader, vd, mmt, downsampleFactors, true, false );

		return mmt;
	}

	/**
	 * Opens the image at a specified downsampling level (e.g. 4,4,1). It finds the closest available mipmap level and then downsamples
	 * to reach the target level
	 *
	 * @param imgLoader the imgloader
	 * @param vd the view id
	 * @param downsampleFactors - specify which downsampling in each dimension (e.g. 1,2,4,8 )
	 * @param virtualDownsampling - use virtual downsampling if the requested downsamplefactors are not precomputed
	 * @return opened image and the mipmap transform
	 */
	@SuppressWarnings({ "rawtypes" })
	public static Pair<RandomAccessibleInterval, AffineTransform3D> openAndDownsample(
			final BasicImgLoader imgLoader,
			final ViewId vd,
			final long[] downsampleFactors,
			final boolean virtualDownsampling )
	{
		final AffineTransform3D mipMapTransform = new AffineTransform3D();

		final RandomAccessibleInterval img = open( imgLoader, vd, mipMapTransform, downsampleFactors, false, virtualDownsampling ).img;

		return new ValuePair<RandomAccessibleInterval, AffineTransform3D>( img, mipMapTransform );
	}

	/**
	 * {@link #openAndDownsample(BasicImgLoader, ViewId, long[], boolean)} that also tells how the image came about: the
	 * same image and the same transform, see {@link Opened}.
	 *
	 * @param imgLoader the imgloader
	 * @param vd the view id
	 * @param downsampleFactors - specify which downsampling in each dimension (e.g. 1,2,4,8 )
	 * @param virtualDownsampling - use virtual downsampling if the requested downsamplefactors are not precomputed
	 * @return the opened image, the mipmap transform, the pyramid level that was read and the halvings on the fly
	 */
	public static Opened openAndDownsampleDetailed(
			final BasicImgLoader imgLoader,
			final ViewId vd,
			final long[] downsampleFactors,
			final boolean virtualDownsampling )
	{
		return open( imgLoader, vd, new AffineTransform3D(), downsampleFactors, false, virtualDownsampling );
	}

	/**
	 * The pyramid level the detection reads instead of a level of a sheared view that is skewed by more than the limit:
	 * the coarsest level whose factors are at most those of the requested level in every dimension and whose skew is
	 * within the limit (the remaining factor is then averaged on the fly, which keeps the skew of the level that is
	 * read; more data is read, 4x per skipped xy level). If no level is within the limit the requested level is used,
	 * with a warning. A view that is not sheared (or not served by a {@link ShearViewerImgLoader}) keeps the requested
	 * level.
	 *
	 * @param imgLoader - the image loader
	 * @param vd - the view
	 * @param requestedLevel - the level that would be read
	 * @param maxSkew - the skew limit in degrees ({@link #defaultMaxDetectionSkew})
	 * @param log - whether to log the level and its skew when another level is chosen or none is within the limit
	 * @return the level to read
	 */
	public static int levelWithinSkewLimit( final BasicImgLoader imgLoader, final ViewId vd, final int requestedLevel, final double maxSkew, final boolean log )
	{
		if ( !( imgLoader instanceof ShearViewerImgLoader ) )
			return requestedLevel;

		final ShearViewerImgLoader loader = ( ShearViewerImgLoader ) imgLoader;
		final ShearViewerSetupImgLoader< ?, ? > setupLoader = loader.getSetupImgLoader( vd.getViewSetupId() );

		if ( !setupLoader.isSheared() )
			return requestedLevel;

		final BasicViewSetup setup = loader.getSequenceDescription().getViewSetups().get( vd.getViewSetupId() );
		final VoxelDimensions voxelSize = setup != null && setup.hasVoxelSize() ? setup.getVoxelSize() : setupLoader.getVoxelSize( vd.getTimePointId() );

		// without a voxel size the skew is not known
		if ( voxelSize == null )
			return requestedLevel;

		final double[][] factors = setupLoader.getMipmapResolutions();
		final double skew = setupLoader.getLevelGeometry( requestedLevel ).skew( voxelSize );

		if ( !( skew > maxSkew ) )
			return requestedLevel;

		int best = -1;
		double bestScaling = 0;

		for ( int level = 0; level < factors.length; ++level )
		{
			final int fx = (int)Math.round( factors[ level ][ 0 ] );
			final int fy = (int)Math.round( factors[ level ][ 1 ] );
			final int fz = (int)Math.round( factors[ level ][ 2 ] );

			// the remaining factor has to be a power of two per dimension
			if ( level == requestedLevel || fx > factors[ requestedLevel ][ 0 ] || fy > factors[ requestedLevel ][ 1 ] || fz > factors[ requestedLevel ][ 2 ] || !contains( fx, ds ) || !contains( fy, ds ) || !contains( fz, ds ) )
				continue;

			if ( setupLoader.getLevelGeometry( level ).skew( voxelSize ) > maxSkew )
				continue;

			final double scaling = (double)fx * fy * fz;

			if ( scaling > bestScaling )
			{
				bestScaling = scaling;
				best = level;
			}
		}

		if ( log )
		{
			final String view = "view (tp=" + vd.getTimePointId() + ", setup=" + vd.getViewSetupId() + ")";

			if ( best < 0 )
				IOFunctions.println( "(" + new Date( System.currentTimeMillis() ) + "): WARNING: the pyramid level " + Util.printCoordinates( factors[ requestedLevel ] ) + " of the sheared " + view + " is skewed by " + skew + " degrees, more than the limit of the detection (" + maxSkew + " degrees), and no finer level is within the limit: detecting on it anyway, the responses of objects that are long in z are reduced." );
			else
				IOFunctions.println( "(" + new Date( System.currentTimeMillis() ) + "): the pyramid level " + Util.printCoordinates( factors[ requestedLevel ] ) + " of the sheared " + view + " is skewed by " + skew + " degrees, more than the limit of the detection (" + maxSkew + " degrees): reading the level " + Util.printCoordinates( factors[ best ] ) + " (skewed by " + setupLoader.getLevelGeometry( best ).skew( voxelSize ) + " degrees) and averaging the remaining factor on the fly." );
		}

		return best < 0 ? requestedLevel : best;
	}

	/**
	 * Opens the image at a specified downsampling level (e.g. 4,4,1). It finds the closest available mipmap level and then downsamples
	 * to reach the target level
	 *
	 * @param imgLoader the imgloader
	 * @param vd the view id
	 * @param mipMapTransform - will be filled if downsampling is performed, otherwise identity transform
	 * @param downsampleFactors - specify which downsampling in each dimension (e.g. 1,2,4,8 )
	 * @param virtualDownsampling - use virtual downsampling if the requested downsamplefactors are not precomputed
	 * @param transformOnly - if true does not open any images but only provides the mipMapTransform (METHOD WILL RETURN NULL!)
	 * @return opened image
	 */
	@SuppressWarnings({ "rawtypes", "unchecked" })
	private static Opened open(
			final BasicImgLoader imgLoader,
			final ViewId vd,
			final AffineTransform3D mipMapTransform,
			long[] downsampleFactors,
			final boolean transformOnly, // only for ImgLib1 legacy code
			final boolean virtualDownsampling )
	{
		long dsx = downsampleFactors[0];
		long dsy = downsampleFactors[1];
		long dsz = (downsampleFactors.length > 2) ? downsampleFactors[ 2 ] : 1;

		RandomAccessibleInterval input = null;

		// the level that is read and its factors
		int openedLevel = 0;
		double[] levelFactors = new double[] { 1.0, 1.0, 1.0 };

		if ( ( dsx > 1 || dsy > 1 || dsz > 1 ) && MultiResolutionImgLoader.class.isInstance( imgLoader ) )
		{
			MultiResolutionImgLoader mrImgLoader = ( MultiResolutionImgLoader ) imgLoader;

			double[][] mipmapResolutions = mrImgLoader.getSetupImgLoader( vd.getViewSetupId() ).getMipmapResolutions();

			int bestLevel = 0;
			for ( int level = 0; level < mipmapResolutions.length; ++level )
			{
				double[] factors = mipmapResolutions[ level ];
				
				// this fails if factors are not ints
				final int fx = (int)Math.round( factors[ 0 ] );
				final int fy = (int)Math.round( factors[ 1 ] );
				final int fz = (int)Math.round( factors[ 2 ] );
				
				if ( fx <= dsx && fy <= dsy && fz <= dsz && contains( fx, ds ) && contains( fy, ds ) && contains( fz, ds ) )
					bestLevel = level;
			}

			// a level of a sheared view that is too skewed is not read for the detection (fusion and display use every level)
			bestLevel = levelWithinSkewLimit( imgLoader, vd, bestLevel, defaultMaxDetectionSkew, !transformOnly );

			openedLevel = bestLevel;
			levelFactors = mipmapResolutions[ bestLevel ].clone();

			final int fx = (int)Math.round( mipmapResolutions[ bestLevel ][ 0 ] );
			final int fy = (int)Math.round( mipmapResolutions[ bestLevel ][ 1 ] );
			final int fz = (int)Math.round( mipmapResolutions[ bestLevel ][ 2 ] );

			if ( mipMapTransform != null )
				mipMapTransform.set( mrImgLoader.getSetupImgLoader( vd.getViewSetupId() ).getMipmapTransforms()[ bestLevel ] );

			dsx /= fx;
			dsy /= fy;
			dsz /= fz;

			if ( !transformOnly )
			{
				input = mrImgLoader.getSetupImgLoader( vd.getViewSetupId() ).getImage( vd.getTimePointId(), bestLevel );
			}
		}
		else
		{
			if ( !transformOnly )
			{
				// full resolution: there is no finer level, a sheared view that is too skewed is only reported
				levelWithinSkewLimit( imgLoader, vd, 0, defaultMaxDetectionSkew, true );

				input = imgLoader.getSetupImgLoader( vd.getViewSetupId() ).getImage( vd.getTimePointId() );
			}

			if ( mipMapTransform != null )
				mipMapTransform.identity();
		}

		final long[] levelSize = input == null ? null : input.dimensionsAsLongArray();
		final int[] halvings = new int[] { halvings( dsx ), halvings( dsy ), halvings( dsz ) };

		if ( mipMapTransform != null )
		{
			// the additional downsampling (performed below)
			final AffineTransform3D additonalDS = new AffineTransform3D();
			additonalDS.set( dsx, 0.0, 0.0, 0.0, 0.0, dsy, 0.0, 0.0, 0.0, 0.0, dsz, 0.0 );

			// we need to concatenate since when correcting for the downsampling we first multiply by whatever
			// the manual downsampling did, and just then by the scaling+offset of the HDF5
			//
			// Here is an example of what happens (note that the 0.5 pixel shift is not changed)
			// HDF5 MipMap Transform   (2.0, 0.0, 0.0, 0.5, 0.0, 2.0, 0.0, 0.5, 0.0, 0.0, 2.0, 0.5)
			// Additional Downsampling (4.0, 0.0, 0.0, 0.0, 0.0, 4.0, 0.0, 0.0, 0.0, 0.0, 2.0, 0.0)
			// Resulting model         (8.0, 0.0, 0.0, 0.5, 0.0, 8.0, 0.0, 0.5, 0.0, 0.0, 4.0, 0.5)
			mipMapTransform.concatenate( additonalDS );
		}

		if ( !transformOnly )
		{
			if ( virtualDownsampling )
			{
				for ( ;dsx > 1; dsx /= 2 )
					input = LazyDownsample2x.init( Views.extendBorder( input ), input, new FloatType(), DoGImgLib2.blockSize, 0 );

				for ( ;dsy > 1; dsy /= 2 )
					input = LazyDownsample2x.init( Views.extendBorder( input ), input, new FloatType(), DoGImgLib2.blockSize, 1 );

				for ( ;dsz > 1; dsz /= 2 )
					input = LazyDownsample2x.init( Views.extendBorder( input ), input, new FloatType(), DoGImgLib2.blockSize, 2 );
			}
			else
			{
				// note: every pixel is read exactly once, therefore caching the virtual input would not give any advantages
				for ( ;dsx > 1; dsx /= 2 )
					input = Downsample.simple2x( input, new boolean[]{ true, false, false } );

				for ( ;dsy > 1; dsy /= 2 )
					input = Downsample.simple2x( input, new boolean[]{ false, true, false } );

				for ( ;dsz > 1; dsz /= 2 )
					input = Downsample.simple2x( input, new boolean[]{ false, false, true } );
			}
		}

		return new Opened( input, mipMapTransform, openedLevel, levelFactors, levelSize, halvings );
	}

	/** @return how often the on-the-fly downsampling halves a dimension for the factor that remains after the level was read */
	private static int halvings( long factor )
	{
		int halvings = 0;

		for ( ; factor > 1; factor /= 2 )
			++halvings;

		return halvings;
	}

	private static final boolean contains( final int i, final int[] values )
	{
		for ( final int j : values )
			if ( i == j )
				return true;

		return false;
	}
}
