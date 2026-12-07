package build.amphora.buildlogic

import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.publish.PublishingExtension
import org.gradle.kotlin.dsl.configure

/**
 * Publishes a library's release variant as `build.amphora:amphora-<module>` (D8:
 * the SDK ships as an AAR) to Maven Local and Maven Central (Sonatype Central Portal).
 * Project dependencies become POM dependencies on the sibling artifact, so
 * `amphora-sdk` pulls `amphora-ui`.
 */
class AndroidPublishingConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.vanniktech.maven.publish")
            group = PUBLISH_GROUP
            val isPluginModule = project.name.startsWith("plugin-")
            val versionProperty = if (isPluginModule) "amphora.pluginVersion" else "amphora.sdkVersion"
            val defaultVersion = if (isPluginModule) PLUGIN_VERSION else SDK_VERSION
            version = providers.gradleProperty(versionProperty).orNull?.takeIf { it.isNotBlank() }
                ?: defaultVersion

            extensions.configure<MavenPublishBaseExtension> {
                configure(
                    AndroidSingleVariantLibrary(
                        variant = "release",
                        sourcesJar = SourcesJar.Sources(),
                        javadocJar = JavadocJar.Empty(),
                    ),
                )
                coordinates(
                    groupId = group.toString(),
                    artifactId = "amphora-${project.name}",
                    version = version.toString(),
                )
                pom {
                    name.set("Amphora ${project.name}")
                    description.set(
                        when (project.name) {
                            "plugin-api" ->
                                "Amphora Game Source Plugin Protocol v1.0 AIDL contract and Kotlin wrappers."
                            "plugin-host" ->
                                "Amphora host-side game source plugin discovery, pinning, and install coordinator."
                            "plugin-tck" ->
                                "Amphora Game Source Plugin Protocol v1.0 technology compatibility kit."
                            "sdk" -> "Amphora embeddable Windows-on-Android runtime SDK."
                            "ui" -> "Amphora design system and Jetpack Compose UI components."
                            else -> "Amphora ${project.name} library."
                        },
                    )
                    url.set("https://github.com/amphora-build/amphora")
                    licenses {
                        license {
                            name.set("Apache-2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                            distribution.set("repo")
                        }
                    }
                    developers {
                        developer {
                            id.set("amphora-build")
                            name.set("Amphora Contributors")
                            url.set("https://github.com/amphora-build/amphora")
                        }
                    }
                    scm {
                        url.set("https://github.com/amphora-build/amphora")
                        connection.set("scm:git:https://github.com/amphora-build/amphora.git")
                        developerConnection.set("scm:git:ssh://git@github.com/amphora-build/amphora.git")
                    }
                }
                publishToMavenCentral(automaticRelease = true)
                if (providers.gradleProperty("signingInMemoryKey").isPresent) {
                    signAllPublications()
                }
            }

            extensions.configure<PublishingExtension> {
                repositories {
                    maven {
                        name = "r2Staging"
                        url = rootProject.layout.buildDirectory.dir("r2-staging").get().asFile.toURI()
                    }
                }
            }
        }
    }
}
