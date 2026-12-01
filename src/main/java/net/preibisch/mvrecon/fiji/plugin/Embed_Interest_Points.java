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

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SortedMap;
import java.util.concurrent.ExecutorService;

import ij.gui.GenericDialog;
import ij.plugin.PlugIn;
import mpicbg.spim.data.sequence.ViewId;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.Threads;
import net.preibisch.mvrecon.fiji.plugin.queryXML.LoadParseQueryXML;
import net.preibisch.mvrecon.fiji.plugin.util.GUIHelper;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.ActionHistoryRecorder;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointArrays;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointArrays.Attributes;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.MissingInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPointLists;
import net.preibisch.mvrecon.process.interestpointdetection.InterestPointTools;
import net.preibisch.mvrecon.process.interestpointembedding.EmbeddingModel;
import net.preibisch.mvrecon.process.interestpointembedding.InterestPointEmbedding;
import net.preibisch.mvrecon.process.interestpointembedding.ModelHub;
import net.preibisch.mvrecon.process.interestpointembedding.ModelHub.HubModel;

/**
 * Computes the embeddings of a label's interest points with a model (pcmatch's ONNX export, run by the Java evaluator)
 * as the per-point array of the label, what {@code pcmatch embed} does: one unit vector per point of the (base) label,
 * which "Embeddings" of "Register using Interest Points" matches on. The vectors are kept in memory like the interest
 * points and written into {@code interestpoints.zarr} when the dataset is saved ({@link InterestPointArrays#stageArray};
 * Stephan, 2026-11-14), so unsaved detections can be embedded and the registration can use the vectors right away. The blocks of
 * all selected views run on one pool of {@link Threads#numThreads()} threads, {@code defaultViewsInFlight} views at a time
 * ({@link InterestPointEmbedding#embedViews}). Three entries ({@link Source}): "Translation invariant (Hugging Face)" lists the
 * translation-invariant models of the hub ({@link ModelHub}: the repositories of the known namespaces tagged {@code bigstitcher}
 * and {@code translation-invariant}, downloaded once into the cache and pinned to their commit, recorded as
 * {@code hf://<namespace>/<name>@<revision>/<file>}; the array is {@code translation-invariant} by default), "Rotation invariant
 * (Hugging Face)" the rotation- and mirror-invariant ones in the same way (tagged {@code rotation-invariant}, array
 * {@code rotation-invariant} by default; for views rotated or mirrored against each other, the cubes are sampled as for the
 * translation-invariant models), "Local model" takes a
 * file (array {@code local-embedding} by default). Reachable from the ViewSetup Explorer ("Compute Interest Point Embeddings", below
 * "Detect Interest Points"; nothing is written until its "Save") and as plugins (which save the dataset when they are done);
 * BigStitcher-Spark's {@code embed-interestpoints} does the same per view on the cluster and writes each view's rows directly
 * ({@link InterestPointEmbedding}). "Sample in the registered frame" (2026-11-16, off by default, every entry has it): the
 * cubes of a view follow the rotation of its current registration instead of the image axes, so that a translation-invariant
 * model matches views rotated against each other; the vectors then sit on top of the registration, the rotation they followed
 * is stored with them and "Register using Interest Points" says when a view was turned since ({@link InterestPointEmbedding#checkFrame}).
 *
 * @author Stephan Preibisch
 */
public class Embed_Interest_Points implements PlugIn
{
	public static int defaultLabel = -1;
	/** the label chosen last, by name; wins over defaultLabel if present */
	public static String defaultBaseLabel = null;
	/** the local file chosen last ("Local model") */
	public static String defaultModel = "";
	public static int defaultBlockSize = InterestPointEmbedding.defaultBlockSize;
	/** whether the cubes follow the rotation of each view's current registration instead of the image axes */
	public static boolean defaultRegisteredFrame = false;
	/** views whose blocks are in the pool at a time: as many as threads keeps them busy with single-block views; it bounds the memory (the points and opened images of that many views) */
	public static int defaultViewsInFlight = Threads.numThreads();

	/** the {@code meta.writer} of the arrays this plugin writes */
	public static final String WRITER = "BigStitcher embed (Java ONNX evaluator)";

