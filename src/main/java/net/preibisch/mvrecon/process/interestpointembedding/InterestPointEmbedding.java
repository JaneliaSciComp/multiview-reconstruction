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

import java.net.URI;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import com.google.gson.JsonObject;

import Jama.Matrix;
import Jama.SingularValueDecomposition;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.realtransform.AffineTransform3D;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointArrays;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointArrays.Attributes;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPointLists;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

/**
 * Computes the embeddings of the interest points of a view and stores them as the per-point array of the label (what
 * {@code pcmatch embed} does, now in Java): all points of the (base) label, sampled by a {@link PatchExtractor} and run
 * through an {@link EmbeddingModel} block by block, one row per point, stored under the base label with pcmatch's meta
 * ({@code model.fingerprint}, {@code model.config}, {@code model.file}, the writer and date). The array then satisfies
 * the matcher's rule of one row per point of the base label, for the filtered labels of the base as well. The rows of all
 * views of an array are one table in the store, written by the save of the dataset like the points
 * ({@link InterestPointArrays#commit}): the explorer keeps the rows in memory until then ({@link #stageArray},
 * {@link #stage}), a task of BigStitcher-Spark writes its view's rows as a staging file ({@link #prepareArray} on the
 * driver, {@link #write}) that the driver's save moves into the table. The GUI ("Compute Interest Point Embeddings") and BigStitcher-Spark ({@code embed-interestpoints}) share this code: the
 * GUI runs the blocks of several views on one pool ({@link #embedViews}), a Spark task embeds its one view ({@link #embedView}).
 *
 * <b>The registered frame</b> (2026-11-16, pcmatch's {@code --frame global}): on request the cubes of a view follow the
 * rotation part of its current registration ({@link #rotationPart}) instead of the image axes, so that the cubes of all
 * views share one orientation and a translation-invariant model matches views rotated against each other by a known
 * angle (the metadata rotation is accurate enough). Such rows sit on top of the registration: the rotation they followed
 * is stored with them ({@link InterestPointArrays#rotations}), and {@link #checkFrame} tells which views were turned
 * since. Nothing is refused or recomputed because of it, the user decides (Stephan, 2026-11-15); a translation leaves
 * the rows as good as they were.
 *
 * @author Stephan Preibisch
 */
public class InterestPointEmbedding
{
	/** points per inference call: the input of a block is {@code blockSize x channels x patch^3} floats (80 KB per point for 5 x 16^3), the layers of the network a few times that */
	public static int defaultBlockSize = 128;

	/**
	 * the angle (degrees) between the rotation a view's rows were sampled along and the rotation part of its registration
	 * now above which {@link #checkFrame} reports the view; pcmatch measured 2 / 6 / 21 / 60 % fewer correspondences for a
	 * frame that is 2 / 4 / 8 / 15 degrees off, at unchanged precision (2026-11-16)
	 */
	public static double frameToleranceDegrees = 1.0;

	/**
	 * The rows of one view: the ids of the embedded points (ascending) and their vectors, {@code columns} per point; {@code seconds}
	 * from the start of the sampling (on a pool: from the view's admission) to its last block; {@code rotation} = the rotation part
	 * of the view's registration the cubes followed (3x3 row-major), null if they were sampled along the image axes.
	 */
	public record Result( ViewId view, String baseLabel, int[] ids, float[] values, int columns, double seconds, double[] rotation )
	{
		public int size() { return ids.length; }
	}

	/** A view ready for the model: the points of its base label (ascending ids) and the sampler of their cubes. */
	public record Prepared( ViewId view, String baseLabel, List< InterestPoint > points, PatchExtractor extractor )
	{
		public int[] ids()
		{
			final int[] ids = new int[ points.size() ];
			for ( int i = 0; i < ids.length; ++i )
				ids[ i ] = points.get( i ).getId();
			return ids;
		}
	}

