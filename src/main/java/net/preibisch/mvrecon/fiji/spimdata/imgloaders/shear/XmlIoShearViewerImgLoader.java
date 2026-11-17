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
package net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear;

import static mpicbg.spim.data.XmlKeys.IMGLOADER_FORMAT_ATTRIBUTE_NAME;
import static mpicbg.spim.data.XmlKeys.IMGLOADER_TAG;

import java.io.File;
import java.net.URI;

import org.jdom2.Element;

import bdv.ViewerImgLoader;
import mpicbg.spim.data.SpimDataInstantiationException;
import mpicbg.spim.data.generic.sequence.AbstractSequenceDescription;
import mpicbg.spim.data.generic.sequence.BasicImgLoader;
import mpicbg.spim.data.generic.sequence.ImgLoaderIo;
import mpicbg.spim.data.generic.sequence.ImgLoaders;
import mpicbg.spim.data.generic.sequence.XmlIoBasicImgLoader;

/**
 * Reads and writes the {@link ShearViewerImgLoader}: the element of the wrapped image loader nested in its own, as the
 * split loader does. The shear is not part of it, it is an attribute of the view setups
 * ({@link net.preibisch.mvrecon.fiji.spimdata.shear.Shear}); the wrapped loader gets the same sequence description.
 *
 * <pre>
 * &lt;ImageLoader format="shear.viewerimgloader"&gt;
 *   &lt;ImageLoader format="bdv.n5" version="1.1"&gt;
 *     &lt;n5 type="relative"&gt;dataset.n5&lt;/n5&gt;
 *   &lt;/ImageLoader&gt;
 * &lt;/ImageLoader&gt;
 * </pre>
 */
@ImgLoaderIo( format = XmlIoShearViewerImgLoader.FORMAT, type = ShearViewerImgLoader.class )
public class XmlIoShearViewerImgLoader implements XmlIoBasicImgLoader< ShearViewerImgLoader >
{
	public static final String FORMAT = "shear.viewerimgloader";

	@Override
	public Element toXml( final ShearViewerImgLoader imgLoader, final File basePath )
	{
		final Element elem = createElement();
		final BasicImgLoader underlying = imgLoader.getUnderlyingImgLoader();

		elem.addContent( checked( underlyingToXml( xmlIoFor( underlying ), underlying, basePath ), underlying ) );

		return elem;
	}

	@Override
	public Element toXml( final ShearViewerImgLoader imgLoader, final URI basePathURI )
	{
		final Element elem = createElement();
		final BasicImgLoader underlying = imgLoader.getUnderlyingImgLoader();

		elem.addContent( checked( underlyingToXml( xmlIoFor( underlying ), underlying, basePathURI ), underlying ) );

		return elem;
	}

	@Override
	public ShearViewerImgLoader fromXml( final Element elem, final File basePath, final AbstractSequenceDescription< ?, ?, ? > sequenceDescription )
	{
		final Element underlyingElem = underlyingElement( elem );

		return create( xmlIoFor( underlyingElem ).fromXml( underlyingElem, basePath, sequenceDescription ), sequenceDescription );
	}

	@Override
	public ShearViewerImgLoader fromXml( final Element elem, final URI basePathURI, final AbstractSequenceDescription< ?, ?, ? > sequenceDescription )
	{
		final Element underlyingElem = underlyingElement( elem );

		return create( xmlIoFor( underlyingElem ).fromXml( underlyingElem, basePathURI, sequenceDescription ), sequenceDescription );
	}

	private static Element createElement()
	{
		final Element elem = new Element( IMGLOADER_TAG );
		elem.setAttribute( IMGLOADER_FORMAT_ATTRIBUTE_NAME, FORMAT );

		return elem;
	}

	private static Element checked( final Element underlyingElem, final BasicImgLoader underlying )
	{
		if ( underlyingElem == null )
			throw new RuntimeException( "The image loader that the sheared views wrap (" + underlying.getClass().getName() + ") could not be written to the XML." );

		return underlyingElem;
	}

	private static Element underlyingElement( final Element elem )
	{
		final Element underlyingElem = elem.getChild( IMGLOADER_TAG );

		if ( underlyingElem == null )
			throw new RuntimeException( "The image loader '" + FORMAT + "' needs a nested <" + IMGLOADER_TAG + "> element (the loader of the raw stacks)." );

		return underlyingElem;
	}

	private static XmlIoBasicImgLoader< ? > xmlIoFor( final BasicImgLoader underlying )
	{
		try
		{
			return ImgLoaders.createXmlIoForImgLoaderClass( underlying.getClass() );
		}
		catch ( final SpimDataInstantiationException e )
		{
			throw new RuntimeException( "The image loader that the sheared views wrap (" + underlying.getClass().getName() + ") cannot be written to the XML: " + e.getMessage(), e );
		}
	}

	private static XmlIoBasicImgLoader< ? > xmlIoFor( final Element underlyingElem )
	{
		final String format = underlyingElem.getAttributeValue( IMGLOADER_FORMAT_ATTRIBUTE_NAME );

		try
		{
			return ImgLoaders.createXmlIoForFormat( format );
		}
		catch ( final SpimDataInstantiationException e )
		{
			throw new RuntimeException( "The image loader that the sheared views wrap (format '" + format + "') cannot be read from the XML: " + e.getMessage(), e );
		}
	}

	private static ShearViewerImgLoader create( final BasicImgLoader underlying, final AbstractSequenceDescription< ?, ?, ? > sequenceDescription )
	{
		if ( !( underlying instanceof ViewerImgLoader ) )
			throw new RuntimeException( "The loader of sheared views can only wrap a multi-resolution viewer image loader (N5, OME-Zarr, HDF5), not a " +
					( underlying == null ? "null" : underlying.getClass().getSimpleName() ) + "." );

		return new ShearViewerImgLoader( ( ViewerImgLoader ) underlying, sequenceDescription );
	}

	/*
	 * Casting madness.
	 */
	@SuppressWarnings( "unchecked" )
	private static < L extends BasicImgLoader > Element underlyingToXml( final XmlIoBasicImgLoader< L > imgLoaderIo, final BasicImgLoader imgLoader, final File basePath )
	{
		return imgLoaderIo.toXml( ( L ) imgLoader, basePath );
	}

	@SuppressWarnings( "unchecked" )
	private static < L extends BasicImgLoader > Element underlyingToXml( final XmlIoBasicImgLoader< L > imgLoaderIo, final BasicImgLoader imgLoader, final URI basePathURI )
	{
		return imgLoaderIo.toXml( ( L ) imgLoader, basePathURI );
	}
}
