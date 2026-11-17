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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewTransform;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.FinalDimensions;
import net.imglib2.realtransform.AffineGet;
import net.imglib2.realtransform.AffineTransform3D;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.WrappedImgLoaders;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.CorrespondingInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.MissingInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPointLists;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.VirtualFilteredInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunction;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;

/**
 * Re-validates the integer shears of sheared (stage-scanned) views: a check, and an explicit "re-round" action.
 *
 * <h2>Why</h2>
 * The image of a sheared view is its raw stack with plane z shifted by {@code n * z} whole pixels, {@code n} = the
 * nominal shear of the view setup rounded ({@link ShearGeometry}); the rest, the leftover, is in the view's transforms.
 * The nominal shear is what the dataset was defined with. A registration may find that the true shear is another: it
 * then puts the difference into the transforms, the pixel grid stays as it is. As long as the leftover stays small that
 * is all there is to it. Once it exceeds about 1 pixel per plane, neighbouring planes of the image no longer line up:
 * interpolation between them blurs, and detection sees tilted objects. The same holds, grossly, if the shear was entered
 * with the wrong sign.
 *
 * <h2>The check</h2>
 * {@link #measure(BasicViewSetup, ViewId, AffineGet)} gives the leftover shear, in pixels per plane, that the CURRENT whole transform of a
 * view implies ({@link #leftover(AffineGet)}: from the linear part of the model only, so it does not depend on how the
 * list of transforms is built), {@link #check(AbstractSpimData, Collection, double, boolean)} logs it for views and
 * warns above a limit ({@link #defaultMaxLeftover}, 1 px per plane). {@link #checkAfterRegistration} is the short form
 * for code that has just registered views (it is not called by the registration yet).
 *
 * <h2>The re-round</h2>
 * {@link #reRound(SpimData2, Collection, Map, boolean, double)} gives view setups a new nominal shear, by default the
 * true shear their current transforms imply, and converts everything that refers to the old pixel grid. No image data
 * is touched: the integer shear is only a parameter of the lazy re-indexing of the image loader. Per view setup (a view
 * setup has one shear, so all its timepoints are converted):
 * <ul>
 * <li><b>the shear attribute</b> of the view setup: the new nominal shear (the raw size stays),</li>
 * <li><b>the size</b> of the view setup: the canvas of the new integer shear,</li>
 * <li><b>the calibration</b> (the oldest transformation, the first that is applied to the pixels) of every view: it is
 * multiplied from the right by the whole-pixel map from the new to the old canvas, so that <b>the view's total
 * transform is unchanged</b>: every raw pixel stays where it was in the world. (See below for the one exception.)</li>
 * <li><b>the stored interest points</b> of every view: exactly, {@code X' = X + (n' - n) * Z + (offset' - offset)},
 * likewise in y, a whole-pixel shift per plane. Ids, attributes, correspondences, the labels' parameters and stored
 * embeddings (they refer to point ids) stay; filtered labels follow their base label. They wait in memory for the
 * save of the dataset, as all changes of interest points do.</li>
 * <li><b>the image loader</b> ({@link ShearViewerImgLoader#reset()}) serves the new canvas from then on; images that
 * were opened before (a running BigDataViewer) still show the old one.</li>
 * </ul>
 * Decisions for what the design leaves "to define":
 * <ul>
 * <li><b>PSFs</b> of the views are stored on the old pixel grid and cannot be converted without resampling: they are
 * dropped from the dataset with a log line (their files are not deleted). Extract them again.</li>
 * <li><b>Interest points detected on a badly sheared grid are not converted but dropped</b> (with their filtered
 * labels and the correspondences of other views that point to them): if the old pixel grid was off by more than
 * {@code maxLeftoverForPoints} pixels per plane ({@link #defaultMaxLeftoverForPoints}, 2), as it is under a wrong
 * sign, the detection that made them saw smeared structures. The log says that they must be detected again.</li>
 * <li>If the integer shear and the canvas offset do not change (e.g. 3.4 to 2.6), only the attribute changes (and,
 * through it, the integer shears of the coarser pyramid levels); points and PSFs stay as they are.</li>
 * <li>A view setup with several timepoints gets, by default, the mean of the true shears of its views.</li>
 * <li>Bounding boxes, stitching results, intensity coefficients, masks and the action history are not touched: they
 * are in world coordinates or refer to the raw stack.</li>
 * </ul>
 *
 * <h2>A shear that was entered wrongly</h2>
 * Keeping the total transform is right when the transforms already know the true shear (a registration, or a manual
 * transformation, corrected it): the re-round then only moves the pixel grid to where the data is. It is not what
 * corrects a shear that was simply entered wrongly (e.g. with the wrong sign) and that nothing has corrected: the
 * transforms of such a view say what the wrong shear says, and the check has nothing to complain about. For that case
 * the re-round can instead <b>rebuild the leftover of the calibration for the new shear</b>
 * ({@code newShearIsTrue}): the transformation of the deskewed stack is kept, the raw pixels move in the world by the
 * difference of the two shears, exactly as if the dataset had been defined with the new shear. This goes beyond the
 * design, which only describes the case above; it is never the default.
 */
