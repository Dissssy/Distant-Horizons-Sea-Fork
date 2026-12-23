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

package com.seibel.distanthorizons.api.interfaces.config.both;

import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfigGroup;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfigValue;

/**
 * Distant Horizons' LOD building configuration. <br><br>
 * 
 * These settings are read wherever LODs are built, 
 * so they apply on both the server and the client.
 *
 * @since API 7.4.0
 */
public interface IDhApiLodBuildingConfig extends IDhApiConfigGroup
{
	/**
	 * If true water is left out of LOD data when it is built,
	 * before it is saved or sent to clients.
	 * Water blocks become air, waterlogged blocks lose their water,
	 * and blocks that are always wet (kelp, seagrass, bubble columns) become air. <br><br>
	 * 
	 * Only affects LOD data built after it is set.
	 */
	IDhApiConfigValue<Boolean> excludeWater();
	
	/** When {@link #excludeWater()} is true, only water at or below this block Y is left out. */
	IDhApiConfigValue<Integer> excludeWaterMaxY();
	
}
