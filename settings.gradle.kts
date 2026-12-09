pluginManagement {
	repositories {
		maven("https://maven.fabricmc.net/")
		maven("https://maven.kikugie.dev/releases") { name = "KikuGie Releases" }
		maven("https://maven.kikugie.dev/snapshots") { name = "KikuGie Snapshots" }
		mavenCentral()
		gradlePluginPortal()
	}
}

plugins {
	id("dev.kikugie.stonecutter") version "0.10.1"
	// 난독화 버전(1.21.x)에는 fabric-loom-remap, 26.x에는 fabric-loom을 알아서 적용함
	id("dev.kikugie.loom-back-compat") version "0.4.3"
}

stonecutter {
	create(rootProject) {
		// 이름은 '컴파일 기준 버전'. 각 jar가 지원하는 범위는 stonecutter.properties.toml 참고
		versions("1.21.1", "1.21.5", "1.21.6", "26.1", "26.2", "26.4")
		vcsVersion = "26.2"
	}
}

rootProject.name = "TickSync"
