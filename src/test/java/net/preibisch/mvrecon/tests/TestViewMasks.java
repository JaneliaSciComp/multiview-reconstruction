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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.SpimDataException;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalInterval;
import net.imglib2.FinalRealInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.preibisch.mvrecon.fiji.plugin.Import_Masks;
import net.preibisch.mvrecon.fiji.plugin.Split_Views;
import net.preibisch.mvrecon.fiji.plugin.Switch_Attributes;
import net.preibisch.mvrecon.fiji.plugin.resave.ShearResave;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.masks.BoxSet;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskBox;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskDefinition;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskStore;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskTools;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask.Plane;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.fiji.spimdata.masks.XmlIoViewMasks;
import net.preibisch.mvrecon.process.n5api.SpimData2Tools;
import net.preibisch.mvrecon.process.splitting.SplitDistributeEvenly;
import net.preibisch.mvrecon.process.splitting.SplittingTools;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;
import net.preibisch.mvrecon.process.validregion.ViewMaskRegion;

/**
 * The masks of a dataset ({@link ViewMasks}): what a box set means, definitions and their assignment to views, the
 * section of the XML, the programmatic API for boxes ({@link MaskTools}), and that copies of a dataset carry the
 * masks or refuse. Stored masks are in {@link TestMaskStore}, the valid region and the detection in
 * {@link TestMaskedValidRegion}, the fusion in {@code TestMaskedFusion}.
 */
public class TestViewMasks
{
	@TempDir
	Path dir;

