import com.vanniktech.maven.publish.MavenPublishBaseExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.sonarqube)
    alias(libs.plugins.vanniktech.maven.publish) apply false
}

// Scanner reads SONAR_TOKEN from the environment. Do not put the token in this file.
sonar {
    properties {
        property("sonar.projectKey", "bindx-open")
        property("sonar.projectName", "BindX Open")
        System.getenv("SONAR_HOST_URL")?.takeIf { it.isNotBlank() }?.let {
            property("sonar.host.url", it)
        }
    }
}

subprojects {
    sonar {
        properties {
            property(
                "sonar.exclusions",
                "**/*.onnx,**/*.so,**/*.bin,**/*.gguf,**/*.litertlm,**/*.safetensors,**/*.wav",
            )
        }
    }

    // The scanner imports build/reports/lint-results-debug.xml. lintDebug writes that file.
    val module = this
    listOf("com.android.application", "com.android.library").forEach { pluginId ->
        pluginManager.withPlugin(pluginId) {
            rootProject.tasks.named("sonar").configure {
                dependsOn(module.tasks.named("lintDebug"))
            }
        }
    }

    pluginManager.withPlugin("com.vanniktech.maven.publish") {
        extensions.configure<MavenPublishBaseExtension> {
            publishToMavenCentral()
            val hasSigning = providers.gradleProperty("signing.keyId").isPresent ||
                providers.gradleProperty("signingInMemoryKey").isPresent ||
                !System.getenv("ORG_GRADLE_PROJECT_signingInMemoryKey").isNullOrBlank()
            if (hasSigning) {
                signAllPublications()
            }
            pom {
                url.set("https://www.bindx.dev")
                inceptionYear.set("2026")
                licenses {
                    license {
                        name.set("The Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                        distribution.set("repo")
                    }
                }
                developers {
                    developer {
                        id.set("fasternfaster")
                        name.set("Lev Sterkis")
                        url.set("https://github.com/fasternfaster")
                    }
                }
                scm {
                    url.set("https://github.com/fasternfaster/bindx-open")
                    connection.set("scm:git:git://github.com/fasternfaster/bindx-open.git")
                    developerConnection.set("scm:git:ssh://git@github.com/fasternfaster/bindx-open.git")
                }
            }
        }
    }
}
