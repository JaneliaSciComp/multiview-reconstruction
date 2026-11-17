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
package net.preibisch.mvrecon.fiji.spimdata;

import java.io.File;
import java.net.URI;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.concurrent.ForkJoinPool;

import org.janelia.saalfeldlab.n5.N5FSWriter;
import org.jdom2.Element;

import mpicbg.spim.data.SpimDataException;
import mpicbg.spim.data.generic.XmlIoAbstractSpimData;
import mpicbg.spim.data.registration.XmlIoViewRegistrations;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.XmlIoSequenceDescription;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.Threads;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.ActionHistory;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.XmlIoActionHistory;
import net.preibisch.mvrecon.fiji.spimdata.displaysettings.XmlIoDisplaySettings;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.XmlIoBoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.XmlIoIntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointArrays;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointsZarr;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointsZarrStore;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.XmlIoViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.masks.MaskTools;
import net.preibisch.mvrecon.fiji.spimdata.masks.XmlIoViewMasks;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.XmlIoPointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.XmlIoStitchingResults;
import util.URITools;

public class XmlIoSpimData2 extends XmlIoAbstractSpimData< SequenceDescription, SpimData2 >
{
	final XmlIoViewInterestPoints xmlViewsInterestPoints;
	final XmlIoBoundingBoxes xmlBoundingBoxes;
	final XmlIoPointSpreadFunctions xmlPointSpreadFunctions;
	final XmlIoStitchingResults xmlStitchingResults;
	final XmlIoIntensityAdjustments xmlIntensityAdjustments;
	final XmlIoActionHistory xmlActionHistory;
	final XmlIoDisplaySettings xmlDisplaySettings;
	final XmlIoViewMasks xmlViewMasks;

	URI lastURI;
	public static int numBackups = 5;
	public static boolean initN5Writing = true;

	public XmlIoSpimData2()
	{
		super( SpimData2.class, new XmlIoSequenceDescription(), new XmlIoViewRegistrations() );

		// view setup attributes (channel, ..., and the shear of stage-scanned stacks) must be readable and writable
		Shear.checkAttributeRegistry();

		this.xmlViewsInterestPoints = new XmlIoViewInterestPoints();
		this.handledTags.add( xmlViewsInterestPoints.getTag() );

		this.xmlBoundingBoxes = new XmlIoBoundingBoxes();
		this.handledTags.add( xmlBoundingBoxes.getTag() );

		this.xmlPointSpreadFunctions = new XmlIoPointSpreadFunctions();
		this.handledTags.add( xmlPointSpreadFunctions.getTag() );

		this.xmlStitchingResults = new XmlIoStitchingResults();
		this.handledTags.add( xmlStitchingResults.getTag() );

		this.xmlIntensityAdjustments = new XmlIoIntensityAdjustments();
		this.handledTags.add( xmlIntensityAdjustments.getTag() );

		this.xmlActionHistory = new XmlIoActionHistory();
		this.handledTags.add( xmlActionHistory.getTag() );

		this.xmlDisplaySettings = new XmlIoDisplaySettings();
		this.handledTags.add( xmlDisplaySettings.getTag() );

		this.xmlViewMasks = new XmlIoViewMasks();
		this.handledTags.add( xmlViewMasks.getTag() );

		if ( initN5Writing )
		{
			try
			{
				// trigger the N5-blosc error, because if it is triggered for the first
				// time inside Spark, everything crashes
				new N5FSWriter(null).close();;
			}
			catch (Exception e ) {}
		}
	}

	public URI lastURI() { return lastURI; }

	/**
	 * Refuses a dataset in which two different shears of stage-scanned stacks have the same id (the XML lists them by
	 * id, one would replace the other). Called before anything is touched: the XML file is opened, and so emptied,
	 * before its content is assembled.
	 */
	private static void checkShears( final SpimData2 spimData ) throws SpimDataException
	{
		try
		{
			Shear.checkIds( spimData.getSequenceDescription().getViewSetups().values() );
		}
		catch ( final IllegalStateException e )
		{
			throw new SpimDataException( e.getMessage() );
		}
	}

