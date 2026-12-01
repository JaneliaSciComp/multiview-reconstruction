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
package net.preibisch.mvrecon.fiji.plugin;

import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import fiji.util.gui.GenericDialogPlus;
import ij.Macro;
import ij.plugin.PlugIn;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.queryXML.LoadParseQueryXML;
import net.preibisch.mvrecon.fiji.plugin.resave.Resave_N5Api;
import net.preibisch.mvrecon.fiji.plugin.resave.ShearResave;
import net.preibisch.mvrecon.fiji.plugin.util.GUIHelper;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.ActionHistoryRecorder;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.WrappedImgLoaders;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearGeometry;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearValidation;

/**
 * Specifies the shear of stage-scanned views, as "Specify Calibration" specifies their voxel size: the views of a
 * dataset become sheared as the dataset is, no image is rewritten (decision of 2026-11-19: the shear is no longer
 * defined by the resave). The stacks stay where they are; the dataset gets the image loader that shifts every plane by
 * a whole number of pixels when it is loaded ({@link ShearViewerImgLoader}, around the loader the dataset has), the
 * shear and the raw size on the view setups, the canvas as their size and a calibration with the leftover shear
 * ({@link ShearResave#shearedDataset}). A resave of such a dataset writes the raw stacks with resolution levels that
 * fit the shear.
 *
 * <ul>
 * <li>The shear is a property of a view setup: it is specified for the view setups of the given views, for all their
 * timepoints.</li>
 * <li>What refers to the pixel grid of the views that become sheared is not kept (their interest points with
 * correspondences and embeddings, their point spread functions, all bounding boxes, the pairwise stitching results
 * they are part of, {@link ShearResave#existingContent}); if there is such content the shear is only specified with
 * {@link Specification#dropExistingContent}.</li>
 * <li>Resolution levels of the stored images that do not fit the shear (they average planes that are too far apart)
 * are hidden by the loader; the log says which, and that a resave rebuilds them.</li>
 * <li>A view setup that is sheared already gets the new shear by a re-round ({@link ShearValidation#reRound}): its
 * pixel grid moves, its size, calibration and interest points are converted.</li>
 * <li>A shear cannot be removed again, and a dataset of split views or with a flat-field correction cannot become
 * sheared (the shear comes first).</li>
 * </ul>
 */
public class Specify_Shear implements PlugIn
{
	public static String[] modes = new String[] { "Shear in pixels per plane", "Stage step and angle" };
	public static String[] axes = new String[] { "x", "y" };

	public static int defaultMode = 0;
	public static boolean defaultPerAngle = false;
	public static double defaultShearX = 0, defaultShearY = 0, defaultPlaneSpacing = 0;
	public static double defaultStageStep = 1, defaultScanAngle = 45;
	public static int defaultAxis = 0;
	public static boolean defaultNewShearIsTrue = false;

	/** the shear of view setups and how it is to be specified */
	public static class Specification
	{
		/** view setup id to the nominal shear (sx, sy) in raw pixels per plane: raw pixel (x, y, z) belongs at (x + sx * z, y + sy * z) */
		public final Map< Integer, double[] > shear = new HashMap<>();

		/**
		 * view setup id to the plane spacing along the optical axis, which becomes the z voxel size of a view setup that
		 * becomes sheared; no entry = the z voxel size is kept
		 */
		public final Map< Integer, Double > planeSpacing = new HashMap<>();

		/** whether content of the views that refers to their unsheared images may be left behind ({@link ShearResave#existingContent}) */
		public boolean dropExistingContent = false;

		/**
		 * for view setups that are sheared already: false = the views keep their place and only the pixel grid moves;
		 * true = the old shear was wrong (e.g. its sign), the views change their geometry (see {@link ShearValidation#reRound})
		 */
		public boolean newShearIsTrue = false;

		/** for view setups that are sheared already: how far off the old pixel grid may have been for interest points to be converted */
		public double maxLeftoverForPoints = ShearValidation.defaultMaxLeftoverForPoints;
	}

	/** what a specification means for a dataset */
	public static class Plan
	{
		/** the view setups that become sheared, with their shear */
		public final TreeMap< Integer, double[] > becomeSheared = new TreeMap<>();

		/** the view setups that are sheared already and get another shear */
		public final TreeMap< Integer, double[] > change = new TreeMap<>();

