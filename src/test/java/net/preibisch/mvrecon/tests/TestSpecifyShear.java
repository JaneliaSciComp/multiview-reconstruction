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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.janelia.saalfeldlab.n5.universe.StorageFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ij.Macro;
import mpicbg.spim.data.SpimData;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.sequence.MultiResolutionImgLoader;
import mpicbg.spim.data.sequence.ViewId;
import mpicbg.spim.data.sequence.ViewSetup;
import net.imglib2.img.array.ArrayImgs;
import net.preibisch.mvrecon.fiji.plugin.Specify_Calibration;
import net.preibisch.mvrecon.fiji.plugin.Specify_Shear;
import net.preibisch.mvrecon.fiji.plugin.resave.ParametersResaveN5Api;
import net.preibisch.mvrecon.fiji.plugin.resave.Resave_N5Api;
import net.preibisch.mvrecon.fiji.spimdata.SpimData2;
import net.preibisch.mvrecon.fiji.spimdata.XmlIoSpimData2;
import net.preibisch.mvrecon.fiji.spimdata.actionhistory.ActionRecord;
import net.preibisch.mvrecon.fiji.spimdata.imgloaders.shear.ShearViewerImgLoader;
import net.preibisch.mvrecon.fiji.spimdata.pointspreadfunctions.PointSpreadFunction;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.fiji.spimdata.shear.ViewCalibration;

/**
 * "Specify Shear" ({@link Specify_Shear}): the views of a dataset become sheared as the dataset is, no image is
 * rewritten (the shear is no longer defined by the resave). On the small synthetic dataset of {@link TestShearResave}:
 * the dataset that is given stays as it is, the new one serves every raw pixel at its true position, survives the XML
 * and is resaved with levels that fit; content of the unsheared images is only left behind when asked to; a shear can
 * be changed but not removed; levels of the stored images that do not fit are hidden and named; and
 * "Specify Calibration" can rebuild the calibration transformations.
 */
public class TestSpecifyShear
{
	@TempDir
	Path tempDir;

	static final int[][] ONE_LEVEL = new int[][] { { 1, 1, 1 } };

	static Specify_Shear.Specification specification()
	{
		final Specify_Shear.Specification s = new Specify_Shear.Specification();
		s.shear.putAll( TestShearResave.shearMap() );
		s.planeSpacing.put( 0, TestShearResave.PLANE_SPACING_0 );

		return s;
	}

	static void assertSheared( final SpimData2 sheared, final SpimData2 input, final int[][] factors )
	{
		for ( int s = 0; s < TestShearResave.SHEARS.length; ++s )
		{
			if ( TestShearResave.SHEARS[ s ] == null )
				TestShearResave.assertUnshearedSetup( sheared, input, s, factors, TestShearResave.TIMEPOINTS, TestShearResave.HASH );
			else
				TestShearResave.assertShearedSetup( sheared, s, TestShearResave.SHEARS[ s ], TestShearResave.SIZES[ s ], TestShearResave.voxelsAfter()[ s ], TestShearResave.calScale( s ), factors, TestShearResave.TIMEPOINTS, TestShearResave.HASH );
		}
	}

