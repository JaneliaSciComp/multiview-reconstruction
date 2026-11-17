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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.sequence.MultiResolutionImgLoader;
import mpicbg.spim.data.sequence.ViewDescription;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.Dimensions;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.RealInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.RealType;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.ViewExtent;
import net.preibisch.mvrecon.fiji.spimdata.ViewSetupUtils;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask.Plane;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import util.URITools;

/**
 * What can be done with the masks of a dataset ({@link ViewMasks}): add and remove boxes, add a bounding box that
 * was drawn in world coordinates, import masks made elsewhere, hold masks made in MVR until the dataset is saved,
 * remove masks, and write what waits when the dataset is saved.
 *
 * <p>
 * Everything changes the dataset in memory; the XML is not saved here. A mask that is imported is copied into
 * {@code masks.zarr} at once (it is data, like a resaved image), box sets and masks made in MVR wait for the save of
 * the dataset.
 * </p>
 *
 * <p>
 * <b>Masks and what exists already.</b> A mask acts when something is computed: detection finds no interest points
 * where a view is not valid, fusion takes no pixel from there. Interest points that are stored already for a region
 * that is masked later stay as they are until the view is detected again, and the detection parameters of a label
 * do not record the mask.
 * </p>
 */
public class MaskTools
{
	private MaskTools() {}

	// ------------------------------------------------------------------------------------------------
	// the stored image of a view
	// ------------------------------------------------------------------------------------------------

	/**
	 * @param data - the dataset
	 * @param view - a view
	 * @return the size (W, H, D) in pixels of the stored image of the view at full resolution, which masks are
	 * 		defined on: the raw stack of a sheared view, the image of any other (loaded if the XML has no size)
	 */
	public static long[] rawSize( final SpimData2 data, final ViewId view )
	{
		final ViewDescription vd = data.getSequenceDescription().getViewDescription( view );

		if ( vd == null )
			throw new IllegalArgumentException( "The dataset has no view " + Group.pvid( view ) + "." );

		Dimensions size = ViewExtent.size( vd.getViewSetup() );

		if ( size == null )
			size = ViewSetupUtils.getSizeOrLoad( vd.getViewSetup(), vd.getTimePoint(), data.getSequenceDescription().getImgLoader() );

		return size.dimensionsAsLongArray();
	}

	/**
	 * @param data - the dataset
	 * @param view - a view
	 * @return the transformation of the pixels of the stored image of the view at full resolution (the raw stack)
	 * 		to world coordinates as the view is registered now (a new instance): the registration of the view, for a
	 * 		sheared view in front of it the mapping of raw pixels to its canvas
	 */
	public static AffineTransform3D rawToWorld( final SpimData2 data, final ViewId view )
	{
		final ViewRegistration registration = data.getViewRegistrations().getViewRegistration( view );

		if ( registration == null )
			throw new IllegalArgumentException( "The dataset has no registration for the view " + Group.pvid( view ) + "." );

		registration.updateModel();

		final AffineTransform3D t = registration.getModel().copy();

		final BasicViewSetup setup = data.getSequenceDescription().getViewSetups().get( view.getViewSetupId() );
		final ViewExtent extent = ViewExtent.of( setup );

		if ( extent != null && !extent.isImageBox() )
			t.concatenate( extent.boxToView() );

		return t;
	}

	// ------------------------------------------------------------------------------------------------
	// box sets
	// ------------------------------------------------------------------------------------------------

	/**
	 * Adds a box to the masks of views (a view without a mask gets one). The stored masks of the views are kept.
	 *
	 * @param data - the dataset
	 * @param views - the views
	 * @param box - the box, in the pixel coordinates of the stored image of each view at full resolution (or behind
	 * 		its own affine from there)
	 */
	public static void addBox( final SpimData2 data, final Collection< ? extends ViewId > views, final MaskBox box )
	{
		modify( data.getViewMasks(), views, ( view, definition ) -> definition.withBoxes( definition.boxes().with( box ) ) );
	}

