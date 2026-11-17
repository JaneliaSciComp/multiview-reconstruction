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
package net.preibisch.mvrecon.fiji.plugin.resave;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import bdv.export.ExportMipmapInfo;
import bdv.export.ProposeMipmaps;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;

/**
 * The resolution levels (pyramid) of a resave whose views are, or become, sheared (stage-scanned) stacks.
 *
 * <p>
 * The pyramid of a sheared view is that of its raw stack: nothing is unsheared or padded on disk. A level that halves
 * z averages two raw planes, which show the sample shifted against each other by the shear, so <b>z joins late</b>: a
 * step may halve z only if the two planes it averages are at most half a pixel apart at the new level, in both sheared
 * axes ({@link ShearGeometry#mayHalveZ(double, double, double)}):
 * </p>
 *
 * <pre>
 * |sx| * fzOld / fxNew &lt;= 0.5   and   |sy| * fzOld / fyNew &lt;= 0.5
 * </pre>
 *
 * <p>
 * with the nominal shear (sx, sy) in raw pixels per plane, the z factor {@code fzOld} of the level that is downsampled
 * and the factors {@code fxNew}, {@code fyNew} of the new level. Until then a sheared stack is downsampled in x and y
 * only.
 * </p>
 *
 * <p>
 * The writer uses one schedule for all views of a resave, so the rule holds for every sheared view of the resave (the
 * common schedule has the latest z join among them; a less sheared view keeps a few more planes).
 * </p>
 *
 * <h2>The proposal ({@link #proposeMipmaps(Collection)})</h2>
 * <ul>
 * <li>Without a sheared view setup it is exactly what MVR proposed so far
 * ({@link Resave_HDF5#proposeMipmaps(Collection)}, BigDataViewer's {@link ProposeMipmaps}).</li>
 * <li>With sheared view setups, every view setup gets BigDataViewer's proposal for its raw stack and voxel size (each
 * step halves every axis whose voxel size is at most twice the smallest one), except that z is only halved in a step
 * in which the rule above allows it for every sheared view setup; if z is the only axis that is due and may not be
 * halved, x and y are halved instead (and z with them once the rule allows it). The longest of these schedules is
 * used for all view setups, as the writer does for an ordinary resave.</li>
 * <li><b>Stop rule.</b> BigDataViewer stops with the level in which no side of the image is longer than 256 pixels.
 * With z held back, that alone would drive a long scan to levels of a few pixels in x and y (2,048 x 2,048 x 10,000
 * planes with a shear of 13.52: down to 2 x 4 pixels). So with sheared view setups a schedule ends as BigDataViewer's
 * does, or earlier: before a level in which x or y of the raw stack would have fewer than
 * {@link #defaultMinLateralSize} = 32 pixels. A scan of a few hundred planes ends where BigDataViewer's rule ends it;
 * a long scan keeps a cross-section of at least 32 pixels in its coarsest level, with z reduced as far as the rule
 * allowed by then.</li>
 * <li>The common schedule ends before a level in which a view setup of the resave would have no pixels left in a
 * dimension (the writer divides the sizes by the factors and rounds down).</li>
 * </ul>
 *
 * <h2>Entered factors ({@link #check(int[][], Collection)})</h2>
 * Factors that are entered by hand are checked level by level against the rule; a level that breaks it for a sheared
 * view setup is refused with a message that names the level and the view setup.
 */
public class ShearPyramid
{
	/** BigDataViewer's stop rule: a schedule ends with the level whose longest side is at most this many pixels */
	public static final int MAX_SIZE = 256;

	/**
	 * The stop rule for sheared view setups: a schedule also ends before a level in which x or y of the raw stack
	 * would have fewer than this many pixels; 0 = only BigDataViewer's rule.
	 */
	public static int defaultMinLateralSize = 32;

	/** the number of pixels per block BigDataViewer proposes block sizes for */
	private static final int MAX_NUM_ELEMENTS = 4096;

	/** no factor of a proposed level reaches this */
	private static final int MAX_FACTOR = 1 << 28;

