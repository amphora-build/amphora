package build.amphora.buildlogic

import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.get
import org.gradle.kotlin.dsl.register

/**
 * Publishes a library's release variant as `build.amphora:amphora-<module>` (D8:
 * the SDK ships as an AAR). `publishToMavenLocal` is what a second host
 * consumes; project dependencies become POM dependencies on the sibling
 * artifact, so `amphora-sdk` pulls `amphora-ui`.
 */
class AndroidPublishingConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("maven-publish")
            group = PUBLISH_GROUP
            version = PUBLISH_VERSION
            extensions.configure<LibraryExtension> {
                publishing { singleVariant("release") { withSourcesJar() } }
            }
            // AGP creates the software component only after the project is evaluated.
            afterEvaluate {
                extensions.configure<PublishingExtension> {
                    publications.register<MavenPublication>("release") {
                        from(components["release"])
                        artifactId = "amphora-${project.name}"
                    }
                }
            }
        }
    }
}