	/** the action id of the history records (ActionToSparkCli renders them as {@code embed-interestpoints}) */
	public static final String ACTION_ID = "embed-interestpoints";

	/** the entries of "Compute Interest Point Embeddings": the hub's models of one kind, or a local file; each remembers its own array name and hub model */
	public enum Source
	{
		TRANSLATION_INVARIANT( "Translation invariant (Hugging Face)", ModelHub.TRANSLATION_INVARIANT, "translation-invariant",
				"For tiles and views of the same orientation; views rotated or mirrored against each other need a rotation-invariant model." ),
		ROTATION_INVARIANT( "Rotation invariant (Hugging Face)", ModelHub.ROTATION_INVARIANT, "rotation-invariant",
				"For views rotated or mirrored against each other (multi-view); register them with a rigid or affine model. For tiles and views of the\n"
				+ "same orientation a translation-invariant model is more descriptive." ),
		LOCAL( "Local model", null, "local-embedding", null );

		/** the menu entry (without " ...") */
		public final String title;
		/** the tag the hub's models must carry; null = a local file */
		public final String tag;
		/** the array name chosen last for this source (its default until then) */
		public String defaultArrayName;
		/** what the dialog says about the data this kind of model is for; null = nothing */
		public final String hint;
		/** the hub model chosen last for this source: its {@code hf://} URI */
		public String defaultModelChoice = null;

		Source( final String title, final String tag, final String defaultArrayName, final String hint )
		{
			this.title = title;
			this.tag = tag;
			this.defaultArrayName = defaultArrayName;
			this.hint = hint;
		}
	}

	public static class Parameters
	{
		public String label, arrayName;
		/** a path, or a hub model {@code hf://<namespace>/<name>[@<revision>][/<file>]} */
		public String model;
		/** whether the cubes follow the rotation of each view's current registration instead of the image axes */
		public boolean registeredFrame;
		public int blockSize, viewsInFlight;
	}

	/** @param arg "local" for a local model, "rotation" for the rotation-invariant models of the hub (plugins.config), anything else for its translation-invariant models */
	@Override
	public void run( final String arg )
	{
		final String kind = arg == null ? "" : arg.trim();
		final Source source = kind.equalsIgnoreCase( "local" ) ? Source.LOCAL : kind.equalsIgnoreCase( "rotation" ) ? Source.ROTATION_INVARIANT : Source.TRANSLATION_INVARIANT;

		final LoadParseQueryXML xml = new LoadParseQueryXML();

		if ( !xml.queryXML( "", true, true, true, true, true ) )
			return;

		final SpimData2 data = xml.getData();

		if ( !embed( data, SpimData2.getAllViewIdsSorted( data, xml.getViewSetupsToProcess(), xml.getTimePointsToProcess() ), source ) )
			return;

		// the arrays live in the store; the XML gets the action history record
		new XmlIoSpimData2().saveWithFilename( data, xml.getXMLFileName() );
	}

	/** Asks for the label, the model of the source and the array name, then embeds the views that have the label */
	public static boolean embed( final SpimData2 data, final Collection< ? extends ViewId > viewCollection, final Source source )
	{
		final ArrayList< ViewId > viewIds = new ArrayList<>( viewCollection );

		final List< ViewId > removed = SpimData2.filterMissingViews( data, viewIds );
		if ( removed.size() > 0 )
			IOFunctions.println( new Date( System.currentTimeMillis() ) + ": Removed " + removed.size() + " views because they are not present." );

		final Parameters p = getParameters( data, viewIds, source );
		if ( p == null )
			return false;

		return embed( data, viewIds, p );
	}

	/** {@link #getParameters(SpimData2, List, Source, boolean)} for a caller that saves the dataset itself when the embedding is done (the plugin) */
	public static Parameters getParameters( final SpimData2 data, final List< ViewId > viewIds, final Source source )
	{
		return getParameters( data, viewIds, source, false );
	}