	/**
	 * Embeds the points of one view's label with a model.
	 *
	 * @param data the dataset
	 * @param view the view
	 * @param label the label (a filtered label is embedded through its base: all points of the base, under the base)
	 * @param model the model
	 * @param registeredFrame whether the cubes follow the rotation of the view's current registration instead of the image axes
	 * @param blockSize points per inference call
	 * @param service threads for the blocks, null = the calling thread
	 * @return the rows, by id
	 * @throws IllegalArgumentException if the label has no detection scale, the view no voxel size, or the view's images cannot be sampled
	 */
	public static Result embedView( final SpimData2 data, final ViewId view, final String label, final EmbeddingModel model, final boolean registeredFrame, final int blockSize, final ExecutorService service )
	{
		final Prepared prepared = prepare( data, view, label, model, registeredFrame );
		final long t = System.currentTimeMillis();
		final float[] values = embed( prepared.points(), prepared.extractor(), model, blockSize, service );
		return result( prepared, values, model.contract().outputs(), t );
	}

	/**
	 * Loads the points of a view's (base) label and sets up the sampler of their cubes.
	 *
	 * @param data the dataset
	 * @param view the view
	 * @param label the label (a filtered label is embedded through its base: all points of the base, under the base)
	 * @param model the model (its contract sets the extents and the patch)
	 * @param registeredFrame whether the cubes follow the rotation of the view's current registration ({@link #rotationPart})
	 *        instead of the image axes
	 * @return the view, ready for {@link #embed}
	 * @throws IllegalArgumentException if the label has no detection scale, the view no voxel size, or the view's images cannot be sampled
	 */
	public static Prepared prepare( final SpimData2 data, final ViewId view, final String label, final EmbeddingModel model, final boolean registeredFrame )
	{
		final ViewInterestPointLists lists = data.getViewInterestPoints().getViewInterestPointLists( view );
		if ( lists == null || !lists.contains( label ) )
			throw new IllegalArgumentException( Group.pvid( view ) + " has no interest points '" + label + "'." );

		final String base = InterestPointArrays.baseLabel( lists, label );
		final InterestPoints list = lists.getInterestPointList( base );

		final ViewDescription vd = data.getSequenceDescription().getViewDescription( view );
		final VoxelDimensions voxelDimensions = vd.getViewSetup().getVoxelSize();
		if ( voxelDimensions == null )
			throw new IllegalArgumentException( Group.pvid( view ) + " has no voxel size in the XML; the cubes are isotropic in physical units and need the ratios." );
		final double[] voxelSize = new double[] { voxelDimensions.dimension( 0 ), voxelDimensions.dimension( 1 ), voxelDimensions.dimension( 2 ) };

		final DetectionScale detection = DetectionScale.of( base, list.getParameters(), voxelDimensions );

		final List< InterestPoint > points = new ArrayList<>( list.getInterestPointsCopy().values() );
		points.sort( ( a, b ) -> Integer.compare( a.getId(), b.getId() ) );

		final double[] rotation = registeredFrame ? rotationPart( data, view ) : null;

		final PatchExtractor.Pyramid pyramid = PatchExtractor.Pyramid.of( data.getSequenceDescription().getImgLoader(), view );
		final PatchExtractor extractor = new PatchExtractor( pyramid, voxelSize, detection, model.contract(), hasSigma( points ), rotation );

		IOFunctions.println( "(" + new java.util.Date( System.currentTimeMillis() ) + "): Embedding " + points.size() + " points of " + Group.pvid( view ) + ", label '" + base + "'" + ( base.equals( label ) ? "" : " (base of '" + label + "')" )
				+ ": " + detection + ", " + ( extractor.usesPointSigma() ? "per-point sigma" : "the label's sigma" ) + ", pyramid of " + pyramid.numLevels() + " level(s), read floor level " + extractor.getFloorLevel()
				+ ", voxel size " + voxelSize[ 0 ] + " x " + voxelSize[ 1 ] + " x " + voxelSize[ 2 ]
				+ ", cubes " + ( rotation == null ? "along the image axes" : "in the registered frame (the view is rotated by " + String.format( "%.1f", angle( rotation ) ) + " deg)" ) );

		return new Prepared( new ViewId( view.getTimePointId(), view.getViewSetupId() ), base, points, extractor );
	}

