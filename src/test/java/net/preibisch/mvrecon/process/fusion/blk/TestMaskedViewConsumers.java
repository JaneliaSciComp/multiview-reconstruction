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
package net.preibisch.mvrecon.process.fusion.blk;

import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.CAL_Z;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.constant;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.copy;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.sideBySide;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.views;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.world;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedViewConsumers.computedImage;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedViewConsumers.computedImages;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedViewConsumers.floats;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedViewConsumers.groups;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedViewConsumers.model;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ij.ImagePlus;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.algorithm.blocks.convert.Convert;
import net.imglib2.img.display.imagej.ImageJFunctions;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Pair;
import net.imglib2.util.Util;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.plugin.Image_Deconvolution;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.plugin.interestpointdetection.DifferenceOfGaussianGUI;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.explorer.popup.DisplayFusedImagesPopup;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskBox;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskTools;
import net.preibisch.mvrecon.process.deconvolution.DeconViews;
import net.preibisch.mvrecon.process.deconvolution.MultiViewDeconvolution;
import net.preibisch.mvrecon.process.deconvolution.util.ProcessInputImages;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.export.DisplayImage;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.blk.TestMaskedFusion.Pixels;
import net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.Fused;
import net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.TileSpec;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.process.quality.FRCTools;

/**
 * The masks of views (stored masks and box sets) in the per-view interface of the block-based fusion
 * ({@link BlkViews#region}, {@link ViewRegion}) and in its users: the fused group of the interactive preview of the
 * detection, the fusion of quality images ({@link FRCTools#fuseRAIs}) and the input of the deconvolution
 * ({@link ProcessInputImages}). On the tiles of {@link TestShearedFusion}, ordinary and sheared, with the masks of
 * {@link TestMaskedFusion}, as boxes and as stored masks.
 * <p>
 * <b>What is tested.</b> The mask of the region of a view is where the affine fusion ({@link BlkAffineFusion}) takes
 * that view, pixel for pixel. Preview and fused quality images of views with masks are the plain average of the affine
 * fusion with the same masks (the preview bit for bit, the quality images within the precision of float: they are
 * images that are computed when they are read, which are sampled per pixel and not transformed in blocks); nothing of
 * a masked pixel enters (every dataset has a twin whose invalid pixels hold a very different value, both give the
 * same result bit for bit); nothing is blended (tiles of constant values give those values and their mean, nothing in
 * between); where no mask is near the result is the plain average without masks. The deconvolution refuses views
 * with masks before anything is set up. Views without masks, also in a dataset in which other views have masks, give
 * bit for bit what they gave.
 */
public class TestMaskedViewConsumers
{
	@TempDir
	Path tempDir;

	private int numDatasets = 0;

	private SpimData2 data( final List< TileSpec > tiles )
	{
		return TestShearedFusion.dataset( tempDir.resolve( "dataset" + ( numDatasets++ ) ), tiles );
	}

	/** the arrangements of two tiles: ordinary, and sheared by 3 pixels per plane */
	static Map< String, List< TileSpec > > arrangements()
	{
		final Map< String, List< TileSpec > > arrangements = new LinkedHashMap<>();

		arrangements.put( "ordinary views", sideBySide() );
		arrangements.put( "sheared views", sideBySide( 3, 0 ) );

		return arrangements;
	}

	/**
	 * Two tiles as a dataset and as its twin whose pixels that the masks call invalid hold
	 * {@link TestMaskedFusion#POISON}. The masks are added by {@link #addMasks()}.
	 */
	private class Twins
	{
		final List< TileSpec > tiles;
		final boolean stored;
		final Pixels[] definitions;
		final SpimData2 clean, poison;
		final List< ViewId > views;
		final Interval world;

		Twins( final List< TileSpec > tiles, final boolean stored )
		{
			this.tiles = tiles;
			this.stored = stored;
			this.definitions = stored ? new Pixels[] { TestMaskedFusion.STORED_0, TestMaskedFusion.STORED_1 } : new Pixels[] { TestMaskedFusion.BOXES_0, TestMaskedFusion.BOXES_1 };
			this.clean = data( tiles );
			this.poison = data( Arrays.asList( TestMaskedFusion.poisoned( tiles.get( 0 ), definitions[ 0 ] ), TestMaskedFusion.poisoned( tiles.get( 1 ), definitions[ 1 ] ) ) );
			this.views = views( clean );
			this.world = world( tiles );
		}

		void addMasks()
		{
			TestMaskedFusion.addMasks( clean, stored );
			TestMaskedFusion.addMasks( poison, stored );
		}

