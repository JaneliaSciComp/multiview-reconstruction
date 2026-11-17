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
package net.preibisch.mvrecon.process.interestpointdetection.methods.dog;


import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Vector;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import bdv.util.ConstantRandomAccessible;
import ij.ImageJ;
import net.imglib2.Cursor;
import net.imglib2.Dimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.IterableInterval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessible;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.gauss3.Gauss3;
import net.imglib2.algorithm.neighborhood.Neighborhood;
import net.imglib2.algorithm.neighborhood.RectangleShape;
import net.imglib2.converter.BiConverter;
import net.imglib2.converter.Converters;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgFactory;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.basictypeaccess.array.FloatArray;
import net.imglib2.img.cell.CellImgFactory;
import net.imglib2.img.display.imagej.ImageJFunctions;
import net.imglib2.type.Type;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Intervals;
import net.imglib2.util.Pair;
import net.imglib2.util.Util;
import net.imglib2.util.ValuePair;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.legacy.registration.bead.laplace.LaPlaceFunctions;
import net.preibisch.legacy.segmentation.SimplePeak;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.process.cuda.Block;
import net.preibisch.mvrecon.process.cuda.BlockGenerator;
import net.preibisch.mvrecon.process.cuda.BlockGeneratorVariableSizePrecise;
import net.preibisch.mvrecon.process.cuda.BlockGeneratorVariableSizeSimple;
import net.preibisch.mvrecon.process.cuda.CUDADevice;
import net.preibisch.mvrecon.process.cuda.CUDASeparableConvolution;
import net.preibisch.mvrecon.process.cuda.CUDASeparableConvolutionFunctions;
import net.preibisch.mvrecon.process.cuda.CUDASeparableConvolutionFunctions.OutOfBounds;
import net.preibisch.mvrecon.process.interestpointdetection.InterestPointTools;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.ImagePortion;
import net.preibisch.mvrecon.process.interestpointdetection.Localization;
import net.preibisch.mvrecon.process.interestpointdetection.methods.lazygauss.LazyGauss;
import net.preibisch.mvrecon.process.interestpointdetection.methods.lazygauss.LazyWeightedGauss;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;
import util.ImgLib2Tools;

public class DoGImgLib2
{
	public static boolean silent = false;
	public static int[] blockSize = new int[] {96, 96, 64};
	/** two detections closer than this in every dimension (pixels) are duplicates, only the first one is kept (removeDuplicates) */
	public static final double duplicateDistance = 0.001;
	public static enum SpecialPoint { INVALID, MIN, MAX };

	/** whether it was logged that CUDA is not used with a mask */
	private static final AtomicBoolean cudaWithMaskLogged = new AtomicBoolean( false );

	public static void main ( String[] args )
	{
		new ImageJ();

		final RandomAccessibleInterval< FloatType > input =
				IOFunctions.openAs32BitArrayImg( new File( "/Users/preibischs/Documents/Microscopy/SPIM/HisYFP-SPIM/spim_TL18_Angle0.tif"));

		final RandomAccessibleInterval< FloatType > inputCropped = Views.interval( input, Intervals.expand(input, new long[] {-200, -200, -20}) );

		ImageJFunctions.show( inputCropped );

		final RandomAccessibleInterval< FloatType > mask =
				Views.interval(new ConstantRandomAccessible< FloatType >( new FloatType( 1 ), input.numDimensions() ), input );

		//computeDoG(input, mask, 1.8015, 0.007973356, 1/*localization*/, false /*findMin*/, true /*findMax*/, Double.NaN, Double.NaN, DeconViews.createExecutorService(), Threads.numThreads() );

		//final RandomAccessibleInterval< FloatType > input2d = Views.hyperSlice(input, 2, 50 );

		long time = System.currentTimeMillis();

		// 1388x1040x81 = 116925120
		final ArrayList<InterestPoint> points = 
				computeDoG( Views.extendMirrorDouble( inputCropped ), Views.extendZero( mask ), new FinalInterval( inputCropped ), 2.000, 0.03, 1/*localization*/, false /*findMin*/, true /*findMax*/, 0, 255, Executors.newFixedThreadPool( 8 ) );

		System.out.println( System.currentTimeMillis() - time );

		ImageJFunctions.show( input ).setRoi( mpicbg.ij.util.Util.pointsToPointRoi(points) );
	}

	public static < T extends RealType< T > > int radiusDoG( final double sigma )
	{
		final float k = LaPlaceFunctions.computeK( 4 );
		final int steps = 3;

		//
		// Compute the Sigmas for the gaussian convolution
		//
		final float imageSigma = 0.5f;

		final float[] sigmaStepsX = LaPlaceFunctions.computeSigma( steps, k, (float)sigma );
		final float[] sigmaStepsDiffX = LaPlaceFunctions.computeSigmaDiff( sigmaStepsX, imageSigma );

		final double sigma1 = sigmaStepsDiffX[0];
		final double sigma2 = sigmaStepsDiffX[1];

		final double[][] halfkernels = Gauss3.halfkernels( new double[] { Math.max( sigma1, sigma2 ) });

		return halfkernels[ 0 ].length - 1;
	}

	/**
	 * Difference-of-Gaussian detection on the interval of the input (the default block size, no CUDA), see the
	 * variant with the block size and CUDA for the details
	 *
	 * @return the detections (with the DoG response, the sigma of the detection and the image intensity) in the coordinates of the input
	 */
	public static < T extends RealType< T > > ArrayList< InterestPoint > computeDoG(
			final RandomAccessible< T > input,
			final RandomAccessible< ? extends RealType< ? > > mask,
			final Interval interval,
			final double sigma,
			final double threshold,
			final int localization,
			final boolean findMin,
			final boolean findMax,
			final double minIntensity,
			final double maxIntensity,
			final ExecutorService service )
	{
		return computeDoG(input, mask, interval, sigma, null, threshold, localization, findMin, findMax, minIntensity, maxIntensity, blockSize, service, null, null, false, 0.0 );
	}

