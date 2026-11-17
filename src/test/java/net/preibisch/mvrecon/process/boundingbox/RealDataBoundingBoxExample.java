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
package net.preibisch.mvrecon.process.boundingbox;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;

import ij.ImageJ;
import mpicbg.spim.data.SpimDataException;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.algorithm.blocks.BlockSupplier;
import net.imglib2.img.array.ArrayImgFactory;
import net.imglib2.type.numeric.real.FloatType;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.boundingbox.MinFilterThresholdBoundingBoxGUI;
import net.preibisch.mvrecon.fiji.plugin.fusion.FusionGUI.FusionType;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBox;
import net.preibisch.mvrecon.process.boundingbox.BoundingBoxMinFilterThreshold;
import net.preibisch.mvrecon.process.deconvolution.DeconViews;
import net.preibisch.mvrecon.process.export.DisplayImage;
import net.preibisch.mvrecon.process.fusion.blk.BlkAffineFusion;
import net.preibisch.mvrecon.process.fusion.transformed.TransformVirtual;
import util.URITools;

/**
 * Test class for real data bounding box estimation.
 * This test requires a specific dataset file path and is meant for manual testing.
 */
public class RealDataBoundingBoxExample
{
	// ========== Manual Testing Method ==========
	public static void main( String[] args ) throws SpimDataException
	{
		new ImageJ();

		// one common ExecutorService for all
		final ExecutorService service = DeconViews.createExecutorService();

		// test a real scenario
		final SpimData2 spimData = new XmlIoSpimData2().load( URITools.toURI( "/Users/spreibi/Documents/Microscopy/SPIM/HisYFP-SPIM/dataset.xml" ) );

		final List< ViewId > viewIds = new ArrayList< ViewId >();
		viewIds.addAll( spimData.getSequenceDescription().getViewDescriptions().values() );

		// filter not present ViewIds
		final List< ViewId > removed = SpimData2.filterMissingViews( spimData, viewIds );
		IOFunctions.println( new Date( System.currentTimeMillis() ) + ": Removed " +  removed.size() + " views because they are not present." );

		System.out.println( viewIds.size() + " views in total." );

		final BoundingBoxMinFilterThreshold estimation = new BoundingBoxMinFilterThreshold(
				spimData,
				service,
				viewIds,
				new ArrayImgFactory<>( new FloatType() ),
				MinFilterThresholdBoundingBoxGUI.defaultBackgroundIntensity,
				MinFilterThresholdBoundingBoxGUI.defaultDiscardedObjectSize,
				true,
				8 );

		final BoundingBox bb = estimation.estimate( "MinFilterThresholdBoundingBoxGUI" );

		service.shutdown();

		// the views fused in the estimated bounding box
		final int[] blockSize = new DisplayImage().blocksize();

		final BlockSupplier< FloatType > fused = BlkAffineFusion.init(
				null,
				spimData.getSequenceDescription().getImgLoader(),
				viewIds,
				TransformVirtual.adjustAllTransforms( viewIds, spimData.getViewRegistrations().getViewRegistrations(), Double.NaN, Double.NaN ),
				spimData.getSequenceDescription().getViewDescriptions(),
				FusionType.AVG_BLEND,
				Double.NaN,
				1,
				null,
				bb,
				new FloatType(),
				blockSize );

		DisplayImage.getImagePlusInstance( fused, bb, blockSize, false, "Fused", estimation.getMinIntensity(), estimation.getMaxIntensity(), DisplayImage.service ).show();
	}
}
