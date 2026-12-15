# kgit-ohos

kgit 的鸿蒙（HarmonyOS / OHOS）发行版：独立 Gradle build，包含 `ohosArm64()` /
`ohosX64()` 两个 target，共享仓库内 `library/src/commonMain/kotlin` 源码。不发布到 Maven，
通过 Gradle source dependency 从 git 仓库获取并本地编译。

## 库坐标

| 项 | 值 |
|---|---|
| group | `io.github.xingheyuzhuan` |
| name | `kgit` |
| version | `1.0.3-ohos` |
| 仓库内构建目录 | `kgit-ohos` |

## 引入方式

消费方需使用能识别 `ohosArm64()` / `ohosX64()` 的定制版 Kotlin Gradle Plugin。

### settings.gradle.kts

```kotlin
sourceControl {
    gitRepository(uri("https://github.com/XingHeYuZhuan/kgit.git")) {
        rootDir = "kgit-ohos"
        producesModule("io.github.xingheyuzhuan:kgit")
    }
}
```

### build.gradle.kts

```kotlin
plugins {
    alias(libs.plugins.kotlinMultiplatform)
}

kotlin {
    ohosArm64()
    ohosX64()
}

dependencies {
    implementation("io.github.xingheyuzhuan:kgit:1.0.3-ohos")
}
```

## 本地验证

在 `kgit-ohos` 目录执行：

```bash
./gradlew tasks --all
./gradlew compileKotlinOhosArm64 compileKotlinOhosX64
./gradlew build
```
