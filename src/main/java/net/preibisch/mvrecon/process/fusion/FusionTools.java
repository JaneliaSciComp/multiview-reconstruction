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
package net.preibisch.mvrecon.process.fusion;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Vector;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import ij.IJ;
import ij.ImagePlus;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Cursor;
import net.imglib2.Dimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.IterableInterval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.cache.CacheLoader;
import net.imglib2.cache.img.RandomAccessibleCacheLoader;
import net.imglib2.cache.img.ReadOnlyCachedCellImgFactory;
import net.imglib2.cache.img.ReadOnlyCachedCellImgOptions;
import net.imglib2.cache.img.optional.CacheOptions.CacheType;
import net.imglib2.converter.RealTypeConverters;
import net.imglib2.exception.ImgLibException;
import net.imglib2.img.Img;
import net.imglib2.img.ImgFactory;
import net.imglib2.img.basictypeaccess.AccessFlags;
import net.imglib2.img.basictypeaccess.array.ArrayDataAccess;
import net.imglib2.img.cell.Cell;
import net.imglib2.img.cell.CellGrid;
import net.imglib2.img.display.imagej.ImageJFunctions;
import net.imglib2.img.imageplus.ImagePlusImg;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.NativeType;
import net.imglib2.type.Type;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Pair;
import net.imglib2.util.ValuePair;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.Threads;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import net.preibisch.mvrecon.process.interestpointregistration.TransformationTools;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

public class FusionTools
{
	/**
	 * How an image that is computed (e.g. the input images and the weights of the multi-view deconvolution, see
	 * {@code ProcessInputImages}) is held: VIRTUAL - it is computed when it is accessed, and what was computed is kept
	 * at most while memory allows; CACHED - it is computed in blocks when it is accessed, of which a limited number,
	 * the most recently used ones, are held in memory; PRECOMPUTED - all of it is computed and copied into memory up
	 * front.
	 */
	public static enum ImgDataType { VIRTUAL, CACHED, PRECOMPUTED };
	public static String[] imgDataTypeChoice = new String[]{ "Virtual", "Cached", "Precompute Image" }; // still needed for deconvolution

	public static float defaultBlendingRange = 40;
	public static float defaultBlendingBorder = 0;

	public static long numPixels( final Interval bb, final double downsampling )
	{
		final long[] min = new long[ bb.numDimensions() ];
		final long[] max = new long[ bb.numDimensions() ];

		bb.min( min );
		bb.max( max );

		return numPixels( min, max, downsampling );
	}

	public static long numPixels( final long[] dim, final double downsampling )
	{
		final long[] min = new long[ dim.length ];
		final long[] max = new long[ dim.length ];

		for ( int d = 0; d < dim.length; ++d )
		{
			min[ d ] = 0;
			max[ d ] = dim[ d ] - 1;
		}

		return numPixels( min, max, downsampling );
	}

	public static long numPixels( final long[] min, final long[] max, final double downsampling )
	{
		final double ds;

		if ( Double.isNaN( downsampling ) )
			ds = 1;
		else
			ds = downsampling;

		long numpixels = 1;

		for ( int d = 0; d < min.length; ++d )
			numpixels *= Math.max( 1, Math.round( (max[ d ] - min[ d ] + 1)/ds ) );

		return numpixels;
	}

