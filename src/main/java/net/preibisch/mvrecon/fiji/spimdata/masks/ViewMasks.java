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
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.img.array.ArrayImg;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.img.basictypeaccess.array.ByteArray;
import net.imglib2.loops.LoopBuilder;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.util.Intervals;
import net.imglib2.view.Views;

/**
 * The masks of a dataset ({@code SpimData2.getViewMasks()}, never null), stored in the XML ({@link XmlIoViewMasks}).
 *
 * <p>
 * <b>One mask per view.</b> A view that has a mask uses it wherever masks are supported (detection, fusion); there
 * is no choice per processing step. A mask is binary: a pixel of the view is valid or it is not. A dataset without
 * masks behaves exactly as it did before masks existed, and its XML has no section for them.
 * </p>
 *
 * <h2>Definitions and assignments</h2>
 * Masks are <b>defined</b> once ({@link MaskDefinition}: a stored mask, a box set, or both; each definition has an
 * id) and <b>assigned</b> to views (a view, i.e. timepoint and view setup, to the id of a definition), so that "all
 * views" or "channel 1" is one definition with many assignments. This class keeps the two consistent: definitions
 * are immutable, changing the mask of some views gives those views another definition and leaves the views that
 * shared the old one alone, equal definitions are one definition, and a definition that no view uses is dropped. So
 * {@link #isEmpty()} means that no view has a mask.
 *
 * <h2>Where the parts of a mask live</h2>
 * <ul>
 * <li><b>Box sets</b> live in the XML only, and in memory until the dataset is saved.</li>
 * <li><b>Stored masks</b> live in {@code masks.zarr} next to the XML ({@link MaskStore}). This object remembers
 * which directory that is ({@link #getLocation()}): the directory the dataset was loaded from or last saved to. When
 * the dataset is saved to another directory, the save copies the stored masks it uses ({@code MaskTools.save}).</li>
 * <li><b>Masks made inside MVR</b> ({@link #hold}) wait in memory, like box sets, and are written into
 * {@code masks.zarr} when the dataset is saved. Not saved = gone.</li>
 * </ul>
 *
 * <p>
 * Loading a dataset never reads a mask. A stored mask whose data is gone is noticed when it is used
 * ({@link #levels(StoredMask)} fails); it is never taken as "everything is valid".
 * </p>
 *
 * <p>
 * All methods are thread-safe.
 * </p>
 */
public class ViewMasks
{
	private final TreeMap< Integer, MaskDefinition > definitions = new TreeMap<>();
	private final HashMap< ViewId, Integer > assignments = new HashMap<>();

	/** masks made in MVR that are not written yet, by name */
	private final LinkedHashMap< String, MaskStore.Levels > inMemory = new LinkedHashMap<>();

	/** the dataset directory next to whose XML the stored masks are, null if it is not known yet */
	private URI location;

	public ViewMasks() {}

	private static ViewId key( final ViewId view )
	{
		return new ViewId( view.getTimePointId(), view.getViewSetupId() );
	}

	/** @return whether no view has a mask */
	public synchronized boolean isEmpty()
	{
		return assignments.isEmpty();
	}

	/**
	 * @param view - a view
	 * @return the definition of its mask, null if the view has no mask
	 */
	public synchronized MaskDefinition get( final ViewId view )
	{
		final Integer id = assignments.get( key( view ) );

		return id == null ? null : definitions.get( id );
	}

	/**
	 * @param view - a view
	 * @return whether the view has a mask
	 */
	public synchronized boolean hasMask( final ViewId view )
	{
		return assignments.containsKey( key( view ) );
	}

	/**
	 * @param views - views
	 * @return whether any of them has a mask
	 */
	public synchronized boolean anyMask( final Collection< ? extends ViewId > views )
	{
		if ( assignments.isEmpty() )
			return false;

		for ( final ViewId view : views )
			if ( assignments.containsKey( key( view ) ) )
				return true;

		return false;
	}

	/** @return the definitions by id (a copy, sorted by id); every one is used by at least one view */
	public synchronized SortedMap< Integer, MaskDefinition > getDefinitions()
	{
		return new TreeMap<>( definitions );
	}

	/** @return the id of the definition of every view that has a mask (a copy, sorted by view) */
	public synchronized SortedMap< ViewId, Integer > getAssignments()
	{
		return new TreeMap<>( assignments );
	}

	/**
	 * @param id - the id of a definition
	 * @return the views that use it, sorted
	 */
	public synchronized List< ViewId > getViews( final int id )
	{
		final List< ViewId > views = new ArrayList<>();

		for ( final Map.Entry< ViewId, Integer > e : assignments.entrySet() )
			if ( e.getValue() == id )
				views.add( e.getKey() );

		views.sort( null );

		return views;
	}