	/**
	 * Adds a bounding box that is defined in world coordinates (e.g. drawn in BigDataViewer) to the masks of views:
	 * every view gets the box behind the transformation of its stored-image pixels to world coordinates as the view
	 * is registered at this moment ({@link #rawToWorld}), frozen. The box therefore stays on the data of each view
	 * when the view is registered again.
	 *
	 * @param data - the dataset
	 * @param views - the views
	 * @param worldBox - the box in world coordinates (bounds inclusive)
	 * @param additive - whether the pixels in the box are valid (additive) or invalid (subtractive)
	 */
	public static void addWorldBox( final SpimData2 data, final Collection< ? extends ViewId > views, final RealInterval worldBox, final boolean additive )
	{
		// the registrations first: nothing is changed if one is missing
		final Map< ViewId, MaskBox > boxes = new LinkedHashMap<>();

		for ( final ViewId view : views )
			boxes.put( new ViewId( view.getTimePointId(), view.getViewSetupId() ), MaskBox.of( worldBox, additive, rawToWorld( data, view ) ) );

		modify( data.getViewMasks(), views, ( view, definition ) -> definition.withBoxes( definition.boxes().with( boxes.get( view ) ) ) );
	}

	/**
	 * Removes a box from the masks of views (all boxes that equal it).
	 *
	 * @param data - the dataset
	 * @param views - the views
	 * @param box - the box
	 * @return the number of views that had the box
	 */
	public static int removeBox( final SpimData2 data, final Collection< ? extends ViewId > views, final MaskBox box )
	{
		final int[] count = new int[ 1 ];

		modify( data.getViewMasks(), views, ( view, definition ) -> {
			final BoxSet without = definition.boxes().without( box );

			if ( without != definition.boxes() )
				++count[ 0 ];

			return definition.withBoxes( without );
		} );

		return count[ 0 ];
	}

	/**
	 * Removes all boxes from the masks of views. Their stored masks are kept; a view that only had boxes has no
	 * mask afterwards.
	 *
	 * @param data - the dataset
	 * @param views - the views
	 * @return the number of views that had boxes
	 */
	public static int removeBoxes( final SpimData2 data, final Collection< ? extends ViewId > views )
	{
		final int[] count = new int[ 1 ];

		modify( data.getViewMasks(), views, ( view, definition ) -> {
			if ( definition.hasBoxes() )
				++count[ 0 ];

			return definition.withBoxes( null );
		} );

		return count[ 0 ];
	}

	/**
	 * Removes the masks of views: their boxes and the assignment of their stored masks. The data of a stored mask
	 * stays in {@code masks.zarr}.
	 *
	 * @param data - the dataset
	 * @param views - the views
	 * @return the number of views that had a mask
	 */
	public static int removeMasks( final SpimData2 data, final Collection< ? extends ViewId > views )
	{
		return data.getViewMasks().remove( views );
	}

	/** changes the definition of every view (an empty one for a view without a mask); views with equal results share a definition */
	private static void modify( final ViewMasks masks, final Collection< ? extends ViewId > views, final BiFunction< ViewId, MaskDefinition, MaskDefinition > change )
	{
		synchronized ( masks )
		{
			final Map< MaskDefinition, List< ViewId > > changed = new LinkedHashMap<>();

			for ( final ViewId v : views )
			{
				final ViewId view = new ViewId( v.getTimePointId(), v.getViewSetupId() );
				final MaskDefinition old = masks.get( view );

				changed.computeIfAbsent( change.apply( view, old == null ? new MaskDefinition( null, null ) : old ), d -> new ArrayList<>() ).add( view );
			}

			changed.forEach( ( definition, list ) -> masks.set( list, definition ) );
		}
	}

	// ------------------------------------------------------------------------------------------------
	// stored masks
	// ------------------------------------------------------------------------------------------------