	/**
	 * Difference-of-Gaussian detection with Gaussians that are isotropic in physical units (the default block size,
	 * no CUDA), see the variant with the block size and CUDA for the details
	 *
	 * @param anisotropy - the voxel size of the image per dimension relative to its reference axis (the finer of x and y, DownsampleTools.anisotropy), null = isotropic in pixels
	 * @return the detections (with the DoG response, the sigma of the detection and the image intensity) in the coordinates of the input
	 */
	public static < T extends RealType< T > > ArrayList< InterestPoint > computeDoG(
			final RandomAccessible< T > input,
			final RandomAccessible< ? extends RealType< ? > > mask,
			final Interval interval,
			final double sigma,
			final double[] anisotropy,
			final double threshold,
			final int localization,
			final boolean findMin,
			final boolean findMax,
			final double minIntensity,
			final double maxIntensity,
			final ExecutorService service )
	{
		return computeDoG(input, mask, interval, sigma, anisotropy, threshold, localization, findMin, findMax, minIntensity, maxIntensity, blockSize, service, null, null, false, 0.0 );
	}

	/**
	 * Difference-of-Gaussian detection on the interval of the input: the image is normalized to [0,1] with the
	 * intensity range (computed on the interval if not given), the DoG of the two Gaussians derived from sigma is
	 * computed lazily in blocks (or with CUDA), its extrema with |DoG| &gt;= threshold (localization 0) or
	 * &gt;= threshold / 3 (otherwise) are detected (findPeaks), refined (localization 0 = none, 1 = quadratic fit,
	 * keeping |value| &gt; threshold) and near-identical detections are removed (removeDuplicates)
	 *
	 * With a mask: the intensity range (if computed) is the one of the valid pixels, every Gaussian is computed from the
	 * valid pixels only (LazyWeightedGauss: per block the plain Gaussian where everything the kernel reads is valid, so
	 * the result there is the one without a mask; nothing where no pixel is valid; G*(image x mask) / G*mask where the
	 * border of the mask crosses), a peak needs a valid pixel whose direct neighbours are all valid (findPeaks), also
	 * after the localization has moved it, the intensity of a point is read from valid pixels, and CUDA is not used.
	 *
	 * @param input - the image, extended beyond the interval by the caller
	 * @param mask - valid where it is &gt; 0 (binary), extended beyond the interval by the caller as the image is, null =
	 * valid everywhere (the code path without a mask); the mask of a view is ValidRegion.detectionMask, a mask that
	 * implements BlockValidity is asked per block instead of being read
	 * @param interval - the interval to process
	 * @param sigma - the sigma of the DoG detection (in pixels of the reference axis, see the variant with the anisotropy)
	 * @param threshold - the minimal |DoG| of a detection
	 * @param localization - 0 = none, 1 = quadratic fit
	 * @param findMin - keep the minima
	 * @param findMax - keep the maxima
	 * @param minIntensity - the min intensity for the normalization to [0,1], NaN = compute it
	 * @param maxIntensity - the max intensity for the normalization to [0,1], NaN = compute it
	 * @param blockSize - the block size of the lazy Gaussians
	 * @param service - the executor
	 * @param cuda - the CUDA convolution, null = Java
	 * @param cudaDevice - the CUDA device
	 * @param accurateCUDA - accurate (true) or approximate CUDA convolution
	 * @param percentGPUMem - the percentage of GPU memory to use
	 * @return the detections (with the DoG response, the sigma of the detection and the image intensity) in the coordinates of the input
	 */
	public static < T extends RealType< T > > ArrayList< InterestPoint > computeDoG(
			final RandomAccessible< T > input,
			final RandomAccessible< ? extends RealType< ? > > mask,
			final Interval interval,
			final double sigma,
			final double threshold,
			final int localization,
			final boolean findMin,
			final boolean findMax,
			final double minIntensity,
			final double maxIntensity,
			final int[] blockSize,
			final ExecutorService service,
			final CUDASeparableConvolution cuda,
			final CUDADevice cudaDevice,
			final boolean accurateCUDA,
			final double percentGPUMem )
	{
		return computeDoG( input, mask, interval, sigma, null, threshold, localization, findMin, findMax, minIntensity, maxIntensity, blockSize, service, cuda, cudaDevice, accurateCUDA, percentGPUMem );
	}

	/**
	 * Difference-of-Gaussian detection with Gaussians that are isotropic in physical units: the sigma in dimension d
	 * is sigma / anisotropy[ d ], so sigma is the sigma of the reference axis, the dimension with anisotropy 1 (the stored sigma of the detections, as in the scale space);
	 * otherwise as the variant without the anisotropy
	 *
	 * @param anisotropy - the voxel size of the image per dimension relative to its reference axis (DownsampleTools.anisotropy for an
	 * opened view: the finer of x and y, with the user's estimate of z voxel / that voxel at full resolution), null = isotropic in pixels
	 * @return the detections (with the DoG response, the sigma of the detection and the image intensity) in the coordinates of the input
	 */
	public static < T extends RealType< T > > ArrayList< InterestPoint > computeDoG(
			final RandomAccessible< T > input,
			final RandomAccessible< ? extends RealType< ? > > mask,
			final Interval interval,
			final double sigma,
			final double[] anisotropy,
			final double threshold,
			final int localization,
			final boolean findMin,
			final boolean findMax,
			final double minIntensity,
			final double maxIntensity,
			final int[] blockSize,
			final ExecutorService service,
			final CUDASeparableConvolution cuda,
			final CUDADevice cudaDevice,
			final boolean accurateCUDA,
			final double percentGPUMem )
	{
		final ArrayList< InterestPoint > finalPeaks = detectPeaks( input, mask, interval, sigma, anisotropy, threshold, localization, findMin, findMax, minIntensity, maxIntensity, blockSize, service, cuda, cudaDevice, accurateCUDA, percentGPUMem );

		// remove potential duplicates (happens because during localization it can move around)
		final ArrayList< InterestPoint > filteredFinalPeaks = removeDuplicates( finalPeaks );

		if ( !silent )
			IOFunctions.println("(" + new Date(System.currentTimeMillis()) + "): Found " + filteredFinalPeaks.size() + " final peaks." );

		return filteredFinalPeaks;
	}