	/**
	 * Creates an anisotropic bounding box by floor/ceil to include all data and provides the affine transformation to scale it to global coordinates
	 * 
	 * @param boundingBox - the bounding box to scale
	 * @param anisotropy - the desired anisotropy
	 * @return a downsampled interval and the corresponding affine transform to map it to global coordinates or a copy if anisotropy == Double.NaN or 1.0
	 */
	public static Pair< Interval, AffineTransform3D > createAnisotropicBoundingBox(
			final Interval boundingBox,
			final double anisotropy )
	{
		if ( Double.isNaN( anisotropy ) || anisotropy == 1.0 )
			return new ValuePair<>( new FinalInterval( boundingBox ), new AffineTransform3D() );

		final long[] min = boundingBox.minAsLongArray();
		final long[] max = boundingBox.maxAsLongArray();

		final double minValue =  min[ 2 ] / anisotropy;

		min[ 2 ] = Math.round( Math.floor( minValue ) );
		max[ 2 ] = Math.round( Math.ceil( max[ 2 ] / anisotropy ) );

		final AffineTransform3D t = new AffineTransform3D();
		t.scale( 1, 1, anisotropy );
		t.translate( 0, 0, ( minValue - min[ 2 ] ) * anisotropy );

		return new ValuePair<>( new FinalInterval( min, max ), t );
	}

	/**
	 * Creates a downsampled bounding box by rounding and provides the affine transformation to scale it to global coordinates, which also corrects
	 * for the fact that the fused image is ZEROMIN (TODO: change that)
	 * 
	 * @param boundingBox - the bounding box to scale
	 * @param downsampling - the desired downsampling
	 * @return a downsampled interval and the corresponding affine transform to map it to global coordinates or a copy if downsampling == Double.NaN or 1.0
	 */
	public static Pair< Interval, AffineTransform3D > createDownsampledBoundingBox(
			final Interval boundingBox,
			final double downsampling )
	{
		if ( Double.isNaN( downsampling ) || downsampling == 1.0 )
			return new ValuePair<>( new FinalInterval( boundingBox ), new AffineTransform3D() );

		// TODO: Note, I recently changed this code so the offset is being computed (22/12/29)

		// there is rounding when scaling the bounding box ...
		final double[] offset = new double[ boundingBox.numDimensions() ];

		final Interval bbDS = TransformVirtual.scaleBoundingBox( boundingBox, 1.0 / downsampling, offset );

		final double[] translation = new double[ boundingBox.numDimensions() ];

		for ( int d = 0; d < offset.length; ++d )
			translation[ d ] = ( offset[ d ] + bbDS.min( d ) ) * downsampling;

		// the virtual image is zeroMin, this transformation puts it into the global coordinate system
		final AffineTransform3D t = new AffineTransform3D();
		t.scale( downsampling );
		t.translate( translation );

		return new ValuePair<>( bbDS, t );
	}

	public static Interval getFusedZeroMinInterval( final Interval bbDS )
	{
		final long[] dim = new long[ bbDS.numDimensions() ];
		bbDS.dimensions( dim );
		return new FinalInterval( dim );
	}

	/**
	 * Naming convention for a fused output group, shared by Image_Fusion, Image_Deconvolution,
	 * Image_Quality, and the action-history dataset-path prediction in ExportN5Api.
	 */
	public static String getFusionGroupTitle( final int splittingType, final Group< ViewDescription > group )
	{
		String title;
		final ViewDescription vd0 = group.iterator().next();

		if ( splittingType == 0 ) // "Each timepoint & channel"
			title = "fused_tp_" + vd0.getTimePointId() + "_ch_" + vd0.getViewSetup().getChannel().getId();
		else if ( splittingType == 1 ) // "Each timepoint, channel & illumination"
			title = "fused_tp_" + vd0.getTimePointId() + "_ch_" + vd0.getViewSetup().getChannel().getId() + "_illum_" + vd0.getViewSetup().getIllumination().getId();
		else if ( splittingType == 2 ) // "All views together"
			title = "fused";
		else // "All views"
			title = "fused_tp_" + vd0.getTimePointId() + "_vs_" + vd0.getViewSetupId();

		return title;
	}

	public static boolean is2d( final Collection< ? extends BasicViewDescription< ? > > views )
	{
		// go through the images and check if they are all 2-dimensional
		boolean is2d = false;
		for ( final BasicViewDescription< ? > vd: views )
		{
			if ( vd.getViewSetup().hasSize() )
			{
				if ( vd.getViewSetup().getSize().dimension(2) == 1)
					is2d = true;
				else
				{
					// TODO: maybe warn that 2d images will be lost during fusion if we have a 2d/3d mixup
					is2d = false; // we found a non-2d image
					break;
				}
			}
		}

		return is2d;
	}

