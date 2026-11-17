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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.real.FloatType;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskBox;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskStore;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskTools;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask.Plane;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.Fused;
import net.preibisch.mvrecon.process.fusion.blk.TestShearedFusion.TileSpec;

/**
 * The fusion of views with masks ({@link BlkAffineFusion} with {@link ViewMasks}, {@link TransformedMask},
 * {@link MaskedViews}), on the tiles of {@link TestShearedFusion}.
 * <p>
 * <b>Nothing from masked pixels.</b> Every dataset is written twice: once as it is, and once with every pixel that
 * its mask calls invalid replaced by a very different value ({@value #POISON}). The pyramids are made from those
 * pixels, so a pixel of a coarser level that averages one invalid pixel differs as well. A fused pixel may be taken
 * from a view only where every source pixel of its interpolation is valid, so the fusions of the two datasets must
 * be identical bit for bit: for every fusion type, with n-linear and nearest-neighbour interpolation, at every
 * level, also right at the edge of a mask, where a pixel that is not valid would otherwise enter with a small
 * weight. Without the masks the two fusions differ by tens of thousands.
 * <p>
 * Where a mask is far away the fusion is the fusion without masks, bit for bit; well inside the masked part of a
 * view the fusion is the fusion of the other views; and which fused pixels a view gives is compared with the
 * definition, pixel by pixel of the stored image.
 */
public class TestMaskedFusion
{
	@TempDir
	Path tempDir;

	@AfterEach
	public void resetStore()
	{
		MaskStore.existenceCheckMillis = 2000;
	}

	interface Pixels
	{
		boolean valid( long x, long y, long z );
	}

	/** the fusion types that can be used with masks */
	static final FusionType[] TYPES = new FusionType[] {
			FusionType.AVG, FusionType.MAX_INTENSITY, FusionType.LOWEST_VIEWID_WINS, FusionType.HIGHEST_VIEWID_WINS,
			FusionType.CLOSEST_PIXEL_WINS, FusionType.DEEPEST_INSIDE_WINS };

	/** the fusion types that are refused for views with masks */
	static final FusionType[] REFUSED = new FusionType[] { FusionType.AVG_BLEND, FusionType.AVG_BLEND_CONTENT, FusionType.AVG_CONTENT };

	/** the value of the pixels of a poisoned dataset that the mask calls invalid */
	static final int POISON = 60000;

	static final long[] RAW = TestShearedFusion.RAW;

	/** small boxes for the slow content-based fusion, in the coordinates of the registrations: in the first tile, and where both tiles are */
	static final Interval SMALL = new FinalInterval( new long[] { 8, 12, 12 }, new long[] { 27, 27, 19 } );
	static final Interval OVERLAP = new FinalInterval( new long[] { 42, 12, 12 }, new long[] { 61, 27, 19 } );

	// ------------------------------------------------------------------------------------------------------------
	// the masks of the two tiles, as definitions on the pixels of their stored images (64 x 40 x 16)
	// ------------------------------------------------------------------------------------------------------------

	/** tile 0, boxes: the planes 2 - 13 without a box that lies half in the overlap with tile 1 */
	static final Pixels BOXES_0 = ( x, y, z ) -> z >= 2 && z <= 13 && !( x >= 30 && x <= 50 && y >= 8 && y <= 25 );

	/** tile 1, boxes: everything but a box in the overlap with tile 0 */
	static final Pixels BOXES_1 = ( x, y, z ) -> !( x >= 5 && x <= 20 && y >= 20 && y <= 35 && z >= 4 && z <= 9 );

	/** tile 0, stored at the downsampling (2, 2, 1): a voxel stands for 2 x 2 pixels */
	static final Pixels VOXELS_0 = ( x, y, z ) -> z >= 2 && !( x >= 15 && x <= 25 && y >= 4 && y <= 12 ) && !( x == 7 && y == 15 && z == 8 );

	static final Pixels STORED_0 = ( x, y, z ) -> VOXELS_0.valid( x / 2, y / 2, z );

	/** tile 1, stored at full resolution: everything but a ball in the overlap and single pixels */
	static final Pixels STORED_1 = ( x, y, z ) ->
	{
		final double dx = ( x - 12 ) / 9.0, dy = ( y - 27 ) / 8.0, dz = ( z - 7 ) / 4.0;

		return dx * dx + dy * dy + dz * dz >= 1 && !( x == 40 && y == 10 && z == 3 ) && !( x == 2 && y == 5 && z == 12 );
	};

