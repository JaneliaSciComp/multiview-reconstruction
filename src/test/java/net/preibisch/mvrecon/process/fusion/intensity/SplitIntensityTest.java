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
package net.preibisch.mvrecon.process.fusion.intensity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.TimePoints;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.Cursor;
import net.imglib2.FinalDimensions;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.view.Views;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.splitting.SplitViews;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;

/**
 * Intensity is a property of the whole unsplit view: a split view is corrected with its unsplit view's field, for
 * its part of it.
 */
public class SplitIntensityTest
{
	private static final FinalDimensions size = new FinalDimensions( 100, 20, 10 );

	/** 3x2x1 regions with different gains and offsets */
	private static Coefficients field()
	{
		return new Coefficients( new double[][] { { 1, 2, 3, 4, 5, 6 }, { 0, 10, 20, 30, 40, 50 } }, 3, 2, 1 );
	}

	@Test
	public void partIsCorrectedAsTheWholeView()
	{
		final RandomAccessibleInterval< FloatType > whole = ArrayImgs.floats( size.dimensionsAsLongArray() );
		Views.iterable( whole ).forEach( t -> t.set( 100 ) );
		final RandomAccessibleInterval< FloatType > wholeCorrected = IntensityCorrection.correct( whole, field() );

		// not aligned with the regions
		final Interval part = new FinalInterval( new long[] { 37, 5, 0 }, new long[] { 81, 14, 9 } );
		final RandomAccessibleInterval< FloatType > partCorrected =
				IntensityCorrection.correct( Views.zeroMin( Views.interval( whole, part ) ), field().forPart( part, size ) );

		final RandomAccess< FloatType > expected = Views.zeroMin( Views.interval( wholeCorrected, part ) ).randomAccess();
		final Cursor< FloatType > c = Views.iterable( partCorrected ).localizingCursor();
		while ( c.hasNext() )
		{
			c.fwd();
			expected.setPosition( c );
			assertEquals( expected.get().get(), c.get().get(), 1e-2, "at " + c );
		}
	}

	@Test
	public void splitDatasetUsesTheUnsplitCoefficients( @TempDir final Path dir )
	{
		final ViewId unsplitView = new ViewId( 0, 0 );
		final ViewId left = new ViewId( 0, 0 ), right = new ViewId( 0, 1 );
		final Interval rightPart = new FinalInterval( new long[] { 50, 0, 0 }, new long[] { 99, 19, 9 } );
		final SequenceDescription unsplitSD = new SequenceDescription(
				new TimePoints( List.of( new TimePoint( 0 ) ) ),
				List.of( new ViewSetup( 0, "0", size, null, null, new Channel( 0 ), new Angle( 0 ), new Illumination( 0 ) ) ),
				null, null );
		final SplitViews split = new SplitViews(
				Map.of( 0, 0, 1, 0 ),
				Map.of( 0, new FinalInterval( new long[] { 0, 0, 0 }, new long[] { 49, 19, 9 } ), 1, rightPart ),
				unsplitSD );

		final IntensityAdjustments unsplit = new IntensityAdjustments();
		unsplit.put( unsplitView, field() );

		final IntensityAdjustments a = IntensityAdjustments.ofUnsplit( unsplit, split );
		assertEquals( Set.of( unsplitView ), a.getUnsplitCoefficients( true ).keySet() ); // TPS
		assertEquals( Set.of( left, right ), a.getCoefficients().keySet() ); // affine, BDV
		assertTrue( a.containsAny( List.of( right ) ) );
		assertArrayEquals( new double[] { -1, 0, 0 }, a.get( right ).frameMin(), 0 );
		assertArrayEquals( new double[] { 2, 1, 1 }, a.get( right ).frameSize(), 0 );

		// saved keyed by the unsplit views, read back for a split dataset loaded from XML
		a.save( dir.toUri(), null, List.of( left, right ) );
		final IntensityAdjustments loaded = new IntensityAdjustments();
		loaded.setContainer( a.getContainer(), a.getFormat(), List.of( left, right ) );
		loaded.setSplit( split );
		assertNotNull( loaded.get( right ) );
		assertArrayEquals( new double[] { -1, 0, 0 }, loaded.get( right ).frameMin(), 0 );
		assertEquals( Set.of( unsplitView ), loaded.getUnsplitCoefficients( false ).keySet() );
	}
}