	/**
	 * The detection of computeDoG before the duplicate removal: normalization, the two Gaussians, the DoG, the peaks
	 * (findPeaks with the threshold for localization 0, threshold / 3 otherwise), the localization (keeps |value| &gt; threshold)
	 * and the shift of the positions to the coordinates of the input
	 *
	 * @return the detections with their response, the sigma of the detection (of the reference axis) and the image intensity, numbered 0..n-1 in detection order; the parameters as for computeDoG
	 */
	protected static < T extends RealType< T > > ArrayList< InterestPoint > detectPeaks(
			final RandomAccessible< T > input,
			final RandomAccessible< ? extends RealType< ? > > mask,
			final Interval interval,
			final double sigma,
			final double[] anisotropy,
			final double threshold,
			final int localization,
			final boolean findMin,
			final boolean findMax,
			final double minIntensity,
			final double maxIntensity,
			final int[] blockSize,
			final ExecutorService service,
			final CUDASeparableConvolution cuda,
			final CUDADevice cudaDevice,
			final boolean accurateCUDA,
			final double percentGPUMem )
	{
		float initialSigma = (float)sigma;
		
		final float minPeakValue = (float)threshold;
		final float minInitialPeakValue;
		
		if ( localization == 0 )
			minInitialPeakValue = minPeakValue;
		else
			minInitialPeakValue = (float)threshold/3.0f;

		// the mask as it is asked per block (null = no mask, the code path without a mask)
		final BinaryMask valid = mask == null ? null : BinaryMask.of( mask );

		final float min, max;
		final boolean autoDetected;

		if ( Double.isNaN( minIntensity ) || Double.isNaN( maxIntensity ) || Double.isInfinite( minIntensity ) || Double.isInfinite( maxIntensity ) || minIntensity == maxIntensity )
		{
			final float[] minmax;

			if ( mask == null )
				minmax = FusionTools.minMax( Views.interval( input, interval ), service );
			else
				minmax = BinaryMask.minMax( Views.interval( input, interval ), valid, blockSize, service ); // of the valid pixels, blocks without one are not read

			if ( mask != null && minmax[ 0 ] > minmax[ 1 ] )
			{
				if ( !silent )
					IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): the mask has no valid pixel in the interval, no peaks." );

				return new ArrayList<>();
			}

			min = minmax[ 0 ];
			max = minmax[ 1 ];
			autoDetected = true;
		}
		else
		{
			min = (float)minIntensity;
			max = (float)maxIntensity;
			autoDetected = false;
		}