	@Deprecated
	@Override
	public void save( final SpimData2 spimData, String xmlPath ) throws SpimDataException
	{
		checkShears( spimData );

		// old loading code with copying files
		this.lastURI = URITools.toURI( xmlPath );

		try
		{
			// fist make a copy of the XML and save it to not loose it
			if ( new File( xmlPath ).exists() )
			{
				int maxExistingBackup = 0;
				for ( int i = 1; i < numBackups; ++i )
					if ( new File( xmlPath + "~" + i ).exists() )
						maxExistingBackup = i;
					else
						break;
	
				// copy the backups
				for ( int i = maxExistingBackup; i >= 1; --i )
					URITools.copyFile( new File( xmlPath + "~" + i ), new File( xmlPath + "~" + (i + 1) ) );

				URITools.copyFile( new File( xmlPath ), new File( xmlPath + "~1" ) );
			}
		}
		catch ( Exception e )
		{
			throw new SpimDataException( "Could not save backup of XML file for '" + lastURI() + "': " + e );
		}

		try
		{
			XmlIoSpimData2.saveInterestPointsInParallel( spimData );
		}
		catch ( Exception e )
		{
			throw new SpimDataException( "Could not save interest points for '" + lastURI() + "': " + e );
		}

		try
		{
			XmlIoSpimData2.savePSFsInParallel( spimData );
		}
		catch ( Exception e )
		{
			throw new SpimDataException( "Could not point spread function for '" + lastURI() + "' in paralell: " + e );
		}

		saveIntensityAdjustments( spimData );
		saveViewMasks( spimData );

		try
		{
			super.save( spimData, xmlPath );

			IOFunctions.println( "(" + new Date( System.currentTimeMillis() ) + "): Saved xml '" + lastURI() + "'." );
		}
		catch ( Exception e )
		{
			e.printStackTrace();
			throw new SpimDataException( "Could not save xml '" + lastURI() + "': " + e );
		}
	}

	public boolean save( final SpimData2 spimData, URI xmlURI )
	{
		try
		{
			checkShears( spimData );

			URITools.saveSpimData( spimData, xmlURI, this );
		}
		catch (SpimDataException e)
		{
			IOFunctions.println( "Failed to write XML / Copy backups / save interestpoints: " + e );
			e.printStackTrace();
			return false;
		}

		this.lastURI = xmlURI;
		// save also as zarr metadata object

		return true;
	}

	/**
	 * Saves a SpimData2 object using its own URI into a filename specified by xmlFilename
	 * 
	 * @param data - SpimData2 object (contains basePath)
	 * @param xmlFileName - the filename (e.g. dataset.xml)
	 * @return the assembled, full path it was saved as
	 */
	public URI saveWithFilename( final SpimData2 data, final String xmlFileName )
	{
		final URI xml = URITools.xmlFilenameToFullPath(data, xmlFileName);

		this.save( data, xml );

		return xml;
	}

	public SpimData2 load( final URI xmlURI ) throws SpimDataException
	{
		//IOFunctions.println( "Loading: " + xmlURI.toString() );

		return URITools.loadSpimData( xmlURI, this );
	}

	@Override
	public SpimData2 fromXml( final Element root, final URI xmlFile ) throws SpimDataException
	{
		final SpimData2 spimData = super.fromXml( root, xmlFile );
		final SequenceDescription seq = spimData.getSequenceDescription();

		final ViewInterestPoints viewsInterestPoints;
		Element elem = root.getChild( xmlViewsInterestPoints.getTag() );
		if ( elem == null )
		{
			viewsInterestPoints = new ViewInterestPoints();
			//viewsInterestPoints.createViewInterestPoints( seq.getViewDescriptions() );
		}
		else
		{
			viewsInterestPoints = xmlViewsInterestPoints.fromXml( elem, spimData.getBasePathURI(), seq.getViewDescriptions() );
		}
		spimData.setViewsInterestPoints( viewsInterestPoints );

		final BoundingBoxes boundingBoxes;
		elem = root.getChild( xmlBoundingBoxes.getTag() );
		if ( elem == null )
			boundingBoxes = new BoundingBoxes();
		else
			boundingBoxes = xmlBoundingBoxes.fromXml( elem );
		spimData.setBoundingBoxes( boundingBoxes );

		final PointSpreadFunctions psfs;
		elem = root.getChild( xmlPointSpreadFunctions.getTag() );
		if ( elem == null )
			psfs = new PointSpreadFunctions();
		else
			psfs = xmlPointSpreadFunctions.fromXml( elem, spimData.getBasePathURI() );
		spimData.setPointSpreadFunctions( psfs );

		final StitchingResults stitchingResults;
		elem = root.getChild( xmlStitchingResults.getTag() );
		if ( elem == null )
			stitchingResults = new StitchingResults();
		else
			stitchingResults = xmlStitchingResults.fromXml( elem );
		spimData.setStitchingResults( stitchingResults );

		final IntensityAdjustments intensityAdjustments;
		elem = root.getChild( xmlIntensityAdjustments.getTag() );
		if ( elem == null )
			intensityAdjustments = new IntensityAdjustments();
		else
			intensityAdjustments = xmlIntensityAdjustments.fromXml( elem, spimData.getBasePathURI(), seq.getViewDescriptions().keySet() );
		spimData.setIntensityAdjustments( intensityAdjustments );

		final ActionHistory actionHistory;
		elem = root.getChild( xmlActionHistory.getTag() );
		if ( elem == null )
			actionHistory = new ActionHistory();
		else
			actionHistory = xmlActionHistory.fromXml( elem, seq.getViewDescriptions().values() );
		spimData.setActionHistory( actionHistory );

		// brightness settings last saved from BigDataViewer; none = estimated when it opens
		elem = root.getChild( xmlDisplaySettings.getTag() );
		if ( elem != null )
			spimData.setDisplaySettings( xmlDisplaySettings.fromXml( elem ) );

		// the masks of the views; none = a dataset without masks. Nothing of a stored mask is read here: one whose
		// data is gone is noticed when it is used
		elem = root.getChild( xmlViewMasks.getTag() );
		if ( elem != null )
			spimData.setViewMasks( xmlViewMasks.fromXml( elem ) );
		spimData.getViewMasks().setLocation( spimData.getBasePathURI() );

		return spimData;
	}