public class ShearValidation
{
	/**
	 * The leftover shear, in pixels per plane, above which the check warns: neighbouring planes of the image no longer
	 * line up for the interpolation.
	 */
	public static double defaultMaxLeftover = 1.0;

	/**
	 * How far off, in pixels per plane, the old pixel grid of a view may have been for its stored interest points to be
	 * converted by the re-round. Above it they are dropped and have to be detected again (the detection saw smeared
	 * structures, as under a wrong sign of the shear).
	 */
	public static double defaultMaxLeftoverForPoints = 2.0;

	/** the check logs one line per view up to this number of sheared views, beyond it only the views above the limit */
	public static int maxViewsLogged = 50;

	private ShearValidation() {}

	/**
	 * What the current transform of a sheared view implies about its shear.
	 */
	public static class Measured
	{
		/** the view */
		public final ViewId view;

		/** the nominal shear (sx, sy) of the view setup in raw pixels per plane */
		public final double[] nominalShear;

		/** the integer shear (nx, ny) of level 0: by how many pixels the image loader shifts each plane */
		public final long[] integerShear;

		/**
		 * the leftover shear (lx, ly) in pixels per plane that the whole transform of the view implies: its true shear
		 * minus the integer shear
		 */
		public final double[] leftover;

		Measured( final ViewId view, final double[] nominalShear, final long[] integerShear, final double[] leftover )
		{
			this.view = view;
			this.nominalShear = nominalShear;
			this.integerShear = integerShear;
			this.leftover = leftover;
		}

		/** @return the shear (sx, sy) in raw pixels per plane that the transform of the view implies: integer shear + leftover */
		public double[] trueShear()
		{
			return new double[] { integerShear[ 0 ] + leftover[ 0 ], integerShear[ 1 ] + leftover[ 1 ] };
		}

		/** @return the larger magnitude of the leftover of the two axes, in pixels per plane (NaN if it could not be measured) */
		public double maxLeftover()
		{
			return max( leftover );
		}

		/**
		 * @param maxLeftover - a limit in pixels per plane
		 * @return whether the leftover of an axis is above the limit (or could not be measured)
		 */
		public boolean exceeds( final double maxLeftover )
		{
			return !( maxLeftover() <= maxLeftover );
		}

		@Override
		public String toString()
		{
			return Group.pvid( view ) + ": leftover shear (" + rounded( leftover[ 0 ] ) + ", " + rounded( leftover[ 1 ] ) + ") px per plane" +
					" [nominal shear (" + nominalShear[ 0 ] + ", " + nominalShear[ 1 ] + "), integer shear (" + integerShear[ 0 ] + ", " + integerShear[ 1 ] + ")" +
					", true shear (" + rounded( trueShear()[ 0 ] ) + ", " + rounded( trueShear()[ 1 ] ) + ")]";
		}
	}

	/**
	 * What the re-round did to one view setup.
	 */
	public static class ReRounded
	{
		/** the id of the view setup */
		public final int setupId;

		/** the nominal shear (sx, sy) before and after */
		public final double[] oldShear, newShear;

		/** the integer shear (nx, ny) of level 0 before and after */
		public final long[] oldIntegerShear, newIntegerShear;

		/** the size of the view setup (the canvas of level 0) before and after */
		public final long[] oldSize, newSize;

		/** whether the pixel grid of level 0 changed (integer shear or canvas offset) */
		public final boolean gridChanged;

		/** whether the leftover of the calibration was rebuilt for the new shear (the geometry changed), see the class description */
		public final boolean calibrationRebuilt;

		/** the views (timepoints) whose calibration was converted */
		public final List< ViewId > views = new ArrayList<>();

		/** the number of interest point lists (view and label) whose points were converted */
		public int listsConverted = 0;

		/** the views whose interest points were dropped (the old pixel grid was too far off), with the labels */
		public final Map< ViewId, Set< String > > pointsDropped = new TreeMap<>();

		/** the views whose PSF was dropped */
		public final List< ViewId > psfsDropped = new ArrayList<>();

		ReRounded( final int setupId, final ShearGeometry before, final ShearGeometry after, final boolean gridChanged, final boolean calibrationRebuilt )
		{
			this.setupId = setupId;
			this.oldShear = before.shear();
			this.newShear = after.shear();
			this.oldIntegerShear = before.level0().integerShear();
			this.newIntegerShear = after.level0().integerShear();
			this.oldSize = before.level0().canvasSize();
			this.newSize = after.level0().canvasSize();
			this.gridChanged = gridChanged;
			this.calibrationRebuilt = calibrationRebuilt;
		}

		@Override
		public String toString()
		{
			return "view setup " + setupId + ": nominal shear (" + oldShear[ 0 ] + ", " + oldShear[ 1 ] + ") -> (" + newShear[ 0 ] + ", " + newShear[ 1 ] + ") px per plane" +
					", integer shear (" + oldIntegerShear[ 0 ] + ", " + oldIntegerShear[ 1 ] + ") -> (" + newIntegerShear[ 0 ] + ", " + newIntegerShear[ 1 ] + ")" +
					", size " + Arrays.toString( oldSize ) + " -> " + Arrays.toString( newSize );
		}
	}

