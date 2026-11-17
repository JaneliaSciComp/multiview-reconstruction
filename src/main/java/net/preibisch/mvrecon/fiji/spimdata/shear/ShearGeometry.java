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
package net.preibisch.mvrecon.fiji.spimdata.shear;

import java.util.Arrays;

import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.Dimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.realtransform.AffineTransform3D;

/**
 * The geometry of a stage-scanned ("sheared") stack: everything that follows from the nominal shear and the size of the
 * raw stack. This class is pure maths; it reads no image and knows no image loader. The shear of a view is stored on its
 * view setup ({@link Shear}), {@link #of(BasicViewSetup)} gives the geometry of a view setup.
 *
 * <h2>Frames</h2>
 * <ul>
 * <li><b>raw</b>: the pixels of the stored stack, W x H x D, plane index z. A pyramid level with the downsampling factors
 * (fx, fy, fz) has its own raw frame, W_L x H_L x D_L ("raw level pixels").</li>
 * <li><b>true</b> (deskewed, camera): raw pixel (x, y, z) of level 0 belongs at (x + sx * z, y + sy * z, z), in raw
 * pixels. This is the definition of the nominal shear (sx, sy), in raw pixels per plane, the convention of hot-knife's
 * {@code --shearX} / {@code --shearY}.</li>
 * <li><b>canvas</b>: the image the wrapping image loader serves for a level. Plane z of the raw level is shifted by
 * {@code n * z} WHOLE pixels, {@code n} = the integer shear of that level, and padded with zeros to a box. With a
 * negative integer shear the canvas is shifted by the canvas offset so that it starts at 0:
 * {@code canvas = raw + n * z + offset}. Every level has its own canvas with its own size; the canvases of two levels
 * do not nest, because every level rounds its shear on its own.</li>
 * </ul>
 *
 * <h2>What goes where</h2>
 * The integer shear is applied by the image loader (re-indexing, no interpolation). The leftover of level 0 (nominal
 * minus integer shear, at most half a pixel per plane) is part of the view's "calibration" transform
 * ({@link #calibration(double, double, double)}), which maps level-0 canvas pixels to calibrated true coordinates. The
 * leftover of a coarser level is carried by its level transform ({@link Level#levelTransform()}), which maps canvas
 * pixels of that level to canvas pixels of level 0. So for every level
 * {@code calibration * levelTransform * (canvas pixel of the raw level pixel p)} is the calibrated true position of p.
 *
 * <p>
 * Instances are immutable.
 * </p>
 */
public class ShearGeometry
{
	/** the downsampling factors of level 0 */
	private static final double[] FULL_RESOLUTION = new double[] { 1, 1, 1 };

	private final double sx, sy;
	private final long[] rawSize;
	private final Level level0;

	/**
	 * @param sx - the nominal shear along x, in raw pixels (of x) per plane; raw pixel (x, y, z) belongs at x + sx * z
	 * @param sy - the nominal shear along y, in raw pixels (of y) per plane
	 * @param rawSize - the size of the raw stack at full resolution (W, H, D) in pixels
	 */
	public ShearGeometry( final double sx, final double sy, final long[] rawSize )
	{
		if ( rawSize == null || rawSize.length != 3 )
			throw new IllegalArgumentException( "The raw size of a sheared stack must have three dimensions." );

		if ( !Double.isFinite( sx ) || !Double.isFinite( sy ) )
			throw new IllegalArgumentException( "The shear must be finite, but is (" + sx + ", " + sy + ")." );

		for ( int d = 0; d < 3; ++d )
			if ( rawSize[ d ] < 1 )
				throw new IllegalArgumentException( "The raw size of a sheared stack must be at least 1 in every dimension, but is " + Arrays.toString( rawSize ) + "." );

		this.sx = sx;
		this.sy = sy;
		this.rawSize = rawSize.clone();
		this.level0 = new Level( FULL_RESOLUTION, this.rawSize );
	}

