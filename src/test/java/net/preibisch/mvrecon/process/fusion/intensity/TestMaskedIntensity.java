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
package net.preibisch.mvrecon.process.fusion.intensity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.sequence.MultiResolutionSetupImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskBox;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskStore;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskTools;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask.Plane;
import net.preibisch.mvrecon.fiji.spimdata.masks.ViewMasks;
import net.preibisch.mvrecon.process.fusion.blk.BlkAffineFusion;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrectionPipeline.Method;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrectionPipeline.Parameters;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrectionPipeline.Threshold;
import net.preibisch.mvrecon.process.fusion.intensity.TestShearedIntensity.Kind;
import net.preibisch.mvrecon.process.fusion.intensity.TestShearedIntensity.Recorder;
import net.preibisch.mvrecon.process.fusion.intensity.TestShearedIntensity.TileSpec;
import net.preibisch.mvrecon.tests.MaskTestTools;

/**
 * The intensity correction of views with masks (a stored mask, a box set; {@code SpimData2.getViewMasks()}): only
 * pixels inside the masks are matched ({@link IntensityMatcher}), thresholds, backgrounds and medians are those of
 * the pixels inside the masks ({@link AutoThreshold#valuesForHistogram}), and with the option "masked bleaching" an
 * earlier view has bleached only where it is valid ({@link Bleaching}), the same in matcher, preview and fusion.
 * Views that are not sheared and sheared views, on the tiles of {@link TestShearedIntensity}.
 * <p>
 * <b>Corrupted pixels.</b> The masks are defined on the pixels of the stored images (the raw stacks). Every dataset
 * exists twice: as it is, and with every pixel that its masks call invalid replaced by a very different value
 * ({@value #CORRUPTED}); the pyramids are made from those pixels, so a pixel of a coarser level that averages one
 * corrupted pixel is far off as well. With the masks the two datasets must be matched identically, bit for bit;
 * without them the corrupted pixels are matched and the coefficients are wrong.
 */
public class TestMaskedIntensity
{
	@TempDir
	Path tempDir;

	/** which pixels of the stored image of a tile (its raw stack, 72 x 48 x 20) are valid */
	interface Pixels
	{
		boolean valid( long x, long y, long z );
	}

	static final Pixels ALL = ( x, y, z ) -> true;

	/** the value of the pixels of a corrupted dataset that the mask calls invalid */
	static final int CORRUPTED = 60000;

	/**
	 * An intensity at or above this comes from corrupted pixels: the tiles stay below 6000 (also when they are unbleached
	 * twice), and a pixel of a level that averages one corrupted pixel and three others is above 15000.
	 */
	static final double FAR_OFF = 10000;

	static final long[] RAW = TestShearedIntensity.RAW;

	// ------------------------------------------------------------------------------------------------------------
	// the masks of the three tiles, as definitions on the pixels of their raw stacks
	// ------------------------------------------------------------------------------------------------------------

	/** tile 0, boxes: everything but a box through all planes, which lies in the overlaps with both other tiles */
	static final Pixels BOXES_0 = ( x, y, z ) -> !( x >= 40 && x <= 60 && y >= 10 && y <= 40 );

	/** tile 1, boxes: nothing of the columns 0 - 19 (most of its overlap with tile 0), and not a small box */
	static final Pixels BOXES_1 = ( x, y, z ) -> x >= 20 && !( x >= 30 && x <= 40 && y >= 25 && y <= 35 && z >= 5 && z <= 12 );

	/** tile 2, boxes: the planes from 4 on */
	static final Pixels BOXES_2 = ( x, y, z ) -> z >= 4;

	/** tile 0, stored as a 2D mask in xy (the same for all planes): everything but a disc */
	static final Pixels STORED_0 = ( x, y, z ) -> ( x - 52 ) * ( x - 52 ) + ( y - 28 ) * ( y - 28 ) >= 14 * 14;

	/** tile 1, stored at full resolution: beyond a slanted edge (most of its overlap with tile 0 is invalid), without a ball and a single pixel */
	static final Pixels STORED_1 = ( x, y, z ) ->
	{
		final double dx = ( x - 36 ) / 7.0, dy = ( y - 31 ) / 6.0, dz = ( z - 9 ) / 4.0;

		return 4 * x + y >= 84 && dx * dx + dy * dy + dz * dz >= 1 && !( x == 60 && y == 5 && z == 15 );
	};

	/** tile 2, stored at the downsampling (2, 2, 1): a voxel stands for 2 x 2 pixels */
	static final Pixels VOXELS_2 = ( x, y, z ) -> z >= 4 && !( x >= 8 && x <= 14 && y >= 2 && y <= 7 ) && !( x == 20 && y == 5 && z == 10 );

	static final Pixels STORED_2 = ( x, y, z ) -> VOXELS_2.valid( x / 2, y / 2, z );

	/** @return the definition of the mask of a tile, as boxes or as a stored mask */
	static Pixels definition( final boolean stored, final int tile )
	{
		switch ( tile )
		{
		case 0: return stored ? STORED_0 : BOXES_0;
		case 1: return stored ? STORED_1 : BOXES_1;
		default: return stored ? STORED_2 : BOXES_2;
		}
	}

	/** @return the definitions of the masks of the three tiles: {@link #ALL} for a tile that is not named */
	static Pixels[] definitions( final boolean stored, final int... tiles )
	{
		final Pixels[] definitions = new Pixels[] { ALL, ALL, ALL };

		for ( final int tile : tiles )
			definitions[ tile ] = definition( stored, tile );

		return definitions;
	}

	static Img< UnsignedByteType > image( final long[] size, final Pixels pixels )
	{
		final Img< UnsignedByteType > img = ArrayImgs.unsignedBytes( size );
		final Cursor< UnsignedByteType > c = img.localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();
			c.get().set( pixels.valid( c.getLongPosition( 0 ), c.getLongPosition( 1 ), size.length > 2 ? c.getLongPosition( 2 ) : 0 ) ? 255 : 0 );
		}

