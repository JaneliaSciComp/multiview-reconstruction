package net.preibisch.mvrecon.process.fusion.blk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import net.preibisch.mvrecon.process.fusion.blk.SplitImgLoaderThinPlateSplineFusion.LandmarkOptions;
import net.preibisch.mvrecon.process.fusion.blk.SplitImgLoaderThinPlateSplineFusion.Midpoint;

/** The helpers of the landmark options: binning of correspondence midpoints. */
public class SplitImgLoaderThinPlateSplineFusionLandmarksTest
{
	private static Midpoint entry( final double[] local, final double[] mid, final double[] render )
	{
		return new Midpoint( local, mid, render );
	}

	@Test
	public void binsAverageTheirEntriesAndDropSparseBins()
	{
		final List< Midpoint > e = new ArrayList<>();
		// bin (0,0,0): three entries; render z 10 * anisotropy 6 = global 60 < 100
		e.add( entry( new double[] { 0, 0, 0 }, new double[] { 1, 1, 1 }, new double[] { 10, 10, 10 } ) );
		e.add( entry( new double[] { 3, 0, 0 }, new double[] { 4, 1, 1 }, new double[] { 20, 10, 10 } ) );
		e.add( entry( new double[] { 6, 0, 0 }, new double[] { 7, 1, 1 }, new double[] { 30, 10, 10 } ) );
		// bin (0,0,1): render z 20 -> global 120; only two entries, below minPerBin
		e.add( entry( new double[] { 0, 0, 9 }, new double[] { 0, 0, 9 }, new double[] { 10, 10, 20 } ) );
		e.add( entry( new double[] { 0, 0, 9 }, new double[] { 0, 0, 9 }, new double[] { 10, 10, 21 } ) );

		final List< Midpoint > bins = SplitImgLoaderThinPlateSplineFusion.binMidpoints( e, new double[] { 1, 1, 6 }, new double[] { 100, 100, 100 }, 3 );
		assertEquals( 1, bins.size() );
		assertArrayEquals( new double[] { 3, 0, 0 }, bins.get( 0 ).local(), 1e-12 );
		assertArrayEquals( new double[] { 4, 1, 1 }, bins.get( 0 ).midpoint(), 1e-12 ); // the mean midpoint

		// the same entries with minPerBin 2 give both bins, in order of first appearance
		final List< Midpoint > two = SplitImgLoaderThinPlateSplineFusion.binMidpoints( e, new double[] { 1, 1, 6 }, new double[] { 100, 100, 100 }, 2 );
		assertEquals( 2, two.size() );
		assertArrayEquals( new double[] { 0, 0, 9 }, two.get( 1 ).local(), 1e-12 );

		// without the anisotropy factor all five fall into one bin
		assertEquals( 1, SplitImgLoaderThinPlateSplineFusion.binMidpoints( e, new double[] { 1, 1, 1 }, new double[] { 100, 100, 100 }, 5 ).size() );

		// per-axis bin sizes: the first three entries differ only in x (render 10, 20, 30), so bins 5 wide in x separate them,
		// while bins 10 deep in z keep them together (all at global z 60)
		assertEquals( 3, SplitImgLoaderThinPlateSplineFusion.binMidpoints( e.subList( 0, 3 ), new double[] { 1, 1, 6 }, new double[] { 5, 100, 100 }, 1 ).size() );
		assertEquals( 1, SplitImgLoaderThinPlateSplineFusion.binMidpoints( e.subList( 0, 3 ), new double[] { 1, 1, 6 }, new double[] { 100, 100, 10 }, 1 ).size() );
	}

	@Test
	public void optionsAreValidated()
	{
		assertEquals( 0, LandmarkOptions.defaults().midpointBinSize[ 2 ] );
		assertEquals( false, LandmarkOptions.defaults().binning() );
		assertThrows( IllegalArgumentException.class, () -> new LandmarkOptions( new double[] { 512, 512, 0 }, 3 ) );
		assertThrows( IllegalArgumentException.class, () -> new LandmarkOptions( 512, 0 ) );
	}
}