		/**
		 * @param truth - a position in the ground truth (x, y in pixels, z in planes)
		 * @return whether no mask is near: every view is far from the position, or all pixels of its stored image
		 * 		around the position are valid (the margin covers the pixels an interpolation reads; the two planes
		 * 		that the interpolation of a sheared view reads are a whole integer shear apart)
		 */
		boolean farFromMasks( final double[] truth )
		{
			for ( int i = 0; i < tiles.size(); ++i )
			{
				final TileSpec tile = tiles.get( i );
				final double[] r = tile.rawLevelPosition( 1, truth[ 0 ], truth[ 1 ], truth[ 2 ] );
				final long marginXY = 3 + ( long ) Math.ceil( Math.max( Math.abs( tile.sx() ), Math.abs( tile.sy() ) ) );

				if ( !TestMaskedFusion.farOutside( r, marginXY + 1, 3 ) && !TestMaskedFusion.around( definitions[ i ], r, marginXY, 2, true ) )
					return false;
			}

			return true;
		}
	}

	static String name( final String what, final boolean stored, final int interpolation )
	{
		return what + ", " + ( stored ? "stored masks" : "boxes" ) + ", " + ( interpolation == 1 ? "n-linear" : "nearest neighbour" );
	}

	/** how two images differ: where one has data (is not 0) and the other has none, and by how much where both have */
	static class Difference
	{
		long bothData, bothEmpty, onlyOne;
		double max;

		static Difference of( final float[] a, final float[] b )
		{
			assertEquals( a.length, b.length );

			final Difference d = new Difference();

			for ( int i = 0; i < a.length; ++i )
				d.add( a[ i ], b[ i ] );

			return d;
		}

		void add( final float a, final float b )
		{
			if ( a == 0 && b == 0 )
				++bothEmpty;
			else if ( a == 0 || b == 0 )
				++onlyOne;
			else
			{
				++bothData;
				max = Math.max( max, Math.abs( a - b ) );
			}
		}

		@Override
		public String toString()
		{
			return bothData + " pixels with data in both (max difference " + max + "), " + bothEmpty + " without data in both, " + onlyOne + " with data in one only";
		}
	}

	/** the view as the fusion opens it for a (downsampled) bounding box, and its region */
	private static class Opened
	{
		final RandomAccessibleInterval< UnsignedShortType > image;
		final double[] factors = new double[ 3 ];
		final AffineTransform3D transform = new AffineTransform3D();

		Opened( final SpimData2 data, final ViewId view, final AffineTransform3D registration, final Interval box )
		{
			final AffineTransform3D model = registration.copy();

			this.image = Cast.unchecked( DownsampleTools.openDownsampled( data.getSequenceDescription().getImgLoader(), view, model, factors ) );

			transform.setTranslation( -box.min( 0 ), -box.min( 1 ), -box.min( 2 ) );
			transform.concatenate( model );
		}
	}

	/** a mask in the bounding box, asked in the blocks the affine fusion asks it in */
	static float[] copyMask( final BlockSupplier< UnsignedByteType > mask, final Interval box )
	{
		return copy( mask.andThen( Convert.convert( new FloatType() ) ).tile( 32 ), box );
	}

