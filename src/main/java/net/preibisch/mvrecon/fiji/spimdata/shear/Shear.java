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

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;

import mpicbg.spim.data.generic.base.Entity;
import mpicbg.spim.data.generic.base.ViewSetupAttributes;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.sequence.Channel;
import net.imglib2.Dimensions;

/**
 * The shear of a stage-scanned stack as an attribute of a view setup: the nominal shear in raw pixels per plane and
 * the size of the raw stack. It is stored on the view setup (and not in the image loader) so that all planning code,
 * which gets view setups, sizes and registrations but no image loader, can read it; the wrapping image loader
 * ({@code ShearViewerImgLoader}) takes it from there as well. A view setup without this attribute is not sheared.
 *
 * <p>
 * Definition and sign: raw pixel (x, y, z) belongs at X = x + sx * z, Y = y + sy * z. The size of the view setup
 * ({@link BasicViewSetup#getSize()}) of a sheared view is the level-0 canvas, the raw size is kept here. The maths is
 * in {@link ShearGeometry} ({@link #geometry()}).
 * </p>
 *
 * <p>
 * Like every view setup attribute it is an {@link Entity}: two instances are equal if they have the same id, and view
 * setups refer to it by id in the XML. So within a dataset one id must stand for one shear and raw size
 * ({@link #checkIds(Collection)}, checked when a dataset is saved), and view setups with the same values (the channels
 * of a tile, the tiles of an acquisition) share one instance; {@link #assign(Collection, BasicViewSetup, double,
 * double, long[])} does both. The shear is nothing to select or group views by: the grouping of views and the dialog
 * that queries a dataset ignore it.
 * </p>
 *
 * <p>
 * Read it with {@link #of(BasicViewSetup)}, not with {@code setup.getAttribute( Shear.class )}: the latter finds the
 * name of the attribute through the annotation index, and it casts whatever is stored under that name (code that
 * expects every view setup to have every attribute may have put a placeholder entity there).
 * </p>
 *
 * <p>
 * In the XML ({@link XmlIoShear}) the view setup refers to its shear by id, {@code <shear>0</shear>} among its
 * {@code <attributes>}, and the shears are listed once under {@code <Attributes name="shear">}. A dataset without
 * sheared views has neither.
 * </p>
 */
public class Shear extends Entity
{
	/** the name of the attribute: the key in {@link BasicViewSetup#getAttributes()} and in the XML */
	public static final String NAME = "shear";

	private double sx, sy;
	private long[] rawSize;

	/**
	 * @param id - the id of this shear among the shears of the dataset
	 * @param sx - the nominal shear along x in raw pixels per plane
	 * @param sy - the nominal shear along y in raw pixels per plane
	 * @param rawSize - the size of the raw stack at full resolution (W, H, D) in pixels
	 */
	public Shear( final int id, final double sx, final double sy, final long[] rawSize )
	{
		super( id );

		setValues( sx, sy, rawSize );
	}

	/**
	 * @param id - the id of this shear among the shears of the dataset
	 * @param sx - the nominal shear along x in raw pixels per plane
	 * @param sy - the nominal shear along y in raw pixels per plane
	 * @param rawSize - the size of the raw stack at full resolution (W, H, D) in pixels
	 */
	public Shear( final int id, final double sx, final double sy, final Dimensions rawSize )
	{
		this( id, sx, sy, rawSize.dimensionsAsLongArray() );
	}

	/** for the XML reader, which sets id and values afterwards */
	protected Shear()
	{}

	/** only for the XML reader ({@link XmlIoShear}) and the constructor */
	final void setValues( final double sx, final double sy, final long[] rawSize )
	{
		// validates the values
		new ShearGeometry( sx, sy, rawSize );

		this.sx = sx;
		this.sy = sy;
		this.rawSize = rawSize.clone();
	}

	/** @return the nominal shear along x in raw pixels per plane */
	public double getShearX() { return sx; }

	/** @return the nominal shear along y in raw pixels per plane */
	public double getShearY() { return sy; }

	/** @return the size of the raw stack at full resolution (W, H, D) in pixels */
	public long[] getRawSize() { return rawSize.clone(); }

	/** @return the geometry that follows from this shear and raw size (a new instance) */
	public ShearGeometry geometry()
	{
		return new ShearGeometry( sx, sy, rawSize );
	}

	/**
	 * @param sx - a nominal shear along x in raw pixels per plane
	 * @param sy - a nominal shear along y in raw pixels per plane
	 * @param rawSize - a raw size
	 * @return whether this shear has exactly these values (the id is not compared)
	 */
	public boolean hasValues( final double sx, final double sy, final long[] rawSize )
	{
		return Double.compare( this.sx, sx ) == 0 && Double.compare( this.sy, sy ) == 0 && Arrays.equals( this.rawSize, rawSize );
	}

	@Override
	public String toString()
	{
		return "Shear " + getId() + ": (" + sx + ", " + sy + ") px/plane, raw size " + rawSize[ 0 ] + "x" + rawSize[ 1 ] + "x" + rawSize[ 2 ];
	}

	/**
	 * The shear of a view setup.
	 *
	 * @param setup - a view setup
	 * @return its shear, or null if the view setup is not sheared (it has no attribute {@value #NAME}, or what is
	 * 		stored under that name is not a shear)
	 */
	public static Shear of( final BasicViewSetup setup )
	{
		if ( setup == null )
			return null;

		final Entity attribute = setup.getAttributes().get( NAME );

		return attribute instanceof Shear ? ( Shear ) attribute : null;
	}