	/** logs the line of a finished view and builds its rows */
	private static Result result( final Prepared prepared, final float[] values, final int columns, final long start )
	{
		final double seconds = ( System.currentTimeMillis() - start ) / 1000.0;
		IOFunctions.println( "(" + new java.util.Date( System.currentTimeMillis() ) + "): " + Group.pvid( prepared.view() ) + ": " + prepared.points().size() + " points -> " + columns + "-D in " + String.format( "%.1f", seconds ) + " s" );
		return new Result( prepared.view(), prepared.baseLabel(), prepared.ids(), values, columns, seconds, prepared.extractor().getRotation() );
	}

	/**
	 * The rotation of a registration: the orthogonal factor of the polar decomposition of the model's 3x3 part, by SVD
	 * ({@code U V^T}). Exact for rotation x calibration (the diagonal voxel scaling drops out); the small shear of an
	 * affine refinement moves it by well under a degree. A mirrored model gives the proper rotation of the un-mirrored
	 * frame (the last column of {@code U} flips). Exactly pcmatch's {@code bigstitcher.rotation_part} (2026-11-16), so that
	 * both sample the same cubes.
	 *
	 * @param model a view's model, local to global
	 * @return the rotation, 3x3 row-major
	 * @throws IllegalArgumentException if the 3x3 part has no rotation part (it is not finite; a singular one is no {@code AffineTransform3D})
	 */
	public static double[] rotationPart( final AffineTransform3D model )
	{
		final Matrix m = new Matrix( 3, 3 );
		for ( int r = 0; r < 3; ++r )
			for ( int c = 0; c < 3; ++c )
				m.set( r, c, model.get( r, c ) );

		final SingularValueDecomposition svd = m.svd();

		if ( !( svd.getSingularValues()[ 2 ] > 0 ) )
			throw new IllegalArgumentException( "The model " + model + " has no rotation part (singular or not finite)." );

		final Matrix u = svd.getU(), vt = svd.getV().transpose();
		Matrix rotation = u.times( vt );

		if ( rotation.det() < 0 )
		{
			for ( int r = 0; r < 3; ++r )
				u.set( r, 2, -u.get( r, 2 ) );
			rotation = u.times( vt );
		}

		final double[] R = new double[ 9 ];
		for ( int r = 0; r < 3; ++r )
			for ( int c = 0; c < 3; ++c )
				R[ 3 * r + c ] = rotation.get( r, c );

		return R;
	}

	/** @return the {@link #rotationPart(AffineTransform3D)} of a view's current registration (all its transformations) */
	public static double[] rotationPart( final SpimData2 data, final ViewId view )
	{
		final ViewRegistration registration = data.getViewRegistrations().getViewRegistration( view );
		if ( registration == null )
			throw new IllegalArgumentException( Group.pvid( view ) + " has no registration." );

		registration.updateModel();

		try
		{
			return rotationPart( registration.getModel() );
		}
		catch ( final IllegalArgumentException e )
		{
			throw new IllegalArgumentException( Group.pvid( view ) + ": " + e.getMessage(), e );
		}
	}

	/** @return the angle of a rotation (3x3 row-major) in degrees, 0..180 */
	public static double angle( final double[] rotation )
	{
		return Math.toDegrees( Math.acos( Math.max( -1, Math.min( 1, ( rotation[ 0 ] + rotation[ 4 ] + rotation[ 8 ] - 1 ) / 2 ) ) ) );
	}

	/** @return the angle in degrees (0..180) by which the rotation {@code b} is turned against {@code a}: the angle of {@code b a^T} */
	public static double angle( final double[] a, final double[] b )
	{
		double trace = 0;
		for ( int i = 0; i < 9; ++i )
			trace += a[ i ] * b[ i ];

		return Math.toDegrees( Math.acos( Math.max( -1, Math.min( 1, ( trace - 1 ) / 2 ) ) ) );
	}

