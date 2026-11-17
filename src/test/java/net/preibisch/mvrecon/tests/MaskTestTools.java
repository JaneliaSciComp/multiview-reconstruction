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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.janelia.saalfeldlab.n5.DataType;
import org.janelia.saalfeldlab.n5.GzipCompression;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.imglib2.N5Utils;
import org.janelia.saalfeldlab.n5.universe.StorageFormat;

import bdv.img.n5.N5ImageLoader;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewRegistrations;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.Channel;
import mpicbg.spim.data.sequence.FinalVoxelDimensions;
import mpicbg.spim.data.sequence.Illumination;
import mpicbg.spim.data.sequence.SequenceDescription;
import mpicbg.spim.data.sequence.Tile;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.TimePoints;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.Cursor;
import net.imglib2.FinalDimensions;
import net.imglib2.RandomAccess;
import net.imglib2.img.Img;
import net.imglib2.img.array.ArrayImgs;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.type.numeric.integer.UnsignedShortType;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.boundingbox.BoundingBoxes;
import net.preibisch.mvrecon.fiji.spimdata.intensityadjust.IntensityAdjustments;
import net.preibisch.mvrecon.fiji.spimdata.interestpoints.ViewInterestPoints;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunctions;
import net.preibisch.mvrecon.fiji.spimdata.stitchingresults.StitchingResults;
import util.URITools;

/**
 * Small datasets for the tests of the masks: views of one size on an N5 in BigDataViewer's layout, with a pyramid.
 */
public class MaskTestTools
{
	/** the value of a pixel of a view */
	public interface Values
	{
		int value( int setup, int timepoint, long x, long y, long z );
	}

	/**
	 * A pyramid level as it is written here: the mean of blocks of fx x fy x fz pixels, complete blocks only (so
	 * pixel q of a level averages the pixels {@code [f * q, f * q + f - 1]} of the image).
	 */
	public static Img< UnsignedShortType > level( final Img< UnsignedShortType > img, final int[] f )
	{
		if ( f[ 0 ] == 1 && f[ 1 ] == 1 && f[ 2 ] == 1 )
			return img;

		final Img< UnsignedShortType > level = ArrayImgs.unsignedShorts( img.dimension( 0 ) / f[ 0 ], img.dimension( 1 ) / f[ 1 ], img.dimension( 2 ) / f[ 2 ] );
		final RandomAccess< UnsignedShortType > in = img.randomAccess();
		final Cursor< UnsignedShortType > out = level.localizingCursor();

		while ( out.hasNext() )
		{
			out.fwd();

			double sum = 0;

			for ( int dz = 0; dz < f[ 2 ]; ++dz )
				for ( int dy = 0; dy < f[ 1 ]; ++dy )
					for ( int dx = 0; dx < f[ 0 ]; ++dx )
					{
						in.setPosition( new long[] { out.getLongPosition( 0 ) * f[ 0 ] + dx, out.getLongPosition( 1 ) * f[ 1 ] + dy, out.getLongPosition( 2 ) * f[ 2 ] + dz } );
						sum += in.get().get();
					}

			out.get().set( ( int ) Math.round( sum / ( f[ 0 ] * f[ 1 ] * f[ 2 ] ) ) );
		}

		return level;
	}