	/**
	 * Proposes the resolution levels for the view setups of a resave, see the class description. A view setup is
	 * sheared if it has a {@link Shear}; its raw size is taken from there (its own size is the canvas), the size of an
	 * ordinary view setup is its image size. The voxel sizes are those of the view setups (for a sheared view setup z
	 * is the plane spacing along the optical axis); a view setup without a voxel size counts as isotropic.
	 *
	 * @param setups - the view setups of the views that are resaved
	 * @return the proposed levels (downsampling factors and block sizes) per view setup id: without a sheared view
	 * 		setup what {@link Resave_HDF5#proposeMipmaps(Collection)} returns, otherwise one common schedule for all
	 */
	public static Map< Integer, ExportMipmapInfo > proposeMipmaps( final Collection< ? extends BasicViewSetup > setups )
	{
		return proposeMipmaps( setups, defaultMinLateralSize );
	}

	/**
	 * Proposes the resolution levels for the view setups of a resave, see the class description and
	 * {@link #proposeMipmaps(Collection)}.
	 *
	 * @param setups - the view setups of the views that are resaved
	 * @param minLateralSize - the stop rule for sheared view setups, see {@link #defaultMinLateralSize}
	 * @return the proposed levels per view setup id
	 */
	public static Map< Integer, ExportMipmapInfo > proposeMipmaps( final Collection< ? extends BasicViewSetup > setups, final int minLateralSize )
	{
		final List< double[] > shears = shears( setups );

		// exactly what was proposed so far
		if ( shears.isEmpty() )
			return Resave_HDF5.proposeMipmaps( setups );

		// the schedule with the most levels for all (the first of them in the order of the view setup ids)
		ExportMipmapInfo common = null;

		for ( final BasicViewSetup setup : sorted( setups ) )
		{
			final ExportMipmapInfo mipmapInfo = propose( rawSize( setup ), voxelSize( setup ), shears, minLateralSize );

			if ( common == null || mipmapInfo.getNumLevels() > common.getNumLevels() )
				common = mipmapInfo;
		}

		// no level that leaves a view setup without pixels in a dimension
		int numLevels = common.getNumLevels();

		for ( final BasicViewSetup setup : setups )
			numLevels = Math.min( numLevels, numWritableLevels( rawSize( setup ), common.getExportResolutions() ) );

		if ( numLevels < common.getNumLevels() )
			common = new ExportMipmapInfo( Arrays.copyOf( common.getExportResolutions(), numLevels ), Arrays.copyOf( common.getSubdivisions(), numLevels ) );

		final HashMap< Integer, ExportMipmapInfo > perSetupExportMipmapInfo = new HashMap<>();

		for ( final BasicViewSetup setup : setups )
			perSetupExportMipmapInfo.put( setup.getId(), common );

		return perSetupExportMipmapInfo;
	}

	/**
	 * The downsampling factors that are proposed for one stack that is resaved together with sheared stacks:
	 * BigDataViewer's proposal for the stack with the rule for z and the stop rule of the class description.
	 *
	 * @param rawSize - the size of the stored stack (W, H, D) in pixels
	 * @param voxelSize - its voxel size (x, y, z) in any unit, only the ratios count; for a sheared stack z is the
	 * 		plane spacing along the optical axis
	 * @param shears - the nominal shears (sx, sy), in raw pixels per plane, of all sheared stacks that get the same
	 * 		schedule (this stack's own included, if it is sheared); empty = no rule for z
	 * @param minLateralSize - the schedule also ends before a level in which x or y of the stack would have fewer than
	 * 		this many pixels, 0 = only BigDataViewer's rule (with no shears this then is BigDataViewer's proposal)
	 * @return the downsampling factors (fx, fy, fz) of the levels, the first is (1, 1, 1)
	 */
	public static int[][] proposeFactors( final long[] rawSize, final double[] voxelSize, final Collection< double[] > shears, final int minLateralSize )
	{
		return propose( rawSize, voxelSize, shears, minLateralSize ).getExportResolutions();
	}

