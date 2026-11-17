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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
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
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;

import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.GzipCompression;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import bdv.img.n5.N5ImageLoader;
import ij.Macro;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransform;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.TimePoints;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Pair;
import net.imglib2.util.Util;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.datasetmanager.DatasetCreationUtils;
import net.preibisch.mvrecon.fiji.plugin.Interest_Point_Detection;
import net.preibisch.mvrecon.fiji.plugin.Interest_Point_Registration;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.plugin.interestpointdetection.DifferenceOfGUI;
import net.preibisch.mvrecon.fiji.plugin.interestpointdetection.DifferenceOfGaussianGUI;
import net.preibisch.mvrecon.fiji.plugin.interestpointdetection.InterestPointDetectionGUI;
import net.preibisch.mvrecon.fiji.plugin.interestpointdetection.ScaleSpaceGUI;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.TransformationModelGUI;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.global.GlobalOptimizationParameters;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.pairwise.PairwiseGUI;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.pairwise.RGLDMGUI;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.parameters.AdvancedRegistrationParameters;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.parameters.BasicRegistrationParameters;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.parameters.BasicRegistrationParameters.InterestPointOverlapType;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.parameters.BasicRegistrationParameters.OverlapType;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.parameters.BasicRegistrationParameters.RegistrationType;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.parameters.FixMapBackParameters;
import net.preibisch.mvrecon.fiji.plugin.interestpointregistration.parameters.GroupParameters;
import net.preibisch.mvrecon.fiji.plugin.resave.ParametersResaveN5Api;
import net.preibisch.mvrecon.fiji.plugin.resave.Resave_N5Api;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.AllenOMEZarrLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointsZarrStore;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPointLists;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxMaximal;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.blk.BlkAffineFusion;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import net.preibisch.mvrecon.process.interestpointdetection.InterestPointTools;
import net.preibisch.mvrecon.process.interestpointregistration.TransformationTools;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.PairwiseResult;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.PairwiseSetup;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.methods.ransac.RANSACParameters;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.methods.rgldm.DescriptorSearch;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.methods.rgldm.RGLDMParameters;
import util.URITools;

/**
 * Sheared (stage-scanned) volumes from the raw stacks to the fused image: the parts that make a view sheared (the
 * resave, the image loader that serves the canvas, the calibration with the leftover shear, the extent and the valid
 * region of a view, the detections, the registration and the fusion) run one after the other on one dataset, through
 * the code the plugins run, and the XML is saved and loaded again between the steps.
 * <p>
 * <b>The specimen</b> is a function of the deskewed ("world") coordinates, whose unit is the finer lateral pixel:
 * round beads (Gaussians of sigma {@value #SIGMA} in every direction, a few hundred per tile) on a smooth, low
 * background that is nowhere 0. <b>The tiles</b> are cut out of it the way a stage-scanning microscope records them:
 * raw pixel (x, y, z) of a tile holds the specimen at (x + shear z, y, z) of the tile, times the pixel sizes, so a
 * tile is a parallelepiped. The shear is not a whole number, so that there is a leftover. Tiles lie side by side
 * along the sheared axis, and one continues another along the scan ({@link #LATTICE}); a layout has equal or unequal
 * pixel sizes in x and y ({@link #equalPixels()}, {@link #unequalPixels()}). Every layout is written twice with the
 * same positions and the same errors of the positions: as the raw sheared stacks, and as ordinary (deskewed) stacks
 * that hold the specimen in the bounding box of each sheared tile, <b>the reference</b> ({@link Tiles}). Both start
 * as what a user has before anything was done: one resolution level in an N5, an XML with unsheared views and the
 * stage positions (off by a few pixels) as translations.
 * <p>
 * <b>The steps</b>, the same for both datasets but for the shear of the resave ({@link #pipeline}):
 * <ol>
 * <li>the resave ({@link Resave_N5Api#resaveN5}, what the plugin calls after its dialogs, with the shear and the
 * plane spacing per view setup in the parameters), which saves the XML;</li>
 * <li>the detection with the Difference-of-Gaussian and with the scale space, as two labels: the classes of the two
 * dialogs with their fields set instead of the dialogs, then what {@code Interest_Point_Detection} does with them;
 * the dataset is saved after each (the points go to {@code interestpoints.zarr});</li>
 * <li>the registration: the methods of {@link Interest_Point_Registration} that the plugin calls after its dialogs,
 * with the parameter objects the dialogs fill: the descriptor matching that is invariant to translations, a
 * translation model, only overlapping views and only overlapping interest points, the first view fixed, the two-round
 * global optimisation; the dataset is saved;</li>
 * <li>the fusion as {@code Image_Fusion} sets it up after its dialog: {@link BoundingBoxMaximal} of all views,
 * {@link TransformVirtual#adjustAllTransforms}, {@link BlkAffineFusion#init}.</li>
 * </ol>
 * The dataset of the next step is always loaded from the XML the step before saved. What must hold after each step,
 * against the specimen and against the reference, is said with the methods that assert it: {@link #assertResaved},
 * {@link #assertDetections}, {@link #assertSameDetections}, {@link #assertOverlappingPoints},
 * {@link #assertRegistered}, {@link #assertFused}, {@link #assertSavedAndLoaded}.
 * <p>
 * No step of the pipeline shows a dialog, so it needs no display. {@link #pluginsByMacro} runs the detection and the
 * registration once more through their dialogs, answered by a macro.
 */
public class TestShearPipeline
{
	@TempDir
	Path tempDir;

	static final String UNIT = "um";

	/** the sigma of the beads in every direction, in world units (pixels of the finer lateral axis) */
	static final double SIGMA = 2.0;

	/** how far a bead is rendered, in sigmas (its value there is 4e-6 of its amplitude) */
	static final double REACH = 5.0;

	/** one bead per this many world px^3 where the tiles are; none lies closer than {@link #MIN_DISTANCE} to another */
	static final double BEAD_VOLUME = 4500;
	static final double MIN_DISTANCE = 10;

	/** the amplitudes of the beads above the background, which is between 60 and 180 */
	static final double MIN_AMPLITUDE = 800, MAX_AMPLITUDE = 1300;

