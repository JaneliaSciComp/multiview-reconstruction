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

import java.awt.Color;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import ij.gui.GenericDialog;
import ij.plugin.PlugIn;
import mpicbg.spim.data.sequence.ViewId;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.queryXML.LoadParseQueryXML;
import net.preibisch.mvrecon.fiji.plugin.util.GUIHelper;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.shear.ShearValidation;

/**
 * "Validate Shear": the check and the re-round of {@link ShearValidation} for the sheared (stage-scanned) views of a
 * dataset. The check logs the leftover shear that the current registration of every view implies; the re-round gives
 * view setups a new nominal shear and converts what refers to their old pixel grid. The dialog has macro keys and
 * touches no component, so it runs headless by macro, e.g.
 *
 * <pre>
 * run("Validate Shear (stage-scanned views)", "select=/data/dataset.xml warn_above=1 action=[Re-round the views above the limit to their true shear] drop_interest_points_above=2");
 * </pre>
 */
public class Validate_Shear implements PlugIn
{
	/** the actions of the dialog, the texts are what macros record */
	public static final String[] actions = new String[] {
			"Check only (log the leftover shear)",
			"Re-round the views above the limit to their true shear",
			"Re-round all selected views to their true shear",
			"Set a new shear for all selected views" };

	public static final int CHECK = 0, REROUND_ABOVE = 1, REROUND_ALL = 2, SET_SHEAR = 3;

	public static int defaultAction = CHECK;
	public static double defaultMaxLeftover = ShearValidation.defaultMaxLeftover;
	public static double defaultMaxLeftoverForPoints = ShearValidation.defaultMaxLeftoverForPoints;
	public static double defaultNewShearX = 0.0;
	public static double defaultNewShearY = 0.0;
	public static boolean defaultNewShearIsTrue = false;

	@Override
	public void run( final String arg0 )
	{
		final LoadParseQueryXML result = new LoadParseQueryXML();

		if ( !result.queryXML( "validating the shear of stage-scanned views", true, true, true, true, true ) )
			return;

		final SpimData2 data = result.getData();
		final List< ViewId > viewIds = SpimData2.getAllViewIdsSorted( data, result.getViewSetupsToProcess(), result.getTimePointsToProcess() );

		if ( validate( data, viewIds ) )
		{
			// the new shears, sizes, calibrations and the converted interest points
			new XmlIoSpimData2().saveWithFilename( data, result.getXMLFileName() );
		}
	}

	/**
	 * Asks what to do and does it: the check, and if asked for the re-round of the sheared view setups of the views.
	 *
	 * @param data - the dataset; a re-round changes it in memory
	 * @param viewIds - the views to look at
	 * @return whether the dataset was changed (and is to be saved)
	 */
	public static boolean validate( final SpimData2 data, final Collection< ? extends ViewId > viewIds )
	{
		final List< Integer > sheared = ShearValidation.shearedSetups( data, viewIds );

		if ( sheared.isEmpty() )
		{
			IOFunctions.println( "None of the selected views is sheared (stage-scanned), there is nothing to validate." );
			return false;
		}

		final GenericDialog gd = new GenericDialog( "Validate Shear (stage-scanned views)" );

		gd.addMessage( sheared.size() + " sheared view setup(s) selected. The check logs the leftover shear that the current registration of every view implies.", GUIHelper.smallStatusFont );
		gd.addNumericField( "Warn_above (leftover shear in px per plane)", defaultMaxLeftover, 2 );
		gd.addChoice( "Action", actions, actions[ defaultAction ] );
		gd.addMessage(
				"A re-round changes the whole-pixel shift per plane of the image loader; no image data is rewritten. It converts the\n" +
				"size, the calibration (every view keeps its place) and the stored interest points of the view setups; PSFs are dropped.",
				GUIHelper.smallStatusFont );
		gd.addNumericField( "Drop_interest_points_above (px per plane the old pixel grid was off by; they are detected again)", defaultMaxLeftoverForPoints, 2 );
		gd.addMessage( "Only for '" + actions[ SET_SHEAR ] + "':", GUIHelper.smallStatusFont );
		gd.addNumericField( "New_shear_x (raw px per plane)", defaultNewShearX, 4 );
		gd.addNumericField( "New_shear_y (raw px per plane)", defaultNewShearY, 4 );
		gd.addCheckbox( "New_shear_corrects_the_calibration (the shear was entered wrongly, e.g. its sign: the views change their geometry)", defaultNewShearIsTrue );
		gd.addMessage( "Unchecked, the views keep their place and only the pixel grid moves, as for the re-round to the true shear.", GUIHelper.smallStatusFont, Color.DARK_GRAY );

		gd.showDialog();

		if ( gd.wasCanceled() )
			return false;

		final double maxLeftover = defaultMaxLeftover = gd.getNextNumber();
		final int action = defaultAction = gd.getNextChoiceIndex();
		final double maxLeftoverForPoints = defaultMaxLeftoverForPoints = gd.getNextNumber();
		final double newShearX = defaultNewShearX = gd.getNextNumber();
		final double newShearY = defaultNewShearY = gd.getNextNumber();
		final boolean newShearIsTrue = defaultNewShearIsTrue = gd.getNextBoolean();

		return validate( data, viewIds, action, maxLeftover, maxLeftoverForPoints, new double[] { newShearX, newShearY }, newShearIsTrue );
	}

	/**
	 * The check, and the re-round that was asked for.
	 *
	 * @param data - the dataset; a re-round changes it in memory
	 * @param viewIds - the views to look at
	 * @param action - {@link #CHECK}, {@link #REROUND_ABOVE}, {@link #REROUND_ALL} or {@link #SET_SHEAR}
	 * @param maxLeftover - the leftover shear in px per plane above which the check warns
	 * @param maxLeftoverForPoints - how far off the old pixel grid may have been for interest points to be converted
	 * @param newShear - the new shear (sx, sy) for {@link #SET_SHEAR}
	 * @param newShearIsTrue - for {@link #SET_SHEAR}: whether the leftover of the calibration is rebuilt for the new shear
	 * 		(see {@link ShearValidation})
	 * @return whether the dataset was changed
	 */
	public static boolean validate(
			final SpimData2 data,
			final Collection< ? extends ViewId > viewIds,
			final int action,
			final double maxLeftover,
			final double maxLeftoverForPoints,
			final double[] newShear,
			final boolean newShearIsTrue )
	{
		final List< ShearValidation.Measured > measured = ShearValidation.check( data, viewIds, maxLeftover, true );

		if ( action == CHECK || measured.isEmpty() )
			return false;

		final List< Integer > setups = action == REROUND_ABOVE ? ShearValidation.setupsAbove( measured, maxLeftover ) : ShearValidation.shearedSetups( data, viewIds );

		if ( setups.isEmpty() )
		{
			IOFunctions.println( "No view is above the limit of " + maxLeftover + " px per plane, nothing was re-rounded." );
			return false;
		}

		final Map< Integer, double[] > newShears;

		if ( action == SET_SHEAR )
		{
			newShears = new HashMap<>();

			for ( final int setup : setups )
				newShears.put( setup, newShear.clone() );
		}
		else
		{
			newShears = null;
		}

		try
		{
			ShearValidation.reRound( data, setups, newShears, action == SET_SHEAR && newShearIsTrue, maxLeftoverForPoints );
		}
		catch ( final IllegalArgumentException e )
		{
			IOFunctions.println( "The shear could not be re-rounded, nothing was changed: " + e.getMessage() );
			return false;
		}

		// what the registrations imply now
		ShearValidation.check( data, viewIds, maxLeftover, true );

		return true;
	}
}