	/**
	 * The dialog: the label, the model of the source (the hub's models of its kind, or a file), the array name, the points per block
	 * and the views in parallel.
	 *
	 * @param data the dataset
	 * @param viewIds the views (present ones)
	 * @param source the entry: the hub's models of one kind, or a local file
	 * @param savedByUser whether the vectors stay in memory until the user saves the dataset (the ViewSetup Explorer), which
	 *        the dialog then says; false for a caller that saves when the embedding is done (the plugin)
	 * @return the parameters, or null if the dialog was cancelled or there is nothing to embed (logged)
	 */
	public static Parameters getParameters( final SpimData2 data, final List< ViewId > viewIds, final Source source, final boolean savedByUser )
	{
		final String[] labels = InterestPointTools.getAllInterestPointLabels( data, viewIds );

		if ( labels.length == 0 )
		{
			IOFunctions.println( "No interest points for the selected views." );
			return null;
		}

		if ( defaultBaseLabel != null )
			for ( int i = 0; i < labels.length; ++i )
				if ( InterestPointTools.getSelectedLabel( labels, i ).equals( defaultBaseLabel ) )
					defaultLabel = i;
		if ( defaultLabel < 0 || defaultLabel >= labels.length )
			defaultLabel = 0;

		// the hub's models of the source's kind (at their current commits), then the cached ones of that kind the hub does not list
		final String hubPage = ModelHub.hub + "/" + ModelHub.defaultNamespaces[ 0 ];
		final Available available = source.tag == null ? null : availableModels( source.tag );
		if ( available != null && available.models().isEmpty() )
		{
			IOFunctions.println( "No '" + source.tag + "' model found on " + ModelHub.hub + " (" + String.join( ", ", ModelHub.defaultNamespaces ) + ") or in the cache " + ModelHub.defaultCacheDir() + "; see " + hubPage );
			return null;
		}

		final GenericDialog gd = new GenericDialog( "Compute Interest Point Embeddings: " + source.title );

		gd.addChoice( "Interest_points", labels, labels[ defaultLabel ] );

		if ( available != null )
		{
			// macros record the choice's text, so it carries nothing that changes with time (the commit, whether it is cached):
			// "name (namespace)"; only an older cached revision next to the hub's current one is told apart by its commit
			final List< HubModel > models = available.models();
			final String[] modelChoices = new String[ models.size() ];
			int defaultChoice = 0;
			for ( int i = 0; i < models.size(); ++i )
			{
				final HubModel m = models.get( i );
				boolean sameRepo = false;
				for ( int j = 0; j < models.size(); ++j )
					sameRepo |= j != i && models.get( j ).repo().equals( m.repo() );
				modelChoices[ i ] = m.name() + " (" + m.namespace() + ( sameRepo && i >= available.listed() ? ", " + m.shortRevision() : "" ) + ")";
				if ( m.uri().equals( source.defaultModelChoice ) )
					defaultChoice = i;
			}
			gd.addChoice( "Model", modelChoices, modelChoices[ defaultChoice ] );
		}
		else
		{
			gd.addFileField( "Model (.onnx)", defaultModel, 60 );
		}
		gd.addStringField( "Array_name", source.defaultArrayName, 20 );
		gd.addCheckbox( "Sample_in_the_registered_frame", defaultRegisteredFrame );
		gd.addNumericField( "Points_per_block", defaultBlockSize, 0 );
		gd.addNumericField( "Views_in_parallel", defaultViewsInFlight, 0 );
		gd.addMessage(
				( available != null
						? "Computes one vector per interest point with a " + source.tag + " model of the Hugging Face Hub (downloaded once into\n" + ModelHub.defaultCacheDir() + " and pinned to its commit)"
						: "Computes one vector per interest point with a local model (pcmatch's 'export-onnx' file with its '.onnx.json' sidecar next to it)" )
				+ " and keeps the vectors with the points;\n'Embedding Cosine Similarity' of 'Register using Interest Points' matches on them.\n"
				+ ( savedByUser
						? "Nothing is written yet: like the interest points, the vectors are in memory until the dataset is saved ('Save'), then stored in\ninterestpoints.zarr (<label>/tp<T>/arrays/<array name>).\n"
						: "They are stored in interestpoints.zarr (<label>/tp<T>/arrays/<array name>) when the dataset is saved, which happens when the embedding is done.\n" )
				+ ( source.hint != null ? source.hint + "\n" : "" )
				+ "A filtered label is embedded through its base label (all its points). An array of another model under the same name is replaced.\n"
				+ "'Sample in the registered frame': the cubes follow the rotation of each view's current registration instead of the image axes, so that a\n"
				+ "translation-invariant model matches views rotated against each other (not for rotation-invariant models). The vectors then depend on\n"
				+ "the registration: a view that is rotated afterwards is reported when registering, a translation changes nothing.\n"
				+ "The blocks of 'Views in parallel' views share the " + Threads.numThreads() + " threads; the points and the opened images of that many views are\n"
				+ "in memory at once (lower it for image loaders that read whole stacks).",
				GUIHelper.smallStatusFont );
		if ( available != null )
			GUIHelper.addHyperLink( gd, "Browse the models on Hugging Face: " + hubPage, hubPage );

		gd.showDialog();

		if ( gd.wasCanceled() )
			return null;

		final Parameters p = new Parameters();
		p.label = defaultBaseLabel = InterestPointTools.getSelectedLabel( labels, defaultLabel = gd.getNextChoiceIndex() );
		if ( available != null )
		{
			p.model = source.defaultModelChoice = available.models().get( gd.getNextChoiceIndex() ).uri();
		}
		else
		{
			final String model = defaultModel = gd.getNextString().trim();
			if ( model.isEmpty() || !Files.isRegularFile( Paths.get( model ) ) )
			{
				IOFunctions.println( "The model '" + model + "' is no file." );
				return null;
			}
			p.model = model;
		}
		p.arrayName = source.defaultArrayName = gd.getNextString().trim();
		p.registeredFrame = defaultRegisteredFrame = gd.getNextBoolean();
		p.blockSize = defaultBlockSize = (int) Math.round( gd.getNextNumber() );
		p.viewsInFlight = defaultViewsInFlight = (int) Math.round( gd.getNextNumber() );

		if ( p.arrayName.isEmpty() || p.arrayName.contains( "/" ) )
		{
			IOFunctions.println( "The array name '" + p.arrayName + "' is empty or contains '/'." );
			return null;
		}

		if ( p.blockSize < 1 )
		{
			IOFunctions.println( "The block size must be positive, got " + p.blockSize + "." );
			return null;
		}

		if ( p.viewsInFlight < 1 )
		{
			IOFunctions.println( "The number of views in parallel must be positive, got " + p.viewsInFlight + "." );
			return null;
		}

		return p;
	}

