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
package net.preibisch.mvrecon.fiji.datasetmanager.grid;

import java.awt.Choice;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.swing.ImageIcon;
import javax.swing.JLabel;

import org.apache.commons.math3.primes.Primes;

import fiji.util.gui.GenericDialogPlus;
import mpicbg.spim.data.generic.AbstractSpimData;
import mpicbg.spim.data.generic.sequence.BasicViewDescription;
import mpicbg.spim.data.generic.sequence.BasicViewSetup;
import mpicbg.spim.data.registration.ViewRegistration;
import mpicbg.spim.data.registration.ViewTransform;
import mpicbg.spim.data.registration.ViewTransformAffine;
import mpicbg.spim.data.sequence.Angle;
import mpicbg.spim.data.sequence.TimePoint;
import mpicbg.spim.data.sequence.ViewId;
import net.imglib2.Dimensions;
import net.imglib2.realtransform.AffineGet;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.realtransform.Translation3D;
import net.imglib2.util.Pair;
import net.imglib2.util.ValuePair;
import net.preibisch.legacy.io.IOFunctions;
import net.preibisch.mvrecon.fiji.plugin.util.PluginHelper;
import net.preibisch.mvrecon.fiji.spimdata.ViewExtent;
import net.preibisch.mvrecon.fiji.spimdata.shear.Shear;
import net.preibisch.mvrecon.process.interestpointregistration.pairwise.constellation.grouping.Group;


public class RegularTranformHelpers
{

	public static int lastPresetIndex = 0;

	final public static String[] presetNames = 
			new String[]{ 	"Right & Down             ", "Left & Down", "Right & Up", "Left & Up" ,
							"Down & Right             ", "Down & Left", "Up & Right", "Up & Left" ,
							"Snake: Right & Down      ", "Snake: Left & Down", "Snake: Right & Up", "Snake: Left & Up",
							"Snake: Down & Right      ", "Snake: Down & Left", "Snake: Up & Right", "Snake: Up & Left" };

	final public static List<URL> imageFiles = new ArrayList<>();
	static {
		// zig-zag row-first
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/row1.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/row2.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/row3.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/row4.png" ));
		// zig-zag column-first
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/column1.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/column2.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/column3.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/column4.png" ));
		// snake row-first
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/snake1.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/snake3.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/snake5.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/snake7.png" ));
		// snake column-first
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/snake2.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/snake4.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/snake6.png" ));
		imageFiles.add(RegularTranformHelpers.class.getResource( "/images/snake8.png" ));
	}

	final public static ImageIcon[] images = new ImageIcon[ presetNames.length ];
	static{
		for (int i = 0; i < images.length; i++) {
			images[ i ] = GenericDialogPlus.createImageIcon(imageFiles.get(i) );
		}
	}

	public static class GridPreset
	{
		public boolean[] alternating;
		public boolean[] increasing;
		public String dimensionOrder;
		
		public GridPreset(boolean[] alternating, boolean[] increasing, String dimensionOrder)
		{
			this.alternating = alternating;
			this.increasing = increasing;
			this.dimensionOrder = dimensionOrder;
		}
		
	}

	public static final List<GridPreset> presets = new ArrayList<>();
	static
	{
		presets.add( new GridPreset( new boolean[] {false, false, false}, new boolean[] {true, true, true} , "x,y,z" ) );
		presets.add( new GridPreset( new boolean[] {false, false, false}, new boolean[] {false, true, true} , "x,y,z" ) );
		presets.add( new GridPreset( new boolean[] {false, false, false}, new boolean[] {true, false, true} , "x,y,z" ) );
		presets.add( new GridPreset( new boolean[] {false, false, false}, new boolean[] {false, false, true} , "x,y,z" ) );
		
		presets.add( new GridPreset( new boolean[] {false, false, false}, new boolean[] {true, true, true} , "y,x,z" ) );
		presets.add( new GridPreset( new boolean[] {false, false, false}, new boolean[] {false, true, true} , "y,x,z" ) );
		presets.add( new GridPreset( new boolean[] {false, false, false}, new boolean[] {true, false, true} , "y,x,z" ) );
		presets.add( new GridPreset( new boolean[] {false, false, false}, new boolean[] {false, false, true} , "y,x,z" ) );

		presets.add( new GridPreset( new boolean[] {true, false, false}, new boolean[] {true, true, true} , "x,y,z" ) );
		presets.add( new GridPreset( new boolean[] {true, false, false}, new boolean[] {false, true, true} , "x,y,z" ) );
		presets.add( new GridPreset( new boolean[] {true, false, false}, new boolean[] {true, false, true} , "x,y,z" ) );
		presets.add( new GridPreset( new boolean[] {true, false, false}, new boolean[] {false, false, true} , "x,y,z" ) );

		presets.add( new GridPreset( new boolean[] {false, true, false}, new boolean[] {true, true, true} , "y,x,z" ) );
		presets.add( new GridPreset( new boolean[] {false, true, false}, new boolean[] {false, true, true} , "y,x,z" ) );
		presets.add( new GridPreset( new boolean[] {false, true, false}, new boolean[] {true, false, true} , "y,x,z" ) );
		presets.add( new GridPreset( new boolean[] {false, true, false}, new boolean[] {false, false, true} , "y,x,z" ) );
	}

	

