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
package net.preibisch.mvrecon.process.interestpointembedding;

import java.util.Arrays;

import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.MultiResolutionImgLoader;
import mpicbg.spim.data.sequence.MultiResolutionSetupImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.FinalInterval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.RealType;
import net.imglib2.util.Util;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerSetupImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.interestpointembedding.EmbeddingModel.Contract;
import net.preibisch.mvrecon.process.validregion.BlockValidity.Validity;
import net.preibisch.mvrecon.process.validregion.ValidRegion;

/**
 * Samples the input of an {@link EmbeddingModel} around interest points: per point one isotropic cube per extent,
 * {@code patch}^3 trilinear samples from the pyramid level that fits the cube's spacing, NaN outside the image. Exactly
 * pcmatch's {@code patches.extract_multiscale} (2026-10-30, {@code SCALESPACE_TASK_onnx.md} section 3), so that the rows
 * Java computes are the rows pcmatch computes:
 * <ol>
 * <li>the point's sigma: the label's detection sigma {@code σ} ({@link DetectionScale}, full-resolution xy pixels; for
 * unequal pixel sizes in x and y: pixels of the finer of the two, {@code v = min(vx, vy)} below); if
 * every point of the view carries its own sigma (the scale space), {@code max(sigma_i, σ)} quantised to steps of
 * 2^(1/12) ({@link #quantise}); a label without the attribute uses {@code σ} unquantised;</li>
 * <li>per extent {@code k}: the sample spacing {@code d = k σ_i / patch} in full-resolution xy pixels (the cube's edge is {@code k σ_i});</li>
 * <li>the pyramid level: the finest whose xy factor is {@code <= d + 1e-6} (level 0 if none), but never finer than the first
 * level whose factor is {@code >=} the detection's downsampling ({@code read_floor} "detection": no cube is read from data
 * finer than the DoG saw; the coarsest level if none is that coarse). Both hold per lateral axis: {@code fx <= d v/vx} and
 * {@code fy <= d v/vy} (no lateral axis is read from a level coarser than its sample spacing), {@code fx >=} and
 * {@code fy >=} the detection's factors;</li>
 * <li>the grid: the point in level voxels {@code (x/fx, y/fy, z/fz)} (the levels' half-voxel offsets are ignored, as pcmatch
 * does); sample {@code (iz, iy, ix)} at {@code + ((ix - r) d (v/vx)/fx, (iy - r) d (v/vy)/fy, (iz - r) d (v/vz)/fz)}, {@code r = (patch - 1)/2}:
 * isotropic in physical units (step {@code d v} along every axis), centred on the point;</li>
 * <li>trilinear interpolation of the level's voxels; a sample is valid iff every coordinate is within {@code [0, size - 1]} of
 * the level, otherwise it is NaN (scipy's {@code mode="constant"}); intensities are the stored values as float, no scaling.</li>
 * </ol>
 * The patches go into the model's input as {@code (point, channel = extent, z, y, x)}.
 *
 * <p>
 * <b>Sheared (stage-scanned) views and views with a valid region</b> ({@link Pyramid#of(BasicImgLoader, BasicViewDescription)}).
 * The image of a sheared view is its raw stack with every plane shifted by whole pixels and padded with zeros (the
 * canvas, {@link ShearGeometry}), so its pixel grid is tilted against the camera frame by the leftover shear, per
 * pyramid level by another amount. The cube of such a view is the cube the same data would have unsheared:
 * </p>
 * <ul>
 * <li>the point (canvas pixels of level 0) is taken to the true (deskewed) frame through the leftover shear of level 0,
 * the shear part of the view's calibration ({@link ShearGeometry#canvasToTrue()}); steps 1 to 4 then run in that frame,
 * in which the stack is an ordinary one: the same levels, the same grid, isotropic along the camera's axes;</li>
 * <li>each sample is then mapped into the canvas of the level it is read from, through the level transform of the
 * loader and the leftover of level 0: {@code (canvasToTrue x levelTransform)^-1 x (level transform of the raw level)},
 * an affine with the leftover shear of that level, and interpolated there (step 5). As everywhere, the interpolation
 * between two planes is off by at most half the leftover of the level;</li>
 * <li>a sample counts as outside (NaN) also where one of the pixels it is interpolated from is not valid: the zero
 * padding of the canvas ({@link ValidRegion} of the level, which is also where masks of a view come in).</li>
 * </ul>
 * For every other view nothing changes, the samples are computed by the very same code as before.
 *
 * A {@link Sampler} holds the random accesses of one thread; the extractor itself is shared.
 *
 * @author Stephan Preibisch
 */