	/** a tile whose invalid pixels hold {@link #POISON} */
	static TileSpec poisoned( final TileSpec tile, final Pixels definition )
	{
		return new TileSpec( tile.offset, tile.size, tile.shear, tile.constant )
		{
			@Override
			int value( final long x, final long y, final long z )
			{
				return definition.valid( x, y, z ) ? super.value( x, y, z ) : POISON;
			}
		};
	}

	static Img< UnsignedByteType > image( final long[] size, final Pixels pixels )
	{
		final Img< UnsignedByteType > img = ArrayImgs.unsignedBytes( size );
		final Cursor< UnsignedByteType > c = img.localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();
			c.get().set( pixels.valid( c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ) ? 255 : 0 );
		}

		return img;
	}

	/** gives the two views of a dataset their masks: as boxes, or as stored masks */
	static void addMasks( final SpimData2 data, final boolean stored )
	{
		final List< ViewId > views = TestShearedFusion.views( data );
		final List< ViewId > view0 = views.subList( 0, 1 ), view1 = views.subList( 1, 2 );

		if ( stored )
		{
			final MaskStore store = data.getViewMasks().store();

			final StoredMask mask0 = new StoredMask( "tile0", Plane.XYZ, new long[] { 2, 2, 1 } );
			store.write( mask0, image( new long[] { RAW[ 0 ] / 2, RAW[ 1 ] / 2, RAW[ 2 ] }, VOXELS_0 ), MaskTools.levelFactors( data, view0, mask0 ) );
			MaskTools.assign( data, view0, mask0 );

			final StoredMask mask1 = new StoredMask( "tile1", Plane.XYZ, null );
			store.write( mask1, image( RAW, STORED_1 ), MaskTools.levelFactors( data, view1, mask1 ) );
			MaskTools.assign( data, view1, mask1 );
		}
		else
		{
			MaskTools.addBox( data, view0, MaskBox.range( 2, 2, 13, true ) );
			MaskTools.addBox( data, view0, new MaskBox( new double[] { 30, 8, Double.NEGATIVE_INFINITY }, new double[] { 50, 25, Double.POSITIVE_INFINITY }, false, null ) );
			MaskTools.addBox( data, view1, new MaskBox( new double[] { 5, 20, 4 }, new double[] { 20, 35, 9 }, false, null ) );
		}
	}

	private int numDatasets = 0;

	SpimData2 dataset( final List< TileSpec > tiles )
	{
		return TestShearedFusion.dataset( tempDir.resolve( "masked" + ( numDatasets++ ) ), tiles );
	}

	static Fused fuse(
			final SpimData2 data,
			final Collection< ViewId > views,
			final Map< ViewId, AffineTransform3D > registrations,
			final FusionType type,
			final Interval box,
			final int ds,
			final int interpolation,
			final ViewMasks masks )
	{
		final BlockSupplier< FloatType > blocks = BlkAffineFusion.init(
				null,
				data.getSequenceDescription().getImgLoader(),
				views,
				registrations,
				data.getSequenceDescription().getViewDescriptions(),
				type,
				Double.NaN,
				null,
				interpolation,
				null,
				masks,
				box,
				new FloatType(),
				new int[] { 64, 64, 64 } );

		return new Fused( TestShearedFusion.copy( blocks, box ), box, ds );
	}

	static Fused fuse( final SpimData2 data, final Collection< ViewId > views, final FusionType type, final Interval world, final int ds, final int interpolation, final ViewMasks masks )
	{
		return fuse( data, views, TestShearedFusion.registrations( data, views, ds ), type, TestShearedFusion.downsampled( world, ds ), ds, interpolation, masks );
	}

	static float max( final float[] values )
	{
		float max = -Float.MAX_VALUE;

		for ( final float v : values )
			max = Math.max( max, v );

		return max;
	}

	static int differing( final float[] a, final float[] b )
	{
		int n = 0;

		for ( int i = 0; i < a.length; ++i )
			if ( Float.floatToIntBits( a[ i ] ) != Float.floatToIntBits( b[ i ] ) )
				++n;

		return n;
	}

	static String name( final FusionType type, final int ds, final int interpolation, final boolean stored )
	{
		return type + ", downsampled " + ds + ", " + ( interpolation == 1 ? "n-linear" : "nearest neighbour" ) + ", " + ( stored ? "stored masks" : "boxes" );
	}

	// ------------------------------------------------------------------------------------------------------------
	// nothing from masked pixels
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * The fusions of a dataset and of its poisoned twin are the same, bit for bit: with the masks as boxes and as
	 * stored masks, for every fusion type, with both interpolations, at the given downsamplings.
	 *
	 * @param tiles - two tiles
	 * @param downsamplings - the downsamplings of the fused image; downsampled by f the fusion opens the level (f, f, 1)
	 */
	void assertNothingLeaks( final String what, final List< TileSpec > tiles, final int[] downsamplings )
	{
		for ( final boolean stored : new boolean[] { false, true } )
		{
			final Pixels definition0 = stored ? STORED_0 : BOXES_0, definition1 = stored ? STORED_1 : BOXES_1;

			final SpimData2 clean = dataset( tiles );
			final SpimData2 poison = dataset( Arrays.asList( poisoned( tiles.get( 0 ), definition0 ), poisoned( tiles.get( 1 ), definition1 ) ) );

			addMasks( clean, stored );
			addMasks( poison, stored );

			final List< ViewId > views = TestShearedFusion.views( clean );
			final Interval world = TestShearedFusion.world( tiles );

			for ( final int ds : downsamplings )
				for ( final int interpolation : new int[] { 1, 0 } )
					for ( final FusionType type : TYPES )
					{
						final String name = what + ", " + name( type, ds, interpolation, stored );

						final Fused ofClean = fuse( clean, views, type, world, ds, interpolation, clean.getViewMasks() );
						final Fused ofPoison = fuse( poison, views, type, world, ds, interpolation, poison.getViewMasks() );

						// bit for bit
						assertArrayEquals( ofClean.data, ofPoison.data, name + ": a masked pixel leaks into the fusion" );

						assertTrue( max( ofClean.data ) > 500 && max( ofClean.data ) < 5000, name + ": the fused image has the data of the tiles, " + max( ofClean.data ) );

						// without the masks the poison is all over the fusion, and the masks take data away
						final Fused unmaskedPoison = fuse( poison, views, type, world, ds, interpolation, null );
						final Fused unmaskedClean = fuse( clean, views, type, world, ds, interpolation, null );

						assertTrue( max( unmaskedPoison.data ) > 20000, name + ": without the masks the fusion has the poisoned pixels" );
						assertTrue( differing( ofClean.data, unmaskedClean.data ) > 50, name + ": the masks change the fusion" );
					}
		}
	}

	@Test
	public void nothingFromMaskedPixels()
	{
		assertNothingLeaks( "two tiles side by side", TestShearedFusion.sideBySide(), new int[] { 1, 2, 4 } );
	}

	@Test
	public void nothingFromMaskedPixelsOfShearedViews()
	{
		// the masks are on the raw stacks; the loader re-indexes image and mask alike
		assertNothingLeaks( "two sheared tiles side by side", TestShearedFusion.sideBySide( 3, 0 ), new int[] { 1, 2 } );
		assertNothingLeaks( "two tiles sheared in x and y", TestShearedFusion.sideBySide( -1.6, 1 ), new int[] { 1 } );
	}

	/** registrations that are no translations: rotated and scaled, so that fused pixels fall anywhere between the pixels of the views */
	@Test
	public void nothingFromMaskedPixelsOfRotatedViews()
	{
		final List< TileSpec > tiles = TestShearedFusion.sideBySide();

		final SpimData2 clean = dataset( tiles );
		final SpimData2 poison = dataset( Arrays.asList( poisoned( tiles.get( 0 ), BOXES_0 ), poisoned( tiles.get( 1 ), BOXES_1 ) ) );

		addMasks( clean, false );
		addMasks( poison, false );

		final List< ViewId > views = TestShearedFusion.views( clean );
		final Interval box = TestShearedFusion.world( tiles );

		final AffineTransform3D turn = new AffineTransform3D();
		turn.translate( -50, -20, -18 );
		turn.rotate( 2, 0.21 );
		turn.rotate( 0, -0.13 );
		turn.scale( 0.93, 1.04, 0.97 );
		turn.translate( 50.3, 20.6, 18.2 );

		final Map< ViewId, AffineTransform3D > registrations = TestShearedFusion.registrations( clean, views, 1 );
		registrations.values().forEach( r -> r.preConcatenate( turn ) );

		for ( final int interpolation : new int[] { 1, 0 } )
			for ( final FusionType type : TYPES )
			{
				final String name = "rotated views, " + name( type, 1, interpolation, false );

				final Fused ofClean = fuse( clean, views, registrations, type, box, 1, interpolation, clean.getViewMasks() );
				final Fused ofPoison = fuse( poison, views, registrations, type, box, 1, interpolation, poison.getViewMasks() );

				assertArrayEquals( ofClean.data, ofPoison.data, name + ": a masked pixel leaks into the fusion" );
				assertTrue( max( ofClean.data ) > 500 && max( ofClean.data ) < 5000, name );
				assertTrue( max( fuse( poison, views, registrations, type, box, 1, interpolation, null ).data ) > 20000, name );
			}
	}

	// ------------------------------------------------------------------------------------------------------------
	// where the mask is far, and well inside it
	// ------------------------------------------------------------------------------------------------------------

	static long clamp( final long v, final long size )
	{
		return Math.min( Math.max( v, 0 ), size - 1 );
	}

	/**
	 * @return whether the pixels of a stored image around a position are all valid (all == true) or all invalid
	 *         (all == false); pixels beyond the image are its border pixels
	 */
	static boolean around( final Pixels definition, final double[] r, final long marginXY, final long marginZ, final boolean all )
	{
		for ( long z = ( long ) Math.floor( r[ 2 ] ) - marginZ; z <= ( long ) Math.ceil( r[ 2 ] ) + marginZ; ++z )
			for ( long y = ( long ) Math.floor( r[ 1 ] ) - marginXY; y <= ( long ) Math.ceil( r[ 1 ] ) + marginXY; ++y )
				for ( long x = ( long ) Math.floor( r[ 0 ] ) - marginXY; x <= ( long ) Math.ceil( r[ 0 ] ) + marginXY; ++x )
					if ( definition.valid( clamp( x, RAW[ 0 ] ), clamp( y, RAW[ 1 ] ), clamp( z, RAW[ 2 ] ) ) != all )
						return false;

		return true;
	}

	static boolean farOutside( final double[] r, final long marginXY, final long marginZ )
	{
		return r[ 0 ] < -marginXY || r[ 0 ] > RAW[ 0 ] - 1 + marginXY || r[ 1 ] < -marginXY || r[ 1 ] > RAW[ 1 ] - 1 + marginXY || r[ 2 ] < -marginZ || r[ 2 ] > RAW[ 2 ] - 1 + marginZ;
	}

	/**
	 * Where no mask is near, the fusion with masks is the fusion without them; well inside the masked part of one
	 * view it is the fusion of the other view alone. Bit for bit.
	 */
	@Test
	public void farFromTheMaskAndWellInsideIt()
	{
		final List< TileSpec > tiles = TestShearedFusion.sideBySide();
		final Interval world = TestShearedFusion.world( tiles );

		for ( final boolean stored : new boolean[] { false, true } )
		{
			final Pixels[] definitions = stored ? new Pixels[] { STORED_0, STORED_1 } : new Pixels[] { BOXES_0, BOXES_1 };

			final SpimData2 data = dataset( tiles );
			addMasks( data, stored );

			final List< ViewId > views = TestShearedFusion.views( data );
			final ViewMasks masks = data.getViewMasks();

			for ( final int ds : new int[] { 1, 2 } )
			{
				// where every fused pixel lies: far from the masks of both views, or well inside the masked part of one
				final Interval box = TestShearedFusion.downsampled( world, ds );
				final Fused positions = new Fused( null, box, ds );
				final int total = ( int ) ( positions.dim[ 0 ] * positions.dim[ 1 ] * positions.dim[ 2 ] );
				final boolean[] farFromMasks = new boolean[ total ];
				final boolean[][] dead = new boolean[ 2 ][ total ];

				int index = 0;

				for ( long z = 0; z < positions.dim[ 2 ]; ++z )
					for ( long y = 0; y < positions.dim[ 1 ]; ++y )
						for ( long x = 0; x < positions.dim[ 0 ]; ++x, ++index )
						{
							final double[] p = positions.truthPosition( x, y, z );

							farFromMasks[ index ] = true;

							for ( int i = 0; i < 2; ++i )
							{
								// the position in the stored image of the tile
								final double[] r = new double[] { p[ 0 ] - tiles.get( i ).offset[ 0 ], p[ 1 ] - tiles.get( i ).offset[ 1 ], p[ 2 ] - tiles.get( i ).offset[ 2 ] };
								final boolean outside = farOutside( r, 2 * ds + 2, 3 );

								// a pixel of the opened level stands for ds x ds pixels, and the interpolation reads its neighbours
								farFromMasks[ index ] &= outside || around( definitions[ i ], r, 2 * ds + 1, 2, true );
								dead[ i ][ index ] = !outside && around( definitions[ i ], r, ds, 1, false );
							}
						}

				for ( final int interpolation : new int[] { 1, 0 } )
					for ( final FusionType type : TYPES )
					{
						final String name = name( type, ds, interpolation, stored );

						final Fused masked = fuse( data, views, type, world, ds, interpolation, masks );
						final Fused unmasked = fuse( data, views, type, world, ds, interpolation, null );
						final Fused[] alone = new Fused[] {
								fuse( data, views.subList( 0, 1 ), type, world, ds, interpolation, masks ),
								fuse( data, views.subList( 1, 2 ), type, world, ds, interpolation, masks ) };

						int far = 0, inside = 0, noData = 0;

						for ( int j = 0; j < total; ++j )
						{
							final float v = masked.data[ j ];

							if ( farFromMasks[ j ] )
							{
								if ( Float.floatToIntBits( v ) != Float.floatToIntBits( unmasked.data[ j ] ) )
									fail( name + ", pixel " + j + ": no mask is near, but the fusion with masks has " + v + " and the fusion without " + unmasked.data[ j ] );

								++far;
							}

							for ( int i = 0; i < 2; ++i )
								if ( dead[ i ][ j ] )
								{
									final float other = alone[ 1 - i ].data[ j ];

									if ( Float.floatToIntBits( v ) != Float.floatToIntBits( other ) )
										fail( name + ", pixel " + j + ": inside the masked part of view " + i + ", but the fusion has " + v + " and the other view alone " + other );

									++inside;
									noData += v == 0 ? 1 : 0;
								}
						}

						assertTrue( far > 1000, name + ": pixels far from the masks: " + far );
						assertTrue( inside > 50, name + ": pixels inside the masked parts: " + inside );
						assertTrue( noData > 10 && noData < inside, name + ": a masked part that no other view covers has no data, one that another view covers has the data of that view (" + noData + " of " + inside + ")" );
					}
			}
		}
	}

	// ------------------------------------------------------------------------------------------------------------
	// which pixels a view gives, from the definition
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * One tile of the constant value 1000, registered by a fraction of a pixel, fused as an average: a fused pixel is
	 * 1000 where the view gives it and 0 where it does not. With n-linear interpolation it is given exactly where all
	 * 2 x 2 x 2 source pixels around its position are valid, with nearest-neighbour interpolation where the nearest
	 * one is. Two additive boxes that touch leave no seam, and nothing is lost beyond the pixels next to the mask.
	 */
	@Test
	public void pixelsOfAViewFromTheDefinition()
	{
		final List< TileSpec > tiles = Arrays.asList( TestShearedFusion.tile( 0, 0, 0 ).constant( 1000 ) );
		final SpimData2 data = dataset( tiles );
		final List< ViewId > views = TestShearedFusion.views( data );
		final ViewId view = views.get( 0 );

		// two additive boxes that touch between two pixels and cover the view, and two subtractive ones
		MaskTools.addBox( data, views, new MaskBox( new double[] { Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY }, new double[] { 20.5, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY }, true, null ) );
		MaskTools.addBox( data, views, new MaskBox( new double[] { 20.5, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY }, new double[] { Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY }, true, null ) );
		MaskTools.addBox( data, views, new MaskBox( new double[] { 28, 10, 5 }, new double[] { 40, 22, 10 }, false, null ) );
		MaskTools.addBox( data, views, new MaskBox( new double[] { 9, 30, 2 }, new double[] { 9, 30, 2 }, false, null ) );

		final Pixels definition = ( x, y, z ) -> !( x >= 28 && x <= 40 && y >= 10 && y <= 22 && z >= 5 && z <= 10 ) && !( x == 9 && y == 30 && z == 2 );
		final Interval world = TestShearedFusion.world( tiles );

		for ( final int ds : new int[] { 1, 2 } )
			for ( final int interpolation : new int[] { 1, 0 } )
			{
				final String name = "downsampled " + ds + ", " + ( interpolation == 1 ? "n-linear" : "nearest neighbour" );
				final Interval box = TestShearedFusion.downsampled( world, ds );

				final AffineTransform3D shift = new AffineTransform3D();
				shift.setTranslation( 0.3, 0.6, 0.2 );

				final Map< ViewId, AffineTransform3D > registrations = TestShearedFusion.registrations( data, views, ds );
				registrations.get( view ).preConcatenate( shift );

				final Fused fused = fuse( data, views, registrations, FusionType.AVG, box, ds, interpolation, data.getViewMasks() );

				// the level the fusion opens, and the transformation of its pixels to the fused image
				final AffineTransform3D model = registrations.get( view ).copy();
				final double[] factors = new double[ 3 ];
				final RandomAccessibleInterval< ? > level = DownsampleTools.openDownsampled( data.getSequenceDescription().getImgLoader(), view, model, factors );
				final long[] size = level.dimensionsAsLongArray();
				final long f = Math.round( factors[ 0 ] );

				assertEquals( ds, f, name + ": the level that is opened" );

				final AffineTransform3D toSource = new AffineTransform3D();
				toSource.setTranslation( -box.min( 0 ), -box.min( 1 ), -box.min( 2 ) );
				toSource.concatenate( model );

				final AffineTransform3D fromFused = toSource.inverse();

				// a pixel of the level is valid if all pixels of the stored image it averages are
				final Pixels ofLevel = ( qx, qy, qz ) ->
				{
					for ( long sy = f * qy; sy < f * qy + f; ++sy )
						for ( long sx = f * qx; sx < f * qx + f; ++sx )
							if ( !definition.valid( sx, sy, qz ) )
								return false;

					return true;
				};

				int given = 0, masked = 0, undecided = 0;

				for ( long z = 0; z < fused.dim[ 2 ]; ++z )
					for ( long y = 0; y < fused.dim[ 1 ]; ++y )
						for ( long x = 0; x < fused.dim[ 0 ]; ++x )
						{
							final double[] s = new double[ 3 ];
							fromFused.apply( new double[] { x, y, z }, s );

							final float v = fused.get( x, y, z );

							boolean decided = true, inImage = true;

							for ( int d = 0; d < 3; ++d )
							{
								// on a pixel (n-linear), between two pixels (nearest neighbour), or on a face of the image: not decided here
								final double fraction = s[ d ] - Math.floor( s[ d ] );

								decided &= interpolation == 1 ? fraction > 1e-3 && fraction < 1 - 1e-3 : Math.abs( fraction - 0.5 ) > 1e-3;
								decided &= Math.abs( s[ d ] ) > 1e-3 && Math.abs( s[ d ] - ( size[ d ] - 1 ) ) > 1e-3;
								inImage &= s[ d ] > 0 && s[ d ] < size[ d ] - 1;
							}

							if ( !decided )
							{
								++undecided;
								continue;
							}

							boolean valid = inImage;

							if ( valid && interpolation == 1 )
							{
								final long cx = ( long ) Math.floor( s[ 0 ] ), cy = ( long ) Math.floor( s[ 1 ] ), cz = ( long ) Math.floor( s[ 2 ] );

								for ( long dz = 0; dz <= 1; ++dz )
									for ( long dy = 0; dy <= 1; ++dy )
										for ( long dx = 0; dx <= 1; ++dx )
											valid &= ofLevel.valid( cx + dx, cy + dy, cz + dz );
							}
							else if ( valid )
							{
								valid = ofLevel.valid( Math.round( s[ 0 ] ), Math.round( s[ 1 ] ), Math.round( s[ 2 ] ) );
							}

							if ( v != ( valid ? 1000f : 0f ) )
								fail( name + ", fused pixel (" + x + ", " + y + ", " + z + ") at the position " + Arrays.toString( s ) + " of the view: " + v + ", but the view " + ( valid ? "gives" : "does not give" ) + " it" );

							given += valid ? 1 : 0;
							masked += inImage && !valid ? 1 : 0;
						}

				assertTrue( given > 1000, name + ": " + given + " pixels of the view" );
				assertTrue( masked > 100, name + ": " + masked + " masked pixels" );
				assertTrue( undecided < fused.data.length / 2, name + ": " + undecided + " pixels are not decided" );
			}
	}

	// ------------------------------------------------------------------------------------------------------------
	// what is refused, and what does not change
	// ------------------------------------------------------------------------------------------------------------

	@Test
	public void blendedTypesAreRefusedAndDialogsFallBack()
	{
		// the logic of the dialog and of "display fused": blending is their default, with masks it is the plain average
		assertEquals( FusionType.AVG, MaskedViews.dialogDefault( FusionType.AVG_BLEND, true ) );
		assertEquals( FusionType.AVG_BLEND, MaskedViews.dialogDefault( FusionType.AVG_BLEND, false ) );
		assertEquals( FusionType.AVG, MaskedViews.dialogDefault( FusionType.AVG_BLEND_CONTENT, true ) );
		assertEquals( FusionType.AVG, MaskedViews.dialogDefault( FusionType.AVG_CONTENT, true ) );
		assertEquals( FusionType.AVG_CONTENT, MaskedViews.dialogDefault( FusionType.AVG_CONTENT, false ) );

		for ( final FusionType type : TYPES )
		{
			assertNull( MaskedViews.refusal( type ) );
			assertEquals( type, MaskedViews.fallback( type ) );
			assertEquals( type, MaskedViews.dialogDefault( type, true ) );
		}

		for ( final FusionType type : REFUSED )
		{
			assertNotNull( MaskedViews.refusal( type ) );
			assertEquals( FusionType.AVG, MaskedViews.fallback( type ) );
			assertTrue( MaskedViews.fallbackMessage( type, FusionType.AVG ).contains( type.toString() ) );
		}

		assertEquals( TYPES.length + REFUSED.length, FusionType.values().length, "every fusion type is either available with masks or refused" );

		final List< TileSpec > tiles = TestShearedFusion.sideBySide();
		final SpimData2 data = dataset( tiles );
		final List< ViewId > views = TestShearedFusion.views( data );
		final Interval world = TestShearedFusion.world( tiles );
		final ViewMasks masks = data.getViewMasks();

		assertFalse( MaskedViews.anyMask( masks, views ) );
		assertFalse( MaskedViews.anyMask( null, views ) );

		// one view of the two has a mask
		MaskTools.addBox( data, views.subList( 1, 2 ), MaskBox.range( 2, 2, 13, true ) );

		assertTrue( MaskedViews.anyMask( masks, views ) );
		assertFalse( MaskedViews.anyMask( masks, views.subList( 0, 1 ) ) );

		final double sigma1 = ContentBased.defaultContentBasedSigma1, sigma2 = ContentBased.defaultContentBasedSigma2;

		try
		{
			// the content-based fusion is slow: small sigmas and a small box in the first tile
			ContentBased.defaultContentBasedSigma1 = 2;
			ContentBased.defaultContentBasedSigma2 = 4;

			for ( final FusionType type : REFUSED )
			{
				final Interval interval = type == FusionType.AVG_BLEND ? world : SMALL;

				// an explicit request is an error
				final IllegalArgumentException e = assertThrows( IllegalArgumentException.class, () -> fuse( data, views, type, interval, 1, 1, masks ) );

				assertEquals( MaskedViews.refusal( type ), e.getMessage() );

				// a fusion of views without masks blends as before, whatever other views of the dataset have
				final Fused withMasksOfOthers = fuse( data, views.subList( 0, 1 ), type, interval, 1, 1, masks );
				final Fused before = fuse( data, views.subList( 0, 1 ), type, interval, 1, 1, null );

				assertArrayEquals( before.data, withMasksOfOthers.data, type + ": a view without a mask" );
				assertTrue( max( before.data ) > 500, type + ": the view has data there" );
			}
		}
		finally
		{
			ContentBased.defaultContentBasedSigma1 = sigma1;
			ContentBased.defaultContentBasedSigma2 = sigma2;
		}

		// sheared views without a mask blend as before
		final List< TileSpec > sheared = TestShearedFusion.sideBySide( 3, 0 );
		final SpimData2 shearedData = dataset( sheared );
		final List< ViewId > shearedViews = TestShearedFusion.views( shearedData );

		assertArrayEquals(
				fuse( shearedData, shearedViews, FusionType.AVG_BLEND, TestShearedFusion.world( sheared ), 1, 1, null ).data,
				fuse( shearedData, shearedViews, FusionType.AVG_BLEND, TestShearedFusion.world( sheared ), 1, 1, shearedData.getViewMasks() ).data );

		MaskTools.addBox( shearedData, shearedViews.subList( 0, 1 ), MaskBox.range( 2, 2, 13, true ) );
		assertThrows( IllegalArgumentException.class, () -> fuse( shearedData, shearedViews, FusionType.AVG_BLEND, TestShearedFusion.world( sheared ), 1, 1, shearedData.getViewMasks() ) );
	}

	@Test
	public void withoutMasksNothingChanges()
	{
		final List< TileSpec > tiles = TestShearedFusion.sideBySide();
		final SpimData2 data = dataset( tiles );
		final List< ViewId > views = TestShearedFusion.views( data );
		final Interval world = TestShearedFusion.world( tiles );

		// masks that are valid everywhere: two additive boxes that touch and cover the view, and a stored mask of 255
		final SpimData2 covered = dataset( tiles );

		MaskTools.addBox( covered, views, new MaskBox( new double[] { Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY }, new double[] { 31, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY }, true, null ) );
		MaskTools.addBox( covered, views, new MaskBox( new double[] { 32, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY }, new double[] { Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY }, true, null ) );

		final StoredMask all = new StoredMask( "all", Plane.XYZ, new long[] { 2, 2, 1 } );
		covered.getViewMasks().store().write( all, image( new long[] { RAW[ 0 ] / 2, RAW[ 1 ] / 2, RAW[ 2 ] }, ( x, y, z ) -> true ), MaskTools.levelFactors( covered, views, all ) );
		MaskTools.assign( covered, views.subList( 0, 1 ), all );

		final double sigma1 = ContentBased.defaultContentBasedSigma1, sigma2 = ContentBased.defaultContentBasedSigma2;

		try
		{
			// the content-based fusion is slow: small sigmas and a small box where both tiles are
			ContentBased.defaultContentBasedSigma1 = 2;
			ContentBased.defaultContentBasedSigma2 = 4;

			for ( final FusionType type : FusionType.values() )
			{
				final boolean contentBased = type == FusionType.AVG_CONTENT || type == FusionType.AVG_BLEND_CONTENT;

				for ( final int ds : contentBased ? new int[] { 1 } : new int[] { 1, 2 } )
					for ( final int interpolation : contentBased ? new int[] { 1 } : new int[] { 1, 0 } )
					{
						final String name = type + ", downsampled " + ds + ", interpolation " + interpolation;
						final Interval interval = contentBased ? OVERLAP : world;

						// the methods without masks, and the one with masks for a dataset that has none
						final float[] before = TestShearedFusion.fuse( data, views, type, interval, ds, interpolation, null, null ).data;

						assertTrue( max( before ) > 500, name );
						assertArrayEquals( before, fuse( data, views, type, interval, ds, interpolation, null ).data, name );
						assertArrayEquals( before, fuse( data, views, type, interval, ds, interpolation, data.getViewMasks() ).data, name + ", a dataset without masks" );

						// a mask without an invalid pixel takes nothing away (no seam where the boxes touch)
						if ( MaskedViews.refusal( type ) == null )
							assertArrayEquals( before, fuse( covered, views, type, interval, ds, interpolation, covered.getViewMasks() ).data, name + ", masks that are valid everywhere" );
					}
			}
		}
		finally
		{
			ContentBased.defaultContentBasedSigma1 = sigma1;
			ContentBased.defaultContentBasedSigma2 = sigma2;
		}
	}

	@Test
	public void maskDataThatIsGoneFailsTheFusion() throws Exception
	{
		final List< TileSpec > tiles = TestShearedFusion.sideBySide();
		final SpimData2 data = dataset( tiles );
		final List< ViewId > views = TestShearedFusion.views( data );
		final Interval world = TestShearedFusion.world( tiles );

		addMasks( data, true );

		final Path base = Path.of( data.getBasePathURI() );
		final XmlIoSpimData2 io = new XmlIoSpimData2();

		assertTrue( io.save( data, base.resolve( "dataset.xml" ).toUri() ) );
		assertTrue( max( fuse( io.load( base.resolve( "dataset.xml" ).toUri() ), views, FusionType.AVG, world, 1, 1, data.getViewMasks() ).data ) > 500 );

		// the masks are deleted: the dataset loads, the fusion fails and says which mask of which view is missing
		MaskStore.existenceCheckMillis = 0;

		try ( final Stream< Path > files = Files.walk( base.resolve( MaskStore.CONTAINER ) ) )
		{
			files.sorted( Comparator.reverseOrder() ).forEach( p -> p.toFile().delete() );
		}

		final SpimData2 loaded = io.load( base.resolve( "dataset.xml" ).toUri() );

		assertEquals( 2, loaded.getViewMasks().getAssignments().size() );

		final IllegalStateException e = assertThrows( IllegalStateException.class, () -> fuse( loaded, views, FusionType.AVG, world, 1, 1, loaded.getViewMasks() ) );

		assertTrue( e.getMessage().contains( "tile0" ) && e.getMessage().contains( "setup 0" ) && e.getMessage().contains( MaskStore.CONTAINER ), e.getMessage() );

		// the images are all there: a fusion that is not given the masks still runs
		assertTrue( max( fuse( loaded, views, FusionType.AVG, world, 1, 1, null ).data ) > 500 );
	}
}