	// ------------------------------------------------------------------------------------------------------------
	// the region of a view with a mask
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * The region of a view with a mask: its mask is 1 exactly where the affine fusion takes the view (the plain
	 * average of the one view, of the constant value 1000, is not 0), for both interpolations, at two levels, for
	 * ordinary and sheared views, boxes and stored masks. The image that tells where it has data follows, a blending
	 * weight is refused, and the region without an interpolation is the one for n-linear interpolation.
	 */
	@Test
	public void regionOfAViewWithAMask()
	{
		long compared = 0;

		for ( final Map.Entry< String, List< TileSpec > > arrangement : arrangements().entrySet() )
			for ( final boolean stored : new boolean[] { false, true } )
			{
				final List< TileSpec > tiles = constant( arrangement.getValue(), 1000 );
				final SpimData2 data = data( tiles );
				final SpimData2 unmasked = data( tiles );
				final List< ViewId > views = views( data );
				final Interval world = world( tiles );

				TestMaskedFusion.addMasks( data, stored );

				for ( final int ds : new int[] { 1, 2 } )
				{
					final Interval box = TestShearedFusion.downsampled( world, ds );
					final Map< ViewId, AffineTransform3D > registrations = TestShearedFusion.registrations( data, views, ds );
					final float[][] masks = new float[ 2 ][];

					for ( final int interpolation : new int[] { 1, 0 } )
						for ( final ViewId view : views )
						{
							final String name = name( arrangement.getKey(), stored, interpolation ) + ", downsampled " + ds + ", view " + view.getViewSetupId();

							final Opened opened = new Opened( data, view, registrations.get( view ), box );
							final ViewRegion region = BlkViews.region( data, view, opened.factors, opened.image, opened.transform, interpolation );

							assertTrue( region.hasViewMask(), name );
							assertEquals( interpolation, region.viewMaskInterpolation(), name );
							assertNotNull( region.mask(), name );

							final float[] mask = copyMask( BlkViews.mask( region, null ), box );

							// where the affine fusion takes the view
							final Fused fused = TestMaskedFusion.fuse( data, Collections.singletonList( view ), registrations, FusionType.AVG, box, ds, interpolation, data.getViewMasks() );

							long inside = 0;

							for ( int i = 0; i < mask.length; ++i )
							{
								if ( mask[ i ] != 0 && mask[ i ] != 1 )
									fail( name + ": the mask has the value " + mask[ i ] );

								if ( ( mask[ i ] == 1 ) != ( fused.data[ i ] != 0 ) )
									fail( name + ", pixel " + i + ": the mask of the region is " + mask[ i ] + ", the affine fusion has " + fused.data[ i ] );

								inside += mask[ i ] == 1 ? 1 : 0;
							}

							compared += mask.length;

							// the mask of the view takes pixels away from the region of the view without a mask
							final Opened openedUnmasked = new Opened( unmasked, view, registrations.get( view ), box );
							final ViewRegion regionUnmasked = BlkViews.region( unmasked, view, openedUnmasked.factors, openedUnmasked.image, openedUnmasked.transform, interpolation );

							assertFalse( regionUnmasked.hasViewMask(), name );
							assertEquals( -1, regionUnmasked.viewMaskInterpolation(), name );
							assertNull( regionUnmasked.mask(), name );

							final float[] maskUnmasked = copyMask( BlkViews.mask( regionUnmasked, null ), box );
							long insideUnmasked = 0;

							for ( int i = 0; i < mask.length; ++i )
							{
								assertTrue( mask[ i ] <= maskUnmasked[ i ], name + ": the mask of a view only takes pixels away" );
								insideUnmasked += maskUnmasked[ i ] == 1 ? 1 : 0;
							}

							assertTrue( inside > 1000 && inside < insideUnmasked - 100, name + ": " + inside + " of " + insideUnmasked + " pixels of the view are inside" );

							// the image that tells where it has data: at least 1 where the mask is 1, exactly 0 elsewhere
							final float[] image = copy( BlkViews.image( opened.image, opened.transform, interpolation, 1, 0, region ).tile( 32 ), box );

							for ( int i = 0; i < mask.length; ++i )
								if ( ( mask[ i ] == 1 ) != ( image[ i ] >= 1 ) || ( mask[ i ] == 0 && image[ i ] != 0 ) )
									fail( name + ", pixel " + i + ": the mask is " + mask[ i ] + ", the image " + image[ i ] );

							// the bounds hold everything
							final Interval bounds = BlkViews.bounds( region, null );
							final long[] dim = box.dimensionsAsLongArray();
							int i = 0;

							for ( long z = 0; z < dim[ 2 ]; ++z )
								for ( long y = 0; y < dim[ 1 ]; ++y )
									for ( long x = 0; x < dim[ 0 ]; ++x, ++i )
										if ( mask[ i ] == 1 && !TestShearedViewRegions.contains( bounds, x, y, z ) )
											fail( name + ": pixel (" + x + ", " + y + ", " + z + ") is inside, but not in the bounds " + Util.printInterval( bounds ) );

							// no blending weight, with or without a further restriction
							final float[] border = new float[ 3 ], range = new float[] { 10, 10, 10 };

							final IllegalArgumentException refused = assertThrows( IllegalArgumentException.class, () -> BlkViews.blending( region, border, range ), name );
							assertEquals( MaskedViews.noBlending, refused.getMessage() );

							final ViewRegion restricted = region.restrictedTo( BlkViews.mask( regionUnmasked, null ) );
							assertTrue( restricted.hasViewMask(), name );
							assertThrows( IllegalArgumentException.class, () -> BlkViews.blending( restricted, border, range ), name );
							assertArrayEquals( mask, copyMask( BlkViews.mask( restricted, null ), box ), name );

							// the region of the view without a mask still blends
							assertNotNull( BlkViews.blending( regionUnmasked, border, range ) );

							// a region for nearest-neighbour interpolation does not hold for linear interpolation
							if ( interpolation == 0 )
								assertThrows( IllegalArgumentException.class, () -> BlkViews.image( opened.image, opened.transform, 1, 1, 0, region ), name );

							// without an interpolation: n-linear
							if ( interpolation == 1 )
							{
								final ViewRegion byDefault = BlkViews.region( data, view, opened.factors, opened.image, opened.transform );

								assertEquals( 1, byDefault.viewMaskInterpolation(), name );
								assertArrayEquals( mask, copyMask( BlkViews.mask( byDefault, null ), box ), name );

								masks[ view.getViewSetupId() ] = mask;
							}
							else
							{
								// the mask for n-linear interpolation is the conservative one
								long more = 0;

								for ( int j = 0; j < mask.length; ++j )
								{
									assertTrue( masks[ view.getViewSetupId() ][ j ] <= mask[ j ], name + ": inside for n-linear interpolation, but not for nearest neighbour" );
									more += mask[ j ] > masks[ view.getViewSetupId() ][ j ] ? 1 : 0;
								}

								assertTrue( more > 100, name + ": " + more + " pixels more than with n-linear interpolation" );
							}
						}
				}
			}

		assertTrue( compared > 3000000, "pixels compared: " + compared );
	}

