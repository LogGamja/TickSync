import groovy.json.JsonOutput

// 버전별 jar(만능 jar 안에 들어가는 것)를 만드는 스크립트. versions/<이름> 프로젝트마다 한 번씩 실행됨
plugins {
	id("dev.kikugie.loom-back-compat")
}

version = "${sc.properties.get("mod.version")}+mc${sc.current.version}"
base.archivesName = "ticksync-impl"

val javaRelease = if (sc.current.parsed >= "26.1") 25 else 21

dependencies {
	minecraft("com.mojang:minecraft:${sc.current.version}")
	loomx.applyMojangMappings()

	modImplementation("net.fabricmc:fabric-loader:${sc.properties.get("deps.fabric_loader")}")
	modImplementation("net.fabricmc.fabric-api:fabric-api:${sc.properties.get("deps.fabric_api")}")
}

java {
	sourceCompatibility = JavaVersion.toVersion(javaRelease)
	targetCompatibility = JavaVersion.toVersion(javaRelease)
}

tasks.withType<JavaCompile>().configureEach {
	options.release = javaRelease
}

tasks.processResources {
	// JSON 문자열 안에 넣으므로 이스케이프한 뒤 바깥 따옴표를 뗌
	val info = listOf("name", "description", "author", "homepage", "sources", "license")
		.associateWith { JsonOutput.toJson(sc.properties.get("mod.$it")).drop(1).dropLast(1) }
	val props = info + mapOf(
		"version" to project.version.toString(),
		"minecraft" to sc.properties.get("mod.mc_compat"),
		"loader" to sc.properties.get("mod.min_loader"),
		"java" to javaRelease.toString(),
	)
	inputs.properties(props)
	filesMatching("fabric.mod.json") { expand(props) }
}

// 루트의 universalJar가 가져갈 수 있도록 결과물을 한곳에 모음
tasks.register<Sync>("collectInner") {
	from(loomx.modJar.flatMap { it.archiveFile })
	into(rootProject.layout.buildDirectory.dir("inner/${sc.current.version}"))
}
