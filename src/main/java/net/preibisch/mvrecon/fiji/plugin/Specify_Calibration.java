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

import ij.ImageJ;
import ij.gui.GenericDialog;
import ij.plugin.PlugIn;

import java.awt.TextField;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import mpicbg.spim.data.SpimData;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewTransform;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.AbstractSequenceDescription;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import mpicbg.spim.data.sequence.VoxelDimensions;
import net.imglib2.util.Util;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.datasetmanager.DatasetCreationUtils;
import net.preibisch.mvrecon.fiji.plugin.queryXML.LoadParseQueryXML;
import net.preibisch.mvrecon.fiji.plugin.util.GUIHelper;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.ViewSetupUtils;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.shear.ViewCalibration;

public class Specify_Calibration implements PlugIn
{
	@Override
	public void run( final String arg0 )
	{
		// ask for everything
		final LoadParseQueryXML result = new LoadParseQueryXML();
		
		if ( !result.queryXML( "specifying calibration", true, true, true, true, true ) )
			return;

		final SpimData2 data = result.getData();
		final List< ViewId > viewIds = SpimData2.getAllViewIdsSorted( data, result.getViewSetupsToProcess(), result.getTimePointsToProcess() );

		final ArrayList< Cal > calibrations = findCalibrations( data, viewIds );

		final Cal maxCal = mostPresentCal( calibrations );

		final boolean[] rebuild = new boolean[ 1 ];

		if ( !queryNewCal( calibrations, maxCal, rebuild ) )
			return;

		applyCal( maxCal, data, viewIds );

		if ( rebuild[ 0 ] )
			rebuildCalibrations( data );

		// save the xml
		new XmlIoSpimData2().saveWithFilename( data, result.getXMLFileName() );
	}

	/** the dialog's default for rebuilding the calibration transformations ({@link #rebuildCalibrations(SpimData)}) */
	public static boolean defaultRebuildCalibrations = true;

	public static boolean queryNewCal( final ArrayList< Cal > calibrations, final Cal maxCal )
	{
		return queryNewCal( calibrations, maxCal, null );
	}

	/**
	 * Asks for the new calibration (voxel size) of view setups.
	 *
	 * @param calibrations - the calibrations the view setups have ({@link #findCalibrations})
	 * @param maxCal - the calibration that is proposed; it holds the values that were entered afterwards
	 * @param rebuild - null, or an array whose first entry is set to whether the calibration transformations of the
	 * 		views are to be rebuilt from the new voxel sizes ({@link #rebuildCalibrations(SpimData)}); the dialog then
	 * 		has a checkbox for it (a macro that does not name it leaves the transformations alone, as it always was)
	 * @return false if the dialog was cancelled
	 */
	public static boolean queryNewCal( final ArrayList< Cal > calibrations, final Cal maxCal, final boolean[] rebuild )
	{
		final GenericDialog gd = new GenericDialog( "Define new calibration" );
		
		gd.addNumericField( "Calibration_x", maxCal.getCal()[ 0 ], 40, 20, "" );
		// ImageJ cuts of part of the number otherwise
		((TextField)gd.getNumericFields().lastElement()).setText( "" + maxCal.getCal()[ 0 ] );
		gd.addNumericField( "Calibration_y", maxCal.getCal()[ 1 ], 40, 20, "" );
		// ImageJ cuts of part of the number otherwise
		((TextField)gd.getNumericFields().lastElement()).setText( "" + maxCal.getCal()[ 1 ] );
		gd.addNumericField( "Calibration_z", maxCal.getCal()[ 2 ], 40, 20, "" );
		// ImageJ cuts of part of the number otherwise
		((TextField)gd.getNumericFields().lastElement()).setText( "" + maxCal.getCal()[ 2 ] );
		gd.addStringField( "Unit", maxCal.unit() );

		if ( calibrations.size() > 1 )
			gd.addMessage( "WARNING: Calibrations are not the same for all\n" +
						   "view setups! All calibrations will be overwritten\n" +
						   "for all view setups if defined here.",
						   GUIHelper.mediumstatusfont, GUIHelper.warning );

		if ( rebuild == null )
		{
			gd.addMessage( "Note: These values will be applied to selected view\n" +
						   "setups, existing registration are not affected and\n" +
						   "will need to be recomputed if necessary.",
						   GUIHelper.mediumstatusfont );
		}
		else
		{
			gd.addCheckbox( "Rebuild_the_calibration_transformations", defaultRebuildCalibrations );
			gd.addMessage( "The values are applied to the selected view setups.\n" +
						   "Checked: the calibration transformation of every view\n" +
						   "(its scaling to isotropic resolution) is rebuilt from the\n" +
						   "voxel sizes; all other transformations are kept as they\n" +
						   "are. Unchecked: no transformation is changed.",
						   GUIHelper.mediumstatusfont );
		}

		gd.showDialog();
		
		if ( gd.wasCanceled() )
			return false;
		
		maxCal.getCal()[ 0 ] = gd.getNextNumber();
		maxCal.getCal()[ 1 ] = gd.getNextNumber();
		maxCal.getCal()[ 2 ] = gd.getNextNumber();
		maxCal.setUnit( gd.getNextString() );

		if ( rebuild != null )
			rebuild[ 0 ] = defaultRebuildCalibrations = gd.getNextBoolean();

		return true;
	}