	/** the models of one kind: the hub's (at their current commits) first, then the cached ones the hub does not list; {@code listed} = how many came from the hub */
	public record Available( List< HubModel > models, int listed ) {}

	/**
	 * @param tag the kind of model ({@link ModelHub#TRANSLATION_INVARIANT}, {@link ModelHub#ROTATION_INVARIANT})
	 * @return the models with that tag on the hub ({@link ModelHub#defaultNamespaces}; a note when it cannot be reached) and in the cache
	 */
	public static Available availableModels( final String tag )
	{
		final List< HubModel > models = new ArrayList<>();
		for ( final HubModel m : hubModels() )
			if ( m.hasTag( tag ) )
				models.add( m );
		final int listed = models.size();
		try
		{
			for ( final HubModel m : ModelHub.cached( ModelHub.defaultCacheDir() ) )
			{
				boolean known = false;
				for ( final HubModel l : models )
					known |= l.uri().equals( m.uri() );
				if ( !known && m.hasTag( tag ) )
					models.add( m );
			}
		}
		catch ( final IOException e )
		{
			IOFunctions.println( "Cannot list the model cache " + ModelHub.defaultCacheDir() + ": " + e.getMessage() );
		}
		return new Available( models, listed );
	}

	/** @return the models on the hub ({@link ModelHub#defaultNamespaces}), empty with a note when the hub cannot be reached */
	public static List< HubModel > hubModels()
	{
		final List< HubModel > models = new ArrayList<>();
		try
		{
			models.addAll( ModelHub.list( ModelHub.defaultNamespaces, ModelHub.defaultTimeout ) );
		}
		catch ( final IOException e )
		{
			IOFunctions.println( "Cannot list the models on " + ModelHub.hub + " (" + e.getMessage() + "); the cached models are available." );
		}
		return models;
	}

