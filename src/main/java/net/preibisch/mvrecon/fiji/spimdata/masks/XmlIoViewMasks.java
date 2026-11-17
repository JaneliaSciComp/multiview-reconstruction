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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.jdom2.Element;

import mpicbg.spim.data.SpimDataException;
import mpicbg.spim.data.generic.base.XmlIoSingleton;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.realtransform.AffineTransform3D;
import net.preibisch.mvrecon.fiji.spimdata.displaysettings.DisplaySettings;
import net.preibisch.mvrecon.fiji.spimdata.masks.StoredMask.Plane;

/**
 * {@link ViewMasks} in the XML: the definitions, each once, and which views use them. The views of a definition are
 * listed per timepoint with their view setups as runs, so every assignment is one view (not the product of a list of
 * timepoints and a list of view setups), and "all views of a timepoint" still is one line:
 *
 * <pre>
 * &lt;ViewMasks&gt;
 *   &lt;Mask id="0"&gt;
 *     &lt;StoredMask name="tissue" plane="XYZ" downsampling="4 4 1" /&gt;
 *     &lt;Box type="additive" min="-Infinity -Infinity 10.0" max="Infinity Infinity 90.0" /&gt;
 *     &lt;Box type="subtractive" min="100.0 100.0 0.0" max="200.0 250.0 50.0" affine="1.0 0.0 0.0 0.0 0.0 1.0 0.0 0.0 0.0 0.0 1.0 0.0" /&gt;
 *   &lt;/Mask&gt;
 *   &lt;Views mask="0" timepoint="0" setups="0-99,104" /&gt;
 *   &lt;Views mask="0" timepoint="1" setups="0-99" /&gt;
 * &lt;/ViewMasks&gt;
 * </pre>
 *
 * A mask has at most one {@code StoredMask} (its group in {@code masks.zarr} next to the XML, its plane, the
 * downsampling of the stored image it is defined at) and any number of {@code Box} elements (bounds in box space,
 * {@code Infinity} = open; {@code affine}: stored-image pixels to box space, row packed, missing = identity). The
 * section is written only if a view has a mask, and an XML without it has no masks.
 */
public class XmlIoViewMasks extends XmlIoSingleton< ViewMasks >
{
	public static final String VIEWMASKS_TAG = "ViewMasks";
	public static final String MASK_TAG = "Mask", STORED_TAG = "StoredMask", BOX_TAG = "Box", VIEWS_TAG = "Views";
	public static final String ID = "id", NAME = "name", PLANE = "plane", DOWNSAMPLING = "downsampling";
	public static final String TYPE = "type", MIN = "min", MAX = "max", AFFINE = "affine";
	public static final String ADDITIVE = "additive", SUBTRACTIVE = "subtractive";
	public static final String MASK = "mask", TIMEPOINT = "timepoint", SETUPS = "setups";

	public XmlIoViewMasks()
	{
		super( VIEWMASKS_TAG, ViewMasks.class );
		handledTags.add( MASK_TAG );
		handledTags.add( VIEWS_TAG );
	}

	public Element toXml( final ViewMasks masks )
	{
		final Element elem = super.toXml();
		final Map< ViewId, Integer > assignments = masks.getAssignments();

		for ( final Map.Entry< Integer, MaskDefinition > e : masks.getDefinitions().entrySet() )
		{
			final Element mask = new Element( MASK_TAG );
			mask.setAttribute( ID, Integer.toString( e.getKey() ) );

			final StoredMask stored = e.getValue().stored();

			if ( stored != null )
			{
				final Element s = new Element( STORED_TAG );

				s.setAttribute( NAME, stored.name() );
				s.setAttribute( PLANE, stored.plane().name() );
				s.setAttribute( DOWNSAMPLING, format( stored.downsampling() ) );

				mask.addContent( s );
			}

			for ( final MaskBox box : e.getValue().boxes().boxes() )
			{
				final Element b = new Element( BOX_TAG );

				b.setAttribute( TYPE, box.isAdditive() ? ADDITIVE : SUBTRACTIVE );
				b.setAttribute( MIN, format( box.min() ) );
				b.setAttribute( MAX, format( box.max() ) );

				if ( box.hasTransform() )
					b.setAttribute( AFFINE, format( box.transform().getRowPackedCopy() ) );

				mask.addContent( b );
			}

			elem.addContent( mask );
		}

		// the views of every definition, per timepoint
		final TreeMap< Integer, TreeMap< Integer, List< Integer > > > views = new TreeMap<>();

		for ( final Map.Entry< ViewId, Integer > e : assignments.entrySet() )
			views.computeIfAbsent( e.getValue(), id -> new TreeMap<>() ).computeIfAbsent( e.getKey().getTimePointId(), tp -> new ArrayList<>() ).add( e.getKey().getViewSetupId() );

		for ( final Map.Entry< Integer, TreeMap< Integer, List< Integer > > > definition : views.entrySet() )
			for ( final Map.Entry< Integer, List< Integer > > timepoint : definition.getValue().entrySet() )
			{
				final Element v = new Element( VIEWS_TAG );

				v.setAttribute( MASK, Integer.toString( definition.getKey() ) );
				v.setAttribute( TIMEPOINT, Integer.toString( timepoint.getKey() ) );
				v.setAttribute( SETUPS, DisplaySettings.formatSetups( timepoint.getValue() ) );

				elem.addContent( v );
			}

		return elem;
	}

