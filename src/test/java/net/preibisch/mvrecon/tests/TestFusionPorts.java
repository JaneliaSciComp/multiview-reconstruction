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
package net.preibisch.mvrecon.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import ij.ImagePlus;
import mpicbg.spim.data.legacy.LegacyImgLoader;
import mpicbg.spim.data.legacy.LegacyImgLoaderWrapper;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.Cursor;
import net.imglib2.Dimensions;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.blocks.PrimitiveBlocks;
import net.imglib2.converter.Converters;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgFactory;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.display.imagej.ImageJFunctions;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Pair;
import net.imglib2.util.Util;
import net.imglib2.util.ValuePair;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.SimulateUtil;
import net.preibisch.mvrecon.fiji.plugin.interestpointdetection.DifferenceOfGaussianGUI;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.explorer.popup.DisplayFusedImagesPopup;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxMaximal;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxMinFilterThreshold;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.blk.BlkViews;
import net.preibisch.mvrecon.process.fusion.transformed.FusedRandomAccessibleInterval;
import net.preibisch.mvrecon.process.fusion.transformed.TransformView;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import net.preibisch.mvrecon.process.fusion.transformed.TransformWeight;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.process.quality.FRCRealRandomAccessible;
import net.preibisch.mvrecon.process.quality.FRCTools;
import net.preibisch.mvrecon.tests.OldFusion.Difference;

/**
 * The three users of the old virtual fusion that were ported to the block-based fusion, each against what the old
 * code computed (re-created from the old building blocks, {@link OldFusion}): the bounding box by minimum filter and
 * threshold, the fused group of the interactive preview of the detection, and the fused quality (FRC) images.
 * <p>
 * For why the two fusions are not bit-identical see {@link TestBlkViews}; the fused images differ visibly only in the
 * few pixels at the rim of the fused data where all views are at the very beginning of their blending ramps.
 */
@SuppressWarnings( "deprecation" ) // the old building blocks are deprecated, they stay for BigStitcher
public class TestFusionPorts
{
	private SpimData2 spimData;
	private List< ViewId > viewIds;

	@BeforeEach
	public void setUp()
	{
		spimData = SimulateUtil.setUp();
		viewIds = new ArrayList<>( spimData.getSequenceDescription().getViewDescriptions().keySet() );
		Collections.sort( viewIds );

		// the simulated views are all at the same place
		OldFusion.registerDifferently( spimData, viewIds );
	}

	/**
	 * {@link BoundingBoxMinFilterThreshold} on views that show a solid object on a background (the minimum filter
	 * removes beads): with a threshold above the background the bounding box is the one of the object, with a
	 * threshold below it the one of the area the views cover.
	 */
	@Test
	public void boundingBoxMinFilterThreshold()
	{
		// { background [%], size of the objects to discard, downsampling }
		boundingBoxMinFilterThreshold( withObject( spimData ), new double[][] { { 40, 8, 2 }, { 3, 8, 2 }, { 40, 6, 1 }, { 30, 12, 3 } } );
	}

