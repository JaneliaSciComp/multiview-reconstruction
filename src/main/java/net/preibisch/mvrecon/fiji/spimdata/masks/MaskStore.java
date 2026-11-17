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
package net.preibisch.mvrecon.fiji.spimdata.masks;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.DatasetAttributes;
import org.janelia.saalfeldlab.n5.GzipCompression;
import org.janelia.saalfeldlab.n5.KeyValueAccess;
import org.janelia.saalfeldlab.n5.N5Reader;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.janelia.saalfeldlab.n5.universe.metadata.axes.Axis;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.OmeNgffMetadata;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.OmeNgffMultiScaleMetadata;

import net.imglib2.FinalInterval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.blocks.PrimitiveBlocks;
import net.imglib2.cache.img.CellLoader;
import net.imglib2.converter.Converter;
import net.imglib2.converter.Converters;
import net.imglib2.img.basictypeaccess.AccessFlags;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask.Plane;
import net.preibisch.mvrecon.process.validregion.BinaryMask;
import net.preibisch.mvrecon.process.validregion.ImageMask;
import util.Lazy;
import util.URITools;

/**
 * The stored masks of a dataset: the container {@code masks.zarr} next to the XML.
 *
 * <h2>Layout</h2>
 * A Zarr v3 container (as {@code interestpoints.zarr}), one group per mask, each a small OME-Zarr 0.5 image:
 *
 * <pre>
 * masks.zarr/zarr.json
 * masks.zarr/&lt;name&gt;/zarr.json     attributes: ome (multiscales: axes, one dataset per level), mvr_mask (the marker)
 * masks.zarr/&lt;name&gt;/0             UINT8, the mask: 255 = valid, 0 = invalid
 * masks.zarr/&lt;name&gt;/1, 2, ...     UINT8, coarser levels made with AND
 * </pre>
 *
 * <ul>
 * <li><b>Dimensionality.</b> A mask is stored in its own dimensionality, without channel or time axes: a 3D mask as
 * a 3D array with the OME axes z, y, x (which the N5 API reports reversed, as x, y, z), a 2D mask as a 2D array
 * with the two axes of its plane (XY: y, x; XZ: z, x; YZ: z, y). That is what an outside tool writes for a 3D or 2D
 * array, so a mask written by such a tool is read by the same code ({@link #readSource}), which also takes 4D and
 * 5D arrays whose channel and time axes have the size 1 (what MVR's image export writes), Zarr v2 with OME-Zarr 0.4
 * metadata, and a plain array without metadata.</li>
 * <li><b>Marker.</b> The attribute {@value #MARKER} of the group ({@link Marker}: version, plane, downsampling of
 * the mask, the factors of its levels) says that the mask was written by MVR and is <i>conforming</i>: 8 bit
 * unsigned, only 0 and 255, with AND levels. It is written last, and it is all that is looked at to tell
 * ({@link #isConforming}): the data is not read. A mask from elsewhere becomes conforming by being imported
 * ({@code MaskTools.importMask}), which copies it.</li>
 * <li><b>Levels.</b> Level 0 is the mask as it was given; it is defined on the stored image of a view at the
 * downsampling of the {@link StoredMask}. A coarser level has whole factors (x, y, z) relative to level 0 and is
 * made with AND: a voxel is valid only if every voxel of level 0 it covers is valid; its size is the size of level 0
 * divided by the factors, rounded up, so that every voxel of level 0 is covered. Which levels there are is decided
 * when the mask is written (the import takes the pyramids of the views the mask is assigned to); a level that is
 * missing only costs time, never correctness, because a mask is looked up with AND from the best level there is
 * ({@link Levels#levelFor}).</li>
 * </ul>
 *
 * <h2>Life cycle</h2>
 * <ul>
 * <li>A mask is written once, by one writer, under a name that is not taken ({@link #uniqueName}); it is never
 * overwritten or changed. Groups are independent and there is no index, so writers of different masks do not
 * interfere (the driver of a distributed run chooses the names).</li>
 * <li>Nothing is ever deleted implicitly: removing a mask from views or from the XML leaves its data
 * ({@link #remove} is the explicit way).</li>
 * <li>A mask that a dataset lists but whose data is gone does not keep the dataset from loading; using it fails
 * ({@link #levels}), also if it is removed while it is opened ({@link #existenceCheckMillis}).</li>
 * <li>When a dataset is saved to another location, the stored masks it uses are copied there
 * ({@code MaskTools.save}).</li>
 * </ul>
 *
 * <p>
 * There is one instance per dataset directory for the whole JVM ({@link #get(URI)}).
 * </p>
 */
public class MaskStore
{
	/** the name of the container next to the XML */
	public static final String CONTAINER = "masks.zarr";

	/** the attribute of a mask group that marks a mask written by MVR */
	public static final String MARKER = "mvr_mask";

	/** the version of the layout of a mask */
	public static final String VERSION = "1.0";

	/**
	 * A mask that was opened is kept opened; whether it still exists is looked at again when it is asked for and the
	 * last look is older than this, in milliseconds. So a mask that is deleted while the JVM runs is noticed, without
	 * a request per view.
	 */
	public static long existenceCheckMillis = 2000;