	/**
	 * A view without a mask in a dataset in which another view has one: its region is the region it has in a dataset
	 * without masks, and its mask, blending weight, bounds and image are bit for bit those of the interval of its
	 * image.
	 */
	@Test
	public void viewWithoutAMaskNextToOneWithAMask()
	{
		final List< TileSpec > tiles = sideBySide();
		final SpimData2 data = data( tiles );
		final List< ViewId > views = views( data );
		final Interval box = world( tiles );

		MaskTools.addBox( data, views.subList( 0, 1 ), MaskBox.range( 2, 2, 13, true ) );

		final Map< ViewId, AffineTransform3D > registrations = TestShearedFusion.registrations( data, views, 1 );
		final ViewId view = views.get( 1 );
		final Opened opened = new Opened( data, view, registrations.get( view ), box );
		final float[] border = new float[] { 2, 3, 1 }, range = new float[] { 12, 12, 6 };

		assertTrue( BlkViews.region( data, views.get( 0 ), opened.factors, opened.image, opened.transform, 1 ).hasViewMask() );

		for ( final int interpolation : new int[] { 1, 0 } )
		{
			final ViewRegion region = BlkViews.region( data, view, opened.factors, opened.image, opened.transform, interpolation );

			assertFalse( region.hasViewMask() );
			assertNull( region.mask() );
			assertTrue( region.isImage() );
			assertEquals( ViewRegion.ofImage( opened.image, opened.transform ).toString(), region.toString() );

			assertArrayEquals( copyMask( BlkViews.mask( opened.image, border, opened.transform ), box ), copyMask( BlkViews.mask( region, border ), box ) );
			assertArrayEquals( copy( BlkViews.blending( opened.image, border, range, opened.transform ), box ), copy( BlkViews.blending( region, border, range ), box ) );
			assertEquals( Util.printInterval( BlkViews.bounds( opened.image, border, opened.transform ) ), Util.printInterval( BlkViews.bounds( region, border ) ) );

			final float[] image = copy( BlkViews.image( opened.image, opened.transform, interpolation, 1, 0 ).tile( 32 ), box );

			assertArrayEquals( image, copy( BlkViews.image( opened.image, opened.transform, interpolation, 1, 0, region ).tile( 32 ), box ) );
			assertTrue( image.length - TestShearedFusion.count( image, 0 ) > 30000 );
		}
	}

