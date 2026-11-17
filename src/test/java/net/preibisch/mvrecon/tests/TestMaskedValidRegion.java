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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskBox;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskStore;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskTools;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask.Plane;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoG;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoGParameters;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.ScaleSpace;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.ScaleSpaceDetectionParameters;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;
import net.preibisch.mvrecon.process.validregion.ImageMask;
import net.preibisch.mvrecon.process.validregion.ValidRegion;

/**
 * The valid region of a view with a mask on the images the detection opens ({@link ValidRegion#of(
 * mpicbg.spim.data.generic.sequence.BasicViewDescription, DownsampleTools.Opened, ViewMasks)}): footprint AND stored
 * mask AND box set, at pyramid levels, after on-the-fly halving and for a sheared view; and the detections on it.
 * <p>
 * What is expected is computed here from the definition, pixel by pixel of the stored image: a pixel of an opened
 * image is valid only if every pixel of the stored image that was averaged into it is valid (pixel q of a level with
 * the factor f averages the pixels f q to f q + f - 1; a halving averages the pixels 2p - 1, 2p, 2p + 1), and for a
 * sheared view if all of them are raw pixels at all.
 */
public class TestMaskedValidRegion
{
	@TempDir
	Path dir;

	static final ViewId VIEW = new ViewId( 0, 0 );

	interface Pixels
	{
		boolean valid( long x, long y, long z );
	}

	static ViewDescription vd( final SpimData2 data )
	{
		return data.getSequenceDescription().getViewDescription( VIEW );
	}

	static long clamp( final long v, final long size )
	{
		return Math.min( Math.max( v, 0 ), size - 1 );
	}