	/**
	 * Rebuilds the calibration transformation of the views of a dataset from the voxel sizes of their view setups, as
	 * the dataset definition makes it: the scaling to isotropic resolution, voxel size / smallest voxel size of the
	 * dataset, for a sheared (stage-scanned) view with its leftover shear ({@link ViewCalibration}). The calibration is
	 * the oldest transformation of a view; all other transformations are kept as they are. Since the scaling is
	 * relative to the smallest voxel size of the dataset, a new voxel size of some views can change the calibration of
	 * all, so all views of the dataset are looked at; those whose calibration is what it should be are not touched.
	 * Later transformations were made in the old calibrated coordinates and are not converted.
	 *
	 * @param spimData - the dataset
	 * @return the number of views whose calibration was replaced. Views whose view setup has no voxel size, or whose
	 * 		oldest transformation is not a calibration (not named {@value ViewCalibration#NAME} and no plain scaling),
	 * 		are left alone; the log says how many.
	 */
	public static int rebuildCalibrations( final SpimData spimData )
	{
		final SequenceDescription sequenceDescription = spimData.getSequenceDescription();
		final double minResolution = DatasetCreationUtils.minResolution( sequenceDescription, sequenceDescription.getViewDescriptions().keySet() );

		if ( Double.isNaN( minResolution ) || !( minResolution > 0 ) )
		{
			IOFunctions.println( "The calibration transformations were not rebuilt: the smallest voxel size of the dataset cannot be determined." );
			return 0;
		}

		int replaced = 0, noCalibration = 0, noVoxelSize = 0;

		for ( final ViewRegistration registration : spimData.getViewRegistrations().getViewRegistrations().values() )
		{
			final ViewSetup setup = sequenceDescription.getViewSetups().get( registration.getViewSetupId() );

			if ( setup == null || !setup.hasVoxelSize() )
			{
				++noVoxelSize;
				continue;
			}

			final List< ViewTransform > list = registration.getTransformList();
			final int oldest = list.size() - 1;

			if ( oldest < 0 || !( ViewCalibration.NAME.equalsIgnoreCase( list.get( oldest ).getName() ) || ViewCalibration.isScaling( list.get( oldest ).asAffine3D() ) ) )
			{
				++noCalibration;
				continue;
			}

			final ViewTransform calibration = ViewCalibration.transform( setup, setup.getVoxelSize(), minResolution );

			if ( java.util.Arrays.equals( calibration.asAffine3D().getRowPackedCopy(), list.get( oldest ).asAffine3D().getRowPackedCopy() ) )
				continue;

			list.set( oldest, calibration );
			registration.updateModel();
			++replaced;
		}

		IOFunctions.println( "Rebuilt the calibration transformation of " + replaced + " view(s) from the voxel sizes (smallest voxel size of the dataset: " + minResolution + ")." +
				( noCalibration > 0 ? " " + noCalibration + " view(s) have no calibration as their oldest transformation and were left alone." : "" ) +
				( noVoxelSize > 0 ? " " + noVoxelSize + " view(s) have no voxel size and were left alone." : "" ) );

		return replaced;
	}