	@Override
	public Element toXml( final SpimData2 spimData, final File xmlFileDirectory ) throws SpimDataException
	{
		return toXml(spimData, xmlFileDirectory.toURI() );
	}

	@Override
	public Element toXml( final SpimData2 spimData, final URI xmlFileDirectory ) throws SpimDataException
	{
		// the save methods have checked already; this is for callers that write the XML themselves
		checkShears( spimData );

		final Element root = super.toXml( spimData, xmlFileDirectory );

		root.addContent( xmlViewsInterestPoints.toXml( spimData.getViewInterestPoints() ) );
		root.addContent( xmlBoundingBoxes.toXml( spimData.getBoundingBoxes() ) );
		root.addContent( xmlPointSpreadFunctions.toXml( spimData.getPointSpreadFunctions() ) );
		root.addContent( xmlStitchingResults.toXml( spimData.getStitchingResults() ) );
		root.addContent( xmlIntensityAdjustments.toXml( spimData.getIntensityAdjustments(), xmlFileDirectory ) );
		root.addContent( xmlActionHistory.toXml( spimData.getActionHistory() ) );
		if ( !spimData.getDisplaySettings().isEmpty() )
			root.addContent( xmlDisplaySettings.toXml( spimData.getDisplaySettings() ) );
		if ( !spimData.getViewMasks().isEmpty() )
			root.addContent( xmlViewMasks.toXml( spimData.getViewMasks() ) );

		return root;
	}

	/** writes the intensity-correction coefficients next to the XML if they changed or the XML moved */
	public static void saveIntensityAdjustments( final SpimData2 spimData ) throws SpimDataException
	{
		try
		{
			spimData.getIntensityAdjustments().save(
					spimData.getBasePathURI(),
					spimData.getSequenceDescription().getImgLoader(),
					spimData.getSequenceDescription().getViewDescriptions().keySet() );
		}
		catch ( final Exception e )
		{
			throw new SpimDataException( "Could not save intensity correction coefficients: " + e );
		}
	}

	/**
	 * Brings the stored masks the dataset uses to masks.zarr next to the XML, before the XML is written: masks made
	 * in MVR that wait in memory are written, and the masks of a dataset that is saved to another location are
	 * copied there ({@link MaskTools#save}). A dataset without masks is not touched.
	 */
	public static void saveViewMasks( final SpimData2 spimData ) throws SpimDataException
	{
		try
		{
			MaskTools.save( spimData );
		}
		catch ( final Exception e )
		{
			throw new SpimDataException( "Could not save the masks of the views: " + e );
		}
	}