		/** the plane spacing of the view setups that become sheared */
		public final TreeMap< Integer, Double > planeSpacing = new TreeMap<>();

		/** null, or why the specification cannot be used */
		public String error = null;

		public boolean isEmpty() { return becomeSheared.isEmpty() && change.isEmpty(); }
	}

	@Override
	public void run( final String arg0 )
	{
		final LoadParseQueryXML result = new LoadParseQueryXML();

		if ( !result.queryXML( "specifying the shear of stage-scanned views", true, true, true, true, true ) )
			return;

		final SpimData2 data = result.getData();
		final List< ViewId > viewIds = SpimData2.getAllViewIdsSorted( data, result.getViewSetupsToProcess(), result.getTimePointsToProcess() );

		final SpimData2 sheared = specify( data, viewIds );

		if ( sheared != null )
			new XmlIoSpimData2().saveWithFilename( sheared, result.getXMLFileName() );
	}

	/**
	 * Asks for the shear of the view setups of the given views and specifies it.
	 *
	 * @param data - the dataset, it is not changed unless only view setups that are sheared already get another shear
	 * @param viewIds - the views; the shear is specified for their view setups
	 * @return the dataset with the shear (a new one if view setups became sheared, see {@link #specify(SpimData2, Collection, Specification)}),
	 * 		null if nothing was specified (cancelled, refused, or the shear that was entered is the one the views have)
	 */
	public static SpimData2 specify( final SpimData2 data, final Collection< ? extends ViewId > viewIds )
	{
		final Specification specification = query( data, viewIds );

		if ( specification == null )
			return null;

		return specify( data, viewIds, specification );
	}

	/** the view setups of the views, ordered by id */
	public static List< ViewSetup > setups( final SpimData2 data, final Collection< ? extends ViewId > viewIds )
	{
		final TreeMap< Integer, ViewSetup > setups = new TreeMap<>();

		for ( final ViewId viewId : viewIds )
		{
			final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( viewId.getViewSetupId() );

			if ( setup != null )
				setups.put( setup.getId(), setup );
		}

		return new ArrayList<>( setups.values() );
	}

	/**
	 * Why the views of a dataset cannot become sheared at all.
	 *
	 * @param data - the dataset
	 * @return null, or the reason: its image loader splits views or corrects a flat field (the shear comes first)
	 */
	public static String refusal( final SpimData2 data )
	{
		final BasicImgLoader loader = WrappedImgLoaders.belowShear( data.getSequenceDescription().getImgLoader() );

		if ( WrappedImgLoaders.below( loader ) != null )
			return "The shear of a dataset cannot be specified once its views are split or flat-field corrected (image loader " + loader.getClass().getSimpleName() +
					"): specify the shear of the dataset first.";

		return null;
	}

	/**
	 * What a specification means for a dataset: which view setups become sheared, which get another shear, and
	 * whether it can be used.
	 *
	 * @param data - the dataset
	 * @param viewIds - the views; entries of the specification for other view setups are ignored
	 * @param specification - the shear per view setup
	 * @return the plan; its {@link Plan#error} says what is wrong (a shear that is not two finite numbers, a shear of 0
	 * 		for a view setup that is sheared, a plane spacing that cannot be used, a dataset that cannot be sheared)
	 */
	public static Plan plan( final SpimData2 data, final Collection< ? extends ViewId > viewIds, final Specification specification )
	{
		final Plan plan = new Plan();

		for ( final ViewSetup setup : setups( data, viewIds ) )
		{
			final double[] s = specification.shear.get( setup.getId() );

			if ( s == null )
				continue;

			if ( s.length != 2 || !Double.isFinite( s[ 0 ] ) || !Double.isFinite( s[ 1 ] ) )
			{
				plan.error = "The shear of view setup " + setup.getId() + " must be two finite numbers (pixels per plane in x and y).";
				return plan;
			}

			final Shear existing = Shear.of( setup );
			final boolean zero = s[ 0 ] == 0 && s[ 1 ] == 0;

			if ( existing == null )
			{
				if ( zero )
					continue;

				plan.becomeSheared.put( setup.getId(), s.clone() );

				final Double spacing = specification.planeSpacing.get( setup.getId() );

				if ( spacing != null )
					plan.planeSpacing.put( setup.getId(), spacing );
			}
			else if ( zero )
			{
				plan.error = "View setup " + setup.getId() + " is sheared (" + existing.getShearX() + ", " + existing.getShearY() + " px per plane): a shear cannot be removed again, only changed. " +
						"Open the dataset as it was before the shear was specified (the XML keeps backups).";
				return plan;
			}
			else if ( existing.getShearX() != s[ 0 ] || existing.getShearY() != s[ 1 ] )
			{
				plan.change.put( setup.getId(), s.clone() );
			}
		}

		if ( plan.isEmpty() )
			return plan;

		plan.error = refusal( data );

		if ( plan.error == null && !plan.becomeSheared.isEmpty() )
			plan.error = ShearResave.validate( data, viewIds, plan.becomeSheared, plan.planeSpacing.isEmpty() ? null : plan.planeSpacing );

		return plan;
	}