	// ------------------------------------------------------------------------------------------------------------
	// the fused quality images
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * The fusion of images that were computed on views with masks (the quality images): the plain average of the
	 * affine fusion with the same masks (same pixels with data, values within the precision of float), nothing from
	 * masked pixels (bit for bit the fusion of the twin with poisoned invalid pixels, also in a downsampled bounding
	 * box), nothing blended (constant tiles give their values and the mean), and the plain average without masks
	 * where no mask is near.
	 */
	@Test
	public void fusedQualityImages()
	{
		double maxToFusion = 0, maxFar = 0;

		for ( final Map.Entry< String, List< TileSpec > > arrangement : arrangements().entrySet() )
			for ( final boolean stored : new boolean[] { false, true } )
			{
				final Twins twins = new Twins( arrangement.getValue(), stored );
				final List< ViewId > views = twins.views;
				final Interval world = twins.world;

				// without masks the images are blended, and the poison is all over the fused image
				final float[] blended = floats( FRCTools.fuseRAIs( twins.clean, views, computedImages( twins.clean ), Double.NaN, world, 1 ) );

				// (for ordinary views it is, bit for bit, what it was before there were regions)
				if ( arrangement.getValue().get( 0 ).shear == null )
					assertArrayEquals( TestShearedViewConsumers.fuseRAIsBefore( computedImages( twins.clean ), Double.NaN, world, 1 ), blended );

				assertTrue( TestMaskedFusion.max( floats( FRCTools.fuseRAIs( twins.poison, views, computedImages( twins.poison ), Double.NaN, world, 1 ) ) ) > 20000 );

				// constant tiles, without masks: blended, so there are values between those of the tiles and their mean
				final SpimData2 flat = data( constant( arrangement.getValue(), 1000, 3000 ) );
				final float[] flatBlended = floats( FRCTools.fuseRAIs( flat, views( flat ), computedImages( flat ), Double.NaN, world, 1 ) );
				long between = 0;

				for ( final float v : flatBlended )
					between += ( v > 1001 && v < 1999 ) || ( v > 2001 && v < 2999 ) ? 1 : 0;

				assertTrue( between > 1000, arrangement.getKey() + ": the fusion without masks blends (" + between + " pixels)" );

				twins.addMasks();
				TestMaskedFusion.addMasks( flat, stored );

				// where every fused pixel lies
				final Fused positions = new Fused( null, world, 1 );
				final boolean[] far = new boolean[ blended.length ];
				int index = 0, numFar = 0;

				for ( long z = 0; z < positions.dim[ 2 ]; ++z )
					for ( long y = 0; y < positions.dim[ 1 ]; ++y )
						for ( long x = 0; x < positions.dim[ 0 ]; ++x, ++index )
							numFar += ( far[ index ] = twins.farFromMasks( positions.truthPosition( x, y, z ) ) ) ? 1 : 0;

				for ( final int interpolation : new int[] { 1, 0 } )
				{
					final String name = name( "fused quality images of " + arrangement.getKey(), stored, interpolation );

					final float[] ofClean = floats( FRCTools.fuseRAIs( twins.clean, views, computedImages( twins.clean ), Double.NaN, world, interpolation ) );
					final float[] ofPoison = floats( FRCTools.fuseRAIs( twins.poison, views, computedImages( twins.poison ), Double.NaN, world, interpolation ) );

					// nothing from masked pixels: bit for bit
					assertArrayEquals( ofClean, ofPoison, name + ": a masked pixel leaks into the fused image" );
					assertTrue( TestMaskedFusion.max( ofClean ) > 500 && TestMaskedFusion.max( ofClean ) < 5000, name + ": the fused image has the data of the tiles, " + TestMaskedFusion.max( ofClean ) );
					assertTrue( TestMaskedFusion.differing( ofClean, blended ) > 1000, name + ": the masks change the fused image" );

					// the plain average of the affine fusion, same masks
					final Fused fusion = TestMaskedFusion.fuse( twins.clean, views, FusionType.AVG, world, 1, interpolation, twins.clean.getViewMasks() );
					final Difference toFusion = Difference.of( ofClean, fusion.data );

					System.out.println( name + ", against the affine fusion (AVG, same masks): " + toFusion );

					assertEquals( 0, toFusion.onlyOne, name + ": pixels that only one of the two takes from a view" );
					assertTrue( toFusion.bothData > 50000, name + ": " + toFusion );
					assertTrue( toFusion.max <= 0.01, name + ": " + toFusion );
					maxToFusion = Math.max( maxToFusion, toFusion.max );

					// where no mask is near: the plain average without masks
					final Fused unmasked = TestMaskedFusion.fuse( twins.clean, views, FusionType.AVG, world, 1, interpolation, null );
					final Difference whereFar = new Difference();

					for ( int i = 0; i < far.length; ++i )
						if ( far[ i ] )
							whereFar.add( ofClean[ i ], unmasked.data[ i ] );

					System.out.println( name + ", far from the masks against the affine fusion without masks: " + whereFar );

					assertEquals( 0, whereFar.onlyOne, name + ": far from the masks" );
					assertTrue( whereFar.bothData > 20000 && numFar > 20000, name + ": " + whereFar );
					assertTrue( whereFar.max <= 0.01, name + ": " + whereFar );
					maxFar = Math.max( maxFar, whereFar.max );

					// and the masks take data away elsewhere
					assertTrue( Difference.of( ofClean, unmasked.data ).onlyOne > 500, name + ": the masks take pixels away" );

					// nothing is blended: constant tiles give 1000, 3000, their mean 2000, or nothing
					final float[] ofFlat = floats( FRCTools.fuseRAIs( flat, views( flat ), computedImages( flat ), Double.NaN, world, interpolation ) );

					TestShearedFusion.assertNothingBut( name + ", constant tiles", new Fused( ofFlat, world, 1 ), 1000, 2000, 3000 );

					for ( final float value : new float[] { 1000, 2000, 3000 } )
					{
						long n = 0;

						for ( final float v : ofFlat )
							n += Math.abs( v - value ) <= 0.01 ? 1 : 0;

						assertTrue( n > 1000, name + ": " + n + " pixels of the value " + value );
					}

					// a downsampled bounding box: nothing from masked pixels either
					final float[] smallClean = floats( FRCTools.fuseRAIs( twins.clean, views, computedImages( twins.clean ), 2, world, interpolation ) );
					final float[] smallPoison = floats( FRCTools.fuseRAIs( twins.poison, views, computedImages( twins.poison ), 2, world, interpolation ) );

					assertArrayEquals( smallClean, smallPoison, name + ", downsampled: a masked pixel leaks into the fused image" );
					assertTrue( smallClean.length - TestShearedFusion.count( smallClean, 0 ) > 10000, name + ", downsampled" );
				}

				// only views without masks, in a dataset with masks: as without masks, blended, bit for bit
				final SpimData2 some = data( arrangement.getValue() );
				final List< ViewId > second = views( some ).subList( 1, 2 );
				final List< Pair< RandomAccessibleInterval< FloatType >, AffineTransform3D > > computed = Collections.singletonList( computedImage( some, second.get( 0 ) ) );
				final float[] before = floats( FRCTools.fuseRAIs( some, second, computed, Double.NaN, world, 1 ) );

				MaskTools.addBox( some, views( some ).subList( 0, 1 ), MaskBox.range( 2, 2, 13, true ) );

				assertArrayEquals( before, floats( FRCTools.fuseRAIs( some, second, computed, Double.NaN, world, 1 ) ), arrangement.getKey() + ": a view without a mask" );
				assertTrue( before.length - TestShearedFusion.count( before, 0 ) > 10000 );
			}

		System.out.println( "fused quality images of views with masks: max difference to the affine fusion (AVG, same masks) " + maxToFusion + ", far from the masks to the affine fusion without masks " + maxFar );
	}