	/** {@link #embed(SpimData2, List, String, String, String, boolean, int, int)} with the parameters of the dialog ({@link #getParameters(SpimData2, List, Source, boolean)}) */
	public static boolean embed( final SpimData2 data, final List< ViewId > viewIds, final Parameters p )
	{
		return embed( data, viewIds, p.label, p.model, p.arrayName, p.registeredFrame, p.blockSize, p.viewsInFlight );
	}

	/** {@link #embed(SpimData2, List, String, String, String, boolean, int, int)} with a local file, cubes along the image axes and {@code defaultViewsInFlight} views in the pool at a time */
	public static boolean embed( final SpimData2 data, final List< ViewId > viewIds, final String label, final Path modelFile, final String arrayName, final int blockSize )
	{
		return embed( data, viewIds, label, modelFile.toString(), arrayName, false, blockSize, defaultViewsInFlight );
	}

	/** {@link #embed(SpimData2, List, String, String, String, boolean, int, int)} with a local file and cubes along the image axes */
	public static boolean embed( final SpimData2 data, final List< ViewId > viewIds, final String label, final Path modelFile, final String arrayName, final int blockSize, final int viewsInFlight )
	{
		return embed( data, viewIds, label, modelFile.toString(), arrayName, false, blockSize, viewsInFlight );
	}