	/**
	 * Gives views a mask. The views get one definition: an existing one that equals it, otherwise a new one.
	 * Whether a stored mask fits the views is not checked here ({@code MaskTools} does).
	 *
	 * @param views - the views
	 * @param definition - the definition of their mask; null or empty ({@link MaskDefinition#isEmpty()}) removes
	 * 		the masks of the views
	 */
	public synchronized void set( final Collection< ? extends ViewId > views, final MaskDefinition definition )
	{
		// first what the views had: an id that becomes free is taken again, so that ids stay small and stable
		for ( final ViewId view : views )
			assignments.remove( key( view ) );

		definitions.keySet().retainAll( new HashSet<>( assignments.values() ) );

		if ( definition != null && !definition.isEmpty() && !views.isEmpty() )
		{
			final int id = define( definition );

			for ( final ViewId view : views )
				assignments.put( key( view ), id );
		}

		dropUnused();
	}

	/**
	 * Removes the masks of views.
	 *
	 * @param views - the views
	 * @return the number of views that had a mask
	 */
	public synchronized int remove( final Collection< ? extends ViewId > views )
	{
		int removed = 0;

		for ( final ViewId view : views )
			if ( assignments.remove( key( view ) ) != null )
				++removed;

		dropUnused();

		return removed;
	}

	/**
	 * Drops the masks of all views but the given ones (a dataset that is reduced to some of its views).
	 *
	 * @param views - the views that stay
	 */
	public synchronized void retain( final Collection< ? extends ViewId > views )
	{
		final Set< ViewId > keep = new HashSet<>();

		for ( final ViewId view : views )
			keep.add( key( view ) );

		assignments.keySet().retainAll( keep );

		dropUnused();
	}

	/** @return the id of an equal definition, or the id under which the definition was added */
	private int define( final MaskDefinition definition )
	{
		for ( final Map.Entry< Integer, MaskDefinition > e : definitions.entrySet() )
			if ( e.getValue().equals( definition ) )
				return e.getKey();

		int id = 0;

		while ( definitions.containsKey( id ) )
			++id;

		definitions.put( id, definition );

		return id;
	}

	private void dropUnused()
	{
		definitions.keySet().retainAll( new HashSet<>( assignments.values() ) );

		// a mask that waits in memory and is used by no view any more is gone
		final Set< String > used = new HashSet<>();

		for ( final MaskDefinition definition : definitions.values() )
			if ( definition.hasStored() )
				used.add( definition.stored().name() );

		inMemory.keySet().retainAll( used );
	}

	/**
	 * For reading the XML: a definition with its id, and its views. An id that is taken is replaced.
	 *
	 * @param id - the id of the definition
	 * @param definition - the definition
	 * @param views - the views that use it
	 */
	synchronized void put( final int id, final MaskDefinition definition, final Collection< ? extends ViewId > views )
	{
		if ( definition == null || definition.isEmpty() || views.isEmpty() )
			return;

		definitions.put( id, definition );

		for ( final ViewId view : views )
			assignments.put( key( view ), id );

		dropUnused();
	}

	/**
	 * @return a copy: the same definitions (they are immutable), assignments, masks waiting in memory, and location
	 */
	public synchronized ViewMasks copy()
	{
		final ViewMasks copy = new ViewMasks();

		copy.definitions.putAll( definitions );
		copy.assignments.putAll( assignments );
		copy.inMemory.putAll( inMemory );
		copy.location = location;

		return copy;
	}

	/**
	 * The masks for a dataset whose views were renamed.
	 *
	 * @param oldToNew - the new view of an old view; a view that is not named loses its mask
	 * @return the masks of the new views: every new view has the definition of its old view (a new instance)
	 */
	public synchronized ViewMasks remapped( final Map< ? extends ViewId, ? extends ViewId > oldToNew )
	{
		final ViewMasks masks = new ViewMasks();

		masks.definitions.putAll( definitions );
		masks.inMemory.putAll( inMemory );
		masks.location = location;

		for ( final Map.Entry< ? extends ViewId, ? extends ViewId > e : oldToNew.entrySet() )
		{
			final Integer id = assignments.get( key( e.getKey() ) );

			if ( id != null && e.getValue() != null )
				masks.assignments.put( key( e.getValue() ), id );
		}

		masks.dropUnused();

		return masks;
	}

	// ------------------------------------------------------------------------------------------------
	// stored masks
	// ------------------------------------------------------------------------------------------------

	/**
	 * @return the dataset directory next to whose XML the stored masks are ({@code masks.zarr} in it): where the
	 * 		dataset was loaded from or last saved to; null if that is not known yet (a new dataset)
	 */
	public synchronized URI getLocation()
	{
		return location;
	}

	/**
	 * @param location - the dataset directory next to whose XML the stored masks are
	 */
	public synchronized void setLocation( final URI location )
	{
		this.location = location;
	}

	/** @return the store of the stored masks ({@link #getLocation()}), null if the location is not known yet */
	public synchronized MaskStore store()
	{
		return location == null ? null : MaskStore.get( location );
	}