	/**
	 * The leftover shear that a transform implies for the image it places in the world: by how many pixels of x and of
	 * y the content of the image is displaced from one plane to the next against its pixel grid. It is 0 for an image
	 * whose z axis is mapped perpendicular to its xy planes, whatever its position, orientation and scaling.
	 *
	 * <p>
	 * It is taken from the linear part {@code A = (a1 a2 a3)} of the transform alone, by a QR decomposition
	 * (Gram-Schmidt) that keeps the image of the x axis as the reference direction: {@code q1 = a1 / |a1|}, q2 = the part
	 * of a2 perpendicular to q1, normalised. The image of the z axis is then written in the two pixel axes and the
	 * normal of the planes, {@code a3 = lx * a1 + ly * a2 + (the part along the normal)}: (lx, ly) is the leftover. For
	 * the model of a sheared view (canvas pixels to world) it is the true shear of the raw stack minus the integer shear
	 * of the canvas; for a view whose transforms are the calibration of {@link ViewCalibration} followed by
	 * translations, rotations and uniform scalings it is exactly the leftover of {@link ShearGeometry#leftover()}.
	 * </p>
	 *
	 * @param pixelsToWorld - the transform of the pixels of an image, e.g. the model of a view
	 * @return the leftover shear (lx, ly) in pixels (of x, of y) per plane; NaN if the x and y axes of the image are
	 * 		mapped to the same direction or to nothing
	 */
	public static double[] leftover( final AffineGet pixelsToWorld )
	{
		final double[][] a = new double[ 3 ][ 3 ];

		for ( int c = 0; c < 3; ++c )
			for ( int r = 0; r < 3; ++r )
				a[ c ][ r ] = pixelsToWorld.get( r, c );

		// q1 = a1 / |a1|
		final double r11 = Math.sqrt( dot( a[ 0 ], a[ 0 ] ) );

		if ( !( r11 > 0 ) )
			return new double[] { Double.NaN, Double.NaN };

		final double[] q1 = new double[] { a[ 0 ][ 0 ] / r11, a[ 0 ][ 1 ] / r11, a[ 0 ][ 2 ] / r11 };

		// q2 = the part of a2 that is perpendicular to q1, normalised
		final double r12 = dot( q1, a[ 1 ] );
		final double[] q2 = new double[] { a[ 1 ][ 0 ] - r12 * q1[ 0 ], a[ 1 ][ 1 ] - r12 * q1[ 1 ], a[ 1 ][ 2 ] - r12 * q1[ 2 ] };
		final double r22 = Math.sqrt( dot( q2, q2 ) );

		if ( !( r22 > 1e-12 * Math.sqrt( dot( a[ 1 ], a[ 1 ] ) ) ) )
			return new double[] { Double.NaN, Double.NaN };

		for ( int d = 0; d < 3; ++d )
			q2[ d ] /= r22;

		// a3 = r13 * q1 + r23 * q2 + r33 * q3 = lx * a1 + ly * a2 + r33 * q3
		final double r13 = dot( q1, a[ 2 ] );
		final double r23 = dot( q2, a[ 2 ] );

		final double ly = r23 / r22;
		final double lx = ( r13 - ly * r12 ) / r11;

		return new double[] { lx, ly };
	}

	/**
	 * @param registration - the registration of a view (it is not changed)
	 * @return its whole transform, pixels of the view to world: the product of its list of transforms
	 */
	public static AffineTransform3D model( final ViewRegistration registration )
	{
		final AffineTransform3D model = new AffineTransform3D();

		for ( final ViewTransform transform : registration.getTransformList() )
			model.concatenate( transform.asAffine3D() );

		return model;
	}

	/**
	 * What a transform of a sheared view implies about its shear.
	 *
	 * @param setup - the view setup of the view
	 * @param view - the view (for the result and messages)
	 * @param model - the whole transform of the view, pixels of its image (the level-0 canvas) to world
	 * @return the leftover shear the transform implies, or null if the view setup is not sheared
	 */
	public static Measured measure( final BasicViewSetup setup, final ViewId view, final AffineGet model )
	{
		final ShearGeometry geometry = ShearGeometry.of( setup );

		if ( geometry == null )
			return null;

		return new Measured( new ViewId( view.getTimePointId(), view.getViewSetupId() ), geometry.shear(), geometry.level0().integerShear(), leftover( model ) );
	}

	/**
	 * What the current registration of a view implies about its shear.
	 *
	 * @param data - the dataset
	 * @param view - a view
	 * @return the leftover shear its whole transform implies, or null if the view is not sheared or has no registration
	 */
	public static Measured measure( final AbstractSpimData< ? > data, final ViewId view )
	{
		final BasicViewSetup setup = data.getSequenceDescription().getViewSetups().get( view.getViewSetupId() );
		final ViewRegistration registration = data.getViewRegistrations().getViewRegistrations().get( view );

		if ( setup == null || registration == null )
			return null;

		return measure( setup, view, model( registration ) );
	}

