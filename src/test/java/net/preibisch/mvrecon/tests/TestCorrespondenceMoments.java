package net.preibisch.mvrecon.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.util.Pair;
import net.imglib2.util.ValuePair;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.CorrespondingInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPoint;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointsZarr;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointsZarrStore;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.InterestPointsZarrStore.Key;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.MatchMoments;

/** The moments of the correspondences that a commit writes per partner (InterestPointsZarrStore, gK/moments). */
public class TestCorrespondenceMoments
{
	@TempDir
	Path tmp;

	@BeforeEach
	public void tinyGrid() { new TestInterestPointsZarr().tinyGrid(); }

	@AfterEach
	public void restoreGrid() { new TestInterestPointsZarr().restoreGrid(); }

	/** the moments per partner from the points (as float32) and correspondences as they are stored */
	static Map< Pair< ViewId, String >, MatchMoments > expected( final List< InterestPoint > own, final List< CorrespondingInterestPoints > correspondences, final Map< Integer, List< InterestPoint > > partners )
	{
		final HashMap< Pair< ViewId, String >, MatchMoments > moments = new HashMap<>();
		for ( final CorrespondingInterestPoints c : correspondences )
		{
			final double[] p = position( own, c.getDetectionId() );
			final double[] q = position( partners.get( c.getCorrespondingViewId().getViewSetupId() ), c.getCorrespondingDetectionId() );
			moments.computeIfAbsent( new ValuePair<>( c.getCorrespondingViewId(), c.getCorrespodingLabel() ), k -> new MatchMoments( 3 ) ).add( p, q );
		}
		return moments;
	}

	static double[] position( final List< InterestPoint > points, final int id )
	{
		for ( final InterestPoint point : points )
			if ( point.getId() == id )
				return new double[] { (float) point.getL()[ 0 ], (float) point.getL()[ 1 ], (float) point.getL()[ 2 ] };
		throw new IllegalArgumentException( "no id " + id );
	}

	static void assertSame( final Map< Pair< ViewId, String >, MatchMoments > expected, final Map< Pair< ViewId, String >, MatchMoments > actual, final String what )
	{
		assertNotNull( actual, what );
		assertEquals( expected.keySet(), actual.keySet(), what );
		for ( final Pair< ViewId, String > partner : expected.keySet() )
		{
			final double[] e = expected.get( partner ).toRow(), a = actual.get( partner ).toRow();
			for ( int i = 0; i < MatchMoments.ROW; ++i )
				assertEquals( e[ i ], a[ i ], 1e-9 * Math.max( 1, Math.abs( e[ i ] ) ), what + ", partner " + partner.getA().getViewSetupId() + ", value " + i );
		}
	}

	static Map< Integer, List< InterestPoint > > allPoints( final String label )
	{
		final HashMap< Integer, List< InterestPoint > > points = new HashMap<>();
		for ( int view = 0; view < TestInterestPointsZarr.VIEW_COUNT; ++view )
			points.put( view, TestInterestPointsZarr.points( view, label ) );
		return points;
	}

	@Test
	public void commitWritesTheMomentsOfTheCorrespondences() throws Exception
	{
		final File base = tmp.resolve( "dataset" ).toFile();
		base.mkdirs();
		final URI baseURI = base.toURI();
		final InterestPointsZarrStore store = InterestPointsZarrStore.get( baseURI );
		final String[] labels = TestInterestPointsZarr.LABELS; // dense and sparse ids

		TestInterestPointsZarr.saveAll( store, baseURI, TestInterestPointsZarr.VIEW_COUNT, labels );

		for ( final String label : labels )
			for ( int view = 0; view < TestInterestPointsZarr.VIEW_COUNT; ++view )
				assertSame(
						expected( TestInterestPointsZarr.points( view, label ), TestInterestPointsZarr.correspondences( view, label ), allPoints( label ) ),
						TestInterestPointsZarr.list( baseURI, view, label ).getCorrespondenceMoments(), label + " view " + view );

		// unsaved changes: no moments
		final InterestPointsZarr changed = TestInterestPointsZarr.list( baseURI, 0, "beads" );
		changed.setCorrespondingInterestPoints( new ArrayList<>( TestInterestPointsZarr.correspondences( 0, "beads" ) ) );
		assertNull( changed.getCorrespondenceMoments() );

		// only the points of view 1 change: the moments of its partners, whose correspondences did not change, follow
		final List< InterestPoint > moved = new ArrayList<>();
		for ( final InterestPoint p : TestInterestPointsZarr.points( 1, "beads" ) )
			moved.add( new InterestPoint( p.getId(), new double[] { p.getL()[ 0 ] + 5, p.getL()[ 1 ], p.getL()[ 2 ] - 2 } ) );
		store.beginBatch();
		final InterestPointsZarr view1 = TestInterestPointsZarr.list( baseURI, 1, "beads" );
		view1.setInterestPoints( moved );
		view1.saveInterestPoints( false );
		store.commit();

		final Map< Integer, List< InterestPoint > > points = allPoints( "beads" );
		points.put( 1, moved );
		for ( int view = 0; view < TestInterestPointsZarr.VIEW_COUNT; ++view )
			assertSame(
					expected( points.get( view ), TestInterestPointsZarr.correspondences( view, "beads" ), points ),
					TestInterestPointsZarr.list( baseURI, view, "beads" ).getCorrespondenceMoments(), "moved, view " + view );

		// a generation without moments (written before they existed): none, until the next commit of the group computes all
		final File group = TestInterestPointsZarr.groupDir( new File( base, InterestPointsZarrStore.ZARR_CONTAINER ), "beads", 0 );
		final File[] generations = group.listFiles( f -> f.isDirectory() && f.getName().startsWith( "g" ) );
		assertEquals( 1, generations.length );
		try ( Stream< Path > paths = Files.walk( new File( generations[ 0 ], "moments" ).toPath() ) )
		{
			paths.sorted( Comparator.reverseOrder() ).forEach( path -> path.toFile().delete() );
		}

		final InterestPointsZarrStore otherJvm = new InterestPointsZarrStore( baseURI );
		assertNull( otherJvm.moments( new Key( 0, 0, "beads" ) ) );

		otherJvm.beginBatch();
		otherJvm.saveCorrespondences( new Key( 0, 5, "beads" ), TestInterestPointsZarr.correspondences( 5, "beads" ) );
		otherJvm.commit();

		final InterestPointsZarrStore thirdJvm = new InterestPointsZarrStore( baseURI );
		for ( int view = 0; view < TestInterestPointsZarr.VIEW_COUNT; ++view )
		{
			final Map< Key, MatchMoments > stored = thirdJvm.moments( new Key( 0, view, "beads" ) );
			assertNotNull( stored, "view " + view );
			final HashMap< Pair< ViewId, String >, MatchMoments > byPair = new HashMap<>();
			stored.forEach( ( k, m ) -> byPair.put( k.toPair(), m ) );
			assertSame( expected( points.get( view ), TestInterestPointsZarr.correspondences( view, "beads" ), points ), byPair, "recomputed, view " + view );
		}
	}
}