	/**
	 * @param sx - the nominal shear along x, in raw pixels (of x) per plane
	 * @param sy - the nominal shear along y, in raw pixels (of y) per plane
	 * @param rawSize - the size of the raw stack at full resolution (W, H, D) in pixels
	 */
	public ShearGeometry( final double sx, final double sy, final Dimensions rawSize )
	{
		this( sx, sy, rawSize.dimensionsAsLongArray() );
	}

	/**
	 * @param setup - a view setup
	 * @return the geometry of the shear stored on the view setup ({@link Shear#of(BasicViewSetup)}), or null if the
	 * 		view setup is not sheared
	 */
	public static ShearGeometry of( final BasicViewSetup setup )
	{
		final Shear shear = Shear.of( setup );

		return shear == null ? null : shear.geometry();
	}

	/**
	 * Rounds half away from zero (1.5 to 2, -1.5 to -2, 0.5 to 1, -0.5 to -1, 2.5 to 3, -2.5 to -3), so that a mirrored
	 * stack gets the mirrored integer shear. {@link Math#round(double)} rounds half up (-1.5 to -1) and is not used.
	 *
	 * @param value - any finite value
	 * @return the closest whole number, a tie is resolved away from zero
	 */
	public static long roundHalfAwayFromZero( final double value )
	{
		return value < 0 ? -Math.round( -value ) : Math.round( value );
	}

	/** @return the nominal shear along x in raw pixels per plane */
	public double shearX() { return sx; }

	/** @return the nominal shear along y in raw pixels per plane */
	public double shearY() { return sy; }

	/** @return the nominal shear (sx, sy) in raw pixels per plane */
	public double[] shear() { return new double[] { sx, sy }; }

	/** @return the size of the raw stack at full resolution (W, H, D) in pixels */
	public long[] rawSize() { return rawSize.clone(); }

	/**
	 * @return the geometry of level 0 (full resolution): the factors (1, 1, 1) and the raw size
	 */
	public Level level0() { return level0; }

	/**
	 * The geometry of one pyramid level.
	 *
	 * @param factors - the downsampling factors (fx, fy, fz) of the level relative to the raw stack
	 * @param rawLevelSize - the size of the raw level (W_L, H_L, D_L) in level pixels, as the base image loader reports
	 * 		it (it is not derived from the raw size and the factors, writers round differently)
	 * @return the geometry of the level
	 */
	public Level level( final double[] factors, final long[] rawLevelSize )
	{
		return new Level( factors, rawLevelSize );
	}

	/**
	 * The geometry of one pyramid level.
	 *
	 * @param factors - the downsampling factors (fx, fy, fz) of the level relative to the raw stack
	 * @param rawLevelSize - the size of the raw level (W_L, H_L, D_L) in level pixels, as the base image loader reports it
	 * @return the geometry of the level
	 */
	public Level level( final double[] factors, final Dimensions rawLevelSize )
	{
		return new Level( factors, rawLevelSize.dimensionsAsLongArray() );
	}

	/**
	 * The leftover shear of level 0: nominal minus integer shear, in raw pixels per plane. Its magnitude is at most 0.5
	 * in each axis. It is the shear term of the "calibration" transform ({@link #calibration(double, double, double)}).
	 *
	 * @return the leftover (lx, ly) of level 0 in raw pixels per plane
	 */
	public double[] leftover()
	{
		return level0.leftover();
	}

	/**
	 * Maps level-0 canvas pixels to true (deskewed) raw pixels: the leftover shear of level 0 with the canvas offset
	 * taken out again, so that raw pixel (0, 0, 0) is at (0, 0, 0) for either sign of the shear:
	 *
	 * <pre>
	 * 1   0   lx   -offsetX
	 * 0   1   ly   -offsetY
	 * 0   0   1     0
	 * </pre>
	 *
	 * A raw pixel (x, y, z) of level 0, which the loader puts at canvas (x + nx * z + offsetX, y + ny * z + offsetY, z),
	 * is mapped to (x + sx * z, y + sy * z, z).
	 *
	 * @return the transform from level-0 canvas pixels to true raw pixels (a new instance)
	 */
	public AffineTransform3D canvasToTrue()
	{
		final double[] l = level0.leftover();

		final AffineTransform3D t = new AffineTransform3D();
		t.set(
				1.0, 0.0, l[ 0 ], -level0.offset[ 0 ],
				0.0, 1.0, l[ 1 ], -level0.offset[ 1 ],
				0.0, 0.0, 1.0, 0.0 );

		return t;
	}

