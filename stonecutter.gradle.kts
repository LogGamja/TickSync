import groovy.json.JsonOutput

// Stonecutter 컨트롤러 + 만능 jar 조립
stonecutter active "26.2"

val modVersion = stonecutter.properties.get("mod.version")
val modName = stonecutter.properties.get("mod.name")
// 버전 목록은 settings.gradle.kts에서만 관리함
val nodes = stonecutter.versions.map { it.project }.sorted()

// 코드가 없는 바깥 jar. 안에 든 ticksync-impl 중 실행 중인 버전에 맞는 것을 Fabric Loader가 고름
val universalJar = tasks.register<Jar>("universalJar") {
	group = "build"
	description = "Builds the single jar that runs on every supported Minecraft version"

	archiveBaseName = modName
	archiveVersion = modVersion
	destinationDirectory = layout.buildDirectory.dir("libs")

	nodes.forEach { node ->
		dependsOn(":$node:collectInner")
		from(layout.buildDirectory.dir("inner/$node")) { into("META-INF/jars") }
	}

	val innerJars = nodes.joinToString(",\n\t\t") { node ->
		"""{ "file": "META-INF/jars/ticksync-impl-$modVersion+mc$node.jar" }"""
	}
	// JSON 문자열 안에 넣으므로 이스케이프한 뒤 바깥 따옴표를 뗌
	val info = listOf("name", "description", "author", "homepage", "sources", "license")
		.associateWith { JsonOutput.toJson(stonecutter.properties.get("mod.$it")).drop(1).dropLast(1) }
	val props = info + mapOf("version" to modVersion, "jars" to innerJars)
	inputs.properties(props)
	from("universal") { expand(props) }

	from("src/main/resources") { include("assets/ticksync/icon.png") }
	from("LICENSE") { rename { "${it}_$modName" } }
}

tasks.register("build") {
	group = "build"
	dependsOn(universalJar)
}