	/** the chunks of a 3D and of a 2D mask */
	private static final int[] BLOCK_3D = new int[] { 64, 64, 64 }, BLOCK_2D = new int[] { 256, 256 };

	private static final ConcurrentHashMap< String, MaskStore > stores = new ConcurrentHashMap<>();

	/**
	 * @param basePath - the dataset directory ({@code SpimData2.getBasePathURI()})
	 * @return the store of the masks next to an XML in that directory (it does not have to exist)
	 */
	public static MaskStore get( final URI basePath )
	{
		return stores.computeIfAbsent( key( basePath ), k -> new MaskStore( basePath ) );
	}

	/** one key per directory: {@code file:/x/}, {@code file:///x} and {@code file:///x/} are the same */
	static String key( final URI uri )
	{
		if ( URITools.isFile( uri ) )
			return java.nio.file.Paths.get( uri ).toAbsolutePath().normalize().toString();

		final String s = uri.toString();

		return s.endsWith( "/" ) ? s.substring( 0, s.length() - 1 ) : s;
	}

	/**
	 * What the marker attribute of a mask group holds.
	 */
	public static class Marker
	{
		/** the version of the layout, {@value MaskStore#VERSION} */
		public String version;

		/** "XYZ" for a 3D mask, otherwise the plane of a 2D mask: "XY", "XZ" or "YZ" */
		public String plane;

		/** the downsampling (x, y, z) of the stored image that level 0 is defined at */
		public long[] downsampling;

		/** per level its factors (x, y, z) relative to level 0; the first is (1, 1, 1) */
		public long[][] levels;
	}

	private final URI basePath, containerURI;

	/** key-value access to the location of the container, works before it exists */
	private final KeyValueAccess kva;

	/** the masks that were opened, by name */
	private final ConcurrentHashMap< String, Levels > opened = new ConcurrentHashMap<>();

	/** when it was last looked at whether an opened mask still exists */
	private final ConcurrentHashMap< String, Long > checked = new ConcurrentHashMap<>();

	private MaskStore( final URI basePath )
	{
		this.basePath = basePath;
		this.containerURI = URITools.toURI( URITools.appendName( basePath, CONTAINER ) );
		this.kva = URITools.getKeyValueAccess( containerURI );
	}

	/** @return the dataset directory */
	public URI getBasePath() { return basePath; }

	/** @return the location of the container {@code masks.zarr} */
	public URI getContainerURI() { return containerURI; }

	/**
	 * @param name - the name of a mask
	 * @return where the mask is (or would be), for messages
	 */
	public String location( final String name )
	{
		final String container = containerURI.toString();

		return container + ( container.endsWith( "/" ) ? "" : "/" ) + name;
	}

	/** @return whether the container exists */
	public boolean exists()
	{
		return kva.exists( kva.compose( containerURI, "zarr.json" ) );
	}

	/**
	 * @param name - the name of a mask
	 * @return whether the container has a group of that name (whatever it holds)
	 */
	public boolean exists( final String name )
	{
		return kva.exists( kva.compose( containerURI, name, "zarr.json" ) );
	}

	/**
	 * @param name - the name of a mask
	 * @return the marker of the mask, null if there is no such group or it has no marker (it was not written by MVR)
	 */
	public Marker marker( final String name )
	{
		if ( !exists( name ) )
			return null;

		try ( final N5Reader reader = URITools.instantiateN5Reader( StorageFormat.ZARR, containerURI ) )
		{
			return reader.getAttribute( name, MARKER, Marker.class );
		}
	}

	/**
	 * Whether a mask of the container can be used as it is: it has the marker of a mask written by MVR, of a version
	 * this code reads. The data is not read.
	 *
	 * @param name - the name of a mask
	 * @return whether the mask is conforming
	 */
	public boolean isConforming( final String name )
	{
		return isConforming( marker( name ) );
	}

	private static boolean isConforming( final Marker marker )
	{
		if ( marker == null || marker.version == null || !marker.version.startsWith( VERSION.substring( 0, VERSION.indexOf( '.' ) + 1 ) ) )
			return false;

		try
		{
			Plane.valueOf( marker.plane );
		}
		catch ( final RuntimeException e )
		{
			return false;
		}

		return marker.downsampling != null && marker.downsampling.length == 3 && marker.levels != null && marker.levels.length > 0;
	}

	/**
	 * @param wanted - a name for a new mask
	 * @return the name if the container has no group of that name, otherwise the name with the smallest number of
	 * 		2 or more appended that is free ("tissue-2"); characters that do not belong into a group name are replaced
	 */
	public String uniqueName( final String wanted )
	{
		String base = wanted == null ? "" : wanted.trim().replaceAll( "[^A-Za-z0-9._-]+", "_" );

		if ( base.isEmpty() || base.equals( "." ) || base.equals( ".." ) )
			base = "mask";

		if ( !exists( base ) )
			return base;

		for ( int i = 2; ; ++i )
			if ( !exists( base + "-" + i ) )
				return base + "-" + i;
	}

