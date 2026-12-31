package graycolonycraft

import org.bukkit.plugin.PluginDescriptionFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Path
import java.util.jar.JarFile

/** Checks the finished jar, which the other tests never see: they run on the unpacked classes. */
class PluginJarTest {
    private val jar = File(System.getProperty("plugin.jar"))

    @Test
    fun `the plugin description names Paper 26_3 and a main class that is in the jar`() {
        JarFile(jar).use { file ->
            val description = PluginDescriptionFile(file.getInputStream(file.getEntry("plugin.yml")))
            assertEquals("GrayColonyCraft", description.name)
            assertEquals("26.3", description.apiVersion)
            assertTrue(jar.name == "GrayColonyCraft-${description.version}.jar", jar.name)
            assertNotNull(file.getEntry(description.mainClass.replace('.', '/') + ".class"))
        }
    }

    @Test
    fun `every class in the jar is in our own package`() {
        val foreign = JarFile(jar).use { file ->
            file.stream().map { it.name }.filter { it.endsWith(".class") && !it.startsWith("graycolonycraft/") }.toList()
        }
        assertEquals(emptyList<String>(), foreign)
    }

    @Test
    fun `the jar runs on its own Kotlin copy and the driver of the server`(@TempDir folder: Path) {
        // Like a server: Paper's classes are there, a Kotlin runtime is not.
        val serverOnly = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name.startsWith("kotlin.") || name.startsWith("graycolonycraft.")) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        URLClassLoader(arrayOf(jar.toURI().toURL()), serverOnly).use { loader ->
            val command = loader.loadClass("graycolonycraft.command.ColonyCommand")
            command.getConstructor(List::class.java).newInstance(emptyList<Any>())
            // Verifies and links the main class against the jar's own classes.
            Class.forName("graycolonycraft.GrayColonyCraftPlugin", true, loader)
            // The driver comes from the server's side of the class loaders, as on Paper.
            val storage = loader.loadClass("graycolonycraft.storage.SqliteColonyStorage")
                .getConstructor(Path::class.java).newInstance(folder.resolve("colonies.db"))
            (storage as AutoCloseable).use {
                assertEquals(emptyList<Any>(), storage.javaClass.getMethod("loadAll").invoke(storage))
            }
        }
    }
}