	public static class RegularTranslationParameters
	{
		public int nDimensions;
		public int[] nSteps;
		public double[] overlaps;
		public int[] dimensionOrder;
		public boolean[] alternating;
		public boolean[] increasing;
		public boolean keepRotation;
	}

	/*
	 * get dimension order array from string containing x,y and z separated by commas
	 * returns null for malformed strings
	 */
	public static int[] getDimensionOrder(String s)
	{
		List<String> splitted = Arrays.asList( s.split( "," ) );

		for (int i = 0; i < splitted.size(); ++i)
			splitted.set( i, splitted.get( i ).replaceAll( "\\s+", "" ).toUpperCase() );

		if ((splitted.size() < 2) || (splitted.size() > 3))
			return null;

		Set<String> splittedSet = new HashSet<>(splitted);
		splittedSet.add( "Z" );

		//System.out.println( splittedSet );
		if (!(splittedSet.size() == 3 ) || !splittedSet.contains( "X" ) || !splittedSet.contains( "Y" ) || !splittedSet.contains( "Z" ))
			return null;

		int res[] = new int[3];
		res[0] = (int)(char)splitted.get( 0 ).charAt( 0 ) - 88;
		res[1] = (int)(char)splitted.get( 1 ).charAt( 0 ) - 88;
		res[2] = splitted.size() == 3 ? (int)(char)splitted.get( 2 ).charAt( 0 ) - 88 : 2;

		return res;
	}
	
	public static List< Translation3D > generateRegularGrid(RegularTranslationParameters params, Dimensions dims)
	{
		
		final ArrayList< Translation3D > transforms = new ArrayList<>();
		int nTiles = prod(params.nSteps);

		// we have 0 tiles, return empty list
		if (nTiles < 1)
			return transforms;


		for (int i = 0; i < nTiles; ++i)
			transforms.add(new Translation3D());

		int modulo = 1;
		for (int i = 0; i < params.nDimensions; ++i)
		{
			int d = params.dimensionOrder[i];
			double moveSize = (1.0 - params.overlaps[d]) * dims.dimension( d );			

			moveD(transforms, d, moveSize, modulo, params.nSteps[d], params.alternating[d], params.increasing[d]);
			modulo *= params.nSteps[d];
			
		}

		if (params.keepRotation)
		{
			final ArrayList< Translation3D > transformsCentered = new ArrayList<>();
			final Translation3D centerTranslation = getCenterTranslation( transforms, dims );
			for (final Translation3D t : transforms)
			{
				transformsCentered.add( t.preConcatenate( centerTranslation ).copy() );
			}
			return transformsCentered;
		}

		return transforms;
	}

	private static Translation3D getCenterTranslation(Collection<Translation3D> translations, Dimensions size)
	{
		final int n = translations.iterator().next().numDimensions();
		double[] centerTranslation = new double[n];
		int count = 0;
		for (final Translation3D t : translations)
		{
			for (int d = 0; d<n; d++)
				centerTranslation[d] += t.getTranslation( d );
			count++;
		}
		for (int d = 0; d<n; d++)
		{
			centerTranslation[d] /= count;
			centerTranslation[d] += size.dimension( d ) / 2;
			centerTranslation[d] *= -1;
		}
		return new Translation3D( centerTranslation );
		
	}
	