	/**
	 * @return what to tell the user before the cubes of a model are sampled in the registered frame, null = nothing: a
	 *         rotation-invariant model is trained on cubes along the image axes and loses its correspondences under the
	 *         resampling (pcmatch, ds2 nuclei, 2026-11-16: 76 true correspondences instead of 340)
	 */
	public static String registeredFrameNote( final EmbeddingModel.Contract contract )
	{
		return contract.rotationInvariant()
				? "WARNING: the model '" + contract.file() + "' is rotation invariant (its sidecar says so): it expects cubes along the image axes, sampling them in the registered frame costs it most of its correspondences. The registered frame is for translation-invariant models."
				: null;
	}

	/**
	 * What the rotations stored with the rows of an array say about views, see {@link #checkFrame}.
	 *
	 * @param views the views with rows in the array
	 * @param registered how many of them were sampled in the registered frame (their rows carry a rotation)
	 * @param turned the views sampled in the registered frame whose registration was turned since by more than
	 *        {@link #frameToleranceDegrees}, with the angle in degrees
	 * @param imageAxes if some views were sampled in the registered frame: the others (sampled along the image axes) whose
	 *        registration is rotated by more than the tolerance, with the angle; their cubes do not share the orientation of the rest
	 */
	public record FrameCheck( int views, int registered, SortedMap< ViewId, Double > turned, SortedMap< ViewId, Double > imageAxes )
	{
		/** @return whether the cubes of all views still share the orientation they were sampled for (always true if none was sampled in the registered frame) */
		public boolean upToDate() { return turned.isEmpty() && imageAxes.isEmpty(); }

		/** @return the lines to tell the user, empty if {@link #upToDate()}; the embeddings are used either way */
		public List< String > notes( final String arrayName )
		{
			final ArrayList< String > notes = new ArrayList<>();

			if ( !turned.isEmpty() )
				notes.add( "WARNING: the embeddings '" + arrayName + "' of " + turned.size() + " of " + views + " view(s) were sampled in the registered frame, and these views were turned since by " + range( turned )
						+ ". They are used as they are (pcmatch measured about 2 / 6 / 21 / 60 % fewer correspondences for 2 / 4 / 8 / 15 degrees, at unchanged precision); compute the embeddings again to follow the registration." );

			if ( !imageAxes.isEmpty() )
				notes.add( "WARNING: the embeddings '" + arrayName + "' of " + imageAxes.size() + " of " + views + " view(s) were sampled along the image axes while " + registered + " follow the registration; these views are rotated by " + range( imageAxes )
						+ ". They are used as they are; compute their embeddings in the registered frame as well." );

			return notes;
		}

		private static String range( final SortedMap< ViewId, Double > angles )
		{
			ViewId most = angles.firstKey();
			double min = Double.POSITIVE_INFINITY;
			for ( final Map.Entry< ViewId, Double > e : angles.entrySet() )
			{
				min = Math.min( min, e.getValue() );
				if ( e.getValue() > angles.get( most ) )
					most = e.getKey();
			}

			final String max = String.format( "%.1f", angles.get( most ) );
			return ( angles.size() == 1 || String.format( "%.1f", min ).equals( max ) ? max : String.format( "%.1f", min ) + " to " + max ) + " degrees" + ( angles.size() == 1 ? " (" : " (most: " ) + Group.pvid( most ) + ")";
		}
	}