	/**
	 * Specifies the shear of view setups, see the class description. Everything is checked before anything is done.
	 *
	 * @param data - the dataset. It is not changed if view setups become sheared: the dataset with the shear is a new
	 * 		one that shares with it what stays the same. It is changed in memory if only view setups that are sheared
	 * 		already get another shear.
	 * @param viewIds - the views; the shear is specified for their view setups (all their timepoints)
	 * @param specification - the shear per view setup and how to specify it
	 * @return the dataset with the shear; null if nothing was done (the reason is logged): the specification cannot be
	 * 		used ({@link #plan}), names no shear that differs from the one the view setups have, or views that become
	 * 		sheared have content that is not kept and {@link Specification#dropExistingContent} is not set
	 */
	public static SpimData2 specify( final SpimData2 data, final Collection< ? extends ViewId > viewIds, final Specification specification )
	{
		final Plan plan = plan( data, viewIds, specification );

		if ( plan.error != null )
		{
			IOFunctions.println( "ERROR: " + plan.error );
			return null;
		}

		if ( plan.isEmpty() )
		{
			IOFunctions.println( "The view setups have the shear that was specified (or none was specified): nothing to do." );
			return null;
		}

		// all views of the view setups that become sheared
		final List< ViewId > shearedViews = viewsOf( data, plan.becomeSheared.keySet() );
		final List< String > content = ShearResave.existingContent( data, shearedViews, plan.becomeSheared.keySet() );

		if ( !content.isEmpty() && !specification.dropExistingContent )
		{
			IOFunctions.println( "ERROR: the views that become sheared have content that refers to their unsheared images and is not kept: " + String.join( "; ", content ) +
					". Set Specification.dropExistingContent to specify the shear without it." );
			return null;
		}

		final SpimData2 result;

		if ( plan.becomeSheared.isEmpty() )
		{
			result = data;
		}
		else
		{
			final List< String > lines = ShearResave.describe( data.getSequenceDescription().getViewSetupsOrdered(), plan.becomeSheared, plan.planeSpacing );

			// the dataset as it was with new view setups (shear, canvas size, plane spacing) and registrations (calibration
			// with the leftover shear), around the loader the dataset has
			result = ShearResave.shearedDataset( data, plan.becomeSheared, plan.planeSpacing.isEmpty() ? null : plan.planeSpacing );

			try
			{
				result.getSequenceDescription().setImgLoader( wrap( WrappedImgLoaders.belowShear( data.getSequenceDescription().getImgLoader() ), result.getSequenceDescription() ) );
			}
			catch ( final RuntimeException e )
			{
				IOFunctions.println( "ERROR: the shear cannot be specified for this dataset: " + e.getMessage() );
				return null;
			}

			lines.forEach( line -> IOFunctions.println( "Sheared stacks: " + line ) );

			if ( !content.isEmpty() )
				IOFunctions.println( "Sheared stacks: not kept, because it refers to the unsheared images: " + String.join( "; ", content ) + "." );

			// resolution levels of the stored images that do not fit the shear
			hiddenLevels( result, plan.becomeSheared.keySet() ).forEach( line -> IOFunctions.println( line ) );
		}

		if ( !plan.change.isEmpty() )
		{
			try
			{
				ShearValidation.reRound( result, plan.change.keySet(), plan.change, specification.newShearIsTrue, specification.maxLeftoverForPoints );
			}
			catch ( final IllegalArgumentException e )
			{
				IOFunctions.println( "ERROR: the shear of the view setups that are sheared already could not be changed, nothing was done: " + e.getMessage() );
				return null;
			}
		}

		// the action history: the shear per view setup
		try
		{
			final TreeMap< Integer, double[] > all = new TreeMap<>( plan.becomeSheared );
			all.putAll( plan.change );

			final LinkedHashMap< String, String > params = ActionHistoryRecorder.params();
			Resave_N5Api.recordShear( params, all, plan.planeSpacing.isEmpty() ? null : plan.planeSpacing, !content.isEmpty() );

			if ( !plan.change.isEmpty() )
				ActionHistoryRecorder.put( params, "newShearIsTrue", specification.newShearIsTrue );

			ActionHistoryRecorder.record( result, "specify-shear", Specify_Shear.class.getName(), params, viewsOf( result, all.keySet() ), "specify-shear" );
		}
		catch ( final Throwable t )
		{
			IOFunctions.println( "[ActionHistory] failed to record 'specify-shear': " + t );
		}

		return result;
	}