	private static void moveD(	List< Translation3D > transforms, 
								int d,
								double moveSize,
								int modulo,
								int steps, 
								boolean alternate, 
								boolean increasing)
	{
		for (int i = 0; i < transforms.size(); ++i)
		{
			int stepNo = i / (modulo * steps) ;
			int inStep = alternate && stepNo % 2 != 0 ? steps - 1 - i / modulo % steps: i / modulo % steps;
			transforms.get( i ).set( (increasing ? 1.0 : -1.0) * inStep * moveSize, d );			
		}
		
	}

	private static int prod(int ... v)
	{
		int res = 1;
		for (int i = 0; i < v.length; ++i)
			res *= v[i];
		return res;
	}

	public static <AS extends AbstractSpimData<?> > void applyToSpimData(
			AS data,
			List<? extends Group< ? extends BasicViewDescription< ? > > > viewDescriptions,
			RegularTranslationParameters params,
			boolean applyToAllTimePoints)
	{
		if (!applyToAllTimePoints)
			applyToSpimDataSingleTP( data, viewDescriptions, params, viewDescriptions.get( 0 ).iterator().next().getTimePoint() );
		else
		{
			for (TimePoint tp : data.getSequenceDescription().getTimePoints().getTimePointsOrdered())
				applyToSpimDataSingleTP( data, viewDescriptions, params, tp );
		}
	}

	public static Pair<Double, Integer> getRoatationFromMetadata(Angle a)
	{
		if (!isUnitVector( a.getRotationAxis() ))
			return null;

		final Double rotRadians = a.getRotationAngleDegrees() / 180 * Math.PI;
		final Integer axis = getRotationAxisFromUnitVector( a.getRotationAxis() );
		return new ValuePair< Double, Integer >( rotRadians, axis );
	}

	private static boolean isUnitVector(double[] vec)
	{
		if (vec == null)
			return false;
		int num1s = 0;
		int num0s = 0;
		for (int d = 0; d<vec.length; d++)
		{
			if (Math.abs( vec[d] - 1.0 ) < 1E6 )
				num1s += 1;
			if (Math.abs( vec[d] ) < 1E6)
				num0s += 1;
		}
		return (num0s == vec.length - 1) && (num1s == 1);
	}

	private static int getRotationAxisFromUnitVector(double[] axis)
	{
		for (int d = 0; d<axis.length; d++)
			if (Math.abs( axis[d] - 1.0 ) < 1E6 )
				return d;
		return -1;
	}

	/**
	 * The size of a view that a regular grid is spaced by ({@link #generateRegularGrid}): the size of its extent
	 * ({@link ViewExtent}), i.e. the image size, and for a sheared view the size of the raw stack, never that of its
	 * canvas (a tile of a stage scan is as wide as its raw stack).
	 *
	 * @param setup - the view setup
	 * @return the size of the view for the grid
	 */
	public static Dimensions gridSize( final BasicViewSetup setup )
	{
		return Shear.isSheared( setup ) ? ViewExtent.size( setup ) : setup.getSize();
	}