	/**
	 * Gives views a stored mask that is in the dataset's {@code masks.zarr} (or waits in memory). Their boxes are
	 * kept, a stored mask they had is replaced.
	 *
	 * @param data - the dataset
	 * @param views - the views
	 * @param mask - the stored mask
	 * @throws IllegalArgumentException if the mask does not fit the stored image of a view (nothing is changed)
	 * @throws IllegalStateException if the data of the mask does not exist
	 */
	public static void assign( final SpimData2 data, final Collection< ? extends ViewId > views, final StoredMask mask )
	{
		final ViewMasks masks = data.getViewMasks();

		checkFits( data, views, mask, masks.levels( mask ).size( 0 ) );

		modify( masks, views, ( view, definition ) -> definition.withStored( mask ) );
	}

	/**
	 * A stored mask must fit the stored image of every view it is assigned to.
	 *
	 * @param maskSize - the size (x, y, z) of the mask in voxels (the axis a 2D mask is constant along is ignored)
	 * @throws IllegalArgumentException if it does not; the message names the first view and the sizes
	 */
	private static void checkFits( final SpimData2 data, final Collection< ? extends ViewId > views, final StoredMask mask, final long[] maskSize )
	{
		for ( final ViewId view : views )
		{
			final long[] rawSize = rawSize( data, view );

			if ( !mask.fits( maskSize, rawSize ) )
				throw new IllegalArgumentException( "The " + mask + " has the size " + Arrays.toString( mask.plane().fromXYZ( maskSize ) ) + " (" + mask.plane() + "). That does not fit the stored image of the view "
						+ Group.pvid( view ) + ", " + Arrays.toString( rawSize ) + " pixels (x, y, z), at the downsampling " + Arrays.toString( mask.downsampling() ) + " of the mask. Nothing was changed." );
		}
	}

	/**
	 * The levels a stored mask should have for views: the levels of the image pyramids of the views that are coarser
	 * than the mask and made of whole voxels of it, as factors relative to the mask. A view on an image loader
	 * without a pyramid asks for none.
	 *
	 * @param data - the dataset
	 * @param views - the views the mask is for
	 * @param mask - the mask (its plane and its downsampling)
	 * @return the factors (x, y, z) of the coarser levels relative to level 0 of the mask, each once
	 */
	public static List< long[] > levelFactors( final SpimData2 data, final Collection< ? extends ViewId > views, final StoredMask mask )
	{
		final List< long[] > levels = new ArrayList<>();
		final BasicImgLoader loader = data.getSequenceDescription().getImgLoader();

		if ( !( loader instanceof MultiResolutionImgLoader ) )
			return levels;

		final long[] m = mask.downsampling();
		final List< Integer > setups = new ArrayList<>();

		for ( final ViewId view : views )
		{
			if ( setups.contains( view.getViewSetupId() ) )
				continue;

			setups.add( view.getViewSetupId() );

			for ( final double[] resolution : ( ( MultiResolutionImgLoader ) loader ).getSetupImgLoader( view.getViewSetupId() ).getMipmapResolutions() )
			{
				final long[] relative = new long[] { 1, 1, 1 };
				boolean nests = true, coarser = false;

				for ( int d = 0; d < 3 && nests; ++d )
				{
					if ( mask.plane().dimensionOf( d ) < 0 )
						continue;

					final long f = Math.round( resolution[ d ] );

					nests = Math.abs( resolution[ d ] - f ) < 1e-6 && f >= m[ d ] && f % m[ d ] == 0;

					if ( nests )
					{
						relative[ d ] = f / m[ d ];
						coarser |= relative[ d ] > 1;
					}
				}

				if ( nests && coarser && levels.stream().noneMatch( l -> Arrays.equals( l, relative ) ) )
					levels.add( relative );
			}
		}

		return levels;
	}

