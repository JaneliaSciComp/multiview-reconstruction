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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Cursor;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.RealLocalizable;
import net.imglib2.RealPoint;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskBox;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskTools;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask.Plane;
import net.preibisch.mvrecon.process.interestpointdetection.InterestPointTools;
import net.preibisch.mvrecon.process.psf.PSFExtraction;
import net.preibisch.mvrecon.process.quality.FRCRealRandomAccessible;
import net.preibisch.mvrecon.process.quality.FRCTools;

/**
 * The quality estimate ({@link FRCTools#computeFRC(SpimData2, ViewId, int, int, boolean)}) and the PSF extraction
 * ({@link PSFExtraction}) of views that are not valid everywhere: a view with a mask (a box set, a stored mask) and a
 * sheared view, whose image is padded with zeros. Both use a view only where it is valid: the quality is measured at
 * the locations whose squares hold valid pixels only, a PSF is averaged from the points whose patches hold valid
 * pixels only. Which locations these are is computed here from the definition of the mask (of the canvas), pixel by
 * pixel; and a dataset whose invalid pixels are corrupted gives the same quality and the same PSF, bit for bit.
 * For a view that is not sheared and has no mask nothing changes.
 */
public class TestMaskedQualityAndPSF
{
	@TempDir
	Path tempDir;

	/** which pixels of an image are valid */
	interface Pixels
	{
		boolean valid( long x, long y, long z );
	}

	static final ViewId VIEW = TestShearDetection.VIEW;

	/** the size of the stored image of the view whose PSF is extracted */
	static final long[] RAW = new long[] { 96, 80, 24 };

	/** the value of the pixels of a corrupted dataset that the mask calls invalid */
	static final int CORRUPTED = 60000;

	/** the mask of that view, on the pixels of its stored image: everything but a box */
	static final Pixels MASK = ( x, y, z ) -> !( x >= 40 && x <= 50 && y >= 0 && y <= 30 && z >= 0 && z <= 9 );

	static final MaskBox BOX = new MaskBox( new double[] { 40, 0, 0 }, new double[] { 50, 30, 9 }, false, null );

	/** the shear of the sheared view along x, in pixels per plane (a whole number: its canvas has plane z shifted by 2 z) */
	static final int SHEAR = 2;

	/** a number in [0, 1) for a lattice cell */
	static double unit( final long ix, final long iy, final long iz )
	{
		long h = ix * 73856093L ^ iy * 19349663L ^ iz * 83492791L;
		h ^= ( h >>> 15 );
		h *= 0x2545F4914F6CDD1DL;
		h ^= ( h >>> 29 );

		return ( h >>> 11 ) * 0x1.0p-53;
	}

	/** an image with structure at two scales, and beads: corrupted where the definition says invalid (null = nowhere) */
	static Img< UnsignedShortType > stack( final long[] size, final Pixels definition, final List< double[] > beads )
	{
		final Img< UnsignedShortType > img = ArrayImgs.unsignedShorts( size );
		final Cursor< UnsignedShortType > c = img.localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();

			final long x = c.getLongPosition( 0 ), y = c.getLongPosition( 1 ), z = c.getLongPosition( 2 );

			if ( definition != null && !definition.valid( x, y, z ) )
			{
				c.get().set( CORRUPTED );
				continue;
			}

			double v = 1000 + 600 * unit( x / 4, y / 4, z / 5 ) + 200 * unit( x, y, z );

			if ( beads != null )
				for ( final double[] b : beads )
					v += 3000 * Math.exp( -( ( x - b[ 0 ] ) * ( x - b[ 0 ] ) + ( y - b[ 1 ] ) * ( y - b[ 1 ] ) + ( z - b[ 2 ] ) * ( z - b[ 2 ] ) ) / ( 2 * 1.5 * 1.5 ) );

			c.get().set( ( int ) Math.round( v ) );
		}

