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
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.base.Entity;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransform;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.FinalDimensions;
import net.imglib2.realtransform.AffineGet;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.util.Pair;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.CorrespondingInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPointLists;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunction;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.shear.ViewCalibration;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.PairwiseStitchingResult;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

/**
 * What the resave ({@link Resave_N5Api}) does for sheared (stage-scanned) stacks, without any dialog. The resave is the
 * only way to make a view sheared: it is given the nominal shear of view setups
 * ({@link ParametersResaveN5Api#shear}), writes their raw stacks as they are, and returns a dataset in which
 * <ul>
 * <li>the sheared view setups carry the shear and their raw size ({@link Shear}), their size is the canvas of level 0
 * and, if a plane spacing is given ({@link ParametersResaveN5Api#planeSpacing}), their z voxel size is that plane
 * spacing,</li>
 * <li>the image loader is a {@link ShearViewerImgLoader} around the loader of the new container,</li>
 * <li>the calibration of every view of a sheared view setup is rebuilt with the leftover shear
 * ({@link ViewCalibration}); the rest of its transform list is kept,</li>
 * <li>what refers to the pixel grid of those views is not carried over: their interest points (with correspondences
 * and embeddings), point spread functions, the bounding boxes of the dataset and the pairwise stitching results they
 * are part of ({@link #existingContent}). Intensity coefficients, display settings and the action history are
 * kept.</li>
 * </ul>
 * The dataset that is resaved is not changed: view setups, registrations and lists that change are new objects.
 *
 * <p>
 * Definition and sign of the shear: raw pixel (x, y, z) belongs at (x + sx * z, y + sy * z), with (sx, sy) in raw
 * pixels per plane. For a stage scan with the step {@code d} between planes and the angle {@code theta} between the
 * scan direction and the optical axis: shear = {@code d * sin( theta ) / pixel size}
 * ({@link #shear(double, double, double)}), plane spacing along the optical axis = {@code d * cos( theta )}
 * ({@link #planeSpacing(double, double)}).
 * </p>
 */
public class ShearResave
{
	/**
	 * The shear of a stage scan.
	 *
	 * @param stageStep - the distance the stage moves between two planes, in the unit of the pixel size; a negative
	 * 		step gives the opposite sign of the shear (the stack was scanned, or is stored, in the opposite direction)
	 * @param angle - the angle between the scan direction and the optical axis, in degrees
	 * @param pixelSize - the size of a pixel along the sheared axis (x or y), in the unit of the stage step
	 * @return the shear along that axis in raw pixels per plane, {@code stageStep * sin( angle ) / pixelSize}
	 */
	public static double shear( final double stageStep, final double angle, final double pixelSize )
	{
		return stageStep * Math.sin( Math.toRadians( angle ) ) / pixelSize;
	}

	/**
	 * The plane spacing of a stage scan, which is the z voxel size of a sheared view.
	 *
	 * @param stageStep - the distance the stage moves between two planes
	 * @param angle - the angle between the scan direction and the optical axis, in degrees
	 * @return the distance of two planes along the optical axis, {@code |stageStep * cos( angle )|}, in the unit of the
	 * 		stage step
	 */
	public static double planeSpacing( final double stageStep, final double angle )
	{
		return Math.abs( stageStep * Math.cos( Math.toRadians( angle ) ) );
	}

	/**
	 * Enters a shear that is given in pixels per plane for a group of view setups (all views of a resave, or those of
	 * one angle) into the parameters of the resave.
	 *
	 * @param shear - view setup id to the nominal shear (sx, sy), is added to
	 * @param planeSpacing - view setup id to the new z voxel size, is added to
	 * @param setups - the view setups of the group
	 * @param shearX - the shear along x in raw pixels per plane
	 * @param shearY - the shear along y in raw pixels per plane; both 0 = the group is not sheared, nothing is added
	 * @param spacing - the plane spacing along the optical axis, which becomes the z voxel size (in the unit of the voxel
	 * 		size); 0, negative or NaN = the z voxel size is kept
	 */
	public static void putShear(
			final Map< Integer, double[] > shear,
			final Map< Integer, Double > planeSpacing,
			final Collection< ? extends BasicViewSetup > setups,
			final double shearX,
			final double shearY,
			final double spacing )
	{
		if ( shearX == 0 && shearY == 0 )
			return;

		for ( final BasicViewSetup setup : setups )
		{
			shear.put( setup.getId(), new double[] { shearX, shearY } );

			if ( spacing > 0 )
				planeSpacing.put( setup.getId(), spacing );
		}
	}