	private static ExportMipmapInfo propose( final long[] rawSize, final double[] voxelSize, final Collection< double[] > shears, final int minLateralSize )
	{
		// as bdv.export.ProposeMipmaps.proposeMipmaps( setup, maxNumElements ), with the rule for z and the second stop rule
		final double[] voxelScale = voxelSize.clone();
		ProposeMipmaps.normalizeVoxelSize( voxelScale );

		int[] res = new int[] { 1, 1, 1 };
		final long[] size = new long[ 3 ];

		final ArrayList< int[] > resolutions = new ArrayList<>();
		final ArrayList< int[] > subdivisions = new ArrayList<>();

		while ( true )
		{
			resolutions.add( res.clone() );

			long maxSize = 0;
			for ( int d = 0; d < 3; ++d )
			{
				size[ d ] = Math.max( 1, rawSize[ d ] / res[ d ] );
				maxSize = Math.max( maxSize, size[ d ] );
			}

			final int[] subdivision = ProposeMipmaps.suggestPoTBlockSize( voxelScale, size, MAX_NUM_ELEMENTS );

			// as Resave_HDF5.proposeMipmaps
			if ( subdivision[ 2 ] < 0 )
				subdivision[ 2 ] = 32;

			if ( rawSize[ 2 ] == 1 )
				subdivision[ 2 ] = 1;

			subdivisions.add( subdivision );

			// BigDataViewer's stop rule
			if ( maxSize <= MAX_SIZE )
				break;

			final int[] next = res.clone();
			boolean anyDimensionChanged = false;

			for ( int d = 0; d < 2; ++d )
			{
				if ( voxelScale[ d ] <= 2.0 && size[ d ] > 1 )
				{
					next[ d ] *= 2;
					voxelScale[ d ] *= 2;
					anyDimensionChanged = true;
				}
			}

			// z is due (as BigDataViewer decides), but may only be halved if the planes are close enough at the new level
			boolean halveZ = voxelScale[ 2 ] <= 2.0 && size[ 2 ] > 1 && mayHalveZ( shears, res[ 2 ], next[ 0 ], next[ 1 ] );

			if ( !anyDimensionChanged && !halveZ )
			{
				// no axis is halved (BigDataViewer then halves all): x and y, so that z can follow
				for ( int d = 0; d < 2; ++d )
				{
					next[ d ] *= 2;
					voxelScale[ d ] *= 2;
				}

				halveZ = shears.isEmpty() || ( size[ 2 ] > 1 && mayHalveZ( shears, res[ 2 ], next[ 0 ], next[ 1 ] ) );
			}

			if ( halveZ )
			{
				next[ 2 ] *= 2;
				voxelScale[ 2 ] *= 2;
			}

			// the stop rule for sheared stacks: z is held back, x and y must not shrink to nothing while z catches up
			if ( Math.min( Math.max( 1, rawSize[ 0 ] / next[ 0 ] ), Math.max( 1, rawSize[ 1 ] / next[ 1 ] ) ) < minLateralSize )
				break;

			// (only reached with absurd shears and no limit for x and y)
			if ( next[ 0 ] >= MAX_FACTOR || next[ 1 ] >= MAX_FACTOR || next[ 2 ] >= MAX_FACTOR )
				break;

			res = next;
			ProposeMipmaps.normalizeVoxelSize( voxelScale );
		}

		return new ExportMipmapInfo( resolutions.toArray( new int[ 0 ][ 0 ] ), subdivisions.toArray( new int[ 0 ][ 0 ] ) );
	}

	/**
	 * @param rawSize - the size of a stored stack
	 * @param factors - the downsampling factors of the levels
	 * @return the number of leading levels the writer can make for the stack: it divides the size of the previous level
	 * 		by the relative factors, rounding down, and a level needs at least one pixel in every dimension (at least 1,
	 * 		level 0 is the stack itself)
	 */
	private static int numWritableLevels( final long[] rawSize, final int[][] factors )
	{
		final long[] size = rawSize.clone();

		for ( int level = 1; level < factors.length; ++level )
			for ( int d = 0; d < 3; ++d )
			{
				size[ d ] /= Math.max( 1, factors[ level ][ d ] / factors[ level - 1 ][ d ] );

				if ( size[ d ] < 1 )
					return level;
			}

		return factors.length;
	}

	/**
	 * The rule of the class description for all sheared stacks of a schedule.
	 *
	 * @param shears - the nominal shears (sx, sy) in raw pixels per plane
	 * @param fzOld - the z factor of the level that is downsampled
	 * @param fxNew - the x factor of the new level
	 * @param fyNew - the y factor of the new level
	 * @return whether the new level may have the z factor 2 * fzOld for every one of the shears
	 */
	public static boolean mayHalveZ( final Collection< double[] > shears, final double fzOld, final double fxNew, final double fyNew )
	{
		for ( final double[] shear : shears )
			if ( !( Math.abs( shear[ 0 ] ) * fzOld / fxNew <= 0.5 && Math.abs( shear[ 1 ] ) * fzOld / fyNew <= 0.5 ) )
				return false;

		return true;
	}

