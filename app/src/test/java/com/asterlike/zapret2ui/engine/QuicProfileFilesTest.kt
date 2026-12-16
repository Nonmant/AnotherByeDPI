package com.asterlike.zapret2ui.engine

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class QuicProfileFilesTest {
    @Test fun bundledProfileIsRecreatedAndKeepsTheWorkingUdpAndTcpGroups() {
        val directory = Files.createTempDirectory("quic-profile-test").toFile()
        try {
            fun command() = QuicProfileFiles.command(43210, directory) { File("src/main/assets/$it").readBytes() }
            val first = command()
            assertEquals(1250, File(directory, "google2.bin").length().toInt())
            assertEquals(1200, File(directory, "google3.bin").length().toInt())
            File(directory, "google2.bin").delete()
            assertEquals(first, command())
            val groups = first.joinToString(" ").split("--auto none")
            assertEquals(2, groups.size)
            assertTrue("--proto udp --pf 443 --udp-fake 4 --ttl 64" in groups[0])
            assertTrue("--udp-fake-tail" in groups[0])
            assertTrue(groups[0].endsWith("--udp-pad 32 "))
            assertEquals(" --proto tls,http --oob 1 --tlsrec -5+se --ttl 64", groups[1])
            assertThrows(IllegalStateException::class.java) {
                QuicProfileFiles.command(43210, directory) { ByteArray(1250) }
            }
        } finally { directory.deleteRecursively() }
    }
}