	/**
	 * Enters the shear of a stage scan for a group of view setups (all views of a resave, or those of one angle) into
	 * the parameters of the resave: for every view setup the shear follows from its own pixel size
	 * ({@link #shear(double, double, double)}), the plane spacing is the same for all
	 * ({@link #planeSpacing(double, double)}).
	 *
	 * @param shear - view setup id to the nominal shear (sx, sy), is added to
	 * @param planeSpacing - view setup id to the new z voxel size, is added to
	 * @param setups - the view setups of the group; they need a voxel size
	 * @param stageStep - the distance the stage moves between two planes, in the unit of the voxel sizes; negative for
	 * 		the opposite sign of the shear; 0 = the group is not sheared, nothing is added
	 * @param angle - the angle between the scan direction and the optical axis in degrees, between -90 and 90
	 * 		(exclusive); 0 = scanned along the optical axis, not sheared, nothing is added
	 * @param axis - the image axis the stage moves along: 0 = x, 1 = y
	 * @return null, or what is wrong (nothing is added then)
	 */
	public static String putStageScan(
			final Map< Integer, double[] > shear,
			final Map< Integer, Double > planeSpacing,
			final Collection< ? extends BasicViewSetup > setups,
			final double stageStep,
			final double angle,
			final int axis )
	{
		if ( axis != 0 && axis != 1 )
			throw new IllegalArgumentException( "The sheared axis must be 0 (x) or 1 (y), but is " + axis + "." );

		if ( !Double.isFinite( stageStep ) || !( Math.abs( angle ) < 90 ) )
			return "The stage step must be a number and the angle between the scan direction and the optical axis between -90 and 90 degrees, but they are " + stageStep + " and " + angle + ".";

		if ( stageStep == 0 || angle == 0 )
			return null;

		for ( final BasicViewSetup setup : setups )
			if ( !setup.hasVoxelSize() )
				return "View setup " + setup.getId() + " has no voxel size, its shear cannot be computed from the stage step.";

		for ( final BasicViewSetup setup : setups )
		{
			final double s = shear( stageStep, angle, setup.getVoxelSize().dimension( axis ) );

			shear.put( setup.getId(), axis == 0 ? new double[] { s, 0 } : new double[] { 0, s } );
			planeSpacing.put( setup.getId(), planeSpacing( stageStep, angle ) );
		}

		return null;
	}

	/**
	 * Says what a shear does to the view setups of a resave, for the log and the dialog: the shear, the whole pixels
	 * the loader will shift each plane by and the leftover that goes into the calibration, the plane spacing, and the
	 * size of the image before (raw stack) and after (canvas).
	 *
	 * @param setups - the view setups that are resaved, not sheared yet
	 * @param shear - view setup id to the nominal shear (sx, sy) in raw pixels per plane
	 * @param planeSpacing - view setup id to the new z voxel size, may be null
	 * @return one line for every group of view setups with the same values, in the order of their ids; view setups
	 * 		without a shear are not mentioned
	 */
	public static List< String > describe( final Collection< ? extends BasicViewSetup > setups, final Map< Integer, double[] > shear, final Map< Integer, Double > planeSpacing )
	{
		final TreeMap< Integer, BasicViewSetup > sorted = new TreeMap<>();

		for ( final BasicViewSetup setup : setups )
			sorted.put( setup.getId(), setup );

		final LinkedHashMap< String, List< Integer > > groups = new LinkedHashMap<>();

		for ( final BasicViewSetup setup : sorted.values() )
		{
			final double[] s = shear == null ? null : shear.get( setup.getId() );

			if ( s == null || ( s[ 0 ] == 0 && s[ 1 ] == 0 ) || !setup.hasSize() )
				continue;

			final ShearGeometry g = new ShearGeometry( s[ 0 ], s[ 1 ], setup.getSize() );
			final long[] n = g.level0().integerShear();
			final double[] leftover = g.leftover();
			final long[] raw = g.rawSize();
			final long[] canvas = g.level0().canvasSize();

			final Double spacing = planeSpacing == null ? null : planeSpacing.get( setup.getId() );
			final VoxelDimensions voxelSize = setup.hasVoxelSize() ? setup.getVoxelSize() : null;

			final String description =
					"shear (" + s[ 0 ] + ", " + s[ 1 ] + ") px per plane = (" + n[ 0 ] + ", " + n[ 1 ] + ") whole pixels + leftover (" + rounded( leftover[ 0 ] ) + ", " + rounded( leftover[ 1 ] ) + "); " +
					( spacing != null
							? "plane spacing (z voxel size) " + spacing + ( voxelSize == null ? "" : " " + voxelSize.unit() + ", was " + voxelSize.dimension( 2 ) ) + "; "
							: voxelSize == null ? "" : "z voxel size " + voxelSize.dimension( 2 ) + " " + voxelSize.unit() + " (kept); " ) +
					"image size " + raw[ 0 ] + "x" + raw[ 1 ] + "x" + raw[ 2 ] + " -> " + canvas[ 0 ] + "x" + canvas[ 1 ] + "x" + canvas[ 2 ];

			groups.computeIfAbsent( description, d -> new ArrayList<>() ).add( setup.getId() );
		}

		final ArrayList< String > lines = new ArrayList<>();

		for ( final Map.Entry< String, List< Integer > > group : groups.entrySet() )
			lines.add( "View setup" + ( group.getValue().size() > 1 ? "s " : " " ) + runs( group.getValue() ) + ": " + group.getKey() );

		return lines;
	}

	private static double rounded( final double value )
	{
		return Math.round( value * 10000.0 ) / 10000.0;
	}