	/**
	 * What the old virtual fusion (fuseVirtual, removed) did for a dataset of 2d images, for the code that was ported
	 * from it to the block-based fusion: 2d images (all views have a size of 1 in z, see {@link #is2d(Collection)}) are
	 * fused in the plane z = 0, whatever the bounding box and the registrations say in z (e.g. after rounding):
	 * <ul>
	 * <li>the translation in z of every registration is set to 0 if the registration is 2d apart from a scaling in z,
	 * otherwise a warning is printed;</li>
	 * <li>the virtual fusion then mapped the fused pixels (x, y, 0) into the images and ignored where they ended up in
	 * z (its 2d classes). The block-based fusion does not ignore z: an image of size 1 in z has data in its plane and
	 * for less than a pixel behind it, not in front of it, so every registration is replaced by the one that maps the
	 * plane z = 0 of the image to the same x and y and to exactly z = 0;</li>
	 * <li>the bounding box is reduced to z = 0.</li>
	 * </ul>
	 *
	 * @param views - the views to fuse
	 * @param viewDescriptions - their descriptions
	 * @param registrations - their registrations, they are modified if the views are 2d
	 * @param boundingBox - the bounding box to fuse
	 * @return the bounding box to fuse: the given one, or for 2d views the given one in x and y at z = 0
	 */
	public static Interval adjustFor2d(
			final Collection< ? extends ViewId > views,
			final Map< ViewId, ? extends BasicViewDescription< ? > > viewDescriptions,
			final Map< ViewId, ? extends AffineTransform3D > registrations,
			final Interval boundingBox )
	{
		if ( !is2d( views.stream().map( v -> viewDescriptions.get( v ) ).collect( Collectors.toList() ) ) )
			return boundingBox;

		// set the translational part of the registrations to 0
		for ( final AffineTransform3D transform : registrations.values() )
		{
			// check if we have just scaling in 3d
			boolean justScale3d = true;
			for ( int d1 = 0; d1 < 3; d1++ )
				for ( int d2 = 0; d2 < 3; d2++ )
					if ( ( d1 > 1 || d2 > 1 ) && d1 != d2 && transform.get( d1, d2 ) != 0 )
						justScale3d = false;

			if ( justScale3d )
				transform.set( 0, 2, 3 );
			else
				IOFunctions.println( "WARNING: You are trying to fuse 2d images with 3d registrations." );

			// where (x, y, 0) of the fused image is in the image, in x and y; nothing else in z
			final AffineTransform3D toImage = transform.inverse().copy();
			toImage.set(
					toImage.get( 0, 0 ), toImage.get( 0, 1 ), 0, toImage.get( 0, 3 ),
					toImage.get( 1, 0 ), toImage.get( 1, 1 ), 0, toImage.get( 1, 3 ),
					0, 0, 1, 0 );
			transform.set( toImage.inverse() );
		}

		// create a virtual 2-d bounding box
		final long[] bbMin = new long[ 3 ];
		final long[] bbMax = new long[ 3 ];
		boundingBox.min( bbMin );
		boundingBox.max( bbMax );
		bbMin[ 2 ] = bbMax[ 2 ] = 0;

		return new FinalInterval( bbMin, bbMax );
	}

	public static < T extends RealType< T > > RandomAccessibleInterval< FloatType > convertInput( final RandomAccessibleInterval< T > img )
	{
		return img.getType() instanceof FloatType
				? Cast.unchecked( img )
				: RealTypeConverters.convert( img, new FloatType() );
	}

	public static < T extends RealType< T > > double[] getFusionMinMax(
			final RandomAccessibleInterval<T> img,
			final double min,
			final double max )
	{
		final double[] minmax;

		if ( Double.isNaN( min ) || Double.isNaN( max ) )
			minmax = FusionTools.minMaxApprox( img );
		else
			minmax = new double[]{ (float)min, (float)max };

		return minmax;
	}

