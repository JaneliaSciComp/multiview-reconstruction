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
package net.preibisch.mvrecon.process.deconvolution.init;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Vector;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import ij.IJ;
import net.imglib2.util.Util;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.gauss3.Gauss3;
import net.imglib2.exception.IncompatibleTypeException;
import net.imglib2.img.Img;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.RealSum;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.ImgLib2Temp.Triple;
import net.preibisch.mvrecon.process.deconvolution.DeconView;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.ImagePortion;

/**
 * Initializes the deconvolved image with the blurred fusion of the views: every pixel is the average of the
 * views that have data there (an intensity above 0), weighted with the weights of the deconvolution
 * ({@link PsiInitBlurredFusedThread}), then the image is blurred with a Gaussian.
 */
public class PsiInitBlurredFused implements PsiInit
{
	final double sigma;

	double avg = -1;
	float[] max = null;

	public PsiInitBlurredFused( final double sigma )
	{
		this.sigma = sigma;
	}

	public PsiInitBlurredFused()
	{
		this( 5.0 );
	}

	@Override
	public boolean runInitialization( final Img< FloatType > psi, final List< DeconView > views, final ExecutorService service )
	{
		final ArrayList< RandomAccessibleInterval< FloatType > > images = new ArrayList<>();
		final ArrayList< RandomAccessibleInterval< FloatType > > weights = new ArrayList<>();

		for ( final DeconView view : views )
		{
			images.add( view.getImage() );
			weights.add( view.getWeight() );
		}

		IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): Fusing estimate of deconvolved image ..." );

		// split up into many parts for multithreading
		final Vector< ImagePortion > portions = FusionTools.divideIntoPortions( psi.size() );
		final ArrayList< Callable< Triple< RealSum, Long, float[] > > > tasks = new ArrayList<>();
		final AtomicInteger progress = new AtomicInteger( 0 );

		for ( final ImagePortion portion : portions )
		{
			final PsiInitBlurredFusedThread task = new PsiInitBlurredFusedThread( portion, psi, images, weights );

			tasks.add( () ->
			{
				final Triple< RealSum, Long, float[] > result = task.call();
				IJ.showProgress( (double)progress.incrementAndGet() / portions.size() );
				return result;
			} );
		}

		IJ.showProgress( 0.01 );

		final RealSum s = new RealSum();
		long count = 0;
		this.max = new float[ views.size() ];

		try
		{
			// invokeAll() returns when all tasks are complete
			for ( final Future< Triple< RealSum, Long, float[] > > future : service.invokeAll( tasks ) )
			{
				final Triple< RealSum, Long, float[] > result = future.get();

				for ( int i = 0; i < max.length; ++i )
					max[ i ] = Math.max( max[ i ], result.getC()[ i ] );

				s.add( result.getA().getSum() );
				count += result.getB().longValue();
			}
		}
		catch ( final Exception e )
		{
			IOFunctions.println( "Failed to fuse estimate of deconvolved image: " + e );
			e.printStackTrace();
			return false;
		}

		if ( count == 0 )
		{
			IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): ERROR! None of the views covers the deconvolved area, did you set the bounding box right? Exiting." );
			return false;
		}

		avg = s.getSum() / (double)count;

		if ( Double.isNaN( avg ) )
		{
			avg = 1.0;
			IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): ERROR! Computing average FAILED, is NaN, setting it to: " + avg );
		}

		IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): Average intensity in overlapping area: " + avg );

		IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): Blurring input image with sigma = " + sigma + " to use as input");

		try
		{
			Gauss3.gauss( Util.getArrayFromValue( sigma, psi.numDimensions() ), Views.extendMirrorSingle( psi ), psi, service );
		}
		catch ( IncompatibleTypeException e )
		{
			e.printStackTrace();
			IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): ERROR, Couldn't convolve image: " + e );
			return false;
		}

		//DisplayImage.getImagePlusInstance( psi, false, "psi", Double.NaN, Double.NaN ).show();

		return true;
	}

	@Override
	public double getAvg() { return avg; }

	@Override
	public float[] getMax() { return max; }
}