	/**
	 * The check with the default limit ({@link #defaultMaxLeftover}), one line per view.
	 *
	 * @param data - the dataset
	 * @param views - the views to check, null = all views of the dataset
	 * @return what was measured for the sheared views among them, in the order of the views
	 */
	public static List< Measured > check( final AbstractSpimData< ? > data, final Collection< ? extends ViewId > views )
	{
		return check( data, views, defaultMaxLeftover, true );
	}

	/**
	 * The check: logs, for the sheared views among the given ones, the leftover shear in pixels per plane that their
	 * current registration implies, and a warning for every view above the limit. Nothing is changed.
	 *
	 * @param data - the dataset
	 * @param views - the views to check, null = all views of the dataset; views that are missing, not sheared or have
	 * 		no registration are skipped
	 * @param maxLeftover - the limit in pixels per plane above which a view gets a warning
	 * @param verbose - whether to log a line for every sheared view (up to {@link #maxViewsLogged} views; the views above
	 * 		the limit and a summary are always logged)
	 * @return what was measured for the sheared views, sorted by view
	 */
	public static List< Measured > check( final AbstractSpimData< ? > data, final Collection< ? extends ViewId > views, final double maxLeftover, final boolean verbose )
	{
		final List< Measured > measured = measure( data, views );

		if ( measured.isEmpty() )
		{
			if ( verbose )
				IOFunctions.println( "(" + new Date( System.currentTimeMillis() ) + "): Shear check: none of the views is sheared (stage-scanned)." );

			return measured;
		}

		int above = 0;
		double max = 0;
		boolean unmeasured = false;

		for ( final Measured m : measured )
		{
			final boolean exceeds = m.exceeds( maxLeftover );

			if ( exceeds )
			{
				++above;
				IOFunctions.println( "WARNING: " + m + " is above " + maxLeftover + " px per plane: the planes of its image no longer line up. Re-round its integer shear ('Validate Shear')." );
			}
			else if ( verbose && measured.size() <= maxViewsLogged )
			{
				IOFunctions.println( "Shear check: " + m );
			}

			if ( Double.isNaN( m.maxLeftover() ) )
				unmeasured = true;
			else
				max = Math.max( max, m.maxLeftover() );
		}

		if ( verbose || above > 0 )
			IOFunctions.println( "(" + new Date( System.currentTimeMillis() ) + "): Shear check of " + measured.size() + " sheared view(s): the largest leftover shear is " + rounded( max ) + " px per plane" +
					( unmeasured ? " (it could not be measured for some views, their transforms are degenerate)" : "" ) + ", " +
					( above == 0 ? "no view" : above + " view(s)" ) + " above the limit of " + maxLeftover + " px per plane." );

		return measured;
	}

	/**
	 * The check for code that has just registered views: logs nothing unless a sheared view is above the default limit
	 * ({@link #defaultMaxLeftover}), then a warning per such view and a summary.
	 *
	 * @param data - the dataset
	 * @param views - the views that were registered, null = all views of the dataset
	 * @return the number of sheared views above the limit
	 */
	public static int checkAfterRegistration( final AbstractSpimData< ? > data, final Collection< ? extends ViewId > views )
	{
		int above = 0;

		for ( final Measured m : check( data, views, defaultMaxLeftover, false ) )
			if ( m.exceeds( defaultMaxLeftover ) )
				++above;

		return above;
	}

	/**
	 * @param data - the dataset
	 * @param views - views, null = all views of the dataset
	 * @return what the registrations of the sheared, present views among them imply, sorted by view; nothing is logged
	 */
	public static List< Measured > measure( final AbstractSpimData< ? > data, final Collection< ? extends ViewId > views )
	{
		final Set< ViewId > missing = data.getSequenceDescription().getMissingViews() == null ? null : data.getSequenceDescription().getMissingViews().getMissingViews();

		final ArrayList< ViewId > sorted = new ArrayList<>();

		for ( final ViewId view : views == null ? data.getSequenceDescription().getViewDescriptions().keySet() : views )
			sorted.add( new ViewId( view.getTimePointId(), view.getViewSetupId() ) );

		Collections.sort( sorted );

		final ArrayList< Measured > measured = new ArrayList<>();

		for ( final ViewId view : sorted )
		{
			if ( missing != null && missing.contains( view ) )
				continue;

			final Measured m = measure( data, view );

			if ( m != null )
				measured.add( m );
		}

		return measured;
	}

