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
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.EPS;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.copy;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.dataset;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.downsampled;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.registrations;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.sideBySide;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.tile;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.unsheared;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.views;
import static net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.world;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.DoubleType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.TileSpec;

/**
 * The per-view interface of the block-based fusion ({@link BlkViews}) for views whose image is not all data: the
 * {@link ViewRegion} of a view and the mask, the blending weight, the bounds and the image that tells where it has
 * data, taken from it. On the synthetic tiles of {@link TestShearedFusion} (a sheared tile and the same data as an
 * ordinary tile, levels (1,1,1), (2,2,1), (4,4,1), z voxel size 2.5).
 * <p>
 * <b>What is tested.</b> For an ordinary view everything is, bit for bit, what the methods with an interval return.
 * For a sheared view, a target pixel is inside exactly where the definition of the valid region says (computed here
 * from the definition, {@link TileSpec#where}): never in the padding of its image, never where the interpolation
 * would read padding; the weight is 0 beyond the valid region on a sheared axis, also for a negative border; an image
 * of one constant value is that value or 0 (any padding in an interpolation would lower it). A sheared view without
 * a valid region is nowhere; a further mask is ANDed; the combiners ask a sheared view only where its data is.
 */
public class TestShearedViewRegions
{
	@TempDir
	Path tempDir;

	private int numDatasets = 0;

	private SpimData2 data( final List< TileSpec > tiles )
	{
		return dataset( tempDir.resolve( "dataset" + ( numDatasets++ ) ), tiles );
	}

	/**
	 * A view as the users of {@link BlkViews} open it for a (downsampled) box: the image of the level that fits, its
	 * downsampling factors, its transformation to the box (whose min is 0) and its region.
	 */
	static class Opened
	{
		final RandomAccessibleInterval< UnsignedShortType > image;
		final double[] factors = new double[ 3 ];
		final AffineTransform3D transform = new AffineTransform3D();
		final ViewRegion region;

		/**
		 * @param box - the box in the coordinates of the registrations that are scaled by 1 / ds
		 */
		Opened( final SpimData2 data, final ViewId view, final Interval box, final int ds )
		{
			final AffineTransform3D model = registrations( data, views( data ), ds ).get( view );

			this.image = Cast.unchecked( DownsampleTools.openDownsampled( data.getSequenceDescription().getImgLoader(), view, model, factors ) );

			this.transform.setTranslation( -box.min( 0 ), -box.min( 1 ), -box.min( 2 ) );
			this.transform.concatenate( model );

			this.region = BlkViews.region( data, view, factors, image, transform );
		}
	}

	static byte[] bytes( final BlockSupplier< UnsignedByteType > blocks, final Interval box )
	{
		final byte[] data = new byte[ Util.safeInt( Intervals.numElements( box ) ) ];
		blocks.copy( new FinalInterval( box.dimensionsAsLongArray() ), data );
		return data;
	}

	interface Pixel
	{
		/**
		 * @param x - the pixel in the box (its min is 0)
		 * @param i - its index in a copied block
		 * @param p - its position in the ground truth (x, y in pixels, z in planes)
		 */
		void at( long x, long y, long z, int i, double[] p );
	}

	/** all pixels of a (downsampled) box, in the order of a copied block */
	static void forEachPixel( final Interval box, final int ds, final Pixel pixel )
	{
		final long[] dim = box.dimensionsAsLongArray();
		int i = 0;

		for ( long z = 0; z < dim[ 2 ]; ++z )
			for ( long y = 0; y < dim[ 1 ]; ++y )
				for ( long x = 0; x < dim[ 0 ]; ++x )
					pixel.at( x, y, z, i++, new double[] { ds * ( box.min( 0 ) + x ), ds * ( box.min( 1 ) + y ), ds * ( box.min( 2 ) + z ) / CAL_Z } );
	}