	/** ascending ids as ids and ranges, e.g. 0-3,8 */
	public static String runs( final List< Integer > ids )
	{
		final StringBuilder runs = new StringBuilder();

		for ( int i = 0; i < ids.size(); )
		{
			int j = i;

			while ( j + 1 < ids.size() && ids.get( j + 1 ) == ids.get( j ) + 1 )
				++j;

			if ( runs.length() > 0 )
				runs.append( ',' );

			runs.append( ids.get( i ) );

			if ( j > i )
				runs.append( '-' ).append( ids.get( j ) );

			i = j + 1;
		}

		return runs.toString();
	}

	/**
	 * Checks the shear parameters of a resave against the dataset.
	 *
	 * @param data - the dataset that is resaved
	 * @param viewIds - the views that are resaved; entries of other view setups are ignored
	 * @param shear - view setup id to the nominal shear (sx, sy) in raw pixels per plane, may be null
	 * @param planeSpacing - view setup id to the new z voxel size, may be null
	 * @return null if they can be used, otherwise what is wrong: a shear that is not two finite numbers; a shear for
	 * 		a view setup that is sheared already with another shear (a resave keeps the shear, it cannot change it); a
	 * 		view setup without an image size; a plane spacing that is not positive, or for a view setup that gets no
	 * 		shear in this resave or has no voxel size
	 */
	public static String validate( final AbstractSpimData< ? > data, final Collection< ? extends ViewId > viewIds, final Map< Integer, double[] > shear, final Map< Integer, Double > planeSpacing )
	{
		final Map< Integer, BasicViewSetup > setups = setups( data, viewIds );

		if ( shear != null )
			for ( final Map.Entry< Integer, double[] > e : new TreeMap<>( shear ).entrySet() )
			{
				final BasicViewSetup setup = setups.get( e.getKey() );

				if ( setup == null )
					continue;

				final double[] s = e.getValue();

				if ( s == null || s.length != 2 || !Double.isFinite( s[ 0 ] ) || !Double.isFinite( s[ 1 ] ) )
					return "The shear of view setup " + e.getKey() + " must be two finite numbers (the shear in x and in y, in pixels per plane).";

				final Shear existing = Shear.of( setup );

				if ( existing != null && ( existing.getShearX() != s[ 0 ] || existing.getShearY() != s[ 1 ] ) )
					return "View setup " + e.getKey() + " is sheared already (" + existing.getShearX() + ", " + existing.getShearY() + " px per plane). A resave keeps its shear; it cannot change it to (" +
							s[ 0 ] + ", " + s[ 1 ] + ").";

				if ( existing == null && ( s[ 0 ] != 0 || s[ 1 ] != 0 ) && !setup.hasSize() )
					return "View setup " + e.getKey() + " has no image size, which is needed to shear it.";
			}

		if ( planeSpacing != null )
		{
			final Map< Integer, double[] > newShears = newShears( data, viewIds, shear );

			for ( final Map.Entry< Integer, Double > e : new TreeMap<>( planeSpacing ).entrySet() )
			{
				final BasicViewSetup setup = setups.get( e.getKey() );

				if ( setup == null )
					continue;

				final Double spacing = e.getValue();

				if ( spacing == null || !Double.isFinite( spacing ) || !( spacing > 0 ) )
					return "The plane spacing of view setup " + e.getKey() + " must be a positive number, but is " + spacing + ".";

				if ( !newShears.containsKey( e.getKey() ) )
					return "A plane spacing was given for view setup " + e.getKey() + ", which gets no shear in this resave. The z voxel size is only changed together with the shear.";

				if ( !setup.hasVoxelSize() )
					return "View setup " + e.getKey() + " has no voxel size, its plane spacing cannot be set.";
			}
		}

		return null;
	}

	/**
	 * The view setups that become sheared in a resave.
	 *
	 * @param data - the dataset that is resaved
	 * @param viewIds - the views that are resaved
	 * @param shear - view setup id to the nominal shear (sx, sy) in raw pixels per plane, may be null
	 * @return view setup id to shear, ordered by id, for the view setups of the views that get a shear: those with an
	 * 		entry other than (0, 0) that are not sheared already
	 */
	public static Map< Integer, double[] > newShears( final AbstractSpimData< ? > data, final Collection< ? extends ViewId > viewIds, final Map< Integer, double[] > shear )
	{
		final TreeMap< Integer, double[] > newShears = new TreeMap<>();

		if ( shear == null || shear.isEmpty() )
			return newShears;

		for ( final Map.Entry< Integer, BasicViewSetup > e : setups( data, viewIds ).entrySet() )
		{
			final double[] s = shear.get( e.getKey() );

			if ( s != null && s.length == 2 && ( s[ 0 ] != 0 || s[ 1 ] != 0 ) && !Shear.isSheared( e.getValue() ) )
				newShears.put( e.getKey(), s.clone() );
		}

		return newShears;
	}