	/**
	 * The matrix of the "calibration" entry of a sheared view's transform list: the calibration scaling times the
	 * leftover shear of level 0, with the canvas offset taken out again in the translation column. It maps level-0
	 * canvas pixels to calibrated true coordinates, and raw pixel (0, 0, 0) to (0, 0, 0):
	 *
	 * <pre>
	 * calX   0      calX * lx   -calX * offsetX
	 * 0      calY   calY * ly   -calY * offsetY
	 * 0      0      calZ         0
	 * </pre>
	 *
	 * The diagonal stays the scaling, so code that reads the diagonal of the calibration keeps working. For an
	 * unsheared stack (shear 0) this is the plain scaling. Example (View_A of the design: shear 13.52, voxel size
	 * 0.0618 x 0.1236 x 0.549 um, calibration 1, 2, 8.883): the first row is (1, 0, -0.48, 0).
	 *
	 * @param calX - the calibration scaling of x (voxel size of x / the smallest voxel size, as
	 * 		{@code DatasetCreationUtils.createViewRegistrations} computes it)
	 * @param calY - the calibration scaling of y
	 * @param calZ - the calibration scaling of z (the voxel size of z is the plane spacing along the optical axis)
	 * @return the matrix of the "calibration" entry (a new instance)
	 */
	public AffineTransform3D calibration( final double calX, final double calY, final double calZ )
	{
		final double[] l = level0.leftover();

		// written out instead of concatenated so that the diagonal is exactly the scaling
		// and the entries of an unsheared axis are exactly 0 (and not -0)
		final AffineTransform3D t = new AffineTransform3D();
		t.set(
				calX, 0.0, calX * l[ 0 ], 0.0 - calX * level0.offset[ 0 ],
				0.0, calY, calY * l[ 1 ], 0.0 - calY * level0.offset[ 1 ],
				0.0, 0.0, calZ, 0.0 );

		return t;
	}

	/**
	 * The matrix of the "calibration" entry for a voxel size, see {@link #calibration(double, double, double)}; the
	 * scaling of each axis is its voxel size divided by {@code minResolution}.
	 *
	 * @param voxelSize - the voxel size of the view (z = the plane spacing along the optical axis)
	 * @param minResolution - the smallest voxel size of the dataset, in the unit of the voxel size
	 * @return the matrix of the "calibration" entry (a new instance)
	 */
	public AffineTransform3D calibration( final VoxelDimensions voxelSize, final double minResolution )
	{
		return calibration(
				voxelSize.dimension( 0 ) / minResolution,
				voxelSize.dimension( 1 ) / minResolution,
				voxelSize.dimension( 2 ) / minResolution );
	}

	/**
	 * The pyramid rule for sheared stacks: a downsampling step may halve z (average two planes) only if the two planes
	 * it averages are at most half a pixel apart at the new level, in both sheared axes:
	 * {@code |sx| * fzOld / fxNew <= 0.5} and {@code |sy| * fzOld / fyNew <= 0.5}. This comes on top of the usual
	 * rule of a pyramid proposal (z is not downsampled while it is the coarsest axis).
	 *
	 * @param fzOld - the z factor of the level that is downsampled
	 * @param fxNew - the x factor of the new level
	 * @param fyNew - the y factor of the new level
	 * @return whether the new level may have the z factor 2 * fzOld
	 */
	public boolean mayHalveZ( final double fzOld, final double fxNew, final double fyNew )
	{
		return Math.abs( sx ) * fzOld / fxNew <= 0.5 && Math.abs( sy ) * fzOld / fyNew <= 0.5;
	}