	// ------------------------------------------------------------------------------------------------------------
	// the grouped preview of the detection
	// ------------------------------------------------------------------------------------------------------------

	/** the dialog of the detection that fuses a group for its interactive preview, without the dialog that selects the group */
	private static class Preview extends DifferenceOfGaussianGUI
	{
		final Group< ViewDescription > group = new Group<>();

		// what the fusion was asked for
		Map< ViewId, AffineTransform3D > registrations;
		Interval boundingBox;

		Preview( final SpimData2 data, final List< ViewId > viewIds )
		{
			super( data, viewIds );

			for ( final ViewId viewId : viewIds )
				group.getViews().add( data.getSequenceDescription().getViewDescription( viewId ) );

			this.downsampling = new long[] { 1, 1, 1 };
			this.anisotropyZ = 1.0;
			this.minIntensity = 0;
			this.maxIntensity = 3000;
			this.fuseFrom = 0;
			this.fuseTo = 100;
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
			this.boundingBox = new FinalInterval( boundingBox );

			return super.fuseGroup( imgLoader, registrations, viewDescriptions, views, boundingBox );
		}

		/** @return the fused image of the group as the preview shows it */
		float[] open()
		{
			final ImagePlus imp = getGroupedImagePlusForInteractive( "test" );

			assertNotNull( imp );

			return floats( imp.getStackSize() == 1 ? Views.addDimension( ImageJFunctions.wrapFloat( imp ), 0, 0 ) : ImageJFunctions.wrapFloat( imp ) );
		}
	}

	/** the affine fusion of the views of a preview, in the blocks the preview computes it in */
	static float[] fusionOfThePreview( final SpimData2 data, final List< ViewId > views, final Preview preview, final FusionType type, final boolean withMasks )
	{
		final int[] blockSize = new int[] { DisplayImage.defaultBlocksizePrecomputeX, DisplayImage.defaultBlocksizePrecomputeY, DisplayImage.defaultBlocksizePrecomputeZ };

		final BlockSupplier< FloatType > fused = BlkAffineFusion.init(
				null,
				data.getSequenceDescription().getImgLoader(),
				views,
				preview.registrations,
				data.getSequenceDescription().getViewDescriptions(),
				type,
				Double.NaN,
				null,
				DisplayFusedImagesPopup.defaultInterpolation,
				null,
				withMasks ? data.getViewMasks() : null,
				preview.boundingBox,
				new FloatType(),
				blockSize );

		return floats( BlkViews.cached( fused, new FinalInterval( preview.boundingBox.dimensionsAsLongArray() ), blockSize ) );
	}