	/**
	 * Imports a mask that was made elsewhere and assigns it to views: the mask (an OME-Zarr image or a Zarr array,
	 * see {@link MaskStore#readSource}) is copied into the dataset's {@code masks.zarr} with every value that is
	 * not 0 as 255, coarser levels are made with AND for the image pyramids of the views
	 * ({@link #levelFactors}), and the marker of a conforming mask is written. The copy gets a name that is free.
	 * <p>
	 * A mask that lies in the dataset's {@code masks.zarr} already and is conforming (it has the marker) is not
	 * copied, only assigned. One that lies there without the marker is copied under another name; the original is
	 * left alone.
	 * <p>
	 * The dataset is changed in memory; save it to keep the assignment.
	 *
	 * @param data - the dataset (it must have a location: {@code masks.zarr} lies next to its XML)
	 * @param views - the views that get the mask; their boxes are kept, a stored mask they had is replaced
	 * @param container - the Zarr container of the mask
	 * @param group - the OME-Zarr image or the array in the container, "" for the container itself
	 * @param plane - {@link Plane#XYZ} for a 3D mask, the plane of a 2D mask; null to take it from the mask (3
	 * 		dimensions, or 2 whose axes name the plane). A 2D mask is given as the two axes of its plane in ascending
	 * 		order (XY: x, y; XZ: x, z; YZ: y, z as the N5 API reports them, i.e. arrays of the shapes (y, x), (z, x),
	 * 		(z, y)), whatever its axes are called.
	 * @param downsampling - the downsampling (x, y, z) of the stored image the mask is defined at; null for full
	 * 		resolution
	 * @param name - the name of the mask in {@code masks.zarr}; null for the name of the group or of the container
	 * @return the stored mask as the views now use it
	 * @throws IllegalArgumentException if the location is no mask, a 2D mask does not say its plane, or the mask does
	 * 		not fit the stored image of a view (nothing is copied or changed then)
	 */
	public static StoredMask importMask(
			final SpimData2 data,
			final Collection< ? extends ViewId > views,
			final URI container,
			final String group,
			final Plane plane,
			final long[] downsampling,
			final String name )
	{
		final ViewMasks masks = data.getViewMasks();
		final MaskStore store = masks.store();

		if ( store == null )
			throw new IllegalStateException( "The dataset has no location, masks cannot be imported: masks.zarr lies next to the XML." );

		final String path = group == null || group.equals( "/" ) ? "" : group;

		// in the store already, and conforming: nothing to copy
		if ( store.isContainer( container ) && !path.isEmpty() && store.isConforming( path ) )
		{
			final MaskStore.Marker marker = store.marker( path );
			final StoredMask mask = new StoredMask( path, Plane.valueOf( marker.plane ), marker.downsampling );

			if ( ( plane != null && plane != mask.plane() ) || ( downsampling != null && !mask.equals( new StoredMask( path, mask.plane(), downsampling ) ) ) )
				throw new IllegalArgumentException( "'" + store.location( path ) + "' is a " + mask + ", not a mask with the plane " + plane + " and the downsampling " + Arrays.toString( downsampling ) + "." );

			assign( data, views, mask );

			IOFunctions.println( "The mask '" + store.location( path ) + "' is in the dataset's " + MaskStore.CONTAINER + " already and conforming; it was assigned to " + views.size() + " view(s) without copying it." );

			return mask;
		}

		final MaskStore.Source source = MaskStore.readSource( container, path );
		final Plane p = plane != null ? plane : source.plane;

		if ( p == null )
			throw new IllegalArgumentException( "The mask '" + source.location + "' is 2D and its axes do not name its plane. Say whether it is an XY, XZ or YZ mask." );

		if ( p.numDimensions() != source.image.numDimensions() )
			throw new IllegalArgumentException( "The mask '" + source.location + "' has " + source.image.numDimensions() + " dimensions, it cannot be a " + ( p == Plane.XYZ ? "3D" : "2D " + p ) + " mask." );

		final StoredMask mask = new StoredMask( store.uniqueName( name != null ? name : defaultName( container, path ) ), p, downsampling );

		// before anything is written
		checkFits( data, views, mask, p.toXYZ( source.image.dimensionsAsLongArray(), 1 ) );

		final List< long[] > levels = levelFactors( data, views, mask );

		IOFunctions.println( "Importing the mask '" + source.location + "' as '" + store.location( mask.name() ) + "' (" + mask + ", " + levels.size() + " coarser level(s)) ..." );

		store.write( mask, source.image, levels );

		modify( masks, views, ( view, definition ) -> definition.withStored( mask ) );

		IOFunctions.println( "The mask '" + mask.name() + "' was assigned to " + views.size() + " view(s)." );

		return mask;
	}