	/** all views (present or not) of the given view setups, ordered */
	private static List< ViewId > viewsOf( final SpimData2 data, final Collection< Integer > setupIds )
	{
		final ArrayList< ViewId > views = new ArrayList<>();

		for ( final ViewId viewId : data.getSequenceDescription().getViewDescriptions().keySet() )
			if ( setupIds.contains( viewId.getViewSetupId() ) )
				views.add( new ViewId( viewId.getTimePointId(), viewId.getViewSetupId() ) );

		views.sort( null );

		return views;
	}

	/** the loader of sheared views around the loader a dataset has (any loader: one without resolution levels is served as one level) */
	private static ShearViewerImgLoader wrap( final BasicImgLoader base, final SequenceDescription sequenceDescription )
	{
		if ( base == null )
			throw new IllegalArgumentException( "it has no image loader." );

		return new ShearViewerImgLoader( base, sequenceDescription );
	}

	/**
	 * The resolution levels of the stored images that the loader of sheared views hides, as lines for the log: a level
	 * with a z factor has averaged raw planes and is only used if its shear is at most 1 pixel per plane of that level
	 * ({@link ShearGeometry#acceptsLevel(double[])}); level 0 and levels without a z factor are always used
	 * ({@link ShearViewerImgLoader#describeHiddenLevels(Collection)}).
	 *
	 * @param data - a dataset with sheared view setups
	 * @param setupIds - the ids of the view setups to look at
	 * @return one line per group of view setups with the same hidden levels, empty if all levels can be used (or the
	 * 		dataset has no sheared views)
	 */
	public static List< String > hiddenLevels( final SpimData2 data, final Collection< Integer > setupIds )
	{
		final BasicImgLoader loader = data.getSequenceDescription().getImgLoader();

		if ( !( loader instanceof ShearViewerImgLoader ) )
			return new ArrayList<>();

		return ( ( ShearViewerImgLoader ) loader ).describeHiddenLevels( setupIds ).stream().map( line -> "WARNING: " + line ).collect( Collectors.toList() );
	}