	/**
	 * Writes a mask: level 0 with every value that is not 0 as 255, the coarser levels made with AND, the OME-Zarr
	 * metadata and, last, the marker. The mask is not held in memory: it is read and written in chunks.
	 *
	 * @param mask - the name (a group of that name must not exist), the plane and the downsampling of the mask
	 * @param level0 - the mask: its dimensions are the axes of the plane in ascending order (3D: x, y, z; XY: x, y;
	 * 		XZ: x, z; YZ: y, z); 0 (or NaN) = invalid, anything else = valid
	 * @param levelFactors - the factors (x, y, z) of the coarser levels to write, relative to level 0; whole numbers
	 * 		of at least 1 (the factor of the axis a 2D mask is constant along is ignored); null or empty for none
	 * @return the mask as it was written, opened
	 * @throws IllegalStateException if a group of that name exists
	 */
	public synchronized Levels write( final StoredMask mask, final RandomAccessibleInterval< ? extends RealType< ? > > level0, final Collection< long[] > levelFactors )
	{
		final Plane plane = mask.plane();
		final String name = mask.name();

		if ( level0.numDimensions() != plane.numDimensions() )
			throw new IllegalArgumentException( "A " + ( plane == Plane.XYZ ? "3D" : "2D " + plane ) + " mask has " + plane.numDimensions() + " dimensions, the image has " + level0.numDimensions() + "." );

		if ( exists( name ) )
			throw new IllegalStateException( "A mask '" + name + "' exists already in " + containerURI + ". Masks are never overwritten, choose another name." );

		final List< long[] > factors = levels( plane, levelFactors );
		final int[] blockSize = plane.numDimensions() == 3 ? BLOCK_3D : BLOCK_2D;

		final RandomAccessibleInterval< UnsignedByteType > binary = binary( level0 );
		final List< RandomAccessibleInterval< UnsignedByteType > > written = new ArrayList<>();

		try ( final N5Writer writer = URITools.instantiateN5Writer( StorageFormat.ZARR, containerURI ) )
		{
			writer.createGroup( name );

			for ( int l = 0; l < factors.size(); ++l )
			{
				final RandomAccessibleInterval< UnsignedByteType > img;

				if ( l == 0 )
				{
					img = binary;
				}
				else
				{
					// from the coarsest level written so far that this one is a multiple of
					int from = 0;

					for ( int k = 1; k < l; ++k )
						if ( divides( factors.get( k ), factors.get( l ) ) && volume( factors.get( k ) ) > volume( factors.get( from ) ) )
							from = k;

					final long[] relative = new long[ 3 ];

					for ( int d = 0; d < 3; ++d )
						relative[ d ] = factors.get( l )[ d ] / factors.get( from )[ d ];

					img = and( written.get( from ), plane.fromXYZ( relative ), blockSize );
				}

				N5Utils.save( img, writer, name + "/" + l, blockSize, new GzipCompression() );

				// what was written is the source of the coarser levels
				written.add( N5Utils.open( writer, name + "/" + l ) );
			}

			final Marker marker = new Marker();
			marker.version = VERSION;
			marker.plane = plane.name();
			marker.downsampling = mask.downsampling();
			marker.levels = factors.toArray( new long[ 0 ][] );

			final OmeNgffMetadata ome = omeMetadata( name, mask, factors );

			writer.setAttribute( name, "ome", ome );
			writer.setAttribute( name, "ome/version", ome.version );

			// last: a mask without a marker is not complete
			writer.setAttribute( name, MARKER, marker );
		}

		opened.remove( name );

		return levels( mask );
	}

	/** @return (1, 1, 1) and the distinct coarser factors, the finest first */
	private static List< long[] > levels( final Plane plane, final Collection< long[] > levelFactors )
	{
		final List< long[] > levels = new ArrayList<>();
		levels.add( new long[] { 1, 1, 1 } );

		if ( levelFactors != null )
			for ( final long[] f : levelFactors )
			{
				if ( f == null || f.length != 3 )
					throw new IllegalArgumentException( "The factors of a level are (x, y, z), not " + Arrays.toString( f ) + "." );

				final long[] factors = new long[] { 1, 1, 1 };

				for ( int d = 0; d < 3; ++d )
				{
					if ( plane.dimensionOf( d ) < 0 )
						continue;

					if ( f[ d ] < 1 )
						throw new IllegalArgumentException( "The factors of a level must be at least 1, not " + Arrays.toString( f ) + "." );

					factors[ d ] = f[ d ];
				}

				if ( levels.stream().noneMatch( l -> Arrays.equals( l, factors ) ) )
					levels.add( factors );
			}

		levels.sort( ( a, b ) -> Long.compare( volume( a ), volume( b ) ) );

		return levels;
	}

	private static long volume( final long[] factors )
	{
		return factors[ 0 ] * factors[ 1 ] * factors[ 2 ];
	}

	/** @return whether every factor of b is a multiple of the one of a */
	static boolean divides( final long[] a, final long[] b )
	{
		for ( int d = 0; d < a.length; ++d )
			if ( b[ d ] % a[ d ] != 0 )
				return false;

		return true;
	}