	/**
	 * Compares the rotations stored with the rows of an array ({@link InterestPointArrays#rotations}: the rows were
	 * sampled in the registered frame) with the registrations the views have now. Rows sampled along the image axes do
	 * not depend on the registration; they are only looked at when other views of the selection follow it. A translation
	 * changes nothing. The GUI and BigStitcher-Spark print {@link FrameCheck#notes} before they match on the array.
	 *
	 * @param data the dataset (its registrations as they are now)
	 * @param labelMap the views with the labels that are matched (a filtered label reads its base's array)
	 * @param arrayName the array
	 * @return what the stored rotations say about the views that have rows in the array
	 */
	public static FrameCheck checkFrame( final SpimData2 data, final Map< ViewId, ? extends Map< String, ? > > labelMap, final String arrayName )
	{
		final ViewInterestPoints vip = data.getViewInterestPoints();

		// per (base path, base label, timepoint): the rows of the array and the rotations stored with them, by setup
		final HashMap< String, SortedMap< Integer, Long > > rowsOf = new HashMap<>();
		final HashMap< String, SortedMap< Integer, double[] > > rotationsOf = new HashMap<>();

		// the views with rows, and the rotation of their rows (null = sampled along the image axes)
		final ArrayList< ViewId > views = new ArrayList<>();
		final ArrayList< double[] > stored = new ArrayList<>();
		int registered = 0;

		for ( final Map.Entry< ViewId, ? extends Map< String, ? > > e : labelMap.entrySet() )
		{
			final ViewId view = e.getKey();
			final ViewInterestPointLists lists = vip.getViewInterestPointLists( view );

			if ( lists == null || e.getValue() == null )
				continue;

			final HashSet< String > bases = new HashSet<>();

			for ( final String label : e.getValue().keySet() )
			{
				if ( !lists.contains( label ) )
					continue;

				final String base = InterestPointArrays.baseLabel( lists, label );
				if ( !bases.add( base ) )
					continue;

				final URI baseDir = lists.getInterestPointList( base ).getBasePath();
				final int timepoint = view.getTimePointId();
				final String group = baseDir + "|" + base + "|" + timepoint;

				if ( !rowsOf.containsKey( group ) )
				{
					final Attributes array = InterestPointArrays.attributes( baseDir, base, timepoint, arrayName );
					rowsOf.put( group, array == null ? new TreeMap<>() : InterestPointArrays.rows( baseDir, array ) );
					rotationsOf.put( group, array == null ? new TreeMap<>() : InterestPointArrays.rotations( baseDir, array ) );
				}

				if ( !rowsOf.get( group ).containsKey( view.getViewSetupId() ) )
					continue; // no rows: nothing was sampled for this view

				final double[] rotation = rotationsOf.get( group ).get( view.getViewSetupId() );
				views.add( new ViewId( view.getTimePointId(), view.getViewSetupId() ) );
				stored.add( rotation );
				if ( rotation != null )
					++registered;
			}
		}

		final TreeMap< ViewId, Double > turned = new TreeMap<>(), imageAxes = new TreeMap<>();

		if ( registered > 0 )
			for ( int i = 0; i < views.size(); ++i )
			{
				final double[] now = rotationPart( data, views.get( i ) ), then = stored.get( i );
				final double angle = then == null ? angle( now ) : angle( then, now );

				if ( angle > frameToleranceDegrees )
					( then == null ? imageAxes : turned ).merge( views.get( i ), angle, Math::max );
			}

		return new FrameCheck( views.size(), registered, turned, imageAxes );
	}

	/** @return whether every point carries a positive, finite sigma (then the extents are per point, as pcmatch's {@code has("sigma")}) */
	public static boolean hasSigma( final List< ? extends InterestPoint > points )
	{
		if ( points.isEmpty() )
			return false;
		for ( final InterestPoint p : points )
			if ( !( Float.isFinite( p.getSigma() ) && p.getSigma() > 0 ) )
				return false;
		return true;
	}

	/**
	 * Samples and embeds points in blocks.
	 *
	 * @param points the points
	 * @param extractor the sampler of the view
	 * @param model the model
	 * @param blockSize points per inference call
	 * @param service threads for the blocks, null = the calling thread
	 * @return {@code points.size() x outputs} floats, the vector of point i at {@code i * outputs}
	 */
	public static float[] embed( final List< ? extends InterestPoint > points, final PatchExtractor extractor, final EmbeddingModel model, final int blockSize, final ExecutorService service )
	{
		final float[] values = new float[ points.size() * model.contract().outputs() ];
		if ( points.isEmpty() )
			return values;

		final List< Callable< Void > > tasks = blocks( points, extractor, model, blockSize, values );

		try
		{
			if ( service == null )
				for ( final Callable< Void > task : tasks )
					task.call();
			else
				for ( final Future< Void > f : service.invokeAll( tasks ) )
					f.get();
		}
		catch ( final InterruptedException e )
		{
			Thread.currentThread().interrupt();
			throw new RuntimeException( "interrupted while embedding", e );
		}
		catch ( final ExecutionException e )
		{
			throw e.getCause() instanceof RuntimeException ? (RuntimeException) e.getCause() : new RuntimeException( e.getCause() );
		}
		catch ( final Exception e )
		{
			throw e instanceof RuntimeException ? (RuntimeException) e : new RuntimeException( e );
		}

		return values;
	}

