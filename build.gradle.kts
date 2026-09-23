plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.sonarqube)
}

// Scanner reads SONAR_TOKEN from the environment. Do not put the token in this file.
sonar {
    properties {
        property("sonar.projectKey", "bindx-open")
        property("sonar.projectName", "BindX Open")
        property("sonar.host.url", "http://localhost:9000")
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
}