	/** the OME-Zarr metadata of a mask: its axes, and per level the scale (pixels of the stored image per voxel) and the offset of its first voxel */
	private static OmeNgffMetadata omeMetadata( final String name, final StoredMask mask, final List< long[] > factors )
	{
		final Plane plane = mask.plane();
		final int[] axes = plane.axes();
		final int n = axes.length;
		final String[] names = new String[] { "x", "y", "z" };

		// OME axes are in the order of the array (the reverse of the dimensions of the N5 API): the last axis first
		final Axis[] omeAxes = new Axis[ n ];

		for ( int i = 0; i < n; ++i )
			omeAxes[ i ] = new Axis( Axis.SPACE, names[ axes[ n - 1 - i ] ], null );

		final String[] paths = new String[ factors.size() ];
		final double[][] scales = new double[ factors.size() ][ n ];
		final double[][] translations = new double[ factors.size() ][ n ];

		for ( int l = 0; l < factors.size(); ++l )
		{
			paths[ l ] = Integer.toString( l );

			for ( int i = 0; i < n; ++i )
			{
				final double f = mask.downsampling()[ axes[ i ] ] * factors.get( l )[ axes[ i ] ];

				scales[ l ][ i ] = f;
				translations[ l ][ i ] = ( f - 1 ) / 2;
			}
		}

		return OmeNgffMetadata.buildForWriting( n, name, "0.5", omeAxes, paths, scales, translations );
	}

	/**
	 * @param img - any image
	 * @return the image as a mask with a min of 0: 255 where it is not 0 (and not NaN), 0 elsewhere
	 */
	@SuppressWarnings( { "unchecked", "rawtypes" } )
	public static RandomAccessibleInterval< UnsignedByteType > binary( final RandomAccessibleInterval< ? extends RealType< ? > > img )
	{
		final Converter< RealType, UnsignedByteType > converter = ( i, o ) -> {
			final double v = i.getRealDouble();
			o.set( v != 0 && !Double.isNaN( v ) ? BinaryMask.VALID : BinaryMask.INVALID );
		};

		return Converters.convert( ( RandomAccessibleInterval< RealType > ) ( RandomAccessibleInterval ) Views.zeroMin( ( RandomAccessibleInterval ) img ), converter, new UnsignedByteType() );
	}

	/**
	 * A coarser level of a mask, made with AND: voxel v of the result is valid ({@value BinaryMask#VALID}) only if
	 * every voxel {@code [f * v, f * v + f - 1]} of the finer mask that exists is valid. The result has the size of
	 * the finer mask divided by the factors, rounded up, and is computed in cells when it is read.
	 *
	 * @param finer - a mask with a min of 0: 0 = invalid, anything else = valid
	 * @param factors - the factors per dimension of the mask, whole numbers of at least 1
	 * @param cellSize - the size of the cells the result is computed in
	 * @return the coarser mask
	 */
	public static RandomAccessibleInterval< UnsignedByteType > and( final RandomAccessibleInterval< UnsignedByteType > finer, final long[] factors, final int[] cellSize )
	{
		final int n = finer.numDimensions();
		final long[] size = new long[ n ];
		final int[] cell = new int[ n ];

		for ( int d = 0; d < n; ++d )
		{
			size[ d ] = ( finer.dimension( d ) + factors[ d ] - 1 ) / factors[ d ];
			cell[ d ] = ( int ) Math.min( cellSize[ Math.min( d, cellSize.length - 1 ) ], size[ d ] );
		}

		final PrimitiveBlocks< UnsignedByteType > blocks = PrimitiveBlocks.of( finer ).threadSafe();

		final CellLoader< UnsignedByteType > loader = c ->
		{
			final byte[] target = ( byte[] ) c.getStorageArray();
			final long[] min = new long[ n ];
			final int[] finerSize = new int[ n ];
			final int[] coarseSize = new int[ n ];

			for ( int d = 0; d < n; ++d )
			{
				coarseSize[ d ] = ( int ) c.dimension( d );
				min[ d ] = c.min( d ) * factors[ d ];
				finerSize[ d ] = ( int ) ( Math.min( ( c.max( d ) + 1 ) * factors[ d ], finer.dimension( d ) ) - min[ d ] );
			}

			final byte[] source = new byte[ BinaryMask.numElements( finerSize ) ];
			blocks.copy( min, source, finerSize );

			pool( source, finerSize, factors, coarseSize, target );
		};

		return Lazy.createImg( new FinalInterval( size ), cell, new UnsignedByteType(), AccessFlags.setOf(), loader );
	}

