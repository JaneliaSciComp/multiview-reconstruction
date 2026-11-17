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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;

import mpicbg.spim.data.sequence.ViewId;
import net.preibisch.mvrecon.fiji.plugin.Image_Fusion;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.ActionHistoryRecorder;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.ActionRecord;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.ActionToSparkCli;

/**
 * The BigStitcher-Spark commands rendered for the record of a fusion, and what the record of a non-rigid fusion (removed) renders
 */
public class TestActionToSparkCliFusion
{
	/**
	 * @return the parameters of a fusion into a sharded OME-ZARR as Image_Fusion and ExportN5Api record them, with the keys that
	 * 		older versions recorded with every fusion for BigStitcher-Spark's nonrigid-fusion (shardSize, n5Dataset)
	 */
	protected static LinkedHashMap< String, String > fusionParams()
	{
		final LinkedHashMap< String, String > params = new LinkedHashMap<>();
		params.put( "fusion", "AVG_BLEND" );
		params.put( "pixelType", "UINT16" );
		params.put( "minIntensity", "0.0" );
		params.put( "maxIntensity", "65535.0" );
		params.put( "exporter", "OME-ZARR/N5/HDF5 export using N5-API" );
		params.put( "boundingBox", "My Bounding Box" );
		params.put( "n5Path", "/data/fused.zarr" );
		params.put( "storage", "ZARR" );
		params.put( "blockSize", "128,128,64" );
		params.put( "blockScale", "2,2,2" );
		params.put( "compression", "Zstandard" );
		params.put( "useSharding", "true" );
		params.put( "shardSize", "256,256,128" );
		params.put( "n5Dataset", "/0" );
		params.put( "multiRes", "true" );
		params.put( "downsampling", "1,1,1;2,2,1" );

		return params;
	}

	protected static List< String > render( final LinkedHashMap< String, String > params )
	{
		final List< ViewId > views = Arrays.asList( new ViewId( 0, 0 ), new ViewId( 0, 1 ) );

		return ActionToSparkCli.render( new ActionRecord( "fusion", 0, Image_Fusion.class.getName(), params, views, "fusion" ), "dataset.xml" );
	}

	@Test
	public void testFusion()
	{
		final List< String > lines = render( fusionParams() );

		assertEquals( 2, lines.size(), "the container and the fusion: " + lines );

		final String container = lines.get( 0 );
		final String fusion = lines.get( 1 );

		assertTrue( container.startsWith( "./create-fusion-container -x dataset.xml -o /data/fused.zarr -s ZARR" ), container );
		assertTrue( container.contains( " --blockSize 128,128,64" ) && container.contains( " --useSharding" ) && container.contains( " -c Zstandard" ), container );
		assertTrue( container.contains( " -d UINT16" ) && container.contains( " --minIntensity 0.0" ) && container.contains( " --maxIntensity 65535.0" ), container );
		assertTrue( container.contains( " -b 'My Bounding Box'" ) && container.contains( " -ds '1,1,1;2,2,1'" ) && container.contains( " --shardSizeFactor 2,2,2" ), container );
		assertEquals( "./fusion -o /data/fused.zarr -s ZARR -f AVG_BLEND", fusion );

		// what only the removed nonrigid-fusion command took is not rendered
		for ( final String line : lines )
			assertFalse( line.contains( "256,256,128" ) || line.contains( " /0" ) || line.contains( "nonrigid" ), line );
	}

	/**
	 * The fusion type is recorded by the name of its constant (what Image_Fusion puts into the record) and rendered
	 * as the value of {@code -f}, whose values in BigStitcher-Spark are the names of the same enum: also the rule for
	 * sheared tiles, {@code DEEPEST_INSIDE_WINS}
	 */
	@Test
	public void testFusionTypes()
	{
		for ( final FusionType type : FusionType.values() )
		{
			final LinkedHashMap< String, String > params = fusionParams();
			ActionHistoryRecorder.put( params, "fusion", type );

			final List< String > lines = render( params );

			assertEquals( 2, lines.size(), type + ": " + lines );
			assertEquals( "./fusion -o /data/fused.zarr -s ZARR -f " + type.name(), lines.get( 1 ) );
		}

		assertEquals( "DEEPEST_INSIDE_WINS", FusionType.values()[ FusionType.values().length - 1 ].name() );
	}

	@Test
	public void testRecordedNonRigidFusion()
	{
		// the record of a non-rigid fusion in the history of an existing dataset; nothing records these two keys anymore
		final LinkedHashMap< String, String > params = fusionParams();
		params.put( "nonRigid", "true" );
		params.put( "interestPoints", "beads;nuclei" );

		final List< String > lines = render( params );

		// one comment line that says what happened and what to use instead, and no command
		assertEquals( 1, lines.size(), lines.toString() );

		final String comment = lines.get( 0 );

		assertTrue( comment.startsWith( "# " ), comment );
		assertTrue( comment.contains( "non-rigid fusion" ) && comment.contains( "removed" ) && comment.contains( "not translated" ), comment );
		assertTrue( comment.contains( "thin-plate-spline" ) && comment.contains( "-fm THIN_PLATE_SPLINE" ) && comment.contains( "split dataset" ), comment );
	}
}