	/**
	 * Whether an existing pyramid level can be served as a sheared level. A level without a z factor always can. A
	 * level with a z factor has averaged raw planes; it is accepted if its shear is at most 1 pixel per level plane in
	 * both axes ({@code |sx| * fz / fx <= 1} and {@code |sy| * fz / fy <= 1}), and is to be skipped otherwise.
	 *
	 * @param factors - the downsampling factors (fx, fy, fz) of the level
	 * @return whether the level is accepted
	 */
	public boolean acceptsLevel( final double[] factors )
	{
		if ( factors[ 2 ] <= 1.0 )
			return true;

		return Math.abs( sx * factors[ 2 ] / factors[ 0 ] ) <= 1.0 && Math.abs( sy * factors[ 2 ] / factors[ 1 ] ) <= 1.0;
	}

	@Override
	public boolean equals( final Object o )
	{
		if ( this == o )
			return true;

		if ( !( o instanceof ShearGeometry ) )
			return false;

		final ShearGeometry other = ( ShearGeometry ) o;

		return Double.compare( sx, other.sx ) == 0 && Double.compare( sy, other.sy ) == 0 && Arrays.equals( rawSize, other.rawSize );
	}

	@Override
	public int hashCode()
	{
		return 31 * ( 31 * Double.hashCode( sx ) + Double.hashCode( sy ) ) + Arrays.hashCode( rawSize );
	}

	@Override
	public String toString()
	{
		return "shear (" + sx + ", " + sy + ") px/plane, raw size " + rawSize[ 0 ] + "x" + rawSize[ 1 ] + "x" + rawSize[ 2 ];
	}

	/**
	 * The geometry of one pyramid level of a sheared stack: its integer shear, its canvas, the mapping between raw
	 * level pixels and canvas pixels, the level transform, the extent and the valid region. All pixel quantities are in
	 * pixels of this level unless stated otherwise.
	 */
	public class Level
	{
		private final double[] factors;
		private final long[] size;
		private final double[] levelShear;
		private final long[] n;
		private final long[] offset;
		private final long[] canvasSize;

		private Level( final double[] factors, final long[] rawLevelSize )
		{
			if ( factors == null || factors.length != 3 || rawLevelSize == null || rawLevelSize.length != 3 )
				throw new IllegalArgumentException( "Factors and size of a level must have three dimensions." );

			for ( int d = 0; d < 3; ++d )
				if ( !( factors[ d ] > 0 ) || rawLevelSize[ d ] < 1 )
					throw new IllegalArgumentException( "Factors and size of a level must be positive, but are " + Arrays.toString( factors ) + " and " + Arrays.toString( rawLevelSize ) + "." );

			this.factors = factors.clone();
			this.size = rawLevelSize.clone();

			// the shear of the level in level pixels per level plane, rounded on its own
			this.levelShear = new double[] { sx * factors[ 2 ] / factors[ 0 ], sy * factors[ 2 ] / factors[ 1 ] };
			this.n = new long[] { roundHalfAwayFromZero( levelShear[ 0 ] ), roundHalfAwayFromZero( levelShear[ 1 ] ) };

			// the canvas starts at 0 for a negative shear as well (plane 0 then sits at |n| * (D_L - 1))
			this.offset = new long[] {
					n[ 0 ] < 0 ? -n[ 0 ] * ( size[ 2 ] - 1 ) : 0,
					n[ 1 ] < 0 ? -n[ 1 ] * ( size[ 2 ] - 1 ) : 0,
					0 };

			this.canvasSize = new long[] {
					size[ 0 ] + Math.abs( n[ 0 ] ) * ( size[ 2 ] - 1 ),
					size[ 1 ] + Math.abs( n[ 1 ] ) * ( size[ 2 ] - 1 ),
					size[ 2 ] };
		}