	/**
	 * A dataset on a newly written N5 in {@code dir}: {@code numTimepoints} timepoints of
	 * {@code numChannels * numTiles} view setups (setup id = tile * numChannels + channel) of one size, voxel size
	 * (1, 1, 1), every view with the pyramid {@code factors}. The registration of a view is the identity calibration
	 * and a translation of its tile by {@code tile * tileStep} along x.
	 *
	 * @param dir - the dataset directory (the base path)
	 * @param size - the size of every view
	 * @param factors - the downsampling factors (x, y, z) of the levels, the first is (1, 1, 1)
	 * @param tileStep - by how many pixels along x two neighbouring tiles are apart
	 * @param values - the pixels of the views
	 */
	public static SpimData2 dataset(
			final Path dir,
			final long[] size,
			final int numTimepoints,
			final int numChannels,
			final int numTiles,
			final int[][] factors,
			final long tileStep,
			final Values values ) throws IOException
	{
		Files.createDirectories( dir );

		final File n5File = dir.resolve( "dataset.n5" ).toFile();
		final N5Writer n5 = URITools.instantiateN5Writer( StorageFormat.N5, n5File.toURI() );

		final double[][] downsamplingFactors = new double[ factors.length ][];

		for ( int l = 0; l < factors.length; ++l )
			downsamplingFactors[ l ] = new double[] { factors[ l ][ 0 ], factors[ l ][ 1 ], factors[ l ][ 2 ] };

		final ArrayList< ViewSetup > setups = new ArrayList<>();
		final ArrayList< TimePoint > timepoints = new ArrayList<>();
		final ArrayList< ViewRegistration > registrations = new ArrayList<>();

		for ( int t = 0; t < numTimepoints; ++t )
			timepoints.add( new TimePoint( t ) );

		for ( int tile = 0; tile < numTiles; ++tile )
			for ( int channel = 0; channel < numChannels; ++channel )
			{
				final int s = tile * numChannels + channel;

				setups.add( new ViewSetup( s, "setup " + s, new FinalDimensions( size ), new FinalVoxelDimensions( "um", 1, 1, 1 ), new Tile( tile ), new Channel( channel ), new Angle( 0 ), new Illumination( 0 ) ) );

				n5.createGroup( "setup" + s );
				n5.setAttribute( "setup" + s, "downsamplingFactors", downsamplingFactors );
				n5.setAttribute( "setup" + s, "dataType", DataType.UINT16 );

				for ( int t = 0; t < numTimepoints; ++t )
				{
					final Img< UnsignedShortType > img = ArrayImgs.unsignedShorts( size );
					final Cursor< UnsignedShortType > c = img.localizingCursor();

					while ( c.hasNext() )
					{
						c.fwd();
						c.get().set( values.value( s, t, c.getLongPosition( 0 ), c.getLongPosition( 1 ), c.getLongPosition( 2 ) ) );
					}

					for ( int l = 0; l < factors.length; ++l )
						N5Utils.save( level( img, factors[ l ] ), n5, "setup" + s + "/timepoint" + t + "/s" + l, new int[] { 32, 32, 16 }, new GzipCompression() );

					final AffineTransform3D translation = new AffineTransform3D();
					translation.setTranslation( tile * tileStep, 0, 0 );

					final ViewRegistration r = new ViewRegistration( t, s );
					r.preconcatenateTransform( new ViewTransformAffine( "calibration", new AffineTransform3D() ) );
					r.preconcatenateTransform( new ViewTransformAffine( "translation", translation ) );
					registrations.add( r );
				}
			}

		n5.close();

		final SequenceDescription seq = new SequenceDescription( new TimePoints( timepoints ), setups );
		seq.setImgLoader( new N5ImageLoader( n5File.toURI(), seq ) );

		return new SpimData2( dir.toUri(), seq, new ViewRegistrations( registrations ), new ViewInterestPoints(), new BoundingBoxes(), new PointSpreadFunctions(), new StitchingResults(), new IntensityAdjustments() );
	}

	/** @return the views of a dataset, sorted */
	public static List< ViewId > views( final SpimData2 data )
	{
		final List< ViewId > views = new ArrayList<>();

		for ( final ViewId v : data.getSequenceDescription().getViewDescriptions().keySet() )
			views.add( new ViewId( v.getTimePointId(), v.getViewSetupId() ) );

		Collections.sort( views );

		return views;
	}

	/** @return views of a dataset by timepoint and view setup: {@code view( t, s ), ...} */
	public static List< ViewId > views( final int... timepointAndSetup )
	{
		final List< ViewId > views = new ArrayList<>();

		for ( int i = 0; i < timepointAndSetup.length; i += 2 )
			views.add( new ViewId( timepointAndSetup[ i ], timepointAndSetup[ i + 1 ] ) );

		return views;
	}
}