	/**
	 * Asks for the shear of the view setups of the given views: how it is entered and for which views at once, then
	 * the values, then (with a display, and not run by a macro) what it means, including the content that is not kept,
	 * to confirm.
	 *
	 * @param data - the dataset
	 * @param viewIds - the views
	 * @return the specification, null if a dialog was cancelled or the values cannot be used (the reason is logged)
	 */
	public static Specification query( final SpimData2 data, final Collection< ? extends ViewId > viewIds )
	{
		final List< ViewSetup > setups = setups( data, viewIds );

		if ( setups.isEmpty() )
		{
			IOFunctions.println( "No views selected, the shear was not specified." );
			return null;
		}

		final String refusal = refusal( data );

		if ( refusal != null )
		{
			IOFunctions.println( refusal );
			return null;
		}

		final int numSheared = ( int ) setups.stream().filter( vs -> Shear.isSheared( vs ) ).count();
		final boolean multipleAngles = setups.stream().map( vs -> vs.getAngle().getId() ).distinct().count() > 1;

		final GenericDialogPlus gd = new GenericDialogPlus( "Specify Shear (stage-scanned views)" );

		gd.addMessage( setups.size() + " view setup" + ( setups.size() == 1 ? "" : "s" ) + " selected" + ( numSheared == 0 ? "." : ", " + numSheared + " of them sheared already." ), new Font( Font.SANS_SERIF, Font.BOLD, 13 ) );
		gd.addChoice( "Define_shear_as", modes, modes[ defaultMode ] );

		if ( multipleAngles )
			gd.addCheckbox( "Enter_shear_per_angle", defaultPerAngle );

		gd.addMessage(
				"The stacks stay as they are, no image is rewritten: every plane is shifted by a whole number of pixels when it is loaded,\n" +
				"the small rest of the shear goes into the calibration. Interest points, PSFs, bounding boxes and stitching results of views\n" +
				"that become sheared are not kept. A resave afterwards writes resolution levels that fit the shear.", GUIHelper.smallStatusFont );

		if ( numSheared > 0 )
		{
			gd.addMessage( "For the view setups that are sheared already (their shear is changed, the pixel grid moves):", GUIHelper.smallStatusFont );
			gd.addCheckbox( "New_shear_corrects_the_calibration (the old shear was wrong, e.g. its sign: the views change their geometry)", defaultNewShearIsTrue );
		}

		gd.showDialog();

		if ( gd.wasCanceled() )
			return null;

		final int mode = defaultMode = gd.getNextChoiceIndex();
		final boolean perAngle = multipleAngles ? defaultPerAngle = gd.getNextBoolean() : false;

		final Specification specification = new Specification();

		if ( numSheared > 0 )
			specification.newShearIsTrue = defaultNewShearIsTrue = gd.getNextBoolean();

		if ( !queryValues( setups, mode, perAngle, specification.shear, specification.planeSpacing ) )
			return null;

		final Plan plan = plan( data, viewIds, specification );

		if ( plan.error != null )
		{
			IOFunctions.println( "ERROR: " + plan.error );
			return null;
		}

		if ( plan.isEmpty() )
		{
			IOFunctions.println( specification.shear.isEmpty() ? "The shear that was entered is 0: nothing was specified." : "The view setups have the shear that was entered: nothing to do." );
			return null;
		}

		if ( !confirm( data, plan, specification ) )
			return null;

		return specification;
	}

	/**
	 * Asks for the values of the shear: once for all view setups, or once per angle; in pixels per plane (with the
	 * plane spacing), or as stage step and angle, from which the shear of every view setup follows with its own pixel
	 * size ({@link ShearResave#putShear}, {@link ShearResave#putStageScan}).
	 *
	 * @param setups - the view setups the shear is entered for, ordered
	 * @param mode - 0 = pixels per plane, 1 = stage step and angle (see {@link #modes})
	 * @param perAngle - whether the values are entered per angle instead of once for all view setups
	 * @param shear - view setup id to the shear (sx, sy), is filled; view setups with a shear of 0 get no entry
	 * @param planeSpacing - view setup id to the plane spacing, is filled
	 * @return false if the dialog was cancelled or the values cannot be used
	 */
	public static boolean queryValues( final List< ViewSetup > setups, final int mode, final boolean perAngle, final Map< Integer, double[] > shear, final Map< Integer, Double > planeSpacing )
	{
		return queryValues( setups, mode, perAngle ? PER_ANGLE : ALL_VIEWS, shear, planeSpacing );
	}

	/** how the values of the shear are entered: once for all view setups, once per angle, or for every view setup */
	public static final int ALL_VIEWS = 0, PER_ANGLE = 1, PER_VIEW_SETUP = 2;