	public static < T extends RealType< T > & NativeType< T > > ImagePlus getImagePlusInstance(
			final RandomAccessibleInterval< T > img,
			final boolean virtualDisplay,
			final String title,
			final double min,
			final double max,
			final ExecutorService service )
	{
		ImagePlus imp = null;

		if ( img instanceof ImagePlusImg )
			try { imp = ((ImagePlusImg<T, ?>)img).getImagePlus(); } catch (ImgLibException e) {}

		if ( imp == null )
		{
			if ( virtualDisplay )
				imp = ImageJFunctions.wrap( img, title, service );
			else
				imp = ImageJFunctions.wrap( img, title, service ).duplicate();
		}

		final double[] minmax = getFusionMinMax( img, min, max );

		imp.setTitle( title );
		imp.setDimensions( 1, (int)img.dimension( 2 ), 1 );
		imp.setDisplayRange( minmax[ 0 ], minmax[ 1 ] );

		return imp;
	}

	/**
	 * Compute how much blending in the input has to be done so the target values blending and border are achieved in the fused image
	 *
	 * @param vd - which view
	 * @param blending - the target blending range, e.g. 40
	 * @param border - the target blending border, e.g. 0
	 * @param transformationModel - the transformation model used to map from the (downsampled) input to the output
	 */
	// NOTE (TP) blending and border are modified
	public static void adjustBlending( final BasicViewDescription< ? > vd, final float[] blending, final float[] border, final AffineTransform3D transformationModel )
	{
		adjustBlending( vd.getViewSetup().getSize(), Group.pvid( vd ), blending, border, transformationModel );
	}

	public static void adjustBlending( final Dimensions dim, final String name, final float[] blending, final float[] border, final AffineTransform3D transformationModel )
	{
		final double[] scale = TransformationTools.scaling( dim, transformationModel ).getA();

		//final NumberFormat f = TransformationTools.f;

		//System.out.println( "View " + name + " is currently scaled by: (" +
		//		f.format( scale[ 0 ] ) + ", " + f.format( scale[ 1 ] ) + ", " + f.format( scale[ 2 ] ) + ")" );

		for ( int d = 0; d < blending.length; ++d )
		{
			blending[ d ] /= ( float )scale[ d ];
			border[ d ] /= ( float )scale[ d ];
		}
	}

	/**
	 * Compute how much sigma in the input has to be applied so the target values of sigma1 and 2 are achieved in the fused image
	 *
	 * @param vd - which view
	 * @param sigma1 - the target sigma1 for entropy approximation, e.g. 20
	 * @param sigma2 - the target sigma2 for entropy approximation, e.g. 40
	 * @param usedDownsampleFactors - the downsampling factors used to load the input image
	 * @param anisotropyFactor - anisotropyFactor or Double.NaN
	 */
	public static void adjustContentBased( final BasicViewDescription< ? > vd, final double[] sigma1, final double[] sigma2, final double[] usedDownsampleFactors, final double anisotropyFactor )
	{
		for ( int d = 0; d < sigma1.length; ++d )
		{
			sigma1[ d ] /= ( float )usedDownsampleFactors[ d ];
			sigma2[ d ] /= ( float )usedDownsampleFactors[ d ];
		}

		if ( !Double.isNaN( anisotropyFactor ) && sigma1.length > 2 && sigma2.length > 2 )
		{
			sigma1[ 2 ] /= anisotropyFactor;
			sigma2[ 2 ] /= anisotropyFactor;
		}
	}

