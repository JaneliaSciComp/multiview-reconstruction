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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import ij.ImageJ;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.algorithm.blocks.BlockAlgoUtils;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.cache.img.CachedCellImg;
import net.imglib2.converter.Converter;
import net.imglib2.converter.RealUnsignedByteConverter;
import net.imglib2.converter.RealUnsignedShortConverter;
import net.imglib2.img.display.imagej.ImageJFunctions;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.UnsignedByteType;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.util.Pair;
import net.imglib2.util.Util;
import net.imglib2.util.ValuePair;
import net.imglib2.view.Views;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.SimulateUtil;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.process.fusion.FusionTools;
import net.preibisch.mvrecon.process.fusion.blk.BlkAffineFusion;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;
import util.BlockSupplierUtils;

/**
 * Hybrid test class for fusion functionality.
 * Contains both JUnit @Test methods and a main() method for manual testing with ImageJ display.
 */
public class TestFusion
{
	private SpimData2 spimData;
	private Interval bb;

	@BeforeEach
	public void setUp()
	{
		spimData = SimulateUtil.setUp();
		TestInterestPointDetection.testDoG( spimData, "beads" );
		TestRegistration.testRegistration( spimData, "beads", false );
		bb = TestBoundingBox.testBoundingBox( spimData, false );
	}

	@Test
	public void testFusion()
	{
		final double downsampling = 2.0;
		final double anisotropyFactor = 4.0;

		final Pair<BlockSupplier<UnsignedShortType>, Interval> blks =
				testFusion( spimData, bb, FusionType.AVG_BLEND, downsampling, anisotropyFactor );

		assertEquals( 0, blks.getB().min( 0 ), "Downsampled, anisotropic bounding box should have a specific min X." );
		assertEquals( 0, blks.getB().min( 1 ), "Downsampled, anisotropic bounding box should have a specific min Y." );
		assertEquals( -5, blks.getB().min( 2 ), "Downsampled, anisotropic bounding box should have a specific min Z." );

		assertEquals( 64, blks.getB().max( 0 ), "Downsampled, anisotropic bounding box should have a specific max X." );
		assertEquals( 63, blks.getB().max( 1 ), "Downsampled, anisotropic bounding box should have a specific max Y." );
		assertEquals( 11, blks.getB().max( 2 ), "Downsampled, anisotropic bounding box should have a specific max Z." );

		final RandomAccessibleInterval<UnsignedShortType> img =
				Views.translate(
						BlockAlgoUtils.cellImg( blks.getA(), blks.getB().dimensionsAsLongArray(), new int[] { 32, 32, 32 } ),
						blks.getB().minAsLongArray() ); // offset

		assertEquals( 0, img.getAt( 0, 0, -5 ).get(), "Expecting specific pixel intensities." );
		assertEquals( 0, img.getAt( 64, 63, 11 ).get(), "Expecting specific pixel intensities." );
		assertEquals( 45, img.getAt( 3, 22, 1 ).get(), "Expecting specific pixel intensities." );
		assertEquals( 45, img.getAt( 39, 41, 3 ).get(), "Expecting specific pixel intensities." );

		System.out.println( "✓ Fusion test passed, output interval: " + Util.printInterval( blks.getB() ) );
	}

	/**
	 * Tests fusion with isotropic 2x2x2 downsampling and verifies non-zero pixel intensities.
	 */
	@Test
	public void testFusionWith2x2x2Downsampling()
	{
		final double downsampling = 2.0;
		final double anisotropyFactor = 1.0; // isotropic

		final Pair<BlockSupplier<UnsignedShortType>, Interval> blks =
				testFusion( spimData, bb, FusionType.AVG_BLEND, downsampling, anisotropyFactor );

		final RandomAccessibleInterval<UnsignedShortType> img =
				Views.translate(
						BlockAlgoUtils.cellImg( blks.getA(), blks.getB().dimensionsAsLongArray(), new int[] { 32, 32, 32 } ),
						blks.getB().minAsLongArray() );

		System.out.println( "2x2x2 fusion output interval: " + Util.printInterval( blks.getB() ) );

		// Scaled coordinates from testFusion (which uses anisotropyFactor=4.0, so Z was /4)
		// With anisotropyFactor=1.0, Z coordinates are now at full scale relative to XY
		// Z scales by 4x: z=1 -> z=4, z=3 -> z=12
		assertEquals( 45, img.getAt( 3, 22, 4 ).get(), "Expecting specific pixel intensity at scaled coordinates." );
		assertEquals( 45, img.getAt( 39, 41, 12 ).get(), "Expecting specific pixel intensity at scaled coordinates." );

		System.out.println( "✓ 2x2x2 downsampling fusion test passed" );
	}

