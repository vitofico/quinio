package io.theficos.ereader.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Fills the width up to 640 dp and stays centred beyond, so lines keep a readable length on wide screens. */
fun Modifier.readableWidth(): Modifier = wrapContentWidth().widthIn(max = 640.dp).fillMaxWidth()