	/** the view setups of views, by id */
	private static Map< Integer, BasicViewSetup > setups( final AbstractSpimData< ? > data, final Collection< ? extends ViewId > viewIds )
	{
		final Map< Integer, ? extends BasicViewSetup > all = data.getSequenceDescription().getViewSetups();
		final TreeMap< Integer, BasicViewSetup > setups = new TreeMap<>();

		for ( final ViewId viewId : viewIds )
		{
			final BasicViewSetup setup = all.get( viewId.getViewSetupId() );

			if ( setup != null )
				setups.put( setup.getId(), setup );
		}

		return setups;
	}

	/**
	 * What a shear resave does not carry over, because it refers to the pixel grid of the views that become sheared
	 * (which changes from the raw stack to the canvas) or was made for the unsheared geometry.
	 *
	 * @param data - the dataset that is resaved
	 * @param viewIds - the views that are resaved
	 * @param shearedSetups - the ids of the view setups that become sheared ({@link #newShears})
	 * @return one line per kind of content that exists and will be dropped (empty if there is none): the interest
	 * 		points of those views per label (their correspondences and embeddings go with them, as do the
	 * 		correspondences of other views that point to them), their point spread functions, all bounding boxes of
	 * 		the dataset, and the pairwise stitching results those views are part of
	 */
	public static List< String > existingContent( final SpimData2 data, final Collection< ? extends ViewId > viewIds, final Collection< Integer > shearedSetups )
	{
		final ArrayList< String > content = new ArrayList<>();

		if ( shearedSetups.isEmpty() )
			return content;

		final Set< ViewId > sheared = new HashSet<>();

		for ( final ViewId viewId : viewIds )
			if ( shearedSetups.contains( viewId.getViewSetupId() ) )
				sheared.add( new ViewId( viewId.getTimePointId(), viewId.getViewSetupId() ) );

		// interest points
		final TreeMap< String, Integer > labels = new TreeMap<>();

		if ( data.getViewInterestPoints() != null )
			for ( final ViewId viewId : sheared )
			{
				final ViewInterestPointLists lists = data.getViewInterestPoints().getViewInterestPoints().get( viewId );

				if ( lists != null )
					for ( final String label : lists.getHashMap().keySet() )
						labels.merge( label, 1, Integer::sum );
			}

		for ( final Map.Entry< String, Integer > e : labels.entrySet() )
			content.add( "the interest points '" + e.getKey() + "' of " + e.getValue() + " view(s), with their correspondences and embeddings" );

		// point spread functions
		int numPSFs = 0;

		if ( data.getPointSpreadFunctions() != null )
			for ( final ViewId viewId : data.getPointSpreadFunctions().getPointSpreadFunctions().keySet() )
				if ( sheared.contains( new ViewId( viewId.getTimePointId(), viewId.getViewSetupId() ) ) )
					++numPSFs;

		if ( numPSFs > 0 )
			content.add( "the point spread functions of " + numPSFs + " view(s)" );

		// bounding boxes (defined around the unsheared views)
		if ( data.getBoundingBoxes() != null && !data.getBoundingBoxes().getBoundingBoxes().isEmpty() )
		{
			final ArrayList< String > names = new ArrayList<>();

			for ( final BoundingBox box : data.getBoundingBoxes().getBoundingBoxes() )
				names.add( "'" + box.getTitle() + "'" );

			content.add( names.size() + " bounding box(es): " + String.join( ", ", names ) );
		}

		// stitching results
		if ( data.getStitchingResults() != null )
		{
			int numResults = 0;

			for ( final Pair< Group< ViewId >, Group< ViewId > > pair : data.getStitchingResults().getPairwiseResults().keySet() )
				if ( involves( pair, shearedSetups ) )
					++numResults;

			if ( numResults > 0 )
				content.add( numResults + " pairwise stitching result(s)" );
		}

		return content;
	}

	private static boolean involves( final Pair< Group< ViewId >, Group< ViewId > > pair, final Collection< Integer > setups )
	{
		for ( final ViewId viewId : pair.getA().getViews() )
			if ( setups.contains( viewId.getViewSetupId() ) )
				return true;

		for ( final ViewId viewId : pair.getB().getViews() )
			if ( setups.contains( viewId.getViewSetupId() ) )
				return true;

		return false;
	}

