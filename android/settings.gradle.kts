pluginManagement {
    repositories {
        val mirror = providers.gradleProperty("useChinaMirrors").orNull == "true"
        if (mirror) {
            maven { url = uri("https://maven.aliyun.com/repository/google"); content {
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("androidx(\\..*)?")
                includeGroupByRegex("com\\.google\\.(android|testing|firebase|mlkit)(\\..*)?")
            } }
            maven { url = uri("https://maven.aliyun.com/repository/central") }
            maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        }
        google { content {
            includeGroupByRegex("com\\.android(\\..*)?")
            includeGroupByRegex("androidx(\\..*)?")
            includeGroupByRegex("com\\.google\\.(android|testing|firebase|mlkit)(\\..*)?")
        } }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val mirror = providers.gradleProperty("useChinaMirrors").orNull == "true"
        if (mirror) {
            maven { url = uri("https://maven.aliyun.com/repository/google"); content {
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("androidx(\\..*)?")
                includeGroupByRegex("com\\.google\\.(android|testing|firebase|mlkit)(\\..*)?")
            } }
            maven { url = uri("https://maven.aliyun.com/repository/central") }
        }
        google { content {
            includeGroupByRegex("com\\.android(\\..*)?")
            includeGroupByRegex("androidx(\\..*)?")
            includeGroupByRegex("com\\.google\\.(android|testing|firebase|mlkit)(\\..*)?")
        } }
        mavenCentral()
    }
}
rootProject.name = "LifeLogCamera"
include(":app")
