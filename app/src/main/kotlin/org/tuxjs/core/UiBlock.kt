package org.tuxjs.core

data class UiBlock(
    val widgets: List<Widget> = emptyList(),
    val title: String? = null,
    val tabIndex: Int = 0,
    val screen: Screen? = null,
)