	/**
	 * The translation that puts a view at its position in a regular grid, to be pre-concatenated to the view's
	 * calibration: the shift in pixels, brought into the coordinates behind the calibration.
	 *
	 * <p>
	 * For an ordinary view the shift is multiplied by the diagonal of the calibration. The calibration of a sheared view
	 * also carries the leftover shear, so there the whole matrix is applied to the shift (which differs from the
	 * diagonal for a shift in z only): the origin of the raw stack ends up at {@code calibration * shift}. A centered
	 * grid ({@code keepRotation}) was centered with half the size of the raw stack; for a sheared view the shift is
	 * corrected so that it is the centre of the footprint, where the integer shear puts the centre of the raw stack,
	 * that the grid is centered on.
	 * </p>
	 *
	 * @param gridPosition - the position of the view in the grid in pixels ({@link #generateRegularGrid} for {@link #gridSize})
	 * @param calibration - the "calibration" of the view (the last entry of its transform list)
	 * @param setup - the view setup
	 * @param centered - whether the grid was centered ({@code params.keepRotation})
	 * @return the translation in the coordinates behind the calibration
	 */
	public static AffineTransform3D gridTranslation( final Translation3D gridPosition, final AffineGet calibration, final BasicViewSetup setup, final boolean centered )
	{
		// get translation and multiply shift with calibration
		AffineTransform3D translation = new AffineTransform3D();
		translation.set( gridPosition.copy().getRowPackedCopy());

		if ( !Shear.isSheared( setup ) )
		{
			translation.set( translation.get( 0, 3 ) * calibration.get( 0, 0 ), 0, 3 );
			translation.set( translation.get( 1, 3 ) * calibration.get( 1, 1 ), 1, 3 );
			translation.set( translation.get( 2, 3 ) * calibration.get( 2, 2 ), 2, 3 );
		}
		else
		{
			final double[] shift = new double[] { translation.get( 0, 3 ), translation.get( 1, 3 ), translation.get( 2, 3 ) };

			if ( centered )
			{
				// the grid was centered with half the size of the raw stack (getCenterTranslation),
				// the integer shear puts that centre elsewhere relative to the origin of the raw stack
				final ViewExtent extent = ViewExtent.of( setup );
				final AffineTransform3D boxToView = extent.boxToView();
				final double[] half = new double[ 3 ], center = new double[ 3 ], origin = new double[ 3 ];

				for ( int d = 0; d < 3; ++d )
					half[ d ] = extent.size().dimension( d ) / 2;

				boxToView.apply( half, center );
				boxToView.apply( new double[ 3 ], origin );

				for ( int d = 0; d < 3; ++d )
					shift[ d ] -= ( center[ d ] - origin[ d ] ) - half[ d ];
			}

			// the whole matrix: the calibration of a sheared view carries the leftover shear
			for ( int d = 0; d < 3; ++d )
				translation.set( calibration.get( d, 0 ) * shift[ 0 ] + calibration.get( d, 1 ) * shift[ 1 ] + calibration.get( d, 2 ) * shift[ 2 ], d, 3 );
		}

		return translation;
	}

	private static <AS extends AbstractSpimData<?> > void applyToSpimDataSingleTP(
			AS data,
			List< ? extends Group< ? extends BasicViewDescription< ? > > > viewDescriptions,
			RegularTranslationParameters params,
			TimePoint tp)
	{
		Dimensions size = gridSize( data.getSequenceDescription().getViewDescriptions()
				.get( viewDescriptions.get( 0 ).iterator().next() ).getViewSetup() );
		List< Translation3D > generateRegularGrid = RegularTranformHelpers.generateRegularGrid( params, size );

		int i = 0;
		for (Group<? extends BasicViewDescription< ? >> lvd : viewDescriptions)
		{
			for (BasicViewDescription< ? > vd : lvd)
			{
				// only do for present Views
				if (data.getSequenceDescription().getViewDescriptions().get( new ViewId( tp.getId(), vd.getViewSetupId() ) ).isPresent())
				{
					ViewRegistration vr = data.getViewRegistrations().getViewRegistration( tp.getId(), vd.getViewSetupId() );
					ViewTransform calibration = vr.getTransformList().get( vr.getTransformList().size() - 1 );
					vr.getTransformList().clear();
					vr.getTransformList().add( calibration );
					vr.updateModel();

					// get translation and multiply shift with calibration
					AffineTransform3D translation = gridTranslation( generateRegularGrid.get( i ), calibration.asAffine3D(), vd.getViewSetup(), params.keepRotation );
					vr.preconcatenateTransform( new ViewTransformAffine( "Translation to Regular Grid", translation ));

					if (params.keepRotation)
					{
						AffineTransform3D rotation = new AffineTransform3D();
						Pair< Double, Integer > rotAngleAndAxis = getRoatationFromMetadata( vd.getViewSetup().getAttribute( Angle.class ) );
						if (rotAngleAndAxis != null)
						{
							rotation.rotate( rotAngleAndAxis.getB(), rotAngleAndAxis.getA() );
							vr.preconcatenateTransform( new ViewTransformAffine( "Rotation from Metadata", rotation.copy() ));
						}
					}
					vr.updateModel();

					//System.out.println(translation);
				}
			}

			// break if we do not have any more transforms to apply
			// the remaining views will be left as-is
			if(++i >= generateRegularGrid.size())
				break;
		}

	}