	/**
	 * The fused group of the interactive preview of the detection, for views with masks: bit for bit the plain average
	 * of the affine fusion with the same masks, nothing from masked pixels (the preview of the poisoned twin is the
	 * same, bit for bit), nothing blended, and the plain average without masks where no mask is near.
	 */
	@Test
	public void groupedPreview()
	{
		for ( final Map.Entry< String, List< TileSpec > > arrangement : arrangements().entrySet() )
			for ( final boolean stored : new boolean[] { false, true } )
			{
				final String name = name( "grouped preview of " + arrangement.getKey(), stored, DisplayFusedImagesPopup.defaultInterpolation );

				final Twins twins = new Twins( arrangement.getValue(), stored );
				final List< ViewId > views = twins.views;

				// the registrations (the preview changes their models until they are updated again)
				final List< AffineTransform3D > models = new ArrayList<>();
				views.forEach( view -> models.add( model( twins.clean, view ) ) );

				// without masks the preview blends, and the poison is all over it
				final Preview blendedPreview = new Preview( twins.clean, views );
				final float[] blended = blendedPreview.open();

				assertArrayEquals( fusionOfThePreview( twins.clean, views, blendedPreview, FusionType.AVG_BLEND, false ), blended, name + ": without masks the preview is the blended average" );
				assertTrue( TestMaskedFusion.max( new Preview( twins.poison, views ).open() ) > 20000, name );

				twins.addMasks();

				final Preview preview = new Preview( twins.clean, views );
				final float[] ofClean = preview.open();
				final float[] ofPoison = new Preview( twins.poison, views ).open();

				assertArrayEquals( blendedPreview.boundingBox.minAsLongArray(), preview.boundingBox.minAsLongArray(), name + ": masks do not change the bounding box" );
				assertArrayEquals( blendedPreview.boundingBox.maxAsLongArray(), preview.boundingBox.maxAsLongArray(), name + ": masks do not change the bounding box" );

				// nothing from masked pixels: bit for bit
				assertArrayEquals( ofClean, ofPoison, name + ": a masked pixel leaks into the preview" );
				assertTrue( TestMaskedFusion.max( ofClean ) > 500 && TestMaskedFusion.max( ofClean ) < 5000, name + ": the preview has the data of the tiles, " + TestMaskedFusion.max( ofClean ) );
				assertTrue( TestMaskedFusion.differing( ofClean, blended ) > 1000, name + ": the masks change the preview" );

				// the plain average of the affine fusion with the same masks: bit for bit
				assertArrayEquals( fusionOfThePreview( twins.clean, views, preview, FusionType.AVG, true ), ofClean, name + ": the preview is not the plain average of the fusion with masks" );

				// where no mask is near: the plain average without masks, bit for bit
				final float[] unmasked = fusionOfThePreview( twins.clean, views, preview, FusionType.AVG, false );
				final long[] dim = preview.boundingBox.dimensionsAsLongArray();
				final double[] q = new double[ 3 ], l = new double[ 3 ], w = new double[ 3 ];
				long far = 0, changed = 0;
				int i = 0;

				for ( long z = 0; z < dim[ 2 ]; ++z )
					for ( long y = 0; y < dim[ 1 ]; ++y )
						for ( long x = 0; x < dim[ 0 ]; ++x, ++i )
						{
							// where the pixel lies: fused image -> pixels of the first view -> ground truth
							q[ 0 ] = x + preview.boundingBox.min( 0 );
							q[ 1 ] = y + preview.boundingBox.min( 1 );
							q[ 2 ] = z + preview.boundingBox.min( 2 );

							preview.registrations.get( views.get( 0 ) ).applyInverse( l, q );
							models.get( 0 ).apply( l, w );

							if ( twins.farFromMasks( new double[] { w[ 0 ], w[ 1 ], w[ 2 ] / CAL_Z } ) )
							{
								++far;

								if ( Float.floatToIntBits( ofClean[ i ] ) != Float.floatToIntBits( unmasked[ i ] ) )
									fail( name + ", pixel (" + x + ", " + y + ", " + z + "): no mask is near, but the preview has " + ofClean[ i ] + " and the plain average without masks " + unmasked[ i ] );
							}
							else if ( ofClean[ i ] != unmasked[ i ] )
							{
								++changed;
							}
						}

				System.out.println( name + " " + Util.printInterval( preview.boundingBox ) + ": bit for bit the affine fusion (AVG, same masks); " + far
						+ " pixels far from the masks are the plain average without masks, " + changed + " pixels differ from it near the masks" );

				assertTrue( far > 20000, name + ": pixels far from the masks: " + far );
				assertTrue( changed > 500, name + ": pixels that the masks change: " + changed );

				// nothing is blended: constant tiles give 1000, 3000, their mean 2000, or nothing
				final SpimData2 flat = data( constant( arrangement.getValue(), 1000, 3000 ) );
				TestMaskedFusion.addMasks( flat, stored );

				final Preview flatPreview = new Preview( flat, views( flat ) );
				final float[] ofFlat = flatPreview.open();

				TestShearedFusion.assertNothingBut( name + ", constant tiles", new Fused( ofFlat, flatPreview.boundingBox, 1 ), 1000, 2000, 3000 );

				for ( final float value : new float[] { 1000, 2000, 3000 } )
				{
					long n = 0;

					for ( final float v : ofFlat )
						n += Math.abs( v - value ) <= 0.01 ? 1 : 0;

					assertTrue( n > 1000, name + ": " + n + " pixels of the value " + value );
				}
			}
	}