	static final long[] SIZE = new long[] { 40, 30, 20 };
	static final int[][] FACTORS = new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 2 } };

	/** two timepoints of two tiles (30 px apart along x) with two channels each: view setups 0 - 3 */
	SpimData2 data( final String name ) throws Exception
	{
		return MaskTestTools.dataset( dir.resolve( name ), SIZE, 2, 2, 2, FACTORS, 30, ( s, t, x, y, z ) -> 100 + s );
	}

	interface Pixels
	{
		boolean valid( long x, long y, long z );
	}

	static MaskBox box( final boolean additive, final double x0, final double x1, final double y0, final double y1, final double z0, final double z1 )
	{
		return new MaskBox( new double[] { x0, y0, z0 }, new double[] { x1, y1, z1 }, additive, null );
	}

	static final double INF = Double.POSITIVE_INFINITY;

	/** the mask of a box set on the full-resolution pixels of a view of the size {@link #SIZE} */
	static BinaryMask rendered( final BoxSet boxes )
	{
		final ViewId view = new ViewId( 0, 0 );
		final ViewSetup setup = new ViewSetup( 0, "setup", new FinalDimensions( SIZE ), new FinalVoxelDimensions( "um", 1, 1, 1 ), new Tile( 0 ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );
		final ViewMasks masks = new ViewMasks();

		masks.set( Collections.singletonList( view ), new MaskDefinition( null, boxes ) );

		return ViewMaskRegion.onLevel( masks, view, setup, new double[] { 1, 1, 1 }, SIZE );
	}

	/**
	 * A box set means what the pixels say, everywhere: pixel by pixel ({@link BoxSet#isValid} and the rendered mask),
	 * in blocks (an answer for a whole block is never wrong), with a step, and beyond the image (border pixels).
	 */
	static void assertMeans( final String what, final BoxSet boxes, final Pixels expected )
	{
		final BinaryMask mask = rendered( boxes );
		final byte[] all = mask.read( new FinalInterval( SIZE ) );

		long valid = 0;

		for ( int z = 0; z < SIZE[ 2 ]; ++z )
			for ( int y = 0; y < SIZE[ 1 ]; ++y )
				for ( int x = 0; x < SIZE[ 0 ]; ++x )
				{
					final boolean e = expected.valid( x, y, z );
					final String where = what + " at (" + x + ", " + y + ", " + z + ")";

					assertEquals( e, boxes.isValid( x, y, z ), where );
					assertEquals( e ? 1 : 0, all[ ( int ) ( ( z * SIZE[ 1 ] + y ) * SIZE[ 0 ] + x ) ], where + ", rendered" );

					if ( ( x + 3 * y + 7 * z ) % 11 == 0 )
						assertEquals( e, mask.isValid( new long[] { x, y, z } ), where + ", single pixel" );

					valid += e ? 1 : 0;
				}

		// the test has valid and invalid pixels
		assertTrue( valid > 0 && valid < SIZE[ 0 ] * SIZE[ 1 ] * SIZE[ 2 ], what + ": " + valid + " valid pixels" );

		// whole blocks: ALL_VALID and ALL_INVALID are never wrong
		int decided = 0;

		for ( final int[] size : new int[][] { { 4, 4, 4 }, { 7, 5, 3 }, { 16, 16, 8 }, { 1, 1, 1 }, { 40, 30, 20 } } )
			for ( long z = 0; z + size[ 2 ] <= SIZE[ 2 ]; z += size[ 2 ] )
				for ( long y = 0; y + size[ 1 ] <= SIZE[ 1 ]; y += size[ 1 ] )
					for ( long x = 0; x + size[ 0 ] <= SIZE[ 0 ]; x += size[ 0 ] )
					{
						final FinalInterval block = new FinalInterval( new long[] { x, y, z }, new long[] { x + size[ 0 ] - 1, y + size[ 1 ] - 1, z + size[ 2 ] - 1 } );
						final Validity validity = mask.validity( block );

						boolean any = false, every = true;

						for ( long bz = z; bz < z + size[ 2 ]; ++bz )
							for ( long by = y; by < y + size[ 1 ]; ++by )
								for ( long bx = x; bx < x + size[ 0 ]; ++bx )
								{
									any |= expected.valid( bx, by, bz );
									every &= expected.valid( bx, by, bz );
								}

						if ( validity == Validity.ALL_VALID )
							assertTrue( every, what + ": block " + block + " is not entirely valid" );

						if ( validity == Validity.ALL_INVALID )
							assertFalse( any, what + ": block " + block + " is not entirely invalid" );

						if ( validity != Validity.MIXED )
							++decided;

						assertEquals( every ? Validity.ALL_VALID : any ? Validity.MIXED : Validity.ALL_INVALID, mask.exactValidity( block ), what + ": block " + block );
					}

		assertTrue( decided > 0, what + ": some blocks are answered without reading them" );

		// pixels that are a step apart
		final long[] min = new long[] { 1, 0, 2 };
		final long[] step = new long[] { 3, 2, 4 };
		final int[] size = new int[] { 13, 15, 5 };
		final byte[] stepped = new byte[ size[ 0 ] * size[ 1 ] * size[ 2 ] ];

		mask.read( min, size, step, stepped );

		for ( int iz = 0; iz < size[ 2 ]; ++iz )
			for ( int iy = 0; iy < size[ 1 ]; ++iy )
				for ( int ix = 0; ix < size[ 0 ]; ++ix )
					assertEquals( expected.valid( min[ 0 ] + ix * step[ 0 ], min[ 1 ] + iy * step[ 1 ], min[ 2 ] + iz * step[ 2 ] ) ? 1 : 0, stepped[ ( iz * size[ 1 ] + iy ) * size[ 0 ] + ix ], what + ", stepped" );

		// beyond the image: the border pixel
		final FinalInterval beyond = new FinalInterval( new long[] { -3, -2, -4 }, new long[] { SIZE[ 0 ] + 2, SIZE[ 1 ] + 1, SIZE[ 2 ] + 3 } );
		final byte[] extended = mask.read( beyond );

		int i = 0;

		for ( long z = beyond.min( 2 ); z <= beyond.max( 2 ); ++z )
			for ( long y = beyond.min( 1 ); y <= beyond.max( 1 ); ++y )
				for ( long x = beyond.min( 0 ); x <= beyond.max( 0 ); ++x )
					assertEquals(
							expected.valid( Math.min( Math.max( x, 0 ), SIZE[ 0 ] - 1 ), Math.min( Math.max( y, 0 ), SIZE[ 1 ] - 1 ), Math.min( Math.max( z, 0 ), SIZE[ 2 ] - 1 ) ) ? 1 : 0,
							extended[ i++ ], what + ", beyond the image at (" + x + ", " + y + ", " + z + ")" );
	}

	static boolean in( final long v, final double min, final double max )
	{
		return v >= min && v <= max;
	}

	@Test
	public void boxSetMeaning()
	{
		// no box: everything is valid, and it is no mask
		assertTrue( BoxSet.EMPTY.isValid( 3, 4, 5 ) );
		assertTrue( new MaskDefinition( null, BoxSet.EMPTY ).isEmpty() );
		assertNull( rendered( BoxSet.EMPTY ) );

		// additive only: valid inside
		assertMeans( "one additive box",
				new BoxSet( Arrays.asList( box( true, 5, 20, 3, 10, 2, 8 ) ) ),
				( x, y, z ) -> in( x, 5, 20 ) && in( y, 3, 10 ) && in( z, 2, 8 ) );

		// subtractive only: valid everywhere but inside
		assertMeans( "one subtractive box",
				new BoxSet( Arrays.asList( box( false, 5, 20, 3, 10, 2, 8 ) ) ),
				( x, y, z ) -> !( in( x, 5, 20 ) && in( y, 3, 10 ) && in( z, 2, 8 ) ) );

		// mixed: in one of the additive boxes and not in the subtractive one
		final List< MaskBox > mixed = Arrays.asList( box( true, 2, 18, 2, 14, 1, 12 ), box( true, 12, 35, 8, 25, 6, 18 ), box( false, 10, 22, 6, 12, 0, 19 ) );
		final Pixels mixedPixels = ( x, y, z ) ->
				( ( in( x, 2, 18 ) && in( y, 2, 14 ) && in( z, 1, 12 ) ) || ( in( x, 12, 35 ) && in( y, 8, 25 ) && in( z, 6, 18 ) ) )
				&& !( in( x, 10, 22 ) && in( y, 6, 12 ) && in( z, 0, 19 ) );

		assertMeans( "two additive boxes and a subtractive one", new BoxSet( mixed ), mixedPixels );

		// the order of the boxes has no meaning
		assertMeans( "the boxes in another order", new BoxSet( Arrays.asList( mixed.get( 2 ), mixed.get( 1 ), mixed.get( 0 ) ) ), mixedPixels );

		// open bounds: a range of planes without a border along x
		assertMeans( "open bounds",
				new BoxSet( Arrays.asList( MaskBox.range( 2, 4, 9, true ), MaskBox.range( 0, Double.NEGATIVE_INFINITY, 3, false ), box( false, 36, INF, -INF, INF, -INF, INF ) ) ),
				( x, y, z ) -> in( z, 4, 9 ) && x > 3 && x < 36 );

		// two additive boxes that touch: no gap between them, with whole and with fractional bounds
		assertMeans( "two additive boxes that touch",
				new BoxSet( Arrays.asList( box( true, 4, 10, 5, 25, 3, 16 ), box( true, 11, 30, 5, 25, 3, 16 ) ) ),
				( x, y, z ) -> in( x, 4, 30 ) && in( y, 5, 25 ) && in( z, 3, 16 ) );

		assertMeans( "two additive boxes that touch between two pixels",
				new BoxSet( Arrays.asList( box( true, 4, 10.5, 5, 25, 3, 16 ), box( true, 10.5, 30, 5, 25, 3, 16 ) ) ),
				( x, y, z ) -> in( x, 4, 30 ) && in( y, 5, 25 ) && in( z, 3, 16 ) );

		// a subtractive box next to an additive one
		assertMeans( "a subtractive box next to an additive one",
				new BoxSet( Arrays.asList( box( true, 4, 20, 5, 25, 3, 16 ), box( false, 21, 30, 5, 25, 3, 16 ), box( false, 4, 20, 26, 28, 3, 16 ) ) ),
				( x, y, z ) -> in( x, 4, 20 ) && in( y, 5, 25 ) && in( z, 3, 16 ) );

		// with an affine in front of the box: the pixel is asked in box space
		final AffineTransform3D affine = new AffineTransform3D();
		affine.rotate( 2, 0.4321 );
		affine.rotate( 0, -0.1234 );
		affine.scale( 1.37, 0.91, 2.113 );
		affine.translate( -7.123, 4.567, 1.891 );

		final double[] min = new double[] { 3.3, -2.7, 5.1 };
		final double[] max = new double[] { 31.9, 14.2, 36.6 };

		final Pixels rotated = ( x, y, z ) ->
		{
			final double[] p = new double[ 3 ];
			affine.apply( new double[] { x, y, z }, p );

			return p[ 0 ] >= min[ 0 ] && p[ 0 ] <= max[ 0 ] && p[ 1 ] >= min[ 1 ] && p[ 1 ] <= max[ 1 ] && p[ 2 ] >= min[ 2 ] && p[ 2 ] <= max[ 2 ];
		};

		assertMeans( "an additive box behind an affine", new BoxSet( Arrays.asList( new MaskBox( min, max, true, affine ) ) ), rotated );

		assertMeans( "a subtractive box behind an affine and an additive one",
				new BoxSet( Arrays.asList( new MaskBox( min, max, false, affine ), box( true, 2, 37, 1, 27, 2, 17 ) ) ),
				( x, y, z ) -> in( x, 2, 37 ) && in( y, 1, 27 ) && in( z, 2, 17 ) && !rotated.valid( x, y, z ) );

		// what is no box
		assertThrows( IllegalArgumentException.class, () -> box( true, 5, 4, 0, 1, 0, 1 ) );
		assertThrows( IllegalArgumentException.class, () -> box( true, Double.NaN, 4, 0, 1, 0, 1 ) );
		assertThrows( IllegalArgumentException.class, () -> new MaskBox( new double[] { 0, 0 }, new double[] { 1, 1 }, true, null ) );

		// boxes are values
		assertEquals( box( true, 1, 2, 3, 4, 5, 6 ), box( true, 1, 2, 3, 4, 5, 6 ) );
		assertNotEquals( box( true, 1, 2, 3, 4, 5, 6 ), box( false, 1, 2, 3, 4, 5, 6 ) );
		assertEquals( new MaskBox( min, max, true, affine ), new MaskBox( min, max, true, affine.copy() ) );
		assertNotEquals( new MaskBox( min, max, true, affine ), new MaskBox( min, max, true, null ) );
		assertFalse( new MaskBox( min, max, true, new AffineTransform3D() ).hasTransform(), "the identity is no affine" );
	}

	@Test
	public void definitionsAndAssignments() throws Exception
	{
		final SpimData2 data = data( "definitions" );
		final ViewMasks masks = data.getViewMasks();
		final List< ViewId > all = MaskTestTools.views( data );

		assertEquals( 8, all.size() );
		assertTrue( masks.isEmpty() );
		assertNull( masks.get( all.get( 0 ) ) );
		assertFalse( masks.anyMask( all ) );
		assertEquals( data.getBasePathURI(), masks.getLocation(), "the stored masks of a dataset lie next to its XML" );

		// one definition for all views
		final MaskBox planes = MaskBox.range( 2, 3, 15, true );
		MaskTools.addBox( data, all, planes );

		assertEquals( 1, masks.getDefinitions().size() );
		assertEquals( 8, masks.getAssignments().size() );
		assertTrue( masks.anyMask( all.subList( 3, 4 ) ) );
		assertEquals( new MaskDefinition( null, new BoxSet( Arrays.asList( planes ) ) ), masks.get( all.get( 5 ) ) );

		// another box for two of them: they get a definition of their own, the others keep theirs
		final MaskBox corner = box( false, 0, 5, 0, 5, 0, 19 );
		final List< ViewId > two = MaskTestTools.views( 0, 1, 1, 2 );

		MaskTools.addBox( data, two, corner );

		assertEquals( 2, masks.getDefinitions().size() );
		assertEquals( 1, masks.get( all.get( 0 ) ).boxes().size() );
		assertEquals( 2, masks.get( two.get( 0 ) ).boxes().size() );
		assertSame( masks.get( two.get( 0 ) ), masks.get( two.get( 1 ) ), "views with the same mask share one definition" );
		assertEquals( 6, masks.getViews( masks.getAssignments().get( all.get( 0 ) ) ).size() );

		// removing the box again: one definition
		assertEquals( 2, MaskTools.removeBox( data, all, corner ) );
		assertEquals( 1, masks.getDefinitions().size(), "equal definitions are one definition" );
		assertEquals( 8, masks.getAssignments().size() );

		// removing the masks of some views, then the boxes of the others: a definition without a view is dropped
		assertEquals( 2, MaskTools.removeMasks( data, two ) );
		assertEquals( 6, masks.getAssignments().size() );
		assertFalse( masks.hasMask( two.get( 0 ) ) );
		assertEquals( 0, MaskTools.removeMasks( data, two ), "they have no mask any more" );

		assertEquals( 6, MaskTools.removeBoxes( data, all ) );
		assertTrue( masks.isEmpty() );
		assertTrue( masks.getDefinitions().isEmpty() );

		// a mask for a view the dataset does not have is refused where the view is needed
		assertThrows( IllegalArgumentException.class, () -> MaskTools.addWorldBox( data, MaskTestTools.views( 7, 7 ), new FinalInterval( new long[ 3 ], new long[] { 5, 5, 5 } ), true ) );
		assertTrue( masks.isEmpty() );
	}

	@Test
	public void xmlRoundTrip() throws Exception
	{
		final SpimData2 data = data( "xml" );
		final XmlIoSpimData2 io = new XmlIoSpimData2();
		final Path xmlFile = dir.resolve( "xml" ).resolve( "dataset.xml" );
		final URI xml = xmlFile.toUri();

		// without masks: no section
		assertTrue( io.save( data, xml ) );

		final byte[] withoutMasks = Files.readAllBytes( xmlFile );

		assertFalse( new String( withoutMasks, StandardCharsets.UTF_8 ).contains( "Mask" ), "a dataset without masks has nothing about masks in its XML" );
		assertTrue( io.load( xml ).getViewMasks().isEmpty() );

		// boxes with open bounds and an affine for all views of timepoint 0 and two of timepoint 1; another definition for one view
		final AffineTransform3D affine = new AffineTransform3D();
		affine.rotate( 1, 0.25 );
		affine.translate( 1.5, -2.25, 1e-7 );

		final MaskBox planes = MaskBox.range( 2, 3, 15, true );
		final MaskBox behind = new MaskBox( new double[] { -1.5, 0.1, 2 }, new double[] { 1e9, 20.75, Double.POSITIVE_INFINITY }, false, affine );
		final List< ViewId > many = MaskTestTools.views( 0, 0, 0, 1, 0, 2, 0, 3, 1, 0, 1, 1 );
		final List< ViewId > one = MaskTestTools.views( 1, 2 );

		MaskTools.addBox( data, many, planes );
		MaskTools.addBox( data, many, behind );
		MaskTools.addBox( data, one, box( true, 1, 30, 2, 20, 3, 10 ) );

		final ViewMasks masks = data.getViewMasks();

		assertEquals( 2, masks.getDefinitions().size() );
		assertTrue( io.save( data, xml ) );

		final String text = new String( Files.readAllBytes( xmlFile ), StandardCharsets.UTF_8 );

		assertTrue( text.contains( "<" + XmlIoViewMasks.VIEWMASKS_TAG + ">" ), text );
		assertEquals( 2, text.split( "<" + XmlIoViewMasks.MASK_TAG + " ", -1 ).length - 1, "every definition is written once" );
		assertTrue( text.contains( "<Views mask=\"0\" timepoint=\"0\" setups=\"0-3\" />" ), text );
		assertTrue( text.contains( "<Views mask=\"0\" timepoint=\"1\" setups=\"0-1\" />" ), text );
		assertTrue( text.contains( "<Views mask=\"1\" timepoint=\"1\" setups=\"2\" />" ), text );
		assertTrue( text.contains( "min=\"-Infinity -Infinity 3.0\" max=\"Infinity Infinity 15.0\"" ), text );
		assertTrue( text.contains( "type=\"subtractive\"" ) && text.contains( "affine=\"" ), text );

		// loaded again: the same definitions for the same views
		final SpimData2 loaded = io.load( xml );
		final ViewMasks loadedMasks = loaded.getViewMasks();

		assertEquals( masks.getDefinitions(), loadedMasks.getDefinitions() );
		assertEquals( masks.getAssignments(), loadedMasks.getAssignments() );
		assertEquals( behind, loadedMasks.get( many.get( 4 ) ).boxes().boxes().get( 1 ), "bounds and affine come back exactly" );
		assertFalse( loadedMasks.hasMask( new ViewId( 1, 3 ) ) );
		assertEquals( loaded.getBasePathURI(), loadedMasks.getLocation() );

		// saved again: the same file
		final byte[] first = Files.readAllBytes( xmlFile );
		assertTrue( io.save( loaded, xml ) );
		assertArrayEquals( first, Files.readAllBytes( xmlFile ), "loading and saving does not change the XML" );

		// without the masks: byte for byte the XML of the dataset that never had any
		MaskTools.removeMasks( loaded, MaskTestTools.views( loaded ) );
		assertTrue( io.save( loaded, xml ) );
		assertArrayEquals( withoutMasks, Files.readAllBytes( xmlFile ), "a dataset without masks is saved byte for byte as before" );

		// a section that cannot be read is an error, not "no masks"
		final String broken = text.replace( "type=\"subtractive\"", "type=\"something\"" );
		assertNotEquals( text, broken );
		Files.write( xmlFile, broken.getBytes( StandardCharsets.UTF_8 ) );
		assertThrows( SpimDataException.class, () -> io.load( xml ) );
	}

	@Test
	public void worldBoxFreezesTheRegistration() throws Exception
	{
		final SpimData2 data = data( "world" );

		// tile 0 lies at x = 0, tile 1 at x = 30; setup 0 is tile 0, setup 2 is tile 1
		final ViewId tile0 = new ViewId( 0, 0 ), tile1 = new ViewId( 0, 2 );
		final FinalRealInterval world = new FinalRealInterval( new double[] { 35, 5, 3 }, new double[] { 50, 12, 9 } );

		MaskTools.addWorldBox( data, Arrays.asList( tile0, tile1 ), world, true );

		final ViewMasks masks = data.getViewMasks();

		assertEquals( 2, masks.getDefinitions().size(), "every view gets the box behind its own registration" );

		final MaskBox box0 = masks.get( tile0 ).boxes().boxes().get( 0 );
		final MaskBox box1 = masks.get( tile1 ).boxes().boxes().get( 0 );

		assertArrayEquals( world.minAsDoubleArray(), box1.min() );
		assertArrayEquals( world.maxAsDoubleArray(), box1.max() );
		assertFalse( box0.hasTransform(), "tile 0 is registered with the identity" );
		assertArrayEquals( MaskTools.rawToWorld( data, tile1 ).getRowPackedCopy(), box1.transform().getRowPackedCopy() );

		// in the pixels of tile 0 the box is x 35 - 39, in those of tile 1 it is x 5 - 20
		assertTrue( box0.contains( 35, 5, 3 ) && box0.contains( 39, 12, 9 ) && !box0.contains( 34, 8, 5 ) );
		assertTrue( box1.contains( 5, 5, 3 ) && box1.contains( 20, 12, 9 ) && !box1.contains( 4, 8, 5 ) && !box1.contains( 21, 8, 5 ) && !box1.contains( 10, 13, 5 ) );

		// the view is registered again: the box stays on the same pixels
		final ViewRegistration registration = data.getViewRegistrations().getViewRegistration( tile1 );
		final AffineTransform3D moved = new AffineTransform3D();
		moved.setTranslation( 100, -40, 7 );
		registration.preconcatenateTransform( new ViewTransformAffine( "moved", moved ) );
		registration.updateModel();

		assertEquals( box1, masks.get( tile1 ).boxes().boxes().get( 0 ) );
		assertTrue( masks.get( tile1 ).boxes().isValid( 12, 8, 5 ) && !masks.get( tile1 ).boxes().isValid( 30, 8, 5 ) );

		// a box that is added now uses the registration of now
		MaskTools.addWorldBox( data, Arrays.asList( tile1 ), world, false );

		final MaskBox later = masks.get( tile1 ).boxes().boxes().get( 1 );

		assertNotEquals( box1.transform().getRowPackedCopy()[ 3 ], later.transform().getRowPackedCopy()[ 3 ] );
		assertFalse( later.contains( 12, 8, 5 ), "the view moved out of the box" );
	}

	@Test
	public void copiesCarryMasks() throws Exception
	{
		final SpimData2 data = data( "copies" );
		final List< ViewId > all = MaskTestTools.views( data );

		MaskTools.addBox( data, all, MaskBox.range( 2, 3, 15, true ) );
		MaskTools.addBox( data, MaskTestTools.views( 0, 1, 1, 3 ), box( false, 0, 5, 0, 5, 0, 19 ) );

		final ViewMasks masks = data.getViewMasks();

		// a dataset reduced to some views keeps their masks, and only theirs
		final List< ViewId > kept = MaskTestTools.views( 0, 0, 0, 1, 1, 0 );
		final SpimData2 reduced = SpimData2Tools.reduceSpimData2( data, new ArrayList<>( kept ) );

		assertEquals( 3, reduced.getViewMasks().getAssignments().size() );

		for ( final ViewId view : kept )
			assertEquals( masks.get( view ), reduced.getViewMasks().get( view ) );

		assertFalse( reduced.getViewMasks().hasMask( new ViewId( 1, 3 ) ) );
		assertEquals( 8, masks.getAssignments().size(), "the dataset it was made from is not changed" );
		assertEquals( masks.getLocation(), reduced.getViewMasks().getLocation(), "it remembers where the stored masks are" );

		// reduced for another location
		final SpimData2 moved = SpimData2Tools.reduceSpimData2( data, new ArrayList<>( all ), dir.resolve( "elsewhere" ).toUri() );

		assertEquals( masks.getDefinitions(), moved.getViewMasks().getDefinitions() );
		assertEquals( masks.getAssignments(), moved.getViewMasks().getAssignments() );

		// switching two attributes: the views keep their ids and their masks
		final SpimData2 switched = Switch_Attributes.switchAttributes( data, 1, 3 );

		assertNotNull( switched );
		assertEquals( masks.getDefinitions(), switched.getViewMasks().getDefinitions() );
		assertEquals( masks.getAssignments(), switched.getViewMasks().getAssignments() );

		// switching an attribute with the timepoints gives all views new ids: refused instead of dropping the masks
		assertNull( Switch_Attributes.switchAttributes( data, 1, 4 ) );

		// views that become sheared keep their masks: the raw stack stays what it is
		final Map< Integer, double[] > shears = new HashMap<>();
		shears.put( 0, new double[] { 2.25, 0 } );
		shears.put( 1, new double[] { 2.25, 0 } );

		final SpimData2 sheared = ShearResave.shearedDataset( data, shears, null );

		assertEquals( masks.getDefinitions(), sheared.getViewMasks().getDefinitions() );
		assertEquals( masks.getAssignments(), sheared.getViewMasks().getAssignments() );

		// the XML keeps them
		final URI xml = dir.resolve( "copies" ).resolve( "copy.xml" ).toUri();

		assertTrue( new XmlIoSpimData2().save( reduced, xml ) );
		assertEquals( reduced.getViewMasks().getAssignments(), new XmlIoSpimData2().load( xml ).getViewMasks().getAssignments() );
	}

	@Test
	public void splittingRefuses() throws Exception
	{
		final SpimData2 data = data( "splitting" );

		assertNull( SplittingTools.refusal( data ) );

		MaskTools.addBox( data, MaskTestTools.views( 0, 2 ), MaskBox.range( 2, 3, 15, true ) );

		final String refused = SplittingTools.refusal( data );

		assertNotNull( refused );
		assertTrue( refused.contains( "masks" ), refused );

		final Object loader = data.getSequenceDescription().getImgLoader();
		final SplitDistributeEvenly splitting = new SplitDistributeEvenly( data, new long[] { 8, 8, 4 }, new long[] { 24, 24, 12 }, new long[] { 4, 4, 2 }, false );

		final IllegalArgumentException e = assertThrows( IllegalArgumentException.class, () ->
				SplittingTools.splitImages( data, splitting, false, Split_Views.InterestPointAdding.NONE, 0.0, 20, 500, 0.5, 20.0 ) );

		assertEquals( refused, e.getMessage() );
		assertSame( loader, data.getSequenceDescription().getImgLoader(), "the dataset is not touched" );
		assertEquals( 1, data.getViewMasks().getAssignments().size() );
	}

	@Test
	public void importDialogLogic() throws Exception
	{
		final SpimData2 data = data( "patterns" );

		// setup 3 is tile 1, channel 1
		assertEquals( "/data/masks.zarr", MaskTools.resolve( "/data/masks.zarr", data, new ViewId( 1, 3 ) ) );
		assertEquals( "/data/ch1.zarr", MaskTools.resolve( "/data/ch{c}.zarr", data, new ViewId( 1, 3 ) ) );
		assertEquals( "/data/tp001_s03_x1_a0_i0/ch01", MaskTools.resolve( "/data/tp{ttt}_s{ss}_x{x}_a{a}_i{i}/ch{cc}", data, new ViewId( 1, 3 ) ) );

		// the container ends with the first element that ends with .zarr, what follows is the group in it
		assertArrayEquals( new String[] { "/data/masks.zarr", "tissue" }, MaskStore.splitPath( "/data/masks.zarr/tissue" ) );
		assertArrayEquals( new String[] { "/data/tissue.ome.zarr", "" }, MaskStore.splitPath( " /data/tissue.ome.zarr " ) );
		assertArrayEquals( new String[] { "/data/all.zarr", "tp1/setup0" }, MaskStore.splitPath( "/data/all.zarr/tp1/setup0/" ) );
		assertArrayEquals( new String[] { "C:\\data\\all.ZARR", "tp1/setup0" }, MaskStore.splitPath( "C:\\data\\all.ZARR\\tp1\\setup0" ) );
		assertArrayEquals( new String[] { "s3://bucket/my.zarrs/x", "" }, MaskStore.splitPath( "s3://bucket/my.zarrs/x" ) );
		assertArrayEquals( new String[] { "/data/plain", "" }, MaskStore.splitPath( "/data/plain" ) );

		assertNull( Import_Masks.checkPath( "/data/masks.zarr/tissue", 0 ) );
		assertNotNull( Import_Masks.checkPath( "/data/ch{c}.zarr", 0 ), "a pattern is not one mask for all views" );
		assertNull( Import_Masks.checkPath( "/data/ch{c}.zarr", 1 ) );
		assertNotNull( Import_Masks.checkPath( "/data/masks.zarr", 1 ) );
		assertNotNull( Import_Masks.checkPath( "/data/ch{c}_tp{t}.zarr", 1 ), "per channel means the channel only" );
		assertNull( Import_Masks.checkPath( "/data/tp{t}_s{s}.zarr", 2 ) );
		assertNotNull( Import_Masks.checkPath( "/data/masks.zarr", 2 ) );
		assertNotNull( Import_Masks.checkPath( "  ", 0 ) );

		assertNull( Import_Masks.plane( 0 ) );
		assertEquals( Plane.XYZ, Import_Masks.plane( 1 ) );
		assertEquals( Plane.XY, Import_Masks.plane( 2 ) );
		assertEquals( Plane.XZ, Import_Masks.plane( 3 ) );
		assertEquals( Plane.YZ, Import_Masks.plane( 4 ) );

		// what cannot be imported is logged, nothing changes
		assertFalse( Import_Masks.importMasks( data, MaskTestTools.views( data ), dir.resolve( "nothing.zarr" ).toString(), 0, null, null ) );
		assertTrue( data.getViewMasks().isEmpty() );

		// a stored mask is a value, its downsampling along the axis a 2D mask is constant along has no meaning
		assertEquals( new StoredMask( "a", Plane.XZ, new long[] { 2, 9, 4 } ), new StoredMask( "a", Plane.XZ, new long[] { 2, 1, 4 } ) );
		assertArrayEquals( new long[] { 1, 1, 1 }, new StoredMask( "a", Plane.XYZ, null ).downsampling() );
		assertThrows( IllegalArgumentException.class, () -> new StoredMask( "a", Plane.XYZ, new long[] { 2, 0, 1 } ) );
		assertThrows( IllegalArgumentException.class, () -> new StoredMask( " ", Plane.XYZ, null ) );
	}
}