	/** the name of a mask from where it lies: the last element of the group, or the container without its extension */
	private static String defaultName( final URI container, final String group )
	{
		String name = group;

		if ( name.isEmpty() )
		{
			name = URITools.getFileName( container );

			if ( name == null || name.isEmpty() )
			{
				name = container.getPath() == null ? "mask" : container.getPath();

				while ( name.endsWith( "/" ) )
					name = name.substring( 0, name.length() - 1 );
			}
		}

		name = name.substring( name.lastIndexOf( '/' ) + 1 );

		for ( final String extension : new String[] { ".ome.zarr", ".zarr" } )
			if ( name.toLowerCase().endsWith( extension ) )
				name = name.substring( 0, name.length() - extension.length() );

		return name.isEmpty() ? "mask" : name;
	}

	/**
	 * The path of the mask of a view from a pattern: {@code {t}} is replaced by the id of the timepoint,
	 * {@code {s}} by the id of the view setup, {@code {c}} by the id of the channel, {@code {a}} of the angle,
	 * {@code {i}} of the illumination and {@code {x}} of the tile. A repeated letter pads with zeros:
	 * {@code {ccc}} gives 003.
	 *
	 * @param pattern - a path with placeholders, e.g. {@code /data/masks/tissue_ch{c}.zarr}
	 * @param data - the dataset
	 * @param view - the view
	 * @return the path for the view
	 */
	public static String resolve( final String pattern, final SpimData2 data, final ViewId view )
	{
		final ViewSetup setup = data.getSequenceDescription().getViewSetups().get( view.getViewSetupId() );
		final Matcher m = Pattern.compile( "\\{(t+|s+|c+|a+|i+|x+)\\}" ).matcher( pattern );
		final StringBuffer s = new StringBuffer();

		while ( m.find() )
		{
			final String letters = m.group( 1 );
			final int id;

			switch ( letters.charAt( 0 ) )
			{
			case 't': id = view.getTimePointId(); break;
			case 's': id = view.getViewSetupId(); break;
			case 'c': id = setup.getChannel().getId(); break;
			case 'a': id = setup.getAngle().getId(); break;
			case 'i': id = setup.getIllumination().getId(); break;
			default: id = setup.getTile().getId(); break;
			}

			m.appendReplacement( s, Matcher.quoteReplacement( String.format( "%0" + letters.length() + "d", id ) ) );
		}

		m.appendTail( s );

		return s.toString();
	}

	/**
	 * Imports masks made elsewhere for views, from one path or a pattern of paths ({@link #resolve}): one mask for
	 * all views (a path without a placeholder), one per channel ({@code {c}}), or one per view (e.g. {@code {t}}
	 * and {@code {s}}). Views whose paths are the same share one mask. In a path the container ends with the first
	 * element whose name ends with {@code .zarr}, what follows is the group in it ({@link MaskStore#splitPath}).
	 * See {@link #importMask} for what an import does; the masks are imported one after the other, and a mask that
	 * does not fit stops the import with the masks before it imported.
	 *
	 * @param data - the dataset
	 * @param views - the views that get masks
	 * @param pattern - the path of the mask, with placeholders for more than one mask
	 * @param plane - {@link Plane#XYZ} for 3D masks, the plane of 2D masks; null to take it from each mask
	 * @param downsampling - the downsampling (x, y, z) of the stored image the masks are defined at; null for full
	 * 		resolution
	 * @return the stored mask of every path that was imported, in the order of the views
	 */
	public static Map< String, StoredMask > importMasks(
			final SpimData2 data,
			final Collection< ? extends ViewId > views,
			final String pattern,
			final Plane plane,
			final long[] downsampling )
	{
		final Map< String, List< ViewId > > paths = new LinkedHashMap<>();

		for ( final ViewId view : views )
			paths.computeIfAbsent( resolve( pattern, data, view ), p -> new ArrayList<>() ).add( view );

		final Map< String, StoredMask > imported = new LinkedHashMap<>();

		for ( final Map.Entry< String, List< ViewId > > e : paths.entrySet() )
		{
			final String[] location = MaskStore.splitPath( e.getKey() );

			imported.put( e.getKey(), importMask( data, e.getValue(), URITools.toURI( location[ 0 ] ), location[ 1 ], plane, downsampling, null ) );
		}

		return imported;
	}