	/**
	 * @param points the points
	 * @param extractor the sampler of the view
	 * @param model the model
	 * @param blockSize points per inference call
	 * @param values {@code points.size() x outputs} floats the vectors are stored in, the vector of point i at {@code i * outputs}
	 * @return one task per block of {@code blockSize} points: it samples the block's cubes with a {@link PatchExtractor.Sampler} of its own, runs the model and stores the vectors
	 */
	public static List< Callable< Void > > blocks( final List< ? extends InterestPoint > points, final PatchExtractor extractor, final EmbeddingModel model, final int blockSize, final float[] values )
	{
		final int n = points.size(), outputs = model.contract().outputs(), patchSize = model.contract().patchSize();
		if ( blockSize < 1 )
			throw new IllegalArgumentException( "the block size must be positive, got " + blockSize );
		if ( values.length != n * outputs )
			throw new IllegalArgumentException( n + " points x " + outputs + " outputs need " + ( n * outputs ) + " floats, got " + values.length );

		final List< Callable< Void > > tasks = new ArrayList<>();
		for ( int start = 0; start < n; start += blockSize )
		{
			final int from = start, to = Math.min( n, start + blockSize );
			tasks.add( () ->
			{
				final PatchExtractor.Sampler sampler = extractor.sampler();
				final float[] patches = new float[ ( to - from ) * patchSize ];
				for ( int i = from; i < to; ++i )
					sampler.extract( points.get( i ), patches, ( i - from ) * patchSize );
				final float[] vectors = model.embed( patches, to - from );
				System.arraycopy( vectors, 0, values, from * outputs, ( to - from ) * outputs );
				return null;
			} );
		}

		return tasks;
	}

	/**
	 * Embeds several views on one pool: the blocks of up to {@code viewsInFlight} views are in the pool at a time, so that no thread
	 * idles at the end of a view (a view of a few hundred points is a single block, and a dataset has many of them); the rows of a
	 * view are handed to {@code consumer} on the calling thread as soon as its last block is done, and the next view is admitted.
	 * {@code viewsInFlight} bounds the memory: the points and the opened pyramid levels of that many views are alive at once (a lazily
	 * loaded image costs its touched cells, a loader that reads whole stacks a stack per view), while the number of threads keeps them
	 * all busy with single-block views. The first view that fails fails the call, after the blocks not yet started are cancelled; the
	 * views already handed to the consumer stay as they are.
	 *
	 * @param data the dataset
	 * @param views the views, each with the label
	 * @param label the label (a filtered label is embedded through its base)
	 * @param model the model
	 * @param registeredFrame whether the cubes follow the rotation of each view's current registration instead of the image axes
	 * @param blockSize points per inference call
	 * @param service the pool; null = one view after the other on the calling thread
	 * @param viewsInFlight how many views have blocks in the pool at a time (at least 1)
	 * @param consumer receives the rows of every view, on the calling thread, in the order the views finish
	 * @return the number of points embedded
	 */
	public static long embedViews( final SpimData2 data, final List< ? extends ViewId > views, final String label, final EmbeddingModel model, final boolean registeredFrame, final int blockSize, final ExecutorService service, final int viewsInFlight, final Consumer< Result > consumer )
	{
		if ( viewsInFlight < 1 )
			throw new IllegalArgumentException( "at least one view in flight, got " + viewsInFlight );

		long total = 0;

		if ( service == null )
		{
			for ( final ViewId view : views )
			{
				final Result result = embedView( data, view, label, model, registeredFrame, blockSize, null );
				consumer.accept( result );
				total += result.size();
			}
			return total;
		}

		final int outputs = model.contract().outputs();
		final ExecutorCompletionService< InFlight > completion = new ExecutorCompletionService<>( service );
		final List< InFlight > inFlight = new ArrayList<>(); // the views with blocks in the pool
		boolean done = false;
		try
		{
			for ( final ViewId view : views )
			{
				while ( inFlight.size() >= viewsInFlight )
					total += finishOne( completion, inFlight, consumer );

				final Prepared prepared = prepare( data, view, label, model, registeredFrame );
				final InFlight f = new InFlight( prepared, new float[ prepared.points().size() * outputs ], outputs );
				for ( final Callable< Void > block : blocks( prepared.points(), prepared.extractor(), model, blockSize, f.values ) )
					f.futures.add( completion.submit( () -> { block.call(); return f; } ) );
				f.remaining = f.futures.size();

				if ( f.remaining == 0 ) // no points, nothing to wait for
					consumer.accept( f.result() );
				else
					inFlight.add( f );
			}

			while ( !inFlight.isEmpty() )
				total += finishOne( completion, inFlight, consumer );

			done = true;
		}
		finally
		{
			if ( !done )
				for ( final InFlight f : inFlight )
					for ( final Future< InFlight > future : f.futures )
						future.cancel( false );
		}

		return total;
	}