	/**
	 * Asks for the values of the shear, see {@link #queryValues(List, int, boolean, Map, Map)}.
	 *
	 * @param setups - the view setups the shear is entered for, ordered
	 * @param mode - 0 = pixels per plane, 1 = stage step and angle (see {@link #modes})
	 * @param grouping - {@link #ALL_VIEWS}, {@link #PER_ANGLE} or {@link #PER_VIEW_SETUP}: the groups of view setups
	 * 		that get one set of values (one row of fields each, never more rows than groups)
	 * @param shear - view setup id to the shear (sx, sy), is filled; view setups with a shear of 0 get no entry
	 * @param planeSpacing - view setup id to the plane spacing, is filled
	 * @return false if the dialog was cancelled or the values cannot be used
	 */
	public static boolean queryValues( final List< ViewSetup > setups, final int mode, final int grouping, final Map< Integer, double[] > shear, final Map< Integer, Double > planeSpacing )
	{
		final boolean perAngle = grouping == PER_ANGLE;

		// the groups of view setups the values are entered for, with the suffix of their dialog fields (macro keys)
		final LinkedHashMap< String, List< ViewSetup > > groups = new LinkedHashMap<>();

		if ( perAngle )
		{
			final boolean uniqueNames =
					setups.stream().map( vs -> key( vs.getAngle().getName() ) ).distinct().count() == setups.stream().map( vs -> vs.getAngle().getId() ).distinct().count();

			for ( final ViewSetup vs : setups )
				groups.computeIfAbsent( "_angle_" + ( uniqueNames ? key( vs.getAngle().getName() ) : "id" + vs.getAngle().getId() ), k -> new ArrayList<>() ).add( vs );
		}
		else if ( grouping == PER_VIEW_SETUP )
		{
			for ( final ViewSetup vs : setups )
				groups.computeIfAbsent( "_setup_" + vs.getId(), k -> new ArrayList<>() ).add( vs );
		}
		else
		{
			groups.put( "", setups );
		}

		final String unit = setups.get( 0 ).hasVoxelSize() ? setups.get( 0 ).getVoxelSize().unit() : "unit of the voxel size";

		final GenericDialogPlus gd = new GenericDialogPlus( "Shear of the stage-scanned stacks" );

		for ( final Map.Entry< String, List< ViewSetup > > group : groups.entrySet() )
		{
			final String suffix = group.getKey();

			if ( perAngle )
				gd.addMessage( "Angle " + group.getValue().get( 0 ).getAngle().getName() + " (" + group.getValue().size() + " view setup" + ( group.getValue().size() == 1 ? "" : "s" ) + ")", new Font( Font.SANS_SERIF, Font.BOLD, 13 ) );
			else if ( grouping == PER_VIEW_SETUP )
				gd.addMessage( "View setup " + group.getValue().get( 0 ).getId() + " (" + describe( group.getValue().get( 0 ) ) + ")", new Font( Font.SANS_SERIF, Font.BOLD, 13 ) );

			if ( mode == 0 )
			{
				gd.addNumericField( "Shear_X" + suffix + " (pixels per plane)", defaultShearX, 4 );
				gd.addNumericField( "Shear_Y" + suffix + " (pixels per plane)", defaultShearY, 4 );
				gd.addNumericField( "Plane_spacing" + suffix + " (new z voxel size in " + unit + ", 0 = keep)", defaultPlaneSpacing, 4 );
			}
			else
			{
				gd.addNumericField( "Stage_step" + suffix + " (between two planes, in " + unit + ")", defaultStageStep, 4 );
				gd.addNumericField( "Scan_angle" + suffix + " (degrees between scan direction and optical axis)", defaultScanAngle, 3 );
				gd.addChoice( "Shear_along" + suffix, axes, axes[ defaultAxis ] );
			}
		}

		gd.addMessage(
				"The shear says where a pixel belongs: raw pixel (x, y, z) at x + shear x z (the same for y). A structure that stands still moves by\n" +
				"-shear pixels from plane to plane in the raw stack; a negative shear (or stage step) is for the opposite scan direction.\n" +
				( mode == 0
						? "The plane spacing is the distance of two planes along the optical axis (not the stage step); it becomes the z voxel size.\n"
						: "Shear = stage step x sin( angle ) / pixel size of each view; plane spacing = stage step x cos( angle ), it becomes the z voxel size.\n" ) +
				"A shear of 0 (a stage step or an angle of 0) leaves views unsheared.", GUIHelper.smallStatusFont );

		if ( groups.size() > 5 )
			GUIHelper.addScrollBars( gd );

		gd.showDialog();

		if ( gd.wasCanceled() )
			return false;

		for ( final List< ViewSetup > group : groups.values() )
		{
			if ( mode == 0 )
			{
				final double shearX = defaultShearX = gd.getNextNumber();
				final double shearY = defaultShearY = gd.getNextNumber();
				final double spacing = defaultPlaneSpacing = gd.getNextNumber();

				if ( !Double.isFinite( shearX ) || !Double.isFinite( shearY ) )
				{
					IOFunctions.println( "ERROR: the shear must be a number, but is (" + shearX + ", " + shearY + ")." );
					return false;
				}

				ShearResave.putShear( shear, planeSpacing, group, shearX, shearY, spacing );
			}
			else
			{
				final double stageStep = defaultStageStep = gd.getNextNumber();
				final double angle = defaultScanAngle = gd.getNextNumber();
				final int axis = defaultAxis = gd.getNextChoiceIndex();

				final String error = ShearResave.putStageScan( shear, planeSpacing, group, stageStep, angle, axis );

				if ( error != null )
				{
					IOFunctions.println( "ERROR: " + error );
					return false;
				}
			}
		}

		return true;
	}

