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
package net.preibisch.mvrecon.fiji.plugin.resave;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.janelia.saalfeldlab.n5.DataType;
import org.junit.jupiter.api.Test;

import mpicbg.spim.data.sequence.ViewId;

public class ResaveViewBatchesTest
{
	private static List< Integer > sizes( final int views, final int blocksPerView, final long[] dims, final int threads, final boolean wholeViewsInMemory )
	{
		final Map< ViewId, List< long[][] > > grid = new LinkedHashMap<>();
		final Map< Integer, long[] > dimensions = new HashMap<>();
		final Map< Integer, DataType > dataTypes = new HashMap<>();
		for ( int v = 0; v < views; ++v )
		{
			final List< long[][] > blocks = new ArrayList<>();
			for ( int b = 0; b < blocksPerView; ++b )
				blocks.add( new long[ 3 ][ 3 ] );
			grid.put( new ViewId( 0, v ), blocks );
			dimensions.put( v, dims );
			dataTypes.put( v, DataType.UINT16 );
		}
		final ParametersResaveN5Api p = new ParametersResaveN5Api();
		p.numCellCreatorThreads = threads;
		final List< List< ViewId > > batches = Resave_N5Api.viewBatches( grid, dimensions, dataTypes, p, 0, wholeViewsInMemory );
		// every view once, in order
		assertEquals( grid.keySet().stream().collect( Collectors.toList() ), batches.stream().flatMap( List::stream ).collect( Collectors.toList() ) );
		return batches.stream().map( List::size ).collect( Collectors.toList() );
	}

	/** views are added until there are as many compute blocks as threads */
	@Test
	public void batchesFillTheThreads()
	{
		final long[] small = { 64, 64, 64 };
		assertEquals( List.of( 2, 2, 1 ), sizes( 5, 4, small, 8, false ) );
		assertEquals( List.of( 5 ), sizes( 5, 1, small, 16, false ) );
		// a view with more blocks than threads goes alone
		assertEquals( List.of( 1, 1, 1 ), sizes( 3, 24, small, 16, false ) );
	}

	/** a loader that may open whole views: no second view if two do not fit into half the heap */
	@Test
	public void batchesStayWithinMemory()
	{
		final long side = ( long ) Math.cbrt( Runtime.getRuntime().maxMemory() / 6.0 ); // one view = a third of the heap
		final long[] large = { side, side, side };
		assertEquals( List.of( 1, 1, 1 ), sizes( 3, 1, large, 16, true ) );
		assertEquals( List.of( 3 ), sizes( 3, 1, large, 16, false ) );
	}
}