	/**
	 * Embeds the points of a label in the views that have it and stores the rows, then records the action: the blocks of
	 * {@code viewsInFlight} views at a time on a pool of {@link Threads#numThreads()} threads, every view written as soon as its
	 * blocks are done ({@link InterestPointEmbedding#embedViews}).
	 *
	 * @param data the dataset
	 * @param viewIds the views (those without the label are skipped)
	 * @param label the label (a filtered label embeds and stores under its base)
	 * @param modelSpec the ONNX file (with its sidecar next to it), or a hub model {@code hf://<namespace>/<name>[@<revision>][/<file>]}
	 *        (downloaded into {@link ModelHub#defaultCacheDir()} unless cached, pinned to its commit)
	 * @param arrayName the array the rows go to
	 * @param registeredFrame whether the cubes follow the rotation of each view's current registration instead of the image axes
	 *        (the rotation is stored with the view's rows)
	 * @param blockSize points per inference call
	 * @param viewsInFlight views whose blocks are in the pool at a time (their points and opened images are in memory at once)
	 * @return whether rows were computed (they are in memory and written when the dataset is saved); false also if the dataset
	 *         lists the label without data for a view ({@link MissingInterestPoints}), which the log reports
	 * @throws RuntimeException if a view cannot be embedded (e.g. a label without detection parameters); an array that got no rows is not left behind
	 */
	public static boolean embed( final SpimData2 data, final List< ViewId > viewIds, final String label, final String modelSpec, final String arrayName, final boolean registeredFrame, final int blockSize, final int viewsInFlight )
	{
		// interest points the dataset lists without data cannot be embedded (the explorer asks what to do about them before it gets here)
		final SortedMap< String, List< ViewId > > missing =
				MissingInterestPoints.find( data.getViewInterestPoints(), InterestPointTools.viewsWithLabel( data, label, viewIds ), Collections.singletonList( label ) );

		if ( !missing.isEmpty() )
		{
			for ( final String line : MissingInterestPoints.describe( data.getViewInterestPoints(), missing ) )
				IOFunctions.println( line );

			IOFunctions.println( "Nothing was embedded: remove these interest points from the dataset or detect them again (the Interest Point Explorer offers both)." );
			return false;
		}

		final EmbeddingModel model;
		final ModelHub.Local local;
		try
		{
			local = ModelHub.localModel( modelSpec, ModelHub.defaultCacheDir(), ModelHub.defaultTimeout );
			model = EmbeddingModel.load( local.path() );
		}
		catch ( final IOException e )
		{
			IOFunctions.println( "Cannot load the model '" + modelSpec + "': " + e.getMessage() );
			return false;
		}
		IOFunctions.println( "Model: " + local.spec() + " = " + model );

		if ( registeredFrame && InterestPointEmbedding.registeredFrameNote( model.contract() ) != null )
			IOFunctions.println( InterestPointEmbedding.registeredFrameNote( model.contract() ) );

		final List< ViewId > views = InterestPointTools.viewsWithLabel( data, label, viewIds );
		if ( views.isEmpty() )
		{
			IOFunctions.println( "None of the " + viewIds.size() + " selected view(s) has interest points '" + label + "'." );
			return false;
		}
		if ( views.size() < viewIds.size() )
			IOFunctions.println( "NOTE: " + ( viewIds.size() - views.size() ) + " of the selected views have no interest points '" + label + "' and are skipped." );

		// the arrays of the (base label, timepoint) groups the views belong to, once each
		final HashSet< String > prepared = new HashSet<>();
		final ArrayList< Runnable > removeIfEmpty = new ArrayList<>();
		for ( final ViewId view : views )
		{
			final ViewInterestPointLists lists = data.getViewInterestPoints().getViewInterestPointLists( view );
			final String base = InterestPointArrays.baseLabel( lists, label );
			final URI baseDir = lists.getInterestPointList( base ).getBasePath();
			final int timepoint = view.getTimePointId();
			if ( prepared.add( baseDir + "|" + base + "|" + timepoint ) )
			{
				// in memory, as the rows below: written when the dataset is saved
				final boolean fresh = InterestPointEmbedding.stageArray( baseDir, base, timepoint, arrayName, model.contract(), WRITER );
				removeIfEmpty.add( () ->
				{
					// what this call defined is taken back (an array of another model that it was to replace stays) ...
					if ( fresh )
						InterestPointArrays.forgetStaged( baseDir, base, timepoint, arrayName );

					// ... and an array without rows (left in the store by an earlier version) goes with the next save
					final Attributes array = InterestPointArrays.attributes( baseDir, base, timepoint, arrayName );
					if ( array != null && InterestPointArrays.rows( baseDir, array ).isEmpty() )
						InterestPointArrays.stageRemove( baseDir, base, timepoint, arrayName );
				} );
			}
		}

		final ExecutorService service = Threads.createFixedExecutorService();
		final long t = System.currentTimeMillis();
		final long points;
		try
		{
			points = InterestPointEmbedding.embedViews( data, views, label, model, registeredFrame, blockSize, service, viewsInFlight, result ->
					InterestPointEmbedding.stage( data.getViewInterestPoints().getViewInterestPointLists( result.view() ).getInterestPointList( result.baseLabel() ).getBasePath(), arrayName, result ) );
		}
		catch ( final RuntimeException e )
		{
			// an array that got no rows is not left behind: it would be listed as an embedding of the label
			for ( final Runnable remove : removeIfEmpty )
			{
				try
				{
					remove.run();
				}
				catch ( final RuntimeException e2 )
				{
					IOFunctions.println( "Could not take back the empty array '" + arrayName + "': " + e2 );
				}
			}

			throw e;
		}
		finally
		{
			service.shutdown();
		}

		IOFunctions.println( "(" + new Date( System.currentTimeMillis() ) + "): Embedded " + points + " points of " + views.size() + " view(s), label '" + label + "', as array '" + arrayName + "'" + ( registeredFrame ? " (cubes in the registered frame)" : "" ) + " with " + Threads.numThreads() + " threads, " + viewsInFlight + " view(s) in parallel, in " + ( ( System.currentTimeMillis() - t ) / 1000 ) + " s. The vectors are in memory and are written when the dataset is saved." );

		final LinkedHashMap< String, String > params = ActionHistoryRecorder.params();
		ActionHistoryRecorder.put( params, "label", label );
		ActionHistoryRecorder.put( params, "model", local.spec() );
		ActionHistoryRecorder.put( params, "arrayName", arrayName );
		ActionHistoryRecorder.put( params, "registeredFrame", registeredFrame );
		ActionHistoryRecorder.put( params, "blockSize", blockSize );
		ActionHistoryRecorder.put( params, "fingerprint", model.contract().fingerprint() );
		ActionHistoryRecorder.record( data, ACTION_ID, Embed_Interest_Points.class.getName(), params, new ArrayList<>( views ), "interestpoints:" + label );

		return true;
	}

	public static void main( final String[] args )
	{
		new ij.ImageJ();
		new Embed_Interest_Points().run( null );
	}
}