		/** @return the downsampling factors (fx, fy, fz) of the level */
		public double[] factors() { return factors.clone(); }

		/** @return the size of the raw level (W_L, H_L, D_L) */
		public long[] rawSize() { return size.clone(); }

		/**
		 * @return the shear of the level before rounding, {@code (sx * fz / fx, sy * fz / fy)}, in level pixels per
		 * 		level plane
		 */
		public double[] shear() { return levelShear.clone(); }

		/**
		 * The integer shear of the level: its shear rounded half away from zero. Plane z of the raw level is shifted by
		 * {@code n * z} pixels in the canvas.
		 *
		 * @return the integer shear (nx, ny) in level pixels per level plane
		 */
		public long[] integerShear() { return n.clone(); }

		/**
		 * @param d - 0 (x) or 1 (y)
		 * @return the integer shear of that axis in level pixels per level plane
		 */
		public long integerShear( final int d ) { return n[ d ]; }

		/** @return whether the integer shear of the level is 0 in x and y, i.e. the canvas is the raw level itself */
		public boolean isIdentity() { return n[ 0 ] == 0 && n[ 1 ] == 0; }

		/**
		 * @return the integer shear of the level expressed in raw pixels (of level 0) per raw plane,
		 * 		{@code (nx * fx / fz, ny * fy / fz)}
		 */
		public double[] integerShearRaw()
		{
			return new double[] { n[ 0 ] * factors[ 0 ] / factors[ 2 ], n[ 1 ] * factors[ 1 ] / factors[ 2 ] };
		}

		/**
		 * The leftover of the level: its shear minus its integer shear. Its magnitude is at most 0.5. The leftover of
		 * level 0 is in the calibration, the leftover of a coarser level is carried by its level transform.
		 *
		 * @return the leftover (lx, ly) in level pixels per level plane
		 */
		public double[] leftover()
		{
			return new double[] { levelShear[ 0 ] - n[ 0 ], levelShear[ 1 ] - n[ 1 ] };
		}

		/**
		 * @return the leftover of the level expressed in raw pixels (of level 0) per raw plane: the nominal shear minus
		 * 		{@link #integerShearRaw()}
		 */
		public double[] leftoverRaw()
		{
			final double[] nRaw = integerShearRaw();

			return new double[] { sx - nRaw[ 0 ], sy - nRaw[ 1 ] };
		}

		/**
		 * The size of the canvas of the level: {@code W_L + |nx| * (D_L - 1)} wide, {@code H_L + |ny| * (D_L - 1)}
		 * high, D_L planes. It is not the level-0 canvas divided by the factors.
		 *
		 * @return the size of the canvas in level pixels
		 */
		public long[] canvasSize() { return canvasSize.clone(); }

		/**
		 * The offset that makes the canvas start at 0: {@code |n| * (D_L - 1)} for an axis with a negative integer
		 * shear, 0 otherwise (and 0 in z). Raw plane 0 sits at this offset in the canvas.
		 *
		 * @return the canvas offset (offsetX, offsetY, 0) in level pixels
		 */
		public long[] canvasOffset() { return offset.clone(); }

		/**
		 * By how many pixels plane z of the raw level is shifted in the canvas:
		 * {@code canvas = raw + planeOffset( d, z )}, i.e. {@code canvasOffset + n * z}. It is never negative for a
		 * plane of the level.
		 *
		 * @param d - 0 (x) or 1 (y)
		 * @param z - the plane of the level
		 * @return the shift of that plane along the axis in level pixels
		 */
		public long planeOffset( final int d, final long z ) { return offset[ d ] + n[ d ] * z; }