	/** the dataset as it is becomes sheared: a new dataset around the same images, in memory, in the XML, and resaved */
	@Test
	public void specify() throws Exception
	{
		final Path dir = tempDir.resolve( "in" );
		final SpimData2 input = TestShearResave.rawDataset( dir, TestShearResave.SIZES, TestShearResave.VOXELS, TestShearResave.ANGLES, TestShearResave.TIMEPOINTS, TestShearResave.HASH );

		final String before = TestShearResave.snapshot( input );
		final byte[] xmlBefore = Files.readAllBytes( dir.resolve( "dataset.xml" ) );
		final int historyBefore = input.getActionHistory().size();
		final List< ViewId > views = TestShearResave.allViews( input );

		final SpimData2 sheared = Specify_Shear.specify( input, views, specification() );

		assertNotNull( sheared );
		assertNotSame( input, sheared );

		// the dataset that was given is as it was, nothing was written
		assertEquals( before, TestShearResave.snapshot( input ) );
		assertArrayEquals( xmlBefore, Files.readAllBytes( dir.resolve( "dataset.xml" ) ) );
		assertEquals( 2, Files.list( dir ).count() );

		// the loader of sheared views around the loader the dataset had
		assertTrue( sheared.getSequenceDescription().getImgLoader() instanceof ShearViewerImgLoader );
		assertSame( input.getSequenceDescription().getImgLoader(), TestShearResave.loader( sheared ).getUnderlyingImgLoader() );
		assertSame( sheared.getSequenceDescription(), TestShearResave.loader( sheared ).getSequenceDescription() );

		assertSheared( sheared, input, ONE_LEVEL );

		// the action history has the shear per view setup
		assertEquals( historyBefore + 1, sheared.getActionHistory().size() );
		final ActionRecord record = sheared.getActionHistory().getRecords().get( sheared.getActionHistory().size() - 1 );
		assertEquals( "specify-shear", record.getActionId() );
		assertEquals( "0=3.4;1=-2.3", record.getParams().get( "shearX" ) );
		assertEquals( "1=1.6", record.getParams().get( "shearY" ) );
		assertEquals( "0=0.4", record.getParams().get( "planeSpacing" ) );
		assertNull( record.getParams().get( "dropExistingContent" ) );

		// nothing is hidden: the stored images have one level
		assertTrue( Specify_Shear.hiddenLevels( sheared, Arrays.asList( 0, 1, 2 ) ).isEmpty() );

		// the XML: saved next to the images, loaded again
		assertTrue( new XmlIoSpimData2().save( sheared, dir.resolve( "sheared.xml" ).toUri() ) );
		final String xml = new String( Files.readAllBytes( dir.resolve( "sheared.xml" ) ), java.nio.charset.StandardCharsets.UTF_8 );
		assertTrue( xml.contains( "<ImageLoader format=\"shear.viewerimgloader\">" ), xml );
		assertTrue( xml.contains( "<Attributes name=\"shear\">" ), xml );

		final SpimData2 loaded = new XmlIoSpimData2().load( dir.resolve( "sheared.xml" ).toUri() );
		assertSheared( loaded, input, ONE_LEVEL );
		assertEquals( "specify-shear", loaded.getActionHistory().getRecords().get( loaded.getActionHistory().size() - 1 ).getActionId() );

		// a resave of the sheared dataset (it is not told any shear): the raw stacks with levels that fit, still sheared
		for ( final StorageFormat format : new StorageFormat[] { StorageFormat.N5, StorageFormat.ZARR } )
		{
			final ParametersResaveN5Api p = TestShearResave.params( tempDir.resolve( "resaved_" + format ), "sheared", format, TestShearResave.FACTORS, Arrays.asList( 0, 1, 2 ) );
			final SpimData2 resaved = Resave_N5Api.resaveN5( loaded, TestShearResave.allViews( loaded ), p, true, dir.resolve( "sheared.xml" ).toUri() );

			assertNotNull( resaved );
			TestShearResave.assertResult( new XmlIoSpimData2().load( p.xmlURI ), input, format, TestShearResave.FACTORS );
		}
	}