	/**
	 * @return whether the ground truth position lies beyond the valid region of the tile at the level (f, f, 1) along
	 *         a sheared axis (by more than {@link TestShearedFusion#EPS}): there lies the padding of its image
	 */
	static boolean beyondOnAShearedAxis( final TileSpec tile, final int f, final double[] p )
	{
		final double[] r = tile.rawLevelPosition( f, p[ 0 ], p[ 1 ], p[ 2 ] );
		final long[] levelSize = tile.levelSize( f );
		final long[] border = tile.border( f );

		for ( int d = 0; d < 2; ++d )
			if ( tile.shear != null && tile.shear[ d ] != 0 && ( r[ d ] < border[ d ] - EPS || r[ d ] > levelSize[ d ] - 1 - border[ d ] + EPS ) )
				return true;

		return false;
	}

	/** @return how far inside the valid region of the level the position is: the smallest depth over the dimensions */
	static double depth( final TileSpec tile, final int f, final double[] p )
	{
		return Math.min( tile.depth( f, 0, p[ 0 ], p[ 1 ], p[ 2 ] ), Math.min( tile.depth( f, 1, p[ 0 ], p[ 1 ], p[ 2 ] ), tile.depth( f, 2, p[ 0 ], p[ 1 ], p[ 2 ] ) ) );
	}

	static boolean contains( final Interval interval, final long x, final long y, final long z )
	{
		return x >= interval.min( 0 ) && x <= interval.max( 0 ) && y >= interval.min( 1 ) && y <= interval.max( 1 ) && z >= interval.min( 2 ) && z <= interval.max( 2 );
	}

	/**
	 * An ordinary view: its region is its image, and mask, blending weight, bounds and image of the region are, bit
	 * for bit, those of the interval of the image (the methods that existed before).
	 */
	@Test
	public void theRegionOfAnOrdinaryViewIsItsImage()
	{
		final List< TileSpec > tiles = unsheared( sideBySide( 3.4, 0 ) );
		final SpimData2 data = data( tiles );
		final Interval world = world( tiles );
		long compared = 0;

		for ( final int ds : new int[] { 1, 2 } )
		{
			final Interval box = downsampled( world, ds );

			for ( final ViewId view : views( data ) )
			{
				final Opened o = new Opened( data, view, box, ds );

				assertTrue( o.region.isImage() );
				assertFalse( o.region.isEmpty() );
				assertNull( o.region.shearLevel() );
				assertNull( o.region.mask() );
				assertArrayEquals( o.image.minAsLongArray(), o.region.box().minAsLongArray() );
				assertArrayEquals( o.image.maxAsLongArray(), o.region.box().maxAsLongArray() );
				assertArrayEquals( o.transform.getRowPackedCopy(), o.region.transform().getRowPackedCopy() );

				final ViewRegion ofImage = ViewRegion.ofImage( o.image, o.transform );
				final float[] range = new float[] { 10, 8, 4 };

				for ( final float[] border : new float[][] { null, { 0, 0, 0 }, { 2, 3, 1 }, { -4, -4, -2 } } )
				{
					final byte[] mask = bytes( BlkViews.mask( o.image, border, o.transform ), box );

					assertArrayEquals( mask, bytes( BlkViews.mask( o.region, border ), box ) );
					assertArrayEquals( mask, bytes( BlkViews.mask( ofImage, border ), box ) );

					final Interval bounds = BlkViews.bounds( o.image, border, o.transform );

					assertArrayEquals( bounds.minAsLongArray(), BlkViews.bounds( o.region, border ).minAsLongArray() );
					assertArrayEquals( bounds.maxAsLongArray(), BlkViews.bounds( o.region, border ).maxAsLongArray() );

					if ( border != null )
					{
						final float[] weight = copy( BlkViews.blending( o.image, border, range, o.transform ), box );

						assertArrayEquals( weight, copy( BlkViews.blending( o.region, border, range ), box ) );
						assertArrayEquals( weight, copy( BlkViews.blending( ofImage, border, range ), box ) );
						assertArrayEquals( border, o.region.border( border ) );

						compared += weight.length;
					}
				}

				for ( final int interpolation : new int[] { 0, 1 } )
					assertArrayEquals(
							copy( BlkViews.image( o.image, o.transform, interpolation, 1, 0 ), box ),
							copy( BlkViews.image( o.image, o.transform, interpolation, 1, 0, o.region ), box ) );
			}
		}

		assertTrue( compared > 1000000, "weights compared: " + compared );
	}

