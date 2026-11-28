import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

// Módulo DSP puro: sin dependencias de Android.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnit()
    maxHeapSize = "1g"
}

// Escribe WAV de cada tipo y preset en dsp/build/renders/ para escucharlos en el PC.
tasks.register<JavaExec>("renderSamples") {
    group = "verification"
    description = "Renderiza WAV estéreo de 20 s por tipo de sonido y preset."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.ainoise.dsp.tools.RenderSamplesKt")
    args(layout.buildDirectory.dir("renders").get().asFile.absolutePath)
}

// Mide el coste de CPU (ms por segundo de audio) de generadores, presets, mezcla de 12 capas, analizador y espectro.
tasks.register<JavaExec>("benchmark") {
    group = "verification"
    description = "Mide el coste de CPU del módulo DSP a 48 kHz."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.ainoise.dsp.tools.BenchmarkKt")
    (project.findProperty("only") as String?)?.let { systemProperty("bench.only", it) } // -Ponly=texto: solo las filas que lo contienen
}

// Informe de análisis de WAV (formato, espectro, envolvente, transitorios, estéreo). Uso: -Pfiles="ruta1;ruta2"
tasks.register<JavaExec>("analyzeWav") {
    group = "verification"
    description = "Analiza ficheros WAV; rutas separadas por ';' en -Pfiles."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.ainoise.dsp.tools.AnalyzeWavKt")
    doFirst {
        val files = (project.findProperty("files") as String?)
            ?.split(";")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()
        if (files.isEmpty()) throw GradleException("Falta -Pfiles=\"ruta1;ruta2\"")
        args = files
    }
}

// Como benchmark pero con la JVM limitada a intérprete + C1 (sin C2): se parece más al compilador de ART.
tasks.register<JavaExec>("benchmarkC1") {
    group = "verification"
    description = "Mide el coste de CPU del módulo DSP con -XX:TieredStopAtLevel=1 (aproxima ART)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.ainoise.dsp.tools.BenchmarkKt")
    (project.findProperty("only") as String?)?.let { systemProperty("bench.only", it) } // -Ponly=texto: solo las filas que lo contienen
    jvmArgs("-XX:TieredStopAtLevel=1")
}