	public static < T extends NativeType< T >, A extends ArrayDataAccess< A > > RandomAccessibleInterval< T > cacheRandomAccessibleInterval(
			final RandomAccessibleInterval< T > input,
			final long maxCacheSize,
			final T type,
			final int... cellDim )
	{
		final ReadOnlyCachedCellImgOptions options = ReadOnlyCachedCellImgOptions.options()
				.cellDimensions( cellDim )
				.cacheType( maxCacheSize > 0 ? CacheType.BOUNDED : CacheType.SOFTREF )
				.maxCacheSize( maxCacheSize );
		final ReadOnlyCachedCellImgFactory factory = new ReadOnlyCachedCellImgFactory( options );

		final long[] dim = input.dimensionsAsLongArray();
		final int[] cellDimExpanded;
		if ( cellDim.length == dim.length )
		{
			cellDimExpanded = cellDim;
		}
		else
		{
			// broadcast scalar (or shorter array) across all dimensions; CellGrid requires cellDim.length == dim.length
			cellDimExpanded = new int[ dim.length ];
			for ( int d = 0; d < dim.length; ++d )
				cellDimExpanded[ d ] = cellDim[ Math.min( d, cellDim.length - 1 ) ];
		}
		final CacheLoader< Long, Cell< A > > loader = RandomAccessibleCacheLoader.get(
				new CellGrid( dim, cellDimExpanded ),
				input.view().zeroMin(),
				AccessFlags.setOf( AccessFlags.VOLATILE ) );
		final RandomAccessibleInterval<T> copy = factory.createWithCacheLoader( dim, type, loader );

		return translateIfNecessary( input, copy );
	}

	public static < T extends Type< T > > RandomAccessibleInterval< T > copyImg( final RandomAccessibleInterval< T > input, final ImgFactory< T > factory, final T type, final ExecutorService service  )
	{
		return copyImg( input, factory, type, service, false );
	}

	public static < T extends Type< T > > RandomAccessibleInterval< T > copyImg(
			final RandomAccessibleInterval< T > input,
			final ImgFactory< T > factory,
			final T type,
			final ExecutorService service,
			final boolean showProgress  )
	{
		return translateIfNecessary( input, copyImgNoTranslation( input, factory, type, service, showProgress ) );
	}

	public static < T extends Type< T > > Img< T > copyImgNoTranslation( final RandomAccessibleInterval< T > input, final ImgFactory< T > factory, final T type, final ExecutorService service )
	{
		return copyImgNoTranslation( input, factory, type, service, false );
	}

	public static < T extends Type< T > > Img< T > copyImgNoTranslation(
			final RandomAccessibleInterval< T > input,
			final ImgFactory< T > factory,
			final T type,
			final ExecutorService service,
			final boolean showProgress  )
	{
		final RandomAccessibleInterval< T > in;

		if ( Views.isZeroMin( input ) )
			in = input;
		else
			in = Views.zeroMin( input );

		final long[] dim = new long[ in.numDimensions() ];
		in.dimensions( dim );

		final Img< T > tImg = factory.create( dim, type );

		// copy the virtual construct into an actual image
		copyImg( in, tImg, service, showProgress );

		return tImg;
	}

	public static < T > RandomAccessibleInterval< T > translateIfNecessary( final Interval original, final RandomAccessibleInterval< T > copy )
	{
		if ( Views.isZeroMin( original ) )
		{
			return copy;
		}
		else
		{
			final long[] min = new long[ original.numDimensions() ];
			original.min( min );

			return Views.translate( copy, min );
		}
	}

	public static < T extends Type< T > > void copyImg( final RandomAccessibleInterval< T > input, final RandomAccessibleInterval< T > output, final ExecutorService service )
	{
		copyImg( input, output, service, false );
	}