	/** the resolution levels both resaves write (z is never downsampled, as the shear requires for these factors) */
	static final int[][] FACTORS = new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 4, 4, 1 } };

	/** the labels of the two detections */
	static final String DOG = "dog", SCALE_SPACE = "scalespace";

	static void log( final String message )
	{
		IOFunctions.println( "TestShearPipeline: " + message );
	}

	/** rounding half away from zero, as the integer shear of a level is rounded (written out here, not taken from the code) */
	static long roundShear( final double shear )
	{
		return ( long ) ( Math.signum( shear ) * Math.floor( Math.abs( shear ) + 0.5 ) );
	}

	// ------------------------------------------------------------------------------------------------------------
	// the specimen
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * A regular grid of samples of the specimen: sample (i, j, k) lies at
	 * {@code origin + step * ( i + shear x k, j + shear y k, k )}. A stack of a tile is such a grid (sheared for a raw
	 * stack), and so is a fused image.
	 */
	static class Grid
	{
		final double[] origin, step, shear;
		final long[] size;

		Grid( final double[] origin, final double[] step, final double[] shear, final long[] size )
		{
			this.origin = origin.clone();
			this.step = step.clone();
			this.shear = shear.clone();
			this.size = size.clone();
		}

		/** @return where the sample (i, j, k) lies in the specimen */
		double[] position( final double i, final double j, final double k )
		{
			return new double[] { origin[ 0 ] + step[ 0 ] * ( i + shear[ 0 ] * k ), origin[ 1 ] + step[ 1 ] * ( j + shear[ 1 ] * k ), origin[ 2 ] + step[ 2 ] * k };
		}

		/** @return the (fractional) sample that lies at a position of the specimen */
		double[] index( final double[] p )
		{
			final double k = ( p[ 2 ] - origin[ 2 ] ) / step[ 2 ];

			return new double[] { ( p[ 0 ] - origin[ 0 ] ) / step[ 0 ] - shear[ 0 ] * k, ( p[ 1 ] - origin[ 1 ] ) / step[ 1 ] - shear[ 1 ] * k, k };
		}

		/**
		 * @return how far inside the grid a position of the specimen lies: the smallest distance to one of its six
		 *         faces in world units along the axes of the grid (negative: outside), after the grid was made smaller
		 *         by {@code border} samples at both ends of every axis
		 */
		double depth( final double[] p, final long[] border )
		{
			final double[] index = index( p );
			double depth = Double.MAX_VALUE;

			for ( int d = 0; d < 3; ++d )
				depth = Math.min( depth, step[ d ] * Math.min( index[ d ] - border[ d ], size[ d ] - 1 - border[ d ] - index[ d ] ) );

			return depth;
		}

		/** @return the smallest and the largest coordinates of the samples in the specimen: the box around the grid */
		double[][] boundingBox()
		{
			final double[][] box = new double[][] { { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE }, { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE } };

			for ( int corner = 0; corner < 8; ++corner )
			{
				final double[] p = position( ( corner & 1 ) == 0 ? 0 : size[ 0 ] - 1, ( corner & 2 ) == 0 ? 0 : size[ 1 ] - 1, ( corner & 4 ) == 0 ? 0 : size[ 2 ] - 1 );

				for ( int d = 0; d < 3; ++d )
				{
					box[ 0 ][ d ] = Math.min( box[ 0 ][ d ], p[ d ] );
					box[ 1 ][ d ] = Math.max( box[ 1 ][ d ], p[ d ] );
				}
			}

			return box;
		}

		int numSamples()
		{
			return Util.safeInt( size[ 0 ] * size[ 1 ] * size[ 2 ] );
		}
	}

	/**
	 * The specimen: beads at random positions wherever a tile is (and a little around the tiles), on a background.
	 */
	static class Specimen
	{
		final double[][] beads;
		final double[] amplitudes;

		/** the background at a position: smooth (it changes over hundreds of pixels), 60 to 180 */
		static double background( final double x, final double y, final double z )
		{
			return 120 + 25 * Math.sin( x / 37.0 ) + 20 * Math.cos( y / 29.0 ) + 15 * Math.sin( z / 23.0 + 1 );
		}

		/**
		 * @param grids - the stacks of all tiles: a bead lies inside one of them or less than the reach of a bead outside
		 * @param seed - of the positions and amplitudes
		 */
		Specimen( final List< Grid > grids, final long seed )
		{
			final double[] min = new double[] { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE };
			final double[] max = new double[] { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
			final double margin = REACH * SIGMA;

			for ( final Grid grid : grids )
				for ( int d = 0; d < 3; ++d )
				{
					min[ d ] = Math.min( min[ d ], grid.boundingBox()[ 0 ][ d ] - margin );
					max[ d ] = Math.max( max[ d ], grid.boundingBox()[ 1 ][ d ] + margin );
				}

			final Random rnd = new Random( seed );
			final double boxVolume = ( max[ 0 ] - min[ 0 ] ) * ( max[ 1 ] - min[ 1 ] ) * ( max[ 2 ] - min[ 2 ] );

			final ArrayList< double[] > positions = new ArrayList<>();
			final ArrayList< Double > values = new ArrayList<>();
			final long[] none = new long[ 3 ];

			// random positions in the box around all tiles are tried until the region where the tiles are, whose volume is
			// the share of the tries that fell into it, has one bead per BEAD_VOLUME
			long tried = 0, inRegion = 0;

			while ( tried < 5000 || ( positions.size() < boxVolume * inRegion / tried / BEAD_VOLUME && tried < 100 * boxVolume / BEAD_VOLUME ) )
			{
				final double[] p = new double[ 3 ];

				for ( int d = 0; d < 3; ++d )
					p[ d ] = min[ d ] + rnd.nextDouble() * ( max[ d ] - min[ d ] );

				final double amplitude = MIN_AMPLITUDE + rnd.nextDouble() * ( MAX_AMPLITUDE - MIN_AMPLITUDE );

				++tried;

				boolean use = false;

				for ( final Grid grid : grids )
					use |= grid.depth( p, none ) > -margin;

				if ( !use )
					continue;

				++inRegion;

				for ( final double[] q : positions )
					use &= distance( p, q ) >= MIN_DISTANCE;

				if ( use )
				{
					positions.add( p );
					values.add( amplitude );
				}
			}

			this.beads = positions.toArray( new double[ 0 ][] );
			this.amplitudes = values.stream().mapToDouble( Double::doubleValue ).toArray();
		}

		/** @return the specimen at a position */
		double value( final double[] p )
		{
			double v = background( p[ 0 ], p[ 1 ], p[ 2 ] );

			for ( int b = 0; b < beads.length; ++b )
			{
				final double r2 = squareDistance( p, beads[ b ] );

				if ( r2 <= REACH * REACH * SIGMA * SIGMA )
					v += amplitudes[ b ] * Math.exp( -r2 / ( 2 * SIGMA * SIGMA ) );
			}

			return v;
		}

		/** @return the specimen at the samples of a grid, x fastest */
		float[] sample( final Grid g )
		{
			final int nx = ( int ) g.size[ 0 ], ny = ( int ) g.size[ 1 ], nz = ( int ) g.size[ 2 ];
			final float[] data = new float[ g.numSamples() ];

			IntStream.range( 0, nz ).parallel().forEach( k ->
			{
				int index = k * ny * nx;

				for ( int j = 0; j < ny; ++j )
					for ( int i = 0; i < nx; ++i )
						data[ index++ ] = ( float ) background( g.origin[ 0 ] + g.step[ 0 ] * ( i + g.shear[ 0 ] * k ), g.origin[ 1 ] + g.step[ 1 ] * ( j + g.shear[ 1 ] * k ), g.origin[ 2 ] + g.step[ 2 ] * k );
			} );

			final double reach = REACH * SIGMA;

			for ( int b = 0; b < beads.length; ++b )
			{
				final double[] bead = beads[ b ];
				final double centreK = ( bead[ 2 ] - g.origin[ 2 ] ) / g.step[ 2 ];

				for ( int k = ( int ) Math.max( 0, Math.ceil( centreK - reach / g.step[ 2 ] ) ); k <= Math.min( nz - 1, Math.floor( centreK + reach / g.step[ 2 ] ) ); ++k )
				{
					// the sample of this plane that is closest to the bead
					final double centreI = ( bead[ 0 ] - g.origin[ 0 ] ) / g.step[ 0 ] - g.shear[ 0 ] * k;
					final double centreJ = ( bead[ 1 ] - g.origin[ 1 ] ) / g.step[ 1 ] - g.shear[ 1 ] * k;
					final double dz = g.step[ 2 ] * ( k - centreK );

					for ( int j = ( int ) Math.max( 0, Math.ceil( centreJ - reach / g.step[ 1 ] ) ); j <= Math.min( ny - 1, Math.floor( centreJ + reach / g.step[ 1 ] ) ); ++j )
					{
						final double dy = g.step[ 1 ] * ( j - centreJ );

						for ( int i = ( int ) Math.max( 0, Math.ceil( centreI - reach / g.step[ 0 ] ) ); i <= Math.min( nx - 1, Math.floor( centreI + reach / g.step[ 0 ] ) ); ++i )
						{
							final double dx = g.step[ 0 ] * ( i - centreI );
							final double r2 = dx * dx + dy * dy + dz * dz;

							if ( r2 <= reach * reach )
								data[ ( k * ny + j ) * nx + i ] += ( float ) ( amplitudes[ b ] * Math.exp( -r2 / ( 2 * SIGMA * SIGMA ) ) );
						}
					}
				}
			}

			return data;
		}
	}

	static double squareDistance( final double[] a, final double[] b )
	{
		return ( a[ 0 ] - b[ 0 ] ) * ( a[ 0 ] - b[ 0 ] ) + ( a[ 1 ] - b[ 1 ] ) * ( a[ 1 ] - b[ 1 ] ) + ( a[ 2 ] - b[ 2 ] ) * ( a[ 2 ] - b[ 2 ] );
	}

	static double distance( final double[] a, final double[] b )
	{
		return Math.sqrt( squareDistance( a, b ) );
	}

	// ------------------------------------------------------------------------------------------------------------
	// the tiles
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * A layout of tiles of one stage-scanning acquisition: all tiles have the same raw size, pixel sizes and shear,
	 * and each has a place in the lattice of the scan (raw pixels in x and y, planes in z): raw pixel (x, y, z) of a
	 * tile at the lattice position (lx, ly, lz) holds the specimen at
	 * {@code cal * ( lx + x + sx ( lz + z ), ly + y + sy ( lz + z ), lz + z )}, where cal is the voxel size relative to
	 * the smallest one. A tile at (lx + w, ly, lz) lies beside the first one along x, a tile at (lx, ly, lz + d)
	 * continues its scan. What the dataset says about the position of a tile is off by its {@code error}.
	 */
	static class Layout
	{
		final String name;

		/** the format the resaves write */
		final StorageFormat format;

		/** the pixel sizes in x and y and the plane spacing along the optical axis */
		final double[] voxel;

		/** the shear in raw pixels per plane, along x and y */
		final double[] shear;

		/** the size of the raw stack of every tile */
		final long[] raw;

		/** per tile: where its raw pixel (0, 0, 0) lies in the lattice of the scan */
		final long[][] lattice;

		/** per tile: the error of its position in the dataset, in world units */
		final double[][] error;

		/** the voxel size relative to the smallest one: the scaling of the calibration */
		final double[] cal = new double[ 3 ];

		/** the integer shear of level 0 and the offset of the canvas that a negative one needs */
		final long[] integerShear = new long[ 2 ], canvasOffset = new long[ 2 ];

		Layout( final String name, final StorageFormat format, final double[] voxel, final double[] shear, final long[] raw, final long[][] lattice, final double[][] error )
		{
			this.name = name;
			this.format = format;
			this.voxel = voxel;
			this.shear = shear;
			this.raw = raw;
			this.lattice = lattice;
			this.error = error;

			final double min = Math.min( voxel[ 0 ], Math.min( voxel[ 1 ], voxel[ 2 ] ) );

			for ( int d = 0; d < 3; ++d )
				cal[ d ] = voxel[ d ] / min;

			for ( int d = 0; d < 2; ++d )
			{
				integerShear[ d ] = roundShear( shear[ d ] );
				canvasOffset[ d ] = integerShear[ d ] < 0 ? -integerShear[ d ] * ( raw[ 2 ] - 1 ) : 0;
			}
		}

		int numTiles()
		{
			return lattice.length;
		}

		/** the distance the stage moves between two planes: the z voxel size of the raw stacks before the resave knows better */
		double stageStep()
		{
			return Math.sqrt( shear[ 0 ] * voxel[ 0 ] * shear[ 0 ] * voxel[ 0 ] + shear[ 1 ] * voxel[ 1 ] * shear[ 1 ] * voxel[ 1 ] + voxel[ 2 ] * voxel[ 2 ] );
		}

		Tiles sheared()
		{
			return new Tiles( this, true );
		}

		Tiles reference()
		{
			return new Tiles( this, false );
		}
	}

	/**
	 * The tiles of a layout as one of the two datasets has them: as the raw sheared stacks, or as the reference, in
	 * which the stack of a tile is an ordinary one that holds the specimen in the bounding box of the sheared tile (on
	 * the pixel grid of its plane 0).
	 */
	static class Tiles
	{
		final Layout layout;
		final boolean sheared;

		/** the size of the stack of every tile, and its shear (none for the reference) */
		final long[] size;
		final double[] shear;

		Tiles( final Layout layout, final boolean sheared )
		{
			this.layout = layout;
			this.sheared = sheared;

			if ( sheared )
			{
				this.size = layout.raw;
				this.shear = layout.shear;
			}
			else
			{
				final long planes = layout.raw[ 2 ] - 1;

				this.size = new long[] {
						layout.raw[ 0 ] + ( long ) Math.ceil( Math.abs( layout.shear[ 0 ] ) * planes ),
						layout.raw[ 1 ] + ( long ) Math.ceil( Math.abs( layout.shear[ 1 ] ) * planes ),
						layout.raw[ 2 ] };
				this.shear = new double[ 2 ];
			}
		}

		String name()
		{
			return layout.name + ", " + ( sheared ? "sheared" : "reference" );
		}

		/** @return where pixel (0, 0, 0) of the stack of a tile truly lies in the specimen */
		double[] origin( final int tile )
		{
			final long[] l = layout.lattice[ tile ];
			final double[] origin = new double[] {
					layout.cal[ 0 ] * ( l[ 0 ] + layout.shear[ 0 ] * l[ 2 ] ),
					layout.cal[ 1 ] * ( l[ 1 ] + layout.shear[ 1 ] * l[ 2 ] ),
					layout.cal[ 2 ] * l[ 2 ] };

			// the reference starts where the sheared tile reaches furthest to the left
			if ( !sheared )
				for ( int d = 0; d < 2; ++d )
					origin[ d ] += layout.cal[ d ] * Math.floor( Math.min( 0, layout.shear[ d ] * ( layout.raw[ 2 ] - 1 ) ) );

			return origin;
		}

		/** @return where the dataset says pixel (0, 0, 0) of the stack of a tile lies before it is registered */
		double[] nominal( final int tile )
		{
			final double[] nominal = origin( tile );

			for ( int d = 0; d < 3; ++d )
				nominal[ d ] += layout.error[ tile ][ d ];

			return nominal;
		}

		/** @return the samples of the specimen that the stack of a tile holds */
		Grid grid( final int tile )
		{
			return new Grid( origin( tile ), layout.cal, shear, size );
		}

		/** @return the pixel of the view, as its image loader serves it, that holds a pixel of the stack: for a sheared tile the pixel of the canvas */
		double[] viewPixel( final double[] stack )
		{
			if ( !sheared )
				return stack.clone();

			return new double[] {
					stack[ 0 ] + layout.integerShear[ 0 ] * stack[ 2 ] + layout.canvasOffset[ 0 ],
					stack[ 1 ] + layout.integerShear[ 1 ] * stack[ 2 ] + layout.canvasOffset[ 1 ],
					stack[ 2 ] };
		}

		/** @return the pixel of the stack that a pixel of the view shows */
		double[] stackPixel( final double[] view )
		{
			if ( !sheared )
				return view.clone();

			return new double[] {
					view[ 0 ] - layout.integerShear[ 0 ] * view[ 2 ] - layout.canvasOffset[ 0 ],
					view[ 1 ] - layout.integerShear[ 1 ] * view[ 2 ] - layout.canvasOffset[ 1 ],
					view[ 2 ] };
		}

		/** @return the size of the image of a view: the canvas of a sheared tile */
		long[] viewSize()
		{
			if ( !sheared )
				return size.clone();

			return new long[] {
					size[ 0 ] + Math.abs( layout.integerShear[ 0 ] ) * ( size[ 2 ] - 1 ),
					size[ 1 ] + Math.abs( layout.integerShear[ 1 ] ) * ( size[ 2 ] - 1 ),
					size[ 2 ] };
		}

		/**
		 * @param more - added to the integer shear on a sheared axis
		 * @return the border of the stack that is not valid: the integer shear on a sheared axis (two neighbouring planes
		 *         of the canvas show raw pixels that far apart), nothing for the reference
		 */
		long[] border( final long more )
		{
			final long[] border = new long[ 3 ];

			if ( sheared )
				for ( int d = 0; d < 2; ++d )
					if ( layout.integerShear[ d ] != 0 )
						border[ d ] = Math.abs( layout.integerShear[ d ] ) + more;

			return border;
		}

		/**
		 * How far two tiles overlap, by what the dataset says about their positions before the registration: in the
		 * lattice of the scan every tile is a box along the axes (also a sheared one), so two tiles share a volume if
		 * their boxes overlap along all three axes.
		 *
		 * @return the smallest overlap of the three axes in world units; negative: the tiles are that far apart
		 */
		double overlap( final int a, final int b )
		{
			final double[] la = new Grid( new double[ 3 ], layout.cal, shear, size ).index( nominal( a ) );
			final double[] lb = new Grid( new double[ 3 ], layout.cal, shear, size ).index( nominal( b ) );

			double overlap = Double.MAX_VALUE;

			for ( int d = 0; d < 3; ++d )
				overlap = Math.min( overlap, layout.cal[ d ] * ( Math.min( la[ d ], lb[ d ] ) + size[ d ] - 1 - Math.max( la[ d ], lb[ d ] ) ) );

			return overlap;
		}

		/** @return the pairs of tiles that share a volume, as "a-b" with a &lt; b */
		Set< String > overlappingPairs()
		{
			final TreeSet< String > pairs = new TreeSet<>();

			for ( int a = 0; a < layout.numTiles(); ++a )
				for ( int b = a + 1; b < layout.numTiles(); ++b )
				{
					final double overlap = overlap( a, b );

					// far from the 3 px by which the test of the code is tolerant
					assertTrue( Math.abs( overlap ) > 8, name() + ": tiles " + a + " and " + b + " overlap by " + overlap + " px, which the layout should not leave to the tolerance of the overlap test" );

					if ( overlap > 0 )
						pairs.add( a + "-" + b );
				}

			return pairs;
		}

		/** @return whether the world bounding boxes of two tiles overlap by what the dataset says (for a sheared tile that is more than its volume) */
		boolean boundingBoxesOverlap( final int a, final int b )
		{
			final double[][] boxA = boundingBox( a ), boxB = boundingBox( b );

			for ( int d = 0; d < 3; ++d )
				if ( boxA[ 1 ][ d ] < boxB[ 0 ][ d ] || boxB[ 1 ][ d ] < boxA[ 0 ][ d ] )
					return false;

			return true;
		}

		/** @return min and max of the world bounding box of a tile at the position the dataset has for it */
		double[][] boundingBox( final int tile )
		{
			return new Grid( nominal( tile ), layout.cal, shear, size ).boundingBox();
		}
	}

	// ------------------------------------------------------------------------------------------------------------
	// the datasets and the steps
	// ------------------------------------------------------------------------------------------------------------

	static List< ViewId > views( final SpimData2 data )
	{
		final ArrayList< ViewId > views = new ArrayList<>();

		for ( final ViewId v : data.getSequenceDescription().getViewDescriptions().keySet() )
			views.add( new ViewId( v.getTimePointId(), v.getViewSetupId() ) );

		Collections.sort( views );

		return views;
	}

	static AffineTransform3D model( final SpimData2 data, final int setup )
	{
		final ViewRegistration r = data.getViewRegistrations().getViewRegistration( new ViewId( 0, setup ) );
		r.updateModel();

		return r.getModel().copy();
	}

	/**
	 * Writes the tiles as the dataset a user has before the resave: the stacks as an N5 in BigDataViewer's layout with
	 * one resolution level, and {@code dataset.xml} with one unsheared view setup per tile (the z voxel size of raw
	 * sheared stacks is the step of the stage) whose registration is the calibration and the position of the tile
	 * with its error as a translation.
	 *
	 * @return the XML
	 */
	static URI write( final Path dir, final Tiles tiles, final Specimen specimen ) throws Exception
	{
		Files.createDirectories( dir );

		final Layout layout = tiles.layout;
		final File n5File = dir.resolve( "raw.n5" ).toFile();
		final N5Writer n5 = URITools.instantiateN5Writer( StorageFormat.N5, n5File.toURI() );

		for ( int tile = 0; tile < layout.numTiles(); ++tile )
		{
			final float[] values = specimen.sample( tiles.grid( tile ) );
			final short[] stack = new short[ values.length ];

			for ( int i = 0; i < stack.length; ++i )
				stack[ i ] = ( short ) Math.round( values[ i ] );

			n5.createGroup( "setup" + tile );
			n5.setAttribute( "setup" + tile, "downsamplingFactors", new double[][] { { 1, 1, 1 } } );
			n5.setAttribute( "setup" + tile, "dataType", DataType.UINT16 );

			N5Utils.save( ArrayImgs.unsignedShorts( stack, tiles.size ), n5, "setup" + tile + "/timepoint0/s0", new int[] { 64, 64, 16 }, new GzipCompression( 1 ) );
		}

		n5.close();

		final double[] voxel = new double[] { layout.voxel[ 0 ], layout.voxel[ 1 ], tiles.sheared ? layout.stageStep() : layout.voxel[ 2 ] };
		final ArrayList< ViewSetup > setups = new ArrayList<>();

		for ( int tile = 0; tile < layout.numTiles(); ++tile )
			setups.add( new ViewSetup( tile, "tile " + tile, new FinalDimensions( tiles.size ), new FinalVoxelDimensions( UNIT, voxel ), new Tile( tile ), new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) ) );

		final SequenceDescription seq = new SequenceDescription( new TimePoints( Collections.singletonList( new TimePoint( 0 ) ) ), setups );
		seq.setImgLoader( new N5ImageLoader( n5File.toURI(), seq ) );

		final ViewRegistrations registrations = DatasetCreationUtils.createViewRegistrations( seq.getViewDescriptions(), Math.min( voxel[ 0 ], voxel[ 1 ] ) );

		for ( final ViewRegistration r : registrations.getViewRegistrations().values() )
		{
			final AffineTransform3D translation = new AffineTransform3D();
			translation.translate( tiles.nominal( r.getViewSetupId() ) );
			r.preconcatenateTransform( new ViewTransformAffine( "Translation", translation ) );
		}

		final SpimData2 data = new SpimData2( dir.toUri(), seq, registrations, new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
		final URI xml = dir.resolve( "dataset.xml" ).toUri();

		assertTrue( new XmlIoSpimData2().save( data, xml ) );

		return xml;
	}

	/**
	 * The resave of a dataset that was loaded from its XML, as the plugin runs it after its dialogs: the levels
	 * {@link #FACTORS}; for the sheared tiles the shear and the plane spacing of every view setup. It saves the new
	 * XML.
	 *
	 * @return the new XML
	 */
	static URI resave( final Path dir, final Tiles tiles, final URI inputXml ) throws Exception
	{
		Files.createDirectories( dir );

		final Layout layout = tiles.layout;
		final SpimData2 input = new XmlIoSpimData2().load( inputXml );
		final List< ViewId > views = views( input );

		final int[][] blockSizes = new int[ FACTORS.length ][];
		Arrays.fill( blockSizes, new int[] { 64, 64, 16 } );

		final ArrayList< Integer > setupIds = new ArrayList<>();
		for ( int tile = 0; tile < layout.numTiles(); ++tile )
			setupIds.add( tile );

		final ParametersResaveN5Api p = new ParametersResaveN5Api();

		p.xmlURI = dir.resolve( "dataset.xml" ).toUri();
		p.n5URI = dir.resolve( layout.format == StorageFormat.N5 ? "dataset.n5" : "dataset.ome.zarr" ).toUri();
		p.format = layout.format;
		p.compression = new GzipCompression( 1 );
		p.subdivisions = blockSizes;
		p.blockSizeFactor = new int[] { 2, 2, 1 };
		p.numCellCreatorThreads = 4;
		p.useSharding = layout.format == StorageFormat.ZARR;
		p.proposedMipmaps = ParametersResaveN5Api.createProposedMipMaps( FACTORS, blockSizes, setupIds );

		if ( tiles.sheared )
		{
			p.shear = new HashMap<>();
			p.planeSpacing = new HashMap<>();

			for ( final int setup : setupIds )
			{
				p.shear.put( setup, layout.shear.clone() );
				p.planeSpacing.put( setup, layout.voxel[ 2 ] );
			}
		}

		assertNotNull( Resave_N5Api.resaveN5( input, views, p, true, inputXml ), tiles.name() + ": the resave" );

		return p.xmlURI;
	}

	/**
	 * A detection of all views of a dataset that is loaded from its XML, and saved with the new label: the class of
	 * the detection's dialog with its fields set (full resolution, the anisotropy the dialog suggests, the intensity
	 * range of every view computed by the detection, the quadratic fit), then what {@code Interest_Point_Detection}
	 * does once the dialogs are answered.
	 */
	static void detect( final URI xml, final String label, final boolean scaleSpace ) throws Exception
	{
		final SpimData2 data = new XmlIoSpimData2().load( xml );
		final List< ViewId > views = views( data );

		// what the dialog suggests: the ratio of the calibration times 0.8
		final double anisotropy = DifferenceOfGUI.estimateAnisotropy( data.getSequenceDescription().getViewDescription( views.get( 0 ) ).getViewSetup().getVoxelSize() );

		final InterestPointDetectionGUI detection;

		if ( scaleSpace )
			detection = new ScaleSpaceGUI( data, views )
			{{
				localization = 1;
				downsampling = new long[] { 1, 1, 1 };
				anisotropyZ = anisotropy;
				minIntensity = maxIntensity = Double.NaN;

				// an initial blur below the scale of the beads (their response is largest at sigma 1.19 to 1.41, below the
				// dialog's initial blur of 1.6, from which on they are no extremum in scale: measured on these tiles and on
				// the same specimen as ordinary tiles alike), the steps and octaves of the dialog, and a
				// threshold between the beads (0.3 to 0.75) and the blobs that several beads form at coarser scales (up to 0.15)
				sigma = 1.0;
				threshold = 0.2;
				steps = 4;
				octaves = -1;
				detectFinestLevel = false;
				findMin = false;
				findMax = true;
			}};
		else
			detection = new DifferenceOfGaussianGUI( data, views )
			{{
				localization = 1;
				downsampling = new long[] { 1, 1, 1 };
				anisotropyZ = anisotropy;
				minIntensity = maxIntensity = Double.NaN;

				// the preset "Strong & small (beads)" of the dialog (the beads respond with 0.26 to 0.55)
				sigma = 1.8;
				threshold = 0.1;
				findMin = false;
				findMax = true;
			}};

		detection.preprocess();

		for ( final TimePoint tp : SpimData2.getAllTimePointsSorted( data, views ) )
		{
			final HashMap< ViewId, List< InterestPoint > > points = detection.findInterestPoints( tp );

			// (a view whose detection fails is logged and left out)
			assertEquals( views.size(), points.size(), label + ": views with detections" );
			assertTrue( InterestPointTools.addInterestPoints( data, label, points, detection.getParameters() ) );
		}

		assertTrue( new XmlIoSpimData2().save( data, xml ) );
	}

	/**
	 * The registration of all views of a dataset that is loaded from its XML, and saved: the methods
	 * {@code Interest_Point_Registration.register} calls after its dialogs, with the parameter objects the dialogs
	 * fill. Descriptor matching that is invariant to translations (RGLDM) with a translation model and the dialog's
	 * RANSAC, only overlapping views, only interest points that overlap the other view, the first view fixed, nothing
	 * mapped back, the two-round global optimisation.
	 *
	 * @param saved - is filled with what the dataset held when it was saved ({@link #describe})
	 * @return for every pair of views that was compared, as "a-b" with a &lt; b, the number of correspondences
	 */
	static Map< String, Integer > register( final URI xml, final String label, final StringBuilder saved ) throws Exception
	{
		final SpimData2 data = new XmlIoSpimData2().load( xml );
		final List< ViewId > viewIds = views( data );

		// the first dialog
		final BasicRegistrationParameters brp = new BasicRegistrationParameters();
		final HashMap< String, Double > labelAndWeight = new HashMap<>();
		labelAndWeight.put( label, 1.0 );

		brp.pwr = new RGLDMGUI()
		{{
			model = new TransformationModelGUI( 0 );
			parameters = new RGLDMParameters( model.getModel(), RGLDMParameters.differenceThreshold, 3.0, false, 100.0, 3, 3, DescriptorSearch.AUTO );
			ransacParams = new RANSACParameters( 5.0, 0.05, 12, 10000, false, 3.0, true );
		}};
		brp.registrationType = RegistrationType.TIMEPOINTS_INDIVIDUALLY;
		brp.overlapType = OverlapType.OVERLAPPING_ONLY;
		brp.interestPointOverlapType = InterestPointOverlapType.OVERLAPPING_ONLY;
		brp.labelMap = new HashMap<>();

		for ( final ViewId viewId : viewIds )
			brp.labelMap.put( viewId, labelAndWeight );

		// the second dialog: fix the first view, do not map back, "Two-Round: Handle unconnected tiles, DO NOT remove wrong links"
		final AdvancedRegistrationParameters arp = new AdvancedRegistrationParameters();

		arp.fixViewsIndex = 0;
		arp.mapBackIndex = 0;
		arp.globalOptParams = GlobalOptimizationParameters.getGlobalOptimizationParametersForSelection( 3, false );

		final Interest_Point_Registration registration = new Interest_Point_Registration();

		assertTrue( registration.filterRemainingViewIdsAndLabels( viewIds, brp.labelMap, data.getViewInterestPoints().getViewInterestPoints() ).isEmpty() );

		final Set< Group< ViewId > > groups = arp.getGroups( data, viewIds, brp.groupTiles, brp.groupIllums, brp.groupChannels );
		final PairwiseSetup< ViewId > setup = arp.pairwiseSetupInstance( brp.registrationType, viewIds, groups );

		Interest_Point_Registration.identifySubsets( setup, brp.getOverlapDetection( data ) );

		final FixMapBackParameters fmbp = registration.fixMapBackParameters( data.getSequenceDescription(), setup, arp.fixViewsIndex, arp.mapBackIndex, brp.registrationType );
		final GroupParameters gp = registration.groupingParameters( setup.getSubsets() );

		assertEquals( Collections.singleton( new ViewId( 0, 0 ) ), fmbp.fixedViews );

		assertTrue( registration.processRegistration(
				setup,
				data.getSequenceDescription().getViewSetups(),
				brp.pwr,
				gp.grouping,
				brp.interestPointOverlapType,
				gp.mergeDistance,
				fmbp.fixedViews,
				fmbp.model,
				fmbp.mapBackViews,
				data.getViewRegistrations().getViewRegistrations(),
				data.getSequenceDescription().getViewDescriptions(),
				data.getViewInterestPoints().getViewInterestPoints(),
				brp.labelMap,
				arp.globalOptParams,
				brp.matchAcrossLabels,
				true ) );

		final TreeMap< String, Integer > compared = new TreeMap<>();

		for ( final Pair< Pair< ViewId, ViewId >, ? extends PairwiseResult< ? > > result : registration.getStatistics() )
		{
			final int a = result.getA().getA().getViewSetupId(), b = result.getA().getB().getViewSetupId();

			assertNull( compared.put( Math.min( a, b ) + "-" + Math.max( a, b ), result.getB().getInliers().size() ), "a pair that was compared twice" );
		}

		assertTrue( new XmlIoSpimData2().save( data, xml ) );

		saved.append( describe( data ) );

		return compared;
	}

	/** a fused image: the pixels of a (downsampled) bounding box; pixel (x, y, z) lies at {@code downsampling * ( min + ( x, y, z ) )} of the specimen */
	static class Fused
	{
		final float[] data;
		final long[] min, dim;
		final int downsampling;

		Fused( final float[] data, final Interval box, final int downsampling )
		{
			this.data = data;
			this.min = box.minAsLongArray();
			this.dim = box.dimensionsAsLongArray();
			this.downsampling = downsampling;
		}

		/** the samples of the specimen at the pixels */
		Grid grid()
		{
			return new Grid( new double[] { downsampling * min[ 0 ], downsampling * min[ 1 ], downsampling * min[ 2 ] }, new double[] { downsampling, downsampling, downsampling }, new double[ 2 ], dim );
		}

		int index( final long x, final long y, final long z )
		{
			return ( int ) ( ( z * dim[ 1 ] + y ) * dim[ 0 ] + x );
		}
	}

	/**
	 * The fusion of all views of a dataset in a bounding box, set up as {@code Image_Fusion.fuse} does it after its
	 * dialog: the bounding box and the registrations scaled for the downsampling, 32 bit, linear interpolation.
	 */
	static Fused fuse( final SpimData2 data, final FusionType type, final Interval boundingBox, final int downsampling )
	{
		final List< ViewId > views = views( data );
		final double ds = downsampling == 1 ? Double.NaN : downsampling;

		final Interval box = FusionTools.createDownsampledBoundingBox( boundingBox, ds ).getA();
		final HashMap< ViewId, AffineTransform3D > registrations = TransformVirtual.adjustAllTransforms( views, data.getViewRegistrations().getViewRegistrations(), Double.NaN, ds );

		final BlockSupplier< FloatType > blocks = BlkAffineFusion.init(
				null,
				data.getSequenceDescription().getImgLoader(),
				views,
				registrations,
				data.getSequenceDescription().getViewDescriptions(),
				type,
				Double.NaN,
				1,
				null,
				box,
				new FloatType(),
				new int[] { 128, 128, 64 } ).threadSafe();

		final long[] dim = box.dimensionsAsLongArray();
		final float[] pixels = new float[ Util.safeInt( dim[ 0 ] * dim[ 1 ] * dim[ 2 ] ) ];
		final int planes = 16, plane = ( int ) ( dim[ 0 ] * dim[ 1 ] );

		IntStream.range( 0, ( int ) ( ( dim[ 2 ] + planes - 1 ) / planes ) ).parallel().forEach( i ->
		{
			final long z0 = ( long ) i * planes, z1 = Math.min( dim[ 2 ], z0 + planes ) - 1;
			final float[] part = new float[ ( int ) ( z1 - z0 + 1 ) * plane ];

			blocks.copy( new FinalInterval( new long[] { 0, 0, z0 }, new long[] { dim[ 0 ] - 1, dim[ 1 ] - 1, z1 } ), part );
			System.arraycopy( part, 0, pixels, ( int ) z0 * plane, part.length );
		} );

		return new Fused( pixels, box, downsampling );
	}

	// ------------------------------------------------------------------------------------------------------------
	// the layouts
	// ------------------------------------------------------------------------------------------------------------

	/**
	 * The tiles of both layouts in the lattice of the scan, for stacks of 128 pixels along x and 48 planes: tile 1 and
	 * tile 3 lie beside tile 0 along the sheared axis, to its right and to its left, and overlap it by 24 px (19%);
	 * tile 2 continues the scan of tile 0 and overlaps it by 9 planes (19%). The tiles 1 and 3 each share a corner
	 * with tile 2. The tiles 1 and 3 share no volume (they are 80 px apart), but their bounding boxes overlap, because
	 * the tiles lean.
	 */
	static final long[][] LATTICE = new long[][] { { 0, 0, 0 }, { 104, 0, 0 }, { 0, 0, 39 }, { -104, 0, 0 } };

	/**
	 * Equal pixel sizes in x and y (0.5 um, planes 0.8 um apart), a shear of 3.4 px per plane along x (integer shear
	 * 3, leftover 0.4), stacks of 128 x 160 x 48, resaved as N5.
	 */
	static Layout equalPixels()
	{
		return new Layout(
				"equal pixels",
				StorageFormat.N5,
				new double[] { 0.5, 0.5, 0.8 },
				new double[] { 3.4, 0 },
				new long[] { 128, 160, 48 },
				LATTICE,
				new double[][] { { 0, 0, 0 }, { 2.3, -1.7, 1.2 }, { -1.6, 2.4, -0.9 }, { -0.8, -2.9, 2.1 } } );
	}

	/**
	 * Pixels twice as large in y as in x (0.5 and 1 um, planes 0.8 um apart) on top of the shear, which is -2.6 px
	 * per plane along x (integer shear -3, leftover 0.4, and a canvas that is shifted), stacks of 128 x 80 x 48 (the
	 * same volume), resaved as OME-Zarr.
	 */
	static Layout unequalPixels()
	{
		return new Layout(
				"unequal pixels in x and y",
				StorageFormat.ZARR,
				new double[] { 0.5, 1.0, 0.8 },
				new double[] { -2.6, 0 },
				new long[] { 128, 80, 48 },
				LATTICE,
				new double[][] { { 0, 0, 0 }, { -2.1, 1.4, -1.3 }, { 1.9, -2.2, 0.7 }, { 1.2, 2.6, -1.8 } } );
	}

	/** @return a specimen for the tiles of a layout: beads wherever a sheared tile or a tile of the reference is */
	static Specimen specimen( final Layout layout, final long seed )
	{
		final ArrayList< Grid > grids = new ArrayList<>();

		for ( final Tiles tiles : new Tiles[] { layout.sheared(), layout.reference() } )
			for ( int tile = 0; tile < layout.numTiles(); ++tile )
				grids.add( tiles.grid( tile ) );

		return new Specimen( grids, seed );
	}

	@Test
	public void equalPixelSizes() throws Exception
	{
		pipeline( equalPixels(), 71 );
	}

	@Test
	public void unequalPixelSizesInXAndY() throws Exception
	{
		pipeline( unequalPixels(), 72 );
	}

	/**
	 * A limit of the detection in sheared views, which the registration of the pipeline meets (its side by side tiles
	 * end up 0.04 to 0.17 px from their true positions, mostly along z, where the tiles of the reference with their
	 * wide overlaps are exact to 0.001 px): the detections of beads near a slanted face are biased. Kept here as the
	 * assertion it breaks.
	 * <p>
	 * The mean error along z of the Difference-of-Gaussian detections of beads that lie 8 to 12 px from a slanted face
	 * (well inside the valid region, which ends 4 px from it) must be below 0.03 px, as it is for beads that far from
	 * the faces of the tiles of the reference, and for beads further inside. Measured in the sheared tiles of
	 * {@link #equalPixels()} (2026-11-17): -0.10 to -0.13 px at one slanted face and +0.11 to +0.13 px at the other
	 * (0.07 planes), 0.03 to 0.05 px along x; beads closer than 6 px are off the other way, by up to 0.4 px; beyond
	 * 12 px the error is below 0.01 px.
	 */
	@Test
	@Disabled( "The detections of beads within about 12 px of a slanted face of a sheared view are biased by 0.1 to 0.4 px along z: the Gaussians of the detection reach about four planes up and down, "
			+ "over which a slanted face moves by four integer shears, and near it they are computed from the valid pixels only. It matters where tiles overlap by little more than that; not a bug of one line." )
	public void detectionsNearSlantedFaces() throws Exception
	{
		final Layout layout = equalPixels();
		final Specimen specimen = specimen( layout, 71 );

		for ( final Tiles tiles : new Tiles[] { layout.reference(), layout.sheared() } )
		{
			final Path dir = tempDir.resolve( tiles.sheared ? "faces-sheared" : "faces-reference" );
			final URI xml = resave( dir, tiles, write( dir.resolve( "raw" ), tiles, specimen ) );

			detect( xml, DOG, false );

			final SpimData2 data = new XmlIoSpimData2().load( xml );

			for ( int tile = 0; tile < layout.numTiles(); ++tile )
			{
				final Grid grid = tiles.grid( tile );
				final AffineTransform3D model = model( data, tile );

				// the sum of the errors along x and z and the number of beads: 8 to 12 px from the left face, from the right face, further inside
				final double[][] sums = new double[ 3 ][ 3 ];

				for ( final InterestPoint point : points( data, tile, DOG ) )
				{
					final double[] position = new double[ 3 ];
					model.apply( point.getL(), position );

					for ( int d = 0; d < 3; ++d )
						position[ d ] -= layout.error[ tile ][ d ];

					final double[] bead = specimen.beads[ nearest( specimen.beads, position ) ];
					final double[] index = grid.index( bead );

					// a bead that was found, away from the other four faces
					if ( distance( bead, position ) > 1 || grid.step[ 1 ] * Math.min( index[ 1 ], tiles.size[ 1 ] - 1 - index[ 1 ] ) < 12 || grid.step[ 2 ] * Math.min( index[ 2 ], tiles.size[ 2 ] - 1 - index[ 2 ] ) < 12 )
						continue;

					final double left = grid.step[ 0 ] * index[ 0 ], right = grid.step[ 0 ] * ( tiles.size[ 0 ] - 1 - index[ 0 ] );
					final int where = left >= 8 && left <= 12 ? 0 : right >= 8 && right <= 12 ? 1 : Math.min( left, right ) > 16 ? 2 : -1;

					if ( where >= 0 )
					{
						sums[ where ][ 0 ] += position[ 0 ] - bead[ 0 ];
						sums[ where ][ 1 ] += position[ 2 ] - bead[ 2 ];
						sums[ where ][ 2 ] += 1;
					}
				}

				final String name = tiles.name() + ", tile " + tile;

				log( name + ": mean error (x, z) of the detections of beads 8 to 12 px from the left face (" + sums[ 0 ][ 0 ] / sums[ 0 ][ 2 ] + ", " + sums[ 0 ][ 1 ] / sums[ 0 ][ 2 ] + ") px, " + ( int ) sums[ 0 ][ 2 ] + " beads; " +
						"from the right face (" + sums[ 1 ][ 0 ] / sums[ 1 ][ 2 ] + ", " + sums[ 1 ][ 1 ] / sums[ 1 ][ 2 ] + ") px, " + ( int ) sums[ 1 ][ 2 ] + " beads; " +
						"further inside (" + sums[ 2 ][ 0 ] / sums[ 2 ][ 2 ] + ", " + sums[ 2 ][ 1 ] / sums[ 2 ][ 2 ] + ") px, " + ( int ) sums[ 2 ][ 2 ] + " beads" );

				for ( int where = 0; where < 3; ++where )
				{
					assertTrue( sums[ where ][ 2 ] >= 3, name + ": beads" );
					assertEquals( 0.0, sums[ where ][ 1 ] / sums[ where ][ 2 ], 0.03, name + ": the mean error along z of the detections " + ( where == 0 ? "near the left face" : where == 1 ? "near the right face" : "inside" ) );
				}
			}
		}
	}

	/** runs a step of a plugin as a macro does: ImageJ hands the options to threads named "Run$_..." and shows no dialog */
	static boolean byMacro( final String options, final Callable< Boolean > step ) throws Exception
	{
		final Boolean[] result = new Boolean[ 1 ];
		final Throwable[] failure = new Throwable[ 1 ];

		final Thread thread = new Thread( () ->
		{
			try
			{
				Macro.setOptions( options );
				result[ 0 ] = step.call();
			}
			catch ( final Throwable t )
			{
				failure[ 0 ] = t;
			}
			finally
			{
				Macro.setOptions( null );
			}
		}, "Run$_pipeline" );

		thread.start();
		thread.join();

		if ( failure[ 0 ] != null )
			throw new AssertionError( "the plugin failed for '" + options + "'", failure[ 0 ] );

		return result[ 0 ];
	}

	/**
	 * The detections of a label of a sheared tile against the beads, where the pipeline has no say about how they were
	 * made: every detection lies inside the footprint and within {@code beadDistance} px of a bead.
	 *
	 * @param border - how far (in pixels of the stack, on top of the integer shear at the slanted faces) the valid
	 * 		region of the detection ends inside the stack
	 * @param tolerance - how close to its bead a detection must be to count
	 * @return how many beads lie {@link #INSIDE} px inside the valid region, how many of them were detected, and the sum
	 * 		of the distances of those
	 */
	static double[] detected( final SpimData2 data, final Tiles tiles, final Specimen specimen, final int tile, final String label, final long border, final double tolerance, final double beadDistance )
	{
		final String name = tiles.name() + ", tile " + tile + ", '" + label + "'";
		final AffineTransform3D model = model( data, tile );
		final List< InterestPoint > points = points( data, tile, label );
		final double[][] positions = new double[ points.size() ][ 3 ];

		for ( int i = 0; i < positions.length; ++i )
		{
			final double[] l = points.get( i ).getL();
			model.apply( l, positions[ i ] );

			for ( int d = 0; d < 3; ++d )
				positions[ i ][ d ] -= tiles.layout.error[ tile ][ d ];

			final double[] stack = tiles.stackPixel( new double[] { Math.round( l[ 0 ] ), Math.round( l[ 1 ] ), Math.round( l[ 2 ] ) } );

			for ( int d = 0; d < 3; ++d )
				assertTrue( stack[ d ] >= 0 && stack[ d ] <= tiles.size[ d ] - 1, name + ": a detection outside the footprint, at " + Util.printCoordinates( stack ) + " of the stack" );

			final double distance = distance( positions[ i ], specimen.beads[ nearest( specimen.beads, positions[ i ] ) ] );

			assertTrue( distance <= beadDistance, name + ": a detection that is no bead, at " + Util.printCoordinates( stack ) + " of the stack, " + distance + " px from the closest bead" );
		}

		final Grid grid = tiles.grid( tile );
		final double[] result = new double[ 3 ];

		for ( final double[] bead : specimen.beads )
			if ( grid.depth( bead, tiles.border( border ) ) >= INSIDE )
			{
				++result[ 0 ];

				final double distance = positions.length == 0 ? Double.MAX_VALUE : distance( bead, positions[ nearest( positions, bead ) ] );

				if ( distance <= tolerance )
				{
					++result[ 1 ];
					result[ 2 ] += distance;
				}
			}

		log( name + ": " + positions.length + " detections, " + ( int ) result[ 1 ] + " of the " + ( int ) result[ 0 ] + " beads inside the valid region found within " + tolerance + " px (mean " + result[ 2 ] / Math.max( 1, result[ 1 ] ) + " px)" );

		return result;
	}

	/**
	 * The detection and the registration of the sheared tiles once more, as a macro runs the plugins (skipped without
	 * a display, which ImageJ's dialogs need also when a macro answers them): {@code Interest_Point_Detection} and
	 * {@code Interest_Point_Registration} from their first dialog to the saved XML.
	 * <ul>
	 * <li>The Difference-of-Gaussian with the preset for strong beads and the tiles grouped, as its dialog suggests for
	 * tiles (one intensity range for all of them, taken from the coarsest level of the raw stacks below the canvases),
	 * at full resolution: the beads are found as in {@link #pipeline}.</li>
	 * <li>The same at the resolution the dialog suggests, the second level, (2,2,1). There the canvas of these tiles
	 * is skewed by 20.6 degrees (its integer shear is 2 level pixels, which are 4 raw pixels, for a shear of 3.4),
	 * above the limit of the detection, which therefore opens level 0 and halves it. The beads are one pixel wide
	 * then: at least 90% of those inside the valid region are found within 1 px. (They are not used for the
	 * registration: of the 24 px two tiles share, the halved image and its neighbours leave too few points that both
	 * tiles have.)</li>
	 * <li>The registration with the points of full resolution, with the choices of {@link #register}: the tiles are
	 * where they truly are within {@link #REGISTRATION_TOLERANCE} px.</li>
	 * </ul>
	 * The history of the dataset names the three plugins that made it.
	 */
	@Test
	public void pluginsByMacro() throws Exception
	{
		assumeFalse( GraphicsEnvironment.isHeadless() );

		final Layout layout = equalPixels();
		final Tiles tiles = layout.sheared();
		final Specimen specimen = specimen( layout, 71 );
		final Path dir = tempDir.resolve( "macro" );
		final URI xml = resave( dir, tiles, write( dir.resolve( "raw" ), tiles, specimen ) );

		// what the dialogs remember
		final int algorithm = Interest_Point_Detection.defaultAlgorithm;
		final boolean setMinMax = Interest_Point_Detection.defaultSetMinMax, groupTiles = Interest_Point_Detection.defaultGroupTiles;
		final String defaultLabel = Interest_Point_Detection.defaultLabel;
		final int localization = DifferenceOfGUI.defaultLocalization, brightness = DifferenceOfGUI.defaultBrightness, resolutionIndex = DifferenceOfGUI.defaultResolutionIndex, filter = DifferenceOfGUI.defaultFilterChoice;
		final boolean manual = DifferenceOfGUI.defaultManual, sameMinMax = DifferenceOfGUI.defaultSameMinMax, overlappingOnly = DifferenceOfGUI.defaultOverlappingOnly;
		final double anisotropyZ = DifferenceOfGUI.defaultAnisotropyZ, anisotropyCalibration = DifferenceOfGUI.defaultAnisotropyCalibration;
		final int computeOn = DifferenceOfGaussianGUI.defaultComputationChoiceIndex;

		final int regAlgorithm = Interest_Point_Registration.defaultAlgorithm, regLabel = Interest_Point_Registration.defaultLabel;
		final int overlap = Interest_Point_Registration.defaultOverlapType, ipOverlap = Interest_Point_Registration.defaultInterestpointOverlapType;
		final boolean regTiles = Interest_Point_Registration.defaultGroupTiles, regIllums = Interest_Point_Registration.defaultGroupIllums, regChannels = Interest_Point_Registration.defaultGroupChannels;
		final int fixViews = Interest_Point_Registration.defaultFixViews, mapBack = Interest_Point_Registration.defaultMapBack;
		final int model = RGLDMGUI.defaultModel, search = RGLDMGUI.defaultSearch;
		final boolean regularize = RGLDMGUI.defaultRegularize, limitRadius = RGLDMParameters.defaultLimitSearchRadius;
		final int neighbors = RGLDMParameters.numNeighbors, redundancy = RGLDMParameters.redundancy;
		final double ratio = RGLDMParameters.ratioOfDistance, radius = RGLDMParameters.defaultSearchRadius, epsilon = RANSACParameters.max_epsilon;
		final int minMatches = PairwiseGUI.defaultMinNumMatches, iterations = PairwiseGUI.defaultRANSACIterationChoice;
		final boolean multiConsensus = PairwiseGUI.defaultMultiConsensus, advancedRANSAC = PairwiseGUI.defaultAdvancedRANSAC;
		final int globalOpt = GlobalOptimizationParameters.defaultSimple;
		final boolean prealign = GlobalOptimizationParameters.defaultPrealign;

		try
		{
			//
			// the detection: the first dialog (method, label, grouping), the dialog of the method; the dataset is saved
			//
			final SpimData2 loaded = new XmlIoSpimData2().load( xml );
			final String[] levels = DifferenceOfGUI.resolutionChoices( DownsampleTools.availableDownsamplings( loaded, new ViewId( 0, 0 ) ), loaded.getSequenceDescription().getViewSetups().get( 0 ).getVoxelSize() );

			// the levels of the resave and the manual entry
			assertEquals( FACTORS.length + 1, levels.length );
			assertTrue( levels[ 0 ].startsWith( "1, 1, 1" ) && levels[ 1 ].startsWith( "2, 2, 1" ), Arrays.toString( levels ) );

			final String[] labels = new String[] { "beads", "halved" };

			for ( int level = 0; level < 2; ++level )
			{
				final SpimData2 toDetect = new XmlIoSpimData2().load( xml );
				final String label = labels[ level ];

				assertTrue( byMacro(
						"type_of_interest_point_detection=Difference-of-Gaussian label_interest_points=" + label + " group_tiles " +
						"subpixel_localization=[3-dimensional quadratic fit] interest_point_specification=[Strong & small (beads)] resolution=[" + levels[ level ] + "] anisotropy_z=1.28 " +
						"filter_interest_points=[Do not filter interest points] compute_on=[CPU (Java)]",
						() -> new Interest_Point_Detection().detectInterestPoints( toDetect, views( toDetect ), "dataset.xml", true ) ), "the detection of '" + label + "'" );

				final SpimData2 detected = new XmlIoSpimData2().load( xml );

				for ( int tile = 0; tile < layout.numTiles(); ++tile )
				{
					final String parameters = detected.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, tile ) ).getInterestPointList( label ).getParameters();
					final int f = level + 1;

					assertTrue( parameters.startsWith( "DOG s=1.8 t=0.1 " ) && parameters.contains( " downsampleX=" + f + " downsampleY=" + f + " downsampleZ=1 anisotropy=1.28 " ) && parameters.contains( " groupTiles=true " ), label + ": " + parameters );

					// at full resolution as in the pipeline; the halved image is valid two pixels less far, and the beads that
					// the first and last plane cut are found up to 4 px off
					final double[] found = level == 0 ?
							detected( detected, tiles, specimen, tile, label, 1, DETECTION_TOLERANCE, 2 ) :
							detected( detected, tiles, specimen, tile, label, 3, 1, 4 );

					assertTrue( found[ 0 ] >= 100 && found[ 1 ] >= ( level == 0 ? DETECTED : 0.9 ) * found[ 0 ], label + ", tile " + tile + ": " + found[ 1 ] + " of the " + found[ 0 ] + " beads inside the valid region were found" );
				}
			}

			//
			// the registration: the basic dialog, the dialog of the method and of the global optimisation; the dataset is saved
			//
			final SpimData2 toRegister = new XmlIoSpimData2().load( xml );

			assertTrue( byMacro(
					"registration_algorithm=[" + new RGLDMGUI().getDescription() + "] registration_in_between_views=[" + BasicRegistrationParameters.overlapChoices[ 1 ] + "] " +
					"interest_point_inclusion=[" + BasicRegistrationParameters.interestpointOverlapChoices[ 1 ] + "] interest_points=beads " +
					"fix_views=[" + FixMapBackParameters.fixViewsChoice[ 0 ] + "] map_back_views=[" + FixMapBackParameters.mapBackChoice[ 0 ] + "] " +
					"transformation=Translation number_of_neighbors=3 redundancy=3 significance=3 search_radius=100 descriptor_search=Automatic " +
					"allowed_error_for_ransac=5 minmal_number_of_inliers=12 ransac_iterations=[Normal (10,000)] " +
					"global_optimization_strategy=[Two-Round: Handle unconnected tiles, DO NOT remove wrong links]",
					() -> new Interest_Point_Registration().register( toRegister, views( toRegister ), "dataset.xml", true ) ), "the registration" );

			final SpimData2 registered = new XmlIoSpimData2().load( xml );
			final double[] fixed = new double[ 3 ];
			model( registered, 0 ).apply( tiles.viewPixel( new double[ 3 ] ), fixed );

			for ( int tile = 0; tile < layout.numTiles(); ++tile )
			{
				final double[] position = new double[ 3 ], difference = new double[ 3 ];
				model( registered, tile ).apply( tiles.viewPixel( new double[ 3 ] ), position );

				for ( int d = 0; d < 3; ++d )
					difference[ d ] = ( position[ d ] - fixed[ d ] ) - ( tiles.origin( tile )[ d ] - tiles.origin( 0 )[ d ] );

				final double off = distance( difference, new double[ 3 ] );

				log( tiles.name() + ", by macro, tile " + tile + ": " + off + " px from its true position " + Util.printCoordinates( difference ) );

				assertTrue( off <= REGISTRATION_TOLERANCE, "by macro, tile " + tile + " is " + off + " px from its true position after the registration" );
			}

			// what the plugins recorded on the way is in the XML: the resave with the shear, the detections, the registration
			final List< String > actions = new ArrayList<>();
			registered.getActionHistory().getRecords().forEach( record -> actions.add( record.getActionId() ) );

			assertEquals( Arrays.asList( "resave", "detect-interestpoints", "detect-interestpoints", "register-interestpoints" ), actions );
			assertEquals( "0-3=3.4", registered.getActionHistory().getRecords().get( 0 ).getParams().get( "shearX" ) );
		}
		finally
		{
			Interest_Point_Detection.defaultAlgorithm = algorithm;
			Interest_Point_Detection.defaultSetMinMax = setMinMax;
			Interest_Point_Detection.defaultGroupTiles = groupTiles;
			Interest_Point_Detection.defaultLabel = defaultLabel;
			DifferenceOfGUI.defaultLocalization = localization;
			DifferenceOfGUI.defaultBrightness = brightness;
			DifferenceOfGUI.defaultResolutionIndex = resolutionIndex;
			DifferenceOfGUI.defaultFilterChoice = filter;
			DifferenceOfGUI.defaultManual = manual;
			DifferenceOfGUI.defaultSameMinMax = sameMinMax;
			DifferenceOfGUI.defaultOverlappingOnly = overlappingOnly;
			DifferenceOfGUI.defaultAnisotropyZ = anisotropyZ;
			DifferenceOfGUI.defaultAnisotropyCalibration = anisotropyCalibration;
			DifferenceOfGaussianGUI.defaultComputationChoiceIndex = computeOn;

			Interest_Point_Registration.defaultAlgorithm = regAlgorithm;
			Interest_Point_Registration.defaultLabel = regLabel;
			Interest_Point_Registration.defaultOverlapType = overlap;
			Interest_Point_Registration.defaultInterestpointOverlapType = ipOverlap;
			Interest_Point_Registration.defaultGroupTiles = regTiles;
			Interest_Point_Registration.defaultGroupIllums = regIllums;
			Interest_Point_Registration.defaultGroupChannels = regChannels;
			Interest_Point_Registration.defaultFixViews = fixViews;
			Interest_Point_Registration.defaultMapBack = mapBack;
			RGLDMGUI.defaultModel = model;
			RGLDMGUI.defaultSearch = search;
			RGLDMGUI.defaultRegularize = regularize;
			RGLDMParameters.defaultLimitSearchRadius = limitRadius;
			RGLDMParameters.numNeighbors = neighbors;
			RGLDMParameters.redundancy = redundancy;
			RGLDMParameters.ratioOfDistance = ratio;
			RGLDMParameters.defaultSearchRadius = radius;
			RANSACParameters.max_epsilon = epsilon;
			PairwiseGUI.defaultMinNumMatches = minMatches;
			PairwiseGUI.defaultRANSACIterationChoice = iterations;
			PairwiseGUI.defaultMultiConsensus = multiConsensus;
			PairwiseGUI.defaultAdvancedRANSAC = advancedRANSAC;
			GlobalOptimizationParameters.defaultSimple = globalOpt;
			GlobalOptimizationParameters.defaultPrealign = prealign;
		}
	}

	// ------------------------------------------------------------------------------------------------------------
	// the pipeline and what must hold after each step
	// ------------------------------------------------------------------------------------------------------------

	void pipeline( final Layout layout, final long seed ) throws Exception
	{
		final long start = System.currentTimeMillis();

		final Tiles[] both = new Tiles[] { layout.sheared(), layout.reference() };
		final Specimen specimen = specimen( layout, seed );

		log( layout.name + ": " + specimen.beads.length + " beads, " + layout.numTiles() + " tiles of " + Util.printCoordinates( layout.raw ) + " (reference " + Util.printCoordinates( both[ 1 ].size ) + ")" );

		final URI[] xml = new URI[ 2 ];
		final StringBuilder[] saved = new StringBuilder[] { new StringBuilder(), new StringBuilder() };

		// per dataset, tile and label: where the detections lie in the specimen
		final List< Map< String, List< double[][] > > > detections = new ArrayList<>();

		for ( int i = 0; i < 2; ++i )
		{
			final Tiles tiles = both[ i ];
			final Path dir = tempDir.resolve( layout.format + ( tiles.sheared ? "-sheared" : "-reference" ) );

			//
			// the dataset as the user has it, and the resave
			//
			long time = System.currentTimeMillis();

			xml[ i ] = resave( dir, tiles, write( dir.resolve( "raw" ), tiles, specimen ) );
			assertResaved( new XmlIoSpimData2().load( xml[ i ] ), tiles, specimen );

			log( tiles.name() + ": written and resaved in " + ( System.currentTimeMillis() - time ) + " ms" );

			//
			// the two detections
			//
			time = System.currentTimeMillis();
			detect( xml[ i ], DOG, false );
			log( tiles.name() + ": Difference-of-Gaussian in " + ( System.currentTimeMillis() - time ) + " ms" );

			time = System.currentTimeMillis();
			detect( xml[ i ], SCALE_SPACE, true );
			log( tiles.name() + ": scale space in " + ( System.currentTimeMillis() - time ) + " ms" );

			detections.add( assertDetections( new XmlIoSpimData2().load( xml[ i ] ), tiles, specimen ) );

			//
			// the registration
			//
			assertOverlappingPoints( new XmlIoSpimData2().load( xml[ i ] ), tiles, DOG );

			time = System.currentTimeMillis();
			final Map< String, Integer > compared = register( xml[ i ], DOG, saved[ i ] );
			log( tiles.name() + ": registered in " + ( System.currentTimeMillis() - time ) + " ms" );

			assertRegistered( new XmlIoSpimData2().load( xml[ i ] ), tiles, compared );
		}

		assertSameDetections( both[ 0 ], specimen, detections.get( 0 ), detections.get( 1 ) );

		//
		// the fusion
		//
		final long time = System.currentTimeMillis();
		assertFused( new XmlIoSpimData2().load( xml[ 0 ] ), new XmlIoSpimData2().load( xml[ 1 ] ), both[ 0 ], specimen );
		log( layout.name + ": fused and compared in " + ( System.currentTimeMillis() - time ) + " ms" );

		//
		// the XML at the end
		//
		for ( int i = 0; i < 2; ++i )
			assertSavedAndLoaded( xml[ i ], both[ i ], saved[ i ].toString() );

		log( layout.name + ": " + ( System.currentTimeMillis() - start ) + " ms" );
	}

	/**
	 * After the resave, loaded from the XML. Sheared tiles: the image loader that serves the canvas over the loader of
	 * the container, the shear and the raw size on every view setup, the canvas as its size, the plane spacing as its
	 * z voxel size, the translation kept and the calibration rebuilt with the leftover and the offset of the canvas;
	 * raw pixels lie where the specimen has their value: at the position the dataset had for the tile; the rest of the
	 * canvas is 0. Reference: an ordinary dataset. Both have the levels {@link #FACTORS}, and the resave in their
	 * history.
	 */
	static void assertResaved( final SpimData2 data, final Tiles tiles, final Specimen specimen )
	{
		final Layout layout = tiles.layout;
		final ImgLoader loader = ( ImgLoader ) data.getSequenceDescription().getImgLoader();
		final Class< ? > container = layout.format == StorageFormat.N5 ? N5ImageLoader.class : AllenOMEZarrLoader.class;

		if ( tiles.sheared )
		{
			assertEquals( ShearViewerImgLoader.class, loader.getClass(), tiles.name() );
			assertEquals( container, ( ( ShearViewerImgLoader ) loader ).getUnderlyingImgLoader().getClass(), tiles.name() );
		}
		else
		{
			assertEquals( container, loader.getClass(), tiles.name() );
		}

		assertEquals( layout.numTiles(), data.getSequenceDescription().getViewSetupsOrdered().size() );

		// the history of the dataset: the resave, with the shear and the plane spacing of all view setups
		final String allSetups = "0-" + ( layout.numTiles() - 1 ) + "=";

		assertEquals( 1, data.getActionHistory().size(), tiles.name() );
		assertEquals( "resave", data.getActionHistory().getRecords().get( 0 ).getActionId() );
		assertEquals( tiles.sheared ? allSetups + layout.shear[ 0 ] : null, data.getActionHistory().getRecords().get( 0 ).getParams().get( "shearX" ), tiles.name() );
		assertEquals( tiles.sheared ? allSetups + layout.voxel[ 2 ] : null, data.getActionHistory().getRecords().get( 0 ).getParams().get( "planeSpacing" ), tiles.name() );

		final long[] n = layout.integerShear, offset = layout.canvasOffset;
		final Random rnd = new Random( 5 );

		for ( int tile = 0; tile < layout.numTiles(); ++tile )
		{
			final String name = tiles.name() + ", tile " + tile;
			final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( tile );
			final Shear shear = Shear.of( setup );

			assertArrayEquals( layout.voxel, setup.getVoxelSize().dimensionsAsDoubleArray(), 0.0, name + ": the voxel size (z: the plane spacing)" );
			assertArrayEquals( tiles.viewSize(), setup.getSize().dimensionsAsLongArray(), name + ": the size of the view" );

			if ( tiles.sheared )
			{
				assertNotNull( shear, name + " has no shear" );
				assertEquals( layout.shear[ 0 ], shear.getShearX(), 0.0, name );
				assertEquals( layout.shear[ 1 ], shear.getShearY(), 0.0, name );
				assertArrayEquals( layout.raw, shear.getRawSize(), name );
			}
			else
			{
				assertNull( shear, name );
			}

			// the registration: the position kept, the calibration with the leftover
			final List< ViewTransform > list = data.getViewRegistrations().getViewRegistration( new ViewId( 0, tile ) ).getTransformList();
			final double[] nominal = tiles.nominal( tile );
			final double[] cal = layout.cal;

			assertEquals( 2, list.size(), name );
			assertEquals( "Translation", list.get( 0 ).getName() );
			assertEquals( "calibration", list.get( 1 ).getName() );
			assertArrayEquals( new double[] { 1, 0, 0, nominal[ 0 ], 0, 1, 0, nominal[ 1 ], 0, 0, 1, nominal[ 2 ] }, list.get( 0 ).asAffine3D().getRowPackedCopy(), 0.0, name + ": the translation" );

			final double[] calibration = tiles.sheared ?
					new double[] {
							cal[ 0 ], 0, cal[ 0 ] * ( layout.shear[ 0 ] - n[ 0 ] ), -cal[ 0 ] * offset[ 0 ],
							0, cal[ 1 ], cal[ 1 ] * ( layout.shear[ 1 ] - n[ 1 ] ), -cal[ 1 ] * offset[ 1 ],
							0, 0, cal[ 2 ], 0 } :
					new double[] { cal[ 0 ], 0, 0, 0, 0, cal[ 1 ], 0, 0, 0, 0, cal[ 2 ], 0 };

			assertArrayEquals( calibration, list.get( 1 ).asAffine3D().getRowPackedCopy(), 1e-12, name + ": the calibration" );

			// the levels
			final double[][] resolutions = ( ( bdv.ViewerImgLoader ) loader ).getSetupImgLoader( tile ).getMipmapResolutions();
			assertEquals( FACTORS.length, resolutions.length, name );

			for ( int level = 0; level < FACTORS.length; ++level )
				assertArrayEquals( new double[] { FACTORS[ level ][ 0 ], FACTORS[ level ][ 1 ], FACTORS[ level ][ 2 ] }, resolutions[ level ], 0.0, name );

			// pixels of the stack: the pixel of the view that shows them, where the registration puts it, and its value
			@SuppressWarnings( "unchecked" )
			final RandomAccessibleInterval< UnsignedShortType > image = ( RandomAccessibleInterval< UnsignedShortType > ) loader.getSetupImgLoader( tile ).getImage( 0 );
			final AffineTransform3D model = model( data, tile );
			final Grid grid = tiles.grid( tile );

			assertArrayEquals( tiles.viewSize(), image.dimensionsAsLongArray(), name + ": the image" );

			for ( int i = 0; i < 300; ++i )
			{
				// the corners first
				final double[] stack = new double[ 3 ];

				for ( int d = 0; d < 3; ++d )
					stack[ d ] = i < 8 ? ( ( i & ( 1 << d ) ) == 0 ? 0 : tiles.size[ d ] - 1 ) : rnd.nextInt( ( int ) tiles.size[ d ] );

				final double[] view = tiles.viewPixel( stack );
				final double[] world = new double[ 3 ];
				model.apply( view, world );

				// where the dataset has the tile, which is where the specimen has the value of the pixel but for the error of the position
				final double[] truth = grid.position( stack[ 0 ], stack[ 1 ], stack[ 2 ] );
				final double[] expected = new double[] { truth[ 0 ] + layout.error[ tile ][ 0 ], truth[ 1 ] + layout.error[ tile ][ 1 ], truth[ 2 ] + layout.error[ tile ][ 2 ] };

				assertArrayEquals( expected, world, 1e-9, name + ", pixel " + Util.printCoordinates( stack ) + " of the stack" );
				assertEquals( Math.round( ( float ) specimen.value( truth ) ), image.getAt( Math.round( view[ 0 ] ), Math.round( view[ 1 ] ), Math.round( view[ 2 ] ) ).get(), 1.0, name + ", pixel " + Util.printCoordinates( stack ) + " of the stack" );
			}

			// the rest of the canvas is padding
			if ( tiles.sheared )
				for ( int i = 0; i < 2000; ++i )
				{
					final double[] view = new double[ 3 ];

					for ( int d = 0; d < 3; ++d )
						view[ d ] = rnd.nextInt( ( int ) image.dimension( d ) );

					final double[] stack = tiles.stackPixel( view );
					final boolean inside = stack[ 0 ] >= 0 && stack[ 0 ] < tiles.size[ 0 ] && stack[ 1 ] >= 0 && stack[ 1 ] < tiles.size[ 1 ];

					assertEquals( inside, image.getAt( ( long ) view[ 0 ], ( long ) view[ 1 ], ( long ) view[ 2 ] ).get() != 0, name + ", pixel " + Util.printCoordinates( view ) + " of the canvas" );
				}
		}
	}

	/** the points of a label of a view as the dataset has them, sorted by their ids */
	static List< InterestPoint > points( final SpimData2 data, final int setup, final String label )
	{
		final ViewInterestPointLists lists = data.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, setup ) );
		assertNotNull( lists, "view setup " + setup + " has no interest points" );

		final InterestPoints list = lists.getInterestPointList( label );
		assertNotNull( list, "view setup " + setup + " has no label '" + label + "'" );

		return new ArrayList<>( new TreeMap<>( list.getInterestPointsCopy() ).values() );
	}

	/** how far inside the valid region of its tile (in world units) a bead lies that must be detected: three sigmas */
	static final double INSIDE = 3 * SIGMA;

	/** how close to a bead (in world units) its detection must be */
	static final double DETECTION_TOLERANCE = 0.5;

	/** the share of the beads inside the valid region of a tile that must be detected within the tolerance */
	static final double DETECTED = 0.95;

	/**
	 * After the detections, loaded from the XML and {@code interestpoints.zarr}: per tile and label, the detections
	 * mapped to the specimen (with the registration of the dataset, less the error of the position of the tile).
	 * <ul>
	 * <li>Every detection lies inside the footprint of its tile: the pixel of the view it is at shows a pixel of the
	 * stack, for a sheared tile one that is at least the integer shear plus one pixel from the slanted faces (a
	 * detection with a neighbour in the padding is dropped).</li>
	 * <li>Every detection is a bead: it lies within 2 px of one (more than {@link #DETECTION_TOLERANCE} px only for
	 * beads at the faces of the tile, which are cut).</li>
	 * <li>At least {@link #DETECTED} of the beads that lie {@link #INSIDE} px inside the valid region of the tile
	 * (the stack without the integer shear plus one pixel at the slanted faces) are found within
	 * {@link #DETECTION_TOLERANCE} px.</li>
	 * </ul>
	 *
	 * @return per label and tile the positions of the detections in the specimen
	 */
	static Map< String, List< double[][] > > assertDetections( final SpimData2 data, final Tiles tiles, final Specimen specimen )
	{
		final Layout layout = tiles.layout;
		final LinkedHashMap< String, List< double[][] > > all = new LinkedHashMap<>();

		assertTrue( new File( new File( data.getBasePathURI() ), InterestPointsZarrStore.ZARR_CONTAINER ).isDirectory(), "the interest points are in " + InterestPointsZarrStore.ZARR_CONTAINER );

		for ( final String label : new String[] { DOG, SCALE_SPACE } )
		{
			final ArrayList< double[][] > perTile = new ArrayList<>();

			for ( int tile = 0; tile < layout.numTiles(); ++tile )
			{
				final String name = tiles.name() + ", tile " + tile + ", '" + label + "'";
				final Grid grid = tiles.grid( tile );
				final AffineTransform3D model = model( data, tile );
				final List< InterestPoint > points = points( data, tile, label );
				final double[][] positions = new double[ points.size() ][ 3 ];

				double closestToSlantedFace = Double.MAX_VALUE, farthestFromBead = 0;
				int atFaces = 0;

				for ( int i = 0; i < positions.length; ++i )
				{
					final double[] l = points.get( i ).getL();
					model.apply( l, positions[ i ] );

					for ( int d = 0; d < 3; ++d )
						positions[ i ][ d ] -= layout.error[ tile ][ d ];

					// inside the footprint: the pixel of the stack that the pixel of the view at the detection shows (between
					// two planes of a canvas there is no such pixel, the planes show pixels a whole integer shear apart)
					final double[] stack = tiles.stackPixel( new double[] { Math.round( l[ 0 ] ), Math.round( l[ 1 ] ), Math.round( l[ 2 ] ) } );

					for ( int d = 0; d < 3; ++d )
						assertTrue( stack[ d ] >= 0 && stack[ d ] <= tiles.size[ d ] - 1, name + ": a detection outside the footprint, at " + Util.printCoordinates( stack ) + " of the stack" );

					for ( int d = 0; d < 2; ++d )
						if ( tiles.border( 0 )[ d ] > 0 )
							closestToSlantedFace = Math.min( closestToSlantedFace, Math.min( stack[ d ], tiles.size[ d ] - 1 - stack[ d ] ) );

					// a bead
					final double[] bead = specimen.beads[ nearest( specimen.beads, positions[ i ] ) ];
					final double distance = distance( bead, positions[ i ] );

					farthestFromBead = Math.max( farthestFromBead, distance );

					if ( distance > DETECTION_TOLERANCE )
					{
						++atFaces;

						assertTrue( distance <= 2, name + ": a detection that is no bead, at " + Util.printCoordinates( stack ) + " of the stack, " + distance + " px from the closest bead" );
					}
				}

				// the beads that must be found
				int inside = 0, found = 0;
				double sum = 0, max = 0;

				for ( final double[] bead : specimen.beads )
					if ( grid.depth( bead, tiles.border( 1 ) ) >= INSIDE )
					{
						++inside;

						final double distance = positions.length == 0 ? Double.MAX_VALUE : distance( bead, positions[ nearest( positions, bead ) ] );

						if ( distance <= DETECTION_TOLERANCE )
						{
							++found;
							sum += distance;
							max = Math.max( max, distance );
						}
					}

				log( name + ": " + positions.length + " detections, all of them beads (" + atFaces + " more than " + DETECTION_TOLERANCE + " px from their bead, at most " + farthestFromBead + " px); " +
						found + " of the " + inside + " beads inside the valid region found within " + DETECTION_TOLERANCE + " px (mean " + sum / Math.max( 1, found ) + " px, max " + max + " px)" +
						( tiles.sheared ? "; closest to a slanted face: " + closestToSlantedFace + " px" : "" ) );

				assertTrue( inside >= 100, name + ": only " + inside + " beads inside the valid region" );
				assertTrue( found >= DETECTED * inside, name + ": only " + found + " of the " + inside + " beads inside the valid region were found" );

				if ( tiles.sheared )
					assertTrue( closestToSlantedFace >= tiles.border( 1 )[ 0 ], name + ": a detection " + closestToSlantedFace + " px from a slanted face" );

				perTile.add( positions );
			}

			all.put( label, perTile );
		}

		return all;
	}

	/** @return the index of the position that is closest to p */
	static int nearest( final double[][] positions, final double[] p )
	{
		int best = -1;
		double bestDistance = Double.MAX_VALUE;

		for ( int i = 0; i < positions.length; ++i )
		{
			final double d = squareDistance( positions[ i ], p );

			if ( d < bestDistance )
			{
				bestDistance = d;
				best = i;
			}
		}

		return best;
	}

	/**
	 * The detections of the sheared tiles are those of the reference: a bead inside the valid region of a sheared tile
	 * that both found lies at the same place for both, on average within 0.1 px and at most half a lateral pixel
	 * apart (the coarser one of x and y, where the beads of a layout with unequal pixels are only one pixel wide).
	 */
	static void assertSameDetections( final Tiles sheared, final Specimen specimen, final Map< String, List< double[][] > > ofSheared, final Map< String, List< double[][] > > ofReference )
	{
		final double tolerance = 0.5 * Math.max( sheared.layout.cal[ 0 ], sheared.layout.cal[ 1 ] );

		for ( final String label : ofSheared.keySet() )
			for ( int tile = 0; tile < sheared.layout.numTiles(); ++tile )
			{
				final Grid grid = sheared.grid( tile );
				final double[][] s = ofSheared.get( label ).get( tile ), r = ofReference.get( label ).get( tile );

				int both = 0, notBoth = 0;
				double sum = 0, max = 0;

				for ( final double[] bead : specimen.beads )
					if ( grid.depth( bead, sheared.border( 1 ) ) >= INSIDE )
					{
						final double[] a = s[ nearest( s, bead ) ], b = r[ nearest( r, bead ) ];

						if ( distance( a, bead ) <= DETECTION_TOLERANCE && distance( b, bead ) <= DETECTION_TOLERANCE )
						{
							++both;
							sum += distance( a, b );
							max = Math.max( max, distance( a, b ) );
						}
						else
						{
							++notBoth;
						}
					}

				final String name = sheared.layout.name + ", tile " + tile + ", '" + label + "'";

				log( name + ": " + both + " beads found in the sheared tile and in the reference, the two detections are " + sum / Math.max( 1, both ) + " px apart on average, at most " + max + " px; " + notBoth + " beads not found by both" );

				assertTrue( both >= 100 && notBoth <= ( 1 - DETECTED ) * ( both + notBoth ), name + ": " + both + " beads found by both, " + notBoth + " not" );
				assertTrue( sum / both <= 0.1, name + ": the detections of the sheared tile and of the reference are " + sum / both + " px apart on average" );
				assertTrue( max <= tolerance, name + ": the detections of the sheared tile and of the reference are up to " + max + " px apart" );
			}
	}

	/**
	 * Before the registration: the interest points that are compared when only the interest points that overlap
	 * another view are asked for ({@code TransformationTools.filterForOverlappingInterestPoints}, which the
	 * registration runs first) are those that lie inside the footprint of another tile, by the positions the dataset
	 * has for the tiles. For a sheared tile that is fewer than lie inside the box of its canvas.
	 */
	static void assertOverlappingPoints( final SpimData2 data, final Tiles tiles, final String label )
	{
		final Layout layout = tiles.layout;
		final List< ViewId > viewIds = views( data );
		final HashMap< ViewId, HashMap< String, Double > > labelMap = new HashMap<>();
		final HashMap< String, Double > labelAndWeight = new HashMap<>();
		labelAndWeight.put( label, 1.0 );

		for ( final ViewId viewId : viewIds )
			labelMap.put( viewId, labelAndWeight );

		final Map< ViewId, HashMap< String, Collection< InterestPoint > > > points =
				TransformationTools.getAllTransformedInterestPoints( viewIds, data.getViewRegistrations().getViewRegistrations(), data.getViewInterestPoints().getViewInterestPoints(), labelMap );

		TransformationTools.filterForOverlappingInterestPoints( points, new ArrayList< Group< ViewId > >(), data.getViewRegistrations().getViewRegistrations(), data.getSequenceDescription().getViewDescriptions() );

		final long[] none = new long[ 3 ];
		int allInFootprints = 0, allInCanvasBoxes = 0;

		for ( int tile = 0; tile < layout.numTiles(); ++tile )
		{
			final String name = tiles.name() + ", tile " + tile;
			final AffineTransform3D model = model( data, tile );
			final TreeSet< Integer > kept = new TreeSet<>();

			for ( final InterestPoint point : points.get( new ViewId( 0, tile ) ).get( label ) )
				kept.add( point.getId() );

			int inFootprint = 0, inCanvasBox = 0;

			for ( final InterestPoint point : points( data, tile, label ) )
			{
				final double[] world = new double[ 3 ];
				model.apply( point.getL(), world );

				// how far inside the stack of another tile, and whether inside the box of its image
				double deepest = -Double.MAX_VALUE;
				boolean inBox = false;

				for ( int other = 0; other < layout.numTiles(); ++other )
					if ( other != tile )
					{
						deepest = Math.max( deepest, new Grid( tiles.nominal( other ), layout.cal, tiles.shear, tiles.size ).depth( world, none ) );

						final double[] view = new double[ 3 ];
						model( data, other ).applyInverse( view, world );

						boolean in = true;

						for ( int d = 0; d < 3; ++d )
							in &= view[ d ] >= 0 && view[ d ] <= tiles.viewSize()[ d ] - 1;

						inBox |= in;
					}

				if ( deepest >= 0 )
					++inFootprint;

				if ( inBox )
					++inCanvasBox;

				// (a point on a face, within the precision of the numbers, is not decided here)
				if ( Math.abs( deepest ) > 1e-6 )
					assertEquals( deepest > 0, kept.contains( point.getId() ), name + ": the point " + point.getId() + " lies " + deepest + " px inside the footprint of another tile" );
			}

			log( name + ": " + kept.size() + " of its points overlap another view; " + inFootprint + " lie in the footprint of another tile" + ( tiles.sheared ? ", " + inCanvasBox + " in the box of its canvas" : "" ) );

			assertTrue( inFootprint >= 20, name + ": points in the overlaps" );

			allInFootprints += inFootprint;
			allInCanvasBoxes += inCanvasBox;
		}

		// the layout tells the footprint of a sheared tile from the box of its canvas
		if ( tiles.sheared )
			assertTrue( allInCanvasBoxes > 2 * allInFootprints, tiles.name() + ": " + allInCanvasBoxes + " points in the canvases of other tiles, " + allInFootprints + " in their footprints" );
	}

	/** how close to its true position (in world units, relative to the fixed tile) the registration must bring a tile */
	static final double REGISTRATION_TOLERANCE = 0.3;

	/**
	 * After the registration, loaded from the XML. The pairs that were compared are the pairs of tiles that share a
	 * volume (sheared tiles: fewer than the pairs whose bounding boxes overlap); every tile is linked to another one;
	 * the registration found the errors of the positions: every tile lies within {@link #REGISTRATION_TOLERANCE} px of
	 * where it truly is, relative to the first, fixed one; and it changed nothing but the positions.
	 */
	static void assertRegistered( final SpimData2 data, final Tiles tiles, final Map< String, Integer > compared )
	{
		final Layout layout = tiles.layout;
		final Set< String > overlapping = tiles.overlappingPairs();

		int boxesOnly = 0;

		for ( int a = 0; a < layout.numTiles(); ++a )
			for ( int b = a + 1; b < layout.numTiles(); ++b )
				if ( tiles.boundingBoxesOverlap( a, b ) && !overlapping.contains( a + "-" + b ) )
					++boxesOnly;

		log( tiles.name() + ": compared pairs and their correspondences " + compared + "; pairs that share a volume " + overlapping + ", " + boxesOnly + " more whose bounding boxes overlap" );

		assertEquals( overlapping, compared.keySet(), tiles.name() + ": the pairs that were compared" );

		// the layout has tiles whose bounding boxes overlap although they share no volume
		if ( tiles.sheared )
			assertTrue( boxesOnly > 0, tiles.name() + ": the layout does not tell the volumes of the tiles from their bounding boxes" );

		final double[] fixed = new double[ 3 ];
		model( data, 0 ).apply( tiles.viewPixel( new double[ 3 ] ), fixed );

		assertArrayEquals( tiles.nominal( 0 ), fixed, 1e-9, tiles.name() + ": the fixed tile" );

		for ( int tile = 0; tile < layout.numTiles(); ++tile )
		{
			final String name = tiles.name() + ", tile " + tile;

			// linked to another tile by at least the 12 correspondences the RANSAC asks for
			int links = 0;

			for ( final Map.Entry< String, Integer > pair : compared.entrySet() )
				if ( pair.getValue() >= 12 && ( pair.getKey().startsWith( tile + "-" ) || pair.getKey().endsWith( "-" + tile ) ) )
					++links;

			assertTrue( links > 0, name + " has no correspondences with another tile" );

			final double[] position = new double[ 3 ];
			model( data, tile ).apply( tiles.viewPixel( new double[ 3 ] ), position );

			// relative to the fixed tile, whose position has no error
			final double[] difference = new double[ 3 ];

			for ( int d = 0; d < 3; ++d )
				difference[ d ] = ( position[ d ] - fixed[ d ] ) - ( tiles.origin( tile )[ d ] - tiles.origin( 0 )[ d ] );

			final double off = distance( difference, new double[ 3 ] ), before = distance( layout.error[ tile ], new double[ 3 ] );

			log( name + ": " + off + " px from its true position " + Util.printCoordinates( difference ) + ", before the registration " + before + " px" );

			assertTrue( off <= REGISTRATION_TOLERANCE, name + " is " + off + " px from its true position after the registration" );

			// a translation was added to the transformations, nothing else changed
			final List< ViewTransform > list = data.getViewRegistrations().getViewRegistration( new ViewId( 0, tile ) ).getTransformList();

			assertEquals( 3, list.size(), name );
			assertEquals( "Translation", list.get( 1 ).getName() );
			assertEquals( "calibration", list.get( 2 ).getName() );

			final double[] added = list.get( 0 ).asAffine3D().getRowPackedCopy();
			final double[] nominal = tiles.nominal( tile );

			assertArrayEquals( new double[] { 1, 0, 0, added[ 3 ], 0, 1, 0, added[ 7 ], 0, 0, 1, added[ 11 ] }, added, 1e-9, name + ": the transformation of the registration is a translation" );
			assertArrayEquals( new double[] { 1, 0, 0, nominal[ 0 ], 0, 1, 0, nominal[ 1 ], 0, 0, 1, nominal[ 2 ] }, list.get( 1 ).asAffine3D().getRowPackedCopy(), 0.0, name + ": the position before the registration" );
		}
	}

	/**
	 * How far the fusion of the sheared tiles may be from the fusion of the reference at a pixel, as a fraction of the
	 * amplitude of the brightest bead. The two datasets hold the same specimen on the same planes, but
	 * <ul>
	 * <li>each is registered on its own, to within {@link #REGISTRATION_TOLERANCE} px: a bead that is that far off
	 * differs by up to its largest slope, {@code exp( -1/2 ) / sigma} of its amplitude per px, times that distance
	 * (9.1%);</li>
	 * <li>a pixel of a plane of a sheared tile lies at x + shear * z, so the leftover puts the pixels of every plane
	 * somewhere between the pixels of the fused image, and the fusion interpolates along x where the reference is
	 * copied: linear interpolation between pixels one pixel apart is off by up to {@code 1 / ( 8 sigma^2 )} of the
	 * amplitude at the peak of a bead (3.1%).</li>
	 * </ul>
	 * With the beads of this test that is 159 of intensities up to 1500.
	 */
	static final double FUSED_TOLERANCE = REGISTRATION_TOLERANCE * Math.exp( -0.5 ) / SIGMA + 1 / ( 8 * SIGMA * SIGMA );

	/** the fusion types of the test */
	static final FusionType[] FUSION_TYPES = new FusionType[] { FusionType.AVG, FusionType.AVG_BLEND, FusionType.CLOSEST_PIXEL_WINS, FusionType.DEEPEST_INSIDE_WINS };

	/**
	 * The fusion of the registered sheared tiles in the bounding box of all views, at full resolution and downsampled
	 * 2x (which opens the level (2,2,1) of the tiles), for every fusion type of {@link #FUSION_TYPES}:
	 * <ul>
	 * <li>the bounding box is the box around the footprints of the tiles;</li>
	 * <li>a pixel inside the valid region of a tile (its stack without the integer shear of the level at the slanted
	 * faces) has data, a pixel outside all tiles has none;</li>
	 * <li>away from the rim of the data (2 px) the image is the fusion of the registered reference in the same
	 * bounding box: no pixel differs by more than {@link #FUSED_TOLERANCE}, the pixels differ by less than half a
	 * percent of the amplitude of the brightest bead on average, the correlation is above 0.997;</li>
	 * <li>and it is the specimen: at full resolution the correlation is above 0.99 and no pixel is further off than
	 * the reference is at its worst pixel plus the tolerance (the reference shows what the sampling of the planes, and
	 * of the coarser pixels in y, costs: the fusion interpolates linearly between them); downsampled, where a pixel
	 * of the level is the mean of 2 x 2 pixels and the specimen is not averaged, the correlation is above 0.98;</li>
	 * <li>no seam: along lines through the middle of every overlap of two tiles, along x, y and z, the difference to
	 * the reference (and at full resolution to the specimen) makes no step from one pixel to the next that is larger
	 * than the tolerance.</li>
	 * </ul>
	 */
	static void assertFused( final SpimData2 sheared, final SpimData2 reference, final Tiles tiles, final Specimen specimen )
	{
		final Layout layout = tiles.layout;
		final BoundingBox boundingBox = new BoundingBoxMaximal( views( sheared ), sheared ).estimate( "All Views" );
		final double tolerance = FUSED_TOLERANCE * MAX_AMPLITUDE;

		// the box around the tiles, i.e. around their footprints (where the leftover leans a canvas the other way, as with
		// the shear of -2.6, the box around the canvases is 19 px wider)
		final double[] min = new double[] { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE };
		final double[] max = new double[] { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };

		for ( int tile = 0; tile < layout.numTiles(); ++tile )
			for ( int d = 0; d < 3; ++d )
			{
				min[ d ] = Math.min( min[ d ], tiles.grid( tile ).boundingBox()[ 0 ][ d ] );
				max[ d ] = Math.max( max[ d ], tiles.grid( tile ).boundingBox()[ 1 ][ d ] );
			}

		log( layout.name + ": bounding box of all views " + Util.printInterval( boundingBox ) + ", the box around the tiles [" + Util.printCoordinates( min ) + " -> " + Util.printCoordinates( max ) + "]; tolerance of the fused images " + tolerance );

		// (the tiles are where they truly are to within the tolerance of the registration, and the box is rounded outwards)
		for ( int d = 0; d < 3; ++d )
		{
			assertEquals( Math.floor( min[ d ] ), boundingBox.min( d ), 1.0, layout.name + ": the bounding box of all views" );
			assertEquals( Math.ceil( max[ d ] ), boundingBox.max( d ), 1.0, layout.name + ": the bounding box of all views" );
		}

		for ( final int downsampling : new int[] { 1, 2 } )
		{
			Fused truth = null;

			for ( final FusionType type : FUSION_TYPES )
			{
				final String name = layout.name + ", " + type + ( downsampling == 1 ? "" : ", downsampled " + downsampling + "x" );

				long time = System.currentTimeMillis();
				final Fused s = fuse( sheared, type, boundingBox, downsampling );
				final Fused r = fuse( reference, type, boundingBox, downsampling );
				time = System.currentTimeMillis() - time;

				assertArrayEquals( s.min, r.min );
				assertArrayEquals( s.dim, r.dim );

				if ( truth == null )
					truth = new Fused( specimen.sample( s.grid() ), new FinalInterval( s.min, new long[] { s.min[ 0 ] + s.dim[ 0 ] - 1, s.min[ 1 ] + s.dim[ 1 ] - 1, s.min[ 2 ] + s.dim[ 2 ] - 1 } ), downsampling );

				// where the fused image has data
				final Grid grid = s.grid();
				final long[] border = levelBorder( tiles, downsampling ), none = new long[ 3 ];
				final long[] counts = new long[ 4 ];

				IntStream.range( 0, ( int ) s.dim[ 2 ] ).parallel().forEach( z ->
				{
					long withData = 0, mustHave = 0, missing = 0, outside = 0;

					for ( int y = 0; y < s.dim[ 1 ]; ++y )
						for ( int x = 0; x < s.dim[ 0 ]; ++x )
						{
							final double[] p = grid.position( x, y, z );
							final boolean data = s.data[ s.index( x, y, z ) ] != 0;

							// how far inside the valid region of a tile, and inside a tile at all, in pixels of the stack
							double inValidRegion = -Double.MAX_VALUE, inTile = -Double.MAX_VALUE;

							for ( int tile = 0; tile < layout.numTiles(); ++tile )
							{
								final Grid stack = tiles.grid( tile );

								inValidRegion = Math.max( inValidRegion, depthInPixels( stack, p, border ) );
								inTile = Math.max( inTile, depthInPixels( stack, p, none ) );
							}

							if ( data )
								++withData;

							// (one and a half pixels of the level: the tiles are registered to a fraction of a pixel, and a
							// pixel of a level lies half a pixel off the pixels it averages)
							if ( inValidRegion >= 1.5 * downsampling )
							{
								++mustHave;

								if ( !data )
									++missing;
							}

							if ( inTile <= -1.5 * downsampling && data )
								++outside;
						}

					synchronized ( counts )
					{
						counts[ 0 ] += withData;
						counts[ 1 ] += mustHave;
						counts[ 2 ] += missing;
						counts[ 3 ] += outside;
					}
				} );

				// away from the rim of the data
				final boolean[] interior = interior( s, 2 );

				for ( int i = 0; i < interior.length; ++i )
					if ( interior[ i ] && r.data[ i ] == 0 )
						fail( name + ": the sheared tiles have data where the reference has none (pixel " + i + ")" );

				final Comparison toReference = new Comparison( s.data, r.data, interior );
				final Comparison toSpecimen = new Comparison( s.data, truth.data, interior );
				final Comparison referenceToSpecimen = new Comparison( r.data, truth.data, interior );
				final double[] steps = steps( tiles, s, r, truth, interior );

				log( name + ": " + counts[ 0 ] + " pixels with data (" + counts[ 1 ] + " inside a valid region, " + counts[ 2 ] + " of them without data; " + counts[ 3 ] + " with data outside all tiles); " + toReference.n + " away from the rim: " +
						"to the reference: max difference " + toReference.max + ", mean " + toReference.mean() + ", correlation " + toReference.correlation() + "; " +
						"to the specimen: max " + toSpecimen.max + ", mean " + toSpecimen.mean() + ", correlation " + toSpecimen.correlation() + " (the reference: max " + referenceToSpecimen.max + ", mean " + referenceToSpecimen.mean() + ", correlation " + referenceToSpecimen.correlation() + "); " +
						"largest step of the difference along " + ( int ) steps[ 2 ] + " lines through the overlaps: " + steps[ 0 ] + " to the reference, " + steps[ 1 ] + " to the specimen; fused in " + time + " ms" );

				assertEquals( 0, counts[ 2 ], name + ": pixels inside the valid region of a tile without data" );
				assertEquals( 0, counts[ 3 ], name + ": pixels with data outside all tiles" );
				assertTrue( counts[ 1 ] > 0.8 * counts[ 0 ] && toReference.n > 0.8 * counts[ 1 ], name + ": pixels compared" );

				assertTrue( toReference.max <= tolerance, name + ": differs from the fusion of the reference by up to " + toReference.max );
				assertTrue( toReference.mean() <= 0.005 * MAX_AMPLITUDE, name + ": differs from the fusion of the reference by " + toReference.mean() + " on average" );
				assertTrue( toReference.correlation() >= 0.997, name + ": correlation with the fusion of the reference " + toReference.correlation() );
				assertTrue( steps[ 0 ] <= tolerance, name + ": a step of " + steps[ 0 ] + " in the difference to the fusion of the reference" );

				if ( downsampling == 1 )
				{
					assertTrue( toSpecimen.max <= referenceToSpecimen.max + tolerance, name + ": differs from the specimen by up to " + toSpecimen.max + ", the reference by " + referenceToSpecimen.max );
					assertTrue( toSpecimen.correlation() >= 0.99, name + ": correlation with the specimen " + toSpecimen.correlation() );
					assertTrue( steps[ 1 ] <= tolerance, name + ": a step of " + steps[ 1 ] + " in the difference to the specimen" );
				}
				else
				{
					assertTrue( toSpecimen.correlation() >= 0.98, name + ": correlation with the specimen " + toSpecimen.correlation() );
				}
			}
		}
	}

	/** @return the border of the valid region of a stack at a level (f, f, 1) in pixels of that level: the integer shear of the level */
	static long[] levelBorder( final Tiles tiles, final int f )
	{
		final long[] border = new long[ 3 ];

		if ( tiles.sheared )
			for ( int d = 0; d < 2; ++d )
				border[ d ] = Math.abs( roundShear( tiles.layout.shear[ d ] / f ) ) * f;

		return border;
	}

	/** {@link Grid#depth} in pixels of the stack instead of world units (the smallest over the axes) */
	static double depthInPixels( final Grid grid, final double[] p, final long[] border )
	{
		final double[] index = grid.index( p );
		double depth = Double.MAX_VALUE;

		for ( int d = 0; d < 3; ++d )
			depth = Math.min( depth, Math.min( index[ d ] - border[ d ], grid.size[ d ] - 1 - border[ d ] - index[ d ] ) );

		return depth;
	}

	/** @return which pixels have data and are at least radius pixels away, along every axis, from a pixel without data and from the faces of the image */
	static boolean[] interior( final Fused image, final int radius )
	{
		final int nx = ( int ) image.dim[ 0 ], ny = ( int ) image.dim[ 1 ], nz = ( int ) image.dim[ 2 ];
		boolean[] in = new boolean[ image.data.length ];

		for ( int i = 0; i < in.length; ++i )
			in[ i ] = image.data[ i ] != 0;

		final int[] strides = new int[] { 1, nx, nx * ny };
		final int[] sizes = new int[] { nx, ny, nz };

		for ( int d = 0; d < 3; ++d )
		{
			final boolean[] source = in, out = new boolean[ in.length ];
			final int stride = strides[ d ], size = sizes[ d ], axis = d;

			IntStream.range( 0, nz ).parallel().forEach( z ->
			{
				for ( int y = 0; y < ny; ++y )
					for ( int x = 0; x < nx; ++x )
					{
						final int index = ( z * ny + y ) * nx + x;
						final int position = axis == 0 ? x : axis == 1 ? y : z;

						boolean all = position >= radius && position < size - radius;

						for ( int o = -radius; all && o <= radius; ++o )
							all = source[ index + o * stride ];

						out[ index ] = all;
					}
			} );

			in = out;
		}

		return in;
	}

	/** two images compared where a mask is set */
	static class Comparison
	{
		long n;
		double max, sum;
		double sumA, sumB, sumAA, sumBB, sumAB;

		Comparison( final float[] a, final float[] b, final boolean[] where )
		{
			for ( int i = 0; i < a.length; ++i )
				if ( where[ i ] )
				{
					final double difference = Math.abs( a[ i ] - b[ i ] );

					++n;
					max = Math.max( max, difference );
					sum += difference;
					sumA += a[ i ];
					sumB += b[ i ];
					sumAA += ( double ) a[ i ] * a[ i ];
					sumBB += ( double ) b[ i ] * b[ i ];
					sumAB += ( double ) a[ i ] * b[ i ];
				}
		}

		double mean()
		{
			return sum / Math.max( 1, n );
		}

		double correlation()
		{
			final double covariance = sumAB / n - sumA / n * sumB / n;

			return covariance / Math.sqrt( ( sumAA / n - sumA / n * sumA / n ) * ( sumBB / n - sumB / n * sumB / n ) );
		}
	}

	/**
	 * Lines through the middle of what every pair of overlapping tiles shares, along x, y and z, as far as the fused
	 * image has data away from its rim (at most 40 pixels to both sides): the difference of the fused image to the
	 * reference and to the specimen along each line.
	 *
	 * @return the largest step of the difference between two neighbouring pixels of a line: to the reference, to the
	 *         specimen; and the number of lines
	 */
	static double[] steps( final Tiles tiles, final Fused fused, final Fused reference, final Fused truth, final boolean[] interior )
	{
		final Layout layout = tiles.layout;
		final double[] result = new double[ 3 ];
		final int[] strides = new int[] { 1, ( int ) fused.dim[ 0 ], ( int ) ( fused.dim[ 0 ] * fused.dim[ 1 ] ) };

		for ( final String pair : tiles.overlappingPairs() )
		{
			final int a = Integer.parseInt( pair.split( "-" )[ 0 ] ), b = Integer.parseInt( pair.split( "-" )[ 1 ] );

			// the middle of what the two share, in the lattice of the scan and then in the specimen
			final double[] middle = new double[ 3 ];

			for ( int d = 0; d < 3; ++d )
				middle[ d ] = 0.5 * ( Math.max( layout.lattice[ a ][ d ], layout.lattice[ b ][ d ] ) + Math.min( layout.lattice[ a ][ d ], layout.lattice[ b ][ d ] ) + layout.raw[ d ] - 1 );

			final double[] p = new Grid( new double[ 3 ], layout.cal, layout.shear, layout.raw ).position( middle[ 0 ], middle[ 1 ], middle[ 2 ] );
			final long[] pixel = new long[ 3 ];

			for ( int d = 0; d < 3; ++d )
				pixel[ d ] = Math.round( p[ d ] / fused.downsampling ) - fused.min[ d ];

			final int centre = fused.index( pixel[ 0 ], pixel[ 1 ], pixel[ 2 ] );

			assertTrue( interior[ centre ], tiles.name() + ": the middle of the overlap of the tiles " + pair + " has no data" );

			for ( int d = 0; d < 3; ++d )
			{
				int from = 0, to = 0;

				while ( from > -40 / fused.downsampling && pixel[ d ] + from - 1 >= 0 && interior[ centre + ( from - 1 ) * strides[ d ] ] )
					--from;

				while ( to < 40 / fused.downsampling && pixel[ d ] + to + 1 < fused.dim[ d ] && interior[ centre + ( to + 1 ) * strides[ d ] ] )
					++to;

				for ( int i = from; i < to; ++i )
				{
					final int i0 = centre + i * strides[ d ], i1 = i0 + strides[ d ];

					result[ 0 ] = Math.max( result[ 0 ], Math.abs( ( fused.data[ i1 ] - reference.data[ i1 ] ) - ( fused.data[ i0 ] - reference.data[ i0 ] ) ) );
					result[ 1 ] = Math.max( result[ 1 ], Math.abs( ( fused.data[ i1 ] - truth.data[ i1 ] ) - ( fused.data[ i0 ] - truth.data[ i0 ] ) ) );
				}

				++result[ 2 ];
			}
		}

		return result;
	}

	/**
	 * @return what a dataset holds, as text: the image loader, the view setups with their sizes, voxel sizes and shears,
	 *         the transformations of the views, and per label the number of interest points and of correspondences
	 *         and the parameters of the detection
	 */
	static String describe( final SpimData2 data )
	{
		final StringBuilder sb = new StringBuilder();

		sb.append( data.getSequenceDescription().getImgLoader().getClass().getName() ).append( '\n' );

		for ( final ViewSetup setup : data.getSequenceDescription().getViewSetupsOrdered() )
			sb.append( "setup " ).append( setup.getId() ).append( ' ' ).append( Arrays.toString( setup.getSize().dimensionsAsLongArray() ) ).append( ' ' ).append( Arrays.toString( setup.getVoxelSize().dimensionsAsDoubleArray() ) )
				.append( ' ' ).append( setup.getVoxelSize().unit() ).append( ' ' ).append( Shear.of( setup ) ).append( '\n' );

		for ( final ViewId view : views( data ) )
		{
			sb.append( "view " ).append( view.getViewSetupId() );

			for ( final ViewTransform t : data.getViewRegistrations().getViewRegistration( view ).getTransformList() )
				sb.append( ' ' ).append( t.getName() ).append( Arrays.toString( t.asAffine3D().getRowPackedCopy() ) );

			sb.append( '\n' );

			final ViewInterestPointLists lists = data.getViewInterestPoints().getViewInterestPointLists( view );

			for ( final String label : new TreeMap<>( lists.getHashMap() ).keySet() )
			{
				final InterestPoints list = lists.getInterestPointList( label );

				sb.append( "  " ).append( label ).append( ": " ).append( list.getInterestPointsCopy().size() ).append( " points, " ).append( list.getCorrespondingInterestPointsCopy().size() ).append( " correspondences, " ).append( list.getParameters() ).append( '\n' );
			}
		}

		return sb.toString();
	}

	/**
	 * The XML at the end. Loaded, it gives what the dataset held in memory when the registration saved it: the image
	 * loader, the view setups with their shears, the transformations to the last digit, the interest points with the
	 * correspondences of the registration. Saved once more and loaded again, it still does.
	 *
	 * @param saved - what the dataset held when the last step saved it ({@link #describe})
	 */
	static void assertSavedAndLoaded( final URI xml, final Tiles tiles, final String saved ) throws Exception
	{
		final SpimData2 data = new XmlIoSpimData2().load( xml );

		assertEquals( saved, describe( data ), tiles.name() + ": the XML against the dataset that was saved" );
		assertTrue( new XmlIoSpimData2().save( data, xml ) );

		final SpimData2 loaded = new XmlIoSpimData2().load( xml );

		assertEquals( saved, describe( loaded ), tiles.name() + ": the XML that was saved a second time" );

		// and it holds what the steps made
		final String text = new String( Files.readAllBytes( new File( xml ).toPath() ), StandardCharsets.UTF_8 );

		assertEquals( tiles.sheared, text.contains( "<ImageLoader format=\"shear.viewerimgloader\">" ), tiles.name() );
		assertEquals( tiles.sheared, text.contains( "<Attributes name=\"shear\">" ), tiles.name() );

		int correspondences = 0;

		for ( int tile = 0; tile < tiles.layout.numTiles(); ++tile )
		{
			assertEquals( tiles.sheared, Shear.of( loaded.getSequenceDescription().getViewSetups().get( tile ) ) != null, tiles.name() );
			assertFalse( points( loaded, tile, DOG ).isEmpty() );
			assertFalse( points( loaded, tile, SCALE_SPACE ).isEmpty() );

			correspondences += loaded.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, tile ) ).getInterestPointList( DOG ).getCorrespondingInterestPointsCopy().size();
		}

		assertTrue( correspondences >= 2 * 3 * 12, tiles.name() + ": " + correspondences + " correspondences" );
	}
}