	/**
	 * Compares the valid region of an opened image with the definition.
	 *
	 * @param raw - the size of the stored image
	 * @param shear - the shear of the view along x in pixels per plane, 0 for a view that is not sheared
	 * @param definition - which pixels of the stored image are valid
	 * @return the number of valid pixels of the opened image
	 */
	static long assertValidRegion( final String what, final SpimData2 data, final long[] downsampling, final long[] raw, final double shear, final Pixels definition )
	{
		final DownsampleTools.Opened opened = DownsampleTools.openAndDownsampleDetailed( data.getSequenceDescription().getImgLoader(), vd( data ), downsampling, false );
		final ValidRegion valid = ValidRegion.of( vd( data ), opened, data.getViewMasks() );

		final Interval image = new FinalInterval( opened.img );
		final long[] size = image.dimensionsAsLongArray();
		final String name = what + " at " + Arrays.toString( downsampling ) + " (level " + Arrays.toString( opened.levelFactors ) + ", halved " + Arrays.toString( opened.halvings ) + ")";

		assertFalse( valid.isEverything(), name );

		final long[] f = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
			f[ d ] = Math.round( opened.levelFactors[ d ] );

		// the level of a sheared view: its integer shear (rounded half away from zero), its raw size, where plane 0 lies in the canvas
		final long n = ( long ) ( Math.signum( shear ) * Math.floor( Math.abs( shear * f[ 2 ] / f[ 0 ] ) + 0.5 ) );
		final long rawLevelWidth = opened.levelSize[ 0 ] - Math.abs( n ) * ( opened.levelSize[ 2 ] - 1 );
		final long offset = n < 0 ? -n * ( opened.levelSize[ 2 ] - 1 ) : 0;

		final byte[] expected = new byte[ ( int ) ( size[ 0 ] * size[ 1 ] * size[ 2 ] ) ];

		long count = 0;
		int i = 0;

		for ( long pz = 0; pz < size[ 2 ]; ++pz )
			for ( long py = 0; py < size[ 1 ]; ++py )
				for ( long px = 0; px < size[ 0 ]; ++px )
				{
					final long[] p = new long[] { px, py, pz };
					final long[] l0 = new long[ 3 ], l1 = new long[ 3 ];

					// the pixels of the level that were averaged into the pixel
					for ( int d = 0; d < 3; ++d )
					{
						final long k = 1L << opened.halvings[ d ];

						l0[ d ] = Math.max( k * p[ d ] - ( k - 1 ), 0 );
						l1[ d ] = Math.min( k * p[ d ] + ( k - 1 ), opened.levelSize[ d ] - 1 );
					}

					boolean all = true;

					for ( long z = l0[ 2 ]; z <= l1[ 2 ] && all; ++z )
						for ( long y = l0[ 1 ]; y <= l1[ 1 ] && all; ++y )
							for ( long x = l0[ 0 ]; x <= l1[ 0 ] && all; ++x )
							{
								// the pixel of the raw level that the pixel of the level (the canvas) holds
								final long rx = x - offset - n * z;

								if ( rx < 0 || rx >= rawLevelWidth )
								{
									all = false;
									break;
								}

								// the pixels of the stored image that were averaged into it
								for ( long sz = f[ 2 ] * z; sz <= Math.min( f[ 2 ] * z + f[ 2 ] - 1, raw[ 2 ] - 1 ) && all; ++sz )
									for ( long sy = f[ 1 ] * y; sy <= Math.min( f[ 1 ] * y + f[ 1 ] - 1, raw[ 1 ] - 1 ) && all; ++sy )
										for ( long sx = f[ 0 ] * rx; sx <= Math.min( f[ 0 ] * rx + f[ 0 ] - 1, raw[ 0 ] - 1 ) && all; ++sx )
											all = definition.valid( sx, sy, sz );
							}

					expected[ i++ ] = all ? ( byte ) 1 : 0;
					count += all ? 1 : 0;
				}

		// all pixels at once, and in blocks
		final byte[] read = valid.read( image );

		for ( int j = 0; j < expected.length; ++j )
			if ( expected[ j ] != read[ j ] )
				fail( name + ": pixel (" + j % size[ 0 ] + ", " + ( j / size[ 0 ] ) % size[ 1 ] + ", " + j / ( size[ 0 ] * size[ 1 ] ) + ") is " + ( read[ j ] != 0 ? "valid" : "invalid" ) + ", expected " + ( expected[ j ] != 0 ? "valid" : "invalid" ) );

		for ( final FinalInterval block : BinaryMask.tiles( image, new int[] { 7, 5, 3 } ) )
		{
			boolean any = false, every = true;

			for ( long z = block.min( 2 ); z <= block.max( 2 ); ++z )
				for ( long y = block.min( 1 ); y <= block.max( 1 ); ++y )
					for ( long x = block.min( 0 ); x <= block.max( 0 ); ++x )
					{
						final boolean e = expected[ ( int ) ( ( z * size[ 1 ] + y ) * size[ 0 ] + x ) ] != 0;

						any |= e;
						every &= e;
					}

			final Validity validity = valid.validity( block );

			if ( validity == Validity.ALL_VALID )
				assertTrue( every, name + ": block " + block + " is not entirely valid" );

			if ( validity == Validity.ALL_INVALID )
				assertFalse( any, name + ": block " + block + " is not entirely invalid" );

			assertEquals( every ? Validity.ALL_VALID : any ? Validity.MIXED : Validity.ALL_INVALID, valid.exactValidity( block ), name + ": block " + block );
		}

		// single pixels, the mask as an image, and every second pixel
		final net.imglib2.RandomAccess< UnsignedByteType > ra = valid.asRandomAccessible().randomAccess();

		for ( int j = 0; j < expected.length; j += 37 )
		{
			final long[] p = new long[] { j % size[ 0 ], ( j / size[ 0 ] ) % size[ 1 ], j / ( size[ 0 ] * size[ 1 ] ) };

			assertEquals( expected[ j ] != 0, valid.isValid( p ), name + ": pixel " + Arrays.toString( p ) );
			assertEquals( expected[ j ] != 0 ? 255 : 0, ra.setPositionAndGet( p ).get() );
		}

		final int[] half = new int[] { ( int ) ( size[ 0 ] + 1 ) / 2, ( int ) ( size[ 1 ] + 1 ) / 2, ( int ) ( size[ 2 ] + 1 ) / 2 };
		final byte[] stepped = new byte[ half[ 0 ] * half[ 1 ] * half[ 2 ] ];

		valid.subsampled( 2 ).read( new long[ 3 ], half, null, stepped );

		for ( int z = 0; z < half[ 2 ]; ++z )
			for ( int y = 0; y < half[ 1 ]; ++y )
				for ( int x = 0; x < half[ 0 ]; ++x )
					assertEquals( expected[ ( int ) ( ( 2 * z * size[ 1 ] + 2 * y ) * size[ 0 ] + 2 * x ) ], stepped[ ( z * half[ 1 ] + y ) * half[ 0 ] + x ], name + ": every second pixel" );

		// beyond the image the valid region is mirrored, as the image is by the detections
		assertEquals( expected[ ( int ) ( ( 1 * size[ 1 ] + 2 ) * size[ 0 ] + 3 ) ] != 0, valid.isValid( new long[] { -3, -2, -1 } ), name + ": mirrored" );

		return count;
	}

	/** a mask image of a size (2 or 3 dimensions): 255 where the predicate says valid */
	static Img< UnsignedByteType > image( final long[] size, final Pixels pixels )
	{
		final Img< UnsignedByteType > img = ArrayImgs.unsignedBytes( size );
		final Cursor< UnsignedByteType > c = img.localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();
			c.get().set( pixels.valid( c.getLongPosition( 0 ), c.getLongPosition( 1 ), size.length == 3 ? c.getLongPosition( 2 ) : 0 ) ? 255 : 0 );
		}