		if ( !silent )
			IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): min intensity = " + min + ", max intensity = " + max + (autoDetected ? " [auto-detected]" : " [provided]") );

		// normalize image
		final RandomAccessible< FloatType > inputFloat = ImgLib2Tools.normalizeVirtual( input, min, max );

		// compute sigmas (per dimension, the anisotropy makes the Gaussians isotropic in physical units)
		final Pair< double[][], Float > sigmas = computeSigmas( initialSigma, anisotropy, inputFloat.numDimensions() );
		final double[] sigma1 = sigmas.getA()[ 0 ];
		final double[] sigma2 = sigmas.getA()[ 1 ];
		final float K_MIN1_INV = sigmas.getB();

		if ( !silent )
			IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): computing DoG with (sigma=" + initialSigma + ", " +
				( anisotropy == null ? "" : "anisotropy=" + Util.printCoordinates( anisotropy ) + ", " ) +
				"threshold=" + minPeakValue + ", sigma1=" + Util.printCoordinates( sigma1 ) + ", sigma2=" + Util.printCoordinates( sigma2 ) + ")" );

		final long[] minInterval = new long[ inputFloat.numDimensions() ];
		interval.min( minInterval );

		final RandomAccessibleInterval< FloatType > gauss1, gauss2;

		if ( mask == null )
		{
			if ( cuda == null )
			{
				gauss1 = LazyGauss.init( inputFloat, interval, new FloatType(), sigma1, blockSize );
				gauss2 = LazyGauss.init( inputFloat, interval, new FloatType(), sigma2, blockSize );
			}
			else
			{
				// TODO: untested
				gauss1 = computeGaussCUDA( Views.interval( inputFloat, interval ), sigma1, cuda, cudaDevice, accurateCUDA, percentGPUMem );
				gauss2 = computeGaussCUDA( Views.interval( inputFloat, interval ), sigma2, cuda, cudaDevice, accurateCUDA, percentGPUMem );
			}
		}
		else
		{
			// the masked Gaussians exist in Java only
			if ( cuda != null && !cudaWithMaskLogged.getAndSet( true ) )
				IOFunctions.println( "(" + new Date(System.currentTimeMillis()) + "): CUDA is not used for views with a mask (e.g. sheared views), their Gaussians are computed in Java (this message is shown once)." );

			// per block: the plain Gaussian where the mask is valid, nothing where it is not, the masked Gaussian where its border crosses
			gauss1 = LazyWeightedGauss.init( inputFloat, valid, null, interval, new FloatType(), sigma1, blockSize );
			gauss2 = LazyWeightedGauss.init( inputFloat, valid, null, interval, new FloatType(), sigma2, blockSize );
		}

		final RandomAccessibleInterval< FloatType > dog = Converters.convert(gauss2, gauss1, (iA,iB,o) -> o.setReal( ( iA.getRealDouble() - iB.getRealDouble() ) * K_MIN1_INV ), new FloatType() );

		// no caching since it is a simple subtraction operation, the underlying Gauss is expensive
		final RandomAccessibleInterval< FloatType > dogCached = dog;

		if ( !silent )
			IOFunctions.println("(" + new Date(System.currentTimeMillis()) + "): Detecting peaks." );

		final ArrayList< SimplePeak > peaks;

		if ( valid == null )
			peaks = findPeaks( dogCached, (RandomAccessibleInterval< FloatType >)null, minInitialPeakValue, service );
		else
			peaks = findPeaks( dogCached, valid, minInitialPeakValue, blockSize, service );

		if ( !silent )
			IOFunctions.println("(" + new Date(System.currentTimeMillis()) + "): Found " + peaks.size() + " initial peaks (before refinement)." );

		ArrayList< InterestPoint > finalPeaks;

		if ( localization == 0 )
		{
			finalPeaks = Localization.noLocalization( peaks, findMin, findMax );
		}
		else if ( localization == 1 )
		{
			for ( final SimplePeak peak : peaks )
				for ( int d = 0; d < peak.location.length; ++d )
					peak.location[ d ] -= minInterval[ d ];

			if ( !silent )
				IOFunctions.println("(" + new Date(System.currentTimeMillis()) + "): Quadratic localization." );

			// TODO: something requires a zeroMin dataset in here
			finalPeaks = Localization.computeQuadraticLocalization( peaks, Views.extendMirrorDouble( Views.zeroMin( dogCached ) ), new FinalInterval( Views.zeroMin( dogCached ) ), findMin, findMax, minPeakValue, service );

			// adjust detections for min coordinates of the RandomAccessibleInterval
			for ( final InterestPoint ip : finalPeaks )
			{
				for ( int d = 0; d < input.numDimensions(); ++d )
				{
					ip.getL()[ d ] += minInterval[ d ];
					ip.getW()[ d ] += minInterval[ d ];
				}
			}
		}
		else
		{
			finalPeaks = Localization.computeGaussLocalization( peaks, null, sigma, findMin, findMax, minPeakValue );
		}

		// the localization can move a peak out of the valid region
		if ( valid != null && localization != 0 )
		{
			final int before = finalPeaks.size();
			finalPeaks = InterestPointTools.insideMask( finalPeaks, valid );

			if ( !silent && finalPeaks.size() < before )
				IOFunctions.println("(" + new Date(System.currentTimeMillis()) + "): " + ( before - finalPeaks.size() ) + " peaks left the valid region of the mask during the localization, they are dropped." );
		}

		// the sigma of the detection and the intensity of the (raw) input at the refined positions
		for ( final InterestPoint ip : finalPeaks )
			ip.setSigma( (float)sigma );

		if ( valid == null )
			InterestPointTools.readIntensities( input, finalPeaks );
		else
			InterestPointTools.readIntensities( input, valid, finalPeaks );

		return finalPeaks;
	}

	/**
	 * Removes near-identical detections (within duplicateDistance in every dimension, which happens because the localization
	 * can move a peak onto a neighbour): a detection is kept unless an earlier kept detection is that close, so of two
	 * duplicates the first one survives. (Until 2026-10 the loop compared each detection with the later ones only and
	 * never visited the last one, which kept the later duplicate and always dropped the last detection of a view.)
	 *
	 * @param finalPeaks - the detections in detection order
	 * @return the detections without duplicates, in the same order
	 */
	public static ArrayList< InterestPoint > removeDuplicates( final List< InterestPoint > finalPeaks )
	{
		final ArrayList< InterestPoint > filteredFinalPeaks = new ArrayList<>();

		for ( final InterestPoint peak : finalPeaks )
		{
			final double[] v1 = peak.getL();
			boolean distinct = true;

			for ( int j = 0; distinct && j < filteredFinalPeaks.size(); ++j )
				distinct = differ( v1, filteredFinalPeaks.get( j ).getL(), duplicateDistance );

			if ( distinct )
				filteredFinalPeaks.add( peak );
		}

		return filteredFinalPeaks;
	}

	/**
	 * @return true if the two positions differ by more than epsilon in any dimension
	 */
	private static final boolean differ( final double[] v1, final double[] v2, final double epsilon )
	{
		for ( int d = 0; d < v1.length; ++d )
			if ( Math.abs( v1[ d ] - v2[ d ] ) > epsilon )
				return true;

		return false;
	}

	/**
	 * The two Gaussian sigmas of the DoG per dimension, isotropic in pixels (see the variant with the anisotropy)
	 */
	public static Pair<double[][], Float > computeSigmas( final float initialSigma, final int n )
	{
		return computeSigmas( initialSigma, null, n );
	}

	/**
	 * The two Gaussian sigmas of the DoG per dimension: the targets are sigma and sigma * k (k = 2^(1/4)), each divided
	 * by the anisotropy of the dimension (the voxel size relative to the reference axis, DownsampleTools.anisotropy; null = isotropic in
	 * pixels, bit-identical to the code before the anisotropy existed, as is an anisotropy of 1); applied is the target
	 * minus the blur the image carries (0.5 px) in quadrature, and a target below that blur gives 0, nothing is applied
	 * in that dimension (the convention of the scale space, DoGScaleSpace.computeSigmaDiff)
	 *
	 * @return { sigma1 per dimension, sigma2 per dimension } and 1 / ( k - 1 ), the normalization of the DoG
	 */
	public static Pair<double[][], Float > computeSigmas( final float initialSigma, final double[] anisotropy, final int n )
	{
		return computeSigmas( initialSigma, LaPlaceFunctions.computeK( 4 ), anisotropy, n );
	}

	/**
	 * The two Gaussian sigmas of the DoG per dimension for any ratio k of the two Gaussians (the DoG uses 2^(1/4), the
	 * finest level of a scale space 2^(1/steps)), see computeSigmas( initialSigma, anisotropy, n ); an anisotropy with
	 * more dimensions than the image (a 2d preview of a 3d view) is cut to the image
	 */
	public static Pair<double[][], Float > computeSigmas( final float initialSigma, final float k, final double[] anisotropy, final int n )
	{
		final float K_MIN1_INV = LaPlaceFunctions.computeKWeight(k);
		final int steps = 3;
		final float imageSigma = 0.5f;

		if ( anisotropy != null && anisotropy.length < n )
			throw new IllegalArgumentException( "The anisotropy has " + anisotropy.length + " dimensions, the image " + n + "." );

		//
		// Compute the Sigmas for the gaussian convolution
		//
		final double[][] sigma = new double[2][ n ];
		final float[] sigmaStepsX = LaPlaceFunctions.computeSigma( steps, k, initialSigma );

		for ( int d = 0; d < n; ++d )
		{
			if ( anisotropy == null || anisotropy[ d ] == 1.0 )
			{
				final float[] sigmaStepsDiffX = LaPlaceFunctions.computeSigmaDiff( sigmaStepsX, imageSigma );

				sigma[0][ d ] = sigmaStepsDiffX[0];
				sigma[1][ d ] = sigmaStepsDiffX[1];
			}
			else
			{
				if ( !( anisotropy[ d ] > 0 ) || Double.isInfinite( anisotropy[ d ] ) )
					throw new IllegalArgumentException( "The anisotropy must be positive and finite in every dimension, but is " + Util.printCoordinates( anisotropy ) + "." );

				for ( int i = 0; i < 2; ++i )
				{
					final float target = (float)( sigmaStepsX[ i ] / anisotropy[ d ] );

					sigma[ i ][ d ] = target <= imageSigma ? 0.0 : LaPlaceFunctions.getDiffSigma( imageSigma, target );
				}
			}
		}

		return new ValuePair<>( sigma, K_MIN1_INV );
	}
	public static ArrayList<SimplePeak> findPeaks( final RandomAccessibleInterval< FloatType > laPlace, final RandomAccessibleInterval< FloatType > laPlaceMask, final float minValue, final ExecutorService service )
	{
		final Interval interval = Intervals.expand( laPlace, -1 );

		// create a view on the source with this interval
		final RandomAccessibleInterval< FloatType > source = Views.interval( laPlace, interval );
		final RandomAccessibleInterval< FloatType > mask;

		if ( laPlaceMask == null )
			mask = null;
		else
			mask = Views.interval( laPlaceMask, interval );

		long numPixels = 1;

		for ( int d = 0; d < source.numDimensions(); ++d )
			numPixels *= source.dimension( d );

		final int numDimensions = source.numDimensions();
		final Vector< ImagePortion > portions = FusionTools.divideIntoPortions( numPixels );
		final ArrayList< Callable< ArrayList< SimplePeak > > > tasks = new ArrayList<>();

		for ( final ImagePortion portion : portions )
		{
			tasks.add( new Callable< ArrayList< SimplePeak > >()
			{
				@Override
				public ArrayList< SimplePeak > call() throws Exception
				{
	            	final ArrayList<SimplePeak> myPeaks = new ArrayList<>();

					final Cursor< FloatType > center = Views.flatIterable( source ).localizingCursor();
					final Cursor< FloatType > centerMask;
					
					if ( mask == null )
						centerMask = null;
					else
						centerMask = Views.flatIterable( mask ).localizingCursor();

					 // instantiate a RectangleShape to access rectangular local neighborhoods
			        // of radius 1 (that is 3x3x...x3 neighborhoods), skipping the center pixel
			        // (this corresponds to an 8-neighborhood in 2d or 26-neighborhood in 3d, ...)
			        final RectangleShape shape = new RectangleShape( 1, true );

			        final Cursor< Neighborhood< FloatType >> neighborhoodCursor = shape.neighborhoods( source ).cursor();

			        final Cursor< Neighborhood< FloatType >> neighborhoodCursorMask;
			        if ( mask == null )
			        	neighborhoodCursorMask = null;
			        else
			        	neighborhoodCursorMask = shape.neighborhoods( mask ).cursor();

					center.jumpFwd( portion.getStartPosition() );
					neighborhoodCursor.jumpFwd( portion.getStartPosition() );
					if ( centerMask != null )
					{
						centerMask.jumpFwd( portion.getStartPosition() );
						neighborhoodCursorMask.jumpFwd( portion.getStartPosition() );
					}

	            	final int[] position = new int[ numDimensions ];

			        for ( int l = 0; l < portion.getLoopSize(); ++l )
	                {
			        	final FloatType centerValue = center.next();
			        	final Neighborhood< FloatType > neighborhood = neighborhoodCursor.next();
			        	
			        	// it can never be a desired peak if its outside the mask (or any pixel of the 3x3..3 neighborhood
                		if ( centerMask != null )
                		{
			        		centerMask.fwd();
			        		final Neighborhood< FloatType > neighborhoodMask = neighborhoodCursorMask.next();

			        		if ( centerMask.get().get() <= 0.0 )
                				continue;
                			
                			boolean outside = false;
                			for ( final FloatType value : neighborhoodMask )
                				if ( value.get() <= 0 )
                				{
                					outside = true;
                					break;
                				}

                			if ( outside )
                				continue;
                		}

			        	// it can never be a desired peak as it is too low
                		if ( Math.abs( centerValue.get() ) < minValue )
            				continue;

            			// we have to compare for example 26 neighbors in the 3d case (3^3 - 1) relative to the current position
            			final SpecialPoint specialPoint = isSpecialPoint( neighborhood.cursor(), centerValue.get() ); 

			        	center.localize( position );

            			if ( specialPoint == SpecialPoint.MIN )
            				myPeaks.add( new SimplePeak( position, Math.abs( centerValue.get() ), true, false ) ); //( position, currentValue, specialPoint ) );
            			else if ( specialPoint == SpecialPoint.MAX )
            				myPeaks.add( new SimplePeak( position, Math.abs( centerValue.get() ), false, true ) ); //( position, currentValue, specialPoint ) );
	                }

            		return myPeaks;
	    		}
			} );
		}

		// put together the list from the various threads	
		final ArrayList<SimplePeak> dogPeaks = new ArrayList<SimplePeak>();

		//final ExecutorService taskExecutor = DeconViews.createExecutorService();

		try
		{
			for ( final Future< ArrayList< SimplePeak > > future : service.invokeAll( tasks ) )
				dogPeaks.addAll( future.get() );
		}
		catch ( InterruptedException | ExecutionException e )
		{
			e.printStackTrace();
		}

		//taskExecutor.shutdown();

		return dogPeaks;
	}

	/**
	 * findPeaks with a mask that is asked per tile: the same peaks in the same order as the variant above finds with
	 * the mask as an image (a peak is a pixel that is valid, whose direct neighbours are all valid, with |value| &gt;=
	 * minValue that is an extremum of its 3x3x..x3 neighbourhood), but a tile without a valid pixel is not looked at
	 * (the DoG is not computed there), a tile that is entirely valid is searched without reading the mask, and in the
	 * other tiles the DoG is only read at the pixels that can be a peak.
	 *
	 * @param laPlace - the DoG; its outermost pixels are not searched
	 * @param mask - the mask in the coordinates of the DoG; it can have fewer dimensions than the DoG (a stack of DoG
	 * 		levels, whose last dimension is the scale: the mask of the image holds for every level)
	 * @param minValue - the minimal |value| of a peak
	 * @param tileSize - the size of the tiles (e.g. the blocks the DoG is computed in)
	 * @param service - the executor, one task per tile
	 * @return the peaks in the order of the pixels (the first dimension runs fastest)
	 */
	public static ArrayList< SimplePeak > findPeaks( final RandomAccessibleInterval< FloatType > laPlace, final BinaryMask mask, final float minValue, final int[] tileSize, final ExecutorService service )
	{
		final int n = laPlace.numDimensions();
		final int m = mask.numDimensions();

		final ArrayList< SimplePeak > dogPeaks = new ArrayList<>();
		final Interval interval = Intervals.expand( laPlace, -1 );

		if ( Intervals.isEmpty( interval ) )
			return dogPeaks;

		final ArrayList< Callable< ArrayList< SimplePeak > > > tasks = new ArrayList<>();

		// tiles in the dimensions of the mask, a further dimension (the scale) is not cut
		for ( final FinalInterval tile : BinaryMask.tiles( interval, Arrays.copyOf( tileSize, Math.min( tileSize.length, m ) ) ) )
			tasks.add( () -> findPeaksInTile( laPlace, mask, tile, minValue ) );

		try
		{
			for ( final Future< ArrayList< SimplePeak > > future : service.invokeAll( tasks ) )
				dogPeaks.addAll( future.get() );
		}
		catch ( InterruptedException | ExecutionException e )
		{
			throw new RuntimeException( "Could not detect the peaks: " + e, e );
		}

		// the order of the pixels, as the search without tiles finds them
		dogPeaks.sort( ( a, b ) ->
		{
			for ( int d = n - 1; d >= 0; --d )
				if ( a.location[ d ] != b.location[ d ] )
					return Integer.compare( a.location[ d ], b.location[ d ] );

			return 0;
		} );

		return dogPeaks;
	}

	/**
	 * The peaks of one tile, see findPeaks with a BinaryMask
	 *
	 * @param tile - the pixels to search, inside the DoG without its outermost pixels
	 */
	protected static ArrayList< SimplePeak > findPeaksInTile( final RandomAccessibleInterval< FloatType > laPlace, final BinaryMask mask, final Interval tile, final float minValue )
	{
		final int n = tile.numDimensions();
		final int m = mask.numDimensions();

		final ArrayList< SimplePeak > peaks = new ArrayList<>();

		// the tile in the dimensions of the mask
		final long[] maskMin = new long[ m ], maskMax = new long[ m ];

		for ( int d = 0; d < m; ++d )
		{
			maskMin[ d ] = tile.min( d );
			maskMax[ d ] = tile.max( d );
		}

		final FinalInterval maskTile = new FinalInterval( maskMin, maskMax );

		if ( mask.validity( maskTile ) == Validity.ALL_INVALID )
			return peaks;

		// a peak is a valid pixel whose direct neighbours are all valid: null = every pixel of the tile
		final FinalInterval expanded = Intervals.expand( maskTile, 1 );
		final int[] maskSize = BinaryMask.size( maskTile );
		byte[] candidates = null;

		if ( mask.validity( expanded ) != Validity.ALL_VALID )
		{
			final int[] one = new int[ m ];
			Arrays.fill( one, 1 );

			candidates = new byte[ BinaryMask.numElements( maskSize ) ];
			BinaryMask.erode( mask.read( expanded ), BinaryMask.size( expanded ), one, candidates );

			final Validity validity = BinaryMask.validity( candidates );

			if ( validity == Validity.ALL_INVALID )
				return peaks;
			else if ( validity == Validity.ALL_VALID )
				candidates = null;
		}

		final RandomAccess< FloatType > center = laPlace.randomAccess();
		final RandomAccess< Neighborhood< FloatType > > neighborhoods = new RectangleShape( 1, true ).neighborhoodsRandomAccessible( laPlace ).randomAccess();

		final int[] size = BinaryMask.size( tile );
		final int rows = BinaryMask.numElements( size ) / size[ 0 ];
		final int maskRows = BinaryMask.numElements( maskSize ) / maskSize[ 0 ];

		final long[] position = tile.minAsLongArray();
		final int[] location = new int[ n ];
		final int[] i = new int[ n ];

		for ( int row = 0; row < rows; ++row )
		{
			// the mask is the same for every position of a further dimension
			final int first = ( row % maskRows ) * size[ 0 ];
			boolean positioned = false;

			for ( int x = 0; x < size[ 0 ]; ++x )
			{
				if ( candidates != null && candidates[ first + x ] == 0 )
				{
					positioned = false;
					continue;
				}

				position[ 0 ] = tile.min( 0 ) + x;

				if ( positioned )
				{
					center.fwd( 0 );
				}
				else
				{
					center.setPosition( position );
					positioned = true;
				}

				final float value = center.get().get();

				// it can never be a desired peak as it is too low
				if ( Math.abs( value ) < minValue )
					continue;

				neighborhoods.setPosition( position );

				final SpecialPoint specialPoint = isSpecialPoint( neighborhoods.get().cursor(), value );

				if ( specialPoint == SpecialPoint.INVALID )
					continue;

				for ( int d = 0; d < n; ++d )
					location[ d ] = (int)position[ d ];

				if ( specialPoint == SpecialPoint.MIN )
					peaks.add( new SimplePeak( location, Math.abs( value ), true, false ) );
				else
					peaks.add( new SimplePeak( location, Math.abs( value ), false, true ) );
			}

			for ( int d = 1; d < n; ++d )
			{
				if ( ++i[ d ] < size[ d ] )
				{
					++position[ d ];
					break;
				}

				i[ d ] = 0;
				position[ d ] = tile.min( d );
			}
		}

		return peaks;
	}

	final protected static SpecialPoint isSpecialPoint( final Cursor< FloatType > neighborhoodCursor, final float centerValue )
	{
		boolean isMin = true;
		boolean isMax = true;
				
		while ( (isMax || isMin) && neighborhoodCursor.hasNext() )
		{			
			neighborhoodCursor.fwd();
			
			final double value = neighborhoodCursor.get().getRealDouble(); 
			
			// it can still be a minima if the current value is bigger/equal to the center value
			isMin &= (value >= centerValue);
			
			// it can still be a maxima if the current value is smaller/equal to the center value
			isMax &= (value <= centerValue);
		}		
		
		// this mixup is intended, a minimum in the 2nd derivation is a maxima in image space and vice versa
		if ( isMin )
			return SpecialPoint.MAX;
		else if ( isMax )
			return SpecialPoint.MIN;
		else
			return SpecialPoint.INVALID;
	}

	public static final <T extends Type<T>> void copy(
			final RandomAccessible<? extends T> source,
			final RandomAccessibleInterval<T> target) {

		Views.flatIterable(Views.interval(Views.pair(source, target), target)).forEach(
				pair -> pair.getB().set(pair.getA()));
	}

	public static < T extends RealType< T > > float[] minMax( final RandomAccessibleInterval< T > img, final RandomAccessibleInterval< T > mask, final ExecutorService service )
	{
		final IterableInterval< T > iterable = Views.iterable( img );

		// split up into many parts for multithreading
		final Vector< ImagePortion > portions = FusionTools.divideIntoPortions( iterable.size() );

		// set up executor service
		//final ExecutorService taskExecutor = Executors.newFixedThreadPool( Threads.numThreads() );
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
							final RandomAccess< T > r = mask.randomAccess();

							for ( long j = 0; j < portion.getLoopSize(); ++j )
							{
								final float v = c.next().getRealFloat();
								r.setPosition( c );
								
								if ( r.get().getRealDouble() > 0 )
								{
									min = Math.min( min, v );
									max = Math.max( max, v );
								}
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
			IOFunctions.println( "Failed to compute masked min/max: " + e );
			e.printStackTrace();
			return null;
		}

		//taskExecutor.shutdown();
		
		return new float[]{ min, max };
	}

	public static RandomAccessibleInterval< FloatType > computeGaussCUDA(
			final RandomAccessibleInterval< FloatType > inputFloatNonZeroMin,
			final double[] sigma,
			final CUDASeparableConvolution cuda,
			final CUDADevice cudaDevice,
			final boolean accurateCUDA,
			final double percentGPUMem )
	{
		final long[] offset = inputFloatNonZeroMin.minAsLongArray();
		final RandomAccessibleInterval< FloatType > inputFloat = Views.zeroMin( inputFloatNonZeroMin );
		final Img<FloatType> result;
		final CUDASeparableConvolutionFunctions cudaconvolve =  new CUDASeparableConvolutionFunctions( cuda, cudaDevice.getDeviceId() );

		// do not operate at the edge, 80% of the memory is a good idea I think
		final long memAvail = Math.round( cudaDevice.getFreeDeviceMemory() * ( percentGPUMem / 100.0 ) );
		final long imgBytes = numPixels( inputFloat, accurateCUDA, sigma ) * 4 * 2; // float, two images on the card at once

		final long[] numBlocksDim = net.imglib2.util.Util.int2long( computeNumBlocksDim( memAvail, imgBytes, percentGPUMem, inputFloat.numDimensions(), "CUDA-Device " + cudaDevice.getDeviceId() ) );
		final BlockGenerator< Block > generator;

		if ( accurateCUDA )
			generator = new BlockGeneratorVariableSizePrecise( numBlocksDim );
		else
			generator = new BlockGeneratorVariableSizeSimple( numBlocksDim );

		final List< Block > blocks = generator.divideIntoBlocks( inputFloat.dimensionsAsLongArray(), getKernelSize( sigma ) );

		if ( !accurateCUDA && blocks.size() == 1 /*&& ArrayImg.class.isInstance( inputFloat )*/ )
		{
			result =  new ArrayImgFactory<FloatType>( new FloatType() ).create( inputFloat );

			IOFunctions.println( "Conovlving image as one single block." );
			long time = System.currentTimeMillis();

			// copy the only directly into the result
			blocks.get( 0 ).copyBlock( inputFloat, result );
			long copy = System.currentTimeMillis();
			IOFunctions.println( "Copying data took " + ( copy - time ) + "ms" );

			// convolve
			final float[] resultF = ((FloatArray)((ArrayImg< net.imglib2.type.numeric.real.FloatType, ? > )result).update( null ) ).getCurrentStorageArray();
			cudaconvolve.gauss( resultF, getImgSizeInt( result ), sigma, OutOfBounds.EXTEND_BORDER_PIXELS, 0 );
			IOFunctions.println( "Convolution took " + ( System.currentTimeMillis() - copy ) + "ms using device=" + cudaDevice.getDeviceName() + " (id=" + cudaDevice.getDeviceId() + ")" );

			// no copy back required
		}
		else
		{
			final RandomAccessible< FloatType > input;

			if ( accurateCUDA )
				input = Views.extendMirrorSingle( inputFloat );
			else
				input = inputFloat;

			result =  new CellImgFactory<FloatType>( new FloatType() ).create( inputFloat );

			for( final Block block : blocks )
			{
				//long time = System.currentTimeMillis();
				final ArrayImg< FloatType, FloatArray > imgBlock = ArrayImgs.floats( block.getBlockSize() );

				// copy the block
				block.copyBlock( input, imgBlock );
				//long copy = System.currentTimeMillis();
				//IOFunctions.println( "Copying block took " + ( copy - time ) + "ms" );

				// convolve
				final float[] imgBlockF = ((FloatArray)((ArrayImg< net.imglib2.type.numeric.real.FloatType, ? > )imgBlock).update( null ) ).getCurrentStorageArray();
				cudaconvolve.gauss( imgBlockF, getImgSizeInt( imgBlock ), sigma, OutOfBounds.EXTEND_BORDER_PIXELS, 0 );
				//long convolve = System.currentTimeMillis();
				//IOFunctions.println( "Convolution took " + ( convolve - copy ) + "ms using device=" + cudaDevice.getDeviceName() + " (id=" + cudaDevice.getDeviceId() + ")" );

				// no copy back required
				block.pasteBlock( result, imgBlock );
				//IOFunctions.println( "Pasting block took " + ( System.currentTimeMillis() - convolve ) + "ms" );
			}
		}

		if ( Views.isZeroMin( inputFloatNonZeroMin ) )
			return result;
		else
			return Views.translate( result, offset );
	}

	public static int[] getImgSizeInt( final Interval img )
	{
		final int[] dim = new int[ img.numDimensions() ];
		for ( int d = 0; d < img.numDimensions(); ++d )
			dim[ d ] = (int)img.dimension( d );
		return dim;
	}


	protected static long[] getKernelSize( final double[] sigma )
	{
		final long[] dim = new long[ sigma.length ];
		for ( int d = 0; d < sigma.length; ++d )
			dim[ d ] = Util.createGaussianKernel1DDouble( sigma[ d ], false ).length;
		return dim;
	}

	public static int[] computeNumBlocksDim( final long memAvail, final long memReq, final double percentGPUMem, final int n, final String start )
	{
		final int numBlocks = (int)( memReq / memAvail + Math.min( 1, memReq % memAvail ) );
		final double blocksPerDim = Math.pow( numBlocks, 1 / n );

		final int[] numBlocksDim = new int[ n ];

		for ( int d = 0; d < numBlocksDim.length; ++d )
			numBlocksDim[ d ] = (int)Math.round( Math.floor( blocksPerDim ) ) + 1;

		int numBlocksCurrent;
		
		do
		{
			numBlocksCurrent = numBlocks( numBlocksDim );

			for ( int d = 0; d < numBlocksDim.length; ++d )
			{
				++numBlocksDim[ d ];
				reduceBlockNumbers( numBlocksDim, numBlocks );
			}
			
			
		}
		while ( numBlocks( numBlocksDim ) < numBlocksCurrent );

		if ( start != null )
		{
			String out =
					start + ", mem=" + memAvail / (1024*1024) + 
					"MB (" + Math.round( percentGPUMem / 100 ) + "%), required mem=" + memReq / (1024*1024) + "MB, need to split up into " + numBlocks + " blocks: ";

			for ( int d = 0; d < numBlocksDim.length; ++d )
			{
				out += numBlocksDim[ d ];
				if ( d != numBlocksDim.length - 1 )
					out += "x";
			}

			IOFunctions.println( out );
		}
		return numBlocksDim;
	}

	protected static void reduceBlockNumbers( final int[] numBlocksDim, final int numBlocks )
	{
		boolean reduced;

		do
		{
			reduced = false;

			for ( int d = numBlocksDim.length - 1; d >= 0 ; --d )
			{
				if ( numBlocksDim[ d ] > 1 )
				{
					--numBlocksDim[ d ];

					if ( numBlocks( numBlocksDim ) < numBlocks )
						++numBlocksDim[ d ];
					else
						reduced = true;
				}
			}
		}
		while ( reduced );
	}

	protected static int numBlocks( final int[] numBlocksDim )
	{
		int numBlocks = 1;

		for ( int d = 0; d < numBlocksDim.length; ++d )
			numBlocks *= numBlocksDim[ d ];

		return numBlocks;
	}

	protected static long numPixels( final Dimensions dim, final boolean accurate, final double[] sigma )
	{
		if ( accurate )
		{
			long size = 1;

			for ( int d = 0; d < dim.numDimensions(); ++d )
				size *= dim.dimension( d ) + Util.createGaussianKernel1DDouble( sigma[ d ], false ).length - 1;

			return size;
		}
		else
		{
			long numPixels = dim.dimension( 0 );

			for ( int d = 1; d <= dim.numDimensions(); ++d )
				numPixels *= dim.dimension( d );

			return numPixels;
		}
	}
}