	private void boundingBoxMinFilterThreshold( final SpimData2 data, final double[][] parameters )
	{
		final ExecutorService service = Executors.newFixedThreadPool( 4 );
		final boolean is2d = data.getSequenceDescription().getViewDescription( viewIds.get( 0 ) ).getViewSetup().getSize().dimension( 2 ) == 1;

		try
		{
			for ( final double[] p : parameters )
			{
				final double background = p[ 0 ];
				final int discardedObjectSize = ( int )p[ 1 ];
				final int downsampling = ( int )p[ 2 ];

				// what estimate() did with the old fusion
				final BoundingBox maxBB = new BoundingBoxMaximal( viewIds, data ).estimate( "max" );
				final Interval maxBBDS = FusionTools.createDownsampledBoundingBox( maxBB, downsampling ).getA();

				final HashMap< ViewId, AffineTransform3D > registrations =
						TransformVirtual.adjustAllTransforms( viewIds, data.getViewRegistrations().getViewRegistrations(), Double.NaN, downsampling );

				final RandomAccessibleInterval< FloatType > oldFused = OldFusion.fuseAvgBlend(
						data.getSequenceDescription().getImgLoader(),
						registrations,
						data.getSequenceDescription().getViewDescriptions(),
						viewIds, 1, maxBBDS );

				Img< FloatType > img = FusionTools.copyImgNoTranslation( oldFused, new ArrayImgFactory<>( new FloatType() ), new FloatType(), service );

				final float[] minmax = FusionTools.minMax( img );
				final int radiusMin = discardedObjectSize / 2;
				final int effR = Math.max( radiusMin / downsampling, 1 );
				final double threshold = ( minmax[ 1 ] - minmax[ 0 ] ) * ( background / 100.0 ) + minmax[ 0 ];

				img = BoundingBoxMinFilterThreshold.computeLazyMinFilter( img, effR );

				final int[] min = new int[ 3 ];
				final int[] max = new int[ 3 ];

				assertTrue( BoundingBoxMinFilterThreshold.computeBoundingBox( img, threshold, min, max ) );

				for ( int d = 0; d < 3; ++d )
				{
					min[ d ] = min[ d ] * downsampling + maxBB.getMin()[ d ] - ( int )( radiusMin * 3.0 );
					max[ d ] = max[ d ] * downsampling + maxBB.getMin()[ d ] + ( int )( radiusMin * 3.0 );
				}

				// the ported class
				final BoundingBoxMinFilterThreshold estimation = new BoundingBoxMinFilterThreshold(
						data, service, viewIds, new ArrayImgFactory<>( new FloatType() ), background, discardedObjectSize, false, downsampling );

				final BoundingBox bb = estimation.estimate( "test" );

				System.out.println( "bounding box, background=" + background + "%, discarded object size=" + discardedObjectSize + ", downsampling=" + downsampling +
						": old [" + Util.printCoordinates( min ) + "] >> [" + Util.printCoordinates( max ) + "], new " + bb +
						"; intensities old " + minmax[ 0 ] + " to " + minmax[ 1 ] + ", new " + estimation.getMinIntensity() + " to " + estimation.getMaxIntensity() +
						"; maximal " + maxBB );

				assertNotNull( bb );
				assertEquals( "test", bb.getTitle() );

				// there is a box; above the background it is the one of the object, smaller than the maximal one. (Not for 2d
				// views: the minimum filter also runs along z, where there is nothing but the one plane, so that no pixel is
				// left above the threshold and min and max of the box are those of an empty one, before and after the port.)
				if ( is2d )
				{
					assertTrue( max[ 0 ] < min[ 0 ] && max[ 1 ] < min[ 1 ] );
				}
				else
				{
					for ( int d = 0; d < 3; ++d )
					{
						assertTrue( max[ d ] - min[ d ] > 20, "dimension " + d );
						assertTrue( background < 10 || ( min[ d ] > maxBB.min( d ) + 10 && max[ d ] < maxBB.max( d ) - 10 ), "dimension " + d );
					}
				}

				// measured: identical for all parameters (the tolerance is one pixel of the downsampled image)
				for ( int d = 0; d < 3; ++d )
				{
					assertEquals( min[ d ], bb.getMin()[ d ], downsampling, "min of dimension " + d );
					assertEquals( max[ d ], bb.getMax()[ d ], downsampling, "max of dimension " + d );
				}

				// the range of the fused image, which the threshold is relative to: the minimum is 0 for both, the maximum
				// differs by up to 0.6% (measured 1022.06 and 1016.26 at a downsampling of 3, 1026.68 and 1022.31 at 2, the
				// same at 1): downsampled, the blending range is longer than these views, the weights are small everywhere
				assertEquals( minmax[ 0 ], estimation.getMinIntensity() );
				assertEquals( minmax[ 1 ], estimation.getMaxIntensity(), 0.01 * minmax[ 1 ] );
			}
		}
		finally
		{
			service.shutdown();
		}
	}

