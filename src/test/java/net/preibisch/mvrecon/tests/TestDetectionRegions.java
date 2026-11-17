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
package net.preibisch.mvrecon.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.sequence.ImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.img.Img;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.util.Intervals;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.process.downsampling.DownsampleTools;
import net.preibisch.mvrecon.process.interestpointdetection.DetectionRegions;
import net.preibisch.mvrecon.process.interestpointdetection.OverlappingRegions;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoG;
import net.preibisch.mvrecon.process.interestpointdetection.methods.dog.DoGParameters;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.ScaleSpace;
import net.preibisch.mvrecon.process.interestpointdetection.methods.scalespace.ScaleSpaceDetectionParameters;
import net.preibisch.mvrecon.process.validregion.ValidRegion;

/**
 * The regions that a detection runs over ({@link DetectionRegions}): a sheared (stage-scanned) view is detected in
 * slabs of a few planes that are as wide as its data, not over its whole zero-padded canvas, and gets the same
 * points; also when the detection is restricted to regions that overlap other views. The data is the one of
 * {@link TestShearDetection}: a raw stack cut from a volume of noise and beads with a fractional shear.
 */
public class TestDetectionRegions
{
	@TempDir
	Path tempDir;

	static final long[] RAW = new long[] { 150, 80, 40 };
	static final double SHEAR = -2.6;

	static SpimData2 sheared( final Path dir ) throws Exception
	{
		// raw pixel (x, y, z) is the volume at x + shear * z + shift
		final double shift = -SHEAR * ( RAW[ 2 ] - 1 ) + 2;
		final long[] dim = new long[] { RAW[ 0 ] + ( long ) Math.ceil( shift ) + 2, RAW[ 1 ], RAW[ 2 ] };
		final Img< UnsignedShortType > volume = TestShearDetection.volume( dim, TestShearDetection.beads( dim, 120, 31 ), 2.0, 1.3, 32 );

		return TestShearDetection.dataset( dir, TestShearDetection.rawStack( volume, RAW, SHEAR, shift ), new int[] { 1 }, SHEAR, 0 );
	}

	/** two boxes of the opened image that overlap each other, as regions "overlapping other views" */
	static OverlappingRegions twoRegions( final SpimData2 data )
	{
		return new OverlappingRegions( data, new HashMap<>() )
		{
			@Override
			public List< Interval > intervals( final ViewId view, final Interval imageInterval, final AffineTransform3D mipmapTransform )
			{
				final long[] min = imageInterval.minAsLongArray(), max = imageInterval.maxAsLongArray();
				final long midX = ( min[ 0 ] + max[ 0 ] ) / 2, midZ = ( min[ 2 ] + max[ 2 ] ) / 2;

				return Arrays.asList(
						new FinalInterval( new long[] { min[ 0 ], min[ 1 ], min[ 2 ] }, new long[] { midX + 10, max[ 1 ], midZ + 5 } ),
						new FinalInterval( new long[] { midX - 10, min[ 1 ] + 7, midZ - 9 }, new long[] { max[ 0 ], max[ 1 ], max[ 2 ] } ) );
			}
		};
	}

	static List< InterestPoint > detect( final SpimData2 data, final boolean scaleSpace, final int slabPlanes, final OverlappingRegions regions )
	{
		final ImgLoader loader = ( ImgLoader ) data.getSequenceDescription().getImgLoader();

		if ( scaleSpace )
		{
			final ScaleSpaceDetectionParameters p = new ScaleSpaceDetectionParameters( Collections.singletonList( TestShearDetection.view( data ) ), loader );

			p.downsampling = new long[] { 1, 1, 1 };
			p.scaleSpace.sigmaMin = TestShearDetection.SIGMA;
			p.scaleSpace.threshold = TestShearDetection.THRESHOLD;
			p.scaleSpace.octaves = 2;
			p.regions = regions;
			p.slabPlanes = slabPlanes;

			return ScaleSpace.findInterestPoints( p ).get( TestShearDetection.VIEW );
		}
		else
		{
			final DoGParameters p = new DoGParameters( Collections.singletonList( TestShearDetection.view( data ) ), loader, TestShearDetection.SIGMA, TestShearDetection.THRESHOLD );

			p.downsampling = new long[] { 1, 1, 1 };
			p.localization = 1;
			p.regions = regions;
			p.slabPlanes = slabPlanes;

			return DoG.findInterestPoints( p ).get( TestShearDetection.VIEW );
		}
	}