	/**
	 * A sheared view, at every pyramid level, for whole, fractional and negative shears, along x and along both
	 * axes: its region is the valid raw box of the opened level; mask and image are inside exactly where the valid
	 * region is; the weight is 0 outside of it and, for a negative border, 0 beyond it on a sheared axis; the image
	 * of a tile of one constant value is that value or 0; the bounds hold everything that is not 0. The image as it
	 * was taken from the interval of the canvas says "data" in the padding.
	 */
	@Test
	public void aShearedViewIsInsideItsValidRegion()
	{
		for ( final double[] shear : new double[][] { { 3, 0 }, { 3.4, 0 }, { -3, 2 } } )
		{
			final TileSpec tile = tile( 0, 0, 0, shear ).constant( 1000 );
			final List< TileSpec > tiles = Collections.singletonList( tile );
			final SpimData2 data = data( tiles );
			final ViewId view = views( data ).get( 0 );
			final Interval world = world( tiles );

			for ( final int ds : new int[] { 1, 2, 4 } )
			{
				final String what = "shear " + Arrays.toString( shear ) + ", downsampling " + ds;
				final Interval box = downsampled( world, ds );
				final Opened o = new Opened( data, view, box, ds );

				assertArrayEquals( new double[] { ds, ds, 1 }, o.factors, what );
				assertFalse( o.region.isImage(), what );
				assertFalse( o.region.isEmpty(), what );
				assertNotNull( o.region.shearLevel(), what );

				// the valid raw box of the level: the raw box without a border of the integer shear on a sheared axis
				final long[] levelSize = tile.levelSize( ds );
				final long[] border = tile.border( ds );

				for ( int d = 0; d < 3; ++d )
				{
					assertEquals( border[ d ], o.region.box().min( d ), what );
					assertEquals( levelSize[ d ] - 1 - border[ d ], o.region.box().max( d ), what );
				}

				final float[] range = new float[] { 8, 8, 4 };
				final float[] negative = new float[] { -6, -6, -3 };

				final byte[] mask = bytes( BlkViews.mask( o.region, null ), box );
				final float[] image = copy( BlkViews.image( o.image, o.transform, 1, 1, 0, o.region ), box );
				final float[] imageOfTheCanvas = copy( BlkViews.image( o.image, o.transform, 1, 1, 0 ), box );
				final float[] weight = copy( BlkViews.blending( o.region, new float[ 3 ], range ), box );
				final float[] weightNegative = copy( BlkViews.blending( o.region, negative, range ), box );
				final Interval bounds = BlkViews.bounds( o.region, null );
				final Interval boundsNegative = BlkViews.bounds( o.region, negative );

				// a negative border stays on the axes that are not sheared
				final float[] applied = o.region.border( negative );

				for ( int d = 0; d < 3; ++d )
					assertEquals( d < 2 && border[ d ] != 0 ? 0 : negative[ d ], applied[ d ], what );

				final long[] n = new long[ 6 ];

				forEachPixel( box, ds, ( x, y, z, i, p ) -> {
					final int where = tile.where( ds, p[ 0 ], p[ 1 ], p[ 2 ] );
					final String at = what + ", pixel (" + x + ", " + y + ", " + z + ") at " + Arrays.toString( p ) + ": ";

					if ( where > 0 )
					{
						++n[ 0 ];

						if ( mask[ i ] != 1 || Math.abs( image[ i ] - 1000 ) > 0.01 )
							fail( at + "inside the valid region, but the mask is " + mask[ i ] + " and the image " + image[ i ] );

						if ( depth( tile, ds, p ) >= 0.05 && !( weight[ i ] > 0 && weightNegative[ i ] > 0 ) )
							fail( at + "inside the valid region, but the weights are " + weight[ i ] + " and " + weightNegative[ i ] );

						// far enough from all faces (the range is 8 px in x and y and 4 planes) the weight is 1
						if ( tile.depth( ds, 0, p[ 0 ], p[ 1 ], p[ 2 ] ) >= 8.01 && tile.depth( ds, 1, p[ 0 ], p[ 1 ], p[ 2 ] ) >= 8.01 && tile.depth( ds, 2, p[ 0 ], p[ 1 ], p[ 2 ] ) >= 4.01 )
						{
							++n[ 1 ];
							assertEquals( 1, weight[ i ], 1e-6, at );
						}
					}
					else if ( where < 0 )
					{
						++n[ 2 ];

						if ( mask[ i ] != 0 || image[ i ] != 0 || weight[ i ] != 0 )
							fail( at + "outside the valid region, but the mask is " + mask[ i ] + ", the image " + image[ i ] + " and the weight " + weight[ i ] );

						// what the image of the interval of the canvas says there: data (the padding, raised to the minimal value, or mixed into the data)
						if ( imageOfTheCanvas[ i ] != 0 )
							++n[ 3 ];
					}

					// the padding never has a weight: beyond the valid region on a sheared axis a negative border does not reach
					if ( beyondOnAShearedAxis( tile, ds, p ) )
					{
						++n[ 4 ];

						if ( weightNegative[ i ] != 0 )
							fail( at + "beyond the valid region on a sheared axis, but the weight with a negative border is " + weightNegative[ i ] );
					}
					else if ( weightNegative[ i ] > 0 && where < 0 )
					{
						// the weight reaches beyond the data on the other axes, as for any view
						++n[ 5 ];
					}

					if ( image[ i ] != 0 && Math.abs( image[ i ] - 1000 ) > 0.01 )
						fail( at + "the image of a tile of the value 1000 has the value " + image[ i ] + ": padding was interpolated" );

					if ( !( weight[ i ] >= 0 && weight[ i ] <= 1 && weightNegative[ i ] >= 0 && weightNegative[ i ] <= 1 ) )
						fail( at + "weights " + weight[ i ] + " and " + weightNegative[ i ] );

					if ( ( mask[ i ] != 0 || weight[ i ] != 0 ) && !contains( bounds, x, y, z ) )
						fail( at + "mask " + mask[ i ] + ", weight " + weight[ i ] + " outside of the bounds " + Util.printInterval( bounds ) );

					if ( weightNegative[ i ] != 0 && !contains( boundsNegative, x, y, z ) )
						fail( at + "weight " + weightNegative[ i ] + " outside of the bounds " + Util.printInterval( boundsNegative ) );
				} );

				System.out.println( what + ": " + n[ 0 ] + " pixels inside the valid region (" + n[ 1 ] + " with a weight of 1), " + n[ 2 ] + " outside (in " + n[ 3 ]
						+ " of them the image of the canvas has data), " + n[ 4 ] + " beyond it on a sheared axis; with a negative border " + n[ 5 ] + " pixels beyond the data have a weight" );

				assertTrue( n[ 0 ] > 20000 / ( ds * ds * ds ), what + ": " + Arrays.toString( n ) );
				assertTrue( n[ 3 ] > 10000 / ( ds * ds * ds ), what + ": " + Arrays.toString( n ) );
				assertTrue( n[ 4 ] > 10000 / ( ds * ds * ds ), what + ": " + Arrays.toString( n ) );
				assertTrue( n[ 5 ] > 1000 / ( ds * ds * ds ), what + ": " + Arrays.toString( n ) );

				if ( ds == 1 )
					assertTrue( n[ 1 ] > 5000, what + ": " + Arrays.toString( n ) );
			}
		}
	}