	/**
	 * Gives views a mask that was made inside MVR: it is held in memory and written into the dataset's
	 * {@code masks.zarr} when the dataset is saved ({@link #save}), with the coarser levels of the pyramids of its
	 * views. Until then it is used from memory. Not saved = gone.
	 *
	 * @param data - the dataset
	 * @param views - the views that get the mask; their boxes are kept, a stored mask they had is replaced
	 * @param mask - the mask: its dimensions are the axes of the plane in ascending order (3D: x, y, z; XY: x, y;
	 * 		XZ: x, z; YZ: y, z); 0 (or NaN) = invalid, anything else = valid. It is copied.
	 * @param plane - {@link Plane#XYZ} for a 3D mask, otherwise the plane of a 2D mask (it is constant along the
	 * 		third axis)
	 * @param downsampling - the downsampling (x, y, z) of the stored image the mask is defined at; null for full
	 * 		resolution
	 * @param name - a name for the mask; it gets a number appended if the name is taken
	 * @return the stored mask as the views now use it
	 * @throws IllegalArgumentException if the mask does not fit the stored image of a view (nothing is changed)
	 */
	public static StoredMask addMask(
			final SpimData2 data,
			final Collection< ? extends ViewId > views,
			final RandomAccessibleInterval< ? extends RealType< ? > > mask,
			final Plane plane,
			final long[] downsampling,
			final String name )
	{
		final ViewMasks masks = data.getViewMasks();

		if ( views.isEmpty() )
			throw new IllegalArgumentException( "A mask needs at least one view that uses it." );

		synchronized ( masks )
		{
			final String base = name == null || name.trim().isEmpty() ? "mask" : name.trim().replaceAll( "[^A-Za-z0-9._-]+", "_" );
			final MaskStore store = masks.store();

			// free in memory and, as far as it can be known now, in the store
			String free = base;

			for ( int i = 2; masks.held().containsKey( free ) || ( store != null && store.exists( free ) ); ++i )
				free = base + "-" + i;

			final StoredMask stored = new StoredMask( free, plane, downsampling );

			if ( mask.numDimensions() != plane.numDimensions() )
				throw new IllegalArgumentException( "A " + stored + " has " + plane.numDimensions() + " dimensions, the image has " + mask.numDimensions() + "." );

			checkFits( data, views, stored, plane.toXYZ( mask.dimensionsAsLongArray(), 1 ) );

			masks.hold( stored, mask );
			modify( masks, views, ( view, definition ) -> definition.withStored( stored ) );

			return stored;
		}
	}

	// ------------------------------------------------------------------------------------------------
	// saving
	// ------------------------------------------------------------------------------------------------

