/*
 *    This file is part of the Distant Horizons mod
 *    licensed under the GNU LGPL v3 License.
 *
 *    Copyright (C) 2020 James Seibel
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 *
 *    You should have received a copy of the GNU Lesser General Public License
 *    along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.seibel.distanthorizons.api.enums.rendering;

/**
 * How far fog measures the distance from the camera. <br><br>
 * 
 * HORIZONTAL, <br>
 * SPHERE, <br>
 * VANILLA_CYLINDER <br>
 *
 * @since API 7.4.0
 */
public enum EDhApiFogDistanceShape
{
	/** horizontal distance only, height is ignored */
	HORIZONTAL(0),
	/** straight line distance */
	SPHERE(1),
	/** 
	 * The larger of the horizontal distance and the vertical distance,
	 * which is how vanilla Minecraft (1.20.2+) and Sodium fog terrain. 
	 */
	VANILLA_CYLINDER(2);
	
	
	/** Stable version of {@link EDhApiFogDistanceShape#ordinal()} */
	public final int value;
	
	EDhApiFogDistanceShape(int value) { this.value = value; }
	
}