public class PatchExtractor
{
	/** steps per octave the per-point sigma is quantised to (pcmatch's {@code scale_groups}) */
	public static final int SIGMA_STEPS_PER_OCTAVE = 12;

	/** the tolerance of the level choice (pcmatch's {@code pick_levels}) */
	static final double LEVEL_EPSILON = 1e-6;

	/** the largest box of a level (in pixels) whose valid region is read as one block for a cube; a larger cube asks pixel by pixel */
	static final long MAX_MASK_BLOCK = 1L << 21;

	/** The image pyramid of one view: the per-level downsampling factors (x, y, z) relative to level 0 and the level images, opened once on request. */
	public static class Pyramid
	{
		final double[][] factors;
		final LevelOpener opener;
		final RandomAccessibleInterval< ? extends RealType< ? > >[] levels;

		/** a sheared view: pixels of the full-resolution image (the local coordinates of the points) to true (deskewed) full-resolution pixels; null = they are the same */
		final AffineTransform3D pointToTrue;

		/** a sheared view: per level, voxels of the level in the true frame to pixels of the level image; null = they are the same */
		final AffineTransform3D[] trueToImage;

		/** the valid region of a level image; null = every pixel of every level is valid */
		final LevelValidity validity;
		final ValidRegion[] valid;
		final boolean[] validKnown;

		public interface LevelOpener
		{
			public RandomAccessibleInterval< ? > open( final int level );
		}

		/** The valid region of the image of a pyramid level. */
		public interface LevelValidity
		{
			/**
			 * @param level - a level of the pyramid
			 * @param image - its image
			 * @return the valid region of the view on that image
			 */
			public ValidRegion of( final int level, final RandomAccessibleInterval< ? > image );
		}

		public Pyramid( final double[][] factors, final LevelOpener opener )
		{
			this( factors, opener, null, null, null );
		}

		/**
		 * @param factors the downsampling factors (x, y, z) of the levels
		 * @param opener opens the image of a level
		 * @param pointToTrue for a view whose image is not in its true frame (a sheared view): the pixels of its
		 *        full-resolution image to true full-resolution pixels; null = the image is the true frame
		 * @param trueToImage for such a view, per level: the voxels of the level in the true frame ((x/fx, y/fy, z/fz) of a
		 *        true full-resolution pixel) to the pixels of the level image; null (or a null entry) = they are the same
		 * @param validity the valid region of a level image, null = every pixel is valid
		 */
		@SuppressWarnings( "unchecked" )
		public Pyramid( final double[][] factors, final LevelOpener opener, final AffineTransform3D pointToTrue, final AffineTransform3D[] trueToImage, final LevelValidity validity )
		{
			this.factors = factors;
			this.opener = opener;
			this.levels = new RandomAccessibleInterval[ factors.length ];
			this.pointToTrue = pointToTrue;
			this.trueToImage = trueToImage;
			this.validity = validity;
			this.valid = new ValidRegion[ factors.length ];
			this.validKnown = new boolean[ factors.length ];

			if ( factors.length == 0 )
				throw new IllegalArgumentException( "a pyramid needs at least one level" );
			for ( final double[] f : factors )
				if ( f.length != 3 || !( f[ 0 ] > 0 && f[ 1 ] > 0 && f[ 2 ] > 0 ) )
					throw new IllegalArgumentException( "invalid downsampling factors " + Arrays.toString( f ) );
			if ( trueToImage != null && trueToImage.length != factors.length )
				throw new IllegalArgumentException( "one transform per level is needed" );
		}