	public ViewMasks fromXml( final Element allMasks ) throws SpimDataException
	{
		final ViewMasks masks = super.fromXml( allMasks );

		try
		{
			// the views of every definition
			final TreeMap< Integer, List< ViewId > > views = new TreeMap<>();

			for ( final Element v : allMasks.getChildren( VIEWS_TAG ) )
			{
				final int id = Integer.parseInt( required( v, MASK ).trim() );
				final int timepoint = Integer.parseInt( required( v, TIMEPOINT ).trim() );

				for ( final int setup : DisplaySettings.parseSetups( required( v, SETUPS ) ) )
					views.computeIfAbsent( id, i -> new ArrayList<>() ).add( new ViewId( timepoint, setup ) );
			}

			for ( final Element mask : allMasks.getChildren( MASK_TAG ) )
			{
				final int id = Integer.parseInt( required( mask, ID ).trim() );

				StoredMask stored = null;
				final Element s = mask.getChild( STORED_TAG );

				if ( s != null )
				{
					final String downsampling = s.getAttributeValue( DOWNSAMPLING );
					final String plane = s.getAttributeValue( PLANE );

					stored = new StoredMask(
							required( s, NAME ),
							plane == null ? Plane.XYZ : Plane.valueOf( plane.trim().toUpperCase() ),
							downsampling == null ? null : parseLongs( downsampling, 3 ) );
				}

				final List< MaskBox > boxes = new ArrayList<>();

				for ( final Element b : mask.getChildren( BOX_TAG ) )
				{
					final String type = required( b, TYPE ).trim();

					if ( !type.equalsIgnoreCase( ADDITIVE ) && !type.equalsIgnoreCase( SUBTRACTIVE ) )
						throw new IllegalArgumentException( "a box is '" + ADDITIVE + "' or '" + SUBTRACTIVE + "', not '" + type + "'" );

					AffineTransform3D transform = null;

					if ( b.getAttributeValue( AFFINE ) != null )
					{
						transform = new AffineTransform3D();
						transform.set( parseDoubles( b.getAttributeValue( AFFINE ), 12 ) );
					}

					boxes.add( new MaskBox( parseDoubles( required( b, MIN ), 3 ), parseDoubles( required( b, MAX ), 3 ), type.equalsIgnoreCase( ADDITIVE ), transform ) );
				}

				// a definition without views is not kept
				if ( views.containsKey( id ) )
					masks.put( id, new MaskDefinition( stored, new BoxSet( boxes ) ), views.get( id ) );
			}
		}
		catch ( final IllegalArgumentException e )
		{
			throw new SpimDataException( "Cannot read <" + VIEWMASKS_TAG + ">: " + e.getMessage() );
		}

		return masks;
	}

	private static String required( final Element e, final String attribute )
	{
		final String text = e.getAttributeValue( attribute );

		if ( text == null )
			throw new IllegalArgumentException( "attribute '" + attribute + "' of <" + e.getName() + "> is missing" );

		return text;
	}

	private static String format( final double[] values )
	{
		final StringBuilder s = new StringBuilder();

		for ( final double v : values )
			s.append( s.length() == 0 ? "" : " " ).append( Double.toString( v ) );

		return s.toString();
	}

	private static String format( final long[] values )
	{
		final StringBuilder s = new StringBuilder();

		for ( final long v : values )
			s.append( s.length() == 0 ? "" : " " ).append( v );

		return s.toString();
	}

	private static double[] parseDoubles( final String text, final int count )
	{
		final String[] parts = text.trim().split( "[,\\s]+" );

		if ( parts.length != count )
			throw new IllegalArgumentException( "'" + text + "' are not " + count + " numbers" );

		final double[] values = new double[ count ];

		for ( int i = 0; i < count; ++i )
			values[ i ] = Double.parseDouble( parts[ i ] );

		return values;
	}

	private static long[] parseLongs( final String text, final int count )
	{
		final String[] parts = text.trim().split( "[,\\s]+" );

		if ( parts.length != count )
			throw new IllegalArgumentException( "'" + text + "' are not " + count + " whole numbers" );

		final long[] values = new long[ count ];

		for ( int i = 0; i < count; ++i )
			values[ i ] = Long.parseLong( parts[ i ] );

		return values;
	}
}