	/**
	 * The shear a view setup is re-rounded to by default: the true shear that the current registrations of its views
	 * imply (integer shear + measured leftover), the mean over its timepoints.
	 *
	 * @param data - the dataset
	 * @param setupId - the id of a sheared view setup
	 * @return the shear (sx, sy) in raw pixels per plane; null if the view setup is not sheared, has no view with a
	 * 		registration, or the shear of one of them cannot be measured
	 */
	public static double[] trueShear( final AbstractSpimData< ? > data, final int setupId )
	{
		final ArrayList< ViewId > views = new ArrayList<>();

		for ( final ViewId view : data.getSequenceDescription().getViewDescriptions().keySet() )
			if ( view.getViewSetupId() == setupId )
				views.add( view );

		final List< Measured > measured = measure( data, views );

		if ( measured.isEmpty() )
			return null;

		final double[] shear = new double[ 2 ];

		for ( final Measured m : measured )
		{
			if ( Double.isNaN( m.maxLeftover() ) )
				return null;

			shear[ 0 ] += m.trueShear()[ 0 ] / measured.size();
			shear[ 1 ] += m.trueShear()[ 1 ] / measured.size();
		}

		// one view: exactly its true shear
		return measured.size() == 1 ? measured.get( 0 ).trueShear() : shear;
	}

	/**
	 * The view setups whose views are above a limit: what the re-round is meant for.
	 *
	 * @param measured - what {@link #check} returned
	 * @param maxLeftover - the limit in pixels per plane
	 * @return the ids of the view setups with at least one view above the limit, sorted
	 */
	public static List< Integer > setupsAbove( final Collection< Measured > measured, final double maxLeftover )
	{
		final TreeSet< Integer > setups = new TreeSet<>();

		for ( final Measured m : measured )
			if ( m.exceeds( maxLeftover ) )
				setups.add( m.view.getViewSetupId() );

		return new ArrayList<>( setups );
	}

	/**
	 * The re-round to the true shear: gives view setups the shear that their current registrations imply as their
	 * nominal shear, keeping the total transform of every view, with the default limit for the interest points
	 * ({@link #defaultMaxLeftoverForPoints}). See {@link #reRound(SpimData2, Collection, Map, boolean, double)}.
	 *
	 * @param data - the dataset, it is changed in memory
	 * @param setupIds - the ids of the sheared view setups to re-round
	 * @return what was done per view setup
	 */
	public static List< ReRounded > reRound( final SpimData2 data, final Collection< Integer > setupIds )
	{
		return reRound( data, setupIds, null, false, defaultMaxLeftoverForPoints );
	}