		/**
		 * @return the pyramid of a view: all levels of a multi-resolution image loader ({@code getMipmapResolutions()}), the
		 *         one image of any other loader (factors 1, 1, 1). For a dataset that is served by the loader of sheared
		 *         views this is {@link #of(BasicImgLoader, BasicViewDescription)}.
		 */
		public static Pyramid of( final BasicImgLoader imgLoader, final ViewId view )
		{
			if ( imgLoader instanceof ShearViewerImgLoader )
			{
				final BasicViewDescription< ? > vd = ( (ShearViewerImgLoader) imgLoader ).getSequenceDescription().getViewDescriptions().get( view );

				if ( vd != null )
					return of( imgLoader, vd );
			}

			return plain( imgLoader, view, null );
		}

		/**
		 * @param imgLoader the image loader of the dataset
		 * @param view the view, with its view setup
		 * @return the pyramid of the view as {@link #of(BasicImgLoader, ViewId)}, and in addition: the valid region of the
		 *         view on every level ({@link ValidRegion}), and for a sheared (stage-scanned) view the transforms between its
		 *         images (the canvases of the levels) and its true frame, see the class description
		 * @throws IllegalArgumentException if the view is sheared and not served by the loader of sheared views
		 */
		public static Pyramid of( final BasicImgLoader imgLoader, final BasicViewDescription< ? > view )
		{
			final BasicViewSetup setup = view.getViewSetup();

			// the valid region of a level as it is opened here: the level itself, not halved
			final LevelValidity validity = ( level, image ) -> ValidRegion.of( setup, new DownsampleTools.Opened( image, null, level, levelFactors( imgLoader, view, level ), image.dimensionsAsLongArray(), new int[ 3 ] ) );

			if ( !Shear.isSheared( setup ) )
				return plain( imgLoader, view, validity );

			if ( !( imgLoader instanceof ShearViewerImgLoader ) || !( (ShearViewerImgLoader) imgLoader ).getSetupImgLoader( view.getViewSetupId() ).isSheared() )
				throw new IllegalArgumentException( "View setup " + view.getViewSetupId() + " is sheared (stage-scanned), but its images are not served by the image loader for sheared views (ShearViewerImgLoader)." );

			final ShearViewerSetupImgLoader< ?, ? > setupLoader = ( (ShearViewerImgLoader) imgLoader ).getSetupImgLoader( view.getViewSetupId() );
			final ShearGeometry geometry = setupLoader.getGeometry();
			final double[][] factors = setupLoader.getMipmapResolutions();
			final AffineTransform3D[] levelTransforms = setupLoader.getMipmapTransforms();

			// canvas pixels of level 0 to true pixels: the leftover shear of level 0, as in the calibration of the view
			final AffineTransform3D canvasToTrue = geometry.canvasToTrue();
			final AffineTransform3D[] trueToImage = new AffineTransform3D[ factors.length ];

			for ( int level = 0; level < factors.length; ++level )
			{
				final ShearGeometry.Level g = setupLoader.getLevelGeometry( level );

				// the level transform of the raw level (raw level pixels to raw pixels), which the true frame has as well:
				// a voxel of the level in the true frame is where the same data, unsheared, has that voxel
				final AffineTransform3D rawLevelTransform = geometry.level0().canvasToRaw();
				rawLevelTransform.concatenate( levelTransforms[ level ] );
				rawLevelTransform.concatenate( g.rawToCanvas() );

				// canvas pixels of the level to true pixels, inverted, after the level transform of the true frame
				final AffineTransform3D t = canvasToTrue.copy();
				t.concatenate( levelTransforms[ level ] );

				trueToImage[ level ] = t.inverse();
				trueToImage[ level ].concatenate( rawLevelTransform );
			}

			final int timepointId = view.getTimePointId();

			return new Pyramid( factors, level -> setupLoader.getImage( timepointId, level ), canvasToTrue, trueToImage, validity );
		}

