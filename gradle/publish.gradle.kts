import org.gradle.plugins.signing.SigningExtension

val docs = tasks.register<Jar>("dokkaJar") {
    dependsOn("dokkaGeneratePublicationHtml")
    archiveClassifier.set("javadoc")
    from(layout.buildDirectory.dir("dokka/html"))
}

afterEvaluate {
    configure<PublishingExtension> {
        publications.create<MavenPublication>("release") {
            from(components["release"])
            artifact(docs)
            artifactId = project.name
            pom {
                name.set(project.name)
                description.set("Android download queue with Flow, Room and WorkManager")
                url.set("https://github.com/kairowan/FlowDownload")
                scm {
                    url.set("https://github.com/kairowan/FlowDownload")
                    connection.set("scm:git:git://github.com/kairowan/FlowDownload.git")
                    developerConnection.set("scm:git:ssh://git@github.com/kairowan/FlowDownload.git")
                }
            }
        }
        repositories.maven {
            name = "staging"
            url = rootProject.layout.buildDirectory.dir("repository").get().asFile.toURI()
        }
    }
    providers.environmentVariable("SIGNING_KEY").orNull?.let { key ->
        configure<SigningExtension> {
            useInMemoryPgpKeys(key, providers.environmentVariable("SIGNING_PASSWORD").orNull)
            sign(project.the<PublishingExtension>().publications)
        }
    }
}
