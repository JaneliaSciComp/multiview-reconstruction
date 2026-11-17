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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.janelia.saalfeldlab.n5.GzipCompression;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.janelia.saalfeldlab.n5.universe.metadata.axes.Axis;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.OmeNgffMetadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.plugin.Import_Masks;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskBox;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskStore;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskTools;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask.Plane;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.ValidRegion;
import net.preibisch.mvrecon.process.validregion.ViewMaskRegion;
import util.URITools;

/**
 * Stored masks ({@link MaskStore}, {@code masks.zarr} next to the XML): how they are laid out, their AND levels,
 * the import of masks made elsewhere, masks made in MVR that wait in memory for the save, a dataset that is saved
 * to another location, and a mask whose data is gone.
 */
public class TestMaskStore
{
	@TempDir
	Path dir;

	@AfterEach
	public void resetStore()
	{
		MaskStore.existenceCheckMillis = 2000;
	}

	static final long[] SIZE = new long[] { 40, 30, 20 };
	static final int[][] FACTORS = new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 2 } };

	/** two timepoints of two tiles with two channels each: view setups 0 - 3 */
	SpimData2 data( final String name ) throws Exception
	{
		return MaskTestTools.dataset( dir.resolve( name ), SIZE, 2, 2, 2, FACTORS, 30, ( s, t, x, y, z ) -> 100 + s );
	}

	/** a number in [0, 1) for a pixel */
	static double unit( final long x, final long y, final long z, final int k )
	{
		long h = x * 73856093L ^ y * 19349663L ^ z * 83492791L ^ k * 50331653L;
		h ^= ( h >>> 15 );
		h *= 0x2545F4914F6CDD1DL;
		h ^= ( h >>> 29 );

		return ( h >>> 11 ) * 0x1.0p-53;
	}

	/**
	 * Whether a voxel of a test mask is valid: a ball that is cut off by a plane, with some holes of single voxels, so
	 * that coarser levels have blocks that are entirely valid, entirely invalid, and mixed.
	 */
	static boolean pattern( final long x, final long y, final long z, final long[] size, final int seed )
	{
		final double dx = ( x - 0.45 * size[ 0 ] ) / ( 0.42 * size[ 0 ] );
		final double dy = ( y - 0.5 * size[ 1 ] ) / ( 0.45 * size[ 1 ] );
		final double dz = size[ 2 ] == 1 ? 0 : ( z - 0.5 * size[ 2 ] ) / ( 0.6 * size[ 2 ] );

		return dx * dx + dy * dy + dz * dz < 1 && x + y + seed > 0.2 * ( size[ 0 ] + size[ 1 ] ) && unit( x, y, z, seed ) > 0.004;
	}

	/** a test mask of a size (2 or 3 dimensions) with the given values for valid voxels, 0 for invalid ones */
	static Img< UnsignedShortType > mask( final long[] size, final int seed, final int... validValues )
	{
		final Img< UnsignedShortType > img = ArrayImgs.unsignedShorts( size );
		final long[] size3 = size.length == 3 ? size : new long[] { size[ 0 ], size[ 1 ], 1 };
		final Cursor< UnsignedShortType > c = img.localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();

			final long x = c.getLongPosition( 0 ), y = c.getLongPosition( 1 ), z = size.length == 3 ? c.getLongPosition( 2 ) : 0;

			c.get().set( pattern( x, y, z, size3, seed ) ? validValues[ ( int ) ( ( x + 3 * y + 5 * z ) % validValues.length ) ] : 0 );
		}

		return img;
	}

	/** every level of a stored mask holds 0 and 255 only and is the AND of the voxels of level 0 it covers */
	static void assertLevels( final MaskStore.Levels levels, final Img< UnsignedShortType > source )
	{
		final int n = source.numDimensions();
		final int[] axes = levels.mask().plane().axes();

		for ( int l = 0; l < levels.numLevels(); ++l )
		{
			final RandomAccessibleInterval< UnsignedByteType > img = levels.image( l );
			final long[] f = levels.factors( l );

			assertEquals( n, img.numDimensions() );

			for ( int d = 0; d < n; ++d )
				assertEquals( ( source.dimension( d ) + f[ axes[ d ] ] - 1 ) / f[ axes[ d ] ], img.dimension( d ), "the size of level " + l + " is rounded up" );

			final Cursor< UnsignedByteType > c = Views.iterable( img ).localizingCursor();

			long valid = 0;

			while ( c.hasNext() )
			{
				c.fwd();

				// the voxels of the source that the voxel covers
				final long[] min = new long[ n ], max = new long[ n ];

				for ( int d = 0; d < n; ++d )
				{
					min[ d ] = c.getLongPosition( d ) * f[ axes[ d ] ];
					max[ d ] = Math.min( min[ d ] + f[ axes[ d ] ] - 1, source.dimension( d ) - 1 );
				}

				boolean all = true;
				final Cursor< UnsignedShortType > s = Views.interval( source, new FinalInterval( min, max ) ).cursor();

				while ( s.hasNext() )
					all &= s.next().get() != 0;

				assertEquals( all ? 255 : 0, c.get().get(), "level " + l + " at " + Arrays.toString( c.positionAsLongArray() ) );

				valid += all ? 1 : 0;
			}

			assertTrue( valid > 0, "level " + l + " has valid voxels" );
		}
	}

	@Test
	public void storedMasksAndTheirLevels() throws Exception
	{
		final MaskStore store = MaskStore.get( dir.resolve( "store" ).toUri() );

		assertFalse( store.exists() );
		assertTrue( store.list().isEmpty() );
		assertFalse( store.isConforming( "tissue" ) );

		// a 3D mask at full resolution with two coarser levels; values that are not 0 become 255
		final Img< UnsignedShortType > source = mask( SIZE, 0, 1, 7, 255, 60000 );
		final MaskStore.Levels levels = store.write( new StoredMask( "tissue", Plane.XYZ, null ), source, Arrays.asList( new long[] { 4, 4, 2 }, new long[] { 2, 2, 1 }, new long[] { 2, 2, 1 } ) );

		assertEquals( 3, levels.numLevels() );
		assertArrayEquals( new long[] { 1, 1, 1 }, levels.factors( 0 ) );
		assertArrayEquals( new long[] { 2, 2, 1 }, levels.factors( 1 ), "the levels are sorted, each once" );
		assertArrayEquals( new long[] { 4, 4, 2 }, levels.factors( 2 ) );
		assertArrayEquals( SIZE, levels.size( 0 ) );
		assertArrayEquals( new long[] { 10, 8, 10 }, levels.size( 2 ) );
		assertLevels( levels, source );

		// the level to look a pyramid level of the image up in
		assertEquals( 0, levels.levelFor( new long[] { 1, 1, 1 } ) );
		assertEquals( 1, levels.levelFor( new long[] { 2, 2, 1 } ) );
		assertEquals( 2, levels.levelFor( new long[] { 4, 4, 2 } ) );
		assertEquals( 2, levels.levelFor( new long[] { 8, 8, 4 } ), "a coarser image level is made of whole voxels of the coarsest mask level" );
		assertEquals( 1, levels.levelFor( new long[] { 4, 4, 1 } ), "(4, 4, 2) does not divide (4, 4, 1)" );
		assertEquals( 0, levels.levelFor( new long[] { 1, 1, 2 } ) );

		// what is on disk: a Zarr v3 group with OME-Zarr metadata and the marker, 3D arrays (z, y, x), 8 bit
		final Path group = dir.resolve( "store" ).resolve( MaskStore.CONTAINER ).resolve( "tissue" );
		final String json = new String( Files.readAllBytes( group.resolve( "zarr.json" ) ), StandardCharsets.UTF_8 );

		assertTrue( json.contains( "\"" + MaskStore.MARKER + "\"" ) && json.contains( "\"plane\":\"XYZ\"" ) && json.contains( "\"multiscales\"" ), json );
		assertTrue( json.replace( " ", "" ).contains( "\"axes\":[{\"type\":\"space\",\"name\":\"z\"},{\"type\":\"space\",\"name\":\"y\"},{\"type\":\"space\",\"name\":\"x\"}]" ), json );

		final String array = new String( Files.readAllBytes( group.resolve( "0" ).resolve( "zarr.json" ) ), StandardCharsets.UTF_8 ).replace( " ", "" );

		assertTrue( array.contains( "\"shape\":[20,30,40]" ) && array.contains( "\"data_type\":\"uint8\"" ), array );

		assertTrue( store.exists() && store.exists( "tissue" ) && store.isConforming( "tissue" ) );
		assertEquals( Arrays.asList( "tissue" ), store.list() );
		assertEquals( "XYZ", store.marker( "tissue" ).plane );
		assertEquals( "tissue-2", store.uniqueName( "tissue" ) );
		assertEquals( "my_mask", store.uniqueName( "my mask" ) );

		// a mask is never overwritten
		assertThrows( IllegalStateException.class, () -> store.write( new StoredMask( "tissue", Plane.XYZ, null ), source, null ) );

		// 2D masks: the two axes of the plane, in the order of the arrays
		final long[][] sizes = new long[][] { { 40, 30 }, { 40, 20 }, { 30, 20 } };
		final Plane[] planes = new Plane[] { Plane.XY, Plane.XZ, Plane.YZ };
		final String[] omeAxes = new String[] { "\"y\"},{\"type\":\"space\",\"name\":\"x\"}", "\"z\"},{\"type\":\"space\",\"name\":\"x\"}", "\"z\"},{\"type\":\"space\",\"name\":\"y\"}" };

		for ( int i = 0; i < 3; ++i )
		{
			final Img< UnsignedShortType > source2d = mask( sizes[ i ], i + 1, 255 );
			final MaskStore.Levels levels2d = store.write( new StoredMask( "plane" + planes[ i ], planes[ i ], null ), source2d, Arrays.asList( new long[] { 2, 2, 1 }, new long[] { 4, 4, 2 } ) );

			assertEquals( 2, levels2d.image( 0 ).numDimensions() );
			assertArrayEquals( planes[ i ].toXYZ( sizes[ i ], 1 ), levels2d.size( 0 ) );
			assertEquals( 1, levels2d.factors( 2 )[ 3 - planes[ i ].axes()[ 0 ] - planes[ i ].axes()[ 1 ] ], "the axis the mask is constant along has no factor" );
			assertLevels( levels2d, source2d );

			final String json2d = new String( Files.readAllBytes( dir.resolve( "store" ).resolve( MaskStore.CONTAINER ).resolve( "plane" + planes[ i ] ).resolve( "zarr.json" ) ), StandardCharsets.UTF_8 ).replace( " ", "" );

			assertTrue( json2d.contains( "\"axes\":[{\"type\":\"space\",\"name\":" + omeAxes[ i ] + "]" ), json2d );
			assertEquals( planes[ i ], store.levels( new StoredMask( "plane" + planes[ i ], planes[ i ], null ) ).mask().plane() );
		}

		assertEquals( 4, store.list().size() );

		// a definition that says something else than the mask is
		assertThrows( IllegalStateException.class, () -> store.levels( new StoredMask( "tissue", Plane.XY, null ) ) );
		assertThrows( IllegalStateException.class, () -> store.levels( new StoredMask( "tissue", Plane.XYZ, new long[] { 2, 2, 2 } ) ) );

		// what MVR wrote can be read as a mask made elsewhere
		final MaskStore.Source asSource = MaskStore.readSource( store.getContainerURI(), "planeXZ" );

		assertEquals( Plane.XZ, asSource.plane );
		assertArrayEquals( new long[] { 40, 20 }, asSource.image.dimensionsAsLongArray() );

		// removing is explicit
		assertTrue( store.remove( "planeYZ" ) );
		assertFalse( store.exists( "planeYZ" ) );
		assertFalse( store.remove( "planeYZ" ) );
	}

	/** writes an image as an outside tool does: a Zarr array, or an OME-Zarr image with one level and the given axes */
	static void writeOutside( final URI container, final StorageFormat format, final String group, final Img< UnsignedShortType > img, final String... omeAxes )
	{
		try ( final N5Writer writer = URITools.instantiateN5Writer( format, container ) )
		{
			final int n = img.numDimensions();
			final int[] blockSize = new int[ n ];
			Arrays.fill( blockSize, 16 );

			if ( omeAxes.length == 0 )
			{
				N5Utils.save( img, writer, group, blockSize, new GzipCompression() );
				return;
			}

			final String path = group.isEmpty() ? "/" : group;

			writer.createGroup( path );
			N5Utils.save( img, writer, ( group.isEmpty() ? "" : group + "/" ) + "0", blockSize, new GzipCompression() );

			final Axis[] axes = new Axis[ n ];
			final double[][] scales = new double[ 1 ][ n ], translations = new double[ 1 ][ n ];

			for ( int i = 0; i < n; ++i )
			{
				axes[ i ] = new Axis( omeAxes[ i ].equals( "t" ) ? Axis.TIME : omeAxes[ i ].equals( "c" ) ? Axis.CHANNEL : Axis.SPACE, omeAxes[ i ], null );
				scales[ 0 ][ i ] = 1;
			}

			final boolean v3 = format == StorageFormat.ZARR;
			final OmeNgffMetadata meta = OmeNgffMetadata.buildForWriting( n, "image", v3 ? "0.5" : "0.4", axes, new String[] { "0" }, scales, translations );

			if ( v3 )
				writer.setAttribute( path, "ome", meta );
			else
				writer.setAttribute( path, "multiscales", meta.multiscales );
		}
	}

	/** the valid pixels of a view at full resolution as the dataset's masks say, in flat order */
	static byte[] validPixels( final SpimData2 data, final ViewId view )
	{
		final ViewDescription vd = data.getSequenceDescription().getViewDescription( view );
		final BinaryMask mask = ViewMaskRegion.onLevel( data.getViewMasks(), view, vd.getViewSetup(), new double[] { 1, 1, 1 }, SIZE );

		return mask == null ? null : mask.read( new FinalInterval( SIZE ) );
	}

	static void assertPixels( final SpimData2 data, final ViewId view, final long[] maskSize, final int seed, final String what )
	{
		final byte[] valid = validPixels( data, view );

		assertNotNull( valid, what + ": the view has a mask" );

		for ( int z = 0; z < SIZE[ 2 ]; ++z )
			for ( int y = 0; y < SIZE[ 1 ]; ++y )
				for ( int x = 0; x < SIZE[ 0 ]; ++x )
					assertEquals( pattern( x, y, z, maskSize, seed ) ? 1 : 0, valid[ ( int ) ( ( z * SIZE[ 1 ] + y ) * SIZE[ 0 ] + x ) ], what + " at (" + x + ", " + y + ", " + z + ")" );
	}

	@Test
	public void importOfMasksMadeElsewhere() throws Exception
	{
		final SpimData2 data = data( "import" );
		final ViewMasks masks = data.getViewMasks();
		final MaskStore store = masks.store();
		final List< ViewId > all = MaskTestTools.views( data );

		// what a Python tool writes for a 3D array: Zarr v2, OME-Zarr 0.4, axes z, y, x, values 0 / 1 / 7 / 65535, 16 bit
		final URI outside = dir.resolve( "outside" ).resolve( "tissue.ome.zarr" ).toUri();
		writeOutside( outside, StorageFormat.ZARR2, "", mask( SIZE, 0, 1, 7, 65535 ), "z", "y", "x" );

		assertEquals( StorageFormat.ZARR2, MaskStore.detectFormat( outside, "" ) );

		// one mask for all views
		final StoredMask tissue = MaskTools.importMask( data, all, outside, "", null, null, null );

		assertEquals( new StoredMask( "tissue", Plane.XYZ, null ), tissue, "named after the container, 3D by its axes, full resolution" );
		assertTrue( store.isConforming( "tissue" ) );
		assertEquals( 1, masks.getDefinitions().size() );
		assertEquals( 8, masks.getAssignments().size() );

		// every value that is not 0 became 255, and the levels of the pyramid of the views were added with AND
		final MaskStore.Levels levels = store.levels( tissue );

		assertEquals( 3, levels.numLevels() );
		assertArrayEquals( new long[] { 2, 2, 1 }, levels.factors( 1 ) );
		assertArrayEquals( new long[] { 4, 4, 2 }, levels.factors( 2 ) );
		assertLevels( levels, mask( SIZE, 0, 1 ) );
		assertPixels( data, all.get( 3 ), SIZE, 0, "the imported mask" );

		// already in masks.zarr and conforming: assigned, not copied
		MaskTools.removeMasks( data, all );
		assertTrue( masks.isEmpty() );

		final StoredMask again = MaskTools.importMask( data, MaskTestTools.views( 0, 0, 1, 1 ), store.getContainerURI(), "tissue", null, null, "another name" );

		assertEquals( tissue, again );
		assertEquals( Arrays.asList( "tissue" ), store.list(), "nothing was copied" );
		assertEquals( 2, masks.getAssignments().size() );

		// what is asked for has to be what the mask is
		assertThrows( IllegalArgumentException.class, () -> MaskTools.importMask( data, all, store.getContainerURI(), "tissue", Plane.XY, null, null ) );
		assertThrows( IllegalArgumentException.class, () -> MaskTools.importMask( data, all, store.getContainerURI(), "tissue", null, new long[] { 2, 2, 1 }, null ) );

		// in masks.zarr, but not written by MVR (a plain array someone put there): copied under another name
		writeOutside( store.getContainerURI(), StorageFormat.ZARR, "byhand", mask( SIZE, 3, 9 ) );

		assertFalse( store.isConforming( "byhand" ) );

		final StoredMask byHand = MaskTools.importMask( data, MaskTestTools.views( 0, 2 ), store.getContainerURI(), "byhand", null, null, null );

		assertEquals( "byhand-2", byHand.name() );
		assertTrue( store.isConforming( "byhand-2" ) && !store.isConforming( "byhand" ) );
		assertPixels( data, new ViewId( 0, 2 ), SIZE, 3, "the mask that was copied inside the store" );

		// a 5D array with channel and time axes of the size 1, Zarr v3 (what the image export writes), as a group of a container
		final URI v3 = dir.resolve( "outside" ).resolve( "all.zarr" ).toUri();
		final Img< UnsignedShortType > img5d = ArrayImgs.unsignedShorts( SIZE[ 0 ], SIZE[ 1 ], SIZE[ 2 ], 1, 1 );
		final Cursor< UnsignedShortType > c5 = img5d.localizingCursor();

		while ( c5.hasNext() )
		{
			c5.fwd();
			c5.get().set( pattern( c5.getLongPosition( 0 ), c5.getLongPosition( 1 ), c5.getLongPosition( 2 ), SIZE, 5 ) ? 300 : 0 );
		}

		writeOutside( v3, StorageFormat.ZARR, "fused/tile0", img5d, "t", "c", "z", "y", "x" );

		final StoredMask from5d = MaskTools.importMask( data, MaskTestTools.views( 0, 3 ), v3, "fused/tile0", null, null, null );

		assertEquals( new StoredMask( "tile0", Plane.XYZ, null ), from5d );
		assertPixels( data, new ViewId( 0, 3 ), SIZE, 5, "the mask from a 5D image" );

		// a mask with a channel axis of more than one channel is no mask
		writeOutside( v3, StorageFormat.ZARR, "twochannels", ArrayImgs.unsignedShorts( SIZE[ 0 ], SIZE[ 1 ], SIZE[ 2 ], 2 ), "c", "z", "y", "x" );
		assertThrows( IllegalArgumentException.class, () -> MaskTools.importMask( data, all, v3, "twochannels", null, null, null ) );

		// a 2D image (y, x) from elsewhere that is meant as an XZ mask: the plane has to be said, then the axes are (z, x)
		final long[] xz = new long[] { SIZE[ 0 ], SIZE[ 2 ] };
		writeOutside( v3, StorageFormat.ZARR, "projection", mask( xz, 6, 1 ), "y", "x" );

		final StoredMask projection = MaskTools.importMask( data, MaskTestTools.views( 1, 0 ), v3, "projection", Plane.XZ, null, "side view" );

		assertEquals( new StoredMask( "side_view", Plane.XZ, null ), projection );

		final byte[] side = validPixels( data, new ViewId( 1, 0 ) );

		for ( int z = 0; z < SIZE[ 2 ]; ++z )
			for ( int y = 0; y < SIZE[ 1 ]; ++y )
				for ( int x = 0; x < SIZE[ 0 ]; ++x )
					assertEquals( pattern( x, z, 0, new long[] { xz[ 0 ], xz[ 1 ], 1 }, 6 ) ? 1 : 0, side[ ( int ) ( ( z * SIZE[ 1 ] + y ) * SIZE[ 0 ] + x ) ], "an XZ mask is constant along y" );

		// a plain 2D array has no axes that say its plane
		writeOutside( v3, StorageFormat.ZARR, "plain2d", mask( xz, 6, 1 ) );
		assertThrows( IllegalArgumentException.class, () -> MaskTools.importMask( data, all, v3, "plain2d", null, null, null ) );
		assertThrows( IllegalArgumentException.class, () -> MaskTools.importMask( data, all, v3, "plain2d", Plane.XYZ, null, null ), "a 2D array is no 3D mask" );

		// a mask that does not fit the stored image of the views is refused before anything is copied or changed
		final int definitions = masks.getDefinitions().size();
		final List< String > before = store.list();

		writeOutside( v3, StorageFormat.ZARR, "wrongsize", mask( new long[] { 41, 30, 20 }, 0, 1 ), "z", "y", "x" );

		final IllegalArgumentException wrong = assertThrows( IllegalArgumentException.class, () -> MaskTools.importMask( data, all, v3, "wrongsize", null, null, null ) );

		assertTrue( wrong.getMessage().contains( "[41, 30, 20]" ) && wrong.getMessage().contains( "[40, 30, 20]" ) && wrong.getMessage().contains( "does not fit" ), wrong.getMessage() );
		assertEquals( before, store.list() );
		assertEquals( definitions, masks.getDefinitions().size() );

		// a full-resolution mask is not a mask at half the resolution
		assertThrows( IllegalArgumentException.class, () -> MaskTools.importMask( data, all, outside, "", null, new long[] { 2, 2, 1 }, null ) );

		// what is not there
		assertThrows( IllegalArgumentException.class, () -> MaskTools.importMask( data, all, dir.resolve( "nothing.zarr" ).toUri(), "", null, null, null ) );
		assertThrows( IllegalArgumentException.class, () -> MaskTools.importMask( data, all, v3, "nogroup", null, null, null ) );
	}

	@Test
	public void importByPattern() throws Exception
	{
		final SpimData2 data = data( "pattern" );
		final ViewMasks masks = data.getViewMasks();
		final List< ViewId > all = MaskTestTools.views( data );

		// one mask per channel, at a quarter of the resolution in x and y and half in z
		final long[] quarter = new long[] { 10, 8, 10 };

		for ( int channel = 0; channel < 2; ++channel )
			writeOutside( dir.resolve( "outside" ).resolve( "channel" + channel + ".zarr" ).toUri(), StorageFormat.ZARR, "", mask( quarter, 10 + channel, 1 ), "z", "y", "x" );

		assertTrue( Import_Masks.importMasks( data, all, dir.resolve( "outside" ).resolve( "channel{c}.zarr" ).toString(), 1, null, new long[] { 4, 4, 2 } ) );

		assertEquals( 2, masks.getDefinitions().size(), "one definition per channel" );
		assertEquals( 8, masks.getAssignments().size() );

		for ( final ViewId view : all )
		{
			final int channel = data.getSequenceDescription().getViewSetups().get( view.getViewSetupId() ).getChannel().getId();
			final StoredMask stored = masks.get( view ).stored();

			assertEquals( new StoredMask( "channel" + channel, Plane.XYZ, new long[] { 4, 4, 2 } ), stored );

			// a voxel of the mask stands for 4 x 4 x 2 pixels of the view
			final byte[] valid = validPixels( data, view );

			for ( int z = 0; z < SIZE[ 2 ]; z += 3 )
				for ( int y = 0; y < SIZE[ 1 ]; ++y )
					for ( int x = 0; x < SIZE[ 0 ]; ++x )
						assertEquals( pattern( x / 4, y / 4, z / 2, quarter, 10 + channel ) ? 1 : 0, valid[ ( int ) ( ( z * SIZE[ 1 ] + y ) * SIZE[ 0 ] + x ) ] );
		}

		// the mask is at the downsampling (4, 4, 2), which is the last level of the views: no coarser level to add
		assertEquals( 1, masks.store().levels( masks.get( all.get( 0 ) ).stored() ).numLevels() );

		// one mask per view for the views of timepoint 1, as groups of one container; their boxes stay
		MaskTools.addBox( data, all, MaskBox.range( 2, 2, 17, true ) );

		final URI perView = dir.resolve( "outside" ).resolve( "views.zarr" ).toUri();
		final List< ViewId > timepoint1 = all.subList( 4, 8 );

		for ( final ViewId view : timepoint1 )
			writeOutside( perView, StorageFormat.ZARR, "tp" + view.getTimePointId() + "/setup" + view.getViewSetupId(), mask( SIZE, 20 + view.getViewSetupId(), 1 ), "z", "y", "x" );

		final Map< String, StoredMask > imported = MaskTools.importMasks( data, timepoint1, dir.resolve( "outside" ).resolve( "views.zarr" ) + "/tp{t}/setup{s}", null, null );

		assertEquals( 4, imported.size() );
		assertEquals( 6, masks.getDefinitions().size(), "two for the channels of timepoint 0, four for the views of timepoint 1" );

		for ( final ViewId view : timepoint1 )
		{
			assertEquals( "setup" + view.getViewSetupId(), masks.get( view ).stored().name() );
			assertEquals( 1, masks.get( view ).boxes().size(), "the boxes of the view are kept" );

			final byte[] valid = validPixels( data, view );

			for ( int z = 0; z < SIZE[ 2 ]; ++z )
				for ( int y = 0; y < SIZE[ 1 ]; y += 2 )
					for ( int x = 0; x < SIZE[ 0 ]; ++x )
						assertEquals( z >= 2 && z <= 17 && pattern( x, y, z, SIZE, 20 + view.getViewSetupId() ) ? 1 : 0, valid[ ( int ) ( ( z * SIZE[ 1 ] + y ) * SIZE[ 0 ] + x ) ], "stored mask AND boxes" );
		}

		assertEquals( new StoredMask( "channel0", Plane.XYZ, new long[] { 4, 4, 2 } ), masks.get( all.get( 0 ) ).stored(), "timepoint 0 keeps its masks" );

		// the masks survive the XML
		final URI xml = dir.resolve( "pattern" ).resolve( "dataset.xml" ).toUri();

		assertTrue( new XmlIoSpimData2().save( data, xml ) );

		final SpimData2 loaded = new XmlIoSpimData2().load( xml );

		assertEquals( masks.getDefinitions(), loaded.getViewMasks().getDefinitions() );
		assertEquals( masks.getAssignments(), loaded.getViewMasks().getAssignments() );
		assertArrayEquals( validPixels( data, all.get( 5 ) ), validPixels( loaded, all.get( 5 ) ) );
	}

	@Test
	public void masksMadeInMvrWaitForTheSave() throws Exception
	{
		final SpimData2 data = data( "memory" );
		final ViewMasks masks = data.getViewMasks();
		final List< ViewId > views = MaskTestTools.views( 0, 0, 0, 1, 1, 2 );

		// a 2D mask in XY, made in MVR (e.g. from a projection), at half the resolution
		final long[] half = new long[] { 20, 15 };
		final Img< FloatType > projection = ArrayImgs.floats( half );
		final Cursor< FloatType > c = projection.localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();
			c.get().set( pattern( c.getLongPosition( 0 ), c.getLongPosition( 1 ), 0, new long[] { 20, 15, 1 }, 30 ) ? 0.25f : 0f );
		}

		final StoredMask mask = MaskTools.addMask( data, views, projection, Plane.XY, new long[] { 2, 2, 1 }, "from projection" );

		assertEquals( new StoredMask( "from_projection", Plane.XY, new long[] { 2, 2, 1 } ), mask );
		assertEquals( 1, masks.held().size() );
		assertFalse( masks.store().exists( mask.name() ), "nothing is written yet" );

		// it is used from memory
		final byte[] inMemory = validPixels( data, views.get( 2 ) );

		for ( int z = 0; z < SIZE[ 2 ]; z += 7 )
			for ( int y = 0; y < SIZE[ 1 ]; ++y )
				for ( int x = 0; x < SIZE[ 0 ]; ++x )
					assertEquals( pattern( x / 2, y / 2, 0, new long[] { 20, 15, 1 }, 30 ) ? 1 : 0, inMemory[ ( int ) ( ( z * SIZE[ 1 ] + y ) * SIZE[ 0 ] + x ) ], "an XY mask is constant along z" );

		// a mask that does not fit is refused, and a mask that no view uses any more is gone
		assertThrows( IllegalArgumentException.class, () -> MaskTools.addMask( data, views, ArrayImgs.unsignedBytes( 20, 16 ), Plane.XY, new long[] { 2, 2, 1 }, "wrong" ) );
		assertThrows( IllegalArgumentException.class, () -> MaskTools.addMask( data, views, ArrayImgs.unsignedBytes( 20, 15, 10 ), Plane.XY, new long[] { 2, 2, 1 }, "wrong" ) );

		final StoredMask dropped = MaskTools.addMask( data, MaskTestTools.views( 1, 3 ), ArrayImgs.unsignedBytes( 40, 30 ), Plane.XY, null, "dropped" );

		assertEquals( 2, masks.held().size() );
		MaskTools.removeMasks( data, MaskTestTools.views( 1, 3 ) );
		assertEquals( 1, masks.held().size() );
		assertFalse( masks.held().containsKey( dropped.name() ) );

		// the save of the dataset writes it, with the levels of the pyramid of its views that are coarser
		final URI xml = dir.resolve( "memory" ).resolve( "dataset.xml" ).toUri();

		assertTrue( new XmlIoSpimData2().save( data, xml ) );
		assertTrue( masks.held().isEmpty() );
		assertTrue( masks.store().isConforming( "from_projection" ) );
		assertFalse( masks.store().exists( "dropped" ) );

		final MaskStore.Levels levels = masks.store().levels( mask );

		assertEquals( 2, levels.numLevels(), "the mask is at (2, 2), the pyramid has (4, 4) as well" );
		assertArrayEquals( new long[] { 2, 2, 1 }, levels.factors( 1 ) );
		assertArrayEquals( inMemory, validPixels( data, views.get( 2 ) ), "the same mask from the store" );

		// and the dataset that is loaded uses it
		final SpimData2 loaded = new XmlIoSpimData2().load( xml );

		assertEquals( mask, loaded.getViewMasks().get( views.get( 0 ) ).stored() );
		assertArrayEquals( inMemory, validPixels( loaded, views.get( 0 ) ) );
		assertNull( validPixels( loaded, new ViewId( 1, 3 ) ) );

		// a second mask of the same name gets another name when it is written
		MaskTools.addMask( loaded, MaskTestTools.views( 1, 3 ), ArrayImgs.unsignedBytes( 40, 30 ), Plane.XY, null, "from projection" );
		assertTrue( new XmlIoSpimData2().save( loaded, xml ) );
		assertEquals( "from_projection-2", loaded.getViewMasks().get( new ViewId( 1, 3 ) ).stored().name() );
		assertEquals( 2, loaded.getViewMasks().store().list().size() );
	}

	static void delete( final Path directory ) throws IOException
	{
		try ( final Stream< Path > files = Files.walk( directory ) )
		{
			files.sorted( Comparator.reverseOrder() ).forEach( p -> p.toFile().delete() );
		}
	}

	@Test
	public void savedToAnotherLocationAndDataThatIsGone() throws Exception
	{
		final SpimData2 data = data( "here" );
		final List< ViewId > all = MaskTestTools.views( data );

		final URI outside = dir.resolve( "outside" ).resolve( "tissue.zarr" ).toUri();
		writeOutside( outside, StorageFormat.ZARR, "", mask( SIZE, 0, 1 ), "z", "y", "x" );

		MaskTools.importMask( data, all, outside, "", null, null, null );
		MaskTools.addBox( data, all.subList( 0, 2 ), MaskBox.range( 0, 5, 30, true ) );

		final XmlIoSpimData2 io = new XmlIoSpimData2();
		final URI here = dir.resolve( "here" ).resolve( "dataset.xml" ).toUri();

		assertTrue( io.save( data, here ) );

		final byte[] valid = validPixels( data, all.get( 0 ) );

		// the XML is saved to another directory (the images stay where they are): the stored masks are copied there
		final SpimData2 loaded = io.load( here );
		final URI there = dir.resolve( "there" ).resolve( "dataset.xml" ).toUri();

		Files.createDirectories( dir.resolve( "there" ) );
		assertTrue( io.save( loaded, there ) );

		assertTrue( Files.exists( dir.resolve( "there" ).resolve( MaskStore.CONTAINER ).resolve( "tissue" ).resolve( "zarr.json" ) ) );
		assertTrue( Files.exists( dir.resolve( "here" ).resolve( MaskStore.CONTAINER ).resolve( "tissue" ).resolve( "zarr.json" ) ), "the masks at the old location stay" );
		assertEquals( dir.resolve( "there" ), java.nio.file.Paths.get( loaded.getViewMasks().getLocation() ) );
		assertEquals( 3, MaskStore.get( dir.resolve( "there" ).toUri() ).levels( loaded.getViewMasks().get( all.get( 3 ) ).stored() ).numLevels() );

		final SpimData2 moved = io.load( there );

		assertEquals( data.getViewMasks().getAssignments(), moved.getViewMasks().getAssignments() );
		assertArrayEquals( valid, validPixels( moved, all.get( 0 ) ) );

		// saved there again: nothing to copy, and a mask of that name that is another mask does not get in the way
		assertTrue( io.save( moved, there ) );
		assertEquals( Arrays.asList( "tissue" ), MaskStore.get( dir.resolve( "there" ).toUri() ).list() );

		final Path third = dir.resolve( "third" );
		Files.createDirectories( third );
		MaskStore.get( third.toUri() ).write( new StoredMask( "tissue", Plane.XY, null ), ArrayImgs.unsignedBytes( 12, 12 ), null );

		final SpimData2 again = io.load( there );
		assertTrue( io.save( again, third.resolve( "dataset.xml" ).toUri() ) );
		assertEquals( "tissue-2", again.getViewMasks().get( all.get( 0 ) ).stored().name(), "the copy got another name, and the dataset uses it" );
		assertArrayEquals( valid, validPixels( io.load( third.resolve( "dataset.xml" ).toUri() ), all.get( 0 ) ) );

		// the data of the masks is gone (also for a JVM that has the masks opened): the dataset loads all the same ...
		MaskStore.existenceCheckMillis = 0;
		delete( dir.resolve( "there" ).resolve( MaskStore.CONTAINER ) );

		final SpimData2 broken = io.load( there );

		assertEquals( 8, broken.getViewMasks().getAssignments().size(), "the XML lists the masks" );

		// ... and the first use fails, naming the view and where the mask should be
		final ViewId view = all.get( 5 );
		final ViewDescription vd = broken.getSequenceDescription().getViewDescription( view );

		final IllegalStateException gone = assertThrows( IllegalStateException.class, () -> ViewMaskRegion.onLevel( broken.getViewMasks(), view, vd.getViewSetup(), new double[] { 1, 1, 1 }, SIZE ) );

		assertTrue( gone.getMessage().contains( "timepoint 1" ) && gone.getMessage().contains( "setup 1" ), gone.getMessage() );
		assertTrue( gone.getMessage().contains( "tissue" ) && gone.getMessage().contains( "there" ) && gone.getMessage().contains( MaskStore.CONTAINER ), gone.getMessage() );

		final DownsampleTools.Opened opened = DownsampleTools.openAndDownsampleDetailed( broken.getSequenceDescription().getImgLoader(), vd, new long[] { 2, 2, 1 }, false );

		assertThrows( IllegalStateException.class, () -> ValidRegion.of( vd, opened, broken.getViewMasks() ), "never taken as 'everything is valid'" );
		assertThrows( IllegalStateException.class, () -> MaskTools.assign( broken, all, broken.getViewMasks().get( view ).stored() ) );

		// it can still be saved (the XML goes on listing the masks), also to another place
		assertTrue( io.save( broken, there ) );
		Files.createDirectories( dir.resolve( "fourth" ) );
		assertTrue( io.save( broken, dir.resolve( "fourth" ).resolve( "dataset.xml" ).toUri() ) );
		assertEquals( 8, io.load( dir.resolve( "fourth" ).resolve( "dataset.xml" ).toUri() ).getViewMasks().getAssignments().size() );

		// a group that is there but was not written by MVR is not used either
		writeOutside( MaskStore.get( dir.resolve( "there" ).toUri() ).getContainerURI(), StorageFormat.ZARR, "tissue", mask( SIZE, 0, 1 ) );

		final SpimData2 notConforming = io.load( there );
		final IllegalStateException noMarker = assertThrows( IllegalStateException.class, () -> validPixels( notConforming, view ) );

		assertTrue( noMarker.getMessage().contains( MaskStore.MARKER ), noMarker.getMessage() );
		assertNotEquals( gone.getMessage(), noMarker.getMessage() );
	}
}
