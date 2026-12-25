package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorType
import com.electronwill.nightconfig.toml.TomlParser
import com.google.gson.JsonParser
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TypedPlaceholderMaterializationTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `a typed Redis port becomes an integer and the file browser shows the typed placeholder`() {
        val file = directory.resolve("config.yml")
        val template = """
            Redis:
              host: '{{ env.REDIS_ADDRESS }}'
              port: '{{ env.REDIS_PORT | int }}' # database port
              username: '{{ env.REDIS_USERNAME }}'
              password: '{{ secrets.REDIS_PASSWORD }}'
              pin: '{{ secrets.REDIS_PIN | int }}'
        """.trimIndent()
        file.writeText(template)
        val loader = YamlConfigurationLoader.builder().path(file).build()
        for (port in listOf(6380, 6381)) {
            val variables = mapOf("REDIS_ADDRESS" to "localhost", "REDIS_PORT" to "$port", "REDIS_USERNAME" to "1234")
            materialize(mapOf("REDIS_PASSWORD" to "5678", "REDIS_PIN" to "42"), variables)

            val redis = loader.load().node("Redis")
            assertEquals(port, redis.node("port").raw())
            assertEquals("1234", redis.node("username").raw())
            assertEquals("5678", redis.node("password").raw())
            assertEquals(42, redis.node("pin").raw())
            val restored = SecretFileReconciler.resolve(file, file.readText()).contentWithPlaceholders.orEmpty()
            assertTrue(restored.contains("# database port"))
            val format = ConfiguratorType.YML.format
            assertEquals(format.readValues(template), format.readValues(restored))
        }
    }

    @Test
    fun `int, bool and float work in fields and list entries of every format`() {
        val variables = mapOf("PORT" to "007", "ENABLED" to "TRUE", "CHANCE" to "1e10", "MIN" to "${Long.MIN_VALUE}")
        directory.resolve("config.yml").writeText(
            "port: '{{env.PORT | int}}'\nenabled: '{{env.ENABLED | bool}}'\nchance: '{{env.CHANCE | float}}'\n" +
                "limits: ['{{env.MIN | int}}', '{{env.ENABLED|bool}}']\n",
        )
        directory.resolve("config.json").writeText(
            """{"port": "{{env.PORT | int}}", "enabled": "{{env.ENABLED | bool}}", "chance": "{{env.CHANCE | float}}",""" +
                """ "limits": ["{{env.MIN | int}}", "{{env.ENABLED|bool}}"]}""",
        )
        directory.resolve("config.toml").writeText(
            "port = '{{env.PORT | int}}'\nenabled = '{{env.ENABLED | bool}}'\nchance = '{{env.CHANCE | float}}'\n" +
                "limits = ['{{env.MIN | int}}', '{{env.ENABLED|bool}}']\n",
        )
        val plain = "port={{env.PORT | int}}\nenabled={{env.ENABLED | bool}}\nchance={{env.CHANCE | float}}\n"
        directory.resolve("config.properties").writeText(plain)
        directory.resolve("config.txt").writeText(plain)

        materialize(environmentVariables = variables)

        val yamlText = directory.resolve("config.yml").readText()
        assertTrue(yamlText.contains("chance: 10000000000.0"), yamlText)
        val yaml = YamlConfigurationLoader.builder().buildAndLoadString(yamlText)
        assertEquals(7, yaml.node("port").raw())
        assertEquals(true, yaml.node("enabled").raw())
        assertEquals(1.0E10, yaml.node("chance").raw())
        assertEquals(listOf(Long.MIN_VALUE, true), yaml.node("limits").raw())

        val json = JsonParser.parseString(directory.resolve("config.json").readText()).asJsonObject
        assertEquals(7, json.getAsJsonPrimitive("port").also { assertTrue(it.isNumber) }.asInt)
        assertEquals(true, json.getAsJsonPrimitive("enabled").also { assertTrue(it.isBoolean) }.asBoolean)
        assertEquals(1.0E10, json.getAsJsonPrimitive("chance").also { assertTrue(it.isNumber) }.asDouble)
        val limits = json.getAsJsonArray("limits")
        assertEquals(Long.MIN_VALUE, limits[0].asJsonPrimitive.also { assertTrue(it.isNumber) }.asLong)
        assertTrue(limits[1].asJsonPrimitive.isBoolean)

        val toml = TomlParser().parse(directory.resolve("config.toml").readText())
        assertEquals(7, toml.get<Int>("port"))
        assertEquals(true, toml.get<Boolean>("enabled"))
        assertEquals(1.0E10, toml.get<Double>("chance"))
        assertEquals(listOf(Long.MIN_VALUE, true), toml.get<List<Any>>("limits"))

        val canonical = "port=7\nenabled=true\nchance=1.0E10\n"
        assertEquals(canonical, directory.resolve("config.properties").readText())
        assertEquals(canonical, directory.resolve("config.txt").readText())
    }

    @Test
    fun `placeholders without a type stay text`() {
        val content = applyPort("config.yml", "port: '{{ env.POSTGRES_PORT }}'\n")
        assertEquals("5433", YamlConfigurationLoader.builder().buildAndLoadString(content).node("port").raw())
    }

    @Test
    fun `a value that does not fit its type fails without naming the value`() {
        val cases = mapOf("int" to "6380.5", "bool" to "yes", "float" to "NaN")
        for ((type, value) in cases) {
            val file = directory.resolve("$type.yml")
            file.writeText("value: '{{ env.VALUE | $type }}'\n")
            val error = assertFailsWith<IllegalArgumentException> {
                materialize(environmentVariables = mapOf("VALUE" to value))
            }
            val message = error.message.orEmpty()
            assertTrue(message.contains("environment variable 'VALUE'") && message.contains("| $type"), message)
            assertFalse(message.contains(value), message)
            assertEquals("value: '{{ env.VALUE | $type }}'\n", file.readText())
            file.toFile().delete()
        }
    }

    @Test
    fun `an unknown type fails`() {
        directory.resolve("config.yml").writeText("port: '{{ env.PORT | integer }}'\n")
        val error = assertFailsWith<IllegalArgumentException> {
            materialize(environmentVariables = mapOf("PORT" to "1"))
        }
        assertTrue(error.message.orEmpty().contains("Unknown type 'integer'"), error.message)
    }

    @Test
    fun `a typed placeholder must be the whole value in YAML, JSON and TOML`() {
        val yaml = directory.resolve("config.yml")
        yaml.writeText("url: 'db:{{ env.PORT | int }}'\n")
        val error = assertFailsWith<IllegalArgumentException> {
            materialize(environmentVariables = mapOf("PORT" to "5433"))
        }
        assertTrue(error.message.orEmpty().contains("must be the whole value at url"), error.message)
        yaml.toFile().delete()

        assertEquals("url=db:5433\n", applyPort("config.properties", "url=db:{{ env.POSTGRES_PORT | int }}\n"))
    }

    @Test
    fun `JSON keeps null entries and its layout when it writes a typed port`() {
        val template = "{\n  \"databases\": [\n    null,\n    {\n      \"port\": \"{{ env.POSTGRES_PORT | int }}\"," +
            "\n      \"url\": \"db:{{ env.POSTGRES_PORT }}\",\n      \"timeout\": null,\n      \"name\": \"\u007f\"\n" +
            "    }\n  ]\n}\n"
        val content = applyPort("config.json", template)
        val expected = template.replace("\"{{ env.POSTGRES_PORT | int }}\"", "5433")
            .replace("{{ env.POSTGRES_PORT }}", "5433")
        assertEquals(expected, content)
        val restored = SecretFileReconciler.resolve(directory.resolve("config.json"), content).contentWithPlaceholders
        assertEquals(JsonParser.parseString(template), JsonParser.parseString(restored.orEmpty()))
    }

    @Test
    fun `YAML keeps nulls, anchors, merge keys, numeric keys and block comments around a typed port`() {
        val cases = mapOf(
            "databases: [null, {name: \"🚀\", port: \"{{env.POSTGRES_PORT | int}}\"}]" to
                "databases: [null, {name: \"🚀\", port: 5433}]",
            "port:\t&p '{{env.POSTGRES_PORT | int}}'\nslots: [null, 1]\n" to "port:\t&p 5433\nslots: [null, 1]\n",
            "redis:\n  <<: {port: '{{env.POSTGRES_PORT | int}}'}\nslots: [null, 1]\n" to
                "redis:\n  <<: {port: 5433}\nslots: [null, 1]\n",
            "servers:\n  01:\n    port: '{{env.POSTGRES_PORT | int}}'\nslots: [null, 1]\n" to
                "servers:\n  01:\n    port: 5433\nslots: [null, 1]\n",
            "port: |- # database port\n  {{env.POSTGRES_PORT | int}}\n" to "port: 5433 # database port\n",
        )
        for ((index, case) in cases.entries.withIndex()) {
            assertEquals(case.value, applyPort("case-$index.yaml", case.key))
        }
        val view = SecretFileReconciler.resolve(directory.resolve("case-4.yaml"), "port: 5433 # database port\n")
        assertEquals("port: \"{{env.POSTGRES_PORT | int}}\" # database port\n", view.contentWithPlaceholders)
    }

    @Test
    fun `TOML writes a typed port next to multiline strings and in inline tables`() {
        val multiline = "description = \"\"\"\nport = # example\n\"\"\"\nport = \"{{ env.POSTGRES_PORT | int }}\""
        val config = TomlParser().parse(applyPort("multiline.toml", multiline))
        assertEquals(5433, config.get<Int>("port"))
        assertEquals("port = # example\n", config.get<String>("description"))

        val inline = applyPort("inline.toml", """database = { port = "{{env.POSTGRES_PORT | int}}" }""")
        assertEquals(5433, TomlParser().parse(inline).get<Int>("database.port"))

        val commented = applyPort("commented.toml", "[database]\nport = \"{{ env.POSTGRES_PORT | int }}\" # pg\n")
        assertEquals("[database]\nport = 5433 # pg\n", commented)
    }

    private fun materialize(secrets: Map<String, String> = emptyMap(), environmentVariables: Map<String, String>) {
        SecretFileMaterializer(SecretFileAccessCoordinator()).materialize(
            directory,
            secrets,
            environmentVariables = environmentVariables,
        )
    }

    private fun applyPort(name: String, template: String): String {
        val file = directory.resolve(name)
        file.writeText(template)
        SecretFileMaterializer(SecretFileAccessCoordinator()).materialize(
            directory,
            emptyMap(),
            environmentVariables = mapOf("POSTGRES_PORT" to "5433"),
            copiedCandidates = listOf(file),
        )
        return file.readText()
    }
}