		return img;
	}

	/** gives tiles of a dataset their masks: as boxes, or as stored masks (written to the masks.zarr of the dataset) */
	static void addMasks( final SpimData2 data, final boolean stored, final int... tiles )
	{
		final List< ViewId > views = TestShearedIntensity.views( data );

		for ( final int tile : tiles )
		{
			final List< ViewId > view = views.subList( tile, tile + 1 );

			if ( stored )
			{
				final MaskStore store = data.getViewMasks().store();
				final StoredMask mask;
				final Img< UnsignedByteType > image;

				switch ( tile )
				{
				case 0:
					mask = new StoredMask( "tile0", Plane.XY, null );
					image = image( new long[] { RAW[ 0 ], RAW[ 1 ] }, STORED_0 );
					break;
				case 1:
					mask = new StoredMask( "tile1", Plane.XYZ, null );
					image = image( RAW, STORED_1 );
					break;
				default:
					mask = new StoredMask( "tile2", Plane.XYZ, new long[] { 2, 2, 1 } );
					image = image( new long[] { RAW[ 0 ] / 2, RAW[ 1 ] / 2, RAW[ 2 ] }, VOXELS_2 );
				}

				store.write( mask, image, MaskTools.levelFactors( data, view, mask ) );
				MaskTools.assign( data, view, mask );
			}
			else
			{
				switch ( tile )
				{
				case 0:
					MaskTools.addBox( data, view, new MaskBox( new double[] { 40, 10, Double.NEGATIVE_INFINITY }, new double[] { 60, 40, Double.POSITIVE_INFINITY }, false, null ) );
					break;
				case 1:
					MaskTools.addBox( data, view, MaskBox.range( 0, Double.NEGATIVE_INFINITY, 19, false ) );
					MaskTools.addBox( data, view, new MaskBox( new double[] { 30, 25, 5 }, new double[] { 40, 35, 12 }, false, null ) );
					break;
				default:
					MaskTools.addBox( data, view, MaskBox.range( 2, 4, Double.POSITIVE_INFINITY, true ) );
				}
			}
		}
	}

	/** a tile whose invalid pixels hold {@link #CORRUPTED} */
	static TileSpec corrupted( final TileSpec tile, final Pixels definition )
	{
		return new TileSpec( tile.offset, tile.size, tile.gainLeft, tile.gainRight, tile.add )
		{
			@Override
			int value( final long x, final long y, final long z, final double sx, final double sy )
			{
				return definition.valid( x, y, z ) ? super.value( x, y, z, sx, sy ) : CORRUPTED;
			}
		};
	}

	static List< TileSpec > corrupted( final List< TileSpec > tiles, final Pixels[] definitions )
	{
		final List< TileSpec > corrupted = new ArrayList<>();

		for ( int i = 0; i < tiles.size(); ++i )
			corrupted.add( corrupted( tiles.get( i ), definitions[ i ] ) );

		return corrupted;
	}

	// ------------------------------------------------------------------------------------------------------------
	// how the tiles lie
	// ------------------------------------------------------------------------------------------------------------

	/** the kind of dataset of the three tiles, its shear, the z voxel size, and the scale the tiles are matched at */
	static class Geometry
	{
		final Kind kind;
		final double[] shear;
		final double calZ;
		final double renderScale;

		Geometry( final Kind kind, final double sx, final double sy, final double calZ, final double renderScale )
		{
			this.kind = kind;
			this.shear = new double[] { sx, sy };
			this.calZ = calZ;
			this.renderScale = renderScale;
		}

		@Override
		public String toString()
		{
			return ( kind == Kind.PLAIN ? "tiles along the axes" : "sheared tiles " + Arrays.toString( shear ) ) + ", z voxel size " + calZ + ", render scale " + renderScale;
		}
	}

	/** tiles that are not sheared; every voxel of the render grid is a pixel of each tile */
	static final Geometry PLAIN = new Geometry( Kind.PLAIN, 0, 0, 1.0, 1.0 );

	/** the same, matched on the level (2, 2, 1) of the pyramids */
	static final Geometry PLAIN_COARSE = new Geometry( Kind.PLAIN, 0, 0, 2.0, 0.5 );

	/** sheared tiles with a whole shear; every voxel of the render grid is a raw pixel of each tile */
	static final Geometry SHEARED = new Geometry( Kind.SHEARED, 3, 0, 1.0, 1.0 );

	/** the same, matched on the level (2, 2, 1) of the pyramids */
	static final Geometry SHEARED_COARSE = new Geometry( Kind.SHEARED, 3, 0, 2.0, 0.5 );

	/** sheared in x and y by fractions of a pixel, sampled between the planes */
	static final Geometry SHEARED_BETWEEN = new Geometry( Kind.SHEARED, -2.37, 1, 2.5, 1.0 );

	private int numDatasets = 0;

	SpimData2 dataset( final List< TileSpec > tiles, final Geometry g )
	{
		return TestShearedIntensity.dataset( tempDir.resolve( "masked" + ( numDatasets++ ) ), tiles, g.shear, g.calZ, g.kind );
	}

	/**
	 * The pixel of the raw stack of a tile that a nearest-neighbour lookup in its image samples at a position of the
	 * world: for a tile that is not sheared the closest pixel; for a sheared tile the raw pixel that the closest pixel
	 * of its canvas holds (plane z of the raw stack shifted by {@code n z} whole pixels, n = the rounded shear, plus an
	 * offset that makes a negative shift start at 0). From the definition, not with the code under test.
	 *
	 * @return the pixel, or null if the sampled pixel holds no data (it is beyond the image or padding)
	 */
	static long[] sampledPixel( final TileSpec tile, final double[] world, final Geometry g )
	{
		final long nx = TestShearedIntensity.roundShear( g.shear[ 0 ] ), ny = TestShearedIntensity.roundShear( g.shear[ 1 ] );
		final long offsetX = nx < 0 ? -nx * ( tile.size[ 2 ] - 1 ) : 0;
		final long offsetY = ny < 0 ? -ny * ( tile.size[ 2 ] - 1 ) : 0;

		final double[] raw = tile.raw( world, g.shear[ 0 ], g.shear[ 1 ], g.calZ );
		final long z = Math.round( raw[ 2 ] );
		final long x = Math.round( raw[ 0 ] + nx * raw[ 2 ] + offsetX );
		final long y = Math.round( raw[ 1 ] + ny * raw[ 2 ] + offsetY );

		if ( z < 0 || z >= tile.size[ 2 ] )
			return null;

		final long rx = x - nx * z - offsetX;
		final long ry = y - ny * z - offsetY;

		return rx >= 0 && rx < tile.size[ 0 ] && ry >= 0 && ry < tile.size[ 1 ] ? new long[] { rx, ry, z } : null;
	}

	/**
	 * The voxels of the render grid (render scale 1: the whole positions of the world) that two tiles share, from the
	 * definition.
	 *
	 * @return { the voxels in the footprints of both tiles at which both sample data, of those the voxels at which
	 * 		both sample a pixel that their masks call valid }
	 */
	static long[] sharedVoxels( final List< TileSpec > tiles, final int i, final int j, final Pixels[] definitions, final Geometry g )
	{
		final Interval box = TestShearedIntensity.worldBox( tiles, g.shear, g.calZ );
		final TileSpec ti = tiles.get( i ), tj = tiles.get( j );
		final double[] p = new double[ 3 ];
		long shared = 0, valid = 0;

		for ( p[ 2 ] = box.min( 2 ); p[ 2 ] <= box.max( 2 ); ++p[ 2 ] )
			for ( p[ 1 ] = box.min( 1 ); p[ 1 ] <= box.max( 1 ); ++p[ 1 ] )
				for ( p[ 0 ] = box.min( 0 ); p[ 0 ] <= box.max( 0 ); ++p[ 0 ] )
				{
					if ( !ti.inFootprint( ti.raw( p, g.shear[ 0 ], g.shear[ 1 ], g.calZ ) ) || !tj.inFootprint( tj.raw( p, g.shear[ 0 ], g.shear[ 1 ], g.calZ ) ) )
						continue;

					final long[] pi = sampledPixel( ti, p, g ), pj = sampledPixel( tj, p, g );

					if ( pi == null || pj == null )
						continue;

					++shared;

					if ( definitions[ i ].valid( pi[ 0 ], pi[ 1 ], pi[ 2 ] ) && definitions[ j ].valid( pj[ 0 ], pj[ 1 ], pj[ 2 ] ) )
						++valid;
				}

		return new long[] { shared, valid };
	}

	// ------------------------------------------------------------------------------------------------------------
	// matching
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * What the matcher hands to its filter for a pair of views (2 x 2 x 2 coefficient regions, no thresholds): the
	 * intensities of all voxels that are matched. With a bleach factor the views with a lower setup id are the earlier
	 * views.
	 */
	static Recorder record( final SpimData2 data, final int i, final int j, final double renderScale, final double bleachFactor, final boolean maskedBleaching )
	{
		final List< ViewId > views = TestShearedIntensity.views( data );
		final List< ViewId > b1 = bleachFactor > 0 ? views.subList( 0, i ) : Collections.emptyList();
		final List< ViewId > b2 = bleachFactor > 0 ? views.subList( 0, j ) : Collections.emptyList();
		final Recorder recorder = new Recorder();

		new IntensityMatcher( data, renderScale, new int[] { 2, 2, 2 }, UnbleachFunction.bleachFactor( bleachFactor ), maskedBleaching )
				.match( views.get( i ), b1, views.get( j ), b2, Double.NaN, Double.NaN, 0, recorder );

		return recorder;
	}

	/** asserts that two matchers handed the same voxels to their filters, bit for bit */
	static void assertSameVoxels( final String what, final Recorder expected, final Recorder actual )
	{
		assertEquals( expected.p.size(), actual.p.size(), what + ": pairs of coefficient regions with voxels" );

		for ( int k = 0; k < expected.p.size(); ++k )
		{
			assertArrayEquals( expected.p.get( k ), actual.p.get( k ), what );
			assertArrayEquals( expected.q.get( k ), actual.q.get( k ), what );
		}
	}

	/** @return how many of the matched voxels hold an intensity of at least {@link #FAR_OFF} in one of the two views */
	static long farOff( final Recorder recorder )
	{
		long n = 0;

		for ( int k = 0; k < recorder.p.size(); ++k )
			for ( int l = 0; l < recorder.p.get( k ).length; ++l )
				if ( recorder.p.get( k )[ l ] >= FAR_OFF || recorder.q.get( k )[ l ] >= FAR_OFF )
					++n;

		return n;
	}

	/**
	 * A sample pair is used only if both pixels are valid in the masks of their views. Tile 0 has no mask, tiles 1
	 * and 2 have one (box sets; stored masks, one at full resolution and one at the downsampling (2, 2, 1)); the
	 * tiles are ordinary views and sheared views, matched at full resolution and on the level (2, 2, 1).
	 * <ul>
	 * <li>The dataset whose invalid pixels are corrupted is matched exactly as the dataset that is not corrupted, both
	 * with the masks: the same voxels with the same intensities and the same matches, bit for bit, also with a bleach
	 * factor, with and without masked bleaching. No matched intensity is far off.</li>
	 * <li>Without the masks the corrupted pixels are matched: as many voxels as the masks take away, for every pair
	 * of views (a voxel is left out if and only if one of the two pixels it samples is, or averages, a masked
	 * pixel).</li>
	 * <li>At render scale 1 the number of matched voxels of every pair of views is the number of voxels that sample
	 * a valid pixel in both views, counted from the definitions of the masks; without masks it is the number of
	 * voxels the two views share. So the masks take away exactly the masked voxels.</li>
	 * </ul>
	 */
	@Test
	public void onlyPixelsInsideTheMasksAreMatched()
	{
		for ( final Geometry g : new Geometry[] { PLAIN, PLAIN_COARSE, SHEARED, SHEARED_COARSE, SHEARED_BETWEEN } )
			for ( final boolean stored : new boolean[] { false, true } )
			{
				final String what = g + ", " + ( stored ? "stored masks" : "box sets" );
				final List< TileSpec > tiles = TestShearedIntensity.threeTiles();
				final Pixels[] definitions = definitions( stored, 1, 2 );

				final SpimData2 clean = dataset( tiles, g );
				final SpimData2 corrupted = dataset( corrupted( tiles, definitions ), g );
				final SpimData2 cleanMasked = dataset( tiles, g );
				final SpimData2 corruptedMasked = dataset( corrupted( tiles, definitions ), g );

				addMasks( cleanMasked, stored, 1, 2 );
				addMasks( corruptedMasked, stored, 1, 2 );

				long shared = 0, valid = 0, corruptedVoxels = 0;

				// { bleach factor, masked bleaching }
				for ( final double[] bleaching : new double[][] { { 0, 0 }, { 0.1, 0 }, { 0.1, 1 } } )
					for ( int i = 0; i < 3; ++i )
						for ( int j = i + 1; j < 3; ++j )
						{
							final String pair = what + ", bleach factor " + bleaching[ 0 ] + ( bleaching[ 1 ] > 0 ? " (masked)" : "" ) + ", views " + i + " and " + j;

							final Recorder ofClean = record( cleanMasked, i, j, g.renderScale, bleaching[ 0 ], bleaching[ 1 ] > 0 );
							final Recorder ofCorrupted = record( corruptedMasked, i, j, g.renderScale, bleaching[ 0 ], bleaching[ 1 ] > 0 );

							// bit for bit
							assertSameVoxels( pair, ofClean, ofCorrupted );
							assertEquals( 0, farOff( ofCorrupted ), pair + ": a corrupted pixel was matched" );

							if ( bleaching[ 0 ] > 0 )
								continue;

							// without the masks
							final Recorder unmaskedClean = record( clean, i, j, g.renderScale, 0, false );
							final Recorder unmaskedCorrupted = record( corrupted, i, j, g.renderScale, 0, false );

							assertEquals( unmaskedClean.numVoxels(), unmaskedCorrupted.numVoxels(), pair );
							assertEquals( 0, farOff( unmaskedClean ), pair );
							assertTrue( ofCorrupted.numVoxels() < unmaskedClean.numVoxels(), pair + ": the masks take voxels away" );

							// the voxels that the masks take away are the voxels that hold a corrupted pixel in one of the views
							assertEquals( farOff( unmaskedCorrupted ), unmaskedClean.numVoxels() - ofCorrupted.numVoxels(), pair + ": voxels that the masks take away" );

							shared += unmaskedClean.numVoxels();
							valid += ofCorrupted.numVoxels();
							corruptedVoxels += farOff( unmaskedCorrupted );

							// from the definition
							if ( g.renderScale == 1.0 )
							{
								final long[] expected = sharedVoxels( tiles, i, j, definitions, g );

								assertEquals( expected[ 0 ], unmaskedClean.numVoxels(), pair + ": voxels without masks" );
								assertEquals( expected[ 1 ], ofCorrupted.numVoxels(), pair + ": voxels inside both masks" );
								assertEquals( expected[ 0 ] - expected[ 1 ], farOff( unmaskedCorrupted ), pair + ": corrupted voxels that are matched without the masks" );
							}
						}

				assertTrue( valid > 2000 && shared - valid > 2000, what + ": " + valid + " of " + shared );
				assertTrue( corruptedVoxels > 2000, what + ": corrupted voxels that are matched without the masks: " + corruptedVoxels );

				// the pipeline: the matches of all pairs
				for ( final Method method : new Method[] { Method.MEDIAN, Method.HISTOGRAM } )
					for ( final double[] bleaching : new double[][] { { 0, 0 }, { 0.1, 0 }, { 0.1, 1 } } )
					{
						final Parameters p = TestShearedIntensity.parameters( method, g.renderScale, 2, 2, 2 );
						p.bleachFactor = bleaching[ 0 ];
						p.maskedBleaching = bleaching[ 1 ] > 0;

						final List< ViewPairCoefficientMatches > ofCorrupted = TestShearedIntensity.match( corruptedMasked, p );

						TestShearedIntensity.assertSameMatches( what + ", " + method + ", " + p, TestShearedIntensity.match( cleanMasked, p ), ofCorrupted, 0, true );
						assertEquals( valid, TestShearedIntensity.numVoxels( ofCorrupted ), what + ", " + method );
					}

				System.out.println( what + ": " + valid + " voxels are matched with the masks, " + shared + " without (" + ( shared - valid ) + " fewer"
						+ ( g.renderScale == 1.0 ? ", exactly the voxels that sample a masked pixel" : "" ) + "); the corrupted dataset is matched as the clean one, bit for bit; without the masks "
						+ corruptedVoxels + " corrupted voxels are matched" );
			}
	}

	// ------------------------------------------------------------------------------------------------------------
	// coefficients
	// ------------------------------------------------------------------------------------------------------------

	/** how far the solved coefficients of the masked, corrupted tiles may be from those of the tiles that are not corrupted (relative) */
	static final double COEFFICIENT_TOLERANCE = 2e-3;

	/** the fused image of a box (in the coordinates of the registrations), linear interpolation, with the masks of the dataset or without (null) */
	static float[] fuse( final SpimData2 data, final Collection< ViewId > views, final Map< ViewId, Coefficients > coefficients, final Interval box, final FusionType type, final ViewMasks masks )
	{
		final BlockSupplier< FloatType > blocks = BlkAffineFusion.init(
				null,
				data.getSequenceDescription().getImgLoader(),
				views,
				TestShearedIntensity.models( data ),
				data.getSequenceDescription().getViewDescriptions(),
				type,
				Double.NaN,
				null,
				1,
				coefficients,
				masks,
				box,
				new FloatType(),
				new int[] { 64, 64, 64 } );

		final float[] fused = new float[ Util.safeInt( Intervals.numElements( box ) ) ];
		blocks.copy( new FinalInterval( box.dimensionsAsLongArray() ), fused );
		return fused;
	}

	static double coefficient( final Map< ViewId, Coefficients > coefficients, final ViewId view )
	{
		// a pure gain
		assertEquals( 0, coefficients.get( view ).flattenedCoefficients[ 1 ][ 0 ], 1e-9 );

		return coefficients.get( view ).flattenedCoefficients[ 0 ][ 0 ];
	}

	/**
	 * Three overlapping tiles with the gains 1, 1.3 and 0.8, of which tiles 1 and 2 are corrupted in parts of their
	 * overlaps (most of the overlap of tile 1 with tile 0) and masked there: the solved coefficients (one per tile,
	 * from the medians and from the histograms) are those of the tiles that are not corrupted, within
	 * {@link #COEFFICIENT_TOLERANCE} (the masked dataset is matched on fewer voxels, and two runs of the solver differ
	 * as well), and they remove the gains. Without the masks the coefficients are far off. The thresholds that are
	 * stored with the coefficients (LI) are those of the pixels inside the masks.
	 * <p>
	 * The fusion applies the coefficients as it does without masks, to the pixels that the masks leave: the fused
	 * image of the corrupted dataset is that of the clean one, bit for bit, and shows the ground truth times one
	 * factor.
	 */
	@Test
	public void theGainsAreRemovedDespiteCorruptedPixels()
	{
		for ( final Geometry g : new Geometry[] { PLAIN, SHEARED } )
			for ( final boolean stored : new boolean[] { false, true } )
			{
				final String what = g + ", " + ( stored ? "stored masks" : "box sets" );
				final List< TileSpec > tiles = TestShearedIntensity.threeTiles();
				final Pixels[] definitions = definitions( stored, 1, 2 );

				final SpimData2 clean = dataset( tiles, g );
				final SpimData2 corrupted = dataset( corrupted( tiles, definitions ), g );
				final SpimData2 cleanMasked = dataset( tiles, g );
				final SpimData2 corruptedMasked = dataset( corrupted( tiles, definitions ), g );

				addMasks( cleanMasked, stored, 1, 2 );
				addMasks( corruptedMasked, stored, 1, 2 );

				final List< ViewId > views = TestShearedIntensity.views( clean );
				Map< ViewId, Coefficients > forFusion = null;

				for ( final Method method : new Method[] { Method.MEDIAN, Method.HISTOGRAM } )
					for ( final Threshold threshold : new Threshold[] { Threshold.FIXED, Threshold.LI } )
					{
						final String run = what + ", " + method + ", threshold " + threshold;

						// one coefficient per tile
						final Parameters p = TestShearedIntensity.parameters( method, 1.0, 1, 1, 1 );
						p.threshold = threshold;

						final Map< ViewId, Coefficients > ofClean = IntensityCorrectionPipeline.compute( clean, views, p, 2 );
						final Map< ViewId, Coefficients > ofClean2 = IntensityCorrectionPipeline.compute( clean, views, p, 2 );
						final Map< ViewId, Coefficients > masked = IntensityCorrectionPipeline.compute( corruptedMasked, views, p, 2 );
						final Map< ViewId, Coefficients > unmasked = IntensityCorrectionPipeline.compute( corrupted, views, p, 2 );

						assertEquals( 3, masked.size(), run );

						final double[] corrected = new double[ 3 ], correctedUnmasked = new double[ 3 ];
						double toClean = 0, ofRuns = 0, unmaskedToClean = 0;

						for ( int i = 0; i < 3; ++i )
						{
							final double c = coefficient( ofClean, views.get( i ) );

							corrected[ i ] = coefficient( masked, views.get( i ) ) * tiles.get( i ).gainLeft;
							toClean = Math.max( toClean, Math.abs( coefficient( masked, views.get( i ) ) / c - 1 ) );
							ofRuns = Math.max( ofRuns, Math.abs( coefficient( ofClean2, views.get( i ) ) / c - 1 ) );

							// without the masks a view may get no coefficient at all
							final double u = unmasked.containsKey( views.get( i ) ) ? unmasked.get( views.get( i ) ).flattenedCoefficients[ 0 ][ 0 ] : Double.NaN;

							correctedUnmasked[ i ] = u * tiles.get( i ).gainLeft;
							unmaskedToClean = Math.max( unmaskedToClean, Double.isNaN( u ) ? Double.POSITIVE_INFINITY : Math.abs( u / c - 1 ) );
						}

						System.out.println( run + ": gain x coefficient with the masks " + Arrays.toString( corrected ) + " (spread " + TestShearedIntensity.spread( corrected )
								+ "), largest relative difference of a coefficient to the tiles that are not corrupted " + toClean + " (two runs on those: " + ofRuns
								+ "); without the masks gain x coefficient " + Arrays.toString( correctedUnmasked ) + ", difference " + unmaskedToClean );

						assertTrue( TestShearedIntensity.spread( corrected ) < 1.01, run + ": the gains are not removed: " + Arrays.toString( corrected ) );
						assertTrue( toClean < COEFFICIENT_TOLERANCE, run + ": the coefficients are not those of the tiles that are not corrupted: " + toClean );
						assertTrue( unmaskedToClean > 0.05, run + ": the test needs corrupted pixels that change the coefficients: " + unmaskedToClean );

						// the thresholds that are stored with the coefficients: those of the pixels inside the masks
						for ( final ViewId v : views )
						{
							if ( threshold == Threshold.FIXED )
								assertTrue( Double.isNaN( masked.get( v ).threshold() ), run );
							else
								assertEquals( IntensityCorrectionPipeline.viewLevels( cleanMasked, v, p )[ 0 ], masked.get( v ).threshold(), 0.0, run + ", view " + v.getViewSetupId() );
						}

						if ( method == Method.MEDIAN && threshold == Threshold.FIXED )
							forFusion = masked;
					}

				// the fusion with these coefficients, average (a whole shear and z voxel size 1: fused pixels are raw pixels)
				final Interval box = TestShearedIntensity.worldBox( tiles, g.shear, g.calZ );
				final float[] fused = fuse( corruptedMasked, views, forFusion, box, FusionType.AVG, corruptedMasked.getViewMasks() );
				final float[] ofClean = fuse( cleanMasked, views, forFusion, box, FusionType.AVG, cleanMasked.getViewMasks() );
				final float[] withoutCoefficients = fuse( corruptedMasked, views, null, box, FusionType.AVG, corruptedMasked.getViewMasks() );
				final float[] withoutMasks = fuse( corrupted, views, forFusion, box, FusionType.AVG, null );

				assertArrayEquals( ofClean, fused, what + ": a masked pixel leaks into the fusion" );

				double min = Double.MAX_VALUE, max = 0, minPlain = Double.MAX_VALUE, maxPlain = 0, maxWithoutMasks = 0;
				long withData = 0;
				int index = 0;

				for ( long z = box.min( 2 ); z <= box.max( 2 ); ++z )
					for ( long y = box.min( 1 ); y <= box.max( 1 ); ++y )
						for ( long x = box.min( 0 ); x <= box.max( 0 ); ++x, ++index )
						{
							maxWithoutMasks = Math.max( maxWithoutMasks, withoutMasks[ index ] );

							assertEquals( withoutCoefficients[ index ] == 0, fused[ index ] == 0, what + ": data at " + x + ", " + y + ", " + z );

							if ( fused[ index ] == 0 )
								continue;

							final double t = TestShearedIntensity.truth( x, y, z / g.calZ );

							min = Math.min( min, fused[ index ] / t );
							max = Math.max( max, fused[ index ] / t );
							minPlain = Math.min( minPlain, withoutCoefficients[ index ] / t );
							maxPlain = Math.max( maxPlain, withoutCoefficients[ index ] / t );
							++withData;
						}

				System.out.println( what + ": fused / ground truth over " + withData + " pixels inside the masks: " + min + " to " + max + " with the coefficients, " + minPlain + " to " + maxPlain
						+ " without; the fusion of the corrupted dataset without the masks reaches " + maxWithoutMasks );

				assertTrue( withData > 100000, what + ": pixels with data: " + withData );
				assertTrue( max / min < 1.02, what + ": with coefficients: " + min + " to " + max );
				assertTrue( maxPlain / minPlain > 1.6, what + ": without coefficients: " + minPlain + " to " + maxPlain );
				assertTrue( maxWithoutMasks > 20000, what + ": without the masks the fusion has the corrupted pixels" );
			}
	}

	// ------------------------------------------------------------------------------------------------------------
	// thresholds, backgrounds, medians
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * The values of the pixels of a pyramid level of the raw stack of a view that average only valid pixels (pixel q of
	 * a level with the factor f averages the pixels {@code [f q, f q + f - 1]}), from the definition of its mask.
	 */
	static List< UnsignedShortType > validValues( final SpimData2 data, final ViewId view, final int level, final Pixels definition )
	{
		// the raw stacks: for a sheared dataset the loader below the one that serves the canvases
		BasicImgLoader loader = data.getSequenceDescription().getImgLoader();

		if ( loader instanceof ShearViewerImgLoader )
			loader = ( ( ShearViewerImgLoader ) loader ).getUnderlyingImgLoader();

		final MultiResolutionSetupImgLoader< ? > setupLoader = ( MultiResolutionSetupImgLoader< ? > ) loader.getSetupImgLoader( view.getViewSetupId() );
		final RandomAccessibleInterval< UnsignedShortType > img = Cast.unchecked( setupLoader.getImage( view.getTimePointId(), level ) );
		final double[] f = setupLoader.getMipmapResolutions()[ level ];

		final List< UnsignedShortType > values = new ArrayList<>();
		final Cursor< UnsignedShortType > c = Views.iterable( img ).localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();

			boolean valid = true;

			for ( int dz = 0; dz < f[ 2 ]; ++dz )
				for ( int dy = 0; dy < f[ 1 ]; ++dy )
					for ( int dx = 0; dx < f[ 0 ]; ++dx )
						valid &= definition.valid( c.getLongPosition( 0 ) * ( long ) f[ 0 ] + dx, c.getLongPosition( 1 ) * ( long ) f[ 1 ] + dy, c.getLongPosition( 2 ) * ( long ) f[ 2 ] + dz );

			if ( valid )
				values.add( c.get().copy() );
		}

		return values;
	}

	/** threshold, background and median of the foreground of some values, as the pipeline computes them */
	static double[] levels( final List< UnsignedShortType > values, final Threshold threshold )
	{
		final double t = AutoThreshold.computeFromValues( threshold == Threshold.LI ? AutoThreshold.Method.LI : AutoThreshold.Method.OTSU, values );

		return new double[] { t, IntensityThresholds.percentileOfValues( values, IntensityThresholds.BACKGROUND_PERCENTILE ), IntensityThresholds.medianAboveOfValues( values, t ) };
	}

	/**
	 * Thresholds (LI, OTSU), backgrounds and foreground medians ignore masked pixels: for all three tiles with masks
	 * (boxes; a 2D stored mask, a stored mask at full resolution and one at the downsampling (2, 2, 1)), ordinary and
	 * sheared, at the levels (1, 1, 1), (2, 2, 1) and (4, 4, 1), they are
	 * <ul>
	 * <li>the same for the corrupted dataset and for the dataset that is not corrupted, bit for bit;</li>
	 * <li>those of the values of the pixels that average only valid pixels, collected here from the definition of the
	 * mask and the raw stack;</li>
	 * <li>other than without the masks, where the corrupted pixels shift them.</li>
	 * </ul>
	 * From the image loader alone ({@link IntensityCorrectionPipeline#viewLevels(BasicImgLoader, ViewId, Parameters)})
	 * the masks are not known, and the levels are those of all pixels.
	 */
	@Test
	public void thresholdsBackgroundsAndMediansAreThoseOfThePixelsInsideTheMasks()
	{
		for ( final Geometry g : new Geometry[] { PLAIN, SHEARED, SHEARED_BETWEEN } )
			for ( final boolean stored : new boolean[] { false, true } )
			{
				final String what = g + ", " + ( stored ? "stored masks" : "box sets" );
				final List< TileSpec > tiles = TestShearedIntensity.threeTiles();
				final Pixels[] definitions = definitions( stored, 0, 1, 2 );

				final SpimData2 clean = dataset( tiles, g );
				final SpimData2 corrupted = dataset( corrupted( tiles, definitions ), g );
				final SpimData2 cleanMasked = dataset( tiles, g );
				final SpimData2 corruptedMasked = dataset( corrupted( tiles, definitions ), g );

				addMasks( cleanMasked, stored, 0, 1, 2 );
				addMasks( corruptedMasked, stored, 0, 1, 2 );

				final List< ViewId > views = TestShearedIntensity.views( clean );
				double smallestShift = Double.MAX_VALUE;
				long fewest = Long.MAX_VALUE;

				for ( final Threshold threshold : new Threshold[] { Threshold.LI, Threshold.OTSU } )
					for ( int level = 0; level < 3; ++level )
						for ( int i = 0; i < 3; ++i )
						{
							final ViewId v = views.get( i );
							final String name = what + ", " + threshold + ", level " + level + ", view " + i;

							final Parameters p = TestShearedIntensity.parameters( Method.MEDIAN, 1.0 / ( 1 << level ), 2, 2, 2 );
							p.threshold = threshold;

							final double[] ofCorrupted = IntensityCorrectionPipeline.viewLevels( corruptedMasked, v, p );
							final double[] ofClean = IntensityCorrectionPipeline.viewLevels( cleanMasked, v, p );

							assertArrayEquals( ofClean, ofCorrupted, 0.0, name );

							// from the definition
							final List< UnsignedShortType > values = validValues( clean, v, level, definitions[ i ] );
							final List< UnsignedShortType > all = validValues( clean, v, level, ALL );

							assertArrayEquals( levels( values, threshold ), ofCorrupted, 0.0, name + ": the levels of the " + values.size() + " values inside the mask" );
							assertTrue( values.size() > 100 && values.size() < all.size(), name + ": " + values.size() + " of " + all.size() + " values" );
							assertTrue( ofCorrupted[ 0 ] > 500 && ofCorrupted[ 1 ] > 500 && ofCorrupted[ 2 ] > ofCorrupted[ 0 ] && ofCorrupted[ 2 ] < FAR_OFF, name + ": " + Arrays.toString( ofCorrupted ) );

							fewest = Math.min( fewest, all.size() - values.size() );

							// without the masks: the levels of all pixels, which the corrupted pixels shift
							final double[] unmasked = IntensityCorrectionPipeline.viewLevels( corrupted, v, p );

							assertArrayEquals( levels( validValues( corrupted, v, level, ALL ), threshold ), unmasked, 0.0, name );
							assertArrayEquals( levels( all, threshold ), IntensityCorrectionPipeline.viewLevels( clean, v, p ), 0.0, name );

							smallestShift = Math.min( smallestShift, Math.abs( unmasked[ 0 ] - ofClean[ 0 ] ) );

							// the image loader alone knows no masks
							assertArrayEquals( unmasked, IntensityCorrectionPipeline.viewLevels( corruptedMasked.getSequenceDescription().getImgLoader(), v, p ), 0.0, name + " (from the image loader)" );
						}

				System.out.println( what + ": thresholds, backgrounds and medians of the corrupted tiles with masks are those of the clean tiles and of the valid values from the definition, bit for bit (at least "
						+ fewest + " values of a level are masked); without the masks the thresholds are off by at least " + smallestShift );

				assertTrue( smallestShift > 100, what + ": the test needs corrupted pixels that shift the thresholds: " + smallestShift );
			}
	}

	// ------------------------------------------------------------------------------------------------------------
	// bleaching
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * How many of the tiles have bleached a position of the world with masked bleaching, from the definition: the
	 * tiles whose footprint covers it and whose closest pixel (of the raw stack) is valid in their mask.
	 */
	static int coveringInsideMasks( final List< TileSpec > tiles, final Pixels[] definitions, final double[] world, final Geometry g )
	{
		int n = 0;

		for ( int i = 0; i < tiles.size(); ++i )
		{
			final TileSpec tile = tiles.get( i );
			final double[] raw = tile.raw( world, g.shear[ 0 ], g.shear[ 1 ], g.calZ );

			if ( !tile.inFootprint( raw ) )
				continue;

			final long[] pixel = new long[ 3 ];

			for ( int d = 0; d < 3; ++d )
				pixel[ d ] = Math.min( tile.size[ d ] - 1, Math.max( 0, Math.round( raw[ d ] ) ) );

			if ( definitions[ i ].valid( pixel[ 0 ], pixel[ 1 ], pixel[ 2 ] ) )
				++n;
		}

		return n;
	}

	/**
	 * The bleaching count with masks. The two earlier tiles have masks (boxes; a 2D stored mask and a 3D one), the
	 * third tile is the one that they have bleached; ordinary tiles and sheared ones (also sampled between planes).
	 * <ul>
	 * <li><b>Without the option</b> (the default) the masks change nothing: an earlier view has bleached wherever its
	 * footprint is, exactly the count of the dataset without masks.</li>
	 * <li><b>With masked bleaching</b> an earlier view has bleached only where its closest pixel is valid in its mask:
	 * the count from the definition, which is smaller at many voxels.</li>
	 * <li>The three places that count agree, voxel by voxel: the matcher (its masks of the earlier views on the render
	 * grid), the preview ({@link Bleaching} from the dataset) and the fusion ({@link Bleaching} from registrations,
	 * view descriptions and the masks that the fusion is given).</li>
	 * <li>A fusion that is not given the masks counts footprints, whatever the option says.</li>
	 * <li>In the fusion itself the pixels of the third tile are unbleached once per earlier tile of that count.</li>
	 * </ul>
	 */
	@Test
	public void bleachingIsCountedInsideTheMasksOnlyWithTheOption()
	{
		for ( final Geometry g : new Geometry[] { PLAIN, SHEARED, SHEARED_BETWEEN } )
			for ( final boolean stored : new boolean[] { false, true } )
			{
				final String what = g + ", " + ( stored ? "stored masks" : "box sets" );
				final List< TileSpec > tiles = TestShearedIntensity.threeTiles();
				final Pixels[] definitions = definitions( stored, 0, 1 );

				final SpimData2 data = dataset( tiles, g );
				final SpimData2 withoutMasks = dataset( tiles, g );
				addMasks( data, stored, 0, 1 );

				final List< ViewId > views = TestShearedIntensity.views( data );
				final Interval box = TestShearedIntensity.worldBox( tiles, g.shear, g.calZ );

				// the last view: the two others were acquired before it
				final ViewId view = views.get( 2 );
				final List< TileSpec > earlier = tiles.subList( 0, 2 );

				for ( final boolean masked : new boolean[] { false, true } )
				{
					// the matcher: masks of the earlier views on the render grid (render scale 1: the whole positions of the world)
					final IntensityMatcher matcher = new IntensityMatcher( data, 1.0, new int[] { 2, 2, 2 }, UnbleachFunction.bleachFactor( 0.1 ), masked );
					final List< RandomAccess< UnsignedByteType > > ofMatcher = new ArrayList<>();

					for ( int i = 0; i < 2; ++i )
						ofMatcher.add( matcher.scaleBleacher( views.get( i ) ).randomAccess() );

					// preview and fusion, for an image whose pixels are the render grid
					final Bleaching preview = Bleaching.of( data, view, new AffineTransform3D(), 0.1, masked );
					final Bleaching fusion = Bleaching.of( view, new AffineTransform3D(), 0.1, masked, views, TestShearedIntensity.models( data ), data.getSequenceDescription().getViewDescriptions(), data.getViewMasks() );

					// a fusion that is not given the masks, and the dataset without masks
					final Bleaching fusionWithoutMasks = Bleaching.of( view, new AffineTransform3D(), 0.1, masked, views, TestShearedIntensity.models( data ), data.getSequenceDescription().getViewDescriptions() );
					final Bleaching datasetWithoutMasks = Bleaching.of( withoutMasks, view, new AffineTransform3D(), 0.1, masked );

					assertNotNull( preview, what );
					assertNotNull( fusion, what );
					assertEquals( 2, preview.size(), what );
					assertEquals( 2, fusion.size(), what );

					final int width = ( int ) box.dimension( 0 );
					final int[] countPreview = new int[ width ], countFusion = new int[ width ], countFusionWithoutMasks = new int[ width ], countWithoutMasks = new int[ width ];
					final long[] histogram = new long[ 3 ];
					long fewer = 0;
					final double[] p = new double[ 3 ];

					for ( long z = box.min( 2 ); z <= box.max( 2 ); ++z )
						for ( long y = box.min( 1 ); y <= box.max( 1 ); ++y )
						{
							final long[] start = new long[] { box.min( 0 ), y, z };

							preview.countLine( start, width, countPreview );
							fusion.countLine( start, width, countFusion );
							fusionWithoutMasks.countLine( start, width, countFusionWithoutMasks );
							datasetWithoutMasks.countLine( start, width, countWithoutMasks );

							for ( int i = 0; i < width; ++i )
							{
								p[ 0 ] = start[ 0 ] + i;
								p[ 1 ] = y;
								p[ 2 ] = z;

								final int footprints = TestShearedIntensity.covering( earlier, p, g.shear, g.calZ );
								final int expected = masked ? coveringInsideMasks( earlier, definitions, p, g ) : footprints;
								int inMatcher = 0;

								for ( final RandomAccess< UnsignedByteType > mask : ofMatcher )
									if ( mask.setPositionAndGet( start[ 0 ] + i, y, z ).get() != 0 )
										++inMatcher;

								final String at = what + ", masked bleaching " + masked + ", at " + Arrays.toString( p );

								assertEquals( expected, inMatcher, at + " (matcher)" );
								assertEquals( expected, countPreview[ i ], at + " (preview)" );
								assertEquals( expected, countFusion[ i ], at + " (fusion)" );
								assertEquals( footprints, countFusionWithoutMasks[ i ], at + " (a fusion that is not given the masks)" );
								assertEquals( footprints, countWithoutMasks[ i ], at + " (the dataset without masks)" );

								++histogram[ expected ];
								fewer += footprints - expected;
							}
						}

					assertTrue( histogram[ 1 ] > 10000 && histogram[ 2 ] > 3000, what + ": " + Arrays.toString( histogram ) );

					if ( masked )
						assertTrue( fewer > 10000, what + ": the test needs voxels in the footprint of an earlier view and not in its mask: " + fewer );
					else
						assertEquals( 0, fewer, what );

					// on the pixels of an opened pyramid level of the view (2,2,1), as fusion and preview count: the two are the same
					final MultiResolutionSetupImgLoader< ? > loader = ( MultiResolutionSetupImgLoader< ? > ) data.getSequenceDescription().getImgLoader().getSetupImgLoader( view.getViewSetupId() );
					final AffineTransform3D levelToWorld = TestShearedIntensity.model( data, view );
					levelToWorld.concatenate( loader.getMipmapTransforms()[ 1 ] );
					final long[] image = loader.getImageSize( 0, 1 ).dimensionsAsLongArray();

					final Bleaching atLevel = Bleaching.of( view, levelToWorld, 0.1, masked, views, TestShearedIntensity.models( data ), data.getSequenceDescription().getViewDescriptions(), data.getViewMasks() );
					final Bleaching atLevelPreview = Bleaching.of( data, view, levelToWorld, 0.1, masked );
					final int[] count = new int[ ( int ) image[ 0 ] ], countOfPreview = new int[ ( int ) image[ 0 ] ];
					long counted = 0;

					for ( long z = 0; z < image[ 2 ]; ++z )
						for ( long y = 0; y < image[ 1 ]; ++y )
						{
							atLevel.countLine( new long[] { 0, y, z }, count.length, count );
							atLevelPreview.countLine( new long[] { 0, y, z }, count.length, countOfPreview );

							assertArrayEquals( count, countOfPreview, what );

							for ( final int n : count )
								counted += n;
						}

					assertTrue( counted > 3000, what + ": " + counted );

					System.out.println( what + ", masked bleaching " + masked + ": matcher, preview and fusion count the same earlier views at " + ( histogram[ 0 ] + histogram[ 1 ] + histogram[ 2 ] )
							+ " voxels of the render grid (0, 1, 2 earlier views: " + Arrays.toString( histogram ) + "), " + fewer + " fewer than the footprints give" );
				}

				// in the fusion: a whole shear and z voxel size 1, so that fused pixels are raw pixels
				if ( g.calZ != 1.0 )
					continue;

				final Coefficients identity = new Coefficients( new double[][] { { 1 }, { 0 } }, 1, 1, 1 );

				// the last tile as it is, wherever it has data
				final float[] last = fuse( data, Collections.singletonList( view ), null, box, FusionType.HIGHEST_VIEWID_WINS, null );

				for ( final boolean masked : new boolean[] { false, true } )
				{
					final Map< ViewId, Coefficients > coefficients = new HashMap<>();
					views.forEach( v -> coefficients.put( v, identity.withBleachFactor( 0.2 ).withMaskedBleaching( masked ) ) );

					final float[] fused = fuse( data, views, coefficients, box, FusionType.HIGHEST_VIEWID_WINS, data.getViewMasks() );
					final float[] fusedWithoutMasks = fuse( data, views, coefficients, box, FusionType.HIGHEST_VIEWID_WINS, null );
					final long[] histogram = new long[ 3 ];
					long fewer = 0;
					int index = 0;
					final double[] p = new double[ 3 ];

					for ( p[ 2 ] = box.min( 2 ); p[ 2 ] <= box.max( 2 ); ++p[ 2 ] )
						for ( p[ 1 ] = box.min( 1 ); p[ 1 ] <= box.max( 1 ); ++p[ 1 ] )
							for ( p[ 0 ] = box.min( 0 ); p[ 0 ] <= box.max( 0 ); ++p[ 0 ], ++index )
							{
								if ( last[ index ] == 0 )
									continue;

								// each earlier exposure kept 80% of the intensity
								final int footprints = TestShearedIntensity.covering( earlier, p, g.shear, g.calZ );
								final int n = masked ? coveringInsideMasks( earlier, definitions, p, g ) : footprints;

								assertEquals( last[ index ] * Math.pow( 0.8, -n ), fused[ index ], 1e-4 * last[ index ] * Math.pow( 0.8, -n ), what + ", masked bleaching " + masked + ", at " + Arrays.toString( p ) + ": " + n + " earlier views" );
								assertEquals( last[ index ] * Math.pow( 0.8, -footprints ), fusedWithoutMasks[ index ], 1e-4 * last[ index ] * Math.pow( 0.8, -footprints ), what + ", a fusion that is not given the masks, at " + Arrays.toString( p ) );

								++histogram[ n ];
								fewer += footprints - n;
							}

					assertTrue( histogram[ 0 ] > 3000 && histogram[ 1 ] > 3000 && histogram[ 2 ] > 1000, what + ": " + Arrays.toString( histogram ) );
					assertTrue( masked ? fewer > 3000 : fewer == 0, what + ": " + fewer );

					System.out.println( what + ", fusion, masked bleaching " + masked + ": the pixels of the last tile are unbleached for 0, 1, 2 earlier views at " + Arrays.toString( histogram )
							+ " pixels, " + fewer + " exposures fewer than the footprints give" );
				}
			}
	}

	// ------------------------------------------------------------------------------------------------------------
	// no masks
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * Masks belong to views (timepoint and view setup), and a view without a mask is matched as before. Two tiles at
	 * two timepoints ({@link MaskTestTools}); only the views of the second timepoint get masks (a box set; a 2D mask
	 * that is held in memory, not written). For the first timepoint nothing changes: the views have no valid region
	 * (the code path without a mask), the matched voxels are those of the matcher as it was before masks and sheared
	 * views ({@link IntensityMatcherBefore}), bit for bit, and thresholds, backgrounds and medians are those of the
	 * images. For the second timepoint the masked voxels are gone, exactly.
	 */
	@Test
	public void viewsWithoutAMaskAreMatchedAsBefore() throws IOException
	{
		final long[] size = new long[] { 64, 40, 16 };
		final long step = 40;
		final double[] gains = new double[] { 1.0, 1.25 };

		final SpimData2 data = MaskTestTools.dataset( tempDir.resolve( "perView" ), size, 2, 1, 2, new int[][] { { 1, 1, 1 }, { 2, 2, 1 } }, step,
				( setup, timepoint, x, y, z ) -> ( int ) Math.round( gains[ setup ] * TestShearedIntensity.truth( x + step * setup, y, z + 4 * timepoint ) ) );

		// before the masks: all four views
		final Map< Integer, Recorder > withoutMasks = new HashMap<>();
		final Map< ViewId, double[] > levelsWithoutMasks = new HashMap<>();
		final Parameters p = TestShearedIntensity.parameters( Method.MEDIAN, 1.0, 2, 2, 2 );
		p.threshold = Threshold.LI;

		for ( int t = 0; t < 2; ++t )
		{
			withoutMasks.put( t, record( data, t ) );

			for ( int s = 0; s < 2; ++s )
				levelsWithoutMasks.put( new ViewId( t, s ), IntensityCorrectionPipeline.viewLevels( data, new ViewId( t, s ), p ) );
		}

		// the masks of the second timepoint: tile 0 without a box in the overlap, tile 1 without a corner of each plane
		MaskTools.addBox( data, MaskTestTools.views( 1, 0 ), new MaskBox( new double[] { 50, 0, Double.NEGATIVE_INFINITY }, new double[] { 63, 19, Double.POSITIVE_INFINITY }, false, null ) );
		MaskTools.addMask( data, MaskTestTools.views( 1, 1 ), image( new long[] { size[ 0 ], size[ 1 ] }, ( x, y, z ) -> !( x <= 5 && y >= 30 ) ), Plane.XY, null, "corner" );

		assertTrue( data.getViewMasks().hasMask( new ViewId( 1, 0 ) ) && data.getViewMasks().hasMask( new ViewId( 1, 1 ) ) );
		assertTrue( !data.getViewMasks().hasMask( new ViewId( 0, 0 ) ) && !data.getViewMasks().hasMask( new ViewId( 0, 1 ) ) );

		// the first timepoint: as without masks, and as before
		for ( int s = 0; s < 2; ++s )
		{
			final TileInfo tile = new TileInfo( new int[] { 2, 2, 2 }, data, new ViewId( 0, s ) );

			assertNull( tile.getValidRegion( 0 ), "a view without a mask has no valid region" );
			assertNull( tile.getValidRegion( 1 ) );
			assertNull( tile.getValidPixels() );

			final TileInfo masked = new TileInfo( new int[] { 2, 2, 2 }, data, new ViewId( 1, s ) );

			assertNotNull( masked.getValidRegion( 0 ) );
			assertNotNull( masked.getValidRegion( 1 ) );
			assertNotNull( masked.getValidPixels() );

			// thresholds, backgrounds, medians: those of the image
			final RandomAccessibleInterval< UnsignedShortType > img = Cast.unchecked( data.getSequenceDescription().getImgLoader().getSetupImgLoader( s ).getImage( 0 ) );
			final double threshold = AutoThreshold.compute( AutoThreshold.Method.LI, img );
			final double[] ofImage = new double[] { threshold, IntensityThresholds.percentile( img, IntensityThresholds.BACKGROUND_PERCENTILE ), IntensityThresholds.medianAbove( img, threshold ) };

			assertArrayEquals( ofImage, IntensityCorrectionPipeline.viewLevels( data, new ViewId( 0, s ), p ), 0.0 );
			assertArrayEquals( levelsWithoutMasks.get( new ViewId( 0, s ) ), IntensityCorrectionPipeline.viewLevels( data, new ViewId( 0, s ), p ), 0.0 );
		}

		final Recorder first = record( data, 0 );
		final Recorder before = new Recorder();

		new IntensityMatcherBefore( data, 1.0, new int[] { 2, 2, 2 } ).match( new ViewId( 0, 0 ), Collections.emptyList(), new ViewId( 0, 1 ), Collections.emptyList(), Double.NaN, Double.NaN, 0, before );

		assertSameVoxels( "the timepoint without masks", withoutMasks.get( 0 ), first );
		assertSameVoxels( "the timepoint without masks, the matcher before", before, first );
		assertEquals( ( size[ 0 ] - step ) * size[ 1 ] * size[ 2 ], first.numVoxels() );

		// the second timepoint: without the masked voxels (the two masked parts of the overlap do not intersect)
		final Recorder second = record( data, 1 );
		final long masked = 14 * 20 * size[ 2 ] + 6 * 10 * size[ 2 ];

		assertEquals( withoutMasks.get( 1 ).numVoxels() - masked, second.numVoxels() );

		System.out.println( "masks per view: the timepoint without masks is matched as before (" + first.numVoxels() + " voxels, bit for bit), the timepoint with masks loses exactly its "
				+ masked + " masked voxels of " + withoutMasks.get( 1 ).numVoxels() );
	}

	/** what the matcher hands to its filter for the two tiles of a timepoint of the dataset of {@link MaskTestTools} */
	static Recorder record( final SpimData2 data, final int timepoint )
	{
		final Recorder recorder = new Recorder();

		new IntensityMatcher( data, 1.0, new int[] { 2, 2, 2 } ).match( new ViewId( timepoint, 0 ), Collections.emptyList(), new ViewId( timepoint, 1 ), Collections.emptyList(), Double.NaN, Double.NaN, 0, recorder );

		return recorder;
	}

	/**
	 * Masks that call every pixel valid change nothing: a box set of two additive boxes that together cover a view, an
	 * additive box that is open on all sides, and a stored mask without an invalid voxel give the matched voxels, the
	 * matches and the thresholds of the dataset without masks, bit for bit; ordinary and sheared views.
	 */
	@Test
	public void masksThatAreValidEverywhereChangeNothing()
	{
		final double inf = Double.POSITIVE_INFINITY;

		for ( final Geometry g : new Geometry[] { PLAIN, PLAIN_COARSE, SHEARED, SHEARED_BETWEEN } )
		{
			final List< TileSpec > tiles = TestShearedIntensity.threeTiles();
			final SpimData2 data = dataset( tiles, g );
			final SpimData2 covered = dataset( tiles, g );
			final List< ViewId > views = TestShearedIntensity.views( covered );

			MaskTools.addBox( covered, views.subList( 0, 1 ), new MaskBox( new double[] { -inf, -inf, -inf }, new double[] { 31, inf, inf }, true, null ) );
			MaskTools.addBox( covered, views.subList( 0, 1 ), new MaskBox( new double[] { 32, -inf, -inf }, new double[] { inf, inf, inf }, true, null ) );
			MaskTools.addBox( covered, views.subList( 1, 2 ), new MaskBox( new double[] { -inf, -inf, -inf }, new double[] { inf, inf, inf }, true, null ) );

			final StoredMask all = new StoredMask( "all", Plane.XYZ, new long[] { 2, 2, 1 } );
			covered.getViewMasks().store().write( all, image( new long[] { RAW[ 0 ] / 2, RAW[ 1 ] / 2, RAW[ 2 ] }, ALL ), MaskTools.levelFactors( covered, views.subList( 2, 3 ), all ) );
			MaskTools.assign( covered, views.subList( 2, 3 ), all );

			long voxels = 0;

			for ( final double bleachFactor : new double[] { 0, 0.1 } )
				for ( int i = 0; i < 3; ++i )
					for ( int j = i + 1; j < 3; ++j )
					{
						final Recorder expected = record( data, i, j, g.renderScale, bleachFactor, bleachFactor > 0 );

						assertSameVoxels( g + ", bleach factor " + bleachFactor + ", views " + i + " and " + j, expected, record( covered, i, j, g.renderScale, bleachFactor, bleachFactor > 0 ) );
						voxels += expected.numVoxels();
					}

			for ( final Method method : new Method[] { Method.MEDIAN, Method.HISTOGRAM } )
			{
				final Parameters p = TestShearedIntensity.parameters( method, g.renderScale, 2, 2, 2 );
				p.bleachFactor = 0.1;
				p.maskedBleaching = true;

				TestShearedIntensity.assertSameMatches( g + ", " + method, TestShearedIntensity.match( data, p ), TestShearedIntensity.match( covered, p ), 0, true );
			}

			for ( final Threshold threshold : new Threshold[] { Threshold.LI, Threshold.OTSU } )
				for ( final ViewId v : views )
				{
					final Parameters p = TestShearedIntensity.parameters( Method.MEDIAN, g.renderScale, 2, 2, 2 );
					p.threshold = threshold;

					assertArrayEquals( IntensityCorrectionPipeline.viewLevels( data, v, p ), IntensityCorrectionPipeline.viewLevels( covered, v, p ), 0.0, g + ", " + threshold + ", view " + v.getViewSetupId() );
				}

			assertTrue( voxels > 5000, g + ": " + voxels );

			System.out.println( g + ": masks that are valid everywhere give the " + voxels + " matched voxels, the matches and the thresholds of the dataset without masks, bit for bit" );
		}
	}
}