	/**
	 * The same dataset with other images: a solid ellipsoid with a soft edge and some texture on a background of 100,
	 * in every view at its center (the views are registered differently, so their objects overlap partly).
	 */
	private static SpimData2 withObject( final SpimData2 data )
	{
		final SequenceDescription seq = data.getSequenceDescription();

		final LegacyImgLoader< UnsignedShortType > legacy = new LegacyImgLoader< UnsignedShortType >()
		{
			final Map< Integer, Img< UnsignedShortType > > images = new HashMap<>();

			@Override
			public synchronized RandomAccessibleInterval< UnsignedShortType > getImage( final ViewId view )
			{
				return images.computeIfAbsent( view.getViewSetupId(), setup ->
				{
					final long[] size = seq.getViewSetups().get( setup ).getSize().dimensionsAsLongArray();
					final Img< UnsignedShortType > img = ArrayImgs.unsignedShorts( size );
					final Cursor< UnsignedShortType > c = img.localizingCursor();

					while ( c.hasNext() )
					{
						c.fwd();

						// distance to the center in units of the radii (0.3 of the image size)
						double r = 0;
						for ( int d = 0; d < 3; ++d )
						{
							final double x = ( c.getDoublePosition( d ) - ( size[ d ] - 1 ) / 2.0 ) / ( 0.3 * size[ d ] );
							r += x * x;
						}

						final double object = Math.max( 0, Math.min( 1, ( 1 - Math.sqrt( r ) ) * 5 ) );
						final double texture = 30 * Math.sin( c.getDoublePosition( 0 ) / 5.0 + setup ) * Math.cos( c.getDoublePosition( 1 ) / 7.0 );

						c.get().set( ( int )Math.round( 100 + object * ( 900 + texture ) ) );
					}

					return img;
				} );
			}

			@Override
			public UnsignedShortType getImageType() { return new UnsignedShortType(); }

			@Override
			public RandomAccessibleInterval< FloatType > getFloatImage( final ViewId view, final boolean normalize )
			{
				throw new UnsupportedOperationException();
			}

			@Override
			public Dimensions getImageSize( final ViewId view ) { return new FinalDimensions( getImage( view ).dimensionsAsLongArray() ); }

			@Override
			public VoxelDimensions getVoxelSize( final ViewId view ) { return seq.getViewSetups().get( view.getViewSetupId() ).getVoxelSize(); }
		};

		final ImgLoader loader = new LegacyImgLoaderWrapper<>( legacy );
		final SequenceDescription withObject = new SequenceDescription( seq.getTimePoints(), seq.getViewSetupsOrdered(), loader, seq.getMissingViews() );

		return new SpimData2( data.getBasePathURI(), withObject, data.getViewRegistrations(), new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
	}

	/** the dialog of the detection that fuses a group for its interactive preview, without the dialog that selects the group */
	private static class Preview extends DifferenceOfGaussianGUI
	{
		final SpimData2 data;
		final Group< ViewDescription > group;

		// what the fusion was asked for
		Map< ViewId, AffineTransform3D > registrations;
		Collection< ? extends ViewId > views;
		Interval boundingBox;

		Preview( final SpimData2 spimData, final List< ViewId > viewIds, final long[] downsampling, final int fuseFrom, final int fuseTo )
		{
			super( spimData, viewIds );

			this.data = spimData;
			this.group = new Group<>();
			for ( final ViewId viewId : viewIds )
				this.group.getViews().add( spimData.getSequenceDescription().getViewDescription( viewId ) );

			this.downsampling = downsampling;
			this.anisotropyZ = 1.0;
			this.minIntensity = 0;
			this.maxIntensity = 2000;
			this.fuseFrom = fuseFrom;
			this.fuseTo = fuseTo;
		}

		@Override
		protected Group< ViewDescription > getGroupSelection( final String dialogHeader, final String text, final List< Group< ViewDescription > > groups )
		{
			return group;
		}

		@Override
		protected RandomAccessibleInterval< FloatType > fuseGroup(
				final ImgLoader imgLoader,
				final Map< ViewId, AffineTransform3D > registrations,
				final Map< ViewId, ViewDescription > viewDescriptions,
				final Collection< ? extends ViewId > views,
				final Interval boundingBox )
		{
			this.registrations = new HashMap<>();
			registrations.forEach( ( viewId, t ) -> this.registrations.put( viewId, t.copy() ) );
			this.views = new ArrayList<>( views );
			this.boundingBox = new FinalInterval( boundingBox );

			return super.fuseGroup( imgLoader, registrations, viewDescriptions, views, boundingBox );
		}

		ImagePlus open()
		{
			return getGroupedImagePlusForInteractive( "test" );
		}

		/** fuses what the last call of open() fused, in another bounding box */
		RandomAccessibleInterval< FloatType > fuse( final Interval boundingBox )
		{
			return super.fuseGroup( data.getSequenceDescription().getImgLoader(), registrations, data.getSequenceDescription().getViewDescriptions(), views, boundingBox );
		}
	}

	/**
	 * {@code DifferenceOfGUI.getGroupedImagePlusForInteractive}: the fused image of a group of views that the
	 * interactive preview of the detection shows, at the resolution of the dialog, whole and cropped in z.
	 */
	@Test
	public void groupedImageForInteractive()
	{
		// { downsampling x, y, z, fuse from [%], fuse to [%] }
		groupedImageForInteractive( spimData, new long[][] { { 1, 1, 1, 0, 100 }, { 2, 2, 1, 0, 100 }, { 2, 2, 2, 20, 70 } }, 100000 );
	}

	private void groupedImageForInteractive( final SpimData2 spimData, final long[][] parameters, final int minNumPixels )
	{
		for ( final long[] p : parameters )
		{
			// the method changes the models of the registrations (until they are updated again)
			final Preview preview = new Preview( spimData, viewIds, new long[] { p[ 0 ], p[ 1 ], p[ 2 ] }, ( int )p[ 3 ], ( int )p[ 4 ] );
			final ImagePlus imp = preview.open();

			assertNotNull( imp );
			assertNotNull( preview.boundingBox );
			assertEquals( viewIds.size(), preview.views.size() );

			// the planes of the ImagePlus
			final RandomAccessibleInterval< FloatType > fused = imp.getStackSize() == 1 ? Views.addDimension( ImageJFunctions.wrapFloat( imp ), 0, 0 ) : ImageJFunctions.wrapFloat( imp );

			assertEquals( 0, imp.getDisplayRangeMin() );
			assertEquals( 2000, imp.getDisplayRangeMax() );

			// what the old fusion made of the same views, transformations and bounding box
			final RandomAccessibleInterval< FloatType > oldFused = OldFusion.fuseAvgBlend(
					spimData.getSequenceDescription().getImgLoader(),
					preview.registrations,
					spimData.getSequenceDescription().getViewDescriptions(),
					preview.views,
					DisplayFusedImagesPopup.defaultInterpolation,
					preview.boundingBox );

			// the bounding box, for 2d views its plane z = 0
			final boolean is2d = spimData.getSequenceDescription().getViewDescription( viewIds.get( 0 ) ).getViewSetup().getSize().dimension( 2 ) == 1;

			assertEquals( is2d ? 1 : preview.boundingBox.dimension( 2 ), fused.dimension( 2 ) );
			assertArrayEquals( oldFused.dimensionsAsLongArray(), fused.dimensionsAsLongArray() );

			final RandomAccessibleInterval< FloatType > sumOfWeights = OldFusion.sumOfBlendingWeights(
					spimData.getSequenceDescription().getImgLoader(),
					preview.registrations,
					spimData.getSequenceDescription().getViewDescriptions(),
					preview.views,
					preview.boundingBox );

			final Difference diff = OldFusion.assertFusedAlike(
					"interactive preview of a group, downsampling=" + Util.printCoordinates( p ) + ", bounding box " + Util.printInterval( preview.boundingBox ),
					oldFused, fused, sumOfWeights );

			// measured (3d): correlation 0.9982 to 0.9991, mean abs diff 1.0e-5 to 4.8e-5 of the range; 294 of 2.7 million, 170 of
			// 685,000 and 121 of 181,000 pixels differ by more than 1% of the range, none with a sum of weights of 0.1 or more.
			// 2d: correlation 0.99998 and more, one pixel differs by more than 1% of the range
			assertTrue( diff.n > minNumPixels && diff.max > 200, diff.toString() );
			assertTrue( diff.correlation > 0.995, diff.toString() );
			assertTrue( diff.meanRel() < 1e-4, diff.toString() );
			assertTrue( diff.numAbove1Percent < 1e-3 * diff.n, diff.toString() );

			// a bounding box that no view touches (e.g. a part in z between the views) is an empty image, as it was
			final Interval nowhere = new FinalInterval( new long[] { 5000, 5000, 5000 }, new long[] { 5040, 5030, 5020 } );
			final RandomAccessibleInterval< FloatType > empty = preview.fuse( nowhere );

			assertArrayEquals( new long[ 3 ], empty.minAsLongArray() );
			assertArrayEquals( new long[] { nowhere.dimension( 0 ), nowhere.dimension( 1 ), is2d ? 1 : nowhere.dimension( 2 ) }, empty.dimensionsAsLongArray() );
			assertArrayEquals( new float[] { 0, 0 }, FusionTools.minMax( empty ) );
		}
	}

	/**
	 * A 2-dimensional dataset (the views have size 1 in z and are registered in the plane), for which the old fusion
	 * had classes of its own that ignored z: the fused group of the interactive preview (its bounding box is 2 planes
	 * thick after rounding and its registrations are not exactly 2d, as for a real dataset) and the bounding box.
	 */
	@Test
	public void twoDimensionalDataset()
	{
		final SpimData2 planes = planes( spimData, viewIds );

		// { downsampling x, y, z, fuse from [%], fuse to [%] }
		groupedImageForInteractive( planes, new long[][] { { 1, 1, 1, 0, 100 }, { 2, 2, 1, 0, 100 } }, 5000 );

		// { background [%], size of the objects to discard, downsampling }
		boundingBoxMinFilterThreshold( withObject( planes ), new double[][] { { 40, 8, 2 }, { 3, 8, 2 }, { 40, 6, 1 } } );
	}

	/**
	 * The same dataset in 2d: of every view its middle plane, an image of size 1 in z, rotated about z and shifted in
	 * the plane against the other views.
	 */
	private static SpimData2 planes( final SpimData2 data, final List< ViewId > viewIds )
	{
		final SequenceDescription seq = data.getSequenceDescription();
		final ImgLoader full = seq.getImgLoader();

		final LegacyImgLoader< UnsignedShortType > legacy = new LegacyImgLoader< UnsignedShortType >()
		{
			final Map< Integer, Img< UnsignedShortType > > images = new HashMap<>();

			@Override
			@SuppressWarnings( "unchecked" )
			public synchronized RandomAccessibleInterval< UnsignedShortType > getImage( final ViewId view )
			{
				return images.computeIfAbsent( view.getViewSetupId(), setup ->
				{
					final RandomAccessibleInterval< UnsignedShortType > volume = ( RandomAccessibleInterval< UnsignedShortType > )full.getSetupImgLoader( setup ).getImage( view.getTimePointId() );
					final Img< UnsignedShortType > img = ArrayImgs.unsignedShorts( volume.dimension( 0 ), volume.dimension( 1 ), 1 );

					final Cursor< UnsignedShortType > from = Views.flatIterable( Views.hyperSlice( volume, 2, volume.dimension( 2 ) / 2 ) ).cursor();
					for ( final UnsignedShortType to : img )
						to.set( from.next() );

					return img;
				} );
			}

			@Override
			public UnsignedShortType getImageType() { return new UnsignedShortType(); }

			@Override
			public RandomAccessibleInterval< FloatType > getFloatImage( final ViewId view, final boolean normalize )
			{
				throw new UnsupportedOperationException();
			}

			@Override
			public Dimensions getImageSize( final ViewId view ) { return new FinalDimensions( getImage( view ).dimensionsAsLongArray() ); }

			@Override
			public VoxelDimensions getVoxelSize( final ViewId view ) { return seq.getViewSetups().get( view.getViewSetupId() ).getVoxelSize(); }
		};

		final List< ViewSetup > setups = new ArrayList<>();

		for ( final ViewSetup vs : seq.getViewSetupsOrdered() )
			setups.add( new ViewSetup( vs.getId(), vs.getName(), new FinalDimensions( vs.getSize().dimension( 0 ), vs.getSize().dimension( 1 ), 1 ), vs.getVoxelSize(), vs.getTile(), vs.getChannel(), vs.getAngle(), vs.getIllumination() ) );

		final SequenceDescription planes = new SequenceDescription( seq.getTimePoints(), setups, new LegacyImgLoaderWrapper<>( legacy ), seq.getMissingViews() );

		final Map< ViewId, ViewRegistration > registrations = new HashMap<>();

		for ( int i = 0; i < viewIds.size(); ++i )
		{
			final AffineTransform3D t = new AffineTransform3D();
			t.rotate( 2, 0.12 * i );
			t.translate( 31.3 * i, -12.6 * i, 0 );

			final ViewRegistration registration = new ViewRegistration( viewIds.get( i ).getTimePointId(), viewIds.get( i ).getViewSetupId() );
			registration.preconcatenateTransform( new ViewTransformAffine( "test: view " + i, t ) );
			registration.updateModel();

			registrations.put( new ViewId( viewIds.get( i ).getTimePointId(), viewIds.get( i ).getViewSetupId() ), registration );
		}

		return new SpimData2( data.getBasePathURI(), planes, new ViewRegistrations( registrations ), new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
	}

	/**
	 * {@code FRCTools.fuseRAIs}: the fused quality images of the views. The quality image of a view is computed, not
	 * stored: every pixel has the value of the nearest location at which the Fourier ring correlation was measured,
	 * and it is 0 outside of the view. The values can be NaN (e.g. the FRC of blocks of 32 px at some locations of the
	 * simulated beads); then the fused image is NaN where a view with a weight is NaN, and only there.
	 * <p>
	 * The locations of an FFT size of 64 are such that no pixel is equally far from two of them. Where one is (FFT
	 * size 32 on these images, a pixel plane between two locations), the quality image has no defined value: the
	 * nearest neighbor search of the KDTree keeps the neighbor of its last query when another one is equally near, so
	 * the value depends on the order in which the pixels were read, for the old and the new code alike.
	 */
	@Test
	public void fuseQualityImages()
	{
		final BoundingBox bb = new BoundingBoxMaximal( viewIds, spimData ).estimate( "max" );

		final List< Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > > data = new ArrayList<>();
		final List< Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > > dataNaN = new ArrayList<>();

		for ( final ViewId viewId : viewIds )
		{
			final FRCRealRandomAccessible< FloatType > frc = FRCTools.computeFRC( viewId, spimData.getSequenceDescription().getImgLoader(), 5, 64, true );

			for ( final FloatType quality : frc.getQualityList() )
				assertTrue( quality.get() > 1 && quality.get() < 100 );

			spimData.getViewRegistrations().getViewRegistration( viewId ).updateModel();
			final AffineTransform3D model = spimData.getViewRegistrations().getViewRegistration( viewId ).getModel().copy();

			final RandomAccessibleInterval< FloatType > quality = frc.getRandomAccessibleInterval();
			data.add( new ValuePair<>( quality, model ) );

			// the same with NaN for the lower qualities (about a third of the locations of every view)
			dataNaN.add( new ValuePair<>( Converters.convert( quality, ( i, o ) -> o.set( i.get() < 12 ? Float.NaN : i.get() ), new FloatType() ), model ) );
		}

		for ( final boolean withNaN : new boolean[] { false, true } )
			for ( final double downsampling : new double[] { Double.NaN, 2.0, 4.0 } )
				for ( final int interpolation : new int[] { 1, 0 } )
				{
					final List< Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > > input = withNaN ? dataNaN : data;

					// what fuseRAIs did with the old building blocks
					final Interval bbDS = Double.isNaN( downsampling ) ? bb : TransformVirtual.scaleBoundingBox( bb, 1.0 / downsampling );

					final ArrayList< RandomAccessibleInterval< FloatType > > images = new ArrayList<>();
					final ArrayList< RandomAccessibleInterval< FloatType > > weights = new ArrayList<>();
					final ArrayList< BlockSupplier< FloatType > > newWeights = new ArrayList<>();

					for ( final Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > d : input )
					{
						AffineTransform3D model = d.getB();

						if ( !Double.isNaN( downsampling ) )
						{
							model = model.copy();
							TransformVirtual.scaleTransform( model, 1.0 / downsampling );
						}

						images.add( TransformView.transformView( d.getA(), model, bbDS, 0, interpolation ) );

						final float[] blending = Util.getArrayFromValue( FusionTools.defaultBlendingRange, 3 );
						final float[] border = Util.getArrayFromValue( FusionTools.defaultBlendingBorder, 3 );

						FusionTools.adjustBlending( FRCTools.getDimensions( d.getA() ), "", blending, border, model );

						weights.add( TransformWeight.transformBlending( d.getA(), border, blending, model, bbDS ) );
						newWeights.add( BlkViews.blending( d.getA(), border, blending, model ) );
					}

					final RandomAccessibleInterval< FloatType > oldFused = new FusedRandomAccessibleInterval( new FinalInterval( bbDS.dimensionsAsLongArray() ), FusedRandomAccessibleInterval.Fusion.AVG, images, weights );

					// the ported method
					final RandomAccessibleInterval< FloatType > fused = FRCTools.fuseRAIs( input, downsampling, bb, interpolation );

					assertArrayEquals( new long[ 3 ], fused.minAsLongArray() );
					assertArrayEquals( bbDS.dimensionsAsLongArray(), fused.dimensionsAsLongArray() );

					// both are computed when they are read
					long time = System.currentTimeMillis();
					final Img< FloatType > oldCopy = FusionTools.copyImgNoTranslation( oldFused, new ArrayImgFactory<>( new FloatType() ), new FloatType(), null );
					final long timeOld = System.currentTimeMillis() - time;

					time = System.currentTimeMillis();
					final Img< FloatType > copy = FusionTools.copyImgNoTranslation( fused, new ArrayImgFactory<>( new FloatType() ), new FloatType(), null );
					final long timeNew = System.currentTimeMillis() - time;

					final String name = "fused quality images" + ( withNaN ? " with NaN" : "" ) + ", downsampling=" + downsampling + ", interpolation=" + interpolation;
					System.out.println( name + ", " + Util.printInterval( fused ) + ": computed in " + timeOld + " ms (old), " + timeNew + " ms (new)" );

					final Difference diff = OldFusion.assertFusedAlike( name, oldCopy, copy, BlkViews.cached( BlkViews.sum( newWeights, null ), bbDS, 64 ) );

					// measured over all settings: correlation 0.9967 to 0.9994, mean abs diff 3.3e-4 to 2.2e-3 of the range, 0.18% to
					// 2.2% of the pixels differ by more than 1% of the range. These fused images are small, so most of their
					// pixels are at the beginning of the blending ramps (at a downsampling of 4 no pixel has a sum of weights
					// of 0.01), and the quality of the views differs everywhere
					assertTrue( diff.n > 10000 && diff.max > 20, diff.toString() );
					assertTrue( diff.correlation > 0.99, diff.toString() );
					assertTrue( diff.meanRel() < 0.005, diff.toString() );
					assertTrue( diff.numAbove1Percent < 0.05 * diff.n, diff.toString() );

					// NaN in the same pixels, and in those where a view that is NaN has a weight for the new code only, i.e. the old
					// weight is exactly 0 (measured 31 to 191 pixels, at most 2% of the NaN pixels)
					assertEquals( withNaN, diff.nanBoth > 1000 );
					assertEquals( 0, diff.nanOnlyReference );
					assertTrue( diff.nanOnlyOther <= 0.02 * diff.nanBoth, diff.toString() );

					// with the old weights for both, the new building blocks give the old image: the same pixels are NaN,
					// the others differ by rounding only (measured 2.0e-7 of the range at most)
					final ArrayList< BlockSupplier< FloatType > > newImages = new ArrayList<>();
					final ArrayList< BlockSupplier< FloatType > > oldWeights = new ArrayList<>();

					for ( int i = 0; i < input.size(); ++i )
					{
						AffineTransform3D model = input.get( i ).getB();

						if ( !Double.isNaN( downsampling ) )
						{
							model = model.copy();
							TransformVirtual.scaleTransform( model, 1.0 / downsampling );
						}

						newImages.add( BlkViews.image( input.get( i ).getA(), model, interpolation, Float.NEGATIVE_INFINITY, 0 ) );
						oldWeights.add( BlockSupplier.of( Views.translate( Views.extendZero( weights.get( i ) ), bbDS.minAsLongArray() ), PrimitiveBlocks.OnFallback.ACCEPT ) );
					}

					final Difference diffSameWeights = OldFusion.compare( oldCopy, BlkViews.cached( BlkViews.weightedAverage( newImages, oldWeights, null ), bbDS, 64 ) );
					System.out.println( name + ", the old weights for both: " + diffSameWeights );

					assertEquals( diff.nanBoth, diffSameWeights.nanBoth );
					assertEquals( 0, diffSameWeights.nanOnlyReference + diffSameWeights.nanOnlyOther );
					assertTrue( diffSameWeights.maxRel() < 2e-4, diffSameWeights.toString() );
				}
	}
}
