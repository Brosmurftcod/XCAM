package com.xcam.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcam.camera.data.ExifMetadata
import com.xcam.camera.data.GalleryItem
import com.xcam.camera.data.GalleryManager

@Composable
fun GalleryScreen(
    galleryManager: GalleryManager,
    onBack: () -> Unit
) {
    val items = remember { galleryManager.loadRecentCaptures() }
    var selected by remember { mutableStateOf<GalleryItem?>(null) }
    var exif by remember { mutableStateOf<ExifMetadata?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF07080B))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LiquidGlassIconButton(onClick = onBack, size = 38.dp) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text("XCAM Gallery (DCIM/XCAM)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
        Spacer(Modifier.height(12.dp))

        selected?.let { item ->
            LiquidGlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                highlighted = true,
                accentColor = XcamAmber,
                contentPadding = PaddingValues(12.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(item.displayName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(
                        text = "${if (item.isVideo) "Video" else "Photo"} • ${"%.2f".format(item.sizeBytes / (1024f * 1024f))} MB",
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 11.sp
                    )
                    exif?.let { e ->
                        Text(
                            text = "EXIF: ${e.model} | ${e.focalLength} | ${e.aperture} | ISO ${e.iso} | ${e.exposureTime} | ${e.resolution}",
                            color = XcamCyan,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (items.isEmpty()) {
            Text(
                text = "No captures saved in DCIM/XCAM yet.",
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 24.dp)
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items) { item ->
                    LiquidGlassSurface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selected = item
                                exif = if (!item.isVideo) galleryManager.readExif(item.uri) else null
                            },
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(item.displayName, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = if (item.isVideo) "MP4" else "IMG",
                                color = if (item.isVideo) XcamCyan else XcamAmber,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }
    }
}