		return img;
	}

	private int numDatasets = 0;

	/** a dataset of one view with the levels (1, 1, 1) and (2, 2, 1); sheared along x by {@link #SHEAR} or not sheared */
	SpimData2 dataset( final Img< UnsignedShortType > stack, final boolean sheared ) throws Exception
	{
		return TestShearDetection.dataset( tempDir.resolve( "dataset" + ( numDatasets++ ) ), stack, new int[] { 1, 2 }, sheared ? SHEAR : Double.NaN, 0 );
	}

	/** the size of the canvas of the sheared view with a raw stack of some size */
	static long[] canvas( final long[] raw )
	{
		return new long[] { raw[ 0 ] + SHEAR * ( raw[ 2 ] - 1 ), raw[ 1 ], raw[ 2 ] };
	}

	/** which pixels of the canvas of the sheared view hold a pixel of its raw stack (of some width): plane z is shifted by {@code SHEAR * z} */
	static Pixels footprint( final long[] raw )
	{
		return ( x, y, z ) -> x - SHEAR * z >= 0 && x - SHEAR * z < raw[ 0 ];
	}

	/** a position beyond an image of some size, as an image that is mirrored without repeating its border pixel has it */
	static long mirror( final long p, final long size )
	{
		if ( size == 1 )
			return 0;

		final long period = 2 * ( size - 1 );
		final long q = ( ( p % period ) + period ) % period;

		return q < size ? q : period - q;
	}

	// ------------------------------------------------------------------------------------------------------------
	// quality
	// ------------------------------------------------------------------------------------------------------------

	/** the size of the squares the quality is measured on (on squares of 32 pixels the measure is not defined for such images) */
	static final int FFT = 64;

	static final int Z_STEP = 3;

	/** the size of the stored image of the view whose quality is measured */
	static final long[] LARGE = new long[] { 160, 128, 24 };

	/** its mask: everything but a box */
	static final Pixels LARGE_MASK = ( x, y, z ) -> !( x >= 70 && x <= 90 && y >= 0 && y <= 40 && z >= 0 && z <= 9 );

	static final MaskBox LARGE_BOX = new MaskBox( new double[] { 70, 0, 0 }, new double[] { 90, 40, 9 }, false, null );

	/** the measured qualities by location */
	static Map< String, Float > qualities( final FRCRealRandomAccessible< FloatType > frc )
	{
		final Map< String, Float > qualities = new TreeMap<>();
		final Cursor< FloatType > c = frc.getQualityList().localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();
			qualities.put( c.getLongPosition( 0 ) + "," + c.getLongPosition( 1 ) + "," + c.getLongPosition( 2 ), c.get().get() );
		}

		return qualities;
	}

	/**
	 * Whether the relative quality can be measured at a location, from the definition: every pixel of the squares of
	 * {@link #FFT} pixels around it in the planes z - 1, z + 1, z - 5 and z + 5 is valid, where a pixel beyond the
	 * image is the pixel of the image that is read for it (the image is mirrored).
	 */
	static boolean measurable( final String location, final long[] size, final Pixels valid )
	{
		final String[] p = location.split( "," );
		final long x = Long.parseLong( p[ 0 ] ), y = Long.parseLong( p[ 1 ] ), z = Long.parseLong( p[ 2 ] );

		for ( final int dz : new int[] { -1, 1, -5, 5 } )
			for ( long py = y - FFT / 2; py <= y + FFT / 2 - 1; ++py )
				for ( long px = x - FFT / 2; px <= x + FFT / 2 - 1; ++px )
					if ( !valid.valid( mirror( px, size[ 0 ] ), mirror( py, size[ 1 ] ), mirror( z + dz, size[ 2 ] ) ) )
						return false;

		return true;
	}

	static Map< String, Float > measurable( final Map< String, Float > qualities, final long[] size, final Pixels valid )
	{
		final Map< String, Float > measurable = new TreeMap<>();

		qualities.forEach( ( location, quality ) -> {
			if ( measurable( location, size, valid ) )
				measurable.put( location, quality );
		} );

		return measurable;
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

	/**
	 * The quality of a view is measured only where the view is valid.
	 * <ul>
	 * <li>A view without a mask: the locations and the qualities of the method that does not know the dataset.</li>
	 * <li>A view with a mask (a box, the same as a stored mask): the locations whose squares hold valid pixels only,
	 * counted here from the definition (some squares reach beyond the image, where it is mirrored), with the
	 * qualities they have without the mask; the other locations are not measured.</li>
	 * <li>The dataset whose masked pixels are corrupted has the same qualities, bit for bit; without the mask its
	 * qualities at the locations that the mask takes away are different.</li>
	 * <li>A view of which nothing can be measured has the quality 0 everywhere.</li>
	 * </ul>
	 */
	@Test
	public void qualityIsMeasuredInsideTheMask() throws Exception
	{
		final SpimData2 clean = dataset( stack( LARGE, null, null ), false );
		final SpimData2 corrupted = dataset( stack( LARGE, LARGE_MASK, null ), false );
		final SpimData2 stored = dataset( stack( LARGE, LARGE_MASK, null ), false );
		final SpimData2 none = dataset( stack( LARGE, null, null ), false );

		// no mask: as without the dataset
		final Map< String, Float > all = qualities( FRCTools.computeFRC( VIEW, clean.getSequenceDescription().getImgLoader(), Z_STEP, FFT, true ) );

		assertEquals( 3 * 2 * 5, all.size() );
		assertEquals( all, qualities( FRCTools.computeFRC( clean, VIEW, Z_STEP, FFT, true ) ), "a view without a mask" );

		// the measure is defined on this image, and it differs from location to location
		assertTrue( all.values().stream().allMatch( q -> Float.isFinite( q ) && q != 0 ) && all.values().stream().distinct().count() == all.size(), all.toString() );

		final Map< String, Float > ofCorrupted = qualities( FRCTools.computeFRC( corrupted, VIEW, Z_STEP, FFT, true ) );

		assertEquals( all.keySet(), ofCorrupted.keySet() );

		// the mask
		MaskTools.addBox( clean, Collections.singletonList( VIEW ), LARGE_BOX );
		MaskTools.addBox( corrupted, Collections.singletonList( VIEW ), LARGE_BOX );
		MaskTools.addMask( stored, Collections.singletonList( VIEW ), image( LARGE, LARGE_MASK ), Plane.XYZ, null, "mask" );

		final Map< String, Float > expected = measurable( all, LARGE, LARGE_MASK );
		final Map< String, Float > masked = qualities( FRCTools.computeFRC( clean, VIEW, Z_STEP, FFT, true ) );

		assertEquals( expected, masked, "the locations inside the mask, with their qualities" );
		assertTrue( masked.size() >= 20 && masked.size() <= all.size() - 4, masked.size() + " of " + all.size() + " locations" );

		// the corrupted pixels are not measured
		assertEquals( masked, qualities( FRCTools.computeFRC( corrupted, VIEW, Z_STEP, FFT, true ) ), "the corrupted dataset, a box" );
		assertEquals( masked, qualities( FRCTools.computeFRC( stored, VIEW, Z_STEP, FFT, true ) ), "the corrupted dataset, a stored mask" );

		int different = 0;

		for ( final String location : all.keySet() )
		{
			if ( masked.containsKey( location ) )
				assertEquals( all.get( location ), ofCorrupted.get( location ), "a location without corrupted pixels: " + location );
			else if ( !all.get( location ).equals( ofCorrupted.get( location ) ) )
				++different;
		}

		assertEquals( all.size() - masked.size(), different, "the locations with corrupted pixels have another quality without the mask" );

		// nothing can be measured (every location reads one of these planes): no quality anywhere
		MaskTools.addBox( none, Collections.singletonList( VIEW ), MaskBox.range( 2, 10, 15, false ) );
		MaskTools.addBox( none, Collections.singletonList( VIEW ), MaskBox.range( 2, 0, 3, false ) );

		final FRCRealRandomAccessible< FloatType > nothing = FRCTools.computeFRC( none, VIEW, Z_STEP, FFT, true );

		assertEquals( 0, nothing.getQualityList().size() );
		assertArrayEquals( LARGE, nothing.getRandomAccessibleInterval().dimensionsAsLongArray() );

		for ( final FloatType t : Views.iterable( Views.hyperSlice( nothing.getRandomAccessibleInterval(), 2, 11 ) ) )
			assertEquals( 0f, t.get() );

		assertEquals( 0f, nothing.getRandomAccessibleInterval( 3, 2.0 ).getAt( 5, 5, 5 ).get() );
		assertEquals( 0f, nothing.getRealRandomAccessible().getAt( 5.5, 5.5, 5.5 ).get() );

		System.out.println( "quality: " + masked.size() + " of " + all.size() + " locations are measured for the view with the mask, those of the definition, with the qualities they have without the mask; "
				+ "the corrupted dataset gives the same, bit for bit; without the mask its " + different + " other locations have another quality" );
	}

	/**
	 * The quality of a sheared view is measured only where its image holds data: of the locations of the grid over
	 * its canvas those whose squares lie in the footprint of the raw stack (from the definition of the canvas), with
	 * the qualities that the method without the dataset measures there. That method measures the padding as well.
	 */
	@Test
	public void qualityIsMeasuredInsideTheFootprintOfAShearedView() throws Exception
	{
		final SpimData2 sheared = dataset( stack( LARGE, null, null ), true );
		final long[] canvas = canvas( LARGE );
		final Pixels footprint = footprint( LARGE );

		assertArrayEquals( canvas, sheared.getSequenceDescription().getImgLoader().getSetupImgLoader( 0 ).getImage( 0 ).dimensionsAsLongArray() );

		final Map< String, Float > all = qualities( FRCTools.computeFRC( VIEW, sheared.getSequenceDescription().getImgLoader(), Z_STEP, FFT, true ) );
		final Map< String, Float > valid = qualities( FRCTools.computeFRC( sheared, VIEW, Z_STEP, FFT, true ) );

		assertEquals( measurable( all, canvas, footprint ), valid );
		assertTrue( valid.size() >= 12 && valid.size() <= all.size() / 2, valid.size() + " of " + all.size() + " locations" );

		// with a mask on the raw stack as well: fewer
		MaskTools.addBox( sheared, Collections.singletonList( VIEW ), LARGE_BOX );

		final Map< String, Float > masked = qualities( FRCTools.computeFRC( sheared, VIEW, Z_STEP, FFT, true ) );

		assertEquals( measurable( all, canvas, ( x, y, z ) -> footprint.valid( x, y, z ) && LARGE_MASK.valid( x - SHEAR * z, y, z ) ), masked );
		assertTrue( masked.size() > 0 && masked.size() < valid.size(), masked.size() + " of " + valid.size() + " locations" );

		System.out.println( "quality of a sheared view: " + valid.size() + " of the " + all.size() + " locations over its canvas lie in its footprint and are measured, " + masked.size() + " with a mask on top" );
	}

	// ------------------------------------------------------------------------------------------------------------
	// PSF
	// ------------------------------------------------------------------------------------------------------------

	static final long[] PSF = new long[] { 9, 9, 7 };

	/** beads: inside the mask, close to it, far from it, at whole and at fractional positions, and close to the image border */
	static List< double[] > beads()
	{
		final List< double[] > beads = new ArrayList<>();

		beads.add( new double[] { 45, 15, 5 } );        // in the masked box
		beads.add( new double[] { 54.2, 20.5, 6.3 } );  // its patch reaches into the box (x from 50.2)
		beads.add( new double[] { 55, 20, 6 } );        // its patch ends one pixel before the box (x from 51)
		beads.add( new double[] { 45.5, 15.5, 13.2 } ); // above the box: its patch starts in plane 10
		beads.add( new double[] { 45, 15, 12.5 } );     // above the box: its patch starts in plane 9
		beads.add( new double[] { 20.25, 60.75, 12 } ); // far away
		beads.add( new double[] { 80, 40, 18.5 } );     // far away
		beads.add( new double[] { 2, 70, 21.5 } );      // its patch reaches beyond the image
		beads.add( new double[] { 70.5, 3.5, 2 } );     // its patch reaches beyond the image

		return beads;
	}

	static void addPoints( final SpimData2 data, final List< double[] > points )
	{
		final List< InterestPoint > list = new ArrayList<>();

		for ( int i = 0; i < points.size(); ++i )
			list.add( new InterestPoint( i, points.get( i ).clone() ) );

		final HashMap< ViewId, List< InterestPoint > > map = new HashMap<>();
		map.put( VIEW, list );

		InterestPointTools.addInterestPoints( data, "beads", map );
	}

	/**
	 * Whether a PSF may be cut out around a location, from the definition: every pixel that is interpolated for it
	 * (PSF pixel i lies at {@code location + i - size / 2}; between two pixels both are read) and that lies in the
	 * image is valid, and at least one lies in the image.
	 */
	static boolean patchIsValid( final RealLocalizable location, final long[] size, final Pixels valid )
	{
		final long[] min = new long[ 3 ], max = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			final double first = location.getDoublePosition( d ) - PSF[ d ] / 2;

			min[ d ] = Math.max( 0, ( long ) Math.floor( first ) );
			max[ d ] = Math.min( size[ d ] - 1, ( long ) Math.ceil( first + PSF[ d ] - 1 ) );

			if ( min[ d ] > max[ d ] )
				return false;
		}

		for ( long z = min[ 2 ]; z <= max[ 2 ]; ++z )
			for ( long y = min[ 1 ]; y <= max[ 1 ]; ++y )
				for ( long x = min[ 0 ]; x <= max[ 0 ]; ++x )
					if ( !valid.valid( x, y, z ) )
						return false;

		return true;
	}

	@SuppressWarnings( { "unchecked", "rawtypes" } )
	static float[] psf( final SpimData2 data, final Collection< RealLocalizable > locations )
	{
		final RandomAccessibleInterval image = data.getSequenceDescription().getImgLoader().getSetupImgLoader( 0 ).getImage( 0 );

		return values( new PSFExtraction< FloatType >( image, locations, new FloatType(), PSF ) );
	}

	static float[] values( final PSFExtraction< FloatType > psf )
	{
		final float[] values = new float[ ( int ) ( PSF[ 0 ] * PSF[ 1 ] * PSF[ 2 ] ) ];
		int i = 0;

		for ( final FloatType t : psf.getPSF() )
			values[ i++ ] = t.get();

		return values;
	}

	static float max( final float[] values )
	{
		float max = -Float.MAX_VALUE;

		for ( final float v : values )
			max = Math.max( max, v );

		return max;
	}

	/**
	 * The PSF of a view is averaged only from the points whose patches lie in the valid region of the view.
	 * <ul>
	 * <li>A view without a mask: all points, the very list, and the PSF as before.</li>
	 * <li>A view with a mask: the points whose patches hold valid pixels only (from the definition: a patch that
	 * ends one pixel before the mask is used, one that reaches into it is not; a patch that reaches beyond the image
	 * is judged by its part in the image), and the PSF of exactly these points.</li>
	 * <li>The dataset whose masked pixels are corrupted has the same PSF, bit for bit; without the mask its PSF
	 * holds the corrupted pixels.</li>
	 * <li>A sheared view: the points whose patches lie in the footprint of the raw stack; a patch that reads the
	 * padding of the canvas is not used.</li>
	 * </ul>
	 */
	@Test
	public void psfIsExtractedInsideTheValidRegion() throws Exception
	{
		final List< double[] > beads = beads();

		final SpimData2 clean = dataset( stack( RAW, null, beads ), false );
		final SpimData2 corrupted = dataset( stack( RAW, MASK, beads ), false );

		addPoints( clean, beads );
		addPoints( corrupted, beads );

		// no mask: all points
		final ArrayList< RealLocalizable > all = PSFExtraction.getPoints( clean, VIEW, "beads", false );

		assertEquals( beads.size(), all.size() );
		assertSame( all, PSFExtraction.validLocations( clean, VIEW, all, PSF ), "a view without a mask keeps its list" );

		final float[] ofAll = values( new PSFExtraction< FloatType >( clean, VIEW, "beads", false, new FloatType(), PSF ) );

		assertArrayEquals( psf( clean, all ), ofAll, "a view without a mask" );

		final float[] ofCorrupted = values( new PSFExtraction< FloatType >( corrupted, VIEW, "beads", false, new FloatType(), PSF ) );

		assertTrue( max( ofCorrupted ) > CORRUPTED, "without the mask the PSF holds corrupted pixels: " + max( ofCorrupted ) );

		// the mask
		MaskTools.addBox( clean, Collections.singletonList( VIEW ), BOX );
		MaskTools.addBox( corrupted, Collections.singletonList( VIEW ), BOX );

		final List< RealLocalizable > expected = new ArrayList<>();

		for ( final RealLocalizable location : all )
			if ( patchIsValid( location, RAW, MASK ) )
				expected.add( location );

		// the bead in the box, the one whose patch reaches into it and the one whose patch starts in its last plane
		assertEquals( beads.size() - 3, expected.size() );
		assertEquals( expected, new ArrayList<>( PSFExtraction.validLocations( clean, VIEW, all, PSF ) ) );

		final float[] masked = values( new PSFExtraction< FloatType >( clean, VIEW, "beads", false, new FloatType(), PSF ) );

		assertArrayEquals( psf( clean, expected ), masked, "the PSF of the points inside the mask" );
		assertFalse( java.util.Arrays.equals( ofAll, masked ) );

		// the corrupted pixels are not in the PSF
		assertArrayEquals( masked, values( new PSFExtraction< FloatType >( corrupted, VIEW, "beads", false, new FloatType(), PSF ) ), "the corrupted dataset" );
		assertTrue( max( masked ) < 6 * 5000, "the sum of " + expected.size() + " beads: " + max( masked ) );

		// no point is left: no PSF
		MaskTools.addBox( clean, Collections.singletonList( VIEW ), MaskBox.range( 0, 1000, 2000, true ) );

		final PSFExtraction< FloatType > nothing = new PSFExtraction< FloatType >( clean, VIEW, "beads", false, new FloatType(), PSF );

		assertFalse( nothing.hadDetections() );
		assertEquals( 0f, max( values( nothing ) ) );

		// a sheared view: points on its canvas
		final SpimData2 sheared = dataset( stack( RAW, null, null ), true );
		final long[] canvas = canvas( RAW );
		final List< double[] > points = new ArrayList<>();

		for ( final double z : new double[] { 4, 11.5, 19 } )
			for ( double x = 3; x < canvas[ 0 ]; x += 9.5 )
				points.add( new double[] { x, 40.25, z } );

		addPoints( sheared, points );

		final ArrayList< RealLocalizable > onCanvas = PSFExtraction.getPoints( sheared, VIEW, "beads", false );
		final List< RealLocalizable > inFootprint = new ArrayList<>();

		for ( final RealLocalizable location : onCanvas )
			if ( patchIsValid( location, canvas, footprint( RAW ) ) )
				inFootprint.add( location );

		assertEquals( inFootprint, new ArrayList<>( PSFExtraction.validLocations( sheared, VIEW, onCanvas, PSF ) ) );
		assertTrue( inFootprint.size() >= 15 && inFootprint.size() <= onCanvas.size() - 10, inFootprint.size() + " of " + onCanvas.size() + " points" );
		assertArrayEquals( psf( sheared, inFootprint ), values( new PSFExtraction< FloatType >( sheared, VIEW, "beads", false, new FloatType(), PSF ) ) );

		// a location is not asked beyond its image
		assertEquals( 0, PSFExtraction.validLocations( sheared, VIEW, Collections.singletonList( new RealPoint( -20.0, 40.0, 5.0 ) ), PSF ).size() );

		System.out.println( "PSF: " + expected.size() + " of " + all.size() + " points have a patch inside the mask and make the PSF, the same for the corrupted dataset, bit for bit (largest value "
				+ max( masked ) + ", without the mask " + max( ofCorrupted ) + "); sheared view: " + inFootprint.size() + " of " + onCanvas.size() + " points have a patch inside the footprint" );
	}

	/** the two methods that are given no dataset know no masks: they are what they were */
	@Test
	public void withoutTheDatasetNothingChanges() throws Exception
	{
		final SpimData2 data = dataset( stack( LARGE, null, null ), false );
		final Map< String, Float > before = qualities( FRCTools.computeFRC( VIEW, data.getSequenceDescription().getImgLoader(), Z_STEP, FFT, true ) );

		MaskTools.addBox( data, Collections.singletonList( VIEW ), LARGE_BOX );

		assertEquals( before, qualities( FRCTools.computeFRC( VIEW, data.getSequenceDescription().getImgLoader(), Z_STEP, FFT, true ) ) );
		assertNotEquals( before, qualities( FRCTools.computeFRC( data, VIEW, Z_STEP, FFT, true ) ) );

		// the grid is the one of distributeGridFRC
		assertEquals( before.size(), FRCTools.distributeGridLocations( data.getSequenceDescription().getImgLoader().getSetupImgLoader( 0 ).getImage( 0 ), 0.1, Z_STEP, FFT, FRCRealRandomAccessible.relativeFRCDist ).size() );
	}
}