	/** every point of one list has a point of the other within the distance at which the detections combine duplicates, with its response, sigma and intensity */
	static void assertSamePoints( final List< InterestPoint > expected, final List< InterestPoint > actual, final String what )
	{
		assertEquals( expected.size(), actual.size(), what + ": number of points" );

		for ( final List< InterestPoint >[] pair : Arrays.asList( pair( expected, actual ), pair( actual, expected ) ) )
			for ( final InterestPoint p : pair[ 0 ] )
			{
				InterestPoint nearest = null;
				double best = Double.MAX_VALUE;

				for ( final InterestPoint q : pair[ 1 ] )
				{
					final double d = Math.sqrt( Math.pow( p.getL()[ 0 ] - q.getL()[ 0 ], 2 ) + Math.pow( p.getL()[ 1 ] - q.getL()[ 1 ], 2 ) + Math.pow( p.getL()[ 2 ] - q.getL()[ 2 ], 2 ) );

					if ( d < best )
					{
						best = d;
						nearest = q;
					}
				}

				assertNotNull( nearest, what );
				assertTrue( best <= OverlappingRegions.combineDistance, what + ": a point without a partner within " + OverlappingRegions.combineDistance + " px: " + Arrays.toString( p.getL() ) + " (nearest at " + best + ")" );
				assertEquals( p.getResponse(), nearest.getResponse(), 1e-6f * Math.abs( p.getResponse() ), what + ": response" );
				assertEquals( p.getIntensity(), nearest.getIntensity(), 1e-3f * Math.abs( p.getIntensity() ), what + ": intensity" );

				if ( !Float.isNaN( p.getSigma() ) )
					assertEquals( p.getSigma(), nearest.getSigma(), 1e-4f * p.getSigma(), what + ": sigma" );
			}
	}

	@SuppressWarnings( "unchecked" )
	static List< InterestPoint >[] pair( final List< InterestPoint > a, final List< InterestPoint > b )
	{
		return new List[] { a, b };
	}