	/**
	 * AND over blocks of voxels.
	 *
	 * @param source - a block in flat order, 0 = invalid
	 * @param sourceSize - its size
	 * @param factors - the size of the blocks of voxels per dimension
	 * @param targetSize - the size of the result: {@code sourceSize / factors}, rounded up
	 * @param target - is filled with {@value BinaryMask#VALID} where all voxels of a block (that exist) are not 0,
	 * 		with 0 elsewhere
	 */
	static void pool( final byte[] source, final int[] sourceSize, final long[] factors, final int[] targetSize, final byte[] target )
	{
		final int n = sourceSize.length;
		final int total = BinaryMask.numElements( targetSize );

		Arrays.fill( target, 0, total, ( byte ) BinaryMask.VALID );

		final int[] targetStride = new int[ n ];
		int stride = 1;

		for ( int d = 0; d < n; ++d )
		{
			targetStride[ d ] = stride;
			stride *= targetSize[ d ];
		}

		// every invalid voxel of the source makes the voxel of the target that covers it invalid
		final int sourceTotal = BinaryMask.numElements( sourceSize );
		final int[] i = new int[ n ];

		for ( int index = 0; index < sourceTotal; ++index )
		{
			if ( source[ index ] == 0 )
			{
				int t = 0;

				for ( int d = 0; d < n; ++d )
					t += ( int ) ( i[ d ] / factors[ d ] ) * targetStride[ d ];

				target[ t ] = 0;
			}

			for ( int d = 0; d < n; ++d )
			{
				if ( ++i[ d ] < sourceSize[ d ] )
					break;

				i[ d ] = 0;
			}
		}
	}

	/**
	 * A stored mask, opened: its levels as images and as masks.
	 */
	public static final class Levels
	{
		private final StoredMask mask;
		private final long[][] factors;
		private final RandomAccessibleInterval< UnsignedByteType >[] images;
		private final ImageMask[] masks;

		/**
		 * @param mask - the name, the plane and the downsampling of the mask
		 * @param factors - per level its factors (x, y, z) relative to level 0; the first is (1, 1, 1)
		 * @param images - per level its image (the dimensions are the axes of the plane in ascending order)
		 */
		public Levels( final StoredMask mask, final long[][] factors, final List< RandomAccessibleInterval< UnsignedByteType > > images )
		{
			this.mask = mask;
			this.factors = new long[ factors.length ][];
			this.images = images.toArray( new RandomAccessibleInterval[ 0 ] );
			this.masks = new ImageMask[ factors.length ];

			for ( int l = 0; l < factors.length; ++l )
			{
				this.factors[ l ] = factors[ l ].clone();
				this.masks[ l ] = new ImageMask( this.images[ l ] );
			}
		}

		/**
		 * @param mask - the name, the plane and the downsampling of a mask
		 * @param level0 - the mask, held in memory (0 = invalid, anything else = valid)
		 * @return the mask with its level 0 only
		 */
		public static Levels inMemory( final StoredMask mask, final RandomAccessibleInterval< UnsignedByteType > level0 )
		{
			final List< RandomAccessibleInterval< UnsignedByteType > > images = new ArrayList<>();
			images.add( level0 );

			return new Levels( mask, new long[][] { { 1, 1, 1 } }, images );
		}

		/** @return the name, the plane and the downsampling of the mask */
		public StoredMask mask() { return mask; }

		/** @return the number of levels, at least 1 */
		public int numLevels() { return factors.length; }

		/** @return the factors (x, y, z) of a level relative to level 0 (1 for the axis a 2D mask is constant along) */
		public long[] factors( final int level ) { return factors[ level ].clone(); }

		/** @return the downsampling (x, y, z) of the stored image that a level is defined at: that of the mask times the factors of the level */
		public long[] absoluteFactors( final int level )
		{
			final long[] f = mask.downsampling();

			for ( int d = 0; d < 3; ++d )
				f[ d ] *= factors[ level ][ d ];

			return f;
		}

		/** @return the size (x, y, z) of a level in voxels (1 for the axis a 2D mask is constant along) */
		public long[] size( final int level )
		{
			return mask.plane().toXYZ( images[ level ].dimensionsAsLongArray(), 1 );
		}

		/** @return the image of a level: 0 = invalid, anything else = valid; its dimensions are the axes of the plane in ascending order */
		public RandomAccessibleInterval< UnsignedByteType > image( final int level ) { return images[ level ]; }

		/** @return a level as a mask on its own voxel grid (the dimensions of {@link #image(int)}), defined inside the image */
		public ImageMask level( final int level ) { return masks[ level ]; }

		/**
		 * The level to look a pyramid level of an image up in: the coarsest level of the mask whose voxels are made
		 * of whole pixels of the image level, i.e. whose downsampling divides the one of the image level on every
		 * axis of the mask. With it, the AND over the pixels of the stored image that an image pixel averages is the
		 * AND over the fewest voxels (one, if the mask has a level of the factors of the image level).
		 *
		 * @param imageFactors - the downsampling factors (x, y, z) of the pyramid level of the image
		 * @return the level; 0 if no level divides (the image level is finer than the mask or does not nest: level 0
		 * 		is then looked up, which is always exact)
		 */
		public int levelFor( final long[] imageFactors )
		{
			int best = 0;
			long bestVolume = 0;

			for ( int l = 0; l < factors.length; ++l )
			{
				final long[] f = absoluteFactors( l );

				boolean divides = true;

				for ( int d = 0; d < 3; ++d )
					divides &= mask.plane().dimensionOf( d ) < 0 || imageFactors[ d ] % f[ d ] == 0;

				if ( divides && volume( f ) > bestVolume )
				{
					best = l;
					bestVolume = volume( f );
				}
			}

			return best;
		}
	}