	public static void savePSFsInParallel( final SpimData2 spimData )
	{
		final int numThreads = Threads.numThreads();
		IOFunctions.println( "Saving PSFs multi-threaded (" + numThreads + " threads) ... " );

		final ForkJoinPool pool = new ForkJoinPool( numThreads );
		try
		{
			pool.submit( () ->
				spimData.getPointSpreadFunctions().getPointSpreadFunctions().values().parallelStream().forEach( psf ->
				{
					if ( psf.isModified() )
					{
						if ( !psf.save() )
							IOFunctions.println( "ERROR: Could not save PSF '" + psf.getFile() + "'" );
						else
							IOFunctions.println( "Saved PSF '" + psf.getFile() + "'" );
					}
				})
			).get();
		}
		catch ( final Exception e )
		{
			throw new RuntimeException( "Failed to save PSFs in parallel", e );
		}
		finally
		{
			pool.shutdown();
		}
	}

	/**
	 * Saves all modified interest points and correspondences into the dataset's {@link InterestPointsZarrStore}: the
	 * lists stage in memory (in parallel), then one commit writes every (label, timepoint) that changed and deletes
	 * what was deleted. The modified flags are cleared on each InterestPoints instance, so the XML serialization does
	 * not save again. The batch is closed in any case, so a failed save does not leave later saves of this JVM in memory.
	 * A label still stored as text files (an old dataset) is written into the store only when it changed (points and
	 * correspondences together); afterwards, and when another JVM moved it, its XML text is the store's entry.
	 * After the commit the per-point arrays (embeddings) this JVM holds in memory are written, and the rows of views whose
	 * points were replaced or removed are deleted ({@link InterestPointArrays#commit}): embeddings are saved with the
	 * dataset, like the points they describe.
	 *
	 * @param spimData the SpimData2 object whose interest points should be saved
	 */
	public static void saveInterestPointsInParallel( final SpimData2 spimData )
	{
		final int numThreads = Threads.numThreads();
		final URI baseDir = spimData.getBasePathURI();

		// collect first to avoid nested parallel streams
		final ArrayList< InterestPoints > allIPs = new ArrayList<>();
		spimData.getViewInterestPoints().getViewInterestPoints().values().forEach( vipl ->
			allIPs.addAll( vipl.getHashMap().values() ) );

		final InterestPointsZarrStore store = InterestPointsZarrStore.get( baseDir );

		if ( allIPs.isEmpty() )
		{
			store.commit(); // deletes of the last lists are staged and still need a commit
			InterestPointArrays.commit( store );
			return;
		}

		IOFunctions.println( "Saving interest points multi-threaded (" + numThreads + " threads) ... " );

		// the stores of lists whose base path is another than the dataset's (their points live there unless this save moves
		// them): what is held in memory for their embeddings is held there. Before the save, which changes the base paths.
		final HashSet< InterestPointsZarrStore > otherStores = new HashSet<>();
		for ( final InterestPoints ipl : allIPs )
			if ( ipl instanceof InterestPointsZarr && ipl.getBasePath() != null )
				otherStores.add( ( (InterestPointsZarr) ipl ).store() );
		otherStores.remove( store );

		final ForkJoinPool pool = new ForkJoinPool( numThreads );
		store.beginBatch(); // the saves below stay in memory until the commit

		try
		{
			pool.submit( () ->
				allIPs.parallelStream().forEach( ipl ->
				{
					try
					{
						// into the dataset's store, also for a list whose own base path is older than the dataset's location
						if ( ipl instanceof InterestPointsZarr )
						{
							( (InterestPointsZarr) ipl ).saveInterestPoints( false, store );
							( (InterestPointsZarr) ipl ).saveCorrespondingInterestPoints( false, store );
						}
						else
						{
							ipl.saveInterestPoints( false );
							ipl.saveCorrespondingInterestPoints( false );
						}
					}
					catch ( Throwable t )
					{
						IOFunctions.println( "Could not save interest points for '" + ipl.getXMLRepresentation() + "': " + t );
						t.printStackTrace();
						throw new RuntimeException( "Failed to save interest points for " + ipl.getXMLRepresentation(), t );
					}
				})
			).get();

			store.commit();

			// the embeddings computed, replaced or made stale (their points were replaced or removed) since the last save
			InterestPointArrays.commit( store );
			for ( final InterestPointsZarrStore other : otherStores )
				InterestPointArrays.commit( other );

			// text-backed lists whose entry is in the store by now (one batched lookup, nothing for a dataset without text files)
			InterestPointsZarr.updateTextBacked( allIPs, store );
		}
		catch ( final Exception e )
		{
			throw new RuntimeException( "Failed to save interest points in parallel", e );
		}
		finally
		{
			pool.shutdown();
			store.endBatch(); // a failed save must not leave this JVM in batch mode (what is staged is committed by the next save)
		}
	}
}