		return img;
	}

	/** a blob with a hole and some single invalid voxels, in a grid of the given size */
	static boolean blob( final long x, final long y, final long z, final long[] size, final int seed )
	{
		final double dx = ( x - 0.5 * size[ 0 ] ) / ( 0.46 * size[ 0 ] );
		final double dy = ( y - 0.45 * size[ 1 ] ) / ( 0.44 * size[ 1 ] );
		final double dz = size.length < 3 || size[ 2 ] == 1 ? 0 : ( z - 0.5 * size[ 2 ] ) / ( 0.7 * size[ 2 ] );
		final double r = dx * dx + dy * dy + dz * dz;

		return r < 1 && r > 0.02 && TestMaskStore.unit( x, y, z, seed ) > 0.003;
	}

	/**
	 * A stored mask answers for whole blocks from a summary of its cells that it builds while it is used: never wrong,
	 * and without reading again what it has seen.
	 */
	@Test
	public void blocksOfAStoredMask()
	{
		final long[] size = new long[] { 160, 128, 96 };
		final Pixels pixels = ( x, y, z ) -> x >= 40 && x < 130 && y >= 20 && z < 80 && !( x == 100 && y == 100 && z == 40 );
		final ImageMask mask = new ImageMask( image( size, pixels ) );

		assertEquals( Validity.ALL_VALID, mask.validity( new FinalInterval( new long[] { 64, 32, 0 }, new long[] { 95, 63, 63 } ) ) );
		assertEquals( Validity.ALL_VALID, mask.validity( new FinalInterval( new long[] { 70, 40, 10 }, new long[] { 80, 50, 20 } ) ) );
		assertEquals( Validity.ALL_INVALID, mask.validity( new FinalInterval( new long[] { 0, 0, 0 }, new long[] { 31, 127, 95 } ) ) );
		assertEquals( Validity.ALL_INVALID, mask.validity( new FinalInterval( new long[] { 3, 5, 84 }, new long[] { 20, 9, 95 } ) ) );

		// all invalid, but in a cell that has valid voxels: not known without reading
		final FinalInterval corner = new FinalInterval( new long[] { 140, 5, 90 }, new long[] { 150, 9, 95 } );

		assertEquals( Validity.MIXED, mask.validity( corner ) );
		assertEquals( Validity.ALL_INVALID, mask.exactValidity( corner ) );
		assertEquals( Validity.MIXED, mask.validity( new FinalInterval( new long[] { 30, 40, 10 }, new long[] { 50, 50, 20 } ) ) );

		// a block that is entirely valid in a cell with one invalid voxel: not known without reading, and exact when read
		final FinalInterval nearHole = new FinalInterval( new long[] { 97, 97, 33 }, new long[] { 99, 99, 39 } );

		assertEquals( Validity.MIXED, mask.validity( nearHole ) );
		assertEquals( Validity.ALL_VALID, mask.exactValidity( nearHole ) );
		assertFalse( mask.isValid( new long[] { 100, 100, 40 } ) );
		assertTrue( mask.isValid( new long[] { 101, 100, 40 } ) );

		// never wrong, for blocks all over the mask
		int decided = 0, blocks = 0;

		for ( final FinalInterval block : BinaryMask.tiles( new FinalInterval( size ), new int[] { 24, 40, 16 } ) )
		{
			boolean any = false, every = true;

			for ( long z = block.min( 2 ); z <= block.max( 2 ); ++z )
				for ( long y = block.min( 1 ); y <= block.max( 1 ); ++y )
					for ( long x = block.min( 0 ); x <= block.max( 0 ); ++x )
					{
						any |= pixels.valid( x, y, z );
						every &= pixels.valid( x, y, z );
					}

			final Validity validity = mask.validity( block );

			assertTrue( validity != Validity.ALL_VALID || every, "block " + block );
			assertTrue( validity != Validity.ALL_INVALID || !any, "block " + block );
			assertEquals( every ? Validity.ALL_VALID : any ? Validity.MIXED : Validity.ALL_INVALID, mask.exactValidity( block ) );

			decided += validity != Validity.MIXED ? 1 : 0;
			++blocks;
		}

		assertTrue( decided > blocks / 4, decided + " of " + blocks + " blocks are answered without reading them again" );
	}

	static final long[][] DOWNSAMPLINGS = new long[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 2 }, { 2, 2, 2 }, { 8, 8, 4 }, { 4, 4, 1 }, { 1, 1, 2 } };

	@Test
	public void maskOnLevelsAndHalvedImages() throws Exception
	{
		final long[] raw = new long[] { 64, 48, 32 };
		final int[][] factors = new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 2 } };

		int n = 0;

		//
		// a box set: two additive boxes that touch, a subtractive one in them, a range of planes, one box behind an affine
		//
		{
			final SpimData2 data = MaskTestTools.dataset( dir.resolve( "data" + ( n++ ) ), raw, 1, 1, 1, factors, 0, ( s, t, x, y, z ) -> 100 );
			final List< ViewId > view = Collections.singletonList( VIEW );

			// a view without a mask is valid everywhere, as before
			assertTrue( ValidRegion.of( vd( data ), DownsampleTools.openAndDownsampleDetailed( data.getSequenceDescription().getImgLoader(), vd( data ), new long[] { 2, 2, 1 }, false ), data.getViewMasks() ).isEverything() );

			final AffineTransform3D affine = new AffineTransform3D();
			affine.rotate( 2, 0.3 );
			affine.translate( 3.21, -1.37, 0.4 );

			MaskTools.addBox( data, view, new MaskBox( new double[] { 3, 5, 2 }, new double[] { 30, 40, 29 }, true, null ) );
			MaskTools.addBox( data, view, new MaskBox( new double[] { 31, 5, 2 }, new double[] { 59, 40, 29 }, true, null ) );
			MaskTools.addBox( data, view, new MaskBox( new double[] { 20, 18, 9 }, new double[] { 27, 26, 21 }, false, null ) );
			MaskTools.addBox( data, view, MaskBox.range( 2, 4, 26, true ) );
			MaskTools.addBox( data, view, new MaskBox( new double[] { 40.3, 2.2, 10.1 }, new double[] { 55.4, 14.9, 18.7 }, false, affine ) );

			final Pixels boxes = ( x, y, z ) ->
			{
				final double[] p = new double[ 3 ];
				affine.apply( new double[] { x, y, z }, p );

				final boolean behind = p[ 0 ] >= 40.3 && p[ 0 ] <= 55.4 && p[ 1 ] >= 2.2 && p[ 1 ] <= 14.9 && p[ 2 ] >= 10.1 && p[ 2 ] <= 18.7;
				final boolean added = ( x >= 3 && x <= 59 && y >= 5 && y <= 40 && z >= 2 && z <= 29 ) || ( z >= 4 && z <= 26 );

				return added && !( x >= 20 && x <= 27 && y >= 18 && y <= 26 && z >= 9 && z <= 21 ) && !behind;
			};

			for ( final long[] ds : DOWNSAMPLINGS )
				assertTrue( assertValidRegion( "a box set", data, ds, raw, 0, boxes ) > 0 );
		}

		//
		// a stored 3D mask at full resolution with the pyramid of the view, and the same mask with boxes
		//
		{
			final SpimData2 data = MaskTestTools.dataset( dir.resolve( "data" + ( n++ ) ), raw, 1, 1, 1, factors, 0, ( s, t, x, y, z ) -> 100 );
			final List< ViewId > view = Collections.singletonList( VIEW );
			final Pixels stored = ( x, y, z ) -> blob( x, y, z, raw, 1 );

			final StoredMask mask = new StoredMask( "full", Plane.XYZ, null );
			final MaskStore.Levels levels = data.getViewMasks().store().write( mask, image( raw, stored ), MaskTools.levelFactors( data, view, mask ) );

			assertEquals( 3, levels.numLevels() );
			MaskTools.assign( data, view, mask );

			for ( final long[] ds : DOWNSAMPLINGS )
				assertTrue( assertValidRegion( "a stored 3D mask", data, ds, raw, 0, stored ) > 0 );

			// the same mask without its coarser levels gives the same: a level that is missing costs time only
			final StoredMask alone = new StoredMask( "level0only", Plane.XYZ, null );
			data.getViewMasks().store().write( alone, image( raw, stored ), null );
			MaskTools.assign( data, view, alone );

			for ( final long[] ds : new long[][] { { 2, 2, 1 }, { 4, 4, 2 }, { 8, 8, 4 } } )
				assertValidRegion( "a stored 3D mask without levels", data, ds, raw, 0, stored );

			// stored AND boxes
			MaskTools.assign( data, view, mask );
			MaskTools.addBox( data, view, MaskBox.range( 0, 10, 50, true ) );
			MaskTools.addBox( data, view, new MaskBox( new double[] { 22, 30, 0 }, new double[] { 36, 44, 31 }, false, null ) );

			final Pixels both = ( x, y, z ) -> stored.valid( x, y, z ) && x >= 10 && x <= 50 && !( x >= 22 && x <= 36 && y >= 30 && y <= 44 );

			for ( final long[] ds : DOWNSAMPLINGS )
				assertTrue( assertValidRegion( "a stored mask and boxes", data, ds, raw, 0, both ) > 0 );
		}

		//
		// a stored 3D mask at a downsampling: finer levels of the image look the mask up, coarser ones have AND levels
		//
		for ( final long[] m : new long[][] { { 2, 2, 1 }, { 4, 4, 2 }, { 3, 2, 5 } } )
		{
			final SpimData2 data = MaskTestTools.dataset( dir.resolve( "data" + ( n++ ) ), raw, 1, 1, 1, factors, 0, ( s, t, x, y, z ) -> 100 );
			final List< ViewId > view = Collections.singletonList( VIEW );

			// the mask covers the image: its size is rounded up
			final long[] size = new long[] { ( raw[ 0 ] + m[ 0 ] - 1 ) / m[ 0 ], ( raw[ 1 ] + m[ 1 ] - 1 ) / m[ 1 ], ( raw[ 2 ] + m[ 2 ] - 1 ) / m[ 2 ] };
			final Pixels stored = ( x, y, z ) -> blob( x / m[ 0 ], y / m[ 1 ], z / m[ 2 ], size, 2 );

			final StoredMask mask = new StoredMask( "coarse", Plane.XYZ, m );
			final MaskStore.Levels levels = data.getViewMasks().store().write( mask, image( size, ( x, y, z ) -> blob( x, y, z, size, 2 ) ), MaskTools.levelFactors( data, view, mask ) );

			assertEquals( m[ 0 ] == 2 ? 2 : 1, levels.numLevels(), "the levels of the image that are made of whole voxels of the mask" );
			MaskTools.assign( data, view, mask );

			for ( final long[] ds : DOWNSAMPLINGS )
				assertTrue( assertValidRegion( "a stored 3D mask at " + Arrays.toString( m ), data, ds, raw, 0, stored ) > 0 );
		}

		//
		// a mask whose size is rounded down: the pixels beyond its last voxel take the value of that voxel
		//
		{
			final SpimData2 data = MaskTestTools.dataset( dir.resolve( "data" + ( n++ ) ), raw, 1, 1, 1, factors, 0, ( s, t, x, y, z ) -> 100 );
			final List< ViewId > view = Collections.singletonList( VIEW );
			final long[] m = new long[] { 5, 5, 3 };
			final long[] size = new long[] { raw[ 0 ] / m[ 0 ], raw[ 1 ] / m[ 1 ], raw[ 2 ] / m[ 2 ] };
			final Pixels voxels = ( x, y, z ) -> ( x + y + z ) % 3 != 0;

			final StoredMask mask = new StoredMask( "roundeddown", Plane.XYZ, m );
			data.getViewMasks().store().write( mask, image( size, voxels ), null );
			MaskTools.assign( data, view, mask );

			final Pixels stored = ( x, y, z ) -> voxels.valid( clamp( x / m[ 0 ], size[ 0 ] ), clamp( y / m[ 1 ], size[ 1 ] ), clamp( z / m[ 2 ], size[ 2 ] ) );

			for ( final long[] ds : new long[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 2 } } )
				assertTrue( assertValidRegion( "a stored mask whose size is rounded down", data, ds, raw, 0, stored ) > 0 );
		}

		//
		// 2D masks: constant along the third axis, at full resolution and at a downsampling
		//
		for ( final Plane plane : new Plane[] { Plane.XY, Plane.XZ, Plane.YZ } )
			for ( final long[] m : new long[][] { { 1, 1, 1 }, { 2, 2, 2 } } )
			{
				final SpimData2 data = MaskTestTools.dataset( dir.resolve( "data" + ( n++ ) ), raw, 1, 1, 1, factors, 0, ( s, t, x, y, z ) -> 100 );
				final List< ViewId > view = Collections.singletonList( VIEW );
				final int[] axes = plane.axes();
				final long[] size = new long[] { ( raw[ axes[ 0 ] ] + m[ axes[ 0 ] ] - 1 ) / m[ axes[ 0 ] ], ( raw[ axes[ 1 ] ] + m[ axes[ 1 ] ] - 1 ) / m[ axes[ 1 ] ] };

				final StoredMask mask = MaskTools.addMask( data, view, image( size, ( a, b, c ) -> blob( a, b, 0, size, 3 ) ), plane, m, "plane" );
				final Pixels stored = ( x, y, z ) ->
				{
					final long[] p = new long[] { x, y, z };

					return blob( p[ axes[ 0 ] ] / m[ axes[ 0 ] ], p[ axes[ 1 ] ] / m[ axes[ 1 ] ], 0, size, 3 );
				};

				// from memory
				for ( final long[] ds : new long[][] { { 1, 1, 1 }, { 4, 4, 2 }, { 2, 2, 2 } } )
					assertTrue( assertValidRegion( "a 2D mask in " + plane + " at " + Arrays.toString( m ) + " in memory", data, ds, raw, 0, stored ) > 0 );

				// and written, with its AND levels
				MaskTools.save( data );
				assertTrue( data.getViewMasks().held().isEmpty() );
				assertTrue( data.getViewMasks().store().levels( mask ).numLevels() >= 2 );

				for ( final long[] ds : DOWNSAMPLINGS )
					assertTrue( assertValidRegion( "a 2D mask in " + plane + " at " + Arrays.toString( m ), data, ds, raw, 0, stored ) > 0 );
			}
	}

	@Test
	public void maskOfAShearedView() throws Exception
	{
		final long[] raw = new long[] { 48, 40, 12 };
		int n = 0;

		for ( final double shear : new double[] { 3, -2.6 } )
		{
			final Img< UnsignedShortType > stack = ArrayImgs.unsignedShorts( raw );
			stack.forEach( t -> t.set( 500 ) );

			final SpimData2 data = TestShearDetection.dataset( dir.resolve( "sheared" + ( n++ ) ), stack, new int[] { 1, 2, 4 }, shear, 0 );
			final List< ViewId > view = Collections.singletonList( VIEW );
			final String name = "a sheared view (" + shear + " px per plane)";

			// the footprint alone, as before
			final long[] canvas = vd( data ).getViewSetup().getSize().dimensionsAsLongArray();

			assertEquals( raw[ 0 ] + Math.round( Math.abs( shear ) ) * ( raw[ 2 ] - 1 ), canvas[ 0 ] );

			// masks are defined on the raw stack: boxes ...
			MaskTools.addBox( data, view, new MaskBox( new double[] { 6, 4, 1 }, new double[] { 40, 33, 10 }, true, null ) );
			MaskTools.addBox( data, view, new MaskBox( new double[] { 18, 12, 3 }, new double[] { 25, 20, 7 }, false, null ) );

			final Pixels boxes = ( x, y, z ) -> x >= 6 && x <= 40 && y >= 4 && y <= 33 && z >= 1 && z <= 10 && !( x >= 18 && x <= 25 && y >= 12 && y <= 20 && z >= 3 && z <= 7 );

			for ( final long[] ds : new long[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 2, 2, 2 }, { 1, 1, 2 } } )
				assertTrue( assertValidRegion( name + ", boxes", data, ds, raw, shear, boxes ) > 0 );

			// ... and a stored mask of the size of the raw stack, not of the canvas
			final Pixels stored = ( x, y, z ) -> blob( x, y, z, raw, 4 );
			final StoredMask mask = new StoredMask( "raw", Plane.XYZ, null );

			data.getViewMasks().store().write( mask, image( raw, stored ), MaskTools.levelFactors( data, view, mask ) );
			MaskTools.assign( data, view, mask );

			assertEquals( 3, data.getViewMasks().store().levels( mask ).numLevels(), "the levels of the pyramid of the raw stack" );

			final Pixels both = ( x, y, z ) -> boxes.valid( x, y, z ) && stored.valid( x, y, z );

			for ( final long[] ds : new long[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 }, { 2, 2, 2 } } )
				assertTrue( assertValidRegion( name + ", stored mask and boxes", data, ds, raw, shear, both ) > 0 );

			// a mask of the size of the canvas does not fit
			final StoredMask wrong = new StoredMask( "canvas", Plane.XYZ, null );
			data.getViewMasks().store().write( wrong, ArrayImgs.unsignedBytes( canvas ), null );

			final IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows( IllegalArgumentException.class, () -> MaskTools.assign( data, view, wrong ) );
			assertTrue( e.getMessage().contains( Arrays.toString( raw ) ), e.getMessage() );

			// a box in world coordinates is frozen with the transformation of the raw pixels, not of the canvas
			final AffineTransform3D rawToWorld = MaskTools.rawToWorld( data, VIEW );
			final AffineTransform3D model = TestShearDetection.model( data );
			final long integerShear = Math.round( shear );
			final long offset = integerShear < 0 ? -integerShear * ( raw[ 2 ] - 1 ) : 0;
			final double[] fromRaw = new double[ 3 ], fromCanvas = new double[ 3 ];

			rawToWorld.apply( new double[] { 7, 9, 5 }, fromRaw );
			model.apply( new double[] { 7 + offset + integerShear * 5, 9, 5 }, fromCanvas );

			org.junit.jupiter.api.Assertions.assertArrayEquals( fromCanvas, fromRaw, 1e-9 );
		}
	}

	// ------------------------------------------------------------------------------------------------------------
	// detection
	// ------------------------------------------------------------------------------------------------------------

	static List< InterestPoint > dog( final SpimData2 data, final ViewMasks masks, final long[] downsampling, final double threshold, final int localization, final double min, final double max )
	{
		final DoGParameters p = new DoGParameters( Collections.singletonList( vd( data ) ), ( ImgLoader ) data.getSequenceDescription().getImgLoader(), TestShearDetection.SIGMA, threshold );

		p.downsampling = downsampling;
		p.localization = localization;
		p.minIntensity = min;
		p.maxIntensity = max;
		p.masks = masks;

		return DoG.findInterestPoints( p ).get( VIEW );
	}

	static List< InterestPoint > scaleSpace( final SpimData2 data, final ViewMasks masks, final long[] downsampling, final double threshold, final double min, final double max )
	{
		final ScaleSpaceDetectionParameters p = new ScaleSpaceDetectionParameters( Collections.singletonList( vd( data ) ), ( ImgLoader ) data.getSequenceDescription().getImgLoader() );

		p.downsampling = downsampling;
		p.minIntensity = min;
		p.maxIntensity = max;
		p.scaleSpace.sigmaMin = TestShearDetection.SIGMA;
		p.scaleSpace.threshold = threshold;
		p.scaleSpace.octaves = 2;
		p.masks = masks;

		return ScaleSpace.findInterestPoints( p ).get( VIEW );
	}

	/** @return whether a pixel and all pixels within a radius per dimension are valid */
	static boolean validAround( final ValidRegion valid, final long[] pixel, final int[] radius )
	{
		final long[] min = new long[ 3 ], max = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			min[ d ] = pixel[ d ] - radius[ d ];
			max[ d ] = pixel[ d ] + radius[ d ];
		}

		return valid.exactValidity( new FinalInterval( min, max ) ) == Validity.ALL_VALID;
	}

	/**
	 * Detection in a view with a mask: no point where the view is not valid, and where everything a point depends
	 * on is valid the very point of a detection without the mask (the DoG without localization bit by bit, with a
	 * given intensity range; with localization and for the scale space the same points within a fraction of a pixel).
	 */
	@Test
	public void detectionRespectsMasks() throws Exception
	{
		final long[] dim = new long[] { 192, 128, 48 };
		final double[][] beads = TestShearDetection.beads( dim, 110, 5 );
		final Img< UnsignedShortType > volume = TestShearDetection.volume( dim, beads, 2.0, 1.3, 6 );

		// the masked parts of the image are bright: a detection that looked there would find the edges
		final Pixels invalidBox = ( x, y, z ) -> x >= 120 && x <= 150 && y >= 30 && y <= 90;
		final Pixels stored = ( x, y, z ) ->
		{
			final double dx = ( x - 0.5 * dim[ 0 ] ) / ( 0.46 * dim[ 0 ] ), dy = ( y - 0.45 * dim[ 1 ] ) / ( 0.44 * dim[ 1 ] ), dz = ( z - 0.5 * dim[ 2 ] ) / ( 0.7 * dim[ 2 ] );
			final double r = dx * dx + dy * dy + dz * dz;

			return ( r < 1 && r > 0.02 ) || x < 110;
		};
		final Pixels definition = ( x, y, z ) -> !invalidBox.valid( x, y, z ) && z >= 3 && z <= 44 && stored.valid( x, y, z );

		final Cursor< UnsignedShortType > c = volume.localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();

			if ( invalidBox.valid( c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ) )
				c.get().set( 900 + ( int ) ( 600 * TestMaskStore.unit( c.getLongPosition( 0 ) / 6, c.getLongPosition( 1 ) / 6, c.getLongPosition( 2 ) / 3, 8 ) ) );
		}

		final SpimData2 data = TestShearDetection.dataset( dir.resolve( "detection" ), volume, new int[] { 1, 2 }, Double.NaN, 0 );
		final List< ViewId > view = Collections.singletonList( VIEW );

		MaskTools.addBox( data, view, new MaskBox( new double[] { 120, 30, Double.NEGATIVE_INFINITY }, new double[] { 150, 90, Double.POSITIVE_INFINITY }, false, null ) );
		MaskTools.addBox( data, view, MaskBox.range( 2, 3, 44, true ) );

		final StoredMask mask = new StoredMask( "tissue", Plane.XYZ, null );
		data.getViewMasks().store().write( mask, image( dim, stored ), MaskTools.levelFactors( data, view, mask ) );
		MaskTools.assign( data, view, mask );

		final ViewMasks masks = data.getViewMasks();
		final int reach = TestShearDetection.reach();
		final double min = 150, max = 1600;

		//
		// DoG without localization, at full resolution, at a level of the pyramid, and halved on the fly in z
		//
		for ( final long[] ds : new long[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 1, 1, 2 } } )
		{
			final DownsampleTools.Opened opened = DownsampleTools.openAndDownsampleDetailed( data.getSequenceDescription().getImgLoader(), vd( data ), ds, false );
			final ValidRegion valid = ValidRegion.of( vd( data ), opened, masks );

			assertValidRegion( "the mask of the detection", data, ds, dim, 0, definition );

			final List< InterestPoint > without = dog( data, null, ds, 0.01, 0, min, max );
			final List< InterestPoint > with = dog( data, masks, ds, 0.01, 0, min, max );
			final HashMap< String, InterestPoint > byPosition = TestMaskedDetection.byPosition( with );

			int identical = 0, masked = 0;

			for ( final InterestPoint p : without )
			{
				final long[] pixel = TestShearDetection.pixel( p, ds );

				if ( valid.isValidAround( pixel, reach + 1 ) )
				{
					final InterestPoint q = byPosition.get( TestMaskedDetection.key( p ) );

					if ( q == null )
						fail( "downsampling " + Arrays.toString( ds ) + ": a point far from the mask is missing in the detection with the mask: " + Arrays.toString( p.getL() ) );

					assertEquals( Float.floatToIntBits( p.getResponse() ), Float.floatToIntBits( q.getResponse() ) );
					assertEquals( Float.floatToIntBits( p.getIntensity() ), Float.floatToIntBits( q.getIntensity() ) );
					++identical;
				}
				else if ( !valid.isValid( pixel ) )
				{
					++masked;
				}
			}

			// no point where the view is not valid: the pixel of a point and its direct neighbours are valid, by the
			// valid region and by the definition of the mask
			for ( final InterestPoint p : with )
			{
				final long[] pixel = TestShearDetection.pixel( p, ds );

				assertTrue( valid.isValidAround( pixel, 1 ), "a point next to or in the masked region: " + Arrays.toString( p.getL() ) );
				assertTrue( definition.valid( Math.round( p.getL()[ 0 ] ), Math.round( p.getL()[ 1 ] ), Math.round( p.getL()[ 2 ] ) ), "a point in the masked region: " + Arrays.toString( p.getL() ) );
			}

			IOFunctions.println( "DoG at " + Arrays.toString( ds ) + ": " + without.size() + " points without the mask (" + masked + " of them in the masked region), " + with.size() + " with it, " + identical + " far from the mask are identical" );

			assertTrue( identical >= 5, "points far from the mask: " + identical );
			assertTrue( masked >= 5, "the detection without the mask finds points in the masked region: " + masked );
			assertTrue( with.size() < without.size() );
		}

		//
		// DoG with localization and the scale space
		//
		final long[] full = new long[] { 1, 1, 1 };
		final ValidRegion valid = ValidRegion.of( vd( data ), DownsampleTools.openAndDownsampleDetailed( data.getSequenceDescription().getImgLoader(), vd( data ), full, false ), masks );
		final AffineTransform3D model = TestShearDetection.model( data );

		for ( final boolean scaleSpace : new boolean[] { false, true } )
		{
			final String name = scaleSpace ? "scale space" : "DoG";

			final List< InterestPoint > without = scaleSpace ? scaleSpace( data, null, full, TestShearDetection.THRESHOLD, min, max ) : dog( data, null, full, TestShearDetection.THRESHOLD, 1, min, max );
			final List< InterestPoint > with = scaleSpace ? scaleSpace( data, masks, full, TestShearDetection.THRESHOLD, min, max ) : dog( data, masks, full, TestShearDetection.THRESHOLD, 1, min, max );

			assertNotNull( with );

			// well inside the valid region: the bead and what the detection reads around it (fewer planes than pixels:
			// the planes are four times as far apart)
			final int[] far = scaleSpace ? new int[] { 4 * reach, 4 * reach, 14 } : new int[] { reach + 3, reach + 3, 5 };

			for ( final InterestPoint p : with )
			{
				final InterestPoint q = TestShearDetection.nearest( without, model, TestShearDetection.world( model, p ) );

				// no point in the masked region; the DoG also asks for valid direct neighbours (a coarser octave of the scale
				// space asks its own pixels, which are two pixels of the image apart)
				assertTrue( definition.valid( Math.round( p.getL()[ 0 ] ), Math.round( p.getL()[ 1 ] ), Math.round( p.getL()[ 2 ] ) ), name + ": a point in the masked region: " + Arrays.toString( p.getL() ) );

				if ( !scaleSpace )
					assertTrue( valid.isValidAround( TestShearDetection.pixel( p, full ), 1 ), name + ": a point next to the masked region: " + Arrays.toString( p.getL() ) );

				// far from the mask it is a point of the detection without the mask (close to the mask it may be a point
				// that only shows once the bright masked region no longer enters the filters)
				if ( validAround( valid, TestShearDetection.pixel( p, full ), far ) )
					assertTrue( q != null && TestShearDetection.distance( TestShearDetection.world( model, p ), TestShearDetection.world( model, q ) ) < 0.5, name + ": a point far from the mask that the detection without the mask does not have: " + Arrays.toString( p.getL() ) );
			}

			int inside = 0;

			for ( final InterestPoint p : without )
			{
				if ( !validAround( valid, TestShearDetection.pixel( p, full ), far ) )
					continue;

				++inside;

				final InterestPoint q = TestShearDetection.nearest( with, model, TestShearDetection.world( model, p ) );

				if ( q == null || TestShearDetection.distance( TestShearDetection.world( model, q ), TestShearDetection.world( model, p ) ) > 0.5 )
					fail( name + ": a point far from the mask is missing in the detection with the mask: " + Arrays.toString( p.getL() ) );
			}

			IOFunctions.println( name + ": " + without.size() + " points without the mask, " + with.size() + " with it, " + inside + " far from the mask found again" );

			assertTrue( inside >= 5, name + ": points far from the mask: " + inside );
			assertTrue( with.size() < without.size(), name );
		}
	}
}