	/**
	 * A sheared view that is not wider than twice its integer shear has no valid region: its region is empty, its
	 * mask and weight are 0 and its image is outside everywhere, its bounds are reached by no block, and the
	 * combiners work with it.
	 */
	@Test
	public void aShearedViewWithoutValidRegionIsNowhere()
	{
		final List< TileSpec > tiles = Arrays.asList(
				new TileSpec( new long[] { 0, 0, 0 }, new long[] { 7, 40, 16 }, new double[] { 3, 0 }, 1000 ),
				tile( 0, 0, 0, 3, 0 ).constant( 2000 ) );

		final SpimData2 data = data( tiles );
		final Interval world = world( tiles );

		for ( final int ds : new int[] { 1, 2 } )
		{
			final Interval box = downsampled( world, ds );
			final Opened narrow = new Opened( data, views( data ).get( 0 ), box, ds );
			final Opened wide = new Opened( data, views( data ).get( 1 ), box, ds );

			assertTrue( narrow.region.isEmpty() );
			assertFalse( narrow.region.isImage() );
			assertNull( narrow.region.box() );
			assertFalse( wide.region.isEmpty() );

			final float[] border = new float[] { -2, -2, -2 };
			final float[] range = new float[] { 8, 8, 4 };

			final BlockSupplier< FloatType > image = BlkViews.image( narrow.image, narrow.transform, 1, 1, 0, narrow.region );
			final BlockSupplier< FloatType > weight = BlkViews.blending( narrow.region, border, range );

			for ( final byte b : bytes( BlkViews.mask( narrow.region, null ), box ) )
				assertEquals( 0, b );

			for ( final float[] values : Arrays.asList( copy( image, box ), copy( weight, box ) ) )
				for ( final float v : values )
					assertEquals( 0f, v );

			// (the image of the interval of the canvas has data: 1000 in the raw stack and 1 in the padding)
			assertTrue( TestShearedFusion.count( copy( BlkViews.image( narrow.image, narrow.transform, 1, 1, 0 ), box ), 0 ) < Intervals.numElements( box ) - 20000 / ( ds * ds * ds ) );

			final Interval bounds = BlkViews.bounds( narrow.region, border );
			assertTrue( Intervals.isEmpty( Intervals.intersect( bounds, Intervals.expand( new FinalInterval( box.dimensionsAsLongArray() ), 1000 ) ) ) );

			// the combiners: the view that is nowhere changes nothing
			final BlockSupplier< FloatType > imageWide = BlkViews.image( wide.image, wide.transform, 1, 1, 0, wide.region );
			final BlockSupplier< FloatType > weightWide = BlkViews.blending( wide.region, border, range );
			final Interval boundsWide = BlkViews.bounds( wide.region, border );

			final float[] average = copy( BlkViews.weightedAverage( Arrays.asList( image, imageWide ), Arrays.asList( weight, weightWide ), Arrays.asList( bounds, boundsWide ) ), box );

			assertArrayEquals( copy( BlkViews.weightedAverage( Arrays.asList( imageWide ), Arrays.asList( weightWide ), Arrays.asList( boundsWide ) ), box ), average );
			assertArrayEquals( average, copy( BlkViews.weightedAverage( Arrays.asList( image, imageWide ), Arrays.asList( weight, weightWide ), null ), box ) );
			assertArrayEquals( copy( weightWide, box ), copy( BlkViews.sum( Arrays.asList( weight, weightWide ), Arrays.asList( bounds, boundsWide ) ), box ) );

			assertTrue( TestShearedFusion.count( average, 2000 ) > 10000 / ( ds * ds * ds ) );
		}
	}