		/** the pyramid of a view whose images are in its own frame */
		private static Pyramid plain( final BasicImgLoader imgLoader, final ViewId view, final LevelValidity validity )
		{
			if ( imgLoader instanceof MultiResolutionImgLoader )
			{
				final MultiResolutionSetupImgLoader< ? > setupLoader = ( (MultiResolutionImgLoader) imgLoader ).getSetupImgLoader( view.getViewSetupId() );
				final double[][] factors = setupLoader.getMipmapResolutions();
				return new Pyramid( factors, level -> setupLoader.getImage( view.getTimePointId(), level ), null, null, validity );
			}
			else
				return new Pyramid( new double[][] { { 1, 1, 1 } }, level -> imgLoader.getSetupImgLoader( view.getViewSetupId() ).getImage( view.getTimePointId() ), null, null, validity );
		}

		/** the downsampling factors of a level of a view as its image loader reports them */
		private static double[] levelFactors( final BasicImgLoader imgLoader, final ViewId view, final int level )
		{
			if ( imgLoader instanceof MultiResolutionImgLoader )
				return ( (MultiResolutionImgLoader) imgLoader ).getSetupImgLoader( view.getViewSetupId() ).getMipmapResolutions()[ level ];
			else
				return new double[] { 1, 1, 1 };
		}

		/** @return whether the images of the view are not in its true frame (a sheared view): the samples are mapped into them */
		public boolean isSheared() { return pointToTrue != null || trueToImage != null; }

		/**
		 * @return the valid region of the view on the image of a level (looked up on the first request), null if every
		 *         pixel of the level is valid
		 */
		public synchronized ValidRegion valid( final int level )
		{
			if ( validity == null )
				return null;

			if ( !validKnown[ level ] )
			{
				final ValidRegion region = validity.of( level, image( level ) );

				valid[ level ] = region == null || region.isEverything() ? null : region;
				validKnown[ level ] = true;
			}

			return valid[ level ];
		}

		public int numLevels() { return factors.length; }

		/** @return the downsampling factors (x, y, z) of a level relative to level 0 */
		public double[] factors( final int level ) { return factors[ level ]; }

		/** @return the image of a level (opened on the first request) */
		@SuppressWarnings( { "unchecked", "rawtypes" } )
		public synchronized RandomAccessibleInterval< ? extends RealType< ? > > image( final int level )
		{
			if ( levels[ level ] == null )
			{
				final RandomAccessibleInterval< ? > img = opener.open( level );
				if ( img == null )
					throw new IllegalStateException( "level " + level + " could not be opened" );
				if ( img.numDimensions() != 3 )
					throw new IllegalArgumentException( "level " + level + " has " + img.numDimensions() + " dimensions, expected 3" );
				if ( !( Util.getTypeFromInterval( img ) instanceof RealType ) )
					throw new IllegalArgumentException( "level " + level + " is of type " + Util.getTypeFromInterval( img ).getClass().getSimpleName() + ", expected a real type" );
				levels[ level ] = (RandomAccessibleInterval) img;
			}
			return levels[ level ];
		}
	}

	final Pyramid pyramid;
	final double[] voxelSize;
	final DetectionScale detection;
	final Contract contract;
	final boolean pointSigma;
	final int floorLevel;

	/** finer lateral voxel size / voxel size per dimension: the step of a cube in pixels of a dimension per pixel of the finer lateral axis */
	final double[] ratio;