	public static < T extends Type< T > > void copyImg( final RandomAccessibleInterval< T > input, final RandomAccessibleInterval< T > output, final ExecutorService service, final boolean showProgress )
	{
		final long numPixels = Views.iterable( input ).size();
		final int nThreads = Threads.numThreads();
		final Vector< ImagePortion > portions = divideIntoPortions( numPixels );
		final ArrayList< Callable< Void > > tasks = new ArrayList< Callable< Void > >();

		final AtomicInteger progress = new AtomicInteger( 0 );

		for ( final ImagePortion portion : portions )
		{
			tasks.add( new Callable< Void >()
			{
				@Override
				public Void call() throws Exception
				{
					copyImg( portion.getStartPosition(), portion.getLoopSize(), input, output );

					if ( showProgress )
						IJ.showProgress( (double)progress.incrementAndGet() / tasks.size() );

					return null;
				}
			});
		}

		if ( showProgress )
			IJ.showProgress( 0.01 );

		if ( service == null )
			execTasks( tasks, nThreads, "copy image" );
		else
			execTasks( tasks, service, "copy image" );
	}

	public static final void execTasks( final ArrayList< Callable< Void > > tasks, final int nThreads, final String jobDescription )
	{
		final ExecutorService taskExecutor = Executors.newFixedThreadPool( nThreads );

		execTasks( tasks, taskExecutor, jobDescription );

		taskExecutor.shutdown();
	}

	public static final void execTasks( final ArrayList< Callable< Void > > tasks, final ExecutorService taskExecutor, final String jobDescription )
	{
		try
		{
			// invokeAll() returns when all tasks are complete
			taskExecutor.invokeAll( tasks );
		}
		catch ( final InterruptedException e )
		{
			IOFunctions.println( "Failed to " + jobDescription + ": " + e );
			e.printStackTrace();
			return;
		}
	}

	/*
	 * One thread of a method to compute the quotient between two images of the multiview deconvolution
	 * 
	 * @param start
	 * @param loopSize
	 * @param source
	 * @param target
	 */
	public static final < T extends Type< T > > void copyImg(
			final long start,
			final long loopSize,
			final RandomAccessibleInterval< T > source,
			final RandomAccessibleInterval< T > target )
	{
		final IterableInterval< T > sourceIterable = Views.iterable( source );
		final IterableInterval< T > targetIterable = Views.iterable( target );

		if ( sourceIterable.iterationOrder().equals( targetIterable.iterationOrder() ) )
		{
			final Cursor< T > cursorSource = sourceIterable.cursor();
			final Cursor< T > cursorTarget = targetIterable.cursor();
	
			cursorSource.jumpFwd( start );
			cursorTarget.jumpFwd( start );
	
			for ( long l = 0; l < loopSize; ++l )
				cursorTarget.next().set( cursorSource.next() );
		}
		else
		{
			final RandomAccess< T > raSource = source.randomAccess();
			final Cursor< T > cursorTarget = targetIterable.localizingCursor();

			cursorTarget.jumpFwd( start );

			for ( long l = 0; l < loopSize; ++l )
			{
				cursorTarget.fwd();
				raSource.setPosition( cursorTarget );

				cursorTarget.get().set( raSource.get() );
			}
		}
	}

	public static < T extends RealType< T > > float[] minMax( final RandomAccessibleInterval< T > img )
	{
		final ExecutorService taskExecutor = Executors.newFixedThreadPool( Threads.numThreads() );
		final float[] minmax = minMax(img, taskExecutor);
		taskExecutor.shutdown();
		return minmax;
	}

	public static < T extends RealType< T > > float[] minMax( final RandomAccessibleInterval< T > img, final ExecutorService service )
	{
		final IterableInterval< T > iterable = Views.iterable( img );
		
		// split up into many parts for multithreading
		final Vector< ImagePortion > portions = divideIntoPortions( iterable.size() );

		// set up executor service
		final ArrayList< Callable< float[] > > tasks = new ArrayList< Callable< float[] > >();

		for ( final ImagePortion portion : portions )
		{
			tasks.add( new Callable< float[] >() 
					{
						@Override
						public float[] call() throws Exception
						{
							float min = Float.MAX_VALUE;
							float max = -Float.MAX_VALUE;
							
							final Cursor< T > c = iterable.cursor();
							c.jumpFwd( portion.getStartPosition() );
							
							for ( long j = 0; j < portion.getLoopSize(); ++j )
							{
								final float v = c.next().getRealFloat();
								
								min = Math.min( min, v );
								max = Math.max( max, v );
							}
							
							// min & max of this portion
							return new float[]{ min, max };
						}
					});
		}
		
		// run threads and combine results
		float min = Float.MAX_VALUE;
		float max = -Float.MAX_VALUE;
		
		try
		{
			// invokeAll() returns when all tasks are complete
			final List< Future< float[] > > futures = service.invokeAll( tasks );
			
			for ( final Future< float[] > future : futures )
			{
				final float[] minmax = future.get();
				min = Math.min( min, minmax[ 0 ] );
				max = Math.max( max, minmax[ 1 ] );
			}
		}
		catch ( final Exception e )
		{
			IOFunctions.println( "Failed to compute min/max: " + e );
			e.printStackTrace();
			return null;
		}

		return new float[]{ min, max };
	}