	/**
	 * Holds a mask that was made inside MVR in memory, until the dataset is saved. It can be assigned to views at
	 * once ({@link #set}); a mask that no view uses is dropped again.
	 *
	 * @param mask - its name, plane and downsampling. The name must not be the one of another mask in memory; when
	 * 		the mask is written and the store has a mask of that name already, it gets another name.
	 * @param data - the mask: its dimensions are the axes of the plane in ascending order (3D: x, y, z; XY: x, y;
	 * 		XZ: x, z; YZ: y, z); 0 (or NaN) = invalid, anything else = valid. It is copied.
	 * @return the mask as it is held
	 */
	public synchronized MaskStore.Levels hold( final StoredMask mask, final RandomAccessibleInterval< ? extends RealType< ? > > data )
	{
		if ( data.numDimensions() != mask.plane().numDimensions() )
			throw new IllegalArgumentException( "A " + mask + " has " + mask.plane().numDimensions() + " dimensions, the image has " + data.numDimensions() + "." );

		if ( inMemory.containsKey( mask.name() ) )
			throw new IllegalArgumentException( "A mask '" + mask.name() + "' is held in memory already." );

		if ( Intervals.numElements( data ) > Integer.MAX_VALUE - 8 )
			throw new IllegalArgumentException( "A mask of " + Intervals.numElements( data ) + " pixels cannot be held in memory. Write it as an OME-Zarr and import it." );

		final ArrayImg< UnsignedByteType, ByteArray > copy = ArrayImgs.unsignedBytes( data.dimensionsAsLongArray() );

		LoopBuilder.setImages( Views.zeroMin( MaskStore.binary( data ) ), copy ).forEachPixel( ( i, o ) -> o.set( i ) );

		final MaskStore.Levels levels = MaskStore.Levels.inMemory( mask, copy );

		inMemory.put( mask.name(), levels );

		return levels;
	}

	/** @return the masks that wait in memory to be written, by name (a copy) */
	public synchronized Map< String, MaskStore.Levels > held()
	{
		return new LinkedHashMap<>( inMemory );
	}

	/**
	 * For the save of the dataset: a mask that waited in memory was written (under its name or another one).
	 *
	 * @param name - the name of the mask in memory
	 * @param writtenAs - the name it has in the store
	 */
	public synchronized void written( final String name, final String writtenAs )
	{
		inMemory.remove( name );

		if ( !name.equals( writtenAs ) )
			rename( name, writtenAs );
	}

	/**
	 * Renames a stored mask in all definitions (the data is not touched).
	 *
	 * @param name - the name the definitions use
	 * @param newName - the name they are to use
	 */
	public synchronized void rename( final String name, final String newName )
	{
		for ( final Map.Entry< Integer, MaskDefinition > e : definitions.entrySet() )
		{
			final StoredMask stored = e.getValue().stored();

			if ( stored != null && stored.name().equals( name ) )
				e.setValue( e.getValue().withStored( new StoredMask( newName, stored.plane(), stored.downsampling() ) ) );
		}

		final MaskStore.Levels held = inMemory.remove( name );

		if ( held != null )
			inMemory.put( newName, MaskStore.Levels.inMemory( new StoredMask( newName, held.mask().plane(), held.mask().downsampling() ), held.image( 0 ) ) );
	}

	/** @return the stored masks that the definitions use (those waiting in memory included), each once */
	public synchronized List< StoredMask > storedMasks()
	{
		final List< StoredMask > stored = new ArrayList<>();

		for ( final MaskDefinition definition : definitions.values() )
			if ( definition.hasStored() && !stored.contains( definition.stored() ) )
				stored.add( definition.stored() );

		return stored;
	}

	/**
	 * Opens a stored mask: the one waiting in memory under that name, otherwise the one in {@code masks.zarr} at
	 * the {@link #getLocation() location}. Only metadata is read.
	 *
	 * @param mask - a stored mask as a definition refers to it
	 * @return the opened mask
	 * @throws IllegalStateException if the data of the mask does not exist (the message names where it should be),
	 * 		or it is not the mask the definition describes
	 */
	public MaskStore.Levels levels( final StoredMask mask )
	{
		final MaskStore store;

		synchronized ( this )
		{
			final MaskStore.Levels held = inMemory.get( mask.name() );

			if ( held != null )
			{
				if ( !held.mask().equals( mask ) )
					throw new IllegalStateException( "The mask '" + mask.name() + "' in memory is a " + held.mask() + ", but it is used as a " + mask + "." );

				return held;
			}

			store = store();
		}

		if ( store == null )
			throw new IllegalStateException( "The data of the mask '" + mask.name() + "' does not exist: the dataset has no location yet, and no mask of that name is held in memory." );

		return store.levels( mask );
	}

	@Override
	public synchronized String toString()
	{
		return definitions.size() + " mask definition(s) for " + assignments.size() + " view(s)" + ( inMemory.isEmpty() ? "" : ", " + inMemory.size() + " mask(s) in memory" );
	}
}