	/**
	 * @param pyramid the view's pyramid
	 * @param voxelSize the voxel size of the view (x, y, z; only the ratios matter)
	 * @param detection the scale of the label's detection
	 * @param contract the model's contract (extents, patch, read floor, border)
	 * @param pointSigma whether every point of the view carries its own sigma (then the extents are per point)
	 */
	public PatchExtractor( final Pyramid pyramid, final double[] voxelSize, final DetectionScale detection, final Contract contract, final boolean pointSigma )
	{
		this.pyramid = pyramid;
		this.voxelSize = voxelSize.clone();
		this.detection = detection;
		this.contract = contract;
		this.pointSigma = pointSigma;

		if ( voxelSize.length != 3 || !( voxelSize[ 0 ] > 0 && voxelSize[ 1 ] > 0 && voxelSize[ 2 ] > 0 ) )
			throw new IllegalArgumentException( "invalid voxel size " + Arrays.toString( voxelSize ) );

		// the voxel size per dimension relative to the finer lateral axis, the one the sigmas refer to (1 in x for equal pixel sizes)
		final double fine = Math.min( voxelSize[ 0 ], voxelSize[ 1 ] );
		this.ratio = new double[] { fine / voxelSize[ 0 ], fine / voxelSize[ 1 ], fine / voxelSize[ 2 ] };

		// the read floor: the first level whose x and y factors are >= the detection's downsampling, the coarsest if none is that coarse
		int floor = 0;
		if ( !contract.readsBelowDetection() && ( detection.downsampleX() > 1 || detection.downsampleY() > 1 ) )
		{
			floor = pyramid.numLevels() - 1;
			for ( int level = 0; level < pyramid.numLevels(); ++level )
				if ( pyramid.factors( level )[ 0 ] >= detection.downsampleX() - LEVEL_EPSILON && pyramid.factors( level )[ 1 ] >= detection.downsampleY() - LEVEL_EPSILON )
				{
					floor = level;
					break;
				}
		}
		this.floorLevel = floor;
	}

	public Pyramid getPyramid() { return pyramid; }

	public DetectionScale getDetection() { return detection; }

	public boolean usesPointSigma() { return pointSigma; }

	/** @return the finest level any cube is read from */
	public int getFloorLevel() { return floorLevel; }

	/** @return a sigma quantised to steps of 2^(1/12) (numpy's round, half to even, as pcmatch) */
	public static double quantise( final double sigma )
	{
		final double steps = Math.rint( Math.log( sigma ) / Math.log( 2 ) * SIGMA_STEPS_PER_OCTAVE );
		return Math.pow( 2, steps / SIGMA_STEPS_PER_OCTAVE );
	}

	/** @return the sigma the extents of a point are multiples of (step 1 of the class comment), in full-resolution pixels of the finer lateral axis */
	public double sigmaOf( final InterestPoint point )
	{
		if ( !pointSigma )
			return detection.sigma();

		final double own = point.getSigma();
		final double sigma = Double.isFinite( own ) && own > 0 ? Math.max( own, detection.sigma() ) : detection.sigma();
		return quantise( sigma );
	}

	/** @return the sample spacing of an extent for a sigma, in full-resolution pixels of the finer lateral axis (step 2) */
	public double spacing( final double extent, final double sigma ) { return extent * sigma / contract.patch(); }

	/** @return the pyramid level a cube of the given spacing is read from (step 3) */
	public int levelOf( final double spacing )
	{
		int level = 0;
		// the spacing in full-resolution pixels of x and of y (the same for equal pixel sizes): a level must not be coarser than that in either
		final double spacingX = spacing * ratio[ 0 ], spacingY = spacing * ratio[ 1 ];

		for ( int l = 0; l < pyramid.numLevels(); ++l )
			if ( pyramid.factors( l )[ 0 ] <= spacingX + LEVEL_EPSILON && pyramid.factors( l )[ 1 ] <= spacingY + LEVEL_EPSILON )
				level = l;
		return Math.max( level, floorLevel );
	}

	/** @return a sampler for the calling thread */
	public Sampler sampler() { return new Sampler(); }

	/** The random accesses of one thread, one per level, created on first use. */
	public class Sampler
	{
		@SuppressWarnings( "unchecked" )
		final RandomAccess< ? extends RealType< ? > >[] accesses = new RandomAccess[ pyramid.numLevels() ];
		final long[][] sizes = new long[ pyramid.numLevels() ][];

		/** the valid region of a level, null = every pixel is valid (looked up with the random access of the level) */
		final ValidRegion[] valid = new ValidRegion[ pyramid.numLevels() ];