	/**
	 * A bounding box that none of the views overlaps (in the GUI: a fusion group that lies outside of the
	 * selected bounding box) is fused to an empty image, as a block that no view overlaps is in any fusion.
	 * It threw an IndexOutOfBoundsException in the constructors of the combiners (WeightedAverage, ...).
	 */
	@Test
	public void testFusionOutsideOfAllViews()
	{
		final long[] min = bb.minAsLongArray();
		final long[] max = bb.maxAsLongArray();
		min[ 0 ] += 100000;
		max[ 0 ] += 100000;
		final Interval outside = new FinalInterval( min, max );

		for ( final FusionType fusionType : FusionType.values() )
		{
			final Pair<BlockSupplier<UnsignedShortType>, Interval> blks =
					testFusion( spimData, outside, fusionType, 2.0, 4.0 );

			assertEquals( 3, blks.getA().numDimensions(), fusionType + ": expecting a 3d image." );

			final Interval interval = FinalInterval.createMinSize( 5, 7, 3, 40, 20, 10 );
			final short[] block = new short[ 40 * 20 * 10 ];
			Arrays.fill( block, (short)1 );
			blks.getA().copy( interval, block );

			for ( final short value : block )
				assertEquals( 0, value, fusionType + ": expecting an empty image outside of all views." );
		}

		System.out.println( "✓ Fusion outside of all views gives an empty image for all fusion types" );
	}

	/**
	 * 8 and 16 bit output is the range [min, max] of the fused intensities scaled to the range of the type, as
	 * RealUnsignedByteConverter and RealUnsignedShortConverter define it. The minimum was not subtracted (the
	 * offset lacked the scale), so with a minimum other than 0 every value was too high by min * 65535 / (max - min).
	 */
	@Test
	public void testIntensityRange()
	{
		final Interval block = FinalInterval.createMinSize( 30, 30, 30, 40, 40, 40 );
		final int n = 40 * 40 * 40;

		final float[] fused = new float[ n ];
		fuse( null, new FloatType() ).copy( block, fused );

		float lowest = Float.MAX_VALUE, highest = -Float.MAX_VALUE;
		for ( final float f : fused )
		{
			lowest = Math.min( lowest, f );
			highest = Math.max( highest, f );
		}

		System.out.println( "Fused intensities of the block: " + lowest + " ... " + highest );

		// ranges that start at 0, inside and above the intensities of the block, and that end inside of them
		for ( final double[] range : new double[][] { { 0, 200 }, { 40, 240 }, { 100, 1100 }, { 60, 90 }, { -50, 150 } } )
		{
			final double min = range[ 0 ], max = range[ 1 ];
			assertTrue( lowest < max && highest > min, "The block should have intensities inside the range " + min + " ... " + max );

			final RealUnsignedShortConverter< FloatType > conv16 = new RealUnsignedShortConverter<>( min, max );
			final short[] fused16 = new short[ n ];
			fuse( conv16, new UnsignedShortType() ).copy( block, fused16 );

			final RealUnsignedByteConverter< FloatType > conv8 = new RealUnsignedByteConverter<>( min, max );
			final byte[] fused8 = new byte[ n ];
			fuse( conv8, new UnsignedByteType() ).copy( block, fused8 );

			final FloatType in = new FloatType();
			final UnsignedShortType out16 = new UnsignedShortType();
			final UnsignedByteType out8 = new UnsignedByteType();

			for ( int i = 0; i < n; ++i )
			{
				in.set( fused[ i ] );
				conv16.convert( in, out16 );
				conv8.convert( in, out8 );

				// one gray level: the blocks compute in float
				assertEquals( out16.get(), fused16[ i ] & 0xffff, 1, "16 bit, range " + min + " ... " + max + ", fused intensity " + fused[ i ] );
				assertEquals( out8.get(), fused8[ i ] & 0xff, 1, "8 bit, range " + min + " ... " + max + ", fused intensity " + fused[ i ] );
			}
		}

		System.out.println( "✓ 8 and 16 bit output is scaled as the converters define it" );
	}