	/** waits for the next block of any view in flight; if it was the view's last, hands the rows to the consumer and returns their count, else 0 */
	private static long finishOne( final ExecutorCompletionService< InFlight > completion, final List< InFlight > inFlight, final Consumer< Result > consumer )
	{
		final InFlight f;
		try
		{
			f = completion.take().get();
		}
		catch ( final InterruptedException e )
		{
			Thread.currentThread().interrupt();
			throw new RuntimeException( "interrupted while embedding", e );
		}
		catch ( final ExecutionException e )
		{
			throw e.getCause() instanceof RuntimeException ? (RuntimeException) e.getCause() : new RuntimeException( e.getCause() );
		}

		if ( --f.remaining > 0 )
			return 0;

		inFlight.remove( f );
		final Result result = f.result();
		consumer.accept( result );
		return result.size();
	}

	/** A view whose blocks are in the pool: the rows they fill and how many blocks are still to come (touched by the admitting thread only). */
	private static final class InFlight
	{
		final Prepared prepared;
		final float[] values;
		final int columns;
		final long start = System.currentTimeMillis();
		final List< Future< InFlight > > futures = new ArrayList<>();
		int remaining;

		InFlight( final Prepared prepared, final float[] values, final int columns )
		{
			this.prepared = prepared;
			this.values = values;
			this.columns = columns;
		}

		Result result() { return InterestPointEmbedding.result( prepared, values, columns, start ); }
	}

	/**
	 * @param contract the model
	 * @param writer who writes the rows (e.g. "BigStitcher embed", "BigStitcher-Spark embed-interestpoints")
	 * @return the meta of the array, as pcmatch writes it: {@code model {config, file, fingerprint, onnx}, writer, date, point_sigma}
	 */
	public static JsonObject meta( final EmbeddingModel.Contract contract, final String writer )
	{
		final JsonObject meta = new JsonObject();
		meta.add( "model", contract.metaModel() );
		meta.addProperty( "writer", writer );
		meta.addProperty( "date", LocalDateTime.now().format( DateTimeFormatter.ofPattern( "yyyy-MM-dd'T'HH:mm:ss" ) ) );
		meta.addProperty( "point_sigma", true );
		return meta;
	}