	/**
	 * Opens a mask of the container. Nothing is read but its metadata; the levels are cached images. A mask stays
	 * opened for the JVM (it never changes).
	 *
	 * @param mask - the mask as a definition refers to it
	 * @return the opened mask
	 * @throws IllegalStateException if the container has no such mask (its message names where the mask should be),
	 * 		if it has no marker (it was not written by MVR: import it), or if plane and downsampling are not those of
	 * 		the definition
	 */
	public Levels levels( final StoredMask mask )
	{
		final String name = mask.name();
		final long now = System.currentTimeMillis();

		// a mask that was opened may have been removed since: looked at again now and then
		final Long last = checked.get( name );

		if ( opened.containsKey( name ) && ( last == null || now - last >= existenceCheckMillis ) && !exists( name ) )
			opened.remove( name );

		checked.put( name, now );

		final Levels levels = opened.computeIfAbsent( name, this::open );

		if ( !levels.mask().equals( mask ) )
			throw new IllegalStateException( "The mask '" + mask.name() + "' in " + containerURI + " is a " + levels.mask() + ", but it is used as a " + mask + "." );

		return levels;
	}

	private Levels open( final String name )
	{
		if ( !exists( name ) )
			throw new IllegalStateException( "The data of the mask '" + name + "' does not exist: " + location( name ) );

		final N5Reader reader = URITools.instantiateN5Reader( StorageFormat.ZARR, containerURI );
		final Marker marker = reader.getAttribute( name, MARKER, Marker.class );

		if ( !isConforming( marker ) )
			throw new IllegalStateException( "'" + location( name ) + "' is not a mask written by MVR (it has no '" + MARKER + "' attribute of version " + VERSION + "). Import it." );

		final StoredMask mask = new StoredMask( name, Plane.valueOf( marker.plane ), marker.downsampling );
		final List< RandomAccessibleInterval< UnsignedByteType > > images = new ArrayList<>();

		for ( int l = 0; l < marker.levels.length; ++l )
		{
			final String dataset = name + "/" + l;
			final DatasetAttributes attributes = reader.datasetExists( dataset ) ? reader.getDatasetAttributes( dataset ) : null;

			if ( attributes == null )
				throw new IllegalStateException( "Level " + l + " of the mask '" + name + "' does not exist: " + location( dataset ) );

			if ( attributes.getDataType() != DataType.UINT8 || attributes.getNumDimensions() != mask.plane().numDimensions() )
				throw new IllegalStateException( "Level " + l + " of the mask '" + location( name ) + "' is not an 8-bit unsigned array of " + mask.plane().numDimensions() + " dimensions." );

			images.add( N5Utils.open( reader, dataset ) );
		}

		return new Levels( mask, marker.levels, images );
	}

	/**
	 * Copies a mask of another store into this one, under the same name: all levels and the metadata.
	 *
	 * @param source - the store that has the mask
	 * @param mask - the mask
	 * @throws IllegalStateException if this store has a group of that name
	 */
	public synchronized void copyFrom( final MaskStore source, final StoredMask mask )
	{
		copyFrom( source, mask, mask.name() );
	}

	/**
	 * Copies a mask of another store into this one: all levels and the metadata.
	 *
	 * @param source - the store that has the mask
	 * @param mask - the mask
	 * @param newName - the name of the copy
	 * @throws IllegalStateException if this store has a group of the new name
	 */
	public synchronized void copyFrom( final MaskStore source, final StoredMask mask, final String newName )
	{
		final Levels levels = source.levels( mask );
		final List< long[] > factors = new ArrayList<>();

		for ( int l = 1; l < levels.numLevels(); ++l )
			factors.add( levels.factors( l ) );

		write( new StoredMask( newName, mask.plane(), mask.downsampling() ), levels.image( 0 ), factors );
	}

	/**
	 * Whether a mask of this store looks like a mask of another store: the same plane, downsampling, levels and
	 * sizes. The data is not compared.
	 *
	 * @param source - another store
	 * @param mask - a mask of the other store
	 * @return whether this store has a conforming mask of that name with the same metadata
	 */
	public boolean hasSame( final MaskStore source, final StoredMask mask )
	{
		if ( !isConforming( mask.name() ) )
			return false;

		try
		{
			final Levels mine = levels( mask );
			final Levels other = source.levels( mask );

			if ( mine.numLevels() != other.numLevels() )
				return false;

			for ( int l = 0; l < mine.numLevels(); ++l )
				if ( !Arrays.equals( mine.factors( l ), other.factors( l ) ) || !Arrays.equals( mine.size( l ), other.size( l ) ) )
					return false;

			return true;
		}
		catch ( final IllegalStateException e )
		{
			return false;
		}
	}

	/**
	 * Deletes a mask of the container. MVR never does this by itself: the data of a mask that no view uses any more
	 * stays until it is removed explicitly.
	 *
	 * @param name - the name of the mask
	 * @return whether there was such a mask
	 */
	public synchronized boolean remove( final String name )
	{
		opened.remove( name );

		if ( !exists( name ) )
			return false;

		try ( final N5Writer writer = URITools.instantiateN5Writer( StorageFormat.ZARR, containerURI ) )
		{
			return writer.remove( name );
		}
	}