	/**
	 * The re-round: gives view setups a new nominal shear and converts everything that refers to their old pixel grid,
	 * see the class description. The dataset is changed in memory, nothing is written (save the dataset afterwards),
	 * no image data is touched. Everything is checked and read before anything is changed; if something is wrong an
	 * exception is thrown and the dataset is as it was.
	 *
	 * @param data - the dataset
	 * @param setupIds - the ids of the view setups to re-round, all of them sheared (all their timepoints are converted)
	 * @param newShears - view setup id to the new nominal shear (sx, sy) in raw pixels per plane; null, or no entry for a
	 * 		view setup = the true shear its current registrations imply ({@link #trueShear})
	 * @param newShearIsTrue - false (the rule): the total transform of every view is kept, every raw pixel stays where
	 * 		it is in the world. true: the leftover of the calibration is rebuilt for the new shear instead, the views
	 * 		change their geometry by the difference of the two shears; to correct a shear that was entered wrongly (e.g.
	 * 		with the wrong sign) and that no registration has corrected. See the class description.
	 * @param maxLeftoverForPoints - how far off, in pixels per plane, the old pixel grid of a view may have been for its
	 * 		interest points to be converted; above it they are dropped ({@link #defaultMaxLeftoverForPoints})
	 * @return what was done per view setup, in the order of their ids
	 * @throws IllegalArgumentException if a view setup does not exist, is not sheared, or its new shear is not finite or
	 * 		cannot be measured
	 */
	public static List< ReRounded > reRound(
			final SpimData2 data,
			final Collection< Integer > setupIds,
			final Map< Integer, double[] > newShears,
			final boolean newShearIsTrue,
			final double maxLeftoverForPoints )
	{
		final Map< Integer, ? extends ViewSetup > setups = data.getSequenceDescription().getViewSetups();

		// ---- plan: nothing is changed in here ----
		final ArrayList< Plan > plans = new ArrayList<>();

		for ( final int setupId : new TreeSet<>( setupIds ) )
		{
			final BasicViewSetup setup = setups.get( setupId );

			if ( setup == null )
				throw new IllegalArgumentException( "View setup " + setupId + " does not exist." );

			final Shear shear = Shear.of( setup );

			if ( shear == null )
				throw new IllegalArgumentException( "View setup " + setupId + " is not sheared (stage-scanned), there is no shear to re-round." );

			double[] s = newShears == null ? null : newShears.get( setupId );

			if ( s == null )
			{
				s = trueShear( data, setupId );

				if ( s == null )
					throw new IllegalArgumentException( "The true shear of view setup " + setupId + " cannot be measured (it has no view with a registration, or their transforms are degenerate); give its new shear." );
			}

			if ( s.length != 2 || !Double.isFinite( s[ 0 ] ) || !Double.isFinite( s[ 1 ] ) )
				throw new IllegalArgumentException( "The new shear of view setup " + setupId + " is not a finite shear (sx, sy): " + Arrays.toString( s ) + "." );

			plans.add( plan( data, setup, shear.geometry(), new ShearGeometry( s[ 0 ], s[ 1 ], shear.getRawSize() ), newShearIsTrue, maxLeftoverForPoints ) );
		}

		// ---- apply ----
		final ArrayList< ReRounded > results = new ArrayList<>();
		final Map< String, List< ViewId > > drop = new LinkedHashMap<>();

		for ( final Plan plan : plans )
		{
			final ReRounded result = plan.result;

			// the calibration of every view
			for ( final Map.Entry< ViewRegistration, ViewTransform > e : plan.calibrations.entrySet() )
			{
				final ViewRegistration registration = e.getKey();
				final List< ViewTransform > list = registration.getTransformList();

				if ( list.isEmpty() )
					list.add( e.getValue() );
				else
					list.set( list.size() - 1, e.getValue() );

				registration.updateModel();
			}

			// the interest points: converted in place, with their correspondences as they are
			for ( final Map.Entry< InterestPoints, List< InterestPoint > > e : plan.points.entrySet() )
			{
				e.getKey().setInterestPoints( e.getValue() );
				e.getKey().setCorrespondingInterestPoints( plan.correspondences.get( e.getKey() ) );
			}

			for ( final Map.Entry< ViewId, Set< String > > e : result.pointsDropped.entrySet() )
				for ( final String label : e.getValue() )
					drop.computeIfAbsent( label, l -> new ArrayList<>() ).add( e.getKey() );

			// the PSFs
			for ( final ViewId view : result.psfsDropped )
				data.getPointSpreadFunctions().getPointSpreadFunctions().remove( view );

			// the shear and the size of the view setup (and of the view setup the image loader reads, if it is another)
			final ArrayList< ViewSetup > all = new ArrayList<>( setups.values() );
			final ViewSetup setup = setups.get( result.setupId );
			final Shear newShear = Shear.assign( all, setup, result.newShear[ 0 ], result.newShear[ 1 ], plan.after.rawSize() );

			setup.setSize( new FinalDimensions( result.newSize ) );

			final ShearViewerImgLoader loader = WrappedImgLoaders.find( data.getSequenceDescription().getImgLoader(), ShearViewerImgLoader.class );

			if ( loader != null )
			{
				final BasicViewSetup loaderSetup = loader.getSequenceDescription().getViewSetups().get( result.setupId );

				if ( loaderSetup != null && loaderSetup != setup )
				{
					Shear.set( loaderSetup, newShear );

					if ( loaderSetup instanceof ViewSetup )
						( ( ViewSetup ) loaderSetup ).setSize( new FinalDimensions( result.newSize ) );
				}
			}

			results.add( result );
		}

		// interest points that are not converted: out of the dataset, with what points to them
		if ( !drop.isEmpty() )
			MissingInterestPoints.remove( data, drop );

		// the image loader serves the new canvases from now on
		final ShearViewerImgLoader loader = WrappedImgLoaders.find( data.getSequenceDescription().getImgLoader(), ShearViewerImgLoader.class );

		if ( loader != null && !results.isEmpty() )
			loader.reset();
		else if ( !results.isEmpty() )
			IOFunctions.println( "WARNING: the dataset has sheared view setups, but its image loader is not the loader of sheared views (ShearViewerImgLoader); the images do not follow the new shear." );

		for ( final Plan plan : plans )
			plan.log( maxLeftoverForPoints );

		return results;
	}

	/** what is going to be done to one view setup, with everything that had to be read for it */
	private static class Plan
	{
		ShearGeometry before, after;
		ReRounded result;

		/** per registration of a view of the view setup the new oldest transformation */
		final Map< ViewRegistration, ViewTransform > calibrations = new LinkedHashMap<>();

		/** per list whose points are converted: the new points, and its correspondences as they are */
		final Map< InterestPoints, List< InterestPoint > > points = new LinkedHashMap<>();
		final Map< InterestPoints, Collection< CorrespondingInterestPoints > > correspondences = new HashMap<>();

		/** how far off the old pixel grid was for the views whose points are dropped, and lists that could not be read */
		final Map< ViewId, Double > offBy = new TreeMap<>();
		final List< String > unreadable = new ArrayList<>();