	/**
	 * Prepares the array of a (base label, timepoint) for the rows of a model: creates it with its attributes, keeps it if it
	 * exists for the same model and width, and replaces it (all its setups) if another model or width wrote it, since the
	 * matcher refuses to compare rows of two models and a half-replaced array would fail every pair across the boundary.
	 * On BigStitcher-Spark the driver calls this once before the tasks write their setups.
	 *
	 * @param baseDir the dataset directory
	 * @param baseLabel the label the rows are stored under
	 * @param timepoint the timepoint
	 * @param name the array
	 * @param contract the model
	 * @param writer who writes
	 * @return the meta written or kept
	 */
	public static JsonObject prepareArray( final URI baseDir, final String baseLabel, final int timepoint, final String name, final EmbeddingModel.Contract contract, final String writer )
	{
		final InterestPointArrays.Attributes existing = InterestPointArrays.attributes( baseDir, baseLabel, timepoint, name );
		final JsonObject meta = meta( contract, writer );

		if ( existing != null )
		{
			if ( existing.columns() == contract.outputs() && contract.fingerprint().equals( existing.fingerprint() ) )
			{
				IOFunctions.println( "The array '" + name + "' of label '" + baseLabel + "', tpId=" + timepoint + " exists for this model (fingerprint " + contract.fingerprint() + "); its setups are replaced one by one." );
				return existing.meta();
			}

			IOFunctions.println( "The array '" + name + "' of label '" + baseLabel + "', tpId=" + timepoint + " was written by another model (fingerprint " + existing.fingerprint() + ", " + existing.columns() + " columns) and is replaced as a whole: rows of two models cannot be matched against each other." );
			InterestPointArrays.remove( baseDir, baseLabel, timepoint, name );
		}

		InterestPointArrays.createArray( baseDir, baseLabel, timepoint, name, contract.outputs(), meta );
		return meta;
	}

	/**
	 * Writes the rows of a view for the (prepared) array of its base label, replacing the setup's rows: as a staging file
	 * of the store, readable at once, which the next save of the dataset moves into the array's table
	 * ({@link InterestPointArrays#writeSetup}, {@link InterestPointArrays#commit}). For a writer that does not save the
	 * dataset itself, one task of BigStitcher-Spark per view.
	 *
	 * @param baseDir the dataset directory
	 * @param name the array
	 * @param result the rows
	 */
	public static void write( final URI baseDir, final String name, final Result result )
	{
		InterestPointArrays.writeSetup( baseDir, result.baseLabel(), result.view().getTimePointId(), name, result.view().getViewSetupId(), result.ids(), result.values(), result.columns(), result.rotation() );
	}

	/**
	 * {@link #prepareArray} in memory, for a dataset that is saved by this JVM (the explorer, the plugin): the array is
	 * defined for all readers of this JVM and written when the dataset is saved ({@link InterestPointArrays#stageArray}),
	 * as its rows are ({@link #stage}); the store need not exist. An array of the same model and width is kept, one of
	 * another model or width is replaced as a whole (with the save).
	 *
	 * @return whether nothing was held in memory for the array before (see {@link InterestPointArrays#stageArray})
	 */
	public static boolean stageArray( final URI baseDir, final String baseLabel, final int timepoint, final String name, final EmbeddingModel.Contract contract, final String writer )
	{
		final InterestPointArrays.Attributes existing = InterestPointArrays.attributes( baseDir, baseLabel, timepoint, name );
		final boolean replace = existing != null && !( existing.columns() == contract.outputs() && contract.fingerprint().equals( existing.fingerprint() ) );

		if ( replace )
			IOFunctions.println( "The array '" + name + "' of label '" + baseLabel + "', tpId=" + timepoint + " holds the rows of another model (fingerprint " + existing.fingerprint() + ", " + existing.columns() + " columns) and is replaced as a whole: rows of two models cannot be matched against each other." );
		else if ( existing != null )
			IOFunctions.println( "The array '" + name + "' of label '" + baseLabel + "', tpId=" + timepoint + " exists for this model (fingerprint " + contract.fingerprint() + "); the rows of the embedded views are replaced." );

		return InterestPointArrays.stageArray( baseDir, baseLabel, timepoint, name, contract.outputs(), meta( contract, writer ), replace );
	}

	/**
	 * Keeps the rows of a view in memory, in the array of its base label ({@link #stageArray}), replacing the rows of the
	 * view; they are written when the dataset is saved.
	 *
	 * @param baseDir the dataset directory
	 * @param name the array
	 * @param result the rows
	 */
	public static void stage( final URI baseDir, final String name, final Result result )
	{
		InterestPointArrays.stageSetup( baseDir, result.baseLabel(), result.view().getTimePointId(), name, result.view().getViewSetupId(), result.ids(), result.values(), result.columns(), result.rotation() );
	}
}