	/**
	 * @param setup - a view setup
	 * @return whether the view setup has a shear
	 */
	public static boolean isSheared( final BasicViewSetup setup )
	{
		return of( setup ) != null;
	}

	/**
	 * @param setups - view setups
	 * @return whether any of the view setups has a shear
	 */
	public static boolean anySheared( final Collection< ? extends BasicViewSetup > setups )
	{
		for ( final BasicViewSetup setup : setups )
			if ( of( setup ) != null )
				return true;

		return false;
	}

	/**
	 * Sets (or replaces) the shear of a view setup. The size and the registrations of the view setup are not changed.
	 *
	 * @param setup - a view setup
	 * @param shear - its shear, or null to remove it
	 */
	public static void set( final BasicViewSetup setup, final Shear shear )
	{
		if ( shear == null )
			setup.getAttributes().remove( NAME );
		else
			setup.getAttributes().put( NAME, shear );
	}

	/**
	 * Removes the shear of a view setup. The size and the registrations of the view setup are not changed.
	 *
	 * @param setup - a view setup
	 * @return the shear it had, or null
	 */
	public static Shear remove( final BasicViewSetup setup )
	{
		final Shear shear = of( setup );

		setup.getAttributes().remove( NAME );

		return shear;
	}

	/**
	 * Sets the shear of a view setup, sharing the instance with the view setups of the dataset that have the same
	 * shear and raw size: if one of {@code allSetups} already has a shear with exactly these values it is reused,
	 * otherwise a new one with the smallest id that none of them uses is created.
	 *
	 * @param allSetups - all view setups of the dataset
	 * @param setup - the view setup to set the shear of
	 * @param sx - the nominal shear along x in raw pixels per plane
	 * @param sy - the nominal shear along y in raw pixels per plane
	 * @param rawSize - the size of the raw stack at full resolution (W, H, D) in pixels
	 * @return the shear the view setup has now
	 */
	public static Shear assign( final Collection< ? extends BasicViewSetup > allSetups, final BasicViewSetup setup, final double sx, final double sy, final long[] rawSize )
	{
		final HashSet< Integer > ids = new HashSet<>();

		Shear shear = null;

		for ( final BasicViewSetup other : allSetups )
		{
			final Shear s = of( other );

			if ( s == null )
				continue;

			ids.add( s.getId() );

			if ( shear == null && s.hasValues( sx, sy, rawSize ) )
				shear = s;
		}

		if ( shear == null )
		{
			int id = 0;

			while ( ids.contains( id ) )
				++id;

			shear = new Shear( id, sx, sy, rawSize );
		}

		set( setup, shear );

		return shear;
	}

	/**
	 * Refuses view setups that carry different shears under one id. The XML lists the shears of a dataset by id, so one
	 * of them would replace the other without an error when the dataset is saved. Use
	 * {@link #assign(Collection, BasicViewSetup, double, double, long[])} to give view setups their shears.
	 *
	 * @param setups - all view setups of a dataset
	 * @throws IllegalStateException if two view setups have shears with the same id and different values
	 */
	public static void checkIds( final Collection< ? extends BasicViewSetup > setups )
	{
		final HashMap< Integer, Shear > byId = new HashMap<>();

		for ( final BasicViewSetup setup : setups )
		{
			final Shear shear = of( setup );

			if ( shear == null )
				continue;

			final Shear other = byId.putIfAbsent( shear.getId(), shear );

			if ( other != null && other != shear && !other.hasValues( shear.sx, shear.sy, shear.rawSize ) )
				throw new IllegalStateException( "Two different shears have the id " + shear.getId() + " (" + other + " and " + shear + ", the latter at view setup " + setup.getId() + "); in the XML one would replace the other." );
		}
	}

	/**
	 * Makes sure that view setup attributes can be read from and written to the XML, to be called before a dataset is
	 * loaded or saved. spim_data finds the reader/writer of an attribute through the SciJava annotation index
	 * {@code META-INF/json/mpicbg.spim.data.generic.base.ViewSetupAttributeIo}, which exists once in spim_data's jar
	 * (channel, angle, illumination, tile) and once in this project's jar ({@value #NAME}). A fat jar that keeps only
	 * one of the two copies instead of merging them (maven-shade needs an AppendingTransformer for this resource) loses
	 * the others without an error: either the shear is stored as a bare id, or every view is read as channel 0, angle
	 * 0, illumination 0, tile 0. The first case is repaired here by registering {@link XmlIoShear} directly; the second
	 * cannot be repaired reliably and is refused.
	 *
	 * @throws IllegalStateException if the attributes of spim_data itself are not registered
	 */
	public static void checkAttributeRegistry()
	{
		if ( !NAME.equals( ViewSetupAttributes.getNameForClass( Shear.class ) ) )
			ViewSetupAttributes.registerManually( XmlIoShear.class );

		if ( ViewSetupAttributes.getNameForClass( Channel.class ) == null )
			throw new IllegalStateException(
					"The view setup attributes of spim_data (channel, angle, illumination, tile) are not registered: the annotation index "
					+ "'META-INF/json/mpicbg.spim.data.generic.base.ViewSetupAttributeIo' on the class path is incomplete. It exists in spim_data's "
					+ "jar and in multiview-reconstruction's jar; a fat jar has to merge the two (maven-shade-plugin: an AppendingTransformer "
					+ "for this resource, as for 'META-INF/json/mpicbg.spim.data.generic.sequence.ImgLoaderIo'). Refusing to read or write "
					+ "datasets, because every view would silently become channel 0, angle 0, illumination 0, tile 0." );
	}
}