	/** content of the unsheared images, a shear that is there already, another shear, and what cannot be done */
	@Test
	public void contentAndChanges() throws Exception
	{
		final Path dir = tempDir.resolve( "in" );
		final SpimData2 input = TestShearResave.rawDataset( dir, TestShearResave.SIZES, TestShearResave.VOXELS, TestShearResave.ANGLES, TestShearResave.TIMEPOINTS, TestShearResave.HASH );
		final List< ViewId > views = TestShearResave.allViews( input );

		// interest points of a view that becomes sheared and of one that does not, PSFs of both kinds
		TestShearResave.addInterestPoints( input, new ViewId( 0, 0 ), "beads", 20 );
		TestShearResave.addInterestPoints( input, new ViewId( 0, 2 ), "beads", 20 );
		input.getPointSpreadFunctions().addPSF( new ViewId( 0, 1 ), new PointSpreadFunction( input, new ViewId( 0, 1 ), ArrayImgs.floats( 3, 3, 3 ) ) );
		input.getPointSpreadFunctions().addPSF( new ViewId( 0, 2 ), new PointSpreadFunction( input, new ViewId( 0, 2 ), ArrayImgs.floats( 3, 3, 3 ) ) );

		final Specify_Shear.Plan plan = Specify_Shear.plan( input, views, specification() );
		assertNull( plan.error );
		assertEquals( new java.util.TreeSet<>( Arrays.asList( 0, 1 ) ), plan.becomeSheared.keySet() );
		assertTrue( plan.change.isEmpty() );

		// not without being told to leave the content behind
		assertNull( Specify_Shear.specify( input, views, specification() ) );
		assertNull( Shear.of( input.getSequenceDescription().getViewSetups().get( 0 ) ) );

		final Specify_Shear.Specification drop = specification();
		drop.dropExistingContent = true;

		final SpimData2 sheared = Specify_Shear.specify( input, views, drop );
		assertNotNull( sheared );

		// the points and the PSF of the sheared views are gone, those of the unsheared view are kept; the input has all
		assertNull( sheared.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, 0 ) ).getInterestPointList( "beads" ) );
		assertNotNull( sheared.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, 2 ) ).getInterestPointList( "beads" ) );
		assertEquals( Collections.singleton( new ViewId( 0, 2 ) ), sheared.getPointSpreadFunctions().getPointSpreadFunctions().keySet() );
		assertEquals( 2, input.getPointSpreadFunctions().getPointSpreadFunctions().size() );
		assertNotNull( input.getViewInterestPoints().getViewInterestPointLists( new ViewId( 0, 0 ) ).getInterestPointList( "beads" ) );
		assertEquals( "true", sheared.getActionHistory().getRecords().get( sheared.getActionHistory().size() - 1 ).getParams().get( "dropExistingContent" ) );

		assertSheared( sheared, input, ONE_LEVEL );

		// the shear the views have: nothing to do
		assertTrue( Specify_Shear.plan( sheared, views, specification() ).isEmpty() );
		assertNull( Specify_Shear.specify( sheared, views, specification() ) );

		// another shear for a view setup that is sheared: changed in place, by a re-round
		final Specify_Shear.Specification other = new Specify_Shear.Specification();
		other.shear.put( 0, new double[] { 3.0, 0.5 } );

		final Specify_Shear.Plan change = Specify_Shear.plan( sheared, views, other );
		assertNull( change.error );
		assertTrue( change.becomeSheared.isEmpty() );
		assertEquals( Collections.singleton( 0 ), change.change.keySet() );

		// where a raw pixel is in the world: the model of the view after the shift of the planes
		final net.imglib2.realtransform.AffineTransform3D rawToWorldBefore = sheared.getViewRegistrations().getViewRegistration( new ViewId( 0, 0 ) ).getModel().copy();
		rawToWorldBefore.concatenate( Shear.of( sheared.getSequenceDescription().getViewSetups().get( 0 ) ).geometry().level0().rawToCanvas() );

		assertSame( sheared, Specify_Shear.specify( sheared, views, other ) );
		assertEquals( 3.0, Shear.of( sheared.getSequenceDescription().getViewSetups().get( 0 ) ).getShearX(), 0 );
		assertEquals( 0.5, Shear.of( sheared.getSequenceDescription().getViewSetups().get( 0 ) ).getShearY(), 0 );
		assertEquals( -2.3, Shear.of( sheared.getSequenceDescription().getViewSetups().get( 1 ) ).getShearX(), 0 );

		// the views keep their place: the pixel grid moved (the whole-pixel shift in y is 1 now), every raw pixel is
		// where it was
		assertArrayEquals( new long[] { 3, 1 }, Shear.of( sheared.getSequenceDescription().getViewSetups().get( 0 ) ).geometry().level0().integerShear() );

		final net.imglib2.realtransform.AffineTransform3D rawToWorldAfter = sheared.getViewRegistrations().getViewRegistration( new ViewId( 0, 0 ) ).getModel().copy();
		rawToWorldAfter.concatenate( Shear.of( sheared.getSequenceDescription().getViewSetups().get( 0 ) ).geometry().level0().rawToCanvas() );

		assertArrayEquals( rawToWorldBefore.getRowPackedCopy(), rawToWorldAfter.getRowPackedCopy(), 1e-9 );

		// a shear cannot be removed again
		final Specify_Shear.Specification zero = new Specify_Shear.Specification();
		zero.shear.put( 1, new double[] { 0, 0 } );
		assertNotNull( Specify_Shear.plan( sheared, views, zero ).error );
		assertNull( Specify_Shear.specify( sheared, views, zero ) );
		assertNotNull( Shear.of( sheared.getSequenceDescription().getViewSetups().get( 1 ) ) );

		// a shear of 0 for a view that is not sheared, or no shear at all: nothing to do
		final Specify_Shear.Specification none = new Specify_Shear.Specification();
		none.shear.put( 2, new double[] { 0, 0 } );
		assertTrue( Specify_Shear.plan( sheared, views, none ).isEmpty() );
		assertNull( Specify_Shear.specify( sheared, views, none ) );
		assertNull( Specify_Shear.specify( sheared, views, new Specify_Shear.Specification() ) );

		// values that cannot be used
		final Specify_Shear.Specification bad = new Specify_Shear.Specification();
		bad.shear.put( 2, new double[] { Double.NaN, 0 } );
		assertNotNull( Specify_Shear.plan( sheared, views, bad ).error );
		assertNull( Specify_Shear.specify( sheared, views, bad ) );

		// only the view setups of the given views
		final Specify_Shear.Specification onlyTwo = new Specify_Shear.Specification();
		onlyTwo.shear.put( 2, new double[] { 1.5, 0 } );
		assertTrue( Specify_Shear.plan( sheared, Arrays.asList( new ViewId( 0, 0 ) ), onlyTwo ).isEmpty() );
	}

	/** resolution levels of the stored images that do not fit the shear are hidden and named */
	@Test
	public void hiddenLevels() throws Exception
	{
		final Path dir = tempDir.resolve( "in" );
		final SpimData2 raw = TestShearResave.rawDataset( dir, TestShearResave.SIZES, TestShearResave.VOXELS, TestShearResave.ANGLES, TestShearResave.TIMEPOINTS, TestShearResave.HASH );

		// the dataset as an ordinary resave makes it, with levels that average planes: z joins at once
		final int[][] factors = new int[][] { { 1, 1, 1 }, { 2, 2, 1 }, { 2, 2, 2 }, { 4, 4, 4 } };
		final ParametersResaveN5Api p = TestShearResave.params( tempDir.resolve( "pyramid" ), "dataset", StorageFormat.N5, factors, Arrays.asList( 0, 1, 2 ) );
		final SpimData2 input = Resave_N5Api.resaveN5( raw, TestShearResave.allViews( raw ), p, true, dir.resolve( "dataset.xml" ).toUri() );

		assertNotNull( input );
		assertEquals( 4, ( ( MultiResolutionImgLoader ) input.getSequenceDescription().getImgLoader() ).getSetupImgLoader( 0 ).getMipmapResolutions().length );

		final SpimData2 sheared = Specify_Shear.specify( input, TestShearResave.allViews( input ), specification() );
		assertNotNull( sheared );

		// 3.4 px per plane: (2,2,2) and (4,4,4) have 3.4 level pixels per level plane, (2,2,1) is fine
		final List< String > lines = Specify_Shear.hiddenLevels( sheared, Arrays.asList( 0, 1, 2 ) );
		assertEquals( 1, lines.size(), lines.toString() );
		assertTrue( lines.get( 0 ).contains( "2 of 4 resolution levels of view setups 0-1 cannot be used with their shear ({2,2,2}, {4,4,4}" ), lines.get( 0 ) );
		assertTrue( lines.get( 0 ).startsWith( "WARNING: " ) && lines.get( 0 ).contains( "resave" ), lines.get( 0 ) );

		final MultiResolutionImgLoader loader = ( MultiResolutionImgLoader ) sheared.getSequenceDescription().getImgLoader();
		assertEquals( 2, loader.getSetupImgLoader( 0 ).getMipmapResolutions().length );
		assertEquals( 2, loader.getSetupImgLoader( 1 ).getMipmapResolutions().length );
		assertEquals( 4, loader.getSetupImgLoader( 2 ).getMipmapResolutions().length );

		// a small shear fits all levels
		final Specify_Shear.Specification small = new Specify_Shear.Specification();
		small.shear.put( 0, new double[] { 0.8, 0 } );

		final SpimData2 fits = Specify_Shear.specify( input, TestShearResave.allViews( input ), small );
		assertNotNull( fits );
		assertTrue( Specify_Shear.hiddenLevels( fits, Arrays.asList( 0, 1, 2 ) ).isEmpty() );
		assertEquals( 4, ( ( MultiResolutionImgLoader ) fits.getSequenceDescription().getImgLoader() ).getSetupImgLoader( 0 ).getMipmapResolutions().length );
	}

	/** runs the dialogs of "Specify Shear" by a macro, as a plugin thread */
	static Specify_Shear.Specification queryByMacro( final String options, final SpimData2 data, final Collection< ? extends ViewId > views ) throws Exception
	{
		final Specify_Shear.Specification[] result = new Specify_Shear.Specification[ 1 ];
		final Throwable[] error = new Throwable[ 1 ];

		final Thread thread = new Thread( () -> {
			try
			{
				Macro.setOptions( options );
				result[ 0 ] = Specify_Shear.query( data, views );
			}
			catch ( final Throwable t )
			{
				error[ 0 ] = t;
			}
			finally
			{
				Macro.setOptions( null );
			}
		}, "Run$_specify_shear" );

		thread.start();
		thread.join();

		if ( error[ 0 ] != null )
			throw new RuntimeException( error[ 0 ] );

		return result[ 0 ];
	}

	/** the dialogs, run by macros (skipped without a display) */
	@Test
	public void dialogsByMacro() throws Exception
	{
		assumeFalse( GraphicsEnvironment.isHeadless() );

		final Path dir = tempDir.resolve( "in" );
		final SpimData2 input = TestShearResave.rawDataset( dir, TestShearResave.SIZES, TestShearResave.VOXELS, TestShearResave.ANGLES, TestShearResave.TIMEPOINTS, TestShearResave.HASH );
		final List< ViewId > views = TestShearResave.allViews( input );

		final int mode = Specify_Shear.defaultMode, axis = Specify_Shear.defaultAxis;
		final boolean perAngle = Specify_Shear.defaultPerAngle, isTrue = Specify_Shear.defaultNewShearIsTrue;
		final double x = Specify_Shear.defaultShearX, y = Specify_Shear.defaultShearY, spacing = Specify_Shear.defaultPlaneSpacing;
		final double step = Specify_Shear.defaultStageStep, angle = Specify_Shear.defaultScanAngle;

		try
		{
			// pixels per plane, the same for all selected views
			Specify_Shear.Specification s = queryByMacro( "define_shear_as=[Shear in pixels per plane] shear_x=3.4 shear_y=-0.5 plane_spacing=0.4", input, views );
			assertNotNull( s );
			assertEquals( new java.util.HashSet<>( Arrays.asList( 0, 1, 2 ) ), s.shear.keySet() );
			for ( int setup = 0; setup < 3; ++setup )
			{
				assertArrayEquals( new double[] { 3.4, -0.5 }, s.shear.get( setup ), 0 );
				assertEquals( 0.4, s.planeSpacing.get( setup ), 0 );
			}
			assertFalse( s.dropExistingContent );

			// only the selected views
			s = queryByMacro( "define_shear_as=[Shear in pixels per plane] shear_x=3.4 shear_y=0 plane_spacing=0", input, Arrays.asList( new ViewId( 0, 1 ), new ViewId( 1, 1 ) ) );
			assertNotNull( s );
			assertEquals( Collections.singleton( 1 ), s.shear.keySet() );
			assertTrue( s.planeSpacing.isEmpty() );

			// per angle: the dataset of the tests, one view unsheared
			s = queryByMacro( "define_shear_as=[Shear in pixels per plane] enter_shear_per_angle"
					+ " shear_x_angle_angle0=3.4 shear_y_angle_angle0=0 plane_spacing_angle_angle0=0.4"
					+ " shear_x_angle_angle1=-2.3 shear_y_angle_angle1=1.6 plane_spacing_angle_angle1=0"
					+ " shear_x_angle_angle2=0 shear_y_angle_angle2=0 plane_spacing_angle_angle2=0", input, views );
			assertNotNull( s );
			assertEquals( new java.util.HashSet<>( Arrays.asList( 0, 1 ) ), s.shear.keySet() );
			assertArrayEquals( new double[] { 3.4, 0 }, s.shear.get( 0 ), 0 );
			assertArrayEquals( new double[] { -2.3, 1.6 }, s.shear.get( 1 ), 0 );
			assertEquals( Collections.singleton( 0 ), s.planeSpacing.keySet() );

			// what was asked for is what the test dataset is made of
			final SpimData2 sheared = Specify_Shear.specify( input, views, s );
			assertNotNull( sheared );
			assertSheared( sheared, input, ONE_LEVEL );

			// stage step and angle: the shear follows from the pixel size of every view, the plane spacing is the same
			s = queryByMacro( "define_shear_as=[Stage step and angle] stage_step=1 scan_angle=30 shear_along=x", input, views );
			assertNotNull( s );
			assertEquals( 0.5 / 0.1, s.shear.get( 0 )[ 0 ], 1e-9 );
			assertEquals( 0.5 / 0.2, s.shear.get( 1 )[ 0 ], 1e-9 );
			assertEquals( 0, s.shear.get( 2 )[ 1 ], 0 );
			assertEquals( Math.cos( Math.toRadians( 30 ) ), s.planeSpacing.get( 2 ), 1e-9 );

			// a shear of 0: nothing is specified
			assertNull( queryByMacro( "define_shear_as=[Shear in pixels per plane] shear_x=0 shear_y=0 plane_spacing=0", input, views ) );

			// views with content of their unsheared images: only with the key
			TestShearResave.addInterestPoints( input, new ViewId( 0, 0 ), "beads", 20 );

			assertNull( queryByMacro( "define_shear_as=[Shear in pixels per plane] shear_x=3.4 shear_y=0 plane_spacing=0", input, views ) );

			s = queryByMacro( "define_shear_as=[Shear in pixels per plane] shear_x=3.4 shear_y=0 plane_spacing=0 drop_existing_content", input, views );
			assertNotNull( s );
			assertTrue( s.dropExistingContent );

			// views that are sheared already: the new shear, and whether it corrects the calibration
			s = queryByMacro( "define_shear_as=[Shear in pixels per plane] shear_x=-3.4 shear_y=0 plane_spacing=0 new_shear_corrects_the_calibration", sheared, Arrays.asList( new ViewId( 0, 0 ) ) );
			assertNotNull( s );
			assertTrue( s.newShearIsTrue );
			assertArrayEquals( new double[] { -3.4, 0 }, s.shear.get( 0 ), 0 );
			assertEquals( Collections.singleton( 0 ), Specify_Shear.plan( sheared, Arrays.asList( new ViewId( 0, 0 ) ), s ).change.keySet() );

			// ... the shear they have: nothing to do
			assertNull( queryByMacro( "define_shear_as=[Shear in pixels per plane] shear_x=3.4 shear_y=0 plane_spacing=0", sheared, Arrays.asList( new ViewId( 0, 0 ) ) ) );
		}
		finally
		{
			Specify_Shear.defaultMode = mode;
			Specify_Shear.defaultAxis = axis;
			Specify_Shear.defaultPerAngle = perAngle;
			Specify_Shear.defaultNewShearIsTrue = isTrue;
			Specify_Shear.defaultShearX = x;
			Specify_Shear.defaultShearY = y;
			Specify_Shear.defaultPlaneSpacing = spacing;
			Specify_Shear.defaultStageStep = step;
			Specify_Shear.defaultScanAngle = angle;
		}
	}

	/** "Specify Calibration" can rebuild the calibration transformations: of ordinary and of sheared views, the rest of their lists is kept */
	@Test
	public void rebuildCalibrations() throws Exception
	{
		final Path dir = tempDir.resolve( "in" );
		final SpimData2 input = TestShearResave.rawDataset( dir, TestShearResave.SIZES, TestShearResave.VOXELS, TestShearResave.ANGLES, TestShearResave.TIMEPOINTS, TestShearResave.HASH );
		final List< ViewId > views = TestShearResave.allViews( input );

		// what the dataset has is what would be built: nothing changes
		assertEquals( 0, Specify_Calibration.rebuildCalibrations( input ) );

		// a new voxel size for view setup 2 that is also the new smallest one: all calibrations follow
		final double[] voxel = new double[] { 0.05, 0.2, 0.6 };
		final List< ViewId > two = Arrays.asList( new ViewId( 0, 2 ), new ViewId( 1, 2 ) );

		Specify_Calibration.applyCal( new Specify_Calibration.Cal( voxel, TestShearResave.UNIT ), ( SpimData ) input, two );
		assertArrayEquals( voxel, input.getSequenceDescription().getViewSetups().get( 2 ).getVoxelSize().dimensionsAsDoubleArray(), 0 );

		// (the voxel size alone changes no transformation)
		assertEquals( TestShearResave.VOXELS[ 2 ][ 2 ] / 0.1, input.getViewRegistrations().getViewRegistration( new ViewId( 0, 2 ) ).getTransformList().get( 1 ).asAffine3D().get( 2, 2 ), 1e-9 );

		assertEquals( views.size(), Specify_Calibration.rebuildCalibrations( input ) );

		for ( final ViewId view : views )
		{
			final ViewSetup setup = input.getSequenceDescription().getViewSetups().get( view.getViewSetupId() );
			final ViewRegistration r = input.getViewRegistrations().getViewRegistration( view );

			// the calibration is the oldest transformation; the translation in front of it is what it was
			assertEquals( 2, r.getTransformList().size() );
			assertEquals( ViewCalibration.NAME, r.getTransformList().get( 1 ).getName() );
			assertEquals( "Translation", r.getTransformList().get( 0 ).getName() );

			for ( int d = 0; d < 3; ++d )
			{
				assertEquals( setup.getVoxelSize().dimension( d ) / 0.05, r.getTransformList().get( 1 ).asAffine3D().get( d, d ), 1e-9 );
				assertEquals( TestShearResave.translation( view.getViewSetupId() )[ d ], r.getTransformList().get( 0 ).asAffine3D().get( d, 3 ), 1e-9 );
			}
		}

		assertEquals( 0, Specify_Calibration.rebuildCalibrations( input ) );

		// sheared views: the calibration is rebuilt with their leftover shear
		final SpimData2 sheared = Specify_Shear.specify( input, views, specification() );
		assertNotNull( sheared );
		assertEquals( 0, Specify_Calibration.rebuildCalibrations( sheared ) );

		final List< ViewId > zero = Arrays.asList( new ViewId( 0, 0 ), new ViewId( 1, 0 ) );
		final double[] voxel0 = new double[] { 0.1, 0.2, 0.7 };

		Specify_Calibration.applyCal( new Specify_Calibration.Cal( voxel0, TestShearResave.UNIT ), ( SpimData ) sheared, zero );
		assertEquals( 2, Specify_Calibration.rebuildCalibrations( sheared ) );

		final ViewSetup setup0 = sheared.getSequenceDescription().getViewSetups().get( 0 );
		final double[] expected = ViewCalibration.matrix( setup0, setup0.getVoxelSize(), 0.05 ).getRowPackedCopy();
		final List< mpicbg.spim.data.registration.ViewTransform > list = sheared.getViewRegistrations().getViewRegistration( new ViewId( 1, 0 ) ).getTransformList();

		assertArrayEquals( expected, list.get( list.size() - 1 ).asAffine3D().getRowPackedCopy(), 1e-12 );

		// (it has the leftover shear of 3.4 - 3 = 0.4 px per plane, scaled like x)
		assertEquals( 0.4 * ( 0.1 / 0.05 ), expected[ 2 ], 1e-9 );
	}
}
