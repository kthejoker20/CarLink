package com.carlink.core.connection.aa

import com.andrerinas.openheadunit.aap.protocol.proto.Sensors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AaCarSensorsTest {
    @Test fun parsesTheStereosText() {
        assertEquals(5_000, AaCarSensors.parseMilliC("41℉"))
        assertEquals(-20_556, AaCarSensors.parseMilliC("-5℉"))
        assertEquals(-3_000, AaCarSensors.parseMilliC("-3℃"))
        assertEquals(21_500, AaCarSensors.parseMilliC("21.5 °C"))
        assertEquals(5_000, AaCarSensors.parseMilliC("41ºF"))
        assertEquals(5_000, AaCarSensors.parseMilliC("5"))
    }

    @Test fun ignoresEmptyAndNonsense() {
        assertNull(AaCarSensors.parseMilliC(null))
        assertNull(AaCarSensors.parseMilliC(""))
        assertNull(AaCarSensors.parseMilliC("--"))
        assertNull(AaCarSensors.parseMilliC("255℃"))
    }

    @Test fun batchIsOneEnvironmentReading() {
        val batch = Sensors.SensorBatch.parseFrom(AaCarSensors.batch(-3_000))
        assertEquals(1, batch.enviormentDataCount)
        assertEquals(-3_000, batch.getEnviormentData(0).temperatureE3)
    }
}
