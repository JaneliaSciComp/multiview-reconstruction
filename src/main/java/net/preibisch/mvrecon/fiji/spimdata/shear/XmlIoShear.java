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

import org.jdom2.Element;

import mpicbg.spim.data.SpimDataException;
import mpicbg.spim.data.XmlHelpers;
import mpicbg.spim.data.generic.base.ViewSetupAttributeIo;
import mpicbg.spim.data.generic.base.XmlIoEntity;

/**
 * Reads and writes the {@link Shear} attribute of view setups. A view setup refers to its shear by id
 * ({@code <attributes><shear>0</shear></attributes>}), the shears are listed once per dataset:
 *
 * <pre>
 * &lt;Attributes name="shear"&gt;
 *   &lt;Shear&gt;
 *     &lt;id&gt;0&lt;/id&gt;
 *     &lt;nominalShear&gt;13.52 0.0&lt;/nominalShear&gt;
 *     &lt;rawSize&gt;2048 1024 201&lt;/rawSize&gt;
 *   &lt;/Shear&gt;
 * &lt;/Attributes&gt;
 * </pre>
 *
 * {@code nominalShear} is (sx, sy) in raw pixels per plane, {@code rawSize} the size of the raw stack in pixels.
 */
@ViewSetupAttributeIo( name = Shear.NAME, type = Shear.class )
public class XmlIoShear extends XmlIoEntity< Shear >
{
	public static final String SHEAR_TAG = "Shear";
	public static final String NOMINAL_SHEAR_TAG = "nominalShear";
	public static final String RAW_SIZE_TAG = "rawSize";

	public XmlIoShear()
	{
		super( SHEAR_TAG, Shear.class );

		handledTags.add( NOMINAL_SHEAR_TAG );
		handledTags.add( RAW_SIZE_TAG );
	}

	@Override
	public Element toXml( final Shear shear )
	{
		final Element elem = super.toXml( shear );

		elem.addContent( XmlHelpers.doubleArrayElement( NOMINAL_SHEAR_TAG, new double[] { shear.getShearX(), shear.getShearY() } ) );
		elem.addContent( XmlHelpers.longArrayElement( RAW_SIZE_TAG, shear.getRawSize() ) );

		return elem;
	}

	@Override
	public Shear fromXml( final Element elem ) throws SpimDataException
	{
		final Shear shear = super.fromXml( elem );

		final double[] nominalShear = XmlHelpers.getDoubleArray( elem, NOMINAL_SHEAR_TAG, null );
		final long[] rawSize = XmlHelpers.getLongArray( elem, RAW_SIZE_TAG, null );

		if ( nominalShear == null || nominalShear.length != 2 || rawSize == null || rawSize.length != 3 )
			throw new SpimDataException( "The shear with id " + shear.getId() + " needs <" + NOMINAL_SHEAR_TAG + "> (sx sy) and <" + RAW_SIZE_TAG + "> (width height depth)." );

		try
		{
			shear.setValues( nominalShear[ 0 ], nominalShear[ 1 ], rawSize );
		}
		catch ( final IllegalArgumentException e )
		{
			throw new SpimDataException( "The shear with id " + shear.getId() + " is not valid: " + e.getMessage(), e );
		}

		return shear;
	}
}