		private RandomAccess< ? extends RealType< ? > > access( final int level )
		{
			if ( accesses[ level ] == null )
			{
				final RandomAccessibleInterval< ? extends RealType< ? > > img = pyramid.image( level );
				// the levels of these loaders start at 0
				if ( img.min( 0 ) != 0 || img.min( 1 ) != 0 || img.min( 2 ) != 0 )
					throw new IllegalArgumentException( "level " + level + " does not start at the origin: " + Arrays.toString( img.minAsLongArray() ) );
				valid[ level ] = pyramid.valid( level );
				sizes[ level ] = img.dimensionsAsLongArray();
				accesses[ level ] = img.randomAccess();
			}
			return accesses[ level ];
		}

		/**
		 * Samples the cubes of one point into a model input buffer.
		 *
		 * @param point the point (local coordinates in full-resolution pixels, its sigma attribute)
		 * @param patches the buffer, {@code contract.patchSize()} floats per point
		 * @param offset where the point's floats start
		 */
		public void extract( final InterestPoint point, final float[] patches, final int offset )
		{
			final int p = contract.patch();
			final double r = ( p - 1 ) / 2.0;
			final double sigma = sigmaOf( point );
			final float outside = contract.outside();
			final double x, y, z;

			if ( pyramid.pointToTrue == null )
			{
				x = point.getL()[ 0 ];
				y = point.getL()[ 1 ];
				z = point.getL()[ 2 ];
			}
			else
			{
				// a sheared view: the point in its true (deskewed) frame
				final double[] t = new double[ 3 ];
				pyramid.pointToTrue.apply( point.getL(), t );
				x = t[ 0 ];
				y = t[ 1 ];
				z = t[ 2 ];
			}

			int i = offset;
			for ( int c = 0; c < contract.channels(); ++c )
			{
				final double d = spacing( contract.extents()[ c ], sigma );
				final int level = levelOf( d );
				final RandomAccess< ? extends RealType< ? > > ra = access( level );
				final double[] f = pyramid.factors( level );
				final long[] size = sizes[ level ];
				final double maxX = size[ 0 ] - 1, maxY = size[ 1 ] - 1, maxZ = size[ 2 ] - 1;

				final double px = x / f[ 0 ], py = y / f[ 1 ], pz = z / f[ 2 ];
				final double sx = d * ratio[ 0 ] / f[ 0 ], sy = d * ratio[ 1 ] / f[ 1 ], sz = d * ratio[ 2 ] / f[ 2 ];

				// a sheared view or a view with a valid region: the samples are mapped into the image and tested
				final AffineTransform3D toImage = pyramid.trueToImage == null ? null : pyramid.trueToImage[ level ];

				if ( toImage != null || valid[ level ] != null )
				{
					i = extractMapped( ra, size, toImage, valid[ level ], px, py, pz, sx, sy, sz, patches, i );
					continue;
				}

				for ( int iz = 0; iz < p; ++iz )
				{
					final double cz = pz + ( iz - r ) * sz;
					for ( int iy = 0; iy < p; ++iy )
					{
						final double cy = py + ( iy - r ) * sy;
						for ( int ix = 0; ix < p; ++ix )
						{
							final double cx = px + ( ix - r ) * sx;

							if ( !( cx >= 0 && cx <= maxX && cy >= 0 && cy <= maxY && cz >= 0 && cz <= maxZ ) )
							{
								patches[ i++ ] = outside;
								continue;
							}

							patches[ i++ ] = (float) trilinear( ra, cx, cy, cz, size );
						}
					}
				}
			}
		}