	public static RegularTranslationParameters queryParameters(String dialogTitle, int nTiles)
	{
		final GenericDialogPlus gd = new GenericDialogPlus( dialogTitle );
		gd.addChoice( "Grid_type", presetNames, presetNames[lastPresetIndex] );

		if (!PluginHelper.isHeadless())
		{
			try
			{
				final ImageIcon display = new ImageIcon( images[ lastPresetIndex ].getImage() );//.getScaledInstance( 200, 200, Image.SCALE_SMOOTH ) );
				final JLabel label = gd.addImage( display );

				( (Choice) gd.getChoices().get( 0 )).addItemListener( e -> {
					int selected = ( (Choice) gd.getChoices().get( 0 )).getSelectedIndex();
					display.setImage( images[ selected ].getImage() ); //.getScaledInstance( 200, 200, Image.SCALE_SMOOTH ) );
					label.update( label.getGraphics() );
				});
			}
			catch ( Exception e )
			{
				IOFunctions.println( "Warning: cannot load iteration order images.");
			}
		}

		gd.addNumericField( "Tiles_X", suggestTiles( nTiles ).getA(), 0 );
		gd.addNumericField( "Tiles_Y", suggestTiles( nTiles ).getB(), 0 );
		gd.addNumericField( "Tiles_Z", 1, 0 );

		gd.addNumericField( "Overlap_X_(%)", 10, 0 );
		gd.addNumericField( "Overlap_Y_(%)", 10, 0 );
		gd.addNumericField( "Overlap_Z_(%)", 10, 0 );

		gd.addCheckbox( "Keep_Metadata_Rotation", true );

		gd.showDialog();
		if( gd.wasCanceled())
			return null;

		final RegularTranslationParameters res = new RegularTranslationParameters();
		res.nDimensions = 3;

		// get grid preset
		lastPresetIndex = gd.getNextChoiceIndex();
		GridPreset preset = presets.get( lastPresetIndex );
		res.alternating = preset.alternating.clone();
		res.increasing = preset.increasing.clone();
		res.dimensionOrder = getDimensionOrder( preset.dimensionOrder );

		// get nTiles
		int tilesX = (int) gd.getNextNumber();
		int tilesY = (int) gd.getNextNumber();
		int tilesZ = (int) gd.getNextNumber();
		res.nSteps = new int[] {tilesX, tilesY, tilesZ};

		// get overlap
		double overlapX = gd.getNextNumber() / 100.0;
		double overlapY = gd.getNextNumber() / 100.0;
		double overlapZ = gd.getNextNumber() / 100.0;
		res.overlaps = new double[] {overlapX, overlapY, overlapZ};

		// get keepRotation
		boolean rotate = gd.getNextBoolean();
		res.keepRotation = rotate;

		return res;
	}

	public static Pair<Integer, Integer> suggestTiles(int numTiles){
		if (numTiles <= 2)
			return new ValuePair< Integer, Integer >( numTiles, 1 );
		// go to next non-prime
		while (Primes.isPrime( numTiles ))
			numTiles++;
		List< Integer > factors = Primes.primeFactors( numTiles );
		while (factors.size() > 2)
		{
			factors.set( 0, factors.get( 0 ) * factors.get( 2 ));
			factors.remove( 2 );
			if (factors.size() == 2)
				break;
			factors.set( 1, factors.get( 1 ) * factors.get( 2 ));
			factors.remove( 2 );
		}
		return new ValuePair< Integer, Integer >( factors.get( 0 ), factors.get( 1 ) );
	}


	public static void main(String[] args)
	{
		/*
		RegularTranslationParameters params = new RegularTranslationParameters();
		params.nDimensions = 3;
		params.alternating = new boolean[] {true, true, true};
		params.dimensionOrder = new int[] {0, 1, 2};
		params.increasing = new boolean[] {true, true, true};
		params.overlaps = new double[] {0.0, 0.0, 0.2};
		params.nSteps = new int[] {2, 2, 1};
		params.keepRotation = true;
		
		Dimensions dims = new FinalInterval( new long[] {100, 100, 100} );
		
		List< Translation3D > res = generateRegularGrid( params, dims );
		res.forEach( t -> {System.out.println( Util.printCoordinates( t.getTranslationCopy() ) );} );
		*/
		queryParameters( "Tiling Parameters", 8 );
		
	}
	

}
