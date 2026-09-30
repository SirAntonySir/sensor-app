package com.bluewinglabs.sensorapp.tools

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import com.bluewinglabs.sensorapp.ui.animation.ExerciseIcons
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

// Build-time-only icon baker. Renders each ExerciseIcons entry's static
// composable to a transparent PNG and writes it into both platforms' asset
// locations. Run via `./gradlew :shared:bakeExerciseIcons`.

private const val SIZE = 512

fun main(args: Array<String>) {
    require(args.size >= 2) {
        "usage: bakeExerciseIcons <androidDrawableDir> <iosAssetsDir>"
    }
    val androidDir = File(args[0]).apply { mkdirs() }
    val iosAssetsDir = File(args[1])

    ExerciseIcons.forEach { spec ->
        val png = renderIconToPng(spec.content)
        File(androidDir, "ic_exercise_${spec.slug}.png").writeBytes(png)
        writeImageset(iosAssetsDir, spec.slug, png)
        println("baked ${spec.slug}: ${png.size} bytes")
    }
    println("Done — ${ExerciseIcons.size} icons written.")
}

private fun renderIconToPng(content: @Composable (Modifier) -> Unit): ByteArray {
    val scene = ImageComposeScene(width = SIZE, height = SIZE, density = Density(1f)) {
        content(Modifier.fillMaxSize())
    }
    try {
        val image = scene.render()
        return image.encodeToData(EncodedImageFormat.PNG)?.bytes
            ?: error("PNG encode returned null")
    } finally {
        scene.close()
    }
}

private fun writeImageset(assetsDir: File, slug: String, png: ByteArray) {
    val assetName = "Exercise" + slug.replaceFirstChar { it.uppercase() }
    val setDir = File(assetsDir, "$assetName.imageset").apply { mkdirs() }
    val fileName = "ic_exercise_$slug.png"
    File(setDir, fileName).writeBytes(png)
    File(setDir, "Contents.json").writeText(imagesetContents(fileName))
}

private fun imagesetContents(fileName: String): String =
    """
    {
      "images" : [
        {
          "filename" : "$fileName",
          "idiom" : "universal"
        }
      ],
      "info" : {
        "author" : "xcode",
        "version" : 1
      }
    }
    """.trimIndent() + "\n"