	/**
	 * Checks downsampling factors (e.g. entered by hand) against the rule for sheared stacks: a level that averages
	 * planes of a sheared view setup which are more than half a pixel apart at that level, in x or in y, is refused.
	 * The writer makes every level from the previous one, so a level with the z factor {@code fz} that follows one with
	 * {@code fzOld} averages {@code fz / fzOld} of its planes, the outermost of which are
	 * {@code fzOld * (fz / fzOld - 1)} raw planes apart (for a halving of z: {@code fzOld}, the rule of the class
	 * description).
	 *
	 * @param factors - the downsampling factors (fx, fy, fz) of all levels, in the order they are written
	 * @param setups - the view setups of the views that are resaved; those with a {@link Shear} are checked
	 * @return null if every level is fine for every sheared view setup (always without sheared view setups), otherwise
	 * 		the message that names the first level that breaks the rule and a view setup it breaks it for
	 */
	public static String check( final int[][] factors, final Collection< ? extends BasicViewSetup > setups )
	{
		if ( factors == null )
			return null;

		final List< ? extends BasicViewSetup > sorted = sorted( setups );

		for ( int level = 1; level < factors.length; ++level )
		{
			final int[] f = factors[ level ];
			final int fzOld = factors[ level - 1 ][ 2 ];

			// how many planes of the previous level one plane of this level averages (as the writer computes it)
			final int numPlanes = fzOld > 0 ? f[ 2 ] / fzOld : 1;

			if ( numPlanes <= 1 )
				continue;

			// the outermost of them, in raw planes
			final double span = ( double ) fzOld * ( numPlanes - 1 );

			for ( final BasicViewSetup setup : sorted )
			{
				final Shear shear = Shear.of( setup );

				if ( shear == null )
					continue;

				final double dx = Math.abs( shear.getShearX() ) * span / f[ 0 ];
				final double dy = Math.abs( shear.getShearY() ) * span / f[ 1 ];

				if ( dx <= 0.5 && dy <= 0.5 )
					continue;

				final boolean x = dx > 0.5;

				return "The resolution level {" + f[ 0 ] + "," + f[ 1 ] + "," + f[ 2 ] + "} (level " + level + " of " + ProposeMipmaps.getArrayString( factors ) + ") cannot be used for the sheared view setup " +
						setup.getId() + " (shear " + shear.getShearX() + ", " + shear.getShearY() + " px per plane): it averages planes that are " +
						( x ? dx : dy ) + " px apart in " + ( x ? "x" : "y" ) + " at that level, at most 0.5 px are allowed. " +
						"From the z factor " + fzOld + ", z can be halved once the " + ( x ? "x" : "y" ) + " factor is at least " +
						Math.abs( x ? shear.getShearX() : shear.getShearY() ) * 2 * fzOld + ".";
			}
		}

		return null;
	}

	/**
	 * @param setup - a view setup
	 * @return the size (W, H, D) of its stored stack: the raw size of a sheared view setup (whose own size is the
	 * 		canvas), the image size otherwise
	 * @throws IllegalArgumentException if the view setup is not sheared and has no size
	 */
	public static long[] rawSize( final BasicViewSetup setup )
	{
		final Shear shear = Shear.of( setup );

		if ( shear != null )
			return shear.getRawSize();

		if ( !setup.hasSize() )
			throw new IllegalArgumentException( "View setup " + setup.getId() + " has no image size." );

		return setup.getSize().dimensionsAsLongArray();
	}

	/** the voxel size of a view setup, isotropic if it has none */
	private static double[] voxelSize( final BasicViewSetup setup )
	{
		final VoxelDimensions voxelSize = setup.hasVoxelSize() ? setup.getVoxelSize() : null;

		if ( voxelSize == null )
			return new double[] { 1, 1, 1 };

		return new double[] { voxelSize.dimension( 0 ), voxelSize.dimension( 1 ), voxelSize.dimension( 2 ) };
	}

	/** the nominal shears (sx, sy) of the sheared view setups */
	private static List< double[] > shears( final Collection< ? extends BasicViewSetup > setups )
	{
		final ArrayList< double[] > shears = new ArrayList<>();

		for ( final BasicViewSetup setup : setups )
		{
			final Shear shear = Shear.of( setup );

			if ( shear != null )
				shears.add( new double[] { shear.getShearX(), shear.getShearY() } );
		}

		return shears;
	}

	private static List< BasicViewSetup > sorted( final Collection< ? extends BasicViewSetup > setups )
	{
		final ArrayList< BasicViewSetup > sorted = new ArrayList<>( setups );
		sorted.sort( Comparator.comparingInt( BasicViewSetup::getId ) );

		return sorted;
	}
}
