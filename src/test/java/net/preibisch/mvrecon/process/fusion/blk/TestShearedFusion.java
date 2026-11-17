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
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.RawCompression;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import bdv.img.n5.N5ImageLoader;
import ij.Macro;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.TimePoints;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.Cursor;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.basictypeaccess.array.ShortArray;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;
import net.preibisch.mvrecon.SimulateUtil;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerSetupImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.intensity.Coefficients;
import net.preibisch.mvrecon.process.fusion.lazy.LazyFusionTools;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import util.URITools;

/**
 * The fusion of sheared (stage-scanned) views ({@link BlkAffineFusion}, {@link ShearedViews}) and the rule "the pixel
 * deepest inside its view wins" ({@link DeepestInsideWins}), on synthetic tiles that are cut out of one ground truth.
 * <p>
 * <b>The ground truth</b> is a function of the "deskewed" coordinates (x, y in pixels, z in planes): a background
 * that is nowhere 0, with a gradient, and Gaussian beads. A tile has an offset in the ground truth and is made twice:
 * as the raw <em>sheared</em> stack (raw pixel (x, y, z) holds the ground truth at offset + (x + sx z, y + sy z, z);
 * for a whole shear an exact re-indexing of the unsheared data, for a fractional one the ground truth evaluated in
 * between) and as an ordinary <em>unsheared</em> stack that holds the ground truth in the bounding box of the sheared
 * one. The stacks are written as N5 with the levels (1,1,1), (2,2,1) and (4,4,1); the sheared ones are served by
 * {@link ShearViewerImgLoader}, with the shear on their view setups and the registration translation x
 * {@link ShearGeometry#calibration(double, double, double)}. The z voxel size is 2.5 times the one of x and y, so
 * that fused pixels lie between the planes of the views, where the interpolation of a sheared view reads two planes
 * whose data is a whole integer shear apart.
 * <p>
 * <b>What is compared.</b> Wherever the fusion of the sheared tiles has data, the fusion of the unsheared tiles has
 * the same value (both show the one ground truth, so this holds for every fusion type; which view wins or how views
 * are weighted is tested with tiles of constant, different values). Where a fused pixel must have data and where it
 * must not is computed here from the definition of the valid region, without the code under test. That no padding
 * is ever interpolated is tested exactly with tiles of one constant value: every fused pixel is that value or 0.
 */
public class TestShearedFusion
{
	@TempDir
	Path tempDir;

	/** the z voxel size relative to x and y */
	static final double CAL_Z = 2.5;

