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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.N5FSReader;
import org.janelia.saalfeldlab.n5.N5FSWriter;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.RawCompression;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import bdv.img.n5.N5ImageLoader;
import ij.Macro;
import mpicbg.models.AffineModel1D;
import mpicbg.models.Model;
import mpicbg.models.PointMatch;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.MultiResolutionSetupImgLoader;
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
import net.imglib2.RealInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.basictypeaccess.array.ShortArray;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Cast;
import net.imglib2.util.Intervals;
import net.imglib2.util.Util;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.plugin.Intensity_Adjustment;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.fusion.blk.BlkAffineFusion;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrectionPipeline.Method;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrectionPipeline.Parameters;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrectionPipeline.RegularizationModel;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrectionPipeline.Threshold;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityCorrectionPipeline.TransformationModel;
import net.preibisch.mvrecon.process.fusion.intensity.IntensityMatcher.CoefficientMatch;
import net.preibisch.mvrecon.process.fusion.intensity.mpicbg.FlattenedMatches;
import util.URITools;

/**
 * The intensity correction of sheared (stage-scanned) views: matching ({@link IntensityMatcher}, {@link TileInfo}),
 * thresholds, bleaching ({@link Bleaching}) and the lookup of the coefficients in the fusion and the previews
 * ({@link TransformCoefficients}, {@link FastLinearIntensityMap}); and that nothing changed for views that are not
 * sheared ({@link IntensityMatcherBefore}).
 * <p>
 * <b>The data.</b> A ground truth is a function of the "deskewed" coordinates (x, y in pixels, z in planes): a
 * gradient with Gaussian blobs, nowhere 0. A tile has an offset in the ground truth, a gain (per half of its raw
 * stack along x) and an offset of its intensities; raw pixel (x, y, z) of a tile with the shear (sx, sy) holds
 * {@code gain * truth( offset + (x + sx z, y + sy z, z) ) + add}. The same stacks are written as N5 (with the levels
 * (1,1,1), (2,2,1), (4,4,1)) and served as one of three datasets:
 * <ul>
 * <li><b>sheared</b>: the shear is on the view setups, the image loader is the {@link ShearViewerImgLoader} (the image
 * of a view is the canvas, padded with zeros), the registration is translation x calibration with the leftover;</li>
 * <li><b>affine</b>: the <em>same raw stacks</em> as ordinary views, without a shear on their view setups, whose
 * registration contains the whole shear. Every raw pixel is at the same position in the world as in the sheared
 * dataset, so this is the sheared dataset written as a dataset that is not sheared: its images are its footprints, it
 * has no padding. (What it gets wrong is the interpolation between planes, which no test here uses: where the two
 * are compared, the voxels that are sampled lie on the planes.)</li>
 * <li><b>plain</b>: tiles without a shear, registered by translations: boxes along the world axes.</li>
 * </ul>
 */
public class TestShearedIntensity
{
	@TempDir
	Path tempDir;