	/** a mask in target coordinates: {@code value} where x is below {@code limit} in dimension {@code d}, 0 elsewhere */
	static BlockSupplier< UnsignedByteType > below( final int d, final long limit, final int value )
	{
		return new BlockSupplier< UnsignedByteType >()
		{
			@Override
			public void copy( final Interval interval, final Object dest )
			{
				final byte[] data = ( byte[] ) dest;
				final long[] dim = interval.dimensionsAsLongArray();
				final long[] pos = new long[ 3 ];
				int i = 0;

				for ( pos[ 2 ] = interval.min( 2 ); pos[ 2 ] < interval.min( 2 ) + dim[ 2 ]; ++pos[ 2 ] )
					for ( pos[ 1 ] = interval.min( 1 ); pos[ 1 ] < interval.min( 1 ) + dim[ 1 ]; ++pos[ 1 ] )
						for ( pos[ 0 ] = interval.min( 0 ); pos[ 0 ] < interval.min( 0 ) + dim[ 0 ]; ++pos[ 0 ] )
							data[ i++ ] = pos[ d ] < limit ? ( byte ) value : 0;
			}

			@Override
			public BlockSupplier< UnsignedByteType > threadSafe() { return this; }

			@Override
			public BlockSupplier< UnsignedByteType > independentCopy() { return this; }

			@Override
			public int numDimensions() { return 3; }

			@Override
			public UnsignedByteType getType() { return new UnsignedByteType(); }
		};
	}