	/**
	 * What the save of a dataset does for its masks, before the XML is written: the stored masks that the dataset
	 * uses are brought to {@code masks.zarr} next to the XML.
	 * <ul>
	 * <li>If the dataset is saved to another directory than the one its stored masks are in, the masks are copied
	 * there (a mask of the same name, plane, levels and sizes that is there already is taken to be the same; a
	 * different one of the same name makes the copy get another name). The masks at the old location stay. A mask
	 * whose data is gone cannot be copied: that is logged, and the XML goes on listing it.</li>
	 * <li>The masks that were made in MVR and wait in memory are written, with the coarser levels of the pyramids
	 * of their views.</li>
	 * </ul>
	 * Box sets need nothing: they are in the XML.
	 *
	 * @param data - the dataset, with the base path it is saved to
	 */
	public static void save( final SpimData2 data )
	{
		final ViewMasks masks = data.getViewMasks();
		final URI target = data.getBasePathURI();

		synchronized ( masks )
		{
			if ( masks.isEmpty() || target == null )
			{
				if ( target != null )
					masks.setLocation( target );

				return;
			}

			final MaskStore targetStore = MaskStore.get( target );
			final MaskStore sourceStore = masks.store();
			final Map< String, MaskStore.Levels > held = masks.held();

			if ( sourceStore != null && sourceStore != targetStore )
			{
				for ( final StoredMask mask : masks.storedMasks() )
				{
					if ( held.containsKey( mask.name() ) || targetStore.hasSame( sourceStore, mask ) )
						continue;

					if ( !sourceStore.exists( mask.name() ) )
					{
						IOFunctions.println( "WARNING: the data of the mask '" + mask.name() + "' does not exist (" + sourceStore.location( mask.name() ) + "), it cannot be copied to " + targetStore.getContainerURI() + ". The XML goes on listing it." );
						continue;
					}

					final String name = targetStore.uniqueName( mask.name() );

					targetStore.copyFrom( sourceStore, mask, name );

					if ( !name.equals( mask.name() ) )
						masks.rename( mask.name(), name );

					IOFunctions.println( "Copied the mask '" + mask.name() + "' to " + targetStore.location( name ) + "." );
				}
			}

			masks.setLocation( target );

			for ( final MaskStore.Levels levels : held.values() )
			{
				final StoredMask mask = levels.mask();
				final StoredMask written = new StoredMask( targetStore.uniqueName( mask.name() ), mask.plane(), mask.downsampling() );

				targetStore.write( written, levels.image( 0 ), levelFactors( data, viewsOf( masks, mask ), written ) );
				masks.written( mask.name(), written.name() );

				IOFunctions.println( "Saved the mask '" + written.name() + "' to " + targetStore.location( written.name() ) + "." );
			}
		}
	}

	/** @return the views whose mask has the stored mask */
	private static List< ViewId > viewsOf( final ViewMasks masks, final StoredMask mask )
	{
		final List< ViewId > views = new ArrayList<>();
		final Map< Integer, MaskDefinition > definitions = masks.getDefinitions();

		for ( final Map.Entry< ViewId, Integer > e : masks.getAssignments().entrySet() )
			if ( mask.equals( definitions.get( e.getValue() ).stored() ) )
				views.add( e.getKey() );

		return views;
	}

	/**
	 * @param data - the dataset
	 * @param views - views
	 * @return the views of the list that have a mask
	 */
	public static List< ViewId > viewsWithMasks( final SpimData2 data, final Collection< ? extends ViewId > views )
	{
		final ViewMasks masks = data.getViewMasks();

		if ( masks.isEmpty() )
			return Collections.emptyList();

		final List< ViewId > masked = new ArrayList<>();

		for ( final ViewId view : views )
			if ( masks.hasMask( view ) )
				masked.add( view );

		return masked;
	}

	/**
	 * A short description of the mask of every view of a list, for the log.
	 *
	 * @param data - the dataset
	 * @param views - views
	 * @return per mask definition that the views use a line with the number of views, in the order of the ids
	 */
	public static List< String > describe( final SpimData2 data, final Collection< ? extends ViewId > views )
	{
		final ViewMasks masks = data.getViewMasks();
		final Map< MaskDefinition, Integer > count = new LinkedHashMap<>();

		for ( final ViewId view : views )
		{
			final MaskDefinition definition = masks.get( view );

			if ( definition != null )
				count.merge( definition, 1, Integer::sum );
		}

		final List< String > lines = new ArrayList<>();

		count.forEach( ( definition, n ) -> lines.add( n + " view(s): " + definition ) );

		return lines;
	}
}
