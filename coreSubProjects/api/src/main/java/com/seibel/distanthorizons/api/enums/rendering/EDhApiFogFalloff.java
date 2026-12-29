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
 * LINEAR,				<br>
 * EXPONENTIAL, 		<br>
 * EXPONENTIAL_SQUARED, 	<br>
 * SMOOTHSTEP 			<br>
 *
 * @author Leetom
 * @version 2024-11-09
 * @since API 2.0.0
 */
public enum EDhApiFogFalloff
{
	LINEAR(0),
	EXPONENTIAL(1),
	EXPONENTIAL_SQUARED(2),
	/** 
	 * Like {@link #LINEAR} but eased at both ends (t * t * (3 - 2 * t)), ignores 'density'.
	 * This is the curve vanilla Minecraft (1.20.2+) and Sodium use for terrain fog. 
	 * @since API 7.4.0
	 */
	SMOOTHSTEP(3);
	
	
	/** 
	 * Stable version of {@link EDhApiFogFalloff#ordinal()} 
	 * @since API 4.0.0
	 */
	public final int value;
	
	EDhApiFogFalloff(int value) { this.value = value; }
	
}