	/** the pyramid of every stack */
	static final double[][] FACTORS = new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 } };

	/** the size of the raw stack of a tile */
	static final long[] RAW = new long[] { 72, 48, 20 };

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
	 * The ground truth at a position in deskewed coordinates (x, y in pixels, z in planes): 800 + a gradient + one
	 * Gaussian blob (sigma 3 px, 1.5 planes) per cell of 14 x 14 px x 7 planes. Above 500 for x, y &gt; -100.
	 */
	static double truth( final double x, final double y, final double z )
	{
		double v = 800 + 2 * x + 1.5 * y + 10 * z;

		final long cx = ( long ) Math.floor( x / 14 );
		final long cy = ( long ) Math.floor( y / 14 );
		final long cz = ( long ) Math.floor( z / 7 );

		for ( long iz = cz - 1; iz <= cz + 1; ++iz )
			for ( long iy = cy - 1; iy <= cy + 1; ++iy )
				for ( long ix = cx - 1; ix <= cx + 1; ++ix )
				{
					final double bx = ( ix + 0.2 + 0.6 * unit( ix, iy, iz, 0 ) ) * 14;
					final double by = ( iy + 0.2 + 0.6 * unit( ix, iy, iz, 1 ) ) * 14;
					final double bz = ( iz + 0.2 + 0.6 * unit( ix, iy, iz, 2 ) ) * 7;
					final double a = 500 + 900 * unit( ix, iy, iz, 3 );

					v += a * Math.exp( -( ( x - bx ) * ( x - bx ) + ( y - by ) * ( y - by ) ) / ( 2 * 3.0 * 3.0 ) - ( z - bz ) * ( z - bz ) / ( 2 * 1.5 * 1.5 ) );
				}

		return v;
	}

	/** rounding half away from zero, as the integer shear is rounded (written out here, not taken from the code) */
	static long roundShear( final double shear )
	{
		return ( long ) ( Math.signum( shear ) * Math.floor( Math.abs( shear ) + 0.5 ) );
	}

	/**
	 * One tile: where its raw stack lies in the ground truth and what it does to the intensities.
	 */
	static class TileSpec
	{
		/** where raw pixel (0, 0, 0) lies in the ground truth: x, y in pixels, z in planes */
		final long[] offset;

		/** the size of the raw stack */
		final long[] size;

		/** the gain of the raw pixels with x &lt; size / 2 and of those with x &gt;= size / 2 */
		final double gainLeft, gainRight;

		/** what is added to the intensities */
		final double add;

		TileSpec( final long[] offset, final long[] size, final double gainLeft, final double gainRight, final double add )
		{
			this.offset = offset.clone();
			this.size = size.clone();
			this.gainLeft = gainLeft;
			this.gainRight = gainRight;
			this.add = add;
		}

		double gain( final long x )
		{
			return x < size[ 0 ] / 2 ? gainLeft : gainRight;
		}

		/** the value of a raw pixel of the tile with the shear (sx, sy) */
		int value( final long x, final long y, final long z, final double sx, final double sy )
		{
			return ( int ) Math.round( gain( x ) * truth( offset[ 0 ] + x + sx * z, offset[ 1 ] + y + sy * z, offset[ 2 ] + z ) + add );
		}

		/** the position of the raw stack (continuous: pixel centres are whole numbers) that lies at a position of the world */
		double[] raw( final double[] world, final double sx, final double sy, final double calZ )
		{
			final double z = world[ 2 ] / calZ - offset[ 2 ];

			return new double[] { world[ 0 ] - offset[ 0 ] - sx * z, world[ 1 ] - offset[ 1 ] - sy * z, z };
		}

		/** whether a position of the raw stack lies in the footprint: the raw box from -0.5 to max + 0.5 (whole pixels) */
		boolean inFootprint( final double[] raw )
		{
			for ( int d = 0; d < 3; ++d )
				if ( raw[ d ] < -0.5 || raw[ d ] >= size[ d ] - 0.5 )
					return false;

			return true;
		}
	}

	static TileSpec tile( final long x, final long y, final long z, final double gain, final double add )
	{
		return new TileSpec( new long[] { x, y, z }, RAW, gain, gain, add );
	}

	/** three tiles that overlap each other, with the gains 1, 1.3 and 0.8 */
	static List< TileSpec > threeTiles()
	{
		return Arrays.asList( tile( 0, 0, 0, 1.0, 0 ), tile( 44, 6, 2, 1.3, 0 ), tile( 18, 28, 5, 0.8, 0 ) );
	}

	enum Kind { SHEARED, AFFINE, PLAIN }

	// ------------------------------------------------------------------------------------------------------------
	// datasets
	// ------------------------------------------------------------------------------------------------------------

	/** writes the stack of a tile with its pyramid (2 x 2 pixels averaged per level) as a view setup in BigDataViewer's N5 layout */
	static void write( final N5Writer n5, final int setup, final TileSpec tile, final double sx, final double sy )
	{
		n5.createGroup( "setup" + setup );
		n5.setAttribute( "setup" + setup, "downsamplingFactors", FACTORS );
		n5.setAttribute( "setup" + setup, "dataType", DataType.UINT16 );

		ArrayImg< UnsignedShortType, ShortArray > img = ArrayImgs.unsignedShorts( tile.size );
		final Cursor< UnsignedShortType > c = img.localizingCursor();

		while ( c.hasNext() )
		{
			c.fwd();
			c.get().set( tile.value( c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ), sx, sy ) );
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
	 * (1, 1, calZ). See the description of the class for the three kinds; a plain dataset has no shear.
	 */
	static SpimData2 dataset( final Path dir, final List< TileSpec > tiles, final double[] shear, final double calZ, final Kind kind )
	{
		try
		{
			Files.createDirectories( dir );
		}
		catch ( final IOException e )
		{
			throw new RuntimeException( e );
		}

		final double sx = kind == Kind.PLAIN ? 0 : shear[ 0 ];
		final double sy = kind == Kind.PLAIN ? 0 : shear[ 1 ];

		final File n5File = dir.resolve( "dataset.n5" ).toFile();
		final N5Writer n5 = URITools.instantiateN5Writer( StorageFormat.N5, n5File.toURI() );

		for ( int s = 0; s < tiles.size(); ++s )
			write( n5, s, tiles.get( s ), sx, sy );

		n5.close();

		final VoxelDimensions voxelSize = new FinalVoxelDimensions( "um", 1, 1, calZ );
		final ArrayList< ViewSetup > setups = new ArrayList<>();

		for ( int s = 0; s < tiles.size(); ++s )
		{
			final TileSpec tile = tiles.get( s );
			final ViewSetup setup = new ViewSetup( s, "setup " + s, new FinalDimensions( tile.size ), voxelSize, new Tile( s ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) );

			if ( kind == Kind.SHEARED )
			{
				final Shear sh = Shear.assign( setups, setup, sx, sy, tile.size );
				setup.setSize( new FinalDimensions( sh.geometry().level0().canvasSize() ) );
			}

			setups.add( setup );
		}

		final SequenceDescription seq = new SequenceDescription( new TimePoints( Collections.singletonList( new TimePoint( 0 ) ) ), setups );
		final N5ImageLoader n5Loader = new N5ImageLoader( n5File.toURI(), seq );
		seq.setImgLoader( kind == Kind.SHEARED ? new ShearViewerImgLoader( n5Loader, seq ) : n5Loader );

		final ArrayList< ViewRegistration > registrations = new ArrayList<>();

		for ( int s = 0; s < tiles.size(); ++s )
		{
			final TileSpec tile = tiles.get( s );

			// raw pixel (x, y, z) lies at (x + sx z, y + sy z, calZ z) + translation in all three kinds
			final AffineTransform3D calibration;

			if ( kind == Kind.SHEARED )
				calibration = ShearGeometry.of( setups.get( s ) ).calibration( 1, 1, calZ );
			else
			{
				calibration = new AffineTransform3D();
				calibration.set(
						1, 0, sx, 0,
						0, 1, sy, 0,
						0, 0, calZ, 0 );
			}

			final AffineTransform3D translation = new AffineTransform3D();
			translation.setTranslation( tile.offset[ 0 ], tile.offset[ 1 ], tile.offset[ 2 ] * calZ );

			final ViewRegistration r = new ViewRegistration( 0, s );
			r.preconcatenateTransform( new ViewTransformAffine( "calibration", calibration ) );
			r.preconcatenateTransform( new ViewTransformAffine( "translation", translation ) );
			r.updateModel();
			registrations.add( r );
		}

		return new SpimData2( dir.toUri(), seq, new ViewRegistrations( registrations ), new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
	}

	private int numDatasets = 0;

	SpimData2 dataset( final List< TileSpec > tiles, final double[] shear, final double calZ, final Kind kind )
	{
		return dataset( tempDir.resolve( "dataset" + ( numDatasets++ ) ), tiles, shear, calZ, kind );
	}

	static List< ViewId > views( final SpimData2 data )
	{
		final List< ViewId > views = new ArrayList<>( data.getSequenceDescription().getViewDescriptions().keySet() );
		Collections.sort( views );
		return views;
	}

	static AffineTransform3D model( final SpimData2 data, final ViewId view )
	{
		final ViewRegistration r = data.getViewRegistrations().getViewRegistration( view );
		r.updateModel();
		return r.getModel().copy();
	}

	static Map< ViewId, AffineTransform3D > models( final SpimData2 data )
	{
		final Map< ViewId, AffineTransform3D > models = new HashMap<>();
		views( data ).forEach( v -> models.put( v, model( data, v ) ) );
		return models;
	}

	// ------------------------------------------------------------------------------------------------------------
	// matching
	// ------------------------------------------------------------------------------------------------------------

	/** matching parameters for these tiles: a few hundred voxels are enough for a pair of coefficient regions */
	static Parameters parameters( final Method method, final double renderScale, final int... numCoefficients )
	{
		final Parameters p = new Parameters();
		p.method = method;
		p.renderScale = renderScale;
		p.numCoefficients = numCoefficients;
		p.threshold = Threshold.FIXED;
		p.minIntensity = 1;
		p.minNumCandidates = 100;
		p.model = TransformationModel.SCALE;
		p.regularization1 = RegularizationModel.NONE;
		p.regularization2 = RegularizationModel.NONE;
		p.numBins = 50;
		return p;
	}

	/** the pairs of views of the pipeline, matched one after the other in their order */
	static List< ViewPairCoefficientMatches > match( final SpimData2 data, final Parameters p )
	{
		final List< ViewId > views = views( data );
		final Map< ViewId, RealInterval > bounds = IntensityCorrectionPipeline.bounds( data, views );
		final Map< ViewId, double[][] > footprints = IntensityCorrectionPipeline.footprints( data, views );
		final Map< ViewId, List< ViewId > > bleachers = IntensityCorrectionPipeline.bleachers( views, bounds, footprints, p.bleachFactor );

		final List< ViewPairCoefficientMatches > matches = new ArrayList<>();

		for ( final ViewId[] pair : IntensityCorrectionPipeline.overlappingPairs( views, bounds, footprints ) )
			matches.add( IntensityCorrectionPipeline.matchPair( data, pair[ 0 ], pair[ 1 ], null, bleachers, p ) );

		return matches;
	}

	/** @return the number of voxels that were matched */
	static long numVoxels( final List< ViewPairCoefficientMatches > matches )
	{
		long n = 0;

		for ( final ViewPairCoefficientMatches m : matches )
			for ( final CoefficientMatch c : m.coefficientMatches() )
				n += c.numVoxels();

		return n;
	}

	/** only the pairs of coefficient regions that share voxels */
	static List< CoefficientMatch > withVoxels( final List< CoefficientMatch > matches )
	{
		final List< CoefficientMatch > with = new ArrayList<>();

		for ( final CoefficientMatch c : matches )
			if ( c.numVoxels() > 0 )
				with.add( c );

		return with;
	}

	/**
	 * Asserts that two lists of matched pairs of views are the same: the same pairs of coefficient regions with the
	 * same number of voxels and the same matches.
	 *
	 * @param tolerance - of the matched intensities, relative; 0 = they have to be the same bit for bit
	 * @param emptyToo - whether the pairs of regions without voxels have to be the same as well
	 * @return the largest relative difference of two matched intensities
	 */
	static double assertSameMatches( final String what, final List< ViewPairCoefficientMatches > expected, final List< ViewPairCoefficientMatches > actual, final double tolerance, final boolean emptyToo )
	{
		assertEquals( expected.size(), actual.size(), what + ": pairs of views" );

		double largest = 0;

		for ( int i = 0; i < expected.size(); ++i )
		{
			final ViewPairCoefficientMatches e = expected.get( i ), a = actual.get( i );
			final String pair = what + ", views " + e.view1().getViewSetupId() + " and " + e.view2().getViewSetupId();

			assertEquals( e.view1(), a.view1(), pair );
			assertEquals( e.view2(), a.view2(), pair );

			final List< CoefficientMatch > ce = emptyToo ? e.coefficientMatches() : withVoxels( e.coefficientMatches() );
			final List< CoefficientMatch > ca = emptyToo ? a.coefficientMatches() : withVoxels( a.coefficientMatches() );

			assertEquals( ce.size(), ca.size(), pair + ": pairs of coefficient regions" );

			for ( int j = 0; j < ce.size(); ++j )
			{
				final CoefficientMatch me = ce.get( j ), ma = ca.get( j );
				final String regions = pair + ", regions " + me.coeff1() + " and " + me.coeff2();

				assertEquals( me.coeff1(), ma.coeff1(), regions );
				assertEquals( me.coeff2(), ma.coeff2(), regions );
				assertEquals( me.numVoxels(), ma.numVoxels(), regions + ": voxels" );
				assertEquals( me.matches().size(), ma.matches().size(), regions + ": matches" );

				final Iterator< PointMatch > ie = me.matches().iterator(), ia = ma.matches().iterator();

				while ( ie.hasNext() )
				{
					final PointMatch pe = ie.next(), pa = ia.next();
					final double[] ve = new double[] { pe.getP1().getL()[ 0 ], pe.getP2().getL()[ 0 ], pe.getWeight() };
					final double[] va = new double[] { pa.getP1().getL()[ 0 ], pa.getP2().getL()[ 0 ], pa.getWeight() };

					for ( int k = 0; k < 3; ++k )
					{
						if ( tolerance == 0 )
							assertEquals( Double.doubleToLongBits( ve[ k ] ), Double.doubleToLongBits( va[ k ] ), regions + ": " + ve[ k ] + " and " + va[ k ] );
						else
							assertEquals( ve[ k ], va[ k ], tolerance * Math.abs( ve[ k ] ), regions );

						largest = Math.max( largest, Math.abs( ve[ k ] - va[ k ] ) / Math.max( 1e-300, Math.abs( ve[ k ] ) ) );
					}
				}
			}
		}

		return largest;
	}

	/** keeps what a matcher hands to its filter: the intensities of the voxels of each pair of coefficient regions */
	static class Recorder implements IntensityMatchingFilter
	{
		final List< double[] > p = new ArrayList<>(), q = new ArrayList<>();
		final List< Integer > capacity = new ArrayList<>();

		@Override
		public Model< ? > model()
		{
			return new AffineModel1D();
		}

		@Override
		public void filter( final FlattenedMatches candidates, final Collection< PointMatch > reducedMatches )
		{
			reducedMatches.clear();
			p.add( Arrays.copyOf( candidates.p()[ 0 ], candidates.size() ) );
			q.add( Arrays.copyOf( candidates.q()[ 0 ], candidates.size() ) );
			capacity.add( candidates.capacity() );
		}

		long numVoxels()
		{
			long n = 0;

			for ( final double[] v : p )
				n += v.length;

			return n;
		}

		long numZeros()
		{
			long n = 0;

			for ( int i = 0; i < p.size(); ++i )
				for ( int j = 0; j < p.get( i ).length; ++j )
					if ( p.get( i )[ j ] == 0 || q.get( i )[ j ] == 0 )
						++n;

			return n;
		}
	}

	// ------------------------------------------------------------------------------------------------------------
	// tests
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * A sheared dataset is matched exactly as the same raw stacks are when they are ordinary views whose registrations
	 * contain the shear (the "affine" dataset, which has no padding): the same pairs of views, the same pairs of
	 * coefficient regions with the same numbers of voxels, the same matches; and the same thresholds, backgrounds and
	 * foreground medians. The voxels that are sampled lie on the planes of the stacks (render scale 1 with the z voxel
	 * size 1, render scale 0.5 with the z voxel size 2, for which the level (2,2,1) is read), where both datasets sample
	 * the same raw pixels.
	 * <p>
	 * It follows that the coefficient regions of a sheared view lie over its raw stack, that nothing of the padding is
	 * matched, and that the statistics of a view are those of its raw pixels. That the padding matters is shown by
	 * what the statistics of the canvas are (and, for the matching, in {@link #noPaddingIsMatchedBetweenPlanes()}).
	 */
	@Test
	public void shearedViewsAreMatchedAsTheSameStacksWithoutPadding()
	{
		final double[][] shears = new double[][] { { 3, 0 }, { 2.37, 0 }, { -2.37, 1 } };

		// { render scale, z voxel size }
		final double[][] scales = new double[][] { { 1.0, 1.0 }, { 0.5, 2.0 } };

		for ( final double[] shear : shears )
		for ( final double[] scale : scales )
		{
			final double renderScale = scale[ 0 ];
			final double calZ = scale[ 1 ];
			final String what = "shear " + Arrays.toString( shear ) + ", render scale " + renderScale + ", z voxel size " + calZ;

			final SpimData2 sheared = dataset( threeTiles(), shear, calZ, Kind.SHEARED );
			final SpimData2 affine = dataset( threeTiles(), shear, calZ, Kind.AFFINE );
			final List< ViewId > views = views( sheared );

			// the pairs of views: all three overlap
			final List< ViewId[] > pairs = IntensityCorrectionPipeline.overlappingPairs(
					views, IntensityCorrectionPipeline.bounds( sheared, views ), IntensityCorrectionPipeline.footprints( sheared, views ) );
			assertEquals( 3, pairs.size(), what );

			// the bounds of a sheared view are those of its raw stack in the world, as for the affine dataset
			for ( final ViewId v : views )
			{
				final RealInterval bs = IntensityCorrection.getBounds( sheared, v ), ba = IntensityCorrection.getBounds( affine, v );

				for ( int d = 0; d < 3; ++d )
				{
					assertEquals( ba.realMin( d ), bs.realMin( d ), 1e-9, what );
					assertEquals( ba.realMax( d ), bs.realMax( d ), 1e-9, what );
				}
			}

			for ( final Method method : new Method[] { Method.MEDIAN, Method.HISTOGRAM } )
				for ( final double bleachFactor : new double[] { 0, 0.1 } )
				{
					final Parameters p = parameters( method, renderScale, 2, 2, 2 );
					p.bleachFactor = bleachFactor;

					final List< ViewPairCoefficientMatches > ms = match( sheared, p );
					final List< ViewPairCoefficientMatches > ma = match( affine, p );

					final String run = what + ", " + method + ", bleach factor " + bleachFactor;
					final double largest = assertSameMatches( run, ma, ms, 1e-12, true );

					final long n = numVoxels( ms );
					assertTrue( n > 40000 * renderScale * renderScale * renderScale, run + ": " + n + " voxels" );

					System.out.println( run + ": " + n + " voxels in " + ms.stream().mapToInt( m -> withVoxels( m.coefficientMatches() ).size() ).sum()
							+ " pairs of coefficient regions, the same as for the raw stacks as ordinary views (largest relative difference of a match " + largest + ")" );
				}

			// thresholds, backgrounds, foreground medians: those of the raw pixels
			for ( final Threshold threshold : new Threshold[] { Threshold.LI, Threshold.OTSU } )
				for ( final ViewId v : views )
				{
					final Parameters p = parameters( Method.MEDIAN, renderScale, 2, 2, 2 );
					p.threshold = threshold;

					final double[] ls = IntensityCorrectionPipeline.viewLevels( sheared, v, p );
					final double[] la = IntensityCorrectionPipeline.viewLevels( affine, v, p );
					final double[] loader = IntensityCorrectionPipeline.viewLevels( sheared.getSequenceDescription().getImgLoader(), v, p );

					assertArrayEquals( la, ls, 0.0, what + ", " + threshold + ", view " + v.getViewSetupId() );
					assertArrayEquals( la, loader, 0.0, what + ", " + threshold + ", view " + v.getViewSetupId() + " (from the image loader)" );

					// the canvas, with its padding, has other levels: its background is the padding
					final RandomAccessibleInterval< UnsignedShortType > canvas = Cast.unchecked( sheared.getSequenceDescription().getImgLoader().getSetupImgLoader( v.getViewSetupId() ).getImage( 0 ) );
					final double canvasThreshold = AutoThreshold.compute( threshold == Threshold.LI ? AutoThreshold.Method.LI : AutoThreshold.Method.OTSU, canvas );

					assertEquals( 0, IntensityThresholds.percentile( canvas, IntensityThresholds.BACKGROUND_PERCENTILE ), what );
					assertTrue( ls[ 1 ] > 500, what + ": background " + ls[ 1 ] );
					assertTrue( Math.abs( canvasThreshold - ls[ 0 ] ) > 50, what + ", " + threshold + ": threshold " + ls[ 0 ] + ", of the canvas " + canvasThreshold );
				}
		}
	}

	/**
	 * Whether the pixel of the canvas of a sheared tile (level 0) that is closest to a position of the world holds a raw
	 * pixel: it is the pixel that a nearest-neighbour lookup samples there. Computed from the definition of the canvas
	 * (plane z of the raw stack shifted by {@code n z} whole pixels, n = the rounded shear, plus an offset that makes a
	 * negative shift start at 0), not with the code under test.
	 */
	static boolean closestPixelIsData( final TileSpec tile, final double[] world, final double sx, final double sy, final double calZ )
	{
		final long nx = roundShear( sx ), ny = roundShear( sy );
		final long offsetX = nx < 0 ? -nx * ( tile.size[ 2 ] - 1 ) : 0;
		final long offsetY = ny < 0 ? -ny * ( tile.size[ 2 ] - 1 ) : 0;

		// the position in the canvas: the raw position, shifted like its plane (continuous in z)
		final double[] raw = tile.raw( world, sx, sy, calZ );
		final long z = Math.round( raw[ 2 ] );
		final long x = Math.round( raw[ 0 ] + nx * raw[ 2 ] + offsetX );
		final long y = Math.round( raw[ 1 ] + ny * raw[ 2 ] + offsetY );

		if ( z < 0 || z >= tile.size[ 2 ] )
			return false;

		// the raw pixel that this pixel of the canvas holds, if any
		final long rx = x - nx * z - offsetX;
		final long ry = y - ny * z - offsetY;

		return rx >= 0 && rx < tile.size[ 0 ] && ry >= 0 && ry < tile.size[ 1 ];
	}

	/** a box of whole world positions around all tiles */
	static Interval worldBox( final List< TileSpec > tiles, final double[] shear, final double calZ )
	{
		final long[] min = new long[] { Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE };
		final long[] max = new long[] { Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE };

		for ( final TileSpec tile : tiles )
			for ( int corner = 0; corner < 8; ++corner )
			{
				final double z = ( corner & 4 ) == 0 ? 0 : tile.size[ 2 ] - 1;
				final double[] p = new double[] {
						tile.offset[ 0 ] + ( ( corner & 1 ) == 0 ? 0 : tile.size[ 0 ] - 1 ) + shear[ 0 ] * z,
						tile.offset[ 1 ] + ( ( corner & 2 ) == 0 ? 0 : tile.size[ 1 ] - 1 ) + shear[ 1 ] * z,
						( tile.offset[ 2 ] + z ) * calZ };

				for ( int d = 0; d < 3; ++d )
				{
					min[ d ] = Math.min( min[ d ], ( long ) Math.floor( p[ d ] ) - 3 );
					max[ d ] = Math.max( max[ d ], ( long ) Math.ceil( p[ d ] ) + 3 );
				}
			}

		return new FinalInterval( min, max );
	}

	/**
	 * Only valid voxels are matched: where the voxels that are sampled lie between the planes of sheared stacks (z voxel
	 * size 2.5), the pixel of the canvas that is closest to a voxel inside the footprint of a view can be padding (the
	 * footprint is a staircase on the pixel grid). No such voxel is matched: without any threshold, no matched intensity
	 * is 0, and the number of matched voxels is the number of voxels of the render grid that lie in the footprints of
	 * both views and whose closest pixels hold data in both, counted here from the definition. Before, the matcher
	 * matched the padding of these canvases.
	 */
	@Test
	public void noPaddingIsMatchedBetweenPlanes()
	{
		final double calZ = 2.5;

		for ( final double[] shear : new double[][] { { 3, 0 }, { -2.37, 1 } } )
		{
			final String what = "shear " + Arrays.toString( shear );
			final List< TileSpec > tiles = threeTiles();
			final SpimData2 sheared = dataset( tiles, shear, calZ, Kind.SHEARED );
			final List< ViewId > views = views( sheared );
			final Interval box = worldBox( tiles, shear, calZ );

			long matched = 0, inFootprintsOnly = 0, zerosBefore = 0;

			for ( int i = 0; i < tiles.size(); ++i )
				for ( int j = i + 1; j < tiles.size(); ++j )
				{
					// no thresholds: a voxel of the padding (which is 0) would be matched like any other
					final Recorder recorder = new Recorder();
					final List< CoefficientMatch > matches = new IntensityMatcher( sheared, 1.0, new int[] { 2, 2, 2 } ).match(
							views.get( i ), Collections.emptyList(), views.get( j ), Collections.emptyList(), Double.NaN, Double.NaN, 0, recorder );

					long n = 0;

					for ( final CoefficientMatch m : matches )
						n += m.numVoxels();

					assertEquals( n, recorder.numVoxels(), what );
					assertEquals( 0, recorder.numZeros(), what + ", views " + i + " and " + j + ": voxels of the padding were matched" );

					// from the definition
					long expected = 0, padding = 0;
					final double[] p = new double[ 3 ];

					for ( p[ 2 ] = box.min( 2 ); p[ 2 ] <= box.max( 2 ); ++p[ 2 ] )
						for ( p[ 1 ] = box.min( 1 ); p[ 1 ] <= box.max( 1 ); ++p[ 1 ] )
							for ( p[ 0 ] = box.min( 0 ); p[ 0 ] <= box.max( 0 ); ++p[ 0 ] )
							{
								if ( !tiles.get( i ).inFootprint( tiles.get( i ).raw( p, shear[ 0 ], shear[ 1 ], calZ ) ) || !tiles.get( j ).inFootprint( tiles.get( j ).raw( p, shear[ 0 ], shear[ 1 ], calZ ) ) )
									continue;

								if ( closestPixelIsData( tiles.get( i ), p, shear[ 0 ], shear[ 1 ], calZ ) && closestPixelIsData( tiles.get( j ), p, shear[ 0 ], shear[ 1 ], calZ ) )
									++expected;
								else
									++padding;
							}

					assertEquals( expected, n, what + ", views " + i + " and " + j + ": matched voxels" );
					assertTrue( padding > 0, what + ": the test needs voxels in both footprints whose closest pixel is padding" );

					matched += n;
					inFootprintsOnly += padding;

					// before: the coefficient regions lay over the canvases, and the padding was matched
					final Recorder before = new Recorder();
					new IntensityMatcherBefore( sheared, 1.0, new int[] { 2, 2, 2 } ).match(
							views.get( i ), Collections.emptyList(), views.get( j ), Collections.emptyList(), Double.NaN, Double.NaN, 0, before );
					zerosBefore += before.numZeros();
				}

			assertTrue( matched > 30000, what + ": " + matched );
			assertTrue( zerosBefore > 1000, what + ": " + zerosBefore );

			System.out.println( what + ", between planes: " + matched + " voxels matched, none of them padding; " + inFootprintsOnly
					+ " voxels inside both footprints are left out because their closest pixel is padding; the matcher before matched " + zerosBefore + " voxels of padding" );
		}
	}

	/** the largest and the smallest of some values, as their ratio */
	static double spread( final double... values )
	{
		return Arrays.stream( values ).max().getAsDouble() / Arrays.stream( values ).min().getAsDouble();
	}

	static float[] fuse( final SpimData2 data, final Collection< ViewId > views, final Map< ViewId, Coefficients > coefficients, final Interval box )
	{
		return fuse( data, views, coefficients, box, FusionType.AVG );
	}

	/** the fused image of the box (which is in the coordinates of the registrations: no downsampling, no anisotropy), linear interpolation */
	static float[] fuse( final SpimData2 data, final Collection< ViewId > views, final Map< ViewId, Coefficients > coefficients, final Interval box, final FusionType type )
	{
		final BlockSupplier< FloatType > blocks = BlkAffineFusion.initWithIntensityCoefficients(
				null,
				data.getSequenceDescription().getImgLoader(),
				views,
				models( data ),
				data.getSequenceDescription().getViewDescriptions(),
				type,
				Double.NaN,
				null,
				1,
				coefficients,
				box,
				new FloatType(),
				new int[] { 64, 64, 64 } );

		final float[] fused = new float[ Util.safeInt( Intervals.numElements( box ) ) ];
		blocks.copy( new FinalInterval( box.dimensionsAsLongArray() ), fused );
		return fused;
	}

	/**
	 * The whole way for three sheared tiles with the gains 1, 1.3 and 0.8: the coefficients that are solved remove the
	 * gains (gain x coefficient is the same for all tiles), they are those of the same raw stacks as ordinary views
	 * (the affine dataset) within what two runs of the solver differ by, and the fusion with them shows the ground
	 * truth times one factor, without the steps between the tiles that the fusion without them has. Every single view,
	 * fused with coefficients that vary across its raw stack, is what the affine dataset gives with the same
	 * coefficients, wherever the sheared view has data.
	 */
	@Test
	public void theGainsOfShearedTilesAreRemoved()
	{
		final double[] shear = new double[] { 3, 0 };
		final double calZ = 1.0;
		final List< TileSpec > tiles = threeTiles();
		final SpimData2 sheared = dataset( tiles, shear, calZ, Kind.SHEARED );
		final SpimData2 affine = dataset( tiles, shear, calZ, Kind.AFFINE );
		final List< ViewId > views = views( sheared );
		final Interval box = worldBox( tiles, shear, calZ );

		// one coefficient per tile
		final Parameters p = parameters( Method.MEDIAN, 1.0, 1, 1, 1 );
		final Map< ViewId, Coefficients > cs = IntensityCorrectionPipeline.compute( sheared, views, p, 2 );
		final Map< ViewId, Coefficients > cs2 = IntensityCorrectionPipeline.compute( sheared, views, p, 2 );
		final Map< ViewId, Coefficients > ca = IntensityCorrectionPipeline.compute( affine, views, p, 2 );

		assertEquals( 3, cs.size() );

		final double[] corrected = new double[ 3 ], correctedAffine = new double[ 3 ];
		double differenceOfRuns = 0, differenceToAffine = 0;

		for ( int i = 0; i < 3; ++i )
		{
			final double a = cs.get( views.get( i ) ).flattenedCoefficients[ 0 ][ 0 ];

			corrected[ i ] = a * tiles.get( i ).gainLeft;
			correctedAffine[ i ] = ca.get( views.get( i ) ).flattenedCoefficients[ 0 ][ 0 ] * tiles.get( i ).gainLeft;

			// a pure gain
			assertEquals( 0, cs.get( views.get( i ) ).flattenedCoefficients[ 1 ][ 0 ], 1e-9 );

			differenceOfRuns = Math.max( differenceOfRuns, Math.abs( cs2.get( views.get( i ) ).flattenedCoefficients[ 0 ][ 0 ] / a - 1 ) );
			differenceToAffine = Math.max( differenceToAffine, Math.abs( ca.get( views.get( i ) ).flattenedCoefficients[ 0 ][ 0 ] / a - 1 ) );
		}

		System.out.println( "gain x coefficient of the three sheared tiles: " + Arrays.toString( corrected ) + " (spread " + spread( corrected ) + "), of the same stacks as ordinary views: "
				+ Arrays.toString( correctedAffine ) + "; largest relative difference of a coefficient between two runs " + differenceOfRuns + ", sheared to ordinary " + differenceToAffine );

		assertTrue( spread( corrected ) < 1.01, "the gains are not removed: " + Arrays.toString( corrected ) );
		assertTrue( spread( correctedAffine ) < 1.01, "the gains are not removed: " + Arrays.toString( correctedAffine ) );
		assertTrue( differenceToAffine < 1e-3, "sheared and ordinary: " + differenceToAffine );

		// the fusion: the ground truth times one factor (a whole shear and z voxel size 1: fused pixels are raw pixels)
		final float[] plain = fuse( sheared, views, null, box );
		final float[] fused = fuse( sheared, views, cs, box );

		double minPlain = Double.MAX_VALUE, maxPlain = 0, minFused = Double.MAX_VALUE, maxFused = 0;
		long withData = 0;
		int index = 0;

		for ( long z = box.min( 2 ); z <= box.max( 2 ); ++z )
			for ( long y = box.min( 1 ); y <= box.max( 1 ); ++y )
				for ( long x = box.min( 0 ); x <= box.max( 0 ); ++x, ++index )
				{
					assertEquals( plain[ index ] == 0, fused[ index ] == 0, "data at " + x + ", " + y + ", " + z );

					if ( fused[ index ] == 0 )
						continue;

					final double t = truth( x, y, z / calZ );

					minPlain = Math.min( minPlain, plain[ index ] / t );
					maxPlain = Math.max( maxPlain, plain[ index ] / t );
					minFused = Math.min( minFused, fused[ index ] / t );
					maxFused = Math.max( maxFused, fused[ index ] / t );
					++withData;
				}

		System.out.println( "fused sheared tiles / ground truth over " + withData + " pixels: " + minPlain + " to " + maxPlain + " without coefficients, " + minFused + " to " + maxFused + " with them" );

		assertTrue( withData > 100000, "pixels with data: " + withData );
		assertTrue( maxPlain / minPlain > 1.6, "without coefficients: " + minPlain + " to " + maxPlain );
		assertTrue( maxFused / minFused < 1.02, "with coefficients: " + minFused + " to " + maxFused );

		// coefficients that vary across the raw stack: every single view as for the same stack as an ordinary view
		final Map< ViewId, Coefficients > varying = new HashMap<>();
		final Random rnd = new Random( 35 );

		for ( final ViewId v : views )
		{
			final double[][] c = new double[ 2 ][ 3 * 2 * 2 ];

			for ( int i = 0; i < c[ 0 ].length; ++i )
			{
				c[ 0 ][ i ] = 0.5 + rnd.nextDouble();
				c[ 1 ][ i ] = 200 * rnd.nextDouble();
			}

			varying.put( v, new Coefficients( c, 3, 2, 2 ) );
		}

		long compared = 0, changed = 0;
		double largest = 0;

		for ( final ViewId v : views )
		{
			final float[] s = fuse( sheared, Collections.singletonList( v ), varying, box );
			final float[] a = fuse( affine, Collections.singletonList( v ), varying, box );
			final float[] sPlain = fuse( sheared, Collections.singletonList( v ), null, box );

			for ( int i = 0; i < s.length; ++i )
			{
				// no data stays no data: the padding does not become the offset of the coefficients
				assertEquals( sPlain[ i ] == 0, s[ i ] == 0 );

				if ( s[ i ] == 0 )
					continue;

				assertEquals( a[ i ], s[ i ], 1e-4 * a[ i ], "view " + v.getViewSetupId() + ", pixel " + i );
				largest = Math.max( largest, Math.abs( s[ i ] / a[ i ] - 1 ) );
				++compared;

				if ( Math.abs( s[ i ] - sPlain[ i ] ) > 0.02 * sPlain[ i ] )
					++changed;
			}
		}

		assertTrue( compared > 100000, "pixels compared: " + compared );
		assertTrue( changed > 0.8 * compared, "pixels that the coefficients changed by more than 2%: " + changed + " of " + compared );

		System.out.println( "single sheared views fused with coefficients that vary across the raw stack: " + compared + " pixels, largest relative difference to the same stacks as ordinary views " + largest );
	}

	/**
	 * The coefficient regions lie over the raw stack: a tile whose gain is 1 in the left half of its raw stack and 1.5
	 * in the right half (halves along raw x, which are slanted slabs in the canvas and in the world) gets, with two
	 * coefficient regions along x, coefficients whose ratio is 1.5, next to a tile without a gain whose two coefficients
	 * are the same. The matcher before, whose regions lay over the canvas, could not separate the two halves.
	 */
	@Test
	public void theCoefficientRegionsLieOverTheRawStack()
	{
		final double[] shear = new double[] { 3, 0 };
		final double calZ = 1.0;
		final List< TileSpec > tiles = Arrays.asList(
				new TileSpec( new long[] { 0, 0, 0 }, RAW, 1.0, 1.0, 0 ),
				new TileSpec( new long[] { 4, 20, 2 }, RAW, 1.0, 1.5, 0 ) );

		final Parameters p = parameters( Method.MEDIAN, 1.0, 2, 1, 1 );

		for ( final Kind kind : new Kind[] { Kind.SHEARED, Kind.AFFINE } )
		{
			final SpimData2 data = dataset( tiles, shear, calZ, kind );
			final List< ViewId > views = views( data );
			final Map< ViewId, Coefficients > c = IntensityCorrectionPipeline.compute( data, views, p, 2 );

			final double[] a0 = c.get( views.get( 0 ) ).flattenedCoefficients[ 0 ];
			final double[] a1 = c.get( views.get( 1 ) ).flattenedCoefficients[ 0 ];

			// gain x coefficient of the four regions
			final double[] corrected = new double[] { a0[ 0 ], a0[ 1 ], a1[ 0 ], 1.5 * a1[ 1 ] };

			System.out.println( kind + ": coefficients " + Arrays.toString( a0 ) + " and " + Arrays.toString( a1 ) + ", gain x coefficient " + Arrays.toString( corrected ) );

			assertTrue( spread( corrected ) < 1.01, kind + ": " + Arrays.toString( corrected ) );
			assertEquals( 1.5, a1[ 0 ] / a1[ 1 ], 0.015, kind.toString() );
		}

		// before: regions over the canvas
		final SpimData2 sheared = dataset( tiles, shear, calZ, Kind.SHEARED );
		final List< ViewId > views = views( sheared );
		final List< CoefficientMatch > before = new IntensityMatcherBefore( sheared, 1.0, new int[] { 2, 1, 1 } ).matchMedians(
				views.get( 0 ), Collections.emptyList(), views.get( 1 ), Collections.emptyList(), 1, Double.NaN, 100 );
		final Map< ViewId, Coefficients > c = IntensityCorrectionPipeline.solve(
				Collections.singletonList( new ViewPairCoefficientMatches( views.get( 0 ), views.get( 1 ), before ) ), null, null, p );
		final double[] a1 = c.get( views.get( 1 ) ).flattenedCoefficients[ 0 ];

		System.out.println( "before (regions over the canvas): ratio of the two coefficients of the tile with the gains 1 and 1.5: " + a1[ 0 ] / a1[ 1 ] );

		assertTrue( Math.abs( a1[ 0 ] / a1[ 1 ] - 1.5 ) > 0.1, "the test does not tell regions over the canvas from regions over the raw stack: " + a1[ 0 ] / a1[ 1 ] );
	}

	// ------------------------------------------------------------------------------------------------------------
	// bleaching
	// ------------------------------------------------------------------------------------------------------------

	/** how many of the tiles cover a position of the world with their footprints (from the definition) */
	static int covering( final List< TileSpec > tiles, final double[] world, final double[] shear, final double calZ )
	{
		int n = 0;

		for ( final TileSpec tile : tiles )
			if ( tile.inFootprint( tile.raw( world, shear[ 0 ], shear[ 1 ], calZ ) ) )
				++n;

		return n;
	}

	/** how many of the tiles cover a position of the world with their canvases, the images of the sheared views with their padding */
	static int coveringCanvases( final List< TileSpec > tiles, final double[] world, final double[] shear, final double calZ )
	{
		int n = 0;

		for ( final TileSpec tile : tiles )
		{
			final long nx = roundShear( shear[ 0 ] ), ny = roundShear( shear[ 1 ] );
			final long planes = tile.size[ 2 ];
			final double[] raw = tile.raw( world, shear[ 0 ], shear[ 1 ], calZ );
			final double x = raw[ 0 ] + nx * raw[ 2 ] + ( nx < 0 ? -nx * ( planes - 1 ) : 0 );
			final double y = raw[ 1 ] + ny * raw[ 2 ] + ( ny < 0 ? -ny * ( planes - 1 ) : 0 );

			if ( x >= -0.5 && x < tile.size[ 0 ] + Math.abs( nx ) * ( planes - 1 ) - 0.5 && y >= -0.5 && y < tile.size[ 1 ] + Math.abs( ny ) * ( planes - 1 ) - 0.5 && raw[ 2 ] >= -0.5 && raw[ 2 ] < planes - 0.5 )
				++n;
		}

		return n;
	}

	/** whether a position of the world is on (closer than 1e-6 to) a face of the footprint of one of the tiles, where rounding decides */
	static boolean onAFace( final List< TileSpec > tiles, final double[] world, final double[] shear, final double calZ )
	{
		for ( final TileSpec tile : tiles )
		{
			final double[] raw = tile.raw( world, shear[ 0 ], shear[ 1 ], calZ );

			for ( int d = 0; d < 3; ++d )
				if ( Math.abs( raw[ d ] + 0.5 ) < 1e-6 || Math.abs( raw[ d ] - ( tile.size[ d ] - 0.5 ) ) < 1e-6 )
					return true;
		}

		return false;
	}

	/**
	 * How often a voxel was imaged before is counted by the footprints of the earlier views, the same in the three
	 * places that count: the matcher (its masks of the earlier views on the render grid), the preview and the fusion
	 * ({@link Bleaching}, built from the dataset and from the registrations of a fusion). For sheared tiles the
	 * footprint is the raw stack as it lies in the world, not the canvas: all three give the number of earlier tiles
	 * whose raw box contains the voxel, counted here from the definition, on the render grid and on the pixels of an
	 * opened pyramid level of the view; there are voxels that the canvases of the earlier views cover and their
	 * footprints do not. With masked bleaching and no masks the counts are the same. Finally in the fusion itself:
	 * the pixels of the last tile are unbleached once per earlier tile whose footprint covers them.
	 */
	@Test
	public void bleachingIsCountedByTheFootprintsInMatcherPreviewAndFusion()
	{
		final double calZ = 2.5;

		for ( final double[] shear : new double[][] { { 3, 0 }, { -2.37, 1 } } )
		{
			final String what = "shear " + Arrays.toString( shear );
			final List< TileSpec > tiles = threeTiles();
			final SpimData2 sheared = dataset( tiles, shear, calZ, Kind.SHEARED );
			final List< ViewId > views = views( sheared );
			final Interval box = worldBox( tiles, shear, calZ );

			// the last view: the two others were acquired before it
			final ViewId view = views.get( 2 );
			final List< TileSpec > earlier = tiles.subList( 0, 2 );

			for ( final boolean masked : new boolean[] { false, true } )
			{
				// the matcher: masks of the earlier views on the render grid (render scale 1: the whole positions of the world)
				final IntensityMatcher matcher = new IntensityMatcher( sheared, 1.0, new int[] { 2, 2, 2 }, UnbleachFunction.bleachFactor( 0.1 ), masked );
				final List< RandomAccess< UnsignedByteType > > masks = new ArrayList<>();

				for ( int i = 0; i < 2; ++i )
					masks.add( matcher.scaleBleacher( views.get( i ) ).randomAccess() );

				// preview and fusion, for an image whose pixels are the render grid
				final Bleaching preview = Bleaching.of( sheared, view, new AffineTransform3D(), 0.1, masked );
				final Bleaching fusion = Bleaching.of( view, new AffineTransform3D(), 0.1, masked, views, models( sheared ), sheared.getSequenceDescription().getViewDescriptions() );

				assertNotNull( preview, what );
				assertNotNull( fusion, what );
				assertEquals( 2, preview.size(), what );
				assertEquals( 2, fusion.size(), what );

				final int width = ( int ) box.dimension( 0 );
				final int[] countPreview = new int[ width ], countFusion = new int[ width ];
				final long[] histogram = new long[ 3 ];
				long paddingOnly = 0;
				final double[] p = new double[ 3 ];

				for ( long z = box.min( 2 ); z <= box.max( 2 ); ++z )
					for ( long y = box.min( 1 ); y <= box.max( 1 ); ++y )
					{
						final long[] start = new long[] { box.min( 0 ), y, z };

						preview.countLine( start, width, countPreview );
						fusion.countLine( start, width, countFusion );

						for ( int i = 0; i < width; ++i )
						{
							p[ 0 ] = start[ 0 ] + i;
							p[ 1 ] = y;
							p[ 2 ] = z;

							final int expected = covering( earlier, p, shear, calZ );
							int inMatcher = 0;

							for ( final RandomAccess< UnsignedByteType > mask : masks )
								if ( mask.setPositionAndGet( start[ 0 ] + i, y, z ).get() != 0 )
									++inMatcher;

							final String at = what + ", masked " + masked + ", at " + Arrays.toString( p );

							assertEquals( expected, inMatcher, at + " (matcher)" );
							assertEquals( expected, countPreview[ i ], at + " (preview)" );
							assertEquals( expected, countFusion[ i ], at + " (fusion)" );

							++histogram[ expected ];

							if ( coveringCanvases( earlier, p, shear, calZ ) > expected )
								++paddingOnly;
						}
					}

				assertTrue( histogram[ 1 ] > 10000 && histogram[ 2 ] > 10000, what + ": " + Arrays.toString( histogram ) );
				assertTrue( paddingOnly > 10000, what + ": voxels in the padding of an earlier view " + paddingOnly );

				// on the pixels of an opened pyramid level of the view, the canvas of the level (2,2,1), as fusion and preview count
				final MultiResolutionSetupImgLoader< ? > loader = ( MultiResolutionSetupImgLoader< ? > ) sheared.getSequenceDescription().getImgLoader().getSetupImgLoader( view.getViewSetupId() );
				final AffineTransform3D levelToWorld = model( sheared, view );
				levelToWorld.concatenate( loader.getMipmapTransforms()[ 1 ] );
				final long[] canvas = loader.getImageSize( 0, 1 ).dimensionsAsLongArray();

				final Bleaching atLevel = Bleaching.of( view, levelToWorld, 0.1, masked, views, models( sheared ), sheared.getSequenceDescription().getViewDescriptions() );
				final Bleaching atLevelPreview = Bleaching.of( sheared, view, levelToWorld, 0.1, masked );
				final int[] count = new int[ ( int ) canvas[ 0 ] ], countOfPreview = new int[ ( int ) canvas[ 0 ] ];
				final long[] histogramAtLevel = new long[ 3 ];

				for ( long z = 0; z < canvas[ 2 ]; ++z )
					for ( long y = 0; y < canvas[ 1 ]; ++y )
					{
						atLevel.countLine( new long[] { 0, y, z }, count.length, count );
						atLevelPreview.countLine( new long[] { 0, y, z }, count.length, countOfPreview );

						assertArrayEquals( count, countOfPreview, what );

						for ( int x = 0; x < count.length; ++x )
						{
							levelToWorld.apply( new double[] { x, y, z }, p );

							if ( onAFace( earlier, p, shear, calZ ) )
								continue;

							final int expected = covering( earlier, p, shear, calZ );

							assertEquals( expected, count[ x ], what + ", masked " + masked + ", pixel " + x + ", " + y + ", " + z + " of the level (2,2,1)" );
							++histogramAtLevel[ expected ];
						}
					}

				assertTrue( histogramAtLevel[ 1 ] > 1000 && histogramAtLevel[ 2 ] > 1000, what + ": " + Arrays.toString( histogramAtLevel ) );

				System.out.println( what + ", masked bleaching " + masked + ": matcher, preview and fusion count the same earlier views at " + ( histogram[ 0 ] + histogram[ 1 ] + histogram[ 2 ] )
						+ " voxels of the render grid (0, 1, 2 earlier views: " + Arrays.toString( histogram ) + "); " + paddingOnly + " of them lie in the padding of an earlier view and not in its footprint" );
			}
		}

		// in the fusion: a whole shear and z voxel size 1, so that fused pixels are raw pixels
		final double[] shear = new double[] { 3, 0 };
		final List< TileSpec > tiles = threeTiles();
		final SpimData2 sheared = dataset( tiles, shear, 1.0, Kind.SHEARED );
		final List< ViewId > views = views( sheared );
		final Interval box = worldBox( tiles, shear, 1.0 );
		final Coefficients identity = new Coefficients( new double[][] { { 1 }, { 0 } }, 1, 1, 1 );

		// the last tile as it is, wherever it has data
		final float[] last = fuse( sheared, Collections.singletonList( views.get( 2 ) ), null, box, FusionType.HIGHEST_VIEWID_WINS );

		for ( final boolean masked : new boolean[] { false, true } )
		{
			final Map< ViewId, Coefficients > coefficients = new HashMap<>();
			views.forEach( v -> coefficients.put( v, identity.withBleachFactor( 0.2 ).withMaskedBleaching( masked ) ) );

			final float[] fused = fuse( sheared, views, coefficients, box, FusionType.HIGHEST_VIEWID_WINS );
			final long[] histogram = new long[ 3 ];
			long paddingOnly = 0;
			int index = 0;
			final double[] p = new double[ 3 ];

			for ( p[ 2 ] = box.min( 2 ); p[ 2 ] <= box.max( 2 ); ++p[ 2 ] )
				for ( p[ 1 ] = box.min( 1 ); p[ 1 ] <= box.max( 1 ); ++p[ 1 ] )
					for ( p[ 0 ] = box.min( 0 ); p[ 0 ] <= box.max( 0 ); ++p[ 0 ], ++index )
					{
						if ( last[ index ] == 0 )
							continue;

						// each earlier exposure kept 80% of the intensity
						final int n = covering( tiles.subList( 0, 2 ), p, shear, 1.0 );
						final double expected = last[ index ] * Math.pow( 0.8, -n );

						assertEquals( expected, fused[ index ], 1e-4 * expected, "masked " + masked + ", at " + Arrays.toString( p ) + ": " + n + " earlier views" );
						++histogram[ n ];

						if ( coveringCanvases( tiles.subList( 0, 2 ), p, shear, 1.0 ) > n )
							++paddingOnly;
					}

			assertTrue( histogram[ 0 ] > 3000 && histogram[ 1 ] > 3000 && histogram[ 2 ] > 3000, Arrays.toString( histogram ) );
			assertTrue( paddingOnly > 3000, "pixels in the padding of an earlier view: " + paddingOnly );

			System.out.println( "fusion, masked bleaching " + masked + ": the pixels of the last sheared tile are unbleached for 0, 1, 2 earlier views at " + Arrays.toString( histogram )
					+ " pixels; " + paddingOnly + " of them lie in the padding of an earlier view and not in its footprint" );
		}
	}

	/**
	 * The option "masked bleaching": a field of the coefficients that is stored with them next to the bleach factor,
	 * written only when it is set, and read as "footprint" when it is absent, so that coefficients without it are
	 * written and read as before; the solve stores it; and the matching parameters record it.
	 */
	@Test
	public void maskedBleachingIsStoredWithTheCoefficients() throws IOException
	{
		final Coefficients c = new Coefficients( new double[][] { { 1.5, 2 }, { 3, 4 } }, 2, 1, 1 );

		assertFalse( c.maskedBleaching() );
		assertFalse( c.withBleachFactor( 0.2 ).maskedBleaching() );
		assertTrue( c.withMaskedBleaching( true ).maskedBleaching() );

		// the other fields keep it, and it keeps them
		final Coefficients masked = c.withThreshold( 7 ).withBleachFactor( 0.2 ).withMaskedBleaching( true );
		assertTrue( masked.withThreshold( 9 ).withBleachFactor( 0.3 ).withBleaching( null ).maskedBleaching() );
		assertEquals( 7, masked.threshold() );
		assertEquals( 0.2, masked.bleachFactor() );
		assertFalse( masked.withMaskedBleaching( false ).maskedBleaching() );

		final String path = tempDir.resolve( "coefficients.n5" ).toString();

		try ( N5FSWriter w = new N5FSWriter( path ) )
		{
			CoefficientsIO.save( masked, w, "masked" );
			CoefficientsIO.save( c.withThreshold( 7 ).withBleachFactor( 0.2 ), w, "footprint" );
			CoefficientsIO.save( c, w, "plain" );

			// through the layout of a dataset
			final Map< ViewId, Coefficients > ofViews = new HashMap<>();
			ofViews.put( new ViewId( 0, 3 ), masked );
			ofViews.put( new ViewId( 0, 4 ), c.withBleachFactor( 0.1 ) );
			IntensityCorrection.writeCoefficients( w, "", "intensity", ofViews );
		}

		try ( N5FSReader r = new N5FSReader( path ) )
		{
			// without the option nothing is written about it: such coefficients are stored as they were before it existed
			assertNull( r.getAttribute( "footprint", CoefficientsIO.MASKED_BLEACHING, Boolean.class ) );
			assertNull( r.getAttribute( "plain", CoefficientsIO.MASKED_BLEACHING, Boolean.class ) );
			assertEquals( Boolean.TRUE, r.getAttribute( "masked", CoefficientsIO.MASKED_BLEACHING, Boolean.class ) );
			assertEquals( "1.0", r.getAttribute( "masked", "coefficients version", String.class ) );

			final Coefficients m = CoefficientsIO.load( r, "masked" );
			assertTrue( m.maskedBleaching() );
			assertEquals( 0.2, m.bleachFactor() );
			assertEquals( 7, m.threshold() );
			assertArrayEquals( c.flattenedCoefficients[ 0 ], m.flattenedCoefficients[ 0 ] );
			assertArrayEquals( c.flattenedCoefficients[ 1 ], m.flattenedCoefficients[ 1 ] );

			// stored without the field (as every file written before): the footprint
			final Coefficients f = CoefficientsIO.load( r, "footprint" );
			assertFalse( f.maskedBleaching() );
			assertEquals( 0.2, f.bleachFactor() );
			assertEquals( 7, f.threshold() );
			assertFalse( CoefficientsIO.load( r, "plain" ).maskedBleaching() );

			assertTrue( IntensityCorrection.readCoefficients( r, "", "intensity", new ViewId( 0, 3 ) ).maskedBleaching() );
			assertFalse( IntensityCorrection.readCoefficients( r, "", "intensity", new ViewId( 0, 4 ) ).maskedBleaching() );
		}

		// the parameters record it only when it is set, so that what they record without it is what it was
		final Parameters p = parameters( Method.MEDIAN, 1.0, 1, 1, 1 );
		p.bleachFactor = 0.1;

		assertFalse( p.toString().contains( "masked" ), p.toString() );
		assertTrue( p.toString().endsWith( " bleachFactor=0.1" ), p.toString() );
		assertFalse( Parameters.maskedBleaching( p.toString() ) );

		p.maskedBleaching = true;

		assertTrue( Parameters.maskedBleaching( p.toString() ), p.toString() );
		assertEquals( 0.1, Parameters.bleachFactor( p.toString() ) );

		// the solve stores it with the bleach factor; the matching is the same with and without it for views without masks
		final SpimData2 sheared = dataset( threeTiles(), new double[] { 3, 0 }, 2.5, Kind.SHEARED );

		final List< ViewPairCoefficientMatches > matched = match( sheared, p );
		p.maskedBleaching = false;
		final List< ViewPairCoefficientMatches > footprint = match( sheared, p );

		assertSameMatches( "masked bleaching without masks", footprint, matched, 0, true );
		assertTrue( numVoxels( matched ) > 30000 );

		for ( final Coefficients solved : IntensityCorrectionPipeline.solve( footprint, null, null, p ).values() )
		{
			assertEquals( 0.1, solved.bleachFactor() );
			assertFalse( solved.maskedBleaching() );
		}

		p.maskedBleaching = true;

		for ( final Coefficients solved : IntensityCorrectionPipeline.solve( matched, null, null, p ).values() )
		{
			assertEquals( 0.1, solved.bleachFactor() );
			assertTrue( solved.maskedBleaching() );
		}

		// without bleaching it is not stored
		p.bleachFactor = 0;

		for ( final Coefficients solved : IntensityCorrectionPipeline.solve( matched, null, null, p ).values() )
			assertFalse( solved.maskedBleaching() );
	}

	/**
	 * The dialog of the intensity correction (run as a macro runs it; skipped without a display): the new checkbox has
	 * the key {@code masked_bleaching}, a macro without it gets the footprint, and the keys that existed are read as
	 * before.
	 */
	@Test
	public void intensityCorrectionDialog() throws Exception
	{
		assumeFalse( GraphicsEnvironment.isHeadless() );

		final double bleachFactor = Intensity_Adjustment.defaultBleachFactor;
		final boolean maskedBleaching = Intensity_Adjustment.defaultMaskedBleaching;
		final boolean onlyAboveThreshold = FusionGUI.defaultIntensityOnlyAboveThreshold;
		final int method = Intensity_Adjustment.defaultMethod;
		final int model = Intensity_Adjustment.defaultModel, medianModel = Intensity_Adjustment.defaultMedianModel;
		final String numCoefficients = Intensity_Adjustment.defaultNumCoefficients;
		final double renderScale = Intensity_Adjustment.defaultRenderScale;

		try
		{
			assertFalse( Intensity_Adjustment.defaultMaskedBleaching, "the default is the footprint" );

			// a macro that was recorded before the option existed
			final String before = "matching_method=HISTOGRAM number_of_coefficients=2,2,2 render_scale=0.500 bleach_factor=0.150";

			Parameters p = dialogByMacro( before );
			assertEquals( Method.HISTOGRAM, p.method );
			assertArrayEquals( new int[] { 2, 2, 2 }, p.numCoefficients );
			assertEquals( 0.5, p.renderScale );
			assertEquals( 0.15, p.bleachFactor );
			assertFalse( p.maskedBleaching );

			p = dialogByMacro( before + " masked_bleaching" );
			assertEquals( 0.15, p.bleachFactor );
			assertTrue( p.maskedBleaching );
			assertEquals( Method.HISTOGRAM, p.method );

			// the key of the bleach factor is not the key of the checkbox
			p = dialogByMacro( "matching_method=MEDIAN masked_bleaching" );
			assertTrue( p.maskedBleaching );
			assertEquals( Method.MEDIAN, p.method );
		}
		finally
		{
			Intensity_Adjustment.defaultBleachFactor = bleachFactor;
			Intensity_Adjustment.defaultMaskedBleaching = maskedBleaching;
			FusionGUI.defaultIntensityOnlyAboveThreshold = onlyAboveThreshold;
			Intensity_Adjustment.defaultMethod = method;
			Intensity_Adjustment.defaultModel = model;
			Intensity_Adjustment.defaultMedianModel = medianModel;
			Intensity_Adjustment.defaultNumCoefficients = numCoefficients;
			Intensity_Adjustment.defaultRenderScale = renderScale;
		}
	}

	/**
	 * runs the dialog of the intensity correction as a macro does: ImageJ hands the options to threads named "Run$_..." and shows nothing
	 */
	static Parameters dialogByMacro( final String options ) throws Exception
	{
		final Parameters[] result = new Parameters[ 1 ];
		final Throwable[] failure = new Throwable[ 1 ];

		final Thread thread = new Thread( () -> {
			try
			{
				Macro.setOptions( options );
				result[ 0 ] = Intensity_Adjustment.queryParameters();
			}
			catch ( final Throwable t )
			{
				failure[ 0 ] = t;
			}
			finally
			{
				Macro.setOptions( null );
			}
		}, "Run$_intensity" );

		thread.start();
		thread.join();

		if ( failure[ 0 ] != null )
			throw new AssertionError( "the dialog failed for '" + options + "'", failure[ 0 ] );

		assertNotNull( result[ 0 ], "the dialog was canceled for '" + options + "'" );

		return result[ 0 ];
	}

	// ------------------------------------------------------------------------------------------------------------
	// views that are not sheared
	// ------------------------------------------------------------------------------------------------------------

	/** what {@link IntensityCorrectionPipeline#matchPair} did before, with the matcher as it was ({@link IntensityMatcherBefore}); not RANSAC */
	static ViewPairCoefficientMatches matchBefore( final SpimData2 data, final ViewId view1, final ViewId view2, final Map< ViewId, List< ViewId > > bleachers, final Parameters p )
	{
		final List< ViewId > b1 = p.bleachFactor > 0 ? bleachers.getOrDefault( view1, Collections.emptyList() ) : Collections.emptyList();
		final List< ViewId > b2 = p.bleachFactor > 0 ? bleachers.getOrDefault( view2, Collections.emptyList() ) : Collections.emptyList();

		final UnbleachFunction unbleach = p.bleachFactor > 0 || p.method == Method.MEDIAN ? UnbleachFunction.bleachFactor( p.bleachFactor ) : ( v, i ) -> v;
		final IntensityMatcherBefore matcher = new IntensityMatcherBefore( data, p.renderScale, p.numCoefficients, unbleach );

		final List< CoefficientMatch > matches = p.method == Method.MEDIAN
				? matcher.matchMedians( view1, b1, view2, b2, p.minIntensity, p.maxIntensity, p.minNumCandidates )
				: matcher.match( view1, b1, view2, b2, p.minIntensity, p.maxIntensity, p.minNumCandidates, p.createModel(), p.numBins );

		return new ViewPairCoefficientMatches( view1, view2, matches );
	}

	/** the voxels that the matcher of now and the matcher of before hand to their filters, for all pairs of views; they have to be the same, bit for bit */
	static long assertSameVoxels( final String what, final SpimData2 data, final double renderScale, final int[] numCoefficients, final double bleachFactor )
	{
		final List< ViewId > views = views( data );
		final UnbleachFunction unbleach = UnbleachFunction.bleachFactor( bleachFactor );
		long n = 0;

		for ( int i = 0; i < views.size(); ++i )
			for ( int j = i + 1; j < views.size(); ++j )
			{
				// the views with a lower setup id as bleachers, whether they overlap or not
				final List< ViewId > b1 = bleachFactor > 0 ? views.subList( 0, i ) : Collections.emptyList();
				final List< ViewId > b2 = bleachFactor > 0 ? views.subList( 0, j ) : Collections.emptyList();

				final Recorder now = new Recorder(), before = new Recorder();

				new IntensityMatcher( data, renderScale, numCoefficients, unbleach ).match( views.get( i ), b1, views.get( j ), b2, 1, Double.NaN, 0, now );
				new IntensityMatcherBefore( data, renderScale, numCoefficients, unbleach ).match( views.get( i ), b1, views.get( j ), b2, 1, Double.NaN, 0, before );

				assertEquals( before.p.size(), now.p.size(), what + ", views " + i + " and " + j + ": pairs of coefficient regions with voxels" );

				for ( int k = 0; k < before.p.size(); ++k )
				{
					assertArrayEquals( before.p.get( k ), now.p.get( k ), what + ", views " + i + " and " + j );
					assertArrayEquals( before.q.get( k ), now.q.get( k ), what + ", views " + i + " and " + j );
				}

				n += now.numVoxels();
			}

		return n;
	}

	/**
	 * Nothing changed for views that are not sheared.
	 * <p>
	 * Tiles along the world axes (translations, a pyramid, z voxel size 2.5; one tile only touches another): the pairs of
	 * views and the earlier views of each view are those of the bounding boxes; thresholds, backgrounds and foreground
	 * medians are what they were, bit for bit; the matched voxels and the matches of every pair of coefficient regions
	 * (also the pairs without voxels) are what the matcher of before gives ({@link IntensityMatcherBefore}), bit for
	 * bit, with and without bleaching, at three render scales and for several numbers of coefficients. The solver
	 * shuffles its tiles, so its coefficients are compared within what two of its runs differ by.
	 * <p>
	 * Tiles that are rotated against each other, and the raw stacks of sheared tiles as ordinary views with the shear in
	 * their registrations: the voxels and the matches of all pairs of coefficient regions that share voxels are those
	 * of before, bit for bit. What changed for them is which pairs are listed: pairs of regions whose bounding boxes
	 * intersect while the regions do not are no longer listed (they never had voxels).
	 */
	@Test
	public void viewsThatAreNotShearedAreMatchedAsBefore()
	{
		final List< TileSpec > tiles = new ArrayList<>( threeTiles() );
		tiles.add( tile( 72, 0, 0, 1.1, 0 ) );

		final SpimData2 plain = dataset( tiles, null, 2.5, Kind.PLAIN );
		final List< ViewId > views = views( plain );

		// pairs of views and earlier views
		final Map< ViewId, RealInterval > bounds = IntensityCorrectionPipeline.bounds( plain, views );
		final Map< ViewId, double[][] > footprints = IntensityCorrectionPipeline.footprints( plain, views );
		final List< ViewId[] > pairs = IntensityCorrectionPipeline.overlappingPairs( views, bounds, footprints );
		final List< ViewId[] > pairsBefore = IntensityCorrectionPipeline.overlappingPairs( views, bounds );

		assertEquals( pairsBefore.size(), pairs.size() );

		for ( int i = 0; i < pairs.size(); ++i )
			assertArrayEquals( pairsBefore.get( i ), pairs.get( i ) );

		// all tiles overlap each other, but the last and the first one, which only touch: a pair as well, as before
		assertEquals( 6, pairs.size() );
		assertTrue( pairs.stream().anyMatch( pair -> pair[ 0 ].getViewSetupId() == 0 && pair[ 1 ].getViewSetupId() == 3 ) );

		final Map< ViewId, List< ViewId > > bleachers = IntensityCorrectionPipeline.bleachers( views, bounds, footprints, 0.1 );
		assertEquals( IntensityCorrectionPipeline.bleachers( views, bounds, 0.1 ), bleachers );

		// thresholds, backgrounds, foreground medians
		for ( final Threshold threshold : new Threshold[] { Threshold.LI, Threshold.OTSU } )
			for ( final double renderScale : new double[] { 1.0, 0.5, 0.25 } )
				for ( final ViewId v : views )
				{
					final Parameters p = parameters( Method.MEDIAN, renderScale, 2, 2, 2 );
					p.threshold = threshold;

					final RandomAccessibleInterval< UnsignedShortType > img = Cast.unchecked( AutoThreshold.openForHistogram( plain.getSequenceDescription().getImgLoader(), v, Math.round( 1 / renderScale ) ).getA() );
					final double t = AutoThreshold.compute( threshold == Threshold.LI ? AutoThreshold.Method.LI : AutoThreshold.Method.OTSU, img );
					final double[] before = new double[] { t, IntensityThresholds.percentile( img, IntensityThresholds.BACKGROUND_PERCENTILE ), IntensityThresholds.medianAbove( img, t ) };

					assertArrayEquals( before, IntensityCorrectionPipeline.viewLevels( plain, v, p ), 0.0, threshold + ", view " + v.getViewSetupId() );
					assertArrayEquals( before, IntensityCorrectionPipeline.viewLevels( plain.getSequenceDescription().getImgLoader(), v, p ), 0.0, threshold + ", view " + v.getViewSetupId() );
					assertTrue( before[ 0 ] > 500 && before[ 1 ] > 500 && before[ 2 ] > before[ 0 ], Arrays.toString( before ) );
				}

		// the matches
		long voxels = 0;
		int runs = 0;
		double largestToBefore = 0, largestOfRuns = 0;

		for ( final double renderScale : new double[] { 1.0, 0.5, 0.25 } )
			for ( final int[] numCoefficients : new int[][] { { 2, 2, 2 }, { 1, 1, 1 }, { 3, 2, 1 } } )
				for ( final double bleachFactor : new double[] { 0, 0.1 } )
				{
					final String what = "tiles along the axes, render scale " + renderScale + ", coefficients " + Arrays.toString( numCoefficients ) + ", bleach factor " + bleachFactor;

					voxels += assertSameVoxels( what, plain, renderScale, numCoefficients, bleachFactor );

					for ( final Method method : new Method[] { Method.MEDIAN, Method.HISTOGRAM } )
					{
						final Parameters p = parameters( method, renderScale, numCoefficients );
						p.bleachFactor = bleachFactor;
						p.minNumCandidates = 20;

						final List< ViewPairCoefficientMatches > now = new ArrayList<>(), before = new ArrayList<>();

						for ( final ViewId[] pair : pairs )
						{
							now.add( IntensityCorrectionPipeline.matchPair( plain, pair[ 0 ], pair[ 1 ], null, bleachers, p ) );
							before.add( matchBefore( plain, pair[ 0 ], pair[ 1 ], bleachers, p ) );
						}

						assertSameMatches( what + ", " + method, before, now, 0, true );
						assertTrue( numVoxels( now ) > 100000 * renderScale * renderScale * renderScale, what + ": " + numVoxels( now ) );
						++runs;

						// the coefficients: the same matches go into the solver. It shuffles its tiles and runs them
						// concurrently, so two of its runs only agree where the matches determine the coefficients:
						// with one coefficient per tile (with more, the regions that overlap no other tile are free)
						if ( numCoefficients[ 0 ] == 1 )
						{
							final Map< ViewId, Coefficients > c1 = IntensityCorrectionPipeline.solve( now, null, null, p );
							final Map< ViewId, Coefficients > c2 = IntensityCorrectionPipeline.solve( before, null, null, p );
							final Map< ViewId, Coefficients > c3 = IntensityCorrectionPipeline.solve( before, null, null, p );

							assertEquals( 4, c1.size() );

							double differenceToBefore = 0, differenceOfRuns = 0;

							for ( final ViewId v : views )
								for ( int k = 0; k < 2; ++k )
								{
									differenceToBefore = Math.max( differenceToBefore, Math.abs( c1.get( v ).flattenedCoefficients[ k ][ 0 ] - c2.get( v ).flattenedCoefficients[ k ][ 0 ] ) );
									differenceOfRuns = Math.max( differenceOfRuns, Math.abs( c3.get( v ).flattenedCoefficients[ k ][ 0 ] - c2.get( v ).flattenedCoefficients[ k ][ 0 ] ) );
								}

							largestToBefore = Math.max( largestToBefore, differenceToBefore );
							largestOfRuns = Math.max( largestOfRuns, differenceOfRuns );

							assertTrue( differenceToBefore <= 1e-9, what + ", " + method + ": coefficients differ from before by " + differenceToBefore + " (two runs of the solver on the matches of before: " + differenceOfRuns + ")" );
						}
					}
				}

		System.out.println( "tiles along the axes: " + runs + " matchings, all matches as before bit for bit; " + voxels + " matched voxels compared, all the same; coefficients (one per tile) differ from before by at most "
				+ largestToBefore + ", two runs of the solver on the same matches by at most " + largestOfRuns );

		// rotated tiles: the views of the plain dataset, rotated against each other
		final SpimData2 rotated = dataset( threeTiles(), null, 2.5, Kind.PLAIN );
		final List< ViewId > rotatedViews = views( rotated );

		for ( int i = 0; i < rotatedViews.size(); ++i )
		{
			final AffineTransform3D t = new AffineTransform3D();
			t.rotate( 2, Math.toRadians( 9 * i ) );
			t.rotate( 0, Math.toRadians( 4 * i ) );
			t.translate( 3.3 * i, -2.6 * i, 1.7 * i );

			final ViewRegistration r = rotated.getViewRegistrations().getViewRegistration( rotatedViews.get( i ) );
			r.preconcatenateTransform( new ViewTransformAffine( "test", t ) );
			r.updateModel();
		}

		// and the raw stacks of sheared tiles as ordinary views
		final SpimData2 affine = dataset( threeTiles(), new double[] { -2.37, 1 }, 2.5, Kind.AFFINE );

		for ( final SpimData2 data : new SpimData2[] { rotated, affine } )
		{
			final String name = data == rotated ? "rotated tiles" : "raw stacks with the shear in the registrations";
			final List< ViewId > v = views( data );
			final Map< ViewId, RealInterval > b = IntensityCorrectionPipeline.bounds( data, v );
			final Map< ViewId, List< ViewId > > bl = IntensityCorrectionPipeline.bleachers( v, b, IntensityCorrectionPipeline.footprints( data, v ), 0.1 );

			long n = 0;
			int listedBefore = 0, listedNow = 0;

			for ( final double renderScale : new double[] { 1.0, 0.5 } )
				for ( final double bleachFactor : new double[] { 0, 0.1 } )
				{
					final String what = name + ", render scale " + renderScale + ", bleach factor " + bleachFactor;

					n += assertSameVoxels( what, data, renderScale, new int[] { 2, 2, 2 }, bleachFactor );

					for ( final Method method : new Method[] { Method.MEDIAN, Method.HISTOGRAM } )
					{
						final Parameters p = parameters( method, renderScale, 2, 2, 2 );
						p.bleachFactor = bleachFactor;
						p.minNumCandidates = 20;

						final List< ViewPairCoefficientMatches > now = new ArrayList<>(), before = new ArrayList<>();

						for ( final ViewId[] pair : IntensityCorrectionPipeline.overlappingPairs( v, b ) )
						{
							now.add( IntensityCorrectionPipeline.matchPair( data, pair[ 0 ], pair[ 1 ], null, bl, p ) );
							before.add( matchBefore( data, pair[ 0 ], pair[ 1 ], bl, p ) );
						}

						assertSameMatches( what + ", " + method, before, now, 0, false );

						for ( int i = 0; i < now.size(); ++i )
						{
							listedNow += now.get( i ).coefficientMatches().size();
							listedBefore += before.get( i ).coefficientMatches().size();
							assertTrue( now.get( i ).coefficientMatches().size() <= before.get( i ).coefficientMatches().size() );
						}
					}
				}

			assertTrue( n > 100000, name + ": " + n );

			System.out.println( name + ": " + n + " matched voxels compared, all the same as before; pairs of coefficient regions listed: " + listedNow + ", before " + listedBefore );
		}
	}

	// ------------------------------------------------------------------------------------------------------------
	// the coefficients in the canvas, and long scans
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * The lookup of the coefficients for the image of a sheared view ({@link TransformCoefficients},
	 * {@link FastLinearIntensityMap#linearIntensityMap(Coefficients, net.imglib2.Dimensions, ShearGeometry.Level)}): the
	 * canvas of a pyramid level, corrected, holds in every pixel that holds a raw pixel what the raw level, corrected with
	 * the same coefficients, holds there; the padding stays 0 (also with an offset in the coefficients and without a
	 * threshold); whatever the blocks are that are asked for. Beyond the canvas, where the image repeats its border
	 * pixels, a pixel is what the pixel of the canvas that it repeats is.
	 */
	@Test
	public void theCoefficientsOfTheRawStackAreLookedUpInTheCanvas()
	{
		final long[] rawSize = new long[] { 40, 24, 9 };
		final Random rnd = new Random( 17 );
		long compared = 0, padding = 0, beyondCanvas = 0;
		double largest = 0;

		for ( final double[] shear : new double[][] { { 3, 0 }, { -2.37, 1 }, { 0.4, -3 } } )
			for ( final double[] factors : new double[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 2, 1 } } )
			{
				final String what = "shear " + Arrays.toString( shear ) + ", level " + Arrays.toString( factors );

				final ShearGeometry geometry = new ShearGeometry( shear[ 0 ], shear[ 1 ], rawSize );
				final long[] size = new long[] { ( long ) ( rawSize[ 0 ] / factors[ 0 ] ), ( long ) ( rawSize[ 1 ] / factors[ 1 ] ), rawSize[ 2 ] };
				final ShearGeometry.Level level = geometry.level( factors, size );
				final long[] canvasSize = level.canvasSize();

				// the raw level, and its canvas as the image loader builds it
				final float[] rawData = new float[ ( int ) ( size[ 0 ] * size[ 1 ] * size[ 2 ] ) ];

				for ( int i = 0; i < rawData.length; ++i )
					rawData[ i ] = 100 + 900 * rnd.nextFloat();

				final RandomAccessibleInterval< FloatType > raw = ArrayImgs.floats( rawData, size );
				final RandomAccessibleInterval< FloatType > canvas = ArrayImgs.floats( canvasSize );
				final RandomAccess< FloatType > toCanvas = canvas.randomAccess();
				final Cursor< FloatType > fromRaw = raw.localizingCursor();

				while ( fromRaw.hasNext() )
				{
					fromRaw.fwd();
					final long z = fromRaw.getLongPosition( 2 );
					toCanvas.setPositionAndGet( fromRaw.getLongPosition( 0 ) + level.planeOffset( 0, z ), fromRaw.getLongPosition( 1 ) + level.planeOffset( 1, z ), z ).set( fromRaw.get() );
				}

				// coefficients that vary in all dimensions, with an offset; every voxel is corrected
				final double[][] c = new double[ 2 ][ 3 * 2 * 2 ];

				for ( int i = 0; i < c[ 0 ].length; ++i )
				{
					c[ 0 ][ i ] = 0.5 + rnd.nextDouble();
					c[ 1 ][ i ] = 20 + 200 * rnd.nextDouble();
				}

				final Coefficients coefficients = new Coefficients( c, 3, 2, 2 );

				final RandomAccessibleInterval< FloatType > expected = BlockSupplier.of( raw )
						.andThen( FastLinearIntensityMap.linearIntensityMap( coefficients, raw ) )
						.toCellImg( size, 64 );

				for ( final int[] cells : new int[][] { { 64, 64, 64 }, { 7, 5, 3 } } )
				{
					final RandomAccessibleInterval< FloatType > corrected = BlockSupplier.of( canvas )
							.andThen( FastLinearIntensityMap.linearIntensityMap( coefficients, canvas, level ) )
							.toCellImg( canvasSize, cells );

					final RandomAccess< FloatType > e = expected.randomAccess();
					final Cursor< FloatType > cursor = Views.iterable( corrected ).localizingCursor();

					while ( cursor.hasNext() )
					{
						cursor.fwd();

						final long z = cursor.getLongPosition( 2 );
						final long x = cursor.getLongPosition( 0 ) - level.planeOffset( 0, z );
						final long y = cursor.getLongPosition( 1 ) - level.planeOffset( 1, z );

						if ( x < 0 || x >= size[ 0 ] || y < 0 || y >= size[ 1 ] )
						{
							assertEquals( 0, cursor.get().get(), what + ": the padding at " + Util.printCoordinates( cursor.positionAsLongArray() ) );
							++padding;
						}
						else
						{
							final float value = e.setPositionAndGet( x, y, z ).get();

							assertEquals( value, cursor.get().get(), 1e-4 * value, what + ", raw pixel " + x + ", " + y + ", " + z );
							largest = Math.max( largest, Math.abs( cursor.get().get() / value - 1 ) );
							++compared;
						}
					}
				}

				// blocks that reach beyond the canvas, as the fusion asks for them (the image repeats its border there):
				// one around the canvas, and two that lie beyond it altogether, to its left and to its right
				final long[][] mins = new long[][] { { -5, -4, -2 }, { -9, -4, -2 }, { canvasSize[ 0 ] + 1, -4, -2 } };
				final long[][] maxs = new long[][] { { canvasSize[ 0 ] + 4, canvasSize[ 1 ] + 3, canvasSize[ 2 ] + 1 }, { -3, canvasSize[ 1 ] + 3, canvasSize[ 2 ] + 1 }, { canvasSize[ 0 ] + 6, canvasSize[ 1 ] + 3, canvasSize[ 2 ] + 1 } };

				for ( int b = 0; b < mins.length; ++b )
				{
					final long[] min = mins[ b ], max = maxs[ b ];
					final Interval beyond = new FinalInterval( min, max );
					final float[] block = new float[ ( int ) Intervals.numElements( beyond ) ];

					BlockSupplier.of( Views.extendBorder( canvas ) )
							.andThen( FastLinearIntensityMap.linearIntensityMap( coefficients, canvas, level ) )
							.copy( beyond, block );

					final RandomAccess< FloatType > e = expected.randomAccess();
					int index = 0;

					for ( long z = min[ 2 ]; z <= max[ 2 ]; ++z )
						for ( long y = min[ 1 ]; y <= max[ 1 ]; ++y )
							for ( long x = min[ 0 ]; x <= max[ 0 ]; ++x, ++index )
							{
								// beyond the canvas: the closest pixel of the canvas, corrected as that pixel is
								final long cx = Math.min( Math.max( x, 0 ), canvasSize[ 0 ] - 1 );
								final long cy = Math.min( Math.max( y, 0 ), canvasSize[ 1 ] - 1 );
								final long cz = Math.min( Math.max( z, 0 ), canvasSize[ 2 ] - 1 );

								final long rx = cx - level.planeOffset( 0, cz ), ry = cy - level.planeOffset( 1, cz );
								final String at = what + " (block beyond the canvas, at " + x + ", " + y + ", " + z + ")";

								if ( rx >= 0 && rx < size[ 0 ] && ry >= 0 && ry < size[ 1 ] )
								{
									assertEquals( e.setPositionAndGet( rx, ry, cz ).get(), block[ index ], 1e-4 * block[ index ], at );

									if ( cx != x || cy != y || cz != z )
										++beyondCanvas;
								}
								else
									assertEquals( 0, block[ index ], at );
							}
				}

				// an image that is not the canvas of the level is refused
				assertFalse( Arrays.equals( canvasSize, size ), what );
				try
				{
					TransformCoefficients.create( new FinalDimensions( size ), coefficients, level );
					fail( what + ": the raw level was taken for its canvas" );
				}
				catch ( final IllegalArgumentException expectedException )
				{}
			}

		assertTrue( compared > 50000 && padding > 50000 && beyondCanvas > 1000, compared + ", " + padding + ", " + beyondCanvas );

		System.out.println( "coefficients in the canvas: " + compared + " pixels with data as the corrected raw level (largest relative difference " + largest + "), " + padding
				+ " pixels of padding stay 0, " + beyondCanvas + " pixels beyond the canvas repeat a corrected pixel of data" );
	}

	/**
	 * A long scan: 300 planes with a shear of 14 px per plane, so that a coefficient region of 150 planes is slanted by
	 * 2,100 px while it is 24 px wide. The bounding boxes of two such regions share far more voxels than the regions do;
	 * the voxels that are looked at, and the buffers that are allocated for them, are those of the regions. (The voxels
	 * that are sampled lie on the planes, z voxel size 1, so that all voxels the two tiles share are matched.)
	 */
	@Test
	public void theBuffersOfALongScanAreThoseOfItsRegions()
	{
		final long[] size = new long[] { 24, 16, 300 };
		final double[] shear = new double[] { 14, 0 };
		final double calZ = 1;
		final List< TileSpec > tiles = Arrays.asList( new TileSpec( new long[] { 0, 0, 0 }, size, 1, 1, 0 ), new TileSpec( new long[] { 16, 0, 0 }, size, 1.2, 1.2, 0 ) );

		final SpimData2 sheared = dataset( tiles, shear, calZ, Kind.SHEARED );
		final List< ViewId > views = views( sheared );

		// the canvas is 4,210 px wide
		assertEquals( 24 + 14 * 299, sheared.getSequenceDescription().getViewDescriptions().get( views.get( 0 ) ).getViewSetup().getSize().dimension( 0 ) );

		final int[] numCoefficients = new int[] { 1, 1, 2 };
		final IntensityMatcher matcher = new IntensityMatcher( sheared, 1.0, numCoefficients );
		final Recorder recorder = new Recorder();
		final List< CoefficientMatch > matches = withVoxels( matcher.match( views.get( 0 ), Collections.emptyList(), views.get( 1 ), Collections.emptyList(), Double.NaN, Double.NaN, 0, recorder ) );

		// the two regions of the first tile each overlap the region of the second tile at their height
		assertEquals( 2, matches.size() );
		assertEquals( 2, recorder.capacity.size() );
		assertEquals( 0, recorder.numZeros() );

		long voxels = 0, allocated = 0, ofBoundingBoxes = 0;

		for ( int k = 0; k < matches.size(); ++k )
		{
			final CoefficientMatch m = matches.get( k );

			assertEquals( m.coeff1(), m.coeff2() );

			// what the bounding boxes of the two regions share on the render grid
			final RealInterval shared = Intervals.intersect(
					IntensityMatcher.getCoefficientWorldBoundingBox( matcher.getTileInfo( views.get( 0 ) ), 0, 0, m.coeff1() ),
					IntensityMatcher.getCoefficientWorldBoundingBox( matcher.getTileInfo( views.get( 1 ) ), 0, 0, m.coeff2() ) );

			voxels += m.numVoxels();
			allocated += recorder.capacity.get( k );
			ofBoundingBoxes += Intervals.numElements( Intervals.smallestContainingInterval( shared ) );

			// the buffer holds the voxels of the regions, and at most two more per line of the render grid
			// (16 lines in each of 150 planes, and one more line and plane at either end)
			assertTrue( recorder.capacity.get( k ) >= m.numVoxels() );
			assertTrue( recorder.capacity.get( k ) <= m.numVoxels() + 2 * 18 * 152, "allocated for " + recorder.capacity.get( k ) + " voxels, matched " + m.numVoxels() );
		}

		// the tiles overlap by 8 x 16 px in each of 300 planes
		assertEquals( 8 * 16 * 300, voxels );
		assertTrue( ofBoundingBoxes > 100 * allocated, "bounding boxes " + ofBoundingBoxes + ", allocated " + allocated );

		System.out.println( "long scan: " + voxels + " voxels matched, buffers for " + allocated + " voxels; the bounding boxes of the pairs of regions share " + ofBoundingBoxes + " voxels" );
	}
}