	/**
	 * A region restricted by a mask in target coordinates (0 / 1 or 0 / 255): mask, weight and image are what they
	 * were where the mask is not 0, and 0 (the image: outside) where it is 0; a second mask is ANDed as well. For an
	 * ordinary and for a sheared view. This is how the mask of a view joins the interface.
	 */
	@Test
	public void aMaskRestrictsARegion()
	{
		for ( final boolean sheared : new boolean[] { false, true } )
		{
			final List< TileSpec > tiles = sheared ? sideBySide( 3.4, 0 ) : unsheared( sideBySide( 3.4, 0 ) );
			final SpimData2 data = data( tiles );
			final Interval world = world( tiles );
			final Interval box = downsampled( world, 1 );
			final long[] dim = box.dimensionsAsLongArray();
			final Opened o = new Opened( data, views( data ).get( 0 ), box, 1 );

			final long limitX = dim[ 0 ] / 3, limitY = dim[ 1 ] / 2;

			final ViewRegion x = o.region.restrictedTo( below( 0, limitX, 1 ) );
			final ViewRegion xy = x.restrictedTo( below( 1, limitY, 255 ) );

			assertNull( o.region.mask() );
			assertNotNull( x.mask() );
			assertEquals( o.region.isImage(), x.isImage() );
			assertThrows( IllegalArgumentException.class, () -> o.region.restrictedTo( null ) );

			final float[] border = new float[] { 1, 1, 0 };
			final float[] range = new float[] { 8, 8, 4 };

			final byte[] mask = bytes( BlkViews.mask( o.region, border ), box );
			final float[] weight = copy( BlkViews.blending( o.region, border, range ), box );
			final float[] image = copy( BlkViews.image( o.image, o.transform, 1, 1, -5, o.region ), box );

			for ( final ViewRegion restricted : Arrays.asList( x, xy ) )
			{
				final byte[] maskR = bytes( BlkViews.mask( restricted, border ), box );
				final float[] weightR = copy( BlkViews.blending( restricted, border, range ), box );
				final float[] imageR = copy( BlkViews.image( o.image, o.transform, 1, 1, -5, restricted ), box );

				// the bounds are those of the box of the region
				assertArrayEquals( BlkViews.bounds( o.region, border ).minAsLongArray(), BlkViews.bounds( restricted, border ).minAsLongArray() );
				assertArrayEquals( BlkViews.bounds( o.region, border ).maxAsLongArray(), BlkViews.bounds( restricted, border ).maxAsLongArray() );

				final long[] n = new long[ 2 ];

				forEachPixel( box, 1, ( px, py, pz, i, p ) -> {
					final boolean valid = px < limitX && ( restricted == x || py < limitY );

					assertEquals( valid ? mask[ i ] : 0, maskR[ i ] );
					assertEquals( valid ? weight[ i ] : 0, weightR[ i ] );
					assertEquals( valid ? image[ i ] : -5, imageR[ i ] );

					if ( mask[ i ] != 0 )
						++n[ valid ? 0 : 1 ];
				} );

				assertTrue( n[ 0 ] > 5000 && n[ 1 ] > 5000, ( sheared ? "sheared: " : "ordinary: " ) + Arrays.toString( n ) );
			}
		}
	}

	/**
	 * The thin-plate-spline fusion evaluates its masks and weights on the images of the views: it refuses sheared
	 * views (which cannot be split, so they do not reach it in the normal workflow) before anything is set up.
	 */
	@Test
	public void theThinPlateSplineFusionRefusesShearedViews()
	{
		final List< TileSpec > tiles = sideBySide( 3.4, 0 );
		final SpimData2 data = data( tiles );

		final IllegalArgumentException e = assertThrows( IllegalArgumentException.class, () -> BlkThinPlateSplineFusion.< FloatType, DoubleType >initWithLoadedDfields(
				null, data.getSequenceDescription().getImgLoader(), views( data ), data.getSequenceDescription().getViewDescriptions(),
				new HashMap<>(), new HashMap<>(), new HashMap<>(), FusionType.AVG, Double.NaN, 1, null, null, world( tiles ), new FloatType(), new int[] { 32, 32, 32 } ) );

		assertTrue( e.getMessage().contains( "sheared" ), e.getMessage() );

		assertThrows( IllegalArgumentException.class, () -> BlkThinPlateSplineFusion.init(
				null, data.getSequenceDescription().getImgLoader(), views( data ), data.getSequenceDescription().getViewDescriptions(),
				new HashMap<>(), FusionType.AVG, Double.NaN, 1, null, null, world( tiles ), new FloatType(), new int[] { 32, 32, 32 } ) );
	}