	private < T extends RealType< T > & NativeType< T > > BlockSupplier< T > fuse( final Converter< FloatType, T > converter, final T type )
	{
		final List< ViewId > viewIds = new ArrayList<>( spimData.getSequenceDescription().getViewDescriptions().values() );

		return BlkAffineFusion.init(
				converter,
				spimData.getSequenceDescription().getImgLoader(),
				viewIds,
				TransformVirtual.adjustAllTransforms( viewIds, spimData.getViewRegistrations().getViewRegistrations(), Double.NaN, Double.NaN ),
				spimData.getSequenceDescription().getViewDescriptions(),
				FusionType.AVG_BLEND,
				Double.NaN,
				1,
				null,
				bb,
				type,
				new int[] { 64, 64, 64 } );
	}

	public static Pair< BlockSupplier<UnsignedShortType>, Interval > testFusion(
			final SpimData2 spimData,
			final Interval boundingBox,
			final FusionType fusionType,
			final double downsampling,
			final double anisotropyFactor )
	{
		System.out.println( "Testing virtual fusion..." );

		final List< ViewId > viewIds = new ArrayList< ViewId >();
		viewIds.addAll( spimData.getSequenceDescription().getViewDescriptions().values() );

		final List< ViewId > removed = SpimData2.filterMissingViews( spimData, viewIds );
		IOFunctions.println( new Date( System.currentTimeMillis() ) + ": Removed " +  removed.size() + " views because they are not present." );

		// apply anisotropy to bounding box
		Interval boundingBoxFusion = FusionTools.createAnisotropicBoundingBox( boundingBox, anisotropyFactor ).getA();

		// apply downsampling to bounding box
		boundingBoxFusion = FusionTools.createDownsampledBoundingBox( boundingBoxFusion, downsampling ).getA();

		final HashMap< ViewId, AffineTransform3D > registrations =
				TransformVirtual.adjustAllTransforms(
						viewIds,
						spimData.getViewRegistrations().getViewRegistrations(),
						anisotropyFactor,
						downsampling );

		final BlockSupplier<UnsignedShortType> blk = BlkAffineFusion.init(
				(i,o) -> o.set( Math.round( i.get() ) ),
				spimData.getSequenceDescription().getImgLoader(),
				viewIds,
				registrations,
				spimData.getSequenceDescription().getViewDescriptions(),
				fusionType,
				anisotropyFactor,
				1,
				null,
				boundingBoxFusion,
				new UnsignedShortType(),
				new int[] { 64, 64, 64 } );

		return new ValuePair<BlockSupplier<UnsignedShortType>, Interval>( blk, boundingBoxFusion );
	}

	// ========== Manual Testing Method ==========

	public static void main( String[] args )
	{
		new ImageJ();

		SpimData2 spimData = SimulateUtil.setUp();//Large();

		System.out.println( "Views present:" );

		for ( final ViewId viewId : spimData.getSequenceDescription().getViewDescriptions().values() )
			System.out.println( Group.pvid( viewId ) );

		TestInterestPointDetection.testDoG( spimData, "beads" );
		TestRegistration.testRegistration( spimData, "beads", false );
		Interval bb = TestBoundingBox.testBoundingBox( spimData, false );

		final double downsampling = 2.0;
		final double anisotropyFactor = 4.0;
		final boolean useCellImg = false;

		final Pair<BlockSupplier<UnsignedShortType>, Interval> blks =
				testFusion( spimData, bb, FusionType.AVG_BLEND, downsampling, anisotropyFactor );

		final RandomAccessibleInterval< UnsignedShortType > img =
				Views.translate(
						(useCellImg) ?
								BlockAlgoUtils.cellImg( blks.getA(), blks.getB().dimensionsAsLongArray(), new int[] { 32, 32, 32 } ) :
								BlockSupplierUtils.arrayImg( blks.getA(), new FinalInterval( blks.getB().dimensionsAsLongArray() ) ),
						blks.getB().minAsLongArray() ); // offset

		ImageJFunctions.show( img );
	}

}