		void log( final double maxLeftoverForPoints )
		{
			IOFunctions.println( "(" + new Date( System.currentTimeMillis() ) + "): Re-rounded the shear of " + result + " (" + result.views.size() + " view(s))." );

			if ( result.calibrationRebuilt )
				IOFunctions.println( "The leftover of the calibration was rebuilt for the new shear: the views of view setup " + result.setupId + " changed their geometry by the difference of the two shears. " +
						"Registrations, bounding boxes and stitching results that were made with the old shear are kept as they are; register these views again." );

			if ( !result.gridChanged )
			{
				IOFunctions.println( "The integer shear of view setup " + result.setupId + " did not change: its pixel grid, interest points and PSFs stay as they are." );
				return;
			}

			if ( result.listsConverted > 0 )
				IOFunctions.println( "Converted the interest points of " + result.listsConverted + " list(s) of view setup " + result.setupId + " to the new pixel grid (ids, correspondences and embeddings stay)." );

			for ( final Map.Entry< ViewId, Set< String > > e : result.pointsDropped.entrySet() )
				IOFunctions.println( "WARNING: the interest points " + e.getValue() + " of " + Group.pvid( e.getKey() ) + " were NOT converted but removed from the dataset: its old pixel grid was off by " +
						rounded( offBy.get( e.getKey() ) ) + " px per plane (more than " + maxLeftoverForPoints + "), so they were detected on smeared structures. Detect the interest points of this view again." );

			for ( final String list : unreadable )
				IOFunctions.println( "WARNING: " + list );

			if ( !result.psfsDropped.isEmpty() )
				IOFunctions.println( "The PSFs of " + result.psfsDropped.size() + " view(s) of view setup " + result.setupId + " were stored on the old pixel grid and were removed from the dataset (their files are kept); extract them again." );
		}
	}

	private static Plan plan( final SpimData2 data, final BasicViewSetup setup, final ShearGeometry before, final ShearGeometry after, final boolean newShearIsTrue, final double maxLeftoverForPoints )
	{
		final int setupId = setup.getId();
		final ShearGeometry.Level level0 = before.level0(), newLevel0 = after.level0();

		final long[] n = level0.integerShear(), nNew = newLevel0.integerShear();
		final long[] offset = level0.canvasOffset(), offsetNew = newLevel0.canvasOffset();

		final boolean gridChanged = n[ 0 ] != nNew[ 0 ] || n[ 1 ] != nNew[ 1 ] || offset[ 0 ] != offsetNew[ 0 ] || offset[ 1 ] != offsetNew[ 1 ];

		final Plan plan = new Plan();
		plan.before = before;
		plan.after = after;
		plan.result = new ReRounded( setupId, before, after, gridChanged, newShearIsTrue );

		// pixels of the new canvas to pixels of the old canvas, to be applied before the oldest transformation:
		// - the total transform is kept: the whole-pixel map between the two canvases, old = new + (n - n') * z + (offset - offset')
		// - the new shear is the true one: the same with the change of the leftover, (l' - l) = (n - n') + (s' - s)
		final double[] l = level0.leftover(), lNew = newLevel0.leftover();
		final AffineTransform3D newToOld = new AffineTransform3D();

		newToOld.set(
				1.0, 0.0, newShearIsTrue ? lNew[ 0 ] - l[ 0 ] : n[ 0 ] - nNew[ 0 ], offset[ 0 ] - offsetNew[ 0 ],
				0.0, 1.0, newShearIsTrue ? lNew[ 1 ] - l[ 1 ] : n[ 1 ] - nNew[ 1 ], offset[ 1 ] - offsetNew[ 1 ],
				0.0, 0.0, 1.0, 0.0 );

		final boolean transformsChange = gridChanged || ( newShearIsTrue && ( lNew[ 0 ] != l[ 0 ] || lNew[ 1 ] != l[ 1 ] ) );

		// how far off the old pixel grid of each view was: its true shear after the re-round minus the old integer shear
		final Map< ViewId, Double > oldGridLeftover = new HashMap<>();

		for ( final ViewRegistration registration : data.getViewRegistrations().getViewRegistrations().values() )
		{
			if ( registration.getViewSetupId() != setupId )
				continue;

			final ViewId view = new ViewId( registration.getTimePointId(), registration.getViewSetupId() );
			final List< ViewTransform > list = registration.getTransformList();

			plan.result.views.add( view );

			final AffineTransform3D newModel = model( registration );
			newModel.concatenate( newToOld );

			final double[] leftoverAfter = leftover( newModel );
			oldGridLeftover.put( view, max( new double[] { leftoverAfter[ 0 ] + nNew[ 0 ] - n[ 0 ], leftoverAfter[ 1 ] + nNew[ 1 ] - n[ 1 ] } ) );

			if ( !transformsChange )
				continue;

			if ( list.isEmpty() )
			{
				plan.calibrations.put( registration, new ViewTransformAffine( ViewCalibration.NAME, newToOld.copy() ) );
				continue;
			}

			final ViewTransform oldest = list.get( list.size() - 1 );
			final AffineGet calibration = oldest.asAffine3D();
			final AffineTransform3D converted;

			if ( newShearIsTrue && equal( calibration, ViewCalibration.matrix( before, calibration.get( 0, 0 ), calibration.get( 1, 1 ), calibration.get( 2, 2 ) ) ) )
			{
				// the calibration as it is built for a view: built again for the new shear
				converted = ViewCalibration.matrix( after, calibration.get( 0, 0 ), calibration.get( 1, 1 ), calibration.get( 2, 2 ) );
			}
			else
			{
				converted = new AffineTransform3D();
				converted.set( calibration.getRowPackedCopy() );
				converted.concatenate( newToOld );
			}

			plan.calibrations.put( registration, new ViewTransformAffine( oldest.getName(), converted ) );
		}

		Collections.sort( plan.result.views );

		if ( !gridChanged )
			return plan;

		// the interest points: X' = X + (n' - n) * Z + (offset' - offset)
		final double[] shift = new double[] { nNew[ 0 ] - n[ 0 ], nNew[ 1 ] - n[ 1 ] };
		final double[] move = new double[] { offsetNew[ 0 ] - offset[ 0 ], offsetNew[ 1 ] - offset[ 1 ] };

		for ( final Map.Entry< ViewId, ViewInterestPointLists > e : data.getViewInterestPoints().getViewInterestPoints().entrySet() )
		{
			if ( e.getKey().getViewSetupId() != setupId || e.getValue().getHashMap().isEmpty() )
				continue;

			final ViewId view = new ViewId( e.getKey().getTimePointId(), e.getKey().getViewSetupId() );
			final Double offBy = oldGridLeftover.get( view );

			// a view without a registration (or with a degenerate one) cannot be judged: its points are converted
			if ( offBy != null && offBy > maxLeftoverForPoints )
			{
				plan.result.pointsDropped.put( view, new TreeSet<>( e.getValue().getHashMap().keySet() ) );
				plan.offBy.put( view, offBy );
				continue;
			}

			for ( final Map.Entry< String, InterestPoints > list : e.getValue().getHashMap().entrySet() )
			{
				// a filtered label has no points of its own, it follows its base label
				if ( list.getValue() instanceof VirtualFilteredInterestPoints )
					continue;

				final Collection< InterestPoint > points;
				final Collection< CorrespondingInterestPoints > correspondences;

				try
				{
					points = list.getValue().getInterestPointsCopy().values();
					correspondences = list.getValue().getCorrespondingInterestPointsCopy();
				}
				catch ( final RuntimeException ex )
				{
					// a list the dataset names without data: there is nothing to convert
					plan.unreadable.add( "the interest points '" + list.getKey() + "' of " + Group.pvid( view ) + " could not be read and were not converted (" + ex.getMessage() + ")." );
					continue;
				}

				final ArrayList< InterestPoint > converted = new ArrayList<>( points.size() );

				for ( final InterestPoint p : points )
				{
					final double[] x = p.getL();

					converted.add( p.derive( p.getId(), new double[] { x[ 0 ] + shift[ 0 ] * x[ 2 ] + move[ 0 ], x[ 1 ] + shift[ 1 ] * x[ 2 ] + move[ 1 ], x[ 2 ] } ) );
				}

				plan.points.put( list.getValue(), converted );
				plan.correspondences.put( list.getValue(), correspondences );
				++plan.result.listsConverted;
			}
		}

		// the PSFs
		for ( final Map.Entry< ViewId, PointSpreadFunction > e : data.getPointSpreadFunctions().getPointSpreadFunctions().entrySet() )
			if ( e.getKey().getViewSetupId() == setupId )
				plan.result.psfsDropped.add( e.getKey() );

		Collections.sort( plan.result.psfsDropped );

		return plan;
	}

