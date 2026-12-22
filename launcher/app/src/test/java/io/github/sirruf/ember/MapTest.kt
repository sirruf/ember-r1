package io.github.sirruf.ember

import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.map.Merc
import io.github.sirruf.ember.map.Mvt
import io.github.sirruf.ember.ui.MapPin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapTest {
    /** A real OpenMapTiles tile slimmed by the server (server/tests/data, © OpenStreetMap contributors). */
    private val tile = Mvt.decode(javaClass.getResource("/tile_14_8700_5450.mvt")!!.readBytes())

    @Test fun decodesTheLayersTheMapDraws() {
        val layers = tile.features.map { it.layer }.toSet()
        assertTrue(layers.toString(), layers.containsAll(listOf("transportation", "water", "place")))
        assertEquals(4096, tile.extent)
        val roads = tile.layer("transportation").filter { it.type == 2 }
        assertTrue(roads.isNotEmpty() && roads.all { f -> f.parts.all { it.size >= 4 && it.size % 2 == 0 } })
        assertTrue(roads.any { it.cls.isNotEmpty() })
        // Coordinates stay near the tile (the buffer reaches a little past its edge).
        assertTrue(tile.features.flatMap { f -> f.parts.flatMap { it.toList() } }.all { it in -4096f..8192f })
        assertTrue(tile.layer("place").any { it.name != null })
    }

    @Test fun polygonsCloseTheirRings() {
        val water = tile.layer("water").filter { it.type == 3 }.flatMap { it.parts }
        assertTrue(water.isNotEmpty())
        water.forEach { r -> assertEquals(r[0], r[r.size - 2], 0f); assertEquals(r[1], r[r.size - 1], 0f) }
    }

    @Test fun mercatorRoundTrip() {
        val z = 14.0
        val x = Merc.x(37.6173, z); val y = Merc.y(55.7558, z)
        assertEquals(37.6173, Merc.lon(x, z), 1e-9)
        assertEquals(55.7558, Merc.lat(y, z), 1e-9)
        assertEquals(9904, (x / 256).toInt()); assertEquals(5121, (y / 256).toInt())
    }

    @Test fun assistantOpensTheMapOnAPoint() {
        val s = reduce(UiState(), UiEvent.MapShow(listOf(MapPin(55.75, 37.61, "Аптека")))).first
        assertEquals(Screen.Map, s.screen)
        assertEquals("Аптека", s.mapPins.single().label)
        assertEquals(Screen.Map, reduce(UiState(), UiEvent.OpenApp("map")).first.screen)
    }

    @Test fun routeLineForTheModel() {
        val r = io.github.sirruf.ember.ui.MapRoute(doubleArrayOf(55.0, 37.0, 55.01, 37.0), 1143, 915, "foot", listOf("Начало: Тверская, 100 м", "Прибытие"))
        assertEquals("маршрут на карте: пешком 1.1 км, 16 мин. Шаги: 1) Начало: Тверская, 100 м; 2) Прибытие", io.github.sirruf.ember.tools.AppTools.routeLine(r))
        assertEquals("ПЕШКОМ 1.1 KM · 16 МИН", io.github.sirruf.ember.ui.routeSummary(r))
    }

    @Test fun fitHoldsAllPoints() {
        val pts = listOf(55.75 to 37.60, 55.76 to 37.63)
        val (lat, lon, z) = io.github.sirruf.ember.ui.fitView(pts, 480.0, 640.0, 2f)
        assertEquals(55.755, lat, 0.001); assertEquals(37.615, lon, 0.001)
        val span = Merc.x(37.63, z) - Merc.x(37.60, z)
        assertTrue("span $span at z$z", span in 100.0..360.0)
    }

    @Test fun savedPlaces() {
        val list = listOf(io.github.sirruf.ember.map.Place(3, "Парковка", 55.7558, 37.6173, 0), io.github.sirruf.ember.map.Place(4, "Дом Пети", 55.76, 37.62, 0))
        assertEquals(3, io.github.sirruf.ember.map.Places.pick(list, "3")?.id)
        assertEquals(4, io.github.sirruf.ember.map.Places.pick(list, "дом пети")?.id)
        assertEquals(3, io.github.sirruf.ember.map.Places.pick(list, "парковк")?.id)
        assertEquals(null, io.github.sirruf.ember.map.Places.pick(list, ""))
        val line = io.github.sirruf.ember.tools.AppTools.placeList(list.take(1), 55.7558 to 37.6273, java.time.ZoneOffset.UTC)
        assertEquals("id 3 Парковка — 55.75580, 37.61730, 625 м от тебя, сохранено 01.01 00:00", line)
    }
}
