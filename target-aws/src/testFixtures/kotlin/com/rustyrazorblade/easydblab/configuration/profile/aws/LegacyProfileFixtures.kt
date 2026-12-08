package com.rustyrazorblade.easydblab.configuration.profile.aws

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlScalar

/**
 * The earlier-format (`settings.yaml`) profile files, packaged with these fixtures under
 * [RESOURCE_DIR], so the AWS reader's tests and the root profile store's conversion tests read the
 * same files.
 */
object LegacyProfileFixtures {
    /** The classpath directory that holds the fixtures, one `<name>.yaml` each. */
    const val RESOURCE_DIR = "/com/rustyrazorblade/easydblab/configuration/profile/legacy"

    /** The text of the fixture [name]. */
    fun text(name: String): String = checkNotNull(LegacyProfileFixtures::class.java.getResource("$RESOURCE_DIR/$name.yaml")).readText()

    /** The scalar values of the fixture [name], keyed as the file names them. */
    fun values(name: String): Map<String, String> {
        val map = Yaml.default.parseToYamlNode(text(name)) as YamlMap
        return map.entries.entries.associate { (key, value) -> key.content to (value as YamlScalar).content }
    }
}