	/**
	 * The view setups of a shear resave: a view setup that becomes sheared is replaced by a copy that carries the shear
	 * and its raw size ({@link Shear}, shared between view setups with the same values), whose size is the canvas of
	 * level 0 and whose z voxel size is the plane spacing, if one is given. All other view setups are returned as they
	 * are (the same instances).
	 *
	 * @param setups - the view setups of the dataset that is written (in the order of their ids)
	 * @param newShears - view setup id to the nominal shear (sx, sy) in raw pixels per plane of the view setups that
	 * 		become sheared ({@link #newShears}); they must have a size, which is their raw size
	 * @param planeSpacing - view setup id to the new z voxel size (in the unit of the voxel size), may be null
	 * @return the view setups of the new dataset, in the given order
	 */
	public static List< ViewSetup > shearedSetups( final Collection< ? extends ViewSetup > setups, final Map< Integer, double[] > newShears, final Map< Integer, Double > planeSpacing )
	{
		final ArrayList< ViewSetup > all = new ArrayList<>();
		final ArrayList< ViewSetup > copies = new ArrayList<>();

		for ( final ViewSetup setup : setups )
		{
			if ( newShears == null || !newShears.containsKey( setup.getId() ) )
			{
				all.add( setup );
				continue;
			}

			final Double spacing = planeSpacing == null ? null : planeSpacing.get( setup.getId() );

			VoxelDimensions voxelSize = setup.getVoxelSize();

			if ( spacing != null )
				voxelSize = new FinalVoxelDimensions( voxelSize.unit(), voxelSize.dimension( 0 ), voxelSize.dimension( 1 ), spacing );

			final ViewSetup copy = new ViewSetup( setup.getId(), setup.getName(), setup.getSize(), voxelSize, setup.getTile(), setup.getChannel(), setup.getAngle(), setup.getIllumination() );

			// whatever else the view setup has
			for ( final Map.Entry< String, Entity > attribute : setup.getAttributes().entrySet() )
				copy.getAttributes().putIfAbsent( attribute.getKey(), attribute.getValue() );

			Shear.remove( copy );

			all.add( copy );
			copies.add( copy );
		}

		for ( final ViewSetup copy : copies )
		{
			final double[] s = newShears.get( copy.getId() );
			final Shear shear = Shear.assign( all, copy, s[ 0 ], s[ 1 ], copy.getSize().dimensionsAsLongArray() );

			copy.setSize( new FinalDimensions( shear.geometry().level0().canvasSize() ) );
		}

		return all;
	}

	/**
	 * Makes the dataset of a shear resave from the dataset that is written (the views that are resaved, as
	 * {@code SpimData2Tools.reduceSpimData2} returns it): see the class description. Neither the given dataset nor
	 * anything it shares with the dataset it was reduced from is changed; what does not change is shared with it as
	 * before. The image loader is the given one; the caller replaces it by the {@link ShearViewerImgLoader} around the
	 * loader of the container it has written.
	 *
	 * @param data - the dataset that is written, not sheared yet
	 * @param newShears - view setup id to the nominal shear (sx, sy) in raw pixels per plane of the view setups that
	 * 		become sheared ({@link #newShears})
	 * @param planeSpacing - view setup id to the new z voxel size of such view setups, may be null
	 * @return the new dataset
	 */
	public static SpimData2 shearedDataset( final SpimData2 data, final Map< Integer, double[] > newShears, final Map< Integer, Double > planeSpacing )
	{
		final SequenceDescription seq = data.getSequenceDescription();

		final SequenceDescription newSeq = new SequenceDescription(
				seq.getTimePoints(),
				shearedSetups( seq.getViewSetupsOrdered(), newShears, planeSpacing ),
				seq.getImgLoader(),
				seq.getMissingViews() );

		// the views that become sheared
		final Set< ViewId > sheared = new HashSet<>();

		for ( final ViewId viewId : seq.getViewDescriptions().keySet() )
			if ( newShears.containsKey( viewId.getViewSetupId() ) )
				sheared.add( new ViewId( viewId.getTimePointId(), viewId.getViewSetupId() ) );

		// the registrations: the calibration of a sheared view is rebuilt, the rest of its list is kept
		final HashMap< ViewId, ViewRegistration > registrations = new HashMap<>();
		final ArrayList< ViewId > notOnlyTranslations = new ArrayList<>();
		final ArrayList< ViewId > noCalibration = new ArrayList<>();

		for ( final ViewRegistration registration : data.getViewRegistrations().getViewRegistrations().values() )
		{
			if ( !newShears.containsKey( registration.getViewSetupId() ) )
			{
				registrations.put( registration, registration );
				continue;
			}

			final ViewSetup oldSetup = seq.getViewSetups().get( registration.getViewSetupId() );
			final ViewSetup newSetup = newSeq.getViewSetups().get( registration.getViewSetupId() );

			final double zScale = oldSetup.getVoxelSize() == newSetup.getVoxelSize() ? 1.0 : newSetup.getVoxelSize().dimension( 2 ) / oldSetup.getVoxelSize().dimension( 2 );
			final boolean[] notes = new boolean[ 2 ];

			final ViewRegistration rebuilt = shearedRegistration( registration, ShearGeometry.of( newSetup ), zScale, notes );
			registrations.put( rebuilt, rebuilt );

			if ( notes[ 0 ] )
				noCalibration.add( rebuilt );

			if ( notes[ 1 ] )
				notOnlyTranslations.add( rebuilt );
		}

		if ( !noCalibration.isEmpty() )
			IOFunctions.println( "WARNING: the oldest transformation of " + noCalibration.size() + " view(s) that become sheared (e.g. " + Group.pvid( noCalibration.get( 0 ) ) +
					") is not a calibration (a plain scaling). The leftover shear was added to them as a new calibration, in front of their transformations." );

		if ( !notOnlyTranslations.isEmpty() )
			IOFunctions.println( "WARNING: " + notOnlyTranslations.size() + " view(s) that become sheared (e.g. " + Group.pvid( notOnlyTranslations.get( 0 ) ) +
					") have transformations other than the calibration and translations. They were made for the unsheared geometry and are kept as they are; register these views again." );

		// what refers to the pixel grid of the sheared views is not carried over
		final ViewInterestPoints interestPoints = withoutViews( data.getViewInterestPoints(), sheared );

		final boolean hasBoundingBoxes = data.getBoundingBoxes() != null && !data.getBoundingBoxes().getBoundingBoxes().isEmpty();
		final BoundingBoxes boundingBoxes = hasBoundingBoxes ? new BoundingBoxes() : data.getBoundingBoxes();

		if ( hasBoundingBoxes )
			IOFunctions.println( "Sheared views: " + data.getBoundingBoxes().getBoundingBoxes().size() + " bounding box(es) of the dataset are not carried over." );

		final StitchingResults stitchingResults = withoutSetups( data.getStitchingResults(), newShears.keySet() );

		// the point spread functions of the sheared views are in pixels of their unsheared images
		PointSpreadFunctions pointSpreadFunctions = data.getPointSpreadFunctions();

		if ( pointSpreadFunctions != null && pointSpreadFunctions.getPointSpreadFunctions().keySet().stream().anyMatch( v -> sheared.contains( new ViewId( v.getTimePointId(), v.getViewSetupId() ) ) ) )
		{
			final HashMap< ViewId, PointSpreadFunction > kept = new HashMap<>();

			pointSpreadFunctions.getPointSpreadFunctions().forEach( ( viewId, psf ) -> {
				if ( !sheared.contains( new ViewId( viewId.getTimePointId(), viewId.getViewSetupId() ) ) )
					kept.put( viewId, psf );
			} );

			pointSpreadFunctions = new PointSpreadFunctions( kept );
		}

		final SpimData2 result = new SpimData2(
				data.getBasePathURI(),
				newSeq,
				new ViewRegistrations( registrations ),
				interestPoints,
				boundingBoxes,
				pointSpreadFunctions,
				stitchingResults,
				data.getIntensityAdjustments() );

		result.setActionHistory( data.getActionHistory() );
		result.setDisplaySettings( data.getDisplaySettings() );
		result.gridMoveRequested = data.gridMoveRequested;

		// masks are defined on the stored image of a view, the raw stack, which stays what it is when the view
		// becomes sheared: they are carried over as they are (the affine of a box that was drawn in world coordinates
		// keeps describing the same raw pixels)
		result.setViewMasks( data.getViewMasks() );

		return result;
	}