	/**
	 * The regions: a view without a valid region keeps what it had (none, or the overlapping regions); a sheared view
	 * gets the slabs that cover its valid region, cut to the overlapping regions if there are any
	 */
	@Test
	public void regions() throws Exception
	{
		final SpimData2 data = sheared( tempDir );
		final DownsampleTools.Opened opened = DownsampleTools.openAndDownsampleDetailed( data.getSequenceDescription().getImgLoader(), TestShearDetection.view( data ), new long[] { 1, 1, 1 }, false );
		final FinalInterval image = new FinalInterval( opened.img );
		final ValidRegion valid = ValidRegion.of( TestShearDetection.view( data ), opened );
		final List< Interval > overlapping = twoRegions( data ).intervals( TestShearDetection.VIEW, image, opened.mipmapTransform );

		// no valid region, or no slabs: as before
		assertNull( DetectionRegions.of( image, null, null, 8 ) );
		assertNull( DetectionRegions.of( image, ValidRegion.everything( image ), null, 8 ) );
		assertSame( overlapping, DetectionRegions.of( image, ValidRegion.everything( image ), overlapping, 8 ) );
		assertNull( DetectionRegions.of( image, valid, null, 0 ) );
		assertSame( overlapping, DetectionRegions.of( image, valid, overlapping, 0 ) );

		// the slabs: 8 planes each, every valid pixel in one of them, each far narrower than the canvas
		final List< Interval > slabs = DetectionRegions.of( image, valid, null, 8 );

		assertEquals( 5, slabs.size() );

		long pixels = 0;

		for ( int i = 0; i < slabs.size(); ++i )
		{
			final Interval slab = slabs.get( i );

			assertEquals( 8 * i, slab.min( 2 ) );
			assertEquals( 8 * i + 7, slab.max( 2 ) );
			assertTrue( Intervals.contains( image, slab ) );

			// the raw stack is 150 px wide and moves by 3 px per plane (the integer shear)
			assertEquals( RAW[ 0 ] + 3 * 7, slab.dimension( 0 ) );
			assertEquals( RAW[ 1 ], slab.dimension( 1 ) );

			pixels += Intervals.numElements( slab );
		}

		assertTrue( pixels < 0.7 * Intervals.numElements( image ), "the slabs hold " + pixels + " of " + Intervals.numElements( image ) + " pixels of the canvas" );

		final long[] p = new long[ 3 ];

		for ( p[ 2 ] = 0; p[ 2 ] < image.dimension( 2 ); ++p[ 2 ] )
			for ( p[ 1 ] = 0; p[ 1 ] < image.dimension( 1 ); p[ 1 ] += 13 )
				for ( p[ 0 ] = 0; p[ 0 ] < image.dimension( 0 ); ++p[ 0 ] )
					if ( valid.isValid( p ) )
						assertTrue( Intervals.contains( slabs.get( ( int ) ( p[ 2 ] / 8 ) ), new net.imglib2.Point( p ) ) );

		// with overlapping regions: every slab cut to every region it meets
		final List< Interval > cut = DetectionRegions.of( image, valid, overlapping, 8 );

		assertTrue( cut.size() > overlapping.size() );

		for ( final Interval region : cut )
		{
			boolean inRegion = false, inSlab = false;

			for ( final Interval o : overlapping )
				inRegion |= Intervals.contains( o, region );

			for ( final Interval s : slabs )
				inSlab |= Intervals.contains( s, region );

			assertTrue( inRegion && inSlab );
		}

		// one slab that is the whole image: nothing to do
		assertNull( DetectionRegions.of( slabs.get( 0 ), ValidRegion.everything( slabs.get( 0 ) ), null, 8 ) );
	}

	/**
	 * The detections of a sheared view in slabs are the detections over its whole canvas: DoG and scale space, the whole
	 * view and regions overlapping other views
	 */
	@Test
	public void sameDetections() throws Exception
	{
		final SpimData2 data = sheared( tempDir );

		assertEquals( 32, DetectionRegions.defaultSlabPlanes );
		assertEquals( 32, new DoGParameters().slabPlanes );

		for ( final boolean scaleSpace : new boolean[] { false, true } )
			for ( final boolean overlapping : new boolean[] { false, true } )
			{
				final String name = ( scaleSpace ? "scale space" : "DoG" ) + ( overlapping ? ", regions overlapping other views" : ", whole view" );
				final OverlappingRegions regions = overlapping ? twoRegions( data ) : null;

				// over the canvas (or the overlapping regions) at once, as before there were slabs
				final List< InterestPoint > atOnce = detect( data, scaleSpace, 0, regions );

				assertTrue( atOnce.size() >= ( overlapping ? 15 : 20 ), name + ": " + atOnce.size() + " points" );

				// slabs of 8 planes (5 slabs), of 32 (the default: 2 slabs), and of a number that is no divisor (3 slabs)
				for ( final int planes : new int[] { 8, 32, 17 } )
					assertSamePoints( atOnce, detect( data, scaleSpace, planes, regions ), name + ", slabs of " + planes + " planes" );

				// ids as always
				final List< InterestPoint > slabs = detect( data, scaleSpace, 8, regions );
				final ArrayList< Integer > ids = new ArrayList<>();

				for ( final InterestPoint p : slabs )
					ids.add( p.getId() );

				Collections.sort( ids );

				for ( int i = 0; i < ids.size(); ++i )
					assertEquals( i, ids.get( i ) );
			}
	}
}