	// ------------------------------------------------------------------------------------------------------------
	// the deconvolution
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * The deconvolution refuses views with masks: the check of the plugin, the plugin itself (before any dialog) and
	 * the input of the deconvolution (before anything is set up). Views without masks are deconvolved as before, also
	 * in a dataset in which other views have masks: their inputs are bit for bit what they were.
	 */
	@Test
	public void deconvolutionRefusesViewsWithMasks()
	{
		final ExecutorService service = DeconViews.createExecutorService();

		try
		{
			for ( final Map.Entry< String, List< TileSpec > > arrangement : arrangements().entrySet() )
				for ( final boolean stored : new boolean[] { false, true } )
				{
					final String name = arrangement.getKey() + ", " + ( stored ? "stored masks" : "boxes" );

					final List< TileSpec > tiles = arrangement.getValue();
					final SpimData2 data = data( tiles );
					final List< ViewId > views = views( data );
					final Interval world = world( tiles );

					assertNull( ProcessInputImages.refusal( data, views ), name + ": no masks" );

					TestMaskedFusion.addMasks( data, stored );

					final String refusal = ProcessInputImages.refusal( data, views );

					assertNotNull( refusal, name );
					assertTrue( refusal.contains( "Masks are not supported in the (multi-view) deconvolution yet" ), refusal );
					assertTrue( refusal.contains( "their masks would have to be removed" ), refusal );
					assertTrue( refusal.contains( "2 of the 2 selected views have a mask" ), refusal );
					assertTrue( refusal.contains( Group.pvid( views.get( 0 ) ) ), refusal );

					// the plugin: before any dialog
					assertFalse( Image_Deconvolution.deconvolve( data, views ), name );

					// the input of the deconvolution: nothing is set up, for one virtual view and for two, with and without blending
					for ( final boolean together : new boolean[] { true, false } )
						for ( final boolean blending : new boolean[] { true, false } )
						{
							final List< Group< ViewDescription > > groups = groups( data, together );
							final HashMap< Group< ViewDescription >, BlockSupplier< FloatType > > images = new HashMap<>(), weights = new HashMap<>();
							final HashMap< ViewDescription, AffineTransform3D > models = new HashMap<>();

							final float[] rangeFusion = blending ? new float[] { 40, 40, 40 } : null;
							final float[] borderFusion = blending ? new float[] { 0, 0, 0 } : null;
							final float[] rangeDecon = blending ? new float[] { 12, 12, 12 } : null;
							final float[] borderDecon = blending ? new float[] { -8, -8, -8 } : null;

							final IllegalArgumentException thrown = assertThrows( IllegalArgumentException.class,
									() -> ProcessInputImages.fuseGroups( data, images, weights, models, groups, world, Double.NaN, rangeFusion, borderFusion, rangeDecon, borderDecon, null ), name );

							assertEquals( refusal, thrown.getMessage() );
							assertTrue( images.isEmpty() && weights.isEmpty() && models.isEmpty(), name + ": nothing is set up" );
						}

					final ProcessInputImages< ViewDescription > inputs = new ProcessInputImages<>(
							data, groups( data, false ), service, world, Double.NaN,
							true, FusionTools.defaultBlendingRange, FusionTools.defaultBlendingBorder,
							true, MultiViewDeconvolution.defaultBlendingRange, MultiViewDeconvolution.defaultBlendingBorder,
							null );

					assertThrows( IllegalArgumentException.class, () -> inputs.fuseGroups(), name );
					assertTrue( inputs.getImages().isEmpty() && inputs.getUnnormalizedWeights().isEmpty(), name );

					// a mask on one view only: that view is refused, the other one is deconvolved as without masks
					MaskTools.removeMasks( data, views.subList( 1, 2 ) );

					assertNotNull( ProcessInputImages.refusal( data, views ), name );
					assertNotNull( ProcessInputImages.refusal( data, views.subList( 0, 1 ) ), name );
					assertNull( ProcessInputImages.refusal( data, views.subList( 1, 2 ) ), name );
					assertTrue( ProcessInputImages.refusal( data, views ).contains( "1 of the 2 selected views have a mask" ) );

					final List< Group< ViewDescription > > second = groups( data, false ).subList( 1, 2 );
					final float[] rangeFusion = new float[] { 40, 40, 40 }, borderFusion = new float[] { 0, 0, 0 }, rangeDecon = new float[] { 12, 12, 12 }, borderDecon = new float[] { -8, -8, -8 };

					final HashMap< Group< ViewDescription >, BlockSupplier< FloatType > > images = new HashMap<>(), weights = new HashMap<>();
					final Interval bb = ProcessInputImages.fuseGroups( data, images, weights, new HashMap<>(), second, world, Double.NaN, rangeFusion, borderFusion, rangeDecon, borderDecon, null );

					final float[] image = copy( images.get( second.get( 0 ) ), bb );
					final float[] weight = copy( weights.get( second.get( 0 ) ), bb );

					// the same view of the same data without any mask
					MaskTools.removeMasks( data, views );

					assertNull( ProcessInputImages.refusal( data, views ), name + ": the masks were removed" );

					final HashMap< Group< ViewDescription >, BlockSupplier< FloatType > > imagesWithout = new HashMap<>(), weightsWithout = new HashMap<>();
					ProcessInputImages.fuseGroups( data, imagesWithout, weightsWithout, new HashMap<>(), second, world, Double.NaN, rangeFusion, borderFusion, rangeDecon, borderDecon, null );

					assertArrayEquals( copy( imagesWithout.get( second.get( 0 ) ), bb ), image, name + ": the image of a view without a mask" );
					assertArrayEquals( copy( weightsWithout.get( second.get( 0 ) ), bb ), weight, name + ": the weight of a view without a mask" );
					assertTrue( image.length - TestShearedFusion.count( image, 0 ) > 10000, name );
				}
		}
		finally
		{
			service.shutdown();
		}
	}
}