		/**
		 * The mapping from raw level pixels to canvas pixels of the level, {@code canvas = raw + n * z + offset}. All
		 * its entries are whole numbers:
		 *
		 * <pre>
		 * 1   0   nx   offsetX
		 * 0   1   ny   offsetY
		 * 0   0   1    0
		 * </pre>
		 *
		 * Together with {@link #rawBox()} it is the extent of the view at this level (the footprint).
		 *
		 * @return the transform from raw level pixels to canvas pixels (a new instance)
		 */
		public AffineTransform3D rawToCanvas()
		{
			final AffineTransform3D t = new AffineTransform3D();
			t.set(
					1.0, 0.0, n[ 0 ], offset[ 0 ],
					0.0, 1.0, n[ 1 ], offset[ 1 ],
					0.0, 0.0, 1.0, 0.0 );

			return t;
		}

		/**
		 * The mapping from canvas pixels of the level to raw level pixels, {@code raw = canvas - n * z - offset}, the
		 * inverse of {@link #rawToCanvas()}.
		 *
		 * @return the transform from canvas pixels to raw level pixels (a new instance)
		 */
		public AffineTransform3D canvasToRaw()
		{
			final AffineTransform3D t = new AffineTransform3D();
			t.set(
					1.0, 0.0, -n[ 0 ], -offset[ 0 ],
					0.0, 1.0, -n[ 1 ], -offset[ 1 ],
					0.0, 0.0, 1.0, 0.0 );

			return t;
		}

		/**
		 * The standard level transform of the raw level (raw level pixels to raw level-0 pixels): the scaling by the
		 * factors and the half-pixel offset {@code (f - 1) / 2}, what BigDataViewer's
		 * {@code MipmapTransforms.getMipmapTransformDefault} gives.
		 *
		 * @return the level transform of the raw level (a new instance)
		 */
		public AffineTransform3D rawLevelTransform()
		{
			final AffineTransform3D t = new AffineTransform3D();

			for ( int d = 0; d < 3; ++d )
			{
				t.set( factors[ d ], d, d );
				t.set( 0.5 * ( factors[ d ] - 1 ), d, 3 );
			}

			return t;
		}

		/**
		 * The level transform of the sheared level: canvas pixels of this level to canvas pixels of level 0, with the
		 * standard level transform of the raw level ({@link #rawLevelTransform()}). See
		 * {@link #levelTransform(AffineTransform3D)}.
		 *
		 * @return the level transform (a new instance)
		 */
		public AffineTransform3D levelTransform()
		{
			return levelTransform( rawLevelTransform() );
		}

		/**
		 * The level transform of the sheared level: canvas pixels of this level to canvas pixels of level 0. The
		 * canvases of two levels do not nest (every level rounds its shear on its own), so the transform carries a
		 * shear term and an extra shift. It is built as the composition
		 *
		 * <pre>
		 * offset0 * shear( n0 ) * rawLevelTransform * shear( nL )^-1 * offsetL^-1
		 * </pre>
		 *
		 * i.e. {@code level0.rawToCanvas() * rawLevelTransform * this.canvasToRaw()}. For positive shears and the
		 * standard transform of the raw level this is, for x (the same for y):
		 * {@code X0 = fx * XL + (n0 * fz - fx * nL) * ZL + (fx - 1) / 2 + n0 * (fz - 1) / 2}.
		 *
		 * @param rawLevelTransform - the level transform the base image loader reports for the raw level (raw level
		 * 		pixels to raw level-0 pixels)
		 * @return the level transform (a new instance)
		 */
		public AffineTransform3D levelTransform( final AffineTransform3D rawLevelTransform )
		{
			final AffineTransform3D t = level0.rawToCanvas();
			t.concatenate( rawLevelTransform );
			t.concatenate( canvasToRaw() );

			return t;
		}

		/**
		 * The whole raw level as an interval, [0, size - 1]. Together with {@link #rawToCanvas()} it is the extent of
		 * the view for planning (overlap tests, bounding boxes): the footprint, a parallelepiped in the canvas, never
		 * the canvas box.
		 *
		 * @return the raw box of the level in raw level pixels
		 */
		public Interval rawBox()
		{
			return new FinalInterval( new long[] { 0, 0, 0 }, new long[] { size[ 0 ] - 1, size[ 1 ] - 1, size[ 2 ] - 1 } );
		}