	// TODO: this should not be necessary, could be AbstractSpimData
	public static void applyCal( final Cal maxCal, final SpimData spimData, final List< ViewId > viewIds )
	{
		// this is the same for all timepoints, we are just interested in the ViewSetup
		final TimePoint t = spimData.getSequenceDescription().getTimePoints().getTimePointsOrdered().get( 0 );

		for ( final ViewId viewId : viewIds )
		{
			if ( viewId.getTimePointId() != t.getId() )
				continue;

			final ViewDescription desc = spimData.getSequenceDescription().getViewDescriptions().get( viewId );
			final ViewSetup viewSetup = desc.getViewSetup();

			viewSetup.setVoxelSize( new FinalVoxelDimensions( maxCal.unit(),
					maxCal.getCal()[ 0 ],
					maxCal.getCal()[ 1 ],
					maxCal.getCal()[ 2 ] ) );
		}
	}

	public static ArrayList< Cal > findCalibrations( final AbstractSpimData< ? extends AbstractSequenceDescription< ?, ?, ? > > spimData, final List< ViewId > viewIds )
	{
		// this is the same for all timepoints, we are just interested in the ViewSetup
		final TimePoint t = spimData.getSequenceDescription().getTimePoints().getTimePointsOrdered().get( 0 );

		final ArrayList< Cal > calibrations = new ArrayList< Cal >(); 
		
		for ( final ViewId viewId : viewIds )
		{
			if ( viewId.getTimePointId() != t.getId() )
				continue;

			final BasicViewDescription< ? > vd = spimData.getSequenceDescription().getViewDescriptions().get( viewId );
			final BasicViewSetup vs = vd.getViewSetup();
			final String name;

			if ( ViewSetup.class.isInstance( vs ) )
			{
				name =
					"angle: " + ((ViewSetup)vs).getAngle().getName() +
					" channel: " + ((ViewSetup)vs).getChannel().getName() +
					" illum: " + ((ViewSetup)vs).getIllumination().getName() +
					", present at timepoint: " + t.getName() +
					": " + vd.isPresent();
			}
			else
			{
				name =
					"viewsetup: " + vs.getId() + ", present at timepoint: " +
					t.getName() + ": " + vd.isPresent();
			}

			// only consider voxelsizes as defined in the XML
			VoxelDimensions voxelSize = ViewSetupUtils.getVoxelSize( vs );

			if ( voxelSize == null )
				voxelSize = new FinalVoxelDimensions( "", new double[]{ 1, 1, 1 } );

			final double x = voxelSize.dimension( 0 );
			final double y = voxelSize.dimension( 1 );
			final double z = voxelSize.dimension( 2 );
			String unit = voxelSize.unit();

			if ( unit == null )
				unit = "";

			IOFunctions.println( "cal: [" + x + ", " + y + ", " + z + "] " + unit + "  -- " + name );

			final Cal calTmp = new Cal( new double[]{ x, y, z }, unit );
			boolean foundMatch = false;

			for ( int j = 0; j < calibrations.size() && !foundMatch; ++j )
			{
				final Cal cal = calibrations.get( j );
				if ( cal.equals( calTmp ) )
				{
					cal.increaseCount();
					foundMatch = true;
				}
			}

			if ( !foundMatch )
				calibrations.add( calTmp );
		}

		return calibrations;
	}

	public static Cal mostPresentCal( final Collection< Cal > calibrations )
	{
		int max = 0;
		Cal maxCal = null;
		
		for ( final Cal cal : calibrations )
		{
			if ( cal.getCount() > max )
			{
				max = cal.getCount();
				maxCal = cal;
			}
		}
		
		IOFunctions.println( "Number of calibrations: " + calibrations.size() );
		IOFunctions.println( "Calibration most often present: " + Util.printCoordinates( maxCal.getCal() ) + " (" + maxCal.getCount() + " times)" );

		return maxCal;
	}

	public static class Cal
	{
		final double[] cal;
		int count;
		String unit;

		public Cal( final double[] cal, final String unit )
		{
			this.cal = cal;
			this.count = 1;
			this.unit = unit;
		}
		
		public void increaseCount() { ++count; }
		public int getCount() { return count; }
		public double[] getCal() { return cal; }
		public String unit() { return unit; }
		public void setUnit( final String unit ) { this.unit = unit; }

		@Override
		public boolean equals( final Object o )
		{
			if ( o instanceof Cal )
			{
				final Cal c2 = (Cal)o;
				
				if ( c2.cal.length != this.cal.length )
					return false;
				else
				{
					for ( int d = 0; d < cal.length; ++d )
						if ( c2.cal[ d ] != cal[ d ] )
							return false;
					
					return true;
				}
			}
			else
				return false;
		}
	}

	public static void main( String[] args )
	{
		IOFunctions.printIJLog = true;
		new ImageJ();
		new Specify_Calibration().run( null );
	}
}
