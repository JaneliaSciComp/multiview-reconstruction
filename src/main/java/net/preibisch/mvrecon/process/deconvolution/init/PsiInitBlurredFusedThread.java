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
import java.util.List;
import java.util.concurrent.Callable;

import net.imglib2.Cursor;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.RealSum;
import net.preibisch.mvrecon.fiji.ImgLib2Temp.Triple;
import net.preibisch.mvrecon.fiji.ImgLib2Temp.ValueTriple;
import net.preibisch.mvrecon.process.fusion.ImagePortion;

/**
 * Fuses one portion of the deconvolved image for {@link PsiInitBlurredFused}: every pixel is the average of the
 * views that have data there (an intensity above 0), weighted with their weights, and 0 where no view has data
 * or the views that have data have no weight. The weight of a view is only read where it has data.
 * <p>
 * Returns the sum and the number of the pixels that have data, each pixel with the plain average of the views
 * that have data there, and the maximal intensity of every view.
 *
 * @author Stephan Preibisch (stephan.preibisch@gmx.de)
 */
public class PsiInitBlurredFusedThread implements Callable< Triple< RealSum, Long, float[] > >
{
	final ImagePortion portion;
	final RandomAccessibleInterval< FloatType > psi;
	final List< ? extends RandomAccessibleInterval< FloatType > > imgs, weights;

	/**
	 * @param portion - the pixels of {@code psi} to fuse
	 * @param psi - the deconvolved image
	 * @param imgs - the images of the views, of the size of {@code psi}: above 0 where a view has data
	 * @param weights - the weights of the views, of the size of {@code psi}
	 */
	public PsiInitBlurredFusedThread(
			final ImagePortion portion,
			final RandomAccessibleInterval< FloatType > psi,
			final List< ? extends RandomAccessibleInterval< FloatType > > imgs,
			final List< ? extends RandomAccessibleInterval< FloatType > > weights )
	{
		this.portion = portion;
		this.psi = psi;
		this.imgs = imgs;
		this.weights = weights;
	}

	@Override
	public Triple< RealSum, Long, float[] > call()
	{
		final Cursor< FloatType > psiCursor = psi.localizingCursor();
		psiCursor.jumpFwd( portion.getStartPosition() );

		final int m = imgs.size();

		final ArrayList< RandomAccess< FloatType > > i = new ArrayList<>();
		final ArrayList< RandomAccess< FloatType > > w = new ArrayList<>();

		for ( int j = 0; j < m; ++j )
		{
			i.add( imgs.get( j ).randomAccess() );
			w.add( weights.get( j ).randomAccess() );
		}

		final RealSum realSum = new RealSum();
		final float[] max = new float[ m ];
		long count = 0;

		for ( long l = 0; l < portion.getLoopSize(); ++l )
		{
			final FloatType p = psiCursor.next();

			double sumI = 0;
			double sumW = 0;

			double sum = 0;
			int numViews = 0;

			for ( int j = 0; j < m; ++j )
			{
				final RandomAccess< FloatType > img = i.get( j );
				img.setPosition( psiCursor );

				final double intensity = img.get().getRealDouble();

				if ( intensity > 0 )
				{
					final RandomAccess< FloatType > weightImg = w.get( j );
					weightImg.setPosition( psiCursor );

					final double weight = weightImg.get().getRealDouble();

					sumI += intensity * weight;
					sumW += weight;

					max[ j ] = Math.max( max[ j ], (float)intensity );
					sum += intensity;
					++numViews;
				}
			}

			if ( sumW > 0 )
				p.set( (float)( sumI / sumW ) );
			else
				p.set( 0 );

			if ( numViews > 0 )
			{
				realSum.add( sum / numViews );
				++count;
			}
		}

		return new ValueTriple< RealSum, Long, float[] >( realSum, count, max );
	}
}