	/*
	 * These calls are deadly on cached images ...
	 */
	public static < T extends RealType< T > > double[] minMaxApprox1( final RandomAccessibleInterval< T > img )
	{
		return minMaxApprox1( img, 1000 );
	}

	@Deprecated
	public static < T extends RealType< T > > double[] minMaxApprox( final RandomAccessibleInterval< T > img )
	{
		return new double[] { 0, 255 };
	}

	/*
	 * These calls are deadly on cached images ...
	 */
	public static < T extends RealType< T > > double[] minMaxApprox1( final RandomAccessibleInterval< T > img, final int numPixels )
	{
		return minMaxApprox1( img, new Random( 3535 ), numPixels );
	}

	/*
	 * These calls are deadly on cached images ...
	 */
	public static < T extends RealType< T > > double[] minMaxApprox1( final RandomAccessibleInterval< T > img, final Random rnd, final int numPixels )
	{
		final RandomAccess< T > ra = img.randomAccess();

		// run threads and combine results
		double min = Double.MAX_VALUE;
		double max = -Double.MAX_VALUE;

		for ( int i = 0; i < numPixels; ++i )
		{
			for ( int d = 0; d < img.numDimensions(); ++d )
				ra.setPosition( rnd.nextInt( (int)img.dimension( d ) ) + (int)img.min( d ), d );

			final double v = ra.get().getRealDouble();

			min = Math.min( min, v );
			max = Math.max( max, v );
		}

		return new double[]{ min, max };
	}

	public static final Vector<ImagePortion> divideIntoPortions( final long imageSize )
	{
		int numPortions;

		if ( imageSize <= Threads.numThreads() )
			numPortions = (int)imageSize;
		else
			numPortions = Math.max( Threads.numThreads(), (int)( imageSize / ( 64l*64l*64l ) ) );

		//System.out.println( "nPortions for copy:" + numPortions );

		final Vector<ImagePortion> portions = new Vector<ImagePortion>();

		if ( imageSize == 0 )
			return portions;

		long threadChunkSize = imageSize / numPortions;

		while ( threadChunkSize == 0 )
		{
			--numPortions;
			threadChunkSize = imageSize / numPortions;
		}

		long threadChunkMod = imageSize % numPortions;

		for ( int portionID = 0; portionID < numPortions; ++portionID )
		{
			// move to the starting position of the current thread
			final long startPosition = portionID * threadChunkSize;

			// the last thread may has to run longer if the number of pixels cannot be divided by the number of threads
			final long loopSize;
			if ( portionID == numPortions - 1 )
				loopSize = threadChunkSize + threadChunkMod;
			else
				loopSize = threadChunkSize;
			
			portions.add( new ImagePortion( startPosition, loopSize ) );
		}
		
		return portions;
	}

	public static void runThreads( final Thread[] threads )
	{
		for ( int ithread = 0; ithread < threads.length; ++ithread )
			threads[ ithread ].start();

		try
		{
			for ( int ithread = 0; ithread < threads.length; ++ithread )
				threads[ ithread ].join();
		}
		catch ( InterruptedException ie ) { throw new RuntimeException(ie); }
	}
}