	/**
	 * The registration of a view that becomes sheared: a copy of its transform list in which the calibration, the
	 * oldest transformation, is rebuilt with the leftover shear ({@link ViewCalibration}): its scaling of x and y is
	 * kept, its scaling of z is multiplied by {@code zScale}. All other transformations are kept; translations stay
	 * correct, because raw pixel (0, 0, 0) keeps its place. If the list is empty or its oldest transformation is not a
	 * plain scaling, the leftover shear is added as a new calibration with the scaling 1.
	 *
	 * @param registration - the registration of the unsheared view (it is not changed)
	 * @param geometry - the shear of the view
	 * @param zScale - the new z voxel size divided by the old one (1 if it does not change)
	 * @param notes - filled with: [0] the list was not empty and had no calibration to rebuild, [1] the list has
	 * 		transformations other than the calibration and translations (made for the unsheared geometry)
	 * @return the registration of the sheared view
	 */
	public static ViewRegistration shearedRegistration( final ViewRegistration registration, final ShearGeometry geometry, final double zScale, final boolean[] notes )
	{
		final ArrayList< ViewTransform > list = new ArrayList<>();

		for ( final ViewTransform transform : registration.getTransformList() )
		{
			final AffineTransform3D copy = new AffineTransform3D();
			copy.set( transform.asAffine3D().getRowPackedCopy() );

			list.add( new ViewTransformAffine( transform.getName(), copy ) );
		}

		final int oldest = list.size() - 1;

		if ( oldest >= 0 && ViewCalibration.isScaling( list.get( oldest ).asAffine3D() ) )
		{
			final AffineGet calibration = list.get( oldest ).asAffine3D();

			list.set( oldest, ViewCalibration.transform( geometry, calibration.get( 0, 0 ), calibration.get( 1, 1 ), calibration.get( 2, 2 ) * zScale ) );
		}
		else
		{
			list.add( ViewCalibration.transform( geometry, 1.0, 1.0, 1.0 ) );

			if ( notes != null )
				notes[ 0 ] = oldest >= 0;
		}

		if ( notes != null )
			for ( int i = 0; i < list.size() - 1; ++i )
				if ( !ViewCalibration.isTranslation( list.get( i ).asAffine3D() ) )
					notes[ 1 ] = true;

		return new ViewRegistration( registration.getTimePointId(), registration.getViewSetupId(), list );
	}