	/** @return the names of the conforming masks of the container, sorted */
	public List< String > list()
	{
		final List< String > names = new ArrayList<>();

		if ( !exists() )
			return names;

		try ( final N5Reader reader = URITools.instantiateN5Reader( StorageFormat.ZARR, containerURI ) )
		{
			for ( final String name : reader.list( "/" ) )
				if ( isConforming( reader.getAttribute( name, MARKER, Marker.class ) ) )
					names.add( name );
		}

		names.sort( null );

		return names;
	}

	// ------------------------------------------------------------------------------------------------
	// masks made elsewhere
	// ------------------------------------------------------------------------------------------------

	/**
	 * A mask made elsewhere, as it was found in a Zarr container.
	 */
	public static final class Source
	{
		/** the mask: its dimensions are the axes of the plane in ascending order (3D: x, y, z); any values, 0 = invalid */
		public final RandomAccessibleInterval< ? extends RealType< ? > > image;

		/** {@link Plane#XYZ} for a 3D mask; for a 2D mask the plane its axes name, null if they do not name one */
		public final Plane plane;

		/** where the mask was read from (container, array), for messages */
		public final String location;

		Source( final RandomAccessibleInterval< ? extends RealType< ? > > image, final Plane plane, final String location )
		{
			this.image = image;
			this.plane = plane;
			this.location = location;
		}
	}

	/**
	 * Whether a location is Zarr v3 or v2, from the files that are there.
	 *
	 * @param container - a Zarr container
	 * @param group - a group or an array in it, "" for the container itself
	 * @return {@link StorageFormat#ZARR} (v3: a {@code zarr.json}) or {@link StorageFormat#ZARR2} (v2: {@code .zgroup},
	 * 		{@code .zarray} or {@code .zattrs})
	 * @throws IllegalArgumentException if it is neither
	 */
	public static StorageFormat detectFormat( final URI container, final String group )
	{
		final KeyValueAccess kva = URITools.getKeyValueAccess( container );
		final boolean root = group == null || group.isEmpty() || group.equals( "/" );

		for ( final String file : new String[] { "zarr.json", ".zgroup", ".zarray", ".zattrs" } )
			if ( kva.exists( kva.compose( container, file ) ) || ( !root && kva.exists( kva.compose( container, group, file ) ) ) )
				return file.equals( "zarr.json" ) ? StorageFormat.ZARR : StorageFormat.ZARR2;

		throw new IllegalArgumentException( "'" + container + "' is not a Zarr container (it has neither a zarr.json nor a .zgroup, .zarray or .zattrs)." );
	}

	/**
	 * Cuts a path into the Zarr container and the group in it: the container ends with the first element of the
	 * path whose name ends with {@code .zarr}; without such an element the whole path is the container.
	 *
	 * @param path - a path or URI, e.g. {@code /data/masks.zarr/tissue} or {@code /data/tissue.ome.zarr}
	 * @return the container and the group in it ("" for the container itself; its elements are separated by "/")
	 */
	public static String[] splitPath( final String path )
	{
		final String p = path.trim();
		final String lower = p.toLowerCase();

		// the first ".zarr" that ends an element of the path (a file separator of either kind follows)
		int end = -1;

		for ( int i = lower.indexOf( ".zarr" ); i >= 0 && end < 0; i = lower.indexOf( ".zarr", i + 1 ) )
			if ( i + 5 < p.length() && ( p.charAt( i + 5 ) == '/' || p.charAt( i + 5 ) == '\\' ) )
				end = i;

		if ( end < 0 )
			return new String[] { p, "" };

		String group = p.substring( end + 6 ).replace( '\\', '/' );

		while ( group.endsWith( "/" ) )
			group = group.substring( 0, group.length() - 1 );

		while ( group.startsWith( "/" ) )
			group = group.substring( 1 );

		return new String[] { p.substring( 0, end + 5 ), group };
	}