	/** the pyramid of every stack; a fused image that is downsampled by f opens the level (f, f, 1) */
	static final double[][] FACTORS = new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 } };

	/** the size of the raw stack of a tile */
	static final long[] RAW = new long[] { 64, 40, 16 };

	/** by how many planes two tiles are apart that continue each other along the scan direction, or lie in two layers */
	static final long STEP_Z = 10;

	/** the fusion types that sheared views can be fused with */
	static final FusionType[] TYPES = new FusionType[] {
			FusionType.AVG, FusionType.AVG_BLEND, FusionType.MAX_INTENSITY, FusionType.LOWEST_VIEWID_WINS, FusionType.HIGHEST_VIEWID_WINS,
			FusionType.CLOSEST_PIXEL_WINS, FusionType.DEEPEST_INSIDE_WINS };

	/** the fusion types that existed before */
	static final FusionType[] TYPES_BEFORE = new FusionType[] {
			FusionType.AVG, FusionType.AVG_BLEND, FusionType.AVG_CONTENT, FusionType.AVG_BLEND_CONTENT, FusionType.MAX_INTENSITY,
			FusionType.LOWEST_VIEWID_WINS, FusionType.HIGHEST_VIEWID_WINS, FusionType.CLOSEST_PIXEL_WINS };

	/** positions closer than this to a face of a valid region are not decided here (the mask counts one bounding plane as inside, one as outside) */
	static final double EPS = 1e-3;

	// ------------------------------------------------------------------------------------------------------------
	// the ground truth and the tiles
	// ------------------------------------------------------------------------------------------------------------

	/** a number in [0, 1) for a lattice cell */
	static double unit( final long ix, final long iy, final long iz, final int k )
	{
		long h = ix * 73856093L ^ iy * 19349663L ^ iz * 83492791L ^ k * 50331653L;
		h ^= ( h >>> 15 );
		h *= 0x2545F4914F6CDD1DL;
		h ^= ( h >>> 29 );

		return ( h >>> 11 ) * 0x1.0p-53;
	}

	/**
	 * The ground truth at a position in deskewed coordinates (x, y in pixels, z in planes): 600 + a gradient + one
	 * Gaussian bead (sigma 2.5 px, 1.2 planes) per cell of 12 x 12 px x 6 planes. Always above 400 for x &gt; -200.
	 */
	static double truth( final double x, final double y, final double z )
	{
		double v = 600 + 0.8 * x + 0.5 * y + 3 * z;

		final long cx = ( long ) Math.floor( x / 12 );
		final long cy = ( long ) Math.floor( y / 12 );
		final long cz = ( long ) Math.floor( z / 6 );

		for ( long iz = cz - 1; iz <= cz + 1; ++iz )
			for ( long iy = cy - 1; iy <= cy + 1; ++iy )
				for ( long ix = cx - 1; ix <= cx + 1; ++ix )
				{
					final double bx = ( ix + 0.2 + 0.6 * unit( ix, iy, iz, 0 ) ) * 12;
					final double by = ( iy + 0.2 + 0.6 * unit( ix, iy, iz, 1 ) ) * 12;
					final double bz = ( iz + 0.2 + 0.6 * unit( ix, iy, iz, 2 ) ) * 6;
					final double a = 500 + 900 * unit( ix, iy, iz, 3 );

					v += a * Math.exp( -( ( x - bx ) * ( x - bx ) + ( y - by ) * ( y - by ) ) / ( 2 * 2.5 * 2.5 ) - ( z - bz ) * ( z - bz ) / ( 2 * 1.2 * 1.2 ) );
				}

		return v;
	}

	/** rounding half away from zero, as the integer shear of a level is rounded (written out here, not taken from the code) */
	static long roundShear( final double shear )
	{
		return ( long ) ( Math.signum( shear ) * Math.floor( Math.abs( shear ) + 0.5 ) );
	}

	/**
	 * One tile: a stack and where it lies in the ground truth.
	 */
	static class TileSpec
	{
		/** where raw pixel (0, 0, 0) lies in the ground truth: x, y in pixels, z in planes */
		final long[] offset;

		/** the size of the (raw) stack */
		final long[] size;

		/** the shear (sx, sy) in pixels per plane, or null for a stack that is not sheared */
		final double[] shear;

		/** the value of all pixels of the stack, or NaN: the ground truth */
		final double constant;

		TileSpec( final long[] offset, final long[] size, final double[] shear, final double constant )
		{
			this.offset = offset.clone();
			this.size = size.clone();
			this.shear = shear == null ? null : shear.clone();
			this.constant = constant;
		}

		double sx() { return shear == null ? 0 : shear[ 0 ]; }
		double sy() { return shear == null ? 0 : shear[ 1 ]; }

		TileSpec constant( final double value ) { return new TileSpec( offset, size, shear, value ); }

		/** the unsheared stack with the same data: the bounding box of this stack in the ground truth (for a whole shear the canvas) */
		TileSpec unsheared()
		{
			if ( shear == null )
				return this;

			final double dx = sx() * ( size[ 2 ] - 1 );
			final double dy = sy() * ( size[ 2 ] - 1 );

			return new TileSpec(
					new long[] { offset[ 0 ] + ( long ) Math.floor( Math.min( 0, dx ) ), offset[ 1 ] + ( long ) Math.floor( Math.min( 0, dy ) ), offset[ 2 ] },
					new long[] { size[ 0 ] + ( long ) Math.ceil( Math.abs( dx ) ), size[ 1 ] + ( long ) Math.ceil( Math.abs( dy ) ), size[ 2 ] },
					null, constant );
		}

		/** the value of a raw pixel */
		int value( final long x, final long y, final long z )
		{
			if ( !Double.isNaN( constant ) )
				return ( int ) constant;

			return ( int ) Math.round( truth( offset[ 0 ] + x + sx() * z, offset[ 1 ] + y + sy() * z, offset[ 2 ] + z ) );
		}

		/** the size of the stack at the level (f, f, 1), as it is written here */
		long[] levelSize( final int f )
		{
			return new long[] { size[ 0 ] / f, size[ 1 ] / f, size[ 2 ] };
		}

		/** the border of the valid region at the level (f, f, 1): the magnitude of the integer shear of that level on each sheared axis */
		long[] border( final int f )
		{
			return new long[] { Math.abs( roundShear( sx() / f ) ), Math.abs( roundShear( sy() / f ) ), 0 };
		}

		/**
		 * @return the position in the raw stack of the level (f, f, 1) that holds the ground truth at (x, y, z): raw pixel
		 *         (rx, ry, rz) of level 0 lies at offset + (rx + sx rz, ry + sy rz, rz), a pixel of the level averages f x f
		 *         of them
		 */
		double[] rawLevelPosition( final int f, final double x, final double y, final double z )
		{
			final double rz = z - offset[ 2 ];
			final double rx = x - offset[ 0 ] - sx() * rz;
			final double ry = y - offset[ 1 ] - sy() * rz;

			return new double[] { ( rx - ( f - 1 ) / 2.0 ) / f, ( ry - ( f - 1 ) / 2.0 ) / f, rz };
		}

		/**
		 * @return where the ground truth position (x, y, z) lies in the valid region of the tile at the level (f, f, 1),
		 *         the raw box of the level without the border: 1 inside, -1 outside, 0 on its faces (within {@link #EPS})
		 */
		int where( final int f, final double x, final double y, final double z )
		{
			final double[] r = rawLevelPosition( f, x, y, z );
			final long[] levelSize = levelSize( f );
			final long[] border = border( f );

			int where = 1;

			for ( int d = 0; d < 3; ++d )
			{
				final double lo = border[ d ];
				final double hi = levelSize[ d ] - 1 - border[ d ];

				if ( r[ d ] < lo - EPS || r[ d ] > hi + EPS )
					return -1;

				if ( r[ d ] < lo + EPS || r[ d ] > hi - EPS )
					where = 0;
			}

			return where;
		}

		/** @return whether the ground truth position (x, y, z) lies in the raw box of the tile, its extent (within {@link #EPS}) */
		boolean inRawBox( final double x, final double y, final double z )
		{
			final double[] r = rawLevelPosition( 1, x, y, z );

			for ( int d = 0; d < 3; ++d )
				if ( r[ d ] < -EPS || r[ d ] > size[ d ] - 1 + EPS )
					return false;

			return true;
		}

		/**
		 * @return how far inside the valid region of the level the position is along dimension d, in pixels of the
		 *         level: the distance to the closer one of the two faces
		 */
		double depth( final int f, final int d, final double x, final double y, final double z )
		{
			final double r = rawLevelPosition( f, x, y, z )[ d ];

			return Math.min( r - border( f )[ d ], levelSize( f )[ d ] - 1 - border( f )[ d ] - r );
		}
	}

	static TileSpec tile( final long x, final long y, final long z, final double... shear )
	{
		return new TileSpec( new long[] { x, y, z }, RAW, shear.length == 0 ? null : shear, Double.NaN );
	}

	/** two tiles next to each other along x that overlap by 24 px */
	static List< TileSpec > sideBySide( final double... shear )
	{
		return Arrays.asList( tile( 0, 0, 0, shear ), tile( 40, 0, 0, shear ) );
	}

	/** two tiles of which the second continues the scan of the first: its planes 0..5 are the planes 10..15 of the first */
	static List< TileSpec > alongScan( final double... shear )
	{
		return Arrays.asList( tile( 0, 0, 0, shear ), tile( Math.round( shear[ 0 ] * STEP_Z ), Math.round( shear[ 1 ] * STEP_Z ), STEP_Z, shear ) );
	}

	/** two tiles in two layers, the second straight above the first, 6 planes overlap */
	static List< TileSpec > layers( final double... shear )
	{
		return Arrays.asList( tile( 0, 0, 0, shear ), tile( 0, 0, STEP_Z, shear ) );
	}

	static List< TileSpec > unsheared( final List< TileSpec > tiles )
	{
		final List< TileSpec > unsheared = new ArrayList<>();
		tiles.forEach( t -> unsheared.add( t.unsheared() ) );
		return unsheared;
	}

	static List< TileSpec > constant( final List< TileSpec > tiles, final double... values )
	{
		final List< TileSpec > constant = new ArrayList<>();
		for ( int i = 0; i < tiles.size(); ++i )
			constant.add( tiles.get( i ).constant( values[ Math.min( i, values.length - 1 ) ] ) );
		return constant;
	}

	// ------------------------------------------------------------------------------------------------------------
	// datasets
	// ------------------------------------------------------------------------------------------------------------

	/** writes the stack of a tile with its pyramid (2 x 2 pixels averaged per level) as a view setup in BigDataViewer's N5 layout */
	static void write( final N5Writer n5, final int setup, final TileSpec tile )
	{
		n5.createGroup( "setup" + setup );
		n5.setAttribute( "setup" + setup, "downsamplingFactors", FACTORS );
		n5.setAttribute( "setup" + setup, "dataType", DataType.UINT16 );

		ArrayImg< UnsignedShortType, ShortArray > img = ArrayImgs.unsignedShorts( tile.size );
		final Cursor< UnsignedShortType > c = img.localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();
			c.get().set( tile.value( c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ) );
		}

		for ( int level = 0; level < FACTORS.length; ++level )
		{
			if ( level > 0 )
			{
				final ArrayImg< UnsignedShortType, ShortArray > coarser = ArrayImgs.unsignedShorts( img.dimension( 0 ) / 2, img.dimension( 1 ) / 2, img.dimension( 2 ) );
				final RandomAccess< UnsignedShortType > finer = img.randomAccess();
				final Cursor< UnsignedShortType > cc = coarser.localizingCursor();

				while ( cc.hasNext() )
				{
					cc.fwd();

					final long x = 2 * cc.getLongPosition( 0 ), y = 2 * cc.getLongPosition( 1 ), z = cc.getLongPosition( 2 );
					final int sum = finer.setPositionAndGet( x, y, z ).get() + finer.setPositionAndGet( x + 1, y, z ).get()
							+ finer.setPositionAndGet( x, y + 1, z ).get() + finer.setPositionAndGet( x + 1, y + 1, z ).get();

					cc.get().set( Math.round( sum / 4.0f ) );
				}

				img = coarser;
			}

			N5Utils.save( img, n5, "setup" + setup + "/timepoint0/s" + level, new int[] { 32, 32, 8 }, new RawCompression() );
		}
	}

	/**
	 * A dataset of tiles on a newly written N5 in {@code dir}: one view setup per tile, one timepoint, voxel size
	 * (1, 1, {@link #CAL_Z}). A sheared tile has its shear on the view setup, the canvas of level 0 as its size, and
	 * the registration translation x calibration of its geometry; the image loader then is the
	 * {@link ShearViewerImgLoader}. A dataset without sheared tiles has the N5 image loader itself.
	 */
	static SpimData2 dataset( final Path dir, final List< TileSpec > tiles )
	{
		try
		{
			Files.createDirectories( dir );
		}
		catch ( final IOException e )
		{
			throw new RuntimeException( e );
		}

		final File n5File = dir.resolve( "dataset.n5" ).toFile();
		final N5Writer n5 = URITools.instantiateN5Writer( StorageFormat.N5, n5File.toURI() );

		for ( int s = 0; s < tiles.size(); ++s )
			write( n5, s, tiles.get( s ) );

		n5.close();

		final VoxelDimensions voxelSize = new FinalVoxelDimensions( "um", 1, 1, CAL_Z );
		final ArrayList< ViewSetup > setups = new ArrayList<>();
		boolean anySheared = false;

		for ( int s = 0; s < tiles.size(); ++s )
		{
			final TileSpec tile = tiles.get( s );
			final ViewSetup setup = new ViewSetup( s, "setup " + s, new FinalDimensions( tile.size ), voxelSize, new Tile( s ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );

			if ( tile.shear != null )
			{
				final Shear shear = Shear.assign( setups, setup, tile.shear[ 0 ], tile.shear[ 1 ], tile.size );
				setup.setSize( new FinalDimensions( shear.geometry().level0().canvasSize() ) );
				anySheared = true;
			}

			setups.add( setup );
		}

		final SequenceDescription seq = new SequenceDescription( new TimePoints( Collections.singletonList( new TimePoint( 0 ) ) ), setups );
		final N5ImageLoader n5Loader = new N5ImageLoader( n5File.toURI(), seq );
		seq.setImgLoader( anySheared ? new ShearViewerImgLoader( n5Loader, seq ) : n5Loader );

		final ArrayList< ViewRegistration > registrations = new ArrayList<>();

		for ( int s = 0; s < tiles.size(); ++s )
		{
			final TileSpec tile = tiles.get( s );
			final ShearGeometry g = ShearGeometry.of( setups.get( s ) );

			final AffineTransform3D calibration = ( g == null ? new ShearGeometry( 0, 0, tile.size ) : g ).calibration( 1, 1, CAL_Z );
			final AffineTransform3D translation = new AffineTransform3D();
			translation.setTranslation( tile.offset[ 0 ], tile.offset[ 1 ], tile.offset[ 2 ] * CAL_Z );

			final ViewRegistration r = new ViewRegistration( 0, s );
			r.preconcatenateTransform( new ViewTransformAffine( "calibration", calibration ) );
			r.preconcatenateTransform( new ViewTransformAffine( "translation", translation ) );
			registrations.add( r );
		}

		return new SpimData2( dir.toUri(), seq, new ViewRegistrations( registrations ), new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
	}

	private int numDatasets = 0;

	SpimData2 dataset( final List< TileSpec > tiles )
	{
		return dataset( tempDir.resolve( "dataset" + ( numDatasets++ ) ), tiles );
	}

	static List< ViewId > views( final SpimData2 data )
	{
		final List< ViewId > views = new ArrayList<>( data.getSequenceDescription().getViewDescriptions().keySet() );
		Collections.sort( views );
		return views;
	}

	/** a box around all tiles in the coordinates of the registrations, with a margin; its min is a multiple of 4 */
	static Interval world( final List< TileSpec > tiles )
	{
		final double[] min = new double[] { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE };
		final double[] max = new double[] { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };

		for ( final TileSpec tile : tiles )
		{
			final TileSpec u = tile.unsheared();

			for ( int d = 0; d < 3; ++d )
			{
				final double scale = ( d == 2 ) ? CAL_Z : 1;

				min[ d ] = Math.min( min[ d ], u.offset[ d ] * scale );
				max[ d ] = Math.max( max[ d ], ( u.offset[ d ] + u.size[ d ] - 1 ) * scale );
			}
		}

		final long[] lmin = new long[ 3 ];
		final long[] lmax = new long[ 3 ];

		for ( int d = 0; d < 3; ++d )
		{
			lmin[ d ] = 4 * ( long ) Math.floor( ( min[ d ] - 5 ) / 4 );
			lmax[ d ] = 4 * ( long ) Math.ceil( ( max[ d ] + 5 ) / 4 );
		}

		return new FinalInterval( lmin, lmax );
	}

	// ------------------------------------------------------------------------------------------------------------
	// fusing and comparing
	// ------------------------------------------------------------------------------------------------------------

	/** a fused image: the pixels of the (downsampled) bounding box */
	static class Fused
	{
		final float[] data;
		final Interval box;
		final int ds;
		final long[] dim;

		Fused( final float[] data, final Interval box, final int ds )
		{
			this.data = data;
			this.box = box;
			this.ds = ds;
			this.dim = box.dimensionsAsLongArray();
		}

		float get( final long x, final long y, final long z )
		{
			return data[ ( int ) ( ( z * dim[ 1 ] + y ) * dim[ 0 ] + x ) ];
		}

		/** the position of a pixel in the ground truth: the registrations are scaled by 1 / ds, and z is in planes there */
		double[] truthPosition( final long x, final long y, final long z )
		{
			return new double[] { ds * ( box.min( 0 ) + x ), ds * ( box.min( 1 ) + y ), ds * ( box.min( 2 ) + z ) / CAL_Z };
		}
	}

	static float[] copy( final BlockSupplier< FloatType > blocks, final Interval box )
	{
		final float[] data = new float[ Util.safeInt( Intervals.numElements( box ) ) ];
		blocks.copy( new FinalInterval( box.dimensionsAsLongArray() ), data );
		return data;
	}

	static Interval downsampled( final Interval world, final int ds )
	{
		return FusionTools.createDownsampledBoundingBox( world, ds ).getA();
	}

	static HashMap< ViewId, AffineTransform3D > registrations( final SpimData2 data, final Collection< ViewId > views, final int ds )
	{
		return TransformVirtual.adjustAllTransforms( views, data.getViewRegistrations().getViewRegistrations(), Double.NaN, ds == 1 ? Double.NaN : ds );
	}

	static Fused fuse( final SpimData2 data, final Collection< ViewId > views, final FusionType type, final Interval world, final int ds )
	{
		return fuse( data, views, type, world, ds, 1, null, null );
	}

	static Fused fuse(
			final SpimData2 data,
			final Collection< ViewId > views,
			final FusionType type,
			final Interval world,
			final int ds,
			final int interpolation,
			final Map< Integer, Integer > fusionOrder,
			final Map< ViewId, Coefficients > coefficients )
	{
		final Interval box = downsampled( world, ds );

		final BlockSupplier< FloatType > blocks = BlkAffineFusion.initWithIntensityCoefficients(
				null,
				data.getSequenceDescription().getImgLoader(),
				views,
				registrations( data, views, ds ),
				data.getSequenceDescription().getViewDescriptions(),
				type,
				Double.NaN,
				fusionOrder,
				interpolation,
				coefficients,
				box,
				new FloatType(),
				new int[] { 64, 64, 64 } );

		return new Fused( copy( blocks, box ), box, ds );
	}

	/** what a comparison found */
	static class Result
	{
		/** fused pixels with data */
		long withData;

		/** of those: pixels that lie between two planes of a sheared tile, less than a pixel inside one of the slanted faces of its valid region */
		long atSlantedFaces;

		/** the largest difference to the reference among the pixels with data, and the same among the pixels at slanted faces */
		double maxDifference, maxDifferenceAtSlantedFaces;

		/** the sum of the differences to the reference */
		double sumDifference;

		double meanDifference() { return sumDifference / Math.max( 1, withData ); }

		@Override
		public String toString()
		{
			return withData + " pixels with data, max difference " + maxDifference + ", mean " + meanDifference() + "; " + atSlantedFaces + " of them at slanted faces, max difference " + maxDifferenceAtSlantedFaces;
		}
	}

	/**
	 * Checks a fused image of the tiles against the definition of the valid region and against a reference:
	 * <ul>
	 * <li>a pixel that lies outside the valid regions of all tiles is exactly 0,</li>
	 * <li>a pixel that lies inside the valid region of a tile has data (is not 0),</li>
	 * <li>where it has data, the reference has data too, and the two differ by at most the tolerance.</li>
	 * </ul>
	 *
	 * @param tiles - the tiles the image was fused from
	 * @param reference - the fused image to compare with (same box), or null
	 */
	static Result check( final String what, final Fused fused, final List< TileSpec > tiles, final Fused reference, final double tolerance )
	{
		final Result result = new Result();
		final int f = fused.ds;

		if ( reference != null )
			assertArrayEquals( fused.dim, reference.dim, what );

		for ( long z = 0; z < fused.dim[ 2 ]; ++z )
			for ( long y = 0; y < fused.dim[ 1 ]; ++y )
				for ( long x = 0; x < fused.dim[ 0 ]; ++x )
				{
					final double[] p = fused.truthPosition( x, y, z );
					final float v = fused.get( x, y, z );

					int where = -1;
					boolean atSlantedFace = false;

					for ( final TileSpec tile : tiles )
					{
						final int w = tile.where( f, p[ 0 ], p[ 1 ], p[ 2 ] );
						where = Math.max( where, w );

						if ( w > 0 && tile.shear != null )
						{
							final double plane = p[ 2 ] - tile.offset[ 2 ];
							final double between = plane - Math.floor( plane );

							for ( int d = 0; d < 2; ++d )
								if ( tile.shear[ d ] != 0 && between > 0.15 && between < 0.85 && tile.depth( f, d, p[ 0 ], p[ 1 ], p[ 2 ] ) < 1 )
									atSlantedFace = true;
						}
					}

					if ( where < 0 && v != 0 )
						fail( at( what, x, y, z, p ) + "outside the valid region of every tile, but has the value " + v );

					if ( where > 0 && v == 0 )
						fail( at( what, x, y, z, p ) + "inside the valid region of a tile, but has no data" );

					if ( v == 0 )
						continue;

					++result.withData;

					if ( atSlantedFace )
						++result.atSlantedFaces;

					if ( reference == null )
						continue;

					final float r = reference.get( x, y, z );

					if ( r == 0 )
						fail( at( what, x, y, z, p ) + "has the value " + v + ", but the reference has no data" );

					final double difference = Math.abs( v - r );

					if ( difference > tolerance )
						fail( at( what, x, y, z, p ) + "has the value " + v + ", the reference " + r + " (tolerance " + tolerance + ")" + ( atSlantedFace ? ", at a slanted face" : "" ) );

					result.maxDifference = Math.max( result.maxDifference, difference );
					result.sumDifference += difference;

					if ( atSlantedFace )
						result.maxDifferenceAtSlantedFaces = Math.max( result.maxDifferenceAtSlantedFaces, difference );
				}

		return result;
	}

	static String at( final String what, final long x, final long y, final long z, final double[] p )
	{
		return what + ", pixel (" + x + ", " + y + ", " + z + ") at ground truth position " + Arrays.toString( p ) + ": ";
	}

	/** every pixel of the fused image is exactly 0 or (within the precision of float) one of the values */
	static void assertNothingBut( final String what, final Fused fused, final double... values )
	{
		for ( int i = 0; i < fused.data.length; ++i )
		{
			boolean isValue = ( fused.data[ i ] == 0 );

			for ( final double value : values )
				isValue |= Math.abs( fused.data[ i ] - value ) <= 0.01;

			if ( !isValue )
				fail( what + ": pixel " + i + " has the value " + fused.data[ i ] + ", which is neither 0 nor " + Arrays.toString( values ) + ": padding was interpolated" );
		}
	}

	// ------------------------------------------------------------------------------------------------------------
	// tests
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * @return the tolerance of a comparison of two fusions that interpolate the same values from the same pixels: 0,
	 *         except for the average with blending, where the two weigh a pixel differently (their views have other
	 *         shapes) and {@code sum( w * v ) / sum( w )} of equal values v is v only within the precision of float
	 *         (values here are below 4000, one unit in the last place is 0.00024)
	 */
	static double exact( final FusionType type )
	{
		return type == FusionType.AVG_BLEND ? 0.001 : 0;
	}

	/** the arrangements of two tiles, by name, for a shear */
	static Map< String, List< TileSpec > > arrangements( final double... shear )
	{
		final Map< String, List< TileSpec > > arrangements = new LinkedHashMap<>();
		arrangements.put( "side by side", sideBySide( shear ) );
		arrangements.put( "continued along the scan", alongScan( shear ) );
		arrangements.put( "in layers", layers( shear ) );
		return arrangements;
	}

	/**
	 * The fixture itself: the unsheared fusion at full resolution is the ground truth, linearly interpolated between
	 * the planes; and the fusion opens the level (f, f, 1) for a fused image that is downsampled by f.
	 */
	@Test
	public void theReferenceIsTheGroundTruth()
	{
		final List< TileSpec > tiles = unsheared( sideBySide( 3, 0 ) );
		final SpimData2 data = dataset( tiles );
		final Fused fused = fuse( data, views( data ), FusionType.AVG, world( tiles ), 1 );

		long compared = 0;

		for ( long z = 0; z < fused.dim[ 2 ]; ++z )
			for ( long y = 0; y < fused.dim[ 1 ]; ++y )
				for ( long x = 0; x < fused.dim[ 0 ]; ++x )
				{
					final float v = fused.get( x, y, z );

					if ( v == 0 )
						continue;

					final double[] p = fused.truthPosition( x, y, z );
					final double z0 = Math.floor( p[ 2 ] );
					final double a = p[ 2 ] - z0;

					// the stacks hold the rounded ground truth
					final double expected = ( 1 - a ) * Math.round( truth( p[ 0 ], p[ 1 ], z0 ) ) + a * Math.round( truth( p[ 0 ], p[ 1 ], z0 + 1 ) );

					if ( Math.abs( expected - v ) > 0.01 )
						fail( "pixel (" + x + ", " + y + ", " + z + ") is " + v + ", the ground truth " + expected );

					++compared;
				}

		assertTrue( compared > 50000, "pixels compared: " + compared );

		final SpimData2 sheared = dataset( sideBySide( 3.4, 0 ) );

		for ( final SpimData2 d : Arrays.asList( data, sheared ) )
			for ( final int ds : new int[] { 1, 2, 4 } )
			{
				final ViewId view = views( d ).get( 0 );
				final double[] factors = new double[ 3 ];
				DownsampleTools.openDownsampled( d.getSequenceDescription().getImgLoader(), view, registrations( d, views( d ), ds ).get( view ), factors );
				assertArrayEquals( new double[] { ds, ds, 1 }, factors, "level opened for a downsampling of " + ds );
			}
	}

	/**
	 * The level the fusion derives from the opened image is the level of the loader, for every level of sheared views
	 * with whole and fractional, positive and negative shears.
	 */
	@Test
	public void levelOfTheOpenedImage()
	{
		final List< TileSpec > tiles = Arrays.asList( tile( 0, 0, 0, 3, 0 ), tile( 0, 0, 0, 3.4, 0 ), tile( 0, 0, 0, -3, 2 ), tile( 0, 0, 0 ) );
		final SpimData2 data = dataset( tiles );
		final ShearViewerImgLoader loader = ( ShearViewerImgLoader ) data.getSequenceDescription().getImgLoader();

		for ( int s = 0; s < tiles.size(); ++s )
		{
			final ViewSetup setup = data.getSequenceDescription().getViewSetupsOrdered().get( s );
			final ShearViewerSetupImgLoader< ?, ? > setupLoader = loader.getSetupImgLoader( s );

			for ( int level = 0; level < setupLoader.numMipmapLevels(); ++level )
			{
				final RandomAccessibleInterval< ? > image = setupLoader.getImage( 0, level );
				final ShearGeometry.Level derived = ShearedViews.level( setup, setupLoader.getMipmapResolutions()[ level ], image );
				final ShearGeometry.Level served = setupLoader.getLevelGeometry( level );

				if ( tiles.get( s ).shear == null )
				{
					assertNull( derived );
					continue;
				}

				assertArrayEquals( served.rawSize(), derived.rawSize(), "setup " + s + ", level " + level );
				assertArrayEquals( served.integerShear(), derived.integerShear(), "setup " + s + ", level " + level );
				assertArrayEquals( served.canvasSize(), derived.canvasSize(), "setup " + s + ", level " + level );
				assertEquals( served.rawToCanvas().toString(), derived.rawToCanvas().toString(), "setup " + s + ", level " + level );
				assertArrayEquals( tiles.get( s ).border( ( int ) served.factors()[ 0 ] ), new long[] { Math.abs( served.integerShear( 0 ) ), Math.abs( served.integerShear( 1 ) ), 0 }, "the border as this test computes it" );
				assertTrue( ShearedViews.hasValidRegion( derived ) );
			}

			// an image that is not the canvas of the level
			if ( tiles.get( s ).shear != null )
				assertThrows( IllegalArgumentException.class, () -> ShearedViews.level( setup, new double[] { 1, 1, 1 }, new FinalDimensions( RAW ) ) );
		}

		// a stack that is not wider than twice its shear has no valid region
		final ShearGeometry narrow = new ShearGeometry( 3, 0, new long[] { 7, 40, 16 } );
		assertFalse( ShearedViews.hasValidRegion( narrow.level0() ) );
		assertTrue( ShearedViews.hasValidRegion( new ShearGeometry( 3, 0, new long[] { 8, 40, 16 } ).level0() ) );
		assertFalse( ShearedViews.hasValidRegion( new ShearGeometry( 3, -5, new long[] { 64, 11, 16 } ).level0() ) );
	}

	/**
	 * A whole shear at full resolution: the raw stack is an exact re-indexing of the unsheared data, so the fusion of
	 * the sheared tiles is, wherever it has data, exactly the fusion of the unsheared tiles ({@link #exact}), for every
	 * fusion type and every arrangement, also right at the slanted faces between the planes. Without the border of the
	 * valid region the pixels there would be interpolated from one plane of data and one of padding.
	 */
	@Test
	public void wholeShearIsExact()
	{
		for ( final double[] shear : new double[][] { { 3, 0 }, { -3, 2 } } )
			for ( final Map.Entry< String, List< TileSpec > > arrangement : arrangements( shear ).entrySet() )
			{
				final List< TileSpec > tiles = arrangement.getValue();
				final Interval world = world( tiles );

				final SpimData2 sheared = dataset( tiles );
				final SpimData2 unsheared = dataset( unsheared( tiles ) );

				double maxDifference = 0, maxDifferenceBlending = 0;
				long atSlantedFaces = 0;

				for ( final FusionType type : TYPES )
				{
					final String what = "shear " + Arrays.toString( shear ) + ", " + arrangement.getKey() + ", " + type;

					final Result result = check( what,
							fuse( sheared, views( sheared ), type, world, 1 ), tiles,
							fuse( unsheared, views( unsheared ), type, world, 1 ), exact( type ) );

					assertTrue( result.withData > 40000, what + ": " + result );
					assertTrue( result.atSlantedFaces > 500, what + ": " + result );

					atSlantedFaces = result.atSlantedFaces;

					if ( type == FusionType.AVG_BLEND )
						maxDifferenceBlending = result.maxDifference;
					else
						maxDifference = Math.max( maxDifference, result.maxDifference );
				}

				System.out.println( "shear " + Arrays.toString( shear ) + ", " + arrangement.getKey() + ": max difference sheared - unsheared " + maxDifference
						+ " (average with blending: " + maxDifferenceBlending + "), " + atSlantedFaces + " of the pixels compared lie at slanted faces between planes" );
			}
	}

	/**
	 * A fractional shear (the leftover is in the calibration), and downsampled fused images, for which coarser pyramid
	 * levels with their own integer shears and their own level transforms are opened: the fusion of the sheared tiles
	 * is the fusion of the unsheared tiles within the precision of the interpolation. The two are not interpolated
	 * from the same pixels: a raw plane of a fractional shear holds the ground truth between the pixels of the
	 * unsheared stack, and a level of a sheared pyramid averages 2 x 2 raw pixels, which are other pixels than the
	 * ones the unsheared pyramid averages. The tolerances are for beads of sigma 2.5 px with amplitudes up to 1400.
	 */
	@Test
	public void fractionalShearAndCoarserLevels()
	{
		// shear, downsampling of the fused image, tolerance (about 1.5 times the largest difference that occurs)
		final double[][] cases = new double[][] {
				{ 3.4, 0, 1, 45 },
				{ 3, 0, 2, 80 }, { 3.4, 0, 2, 80 }, { -3, 2, 2, 80 },
				{ 3, 0, 4, 220 }, { 3.4, 0, 4, 220 } };

		for ( final double[] c : cases )
		{
			final double[] shear = new double[] { c[ 0 ], c[ 1 ] };
			final int ds = ( int ) c[ 2 ];
			final double tolerance = c[ 3 ];

			double maxDifference = 0, meanDifference = 0;

			for ( final Map.Entry< String, List< TileSpec > > arrangement : arrangements( shear ).entrySet() )
			{
				final List< TileSpec > tiles = arrangement.getValue();
				final Interval world = world( tiles );

				final SpimData2 sheared = dataset( tiles );
				final SpimData2 unsheared = dataset( unsheared( tiles ) );

				for ( final FusionType type : TYPES )
				{
					final String what = "shear " + Arrays.toString( shear ) + ", downsampling " + ds + ", " + arrangement.getKey() + ", " + type;

					final Result result = check( what,
							fuse( sheared, views( sheared ), type, world, ds ), tiles,
							fuse( unsheared, views( unsheared ), type, world, ds ), tolerance );

					maxDifference = Math.max( maxDifference, result.maxDifference );
					meanDifference = Math.max( meanDifference, result.meanDifference() );

					assertTrue( result.withData > 40000 / ( ds * ds * ds ), what + ": " + result );
					assertTrue( result.atSlantedFaces > 100 / ( ds * ds * ds ), what + ": " + result );
				}
			}

			System.out.println( "shear " + Arrays.toString( shear ) + ", downsampling " + ds + ": max difference sheared - unsheared " + maxDifference + " (tolerance " + tolerance + "), largest mean difference " + meanDifference );

			// on average the two are far closer than at the steepest flanks of the beads
			assertTrue( meanDifference < tolerance / 8, "mean difference " + meanDifference );
		}
	}

	/**
	 * No padding, exactly: tiles of one constant value, in which every interpolation of data gives that value and any
	 * contribution of padding lowers it. Every fused pixel is the value or 0, for whole and fractional shears, at
	 * all pyramid levels, for every fusion type and arrangement; and the data is where the valid region is.
	 */
	@Test
	public void noPaddingIsInterpolated()
	{
		for ( final double[] shear : new double[][] { { 3, 0 }, { 3.4, 0 }, { -3, 2 }, { 0, -2.6 } } )
			for ( final Map.Entry< String, List< TileSpec > > arrangement : arrangements( shear ).entrySet() )
			{
				final List< TileSpec > tiles = constant( arrangement.getValue(), 1000 );
				final Interval world = world( tiles );
				final SpimData2 data = dataset( tiles );

				for ( final int ds : new int[] { 1, 2, 4 } )
					for ( final FusionType type : TYPES )
					{
						final String what = "constant tiles, shear " + Arrays.toString( shear ) + ", downsampling " + ds + ", " + arrangement.getKey() + ", " + type;
						final Fused fused = fuse( data, views( data ), type, world, ds );

						assertNothingBut( what, fused, 1000 );

						final Result result = check( what, fused, tiles, null, 0 );
						assertTrue( result.withData > 40000 / ( ds * ds * ds ), what + ": " + result );
					}
			}
	}

	/**
	 * "The pixel deepest inside its view wins": two tiles of which one continues the scan of the other hand over in
	 * the middle of their overlap, parallel to the image planes; two tiles side by side hand over in the middle of
	 * the overlap of their valid regions. The closest pixel rule does not (which is why the second rule exists):
	 * the plane halfway between the two centers cuts through the overlap at an angle.
	 */
	@Test
	public void deepestInsideHandsOverAtMidOverlap()
	{
		for ( final double[] shear : new double[][] { { 3, 0 }, { 3.4, 0 } } )
			for ( final int dimension : new int[] { 2, 0 } )
			{
				// 1000 in the first tile, 3000 in the second
				final List< TileSpec > tiles = constant( dimension == 2 ? alongScan( shear ) : sideBySide( shear ), 1000, 3000 );
				final SpimData2 data = dataset( tiles );
				final Interval world = world( tiles );
				final String what = ( dimension == 2 ? "continued along the scan" : "side by side" ) + ", shear " + Arrays.toString( shear );

				final Fused deepest = fuse( data, views( data ), FusionType.DEEPEST_INSIDE_WINS, world, 1 );
				final Fused closest = fuse( data, views( data ), FusionType.CLOSEST_PIXEL_WINS, world, 1 );

				assertNothingBut( what, deepest, 1000, 3000 );
				assertNothingBut( what, closest, 1000, 3000 );

				long first = 0, second = 0, closestDiffers = 0;

				for ( long z = 0; z < deepest.dim[ 2 ]; ++z )
					for ( long y = 0; y < deepest.dim[ 1 ]; ++y )
						for ( long x = 0; x < deepest.dim[ 0 ]; ++x )
						{
							final double[] p = deepest.truthPosition( x, y, z );

							// only where both tiles are valid
							if ( tiles.get( 0 ).where( 1, p[ 0 ], p[ 1 ], p[ 2 ] ) <= 0 || tiles.get( 1 ).where( 1, p[ 0 ], p[ 1 ], p[ 2 ] ) <= 0 )
								continue;

							// the two tiles differ along one dimension only, in the others the pixel is equally deep inside both
							final double depth0 = tiles.get( 0 ).depth( 1, dimension, p[ 0 ], p[ 1 ], p[ 2 ] );
							final double depth1 = tiles.get( 1 ).depth( 1, dimension, p[ 0 ], p[ 1 ], p[ 2 ] );
							final float v = deepest.get( x, y, z );

							if ( depth0 > depth1 + EPS )
							{
								if ( Math.abs( v - 1000 ) > 0.01 )
									fail( what + ", " + Arrays.toString( p ) + ": deeper inside the first tile (" + depth0 + " > " + depth1 + "), but the value is " + v );
								++first;
							}
							else if ( depth1 > depth0 + EPS )
							{
								if ( Math.abs( v - 3000 ) > 0.01 )
									fail( what + ", " + Arrays.toString( p ) + ": deeper inside the second tile (" + depth1 + " > " + depth0 + "), but the value is " + v );
								++second;
							}

							if ( closest.get( x, y, z ) != v )
								++closestDiffers;
						}

				System.out.println( what + ": deepest inside takes " + first + " pixels of the overlap from the first tile and " + second + " from the second; closest pixel decides " + closestDiffers + " of them differently" );

				assertTrue( first > 2000 && second > 2000, what + ": " + first + ", " + second );

				// the overlap is cut in two halves
				assertEquals( 1.0, ( double ) first / second, 0.15, what + ": " + first + ", " + second );

				if ( dimension == 2 )
					assertTrue( closestDiffers > ( first + second ) / 5, what + ": closest pixel wins differs in " + closestDiffers + " of " + ( first + second ) + " pixels" );
			}
	}

	/** the ramp of the blending weight, 0 at a face and 1 from the blending range on */
	static double ramp( final double depth, final double range )
	{
		return depth >= range ? 1 : ( 1 - Math.cos( depth / range * Math.PI ) ) / 2;
	}

	/**
	 * Average with blending: the ramp of a sheared view starts at the faces of its valid region (on a sheared axis
	 * that is the border, not the face of the raw box), runs along the axes of the raw stack, and has the range that
	 * the transformation of the canvas gives: 40 fused pixels, here 40 px in x and y and 16 planes in z. Two tiles
	 * of constant, different values next to each other give a weighted average that tells the weights.
	 */
	@Test
	public void blendingStartsAtTheValidRegion()
	{
		for ( final String arrangement : new String[] { "side by side", "continued along the scan" } )
		{
			final List< TileSpec > tiles = constant( arrangements( 3, 0 ).get( arrangement ), 1000, 3000 );
			final SpimData2 data = dataset( tiles );
			final Fused fused = fuse( data, views( data ), FusionType.AVG_BLEND, world( tiles ), 1 );

			final double[] range = new double[] { FusionTools.defaultBlendingRange, FusionTools.defaultBlendingRange, FusionTools.defaultBlendingRange / CAL_Z };
			long both = 0, mostlyFirst = 0, mostlySecond = 0;
			double maxDifference = 0;

			for ( long z = 0; z < fused.dim[ 2 ]; ++z )
				for ( long y = 0; y < fused.dim[ 1 ]; ++y )
					for ( long x = 0; x < fused.dim[ 0 ]; ++x )
					{
						final double[] p = fused.truthPosition( x, y, z );
						final double[] w = new double[ 2 ];

						for ( int i = 0; i < 2; ++i )
						{
							final TileSpec tile = tiles.get( i );

							if ( tile.where( 1, p[ 0 ], p[ 1 ], p[ 2 ] ) <= 0 )
								continue;

							// a dimension that is shorter than twice the range has no plateau, the ramp is cut at its center
							w[ i ] = 1;

							for ( int d = 0; d < 3; ++d )
								w[ i ] *= ramp( tile.depth( 1, d, p[ 0 ], p[ 1 ], p[ 2 ] ), range[ d ] );
						}

						// where both tiles are inside, and neither weight is tiny (the weight is a table of 30 entries)
						if ( w[ 0 ] < 1e-3 || w[ 1 ] < 1e-3 )
							continue;

						final double expected = ( w[ 0 ] * 1000 + w[ 1 ] * 3000 ) / ( w[ 0 ] + w[ 1 ] );
						final double difference = Math.abs( expected - fused.get( x, y, z ) );

						if ( difference > 15 )
							fail( arrangement + ", " + Arrays.toString( p ) + ": " + fused.get( x, y, z ) + ", expected is " + expected + " (weights " + w[ 0 ] + ", " + w[ 1 ] + ")" );

						maxDifference = Math.max( maxDifference, difference );
						++both;

						if ( expected < 1500 )
							++mostlyFirst;
						else if ( expected > 2500 )
							++mostlySecond;
					}

			System.out.println( arrangement + ", average with blending: " + both + " pixels of the overlap compared with the weights of the valid regions, max difference " + maxDifference );

			assertTrue( both > 3000 && mostlyFirst > 500 && mostlySecond > 500, arrangement + ": " + both + ", " + mostlyFirst + ", " + mostlySecond );
		}
	}

	/**
	 * "Deepest inside" takes validity from the mask and ranks by the weight only: a single tile keeps all its valid
	 * pixels, also its outermost layer, where the weight is exactly 0; of two views with the same weights the first
	 * one in the order of the fusion wins.
	 */
	@Test
	public void deepestInsideKeepsTheOutermostPixelsAndTheFirstOfEqualViews()
	{
		for ( final double[] shear : new double[][] { { 3, 0 }, {} } )
		{
			final List< TileSpec > single = Collections.singletonList( tile( 0, 0, 0, shear ) );
			final SpimData2 data = dataset( single );
			final Interval world = world( single );
			final String what = "one tile, shear " + Arrays.toString( shear );

			final Fused deepest = fuse( data, views( data ), FusionType.DEEPEST_INSIDE_WINS, world, 1 );
			final Fused mask = fuse( data, views( data ), FusionType.LOWEST_VIEWID_WINS, world, 1 );

			// what the mask of the view lets through
			assertArrayEquals( mask.data, deepest.data, what );
			check( what, deepest, single, null, 0 );

			// the first plane of the tile is valid (the mask counts the min plane of z as inside) and has the weight 0
			long firstPlane = 0;

			for ( long y = 0; y < deepest.dim[ 1 ]; ++y )
				for ( long x = 0; x < deepest.dim[ 0 ]; ++x )
				{
					final double[] p = deepest.truthPosition( x, y, -deepest.box.min( 2 ) );
					assertEquals( 0, p[ 2 ], 0 );

					final TileSpec t = single.get( 0 );

					if ( t.depth( 1, 0, p[ 0 ], p[ 1 ], p[ 2 ] ) > 0.5 && t.depth( 1, 1, p[ 0 ], p[ 1 ], p[ 2 ] ) > 0.5 )
					{
						assertTrue( deepest.get( x, y, -deepest.box.min( 2 ) ) > 400, what + ": the first plane at (" + x + ", " + y + ")" );
						++firstPlane;
					}
				}

			assertTrue( firstPlane > 1000, what + ": " + firstPlane );

			// two tiles at the same place: all weights are equal
			final List< TileSpec > same = constant( Arrays.asList( tile( 0, 0, 0, shear ), tile( 0, 0, 0, shear ) ), 1000, 3000 );
			final SpimData2 twice = dataset( same );

			final Fused firstWins = fuse( twice, views( twice ), FusionType.DEEPEST_INSIDE_WINS, world, 1 );
			assertNothingBut( what + ", twice", firstWins, 1000 );
			assertEquals( deepest.data.length - count( deepest.data, 0 ), firstWins.data.length - count( firstWins.data, 0 ) );

			// the order of the fusion, not the id of the view
			final Map< Integer, Integer > reversed = new HashMap<>();
			reversed.put( 0, 1 );
			reversed.put( 1, 0 );

			assertNothingBut( what + ", twice, reversed", fuse( twice, views( twice ), FusionType.DEEPEST_INSIDE_WINS, world, 1, 1, reversed, null ), 3000 );
		}
	}

	static int count( final float[] data, final float value )
	{
		int count = 0;
		for ( final float v : data )
			if ( v == value )
				++count;
		return count;
	}

	/**
	 * "Deepest inside" with dimensions that have no inside: 2d images and stacks of one or two planes still fuse, and
	 * are ranked by the dimensions that have an inside (two tiles side by side hand over at the middle of their
	 * overlap).
	 */
	@Test
	public void deepestInsideWithDegenerateDimensions()
	{
		for ( final long planes : new long[] { 1, 2 } )
		{
			final long[] size = new long[] { 64, 40, planes };
			final List< TileSpec > tiles = Arrays.asList(
					new TileSpec( new long[] { 0, 0, 0 }, size, null, 1000 ),
					new TileSpec( new long[] { 40, 0, 0 }, size, null, 3000 ) );

			final SpimData2 data = dataset( tiles );
			final String what = planes + " plane(s)";

			// the planes of the stack only (a 2d dataset is fused in its plane)
			final long[] min = world( tiles ).minAsLongArray();
			final long[] max = world( tiles ).maxAsLongArray();
			min[ 2 ] = 0;
			max[ 2 ] = ( long ) Math.floor( ( planes - 1 ) * CAL_Z );
			final Interval world = new FinalInterval( min, max );

			final Fused deepest = fuse( data, views( data ), FusionType.DEEPEST_INSIDE_WINS, world, 1 );
			final Fused mask = fuse( data, Collections.singletonList( views( data ).get( 0 ) ), FusionType.LOWEST_VIEWID_WINS, world, 1 );
			final Fused single = fuse( data, Collections.singletonList( views( data ).get( 0 ) ), FusionType.DEEPEST_INSIDE_WINS, world, 1 );

			// a single view: what its mask lets through
			assertArrayEquals( mask.data, single.data, what );
			assertTrue( count( single.data, 1000 ) >= 62 * 38, what + ": " + count( single.data, 1000 ) + " pixels" );

			long first = 0, second = 0;

			for ( long z = 0; z < deepest.dim[ 2 ]; ++z )
				for ( long y = 0; y < deepest.dim[ 1 ]; ++y )
					for ( long x = 0; x < deepest.dim[ 0 ]; ++x )
					{
						final double[] p = deepest.truthPosition( x, y, z );

						// the overlap of the two tiles in x: 40 ... 63, strictly inside in y
						if ( p[ 0 ] <= 40 || p[ 0 ] >= 63 || p[ 1 ] <= 0 || p[ 1 ] >= 39 )
							continue;

						// a plane that the mask counts as inside
						if ( mask.get( x, y, z ) == 0 )
							continue;

						final float v = deepest.get( x, y, z );

						if ( Math.abs( v - ( p[ 0 ] < 51.5 ? 1000 : 3000 ) ) > 0.01 )
							fail( what + ", " + Arrays.toString( p ) + ": " + v );

						if ( p[ 0 ] < 51.5 )
							++first;
						else
							++second;
					}

			assertTrue( first >= 11 * 38 && second >= 11 * 38, what + ": " + first + ", " + second );
		}
	}

	/**
	 * A fusion of a sheared and an unsheared view works with every fusion type and is the fusion of the two
	 * unsheared stacks wherever it has data; the content-based types are refused for a run with a sheared view, with
	 * a message, and still work for the views that are not sheared.
	 */
	@Test
	public void shearedAndUnshearedViewsTogether()
	{
		// the unsheared tile overlaps the upper planes of the sheared one
		final List< TileSpec > tiles = Arrays.asList( tile( 0, 0, 0, 3, 0 ), tile( 70, 4, 2 ) );
		final Interval world = world( tiles );

		final SpimData2 mixed = dataset( tiles );
		final SpimData2 unsheared = dataset( unsheared( tiles ) );
		final SpimData2 constant = dataset( constant( tiles, 1000 ) );

		assertTrue( mixed.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );
		assertTrue( ShearedViews.anySheared( views( mixed ), mixed.getSequenceDescription().getViewDescriptions() ) );
		assertFalse( ShearedViews.anySheared( views( unsheared ), unsheared.getSequenceDescription().getViewDescriptions() ) );
		assertFalse( ShearedViews.anySheared( Collections.singletonList( new ViewId( 0, 1 ) ), mixed.getSequenceDescription().getViewDescriptions() ) );

		for ( final FusionType type : TYPES )
		{
			final String what = "sheared and unsheared, " + type;

			final Result result = check( what,
					fuse( mixed, views( mixed ), type, world, 1 ), tiles,
					fuse( unsheared, views( unsheared ), type, world, 1 ), exact( type ) );

			assertTrue( result.withData > 40000 && result.atSlantedFaces > 300, what + ": " + result );

			for ( final int ds : new int[] { 1, 2, 4 } )
				assertNothingBut( what + ", downsampling " + ds, fuse( constant, views( constant ), type, world, ds ), 1000 );
		}

		// both views have data in the overlap: the average of 1000 and 3000 appears
		final SpimData2 different = dataset( constant( tiles, 1000, 3000 ) );
		assertTrue( count( fuse( different, views( different ), FusionType.AVG, world, 1 ).data, 2000 ) > 1000 );

		// a small box inside the unsheared tile, and small sigmas: the content-based fusion is slow
		final Interval inSecond = new FinalInterval( new long[] { 84, 12, 12 }, new long[] { 103, 27, 19 } );
		final double sigma1 = ContentBased.defaultContentBasedSigma1, sigma2 = ContentBased.defaultContentBasedSigma2;

		try
		{
			ContentBased.defaultContentBasedSigma1 = 2;
			ContentBased.defaultContentBasedSigma2 = 4;

			for ( final FusionType type : new FusionType[] { FusionType.AVG_CONTENT, FusionType.AVG_BLEND_CONTENT } )
			{
				final IllegalArgumentException e = assertThrows( IllegalArgumentException.class, () -> fuse( mixed, views( mixed ), type, inSecond, 1 ) );
				assertTrue( e.getMessage().contains( "sheared" ) && e.getMessage().contains( type.name() ), e.getMessage() );
				assertNotNull( ShearedViews.refusal( type ) );

				// the unsheared view alone
				final Fused second = fuse( mixed, Collections.singletonList( new ViewId( 0, 1 ) ), type, inSecond, 1 );
				assertTrue( count( second.data, 0 ) < second.data.length / 2, type + ": " + count( second.data, 0 ) + " of " + second.data.length + " pixels without data" );
			}
		}
		finally
		{
			ContentBased.defaultContentBasedSigma1 = sigma1;
			ContentBased.defaultContentBasedSigma2 = sigma2;
		}

		for ( final FusionType type : TYPES )
			assertNull( ShearedViews.refusal( type ), type.name() );
	}

	/**
	 * Intensity correction coefficients are not applied to sheared views yet: they are skipped for a sheared view (with
	 * a warning that is logged once per run) and applied to the other views.
	 */
	@Test
	public void intensityCoefficientsAreSkippedForShearedViews()
	{
		final List< TileSpec > tiles = constant( Arrays.asList( tile( 0, 0, 0, 3, 0 ), tile( 150, 0, 0 ) ), 1000 );
		final Interval world = world( tiles );
		final SpimData2 data = dataset( tiles );

		// twice the intensity, everywhere
		final Map< ViewId, Coefficients > coefficients = new HashMap<>();
		coefficients.put( new ViewId( 0, 0 ), new Coefficients( new double[][] { { 2 }, { 0 } }, 1, 1, 1 ) );
		coefficients.put( new ViewId( 0, 1 ), new Coefficients( new double[][] { { 2 }, { 0 } }, 1, 1, 1 ) );

		ShearedViews.resetWarnings();

		final Fused plain = fuse( data, views( data ), FusionType.AVG_BLEND, world, 1 );
		final Fused corrected = fuse( data, views( data ), FusionType.AVG_BLEND, world, 1, 1, null, coefficients );

		// it was logged by the fusion, and is not logged again until the next run
		assertFalse( ShearedViews.warnOnce( ShearedViews.intensityCoefficientsWarning ) );
		ShearedViews.resetWarnings();
		assertTrue( ShearedViews.warnOnce( ShearedViews.intensityCoefficientsWarning ) );
		ShearedViews.resetWarnings();

		long sheared = 0, unsheared = 0;

		for ( int i = 0; i < plain.data.length; ++i )
		{
			if ( plain.data[ i ] == 0 )
			{
				assertEquals( 0, corrected.data[ i ] );
				continue;
			}

			assertEquals( 1000, plain.data[ i ], 0.01 );

			// the two tiles do not overlap: 1000 from the sheared one, 2000 from the other
			if ( Math.abs( corrected.data[ i ] - 1000 ) < 0.01 )
				++sheared;
			else if ( Math.abs( corrected.data[ i ] - 2000 ) < 0.01 )
				++unsheared;
			else
				fail( "pixel " + i + ": " + corrected.data[ i ] );
		}

		assertTrue( sheared > 30000 && unsheared > 30000, sheared + ", " + unsheared );
	}

	/**
	 * Which views a block asks: a sheared view is not asked by blocks that only reach the padding of its canvas, and it
	 * is asked by every block that reaches its data.
	 */
	@Test
	public void blocksOutsideTheFootprintDoNotAskAShearedView()
	{
		final List< TileSpec > tiles = Collections.singletonList( tile( 0, 0, 0, 3, 0 ) );
		final SpimData2 data = dataset( tiles );
		final List< ViewId > views = views( data );
		final Map< ViewId, AffineTransform3D > registrations = registrations( data, views, 1 );
		final TileSpec tile = tiles.get( 0 );

		final Overlap overlap = BlkAffineFusion.overlap( views, registrations, data.getSequenceDescription().getViewDescriptions(), false );

		// the canvas is 109 px wide; in the last planes the data starts at x = 45, in the first ones it ends at x = 63
		final Interval inPaddingOfLastPlanes = new FinalInterval( new long[] { 2, 5, 32 }, new long[] { 20, 30, 37 } );
		final Interval inPaddingOfFirstPlanes = new FinalInterval( new long[] { 85, 5, 0 }, new long[] { 105, 30, 5 } );
		final Interval inData = new FinalInterval( new long[] { 50, 5, 15 }, new long[] { 60, 30, 20 } );

		assertTrue( overlap.getOverlappingViewIds( inPaddingOfLastPlanes ).isEmpty() );
		assertTrue( overlap.getOverlappingViewIds( inPaddingOfFirstPlanes ).isEmpty() );
		assertEquals( views, overlap.getOverlappingViewIds( inData ) );

		// from the size of the view, its canvas, all three overlap
		for ( final Interval block : Arrays.asList( inPaddingOfLastPlanes, inPaddingOfFirstPlanes, inData ) )
			assertEquals( views, LazyFusionTools.overlappingViewIds( block, views, registrations, LazyFusionTools.assembleDimensions( views, data.getSequenceDescription().getViewDescriptions() ), LazyFusionTools.defaultAffineExpansion ) );

		// all blocks of 16 x 16 x 8 px, also after the offset of a fusion interval
		final Interval world = world( tiles );
		final Overlap shifted = overlap.offset( world.minAsLongArray() );
		long asked = 0, notAsked = 0, canvasOnly = 0;

		for ( long z = world.min( 2 ); z <= world.max( 2 ); z += 8 )
			for ( long y = world.min( 1 ); y <= world.max( 1 ); y += 16 )
				for ( long x = world.min( 0 ); x <= world.max( 0 ); x += 16 )
				{
					final Interval block = new FinalInterval( new long[] { x, y, z }, new long[] { x + 15, y + 15, z + 7 } );

					// does a pixel of the block lie in the raw box of the tile (its extent)?
					boolean hasData = false;

					for ( long pz = z; pz <= z + 7 && !hasData; ++pz )
						for ( long py = y; py <= y + 15 && !hasData; ++py )
							for ( long px = x; px <= x + 15 && !hasData; ++px )
								hasData = tile.inRawBox( px, py, pz / CAL_Z );

					final boolean isAsked = !overlap.getOverlappingViewIds( block ).isEmpty();

					assertEquals( isAsked, !shifted.getOverlappingViewIds( Intervals.translate( block, -world.min( 0 ), -world.min( 1 ), -world.min( 2 ) ) ).isEmpty() );
					assertEquals( isAsked, !LazyFusionTools.viewIdsWithData( block, views, registrations, data.getSequenceDescription().getViewDescriptions(), LazyFusionTools.defaultAffineExpansion ).isEmpty() );

					if ( hasData )
						assertTrue( isAsked, "the block " + Util.printInterval( block ) + " has data of the view" );

					if ( isAsked )
						++asked;
					else
					{
						++notAsked;

						// would the canvas box have asked?
						if ( !LazyFusionTools.overlappingViewIds( block, views, registrations, LazyFusionTools.assembleDimensions( views, data.getSequenceDescription().getViewDescriptions() ), LazyFusionTools.defaultAffineExpansion ).isEmpty() )
							++canvasOnly;
					}
				}

		System.out.println( "blocks that ask the sheared view: " + asked + ", that do not: " + notAsked + " (" + canvasOnly + " of them lie in the box of its canvas)" );

		assertTrue( asked > 20 && canvasOnly > 10, asked + ", " + canvasOnly );

		// a fusion interval in the padding: no view is opened, the result is an image without data
		final Fused nothing = fuse( data, views, FusionType.AVG_BLEND, inPaddingOfLastPlanes, 1 );
		assertEquals( nothing.data.length, count( nothing.data, 0 ) );
		assertEquals( 0, overlap.filter( inPaddingOfLastPlanes ).numViews() );
		assertEquals( 1, overlap.filter( inData ).numViews() );
	}

	/**
	 * A fusion interval that no view overlaps gives an image without data (it threw an IndexOutOfBoundsException).
	 */
	@Test
	public void noViewOverlapsTheFusionInterval()
	{
		final List< TileSpec > tiles = unsheared( sideBySide( 3, 0 ) );
		final SpimData2 data = dataset( tiles );
		final List< ViewId > views = views( data );
		final Interval farAway = new FinalInterval( new long[] { 1000, 1000, 1000 }, new long[] { 1063, 1039, 1015 } );

		for ( final FusionType type : FusionType.values() )
		{
			final Fused fused = fuse( data, views, type, farAway, 1 );
			assertEquals( fused.data.length, count( fused.data, 0 ), type.name() );
		}

		// with a converter and another type
		final BlockSupplier< UnsignedShortType > blocks = BlkAffineFusion.init(
				( i, o ) -> o.set( Math.round( i.get() ) ),
				data.getSequenceDescription().getImgLoader(),
				views,
				registrations( data, views, 1 ),
				data.getSequenceDescription().getViewDescriptions(),
				FusionType.AVG_BLEND,
				Double.NaN,
				1,
				null,
				farAway,
				new UnsignedShortType(),
				new int[] { 64, 64, 64 } );

		final short[] pixels = new short[ Util.safeInt( Intervals.numElements( farAway ) ) ];
		Arrays.fill( pixels, ( short ) 7 );
		blocks.copy( new FinalInterval( farAway.dimensionsAsLongArray() ), pixels );

		for ( final short p : pixels )
			assertEquals( 0, p );

		// the same with no views at all
		final Fused none = fuse( data, new ArrayList<>(), FusionType.AVG_BLEND, farAway, 1 );
		assertEquals( none.data.length, count( none.data, 0 ) );
	}

	/**
	 * Views that are not sheared: every fusion type that existed before gives, bit for bit, what the code before the
	 * change gave ({@link BlkAffineFusionBefore}), on tiles with a pyramid (full resolution and downsampled, linear and
	 * nearest neighbor interpolation, a custom fusion order) and on simulated views with rotations. The content-based
	 * types are slow (two Gaussian blurs around every block of every view), they are compared on a small box of the
	 * tiles, with sigmas of 2 and 4 px instead of 20 and 40 px.
	 */
	@Test
	public void unshearedViewsFuseAsBefore()
	{
		// tiles on N5 with a pyramid; three tiles, so that a block can be asked by a part of the views
		final List< TileSpec > tiles = new ArrayList<>( unsheared( sideBySide( 3, 0 ) ) );
		tiles.add( tile( 20, 14, 6 ) );

		final SpimData2 data = dataset( tiles );
		final Interval world = world( tiles );

		// where all three tiles are
		final Interval small = new FinalInterval( new long[] { 44, 16, 20 }, new long[] { 63, 31, 27 } );

		final Map< Integer, Integer > order = new HashMap<>();
		order.put( 0, 2 );
		order.put( 1, 0 );
		order.put( 2, 1 );

		// simulated beads: three views, rotated against each other
		final SpimData2 beads = SimulateUtil.setUp();
		final List< ViewId > views = views( beads );

		for ( int i = 0; i < views.size(); ++i )
		{
			final AffineTransform3D t = new AffineTransform3D();
			t.rotate( 0, Math.toRadians( 25 * i ) );
			t.rotate( 2, Math.toRadians( 7 * i ) );
			t.translate( 9.3 * i, -4.6 * i, 3.1 * i );
			beads.getViewRegistrations().getViewRegistration( views.get( i ) ).preconcatenateTransform( new ViewTransformAffine( "test", t ) );
		}

		final Interval box = new FinalInterval( new long[] { 10, -20, -30 }, new long[] { 105, 75, 49 } );

		final double sigma1 = ContentBased.defaultContentBasedSigma1, sigma2 = ContentBased.defaultContentBasedSigma2;
		long compared = 0;

		try
		{
			ContentBased.defaultContentBasedSigma1 = 2;
			ContentBased.defaultContentBasedSigma2 = 4;

			for ( final FusionType type : TYPES_BEFORE )
			{
				if ( type == FusionType.AVG_CONTENT || type == FusionType.AVG_BLEND_CONTENT )
				{
					compared += assertAsBefore( "tiles, " + type, data, views( data ), type, 2.5, null, 1, small, 1 );
					compared += assertAsBefore( "tiles, " + type + ", downsampling 2", data, views( data ), type, Double.NaN, order, 1, downsampled( small, 2 ), 2 );
					continue;
				}

				for ( final int ds : new int[] { 1, 2, 4 } )
					for ( final int interpolation : new int[] { 1, 0 } )
						compared += assertAsBefore( "tiles, " + type + ", downsampling " + ds + ", interpolation " + interpolation,
								data, views( data ), type, Double.NaN, interpolation == 0 ? order : null, interpolation, downsampled( world, ds ), ds );

				for ( final int ds : new int[] { 1, 2 } )
					compared += assertAsBefore( "beads, " + type + ", downsampling " + ds, beads, views, type, Double.NaN, null, 1, downsampled( box, ds ), ds );
			}
		}
		finally
		{
			ContentBased.defaultContentBasedSigma1 = sigma1;
			ContentBased.defaultContentBasedSigma2 = sigma2;
		}

		// a part of the box that only one view reaches
		compared += assertAsBefore( "tiles, part", data, views( data ), FusionType.AVG_BLEND, Double.NaN, null, 1, new FinalInterval( new long[] { -4, -4, -4 }, new long[] { 30, 30, 20 } ), 1 );

		System.out.println( "unsheared views, before and after: " + compared + " pixels with data compared, all identical" );
	}

	/** @return the number of pixels with data */
	static long assertAsBefore(
			final String what,
			final SpimData2 data,
			final List< ViewId > views,
			final FusionType type,
			final double anisotropyFactor,
			final Map< Integer, Integer > fusionOrder,
			final int interpolation,
			final Interval box,
			final int ds )
	{
		final BlockSupplier< FloatType > after = BlkAffineFusion.initWithIntensityCoefficients(
				null, data.getSequenceDescription().getImgLoader(), views, registrations( data, views, ds ), data.getSequenceDescription().getViewDescriptions(),
				type, anisotropyFactor, fusionOrder, interpolation, null, box, new FloatType(), new int[] { 64, 64, 64 } );

		final BlockSupplier< FloatType > before = BlkAffineFusionBefore.init(
				null, data.getSequenceDescription().getImgLoader(), views, registrations( data, views, ds ), data.getSequenceDescription().getViewDescriptions(),
				type, anisotropyFactor, fusionOrder, interpolation, null, box, new FloatType(), new int[] { 64, 64, 64 } );

		final float[] a = copy( after, box );
		final float[] b = copy( before, box );

		// bit for bit (Arrays.equals compares the bits of the floats)
		if ( !Arrays.equals( a, b ) )
			for ( int i = 0; i < a.length; ++i )
				if ( Float.floatToIntBits( a[ i ] ) != Float.floatToIntBits( b[ i ] ) )
					fail( what + ": pixel " + i + " is " + a[ i ] + ", before it was " + b[ i ] );

		final long withData = a.length - count( a, 0 );
		assertTrue( withData > 0, what + ": no pixel has data" );

		return withData;
	}

	/**
	 * The dialog of the fusion (run as a macro runs it; skipped without a display): the new fusion type is its last
	 * entry and the texts of the others are unchanged; for sheared views "deepest inside" is preselected, closest pixel
	 * wins is allowed, the content-based types are refused; what is chosen for sheared views does not change what is
	 * preselected for other datasets.
	 */
	@Test
	public void fusionDialog() throws Exception
	{
		assertEquals( FusionType.values().length, FusionGUI.fusionTypes.length );
		assertEquals( FusionGUI.fusionTypes.length - 1, FusionType.DEEPEST_INSIDE_WINS.ordinal() );
		assertEquals( "Pixel Deepest Inside Its View Wins (sheared views)", FusionGUI.fusionTypes[ FusionType.DEEPEST_INSIDE_WINS.ordinal() ] );
		assertArrayEquals(
				new String[] { "Avg", "Avg, Blending", "Avg, Content Based", "Avg, Blending & Content Based", "Max intensity", "First Tile Wins (lowest ViewSetupId)",
						"Last Tile Wins (highest ViewSetupId)", "Pixel Closest To Its Tile Center Wins" },
				Arrays.copyOf( FusionGUI.fusionTypes, 8 ) );

		assumeFalse( GraphicsEnvironment.isHeadless() );

		final SpimData2 sheared = dataset( sideBySide( 3, 0 ) );
		final SpimData2 unsheared = dataset( unsheared( sideBySide( 3, 0 ) ) );

		final int fusionType = FusionGUI.defaultFusionType, fusionTypeSheared = FusionGUI.defaultFusionTypeSheared, bb = FusionGUI.defaultBB, pixelType = FusionGUI.defaultPixelType;
		final int interpolation = FusionGUI.defaultInterpolation, splitting = FusionGUI.defaultSplittingType, export = FusionGUI.defaultImgExportAlgorithm;
		final double downsampling = FusionGUI.defaultDownsampling;
		final boolean anisotropy = FusionGUI.defaultPreserveAnisotropy;

		try
		{
			FusionGUI.defaultFusionType = FusionType.AVG_BLEND.ordinal();
			FusionGUI.defaultFusionTypeSheared = FusionType.DEEPEST_INSIDE_WINS.ordinal();

			final String options = "pixel_type=[32-bit floating point]";

			// a macro that says nothing about the fusion type gets what the dialog preselects
			assertEquals( FusionType.DEEPEST_INSIDE_WINS, dialogByMacro( options, sheared ).getFusionType() );
			assertEquals( FusionType.AVG_BLEND, dialogByMacro( options, unsheared ).getFusionType() );

			// the text of the new entry, as the recorder writes it
			assertEquals( FusionType.DEEPEST_INSIDE_WINS, dialogByMacro( options + " fusion_type=[Pixel Deepest Inside Its View Wins (sheared views)]", unsheared ).getFusionType() );
			assertEquals( FusionType.DEEPEST_INSIDE_WINS.ordinal(), FusionGUI.defaultFusionType );
			FusionGUI.defaultFusionType = FusionType.AVG_BLEND.ordinal();

			// closest pixel wins is allowed for sheared views (with a warning), and is then what is preselected for them, and only for them
			ShearedViews.resetWarnings();
			assertEquals( FusionType.CLOSEST_PIXEL_WINS, dialogByMacro( options + " fusion_type=[Pixel Closest To Its Tile Center Wins]", sheared ).getFusionType() );
			assertFalse( ShearedViews.warnOnce( ShearedViews.closestPixelWinsWarning ), "the warning was logged by the dialog" );
			assertEquals( FusionType.CLOSEST_PIXEL_WINS, dialogByMacro( options, sheared ).getFusionType() );
			assertEquals( FusionType.AVG_BLEND, dialogByMacro( options, unsheared ).getFusionType() );

			// the content-based types are refused for sheared views
			assertNull( dialogByMacro( options + " fusion_type=[Avg, Content Based]", sheared ) );
			assertNull( dialogByMacro( options + " fusion_type=[Avg, Blending & Content Based]", sheared ) );
			assertEquals( FusionType.AVG_CONTENT, dialogByMacro( options + " fusion_type=[Avg, Content Based]", unsheared ).getFusionType() );
		}
		finally
		{
			FusionGUI.defaultFusionType = fusionType;
			FusionGUI.defaultFusionTypeSheared = fusionTypeSheared;
			FusionGUI.defaultBB = bb;
			FusionGUI.defaultPixelType = pixelType;
			FusionGUI.defaultInterpolation = interpolation;
			FusionGUI.defaultSplittingType = splitting;
			FusionGUI.defaultImgExportAlgorithm = export;
			FusionGUI.defaultDownsampling = downsampling;
			FusionGUI.defaultPreserveAnisotropy = anisotropy;
			ShearedViews.resetWarnings();
		}
	}

	/**
	 * runs the dialog of the fusion as a macro does: ImageJ hands the options to threads named "Run$_..." and shows nothing
	 *
	 * @return the dialog with what was chosen, or null if it returned false
	 */
	static FusionGUI dialogByMacro( final String options, final SpimData2 data ) throws Exception
	{
		final FusionGUI[] result = new FusionGUI[ 1 ];
		final Throwable[] failure = new Throwable[ 1 ];

		final Thread thread = new Thread( () -> {
			try
			{
				Macro.setOptions( options );

				final FusionGUI gui = new FusionGUI( data, views( data ) );

				if ( gui.queryDetails() )
					result[ 0 ] = gui;
			}
			catch ( final Throwable t )
			{
				failure[ 0 ] = t;
			}
			finally
			{
				Macro.setOptions( null );
			}
		}, "Run$_fusion" );

		thread.start();
		thread.join();

		if ( failure[ 0 ] != null )
			throw new AssertionError( "the dialog failed for '" + options + "'", failure[ 0 ] );

		return result[ 0 ];
	}
}
