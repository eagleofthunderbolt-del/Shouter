pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
rootProject.name = "Shouter"
include(":app", ":core", ":plugin-gpt-android", ":plugin-gpt-web", ":plugin-via-browser", ":plugin-agogo-browser", ":plugin-claude-android")

project(":plugin-gpt-android").projectDir = file("plugins/plugin-gpt-android")
project(":plugin-gpt-web").projectDir = file("plugins/plugin-gpt-web")
project(":plugin-via-browser").projectDir = file("plugins/plugin-via-browser")
project(":plugin-agogo-browser").projectDir = file("plugins/plugin-agogo-browser")
project(":plugin-claude-android").projectDir = file("plugins/plugin-claude-android")