	/**
	 * Reads a mask that was made elsewhere: an OME-Zarr image (Zarr v2 with OME-Zarr 0.4 metadata or Zarr v3 with
	 * 0.5), whose finest level is taken, or a plain Zarr array. The array may have 2 to 5 dimensions; axes that are
	 * not spatial (channel, time) must have the size 1 and are dropped, so that 2 or 3 dimensions remain. With
	 * OME-Zarr metadata the spatial axes are ordered by their names (x, y, z); without it the array is taken as
	 * z, y, x (the dimensions of the N5 API as x, y, z) and its further dimensions, of size 1, are dropped.
	 *
	 * @param container - the Zarr container
	 * @param group - the OME-Zarr image or the array in it, "" for the container itself
	 * @return the mask; nothing is read but the metadata
	 * @throws IllegalArgumentException if the location is no such mask
	 */
	public static Source readSource( final URI container, final String group )
	{
		final String path = group == null || group.equals( "/" ) ? "" : group;
		final String where = container + ( path.isEmpty() ? "" : " (" + path + ")" );

		final StorageFormat format = detectFormat( container, path );
		final N5Reader reader = URITools.instantiateN5Reader( format, container );

		OmeNgffMultiScaleMetadata[] multiscales = null;

		try
		{
			final String attributes = path.isEmpty() ? "/" : path;
			final OmeNgffMetadata ome = reader.getAttribute( attributes, "ome", OmeNgffMetadata.class );

			multiscales = ome != null ? ome.multiscales : reader.getAttribute( attributes, "multiscales", OmeNgffMultiScaleMetadata[].class );
		}
		catch ( final RuntimeException e )
		{
			// not an OME-Zarr image: a plain array is tried below
		}

		final String dataset;
		String[] names = null;

		if ( multiscales != null && multiscales.length > 0 && multiscales[ 0 ].datasets != null && multiscales[ 0 ].datasets.length > 0 )
		{
			final String level0 = multiscales[ 0 ].datasets[ 0 ].path;

			dataset = path.isEmpty() ? level0 : path + "/" + ( level0.startsWith( "/" ) ? level0.substring( 1 ) : level0 );

			final Axis[] axes = multiscales[ 0 ].axes;

			if ( axes != null )
			{
				// the dimensions of the N5 API are the axes in reverse order
				names = new String[ axes.length ];

				for ( int i = 0; i < axes.length; ++i )
					names[ axes.length - 1 - i ] = Axis.SPACE.equalsIgnoreCase( axes[ i ].getType() ) || isSpatial( axes[ i ].getName() ) ? axes[ i ].getName().toLowerCase() : "";
			}
		}
		else
		{
			dataset = path;
		}

		if ( !reader.datasetExists( dataset ) )
			throw new IllegalArgumentException( "'" + where + "' is neither an OME-Zarr image nor a Zarr array." );

		return source( open( reader, dataset ), names, where );
	}

	private static boolean isSpatial( final String name )
	{
		return name != null && ( name.equalsIgnoreCase( "x" ) || name.equalsIgnoreCase( "y" ) || name.equalsIgnoreCase( "z" ) );
	}

	@SuppressWarnings( { "unchecked", "rawtypes" } )
	private static RandomAccessibleInterval< ? extends RealType< ? > > open( final N5Reader reader, final String dataset )
	{
		final RandomAccessibleInterval< ? extends NativeType< ? > > img = ( RandomAccessibleInterval ) N5Utils.open( reader, dataset );

		if ( !( img.getType() instanceof RealType ) )
			throw new IllegalArgumentException( "The array '" + dataset + "' does not hold numbers." );

		return ( RandomAccessibleInterval ) img;
	}

	/**
	 * @param img - an array as the N5 API gives it
	 * @param names - per dimension "x", "y", "z" or "" for an axis that is not spatial; null if nothing is known
	 */
	private static Source source( RandomAccessibleInterval< ? extends RealType< ? > > img, final String[] names, final String where )
	{
		final List< String > axes = new ArrayList<>();
		final boolean hasNames = names != null && names.length == img.numDimensions();

		// from the last dimension to the first, so that dropping one does not move the others
		for ( int d = img.numDimensions() - 1; d >= 0; --d )
		{
			final String name = hasNames ? names[ d ] : ( d < 3 ? new String[] { "x", "y", "z" }[ d ] : "" );

			if ( !name.isEmpty() )
			{
				axes.add( 0, name );
				continue;
			}

			if ( img.dimension( d ) != 1 )
				throw new IllegalArgumentException( "The mask '" + where + "' has a channel or time axis of the size " + img.dimension( d ) + ". A mask has 2 or 3 spatial dimensions, further axes must have the size 1." );

			img = Views.hyperSlice( img, d, img.min( d ) );
		}

		final int n = img.numDimensions();

		if ( n != axes.size() || n < 2 || n > 3 )
			throw new IllegalArgumentException( "The mask '" + where + "' has " + n + " spatial dimension(s). A mask has 2 or 3." );

		// without names for all dimensions the dimensions are taken as they are (a 2D mask then has no plane)
		final boolean named = hasNames && axes.stream().distinct().count() == n && axes.stream().allMatch( MaskStore::isSpatial );

		if ( !named )
			return new Source( img, n == 3 ? Plane.XYZ : null, where );

		// order the dimensions x, y, z
		for ( int target = 0; target < n; ++target )
		{
			int smallest = target;

			for ( int d = target + 1; d < n; ++d )
				if ( axes.get( d ).compareTo( axes.get( smallest ) ) < 0 )
					smallest = d;

			if ( smallest != target )
			{
				img = Views.permute( img, target, smallest );

				final String name = axes.get( target );
				axes.set( target, axes.get( smallest ) );
				axes.set( smallest, name );
			}
		}

		final Plane plane = n == 3 ? Plane.XYZ : Plane.valueOf( ( axes.get( 0 ) + axes.get( 1 ) ).toUpperCase() );

		return new Source( img, plane, where );
	}

	/**
	 * @param uri - a location
	 * @return whether it is the container of this store
	 */
	public boolean isContainer( final URI uri )
	{
		return key( uri ).equals( key( containerURI ) );
	}

	@Override
	public String toString()
	{
		return containerURI.toString();
	}
}