	private static boolean equal( final AffineGet a, final AffineGet b )
	{
		for ( int r = 0; r < 3; ++r )
			for ( int c = 0; c < 4; ++c )
				if ( a.get( r, c ) != b.get( r, c ) )
					return false;

		return true;
	}

	private static double dot( final double[] a, final double[] b )
	{
		return a[ 0 ] * b[ 0 ] + a[ 1 ] * b[ 1 ] + a[ 2 ] * b[ 2 ];
	}

	/** the larger magnitude, NaN if one is NaN */
	private static double max( final double[] v )
	{
		if ( Double.isNaN( v[ 0 ] ) || Double.isNaN( v[ 1 ] ) )
			return Double.NaN;

		return Math.max( Math.abs( v[ 0 ] ), Math.abs( v[ 1 ] ) );
	}

	private static double rounded( final double value )
	{
		return Math.round( value * 10000.0 ) / 10000.0;
	}

	/**
	 * @param data - a dataset
	 * @param views - views, null = all views of the dataset
	 * @return the ids of the sheared view setups of these views, sorted
	 */
	public static List< Integer > shearedSetups( final AbstractSpimData< ? > data, final Collection< ? extends ViewId > views )
	{
		final Map< Integer, ? extends BasicViewSetup > setups = data.getSequenceDescription().getViewSetups();
		final TreeSet< Integer > sheared = new TreeSet<>();

		if ( views == null )
		{
			for ( final BasicViewSetup setup : setups.values() )
				if ( Shear.isSheared( setup ) )
					sheared.add( setup.getId() );
		}
		else
		{
			final HashSet< Integer > seen = new HashSet<>();

			for ( final ViewId view : views )
				if ( seen.add( view.getViewSetupId() ) && Shear.isSheared( setups.get( view.getViewSetupId() ) ) )
					sheared.add( view.getViewSetupId() );
		}

		return new ArrayList<>( sheared );
	}
}