	/**
	 * Shows what a specification means and asks to confirm. If views that become sheared have content that is not
	 * kept, the dialog lists it and has the checkbox {@code Drop_existing_content}; run by a macro, the macro needs
	 * that key, and without a display the specification needs {@link Specification#dropExistingContent}.
	 *
	 * @param data - the dataset
	 * @param plan - what the specification means
	 * @param specification - {@link Specification#dropExistingContent} is set if the user agrees
	 * @return whether to go on
	 */
	public static boolean confirm( final SpimData2 data, final Plan plan, final Specification specification )
	{
		final List< ViewSetup > all = data.getSequenceDescription().getViewSetupsOrdered();
		final List< String > lines = new ArrayList<>( ShearResave.describe( all, plan.becomeSheared, plan.planeSpacing ) );

		for ( final Map.Entry< Integer, double[] > e : plan.change.entrySet() )
		{
			final Shear old = Shear.of( data.getSequenceDescription().getViewSetups().get( e.getKey() ) );

			lines.add( "View setup " + e.getKey() + ": the shear (" + old.getShearX() + ", " + old.getShearY() + ") px per plane becomes (" + e.getValue()[ 0 ] + ", " + e.getValue()[ 1 ] + ")" );
		}

		final List< String > content = plan.becomeSheared.isEmpty() ? new ArrayList<>() : ShearResave.existingContent( data, viewsOf( data, plan.becomeSheared.keySet() ), plan.becomeSheared.keySet() );

		if ( content.isEmpty() )
			specification.dropExistingContent = false;

		// run by a macro (with or without a display): nothing to confirm, but content is only dropped with the key
		final String macroOptions = Macro.getOptions();

		if ( macroOptions != null )
		{
			if ( content.isEmpty() || ( " " + macroOptions.toLowerCase() + " " ).contains( " drop_existing_content " ) )
			{
				specification.dropExistingContent = !content.isEmpty();
				return true;
			}

			IOFunctions.println( "ERROR: the views that become sheared have content that refers to their unsheared images and is not kept: " + String.join( "; ", content ) +
					". Add the key 'drop_existing_content' to the macro to specify the shear without it." );
			return false;
		}

		if ( GraphicsEnvironment.isHeadless() )
			return content.isEmpty() || specification.dropExistingContent;

		final GenericDialogPlus gd = new GenericDialogPlus( "Specify Shear" );

		gd.addMessage( "The views will be sheared as follows:", new Font( Font.SANS_SERIF, Font.BOLD, 13 ) );
		gd.addMessage( lines.stream().limit( 12 ).collect( Collectors.joining( "\n" ) ) + ( lines.size() > 12 ? "\n... (" + ( lines.size() - 12 ) + " more, see the log)" : "" ), GUIHelper.smallStatusFont );

		if ( !content.isEmpty() )
		{
			gd.addMessage( "The views that become sheared have content that refers to their unsheared images. It is NOT kept:\n \n" + String.join( "\n", content ) );
			gd.addCheckbox( "Drop_existing_content", false );
		}

		gd.addMessage( "The dataset changes in memory only; save it to keep the shear.", GUIHelper.smallStatusFont );

		gd.showDialog();

		if ( gd.wasCanceled() )
			return false;

		if ( !content.isEmpty() )
		{
			if ( !gd.getNextBoolean() )
			{
				IOFunctions.println( "The shear was not specified: the views have content that would not be kept (" + String.join( "; ", content ) + ")." );
				return false;
			}

			specification.dropExistingContent = true;
		}

		return true;
	}

	/** angle, channel, illumination and tile of a view setup */
	private static String describe( final ViewSetup setup )
	{
		return "angle " + setup.getAngle().getName() + ", channel " + setup.getChannel().getName() + ", illumination " + setup.getIllumination().getName() + ", tile " + setup.getTile().getName();
	}

	/** a text as part of a dialog field name (macro key): letters, digits and underscores */
	private static String key( final String name )
	{
		return name == null ? "" : name.trim().replaceAll( "[^A-Za-z0-9]+", "_" );
	}
}