	/**
	 * The interest points of a dataset without those of some views: their lists are left out, and so are the
	 * correspondences of the other views that point to them. Nothing is changed in the given lists and nothing is
	 * deleted from the store: a view whose correspondences change gets copies of its lists.
	 *
	 * @param interestPoints - the interest points of the dataset
	 * @param views - the views whose interest points are not carried over
	 * @return the given object if none of the views has interest points, otherwise a new one
	 */
	private static ViewInterestPoints withoutViews( final ViewInterestPoints interestPoints, final Set< ViewId > views )
	{
		if ( interestPoints == null )
			return null;

		int numLists = 0;

		for ( final ViewId viewId : views )
		{
			final ViewInterestPointLists lists = interestPoints.getViewInterestPoints().get( viewId );

			if ( lists != null )
				numLists += lists.getHashMap().size();
		}

		if ( numLists == 0 )
			return interestPoints;

		final HashMap< ViewId, ViewInterestPointLists > kept = new HashMap<>();
		int numCorrespondences = 0;

		for ( final Map.Entry< ViewId, ViewInterestPointLists > e : interestPoints.getViewInterestPoints().entrySet() )
		{
			final ViewId viewId = new ViewId( e.getKey().getTimePointId(), e.getKey().getViewSetupId() );

			if ( views.contains( viewId ) )
				continue;

			final ViewInterestPointLists lists = e.getValue();

			if ( !pointsTo( lists, views ) )
			{
				kept.put( viewId, lists );
				continue;
			}

			// copies of all lists of the view (a filtered label looks up its base label in its view)
			final ViewInterestPointLists copies = new ViewInterestPointLists( viewId.getTimePointId(), viewId.getViewSetupId() );

			for ( final Map.Entry< String, InterestPoints > list : lists.getHashMap().entrySet() )
			{
				InterestPoints copy;

				try
				{
					copy = list.getValue().copyTo( list.getValue().getBasePath(), viewId, list.getKey(), l -> l, ip -> ip, true );

					final ArrayList< CorrespondingInterestPoints > correspondences = new ArrayList<>( copy.getCorrespondingInterestPointsCopy() );
					final int before = correspondences.size();

					if ( correspondences.removeIf( c -> views.contains( new ViewId( c.getCorrespondingViewId().getTimePointId(), c.getCorrespondingViewId().getViewSetupId() ) ) ) )
						copy.setCorrespondingInterestPoints( correspondences );

					numCorrespondences += before - correspondences.size();
				}
				catch ( final RuntimeException ex )
				{
					// a list the dataset names without data: as it is
					copy = list.getValue();
				}

				copies.addInterestPointList( list.getKey(), copy );
			}

			kept.put( viewId, copies );
		}

		IOFunctions.println( "Sheared views: " + numLists + " interest point list(s) of " + views.size() + " view(s) that become sheared are not carried over" +
				( numCorrespondences > 0 ? ", nor are " + numCorrespondences + " correspondences of other views that point to them." : "." ) );

		return new ViewInterestPoints( kept );
	}

	/** whether a list of the view has correspondences with one of the views */
	private static boolean pointsTo( final ViewInterestPointLists lists, final Set< ViewId > views )
	{
		for ( final InterestPoints list : lists.getHashMap().values() )
		{
			try
			{
				for ( final Pair< ViewId, String > partner : list.getCorrespondingViews() )
					if ( views.contains( new ViewId( partner.getA().getTimePointId(), partner.getA().getViewSetupId() ) ) )
						return true;
			}
			catch ( final RuntimeException e )
			{
				// a list the dataset names without data
			}
		}

		return false;
	}

	/**
	 * @param stitchingResults - the stitching results of a dataset
	 * @param setups - the ids of view setups
	 * @return the given object if no result involves a view of the view setups, otherwise a new one without those
	 * 		pairwise results and global shifts
	 */
	private static StitchingResults withoutSetups( final StitchingResults stitchingResults, final Collection< Integer > setups )
	{
		if ( stitchingResults == null )
			return null;

		boolean any = false;

		for ( final Pair< Group< ViewId >, Group< ViewId > > pair : stitchingResults.getPairwiseResults().keySet() )
			any |= involves( pair, setups );

		for ( final ViewId viewId : stitchingResults.getGlobalShifts().keySet() )
			any |= setups.contains( viewId.getViewSetupId() );

		if ( !any )
			return stitchingResults;

		final StitchingResults kept = new StitchingResults();
		int numDropped = 0;

		for ( final Map.Entry< Pair< Group< ViewId >, Group< ViewId > >, PairwiseStitchingResult< ViewId > > e : stitchingResults.getPairwiseResults().entrySet() )
		{
			if ( involves( e.getKey(), setups ) )
				++numDropped;
			else
				kept.setPairwiseResultForPair( e.getKey(), e.getValue() );
		}

		for ( final Map.Entry< ViewId, AffineGet > e : stitchingResults.getGlobalShifts().entrySet() )
			if ( !setups.contains( e.getKey().getViewSetupId() ) )
				kept.getGlobalShifts().put( e.getKey(), e.getValue() );

		IOFunctions.println( "Sheared views: " + numDropped + " pairwise stitching result(s) of views that become sheared are not carried over." );

		return kept;
	}