		/**
		 * One cube of a view whose samples are mapped into the image of the level (a sheared view) and/or tested against
		 * its valid region: sample (ix, iy, iz) of the grid of step 4, in voxels of the level in the true frame, is taken
		 * to the image by {@code toImage} and is outside (NaN) beyond {@code [0, size - 1]} or where one of the pixels it
		 * is interpolated from is not valid.
		 *
		 * @return where the floats of the next cube start
		 */
		private int extractMapped(
				final RandomAccess< ? extends RealType< ? > > ra, final long[] size,
				final AffineTransform3D toImage, final ValidRegion valid,
				final double px, final double py, final double pz,
				final double sx, final double sy, final double sz,
				final float[] patches, int i )
		{
			final int p = contract.patch();
			final double r = ( p - 1 ) / 2.0;
			final float outside = contract.outside();
			final double maxX = size[ 0 ] - 1, maxY = size[ 1 ] - 1, maxZ = size[ 2 ] - 1;

			final double[] m = toImage == null ? null : toImage.getRowPackedCopy();

			// what the valid region says about all pixels the cube reads: the box around its eight corners
			Validity validity = Validity.ALL_VALID;
			byte[] mask = null;
			final long[] maskMin = new long[ 3 ];
			final int[] maskSize = new int[ 3 ];

			if ( valid != null )
			{
				final double[] lo = new double[] { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE };
				final double[] hi = new double[] { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
				final double[] corner = new double[ 3 ];

				for ( int k = 0; k < 8; ++k )
				{
					position( m, px + ( ( k & 1 ) == 0 ? -r : r ) * sx, py + ( ( k & 2 ) == 0 ? -r : r ) * sy, pz + ( ( k & 4 ) == 0 ? -r : r ) * sz, corner );

					for ( int dim = 0; dim < 3; ++dim )
					{
						lo[ dim ] = Math.min( lo[ dim ], corner[ dim ] );
						hi[ dim ] = Math.max( hi[ dim ], corner[ dim ] );
					}
				}

				final long[] min = new long[ 3 ], max = new long[ 3 ];
				boolean empty = false;

				for ( int dim = 0; dim < 3; ++dim )
				{
					// one pixel more on each side: the corners are rounded differently than the samples
					min[ dim ] = Math.max( 0, (long) Math.floor( lo[ dim ] ) - 1 );
					max[ dim ] = Math.min( size[ dim ] - 1, (long) Math.floor( hi[ dim ] ) + 2 );
					empty |= max[ dim ] < min[ dim ];
				}

				if ( !empty )
				{
					final FinalInterval box = new FinalInterval( min, max );
					validity = valid.validity( box );

					// read the mask of the box once, unless the cube is huge (then pixel by pixel)
					if ( validity == Validity.MIXED && ( max[ 0 ] - min[ 0 ] + 1 ) * ( max[ 1 ] - min[ 1 ] + 1 ) * ( max[ 2 ] - min[ 2 ] + 1 ) <= MAX_MASK_BLOCK )
					{
						mask = valid.read( box );

						for ( int dim = 0; dim < 3; ++dim )
						{
							maskMin[ dim ] = min[ dim ];
							maskSize[ dim ] = (int) ( max[ dim ] - min[ dim ] + 1 );
						}
					}
				}
			}

			final double[] c = new double[ 3 ];
			final long[] pixel = new long[ 3 ];

			for ( int iz = 0; iz < p; ++iz )
			{
				final double tz = pz + ( iz - r ) * sz;
				for ( int iy = 0; iy < p; ++iy )
				{
					final double ty = py + ( iy - r ) * sy;
					for ( int ix = 0; ix < p; ++ix )
					{
						final double tx = px + ( ix - r ) * sx;

						position( m, tx, ty, tz, c );

						if ( !( c[ 0 ] >= 0 && c[ 0 ] <= maxX && c[ 1 ] >= 0 && c[ 1 ] <= maxY && c[ 2 ] >= 0 && c[ 2 ] <= maxZ )
								|| validity == Validity.ALL_INVALID
								|| ( validity == Validity.MIXED && !isValid( valid, mask, maskMin, maskSize, c, size, pixel ) ) )
						{
							patches[ i++ ] = outside;
							continue;
						}

						patches[ i++ ] = (float) trilinear( ra, c[ 0 ], c[ 1 ], c[ 2 ], size );
					}
				}
			}

			return i;
		}

		/** a voxel of the level in the true frame in the image of the level: through the transform (row-packed), or as it is */
		private void position( final double[] m, final double tx, final double ty, final double tz, final double[] c )
		{
			if ( m == null )
			{
				c[ 0 ] = tx;
				c[ 1 ] = ty;
				c[ 2 ] = tz;
			}
			else
			{
				c[ 0 ] = m[ 0 ] * tx + m[ 1 ] * ty + m[ 2 ] * tz + m[ 3 ];
				c[ 1 ] = m[ 4 ] * tx + m[ 5 ] * ty + m[ 6 ] * tz + m[ 7 ];
				c[ 2 ] = m[ 8 ] * tx + m[ 9 ] * ty + m[ 10 ] * tz + m[ 11 ];
			}
		}

		/**
		 * @return whether every pixel that {@link #trilinear} reads for a position (the neighbours with a weight) is valid:
		 *         from the mask of a box if one was read (1 = valid), otherwise pixel by pixel
		 */
		private boolean isValid( final ValidRegion valid, final byte[] mask, final long[] maskMin, final int[] maskSize, final double[] c, final long[] size, final long[] pixel )
		{
			final long x0 = (long) Math.floor( c[ 0 ] ), y0 = (long) Math.floor( c[ 1 ] ), z0 = (long) Math.floor( c[ 2 ] );
			final int nx = c[ 0 ] > x0 ? 2 : 1, ny = c[ 1 ] > y0 ? 2 : 1, nz = c[ 2 ] > z0 ? 2 : 1;

			for ( int dz = 0; dz < nz; ++dz )
			{
				pixel[ 2 ] = dz == 0 ? z0 : Math.min( z0 + 1, size[ 2 ] - 1 );
				for ( int dy = 0; dy < ny; ++dy )
				{
					pixel[ 1 ] = dy == 0 ? y0 : Math.min( y0 + 1, size[ 1 ] - 1 );
					for ( int dx = 0; dx < nx; ++dx )
					{
						pixel[ 0 ] = dx == 0 ? x0 : Math.min( x0 + 1, size[ 0 ] - 1 );

						if ( mask == null )
						{
							if ( !valid.isValid( pixel ) )
								return false;
						}
						else if ( mask[ (int) ( ( ( pixel[ 2 ] - maskMin[ 2 ] ) * maskSize[ 1 ] + ( pixel[ 1 ] - maskMin[ 1 ] ) ) * maskSize[ 0 ] + ( pixel[ 0 ] - maskMin[ 0 ] ) ) ] == 0 )
							return false;
					}
				}
			}

			return true;
		}

		/** trilinear interpolation at a position inside {@code [0, size - 1]}: the 8 neighbours (the upper one clamped at the edge), weights from the fractional parts */
		private double trilinear( final RandomAccess< ? extends RealType< ? > > ra, final double cx, final double cy, final double cz, final long[] size )
		{
			final long x0 = (long) Math.floor( cx ), y0 = (long) Math.floor( cy ), z0 = (long) Math.floor( cz );
			final double fx = cx - x0, fy = cy - y0, fz = cz - z0;
			final long x1 = Math.min( x0 + 1, size[ 0 ] - 1 ), y1 = Math.min( y0 + 1, size[ 1 ] - 1 ), z1 = Math.min( z0 + 1, size[ 2 ] - 1 );

			double value = 0;
			for ( int dz = 0; dz < 2; ++dz )
			{
				final double wz = dz == 0 ? 1 - fz : fz;
				ra.setPosition( dz == 0 ? z0 : z1, 2 );
				for ( int dy = 0; dy < 2; ++dy )
				{
					final double wy = dy == 0 ? 1 - fy : fy;
					ra.setPosition( dy == 0 ? y0 : y1, 1 );
					for ( int dx = 0; dx < 2; ++dx )
					{
						final double wx = dx == 0 ? 1 - fx : fx;
						final double w = wz * wy * wx;
						if ( w == 0 )
							continue;
						ra.setPosition( dx == 0 ? x0 : x1, 0 );
						value += w * ra.get().getRealDouble();
					}
				}
			}
			return value;
		}
	}
}