	/** counts how often a block is asked for */
	static class Counting< T extends NativeType< T > > implements BlockSupplier< T >
	{
		final BlockSupplier< T > blocks;
		final AtomicInteger asked = new AtomicInteger();

		Counting( final BlockSupplier< T > blocks )
		{
			this.blocks = blocks;
		}

		@Override
		public void copy( final Interval interval, final Object dest )
		{
			asked.incrementAndGet();
			blocks.copy( interval, dest );
		}

		@Override
		public BlockSupplier< T > threadSafe() { return this; }

		@Override
		public BlockSupplier< T > independentCopy() { return this; }

		@Override
		public int numDimensions() { return blocks.numDimensions(); }

		@Override
		public T getType() { return blocks.getType(); }
	}

	/**
	 * The data of a sheared view is a parallelepiped that fills little of its bounding box. The bounds of its region
	 * remember it: the combiners do not ask the view for a block that lies in its bounding box, but beyond its data.
	 */
	@Test
	public void theCombinersAskAShearedViewWhereItsDataIs()
	{
		final List< TileSpec > tiles = Collections.singletonList( tile( 0, 0, 0, 3, 0 ) );
		final SpimData2 data = data( tiles );
		final Interval world = world( tiles );
		final Opened o = new Opened( data, views( data ).get( 0 ), world, 1 );

		final float[] border = new float[] { -2, -2, -2 };
		final float[] range = new float[] { 8, 8, 4 };
		final Interval bounds = BlkViews.bounds( o.region, border );

		// the canvas is 109 px wide; in the last planes the data starts at x = 45, in the first ones it ends at x = 63
		// (blocks in the coordinates of the box, whose min is 0)
		final long[] toBox = new long[] { -world.min( 0 ), -world.min( 1 ), -world.min( 2 ) };
		final Interval inPaddingOfLastPlanes = Intervals.translate( new FinalInterval( new long[] { 2, 5, 32 }, new long[] { 20, 30, 37 } ), toBox );
		final Interval inPaddingOfFirstPlanes = Intervals.translate( new FinalInterval( new long[] { 85, 5, 0 }, new long[] { 105, 30, 5 } ), toBox );
		final Interval inData = Intervals.translate( new FinalInterval( new long[] { 50, 5, 15 }, new long[] { 60, 30, 20 } ), toBox );

		for ( final Interval block : Arrays.asList( inPaddingOfLastPlanes, inPaddingOfFirstPlanes, inData ) )
		{
			// all three lie in the bounding box of the view
			assertTrue( Intervals.contains( bounds, block ), Util.printInterval( block ) + " in " + Util.printInterval( bounds ) );

			final Counting< FloatType > image = new Counting<>( BlkViews.image( o.image, o.transform, 1, 1, 0, o.region ) );
			final Counting< FloatType > weight = new Counting<>( BlkViews.blending( o.region, border, range ) );
			final List< BlockSupplier< FloatType > > images = Collections.singletonList( image );
			final List< BlockSupplier< FloatType > > weights = Collections.singletonList( weight );
			final float[] dest = new float[ Util.safeInt( Intervals.numElements( block ) ) ];

			BlkViews.weightedAverage( images, weights, Collections.singletonList( bounds ) ).copy( block, dest );
			BlkViews.sum( weights, Collections.singletonList( bounds ) ).copy( block, dest );

			final boolean hasData = ( block == inData );

			assertEquals( hasData ? 1 : 0, image.asked.get(), Util.printInterval( block ) );
			assertEquals( hasData ? 2 : 0, weight.asked.get(), Util.printInterval( block ) );

			// with the bounding box alone the view is asked, and has nothing
			final Interval boundingBox = new FinalInterval( bounds );
			BlkViews.sum( weights, Collections.singletonList( boundingBox ) ).copy( block, dest );

			assertEquals( hasData ? 3 : 1, weight.asked.get(), Util.printInterval( block ) );

			if ( !hasData )
				for ( final float v : dest )
					assertEquals( 0f, v );
		}
	}
}