	/**
	 * For writers that save the image the image loader serves (TIFF, BigDataViewer's HDF5 writer): for a sheared view
	 * that is the canvas, the re-indexed and zero-padded stack, which must never be written. Only the N5-API resave
	 * ({@link Resave_N5Api}: N5, OME-Zarr, HDF5) writes the raw stacks and keeps the shear.
	 *
	 * @param data - the dataset to save
	 * @param viewIds - the views to save, null = all
	 * @param writer - what was asked for, e.g. "Resaving as TIFF"
	 * @return null if none of the views is sheared, otherwise the message to refuse with
	 */
	public static String refuseSheared( final AbstractSpimData< ? > data, final Collection< ? extends ViewId > viewIds, final String writer )
	{
		final Map< Integer, ? extends BasicViewSetup > setups = data.getSequenceDescription().getViewSetups();

		BasicViewSetup sheared = null;

		if ( viewIds == null )
		{
			for ( final BasicViewSetup setup : setups.values() )
				if ( sheared == null && Shear.isSheared( setup ) )
					sheared = setup;
		}
		else
		{
			for ( final ViewId viewId : viewIds )
				if ( sheared == null && Shear.isSheared( setups.get( viewId.getViewSetupId() ) ) )
					sheared = setups.get( viewId.getViewSetupId() );
		}

		if ( sheared == null )
			return null;

		return writer + " is not possible for sheared (stage-scanned) views (e.g. view setup " + sheared.getId() + "): it would save their re-indexed, zero-padded images instead of the raw stacks. " +
				"Use the resave as N5 or OME-ZARR ('Resave Dataset' in the explorer, or the plugin that resaves through the N5-API), which saves the raw stacks and keeps the shear.";
	}

	/**
	 * Writes values per view setup as text, for the action history and the command line of BigStitcher-Spark
	 * ({@code --shearX}, {@code --shearY}, {@code --planeSpacing}): view setups with the same value are written
	 * together as {@code <view setups>=<value>}, where the view setups are ids and ranges of ids separated by commas
	 * ({@code 0-3,8}); several of these are separated by semicolons, e.g. {@code 0-3,8=13.52;4-7=-6.23}. The values
	 * are written so that they are read back exactly.
	 *
	 * @param values - view setup id to value
	 * @return the text, null if there are no values
	 */
	public static String formatPerSetup( final Map< Integer, Double > values )
	{
		if ( values == null || values.isEmpty() )
			return null;

		// the view setups per value, in the order of the smallest id of each value
		final LinkedHashMap< Double, List< Integer > > groups = new LinkedHashMap<>();

		for ( final Map.Entry< Integer, Double > e : new TreeMap<>( values ).entrySet() )
			groups.computeIfAbsent( e.getValue(), v -> new ArrayList<>() ).add( e.getKey() );

		final ArrayList< String > parts = new ArrayList<>();

		for ( final Map.Entry< Double, List< Integer > > group : groups.entrySet() )
			parts.add( runs( group.getValue() ) + "=" + group.getKey() );

		return String.join( ";", parts );
	}

	/**
	 * Reads what {@link #formatPerSetup(Map)} writes. A part without {@code <view setups>=}, i.e. just a number, stands
	 * for all given view setups.
	 *
	 * @param text - the text, parts separated by semicolons; null or empty gives no values
	 * @param allSetups - the view setup ids a part without view setups stands for, may be null if there is no such part
	 * @return view setup id to value, ordered by id
	 * @throws IllegalArgumentException if the text cannot be read or names a view setup twice
	 */
	public static Map< Integer, Double > parsePerSetup( final String text, final Collection< Integer > allSetups )
	{
		final TreeMap< Integer, Double > values = new TreeMap<>();

		if ( text == null || text.trim().isEmpty() )
			return values;

		for ( final String part : text.split( ";" ) )
		{
			if ( part.trim().isEmpty() )
				continue;

			final int eq = part.indexOf( '=' );
			final ArrayList< Integer > ids = new ArrayList<>();
			final double value;

			try
			{
				value = Double.parseDouble( part.substring( eq + 1 ).trim() );

				if ( eq < 0 )
				{
					if ( allSetups == null )
						throw new IllegalArgumentException( "'" + part + "' names no view setups." );

					ids.addAll( allSetups );
				}
				else
				{
					for ( final String run : part.substring( 0, eq ).split( "," ) )
					{
						final String[] ends = run.trim().split( "-" );

						if ( ends.length < 1 || ends.length > 2 )
							throw new NumberFormatException( run );

						final int from = Integer.parseInt( ends[ 0 ].trim() );
						final int to = ends.length == 2 ? Integer.parseInt( ends[ 1 ].trim() ) : from;

						if ( to < from )
							throw new NumberFormatException( run );

						for ( int id = from; id <= to; ++id )
							ids.add( id );
					}
				}
			}
			catch ( final NumberFormatException e )
			{
				throw new IllegalArgumentException( "Cannot read '" + part + "': expected <view setups>=<value>, e.g. 0-3,8=13.52 (or just a value for all view setups)." );
			}

			for ( final int id : ids )
				if ( values.put( id, value ) != null )
					throw new IllegalArgumentException( "'" + text + "' names view setup " + id + " twice." );
		}

		return values;
	}
}