		/**
		 * Where the pixels of the level may be used when they are interpolated: the raw box with a border of
		 * {@code |n|} pixels on each sheared axis. In the canvas, two neighbouring planes at the same position come
		 * from raw pixels a whole integer shear apart, so closer to a slanted face the interpolation would read data
		 * from one plane and padding from the other. It is to be used with {@link #rawToCanvas()} (or its inverse), as
		 * the extent. The border applies to validity only.
		 *
		 * @return the valid region in raw level pixels; it is empty (min &gt; max) if the level is narrower than twice
		 * 		its integer shear
		 */
		public Interval validRawBox()
		{
			final long bx = Math.abs( n[ 0 ] );
			final long by = Math.abs( n[ 1 ] );

			return new FinalInterval( new long[] { bx, by, 0 }, new long[] { size[ 0 ] - 1 - bx, size[ 1 ] - 1 - by, size[ 2 ] - 1 } );
		}

		/**
		 * @return the canvas of the level as an interval, [0, canvasSize - 1], in canvas pixels
		 */
		public Interval canvasBox()
		{
			return new FinalInterval( new long[] { 0, 0, 0 }, new long[] { canvasSize[ 0 ] - 1, canvasSize[ 1 ] - 1, canvasSize[ 2 ] - 1 } );
		}

		/**
		 * The skew of one axis of the level: the angle by which the canvas grid of the level is tilted against the true
		 * camera frame, {@code tan( skew ) = leftover in level pixels per plane * level pixel size / level plane
		 * spacing}. Coarser levels are more skewed, because the integer shear of a level is a multiple of its pixel
		 * size.
		 *
		 * @param voxelSize - the voxel size (x, y, z) of the raw stack at full resolution, z = the plane spacing along
		 * 		the optical axis
		 * @param d - 0 (x) or 1 (y)
		 * @return the signed skew of that axis in degrees
		 */
		public double skew( final double[] voxelSize, final int d )
		{
			return Math.toDegrees( Math.atan( ( levelShear[ d ] - n[ d ] ) * voxelSize[ d ] * factors[ d ] / ( voxelSize[ 2 ] * factors[ 2 ] ) ) );
		}

		/**
		 * The skew of the level: the angle between the z axis of its canvas grid and the optical axis,
		 * {@code tan( skew ) = |leftover * level pixel size| / level plane spacing} with the leftover of both axes
		 * combined. With a shear along one axis it is the magnitude of {@link #skew(double[], int)} of that axis.
		 *
		 * @param voxelSize - the voxel size (x, y, z) of the raw stack at full resolution, z = the plane spacing along
		 * 		the optical axis
		 * @return the skew in degrees, 0 or larger
		 */
		public double skew( final double[] voxelSize )
		{
			final double lx = ( levelShear[ 0 ] - n[ 0 ] ) * voxelSize[ 0 ] * factors[ 0 ];
			final double ly = ( levelShear[ 1 ] - n[ 1 ] ) * voxelSize[ 1 ] * factors[ 1 ];

			return Math.toDegrees( Math.atan( Math.hypot( lx, ly ) / ( voxelSize[ 2 ] * factors[ 2 ] ) ) );
		}

		/**
		 * @param voxelSize - the voxel size of the raw stack at full resolution, z = the plane spacing along the optical
		 * 		axis
		 * @return the skew of the level in degrees, see {@link #skew(double[])}
		 */
		public double skew( final VoxelDimensions voxelSize )
		{
			return skew( new double[] { voxelSize.dimension( 0 ), voxelSize.dimension( 1 ), voxelSize.dimension( 2 ) } );
		}

		@Override
		public String toString()
		{
			return "level " + Arrays.toString( factors ) + ": raw size " + Arrays.toString( size ) + ", integer shear (" + n[ 0 ] + ", " + n[ 1 ] + "), canvas " + Arrays.toString( canvasSize );
		}
	}
}
