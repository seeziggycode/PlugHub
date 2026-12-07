package com.plughub.core.driver

import com.plughub.core.model.Brand
import com.plughub.core.protocol.demo.DemoDriver
import com.plughub.core.protocol.esphome.EspHomeDriver
import com.plughub.core.protocol.generic.GenericHttpDriver
import com.plughub.core.protocol.kasa.KasaDriver
import com.plughub.core.protocol.matter.MatterDetector
import com.plughub.core.protocol.shelly.ShellyDriver
import com.plughub.core.protocol.sonoff.SonoffDriver
import com.plughub.core.protocol.tasmota.TasmotaDriver
import com.plughub.core.protocol.tuya.TuyaDriver
import com.plughub.core.protocol.wemo.WemoDriver
import com.plughub.core.util.ProtocolLog

/** All drivers, looked up by brand. */
class DriverRegistry(val drivers: List<PlugDriver>) {
    private val byBrand: Map<Brand, PlugDriver> = drivers.flatMap { d -> d.brands.map { it to d } }.toMap()

    fun forBrand(brand: Brand): PlugDriver? = byBrand[brand]

    /** Drivers that take part in real network discovery (not demo). */
    val networkDrivers: List<PlugDriver> get() = drivers.filter { Brand.DEMO !in it.brands }

    companion object {
        fun default(log: ProtocolLog): DriverRegistry = DriverRegistry(
            listOf(
                TuyaDriver(log), KasaDriver(log), ShellyDriver(log), TasmotaDriver(log), EspHomeDriver(log),
                SonoffDriver(log), WemoDriver(log), GenericHttpDriver(log), MatterDetector(), DemoDriver(log),
            ),
        )
    }
}
